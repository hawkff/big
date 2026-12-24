package xyz.serenitty.big.chat

import android.net.Uri
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.CHAT_ZOOM_RANGE
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatOrientation
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatSummary
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.ChatWindow
import xyz.serenitty.big.contract.UnlockedChat
import xyz.serenitty.big.contract.isOpen
import xyz.serenitty.big.contract.isValid
import xyz.serenitty.big.contract.withinLimits
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Unsaved messages, drafts and turns live only here, in memory; a saved chat's plaintext only while its session is
 * open. [window] belongs to the same route entry, so it lives exactly as long as this view model. With [importFrom], the
 * route imports that portable file and then shows the new chat, locked.
 */
internal class ChatSession(
    id: Long?,
    private val vault: ChatVault,
    private var window: ChatWindow,
    private val importFrom: Uri? = null,
) : ViewModel() {
    var savedId by mutableStateOf(id)
        private set
    var unsaved by mutableStateOf(
        if (id == null && importFrom == null) ChatTranscript("", emptyMap(), emptyMap(), emptyList(), 1f) else null,
    )
        private set
    /** True until the picked file became a saved chat. */
    val importing get() = importFrom != null && savedId == null
    private var importStarted = false
    // Set once the route is gone; prompts asked for afterwards are refused.
    private var closed = false
    // A message being stored; sending it again waits for the outcome instead of storing it twice.
    private var sending = false
    /** Where each face-to-face composer's selection was, so it survives its pane moving to the other end. */
    var faceSelections = emptyMap<ChatSide, TextRange>()
    var open by mutableStateOf<UnlockedChat?>(null)
        private set
    /** The whole chat's zoom, live during a pinch; stored with the transcript when the pinch ends. */
    var zoom by mutableFloatStateOf(1f)
        private set
    var turns by mutableStateOf(ChatTurns())
        private set
    var draft by mutableStateOf("")
    var faceDrafts by mutableStateOf(emptyMap<ChatSide, String>())
    var showTimes by mutableStateOf(false)
    /** The message shown full screen as a sign; looked up in the visible transcript, so a relock hides it. */
    var signMessageId by mutableStateOf<Long?>(null)
    /** True while a vault call that may prompt runs. */
    var busy by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Reason?>(null)
    var notice by mutableStateOf<Int?>(null)
    var passphraseRequest by mutableStateOf<CompletableDeferred<CharArray>?>(null)
        private set
    /** FLAG_SECURE for this chat: off by default while unsaved, the chat's own option once saved. */
    var secure by mutableStateOf(id != null || importFrom != null)
        private set
    // The user's Block screenshots choice while unsaved, which saving keeps; saving turns it on otherwise.
    private var chosenSecure: Boolean? = null
    /** The last deleted message and its position, offered for Undo until the next delete or a relock. */
    var deletedMessage by mutableStateOf<IndexedValue<ChatMessage>?>(null)
    private var faceBaseRotation = Surface.ROTATION_0
    // Saved chats store one edit at a time, each built on the transcript the previous one stored.
    private val writes = Mutex()

    init {
        // In the view model scope, so a relock while the app is in the background drops the plaintext at once.
        viewModelScope.launch {
            vault.summaries.collect { chats -> if (open?.let(chats::isOpen) == false) revoked() }
        }
    }

    fun transcript(summaries: List<ChatSummary>): ChatTranscript? =
        if (savedId == null) unsaved else open?.takeIf(summaries::isOpen)?.transcript

    /** Re-applies this chat's window settings, for example to a new [window] instance. */
    fun attach(window: ChatWindow) {
        this.window = window
        window.setKeepScreenOn(true)
        window.setSecure(secure)
        window.requestOrientation(turns.faceSelected?.let { orientationFacing(it, turns.viewer, faceBaseRotation) } ?: ChatOrientation.UNCHANGED)
    }

    fun send() = submit(turns.speaker, draft) { if (draft == it) draft = "" }

    fun sendFace(side: ChatSide) = submit(side, faceDrafts[side].orEmpty()) {
        if (faceDrafts[side] == it) faceDrafts = faceDrafts - side
    }

    // The speaker is captured now; only a stored message advances the turn.
    private fun submit(side: ChatSide, text: String, clear: (String) -> Unit) {
        if (text.isBlank() || sending) return
        sending = true
        // A Pass or mode change made while the message was stored is newer than the turn it would advance.
        val turnsAtSend = turns
        edit({ it.withMessage(side, text, System.currentTimeMillis()) }, onDone = { sending = false }) {
            clear(text)
            if (turns == turnsAtSend) turns = turns.sent(side)
        }
    }

    fun setSpeaker(side: ChatSide) { turns = turns.copy(speaker = side) }
    fun setAutoAlternate(on: Boolean) { turns = turns.copy(autoAlternate = on) }
    fun pass() { turns = turns.passTo(turns.viewer.other) }

    /** [rotation] is the display's Surface rotation now; the holder's pane starts at the bottom. */
    fun setFaceToFace(on: Boolean, rotation: Int) {
        faceBaseRotation = if (rotation == Surface.ROTATION_180) Surface.ROTATION_180 else Surface.ROTATION_0
        turns = turns.faceToFace(on)
        window.requestOrientation(if (on) orientationFacing(turns.viewer, turns.viewer, faceBaseRotation) else ChatOrientation.UNCHANGED)
    }

    fun selectFace(side: ChatSide) {
        turns = turns.select(side)
        window.requestOrientation(orientationFacing(side, turns.viewer, faceBaseRotation))
    }

    fun bottomFaceSide(rotation: Int) = bottomSide(turns.viewer, faceBaseRotation, rotation)

    /**
     * The screen did not turn for the selected side, so that side takes the phone instead. Their draft joins what the
     * composer already held, so neither is hidden.
     */
    fun faceTurnRefused() {
        val side = turns.faceSelected ?: return
        draft = listOf(draft, faceDrafts[side].orEmpty()).filter { it.isNotBlank() }.joinToString("\n")
        faceDrafts = faceDrafts - side
        turns = turns.passTo(side)
        window.requestOrientation(ChatOrientation.UNCHANGED)
        notice = R.string.chat_turn_refused
    }

    fun changeSpeaker(id: Long) = edit({ it.withSpeakerChanged(id) })
    fun deleteMessage(id: Long) {
        var removed: IndexedValue<ChatMessage>? = null
        edit({ transcript ->
            removed = transcript.messages.withIndex().find { it.value.id == id }
            transcript.without(id)
        }) { deletedMessage = removed }
    }

    /**
     * Puts [removed] back where it was; a message sent since may have taken its ID. Only while [removed] is still the
     * one offered: a relock or a newer delete withdraws it.
     */
    fun undoDelete(removed: IndexedValue<ChatMessage>) {
        if (deletedMessage !== removed) return
        deletedMessage = null
        edit({ transcript ->
            val messages = transcript.messages
            val message = if (messages.none { it.id == removed.value.id }) removed.value else removed.value.copy(id = transcript.nextMessageId())
            transcript.copy(messages = messages.toMutableList().apply { add(removed.index.coerceAtMost(size), message) })
        })
    }

    fun zoomBy(factor: Float) { zoom = (zoom * factor).coerceIn(CHAT_ZOOM_RANGE) }
    fun commitZoom() = edit({ it.copy(zoom = zoom) })

    /** Saved chats only accept a nonblank title; a blank one keeps the old title. */
    fun rename(title: String, names: Map<ChatSide, String?>) = edit({
        it.copy(title = title.trim().ifEmpty { it.title }, names = names.mapValues { (_, name) -> name?.trim()?.ifEmpty { null } })
    })

    fun setColor(side: ChatSide, color: Int?) = edit({ it.copy(colors = it.colors + (side to color)) })

    /** [onDone] runs once the edit was stored or refused. */
    private fun edit(transform: (ChatTranscript) -> ChatTranscript, onDone: () -> Unit = {}, onStored: () -> Unit = {}) {
        if (savedId == null) {
            try {
                // Saving takes the transcript as it was when it started.
                val next = transform(unsaved ?: return)
                if (busy) return
                if (accepts(next, saved = false)) {
                    unsaved = next
                    onStored()
                }
            } finally {
                onDone()
            }
            return
        }
        viewModelScope.launch {
            try {
                editSaved(transform, onStored)
            } finally {
                onDone()
            }
        }
    }

    /** Whether [next] may replace the transcript; one past the limits is reported. */
    private fun accepts(next: ChatTranscript, saved: Boolean): Boolean {
        if (next.isValid(saved)) return true
        if (!next.withinLimits()) failure = Reason.TOO_LARGE
        return false
    }

    private suspend fun editSaved(transform: (ChatTranscript) -> ChatTranscript, onStored: () -> Unit) {
        writes.withLock {
            val chat = open ?: return@withLock
            val next = transform(chat.transcript)
            if (!accepts(next, saved = true)) return@withLock
            try {
                vault.save(chat.id, chat.session, next)
            } catch (e: ChatVaultException) {
                failure = e.reason
                return@withLock
            }
            // A relock during the save keeps nothing of it, such as a deleted message offered for Undo.
            val still = open?.takeIf { it.session == chat.session } ?: return@withLock
            open = still.copy(transcript = next)
            onStored()
        }
    }

    fun setBlockScreenshots(block: Boolean) {
        if (savedId != null) return updateOptions { it.copy(blockScreenshots = block) }
        chosenSecure = block
        applySecure(block)
    }

    fun setRelock(relock: ChatOptions.Relock) = updateOptions { it.copy(relock = relock) }

    private fun updateOptions(transform: (ChatOptions) -> ChatOptions) {
        viewModelScope.launch {
            writes.withLock {
                val chat = open ?: return@withLock
                val options = transform(chat.options)
                // Protection goes on before the vault stores it, and off only after; a failure keeps the stored option.
                if (options.blockScreenshots) applySecure(true)
                try {
                    vault.update(chat.id, chat.session, options)
                } catch (e: ChatVaultException) {
                    open?.let { applySecure(it.options.blockScreenshots) }
                    failure = e.reason
                    return@withLock
                }
                open = open?.takeIf { it.session == chat.session }?.copy(options = options)
                applySecure(open?.options?.blockScreenshots ?: true)
            }
        }
    }

    private fun applySecure(block: Boolean) {
        secure = block
        window.setSecure(block)
    }

    fun unlock(auth: ChatAuthenticator) = prompting {
        show(opening { vault.unlock(checkNotNull(savedId), guarded(auth)) })
    }

    /** Starts the import once per route; [importChat] retries it. */
    fun startImport(auth: ChatAuthenticator) {
        if (!importing || importStarted) return
        importStarted = true
        importChat(auth)
    }

    /** Reads the picked file into a new saved chat, which stays locked; the vault asks for the passphrase and device. */
    fun importChat(auth: ChatAuthenticator) = prompting {
        savedId = window.continueAcrossStop { vault.import(checkNotNull(importFrom), guarded(auth)) }
        notice = R.string.chat_imported
    }

    /**
     * Runs a vault call that opens a session. Closing the route cancels it, and the vault then opens nothing for it, or
     * locks what it already opened: a closed route never holds a session or revokes a newer window's.
     */
    private suspend fun opening(call: suspend () -> UnlockedChat): UnlockedChat = window.continueAcrossStop(call)

    /** [auth] for this route: closing it ends any prompt still open, and a closed route asks for nothing more. */
    private fun guarded(auth: ChatAuthenticator) = object : ChatAuthenticator {
        override suspend fun confirmDevice(cipher: Cipher?) = prompt { auth.confirmDevice(cipher) }
        override suspend fun passphrase() = prompt { auth.passphrase() }
    }

    // Prompts run in the vault operation's own job: a closed route, a deadline or a cancelled operation ends them.
    private suspend fun <T> prompt(ask: suspend () -> T): T {
        if (closed) throw ChatVaultException(Reason.CANCELLED)
        return ask()
    }

    /**
     * [onSaved] gets the new ID before the continuation ends, so a shell that drops unsaved chats after a stop already
     * sees this one as saved.
     */
    fun save(title: String, auth: ChatAuthenticator, onSaved: (Long) -> Unit) = prompting {
        val transcript = checkNotNull(unsaved).copy(title = title.trim(), zoom = zoom)
        // The save dialog accepts only valid titles; anything else would make the vault reject the transcript outright.
        if (!accepts(transcript, saved = true)) return@prompting
        val options = ChatOptions(blockScreenshots = chosenSecure ?: true, relock = ChatOptions.Relock.IMMEDIATE)
        val chat = opening { vault.create(transcript, options, guarded(auth)).also { onSaved(it.id) } }
        savedId = chat.id
        unsaved = null
        show(chat)
    }

    /** Only for the open [session] the dialog was shown for; a relock since fails it with LOCKED. */
    fun setPassphrase(session: Long, passphrase: CharArray, auth: ChatAuthenticator) = prompting {
        // Only the ID and session number wait through the prompt, never the transcript.
        val id = open?.takeIf { it.session == session }?.id
        if (id == null) {
            passphrase.fill('\u0000')
            throw ChatVaultException(Reason.LOCKED)
        }
        window.continueAcrossStop { vault.setPassphrase(id, session, passphrase, guarded(auth)) }
        open = open?.takeIf { it.session == session }?.copy(hasPassphrase = true)
        notice = R.string.chat_passphrase_set
    }

    fun clearPassphrase(session: Long, auth: ChatAuthenticator) = prompting {
        val id = open?.takeIf { it.session == session }?.id ?: throw ChatVaultException(Reason.LOCKED)
        window.continueAcrossStop { vault.clearPassphrase(id, session, guarded(auth)) }
        open = open?.takeIf { it.session == session }?.copy(hasPassphrase = false)
        notice = R.string.chat_passphrase_cleared
    }

    /** [destination] was picked before; the vault asks for the device and the passphrase itself. */
    fun export(destination: Uri, auth: ChatAuthenticator) = prompting {
        window.continueAcrossStop { vault.export(checkNotNull(savedId), destination, guarded(auth)) }
        notice = R.string.chat_exported
    }

    fun delete(onDeleted: () -> Unit) = prompting {
        vault.delete(checkNotNull(savedId))
        onDeleted()
    }

    /** Asks for a passphrase in this chat's dialog; dismissing it cancels the vault call. */
    suspend fun askPassphrase(): CharArray {
        val request = CompletableDeferred<CharArray>()
        passphraseRequest = request
        try {
            return request.await()
        } finally {
            if (passphraseRequest === request) passphraseRequest = null
        }
    }

    // Protect the window before the transcript renders, and only publish a session that is still open. The chat's option
    // applies even then, for example to a chat that was saved while the app was stopped and relocked at once.
    private fun show(chat: UnlockedChat) {
        applySecure(chat.options.blockScreenshots)
        if (!vault.summaries.value.isOpen(chat)) throw ChatVaultException(Reason.LOCKED)
        zoom = chat.transcript.zoom
        failure = null
        open = chat
    }

    // Drafts of a saved chat are its plaintext too.
    private fun revoked() {
        open = null
        signMessageId = null
        deletedMessage = null
        draft = ""
        faceDrafts = emptyMap()
        faceSelections = emptyMap()
        if (turns.faceSelected != null) setFaceToFace(false, Surface.ROTATION_0)
    }

    private fun prompting(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: ChatVaultException) { failure = e.reason }
            finally { busy = false }
        }
    }

    // Only this window's own session: a later unlock in another window revoked ours and owns the chat now.
    override fun onCleared() {
        closed = true
        open?.let { vault.lockIfSession(it.id, it.session) }
    }
}
