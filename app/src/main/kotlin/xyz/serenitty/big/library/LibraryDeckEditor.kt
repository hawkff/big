@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package xyz.serenitty.big.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.GroupNote
import xyz.serenitty.big.appearance.Gutter
import xyz.serenitty.big.appearance.SectionLabel
import xyz.serenitty.big.appearance.groupColor
import xyz.serenitty.big.appearance.groupRow
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.MAX_DECK_NAME_LENGTH
import xyz.serenitty.big.contract.SignDeck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

// A draft can contain full sign bodies; retain it in memory across rotation, not in the saved bundle.
internal class LibraryEditorState : ViewModel() {
    var draft by mutableStateOf<DeckDraft?>(null)
    var saving by mutableStateOf(false)
        private set
    var actionFailed by mutableStateOf(false)

    // Here, not in the screen, so commits started as the library leaves still finish.
    val recentRemovals = PendingRemovals(viewModelScope) { actionFailed = true }
    val favoriteRemovals = PendingRemovals(viewModelScope) { actionFailed = true }

    /** Starts the store calls for every pending removal. */
    fun commitRemovals(actions: FeatureActions) {
        recentRemovals.commit(actions::deleteRecents)
        favoriteRemovals.commit(remove = { ids -> unpin(actions, ids) })
    }

    /** Commits every pending removal and waits for all of them. False if any failed. */
    suspend fun flushRemovals(actions: FeatureActions): Boolean {
        // Both queues' writes are taken before waiting, so a write in either that fails meanwhile still counts.
        val writes = recentRemovals.flushWrites(actions::deleteRecents) + favoriteRemovals.flushWrites { ids -> unpin(actions, ids) }
        return writes.awaitAll().all { it }
    }

    private suspend fun unpin(actions: FeatureActions, ids: Set<Long>) {
        for (id in ids) actions.unpin(id)
    }

    fun save(actions: FeatureActions, asNew: Boolean) {
        val accepted = draft ?: return
        if (saving || !accepted.canSave) return
        saving = true
        viewModelScope.launch {
            try {
                actions.saveDeck(if (asNew) null else accepted.id, accepted.toDeck())
                draft = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                actionFailed = true
            } finally {
                saving = false
            }
        }
    }
}

internal data class DraftSlide(val id: Int, val text: String)

internal data class DeckDraft(
    val id: Long?,
    val original: SignDeck,
    val name: String = original.name,
    val slides: List<DraftSlide> = original.slides.mapIndexed(::DraftSlide),
    val nextSlideId: Int = slides.size,
    val entry: String = "",
    val pickingHistory: Boolean = false,
) {
    val dirty get() = entry.isNotEmpty() || toDeck() != original
    val nameTooLong get() = name.length > MAX_DECK_NAME_LENGTH
    val hasSlide get() = slides.any { it.text.isNotBlank() }
    val canSave get() = !nameTooLong && name.isNotBlank() && hasSlide && entry.isEmpty()

    fun toDeck() = SignDeck(name, slides.map { it.text })

    fun add(text: String): DeckDraft {
        require(text.isNotBlank())
        return copy(slides = slides + DraftSlide(nextSlideId, text), nextSlideId = nextSlideId + 1)
    }

    fun move(from: Int, to: Int) = copy(slides = slides.toMutableList().apply { add(to, removeAt(from)) })
}

internal fun LazyListScope.deckEditor(
    draft: DeckDraft,
    current: String,
    sourceMissing: Boolean,
    enabled: Boolean,
    onChange: (DeckDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    if (sourceMissing) item { Text(stringResource(R.string.library_original_deck_missing), LibraryBlock.padding(horizontal = Gutter)) }
    item {
        LibraryButtons(LibraryBlock) {
            Button(onSave, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), enabled = enabled && draft.canSave) {
                Text(stringResource(if (sourceMissing) R.string.library_save_new else R.string.library_save_deck))
            }
            LibraryButton(R.string.library_cancel, onCancel, enabled = enabled)
        }
    }
    item {
        OutlinedTextField(
            value = draft.name,
            onValueChange = { onChange(draft.copy(name = it)) },
            enabled = enabled,
            modifier = LibraryBlock.fillMaxWidth(),
            textStyle = LocalTextStyle.current.typed(),
            label = { Text(stringResource(R.string.library_deck_name)) },
            supportingText = {
                when {
                    draft.nameTooLong -> Text(stringResource(R.string.library_deck_name_too_long, MAX_DECK_NAME_LENGTH))
                    draft.name.isBlank() -> Text(stringResource(R.string.library_deck_name_required))
                }
            },
            isError = draft.nameTooLong,
            singleLine = true,
        )
    }
    item {
        val focus = LocalFocusManager.current
        Column(LibraryBlock) {
            OutlinedTextField(
                value = draft.entry,
                onValueChange = { onChange(draft.copy(entry = it)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                textStyle = LocalTextStyle.current.typed(),
                label = { Text(stringResource(R.string.library_slide_text)) },
                supportingText = {
                    if (draft.entry.isNotEmpty()) Text(stringResource(R.string.library_add_or_clear_slide))
                },
                minLines = 2,
                maxLines = 4,
            )
            LibraryButtons {
                LibraryButton(R.string.library_add_slide, onClick = {
                    focus.clearFocus()
                    onChange(draft.add(draft.entry).copy(entry = ""))
                }, enabled = enabled && draft.entry.isNotBlank())
                if (draft.entry.isNotEmpty()) LibraryButton(
                    R.string.library_clear_slide, { onChange(draft.copy(entry = "")) }, enabled = enabled,
                )
                LibraryButton(R.string.library_add_current, onClick = {
                    focus.clearFocus()
                    onChange(draft.add(current))
                }, enabled = enabled && current.isNotBlank())
                LibraryButton(R.string.library_add_from_history, onClick = {
                    focus.clearFocus()
                    onChange(draft.copy(pickingHistory = true))
                }, enabled = enabled)
            }
        }
    }
    item {
        SectionLabel(pluralStringResource(R.plurals.library_slide_count, draft.slides.size, draft.slides.size))
        if (!draft.hasSlide) GroupNote(stringResource(R.string.library_slide_required), Modifier.padding(bottom = 8.dp))
    }
    itemsIndexed(draft.slides, key = { _, slide -> slide.id }) { index, slide ->
        val number = index + 1
        ListItem(
            overlineContent = { Text(stringResource(R.string.library_slide_number, number)) },
            headlineContent = { LibraryPreview(slide.text) },
            trailingContent = {
                Row {
                    LibraryIconButton(Icons.Rounded.ArrowUpward, stringResource(R.string.library_move_up_number, number),
                        enabled = enabled && index > 0) { onChange(draft.move(index, index - 1)) }
                    LibraryIconButton(Icons.Rounded.ArrowDownward, stringResource(R.string.library_move_down_number, number),
                        enabled = enabled && index < draft.slides.lastIndex) { onChange(draft.move(index, index + 1)) }
                    LibraryIconButton(Icons.Rounded.Close, stringResource(R.string.library_remove_number, number), enabled = enabled) {
                        onChange(draft.copy(slides = draft.slides.filterNot { it.id == slide.id }))
                    }
                }
            },
            modifier = groupRow(index, draft.slides.size).semantics { isTraversalGroup = true },
            colors = libraryItemColors(groupColor()),
        )
    }
}
