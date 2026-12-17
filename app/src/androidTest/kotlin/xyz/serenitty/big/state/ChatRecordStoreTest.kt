package xyz.serenitty.big.state

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.CHAT_MAX_ENCODED_BYTES
import xyz.serenitty.big.contract.ChatRecord
import xyz.serenitty.big.contract.ChatRecordInfo
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.contract.WidgetSign
import java.io.StringWriter
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatRecordStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "chat-test-${UUID.randomUUID()}.db"
    private val database = buildSignDatabase(context, name)
    private val chats = database.chatDao()

    @After
    fun removeDatabase() {
        database.close()
        context.deleteDatabase(name)
    }

    @Test
    fun storesLargeRecordsAcrossChunksAndListsMetadataByUpdate() = runBlocking {
        val large = Random.nextBytes(3 * CHAT_CHUNK_BYTES + 7)
        val first = 7L
        val second = 3L
        assertTrue(chats.insert(first, 100, large, byteArrayOf(9, 8)))
        assertTrue(chats.insert(second, 200, byteArrayOf(1), ByteArray(0)))
        assertRecord(ChatRecordInfo(first, 100, 100), large, byteArrayOf(9, 8), chats.read(first))
        assertRecord(ChatRecordInfo(second, 200, 200), byteArrayOf(1), ByteArray(0), chats.read(second))
        assertEquals(listOf(ChatRecordInfo(second, 200, 200), ChatRecordInfo(first, 100, 100)), chats.metadata.first())

        val wrap = Random.nextBytes(CHAT_CHUNK_BYTES + 1)
        assertTrue(chats.replace(first, 300, byteArrayOf(5), wrap))
        assertRecord(ChatRecordInfo(first, 100, 300), byteArrayOf(5), wrap, chats.read(first))
        assertEquals(listOf(ChatRecordInfo(first, 100, 300), ChatRecordInfo(second, 200, 200)), chats.metadata.first())

        chats.delete(first)
        assertNull(chats.read(first))
        assertFalse(chats.replace(first, 400, byteArrayOf(1), byteArrayOf(1)))
        assertEquals(listOf(ChatRecordInfo(second, 200, 200)), chats.metadata.first())
        assertEquals(0L, count("SELECT COUNT(*) FROM chat_chunks WHERE chatId = $first"))
    }

    @Test
    fun insertingATakenIdWritesNothingAndKeepsTheExistingRecord() = runBlocking {
        val existing = Random.nextBytes(2 * CHAT_CHUNK_BYTES + 1)
        assertTrue(chats.insert(42, 1, existing, byteArrayOf(1)))
        assertFalse(chats.insert(42, 2, Random.nextBytes(3 * CHAT_CHUNK_BYTES), byteArrayOf(2, 3)))
        assertRecord(ChatRecordInfo(42, 1, 1), existing, byteArrayOf(1), chats.read(42))
        assertEquals(listOf(ChatRecordInfo(42, 1, 1)), chats.metadata.first())
        assertEquals(3L, count("SELECT COUNT(*) FROM chat_chunks WHERE chatId = 42"))
        for (id in listOf(0L, -1L)) {
            assertTrue(runCatching { chats.insert(id, 3, byteArrayOf(1), byteArrayOf(1)) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(1L, count("SELECT COUNT(*) FROM chat_records"))
    }

    @Test
    fun replaceIsOneTransactionAndOversizedRecordsAreRejected() = runBlocking {
        val id = 1L
        assertTrue(chats.insert(id, 1, byteArrayOf(1, 2), byteArrayOf(3)))
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_chunk BEFORE INSERT ON chat_chunks BEGIN SELECT RAISE(ABORT, 'reject chunk'); END",
            )
        }
        val failed = runCatching { chats.replace(id, 2, byteArrayOf(4), byteArrayOf(5)) }.exceptionOrNull()
        assertTrue(failed is SQLiteConstraintException)
        assertRecord(ChatRecordInfo(id, 1, 1), byteArrayOf(1, 2), byteArrayOf(3), chats.read(id))
        withContext(Dispatchers.IO) { database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_chunk") }

        val oversized = ByteArray(CHAT_MAX_ENCODED_BYTES + 1)
        assertTrue(runCatching { chats.insert(2, 3, oversized, byteArrayOf(1)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { chats.replace(id, 3, byteArrayOf(1), oversized) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(listOf(ChatRecordInfo(id, 1, 1)), chats.metadata.first())
    }

    @Test
    fun signHistoryBackupAndWidgetNeverReadOrClearChats() = runBlocking {
        val store = database.signDao()
        val id = 9L
        assertTrue(chats.insert(id, 1, byteArrayOf(1), byteArrayOf(2)))
        val content = BackupContent("sign", listOf("recent"), listOf("pin"), listOf(SignDeck("Deck", listOf("slide"))))
        val backup = SignBackup(BACKUP_FORMAT, BACKUP_VERSION, SignPreferences(), content)
        store.restoreBackup(backup, 0)
        assertEquals(backup, store.exportBackup(includeContent = true))
        assertEquals(WidgetSign("sign", SignPreferences()), store.readWidget())
        assertEquals("recent", StringWriter().also { store.writeHistory(it) }.toString())
        store.clearSignAndRecents()
        assertRecord(ChatRecordInfo(id, 1, 1), byteArrayOf(1), byteArrayOf(2), chats.read(id))
    }

    private fun assertRecord(info: ChatRecordInfo, ciphertext: ByteArray, keyWrap: ByteArray, record: ChatRecord?) {
        assertEquals(info, record?.info)
        assertArrayEquals(ciphertext, record?.ciphertext)
        assertArrayEquals(keyWrap, record?.keyWrap)
    }

    private suspend fun count(sql: String): Long = withContext(Dispatchers.IO) {
        database.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getLong(0) }
    }
}
