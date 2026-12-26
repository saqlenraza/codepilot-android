package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

enum class AccentPalette(val label: String, val swatch: Color) {
    CARBON_AMBER("Amber", InstrumentAmber),
    EMERALD_CYAN("Emerald", AccentEmeraldDark),
    MIDNIGHT_VIOLET("Violet", AccentVioletDark),
    CRIMSON_MONO("Cobalt", AccentCobaltDark),
    DYNAMIC("Amber", InstrumentAmber);

    companion object {
        val selectableEntries: List<AccentPalette> = listOf(
            CARBON_AMBER,
            EMERALD_CYAN,
            MIDNIGHT_VIOLET,
            CRIMSON_MONO
        )
    }
}

private data class AccentSpec(
    val darkPrimary: Color,
    val darkTint: Color,
    val lightPrimary: Color,
    val lightTint: Color,
    val lightOnTint: Color
)

private fun accentSpecFor(palette: AccentPalette): AccentSpec = when (palette) {
    AccentPalette.EMERALD_CYAN -> AccentSpec(
        darkPrimary = AccentEmeraldDark,
        darkTint = AccentEmeraldTintDark,
        lightPrimary = AccentEmeraldLight,
        lightTint = AccentEmeraldTintLight,
        lightOnTint = AccentEmeraldTextLight
    )
    AccentPalette.MIDNIGHT_VIOLET -> AccentSpec(
        darkPrimary = AccentVioletDark,
        darkTint = AccentVioletTintDark,
        lightPrimary = AccentVioletLight,
        lightTint = AccentVioletTintLight,
        lightOnTint = AccentVioletTextLight
    )
    AccentPalette.CRIMSON_MONO -> AccentSpec(
        darkPrimary = AccentCobaltDark,
        darkTint = AccentCobaltTintDark,
        lightPrimary = AccentCobaltLight,
        lightTint = AccentCobaltTintLight,
        lightOnTint = AccentCobaltTextLight
    )
    AccentPalette.CARBON_AMBER, AccentPalette.DYNAMIC -> AccentSpec(
        darkPrimary = InstrumentAmber,
        darkTint = InstrumentAmberTintDark,
        lightPrimary = InstrumentAmberLight,
        lightTint = InstrumentAmberTintLight,
        lightOnTint = InstrumentAmberTextLight
    )
}

@Immutable
data class FlightDeckSpacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp
)

object FlightDeckRadii {
    val Control: Dp = 12.dp
    val Sheet: Dp = 20.dp
}

val LocalFlightDeckColors = staticCompositionLocalOf { DarkFlightDeckColors }
val LocalSpacing = staticCompositionLocalOf { FlightDeckSpacing() }
val LocalSyntaxColors = staticCompositionLocalOf { DarkSyntaxColors }

object FlightDeckTheme {
    val colors: FlightDeckColors
        @Composable
        @ReadOnlyComposable
        get() = LocalFlightDeckColors.current

    val spacing: FlightDeckSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalSpacing.current
}

// Strictly two radii across the app: 12dp controls/cards, 20dp sheets/dialogs/large panels.
val CodePilotShapes = Shapes(
    extraSmall = RoundedCornerShape(FlightDeckRadii.Control),
    small = RoundedCornerShape(FlightDeckRadii.Control),
    medium = RoundedCornerShape(FlightDeckRadii.Control),
    large = RoundedCornerShape(FlightDeckRadii.Sheet),
    extraLarge = RoundedCornerShape(FlightDeckRadii.Sheet)
)

val DarkFlightDeckColorScheme: ColorScheme = darkColorScheme(
    primary = InstrumentAmber,
    onPrimary = Midnight,
    primaryContainer = InstrumentAmberTintDark,
    onPrimaryContainer = InstrumentAmber,
    secondary = Color(0xFFAAB6D0),
    onSecondary = Midnight,
    secondaryContainer = PanelElevated,
    onSecondaryContainer = Cloud,
    tertiary = CautionAmber,
    onTertiary = Midnight,
    tertiaryContainer = CautionTintDark,
    onTertiaryContainer = CautionAmber,
    background = Midnight,
    onBackground = Cloud,
    surface = Panel,
    onSurface = Cloud,
    surfaceVariant = PanelElevated,
    onSurfaceVariant = MutedDark,
    surfaceContainerLowest = Midnight,
    surfaceContainerLow = Panel,
    surfaceContainer = Panel,
    surfaceContainerHigh = PanelElevated,
    surfaceContainerHighest = Color(0xFF232F50),
    outline = Hairline,
    outlineVariant = Hairline,
    error = SignalRed,
    onError = Midnight,
    errorContainer = SignalRedTintDark,
    onErrorContainer = SignalRed
)

val LightFlightDeckColorScheme: ColorScheme = lightColorScheme(
    primary = InstrumentAmberLight,
    onPrimary = Color.White,
    primaryContainer = InstrumentAmberTintLight,
    onPrimaryContainer = InstrumentAmberTextLight,
    secondary = Color(0xFF3E4C6A),
    onSecondary = Color.White,
    secondaryContainer = LightPanelAlt,
    onSecondaryContainer = Midnight,
    tertiary = InstrumentAmberLight,
    onTertiary = Color.White,
    tertiaryContainer = CautionTintLight,
    onTertiaryContainer = InstrumentAmberTextLight,
    background = Cloud,
    onBackground = Midnight,
    surface = LightPanel,
    onSurface = Midnight,
    surfaceVariant = LightPanelAlt,
    onSurfaceVariant = MutedLight,
    surfaceContainerLowest = LightPanel,
    surfaceContainerLow = Cloud,
    surfaceContainer = LightPanel,
    surfaceContainerHigh = LightPanelAlt,
    surfaceContainerHighest = Color(0xFFD5DDEC),
    outline = LightHairline,
    outlineVariant = LightHairline,
    error = SignalRedLight,
    onError = Color.White,
    errorContainer = SignalRedTintLight,
    onErrorContainer = SignalRedLight
)

internal fun resolveFlightDeckColors(darkTheme: Boolean, accentPalette: AccentPalette): FlightDeckColors {
    val spec = accentSpecFor(accentPalette)
    return if (darkTheme) {
        DarkFlightDeckColors.copy(
            amber = spec.darkPrimary,
            amberTint = spec.darkTint,
            onAmberTint = spec.darkPrimary
        )
    } else {
        LightFlightDeckColors.copy(
            amber = spec.lightPrimary,
            amberTint = spec.lightTint,
            onAmberTint = spec.lightOnTint
        )
    }
}

internal fun resolveColorScheme(darkTheme: Boolean, accentPalette: AccentPalette): ColorScheme {
    val spec = accentSpecFor(accentPalette)
    return if (darkTheme) {
        DarkFlightDeckColorScheme.copy(
            primary = spec.darkPrimary,
            primaryContainer = spec.darkTint,
            onPrimaryContainer = spec.darkPrimary
        )
    } else {
        LightFlightDeckColorScheme.copy(
            primary = spec.lightPrimary,
            primaryContainer = spec.lightTint,
            onPrimaryContainer = spec.lightOnTint
        )
    }
}

@Composable
fun CodePilotTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accentPalette: AccentPalette = AccentPalette.CARBON_AMBER,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = resolveColorScheme(darkTheme, accentPalette)
    val flightDeckColors = resolveFlightDeckColors(darkTheme, accentPalette)
    val syntaxColors = if (darkTheme) DarkSyntaxColors else LightSyntaxColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(
        LocalFlightDeckColors provides flightDeckColors,
        LocalSpacing provides FlightDeckSpacing(),
        LocalSyntaxColors provides syntaxColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = CodePilotShapes,
            content = content
        )
    }
}
