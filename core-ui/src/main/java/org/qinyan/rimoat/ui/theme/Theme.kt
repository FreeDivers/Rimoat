package org.qinyan.rimoat.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.graphics.Color
import org.qinyan.rimoat.data.AppColorMode
import android.app.Activity
import android.content.ContextWrapper
import androidx.core.view.WindowCompat
import androidx.compose.runtime.remember

val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    inversePrimary = LightInversePrimary,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceTint = LightSurfaceTint,
    inverseSurface = LightInverseSurface,
    inverseOnSurface = LightInverseOnSurface,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    scrim = LightScrim,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    surfaceDim = LightSurfaceDim,
    surfaceBright = LightSurfaceBright,
    surfaceContainerLowest = LightSurfaceContainerLowest,
    surfaceContainerLow = LightSurfaceContainerLow,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = LightSurfaceContainerHighest
)

val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    inversePrimary = DarkInversePrimary,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceTint = DarkSurfaceTint,
    inverseSurface = DarkInverseSurface,
    inverseOnSurface = DarkInverseOnSurface,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    scrim = DarkScrim,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    surfaceDim = DarkSurfaceDim,
    surfaceBright = DarkSurfaceBright,
    surfaceContainerLowest = DarkSurfaceContainerLowest,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest
)

@Composable
fun IrRemoteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    pureBlackBackground: Boolean = false,
    colorMode: AppColorMode? = null,
    content: @Composable () -> Unit
) {
    val resolvedDarkTheme = colorMode?.isDark(darkTheme) ?: darkTheme
    val view = LocalView.current
    LocalConfiguration.current
    val activityWindow = remember(view) {
        generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .firstOrNull()?.window
    }
    SideEffect {
        activityWindow?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !resolvedDarkTheme
                isAppearanceLightNavigationBars = !resolvedDarkTheme
            }
        }
    }
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (resolvedDarkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        resolvedDarkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialExpressiveTheme(
        // Override only the base surfaces; elevated containers keep their contrast.
        colorScheme = if (resolvedDarkTheme && pureBlackBackground) colorScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceDim = Color.Black,
            surfaceContainerLowest = Color.Black
        ) else colorScheme,
        typography = Typography,
        shapes = Shapes,
        motionScheme = ExpressiveMotionScheme,
        content = {
            CompositionLocalProvider(LocalSilentInteractionApplied provides true) {
                SoundEffectOnInteraction(enabled = false, content = content)
            }
        }
    )
}

internal val ExpressiveMotionScheme: MotionScheme = MotionScheme.expressive()
internal val StandardMotionScheme: MotionScheme = MotionScheme.standard()

/** True once an ancestor window host has disabled Compose click sound effects. */
internal val LocalSilentInteractionApplied = compositionLocalOf { false }

/** Avoids redundant nested SoundEffectOnInteraction wrappers inside the main themed window. */
@Composable
fun EnsureSilentInteraction(content: @Composable () -> Unit) {
    if (LocalSilentInteractionApplied.current) {
        content()
    } else {
        CompositionLocalProvider(LocalSilentInteractionApplied provides true) {
            SoundEffectOnInteraction(enabled = false, content = content)
        }
    }
}

/** Provides [StandardMotionScheme] only when not already active, avoiding nested MaterialTheme overhead per key/row. */
@Composable
fun ProvideStandardMotionScheme(content: @Composable () -> Unit) {
    if (MaterialTheme.motionScheme === StandardMotionScheme) {
        content()
    } else {
        MaterialTheme(motionScheme = StandardMotionScheme, content = content)
    }
}

/** True inside full-page expressive scaffolds so cards use crisp surfaceContainerLowest on light canvas. */
val LocalExpressiveCanvas = compositionLocalOf { false }

/** True inside modal bottom sheets so inner cards use [ExpressiveSurface.sheetCard] above [ExpressiveSurface.sheetContainer]. */
val LocalExpressiveSheetSurface = compositionLocalOf { false }

/** True inside modal dialogs so tonal fields and menus step above [androidx.compose.material3.ColorScheme.surfaceContainerHigh]. */
val LocalExpressiveDialogSurface = compositionLocalOf { false }

/**
 * Semantic surface hierarchy shared across all Compose screens and standalone components:
 * - Light full screen: tinted `surfaceContainer` canvas with pure white `surfaceContainerLowest` cards and floating menus.
 * - Dark / AMOLED full screen: base `surface` (`#121412` / `#000000`), elevated `surfaceContainerLow` cards,
 *   `surfaceContainerHigh` menus/dialogs, and `surfaceContainerHighest` menus hosted inside dialogs.
 * - Isolated test/preview hosts without a canvas provider fall back to `surfaceContainerLow` for visible card contrast.
 */
object ExpressiveSurface {
    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val canvas: Color
        @Composable @ReadOnlyComposable get() = if (isDark) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }

    val card: Color
        @Composable @ReadOnlyComposable get() = when {
            isDark -> MaterialTheme.colorScheme.surfaceContainerLow
            LocalExpressiveCanvas.current -> MaterialTheme.colorScheme.surfaceContainerLowest
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        }

    val sheetContainer: Color
        @Composable @ReadOnlyComposable get() = if (isDark) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }

    val sheetCard: Color
        @Composable @ReadOnlyComposable get() = if (isDark) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }

    val dialogCard: Color
        @Composable @ReadOnlyComposable get() = if (isDark) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }

    val menu: Color
        @Composable @ReadOnlyComposable get() = when {
            !isDark -> MaterialTheme.colorScheme.surfaceContainerLowest
            LocalExpressiveDialogSurface.current -> MaterialTheme.colorScheme.surfaceContainerHighest
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        }

    val selectedCard: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primaryContainer

    val onSelectedCard: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimaryContainer

    val scrolledTopBar: Color
        @Composable @ReadOnlyComposable get() = if (isDark) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
}

@Composable
fun ProvideExpressiveCanvas(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExpressiveCanvas provides true, content = content)
}

@Composable
fun ProvideExpressiveSheetSurface(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExpressiveSheetSurface provides true, content = content)
}
