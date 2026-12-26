package xyz.serenitty.big.chat

import android.net.Uri
import android.view.KeyEvent
import android.view.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatOrientation
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.ChatWindow
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.security.EncryptedChatVault
import xyz.serenitty.big.security.FakeChatVault
import xyz.serenitty.big.security.SoftwareDeviceKeys
import xyz.serenitty.big.state.chatRecords
import java.io.File
import javax.crypto.Cipher
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ChatRouteTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = MainScope()
    private val fake = FakeChatVault(scope)
    private val window = object : ChatWindow {
        @Volatile var blocked = false
        override fun setSecure(secure: Boolean) { blocked = secure }
        override fun requestOrientation(orientation: ChatOrientation) = Unit
        override fun setKeepScreenOn(keepOn: Boolean) = Unit
        override suspend fun <T> continueAcrossStop(block: suspend () -> T): T = block()
    }
    private val device = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?) = cipher
        override suspend fun passphrase() = CharArray(0)
    }
    private var savedId: Long? = null

    @After fun stop() = scope.cancel()

    private fun show(id: Long? = null, vault: ChatVault = fake, importFrom: Uri? = null) = compose.setContent {
        MaterialTheme {
            ChatRoute(
                id, vault, window,
                authenticator = { passphrase ->
                    object : ChatAuthenticator {
                        override suspend fun confirmDevice(cipher: Cipher?) = cipher
                        override suspend fun passphrase() = passphrase()
                    }
                },
                settings = SignPreferences(), onSaved = { savedId = it }, onChangePreferences = {}, onPin = {}, onBack = {},
                importFrom = importFrom,
            )
        }
    }

    private fun savedChat(passphrase: String? = null, messages: List<ChatMessage> = emptyList()): Long = runBlocking {
        val chat = fake.create(
            ChatTranscript("Gate 4", emptyMap(), emptyMap(), messages, 1f),
            ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE), device,
        )
        passphrase?.let { fake.setPassphrase(chat.id, chat.session, it.toCharArray(), device) }
        fake.lock(chat.id)
        chat.id
    }

    private val composer get() = hasSetTextAction() and hasContentDescription(label(R.string.chat_message))
    private fun label(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun node(id: Int, vararg args: Any) = compose.onNodeWithText(label(id, *args))
    private fun icon(id: Int, vararg args: Any) = compose.onNodeWithContentDescription(label(id, *args))
    private fun bubble(text: String) = compose.onNode(hasText(text) and !hasSetTextAction())

    private fun send(text: String) {
        compose.onNode(composer).performTextInput(text)
        icon(R.string.chat_send).performSemanticsAction(SemanticsActions.OnClick)
        bubble(text).assertExists()
    }

    @Test fun enterSendsAndShiftEnterStartsANewLine() {
        show()
        val field = compose.onNode(composer)
        field.requestFocus()
        field.performTextInput("Row")
        field.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        field.performTextInput("12")
        field.performKeyInput { pressKey(Key.Enter) }
        bubble("Row\n12").assertExists()
        compose.onNode(composer and hasText("Row", substring = true)).assertDoesNotExist()
        node(R.string.chat_next_speaker, label(R.string.chat_default_name_b)).assertExists()
    }

    @Test fun passHandsTheRightSideAndTheNextTurnToTheOtherPerson() {
        show()
        send("Hi")
        node(R.string.chat_next_speaker, label(R.string.chat_default_name_b)).performClick()
        node(R.string.chat_next_speaker, label(R.string.chat_default_name_a)).assertExists()

        icon(R.string.chat_pass_description, label(R.string.chat_default_name_b)).performClick()
        node(R.string.chat_next_speaker, label(R.string.chat_default_name_b)).assertExists()
        icon(R.string.chat_pass_description, label(R.string.chat_default_name_a)).assertExists()
        send("Hello")
        node(R.string.chat_next_speaker, label(R.string.chat_default_name_a)).assertExists()
    }

    @Test fun savingAsksForATitleAndTheSameChatContinues() {
        show()
        send("Gate 4")
        node(R.string.chat_save).performClick()
        node(R.string.chat_save_explanation).assertExists()
        node(R.string.chat_save_confirm).assertIsNotEnabled()
        val titleField = compose.onNode(hasSetTextAction() and hasText(label(R.string.chat_title_label)))
        // A title UTF-8 cannot store unchanged is refused in the dialog.
        titleField.performTextInput("Trip\uD83D")
        node(R.string.chat_title_unstorable).assertExists()
        node(R.string.chat_save_confirm).assertIsNotEnabled()
        titleField.performTextReplacement("Trip")
        node(R.string.chat_save_confirm).performClick()

        compose.waitUntil(5_000) { savedId != null }
        val id = fake.summaries.value.single().id
        assertEquals(id, savedId)
        assertTrue(window.blocked)
        compose.onNodeWithText("Trip").assertExists()
        node(R.string.chat_save).assertDoesNotExist()

        send("Boarding")
        compose.waitUntil(5_000) {
            runBlocking { fake.unlock(id, device) }.transcript.messages.map { it.text } == listOf("Gate 4", "Boarding")
        }
    }

    @Test fun deletingAMessageOffersUndo() {
        show()
        send("Hi")
        bubble("Hi").performSemanticsAction(SemanticsActions.OnLongClick)
        node(R.string.chat_delete_message).performClick()
        bubble("Hi").assertDoesNotExist()
        node(R.string.chat_undo).performClick()
        bubble("Hi").assertExists()
    }

    @Test fun anExportedChatImportsAfterAWrongPassphraseAndOpensLocked() {
        // The real vault over the real database; only the screen-lock keys are in software.
        val vault = EncryptedChatVault(scope, chatRecords(context), SoftwareDeviceKeys(), context::getContentResolver)
        val file = File(context.cacheDir, "chat-import-test").apply { delete(); createNewFile() }
        val typing = object : ChatAuthenticator {
            override suspend fun confirmDevice(cipher: Cipher?) = cipher
            override suspend fun passphrase() = "secret".toCharArray()
        }
        val ours = mutableSetOf<Long>()
        try {
            val existing = runBlocking {
                val chat = vault.create(
                    ChatTranscript("Gate 4", emptyMap(), emptyMap(), listOf(ChatMessage(1, ChatSide.A, "Boarding now", 1)), 1f),
                    ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE), device,
                )
                ours += chat.id
                vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), device)
                vault.export(chat.id, Uri.fromFile(file), typing)
                vault.summaries.value.map { it.id }.toSet()
            }
            show(vault = vault, importFrom = Uri.fromFile(file))
            answerPassphrase("guess")
            waitFor(hasText(label(R.string.chat_error_wrong_passphrase)))
            node(R.string.chat_try_again).performClick()
            answerPassphrase("secret")
            waitFor(hasText(label(R.string.chat_unlock)))
            val imported = vault.summaries.value.map { it.id }.toSet() - existing
            ours += imported
            assertEquals(1, imported.size)
            assertTrue(vault.summaries.value.single { it.id in imported }.locked)

            node(R.string.chat_unlock).performClick()
            answerPassphrase("secret")
            waitFor(hasText("Boarding now") and !hasSetTextAction())
        } finally {
            runBlocking { ours.forEach { vault.delete(it) } }
            file.delete()
        }
    }

    @Test fun aFileThatIsNotAChatExplainsAndOffersNoRetry() {
        val vault = EncryptedChatVault(scope, chatRecords(context), SoftwareDeviceKeys(), context::getContentResolver)
        val file = File(context.cacheDir, "chat-import-junk").apply { writeText("Gate 4") }
        try {
            show(vault = vault, importFrom = Uri.fromFile(file))
            waitFor(hasText(label(R.string.chat_import_error_corrupt)))
            node(R.string.chat_try_again).assertDoesNotExist()
        } finally {
            file.delete()
        }
    }

    private fun answerPassphrase(text: String) {
        val field = hasSetTextAction() and hasText(label(R.string.chat_passphrase))
        waitFor(field)
        compose.onNode(field).performTextInput(text)
        node(R.string.chat_ok).performClick()
    }

    // Vault work runs off the main thread, which Compose's idling does not wait for.
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aRelockWithdrawsTheUndoOfADeletedMessage() {
        val id = savedChat()
        show(id)
        node(R.string.chat_unlock).performClick()
        send("Hi")
        bubble("Hi").performSemanticsAction(SemanticsActions.OnLongClick)
        node(R.string.chat_delete_message).performClick()
        node(R.string.chat_undo).assertExists()
        fake.lock(id)
        node(R.string.chat_undo).assertDoesNotExist()
    }

    @Test fun aLockedChatAsksAgainAfterAWrongPassphrase() {
        val id = savedChat(passphrase = "secret")
        show(id)
        node(R.string.chat_locked).assertExists()
        node(R.string.chat_unlock).performClick()
        compose.onNode(hasSetTextAction() and hasText(label(R.string.chat_passphrase))).performTextInput("guess")
        node(R.string.chat_ok).performClick()
        node(R.string.chat_error_wrong_passphrase).assertExists()

        node(R.string.chat_unlock).performClick()
        compose.onNode(hasSetTextAction() and hasText(label(R.string.chat_passphrase))).performTextInput("secret")
        node(R.string.chat_ok).performClick()
        compose.onNodeWithText("Gate 4").assertExists()
        compose.onNode(composer).assertExists()
    }

    @Test fun anInvalidatedKeyExplainsAndOffersOnlyDelete() {
        val id = savedChat()
        show(id, object : ChatVault by fake {
            override suspend fun unlock(id: Long, auth: ChatAuthenticator) = throw ChatVaultException(Reason.KEY_INVALIDATED)
        })
        node(R.string.chat_unlock).performClick()
        node(R.string.chat_error_key_invalidated).assertExists()
        node(R.string.chat_unlock).assertDoesNotExist()
        node(R.string.chat_delete).performClick()
        compose.onNode(hasText(label(R.string.chat_delete)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { fake.summaries.value.none { it.id == id } }
    }

    @Test fun aDamagedChatExplainsAndOffersOnlyDelete() {
        val id = savedChat()
        show(id, object : ChatVault by fake {
            override suspend fun unlock(id: Long, auth: ChatAuthenticator) = throw ChatVaultException(Reason.CORRUPT)
        })
        node(R.string.chat_unlock).performClick()
        node(R.string.chat_error_corrupt).assertExists()
        node(R.string.chat_unlock).assertDoesNotExist()
        node(R.string.chat_delete).performClick()
        compose.onNode(hasText(label(R.string.chat_delete)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { fake.summaries.value.none { it.id == id } }
    }

    @Test fun faceToFaceFallsBackToPassWhenTheScreenDoesNotTurn() {
        show()
        send("Hi")
        icon(R.string.chat_face_to_face).performClick()
        // The near composer names its speaker like the far one.
        val near = compose.onNode(hasSetTextAction() and hasContentDescription(label(R.string.chat_type_as, label(R.string.chat_default_name_a))))
        near.assertExists()
        compose.onNode(!hasSetTextAction() and hasContentDescription(label(R.string.chat_type_as, label(R.string.chat_default_name_b)))).performClick()
        node(R.string.chat_turning).assertExists()
        near.requestFocus()
        node(R.string.chat_turning).assertExists()
        // The wait for the display runs on the test clock.
        compose.mainClock.advanceTimeBy(FACE_TURN_TIMEOUT_MILLIS + 100)
        node(R.string.chat_turn_refused).assertExists()
        node(R.string.chat_next_speaker, label(R.string.chat_default_name_b)).assertExists()
        icon(R.string.chat_pass_description, label(R.string.chat_default_name_a)).assertExists()
    }

    @Test fun aFaceToFaceComposerKeepsEachSpeakersSelectionWhenThePanesSwap() {
        val session = ChatSession(null, fake, window)
        session.setFaceToFace(true, Surface.ROTATION_0)
        session.faceDrafts = mapOf(ChatSide.A to "Window seat", ChatSide.B to "Aisle")
        var side by mutableStateOf(ChatSide.A)
        lateinit var focus: FocusManager
        compose.setContent {
            focus = LocalFocusManager.current
            MaterialTheme { SpeakerComposer(session, side, "Type as $side") }
        }
        fun turnTo(next: ChatSide) {
            // The far pane clears focus before Android turns the display.
            compose.runOnIdle {
                focus.clearFocus()
                session.selectFace(next)
            }
            compose.runOnIdle { side = next }
        }
        val a = compose.onNode(hasSetTextAction() and hasContentDescription("Type as A"))
        val b = compose.onNode(hasSetTextAction() and hasContentDescription("Type as B"))
        a.performTextInputSelection(TextRange(0, 6))
        turnTo(ChatSide.B)
        b.performTextInputSelection(TextRange(1))
        turnTo(ChatSide.A)
        a.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 6)))
        turnTo(ChatSide.B)
        b.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(1)))
    }

    @Test fun closingAFullScreenMessageReturnsToItsPlaceInTheChat() {
        val id = savedChat(messages = List(60) { ChatMessage(it + 1L, ChatSide.A, "Message $it", 1) })
        show(id)
        node(R.string.chat_unlock).performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Message 0"))
        bubble("Message 0").performClick()
        compose.onNode(composer).assertDoesNotExist()
        // Chat text never goes to the speech engine, which is another app.
        icon(R.string.presentation_controls).performClick()
        node(R.string.presentation_mirror).assertExists()
        node(R.string.presentation_speak).assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNode(SemanticsMatcher("closes the sign") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label(R.string.sign_edit_action) })
            .performClick()
        compose.onNode(composer).assertExists()
        bubble("Message 0").assertIsDisplayed()
    }

    @Test fun reopeningFaceToFaceShowsTheNewestMessageInBothPanes() {
        val id = savedChat(messages = List(30) { ChatMessage(it + 1L, ChatSide.A, "Message $it", 1) })
        show(id)
        node(R.string.chat_unlock).performClick()
        icon(R.string.chat_face_to_face).performClick()
        // The far pane, left scrolled back, must not reopen there.
        compose.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("Message 0"))
        icon(R.string.chat_face_to_face).performClick()
        repeat(3) { send("Long $it" + "\nline".repeat(12)) }
        send("Newest")
        icon(R.string.chat_face_to_face).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Newest")).fetchSemanticsNodes().size == 2 }
    }

    @Test fun anAddPassphraseDialogClosesWhenItsChatRelocks() {
        val id = savedChat()
        show(id)
        node(R.string.chat_unlock).performClick()
        icon(R.string.chat_settings).performClick()
        node(R.string.chat_passphrase_add).performScrollTo().performClick()
        val repeat = hasSetTextAction() and hasText(label(R.string.chat_passphrase_repeat))
        compose.onNode(repeat).assertExists()
        fake.lock(id)
        compose.onNode(repeat).assertDoesNotExist()
        node(R.string.chat_unlock).performClick()
        compose.onNodeWithText("Gate 4").assertExists()
        compose.onNode(repeat).assertDoesNotExist()
    }

    @Test fun controlsHaveTalkBackLabelsAndTheTurnIsALiveRegion() {
        show()
        send("Hi")
        for (id in listOf(R.string.chat_back, R.string.chat_face_to_face, R.string.chat_settings, R.string.chat_send)) {
            icon(id).assertExists()
        }
        icon(R.string.chat_pass_description, label(R.string.chat_default_name_b)).assertExists()
        compose.onNode(
            hasText(label(R.string.chat_next_speaker, label(R.string.chat_default_name_b))) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion),
        ).assertExists()
        val actions = bubble("Hi").fetchSemanticsNode().config
        assertEquals(label(R.string.chat_bubble_show), actions[SemanticsActions.OnClick].label)
        assertEquals(label(R.string.chat_bubble_actions), actions[SemanticsActions.OnLongClick].label)
    }
}
