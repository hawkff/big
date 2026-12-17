package xyz.serenitty.big.contract

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLimitsTest {
    private fun transcript(vararg texts: String, title: String = "", zoom: Float = 1f, ids: List<Long>? = null) = ChatTranscript(
        title, mapOf(ChatSide.A to "Ann", ChatSide.B to null), emptyMap(),
        texts.mapIndexed { index, text -> ChatMessage(ids?.get(index) ?: index.toLong(), ChatSide.A, text, 0) }, zoom,
    )

    @Test fun textBytesCountUtf8OfTitleNamesAndMessages() {
        assertEquals(2L + 3L + 4L + 2L, transcript("😀", "é", title = "Hi").textBytes())
    }

    @Test fun limitsAcceptTheBoundsAndRejectBeyondThem() {
        assertTrue(transcript("x".repeat(CHAT_MAX_TRANSCRIPT_BYTES - 3)).withinLimits())
        assertFalse(transcript("x".repeat(CHAT_MAX_TRANSCRIPT_BYTES - 2)).withinLimits())
        assertTrue(transcript(*Array(CHAT_MAX_MESSAGES) { "" }).withinLimits())
        assertFalse(transcript(*Array(CHAT_MAX_MESSAGES + 1) { "" }).withinLimits())
    }

    @Test fun validityNeedsZoomInRangeUniqueIdsAndATitleOnceSaved() {
        assertTrue(transcript("a", "b").isValid(saved = false))
        assertFalse(transcript("a", "b").isValid(saved = true))
        assertFalse(transcript("a", title = " \n").isValid(saved = true))
        assertTrue(transcript("a", title = "Gate").isValid(saved = true))
        assertFalse(transcript("a", "b", ids = listOf(7, 7)).isValid(saved = false))
        assertFalse(transcript(zoom = 0.4f).isValid(saved = false))
        assertFalse(transcript(zoom = Float.NaN).isValid(saved = false))
    }

    @Test fun validityRejectsTextThatUtf8CannotStoreUnchanged() {
        assertTrue(transcript("😀", title = "Gate").isValid(saved = true))
        assertFalse(transcript("caf\uD83D", title = "Gate").isValid(saved = true))
        assertFalse(transcript("\uDE00", title = "Gate").isValid(saved = true))
        assertFalse(transcript("a", title = "Gate\uD83D").isValid(saved = true))
    }

    @Test fun theLargestTranscriptStillEncodesBelowTheEncodedCap() {
        // Control characters are escaped as six bytes each, the worst case for JSON.
        val perMessage = CHAT_MAX_TRANSCRIPT_BYTES / CHAT_MAX_MESSAGES
        val worst = ChatTranscript(
            "", emptyMap(), mapOf(ChatSide.A to Int.MIN_VALUE, ChatSide.B to Int.MIN_VALUE),
            List(CHAT_MAX_MESSAGES) { ChatMessage(Long.MIN_VALUE + it, ChatSide.B, "\u0001".repeat(perMessage), Long.MIN_VALUE) },
            CHAT_ZOOM_RANGE.start,
        )
        assertTrue(worst.isValid(saved = false))
        assertTrue(Json.encodeToString(ChatTranscript.serializer(), worst).toByteArray().size < CHAT_MAX_ENCODED_BYTES)
    }
}
