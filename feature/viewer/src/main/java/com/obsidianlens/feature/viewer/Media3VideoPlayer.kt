package com.obsidianlens.feature.viewer

import android.content.Context
import android.media.AudioManager
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.obsidianlens.core.cryptovault.VaultEncryptedMediaDataSource
import com.obsidianlens.core.cryptovault.VaultMediaStore
import com.obsidianlens.core.decoders.Media3LgplAudioPolicy
import com.obsidianlens.core.decoders.VideoAudioEngine
import com.obsidianlens.core.design.MonoMd
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.PhotoToneSpec
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.mediaindex.MediaItem
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

enum class VideoGestureMode {
    NONE,
    SEEK,
    BRIGHTNESS,
    VOLUME,
}

data class VideoPlayerUiState(
    val isPlaying: Boolean = true,
    val isMuted: Boolean = false,
    val speedIndex: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 42_000L,
    val isHardwareBacked: Boolean = false,
)

object VideoGestureMath {
    const val FRAME_STEP_MS = 33L // ~1 frame at 30 fps
    const val MAX_HORIZONTAL_SEEK_WINDOW_MS = 90_000L

    fun computeGestureSeekTarget(
        startPositionMs: Long,
        dragDeltaX: Float,
        viewportWidthPx: Float,
        durationMs: Long,
    ): Long {
        if (viewportWidthPx <= 0f || durationMs <= 0L) return startPositionMs
        val seekWindow = minOf(durationMs, MAX_HORIZONTAL_SEEK_WINDOW_MS)
        val deltaMs = ((dragDeltaX / viewportWidthPx) * seekWindow).toLong()
        return (startPositionMs + deltaMs).coerceIn(0L, durationMs)
    }

    fun computeVerticalLevel(
        startLevel: Float,
        dragDeltaY: Float,
        viewportHeightPx: Float,
        minValue: Float = 0f,
        maxValue: Float = 1f,
    ): Float {
        if (viewportHeightPx <= 0f) return startLevel.coerceIn(minValue, maxValue)
        val delta = -dragDeltaY / (viewportHeightPx * 0.65f)
        return (startLevel + delta).coerceIn(minValue, maxValue)
    }
}

/**
 * Hardware-backed AndroidX Media3 (ExoPlayer) playback surface with:
 * - Hardware MediaCodec decoding (`EXTENSION_RENDERER_MODE_OFF` + fallback)
 * - Horizontal drag gesture seek with live timecode HUD
 * - Left-edge vertical drag brightness & right-edge vertical drag volume controls
 * - Double-tap -10s / +10s seek
 * - Exact frame scrubbing (`SeekParameters.EXACT` + `-1F`/`+1F` frame stepping)
 */
@OptIn(UnstableApi::class)
@Composable
fun Media3VideoSurface(
    item: MediaItem,
    tone: PhotoToneSpec,
    isCurrentPage: Boolean,
    isPlaying: Boolean,
    isMuted: Boolean,
    playbackSpeed: Float,
    seekRequestMs: Long?,
    onSeekRequestConsumed: () -> Unit,
    onProgressUpdate: (positionMs: Long, durationMs: Long) -> Unit,
    onSingleTap: () -> Unit,
    onDismissSwipe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val ext = ObsidianTheme.colors
    val colors = MaterialTheme.colorScheme

    val hasRealUri = !item.contentUri.isNullOrBlank()
    val fallbackDurationMs = (if (item.videoDurationSeconds > 0) item.videoDurationSeconds else 42) * 1000L

    var currentPositionMs by remember(item.id) { mutableLongStateOf(0L) }
    var currentDurationMs by remember(item.id) { mutableLongStateOf(fallbackDurationMs) }

    // Gesture HUD state
    var gestureMode by remember { mutableStateOf(VideoGestureMode.NONE) }
    var gestureSeekTargetMs by remember { mutableLongStateOf(0L) }
    var gestureBrightness by remember { mutableFloatStateOf(0.7f) }
    var gestureVolume by remember { mutableFloatStateOf(0.6f) }
    var quickJumpLabel by remember { mutableStateOf<String?>(null) }

    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    // Resolve hardware MediaCodec vs optional LGPL-only libffmpegJNI.so (MKV/AVI/AC-3/DTS/E-AC-3/TrueHD)
    val videoAudioEngine = remember(item.fileName, item.mimeType) {
        Media3LgplAudioPolicy.resolveVideoAudioEngine(
            fileName = item.fileName,
            mimeType = item.mimeType,
        )
    }

    // Build hardware-accelerated ExoPlayer with optional LGPL-only FFmpeg audio extension
    // and O(1)-RAM 64 KB chunked AEAD DataSource when streaming a locked Vault video
    val exoPlayer: ExoPlayer? = remember(item.id, item.contentUri, item.isInVault, videoAudioEngine) {
        val vaultStore = VaultMediaStore.activeInstanceOrNull()
        val useVaultChunkedStream = (VaultEncryptedMediaDataSource.isVaultUri(item.contentUri) ||
            (item.isInVault && vaultStore?.hasEncryptedFile(item.id) == true)) &&
            vaultStore != null

        if (!hasRealUri && !useVaultChunkedStream) return@remember null
        val extensionMode = if (videoAudioEngine == VideoAudioEngine.MEDIA3_LGPL_FFMPEG) {
            // Hardware MediaCodec remains preferred; LGPL FfmpegAudioRenderer activates for AC-3/DTS/E-AC-3/TrueHD
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        } else {
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
        }
        val renderersFactory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(extensionMode)
            .setEnableDecoderFallback(true)

        val builder = ExoPlayer.Builder(context, renderersFactory)
        val playbackUri = if (useVaultChunkedStream) {
            builder.setMediaSourceFactory(
                DefaultMediaSourceFactory(VaultEncryptedMediaDataSource.Factory(vaultStore)),
            )
            VaultEncryptedMediaDataSource.buildUri(item.id).toString()
        } else {
            item.contentUri!!
        }

        builder
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setSeekParameters(SeekParameters.EXACT)
                setMediaItem(ExoMediaItem.fromUri(playbackUri))
                prepare()
            }
    }

    // Lifecycle & brightness cleanup
    DisposableEffect(exoPlayer, lifecycleOwner, context) {
        val window = context.findActivity()?.window
        val initialBrightness = window?.attributes?.screenBrightness ?: -1f

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                exoPlayer?.pause()
            } else if (event == Lifecycle.Event.ON_RESUME && isCurrentPage && isPlaying) {
                exoPlayer?.play()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer?.release()
            if (window != null) {
                val attrs = window.attributes
                attrs.screenBrightness = initialBrightness
                window.attributes = attrs
            }
        }
    }

    // Sync play/pause, mute, and playback speed to ExoPlayer
    LaunchedEffect(exoPlayer, isCurrentPage, isPlaying, isMuted, playbackSpeed) {
        exoPlayer?.let { player ->
            player.volume = if (isMuted) 0f else 1f
            player.playbackParameters = PlaybackParameters(playbackSpeed)
            if (isCurrentPage && isPlaying) {
                player.play()
            } else {
                player.pause()
            }
        }
    }

    // Apply external scrub / frame-step seek requests with exact frame accuracy
    LaunchedEffect(seekRequestMs, exoPlayer) {
        val target = seekRequestMs ?: return@LaunchedEffect
        val clamped = target.coerceIn(0L, currentDurationMs.coerceAtLeast(1L))
        if (exoPlayer != null) {
            exoPlayer.setSeekParameters(SeekParameters.EXACT)
            exoPlayer.seekTo(clamped)
        }
        currentPositionMs = clamped
        onProgressUpdate(clamped, currentDurationMs)
        onSeekRequestConsumed()
    }

    // Smooth 60ms position polling (ExoPlayer or offline sample simulation)
    LaunchedEffect(exoPlayer, isCurrentPage, isPlaying, playbackSpeed, gestureMode) {
        while (true) {
            if (exoPlayer != null) {
                val dur = exoPlayer.duration.takeIf { it > 0L } ?: fallbackDurationMs
                currentDurationMs = dur
                if (gestureMode != VideoGestureMode.SEEK) {
                    currentPositionMs = exoPlayer.currentPosition.coerceIn(0L, dur)
                    onProgressUpdate(currentPositionMs, dur)
                }
            } else if (isCurrentPage && isPlaying && gestureMode != VideoGestureMode.SEEK) {
                val step = (60f * playbackSpeed).toLong().coerceAtLeast(15L)
                val next = currentPositionMs + step
                currentPositionMs = if (next >= currentDurationMs) 0L else next
                onProgressUpdate(currentPositionMs, currentDurationMs)
            }
            delay(60L)
        }
    }

    LaunchedEffect(quickJumpLabel) {
        if (quickJumpLabel != null) {
            delay(750L)
            quickJumpLabel = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ext.pureBlack)
            .pointerInput(item.id, currentDurationMs) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = { offset ->
                        val isLeftHalf = offset.x < size.width / 2f
                        val deltaMs = if (isLeftHalf) -10_000L else 10_000L
                        val target = (currentPositionMs + deltaMs).coerceIn(0L, currentDurationMs)
                        exoPlayer?.seekTo(target)
                        currentPositionMs = target
                        onProgressUpdate(target, currentDurationMs)
                        quickJumpLabel = if (isLeftHalf) "-10s" else "+10s"
                    },
                )
            }
            .pointerInput(item.id, currentDurationMs) {
                var dragStartPositionMs = 0L
                var dragStartX = 0f
                var totalDragX = 0f
                var totalDragY = 0f
                var startBrightness = 0.7f
                var startVolume = 0.6f
                var isDismissSwipe = false

                detectDragGestures(
                    onDragStart = { startOffset ->
                        dragStartPositionMs = currentPositionMs
                        dragStartX = startOffset.x
                        totalDragX = 0f
                        totalDragY = 0f
                        isDismissSwipe = false
                        gestureMode = VideoGestureMode.NONE

                        val window = context.findActivity()?.window
                        val curBright = window?.attributes?.screenBrightness ?: -1f
                        startBrightness = if (curBright in 0f..1f) curBright else 0.65f
                        gestureBrightness = startBrightness

                        val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                        val curVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVol / 2)
                        startVolume = curVol.toFloat() / maxVol.toFloat()
                        gestureVolume = startVolume
                    },
                    onDragEnd = {
                        if (gestureMode == VideoGestureMode.SEEK) {
                            exoPlayer?.setSeekParameters(SeekParameters.EXACT)
                            exoPlayer?.seekTo(gestureSeekTargetMs)
                            currentPositionMs = gestureSeekTargetMs
                            onProgressUpdate(gestureSeekTargetMs, currentDurationMs)
                        } else if (isDismissSwipe && totalDragY > 220f) {
                            onDismissSwipe()
                        }
                        gestureMode = VideoGestureMode.NONE
                    },
                    onDragCancel = { gestureMode = VideoGestureMode.NONE },
                    onDrag = { change, dragAmount ->
                        totalDragX += dragAmount.x
                        totalDragY += dragAmount.y

                        if (gestureMode == VideoGestureMode.NONE &&
                            (abs(totalDragX) > 18f || abs(totalDragY) > 18f)
                        ) {
                            gestureMode = if (abs(totalDragX) > abs(totalDragY)) {
                                VideoGestureMode.SEEK
                            } else {
                                val normalizedX = dragStartX / size.width.toFloat().coerceAtLeast(1f)
                                when {
                                    normalizedX < 0.36f -> VideoGestureMode.BRIGHTNESS
                                    normalizedX > 0.64f -> VideoGestureMode.VOLUME
                                    else -> {
                                        isDismissSwipe = totalDragY > 0f
                                        VideoGestureMode.NONE
                                    }
                                }
                            }
                        }

                        when (gestureMode) {
                            VideoGestureMode.SEEK -> {
                                change.consume()
                                val target = VideoGestureMath.computeGestureSeekTarget(
                                    startPositionMs = dragStartPositionMs,
                                    dragDeltaX = totalDragX,
                                    viewportWidthPx = size.width.toFloat(),
                                    durationMs = currentDurationMs,
                                )
                                gestureSeekTargetMs = target
                                exoPlayer?.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                                exoPlayer?.seekTo(target)
                                onProgressUpdate(target, currentDurationMs)
                            }
                            VideoGestureMode.BRIGHTNESS -> {
                                change.consume()
                                val next = VideoGestureMath.computeVerticalLevel(
                                    startLevel = startBrightness,
                                    dragDeltaY = totalDragY,
                                    viewportHeightPx = size.height.toFloat(),
                                    minValue = 0.05f,
                                    maxValue = 1.0f,
                                )
                                gestureBrightness = next
                                context.findActivity()?.window?.let { win ->
                                    val attrs = win.attributes
                                    attrs.screenBrightness = next
                                    win.attributes = attrs
                                }
                            }
                            VideoGestureMode.VOLUME -> {
                                change.consume()
                                val next = VideoGestureMath.computeVerticalLevel(
                                    startLevel = startVolume,
                                    dragDeltaY = totalDragY,
                                    viewportHeightPx = size.height.toFloat(),
                                    minValue = 0f,
                                    maxValue = 1f,
                                )
                                gestureVolume = next
                                audioManager?.let { am ->
                                    val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                    val targetVol = (next * maxVol).toInt().coerceIn(0, maxVol)
                                    am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                }
                            }
                            VideoGestureMode.NONE -> Unit
                        }
                    },
                )
            }
            .testTag("media3_video_surface"),
        contentAlignment = Alignment.Center,
    ) {
        if (exoPlayer != null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        player = exoPlayer
                    }
                },
                update = { view -> view.player = exoPlayer },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // Bundled offline sample video frame preview
            ObsidianAsyncPhoto(
                contentUri = null,
                remoteUrl = item.remoteUrl,
                fallbackRes = item.fallbackRes,
                preferLocalRes = item.preferLocalRes,
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                tone = tone,
                isThumbnail = false,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Gesture Seek HUD
        AnimatedVisibility(
            visible = gestureMode == VideoGestureMode.SEEK,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ext.glassSurface,
                border = BorderStroke(1.dp, ext.electricBlue),
                modifier = Modifier.testTag("video_gesture_seek_hud"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val forward = gestureSeekTargetMs >= currentPositionMs
                    Icon(
                        imageVector = if (forward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                        contentDescription = null,
                        tint = ext.electricBlue,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "${formatMillis(gestureSeekTargetMs)} / ${formatMillis(currentDurationMs)}",
                        style = MonoMd,
                        color = colors.onSurface,
                    )
                }
            }
        }

        // Brightness / Volume Gesture HUD
        AnimatedVisibility(
            visible = gestureMode == VideoGestureMode.BRIGHTNESS || gestureMode == VideoGestureMode.VOLUME,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            val isBright = gestureMode == VideoGestureMode.BRIGHTNESS
            val level = if (isBright) gestureBrightness else gestureVolume
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ext.glassSurface,
                border = BorderStroke(1.dp, ext.glassBorderStrong),
                modifier = Modifier.testTag(if (isBright) "video_brightness_hud" else "video_volume_hud"),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (isBright) {
                                Icons.Rounded.Brightness6
                            } else if (level <= 0.01f) {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            },
                            contentDescription = null,
                            tint = ext.electricBlue,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "${(level * 100).toInt()}%",
                            style = MonoMd,
                            color = colors.onSurface,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { level },
                        color = ext.electricBlue,
                        trackColor = colors.surfaceContainerHigh,
                        modifier = Modifier
                            .width(120.dp)
                            .height(5.dp)
                            .clip(CircleShape),
                    )
                }
            }
        }

        // Double-tap -10s / +10s HUD
        AnimatedVisibility(
            visible = quickJumpLabel != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Surface(
                shape = CircleShape,
                color = ext.glassSurface,
                border = BorderStroke(1.dp, ext.electricBlue),
            ) {
                Text(
                    text = quickJumpLabel.orEmpty(),
                    style = MonoMd,
                    color = ext.electricBlue,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * Obsidian glass Media3 transport bar featuring frame-accurate slider scrubbing,
 * `-1F` / `+1F` single-frame stepping, play/pause, mute, and playback speed selector.
 */
@Composable
fun VideoTransportBar(
    isPlaying: Boolean,
    isMuted: Boolean,
    speedLabel: String,
    positionMs: Long,
    durationMs: Long,
    decoderLabel: String = "MEDIA3 • HW CODEC",
    onTogglePlay: () -> Unit,
    onScrubToMs: (Long) -> Unit,
    onStepFrameBackward: () -> Unit,
    onStepFrameForward: () -> Unit,
    onToggleMute: () -> Unit,
    onCycleSpeed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val safeDuration = durationMs.coerceAtLeast(1000L)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ext.glassSurface,
        border = BorderStroke(1.dp, ext.glassBorder),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(ObsidianTheme.accentGradient)
                        .clickable(onClick = onTogglePlay)
                        .testTag("viewer_play_pause_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(DesignR.string.cd_play_pause),
                        tint = colors.background,
                        modifier = Modifier.size(24.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Slider(
                        value = positionMs.coerceIn(0L, safeDuration).toFloat(),
                        onValueChange = { onScrubToMs(it.toLong()) },
                        valueRange = 0f..safeDuration.toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = ext.electricBlue,
                            activeTrackColor = ext.sapphire,
                            inactiveTrackColor = colors.surfaceContainerHigh,
                        ),
                        modifier = Modifier
                            .height(24.dp)
                            .testTag("viewer_video_scrubber"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatMillis(positionMs), style = MonoSm, color = ext.electricBlue)
                        Text(formatMillis(safeDuration), style = MonoSm, color = colors.onSurfaceVariant)
                    }
                }

                Surface(
                    onClick = onToggleMute,
                    shape = CircleShape,
                    color = colors.surfaceContainer,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("viewer_mute_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isMuted) {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            },
                            contentDescription = stringResource(DesignR.string.cd_mute),
                            tint = colors.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Surface(
                    onClick = onCycleSpeed,
                    shape = CircleShape,
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("viewer_speed_button"),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = speedLabel, style = MonoSm, color = colors.onSurface)
                    }
                }
            }

            // Precision frame-stepping row (-1F / +1F) + MediaCodec indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "$decoderLabel • DRAG SEEK/VOL/BRI",
                    style = MonoSm,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = onStepFrameBackward,
                        shape = CircleShape,
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("viewer_frame_prev_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = "Previous frame",
                                tint = colors.onSurface,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(text = "-1F", style = MonoSm, color = colors.onSurface)
                        }
                    }

                    Surface(
                        onClick = onStepFrameForward,
                        shape = CircleShape,
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("viewer_frame_next_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(text = "+1F", style = MonoSm, color = colors.onSurface)
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = "Next frame",
                                tint = colors.onSurface,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
