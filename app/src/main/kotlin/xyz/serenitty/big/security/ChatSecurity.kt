package xyz.serenitty.big.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.annotation.MainThread
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.state.chatRecords
import java.io.File
import java.util.WeakHashMap
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The app's one vault, built on state's chatRecords(context). Called once by the application. */
fun openChatVault(context: Context): ChatVault {
    val app = context.applicationContext
    return EncryptedChatVault(MainScope(), chatRecords(app), KeystoreDeviceKeys(app), app::getContentResolver)
}

/**
 * The SQLCipher key of the app's one database, unwrapped by a non-interactive Keystore key, so it never prompts and
 * the widget and the sign store can open the database. Blocks briefly on the Keystore; call it off the main thread.
 * Throws IllegalStateException if the key's wrapper was lost or no longer opens, or if an encrypted database exists
 * without it; the caller must then fail rather than create an empty database.
 */
fun databaseKey(context: Context): ByteArray =
    databaseKey(File(context.noBackupFilesDir, "database.key"), "database-key", context.databaseList().map(context::getDatabasePath))

/**
 * Device confirmation through the system prompt on [activity]: BiometricPrompt with a strong biometric or the device
 * credential on API 30+, the Keyguard credential screen on API 26-29. [passphrase] asks the user in the caller's own
 * UI. A prompt fails with CANCELLED when it is dismissed, when [activity] has saved its state, or when it is destroyed;
 * cancelling the caller also closes it. On API 26-29 [activity] must pass its results to [deliverChatConfirmation].
 */
fun chatAuthenticator(activity: FragmentActivity, passphrase: suspend () -> CharArray): ChatAuthenticator =
    object : ChatAuthenticator {
        // One prompt at a time per activity: a later BiometricPrompt would take over the earlier one's callback.
        override suspend fun confirmDevice(cipher: Cipher?): Cipher? = promptLock(activity).withLock { confirm(cipher) }

        private suspend fun confirm(cipher: Cipher?): Cipher? = withContext(Dispatchers.Main.immediate) {
            if (activity.supportFragmentManager.isStateSaved) throw ChatVaultException(Reason.CANCELLED)
            val title = activity.getString(R.string.security_confirm_title)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.awaitUser { finish ->
                    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) =
                            finish(Result.success(result.cryptoObject?.cipher))

                        override fun onAuthenticationError(code: Int, message: CharSequence) = finish(Result.failure(ChatVaultException(
                            if (code == BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL) Reason.NO_SECURE_LOCK else Reason.CANCELLED,
                        )))
                    })
                    val info = BiometricPrompt.PromptInfo.Builder()
                        .setTitle(title)
                        .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
                        .build()
                    if (cipher == null) prompt.authenticate(info) else prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
                    prompt::cancelAuthentication
                }
            } else {
                @Suppress("DEPRECATION")
                val intent = activity.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, null)
                    ?: throw ChatVaultException(Reason.NO_SECURE_LOCK)
                activity.awaitUser { finish ->
                    val request = LegacyConfirmations.start(activity) { confirmed ->
                        finish(if (confirmed) Result.success(cipher) else Result.failure(ChatVaultException(Reason.CANCELLED)))
                    }
                    try {
                        ActivityCompat.startActivityForResult(activity, intent, request, null)
                    } catch (e: RuntimeException) {
                        LegacyConfirmations.cancel(request)
                        throw ChatVaultException(Reason.CANCELLED, e)
                    }
                    // Closes the credential screen too, so nothing stays answerable once the operation has ended.
                    val close: () -> Unit = {
                        LegacyConfirmations.cancel(request)
                        activity.finishActivity(request)
                    }
                    close
                }
            }
        }

        override suspend fun passphrase() = passphrase()
    }

/**
 * Waits for the result a prompt passes to `finish`. [start] launches the prompt on the main thread and returns how to
 * stop it, which runs if the activity is destroyed or the caller is cancelled; both fail with CANCELLED.
 */
private suspend fun <T> FragmentActivity.awaitUser(start: (finish: (Result<T>) -> Unit) -> () -> Unit): T =
    suspendCancellableCoroutine { continuation ->
        var done = false
        lateinit var observer: LifecycleEventObserver
        fun finish(result: Result<T>) {
            if (done) return
            done = true
            lifecycle.removeObserver(observer)
            continuation.resumeWith(result)
        }
        lateinit var stop: () -> Unit
        fun abandon() {
            if (done) return
            stop()
            finish(Result.failure(ChatVaultException(Reason.CANCELLED)))
        }
        observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) abandon() }
        lifecycle.addObserver(observer)
        stop = try {
            start(::finish)
        } catch (e: Throwable) {
            done = true
            lifecycle.removeObserver(observer)
            throw e
        }
        continuation.invokeOnCancellation { ContextCompat.getMainExecutor(this).execute(::abandon) }
    }

private val promptLocks = WeakHashMap<FragmentActivity, Mutex>()

private fun promptLock(activity: FragmentActivity) = synchronized(promptLocks) { promptLocks.getOrPut(activity) { Mutex() } }

/**
 * API 26-29 credential screens, each started for result by its own activity under a request code of its own, so ending
 * its operation can close it with finishActivity on that activity. Activities hand each result to
 * [deliverChatConfirmation]. Several may wait at once, one per big task; a result that does not match a waiting
 * request's activity and code, such as one that outlived its operation, is ignored.
 */
internal object LegacyConfirmations {
    private const val FIRST_CODE = 0x6300
    private const val CODES = 256
    private class Waiting(val owner: Any, val onResult: (confirmed: Boolean) -> Unit)
    private val waiting = HashMap<Int, Waiting>()
    private var next = 0

    @MainThread
    fun start(owner: Any, onResult: (confirmed: Boolean) -> Unit): Int {
        check(waiting.size < CODES) { "Too many credential screens are waiting" }
        var code: Int
        do {
            code = FIRST_CODE + next
            next = (next + 1) % CODES
        } while (code in waiting)
        waiting[code] = Waiting(owner, onResult)
        return code
    }

    @MainThread
    fun cancel(code: Int) {
        waiting.remove(code)
    }

    @MainThread
    fun deliver(owner: Any, code: Int, resultCode: Int): Boolean {
        if (code !in FIRST_CODE until FIRST_CODE + CODES) return false
        val request = waiting[code]?.takeIf { it.owner === owner } ?: return true
        waiting.remove(code)
        request.onResult(resultCode == Activity.RESULT_OK)
        return true
    }
}

/**
 * Hands [activity]'s result to the credential confirmation it is waiting for; false if [requestCode] is not one of its
 * codes.
 */
@MainThread
fun deliverChatConfirmation(activity: Activity, requestCode: Int, resultCode: Int): Boolean =
    LegacyConfirmations.deliver(activity, requestCode, resultCode)
