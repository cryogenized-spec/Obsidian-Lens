package com.obsidianlens.core.mediaindex

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.insertSeparators
import androidx.paging.map
import com.obsidianlens.core.mediaindex.db.MediaEntityMapper
import com.obsidianlens.core.mediaindex.db.MediaFtsIndex
import com.obsidianlens.core.mediaindex.db.MediaIndexDao
import com.obsidianlens.core.mediaindex.db.MediaIndexDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

interface MediaIndexRepository {
    val items: Flow<List<MediaItem>>
    val timelinePagingFlow: Flow<PagingData<TimelineGridEntry>>
    val timelineDateIndex: Flow<TimelineDateIndex>
    val indexedDeviceCount: Flow<Int>
    val syncStatus: StateFlow<SyncStatus>
    val memories: List<MemoryCardData>
    val memoriesFlow: Flow<List<MemoryCardData>>
    val storageStatsFlow: Flow<StorageBreakdownStats>
    val duplicateItemsFlow: Flow<List<MediaItem>>
    val onThisDayItemsFlow: Flow<List<MediaItem>>
    val ftsEngineLabel: String
    fun updateItems(transform: (List<MediaItem>) -> List<MediaItem>)
    suspend fun searchFtsIds(query: String): Set<String>?
    suspend fun syncIncremental(
        permissionState: MediaPermissionState,
        latestSelectionOnly: Boolean = false,
        forceFullReconcile: Boolean = false,
    ): SyncStatus
    suspend fun persistFavorite(id: String, isFavorite: Boolean)
    suspend fun persistTrashed(id: String, isTrashed: Boolean)
    suspend fun persistInVault(id: String, isInVault: Boolean)
    suspend fun persistUriAndVaultState(id: String, newUri: String?, isInVault: Boolean)
    suspend fun persistImportedEntities(entities: List<com.obsidianlens.core.mediaindex.db.MediaIndexEntity>)
    suspend fun persistTags(id: String, tags: List<String>)
    suspend fun persistAdjustments(id: String, adjustments: EditAdjustments)
    suspend fun deletePermanently(ids: Set<String>)
}

/**
 * Primary production repository backed by Room SQLite WAL ([MediaIndexDao]),
 * SQLite FTS5 ([MediaFtsIndex]), Room [PagingSource] -> Paging 3 date-grouped stream,
 * and [MediaStoreDeltaSynchronizer]. Never queries raw MediaStore during scrolling.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomMediaIndexRepository(
    private val database: MediaIndexDatabase,
    private val dao: MediaIndexDao,
    private val synchronizer: MediaStoreDeltaSynchronizer,
    private val drawables: BundledMediaDrawables,
    offlineOnly: Boolean = true,
) : MediaIndexRepository {

    private val seedItems = MutableStateFlow(SeedGalleryFactory.createItems(drawables, offlineOnly))
    private val todayMonthDay: String = SimpleDateFormat("MM-dd", Locale.US).format(Date())

    private val roomDomainItems: Flow<List<MediaItem>> = dao.observeAll().map { entities ->
        entities.map { entity -> MediaEntityMapper.toDomain(entity, drawables) }
    }

    override val indexedDeviceCount: Flow<Int> = dao.observeAll().map { it.size }

    override val items: Flow<List<MediaItem>> = combine(roomDomainItems, seedItems) { roomItems, seeds ->
        if (roomItems.isNotEmpty()) roomItems else seeds
    }

    override val ftsEngineLabel: String
        get() = MediaFtsIndex.activeEngineLabel

    private val roomTimelinePager: Flow<PagingData<TimelineGridEntry>> = Pager(
        config = PagingConfig(
            pageSize = TIMELINE_PAGE_SIZE,
            prefetchDistance = TIMELINE_PREFETCH_DISTANCE,
            initialLoadSize = TIMELINE_INITIAL_LOAD_SIZE,
            enablePlaceholders = true,
            maxSize = TIMELINE_MAX_IN_MEMORY_SIZE,
        ),
        pagingSourceFactory = { dao.pagingSourceTimeline() },
    ).flow.map { pagingData ->
        pagingData
            .map { entity ->
                val domain = MediaEntityMapper.toDomain(entity, drawables)
                val pillLabel = MediaEntityMapper.monthYearScrubberLabel(entity.dateTaken)
                TimelineGridEntry.MediaTile(item = domain, monthPillLabel = pillLabel)
            }
            .insertSeparators { before, after ->
                when {
                    after == null -> null
                    before == null || before.item.sectionKey != after.item.sectionKey -> {
                        TimelineGridEntry.DateHeader(
                            title = after.item.sectionKey,
                            subtitle = after.item.sectionSubtitle,
                            monthPillLabel = after.monthPillLabel,
                        )
                    }
                    else -> null
                }
            }
    }

    private val seedTimelinePager: Flow<PagingData<TimelineGridEntry>> = seedItems.map { list ->
        PagingData.from(TimelineDateIndex.buildSeedEntries(list))
    }

    override val timelinePagingFlow: Flow<PagingData<TimelineGridEntry>> =
        dao.observeTimelineCount()
            .map { it > 0 }
            .distinctUntilChanged()
            .flatMapLatest { hasRoomTimeline ->
                if (hasRoomTimeline) roomTimelinePager else seedTimelinePager
            }

    override val timelineDateIndex: Flow<TimelineDateIndex> = combine(
        dao.observeTimelineTimestamps(),
        seedItems,
    ) { timestamps, seeds ->
        if (timestamps.isNotEmpty()) {
            TimelineDateIndex.fromEpochTimestamps(timestamps)
        } else {
            TimelineDateIndex.fromMediaItems(seeds)
        }
    }.flowOn(Dispatchers.Default)

    override val syncStatus: StateFlow<SyncStatus> = synchronizer.status

    override val memories: List<MemoryCardData> =
        SeedGalleryFactory.createMemories(drawables, offlineOnly)

    override val onThisDayItemsFlow: Flow<List<MediaItem>> = dao.observeOnThisDay(todayMonthDay)
        .map { entities -> entities.map { MediaEntityMapper.toDomain(it, drawables) } }
        .flowOn(Dispatchers.Default)

    override val duplicateItemsFlow: Flow<List<MediaItem>> = combine(
        dao.observeDuplicateCandidates(),
        indexedDeviceCount,
        seedItems,
    ) { roomDups, deviceCount, seeds ->
        if (deviceCount > 0) {
            roomDups.map { entity ->
                MediaEntityMapper.toDomain(entity, drawables).copy(
                    isDuplicateGroupMember = true,
                    duplicateGroupId = "dup_${entity.bucketId}_${entity.sizeBytes}",
                )
            }
        } else {
            seeds.filter { it.isDuplicateGroupMember && !it.isTrashed }
        }
    }.flowOn(Dispatchers.Default)

    override val storageStatsFlow: Flow<StorageBreakdownStats> = combine(
        dao.observeStorageBreakdown(),
        dao.observeDuplicateCandidates(),
        indexedDeviceCount,
    ) { row, roomDups, deviceCount ->
        if (deviceCount > 0) {
            val dupReclaim = if (roomDups.size > 1) {
                roomDups.drop(1).sumOf { it.sizeBytes }
            } else {
                0L
            }
            StorageBreakdownStats(
                photosBytes = row.photosBytes,
                videosBytes = row.videosBytes,
                rawBytes = row.rawBytes,
                screenshotsBytes = row.screenshotsBytes,
                duplicateCount = roomDups.size,
                duplicateReclaimableBytes = dupReclaim,
                isLiveFromDevice = true,
            )
        } else {
            StorageBreakdownStats(isLiveFromDevice = false)
        }
    }.flowOn(Dispatchers.Default)

    override val memoriesFlow: Flow<List<MemoryCardData>> = combine(
        dao.observeOnThisDay(todayMonthDay),
        dao.observeScreenshots(),
        dao.observeLargeVideos(),
        dao.observeDuplicateCandidates(),
        indexedDeviceCount,
    ) { onThisDay, screenshots, largeVideos, duplicates, deviceCount ->
        if (deviceCount == 0) {
            memories
        } else {
            val screenshotsBytes = screenshots.sumOf { it.sizeBytes }
            val largeVideosBytes = largeVideos.sumOf { it.sizeBytes }
            listOf(
                MemoryCardData(
                    id = "mem_on_this_day",
                    title = "On This Day",
                    metricLabel = "${onThisDay.size} items",
                    accentHex = 0xFF60A5FA,
                    targetAlbumKey = "On This Day",
                    fallbackRes = drawables.coastalCliff,
                    preferLocalRes = true,
                ),
                MemoryCardData(
                    id = "mem_screenshots",
                    title = "Screenshots",
                    metricLabel = if (screenshots.isEmpty()) "0 items" else formatCompactBytes(screenshotsBytes),
                    accentHex = 0xFFAAAAB8,
                    targetAlbumKey = "Screenshots",
                    fallbackRes = drawables.mountainMist,
                    preferLocalRes = true,
                ),
                MemoryCardData(
                    id = "mem_large_videos",
                    title = "Large Videos",
                    metricLabel = if (largeVideos.isEmpty()) "0 >100 MB" else formatCompactBytes(largeVideosBytes),
                    accentHex = 0xFFF59E0B,
                    targetAlbumKey = "Large Videos",
                    fallbackRes = drawables.surfAction,
                    preferLocalRes = true,
                ),
                MemoryCardData(
                    id = "mem_duplicates",
                    title = "Duplicates",
                    metricLabel = "${duplicates.size} items",
                    accentHex = 0xFFF59E0B,
                    targetAlbumKey = "DUPLICATES",
                    isCleanupTarget = true,
                    fallbackRes = drawables.neonStreet,
                    preferLocalRes = true,
                ),
            )
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun searchFtsIds(query: String): Set<String>? = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext null
        val total = dao.countAll()
        if (total == 0) return@withContext null

        val db = database.openHelper.writableDatabase
        val rawIds = MediaFtsIndex.searchIds(db, trimmed)
        rawIds.map { MediaEntityMapper.domainIdFromEntityId(it) }.toSet()
    }

    override fun updateItems(transform: (List<MediaItem>) -> List<MediaItem>) {
        seedItems.update(transform)
    }

    override suspend fun syncIncremental(
        permissionState: MediaPermissionState,
        latestSelectionOnly: Boolean,
        forceFullReconcile: Boolean,
    ): SyncStatus {
        val status = synchronizer.sync(
            permissionState = permissionState,
            latestSelectionOnly = latestSelectionOnly,
            forceFullReconcile = forceFullReconcile,
        )
        // Ensure FTS5 virtual table is populated if rows already existed in WAL prior to Phase 4 upgrade
        if (status.totalIndexedCount > 0 && status.lastDeltaCount == 0) {
            withContext(Dispatchers.IO) {
                val db = database.openHelper.writableDatabase
                MediaFtsIndex.ensureCreated(db)
                val ftsCount = runCatching {
                    db.query("SELECT COUNT(*) FROM media_fts").use { c ->
                        if (c.moveToFirst()) c.getInt(0) else 0
                    }
                }.getOrDefault(0)
                if (ftsCount == 0) {
                    MediaFtsIndex.rebuildAll(db, dao.getAllSnapshot())
                }
            }
        }
        return status
    }

    override suspend fun persistFavorite(id: String, isFavorite: Boolean) {
        val entityId = MediaEntityMapper.entityIdFromDomainId(id)
        if (entityId != null) {
            withContext(Dispatchers.IO) { dao.updateFavorite(entityId, isFavorite) }
        } else {
            seedItems.update { list -> list.map { if (it.id == id) it.copy(isFavorite = isFavorite) else it } }
        }
    }

    override suspend fun persistTrashed(id: String, isTrashed: Boolean) {
        val entityId = MediaEntityMapper.entityIdFromDomainId(id)
        if (entityId != null) {
            withContext(Dispatchers.IO) { dao.updateTrashed(entityId, isTrashed) }
        } else {
            seedItems.update { list -> list.map { if (it.id == id) it.copy(isTrashed = isTrashed) else it } }
        }
    }

    override suspend fun persistInVault(id: String, isInVault: Boolean) {
        val entityId = MediaEntityMapper.entityIdFromDomainId(id)
        if (entityId != null) {
            withContext(Dispatchers.IO) { dao.updateInVault(entityId, isInVault) }
        } else {
            seedItems.update { list ->
                list.map {
                    if (it.id == id) {
                        it.copy(
                            isInVault = isInVault,
                            sectionKey = if (isInVault) "Encrypted Vault" else "Today",
                            sectionSubtitle = if (isInVault) "AES-256-GCM" else "LOCAL",
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    override suspend fun persistUriAndVaultState(id: String, newUri: String?, isInVault: Boolean) {
        val entityId = MediaEntityMapper.entityIdFromDomainId(id)
        if (entityId != null) {
            withContext(Dispatchers.IO) {
                if (!newUri.isNullOrBlank()) {
                    check(dao.updateUriAndInVault(entityId, newUri, isInVault) == 1) { "Media index row not found" }
                } else {
                    dao.updateInVault(entityId, isInVault)
                }
            }
        } else {
            seedItems.update { list ->
                list.map {
                    if (it.id == id) {
                        it.copy(
                            contentUri = newUri ?: it.contentUri,
                            isInVault = isInVault,
                            isTrashed = false,
                            sectionKey = if (isInVault) "Encrypted Vault" else "Today",
                            sectionSubtitle = if (isInVault) "AES-256-GCM" else "LOCAL",
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    override suspend fun persistImportedEntities(
        entities: List<com.obsidianlens.core.mediaindex.db.MediaIndexEntity>,
    ) {
        if (entities.isEmpty()) return
        withContext(Dispatchers.IO) {
            dao.upsertAll(entities)
            MediaFtsIndex.upsertEntries(database.openHelper.writableDatabase, entities)
        }
    }

    override suspend fun persistTags(id: String, tags: List<String>) {
        val entityId = MediaEntityMapper.entityIdFromDomainId(id)
        if (entityId != null) {
            withContext(Dispatchers.IO) {
                dao.updateTags(entityId, MediaEntityMapper.encodeTags(tags))
                dao.getById(entityId)?.let { updated ->
                    MediaFtsIndex.upsertEntries(database.openHelper.writableDatabase, listOf(updated))
                }
            }
        } else {
            seedItems.update { list -> list.map { if (it.id == id) it.copy(tags = tags) else it } }
        }
    }

    override suspend fun persistAdjustments(id: String, adjustments: EditAdjustments) {
        val entityId = MediaEntityMapper.entityIdFromDomainId(id)
        if (entityId != null) {
            withContext(Dispatchers.IO) {
                val current = dao.getById(entityId) ?: return@withContext
                val updatedExif = MediaEntityMapper.updateExifAdjustments(current.exifJson, adjustments)
                dao.updateExifJson(entityId, updatedExif)
                MediaFtsIndex.upsertEntries(
                    database.openHelper.writableDatabase,
                    listOf(current.copy(exifJson = updatedExif)),
                )
            }
        } else {
            seedItems.update { list ->
                list.map { if (it.id == id) it.copy(editAdjustments = adjustments) else it }
            }
        }
    }

    override suspend fun deletePermanently(ids: Set<String>) {
        val roomIds = ids.mapNotNull { MediaEntityMapper.entityIdFromDomainId(it) }
        if (roomIds.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val db = database.openHelper.writableDatabase
                roomIds.chunked(500).forEach { batch ->
                    dao.deleteByIds(batch)
                    MediaFtsIndex.deleteByIds(db, batch)
                }
            }
        }
        seedItems.update { list -> list.filterNot { it.id in ids } }
    }

    companion object {
        private const val TIMELINE_PAGE_SIZE = 90
        private const val TIMELINE_PREFETCH_DISTANCE = 180
        private const val TIMELINE_INITIAL_LOAD_SIZE = 180
        private const val TIMELINE_MAX_IN_MEMORY_SIZE = 600

        fun formatCompactBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes / (1024.0 * 1024.0)
            val gb = mb / 1024.0
            return when {
                gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
                mb >= 1.0 -> String.format(Locale.US, "%.0f MB", mb)
                else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            }
        }

        fun create(
            context: android.content.Context,
            drawables: BundledMediaDrawables,
            offlineOnly: Boolean = true,
        ): RoomMediaIndexRepository {
            val appContext = context.applicationContext
            val database = MediaIndexDatabase.getInstance(appContext)
            val dao = database.mediaIndexDao()
            val synchronizer = MediaStoreDeltaSynchronizer(
                context = appContext,
                dao = dao,
                onUpserted = { batch ->
                    MediaFtsIndex.upsertEntries(database.openHelper.writableDatabase, batch)
                },
                onDeleted = { ids ->
                    MediaFtsIndex.deleteByIds(database.openHelper.writableDatabase, ids)
                },
            )
            return RoomMediaIndexRepository(
                database = database,
                dao = dao,
                synchronizer = synchronizer,
                drawables = drawables,
                offlineOnly = offlineOnly,
            )
        }
    }
}

class LocalMediaIndexRepository(
    drawables: BundledMediaDrawables,
    offlineOnly: Boolean = true,
) : MediaIndexRepository {

    private val _items = MutableStateFlow(SeedGalleryFactory.createItems(drawables, offlineOnly))
    override val items: Flow<List<MediaItem>> = _items.asStateFlow()
    override val timelinePagingFlow: Flow<PagingData<TimelineGridEntry>> = _items.map { list ->
        PagingData.from(TimelineDateIndex.buildSeedEntries(list))
    }
    override val timelineDateIndex: Flow<TimelineDateIndex> = _items.map { list ->
        TimelineDateIndex.fromMediaItems(list)
    }
    override val indexedDeviceCount: Flow<Int> = MutableStateFlow(0)
    override val syncStatus: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus())

    override val memories: List<MemoryCardData> =
        SeedGalleryFactory.createMemories(drawables, offlineOnly)

    override val memoriesFlow: Flow<List<MemoryCardData>> = MutableStateFlow(memories)
    override val storageStatsFlow: Flow<StorageBreakdownStats> = MutableStateFlow(StorageBreakdownStats())
    override val duplicateItemsFlow: Flow<List<MediaItem>> = _items.map { list ->
        list.filter { it.isDuplicateGroupMember && !it.isTrashed }
    }
    override val onThisDayItemsFlow: Flow<List<MediaItem>> = _items.map { list ->
        list.filter { it.sectionKey == "Today" && !it.isTrashed && !it.isInVault }
    }
    override val ftsEngineLabel: String = "FTS5"

    override fun updateItems(transform: (List<MediaItem>) -> List<MediaItem>) {
        _items.update(transform)
    }

    override suspend fun searchFtsIds(query: String): Set<String>? = null

    override suspend fun syncIncremental(
        permissionState: MediaPermissionState,
        latestSelectionOnly: Boolean,
        forceFullReconcile: Boolean,
    ): SyncStatus = syncStatus.value

    override suspend fun persistFavorite(id: String, isFavorite: Boolean) {
        updateItems { list -> list.map { if (it.id == id) it.copy(isFavorite = isFavorite) else it } }
    }

    override suspend fun persistTrashed(id: String, isTrashed: Boolean) {
        updateItems { list -> list.map { if (it.id == id) it.copy(isTrashed = isTrashed) else it } }
    }

    override suspend fun persistInVault(id: String, isInVault: Boolean) {
        updateItems { list -> list.map { if (it.id == id) it.copy(isInVault = isInVault) else it } }
    }

    override suspend fun persistUriAndVaultState(id: String, newUri: String?, isInVault: Boolean) {
        updateItems { list ->
            list.map {
                if (it.id == id) {
                    it.copy(contentUri = newUri ?: it.contentUri, isInVault = isInVault, isTrashed = false)
                } else {
                    it
                }
            }
        }
    }

    override suspend fun persistImportedEntities(
        entities: List<com.obsidianlens.core.mediaindex.db.MediaIndexEntity>,
    ) {
        // No-op in in-memory preview repository
    }

    override suspend fun persistTags(id: String, tags: List<String>) {
        updateItems { list -> list.map { if (it.id == id) it.copy(tags = tags) else it } }
    }

    override suspend fun persistAdjustments(id: String, adjustments: EditAdjustments) {
        updateItems { list -> list.map { if (it.id == id) it.copy(editAdjustments = adjustments) else it } }
    }

    override suspend fun deletePermanently(ids: Set<String>) {
        updateItems { list -> list.filterNot { it.id in ids } }
    }
}

object SeedGalleryFactory {

    val pinnedFolderSpecs: List<Triple<String, MediaFormatBadge, String>> = listOf(
        Triple("Camera", MediaFormatBadge.RAW, "1,428"),
        Triple("Street Night", MediaFormatBadge.JXL, "312"),
        Triple("Coastline", MediaFormatBadge.RAW, "184"),
        Triple("Portraits", MediaFormatBadge.NONE, "96"),
        Triple("Architecture", MediaFormatBadge.JXL, "74"),
        Triple("Botanical", MediaFormatBadge.NONE, "41"),
    )

    fun createMemories(
        drawables: BundledMediaDrawables,
        offlineOnly: Boolean = true,
    ): List<MemoryCardData> = listOf(
        MemoryCardData(
            id = "mem_on_this_day",
            title = "On This Day",
            metricLabel = "14 items",
            accentHex = 0xFF60A5FA,
            targetAlbumKey = "Coastline",
            fallbackRes = drawables.coastalCliff,
            preferLocalRes = offlineOnly,
        ),
        MemoryCardData(
            id = "mem_screenshots",
            title = "Screenshots",
            metricLabel = "86 MB",
            accentHex = 0xFFAAAAB8,
            targetAlbumKey = "Screenshots",
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        MemoryCardData(
            id = "mem_large_videos",
            title = "Large Videos",
            metricLabel = "2.4 GB",
            accentHex = 0xFFF59E0B,
            targetAlbumKey = "Videos",
            fallbackRes = drawables.surfAction,
            preferLocalRes = offlineOnly,
        ),
        MemoryCardData(
            id = "mem_duplicates",
            title = "Duplicates",
            metricLabel = "12 items",
            accentHex = 0xFFF59E0B,
            targetAlbumKey = "DUPLICATES",
            isCleanupTarget = true,
            fallbackRes = drawables.neonStreet,
            preferLocalRes = offlineOnly,
        ),
    )

    fun createItems(
        drawables: BundledMediaDrawables,
        offlineOnly: Boolean = true,
    ): List<MediaItem> = listOf(
        // Today (DEC 26)
        MediaItem(
            id = "m1",
            title = "Coastal cliff at golden hour",
            fileName = "IMG_20261226_174208.dng",
            folderPath = "/DCIM/Camera/2026-12/",
            albumName = "Camera",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • 17:42",
            formatSummary = "DNG • 12 MP • Ultra HDR",
            fileSizeLabel = "4.2 MB",
            sizeBytesMb = 4.2f,
            dimensions = "4032 × 3024",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/1.8",
            shutterSpeed = "1/250s",
            iso = "ISO 125",
            focalLength = "24mm",
            locationName = "KwaDukuza, ZA",
            coordinates = "29.3282° S, 31.2940° E",
            badge = MediaFormatBadge.RAW,
            isHdr = true,
            isRaw = true,
            isFavorite = true,
            isDuplicateGroupMember = true,
            duplicateGroupId = "burst_cliff",
            tags = listOf("golden-hour", "coastal-raw"),
            dominantColor = ColorTag.AMBER,
            fallbackRes = drawables.coastalCliff,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m2",
            title = "Surfer carving ocean wave",
            fileName = "VID_20261226_161804.mp4",
            folderPath = "/DCIM/Coastline/",
            albumName = "Coastline",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • 16:18",
            formatSummary = "MP4 • 4K 60fps • 10-bit",
            fileSizeLabel = "148.6 MB",
            sizeBytesMb = 148.6f,
            dimensions = "3840 × 2160",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/2.2",
            shutterSpeed = "1/1000s",
            iso = "ISO 80",
            focalLength = "48mm",
            locationName = "Ballito Bay, ZA",
            coordinates = "29.5391° S, 31.2144° E",
            badge = MediaFormatBadge.VIDEO_4K,
            isVideo = true,
            videoDurationSeconds = 42,
            isHdr = true,
            tags = listOf("surf", "ocean", "action"),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.surfAction,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m3",
            title = "Espresso golden hour study",
            fileName = "IMG_20261226_091233.jpg",
            folderPath = "/DCIM/Camera/2026-12/",
            albumName = "Camera",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • 09:12",
            formatSummary = "JPG • 12.5 MP • Ultra HDR",
            fileSizeLabel = "3.8 MB",
            sizeBytesMb = 3.8f,
            dimensions = "4080 × 3072",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/1.7",
            shutterSpeed = "1/60s",
            iso = "ISO 400",
            focalLength = "50mm",
            locationName = "Umhlanga, ZA",
            coordinates = "29.7279° S, 31.0844° E",
            badge = MediaFormatBadge.HDR,
            isHdr = true,
            tags = listOf("coffee", "macro"),
            dominantColor = ColorTag.AMBER,
            fallbackRes = drawables.coastalCliff,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m4",
            title = "Alpine ridge foliage",
            fileName = "IMG_20261226_084419.heic",
            folderPath = "/Pictures/Botanical/",
            albumName = "Botanical",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • 08:44",
            formatSummary = "HEIC • 12 MP • sRGB",
            fileSizeLabel = "2.1 MB",
            sizeBytesMb = 2.1f,
            dimensions = "4032 × 3024",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/2.0",
            shutterSpeed = "1/125s",
            iso = "ISO 200",
            focalLength = "35mm",
            locationName = "Durban Botanic, ZA",
            coordinates = "29.8468° S, 31.0067° E",
            badge = MediaFormatBadge.NONE,
            tags = listOf("foliage", "emerald"),
            dominantColor = ColorTag.EMERALD,
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m5",
            title = "Neon rain portrait",
            fileName = "MVIMG_20261226_075510.jpg",
            folderPath = "/DCIM/Portraits/",
            albumName = "Portraits",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • 07:55",
            formatSummary = "MP • 12 MP • Motion Photo",
            fileSizeLabel = "6.4 MB",
            sizeBytesMb = 6.4f,
            dimensions = "3024 × 4032",
            cameraDevice = "Leica Q3",
            aperture = "f/1.7",
            shutterSpeed = "1/320s",
            iso = "ISO 100",
            focalLength = "28mm",
            locationName = "Studio Four, CPT",
            coordinates = "33.9249° S, 18.4241° E",
            badge = MediaFormatBadge.MOTION,
            isAnimated = true,
            isFavorite = true,
            tags = listOf("portrait", "studio"),
            dominantColor = ColorTag.CRIMSON,
            fallbackRes = drawables.neonStreet,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m6",
            title = "Harbor dusk horizon",
            fileName = "IMG_20261226_063002.jxl",
            folderPath = "/DCIM/Architecture/",
            albumName = "Architecture",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • 06:30",
            formatSummary = "JXL • 24 MP • Lossless",
            fileSizeLabel = "7.9 MB",
            sizeBytesMb = 7.9f,
            dimensions = "6000 × 4000",
            cameraDevice = "Sony A7C II",
            aperture = "f/4.0",
            shutterSpeed = "1/160s",
            iso = "ISO 100",
            focalLength = "35mm",
            locationName = "Cape Harbor, ZA",
            coordinates = "33.9036° S, 18.4216° E",
            badge = MediaFormatBadge.JXL,
            tags = listOf("skyline", "blue-hour"),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.surfAction,
            preferLocalRes = offlineOnly,
        ),
        // Yesterday (DEC 25)
        MediaItem(
            id = "m7",
            title = "Neon street reflections",
            fileName = "IMG_20261225_221409.dng",
            folderPath = "/DCIM/StreetNight/",
            albumName = "Street Night",
            sectionKey = "Yesterday",
            sectionSubtitle = "DEC 25",
            timestampLabel = "Dec 25 • 22:14",
            formatSummary = "DNG • 16 MP • RAW",
            fileSizeLabel = "24.8 MB",
            sizeBytesMb = 24.8f,
            dimensions = "4624 × 3472",
            cameraDevice = "Sony A7C II",
            aperture = "f/1.4",
            shutterSpeed = "1/80s",
            iso = "ISO 1600",
            focalLength = "35mm",
            locationName = "Shinjuku, JP",
            coordinates = "35.6938° N, 139.7034° E",
            badge = MediaFormatBadge.RAW,
            isRaw = true,
            isFavorite = true,
            tags = listOf("neon", "night", "rain"),
            dominantColor = ColorTag.AMETHYST,
            fallbackRes = drawables.neonStreet,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m8",
            title = "Glass tower reference capture",
            fileName = "Screenshot_20261225_183211.png",
            folderPath = "/Pictures/Screenshots/",
            albumName = "Screenshots",
            sectionKey = "Yesterday",
            sectionSubtitle = "DEC 25",
            timestampLabel = "Dec 25 • 18:32",
            formatSummary = "PNG • 6 MP • Display P3",
            fileSizeLabel = "2.9 MB",
            sizeBytesMb = 2.9f,
            dimensions = "1440 × 3120",
            cameraDevice = "System Capture",
            aperture = "—",
            shutterSpeed = "—",
            iso = "—",
            focalLength = "—",
            locationName = "Local Capture",
            coordinates = "0.0000° N, 0.0000° E",
            badge = MediaFormatBadge.NONE,
            isScreenshot = true,
            tags = emptyList(),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m9",
            title = "Mountain mist ridge",
            fileName = "IMG_20261225_061945.jpg",
            folderPath = "/DCIM/Camera/2026-12/",
            albumName = "Camera",
            sectionKey = "Yesterday",
            sectionSubtitle = "DEC 25",
            timestampLabel = "Dec 25 • 06:19",
            formatSummary = "JPG • 12 MP • Ultra HDR",
            fileSizeLabel = "5.4 MB",
            sizeBytesMb = 5.4f,
            dimensions = "3024 × 4032",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/2.8",
            shutterSpeed = "1/125s",
            iso = "ISO 200",
            focalLength = "70mm",
            locationName = "Drakensberg, ZA",
            coordinates = "29.3760° S, 29.4090° E",
            badge = MediaFormatBadge.HDR,
            isHdr = true,
            isFavorite = true,
            tags = listOf("mountains", "twilight"),
            dominantColor = ColorTag.AMETHYST,
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        // Dec 2026
        MediaItem(
            id = "m10",
            title = "Twilight swell study",
            fileName = "IMG_20261220_190421.jxl",
            folderPath = "/DCIM/Architecture/",
            albumName = "Architecture",
            sectionKey = "Dec 2026",
            sectionSubtitle = "148 ITEMS",
            timestampLabel = "Dec 20 • 19:04",
            formatSummary = "JXL • 24 MP • Lossless",
            fileSizeLabel = "8.1 MB",
            sizeBytesMb = 8.1f,
            dimensions = "6000 × 4000",
            cameraDevice = "Sony A7C II",
            aperture = "f/5.6",
            shutterSpeed = "1/15s",
            iso = "ISO 100",
            focalLength = "24mm",
            locationName = "Harbor View, ZA",
            coordinates = "33.9061° S, 18.4201° E",
            badge = MediaFormatBadge.NONE,
            tags = listOf("architecture", "dusk"),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.surfAction,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m11",
            title = "Coastal horizon burst",
            fileName = "IMG_20261220_174210_BURST2.dng",
            folderPath = "/DCIM/Coastline/",
            albumName = "Coastline",
            sectionKey = "Dec 2026",
            sectionSubtitle = "148 ITEMS",
            timestampLabel = "Dec 20 • 17:42",
            formatSummary = "DNG • 12 MP • Burst #2",
            fileSizeLabel = "4.1 MB",
            sizeBytesMb = 4.1f,
            dimensions = "4032 × 3024",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/1.8",
            shutterSpeed = "1/250s",
            iso = "ISO 125",
            focalLength = "24mm",
            locationName = "KwaDukuza, ZA",
            coordinates = "29.3282° S, 31.2940° E",
            badge = MediaFormatBadge.NONE,
            isRaw = true,
            isDuplicateGroupMember = true,
            duplicateGroupId = "burst_cliff",
            tags = emptyList(),
            dominantColor = ColorTag.AMBER,
            fallbackRes = drawables.coastalCliff,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m12",
            title = "Alleyway neon reflection",
            fileName = "IMG_20261218_231002.jxl",
            folderPath = "/DCIM/StreetNight/",
            albumName = "Street Night",
            sectionKey = "Dec 2026",
            sectionSubtitle = "148 ITEMS",
            timestampLabel = "Dec 18 • 23:10",
            formatSummary = "JXL • 16 MP • Ultra HDR",
            fileSizeLabel = "6.7 MB",
            sizeBytesMb = 6.7f,
            dimensions = "4624 × 3472",
            cameraDevice = "Sony A7C II",
            aperture = "f/1.4",
            shutterSpeed = "1/60s",
            iso = "ISO 1250",
            focalLength = "35mm",
            locationName = "Shinjuku, JP",
            coordinates = "35.6938° N, 139.7034° E",
            badge = MediaFormatBadge.NONE,
            isHdr = true,
            isDuplicateGroupMember = true,
            duplicateGroupId = "burst_neon",
            tags = listOf("cyberpunk", "night"),
            dominantColor = ColorTag.AMETHYST,
            fallbackRes = drawables.neonStreet,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m13",
            title = "Golden cliff surf sequence",
            fileName = "VID_20261215_165011.mp4",
            folderPath = "/DCIM/Coastline/",
            albumName = "Coastline",
            sectionKey = "Dec 2026",
            sectionSubtitle = "148 ITEMS",
            timestampLabel = "Dec 15 • 16:50",
            formatSummary = "MP4 • 4K HDR • 60fps",
            fileSizeLabel = "212.4 MB",
            sizeBytesMb = 212.4f,
            dimensions = "3840 × 2160",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/2.2",
            shutterSpeed = "1/500s",
            iso = "ISO 100",
            focalLength = "48mm",
            locationName = "Ballito Bay, ZA",
            coordinates = "29.5391° S, 31.2144° E",
            badge = MediaFormatBadge.VIDEO_HD,
            isVideo = true,
            videoDurationSeconds = 78,
            isHdr = true,
            tags = listOf("ocean", "video"),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.surfAction,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m14",
            title = "Highland fog study",
            fileName = "IMG_20261212_055210.dng",
            folderPath = "/DCIM/Camera/2026-12/",
            albumName = "Camera",
            sectionKey = "Dec 2026",
            sectionSubtitle = "148 ITEMS",
            timestampLabel = "Dec 12 • 05:52",
            formatSummary = "DNG • 24 MP • RAW",
            fileSizeLabel = "28.3 MB",
            sizeBytesMb = 28.3f,
            dimensions = "6000 × 4000",
            cameraDevice = "Leica Q3",
            aperture = "f/4.0",
            shutterSpeed = "1/200s",
            iso = "ISO 100",
            focalLength = "28mm",
            locationName = "Drakensberg, ZA",
            coordinates = "29.3760° S, 29.4090° E",
            badge = MediaFormatBadge.RAW,
            isRaw = true,
            tags = listOf("mist", "landscape"),
            dominantColor = ColorTag.AMETHYST,
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "m15",
            title = "Settings reference capture",
            fileName = "Screenshot_20261210_142004.png",
            folderPath = "/Pictures/Screenshots/",
            albumName = "Screenshots",
            sectionKey = "Dec 2026",
            sectionSubtitle = "148 ITEMS",
            timestampLabel = "Dec 10 • 14:20",
            formatSummary = "PNG • 4.5 MP • sRGB",
            fileSizeLabel = "1.8 MB",
            sizeBytesMb = 1.8f,
            dimensions = "1440 × 3120",
            cameraDevice = "System Capture",
            aperture = "—",
            shutterSpeed = "—",
            iso = "—",
            focalLength = "—",
            locationName = "Local Capture",
            coordinates = "0.0000° N, 0.0000° E",
            badge = MediaFormatBadge.SCREENSHOT,
            isScreenshot = true,
            tags = emptyList(),
            dominantColor = ColorTag.EMERALD,
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        // Encrypted Vault items
        MediaItem(
            id = "v1",
            title = "Private studio master",
            fileName = "VAULT_89a1f2.enc",
            folderPath = "/Android/data/obsidian/vault/",
            albumName = "Vault",
            sectionKey = "Encrypted Vault",
            sectionSubtitle = "AES-256-GCM",
            timestampLabel = "Dec 24 • 21:05",
            formatSummary = "ENC • DNG • AES-256-GCM",
            fileSizeLabel = "18.4 MB",
            sizeBytesMb = 18.4f,
            dimensions = "4032 × 3024",
            cameraDevice = "Leica Q3",
            aperture = "f/1.7",
            shutterSpeed = "1/125s",
            iso = "ISO 400",
            focalLength = "28mm",
            locationName = "Metadata Scrubbed",
            coordinates = "Redacted",
            badge = MediaFormatBadge.RAW,
            isRaw = true,
            isInVault = true,
            tags = listOf("encrypted", "private"),
            dominantColor = ColorTag.AMETHYST,
            fallbackRes = drawables.neonStreet,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "v2",
            title = "Encrypted ridge archive",
            fileName = "VAULT_44c9b0.enc",
            folderPath = "/Android/data/obsidian/vault/",
            albumName = "Vault",
            sectionKey = "Encrypted Vault",
            sectionSubtitle = "AES-256-GCM",
            timestampLabel = "Dec 19 • 06:12",
            formatSummary = "ENC • JXL • AES-256-GCM",
            fileSizeLabel = "9.2 MB",
            sizeBytesMb = 9.2f,
            dimensions = "6000 × 4000",
            cameraDevice = "Sony A7C II",
            aperture = "f/2.8",
            shutterSpeed = "1/250s",
            iso = "ISO 100",
            focalLength = "35mm",
            locationName = "Metadata Scrubbed",
            coordinates = "Redacted",
            badge = MediaFormatBadge.JXL,
            isInVault = true,
            tags = listOf("encrypted"),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.mountainMist,
            preferLocalRes = offlineOnly,
        ),
        MediaItem(
            id = "v3",
            title = "Confidential dusk study",
            fileName = "VAULT_11d3e7.enc",
            folderPath = "/Android/data/obsidian/vault/",
            albumName = "Vault",
            sectionKey = "Encrypted Vault",
            sectionSubtitle = "AES-256-GCM",
            timestampLabel = "Dec 04 • 18:48",
            formatSummary = "ENC • DNG • AES-256-GCM",
            fileSizeLabel = "14.1 MB",
            sizeBytesMb = 14.1f,
            dimensions = "4032 × 3024",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/1.8",
            shutterSpeed = "1/200s",
            iso = "ISO 100",
            focalLength = "24mm",
            locationName = "Metadata Scrubbed",
            coordinates = "Redacted",
            badge = MediaFormatBadge.HDR,
            isHdr = true,
            isInVault = true,
            tags = listOf("encrypted", "archive"),
            dominantColor = ColorTag.AMBER,
            fallbackRes = drawables.coastalCliff,
            preferLocalRes = offlineOnly,
        ),
        // Recycle Bin item
        MediaItem(
            id = "t1",
            title = "Blurry harbor test frame",
            fileName = "IMG_20261209_182214.jpg",
            folderPath = "/.trash/",
            albumName = "Camera",
            sectionKey = "Recycle Bin",
            sectionSubtitle = "30 DAYS LEFT",
            timestampLabel = "Dec 09 • 18:22",
            formatSummary = "JPG • 12 MP",
            fileSizeLabel = "2.7 MB",
            sizeBytesMb = 2.7f,
            dimensions = "4032 × 3024",
            cameraDevice = "Pixel 9 Pro",
            aperture = "f/1.8",
            shutterSpeed = "1/15s",
            iso = "ISO 800",
            focalLength = "24mm",
            locationName = "Cape Harbor, ZA",
            coordinates = "33.9036° S, 18.4216° E",
            badge = MediaFormatBadge.NONE,
            isTrashed = true,
            tags = emptyList(),
            dominantColor = ColorTag.SAPPHIRE,
            fallbackRes = drawables.surfAction,
            preferLocalRes = offlineOnly,
        ),
    )
}
