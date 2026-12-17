package xyz.serenitty.big.platform

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ShortcutManager
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.R
import xyz.serenitty.big.SignApplication
import xyz.serenitty.big.backup.BackupCodec
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatRecords
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.library.libraryHistoryShareIntent
import xyz.serenitty.big.security.EncryptedChatVault
import xyz.serenitty.big.security.SoftwareDeviceKeys
import xyz.serenitty.big.security.randomChatId
import xyz.serenitty.big.state.SignViewModel
import xyz.serenitty.big.state.chatRecords
import xyz.serenitty.big.state.readWidgetSign
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.crypto.Cipher
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/** Chat text stays in the vault: no sign surface, platform surface, backup or log ever carries it. */
@RunWith(AndroidJUnit4::class)
class ChatIsolationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as SignApplication
    private val marker = "chatonly${UUID.randomUUID().toString().replace("-", "")}"
    private val auth = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?) = cipher
        override suspend fun passphrase() = CharArray(0)
    }

    @Test fun aSavedChatReachesNoWidgetShortcutHistoryBackupOrLogAndRestoreKeepsIt() = runBlocking {
        val scope = MainScope()
        val appVault = app.chatVault
        // The real vault over the real encrypted database; only the screen-lock keys are in software.
        val records = chatRecords(app)
        val vault = EncryptedChatVault(scope, records, SoftwareDeviceKeys(), app::getContentResolver).also { app.chatVault = it }
        // The app's own vault and the scope come back whatever fails, so later tests start from the app as it was.
        try {
            isolationChecks(vault, records)
        } finally {
            app.chatVault = appVault
            scope.cancel()
        }
    }

    private suspend fun isolationChecks(vault: EncryptedChatVault, records: ChatRecords) {
        val store = onMain { SignViewModel(app) }
        val original = awaitStore { store.exportBackup(includeContent = true) }
        val transcript = ChatTranscript(
            "Title $marker", mapOf(ChatSide.A to "Name $marker", ChatSide.B to null), emptyMap(),
            listOf(ChatMessage(1, ChatSide.A, "Said $marker", 1L), ChatMessage(2, ChatSide.B, "Reply $marker", 2L)), 1f,
        )
        var chatId: Long? = null
        var recordId: Long? = null
        try {
            val chat = vault.create(transcript, ChatOptions(blockScreenshots = false, relock = ChatOptions.Relock.IMMEDIATE), auth)
            chatId = chat.id
            assertNoChat("stored chat", records.read(chat.id)!!.ciphertext.decodeToString())
            // The storage seam that shares the sign database: a raw record holding chat bytes.
            val ciphertext = marker.encodeToByteArray()
            recordId = randomChatId().also { assertTrue(records.insert(it, 1L, ciphertext, ByteArray(0))) }
            val chats = vault.summaries.value
            val stored = records.metadata.first()

            // A restore with content replaces every sign table; chats must stay exactly as they were.
            val seeded = original.copy(content = BackupContent("Gate 4", listOf("First train"), listOf("Mind the gap"), emptyList()))
            awaitStore { store.restoreBackup(seeded, store.ui.value.revision) }
            assertEquals(chats, vault.summaries.value)
            assertEquals(transcript, vault.unlock(chat.id, auth).transcript)
            assertEquals(stored, records.metadata.first())
            assertArrayEquals(ciphertext, records.read(recordId)?.ciphertext)

            // Widget: its pixels and content description derive only from this sign text and these settings.
            val widget = readWidgetSign(app)
            assertEquals("Gate 4", widgetText(widget.text, app.getString(R.string.platform_widget_sample)))
            assertNoChat("widget", widget.toString())

            assertNoChat("editor and history", store.ui.value.toString())
            val share = libraryHistoryShareIntent(app, store::writeHistory)
            val shared = share.getStringExtra(Intent.EXTRA_TEXT)
                ?: checkNotNull(app.contentResolver.openInputStream(share.clipData!!.getItemAt(0).uri)).use { it.reader().readText() }
            assertTrue(shared.contains("First train"))
            assertNoChat("share-all history", shared)

            val exported = ByteArrayOutputStream().also { BackupCodec.encode(awaitStore { store.exportBackup(includeContent = true) }).writeTo(it) }
            assertTrue(exported.toString(Charsets.UTF_8.name()).contains("Mind the gap"))
            assertNoChat("sign backup", exported.toString(Charsets.UTF_8.name()))

            publishAppShortcuts(app)
            val manager = app.getSystemService(ShortcutManager::class.java)
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (manager.dynamicShortcuts.none { it.id == "new_chat" } && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            val shortcuts = manager.dynamicShortcuts + manager.pinnedShortcuts + manager.manifestShortcuts
            assertTrue(shortcuts.any { it.id == "new_chat" })
            for (shortcut in shortcuts) {
                assertNoChat("shortcut ${shortcut.id}", "${shortcut.shortLabel} ${shortcut.longLabel} ${shortcut.extras} ${shortcut.intent?.toUri(0)}")
            }

            assertNoChat("log", shell("logcat -d --pid=${Process.myPid()}"))
        } finally {
            try {
                chatId?.let { vault.delete(it) }
                recordId?.let { records.delete(it) }
            } finally {
                awaitStore { store.restoreBackup(original, store.ui.value.revision) }
            }
        }
    }

    @Test fun appDataIsExcludedFromCloudBackupAndDeviceTransfer() {
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val excluded = mutableMapOf<String, MutableSet<String>>()
        var section = ""
        app.resources.getXml(R.xml.data_extraction_rules).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG) continue
                when (xml.name) {
                    "cloud-backup", "device-transfer" -> section = xml.name
                    "include" -> error("Nothing may be included in $section")
                    "exclude" -> if (xml.getAttributeValue(null, "path") == ".") {
                        excluded.getOrPut(section) { mutableSetOf() } += xml.getAttributeValue(null, "domain")
                    }
                }
            }
        }
        // Every domain, so the encrypted database, its key wraps and any chat file never leave the device.
        val domains = setOf(
            "root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref",
        )
        assertEquals(mapOf("cloud-backup" to domains, "device-transfer" to domains), excluded)
    }

    private fun assertNoChat(surface: String, content: String) = assertFalse("Chat text reached the $surface", marker in content)

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.reader().readText()
        }

    private fun <T> awaitStore(action: suspend () -> T): T = runBlocking { withTimeout(10_000) { action() } }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
