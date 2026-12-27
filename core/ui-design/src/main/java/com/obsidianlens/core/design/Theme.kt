package com.obsidianlens.core.design

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

val ObsidianDarkColorScheme: ColorScheme = darkColorScheme(
    primary = PrimaryBlue,
    onPrimary = OnPrimary,
    secondary = Amethyst,
    onSecondary = OnVaultLocked,
    tertiary = ElectricBlue,
    onTertiary = Canvas,
    background = Canvas,
    onBackground = OnSurface,
    surface = SurfaceObsidian,
    onSurface = OnSurface,
    surfaceVariant = SurfaceContainer,
    onSurfaceVariant = OnSurfaceVariant,
    surfaceContainerLowest = Canvas,
    surfaceContainerLow = SurfaceObsidian,
    surfaceContainer = SurfaceContainer,
    surfaceContainerHigh = SurfaceContainerHigh,
    surfaceContainerHighest = SurfaceContainerHigh,
    outline = Outline,
    outlineVariant = OutlineVariant,
    error = TrashWarning,
    onError = OnTrashWarning,
)

val ObsidianShapes = Shapes(
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

val AccentGradient = Brush.horizontalGradient(
    colors = listOf(Sapphire, Amethyst),
)

val AccentVerticalGradient = Brush.verticalGradient(
    colors = listOf(Sapphire, Amethyst),
)

val AccentDiagonalGradient = Brush.linearGradient(
    colors = listOf(Sapphire, Amethyst),
)

object ObsidianTheme {
    val colors: ObsidianExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalObsidianColors.current

    val accentGradient: Brush
        @Composable
        get() {
            val ext = LocalObsidianColors.current
            return Brush.horizontalGradient(listOf(ext.sapphire, ext.amethyst))
        }

    val accentVerticalGradient: Brush
        @Composable
        get() {
            val ext = LocalObsidianColors.current
            return Brush.verticalGradient(listOf(ext.sapphire, ext.amethyst))
        }

    val accentDiagonalGradient: Brush
        @Composable
        get() {
            val ext = LocalObsidianColors.current
            return Brush.linearGradient(listOf(ext.sapphire, ext.amethyst))
        }
}

@Composable
fun ObsidianLensTheme(
    useDynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val colorScheme = if (useDynamicColor && supportsDynamic) {
        dynamicDarkColorScheme(context)
    } else {
        ObsidianDarkColorScheme
    }

    val extendedColors = if (useDynamicColor && supportsDynamic) {
        ObsidianExtendedColors(
            sapphire = colorScheme.primary,
            amethyst = colorScheme.tertiary,
            electricBlue = colorScheme.primaryContainer,
            vaultLocked = colorScheme.tertiary,
            glassSurface = colorScheme.surface.copy(alpha = 0.88f),
            glassTopBar = colorScheme.surface.copy(alpha = 0.82f),
            glassSheet = colorScheme.surfaceContainerLow.copy(alpha = 0.94f),
            glassBorder = colorScheme.primary.copy(alpha = 0.25f),
            glassBorderStrong = colorScheme.primary.copy(alpha = 0.42f),
        )
    } else {
        ObsidianExtendedColors()
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity
            if (activity != null) {
                val controller = WindowCompat.getInsetsController(activity.window, view)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
        }
    }

    CompositionLocalProvider(LocalObsidianColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ObsidianTypography,
            shapes = ObsidianShapes,
            content = content,
        )
    }
}
