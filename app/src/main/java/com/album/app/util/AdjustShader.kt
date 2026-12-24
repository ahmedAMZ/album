package com.album.app.util

import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.opengl.GLES20
import androidx.annotation.RequiresApi
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.album.app.ui.Adjustments

/**
 * The photo editor's adjustments that need the pixels themselves (shadows, highlights, HDR, sharpness, skin tone,
 * vignette), for video. One body of shader code is used twice: GLSL for the saved video and AGSL for the preview.
 */
private const val BODY = """
float lumaOf(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }

float3 adjusted(float2 p) {
    float3 c = sampleAt(p);
    float l = lumaOf(c);
    float n = (lumaOf(sampleAt(p + float2(1.0, 0.0))) + lumaOf(sampleAt(p - float2(1.0, 0.0)))
        + lumaOf(sampleAt(p + float2(0.0, 1.0))) + lumaOf(sampleAt(p - float2(0.0, 1.0)))) / 4.0;
    c += float3((l - n) * uSharp * 1.5);
    float t = l;
    float lift = (uShadows + uHdr * 0.6) * (70.0 / 255.0) * (1.0 - t) * (1.0 - t) * min(1.0, t * 4.0)
        + (uHighlights - uHdr * 0.5) * (70.0 / 255.0) * t * t;
    float r = max(uSize.x, uSize.y) / 48.0;
    float around = (lumaOf(sampleAt(p + float2(r, 0.0))) + lumaOf(sampleAt(p - float2(r, 0.0)))
        + lumaOf(sampleAt(p + float2(0.0, r))) + lumaOf(sampleAt(p - float2(0.0, r)))
        + lumaOf(sampleAt(p + float2(r, r))) + lumaOf(sampleAt(p - float2(r, r)))
        + lumaOf(sampleAt(p + float2(r, -r))) + lumaOf(sampleAt(p + float2(-r, r)))) / 8.0;
    lift += (l - around) * uHdr * 0.6;
    c += (c - float3(l)) * uHdr * 0.2;
    c += float3(lift);
    float cb = 128.0 + 255.0 * (-0.169 * c.r - 0.331 * c.g + 0.5 * c.b);
    float cr = 128.0 + 255.0 * (0.5 * c.r - 0.419 * c.g - 0.081 * c.b);
    float a = (cb - 102.0) / 25.0;
    float b = (cr - 153.0) / 20.0;
    float k = uSkin * clamp(1.5 - (a * a + b * b), 0.0, 1.0);
    c += float3(18.0, 4.0, -12.0) * (k / 255.0);
    float2 d = (p / uSize - uBox.xy) / (uBox.zw - uBox.xy) * 2.0 - 1.0;
    c *= max(0.0, 1.0 - uVignette * 0.4 * dot(d, d));
    return clamp(c, 0.0, 1.0);
}
"""

private const val UNIFORMS = """
uniform float2 uSize;
uniform float4 uBox;
uniform float uSharp;
uniform float uShadows;
uniform float uHighlights;
uniform float uHdr;
uniform float uSkin;
uniform float uVignette;
"""

private const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vUv;
void main() {
    gl_Position = aFramePosition;
    vUv = aFramePosition.xy * 0.5 + 0.5;
}
"""

private val FRAGMENT = """
precision highp float;
#define float2 vec2
#define float3 vec3
#define float4 vec4
uniform sampler2D uTexSampler;
varying vec2 vUv;
$UNIFORMS
vec3 sampleAt(vec2 p) { return texture2D(uTexSampler, p / uSize).rgb; }
$BODY
void main() { gl_FragColor = vec4(adjusted(vUv * uSize), 1.0); }
"""

private val PREVIEW = """
uniform shader content;
$UNIFORMS
float3 sampleAt(float2 p) { return float3(content.eval(clamp(p, float2(0.5), uSize - float2(0.5))).rgb); }
$BODY
half4 main(float2 p) { return half4(half3(adjusted(p)), 1.0); }
"""

/** For the preview (Android 13+): [box] is the part of the view that will be kept, as l, t, r, b fractions. */
@RequiresApi(33)
fun previewAdjustEffect(a: Adjustments, width: Float, height: Float, box: FloatArray): RenderEffect {
    val s = RuntimeShader(PREVIEW)
    s.setFloatUniform("uSize", width, height)
    s.setFloatUniform("uBox", box[0], box[1], box[2], box[3])
    s.setFloatUniform("uSharp", a.sharpness)
    s.setFloatUniform("uShadows", a.shadows)
    s.setFloatUniform("uHighlights", a.highlights)
    s.setFloatUniform("uHdr", a.hdr)
    s.setFloatUniform("uSkin", a.skin)
    s.setFloatUniform("uVignette", a.vignette)
    return RenderEffect.createRuntimeShaderEffect(s, "content")
}

/** The same for the export. */
@androidx.annotation.OptIn(UnstableApi::class)
class AdjustEffect(private val adjust: Adjustments) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = AdjustProgram(adjust, useHdr)
}

@androidx.annotation.OptIn(UnstableApi::class)
private class AdjustProgram(private val adjust: Adjustments, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
    private val program = try {
        GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var width = 1
    private var height = 1

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        width = inputWidth
        height = inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uSize", floatArrayOf(width.toFloat(), height.toFloat()))
            program.setFloatsUniform("uBox", floatArrayOf(0f, 0f, 1f, 1f))
            program.setFloatUniform("uSharp", adjust.sharpness)
            program.setFloatUniform("uShadows", adjust.shadows)
            program.setFloatUniform("uHighlights", adjust.highlights)
            program.setFloatUniform("uHdr", adjust.hdr)
            program.setFloatUniform("uSkin", adjust.skin)
            program.setFloatUniform("uVignette", adjust.vignette)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { program.delete() } catch (_: GlUtil.GlException) {}
    }
}
