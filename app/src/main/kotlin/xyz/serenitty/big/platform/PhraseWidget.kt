package xyz.serenitty.big.platform

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.BigSignTheme
import xyz.serenitty.big.appearance.Gutter
import xyz.serenitty.big.appearance.groupColor
import xyz.serenitty.big.appearance.groupRow
import xyz.serenitty.big.appearance.isDarkAppearance
import xyz.serenitty.big.library.LibraryEmpty
import xyz.serenitty.big.library.LibraryPreview
import xyz.serenitty.big.library.libraryItemColors
import xyz.serenitty.big.state.SignViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A widget with one pinned phrase, chosen in [PhraseWidgetActivity]; a tap shows the phrase full screen. */
class PhraseWidgetProvider : SignWidgetProvider() {
    override fun onDeleted(context: Context, appWidgetIds: IntArray) =
        phraseChoices(context).edit { appWidgetIds.forEach { remove("$it") } }
}

// Only the IDs of pinned phrases: their text stays in the encrypted database.
private fun phraseChoices(context: Context) = context.getSharedPreferences("phrase_widgets", Context.MODE_PRIVATE)

/** The pinned phrase the widget [widgetId] shows, or 0 before one is chosen. */
internal fun phraseChoice(context: Context, widgetId: Int) = phraseChoices(context).getLong("$widgetId", 0)

internal fun savePhraseChoice(context: Context, widgetId: Int, phraseId: Long) {
    val editor = phraseChoices(context).edit()
    if (phraseId == 0L) editor.remove("$widgetId") else editor.putLong("$widgetId", phraseId)
    check(editor.commit()) { "Could not save the widget choice." }
}

internal fun showPhrase(context: Context, widgetId: Int, phraseId: Long): PendingIntent = PendingIntent.getActivity(
    context, widgetId, editorIntent(context, ACTION_SHOW_PINNED)
        // Extras don't distinguish PendingIntents. Keep the prior tap target until its bitmap is replaced.
        .setClassName(context, PHRASE_ALIAS).setData(Uri.fromParts(PHRASE_SCHEME, phraseId.toString(), null))
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
    PendingIntent.FLAG_IMMUTABLE,
)

internal fun choosePhrase(context: Context, widgetId: Int): PendingIntent = PendingIntent.getActivity(
    context, widgetId,
    // Do not resume a picker left open for another widget.
    Intent(context, PhraseWidgetActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
    PendingIntent.FLAG_IMMUTABLE,
)

/** Chooses the phrase of a new widget, or of one whose phrase was unpinned. */
class PhraseWidgetActivity : ComponentActivity() {
    private val sign: SignViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        // Leaving without a choice also removes a widget that is being added.
        setResult(RESULT_CANCELED, result)
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider
        if (provider != ComponentName(this, PhraseWidgetProvider::class.java)) return finish()
        setContent {
            val state by sign.ui.collectAsStateWithLifecycle()
            var saving by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            val dark = isDarkAppearance(state.settings.palette, state.settings.pureBlack, isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            BigSignTheme(state.settings) {
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(contentPadding = WindowInsets.safeDrawing.asPaddingValues()) {
                        item {
                            Text(
                                stringResource(R.string.platform_phrase_choose),
                                Modifier.padding(horizontal = Gutter * 2, vertical = 16.dp).semantics { heading() },
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                        if (saving || !state.ready && !state.error) item {
                            LinearProgressIndicator(Modifier.padding(horizontal = Gutter * 2))
                        }
                        if (failed) item {
                            Text(stringResource(R.string.action_failed), Modifier.padding(horizontal = Gutter * 2))
                        }
                        if (state.error) item {
                            Text(stringResource(R.string.load_error), Modifier.padding(horizontal = Gutter * 2))
                            TextButton(sign::retry, Modifier.padding(horizontal = Gutter)) { Text(stringResource(R.string.retry)) }
                        } else if (state.ready && state.favorites.isEmpty()) item {
                            LibraryEmpty(Icons.Rounded.PushPin, R.string.library_no_pinned)
                        }
                        itemsIndexed(state.favorites, key = { _, phrase -> phrase.id }) { index, phrase ->
                            ListItem(
                                headlineContent = { LibraryPreview(phrase.preview) },
                                modifier = groupRow(index, state.favorites.size).clickable(enabled = !saving, role = Role.Button) {
                                    if (saving) return@clickable
                                    saving = true
                                    failed = false
                                    lifecycleScope.launch {
                                        try {
                                            updatePhraseWidget(this@PhraseWidgetActivity, widgetId, phrase.id)
                                            setResult(RESULT_OK, result)
                                            finish()
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            saving = false
                                            failed = true
                                        }
                                    }
                                },
                                colors = libraryItemColors(groupColor()),
                            )
                        }
                    }
                }
            }
        }
    }
}
