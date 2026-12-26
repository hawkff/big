package xyz.serenitty.big.presentation

import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.sign.SignScreen
import xyz.serenitty.big.state.RecentItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.awaitCancellation

// Amber ink on black paper: a color no other window here draws.
private val FLASH_SETTINGS = SignPreferences(ink = 0xFFFFB454.toInt(), flashNoticeSeen = true)

class SignPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun configurationRecreationKeepsSlideLockAndOptionsWithoutResumingPlayback() {
        val animationScale = Settings.Global.getFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assumeTrue("Configuring motion requires system animations", animationScale > 0f)
        val deck = SignDeck("Entrances", listOf("North entrance", "East entrance", "South entrance"))
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                SignPresentation("", SignPreferences(), deck, {}, Modifier.fillMaxSize())
            }
        }

        compose.onNodeWithContentDescription(label(R.string.presentation_next)).performClick()
        openControls()
        toggle(R.string.presentation_ticker)
        setSlider(0, 133f)
        toggle(R.string.presentation_timed)
        setSlider(1, 17f)
        toggle(R.string.presentation_repeat)
        toggle(R.string.presentation_lock)
        compose.onNodeWithText(label(R.string.presentation_unlock)).assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()

        compose.waitUntil(5_000) { compose.onAllNodesWithText(deck.slides[1]).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(label(R.string.presentation_unlock)).assertIsDisplayed().performClick()
        openControls()
        for (option in listOf(R.string.presentation_ticker, R.string.presentation_timed, R.string.presentation_repeat)) {
            compose.onNodeWithText(label(option)).performScrollTo().assertIsOn()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_ticker_speed, 133)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_slide_duration, 17)).assertExists()
        compose.onNodeWithText(label(R.string.presentation_play)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.presentation_pause)).assertDoesNotExist()
    }

    @Test
    fun horizontalSwipeChangesSlidesUntilLocked() {
        val deck = SignDeck("Gates", listOf("Gate A", "Gate B", "Gate C"))
        compose.setContent {
            MaterialTheme {
                SignPresentation("", SignPreferences(), deck, {}, Modifier.fillMaxSize())
            }
        }

        compose.onNodeWithText(deck.slides[0]).performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(deck.slides[1]).fetchSemanticsNodes().isNotEmpty() }
        openControls()
        toggle(R.string.presentation_lock)
        compose.onNodeWithText(deck.slides[1]).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText(deck.slides[1]).assertIsDisplayed()
        // The pager may keep the next slide composed off screen, so check the slide position instead.
        compose.onNodeWithText(label(R.string.presentation_unlock)).performClick()
        openControls()
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_slide, deck.name, 2, 3)).assertExists()
    }

    @Test
    fun speakAloudReadsTheShownSlideAndStopsWhenItChanges() {
        val deck = SignDeck("Gates", listOf("Gate A", "Gate B"))
        val events = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val speech = remember {
                    SignSpeech(scope) { text -> events += text; try { awaitCancellation() } finally { events += "stop" } }
                }
                SignPresentation("", SignPreferences(), deck, {}, Modifier.fillMaxSize(), speech = speech)
            }
        }
        openControls()
        compose.onNodeWithText(label(R.string.presentation_speak)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.presentation_speak_stop)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.presentation_next)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.presentation_speak)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.presentation_speak_stop)).performClick()
        compose.onNodeWithText(label(R.string.presentation_speak)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("Gate A", "stop", "Gate B", "stop"), events) }
    }

    @Test
    fun controlsSheetChangesSlides() {
        val deck = SignDeck("Gates", listOf("Gate A", "Gate B", "Gate C"))
        compose.setContent {
            MaterialTheme {
                SignPresentation("", SignPreferences(), deck, {}, Modifier.fillMaxSize())
            }
        }

        openControls()
        compose.onNodeWithText(label(R.string.presentation_previous)).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.presentation_next)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_slide, deck.name, 2, 3)).assertExists()
        compose.onNodeWithText(label(R.string.presentation_previous)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_slide, deck.name, 1, 3)).assertExists()
    }

    @Test
    fun firstFlashAsksOnceAndOnlyAcceptancePersistsTheNotice() {
        val animationScale = Settings.Global.getFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assumeTrue("Attention flash requires system animations", animationScale > 0f)
        var changed: SignPreferences? = null
        compose.setContent {
            MaterialTheme {
                SignPresentation("Over here", SignPreferences(), null, {}, Modifier.fillMaxSize(), onChange = { changed = it })
            }
        }

        openControls()
        compose.onNodeWithText(label(R.string.presentation_flash)).performClick()
        // Short landscape windows at large font scales must still reach the whole warning.
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(label(R.string.presentation_flash_notice)))).assertExists()
        compose.onNodeWithText(label(R.string.presentation_cancel)).performClick()
        compose.runOnIdle { assertNull(changed) }
        openControls()
        compose.onNodeWithText(label(R.string.presentation_flash)).performClick()
        compose.onNodeWithText(label(R.string.presentation_flash_confirm)).performClick()
        compose.runOnIdle { assertEquals(SignPreferences(flashNoticeSeen = true), changed) }
        compose.onNodeWithText(label(R.string.presentation_flash_notice_title)).assertDoesNotExist()
    }

    @Test
    fun controlsFlashWorksAgainAfterTheCooldownInOnePresentation() {
        val animationScale = Settings.Global.getFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assumeTrue("Attention flash requires system animations", animationScale > 0f)
        // The full-screen sign as the app shows it. The system's one-time full-screen hint can appear over it,
        // dim it and keep window focus after the sheet closes.
        compose.setContent {
            MaterialTheme {
                SignScreen("Over here", {}, {}, settings = FLASH_SETTINGS, initialDisplay = true)
            }
        }

        for (run in 1..2) {
            assertTrue("Flash $run from Controls did not invert the sign", flashFromControls())
            // Frames must keep running for the flash to finish; then wait out its cooldown.
            runFramesFor(FLASH_CYCLES * (FLASH_ON_MILLIS + FLASH_OFF_MILLIS) + FLASH_COOLDOWN_MILLIS + 500)
        }
    }

    @Test
    fun aFlashRunsWhileAnotherWindowHoldsFocus() {
        val animationScale = Settings.Global.getFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assumeTrue("Attention flash requires system animations", animationScale > 0f)
        val flash = AttentionFlash(FlashHistory())
        compose.setContent {
            MaterialTheme {
                SignPresentation("Over here", FLASH_SETTINGS, null, {}, Modifier.fillMaxSize(), flash = flash)
            }
        }

        // Like the system's full-screen hint after the sheet closes, the open sheet keeps focus from the sign.
        openControls()
        compose.runOnUiThread { flash.request(SystemClock.uptimeMillis()) }
        compose.waitUntil(FLASH_REQUEST_TIMEOUT_MILLIS) { flash.running }
    }

    @Test
    fun stoppingAfterTheWindowLostFocusCancelsTheFlash() {
        val animationScale = Settings.Global.getFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assumeTrue("Attention flash requires system animations", animationScale > 0f)
        val flash = AttentionFlash(FlashHistory())
        var activeAtStop: Boolean? = null
        // Added before the presentation's observers, so it hears ON_STOP after them and before any recomposition.
        compose.runOnUiThread {
            compose.activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) activeAtStop = flash.pending || flash.running || flash.inverted
            })
        }
        compose.setContent {
            MaterialTheme {
                SignPresentation("Over here", FLASH_SETTINGS, null, {}, Modifier.fillMaxSize(), flash = flash)
            }
        }

        // The open sheet holds focus, so the presentation window reports no focus change when it stops.
        openControls()
        compose.runOnUiThread { flash.request(SystemClock.uptimeMillis()) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.runOnIdle { assertEquals(false, activeAtStop) }
    }

    @Test
    fun disabledFlashIsHiddenAndPinnedReplyIsShown() {
        var shown: Long? = null
        compose.setContent {
            MaterialTheme {
                SignPresentation(
                    "Hello", SignPreferences(attentionFlash = false), null, {}, Modifier.fillMaxSize(),
                    quickReplies = listOf(RecentItem(7L, "One moment please")), onQuickReply = { shown = it },
                )
            }
        }

        openControls()
        compose.onNodeWithText(label(R.string.presentation_flash)).assertDoesNotExist()
        compose.onNode(hasScrollToKeyAction()).performScrollToKey(7L)
        compose.onNodeWithText("One moment please").performClick()
        compose.runOnIdle { assertEquals(7L, shown) }
        compose.onNodeWithText(label(R.string.presentation_mirror)).assertDoesNotExist()
    }

    @Test
    fun maxBrightnessAppliesOnlyWhilePresenting() {
        val window = compose.activity.window
        val before = window.attributes.screenBrightness
        var presenting by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (presenting) SignPresentation("Bright", SignPreferences(), null, {}, Modifier.fillMaxSize())
            }
        }

        compose.runOnIdle { assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL, window.attributes.screenBrightness) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.onActivity { assertEquals(before, it.window.attributes.screenBrightness) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.activityRule.scenario.onActivity {
            assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL, it.window.attributes.screenBrightness)
        }
        compose.runOnIdle { presenting = false }
        compose.runOnIdle { assertEquals(before, window.attributes.screenBrightness) }
    }

    @Test
    fun saturatedRedColorsDisableFlashAndKeepTheSign() {
        compose.setContent {
            MaterialTheme {
                SignPresentation("Exit closed", SignPreferences(ink = 0xFFFF0000.toInt()), null, {}, Modifier.fillMaxSize())
            }
        }

        compose.waitUntil(5_000) { compose.onAllNodesWithText("Exit closed").fetchSemanticsNodes().isNotEmpty() }
        openControls()
        compose.onNodeWithText(label(R.string.presentation_flash)).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.presentation_flash_red)).assertExists()
    }

    @Test
    fun lockBlocksVerticalScrollingOfALongSign() {
        val hint = label(R.string.sign_display_scroll)
        compose.setContent {
            MaterialTheme {
                SignPresentation("Please wait at the north gate. ".repeat(600), SignPreferences(), null, {}, Modifier.fillMaxSize())
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(hint).fetchSemanticsNodes().isNotEmpty() }

        val scrollable = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy)
        val scrollActions = compose.onAllNodes(scrollable)
        val controls = compose.onNodeWithContentDescription(label(R.string.presentation_controls))
        // The merged click target fills the screen. Measure the scrolling text inside it.
        val scrollBottom = compose.onNode(scrollable, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("Controls cover the last line", scrollBottom <= controls.fetchSemanticsNode().boundsInRoot.top)
        openControls()
        toggle(R.string.presentation_lock)
        // TalkBack cannot scroll a locked sign either, but can still read it.
        scrollActions.assertCountEquals(0)
        compose.onNodeWithText(hint).assertExists()
        // Start on the sign, above the bottom row of buttons.
        compose.onRoot().performTouchInput { swipeUp(startY = centerY, endY = top) }
        compose.waitForIdle()
        assertEquals(0f, signScrollOffset(), 0f)
        compose.onNodeWithText(label(R.string.presentation_unlock)).assertIsDisplayed().performClick()
        scrollActions.assertCountEquals(1)
        compose.onRoot().performTouchInput { swipeUp(startY = centerY, endY = top) }
        compose.waitForIdle()
        assertTrue(signScrollOffset() > 0f)
    }

    @Test
    fun aFlashDuringASlideChangeKeepsTheRequestedSlide() {
        val animationScale = Settings.Global.getFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assumeTrue("Attention flash requires system animations", animationScale > 0f)
        val deck = SignDeck("Gates", listOf("Gate A", "Gate B", "Gate C"))
        val flash = AttentionFlash(FlashHistory())
        compose.setContent {
            MaterialTheme {
                SignPresentation("", FLASH_SETTINGS, deck, {}, Modifier.fillMaxSize(), flash = flash)
            }
        }

        // Start Next, then flash while the first slide is still the nearest page.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(label(R.string.presentation_next)).performClick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread { flash.request(SystemClock.uptimeMillis()) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) { !flash.pending && !flash.running }
        compose.waitForIdle()

        compose.onNodeWithText(deck.slides[1]).assertIsDisplayed()
        openControls()
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_slide, deck.name, 2, 3)).assertExists()
    }

    @Test
    fun interruptedSlideChangeThatSettlesBackKeepsPlaybackOnTheVisibleSlide() {
        val deck = SignDeck("Gates", listOf("Gate A", "Gate B", "Gate C"))
        compose.setContent {
            MaterialTheme {
                SignPresentation("", SignPreferences(), deck, {}, Modifier.fillMaxSize())
            }
        }

        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(label(R.string.presentation_next)).performClick()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText(deck.slides[0]).performTouchInput {
            down(center)
            moveBy(Offset(width * 0.6f, 0f))
            advanceEventTime(500)
            moveBy(Offset(1f, 0f))
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.onNodeWithText(deck.slides[0]).assertIsDisplayed()
        openControls()
        compose.onNodeWithText(compose.activity.getString(R.string.presentation_slide, deck.name, 1, 3)).assertExists()
    }

    /** Taps Attention flash in Controls and reports whether the screen showed the sign inverted. */
    private fun flashFromControls(): Boolean {
        openControls()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val seen = AtomicBoolean(false)
        val watching = AtomicBoolean(true)
        val watcher = thread {
            while (watching.get()) {
                val shot = automation.takeScreenshot() ?: continue
                // The left edge is padding, so it shows black paper, or amber ink only while inverted. A system
                // hint can dim the screen, so compare the color's shape, not its exact value.
                if ((1..3).any { isAmber(shot.getPixel(4, shot.height * it / 4)) }) seen.set(true)
                shot.recycle()
            }
        }
        try {
            compose.onNodeWithText(label(R.string.presentation_flash)).performClick()
            runCatching { compose.waitUntil(FLASH_REQUEST_TIMEOUT_MILLIS + FLASH_CYCLES * (FLASH_ON_MILLIS + FLASH_OFF_MILLIS)) { seen.get() } }
        } finally {
            watching.set(false)
            watcher.join()
        }
        return seen.get()
    }

    private fun runFramesFor(millis: Long) {
        val end = SystemClock.uptimeMillis() + millis
        compose.waitUntil(millis + 5_000) { SystemClock.uptimeMillis() >= end }
    }

    private fun isAmber(color: Int): Boolean {
        val red = android.graphics.Color.red(color)
        val green = android.graphics.Color.green(color)
        val blue = android.graphics.Color.blue(color)
        return red > 0x40 && red > green && green > blue
    }

    private fun openControls() {
        compose.onNodeWithContentDescription(label(R.string.presentation_controls)).performClick()
    }

    private fun toggle(id: Int) {
        compose.onNodeWithText(label(id)).performScrollTo().performClick()
    }

    private fun setSlider(index: Int, value: Float) {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[index]
            .performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
    }

    private fun signScrollOffset() =
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun label(id: Int) = compose.activity.getString(id)
}
