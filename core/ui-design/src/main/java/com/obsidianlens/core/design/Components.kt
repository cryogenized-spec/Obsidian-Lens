package com.obsidianlens.core.design

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale

@Immutable
data class PhotoToneSpec(
    val rotationDegrees: Int = 0,
    val straightenDegrees: Float = 0f,
    val exposure: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
)

@Composable
fun ObsidianAsyncPhoto(
    contentUri: String?,
    remoteUrl: String?,
    @DrawableRes fallbackRes: Int,
    preferLocalRes: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    tone: PhotoToneSpec = PhotoToneSpec(),
    isThumbnail: Boolean = true,
) {
    val context = LocalContext.current
    val isPreview = LocalInspectionMode.current
    val fallbackPainter = painterResource(fallbackRes)
    val sizeResolver = rememberConstraintsSizeResolver()

    val isDefaultTone = tone.exposure == 0f &&
        tone.contrast == 1f &&
        tone.saturation == 1f &&
        tone.warmth == 0f

    val model: Any = remember(contentUri, remoteUrl, preferLocalRes, fallbackRes, isThumbnail, isDefaultTone, sizeResolver) {
        val isVaultUri = contentUri?.startsWith("obsidian-vault://", ignoreCase = true) == true
        val data: Any = when {
            !contentUri.isNullOrEmpty() -> contentUri
            preferLocalRes || remoteUrl.isNullOrEmpty() -> fallbackRes
            else -> remoteUrl
        }
        ImageRequest.Builder(context)
            .data(data)
            .size(sizeResolver)
            .scale(if (contentScale == ContentScale.Fit) Scale.FIT else Scale.FILL)
            .precision(if (isThumbnail) Precision.INEXACT else Precision.EXACT)
            .allowHardware(isDefaultTone && !isVaultUri)
            .memoryCachePolicy(if (isVaultUri) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .diskCachePolicy(if (isVaultUri) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .crossfade(if (isThumbnail) 0 else 140)
            .build()
    }

    val colorFilter = remember(tone.exposure, tone.contrast, tone.saturation, tone.warmth) {
        buildToneColorFilter(tone)
    }

    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        placeholder = if (isPreview) fallbackPainter else null,
        error = if (isPreview) fallbackPainter else ColorPainter(MaterialTheme.colorScheme.surfaceVariant),
        contentScale = contentScale,
        colorFilter = colorFilter,
        modifier = modifier
            .then(sizeResolver)
            .graphicsLayer {
                rotationZ = tone.rotationDegrees.toFloat() + tone.straightenDegrees
                val absStraighten = kotlin.math.abs(tone.straightenDegrees)
                if (absStraighten > 0.05f) {
                    val rad = Math.toRadians(absStraighten.toDouble())
                    val autoScale = (kotlin.math.cos(rad) + kotlin.math.sin(rad)).toFloat()
                    scaleX = autoScale
                    scaleY = autoScale
                }
            },
    )
}

fun buildToneColorFilter(tone: PhotoToneSpec): ColorFilter? {
    val isDefault = tone.exposure == 0f &&
        tone.contrast == 1f &&
        tone.saturation == 1f &&
        tone.warmth == 0f
    if (isDefault) return null

    val satMatrix = ColorMatrix().apply { setToSaturation(tone.saturation) }
    val arr = satMatrix.values

    val c = tone.contrast
    val b = tone.exposure * 70f + (1f - c) * 128f
    val warmR = tone.warmth * 24f
    val warmB = -tone.warmth * 24f

    val finalValues = floatArrayOf(
        arr[0] * c, arr[1] * c, arr[2] * c, 0f, b + warmR,
        arr[5] * c, arr[6] * c, arr[7] * c, 0f, b,
        arr[10] * c, arr[11] * c, arr[12] * c, 0f, b + warmB,
        0f, 0f, 0f, 1f, 0f,
    )
    return ColorFilter.colorMatrix(ColorMatrix(finalValues))
}

@Composable
fun StatusPillChip(
    label: String,
    icon: ImageVector,
    tint: Color = ObsidianTheme.colors.localOffline,
    backgroundColor: Color = tint.copy(alpha = 0.15f),
    borderColor: Color = tint.copy(alpha = 0.45f),
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.heightIn(min = 32.dp),
        shape = CircleShape,
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MonoSm,
                color = tint,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
fun ObsidianBadgeOverlay(
    label: String,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    if (label.isEmpty()) return
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.82f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MonoSm,
            color = textColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

enum class ObsidianNavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
) {
    PHOTOS("Photos", Icons.Rounded.PhotoLibrary, Icons.Outlined.PhotoLibrary, "nav_photos"),
    ALBUMS("Albums", Icons.Rounded.FolderCopy, Icons.Outlined.FolderCopy, "nav_albums"),
    SEARCH("Search", Icons.Rounded.Search, Icons.Outlined.Search, "nav_search"),
    VAULT("Vault", Icons.Rounded.Lock, Icons.Outlined.Lock, "nav_vault"),
}

@Composable
fun FloatingBottomNavBar(
    current: ObsidianNavTab,
    onNavigate: (ObsidianNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = ObsidianTheme.colors
    val gradient = ObsidianTheme.accentGradient

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, ext.glassBorder),
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ObsidianNavTab.entries.forEach { tab ->
                    val isSelected = tab == current
                    val itemModifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.background(brush = gradient, shape = CircleShape)
                            } else {
                                Modifier
                            },
                        )
                        .clickable { onNavigate(tab) }
                        .testTag(tab.testTag)
                        .padding(vertical = 6.dp, horizontal = 4.dp)

                    val contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.background
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }

                    Column(
                        modifier = itemModifier,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                            contentDescription = tab.label,
                            tint = contentColor,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
