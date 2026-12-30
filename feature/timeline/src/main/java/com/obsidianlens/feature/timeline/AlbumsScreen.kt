package com.obsidianlens.feature.timeline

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.decoders.AppEdition
import com.obsidianlens.core.decoders.CodecRegistry
import com.obsidianlens.core.design.MonoMd
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.design.StatusPillChip
import com.obsidianlens.core.mediaindex.AlbumSummary
import com.obsidianlens.core.mediaindex.MediaItem

@Composable
fun AlbumsScreen(
    favoritesCount: Int,
    videosCount: Int,
    screenshotsCount: Int,
    trashCount: Int,
    pinnedAlbums: List<AlbumSummary>,
    useDynamicColor: Boolean,
    edition: AppEdition,
    onToggleDynamicColor: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenVault: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val codecCapabilities = remember(edition) { CodecRegistry.capabilities(edition) }
    val enabledCodecsCount = codecCapabilities.count { it.enabledInCurrentEdition }
    var codecsExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        // Sticky Translucent Top Bar
        Surface(color = ext.glassTopBar, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Albums",
                        style = MaterialTheme.typography.headlineLarge,
                        color = colors.onSurface,
                    )
                    StatusPillChip(
                        label = "OFFLINE",
                        icon = Icons.Outlined.Lock,
                        tint = ext.localOffline,
                    )
                }
                HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // Top Quick-Access 2x2 Pill Grid
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuickAccessPill(
                            title = "Favorites",
                            count = favoritesCount.toString(),
                            icon = Icons.Rounded.Favorite,
                            iconTint = ext.amethyst,
                            onClick = { onOpenAlbum("Favorites") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_album_favorites"),
                        )
                        QuickAccessPill(
                            title = "Videos",
                            count = videosCount.toString(),
                            icon = Icons.Outlined.Videocam,
                            iconTint = ext.electricBlue,
                            onClick = { onOpenAlbum("Videos") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_album_videos"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuickAccessPill(
                            title = "Screenshots",
                            count = screenshotsCount.toString(),
                            icon = Icons.Outlined.Screenshot,
                            iconTint = ext.sapphire,
                            onClick = { onOpenAlbum("Screenshots") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_album_screenshots"),
                        )
                        QuickAccessPill(
                            title = "Recycle Bin",
                            count = trashCount.toString(),
                            icon = Icons.Outlined.Delete,
                            iconTint = ext.trashWarning,
                            onClick = { onOpenAlbum("Recycle Bin") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_album_trash"),
                        )
                    }
                }
            }

            // Pinned Folders Grid
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Pinned Folders",
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.onSurface,
                        )
                        Text(
                            text = "${pinnedAlbums.size} LOCAL",
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                        )
                    }

                    pinnedAlbums.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            pair.forEach { album ->
                                AlbumFolderCard(
                                    album = album,
                                    onClick = { onOpenAlbum(album.filterKey) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (pair.size == 1) {
                                Box(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            // Bottom Row: Compact Hidden / Vault Entry Card + Design System / Edition Card
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        onClick = onOpenVault,
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .testTag("hidden_vault_entry_card"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = ext.vaultLocked.copy(alpha = 0.15f),
                                    border = BorderStroke(1.dp, ext.vaultLocked.copy(alpha = 0.4f)),
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Fingerprint,
                                            contentDescription = null,
                                            tint = ext.vaultLocked,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = "Hidden / Vault",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = "Biometric lock • AES-256-GCM",
                                        style = MonoSm,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Outlined.ChevronRight,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // Theme & Edition Bar (Material You Dynamic Toggle + Libre/Full Edition Info)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Palette,
                                    contentDescription = null,
                                    tint = ext.electricBlue,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column {
                                    Text(
                                        text = "Material You Dynamic Theme",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = "${edition.badgeLabel} • $enabledCodecsCount codecs",
                                        style = MonoSm,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Switch(
                                checked = useDynamicColor,
                                onCheckedChange = { onToggleDynamicColor() },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.background,
                                    checkedTrackColor = ext.electricBlue,
                                    uncheckedThumbColor = colors.onSurfaceVariant,
                                    uncheckedTrackColor = colors.surfaceContainer,
                                ),
                                modifier = Modifier.testTag("dynamic_theme_switch"),
                            )
                        }
                    }

                    // Pluggable Native Decoders, 16 KB Alignment & Permissive/LGPL License Matrix
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable { codecsExpanded = !codecsExpanded }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .testTag("codec_matrix_toggle"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Memory,
                                        contentDescription = null,
                                        tint = ext.hdrRaw,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column {
                                        Text(
                                            text = "Pluggable Decoders & Licenses",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.onSurface,
                                        )
                                        Text(
                                            text = "$enabledCodecsCount/${codecCapabilities.size} reported available",
                                            style = MonoSm,
                                            color = ext.localOffline,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = if (codecsExpanded) {
                                        Icons.Rounded.ExpandLess
                                    } else {
                                        Icons.Rounded.ExpandMore
                                    },
                                    contentDescription = if (codecsExpanded) "Collapse codecs" else "Expand codecs",
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }

                            AnimatedVisibility(visible = codecsExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
                                    codecCapabilities.forEach { cap ->
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = colors.surfaceContainer.copy(alpha = 0.7f),
                                            border = BorderStroke(
                                                1.dp,
                                                if (cap.enabledInCurrentEdition) {
                                                    ext.glassBorder
                                                } else {
                                                    ext.glassBorder.copy(alpha = 0.45f)
                                                },
                                            ),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = cap.displayName,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = colors.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Text(
                                                        text = if (cap.enabledInCurrentEdition) "AVAILABLE" else "NOT AVAILABLE",
                                                        style = MonoSm,
                                                        color = if (cap.enabledInCurrentEdition) {
                                                            ext.localOffline
                                                        } else {
                                                            ext.hdrRaw
                                                        },
                                                    )
                                                }
                                                Text(
                                                    text = cap.strategy,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.onSurfaceVariant,
                                                )
                                                Text(
                                                    text = cap.license,
                                                    style = MonoSm,
                                                    color = ext.electricBlue,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickAccessPill(
    title: String,
    count: String,
    icon: ImageVector,
    iconTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, ObsidianTheme.colors.glassBorder),
        modifier = modifier.heightIn(min = 52.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = count,
                style = MonoSm,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun AlbumFolderCard(
    album: AlbumSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, ObsidianTheme.colors.glassBorder),
        modifier = modifier.testTag("album_card_${album.filterKey}"),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(128.dp)
                    .background(colors.surfaceContainerHigh),
            ) {
                TimelineMediaPhoto(
                    item = album.coverItem,
                    contentDescription = "${album.title} folder cover",
                    modifier = Modifier.fillMaxSize(),
                )
                TimelineFormatBadge(
                    badge = album.badge,
                    durationSeconds = album.coverItem.videoDurationSeconds,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = album.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = album.displayCountOverride ?: "0",
                    style = MonoSm,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
fun AlbumDetailScreen(
    albumTitle: String,
    items: List<MediaItem>,
    isRecycleBin: Boolean,
    onBack: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
    onRestore: (MediaItem) -> Unit,
    onDeletePermanently: (MediaItem) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Surface(color = ext.glassTopBar, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("album_detail_back"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(DesignR.string.cd_back),
                                tint = colors.onSurface,
                            )
                        }
                        Column {
                            Text(
                                text = albumTitle,
                                style = MaterialTheme.typography.headlineMedium,
                                color = colors.onSurface,
                            )
                            Text(
                                text = "${items.size} LOCAL ITEMS",
                                style = MonoSm,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    if (isRecycleBin) {
                        StatusPillChip(
                            label = "30D AUTO",
                            icon = Icons.Outlined.Delete,
                            tint = ext.trashWarning,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
                HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
            }
        }

        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(32.dp),
                ) {
                    Icon(
                        imageVector = if (isRecycleBin) Icons.Outlined.Delete else Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        text = if (isRecycleBin) "Recycle Bin is empty" else "No items in $albumTitle",
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                    )
                    Text(
                        text = if (isRecycleBin) {
                            "Deleted media appears here while it remains available for restoration."
                        } else {
                            "Items matching this folder will appear automatically."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isRecycleBin) 2 else 3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = if (isRecycleBin) 16.dp else 0.dp,
                    end = if (isRecycleBin) 16.dp else 0.dp,
                    top = if (isRecycleBin) 16.dp else 2.dp,
                    bottom = 32.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(if (isRecycleBin) 12.dp else 2.dp),
                verticalArrangement = Arrangement.spacedBy(if (isRecycleBin) 12.dp else 2.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    if (isRecycleBin) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.surfaceContainer,
                            border = BorderStroke(1.dp, ext.glassBorder),
                        ) {
                            Column {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clickable { onMediaClick(item) },
                                ) {
                                    TimelineMediaPhoto(
                                        item = item,
                                        contentDescription = item.title,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.fileSizeLabel,
                                        style = MonoMd,
                                        color = colors.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                    Row {
                                        IconButton(onClick = { onRestore(item) }) {
                                            Icon(
                                                imageVector = Icons.Outlined.RestoreFromTrash,
                                                contentDescription = "Restore",
                                                tint = ext.localOffline,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        IconButton(onClick = { onDeletePermanently(item) }) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteForever,
                                                contentDescription = "Delete permanently",
                                                tint = ext.trashWarning,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        TimelineGridTile(
                            item = item,
                            onClick = { onMediaClick(item) },
                        )
                    }
                }
            }
        }
    }
}
