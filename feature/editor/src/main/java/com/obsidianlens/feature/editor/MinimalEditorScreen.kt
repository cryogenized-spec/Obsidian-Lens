package com.obsidianlens.feature.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Exposure
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.decoders.LosslessMediaEditor
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.PhotoToneSpec
import com.obsidianlens.core.mediaindex.EditAdjustments
import com.obsidianlens.core.mediaindex.MediaItem
import java.util.Locale

private enum class EditorTab(val label: String, val icon: ImageVector) {
    CROP("Crop", Icons.Outlined.Crop),
    ROTATE("Rotate", Icons.AutoMirrored.Outlined.RotateRight),
    LIGHT("Light", Icons.Outlined.Exposure),
    COLOR("Color", Icons.Outlined.Palette),
}

@Composable
fun MinimalEditorScreen(
    item: MediaItem,
    onCancel: () -> Unit,
    onSaveCopy: (EditAdjustments) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    var adjustments by remember(item.id) { mutableStateOf(item.editAdjustments) }
    var activeTab by remember { mutableStateOf(EditorTab.CROP) }

    val frameAspect = when (adjustments.aspectLabel) {
        "1:1" -> 1f
        "4:3" -> 4f / 3f
        "16:9" -> 16f / 9f
        else -> 3f / 4f
    }

    val isLosslessExifOnly = remember(adjustments, item.mimeType) {
        LosslessMediaEditor.isLosslessOrientationOnly(
            rotationDegrees = adjustments.rotationDegrees,
            straightenDegrees = adjustments.straightenDegrees,
            aspectLabel = adjustments.aspectLabel,
            exposure = adjustments.exposure,
            contrast = adjustments.contrast,
            saturation = adjustments.saturation,
            warmth = adjustments.warmth,
            mimeType = item.mimeType,
        )
    }

    val modeLabel = if (isLosslessExifOnly) "LOSSLESS EXIF TAG" else "NON-DESTRUCTIVE EDIT"
    val saveCtaLabel = if (isLosslessExifOnly) "Rotate Lossless" else "Save Copy"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ext.pureBlack),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(color = ext.glassTopBar, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Surface(
                        onClick = onCancel,
                        shape = CircleShape,
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("editor_cancel_button"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Cancel",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.onSurface,
                            )
                        }
                    }

                    Text(
                        text = modeLabel,
                        style = MonoSm,
                        color = if (isLosslessExifOnly) ext.localOffline else ext.electricBlue,
                    )

                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .background(ObsidianTheme.accentGradient, CircleShape)
                            .clickable { onSaveCopy(adjustments) }
                            .testTag("editor_save_copy_button")
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = saveCtaLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.background,
                        )
                    }
                }
                HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(frameAspect)
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, ext.electricBlue.copy(alpha = 0.75f), RoundedCornerShape(4.dp)),
            ) {
                ObsidianAsyncPhoto(
                    contentUri = item.contentUri,
                    remoteUrl = item.remoteUrl,
                    fallbackRes = item.fallbackRes,
                    preferLocalRes = item.preferLocalRes,
                    contentDescription = "Photo being edited",
                    contentScale = ContentScale.Crop,
                    tone = PhotoToneSpec(
                        rotationDegrees = adjustments.rotationDegrees,
                        straightenDegrees = adjustments.straightenDegrees,
                        exposure = adjustments.exposure,
                        contrast = adjustments.contrast,
                        saturation = adjustments.saturation,
                        warmth = adjustments.warmth,
                    ),
                    isThumbnail = false,
                    modifier = Modifier.fillMaxSize(),
                )
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth())
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(colors.onSurface.copy(alpha = 0.25f)),
                    )
                    Box(modifier = Modifier.weight(1f).fillMaxWidth())
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(colors.onSurface.copy(alpha = 0.25f)),
                    )
                    Box(modifier = Modifier.weight(1f).fillMaxWidth())
                }
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).fillMaxHeight())
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.dp)
                            .background(colors.onSurface.copy(alpha = 0.25f)),
                    )
                    Box(modifier = Modifier.weight(1f).fillMaxHeight())
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.dp)
                            .background(colors.onSurface.copy(alpha = 0.25f)),
                    )
                    Box(modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
        }

        Surface(color = ext.glassSheet, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                HorizontalDivider(color = ext.glassBorder, thickness = 1.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "ASPECT: ${adjustments.aspectLabel}",
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                        )
                        val angleText = if (kotlin.math.abs(adjustments.straightenDegrees) > 0.05f) {
                            String.format(
                                Locale.US,
                                "%d° (%+.1f°)",
                                adjustments.rotationDegrees,
                                adjustments.straightenDegrees,
                            )
                        } else {
                            "${adjustments.rotationDegrees}°"
                        }
                        Text(
                            text = angleText,
                            style = MonoSm,
                            color = ext.electricBlue,
                        )
                    }

                    AnimatedContent(targetState = activeTab, label = "EditorToolContent") { tab ->
                        when (tab) {
                            EditorTab.CROP -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    listOf("FREE", "1:1", "4:3", "16:9").forEach { ratio ->
                                        val selected = adjustments.aspectLabel == ratio
                                        Surface(
                                            onClick = { adjustments = adjustments.copy(aspectLabel = ratio) },
                                            shape = CircleShape,
                                            color = if (selected) ext.sapphire.copy(alpha = 0.22f) else colors.surfaceContainer,
                                            border = BorderStroke(
                                                1.dp,
                                                if (selected) ext.electricBlue else ext.glassBorder,
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = ratio,
                                                    style = MonoSm,
                                                    color = if (selected) ext.electricBlue else colors.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            EditorTab.ROTATE -> {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            onClick = {
                                                adjustments = adjustments.copy(
                                                    rotationDegrees = (adjustments.rotationDegrees + 270) % 360,
                                                )
                                            },
                                            shape = CircleShape,
                                            color = colors.surfaceContainer,
                                            border = BorderStroke(1.dp, ext.glassBorder),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("editor_rotate_ccw_button"),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text("-90° CCW", style = MonoSm, color = colors.onSurface)
                                            }
                                        }
                                        Surface(
                                            onClick = {
                                                adjustments = adjustments.copy(
                                                    rotationDegrees = (adjustments.rotationDegrees + 90) % 360,
                                                )
                                            },
                                            shape = CircleShape,
                                            color = colors.surfaceContainer,
                                            border = BorderStroke(1.dp, ext.glassBorder),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("editor_rotate_cw_button"),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text("+90° CW", style = MonoSm, color = colors.onSurface)
                                            }
                                        }
                                        Surface(
                                            onClick = {
                                                adjustments = adjustments.copy(
                                                    rotationDegrees = 0,
                                                    straightenDegrees = 0f,
                                                )
                                            },
                                            shape = CircleShape,
                                            color = colors.surfaceContainer,
                                            border = BorderStroke(1.dp, ext.glassBorder),
                                            modifier = Modifier
                                                .weight(0.85f)
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text("Reset", style = MonoSm, color = colors.onSurfaceVariant)
                                            }
                                        }
                                    }

                                    EditorSliderRow(
                                        label = "Straighten Horizon",
                                        value = adjustments.straightenDegrees,
                                        valueRange = -45f..45f,
                                        formattedValue = String.format(Locale.US, "%+.1f°", adjustments.straightenDegrees),
                                        onValueChange = {
                                            val snapped = if (kotlin.math.abs(it) < 0.6f) 0f else it
                                            adjustments = adjustments.copy(straightenDegrees = snapped)
                                        },
                                    )
                                }
                            }

                            EditorTab.LIGHT -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    EditorSliderRow(
                                        label = "Exposure",
                                        value = adjustments.exposure,
                                        valueRange = -1f..1f,
                                        formattedValue = String.format(Locale.US, "%+.2f", adjustments.exposure),
                                        onValueChange = { adjustments = adjustments.copy(exposure = it) },
                                    )
                                    EditorSliderRow(
                                        label = "Contrast",
                                        value = adjustments.contrast,
                                        valueRange = 0.5f..1.6f,
                                        formattedValue = String.format(Locale.US, "%.2f", adjustments.contrast),
                                        onValueChange = { adjustments = adjustments.copy(contrast = it) },
                                    )
                                }
                            }

                            EditorTab.COLOR -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    EditorSliderRow(
                                        label = "Saturation",
                                        value = adjustments.saturation,
                                        valueRange = 0f..1.8f,
                                        formattedValue = String.format(Locale.US, "%.2f", adjustments.saturation),
                                        onValueChange = { adjustments = adjustments.copy(saturation = it) },
                                    )
                                    EditorSliderRow(
                                        label = "Warmth",
                                        value = adjustments.warmth,
                                        valueRange = -1f..1f,
                                        formattedValue = String.format(Locale.US, "%+.2f", adjustments.warmth),
                                        onValueChange = { adjustments = adjustments.copy(warmth = it) },
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EditorTab.entries.forEach { tab ->
                            val isSelected = tab == activeTab
                            val mod = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .then(
                                    if (isSelected) {
                                        Modifier.background(ObsidianTheme.accentGradient, RoundedCornerShape(14.dp))
                                    } else {
                                        Modifier
                                            .background(colors.surfaceContainer, RoundedCornerShape(14.dp))
                                            .border(1.dp, ext.glassBorder, RoundedCornerShape(14.dp))
                                    },
                                )
                                .clickable { activeTab = tab }
                                .testTag("editor_tab_${tab.name}")
                                .padding(vertical = 6.dp, horizontal = 4.dp)

                            val fg = if (isSelected) colors.background else colors.onSurfaceVariant
                            Column(
                                modifier = mod,
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = fg,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = fg,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    formattedValue: String,
    onValueChange: (Float) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text(formattedValue, style = MonoSm, color = ext.electricBlue)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = ext.electricBlue,
                activeTrackColor = ext.sapphire,
                inactiveTrackColor = colors.surfaceContainerHigh,
            ),
            modifier = Modifier.height(32.dp),
        )
    }
}
