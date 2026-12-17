package xyz.serenitty.big.state

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import xyz.serenitty.big.backup.BackupCodec
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_MAX_BYTES
import xyz.serenitty.big.contract.BACKUP_MAX_ITEMS
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.contract.WidgetSign
import java.io.BufferedWriter
import java.io.IOException
import java.io.StringWriter
import java.io.Writer
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignDatabaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "sign-test-${UUID.randomUUID()}.db"
    private lateinit var database: SignDatabase

    @Before
    fun openDatabase() {
        database = open()
    }

    @After
    fun removeDatabase() {
        database.close()
        context.deleteDatabase(name)
    }

    @Test
    fun reopeningKeepsTheDraftAndExactMru() = runBlocking {
        val store = database.signDao()
        assertEquals(SignSnapshot("big", SignLibrary()), store.load())

        val multiline = " sign\nline "
        val first = store.recordRecent(multiline).value.single()
        val upper = store.recordRecent("B").value.first()
        assertEquals(listOf(first, upper), store.recordRecent(multiline).value)
        val lower = store.recordRecent("b").value.first()
        val spaced = store.recordRecent("B ").value.first()
        store.saveDraft(" \n")

        database.close()
        database = open()
        val reopened = database.signDao()
        val history = listOf(spaced, lower, first, upper)
        assertEquals(SignSnapshot(" \n", SignLibrary(history, revision = 6)), reopened.load())
        reopened.saveDraft("")
        assertEquals(SignSnapshot("", SignLibrary(history, revision = 7)), reopened.load())
    }

    @Test
    fun reopensAndSelectsALargeSignWithEmojiAcrossAChunkSeam() = runBlocking {
        val body = "a".repeat(SIGN_CHUNK_CHARS - 1) + "😀\n" + "b".repeat(2 * 1024 * 1024)
        val draft = "$body\nnew draft"
        val store = database.signDao()
        val large = store.recordRecent(body).value.single()
        assertEquals("a".repeat(RECENT_PREVIEW_CHARS), large.preview)
        val other = store.recordRecent(large.preview + " different body").value.first()
        assertTrue(other.id != large.id)
        assertEquals(large.preview, other.preview)
        store.saveDraft(draft)

        database.close()
        database = open()
        val reopened = database.signDao()
        assertEquals(SignSnapshot(draft, SignLibrary(listOf(other, large), revision = 3)), reopened.load())
        val selected = reopened.selectRecent(large.id)
        assertEquals(SignSnapshot(body, SignLibrary(listOf(large, other), revision = 4)), selected)
        assertEquals(selected, reopened.load())
    }

    @Test
    fun failedRecentInsertRollsBackTheCurrentText() = runBlocking {
        val store = database.signDao()
        val earlier = store.recordRecent("earlier").value.single()
        store.saveDraft("draft")
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase.execSQL(
                """
                CREATE TRIGGER reject_recent BEFORE INSERT ON recent_chunks
                BEGIN
                    SELECT RAISE(ABORT, 'reject recent');
                END
                """.trimIndent(),
            )
        }

        val failure = runCatching { store.recordRecent("rejected") }.exceptionOrNull()
        assertTrue(failure is SQLiteConstraintException)
        assertEquals(SignSnapshot("draft", SignLibrary(listOf(earlier), revision = 2)), store.load())
    }

    @Test
    fun editingTheTailOfALongSignLeavesEarlierChunksUntouched() = runBlocking {
        val store = database.signDao()
        val head = "a".repeat(SIGN_CHUNK_CHARS)
        store.saveDraft(head + "tail" + "b".repeat(SIGN_CHUNK_CHARS))
        withContext(Dispatchers.IO) {
            val db = database.openHelper.writableDatabase
            db.execSQL("CREATE TRIGGER keep_head_insert BEFORE INSERT ON current_chunks WHEN NEW.part = 0 BEGIN SELECT RAISE(ABORT, 'head rewritten'); END")
            db.execSQL("CREATE TRIGGER keep_head_delete BEFORE DELETE ON current_chunks WHEN OLD.part = 0 BEGIN SELECT RAISE(ABORT, 'head removed'); END")
        }
        store.saveDraft("$head new tail")
        assertEquals("$head new tail", store.load().text)
        store.saveDraft(head)
        assertEquals(head, store.load().text)
        assertTrue(runCatching { store.saveDraft("changed head") }.exceptionOrNull() is SQLiteConstraintException)
        assertEquals(head, store.load().text)
    }

    @Test
    fun restoresAnOriginalVersionOneFileAtExactlyTheByteLimit() = runBlocking {
        val prefix = """{"format":"big-sign","version":1,"settings":{},"content":{"current":""""
        val suffix = """","recents":[],"favorites":[],"decks":[]}}"""
        val length = BACKUP_MAX_BYTES - prefix.length - suffix.length
        val file = (prefix + "x".repeat(length) + suffix).encodeToByteArray()
        assertEquals(BACKUP_MAX_BYTES, file.size)
        val store = database.signDao()
        store.restoreBackup(BackupCodec.decode(file.inputStream()), 0)
        val restored = store.load().text
        assertEquals(length, restored.length)
        assertTrue(restored.all { it == 'x' })
    }

    @Test
    fun exportsExactlyTheByteLimitCountingTheWrittenFile() = runBlocking {
        val store = database.signDao()
        val settings = SignPreferences(flashNoticeSeen = true)
        store.setPreferences(settings)
        val empty = BackupContent("", emptyList(), emptyList(), emptyList())
        val length = BACKUP_MAX_BYTES - BackupCodec.encode(backup(settings, empty)).size
        store.saveDraft("y".repeat(length))
        assertEquals(BACKUP_MAX_BYTES, BackupCodec.encode(store.exportBackup(true)).size)
        store.saveDraft("y".repeat(length + 1))
        assertTrue(runCatching { store.exportBackup(true) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun restoreKeepsTheLocalFlashNoticeAcknowledgment() = runBlocking {
        val store = database.signDao()
        val revision = store.setPreferences(SignPreferences(flashNoticeSeen = true))
        store.restoreBackup(backup(SignPreferences(shakeToFlash = true, maxBrightness = false)), revision)
        val restored = SignPreferences(shakeToFlash = true, maxBrightness = false, flashNoticeSeen = true)
        assertEquals(restored, store.load().library.settings)
        assertEquals(restored, store.exportBackup(false).settings)
    }

    @Test
    fun migratesVersionOneWithoutChangingLargeBodiesIdsOrOrder() = runBlocking {
        val body = largeBody()
        database.close()
        withContext(Dispatchers.IO) {
            context.getDatabasePath(name).parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { v1 ->
                v1.execSQL("CREATE TABLE current_chunks (part INTEGER NOT NULL, body BLOB NOT NULL, PRIMARY KEY(part))")
                v1.execSQL("CREATE TABLE sign_recents (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, preview TEXT NOT NULL, digest BLOB NOT NULL, recency INTEGER NOT NULL)")
                v1.execSQL("CREATE INDEX index_sign_recents_digest ON sign_recents (digest)")
                v1.execSQL("CREATE INDEX index_sign_recents_recency ON sign_recents (recency)")
                v1.execSQL("CREATE TABLE recent_chunks (recentId INTEGER NOT NULL, part INTEGER NOT NULL, body BLOB NOT NULL, PRIMARY KEY(recentId, part), FOREIGN KEY(recentId) REFERENCES sign_recents(id) ON DELETE CASCADE)")
                v1.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                v1.execSQL("INSERT INTO room_master_table VALUES (42, '8fdd7240258cd2e3f3aaba5a5a5201f8')")
                val parts = body.chunked(SIGN_CHUNK_CHARS).map(::rawUtf16)
                val hash = MessageDigest.getInstance("SHA-256").apply { parts.forEach { update(it) } }.digest()
                v1.execSQL("INSERT INTO sign_recents VALUES (8, ?, ?, 20)", arrayOf(body.take(RECENT_PREVIEW_CHARS), hash))
                v1.execSQL("INSERT INTO sign_recents VALUES (11, ?, ?, 10)", arrayOf("old", MessageDigest.getInstance("SHA-256").digest(rawUtf16("old"))))
                v1.execSQL("INSERT INTO recent_chunks VALUES (11, 0, ?)", arrayOf(rawUtf16("old")))
                for ((i, bytes) in parts.withIndex()) {
                    v1.execSQL("INSERT INTO current_chunks VALUES (?, ?)", arrayOf(i, bytes))
                    v1.execSQL("INSERT INTO recent_chunks VALUES (8, ?, ?)", arrayOf(i, bytes))
                }
                v1.version = 1
            }
        }

        database = open()
        val store = database.signDao()
        val expected = listOf(RecentItem(8, body.take(RECENT_PREVIEW_CHARS)), RecentItem(11, "old"))
        assertEquals(SignSnapshot(body, SignLibrary(expected)), store.load())
        assertEquals(body, store.recentText(8))
        assertEquals(expected, store.recordRecent(body).value)
        assertEquals(1L, store.load().library.revision)
    }

    @Test
    fun storesFullFavoritesAndReorderedDuplicateSlidesIndependentlyOfRecents() = runBlocking {
        val body = largeBody()
        val store = database.signDao()
        val recentId = store.recordRecent(body).value.single().id
        val favorite = store.pin(body).value.single()
        assertEquals(favorite, store.pin(body).value.single())
        val first = store.saveDeck(null, SignDeck("repeats", listOf(body, "end", body))).value.single()
        val reordered = SignDeck("repeats", listOf("end", body, body))
        store.saveDeck(first.id, reordered)
        val deleted = store.deleteRecents(setOf(recentId))
        assertTrue(deleted.value.removedCurrent)
        assertEquals(body, store.load().text)
        store.clearSignAndRecents()

        database.close()
        database = open()
        val reopened = database.signDao()
        val snapshot = reopened.load()
        assertEquals("", snapshot.text)
        assertTrue(snapshot.library.recents.isEmpty())
        assertEquals(listOf(favorite), snapshot.library.favorites)
        assertEquals(listOf(first), snapshot.library.decks)
        assertEquals(body, reopened.favoriteText(favorite.id))
        assertEquals(reordered, reopened.deck(first.id))
        assertTrue(reopened.unpin(favorite.id).value.isEmpty())
        assertTrue(reopened.deleteDeck(first.id).value.isEmpty())
    }

    @Test
    fun searchesBeyondPreviewsUsingTheLocaleAndSharesEveryBodyInStoredOrder() = runBlocking {
        val store = database.signDao()
        val first = "a".repeat(RECENT_PREVIEW_CHARS) + " IŞIK\n"
        val second = " link\nışık "
        val older = store.recordRecent(first).value.single().id
        val newer = store.recordRecent(second).value.first().id
        val other = store.recordRecent("isik").value.first().id
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(listOf(newer, older), store.searchRecents("ışık"))
            assertEquals(listOf(other, newer, older), store.searchRecents(""))
            val destination = StringWriter()
            store.writeHistory(destination)
            assertEquals("isik\n$second\n$first", destination.toString())
            val closed = BufferedWriter(StringWriter()).apply { close() }
            assertTrue(runCatching { store.writeHistory(closed) }.exceptionOrNull() is IOException)
            store.deleteRecents(setOf(newer))
            assertEquals(listOf(older), store.searchRecents("IŞIK"))
            assertEquals(first, store.recentText(older))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun writesLargePagedHistoryInBoundedMruChunksWithAnExactUtf8Digest() = runBlocking {
        val store = database.signDao()
        val older = largeBody()
        val newer = "é".repeat(SIGN_CHUNK_CHARS - 1) + "🚀\n" + "x".repeat(2 * 1024 * 1024)
        val shortSigns = List(64) { " sign $it " }
        val actual = MessageDigest.getInstance("SHA-256")
        var byteCount = 0L
        val writer = object : Writer() {
            override fun write(cbuf: CharArray, off: Int, len: Int) {
                assertTrue("A write must fit one chunk plus a carried surrogate", len <= SIGN_CHUNK_CHARS + 1)
                // Encoding each write independently catches a pair split at a stored chunk seam.
                val bytes = String(cbuf, off, len).toByteArray(Charsets.UTF_8)
                actual.update(bytes)
                byteCount += bytes.size
            }
            override fun flush(): Unit = error("The caller owns flushing")
            override fun close(): Unit = error("The caller owns closing")
        }
        store.writeHistory(writer)
        assertEquals(0L, byteCount)
        store.recordRecent(older)
        shortSigns.forEach { store.recordRecent(it) }
        store.recordRecent(newer)
        store.recordRecent(older)
        store.writeHistory(writer)

        val expected = MessageDigest.getInstance("SHA-256")
        var expectedBytes = 0L
        (listOf(older, newer) + shortSigns.asReversed()).forEachIndexed { index, text ->
            if (index != 0) {
                expected.update('\n'.code.toByte())
                expectedBytes++
            }
            val bytes = text.toByteArray(Charsets.UTF_8)
            expected.update(bytes)
            expectedBytes += bytes.size
        }
        assertEquals(expectedBytes, byteCount)
        assertArrayEquals(expected.digest(), actual.digest())
    }

    @Test
    fun largeRestoreRollsBackAllContentAndSettingsOnAFailedWrite() = runBlocking {
        val store = database.signDao()
        val body = largeBody()
        val settings = SignPreferences(palette = Palette.NORD)
        val original = BackupContent(body, listOf(body, "recent"), listOf("favorite"), listOf(SignDeck("Before", listOf(body))))
        store.restoreBackup(backup(settings, original), 0)
        val prior = store.load()
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase.execSQL("""
                CREATE TRIGGER reject_deck BEFORE INSERT ON deck_chunks
                WHEN NEW.part = 4
                BEGIN SELECT RAISE(ABORT, 'reject deck'); END
            """.trimIndent())
        }
        val next = BackupContent("next current", listOf("next recent"), listOf("next favorite"), listOf(SignDeck("After", listOf(body))))
        val failed = runCatching { store.restoreBackup(backup(SignPreferences(), next), prior.library.revision) }
        assertTrue(failed.exceptionOrNull() is SQLiteConstraintException)
        assertEquals(prior, store.load())
        assertEquals(backup(settings, original), store.exportBackup(includeContent = true))
        assertEquals(WidgetSign(WIDGET_LONG_SIGN_HINT, settings), store.readWidget())
    }

    @Test
    fun settingsOnlyRetainsContentStaleRevisionDoesNotReplaceItAndEmptyContentClearsIt() = runBlocking {
        val store = database.signDao()
        val content = BackupContent(" \nsign ", listOf("Recent", "recent"), listOf("Pinned"), listOf(SignDeck("Deck", listOf("slide", "slide"))))
        val loaded = store.restoreBackup(backup(SignPreferences(), content), 0)
        val settings = SignPreferences(paper = 0xff221133.toInt())
        val updated = store.restoreBackup(backup(settings), loaded.revision)
        assertEquals(loaded.copy(settings = settings, revision = loaded.revision + 1), updated)
        assertEquals(backup(settings, content), store.exportBackup(true))
        val empty = BackupContent("", emptyList(), emptyList(), emptyList())
        val stale = runCatching { store.restoreBackup(backup(SignPreferences(), empty), loaded.revision) }
        assertTrue(stale.exceptionOrNull() is IllegalStateException)
        assertEquals(backup(settings, content), store.exportBackup(true))
        assertEquals(WidgetSign("sign", settings), store.readWidget())
        store.restoreBackup(backup(settings, empty), updated.revision)
        assertEquals(backup(settings, empty), store.exportBackup(true))
        assertEquals(WidgetSign("big", settings), store.readWidget())
        val whitespace = " ".repeat(SIGN_CHUNK_CHARS * 2)
        store.saveDraft(whitespace)
        assertEquals(WidgetSign("big", settings), store.readWidget())
        store.saveDraft("${whitespace}visible${whitespace}")
        assertEquals(WidgetSign("visible", settings), store.readWidget())
    }

    @Test
    fun exportsSettingsWhenContentExceedsAggregateItemsOrEncodedBytes() = runBlocking {
        val store = database.signDao()
        val deck = store.saveDeck(null, SignDeck("Many slides", List(BACKUP_MAX_ITEMS) { "slide" })).value.single()
        assertTrue(runCatching { store.exportBackup(true) }.exceptionOrNull() is IllegalArgumentException)
        assertNull(store.exportBackup(false).content)
        store.deleteDeck(deck.id)

        val escaped = "\u0001".repeat(BACKUP_MAX_BYTES / 6 + 1)
        store.saveDraft(escaped)
        assertTrue(runCatching { store.exportBackup(true) }.exceptionOrNull() is IllegalArgumentException)
        assertNull(store.exportBackup(false).content)
        assertEquals(escaped, store.load().text)
    }

    @Test
    fun widgetRevisionChangesAfterCurrentAndAppearanceCommitsButNotPinsOrUnrelatedPreferences() = runBlocking {
        val store = database.signDao()
        val updates = Channel<Long>(Channel.UNLIMITED)
        val observing = launch {
            store.observeWidgetRevision().map { it ?: 0L }.distinctUntilChanged().collect { updates.send(it) }
        }
        try {
            assertEquals(0L, withTimeout(5_000) { updates.receive() })
            store.pin("pin only")
            val settings = SignPreferences(palette = Palette.AYU)
            store.setPreferences(settings)
            store.saveDraft(" committed \n")
            assertEquals(1L, withTimeout(5_000) { updates.receive() })
            assertEquals(WidgetSign("committed", settings), store.readWidget())
            assertFalse(updates.tryReceive().isSuccess)

            val newSettings = settings.copy(font = "serif")
            store.setPreferences(newSettings)
            assertEquals(2L, withTimeout(5_000) { updates.receive() })
            assertEquals(WidgetSign("committed", newSettings), store.readWidget())
        } finally {
            observing.cancel()
        }
    }

    private fun largeBody(): String = "a".repeat(SIGN_CHUNK_CHARS - 1) + "😀\n" + "b".repeat(2 * 1024 * 1024)

    private fun rawUtf16(text: String): ByteArray = ByteBuffer.allocate(text.length * Char.SIZE_BYTES).apply {
        asCharBuffer().put(text)
    }.array()

    private fun backup(settings: SignPreferences, content: BackupContent? = null) =
        SignBackup(BACKUP_FORMAT, BACKUP_VERSION, settings, content)

    private fun open(): SignDatabase = buildSignDatabase(context, name)
}
