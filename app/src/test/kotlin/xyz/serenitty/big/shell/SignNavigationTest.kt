package xyz.serenitty.big.shell

import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.platform.Entry
import xyz.serenitty.big.state.SignUiState
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val unsupported = Proxy.newProxyInstance(FeatureActions::class.java.classLoader, arrayOf(FeatureActions::class.java)) { _, method, _ ->
    error("Unexpected ${method.name}")
} as FeatureActions

/** Favorite reads, and display writes while [displayGate] is set, stay suspended until the test completes them. */
private class FavoriteActions(
    val ui: MutableStateFlow<SignUiState> = MutableStateFlow(SignUiState("", emptyList(), ready = true)),
) : FeatureActions by unsupported {
    val reads = mutableMapOf<Long, CompletableDeferred<String>>()
    var displayGate: CompletableDeferred<Unit>? = null
    val writes = mutableListOf<String>()
    override suspend fun favoriteText(id: Long) = reads.getOrPut(id) { CompletableDeferred() }.await()
    override suspend fun clearSignAndRecents() { writes += "clear" }
    override suspend fun displayText(text: String) {
        displayGate?.await()
        ui.update { it.copy(text = text, selectionVersion = it.selectionVersion + 1, selectionOwner = this) }
        writes += text
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SignNavigationTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun aShareIsIncomingFromArrivalUntilItsWriteEndsAndPendingWorkIsQueuedBeforeIt() {
        val actions = FavoriteActions().apply { displayGate = CompletableDeferred() }
        val nav = SignNavigation()
        val order = mutableListOf<String>()
        nav.attach(actions.ui, actions, restored = false, beforeDisplay = { order += "removals" })
        assertFalse(nav.shareIncoming)
        nav.deliver(Entry.Show("Gate 3"))
        nav.deliver(Entry.Show("Gate 4"))
        assertTrue(nav.shareIncoming)
        order += "write"
        // The editor drops the queued share; the one being written still counts until it returns.
        nav.deliver(Entry.OpenEditor)
        assertTrue(nav.shareIncoming)
        actions.displayGate?.complete(Unit)
        assertFalse(nav.shareIncoming)
        assertEquals(listOf("removals", "write"), order)
        assertEquals(listOf("Gate 3"), actions.writes)
    }

    @Test fun aDisplayWaitingForRemovalsIsDroppedByNewerInput() {
        val actions = FavoriteActions()
        val removals = CompletableDeferred<Unit>()
        val nav = SignNavigation()
        nav.attach(actions.ui, actions, restored = false, beforeDisplay = { removals.await() })
        nav.deliver(Entry.Show("Stale share"))
        nav.deliver(Entry.OpenEditor)
        nav.showText(actions, "Stale library phrase")
        nav.supersedePendingInput()
        removals.complete(Unit)
        assertTrue(actions.writes.isEmpty())
        assertFalse(nav.shareIncoming)
    }

    @Test fun aPinnedPhraseFromAWidgetWaitsForTheStoreThenShows() {
        val actions = FavoriteActions()
        actions.ui.update { it.copy(ready = false) }
        val nav = SignNavigation()
        val removals = CompletableDeferred<Unit>()
        nav.attach(actions.ui, actions, restored = false, beforeDisplay = { removals.await() }) { entry ->
            actions.displayText(actions.favoriteText(entry.id))
        }
        nav.deliver(Entry.ShowPinned(7L, 3))
        assertTrue(actions.reads.isEmpty())
        actions.ui.update { it.copy(ready = true) }
        assertTrue(actions.reads.isEmpty())
        removals.complete(Unit)
        actions.reads.getValue(7L).complete("On my way")
        assertEquals(listOf("On my way"), actions.writes)
        assertTrue(nav.initialDisplay)

        // The phrase was unpinned before the widget caught up.
        nav.deliver(Entry.ShowPinned(8L, 3))
        actions.reads.getValue(8L).completeExceptionally(IllegalStateException("No longer pinned"))
        assertTrue(nav.failed)
    }

    @Test fun aSupersededFavoriteThatFailsToLoadReportsNoError() {
        val actions = FavoriteActions()
        val nav = SignNavigation()
        nav.attach(actions.ui, actions, restored = false)
        nav.quickReply(actions, 7L, show = true) { error("Unexpected edit") }
        nav.deliver(Entry.OpenEditor)
        actions.reads.getValue(7L).completeExceptionally(IllegalStateException("Store failed"))
        assertFalse(nav.failed)

        nav.quickReply(actions, 8L, show = true) { error("Unexpected edit") }
        actions.reads.getValue(8L).completeExceptionally(IllegalStateException("Store failed"))
        assertTrue(nav.failed)
    }

    @Test fun openingHistoryDropsOnlyAPendingFavoriteAndAShownShareClosesIt() {
        val actions = FavoriteActions()
        val removals = CompletableDeferred<Unit>()
        val nav = SignNavigation()
        nav.attach(actions.ui, actions, restored = false, beforeDisplay = { removals.await() })
        nav.deliver(Entry.Show("Shared"))
        nav.quickReply(actions, 7L, show = true) { error("Unexpected edit") }
        nav.openHistory()
        removals.complete(Unit)
        actions.reads.getValue(7L).complete("Favorite")
        assertEquals(listOf("Shared"), actions.writes)
        assertFalse(nav.historyOpen)
    }

    @Test fun aShareHeldByASaveErrorDoesNotCountAsIncoming() {
        val actions = FavoriteActions()
        actions.ui.update { it.copy(error = true) }
        val nav = SignNavigation()
        nav.attach(actions.ui, actions, restored = false)
        nav.deliver(Entry.Show("Waiting"))
        assertFalse(nav.shareIncoming)
        actions.ui.update { it.copy(error = false) }
        assertEquals(listOf("Waiting"), actions.writes)
    }

    @Test fun controlEntriesDoNotWaitBehindSharesBeforeTheStoreLoads() {
        val nav = SignNavigation()
        repeat(8) { nav.deliver(Entry.Show("Sign $it")) }
        nav.deliver(Entry.Invalid)
        assertTrue(nav.invalidShare)
        nav.deliver(Entry.OpenEditor)
        assertTrue(nav.signRequested)
        assertFalse(nav.initialDisplay)
        nav.deliver(Entry.Show("New arrival"))
        assertFalse(nav.failed)
    }

    @Test fun newChatDropsPendingSharesAndFavoritesAndIsConsumedOnce() {
        val actions = FavoriteActions()
        val nav = SignNavigation()
        nav.deliver(Entry.Show("Queued share"))
        nav.quickReply(actions, 1, show = true) {}
        nav.historyOpen = true
        nav.deliver(Entry.NewChat)
        assertTrue(nav.newChatRequested)
        assertFalse(nav.historyOpen)
        assertFalse(nav.signRequested)
        assertFalse(nav.shareIncoming)
        nav.attach(actions.ui, actions, restored = false)
        actions.reads.getValue(1).complete("Stale favorite")
        assertEquals(emptyList<String>(), actions.writes)
        nav.consumeNewChatRequest()
        assertFalse(nav.newChatRequested)
    }

    @Test fun openingTheSignRequestsTheSignRouteAndClosesHistory() {
        val nav = SignNavigation()
        val deck = SignDeck("Gate", listOf("Board here"))
        nav.historyOpen = true
        nav.openSign(true, deck)
        assertTrue(nav.signRequested)
        assertTrue(nav.initialDisplay)
        assertEquals(deck, nav.deck)
        assertFalse(nav.historyOpen)
        assertEquals(1, nav.generation)
        nav.consumeSignRequest()
        assertFalse(nav.signRequested)
        nav.openSign(false)
        assertNull(nav.deck)
        assertEquals(2, nav.generation)
    }

    @Test fun incomingShareClosesHistoryBeforeItIsShown() {
        val nav = SignNavigation()
        nav.historyOpen = true
        nav.deliver(Entry.Show("Arrival"))
        assertFalse(nav.historyOpen)
        assertFalse(nav.signRequested)
    }

    @Test fun quickReplyShowsOrEditsTheFavoriteOnceItsTextLoads() {
        val nav = SignNavigation()
        val actions = FavoriteActions()
        val edited = mutableListOf<String>()
        nav.historyOpen = true
        nav.quickReply(actions, 1, show = true, edited::add)
        assertFalse(nav.historyOpen)
        actions.reads.getValue(1).complete("Gate 4")
        nav.quickReply(actions, 2, show = false, edited::add)
        actions.reads.getValue(2).complete("Running late")
        assertEquals(listOf("Gate 4"), actions.writes)
        assertEquals(listOf("Running late"), edited)
    }

    @Test fun newerInputDropsAFavoriteWhoseTextIsStillLoading() {
        val newerInputs = listOf<(SignNavigation) -> Unit>(
            { it.deliver(Entry.Show("Shared")) },
            { it.deliver(Entry.OpenEditor) },
            { it.supersedePendingInput() },
            { it.openHistory() },
        )
        for (newer in newerInputs) {
            val nav = SignNavigation()
            val actions = FavoriteActions()
            val edited = mutableListOf<String>()
            nav.quickReply(actions, 1, show = true, edited::add)
            nav.quickReply(actions, 2, show = false, edited::add)
            newer(nav)
            actions.reads.getValue(1).complete("Stale shown")
            actions.reads.getValue(2).complete("Stale edit")
            assertEquals(emptyList<String>(), actions.writes)
            assertEquals(emptyList<String>(), edited)
        }
    }

    @Test fun laterQuickReplyWinsOverAnEarlierOneThatLoadsLast() {
        val nav = SignNavigation()
        val actions = FavoriteActions()
        nav.quickReply(actions, 1, show = true) {}
        nav.quickReply(actions, 2, show = true) {}
        actions.reads.getValue(2).complete("Newer")
        actions.reads.getValue(1).complete("Older")
        assertEquals(listOf("Newer"), actions.writes)
    }

    @Test fun historyRowsActOnlyWhileTheSheetIsOpen() {
        val nav = SignNavigation()
        var runs = 0
        nav.fromHistory { runs++ }
        assertEquals(0, runs)
        nav.historyOpen = true
        nav.fromHistory { runs++ }
        assertEquals(1, runs)
        assertFalse(nav.historyOpen)
        nav.fromHistory { runs++ }
        assertEquals(1, runs)
    }

    @Test fun favoriteLoadedAfterAQueuedClearDoesNotRestoreTheSign() {
        val nav = SignNavigation()
        val actions = FavoriteActions()
        nav.quickReply(actions, 1, show = true) {}
        // Reopening History to browse to Library and clear supersedes the pending favorite.
        nav.openHistory()
        runBlocking { actions.clearSignAndRecents() }
        actions.reads.getValue(1).complete("Pinned")
        assertEquals(listOf("clear"), actions.writes)
    }

    @Test fun editorRequestDuringAFavoriteWriteKeepsTheEditorOpen() {
        val nav = SignNavigation()
        val actions = FavoriteActions()
        nav.attach(actions.ui, actions, restored = false)
        val write = CompletableDeferred<Unit>().also { actions.displayGate = it }
        nav.quickReply(actions, 1, show = true) {}
        actions.reads.getValue(1).complete("Pinned")
        nav.deliver(Entry.OpenEditor)
        nav.consumeSignRequest()
        write.complete(Unit)
        assertEquals(listOf("Pinned"), actions.writes)
        assertFalse(nav.signRequested)
        assertFalse(nav.initialDisplay)

        // Selections requested after the editor present again.
        actions.displayGate = null
        nav.quickReply(actions, 2, show = true) {}
        actions.reads.getValue(2).complete("Next")
        assertTrue(nav.signRequested)
        assertTrue(nav.initialDisplay)
    }

    @Test fun aShareWriteThatLandsAfterNewChatDoesNotReopenTheSign() {
        val nav = SignNavigation()
        val actions = FavoriteActions()
        nav.attach(actions.ui, actions, restored = false)
        val write = CompletableDeferred<Unit>().also { actions.displayGate = it }
        nav.deliver(Entry.Show("Gate 4"))
        nav.deliver(Entry.NewChat)
        write.complete(Unit)
        assertEquals(listOf("Gate 4"), actions.writes)
        assertTrue(nav.newChatRequested)
        assertFalse(nav.signRequested)
    }

    @Test fun aShareWrittenInAnotherWindowPresentsOnlyThereAndKeepsThisWindowsNewChat() {
        // Two windows: each has its own navigation and its own store, over one shared sign.
        val shared = MutableStateFlow(SignUiState("", emptyList(), ready = true))
        val sharing = FavoriteActions(shared)
        val chatting = FavoriteActions(shared)
        val sharingWindow = SignNavigation().apply { attach(shared, sharing, restored = false) }
        val chattingWindow = SignNavigation().apply { attach(shared, chatting, restored = false) }
        val write = CompletableDeferred<Unit>().also { sharing.displayGate = it }
        sharingWindow.deliver(Entry.Show("Gate 4"))
        chattingWindow.deliver(Entry.NewChat)
        write.complete(Unit)
        assertEquals("Gate 4", shared.value.text)
        assertTrue(sharingWindow.signRequested)
        assertTrue(chattingWindow.newChatRequested)
        assertFalse(chattingWindow.signRequested)
    }
}
