package xyz.serenitty.big.sign

import androidx.activity.ComponentActivity
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.contract.SignPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.state.RecentItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SignScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showDisplaysEditedTextAndTapReturnsFocus() {
        var text by mutableStateOf("")
        var shown = 0
        compose.setContent {
            MaterialTheme {
                SignScreen(text, emptyList(), { text = it }, { shown++ }, {})
            }
        }

        val field = compose.onNode(hasSetTextAction())
        val show = showButton()
        field.assertIsFocused()
        // The Show chip is drawn inside the single sign button rather than being a second target.
        show.assertIsNotEnabled().assertTextContains(label(R.string.sign_show))
        compose.onAllNodesWithText(label(R.string.sign_show)).assertCountEquals(1)
        compose.onNodeWithContentDescription(label(R.string.sign_clear)).assertDoesNotExist()
        val message = "North entrance"
        field.performTextInput(message)
        show.assertIsEnabled().assertHasClickAction().performClick()

        waitForDisplay(message)
        field.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, shown) }
        compose.onNodeWithText(message).assertIsDisplayed()
        val editLabel = label(R.string.sign_edit_action)
        val action = androidx.compose.ui.semantics.SemanticsActions.OnClick
        compose.onNode(androidx.compose.ui.test.SemanticsMatcher("Edit sign action") { node ->
            action in node.config && node.config[action].label == editLabel
        }).performClick()
        field.assertIsFocused().assertTextContains(message)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun controlEnterShowsTheMultilineDraftFromAKeyboard() {
        var shown = 0
        val text = "Platform 4\nNorth exit"
        compose.setContent { MaterialTheme { SignScreen(text, emptyList(), {}, { shown++ }, {}) } }
        compose.onNode(hasSetTextAction()).assertIsFocused().performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.Enter)
            keyUp(Key.CtrlLeft)
            keyUp(Key.Enter)
        }
        waitForDisplay(text)
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, shown) }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun enterInsertsANewlineInsteadOfShowing() {
        var text by mutableStateOf("Platform 4")
        var shown = 0
        compose.setContent { MaterialTheme { SignScreen(text, emptyList(), { text = it }, { shown++ }, {}) } }
        val field = compose.onNode(hasSetTextAction()).assertIsFocused()
        field.performTextInputSelection(TextRange(text.length))
        field.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals("Platform 4\n", text)
            assertEquals(0, shown)
        }
        field.assertExists()
    }

    @Test
    fun savedInstanceStateRestoresDisplayAndBackReturnsToEditor() {
        val message = "Room 4"
        var shown = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                SignScreen(message, emptyList(), {}, { shown++ }, {})
            }
        }

        // App-level tests find Show by its label; it must resolve to the sign button.
        compose.onNodeWithText(label(R.string.sign_show)).performClick()
        waitForDisplay(message)
        restoration.emulateSavedInstanceStateRestore()

        waitForDisplay(message)
        compose.onNodeWithText(message).assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction())
        field.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, shown) }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        field.assertIsFocused().assertTextContains(message)
    }

    @Test
    fun restoringEditorPreservesSelection() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            SignScreen("North entrance", emptyList(), {}, {}, {})
        }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInputSelection(TextRange(2, 6))
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(TextRange(2, 6), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test
    fun editingASectionAndRestoringKeepsTheFullDraftForShow() {
        val prefix = "x".repeat(SIGN_DRAFT_SECTION_LENGTH)
        val editedSection = "Updated\r\nlast line"
        var text by mutableStateOf(prefix + "Next line")
        var shown: String? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                SignScreen(text, emptyList(), { text = it }, { shown = text }, {})
            }
        }

        val field = compose.onNode(hasSetTextAction())
        // A long draft opens at its last section with the caret at the end.
        field.assertTextContains("Next line")
        assertEquals(TextRange(9), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        chooseSection(2, 2, R.string.sign_previous_section)
        field.assertTextContains(prefix)
        chooseSection(1, 2, R.string.sign_next_section)
        field.assertTextContains("Next line")
        field.performTextReplacement(editedSection)
        restoration.emulateSavedInstanceStateRestore()
        field.assertTextContains(editedSection)
        showButton().performClick()
        compose.runOnIdle { assertEquals(prefix + editedSection, shown) }
    }

    @Test
    fun slowRecentSelectionBlocksWritesAcrossRestoreAndPresentsExactTextOnce() {
        val recent = RecentItem(7L, "South entrance")
        val message = "South entrance\nUse door 7"
        var snapshot by mutableStateOf(RecentSnapshot("Draft"))
        val events = mutableListOf<String>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                // Like the shell, mount a new screen that presents when a selection commits.
                key(snapshot.version) {
                    SignScreen(
                        text = snapshot.text,
                        recents = listOf(recent),
                        onEdit = { snapshot = snapshot.copy(text = it) },
                        onShow = { events.add("show") },
                        onSelectRecent = {},
                        onFinishEditing = { events.add("finish") },
                        selectingRecent = snapshot.selecting,
                        // The shell's history sheet selects the recent.
                        onOpenHistory = {
                            events.add("select:${recent.id}")
                            snapshot = snapshot.copy(selecting = true)
                        },
                        initialDisplay = snapshot.version > 0,
                    )
                }
            }
        }

        val field = compose.onNode(hasSetTextAction())
        compose.onNodeWithContentDescription(label(R.string.sign_clear)).performClick()
        showButton().assertIsNotEnabled()
        field.assertIsFocused()
        field.performTextReplacement("Stale draft")
        historyButton().performClick()
        compose.runOnIdle { assertEquals(listOf("finish", "select:7"), events) }
        assertRecentSelectionBlocksWrites()
        restoration.emulateSavedInstanceStateRestore()
        assertRecentSelectionBlocksWrites()
        compose.onNodeWithText(recent.preview).assertDoesNotExist()
        compose.onNodeWithText("Stale draft").assertDoesNotExist()

        compose.runOnIdle { snapshot = RecentSnapshot(text = message, version = 1) }
        waitForDisplay(message)
        field.assertDoesNotExist()
        compose.onNodeWithText(message).assertIsDisplayed().performClick()
        field.assertTextContains(message)
        field.performTextReplacement("Edited after selecting")
        field.assertTextContains("Edited after selecting")
        restoration.emulateSavedInstanceStateRestore()
        field.assertTextContains("Edited after selecting")
        compose.runOnIdle { assertEquals(listOf("finish", "select:7"), events) }
    }

    @Test
    fun failedRecentSelectionUnlocksTheEditorWithoutPresentingTheDraft() {
        val recent = RecentItem(7L, "South entrance")
        var selecting by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                SignScreen("Draft", listOf(recent), {}, {}, {}, selectingRecent = selecting, onOpenHistory = { selecting = true })
            }
        }

        historyButton().performClick()
        assertRecentSelectionBlocksWrites()
        compose.runOnIdle { selecting = false }
        compose.onNodeWithText(label(R.string.sign_recent_loading)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextContains("Draft")
    }

    @Test
    fun leavingThePresentationByTapOrBackTellsTheShell() {
        var exits = 0
        compose.setContent {
            MaterialTheme {
                SignScreen("Gate 9", emptyList(), {}, {}, {}, initialDisplay = true, onExitDisplay = { exits++ })
            }
        }

        waitForDisplay("Gate 9")
        compose.onNodeWithText("Gate 9").performClick()
        compose.onNode(hasSetTextAction()).assertExists()
        showButton().performClick()
        waitForDisplay("Gate 9")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction()).assertExists()
        compose.runOnIdle { assertEquals(2, exits) }
    }

    @Test
    fun disallowSubmitDisablesShowAndPreview() {
        compose.setContent {
            MaterialTheme {
                SignScreen("Draft", listOf(RecentItem(7L, "South entrance")), {}, {}, {}, allowSubmit = false)
            }
        }

        showButton().assertIsNotEnabled()
    }

    @Test
    fun externalDestinationsFinishEditingBeforeOpening() {
        val events = mutableListOf<String>()
        val recent = RecentItem(7L, "Internal recent")
        compose.setContent {
            MaterialTheme {
                SignScreen(
                    "Draft", listOf(recent), {}, {}, {},
                    onFinishEditing = { events.add("finish") },
                    onOpenSettings = { events.add("settings") },
                    onOpenHistory = { events.add("history") },
                )
            }
        }

        compose.onNodeWithContentDescription(label(R.string.sign_settings)).performClick()
        historyButton().performClick()
        compose.onNodeWithText(recent.preview).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("finish", "settings", "finish", "history"), events) }
    }

    @Test
    fun initialDisplayKeepsExactMirroredTextAndOffersUnlockAndBack() {
        val text = "出口 — المخرج"
        compose.setContent {
            MaterialTheme {
                SignScreen(text, emptyList(), {}, {}, {}, initialDisplay = true)
            }
        }
        waitForDisplay(text)
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        openPresentationControls()
        compose.onNodeWithText(label(R.string.presentation_mirror)).performClick()
        compose.onNodeWithText(label(R.string.presentation_lock)).performClick()
        compose.onNodeWithText(text).assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText(label(R.string.presentation_unlock)).performClick()
        compose.onNodeWithText(text).performClick()
        compose.onNode(hasSetTextAction()).assertTextContains(text)

        showButton().performClick()
        waitForDisplay(text)
        openPresentationControls()
        compose.onNodeWithText(label(R.string.presentation_lock)).performClick()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction()).assertTextContains(text)
    }

    @Test
    fun deckCanAdvanceManuallyAndRestoresTheSelectedSlide() {
        val deck = SignDeck("Entrances", listOf("North entrance", "South entrance"))
        var closed = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                SignScreen("Draft", emptyList(), {}, {}, {}, deck = deck, onDeckClosed = { closed++ })
            }
        }
        waitForDisplay(deck.slides[0])
        compose.onNodeWithContentDescription(label(R.string.presentation_previous)).assertIsNotEnabled()
        compose.onNodeWithContentDescription(label(R.string.presentation_next)).performClick()
        waitForDisplay(deck.slides[1])
        restoration.emulateSavedInstanceStateRestore()
        waitForDisplay(deck.slides[1])
        compose.onNodeWithContentDescription(label(R.string.presentation_next)).assertIsNotEnabled()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction()).assertTextContains("Draft")
        compose.runOnIdle { assertEquals(1, closed) }
    }

    @Test
    fun quickRepliesFinishEditingThenPutAPhraseInTheEditorOrShowIt() {
        val reply = RecentItem(3L, "On my way, " + "very ".repeat(40) + "soon")
        val events = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                SignScreen(
                    "Unrecorded draft", emptyList(), {}, {}, {},
                    onFinishEditing = { events += "finish" },
                    quickReplies = listOf(reply),
                    onQuickReply = { id, show -> events += "reply:$id:$show" },
                )
            }
        }
        val chip = compose.onNodeWithText(reply.preview).assertIsDisplayed()
        chip.performClick()
        chip.performTouchInput { longClick() }
        val showNow = label(R.string.sign_quick_reply_show)
        val showNowAction = chip.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == showNow }.action
        compose.runOnUiThread { showNowAction() }
        compose.runOnIdle {
            assertEquals(listOf("finish", "reply:3:false", "finish", "reply:3:true", "finish", "reply:3:true"), events)
        }
    }

    @Test
    fun quickRepliesAreDisabledWhileSavingFails() {
        val reply = RecentItem(3L, "On my way")
        var replies = 0
        compose.setContent {
            MaterialTheme {
                SignScreen(
                    "Draft", emptyList(), {}, {}, {}, allowSubmit = false,
                    quickReplies = listOf(reply), onQuickReply = { _, _ -> replies++ },
                )
            }
        }
        val chip = compose.onNodeWithText(reply.preview).assertIsNotEnabled()
        chip.performClick()
        chip.performTouchInput { longClick() }
        assertTrue(SemanticsActions.CustomActions !in chip.fetchSemanticsNode().config)
        compose.runOnIdle { assertEquals(0, replies) }
    }

    @Test
    fun externalReplacementSelectsTheLastSectionAndDelayedEchoKeepsTheCaret() {
        var text by mutableStateOf("ab")
        var echo by mutableStateOf<String?>(null)
        compose.setContent {
            MaterialTheme {
                // The parent publishes each edit one frame late.
                SignScreen(text, emptyList(), { echo = it }, {}, {})
                LaunchedEffect(echo) {
                    val next = echo ?: return@LaunchedEffect
                    withFrameNanos { }
                    text = next
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInputSelection(TextRange(1))
        field.performTextInput("x")
        compose.runOnIdle { assertEquals("axb", text) }
        assertEquals(TextRange(2), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])

        val reply = "On my way " + "y".repeat(SIGN_DRAFT_SECTION_LENGTH)
        compose.runOnIdle { text = reply }
        val visible = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals(signDraftSection(reply, Int.MAX_VALUE).read(reply), visible)
        assertEquals(TextRange(visible.length), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test
    fun pasteAndMoreTypingBeforeTheNextFrameReplaceTheSameSection() {
        var text by mutableStateOf("")
        compose.runOnUiThread { compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) }
        compose.setContent { MaterialTheme { SignScreen(text, emptyList(), { text = it }, {}, {}) } }
        val field = compose.onNode(hasSetTextAction()).assertIsFocused()
        val paste = "a".repeat(SIGN_DRAFT_SECTION_LENGTH) + "Gate"
        compose.runOnIdle {
            val connection = checkNotNull(compose.activity.window.decorView.findFocus().onCreateInputConnection(EditorInfo()))
            connection.commitText(paste, 1)
            connection.commitText("!", 1)
        }
        compose.runOnIdle { assertEquals(paste + "!", text) }
        field.assertTextContains("Gate!")
    }

    @Test
    fun imeCompositionAcrossTheSectionLengthKeepsItsWindowUntilCommitted() {
        val base = "a".repeat(SIGN_DRAFT_SECTION_LENGTH - 1)
        var text by mutableStateOf(base)
        // This test is the only input method: a live keyboard finishes compositions it did not start.
        compose.runOnUiThread { compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) }
        compose.setContent { MaterialTheme { SignScreen(text, emptyList(), { text = it }, {}, {}) } }
        val field = compose.onNode(hasSetTextAction()).assertIsFocused()
        val connection = compose.runOnIdle {
            checkNotNull(compose.activity.window.decorView.findFocus().onCreateInputConnection(EditorInfo()))
        }
        compose.runOnIdle { connection.setComposingText("ni", 1) }
        compose.runOnIdle { connection.setComposingText("nihao", 1) }
        compose.runOnIdle { assertEquals(base + "nihao", text) }
        field.assertTextContains(base + "nihao")
        compose.runOnIdle { connection.commitText("nihao ", 1) }
        compose.runOnIdle { assertEquals(base + "nihao ", text) }
        val visible = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(visible.length < text.length && text.endsWith(visible))
    }

    @Test
    fun shortViewportKeepsTheSignTappableAndShowsTheChipInTheme() {
        val reply = RecentItem(3L, "On my way")
        var chipColor = Color.Unspecified
        compose.setContent {
            MaterialTheme {
                chipColor = MaterialTheme.colorScheme.primary
                // Insets are not relative to this box, so a shown keyboard must not shrink it further.
                Box(Modifier.fillMaxWidth().height(220.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    SignScreen(
                        "Gate B", emptyList(), {}, {}, {},
                        // Ink and paper may be equal; the Show chip must still stand out.
                        settings = SignPreferences(ink = android.graphics.Color.BLACK, paper = android.graphics.Color.BLACK),
                        quickReplies = listOf(reply),
                    )
                }
            }
        }
        val sign = showButton().assertIsDisplayed().assertIsEnabled()
        assertTrue(sign.fetchSemanticsNode().size.height > 0)
        compose.onNodeWithText(reply.preview).assertDoesNotExist()
        assertTrue("The Show chip was not visible on an ink-on-ink sign", sign.countPixels(chipColor) > 100)
    }

    @Test
    fun aVeryShortPreviewDrawsTheSignInsteadOfTheChip() {
        var chipColor = Color.Unspecified
        compose.setContent {
            MaterialTheme {
                chipColor = MaterialTheme.colorScheme.primary
                Box(Modifier.fillMaxWidth().height(160.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    SignScreen("Gate B", emptyList(), {}, {}, {})
                }
            }
        }
        val sign = showButton().assertIsDisplayed().assertIsEnabled()
        assertEquals(0, sign.countPixels(chipColor))
        assertTrue("The sign had no room to draw its ink", sign.countPixels(Color.White) > 0)
    }

    private fun SemanticsNodeInteraction.countPixels(color: Color): Int {
        val pixels = captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) if (pixels[x, y] == color) count++
        return count
    }

    @Test
    fun blackPaperOnABlackBackgroundStillShowsThePreviewEdge() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black)) {
                SignScreen("Gate B", emptyList(), {}, {}, {}, settings = SignPreferences(paper = android.graphics.Color.BLACK))
            }
        }

        val pixels = showButton().captureToImage().toPixelMap()
        assertTrue("The preview had no visible edge", pixels[pixels.width / 2, 0] != Color.Black)
    }

    @Test
    fun paperThatStandsOutFromThePageIsItsOwnEdge() {
        val slate = Color(0xFF13151A)
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = slate, surface = slate)) {
                SignScreen("Gate B", emptyList(), {}, {}, {}, settings = SignPreferences(paper = android.graphics.Color.BLACK))
            }
        }

        val pixels = showButton().captureToImage().toPixelMap()
        assertEquals("The preview drew an outline it did not need", Color.Black, pixels[pixels.width / 2, 0])
    }

    @Test
    fun largePasteKeepsTheFieldBoundedAndTheWholeDraft() {
        var text by mutableStateOf("")
        compose.setContent { MaterialTheme { SignScreen(text, emptyList(), { text = it }, {}, {}) } }
        val paste = "North gate\n" + "🚉e\u0301".repeat(200_000)
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput(paste)
        compose.runOnIdle { assertEquals(paste, text) }
        val visible = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(visible.length <= SIGN_DRAFT_SECTION_LENGTH * 3 / 2 && paste.endsWith(visible))
        assertTrue(visible.startsWith("🚉") || visible.startsWith("e\u0301"))
        val count = signDraftSection(paste, 0).count
        compose.onNodeWithContentDescription(label(R.string.sign_section_position, count, count)).performClick()
        compose.onNodeWithText(label(R.string.sign_previous_section)).assertIsEnabled()
        compose.onNodeWithText(label(R.string.sign_next_section)).assertIsNotEnabled()
    }

    private fun chooseSection(current: Int, count: Int, action: Int) {
        compose.onNodeWithContentDescription(label(R.string.sign_section_position, current, count)).performClick()
        compose.onNodeWithText(label(action)).performClick()
    }

    private fun showButton() = compose.onNodeWithContentDescription(label(R.string.sign_show_full_screen))

    private fun historyButton() = compose.onNodeWithContentDescription(label(R.string.sign_history))

    private fun openPresentationControls() {
        compose.onNodeWithContentDescription(label(R.string.presentation_controls)).performClick()
    }

    private data class RecentSnapshot(val text: String, val selecting: Boolean = false, val version: Long = 0)

    private fun assertRecentSelectionBlocksWrites() {
        compose.onNodeWithText(label(R.string.sign_recent_loading)).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.sign_show)).assertDoesNotExist()
        for (id in listOf(R.string.sign_clear, R.string.sign_show_full_screen, R.string.sign_history)) {
            compose.onNodeWithContentDescription(label(id)).assertDoesNotExist()
        }
    }

    private fun label(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

    private fun waitForDisplay(message: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
    }
}
