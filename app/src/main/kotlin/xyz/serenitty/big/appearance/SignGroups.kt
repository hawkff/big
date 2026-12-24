package xyz.serenitty.big.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Side margin of a screen and inner margin of a group; row text lines up at twice this. */
internal val Gutter = 16.dp

/** The color groups sit on. Pure black pins it to the page color, so the seams alone separate rows there. */
@Composable
internal fun groupColor(): Color = MaterialTheme.colorScheme.surfaceContainerLow

@Composable
private fun seamColor(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)

private fun DrawScope.drawSeam(color: Color, y: Float) {
    val inset = Gutter.toPx()
    drawLine(color, Offset(inset, y), Offset(size.width - inset, y), 1.dp.toPx())
}

/** Rows that belong together on one rounded panel, with a hairline between every two of them. */
@Composable
internal fun GroupCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val seam = seamColor()
    // Written while placing and read while drawing, which always follows.
    val seams = remember { mutableListOf<Int>() }
    Surface(modifier.padding(horizontal = Gutter).fillMaxWidth(), shape = MaterialTheme.shapes.large, color = groupColor()) {
        Layout(
            content,
            Modifier.drawWithContent {
                drawContent()
                for (y in seams) drawSeam(seam, y.toFloat())
            },
        ) { measurables, constraints ->
            val rows = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
            val height = rows.sumOf { it.height }.coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(constraints.maxWidth, height) {
                seams.clear()
                var y = 0
                for (row in rows) {
                    if (row.height > 0 && y > 0) seams += y
                    row.place(0, y)
                    y += row.height
                }
            }
        }
    }
}

/**
 * One row of a group in a lazy list, where rows cannot share a parent: the first and last rows round their outer
 * corners and every row but the first draws the seam above it. Give the row content [groupColor] as its container.
 */
@Composable
internal fun groupRow(index: Int, count: Int): Modifier {
    val seam = seamColor()
    val corner = MaterialTheme.shapes.large.topStart
    val first = index == 0
    val last = index == count - 1
    val shape = remember(first, last, corner) {
        val square = CornerSize(0.dp)
        val top = if (first) corner else square
        val bottom = if (last) corner else square
        RoundedCornerShape(top, top, bottom, bottom)
    }
    return Modifier.padding(horizontal = Gutter).clip(shape).background(groupColor()).drawWithContent {
        drawContent()
        if (!first) drawSeam(seam, 0f)
    }
}

/** The name of the group below it. A label that opens a page takes a smaller [top], since nothing is above it. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier, top: Dp = 24.dp) {
    Text(
        text,
        modifier.padding(start = Gutter * 2, end = Gutter * 2, top = top, bottom = 8.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.titleSmall,
    )
}

/** A note under a group, such as a warning or the reason a row is unavailable. */
@Composable
internal fun GroupNote(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        modifier.padding(start = Gutter * 2, end = Gutter * 2, top = 8.dp),
        color = color,
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * A filled control surface. Where the fill is too close to the page to show its edge, as in a light palette or
 * under Pure black, an outline marks it as well.
 */
@Composable
internal fun Modifier.tonal(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val filled = background(colors.surfaceContainerHigh, shape)
    return if (contrastRatio(colors.surfaceContainerHigh, colors.background) < 1.2f) filled.border(1.dp, colors.outline, shape) else filled
}

/** The name of the part of a sheet below it. */
@Composable
internal fun SheetHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.padding(top = 8.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
internal fun SheetNote(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** A quiet line between two parts of a sheet. */
@Composable
internal fun SheetSeam() = HorizontalDivider(Modifier.padding(vertical = 8.dp), color = seamColor())

@Composable
internal fun SheetSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A decorative icon on a tinted disc, for group rows and empty screens. */
@Composable
internal fun IconDisc(icon: ImageVector, modifier: Modifier = Modifier, large: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.size(if (large) 72.dp else 40.dp).background(colors.secondaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(if (large) 32.dp else 24.dp), tint = colors.onSecondaryContainer)
    }
}

/** What an empty screen or list is for, and what will fill it. */
@Composable
internal fun EmptyState(icon: ImageVector, text: String, modifier: Modifier = Modifier, title: String? = null) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Gutter * 2, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconDisc(icon, large = true)
        if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        // Balanced lines, so the last word does not sit alone.
        Text(
            text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading),
        )
    }
}

/**
 * The rounded field messages are typed in, in the system face. A one-line field is a pill and a taller one keeps the
 * same corners. [name] is what TalkBack calls the field; no label is drawn. Enter adds a line unless [singleLine] is set.
 */
@Composable
internal fun MessageField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    name: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 3,
    singleLine: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(28.dp)
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outline, shape),
        textStyle = LocalTextStyle.current.typed(),
        // A placeholder that repeats the name would be read twice.
        placeholder = { Text(placeholder, if (placeholder == name) Modifier.clearAndSetSemantics { } else Modifier, maxLines = 1) },
        // The name is a child the size of a dot. A description on the field itself would replace the typed text
        // when TalkBack reads by letter or word, and would stop it from extending a selection.
        prefix = { Box(Modifier.size(1.dp).semantics { contentDescription = name }) },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else maxLines,
        interactionSource = interactions,
        shape = shape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainerHigh,
            disabledContainerColor = colors.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ),
    )
}
