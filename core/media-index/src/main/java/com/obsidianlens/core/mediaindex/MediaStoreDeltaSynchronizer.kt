package com.obsidianlens.core.mediaindex

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import com.obsidianlens.core.mediaindex.db.MediaEntityMapper
import com.obsidianlens.core.mediaindex.db.MediaIndexDao
import com.obsidianlens.core.mediaindex.db.MediaIndexEntity
import com.obsidianlens.core.mediaindex.db.SyncCursorEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SyncStatus(
    val isSyncing: Boolean = false,
    val lastSyncDurationMs: Long = 0L,
    val lastDeltaCount: Int = 0,
    val lastLatestSelectionCount: Int = 0,
    val totalIndexedCount: Int = 0,
    val volumesScanned: Int = 0,
    val latestGeneration: Long = 0L,
    val usedGenerationDelta: Boolean = false,
    val lastError: String? = null,
)

/**
 * Incremental MediaStore synchronizer backed by Room SQLite WAL.
 *
 * - Scans all external volumes via [MediaStore.getExternalVolumeNames] (internal + SD cards).
 * - Uses [MediaStore.getGeneration] + `GENERATION_MODIFIED > lastGen` on API 30+,
 *   falling back to `DATE_MODIFIED > lastDateModifiedSec` on API 24-29.
 * - Handles Android 14+/15+ partial selection updates via
 *   `QUERY_ARG_LATEST_SELECTION_ONLY` (`android:query-arg-latest-selection-only`).
 * - Never performs full-filesystem walks or blocks the main thread.
 */
class MediaStoreDeltaSynchronizer(
    private val context: Context,
    private val dao: MediaIndexDao,
    private val onUpserted: ((List<MediaIndexEntity>) -> Unit)? = null,
    private val onDeleted: ((List<Long>) -> Unit)? = null,
) {
    private val syncMutex = Mutex()
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    suspend fun sync(
        permissionState: MediaPermissionState,
        latestSelectionOnly: Boolean = false,
        forceFullReconcile: Boolean = false,
    ): SyncStatus = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            dao.repairEncryptedVaultFlags()
            if (!permissionState.canReadMedia) {
                val cachedCount = dao.countAll()
                val idleStatus = _status.value.copy(
                    isSyncing = false,
                    totalIndexedCount = cachedCount,
                    lastError = null,
                )
                _status.value = idleStatus
                return@withContext idleStatus
            }

            val startMs = SystemClock.elapsedRealtime()
            _status.value = _status.value.copy(isSyncing = true, lastError = null)

            try {
                val volumes = discoverExternalVolumes()
                pruneUnmountedVolumes(volumes)

                var totalDelta = 0
                var totalLatestSelection = 0
                var maxGenerationSeen = 0L
                val usedGenerationApi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

                for (volumeName in volumes) {
                    val result = syncSingleVolume(
                        volumeName = volumeName,
                        latestSelectionOnly = latestSelectionOnly,
                        forceFullReconcile = forceFullReconcile,
                    )
                    totalDelta += result.upsertedCount
                    totalLatestSelection += result.latestSelectionCount
                    if (result.generation > maxGenerationSeen) {
                        maxGenerationSeen = result.generation
                    }
                }

                val totalCount = dao.countAll()
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

                val doneStatus = SyncStatus(
                    isSyncing = false,
                    lastSyncDurationMs = elapsedMs,
                    lastDeltaCount = totalDelta,
                    lastLatestSelectionCount = totalLatestSelection,
                    totalIndexedCount = totalCount,
                    volumesScanned = volumes.size,
                    latestGeneration = maxGenerationSeen,
                    usedGenerationDelta = usedGenerationApi,
                    lastError = null,
                )
                _status.value = doneStatus
                doneStatus
            } catch (sec: SecurityException) {
                val cachedCount = dao.countAll()
                val errorStatus = _status.value.copy(
                    isSyncing = false,
                    totalIndexedCount = cachedCount,
                    lastError = sec.message ?: "Media permission denied",
                )
                _status.value = errorStatus
                errorStatus
            } catch (t: Throwable) {
                val cachedCount = dao.countAll()
                val errorStatus = _status.value.copy(
                    isSyncing = false,
                    totalIndexedCount = cachedCount,
                    lastError = t.message ?: "Sync failed",
                )
                _status.value = errorStatus
                errorStatus
            }
        }
    }

    private fun discoverExternalVolumes(): Set<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val discovered = runCatching {
                MediaStore.getExternalVolumeNames(context)
            }.getOrNull()
            if (!discovered.isNullOrEmpty()) {
                return discovered
            }
        }
        return setOf(MediaStore.VOLUME_EXTERNAL)
    }

    private suspend fun pruneUnmountedVolumes(activeVolumes: Set<String>) {
        val storedCursors = dao.getAllSyncCursors()
        for (cursor in storedCursors) {
            if (cursor.volumeName !in activeVolumes) {
                dao.deleteVolumeRows(cursor.volumeName)
                dao.deleteSyncCursor(cursor.volumeName)
            }
        }
    }

    private suspend fun syncSingleVolume(
        volumeName: String,
        latestSelectionOnly: Boolean,
        forceFullReconcile: Boolean,
    ): VolumeSyncResult {
        val resolver = context.contentResolver
        val collectionUri = MediaStore.Files.getContentUri(volumeName)
        val existingCursor = dao.getSyncCursor(volumeName)

        val currentGeneration = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { MediaStore.getGeneration(context, volumeName) }.getOrDefault(0L)
        } else {
            0L
        }
        val currentVersion = runCatching {
            MediaStore.getVersion(context, volumeName)
        }.getOrDefault("v1")

        val versionChanged = existingCursor == null || existingCursor.mediaVersion != currentVersion
        var upsertedCount = 0
        var latestSelectionCount = 0
        var maxDateModified = existingCursor?.lastDateModifiedSec ?: 0L
        var maxGenModified = existingCursor?.lastGeneration ?: 0L

        // Fast-path: Android 15+ QUERY_ARG_LATEST_SELECTION_ONLY pulls only newly chosen photos.
        if (latestSelectionOnly && Build.VERSION.SDK_INT >= API_ANDROID_15) {
            val latestRows = queryMediaRows(
                resolver = resolver,
                collectionUri = collectionUri,
                volumeName = volumeName,
                useGenerationFilter = false,
                minGenerationExclusive = 0L,
                minDateModifiedExclusive = 0L,
                latestSelectionOnly = true,
            )
            if (latestRows.isNotEmpty()) {
                upsertPreservingUserMetadata(latestRows)
                latestSelectionCount = latestRows.size
                upsertedCount += latestRows.size
                latestRows.forEach { row ->
                    if (row.dateModified > maxDateModified) maxDateModified = row.dateModified
                    if (row.generationModified > maxGenModified) maxGenModified = row.generationModified
                }
            }
            // Reconcile IDs so items deselected in the partial picker are immediately pruned.
            reconcileDeletedIds(resolver, collectionUri, volumeName)
        } else {
            val canShortCircuit = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !forceFullReconcile &&
                !latestSelectionOnly &&
                !versionChanged &&
                currentGeneration <= existingCursor.lastGeneration

            if (!canShortCircuit) {
                val useGenerationDelta = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    !forceFullReconcile &&
                    !latestSelectionOnly &&
                    !versionChanged &&
                    existingCursor.lastGeneration > 0L

                val minDateModified = if (
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
                    !forceFullReconcile &&
                    !versionChanged
                ) {
                    existingCursor.lastDateModifiedSec
                } else {
                    0L
                }

                val deltaRows = queryMediaRows(
                    resolver = resolver,
                    collectionUri = collectionUri,
                    volumeName = volumeName,
                    useGenerationFilter = useGenerationDelta,
                    minGenerationExclusive = existingCursor?.lastGeneration ?: 0L,
                    minDateModifiedExclusive = minDateModified,
                    latestSelectionOnly = false,
                )

                if (deltaRows.isNotEmpty()) {
                    upsertPreservingUserMetadata(deltaRows)
                    upsertedCount += deltaRows.size
                    deltaRows.forEach { row ->
                        if (row.dateModified > maxDateModified) maxDateModified = row.dateModified
                        if (row.generationModified > maxGenModified) maxGenModified = row.generationModified
                    }
                }

                // Prune any rows deleted externally or revoked under partial access.
                reconcileDeletedIds(resolver, collectionUri, volumeName)
            }
        }

        val effectiveGen = maxOf(currentGeneration, maxGenModified)
        val volumeCount = dao.countForVolume(volumeName)
        dao.upsertSyncCursor(
            SyncCursorEntity(
                volumeName = volumeName,
                lastGeneration = effectiveGen,
                lastDateModifiedSec = maxDateModified,
                mediaVersion = currentVersion,
                lastSyncEpochMs = System.currentTimeMillis(),
                totalIndexedCount = volumeCount,
            ),
        )

        return VolumeSyncResult(
            upsertedCount = upsertedCount,
            latestSelectionCount = latestSelectionCount,
            generation = effectiveGen,
        )
    }

    private fun queryMediaRows(
        resolver: ContentResolver,
        collectionUri: Uri,
        volumeName: String,
        useGenerationFilter: Boolean,
        minGenerationExclusive: Long,
        minDateModifiedExclusive: Long,
        latestSelectionOnly: Boolean,
    ): List<MediaIndexEntity> {
        val projection = buildProjection()
        val selectionBuilder = StringBuilder(
            "(${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?)",
        )
        val selectionArgs = mutableListOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )

        if (useGenerationFilter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionBuilder.append(" AND ${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?")
            selectionArgs.add(minGenerationExclusive.toString())
        } else if (minDateModifiedExclusive > 0L) {
            selectionBuilder.append(" AND ${MediaStore.MediaColumns.DATE_MODIFIED} > ?")
            selectionArgs.add(minDateModifiedExclusive.toString())
        }

        val cursor: Cursor? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val queryArgs = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selectionBuilder.toString())
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs.toTypedArray())
                putString(
                    ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                    "${MediaStore.MediaColumns.DATE_TAKEN} DESC, ${MediaStore.MediaColumns._ID} DESC",
                )
                if (latestSelectionOnly && Build.VERSION.SDK_INT >= API_ANDROID_15) {
                    putBoolean(QUERY_ARG_LATEST_SELECTION_ONLY, true)
                }
            }
            resolver.query(collectionUri, projection, queryArgs, null)
        } else {
            resolver.query(
                collectionUri,
                projection,
                selectionBuilder.toString(),
                selectionArgs.toTypedArray(),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC, ${MediaStore.MediaColumns._ID} DESC",
            )
        }

        val results = ArrayList<MediaIndexEntity>()
        cursor?.use { c ->
            val colId = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val colMediaType = c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val colBucketId = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
            val colBucketName = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val colDisplayName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val colRelativePath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            } else {
                -1
            }
            val colDateTaken = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
            val colDateModified = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val colGenModified = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.MediaColumns.GENERATION_MODIFIED)
            } else {
                -1
            }
            val colSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val colWidth = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
            val colHeight = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
            val colMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val colDuration = c.getColumnIndex(MediaStore.MediaColumns.DURATION)
            val colFavorite = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.MediaColumns.IS_FAVORITE)
            } else {
                -1
            }
            val colTrashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
            } else {
                -1
            }

            while (c.moveToNext()) {
                if (colId < 0) continue
                val id = c.getLong(colId)
                val mediaType = if (colMediaType >= 0) {
                    c.getInt(colMediaType)
                } else {
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                }
                val itemUri = buildItemContentUri(volumeName, id, mediaType)
                val dateModifiedSec = if (colDateModified >= 0) c.getLong(colDateModified) else 0L
                val rawDateTaken = if (colDateTaken >= 0) c.getLong(colDateTaken) else 0L
                val dateTakenMs = if (rawDateTaken > 0L) rawDateTaken else dateModifiedSec * 1000L

                val displayName = if (colDisplayName >= 0) {
                    c.getString(colDisplayName).orEmpty().ifBlank { "MEDIA_$id" }
                } else {
                    "MEDIA_$id"
                }
                val bucketName = if (colBucketName >= 0) {
                    c.getString(colBucketName).orEmpty().ifBlank { "Camera" }
                } else {
                    "Camera"
                }
                val relativePath = if (colRelativePath >= 0) {
                    c.getString(colRelativePath).orEmpty()
                } else {
                    "/$bucketName/"
                }
                val mimeType = if (colMime >= 0) {
                    c.getString(colMime).orEmpty().ifBlank {
                        if (mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) {
                            "video/mp4"
                        } else {
                            "image/jpeg"
                        }
                    }
                } else {
                    "image/jpeg"
                }

                results.add(
                    MediaIndexEntity(
                        id = id,
                        uri = itemUri.toString(),
                        bucketId = if (colBucketId >= 0) c.getLong(colBucketId) else bucketName.hashCode().toLong(),
                        bucketName = bucketName,
                        displayName = displayName,
                        relativePath = relativePath,
                        volumeName = volumeName,
                        dateTaken = dateTakenMs,
                        dateModified = dateModifiedSec,
                        generationModified = if (colGenModified >= 0) c.getLong(colGenModified) else 0L,
                        sizeBytes = if (colSize >= 0) c.getLong(colSize) else 0L,
                        width = if (colWidth >= 0) c.getInt(colWidth) else 0,
                        height = if (colHeight >= 0) c.getInt(colHeight) else 0,
                        mimeType = mimeType,
                        duration = if (colDuration >= 0) c.getLong(colDuration) else 0L,
                        isFavorite = colFavorite >= 0 && c.getInt(colFavorite) == 1,
                        isTrashed = colTrashed >= 0 && c.getInt(colTrashed) == 1,
                        isInVault = false,
                        latLon = null,
                        tags = "",
                        exifJson = MediaEntityMapper.encodeExifJson(locationName = bucketName),
                    ),
                )
            }
        }
        return results
    }

    private suspend fun upsertPreservingUserMetadata(incoming: List<MediaIndexEntity>) {
        incoming.chunked(SQLITE_BATCH_SIZE).forEach { batch ->
            val existingById = dao.getByIds(batch.map { it.id }).associateBy { it.id }
            val merged = batch.map { fresh ->
                val prior = existingById[fresh.id]
                if (prior == null) {
                    fresh
                } else if (prior.isInVault || prior.uri.startsWith("obsidian-vault://", ignoreCase = true)) {
                    // MediaStore IDs may be reused or collide across volumes. Never overwrite a Vault row.
                    prior.copy(isInVault = true, isTrashed = false)
                } else {
                    fresh.copy(
                        uri = if (prior.isInVault) prior.uri else fresh.uri,
                        isFavorite = fresh.isFavorite || prior.isFavorite,
                        isTrashed = if (prior.isInVault) false else (fresh.isTrashed || prior.isTrashed),
                        isInVault = prior.isInVault,
                        latLon = fresh.latLon ?: prior.latLon,
                        tags = prior.tags,
                        exifJson = if (prior.exifJson != "{}" && prior.exifJson.isNotBlank()) {
                            prior.exifJson
                        } else {
                            fresh.exifJson
                        },
                    )
                }
            }
            dao.upsertAll(merged)
            onUpserted?.invoke(merged)
        }
    }

    private suspend fun reconcileDeletedIds(
        resolver: ContentResolver,
        collectionUri: Uri,
        volumeName: String,
    ) {
        val localIds = dao.getIdsForVolume(volumeName)
        if (localIds.isEmpty()) return

        val visibleIds = HashSet<Long>(localIds.size)
        val selection =
            "(${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?)"
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )

        resolver.query(
            collectionUri,
            arrayOf(MediaStore.MediaColumns._ID),
            selection,
            args,
            null,
        )?.use { c ->
            val colId = c.getColumnIndex(MediaStore.MediaColumns._ID)
            if (colId < 0) return
            while (c.moveToNext()) visibleIds.add(c.getLong(colId))
        } ?: return

        val staleIds = localIds.filter { it !in visibleIds }
        if (staleIds.isNotEmpty()) {
            staleIds.chunked(SQLITE_BATCH_SIZE).forEach { batch ->
                dao.deleteByIds(batch)
                onDeleted?.invoke(batch)
            }
        }
    }

    private fun buildItemContentUri(volumeName: String, id: Long, mediaType: Int): Uri {
        val baseUri = when (mediaType) {
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                MediaStore.Video.Media.getContentUri(volumeName)
            else ->
                MediaStore.Images.Media.getContentUri(volumeName)
        }
        return ContentUris.withAppendedId(baseUri, id)
    }

    private fun buildProjection(): Array<String> = buildList {
        add(MediaStore.MediaColumns._ID)
        add(MediaStore.Files.FileColumns.MEDIA_TYPE)
        add(MediaStore.MediaColumns.BUCKET_ID)
        add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        add(MediaStore.MediaColumns.DISPLAY_NAME)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            add(MediaStore.MediaColumns.RELATIVE_PATH)
        }
        add(MediaStore.MediaColumns.DATE_TAKEN)
        add(MediaStore.MediaColumns.DATE_MODIFIED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            add(MediaStore.MediaColumns.GENERATION_MODIFIED)
            add(MediaStore.MediaColumns.IS_FAVORITE)
            add(MediaStore.MediaColumns.IS_TRASHED)
        }
        add(MediaStore.MediaColumns.SIZE)
        add(MediaStore.MediaColumns.WIDTH)
        add(MediaStore.MediaColumns.HEIGHT)
        add(MediaStore.MediaColumns.MIME_TYPE)
        add(MediaStore.MediaColumns.DURATION)
    }.toTypedArray()

    private data class VolumeSyncResult(
        val upsertedCount: Int,
        val latestSelectionCount: Int,
        val generation: Long,
    )

    companion object {
        /**
         * Matches Android 15 [MediaStore.QUERY_ARG_LATEST_SELECTION_ONLY] without breaking
         * compilation or runtime checks on older API levels.
         */
        const val QUERY_ARG_LATEST_SELECTION_ONLY = "android:query-arg-latest-selection-only"
        private const val API_ANDROID_15 = 35
        private const val SQLITE_BATCH_SIZE = 500
    }
}
