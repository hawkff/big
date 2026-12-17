package xyz.serenitty.big.presentation

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class AttentionFlashTest {
    @Test
    fun rateLimiterAdmitsAtMostTwoStartsInAnySlidingSecond() {
        val limiter = FlashRateLimiter()
        val admitted = (0L..5_000L step 10).filter(limiter::tryStart)
        assertTrue(admitted.size >= 8)
        assertWithinRateLimit(admitted)
        assertEquals(listOf(0L, 10L, 1_010L, 1_020L), admitted.take(4))
    }

    @Test
    fun oneTriggerRunsThreeCyclesWithinTheRateLimit() {
        val flash = AttentionFlash(FlashHistory())
        val onsets = visibleOnsets(flash, from = 0, until = 5_000, onFrame = { if (it == 0L) flash.request(it) })
        assertEquals(listOf(0L, 560L, 1_120L), onsets)
        assertFalse(flash.running)
    }

    @Test
    fun phasesCountFromTheFirstDrawnFrame() {
        val flash = AttentionFlash(FlashHistory())
        var stalled = false
        val onsets = visibleOnsets(flash, from = 0, until = 5_000, onFrame = { if (it == 0L) flash.request(it) }) { _, inverted ->
            if (inverted && !stalled) 60L.also { stalled = true } else 0L
        }
        assertEquals(listOf(60L, 620L, 1_180L), onsets)
    }

    @Test
    fun lateFirstInvertedFrameSkipsThePulseInsteadOfCompressingTheNext() {
        val flash = AttentionFlash(FlashHistory())
        var stalled = false
        val onsets = visibleOnsets(flash, from = 0, until = 5_000, onFrame = { if (it == 0L) flash.request(it) }) { _, inverted ->
            if (inverted && !stalled) 150L.also { stalled = true } else 0L
        }
        assertEquals(listOf(470L, 1_030L), onsets)
    }

    @Test
    fun randomJankNeverPutsThreeVisibleOnsetsInOneSecond() {
        val random = Random(7)
        val flash = AttentionFlash(FlashHistory())
        val onsets = visibleOnsets(flash, from = 0, until = 60_000, onFrame = { if (random.nextInt(8) == 0) flash.request(it) }) { _, _ ->
            if (random.nextInt(4) == 0) random.nextLong(0, 400) else 0L
        }
        assertTrue(onsets.size > 20)
        assertWithinRateLimit(onsets)
    }

    @Test
    fun lateFramesNeverReplayMissedFlashes() {
        val flash = AttentionFlash(FlashHistory())
        flash.request(0)
        flash.update(0)
        assertTrue(flash.onDraw(0))
        // A 3 s stall advances only one phase instead of running the remaining cycles at once.
        flash.update(3_000)
        assertFalse(flash.onDraw(3_000))
        assertTrue(flash.running)
        flash.update(3_001)
        assertFalse(flash.onDraw(3_001))
        flash.update(3_300)
        assertTrue(flash.onDraw(3_300))
    }

    @Test
    fun requestsDuringARunOrCooldownAreDropped() {
        val flash = AttentionFlash(FlashHistory())
        val onsets = visibleOnsets(flash, from = 0, until = 6_000, onFrame = { if (it % 400 == 0L) flash.request(it) })
        assertEquals(listOf(0L, 560L, 1_120L), onsets.take(3))
        assertTrue(onsets.drop(3).all { it >= onsets[2] + FLASH_ON_MILLIS + FLASH_COOLDOWN_MILLIS })
        assertWithinRateLimit(onsets)
    }

    @Test
    fun successivePresentationsShareTheLimitAndCooldown() {
        val history = FlashHistory()
        val first = AttentionFlash(history)
        val firstOnsets = visibleOnsets(first, from = 0, until = 600, onFrame = { if (it == 0L) first.request(it) })
        assertEquals(listOf(0L, 560L), firstOnsets)
        first.cancel(608)

        val second = AttentionFlash(history)
        second.request(900)
        assertFalse(second.pending)
        val secondOnsets = visibleOnsets(second, from = 2_608, until = 5_000, onFrame = { if (it == 2_608L) second.request(it) })
        assertEquals(3, secondOnsets.size)
        assertWithinRateLimit(firstOnsets + secondOnsets)
    }

    @Test
    fun replacementWithinTheWindowCannotAddAThirdVisibleOnset() {
        val history = FlashHistory()
        assertTrue(history.limiter.tryStart(0))
        assertTrue(history.limiter.tryStart(550))
        val replacement = AttentionFlash(history)
        replacement.request(900)
        replacement.update(900)
        assertFalse(replacement.onDraw(900))
    }

    @Test
    fun cancelRestoresColorsAndStartsCooldown() {
        val flash = AttentionFlash(FlashHistory())
        flash.request(0)
        flash.update(0)
        assertTrue(flash.onDraw(0))
        flash.cancel(100)
        assertFalse(flash.onDraw(100))
        assertFalse(flash.running)
        flash.request(1_000)
        assertFalse(flash.pending)
        flash.request(2_100)
        flash.update(2_100)
        assertTrue(flash.onDraw(2_100))
    }

    @Test
    fun staleRequestIsDropped() {
        val flash = AttentionFlash(FlashHistory())
        flash.request(0)
        flash.update(FLASH_REQUEST_TIMEOUT_MILLIS + 1)
        assertFalse(flash.pending)
        assertFalse(flash.running)
    }

    @Test
    fun saturatedRedInkOrPaperDisablesFlash() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertFalse(flashColorsSafe(0xFFFF0000.toInt(), black))
        assertFalse(flashColorsSafe(black, 0xFFFF0000.toInt()))
        assertFalse(flashColorsSafe(white, 0xFFD32F2F.toInt()))
        assertFalse(flashColorsSafe(0xFF800000.toInt(), white))
        assertTrue(flashColorsSafe(white, black))
        assertTrue(flashColorsSafe(0xFFFFEB3B.toInt(), black))
        assertTrue(flashColorsSafe(black, 0xFFFFC107.toInt()))
        assertTrue(flashColorsSafe(0xFFF48FB1.toInt(), black))
    }

    @Test
    fun inversionSwapsInkAndPaperIncludingBlendedEdges() {
        val ink = 0xFFFFEB3B.toInt()
        val paper = 0xFF102030.toInt()
        val matrix = inkPaperInversion(ink, paper)
        fun invert(channel: Int, value: Int) = matrix[channel, channel] * value + matrix[channel, 4]
        for ((channel, shift) in listOf(0 to 16, 1 to 8, 2 to 0)) {
            val inkValue = ink shr shift and 0xFF
            val paperValue = paper shr shift and 0xFF
            assertEquals(paperValue.toFloat(), invert(channel, inkValue), 0f)
            assertEquals(inkValue.toFloat(), invert(channel, paperValue), 0f)
            assertEquals((inkValue + paperValue) / 2f, invert(channel, (inkValue + paperValue) / 2), 1f)
        }
        assertEquals(1f, matrix[3, 3], 0f)
    }

    @Test
    fun foregroundFocusReactsToStopStartAndFocusWithoutAFrame() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val registry = owner.lifecycle
        registry.currentState = Lifecycle.State.CREATED
        var focused = true
        val changes = mutableListOf<Boolean>()
        val window = ForegroundFocus(registry, { focused }) { changes.add(it) }
        registry.addObserver(window)
        assertEquals(emptyList<Boolean>(), changes)

        registry.currentState = Lifecycle.State.RESUMED
        registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.STARTED
        focused = false
        window.onWindowFocusChanged(false)
        focused = true
        window.onWindowFocusChanged(true)
        assertEquals(listOf(true, false, true, false, true), changes)
        assertTrue(window.active)
    }

    @Test
    fun shakeDetectorIgnoresWalkingAndRunning() {
        // Walking peaks near 1.3 g at 2 steps per second; running swings between 0.2 g and 2.2 g.
        assertFalse(detects { t -> Triple(0f, 9.81f + 3f * sin(2 * PI * 2 * t).toFloat(), 0f) })
        assertFalse(detects { t -> Triple(1f, 9.81f + 12f * sin(2 * PI * 2.8 * t).toFloat(), 2f) })
        assertFalse(detects { Triple(0f, 9.81f, 0f) })
    }

    @Test
    fun clearedShakeSamplesDoNotCountTowardALaterShake() {
        fun ShakeDetector.strong(ms: Long) = onSample(ms * 1_000_000L, 22f, 9.81f, 0f)
        val kept = ShakeDetector()
        val cleared = ShakeDetector()
        for (ms in listOf(0L, 80L, 160L)) {
            assertFalse(kept.strong(ms))
            assertFalse(cleared.strong(ms))
        }
        cleared.clear()
        assertTrue(kept.strong(300L))
        assertFalse(cleared.strong(300L))
    }

    @Test
    fun shakeDetectorReportsAVigorousShakeOnce() {
        var shakes = 0
        val detector = ShakeDetector()
        for (i in 0 until 25) {
            val x = if (i / 3 % 2 == 0) 22f else -22f
            if (detector.onSample(i * 20_000_000L, x, 9.81f, 0f)) shakes++
        }
        assertEquals(1, shakes)
    }

    private fun assertWithinRateLimit(onsets: List<Long>) {
        for (start in onsets) assertTrue("$onsets", onsets.count { it in start..start + 1_000 } <= 2)
    }

    private fun detects(sample: (Double) -> Triple<Float, Float, Float>): Boolean {
        val detector = ShakeDetector()
        return (0 until 500).any { i ->
            val (x, y, z) = sample(i / 50.0)
            detector.onSample(i * 20_000_000L, x, y, z)
        }
    }

    /** One update and one draw per 16 ms frame; [drawDelay] stalls a frame's draw. Returns the visible onset times. */
    private fun visibleOnsets(
        flash: AttentionFlash,
        from: Long,
        until: Long,
        onFrame: (Long) -> Unit,
        drawDelay: (frame: Long, inverted: Boolean) -> Long = { _, _ -> 0L },
    ): List<Long> {
        val onsets = mutableListOf<Long>()
        var shown = false
        var now = from
        while (now <= until) {
            onFrame(now)
            flash.update(now)
            val drawnAt = now + drawDelay(now, flash.inverted)
            val drawn = flash.onDraw(drawnAt)
            if (drawn && !shown) onsets.add(drawnAt)
            shown = drawn
            now = drawnAt + 16
        }
        return onsets
    }
}
