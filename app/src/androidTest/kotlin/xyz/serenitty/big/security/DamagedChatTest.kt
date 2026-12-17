package xyz.serenitty.big.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.state.buildSignDatabase
import java.util.UUID
import javax.crypto.Cipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** A chat record that lost its stored parts, in a real database: listed, reported as damaged, and deletable. */
class DamagedChatTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "damaged-chat-test-${UUID.randomUUID()}.db"
    private val database = buildSignDatabase(context, name)
    private val scope = CoroutineScope(Dispatchers.Default)
    private val device = SoftwareDeviceKeys()
    private val auth = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?) = cipher
        override suspend fun passphrase() = CharArray(0)
    }

    @After fun removeDatabase() {
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    /** A vault over the test database, as after a start; it lists the chats once their metadata has loaded. */
    private fun startVault(expected: Int) = runBlocking {
        EncryptedChatVault(scope, database.chatDao(), device, context::getContentResolver).also { vault ->
            withTimeout(10_000) { while (vault.summaries.value.size != expected) delay(20) }
        }
    }

    @Test fun aChatMissingItsStoredPartsIsListedReportedAsDamagedAndDeletable() = runBlocking {
        val first = startVault(expected = 0)
        val transcript = ChatTranscript("Gate 4", emptyMap(), emptyMap(), listOf(ChatMessage(1, ChatSide.A, "Boarding now", 1)), 1f)
        val options = ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE)
        val damaged = first.create(transcript, options, auth).id
        val healthy = first.create(transcript, options, auth).id
        database.openHelper.writableDatabase.execSQL("DELETE FROM chat_chunks WHERE chatId = ?", arrayOf<Any>(damaged))

        val restarted = startVault(expected = 2)
        try {
            restarted.unlock(damaged, auth)
            fail("A chat without its stored parts opened")
        } catch (e: ChatVaultException) {
            assertEquals(Reason.CORRUPT, e.reason)
        }
        assertEquals(transcript, restarted.unlock(healthy, auth).transcript)
        restarted.delete(damaged)
        assertEquals(listOf(healthy), restarted.summaries.value.map { it.id })

        val again = startVault(expected = 1)
        assertEquals(listOf(healthy), again.summaries.value.map { it.id })
        // With every record readable again, the start deletes the damaged chat's leftover device key.
        withTimeout(10_000) { while (device.keys.size != 1) delay(20) }
    }
}
