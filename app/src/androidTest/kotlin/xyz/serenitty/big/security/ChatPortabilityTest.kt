package xyz.serenitty.big.security

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatRecords
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.state.chatRecords
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Cipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Portable files and imports through the real vault and database, with the screen-lock keys in software. */
class ChatPortabilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(Dispatchers.Default)
    private val records = chatRecords(context)
    private val device = SoftwareDeviceKeys()
    private val vault = EncryptedChatVault(scope, records, device, context::getContentResolver)
    private val file = File(context.cacheDir, "chat-portability-test")
    private val ours = mutableSetOf<Long>()
    private val transcript = ChatTranscript(
        "Gate 4", emptyMap(), emptyMap(), listOf(ChatMessage(1, ChatSide.A, "Boarding now", 1)), 1f,
    )
    private val auth = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?) = cipher
        override suspend fun passphrase() = PASSPHRASE.toCharArray()
    }

    @After fun cleanUp() {
        runBlocking { ours.forEach { vault.delete(it) } }
        file.delete()
        scope.cancel()
    }

    private suspend fun exportedChat(): Long {
        val chat = vault.create(transcript, ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.FIVE_MINUTES), auth)
        ours += chat.id
        vault.setPassphrase(chat.id, chat.session, PASSPHRASE.toCharArray(), auth)
        file.delete()
        file.createNewFile()
        vault.export(chat.id, Uri.fromFile(file), auth)
        return chat.id
    }

    /** The chat key behind a passphrase record, opened the way the vault opens it. */
    private suspend fun recordKey(id: Long): ByteArray {
        val wrap = records.read(id)!!.keyWrap
        val revision = ByteBuffer.wrap(wrap, 1, Long.SIZE_BYTES).long
        val inner = device.unwrap(wrap.copyOfRange(1 + Long.SIZE_BYTES, wrap.size), keyWrapAd(wrap[0], id, revision), auth)
        return openPassphraseWrap(inner, PASSPHRASE.toCharArray())
    }

    @Test fun anExportCarriesItsOwnKeyAndEachImportGetsAnother() = runBlocking {
        val original = exportedChat()
        val exported = decodePortable(file.readBytes(), PASSPHRASE.toCharArray())
        try {
            openChat(exported.key, original, records.read(original)!!.ciphertext)
            fail("The file's key opened the stored chat")
        } catch (e: ChatVaultException) {
            assertEquals(Reason.CORRUPT, e.reason)
        }
        val first = vault.import(Uri.fromFile(file), auth).also { ours += it }
        val second = vault.import(Uri.fromFile(file), auth).also { ours += it }
        val keys = listOf(recordKey(original), recordKey(first), recordKey(second), exported.key)
        assertEquals(keys.size, keys.map { it.toList() }.toSet().size)
        assertEquals(transcript, vault.unlock(second, auth).transcript)
    }

    @Test fun anImportCancelledAfterItsWriteKeepsTheChatAndItsKey() = runBlocking {
        exportedChat()
        val before = records.metadata.first().map { it.id }.toSet()
        val resumed = CompletableDeferred<Unit>()
        val stored = CompletableDeferred<Long>()
        val gated = object : ChatRecords by records {
            override suspend fun insert(id: Long, createdAt: Long, ciphertext: ByteArray, keyWrap: ByteArray) =
                records.insert(id, createdAt, ciphertext, keyWrap).also {
                    // Tracked for cleanup as soon as it is written.
                    if (it) ours += id
                    stored.complete(id)
                    resumed.await()
                }
        }
        val importing = EncryptedChatVault(scope, gated, device, context::getContentResolver)
        val job = scope.async { importing.import(Uri.fromFile(file), auth) }
        val id = try {
            withTimeout(10_000) { stored.await() }.also { job.cancel() }
        } finally {
            // Released whatever happens, so the import never stays suspended past the test.
            job.cancel()
            resumed.complete(Unit)
            job.join()
        }
        assertTrue(id !in before)
        // A vault started afterwards keeps the imported chat's device key and opens it.
        val reader = EncryptedChatVault(scope, records, device, context::getContentResolver)
        assertEquals(transcript, reader.unlock(id, auth).transcript)
        assertFalse(reader.summaries.value.single { it.id == id }.locked)
    }

    @Test fun anExportFinishingDuringAPassphraseChangeWaitsForItAndFails() = runBlocking {
        val memory = MemoryChatRecords()
        val vault = EncryptedChatVault(scope, memory, SoftwareDeviceKeys(), context::getContentResolver)
        val chat = vault.create(transcript, ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.FIVE_MINUTES), auth)
        vault.setPassphrase(chat.id, chat.session, PASSPHRASE.toCharArray(), auth)
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        val exporting = object : ChatAuthenticator {
            override suspend fun confirmDevice(cipher: Cipher?) = cipher
            override suspend fun passphrase(): CharArray {
                asked.complete(Unit)
                answer.await()
                return PASSPHRASE.toCharArray()
            }
        }
        file.delete()
        file.createNewFile()
        val export = scope.async { runCatching { vault.export(chat.id, Uri.fromFile(file), exporting) } }
        withTimeout(10_000) { asked.await() }
        // The change has stored its new wrap and not yet finished when the export's user answers.
        val oldWrap = memory.records.getValue(chat.id).keyWrap
        val finishing = CompletableDeferred<Unit>().also { memory.afterWrite = it }
        val change = scope.async { vault.setPassphrase(chat.id, chat.session, "new pass".toCharArray(), auth) }
        try {
            withTimeout(10_000) { while (memory.records.getValue(chat.id).keyWrap.contentEquals(oldWrap)) delay(20) }
            answer.complete(Unit)
            delay(1_000)
            assertFalse(export.isCompleted)
        } finally {
            answer.complete(Unit)
            finishing.complete(Unit)
        }
        change.await()
        assertEquals(Reason.LOCKED, (export.await().exceptionOrNull() as ChatVaultException).reason)
        assertEquals(0L, file.length())
    }

    private companion object {
        const val PASSPHRASE = "boarding pass"
    }
}
