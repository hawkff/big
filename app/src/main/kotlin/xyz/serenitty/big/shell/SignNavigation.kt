package xyz.serenitty.big.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.platform.Entry
import xyz.serenitty.big.state.SignUiState
import xyz.serenitty.big.state.SignViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class SignNavigation : ViewModel() {
    var deck by mutableStateOf<SignDeck?>(null)
        private set
    var initialDisplay by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set
    /** The shell pops back to the sign route while this is set, then calls [consumeSignRequest]. */
    var signRequested by mutableStateOf(false)
        private set
    var historyOpen by mutableStateOf(false)
    var pendingPreferences by mutableStateOf<SignPreferences?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var invalidShare by mutableStateOf(false)
        private set
    val chatWindow = ChatWindowHost()
    /** The shell replaces the back stack above the editor with a fresh unsaved chat, then calls [consumeNewChatRequest]. */
    var newChatRequested by mutableStateOf(false)
        private set
    /** Set when leaving the app drops the unsaved chat, so its exit transition on return shows nothing. */
    var chatDiscarded by mutableStateOf(false)
    private var sharesInFlight by mutableIntStateOf(0)
    /**
     * True from the moment a share arrives until its write finishes or is dropped. A share held by a save
     * error does not count, so screens it would block keep working and report their own errors.
     */
    val shareIncoming get() = sharesInFlight > 0 && ui?.value?.error != true
    private data class PendingShare(val text: String, val epoch: Long)
    private val shares = Channel<PendingShare>(capacity = 8)
    private var epoch = 0L
    private var quickReplyToken = 0L
    private var ui: StateFlow<SignUiState>? = null
    private lateinit var showPinned: suspend (Entry.ShowPinned) -> Unit
    private var beforeDisplay: suspend () -> Unit = {}
    // Display writes this class started that have not returned; the store finishes them in order.
    private var displaysInFlight = 0
    // The oldest in-flight display writes, requested before the newest editor request, must not present.
    private var heldDisplays = 0
    private var editorWinsThrough = Long.MIN_VALUE

    /** [beforeDisplay] finishes right before each display write starts. */
    fun attach(
        ui: StateFlow<SignUiState>, actions: FeatureActions, restored: Boolean,
        beforeDisplay: suspend () -> Unit = {},
        showPinned: suspend (Entry.ShowPinned) -> Unit = { error("No widget handler") },
    ) {
        if (this.ui != null) return
        this.ui = ui
        this.showPinned = showPinned
        this.beforeDisplay = beforeDisplay
        // Saved state with a new ViewModel means the process died; the restored route can predate a share committed before.
        if (restored) signRequested = true
        var selection = ui.value.selectionVersion
        var editor = ui.value.editorVersion
        viewModelScope.launch {
            ui.collect { state ->
                if (state.editorVersion != editor) openSign(false)
                // Another window's selection, such as a share it wrote, updates the shared sign but presents only there.
                else if (state.selectionVersion != selection && (state.selectionOwner == null || state.selectionOwner === actions) &&
                    heldDisplays == 0 && state.selectionVersion > editorWinsThrough
                ) {
                    openSign(true)
                }
                editor = state.editorVersion
                selection = state.selectionVersion
            }
        }
        viewModelScope.launch {
            for (share in shares) try {
                ui.first { it.ready && !it.error }
                if (share.epoch == epoch) display({ share.epoch == epoch }) { actions.displayText(share.text) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { sharesInFlight-- }
        }
    }

    fun deliver(entry: Entry) {
        when (entry) {
            Entry.Ignore -> Unit
            Entry.Invalid -> invalidShare = true
            Entry.OpenEditor -> {
                // An explicit open supersedes shares that have not reached the store yet.
                supersedePendingInput()
                while (shares.tryReceive().isSuccess) sharesInFlight--
                openSign(false)
            }
            Entry.NewChat -> {
                supersedePendingInput()
                while (shares.tryReceive().isSuccess) sharesInFlight--
                // A share already writing must not reopen the sign over the new chat when it lands.
                heldDisplays = displaysInFlight
                historyOpen = false
                newChatRequested = true
            }
            is Entry.Show -> {
                historyOpen = false
                // Earlier shares still write in order; only a favorite still loading gives way.
                supersedeFavorite()
                if (shares.trySend(PendingShare(entry.text, epoch)).isSuccess) sharesInFlight++ else failed = true
            }
            is Entry.ShowPinned -> {
                supersedePendingInput()
                showWhenReady { showPinned(entry) }
            }
        }
    }

    fun changePreferences(sign: SignViewModel, settings: SignPreferences) {
        pendingPreferences = settings
        viewModelScope.launch {
            try { sign.setPreferences(settings) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { if (pendingPreferences === settings) pendingPreferences = null }
        }
    }

    /** Drops a favorite or share that has not reached the store; call before applying any newer user input. */
    fun supersedePendingInput() {
        supersedeFavorite()
        epoch++
    }

    /** Drops only a favorite whose text is still loading, for example when the user opens another screen. */
    fun supersedeFavorite() { quickReplyToken++ }

    /** Runs a history row's action only while the sheet is open, so taps that land after it closed are dropped. */
    fun fromHistory(action: () -> Unit) {
        if (!historyOpen) return
        historyOpen = false
        action()
    }

    /** Puts a favorite in the editor with [edit], or shows it when [show] is true, unless newer input arrived meanwhile. */
    fun quickReply(actions: FeatureActions, id: Long, show: Boolean, edit: (String) -> Unit) {
        historyOpen = false
        val token = ++quickReplyToken
        viewModelScope.launch {
            try {
                val text = actions.favoriteText(id)
                if (token != quickReplyToken) return@launch
                if (show) display({ token == quickReplyToken }) { actions.displayText(text) } else edit(text)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (token == quickReplyToken) failed = true }
        }
    }

    /** Shows [text] that a screen has already loaded, unless newer sign input arrives before the write. */
    fun showText(actions: FeatureActions, text: String) = showWhenReady { actions.displayText(text) }

    private fun showWhenReady(write: suspend () -> Unit) {
        historyOpen = false
        val token = ++quickReplyToken
        viewModelScope.launch {
            try {
                ui?.first { it.ready || it.error }
                if (token == quickReplyToken) display({ token == quickReplyToken }, write)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (token == quickReplyToken) failed = true }
        }
    }

    /**
     * Starts [write] if it is still [wanted] once earlier work has finished. An editor request
     * made before the write returns keeps the editor open.
     */
    private suspend fun display(wanted: () -> Boolean, write: suspend () -> Unit) {
        beforeDisplay()
        // Newer input, such as Open App or another share, may have arrived while removals finished.
        if (!wanted()) return
        historyOpen = false
        displaysInFlight++
        try {
            write()
        } finally {
            displaysInFlight--
            if (heldDisplays > 0 && --heldDisplays == 0) editorWinsThrough = ui?.value?.selectionVersion ?: Long.MIN_VALUE
        }
    }

    fun openHistory() {
        supersedeFavorite()
        historyOpen = true
    }

    fun dismissError() { failed = false; invalidShare = false }
    fun consumeSignRequest() { signRequested = false }
    fun consumeNewChatRequest() { newChatRequested = false }
    fun openSign(display: Boolean, play: SignDeck? = null) {
        if (!display) {
            // Returning to the editor is newer input than anything not yet written.
            supersedePendingInput()
            heldDisplays = displaysInFlight
        }
        initialDisplay = display
        deck = play
        historyOpen = false
        signRequested = true
        generation++
    }
}
