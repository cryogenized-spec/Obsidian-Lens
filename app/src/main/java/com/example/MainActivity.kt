package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.paging.compose.collectAsLazyPagingItems
import com.example.viewmodel.GalleryViewModel
import com.obsidianlens.core.cryptovault.VaultBiometricAuthenticator
import com.obsidianlens.core.design.FloatingBottomNavBar
import com.obsidianlens.core.design.ObsidianLensTheme
import com.obsidianlens.core.design.ObsidianNavTab
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.mediaindex.MediaAccessLevel
import com.obsidianlens.core.mediaindex.MediaPermissions
import com.obsidianlens.feature.editor.MinimalEditorScreen
import com.obsidianlens.feature.editor.StickerEditorScreen
import com.obsidianlens.feature.editor.CollageEditorScreen
import com.obsidianlens.feature.editor.PrivacyBrushScreen
import com.obsidianlens.feature.editor.DocumentStudioScreen
import com.obsidianlens.feature.searchmap.SearchCleanupScreen
import com.obsidianlens.feature.timeline.AlbumDetailScreen
import com.obsidianlens.feature.timeline.AlbumsScreen
import com.obsidianlens.feature.timeline.PhotosTimelineScreen
import com.obsidianlens.feature.timeline.VaultScreen
import com.obsidianlens.feature.viewer.FullscreenViewerScreen

private object AppRoutes {
    const val PHOTOS = "photos"
    const val ALBUMS = "albums"
    const val SEARCH = "search"
    const val VAULT = "vault"
    const val VIEWER = "viewer/{mediaId}"
    const val EDITOR = "editor/{mediaId}"
    const val STICKER = "sticker/{mediaId}"
    const val COLLAGE = "collage?mediaId={mediaId}"
    const val PRIVACY = "privacy/{mediaId}"
    const val DOCUMENT = "document?mediaId={mediaId}"
    const val ALBUM_DETAIL = "album_detail/{albumKey}"

    fun viewer(mediaId: String) = "viewer/${Uri.encode(mediaId)}"
    fun editor(mediaId: String) = "editor/${Uri.encode(mediaId)}"
    fun sticker(mediaId: String) = "sticker/${Uri.encode(mediaId)}"
    fun collage(mediaId: String = "") = "collage?mediaId=${Uri.encode(mediaId)}"
    fun privacy(mediaId: String) = "privacy/${Uri.encode(mediaId)}"
    fun document(mediaId: String = "") = "document?mediaId=${Uri.encode(mediaId)}"
    fun albumDetail(albumKey: String) = "album_detail/${Uri.encode(albumKey)}"
}

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ObsidianLensRoot()
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

@Composable
private fun ObsidianLensRoot(
    viewModel: GalleryViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    ObsidianLensTheme(useDynamicColor = uiState.useDynamicColor) {
        ObsidianLensNavShell(viewModel = viewModel)
    }
}

@Composable
private fun ObsidianLensNavShell(
    viewModel: GalleryViewModel,
) {
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors

    var wasPartialBeforeRequest by remember { mutableStateOf(false) }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.onRuntimePermissionsResult(wasPartialBefore = wasPartialBeforeRequest)
    }

    val vaultPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importPickedUris(uris, intoVault = true)
        }
    }

    val trashIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onTrashRequestResult(granted = result.resultCode == Activity.RESULT_OK)
    }

    val deleteIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onDeleteRequestResult(granted = result.resultCode == Activity.RESULT_OK)
    }

    val geoNamesImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importGeoNamesFromUri(uri)
        }
    }

    LaunchedEffect(uiState.pendingTrashRequest) {
        val pending = uiState.pendingTrashRequest ?: return@LaunchedEffect
        trashIntentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
    }

    LaunchedEffect(uiState.pendingDeleteRequest) {
        val pending = uiState.pendingDeleteRequest ?: return@LaunchedEffect
        deleteIntentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.refreshPermissionsAndSync()
                Lifecycle.Event.ON_STOP -> {
                    // Automatically re-lock Vault and purge decrypted RAM caches whenever app backgrounds
                    viewModel.lockVault()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        val isTrashAction = message == "Moved to Recycle Bin"
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = if (isTrashAction) "Undo" else null,
            duration = SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed && isTrashAction) {
            viewModel.undoLastTrash()
        }
        viewModel.consumeSnackbar()
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val currentTab = when (currentRoute) {
        AppRoutes.PHOTOS -> ObsidianNavTab.PHOTOS
        AppRoutes.ALBUMS -> ObsidianNavTab.ALBUMS
        AppRoutes.SEARCH -> ObsidianNavTab.SEARCH
        AppRoutes.VAULT -> ObsidianNavTab.VAULT
        else -> null
    }

    val viewingVaultMedia = currentRoute == AppRoutes.VIEWER &&
        backStackEntry?.arguments?.getString("mediaId")
            ?.let { Uri.decode(it) }
            ?.let { viewModel.findItemById(it)?.isInVault == true } == true

    // Enforce FLAG_SECURE while on the Vault screen or viewing Vault media to block screenshots & Recents thumbnails
    val protectScreenWithFlagSecure = currentRoute == AppRoutes.VAULT || viewingVaultMedia
    DisposableEffect(context, protectScreenWithFlagSecure) {
        val window = context.findFragmentActivity()?.window
        if (protectScreenWithFlagSecure) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun navigateToTab(tab: ObsidianNavTab) {
        val route = when (tab) {
            ObsidianNavTab.PHOTOS -> AppRoutes.PHOTOS
            ObsidianNavTab.ALBUMS -> AppRoutes.ALBUMS
            ObsidianNavTab.SEARCH -> AppRoutes.SEARCH
            ObsidianNavTab.VAULT -> AppRoutes.VAULT
        }
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val pagedTimelineEntries = viewModel.timelinePagingFlow.collectAsLazyPagingItems()
    val visibleTimelineItems = remember(uiState.items) { viewModel.timelineItems(uiState) }
    val vaultItems = remember(uiState.items) { viewModel.vaultItems(uiState) }
    val trashItems = remember(uiState.items) { viewModel.trashItems(uiState) }
    val pinnedAlbums = remember(uiState.items, uiState.indexedDeviceCount) {
        viewModel.pinnedAlbums(uiState)
    }
    val filteredSearchItems = remember(
        uiState.items,
        uiState.searchQuery,
        uiState.ftsMatchingIds,
        uiState.activeFilters,
        uiState.selectedColorFilter,
    ) { viewModel.filteredSearchItems(uiState) }

    val duplicatePreviewPair = remember(uiState.duplicateItems, visibleTimelineItems) {
        val dups = uiState.duplicateItems
        Pair(
            dups.getOrNull(0) ?: visibleTimelineItems.getOrNull(0),
            dups.getOrNull(1) ?: dups.getOrNull(0) ?: visibleTimelineItems.getOrNull(0),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        val showBottomNav = currentTab != null &&
            !(currentTab == ObsidianNavTab.SEARCH && uiState.isPhotoMapOpen)
        // Measure the navigation bar in the layout, not as an overlay on media.
        Column(modifier = Modifier.fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = AppRoutes.PHOTOS,
                modifier = Modifier.weight(1f),
            ) {
                composable(AppRoutes.PHOTOS) {
                    PhotosTimelineScreen(
                        gridColumns = uiState.gridColumns,
                        isMemoriesExpanded = uiState.isMemoriesExpanded,
                        permissionState = uiState.permissionState,
                        syncStatus = uiState.syncStatus,
                        indexedDeviceCount = uiState.indexedDeviceCount,
                        memories = uiState.memories,
                        pagedEntries = pagedTimelineEntries,
                        dateIndex = uiState.timelineDateIndex,
                        onToggleMemories = viewModel::toggleMemoriesExpanded,
                        onCycleDensity = viewModel::cycleGridDensity,
                        onSetGridColumns = viewModel::setGridColumns,
                        onManageAccess = {
                            wasPartialBeforeRequest =
                                uiState.permissionState.accessLevel == MediaAccessLevel.PARTIAL
                            mediaPermissionLauncher.launch(MediaPermissions.requiredRuntimePermissions())
                        },
                        onTriggerDeltaSync = viewModel::triggerManualDeltaSync,
                        onCreateCollage = { navController.navigate(AppRoutes.collage()) },
                        onCreateDocument = { navController.navigate(AppRoutes.document()) },
                        onMemoryClick = { memory ->
                            if (memory.isCleanupTarget) {
                                navigateToTab(ObsidianNavTab.SEARCH)
                                viewModel.setDuplicateSheetVisible(true)
                            } else {
                                navController.navigate(AppRoutes.albumDetail(memory.targetAlbumKey))
                            }
                        },
                        onMediaClick = { item ->
                            navController.navigate(AppRoutes.viewer(item.id))
                        },
                    )
                }

                composable(AppRoutes.ALBUMS) {
                    AlbumsScreen(
                        favoritesCount = visibleTimelineItems.count { it.isFavorite },
                        videosCount = visibleTimelineItems.count { it.isVideo },
                        screenshotsCount = visibleTimelineItems.count { it.isScreenshot },
                        trashCount = trashItems.size,
                        pinnedAlbums = pinnedAlbums,
                        useDynamicColor = uiState.useDynamicColor,
                        edition = uiState.edition,
                        onToggleDynamicColor = viewModel::toggleDynamicColor,
                        onOpenAlbum = { key ->
                            navController.navigate(AppRoutes.albumDetail(key))
                        },
                        onOpenVault = {
                            navigateToTab(ObsidianNavTab.VAULT)
                        },
                    )
                }

                composable(AppRoutes.SEARCH) {
                    SearchCleanupScreen(
                        searchQuery = uiState.searchQuery,
                        activeFilters = uiState.activeFilters,
                        selectedColorFilter = uiState.selectedColorFilter,
                        showDuplicateSheet = uiState.showDuplicateSheet,
                        filteredItems = filteredSearchItems,
                        allTimelineItems = visibleTimelineItems,
                        duplicatePreviewPair = duplicatePreviewPair,
                        duplicateClusters = uiState.duplicateClusters,
                        intelligenceStatus = uiState.localIntelligenceStatus,
                        geoNamesStatus = uiState.geoNamesStatus,
                        selectedMapLayer = uiState.selectedMapLayer,
                        isPhotoMapOpen = uiState.isPhotoMapOpen,
                        storageStats = uiState.storageStats,
                        ftsEngineLabel = uiState.ftsEngineLabel,
                        onQueryChange = viewModel::updateSearchQuery,
                        onToggleFilter = viewModel::toggleQuickFilter,
                        onToggleColorFilter = viewModel::toggleColorFilter,
                        onClearFilters = viewModel::clearSearchFilters,
                        onMediaClick = { item ->
                            viewModel.setPhotoMapOpen(false)
                            navController.navigate(AppRoutes.viewer(item.id))
                        },
                        onOpenDuplicatesSheet = { viewModel.setDuplicateSheetVisible(true) },
                        onDismissDuplicatesSheet = { viewModel.setDuplicateSheetVisible(false) },
                        onConfirmCleanupDuplicates = viewModel::cleanupDuplicates,
                        onRunIntelligenceScan = viewModel::triggerLocalIntelligenceScan,
                        onOpenPhotoMap = { viewModel.setPhotoMapOpen(true) },
                        onClosePhotoMap = { viewModel.setPhotoMapOpen(false) },
                        onSelectMapLayer = viewModel::selectMapLayer,
                        onOptInDownloadGeoNames = viewModel::optInDownloadGeoNames,
                        onImportGeoNamesFile = {
                            geoNamesImportLauncher.launch(arrayOf("application/zip", "text/plain", "text/tab-separated-values", "*/*"))
                        },
                        onClearGeoNamesDatabase = viewModel::clearGeoNamesDatabase,
                    )
                }

                composable(AppRoutes.VAULT) {
                    VaultScreen(
                        lockState = uiState.vaultLockState,
                        vaultItems = vaultItems,
                        onDigitPress = viewModel::onVaultDigitPressed,
                        onBackspace = viewModel::onVaultBackspace,
                        onBiometricUnlock = {
                            val activity = context.findFragmentActivity()
                            if (activity != null) {
                                VaultBiometricAuthenticator.authenticate(
                                    activity = activity,
                                    onSuccess = viewModel::unlockVaultBiometric,
                                    onUnavailable = { msg -> viewModel.onVaultAuthMessage(msg) },
                                    onError = { msg -> viewModel.onVaultAuthMessage(msg) },
                                )
                            } else {
                                viewModel.onVaultAuthMessage("Use your 4-digit Vault PIN to unlock")
                            }
                        },
                        onLockVault = viewModel::lockVault,
                        onImportToVault = {
                            vaultPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                            )
                        },
                        onMediaClick = { item ->
                            navController.navigate(AppRoutes.viewer(item.id))
                        },
                        onRestoreFromVault = { item ->
                            viewModel.removeFromVault(item.id)
                        },
                        stripExifOnShare = uiState.stripExifOnShare,
                        onToggleStripExif = viewModel::toggleStripExifOnShare,
                    )
                }

                composable(
                    route = AppRoutes.ALBUM_DETAIL,
                    arguments = listOf(navArgument("albumKey") { type = NavType.StringType }),
                ) { entry ->
                    val albumKey = Uri.decode(entry.arguments?.getString("albumKey").orEmpty())
                    val albumItems = viewModel.itemsForAlbum(uiState, albumKey)
                    AlbumDetailScreen(
                        albumTitle = albumKey,
                        items = albumItems,
                        isRecycleBin = albumKey == "Recycle Bin",
                        onBack = { navController.popBackStack() },
                        onMediaClick = { item ->
                            navController.navigate(AppRoutes.viewer(item.id))
                        },
                        onRestore = { item -> viewModel.restoreFromTrash(item.id) },
                        onDeletePermanently = { item -> viewModel.deletePermanently(item.id) },
                    )
                }

                composable(
                    route = AppRoutes.VIEWER,
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType }),
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    val item = viewModel.findItemById(mediaId)
                    // Dispose the viewer/player instead of merely clearing Coil's memory cache.
                    if (item == null || (item.isInVault && !uiState.vaultLockState.isUnlocked)) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
                        LaunchedEffect(mediaId) { navController.popBackStack() }
                        return@composable
                    }
                    val viewerCollection = remember(item.isInVault, item.isTrashed, uiState.items) {
                        when {
                            item?.isInVault == true -> vaultItems
                            item?.isTrashed == true -> trashItems
                            else -> visibleTimelineItems
                        }
                    }
                    var vaultDeleteId by remember { mutableStateOf<String?>(null) }
                    vaultDeleteId?.let { id ->
                        AlertDialog(
                            onDismissRequest = { vaultDeleteId = null },
                            title = { Text("Delete Vault item?") },
                            text = { Text("This permanently deletes the encrypted copy. There is no Recycle Bin for Vault items.") },
                            confirmButton = {
                                TextButton(onClick = {
                                    vaultDeleteId = null
                                    viewModel.deletePermanently(id)
                                    navController.popBackStack()
                                }) { Text("Delete") }
                            },
                            dismissButton = { TextButton(onClick = { vaultDeleteId = null }) { Text("Cancel") } },
                        )
                    }
                    FullscreenViewerScreen(
                        items = viewerCollection,
                        initialMediaId = mediaId,
                        stripExifOnShare = uiState.stripExifOnShare,
                        expandedMapIds = uiState.activeMapExpandedIds,
                        onBack = { navController.popBackStack() },
                        onShare = { active ->
                            viewModel.preparePrivacyShare(active) { shareResult ->
                                val shareUri = shareResult.shareUri ?: return@preparePrivacyShare
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = shareResult.mimeType
                                    putExtra(Intent.EXTRA_STREAM, shareUri)
                                    putExtra(Intent.EXTRA_SUBJECT, active.title)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(
                                    Intent.createChooser(shareIntent, "Share via Obsidian Lens"),
                                )
                            }
                        },
                        onEdit = { active ->
                            if (active.isInVault) viewModel.onVaultAuthMessage("Restore Vault media before editing")
                            else navController.navigate(AppRoutes.editor(active.id))
                        },
                        onMakeSticker = { active ->
                            if (!active.isInVault && !active.isTrashed && !active.isVideo &&
                                active.contentUri?.startsWith("content://") == true
                            ) navController.navigate(AppRoutes.sticker(active.id))
                        },
                        onMakeCollage = { active ->
                            if (!active.isInVault && !active.isTrashed && !active.isVideo &&
                                active.contentUri?.startsWith("content://") == true
                            ) navController.navigate(AppRoutes.collage(active.id))
                        },
                        onPrivacyBrush = { active ->
                            if (!active.isInVault && !active.isTrashed && !active.isVideo &&
                                active.contentUri?.startsWith("content://") == true
                            ) navController.navigate(AppRoutes.privacy(active.id))
                        },
                        onMakeDocument = { active ->
                            if (!active.isInVault && !active.isTrashed && !active.isVideo &&
                                active.contentUri?.startsWith("content://") == true
                            ) navController.navigate(AppRoutes.document(active.id))
                        },
                        onToggleFavorite = { active ->
                            viewModel.toggleFavorite(active.id)
                        },
                        onTrash = { active ->
                            if (active.isInVault) vaultDeleteId = active.id
                            else {
                                viewModel.moveToTrash(active.id)
                                navController.popBackStack()
                            }
                        },
                        onAddTag = viewModel::addTag,
                        onRemoveTag = viewModel::removeTag,
                        onToggleStripExif = viewModel::toggleStripExifOnShare,
                        onToggleMapLayer = viewModel::toggleMapLayer,
                        onMoveToVault = { active ->
                            viewModel.moveToVault(active.id)
                            navController.popBackStack()
                        },
                    )
                }

                composable(
                    route = AppRoutes.PRIVACY,
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType }),
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    val item = uiState.items.find { it.id == mediaId }
                    val uri = item?.takeIf { !it.isInVault && !it.isTrashed && !it.isVideo }
                        ?.contentUri?.takeIf { it.startsWith("content://") }?.let { Uri.parse(it) }
                    if (uri == null) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
                        LaunchedEffect(mediaId) { navController.popBackStack() }
                    } else PrivacyBrushScreen(uri,
                        onBack = { navController.popBackStack() },
                        onSaved = { viewModel.refreshPermissionsAndSync() })
                }

                composable(
                    route = AppRoutes.DOCUMENT,
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType; defaultValue = "" }),
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    val item = uiState.items.find { it.id == mediaId }
                    val uri = item?.takeIf { !it.isInVault && !it.isTrashed && !it.isVideo }
                        ?.contentUri?.takeIf { it.startsWith("content://") }?.let { Uri.parse(it) }
                    DocumentStudioScreen(initialUri = uri, onBack = { navController.popBackStack() })
                }

                composable(
                    route = AppRoutes.COLLAGE,
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType; defaultValue = "" }),
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    val item = uiState.items.find { it.id == mediaId }
                    val uri = item?.takeIf { !it.isInVault && !it.isTrashed && !it.isVideo }
                        ?.contentUri?.takeIf { it.startsWith("content://") }?.let { Uri.parse(it) }
                    CollageEditorScreen(
                        initialUri = uri,
                        onBack = { navController.popBackStack() },
                        onSaved = { viewModel.refreshPermissionsAndSync() },
                    )
                }

                composable(
                    route = AppRoutes.STICKER,
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType }),
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    val item = uiState.items.find { it.id == mediaId }
                    val uri = item?.contentUri
                    if (item == null || item.isInVault || item.isTrashed || item.isVideo ||
                        uri == null || !uri.startsWith("content://")
                    ) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
                        LaunchedEffect(mediaId) { navController.popBackStack() }
                    } else {
                        StickerEditorScreen(
                            sourceUri = Uri.parse(uri),
                            onBack = { navController.popBackStack() },
                            onSaved = { viewModel.refreshPermissionsAndSync() },
                        )
                    }
                }

                composable(
                    route = AppRoutes.EDITOR,
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType }),
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    val item = viewModel.findItemById(mediaId)
                    if (item != null && !item.isInVault) {
                        MinimalEditorScreen(
                            item = item,
                            onCancel = { navController.popBackStack() },
                            onSaveCopy = { adjustments ->
                                viewModel.saveEditedCopy(item.id, adjustments)
                                navController.popBackStack()
                            },
                        )
                    }
                }
            }

            if (showBottomNav && currentTab != null) {
                FloatingBottomNavBar(
                    current = currentTab,
                    onNavigate = ::navigateToTab,
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (showBottomNav) 88.dp else 16.dp, start = 16.dp, end = 16.dp),
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = colors.surfaceContainerHigh,
                contentColor = colors.onSurface,
                actionColor = ext.electricBlue,
                shape = RoundedCornerShape(14.dp),
            )
        }
    }
}
