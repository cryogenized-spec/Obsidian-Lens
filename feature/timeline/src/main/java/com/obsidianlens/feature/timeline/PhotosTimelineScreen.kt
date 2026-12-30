package com.obsidianlens.feature.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.mediaindex.MediaAccessLevel
import com.obsidianlens.core.mediaindex.MediaItem
import com.obsidianlens.core.mediaindex.MediaPermissionState
import com.obsidianlens.core.mediaindex.MemoryCardData
import com.obsidianlens.core.mediaindex.SyncStatus
import com.obsidianlens.core.mediaindex.TimelineDateIndex
import com.obsidianlens.core.mediaindex.TimelineGridEntry

private const val FIXED_HEADER_PREFIX_COUNT = 2

@Composable
fun PhotosTimelineScreen(
    gridColumns: Int,
    isMemoriesExpanded: Boolean,
    permissionState: MediaPermissionState,
    syncStatus: SyncStatus,
    indexedDeviceCount: Int,
    memories: List<MemoryCardData>,
    pagedEntries: LazyPagingItems<TimelineGridEntry>,
    dateIndex: TimelineDateIndex,
    onToggleMemories: () -> Unit,
    onCycleDensity: () -> Unit,
    onSetGridColumns: (Int) -> Unit,
    onManageAccess: () -> Unit,
    onTriggerDeltaSync: () -> Unit,
    onMemoryClick: (MemoryCardData) -> Unit,
    onCreateCollage: () -> Unit,
    onCreateDocument: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors

    var isPinching by remember { mutableStateOf(false) }
    var rawPinchScale by remember { mutableFloatStateOf(1f) }
    val animatedPinchScale by animateFloatAsState(
        targetValue = if (isPinching) rawPinchScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "pinch_grid_scale",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Slim Translucent Top Bar
            Surface(
                color = ext.glassTopBar,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(ObsidianTheme.accentDiagonalGradient),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Camera,
                                contentDescription = stringResource(DesignR.string.cd_app_logo),
                                tint = colors.background,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        // The title owns the flexible width. Privacy status moves below it
                        // instead of competing with two large pills for horizontal space.
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(DesignR.string.design_app_title),
                                style = MaterialTheme.typography.headlineMedium,
                                color = colors.onSurface,
                                maxLines = 2,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = null,
                                    tint = ext.localOffline,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = "Offline",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.localOffline,
                                )
                            }
                        }
                        Surface(
                            onClick = onCycleDensity,
                            shape = RoundedCornerShape(14.dp),
                            color = colors.surfaceContainer,
                            border = BorderStroke(1.dp, ext.glassBorder),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("density_toggle_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.GridView,
                                    contentDescription = stringResource(DesignR.string.cd_density_toggle),
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "$gridColumns COL",
                                    style = MonoSm,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
                }
            }

            // Paging 3 Date-Grouped Timeline Grid + Pinch-to-Zoom + Fast-Scroll Scrubber
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .timelinePinchToZoom(
                        currentColumns = gridColumns,
                        onColumnsChange = onSetGridColumns,
                        onPinchStateChange = { pinching, scale ->
                            isPinching = pinching
                            rawPinchScale = scale
                        },
                    ),
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridColumns),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = animatedPinchScale
                            scaleY = animatedPinchScale
                        }
                        .testTag("timeline_paged_grid"),
                    contentPadding = PaddingValues(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // Fixed Prefix 0: Android 14+ Partial Access / Grant Access / WAL Sync Banner
                    item(
                        key = "access_banner",
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = "access_banner",
                    ) {
                        AccessAndSyncBanner(
                            permissionState = permissionState,
                            syncStatus = syncStatus,
                            indexedDeviceCount = indexedDeviceCount,
                            onManageAccess = onManageAccess,
                            onTriggerDeltaSync = onTriggerDeltaSync,
                        )
                    }

                    // Fixed Prefix 1: Collapsible Memories & Cleanup Strip
                    item(
                        key = "memories_section",
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = "memories_section",
                    ) {
                        Column {
                            if (memories.isNotEmpty()) MemoriesAndCleanupSection(
                                isExpanded = isMemoriesExpanded,
                                memories = memories,
                                onToggleMemories = onToggleMemories,
                                onMemoryClick = onMemoryClick,
                            )
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = onCreateCollage,
                                    modifier = Modifier.testTag("timeline_create_collage")) { Text("Create collage") }
                                TextButton(onClick = onCreateDocument,
                                    modifier = Modifier.testTag("timeline_create_document")) { Text("Document studio") }
                            }
                        }
                    }

                    if (pagedEntries.itemCount == 0 && pagedEntries.loadState.refresh is androidx.paging.LoadState.NotLoading) {
                        item(key = "empty_timeline", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = if (permissionState.canReadMedia) "No photos or videos in the accessible library" else "Grant media access to see your photos and videos",
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp),
                            )
                        }
                    }

                    // Room-backed Paging 3 Date Headers & Edge-to-Edge Media Tiles
                    items(
                        count = pagedEntries.itemCount,
                        key = pagedEntries.itemKey { it.stableKey },
                        contentType = pagedEntries.itemContentType { entry ->
                            when (entry) {
                                is TimelineGridEntry.DateHeader -> "date_header"
                                is TimelineGridEntry.MediaTile -> "media_tile"
                            }
                        },
                        span = { index ->
                            when (pagedEntries.peek(index)) {
                                is TimelineGridEntry.DateHeader -> GridItemSpan(maxLineSpan)
                                else -> GridItemSpan(1)
                            }
                        },
                    ) { index ->
                        when (val entry = pagedEntries[index]) {
                            is TimelineGridEntry.DateHeader -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            start = 16.dp,
                                            end = 16.dp,
                                            top = 14.dp,
                                            bottom = 6.dp,
                                        ),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom,
                                ) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = entry.subtitle,
                                        style = MonoSm,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }

                            is TimelineGridEntry.MediaTile -> {
                                TimelineGridTile(
                                    item = entry.item,
                                    onClick = { onMediaClick(entry.item) },
                                    showFormatBadge = gridColumns <= 4,
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    ),
                                )
                            }

                            null -> {
                                // Instant Paging 3 placeholder while distant pages materialize
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(1f)
                                        .background(colors.surfaceContainer),
                                )
                            }
                        }
                    }
                }

                // Right-Edge Fast-Scroll Scrubber with Floating Month/Year Pill
                // The demo gallery does not need an active date rail.
                if (permissionState.canReadMedia && indexedDeviceCount > 0) {
                    TimelineFastScrollScrubber(
                        gridState = gridState,
                        dateIndex = dateIndex,
                        totalPagedEntries = pagedEntries.itemCount,
                        headerPrefixCount = FIXED_HEADER_PREFIX_COUNT,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }

                // Floating Pinch Density HUD Pill
                androidx.compose.animation.AnimatedVisibility(
                    visible = isPinching,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                ) {
                    val densityLevel = GridDensityLevel.fromColumns(gridColumns)
                    Surface(
                        shape = CircleShape,
                        color = ext.glassSurface,
                        border = BorderStroke(1.dp, ext.electricBlue),
                        shadowElevation = 8.dp,
                        modifier = Modifier.testTag("pinch_density_hud"),
                    ) {
                        Text(
                            text = densityLevel.hudLabel,
                            style = MonoSm,
                            color = colors.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AccessAndSyncBanner(
    permissionState: MediaPermissionState,
    syncStatus: SyncStatus,
    indexedDeviceCount: Int,
    onManageAccess: () -> Unit,
    onTriggerDeltaSync: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val isPartial = permissionState.accessLevel == MediaAccessLevel.PARTIAL
    val isDenied = permissionState.accessLevel == MediaAccessLevel.DENIED
    val bannerTitle = when {
        isDenied -> "Preview mode"
        isPartial -> "Selected photos"
        syncStatus.isSyncing -> "Syncing local photos"
        else -> "Local photos"
    }
    val bannerText = when {
        isDenied -> "Grant access to see your own media."
        isPartial && indexedDeviceCount > 0 -> "$indexedDeviceCount selected items"
        isPartial -> "Choose which photos to show."
        syncStatus.isSyncing -> "Updating your gallery…"
        syncStatus.volumesScanned > 0 -> "${syncStatus.totalIndexedCount} items indexed"
        else -> "Full local access"
    }
    val actionLabel = when {
        isPartial -> "Manage access"
        isDenied -> "Grant access"
        else -> "Sync"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, ext.glassBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (isPartial || isDenied) {
                        Icons.Outlined.VerifiedUser
                    } else {
                        Icons.Outlined.Sync
                    },
                    contentDescription = null,
                    tint = if (isPartial || isDenied) ext.electricBlue else ext.localOffline,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = bannerTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface,
                    )
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = {
                    if (isPartial || isDenied) onManageAccess() else onTriggerDeltaSync()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("manage_access_button"),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.electricBlue,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun MemoriesAndCleanupSection(
    isExpanded: Boolean,
    memories: List<MemoryCardData>,
    onToggleMemories: () -> Unit,
    onMemoryClick: (MemoryCardData) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Memories & Cleanup",
                style = MaterialTheme.typography.headlineSmall,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onToggleMemories,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("collapse_memories_button"),
            ) {
                Text(
                    text = if (isExpanded) "HIDE" else "SHOW",
                    style = MonoSm,
                    color = colors.onSurfaceVariant,
                )
                Icon(
                    imageVector = if (isExpanded) {
                        Icons.Rounded.ExpandLess
                    } else {
                        Icons.Rounded.ExpandMore
                    },
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(memories, key = { it.id }) { card ->
                    MemoryPreviewCard(
                        card = card,
                        onClick = { onMemoryClick(card) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryPreviewCard(
    card: MemoryCardData,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, ext.glassBorder),
        modifier = Modifier
            .width(114.dp)
            .testTag("memory_card_${card.id}"),
    ) {
        Column {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface.copy(alpha = 0.94f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = card.metricLabel,
                    style = MonoSm,
                    color = Color(card.accentHex),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun TimelineGridTile(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showFormatBadge: Boolean = true,
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .testTag("media_tile_${item.id}"),
    ) {
        TimelineMediaPhoto(
            item = item,
            contentDescription = item.title,
            modifier = Modifier.fillMaxSize(),
        )
        if (showFormatBadge) {
            TimelineFormatBadge(
                badge = item.badge,
                durationSeconds = item.videoDurationSeconds,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp),
            )
        }
    }
}
