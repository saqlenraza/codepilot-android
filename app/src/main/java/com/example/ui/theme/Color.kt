package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// ============================================================================
// Flight Deck Brand Tokens (WCAG AA verified in both Dark and Light themes)
// ============================================================================

// Core neutral surfaces & ink
val Midnight = Color(0xFF0E1424)
val Panel = Color(0xFF151D33)
val PanelElevated = Color(0xFF1C2642)
val Hairline = Color(0xFF263250)
val Cloud = Color(0xFFEEF2F8)
val MutedDark = Color(0xFF8A96B3)

// Light theme surfaces & ink
val LightPanel = Color(0xFFFFFFFF)
val LightPanelAlt = Color(0xFFE3E9F4)
val LightHairline = Color(0xFFC8D2E4)
val MutedLight = Color(0xFF475470)

// Brand accents (WCAG AA verified in both Dark and Light themes)
val InstrumentAmber = Color(0xFFFFB020)
val InstrumentAmberTintDark = Color(0xFF2B2418)
val InstrumentAmberLight = Color(0xFF9A5500)      // 5.2:1 on Cloud, 5.9:1 on White, 5.9:1 with White text
val InstrumentAmberTintLight = Color(0xFFFFF1D6)
val InstrumentAmberTextLight = Color(0xFF7A4200)  // 7.1:1 on Amber tint

val AccentEmeraldDark = Color(0xFF3DDC97)
val AccentEmeraldTintDark = Color(0xFF132D2A)
val AccentEmeraldLight = Color(0xFF0E7A4B)
val AccentEmeraldTintLight = Color(0xFFDCF7EA)
val AccentEmeraldTextLight = Color(0xFF0B5D39)

val AccentVioletDark = Color(0xFFA78BFA)
val AccentVioletTintDark = Color(0xFF231E3D)
val AccentVioletLight = Color(0xFF6D28D9)
val AccentVioletTintLight = Color(0xFFEDE9FE)
val AccentVioletTextLight = Color(0xFF5B21B6)

val AccentCobaltDark = Color(0xFF60A5FA)
val AccentCobaltTintDark = Color(0xFF172540)
val AccentCobaltLight = Color(0xFF1D4ED8)
val AccentCobaltTintLight = Color(0xFFDBEAFE)
val AccentCobaltTextLight = Color(0xFF1E40AF)

// Semantic status signals (meaningful color only)
val RunwayGreen = Color(0xFF3DDC97)               // Success only (dark)
val RunwayGreenTintDark = Color(0xFF132D2A)
val RunwayGreenLight = Color(0xFF0E7A4B)          // Success only (light, 4.7:1 on Cloud, 5.4:1 on White)
val RunwayGreenTintLight = Color(0xFFDCF7EA)

val SignalRed = Color(0xFFFF5C5C)                 // Error & destructive only (dark, 6.0:1 with Midnight text)
val SignalRedTintDark = Color(0xFF2E1B28)
val SignalRedLight = Color(0xFFC62828)            // Error & destructive only (light, 5.1:1 on Cloud, 5.8:1 on White)
val SignalRedTintLight = Color(0xFFFEE4E4)

val CautionAmber = Color(0xFFF5A524)              // Risky states outline/accent (dark)
val CautionTintDark = Color(0xFF2A2319)
val CautionOutlineLight = Color(0xFFC47600)       // Risky states outline (light)
val CautionTintLight = Color(0xFFFFF3D6)

// Legacy semantic aliases retained for compatibility across screens (remapped strictly to Flight Deck)
val SignalSuccess = RunwayGreen
val SignalError = SignalRed
val SignalWarning = CautionAmber
val SignalInfo = InstrumentAmber

// Semantic token bundle for Flight Deck UI (avoids hard-coded hex values in screens)
@Immutable
data class FlightDeckColors(
    val isDark: Boolean,
    val canvas: Color,
    val panel: Color,
    val panelAlt: Color,
    val hairline: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val amber: Color,
    val onAmber: Color,
    val amberTint: Color,
    val onAmberTint: Color,
    val success: Color,
    val successTint: Color,
    val error: Color,
    val onError: Color,
    val errorTint: Color,
    val caution: Color,
    val cautionOutline: Color,
    val cautionTint: Color,
    val toggleOffTrack: Color,
    val toggleOffThumb: Color,
    val toggleOffBorder: Color
)

val DarkFlightDeckColors = FlightDeckColors(
    isDark = true,
    canvas = Midnight,
    panel = Panel,
    panelAlt = PanelElevated,
    hairline = Hairline,
    textPrimary = Cloud,
    textMuted = MutedDark,
    amber = InstrumentAmber,
    onAmber = Midnight,
    amberTint = InstrumentAmberTintDark,
    onAmberTint = InstrumentAmber,
    success = RunwayGreen,
    successTint = RunwayGreenTintDark,
    error = SignalRed,
    onError = Midnight,
    errorTint = SignalRedTintDark,
    caution = CautionAmber,
    cautionOutline = CautionAmber,
    cautionTint = CautionTintDark,
    toggleOffTrack = PanelElevated,
    toggleOffThumb = MutedDark,
    toggleOffBorder = Color(0xFF425178)
)

val LightFlightDeckColors = FlightDeckColors(
    isDark = false,
    canvas = Cloud,
    panel = LightPanel,
    panelAlt = LightPanelAlt,
    hairline = LightHairline,
    textPrimary = Midnight,
    textMuted = MutedLight,
    amber = InstrumentAmberLight,
    onAmber = Color.White,
    amberTint = InstrumentAmberTintLight,
    onAmberTint = InstrumentAmberTextLight,
    success = RunwayGreenLight,
    successTint = RunwayGreenTintLight,
    error = SignalRedLight,
    onError = Color.White,
    errorTint = SignalRedTintLight,
    caution = InstrumentAmberLight,
    cautionOutline = CautionOutlineLight,
    cautionTint = CautionTintLight,
    toggleOffTrack = Color(0xFFD5DDEC),
    toggleOffThumb = Color(0xFF475470),
    toggleOffBorder = Color(0xFF8C9BB8)
)

// Syntax Highlighting Palette (harmonized with Midnight/Panel & Cloud/White)
@Immutable
data class SyntaxColors(
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val type: Color,
    val function: Color,
    val tag: Color,
    val operator: Color,
    val diffAddBg: Color,
    val diffAddText: Color,
    val diffDelBg: Color,
    val diffDelText: Color
)

val DarkSyntaxColors = SyntaxColors(
    keyword = Color(0xFFFFB020),
    string = Color(0xFF3DDC97),
    number = Color(0xFFF6C873),
    comment = Color(0xFF6B7898),
    type = Color(0xFF9FB8E8),
    function = Color(0xFFE2E8F5),
    tag = Color(0xFFFF8A8A),
    operator = Color(0xFF8A96B3),
    diffAddBg = Color(0xFF122C27),
    diffAddText = Color(0xFF3DDC97),
    diffDelBg = Color(0xFF2F1A24),
    diffDelText = Color(0xFFFF7A7A)
)

val LightSyntaxColors = SyntaxColors(
    keyword = Color(0xFF9A5500),
    string = Color(0xFF0E7A4B),
    number = Color(0xFF8C4A00),
    comment = Color(0xFF64728D),
    type = Color(0xFF24497A),
    function = Color(0xFF0E1424),
    tag = Color(0xFFC62828),
    operator = Color(0xFF475470),
    diffAddBg = Color(0xFFDCF7EA),
    diffAddText = Color(0xFF0E643E),
    diffDelBg = Color(0xFFFEE4E4),
    diffDelText = Color(0xFFA31D1D)
)
