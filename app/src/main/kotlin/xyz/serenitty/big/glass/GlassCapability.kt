package xyz.serenitty.big.glass

import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.Glass

internal enum class GlassCapability(val reasonRes: Int? = null) {
    OFF,
    AVAILABLE,
    OLD_ANDROID(R.string.glass_old_android),
    SOFTWARE(R.string.glass_software),
    POWER_SAVE(R.string.glass_power_save),
    HIGH_CONTRAST(R.string.glass_high_contrast),
}

internal fun resolveGlassCapability(
    requested: Glass,
    sdk: Int,
    hardwareAccelerated: Boolean,
    powerSave: Boolean,
    highContrast: Boolean,
): GlassCapability = when {
    requested == Glass.OFF -> GlassCapability.OFF
    sdk < 34 -> GlassCapability.OLD_ANDROID
    highContrast -> GlassCapability.HIGH_CONTRAST
    powerSave -> GlassCapability.POWER_SAVE
    !hardwareAccelerated -> GlassCapability.SOFTWARE
    else -> GlassCapability.AVAILABLE
}

@Composable
internal fun glassCapability(requested: Glass): GlassCapability {
    if (requested == Glass.OFF) return GlassCapability.OFF
    if (Build.VERSION.SDK_INT < 34) return GlassCapability.OLD_ANDROID
    return glassCapability34(requested)
}

private const val HIGH_TEXT_CONTRAST = "high_text_contrast_enabled"

@RequiresApi(34)
@Composable
private fun glassCapability34(requested: Glass): GlassCapability {
    val view = LocalView.current
    val context = view.context
    val power = remember(context) { requireNotNull(context.getSystemService(PowerManager::class.java)) }
    val uiMode = remember(context) { requireNotNull(context.getSystemService(UiModeManager::class.java)) }
    fun readCapability() = resolveGlassCapability(
        requested, Build.VERSION.SDK_INT, view.isHardwareAccelerated, power.isPowerSaveMode,
        uiMode.contrast > 0f || highContrastText(context),
    )
    var capability by remember(view, requested) { mutableStateOf(readCapability()) }
    DisposableEffect(view, requested) {
        val update = { capability = readCapability() }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = update()
            override fun onViewDetachedFromWindow(v: View) { capability = GlassCapability.SOFTWARE }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = update()
        }
        val contrast = UiModeManager.ContrastChangeListener { update() }
        view.addOnAttachStateChangeListener(attachment)
        context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        uiMode.addContrastChangeListener(context.mainExecutor, contrast)
        val stopObservingText = if (Build.VERSION.SDK_INT >= 36) {
            HighContrastText36.observe(context, update)
        } else {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = update()
            }
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(HIGH_TEXT_CONTRAST), false, observer,
            )
            val unregister: () -> Unit = { context.contentResolver.unregisterContentObserver(observer) }
            unregister
        }
        update()
        onDispose {
            stopObservingText()
            uiMode.removeContrastChangeListener(contrast)
            context.unregisterReceiver(receiver)
            view.removeOnAttachStateChangeListener(attachment)
        }
    }
    return capability
}

private fun highContrastText(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 36) {
    HighContrastText36.enabled(context)
} else {
    // AOSP 34–35 marks this setting readable; default to opaque if an OEM restricts it.
    try {
        Settings.Secure.getInt(context.contentResolver, HIGH_TEXT_CONTRAST, 0) != 0
    } catch (_: SecurityException) {
        true
    }
}

@RequiresApi(36)
private object HighContrastText36 {
    fun enabled(context: Context): Boolean =
        requireNotNull(context.getSystemService(AccessibilityManager::class.java)).isHighContrastTextEnabled

    fun observe(context: Context, update: () -> Unit): () -> Unit {
        val manager = requireNotNull(context.getSystemService(AccessibilityManager::class.java))
        val listener = AccessibilityManager.HighContrastTextStateChangeListener { update() }
        manager.addHighContrastTextStateChangeListener(context.mainExecutor, listener)
        return { manager.removeHighContrastTextStateChangeListener(listener) }
    }
}
