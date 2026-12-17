package xyz.serenitty.big.appearance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.Lettering
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.sign.FittedSign
import xyz.serenitty.big.sign.signPreviewEdge
import kotlin.math.roundToInt

/** [preview] is [settings] with the open color draft applied. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignAppearanceControls(
    settings: SignPreferences,
    preview: SignPreferences,
    onChange: (SignPreferences) -> Unit,
    onEditColor: (SignColor) -> Unit,
) {
    val sample = stringResource(R.string.appearance_sample)
    FittedSign(
        text = sample,
        presentation = false,
        modifier = Modifier.padding(start = Gutter, end = Gutter, top = 8.dp).fillMaxWidth().height(160.dp)
            .signPreviewEdge(MaterialTheme.shapes.extraLarge, Color(preview.paper)).semantics { contentDescription = sample },
        settings = preview,
    )
    ContrastWarning(preview, Modifier.padding(horizontal = Gutter * 2).padding(top = 8.dp))

    SettingsSectionHeader(R.string.appearance_colors)
    GroupCard {
        for (color in SignColor.entries) {
            val value = color.readFrom(settings)
            SettingsListItem(
                stringResource(color.label),
                Modifier.clickable(role = Role.Button) { onEditColor(color) },
                supporting = formatSignColorHex(value),
                leading = { ColorDot(value, 40.dp) },
            )
        }
        SettingsActionRow(Icons.Rounded.SwapVert, stringResource(R.string.appearance_swap), enabled = settings.ink != settings.paper) {
            onChange(settings.copy(ink = settings.paper, paper = settings.ink))
        }
    }

    SettingsSectionHeader(R.string.appearance_font)
    val face = signFontFace(settings.font)
    GroupCard(Modifier.selectableGroup()) {
        for (option in SignFontFace.entries) {
            val family = remember(option) { FontFamily(resolveSignTypeface(option.id)) }
            SettingsRadioRow(stringResource(option.label), option == face, { onChange(settings.copy(font = option.id)) }, fontFamily = family)
        }
    }
    if (settings.font != face.id) GroupNote(stringResource(R.string.appearance_font_unavailable))

    SettingsSectionHeader(R.string.appearance_lettering)
    GroupCard(Modifier.selectableGroup()) {
        for (lettering in Lettering.entries) {
            SettingsRadioRow(stringResource(lettering.label), settings.lettering == lettering, { onChange(settings.copy(lettering = lettering)) })
        }
    }

    SettingsResetRow(R.string.appearance_reset_sign) { onChange(settings.resetSignAppearance()) }
}

/** Swatches, then hue/saturation/brightness, then hex. [draft] is the sign with the last valid entry applied. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SignColorPicker(
    color: SignColor,
    hex: String,
    draft: SignPreferences,
    onHexChange: (String) -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var hexFocused by remember { mutableStateOf(false) }
    val entered = parseSignColorHex(hex)
    val shown = color.readFrom(draft)
    // Kept apart from the hex so hue and saturation survive dragging through black or gray.
    var hsv by rememberSaveable(color) { mutableStateOf(signColorHsv(shown)) }
    fun tune(index: Int, value: Float) {
        hsv = hsv.copyOf().also { it[index] = value }
        onHexChange(formatSignColorHex(signColorFromHsv(hsv)))
    }

    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((swatch, label) in signSwatches) {
                val selected = entered == swatch
                FilterChip(
                    selected = selected,
                    onClick = {
                        // A swatch replaces manual entry; release the field so the IME stops pinning it in view.
                        if (hexFocused) focusManager.clearFocus(force = true)
                        keyboard?.hide()
                        hsv = signColorHsv(swatch)
                        onHexChange(formatSignColorHex(swatch))
                    },
                    label = { Text(stringResource(label)) },
                    leadingIcon = { ColorDot(swatch, 20.dp) },
                    shape = CircleShape,
                    border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.onSecondaryContainer)
                    else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        // The page sample is behind the sheet, so show both draft colors together here.
        val sample = stringResource(R.string.appearance_sample)
        FittedSign(
            text = sample,
            presentation = false,
            modifier = Modifier.fillMaxWidth().height(96.dp).signPreviewEdge(MaterialTheme.shapes.large, Color(draft.paper))
                .semantics { contentDescription = sample },
            settings = draft,
        )
        Box(
            Modifier.fillMaxWidth().height(48.dp).background(Color(shown), MaterialTheme.shapes.medium)
                .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                .semantics { hideFromAccessibility() },
        )
        // The saturation and brightness tracks show what their range produces with the other two values held. The hue
        // track is always the full spectrum: held at the saturation of white or black it would be one flat color.
        val (hue, saturation, brightness) = hsv
        val hues = (0..360 step 60).map { Color.hsv(it.toFloat(), 1f, 1f) }
        LabeledSlider(R.string.appearance_hue, R.string.appearance_value_degrees, hue.roundToInt(), 360, true, {}, hues) {
            tune(0, it.toFloat())
        }
        val saturations = listOf(Color.hsv(hue, 0f, brightness), Color.hsv(hue, 1f, brightness))
        LabeledSlider(R.string.appearance_saturation, R.string.appearance_value_percent, (saturation * 100).roundToInt(), 100, true, {}, saturations) {
            tune(1, it / 100f)
        }
        val brightnesses = listOf(Color.hsv(hue, saturation, 0f), Color.hsv(hue, saturation, 1f))
        LabeledSlider(R.string.appearance_brightness, R.string.appearance_value_percent, (brightness * 100).roundToInt(), 100, true, {}, brightnesses) {
            tune(2, it / 100f)
        }
        OutlinedTextField(
            value = hex,
            onValueChange = { text ->
                val trimmed = text.take(8)
                onHexChange(trimmed)
                parseSignColorHex(trimmed)?.let { hsv = signColorHsv(it) }
            },
            modifier = Modifier.fillMaxWidth().onFocusChanged { hexFocused = it.isFocused },
            label = { Text(stringResource(R.string.appearance_color_hex, stringResource(color.label))) },
            singleLine = true,
            isError = entered == null,
            supportingText = { Text(stringResource(R.string.appearance_color_hint)) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (entered != null) onApply() }),
        )
        ContrastWarning(draft, Modifier)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.appearance_cancel))
            }
            Button(onClick = onApply, enabled = entered != null, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.appearance_color_apply))
            }
        }
    }
}

@Composable
private fun ContrastWarning(sign: SignPreferences, modifier: Modifier) {
    if (contrastRatio(Color(sign.ink), Color(sign.paper)) < 4.5f) {
        Text(
            stringResource(R.string.appearance_contrast_warning),
            modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ColorDot(color: Int, size: Dp) {
    Box(
        Modifier.size(size).background(Color(color), CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
    )
}

internal enum class SignColor(@StringRes val label: Int) {
    INK(R.string.appearance_ink), PAPER(R.string.appearance_paper);

    fun readFrom(settings: SignPreferences) = if (this == INK) settings.ink else settings.paper

    fun applyTo(settings: SignPreferences, argb: Int) = if (this == INK) settings.copy(ink = argb) else settings.copy(paper = argb)
}

private val signSwatches = listOf(
    0xFF000000.toInt() to R.string.appearance_swatch_black,
    0xFFFFFFFF.toInt() to R.string.appearance_swatch_white,
    0xFFFFB454.toInt() to R.string.appearance_swatch_amber,
    0xFF88C0D0.toInt() to R.string.appearance_swatch_frost,
    0xFFBD93F9.toInt() to R.string.appearance_swatch_violet,
)

internal val Lettering.label: Int
    get() = when (this) {
        Lettering.SOLID -> R.string.appearance_solid
        Lettering.ROUND_LED -> R.string.appearance_round_led
        Lettering.SQUARE_LED -> R.string.appearance_square_led
    }
