package xyz.serenitty.big.state

import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import java.io.BufferedWriter
import java.io.IOException
import java.io.StringWriter
import java.io.Writer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignStateTest {
    @Test
    fun editingDuringLoadKeepsTheDraft() = runTest {
        val loaded = CompletableDeferred<Unit>()
        val recents = listOf(RecentItem(1, "recent"))
        val store = FakeSignStore(SignSnapshot("stored", SignLibrary(recents))).apply {
            beforeLoad = { loaded.await() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        assertFalse(state.ui.value.ready)

        state.edit(" first line\nsecond line ")
        loaded.complete(Unit)
        settleDrafts()

        assertEquals(SignUiState(" first line\nsecond line ", recents, ready = true, revision = 1), state.ui.value)
        assertEquals(listOf(" first line\nsecond line "), store.savedDrafts)
    }

    @Test
    fun fastTypingCoalescesButShowsAreRecordedInOrder() = runTest {
        val firstWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeDraft = { firstWrite.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        assertEquals(SignUiState("big", emptyList(), ready = true), state.ui.value)
        assertTrue(store.savedDrafts.isEmpty())

        state.edit("final draft")
        runCurrent()
        repeat(1_000) { state.edit("typing $it") }
        for (text in listOf("A", "B", "A")) {
            state.edit(text)
            state.show()
            state.finishEditing()
        }
        state.edit("final draft")
        firstWrite.complete(Unit)
        runCurrent()
        assertEquals(listOf("A", "B", "A"), store.recordedRecents)
        assertTrue(store.savedDrafts.isEmpty())
        settleDrafts()

        assertEquals(listOf("final draft"), store.savedDrafts)
        val recents = listOf(RecentItem(1, "A"), RecentItem(2, "B"))
        assertEquals(SignSnapshot("final draft", SignLibrary(recents, revision = 4)), store.snapshot)

        state.edit(" \n")
        state.show()
        settleDrafts()

        assertEquals(SignSnapshot(" \n", SignLibrary(recents, revision = 5)), store.snapshot)
        assertEquals(listOf("A", "B", "A"), store.recordedRecents)
    }

    @Test
    fun adjacentDraftsShareOneWritePerBatchWindowThatTypingDoesNotExtend() = runTest {
        val store = FakeSignStore()
        val state = SignState(store, backgroundScope)
        runCurrent()

        state.edit("a")
        runCurrent()
        advanceTimeBy(DRAFT_BATCH_MILLIS - 1)
        state.edit("ab")
        runCurrent()
        assertTrue(store.savedDrafts.isEmpty())
        assertEquals(0L, state.ui.value.revision)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("ab"), store.savedDrafts)
        assertEquals(1L, state.ui.value.revision)

        state.edit("abc")
        state.edit("ab")
        settleDrafts()
        assertEquals(listOf("ab"), store.savedDrafts)
        state.edit("")
        settleDrafts()
        assertEquals(listOf("ab", ""), store.savedDrafts)
        assertEquals(SignSnapshot("", SignLibrary(revision = 2)), store.snapshot)
    }

    @Test
    fun everyFlushBarrierCommitsThePendingDraftWithoutWaiting() = runTest {
        suspend fun flushedBy(text: String, barrier: suspend SignState.() -> Unit): FakeSignStore {
            val recent = RecentItem(1, "recent")
            val store = FakeSignStore(SignSnapshot("stored", SignLibrary(listOf(recent))))
            val state = SignState(store, backgroundScope)
            runCurrent()
            state.edit(text)
            runCurrent()
            launch { state.barrier() }
            runCurrent()
            return store
        }

        // Navigation and onStop finish editing; an unrecorded draft, blank or not, is still committed.
        assertEquals(listOf(" \n"), flushedBy(" \n") { finishEditing() }.savedDrafts)
        val rejectedShow = flushedBy(" ") { show() }
        assertEquals(listOf(" "), rejectedShow.savedDrafts)
        assertTrue(rejectedShow.recordedRecents.isEmpty())
        assertEquals(listOf("draft"), flushedBy("draft") { flushDraft() }.savedDrafts)
        assertEquals(listOf("draft"), flushedBy("draft") { finishEditing() }.recordedRecents)
        assertEquals(listOf("draft"), flushedBy("draft") { show() }.recordedRecents)
        assertEquals(listOf("draft"), flushedBy("draft") { selectRecent(1) }.savedDrafts)
        assertEquals(listOf("draft"), flushedBy("draft") { assertEquals("draft", exportBackup(true).content?.current) }.savedDrafts)
        assertEquals(listOf("draft"), flushedBy("draft") { assertEquals(listOf(1L), searchRecents("rec")) }.savedDrafts)
        assertEquals(listOf("draft"), flushedBy("draft") { clearSignAndRecents() }.savedDrafts)
        assertEquals(listOf(""), flushedBy("") {
            restoreBackup(SignBackup(BACKUP_FORMAT, BACKUP_VERSION, SignPreferences()), 1)
        }.savedDrafts)

        val unedited = flushedBy("stored") { finishEditing() }
        assertTrue(unedited.savedDrafts.isEmpty())
        assertTrue(unedited.recordedRecents.isEmpty())
    }

    @Test
    fun aDraftBatchIsDueFromItsFirstEditEvenWhileEarlierWorkHoldsTheQueue() = runTest {
        val longClear = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeClear = { longClear.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        launch { state.clearSignAndRecents() }
        runCurrent()
        state.edit("typed during clear")
        advanceTimeBy(100)
        state.edit("still typing")
        advanceTimeBy(500)
        runCurrent()
        assertTrue(store.savedDrafts.isEmpty())
        longClear.complete(Unit)
        runCurrent()
        assertEquals(listOf("still typing"), store.savedDrafts)

        val shortClear = CompletableDeferred<Unit>()
        store.beforeClear = { shortClear.await() }
        launch { state.clearSignAndRecents() }
        runCurrent()
        state.edit("next")
        advanceTimeBy(100)
        shortClear.complete(Unit)
        runCurrent()
        advanceTimeBy(DRAFT_BATCH_MILLIS - 101)
        runCurrent()
        assertEquals(listOf("still typing"), store.savedDrafts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("still typing", "next"), store.savedDrafts)
    }

    @Test
    fun blankFinishRejectedBlankShowAndFlushCommitInQueueOrderWithoutHistory() = runTest {
        val clearWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore(SignSnapshot("stored", SignLibrary(listOf(RecentItem(1, "recent"))))).apply {
            beforeClear = { clearWrite.await() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        launch { state.clearSignAndRecents() }
        runCurrent()
        state.edit("A")
        val search = async(start = CoroutineStart.UNDISPATCHED) { state.searchRecents("A") }
        state.edit(" ")
        state.finishEditing()
        state.edit("B")
        state.edit("\n")
        state.show()
        state.edit("typed later")
        val flushed = async(start = CoroutineStart.UNDISPATCHED) { state.flushDraft() }
        state.edit("after flush")
        runCurrent()
        assertFalse(flushed.isCompleted)
        assertTrue(store.savedDrafts.isEmpty())

        clearWrite.complete(Unit)
        runCurrent()
        assertTrue(search.await().isEmpty())
        assertTrue(flushed.isCompleted)
        assertEquals(listOf("A", " ", "\n", "typed later"), store.savedDrafts)
        assertTrue(store.recordedRecents.isEmpty())
        settleDrafts()
        assertEquals(listOf("A", " ", "\n", "typed later", "after flush"), store.savedDrafts)
        assertTrue(store.recordedRecents.isEmpty())
    }

    @Test
    fun flushDraftWaitsForTheCommitAndReportsAFailedWrite() = runTest {
        val draftWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeDraft = { draftWrite.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("before stop")
        val flushed = async { state.flushDraft() }
        runCurrent()
        assertFalse(flushed.isCompleted)
        draftWrite.complete(Unit)
        runCurrent()
        assertTrue(flushed.isCompleted)
        assertEquals(listOf("before stop"), store.savedDrafts)
        assertTrue(store.recordedRecents.isEmpty())
        assertEquals(0L, testScheduler.currentTime)

        store.beforeDraft = { throw IOException() }
        state.edit("unsaved")
        val failed = async { runCatching { state.flushDraft() }.exceptionOrNull() }
        runCurrent()
        assertTrue(failed.await() is IOException)
        assertTrue(state.ui.value.error)
        assertTrue(runCatching { state.flushDraft() }.exceptionOrNull() is IllegalStateException)

        store.beforeDraft = {}
        state.retry()
        runCurrent()
        assertEquals(listOf("before stop", "unsaved"), store.savedDrafts)
        assertFalse(state.ui.value.error)
    }

    @Test
    fun failedLoadCanBeRetriedWithoutReplacingTheDraft() = runTest {
        val recents = listOf(RecentItem(1, "recent"))
        val store = FakeSignStore(SignSnapshot("stored", SignLibrary(recents))).apply {
            beforeLoad = { throw IOException() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        assertFalse(state.ui.value.ready)
        assertTrue(state.ui.value.error)

        state.edit("")
        store.beforeLoad = {}
        state.retry()
        runCurrent()

        assertEquals(SignUiState("", recents, ready = true, revision = 1), state.ui.value)
        assertEquals(SignSnapshot("", SignLibrary(recents, revision = 1)), store.snapshot)
    }

    @Test
    fun retrySavesTheNewestDraftAfterAWriteFailure() = runTest {
        val store = FakeSignStore().apply { beforeDraft = { throw IOException() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("unsaved")
        settleDrafts()
        assertEquals(SignUiState("unsaved", emptyList(), ready = true, error = true), state.ui.value)

        state.edit("newer\ndraft")
        runCurrent()
        assertEquals(SignSnapshot("big", SignLibrary()), store.snapshot)

        store.beforeDraft = {}
        state.retry()
        runCurrent()

        assertEquals(SignUiState("newer\ndraft", emptyList(), ready = true, revision = 1), state.ui.value)
        assertEquals(listOf("newer\ndraft"), store.savedDrafts)
    }

    @Test
    fun retryPreservesAcceptedShowsAndANewerDraftAfterAFailure() = runTest {
        val firstShow = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeRecent = { firstShow.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("A")
        state.show()
        runCurrent()
        state.edit("B")
        state.show()
        state.edit("new draft")
        firstShow.completeExceptionally(IOException())
        runCurrent()

        assertEquals(SignUiState("new draft", emptyList(), ready = true, error = true), state.ui.value)
        assertTrue(store.recordedRecents.isEmpty())
        store.beforeRecent = {}
        state.retry()
        runCurrent()

        val recents = listOf(RecentItem(2, "B"), RecentItem(1, "A"))
        assertEquals(listOf("A", "B"), store.recordedRecents)
        assertEquals(SignUiState("new draft", recents, ready = true, revision = 3), state.ui.value)
        assertEquals(SignSnapshot("new draft", SignLibrary(recents, revision = 3)), store.snapshot)
    }

    @Test
    fun finishEditingPromotesAnEditedNonblankDraftOnlyOnce() = runTest {
        val recents = listOf(RecentItem(1, "B"), RecentItem(2, "A"))
        val store = FakeSignStore(SignSnapshot("loaded", SignLibrary(recents)))
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.finishEditing()
        state.edit(" \n")
        state.finishEditing()
        state.edit("A")
        runCurrent()
        assertEquals(SignSnapshot(" \n", SignLibrary(recents, revision = 1)), store.snapshot)
        settleDrafts()
        assertEquals(SignSnapshot("A", SignLibrary(recents, revision = 2)), store.snapshot)
        assertTrue(store.recordedRecents.isEmpty())

        state.finishEditing()
        state.finishEditing()
        runCurrent()
        state.finishEditing()
        runCurrent()

        assertEquals(listOf("A"), store.recordedRecents)
        assertEquals(recents.reversed(), state.ui.value.recents)
    }

    @Test
    fun selectionWaitsForAnEarlierShowAndPublishesTheRestoredTextWithItsVersion() = runTest {
        val text = " A\nB "
        val recent = RecentItem(1, " A")
        val showWrite = CompletableDeferred<Unit>()
        val selectionWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore(SignSnapshot("initial", SignLibrary(listOf(recent))), mapOf(recent.id to text)).apply {
            beforeRecent = { showWrite.await() }
            beforeSelection = { selectionWrite.await() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("submitted")
        state.show()
        runCurrent()
        state.selectRecent(recent.id)
        assertTrue(state.ui.value.selectingRecent)
        assertEquals(0L, state.ui.value.selectionVersion)

        showWrite.complete(Unit)
        runCurrent()
        val submitted = RecentItem(2, "submitted")
        val pending = SignUiState("submitted", listOf(submitted, recent), ready = true, selectingRecent = true, revision = 1)
        assertEquals(listOf("submitted"), store.recordedRecents)
        assertEquals(pending, state.ui.value)
        state.edit("ignored while selecting")
        state.show()
        runCurrent()
        assertEquals(pending, state.ui.value)

        selectionWrite.complete(Unit)
        runCurrent()
        val recents = listOf(recent, submitted)
        assertEquals(SignUiState(text, recents, ready = true, selectionVersion = 1, revision = 2), state.ui.value)
        state.finishEditing()
        runCurrent()
        assertEquals(listOf("submitted"), store.recordedRecents)
    }

    @Test
    fun failedSelectionDoesNotAdvanceTheVersionAndKeepsTheDraftForRetry() = runTest {
        val recent = RecentItem(1, "recent")
        val store = FakeSignStore(SignSnapshot("stored", SignLibrary(listOf(recent)))).apply {
            beforeSelection = { throw IOException() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("draft")
        state.selectRecent(recent.id)
        runCurrent()

        val draft = SignUiState("draft", listOf(recent), ready = true, revision = 1)
        assertEquals(draft.copy(error = true), state.ui.value)
        store.beforeSelection = {}
        state.retry()
        runCurrent()
        assertEquals(SignSnapshot("draft", SignLibrary(listOf(recent), revision = 1)), store.snapshot)
        assertEquals(draft, state.ui.value)

        state.selectRecent(recent.id)
        runCurrent()
        assertEquals(draft.copy(text = recent.preview, selectionVersion = 1, revision = 2), state.ui.value)
    }

    @Test
    fun previewRevisionCannotRestoreOverAnEarlierAcceptedDraftAndExportWaitsForIt() = runTest {
        val draftWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeDraft = { draftWrite.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        val previewRevision = state.ui.value.revision
        val backup = SignBackup(BACKUP_FORMAT, BACKUP_VERSION, SignPreferences(), BackupContent("replacement", emptyList(), emptyList(), emptyList()))
        state.edit("local change")
        val restore = async { runCatching { state.restoreBackup(backup, previewRevision) } }
        val exported = async { state.exportBackup(includeContent = true) }
        runCurrent()
        assertFalse(restore.isCompleted)
        assertFalse(exported.isCompleted)

        draftWrite.complete(Unit)
        runCurrent()
        assertTrue(restore.await().exceptionOrNull() is IllegalStateException)
        assertEquals("local change", exported.await().content?.current)
        assertFalse(state.ui.value.error)
        assertEquals(0L, state.ui.value.editorVersion)

        state.restoreBackup(backup, state.ui.value.revision)
        assertEquals("replacement", state.ui.value.text)
        assertEquals(1L, state.ui.value.editorVersion)
        assertEquals(0L, state.ui.value.selectionVersion)
    }

    @Test
    fun deletingTheCurrentRecentSuppressesAnAutoRecordQueuedBeforeTheDeleteCommits() = runTest {
        val recent = RecentItem(1, "back again")
        val deleteWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore(SignSnapshot("other", SignLibrary(listOf(recent)))).apply {
            beforeDelete = { deleteWrite.await() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit(recent.preview)
        val deletion = launch { state.deleteRecents(setOf(recent.id)) }
        runCurrent()
        state.finishEditing()
        state.selectRecent(recent.id)
        deleteWrite.complete(Unit)
        deletion.join()
        runCurrent()
        assertEquals(recent.preview, state.ui.value.text)
        assertTrue(state.ui.value.recents.isEmpty())
        assertTrue(store.recordedRecents.isEmpty())

        state.show()
        runCurrent()
        assertEquals(listOf(recent.preview), store.recordedRecents)
    }

    @Test
    fun acceptedClearOutlivesTheCallerAndDoesNotOverwriteNewerTyping() = runTest {
        val clearWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore(SignSnapshot("old", SignLibrary(listOf(RecentItem(1, "old"))))).apply {
            beforeClear = { clearWrite.await() }
        }
        val state = SignState(store, backgroundScope)
        runCurrent()
        val clearing = launch { state.clearSignAndRecents() }
        runCurrent()
        clearing.cancel()
        state.edit("newer")
        clearWrite.complete(Unit)
        settleDrafts()
        assertEquals("newer", store.snapshot.text)
        assertEquals("newer", state.ui.value.text)
        assertTrue(state.ui.value.recents.isEmpty())
        assertEquals(1L, state.ui.value.editorVersion)
        assertEquals(0L, state.ui.value.selectionVersion)
    }

    @Test
    fun displayTextSignalsEveryCommittedDisplayEvenIfTheTextAlreadyMatches() = runTest {
        val showWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeRecent = { showWrite.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("share")
        state.show()
        val displaying = launch { state.displayText("share") }
        runCurrent()
        assertTrue(state.ui.value.selectingRecent)
        assertEquals(0L, state.ui.value.selectionVersion)

        showWrite.complete(Unit)
        displaying.join()
        assertEquals(listOf("share", "share"), store.recordedRecents)
        assertEquals("share", state.ui.value.text)
        assertEquals(1L, state.ui.value.selectionVersion)
        assertFalse(state.ui.value.selectingRecent)
    }

    @Test
    fun historyWaitsForAcceptedShowsAndReportsClosedWriterWithoutStoppingTheQueue() = runTest {
        val showWrite = CompletableDeferred<Unit>()
        val store = FakeSignStore().apply { beforeRecent = { showWrite.await() } }
        val state = SignState(store, backgroundScope)
        runCurrent()
        state.edit("first sign")
        state.show()
        val closed = BufferedWriter(StringWriter()).apply { close() }
        val failure = async { runCatching { state.writeHistory(closed) }.exceptionOrNull() }
        val destination = StringWriter()
        val history = launch { state.writeHistory(destination) }
        runCurrent()
        assertFalse(failure.isCompleted)
        assertFalse(history.isCompleted)

        showWrite.complete(Unit)
        history.join()
        assertTrue(failure.await() is IOException)
        assertEquals("first sign", destination.toString())
        state.edit("next draft")
        settleDrafts()
        assertEquals("next draft", store.snapshot.text)
        assertFalse(state.ui.value.error)
    }

    @Test
    fun cancelledHistoryReleasesTheWriterBeforeCloseAndDoesNotStopDrafts() = runTest {
        var closed = false
        var closedWhileUnwinding: Boolean? = null
        val store = FakeSignStore().apply {
            beforeHistory = {
                try {
                    awaitCancellation()
                } finally {
                    closedWhileUnwinding = closed
                }
            }
        }
        val state = SignState(store, backgroundScope)
        val destination = object : StringWriter() {
            override fun close() { closed = true }
        }
        val history = launch { destination.use { state.writeHistory(it) } }
        runCurrent()
        history.cancelAndJoin()
        assertEquals(false, closedWhileUnwinding)
        assertTrue(closed)

        state.edit("still saving")
        settleDrafts()
        assertEquals("still saving", store.snapshot.text)
        assertFalse(state.ui.value.error)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.settleDrafts() {
    advanceTimeBy(DRAFT_BATCH_MILLIS)
    runCurrent()
}

private class FakeSignStore(
    initial: SignSnapshot = SignSnapshot("big", SignLibrary()),
    recentBodies: Map<Long, String> = initial.library.recents.associate { it.id to it.preview },
) : SignStore {
    private val bodies = recentBodies.toMutableMap()
    var snapshot = initial
        private set
    val savedDrafts = mutableListOf<String>()
    val recordedRecents = mutableListOf<String>()
    var beforeLoad: suspend () -> Unit = {}
    var beforeDraft: suspend () -> Unit = {}
    var beforeRecent: suspend () -> Unit = {}
    var beforeSelection: suspend () -> Unit = {}
    var beforeDelete: suspend () -> Unit = {}
    var beforeClear: suspend () -> Unit = {}
    var beforeHistory: suspend () -> Unit = {}

    override suspend fun load(): SignSnapshot {
        val loaded = snapshot
        beforeLoad()
        return loaded
    }

    override suspend fun saveDraft(text: String): Long {
        beforeDraft()
        savedDrafts.add(text)
        return commit(text).revision
    }

    override suspend fun recordRecent(text: String): SignCommit<List<RecentItem>> {
        beforeRecent()
        recordedRecents.add(text)
        val id = bodies.entries.firstOrNull { it.value == text }?.key ?: ((bodies.keys.maxOrNull() ?: 0L) + 1)
        bodies[id] = text
        promote(RecentItem(id, text), text)
        return SignCommit(snapshot.library.recents, snapshot.library.revision)
    }

    override suspend fun selectRecent(id: Long): SignSnapshot {
        beforeSelection()
        promote(snapshot.library.recents.first { it.id == id }, bodies.getValue(id))
        return snapshot
    }

    override suspend fun deleteRecents(ids: Set<Long>): SignCommit<RecentDeletion> {
        beforeDelete()
        val removedCurrent = ids.any { bodies[it] == snapshot.text }
        ids.forEach { bodies.remove(it) }
        val library = commit(library = snapshot.library.copy(recents = snapshot.library.recents.filterNot { it.id in ids }))
        return SignCommit(RecentDeletion(library.recents, removedCurrent), library.revision)
    }

    override suspend fun clearSignAndRecents(): SignCommit<List<RecentItem>> {
        beforeClear()
        bodies.clear()
        val library = commit("", snapshot.library.copy(recents = emptyList()))
        return SignCommit(library.recents, library.revision)
    }

    override suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long): SignLibrary {
        check(snapshot.library.revision == expectedRevision)
        val library = snapshot.library.copy(settings = backup.settings)
        val content = backup.content ?: return commit(library = library)
        bodies.clear()
        val recents = content.recents.mapIndexed { index, text ->
            val id = index + 1L
            bodies[id] = text
            RecentItem(id, text)
        }
        return commit(content.current, library.copy(recents = recents))
    }

    override suspend fun exportBackup(includeContent: Boolean): SignBackup = SignBackup(
        BACKUP_FORMAT, BACKUP_VERSION, snapshot.library.settings,
        if (includeContent) BackupContent(snapshot.text, snapshot.library.recents.map { bodies.getValue(it.id) }, emptyList(), emptyList()) else null,
    )

    override suspend fun setPreferences(settings: SignPreferences): Long = error("Not used in this test")
    override suspend fun recentText(id: Long): String = error("Not used in this test")
    override suspend fun favoriteText(id: Long): String = error("Not used in this test")
    override suspend fun searchRecents(query: String): List<Long> =
        snapshot.library.recents.filter { bodies.getValue(it.id).contains(query) }.map { it.id }
    override suspend fun writeHistory(out: Writer) {
        beforeHistory()
        snapshot.library.recents.forEachIndexed { index, recent ->
            if (index != 0) out.write('\n'.code)
            out.write(bodies.getValue(recent.id))
        }
    }
    override suspend fun pin(text: String): SignCommit<List<RecentItem>> = error("Not used in this test")
    override suspend fun unpin(id: Long): SignCommit<List<RecentItem>> = error("Not used in this test")
    override suspend fun deck(id: Long): SignDeck = error("Not used in this test")
    override suspend fun saveDeck(id: Long?, deck: SignDeck): SignCommit<List<DeckInfo>> = error("Not used in this test")
    override suspend fun deleteDeck(id: Long): SignCommit<List<DeckInfo>> = error("Not used in this test")

    private fun promote(recent: RecentItem, text: String) {
        commit(text, snapshot.library.copy(recents = listOf(recent) + snapshot.library.recents.filterNot { it.id == recent.id }))
    }

    private fun commit(text: String = snapshot.text, library: SignLibrary = snapshot.library): SignLibrary {
        val committed = library.copy(revision = snapshot.library.revision + 1)
        snapshot = SignSnapshot(text, committed)
        return committed
    }
}
