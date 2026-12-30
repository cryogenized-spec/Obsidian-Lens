package com.obsidianlens.feature.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.Display
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

data class UltraHdrDisplayCapability(
    val supportsGainMap: Boolean,
    val hdrSdrRatio: Float,
)

/**
 * Dynamically enables Android 14+ Ultra HDR gain-map rendering via [ActivityInfo.COLOR_MODE_HDR]
 * when viewing HDR photos with the HDR toggle enabled, and restores [ActivityInfo.COLOR_MODE_DEFAULT]
 * when toggled to SDR or leaving the viewer to conserve battery and display pipeline resources.
 */
@Composable
fun UltraHdrWindowEffect(
    hdrEnabled: Boolean,
    contentHasHdr: Boolean,
) {
    val context = LocalContext.current
    DisposableEffect(context, hdrEnabled, contentHasHdr) {
        val window = context.findActivity()?.window
        if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.colorMode = resolveTargetWindowColorMode(
                apiLevel = Build.VERSION.SDK_INT,
                hdrEnabled = hdrEnabled,
                contentHasHdr = contentHasHdr,
            )
        }
        onDispose {
            if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
            }
        }
    }
}

/**
 * Pure policy function for Ultra HDR gain-map vs SDR fallback window color mode:
 * enables [ActivityInfo.COLOR_MODE_HDR] only when API >= 34 (Android 14+ Ultra HDR gain map)
 * and both user toggle & media HDR flag are true;
 * otherwise cleanly returns [ActivityInfo.COLOR_MODE_DEFAULT] SDR fallback.
 */
fun resolveTargetWindowColorMode(
    apiLevel: Int,
    hdrEnabled: Boolean,
    contentHasHdr: Boolean,
): Int {
    if (!hdrEnabled || !contentHasHdr) return ActivityInfo.COLOR_MODE_DEFAULT
    return if (apiLevel >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ActivityInfo.COLOR_MODE_HDR
    } else {
        ActivityInfo.COLOR_MODE_DEFAULT
    }
}

/** Only known HDR photos on a capable display get the manual display-mode control. */
fun canShowUltraHdrControl(
    contentHasHdr: Boolean,
    isVideo: Boolean,
    displaySupportsGainMap: Boolean,
): Boolean = contentHasHdr && !isVideo && displaySupportsGainMap

@Composable
fun rememberUltraHdrCapability(): UltraHdrDisplayCapability {
    val view = LocalView.current
    val display: Display? = view.display
    val supportsGainMap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        display?.isHdr == true
    val ratio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && display != null) {
        if (display.isHdrSdrRatioAvailable) display.hdrSdrRatio else 1f
    } else {
        1f
    }
    return UltraHdrDisplayCapability(
        supportsGainMap = supportsGainMap,
        hdrSdrRatio = ratio,
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
