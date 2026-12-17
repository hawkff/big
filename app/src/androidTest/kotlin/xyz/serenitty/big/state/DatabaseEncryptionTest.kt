package xyz.serenitty.big.state

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseEncryptionTest {
    private class Interrupted : RuntimeException()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "sign-encryption-${UUID.randomUUID()}.db"
    private val file get() = context.getDatabasePath(name)
    private val staged get() = File(file.path + "-encrypting")
    private val body = "a".repeat(SIGN_CHUNK_CHARS - 1) + "😀\n" + "b".repeat(2 * 1024 * 1024)
    // What the unencrypted version stored for Nord: it left out wallpaper accents, which were on by default then.
    private val storedSettings = """{"palette":"NORD"}"""
    private val settings = SignPreferences(palette = Palette.NORD, wallpaperAccent = true)

    @Before
    fun loadSqlCipher() = System.loadLibrary("sqlcipher")

    @After
    fun removeDatabases() {
        context.deleteDatabase(name)
        SQLiteDatabase.deleteDatabase(staged)
    }

    @Test
    fun encryptsAVersionTwoFileWithAnUncheckpointedWalAndAStaleStagedCopy() = runBlocking<Unit> {
        writeVersionTwoFixture()
        assertTrue(File(file.path + "-wal").length() > 0)
        staged.writeBytes(byteArrayOf(1, 2, 3))

        val migrationStart = SystemClock.elapsedRealtime()
        openAndCheckFixture()
        val migrationMillis = SystemClock.elapsedRealtime() - migrationStart
        assertEncrypted()

        val reopenStart = SystemClock.elapsedRealtime()
        buildSignDatabase(context, name).use { it.signDao().load() }
        val reopenMillis = SystemClock.elapsedRealtime() - reopenStart
        Log.i("DatabaseEncryptionTest", "migration and first load ${migrationMillis}ms, key and encrypted reopen ${reopenMillis}ms")
    }

    @Test
    fun resumesAfterAnInterruptionAtEveryStep() = runBlocking {
        for (step in EncryptionStep.entries) {
            writeVersionTwoFixture()
            val failure = runCatching {
                encryptPlaintextDatabase(file, signDatabaseKey(context)) { if (it == step) throw Interrupted() }
            }.exceptionOrNull()
            assertTrue("$step", failure is Interrupted)
            assertEquals("$step", step < EncryptionStep.SWAPPED, file.isPlaintext())

            openAndCheckFixture()
            assertEncrypted()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun rerunningOnAnEncryptedFileChangesNothing() = runBlocking {
        writeVersionTwoFixture()
        openAndCheckFixture()
        val encrypted = file.readBytes()
        staged.writeBytes(byteArrayOf(1, 2, 3))

        encryptPlaintextDatabase(file, signDatabaseKey(context))
        assertArrayEquals(encrypted, file.readBytes())
        assertFalse(staged.exists())
        openAndCheckFixture()
    }

    @Test
    fun aWrongKeyFailsWithoutTouchingTheFile() = runBlocking {
        writeVersionTwoFixture()
        openAndCheckFixture()
        val encrypted = file.readBytes()
        val wrongKey = "x'${"00".repeat(32)}'".encodeToByteArray()
        val failure = runCatching {
            net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.path, wrongKey, null, 0, null, null).use { it.version }
        }.exceptionOrNull()
        assertTrue(failure is android.database.sqlite.SQLiteException)
        assertArrayEquals(encrypted, file.readBytes())
    }

    private suspend fun openAndCheckFixture() = buildSignDatabase(context, name).use { database ->
        val store = database.signDao()
        val recents = listOf(RecentItem(8, body.take(RECENT_PREVIEW_CHARS)), RecentItem(11, "old"))
        val library = SignLibrary(recents, settings, listOf(RecentItem(3, "favorite")), listOf(DeckInfo(5, "Deck", 2)), 7)
        assertEquals(SignSnapshot(body, library), store.load())
        assertEquals(body, store.recentText(8))
        assertEquals("favorite", store.favoriteText(3))
        assertEquals(SignDeck("Deck", listOf("one", body)), store.deck(5))
        // AUTOINCREMENT counters survive, so deleted IDs are never reused.
        val sequence = database.openHelper.readableDatabase.query("SELECT seq FROM sqlite_sequence WHERE name = 'sign_recents'")
            .use { it.moveToFirst(); it.getLong(0) }
        assertEquals(12L, sequence)
        val chats = database.chatDao()
        assertTrue(chats.insert(1, 1, byteArrayOf(1), byteArrayOf(2)))
        chats.delete(1)
    }

    private fun assertEncrypted() {
        assertFalse(file.isPlaintext())
        assertFalse(staged.exists())
        assertFalse(File(staged.path + "-journal").exists())
    }

    private fun File.isPlaintext() = readBytes().copyOf(16).contentEquals("SQLite format 3\u0000".encodeToByteArray())

    private inline fun <T> SignDatabase.use(block: (SignDatabase) -> T): T = try {
        block(this)
    } finally {
        close()
    }

    /** A plaintext version 2 file as Room left it, with every committed row still in its WAL. */
    private fun writeVersionTwoFixture() {
        file.parentFile?.mkdirs()
        val source = File(file.path + "-fixture")
        SQLiteDatabase.openOrCreateDatabase(source, null).use { v2 ->
            v2.enableWriteAheadLogging()
            v2.beginTransaction()
            // Inside the transaction, so it applies to the connection that writes.
            v2.rawQuery("PRAGMA wal_autocheckpoint = 0", null).use { it.moveToFirst() }
            for (sql in VERSION_TWO_SCHEMA) v2.execSQL(sql)
            val parts = body.chunked(SIGN_CHUNK_CHARS).map(::rawUtf16)
            val hash = MessageDigest.getInstance("SHA-256").apply { parts.forEach { update(it) } }.digest()
            v2.execSQL("INSERT INTO sign_recents VALUES (8, ?, ?, 20)", arrayOf(body.take(RECENT_PREVIEW_CHARS), hash))
            v2.execSQL("INSERT INTO sign_recents VALUES (11, 'old', ?, 10)", arrayOf(sha256(rawUtf16("old"))))
            v2.execSQL("INSERT INTO recent_chunks VALUES (11, 0, ?)", arrayOf(rawUtf16("old")))
            // A deleted recent leaves its ID behind in sqlite_sequence.
            v2.execSQL("INSERT INTO sign_recents VALUES (12, 'gone', ?, 30)", arrayOf(sha256(rawUtf16("gone"))))
            v2.execSQL("DELETE FROM sign_recents WHERE id = 12")
            v2.execSQL("INSERT INTO sign_favorites VALUES (3, 'favorite', ?)", arrayOf(sha256(rawUtf16("favorite"))))
            v2.execSQL("INSERT INTO favorite_chunks VALUES (3, 0, ?)", arrayOf(rawUtf16("favorite")))
            v2.execSQL("INSERT INTO sign_decks VALUES (5, 'Deck', 2)")
            v2.execSQL("INSERT INTO deck_chunks VALUES (5, 0, 0, ?)", arrayOf(rawUtf16("one")))
            for ((i, bytes) in parts.withIndex()) {
                v2.execSQL("INSERT INTO current_chunks VALUES (?, ?)", arrayOf(i, bytes))
                v2.execSQL("INSERT INTO recent_chunks VALUES (8, ?, ?)", arrayOf(i, bytes))
                v2.execSQL("INSERT INTO deck_chunks VALUES (5, 1, ?, ?)", arrayOf(i, bytes))
            }
            v2.execSQL("INSERT INTO sign_settings VALUES (1, ?, 7, 2)", arrayOf(storedSettings))
            v2.version = 2
            v2.setTransactionSuccessful()
            v2.endTransaction()
            source.copyTo(file, overwrite = true)
            File(source.path + "-wal").copyTo(File(file.path + "-wal"), overwrite = true)
        }
        SQLiteDatabase.deleteDatabase(source)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun rawUtf16(text: String): ByteArray = ByteBuffer.allocate(text.length * Char.SIZE_BYTES).apply {
        asCharBuffer().put(text)
    }.array()

    private companion object {
        val VERSION_TWO_SCHEMA = listOf(
            "CREATE TABLE `current_chunks` (`part` INTEGER NOT NULL, `body` BLOB NOT NULL, PRIMARY KEY(`part`))",
            "CREATE TABLE `sign_recents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `preview` TEXT NOT NULL, `digest` BLOB NOT NULL, `recency` INTEGER NOT NULL)",
            "CREATE INDEX `index_sign_recents_digest` ON `sign_recents` (`digest`)",
            "CREATE INDEX `index_sign_recents_recency` ON `sign_recents` (`recency`)",
            "CREATE TABLE `recent_chunks` (`recentId` INTEGER NOT NULL, `part` INTEGER NOT NULL, `body` BLOB NOT NULL, PRIMARY KEY(`recentId`, `part`), FOREIGN KEY(`recentId`) REFERENCES `sign_recents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE `sign_settings` (`id` INTEGER NOT NULL, `json` TEXT NOT NULL, `revision` INTEGER NOT NULL, `widgetRevision` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE `sign_favorites` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `preview` TEXT NOT NULL, `digest` BLOB NOT NULL)",
            "CREATE INDEX `index_sign_favorites_digest` ON `sign_favorites` (`digest`)",
            "CREATE TABLE `favorite_chunks` (`favoriteId` INTEGER NOT NULL, `part` INTEGER NOT NULL, `body` BLOB NOT NULL, PRIMARY KEY(`favoriteId`, `part`), FOREIGN KEY(`favoriteId`) REFERENCES `sign_favorites`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE `sign_decks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `count` INTEGER NOT NULL)",
            "CREATE TABLE `deck_chunks` (`deckId` INTEGER NOT NULL, `slide` INTEGER NOT NULL, `part` INTEGER NOT NULL, `body` BLOB NOT NULL, PRIMARY KEY(`deckId`, `slide`, `part`), FOREIGN KEY(`deckId`) REFERENCES `sign_decks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'a314061913d6e084e6a2da87e1e0716b')",
        )
    }
}
