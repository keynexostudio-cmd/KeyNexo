package com.androidremote.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.androidremote.domain.model.AppAccentTheme
import com.androidremote.domain.model.AppAppearanceMode

/**
 * Colores semánticos centralizados para componentes específicos de AndroidRemote
 * (trackpad, franja de scroll, botones de mouse bloqueados, barra de productividad y estados).
 */
@Immutable
data class AndroidRemoteExtendedColors(
    val isDarkSurface: Boolean,
    val trackpadBackground: Color,
    val trackpadLockedBackground: Color,
    val trackpadLockedBorder: Color,
    val trackpadLockedText: Color,
    val scrollStripBackground: Color,
    val scrollStripArrow: Color,
    val scrollCapsuleBackground: Color,
    val scrollCapsuleBorder: Color,
    val scrollCapsuleGroove: Color,
    val mouseButtonLockedBackground: Color,
    val mouseButtonLockedContent: Color,
    val mouseButtonLockedBorder: Color,
    val toolbarCopyIcon: Color,
    val toolbarCutIcon: Color,
    val toolbarPasteIcon: Color,
    val modeToNumContainer: Color,
    val modeToNumBorder: Color,
    val modeToNumContent: Color,
    val modeToAlphaContainer: Color,
    val modeToAlphaBorder: Color,
    val modeToAlphaContent: Color,
    val enterKeyBackground: Color,
    val enterKeyContent: Color,
    val statusConnected: Color,
    val statusWarning: Color,
    val statusError: Color,
    val statusDisconnected: Color
)

@Immutable
data class ResolvedRemoteTheme(
    val effectiveMode: AppAppearanceMode,
    val colorScheme: ColorScheme,
    val extendedColors: AndroidRemoteExtendedColors
)

// --- Superficies base por modo de apariencia ---

private val DarkBackground = Color(0xFF0D0F12)
private val DarkOnBackground = Color(0xFFECEFF1)
private val DarkSurface = Color(0xFF161A20)
private val DarkOnSurface = Color(0xFFECEFF1)
private val DarkSurfaceVariant = Color(0xFF222831)
private val DarkOnSurfaceVariant = Color(0xFFB0BEC5)

private val LightBackground = Color(0xFFF8FAFC)
private val LightSurface = Color(0xFFFFFFFF)
private val LightSurfaceVariant = Color(0xFFE6ECF2)
private val LightOnSurface = Color(0xFF283443)
private val LightOnSurfaceVariant = Color(0xFF526274)

private val SoftGrayBackground = Color(0xFFE4E8ED)
private val SoftGraySurface = Color(0xFFF1F3F6)
private val SoftGraySurfaceVariant = Color(0xFFCDD5DF)
private val SoftGrayOnSurface = Color(0xFF263445)
private val SoftGrayOnSurfaceVariant = Color(0xFF536171)

private val CreamBackground = Color(0xFFF2E9DA)
private val CreamSurface = Color(0xFFFFF9EF)
private val CreamSurfaceVariant = Color(0xFFE5D6BF)
private val CreamOnSurface = Color(0xFF51432F)
private val CreamOnSurfaceVariant = Color(0xFF75654F)

// --- Paletas semánticas extendidas ---

private val DarkExtendedColors = AndroidRemoteExtendedColors(
    isDarkSurface = true,
    trackpadBackground = Color(0xFF12161C),
    trackpadLockedBackground = Color(0xFF1F1708),
    trackpadLockedBorder = Color(0xFFFFB74D),
    trackpadLockedText = Color(0xFFFFB74D),
    scrollStripBackground = Color(0xFF14181F),
    scrollStripArrow = Color(0xFFB0BEC5),
    scrollCapsuleBackground = Color(0xFF1E242E),
    scrollCapsuleBorder = Color(0xFF455A64),
    scrollCapsuleGroove = Color(0xFF90A4AE),
    mouseButtonLockedBackground = Color(0xFFFFB74D),
    mouseButtonLockedContent = Color(0xFF1B1200),
    mouseButtonLockedBorder = Color.White,
    toolbarCopyIcon = Color(0xFF5CA9FF),
    toolbarCutIcon = Color(0xFFFF8A80),
    toolbarPasteIcon = Color(0xFFFFB74D),
    modeToNumContainer = Color(0xFF1A314A),
    modeToNumBorder = Color(0xFF64B5F6),
    modeToNumContent = Color(0xFFE3F2FD),
    modeToAlphaContainer = Color(0xFF143A26),
    modeToAlphaBorder = Color(0xFF4ADE80),
    modeToAlphaContent = Color(0xFFDDFCE8),
    enterKeyBackground = Color(0xFF1976D2),
    enterKeyContent = Color.White,
    statusConnected = Color(0xFF81C784),
    statusWarning = Color(0xFFFFB74D),
    statusError = Color(0xFFE57373),
    statusDisconnected = Color(0xFF90A4AE)
)

private val LightExtendedColors = AndroidRemoteExtendedColors(
    isDarkSurface = false,
    trackpadBackground = Color(0xFFFFFFFF),
    trackpadLockedBackground = Color(0xFFFFF3D6),
    trackpadLockedBorder = Color(0xFFD97706),
    trackpadLockedText = Color(0xFF92400E),
    scrollStripBackground = Color(0xFFEEF2F6),
    scrollStripArrow = Color(0xFF475569),
    scrollCapsuleBackground = Color(0xFFDDE5EE),
    scrollCapsuleBorder = Color(0xFF94A3B8),
    scrollCapsuleGroove = Color(0xFF64748B),
    mouseButtonLockedBackground = Color(0xFFF59E0B),
    mouseButtonLockedContent = Color(0xFF1B1200),
    mouseButtonLockedBorder = Color(0xFF1E293B),
    toolbarCopyIcon = Color(0xFF1D4ED8),
    toolbarCutIcon = Color(0xFFDC2626),
    toolbarPasteIcon = Color(0xFFB45309),
    modeToNumContainer = Color(0xFFDBEAFE),
    modeToNumBorder = Color(0xFF1D4ED8),
    modeToNumContent = Color(0xFF1E3A8A),
    modeToAlphaContainer = Color(0xFFDCFCE7),
    modeToAlphaBorder = Color(0xFF15803D),
    modeToAlphaContent = Color(0xFF14532D),
    enterKeyBackground = Color(0xFF1976D2),
    enterKeyContent = Color.White,
    statusConnected = Color(0xFF15803D),
    statusWarning = Color(0xFFB45309),
    statusError = Color(0xFFB91C1C),
    statusDisconnected = Color(0xFF64748B)
)

private val SoftGrayExtendedColors = LightExtendedColors.copy(
    trackpadBackground = Color(0xFFECEFF3),
    trackpadLockedBackground = Color(0xFFF8E8C4),
    scrollStripBackground = Color(0xFFDCE2EA),
    scrollCapsuleBackground = Color(0xFFC5CFD9),
    scrollCapsuleBorder = Color(0xFF7B8B9E),
    scrollCapsuleGroove = Color(0xFF4F5E70)
)

private val CreamExtendedColors = LightExtendedColors.copy(
    trackpadBackground = Color(0xFFFFFAF2),
    trackpadLockedBackground = Color(0xFFFCE8C3),
    trackpadLockedBorder = Color(0xFFC26D0B),
    trackpadLockedText = Color(0xFF7C3A06),
    scrollStripBackground = Color(0xFFEBDFCC),
    scrollStripArrow = Color(0xFF63523B),
    scrollCapsuleBackground = Color(0xFFDCCBB1),
    scrollCapsuleBorder = Color(0xFF9C886C),
    scrollCapsuleGroove = Color(0xFF736148),
    mouseButtonLockedBorder = Color(0xFF3E2D16),
    statusDisconnected = Color(0xFF75654F)
)

private data class AccentTones(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color
)

private fun darkAccentTones(accent: AppAccentTheme): AccentTones = when (accent) {
    AppAccentTheme.GREEN -> AccentTones(
        primary = Color(0xFF2ECC71),
        onPrimary = Color(0xFF061E11),
        primaryContainer = Color(0xFF144029),
        onPrimaryContainer = Color(0xFFD7F8E5),
        secondary = Color(0xFF58D68D),
        onSecondary = Color(0xFF061E11)
    )
    AppAccentTheme.BLUE -> AccentTones(
        primary = Color(0xFF64B5F6),
        onPrimary = Color(0xFF0A0E14),
        primaryContainer = Color(0xFF1E3A5F),
        onPrimaryContainer = Color(0xFFE3F2FD),
        secondary = Color(0xFF90CAF9),
        onSecondary = Color(0xFF0A0E14)
    )
    AppAccentTheme.PURPLE -> AccentTones(
        primary = Color(0xFFB388FF),
        onPrimary = Color(0xFF1A0D33),
        primaryContainer = Color(0xFF3A2463),
        onPrimaryContainer = Color(0xFFEDE7F6),
        secondary = Color(0xFFCE93D8),
        onSecondary = Color(0xFF1A0D33)
    )
    AppAccentTheme.ORANGE -> AccentTones(
        primary = Color(0xFFFF9E40),
        onPrimary = Color(0xFF241200),
        primaryContainer = Color(0xFF54300E),
        onPrimaryContainer = Color(0xFFFFF0E0),
        secondary = Color(0xFFFFB74D),
        onSecondary = Color(0xFF241200)
    )
}

private fun lightAccentTones(accent: AppAccentTheme, warmSurface: Boolean = false): AccentTones = when (accent) {
    AppAccentTheme.GREEN -> AccentTones(
        primary = Color(0xFF15803D),
        onPrimary = Color.White,
        primaryContainer = if (warmSurface) Color(0xFFD4EBD8) else Color(0xFFD1FAE5),
        onPrimaryContainer = Color(0xFF064E3B),
        secondary = Color(0xFF16A34A),
        onSecondary = Color.White
    )
    AppAccentTheme.BLUE -> AccentTones(
        primary = Color(0xFF1D4ED8),
        onPrimary = Color.White,
        primaryContainer = if (warmSurface) Color(0xFFD7E3F5) else Color(0xFFDBEAFE),
        onPrimaryContainer = Color(0xFF1E3A8A),
        secondary = Color(0xFF2563EB),
        onSecondary = Color.White
    )
    AppAccentTheme.PURPLE -> AccentTones(
        primary = Color(0xFF7C3AED),
        onPrimary = Color.White,
        primaryContainer = if (warmSurface) Color(0xFFE5DCF5) else Color(0xFFEDE9FE),
        onPrimaryContainer = Color(0xFF4C1D95),
        secondary = Color(0xFF8B5CF6),
        onSecondary = Color.White
    )
    AppAccentTheme.ORANGE -> AccentTones(
        primary = Color(0xFFC2410C),
        onPrimary = Color.White,
        primaryContainer = if (warmSurface) Color(0xFFF5DFC6) else Color(0xFFFFEDD5),
        onPrimaryContainer = Color(0xFF7C2D12),
        secondary = Color(0xFFEA580C),
        onSecondary = Color.White
    )
}

fun resolveEffectiveAppearance(
    appearanceMode: AppAppearanceMode,
    systemDarkTheme: Boolean
): AppAppearanceMode = when (appearanceMode) {
    AppAppearanceMode.AUTOMATIC -> if (systemDarkTheme) AppAppearanceMode.DARK else AppAppearanceMode.LIGHT
    else -> appearanceMode
}

fun resolveRemoteTheme(
    appearanceMode: AppAppearanceMode,
    accentTheme: AppAccentTheme,
    systemDarkTheme: Boolean
): ResolvedRemoteTheme {
    val effective = resolveEffectiveAppearance(appearanceMode, systemDarkTheme)
    return when (effective) {
        AppAppearanceMode.DARK, AppAppearanceMode.AUTOMATIC -> {
            val tones = darkAccentTones(accentTheme)
            ResolvedRemoteTheme(
                effectiveMode = AppAppearanceMode.DARK,
                colorScheme = darkColorScheme(
                    primary = tones.primary,
                    onPrimary = tones.onPrimary,
                    primaryContainer = tones.primaryContainer,
                    onPrimaryContainer = tones.onPrimaryContainer,
                    secondary = tones.secondary,
                    onSecondary = tones.onSecondary,
                    tertiary = Color(0xFFFFB74D),
                    background = DarkBackground,
                    onBackground = DarkOnBackground,
                    surface = DarkSurface,
                    onSurface = DarkOnSurface,
                    surfaceVariant = DarkSurfaceVariant,
                    onSurfaceVariant = DarkOnSurfaceVariant
                ),
                extendedColors = DarkExtendedColors
            )
        }

        AppAppearanceMode.LIGHT -> {
            val tones = lightAccentTones(accentTheme, warmSurface = false)
            ResolvedRemoteTheme(
                effectiveMode = AppAppearanceMode.LIGHT,
                colorScheme = lightColorScheme(
                    primary = tones.primary,
                    onPrimary = tones.onPrimary,
                    primaryContainer = tones.primaryContainer,
                    onPrimaryContainer = tones.onPrimaryContainer,
                    secondary = tones.secondary,
                    onSecondary = tones.onSecondary,
                    tertiary = Color(0xFFB45309),
                    background = LightBackground,
                    onBackground = LightOnSurface,
                    surface = LightSurface,
                    onSurface = LightOnSurface,
                    surfaceVariant = LightSurfaceVariant,
                    onSurfaceVariant = LightOnSurfaceVariant
                ),
                extendedColors = LightExtendedColors
            )
        }

        AppAppearanceMode.SOFT_GRAY -> {
            val tones = lightAccentTones(accentTheme, warmSurface = false)
            ResolvedRemoteTheme(
                effectiveMode = AppAppearanceMode.SOFT_GRAY,
                colorScheme = lightColorScheme(
                    primary = tones.primary,
                    onPrimary = tones.onPrimary,
                    primaryContainer = tones.primaryContainer,
                    onPrimaryContainer = tones.onPrimaryContainer,
                    secondary = tones.secondary,
                    onSecondary = tones.onSecondary,
                    tertiary = Color(0xFFB45309),
                    background = SoftGrayBackground,
                    onBackground = SoftGrayOnSurface,
                    surface = SoftGraySurface,
                    onSurface = SoftGrayOnSurface,
                    surfaceVariant = SoftGraySurfaceVariant,
                    onSurfaceVariant = SoftGrayOnSurfaceVariant
                ),
                extendedColors = SoftGrayExtendedColors
            )
        }

        AppAppearanceMode.CREAM -> {
            val tones = lightAccentTones(accentTheme, warmSurface = true)
            ResolvedRemoteTheme(
                effectiveMode = AppAppearanceMode.CREAM,
                colorScheme = lightColorScheme(
                    primary = tones.primary,
                    onPrimary = tones.onPrimary,
                    primaryContainer = tones.primaryContainer,
                    onPrimaryContainer = tones.onPrimaryContainer,
                    secondary = tones.secondary,
                    onSecondary = tones.onSecondary,
                    tertiary = Color(0xFFB45309),
                    background = CreamBackground,
                    onBackground = CreamOnSurface,
                    surface = CreamSurface,
                    onSurface = CreamOnSurface,
                    surfaceVariant = CreamSurfaceVariant,
                    onSurfaceVariant = CreamOnSurfaceVariant
                ),
                extendedColors = CreamExtendedColors
            )
        }
    }
}

fun accentPreviewColor(
    accentTheme: AppAccentTheme,
    appearanceMode: AppAppearanceMode = AppAppearanceMode.DARK,
    systemDarkTheme: Boolean = true
): Color = resolveRemoteTheme(appearanceMode, accentTheme, systemDarkTheme).colorScheme.primary

fun appearanceSwatchColor(
    appearanceMode: AppAppearanceMode,
    systemDarkTheme: Boolean
): Color = when (resolveEffectiveAppearance(appearanceMode, systemDarkTheme)) {
    AppAppearanceMode.DARK, AppAppearanceMode.AUTOMATIC -> DarkBackground
    AppAppearanceMode.LIGHT -> LightBackground
    AppAppearanceMode.SOFT_GRAY -> SoftGrayBackground
    AppAppearanceMode.CREAM -> CreamBackground
}

val LocalAndroidRemoteColors = staticCompositionLocalOf { DarkExtendedColors }

object AndroidRemoteThemeTokens {
    val colors: AndroidRemoteExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAndroidRemoteColors.current
}

@Composable
fun AndroidRemoteTheme(
    appearanceMode: AppAppearanceMode = AppAppearanceMode.DEFAULT,
    accentTheme: AppAccentTheme = AppAccentTheme.DEFAULT,
    updateSystemBars: Boolean = true,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val resolved = resolveRemoteTheme(appearanceMode, accentTheme, systemDark)

    if (updateSystemBars) {
        val view = LocalView.current
        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.context as? Activity)?.window
                if (window != null) {
                    val bgArgb = resolved.colorScheme.background.toArgb()
                    window.statusBarColor = bgArgb
                    window.navigationBarColor = bgArgb
                    val insetsController = WindowCompat.getInsetsController(window, view)
                    val lightBars = !resolved.extendedColors.isDarkSurface
                    insetsController.isAppearanceLightStatusBars = lightBars
                    insetsController.isAppearanceLightNavigationBars = lightBars
                }
            }
        }
    }

    CompositionLocalProvider(LocalAndroidRemoteColors provides resolved.extendedColors) {
        MaterialTheme(
            colorScheme = resolved.colorScheme,
            content = content
        )
    }
}
