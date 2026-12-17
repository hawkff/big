package xyz.serenitty.big.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import xyz.serenitty.big.contract.Glass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassCapabilityTest {
    @Test
    fun offStaysOffEvenOnUnsupportedDevices() {
        assertEquals(GlassCapability.OFF, resolveGlassCapability(Glass.OFF, 26, false, true, true))
    }

    @Test
    fun bothPresetsRequireApi34HardwareAndRespectBatteryAndContrast() {
        for (mode in listOf(Glass.FROSTED, Glass.REFRACTIVE)) {
            assertEquals(GlassCapability.OLD_ANDROID, resolveGlassCapability(mode, 33, true, false, false))
            assertEquals(GlassCapability.SOFTWARE, resolveGlassCapability(mode, 34, false, false, false))
            assertEquals(GlassCapability.POWER_SAVE, resolveGlassCapability(mode, 34, true, true, false))
            assertEquals(GlassCapability.HIGH_CONTRAST, resolveGlassCapability(mode, 36, true, false, true))
            assertEquals(GlassCapability.AVAILABLE, resolveGlassCapability(mode, 34, true, false, false))
        }
    }

    @Test
    fun tintProtectsSurfaceTextOverBlackOrWhiteBackdropAndRejectsUnreadableTheme() {
        val colors = listOf(Color.Black, Color.White)
        for ((panel, ink) in listOf(colors[0] to colors[1], colors[1] to colors[0])) {
            val tint = minimumToolbarTint(panel, ink)
            assertTrue(tint in 0.01f..0.99f)
            for (behind in colors) {
                val backing = panel.copy(alpha = tint).compositeOver(behind).luminance()
                val text = ink.luminance()
                assertTrue((maxOf(backing, text) + 0.05f) / (minOf(backing, text) + 0.05f) >= 4.5f)
            }
        }
        assertEquals(1f, minimumToolbarTint(Color.White, Color.White), 0f)
    }
}
