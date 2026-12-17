package xyz.serenitty.big.presentation

import android.view.ViewTreeObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ColorMatrix
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.pow

internal const val FLASH_ON_MILLIS = 250L
internal const val FLASH_OFF_MILLIS = 300L
internal const val FLASH_CYCLES = 3
internal const val FLASH_COOLDOWN_MILLIS = 2_000L
internal const val FLASH_REQUEST_TIMEOUT_MILLIS = 1_000L
internal const val FLASH_ONSET_DEADLINE_MILLIS = 100L

/** Admits a flash only if fewer than [maxFlashes] started within the closed window [now - windowMillis, now]. */
internal class FlashRateLimiter(private val maxFlashes: Int = 2, private val windowMillis: Long = 1_000L) {
    private val starts = ArrayDeque<Long>()

    fun tryStart(now: Long): Boolean {
        while (starts.isNotEmpty() && now - starts.first() > windowMillis) starts.removeFirst()
        if (starts.size >= maxFlashes) return false
        starts.addLast(now)
        return true
    }
}

/** Visible flash onsets and cooldown, on the SystemClock.uptimeMillis clock. */
internal class FlashHistory(val limiter: FlashRateLimiter = FlashRateLimiter()) {
    var cooldownUntil = Long.MIN_VALUE
}

// Process-wide so that replacing or recreating a presentation cannot reset the safety window.
internal val processFlashHistory = FlashHistory()

/**
 * One serialized flash queue for every trigger. Requests during a run or its cooldown are dropped.
 * [update] runs once per frame and [onDraw] in the draw pass of the sign, both with the same monotonic clock.
 */
internal class AttentionFlash(private val history: FlashHistory = processFlashHistory) {
    /** Colors that the next frame should draw. */
    var inverted by mutableStateOf(false)
        private set
    var pending by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set
    private var requestedAt = 0L
    private var cycles = 0
    private var phaseRequestedAt = 0L
    private var phaseDrawnAt: Long? = null
    private var skipped = false

    fun request(now: Long) {
        if (running || now < history.cooldownUntil) return
        pending = true
        requestedAt = now
    }

    // Each phase lasts from the first frame drawn with its colors, and a call changes at most one phase,
    // so late frames never replay missed flashes.
    fun update(now: Long) {
        if (pending) {
            pending = false
            if (now - requestedAt <= FLASH_REQUEST_TIMEOUT_MILLIS && now >= history.cooldownUntil) {
                running = true
                cycles = 1
                beginPhase(inverted = true, now)
            }
            return
        }
        if (!running) return
        val drawnAt = phaseDrawnAt
        if (inverted) {
            if (skipped || drawnAt != null && now - drawnAt >= FLASH_ON_MILLIS) {
                if (cycles >= FLASH_CYCLES) finish(now) else beginPhase(inverted = false, now)
            }
        } else if (drawnAt != null && now - drawnAt >= FLASH_OFF_MILLIS) {
            cycles++
            beginPhase(inverted = true, now)
        }
    }

    /** Returns whether the frame drawn at [now] shows inverted colors. */
    fun onDraw(now: Long): Boolean {
        if (!inverted) {
            if (running && phaseDrawnAt == null) phaseDrawnAt = now
            return false
        }
        if (phaseDrawnAt != null) return true
        if (skipped) return false
        // The onset counts when it becomes visible; a late or over-limit first frame skips the pulse instead of compressing it.
        if (now - phaseRequestedAt <= FLASH_ONSET_DEADLINE_MILLIS && history.limiter.tryStart(now)) {
            phaseDrawnAt = now
            return true
        }
        skipped = true
        return false
    }

    fun cancel(now: Long) {
        pending = false
        if (running) finish(now)
    }

    private fun beginPhase(inverted: Boolean, now: Long) {
        this.inverted = inverted
        phaseRequestedAt = now
        phaseDrawnAt = null
        skipped = false
    }

    private fun finish(now: Long) {
        running = false
        inverted = false
        history.cooldownUntil = now + FLASH_COOLDOWN_MILLIS
    }
}

/**
 * Swaps [ink] and [paper] per channel (c' = ink + paper - c), so anti-aliased edges between them invert too.
 */
internal fun inkPaperInversion(ink: Int, paper: Int): ColorMatrix {
    fun sum(shift: Int) = ((ink shr shift and 0xFF) + (paper shr shift and 0xFF)).toFloat()
    return ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, sum(16),
            0f, -1f, 0f, 0f, sum(8),
            0f, 0f, -1f, 0f, sum(0),
            0f, 0f, 0f, 1f, 0f,
        ),
    )
}

/**
 * WCAG treats a color as saturated red when R / (R + G + B) >= 0.8. Linear channels are used because they
 * flag more red-orange shades than gamma-encoded ones.
 */
internal fun isSaturatedRed(color: Int): Boolean {
    fun linear(shift: Int): Double {
        val c = (color shr shift and 0xFF) / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    val red = linear(16)
    val total = red + linear(8) + linear(0)
    return total > 0 && red / total >= 0.8
}

internal fun flashColorsSafe(ink: Int, paper: Int) = !isSaturatedRed(ink) && !isSaturatedRed(paper)

/** Reports synchronously, from lifecycle and window-focus callbacks, whether the window is STARTED and focused. */
internal class ForegroundFocus(
    private val lifecycle: Lifecycle,
    private val hasFocus: () -> Boolean,
    private val onChange: (active: Boolean) -> Unit,
) : LifecycleEventObserver, ViewTreeObserver.OnWindowFocusChangeListener {
    var active = false
        private set

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) = refresh()

    override fun onWindowFocusChanged(hasFocus: Boolean) = refresh()

    fun refresh() {
        val now = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && hasFocus()
        if (now == active) return
        active = now
        onChange(now)
    }
}

/**
 * Reports a shake when at least three quarters of the accelerometer samples (gravity included) in a
 * 250-500 ms window exceed [thresholdMs2]. Walking and running cannot sustain that because their
 * acceleration averages one g over each step.
 */
internal class ShakeDetector(private val thresholdMs2: Float = 13f) {
    private val samples = ArrayDeque<Pair<Long, Boolean>>()

    fun onSample(timestampNanos: Long, x: Float, y: Float, z: Float): Boolean {
        samples.addLast(timestampNanos to (x * x + y * y + z * z > thresholdMs2 * thresholdMs2))
        while (timestampNanos - samples.first().first > SHAKE_WINDOW_NANOS) samples.removeFirst()
        val strong = samples.count { it.second }
        val shaken = timestampNanos - samples.first().first >= SHAKE_MIN_WINDOW_NANOS &&
            samples.size >= 4 && strong * 4 >= samples.size * 3
        if (shaken) samples.clear()
        return shaken
    }

    fun clear() = samples.clear()

    private companion object {
        const val SHAKE_WINDOW_NANOS = 500_000_000L
        const val SHAKE_MIN_WINDOW_NANOS = 250_000_000L
    }
}
