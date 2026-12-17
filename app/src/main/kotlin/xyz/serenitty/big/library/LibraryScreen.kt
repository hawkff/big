@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package xyz.serenitty.big.library

import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.EmptyState
import xyz.serenitty.big.appearance.Gutter
import xyz.serenitty.big.appearance.IconDisc
import xyz.serenitty.big.appearance.MessageField
import xyz.serenitty.big.appearance.groupColor
import xyz.serenitty.big.appearance.groupRow
import xyz.serenitty.big.appearance.tonal
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.ChatSummary
import xyz.serenitty.big.contract.DeckInfo
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.glass.GlassScaffold
import xyz.serenitty.big.state.RecentItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val LIBRARY_TOOLBAR_TAG = "library_toolbar"

private enum class LibrarySection(@StringRes val label: Int) {
    Recents(R.string.library_recents), Pinned(R.string.library_pinned), Decks(R.string.library_decks), Chats(R.string.library_chats),
}

/**
 * [onShowFavorite] shows a pinned phrase's full text, after pending removals commit and while the library is current.
 * [onEdit] receives a sign's full text for the editor; rows offer Edit only when it is set.
 * [isCurrent] is checked after each suspension, right before showing, editing, playing or sharing,
 * so a result that arrives after the library stopped being the current screen is dropped.
 * [chats] are saved chat summaries; [onOpenChat] opens one locked, [onStartChat] starts an unsaved chat and
 * [onImportChat] picks an exported chat file to import.
 */
@Composable
fun LibraryScreen(
    recents: List<RecentItem>,
    favorites: List<RecentItem>,
    decks: List<DeckInfo>,
    settings: SignPreferences,
    current: String,
    actions: FeatureActions,
    onSelectRecent: (Long) -> Unit,
    onShowFavorite: (String) -> Unit,
    onPlay: (SignDeck) -> Unit,
    onBack: () -> Unit,
    onCleared: () -> Unit,
    chats: List<ChatSummary>,
    onOpenChat: (Long) -> Unit,
    onStartChat: () -> Unit,
    onImportChat: () -> Unit,
    onEdit: ((String) -> Unit)? = null,
    isCurrent: () -> Boolean = { true },
) {
    var section by rememberSaveable { mutableStateOf(LibrarySection.Recents) }
    var query by remember { mutableStateOf("") }
    var pickerQuery by remember { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    var confirmation by remember { mutableStateOf<LibraryConfirmation?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val focus = LocalFocusManager.current
    val snackbars = remember { SnackbarHostState() }
    val latestActions by rememberUpdatedState(actions)
    val latestIsCurrent by rememberUpdatedState(isCurrent)

    val activity = LocalActivity.current
    val editor = remember(activity) {
        (activity as? ViewModelStoreOwner)?.let { ViewModelProvider(it)[LibraryEditorState::class.java] }
            ?: LibraryEditorState()
    }
    // An incoming sign can close the library without a Back press. Retain its unsaved deck in memory.
    val draft = editor.draft
    val sourceMissing = draft?.id != null && decks.none { it.id == draft.id }
    val picking = draft?.pickingHistory == true
    val busy = actionBusy || editor.saving
    val recentRemovals = editor.recentRemovals
    val favoriteRemovals = editor.favoriteRemovals
    val hidden = recentRemovals.hidden
    val visibleFavorites = favorites.filterNot { it.id in favoriteRemovals.hidden }
    val selectedRecents = remember(recents, selectedIds, hidden) {
        if (selectedIds.isEmpty()) emptySet()
        else recents.mapNotNullTo(mutableSetOf()) { row -> row.id.takeIf { it in selectedIds && it !in hidden } }
    }

    fun notify(@StringRes message: Int) {
        scope.launch { snackbars.showSnackbar(context.getString(message)) }
    }
    LaunchedEffect(editor.actionFailed) {
        if (editor.actionFailed) {
            editor.actionFailed = false
            notify(R.string.library_action_failed)
        }
    }

    // Removals commit when their snackbar ends or is replaced, or when the screen stops or leaves.
    val deleteRecents: suspend (Set<Long>) -> Unit = { latestActions.deleteRecents(it) }
    val unpinFavorites: suspend (Set<Long>) -> Unit = { ids -> for (id in ids) latestActions.unpin(id) }
    var undoJob by remember { mutableStateOf<Job?>(null) }
    var undoRemovals by remember { mutableStateOf<PendingRemovals?>(null) }
    var undoIds by remember { mutableStateOf(emptySet<Long>()) }
    // A commit from outside, such as before a shared sign is shown, claims the rows; their Undo can no longer work.
    val undoClaimed = undoRemovals?.let { removals -> undoIds.isNotEmpty() && undoIds.none { it in removals.pending } } == true
    LaunchedEffect(undoClaimed) { if (undoClaimed) undoJob?.cancel() }
    LaunchedEffect(recents) { recentRemovals.forget(recents.map { it.id }) }
    LaunchedEffect(favorites) { favoriteRemovals.forget(favorites.map { it.id }) }
    fun commitRemovals() {
        undoJob?.cancel()
        editor.commitRemovals(latestActions)
    }
    DisposableEffect(editor) { onDispose(::commitRemovals) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { commitRemovals() }
    suspend fun flushRemovals(): Boolean {
        undoJob?.cancel()
        return editor.flushRemovals(latestActions)
    }
    fun remove(removals: PendingRemovals, commit: suspend (Set<Long>) -> Unit, ids: Set<Long>, message: String) {
        if (ids.isEmpty()) return
        removals.hide(ids)
        // Cancelling the previous Undo commits its rows, so one snackbar never hides another's Undo.
        undoJob?.cancel()
        snackbars.currentSnackbarData?.dismiss()
        undoRemovals = removals
        undoIds = ids
        undoJob = scope.launch {
            var undone = false
            try {
                val result = snackbars.showSnackbar(message, context.getString(R.string.library_undo), duration = SnackbarDuration.Long)
                undone = result == SnackbarResult.ActionPerformed
            } finally {
                if (undone) removals.undo(ids) else removals.commit(commit, ids)
            }
        }
    }
    fun removeRecents(ids: Set<Long>) =
        remove(recentRemovals, deleteRecents, ids, resources.getQuantityString(R.plurals.library_deleted_count, ids.size, ids.size))
    fun removeFavorite(id: Long) = remove(favoriteRemovals, unpinFavorites, setOf(id), context.getString(R.string.library_unpinned))

    fun runAction(block: suspend () -> Unit) {
        if (actionBusy || editor.saving) return
        actionBusy = true
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify(R.string.library_action_failed)
            } finally {
                actionBusy = false
            }
        }
    }
    // Showing text records a recent, which a later delete of the same text would remove again.
    fun runShowing(block: suspend () -> Unit) = runAction { if (flushRemovals()) block() }
    fun launchShare(send: Intent) {
        if (latestIsCurrent()) context.startActivity(Intent.createChooser(send, null))
    }
    suspend fun share(text: String) = launchShare(libraryShareIntent(context, text))
    fun finishSelecting() {
        selecting = false
        selectedIds = emptySet()
    }
    fun back() {
        focus.clearFocus()
        when {
            draft != null && busy -> Unit
            picking -> {
                editor.draft = draft?.copy(pickingHistory = false)
                pickerQuery = ""
            }
            draft != null && draft.dirty -> confirmation = LibraryConfirmation(
                R.string.library_discard_title, R.string.library_discard_message,
                R.string.library_discard, R.string.library_keep_editing,
            ) { editor.draft = null }
            draft != null -> editor.draft = null
            selecting -> finishSelecting()
            else -> onBack()
        }
    }
    // Plain Back from the list, even while busy, is left to the navigation host for the predictive back preview.
    BackHandler(enabled = selecting || draft != null) { back() }

    GlassScaffold(
        settings = settings,
        toolbar = {
            // Tagged as a whole, so tests know how far the bar reaches over the list.
            Column(Modifier.testTag(LIBRARY_TOOLBAR_TAG)) {
                val ink = LocalContentColor.current
                val colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                    navigationIconContentColor = ink,
                    titleContentColor = ink,
                    actionIconContentColor = ink,
                )
                val noInsets = WindowInsets(0, 0, 0, 0)
                if (selecting && draft == null) TopAppBar(
                    title = {
                        Text(
                            pluralStringResource(R.plurals.library_selected_count, selectedRecents.size, selectedRecents.size),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    },
                    navigationIcon = {
                        LibraryIconButton(Icons.Rounded.Close, stringResource(R.string.library_done), enabled = !busy, onClick = ::finishSelecting)
                    },
                    actions = {
                        val chosen = !busy && selectedRecents.isNotEmpty()
                        LibraryIconButton(Icons.Rounded.Share, stringResource(R.string.library_share_selected), enabled = chosen) {
                            val ids = selectedRecents.toList()
                            runAction {
                                launchShare(libraryHistoryShareIntent(context) { out ->
                                    ids.forEachIndexed { index, id ->
                                        if (index != 0) out.write("\n")
                                        out.write(actions.recentText(id))
                                    }
                                })
                                finishSelecting()
                            }
                        }
                        LibraryIconButton(Icons.Rounded.Delete, stringResource(R.string.library_delete_selected), enabled = chosen) {
                            removeRecents(selectedRecents)
                            finishSelecting()
                        }
                    },
                    windowInsets = noInsets,
                    colors = colors,
                ) else TopAppBar(
                    title = {
                        val title = when {
                            picking -> R.string.library_add_from_history
                            draft == null -> R.string.library_title
                            draft.id == null -> R.string.library_new_deck
                            else -> R.string.library_edit_deck
                        }
                        Text(stringResource(title), Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        LibraryIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.library_back), enabled = !busy || draft == null, onClick = ::back)
                    },
                    actions = {
                        if (busy) {
                            val working = stringResource(R.string.library_working)
                            CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = working })
                        }
                        if (draft == null) LibraryMenu(stringResource(R.string.library_options), enabled = !busy, items = buildList {
                            if (section == LibrarySection.Recents) {
                                add(LibraryAction(R.string.library_select, Icons.Rounded.CheckBox, recents.any { it.id !in hidden }) {
                                    selecting = true
                                })
                            }
                            // Share All streams the store's history, so it waits until no deleted row is still stored.
                            val shareable = !recentRemovals.outstanding && recents.any { it.id !in hidden }
                            add(LibraryAction(R.string.library_share_all, Icons.Rounded.Share, shareable) {
                                runAction {
                                    if (recentRemovals.flush(deleteRecents)) {
                                        launchShare(libraryHistoryShareIntent(context, actions::writeHistory))
                                    }
                                }
                            })
                            add(LibraryAction(R.string.library_clear, Icons.Rounded.DeleteSweep, recents.isNotEmpty() || current.isNotEmpty()) {
                                confirmation = LibraryConfirmation(R.string.library_clear, R.string.library_clear_message, R.string.library_clear_confirm) {
                                    runAction {
                                        actions.clearSignAndRecents()
                                        recentRemovals.retire()
                                        if (undoRemovals === recentRemovals) undoJob?.cancel()
                                        onCleared()
                                    }
                                }
                            })
                        })
                    },
                    windowInsets = noInsets,
                    colors = colors,
                )
                if (draft == null && !selecting) LibraryTabs(section, enabled = !busy) { tab ->
                    if (section != tab) {
                        focus.clearFocus()
                        section = tab
                    }
                }
            }
        },
        body = { padding ->
            val direction = LocalLayoutDirection.current
            // Opaque, so a row being swiped covers the delete background behind it.
            val rowColors = libraryItemColors(groupColor())
            // Keep focused fields above the keyboard while allowing rows to scroll behind the glass.
            Box(
                Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())
                    .consumeWindowInsets(padding).imePadding(),
            ) {
                val searching = picking || (draft == null && section == LibrarySection.Recents)
                val activeQuery = if (picking) pickerQuery else query
                val history = if (searching) searchHistory(actions, recents, activeQuery) else null
                key(section, draft != null, picking) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = padding.calculateStartPadding(direction),
                            top = padding.calculateTopPadding() + 8.dp,
                            end = padding.calculateEndPadding(direction),
                            bottom = 24.dp,
                        ),
                    ) {
                        when {
                            history != null -> {
                                item {
                                    SearchField(activeQuery, stringResource(R.string.library_search), LibraryBlock.fillMaxWidth()) {
                                        if (picking) pickerQuery = it else query = it
                                    }
                                }
                                when (history) {
                                    is HistoryResults.Rows -> {
                                        val rows = history.items.filterNot { it.id in hidden }
                                        if (rows.isEmpty()) item {
                                            if (activeQuery.isEmpty()) LibraryEmpty(Icons.Rounded.History, R.string.library_no_recents)
                                            else LibraryStatus(R.string.library_no_results)
                                        }
                                        itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                                            val group = groupRow(index, rows.size)
                                            when {
                                                picking -> ListItem(
                                                    headlineContent = { LibraryPreview(row.preview) },
                                                    modifier = group.clickable(
                                                        enabled = !busy,
                                                        onClickLabel = stringResource(R.string.library_add_to_deck),
                                                        role = Role.Button,
                                                    ) {
                                                        runAction {
                                                            val text = actions.recentText(row.id)
                                                            editor.draft = editor.draft?.add(text)?.copy(pickingHistory = false)
                                                            pickerQuery = ""
                                                        }
                                                    },
                                                    trailingContent = { Icon(Icons.Rounded.Add, contentDescription = null) },
                                                    colors = rowColors,
                                                )
                                                selecting -> {
                                                    val checked = row.id in selectedRecents
                                                    ListItem(
                                                        headlineContent = { LibraryPreview(row.preview) },
                                                        modifier = group.toggleable(checked, enabled = !busy, role = Role.Checkbox) {
                                                            selectedIds = if (checked) selectedIds - row.id else selectedIds + row.id
                                                        },
                                                        leadingContent = { Checkbox(checked, onCheckedChange = null) },
                                                        colors = rowColors,
                                                    )
                                                }
                                                else -> SwipeToRemove(group, enabled = !busy, onRemove = { removeRecents(setOf(row.id)) }) {
                                                    LibraryItem(
                                                        row.preview, enabled = !busy, colors = rowColors,
                                                        onShow = {
                                                            focus.clearFocus()
                                                            runShowing { if (latestIsCurrent()) onSelectRecent(row.id) }
                                                        },
                                                        onLongClick = {
                                                            focus.clearFocus()
                                                            selecting = true
                                                            selectedIds = setOf(row.id)
                                                        },
                                                        menu = buildList {
                                                            if (onEdit != null) add(LibraryAction(R.string.library_edit, Icons.Rounded.Edit) {
                                                                runShowing {
                                                                    val text = actions.recentText(row.id)
                                                                    if (latestIsCurrent()) onEdit(text)
                                                                }
                                                            })
                                                            add(LibraryAction(R.string.library_pin, Icons.Rounded.PushPin) {
                                                                runAction {
                                                                    actions.pin(actions.recentText(row.id))
                                                                    notify(R.string.library_pinned_message)
                                                                }
                                                            })
                                                            add(LibraryAction(R.string.library_share, Icons.Rounded.Share) {
                                                                runAction { share(actions.recentText(row.id)) }
                                                            })
                                                            add(LibraryAction(R.string.library_delete, Icons.Rounded.Delete) {
                                                                removeRecents(setOf(row.id))
                                                            })
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    HistoryResults.Loading -> item { LibraryStatus(R.string.library_searching) }
                                    HistoryResults.Failed -> item { LibraryStatus(R.string.library_search_failed) }
                                }
                            }
                            draft != null -> deckEditor(
                                draft = draft,
                                current = current,
                                sourceMissing = sourceMissing,
                                enabled = !busy,
                                onChange = { editor.draft = it },
                                onCancel = ::back,
                                onSave = {
                                    focus.clearFocus()
                                    editor.save(actions, asNew = sourceMissing)
                                },
                            )
                            section == LibrarySection.Pinned -> {
                                if (visibleFavorites.isEmpty()) item { LibraryEmpty(Icons.Rounded.PushPin, R.string.library_no_pinned) }
                                itemsIndexed(visibleFavorites, key = { _, row -> row.id }) { index, row ->
                                    SwipeToRemove(groupRow(index, visibleFavorites.size), enabled = !busy, onRemove = { removeFavorite(row.id) }) {
                                        LibraryItem(
                                            row.preview, enabled = !busy, colors = rowColors,
                                            onShow = {
                                                runShowing {
                                                    val text = actions.favoriteText(row.id)
                                                    if (latestIsCurrent()) onShowFavorite(text)
                                                }
                                            },
                                            menu = buildList {
                                                if (onEdit != null) add(LibraryAction(R.string.library_edit, Icons.Rounded.Edit) {
                                                    runShowing {
                                                        val text = actions.favoriteText(row.id)
                                                        if (latestIsCurrent()) onEdit(text)
                                                    }
                                                })
                                                add(LibraryAction(R.string.library_unpin, Icons.Rounded.PushPin) { removeFavorite(row.id) })
                                                add(LibraryAction(R.string.library_share, Icons.Rounded.Share) {
                                                    runAction { share(actions.favoriteText(row.id)) }
                                                })
                                            },
                                        )
                                    }
                                }
                            }
                            section == LibrarySection.Chats -> {
                                item {
                                    LibraryButtons(LibraryBlock) {
                                        FilledTonalButton(onClick = onStartChat, Modifier.sizeIn(minHeight = 48.dp), enabled = !busy) {
                                            Icon(Icons.Rounded.Forum, contentDescription = null)
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.library_start_chat))
                                        }
                                        LibraryButton(R.string.library_import_chat, { if (latestIsCurrent()) onImportChat() }, enabled = !busy)
                                    }
                                }
                                if (chats.isEmpty()) item { LibraryEmpty(Icons.Rounded.Forum, R.string.library_no_chats) }
                                itemsIndexed(chats, key = { _, chat -> chat.id }) { index, chat ->
                                    ListItem(
                                        headlineContent = {
                                            // The vault withholds the titles of locked chats and of chats that block screenshots.
                                            val title = chat.title
                                            if (title != null) Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.typed())
                                            else Text(stringResource(if (chat.locked) R.string.library_locked_chat else R.string.library_protected_chat))
                                        },
                                        supportingContent = { Text(DateUtils.formatDateTime(context, chat.updatedAt, DateUtils.FORMAT_SHOW_DATE)) },
                                        leadingContent = { IconDisc(if (chat.locked) Icons.Rounded.Lock else Icons.Rounded.Forum) },
                                        modifier = groupRow(index, chats.size).clickable(
                                            enabled = !busy, onClickLabel = stringResource(R.string.library_open_chat), role = Role.Button,
                                        ) { if (latestIsCurrent()) onOpenChat(chat.id) },
                                        colors = rowColors,
                                    )
                                }
                            }
                            else -> {
                                item {
                                    FilledTonalButton(
                                        onClick = { editor.draft = DeckDraft(null, SignDeck("", emptyList())) },
                                        modifier = LibraryBlock.sizeIn(minHeight = 48.dp),
                                        enabled = !busy,
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.library_new_deck))
                                    }
                                }
                                if (decks.isEmpty()) item { LibraryEmpty(Icons.Rounded.Slideshow, R.string.library_no_decks) }
                                itemsIndexed(decks, key = { _, deck -> deck.id }) { index, deck ->
                                    ListItem(
                                        headlineContent = { Text(deck.name, Modifier.semantics { heading() }, style = LocalTextStyle.current.typed()) },
                                        supportingContent = { Text(pluralStringResource(R.plurals.library_slide_count, deck.count, deck.count)) },
                                        trailingContent = {
                                            Row(RowEndControl, verticalAlignment = Alignment.CenterVertically) {
                                                FilledTonalIconButton(onClick = {
                                                    runShowing {
                                                        val loaded = actions.deck(deck.id)
                                                        check(loaded.slides.isNotEmpty())
                                                        if (latestIsCurrent()) onPlay(loaded)
                                                    }
                                                }, enabled = !busy && deck.count > 0) {
                                                    Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.library_play))
                                                }
                                                LibraryMenu(stringResource(R.string.library_deck_actions), enabled = !busy, items = listOf(
                                                    LibraryAction(R.string.library_edit_deck, Icons.Rounded.Edit) {
                                                        runAction {
                                                            val loaded = actions.deck(deck.id)
                                                            if (latestIsCurrent()) editor.draft = DeckDraft(deck.id, loaded)
                                                        }
                                                    },
                                                    LibraryAction(R.string.library_delete, Icons.Rounded.Delete) {
                                                        confirmation = LibraryConfirmation(
                                                            R.string.library_delete_deck, R.string.library_delete_deck_message, R.string.library_delete,
                                                        ) { runAction { actions.deleteDeck(deck.id) } }
                                                    },
                                                ))
                                            }
                                        },
                                        modifier = groupRow(index, decks.size).semantics { isTraversalGroup = true },
                                        colors = rowColors,
                                    )
                                }
                            }
                        }
                    }
                }
                SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
            }
        },
    )
    confirmation?.let { prompt ->
        LibraryConfirmDialog(prompt, onDismiss = { confirmation = null }, onConfirm = {
            confirmation = null
            prompt.onConfirm()
        })
    }
}

private sealed interface HistoryResults {
    data class Rows(val items: List<RecentItem>) : HistoryResults
    data object Loading : HistoryResults
    data object Failed : HistoryResults
}

@Composable
private fun searchHistory(actions: FeatureActions, recents: List<RecentItem>, query: String): HistoryResults {
    if (query.isEmpty()) return HistoryResults.Rows(recents)
    val result = remember(actions, recents, query) { mutableStateOf<HistoryResults>(HistoryResults.Loading) }
    LaunchedEffect(result) {
        delay(175)
        result.value = try {
            val matched = actions.searchRecents(query).toHashSet()
            HistoryResults.Rows(recents.filter { it.id in matched })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            HistoryResults.Failed
        }
    }
    return result.value
}

/** A row entry; the same list feeds the overflow menu and the TalkBack custom actions. */
private class LibraryAction(
    @StringRes val label: Int,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val run: () -> Unit,
)

@Composable
private fun LibraryItem(
    preview: String,
    enabled: Boolean,
    colors: ListItemColors,
    onShow: () -> Unit,
    menu: List<LibraryAction>,
    onLongClick: (() -> Unit)? = null,
) {
    val labels = menu.map { stringResource(it.label) }
    ListItem(
        headlineContent = { LibraryPreview(preview) },
        modifier = Modifier
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = stringResource(R.string.library_show),
                onLongClickLabel = onLongClick?.let { stringResource(R.string.library_select) },
                onLongClick = onLongClick,
                onClick = onShow,
            )
            .semantics {
                if (enabled) customActions = menu.mapIndexed { index, action ->
                    CustomAccessibilityAction(labels[index]) { action.run(); true }
                }
            },
        trailingContent = {
            LibraryMenu(
                stringResource(R.string.library_row_actions), enabled,
                listOf(LibraryAction(R.string.library_show, Icons.Rounded.Fullscreen, run = onShow)) + menu,
                RowEndControl,
            )
        },
        colors = colors,
    )
}

@Composable
private fun SwipeToRemove(modifier: Modifier, enabled: Boolean, onRemove: () -> Unit, content: @Composable RowScope.() -> Unit) {
    // Not saveable: a row restored by Undo reuses its lazy key and must not restore a dismissed swipe.
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) { Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer) }
        },
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        gesturesEnabled = enabled,
        onDismiss = { onRemove() },
        content = content,
    )
}

@Composable
private fun LibraryMenu(label: String, enabled: Boolean, items: List<LibraryAction>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        LibraryIconButton(Icons.Rounded.MoreVert, label, enabled = enabled) { open = true }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            for (item in items) DropdownMenuItem(
                text = { Text(stringResource(item.label)) },
                onClick = {
                    open = false
                    item.run()
                },
                leadingIcon = { Icon(item.icon, contentDescription = null) },
                enabled = item.enabled,
            )
        }
    }
}

@Composable
internal fun LibraryIconButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(icon, contentDescription = label) }
}

/** List colors that follow the scaffold's readable ink instead of the theme's surface roles. */
@Composable
internal fun libraryItemColors(containerColor: Color = Color.Transparent): ListItemColors {
    val ink = LocalContentColor.current
    return ListItemDefaults.colors(
        containerColor = containerColor,
        headlineColor = ink,
        leadingIconColor = ink,
        overlineColor = ink,
        supportingColor = ink,
        trailingIconColor = ink,
    )
}

/** Moves a 48 dp icon button at the end of a row so its icon lines up with the radios and chevrons of other rows. */
private val RowEndControl = Modifier.offset(x = 12.dp)

/** Side margins for list content that stands alone above the rows, with room below it. */
internal val LibraryBlock = Modifier.padding(start = Gutter, end = Gutter, bottom = 12.dp)

/** The library's sections as pills that scroll sideways when large text makes them wider than the screen. */
@Composable
private fun LibraryTabs(selected: LibrarySection, enabled: Boolean, onSelect: (LibrarySection) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = Gutter, end = Gutter, bottom = 4.dp)
            .selectableGroup().alpha(if (enabled) 1f else 0.38f),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (tab in LibrarySection.entries) {
            val chosen = tab == selected
            Text(
                stringResource(tab.label),
                // A 48 dp slot around a 40 dp pill, like the quick replies.
                Modifier.minimumInteractiveComponentSize().clip(CircleShape)
                    .then(if (chosen) Modifier.background(colors.primary) else Modifier.tonal(CircleShape))
                    .selectable(chosen, enabled = enabled, role = Role.Tab) { onSelect(tab) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                color = if (chosen) colors.onPrimary else LocalContentColor.current,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SearchField(query: String, name: String, modifier: Modifier, onChange: (String) -> Unit) {
    // The field keeps the selection and IME composition; the screen owns only the text.
    var field by remember { mutableStateOf(TextFieldValue(query)) }
    val shown = if (field.text == query) field else TextFieldValue(query)
    MessageField(
        shown,
        {
            field = it
            if (it.text != query) onChange(it.text)
        },
        name = name, placeholder = name, modifier = modifier, singleLine = true,
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
    )
}

@Composable
internal fun LibraryEmpty(icon: ImageVector, @StringRes text: Int) = EmptyState(icon, stringResource(text))

@Composable
internal fun LibraryPreview(text: String, maxLines: Int = 3) {
    val limit = 256
    val preview = if (text.length <= limit) text else {
        val end = if (text[limit - 1].isHighSurrogate() && text[limit].isLowSurrogate()) limit - 1 else limit
        text.substring(0, end) + "…"
    }
    Text(preview, maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.typed())
}

@Composable
private fun LibraryStatus(@StringRes text: Int) {
    Text(
        stringResource(text),
        LibraryBlock.padding(horizontal = Gutter).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun LibraryButton(@StringRes label: Int, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    TextButton(onClick, modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), enabled = enabled) {
        Text(stringResource(label))
    }
}

@Composable
internal fun LibraryButtons(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

private data class LibraryConfirmation(
    @StringRes val title: Int,
    @StringRes val message: Int,
    @StringRes val confirm: Int,
    @StringRes val cancel: Int = R.string.library_cancel,
    val onConfirm: () -> Unit,
)

@Composable
private fun LibraryConfirmDialog(prompt: LibraryConfirmation, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(prompt.title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text(stringResource(prompt.message))
                LibraryButtons {
                    LibraryButton(prompt.cancel, onDismiss)
                    LibraryButton(prompt.confirm, onConfirm)
                }
            }
        }
    }
}
