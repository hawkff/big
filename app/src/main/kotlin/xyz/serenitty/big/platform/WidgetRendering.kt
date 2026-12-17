package xyz.serenitty.big.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import xyz.serenitty.big.appearance.resolveSignTypeface
import xyz.serenitty.big.contract.SignPreferences
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val WIDGET_TEXT_LIMIT = 512
// Two orientation frames must fit comfortably in one RemoteViews update, even at high density.
private const val WIDGET_BITMAP_EDGE = 256

internal fun widgetText(source: String, sample: String): String {
    val first = source.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return sample
    val end = source.indexOfLast { !it.isWhitespace() } + 1
    if (end - first <= WIDGET_TEXT_LIMIT) return source.substring(first, end)
    val cutoff = first + WIDGET_TEXT_LIMIT - 1
    val safeCutoff = if (source[cutoff].isLowSurrogate() && source[cutoff - 1].isHighSurrogate()) cutoff - 1 else cutoff
    return source.substring(first, safeCutoff).trimEnd() + "…"
}

internal fun widgetBitmapScale(widthDp: Int, heightDp: Int, density: Float): Float =
    minOf(density, WIDGET_BITMAP_EDGE.toFloat() / maxOf(widthDp, heightDp))

internal fun widgetBitmap(
    context: Context,
    settings: SignPreferences,
    text: String,
    widthDp: Int,
    heightDp: Int,
): Bitmap {
    val metrics = context.resources.displayMetrics
    val scale = widgetBitmapScale(widthDp, heightDp, metrics.density)
    val width = (widthDp * scale).roundToInt().coerceIn(1, WIDGET_BITMAP_EDGE)
    val height = (heightDp * scale).roundToInt().coerceIn(1, WIDGET_BITMAP_EDGE)
    val padding = (8 * scale).roundToInt().coerceAtMost((minOf(width, height) - 1) / 2)
    val textWidth = width - 2 * padding
    val textHeight = height - 2 * padding
    val signTypeface = resolveSignTypeface(settings.font)
    fun pixels(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics) * scale / metrics.density
    val minimum = ceil(pixels(12f)).toInt().coerceIn(1, textHeight)
    val maximum = pixels(120f).roundToInt().coerceIn(minimum, textHeight)

    fun layoutAt(size: Int, maxLines: Int? = null): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = settings.ink
            typeface = signTypeface
            textSize = size.toFloat()
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .apply {
                if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true)
                if (maxLines != null) setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END)
            }
            .build()
    }

    fun StaticLayout.fits() = this.height <= textHeight && (0 until lineCount).all { getLineMax(it) <= textWidth }

    var layout = layoutAt(minimum)
    if (layout.fits()) {
        var low = minimum + 1
        var high = maximum
        while (low <= high) {
            val size = (low + high) / 2
            val candidate = layoutAt(size)
            if (candidate.fits()) {
                layout = candidate
                low = size + 1
            } else {
                high = size - 1
            }
        }
    } else {
        val lines = (0 until layout.lineCount).count { layout.getLineBottom(it) <= textHeight }.coerceAtLeast(1)
        layout = layoutAt(minimum, lines)
    }

    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        density = Bitmap.DENSITY_NONE
        val canvas = Canvas(this)
        canvas.translate((width - layout.width) / 2f, ((height - layout.height) / 2f).coerceAtLeast(0f))
        layout.draw(canvas)
    }
}
