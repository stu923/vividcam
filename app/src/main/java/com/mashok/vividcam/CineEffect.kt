package com.mashok.vividcam

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import kotlin.math.max

/**
 * GPU version of the look for video (preview + export). Same maths as PhotoPipeline.
 * paramsSource is read every frame, so sliders update the preview live.
 */
@OptIn(UnstableApi::class)
class CineEffect(private val paramsSource: () -> Params) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        CineShaderProgram(paramsSource, useHdr)
}

@OptIn(UnstableApi::class)
class CineShaderProgram(private val paramsSource: () -> Params, useHdr: Boolean) :
    BaseGlShaderProgram(useHdr, 1) {

    private val program: GlProgram = try {
        GlProgram(VERTEX, FRAGMENT)
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var w = 1
    private var h = 1
    private var frame = 0f

    init {
        program.setBufferAttribute(
            "aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        w = inputWidth; h = inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val p = paramsSource()
        frame += 1f
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uA", floatArrayOf(p.g(P.EXPOSURE), p.g(P.BRILLIANCE), p.g(P.HIGHLIGHTS), p.g(P.SHADOWS)))
            program.setFloatsUniform("uB", floatArrayOf(p.g(P.CONTRAST), p.g(P.BRIGHTNESS), p.g(P.BLACK_POINT), p.g(P.SATURATION)))
            program.setFloatsUniform("uC", floatArrayOf(p.g(P.VIBRANCE), p.g(P.WARMTH), p.g(P.TINT), p.g(P.VIVID)))
            program.setFloatsUniform("uD", floatArrayOf(p.g(P.SHARPNESS), p.g(P.DEFINITION), p.g(P.VIGNETTE), p.g(P.FADE)))
            program.setFloatsUniform("uE", floatArrayOf(p.g(P.BLOOM), p.g(P.HALATION), p.g(P.GRAIN), p.g(P.LETTERBOX)))
            program.setFloatsUniform("uF", floatArrayOf(p.g(P.YELLOW), p.g(P.OLIVE), frame % 997f, w.toFloat() / h.toFloat()))
            val big = max(w, h).toFloat()
            program.setFloatsUniform("uG", floatArrayOf(1f / w, 1f / h, big / 60f, big / 30f))
            val c = VividModel.curve
            program.setFloatsUniform("uK", floatArrayOf(c[0], c[1], c[2], c[3]))
            program.setFloatsUniform("uM", floatArrayOf(c[4], c[5], VividModel.SAT0, VividModel.SAT_L))
            program.setFloatsUniform("uN", floatArrayOf(VividModel.VIB, VividModel.mid[0], VividModel.mid[1], VividModel.mid[2]))
            program.setFloatsUniform("uH", floatArrayOf(p.g(P.SMART_LIGHT), 0f, 0f, 0f))
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { program.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }

    companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vUv;
void main() {
  gl_Position = aFramePosition;
  vUv = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
        const val FRAGMENT = """
precision highp float;
uniform sampler2D uTexSampler;
uniform vec4 uA; uniform vec4 uB; uniform vec4 uC; uniform vec4 uD;
uniform vec4 uE; uniform vec4 uF; uniform vec4 uG;
uniform vec4 uK; uniform vec4 uM; uniform vec4 uN; uniform vec4 uH;
varying vec2 vUv;

float lum(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 rgb2hsv(vec3 c) {
  float mx = max(c.r, max(c.g, c.b)); float mn = min(c.r, min(c.g, c.b)); float d = mx - mn + 1e-6;
  float h;
  if (mx == c.r) h = mod((c.g - c.b) / d, 6.0);
  else if (mx == c.g) h = (c.b - c.r) / d + 2.0;
  else h = (c.r - c.g) / d + 4.0;
  h *= 60.0; if (h < 0.0) h += 360.0;
  float s = mx > 0.0 ? (mx - mn) / (mx + 1e-6) : 0.0;
  return vec3(h, s, mx);
}
vec3 hsv2rgb(vec3 c) {
  float h = mod(c.x, 360.0) / 60.0;
  float cc = c.z * c.y; float x = cc * (1.0 - abs(mod(h, 2.0) - 1.0));
  vec3 rgb;
  if (h < 1.0) rgb = vec3(cc, x, 0.0);
  else if (h < 2.0) rgb = vec3(x, cc, 0.0);
  else if (h < 3.0) rgb = vec3(0.0, cc, x);
  else if (h < 4.0) rgb = vec3(0.0, x, cc);
  else if (h < 5.0) rgb = vec3(x, 0.0, cc);
  else rgb = vec3(cc, 0.0, x);
  return rgb + (c.z - cc);
}

vec3 look(vec3 x) {
  // iPhone tone
  float yel = uF.x; float olive = uF.y;
  if (yel > 0.0 || olive > 0.0) {
    vec3 hsv = rgb2hsv(clamp(x, 0.0, 1.0));
    float tb = (hsv.x - 30.0) / 16.0; float band = exp(-tb * tb);
    float tk = (hsv.x - 12.0) / 8.0; float skin = exp(-tk * tk);
    hsv.x += yel * (26.0 * band + 5.0 * skin);
    hsv.y = clamp(hsv.y * (1.0 + yel * 0.15 * band), 0.0, 1.0);
    x = hsv2rgb(hsv);
    float neutral = clamp(1.0 - hsv.y * 6.0, 0.0, 1.0) * olive * clamp(hsv.z, 0.2, 1.0);
    x += neutral * vec3(-0.012, 0.018, -0.07);
  }
  // light
  x *= pow(2.0, uA.x);
  float L = lum(x);
  x += uA.y * 0.22 * (1.0 - L) * (1.0 - L) * L * 4.0 - uA.y * 0.12 * clamp(L - 0.6, 0.0, 1.0) * 2.5;
  L = lum(x);
  float ht = clamp((L - 0.45) / 0.55, 0.0, 1.0);
  float st = clamp(1.0 - L / 0.5, 0.0, 1.0);
  x += uA.z * 0.35 * ht * ht * (1.0 - L + 0.3) + uA.w * 0.30 * st * st * (L + 0.15);
  float c = uB.x;
  if (c < 0.0) x = 0.5 + (x - 0.5) * (1.0 + 0.45 * c);
  else x += c * 0.35 * (x - 0.5) * (1.0 - abs(2.0 * clamp(x, 0.0, 1.0) - 1.0)) * 2.0;
  x = pow(clamp(x, 0.0, 1.0), vec3(1.0 / (1.0 + 0.45 * uB.y)));
  float bp = uB.z * 0.08;
  x = clamp((x - bp) / (1.0 - bp), 0.0, 1.0);
  // colour
  L = lum(x); vec3 C = x - L;
  float sat = max(abs(C.r), max(abs(C.g), abs(C.b)));
  x = L + C * (1.0 + uB.w) * (1.0 + uC.x * 0.9 * clamp(1.0 - sat * 4.0, 0.0, 1.0));
  x *= vec3(1.0 + 0.12 * uC.y, 1.0 + 0.02 * uC.y, 1.0 - 0.14 * uC.y);
  x *= vec3(1.0 + 0.04 * uC.z, 1.0 - 0.08 * uC.z, 1.0 + 0.04 * uC.z);
  x = clamp(x, 0.0, 1.0);
  // Vivid
  if (uC.w > 0.0) {
    L = lum(x); C = x - L;
    float Ln = ((((uK.x * L + uK.y) * L + uK.z) * L + uK.w) * L + uM.x) * L + uM.y;
    float s2 = max(abs(C.r), max(abs(C.g), abs(C.b)));
    float gs = uM.z + uM.w * L + uN.x * clamp((0.25 - s2) * 4.0, 0.0, 1.0);
    float tm = (L - 0.5) / 0.25; float m = exp(-tm * tm);
    vec3 v = clamp(vec3(Ln) + C * gs + m * uN.yzw, 0.0, 1.0);
    x = mix(x, v, uC.w);
  }
  float f = uD.w * 0.10;
  x = f + x * (1.0 - f);
  // highlight roll-off (bright-light protection)
  vec3 sh = 0.8 + 0.2 * (1.0 - exp(-(x - 0.8) / 0.2));
  x = mix(x, mix(x, sh, step(0.8, x)), uH.x * 0.6);
  return x;
}

void main() {
  vec2 uv = vUv;
  vec3 src = texture2D(uTexSampler, uv).rgb;
  vec3 col = look(src);
  vec2 px = uG.xy;

  // detail from the source luminance (definition + sharpness)
  float l0 = lum(src);
  if (uD.y > 0.0 || uD.x > 0.0) {
    float bd = 0.0; float bs = 0.0;
    for (int i = 0; i < 8; i++) {
      float a = float(i) * 0.785398;
      vec2 dir = vec2(cos(a), sin(a));
      bd += lum(texture2D(uTexSampler, uv + dir * px * uG.z).rgb) + lum(texture2D(uTexSampler, uv + dir * px * uG.z * 0.5).rgb);
      bs += lum(texture2D(uTexSampler, uv + dir * px * 1.5).rgb);
    }
    bd = (bd / 16.0 + l0) * 0.5; bs = (bs / 8.0 + l0) * 0.5;
    float dd = clamp((l0 - bd) * uD.y * 0.6 + (l0 - bs) * uD.x * 1.2, -0.07, 0.05);
    col += dd * (1.0 - 0.6 * clamp((l0 - 0.75) / 0.25, 0.0, 1.0));
  }
  // bloom + halation
  if (uE.x > 0.0 || uE.y > 0.0) {
    float gB = 0.0; float gH = 0.0;
    for (int i = 0; i < 12; i++) {
      float a = float(i) * 0.523599;
      vec2 dir = vec2(cos(a), sin(a));
      gB += clamp((lum(texture2D(uTexSampler, uv + dir * px * uG.w).rgb) - 0.7) / 0.3, 0.0, 1.0);
      gB += clamp((lum(texture2D(uTexSampler, uv + dir * px * uG.w * 0.5).rgb) - 0.7) / 0.3, 0.0, 1.0);
      gH += clamp((lum(texture2D(uTexSampler, uv + dir * px * uG.w * 0.4).rgb) - 0.7) / 0.3, 0.0, 1.0);
    }
    gB /= 24.0; gH /= 12.0;
    col = clamp(col, 0.0, 1.0);
    float sb = gB * uE.x * 0.6;
    col = 1.0 - (1.0 - col) * (1.0 - sb);
    float sh = gH * uE.y * 0.5;
    col = 1.0 - (1.0 - col) * (1.0 - sh * vec3(1.0, 0.35, 0.12));
  }
  // vignette
  vec2 d = (uv - 0.5) * 2.0;
  col *= 1.0 - uD.z * 0.5 * pow(clamp(length(d) - 0.5, 0.0, 1.0), 1.4);
  // grain
  float n = fract(sin(dot(uv * 1000.0 + uF.z, vec2(12.9898, 78.233))) * 43758.5453) +
            fract(sin(dot(uv * 1000.0 + uF.z * 1.7, vec2(39.346, 11.135))) * 24634.6345) - 1.0;
  col += n * uE.z * 0.08;
  // cinema bars
  if (uE.w > 0.5) {
    float barFrac = uF.w >= 1.0 ? max(0.0, (1.0 - uF.w / 2.39) * 0.5) : 0.08;
    if (uv.y < barFrac || uv.y > 1.0 - barFrac) col = vec3(0.0);
  }
  gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
    }
}
