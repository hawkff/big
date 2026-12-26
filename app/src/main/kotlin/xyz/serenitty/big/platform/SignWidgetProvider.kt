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
import xyz.serenitty.big.contract.WidgetSign
import xyz.serenitty.big.state.readWidgetSign
import xyz.serenitty.big.state.signDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

open class SignWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) = refresh(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) =
        refresh(context)

    private fun refresh(context: Context) {
        val pending = goAsync()
        refreshWidgets(context, javaClass) { pending?.finish() }
    }
}

private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private val refreshes = mutableMapOf<Class<out SignWidgetProvider>, Job>()

internal fun refreshWidgets(context: Context, provider: Class<out SignWidgetProvider>, finished: (() -> Unit)? = null) {
    val app = context.applicationContext
    widgetScope.launch {
        refreshes[provider]?.cancel()
        refreshes[provider] = widgetScope.launch refresh@{
            try {
                val manager = AppWidgetManager.getInstance(app)
                val ids = withContext(Dispatchers.IO) { manager.getAppWidgetIds(ComponentName(app, provider)) }
                if (ids.isEmpty()) return@refresh
                if (provider == PhraseWidgetProvider::class.java) {
                    for (id in ids) refreshPhraseWidget(app, id)
                } else {
                    val sign = readWidgetSign(app)
                    val open = PendingIntent.getActivity(app, 0, editorIntent(app, ACTION_OPEN_APP), PendingIntent.FLAG_IMMUTABLE)
                    for (id in ids) publish(app, manager, id, sign.settings, widgetText(sign.text), open)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("SignWidget", "Could not refresh widgets", failure)
            }
        }.also { job -> if (finished != null) job.invokeOnCompletion { finished() } }
    }
}

// Serialize configuration with resize and database events so an old frame can't replace a new choice.
private val phraseUpdates = Mutex()

internal suspend fun isCurrentPhrase(context: Context, entry: Entry.ShowPinned) = phraseUpdates.withLock {
    withContext(Dispatchers.IO) {
        AppWidgetManager.getInstance(context).getAppWidgetInfo(entry.widgetId)?.provider ==
            ComponentName(context, PhraseWidgetProvider::class.java) && phraseChoice(context, entry.widgetId) == entry.id
    }
}

internal suspend fun refreshPhraseWidget(
    context: Context, id: Int, read: suspend (Long) -> WidgetSign = { signDao(context).readWidgetPhrase(it) },
) = phraseUpdates.withLock {
    val manager = AppWidgetManager.getInstance(context)
    var choice = phraseChoice(context, id)
    fun tap() = if (choice == 0L) choosePhrase(context, id) else showPhrase(context, id, choice)
    try {
        val phrase = read(choice)
        // Only a successful read can tell us the phrase was unpinned.
        if (phrase.text.isEmpty() && choice != 0L) {
            choice = 0
            withContext(Dispatchers.IO) { savePhraseChoice(context, id, 0) }
        }
        val text = if (choice == 0L) context.getString(R.string.platform_phrase_choose) else widgetText(phrase.text)
        publish(context, manager, id, phrase.settings, text, tap())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Log.w("SignWidget", "Could not refresh a pinned phrase", failure)
        // Hide stale text, but keep the tap target through a temporary storage or rendering failure.
        val fallback = RemoteViews(context.packageName, R.layout.platform_widget).apply {
            val label = if (choice == 0L) R.string.platform_phrase_choose else R.string.platform_widget_phrase
            setImageViewResource(R.id.platform_widget_sign, R.drawable.platform_widget_preview)
            setContentDescription(R.id.platform_widget_sign, context.getString(label))
            setOnClickPendingIntent(R.id.platform_widget_sign, tap())
        }
        try { manager.updateAppWidget(id, fallback) }
        catch (e: RuntimeException) { Log.w("SignWidget", "Could not clear the widget", e) }
    }
}

internal suspend fun updatePhraseWidget(context: Context, id: Int, choice: Long) = phraseUpdates.withLock {
    val manager = AppWidgetManager.getInstance(context)
    val phrase = signDao(context).readWidgetPhrase(choice)
    check(phrase.text.isNotEmpty()) { "That phrase is no longer pinned." }
    val views = withContext(Dispatchers.IO) {
        widgetViews(context, phrase.settings, widgetText(phrase.text), showPhrase(context, id, choice), manager.getAppWidgetOptions(id))
    }
    // Once the choice reaches disk, finish publication or roll back even if the picker closes.
    withContext(NonCancellable + Dispatchers.IO) {
        val previous = phraseChoice(context, id)
        check(manager.getAppWidgetInfo(id)?.provider == ComponentName(context, PhraseWidgetProvider::class.java))
        try {
            savePhraseChoice(context, id, choice)
            manager.updateAppWidget(id, views)
        } catch (failure: Exception) {
            savePhraseChoice(context, id, previous)
            throw failure
        }
    }
}

private suspend fun publish(
    app: Context, manager: AppWidgetManager, id: Int, settings: SignPreferences, text: String, open: PendingIntent,
) {
    val views = withContext(Dispatchers.IO) { widgetViews(app, settings, text, open, manager.getAppWidgetOptions(id)) }
    // Publish on the dispatcher that cancels superseded work, without suspending first.
    manager.updateAppWidget(id, views)
}

private fun widgetViews(context: Context, settings: SignPreferences, text: String, open: PendingIntent, options: Bundle): RemoteViews {
    fun views(width: Int, height: Int): RemoteViews =
        RemoteViews(context.packageName, R.layout.platform_widget).apply {
            setInt(R.id.platform_widget_sign, "setBackgroundColor", settings.paper)
            setImageViewBitmap(R.id.platform_widget_sign, widgetBitmap(context, settings, text, width, height))
            setContentDescription(R.id.platform_widget_sign, text)
            setOnClickPendingIntent(R.id.platform_widget_sign, open)
        }

    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 120
    val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: 56
    val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).coerceAtLeast(minWidth)
    val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).coerceAtLeast(minHeight)
    val portrait = views(minWidth, maxHeight)
    return if (minWidth == maxWidth && minHeight == maxHeight) portrait
    else RemoteViews(views(maxWidth, minHeight), portrait)
}
