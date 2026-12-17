package xyz.serenitty.big.library

import xyz.serenitty.big.contract.FeatureActions
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

private val unsupported = Proxy.newProxyInstance(FeatureActions::class.java.classLoader, arrayOf(FeatureActions::class.java)) { _, method, _ ->
    error("Unexpected ${method.name}")
} as FeatureActions

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryEditorStateTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun flushReportsAFavoriteRemovalThatFailsWhileRecentsAreStillWriting() = runTest(UnconfinedTestDispatcher()) {
        val recentGate = CompletableDeferred<Unit>()
        val favoriteGate = CompletableDeferred<Unit>()
        val actions = object : FeatureActions by unsupported {
            override suspend fun deleteRecents(ids: Set<Long>) = recentGate.await()
        }
        val editor = LibraryEditorState()
        editor.favoriteRemovals.hide(setOf(8L))
        editor.favoriteRemovals.commit({ favoriteGate.await(); error("Unpin failed") }, setOf(8L))
        editor.recentRemovals.hide(setOf(2L))

        val flushed = async { editor.flushRemovals(actions) }
        favoriteGate.complete(Unit)
        recentGate.complete(Unit)
        assertFalse(flushed.await())
    }
}
