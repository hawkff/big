package xyz.serenitty.big.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

internal data class GlassDrawing(val body: Modifier, val panel: Modifier)

@Composable
@RequiresApi(34)
internal fun glassDrawing(
    panel: Color,
    ink: Color,
    tint: Float,
    blur: Int,
    refraction: Int,
    rim: Int,
    rimAtTop: Boolean,
    sampleOrigin: () -> Offset?,
): GlassDrawing {
    val source = rememberGraphicsLayer()
    val sample = rememberGraphicsLayer()
    val body = remember(source) {
        Modifier.drawWithContent {
            if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                // Retain drawing commands, not a viewport-sized offscreen texture.
                source.record { this@drawWithContent.drawContent() }
                drawLayer(source)
            } else {
                drawContent()
            }
        }
    }
    val panelDraw = remember(source, sample, panel, ink, tint, blur, refraction, rim, rimAtTop, sampleOrigin) {
        Modifier.drawWithCache {
            val bounds = IntSize(size.width.toInt(), size.height.toInt())
            val effect = if (bounds.width > 0 && bounds.height > 0) {
                try {
                    backdropEffect(bounds, blur.dp.toPx(), refraction / 100f * 12.dp.toPx(), 24.dp.toPx())
                } catch (_: IllegalArgumentException) {
                    null
                }
            } else null
            sample.renderEffect = effect?.asComposeRenderEffect()
            sample.clip = true
            var recordedOrigin: Offset? = null
            onDrawWithContent {
                val origin = sampleOrigin()
                if (effect != null && origin != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                    if (recordedOrigin != origin) {
                        // The retained source node refreshes in place; rerecord only when its sample moves.
                        sample.record(bounds) {
                            clipRect {
                                drawRect(panel)
                                translate(-origin.x, -origin.y) { drawLayer(source) }
                            }
                        }
                        recordedOrigin = origin
                    }
                    clipRect { drawLayer(sample) }
                    drawRect(panel.copy(alpha = tint))
                    drawGlassRim(ink, rim, rimAtTop)
                } else {
                    drawRect(panel)
                }
                drawContent()
            }
        }
    }
    return GlassDrawing(body, panelDraw)
}

internal fun DrawScope.drawGlassRim(ink: Color, rim: Int, atTop: Boolean) {
    if (rim == 0) return
    val stroke = 1.dp.toPx()
    val y = if (atTop) stroke / 2f else size.height - stroke / 2f
    drawLine(ink.copy(alpha = 0.16f * rim / 100f), Offset(0f, y), Offset(size.width, y), stroke)
}

@RequiresApi(34)
private fun backdropEffect(bounds: IntSize, blur: Float, displacement: Float, edgeWidth: Float): RenderEffect {
    val frost = if (blur > 0f) RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP) else null
    if (displacement == 0f) return requireNotNull(frost)
    val shader = RuntimeShader(EDGE_REFRACTION)
    shader.setFloatUniform("extent", bounds.width.toFloat(), bounds.height.toFloat())
    shader.setFloatUniform("edgeWidth", edgeWidth)
    shader.setFloatUniform("displacement", displacement)
    val refract = RenderEffect.createRuntimeShaderEffect(shader, "backdrop")
    return if (frost == null) refract else RenderEffect.createChainEffect(refract, frost)
}

private const val EDGE_REFRACTION = """
    uniform shader backdrop;
    uniform float2 extent;
    uniform float edgeWidth;
    uniform float displacement;

    half4 main(float2 p) {
        float2 edgeDistance = min(p, extent - p);
        float2 band = min(float2(edgeWidth), extent * 0.5);
        float2 weight = 1.0 - smoothstep(float2(0.0), band, edgeDistance);
        float2 inward = sign(extent * 0.5 - p);
        float2 sampleAt = p + inward * weight * displacement;
        return backdrop.eval(clamp(sampleAt, float2(0.5), extent - 0.5));
    }
"""
