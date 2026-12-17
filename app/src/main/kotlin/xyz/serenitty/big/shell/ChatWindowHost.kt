package xyz.serenitty.big.shell

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.runtime.RememberObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import xyz.serenitty.big.contract.CHAT_CONTINUATION_MILLIS
import xyz.serenitty.big.contract.ChatOrientation
import xyz.serenitty.big.contract.ChatWindow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Applies the window settings of the newest chat on screen to the attached activity, and FLAG_SECURE while any composed
 * chat needs it. It outlives activity recreation:
 * the next activity gets the same settings in [attach], before its content exists, and the orientation to restore.
 */
internal class ChatWindowHost {
    private var activity: Activity? = null
    private val shown = mutableListOf<EntryChatWindow>()
    private var priorOrientation: Int? = null
    /**
     * The window of the back stack's unsaved chat while it has not been saved. It outlives activity recreation, so the
     * unsaved-chat expiry works before a recreated activity has composed its navigation.
     */
    var unsavedChat: EntryChatWindow? = null

    fun attach(activity: Activity) {
        this.activity = activity
        apply()
    }

    fun detach(activity: Activity) {
        if (this.activity === activity) this.activity = null
    }

    /** The settings of the chat in [entry], which live as long as the entry; [secure] is the initial value. */
    fun windowOf(entry: ViewModelStoreOwner, secure: Boolean): EntryChatWindow = ViewModelProvider(
        entry, viewModelFactory { initializer { EntryChatWindow(this@ChatWindowHost, secure) } },
    )[EntryChatWindow::class.java]

    /** Applies [window] now, during composition, and keeps it while the returned observer stays remembered. */
    fun show(window: EntryChatWindow): RememberObserver {
        if (window !in shown) shown += window
        apply()
        return object : RememberObserver {
            override fun onRemembered() = Unit
            override fun onForgotten() = hide(window)
            override fun onAbandoned() = hide(window)
        }
    }

    // Leaving composition for recreation keeps the settings for the next activity.
    private fun hide(window: EntryChatWindow) {
        if (activity?.isChangingConfigurations == false) remove(window)
    }

    fun remove(window: EntryChatWindow) {
        if (shown.remove(window)) apply()
    }

    fun apply() {
        val activity = activity ?: return
        val top = shown.lastOrNull()
        fun flag(flag: Int, on: Boolean) = if (on) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
        // Any composed chat counts, including one still leaving in a transition while the next one enters.
        flag(WindowManager.LayoutParams.FLAG_SECURE, shown.any { it.blockCapture })
        flag(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, top?.keepOn == true)
        if (top == null) {
            priorOrientation?.let { activity.requestedOrientation = it }
            priorOrientation = null
            return
        }
        val prior = priorOrientation ?: activity.requestedOrientation.also { priorOrientation = it }
        activity.requestedOrientation = when (top.orientation) {
            ChatOrientation.UNCHANGED -> prior
            ChatOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ChatOrientation.REVERSE_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        }
    }
}

/** One chat route entry's window settings, kept in that entry's view model store. */
internal class EntryChatWindow(private val host: ChatWindowHost, secure: Boolean) : ViewModel(), ChatWindow {
    var blockCapture = secure
        private set
    var orientation = ChatOrientation.UNCHANGED
        private set
    var keepOn = false
        private set
    private val pending = MutableStateFlow(false)
    /** True while the one operation started by [continueAcrossStop] runs. */
    val continuing: StateFlow<Boolean> = pending

    override fun setSecure(secure: Boolean) { blockCapture = secure; host.apply() }
    override fun requestOrientation(orientation: ChatOrientation) { this.orientation = orientation; host.apply() }
    override fun setKeepScreenOn(keepOn: Boolean) { this.keepOn = keepOn; host.apply() }

    override suspend fun <T> continueAcrossStop(block: suspend () -> T): T {
        check(!pending.value) { "Another operation of this chat is already continuing across a stop" }
        pending.value = true
        try { return block() } finally { pending.value = false }
    }

    override fun onCleared() {
        if (host.unsavedChat === this) host.unsavedChat = null
        host.remove(this)
    }
}

/** Whether an unsaved chat must be gone at elapsed time [now] after the app stopped at [since]; see [awaitUnsavedChatExpiry]. */
internal fun unsavedChatExpired(since: Long, now: Long, continuing: Boolean) = !continuing || now >= since + CHAT_CONTINUATION_MILLIS

/**
 * Returns when an unsaved chat must be dropped after the app stopped at [since]: at once, or when its [continuing]
 * operation ends, or at the continuation deadline, whichever comes first. The timer stops while the device sleeps, so
 * check [unsavedChatExpired] again before the app shows the chat.
 */
internal suspend fun awaitUnsavedChatExpiry(since: Long, elapsedRealtime: () -> Long, continuing: StateFlow<Boolean>) {
    withTimeoutOrNull((since + CHAT_CONTINUATION_MILLIS - elapsedRealtime()).coerceAtLeast(0)) { continuing.first { !it } }
}
