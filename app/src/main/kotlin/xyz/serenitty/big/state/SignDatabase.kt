package xyz.serenitty.big.state

import android.app.Application
import android.content.Context
import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import android.icu.text.SearchIterator
import android.icu.text.StringSearch
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.contract.WidgetSign
import java.io.Writer
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.StringCharacterIterator
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

internal const val SIGN_CHUNK_CHARS = 16 * 1024
internal const val RECENT_PREVIEW_CHARS = 256
private const val WIDGET_MAX_CHARS = 1_024
internal const val WIDGET_LONG_SIGN_HINT = "Open big to read the full sign"

@Entity(tableName = "current_chunks")
internal data class CurrentChunk(@PrimaryKey val part: Int, val body: ByteArray)

@Entity(tableName = "sign_recents", indices = [Index(value = ["digest"]), Index(value = ["recency"])])
internal data class RecentSign(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val preview: String,
    val digest: ByteArray,
    val recency: Long,
)

@Entity(
    tableName = "recent_chunks",
    primaryKeys = ["recentId", "part"],
    foreignKeys = [ForeignKey(
        entity = RecentSign::class,
        parentColumns = ["id"],
        childColumns = ["recentId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class RecentChunk(val recentId: Long, val part: Int, val body: ByteArray)

internal data class HistoryRow(val id: Long, val recency: Long)

@Entity(tableName = "sign_settings")
internal data class StoredSettings(
    @PrimaryKey val id: Int = 1,
    val json: String,
    val revision: Long,
    val widgetRevision: Long,
)

@Entity(tableName = "sign_favorites", indices = [Index(value = ["digest"])])
internal data class FavoriteSign(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val preview: String,
    val digest: ByteArray,
)

@Entity(
    tableName = "favorite_chunks",
    primaryKeys = ["favoriteId", "part"],
    foreignKeys = [ForeignKey(
        entity = FavoriteSign::class,
        parentColumns = ["id"],
        childColumns = ["favoriteId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class FavoriteChunk(val favoriteId: Long, val part: Int, val body: ByteArray)

@Entity(tableName = "sign_decks")
internal data class StoredDeck(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val count: Int)

@Entity(
    tableName = "deck_chunks",
    primaryKeys = ["deckId", "slide", "part"],
    foreignKeys = [ForeignKey(
        entity = StoredDeck::class,
        parentColumns = ["id"],
        childColumns = ["deckId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class DeckChunk(val deckId: Long, val slide: Int, val part: Int, val body: ByteArray)

// The digest narrows deduplication; part-for-part equality also handles a digest collision.
private const val MATCHES_CURRENT = """
    (SELECT COUNT(*) FROM recent_chunks WHERE recentId = recent.id) = (SELECT COUNT(*) FROM current_chunks)
    AND NOT EXISTS (
        SELECT 1 FROM current_chunks AS draft WHERE NOT EXISTS (
            SELECT 1 FROM recent_chunks AS chunk WHERE chunk.recentId = recent.id
            AND chunk.part = draft.part AND chunk.body = draft.body
        )
    )
"""

@Dao
internal abstract class SignDao : SignStore {
    @Query("SELECT body FROM current_chunks ORDER BY part")
    protected abstract suspend fun readCurrent(): List<ByteArray>

    @Query("SELECT id, preview FROM sign_recents ORDER BY recency DESC")
    protected abstract suspend fun readRecents(): List<RecentItem>

    @Query("SELECT id FROM sign_recents ORDER BY recency DESC")
    protected abstract suspend fun readRecentIds(): List<Long>

    @Query("SELECT body FROM recent_chunks WHERE recentId = :id ORDER BY part")
    protected abstract suspend fun readRecent(id: Long): List<ByteArray>

    @Query("SELECT id, recency FROM sign_recents WHERE recency <= :through ORDER BY recency DESC LIMIT 64")
    protected abstract suspend fun readHistoryPage(through: Long): List<HistoryRow>

    @Query("SELECT body FROM recent_chunks WHERE recentId = :id AND part = :part")
    protected abstract suspend fun readRecentPart(id: Long, part: Int): ByteArray?

    @Query("DELETE FROM current_chunks")
    protected abstract suspend fun clearCurrent()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun writeCurrent(chunk: CurrentChunk)

    @Query("DELETE FROM current_chunks WHERE part >= :count")
    protected abstract suspend fun truncateCurrent(count: Int)

    @Insert
    protected abstract suspend fun insertRecent(sign: RecentSign): Long

    @Insert
    protected abstract suspend fun insertRecentChunk(chunk: RecentChunk)

    @Query("SELECT COALESCE(MAX(recency), 0) + 1 FROM sign_recents")
    protected abstract suspend fun nextRecency(): Long

    @Query("UPDATE sign_recents SET recency = :recency WHERE id = :id")
    protected abstract suspend fun promoteRecent(id: Long, recency: Long): Int

    @Query("INSERT INTO recent_chunks (recentId, part, body) SELECT :id, part, body FROM current_chunks")
    protected abstract suspend fun copyCurrentToRecent(id: Long)

    @Query("INSERT INTO current_chunks (part, body) SELECT part, body FROM recent_chunks WHERE recentId = :id")
    protected abstract suspend fun copyRecentToCurrent(id: Long)

    @Query("SELECT id FROM sign_recents AS recent WHERE digest = :digest AND $MATCHES_CURRENT LIMIT 1")
    protected abstract suspend fun findMatchingRecent(digest: ByteArray): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM sign_recents AS recent WHERE id IN (:ids) AND $MATCHES_CURRENT)")
    protected abstract suspend fun removesCurrent(ids: List<Long>): Boolean

    @Query("DELETE FROM sign_recents WHERE id IN (:ids)")
    protected abstract suspend fun deleteRecentRows(ids: List<Long>): Int

    @Query("DELETE FROM sign_recents")
    protected abstract suspend fun clearRecents()

    @Query("SELECT * FROM sign_settings WHERE id = 1")
    protected abstract suspend fun readSettings(): StoredSettings?

    @Query("SELECT widgetRevision FROM sign_settings WHERE id = 1")
    abstract fun observeWidgetRevision(): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun writeSettings(settings: StoredSettings)

    @Query("UPDATE sign_settings SET revision = revision + 1, widgetRevision = widgetRevision + :widgetChange WHERE id = 1")
    protected abstract suspend fun bumpRevision(widgetChange: Int): Int

    @Query("SELECT revision FROM sign_settings WHERE id = 1")
    protected abstract suspend fun readRevision(): Long?

    @Query("SELECT id, preview FROM sign_favorites ORDER BY id DESC")
    protected abstract suspend fun readFavorites(): List<RecentItem>

    @Query("SELECT id FROM sign_favorites ORDER BY id DESC")
    protected abstract suspend fun readFavoriteIds(): List<Long>

    @Query("SELECT id FROM sign_favorites WHERE digest = :digest")
    protected abstract suspend fun readFavoriteCandidates(digest: ByteArray): List<Long>

    @Query("SELECT body FROM favorite_chunks WHERE favoriteId = :id ORDER BY part")
    protected abstract suspend fun readFavorite(id: Long): List<ByteArray>

    @Insert
    protected abstract suspend fun insertFavorite(sign: FavoriteSign): Long

    @Insert
    protected abstract suspend fun insertFavoriteChunk(chunk: FavoriteChunk)

    @Query("DELETE FROM sign_favorites WHERE id = :id")
    protected abstract suspend fun deleteFavorite(id: Long): Int

    @Query("DELETE FROM sign_favorites")
    protected abstract suspend fun clearFavorites()

    @Query("SELECT id, name, count FROM sign_decks ORDER BY id")
    protected abstract suspend fun readDecks(): List<DeckInfo>

    @Query("SELECT id, name, count FROM sign_decks WHERE id = :id")
    protected abstract suspend fun readDeck(id: Long): DeckInfo?

    @Query("SELECT body FROM deck_chunks WHERE deckId = :id AND slide = :slide ORDER BY part")
    protected abstract suspend fun readSlide(id: Long, slide: Int): List<ByteArray>

    @Insert
    protected abstract suspend fun insertDeck(deck: StoredDeck): Long

    @Insert
    protected abstract suspend fun insertDeckChunk(chunk: DeckChunk)

    @Query("UPDATE sign_decks SET name = :name, count = :count WHERE id = :id")
    protected abstract suspend fun updateDeck(id: Long, name: String, count: Int): Int

    @Query("DELETE FROM deck_chunks WHERE deckId = :id")
    protected abstract suspend fun deleteDeckChunks(id: Long)

    @Query("DELETE FROM sign_decks WHERE id = :id")
    protected abstract suspend fun deleteDeckRow(id: Long): Int

    @Query("DELETE FROM sign_decks")
    protected abstract suspend fun clearDecks()

    @Query("""
        SELECT (SELECT COUNT(*) FROM sign_recents) + (SELECT COUNT(*) FROM sign_favorites) +
            (SELECT COALESCE(SUM(count + 1), 0) FROM sign_decks)
    """)
    protected abstract suspend fun backupItemCount(): Long

    // Each UTF-16 code unit needs at least one byte in JSON. The exact encoding is checked afterwards.
    @Query("""
        SELECT ((SELECT COALESCE(SUM(length(body)), 0) FROM current_chunks) +
            (SELECT COALESCE(SUM(length(body)), 0) FROM recent_chunks) +
            (SELECT COALESCE(SUM(length(body)), 0) FROM favorite_chunks) +
            (SELECT COALESCE(SUM(length(body)), 0) FROM deck_chunks)) / 2
    """)
    protected abstract suspend fun minimumBackupBytes(): Long

    @Query("SELECT body FROM current_chunks WHERE part = :part")
    protected abstract suspend fun readCurrentPart(part: Int): ByteArray?

    @Transaction
    override suspend fun load(): SignSnapshot = SignSnapshot(currentText(), library())

    @Transaction
    override suspend fun saveDraft(text: String): Long {
        replaceCurrent(text)
        return advanceRevision(currentChanged = true)
    }

    @Transaction
    override suspend fun recordRecent(text: String): SignCommit<List<RecentItem>> {
        require(text.isNotBlank())
        val hash = MessageDigest.getInstance("SHA-256")
        replaceCurrent(text, hash)
        val digest = hash.digest()
        val existing = findMatchingRecent(digest)
        val recency = nextRecency()
        if (existing != null) {
            promoteRecent(existing, recency)
        } else {
            val id = insertRecent(RecentSign(preview = text.preview(), digest = digest, recency = recency))
            copyCurrentToRecent(id)
        }
        return SignCommit(readRecents(), advanceRevision(currentChanged = true))
    }

    @Transaction
    override suspend fun selectRecent(id: Long): SignSnapshot {
        check(promoteRecent(id, nextRecency()) == 1) { "That recent sign no longer exists." }
        clearCurrent()
        copyRecentToCurrent(id)
        advanceRevision(currentChanged = true)
        return SignSnapshot(currentText(), library())
    }

    @Transaction
    override suspend fun setPreferences(settings: SignPreferences): Long {
        settings.validate()
        return advanceRevision(settings)
    }

    override suspend fun recentText(id: Long): String = checkNotNull(readRecent(id).text()) {
        "That recent sign no longer exists."
    }

    override suspend fun favoriteText(id: Long): String = checkNotNull(readFavorite(id).text()) {
        "That favorite no longer exists."
    }

    @Transaction
    override suspend fun searchRecents(query: String): List<Long> {
        if (query.isEmpty()) return readRecentIds()
        val collator = (Collator.getInstance(Locale.getDefault()) as RuleBasedCollator).apply {
            strength = Collator.SECONDARY
        }
        return readRecents().filter { recent ->
            // Matching short previews never suspends, so an abandoned search must check for cancellation.
            currentCoroutineContext().ensureActive()
            // A preview shorter than any truncated one is the whole sign, so short signs need no body read.
            val text = if (recent.preview.length < RECENT_PREVIEW_CHARS - 1) recent.preview else recentText(recent.id)
            StringSearch(query, StringCharacterIterator(text), collator).first() != SearchIterator.DONE
        }.map { it.id }
    }

    @Transaction
    override suspend fun writeHistory(out: Writer) {
        val buffer = CharArray(SIGN_CHUNK_CHARS + 1)
        suspend fun write(count: Int) = runInterruptible { out.write(buffer, 0, count) }
        var first = true
        var through = Long.MAX_VALUE
        while (true) {
            val page = readHistoryPage(through)
            if (page.isEmpty()) return
            for (row in page) {
                if (!first) {
                    buffer[0] = '\n'
                    write(1)
                }
                first = false
                var part = 0
                var carry = 0
                while (true) {
                    val chunk = readRecentPart(row.id, part++) ?: break
                    val chars = ByteBuffer.wrap(chunk).asCharBuffer()
                    val length = carry + chars.remaining()
                    chars.get(buffer, carry, chars.remaining())
                    // Keep a split surrogate pair in the same write even for writers that encode each call.
                    carry = if (length != 0 && buffer[length - 1].isHighSurrogate()) 1 else 0
                    if (length > carry) write(length - carry)
                    if (carry != 0) buffer[0] = buffer[length - 1]
                }
                if (carry != 0) write(1)
            }
            through = page.last().recency - 1
        }
    }

    @Transaction
    override suspend fun deleteRecents(ids: Set<Long>): SignCommit<RecentDeletion> {
        var removedCurrent = false
        var changed = false
        for (batch in ids.chunked(500)) {
            removedCurrent = removedCurrent || removesCurrent(batch)
            changed = deleteRecentRows(batch) > 0 || changed
        }
        return SignCommit(RecentDeletion(readRecents(), removedCurrent), revisionAfterChange(changed))
    }

    @Transaction
    override suspend fun clearSignAndRecents(): SignCommit<List<RecentItem>> {
        replaceCurrent("")
        clearRecents()
        return SignCommit(emptyList(), advanceRevision(currentChanged = true))
    }

    @Transaction
    override suspend fun pin(text: String): SignCommit<List<RecentItem>> {
        require(text.isNotBlank()) { "A favorite cannot be blank." }
        val digest = text.digest()
        val exists = readFavoriteCandidates(digest).any { favoriteText(it) == text }
        if (!exists) addFavorite(text, digest)
        return SignCommit(readFavorites(), revisionAfterChange(!exists))
    }

    @Transaction
    override suspend fun unpin(id: Long): SignCommit<List<RecentItem>> {
        val changed = deleteFavorite(id) > 0
        return SignCommit(readFavorites(), revisionAfterChange(changed))
    }

    @Transaction
    override suspend fun deck(id: Long): SignDeck = readDeckContent(checkNotNull(readDeck(id)) {
        "That deck no longer exists."
    })

    @Transaction
    override suspend fun saveDeck(id: Long?, deck: SignDeck): SignCommit<List<DeckInfo>> {
        deck.validate()
        writeDeck(id, deck)
        return SignCommit(readDecks(), advanceRevision())
    }

    @Transaction
    override suspend fun deleteDeck(id: Long): SignCommit<List<DeckInfo>> {
        val changed = deleteDeckRow(id) > 0
        return SignCommit(readDecks(), revisionAfterChange(changed))
    }

    @Transaction
    override suspend fun exportBackup(includeContent: Boolean): SignBackup {
        val settings = readSettings().preferences()
        val content = if (includeContent) {
            checkBackupItemCount(backupItemCount())
            checkBackupByteCount(minimumBackupBytes())
            BackupContent(
                currentText(), readRecentIds().map { recentText(it) },
                readFavoriteIds().map { favoriteText(it) }, readDecks().map { readDeckContent(it) },
            )
        } else null
        return SignBackup(BACKUP_FORMAT, BACKUP_VERSION, settings, content).also { it.checkEncodedSize() }
    }

    @Transaction
    override suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long): SignLibrary {
        check((readRevision() ?: 0) == expectedRevision) { "The sign changed. Review the backup again before restoring." }
        backup.validate()
        backup.content?.let { content ->
            replaceCurrent(content.current)
            clearRecents()
            clearFavorites()
            clearDecks()
            for ((i, text) in content.recents.asReversed().withIndex()) {
                val id = insertRecent(RecentSign(preview = text.preview(), digest = text.digest(), recency = i + 1L))
                text.forChunks { part, body -> insertRecentChunk(RecentChunk(id, part, body)) }
            }
            for (text in content.favorites.asReversed()) addFavorite(text, text.digest())
            for (deck in content.decks) writeDeck(null, deck)
        }
        // The flash notice acknowledgment belongs to this device, not to the backup.
        val settings = backup.settings.copy(flashNoticeSeen = readSettings().preferences().flashNoticeSeen)
        advanceRevision(settings, currentChanged = backup.content != null)
        return library()
    }

    @Transaction
    open suspend fun readWidget(): WidgetSign = WidgetSign(widgetText(), readSettings().preferences())

    private suspend fun widgetText(): String {
        val preview = StringBuilder()
        var end = 0
        var part = 0
        // Trim in bounded space, including signs with very long runs of leading or trailing whitespace.
        while (true) {
            val chunk = readCurrentPart(part++) ?: break
            for (char in ByteBuffer.wrap(chunk).asCharBuffer()) {
                if (char.isWhitespace()) {
                    if (preview.isNotEmpty() && preview.length < WIDGET_MAX_CHARS) preview.append(char)
                } else {
                    if (preview.length == WIDGET_MAX_CHARS) return WIDGET_LONG_SIGN_HINT
                    preview.append(char)
                    end = preview.length
                }
            }
        }
        return if (end == 0) DEFAULT_SIGN_TEXT else preview.substring(0, end)
    }

    private suspend fun currentText(): String = readCurrent().text() ?: DEFAULT_SIGN_TEXT

    private suspend fun library(): SignLibrary {
        val settings = readSettings()
        return SignLibrary(readRecents(), settings.preferences(), readFavorites(), readDecks(), settings?.revision ?: 0)
    }

    private suspend fun revisionAfterChange(changed: Boolean): Long =
        if (changed) advanceRevision() else readRevision() ?: 0

    private suspend fun advanceRevision(settings: SignPreferences? = null, currentChanged: Boolean = false): Long {
        if (settings == null && bumpRevision(if (currentChanged) 1 else 0) == 1) return checkNotNull(readRevision())
        val stored = readSettings()
        val before = stored.preferences()
        val after = settings ?: before
        val widgetChanged = currentChanged || before.font != after.font || before.ink != after.ink || before.paper != after.paper
        val revision = (stored?.revision ?: 0) + 1
        writeSettings(StoredSettings(
            json = encodeStoredPreferences(after), revision = revision,
            widgetRevision = (stored?.widgetRevision ?: 0) + if (widgetChanged) 1 else 0,
        ))
        return revision
    }

    // Rewrite only changed parts, so editing the end of a long sign leaves its earlier chunks alone.
    private suspend fun replaceCurrent(text: String, digest: MessageDigest? = null) {
        var count = 0
        text.forChunks { part, body ->
            if (!body.contentEquals(readCurrentPart(part))) writeCurrent(CurrentChunk(part, body))
            digest?.update(body)
            count = part + 1
        }
        truncateCurrent(count)
    }

    private suspend fun addFavorite(text: String, digest: ByteArray) {
        val id = insertFavorite(FavoriteSign(preview = text.preview(), digest = digest))
        text.forChunks { part, body -> insertFavoriteChunk(FavoriteChunk(id, part, body)) }
    }

    private suspend fun writeDeck(id: Long?, deck: SignDeck) {
        val deckId = if (id == null) insertDeck(StoredDeck(name = deck.name, count = deck.slides.size)) else {
            check(updateDeck(id, deck.name, deck.slides.size) == 1) { "That deck no longer exists." }
            deleteDeckChunks(id)
            id
        }
        deck.slides.forEachIndexed { slide, text ->
            text.forChunks { part, body -> insertDeckChunk(DeckChunk(deckId, slide, part, body)) }
        }
    }

    private suspend fun readDeckContent(deck: DeckInfo): SignDeck = SignDeck(
        deck.name, List(deck.count) { checkNotNull(readSlide(deck.id, it).text()) },
    )
}

private fun StoredSettings?.preferences(): SignPreferences = this?.let { decodeStoredPreferences(it.json) } ?: SignPreferences()

private val storedPreferences = Json { encodeDefaults = true }

/** Writes every field, so a later change of a default cannot change a choice that is already stored. */
internal fun encodeStoredPreferences(settings: SignPreferences): String = storedPreferences.encodeToString(settings)

/**
 * Reads preferences as they were stored. Records from before every field was written left out the defaults of their
 * time, so a missing palette or wallpaper switch means what those versions started with: Material You with accents.
 */
internal fun decodeStoredPreferences(json: String): SignPreferences {
    val earlyDefaults = mapOf("palette" to JsonPrimitive(Palette.MATERIAL.name), "wallpaperAccent" to JsonPrimitive(true))
    return Json.decodeFromJsonElement(JsonObject(earlyDefaults + Json.parseToJsonElement(json).jsonObject))
}

private inline fun String.forChunks(write: (Int, ByteArray) -> Unit) {
    var start = 0
    var part = 0
    do {
        val size = minOf(SIGN_CHUNK_CHARS, length - start)
        // Raw UTF-16 code units preserve surrogate pairs even across chunk boundaries.
        val bytes = ByteBuffer.allocate(size * Char.SIZE_BYTES)
        bytes.asCharBuffer().put(this, start, start + size)
        write(part++, bytes.array())
        start += size
    } while (start < length)
}

private fun String.digest(): ByteArray = MessageDigest.getInstance("SHA-256").let { digest ->
    forChunks { _, body -> digest.update(body) }
    digest.digest()
}

private fun List<ByteArray>.text(): String? = if (isEmpty()) null else buildString(sumOf { it.size / Char.SIZE_BYTES }) {
    for (chunk in this@text) append(ByteBuffer.wrap(chunk).asCharBuffer())
}

private fun String.preview(): String {
    val end = minOf(length, RECENT_PREVIEW_CHARS)
    val splitsPair = end > 0 && end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()
    return substring(0, if (splitsPair) end - 1 else end)
}

@Database(
    entities = [CurrentChunk::class, RecentSign::class, RecentChunk::class, StoredSettings::class,
        FavoriteSign::class, FavoriteChunk::class, StoredDeck::class, DeckChunk::class, StoredChat::class, ChatChunk::class],
    version = 3,
)
internal abstract class SignDatabase : RoomDatabase() {
    abstract fun signDao(): SignDao
    abstract fun chatDao(): ChatDao
}

internal val SIGN_MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sign_settings` (`id` INTEGER NOT NULL, `json` TEXT NOT NULL, `revision` INTEGER NOT NULL, `widgetRevision` INTEGER NOT NULL, PRIMARY KEY(`id`))")
        db.execSQL("CREATE TABLE IF NOT EXISTS `sign_favorites` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `preview` TEXT NOT NULL, `digest` BLOB NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sign_favorites_digest` ON `sign_favorites` (`digest`)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `favorite_chunks` (`favoriteId` INTEGER NOT NULL, `part` INTEGER NOT NULL, `body` BLOB NOT NULL,
                PRIMARY KEY(`favoriteId`, `part`), FOREIGN KEY(`favoriteId`) REFERENCES `sign_favorites`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)
        """.trimIndent())
        db.execSQL("CREATE TABLE IF NOT EXISTS `sign_decks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `count` INTEGER NOT NULL)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `deck_chunks` (`deckId` INTEGER NOT NULL, `slide` INTEGER NOT NULL, `part` INTEGER NOT NULL, `body` BLOB NOT NULL,
                PRIMARY KEY(`deckId`, `slide`, `part`), FOREIGN KEY(`deckId`) REFERENCES `sign_decks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)
        """.trimIndent())
    }
}

internal val SIGN_MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `chat_records` (`id` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `keyWrapBytes` INTEGER NOT NULL, PRIMARY KEY(`id`))")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `chat_chunks` (`chatId` INTEGER NOT NULL, `part` INTEGER NOT NULL, `body` BLOB NOT NULL,
                PRIMARY KEY(`chatId`, `part`), FOREIGN KEY(`chatId`) REFERENCES `chat_records`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)
        """.trimIndent())
    }
}

/** The encrypted database file [name]; the key unwrap and any plaintext migration wait for its first query. */
internal fun buildSignDatabase(context: Context, name: String): SignDatabase =
    Room.databaseBuilder(context.applicationContext, SignDatabase::class.java, name)
        .openHelperFactory(EncryptedOpenHelperFactory(context.applicationContext))
        .addMigrations(SIGN_MIGRATION_1_2, SIGN_MIGRATION_2_3).build()

@Volatile private var openedDatabase: SignDatabase? = null

internal fun signDatabase(context: Context): SignDatabase = openedDatabase ?: synchronized(SignDatabase::class.java) {
    openedDatabase ?: buildSignDatabase(context, "sign.db").also { openedDatabase = it }
}

internal fun signDao(context: Context): SignDao = signDatabase(context).signDao()

/** Observe committed current-sign and appearance updates in application scope, not a screen lifecycle. */
fun committedWidgetUpdates(application: Application): Flow<Long> = signDao(application).observeWidgetRevision()
    .map { it ?: 0L }.distinctUntilChanged()

suspend fun readWidgetSign(context: Context): WidgetSign = withContext(Dispatchers.IO) {
    try {
        signDao(context).readWidget()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        WidgetSign(DEFAULT_SIGN_TEXT, SignPreferences())
    }
}
