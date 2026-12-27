package com.obsidianlens.feature.viewer

import android.net.Uri
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import android.graphics.Bitmap
import com.obsidianlens.core.decoders.DecodeStage
import com.obsidianlens.core.decoders.FormatMagicDetector
import com.obsidianlens.core.decoders.MediaEdgeCaseGuards
import com.obsidianlens.core.decoders.MotionPhotoParser
import com.obsidianlens.core.decoders.RawDecoderRouter
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.PhotoToneSpec
import com.obsidianlens.core.design.buildToneColorFilter
import com.obsidianlens.core.mediaindex.MediaFormatBadge
import com.obsidianlens.core.mediaindex.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import java.io.File

/**
 * Full-screen deep-zoom image viewer backed by `saket/telephoto` (`BitmapRegionDecoder` tiling)
 * + Coil 3 (including SVG support via `coil-svg`) + press-and-hold Motion Photo trailer playback.
 *
 * Handles 100+ MP images and panoramas with zero OOM crashes and yields horizontal drags
 * cleanly to parent [HorizontalPager] when unzoomed.
 */
@Composable
fun TelephotoZoomablePhoto(
    item: MediaItem,
    tone: PhotoToneSpec,
    isCurrentPage: Boolean,
    onSingleTap: () -> Unit,
    onZoomStateChanged: (isZoomed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val ext = ObsidianTheme.colors

    val adaptiveMaxZoom = remember(item.dimensions) {
        val dims = MediaEdgeCaseGuards.parseDimensions(item.dimensions)
        if (dims != null) {
            MediaEdgeCaseGuards.analyzePanoramaGeometry(dims.first, dims.second).adaptiveMaxZoomFactor
        } else {
            10f
        }
    }
    val zoomableState = rememberZoomableState(
        zoomSpec = ZoomSpec(maxZoomFactor = adaptiveMaxZoom),
    )
    val imageState = rememberZoomableImageState(zoomableState)

    val zoomFraction = zoomableState.zoomFraction ?: 0f
    val isZoomedIn = zoomFraction > 0.02f

    LaunchedEffect(isZoomedIn, isCurrentPage) {
        if (isCurrentPage) {
            onZoomStateChanged(isZoomedIn)
        }
    }

    // Reset zoom smoothly when paging away from this item
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage && isZoomedIn) {
            zoomableState.resetZoom(animationSpec = androidx.compose.animation.core.snap())
        }
    }

    val isMotionPhoto = item.isAnimated || item.badge == MediaFormatBadge.MOTION ||
        item.fileName.startsWith("MVIMG_", ignoreCase = true)
    val isRawPhoto = item.badge == MediaFormatBadge.RAW ||
        FormatMagicDetector.isRawExtensionOrMime(item.fileName, item.mimeType)

    var extractedTrailerFile by remember(item.id, item.contentUri) { mutableStateOf<File?>(null) }
    var isPlayingMotionTrailer by remember(item.id) { mutableStateOf(false) }

    // Camera RAW full-demosaic state: LibRaw is invoked STRICTLY when zooming full-screen,
    // never on timeline grid thumbnails or initial unzoomed framing.
    var zoomedRawBitmap by remember(item.id, item.contentUri) { mutableStateOf<Bitmap?>(null) }
    var rawDecoderBadge by remember(item.id, item.contentUri) { mutableStateOf<String?>(null) }

    val isVaultUri = item.contentUri?.startsWith("obsidian-vault://", ignoreCase = true) == true

    LaunchedEffect(isRawPhoto, isZoomedIn, isCurrentPage, item.contentUri) {
        val uriStr = item.contentUri
        if (isRawPhoto && !isVaultUri && isZoomedIn && isCurrentPage && zoomedRawBitmap == null && !uriStr.isNullOrBlank()) {
            val decoded = withContext(Dispatchers.IO) {
                RawDecoderRouter.decodeUriForStage(
                    context = context,
                    uri = Uri.parse(uriStr),
                    stage = DecodeStage.FULLSCREEN_ZOOM,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    maxDimensionPx = 3840,
                )
            }
            if (decoded.bitmap != null) {
                zoomedRawBitmap = decoded.bitmap
                rawDecoderBadge = if (decoded.usedNativeJni) "LIBRAW FULL" else "RAW FULL PREVIEW"
            }
        }
    }

    // Pre-extract embedded MP4 trailer off main thread for instant press-and-hold playback
    LaunchedEffect(item.contentUri, isMotionPhoto) {
        val uriStr = item.contentUri
        extractedTrailerFile = if (isMotionPhoto && !isVaultUri && !uriStr.isNullOrBlank()) {
            MotionPhotoParser.extractTrailerToCacheFile(context, Uri.parse(uriStr))
        } else {
            null
        }
    }

    val isDefaultTone = tone.exposure == 0f &&
        tone.contrast == 1f &&
        tone.saturation == 1f &&
        tone.warmth == 0f

    val model = remember(
        item.contentUri,
        item.remoteUrl,
        item.preferLocalRes,
        item.fallbackRes,
        isDefaultTone,
        zoomedRawBitmap,
        isVaultUri,
    ) {
        val data: Any = when {
            zoomedRawBitmap != null -> zoomedRawBitmap!!
            !item.contentUri.isNullOrEmpty() -> item.contentUri!!
            item.preferLocalRes || item.remoteUrl.isNullOrEmpty() -> item.fallbackRes
            else -> item.remoteUrl!!
        }
        ImageRequest.Builder(context)
            .data(data)
            .precision(Precision.EXACT)
            .allowHardware(isDefaultTone && zoomedRawBitmap == null && !isVaultUri)
            .memoryCachePolicy(if (isVaultUri) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .diskCachePolicy(if (isVaultUri) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .build()
    }

    val colorFilter = remember(tone.exposure, tone.contrast, tone.saturation, tone.warmth) {
        buildToneColorFilter(tone)
    }

    // Live motion simulation fallback for bundled sample Motion Photos without an external MP4 trailer
    val motionTransition = rememberInfiniteTransition(label = "motion_photo_preview")
    val livePreviewScale by motionTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "motion_scale",
    )

    val pressAndHoldModifier = if (isMotionPhoto && !isZoomedIn) {
        Modifier.pointerInput(item.id, isMotionPhoto) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                val startTime = System.currentTimeMillis()
                var triggered = false
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.count { it.pressed }
                    if (pressed != 1) {
                        if (triggered) isPlayingMotionTrailer = false
                        break
                    }
                    val heldMs = System.currentTimeMillis() - startTime
                    if (!triggered && heldMs >= 260L) {
                        triggered = true
                        isPlayingMotionTrailer = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(pressAndHoldModifier),
        contentAlignment = Alignment.Center,
    ) {
        ZoomableAsyncImage(
            model = model,
            contentDescription = item.title,
            state = imageState,
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
            onClick = { onSingleTap() },
            onLongClick = if (isMotionPhoto) {
                {
                    isPlayingMotionTrailer = true
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            } else {
                null
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    rotationZ = tone.rotationDegrees.toFloat()
                    if (isPlayingMotionTrailer && extractedTrailerFile == null) {
                        scaleX = livePreviewScale
                        scaleY = livePreviewScale
                    }
                }
                .testTag("telephoto_zoomable_image_${item.id}"),
        )

        // Real embedded Motion Photo MP4 trailer overlay played via hardware Media3 ExoPlayer
        if (isPlayingMotionTrailer && extractedTrailerFile != null) {
            MotionPhotoTrailerOverlay(
                trailerFile = extractedTrailerFile!!,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Auto-release Motion Photo playback if triggered via accessibility long-click
        LaunchedEffect(isPlayingMotionTrailer) {
            if (isPlayingMotionTrailer && extractedTrailerFile == null) {
                delay(3200L)
                isPlayingMotionTrailer = false
            }
        }

        // Subtle Motion Photo / Region Tiling HUD pills
        AnimatedVisibility(
            visible = isPlayingMotionTrailer,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 92.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = ext.glassSurface,
                border = BorderStroke(1.dp, ext.electricBlue),
                modifier = Modifier.testTag("motion_photo_live_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MotionPhotosOn,
                        contentDescription = null,
                        tint = ext.electricBlue,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (extractedTrailerFile != null) "MOTION • MP4 TRAILER" else "MOTION • LIVE",
                        style = MonoSm,
                        color = ext.electricBlue,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isZoomedIn && isCurrentPage,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 92.dp),
        ) {
            val zoomDisplay = String.format(java.util.Locale.US, "%.1fx", 1f + zoomFraction * 9f)
            Surface(
                shape = CircleShape,
                color = ext.glassSurface,
                border = BorderStroke(1.dp, ext.glassBorderStrong),
                modifier = Modifier.testTag("telephoto_zoom_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ZoomIn,
                        contentDescription = null,
                        tint = ext.electricBlue,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = when {
                            rawDecoderBadge != null -> "$zoomDisplay • $rawDecoderBadge"
                            imageState.isImageDisplayedInFullQuality -> "$zoomDisplay • TILED REGION"
                            else -> zoomDisplay
                        },
                        style = MonoSm,
                        color = ext.electricBlue,
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MotionPhotoTrailerOverlay(
    trailerFile: File,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val player = remember(trailerFile) {
        val renderersFactory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderersFactory).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            setMediaItem(ExoMediaItem.fromUri(Uri.fromFile(trailerFile)))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    Box(
        modifier = modifier.background(ObsidianTheme.colors.pureBlack),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    this.player = player
                }
            },
            update = { view -> view.player = player },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
