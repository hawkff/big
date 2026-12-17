package xyz.serenitty.big.security

import xyz.serenitty.big.contract.ChatRecord
import xyz.serenitty.big.contract.ChatRecordInfo
import xyz.serenitty.big.contract.ChatRecords
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** Chat records in memory, with failures and pauses a test can inject. */
internal class MemoryChatRecords : ChatRecords {
    val records = linkedMapOf<Long, ChatRecord>()
    private val state = MutableStateFlow(emptyList<ChatRecordInfo>())
    // Metadata loads that still fail, as while the database cannot open yet.
    @Volatile var metadataFailures = 0
    // Thrown by the next write, as by a full disk.
    @Volatile var writeFailure: Exception? = null
    // Records whose body cannot be read, and records whose key wrap cannot be read either.
    val brokenReads = mutableSetOf<Long>()
    val brokenKeyWraps = mutableSetOf<Long>()
    // Awaited before a read, before a replace commits, and after a write committed, as by a caller that resumes late.
    @Volatile var beforeRead: CompletableDeferred<Unit>? = null
    @Volatile var beforeReplace: CompletableDeferred<Unit>? = null
    @Volatile var afterWrite: CompletableDeferred<Unit>? = null

    override val metadata: Flow<List<ChatRecordInfo>> = flow {
        if (metadataFailures > 0) {
            metadataFailures--
            throw IllegalStateException("The database is not open")
        }
        emitAll(state)
    }

    private fun publish() {
        state.value = records.values.map { it.info }.sortedByDescending { it.updatedAt }
    }

    override suspend fun read(id: Long): ChatRecord? {
        beforeRead?.await()
        if (id in brokenReads) throw IndexOutOfBoundsException("A chunk of chat $id is missing")
        return synchronized(this) { records[id] }
    }

    // Awaited before a key wrap read, such as the startup scan's.
    @Volatile var beforeKeyWrap: CompletableDeferred<Unit>? = null

    // Independent of body reads, as the database reads only the leading chunks.
    override suspend fun keyWrap(id: Long): ByteArray? {
        beforeKeyWrap?.await()
        if (id in brokenKeyWraps) throw IndexOutOfBoundsException("The key wrap of chat $id is missing")
        return synchronized(this) { records[id]?.keyWrap }
    }

    override suspend fun insert(id: Long, createdAt: Long, ciphertext: ByteArray, keyWrap: ByteArray): Boolean {
        check(id > 0)
        writeFailure?.let { writeFailure = null; throw it }
        synchronized(this) {
            if (id in records) return false
            records[id] = ChatRecord(ChatRecordInfo(id, createdAt, createdAt), ciphertext, keyWrap)
            publish()
        }
        afterWrite?.await()
        return true
    }

    override suspend fun replace(id: Long, updatedAt: Long, ciphertext: ByteArray, keyWrap: ByteArray): Boolean {
        writeFailure?.let { writeFailure = null; throw it }
        beforeReplace?.await()
        synchronized(this) {
            val old = records[id] ?: return false
            records[id] = ChatRecord(old.info.copy(updatedAt = updatedAt), ciphertext, keyWrap)
            publish()
        }
        afterWrite?.await()
        return true
    }

    override suspend fun delete(id: Long) {
        writeFailure?.let { writeFailure = null; throw it }
        synchronized(this) {
            records.remove(id)
            publish()
        }
    }
}
