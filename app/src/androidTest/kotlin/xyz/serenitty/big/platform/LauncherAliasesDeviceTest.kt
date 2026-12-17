package xyz.serenitty.big.platform

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherAliasesDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.packageManager
    private val mainActivity = ComponentName(context, MainActivity::class.java)

    @Test fun installedAliasesResolveExactlyOneAndRebindLaunchableShortcuts() {
        assertEquals(8, LauncherIcon.entries.map { it.icon }.toSet().size)
        for (choice in LauncherIcon.entries) {
            val alias = choice.component(context)
            val info = manager.getActivityInfo(alias, PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(alias.className, info.name)
            assertEquals(mainActivity.className, info.targetActivity)
            assertTrue("${alias.className} must be launchable by the launcher", info.exported)
            assertEquals(choice.icon, info.iconResource)
            val icon = context.getDrawable(info.iconResource) as AdaptiveIconDrawable
            assertNotNull(icon.foreground)
            assertNotNull(icon.background)
            if (Build.VERSION.SDK_INT >= 33) assertNotNull("${alias.className} themed mask", icon.monochrome)
        }

        val original = checkNotNull(activeLauncherIcon(context)) { "Expected exactly one registered launcher alias" }
        val alternate = LauncherIcon.entries.first { it != original && it.inverse != original.inverse }
        val originalComponent = original.component(context)
        val alternateComponent = alternate.component(context)
        val originalOverride = manager.getComponentEnabledSetting(originalComponent)
        val alternateOverride = manager.getComponentEnabledSetting(alternateComponent)
        assertOnlyResolves(originalComponent)

        try {
            val launchIntents = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                shortcutsFor(originalComponent)
                scenario.onActivity { activity -> assertTrue(selectLauncherIcon(activity, alternate)) }
                assertOnlyResolves(alternateComponent)
                shortcutsFor(alternateComponent)
            }
            for (shortcutIntent in launchIntents) {
                ActivityScenario.launch<MainActivity>(shortcutIntent).use { scenario ->
                    scenario.onActivity { activity ->
                        assertEquals(shortcutIntent.action, activity.intent.action)
                        assertEquals(parseEntry(shortcutIntent), parseEntry(activity.intent))
                    }
                }
            }
        } finally {
            manager.setComponentEnabledSetting(originalComponent, originalOverride, PackageManager.DONT_KILL_APP)
            manager.setComponentEnabledSetting(alternateComponent, alternateOverride, PackageManager.DONT_KILL_APP)
            assertOnlyResolves(originalComponent)
            ActivityScenario.launch(MainActivity::class.java).use { shortcutsFor(originalComponent) }
        }
    }

    private fun assertOnlyResolves(component: ComponentName) {
        val launcherIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        val matches = manager.queryIntentActivities(launcherIntent, 0).map {
            ComponentName(it.activityInfo.packageName, it.activityInfo.name)
        }
        assertEquals(listOf(component), matches)
    }

    private fun shortcutsFor(alias: ComponentName): List<Intent> {
        val expected = mapOf(
            "open_app" to (ACTION_OPEN_APP to Entry.OpenEditor),
            "show_message" to (ACTION_SHOW_MESSAGE to Entry.OpenEditor),
            "new_chat" to (ACTION_NEW_CHAT to Entry.NewChat),
        )
        val manager = context.getSystemService(ShortcutManager::class.java)
        val end = android.os.SystemClock.elapsedRealtime() + 5_000
        var shortcuts = manager.dynamicShortcuts.associateBy { it.id }
        while ((shortcuts.keys != expected.keys || shortcuts.values.any { it.activity != alias }) &&
            android.os.SystemClock.elapsedRealtime() < end) {
            android.os.SystemClock.sleep(50)
            shortcuts = manager.dynamicShortcuts.associateBy { it.id }
        }
        assertEquals(expected.keys, shortcuts.keys)
        return expected.map { (id, launch) ->
            val (action, entry) = launch
            val shortcut = shortcuts.getValue(id)
            assertEquals(alias, shortcut.activity)
            assertTrue(shortcut.isEnabled)
            val intent = checkNotNull(shortcut.intent) { "$id did not retain its launch intent" }
            assertEquals(mainActivity, intent.component)
            assertEquals(action, intent.action)
            assertEquals(entry, parseEntry(intent))
            assertTrue("$id must carry no extras", intent.extras?.isEmpty ?: true)
            intent
        }
    }
}
