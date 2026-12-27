package com.obsidianlens.feature.viewer

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.EnhancedEncryption
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.decoders.MetadataCategory
import com.obsidianlens.core.decoders.StructuredMetadataReader
import com.obsidianlens.core.decoders.StructuredMetadataSnapshot
import com.obsidianlens.core.decoders.XmpSidecarCodec
import com.obsidianlens.core.design.MonoMd
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.mediaindex.MediaItem
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetadataExifOverlay(
    item: MediaItem,
    stripExifOnShare: Boolean,
    isMapExpanded: Boolean,
    onDismiss: () -> Unit,
    onAddTag: (String) -> Unit,
    onRemoveTag: (String) -> Unit,
    onToggleStripExif: () -> Unit,
    onToggleMapLayer: () -> Unit,
    onMoveToVault: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    var showAddTagDialog by remember { mutableStateOf(false) }
    var newTagInput by remember { mutableStateOf("") }
    var showStructuredInspector by remember(item.id) { mutableStateOf(false) }
    var selectedCategory by remember(item.id) { mutableStateOf<MetadataCategory?>(null) }
    var showXmpSidecarDialog by remember(item.id) { mutableStateOf(false) }
    var xmpSidecarXmlPreview by remember(item.id) { mutableStateOf("") }
    var xmpExportStatus by remember(item.id) { mutableStateOf<String?>(null) }

    var structuredSnapshot by remember(item.id, item.tags, item.editAdjustments) {
        mutableStateOf(
            StructuredMetadataReader.buildPreviewStructuredSnapshot(
                fileName = item.fileName,
                folderPath = item.folderPath,
                bucketId = item.bucketId,
                cameraDevice = item.cameraDevice,
                aperture = item.aperture,
                shutterSpeed = item.shutterSpeed,
                iso = item.iso,
                focalLength = item.focalLength,
                dimensions = item.dimensions,
                formatSummary = item.formatSummary,
                locationName = item.locationName,
                coordinates = item.coordinates,
                tags = item.tags,
                rotationDegrees = item.editAdjustments.rotationDegrees,
            ),
        )
    }

    LaunchedEffect(item.id, item.contentUri, item.tags, item.editAdjustments) {
        val uriString = item.contentUri
        if (!uriString.isNullOrBlank()) {
            val inspected = StructuredMetadataReader.inspectUri(
                context = context,
                contentUri = Uri.parse(uriString),
                mimeType = item.mimeType,
            )
            if (inspected.directories.isNotEmpty()) {
                structuredSnapshot = inspected
            }
        }
    }

    val effectiveCamera = structuredSnapshot.cameraModel ?: item.cameraDevice
    val effectiveAperture = structuredSnapshot.aperture ?: item.aperture
    val effectiveShutter = structuredSnapshot.shutterSpeed ?: item.shutterSpeed
    val effectiveIso = structuredSnapshot.iso ?: item.iso
    val effectiveFocal = structuredSnapshot.focalLength ?: item.focalLength

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ext.pureBlack.copy(alpha = 0.72f))
            .clickable(onClick = onDismiss),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .align(Alignment.TopCenter),
        ) {
            ObsidianAsyncPhoto(
                contentUri = item.contentUri,
                remoteUrl = item.remoteUrl,
                fallbackRes = item.fallbackRes,
                preferLocalRes = item.preferLocalRes,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.5f),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(ext.pureBlack.copy(alpha = 0.3f), ext.pureBlack),
                        ),
                    ),
            )
            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = ext.glassSheet,
                border = BorderStroke(1.dp, ext.glassBorder),
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(16.dp)
                    .size(48.dp)
                    .testTag("exif_close_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = stringResource(DesignR.string.cd_close_sheet),
                        tint = colors.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = ext.glassSheet,
            border = BorderStroke(1.dp, ext.glassBorderStrong),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clickable(enabled = false) {},
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.outline)
                        .align(Alignment.CenterHorizontally),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp)),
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.fileName,
                            style = MaterialTheme.typography.headlineSmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.folderPath,
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            Text(text = item.fileSizeLabel, style = MonoSm, color = ext.electricBlue)
                            Text(text = item.dimensions, style = MonoSm, color = colors.onSurfaceVariant)
                        }
                    }
                }

                // Physical Bucket + Camera Telemetry
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Camera Telemetry",
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.onSurface,
                            )
                            Text(text = effectiveCamera, style = MonoSm, color = ext.electricBlue)
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            TelemetryBadge(effectiveAperture)
                            TelemetryBadge(effectiveShutter)
                            TelemetryBadge(effectiveIso)
                            TelemetryBadge(effectiveFocal)
                            if (item.bucketId != 0L) {
                                TelemetryBadge("BUCKET ${item.bucketId}")
                            }
                        }
                    }
                }

                // Physical Folder + Virtual Tags (XMP / Dublin Core) + .xmp Sidecar Export
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Virtual Tags (XMP / Dublin Core)",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                        )
                        Surface(
                            onClick = {
                                scope.launch {
                                    val written = XmpSidecarCodec.writeSidecar(
                                        context = context,
                                        mediaId = item.id,
                                        mediaFileName = item.fileName,
                                        tags = item.tags,
                                        rating = if (item.isFavorite) 5 else 0,
                                        contentUri = item.contentUri?.let { Uri.parse(it) },
                                    )
                                    xmpSidecarXmlPreview = written.xmlPreview
                                    xmpExportStatus = buildString {
                                        append("Saved ${written.sidecarFile.name}")
                                        if (written.embeddedXmpUpdated) {
                                            append(" + embedded XMP")
                                        }
                                    }
                                    showXmpSidecarDialog = true
                                }
                            },
                            shape = CircleShape,
                            color = colors.surfaceContainer,
                            border = BorderStroke(1.dp, ext.glassBorder),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("exif_xmp_sidecar_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Code,
                                    contentDescription = null,
                                    tint = ext.electricBlue,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = ".XMP Sidecar",
                                    style = MonoSm,
                                    color = ext.electricBlue,
                                )
                            }
                        }
                    }

                    // Physical BUCKET_ID folder pill alongside virtual tags
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = ext.localOffline.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, ext.localOffline.copy(alpha = 0.35f)),
                            modifier = Modifier.heightIn(min = 36.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Folder,
                                    contentDescription = null,
                                    tint = ext.localOffline,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = item.albumName,
                                    style = MonoSm,
                                    color = ext.localOffline,
                                )
                            }
                        }

                        item.tags.forEach { tag ->
                            Surface(
                                shape = CircleShape,
                                color = colors.surfaceContainer,
                                border = BorderStroke(1.dp, ext.glassBorder),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "#$tag",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurface,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable { onRemoveTag(tag) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "Remove $tag",
                                            tint = colors.onSurfaceVariant,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }

                        Surface(
                            onClick = { showAddTagDialog = true },
                            shape = CircleShape,
                            color = ext.sapphire.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, ext.sapphire.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("exif_add_tag_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = null,
                                    tint = ext.electricBlue,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Add Tag",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ext.electricBlue,
                                )
                            }
                        }
                    }
                }

                // Expandable Structured EXIF / IPTC / XMP / ICC Inspector (ExifInterface + metadata-extractor)
                StructuredMetadataInspectorCard(
                    snapshot = structuredSnapshot,
                    expanded = showStructuredInspector,
                    selectedCategory = selectedCategory,
                    onToggleExpanded = { showStructuredInspector = !showStructuredInspector },
                    onSelectCategory = { selectedCategory = it },
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier.fillMaxWidth(),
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = ext.localOffline,
                                modifier = Modifier.size(20.dp),
                            )
                            Column {
                                Text(
                                    text = "Strip GPS & EXIF before sharing",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = "Removes coordinates, camera serial & timestamps",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = stripExifOnShare,
                            onCheckedChange = { onToggleStripExif() },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = colors.background,
                                checkedTrackColor = ext.localOffline,
                                uncheckedThumbColor = colors.onSurfaceVariant,
                                uncheckedTrackColor = colors.surface,
                            ),
                            modifier = Modifier.testTag("exif_privacy_switch"),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.LocationOn,
                                    contentDescription = null,
                                    tint = ext.electricBlue,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column {
                                    Text(
                                        text = item.locationName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = item.coordinates,
                                        style = MonoSm,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            Surface(
                                onClick = onToggleMapLayer,
                                shape = CircleShape,
                                color = colors.surface,
                                border = BorderStroke(1.dp, ext.glassBorder),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("exif_load_map_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Map,
                                        contentDescription = null,
                                        tint = ext.electricBlue,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = if (isMapExpanded) "Hide Map" else "Load Map Layer",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = isMapExpanded) {
                            OfflineCoordinateMapPreview(coordinates = item.coordinates, city = item.locationName)
                        }
                    }
                }

                if (!item.isInVault) {
                    Surface(
                        onClick = onMoveToVault,
                        shape = CircleShape,
                        color = ext.vaultLocked.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, ext.vaultLocked.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("exif_move_to_vault_button"),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.EnhancedEncryption,
                                contentDescription = null,
                                tint = ext.vaultLocked,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "  Move to Encrypted Vault",
                                style = MaterialTheme.typography.labelLarge,
                                color = ext.vaultLocked,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddTagDialog) {
        AlertDialog(
            onDismissRequest = { showAddTagDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.onSurface,
            textContentColor = colors.onSurfaceVariant,
            title = { Text("Add XMP / Dublin Core Tag", style = MaterialTheme.typography.headlineMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Written to local index and .xmp sidecar (Aves, digiKam, XnView compatible).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = newTagInput,
                        onValueChange = { newTagInput = it },
                        placeholder = { Text("e.g. twilight, nature/coast") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAddTag(newTagInput)
                        newTagInput = ""
                        showAddTagDialog = false
                    },
                ) {
                    Text("Add", color = ext.electricBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddTagDialog = false }) {
                    Text("Cancel", color = colors.onSurfaceVariant)
                }
            },
        )
    }

    if (showXmpSidecarDialog) {
        AlertDialog(
            onDismissRequest = { showXmpSidecarDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.onSurface,
            textContentColor = colors.onSurfaceVariant,
            title = {
                Text(
                    text = XmpSidecarCodec.sidecarFileNameFor(item.fileName),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    xmpExportStatus?.let { status ->
                        Text(
                            text = status,
                            style = MonoSm,
                            color = ext.localOffline,
                        )
                    }
                    Text(
                        text = "Dublin Core (dc:subject), Lightroom (lr:hierarchicalSubject) & digiKam (digiKam:TagsList):",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.background,
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = xmpSidecarXmlPreview,
                            style = MonoSm,
                            color = colors.onSurface,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showXmpSidecarDialog = false }) {
                    Text("Done", color = ext.electricBlue)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StructuredMetadataInspectorCard(
    snapshot: StructuredMetadataSnapshot,
    expanded: Boolean,
    selectedCategory: MetadataCategory?,
    onToggleExpanded: () -> Unit,
    onSelectCategory: (MetadataCategory?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val visibleDirs = remember(snapshot.directories, selectedCategory) {
        if (selectedCategory == null) {
            snapshot.directories
        } else {
            snapshot.directories.filter { it.category == selectedCategory }
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, ext.glassBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable { onToggleExpanded() }
                    .testTag("exif_structured_inspector_toggle")
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DataObject,
                        contentDescription = null,
                        tint = ext.electricBlue,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = "Structured EXIF / IPTC / XMP / ICC",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurface,
                        )
                        Text(
                            text = "${snapshot.directories.size} directories • ${snapshot.totalTagCount} tags (non-flattened)",
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse metadata directories" else "Expand metadata directories",
                    tint = colors.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CategoryFilterChip(
                            label = "ALL",
                            selected = selectedCategory == null,
                            onClick = { onSelectCategory(null) },
                        )
                        MetadataCategory.entries.forEach { cat ->
                            val hasEntries = snapshot.directories.any { it.category == cat }
                            if (hasEntries) {
                                CategoryFilterChip(
                                    label = cat.label,
                                    selected = selectedCategory == cat,
                                    onClick = { onSelectCategory(cat) },
                                )
                            }
                        }
                    }

                    visibleDirs.forEach { dir ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.background.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = dir.directoryName,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ext.electricBlue,
                                    )
                                    Text(
                                        text = dir.category.label,
                                        style = MonoSm,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                dir.tags.take(18).forEach { entry ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Text(
                                            text = entry.name,
                                            style = MonoSm,
                                            color = colors.onSurfaceVariant,
                                            modifier = Modifier.weight(0.45f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = entry.value,
                                            style = MonoSm,
                                            color = colors.onSurface,
                                            modifier = Modifier
                                                .weight(0.55f)
                                                .padding(start = 8.dp),
                                            maxLines = 2,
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

@Composable
private fun CategoryFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) ext.sapphire.copy(alpha = 0.22f) else colors.surface,
        border = BorderStroke(1.dp, if (selected) ext.electricBlue else ext.glassBorder),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MonoSm,
                color = if (selected) ext.electricBlue else colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TelemetryBadge(value: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Text(
            text = value,
            style = MonoMd,
            color = colors.onSurface,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun OfflineCoordinateMapPreview(
    coordinates: String,
    city: String,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(120.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.background),
    ) {
        ComposeCanvas(modifier = Modifier.fillMaxSize()) {
            val gridStep = 28.dp.toPx()
            val gridColor = Color(0xFF1E2436)
            var x = 0f
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += gridStep
            }
            var y = 0f
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += gridStep
            }
            val center = Offset(size.width * 0.52f, size.height * 0.48f)
            drawCircle(ext.sapphire.copy(alpha = 0.14f), radius = 44.dp.toPx(), center = center)
            drawCircle(ext.amethyst.copy(alpha = 0.28f), radius = 22.dp.toPx(), center = center)
            drawCircle(ext.electricBlue, radius = 6.dp.toPx(), center = center)
            drawCircle(colors.onSurface, radius = 2.5.dp.toPx(), center = center)
        }
        Surface(
            color = ext.glassSheet,
            shape = CircleShape,
            border = BorderStroke(1.dp, ext.glassBorder),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp),
        ) {
            Text(
                text = "GeoNames offline • $city ($coordinates)",
                style = MonoSm,
                color = ext.localOffline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
