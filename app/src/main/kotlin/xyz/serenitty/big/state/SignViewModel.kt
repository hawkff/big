package xyz.serenitty.big.state

import android.app.Application
import androidx.annotation.MainThread
import androidx.lifecycle.AndroidViewModel
import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import java.io.Writer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

data class RecentItem(val id: Long, val preview: String)

data class SignUiState(
    val text: String,
    val recents: List<RecentItem>,
    val ready: Boolean,
    val error: Boolean = false,
    val selectingRecent: Boolean = false,
    val selectionVersion: Long = 0,
    /** The store, one per window, whose selectRecent or displayText published the current selection; null for others. */
    val selectionOwner: Any? = null,
    val settings: SignPreferences = SignPreferences(),
    val favorites: List<RecentItem> = emptyList(),
    val decks: List<DeckInfo> = emptyList(),
    val revision: Long = 0,
    val editorVersion: Long = 0,
)

class SignViewModel @MainThread constructor(application: Application) : AndroidViewModel(application), FeatureActions {
    private val state = getSignState(application)
    val ui: StateFlow<SignUiState> = state.ui

    @MainThread
    fun edit(text: String) = state.edit(text)

    @MainThread
    fun finishEditing() = state.finishEditing()

    @MainThread
    fun show() = state.show()

    @MainThread
    fun selectRecent(id: Long) = state.selectRecent(id, owner = this)

    @MainThread
    fun retry() = state.retry()

    /** Suspends, without blocking the main thread, until accepted edits are committed; never records history. */
    suspend fun flushDraft() = ordered { flushDraft() }

    override suspend fun setPreferences(settings: SignPreferences) = ordered { setPreferences(settings) }
    override suspend fun recentText(id: Long): String = ordered { recentText(id) }
    override suspend fun favoriteText(id: Long): String = ordered { favoriteText(id) }
    override suspend fun searchRecents(query: String): List<Long> = ordered { searchRecents(query) }
    override suspend fun writeHistory(out: Writer) = ordered { writeHistory(out) }
    override suspend fun deleteRecents(ids: Set<Long>) = ordered { deleteRecents(ids) }
    override suspend fun clearSignAndRecents() = ordered { clearSignAndRecents() }
    override suspend fun pin(text: String) = ordered { pin(text) }
    override suspend fun unpin(id: Long) = ordered { unpin(id) }
    override suspend fun deck(id: Long): SignDeck = ordered { deck(id) }
    override suspend fun saveDeck(id: Long?, deck: SignDeck) = ordered { saveDeck(id, deck) }
    override suspend fun deleteDeck(id: Long) = ordered { deleteDeck(id) }
    override suspend fun displayText(text: String) = ordered { display(this@SignViewModel) { text } }

    internal suspend fun displayPinned(id: Long, isCurrent: suspend () -> Boolean) = ordered {
        display(this@SignViewModel) {
            val text = favoriteText(id)
            check(isCurrent()) { "The widget selection changed." }
            text
        }
    }

    override suspend fun exportBackup(includeContent: Boolean): SignBackup = ordered { exportBackup(includeContent) }
    override suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long) =
        ordered { restoreBackup(backup, expectedRevision) }

    private suspend inline fun <T> ordered(crossinline action: suspend SignState.() -> T): T =
        withContext(Dispatchers.Main.immediate) { state.action() }

    private companion object {
        private var signState: SignState? = null

        // Finishing an activity must not cancel its accepted edits or submissions.
        @MainThread
        fun getSignState(application: Application): SignState = signState ?: SignState(
            signDao(application), CoroutineScope(Dispatchers.Main.immediate),
        ).also { signState = it }
    }
}
