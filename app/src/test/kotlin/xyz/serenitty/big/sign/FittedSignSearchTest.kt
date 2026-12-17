package xyz.serenitty.big.sign

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FittedSignSearchTest {
    @Test
    fun largestFittingSizeMatchesALinearScanForEveryLimitAndGuess() {
        for (limit in 9..40) for (guess in listOf(-1, 5, 10, limit - 1, limit, limit + 1, 39, 80)) {
            val probes = mutableListOf<Int>()
            val found = largestFittingSize(10, 40, guess) { size -> probes += size; size <= limit }
            assertEquals("limit $limit, guess $guess", minOf(limit, 40), found)
            assertTrue("probes after a success must grow: $probes", probes.zipWithNext().all { (a, b) ->
                a > limit || b > a
            })
        }
    }

    @Test
    fun aFittingUpperBoundNeedsOnlyOneLayout() {
        var probes = 0
        assertEquals(300, largestFittingSize(31, 300, 300) { probes++; true })
        assertEquals(1, probes)
    }

    @Test
    fun accurateGuessCostsTwoProbes() {
        var probes = 0
        assertEquals(31, largestFittingSize(13, 500, 31) { probes++; it <= 31 })
        assertEquals(2, probes)
        probes = 0
        assertEquals(31, largestFittingSize(13, 500, 32) { probes++; it <= 31 })
        assertEquals(2, probes)
    }

    @Test
    fun widestWordStopsMeasuringAtTheFirstOverflow() {
        val measured = mutableListOf<Float>()
        val widths = sequenceOf(40f, 90f, 130f, 20f, 500f).onEach { measured += it }
        assertEquals(130f, widestUntilOverflow(widths, 100))
        assertEquals(listOf(40f, 90f, 130f), measured)
        assertEquals(90f, widestUntilOverflow(sequenceOf(40f, 90f, 20f), 100))
        assertEquals(0f, widestUntilOverflow(emptySequence(), 100))
    }
}
