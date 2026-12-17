package xyz.serenitty.big.appearance

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import xyz.serenitty.big.contract.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BigSignThemeTest {
    @Test
    fun allPalettesResolveBlackAndWallpaperIndependentlyInBothSystemModes() {
        for (palette in Palette.entries) for (systemDark in listOf(false, true)) for (pureBlack in listOf(false, true)) {
            val dark = isDarkAppearance(palette, pureBlack, systemDark)
            val wallpaper = if (dark) {
                darkColorScheme(primary = Color(0xFFB6F0CF), onPrimary = Color(0xFF083524))
            } else {
                lightColorScheme(primary = Color(0xFF155C3A), onPrimary = Color.White)
            }
            val bundled = resolveAppearanceColors(palette, pureBlack, false, systemDark, null)
            for (useWallpaper in listOf(false, true)) {
                val beforeAndroid12 = resolveAppearanceColors(palette, pureBlack, useWallpaper, systemDark, null)
                val fromAndroid12 = resolveAppearanceColors(palette, pureBlack, useWallpaper, systemDark, wallpaper)
                val name = "$palette systemDark=$systemDark pureBlack=$pureBlack wallpaper=$useWallpaper"
                assertEquals(name, bundled.accentRoles(), beforeAndroid12.accentRoles())
                assertEquals(name, bundled.background, beforeAndroid12.background)
                assertEquals(name, (if (useWallpaper) wallpaper else bundled).accentRoles(), fromAndroid12.accentRoles())
                if (useWallpaper) assertNotEquals(name, bundled.primary, fromAndroid12.primary)
                if (pureBlack || palette != Palette.MATERIAL || !useWallpaper) {
                    assertEquals(name, bundled.background, fromAndroid12.background)
                    assertEquals(name, bundled.surface, fromAndroid12.surface)
                }
                if (pureBlack) {
                    for (color in fromAndroid12.baseColors() + beforeAndroid12.baseColors()) {
                        assertEquals(name, Color.Black, color)
                    }
                } else {
                    assertEquals(name, palette.expectedStaticBackground(systemDark), bundled.background)
                }
                assertReadable(name, fromAndroid12)
                assertReadable(name, beforeAndroid12)
            }
        }
    }

    private fun Palette.expectedStaticBackground(dark: Boolean) = when (this) {
        Palette.MIST -> if (dark) Color(0xFF13151A) else Color(0xFFF1F3F7)
        Palette.MATERIAL -> (if (dark) darkColorScheme() else lightColorScheme()).background
        Palette.AMOLED -> Color(0xFF151515)
        Palette.DRACULA -> Color(0xFF282A36)
        Palette.NORD -> Color(0xFF2E3440)
        Palette.AYU -> Color(0xFF0F1419)
    }

    private fun ColorScheme.baseColors() = listOf(
        background, surface, surfaceVariant, surfaceTint, surfaceDim, surfaceBright, surfaceContainerLowest,
        surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
    )

    private fun ColorScheme.accentRoles() = listOf(
        primary, onPrimary, primaryContainer, onPrimaryContainer, secondary, onSecondary, secondaryContainer,
        onSecondaryContainer, tertiary, onTertiary, tertiaryContainer, onTertiaryContainer, inversePrimary,
    )

    private fun assertReadable(name: String, colors: ColorScheme) {
        with(colors) {
            val textPairs = listOf(
                onBackground to background, onSurface to surface, onSurfaceVariant to surfaceContainerHighest,
                primary to surface, onPrimary to primary, onPrimaryContainer to primaryContainer,
                onSecondary to secondary, onSecondaryContainer to secondaryContainer, onTertiary to tertiary,
                onTertiaryContainer to tertiaryContainer, error to background, inverseOnSurface to inverseSurface,
            )
            for ((ink, paper) in textPairs) {
                assertTrue("$name: text $ink on $paper", contrastRatio(ink, paper) >= 4.5f)
            }
            assertTrue("$name: outline on elevated panel", contrastRatio(outline, surfaceContainerHighest) >= 3f)
            assertTrue("$name: control boundary on surface", contrastRatio(outlineVariant, surface) >= 3f)
        }
    }
}
