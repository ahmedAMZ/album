package com.album.app.ui

import android.content.Context
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The "liquid glass" switch in Settings. Off by default: it costs GPU time. */
object Glass {
    var enabled by mutableStateOf(false)
        private set

    fun init(ctx: Context) {
        enabled = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("liquid_glass", false)
    }

    fun set(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("liquid_glass", on).apply()
        enabled = on
    }
}

/** A recording of what is behind the glass bars. */
@Stable
class GlassSource(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

val LocalGlassSource = compositionLocalOf<GlassSource?> { null }

@Composable
fun rememberGlassSource(): GlassSource {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassSource(layer) }
}

/** Marks the content the glass shows through. Must not contain the glass elements themselves. */
@Composable
fun Modifier.glassSource(source: GlassSource?): Modifier {
    if (!Glass.enabled || source == null) return this
    val background = MaterialTheme.colorScheme.background
    return this
        .onGloballyPositioned { source.origin = it.positionInRoot() }
        .drawWithContent {
            source.layer.record {
                drawRect(background)
                this@drawWithContent.drawContent()
            }
            drawLayer(source.layer)
        }
}

/** Surface colour of a bar: see-through when it is drawn as glass. */
@Composable
fun glassColor(normal: Color, source: GlassSource?): Color = if (Glass.enabled && source != null) Color.Transparent else normal

/**
 * Draws the element as glass: the content behind it blurred, bent at the rim (Android 13+), lightly tinted and with a
 * bright edge. Android 12 gets the blur without the bend; Android 11 only the translucent tint.
 */
@Composable
fun Modifier.liquidGlass(shape: Shape, source: GlassSource?): Modifier {
    if (!Glass.enabled || source == null) return this
    val glass = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    val surface = MaterialTheme.colorScheme.surface
    val tint = surface.copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.38f else 0.82f)
    val cache = remember { arrayOfNulls<Any>(2) }          // last size and its effect
    return this
        .onGloballyPositioned { position = it.positionInRoot() }
        .clip(shape)
        .drawBehind {
            val pad = 24.dp.toPx().roundToInt()
            val full = IntSize(size.width.roundToInt() + pad * 2, size.height.roundToInt() + pad * 2)
            if (Build.VERSION.SDK_INT >= 31) {
                if (cache[0] != full) {
                    cache[0] = full
                    cache[1] = glassEffect(size.width, size.height, pad.toFloat(), 10.dp.toPx(), 18.dp.toPx())
                }
                glass.renderEffect = cache[1] as RenderEffect
                glass.topLeft = IntOffset(-pad, -pad)
                glass.record(size = full) {
                    translate(source.origin.x - position.x + pad, source.origin.y - position.y + pad) { drawLayer(source.layer) }
                }
                drawLayer(glass)
            }
            drawRect(tint)
            val outline = shape.createOutline(size, layoutDirection, this)
            drawOutline(
                outline,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.28f))),
                style = Stroke(1.5.dp.toPx()),
            )
        }
}

@RequiresApi(31)
private fun glassEffect(width: Float, height: Float, pad: Float, blur: Float, bend: Float): RenderEffect {
    if (Build.VERSION.SDK_INT < 33) return BlurEffect(blur, blur, TileMode.Clamp)
    return Lens.effect(width, height, pad, blur, bend)
}

/** Kept apart so that phones below Android 13 never load [RuntimeShader]. */
@RequiresApi(33)
private object Lens {
    private const val SHADER = """
        uniform shader content;
        uniform float2 box;
        uniform float pad;
        uniform float bend;
        half4 main(float2 p) {
            float2 h = box * 0.5;
            float2 q = p - float2(pad) - h;
            float r = min(h.x, h.y);
            float2 d = abs(q) - (h - r);
            float sd = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
            float t = clamp(1.0 + sd / bend, 0.0, 1.0);
            float2 n = q / (length(q) + 0.001);
            return content.eval(p - n * t * t * bend * 0.8);
        }
    """

    fun effect(width: Float, height: Float, pad: Float, blur: Float, bend: Float): RenderEffect {
        val shader = RuntimeShader(SHADER)
        shader.setFloatUniform("box", width, height)
        shader.setFloatUniform("pad", pad)
        shader.setFloatUniform("bend", bend)
        val blurred = android.graphics.RenderEffect.createBlurEffect(blur * 0.6f, blur * 0.6f, android.graphics.Shader.TileMode.CLAMP)
        val lens = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
        return android.graphics.RenderEffect.createChainEffect(lens, blurred).asComposeRenderEffect()
    }
}
