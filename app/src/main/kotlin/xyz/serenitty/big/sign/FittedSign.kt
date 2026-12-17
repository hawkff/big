package xyz.serenitty.big.sign

import android.graphics.Paint
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.contrastRatio
import xyz.serenitty.big.appearance.resolveSignTypeface
import xyz.serenitty.big.contract.SignPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil

// shortcut: cap repeated native shaping for very long input; profile larger pastes before raising it.
private const val MAX_FIT_LENGTH = 8_192
private const val SCROLL_CHUNK_LENGTH = 1_024
internal const val GRAPHEME_LOOKAHEAD = 64
private val nonWhitespace = Regex("\\S+")

/**
 * Rounds a sign preview. Paper that the page behind it would swallow gets an outline; any other paper is its own edge.
 */
@Composable
internal fun Modifier.signPreviewEdge(shape: Shape, paper: Color): Modifier {
    val colors = MaterialTheme.colorScheme
    val lost = contrastRatio(paper, colors.background) < 1.1f
    return if (lost) clip(shape).border(1.dp, colors.outlineVariant, shape) else clip(shape)
}

@Composable
internal fun FittedSign(
    text: String,
    presentation: Boolean,
    modifier: Modifier,
    settings: SignPreferences = SignPreferences(),
    mirrored: Boolean = false,
    tickerDistanceDp: (() -> Double)? = null,
    scrollEnabled: Boolean = true,
) {
    val typeface = remember(settings.font) { resolveSignTypeface(settings.font) }
    BoxWithConstraints(
        modifier = modifier.background(Color(settings.paper)).clipToBounds().padding(if (presentation) 16.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (remember(text) { text.isBlank() }) {
            if (!presentation) {
                Text(
                    stringResource(R.string.sign_preview_empty),
                    color = Color(settings.ink),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            return@BoxWithConstraints
        }

        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (width == 0 || height == 0) return@BoxWithConstraints
        val density = LocalDensity.current
        val minimum = with(density) { ceil(12.sp.toPx()).toInt().coerceAtLeast(1) }
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
            TextDirectionHeuristics.FIRSTSTRONG_RTL
        } else {
            TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
        // Keep drawing the previous message while the next one is fitted, but never a layout sized for another viewport.
        val fit = remember(width, height, minimum, direction, typeface) { mutableStateOf<SignFit?>(null) }
        LaunchedEffect(fit, text) {
            withContext(Dispatchers.Main.immediate) {
                fit.value = withContext(Dispatchers.Default) {
                    fitSignText(text, width, height, minimum, direction, typeface)
                }
            }
        }
        when (val result = fit.value) {
            is SignFit.Fitted -> GlyphCanvas(
                result.layout, settings, mirrored,
                modifier = Modifier.fillMaxSize().then(
                    if (presentation) Modifier.semantics { this.text = AnnotatedString(result.layout.text.toString()) } else Modifier,
                ),
                tickerDistanceDp = tickerDistanceDp,
            )
            SignFit.Scroll -> {
                if (presentation) {
                    ScrollableSign(text, width, direction, typeface, settings, mirrored, tickerDistanceDp, scrollEnabled)
                } else {
                    Text(
                        stringResource(R.string.sign_preview_no_fit),
                        color = Color(settings.ink),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            null -> Unit
        }
    }
}

@Composable
private fun GlyphCanvas(
    layout: StaticLayout,
    settings: SignPreferences,
    mirrored: Boolean,
    modifier: Modifier,
    tickerDistanceDp: (() -> Double)? = null,
) {
    val textSize = layout.paint.textSize
    val glyphs = remember(settings.ink, settings.lettering, textSize) { SignGlyphs(settings.ink, settings.lettering, textSize) }
    Canvas(modifier) {
        val width = size.width
        val height = size.height
        val period = width + 24.dp.toPx()
        val distance = tickerDistanceDp?.invoke() ?: 0.0
        val offset = (distance * density % period).toFloat()
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val checkpoint = native.save()
            if (mirrored) native.scale(-1f, 1f, width / 2, height / 2)
            val x = (width - layout.width) / 2 - offset
            val y = (height - layout.height) / 2
            glyphs.draw(native, layout, width, height, x, y)
            if (offset > 0) glyphs.draw(native, layout, width, height, x + period, y)
            native.restoreToCount(checkpoint)
        }
    }
}

@Composable
private fun ScrollableSign(
    text: String,
    width: Int,
    direction: TextDirectionHeuristic,
    typeface: Typeface,
    settings: SignPreferences,
    mirrored: Boolean,
    tickerDistanceDp: (() -> Double)?,
    scrollEnabled: Boolean,
) {
    var chunkEnds by remember(text) { mutableStateOf(emptyList<Int>()) }
    LaunchedEffect(text) {
        withContext(Dispatchers.Main.immediate) {
            chunkEnds = withContext(Dispatchers.Default) { signScrollChunkEnds(text) }
        }
    }
    val state = rememberLazyListState()
    val density = LocalDensity.current
    if (tickerDistanceDp != null) {
        LaunchedEffect(state, tickerDistanceDp, density) {
            var previous = tickerDistanceDp()
            snapshotFlow { tickerDistanceDp() }.collectLatest { distance ->
                val step = (distance - previous) * density.density
                previous = distance
                when {
                    step < 0 -> state.scrollToItem(0)
                    step > 0 && !state.isScrollInProgress -> {
                        if (state.canScrollForward) state.scrollBy(step.toFloat())
                        else if (state.canScrollBackward) state.scrollToItem(0)
                    }
                }
            }
        }
    }
    val textSize = with(density) { 18.sp.toPx() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = state,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        userScrollEnabled = scrollEnabled,
    ) {
        item {
            Text(
                stringResource(R.string.sign_display_scroll),
                modifier = Modifier.padding(bottom = 12.dp),
                color = Color(settings.ink),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
        items(chunkEnds.size) { index ->
            val start = if (index == 0) 0 else chunkEnds[index - 1]
            val end = chunkEnds[index]
            val chunk = remember(text, start, end) { text.substring(start, end) }
            val layout = remember(chunk, width, textSize, typeface, direction) {
                signLayout(chunk, width, signPaint(textSize, typeface), direction)
            }
            GlyphCanvas(
                layout, settings, mirrored,
                Modifier.fillMaxWidth().height(with(density) { layout.height.toDp() })
                    .semantics { this.text = AnnotatedString(chunk) },
            )
        }
    }
}

internal suspend fun signScrollChunkEnds(text: String): List<Int> {
    if (text.length <= SCROLL_CHUNK_LENGTH) return listOf(text.length)
    val boundaries = BreakIterator.getCharacterInstance()
    val ends = mutableListOf<Int>()
    var start = 0
    while (text.length - start > SCROLL_CHUNK_LENGTH) {
        coroutineContext.ensureActive()
        val limit = start + SCROLL_CHUNK_LENGTH
        val target = text.signBoundary(limit)
        val lookahead = limit + minOf(GRAPHEME_LOOKAHEAD, text.length - limit)
        boundaries.setText(text.substring(start, text.signBoundary(lookahead)))
        var end = target
        val lower = start + SCROLL_CHUNK_LENGTH / 2
        while (end > lower && !text[end - 1].isWhitespace()) end--
        if (end <= lower || !boundaries.isBoundary(end - start)) {
            end = if (boundaries.isBoundary(target - start)) target else start + boundaries.preceding(target - start)
        }
        // If one grapheme exceeds the chunk budget, split it without breaking a surrogate pair or CRLF.
        if (end <= start) end = target
        ends.add(end)
        start = end
    }
    if (start < text.length) ends.add(text.length)
    return ends
}

internal sealed interface SignFit {
    class Fitted(val layout: StaticLayout) : SignFit
    data object Scroll : SignFit
}

internal suspend fun fitSignText(
    text: String,
    width: Int,
    height: Int,
    minimumSize: Int,
    direction: TextDirectionHeuristic,
    typeface: Typeface = Typeface.DEFAULT_BOLD,
): SignFit {
    if (text.length > MAX_FIT_LENGTH || minimumSize > height) return SignFit.Scroll

    val context = coroutineContext

    fun fits(layout: StaticLayout): Boolean {
        if (layout.height > height || layout.getLineEnd(layout.lineCount - 1) != text.length) return false
        return (0 until layout.lineCount).all { layout.getLineMax(it) <= width }
    }

    context.ensureActive()
    val minimumPaint = signPaint(minimumSize.toFloat(), typeface)
    var best = signLayout(text, width, minimumPaint, direction)
    if (!fits(best)) return SignFit.Scroll

    // Find the largest size that keeps every word whole once, measuring with one reusable paint.
    val words = if (text.hasEastAsianPhrase()) emptyList() else nonWhitespace.findAll(text).map { it.range }.toList()
    val wordPaint = TextPaint(minimumPaint)
    val widestWord = widestUntilOverflow(words.asSequence().map { wordPaint.measureText(text, it.first, it.last + 1) }, width)
    val wordLimit = if (words.isEmpty() || widestWord > width) height else {
        // Widths grow almost linearly with size, so the limit predicted from the minimum size is usually exact.
        val predicted = (minimumSize * width / widestWord).toInt()
        largestFittingSize(minimumSize + 1, height, predicted) { size ->
            context.ensureActive()
            wordPaint.textSize = size.toFloat()
            words.all { wordPaint.measureText(text, it.first, it.last + 1) <= width }
        }
    }
    // Each candidate needs its own paint because the layout kept as the best one references it.
    // A single word usually fits at its width limit. Try it before building smaller layouts.
    val guess = if (words.size == 1 && wordLimit < height) wordLimit else -1
    largestFittingSize(minimumSize + 1, wordLimit, guess) { size ->
        context.ensureActive()
        val layout = signLayout(text, width, signPaint(size.toFloat(), typeface), direction)
        fits(layout).also { if (it) best = layout }
    }
    return SignFit.Fitted(best)
}

/** The widest of [widths], read only until one exceeds [limit], since that alone turns word protection off. */
internal fun widestUntilOverflow(widths: Sequence<Float>, limit: Int): Float {
    var widest = 0f
    for (width in widths) {
        widest = maxOf(widest, width)
        if (widest > limit) break
    }
    return widest
}

/**
 * The largest size in [low]..[high] that [fits], or low - 1 when none does, for a monotonic [fits]. Probes [guess]
 * and its neighbor first, so an accurate guess costs two calls. Every probe after a success is larger.
 */
internal inline fun largestFittingSize(low: Int, high: Int, guess: Int = -1, fits: (Int) -> Boolean): Int {
    var lowest = low
    var highest = high
    var next = guess
    while (lowest <= highest) {
        val size = if (next in lowest..highest) next else lowest + (highest - lowest) / 2
        if (fits(size)) {
            lowest = size + 1
            next = if (size == guess) size + 1 else -1
        } else {
            highest = size - 1
            next = if (size == guess) size - 1 else -1
        }
    }
    return highest
}

internal fun signPaint(size: Float, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = android.graphics.Color.WHITE
    typeface = face
    textSize = size
}

internal fun signLayout(text: String, width: Int, paint: TextPaint, direction: TextDirectionHeuristic): StaticLayout =
    StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setTextDirection(direction)
        .setIncludePad(true)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUseLineSpacingFromFallbacks(true)
        }
        .build()

internal fun String.hasEastAsianPhrase(): Boolean {
    var offset = 0
    while (offset < length) {
        val point = codePointAt(offset)
        when (Character.UnicodeScript.of(point)) {
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HANGUL,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.BOPOMOFO,
            Character.UnicodeScript.YI -> {
                val message = trim()
                val boundaries = BreakIterator.getCharacterInstance().apply { setText(message) }
                return boundaries.following(0) in 1 until message.length
            }
            else -> Unit
        }
        offset += Character.charCount(point)
    }
    return false
}
