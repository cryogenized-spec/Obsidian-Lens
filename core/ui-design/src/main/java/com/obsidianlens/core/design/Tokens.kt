package com.obsidianlens.core.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/**
 * Spacing, corner radii, and motion tokens aligned 1:1 with Stitch design specs.
 */
object ObsidianSpacing {
    val GridGutter = 2.dp
    val GutterXs = 4.dp
    val GutterSm = 8.dp
    val GutterMd = 12.dp
    val GutterLg = 16.dp
    val GutterXl = 24.dp
    val Section = 32.dp
    val PageMargin = 16.dp
}

object ObsidianRadii {
    val Sm = RoundedCornerShape(4.dp)
    val Default = RoundedCornerShape(8.dp)
    val Md = RoundedCornerShape(12.dp)
    val Lg = RoundedCornerShape(16.dp)
    val Xl = RoundedCornerShape(24.dp)
    val SheetTop = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
}

object ObsidianMotion {
    const val STATE_CHANGE_MS = 100
    const val SURFACE_ENTER_MS = 220
    const val SURFACE_EXIT_MS = 150
}
