package xyz.serenitty.big.shell

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.MainActivity
import xyz.serenitty.big.contract.ChatOrientation
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatWindowHostTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun Activity.assertWindow(secure: Boolean, awake: Boolean, orientation: Int) {
        val flags = window.attributes.flags
        assertEquals(secure, flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertEquals(awake, flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        assertEquals(orientation, requestedOrientation)
    }

    @Test fun anEntrysSettingsReachTheRecreatedWindowOnAttachAndLeavingRestoresIt() {
        val host = ChatWindowHost()
        val entry = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            lateinit var first: Activity
            scenario.onActivity {
                first = it
                host.attach(it)
                val window = host.windowOf(entry, secure = false)
                // Never forgotten here: a recreating activity's composition keeps the window for the next activity.
                host.show(window)
                window.setSecure(true)
                window.setKeepScreenOn(true)
                window.requestOrientation(ChatOrientation.PORTRAIT)
                it.assertWindow(secure = true, awake = true, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
            }
            scenario.recreate()
            scenario.onActivity {
                host.detach(first)
                host.attach(it)
                it.assertWindow(secure = true, awake = true, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
                host.windowOf(entry, secure = false).let(host::show).onForgotten()
                it.assertWindow(secure = false, awake = false, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            }
        }
        entry.viewModelStore.clear()
    }

    @Test fun aProtectedChatStillLeavingKeepsTheWindowSecureWhileAnUnprotectedOneEnters() {
        val host = ChatWindowHost()
        val leaving = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val entering = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            scenario.onActivity {
                host.attach(it)
                val outgoing = host.show(host.windowOf(leaving, secure = true))
                // Both are composed during the transition; the newest one does not block capture.
                host.show(host.windowOf(entering, secure = false))
                it.assertWindow(secure = true, awake = false, it.requestedOrientation)
                outgoing.onForgotten()
                it.assertWindow(secure = false, awake = false, it.requestedOrientation)
                host.detach(it)
            }
        }
        leaving.viewModelStore.clear()
        entering.viewModelStore.clear()
    }
}
