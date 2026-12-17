package xyz.serenitty.big.sign

import android.app.Activity
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.waterfall
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.MessageField
import xyz.serenitty.big.appearance.tonal
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.glass.GlassScaffold
import xyz.serenitty.big.presentation.SignPresentation
import xyz.serenitty.big.state.RecentItem
import kotlinx.coroutines.flow.first

/**
 * Presents at mount when [initialDisplay] is set, or after Show; the shell alone decides when a selection
 * presents, by mounting a new screen. [onExitDisplay] runs whenever the user leaves the presentation.
 */
@Composable
fun SignScreen(
    text: String,
    recents: List<RecentItem>,
    onEdit: (String) -> Unit,
    onShow: () -> Unit,
    onSelectRecent: (Long) -> Unit,
    allowSubmit: Boolean = true,
    onFinishEditing: () -> Unit = {},
    selectingRecent: Boolean = false,
    settings: SignPreferences = SignPreferences(),
    onOpenSettings: (() -> Unit)? = null,
    onOpenHistory: () -> Unit = {},
    deck: SignDeck? = null,
    onDeckClosed: () -> Unit = {},
    initialDisplay: Boolean = false,
    quickReplies: List<RecentItem> = emptyList(),
    onQuickReply: (id: Long, show: Boolean) -> Unit = { _, _ -> },
    onChangePreferences: (SignPreferences) -> Unit = {},
    onExitDisplay: () -> Unit = {},
) {
    var displaying by rememberSaveable(deck) { mutableStateOf(initialDisplay || deck != null) }
    val showDisplay = !selectingRecent && displaying
    val exitDisplay = {
        displaying = false
        onExitDisplay()
        if (deck != null) onDeckClosed()
    }
    BackHandler(enabled = showDisplay, onBack = exitDisplay)

    Surface(Modifier.fillMaxSize(), color = if (showDisplay) Color(settings.paper) else MaterialTheme.colorScheme.background) {
        if (selectingRecent) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text(
                        stringResource(R.string.sign_recent_loading),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        } else if (showDisplay) {
            val focusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(Unit) {
                focusManager.clearFocus(force = true)
                keyboard?.hide()
            }
            KeepSignAwake()
            ImmersiveSignBars()
            val safeInsets = WindowInsets.displayCutout.union(WindowInsets.waterfall).union(WindowInsets.captionBar)
            key(deck, text.takeIf { deck == null }) {
                SignPresentation(
                    text = text,
                    settings = settings,
                    deck = deck,
                    onExit = exitDisplay,
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(safeInsets).imePadding(),
                    quickReplies = quickReplies,
                    onQuickReply = { onQuickReply(it, true) },
                    onChange = onChangePreferences,
                )
            }
        } else {
            Box(Modifier.fillMaxSize().imePadding()) {
                SignEditor(
                    text = text,
                    onEdit = onEdit,
                    allowSubmit = allowSubmit,
                    onFinishEditing = onFinishEditing,
                    settings = settings,
                    onOpenSettings = onOpenSettings,
                    onOpenHistory = onOpenHistory,
                    quickReplies = quickReplies,
                    onQuickReply = onQuickReply,
                    onShow = {
                        displaying = true
                        onShow()
                    },
                )
            }
        }
    }
}

@Composable
private fun SignEditor(
    text: String,
    onEdit: (String) -> Unit,
    onShow: () -> Unit,
    allowSubmit: Boolean,
    onFinishEditing: () -> Unit,
    settings: SignPreferences,
    onOpenSettings: (() -> Unit)?,
    onOpenHistory: () -> Unit,
    quickReplies: List<RecentItem>,
    onQuickReply: (id: Long, show: Boolean) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val hasText = remember(text) { text.isNotBlank() }
    val canShow = allowSubmit && hasText
    fun leave(open: () -> Unit) {
        keyboard?.hide()
        onFinishEditing()
        open()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // A landscape keyboard can leave little room above it; keep the field to one line so the sign stays visible.
        val compact = maxHeight < 360.dp
        GlassScaffold(
            settings = settings,
            toolbar = {
                SignInput(
                    text, onEdit, canShow, onShow, compact,
                    onOpenSettings = onOpenSettings?.let { open -> { leave(open) } },
                    onOpenHistory = { leave(onOpenHistory) },
                )
            },
        ) { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                // Replies would squeeze a short sign out of reach; the sign keeps the space instead.
                val showReplies = quickReplies.isNotEmpty() && maxHeight >= 160.dp
                Column(Modifier.fillMaxSize()) {
                    SignPreview(text, settings, canShow, onShow, Modifier.weight(1f).fillMaxWidth().padding(8.dp))
                    if (showReplies) {
                        QuickReplies(quickReplies, allowSubmit) { id, show ->
                            // Record the current draft before a reply replaces or covers it.
                            onFinishEditing()
                            onQuickReply(id, show)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignPreview(
    text: String,
    settings: SignPreferences,
    canShow: Boolean,
    onShow: () -> Unit,
    modifier: Modifier,
) {
    val showFullScreen = stringResource(R.string.sign_show_full_screen)
    // One button for TalkBack; the Show chip below the fitted text only labels it.
    BoxWithConstraints(
        modifier.signPreviewEdge(MaterialTheme.shapes.extraLarge, Color(settings.paper)).background(Color(settings.paper))
            .clickable(enabled = canShow, role = Role.Button, onClick = onShow)
            .semantics { contentDescription = showFullScreen },
    ) {
        // A short window keeps its height for the sign; the whole preview still shows it when tapped.
        val roomForChip = maxHeight >= 120.dp
        Column(Modifier.fillMaxSize()) {
            FittedSign(text = text, presentation = false, modifier = Modifier.weight(1f).fillMaxWidth(), settings = settings)
            if (roomForChip) {
                // Theme colors, not the sign's, so that a low-contrast custom sign cannot hide the chip.
                val content = MaterialTheme.colorScheme.onPrimary
                Row(
                    Modifier.align(Alignment.End).padding(end = 12.dp, bottom = 12.dp).heightIn(min = 48.dp)
                        .alpha(if (canShow) 1f else 0.38f).background(MaterialTheme.colorScheme.primary, CircleShape)
                        .padding(start = 16.dp, end = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Fullscreen, contentDescription = null, Modifier.size(20.dp), tint = content)
                    Text(stringResource(R.string.sign_show), color = content, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun QuickReplies(replies: List<RecentItem>, enabled: Boolean, onQuickReply: (id: Long, show: Boolean) -> Unit) {
    val use = stringResource(R.string.sign_quick_reply_use)
    val showNow = stringResource(R.string.sign_quick_reply_show)
    val chip = Modifier.clip(CircleShape).tonal(CircleShape)
    LazyRow(
        // As far from the keyboard as from the sign, and in line with the sign's edge.
        modifier = Modifier.padding(bottom = 8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(replies, key = { it.id }) { reply ->
            Text(
                reply.preview,
                modifier = Modifier.minimumInteractiveComponentSize().alpha(if (enabled) 1f else 0.38f)
                    .widthIn(max = 240.dp).then(chip)
                    .combinedClickable(
                        enabled = enabled,
                        onClickLabel = use,
                        role = Role.Button,
                        onLongClickLabel = showNow,
                        onLongClick = { onQuickReply(reply.id, true) },
                        onClick = { onQuickReply(reply.id, false) },
                    )
                    .semantics {
                        if (enabled) customActions = listOf(CustomAccessibilityAction(showNow) { onQuickReply(reply.id, true); true })
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium.typed(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SignInput(
    text: String,
    onEdit: (String) -> Unit,
    canShow: Boolean,
    onShow: () -> Unit,
    compact: Boolean,
    onOpenSettings: (() -> Unit)?,
    onOpenHistory: () -> Unit,
) {
    var field by rememberSaveable(stateSaver = listSaver(
        save = { listOf(it.start, it.start + it.value.text.length, it.value.selection.start, it.value.selection.end) },
        restore = { (start, end, selectionStart, selectionEnd) ->
            if (start <= end && end <= text.length && text.signBoundary(start) == start && text.signBoundary(end) == end) {
                val visible = text.substring(start, end)
                SignDraftField(text, start, TextFieldValue(visible, TextRange(
                    selectionStart.coerceIn(0, visible.length),
                    selectionEnd.coerceIn(0, visible.length),
                )))
            } else signDraftField(text)
        },
    )) { mutableStateOf(signDraftField(text)) }
    val synced = field.sync(text)
    SideEffect { field = synced }
    val section = synced.section
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val update: (SignDraftField) -> Unit = { next ->
        val previous = field.sync(text)
        field = next
        if (next.draft != previous.draft) onEdit(next.draft)
    }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(focusRequester, windowInfo) {
        snapshotFlow { windowInfo.isWindowFocused }.first { it }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onOpenSettings != null) {
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.sign_settings))
            }
        }
        MessageField(
            value = synced.value,
            onValueChange = { update(synced.edit(it, latest = field)) },
            name = stringResource(R.string.sign_message),
            placeholder = stringResource(R.string.sign_placeholder),
            modifier = Modifier.weight(1f).focusRequester(focusRequester).onPreviewKeyEvent { event ->
                if (event.isCtrlPressed && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                    if (event.type == KeyEventType.KeyDown && canShow) onShow()
                    true
                } else false
            },
            trailingIcon = if (synced.draft.isEmpty()) null else {
                {
                    IconButton(onClick = {
                        update(field.sync(text).clear())
                        focusRequester.requestFocus()
                        keyboard?.show()
                    }) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.sign_clear))
                    }
                }
            },
            maxLines = if (compact) 1 else 3,
        )
        if (section.count > 1) {
            Box {
                var open by remember { mutableStateOf(false) }
                IconButton(onClick = { open = true }) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.sign_section_position, section.index + 1, section.count),
                    )
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for ((target, label, icon) in listOf(
                        Triple(section.index - 1, R.string.sign_previous_section, Icons.Rounded.KeyboardArrowUp),
                        Triple(section.index + 1, R.string.sign_next_section, Icons.Rounded.KeyboardArrowDown),
                    )) {
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            onClick = {
                                open = false
                                field = field.sync(text).showSection(target)
                                focusRequester.requestFocus()
                            },
                            leadingIcon = { Icon(icon, contentDescription = null) },
                            enabled = target in 0 until section.count,
                        )
                    }
                }
            }
        }
        IconButton(onClick = onOpenHistory) {
            Icon(Icons.Rounded.History, contentDescription = stringResource(R.string.sign_history))
        }
    }
}

@Composable
private fun ImmersiveSignBars() {
    val view = LocalView.current
    val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()?.window ?: return
    DisposableEffect(view, window) {
        val controller = WindowCompat.getInsetsController(window, view)
        val behavior = controller.systemBarsBehavior
        val lightStatus = controller.isAppearanceLightStatusBars
        val lightNavigation = controller.isAppearanceLightNavigationBars
        val bars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.hide(bars)
        onDispose {
            controller.show(bars)
            controller.systemBarsBehavior = behavior
            controller.isAppearanceLightStatusBars = lightStatus
            controller.isAppearanceLightNavigationBars = lightNavigation
        }
    }
}

@Composable
private fun KeepSignAwake() {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, lifecycle) {
        val previous = view.keepScreenOn
        val observer = LifecycleEventObserver { _, _ ->
            view.keepScreenOn = previous || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            view.keepScreenOn = previous
        }
    }
}
