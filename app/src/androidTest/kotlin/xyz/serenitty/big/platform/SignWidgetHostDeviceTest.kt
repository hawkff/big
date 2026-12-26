package xyz.serenitty.big.platform

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.widget.ImageView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.MainActivity
import xyz.serenitty.big.R
import xyz.serenitty.big.state.SignViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class SignWidgetHostDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val provider = ComponentName(context, SignWidgetProvider::class.java)

    @Test fun installedProviderHasAStaticPreviewAndDoesNotPoll() {
        val info = AppWidgetManager.getInstance(context).installedProviders.single { it.provider == provider }
        assertEquals(AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, info.widgetCategory)
        assertEquals(0, info.updatePeriodMillis)
        assertEquals(AppWidgetProviderInfo.RESIZE_HORIZONTAL or AppWidgetProviderInfo.RESIZE_VERTICAL, info.resizeMode)
        assertEquals(R.drawable.platform_widget_preview, info.previewImage)
        assertNotNull(info.loadPreviewImage(context, context.resources.displayMetrics.densityDpi))
        assertEquals(R.layout.platform_widget, info.initialLayout)
        if (Build.VERSION.SDK_INT >= 31) assertEquals(R.layout.platform_widget, info.previewLayout)
        onMain {
            val preview = LayoutInflater.from(context).inflate(info.initialLayout, null) as ImageView
            assertEquals("big", preview.contentDescription.toString())
            assertNotNull(preview.drawable)
        }
    }

    @Test fun boundHostUpdatesOnBindResizeAndRoomCommitAndOpensEditor() {
        assumeTrue(
            "Requires -e platformWidgetHost true and adb shell appwidget grantbind on a fresh emulator",
            InstrumentationRegistry.getArguments().getString("platformWidgetHost") == "true",
        )
        val manager = AppWidgetManager.getInstance(context)
        assertTrue("Run only on a fresh emulator with no existing big widgets", manager.getAppWidgetIds(provider).isEmpty())
        val store = onMain { SignViewModel(context.applicationContext as Application) }
        val original = awaitStore { store.exportBackup(includeContent = true) }
        val host = AppWidgetHost(context, 0x426967)
        val id = host.allocateAppWidgetId()
        var stateChanged = false
        try {
            val initial = options(128, 64, 128, 64)
            assertTrue(
                "Run adb shell appwidget grantbind --package ${context.packageName} --user 0 before opting in",
                manager.bindAppWidgetIdIfAllowed(id, provider, initial),
            )
            val info = checkNotNull(manager.getAppWidgetInfo(id))
            assertEquals(provider, info.provider)
            val view = onMain {
                host.createView(context, id, info).also { host.startListening() }
            }
            val initialFrame = await("a widget from the installed provider after binding") { frame(view) }
            assertDimensions(initialFrame.bitmap, 128, 64)

            val sample = "Wi4 8"
            val ink = 0xFF0066FF.toInt()
            val paper = 0xFFFFDD00.toInt()
            val preferences = original.settings.copy(font = "monospace", ink = ink, paper = paper)
            stateChanged = true
            awaitStore { store.setPreferences(preferences) }
            onMain { store.edit(" \n$sample  ") }
            // No direct refresh call: the application's Room observer must deliver the committed sign.
            val sign = await("current sign and colors after Room commit") {
                frame(view)?.takeIf { it.description == sample && it.paper == paper }
            }
            assertDimensions(sign.bitmap, 128, 64)
            assertInk(sign.bitmap, ink)

            manager.updateAppWidgetOptions(id, options(112, 68, 224, 132))
            val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val width = if (landscape) 224 else 112
            val height = if (landscape) 68 else 132
            val resized = await("different bitmap dimensions after the host resized") {
                frame(view)?.takeIf { it.description == sample && matchesDimensions(it.bitmap, width, height) }
            }
            assertEquals(paper, resized.paper)
            assertInk(resized.bitmap, ink)

            val serifPreferences = preferences.copy(font = "serif")
            awaitStore { store.setPreferences(serifPreferences) }
            val fontChanged = await("updated glyphs after a font-only Room commit") {
                frame(view)?.takeIf { it.description == sample && !it.bitmap.sameAs(resized.bitmap) }
            }
            assertDimensions(fontChanged.bitmap, width, height)
            assertEquals(paper, fontChanged.paper)
            assertInk(fontChanged.bitmap, ink)

            val finalText = "  Gate  27\nReady 🚉  "
            val history = listOf("First train", "Mind the gap")
            val seeded = original.copy(
                settings = serifPreferences,
                content = checkNotNull(original.content).copy(current = finalText, recents = history),
            )
            onMain { store.edit(" \n ") }
            await("blank draft rendered as big") { frame(view)?.takeIf { it.description == "big" } }
            assertEquals(" \n ", awaitStore { store.exportBackup(includeContent = true) }.content?.current)
            onMain { store.edit("An earlier sign") }
            awaitStore {
                // Drain the preceding edit and install a clean draft distinct from history before opening the activity.
                store.exportBackup(includeContent = false)
                store.restoreBackup(seeded, store.ui.value.revision)
            }
            await("latest sign after consecutive Room commits") { frame(view)?.takeIf { it.description == finalText.trim() } }
            val revision = store.ui.value.revision
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForEditor()
                compose.onNodeWithContentDescription(context.getString(R.string.sign_settings)).performClick()
                val settingsHeading = compose.onNodeWithText(context.getString(R.string.appearance_group_app))
                settingsHeading.assertIsDisplayed()
                compose.onNode(hasSetTextAction()).assertDoesNotExist()
                lateinit var foreground: MainActivity
                scenario.onActivity { activity ->
                    foreground = activity
                    val widgetSign = view.findViewById<ImageView>(R.id.platform_widget_sign)
                    assertTrue("RemoteViews must attach an editor click action", widgetSign.performClick())
                }
                waitForEditor()
                settingsHeading.assertDoesNotExist()
                val editor = compose.onNode(hasSetTextAction()).assertIsDisplayed()
                assertEquals(finalText, editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                scenario.onActivity { assertSame(foreground, it) }
            }
            val saved = checkNotNull(awaitStore { store.exportBackup(includeContent = true) }.content)
            assertEquals(finalText, saved.current)
            assertEquals(history, saved.recents)
            assertEquals("Widget click must not record or promote history", revision, store.ui.value.revision)
        } finally {
            try {
                onMain { host.stopListening() }
                host.deleteAppWidgetId(id)
            } finally {
                try {
                    host.deleteHost()
                } finally {
                    if (stateChanged) awaitStore { store.restoreBackup(original, store.ui.value.revision) }
                }
            }
        }
    }

    @Test fun aPhraseWidgetShowsItsChosenPinOpensItFullScreenAndAsksAgainOnceUnpinned() {
        assumeTrue(
            "Requires -e platformWidgetHost true and adb shell appwidget grantbind on a fresh emulator",
            InstrumentationRegistry.getArguments().getString("platformWidgetHost") == "true",
        )
        val phrases = ComponentName(context, PhraseWidgetProvider::class.java)
        val manager = AppWidgetManager.getInstance(context)
        assertTrue("Use a fresh emulator", manager.getAppWidgetIds(phrases).isEmpty())
        val store = onMain { SignViewModel(context.applicationContext as Application) }
        val original = awaitStore { store.exportBackup(includeContent = true) }
        val host = AppWidgetHost(context, 0x426968)
        val id = host.allocateAppWidgetId()
        try {
            awaitStore {
                store.pin("  Which platform?\n")
                store.pin("Another phrase")
            }
            val pinned = store.ui.value.favorites.single { it.preview.trim() == "Which platform?" }
            assertTrue(manager.bindAppWidgetIdIfAllowed(id, phrases, options(128, 64, 128, 64)))
            val view = onMain { host.createView(context, id, manager.getAppWidgetInfo(id)).also { host.startListening() } }
            val choose = context.getString(R.string.platform_phrase_choose)
            await("a request to choose a phrase") { frame(view)?.takeIf { it.description == choose } }

            val configure = Intent(context, PhraseWidgetActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            ActivityScenario.launchActivityForResult<PhraseWidgetActivity>(configure).use { scenario ->
                compose.waitUntil(10_000) { compose.onAllNodes(hasText("Which platform?", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Which platform?", substring = true).performClick()
                assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
                assertEquals(id, scenario.result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
            }
            await("the chosen phrase") { frame(view)?.takeIf { it.description == "Which platform?" } }
            assertEquals(pinned.id, phraseChoice(context, id))
            val paper = 0xff124578.toInt()
            onMain { store.edit("Unrelated draft") }
            awaitStore { store.setPreferences(original.settings.copy(paper = paper)) }
            await("the same pin with new colors") {
                frame(view)?.takeIf { it.description == "Which platform?" && it.paper == paper }
            }

            // A temporary read failure must hide the text without changing what the widget opens.
            awaitStore { refreshPhraseWidget(context, id) { throw SQLiteException("Temporarily unavailable") } }
            await("a neutral preview that keeps the shortcut") {
                onMain { view.findViewById<ImageView>(R.id.platform_widget_sign)?.contentDescription }
                    ?.takeIf { it == context.getString(R.string.platform_widget_phrase) }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForEditor()
                onMain { assertTrue(view.findViewById<ImageView>(R.id.platform_widget_sign).performClick()) }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasContentDescription(context.getString(R.string.presentation_controls))).fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals("  Which platform?\n", store.ui.value.text)
            }

            val oldTap = Entry.ShowPinned(pinned.id, id)
            assertTrue(awaitStore { isCurrentPhrase(context, oldTap) })
            val second = store.ui.value.favorites.single { it.preview == "Another phrase" }
            awaitStore { updatePhraseWidget(context, id, second.id) }
            await("the replacement phrase") { frame(view)?.takeIf { it.description == second.preview } }
            assertTrue(!awaitStore { isCurrentPhrase(context, oldTap) })
            val revision = store.ui.value.revision
            val rejected = runCatching {
                awaitStore { store.displayPinned(pinned.id) { isCurrentPhrase(context, oldTap) } }
            }
            assertTrue(rejected.exceptionOrNull() is IllegalStateException)
            assertEquals(revision, store.ui.value.revision)
            assertTrue(!store.ui.value.selectingRecent)
            awaitStore { store.unpin(second.id) }
            await("a request to choose again") { frame(view)?.takeIf { it.description == choose } }
            assertEquals(0L, phraseChoice(context, id))
        } finally {
            onMain { host.stopListening() }
            host.deleteAppWidgetId(id)
            host.deleteHost()
            awaitStore { store.restoreBackup(original, store.ui.value.revision) }
        }
    }

    @Test fun changingAChoiceDoesNotRetargetAnOlderWidgetFrame() {
        val first = showPhrase(context, 1, 23)
        assertNotEquals(first, showPhrase(context, 1, 24))
        assertNotEquals(first, showPhrase(context, 2, 23))
        assertNotEquals(choosePhrase(context, 1), choosePhrase(context, 2))
    }

    @Test fun theTileRequiresSystemPermissionAndPhraseLaunchesArePrivate() {
        val pm = context.packageManager
        val tile = pm.getServiceInfo(ComponentName(context, SignTileService::class.java), 0)
        assertTrue(tile.exported)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.permission)
        val alias = pm.getActivityInfo(ComponentName(context, PHRASE_ALIAS), 0)
        assertTrue(!alias.exported)
        assertEquals(MainActivity::class.java.name, alias.targetActivity)
    }

    @Test fun choosingAPhraseIsRefusedForAWidgetThatIsNotAPhraseWidget() {
        val stray = Intent(context, PhraseWidgetActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 12_345)
        ActivityScenario.launchActivityForResult<PhraseWidgetActivity>(stray).use {
            assertEquals(Activity.RESULT_CANCELED, it.result.resultCode)
        }
    }

    private fun waitForEditor() {
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
    }

    private fun <T> awaitStore(action: suspend () -> T): T = runBlocking { withTimeout(10_000) { action() } }

    private data class Frame(val description: String, val paper: Int, val bitmap: Bitmap)

    private fun frame(hostView: AppWidgetHostView): Frame? = onMain {
        val sign = hostView.findViewById<ImageView>(R.id.platform_widget_sign) ?: return@onMain null
        val bitmap = (sign.drawable as? BitmapDrawable)?.bitmap ?: return@onMain null
        val paper = (sign.background as? ColorDrawable)?.color ?: return@onMain null
        Frame(sign.contentDescription.toString(), paper, bitmap)
    }

    private fun assertInk(bitmap: Bitmap, ink: Int) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("Expected visible text in the selected ink color", ink in pixels)
    }

    private fun assertDimensions(bitmap: Bitmap, dpWidth: Int, dpHeight: Int) {
        assertTrue("${bitmap.width}×${bitmap.height} bitmap for a ${dpWidth}×${dpHeight}dp widget", matchesDimensions(bitmap, dpWidth, dpHeight))
    }

    private fun matchesDimensions(bitmap: Bitmap, dpWidth: Int, dpHeight: Int): Boolean {
        val scale = minOf(context.resources.displayMetrics.density, 256f / maxOf(dpWidth, dpHeight))
        return bitmap.width == (dpWidth * scale).roundToInt() && bitmap.height == (dpHeight * scale).roundToInt()
    }

    private fun options(minWidth: Int, minHeight: Int, maxWidth: Int, maxHeight: Int) = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, minWidth)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, minHeight)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, maxWidth)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, maxHeight)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun <T : Any> await(description: String, read: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            read()?.let { return it }
            SystemClock.sleep(40)
        }
        error("Timed out waiting for $description")
    }
}
