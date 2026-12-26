package xyz.serenitty.big

import android.app.Activity
import android.app.Application
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.os.SystemClock
import androidx.fragment.app.FragmentActivity
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.platform.PhraseWidgetProvider
import xyz.serenitty.big.platform.SignWidgetProvider
import xyz.serenitty.big.platform.refreshWidgets
import xyz.serenitty.big.security.chatAuthenticator
import xyz.serenitty.big.security.openChatVault
import xyz.serenitty.big.state.committedPhraseUpdates
import xyz.serenitty.big.state.committedWidgetUpdates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch

class SignApplication : Application() {
    /** Work that must outlive any activity, such as committing the draft when the app goes to the background. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Instrumented tests replace this and [newChatAuthenticator] before they start an activity. */
    lateinit var chatVault: ChatVault
    var newChatAuthenticator: (FragmentActivity, suspend () -> CharArray) -> ChatAuthenticator = ::chatAuthenticator
    private val stoppedSince = MutableStateFlow<Long?>(null)
    /** elapsedRealtime when the app's last started activity stopped, outside a configuration change; null while one is started. */
    val backgroundSince: StateFlow<Long?> = stoppedSince
    private var started = 0

    override fun onCreate() {
        super.onCreate()
        chatVault = openChatVault(this)
        // Counts the app's own screens across every task and window. Library activities, such as a credential handler
        // or a test harness, do not keep the app in the foreground.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is MainActivity && started++ == 0) {
                    stoppedSince.value = null
                    chatVault.onForeground(SystemClock.elapsedRealtime())
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is MainActivity && --started == 0 && !activity.isChangingConfigurations) {
                    val now = SystemClock.elapsedRealtime()
                    stoppedSince.value = now
                    chatVault.onBackground(now)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        watch(SignWidgetProvider::class.java, ::committedWidgetUpdates)
        watch(PhraseWidgetProvider::class.java, ::committedPhraseUpdates)
    }

    private fun <T> watch(provider: Class<out SignWidgetProvider>, updates: (Application) -> Flow<T>) {
        scope.launch {
            flow { emitAll(updates(this@SignApplication)) }
                .retryWhen { cause, attempt ->
                    if (cause is SQLiteException && attempt < 3) {
                        delay(500L shl attempt.toInt())
                        true
                    } else false
                }
                .catch { android.util.Log.w("SignWidget", "Could not observe sign changes") }
                .collect { refreshWidgets(this@SignApplication, provider) }
        }
    }
}
