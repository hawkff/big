package xyz.serenitty.big.state

import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import java.io.Writer
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

// A draft batch is due this long after its first edit, so typing writes a few times a second at most and
// process death loses less than half a second of typing. Later keystrokes and earlier work do not extend it.
internal const val DRAFT_BATCH_MILLIS = 400L

// Calls and the worker share the main thread; only the store runs off it.
internal class SignState(private val store: SignStore, private val scope: CoroutineScope) : FeatureActions {
    private sealed interface Command {
        /** Adjacent edits update the newest queued draft until it is due or followed by another command. */
        class Draft(var text: String) : Command {
            var due = false
        }
        /** Completes after every earlier command, including pending drafts, has committed. */
        class Flush : Command {
            val done = CompletableDeferred<Unit>()
        }
        data class Recent(val text: String, val autoGeneration: Long?) : Command
        data class Select(val id: Long, val owner: Any?) : Command
        class Request(val run: suspend () -> Unit, val reject: (Exception) -> Unit) : Command
    }

    private val mutableUi = MutableStateFlow(SignUiState(DEFAULT_SIGN_TEXT, emptyList(), ready = false))
    val ui = mutableUi.asStateFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    // Coalesce only adjacent drafts: an intervening request is an ordering barrier.
    private val commands = ArrayDeque<Command>()
    private var pendingSelections = 0
    private var editedBeforeLoad = false
    private var draftEdited = false
    private var editGeneration = 0L
    private var suppressedAutoRecord: Long? = null
    private var persistedText: String? = null

    init {
        wake.trySend(Unit)
        scope.launch {
            for (signal in wake) {
                if (ui.value.error) continue
                try {
                    persist()
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    val rejected = commands.filter { it is Command.Request || it is Command.Select }
                    commands.removeAll { it is Command.Request || it is Command.Select }
                    mutableUi.update { it.copy(error = true) }
                    for (command in rejected) {
                        when (command) {
                            is Command.Request -> command.reject(failure)
                            is Command.Select -> endSelection()
                            else -> Unit
                        }
                    }
                    // A flush stays queued as an ordering barrier for retry, but its waiter learns of the failure.
                    commands.forEach { if (it is Command.Flush) it.done.completeExceptionally(failure) }
                }
            }
        }
    }

    fun edit(text: String) {
        val state = ui.value
        if (state.selectingRecent) return
        if (!state.ready) editedBeforeLoad = true
        if (state.text == text) {
            if (!state.ready && commands.isEmpty()) queueDraft(text)
            return
        }
        editGeneration++
        draftEdited = true
        mutableUi.update { it.copy(text = text) }
        queueDraft(text)
    }

    private fun queueDraft(text: String) {
        val pending = commands.lastOrNull()
        if (pending is Command.Draft) {
            pending.text = text
            return
        }
        val draft = Command.Draft(text)
        enqueue(draft)
        scope.launch {
            delay(DRAFT_BATCH_MILLIS)
            draft.due = true
            wake.trySend(Unit)
        }
    }

    /** Commits a pending draft that is not recorded, such as a blank one, before any later edit. */
    fun finishEditing() {
        val state = ui.value
        if (!state.selectingRecent && draftEdited && state.text.isNotBlank()) queueRecent(state.text, editGeneration)
        else sealDraft()
    }

    fun show() {
        val state = ui.value
        if (!state.ready || state.error || state.selectingRecent) return
        if (state.text.isBlank()) sealDraft() else queueRecent(state.text, autoGeneration = null)
    }

    /**
     * Returns once every accepted edit has committed, without recording history. Callers that must outlive
     * the screen, such as a stopping activity, should not cancel the wait; the write continues regardless.
     */
    suspend fun flushDraft() {
        checkAvailable()
        val flush = Command.Flush()
        enqueue(flush)
        flush.done.await()
    }

    private fun sealDraft() {
        if (commands.lastOrNull() is Command.Draft) enqueue(Command.Flush())
    }

    /** [owner] is recorded as [SignUiState.selectionOwner], so only its window presents the selection. */
    fun selectRecent(id: Long, owner: Any? = null) {
        val state = ui.value
        if (!state.ready || state.error || state.selectingRecent || state.recents.none { it.id == id }) return
        beginSelection()
        enqueue(Command.Select(id, owner))
    }

    private fun queueRecent(text: String, autoGeneration: Long?) {
        if (commands.lastOrNull() is Command.Draft) commands.removeLast()
        // Failed writes stay queued for retry, so adding the entry marks the draft handled.
        draftEdited = false
        enqueue(Command.Recent(text, autoGeneration))
    }

    fun retry() {
        if (!ui.value.error) return
        mutableUi.update { it.copy(error = false) }
        // Retrying is explicit, so commit pending drafts now rather than at their batch deadline.
        commands.forEach { if (it is Command.Draft) it.due = true }
        wake.trySend(Unit)
    }

    override suspend fun setPreferences(settings: SignPreferences) = request {
        val revision = store.setPreferences(settings)
        mutableUi.update { it.copy(settings = settings, revision = revision) }
    }

    override suspend fun recentText(id: Long): String = request { store.recentText(id) }
    override suspend fun favoriteText(id: Long): String = request { store.favoriteText(id) }
    override suspend fun searchRecents(query: String): List<Long> = cancellableRead { store.searchRecents(query) }
    override suspend fun writeHistory(out: Writer) = cancellableRead { store.writeHistory(out) }

    // Preserve queue order without finishing an abandoned search or outliving a closed writer.
    private suspend fun <T> cancellableRead(read: suspend () -> T): T = supervisorScope {
        val result = async(start = CoroutineStart.LAZY) { read() }
        request { result.await() }
    }
    override suspend fun deck(id: Long): SignDeck = request { store.deck(id) }
    override suspend fun exportBackup(includeContent: Boolean): SignBackup = request { store.exportBackup(includeContent) }

    override suspend fun deleteRecents(ids: Set<Long>) {
        val generation = editGeneration
        val acceptedIds = ids.toSet()
        request {
            val result = store.deleteRecents(acceptedIds)
            if (result.value.removedCurrent) suppressAutoRecord(generation)
            mutableUi.update { it.withRecents(result.value.recents, result.revision) }
        }
    }

    override suspend fun clearSignAndRecents() {
        val generation = editGeneration
        request {
            val result = store.clearSignAndRecents()
            replaceInEditor("", generation) { it.withRecents(result.value, result.revision) }
        }
    }

    override suspend fun pin(text: String) = request { publishFavorites(store.pin(text)) }
    override suspend fun unpin(id: Long) = request { publishFavorites(store.unpin(id)) }
    override suspend fun saveDeck(id: Long?, deck: SignDeck) {
        val acceptedDeck = deck.copy(slides = deck.slides.toList())
        request { publishDecks(store.saveDeck(id, acceptedDeck)) }
    }
    override suspend fun deleteDeck(id: Long) = request { publishDecks(store.deleteDeck(id)) }

    override suspend fun displayText(text: String) = display(owner = null) { text }

    /** [owner] is recorded as [SignUiState.selectionOwner], so only its window presents the selection. */
    suspend fun display(owner: Any?, textToShow: suspend SignStore.() -> String) {
        checkAvailable()
        beginSelection()
        request(onFailure = ::endSelection) {
            // Resolve a pin inside the same ordered request as the write, after any pending unpin.
            val text = store.textToShow()
            require(text.isNotBlank()) { "A sign cannot be blank." }
            val result = store.recordRecent(text)
            publishSelection(text, owner) { it.withRecents(result.value, result.revision) }
        }
    }

    override suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long) {
        val generation = editGeneration
        request {
            val library = store.restoreBackup(backup, expectedRevision)
            val content = backup.content
            if (content == null) mutableUi.update { it.copy(settings = library.settings, revision = library.revision) }
            else replaceInEditor(content.current, generation) { it.withLibrary(library) }
        }
    }

    private fun enqueue(command: Command) {
        commands.addLast(command)
        wake.trySend(Unit)
    }

    private fun checkAvailable() = check(!ui.value.error) { "Retry saving the sign before continuing." }

    // Accepted mutations finish in the process scope even if the activity stops waiting for them.
    private suspend fun <T> request(onFailure: () -> Unit = {}, action: suspend () -> T): T {
        checkAvailable()
        val result = CompletableDeferred<T>()
        val reject = { failure: Exception ->
            onFailure()
            result.completeExceptionally(failure)
            Unit
        }
        enqueue(Command.Request(run = {
            try {
                result.complete(action())
            } catch (failure: Exception) {
                reject(failure)
                if (failure is CancellationException) currentCoroutineContext().ensureActive()
            }
        }, reject = reject))
        return result.await()
    }

    private suspend fun persist() {
        if (!ui.value.ready) {
            val snapshot = store.load()
            persistedText = snapshot.text
            mutableUi.update {
                it.withLibrary(snapshot.library).copy(text = if (editedBeforeLoad) it.text else snapshot.text, ready = true)
            }
        }

        while (commands.isNotEmpty()) {
            // Any command queued after the draft is an ordering barrier and ends the wait.
            while ((commands.singleOrNull() as? Command.Draft)?.due == false) wake.receive()
            val command = commands.removeFirst()
            try {
                when (command) {
                    is Command.Draft -> {
                        if (command.text == persistedText) continue
                        val revision = store.saveDraft(command.text)
                        persistedText = command.text
                        mutableUi.update { it.copy(revision = revision) }
                    }
                    is Command.Recent -> {
                        if (command.autoGeneration != null && command.autoGeneration == suppressedAutoRecord) continue
                        val commit = store.recordRecent(command.text)
                        persistedText = command.text
                        mutableUi.update { it.withRecents(commit.value, commit.revision) }
                    }
                    is Command.Select -> {
                        if (ui.value.recents.none { it.id == command.id }) {
                            endSelection()
                            continue
                        }
                        val snapshot = store.selectRecent(command.id)
                        publishSelection(snapshot.text, command.owner) { it.withLibrary(snapshot.library) }
                    }
                    is Command.Request -> command.run()
                    is Command.Flush -> command.done.complete(Unit)
                }
            } catch (failure: Exception) {
                when (command) {
                    is Command.Draft -> {
                        if (commands.firstOrNull() !is Command.Draft && commands.firstOrNull() !is Command.Recent) {
                            command.due = true
                            commands.addFirst(command)
                        }
                    }
                    is Command.Recent -> commands.addFirst(command)
                    is Command.Select -> endSelection()
                    is Command.Request, is Command.Flush -> Unit
                }
                throw failure
            }
        }
    }

    private fun suppressAutoRecord(generation: Long) {
        suppressedAutoRecord = generation
        if (editGeneration == generation) draftEdited = false
    }

    private fun beginSelection() {
        pendingSelections++
        mutableUi.update { it.copy(selectingRecent = true) }
    }

    private fun endSelection() {
        pendingSelections--
        mutableUi.update { it.copy(selectingRecent = pendingSelections > 0) }
    }

    private inline fun publishSelection(text: String, owner: Any?, update: (SignUiState) -> SignUiState) {
        persistedText = text
        suppressAutoRecord(editGeneration)
        pendingSelections--
        mutableUi.update {
            update(it).copy(
                text = text, selectingRecent = pendingSelections > 0, selectionVersion = it.selectionVersion + 1, selectionOwner = owner,
            )
        }
    }

    private inline fun replaceInEditor(text: String, generation: Long, update: (SignUiState) -> SignUiState) {
        persistedText = text
        suppressAutoRecord(generation)
        mutableUi.update {
            update(it).copy(text = if (generation == editGeneration) text else it.text, editorVersion = it.editorVersion + 1)
        }
    }

    private fun publishFavorites(result: SignCommit<List<RecentItem>>) {
        mutableUi.update { it.copy(favorites = Collections.unmodifiableList(result.value), revision = result.revision) }
    }

    private fun publishDecks(result: SignCommit<List<DeckInfo>>) {
        mutableUi.update { it.copy(decks = Collections.unmodifiableList(result.value), revision = result.revision) }
    }

    private fun SignUiState.withRecents(items: List<RecentItem>, revision: Long) =
        copy(recents = Collections.unmodifiableList(items), revision = revision)

    private fun SignUiState.withLibrary(library: SignLibrary) = withRecents(library.recents, library.revision).copy(
        settings = library.settings,
        favorites = Collections.unmodifiableList(library.favorites),
        decks = Collections.unmodifiableList(library.decks),
    )
}
