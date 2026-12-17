package xyz.serenitty.big.glass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassGpuBudgetPolicyTest {
    private val policy = GlassGpuBudgetPolicy()
    private val budget = 16_666_667L
    private val slowGpu = budget + 2_000_000L
    private var nextVsync = 1L

    @Test
    fun latchesAtEightInThirtyTwoAfterWarmupAndDoesNotCountMeetingTheDeadline() {
        repeat(4) { assertFalse(frame(slowGpu)) }
        repeat(25) { assertFalse(frame(budget)) }
        repeat(7) { assertFalse(frame(slowGpu)) }
        assertTrue(frame(slowGpu))
    }

    @Test
    fun expiredOverrunsAndAnIdleGapDoNotAccumulateTowardALatch() {
        repeat(4) { assertFalse(frame(budget)) }
        repeat(7) { assertFalse(frame(slowGpu)) }
        repeat(25) { assertFalse(frame(budget)) }
        assertFalse(frame(slowGpu)) // Evicts a slow frame, so still only seven in the window.

        nextVsync += 1_000_000_001L
        repeat(35) { assertFalse(frame(slowGpu)) }
        assertTrue(frame(slowGpu))
    }

    @Test
    fun samplesWithoutGpuTimingOrAFrameBudgetDoNotCount() {
        repeat(4) { assertFalse(frame(budget)) }
        repeat(31) { assertFalse(frame(slowGpu)) }
        assertFalse(frame(gpuNs = -1L))
        assertFalse(frame(slowGpu, deadlineNs = 0L))
        assertTrue(frame(slowGpu))
    }

    @Test
    fun pausingTheListenerKeepsTheLatchButOffResetsItForANewTrial() {
        repeat(35) { assertFalse(frame(slowGpu)) }
        assertTrue(frame(slowGpu))
        policy.discardSamples()
        assertTrue(frame(budget))

        policy.reset()
        assertFalse(policy.limited)
        repeat(35) { assertFalse(frame(slowGpu)) }
        assertTrue(frame(slowGpu))
    }

    private fun frame(gpuNs: Long, deadlineNs: Long = budget): Boolean {
        val limited = policy.record(nextVsync, gpuNs, deadlineNs)
        nextVsync += budget
        return limited
    }
}
