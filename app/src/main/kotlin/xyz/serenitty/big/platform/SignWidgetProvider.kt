package xyz.serenitty.big.platform

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.widget.RemoteViews
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.state.readWidgetSign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SignWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        requestWidgetRefresh(context) { pending?.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        val pending = goAsync()
        requestWidgetRefresh(context) { pending?.finish() }
    }
}

fun refreshWidgets(context: Context) = requestWidgetRefresh(context)

private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private var widgetRefresh: Job? = null

private fun requestWidgetRefresh(context: Context, finished: (() -> Unit)? = null) {
    val app = context.applicationContext
    widgetScope.launch {
        widgetRefresh?.cancel()
        widgetRefresh = widgetScope.launch refresh@{
            try {
                val manager = AppWidgetManager.getInstance(app)
                val ids = withContext(Dispatchers.IO) {
                    manager.getAppWidgetIds(ComponentName(app, SignWidgetProvider::class.java))
                }
                if (ids.isEmpty()) return@refresh
                val (settings, text) = withContext(Dispatchers.IO) {
                    val sign = readWidgetSign(app)
                    sign.settings to widgetText(sign.text, app.getString(R.string.platform_widget_sample))
                }
                for (id in ids) {
                    val views = withContext(Dispatchers.IO) {
                        widgetViews(app, settings, text, manager.getAppWidgetOptions(id))
                    }
                    // Publish on the dispatcher that cancels superseded work, without suspending first.
                    manager.updateAppWidget(id, views)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("SignWidget", "Could not refresh widgets", failure)
            }
        }.also { job -> if (finished != null) job.invokeOnCompletion { finished() } }
    }
}

private fun widgetViews(context: Context, settings: SignPreferences, text: String, options: Bundle): RemoteViews {
    val openEditor = PendingIntent.getActivity(
        context, 0, editorIntent(context, ACTION_OPEN_APP), PendingIntent.FLAG_IMMUTABLE,
    )
    fun views(width: Int, height: Int): RemoteViews =
        RemoteViews(context.packageName, R.layout.platform_widget).apply {
            setInt(R.id.platform_widget_sign, "setBackgroundColor", settings.paper)
            setImageViewBitmap(R.id.platform_widget_sign, widgetBitmap(context, settings, text, width, height))
            setContentDescription(R.id.platform_widget_sign, text)
            setOnClickPendingIntent(R.id.platform_widget_sign, openEditor)
        }

    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 120
    val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: 56
    val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).coerceAtLeast(minWidth)
    val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).coerceAtLeast(minHeight)
    val portrait = views(minWidth, maxHeight)
    return if (minWidth == maxWidth && minHeight == maxHeight) portrait
    else RemoteViews(views(maxWidth, minHeight), portrait)
}
