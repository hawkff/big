package xyz.serenitty.big.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue

internal val SLIDE_DURATION_RANGE = 2..30
internal val TICKER_SPEED_RANGE = 24..240

internal class PresentationPlayback(slideCount: Int, initialSlide: Int = 0) {
    private val lastSlide = (slideCount - 1).coerceAtLeast(0)
    var slide by mutableIntStateOf(initialSlide.coerceIn(0, lastSlide))
        private set
    var timed by mutableStateOf(false)
    var ticker by mutableStateOf(false)
    var repeat by mutableStateOf(false)
    var secondsPerSlide by mutableIntStateOf(5)
    var tickerDpPerSecond by mutableIntStateOf(80)
    var playing by mutableStateOf(false)
        private set
    var tickerDistanceDp by mutableDoubleStateOf(0.0)
        private set
    private var slideSeconds = 0.0
    private var completed = false

    val hasMotion get() = ticker || timed
    val canGoBack get() = slide > 0
    val canGoForward get() = slide < lastSlide

    fun play() {
        if (!hasMotion) return
        if (completed && timed) moveTo(0)
        playing = true
    }

    fun pause() { playing = false }

    fun stop() {
        pause()
        moveTo(slide)
    }

    fun previous() { if (canGoBack) moveTo(slide - 1) }

    fun next() { if (canGoForward) moveTo(slide + 1) }

    fun select(index: Int) { if (index != slide && index in 0..lastSlide) moveTo(index) }

    fun advance(seconds: Double) {
        if (!playing) return
        if (ticker) tickerDistanceDp += seconds * tickerDpPerSecond
        if (!timed) return
        slideSeconds += seconds
        if (slideSeconds >= secondsPerSlide) {
            when {
                canGoForward -> next()
                repeat -> moveTo(0)
                else -> {
                    stop()
                    completed = true
                }
            }
        }
    }

    private fun moveTo(index: Int) {
        slide = index
        slideSeconds = 0.0
        tickerDistanceDp = 0.0
        completed = false
    }

    companion object {
        // Restore configuration only; a new controller starts paused with fresh clocks.
        fun saver(slideCount: Int) = Saver<PresentationPlayback, IntArray>(
            save = {
                intArrayOf(
                    it.slide, it.secondsPerSlide, it.tickerDpPerSecond,
                    if (it.timed) 1 else 0,
                    if (it.ticker) 1 else 0,
                    if (it.repeat) 1 else 0,
                )
            },
            restore = { values ->
                if (values.size != 6) null else PresentationPlayback(slideCount, values[0]).apply {
                    secondsPerSlide = values[1].coerceIn(SLIDE_DURATION_RANGE)
                    tickerDpPerSecond = values[2].coerceIn(TICKER_SPEED_RANGE)
                    timed = values[3] == 1
                    ticker = values[4] == 1
                    repeat = values[5] == 1
                }
            },
        )
    }
}
