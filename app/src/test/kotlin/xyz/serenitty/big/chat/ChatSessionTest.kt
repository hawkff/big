package xyz.serenitty.big.chat

import android.view.Surface
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import xyz.serenitty.big.contract.CHAT_CONTINUATION_MILLIS
import xyz.serenitty.big.contract.CHAT_MAX_TRANSCRIPT_BYTES
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatOrientation
import xyz.serenitty.big.contract.ChatSide.A
import xyz.serenitty.big.contract.ChatSide.B
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.ChatWindow
import xyz.serenitty.big.contract.UnlockedChat
import xyz.serenitty.big.contract.isOpen
import xyz.serenitty.big.security.DeviceKeys
import xyz.serenitty.big.security.EncryptedChatVault
import xyz.serenitty.big.security.FakeChatVault
import xyz.serenitty.big.security.MemoryChatRecords
import xyz.serenitty.big.security.SoftwareDeviceKeys
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatSessionTest {
    private class TestWindow : ChatWindow {
        var blocked = false
        var orientation = ChatOrientation.UNCHANGED
        override fun setSecure(secure: Boolean) { blocked = secure }
        override fun requestOrientation(orientation: ChatOrientation) { this.orientation = orientation }
        override fun setKeepScreenOn(keepOn: Boolean) = Unit
        override suspend fun <T> continueAcrossStop(block: suspend () -> T): T = block()
    }

    private val auth = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?) = cipher
        override suspend fun passphrase() = CharArray(0)
    }
    private val window = TestWindow()
    private val options = ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE)
    private val later = ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.FIVE_MINUTES)

    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    private fun TestScope.fake() = FakeChatVault(backgroundScope, elapsedRealtime = { testScheduler.currentTime }, now = { 0 })
    private fun TestScope.session(vault: ChatVault = fake()) = ChatSession(null, vault, window)

    private fun ChatSession.say(text: String) {
        draft = text
        send()
    }

    @Test fun anUnsavedSendStoresTheCapturedSpeakerAndAlternates() = runTest {
        val chat = session()
        chat.say("Window?")
        chat.say("Aisle")
        assertEquals(listOf(A, B), chat.unsaved!!.messages.map { it.side })
        assertEquals(A, chat.turns.speaker)
        assertEquals("", chat.draft)

        chat.setAutoAlternate(false)
        chat.say("Thanks")
        assertEquals(A, chat.turns.speaker)
    }

    @Test fun aSendOverTheLimitFailsWithoutAdvancingTheTurn() = runTest {
        val chat = session()
        val huge = "x".repeat(CHAT_MAX_TRANSCRIPT_BYTES + 1)
        chat.say(huge)
        assertEquals(Reason.TOO_LARGE, chat.failure)
        assertEquals(A, chat.turns.speaker)
        assertEquals(huge, chat.draft)
        assertTrue(chat.unsaved!!.messages.isEmpty())
    }

    @Test fun savingKeepsTheSessionAndAFailedSavedSendKeepsTheTurn() = runTest {
        val fake = fake()
        var failing = false
        val vault = object : ChatVault by fake {
            override suspend fun save(id: Long, session: Long, transcript: ChatTranscript) {
                if (failing) throw ChatVaultException(Reason.IO)
                fake.save(id, session, transcript)
            }
        }
        val chat = session(vault)
        chat.say("Gate 4")
        chat.save("  Trip ", auth) {}
        assertEquals(fake.summaries.value.single().id, chat.savedId)
        assertNull(chat.unsaved)
        assertEquals("Trip", chat.open!!.transcript.title)
        assertTrue(window.blocked)

        chat.say("Boarding")
        assertEquals(listOf("Gate 4", "Boarding"), chat.open!!.transcript.messages.map { it.text })
        assertEquals(A, chat.turns.speaker)

        failing = true
        chat.say("Delayed")
        assertEquals(Reason.IO, chat.failure)
        assertEquals(A, chat.turns.speaker)
        assertEquals("Delayed", chat.draft)
        assertEquals(2, chat.open!!.transcript.messages.size)
    }

    @Test fun aRelockDropsTheTranscriptAndDrafts() = runTest {
        val fake = fake()
        val chat = session(fake)
        chat.say("Gate 4")
        chat.save("Trip", auth) {}
        chat.draft = "unsent"
        fake.lock(chat.savedId!!)
        assertNull(chat.open)
        assertEquals("", chat.draft)
    }

    @Test fun savingReportsTheIdBeforeTheContinuationEndsAndKeepsAChangedScreenshotChoice() = runTest {
        var continuing = false
        val stopping = object : ChatWindow by window {
            override suspend fun <T> continueAcrossStop(block: suspend () -> T): T {
                continuing = true
                try { return block() } finally { continuing = false }
            }
        }
        val chat = ChatSession(null, fake(), stopping)
        chat.say("Gate 4")
        chat.setBlockScreenshots(true)
        chat.setBlockScreenshots(false)
        var reported: Long? = null
        var reportedWhileContinuing = false
        chat.save("Trip", auth) {
            reported = it
            reportedWhileContinuing = continuing
        }
        assertEquals(chat.savedId, reported)
        assertTrue(reportedWhileContinuing)
        assertFalse(chat.open!!.options.blockScreenshots)
        assertFalse(window.blocked)
    }

    @Test fun undoPutsADeletedMessageBackInPlace() = runTest {
        val chat = session()
        fun texts() = chat.unsaved!!.messages.map { it.text }
        chat.say("One")
        chat.say("Two")
        chat.say("Three")
        chat.deleteMessage(2)
        assertEquals(listOf("One", "Three"), texts())
        chat.undoDelete(chat.deletedMessage!!)
        assertEquals(listOf("One", "Two", "Three"), texts())
        assertNull(chat.deletedMessage)

        // A message sent since took the deleted one's ID, so the restored copy gets a new one.
        chat.deleteMessage(3)
        val removed = chat.deletedMessage!!
        chat.say("Four")
        chat.undoDelete(removed)
        assertEquals(listOf("One", "Two", "Three", "Four"), texts())
        assertEquals(chat.unsaved!!.messages.size, chat.unsaved!!.messages.map { it.id }.toSet().size)
    }

    /** A session in its own store, as a route entry holds it; clearing the store closes the route. */
    private fun routed(vault: ChatVault, id: Long?): Pair<ViewModelStore, ChatSession> {
        val store = ViewModelStore()
        return store to ViewModelProvider(store, viewModelFactory { initializer { ChatSession(id, vault, window) } })[ChatSession::class.java]
    }

    private class GatedAuth : ChatAuthenticator {
        val gate = CompletableDeferred<Unit>()
        var askedPassphrase = false
        override suspend fun confirmDevice(cipher: Cipher?): Cipher? {
            gate.await()
            return cipher
        }
        override suspend fun passphrase(): CharArray {
            askedPassphrase = true
            return CharArray(0)
        }
    }

    private suspend fun FakeChatVault.lockedChat() =
        create(ChatTranscript("Trip", emptyMap(), emptyMap(), emptyList(), 1f), options, auth).id.also(::lock)

    /**
     * Window A has had its prompt answered and is still opening the chat when it closes; window B then unlocks and starts
     * typing. A must open nothing, so B keeps its session and its draft. A's vault work blocks a real thread there, as key
     * derivation does, so only the vault's own check before it publishes can stop it.
     */
    @Test fun aRouteClosedBeforeItsUnlockOpensLeavesTheNewerWindowAndItsDraft() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val software = SoftwareDeviceKeys()
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holdNext = AtomicBoolean(false)
        val device = object : DeviceKeys by software {
            override suspend fun unwrap(wrap: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray =
                software.unwrap(wrap, ad, auth).also {
                    if (holdNext.getAndSet(false)) {
                        reached.countDown()
                        release.await()
                    }
                }
        }
        val vault = EncryptedChatVault(
            scope, MemoryChatRecords(), device, resolver = { error("No documents in unit tests") },
            elapsedRealtime = { System.nanoTime() / 1_000_000 },
        )
        try {
            val id = vault.create(ChatTranscript("Trip", emptyMap(), emptyMap(), emptyList(), 1f), later, auth).id
            vault.lock(id)
            val (store, a) = routed(vault, id)
            holdNext.set(true)
            a.unlock(auth)
            assertTrue(reached.await(5, TimeUnit.SECONDS))
            store.clear()

            val b = ChatSession(id, vault, window)
            b.unlock(auth)
            until { b.open != null }
            b.say("Boarding")
            until { b.open?.transcript?.messages?.size == 1 }
            b.draft = "Gate changed"

            release.countDown()
            until { !a.busy }
            assertTrue(vault.summaries.value.isOpen(b.open!!))
            assertEquals("Gate changed", b.draft)
            assertEquals(listOf("Boarding"), b.open!!.transcript.messages.map { it.text })
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(10) }

    @Test fun closingARouteEndsItsPromptAndAsksNothingMore() = runTest {
        val fake = fake()
        val id = fake.lockedChat()
        val (store, chat) = routed(fake, id)
        val waiting = GatedAuth()
        chat.unlock(waiting)
        assertTrue(chat.busy)
        store.clear()
        runCurrent()
        // The device prompt ended without an answer.
        assertFalse(waiting.gate.isCompleted)
        assertTrue(fake.summaries.value.single().locked)

        // A call that outlives the route and asks only now gets no prompt.
        val asked = GatedAuth()
        val proceed = CompletableDeferred<Unit>()
        val askingLate = object : ChatVault by fake {
            override suspend fun unlock(id: Long, auth: ChatAuthenticator): UnlockedChat {
                proceed.await()
                auth.passphrase()
                return fake.unlock(id, auth)
            }
        }
        val (secondStore, second) = routed(askingLate, id)
        second.unlock(asked)
        secondStore.clear()
        proceed.complete(Unit)
        runCurrent()
        assertFalse(asked.askedPassphrase)
        assertNull(second.passphraseRequest)
        assertTrue(fake.summaries.value.single().locked)
    }

    @Test fun anAddPassphraseDialogFromARelockedSessionFailsWithoutCrashing() = runTest {
        val fake = fake()
        val id = fake.lockedChat()
        val chat = ChatSession(id, fake, window)
        chat.unlock(auth)
        val shown = chat.open!!.session
        fake.lock(id)
        chat.unlock(auth)
        val typed = "secret".toCharArray()
        chat.setPassphrase(shown, typed, auth)
        assertEquals(Reason.LOCKED, chat.failure)
        assertTrue(typed.all { it == '\u0000' })
        assertFalse(fake.summaries.value.single().locked)
    }

    @Test fun aDraftIsStoredOnceWhileItsSaveIsUnderWay() = runTest {
        val fake = fake()
        val id = fake.lockedChat()
        val writing = CompletableDeferred<Unit>()
        val slow = object : ChatVault by fake {
            override suspend fun save(id: Long, session: Long, transcript: ChatTranscript) {
                writing.await()
                fake.save(id, session, transcript)
            }
        }
        val chat = ChatSession(id, slow, window)
        chat.unlock(auth)
        chat.say("Boarding")
        chat.say("Boarding")
        writing.complete(Unit)
        runCurrent()
        assertEquals(listOf("Boarding"), chat.open!!.transcript.messages.map { it.text })
        assertEquals("", chat.draft)
        assertEquals(B, chat.turns.speaker)
    }

    @Test fun aFaceToFaceFallbackKeepsBothDraftsInSight() = runTest {
        val chat = session()
        chat.draft = "Window seat?"
        chat.setFaceToFace(true, Surface.ROTATION_0)
        chat.faceDrafts = mapOf(B to "Aisle please")
        chat.selectFace(B)
        chat.faceTurnRefused()
        assertEquals("Window seat?\nAisle please", chat.draft)
        assertTrue(chat.faceDrafts.isEmpty())
    }

    @Test fun passAndChangeSpeakerAreExplicit() = runTest {
        val chat = session()
        chat.say("Hi")
        chat.pass()
        assertEquals(B, chat.turns.viewer)
        assertEquals(B, chat.turns.speaker)
        chat.changeSpeaker(1)
        assertEquals(B, chat.unsaved!!.messages.single().side)
        chat.deleteMessage(1)
        assertTrue(chat.unsaved!!.messages.isEmpty())
    }

    @Test fun faceToFaceSendsAsEachPaneAndFallsBackToPass() = runTest {
        val chat = session()
        chat.setFaceToFace(true, Surface.ROTATION_0)
        assertEquals(ChatOrientation.PORTRAIT, window.orientation)
        chat.faceDrafts = mapOf(A to "Hi", B to "Hello")
        chat.sendFace(B)
        chat.sendFace(B)
        assertEquals(listOf(B), chat.unsaved!!.messages.map { it.side })
        assertEquals(A, chat.turns.speaker)

        chat.faceDrafts = mapOf(B to "Again")
        chat.selectFace(B)
        assertEquals(ChatOrientation.REVERSE_PORTRAIT, window.orientation)
        assertEquals(B, chat.bottomFaceSide(Surface.ROTATION_180))

        chat.faceTurnRefused()
        assertNull(chat.turns.faceSelected)
        assertEquals(B, chat.turns.viewer)
        assertEquals(B, chat.turns.speaker)
        assertEquals("Again", chat.draft)
        assertEquals(ChatOrientation.UNCHANGED, window.orientation)
    }

    /** The real vault on the test clock, for prompts that its deadlines end. */
    private fun TestScope.realVault() = EncryptedChatVault(
        backgroundScope, MemoryChatRecords(), SoftwareDeviceKeys(), resolver = { error("No documents in unit tests") },
        work = EmptyCoroutineContext, elapsedRealtime = { testScheduler.currentTime },
    )

    @Test fun leavingTheAppClosesThePassphraseDialogWithoutAnAnswer() = runTest {
        val vault = realVault()
        val saved = vault.create(ChatTranscript("Trip", emptyMap(), emptyMap(), emptyList(), 1f), options, auth)
        vault.setPassphrase(saved.id, saved.session, "secret".toCharArray(), auth)
        vault.lock(saved.id)
        val chat = ChatSession(saved.id, vault, window)
        chat.unlock(object : ChatAuthenticator {
            override suspend fun confirmDevice(cipher: Cipher?) = cipher
            override suspend fun passphrase() = chat.askPassphrase()
        })
        runCurrent()
        assertTrue(chat.passphraseRequest != null)
        vault.onBackground(testScheduler.currentTime)
        runCurrent()
        assertNull(chat.passphraseRequest)
        assertFalse(chat.busy)
        assertEquals(Reason.CANCELLED, chat.failure)
    }

    @Test fun anUnansweredCredentialScreenEndsAtItsDeadline() = runTest {
        val vault = realVault()
        val saved = vault.create(ChatTranscript("Trip", emptyMap(), emptyMap(), emptyList(), 1f), options, auth)
        val chat = ChatSession(saved.id, vault, window)
        chat.unlock(auth)
        runCurrent()
        val open = chat.open!!
        var dismissed = false
        val unanswered = object : ChatAuthenticator {
            override suspend fun confirmDevice(cipher: Cipher?): Cipher? {
                try {
                    awaitCancellation()
                } finally {
                    dismissed = true
                }
            }
            override suspend fun passphrase() = CharArray(0)
        }
        chat.setPassphrase(open.session, "secret".toCharArray(), unanswered)
        runCurrent()
        assertTrue(chat.busy)
        // The API 26-29 credential screen stops the app and is never answered.
        vault.onBackground(testScheduler.currentTime)
        advanceTimeBy(CHAT_CONTINUATION_MILLIS + 1)
        assertTrue(dismissed)
        assertFalse(chat.busy)
        assertEquals(Reason.CANCELLED, chat.failure)
    }

    @Test fun aDeleteWhoseSaveOutlastsARelockOffersNoUndo() = runTest {
        val fake = fake()
        val id = fake.lockedChat()
        val writing = CompletableDeferred<Unit>()
        var hold: CompletableDeferred<Unit>? = null
        val slow = object : ChatVault by fake {
            override suspend fun save(id: Long, session: Long, transcript: ChatTranscript) {
                fake.save(id, session, transcript)
                hold?.await()
            }
        }
        val chat = ChatSession(id, slow, window)
        chat.unlock(auth)
        chat.say("Boarding")
        hold = writing
        chat.deleteMessage(chat.open!!.transcript.messages.single().id)
        // The chat relocks while the delete is still being stored.
        fake.lock(id)
        writing.complete(Unit)
        runCurrent()
        assertNull(chat.deletedMessage)
        assertNull(chat.open)
    }

    @Test fun anUndoOfferedBeforeARelockDoesNothingAfterTheNextUnlock() = runTest {
        val fake = fake()
        val id = fake.lockedChat()
        val chat = ChatSession(id, fake, window)
        chat.unlock(auth)
        chat.say("Boarding")
        chat.deleteMessage(chat.open!!.transcript.messages.single().id)
        val offered = chat.deletedMessage!!
        fake.lock(id)
        assertNull(chat.deletedMessage)
        chat.unlock(auth)
        chat.undoDelete(offered)
        runCurrent()
        assertTrue(chat.open!!.transcript.messages.isEmpty())
    }

    @Test fun aPassWhileAMessageIsStoredIsNotUndoneWhenItLands() = runTest {
        val fake = fake()
        val id = fake.lockedChat()
        val writing = CompletableDeferred<Unit>()
        var hold: CompletableDeferred<Unit>? = null
        val slow = object : ChatVault by fake {
            override suspend fun save(id: Long, session: Long, transcript: ChatTranscript) {
                hold?.await()
                fake.save(id, session, transcript)
            }
        }
        val chat = ChatSession(id, slow, window)
        chat.unlock(auth)
        hold = writing
        chat.setSpeaker(B)
        chat.say("Boarding")
        // Them, who just spoke, takes the phone while the message is still being stored.
        chat.pass()
        writing.complete(Unit)
        runCurrent()
        assertEquals(listOf("Boarding"), chat.open!!.transcript.messages.map { it.text })
        assertEquals(B, chat.turns.speaker)
        assertEquals(B, chat.turns.viewer)
    }

    @Test fun aTitleThatCannotBeStoredIsNotSavedAndDoesNotCrash() = runTest {
        val fake = fake()
        val chat = session(fake)
        chat.say("Gate 4")
        chat.save("Trip\uD83D", auth) {}
        runCurrent()
        assertTrue(fake.summaries.value.isEmpty())
        assertNull(chat.savedId)
        assertEquals(listOf("Gate 4"), chat.unsaved!!.messages.map { it.text })
        assertFalse(chat.busy)
    }
}
