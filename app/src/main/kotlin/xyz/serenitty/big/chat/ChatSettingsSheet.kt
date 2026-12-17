@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package xyz.serenitty.big.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.ChatOptions
import xyz.serenitty.big.contract.ChatSide
import xyz.serenitty.big.contract.ChatTranscript

/** Bubble colors to choose from besides the theme's; none is a saturated red. */
private val bubbleSwatches = listOf(
    0xFF1E88E5.toInt() to R.string.chat_color_blue,
    0xFF2E7D32.toInt() to R.string.chat_color_green,
    0xFF00897B.toInt() to R.string.chat_color_teal,
    0xFF6A1B9A.toInt() to R.string.chat_color_purple,
    0xFFD81B60.toInt() to R.string.chat_color_pink,
    0xFFEF6C00.toInt() to R.string.chat_color_orange,
    0xFFFDD835.toInt() to R.string.chat_color_yellow,
    0xFF546E7A.toInt() to R.string.chat_color_gray,
)

/**
 * Per-chat settings. Names and the title are stored when the sheet closes; everything else at once. Saved-only rows
 * (title, relock, passphrase, export, delete) appear once the chat is saved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatSettingsSheet(
    session: ChatSession,
    transcript: ChatTranscript,
    onDismiss: () -> Unit,
    onAddPassphrase: () -> Unit,
    onClearPassphrase: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val chat = session.open
    var title by remember { mutableStateOf(transcript.title) }
    var names by remember { mutableStateOf(transcript.names) }
    ModalBottomSheet(
        onDismissRequest = {
            if (title != transcript.title || names != transcript.names) session.rename(title, names)
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.chat_settings), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (chat != null) {
                OutlinedTextField(
                    title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.chat_title_label)) },
                    singleLine = true, isError = title.isBlank(), textStyle = LocalTextStyle.current.typed(),
                )
            }
            for (side in ChatSide.entries) {
                val default = stringResource(if (side == ChatSide.A) R.string.chat_default_name_a else R.string.chat_default_name_b)
                SheetHeading(stringResource(if (side == ChatSide.A) R.string.chat_person_a else R.string.chat_person_b, sideName(transcript, side)))
                OutlinedTextField(
                    names[side].orEmpty(), { names = names + (side to it) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.chat_name)) }, placeholder = { Text(default) }, singleLine = true,
                    textStyle = LocalTextStyle.current.typed(),
                )
                Swatches(transcript.colors[side]) { session.setColor(side, it) }
            }
            SheetSeam()
            SettingSwitch(stringResource(R.string.chat_alternate), session.turns.autoAlternate, session::setAutoAlternate)
            SettingSwitch(stringResource(R.string.chat_show_times), session.showTimes) { session.showTimes = it }
            SettingSwitch(stringResource(R.string.chat_block_screenshots), session.secure, session::setBlockScreenshots)
            SheetHint(stringResource(R.string.chat_block_screenshots_hint))
            if (chat == null) return@Column
            SheetSeam()
            SheetHeading(stringResource(R.string.chat_relock))
            for ((relock, label) in listOf(
                ChatOptions.Relock.IMMEDIATE to R.string.chat_relock_immediate,
                ChatOptions.Relock.ONE_MINUTE to R.string.chat_relock_one_minute,
                ChatOptions.Relock.FIVE_MINUTES to R.string.chat_relock_five_minutes,
            )) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(chat.options.relock == relock, role = Role.RadioButton) { session.setRelock(relock) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(chat.options.relock == relock, null)
                    Text(stringResource(label), Modifier.padding(start = 12.dp))
                }
            }
            SheetSeam()
            SheetHint(stringResource(R.string.chat_passphrase_hint))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onAddPassphrase, Modifier.heightIn(min = 48.dp), enabled = !session.busy) {
                    Text(stringResource(if (chat.hasPassphrase) R.string.chat_passphrase_change else R.string.chat_passphrase_add))
                }
                if (chat.hasPassphrase) OutlinedButton(onClearPassphrase, Modifier.heightIn(min = 48.dp), enabled = !session.busy) {
                    Text(stringResource(R.string.chat_passphrase_clear))
                }
            }
            if (chat.hasPassphrase) {
                SheetHint(stringResource(R.string.chat_export_hint))
                OutlinedButton(onExport, Modifier.heightIn(min = 48.dp), enabled = !session.busy) { Text(stringResource(R.string.chat_export)) }
            }
            SheetSeam()
            TextButton(
                onDelete, Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Icon(Icons.Rounded.Delete, null, Modifier.padding(end = ButtonDefaults.IconSpacing).size(ButtonDefaults.IconSize))
                Text(stringResource(R.string.chat_delete))
            }
        }
    }
}

@Composable
private fun SheetHeading(text: String) {
    Text(
        text, Modifier.padding(top = 8.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun SheetHint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** A quiet line between two parts of the sheet. */
@Composable
private fun SheetSeam() {
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, null)
    }
}

@Composable
private fun Swatches(selected: Int?, onSelect: (Int?) -> Unit) {
    // Each 36 dp swatch sits in a 48 dp target; the shift lines the first swatch up with the field above it.
    Row(Modifier.offset(x = (-6).dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Swatch(null, stringResource(R.string.chat_color_default), MaterialTheme.colorScheme.surfaceVariant, selected == null, onSelect)
        for ((color, name) in bubbleSwatches) Swatch(color, stringResource(name), Color(color), selected == color, onSelect)
    }
}

@Composable
private fun Swatch(color: Int?, name: String, fill: Color, selected: Boolean, onSelect: (Int?) -> Unit) {
    Box(
        Modifier.size(48.dp).selectable(selected, role = Role.RadioButton) { onSelect(color) }.semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(36.dp).background(fill, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Rounded.Check, null, tint = readableOn(fill))
        }
    }
}
