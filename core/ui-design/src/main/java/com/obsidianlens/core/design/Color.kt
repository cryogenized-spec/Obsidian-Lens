package com.obsidianlens.core.design

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Obsidian Lens Core Surfaces
val Canvas = Color(0xFF070812)
val SurfaceObsidian = Color(0xFF0F1224)
val SurfaceContainer = Color(0xFF161B27)
val SurfaceContainerHigh = Color(0xFF1E2436)
val PureBlack = Color(0xFF000000)

// Text & Outlines
val OnSurface = Color(0xFFF1EFFF)
val OnSurfaceVariant = Color(0xFFAAAAB8)
val Outline = Color(0xFF5D5D6A)
val OutlineVariant = Color(0xFF2B303C)

// Brand Accents
val PrimaryBlue = Color(0xFF2563EB)
val OnPrimary = Color(0xFFFEFBFF)
val Sapphire = Color(0xFF3B82F6)
val Amethyst = Color(0xFFA855F7)
val ElectricBlue = Color(0xFF60A5FA)

// Semantic Status Tokens
val LocalOffline = Color(0xFF10B981)
val OnLocalOffline = Color(0xFF070812)
val VaultLocked = Color(0xFFA855F7)
val OnVaultLocked = Color(0xFF070812)
val HdrRaw = Color(0xFFF59E0B)
val OnHdrRaw = Color(0xFF070812)
val TrashWarning = Color(0xFFEF4444)
val OnTrashWarning = Color(0xFF070812)

// Subtle Glass Borders & Tints
val AmethystBorder = Color(0x33A855F7) // 20% opacity
val AmethystBorderStrong = Color(0x4DA855F7) // 30% opacity
val SurfaceGlass = Color(0xD90F1224) // ~85% opacity
val SurfaceGlassTop = Color(0xCC0F1224) // 80% opacity
val SurfaceGlassSheet = Color(0xE80F1224) // ~91% opacity

@Immutable
data class ObsidianExtendedColors(
    val sapphire: Color = Sapphire,
    val amethyst: Color = Amethyst,
    val electricBlue: Color = ElectricBlue,
    val localOffline: Color = LocalOffline,
    val vaultLocked: Color = VaultLocked,
    val hdrRaw: Color = HdrRaw,
    val trashWarning: Color = TrashWarning,
    val glassSurface: Color = SurfaceGlass,
    val glassTopBar: Color = SurfaceGlassTop,
    val glassSheet: Color = SurfaceGlassSheet,
    val glassBorder: Color = AmethystBorder,
    val glassBorderStrong: Color = AmethystBorderStrong,
    val pureBlack: Color = PureBlack,
)

val LocalObsidianColors = staticCompositionLocalOf { ObsidianExtendedColors() }
