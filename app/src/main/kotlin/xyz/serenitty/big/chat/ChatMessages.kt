package xyz.serenitty.big.chat

import android.text.format.DateUtils
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.Gutter
import xyz.serenitty.big.appearance.MessageField
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.ChatMessage
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript

/** What a long-press on a bubble can do. */
internal class BubbleActions(
    val onShow: (Long) -> Unit,
    val onCopy: (String) -> Unit,
    val onChangeSpeaker: (Long) -> Unit,
    val onDelete: (Long) -> Unit,
    val onPin: (String) -> Unit,
)

@Composable
internal fun sideName(transcript: ChatTranscript, side: ChatSide) = transcript.names[side]
    ?: stringResource(if (side == ChatSide.A) R.string.chat_default_name_a else R.string.chat_default_name_b)

/** Black or white, whichever contrasts more with [background]; either way at least 4.5:1. */
internal fun readableOn(background: Color): Color {
    val light = background.luminance()
    return if ((1.05f) / (light + 0.05f) >= (light + 0.05f) / 0.05f) Color.White else Color.Black
}

@Composable
private fun bubbleColors(transcript: ChatTranscript, side: ChatSide): Pair<Color, Color> {
    val custom = transcript.colors[side]?.let(::Color)
    val scheme = MaterialTheme.colorScheme
    return when {
        custom != null -> custom to readableOn(custom)
        side == ChatSide.A -> scheme.primaryContainer to scheme.onPrimaryContainer
        else -> scheme.secondaryContainer to scheme.onSecondaryContainer
    }
}

/**
 * The transcript as [viewer] sees it: their messages on the right. Newest at the bottom; it follows new messages only
 * while it is scrolled to the bottom. Pinching anywhere on it zooms the whole chat.
 */
@Composable
internal fun ChatMessages(
    transcript: ChatTranscript,
    viewer: ChatSide,
    zoom: Float,
    showTimes: Boolean,
    motion: Boolean,
    actions: BubbleActions,
    onZoom: (Float) -> Unit,
    onZoomEnd: () -> Unit,
    list: LazyListState,
    modifier: Modifier = Modifier,
) {
    // What the list last showed, read before this layout: it may have left the screen and missed messages since.
    val (shown, atNewest) = remember(list) {
        Snapshot.withoutReadObservation { list.layoutInfo.totalItemsCount to !list.canScrollBackward }
    }
    // Reversed, so the newest message is item 0 and a shrinking window (the keyboard) keeps the bottom in place.
    LaunchedEffect(list) {
        var follow = atNewest
        var count = shown
        snapshotFlow { list.layoutInfo.totalItemsCount to list.canScrollBackward }.collect { (total, behind) ->
            // The first messages keep a restored position.
            if (total == count || count == 0) follow = !behind
            else if (follow && total > count) list.scrollToItem(0)
            count = total
        }
    }
    val zoomTo by rememberUpdatedState(onZoom)
    val zoomEnd by rememberUpdatedState(onZoomEnd)
    val messages = transcript.messages
    LazyColumn(
        modifier.pointerInput(Unit) {
            // Two fingers zoom; the first pass takes them before the list scrolls or a bubble is pressed.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var zoomed = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.none { it.pressed }) break
                    if (event.changes.count { it.pressed } > 1) {
                        val factor = event.calculateZoom()
                        if (factor != 1f) {
                            zoomTo(factor)
                            zoomed = true
                        }
                        event.changes.forEach { it.consume() }
                    }
                }
                if (zoomed) zoomEnd()
            }
        },
        state = list,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = Gutter, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(messages.asReversed(), key = { _, message -> message.id }) { reversed, message ->
            val index = messages.lastIndex - reversed
            val first = index == 0 || messages[index - 1].side != message.side
            Bubble(message, transcript, first, message.side == viewer, zoom, showTimes, motion, actions)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(
    message: ChatMessage,
    transcript: ChatTranscript,
    showName: Boolean,
    right: Boolean,
    zoom: Float,
    showTime: Boolean,
    motion: Boolean,
    actions: BubbleActions,
) {
    // A pass swaps sides; the bubbles slide across briefly unless motion is reduced.
    val bias by animateFloatAsState(if (right) 1f else -1f, if (motion) tween(250) else snap(), label = "side")
    val alignment = BiasAlignment(bias, 0f)
    val (background, content) = bubbleColors(transcript, message.side)
    val name = sideName(transcript, message.side)
    val context = LocalContext.current
    val style = MaterialTheme.typography.bodyLarge.typed().let { it.copy(fontSize = it.fontSize * zoom, lineHeight = it.lineHeight * zoom) }
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(top = if (showName) 8.dp else 0.dp), contentAlignment = alignment) {
        Column(Modifier.fillMaxWidth(0.85f), horizontalAlignment = BiasAlignment.Horizontal(bias)) {
            Box {
                Surface(
                    color = background,
                    contentColor = content,
                    // The corner nearest the speaker's edge stays tight, like a tail.
                    shape = RoundedCornerShape(
                        topStart = 20.dp, topEnd = 20.dp,
                        bottomEnd = if (right) 6.dp else 20.dp, bottomStart = if (right) 20.dp else 6.dp,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp).combinedClickable(
                        onClickLabel = stringResource(R.string.chat_bubble_show),
                        onLongClickLabel = stringResource(R.string.chat_bubble_actions),
                        onLongClick = { menu = true },
                        onClick = { actions.onShow(message.id) },
                    ).semantics(mergeDescendants = true) {},
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        if (showName) Text(name, style = MaterialTheme.typography.labelMedium.typed().copy(fontWeight = FontWeight.Medium))
                        Text(message.text, style = style)
                        if (showTime) {
                            // Formatted on every pass: the day, the time zone and the 12 or 24 hour setting can all change.
                            val flags = DateUtils.FORMAT_SHOW_TIME or
                                if (DateUtils.isToday(message.sentAtMillis)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
                            Text(DateUtils.formatDateTime(context, message.sentAtMillis, flags), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                DropdownMenu(menu, { menu = false }) {
                    listOf<Pair<Int, () -> Unit>>(
                        R.string.chat_copy to { actions.onCopy(message.text) },
                        R.string.chat_change_message_speaker to { actions.onChangeSpeaker(message.id) },
                        R.string.chat_delete_message to { actions.onDelete(message.id) },
                        R.string.chat_pin_quick_reply to { actions.onPin(message.text) },
                    ).forEach { (label, action) ->
                        DropdownMenuItem({ Text(stringResource(label)) }, onClick = { menu = false; action() })
                    }
                }
            }
        }
    }
}

/**
 * A message field where Enter sends and Shift+Enter starts a new line; the IME's action key sends too. [label] names
 * the field and is its placeholder; it defaults to "Message". [selection] restores where a recreated field's selection
 * was, and [onSelection] reports changes.
 */
@Composable
internal fun ChatComposer(
    draft: String,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    field: Modifier = Modifier,
    label: String? = null,
    selection: TextRange? = null,
    onSelection: (TextRange) -> Unit = {},
) {
    // The draft lives in the view model; selection and IME composition only here, dropped when the draft changes elsewhere.
    var edited by remember { mutableStateOf(TextFieldValue(draft, selection?.takeIf { it.max <= draft.length } ?: TextRange(draft.length))) }
    val value = if (edited.text == draft) edited else TextFieldValue(draft, TextRange(draft.length))
    // Report the rendered selection, not the collapsed range a departing field sends on focus loss.
    SideEffect {
        edited = value
        onSelection(value.selection)
    }
    val change = { next: TextFieldValue ->
        if (next.text != edited.text) onDraft(next.text)
        edited = next
    }
    val name = label ?: stringResource(R.string.chat_message)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        MessageField(
            value, change, name = name, placeholder = name,
            modifier = field.weight(1f).onPreviewKeyEvent { event ->
                if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) {
                    if (!event.isShiftPressed) {
                        if (enabled) onSend()
                    } else {
                        val at = value.selection
                        change(TextFieldValue(value.text.replaceRange(at.min, at.max, "\n"), TextRange(at.min + 1)))
                    }
                }
                true
            },
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (enabled) onSend() }),
        )
        FilledIconButton(onSend, Modifier.size(56.dp), enabled = enabled && draft.isNotBlank()) {
            Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.chat_send))
        }
    }
}

/** Shows who speaks next and switches it; TalkBack announces every change, including the turn after a send. */
@Composable
internal fun SpeakerControl(name: String, onChange: () -> Unit) {
    OutlinedButton(onChange, Modifier.heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Icon(Icons.Rounded.Person, null, Modifier.padding(end = ButtonDefaults.IconSpacing).size(ButtonDefaults.IconSize))
        Text(stringResource(R.string.chat_next_speaker, name))
    }
}

@Composable
internal fun PassButton(nextHolder: String, onPass: () -> Unit) {
    val description = stringResource(R.string.chat_pass_description, nextHolder)
    FilledTonalButton(onPass, Modifier.heightIn(min = 48.dp).semantics { contentDescription = description }) {
        Icon(Icons.Rounded.SwapHoriz, null, Modifier.padding(end = ButtonDefaults.IconSpacing).size(ButtonDefaults.IconSize))
        Text(stringResource(R.string.chat_pass))
    }
}

/**
 * One face-to-face pane, seen by [side]. Only the bottom pane has a real field; the far pane's composer is a button that
 * selects it and turns the screen toward that person.
 */
@Composable
internal fun FacePane(
    transcript: ChatTranscript,
    side: ChatSide,
    bottom: Boolean,
    selected: Boolean,
    session: ChatSession,
    motion: Boolean,
    actions: BubbleActions,
    focus: FocusRequester,
    list: LazyListState,
    onSelectFar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        ChatMessages(
            transcript, side, session.zoom, session.showTimes, motion, actions, session::zoomBy, session::commitZoom, list,
            Modifier.weight(1f).fillMaxWidth(),
        )
        val name = sideName(transcript, side)
        val typeAs = stringResource(R.string.chat_type_as, name)
        if (bottom) {
            // Only the far button requests a turn. Android can refocus this field while it rotates.
            SpeakerComposer(session, side, typeAs, Modifier.focusRequester(focus))
        } else {
            OutlinedButton(
                onSelectFar,
                Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp).heightIn(min = 56.dp).semantics { contentDescription = typeAs },
            ) {
                val draft = session.faceDrafts[side].orEmpty()
                when {
                    selected -> Text(stringResource(R.string.chat_turning), maxLines = 2)
                    draft.isNotBlank() -> Text(draft, maxLines = 2, style = LocalTextStyle.current.typed())
                    else -> Text(typeAs, maxLines = 2)
                }
            }
        }
    }
}

/**
 * The face-to-face composer of [side], labeled "Type as <name>" ([typeAs]). Built anew for each side, it starts with that
 * side's draft and its last selection, so turning the phone over keeps both.
 */
@Composable
internal fun SpeakerComposer(session: ChatSession, side: ChatSide, typeAs: String, modifier: Modifier = Modifier) = key(side) {
    ChatComposer(
        session.faceDrafts[side].orEmpty(), { session.faceDrafts = session.faceDrafts + (side to it) },
        { session.sendFace(side) }, enabled = !session.busy, modifier = Modifier.padding(horizontal = Gutter, vertical = 8.dp),
        field = modifier, label = typeAs,
        selection = session.faceSelections[side],
        onSelection = {
            if (session.turns.faceSelected == side && session.faceSelections[side] != it) {
                session.faceSelections = session.faceSelections + (side to it)
            }
        },
    )
}
