package xyz.serenitty.big.appearance

import androidx.compose.ui.graphics.Color
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.Lettering
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignPreferences
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignAppearanceTest {
    @Test
    fun hexInputRoundTripsOpaqueColorsAndRejectsAlpha() {
        assertEquals(0xFF00A1F0.toInt(), parseSignColorHex("#00a1F0"))
        assertEquals(0xFF000000.toInt(), parseSignColorHex("000000"))
        assertEquals(0xFFFFFFFF.toInt(), parseSignColorHex("FFFFFF"))
        for (color in listOf(0xFF000000.toInt(), 0xFF00000A.toInt(), 0xFFABCDEF.toInt())) {
            val formatted = formatSignColorHex(color)
            assertEquals(7, formatted.length)
            assertEquals(color, parseSignColorHex(formatted))
        }
        for (invalid in listOf("", "#ABC", "#7FFFFFFF", "FFFFFFFF", "#GG0000", " ABCDEF", "+12345")) {
            assertNull(invalid, parseSignColorHex(invalid))
        }
    }

    @Test
    fun contrastIsIndependentOfWhichColorIsInk() {
        assertEquals(21f, contrastRatio(Color.White, Color.Black), 0.001f)
        assertEquals(contrastRatio(Color.White, Color.Black), contrastRatio(Color.Black, Color.White), 0.001f)
        assertEquals(1f, contrastRatio(Color.Gray, Color.Gray), 0.001f)
        assertTrue(contrastRatio(Color(0xFF777777), Color.White) < 4.5f)
        assertTrue(contrastRatio(Color(0xFF767676), Color.White) >= 4.5f)
    }

    @Test
    fun unknownImportedFontsUseSystemMediumWithoutRewritingTheId() {
        val imported = SignPreferences(font = "Unavailable family")
        assertEquals("sans-serif-medium", signFontFace(imported.font).id)
        assertEquals("Unavailable family", imported.font)
        for (face in SignFontFace.entries) assertEquals(face, signFontFace(face.id))
    }

    @Test
    fun amoledPresetAppliesNeutralBlackOnceAndDoesNotChangeSignColors() {
        val original = SignPreferences(font = "monospace", ink = 0xFFFFB454.toInt())
        val amoled = original.selectPalette(Palette.AMOLED)
        assertEquals(original.copy(palette = Palette.AMOLED, pureBlack = true, wallpaperAccent = false), amoled)
        val adjusted = amoled.copy(pureBlack = false, wallpaperAccent = true)
        // Choosing AMOLED again keeps the user's switches.
        assertEquals(adjusted, adjusted.selectPalette(Palette.AMOLED))
        assertEquals(adjusted.copy(palette = Palette.AYU), adjusted.selectPalette(Palette.AYU))
    }

    @Test
    fun materialYouTurnsWallpaperAccentsOnOnceAndMistFollowsTheSystem() {
        val mist = SignPreferences()
        assertEquals(Palette.MIST, mist.palette)
        assertFalse(mist.wallpaperAccent)
        val material = mist.selectPalette(Palette.MATERIAL)
        assertEquals(mist.copy(palette = Palette.MATERIAL, wallpaperAccent = true), material)
        val adjusted = material.copy(wallpaperAccent = false)
        assertEquals(adjusted, adjusted.selectPalette(Palette.MATERIAL))
        for (palette in listOf(Palette.MIST, Palette.MATERIAL)) {
            assertFalse(isDarkAppearance(palette, pureBlack = false, systemDark = false))
            assertTrue(isDarkAppearance(palette, pureBlack = false, systemDark = true))
            assertTrue(isDarkAppearance(palette, pureBlack = true, systemDark = false))
        }
        assertTrue(isDarkAppearance(Palette.NORD, pureBlack = false, systemDark = false))
    }

    @Test
    fun groupResetsTouchOnlyTheirOwnFieldsAndTogetherCoverEveryPreferenceButTheFlashNotice() {
        val custom = SignPreferences(
            palette = Palette.NORD, pureBlack = true, wallpaperAccent = false, font = "serif", ink = 0xFFFFB454.toInt(),
            paper = 0xFF112233.toInt(), haptics = false, lettering = Lettering.ROUND_LED, glass = Glass.REFRACTIVE, blurDp = 40,
            tintPercent = 90, rimPercent = 0, refractionPercent = 75, maxBrightness = false, attentionFlash = false,
            flashNoticeSeen = true, shakeToFlash = true,
        )
        val defaults = SignPreferences()
        assertEquals(
            custom.copy(font = defaults.font, ink = defaults.ink, paper = defaults.paper, lettering = defaults.lettering),
            custom.resetSignAppearance(),
        )
        assertEquals(
            defaults.copy(
                font = custom.font, ink = custom.ink, paper = custom.paper, lettering = custom.lettering, haptics = false,
                maxBrightness = false, attentionFlash = false, flashNoticeSeen = true, shakeToFlash = true,
            ),
            custom.resetAppAppearance(),
        )
        assertEquals(
            custom.copy(maxBrightness = true, attentionFlash = true, shakeToFlash = false, haptics = true),
            custom.resetPresentation(),
        )
        assertEquals(
            defaults.copy(flashNoticeSeen = true),
            custom.resetSignAppearance().resetAppAppearance().resetPresentation(),
        )
    }

    @Test
    fun flashNoticeIsNeededOnlyWhenAnUnseenChangeTurnsAFlashTriggerOn() {
        val off = SignPreferences(attentionFlash = false, shakeToFlash = false)
        assertTrue(off.needsFlashNotice(off.copy(attentionFlash = true)))
        assertTrue(off.needsFlashNotice(off.copy(shakeToFlash = true)))
        assertTrue(off.needsFlashNotice(off.resetPresentation()))
        assertFalse(off.needsFlashNotice(off.copy(maxBrightness = false)))
        assertFalse(SignPreferences().needsFlashNotice(SignPreferences().resetPresentation()))
        assertFalse(SignPreferences(shakeToFlash = true).needsFlashNotice(SignPreferences()))
        val seen = off.copy(flashNoticeSeen = true)
        assertFalse(seen.needsFlashNotice(seen.copy(attentionFlash = true, shakeToFlash = true)))
    }

    @Test
    fun hsvMatchesKnownColorsAndRoundTripsEveryOpaqueChannelValue() {
        assertArrayEquals(floatArrayOf(0f, 1f, 1f), signColorHsv(0xFFFF0000.toInt()), 0.0001f)
        assertArrayEquals(floatArrayOf(120f, 1f, 1f), signColorHsv(0xFF00FF00.toInt()), 0.0001f)
        assertArrayEquals(floatArrayOf(240f, 1f, 1f), signColorHsv(0xFF0000FF.toInt()), 0.0001f)
        assertArrayEquals(floatArrayOf(300f, 1f, 1f), signColorHsv(0xFFFF00FF.toInt()), 0.0001f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), signColorHsv(0xFF000000.toInt()), 0.0001f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), signColorHsv(0xFFFFFFFF.toInt()), 0.0001f)
        for (channel in 0..255) for (color in listOf(
            0xFF000000.toInt() or (channel shl 16) or 0x00B454,
            0xFF000000.toInt() or (channel shl 8) or 0x2200C0,
            0xFF000000.toInt() or channel or 0x88C000,
        )) {
            val hsv = signColorHsv(color)
            assertTrue(hsv[0] in 0f..360f && hsv[1] in 0f..1f && hsv[2] in 0f..1f)
            assertEquals(formatSignColorHex(color), formatSignColorHex(signColorFromHsv(hsv)))
        }
    }

    @Test
    fun resetGlassTuningKeepsTheCurrentPresetAndOtherPreferences() {
        val selected = SignPreferences(palette = Palette.NORD, pureBlack = true, font = "serif", glass = Glass.FROSTED)
        val tuned = selected.copy(blurDp = 40, tintPercent = 100, rimPercent = 0, refractionPercent = 55)
        assertEquals(selected, tuned.resetGlassTuning())
    }
}
