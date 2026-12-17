package xyz.serenitty.big.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconSwitchTest {
    private val previous = LauncherIcon.BIG
    private val next = LauncherIcon.LED_INVERSE

    @Test fun successfulChangeLeavesOnlyRequestedEntry() {
        val enabled = mutableSetOf(previous)
        val switched = switchLauncherIcon(previous, next, { enable, disable ->
            enabled.add(enable)
            enabled.remove(disable)
        }, { enabled.singleOrNull() })

        assertTrue(switched)
        assertEquals(setOf(next), enabled)
    }

    @Test fun failedLegacyDisableRollsBackToOnlyPreviousEntry() {
        val enabled = mutableSetOf(previous)
        val changes = mutableListOf<Pair<LauncherIcon, LauncherIcon>>()
        val switched = switchLauncherIcon(previous, next, { enable, disable ->
            changes += enable to disable
            enabled.add(enable)
            if (disable == previous) throw SecurityException("disable refused")
            enabled.remove(disable)
        }, { enabled.singleOrNull() })

        assertFalse(switched)
        assertEquals(listOf(next to previous, previous to next), changes)
        assertEquals(setOf(previous), enabled)
    }

    @Test fun unverifiedSwitchAlsoRestoresPreviousEntry() {
        val enabled = mutableSetOf(previous)
        val switched = switchLauncherIcon(previous, next, { enable, disable ->
            enabled.add(enable)
            enabled.remove(disable)
        }, { null })

        assertFalse(switched)
        assertEquals(setOf(previous), enabled)
    }
}
