package xyz.serenitty.big.library

import android.content.ContextWrapper
import android.content.Intent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.MAX_DECK_NAME_LENGTH
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.state.RecentItem
import java.io.Writer
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LibraryScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun searchCancelsStaleWorkAndFilteredActionsUseIdentityAndFullText() {
        val store = LibraryActionsFake()
        val events = mutableListOf<String>()
        val shares = CopyOnWriteArrayList<Intent>()
        val visible = androidx.compose.runtime.mutableStateOf(true)
        show(store, onSelect = { events.add("recent:$it") }, onShare = { shares.add(it) }, visible = { visible.value })

        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("stale")
        compose.waitUntil(5_000) { store.staleSearchStarted }
        searchFor("needle", store)
        compose.waitUntil(5_000) { store.staleSearchCancelled }

        click(hasText("Same preview"))
        rowMenu(R.string.library_share)
        compose.waitUntil(5_000) { shares.isNotEmpty() }
        options(R.string.library_share_all)
        compose.waitUntil(5_000) { shares.size >= 2 }
        compose.runOnIdle {
            assertEquals(listOf("recent:2"), events)
            assertEquals(listOf(store.bodies.getValue(2L), store.bodies.values.joinToString("\n")), shares.map(::sharedText))
        }

        scroll(hasText("Same preview")).performTouchInput { longClick() }
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.library_share_selected)).performClick()
        compose.waitUntil(5_000) { shares.size >= 3 }
        compose.runOnIdle { assertEquals(store.bodies.getValue(2L), sharedText(shares.last())) }

        options(R.string.library_select)
        searchFor("needle", store)
        click(hasText("Same preview"))
        searchFor("absent", store)
        scroll(hasText(label(R.string.library_no_results)))
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.library_delete_selected)).performClick()
        compose.onNodeWithText(label(R.string.library_undo)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(emptySet<Long>(), store.deleted)
            visible.value = false
        }
        compose.waitUntil(5_000) { store.deleted == setOf(2L) }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun enterLeavesTheSearchQueryOnOneLine() {
        val store = LibraryActionsFake()
        show(store)

        val search = compose.onNode(hasSetTextAction())
        search.performClick()
        searchFor("needle", store)
        search.performKeyInput { pressKey(Key.Enter) }
        assertEquals("needle", search.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun swipeHidesTheRowAtOnceAndUndoRestoresItWithoutAStoreCall() {
        val store = LibraryActionsFake()
        val visible = androidx.compose.runtime.mutableStateOf(true)
        show(store, visible = { visible.value })

        searchFor("needle", store)
        scroll(hasText("Same preview")).performTouchInput { swipeLeft() }
        compose.onNodeWithText("Same preview").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.library_undo)).performClick()
        // The restored row must not replay its dismissed swipe once the original Undo would have expired.
        compose.mainClock.advanceTimeBy(15_000)
        scroll(hasText("Same preview"))
        compose.onNodeWithText(label(R.string.library_undo)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptySet<Long>(), store.deleted) }

        rowMenu(R.string.library_delete)
        compose.onNodeWithText("Same preview").assertDoesNotExist()
        compose.runOnIdle { visible.value = false }
        compose.waitUntil(5_000) { store.deleted == setOf(2L) }
    }

    @Test
    fun aCommitFromOutsideTheLibraryRetiresItsUndo() {
        val store = LibraryActionsFake()
        show(store)

        searchFor("needle", store)
        rowMenu(R.string.library_delete)
        compose.onNodeWithText(label(R.string.library_undo)).assertIsDisplayed()
        // The shell commits pending removals before it shows a shared sign.
        compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryEditorState::class.java].commitRemovals(store) }
        compose.waitUntil(5_000) { store.deleted == setOf(2L) }
        compose.onNodeWithText(label(R.string.library_undo)).assertDoesNotExist()
        compose.onNodeWithText("Same preview").assertDoesNotExist()
    }

    @Test
    fun swipeUnpinsOnlyAfterUndoIsNoLongerOffered() {
        val store = LibraryActionsFake()
        val visible = androidx.compose.runtime.mutableStateOf(true)
        show(store, visible = { visible.value })

        tab(R.string.library_pinned)
        scroll(hasText("Favorite preview")).performTouchInput { swipeLeft() }
        compose.onNodeWithText("Favorite preview").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.library_undo)).performClick()
        scroll(hasText("Favorite preview"))
        compose.runOnIdle { assertTrue(store.events.isEmpty()) }

        scroll(hasText("Favorite preview")).performTouchInput { swipeLeft() }
        compose.onNodeWithText(label(R.string.library_no_pinned)).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(store.events.isEmpty())
            visible.value = false
        }
        compose.waitUntil(5_000) { store.events.toList() == listOf("unpin:8") }
    }

    @Test
    fun pendingDeletesCommitBeforeShowingAndBlockShareAll() {
        val store = LibraryActionsFake()
        show(store, onBack = { store.events.add("back") })

        searchFor("needle", store)
        rowMenu(R.string.library_delete)
        compose.onNodeWithContentDescription(label(R.string.library_options)).performClick()
        compose.onNodeWithText(label(R.string.library_share_all)).assertIsNotEnabled()
        clickMenu(R.string.library_select)
        compose.onNodeWithContentDescription(label(R.string.library_done)).performClick()

        tab(R.string.library_pinned)
        click(hasText("Favorite preview"))
        compose.waitUntil(5_000) { "show-favorite:${store.favorite}" in store.events }
        compose.runOnIdle { assertEquals(listOf("delete:[2]", "show-favorite:${store.favorite}"), store.events) }
    }

    @Test
    fun aFailedDeleteStopsTheShowAndBringsTheRowBack() {
        val store = LibraryActionsFake().apply {
            deleteFails = true
            deleteGate = kotlinx.coroutines.CompletableDeferred()
        }
        show(store, onBack = { store.events.add("back") })

        searchFor("needle", store)
        rowMenu(R.string.library_delete)
        tab(R.string.library_pinned)
        // Hold the delete so it is still being written when Show runs, even if its Undo already timed out.
        click(hasText("Favorite preview"))
        compose.waitUntil(5_000) { store.events.isNotEmpty() }
        store.deleteGate?.complete(Unit)
        tab(R.string.library_recents)
        searchFor("needle", store)
        scroll(hasText("Same preview"))
        compose.runOnIdle { assertEquals(listOf("delete:[2]"), store.events) }
    }

    @Test
    fun clearRetiresAPendingDeleteAndItsUndo() {
        val store = LibraryActionsFake()
        val visible = androidx.compose.runtime.mutableStateOf(true)
        show(store, visible = { visible.value }, onCleared = { store.events.add("cleared") })

        searchFor("needle", store)
        rowMenu(R.string.library_delete)
        options(R.string.library_clear)
        clickButton(R.string.library_clear_confirm)
        compose.waitUntil(5_000) { "cleared" in store.events }
        compose.onNodeWithText(label(R.string.library_undo)).assertDoesNotExist()
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("clear", "cleared"), store.events) }
    }

    @Test
    fun deckResultsThatArriveAfterTheLibraryStopsBeingCurrentAreDropped() {
        val store = LibraryActionsFake()
        val played = mutableListOf<SignDeck>()
        var current = true
        show(store, onPlay = { played.add(it) }, isCurrent = { current })
        tab(R.string.library_decks)

        for (start in listOf({ click(hasContentDescription(label(R.string.library_play))) }, { deckMenu(R.string.library_edit_deck) })) {
            current = true
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            store.deckGate = gate
            start()
            current = false
            gate.complete(Unit)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(label(R.string.library_working)).fetchSemanticsNodes().isEmpty()
            }
        }
        compose.onNodeWithText(label(R.string.library_deck_name)).assertDoesNotExist()
        compose.runOnIdle { assertTrue(played.isEmpty()) }
    }

    @Test
    fun lateResultsAreDroppedOnceTheLibraryIsNotCurrent() {
        val store = LibraryActionsFake()
        val played = mutableListOf<SignDeck>()
        val selected = mutableListOf<Long>()
        show(store, onSelect = { selected.add(it) }, onPlay = { played.add(it) }, onBack = { store.events.add("back") }, isCurrent = { false })

        searchFor("needle", store)
        click(hasText("Same preview"))
        rowMenu(R.string.library_edit)
        rowMenu(R.string.library_share)
        tab(R.string.library_pinned)
        click(hasText("Favorite preview"))
        tab(R.string.library_decks)
        click(hasContentDescription(label(R.string.library_play)))
        deckMenu(R.string.library_edit_deck)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(label(R.string.library_working)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(label(R.string.library_deck_name)).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(store.events.isEmpty())
            assertTrue(selected.isEmpty())
            assertTrue(played.isEmpty())
        }
    }

    @Test
    fun toolbarBackLeavesTheListWhileAnActionIsRunning() {
        val store = LibraryActionsFake().apply { deckGate = kotlinx.coroutines.CompletableDeferred() }
        show(store, onBack = { store.events.add("back") })

        tab(R.string.library_decks)
        click(hasContentDescription(label(R.string.library_play)))
        compose.onNodeWithContentDescription(label(R.string.library_working)).assertExists()
        compose.onNodeWithContentDescription(label(R.string.library_back)).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("back"), store.events) }
        store.deckGate?.complete(Unit)
    }

    @Test
    fun pinEditAndShowUseFullBodiesAndClearRequiresConfirmation() {
        val store = LibraryActionsFake()
        show(store, onBack = { store.events.add("back") }, onCleared = { store.events.add("cleared") })

        searchFor("needle", store)
        rowMenu(R.string.library_pin)
        compose.waitUntil(5_000) { store.events.isNotEmpty() }
        rowMenu(R.string.library_edit)
        compose.waitUntil(5_000) { store.events.size >= 2 }
        tab(R.string.library_pinned)
        click(hasText("Favorite preview"))
        rowMenu(R.string.library_unpin)
        tab(R.string.library_recents)
        options(R.string.library_clear)
        clickButton(R.string.library_cancel)
        compose.runOnIdle {
            val body = store.bodies.getValue(2L)
            // Unpin waits for its Undo to expire or the screen to leave.
            assertEquals(listOf("pin:$body", "edit:$body", "show-favorite:${store.favorite}"), store.events)
        }
        options(R.string.library_clear)
        clickButton(R.string.library_clear_confirm)
        compose.runOnIdle { assertEquals(listOf("clear", "cleared"), store.events.takeLast(2)) }
    }

    @Test
    fun saveValidatesNameAndPreservesOrderAndDuplicatesFromAllSlideSources() {
        val store = LibraryActionsFake()
        val played = mutableListOf<SignDeck>()
        // This test is the only input method: a live keyboard at times undid the slide text it had just been given.
        compose.runOnUiThread { compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) }
        show(store, onPlay = { played.add(it) })

        tab(R.string.library_decks)
        deckMenu(R.string.library_edit_deck)
        val name = hasSetTextAction() and hasText(label(R.string.library_deck_name))
        val invalid = "🚉".repeat(MAX_DECK_NAME_LENGTH / 2) + "x"
        scroll(name)
        compose.onNode(name).performTextReplacement(invalid)
        compose.onNode(name).assertTextContains(invalid)
        scroll(hasText(label(R.string.library_save_deck)))
        compose.onNodeWithText(label(R.string.library_save_deck)).assertIsNotEnabled()
        scroll(name)
        compose.onNode(name).performTextReplacement("Night train")

        val entry = hasSetTextAction() and hasText(label(R.string.library_slide_text))
        scroll(entry)
        compose.onNode(entry).performTextReplacement("  Keep spaces\nand lines  ")
        click(R.string.library_add_slide)
        click(R.string.library_add_current)
        click(R.string.library_add_from_history)
        searchFor("needle", store)
        click(hasText("Same preview"))
        click(hasContentDescription(label(R.string.library_move_up_number, 2)))
        click(R.string.library_cancel)
        clickButton(R.string.library_keep_editing)
        click(R.string.library_save_deck)
        click(hasContentDescription(label(R.string.library_play)))
        compose.runOnIdle {
            val expected = SignDeck("Night train", listOf("B", "A", "A", "  Keep spaces\nand lines  ", "Current sign", store.bodies.getValue(2L)))
            assertEquals(3L to expected, store.saved)
            assertEquals(listOf(expected), played)
        }
    }

    @Test
    fun anInterruptedLibraryKeepsItsUnsavedDeckWhenReopened() {
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val store = LibraryActionsFake()
        val deckExists = androidx.compose.runtime.mutableStateOf(true)
        show(store, visible = { visible.value }, deckExists = { deckExists.value })
        tab(R.string.library_decks)
        deckMenu(R.string.library_edit_deck)
        val name = hasSetTextAction() and hasText(label(R.string.library_deck_name))
        scroll(name).performTextReplacement("Night bus")
        compose.runOnIdle { visible.value = false }
        compose.onNode(name).assertDoesNotExist()
        compose.runOnIdle { deckExists.value = false; visible.value = true }
        scroll(name).assertTextContains("Night bus")
        click(R.string.library_save_new)
        compose.runOnIdle { assertEquals(null to SignDeck("Night bus", listOf("A", "B", "A")), store.saved) }
    }

    private fun show(
        store: LibraryActionsFake,
        onSelect: (Long) -> Unit = {},
        onBack: () -> Unit = {},
        onCleared: () -> Unit = {},
        onPlay: (SignDeck) -> Unit = {},
        onShare: (Intent) -> Unit = { error("Unexpected share") },
        visible: () -> Boolean = { true },
        deckExists: () -> Boolean = { true },
        isCurrent: () -> Boolean = { true },
    ) {
        compose.setContent {
            val base = LocalContext.current
            val context = remember(base) {
                object : ContextWrapper(base) {
                    override fun startActivity(intent: Intent) = onShare(intent)
                }
            }
            if (visible()) CompositionLocalProvider(LocalContext provides context) {
                MaterialTheme {
                    LibraryScreen(
                        recents = store.bodies.keys.map { RecentItem(it, "Same preview") },
                        favorites = listOf(RecentItem(8L, "Favorite preview")),
                        decks = if (deckExists()) listOf(DeckInfo(3L, "Train", 3)) else emptyList(),
                        settings = SignPreferences(),
                        current = "Current sign",
                        actions = store,
                        onSelectRecent = onSelect,
                        onShowFavorite = { store.events.add("show-favorite:$it") },
                        onPlay = onPlay,
                        onBack = onBack,
                        onCleared = onCleared,
                        chats = emptyList(),
                        onOpenChat = {},
                        onStartChat = {},
                        onImportChat = {},
                        onEdit = { store.events.add("edit:$it") },
                        isCurrent = isCurrent,
                    )
                }
            }
        }
    }

    private fun searchFor(query: String, store: LibraryActionsFake) {
        compose.onNode(hasSetTextAction()).performTextReplacement(query)
        // Compose can be idle while the debounce is suspended, and result rows may be offscreen.
        compose.waitUntil(5_000) { store.completedSearch == query }
        compose.waitForIdle()
    }

    private fun scroll(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val window = compose.activity.window
        val decor = window.decorView
        val ime = WindowInsetsCompat.Type.ime()
        compose.runOnUiThread { WindowCompat.getInsetsController(window, decor).hide(ime) }
        // Pinned IMEs need not hide; the list viewport already excludes the keyboard.
        compose.waitForIdle()
        val list = compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        val target = compose.onNode(matcher).performScrollTo()
        // The lazy viewport extends behind the glass toolbar, which intercepts taps there.
        val toolbarBottom = compose.onNodeWithTag(LIBRARY_TOOLBAR_TAG).fetchSemanticsNode().boundsInRoot.bottom
        val covered = toolbarBottom - target.fetchSemanticsNode().boundsInRoot.top
        if (covered > 0f) {
            list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, -covered - 1f) }
        }
        assertTrue("Target should clear the library toolbar: $matcher", target.fetchSemanticsNode().boundsInRoot.top >= toolbarBottom)
        return target.assertIsDisplayed()
    }

    private fun click(id: Int) = click(hasText(label(id)))
    // The section tabs sit in the toolbar, outside the scrolling list.
    private fun tab(id: Int) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(label(R.string.library_working)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(label(id)).assertIsEnabled().performClick()
    }
    private fun click(matcher: SemanticsMatcher) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(label(R.string.library_working)).fetchSemanticsNodes().isEmpty()
        }
        scroll(matcher).assertIsEnabled().performClick()
    }

    private fun rowMenu(id: Int) = menu(hasContentDescription(label(R.string.library_row_actions)), id)
    private fun deckMenu(id: Int) = menu(hasContentDescription(label(R.string.library_deck_actions)), id)
    private fun options(id: Int) {
        compose.onNodeWithContentDescription(label(R.string.library_options)).assertIsEnabled().performClick()
        clickMenu(id)
    }
    private fun menu(button: SemanticsMatcher, id: Int) {
        click(button)
        clickMenu(id)
    }

    private fun clickMenu(id: Int) {
        compose.onNodeWithText(label(id)).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
    }
    /** Dialog buttons stay in view without scrolling, however long the text above them is. */
    private fun clickButton(id: Int) {
        compose.onNodeWithText(label(id)).assertIsDisplayed().assertIsEnabled().performClick()
    }
    private fun label(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

    private fun sharedText(chooser: Intent): String? {
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        return send.getStringExtra(Intent.EXTRA_TEXT)
    }
}

private class LibraryActionsFake : FeatureActions {
    val bodies = linkedMapOf(1L to "  First sign\nwith hidden details  ", 2L to "  Second sign\nwith a hidden needle  ")
    val favorite = "  Full favorite\nnot the preview  "
    val events = CopyOnWriteArrayList<String>()
    var deleted = emptySet<Long>()
    var saved: Pair<Long?, SignDeck>? = null
    var deleteFails = false
    var deckGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var deleteGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    @Volatile var staleSearchStarted = false
    @Volatile var staleSearchCancelled = false
    @Volatile var completedSearch: String? = null

    override suspend fun searchRecents(query: String): List<Long> {
        if (query == "stale") {
            staleSearchStarted = true
            try { awaitCancellation() } finally { staleSearchCancelled = true }
        }
        return bodies.filterValues { it.contains(query, ignoreCase = true) }.keys.toList().also { completedSearch = query }
    }
    override suspend fun recentText(id: Long) = bodies.getValue(id)
    override suspend fun favoriteText(id: Long) = favorite.also { check(id == 8L) }
    override suspend fun writeHistory(out: Writer) {
        bodies.values.forEachIndexed { index, body ->
            if (index != 0) out.write('\n'.code)
            out.write(body)
        }
    }
    override suspend fun deleteRecents(ids: Set<Long>) {
        events.add("delete:${ids.sorted()}")
        deleteGate?.await()
        check(!deleteFails)
        deleted = ids
    }
    override suspend fun clearSignAndRecents() { events.add("clear") }
    override suspend fun pin(text: String) { events.add("pin:$text") }
    override suspend fun unpin(id: Long) { events.add("unpin:$id") }
    override suspend fun displayText(text: String) { events.add("display:$text") }
    override suspend fun deck(id: Long): SignDeck {
        check(id == 3L)
        deckGate?.await()
        return saved?.second ?: SignDeck("Train", listOf("A", "B", "A"))
    }
    override suspend fun saveDeck(id: Long?, deck: SignDeck) { saved = id to deck }
    override suspend fun deleteDeck(id: Long) = error("Unexpected deck deletion")
    override suspend fun setPreferences(settings: SignPreferences) = error("Unexpected preferences update")
    override suspend fun exportBackup(includeContent: Boolean) = error("Unexpected backup")
    override suspend fun restoreBackup(backup: SignBackup, expectedRevision: Long) = error("Unexpected restore")
}
