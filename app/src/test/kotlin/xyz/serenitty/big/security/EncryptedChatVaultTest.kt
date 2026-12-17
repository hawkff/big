package xyz.serenitty.big.security

import xyz.serenitty.big.contract.CHAT_CONTINUATION_MILLIS
import xyz.serenitty.big.contract.CHAT_MAX_MESSAGES
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatOptions.Relock
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.UnlockedChat
import xyz.serenitty.big.contract.isOpen
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EncryptedChatVaultTest {
    /** Answers at once, or waits for [gate] (device) or [passphraseGate] while set, and counts device prompts. */
    private class TestAuth(var typed: String = "secret") : ChatAuthenticator {
        var gate: CompletableDeferred<Unit>? = null
        var passphraseGate: CompletableDeferred<Unit>? = null
        var prompts = 0
        override suspend fun confirmDevice(cipher: Cipher?): Cipher? {
            prompts++
            gate?.await()
            return cipher
        }
        override suspend fun passphrase(): CharArray {
            passphraseGate?.await()
            return typed.toCharArray()
        }
    }

    private val auth = TestAuth()
    private val records = MemoryChatRecords()
    private val device = SoftwareDeviceKeys()
    private val transcript = ChatTranscript("Plane", emptyMap(), emptyMap(), listOf(ChatMessage(1, ChatSide.A, "Window or aisle?", 0)), 1f)
    private var clock = 0L

    private fun TestScope.vault() = EncryptedChatVault(
        backgroundScope, records, device, resolver = { error("No documents in unit tests") }, work = EmptyCoroutineContext,
        elapsedRealtime = { testScheduler.currentTime }, now = { clock++ },
    )
    private suspend fun EncryptedChatVault.saveChat(relock: Relock, blockScreenshots: Boolean = false) =
        create(transcript, ChatOptions(blockScreenshots, relock), auth)
    /** A new vault over the same records and keys, as after a restart; it deletes keys no record uses. */
    private fun TestScope.restart() {
        vault()
        runCurrent()
    }
    private fun EncryptedChatVault.locked() = summaries.value.filter { it.locked }.map { it.id }.toSet()
    private fun stored(id: Long) = records.records.getValue(id)

    @Test fun savedChatsAreStoredEncryptedAndReopenAfterARestart() = runTest {
        val chat = vault().saveChat(Relock.IMMEDIATE)
        assertEquals(1, auth.prompts)
        assertFalse(String(stored(chat.id).ciphertext, Charsets.ISO_8859_1).contains("Window"))
        assertFalse(String(stored(chat.id).keyWrap, Charsets.ISO_8859_1).contains("Plane"))

        // A new process: the chat starts locked and its title stays hidden until the device unlocks it.
        val restarted = vault()
        runCurrent()
        val summary = restarted.summaries.value.single()
        assertTrue(summary.locked)
        assertNull(summary.title)
        val reopened = restarted.unlock(chat.id, auth)
        assertEquals(transcript, reopened.transcript)
        assertFalse(reopened.hasPassphrase)
        assertEquals("Plane", restarted.summaries.value.single().title)
        restarted.save(reopened.id, reopened.session, transcript.copy(title = "Train"))
        restarted.lock(chat.id)
        assertEquals("Train", restarted.unlock(chat.id, auth).transcript.title)
    }

    @Test fun aCiphertextMovedToAnotherChatDoesNotOpen() = runTest {
        val vault = vault()
        val first = vault.saveChat(Relock.IMMEDIATE).id
        val second = vault.saveChat(Relock.IMMEDIATE).id
        vault.lock(second)
        records.replace(second, 0, stored(first).ciphertext, stored(second).keyWrap)
        expect(Reason.CORRUPT) { vault.unlock(second, auth) }
    }

    @Test fun timedRelockFiresAtEachDeadlineAndIsRecheckedOnReturn() = runTest {
        val vault = vault()
        val immediate = vault.saveChat(Relock.IMMEDIATE).id
        val minute = vault.saveChat(Relock.ONE_MINUTE).id
        val five = vault.saveChat(Relock.FIVE_MINUTES).id

        vault.onBackground(testScheduler.currentTime)
        assertEquals(setOf(immediate), vault.locked())
        advanceTimeBy(59_999)
        assertEquals(setOf(immediate), vault.locked())
        advanceTimeBy(2)
        assertEquals(setOf(immediate, minute), vault.locked())
        assertNull(vault.summaries.value.single { it.id == minute }.title)
        assertEquals("Plane", vault.summaries.value.single { it.id == five }.title)

        vault.onForeground(testScheduler.currentTime + 300_000)
        assertEquals(setOf(immediate, minute, five), vault.locked())
    }

    @Test fun titlesOfChatsThatBlockScreenshotsAreWithheld() = runTest {
        val vault = vault()
        val id = vault.saveChat(Relock.FIVE_MINUTES, blockScreenshots = true).id
        assertNull(vault.summaries.value.single { it.id == id }.title)
    }

    @Test fun aLockOrDeleteDuringAuthenticationRevokesTheUnlock() = runTest {
        val vault = vault()
        for (expected in listOf(Reason.LOCKED, Reason.NOT_FOUND)) {
            val id = vault.saveChat(Relock.FIVE_MINUTES).id
            vault.lock(id)
            val gate = CompletableDeferred<Unit>().also { auth.gate = it }
            val unlock = async { runCatching { vault.unlock(id, auth) } }
            runCurrent()
            if (expected == Reason.LOCKED) vault.lock(id) else vault.delete(id)
            runCurrent()
            gate.complete(Unit)
            assertEquals(expected, (unlock.await().exceptionOrNull() as ChatVaultException).reason)
            assertTrue(vault.summaries.value.none { it.id == id && !it.locked })
            auth.gate = null
        }
    }

    @Test fun aRelockRevokesTheSessionForSaves() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        vault.lock(chat.id)
        assertFalse(vault.summaries.value.isOpen(chat))
        expect(Reason.LOCKED) { vault.save(chat.id, chat.session, transcript) }
        expect(Reason.LOCKED) { vault.update(chat.id, chat.session, ChatOptions(false, Relock.IMMEDIATE)) }
        val reopened = vault.unlock(chat.id, auth)
        vault.update(reopened.id, reopened.session, ChatOptions(false, Relock.ONE_MINUTE))
        vault.lock(chat.id)
        assertEquals(Relock.ONE_MINUTE, vault.unlock(chat.id, auth).options.relock)
    }

    @Test fun aPendingUnlockMayFinishOnlyWithinItsContinuation() = runTest {
        val vault = vault()
        val other = vault.saveChat(Relock.IMMEDIATE).id
        val waiting = vault.saveChat(Relock.IMMEDIATE).id
        vault.lock(waiting)

        var gate = CompletableDeferred<Unit>().also { auth.gate = it }
        var unlock = async { runCatching { vault.unlock(waiting, auth) } }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        assertEquals(setOf(other, waiting), vault.locked())
        advanceTimeBy(CHAT_CONTINUATION_MILLIS - 1)
        vault.onForeground(testScheduler.currentTime)
        gate.complete(Unit)
        val opened: UnlockedChat = unlock.await().getOrThrow()
        assertTrue(vault.summaries.value.isOpen(opened))

        vault.lock(waiting)
        gate = CompletableDeferred<Unit>().also { auth.gate = it }
        unlock = async { runCatching { vault.unlock(waiting, auth) } }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        advanceTimeBy(CHAT_CONTINUATION_MILLIS + 1)
        // It ends at its deadline, without the user's answer.
        assertTrue(unlock.isCompleted)
        assertEquals(Reason.CANCELLED, (unlock.await().exceptionOrNull() as ChatVaultException).reason)
        gate.complete(Unit)
        assertEquals(setOf(other, waiting), vault.locked())
    }

    @Test fun aPassphraseChangeFailsUnlocksStartedBeforeIt() = runTest {
        val vault = vault()
        for (clear in listOf(false, true)) {
            for (waitingForPassphrase in listOf(false, true)) {
                val chat = vault.saveChat(Relock.FIVE_MINUTES)
                vault.setPassphrase(chat.id, chat.session, "old".toCharArray(), auth)
                val open = vault.unlock(chat.id, TestAuth("old"))

                // Another window starts unlocking with the old passphrase, then the first one changes it.
                val other = TestAuth("old")
                val gate = CompletableDeferred<Unit>().also { if (waitingForPassphrase) other.passphraseGate = it else other.gate = it }
                val unlock = async { runCatching { vault.unlock(chat.id, other) } }
                runCurrent()
                if (clear) vault.clearPassphrase(chat.id, open.session, auth)
                else vault.setPassphrase(chat.id, open.session, "new".toCharArray(), auth)
                gate.complete(Unit)
                assertEquals(Reason.LOCKED, (unlock.await().exceptionOrNull() as ChatVaultException).reason)

                vault.lock(chat.id)
                if (!clear) expect(Reason.WRONG_PASSPHRASE) { vault.unlock(chat.id, TestAuth("old")) }
                assertEquals(!clear, vault.unlock(chat.id, TestAuth("new")).hasPassphrase)
            }
        }
    }

    @Test fun aPromptNeverExtendsAnOpenSessionAndCancellingAfterTheRelockLeavesItLocked() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val wrap = stored(chat.id).keyWrap
        val gate = CompletableDeferred<Unit>().also { auth.gate = it }
        val change = async { runCatching { vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth) } }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        assertEquals(setOf(chat.id), vault.locked())
        advanceTimeBy(1_000)
        vault.onForeground(testScheduler.currentTime)
        gate.completeExceptionally(ChatVaultException(Reason.CANCELLED))
        assertEquals(Reason.CANCELLED, (change.await().exceptionOrNull() as ChatVaultException).reason)
        assertEquals(setOf(chat.id), vault.locked())
        assertTrue(wrap.contentEquals(stored(chat.id).keyWrap))
        assertEquals(1, device.keys.size)
    }

    @Test fun aPassphraseChangeWhoseCredentialScreenStoppedTheAppCommitsWithinItsContinuation() = runTest {
        val vault = vault()
        for (late in listOf(false, true)) {
            val chat = vault.saveChat(Relock.IMMEDIATE)
            val wrap = stored(chat.id).keyWrap
            val gate = CompletableDeferred<Unit>().also { auth.gate = it }
            val change = async { runCatching { vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth) } }
            runCurrent()
            // The API 26-29 credential screen stops the app; the open chat relocks at once, the change waits on.
            vault.onBackground(testScheduler.currentTime)
            assertTrue(chat.id in vault.locked())
            advanceTimeBy(if (late) CHAT_CONTINUATION_MILLIS + 1 else CHAT_CONTINUATION_MILLIS - 1)
            gate.complete(Unit)
            val result = change.await()
            vault.onForeground(testScheduler.currentTime)
            auth.gate = null
            assertTrue(chat.id in vault.locked())
            if (late) {
                assertEquals(Reason.CANCELLED, (result.exceptionOrNull() as ChatVaultException).reason)
                assertTrue(wrap.contentEquals(stored(chat.id).keyWrap))
                assertFalse(vault.unlock(chat.id, auth).hasPassphrase)
            } else {
                result.getOrThrow()
                auth.typed = "wrong"
                expect(Reason.WRONG_PASSPHRASE) { vault.unlock(chat.id, auth) }
                auth.typed = "secret"
                assertTrue(vault.unlock(chat.id, auth).hasPassphrase)
            }
            vault.delete(chat.id)
        }
        restart()
        assertTrue(device.keys.isEmpty())
    }

    @Test fun anInAppPassphrasePromptGetsNoContinuation() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth)
        val gate = CompletableDeferred<Unit>().also { auth.passphraseGate = it }
        val unlock = async { runCatching { vault.unlock(chat.id, auth) } }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        assertEquals(setOf(chat.id), vault.locked())
        advanceTimeBy(1_000)
        vault.onForeground(testScheduler.currentTime)
        gate.complete(Unit)
        assertEquals(Reason.CANCELLED, (unlock.await().exceptionOrNull() as ChatVaultException).reason)
        assertEquals(setOf(chat.id), vault.locked())
    }

    @Test fun eachUnlockRevokesTheChatsOtherSessions() = runTest {
        val vault = vault()
        val first = vault.saveChat(Relock.FIVE_MINUTES)
        val second = vault.unlock(first.id, auth)
        assertFalse(vault.summaries.value.isOpen(first))
        assertTrue(vault.summaries.value.isOpen(second))
        expect(Reason.LOCKED) { vault.save(first.id, first.session, transcript.copy(title = "Old window")) }
        // The one open session sets the policy every display of the chat follows.
        vault.update(second.id, second.session, ChatOptions(blockScreenshots = true, relock = Relock.FIVE_MINUTES))
        assertNull(vault.summaries.value.single().title)
        assertTrue(vault.summaries.value.isOpen(second))
    }

    @Test fun aPassphraseReplacesTheDeviceOnlyWrapAndClearingRestoresIt() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val deviceOnly = stored(chat.id).keyWrap
        vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth)
        // One device key per chat: the device-only one is gone, so the old wrap no longer opens.
        assertEquals(1, device.keys.size)
        assertFalse(deviceOnly.contentEquals(stored(chat.id).keyWrap))
        records.replace(chat.id, 0, stored(chat.id).ciphertext, deviceOnly)
        vault.lock(chat.id)
        expect(Reason.KEY_INVALIDATED) { vault.unlock(chat.id, auth) }
    }

    @Test fun openingAPassphraseChatNeedsTheDeviceAndThePassphrase() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val typed = "secret".toCharArray()
        vault.setPassphrase(chat.id, chat.session, typed, auth)
        assertTrue(typed.all { it == '\u0000' })
        vault.lock(chat.id)

        auth.typed = "wrong"
        expect(Reason.WRONG_PASSPHRASE) { vault.unlock(chat.id, auth) }
        assertTrue(vault.locked().contains(chat.id))
        auth.typed = "secret"
        val reopened = vault.unlock(chat.id, auth)
        assertTrue(reopened.hasPassphrase)
        assertEquals(transcript, reopened.transcript)

        vault.clearPassphrase(reopened.id, reopened.session, auth)
        vault.lock(chat.id)
        auth.typed = "wrong"
        assertFalse(vault.unlock(chat.id, auth).hasPassphrase)
        assertEquals(1, device.keys.size)
    }

    @Test fun anInvalidatedKeyIsReportedAndTheChatStaysDeletable() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        vault.lock(chat.id)
        device.keys.clear()
        expect(Reason.KEY_INVALIDATED) { vault.unlock(chat.id, auth) }
        assertEquals(listOf(chat.id), vault.summaries.value.map { it.id })
        vault.delete(chat.id)
        assertTrue(records.records.isEmpty())
        assertTrue(vault.summaries.value.isEmpty())
    }

    @Test fun deletingAChatRemovesItsRecordAndDeviceKey() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        vault.delete(chat.id)
        assertTrue(records.records.isEmpty())
        expect(Reason.NOT_FOUND) { vault.unlock(chat.id, auth) }
        // Delete leaves the device key, which a swapped-in wrap could share, to the next start.
        assertEquals(1, device.keys.size)
        restart()
        assertTrue(device.keys.isEmpty())
    }

    @Test fun savingNeedsASecureLockAndTranscriptsWithinTheLimits() = runTest {
        val vault = vault()
        device.isDeviceSecure = false
        expect(Reason.NO_SECURE_LOCK) { vault.saveChat(Relock.IMMEDIATE) }
        assertTrue(records.records.isEmpty())
        device.isDeviceSecure = true
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val tooMany = List(CHAT_MAX_MESSAGES + 1) { ChatMessage(it.toLong(), ChatSide.A, "", 0) }
        expect(Reason.TOO_LARGE) { vault.save(chat.id, chat.session, transcript.copy(messages = tooMany)) }
        expect(Reason.NOT_FOUND) { vault.unlock(chat.id + 1, auth) }
    }

    @Test fun aCancelledPromptLeavesNoRecordOrKeyBehind() = runTest {
        val vault = vault()
        val cancelling = object : ChatAuthenticator {
            override suspend fun confirmDevice(cipher: Cipher?): Cipher? = throw ChatVaultException(Reason.CANCELLED)
            override suspend fun passphrase() = CharArray(0)
        }
        expect(Reason.CANCELLED) { vault.create(transcript, ChatOptions(true, Relock.IMMEDIATE), cancelling) }
        assertTrue(records.records.isEmpty())
        assertTrue(device.keys.isEmpty())
    }
    @Test fun aKeyWrapOpensOnlyForItsChatAndRevision() = runTest {
        val vault = vault()
        val first = vault.saveChat(Relock.IMMEDIATE).id
        val second = vault.saveChat(Relock.IMMEDIATE).id
        vault.lock(first)
        vault.lock(second)
        val wrap = stored(first).keyWrap
        // The revision follows the kind byte; a wrap claiming another revision does not open.
        records.replace(first, 0, stored(first).ciphertext, wrap.copyOf().also { it[8] = (it[8] + 1).toByte() })
        expect(Reason.CORRUPT) { vault.unlock(first, auth) }
        // Nor does another chat's wrap, even with that chat's own device key still in place.
        records.replace(first, 0, stored(first).ciphertext, stored(second).keyWrap)
        expect(Reason.CORRUPT) { vault.unlock(first, auth) }
        // Deleting the damaged chat, as its lock screen offers, keeps the key the other chat still uses.
        vault.delete(first)
        restart()
        assertEquals(transcript, vault.unlock(second, auth).transcript)
        vault.delete(second)
        restart()
        assertTrue(device.keys.isEmpty())
    }

    @Test fun aPassphraseChangeGivesTheChatANewKeySoTheOldWrapOpensNothingCurrent() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val deviceOnly = stored(chat.id).keyWrap
        val oldKeys = HashMap(device.keys)
        vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth)
        assertEquals(1L, ByteBuffer.wrap(stored(chat.id).keyWrap, 1, 8).long)
        // As if the old device key outlived an interrupted change: the old wrap still opens, but only the old key.
        device.keys.putAll(oldKeys)
        records.replace(chat.id, 0, stored(chat.id).ciphertext, deviceOnly)
        vault.lock(chat.id)
        expect(Reason.CORRUPT) { vault.unlock(chat.id, auth) }
    }

    @Test fun startingDeletesDeviceKeysThatNoRecordUses() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val used = device.keys.keys.toSet()
        // As if a save stopped between creating its device key and storing its record.
        device.keys[999L] = ByteArray(32)
        vault()
        runCurrent()
        assertEquals(used, device.keys.keys)
        vault.lock(chat.id)
        assertEquals(transcript, vault.unlock(chat.id, auth).transcript)
    }

    @Test fun anUnlockPublishesTheEditThatCommittedWhileItsUserAnswered() = runTest {
        val vault = vault()
        val open = vault.saveChat(Relock.FIVE_MINUTES)
        val other = TestAuth()
        val answered = CompletableDeferred<Unit>().also { other.gate = it }
        val unlock = async { vault.unlock(open.id, other) }
        runCurrent()
        // The open window saves; its write is under way when the other window's user answers.
        val writing = CompletableDeferred<Unit>().also { records.beforeReplace = it }
        val edited = transcript.copy(title = "Edited")
        val save = async { vault.save(open.id, open.session, edited) }
        runCurrent()
        answered.complete(Unit)
        runCurrent()
        assertFalse(unlock.isCompleted)
        writing.complete(Unit)
        save.await()
        assertEquals(edited, unlock.await().transcript)
    }

    @Test fun anUnlockThatFinishesWhileStoppedPastItsRelockIsLocked() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.IMMEDIATE)
        vault.lock(chat.id)
        val gate = CompletableDeferred<Unit>().also { auth.gate = it }
        val unlock = async { runCatching { vault.unlock(chat.id, auth) } }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        gate.complete(Unit)
        assertEquals(Reason.LOCKED, (unlock.await().exceptionOrNull() as ChatVaultException).reason)
        assertEquals(setOf(chat.id), vault.locked())
    }

    @Test fun aPassphraseChangeCancelledAfterItsWriteKeepsTheNewKey() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        val resumed = CompletableDeferred<Unit>().also { records.afterWrite = it }
        val change = async { vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth) }
        runCurrent()
        change.cancel()
        runCurrent()
        resumed.complete(Unit)
        runCurrent()
        records.afterWrite = null
        // The window is still open: what it saves next must be sealed under the new key, not a wiped copy of it.
        val edited = transcript.copy(title = "After the change")
        vault.save(chat.id, chat.session, edited)
        vault.lock(chat.id)
        val reopened = vault.unlock(chat.id, auth)
        assertTrue(reopened.hasPassphrase)
        assertEquals(edited, reopened.transcript)
        assertEquals(1, device.keys.size)
    }

    @Test fun aSaveCancelledAfterItsWriteKeepsTheChatAndItsKey() = runTest {
        val vault = vault()
        val resumed = CompletableDeferred<Unit>().also { records.afterWrite = it }
        val create = async { vault.saveChat(Relock.FIVE_MINUTES) }
        runCurrent()
        create.cancel()
        runCurrent()
        resumed.complete(Unit)
        runCurrent()
        records.afterWrite = null
        val id = records.records.keys.single()
        // The caller left, so the stored chat stays locked.
        assertTrue(vault.summaries.value.single().locked)
        assertEquals(transcript, vault.unlock(id, auth).transcript)
    }

    @Test fun lockIfSessionLeavesANewerSessionOpen() = runTest {
        val vault = vault()
        val first = vault.saveChat(Relock.FIVE_MINUTES)
        val second = vault.unlock(first.id, auth)
        vault.lockIfSession(first.id, first.session)
        assertTrue(vault.summaries.value.isOpen(second))
        vault.lockIfSession(second.id, second.session)
        assertEquals(setOf(first.id), vault.locked())
    }

    @Test fun storageFailuresAreIoAndAFailedLoadIsRetried() = runTest {
        records.metadataFailures = 1
        val vault = vault()
        runCurrent()
        // The first load failed; the next operation loads again.
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        records.writeFailure = IllegalStateException("database or disk is full")
        expect(Reason.IO) { vault.save(chat.id, chat.session, transcript.copy(title = "Full")) }
        assertEquals(transcript, vault.unlock(chat.id, auth).transcript)

        records.metadataFailures = 1
        val restarted = vault()
        runCurrent()
        assertTrue(restarted.summaries.value.isEmpty())
        restarted.onForeground(testScheduler.currentTime)
        runCurrent()
        assertEquals(listOf(chat.id), restarted.summaries.value.map { it.id })
    }

    @Test fun aNewChatKeyIsWipedWhenWrappingOrStoringFails() = runTest {
        val wrapped = mutableListOf<ByteArray>()
        val failing = object : DeviceKeys by device {
            var fail = true
            override suspend fun wrap(plain: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray {
                wrapped += plain
                if (fail) throw ChatVaultException(Reason.CANCELLED)
                return device.wrap(plain, ad, auth)
            }
        }
        val vault = EncryptedChatVault(
            backgroundScope, records, failing, resolver = { error("No documents in unit tests") }, work = EmptyCoroutineContext,
            elapsedRealtime = { testScheduler.currentTime }, now = { clock++ },
        )
        expect(Reason.CANCELLED) { vault.saveChat(Relock.IMMEDIATE) }
        failing.fail = false
        records.writeFailure = IllegalStateException("database or disk is full")
        expect(Reason.IO) { vault.saveChat(Relock.IMMEDIATE) }
        assertEquals(2, wrapped.size)
        assertTrue(wrapped.all { key -> key.all { it == 0.toByte() } })
        assertTrue(device.keys.isEmpty())
    }

    @Test fun anUnlockWhoseCallerLeavesRightAfterItOpenedIsLockedAgain() = runTest {
        val vault = EncryptedChatVault(
            backgroundScope, records, device, resolver = { error("No documents in unit tests") }, work = StandardTestDispatcher(testScheduler),
            elapsedRealtime = { testScheduler.currentTime }, now = { clock++ },
        )
        val id = vault.saveChat(Relock.FIVE_MINUTES).id
        vault.lock(id)
        lateinit var unlock: Deferred<UnlockedChat>
        // The caller leaves as soon as the chat shows as open, before the result reaches it.
        backgroundScope.launch {
            vault.summaries.first { chats -> chats.any { it.id == id && !it.locked } }
            unlock.cancel()
        }
        runCurrent()
        unlock = async { vault.unlock(id, auth) }
        runCurrent()
        assertTrue(unlock.isCancelled)
        assertEquals(setOf(id), vault.locked())
    }

    @Test fun aPassphraseChangeAbandonedAtItsDeadlineWipesWhatItHeldWithoutAnAnswer() = runTest {
        val held = mutableListOf<ByteArray>()
        val capturing = object : DeviceKeys by device {
            override suspend fun wrap(plain: ByteArray, ad: ByteArray, auth: ChatAuthenticator): ByteArray {
                held += plain
                return device.wrap(plain, ad, auth)
            }
        }
        val vault = EncryptedChatVault(
            backgroundScope, records, capturing, resolver = { error("No documents in unit tests") }, work = EmptyCoroutineContext,
            elapsedRealtime = { testScheduler.currentTime }, now = { clock++ },
        )
        val chat = vault.saveChat(Relock.IMMEDIATE)
        val wrap = stored(chat.id).keyWrap
        held.clear()
        auth.gate = CompletableDeferred()
        val change = async { runCatching { vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth) } }
        runCurrent()
        // The API 26-29 credential screen stops the app and is never answered.
        vault.onBackground(testScheduler.currentTime)
        advanceTimeBy(CHAT_CONTINUATION_MILLIS + 1)
        assertTrue(change.isCompleted)
        assertEquals(Reason.CANCELLED, (change.await().exceptionOrNull() as ChatVaultException).reason)
        assertTrue(held.single().all { it == 0.toByte() })
        assertTrue(wrap.contentEquals(stored(chat.id).keyWrap))
    }

    @Test fun aLockBeforeAPassphraseRemovalCommitsFailsIt() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth)
        val wrap = stored(chat.id).keyWrap
        val gate = CompletableDeferred<Unit>().also { auth.gate = it }
        val clear = async { runCatching { vault.clearPassphrase(chat.id, chat.session, auth) } }
        runCurrent()
        // Answered, and re-reading the record before it commits, when the window closes and locks the chat.
        val reading = CompletableDeferred<Unit>().also { records.beforeRead = it }
        gate.complete(Unit)
        runCurrent()
        vault.lock(chat.id)
        records.beforeRead = null
        reading.complete(Unit)
        assertEquals(Reason.LOCKED, (clear.await().exceptionOrNull() as ChatVaultException).reason)
        assertTrue(wrap.contentEquals(stored(chat.id).keyWrap))
        assertEquals(1, device.keys.size)
    }

    @Test fun anUnreadableRecordDisablesNeitherTheListNorOtherChats() = runTest {
        val vault = vault()
        val broken = vault.saveChat(Relock.IMMEDIATE).id
        val healthy = vault.saveChat(Relock.IMMEDIATE).id
        device.keys[999L] = ByteArray(32)
        records.brokenReads += broken
        records.brokenKeyWraps += broken
        val restarted = vault()
        runCurrent()
        assertEquals(setOf(broken, healthy), restarted.summaries.value.map { it.id }.toSet())
        assertEquals(transcript, restarted.unlock(healthy, auth).transcript)
        expect(Reason.IO) { restarted.unlock(broken, auth) }
        // The key inventory was incomplete, so no key was deleted.
        assertTrue(999L in device.keys)
    }

    /**
     * The caller is cancelled after the device prompt but before the chat is encrypted, while a real thread is held in
     * the store step's clock read. The store step finishes regardless and must seal with the key its wrap holds.
     */
    @Test fun aSaveCancelledBeforeItsEncryptionStoresAChatItsOwnKeyOpens() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holdNext = AtomicBoolean(false)
        val vault = EncryptedChatVault(
            scope, records, device, resolver = { error("No documents in unit tests") }, work = Dispatchers.Default,
            elapsedRealtime = { 0 },
            now = {
                if (holdNext.getAndSet(false)) {
                    reached.countDown()
                    release.await()
                }
                clock++
            },
        )
        try {
            holdNext.set(true)
            val create = scope.async { vault.saveChat(Relock.FIVE_MINUTES) }
            assertTrue(reached.await(5, TimeUnit.SECONDS))
            create.cancel()
            // Time for a cancelled caller's own cleanup to run, as it did before the store step finished.
            Thread.sleep(300)
            release.countDown()
            create.join()
            val id = records.records.keys.single()
            assertTrue(vault.summaries.value.single().locked)
            assertEquals(transcript, vault.unlock(id, auth).transcript)
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test fun aCompletedUnlockLeavesNoDeadlineTimerBehind() = runTest {
        val vault = vault()
        val id = vault.saveChat(Relock.FIVE_MINUTES).id
        vault.lock(id)
        val gate = CompletableDeferred<Unit>().also { auth.gate = it }
        val unlock = async { vault.unlock(id, auth) }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        advanceTimeBy(1_000)
        vault.onForeground(testScheduler.currentTime)
        gate.complete(Unit)
        unlock.await()
        runCurrent()
        // Its deadline timer, which would keep the operation and its result, is gone with it.
        assertTrue(backgroundScope.coroutineContext.job.children.none())
    }

    @Test fun noNewOperationStartsWhileTheAppIsStopped() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        vault.lock(chat.id)
        vault.onBackground(testScheduler.currentTime)
        expect(Reason.CANCELLED) { vault.unlock(chat.id, auth) }
        expect(Reason.CANCELLED) { vault.saveChat(Relock.FIVE_MINUTES) }
        assertEquals(1, records.records.size)
        vault.onForeground(testScheduler.currentTime)
        assertEquals(transcript, vault.unlock(chat.id, auth).transcript)
    }

    @Test fun aDeleteThatFailsKeepsTheChatListed() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        records.writeFailure = IllegalStateException("database or disk is full")
        expect(Reason.IO) { vault.delete(chat.id) }
        assertEquals(listOf(chat.id), vault.summaries.value.map { it.id })
        assertTrue(vault.summaries.value.isOpen(chat))
        vault.delete(chat.id)
        assertTrue(vault.summaries.value.isEmpty())
    }

    @Test fun aCommittedPassphraseChangeSucceedsEvenIfTheOldKeyCannotBeDeleted() = runTest {
        val stubborn = object : DeviceKeys by device {
            var failDeletes = false
            override fun delete(wrap: ByteArray) {
                if (failDeletes) throw IllegalStateException("Keystore busy")
                device.delete(wrap)
            }
        }
        val vault = EncryptedChatVault(
            backgroundScope, records, stubborn, resolver = { error("No documents in unit tests") }, work = EmptyCoroutineContext,
            elapsedRealtime = { testScheduler.currentTime }, now = { clock++ },
        )
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        stubborn.failDeletes = true
        vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth)
        stubborn.failDeletes = false
        vault.lock(chat.id)
        assertTrue(vault.unlock(chat.id, auth).hasPassphrase)
        // The old key stays until the next start finds no record using it.
        assertEquals(2, device.keys.size)
        restart()
        assertEquals(1, device.keys.size)
    }

    @Test fun aShorterRelockCommittedWhileStoppedAppliesAtOnce() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        // The change to Immediately is still being written when the app stops.
        val writing = CompletableDeferred<Unit>().also { records.beforeReplace = it }
        val update = async { vault.update(chat.id, chat.session, ChatOptions(blockScreenshots = false, relock = Relock.IMMEDIATE)) }
        runCurrent()
        vault.onBackground(testScheduler.currentTime)
        assertTrue(vault.locked().isEmpty())
        writing.complete(Unit)
        update.await()
        assertEquals(setOf(chat.id), vault.locked())
    }

    @Test fun theFirstUnlockDoesNotWaitForTheStartupKeyScan() = runTest {
        val chat = vault().saveChat(Relock.FIVE_MINUTES)
        val scanning = CompletableDeferred<Unit>().also { records.beforeKeyWrap = it }
        val restarted = vault()
        runCurrent()
        assertEquals(transcript, restarted.unlock(chat.id, auth).transcript)
        scanning.complete(Unit)
    }

    @Test fun aFailedCleanupKeepsTheOriginalFailure() = runTest {
        val stubborn = object : DeviceKeys by device {
            override fun delete(wrap: ByteArray) = throw IllegalStateException("Keystore busy")
        }
        val vault = EncryptedChatVault(
            backgroundScope, records, stubborn, resolver = { error("No documents in unit tests") }, work = EmptyCoroutineContext,
            elapsedRealtime = { testScheduler.currentTime }, now = { clock++ },
        )
        records.writeFailure = IllegalStateException("database or disk is full")
        expect(Reason.IO) { vault.saveChat(Relock.FIVE_MINUTES) }
    }

    @Test fun aPassphraseChangedWhileTheUserTypesIsLockedNotWrong() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        vault.setPassphrase(chat.id, chat.session, "old".toCharArray(), auth)
        val open = vault.unlock(chat.id, TestAuth("old"))
        // Another window waits for its passphrase, then answers with the passphrase that is current by then.
        val other = TestAuth("new")
        val typing = CompletableDeferred<Unit>().also { other.passphraseGate = it }
        val unlock = async { runCatching { vault.unlock(chat.id, other) } }
        runCurrent()
        vault.setPassphrase(chat.id, open.session, "new".toCharArray(), auth)
        typing.complete(Unit)
        assertEquals(Reason.LOCKED, (unlock.await().exceptionOrNull() as ChatVaultException).reason)
    }

    @Test fun aPassphraseRemovalWhoseCallerLeftBeforeItCommitsChangesNothing() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth)
        val wrap = stored(chat.id).keyWrap
        val confirming = CompletableDeferred<Unit>().also { auth.gate = it }
        val clear = async { vault.clearPassphrase(chat.id, chat.session, auth) }
        runCurrent()
        // Its last read before committing waits; meanwhile the window closes, without locking the chat.
        val reading = CompletableDeferred<Unit>().also { records.beforeRead = it }
        confirming.complete(Unit)
        runCurrent()
        records.beforeRead = null
        clear.cancel()
        reading.complete(Unit)
        runCurrent()
        assertTrue(clear.isCancelled)
        assertTrue(wrap.contentEquals(stored(chat.id).keyWrap))
    }

    @Test fun aPassphraseChangeFromASupersededWindowDoesNotCommit() = runTest {
        val vault = vault()
        val first = vault.saveChat(Relock.FIVE_MINUTES)
        val wrap = stored(first.id).keyWrap
        val confirming = CompletableDeferred<Unit>().also { auth.gate = it }
        val change = async { runCatching { vault.setPassphrase(first.id, first.session, "secret".toCharArray(), auth) } }
        runCurrent()
        // Another window unlocks the chat while the first one's credential screen is up.
        val second = vault.unlock(first.id, TestAuth())
        confirming.complete(Unit)
        assertEquals(Reason.LOCKED, (change.await().exceptionOrNull() as ChatVaultException).reason)
        assertTrue(wrap.contentEquals(stored(first.id).keyWrap))
        assertTrue(vault.summaries.value.isOpen(second))
    }

    @Test fun aPassphraseChangeThatFailsToStoreLeavesPendingUnlocksValid() = runTest {
        val vault = vault()
        val chat = vault.saveChat(Relock.FIVE_MINUTES)
        val other = TestAuth()
        val answer = CompletableDeferred<Unit>().also { other.gate = it }
        val unlock = async { runCatching { vault.unlock(chat.id, other) } }
        runCurrent()
        records.writeFailure = IllegalStateException("database or disk is full")
        expect(Reason.IO) { vault.setPassphrase(chat.id, chat.session, "secret".toCharArray(), auth) }
        answer.complete(Unit)
        assertEquals(transcript, unlock.await().getOrThrow().transcript)
    }

    @Test fun aPassphraseChangeFromAWindowSupersededBeforeARelockDoesNotCommit() = runTest {
        val vault = vault()
        val first = vault.saveChat(Relock.IMMEDIATE)
        val wrap = stored(first.id).keyWrap
        val confirming = CompletableDeferred<Unit>().also { auth.gate = it }
        val change = async { runCatching { vault.setPassphrase(first.id, first.session, "secret".toCharArray(), auth) } }
        runCurrent()
        // Another window unlocks the chat, then the app stops and the chat relocks, all before the first one confirms.
        vault.unlock(first.id, TestAuth())
        vault.onBackground(testScheduler.currentTime)
        assertEquals(setOf(first.id), vault.locked())
        confirming.complete(Unit)
        assertEquals(Reason.LOCKED, (change.await().exceptionOrNull() as ChatVaultException).reason)
        assertTrue(wrap.contentEquals(stored(first.id).keyWrap))
    }
}
