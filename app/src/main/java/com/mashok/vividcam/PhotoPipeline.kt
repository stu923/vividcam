package com.mashok.vividcam

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * CPU version of the look, used for photos. The GLSL shader in CineEffect.kt does exactly the same
 * maths for video, so photos and videos match.
 */
object PhotoPipeline {

    private fun cl(x: Float) = if (x < 0f) 0f else if (x > 1f) 1f else x
    private fun lum(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

    /** Per-pixel colour part. Writes result into out[0..2]. */
    /** bright = 0 (normal light) .. 1 (very bright scene); used by bright-light protection. */
    fun color(r0: Float, g0: Float, b0: Float, p: Params, gain: Float, out: FloatArray, bright: Float = 0f) {
        val smart = p.g(P.SMART_LIGHT)
        val calm = 1f - 0.7f * bright * smart          // how much of the "lifting" sliders survive in bright light
        fun lift(v: Float) = if (v > 0f) v * calm else v
        var r = r0 * gain; var g = g0 * gain; var b = b0 * gain

        // --- iPhone tone: khaki/orange -> greenish yellow, neutrals get an olive cast
        val yel = p.g(P.YELLOW); val olive = p.g(P.OLIVE)
        if (yel > 0f || olive > 0f) {
            val hsv = Hsv.from(cl(r), cl(g), cl(b))
            val band = exp(-((hsv[0] - 30f) / 16f).let { it * it })
            val skin = exp(-((hsv[0] - 12f) / 8f).let { it * it })
            hsv[0] += yel * (26f * band + 5f * skin)
            hsv[1] = cl(hsv[1] * (1f + yel * 0.15f * band))
            Hsv.toRgb(hsv, out); r = out[0]; g = out[1]; b = out[2]
            val neutral = cl(1f - hsv[1] * 6f) * olive * max(0.2f, min(1f, hsv[2]))
            r += neutral * -0.012f; g += neutral * 0.018f; b += neutral * -0.07f
        }

        // --- Light
        val e = 2f.pow(lift(p.g(P.EXPOSURE))); r *= e; g *= e; b *= e
        var L = lum(r, g, b)
        val bri = lift(p.g(P.BRILLIANCE))
        val bAdd = bri * 0.22f * (1 - L) * (1 - L) * L * 4f - bri * 0.12f * cl(L - 0.6f) * 2.5f
        r += bAdd; g += bAdd; b += bAdd
        L = lum(r, g, b)
        val hlT = cl((L - 0.45f) / 0.55f)
        val hl = p.g(P.HIGHLIGHTS) * 0.35f * hlT * hlT * (1 - L + 0.3f)
        val shT = cl(1 - L / 0.5f)
        val sh = lift(p.g(P.SHADOWS)) * 0.30f * shT * shT * (L + 0.15f)
        r += hl + sh; g += hl + sh; b += hl + sh
        val c = p.g(P.CONTRAST)
        if (c < 0f) {
            val k = 1 + 0.45f * c
            r = 0.5f + (r - 0.5f) * k; g = 0.5f + (g - 0.5f) * k; b = 0.5f + (b - 0.5f) * k
        } else if (c > 0f) {
            r += c * 0.35f * (r - 0.5f) * (1 - abs(2 * cl(r) - 1)) * 2
            g += c * 0.35f * (g - 0.5f) * (1 - abs(2 * cl(g) - 1)) * 2
            b += c * 0.35f * (b - 0.5f) * (1 - abs(2 * cl(b) - 1)) * 2
        }
        val gam = 1f / (1f + 0.45f * lift(p.g(P.BRIGHTNESS)))
        r = cl(r).pow(gam); g = cl(g).pow(gam); b = cl(b).pow(gam)
        val bp = p.g(P.BLACK_POINT) * 0.08f
        r = cl((r - bp) / (1 - bp)); g = cl((g - bp) / (1 - bp)); b = cl((b - bp) / (1 - bp))

        // --- Colour
        L = lum(r, g, b)
        var cr = r - L; var cg = g - L; var cb = b - L
        val sat = max(abs(cr), max(abs(cg), abs(cb)))
        val k = (1 + lift(p.g(P.SATURATION)) * (1f - 0.3f * bright * smart)) * (1 + p.g(P.VIBRANCE) * 0.9f * cl(1 - sat * 4))
        r = L + cr * k; g = L + cg * k; b = L + cb * k
        val w = p.g(P.WARMTH); r *= 1 + 0.12f * w; g *= 1 + 0.02f * w; b *= 1 - 0.14f * w
        val t = p.g(P.TINT); r *= 1 + 0.04f * t; g *= 1 - 0.08f * t; b *= 1 + 0.04f * t
        r = cl(r); g = cl(g); b = cl(b)

        // --- Vivid (measured from the iPhone)
        val v = p.g(P.VIVID)
        if (v > 0f) {
            L = lum(r, g, b)
            cr = r - L; cg = g - L; cb = b - L
            val cv = VividModel.curve
            val Ln = ((((cv[0] * L + cv[1]) * L + cv[2]) * L + cv[3]) * L + cv[4]) * L + cv[5]
            val s2 = max(abs(cr), max(abs(cg), abs(cb)))
            val gs = VividModel.SAT0 + VividModel.SAT_L * L + VividModel.VIB * cl((0.25f - s2) * 4f)
            val m = exp(-((L - 0.5f) / 0.25f).let { it * it })
            val vr = cl(Ln + cr * gs + m * VividModel.mid[0])
            val vg = cl(Ln + cg * gs + m * VividModel.mid[1])
            val vb = cl(Ln + cb * gs + m * VividModel.mid[2])
            r += (vr - r) * v; g += (vg - g) * v; b += (vb - b) * v
        }

        // --- Film fade (lifted blacks)
        val f = p.g(P.FADE) * 0.10f
        r = f + r * (1 - f); g = f + g * (1 - f); b = f + b * (1 - f)

        // --- Highlight roll-off: soft shoulder instead of blown whites (stronger in bright scenes)
        val ro = smart * (0.4f + 0.6f * bright)
        if (ro > 0f) { r = shoulder(r, ro); g = shoulder(g, ro); b = shoulder(b, ro) }
        out[0] = r; out[1] = g; out[2] = b
    }

    fun shoulder(x: Float, amount: Float): Float {
        if (x <= 0.8f) return x
        val s = 0.8f + 0.2f * (1f - exp(-(x - 0.8f) / 0.2f)) / (1f - exp(-1f))   // maps 1 -> 1, softer approach
        val soft = 0.8f + 0.2f * (1f - exp(-(x - 0.8f) / 0.2f))                // maps 1 -> ~0.93
        return x + ((s * 0.5f + soft * 0.5f) - x) * amount
    }

    const val LUT_N = 33

    /**
     * matchMul scales the copied look (1 = full, 0 = none).
     * lookAmt blends the Vivid look + sliders in (1 = full, 0 = leave the colour as it is).
     */
    fun buildLut(p: Params, gain: Float, bright: Float, matchMul: Float = 1f, lookAmt: Float = 1f): FloatArray {
        val lut = FloatArray(LUT_N * LUT_N * LUT_N * 3)
        val out = FloatArray(3); val S = (LUT_N - 1).toFloat()
        val match = ToneMatch.lut; val ms = p.g(P.MATCH) * matchMul
        var k = 0
        for (b in 0 until LUT_N) for (g in 0 until LUT_N) for (r in 0 until LUT_N) {
            var rr = r / S; var gg = g / S; var bb = b / S
            if (match != null && ms > 0f) {     // copied look first (same grid as ToneMatch, so exact)
                val m = ((b * LUT_N + g) * LUT_N + r) * 3
                rr += (match[m] - rr) * ms; gg += (match[m + 1] - gg) * ms; bb += (match[m + 2] - bb) * ms
            }
            color(rr, gg, bb, p, gain, out, bright)
            if (lookAmt >= 1f) { lut[k++] = out[0]; lut[k++] = out[1]; lut[k++] = out[2] }
            else {
                lut[k++] = rr + (out[0] - rr) * lookAmt
                lut[k++] = gg + (out[1] - gg) * lookAmt
                lut[k++] = bb + (out[2] - bb) * lookAmt
            }
        }
        return lut
    }

    /** Median luminance 0..1 */
    fun median(px: IntArray): Float {
        val hist = IntArray(256)
        var i = 0
        while (i < px.size) {
            val c = px[i]
            val l = (0.2126f * ((c shr 16) and 255) + 0.7152f * ((c shr 8) and 255) + 0.0722f * (c and 255)).toInt()
            hist[min(255, l)]++
            i += 7
        }
        val total = hist.sum(); var acc = 0
        for (j in 0..255) { acc += hist[j]; if (acc >= total / 2) return j / 255f }
        return 0.5f
    }

    fun autoGain(px: IntArray, amount: Float): Float {
        if (amount <= 0f) return 1f
        val hist = IntArray(256)
        var i = 0
        while (i < px.size) {
            val c = px[i]
            val l = (0.2126f * ((c shr 16) and 255) + 0.7152f * ((c shr 8) and 255) + 0.0722f * (c and 255)).toInt()
            hist[min(255, l)]++
            i += 7
        }
        val total = hist.sum(); var acc = 0; var med = 128
        for (j in 0..255) { acc += hist[j]; if (acc >= total / 2) { med = j; break } }
        val m = max(med / 255f, 0.001f)
        val gain = (0.40f / m).pow(0.8f).coerceIn(0.75f, 1.25f)
        return 1f + (gain - 1f) * amount
    }

    fun process(src: Bitmap, p: Params, masks: Masks? = null): Bitmap {
        val w = src.width; val h = src.height; val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val gain = autoGain(px, p.g(P.AUTO_LIGHT))
        val R = FloatArray(n); val G = FloatArray(n); val B = FloatArray(n)
        // Colour part baked into a 33x33x33 table once, then looked up per pixel (fast)
        val med = median(px)
        val bright = cl((med * gain - 0.45f) / 0.25f)
        // Subject / background split: the copied look can stay off the subject, and the
        // Vivid look can be put on the subject only. Two tables, mixed with the AI mask.
        val mbo = p.g(P.MATCH_BG_ONLY); val lso = p.g(P.LOOK_SUBJ_ONLY)
        val splitMask = if (masks != null && (mbo > 0f || lso > 0f)) masks.resized(w, h).subject else null
        val lut = buildLut(p, gain, bright, 1f, 1f - lso)
        val lut2 = if (splitMask != null) buildLut(p, gain, bright, 1f - mbo, 1f) else null
        val S = LUT_N - 1
        for (i in 0 until n) {
            val c = px[i]
            val fr = ((c shr 16) and 255) * S / 255f; val fg = ((c shr 8) and 255) * S / 255f; val fb = (c and 255) * S / 255f
            val r0 = min(fr.toInt(), S - 1); val g0 = min(fg.toInt(), S - 1); val b0 = min(fb.toInt(), S - 1)
            val dr = fr - r0; val dg = fg - g0; val db = fb - b0
            val N = LUT_N
            val i000 = ((b0 * N + g0) * N + r0) * 3
            val sx = 3; val sy = N * 3; val sz = N * N * 3
            val w000 = (1 - dr) * (1 - dg) * (1 - db); val w100 = dr * (1 - dg) * (1 - db)
            val w010 = (1 - dr) * dg * (1 - db); val w110 = dr * dg * (1 - db)
            val w001 = (1 - dr) * (1 - dg) * db; val w101 = dr * (1 - dg) * db
            val w011 = (1 - dr) * dg * db; val w111 = dr * dg * db
            val sm = splitMask?.get(i) ?: 0f
            for (ch in 0..2) {
                val o = i000 + ch
                var v = lut[o] * w000 + lut[o + sx] * w100 + lut[o + sy] * w010 + lut[o + sx + sy] * w110 +
                    lut[o + sz] * w001 + lut[o + sx + sz] * w101 + lut[o + sy + sz] * w011 + lut[o + sx + sy + sz] * w111
                if (lut2 != null && sm > 0.002f) {
                    val v2 = lut2[o] * w000 + lut2[o + sx] * w100 + lut2[o + sy] * w010 + lut2[o + sx + sy] * w110 +
                        lut2[o + sz] * w001 + lut2[o + sx + sz] * w101 + lut2[o + sy + sz] * w011 + lut2[o + sx + sy + sz] * w111
                    v += (v2 - v) * sm
                }
                when (ch) { 0 -> R[i] = v; 1 -> G[i] = v; else -> B[i] = v }
            }
        }

        val big = max(w, h)
        val Lf = FloatArray(n) { lum(R[it], G[it], B[it]) }

        // --- Detail: definition (local contrast) + sharpness, on luminance only (no colour halos)
        val def = p.g(P.DEFINITION); val shp = p.g(P.SHARPNESS)
        if (def > 0f || shp > 0f) {
            val bD = if (def > 0f) boxBlur(Lf, w, h, max(1, big / 60)) else null
            val bS = if (shp > 0f) boxBlur(Lf, w, h, max(1, big / 1000)) else null
            for (i in 0 until n) {
                var d = 0f
                if (bD != null) d += (Lf[i] - bD[i]) * def * 0.6f
                if (bS != null) d += (Lf[i] - bS[i]) * shp * 1.2f
                // no white halos / silver hair: limit the boost and calm it in bright areas
                d = d.coerceIn(-0.07f, 0.05f) * (1f - 0.6f * cl((Lf[i] - 0.75f) / 0.25f))
                R[i] += d; G[i] += d; B[i] += d
            }
        }

        // --- Bloom & halation (glow from bright areas)
        val bloom = p.g(P.BLOOM); val hal = p.g(P.HALATION)
        if (bloom > 0f || hal > 0f) {
            val bright = FloatArray(n) { cl((Lf[it] - 0.7f) / 0.3f) }
            val gB = if (bloom > 0f) boxBlur(bright, w, h, max(2, big / 30)) else null
            val gH = if (hal > 0f) boxBlur(bright, w, h, max(2, big / 70)) else null
            for (i in 0 until n) {
                if (gB != null) {
                    val s = gB[i] * bloom * 0.6f
                    R[i] = 1 - (1 - cl(R[i])) * (1 - s); G[i] = 1 - (1 - cl(G[i])) * (1 - s); B[i] = 1 - (1 - cl(B[i])) * (1 - s)
                }
                if (gH != null) {
                    val s = gH[i] * hal * 0.5f
                    R[i] = 1 - (1 - cl(R[i])) * (1 - s); G[i] = 1 - (1 - cl(G[i])) * (1 - s * 0.35f); B[i] = 1 - (1 - cl(B[i])) * (1 - s * 0.12f)
                }
            }
        }

        // --- AI layers: subject / face / hair / clothes / background + depth of field
        if (masks != null) Layers.apply(R, G, B, w, h, p, masks)

        // --- Vignette, grain, cinema bars, pack
        val vig = p.g(P.VIGNETTE); val grain = p.g(P.GRAIN)
        val rnd = Random(7)
        val bars = p.g(P.LETTERBOX) > 0.5f
        val barH = if (!bars) 0 else if (w >= h) max(0, ((h - w / 2.39f) / 2f).toInt()) else (h * 0.08f).toInt()
        val outPx = IntArray(n)
        for (y in 0 until h) {
            val dy = (y - h / 2f) / (h / 2f)
            for (x in 0 until w) {
                val i = y * w + x
                if (y < barH || y >= h - barH) { outPx[i] = 0xFF000000.toInt(); continue }
                var m = 1f
                if (vig > 0f) {
                    val dx = (x - w / 2f) / (w / 2f)
                    val d = sqrt(dx * dx + dy * dy)
                    m = 1f - vig * 0.5f * cl(d - 0.5f).pow(1.4f)
                }
                var nz = 0f
                if (grain > 0f) nz = (rnd.nextFloat() + rnd.nextFloat() - 1f) * grain * 0.08f
                val r = (cl(R[i] * m + nz) * 255f + 0.5f).toInt()
                val g = (cl(G[i] * m + nz) * 255f + 0.5f).toInt()
                val b = (cl(B[i] * m + nz) * 255f + 0.5f).toInt()
                outPx[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(outPx, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Fast separable box blur, 2 passes (close to a Gaussian). */
    fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val a = src.copyOf(); val tmp = FloatArray(src.size); val div = 1f / (2 * r + 1)
        repeat(2) {
            for (y in 0 until h) {
                val o = y * w; var acc = 0f
                for (x in -r..r) acc += a[o + x.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    tmp[o + x] = acc * div
                    acc += a[o + min(x + r + 1, w - 1)] - a[o + max(x - r, 0)]
                }
            }
            for (x in 0 until w) {
                var acc = 0f
                for (y in -r..r) acc += tmp[y.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    a[y * w + x] = acc * div
                    acc += tmp[min(y + r + 1, h - 1) * w + x] - tmp[max(y - r, 0) * w + x]
                }
            }
        }
        return a
    }
}

object Hsv {
    /** h in degrees, s, v in 0..1 */
    fun from(r: Float, g: Float, b: Float): FloatArray {
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn + 1e-6f
        var h = when (mx) {
            r -> ((g - b) / d) % 6f
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        if (h < 0f) h += 360f
        val s = if (mx > 0f) (mx - mn) / (mx + 1e-6f) else 0f
        return floatArrayOf(h, s, mx)
    }

    fun toRgb(hsv: FloatArray, out: FloatArray) {
        var h = hsv[0] % 360f; if (h < 0f) h += 360f
        val s = hsv[1]; val v = hsv[2]
        val c = v * s; val hp = h / 60f; val x = c * (1 - abs(hp % 2f - 1))
        val (r1, g1, b1) = when {
            hp < 1 -> Triple(c, x, 0f)
            hp < 2 -> Triple(x, c, 0f)
            hp < 3 -> Triple(0f, c, x)
            hp < 4 -> Triple(0f, x, c)
            hp < 5 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = v - c
        out[0] = r1 + m; out[1] = g1 + m; out[2] = b1 + m
    }
}
