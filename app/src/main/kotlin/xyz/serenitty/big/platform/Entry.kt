package xyz.serenitty.big.platform

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import xyz.serenitty.big.MainActivity

const val ACTION_OPEN_APP = "xyz.serenitty.big.action.OPEN_APP"
const val ACTION_SHOW_MESSAGE = "xyz.serenitty.big.action.SHOW_MESSAGE"
const val ACTION_NEW_CHAT = "xyz.serenitty.big.action.NEW_CHAT"
internal const val PHRASE_ALIAS = "xyz.serenitty.big.platform.ShowPinnedPhrase"
internal const val ACTION_SHOW_PINNED = "xyz.serenitty.big.action.SHOW_PINNED"
internal const val PHRASE_SCHEME = "big-phrase"

sealed interface Entry {
    data object Ignore : Entry
    data object OpenEditor : Entry
    /** An empty, unsaved chat; the intent carries no text into it. */
    data object NewChat : Entry
    data class Show(val text: String) : Entry
    /** A pinned phrase by its ID; the intent carries no text. */
    data class ShowPinned(val id: Long, val widgetId: Int) : Entry
    data object Invalid : Entry
}

@Suppress("DEPRECATION") // Inspect the raw type; typed getters can mask malformed extras as absent.
fun parseEntry(intent: Intent): Entry {
    val action = intent.action
    if (action == Intent.ACTION_SEND_MULTIPLE) return Entry.Invalid
    if (action == ACTION_SHOW_PINNED) {
        // Only the widget's immutable PendingIntent can launch the private alias.
        if (intent.component?.className != PHRASE_ALIAS) return Entry.Ignore
        val data = intent.data?.takeIf { it.scheme == PHRASE_SCHEME } ?: return Entry.Ignore
        val id = data.schemeSpecificPart?.toLongOrNull() ?: return Entry.Ignore
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        return if (id > 0 && widgetId > 0) Entry.ShowPinned(id, widgetId) else Entry.Ignore
    }
    if (action != Intent.ACTION_SEND && action != ACTION_SHOW_MESSAGE && action != ACTION_OPEN_APP && action != ACTION_NEW_CHAT) {
        return Entry.Ignore
    }
    return try {
        val expectedType = if (action == Intent.ACTION_SEND) "text/plain" else null
        if (intent.data != null || intent.selector != null || intent.type != expectedType) return Entry.Invalid

        val extras = intent.extras
        if (extras?.containsKey(Intent.EXTRA_STREAM) == true ||
            extras?.containsKey(Intent.EXTRA_HTML_TEXT) == true
        ) return Entry.Invalid

        val clip = intent.clipData
        val supplied = extras?.containsKey(Intent.EXTRA_TEXT) == true
        if (action == ACTION_OPEN_APP || action == ACTION_NEW_CHAT || !supplied) {
            return when {
                action == Intent.ACTION_SEND || supplied || clip != null -> Entry.Invalid
                action == ACTION_NEW_CHAT -> Entry.NewChat
                else -> Entry.OpenEditor
            }
        }
        val text = (extras?.get(Intent.EXTRA_TEXT) as? CharSequence)?.toString() ?: return Entry.Invalid
        if (clip != null) {
            // Android's chooser can mirror EXTRA_TEXT in ClipData. No independent clip payload is accepted.
            if (action != Intent.ACTION_SEND || clip.itemCount != 1 || clip.description.mimeTypeCount != 1 ||
                clip.description.getMimeType(0) != "text/plain"
            ) return Entry.Invalid
            val item = clip.getItemAt(0)
            if (item.uri != null || item.intent != null || item.htmlText != null || item.text?.toString() != text) {
                return Entry.Invalid
            }
        }
        val trimmed = text.trim()
        when {
            trimmed.isNotEmpty() -> Entry.Show(trimmed)
            action == ACTION_SHOW_MESSAGE -> Entry.OpenEditor
            else -> Entry.Invalid
        }
    } catch (_: RuntimeException) {
        Entry.Invalid
    }
}

internal fun editorIntent(context: Context, action: String) = Intent(context, MainActivity::class.java)
    .setAction(action)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
