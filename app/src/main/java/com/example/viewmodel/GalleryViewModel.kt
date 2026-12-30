package com.example.viewmodel

import android.app.Application
import android.content.IntentSender
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import coil3.SingletonImageLoader
import com.example.R
import com.obsidianlens.core.cryptovault.EncryptedVaultDataStore
import com.obsidianlens.core.cryptovault.PrivacyShareSanitizer
import com.obsidianlens.core.cryptovault.SanitizedShareResult
import com.obsidianlens.core.cryptovault.VaultEncryptedMediaDataSource
import com.obsidianlens.core.cryptovault.VaultLockState
import com.obsidianlens.core.cryptovault.VaultMediaStore
import com.obsidianlens.core.cryptovault.VaultSessionManager
import com.obsidianlens.core.decoders.AppEdition
import com.obsidianlens.core.decoders.EditExportMode
import com.obsidianlens.core.decoders.LosslessMediaEditor
import com.obsidianlens.core.decoders.XmpSidecarCodec
import com.obsidianlens.core.mediaindex.db.MediaEntityMapper
import com.obsidianlens.core.mediaindex.db.MediaIndexEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

enum class DeleteRequestReason {
    PERMANENT_DELETE,
    REMOVE_VAULT_ORIGINAL,
}

data class PendingTrashRequest(
    val intentSender: IntentSender,
    val mediaIds: List<String>,
    val isTrashed: Boolean,
)

data class PendingDeleteRequest(
    val intentSender: IntentSender,
    val mediaIds: List<String>,
    val reason: DeleteRequestReason,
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
    val pendingDeleteRequest: PendingDeleteRequest? = null,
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
    private var pendingVaultImports: List<Uri> = emptyList()

    init {
        repository.items
            .onEach { list ->
                val clusters = withContext(Dispatchers.Default) { DuplicateClusterEngine.clusterItems(list) }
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
            .onEach { lock ->
                _uiState.update { it.copy(vaultLockState = lock) }
                if (lock.isUnlocked && pendingVaultImports.isNotEmpty()) {
                    val pending = pendingVaultImports
                    pendingVaultImports = emptyList()
                    importPickedUris(pending, intoVault = true)
                }
            }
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
        val previous = _uiState.value.permissionState
        _uiState.update { it.copy(permissionState = evaluated) }
        if (evaluated.canReadMedia) {
            viewModelScope.launch {
                repository.syncIncremental(
                    permissionState = evaluated,
                    latestSelectionOnly = false,
                    forceFullReconcile = forceFullReconcile || previous != evaluated || evaluated.accessLevel == MediaAccessLevel.PARTIAL,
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

            val useLatestSelection = false // Reconcile revoked selections as well as newly granted items.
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
            .filterNot { it.isInVault || VaultEncryptedMediaDataSource.isVaultUri(it.contentUri) }
        if (targets.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Vault items can be deleted only from the unlocked Vault") }
            return
        }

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
        val target = _uiState.value.items.find { it.id == mediaId }
        val uriStr = target?.contentUri

        // Encrypted Vault item: wipe encrypted .obsv file before removing index row
        if (VaultEncryptedMediaDataSource.isVaultUri(uriStr) || target?.isInVault == true) {
            viewModelScope.launch {
                if (!vaultMediaStore.isVaultUnlocked()) {
                    _uiState.update { it.copy(snackbarMessage = "Unlock Vault before deleting media") }
                    return@launch
                }
                val removed = runCatching { vaultMediaStore.removeVaultFile(mediaId) }.getOrDefault(false)
                if (removed) repository.deletePermanently(setOf(mediaId))
                _uiState.update {
                    it.copy(
                        snackbarMessage = if (removed) {
                            "Deleted encrypted Vault file"
                        } else {
                            "Vault deletion failed — index entry retained"
                        },
                    )
                }
            }
            return
        }

        // Real MediaStore item: require OS-verified permanent file deletion before removing DB row
        if (!uriStr.isNullOrBlank() && uriStr.startsWith("content://media/")) {
            val mediaUri = Uri.parse(uriStr)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = runCatching {
                    MediaStore.createDeleteRequest(
                        getApplication<Application>().contentResolver,
                        listOf(mediaUri),
                    )
                }.getOrNull()
                if (pendingIntent != null) {
                    _uiState.update {
                        it.copy(
                            pendingDeleteRequest = PendingDeleteRequest(
                                intentSender = pendingIntent.intentSender,
                                mediaIds = listOf(mediaId),
                                reason = DeleteRequestReason.PERMANENT_DELETE,
                            ),
                        )
                    }
                    return
                }
                _uiState.update {
                    it.copy(snackbarMessage = "Unable to request OS permanent deletion for this file")
                }
                return
            } else {
                viewModelScope.launch {
                    val deletedRows = withContext(Dispatchers.IO) {
                        runCatching {
                            getApplication<Application>().contentResolver.delete(mediaUri, null, null)
                        }.getOrDefault(0)
                    }
                    if (deletedRows > 0) {
                        repository.deletePermanently(setOf(mediaId))
                        _uiState.update {
                            it.copy(snackbarMessage = "Permanently deleted file from device storage")
                        }
                    } else {
                        _uiState.update {
                            it.copy(snackbarMessage = "Could not delete underlying file — record kept")
                        }
                    }
                }
                return
            }
        }

        // Bundled preview item (no physical MediaStore file)
        viewModelScope.launch {
            repository.deletePermanently(setOf(mediaId))
            _uiState.update {
                it.copy(snackbarMessage = "Removed preview entry from local index")
            }
        }
    }

    fun onDeleteRequestResult(granted: Boolean) {
        val pending = _uiState.value.pendingDeleteRequest ?: return
        _uiState.update { it.copy(pendingDeleteRequest = null) }
        when (pending.reason) {
            DeleteRequestReason.PERMANENT_DELETE -> {
                if (!granted) {
                    _uiState.update { it.copy(snackbarMessage = "Permanent deletion canceled — file kept") }
                    return
                }
                viewModelScope.launch {
                    repository.deletePermanently(pending.mediaIds.toSet())
                    _uiState.update {
                        it.copy(snackbarMessage = "Permanently deleted from device storage")
                    }
                    refreshPermissionsAndSync()
                }
            }
            DeleteRequestReason.REMOVE_VAULT_ORIGINAL -> {
                _uiState.update {
                    it.copy(
                        snackbarMessage = if (granted) {
                            "Encrypted into Vault & removed original from shared storage"
                        } else {
                            "Encrypted into Vault — original remains in shared storage"
                        },
                    )
                }
                if (granted) {
                    refreshPermissionsAndSync()
                }
            }
        }
    }

    fun moveToVault(mediaId: String) {
        if (!vaultMediaStore.isVaultUnlocked()) {
            _uiState.update { it.copy(snackbarMessage = "Unlock Vault before importing media") }
            return
        }
        val target = _uiState.value.items.find { it.id == mediaId }
        val sourceUriStr = target?.contentUri
        if (target == null || sourceUriStr.isNullOrBlank()) {
            _uiState.update {
                it.copy(snackbarMessage = "Select a real device photo or video to encrypt into Vault")
            }
            return
        }
        if (VaultEncryptedMediaDataSource.isVaultUri(sourceUriStr)) {
            _uiState.update { it.copy(snackbarMessage = "Item is already encrypted in Vault") }
            return
        }

        viewModelScope.launch {
            val sourceUri = Uri.parse(sourceUriStr)
            val record = runCatching {
                vaultMediaStore.encryptUriIntoVault(
                    context = getApplication(),
                    mediaId = target.id,
                    sourceUri = sourceUri,
                    fileName = target.fileName,
                    mimeType = target.mimeType.ifBlank {
                        if (target.isVideo) "video/mp4" else "image/jpeg"
                    },
                )
            }.getOrNull()

            if (record == null) {
                _uiState.update {
                    it.copy(snackbarMessage = "Vault encryption failed — original file untouched")
                }
                return@launch
            }

            // Switch item URI strictly to the encrypted obsidian-vault:// stream BEFORE any viewing
            val vaultUri = VaultEncryptedMediaDataSource.buildUri(target.id).toString()
            repository.persistUriAndVaultState(
                id = target.id,
                newUri = vaultUri,
                isInVault = true,
            )

            // Prompt OS to delete the unencrypted original from shared MediaStore
            if (sourceUriStr.startsWith("content://media/")) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val pendingIntent = runCatching {
                        MediaStore.createDeleteRequest(
                            getApplication<Application>().contentResolver,
                            listOf(sourceUri),
                        )
                    }.getOrNull()
                    if (pendingIntent != null) {
                        _uiState.update {
                            it.copy(
                                pendingDeleteRequest = PendingDeleteRequest(
                                    intentSender = pendingIntent.intentSender,
                                    mediaIds = listOf(target.id),
                                    reason = DeleteRequestReason.REMOVE_VAULT_ORIGINAL,
                                ),
                                snackbarMessage = "Encrypted in Vault — confirm removal of unencrypted original",
                            )
                        }
                        return@launch
                    }
                } else {
                    val deletedOriginal = withContext(Dispatchers.IO) {
                        runCatching {
                            getApplication<Application>().contentResolver.delete(sourceUri, null, null) > 0
                        }.getOrDefault(false)
                    }
                    _uiState.update {
                        it.copy(
                            snackbarMessage = if (deletedOriginal) {
                                "Encrypted into Vault & removed original from shared storage"
                            } else {
                                "Encrypted into Vault — original remains in shared storage"
                            },
                        )
                    }
                    return@launch
                }
            }

            _uiState.update {
                it.copy(snackbarMessage = "Encrypted into Vault — original remains in source storage")
            }
        }
    }

    fun removeFromVault(mediaId: String) {
        if (!vaultMediaStore.isVaultUnlocked()) {
            _uiState.update { it.copy(snackbarMessage = "Unlock Vault before restoring files") }
            return
        }
        viewModelScope.launch {
            if (vaultMediaStore.hasEncryptedFile(mediaId)) {
                // Export & verify restored file in MediaStore BEFORE deleting encrypted .obsv copy
                val restored = vaultMediaStore.restoreVaultFileToMediaStore(
                    context = getApplication(),
                    mediaId = mediaId,
                )
                if (restored == null) {
                    _uiState.update {
                        it.copy(
                            snackbarMessage = "Restore failed (unlock with Biometrics if biometric-wrapped) — encrypted file preserved",
                        )
                    }
                    return@launch
                }
                try {
                    repository.persistUriAndVaultState(
                        id = mediaId,
                        newUri = restored.restoredUri.toString(),
                        isInVault = false,
                    )
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _uiState.update { it.copy(snackbarMessage = "Restored copy exported; Vault retained because index update failed") }
                    return@launch
                }
                val removed = runCatching { vaultMediaStore.removeVaultFile(mediaId) }.getOrDefault(false)
                _uiState.update {
                    it.copy(snackbarMessage = if (removed) "Restored ${restored.fileName} to gallery"
                        else "Restored ${restored.fileName}; encrypted copy retained (cleanup failed)")
                }
                refreshPermissionsAndSync()
            } else {
                val item = findItemById(mediaId)
                if (item?.contentUri == null && item != null) {
                    repository.persistInVault(mediaId, false)
                    _uiState.update { it.copy(snackbarMessage = "Removed preview item from Vault") }
                } else {
                    _uiState.update { it.copy(snackbarMessage = "Encrypted file unavailable — Vault record retained") }
                }
            }
        }
    }

    fun preparePrivacyShare(
        item: MediaItem,
        onReady: (SanitizedShareResult) -> Unit,
    ) {
        val stripExif = _uiState.value.stripExifOnShare
        viewModelScope.launch {
            if (item.isInVault && !vaultMediaStore.isVaultUnlocked()) {
                _uiState.update { it.copy(snackbarMessage = "Unlock Vault to share") }
                return@launch
            }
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
            if (!item.isInVault || vaultMediaStore.isVaultUnlocked()) onReady(result)
        }
    }

    fun saveEditedCopy(sourceId: String, adjustments: EditAdjustments) {
        val source = _uiState.value.items.find { it.id == sourceId } ?: return
        if (source.isInVault) {
            _uiState.update { it.copy(snackbarMessage = "Restore Vault media before editing") }
            return
        }
        val sourceUri = source.contentUri?.let { Uri.parse(it) }

        if (sourceUri != null) {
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
                // A saved copy must not modify the original gallery record. EXIF rotation
                // is stored in the original file, not additionally applied as a display transform.
                val msg = when {
                    export.success && export.mode == EditExportMode.LOSSLESS_EXIF_ORIENTATION ->
                        export.outputLabel
                    export.success -> export.outputLabel
                    else -> export.errorMessage ?: "Edit export failed"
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
        if (intoVault && !vaultMediaStore.isVaultUnlocked()) {
            pendingVaultImports = uris.toList()
            _uiState.update { it.copy(snackbarMessage = "Unlock Vault to import selected media; originals are untouched") }
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch {
            var successCount = 0
            var failureCount = 0
            val persistedEntities = mutableListOf<MediaIndexEntity>()
            val baseTimestamp = System.currentTimeMillis()

            withContext(Dispatchers.IO) {
                uris.forEachIndexed { idx, uri ->
                    val meta = inspectPickedUriMetadata(app, uri, idx)
                    // Negative synthetic ID avoids colliding with positive MediaStore _IDs
                    val entityId = -(baseTimestamp * 100L + idx + 1L)
                    val domainId = MediaEntityMapper.domainIdFromEntityId(entityId)

                    val finalUriStr = if (intoVault) {
                        val encrypted = runCatching {
                            vaultMediaStore.encryptUriIntoVault(
                                context = app,
                                mediaId = domainId,
                                sourceUri = uri,
                                fileName = meta.displayName,
                                mimeType = meta.mimeType,
                            )
                        }.getOrNull()
                        if (encrypted == null) {
                            failureCount++
                            return@forEachIndexed
                        }
                        VaultEncryptedMediaDataSource.buildUri(domainId).toString()
                    } else {
                        runCatching {
                            app.contentResolver.takePersistableUriPermission(
                                uri,
                                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            )
                        }
                        uri.toString()
                    }

                    val entity = MediaIndexEntity(
                        id = entityId,
                        uri = finalUriStr,
                        bucketId = if (intoVault) VAULT_BUCKET_ID else IMPORTED_BUCKET_ID,
                        bucketName = if (intoVault) "Vault" else "Imported",
                        displayName = meta.displayName,
                        relativePath = if (intoVault) "/Vault/" else "/Imported/",
                        volumeName = IMPORTED_VOLUME_NAME,
                        dateTaken = baseTimestamp - idx,
                        dateModified = baseTimestamp / 1000L,
                        generationModified = 0L,
                        sizeBytes = meta.sizeBytes,
                        width = meta.width,
                        height = meta.height,
                        mimeType = meta.mimeType,
                        duration = meta.durationMs,
                        isFavorite = false,
                        isTrashed = false,
                        isInVault = intoVault,
                        latLon = null,
                        tags = if (intoVault) "encrypted" else "imported",
                        exifJson = MediaEntityMapper.encodeExifJson(
                            cameraDevice = if (intoVault) "Encrypted Vault" else "On-Device Import",
                            locationName = if (intoVault) "Metadata Scrubbed" else "Local Device",
                        ),
                    )
                    persistedEntities += entity
                    successCount++
                }
            }

            if (persistedEntities.isNotEmpty()) {
                repository.persistImportedEntities(persistedEntities)
            }

            _uiState.update { state ->
                val message = when {
                    intoVault && successCount > 0 && failureCount == 0 ->
                        "Encrypted $successCount item(s) in Vault (originals in picker remain untouched)"
                    intoVault && successCount > 0 && failureCount > 0 ->
                        "Encrypted $successCount item(s); $failureCount failed to encrypt"
                    intoVault ->
                        "Vault encryption failed for selected item(s) — nothing added"
                    successCount > 0 ->
                        "Persisted $successCount imported item(s) to local index"
                    else ->
                        "Unable to import selected item(s)"
                }
                state.copy(snackbarMessage = message)
            }
        }
    }

    private data class PickedUriMetadata(
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val width: Int,
        val height: Int,
        val durationMs: Long,
    )

    private fun inspectPickedUriMetadata(
        app: Application,
        uri: Uri,
        index: Int,
    ): PickedUriMetadata {
        val resolver = app.contentResolver
        var displayName: String? = null
        var sizeBytes = 0L

        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                }
            }
        }

        if (sizeBytes <= 0L) {
            sizeBytes = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0L) } ?: 0L
            }.getOrDefault(0L)
        }

        val resolvedMime = runCatching { resolver.getType(uri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: inferMimeFromName(displayName)
            ?: "application/octet-stream"

        val isVideo = resolvedMime.startsWith("video/", ignoreCase = true)
        var width = 0
        var height = 0
        var durationMs = 0L

        if (isVideo) {
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(app, uri)
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    retriever.close()
                } else {
                    retriever.release()
                }
            }
        } else if (resolvedMime.startsWith("image/", ignoreCase = true)) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                width = opts.outWidth.coerceAtLeast(0)
                height = opts.outHeight.coerceAtLeast(0)
            }
        }

        val fallbackExt = when {
            isVideo -> "mp4"
            resolvedMime.contains("png", ignoreCase = true) -> "png"
            resolvedMime.contains("webp", ignoreCase = true) -> "webp"
            resolvedMime.contains("heic", ignoreCase = true) -> "heic"
            resolvedMime.contains("dng", ignoreCase = true) -> "dng"
            else -> "jpg"
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val finalName = displayName?.takeIf { it.isNotBlank() }
            ?: "${if (isVideo) "VID" else "IMG"}_${stamp}_${index + 1}.$fallbackExt"

        return PickedUriMetadata(
            displayName = finalName,
            mimeType = resolvedMime,
            sizeBytes = sizeBytes,
            width = width,
            height = height,
            durationMs = durationMs,
        )
    }

    private fun inferMimeFromName(name: String?): String? {
        val ext = name?.substringAfterLast('.', "")?.lowercase(Locale.US) ?: return null
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "avif" -> "image/avif"
            "jxl" -> "image/jxl"
            "dng" -> "image/x-adobe-dng"
            "gif" -> "image/gif"
            else -> null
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
        val clusters = _uiState.value.duplicateClusters
        _uiState.update { it.copy(showDuplicateSheet = false) }
        viewModelScope.launch {
            val duplicateIdsToTrash = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                fun digest(item: MediaItem): ByteArray? = runCatching {
                    val uri = item.contentUri?.let(Uri::parse) ?: return@runCatching null
                    if (item.isInVault || item.isTrashed || uri.scheme != "content") return@runCatching null
                    val hash = java.security.MessageDigest.getInstance("SHA-256")
                    resolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            hash.update(buffer, 0, n)
                        }
                        hash.digest()
                    }
                }.getOrNull()
                clusters.flatMap { cluster ->
                    val master = digest(cluster.masterItem) ?: return@flatMap emptyList<String>()
                    cluster.duplicateItems.filter { item ->
                        item.contentUri != cluster.masterItem.contentUri &&
                            digest(item)?.contentEquals(master) == true
                    }.map { it.id }
                }.distinct()
            }
            if (duplicateIdsToTrash.isEmpty()) {
                _uiState.update { it.copy(snackbarMessage = "No byte-identical copies found; similar photos retained") }
            } else requestTrashBatch(duplicateIdsToTrash, isTrashed = true)
        }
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

    fun lockVault() {
        vaultSession.lock()
        _uiState.update { it.copy(vaultLockState = vaultSession.state.value) }
        runCatching {
            SingletonImageLoader.get(getApplication()).memoryCache?.clear()
        }
    }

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
                (item.dHash != null && item.dominantColor == state.selectedColorFilter)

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

    companion object {
        private const val IMPORTED_VOLUME_NAME = "obsidian_imported"
        private const val IMPORTED_BUCKET_ID = -1001L
        private const val VAULT_BUCKET_ID = -1002L
    }
}
