package xyz.serenitty.big.appearance

import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.Lettering
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SettingsGroup
import xyz.serenitty.big.contract.SignPreferences
import androidx.compose.ui.unit.dp
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun indexSummarizesCurrentValuesOpensEachGroupAndShowsTheVersion() {
        val settings = SignPreferences(
            font = "serif", lettering = Lettering.SQUARE_LED, palette = Palette.NORD,
            maxBrightness = false, attentionFlash = false, haptics = false,
        )
        val opened = mutableListOf<SettingsGroup>()
        var backs = 0
        compose.setContent { BigSignTheme(settings) { SettingsIndex(settings, { opened += it }, { backs++ }) } }
        compose.onNodeWithText(summary(label(R.string.appearance_font_serif), label(R.string.appearance_square_led))).assertIsDisplayed()
        compose.onNodeWithText(
            summary(
                labeled(R.string.appearance_palette, label(R.string.appearance_nord)),
                labeled(R.string.appearance_glass, label(R.string.appearance_glass_off)),
            ),
        ).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.appearance_summary_off)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.appearance_summary_data)).assertIsDisplayed()
        for (group in SettingsGroup.entries) compose.onNodeWithText(label(group.label)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SettingsGroup.entries, opened) }
        val version = compose.activity.packageManager.getPackageInfo(compose.activity.packageName, 0).versionName
        compose.onNodeWithText(compose.activity.getString(R.string.platform_app_version, version)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.appearance_back)).performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test
    fun appGroupSelectsPaletteTogglesShowsIconsInlineAndResetsOnlyAppFields() {
        val kept = SignPreferences(haptics = false, ink = 0xFFFFB454.toInt(), shakeToFlash = true)
        var settings by mutableStateOf(kept)
        var backs = 0
        compose.setContent {
            BigSignTheme(settings) {
                SettingsScreen(settings, { settings = it }, { backs++ }, SettingsGroup.APP) { Text("Data controls") }
            }
        }
        compose.onNodeWithText("Data controls").assertDoesNotExist()
        // AMOLED turns pure black on, so its preview ring is black before it is chosen.
        val amoled = compose.onNodeWithText(label(R.string.appearance_amoled)).scrollBelowToolbar().captureToImage().toPixelMap()
        val ring = with(compose.density) { 22.dp.roundToPx() }
        assertEquals(0xFF000000.toInt(), amoled[ring, amoled.height / 2].toArgb())
        tap(R.string.appearance_amoled)
        compose.onNodeWithText(label(R.string.appearance_amoled)).assertIsSelected()
        compose.runOnIdle { assertEquals(kept.copy(palette = Palette.AMOLED, pureBlack = true, wallpaperAccent = false), settings) }
        compose.onNodeWithText(label(R.string.appearance_pure_black)).assertIsOn()
        tap(R.string.appearance_pure_black)
        if (Build.VERSION.SDK_INT >= 31) {
            tap(R.string.appearance_wallpaper)
        } else {
            compose.onNodeWithText(label(R.string.appearance_wallpaper)).assertIsNotEnabled()
            compose.onNodeWithText(label(R.string.appearance_wallpaper_unavailable)).assertIsDisplayed()
        }
        compose.runOnIdle {
            assertEquals(false, settings.pureBlack)
            assertEquals(Build.VERSION.SDK_INT >= 31, settings.wallpaperAccent)
        }
        compose.onNodeWithText(label(R.string.platform_icon_heading)).scrollBelowToolbar().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.platform_icon_big)).scrollBelowToolbar().assertIsDisplayed()
        tap(R.string.appearance_reset_app)
        compose.runOnIdle { assertEquals(kept, settings) }
        compose.onNodeWithContentDescription(label(R.string.appearance_back)).performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test
    fun signColorPickerDraftsFromSwatchesSlidersAndHexBeforeApplyAndResetKeepsOtherGroups() {
        val kept = SignPreferences(haptics = false, palette = Palette.NORD)
        var settings by mutableStateOf(kept)
        compose.setContent {
            BigSignTheme(settings) { SettingsScreen(settings, { settings = it }, {}, SettingsGroup.SIGN) {} }
        }
        tap(R.string.appearance_ink)
        val field = compose.onNode(hasSetTextAction())
        field.performScrollTo().performClick().assertIsFocused().performTextReplacement("#80FFFFFF")
        compose.onNodeWithText(label(R.string.appearance_color_apply)).performScrollTo().assertIsNotEnabled()
        tapInSheet(R.string.appearance_swatch_black)
        // Some IMEs stay visible after a hide request; the warning and actions must remain reachable.
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.appearance_contrast_warning)).performScrollTo().assertIsDisplayed()
        // An incomplete edit keeps the last valid draft everywhere but cannot be applied.
        field.performScrollTo().performTextReplacement("#0000")
        compose.onNodeWithText(label(R.string.appearance_color_apply)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.appearance_contrast_warning)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.appearance_brightness))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, percent(0)))
        compose.runOnIdle { assertEquals(0xFFFFFFFF.toInt(), settings.ink) }
        field.performTextReplacement("#000000")
        tapInSheet(R.string.appearance_color_apply)
        compose.runOnIdle { assertEquals(0xFF000000.toInt(), settings.ink) }
        field.assertDoesNotExist()

        tap(R.string.appearance_paper)
        tapInSheet(R.string.appearance_swatch_amber)
        // The picker renders the draft sign before anything is applied.
        assertSamplePaper(0xFFFFB454.toInt())
        field.performScrollTo().performTextReplacement("#FFB4")
        assertSamplePaper(0xFFFFB454.toInt())
        compose.onNodeWithText(label(R.string.appearance_color_apply)).performScrollTo().assertIsNotEnabled()
        val brightness = compose.onNodeWithContentDescription(label(R.string.appearance_brightness)).performScrollTo()
        brightness.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        field.assert(hasText("#000000"))
        // Hue and saturation survive a trip through black.
        brightness.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(100f)) }
        field.assert(hasText("#FFB454"))
        compose.runOnIdle { assertEquals(0xFF000000.toInt(), settings.paper) }
        tapInSheet(R.string.appearance_color_apply)
        tap(R.string.appearance_swap)
        compose.runOnIdle {
            assertEquals(0xFFFFB454.toInt(), settings.ink)
            assertEquals(0xFF000000.toInt(), settings.paper)
        }

        tap(R.string.appearance_font_serif)
        compose.onNodeWithText(label(R.string.appearance_font_serif)).assertIsSelected()
        tap(R.string.appearance_square_led)
        compose.runOnIdle {
            assertEquals("serif", settings.font)
            assertEquals(Lettering.SQUARE_LED, settings.lettering)
        }
        tap(R.string.appearance_reset_sign)
        compose.runOnIdle { assertEquals(kept, settings) }
    }

    @Test
    fun glassUnderAdvancedCommitsBoundedValuesAndRefractionIsOnlyEnabledInRefractiveMode() {
        val initial = SignPreferences(haptics = false, palette = Palette.NORD)
        var settings by mutableStateOf(initial)
        compose.setContent {
            BigSignTheme(settings) { SettingsScreen(settings, { settings = it }, {}, SettingsGroup.APP) {} }
        }
        compose.onNodeWithContentDescription(label(R.string.appearance_glass_blur)).assertDoesNotExist()
        tap(R.string.appearance_advanced)
        compose.onNodeWithText(label(R.string.appearance_advanced))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.appearance_expanded)))
        tap(R.string.appearance_glass_frosted)
        if (Build.VERSION.SDK_INT < 34) {
            compose.onNodeWithText(label(R.string.glass_old_android)).performScrollTo().assertIsDisplayed()
        }
        val refraction = compose.onNodeWithContentDescription(label(R.string.appearance_glass_refraction))
        refraction.performScrollTo().assertIsNotEnabled()
        val blur = compose.onNodeWithContentDescription(label(R.string.appearance_glass_blur))
        blur.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(68f)) }
        compose.runOnIdle { assertEquals(40, settings.blurDp) }
        tap(R.string.appearance_glass_refractive)
        refraction.performScrollTo().assertIsEnabled()
        refraction.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(57f)) }
        compose.runOnIdle { assertEquals(57, settings.refractionPercent) }
        tap(R.string.appearance_glass_reset)
        compose.runOnIdle { assertEquals(initial.copy(glass = Glass.REFRACTIVE), settings) }
    }

    @Test
    fun turningFlashOnShowsThePhotosensitivityNoticeOnceAndCancelChangesNothing() {
        val initial = SignPreferences(haptics = false, attentionFlash = false)
        var settings by mutableStateOf(initial)
        compose.setContent {
            BigSignTheme(settings) { SettingsScreen(settings, { settings = it }, {}, SettingsGroup.PRESENTATION) {} }
        }
        // Shaking triggers the attention flash, so its row is off and explains why until flashing is on.
        compose.onNodeWithText(label(R.string.appearance_shake_flash)).assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText(label(R.string.appearance_shake_flash_needs_flash)).assertExists()
        for (trigger in listOf(R.string.appearance_attention_flash, R.string.appearance_reset_presentation)) {
            tap(trigger)
            assertNoticeScrolls()
            compose.onNodeWithText(label(R.string.appearance_cancel)).performClick()
            compose.onNodeWithText(label(R.string.appearance_flash_notice_title)).assertDoesNotExist()
            compose.runOnIdle { assertEquals(initial, settings) }
        }

        tap(R.string.appearance_attention_flash)
        compose.onNodeWithText(label(R.string.appearance_flash_notice_confirm)).performClick()
        compose.runOnIdle { assertEquals(initial.copy(attentionFlash = true, flashNoticeSeen = true), settings) }
        tap(R.string.appearance_shake_flash)
        compose.onNodeWithText(label(R.string.appearance_flash_notice_title)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.appearance_shake_flash)).assertIsEnabled().assertIsOn()
        compose.onNodeWithText(label(R.string.appearance_max_brightness)).assertIsOn()
        tap(R.string.appearance_max_brightness)
        compose.onNodeWithText(label(R.string.appearance_max_brightness)).assertIsOff()
        tap(R.string.appearance_reset_presentation)
        compose.onNodeWithText(label(R.string.appearance_flash_notice_title)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(SignPreferences(flashNoticeSeen = true), settings) }
    }

    @Test
    fun pickerSlidersDrawTheColorsOfTheirRanges() {
        var settings by mutableStateOf(SignPreferences(haptics = false))
        compose.setContent {
            BigSignTheme(settings) { SettingsScreen(settings, { settings = it }, {}, SettingsGroup.SIGN) {} }
        }
        tap(R.string.appearance_paper)
        tapInSheet(R.string.appearance_swatch_amber)

        // Amber sits near the start of the hue range, so these samples are away from the thumb.
        val third = sliderTrack(R.string.appearance_hue, 0.33f)
        assertTrue("Hue track at a third is $third", third.green > third.red && third.green > third.blue)
        val twoThirds = sliderTrack(R.string.appearance_hue, 0.66f)
        assertTrue("Hue track at two thirds is $twoThirds", twoThirds.blue > twoThirds.red && twoThirds.blue > twoThirds.green)
        fun Color.spread() = maxOf(red, green, blue) - minOf(red, green, blue)
        val gray = sliderTrack(R.string.appearance_saturation, 0.1f)
        val full = sliderTrack(R.string.appearance_saturation, 0.9f)
        assertTrue("Saturation track runs from $gray to $full", gray.spread() < 0.2f && full.spread() > 0.5f)
        val dark = sliderTrack(R.string.appearance_brightness, 0.1f)
        val light = sliderTrack(R.string.appearance_brightness, 0.6f)
        assertTrue("Brightness track runs from $dark to $light", dark.luminance() < 0.05f && light.luminance() > dark.luminance() + 0.1f)
        compose.onNodeWithContentDescription(label(R.string.appearance_brightness))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, percent(100)))
    }

    @Test
    fun resetThatWouldTurnFlashOnAppliesOnlyAfterTheNotice() {
        var settings by mutableStateOf(SignPreferences(haptics = false, attentionFlash = false, maxBrightness = false))
        compose.setContent {
            BigSignTheme(settings) { SettingsScreen(settings, { settings = it }, {}, SettingsGroup.PRESENTATION) {} }
        }
        tap(R.string.appearance_reset_presentation)
        assertNoticeScrolls()
        compose.onNodeWithText(label(R.string.appearance_flash_notice_confirm)).performClick()
        compose.runOnIdle { assertEquals(SignPreferences(flashNoticeSeen = true), settings) }
    }

    @Test
    fun dataPageShowsTheRealBackupControlsWithTheWarningOnExport() {
        val unused = Proxy.newProxyInstance(FeatureActions::class.java.classLoader, arrayOf(FeatureActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FeatureActions"
                else -> error("Rendering must not call ${method.name}")
            }
        } as FeatureActions
        compose.setContent {
            BigSignTheme(SignPreferences()) {
                SettingsRoute(SettingsGroup.DATA, SignPreferences(), 0L, unused, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText(label(R.string.appearance_group_data)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.backup_include_messages)).scrollBelowToolbar().assertIsOff()
            .assert(hasText(label(R.string.backup_include_messages_detail)))
        compose.onNodeWithText(label(R.string.backup_export)).scrollBelowToolbar().assertIsEnabled()
            .assert(hasText(label(R.string.backup_warning) + "\n" + label(R.string.backup_chats_excluded)))
        compose.onNodeWithText(label(R.string.backup_import)).scrollBelowToolbar().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.appearance_pure_black)).assertDoesNotExist()
    }

    private fun label(id: Int): String = compose.activity.getString(id)

    private fun percent(value: Int): String = compose.activity.getString(R.string.appearance_value_percent, value)

    private fun assertSamplePaper(expected: Int) {
        val bounds = settledBoundsInSheet(compose.onNodeWithContentDescription(label(R.string.appearance_sample)))
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        assertEquals("Sample at $bounds", expected, pixels[bounds.center.x.toInt(), bounds.bottom.toInt() - 5].toArgb())
    }

    /** The track color of a picker slider at [fraction] of its width from the layout start. */
    private fun sliderTrack(name: Int, fraction: Float): Color {
        val bounds = settledBoundsInSheet(compose.onNodeWithContentDescription(label(name)))
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val rtl = compose.activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val x = if (rtl) bounds.right - bounds.width * fraction else bounds.left + bounds.width * fraction
        return pixels[x.toInt(), bounds.center.y.toInt()]
    }

    /**
     * Bounds of a node in the picker sheet once it stands still. The sheet is marked as a dialog inside the
     * activity window, so callers capture the window and read these bounds. A keyboard left open by the hex
     * field shrinks the sheet and can clip the node, so it is closed first.
     */
    private fun settledBoundsInSheet(node: SemanticsNodeInteraction): Rect {
        val window = compose.activity.window
        compose.runOnUiThread { WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        compose.waitUntil(5_000) {
            compose.runOnUiThread { ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) != true }
        }
        compose.waitUntil(5_000) {
            val before = node.performScrollTo().fetchSemanticsNode().boundsInRoot
            SystemClock.sleep(100)
            compose.waitForIdle()
            before == node.fetchSemanticsNode().boundsInRoot
        }
        return node.fetchSemanticsNode().boundsInRoot
    }

    private fun assertNoticeScrolls() {
        compose.onNodeWithText(label(R.string.appearance_flash_notice_title)).assertIsDisplayed()
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(label(R.string.appearance_flash_notice)))).assertExists()
    }

    private fun labeled(id: Int, value: String): String =
        compose.activity.getString(R.string.appearance_labeled_value, label(id), value)

    private fun summary(first: String, second: String): String =
        compose.activity.getString(R.string.appearance_summary_pair, first, second)

    private fun tap(id: Int) {
        compose.onNodeWithText(label(id)).scrollBelowToolbar().performClick()
    }

    private fun tapInSheet(id: Int) {
        compose.onNodeWithText(label(id)).performScrollTo().performClick()
    }

    private fun SemanticsNodeInteraction.scrollBelowToolbar(): SemanticsNodeInteraction = apply {
        // Test scroll semantics see the full backdrop; a target at its top can be under the app bar.
        performScrollTo()
        val toolbarBottom = compose.onNodeWithTag(SETTINGS_TOOLBAR_TAG).fetchSemanticsNode().boundsInRoot.bottom
        val covered = toolbarBottom - fetchSemanticsNode().boundsInRoot.top
        if (covered > 0f) {
            compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                scroll(0f, -covered - 1f)
            }
        }
        assertTrue("Target should clear the settings toolbar", fetchSemanticsNode().boundsInRoot.top >= toolbarBottom)
    }
}
