package xyz.serenitty.big.security

import android.app.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyConfirmationsTest {
    @Test fun twoTasksWaitTogetherAndEachEndsOnlyThroughItsOwnRequest() {
        val first = Any()
        val second = Any()
        val results = mutableListOf<String>()
        val firstCode = LegacyConfirmations.start(first) { results += "first:$it" }
        val secondCode = LegacyConfirmations.start(second) { results += "second:$it" }
        // The second request leaves the first waiting, so its screen is closed only by its own operation's teardown.
        assertNotEquals(firstCode, secondCode)
        assertTrue(results.isEmpty())

        // A result reaching the wrong activity, or one for a request its operation already ended, is ignored.
        assertTrue(LegacyConfirmations.deliver(first, secondCode, Activity.RESULT_OK))
        LegacyConfirmations.cancel(firstCode)
        assertTrue(LegacyConfirmations.deliver(first, firstCode, Activity.RESULT_OK))
        assertTrue(results.isEmpty())

        assertTrue(LegacyConfirmations.deliver(second, secondCode, Activity.RESULT_OK))
        assertEquals(listOf("second:true"), results)
        assertTrue(LegacyConfirmations.deliver(second, secondCode, Activity.RESULT_CANCELED))
        assertEquals(listOf("second:true"), results)
        assertFalse(LegacyConfirmations.deliver(second, 42, Activity.RESULT_OK))
    }
}
