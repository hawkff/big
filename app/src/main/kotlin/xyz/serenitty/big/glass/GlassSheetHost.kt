package xyz.serenitty.big.glass

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.MutableWindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.SignPreferences

/** An in-window modal for a bounded screen. Supply non-scrolling [sheet] content for its scrolling column. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassSheetHost(
    settings: SignPreferences,
    open: Boolean,
    onDismiss: () -> Unit,
    title: String,
    sheet: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val origin = if (open) remember { mutableStateOf<Offset?>(null) } else null
    val panel = if (origin != null) {
        glassPanel(settings, rimAtTop = true, sampleOrigin = remember(origin) { { origin.value } }, sheet = true)
    } else null
    val insets = if (open) WindowInsets.safeDrawing else null
    val remaining = if (insets != null) remember(insets) { MutableWindowInsets(insets) } else null
    val observeInsets = if (insets != null && remaining != null) {
        Modifier.onConsumedWindowInsetsChanged { remaining.insets = insets.exclude(it) }
    } else Modifier

    Layout(
        modifier = Modifier.fillMaxSize().then(observeInsets),
        content = {
            val background = if (panel == null) Modifier else panel.backdrop
                .clearAndSetSemantics { hideFromAccessibility() }
                .focusProperties { canFocus = false }
            Box(background, propagateMinConstraints = true) { content() }
            if (panel != null && insets != null) {
                Box(
                    Modifier.background(Color.Black.copy(alpha = 0.32f))
                        .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
                )
                // The panel reaches the screen edge; its content stops above the navigation bar or the keyboard.
                val below = if (remaining == null) 0.dp else with(LocalDensity.current) { remaining.getBottom(this).toDp() }
                GlassSheetPanel(panel, title, onDismiss, Modifier.consumeWindowInsets(insets), below, sheet)
            }
        },
    ) { measurables, constraints ->
        val background = measurables.first().measure(constraints)
        val width = background.width
        val height = background.height
        if (remaining == null) {
            layout(width, height) { background.place(0, 0) }
        } else {
            val scrim = measurables[1].measure(Constraints.fixed(width, height))
            val left = remaining.getLeft(this, layoutDirection).coerceAtMost(width)
            val right = remaining.getRight(this, layoutDirection).coerceAtMost(width - left)
            val bottom = remaining.getBottom(this).coerceAtMost(height)
            val top = remaining.getTop(this).coerceAtMost(height - bottom)
            val safeWidth = width - left - right
            val maxPanelSize = 640.dp.roundToPx()
            val sheetWidth = minOf(safeWidth, maxPanelSize)
            val maxSheetHeight = minOf((height - top - bottom) * 4 / 5, maxPanelSize)
            val sheetPanel = measurables[2].measure(
                Constraints(minWidth = sheetWidth, maxWidth = sheetWidth, maxHeight = maxSheetHeight + bottom),
            )
            val x = left + (safeWidth - sheetPanel.width) / 2
            val y = height - sheetPanel.height
            layout(width, height) {
                background.place(0, 0)
                scrim.place(0, 0)
                origin?.value = Offset(x.toFloat(), y.toFloat())
                sheetPanel.place(x, y)
            }
        }
    }
    BackHandler(enabled = open, onBack = onDismiss)
}

@Composable
private fun GlassSheetPanel(
    panel: GlassPanel,
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier,
    below: Dp,
    sheet: @Composable () -> Unit,
) {
    val closeLabel = stringResource(R.string.glass_close_sheet)
    val closeFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) {
        focusManager.clearFocus(force = true)
        closeFocus.requestFocus()
    }
    Surface(
        modifier = modifier.semantics {
            dialog()
            paneTitle = title
            isTraversalGroup = true
            dismiss(closeLabel) {
                onDismiss()
                true
            }
        }.focusProperties { onExit = { cancelFocusChange() } }.focusGroup(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = panel.color,
        contentColor = panel.ink,
    ) {
        // Rows bring their own 16 dp inset, so with this 8 dp everything in a sheet starts 24 dp from its edge.
        // The inset stays outside the scrolling area, so a focused field cannot end up behind the keyboard.
        Column(panel.overlay.padding(bottom = below).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 16.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(closeFocus),
                    colors = ButtonDefaults.textButtonColors(contentColor = panel.ink),
                ) { Text(closeLabel) }
            }
            sheet()
        }
    }
}
