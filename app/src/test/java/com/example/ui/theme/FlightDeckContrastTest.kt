package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class FlightDeckContrastTest {

    private fun linearize(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(color: Color): Double {
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun assertWcagAA(label: String, fg: Color, bg: Color, minRatio: Double = 4.5) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrast ratio ${"%.2f".format(ratio)}:1 is below required ${minRatio}:1",
            ratio >= minRatio
        )
    }

    @Test
    fun darkFlightDeckPalette_meetsWcagAA() {
        val d = DarkFlightDeckColors
        assertWcagAA("Dark primary text on Midnight", d.textPrimary, d.canvas)
        assertWcagAA("Dark primary text on Panel", d.textPrimary, d.panel)
        assertWcagAA("Dark muted text on Midnight", d.textMuted, d.canvas)
        assertWcagAA("Dark muted text on Panel", d.textMuted, d.panel)
        assertWcagAA("Dark onAmber on Instrument Amber", d.onAmber, d.amber)
        assertWcagAA("Dark Instrument Amber on Midnight", d.amber, d.canvas)
        assertWcagAA("Dark Instrument Amber on Panel", d.amber, d.panel)
        assertWcagAA("Dark onAmberTint on AmberTint", d.onAmberTint, d.amberTint)
        assertWcagAA("Dark Runway Green on Panel", d.success, d.panel)
        assertWcagAA("Dark Runway Green on SuccessTint", d.success, d.successTint)
        assertWcagAA("Dark Signal Red on Panel", d.error, d.panel)
        assertWcagAA("Dark Signal Red on ErrorTint", d.error, d.errorTint)
        assertWcagAA("Dark onError on Signal Red", d.onError, d.error)
        assertWcagAA("Dark Caution on CautionTint", d.caution, d.cautionTint)
        // Non-text UI control contrast (>= 3.0:1)
        assertWcagAA("Dark toggle OFF thumb on track", d.toggleOffThumb, d.toggleOffTrack, minRatio = 3.0)
    }

    @Test
    fun lightFlightDeckPalette_meetsWcagAA() {
        val l = LightFlightDeckColors
        assertWcagAA("Light primary text on Cloud", l.textPrimary, l.canvas)
        assertWcagAA("Light primary text on LightPanel", l.textPrimary, l.panel)
        assertWcagAA("Light muted text on Cloud", l.textMuted, l.canvas)
        assertWcagAA("Light muted text on LightPanel", l.textMuted, l.panel)
        assertWcagAA("Light onAmber on Deeper Amber", l.onAmber, l.amber)
        assertWcagAA("Light Deeper Amber on Cloud", l.amber, l.canvas)
        assertWcagAA("Light Deeper Amber on LightPanel", l.amber, l.panel)
        assertWcagAA("Light onAmberTint on AmberTint", l.onAmberTint, l.amberTint)
        assertWcagAA("Light Runway Green on Cloud", l.success, l.canvas)
        assertWcagAA("Light Runway Green on LightPanel", l.success, l.panel)
        assertWcagAA("Light Runway Green on SuccessTint", l.success, l.successTint)
        assertWcagAA("Light Signal Red on Cloud", l.error, l.canvas)
        assertWcagAA("Light Signal Red on LightPanel", l.error, l.panel)
        assertWcagAA("Light onError on Signal Red", l.onError, l.error)
        assertWcagAA("Light Caution on CautionTint", l.caution, l.cautionTint)
        // Non-text UI control contrast (>= 3.0:1)
        assertWcagAA("Light toggle OFF thumb on track", l.toggleOffThumb, l.toggleOffTrack, minRatio = 3.0)
    }
}
