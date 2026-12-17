package xyz.serenitty.big.acceptance

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.appearance.BigSignTheme
import xyz.serenitty.big.appearance.SettingsScreen
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.SettingsGroup
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.glass.glassFallbackReason
import xyz.serenitty.big.sign.SignScreen
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** Run on an idle device with -e profileGlass true. Never changes device settings. */
class GlassProfileTest {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val pkg = instrumentation.targetContext.packageName

    @Test fun compareScrollTypingAndIdleWithIdenticalContent() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("profileGlass") == "true")
        val style = mutableStateOf(Glass.OFF)
        val editing = mutableStateOf(false)
        val text = mutableStateOf("Gate B")
        val fallback = AtomicReference<String?>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var width = 0
            var height = 0
            scenario.onActivity { activity ->
                activity.setContent {
                    val prefs = SignPreferences(glass = style.value)
                    BigSignTheme(prefs) {
                        val reason = glassFallbackReason(prefs)
                        SideEffect { fallback.set(reason) }
                        key(style.value, editing.value) {
                            if (editing.value) {
                                SignScreen(text.value, emptyList(), { text.value = it }, {}, {}, settings = prefs)
                            } else SettingsScreen(prefs, {}, {}, SettingsGroup.APP) {}
                        }
                    }
                }
            }
            for (mode in Glass.entries) {
                scenario.onActivity { style.value = Glass.OFF; editing.value = false }
                instrumentation.waitForIdleSync()
                scenario.onActivity { style.value = mode }
                SystemClock.sleep(650)
                assertNull("No live effect was measured: ${fallback.get()}", fallback.get())
                scenario.onActivity { width = it.window.decorView.width; height = it.window.decorView.height }
                fun swipe(up: Boolean) {
                    val x = width / 2
                    val high = height * 3 / 4
                    val low = height * 2 / 5
                    shell("input swipe $x ${if (up) high else low} $x ${if (up) low else high} 370")
                }
                swipe(true); swipe(false)
                shell("dumpsys gfxinfo $pkg reset")
                repeat(3) { swipe(true); swipe(true); swipe(false); swipe(false) }
                report(mode, "scroll", fallback)
                SystemClock.sleep(900)
                shell("dumpsys gfxinfo $pkg reset"); SystemClock.sleep(1300)
                report(mode, "idle", fallback)
                scenario.onActivity { text.value = "Gate B"; editing.value = true }
                SystemClock.sleep(800)
                shell("dumpsys gfxinfo $pkg reset")
                for (c in " opens at ten. North entrance.") {
                    scenario.onActivity { text.value += c }; SystemClock.sleep(60)
                }
                report(mode, "typing", fallback)
            }
        }
    }

    private fun report(mode: Glass, activity: String, availability: AtomicReference<String?>) {
        instrumentation.waitForIdleSync()
        val fallback = availability.get()
        val measured = if (fallback == null) mode.name else "OPAQUE (requested $mode)"
        val metrics = shell("dumpsys gfxinfo $pkg").lineSequence().map { it.trim() }.filter {
            it.startsWith("Total frames rendered:") || it.startsWith("Janky frames:") || it.startsWith("95th percentile:")
        }.joinToString("; ")
        check(metrics.contains("Total frames rendered:"))
        instrumentation.sendStatus(0, Bundle().apply { putString("glassProfile", "$measured $activity: $metrics; fallback=${fallback ?: "none"}") })
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }
}
