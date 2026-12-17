package xyz.serenitty.big.acceptance

import android.app.Activity
import android.app.Application
import android.app.Instrumentation.ActivityResult
import android.content.ClipData
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import xyz.serenitty.big.MainActivity
import xyz.serenitty.big.R
import xyz.serenitty.big.backup.BackupCodec
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.platform.ACTION_OPEN_APP
import xyz.serenitty.big.platform.editorIntent
import xyz.serenitty.big.shell.SignNavigation
import xyz.serenitty.big.state.SignViewModel
import xyz.serenitty.big.state.signDao
import java.io.File
import java.io.Writer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

// Run on a disposable debug installation. Only the synthetic fixtures are written to documents.
class MainActivityAcceptanceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val application = context.applicationContext as Application
    private val store by lazy { compose.runOnUiThread { SignViewModel(application) } }
    private var original: SignBackup? = null

    private val dock = SignBackup(
        BACKUP_FORMAT, BACKUP_VERSION,
        SignPreferences(palette = Palette.NORD, wallpaperAccent = false, haptics = false),
        BackupContent(
            current = "Dock 2\nMind the gap",
            recents = listOf("Dock 2\nMind the gap", "First train"),
            favorites = listOf("Board here\nDoors on left"),
            decks = listOf(SignDeck("Arrival", listOf("Board here", "Dock 2", "Board here"))),
        ),
    )
    private val gate = dock.copy(
        settings = SignPreferences(),
        content = BackupContent(
            current = "Gate 4\nCheck in here",
            recents = listOf("Gate 4\nCheck in here"),
            favorites = listOf("Window open"),
            decks = listOf(SignDeck("Check-in", listOf("Check in here"))),
        ),
    )

    @Before fun preserveStore() {
        // Read through the DAO so that a cold share can start the shell before the view model loads.
        original = await { signDao(application).exportBackup(includeContent = true) }
    }

    @After fun restoreStore() {
        original?.let(::seed)
    }

    @Test fun coldShareDisplaysFullTextOnceAcrossRecreation() {
        val body = shareBody("Cold arrival")
        val revision = await { signDao(application).load().library.revision }
        launch(incomingShare(body)) { scenario ->
            assertSharedSign(body, revision + 1)
            recreateAndExitSharedSign(scenario, body, revision + 1)
        }
    }

    @Test fun warmShareDismissesSettingsHistoryAndLibraryWithoutReplayingOnRecreation() {
        seed(gate)
        launch { scenario ->
            for ((name, open) in listOf<Pair<String, () -> Unit>>(
                "Settings" to { openSettings(R.string.appearance_group_app) },
                "History" to ::openHistory,
                "Library" to {
                    openHistory()
                    node(R.string.library_browse).performClick()
                    node(R.string.library_title).assertIsDisplayed()
                },
            )) {
                waitForEditor()
                open()
                val revision = store.ui.value.revision
                val body = shareBody("$name arrival")
                val share = incomingShare(body)
                lateinit var receivingActivity: MainActivity
                scenario.onActivity {
                    receivingActivity = it
                    it.startActivity(share)
                }
                assertSharedSign(body, revision + 1)
                scenario.onActivity { assertSame(receivingActivity, it) }
                recreateAndExitSharedSign(scenario, body, revision + 1)
            }
        }
    }

    @Test fun rotationKeepsSettingsButARestartedProcessStartsAtTheSign() {
        seed(gate)
        launch { scenario ->
            openSettings(R.string.appearance_group_app)
            scenario.recreate()
            node(R.string.appearance_app_theme).assertIsDisplayed()
            // Dropping the retained view models makes recreation look like a process restart with saved state.
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            assertEditorText(gate.content!!.current)
            node(R.string.appearance_app_theme).assertDoesNotExist()
        }
    }

    @Test fun paletteAndPureBlackRecolorTheShellAndSurviveRecreation() {
        seed(gate)
        launch { scenario ->
            openSettings(R.string.appearance_group_app)
            node(R.string.appearance_nord).performScrollTo().performClick()
            closeSettings()
            assertEditorToolbarColor(0xFF2E3440.toInt())

            openSettings(R.string.appearance_group_app)
            node(R.string.appearance_pure_black).performScrollTo().assertIsOff().performClick().assertIsOn()
            closeSettings()
            assertEditorToolbarColor(0xFF000000.toInt())
            assertStored(gate.copy(settings = gate.settings.copy(palette = Palette.NORD, pureBlack = true)))
            scenario.recreate()
            assertEditorToolbarColor(0xFF000000.toInt())
        }
    }

    @Test fun fullDocumentRoundTripReplacesAllContentAfterConfirmation() {
        seed(dock)
        withDocument { file, uri ->
            launch {
                openSettings()
                exportDocument(uri, includeMessages = true)
                assertTrue("Full export did not contain the synthetic fixture",
                    dock == file.inputStream().use(BackupCodec::decode))
                closeSettings()
                seed(gate)

                openSettings()
                importDocument(uri)
                node(R.string.backup_replace_messages).performScrollTo().assertIsDisplayed()
                node(R.string.backup_recents, 2).performScrollTo().assertIsDisplayed()
                node(R.string.backup_favorites, 1).performScrollTo().assertIsDisplayed()
                node(R.string.backup_decks, 1, 3).performScrollTo().assertIsDisplayed()
                assertStored(gate)
                val revision = store.ui.value.revision
                node(R.string.backup_confirm_restore).performClick()
                assertEditorText(checkNotNull(dock.content).current)
                assertStored(dock)
                assertEquals(revision + 1, store.ui.value.revision)
            }
        }
    }

    @Test fun settingsOnlyRestoreRejectsStalePreviewAndKeepsMessagesOnRetry() {
        seed(dock)
        withDocument { file, uri ->
            launch {
                openSettings()
                exportDocument(uri, includeMessages = false)
                assertFalse(Json.parseToJsonElement(file.readText()).jsonObject.containsKey("content"))
                assertTrue("Settings export did not contain the synthetic settings",
                    dock.copy(content = null) == file.inputStream().use(BackupCodec::decode))
                closeSettings()
                seed(gate)

                openSettings()
                val originalRevision = store.ui.value.revision
                withPickerResult(Intent.ACTION_OPEN_DOCUMENT, null) {
                    node(R.string.backup_import).performScrollTo().performClick()
                }
                node(R.string.backup_restore_title).assertDoesNotExist()
                assertStored(gate)
                assertEquals(originalRevision, store.ui.value.revision)

                importDocument(uri)
                node(R.string.backup_messages_stay).performScrollTo().assertIsDisplayed()
                val addedFavorite = "New synthetic favorite while preview is open"
                await { store.pin(addedFavorite) }
                val content = checkNotNull(gate.content)
                val changed = gate.copy(content = content.copy(favorites = listOf(addedFavorite) + content.favorites))
                val newerRevision = store.ui.value.revision
                assertEquals(originalRevision + 1, newerRevision)
                node(R.string.backup_confirm_restore).performClick()
                waitForText(label(R.string.backup_restore_failed))
                node(R.string.backup_restore_failed).performScrollTo().assertIsDisplayed()
                assertStored(changed)
                assertEquals(newerRevision, store.ui.value.revision)

                importDocument(uri)
                node(R.string.backup_messages_stay).performScrollTo().assertIsDisplayed()
                node(R.string.backup_confirm_restore).performClick()
                assertEditorText(content.current)
                assertStored(changed.copy(settings = dock.settings))
                assertEquals(newerRevision + 1, store.ui.value.revision)
            }
        }
    }

    @Test fun anEditorRequestDuringAShareWriteKeepsTheEditableField() {
        seed(gate)
        launch { scenario ->
            waitForEditor()
            val body = shareBody("Held arrival")
            withHeldStore { release ->
                scenario.onActivity { it.startActivity(incomingShare(body)) }
                // The share's write has started and waits behind the hold.
                compose.waitUntil(15_000) { store.ui.value.selectingRecent }
                scenario.onActivity { it.startActivity(editorIntent(context, ACTION_OPEN_APP)) }
                compose.waitForIdle()
                release()
                compose.waitUntil(15_000) { store.ui.value.text == body && !store.ui.value.selectingRecent }
                compose.waitForIdle()
                assertEditorText(body)
            }
        }
    }

    @Test fun aShareArrivingWhileALibraryPinnedPhraseLoadsIsTheShownSign() {
        seed(gate)
        launch { scenario ->
            openLibrary()
            node(R.string.library_pinned).performClick()
            withHeldStore { release ->
                compose.onNode(hasText("Window open") and hasClickAction()).performClick()
                val body = shareBody("Later arrival")
                scenario.onActivity { it.startActivity(incomingShare(body)) }
                compose.waitUntil(15_000) { store.ui.value.selectingRecent }
                release()
                waitForText(body)
                await { store.exportBackup(includeContent = false) }
                compose.waitForIdle()
                assertEquals(body, store.ui.value.text)
                compose.onNodeWithText(body).assertIsDisplayed()
            }
        }
    }

    @Test fun aLibraryEditThatReturnsAfterHomeLeavesTheDraft() {
        seed(dock)
        launch { scenario ->
            openLibrary()
            withHeldStore { release ->
                rowAction("First train", R.string.library_edit)
                scenario.moveToState(Lifecycle.State.CREATED)
                release()
                await { store.exportBackup(includeContent = false) }
                // Let the library's read finish and its result reach the main thread while stopped.
                repeat(2) { instrumentation.waitForIdleSync() }
                scenario.moveToState(Lifecycle.State.RESUMED)
                node(R.string.library_title).assertIsDisplayed()
                assertEquals(checkNotNull(dock.content).current, store.ui.value.text)
            }
        }
    }

    @Test fun sharingARecentWhoseDeleteAwaitsUndoKeepsItInHistory() {
        seed(dock)
        launch { scenario ->
            openLibrary()
            rowAction("First train", R.string.library_delete)
            scenario.onActivity { it.startActivity(incomingShare("First train")) }
            compose.waitUntil(15_000) { store.ui.value.text == "First train" && !store.ui.value.selectingRecent }
            node(R.string.library_title).assertDoesNotExist()
            await { store.exportBackup(includeContent = false) }
            assertEquals("First train", store.ui.value.recents.first().preview)
        }
    }

    @Test fun leavingThePresentationDropsAPinnedReplyStillLoading() {
        seed(dock)
        launch { scenario ->
            waitForEditor()
            icon(R.string.sign_show_full_screen).performClick()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            withHeldStore { release ->
                icon(R.string.presentation_controls).performClick()
                compose.onNode(hasText("Board here", substring = true) and hasClickAction()).performScrollTo().performClick()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitForEditor()
                release()
                await { store.exportBackup(includeContent = false) }
                compose.waitForIdle()
                assertEditorText(checkNotNull(dock.content).current)
            }
        }
    }

    @Test fun aLibraryPinnedShowStillLoadingIsDroppedByBack() {
        seed(gate)
        launch { scenario ->
            openLibrary()
            node(R.string.library_pinned).performClick()
            withHeldStore { release ->
                compose.onNode(hasText("Window open") and hasClickAction()).performClick()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitForEditor()
                release()
                await { store.exportBackup(includeContent = false) }
                compose.waitForIdle()
                assertEditorText(checkNotNull(gate.content).current)
            }
        }
    }

    @Test fun aLibraryPinnedShowThatReturnsAfterHomeIsDropped() {
        seed(gate)
        launch { scenario ->
            openLibrary()
            node(R.string.library_pinned).performClick()
            withHeldStore { release ->
                compose.onNode(hasText("Window open") and hasClickAction()).performClick()
                scenario.moveToState(Lifecycle.State.CREATED)
                release()
                await { store.exportBackup(includeContent = false) }
                // Let the library's read finish and its result reach the main thread while stopped.
                repeat(2) { instrumentation.waitForIdleSync() }
                await { store.exportBackup(includeContent = false) }
                scenario.moveToState(Lifecycle.State.RESUMED)
                node(R.string.library_title).assertIsDisplayed()
                assertEquals(checkNotNull(gate.content).current, store.ui.value.text)
            }
        }
    }

    @Test fun aShareWaitingForALibraryDeleteIsDroppedByOpenAppAndTyping() =
        assertShareWaitingForALibraryDeleteIsDropped { scenario ->
            scenario.onActivity { it.startActivity(editorIntent(context, ACTION_OPEN_APP)) }
        }

    @Test fun aShareWaitingForALibraryDeleteIsDroppedByLibraryBackAndTyping() =
        assertShareWaitingForALibraryDeleteIsDropped { icon(R.string.library_back).performClick() }

    /** Deletes a recent, receives a share while the delete is held, leaves the library with [toEditor] and types. */
    private fun assertShareWaitingForALibraryDeleteIsDropped(toEditor: (ActivityScenario<MainActivity>) -> Unit) {
        seed(dock)
        launch { scenario ->
            openLibrary()
            withHeldStore { release ->
                rowAction("First train", R.string.library_delete)
                node(R.string.library_undo).assertIsDisplayed()
                scenario.onActivity { it.startActivity(incomingShare("Stale arrival")) }
                // The share first commits the pending delete, which waits behind the hold and retires its Undo.
                compose.waitUntil(15_000) {
                    var arrived = false
                    scenario.onActivity { arrived = ViewModelProvider(it)[SignNavigation::class.java].shareIncoming }
                    arrived
                }
                compose.waitUntil(15_000) { compose.onAllNodes(hasText(label(R.string.library_undo))).fetchSemanticsNodes().isEmpty() }
                toEditor(scenario)
                waitForEditor()
                compose.onNode(hasSetTextAction()).performTextReplacement("Typed meanwhile")
                release()
                await { store.exportBackup(includeContent = false) }
                compose.waitForIdle()
                assertEditorText("Typed meanwhile")
                assertEquals("Typed meanwhile", store.ui.value.text)
                assertFalse(store.ui.value.recents.any { it.preview == "First train" || it.preview == "Stale arrival" })
            }
        }
    }

    private fun shareBody(title: String) = "$title\nhttps://example.test/gate\n" +
        "Board  here 🚉. ".repeat(18) + "\nFinal  marker"

    private fun incomingShare(body: String): Intent {
        val raw = "  $body\n "
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName)
        val receiver = checkNotNull(intent.resolveActivity(context.packageManager))
        assertEquals(MainActivity::class.java.name, receiver.className)
        return intent.setComponent(receiver).putExtra(Intent.EXTRA_TEXT, raw).apply {
            clipData = ClipData.newPlainText(null, raw)
        }
    }

    private fun assertSharedSign(body: String, revision: Long) {
        waitForText(body)
        compose.onNodeWithText(body).assertIsDisplayed()
        node(R.string.appearance_app_theme).assertDoesNotExist()
        node(R.string.appearance_group_app).assertDoesNotExist()
        node(R.string.history_title).assertDoesNotExist()
        node(R.string.library_title).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertShareCommit(body, revision)
    }

    private fun recreateAndExitSharedSign(scenario: ActivityScenario<MainActivity>, body: String, revision: Long) {
        scenario.recreate()
        assertSharedSign(body, revision)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        assertEditorText(body)
        assertShareCommit(body, revision)
    }

    private fun assertShareCommit(body: String, revision: Long) {
        val recent = checkNotNull(store.ui.value.recents.firstOrNull())
        val stored = await { store.recentText(recent.id) }
        assertTrue("Expected the complete shared sign in the editor and at the front of history",
            store.ui.value.text == body && stored == body)
        // History deduplicates identical text, so its row count alone cannot detect replay.
        assertEquals(revision, store.ui.value.revision)
    }

    private fun assertEditorText(expected: String) {
        waitForEditor()
        val text = compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue("Editor did not contain the expected synthetic sign", expected == text)
    }

    private fun assertEditorToolbarColor(expected: Int) {
        waitForEditor()
        // The settings button sits on the toolbar outside the message field; its icon covers a small part of it.
        val button = icon(R.string.sign_settings).captureToImage().toPixelMap()
        var matching = 0
        for (y in 0 until button.height) for (x in 0 until button.width) {
            if (button[x, y].toArgb() == expected) matching++
        }
        assertTrue("Editor toolbar did not have the expected background color", matching > button.width * button.height / 2)
    }

    private fun exportDocument(uri: Uri, includeMessages: Boolean) {
        val option = node(R.string.backup_include_messages).performScrollTo().assertIsOff()
        if (includeMessages) option.performClick().assertIsOn()
        withPickerResult(Intent.ACTION_CREATE_DOCUMENT, uri) {
            node(R.string.backup_export).performScrollTo().performClick()
            waitForText(label(R.string.backup_exported))
        }
        node(R.string.backup_exported).performScrollTo().assertIsDisplayed()
    }

    private fun importDocument(uri: Uri) = withPickerResult(Intent.ACTION_OPEN_DOCUMENT, uri) {
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(label(R.string.backup_restore_title))
        node(R.string.backup_restore_title).assertIsDisplayed()
    }

    private fun withPickerResult(action: String, uri: Uri?, interact: () -> Unit) {
        // Supply only the picker result; the app still performs the real resolver I/O and restore.
        val result = if (uri == null) ActivityResult(Activity.RESULT_CANCELED, null)
        else ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
        val filter = IntentFilter(action).apply {
            addDataType("*/*")
            addCategory(Intent.CATEGORY_OPENABLE)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        val monitor = instrumentation.addMonitor(filter, result, true)
        try {
            interact()
            assertEquals(1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun withDocument(block: (File, Uri) -> Unit) {
        val directory = File(context.cacheDir, "library-share")
        check(directory.mkdirs() || directory.isDirectory)
        val file = File.createTempFile("acceptance-", ".json", directory)
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.library.share", file)
            block(file, uri)
        } finally {
            file.delete()
        }
    }

    private fun launch(
        intent: Intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN),
        block: (ActivityScenario<MainActivity>) -> Unit,
    ) = ActivityScenario.launch<MainActivity>(intent).use(block)

    private fun openSettings(group: Int = R.string.appearance_group_data) {
        waitForEditor()
        icon(R.string.sign_settings).performClick()
        node(group).performClick()
        node(group).assertIsDisplayed()
    }

    private fun openLibrary() {
        openHistory()
        node(R.string.library_browse).performClick()
        node(R.string.library_title).assertIsDisplayed()
    }

    /** Runs a row's labeled action, as TalkBack does, on the library row showing [preview]. */
    private fun rowAction(preview: String, name: Int) {
        val row = compose.onNode(hasText(preview) and hasClickAction()).performScrollTo().fetchSemanticsNode()
        val action = row.config[SemanticsActions.CustomActions].single { it.label == label(name) }.action
        compose.runOnUiThread { action() }
        compose.waitForIdle()
    }

    /**
     * Holds the store's ordered queue while [block] runs, so later calls wait behind it, until it calls the
     * release function or ends. Exporting history to a writer that blocks keeps the hold inside the queue; it
     * needs one recent. The writer gives up after a minute, so a failed test cannot wedge the store.
     */
    private fun withHeldStore(block: (release: () -> Unit) -> Unit) {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val writer = object : Writer() {
            override fun write(buffer: CharArray, offset: Int, length: Int) {
                entered.countDown()
                gate.await(60, TimeUnit.SECONDS)
            }
            override fun flush() = Unit
            override fun close() = Unit
        }
        val hold = CoroutineScope(Dispatchers.Default).launch { store.writeHistory(writer) }
        val release = {
            gate.countDown()
            runBlocking { withTimeout(15_000) { hold.join() } }
        }
        try {
            assertTrue("The store did not start the hold", entered.await(15, TimeUnit.SECONDS))
            block(release)
        } finally {
            gate.countDown()
        }
    }

    private fun openHistory() {
        waitForEditor()
        icon(R.string.sign_history).performClick()
        node(R.string.history_title).assertIsDisplayed()
    }

    // Back from a settings group returns to the index, and Back from the index returns to the sign.
    private fun closeSettings() {
        icon(R.string.appearance_back).performClick()
        node(R.string.appearance_group_data).assertIsDisplayed()
        icon(R.string.appearance_back).performClick()
        waitForEditor()
    }

    private fun seed(backup: SignBackup) = await {
        store.ui.first { it.ready || it.error }
        // Typing, and recording it when the activity stops, can still be queued; restore after it lands.
        store.flushDraft()
        store.restoreBackup(backup, store.ui.value.revision)
    }

    private fun assertStored(expected: SignBackup) {
        assertTrue("The stored backup did not match the expected data", expected == await { store.exportBackup(true) })
    }

    private fun label(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun node(id: Int, vararg args: Any) = compose.onNodeWithText(label(id, *args))
    private fun icon(id: Int) = compose.onNodeWithContentDescription(label(id))
    private fun waitForEditor() = waitForOne(hasSetTextAction())
    private fun waitForText(text: String) = waitForOne(hasText(text))
    // While a new intent pauses and resumes the activity, the test briefly finds no compose hierarchy.
    private fun waitForOne(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
        try {
            compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun <T> await(action: suspend () -> T): T = runBlocking { withTimeout(15_000) { action() } }
}
