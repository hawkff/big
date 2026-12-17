package xyz.serenitty.big.contract

import android.net.Uri
import javax.crypto.Cipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** Who said a message, independent of who is holding the phone. */
@Serializable
enum class ChatSide { A, B }

/** [id] is unique within its transcript; it is the chat list's item key. */
@Serializable
data class ChatMessage(val id: Long, val side: ChatSide, val text: String, val sentAtMillis: Long)

/**
 * Everything a saved chat encrypts. [title] is empty until the chat is saved. A null name or color means the side's
 * default ("You" / "Them" and the theme's bubble color). [zoom] stays in [CHAT_ZOOM_RANGE].
 */
@Serializable
data class ChatTranscript(
    val title: String,
    val names: Map<ChatSide, String?>,
    val colors: Map<ChatSide, Int?>,
    val messages: List<ChatMessage>,
    val zoom: Float,
)

@Serializable
data class ChatOptions(val blockScreenshots: Boolean, val relock: Relock) {
    /** How long a saved chat may stay unlocked while the app is in the background. */
    @Serializable
    enum class Relock(val afterMillis: Long) { IMMEDIATE(0), ONE_MINUTE(60_000), FIVE_MINUTES(300_000) }
}

/**
 * A list row. Times are epoch milliseconds. [title] is null while the chat is locked and also while it blocks
 * screenshots, so a window without FLAG_SECURE (the library, a second window) never shows a protected title.
 * [session] changes whenever the chat locks or unlocks; see [isOpen].
 */
data class ChatSummary(
    val id: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val locked: Boolean,
    val title: String?,
    val session: Long,
)

/** A saved chat that [ChatVault.create] or [ChatVault.unlock] opened. It is valid only while [isOpen] holds. */
data class UnlockedChat(
    val id: Long,
    val session: Long,
    val transcript: ChatTranscript,
    val options: ChatOptions,
    val hasPassphrase: Boolean,
)

/** Render [chat]'s plaintext only while this holds; a lock, relock or delete revokes it, even mid-operation. */
fun List<ChatSummary>.isOpen(chat: UnlockedChat): Boolean = any { it.id == chat.id && !it.locked && it.session == chat.session }

const val CHAT_MAX_MESSAGES = 10_000
const val CHAT_MAX_TRANSCRIPT_BYTES = 4 * 1024 * 1024
val CHAT_ZOOM_RANGE = 0.5f..3f

/**
 * Cap on an encoded transcript, a ciphertext record and a portable file. Readers reject larger input before decoding
 * it. kotlinx JSON of any transcript within the limits stays below it: at most 6 bytes per text byte when escaped,
 * plus about 100 bytes per message.
 */
const val CHAT_MAX_ENCODED_BYTES = 32 * 1024 * 1024

/** How long one operation whose own prompt stopped the app, such as credential confirmation, may still finish. */
const val CHAT_CONTINUATION_MILLIS = 60_000L

/** UTF-8 size of the title, names and message texts, which [CHAT_MAX_TRANSCRIPT_BYTES] limits. */
fun ChatTranscript.textBytes(): Long =
    (listOf(title) + names.values.filterNotNull() + messages.map { it.text }).sumOf { it.toByteArray().size.toLong() }

/** Size limits shared by the composer, storage, export and import; exceeding them is [ChatVaultException.Reason.TOO_LARGE]. */
fun ChatTranscript.withinLimits(): Boolean = messages.size <= CHAT_MAX_MESSAGES && textBytes() <= CHAT_MAX_TRANSCRIPT_BYTES

/**
 * Within limits, zoom in range, unique message IDs and text that is valid UTF-16, which UTF-8 stores unchanged; a
 * [saved] transcript also needs a nonblank title. The vault rejects an invalid transcript from the UI with
 * IllegalArgumentException and from a file as CORRUPT.
 */
fun ChatTranscript.isValid(saved: Boolean): Boolean =
    withinLimits() && zoom in CHAT_ZOOM_RANGE && messages.mapTo(HashSet()) { it.id }.size == messages.size &&
        (!saved || title.isNotBlank()) &&
        (listOf(title) + names.values.filterNotNull() + messages.map { it.text }).all { it.isWellFormedUtf16() }

/** No unpaired surrogate, so UTF-8 stores the text unchanged. */
fun String.isWellFormedUtf16(): Boolean {
    var i = 0
    while (i < length) {
        val c = this[i]
        if (Character.isHighSurrogate(c)) {
            if (i + 1 >= length || !Character.isLowSurrogate(this[i + 1])) return false
            i += 2
        } else {
            if (Character.isLowSurrogate(c)) return false
            i++
        }
    }
    return true
}

class ChatVaultException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason {
        /** The user dismissed a prompt, or its continuation deadline passed. */
        CANCELLED,
        /** Saving needs a secure screen lock. */
        NO_SECURE_LOCK,
        /** Removing the screen lock invalidated the device key. The chat is kept, never reset. */
        KEY_INVALIDATED,
        WRONG_PASSPHRASE,
        /** Stored or imported data failed authentication or validation, including unknown file versions. */
        CORRUPT,
        /** The transcript or file exceeds the chat limits. */
        TOO_LARGE,
        /** The session was locked, relocked or replaced; unlock the chat again. */
        LOCKED,
        /** The chat was deleted. */
        NOT_FOUND,
        /** Only chats with a passphrase can be exported. */
        NOT_EXPORTABLE,
        /** Reading or writing the chosen document failed. */
        IO,
    }
}

/**
 * The user-facing steps a vault operation may need. Each suspends until the user answers and throws
 * [ChatVaultException] with [ChatVaultException.Reason.CANCELLED] if they dismiss it.
 */
interface ChatAuthenticator {
    /**
     * Confirms the device credential or a strong biometric. Pass the Keystore [cipher] for a per-use key and get it
     * back authenticated, or pass null to confirm the credential for a time-bound key and get null back.
     */
    suspend fun confirmDevice(cipher: Cipher?): Cipher?

    /** Asks for the passphrase of the chat or file being opened. The vault clears the array after use. */
    suspend fun passphrase(): CharArray
}

/**
 * Saved chats, encrypted at rest. Failures are [ChatVaultException]s. Each [unlock] opens a new session that revokes
 * the chat's previous one, so only one window shows a chat at a time. [save] and [update] check their session before
 * they start and again before they commit; [setPassphrase] and [clearPassphrase] need it only to start.
 *
 * Pending operations: anything that may wait for the user. An explicit [lock] or a key wrap change (a passphrase set,
 * replaced or cleared) fails the chat's pending operations with LOCKED, and [delete] with NOT_FOUND, so an unlock
 * started before a passphrase change never accepts the old passphrase.
 *
 * Relock: the shell reports every app stop. Each unlocked chat relocks at its [ChatOptions.relock] deadline on a timer,
 * rechecked on [onForeground]; no prompt extends it. A pending operation waiting in [ChatAuthenticator.confirmDevice]
 * when the app stops, such as credential confirmation on API 26-29, may still finish within [CHAT_CONTINUATION_MILLIS]
 * of the stop; any other pending operation, including one waiting for a passphrase, fails with CANCELLED. A
 * passphrase change that finishes so still commits after its chat relocked; it publishes nothing.
 *
 * Cancelling [create] or [unlock] before it opens a session opens none and revokes no other window's; cancelling it
 * after locks that session again, so a caller that has gone never leaves a chat open.
 */
interface ChatVault {
    /** Every saved chat, most recently updated first. */
    val summaries: StateFlow<List<ChatSummary>>

    /** Saves an unsaved chat; [transcript] must be [isValid] with `saved = true`. The new chat is unlocked. */
    suspend fun create(transcript: ChatTranscript, options: ChatOptions, auth: ChatAuthenticator): UnlockedChat
    suspend fun unlock(id: Long, auth: ChatAuthenticator): UnlockedChat
    suspend fun save(id: Long, session: Long, transcript: ChatTranscript)
    suspend fun update(id: Long, session: Long, options: ChatOptions)
    /** Works on locked chats too, including ones whose key was invalidated. */
    suspend fun delete(id: Long)
    /** Revokes the session and forgets the chat's key and transcript in memory. */
    fun lock(id: Long)
    /** [lock], but only while [session] is still the chat's open session, checked and locked in one step. */
    fun lockIfSession(id: Long, session: Long)
    /** Adds or replaces the passphrase. The device-only wrap is replaced, never kept beside the passphrase wrap. */
    suspend fun setPassphrase(id: Long, session: Long, passphrase: CharArray, auth: ChatAuthenticator)
    suspend fun clearPassphrase(id: Long, session: Long, auth: ChatAuthenticator)
    /**
     * Writes a passphrase chat to [destination] in the portable format. Pick [destination] first; the chat may be
     * locked, and this asks for the device and the passphrase itself.
     */
    suspend fun export(id: Long, destination: Uri, auth: ChatAuthenticator)
    /** Reads a portable file, rewraps it for this device and returns the new chat's ID; the chat stays locked. */
    suspend fun import(source: Uri, auth: ChatAuthenticator): Long

    /** No activity of the app is started any more; times are SystemClock.elapsedRealtime(). */
    fun onBackground(elapsedRealtimeMillis: Long)
    /** May arrive without a preceding [onBackground], for example on first start. */
    fun onForeground(elapsedRealtimeMillis: Long)
}

/** Non-sensitive columns of a stored chat. */
data class ChatRecordInfo(val id: Long, val createdAt: Long, val updatedAt: Long)

/**
 * One stored chat. [ciphertext] holds the transcript and options; [keyWrap] is the chat key's single wrap (device, or
 * device over passphrase). Both are opaque to storage and at most [CHAT_MAX_ENCODED_BYTES] each.
 */
class ChatRecord(val info: ChatRecordInfo, val ciphertext: ByteArray, val keyWrap: ByteArray)

/**
 * Storage for saved chats, implemented by state in the app's one database and used only by the vault. Nothing in it
 * needs a per-chat prompt, so the widget and sign store open the database without one.
 */
interface ChatRecords {
    /** Every record's metadata, most recently updated first. */
    val metadata: Flow<List<ChatRecordInfo>>
    /** A record whose stored parts are incomplete reads with an empty key wrap and ciphertext, which do not open. */
    suspend fun read(id: Long): ChatRecord?
    /** Only the record's key wrap, without reading its ciphertext; empty if its stored parts are incomplete. */
    suspend fun keyWrap(id: Long): ByteArray?
    /**
     * Inserts a record under a vault-chosen positive [id] so the ciphertext can bind that ID before the first write.
     * Returns false, writing nothing, if [id] is already taken; the vault then picks another. updatedAt starts equal to
     * [createdAt].
     */
    suspend fun insert(id: Long, createdAt: Long, ciphertext: ByteArray, keyWrap: ByteArray): Boolean
    /** Replaces ciphertext and key wrap together in one transaction; false if the record is gone. */
    suspend fun replace(id: Long, updatedAt: Long, ciphertext: ByteArray, keyWrap: ByteArray): Boolean
    suspend fun delete(id: Long)
}

enum class ChatOrientation { UNCHANGED, PORTRAIT, REVERSE_PORTRAIT }

/**
 * The shell's window settings for one chat route entry. They survive activity recreation and are applied to the new
 * window before its first frame; leaving the chat restores the window.
 */
interface ChatWindow {
    /** FLAG_SECURE, which also blanks the recents thumbnail. Saved chats open with it on. */
    fun setSecure(secure: Boolean)
    /** [ChatOrientation.UNCHANGED] restores the orientation the app requested before the chat opened. */
    fun requestOrientation(orientation: ChatOrientation)
    fun setKeepScreenOn(keepOn: Boolean)

    /**
     * Runs one operation whose own prompt may stop the app, such as saving with credential confirmation on API 26-29.
     * An unsaved chat is kept while it runs, for at most [CHAT_CONTINUATION_MILLIS] after the stop. Only one may run
     * at a time. Never wrap a document picker: pick before unlocking or authenticating.
     */
    suspend fun <T> continueAcrossStop(block: suspend () -> T): T
}
