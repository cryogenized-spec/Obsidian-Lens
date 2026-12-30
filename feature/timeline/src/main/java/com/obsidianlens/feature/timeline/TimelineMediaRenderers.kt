package com.obsidianlens.feature.timeline

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianBadgeOverlay
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.OnSurface
import com.obsidianlens.core.design.PhotoToneSpec
import com.obsidianlens.core.mediaindex.EditAdjustments
import com.obsidianlens.core.mediaindex.MediaFormatBadge
import com.obsidianlens.core.mediaindex.MediaItem

internal fun EditAdjustments.toToneSpec(): PhotoToneSpec = PhotoToneSpec(
    rotationDegrees = rotationDegrees,
    exposure = exposure,
    contrast = contrast,
    saturation = saturation,
    warmth = warmth,
)

@Composable
internal fun TimelineMediaPhoto(
    item: MediaItem,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    ObsidianAsyncPhoto(
        contentUri = item.contentUri,
        remoteUrl = item.remoteUrl,
        fallbackRes = item.fallbackRes,
        preferLocalRes = item.preferLocalRes,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        tone = item.editAdjustments.toToneSpec(),
    )
}

@Composable
internal fun TimelineFormatBadge(
    badge: MediaFormatBadge,
    modifier: Modifier = Modifier,
    durationSeconds: Int = 0,
) {
    val ext = ObsidianTheme.colors
    val color: Color = when (badge) {
        MediaFormatBadge.RAW, MediaFormatBadge.HDR -> ext.hdrRaw
        MediaFormatBadge.MOTION -> ext.electricBlue
        MediaFormatBadge.JXL -> ext.amethyst
        else -> OnSurface
    }
    val label = if (durationSeconds > 0 && badge in setOf(MediaFormatBadge.VIDEO_4K, MediaFormatBadge.VIDEO_HD)) {
        val duration = if (durationSeconds >= 3600) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", durationSeconds / 3600, (durationSeconds / 60) % 60, durationSeconds % 60)
        } else String.format(java.util.Locale.US, "%d:%02d", durationSeconds / 60, durationSeconds % 60)
        if (badge == MediaFormatBadge.VIDEO_4K) "4K $duration" else duration
    } else badge.label
    ObsidianBadgeOverlay(label = label, textColor = color, modifier = modifier)
}
