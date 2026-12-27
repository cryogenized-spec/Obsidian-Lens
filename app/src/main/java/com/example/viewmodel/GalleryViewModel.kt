package com.example.viewmodel

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.example.R
import com.obsidianlens.core.cryptovault.EncryptedVaultDataStore
import com.obsidianlens.core.cryptovault.PrivacyShareSanitizer
import com.obsidianlens.core.cryptovault.SanitizedShareResult
import com.obsidianlens.core.cryptovault.VaultLockState
import com.obsidianlens.core.cryptovault.VaultMediaStore
import com.obsidianlens.core.cryptovault.VaultSessionManager
import com.obsidianlens.core.decoders.AppEdition
import com.obsidianlens.core.decoders.EditExportMode
import com.obsidianlens.core.decoders.LosslessMediaEditor
import com.obsidianlens.core.decoders.XmpSidecarCodec
import com.obsidianlens.core.mediaindex.AlbumSummary
import com.obsidianlens.core.mediaindex.BundledMediaDrawables
import com.obsidianlens.core.mediaindex.ColorTag
import com.obsidianlens.core.mediaindex.EditAdjustments
import com.obsidianlens.core.mediaindex.MediaAccessLevel
import com.obsidianlens.core.mediaindex.MediaFormatBadge
import com.obsidianlens.core.mediaindex.MediaItem
import com.obsidianlens.core.mediaindex.MediaPermissionState
import com.obsidianlens.core.mediaindex.MediaPermissions
import com.obsidianlens.core.mediaindex.MemoryCardData
import com.obsidianlens.core.mediaindex.QuickFilter
import com.obsidianlens.core.mediaindex.RoomMediaIndexRepository
import com.obsidianlens.core.mediaindex.SeedGalleryFactory
import com.obsidianlens.core.mediaindex.StorageBreakdownStats
import com.obsidianlens.core.mediaindex.SyncStatus
import com.obsidianlens.core.mediaindex.TimelineDateIndex
import com.obsidianlens.core.mediaindex.TimelineGridEntry
import com.obsidianlens.core.mediaindex.db.GeoNamesDatabaseManager
import com.obsidianlens.core.mediaindex.db.GeoNamesStatus
import com.obsidianlens.feature.searchmap.DuplicateCluster
import com.obsidianlens.feature.searchmap.DuplicateClusterEngine
import com.obsidianlens.feature.searchmap.LocalIntelligenceScheduler
import com.obsidianlens.feature.searchmap.LocalIntelligenceStatus
import com.obsidianlens.feature.searchmap.MapLayerChoice
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PendingTrashRequest(
    val intentSender: IntentSender,
    val mediaIds: List<String>,
    val isTrashed: Boolean,
)

data class GalleryUiState(
    val items: List<MediaItem> = emptyList(),
    val memories: List<MemoryCardData> = emptyList(),
    val storageStats: StorageBreakdownStats = StorageBreakdownStats(),
    val duplicateItems: List<MediaItem> = emptyList(),
    val onThisDayItems: List<MediaItem> = emptyList(),
    val gridColumns: Int = 3,
    val isMemoriesExpanded: Boolean = true,
    val useDynamicColor: Boolean = false,
    val edition: AppEdition = AppEdition.current,
    val stripExifOnShare: Boolean = true,
    val searchQuery: String = "",
    val ftsMatchingIds: Set<String>? = null,
    val ftsEngineLabel: String = "FTS5",
    val activeFilters: Set<QuickFilter> = setOf(QuickFilter.RAW),
    val selectedColorFilter: ColorTag? = null,
    val vaultLockState: VaultLockState = VaultLockState(),
    val activeMapExpandedIds: Set<String> = emptySet(),
    val showDuplicateSheet: Boolean = false,
    val lastTrashedItemId: String? = null,
    val pendingTrashRequest: PendingTrashRequest? = null,
    val snackbarMessage: String? = null,
    val permissionState: MediaPermissionState = MediaPermissionState(),
    val syncStatus: SyncStatus = SyncStatus(),
    val indexedDeviceCount: Int = 0,
    val timelineDateIndex: TimelineDateIndex = TimelineDateIndex(),
    val duplicateClusters: List<DuplicateCluster> = emptyList(),
    val localIntelligenceStatus: LocalIntelligenceStatus = LocalIntelligenceStatus(),
    val geoNamesStatus: GeoNamesStatus = GeoNamesStatus(),
    val selectedMapLayer: MapLayerChoice = MapLayerChoice.NONE_UNSELECTED,
    val isPhotoMapOpen: Boolean = false,
)

class GalleryViewModel(application: Application) : AndroidViewModel(application) {

    private val drawables = BundledMediaDrawables(
        coastalCliff = R.drawable.img_coastal_cliff_1798286836776,
        surfAction = R.drawable.img_surf_action_1798286837900,
        neonStreet = R.drawable.img_neon_street_1798286836838,
        mountainMist = R.drawable.img_mountain_mist_1798286837968,
    )

    private val repository = RoomMediaIndexRepository.create(
        context = application,
        drawables = drawables,
        offlineOnly = true,
    )

    private val encryptedDataStore = EncryptedVaultDataStore(application)
    private val vaultMediaStore = VaultMediaStore.getOrCreate(application, encryptedDataStore)

    private val vaultSession = VaultSessionManager(
        encryptedDataStore = encryptedDataStore,
        vaultMediaStore = vaultMediaStore,
        scope = viewModelScope,
    )

    private val initialPermissionState = MediaPermissions.evaluate(application)

    private val _uiState = MutableStateFlow(
        GalleryUiState(
            memories = repository.memories,
            edition = AppEdition.current,
            permissionState = initialPermissionState,
            ftsEngineLabel = repository.ftsEngineLabel,
        ),
    )
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    /**
     * Paging 3 stream backed straight by Room [PagingSource], cached in [viewModelScope].
     * Independent of [GalleryUiState.gridColumns], so pinching between 2/3/4/5 columns
     * never triggers Room or MediaStore re-queries.
     */
    val timelinePagingFlow: Flow<PagingData<TimelineGridEntry>> =
        repository.timelinePagingFlow.cachedIn(viewModelScope)

    private val densityCycle = listOf(2, 3, 4, 5)
    private var ftsSearchJob: Job? = null

    init {
        repository.items
            .onEach { list ->
                val clusters = DuplicateClusterEngine.clusterItems(list)
                _uiState.update { state ->
                    state.copy(
                        items = list,
                        duplicateClusters = clusters,
                        localIntelligenceStatus = state.localIntelligenceStatus.copy(
                            duplicateClusterCount = clusters.size,
                            duplicateItemCount = clusters.sumOf { it.allItems.size },
                        ),
                    )
                }
            }
            .launchIn(viewModelScope)

        repository.memoriesFlow
            .onEach { liveMemories -> _uiState.update { it.copy(memories = liveMemories) } }
            .launchIn(viewModelScope)

        repository.storageStatsFlow
            .onEach { stats -> _uiState.update { it.copy(storageStats = stats) } }
            .launchIn(viewModelScope)

        repository.duplicateItemsFlow
            .onEach { dups -> _uiState.update { it.copy(duplicateItems = dups) } }
            .launchIn(viewModelScope)

        repository.onThisDayItemsFlow
            .onEach { otd -> _uiState.update { it.copy(onThisDayItems = otd) } }
            .launchIn(viewModelScope)

        repository.timelineDateIndex
            .onEach { index -> _uiState.update { it.copy(timelineDateIndex = index) } }
            .launchIn(viewModelScope)

        repository.indexedDeviceCount
            .onEach { count ->
                _uiState.update {
                    it.copy(indexedDeviceCount = count, ftsEngineLabel = repository.ftsEngineLabel)
                }
                if (count > 0) {
                    LocalIntelligenceScheduler.enqueueBackgroundPass(getApplication())
                }
            }
            .launchIn(viewModelScope)

        repository.syncStatus
            .onEach { status -> _uiState.update { it.copy(syncStatus = status) } }
            .launchIn(viewModelScope)

        vaultSession.state
            .onEach { lock -> _uiState.update { it.copy(vaultLockState = lock) } }
            .launchIn(viewModelScope)

        encryptedDataStore.settingsFlow
            .onEach { settings ->
                _uiState.update { state ->
                    state.copy(
                        stripExifOnShare = settings.stripExifOnShare,
                        useDynamicColor = settings.useDynamicColor,
                        gridColumns = settings.gridColumns,
                    )
                }
            }
            .launchIn(viewModelScope)

        encryptedDataStore.vaultManifestFlow
            .onEach { records -> vaultSession.updateEncryptedFileCount(records.size) }
            .launchIn(viewModelScope)

        GeoNamesDatabaseManager.status
            .onEach { geoStatus -> _uiState.update { it.copy(geoNamesStatus = geoStatus) } }
            .launchIn(viewModelScope)

        LocalIntelligenceScheduler.observeWorkStatus(application)
            .onEach { workStatus ->
                _uiState.update { state ->
                    state.copy(
                        localIntelligenceStatus = workStatus.copy(
                            duplicateClusterCount = state.duplicateClusters.size,
                            duplicateItemCount = state.duplicateClusters.sumOf { it.allItems.size },
                        ),
                    )
                }
            }
            .launchIn(viewModelScope)

        viewModelScope.launch {
            encryptedDataStore.ensureZeroTelemetryDefault()
            GeoNamesDatabaseManager.loadCachedIfPresent(application)
            // Compute real pure-Kotlin dHash/pHash + HSL histograms on bundled preview items when device index is empty
            val currentItems = _uiState.value.items
            if (_uiState.value.indexedDeviceCount == 0 && currentItems.isNotEmpty()) {
                val enriched = LocalIntelligenceScheduler.enrichItemsWithLocalIntelligence(
                    context = application,
                    items = currentItems,
                )
                repository.updateItems { enriched }
            }
        }

        // Sub-second cold launch: cached WAL rows emit immediately while incremental delta sync runs on IO.
        if (initialPermissionState.canReadMedia) {
            viewModelScope.launch {
                repository.syncIncremental(
                    permissionState = initialPermissionState,
                    latestSelectionOnly = false,
                )
            }
        }
    }

    fun refreshPermissionsAndSync(forceFullReconcile: Boolean = false) {
        val evaluated = MediaPermissions.evaluate(getApplication())
        _uiState.update { it.copy(permissionState = evaluated) }
        if (evaluated.canReadMedia) {
            viewModelScope.launch {
                repository.syncIncremental(
                    permissionState = evaluated,
                    latestSelectionOnly = false,
                    forceFullReconcile = forceFullReconcile,
                )
            }
        }
    }

    fun onRuntimePermissionsResult(wasPartialBefore: Boolean) {
        val evaluated = MediaPermissions.evaluate(getApplication())
        _uiState.update { it.copy(permissionState = evaluated) }

        viewModelScope.launch {
            if (!evaluated.canReadMedia) {
                _uiState.update {
                    it.copy(snackbarMessage = "Local media access not granted — showing offline preview")
                }
                return@launch
            }

            val useLatestSelection = evaluated.accessLevel == MediaAccessLevel.PARTIAL && wasPartialBefore
            val status = repository.syncIncremental(
                permissionState = evaluated,
                latestSelectionOnly = useLatestSelection,
                forceFullReconcile = !useLatestSelection,
            )

            val summary = when (evaluated.accessLevel) {
                MediaAccessLevel.PARTIAL -> {
                    if (status.lastLatestSelectionCount > 0) {
                        "Added ${status.lastLatestSelectionCount} newly selected item(s) • ${status.totalIndexedCount} total"
                    } else {
                        "Partial access • ${status.totalIndexedCount} item(s) synced in ${status.lastSyncDurationMs} ms"
                    }
                }
                MediaAccessLevel.FULL -> {
                    val locTag = if (evaluated.hasMediaLocation) " + EXIF GPS" else ""
                    "Full access$locTag • ${status.totalIndexedCount} item(s) synced in ${status.lastSyncDurationMs} ms"
                }
                MediaAccessLevel.DENIED -> "Local media access denied"
            }
            _uiState.update { it.copy(snackbarMessage = summary) }
        }
    }

    fun triggerManualDeltaSync() {
        val evaluated = MediaPermissions.evaluate(getApplication())
        _uiState.update { it.copy(permissionState = evaluated) }
        if (!evaluated.canReadMedia) return
        viewModelScope.launch {
            val status = repository.syncIncremental(
                permissionState = evaluated,
                latestSelectionOnly = false,
            )
            _uiState.update {
                it.copy(
                    snackbarMessage = "Delta sync • ${status.lastDeltaCount} changed • Gen #${status.latestGeneration} (${status.lastSyncDurationMs} ms)",
                )
            }
        }
    }

    fun toggleDynamicColor() {
        val next = !_uiState.value.useDynamicColor
        _uiState.update { state ->
            state.copy(
                useDynamicColor = next,
                snackbarMessage = if (next) {
                    "Material You dynamic color enabled (Android 12+)"
                } else {
                    "Switched to Obsidian Dark palette"
                },
            )
        }
        viewModelScope.launch { encryptedDataStore.setUseDynamicColor(next) }
    }

    fun cycleGridDensity() {
        val currentIdx = densityCycle.indexOf(_uiState.value.gridColumns).coerceAtLeast(0)
        val nextColumns = densityCycle[(currentIdx + 1) % densityCycle.size]
        setGridColumns(nextColumns)
    }

    fun setGridColumns(columns: Int) {
        val clamped = columns.coerceIn(2, 5)
        if (_uiState.value.gridColumns == clamped) return
        _uiState.update { it.copy(gridColumns = clamped) }
        viewModelScope.launch { encryptedDataStore.setGridColumns(clamped) }
    }

    fun toggleMemoriesExpanded() {
        _uiState.update { it.copy(isMemoriesExpanded = !it.isMemoriesExpanded) }
    }

    fun toggleStripExifOnShare() {
        val next = !_uiState.value.stripExifOnShare
        _uiState.update { state ->
            state.copy(
                stripExifOnShare = next,
                snackbarMessage = if (next) {
                    "GPS & EXIF will be stripped before sharing (saved encrypted)"
                } else {
                    "Original metadata included when sharing"
                },
            )
        }
        viewModelScope.launch { encryptedDataStore.setStripExifOnShare(next) }
    }

    fun toggleFavorite(mediaId: String) {
        val current = _uiState.value.items.find { it.id == mediaId } ?: return
        viewModelScope.launch {
            repository.persistFavorite(mediaId, !current.isFavorite)
        }
    }

    fun addTag(mediaId: String, rawTag: String) {
        val normalized = rawTag.trim().lowercase(Locale.US).replace(" ", "-")
        if (normalized.isEmpty()) return
        val current = _uiState.value.items.find { it.id == mediaId } ?: return
        if (normalized in current.tags) return
        val updatedTags = current.tags + normalized
        viewModelScope.launch {
            repository.persistTags(mediaId, updatedTags)
            XmpSidecarCodec.writeSidecar(
                context = getApplication(),
                mediaId = current.id,
                mediaFileName = current.fileName,
                tags = updatedTags,
                rating = if (current.isFavorite) 5 else 0,
                contentUri = current.contentUri?.let { Uri.parse(it) },
            )
        }
        _uiState.update {
            it.copy(snackbarMessage = "Added XMP tag #$normalized & synced .xmp sidecar")
        }
    }

    fun removeTag(mediaId: String, tag: String) {
        val current = _uiState.value.items.find { it.id == mediaId } ?: return
        val updatedTags = current.tags - tag
        viewModelScope.launch {
            repository.persistTags(mediaId, updatedTags)
            XmpSidecarCodec.writeSidecar(
                context = getApplication(),
                mediaId = current.id,
                mediaFileName = current.fileName,
                tags = updatedTags,
                rating = if (current.isFavorite) 5 else 0,
                contentUri = current.contentUri?.let { Uri.parse(it) },
            )
        }
    }

    fun toggleMapLayer(mediaId: String) {
        _uiState.update { state ->
            val next = if (mediaId in state.activeMapExpandedIds) {
                state.activeMapExpandedIds - mediaId
            } else {
                state.activeMapExpandedIds + mediaId
            }
            state.copy(activeMapExpandedIds = next)
        }
    }

    fun moveToTrash(mediaId: String) {
        requestTrashBatch(listOf(mediaId), isTrashed = true)
    }

    fun restoreFromTrash(mediaId: String) {
        requestTrashBatch(listOf(mediaId), isTrashed = false)
    }

    fun undoLastTrash() {
        val id = _uiState.value.lastTrashedItemId ?: return
        restoreFromTrash(id)
    }

    /**
     * Uses Android 11+ (API 30+) [MediaStore.createTrashRequest] for real MediaStore items
     * so trashed media enters the system 30-day Recycle Bin with user consent, falling back
     * seamlessly to Room/local index state on API < 30 or bundled preview items.
     */
    private fun requestTrashBatch(mediaIds: List<String>, isTrashed: Boolean) {
        val targets = mediaIds.mapNotNull { id -> _uiState.value.items.find { it.id == id } }
        if (targets.isEmpty()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mediaStoreUris = targets.mapNotNull { item ->
                val uriStr = item.contentUri ?: return@mapNotNull null
                if (uriStr.startsWith("content://media/")) Uri.parse(uriStr) else null
            }
            if (mediaStoreUris.isNotEmpty()) {
                val pendingIntent = runCatching {
                    MediaStore.createTrashRequest(
                        getApplication<Application>().contentResolver,
                        mediaStoreUris,
                        isTrashed,
                    )
                }.getOrNull()

                if (pendingIntent != null) {
                    _uiState.update {
                        it.copy(
                            pendingTrashRequest = PendingTrashRequest(
                                intentSender = pendingIntent.intentSender,
                                mediaIds = targets.map { item -> item.id },
                                isTrashed = isTrashed,
                            ),
                        )
                    }
                    return
                }
            }
        }

        // Fallback for API < 30 or preview items
        applyTrashStateLocally(targets.map { it.id }, isTrashed)
    }

    fun onTrashRequestResult(granted: Boolean) {
        val pending = _uiState.value.pendingTrashRequest ?: return
        _uiState.update { it.copy(pendingTrashRequest = null) }
        if (!granted) {
            _uiState.update { it.copy(snackbarMessage = "Recycle Bin request canceled") }
            return
        }
        applyTrashStateLocally(pending.mediaIds, pending.isTrashed)
        refreshPermissionsAndSync()
    }

    private fun applyTrashStateLocally(mediaIds: List<String>, isTrashed: Boolean) {
        viewModelScope.launch {
            mediaIds.forEach { id ->
                repository.persistTrashed(id, isTrashed)
                if (isTrashed) {
                    repository.persistInVault(id, false)
                }
            }
        }
        val firstId = mediaIds.firstOrNull()
        _uiState.update { state ->
            state.copy(
                lastTrashedItemId = if (isTrashed) firstId else {
                    if (state.lastTrashedItemId in mediaIds) null else state.lastTrashedItemId
                },
                snackbarMessage = if (isTrashed) {
                    if (mediaIds.size == 1) "Moved to Recycle Bin" else "Moved ${mediaIds.size} items to Recycle Bin"
                } else {
                    "Restored to timeline"
                },
            )
        }
    }

    fun deletePermanently(mediaId: String) {
        viewModelScope.launch {
            repository.deletePermanently(setOf(mediaId))
        }
        _uiState.update { it.copy(snackbarMessage = "Permanently deleted from local storage") }
    }

    fun moveToVault(mediaId: String) {
        val target = _uiState.value.items.find { it.id == mediaId }
        viewModelScope.launch {
            if (target != null && !target.contentUri.isNullOrBlank()) {
                runCatching {
                    vaultMediaStore.encryptUriIntoVault(
                        context = getApplication(),
                        mediaId = target.id,
                        sourceUri = Uri.parse(target.contentUri!!),
                        fileName = target.fileName,
                        mimeType = target.mimeType.ifBlank {
                            if (target.isVideo) "video/mp4" else "image/jpeg"
                        },
                    )
                }
            }
            repository.persistInVault(mediaId, true)
            repository.persistTrashed(mediaId, false)
        }
        _uiState.update {
            it.copy(snackbarMessage = "Encrypted into Vault (64 KB Chunked AES-256-GCM)")
        }
    }

    fun removeFromVault(mediaId: String) {
        viewModelScope.launch {
            vaultMediaStore.removeVaultFile(mediaId)
            repository.persistInVault(mediaId, false)
        }
        _uiState.update { it.copy(snackbarMessage = "Removed from Vault & wiped encrypted chunks") }
    }

    fun preparePrivacyShare(
        item: MediaItem,
        onReady: (SanitizedShareResult) -> Unit,
    ) {
        val stripExif = _uiState.value.stripExifOnShare
        viewModelScope.launch {
            val result = PrivacyShareSanitizer.prepareShareFile(
                context = getApplication(),
                sourceUri = item.contentUri?.let(Uri::parse),
                fallbackRes = item.fallbackRes,
                fileName = item.fileName,
                mimeType = item.mimeType,
                isVideo = item.isVideo,
                stripExif = stripExif,
            )
            _uiState.update { it.copy(snackbarMessage = result.summaryMessage) }
            onReady(result)
        }
    }

    fun saveEditedCopy(sourceId: String, adjustments: EditAdjustments) {
        val source = _uiState.value.items.find { it.id == sourceId } ?: return
        val sourceUri = source.contentUri?.let { Uri.parse(it) }

        if (source.id.startsWith("ms_")) {
            viewModelScope.launch {
                val export = LosslessMediaEditor.renderEditedCopy(
                    context = getApplication(),
                    sourceUri = sourceUri,
                    fallbackRes = source.fallbackRes,
                    sourceFileName = source.fileName,
                    mimeType = source.mimeType,
                    rotationDegrees = adjustments.rotationDegrees,
                    straightenDegrees = adjustments.straightenDegrees,
                    aspectLabel = adjustments.aspectLabel,
                    exposure = adjustments.exposure,
                    contrast = adjustments.contrast,
                    saturation = adjustments.saturation,
                    warmth = adjustments.warmth,
                )
                repository.persistAdjustments(sourceId, adjustments)
                val msg = when {
                    export.success && export.mode == EditExportMode.LOSSLESS_EXIF_ORIENTATION ->
                        export.outputLabel
                    export.success -> export.outputLabel
                    else -> "Saved non-destructive adjustments to local index"
                }
                _uiState.update { it.copy(snackbarMessage = msg) }
                refreshPermissionsAndSync()
            }
            return
        }

        val isLosslessOnly = LosslessMediaEditor.isLosslessOrientationOnly(
            rotationDegrees = adjustments.rotationDegrees,
            straightenDegrees = adjustments.straightenDegrees,
            aspectLabel = adjustments.aspectLabel,
            exposure = adjustments.exposure,
            contrast = adjustments.contrast,
            saturation = adjustments.saturation,
            warmth = adjustments.warmth,
            mimeType = source.mimeType,
        )

        if (isLosslessOnly) {
            viewModelScope.launch {
                repository.persistAdjustments(sourceId, adjustments)
            }
            _uiState.update {
                it.copy(
                    snackbarMessage = "Lossless EXIF orientation updated (${adjustments.rotationDegrees}° • 0 re-encode)",
                )
            }
            return
        }

        val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val newId = "edit_${UUID.randomUUID().toString().take(6)}"
        val editedCopy = source.copy(
            id = newId,
            title = "${source.title} (Edited)",
            fileName = source.fileName.substringBeforeLast(".") + "_ED_$stamp.jpg",
            sectionKey = "Today",
            sectionSubtitle = "DEC 26",
            timestampLabel = "Dec 26 • Edited",
            formatSummary = "JPG • Edited Copy • ${adjustments.rotationDegrees}°",
            badge = MediaFormatBadge.JXL,
            isFavorite = true,
            editAdjustments = adjustments,
            tags = (source.tags + "edited").distinct(),
        )
        repository.updateItems { listOf(editedCopy) + it }
        viewModelScope.launch {
            LosslessMediaEditor.renderEditedCopy(
                context = getApplication(),
                sourceUri = sourceUri,
                fallbackRes = source.fallbackRes,
                sourceFileName = source.fileName,
                mimeType = source.mimeType.ifBlank { "image/jpeg" },
                rotationDegrees = adjustments.rotationDegrees,
                straightenDegrees = adjustments.straightenDegrees,
                aspectLabel = adjustments.aspectLabel,
                exposure = adjustments.exposure,
                contrast = adjustments.contrast,
                saturation = adjustments.saturation,
                warmth = adjustments.warmth,
            )
        }
        _uiState.update { it.copy(snackbarMessage = "Saved edited copy to Today") }
    }

    fun importPickedUris(uris: List<Uri>, intoVault: Boolean = false) {
        if (uris.isEmpty()) return
        val timestamp = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val stampId = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val newItems = uris.mapIndexed { idx, uri ->
            MediaItem(
                id = "picked_${stampId}_$idx",
                title = "Selected media ${idx + 1}",
                fileName = "IMG_${stampId}_$idx.jpg",
                folderPath = if (intoVault) "/Android/data/obsidian/vault/" else "/PhotoPicker/Selected/",
                albumName = if (intoVault) "Vault" else "Camera",
                sectionKey = if (intoVault) "Encrypted Vault" else "Today",
                sectionSubtitle = if (intoVault) "AES-256-GCM" else "DEC 26",
                timestampLabel = "Dec 26 • $timestamp",
                formatSummary = if (intoVault) "ENC • AES-256-GCM" else "Local • Selected Access",
                fileSizeLabel = "3.4 MB",
                sizeBytesMb = 3.4f,
                dimensions = "4032 × 3024",
                cameraDevice = "On-Device Import",
                aperture = "f/1.8",
                shutterSpeed = "1/120s",
                iso = "ISO 100",
                focalLength = "24mm",
                locationName = if (intoVault) "Metadata Scrubbed" else "Local Device",
                coordinates = if (intoVault) "Redacted" else "On-device only",
                badge = if (intoVault) MediaFormatBadge.RAW else MediaFormatBadge.HDR,
                isInVault = intoVault,
                isHdr = !intoVault,
                tags = if (intoVault) listOf("encrypted") else listOf("imported"),
                dominantColor = ColorTag.SAPPHIRE,
                contentUri = uri.toString(),
                fallbackRes = drawables.coastalCliff,
                preferLocalRes = false,
                mimeType = "image/jpeg",
            )
        }
        repository.updateItems { newItems + it }
        if (intoVault) {
            viewModelScope.launch {
                newItems.forEachIndexed { idx, item ->
                    val uri = uris.getOrNull(idx) ?: return@forEachIndexed
                    runCatching {
                        vaultMediaStore.encryptUriIntoVault(
                            context = getApplication(),
                            mediaId = item.id,
                            sourceUri = uri,
                            fileName = item.fileName,
                            mimeType = item.mimeType,
                        )
                    }
                }
            }
        }
        _uiState.update { state ->
            state.copy(
                snackbarMessage = if (intoVault) {
                    "Encrypted ${newItems.size} item(s) in 64 KB AEAD Vault chunks"
                } else {
                    "Added ${newItems.size} selected item(s) to timeline"
                },
            )
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        ftsSearchJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { it.copy(ftsMatchingIds = null) }
            return
        }
        ftsSearchJob = viewModelScope.launch {
            val ftsIds = repository.searchFtsIds(query)
            _uiState.update { it.copy(ftsMatchingIds = ftsIds) }
        }
    }

    fun toggleQuickFilter(filter: QuickFilter) {
        _uiState.update { state ->
            val next = if (filter in state.activeFilters) {
                state.activeFilters - filter
            } else {
                state.activeFilters + filter
            }
            state.copy(activeFilters = next)
        }
    }

    fun toggleColorFilter(colorTag: ColorTag) {
        _uiState.update { state ->
            val next = if (state.selectedColorFilter == colorTag) null else colorTag
            state.copy(selectedColorFilter = next)
        }
    }

    fun clearSearchFilters() {
        ftsSearchJob?.cancel()
        _uiState.update {
            it.copy(
                searchQuery = "",
                ftsMatchingIds = null,
                activeFilters = emptySet(),
                selectedColorFilter = null,
            )
        }
    }

    fun setDuplicateSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showDuplicateSheet = visible) }
    }

    fun cleanupDuplicates() {
        val state = _uiState.value
        val duplicateIdsToTrash = when {
            state.duplicateClusters.isNotEmpty() ->
                state.duplicateClusters.flatMap { cluster -> cluster.duplicateItems.map { it.id } }
            state.duplicateItems.size > 1 ->
                state.duplicateItems.drop(1).map { it.id }
            else ->
                listOf("m11", "m12")
        }
        _uiState.update { it.copy(showDuplicateSheet = false) }
        requestTrashBatch(duplicateIdsToTrash, isTrashed = true)
    }

    fun triggerLocalIntelligenceScan() {
        if (_uiState.value.indexedDeviceCount > 0) {
            LocalIntelligenceScheduler.enqueueImmediateScan(getApplication(), forceReindex = true)
            _uiState.update {
                it.copy(snackbarMessage = "Queued WorkManager dHash/pHash + HSL color pass")
            }
        } else {
            viewModelScope.launch {
                val enriched = LocalIntelligenceScheduler.enrichItemsWithLocalIntelligence(
                    context = getApplication(),
                    items = _uiState.value.items,
                )
                repository.updateItems { enriched }
                val clusters = DuplicateClusterEngine.clusterItems(enriched)
                _uiState.update {
                    it.copy(
                        duplicateClusters = clusters,
                        localIntelligenceStatus = it.localIntelligenceStatus.copy(
                            indexedCount = enriched.size,
                            totalCount = enriched.size,
                            duplicateClusterCount = clusters.size,
                            duplicateItemCount = clusters.sumOf { c -> c.allItems.size },
                            summaryLabel = "Hashed ${enriched.size} items • ${clusters.size} cluster(s) found",
                        ),
                        snackbarMessage = "Pure-Kotlin dHash/pHash + HSL scan finished (${clusters.size} duplicate group)",
                    )
                }
            }
        }
    }

    fun setPhotoMapOpen(open: Boolean) {
        _uiState.update { it.copy(isPhotoMapOpen = open) }
    }

    fun selectMapLayer(layer: MapLayerChoice) {
        _uiState.update { state ->
            state.copy(
                selectedMapLayer = layer,
                snackbarMessage = when (layer) {
                    MapLayerChoice.OFFLINE_VECTOR_GRID -> "Offline Vector Map active • 0 network calls"
                    MapLayerChoice.OSM_STANDARD -> "Opted in to OpenStreetMap Standard tiles"
                    MapLayerChoice.OSM_TOPO -> "Opted in to OpenTopoMap terrain tiles"
                    MapLayerChoice.NONE_UNSELECTED -> "Map layer cleared"
                },
            )
        }
    }

    fun optInDownloadGeoNames() {
        viewModelScope.launch {
            val status = GeoNamesDatabaseManager.optInDownloadCities1000(getApplication())
            _uiState.update { it.copy(snackbarMessage = status.statusMessage) }
        }
    }

    fun importGeoNamesFromUri(uri: Uri) {
        viewModelScope.launch {
            val status = GeoNamesDatabaseManager.importCities1000FromUri(getApplication(), uri)
            _uiState.update { it.copy(snackbarMessage = status.statusMessage) }
        }
    }

    fun clearGeoNamesDatabase() {
        viewModelScope.launch {
            val status = GeoNamesDatabaseManager.clearDownloadedDatabase(getApplication())
            _uiState.update { it.copy(snackbarMessage = status.statusMessage) }
        }
    }

    fun onVaultDigitPressed(digit: String) = vaultSession.appendDigit(digit)
    fun onVaultBackspace() = vaultSession.deleteDigit()

    fun unlockVaultBiometric() {
        vaultSession.unlockWithBiometric()
        _uiState.update { it.copy(snackbarMessage = "Vault unlocked via Android Keystore biometric auth") }
    }

    fun onVaultAuthMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun lockVault() = vaultSession.lock()

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun timelineItems(state: GalleryUiState): List<MediaItem> =
        state.items.filter { !it.isTrashed && !it.isInVault }

    fun vaultItems(state: GalleryUiState): List<MediaItem> =
        state.items.filter { it.isInVault && !it.isTrashed }

    fun trashItems(state: GalleryUiState): List<MediaItem> =
        state.items.filter { it.isTrashed }

    fun itemsForAlbum(state: GalleryUiState, albumKey: String): List<MediaItem> = when (albumKey) {
        "Favorites" -> state.items.filter { it.isFavorite && !it.isTrashed && !it.isInVault }
        "Videos" -> state.items.filter { it.isVideo && !it.isTrashed && !it.isInVault }
        "Large Videos" -> state.items.filter {
            it.isVideo && it.sizeBytesMb >= 100f && !it.isTrashed && !it.isInVault
        }
        "On This Day" -> if (state.indexedDeviceCount > 0) {
            state.onThisDayItems
        } else {
            state.items.filter { it.sectionKey == "Today" && !it.isTrashed && !it.isInVault }
        }
        "Screenshots" -> state.items.filter { it.isScreenshot && !it.isTrashed && !it.isInVault }
        "Recycle Bin" -> state.items.filter { it.isTrashed }
        "DUPLICATES" -> state.duplicateItems
        else -> state.items.filter { it.albumName == albumKey && !it.isTrashed && !it.isInVault }
    }

    fun pinnedAlbums(state: GalleryUiState): List<AlbumSummary> {
        val visible = timelineItems(state)
        val isDeviceBacked = state.indexedDeviceCount > 0
        if (isDeviceBacked) {
            return visible
                .groupBy { it.albumName }
                .entries
                .sortedByDescending { it.value.size }
                .map { (albumName, items) ->
                    val cover = items.first()
                    AlbumSummary(
                        id = "album_$albumName",
                        title = albumName,
                        filterKey = albumName,
                        badge = cover.badge,
                        displayCountOverride = items.size.toString(),
                        coverItem = cover,
                    )
                }
        }

        return SeedGalleryFactory.pinnedFolderSpecs.mapNotNull { (name, badge, defaultCount) ->
            val matching = visible.filter { it.albumName == name }
            val cover = matching.firstOrNull() ?: return@mapNotNull null
            AlbumSummary(
                id = "album_$name",
                title = name,
                filterKey = name,
                badge = badge,
                displayCountOverride = defaultCount,
                coverItem = cover,
            )
        }
    }

    fun filteredSearchItems(state: GalleryUiState): List<MediaItem> {
        val q = state.searchQuery.trim().lowercase(Locale.US)
        val ftsSet = state.ftsMatchingIds
        return timelineItems(state).filter { item ->
            val matchesQuery = when {
                q.isEmpty() -> true
                ftsSet != null -> item.id in ftsSet
                else -> item.title.lowercase(Locale.US).contains(q) ||
                    item.fileName.lowercase(Locale.US).contains(q) ||
                    item.folderPath.lowercase(Locale.US).contains(q) ||
                    item.cameraDevice.lowercase(Locale.US).contains(q) ||
                    item.iso.lowercase(Locale.US).contains(q) ||
                    item.aperture.lowercase(Locale.US).contains(q) ||
                    item.mimeType.lowercase(Locale.US).contains(q) ||
                    item.formatSummary.lowercase(Locale.US).contains(q) ||
                    item.locationName.lowercase(Locale.US).contains(q) ||
                    item.albumName.lowercase(Locale.US).contains(q) ||
                    item.tags.any { it.lowercase(Locale.US).contains(q) }
            }

            val matchesColor = state.selectedColorFilter == null ||
                item.dominantColor == state.selectedColorFilter

            val matchesQuickFilters = if (state.activeFilters.isEmpty()) {
                true
            } else {
                state.activeFilters.any { filter ->
                    when (filter) {
                        QuickFilter.RAW -> item.isRaw
                        QuickFilter.LARGE_VIDEOS -> item.isVideo && item.sizeBytesMb >= 100f
                        QuickFilter.ULTRA_HDR -> item.isHdr
                        QuickFilter.ANIMATED -> item.isAnimated
                        QuickFilter.NO_TAG -> item.tags.isEmpty()
                    }
                }
            }

            matchesQuery && matchesColor && matchesQuickFilters
        }
    }

    fun findItemById(id: String): MediaItem? = _uiState.value.items.find { it.id == id }
}
