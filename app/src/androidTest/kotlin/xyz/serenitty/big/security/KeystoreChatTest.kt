package xyz.serenitty.big.security

import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import xyz.serenitty.big.MainActivity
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
import java.io.IOException
import java.io.SyncFailedException
import java.security.KeyStore
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Keystore paths on a real device. The chat test sets a PIN for its run and types it into the system prompt. */
class KeystoreChatTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val scope = CoroutineScope(Dispatchers.Default)
    private var pinSet = false
    private val transcript = ChatTranscript(
        "Gate 4", mapOf(ChatSide.A to "Ann", ChatSide.B to null), emptyMap(),
        listOf(ChatMessage(1, ChatSide.A, "Boarding yet?", 1), ChatMessage(2, ChatSide.B, "Ten minutes", 2)), 1.25f,
    )

    @After fun restoreDevice() {
        if (pinSet) shell("locksettings clear --old $PIN")
        scope.cancel()
    }

    @Test fun theDatabaseKeyIsStableAndNeverReplacedOverAnEncryptedDatabase() {
        val dir = File(context.cacheDir, "database-key-test").apply { deleteRecursively(); mkdirs() }
        val keyFile = File(dir, "database.key")
        val database = File(dir, "test.db")
        val alias = "test-database-key"
        try {
            database.writeBytes("SQLite format 3\u0000".toByteArray() + ByteArray(4080))
            val key = databaseKey(keyFile, alias, listOf(database))
            assertEquals(32, key.size)
            assertArrayEquals(key, databaseKey(keyFile, alias, listOf(database)))

            val sealed = keyFile.readBytes()
            keyFile.writeBytes(sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
            assertThrows(IllegalStateException::class.java) { databaseKey(keyFile, alias, listOf(database)) }
            keyFile.writeBytes(sealed)

            androidKeyStore().deleteEntry(alias)
            assertThrows(IllegalStateException::class.java) { databaseKey(keyFile, alias, listOf(database)) }

            keyFile.delete()
            database.writeBytes(randomBytes(4096))
            assertThrows(IllegalStateException::class.java) { databaseKey(keyFile, alias, listOf(database)) }
            assertTrue(!keyFile.exists())

            database.delete()
            File(dir, "test.db-wal").writeBytes(randomBytes(4096))
            assertEquals(32, databaseKey(keyFile, alias, dir.listFiles()!!.toList()).size)
        } finally {
            dir.deleteRecursively()
            androidKeyStore().deleteEntry(alias)
        }
    }

    @Test fun anEmptyKeyFileLeftByAnEarlyStopIsWrittenAgain() {
        val dir = File(context.cacheDir, "database-key-empty-test").apply { deleteRecursively(); mkdirs() }
        val keyFile = File(dir, "database.key")
        val database = File(dir, "test.db")
        val alias = "test-database-key-empty"
        try {
            // A first write that stopped after creating the file, before writing it, with the database still plaintext.
            keyFile.writeBytes(ByteArray(0))
            File(keyFile.path + ".staged").writeBytes(byteArrayOf(1, 2))
            database.writeBytes("SQLite format 3\u0000".toByteArray() + ByteArray(4080))
            val key = databaseKey(keyFile, alias, listOf(database))
            assertEquals(32, key.size)
            assertArrayEquals(key, databaseKey(keyFile, alias, listOf(database)))
            assertFalse(File(keyFile.path + ".staged").exists())

            // Never a fresh key over a database already encrypted.
            keyFile.writeBytes(ByteArray(0))
            database.writeBytes(randomBytes(4096))
            assertThrows(IllegalStateException::class.java) { databaseKey(keyFile, alias, listOf(database)) }
        } finally {
            dir.deleteRecursively()
            androidKeyStore().deleteEntry(alias)
        }
    }

    @Test fun aNewDatabaseKeyWhoseFileDoesNotSyncIsNeverUsed() {
        val dir = File(context.cacheDir, "database-key-sync-test").apply { deleteRecursively(); mkdirs() }
        val keyFile = File(dir, "database.key")
        val alias = "test-database-key-sync"
        try {
            val unsynced: (java.io.FileDescriptor) -> Unit = { throw SyncFailedException("The disk did not confirm the write") }
            assertThrows(IOException::class.java) { databaseKey(keyFile, alias, emptyList(), unsynced) }
            assertFalse(keyFile.exists())
            val key = databaseKey(keyFile, alias, emptyList())
            assertEquals(32, key.size)
            // A restart that finds the file, as after a stop before its sync on API 26-29, syncs it again before use.
            assertThrows(IOException::class.java) { databaseKey(keyFile, alias, emptyList(), unsynced) }
            assertArrayEquals(key, databaseKey(keyFile, alias, emptyList()))
        } finally {
            dir.deleteRecursively()
            androidKeyStore().deleteEntry(alias)
        }
    }

    @Test fun aNewDatabaseKeyWhoseFileDoesNotLandIsNeverUsed() {
        val dir = File(context.cacheDir, "database-key-landing-test").apply { deleteRecursively(); mkdirs() }
        val keyFile = File(dir, "database.key")
        val alias = "test-database-key-landing"
        try {
            // A non-empty directory where the key file belongs: the final rename fails.
            File(keyFile, "blocker").apply { parentFile!!.mkdirs() }.writeText("x")
            assertThrows(IOException::class.java) { databaseKey(keyFile, alias, emptyList()) }
            assertFalse(File(keyFile.path + ".staged").exists())
        } finally {
            dir.deleteRecursively()
            androidKeyStore().deleteEntry(alias)
        }
    }

    @Test fun theLegacyCredentialScreenClosesWithItsOperationAndARetryStillWorks() {
        assumeTrue("The Keyguard credential screen confirms the device only on API 26-29", Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        assumeFalse("Runs only on a device without a screen lock, which it sets and removes", keyguard.isDeviceSecure)
        shell("locksettings set-pin $PIN")
        pinSet = true
        val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val auth = chatAuthenticator(activity) { PASSPHRASE.toCharArray() }
            runBlocking {
                // The vault's deadline cancels an unanswered confirmation: its screen closes with it.
                val timedOut = scope.async { auth.confirmDevice(null) }
                awaitCredentialScreen(shown = true)
                timedOut.cancel()
                awaitCredentialScreen(shown = false)
                try {
                    timedOut.await()
                    fail("The cancelled confirmation returned")
                } catch (_: CancellationException) {
                }

                // The closed screen's late result belongs to the expired request; a retry still waits for its own.
                val retried = scope.async { auth.confirmDevice(null) }
                awaitCredentialScreen(shown = true)
                assertFalse(retried.isCompleted)
                SystemClock.sleep(1_000)
                shell("input text $PIN")
                shell("input keyevent 66")
                assertEquals(null, withTimeout(15_000) { retried.await() })

                // Dismissing the screen fails only its own confirmation.
                val dismissed = scope.async { runCatching { auth.confirmDevice(null) } }
                awaitCredentialScreen(shown = true)
                dismissCredentialScreen()
                assertEquals(Reason.CANCELLED, (withTimeout(15_000) { dismissed.await() }.exceptionOrNull() as ChatVaultException).reason)
                awaitCredentialScreen(shown = false)
            }
        }
    }

    @Test fun aSecondTasksConfirmationLeavesTheFirstOneToItsOwnOperation() {
        assumeTrue("The Keyguard credential screen confirms the device only on API 26-29", Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        assumeFalse("Runs only on a device without a screen lock, which it sets and removes", keyguard.isDeviceSecure)
        shell("locksettings set-pin $PIN")
        pinSet = true
        val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var first: MainActivity
            scenario.onActivity { first = it }
            runBlocking {
                val firstWaits = scope.async { chatAuthenticator(first) { PASSPHRASE.toCharArray() }.confirmDevice(null) }
                awaitCredentialScreens(1)
                // big opened again in a task of its own, as a share from another app may open it.
                context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
                val second = awaitOtherActivity(first)
                try {
                    val secondWaits = scope.async { chatAuthenticator(second) { PASSPHRASE.toCharArray() }.confirmDevice(null) }
                    awaitCredentialScreens(2)
                    assertFalse(firstWaits.isCompleted)

                    // The first operation times out: only its own screen closes.
                    firstWaits.cancel()
                    awaitCredentialScreens(1)
                    SystemClock.sleep(1_000)
                    shell("input text $PIN")
                    shell("input keyevent 66")
                    assertEquals(null, withTimeout(15_000) { secondWaits.await() })
                    awaitCredentialScreens(0)
                } finally {
                    instrumentation.runOnMainSync { second.finish() }
                }
            }
        }
    }

    /** The resumed MainActivity other than [first], once it exists. */
    private fun awaitOtherActivity(first: MainActivity): MainActivity {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            var other: MainActivity? = null
            instrumentation.runOnMainSync {
                other = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().firstOrNull { it !== first }
            }
            other?.let { return it }
            check(SystemClock.elapsedRealtime() < deadline) { "The second big task did not open" }
            SystemClock.sleep(200)
        }
    }

    /** Waits until exactly [count] system PIN screens are in the activity history, across all tasks. */
    private fun awaitCredentialScreens(count: Int) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val screens = shell("dumpsys activity activities").lineSequence()
                .count { "Hist #" in it && "ConfirmLock" in it }
            if (screens == count) return
            check(SystemClock.elapsedRealtime() < deadline) { "Expected $count PIN screens, found $screens" }
            SystemClock.sleep(200)
        }
    }

    @Test fun overlappingConfirmationsInOneWindowEachGetAnAnswer() {
        assumeTrue("BiometricPrompt confirms the device from API 30", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        assumeFalse("Runs on a device without a screen lock, where each prompt answers at once", keyguard.isDeviceSecure)
        val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val auth = chatAuthenticator(activity) { PASSPHRASE.toCharArray() }
            runBlocking {
                val both = List(2) { scope.async { runCatching { auth.confirmDevice(null) } } }
                for (result in withTimeout(15_000) { both.awaitAll() }) {
                    assertTrue("${result.exceptionOrNull()}", result.exceptionOrNull() is ChatVaultException)
                }
            }
        }
    }

    private fun resumedActivity() = shell("dumpsys activity activities").lineSequence()
        .firstOrNull { "ResumedActivity" in it && "ActivityRecord{" in it }.orEmpty()

    /**
     * Waits until the system's PIN screen is up, or this app is back in front. The Keyguard intent opens a forwarding
     * activity first, which then starts the screen the user answers.
     */
    private fun awaitCredentialScreen(shown: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val resumed = resumedActivity()
            if (if (shown) "ConfirmLock" in resumed else context.packageName in resumed) return
            check(SystemClock.elapsedRealtime() < deadline) { "The credential screen did not ${if (shown) "open" else "close"}: $resumed" }
            SystemClock.sleep(200)
        }
    }

    /** Back, as the user would press it; the first press may only hide the keyboard. */
    private fun dismissCredentialScreen() {
        repeat(2) {
            if ("ConfirmLock" !in resumedActivity()) return
            shell("input keyevent 4")
            SystemClock.sleep(1_000)
        }
    }

    @Test fun savedChatsNeedTheScreenLockAndSurviveExportAndImport() {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        assumeFalse("Runs only on a device without a screen lock, which it sets and removes", keyguard.isDeviceSecure)
        val records = chatRecords(context)
        val vault = EncryptedChatVault(scope, records, KeystoreDeviceKeys(context), context::getContentResolver)
        val options = ChatOptions(blockScreenshots = true, relock = ChatOptions.Relock.IMMEDIATE)
        val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val auth = typingPin(chatAuthenticator(activity) { PASSPHRASE.toCharArray() })
            // Every chat this test stores is deleted even if an assertion fails, before the PIN and scope are restored.
            val created = mutableListOf<Long>()
            try {
                savedChatSteps(vault, records, options, auth, created)
            } finally {
                runBlocking { created.forEach { runCatching { vault.delete(it) } } }
            }
        }
    }

    private fun savedChatSteps(
        vault: EncryptedChatVault,
        records: ChatRecords,
        options: ChatOptions,
        auth: ChatAuthenticator,
        created: MutableList<Long>,
    ) {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        runBlocking {
            expect(Reason.NO_SECURE_LOCK) { vault.create(transcript, options, auth) }
            shell("locksettings set-pin $PIN")
            pinSet = true
            assertTrue(keyguard.isDeviceSecure)

            val chat = vault.create(transcript, options, auth).also { created += it.id }
            vault.lock(chat.id)
            // A cipher handed back without the user's confirmation does not open the key. On API 26-29 a confirmation
            // authorizes the keys for 15 s, so wait for that to pass.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) delay(16_000)
            val unconfirmed = object : ChatAuthenticator {
                override suspend fun confirmDevice(cipher: Cipher?) = cipher
                override suspend fun passphrase() = PASSPHRASE.toCharArray()
            }
            expect(Reason.CANCELLED) { vault.unlock(chat.id, unconfirmed) }

            val reopened = vault.unlock(chat.id, auth)
            assertEquals(transcript, reopened.transcript)
            vault.setPassphrase(reopened.id, reopened.session, PASSPHRASE.toCharArray(), auth)
            vault.lock(chat.id)

            val file = File(context.cacheDir, "chat-export").apply { delete(); createNewFile() }
            vault.export(chat.id, Uri.fromFile(file), auth)
            val imported = vault.import(Uri.fromFile(file), auth).also { created += it }
            file.delete()
            val opened = vault.unlock(imported, auth)
            assertEquals(transcript, opened.transcript)
            assertEquals(options, opened.options)
            assertTrue(opened.hasPassphrase)
            vault.lock(imported)

            // Removing the screen lock invalidates the chat keys; the chats stay listed and deletable.
            shell("locksettings clear --old $PIN")
            pinSet = false
            expect(Reason.KEY_INVALIDATED) { vault.unlock(chat.id, auth) }
            vault.delete(chat.id)
            vault.delete(imported)
            assertNull(records.read(chat.id))
            assertNull(records.read(imported))
        }
    }

    @Test fun argon2idFinishesQuicklyOnTheEmulator() {
        val started = SystemClock.elapsedRealtime()
        openPassphraseWrap(passphraseWrap(randomBytes(CHAT_KEY_BYTES), PASSPHRASE.toCharArray()), PASSPHRASE.toCharArray())
        val millis = (SystemClock.elapsedRealtime() - started) / 2
        println("Argon2id ${ARGON2_COST.memoryKiB} KiB, t=${ARGON2_COST.iterations}: $millis ms per derivation")
        assertTrue("$millis ms", millis < 3_000)
    }

    /** Types the PIN into the system credential prompt until [real] returns. */
    private fun typingPin(real: ChatAuthenticator) = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?): Cipher? = coroutineScope {
            val typing = launch(Dispatchers.IO) {
                while (true) {
                    delay(3_000)
                    shell("input keyevent 67 67 67 67 67 67 67 67")
                    shell("input text $PIN")
                    shell("input keyevent 66")
                    delay(2_000)
                }
            }
            try {
                // A PIN screen that never takes the typed PIN fails the test instead of keeping it, and its cleanup, waiting.
                withTimeout(60_000) { real.confirmDevice(cipher) }
            } finally {
                typing.cancel()
            }
        }

        override suspend fun passphrase() = real.passphrase()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun androidKeyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private inline fun expect(reason: Reason, block: () -> Unit) {
        try {
            block()
        } catch (e: ChatVaultException) {
            assertEquals(reason, e.reason)
            return
        }
        fail("Expected $reason")
    }

    private companion object {
        const val PIN = "1234"
        const val PASSPHRASE = "boarding pass"
    }
}
