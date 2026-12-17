package xyz.serenitty.big.chat

import android.view.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatOrientation
import xyz.serenitty.big.contract.ChatSide.A
import xyz.serenitty.big.contract.ChatSide.B
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.isValid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTurnsTest {
    @Test fun aSendAlternatesTheSpeakerFromTheSideThatSpoke() {
        val turns = ChatTurns(speaker = A)
        assertEquals(B, turns.sent(A).speaker)
        // The side captured at send time decides, even if the control changed meanwhile.
        assertEquals(A, turns.copy(speaker = A).sent(B).speaker)
        assertEquals(A, turns.sent(A).sent(B).speaker)
    }

    @Test fun withoutAutoAlternateTheSpeakerStays() {
        val turns = ChatTurns(speaker = B, autoAlternate = false)
        assertEquals(turns, turns.sent(B))
    }

    @Test fun passMakesTheNewHolderTheViewerAndTheSpeakerExplicitly() {
        val turns = ChatTurns(viewer = A, speaker = B)
        val passed = turns.passTo(turns.viewer.other)
        assertEquals(B, passed.viewer)
        // Set, not toggled: B was already speaking and stays the speaker.
        assertEquals(B, passed.speaker)
        assertEquals(A, passed.passTo(passed.viewer.other).speaker)
    }

    @Test fun faceToFaceKeepsEachPaneOnItsOwnSideAndSuspendsAlternation() {
        val face = ChatTurns(viewer = A, speaker = B).faceToFace(true)
        assertEquals(A, face.faceSelected)
        assertEquals(face, face.sent(A))
        assertEquals(face, face.sent(B))
        assertEquals(B, face.select(B).faceSelected)
        val left = face.select(B).faceToFace(false)
        assertEquals(null, left.faceSelected)
        assertEquals(B, left.speaker)
        assertEquals(left, left.select(A))
    }

    @Test fun facePanesFollowTheObservedRotationOnly() {
        assertEquals(A, bottomSide(A, Surface.ROTATION_0, Surface.ROTATION_0))
        assertEquals(B, bottomSide(A, Surface.ROTATION_0, Surface.ROTATION_180))
        assertEquals(A, bottomSide(A, Surface.ROTATION_180, Surface.ROTATION_180))
        assertEquals(B, bottomSide(A, Surface.ROTATION_180, Surface.ROTATION_0))
        assertEquals(A, bottomSide(A, Surface.ROTATION_0, Surface.ROTATION_90))
        assertEquals(ChatOrientation.PORTRAIT, orientationFacing(A, A, Surface.ROTATION_0))
        assertEquals(ChatOrientation.REVERSE_PORTRAIT, orientationFacing(B, A, Surface.ROTATION_0))
        assertEquals(ChatOrientation.REVERSE_PORTRAIT, orientationFacing(A, A, Surface.ROTATION_180))
        assertEquals(ChatOrientation.PORTRAIT, orientationFacing(B, A, Surface.ROTATION_180))
    }

    @Test fun messagesGetFreshIdsAndCanChangeSpeakerOrGo() {
        val empty = ChatTranscript("", emptyMap(), emptyMap(), emptyList(), 1f)
        val two = empty.withMessage(A, "Hi", 1).withMessage(B, "Hello", 2)
        assertEquals(listOf(1L, 2L), two.messages.map { it.id })
        assertEquals(listOf(A, A), two.withSpeakerChanged(2).messages.map { it.side })
        assertEquals(listOf(2L, 3L), two.without(1).withMessage(A, "Bye", 3).messages.map { it.id })
    }

    @Test fun bubbleTextKeepsAtLeastAaContrast() {
        for (argb in listOf(0xFFFDD835, 0xFF1E88E5, 0xFF777777, 0xFF000000, 0xFFFFFFFF, 0xFF2E7D32)) {
            val background = Color(argb)
            val (light, dark) = listOf(background, readableOn(background)).map { it.luminance() + 0.05f }.sortedDescending()
            assertTrue("contrast on ${argb.toString(16)}", light / dark >= 4.5f)
        }
    }

    @Test fun passphraseConfirmationsMatchAcrossUnicodeForms() {
        assertTrue(samePassphrase("caf\u00e9", "cafe\u0301"))
        assertFalse(samePassphrase("cafe", "caf\u00e9"))
    }

    @Test fun aNewMessageIdIsUnusedEvenAfterTheLargestPossibleOne() {
        val imported = ChatTranscript(
            "Trip", emptyMap(), emptyMap(),
            listOf(ChatMessage(1, A, "One", 0), ChatMessage(Long.MAX_VALUE, B, "Last", 0)), 1f,
        )
        val once = imported.withMessage(A, "Two", 0)
        val twice = once.withMessage(B, "Three", 0)
        assertEquals(listOf(1L, Long.MAX_VALUE, 2L, 3L), twice.messages.map { it.id })
        assertTrue(twice.isValid(saved = true))
    }
}
