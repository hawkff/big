package xyz.serenitty.big.chat

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.waterfall
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.EmptyState
import xyz.serenitty.big.appearance.Gutter
import xyz.serenitty.big.appearance.IconDisc
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.ChatAuthenticator
import xyz.serenitty.big.contract.ChatTranscript
import xyz.serenitty.big.contract.ChatVault
import xyz.serenitty.big.contract.ChatVaultException
import xyz.serenitty.big.contract.ChatVaultException.Reason
import xyz.serenitty.big.contract.ChatWindow
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.contract.isWellFormedUtf16
import xyz.serenitty.big.presentation.SignPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** How long face-to-face waits for the screen to turn before it passes the phone instead. */
internal const val FACE_TURN_TIMEOUT_MILLIS = 2_000L

/**
 * One chat: unsaved when [id] is null, otherwise a saved chat that opens locked. Its view model is scoped to this
 * route and never writes to saved state. After saving, report the new ID through [onSaved]; the shell then passes it
 * as [id] while the view model stays. [window] belongs to this route entry and keeps its settings across recreation.
 * [authenticator] builds the device prompt around this chat's passphrase dialog. [onPin] copies a message into the
 * sign pins, labeled "Pin as quick reply (copies to your signs)". [onChangePreferences] stores what the full-screen
 * sign changes, such as the flash notice having been seen. With [importFrom], a document picked before, the route first
 * imports that portable chat file and then shows the new chat locked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatRoute(
    id: Long?,
    vault: ChatVault,
    window: ChatWindow,
    authenticator: (passphrase: suspend () -> CharArray) -> ChatAuthenticator,
    settings: SignPreferences,
    onSaved: (Long) -> Unit,
    onChangePreferences: (SignPreferences) -> Unit,
    onPin: suspend (String) -> Unit,
    onBack: () -> Unit,
    importFrom: Uri? = null,
) {
    val session = viewModel { ChatSession(id, vault, window, importFrom) }
    val summaries by vault.summaries.collectAsState()
    val saved by rememberUpdatedState(onSaved)
    LaunchedEffect(window) { session.attach(window) }
    val auth = { authenticator(session::askPassphrase) }
    LaunchedEffect(session) { session.startImport(auth()) }
    // A revoked session hides the transcript in the same frame, before the view model hears about it.
    val transcript = session.transcript(summaries)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) session.export(uri, auth())
    }
    val exportName = stringResource(R.string.chat_export_file)
    PassphraseDialog(session)

    val signText = session.signMessageId?.let { shown -> transcript?.messages?.find { it.id == shown }?.text }
    if (signText != null) {
        ChatSign(signText, settings, onChangePreferences) { session.signMessageId = null }
        return
    }

    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    // Collected rather than keyed on the value, so clearing it does not cancel the snackbar it shows.
    LaunchedEffect(session) {
        snapshotFlow { session.notice }.filterNotNull().collect { notice ->
            session.notice = null
            snackbar.showSnackbar(resources.getString(notice))
        }
    }
    LaunchedEffect(session) {
        // A newer delete replaces the snackbar of the previous one, and clearing it, as a relock does, dismisses it.
        snapshotFlow { session.deletedMessage }.collectLatest { removed ->
            if (removed == null) return@collectLatest
            val result = snackbar.showSnackbar(
                resources.getString(R.string.chat_message_deleted), resources.getString(R.string.chat_undo), duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) session.undoDelete(removed)
            else if (session.deletedMessage === removed) session.deletedMessage = null
        }
    }
    val unlocked = transcript != null
    LaunchedEffect(session, unlocked) {
        // The lock screen shows failures in place.
        if (unlocked) snapshotFlow { session.failure }.filterNotNull().collect { reason ->
            session.failure = null
            reasonMessage(reason)?.let { snackbar.showSnackbar(resources.getString(it)) }
        }
    }
    var settingsOpen by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // The open session the Add passphrase dialog belongs to; a relock or another window's unlock ends it.
    var passphraseFor by remember { mutableStateOf<Long?>(null) }
    var deleting by remember { mutableStateOf(false) }
    // A relock closes the dialogs of the session that was open, so they do not reopen after the next unlock.
    LaunchedEffect(unlocked) {
        if (!unlocked) {
            settingsOpen = false
            passphraseFor = null
        }
    }
    val motion = rememberMotion()
    val rotation = displayRotation()

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    val title = transcript?.title?.ifEmpty { null }
                    // A saved chat's title is text a person typed.
                    if (title != null) Text(title, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.typed().copy(fontWeight = FontWeight.Medium))
                    else Text(stringResource(R.string.chat_title), Modifier.semantics { heading() }, maxLines = 1)
                },
                navigationIcon = {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.chat_back)) }
                },
                actions = {
                    if (transcript != null) {
                        if (session.savedId == null && transcript.messages.isNotEmpty()) {
                            TextButton({ saving = true }, Modifier.heightIn(min = 48.dp), enabled = !session.busy) {
                                Text(stringResource(R.string.chat_save))
                            }
                        }
                        IconToggleButton(session.turns.faceSelected != null, { session.setFaceToFace(it, rotation) }) {
                            Icon(Icons.Rounded.Splitscreen, stringResource(R.string.chat_face_to_face))
                        }
                        IconButton({ settingsOpen = true }) { Icon(Icons.Rounded.Tune, stringResource(R.string.chat_settings)) }
                    }
                },
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
            when {
                session.importing -> ImportingChat(session) { session.importChat(auth()) }
                transcript == null -> LockedChat(session, onUnlock = { session.unlock(auth()) }, onDelete = { deleting = true })
                session.turns.faceSelected != null -> FaceToFace(session, transcript, rotation, motion, bubbleActions(session, onPin))
                else -> {
                    val actions = bubbleActions(session, onPin)
                    val composerFocus = remember { FocusRequester() }
                    val keyboard = LocalSoftwareKeyboardController.current
                    // A new chat has nothing to read yet, so the cursor starts in the message, as it does in the sign editor.
                    LaunchedEffect(Unit) {
                        if (transcript.messages.isEmpty()) {
                            composerFocus.requestFocus()
                            keyboard?.show()
                        }
                    }
                    if (transcript.messages.isEmpty()) {
                        // Scrolls, because an open keyboard can leave less room than the explanation needs.
                        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                            EmptyState(Icons.Rounded.Forum, stringResource(R.string.chat_empty), title = stringResource(R.string.chat_empty_title))
                        }
                    } else ChatMessages(
                        transcript, session.turns.viewer, session.zoom, session.showTimes, motion, actions,
                        session::zoomBy, session::commitZoom, Modifier.weight(1f).fillMaxWidth(),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Gutter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SpeakerControl(sideName(transcript, session.turns.speaker)) { session.setSpeaker(session.turns.speaker.other) }
                        PassButton(sideName(transcript, session.turns.viewer.other), session::pass)
                    }
                    ChatComposer(
                        session.draft, { session.draft = it }, session::send,
                        enabled = !(session.busy && session.savedId == null),
                        modifier = Modifier.padding(start = Gutter, end = Gutter, top = 8.dp, bottom = 12.dp),
                        field = Modifier.focusRequester(composerFocus),
                    )
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (settingsOpen && transcript != null) {
        ChatSettingsSheet(
            session, transcript, onDismiss = { settingsOpen = false },
            onAddPassphrase = { passphraseFor = session.open?.session },
            onClearPassphrase = { session.open?.let { session.clearPassphrase(it.session, auth()) } },
            onExport = { export.launch(exportName) },
            onDelete = { deleting = true },
        )
    }
    if (saving) SaveDialog(onDismiss = { saving = false }) { title ->
        saving = false
        session.save(title, auth()) { saved(it) }
    }
    val passphraseSession = passphraseFor?.takeIf { transcript != null && it == session.open?.session }
    if (passphraseSession != null) NewPassphraseDialog(onDismiss = { passphraseFor = null }) { passphrase ->
        passphraseFor = null
        session.setPassphrase(passphraseSession, passphrase, auth())
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.chat_delete_title)) },
            text = { Text(stringResource(R.string.chat_delete_text)) },
            confirmButton = {
                TextButton({
                    deleting = false
                    settingsOpen = false
                    session.delete(onBack)
                }) { Text(stringResource(R.string.chat_delete)) }
            },
            dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
}

@Composable
private fun bubbleActions(session: ChatSession, onPin: suspend (String) -> Unit): BubbleActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(session, onPin) {
        BubbleActions(
            onShow = { session.signMessageId = it },
            onCopy = { text ->
                val clip = ClipData.newPlainText(null, text)
                // Keeps chat text out of the clipboard preview and keyboard suggestions; earlier releases pass it to
                // clipboard apps, which may honor it. The key is a constant, so it is safe before Android 13.
                @SuppressLint("InlinedApi")
                val sensitive = ClipDescription.EXTRA_IS_SENSITIVE
                clip.description.extras = PersistableBundle().apply { putBoolean(sensitive, true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            },
            onChangeSpeaker = session::changeSpeaker,
            onDelete = session::deleteMessage,
            onPin = { text ->
                scope.launch {
                    session.notice = try {
                        onPin(text)
                        R.string.chat_pinned
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        R.string.chat_pin_failed
                    }
                }
            },
        )
    }
}

private fun reasonMessage(reason: Reason): Int? = when (reason) {
    Reason.CANCELLED -> null
    Reason.NO_SECURE_LOCK -> R.string.chat_error_no_secure_lock
    Reason.KEY_INVALIDATED -> R.string.chat_error_key_invalidated
    Reason.WRONG_PASSPHRASE -> R.string.chat_error_wrong_passphrase
    Reason.CORRUPT -> R.string.chat_error_corrupt
    Reason.TOO_LARGE -> R.string.chat_error_too_large
    Reason.LOCKED -> R.string.chat_error_locked
    Reason.NOT_FOUND -> R.string.chat_error_not_found
    Reason.NOT_EXPORTABLE -> R.string.chat_error_not_exportable
    Reason.IO -> R.string.chat_error_io
}

@Composable
private fun LockedChat(session: ChatSession, onUnlock: () -> Unit, onDelete: () -> Unit) {
    val failure = session.failure
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        IconDisc(Icons.Rounded.Lock, large = true)
        Text(stringResource(R.string.chat_locked), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        failure?.let(::reasonMessage)?.let {
            Text(
                stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center,
            )
        }
        when (failure) {
            // Gone for good on this device: offer only Delete, never a silent reset.
            Reason.KEY_INVALIDATED, Reason.CORRUPT -> OutlinedButton(onDelete, Modifier.heightIn(min = 48.dp), enabled = !session.busy) {
                Text(stringResource(R.string.chat_delete))
            }
            Reason.NOT_FOUND -> Unit
            else -> Button(onUnlock, Modifier.heightIn(min = 48.dp), enabled = !session.busy) { Text(stringResource(R.string.chat_unlock)) }
        }
    }
}

private fun importMessage(reason: Reason): Int? = when (reason) {
    Reason.CORRUPT -> R.string.chat_import_error_corrupt
    Reason.TOO_LARGE -> R.string.chat_import_error_too_large
    Reason.NOT_FOUND, Reason.IO -> R.string.chat_import_error_io
    Reason.NO_SECURE_LOCK -> R.string.chat_import_error_no_secure_lock
    else -> reasonMessage(reason)
}

/** The picked file being imported; a wrong passphrase, a dismissed prompt or a read error can be retried. */
@Composable
private fun ImportingChat(session: ChatSession, onRetry: () -> Unit) {
    val failure = session.failure
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        IconDisc(Icons.Rounded.FileOpen, large = true)
        Text(stringResource(R.string.chat_importing), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        failure?.let(::importMessage)?.let {
            Text(
                stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center,
            )
        }
        // The same file stays damaged or too large; the user picks another from the library.
        if (failure != null && !session.busy && failure != Reason.CORRUPT && failure != Reason.TOO_LARGE) {
            Button(onRetry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.chat_try_again)) }
        }
    }
}

@Composable
private fun FaceToFace(session: ChatSession, transcript: ChatTranscript, rotation: Int, motion: Boolean, actions: BubbleActions) {
    val selected = checkNotNull(session.turns.faceSelected)
    val bottom = session.bottomFaceSide(rotation)
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var turning by remember { mutableStateOf(false) }
    // Panes swap only once the display has really turned; otherwise the far person takes the phone instead.
    LaunchedEffect(selected, bottom == selected) {
        if (bottom == selected) {
            if (turning) focus.requestFocus()
            turning = false
        } else {
            delay(FACE_TURN_TIMEOUT_MILLIS)
            turning = false
            session.faceTurnRefused()
        }
    }
    Column(Modifier.fillMaxSize()) {
        FacePane(
            transcript, bottom.other, bottom = false, selected = selected == bottom.other, session, motion, actions, focus,
            onSelectFar = {
                focusManager.clearFocus()
                turning = true
                session.selectFace(bottom.other)
            },
            modifier = Modifier.weight(1f).rotate(180f),
        )
        HorizontalDivider()
        FacePane(
            transcript, bottom, bottom = true, selected = selected == bottom, session, motion, actions, focus, onSelectFar = {},
            modifier = Modifier.weight(1f),
        )
    }
}

/** A message full screen as a sign, with the presentation's mirror and flash; Back or a tap returns to the chat. */
@Composable
private fun ChatSign(text: String, settings: SignPreferences, onChange: (SignPreferences) -> Unit, onExit: () -> Unit) {
    BackHandler(onBack = onExit)
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { focusManager.clearFocus(force = true) }
    HiddenSystemBars()
    Box(Modifier.fillMaxSize().background(Color(settings.paper))) {
        SignPresentation(
            text, settings, deck = null, onExit = onExit, onChange = onChange,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.waterfall)),
        )
    }
}

@Composable
private fun HiddenSystemBars() {
    val view = LocalView.current
    val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()?.window ?: return
    DisposableEffect(view, window) {
        val controller = WindowCompat.getInsetsController(window, view)
        val behavior = controller.systemBarsBehavior
        val bars = WindowInsetsCompat.Type.systemBars()
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        onDispose {
            controller.show(bars)
            controller.systemBarsBehavior = behavior
        }
    }
}

@Composable
private fun SaveDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var title by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_save_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.chat_save_explanation))
                val storable = title.isWellFormedUtf16()
                OutlinedTextField(
                    title, { title = it }, label = { Text(stringResource(R.string.chat_title_label)) }, singleLine = true,
                    textStyle = LocalTextStyle.current.typed(), isError = !storable,
                    supportingText = if (storable) null else { { Text(stringResource(R.string.chat_title_unstorable)) } },
                )
            }
        },
        confirmButton = {
            TextButton({ onSave(title) }, enabled = title.isNotBlank() && title.isWellFormedUtf16()) {
                Text(stringResource(R.string.chat_save_confirm))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

/** Answers the vault's passphrase question; dismissing it cancels the operation. */
@Composable
private fun PassphraseDialog(session: ChatSession) {
    val request = session.passphraseRequest ?: return
    var passphrase by remember(request) { mutableStateOf("") }
    val cancel = { request.completeExceptionally(ChatVaultException(Reason.CANCELLED)); Unit }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.chat_passphrase_enter)) },
        text = { PassphraseField(passphrase, R.string.chat_passphrase) { passphrase = it } },
        confirmButton = {
            TextButton({ request.complete(passphrase.toCharArray()) }, enabled = passphrase.isNotEmpty()) {
                Text(stringResource(R.string.chat_ok))
            }
        },
        dismissButton = { TextButton(cancel) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

@Composable
private fun NewPassphraseDialog(onDismiss: () -> Unit, onSet: (CharArray) -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_passphrase_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.chat_passphrase_hint))
                PassphraseField(passphrase, R.string.chat_passphrase) { passphrase = it }
                PassphraseField(repeated, R.string.chat_passphrase_repeat) { repeated = it }
                if (repeated.isNotEmpty() && !samePassphrase(repeated, passphrase)) {
                    Text(stringResource(R.string.chat_passphrase_mismatch), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton({ onSet(passphrase.toCharArray()) }, enabled = passphrase.isNotEmpty() && samePassphrase(passphrase, repeated)) {
                Text(stringResource(R.string.chat_passphrase_confirm))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

@Composable
private fun PassphraseField(value: String, label: Int, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, label = { Text(stringResource(label)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

/** False under reduced motion (animator duration scale 0), read when the chat opens. */
@Composable
private fun rememberMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
}

/** The display's Surface rotation, updated when it turns; a half turn changes no configuration, so listen directly. */
@Composable
private fun displayRotation(): Int {
    val view = LocalView.current
    val displays = LocalContext.current.getSystemService(DisplayManager::class.java)
    var rotation by remember { mutableIntStateOf(view.display?.rotation ?: Surface.ROTATION_0) }
    DisposableEffect(view, displays) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                view.display?.takeIf { it.displayId == displayId }?.let { rotation = it.rotation }
            }
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        view.display?.let { rotation = it.rotation }
        onDispose { displays.unregisterDisplayListener(listener) }
    }
    return rotation
}
