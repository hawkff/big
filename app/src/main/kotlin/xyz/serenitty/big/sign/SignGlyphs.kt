package xyz.serenitty.big.sign

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.text.StaticLayout
import xyz.serenitty.big.contract.Lettering
import kotlin.math.roundToInt

internal class SignGlyphs(ink: Int, lettering: Lettering, textSize: Float) {
    private val inkPaint = Paint().apply { colorFilter = PorterDuffColorFilter(ink, PorterDuff.Mode.SRC_IN) }
    private val mask = if (lettering == Lettering.SOLID) null else ledMask(lettering, textSize)

    fun draw(canvas: Canvas, layout: StaticLayout, width: Float, height: Float, x: Float, y: Float) {
        val left = maxOf(0f, x)
        val right = minOf(width, x + layout.width)
        val top = maxOf(0f, y)
        val bottom = minOf(height, y + layout.height)
        if (left >= right || top >= bottom) return

        // Use the native layout's alpha so font fallback, emoji, and shaped runs share the same ink and mask.
        val layer = canvas.saveLayer(left, top, right, bottom, inkPaint)
        canvas.translate(x, y)
        layout.draw(canvas)
        mask?.let { canvas.drawRect(left - x, top - y, right - x, bottom - y, it) }
        canvas.restoreToCount(layer)
    }
}

private fun ledMask(lettering: Lettering, textSize: Float): Paint {
    val tile = (textSize / 14f).toInt().coerceIn(4, 24)
    // Whole-pixel cell bounds and nearest sampling keep a clear gap even for small glyphs.
    val cell = (tile * 0.72f).roundToInt().coerceAtMost(tile - 1)
    val edge = ((tile - cell) / 2).toFloat()
    val bitmap = Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val canvas = Canvas(bitmap)
    if (lettering == Lettering.ROUND_LED) {
        val radius = cell / 2f
        canvas.drawCircle(edge + radius, edge + radius, radius, paint)
    } else {
        canvas.drawRect(edge, edge, edge + cell, edge + cell, paint)
    }
    return Paint().apply {
        isFilterBitmap = false
        shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
}
