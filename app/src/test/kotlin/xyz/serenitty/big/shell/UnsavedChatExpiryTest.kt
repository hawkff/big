package xyz.serenitty.big.shell

import xyz.serenitty.big.contract.CHAT_CONTINUATION_MILLIS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UnsavedChatExpiryTest {
    private fun TestScope.expiry(continuing: MutableStateFlow<Boolean>, since: Long = testScheduler.currentTime) =
        async { awaitUnsavedChatExpiry(since, { testScheduler.currentTime }, continuing) }

    @Test fun withoutAContinuingOperationTheChatGoesAtOnce() = runTest {
        val done = expiry(MutableStateFlow(false))
        runCurrent()
        assertTrue(done.isCompleted)
    }

    @Test fun aContinuingOperationKeepsTheChatUntilItEnds() = runTest {
        val continuing = MutableStateFlow(true)
        val done = expiry(continuing)
        advanceTimeBy(CHAT_CONTINUATION_MILLIS / 2)
        assertFalse(done.isCompleted)
        continuing.value = false
        runCurrent()
        assertTrue(done.isCompleted)
    }

    @Test fun theDeadlineEndsTheContinuationCountedFromTheStop() = runTest {
        advanceTimeBy(10_000)
        val done = expiry(MutableStateFlow(true), since = testScheduler.currentTime - 10_000)
        advanceTimeBy(CHAT_CONTINUATION_MILLIS - 10_001)
        assertFalse(done.isCompleted)
        advanceTimeBy(2)
        assertTrue(done.isCompleted)
    }

    @Test fun theDeadlineHoldsAcrossDeviceSleepWithoutTheTimer() = runTest {
        // Elapsed time runs on while the device sleeps; the coroutine clock, and with it the timer, does not.
        var elapsed = 1_000L
        val since = elapsed
        val continuing = MutableStateFlow(true)
        val done = async { awaitUnsavedChatExpiry(since, { elapsed }, continuing) }
        runCurrent()
        elapsed += CHAT_CONTINUATION_MILLIS - 1
        assertFalse(unsavedChatExpired(since, elapsed, continuing.value))
        elapsed += 1
        assertFalse(done.isCompleted)
        assertTrue(unsavedChatExpired(since, elapsed, continuing.value))
        assertTrue(unsavedChatExpired(since, since, continuing = false))
        done.cancel()
    }
}
