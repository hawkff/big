package xyz.serenitty.big.sign

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.text.BreakIterator

// Compose lays out the whole field text on every keystroke. Drafts up to the longest sign the preview can
// still fit (MAX_FIT_LENGTH) stay in one continuous field; longer pastes are edited in windows of this size.
internal const val SIGN_DRAFT_SECTION_LENGTH = 8_192
// A store that ignores edits must not make the field retain every keystroke's draft.
private const val MAX_UNACKNOWLEDGED_DRAFTS = 8

internal class SignDraftSection(val index: Int, val count: Int, val start: Int, val end: Int) {
    fun read(text: String): String = text.substring(start, end)
}

internal fun signDraftSection(text: String, index: Int): SignDraftSection {
    val count = (text.length - 1).coerceAtLeast(0) / SIGN_DRAFT_SECTION_LENGTH + 1
    val page = index.coerceIn(0, count - 1)
    val start = text.signDraftBoundary(page * SIGN_DRAFT_SECTION_LENGTH)
    val end = if (page == count - 1) text.length else text.signDraftBoundary((page + 1) * SIGN_DRAFT_SECTION_LENGTH)
    return SignDraftSection(page, count, start, end)
}

internal fun signDraftSectionAt(text: String, offset: Int): SignDraftSection {
    val section = signDraftSection(text, offset / SIGN_DRAFT_SECTION_LENGTH)
    return if (offset >= section.end && section.index + 1 < section.count) {
        signDraftSection(text, section.index + 1)
    } else {
        section
    }
}

/**
 * The editor's view of the whole [draft]: the field shows draft[start, start + value.text.length).
 * [unacknowledged] holds drafts the parent may still echo back (the last acknowledged one first).
 */
internal data class SignDraftField(
    val draft: String,
    val start: Int,
    val value: TextFieldValue,
    val unacknowledged: List<String> = emptyList(),
) {
    /** The section holding the caret. A caret at the end of the window stays in the section the field shows. */
    val section: SignDraftSection get() {
        val caret = value.selection.end
        return signDraftSectionAt(draft, start + if (caret > 0 && caret == value.text.length) caret - 1 else caret)
    }

    /** Edits before the next frame all replace the displayed window. Only acknowledgments follow [latest]. */
    fun edit(edit: TextFieldValue, latest: SignDraftField = this): SignDraftField {
        // A composition that ends without a text change (finishComposingText) still lets the window move.
        val compositionEnded = value.composition != null && edit.composition == null
        if (edit.text == value.text && !compositionEnded && draft == latest.draft) {
            return copy(value = edit, unacknowledged = latest.unacknowledged)
        }
        val updated = if (value.text.length == draft.length) edit.text
            else draft.replaceRange(start, start + value.text.length, edit.text)
        val pending = if (updated == latest.draft) latest.unacknowledged else latest.pending(updated)
        // Moving the window would rewrite text around the composition and end the IME's conversion.
        if (edit.composition != null) return SignDraftField(updated, start, edit, pending)
        val first = signDraftSectionAt(updated, start + edit.selection.min)
        val last = if (edit.selection.collapsed) first else signDraftSectionAt(updated, start + edit.selection.max)
        val shift = start - first.start
        return SignDraftField(
            updated,
            first.start,
            TextFieldValue(
                updated.substring(first.start, last.end),
                TextRange(edit.selection.start + shift, edit.selection.end + shift),
            ),
            pending,
        )
    }

    fun clear() = SignDraftField("", 0, TextFieldValue(), pending(""))

    fun showSection(index: Int): SignDraftField {
        val section = signDraftSection(draft, index)
        return copy(start = section.start, value = TextFieldValue(section.read(draft)))
    }

    /** Accepts the parent's [text]: an echo of a local edit keeps the field; anything else replaces the draft. */
    fun sync(text: String): SignDraftField = when {
        text == draft -> if (unacknowledged.isEmpty()) this else copy(unacknowledged = emptyList())
        text in unacknowledged -> this
        else -> signDraftField(text)
    }

    private fun pending(updated: String) = (unacknowledged.ifEmpty { listOf(draft) } + updated).takeLast(MAX_UNACKNOWLEDGED_DRAFTS)
}

/** A field showing the last section of [text] with the caret at the end. */
internal fun signDraftField(text: String): SignDraftField {
    val last = signDraftSection(text, Int.MAX_VALUE)
    val visible = last.read(text)
    return SignDraftField(text, last.start, TextFieldValue(visible, TextRange(visible.length)))
}

/** The last grapheme boundary at or before [offset], or a code point boundary inside a grapheme longer than half a section. */
internal fun String.signDraftBoundary(offset: Int): Int {
    if (offset !in 1 until length) return offset
    // A bounded window keeps this cheap in a 2 MiB draft; only regional-indicator pairing needs more context.
    val start = signBoundary((offset - SIGN_DRAFT_SECTION_LENGTH / 2).coerceAtLeast(0))
    val graphemes = BreakIterator.getCharacterInstance()
    graphemes.setText(substring(start, signBoundary(minOf(length, offset + GRAPHEME_LOOKAHEAD))))
    val boundary = start + graphemes.preceding(offset - start + 1)
    if (boundary == start) return signBoundary(offset)
    // Flags pair regional indicators from the start of their run, which can lie before the window.
    if (boundary < length && codePointAt(boundary).isRegionalIndicator()) {
        var run = boundary
        while (run >= 2 && codePointBefore(run).isRegionalIndicator()) run -= 2
        if ((boundary - run) % 4 != 0) return if (boundary + 2 <= offset) boundary + 2 else boundary - 2
    }
    return boundary
}

private fun Int.isRegionalIndicator() = this in 0x1F1E6..0x1F1FF

/** [offset], moved back if it would split a surrogate pair or CRLF. */
internal fun String.signBoundary(offset: Int): Int {
    if (offset !in 1 until length) return offset
    val before = this[offset - 1]
    val after = this[offset]
    return if ((before.isHighSurrogate() && after.isLowSurrogate()) || (before == '\r' && after == '\n')) {
        offset - 1
    } else {
        offset
    }
}
