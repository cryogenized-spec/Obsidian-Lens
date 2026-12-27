package com.obsidianlens.feature.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.HdrOn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.design.MonoMd
import com.obsidianlens.core.decoders.Media3LgplAudioPolicy
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.PhotoToneSpec
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.mediaindex.MediaItem
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun FullscreenViewerScreen(
    items: List<MediaItem>,
    initialMediaId: String,
    stripExifOnShare: Boolean,
    expandedMapIds: Set<String>,
    onBack: () -> Unit,
    onShare: (MediaItem) -> Unit,
    onEdit: (MediaItem) -> Unit,
    onMakeSticker: (MediaItem) -> Unit,
    onMakeCollage: (MediaItem) -> Unit,
    onPrivacyBrush: (MediaItem) -> Unit,
    onMakeDocument: (MediaItem) -> Unit,
    onToggleFavorite: (MediaItem) -> Unit,
    onTrash: (MediaItem) -> Unit,
    onAddTag: (String, String) -> Unit,
    onRemoveTag: (String, String) -> Unit,
    onToggleStripExif: () -> Unit,
    onToggleMapLayer: (String) -> Unit,
    onMoveToVault: (MediaItem) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val initialIndex = remember(items, initialMediaId) {
        items.indexOfFirst { it.id == initialMediaId }.coerceAtLeast(0)
    }
    if (items.isEmpty()) {
        onBack()
        return
    }

    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { items.size })
    val activeItem = items[pagerState.currentPage.coerceIn(0, items.lastIndex)]

    var chromeVisible by remember { mutableStateOf(true) }
    var isHdrEnabled by remember(activeItem.id) { mutableStateOf(true) }
    var isVideoMode by remember(activeItem.id) { mutableStateOf(activeItem.isVideo) }
    var isPlaying by remember(activeItem.id) { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    val speedOptions = remember { listOf("1.0x" to 1.0f, "1.5x" to 1.5f, "2.0x" to 2.0f, "0.5x" to 0.5f) }
    var speedIdx by remember { mutableIntStateOf(0) }
    val defaultDurationMs = (if (activeItem.videoDurationSeconds > 0) activeItem.videoDurationSeconds else 42) * 1000L
    var positionMs by remember(activeItem.id) { mutableLongStateOf(0L) }
    var durationMs by remember(activeItem.id) { mutableLongStateOf(defaultDurationMs) }
    var seekRequestMs by remember(activeItem.id) { mutableStateOf<Long?>(null) }
    var showExifSheet by remember { mutableStateOf(false) }
    var showEditMenu by remember(activeItem.id) { mutableStateOf(false) }
    val canMakeSticker = !activeItem.isVideo && !activeItem.isInVault && !activeItem.isTrashed &&
        activeItem.contentUri?.startsWith("content://") == true
    var isCurrentPageZoomed by remember { mutableStateOf(false) }

    // Android 14+ Ultra HDR gain-map window color mode toggle vs. SDR fallback
    val hdrCapability = rememberUltraHdrCapability()
    UltraHdrWindowEffect(
        hdrEnabled = isHdrEnabled,
        contentHasHdr = activeItem.isHdr || hdrCapability.supportsGainMap,
    )

    // Swipe-to-dismiss vertical drag state (active when unzoomed on photo pages)
    val dismissOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { 148.dp.toPx() }
    val dismissProgress = (abs(dismissOffsetY.value) / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f)
    val backgroundAlpha = (1f - dismissProgress * 0.78f).coerceIn(0.22f, 1f)
    val dismissScale = (1f - dismissProgress * 0.16f).coerceIn(0.84f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ext.pureBlack.copy(alpha = backgroundAlpha)),
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !isCurrentPageZoomed && dismissOffsetY.value == 0f,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dismissOffsetY.value
                    scaleX = dismissScale
                    scaleY = dismissScale
                },
        ) { page ->
            val pageItem = items[page]
            val isCurrentPage = page == pagerState.currentPage
            val renderAsVideo = if (isCurrentPage) isVideoMode else pageItem.isVideo

            val tone = remember(pageItem.editAdjustments, isHdrEnabled, isCurrentPage) {
                val adj = pageItem.editAdjustments
                if (isCurrentPage && !isHdrEnabled) {
                    // Explicit SDR tonemap preview alongside COLOR_MODE_DEFAULT
                    PhotoToneSpec(
                        rotationDegrees = adj.rotationDegrees,
                        exposure = adj.exposure,
                        contrast = adj.contrast * 0.92f,
                        saturation = adj.saturation * 0.84f,
                        warmth = adj.warmth,
                    )
                } else {
                    PhotoToneSpec(
                        rotationDegrees = adj.rotationDegrees,
                        exposure = adj.exposure,
                        contrast = adj.contrast,
                        saturation = adj.saturation,
                        warmth = adj.warmth,
                    )
                }
            }

            if (renderAsVideo) {
                Media3VideoSurface(
                    item = pageItem,
                    tone = tone,
                    isCurrentPage = isCurrentPage,
                    isPlaying = isPlaying,
                    isMuted = isMuted,
                    playbackSpeed = speedOptions[speedIdx].second,
                    seekRequestMs = if (isCurrentPage) seekRequestMs else null,
                    onSeekRequestConsumed = { seekRequestMs = null },
                    onProgressUpdate = { pos, dur ->
                        if (isCurrentPage) {
                            positionMs = pos
                            durationMs = dur
                        }
                    },
                    onSingleTap = { chromeVisible = !chromeVisible },
                    onDismissSwipe = onBack,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val swipeDismissModifier = if (!isCurrentPageZoomed && isCurrentPage) {
                    Modifier.pointerInput(pageItem.id) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dismissOffsetY.value > dismissThresholdPx) {
                                    onBack()
                                } else {
                                    scope.launch {
                                        dismissOffsetY.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMedium,
                                            ),
                                        )
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch { dismissOffsetY.animateTo(0f) }
                            },
                            onVerticalDrag = { _, dragAmount ->
                                val next = (dismissOffsetY.value + dragAmount).coerceAtLeast(0f)
                                scope.launch { dismissOffsetY.snapTo(next) }
                            },
                        )
                    }
                } else {
                    Modifier
                }

                TelephotoZoomablePhoto(
                    item = pageItem,
                    tone = tone,
                    isCurrentPage = isCurrentPage,
                    onSingleTap = { chromeVisible = !chromeVisible },
                    onZoomStateChanged = { zoomed -> isCurrentPageZoomed = zoomed },
                    modifier = Modifier
                        .fillMaxSize()
                        .then(swipeDismissModifier),
                )
            }
        }

        // Top Translucent Glass Chrome
        AnimatedVisibility(
            visible = chromeVisible && dismissProgress < 0.08f,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(color = ext.glassTopBar, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Surface(
                                onClick = onBack,
                                shape = CircleShape,
                                color = colors.surfaceContainer,
                                border = BorderStroke(1.dp, ext.glassBorder),
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("viewer_back_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = stringResource(DesignR.string.cd_back),
                                        tint = colors.onSurface,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeItem.timestampLabel,
                                    style = MonoMd,
                                    color = ext.electricBlue,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = activeItem.formatSummary,
                                    style = MonoSm,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                onClick = { isVideoMode = !isVideoMode },
                                shape = CircleShape,
                                color = if (isVideoMode) ext.sapphire.copy(alpha = 0.22f) else colors.surfaceContainer,
                                border = BorderStroke(1.dp, ext.glassBorder),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("viewer_video_mode_toggle"),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "VIDEO",
                                        style = MonoSm,
                                        color = if (isVideoMode) ext.electricBlue else colors.onSurfaceVariant,
                                    )
                                }
                            }

                            Surface(
                                onClick = { isHdrEnabled = !isHdrEnabled },
                                shape = CircleShape,
                                color = if (isHdrEnabled) ext.hdrRaw.copy(alpha = 0.2f) else colors.surfaceContainer,
                                border = BorderStroke(
                                    1.dp,
                                    if (isHdrEnabled) ext.hdrRaw.copy(alpha = 0.5f) else ext.glassBorder,
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("viewer_hdr_toggle"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.HdrOn,
                                        contentDescription = null,
                                        tint = if (isHdrEnabled) ext.hdrRaw else colors.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = if (isHdrEnabled) "HDR" else "SDR",
                                        style = MonoSm,
                                        color = if (isHdrEnabled) ext.hdrRaw else colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
                }
            }
        }

        // Bottom Controls + Media3 Transport Bar
        AnimatedVisibility(
            visible = chromeVisible && dismissProgress < 0.08f,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AnimatedVisibility(visible = isVideoMode) {
                    val activeAudioEngine = remember(activeItem.fileName, activeItem.mimeType) {
                        Media3LgplAudioPolicy.resolveVideoAudioEngine(
                            fileName = activeItem.fileName,
                            mimeType = activeItem.mimeType,
                        )
                    }
                    val transportDecoderLabel = if (activeItem.isInVault) {
                        "VAULT • 64KB AEAD STREAM"
                    } else {
                        activeAudioEngine.badgeLabel
                    }
                    VideoTransportBar(
                        isPlaying = isPlaying,
                        isMuted = isMuted,
                        speedLabel = speedOptions[speedIdx].first,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        decoderLabel = transportDecoderLabel,
                        onTogglePlay = { isPlaying = !isPlaying },
                        onScrubToMs = { targetMs -> seekRequestMs = targetMs },
                        onStepFrameBackward = {
                            isPlaying = false
                            seekRequestMs = (positionMs - VideoGestureMath.FRAME_STEP_MS).coerceAtLeast(0L)
                        },
                        onStepFrameForward = {
                            isPlaying = false
                            seekRequestMs = (positionMs + VideoGestureMath.FRAME_STEP_MS).coerceAtMost(durationMs)
                        },
                        onToggleMute = { isMuted = !isMuted },
                        onCycleSpeed = { speedIdx = (speedIdx + 1) % speedOptions.size },
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = ext.glassSurface,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    shadowElevation = 12.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ViewerActionItem(
                            icon = Icons.Outlined.Share,
                            label = if (stripExifOnShare) "EXIF" else "Share",
                            labelColor = if (stripExifOnShare) ext.localOffline else colors.onSurfaceVariant,
                            iconTint = colors.onSurface,
                            onClick = { onShare(activeItem) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("viewer_share_button"),
                        )
                        Box(Modifier.weight(1f)) {
                            ViewerActionItem(
                                icon = Icons.Outlined.Tune,
                                label = "Edit",
                                labelColor = colors.onSurfaceVariant,
                                iconTint = colors.onSurface,
                                onClick = { if (canMakeSticker) showEditMenu = true else onEdit(activeItem) },
                                modifier = Modifier.fillMaxWidth().testTag("viewer_edit_button"),
                            )
                            DropdownMenu(expanded = showEditMenu, onDismissRequest = { showEditMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Edit photo") },
                                    onClick = { showEditMenu = false; onEdit(activeItem) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Make sticker") },
                                    onClick = { showEditMenu = false; onMakeSticker(activeItem) },
                                    modifier = Modifier.testTag("viewer_make_sticker"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Make collage") },
                                    onClick = { showEditMenu = false; onMakeCollage(activeItem) },
                                    modifier = Modifier.testTag("viewer_make_collage"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Privacy brush") },
                                    onClick = { showEditMenu = false; onPrivacyBrush(activeItem) },
                                    modifier = Modifier.testTag("viewer_privacy_brush"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Document studio") },
                                    onClick = { showEditMenu = false; onMakeDocument(activeItem) },
                                    modifier = Modifier.testTag("viewer_document_studio"),
                                )
                            }
                        }
                        ViewerActionItem(
                            icon = if (activeItem.isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                            label = "Fav",
                            labelColor = colors.onSurfaceVariant,
                            iconTint = if (activeItem.isFavorite) ext.amethyst else colors.onSurface,
                            onClick = { onToggleFavorite(activeItem) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("viewer_fav_button"),
                        )
                        ViewerActionItem(
                            icon = Icons.Outlined.Info,
                            label = "EXIF",
                            labelColor = colors.onSurfaceVariant,
                            iconTint = ext.electricBlue,
                            onClick = { showExifSheet = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("viewer_exif_button"),
                        )
                        ViewerActionItem(
                            icon = Icons.Outlined.Delete,
                            label = if (activeItem.isInVault) "Delete" else "Trash",
                            labelColor = ext.trashWarning,
                            iconTint = ext.trashWarning,
                            onClick = { onTrash(activeItem) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("viewer_trash_button"),
                        )
                    }
                }
            }
        }

        if (showExifSheet) {
            MetadataExifOverlay(
                item = activeItem,
                stripExifOnShare = stripExifOnShare,
                isMapExpanded = activeItem.id in expandedMapIds,
                onDismiss = { showExifSheet = false },
                onAddTag = { tag -> onAddTag(activeItem.id, tag) },
                onRemoveTag = { tag -> onRemoveTag(activeItem.id, tag) },
                onToggleStripExif = onToggleStripExif,
                onToggleMapLayer = { onToggleMapLayer(activeItem.id) },
                onMoveToVault = {
                    showExifSheet = false
                    onMoveToVault(activeItem)
                },
            )
        }
    }
}

@Composable
private fun ViewerActionItem(
    icon: ImageVector,
    label: String,
    labelColor: Color,
    iconTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MonoSm,
            color = labelColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}
