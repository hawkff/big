package xyz.serenitty.big.security

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import xyz.serenitty.big.backup.openBackupDestination
import xyz.serenitty.big.backup.writeBackupToEmptyDocument
import xyz.serenitty.big.contract.CHAT_CONTINUATION_MILLIS
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatRecordInfo
import xyz.serenitty.big.contract.ChatRecords
import xyz.serenitty.big.contract.ChatSummary
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.UnlockedChat
import xyz.serenitty.big.contract.isValid
import xyz.serenitty.big.contract.withinLimits
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// A record's key wrap: one kind byte, the wrap revision (8 bytes, big-endian), then a device wrap of the chat key or of
// its passphrase wrap. The device wrap authenticates the kind, the chat ID and the revision.
private const val DEVICE_ONLY: Byte = 0
private const val PASSPHRASE: Byte = 1
private const val KEY_WRAP_HEADER = 1 + Long.SIZE_BYTES
private val KEY_WRAP_DOMAIN = "big-sign chat key".toByteArray()

private class KeyWrap(val kind: Byte, val revision: Long, val device: ByteArray)

private fun parseKeyWrap(bytes: ByteArray): KeyWrap {
    if (bytes.size <= KEY_WRAP_HEADER || (bytes[0] != DEVICE_ONLY && bytes[0] != PASSPHRASE)) throw corrupt()
    return KeyWrap(bytes[0], ByteBuffer.wrap(bytes, 1, Long.SIZE_BYTES).long, bytes.copyOfRange(KEY_WRAP_HEADER, bytes.size))
}

internal fun keyWrapAd(kind: Byte, id: Long, revision: Long) = KEY_WRAP_DOMAIN + kind + id.toBytes() + revision.toBytes()

/**
 * Saved chats in [records], each sealed with its own random AES-256-GCM key whose single wrap comes from [device]. A
 * chat's key and plaintext stay in memory only while it is unlocked. Sessions, pending operations and relocking follow
 * [ChatVault], with relock timers in [scope]; crypto and storage run in [work]. Exports and imports go through [resolver].
 *
 * The vault is the only user of [records], so it loads their metadata once and then tracks its own writes. Storage
 * failures reach callers as IO. Once an operation reaches storage, its commit and key bookkeeping finish even if the
 * caller is cancelled, so a committed wrap never loses its device key.
 */
internal class EncryptedChatVault(
    private val scope: CoroutineScope,
    private val records: ChatRecords,
    private val device: DeviceKeys,
    private val resolver: () -> ContentResolver,
    private val work: CoroutineContext = Dispatchers.Default,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val now: () -> Long = System::currentTimeMillis,
) : ChatVault {
    private class Chat(var info: ChatRecordInfo, var session: Long) {
        var locked = true
        // Set together while unlocked, dropped together on lock.
        var key: ByteArray? = null
        var stored: StoredChat? = null
        var keyWrap: ByteArray? = null
        // Bumped by an explicit lock and by every key wrap change, which fails the chat's pending operations.
        var generation = 0L
        // The session the latest save or unlock opened; a relock leaves it, so it still names the window that owns it.
        var openedSession = 0L
    }

    /** An operation that may wait for the user, bound to its [chat]'s generation when it began. */
    private class Pending(val chat: Chat?, val generation: Long) {
        // True while it waits in a device credential step, the only step that may outlive an app stop.
        var confirming = false
        // Set when the app stops: until when it may still finish, Long.MIN_VALUE if it may not.
        var deadline: Long? = null
        // Keys and key wraps it holds, wiped when it ends or is abandoned; ownership handed to a chat is removed first.
        val material = mutableListOf<ByteArray>()
        // Its own job, and its continuation deadline's timer; both dropped when it ends, so nothing keeps its result.
        var job: Job? = null
        var timer: Job? = null
        // Set in the same step as its last check; from then on it commits and is never abandoned.
        var committing = false
        var abandoned = false

        fun wipe() {
            material.forEach { it.fill(0) }
            material.clear()
        }
    }

    private class Unlocked(val chat: Chat, val key: ByteArray, val stored: StoredChat, val keyWrap: ByteArray)

    private val chats = HashMap<Long, Chat>()
    // IDs chosen for chats being created or imported, so two of them never pick the same one.
    private val reserved = HashSet<Long>()
    private val pending = HashSet<Pending>()
    private var nextSession = 1L
    private var backgroundSince: Long? = null
    private var timer: Job? = null
    private val published = MutableStateFlow(emptyList<ChatSummary>())
    override val summaries: StateFlow<List<ChatSummary>> = published.asStateFlow()
    // Serializes record writes, and orders unlocks and key wrap changes against them.
    private val writes = Mutex()
    private val loading = Mutex()
    @Volatile private var loaded = false

    init {
        scope.launch(work) { tryLoad() }
    }

    /**
     * Loads the record list once and deletes device keys that no record uses, such as one left by an interrupted save or
     * passphrase change. A failure, for example while the database cannot open yet, is retried by the next call.
     */
    private suspend fun load() {
        if (loaded) return
        loading.withLock {
            if (loaded) return
            val infos = storage { records.metadata.first() }
            // Taken before any operation can create a key, so a key made by this start is never taken for an orphan.
            val inventory = try {
                device.inventory()
            } catch (e: Exception) {
                // A Keystore that cannot list its keys keeps the orphans until the next start.
                if (e is CancellationException) throw e
                null
            }
            synchronized(this) {
                for (info in infos) chats.getOrPut(info.id) { Chat(info, nextSession++) }
                publish()
            }
            loaded = true
            // In the background, so the first unlock does not wait for every chat's key wrap to be read.
            if (inventory != null) scope.launch(work) { deleteOrphanKeys(infos, inventory) }
        }
    }

    /**
     * Deletes the keys of [inventory] that no record uses, reading only key wraps. Only with a complete inventory of the
     * records: if any key wrap cannot be read, every key stays until a later start.
     */
    private suspend fun deleteOrphanKeys(infos: List<ChatRecordInfo>, inventory: Set<String>) {
        try {
            val inUse = infos.mapNotNull { info -> storage { records.keyWrap(info.id) }?.let { parseKeyWrap(it).device } }
            device.deleteUnused(inventory, inUse)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    private suspend fun tryLoad() {
        try {
            load()
        } catch (_: ChatVaultException) {
            // Retried by the next operation or return to the app.
        }
    }

    /** Storage failures, such as a full disk or a database that cannot open, reach callers as IO. */
    private suspend fun <T> storage(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ChatVaultException) {
        throw e
    } catch (e: Exception) {
        throw ChatVaultException(Reason.IO, e)
    }

    private fun publish() {
        published.value = chats.values.sortedByDescending { it.info.updatedAt }.map { chat ->
            val title = chat.stored?.takeUnless { chat.locked || it.options.blockScreenshots }?.transcript?.title
            ChatSummary(chat.info.id, chat.info.createdAt, chat.info.updatedAt, chat.locked, title, chat.session)
        }
    }

    private fun revoke(chat: Chat) {
        chat.locked = true
        chat.session = nextSession++
        chat.key?.fill(0)
        chat.key = null
        chat.stored = null
        chat.keyWrap = null
    }

    private fun find(id: Long) = chats[id] ?: throw ChatVaultException(Reason.NOT_FOUND)

    /** The chat behind [id] if [session] is still its open session. */
    private fun checkOpen(id: Long, session: Long): Chat {
        val chat = find(id)
        if (chat.locked || chat.session != session) throw ChatVaultException(Reason.LOCKED)
        return chat
    }

    /** A copy of what an open chat holds in memory; a lock may zero the original at any time. Zero the key after use. */
    private fun open(id: Long, session: Long) = checkOpen(id, session).let { Unlocked(it, it.key!!.copyOf(), it.stored!!, it.keyWrap!!) }

    /**
     * Runs [block] as a pending operation on the chat behind [id], or on no chat yet. An operation abandoned at its
     * continuation deadline stops without waiting for the user and fails with CANCELLED.
     */
    private suspend fun <T> operation(id: Long?, block: suspend (Pending) -> T): T = supervisorScope {
        val op = synchronized(this@EncryptedChatVault) {
            // Only an operation already waiting in device confirmation may continue across a stop; none starts then.
            if (backgroundSince != null) throw ChatVaultException(Reason.CANCELLED)
            val chat = id?.let(::find)
            Pending(chat, chat?.generation ?: 0).also { pending += it }
        }
        val run = async(start = CoroutineStart.LAZY) { block(op) }
        // Cleanup waits for the operation itself to end, including a commit that a cancelled caller cannot interrupt, so
        // it never wipes a key that commit still uses.
        run.invokeOnCompletion {
            synchronized(this@EncryptedChatVault) {
                pending -= op
                op.wipe()
                op.timer?.cancel()
                op.timer = null
                op.job = null
            }
        }
        synchronized(this@EncryptedChatVault) { op.job = run }
        try {
            run.await()
        } catch (e: Throwable) {
            // Whatever its interrupted step threw, such as a wiped key failing to open.
            if (synchronized(this@EncryptedChatVault) { op.abandoned }) throw ChatVaultException(Reason.CANCELLED)
            throw e
        }
    }

    /** Call while synchronized: wipes what [op] holds and stops it, unless it is already committing. */
    private fun abandon(op: Pending) {
        if (op.committing || op.abandoned) return
        op.abandoned = true
        op.wipe()
        op.job?.cancel()
    }

    /** Call while synchronized: [bytes] belong to [op] until it ends, is abandoned or hands them over. */
    private fun hold(op: Pending, bytes: ByteArray) = bytes.also { op.material += it }

    /** Call while synchronized: true unless [op]'s caller has gone, in which case nothing may be published for it. */
    private fun wanted(op: Pending) = op.job?.isActive != false

    /** Runs a device credential step of [op]: a stop while it waits leaves [op] the continuation, nothing else. */
    private suspend fun <T> confirming(op: Pending, step: suspend () -> T): T {
        synchronized(this) { op.confirming = true }
        try {
            return step()
        } finally {
            synchronized(this) { op.confirming = false }
        }
    }

    /** Call while synchronized, right before [op] publishes or commits. */
    private fun checkPending(op: Pending) {
        op.chat?.let {
            if (chats[it.info.id] !== it) throw ChatVaultException(Reason.NOT_FOUND)
            if (it.generation != op.generation) throw ChatVaultException(Reason.LOCKED)
        }
        if (op.deadline.let { it != null && elapsedRealtime() >= it }) throw ChatVaultException(Reason.CANCELLED)
    }

    /** Call while synchronized, right before [op] commits: the last check, after which it is never abandoned. */
    private fun startCommit(op: Pending) {
        checkPending(op)
        op.committing = true
    }

    private fun checkSavable(transcript: ChatTranscript) {
        if (transcript.isValid(saved = true)) return
        require(!transcript.withinLimits())
        throw ChatVaultException(Reason.TOO_LARGE)
    }

    private fun checkDeviceSecure() {
        if (!device.isDeviceSecure) throw ChatVaultException(Reason.NO_SECURE_LOCK)
    }

    private suspend fun wrapKey(op: Pending, inner: ByteArray, kind: Byte, id: Long, revision: Long, auth: ChatAuthenticator) =
        byteArrayOf(kind) + revision.toBytes() + confirming(op) { device.wrap(inner, keyWrapAd(kind, id, revision), auth) }

    /** The device unlock: the chat key, or its passphrase wrap if the kind byte says so. */
    private suspend fun unwrapDevice(op: Pending, id: Long, keyWrap: ByteArray, auth: ChatAuthenticator): ByteArray {
        val wrap = parseKeyWrap(keyWrap)
        return confirming(op) { device.unwrap(wrap.device, keyWrapAd(wrap.kind, id, wrap.revision), auth) }
    }

    private fun deleteDeviceKey(keyWrap: ByteArray) {
        if (keyWrap.size > KEY_WRAP_HEADER) device.delete(keyWrap.copyOfRange(KEY_WRAP_HEADER, keyWrap.size))
    }

    /** Runs [block] with a fresh positive ID that no stored or pending chat uses, so key wraps can bind it from the start. */
    private suspend fun <T> withNewId(block: suspend (Long) -> T): T {
        val id = synchronized(this) { generateSequence { randomChatId() }.first { it !in chats && it !in reserved }.also { reserved += it } }
        try {
            return block(id)
        } finally {
            synchronized(this) { reserved -= id }
        }
    }

    /**
     * Stores a new chat under [id] unless [op] may no longer commit, then registers it with [register]. Runs to the end
     * even if cancelled; a device key whose record was not stored is deleted.
     */
    private suspend fun <T> insert(op: Pending, id: Long, stored: StoredChat, key: ByteArray, keyWrap: ByteArray, register: (ChatRecordInfo) -> T): T =
        withContext(NonCancellable) {
            var inserted = false
            try {
                synchronized(this@EncryptedChatVault) { startCommit(op) }
                val createdAt = now()
                inserted = storage { records.insert(id, createdAt, sealChat(key, id, stored), keyWrap) }
                // Only a record the vault never loaded can hold the ID it reserved.
                if (!inserted) throw ChatVaultException(Reason.IO)
                synchronized(this@EncryptedChatVault) { register(ChatRecordInfo(id, createdAt, createdAt)) }
            } finally {
                // Best effort: the failure that got here is what the caller needs; the next start deletes the key.
                if (!inserted) runCatching { deleteDeviceKey(keyWrap) }
            }
        }

    /** A session opened for a caller that is cancelled before it receives it is locked again: nobody shows it. */
    private suspend fun opening(block: suspend (opened: (UnlockedChat) -> Unit) -> UnlockedChat): UnlockedChat {
        var opened: UnlockedChat? = null
        try {
            return withContext(work) { block { opened = it } }
        } catch (e: CancellationException) {
            opened?.let { lockIfSession(it.id, it.session) }
            throw e
        }
    }

    override suspend fun create(transcript: ChatTranscript, options: ChatOptions, auth: ChatAuthenticator): UnlockedChat = opening { opened ->
        checkSavable(transcript)
        load()
        checkDeviceSecure()
        operation(null) { op ->
            withNewId { id ->
                val key = synchronized(this@EncryptedChatVault) { hold(op, randomBytes(CHAT_KEY_BYTES)) }
                val stored = StoredChat(transcript, options)
                val keyWrap = wrapKey(op, key, DEVICE_ONLY, id, 0, auth)
                insert(op, id, stored, key, keyWrap) { info ->
                    val chat = Chat(info, nextSession++)
                    chats[id] = chat
                    // A caller that has gone gets the stored chat locked.
                    if (!wanted(op)) {
                        publish()
                        return@insert null
                    }
                    op.material.remove(key)
                    chat.locked = false
                    chat.key = key
                    chat.stored = stored
                    chat.keyWrap = keyWrap
                    chat.openedSession = chat.session
                    // A chat saved while the app is stopped may relock at once; its session is then already revoked.
                    relockDue(elapsedRealtime())
                    UnlockedChat(id, chat.session, transcript, options, hasPassphrase = false).also(opened)
                } ?: throw CancellationException("The caller left before the chat was saved")
            }
        }
    }

    override suspend fun unlock(id: Long, auth: ChatAuthenticator): UnlockedChat = opening { opened ->
        load()
        operation(id) { op ->
            val chat = op.chat!!
            val record = writes.withLock { storage { records.read(id) } } ?: throw ChatVaultException(Reason.NOT_FOUND)
            val inner = unwrapDevice(op, id, record.keyWrap, auth).also { synchronized(this@EncryptedChatVault) { hold(op, it) } }
            val passphrase = parseKeyWrap(record.keyWrap).kind == PASSPHRASE
            val key = if (passphrase) {
                val typed = auth.passphrase()
                try {
                    openPassphraseWrap(inner, typed).also { synchronized(this@EncryptedChatVault) { hold(op, it) } }
                } catch (e: ChatVaultException) {
                    // A passphrase changed while the user typed makes the answer meaningless, not wrong.
                    if (e.reason == Reason.WRONG_PASSPHRASE && synchronized(this@EncryptedChatVault) { chat.generation != op.generation }) {
                        throw ChatVaultException(Reason.LOCKED)
                    }
                    throw e
                } finally {
                    typed.fill('\u0000')
                }
            } else {
                inner
            }
            // Saves and wrap changes may have committed while the user answered: publish only the latest record, and only
            // while it still has the wrap this key came from.
            writes.withLock {
                val latest = storage { records.read(id) } ?: throw ChatVaultException(Reason.NOT_FOUND)
                if (!latest.keyWrap.contentEquals(record.keyWrap)) throw ChatVaultException(Reason.LOCKED)
                val stored = openChat(key, id, latest.ciphertext)
                synchronized(this@EncryptedChatVault) {
                    checkPending(op)
                    // A caller that has gone, such as a closed window, opens nothing and revokes no other window.
                    if (!wanted(op)) throw CancellationException("The caller left before the chat opened")
                    op.material.remove(key)
                    chat.key?.fill(0)
                    chat.locked = false
                    chat.key = key
                    chat.stored = stored
                    chat.keyWrap = latest.keyWrap
                    chat.info = latest.info
                    // Every unlock gets its own session, which revokes any other window's.
                    chat.session = nextSession++
                    chat.openedSession = chat.session
                    relockDue(elapsedRealtime())
                    // Finishing while the app is stopped can relock the chat at once.
                    if (chat.locked) throw ChatVaultException(Reason.LOCKED)
                    UnlockedChat(id, chat.session, stored.transcript, stored.options, passphrase).also(opened)
                }
            }
        }
    }

    override suspend fun save(id: Long, session: Long, transcript: ChatTranscript): Unit = withContext(work) {
        checkSavable(transcript)
        commit(id, session, touch = true) { StoredChat(transcript, it.options) }
    }

    override suspend fun update(id: Long, session: Long, options: ChatOptions): Unit = withContext(work) {
        commit(id, session, touch = false) { StoredChat(it.transcript, options) }
    }

    private suspend fun commit(id: Long, session: Long, touch: Boolean, change: (StoredChat) -> StoredChat) = writes.withLock {
        val open = synchronized(this) { open(id, session) }
        val stored = change(open.stored)
        val sealed = try { sealChat(open.key, id, stored) } finally { open.key.fill(0) }
        val updatedAt = if (touch) now() else open.chat.info.updatedAt
        synchronized(this) { checkOpen(id, session) }
        withContext(NonCancellable) {
            if (!storage { records.replace(id, updatedAt, sealed, open.keyWrap) }) throw ChatVaultException(Reason.NOT_FOUND)
            synchronized(this@EncryptedChatVault) {
                val chat = open.chat
                chat.info = chat.info.copy(updatedAt = updatedAt)
                if (!chat.locked && chat.session == session) chat.stored = stored
                // A shorter relock committed while the app is stopped applies at once, not at the old timer.
                relockDue(elapsedRealtime())
            }
        }
    }

    override suspend fun delete(id: Long): Unit = withContext(work) {
        load()
        writes.withLock {
            // Without reading the record, which may be damaged. Its device key, which a swapped-in wrap may share with
            // another chat, is left to the next start, which deletes keys no record uses. The chat leaves the list only
            // once its row is gone, so a failed delete keeps it listed.
            withContext(NonCancellable) {
                storage { records.delete(id) }
                synchronized(this@EncryptedChatVault) {
                    chats.remove(id)?.let(::revoke)
                    publish()
                }
            }
        }
    }

    @Synchronized
    override fun lock(id: Long) {
        chats[id]?.let {
            it.generation++
            revoke(it)
        }
        publish()
    }

    @Synchronized
    override fun lockIfSession(id: Long, session: Long) {
        if (chats[id]?.let { !it.locked && it.session == session } == true) lock(id)
    }

    override suspend fun setPassphrase(id: Long, session: Long, passphrase: CharArray, auth: ChatAuthenticator): Unit = withContext(work) {
        try {
            require(passphrase.isNotEmpty())
            rewrap(id, session, PASSPHRASE, auth) {
                try { passphraseWrap(it, passphrase) } finally { passphrase.fill('\u0000') }
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override suspend fun clearPassphrase(id: Long, session: Long, auth: ChatAuthenticator): Unit = withContext(work) {
        rewrap(id, session, DEVICE_ONLY, auth) { it.copyOf() }
    }

    /**
     * Gives the chat a new key: a new [kind] wrap of [inner] at the next revision, with the latest transcript resealed
     * under it, so the old wrap opens nothing current; then deletes the old device key. The resealed record is staged
     * before the device prompt, so neither the old key nor the transcript waits through it; only the new key and its
     * wrap input do, as pending material. It needs the open [session] to start; once the user confirms it commits even if
     * the chat relocked meanwhile, since a new wrap publishes nothing, unless the record changed since staging. The
     * generation bump fails every other pending operation, such as an unlock holding the old wrap.
     */
    private suspend fun rewrap(id: Long, session: Long, kind: Byte, auth: ChatAuthenticator, inner: (ByteArray) -> ByteArray) {
        checkDeviceSecure()
        operation(id) { op ->
            val chat = op.chat!!
            val key = synchronized(this) { hold(op, randomBytes(CHAT_KEY_BYTES)) }
            val (staged, sealed) = writes.withLock {
                val open = synchronized(this) { open(id, session) }
                try {
                    val record = storage { records.read(id) } ?: throw ChatVaultException(Reason.NOT_FOUND)
                    record to sealChat(key, id, openChat(open.key, id, record.ciphertext))
                } finally {
                    open.key.fill(0)
                }
            }
            val revision = parseKeyWrap(staged.keyWrap).revision + 1
            val innerBytes = inner(key).also { synchronized(this) { hold(op, it) } }
            val keyWrap = wrapKey(op, innerBytes, kind, id, revision, auth)
            innerBytes.fill(0)
            withContext(NonCancellable) {
                var committed = false
                try {
                    writes.withLock {
                        val latest = storage { records.read(id) } ?: throw ChatVaultException(Reason.NOT_FOUND)
                        // A save in between would be lost under the staged reseal; the user can simply try again.
                        if (!latest.keyWrap.contentEquals(staged.keyWrap) || !latest.ciphertext.contentEquals(staged.ciphertext)) {
                            throw ChatVaultException(Reason.LOCKED)
                        }
                        synchronized(this@EncryptedChatVault) {
                            // The original caller must still want the change, and no other window may have unlocked
                            // the chat meanwhile; a relock while the user confirmed still lets it commit.
                            if (!wanted(op)) throw CancellationException("The caller left before the change committed")
                            if (chat.openedSession != session) throw ChatVaultException(Reason.LOCKED)
                            startCommit(op)
                        }
                        if (!storage { records.replace(id, latest.info.updatedAt, sealed, keyWrap) }) {
                            throw ChatVaultException(Reason.NOT_FOUND)
                        }
                        committed = true
                        synchronized(this@EncryptedChatVault) {
                            // Only now: a failed replacement leaves the old wrap current and other operations valid.
                            chat.generation++
                            if (!chat.locked) {
                                chat.key?.fill(0)
                                chat.key = key.copyOf()
                                chat.keyWrap = keyWrap
                            }
                        }
                        // The change has committed; an old key that cannot be deleted now is left to the next start.
                        try {
                            deleteDeviceKey(latest.keyWrap)
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    if (!committed) runCatching { deleteDeviceKey(keyWrap) }
                }
            }
        }
    }

    override suspend fun export(id: Long, destination: Uri, auth: ChatAuthenticator): Unit = withContext(work) {
        load()
        operation(id) { op ->
            val record = writes.withLock { storage { records.read(id) } } ?: throw ChatVaultException(Reason.NOT_FOUND)
            if (parseKeyWrap(record.keyWrap).kind != PASSPHRASE) throw ChatVaultException(Reason.NOT_EXPORTABLE)
            val inner = unwrapDevice(op, id, record.keyWrap, auth)
            val file = try {
                val passphrase = auth.passphrase()
                try {
                    val key = openPassphraseWrap(inner, passphrase)
                    val chat = try { openChat(key, id, record.ciphertext) } finally { key.fill(0) }
                    // The file gets its own key, so it never reveals the key of the record it came from.
                    val fileKey = randomBytes(CHAT_KEY_BYTES)
                    try { encodePortable(chat, fileKey, passphrase) } finally { fileKey.fill(0) }
                } finally {
                    passphrase.fill('\u0000')
                }
            } finally {
                inner.fill(0)
            }
            // Under the write lock, so a passphrase change is either not yet stored or has already failed this export.
            writes.withLock { synchronized(this@EncryptedChatVault) { checkPending(op) } }
            try {
                withContext(Dispatchers.IO) {
                    resolver().openBackupDestination(destination).use { writeBackupToEmptyDocument(it) { output -> output.write(file) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Document providers also fail with runtime exceptions, for example for a mode they do not support.
                throw ChatVaultException(Reason.IO, e)
            }
        }
    }

    override suspend fun import(source: Uri, auth: ChatAuthenticator): Long = withContext(work) {
        load()
        checkDeviceSecure()
        val file = withContext(Dispatchers.IO) { readDocument(source) }
        checkPortable(file)
        operation(null) { op ->
            val passphrase = auth.passphrase()
            val portable = try { decodePortable(file, passphrase) } catch (e: Throwable) { passphrase.fill('\u0000'); throw e }
            // The file's key opens only the file: every imported chat gets its own.
            portable.key.fill(0)
            withNewId { id ->
                val key = synchronized(this@EncryptedChatVault) { hold(op, randomBytes(CHAT_KEY_BYTES)) }
                try {
                    val inner = try { passphraseWrap(key, passphrase) } finally { passphrase.fill('\u0000') }
                    val keyWrap = try { wrapKey(op, inner, PASSPHRASE, id, 0, auth) } finally { inner.fill(0) }
                    insert(op, id, portable.chat, key, keyWrap) { info ->
                        chats[id] = Chat(info, nextSession++)
                        publish()
                        id
                    }
                } finally {
                    key.fill(0)
                }
            }
        }
    }

    private fun readDocument(source: Uri): ByteArray = try {
        (resolver().openInputStream(source) ?: throw IOException()).use(::readPortable)
    } catch (_: IOException) {
        throw ChatVaultException(Reason.IO)
    } catch (_: SecurityException) {
        throw ChatVaultException(Reason.IO)
    }

    override fun onBackground(elapsedRealtimeMillis: Long) = synchronized(this) {
        backgroundSince = elapsedRealtimeMillis
        for (op in pending.toList()) {
            if (op.deadline != null) continue
            if (!op.confirming) {
                op.deadline = Long.MIN_VALUE
                abandon(op)
                continue
            }
            val deadline = elapsedRealtimeMillis + CHAT_CONTINUATION_MILLIS
            op.deadline = deadline
            // At the deadline, without waiting for the user's answer.
            op.timer = scope.launch {
                delay(deadline - elapsedRealtime())
                synchronized(this@EncryptedChatVault) { if (op in pending && op.deadline == deadline) abandon(op) }
            }
        }
        relockDue(elapsedRealtimeMillis)
    }

    override fun onForeground(elapsedRealtimeMillis: Long) {
        synchronized(this) {
            relockDue(elapsedRealtimeMillis)
            // An operation back within its continuation is no longer bound by it; one past it stays expired.
            for (op in pending.toList()) {
                op.deadline = op.deadline?.takeIf { elapsedRealtimeMillis >= it }?.let { Long.MIN_VALUE }
                if (op.deadline != null) abandon(op)
            }
            backgroundSince = null
            timer?.cancel()
            timer = null
        }
        if (!loaded) scope.launch(work) { tryLoad() }
    }

    /** Revokes every open session whose relock deadline passed at [at] while in the background, then times the next. */
    private fun relockDue(at: Long) {
        val since = backgroundSince
        fun deadline(chat: Chat) = since!! + chat.stored!!.options.relock.afterMillis
        if (since != null) for (chat in chats.values) if (!chat.locked && at >= deadline(chat)) revoke(chat)
        publish()
        timer?.cancel()
        if (since == null) return
        val next = chats.values.filter { !it.locked }.minOfOrNull(::deadline) ?: return
        timer = scope.launch {
            delay(next - elapsedRealtime())
            synchronized(this@EncryptedChatVault) { relockDue(elapsedRealtime()) }
        }
    }
}
