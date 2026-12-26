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
import java.nio.ByteBuffer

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
    private var maskTex = 0
    private var matchTex = 0
    private var lastMask: VideoMasks? = null
    private var lastMaskIdx = -1
    private var lastMatchVer = -1

    private fun newTex(): Int {
        val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun upload(tex: Int, format: Int, tw: Int, th: Int, data: ByteArray) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, format, tw, th, 0, format, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(data))
    }

    /** Uploads the subject mask for this frame and the matched-look table. Returns mask rotation code (or -1 = no mask). */
    private fun prepareTextures(timeUs: Long): Float {
        if (maskTex == 0) { maskTex = newTex(); upload(maskTex, GLES20.GL_LUMINANCE, 1, 1, byteArrayOf(-1)) }
        if (matchTex == 0) { matchTex = newTex(); upload(matchTex, GLES20.GL_RGBA, 1, 1, byteArrayOf(0, 0, 0, -1)) }
        val ver = ToneMatch.version
        if (ver != lastMatchVer) {
            lastMatchVer = ver
            val b = ToneMatch.glBytes
            if (b != null) upload(matchTex, GLES20.GL_RGBA, ToneMatch.N * ToneMatch.N, ToneMatch.N, b)
        }
        val m = VideoFx.masks ?: return -1f
        val idx = m.indexAt(timeUs)
        VideoFx.lastTimeUs = timeUs
        if (m !== lastMask || idx != lastMaskIdx) {
            lastMask = m; lastMaskIdx = idx
            upload(maskTex, GLES20.GL_LUMINANCE, m.w, m.h, m.mask(idx))
        }
        return 0f       // masks and frames are both upright
    }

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
            val rot = prepareTextures(presentationTimeUs)
            program.setSamplerTexIdUniform("uMask", maskTex, 1)
            program.setSamplerTexIdUniform("uMatch", matchTex, 2)
            val matchOn = if (ToneMatch.glBytes != null) p.g(P.MATCH) else 0f
            program.setFloatsUniform("uL", floatArrayOf(matchOn, if (rot >= 0f) 1f else 0f, kotlin.math.max(rot, 0f), p.g(P.BG_BLUR)))
            program.setFloatsUniform("uS", floatArrayOf(p.g(P.SUBJ_LIGHT), p.g(P.SUBJ_SAT), p.g(P.SUBJ_WARMTH), p.g(P.BG_DEPTH)))
            program.setFloatsUniform("uT", floatArrayOf(p.g(P.BG_LIGHT), p.g(P.BG_SAT), p.g(P.BG_WARMTH), 0f))
            program.setFloatsUniform("uP", floatArrayOf(p.g(P.MATCH_BG_ONLY), p.g(P.LOOK_SUBJ_ONLY), 0f, 0f))
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        if (maskTex != 0 || matchTex != 0) GLES20.glDeleteTextures(2, intArrayOf(maskTex, matchTex), 0)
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
uniform sampler2D uMask; uniform sampler2D uMatch;
uniform vec4 uL; uniform vec4 uS; uniform vec4 uT; uniform vec4 uP;
varying vec2 vUv;

vec3 lut3(vec3 c) {
  float N = 33.0;
  c = clamp(c, 0.0, 1.0);
  float b = c.b * (N - 1.0); float b0 = floor(b); float b1 = min(b0 + 1.0, N - 1.0); float f = b - b0;
  float y = (c.g * (N - 1.0) + 0.5) / N;
  vec2 uv0 = vec2((b0 * N + c.r * (N - 1.0) + 0.5) / (N * N), y);
  vec2 uv1 = vec2((b1 * N + c.r * (N - 1.0) + 0.5) / (N * N), y);
  return mix(texture2D(uMatch, uv0).rgb, texture2D(uMatch, uv1).rgb, f);
}
vec2 maskUv(vec2 uv) {
  float xd = uv.x; float yd = 1.0 - uv.y;
  if (uL.z < 0.5) return vec2(xd, yd);
  if (uL.z < 1.5) return vec2(yd, 1.0 - xd);
  if (uL.z < 2.5) return vec2(1.0 - xd, 1.0 - yd);
  return vec2(1.0 - yd, xd);
}
float subjAt(vec2 uv) { return texture2D(uMask, maskUv(clamp(uv, 0.0, 1.0))).r; }

// Snaps the mask to the real outline: near the edge, neighbours with the same colour as this pixel decide.
float subjEdge(vec2 uv, vec3 src) {
  float m = subjAt(uv);
  // away from the outline (most of the picture) nothing to do: keeps the preview fast
  vec2 r = uG.xy * uG.z * 0.8;
  float a0 = subjAt(uv + r); float a1 = subjAt(uv - r); float a2 = subjAt(uv + vec2(r.x, -r.y)); float a3 = subjAt(uv + vec2(-r.x, r.y));
  float lo = min(min(m, min(a0, a1)), min(a2, a3)); float hi = max(max(m, max(a0, a1)), max(a2, a3));
  if (hi - lo < 0.1) return m;
  float acc = m; float ws = 1.0;
  for (int i = 0; i < 8; i++) {
    float a = float(i) * 0.785398;
    vec2 dir = vec2(cos(a), sin(a)) * uG.xy * uG.z;     // uG.z = 1/60 of the long side
    for (int j = 1; j <= 2; j++) {
      vec2 o = clamp(uv + dir * (j == 1 ? 0.3 : 0.7), 0.0, 1.0);
      float mo = subjAt(o);
      vec3 dc = texture2D(uTexSampler, o).rgb - src;
      float k = exp(-dot(dc, dc) * 60.0);
      acc += mo * k; ws += k;
    }
  }
  return smoothstep(0.25, 0.75, acc / ws);
}

float lum(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 layerTone(vec3 c, float light, float sat, float warm, float a) {
  if (a < 0.01) return c;
  vec3 x = c * pow(2.0, light * 0.8);
  float L = lum(x);
  x = L + (x - L) * (1.0 + sat);
  x *= vec3(1.0 + 0.10 * warm, 1.0 + 0.02 * warm, 1.0 - 0.12 * warm);
  return mix(c, x, a);
}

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

vec3 look(vec3 x, float matchAmt, float lookAmt) {
  if (matchAmt > 0.0) x = mix(x, lut3(x), matchAmt);   // copied look from a reference
  vec3 base = x;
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
  return mix(base, x, lookAmt);
}

void main() {
  vec2 uv = vUv;
  vec3 src = texture2D(uTexSampler, uv).rgb;
  vec3 col;
  float subj = uL.y > 0.5 ? subjEdge(uv, src) : 0.0;
  if ((uP.x > 0.0 || uP.y > 0.0) && uL.y > 0.5) {
    // background: copied look, Vivid optional. Subject: can skip the copied look. Both only where they meet.
    if (subj < 0.004) col = look(src, uL.x, 1.0 - uP.y);
    else if (subj > 0.996) col = look(src, uL.x * (1.0 - uP.x), 1.0);
    else col = mix(look(src, uL.x, 1.0 - uP.y), look(src, uL.x * (1.0 - uP.x), 1.0), subj);
  } else {
    col = look(src, uL.x, 1.0);
  }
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
  // subject / background layers + depth of field (uses the AI subject mask)
  if (uL.y > 0.5) {
    float s = subj; float bg = 1.0 - s;
    col = layerTone(col, uS.x, uS.y, uS.z, s);
    col = layerTone(col, uT.x, uT.y, uT.z, bg);
    if (uL.w > 0.0 && bg > 0.01) {
      float near = 0.0;
      for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.785398;
        near += subjAt(uv + vec2(cos(a) / uF.w, sin(a)) * 0.15);
      }
      near = clamp(near / 8.0 * 2.5, 0.0, 1.0);
      float far = mix(0.6, 1.0 - near, uS.w);
      float rad = uL.w * mix(0.006, 0.03, far);
      vec3 acc = vec3(0.0); float wsum = 0.0;
      for (int i = 0; i < 16; i++) {
        float a = float(i) * 0.392699;
        vec2 dir = vec2(cos(a) / uF.w, sin(a));
        for (int j = 1; j <= 2; j++) {
          vec2 o = uv + dir * rad * float(j) * 0.5;
          float wb = 1.0 - subjAt(o) + 0.001;
          acc += texture2D(uTexSampler, o).rgb * wb; wsum += wb;
        }
      }
      vec3 blurred = layerTone(look(acc / wsum, uL.x, 1.0 - uP.y), uT.x, uT.y, uT.z, 1.0);
      col = mix(col, blurred, bg);
    }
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
