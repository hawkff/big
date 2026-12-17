package xyz.serenitty.big.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingRemovalsTest {
    private val removed = mutableListOf<Set<Long>>()
    private val remove: suspend (Set<Long>) -> Unit = { removed.add(it) }

    @Test
    fun undoRestoresWithoutAStoreCallAndEachRemovalCommitsOnlyItsOwnRows() = runTest(UnconfinedTestDispatcher()) {
        val rows = PendingRemovals(this) { error("Unexpected failure") }
        rows.hide(setOf(1L))
        rows.hide(setOf(2L))
        assertEquals(setOf(1L, 2L), rows.hidden)
        assertTrue(rows.outstanding)

        rows.commit(remove, setOf(1L))
        rows.undo(setOf(2L))
        assertEquals(listOf(setOf(1L)), removed)
        assertEquals(setOf(1L), rows.hidden)
        assertFalse(rows.outstanding)

        // A committed row stays hidden until the store stops listing it, and Undo can no longer restore it.
        rows.undo(setOf(1L))
        rows.forget(listOf(1L, 2L))
        assertEquals(setOf(1L), rows.hidden)
        rows.forget(listOf(2L))
        assertTrue(rows.hidden.isEmpty())
        assertTrue(rows.flush(remove))
        assertEquals(1, removed.size)
    }

    @Test
    fun flushCommitsEveryPendingRowOnceAndWaitsForWritesInFlight() = runTest(UnconfinedTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val rows = PendingRemovals(this) { error("Unexpected failure") }
        rows.hide(setOf(1L))
        rows.commit({ gate.await(); removed.add(it) }, setOf(1L))
        rows.hide(setOf(2L, 3L))
        val flushed = async { rows.flush(remove) }
        assertEquals(listOf(setOf(2L, 3L)), removed)
        assertFalse(flushed.isCompleted)
        assertTrue(rows.outstanding)

        gate.complete(Unit)
        assertTrue(flushed.await())
        assertEquals(listOf(setOf(2L, 3L), setOf(1L)), removed)
        assertFalse(rows.outstanding)
    }

    @Test
    fun aFailedFlushReportsItAndShowsTheRowsAgain() = runTest(UnconfinedTestDispatcher()) {
        var failures = 0
        val rows = PendingRemovals(this) { failures++ }
        rows.hide(setOf(1L, 2L))
        assertFalse(rows.flush { error("Disk full") })
        assertTrue(rows.hidden.isEmpty())
        assertEquals(1, failures)
        assertFalse(rows.outstanding)
    }

    @Test
    fun retiredRowsAreNeverCommitted() = runTest(UnconfinedTestDispatcher()) {
        val rows = PendingRemovals(this) { error("Unexpected failure") }
        rows.hide(setOf(1L))
        rows.retire()
        rows.commit(remove, setOf(1L))
        assertTrue(rows.flush(remove))
        assertTrue(removed.isEmpty())
        assertFalse(rows.outstanding)
    }
}
