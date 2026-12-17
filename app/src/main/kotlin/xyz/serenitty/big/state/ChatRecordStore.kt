package xyz.serenitty.big.state

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import xyz.serenitty.big.contract.CHAT_MAX_ENCODED_BYTES
import xyz.serenitty.big.contract.ChatRecord
import xyz.serenitty.big.contract.ChatRecordInfo
import xyz.serenitty.big.contract.ChatRecords
import kotlinx.coroutines.flow.Flow

// Each chunk row stays well inside a cursor window; see SIGN_CURSOR_WINDOW_BYTES.
internal const val CHAT_CHUNK_BYTES = 512 * 1024

/** Only non-sensitive columns; the key wrap and ciphertext are stored back to back in [ChatChunk]s. */
@Entity(tableName = "chat_records")
internal data class StoredChat(
    @PrimaryKey val id: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val keyWrapBytes: Int,
)

@Entity(
    tableName = "chat_chunks",
    primaryKeys = ["chatId", "part"],
    foreignKeys = [ForeignKey(
        entity = StoredChat::class,
        parentColumns = ["id"],
        childColumns = ["chatId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal class ChatChunk(val chatId: Long, val part: Int, val body: ByteArray)

/** Saved chat records in the app's one database, opened like signDao(context) with security's databaseKey(context). */
fun chatRecords(context: Context): ChatRecords = signDatabase(context).chatDao()

@Dao
internal abstract class ChatDao : ChatRecords {
    @Query("SELECT id, createdAt, updatedAt FROM chat_records ORDER BY updatedAt DESC, id DESC")
    protected abstract fun observeMetadata(): Flow<List<ChatRecordInfo>>

    override val metadata: Flow<List<ChatRecordInfo>> get() = observeMetadata()

    @Query("SELECT * FROM chat_records WHERE id = :id")
    protected abstract suspend fun readRecord(id: Long): StoredChat?

    @Query("SELECT body FROM chat_chunks WHERE chatId = :id ORDER BY part")
    protected abstract suspend fun readChunks(id: Long): List<ByteArray>

    @Query("SELECT body FROM chat_chunks WHERE chatId = :id ORDER BY part LIMIT :parts")
    protected abstract suspend fun readFirstChunks(id: Long, parts: Int): List<ByteArray>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertRecord(chat: StoredChat): Long

    @Insert
    protected abstract suspend fun insertChunk(chunk: ChatChunk)

    @Query("UPDATE chat_records SET updatedAt = :updatedAt, keyWrapBytes = :keyWrapBytes WHERE id = :id")
    protected abstract suspend fun updateRecord(id: Long, updatedAt: Long, keyWrapBytes: Int): Int

    @Query("DELETE FROM chat_chunks WHERE chatId = :id")
    protected abstract suspend fun deleteChunks(id: Long)

    @Query("DELETE FROM chat_records WHERE id = :id")
    protected abstract suspend fun deleteRecord(id: Long)

    @Transaction
    override suspend fun read(id: Long): ChatRecord? {
        val chat = readRecord(id) ?: return null
        val chunks = readChunks(id)
        val size = chunks.sumOf { it.size }
        // Missing chunks: an empty key wrap, which the vault reports as damaged, never a crash.
        if (size < chat.keyWrapBytes) {
            return ChatRecord(ChatRecordInfo(chat.id, chat.createdAt, chat.updatedAt), ciphertext = ByteArray(0), keyWrap = ByteArray(0))
        }
        val payload = ByteArray(size)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(payload, offset)
            offset += chunk.size
        }
        return ChatRecord(
            ChatRecordInfo(chat.id, chat.createdAt, chat.updatedAt),
            ciphertext = payload.copyOfRange(chat.keyWrapBytes, payload.size),
            keyWrap = payload.copyOf(chat.keyWrapBytes),
        )
    }

    // The key wrap is stored first, so only the chunks it spans are read.
    @Transaction
    override suspend fun keyWrap(id: Long): ByteArray? {
        val chat = readRecord(id) ?: return null
        val chunks = readFirstChunks(id, (chat.keyWrapBytes + CHAT_CHUNK_BYTES - 1) / CHAT_CHUNK_BYTES)
        val payload = ByteArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(payload, offset)
            offset += chunk.size
        }
        return if (payload.size < chat.keyWrapBytes) ByteArray(0) else payload.copyOf(chat.keyWrapBytes)
    }

    @Transaction
    override suspend fun insert(id: Long, createdAt: Long, ciphertext: ByteArray, keyWrap: ByteArray): Boolean {
        require(id > 0) { "A chat record ID must be positive." }
        checkLimits(ciphertext, keyWrap)
        // Ignoring the conflict keeps a taken ID's record and chunks untouched.
        if (insertRecord(StoredChat(id, createdAt, createdAt, keyWrap.size)) == -1L) return false
        writeChunks(id, keyWrap + ciphertext)
        return true
    }

    @Transaction
    override suspend fun replace(id: Long, updatedAt: Long, ciphertext: ByteArray, keyWrap: ByteArray): Boolean {
        checkLimits(ciphertext, keyWrap)
        if (updateRecord(id, updatedAt, keyWrap.size) == 0) return false
        deleteChunks(id)
        writeChunks(id, keyWrap + ciphertext)
        return true
    }

    override suspend fun delete(id: Long) = deleteRecord(id)

    private fun checkLimits(ciphertext: ByteArray, keyWrap: ByteArray) =
        require(ciphertext.size <= CHAT_MAX_ENCODED_BYTES && keyWrap.size <= CHAT_MAX_ENCODED_BYTES) {
            "A chat record exceeds the encoded size limit."
        }

    private suspend fun writeChunks(id: Long, payload: ByteArray) {
        for ((part, start) in (payload.indices step CHAT_CHUNK_BYTES).withIndex()) {
            insertChunk(ChatChunk(id, part, payload.copyOfRange(start, minOf(start + CHAT_CHUNK_BYTES, payload.size))))
        }
    }
}
