package xyz.serenitty.big.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.MutableWindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.SignPreferences

/** Reason to use opaque glass panels, or null when Off or available. */
@Composable
fun glassFallbackReason(settings: SignPreferences): String? {
    val gpuBudget = glassGpuBudget(settings.glass)
    val capability = glassCapability(settings.glass)
    capability.reasonRes?.let { return stringResource(it) }
    if (capability == GlassCapability.OFF) return null
    val panel = glassPanelColor(settings)
    val ink = readableOnBlack(panel, MaterialTheme.colorScheme.onSurface)
    val floor = remember(panel, ink) { minimumToolbarTint(panel, ink) }
    if (floor == 1f) return stringResource(R.string.glass_theme_contrast)
    return if (gpuBudget?.limited == true) stringResource(R.string.glass_gpu_budget) else null
}

/**
 * A bounded screen viewport. Apply [PaddingValues] to scroll content (not the viewport), and
 * consume them there for descendants. The toolbar slot should not add its own system insets or
 * opaque container. Mount only for chrome over a regular app screen, not the full-screen sign.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassScaffold(
    settings: SignPreferences,
    toolbar: @Composable () -> Unit,
    body: @Composable (PaddingValues) -> Unit,
) {
    val background = glassBackground(settings)
    val bodyInk = readableOnBlack(background, MaterialTheme.colorScheme.onBackground)
    val panel = glassPanel(settings)
    val insets = WindowInsets.safeDrawing
    val bodyInsets = remember(insets) { MutableWindowInsets(insets) }
    val toolbarInsets = insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

    SubcomposeLayout(Modifier.onConsumedWindowInsetsChanged { bodyInsets.insets = insets.exclude(it) }) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val bar = subcompose(GlassSlot.Toolbar) {
            Surface(
                modifier = panel.overlay,
                color = panel.color,
                contentColor = panel.ink,
            ) {
                Column(Modifier.windowInsetsPadding(toolbarInsets)) { toolbar() }
            }
        }.single().measure(constraints.copy(minWidth = width, minHeight = 0))
        val safe = bodyInsets.asPaddingValues(this)
        val padding = PaddingValues(
            start = safe.calculateStartPadding(layoutDirection),
            top = bar.height.toDp(),
            end = safe.calculateEndPadding(layoutDirection),
            bottom = safe.calculateBottomPadding(),
        )
        val content = subcompose(GlassSlot.Body) {
            CompositionLocalProvider(LocalContentColor provides bodyInk) {
                Box(panel.backdrop.background(background), propagateMinConstraints = true) {
                    body(padding)
                }
            }
        }.single().measure(Constraints.fixed(width, height))
        layout(width, height) {
            content.place(0, 0)
            bar.place(0, 0)
        }
    }
}

private enum class GlassSlot { Toolbar, Body }

internal data class GlassPanel(val backdrop: Modifier, val overlay: Modifier, val color: Color, val ink: Color)

@Composable
internal fun glassPanel(
    settings: SignPreferences,
    rimAtTop: Boolean = false,
    sampleOrigin: () -> Offset? = { Offset.Zero },
    sheet: Boolean = false,
): GlassPanel {
    val panel = glassPanelColor(settings, sheet)
    val ink = readableOnBlack(panel, MaterialTheme.colorScheme.onSurface)
    val gpuBudget = glassGpuBudget(settings.glass)
    if (glassCapability(settings.glass) != GlassCapability.AVAILABLE || gpuBudget?.limited == true) {
        return GlassPanel(Modifier, Modifier, panel, ink)
    }
    val floor = remember(panel, ink) { minimumToolbarTint(panel, ink) }
    val tint = maxOf(settings.tintPercent.coerceIn(0, 100) / 100f, floor)
    val blur = settings.blurDp.coerceIn(0, 40)
    val refraction = if (settings.glass == Glass.REFRACTIVE) settings.refractionPercent.coerceIn(0, 100) else 0
    val rim = settings.rimPercent.coerceIn(0, 100)
    if (Build.VERSION.SDK_INT >= 34 && tint < 1f && (blur > 0 || refraction > 0)) {
        gpuBudget?.watch()
        val drawing = glassDrawing(panel, ink, tint, blur, refraction, rim, rimAtTop, sampleOrigin)
        return GlassPanel(drawing.body, drawing.panel, Color.Transparent, ink)
    }
    val rimDraw = if (tint < 1f && rim > 0) Modifier.drawWithContent {
        drawContent()
        drawGlassRim(ink, rim, rimAtTop)
    } else Modifier
    return GlassPanel(Modifier, rimDraw, panel.copy(alpha = tint), ink)
}

/** The toolbar takes the page's surface color; a sheet takes the one step lighter color that system sheets use. */
@Composable
private fun glassPanelColor(settings: SignPreferences, sheet: Boolean = false): Color {
    val colors = MaterialTheme.colorScheme
    return if (glassBackground(settings) == Color.Black) Color.Black else (if (sheet) colors.surfaceContainerLow else colors.surface).copy(alpha = 1f)
}

@Composable
private fun glassBackground(settings: SignPreferences): Color =
    if (settings.pureBlack) Color.Black else MaterialTheme.colorScheme.background

private fun readableOnBlack(base: Color, ink: Color): Color =
    if (base == Color.Black && ink.luminance() < 0.175f) Color.White else ink

internal fun minimumToolbarTint(panel: Color, ink: Color): Float {
    val inkLuminance = ink.luminance() + 0.05f
    val lightInk = inkLuminance > panel.luminance() + 0.05f
    val worstBackdrop = if (lightInk) Color.White else Color.Black
    fun readable(alpha: Float): Boolean {
        val backing = panel.copy(alpha = alpha).compositeOver(worstBackdrop).luminance() + 0.05f
        return if (lightInk) inkLuminance >= 4.5f * backing else backing >= 4.5f * inkLuminance
    }
    if (!readable(1f)) return 1f
    var low = 0f
    var high = 1f
    repeat(8) {
        val mid = (low + high) / 2f
        if (readable(mid)) high = mid else low = mid
    }
    return high
}
