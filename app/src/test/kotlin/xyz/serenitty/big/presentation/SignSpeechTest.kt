package xyz.serenitty.big.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignSpeechTest {
    @Test fun aNewReadingStartsOnlyAfterTheLastOneStopped() = runTest(UnconfinedTestDispatcher()) {
        val events = mutableListOf<String>()
        val end = CompletableDeferred<Boolean>()
        val speech = SignSpeech(backgroundScope) { text ->
            events += text
            if (text == "one") try { awaitCancellation() } finally { events += "stopped" } else end.await()
        }
        speech.start("one")
        speech.start("two")
        assertEquals(listOf("one", "stopped", "two"), events)
        assertTrue(speech.speaking)
        end.complete(true)
        assertFalse(speech.speaking)
        assertFalse(speech.failed)
    }

    @Test fun stoppingIsNoFailureAndAFailureClearsOnTheNextReading() = runTest(UnconfinedTestDispatcher()) {
        val speech = SignSpeech(backgroundScope) { text -> if (text == "fails") false else awaitCancellation() }
        speech.start("fails")
        assertTrue(speech.failed)
        assertFalse(speech.speaking)
        speech.start("speaks")
        assertFalse(speech.failed)
        speech.stop()
        assertFalse(speech.speaking)
        assertFalse(speech.failed)
    }

    @Test fun aDisconnectedEngineLeavesTheSignUsable() = runTest(UnconfinedTestDispatcher()) {
        val speech = SignSpeech(backgroundScope) { throw IllegalStateException("Disconnected") }
        speech.start("Gate 4")
        assertTrue(speech.failed)
        assertFalse(speech.speaking)
        speech.stop()
        assertFalse(speech.failed)
    }

    @Test fun longTextSplitsAtSpacesWithoutBreakingAPairOrLosingText() {
        assertEquals(listOf("Gate 4"), speechParts("Gate 4", 6).toList())
        assertEquals(listOf("aaaa bbb", " cccc"), speechParts("aaaa bbb cccc", 9).toList())
        assertEquals(listOf("aaa", "😀b"), speechParts("aaa😀b", 4).toList())
        assertEquals(listOf("a" + " ".repeat(7)), speechParts("a" + " ".repeat(20), 8).toList())
        assertEquals(listOf("abc", "\r\nx"), speechParts("abc\r\nx", 4).toList())
        val text = "word ".repeat(2_000) + "x".repeat(9_000)
        assertEquals(listOf(3999), speechParts("x".repeat(3999), 3999).map { it.length }.toList())
        assertEquals(listOf(3999, 1), speechParts("x".repeat(4000), 3999).map { it.length }.toList())
        val parts = speechParts(text, 3999)
        assertTrue(parts.all { it.length < 4000 })
        assertEquals(text, parts.joinToString(""))
    }
}
