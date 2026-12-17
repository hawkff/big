package xyz.serenitty.big.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll

/**
 * Rows removed in the list. They hide at once and the store call waits for [commit], so Undo needs
 * no store call. Pending IDs live only in memory: if the process dies, removals not yet written are
 * lost and those rows come back on the next launch, while store writes that already finished stay,
 * even if the rest of their batch did not.
 */
internal class PendingRemovals(private val scope: CoroutineScope, private val onFailed: () -> Unit) {
    var hidden by mutableStateOf(emptySet<Long>())
        private set
    private var uncommitted by mutableStateOf(emptySet<Long>())
    /** Hidden rows whose store call has not started, which Undo can still restore. */
    val pending: Set<Long> get() = uncommitted
    private var running by mutableStateOf(emptyList<Deferred<Boolean>>())

    /** True while a removal still awaits Undo or its store call. */
    val outstanding get() = uncommitted.isNotEmpty() || running.isNotEmpty()

    fun hide(ids: Set<Long>) {
        hidden += ids
        uncommitted += ids
    }

    /** Shows rows again whose removal has not been committed. */
    fun undo(ids: Set<Long>) {
        val restored = ids intersect uncommitted
        uncommitted -= restored
        hidden -= restored
    }

    /** Drops pending removals that another action already made moot, such as Clear. */
    fun retire() {
        uncommitted = emptySet()
    }

    /** Starts the store call for [ids] still pending. A failure shows the rows again. */
    fun commit(remove: suspend (Set<Long>) -> Unit, ids: Set<Long> = uncommitted): Deferred<Boolean>? {
        val accepted = ids intersect uncommitted
        if (accepted.isEmpty()) return null
        uncommitted -= accepted
        val write = scope.async {
            try {
                remove(accepted)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                hidden -= accepted
                onFailed()
                false
            }
        }
        running += write
        write.invokeOnCompletion { running -= write }
        return write
    }

    /** Commits everything pending and returns every store call still running, including the new one. */
    fun flushWrites(remove: suspend (Set<Long>) -> Unit): List<Deferred<Boolean>> {
        // An immediate dispatcher can finish the new write before it would be listed as running.
        return running + listOfNotNull(commit(remove))
    }

    /** Commits everything pending and waits for all store calls. False if any of them failed. */
    suspend fun flush(remove: suspend (Set<Long>) -> Unit): Boolean = flushWrites(remove).awaitAll().all { it }

    /** Stops hiding rows the store no longer lists. Committed rows stay hidden until then. */
    fun forget(listed: List<Long>) {
        val ids = listed.toHashSet()
        hidden = hidden.filterTo(HashSet()) { it in ids }
    }
}
