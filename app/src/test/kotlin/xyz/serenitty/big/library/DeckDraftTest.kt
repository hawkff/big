package xyz.serenitty.big.library

import xyz.serenitty.big.contract.MAX_DECK_NAME_LENGTH
import xyz.serenitty.big.contract.SignDeck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckDraftTest {
    @Test
    fun saveRequiresABoundedNameAndNonblankSlideWithNoPendingText() {
        val name = "🚉".repeat(MAX_DECK_NAME_LENGTH / 2)
        val empty = DeckDraft(null, SignDeck(name, emptyList()))
        assertFalse(empty.canSave)
        assertFalse(DeckDraft(null, SignDeck(name, listOf(" \n"))).canSave)
        val ready = empty.add("  Station\n2  ")
        assertTrue(ready.canSave)
        assertFalse(ready.copy(name = "$name!").canSave)
        assertFalse(ready.copy(name = " ").canSave)
        assertFalse(ready.copy(entry = "Pending slide").canSave)
        assertEquals(SignDeck(name, listOf("  Station\n2  ")), ready.toDeck())
    }
}
