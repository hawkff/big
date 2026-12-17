package xyz.serenitty.big.presentation

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationPlaybackTest {
    @Test
    fun restoredSlideIsManualUntilOptInAndPlay() {
        val playback = PresentationPlayback(slideCount = 3, initialSlide = 1)
        playback.play()
        playback.advance(30.0)
        assertFalse(playback.playing)
        assertEquals(1, playback.slide)
        assertEquals(0.0, playback.tickerDistanceDp, 0.0)
        playback.next()
        assertEquals(2, playback.slide)
        assertFalse(playback.canGoForward)
        playback.previous()
        assertEquals(1, playback.slide)
    }

    @Test
    fun recreationKeepsActiveConfigurationButResetsBothClocks() {
        val playback = PresentationPlayback(3, initialSlide = 1).apply {
            timed = true
            ticker = true
            repeat = true
            secondsPerSlide = 17
            tickerDpPerSecond = 133
            play()
            advance(8.0)
        }
        val saver = PresentationPlayback.saver(3)
        val saved = with(saver) { SaverScope { true }.save(playback) }!!
        val restored = saver.restore(saved)!!

        assertEquals(6, saved.size)
        assertEquals(1, restored.slide)
        assertTrue(restored.timed)
        assertTrue(restored.ticker)
        assertTrue(restored.repeat)
        assertEquals(17, restored.secondsPerSlide)
        assertEquals(133, restored.tickerDpPerSecond)
        assertFalse(restored.playing)
        restored.advance(30.0)
        assertEquals(1, restored.slide)
        assertEquals(0.0, restored.tickerDistanceDp, 0.0)

        restored.play()
        restored.advance(16.0)
        assertEquals(1, restored.slide)
        assertEquals(2_128.0, restored.tickerDistanceDp, 0.0)
        restored.advance(1.0)
        assertEquals(2, restored.slide)
    }

    @Test
    fun tickerAndTimedAdvanceAreIndependent() {
        val ticker = PresentationPlayback(2).apply { ticker = true; play() }
        ticker.advance(10.0)
        assertTrue(ticker.playing)
        assertEquals(0, ticker.slide)
        assertEquals(800.0, ticker.tickerDistanceDp, 0.0)

        val timed = PresentationPlayback(2).apply { timed = true; play() }
        timed.advance(5.0)
        assertEquals(1, timed.slide)
        assertEquals(0.0, timed.tickerDistanceDp, 0.0)
    }

    @Test
    fun pauseFreezesBothAndManualAdvanceResetsBoth() {
        val playback = PresentationPlayback(3).apply { timed = true; ticker = true; play() }
        playback.advance(3.0)
        playback.pause()
        playback.advance(10.0)
        assertEquals(0, playback.slide)
        assertEquals(240.0, playback.tickerDistanceDp, 0.0)

        playback.play()
        playback.advance(2.0)
        assertEquals(1, playback.slide)
        assertEquals(0.0, playback.tickerDistanceDp, 0.0)
        playback.advance(4.0)
        playback.previous()
        assertEquals(0.0, playback.tickerDistanceDp, 0.0)
        playback.advance(4.0)
        assertEquals(0, playback.slide)
        playback.stop()
        assertFalse(playback.playing)
        assertEquals(0.0, playback.tickerDistanceDp, 0.0)
    }

    @Test
    fun selectingAnotherSlideRestartsItsClocksAndTheSameSlideKeepsThem() {
        val playback = PresentationPlayback(3).apply { timed = true; ticker = true; play() }
        playback.advance(3.0)
        playback.select(0)
        assertEquals(240.0, playback.tickerDistanceDp, 0.0)
        playback.select(2)
        assertEquals(2, playback.slide)
        assertEquals(0.0, playback.tickerDistanceDp, 0.0)
        playback.select(5)
        assertEquals(2, playback.slide)
        assertTrue(playback.playing)
    }

    @Test
    fun endStopsUnlessRepeatIsEnabled() {
        val playback = PresentationPlayback(2, initialSlide = 1).apply {
            timed = true
            ticker = true
            secondsPerSlide = 2
            play()
        }
        playback.advance(2.0)
        assertEquals(1, playback.slide)
        assertFalse(playback.playing)
        assertEquals(0.0, playback.tickerDistanceDp, 0.0)

        playback.repeat = true
        playback.play()
        assertEquals(0, playback.slide)
        playback.advance(2.0)
        playback.advance(2.0)
        assertTrue(playback.playing)
        assertEquals(0, playback.slide)
    }
}
