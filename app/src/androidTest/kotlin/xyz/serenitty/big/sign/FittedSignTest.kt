package xyz.serenitty.big.sign

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import xyz.serenitty.big.contract.Lettering
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FittedSignTest {
    @Test
    fun preservesCompleteTextInsidePortraitAndLandscapeBounds() = runBlocking {
        val samples = listOf(
            "🧭",
            "Cafe\u0301\nEspañol\n",
            "出口 Exit 3",
            "المخرج ٣ — Exit 3",
            "W".repeat(120),
        )
        for ((width, height) in listOf(200 to 340, 340 to 200)) {
            for (text in samples) {
                val result = fitSignText(text, width, height, 12, TextDirectionHeuristics.FIRSTSTRONG_RTL)
                assertTrue("Expected a fit for $text at $width×$height", result is SignFit.Fitted)
                val layout = (result as SignFit.Fitted).layout
                assertEquals(text, layout.text.toString())
                assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
                assertTrue(layout.height <= height)
                for (line in 0 until layout.lineCount) {
                    assertTrue(layout.getLineMax(line) <= width)
                    assertEquals(0, layout.getEllipsisCount(line))
                }
            }
        }
    }

    @Test
    fun ledStylesMaskTheSameNativeGlyphsAndUseTheSelectedInk() = runBlocking {
        val text = "█ Cafe\u0301 出口\nالمخرج 🧭"
        val width = 320
        val height = 240
        val fit = fitSignText(text, width, height, 12, TextDirectionHeuristics.FIRSTSTRONG_LTR, Typeface.MONOSPACE)
        val layout = (fit as SignFit.Fitted).layout
        assertEquals(text, layout.text.toString())
        assertEquals(Typeface.MONOSPACE, layout.paint.typeface)

        fun pixels(lettering: Lettering): IntArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            SignGlyphs(Color.RED, lettering, layout.paint.textSize)
                .draw(Canvas(bitmap), layout, width.toFloat(), height.toFloat(), 0f, 0f)
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        }
        assertLedGlyphPixels(pixels(Lettering.SOLID), pixels(Lettering.ROUND_LED), pixels(Lettering.SQUARE_LED), Color.TRANSPARENT)
    }

    @Test
    fun shortSingleWordDoesNotWrapJustToGrowLarger() = runBlocking {
        val result = fitSignText("Continue", 100, 500, 12, TextDirectionHeuristics.FIRSTSTRONG_LTR)
        val layout = (result as SignFit.Fitted).layout
        assertEquals(1, layout.lineCount)
    }

    @Test
    fun fittedSizeIsTheLargestThatFitsAndKeepsWordsWhole() = runBlocking {
        val direction = TextDirectionHeuristics.FIRSTSTRONG_LTR
        val face = Typeface.DEFAULT_BOLD
        val samples = listOf("Continue", "Gate B\nNorth entrance", "W".repeat(40), "Please wait here, I will be right back")
        for ((width, height) in listOf(200 to 340, 340 to 200, 1080 to 600)) for (text in samples) {
            val layout = (fitSignText(text, width, height, 12, direction, face) as SignFit.Fitted).layout
            val size = layout.paint.textSize.toInt()
            val words = Regex("\\S+").findAll(text).map { it.value }.toList()
            val protectWords = words.all { signPaint(12f, face).measureText(it) <= width }
            fun misfits(candidate: StaticLayout) =
                (protectWords && words.any { candidate.paint.measureText(it) > width }) || candidate.height > height ||
                    candidate.getLineEnd(candidate.lineCount - 1) != text.length ||
                    (0 until candidate.lineCount).any { candidate.getLineMax(it) > width }
            assertFalse("$text at $width×$height does not fit at $size", misfits(layout))
            if (size == height) continue
            val larger = signLayout(text, width, signPaint(size + 1f, face), direction)
            assertTrue("$text at $width×$height could grow past $size", misfits(larger))
        }
    }

    @Test
    fun mixedEastAsianAndLatinSkipsWordProtectionButASingleGraphemeDoesNot() {
        assertTrue(" Exit 文 ".hasEastAsianPhrase())
        assertTrue("A한".hasEastAsianPhrase())
        assertFalse(" Exit ".hasEastAsianPhrase())
        assertFalse(" 文\uFE0F ".hasEastAsianPhrase())
    }

    @Test
    fun enormousPasteAndTooSmallViewportUseScrollFallback() = runBlocking {
        val direction = TextDirectionHeuristics.FIRSTSTRONG_LTR
        assertSame(SignFit.Scroll, fitSignText("word ".repeat(20_000), 320, 480, 12, direction))
        assertSame(SignFit.Scroll, fitSignText("A", 300, 6, 12, direction))
    }

    @Test
    fun scrollFallbackUsesBoundedChunksWithoutSplittingGraphemes() = runBlocking {
        val cluster = "A\u0301🧭"
        val text = "a".repeat(1_023) + cluster.repeat(25_000)
        val ends = signScrollChunkEnds(text)
        assertEquals(1_023, ends.first())
        assertEquals(text.length, ends.last())
        assertTrue((listOf(0) + ends).zipWithNext().all { (start, end) -> end - start in 1..1_024 })
        val reconstructed = (listOf(0) + ends).zipWithNext().joinToString("") { (start, end) ->
            text.substring(start, end)
        }
        assertEquals(text, reconstructed)
    }

    @Test
    fun singleGraphemeLargerThanTwoMiBGetsBoundedScrollItems() = runBlocking {
        val text = "A" + "\u0301".repeat(2 * 1024 * 1024) + "🧭"
        val ends = signScrollChunkEnds(text)
        assertEquals(text.length, ends.last())
        assertTrue((listOf(0) + ends).zipWithNext().all { (start, end) -> end - start in 1..1_024 })
        assertTrue(ends.all { it == text.signBoundary(it) })
    }
}

internal fun assertLedGlyphPixels(solid: IntArray, round: IntArray, square: IntArray, paper: Int) {
    assertFalse("Round and square LED cells should differ", round.contentEquals(square))
    for ((name, led) in listOf("Round" to round, "Square" to square)) {
        assertEquals(solid.size, led.size)
        assertTrue("$name must leave fully inked pixels", led.indices.any { solid[it] == Color.RED && led[it] == Color.RED })
        assertTrue("$name must cut fully clear gaps", led.indices.any { solid[it] == Color.RED && led[it] == paper })
        assertTrue("$name must stay within the glyphs", led.indices.none { solid[it] == paper && led[it] != paper })
        assertTrue("$name must use the selected red ink", led.all { Color.green(it) == 0 && Color.blue(it) == 0 })
    }
}
