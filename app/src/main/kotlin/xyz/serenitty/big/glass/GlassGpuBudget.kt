package xyz.serenitty.big.glass

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import xyz.serenitty.big.contract.Glass

@Composable
internal fun glassGpuBudget(requested: Glass): GlassGpuBudget? {
    if (Build.VERSION.SDK_INT < 34) return null
    val context = LocalView.current.context
    val activity = remember(context) { context.glassActivity() } ?: return null
    val owner = activity as? ViewModelStoreOwner ?: return null
    val model = remember(owner) { ViewModelProvider(owner)[GlassGpuBudgetModel::class.java] }
    if (requested == Glass.OFF) {
        SideEffect { model.reset() }
        return null
    }
    return remember(activity, model) { GlassGpuBudget(activity.window, model) }
}

internal class GlassGpuBudget(private val window: Window, private val model: GlassGpuBudgetModel) {
    val limited: Boolean get() = model.limited

    @Composable
    fun watch() {
        LifecycleStartEffect(window, model) {
            val unsubscribe = model.subscribe(window)
            onStopOrDispose { unsubscribe() }
        }
    }
}

internal class GlassGpuBudgetModel : ViewModel() {
    private val policy by lazy(LazyThreadSafetyMode.NONE) { GlassGpuBudgetPolicy() }
    private val handler by lazy(LazyThreadSafetyMode.NONE) { Handler(Looper.getMainLooper()) }
    private var listener: WindowMetrics? = null
    var limited by mutableStateOf(false)
        private set

    fun subscribe(window: Window): () -> Unit {
        if (limited || !window.decorView.isHardwareAccelerated) return {}
        val observer = listener?.takeIf { it.window === window } ?: run {
            stopMonitoring()
            val next = WindowMetrics(window)
            try {
                window.addOnFrameMetricsAvailableListener(next, handler)
            } catch (_: IllegalStateException) {
                return {}
            }
            listener = next
            next
        }
        observer.users++
        return {
            if (--observer.users == 0 && listener === observer) stopMonitoring()
        }
    }

    fun reset() {
        stopMonitoring()
        if (limited) {
            policy.reset()
            limited = false
        }
    }

    override fun onCleared() = stopMonitoring()

    private fun stopMonitoring() {
        val observer = listener ?: return
        listener = null
        try {
            observer.window.removeOnFrameMetricsAvailableListener(observer)
        } catch (_: IllegalArgumentException) {
            // A window without a threaded renderer can decline registration without throwing.
        }
        policy.discardSamples()
    }

    private inner class WindowMetrics(val window: Window) : Window.OnFrameMetricsAvailableListener {
        var users = 0

        override fun onFrameMetricsAvailable(window: Window, frame: FrameMetrics, dropped: Int) {
            if (listener !== this || window.decorView.windowVisibility != View.VISIBLE) return
            if (dropped > 0 || frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) {
                policy.discardSamples()
                return
            }
            val intended = frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
            if (intended != frame.getMetric(FrameMetrics.VSYNC_TIMESTAMP)) return
            val gpu = frame.getMetric(FrameMetrics.GPU_DURATION)
            if (gpu <= 0L) return
            val deadline = frame.getMetric(FrameMetrics.DEADLINE)
            val budget = if (deadline in 1L..1_000_000_000L) deadline else window.refreshBudgetNs()
            if (policy.record(intended, gpu, budget)) {
                limited = true
                stopMonitoring()
            }
        }
    }
}

private fun Window.refreshBudgetNs(): Long {
    val hz = decorView.display?.refreshRate ?: return 0L
    return if (hz.isFinite() && hz > 0f) (1_000_000_000.0 / hz).toLong() else 0L
}

private tailrec fun Context.glassActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.glassActivity()
    else -> null
}
