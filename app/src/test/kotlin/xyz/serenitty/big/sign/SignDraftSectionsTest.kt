package xyz.serenitty.big.sign

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SignDraftSectionsTest {
    private val limit = SIGN_DRAFT_SECTION_LENGTH

    @Test
    fun aCompositionThatEndsWithoutAChangeLetsTheWindowMove() {
        val base = "a".repeat(limit - 1)
        val composed = base + "ni"
        val composing = signDraftField(base).edit(TextFieldValue(composed, TextRange(composed.length), TextRange(base.length, composed.length)))
        assertEquals(composed, composing.value.text)
        // finishComposingText: same text and caret, no composition.
        val finished = composing.edit(TextFieldValue(composed, TextRange(composed.length)))
        assertEquals(composed, finished.draft)
        assertTrue(finished.value.text.length <= limit)
        assertEquals(finished.section.read(composed), finished.value.text)
        assertEquals(composing.unacknowledged, finished.unacknowledged)
    }

    @Test
    fun aCaretAtTheEndOfTheWindowStaysInTheSectionShown() {
        val text = "a".repeat(2 * limit + 1)
        val shown = signDraftField(text).showSection(1)
        val atEnd = shown.edit(shown.value.copy(selection = TextRange(shown.value.text.length)))
        assertEquals(1, atEnd.section.index)
        assertEquals(3, atEnd.section.count)
        assertEquals(1, atEnd.edit(atEnd.value.copy(selection = TextRange(0))).section.index)
    }

    @Test
    fun twoCaretMovesBeforeRedrawKeepTheEndOfTheDisplayedSection() {
        val shown = signDraftField("a".repeat(limit) + "b".repeat(limit) + "tail").showSection(1)
        val first = shown.edit(shown.value.copy(selection = TextRange(limit - 1)))
        val end = shown.edit(shown.value.copy(selection = TextRange(limit)), latest = first)
        assertEquals(shown.start, end.start)
        assertEquals(shown.value.text, end.value.text)
        assertEquals(TextRange(limit), end.value.selection)
    }

    @Test
    fun editsAndRestoresSectionsOfADraftLargerThanTwoMiBWithoutLosingText() {
        val text = "a".repeat(limit - 1) + "🧭" + "b".repeat(limit - 2) + "\r\n" + "exact\r\n".repeat(310_000)
        assertTrue(text.length > 2 * 1024 * 1024)
        val first = signDraftSection(text, 0)
        val second = signDraftSection(text, 1)
        val third = signDraftSection(text, 2)
        assertEquals(limit - 1, first.end)
        assertTrue(second.read(text).startsWith("🧭"))
        assertTrue(third.read(text).startsWith("\r\n"))
        assertEquals(second.index, signDraftSectionAt(text, first.end).index)

        val field = signDraftField(text).showSection(1)
        assertEquals(second.read(text), field.value.text)
        val replacement = second.read(text) + "\r\n" + "z".repeat(limit)
        val edited = field.edit(TextFieldValue(replacement, TextRange(replacement.length)))
        assertEquals(text.substring(0, second.start) + replacement + text.substring(second.end), edited.draft)
        assertTrue(edited.section.index > second.index)
        assertEquals(edited.section.start, edited.start)
        assertEquals(edited.section.read(edited.draft), edited.value.text)
        val parts = buildString(edited.draft.length) {
            for (index in 0 until edited.section.count) {
                val section = signDraftSection(edited.draft, index)
                assertTrue(section.end - section.start in 1..(limit + 1))
                append(section.read(edited.draft))
            }
        }
        assertEquals(edited.draft, parts)
    }

    @Test
    fun shortDraftsAreOneContinuousSection() {
        val text = "Gate B\n" + "x".repeat(limit - 7)
        val section = signDraftSection(text, 3)
        assertEquals(1, section.count)
        assertEquals(text, section.read(text))
        assertEquals(text, signDraftField(text).value.text)
    }

    @Test
    fun sectionBoundariesKeepABaseLetterWithItsCombiningMarks() {
        val text = "a".repeat(limit - 1) + "e\u0301\u0323" + "b".repeat(limit)
        assertEquals(limit - 1, text.signDraftBoundary(limit))
        assertEquals(limit - 1, text.signDraftBoundary(limit + 1))
        assertEquals(limit + 2, text.signDraftBoundary(limit + 2))
        assertEquals(limit - 1, signDraftSection(text, 0).end)
        assertTrue(signDraftSection(text, 1).read(text).startsWith("e\u0301\u0323"))
    }

    @Test
    fun flagRunsPairFromTheStartOfTheWholeRun() {
        for ((prefix, flag, expected) in listOf(
            Triple("ab", "🇺🇸", limit - 2),
            Triple("aa", "🇦", limit - 2),
            Triple("a", "🇺🇸", limit - 3),
        )) {
            val text = prefix + flag.repeat(2 * limit / flag.length)
            assertEquals("$prefix + $flag", expected, text.signDraftBoundary(limit))
            val second = signDraftSection(text, 1).read(text)
            assertTrue("$prefix + $flag", second.startsWith(if (flag.length == 4) flag else flag + flag))
        }
    }

    @Test
    fun oneGraphemeLongerThanHalfASectionIsSplitBetweenCodePoints() {
        val text = "A" + "\u0301".repeat(3 * limit)
        for (index in 0 until signDraftSection(text, 0).count) {
            val section = signDraftSection(text, index)
            assertTrue(section.end - section.start in 1..limit)
        }
    }

    @Test
    fun largePasteIntoAnEmptyDraftOpensTheBoundedSectionAtTheCursor() {
        val paste = "North gate\n" + "🚉e\u0301".repeat(450_000)
        val field = signDraftField("").edit(TextFieldValue(paste, TextRange(paste.length)))
        assertEquals(paste, field.draft)
        val current = field.section
        assertEquals(current.count - 1, current.index)
        assertEquals(current.start, field.start)
        val visible = field.value.text
        assertEquals(current.read(paste), visible)
        assertEquals(TextRange(visible.length), field.value.selection)
        assertTrue(visible.length <= limit * 3 / 2)
        assertTrue(visible.startsWith("🚉") || visible.startsWith("e\u0301"))
        assertEquals(paste, (0 until current.count).joinToString("") { signDraftSection(paste, it).read(paste) })
    }

    @Test
    fun compositionAcrossTheSectionLengthKeepsTheWindowUntilCommitted() {
        val base = "a".repeat(limit - 2)
        var field = signDraftField(base)
        field = field.edit(TextFieldValue(base + "ni", TextRange(limit), composition = TextRange(limit - 2, limit)))
        // The draft now has two sections, but the composing word spans their boundary.
        field = field.edit(TextFieldValue(base + "nih", TextRange(limit + 1), composition = TextRange(limit - 2, limit + 1)))
        assertEquals(base + "nih", field.draft)
        assertEquals(0, field.start)
        assertEquals(TextRange(limit - 2, limit + 1), field.value.composition)
        field = field.edit(TextFieldValue(base + "nihao", TextRange(limit + 3), composition = TextRange(limit - 2, limit + 3)))
        assertEquals(0, field.start)
        assertEquals(TextRange(limit - 2, limit + 3), field.value.composition)

        // Ending the composition without a text change moves the window to the caret's section.
        field = field.edit(TextFieldValue(base + "nihao", TextRange(limit + 3)))
        assertEquals(limit, field.start)
        assertEquals("hao", field.value.text)
        field = field.edit(TextFieldValue("hao ", TextRange(4)))
        assertEquals(base + "nihao ", field.draft)
        assertEquals(limit, field.start)
        assertEquals("hao ", field.value.text)
        assertEquals(TextRange(4), field.value.selection)
    }

    @Test
    fun editsBeforeRedrawKeepTheOriginalWindowAndAcceptIntermediateEchoes() {
        val text = "a".repeat(limit) + "b".repeat(limit) + "tail"
        val shown = signDraftField(text).showSection(1)
        val first = shown.edit(TextFieldValue("x", TextRange(1)))
        val second = shown.edit(TextFieldValue("xy", TextRange(2)), latest = first)
        assertSame(second, second.sync(first.draft))
        assertEquals("a".repeat(limit) + "xytail", second.draft)
    }

    @Test
    fun delayedEchoOfALocalEditKeepsTheCaret() {
        val field = signDraftField("ab").edit(TextFieldValue("ab", TextRange(1)))
        val typed = field.edit(TextFieldValue("axb", TextRange(2), composition = TextRange(1, 2)))
        assertSame(typed, typed.sync("ab"))
        val acknowledged = typed.sync("axb")
        assertEquals(typed.value, acknowledged.value)
        assertEquals(emptyList<String>(), acknowledged.unacknowledged)

        val again = acknowledged.edit(TextFieldValue("axyb", TextRange(3)))
            .edit(TextFieldValue("axyzb", TextRange(4)))
        assertSame(again, again.sync("axb"))
        assertSame(again, again.sync("axyb"))
        assertEquals(TextRange(4), again.sync("axyzb").value.selection)
    }

    @Test
    fun externalReplacementSelectsTheLastSectionWithTheCaretAtTheEnd() {
        val field = signDraftField("Draft").edit(TextFieldValue("Draft", TextRange(0)))
        val reply = "On my way " + "x".repeat(10_000)
        val replaced = field.sync(reply)
        assertEquals(reply, replaced.draft)
        val last = signDraftSection(reply, Int.MAX_VALUE)
        assertEquals(1, last.index)
        assertEquals(last.start, replaced.start)
        assertEquals(last.read(reply), replaced.value.text)
        assertEquals(TextRange(replaced.value.text.length), replaced.value.selection)

        // A replacement that shares the visible page still moves the caret to the end.
        val shared = signDraftField("Gate B").edit(TextFieldValue("Gate B", TextRange(2))).sync("Gate B\nNorth")
        assertEquals(TextRange("Gate B\nNorth".length), shared.value.selection)
    }

    @Test
    fun clearEmptiesTheWholeDraftNotOnlyTheWindow() {
        val text = "x".repeat(3 * limit)
        val cleared = signDraftField(text).clear()
        assertEquals("", cleared.draft)
        assertSame(cleared, cleared.sync(text))
        assertEquals(emptyList<String>(), cleared.sync("").unacknowledged)
    }
}
