package xyz.serenitty.big.acceptance

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.MainActivity
import xyz.serenitty.big.R
import xyz.serenitty.big.SignApplication
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.platform.ACTION_NEW_CHAT
import xyz.serenitty.big.security.FakeChatVault
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Shell behavior around chats, with an in-memory vault and an authenticator the test controls. */
class ChatShellTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as SignApplication
    private val scope = MainScope()
    private val vault = FakeChatVault(scope)
    private lateinit var appVault: ChatVault
    private lateinit var appAuthenticator: (FragmentActivity, suspend () -> CharArray) -> ChatAuthenticator
    @Volatile private var gate: CompletableDeferred<Unit>? = null
    private val auth = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?): Cipher? {
            gate?.await()
            return cipher
        }
        override suspend fun passphrase() = CharArray(0)
    }

    @Before fun useTestVault() {
        appVault = app.chatVault
        appAuthenticator = app.newChatAuthenticator
        app.chatVault = vault
        app.newChatAuthenticator = { _, _ -> auth }
    }

    @After fun restoreVault() {
        app.chatVault = appVault
        app.newChatAuthenticator = appAuthenticator
        scope.cancel()
    }

    @Test fun anUnsavedChatStartsFromHistoryAndIsGoneAfterLeavingTheApp() = launch { scenario ->
        startChat()
        send("Window seat?")
        assertWindowFlags(scenario, secure = false, awake = true)

        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor(hasSetTextAction())
        compose.onNodeWithText("Window seat?").assertDoesNotExist()
        assertWindowFlags(scenario, secure = false, awake = false)
    }

    @Test fun theNewChatShortcutOpensAFreshUnsavedChatOverTheEditor() =
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).setAction(ACTION_NEW_CHAT)).use { scenario ->
            awaitChat()
            send("Seat 3")
            scenario.recreate()
            waitFor(hasText("Seat 3"))
            // While the app runs, the shortcut replaces the open chat with an empty one.
            context.startActivity(
                Intent(context, MainActivity::class.java).setAction(ACTION_NEW_CHAT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            compose.waitUntil(15_000) {
                runCatching { compose.onAllNodes(hasText("Seat 3")).fetchSemanticsNodes().isEmpty() }.getOrDefault(false)
            }
            awaitChat()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor(hasSetTextAction())
            icon(R.string.chat_send).assertDoesNotExist()
            assertEquals(emptyList<Any>(), vault.summaries.value)
        }

    @Test fun anUnsentDraftSurvivesRecreation() = launch { scenario ->
        startChat()
        compose.onNode(composer).performTextInput("Aisle")
        scenario.recreate()
        waitFor(composer and hasText("Aisle"))
    }

    @Test fun savingPromotesTheChatSoLeavingRelocksItInsteadOfDroppingIt() = launch { scenario ->
        startChat()
        send("Gate 4")
        saveAs("Trip")
        compose.waitUntil(15_000) { vault.summaries.value.size == 1 }
        assertWindowFlags(scenario, secure = true, awake = true)

        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor(hasText(label(R.string.chat_unlock)))
        compose.onNodeWithText("Gate 4").assertDoesNotExist()
        assertWindowFlags(scenario, secure = true, awake = true)
    }

    @Test fun anUnsavedChatOutlivesAStopWhileItsSaveWaitsForTheUser() = launch { scenario ->
        startChat()
        send("Row 12")
        val waiting = CompletableDeferred<Unit>().also { gate = it }
        saveAs("Trip")
        scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(500)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor(hasText("Row 12"))
        waiting.complete(Unit)
        compose.waitUntil(15_000) { vault.summaries.value.size == 1 }
        assertWindowFlags(scenario, secure = true, awake = true)
    }

    @Test fun aSaveThatFinishesWhileTheAppIsStoppedKeepsTheSavedChat() = launch { scenario ->
        startChat()
        send("Row 12")
        val waiting = CompletableDeferred<Unit>().also { gate = it }
        saveAs("Trip")
        scenario.moveToState(Lifecycle.State.CREATED)
        waiting.complete(Unit)
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (vault.summaries.value.isEmpty() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        // Time for the shell to act on the ended continuation while the app is still stopped.
        Thread.sleep(500)
        scenario.moveToState(Lifecycle.State.RESUMED)
        // It relocked at once in the background, but stays the open route instead of being dropped as unsaved.
        waitFor(hasText(label(R.string.chat_unlock)))
        assertEquals(1, vault.summaries.value.size)
        assertWindowFlags(scenario, secure = true, awake = true)
    }

    @Test fun theNewChatShortcutKeepsScreenshotsBlockedWhileAProtectedChatIsStillLeaving() {
        val resolver = context.contentResolver
        assumeTrue("Route transitions run only with animations on", Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f)
        runBlocking {
            vault.create(
                ChatTranscript("Gate 4", emptyMap(), emptyMap(), listOf(ChatMessage(1, ChatSide.A, "Boarding now", 1)), 1f),
                ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE), auth,
            ).id.also(vault::lock)
        }
        launch { scenario ->
            openHistory()
            node(R.string.library_browse).performClick()
            node(R.string.library_chats).performClick()
            node(R.string.library_locked_chat).performClick()
            waitFor(hasText(label(R.string.chat_unlock)))
            node(R.string.chat_unlock).performClick()
            waitFor(hasText("Boarding now") and !hasSetTextAction())

            // Frame by frame, until the unsaved chat has entered while the protected one is still on its way out.
            compose.mainClock.autoAdvance = false
            context.startActivity(
                Intent(context, MainActivity::class.java).setAction(ACTION_NEW_CHAT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            val sends = hasContentDescription(label(R.string.chat_send))
            var frames = 0
            while (compose.onAllNodes(sends).fetchSemanticsNodes().size < 2) {
                check(frames++ < 300) { "The new chat never entered beside the leaving one" }
                compose.mainClock.advanceTimeByFrame()
                Thread.sleep(10)
            }
            compose.onNode(hasText("Boarding now") and !hasSetTextAction()).assertExists()
            scenario.onActivity { assertEquals(true, it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) }

            compose.mainClock.autoAdvance = true
            waitFor(sends)
            assertWindowFlags(scenario, secure = false, awake = true)
        }
    }

    @Test fun anUnsavedChatRecreatedInTheBackgroundStillExpires() = launch { scenario ->
        startChat()
        send("Row 12")
        val waiting = CompletableDeferred<Unit>().also { gate = it }
        saveAs("Trip")
        scenario.moveToState(Lifecycle.State.CREATED)
        // Recreated while away, then its save fails: the chat must go before it shows again.
        scenario.recreate()
        waiting.completeExceptionally(ChatVaultException(ChatVaultException.Reason.CANCELLED))
        Thread.sleep(500)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor(hasSetTextAction())
        compose.onNodeWithText("Row 12").assertDoesNotExist()
        assertTrue(vault.summaries.value.isEmpty())
    }

    @Test fun aSavedChatOpensLockedBehindASecureWindowFromTheFirstFrameAndRestoresItOnExit() {
        val id = runBlocking {
            vault.create(
                ChatTranscript("Gate 4", emptyMap(), emptyMap(), emptyList(), 1f),
                ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE), auth,
            ).id.also(vault::lock)
        }
        launch { scenario ->
            openHistory()
            node(R.string.library_browse).performClick()
            node(R.string.library_chats).performClick()
            waitFor(hasText(label(R.string.library_locked_chat)))
            // Frame by frame: the frame that first composes the chat already has the window protected.
            compose.mainClock.autoAdvance = false
            node(R.string.library_locked_chat).performClick()
            var frames = 0
            while (compose.onAllNodes(hasText(label(R.string.chat_unlock))).fetchSemanticsNodes().isEmpty()) {
                check(frames++ < 300) { "The chat never composed" }
                compose.mainClock.advanceTimeByFrame()
            }
            scenario.onActivity { assertEquals(true, it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) }
            compose.mainClock.autoAdvance = true
            waitFor(hasText(label(R.string.chat_unlock)))
            assertWindowFlags(scenario, secure = true, awake = true)

            node(R.string.chat_unlock).performClick()
            waitFor(hasText("Gate 4"))
            // Protected titles stay out of the library, even while the chat is unlocked.
            assertEquals(null, vault.summaries.value.single { it.id == id }.title)

            // The recreated activity's first drawn frame is already protected.
            val firstDraw = AtomicInteger(-1)
            val watcher = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    activity.window.decorView.viewTreeObserver.addOnDrawListener {
                        firstDraw.compareAndSet(-1, activity.window.attributes.flags)
                    }
                }
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }
            app.registerActivityLifecycleCallbacks(watcher)
            try {
                scenario.recreate()
                // Checked before Compose settles: the shell applies the entry's settings when the new activity attaches.
                scenario.onActivity { assertFlags(it.window.attributes.flags, secure = true, awake = true) }
                waitFor(hasText("Gate 4"))
            } finally {
                app.unregisterActivityLifecycleCallbacks(watcher)
            }
            assertTrue(firstDraw.get() != -1 && firstDraw.get() and WindowManager.LayoutParams.FLAG_SECURE != 0)

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor(hasText(label(R.string.library_title)))
            assertWindowFlags(scenario, secure = false, awake = false)
            node(R.string.library_protected_chat).assertDoesNotExist()
            node(R.string.library_locked_chat).assertExists()
        }
    }

    // The sign editor's field has the same label, so wait until the chat's composer is the only text field.
    private val composer get() = hasSetTextAction() and hasContentDescription(label(R.string.chat_message))

    private fun startChat() {
        openHistory()
        node(R.string.library_start_chat).performClick()
        awaitChat()
    }

    private fun awaitChat() {
        waitFor(hasContentDescription(label(R.string.chat_send)))
        waitFor(hasSetTextAction())
    }

    private fun send(text: String) {
        compose.onNode(composer).performTextInput(text)
        // A semantics click, so a keyboard still animating in cannot take the tap.
        icon(R.string.chat_send).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText(text) and !hasSetTextAction())
    }

    private fun saveAs(title: String) {
        node(R.string.chat_save).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(hasSetTextAction() and hasText(label(R.string.chat_title_label))).performTextInput(title)
        node(R.string.chat_save_confirm).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun assertWindowFlags(scenario: ActivityScenario<MainActivity>, secure: Boolean, awake: Boolean) {
        compose.waitForIdle()
        scenario.onActivity { assertFlags(it.window.attributes.flags, secure, awake) }
    }

    private fun assertFlags(flags: Int, secure: Boolean, awake: Boolean) {
        assertEquals(secure, flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertEquals(awake, flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    private fun launch(block: (ActivityScenario<MainActivity>) -> Unit) =
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)).use(block)

    private fun openHistory() {
        waitFor(hasSetTextAction())
        icon(R.string.sign_history).performClick()
        node(R.string.history_title).assertExists()
    }

    private fun label(id: Int) = context.getString(id)
    private fun node(id: Int) = compose.onNodeWithText(label(id))
    private fun icon(id: Int) = compose.onNodeWithContentDescription(label(id))
    // While the activity pauses and resumes, the test briefly finds no compose hierarchy.
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
        try {
            compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1
        } catch (_: IllegalStateException) {
            false
        }
    }
}
