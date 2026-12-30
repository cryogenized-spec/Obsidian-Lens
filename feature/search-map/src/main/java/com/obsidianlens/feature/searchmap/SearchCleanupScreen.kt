package com.obsidianlens.feature.searchmap

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.design.MonoMd
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.design.StatusPillChip
import com.obsidianlens.core.mediaindex.ColorTag
import com.obsidianlens.core.mediaindex.MediaItem
import com.obsidianlens.core.mediaindex.QuickFilter
import com.obsidianlens.core.mediaindex.RoomMediaIndexRepository
import com.obsidianlens.core.mediaindex.StorageBreakdownStats
import com.obsidianlens.core.mediaindex.db.GeoNamesStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchCleanupScreen(
    searchQuery: String,
    activeFilters: Set<QuickFilter>,
    selectedColorFilter: ColorTag?,
    showDuplicateSheet: Boolean,
    filteredItems: List<MediaItem>,
    allTimelineItems: List<MediaItem> = filteredItems,
    duplicateClusters: List<DuplicateCluster> = emptyList(),
    intelligenceStatus: LocalIntelligenceStatus = LocalIntelligenceStatus(),
    geoNamesStatus: GeoNamesStatus = GeoNamesStatus(),
    selectedMapLayer: MapLayerChoice = MapLayerChoice.NONE_UNSELECTED,
    isPhotoMapOpen: Boolean = false,
    storageStats: StorageBreakdownStats = StorageBreakdownStats(),
    ftsEngineLabel: String = "FTS5",
    onQueryChange: (String) -> Unit,
    onToggleFilter: (QuickFilter) -> Unit,
    onToggleColorFilter: (ColorTag) -> Unit,
    onClearFilters: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
    onOpenDuplicatesSheet: () -> Unit,
    onDismissDuplicatesSheet: () -> Unit,
    onConfirmCleanupDuplicates: () -> Unit,
    onRunIntelligenceScan: () -> Unit = {},
    onOpenPhotoMap: () -> Unit = {},
    onClosePhotoMap: () -> Unit = {},
    onSelectMapLayer: (MapLayerChoice) -> Unit = {},
    onOptInDownloadGeoNames: () -> Unit = {},
    onImportGeoNamesFile: () -> Unit = {},
    onClearGeoNamesDatabase: () -> Unit = {},
) {
    if (isPhotoMapOpen) {
        OptInGeoMapScreen(
            items = allTimelineItems,
            selectedLayer = selectedMapLayer,
            onSelectLayer = onSelectMapLayer,
            onClose = onClosePhotoMap,
            onMediaClick = onMediaClick,
        )
        return
    }

    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val hasActiveFilter = searchQuery.isNotBlank() ||
        activeFilters.isNotEmpty() ||
        selectedColorFilter != null

    val primaryCluster = duplicateClusters.firstOrNull()
    val effectiveDupCount = duplicateClusters.sumOf { it.allItems.size }
    val effectivePair = primaryCluster?.let { it.masterItem to it.duplicateItems.firstOrNull() }
        ?: (null to null)
    val geotaggedCount = allTimelineItems.count { it.resolvedLatLon() != null }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Surface(color = ext.glassTopBar, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Search & Tools",
                        style = MaterialTheme.typography.headlineLarge,
                        color = colors.onSurface,
                    )
                    StatusPillChip(
                        label = "$ftsEngineLabel INDEX",
                        icon = Icons.Outlined.Storage,
                        tint = ext.localOffline,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorderStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = ext.electricBlue,
                            modifier = Modifier.size(20.dp),
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Search filenames, tags, camera, city…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = onQueryChange,
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                                cursorBrush = SolidColor(ext.electricBlue),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp)
                                    .testTag("search_input_field"),
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onQueryChange("") },
                                modifier = Modifier.testTag("clear_search_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(DesignR.string.cd_clear_search),
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(QuickFilter.entries, key = { it.name }) { filter ->
                            val selected = filter in activeFilters
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (selected) {
                                            Modifier.background(ObsidianTheme.accentGradient, CircleShape)
                                        } else {
                                            Modifier
                                                .background(colors.surfaceContainer, CircleShape)
                                                .border(1.dp, ext.glassBorder, CircleShape)
                                        },
                                    )
                                    .clickable { onToggleFilter(filter) }
                                    .testTag("filter_chip_${filter.name}")
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = filter.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) colors.background else colors.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = "By Color",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                )
                                Text(
                                    text = "HSL HISTOGRAM",
                                    style = MonoSm,
                                    color = ext.electricBlue.copy(alpha = 0.85f),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ColorTag.entries.forEach { tag ->
                                    val selected = selectedColorFilter == tag
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable { onToggleColorFilter(tag) }
                                            .testTag("color_swatch_${tag.name}"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(if (selected) 28.dp else 24.dp)
                                                .clip(CircleShape)
                                                .background(Color(tag.colorHex))
                                                .border(
                                                    width = if (selected) 2.5.dp else 1.dp,
                                                    color = if (selected) colors.onSurface else colors.onSurface.copy(alpha = 0.35f),
                                                    shape = CircleShape,
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (hasActiveFilter) {
                item {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${filteredItems.size} Matches",
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.onSurface,
                            )
                            TextButton(
                                onClick = onClearFilters,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("CLEAR", style = MonoSm, color = ext.electricBlue)
                            }
                        }
                        if (filteredItems.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.surfaceContainer,
                                border = BorderStroke(1.dp, ext.glassBorder),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "No local items match the current query or filters.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        } else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(filteredItems, key = { it.id }) { item ->
                                    Surface(
                                        onClick = { onMediaClick(item) },
                                        shape = RoundedCornerShape(12.dp),
                                        color = colors.surfaceContainer,
                                        border = BorderStroke(1.dp, ext.glassBorder),
                                        modifier = Modifier.size(width = 104.dp, height = 104.dp),
                                    ) {
                                        ObsidianAsyncPhoto(
                                            contentUri = item.contentUri,
                                            remoteUrl = item.remoteUrl,
                                            fallbackRes = item.fallbackRes,
                                            preferLocalRes = item.preferLocalRes,
                                            contentDescription = item.title,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Opt-In Location Map Card (Aves Libre privacy pattern)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Places & Opt-In Map",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.onSurface,
                    )
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(ext.electricBlue.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Map,
                                            contentDescription = null,
                                            tint = ext.electricBlue,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "Interactive Photo Map",
                                            style = MaterialTheme.typography.headlineSmall,
                                            color = colors.onSurface,
                                        )
                                        Text(
                                            text = "$geotaggedCount geotagged photos • ${selectedMapLayer.badgeLabel}",
                                            style = MonoSm,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            Text(
                                text = if (geotaggedCount == 0) "No indexed GPS locations are available." else if (geoNamesStatus.hasNetworkPermission) "Choose an offline grid or opt-in map tiles." else "Approximate offline world map with indexed GPS photo locations.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Button(
                                onClick = onOpenPhotoMap,
                                enabled = geotaggedCount > 0,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceContainerHigh),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("open_photo_map_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Map,
                                    contentDescription = null,
                                    tint = ext.electricBlue,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (selectedMapLayer == MapLayerChoice.NONE_UNSELECTED) {
                                        "  Choose Map Layer & Browse Places"
                                    } else {
                                        "  Open Map (${selectedMapLayer.displayName})"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Local Intelligence & Cleanup",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.onSurface,
                    )

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Duplicate & Burst Finder",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = intelligenceStatus.summaryLabel,
                                        style = MonoSm,
                                        color = ext.electricBlue,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "$effectiveDupCount candidates",
                                    style = MonoMd,
                                    color = ext.hdrRaw,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                effectivePair.first?.let { left ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(96.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .border(1.dp, ext.glassBorder, RoundedCornerShape(6.dp)),
                                    ) {
                                        ObsidianAsyncPhoto(
                                            contentUri = left.contentUri,
                                            remoteUrl = left.remoteUrl,
                                            fallbackRes = left.fallbackRes,
                                            preferLocalRes = left.preferLocalRes,
                                            contentDescription = "Burst shot 1",
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        primaryCluster?.let { cluster ->
                                            Surface(
                                                color = colors.background.copy(alpha = 0.82f),
                                                shape = CircleShape,
                                                modifier = Modifier
                                                    .align(Alignment.TopStart)
                                                    .padding(5.dp),
                                            ) {
                                                Text(
                                                    text = "${cluster.matchKind.badgeLabel} • Δ${cluster.minHammingDistance}",
                                                    style = MonoSm,
                                                    color = ext.localOffline,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                effectivePair.second?.let { right ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(96.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(6.dp)),
                                    ) {
                                        ObsidianAsyncPhoto(
                                            contentUri = right.contentUri,
                                            remoteUrl = right.remoteUrl,
                                            fallbackRes = right.fallbackRes,
                                            preferLocalRes = right.preferLocalRes,
                                            contentDescription = "Burst shot 2",
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .alpha(0.8f),
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (effectiveDupCount == 0) "No similar-photo groups found" else "$effectiveDupCount similar-photo candidates",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Surface(
                                        onClick = onRunIntelligenceScan,
                                        enabled = !intelligenceStatus.isRunning,
                                        shape = CircleShape,
                                        color = colors.surfaceContainer,
                                        border = BorderStroke(1.dp, ext.glassBorder),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("run_intelligence_scan_button"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (intelligenceStatus.isRunning) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp,
                                                    color = ext.electricBlue,
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Outlined.AutoFixHigh,
                                                    contentDescription = null,
                                                    tint = ext.electricBlue,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            Text(
                                                text = if (intelligenceStatus.isRunning) "Scanning" else "Scan",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.onSurface,
                                            )
                                        }
                                    }
                                    Surface(
                                        onClick = onOpenDuplicatesSheet,
                                        enabled = primaryCluster != null,
                                        shape = CircleShape,
                                        color = colors.surfaceContainerHigh,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("review_duplicates_button"),
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "Review $effectiveDupCount",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = colors.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val total = storageStats.totalBytes.toFloat().coerceAtLeast(1f)
                        val wPhotos = storageStats.photosBytes / total
                        val wVideos = storageStats.videosBytes / total
                        val wRaw = storageStats.rawBytes / total
                        val wScreens = storageStats.screenshotsBytes / total

                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Indexed media storage",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = if (storageStats.isLiveFromDevice) RoomMediaIndexRepository.formatCompactBytes(storageStats.totalBytes) else "Not indexed",
                                    style = MonoMd,
                                    color = ext.electricBlue,
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(12.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceContainerHigh),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (wPhotos > 0f) Box(modifier = Modifier.weight(wPhotos).fillMaxHeight().background(ext.sapphire))
                                if (wVideos > 0f) Box(modifier = Modifier.weight(wVideos).fillMaxHeight().background(ext.amethyst))
                                if (wRaw > 0f) Box(modifier = Modifier.weight(wRaw).fillMaxHeight().background(ext.hdrRaw))
                                if (wScreens > 0f) Box(modifier = Modifier.weight(wScreens).fillMaxHeight().background(ext.localOffline))
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    StorageLegendDot(
                                        ext.sapphire,
                                        "Photos ${RoomMediaIndexRepository.formatCompactBytes(storageStats.photosBytes)}",
                                        Modifier.weight(1f),
                                    )
                                    StorageLegendDot(
                                        ext.amethyst,
                                        "Videos ${RoomMediaIndexRepository.formatCompactBytes(storageStats.videosBytes)}",
                                        Modifier.weight(1f),
                                    )
                                }
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    StorageLegendDot(
                                        ext.hdrRaw,
                                        "RAW ${RoomMediaIndexRepository.formatCompactBytes(storageStats.rawBytes)}",
                                        Modifier.weight(1f),
                                    )
                                    StorageLegendDot(
                                        ext.localOffline,
                                        "Screens ${RoomMediaIndexRepository.formatCompactBytes(storageStats.screenshotsBytes)}",
                                        Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    // On-Demand Offline GeoNames cities1000 Reverse Geocoding Card
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = ext.localOffline.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, ext.localOffline.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PublicOff,
                                        contentDescription = null,
                                        tint = ext.localOffline,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "Offline GeoNames Geocoder",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.onSurface,
                                    )
                                }
                                Text(
                                    text = "${geoNamesStatus.cityCount} TOWNS",
                                    style = MonoSm,
                                    color = ext.localOffline,
                                )
                            }
                            Text(
                                text = geoNamesStatus.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (geoNamesStatus.hasNetworkPermission) {
                                OutlinedButton(
                                    onClick = onOptInDownloadGeoNames,
                                    enabled = !geoNamesStatus.isBusy,
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, ext.localOffline.copy(alpha = 0.5f)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("geonames_download_button"),
                                ) {
                                    if (geoNamesStatus.isBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = ext.localOffline,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Outlined.CloudDownload,
                                            contentDescription = null,
                                            tint = ext.localOffline,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Text(
                                        text = "  cities1000",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                    )
                                }
                                }
                                OutlinedButton(
                                    onClick = onImportGeoNamesFile,
                                    enabled = !geoNamesStatus.isBusy,
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, ext.glassBorderStrong),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("geonames_import_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.FolderOpen,
                                        contentDescription = null,
                                        tint = ext.electricBlue,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "  Import ZIP",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (geoNamesStatus.isCities1000Installed) {
                                TextButton(
                                    onClick = onClearGeoNamesDatabase,
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .heightIn(min = 48.dp)
                                        .testTag("geonames_clear_button"),
                                ) {
                                    Text("REMOVE DOWNLOADED DB", style = MonoSm, color = ext.trashWarning)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDuplicateSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissDuplicatesSheet,
            sheetState = sheetState,
            containerColor = colors.surface,
            contentColor = colors.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Review Perceptual Duplicates",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "$effectiveDupCount candidates",
                        style = MonoMd,
                        color = ext.hdrRaw,
                    )
                }
                Text(
                    text = primaryCluster?.let { cluster ->
                        "Detected via 64-bit dHash/pHash (${cluster.matchKind.badgeLabel}, Hamming Δ=${cluster.minHammingDistance}). Preview of the first candidate group. Cleanup checks every group and moves only byte-identical copies to Recycle Bin; visually similar photos are retained."
                    } ?: "No candidate groups available. Run a scan first.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    effectivePair.first?.let { best ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(132.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(2.dp, ext.localOffline, RoundedCornerShape(12.dp)),
                        ) {
                            ObsidianAsyncPhoto(
                                contentUri = best.contentUri,
                                remoteUrl = best.remoteUrl,
                                fallbackRes = best.fallbackRes,
                                preferLocalRes = best.preferLocalRes,
                                contentDescription = "Best shot to keep",
                                modifier = Modifier.fillMaxSize(),
                            )
                            Surface(
                                color = colors.background.copy(alpha = 0.85f),
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = ext.localOffline,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text("KEEP", style = MonoSm, color = ext.localOffline)
                                }
                            }
                        }
                    }
                    effectivePair.second?.let { dup ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(132.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, ext.trashWarning.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
                        ) {
                            ObsidianAsyncPhoto(
                                contentUri = dup.contentUri,
                                remoteUrl = dup.remoteUrl,
                                fallbackRes = dup.fallbackRes,
                                preferLocalRes = dup.preferLocalRes,
                                contentDescription = "Duplicate to move to trash",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(0.75f),
                            )
                            Surface(
                                color = colors.background.copy(alpha = 0.85f),
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(6.dp),
                            ) {
                                Text(
                                    text = primaryCluster?.matchKind?.badgeLabel ?: "DUPLICATE",
                                    style = MonoSm,
                                    color = ext.trashWarning,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
                Button(
                    onClick = onConfirmCleanupDuplicates,
                    enabled = primaryCluster != null,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("confirm_cleanup_button"),
                ) {
                    Text(
                        text = "Check & move identical copies",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageLegendDot(
    color: Color,
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MonoSm,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}
