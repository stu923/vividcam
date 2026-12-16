package com.mashok.vividcam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * "Copy the look": learns the light & colour of a reference photo/video and builds a colour table (3D LUT)
 * that moves the current photo/video toward it. Works on brightness (tone curve) and on the colour of
 * shadows, midtones and highlights separately, so cinematic grades (teal shadows, warm highlights...) copy over.
 */
object ToneMatch {
    const val N = 33

    /** Current matched look, shared by photo and video editors. */
    @Volatile var lut: FloatArray? = null
    @Volatile var glBytes: ByteArray? = null
    @Volatile var version = 0
    @Volatile var label = ""

    fun clear() { lut = null; glBytes = null; version++; label = "" }

    // --- colour space helpers (YCbCr, full range)
    private fun y(r: Float, g: Float, b: Float) = 0.299f * r + 0.587f * g + 0.114f * b
    private fun cb(r: Float, g: Float, b: Float) = -0.168736f * r - 0.331264f * g + 0.5f * b
    private fun cr(r: Float, g: Float, b: Float) = 0.5f * r - 0.418688f * g - 0.081312f * b

    private class Stats(px: IntArray) {
        val quant = FloatArray(101)            // luminance percentiles
        val meanCb = FloatArray(3); val meanCr = FloatArray(3)   // per zone: shadows, mids, highlights
        val stdC = FloatArray(3)
        init {
            val ys = FloatArray(px.size)
            val sw = FloatArray(3); val sCb = FloatArray(3); val sCr = FloatArray(3); val sC2 = FloatArray(3)
            for (i in px.indices) {
                val c = px[i]
                val r = ((c shr 16) and 255) / 255f; val g = ((c shr 8) and 255) / 255f; val b = (c and 255) / 255f
                val Y = y(r, g, b); ys[i] = Y
                val Cb = cb(r, g, b); val Cr = cr(r, g, b)
                val w = zoneWeights(Y)
                for (z in 0..2) {
                    sw[z] += w[z]; sCb[z] += w[z] * Cb; sCr[z] += w[z] * Cr; sC2[z] += w[z] * (Cb * Cb + Cr * Cr)
                }
            }
            ys.sort()
            for (q in 0..100) quant[q] = ys[min(ys.size - 1, (q / 100f * (ys.size - 1)).toInt())]
            for (z in 0..2) {
                val ww = max(sw[z], 1e-3f)
                meanCb[z] = sCb[z] / ww; meanCr[z] = sCr[z] / ww
                val v = sC2[z] / ww - meanCb[z] * meanCb[z] - meanCr[z] * meanCr[z]
                stdC[z] = sqrt(max(v, 1e-6f))
            }
        }
    }

    private fun zoneWeights(Y: Float): FloatArray {
        val s = exp(-((Y - 0.15f) / 0.18f).let { it * it })
        val m = exp(-((Y - 0.5f) / 0.2f).let { it * it })
        val h = exp(-((Y - 0.85f) / 0.18f).let { it * it })
        val t = s + m + h + 1e-6f
        return floatArrayOf(s / t, m / t, h / t)
    }

    private fun pixels(bmp: Bitmap): IntArray {
        val s = 400f / max(bmp.width, bmp.height)
        val b = if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return px
    }

    /** Builds the colour table that makes [target] look like [reference]. */
    fun build(target: Bitmap, reference: Bitmap): FloatArray {
        val t = Stats(pixels(target)); val r = Stats(pixels(reference))
        val lut = FloatArray(N * N * N * 3)
        var k = 0
        for (bi in 0 until N) for (gi in 0 until N) for (ri in 0 until N) {
            val R = ri / (N - 1f); val G = gi / (N - 1f); val B = bi / (N - 1f)
            val Y = y(R, G, B); var Cb = cb(R, G, B); var Cr = cr(R, G, B)
            // tone: map this brightness's percentile in the target to the same percentile in the reference
            var q = 0
            while (q < 100 && t.quant[q + 1] < Y) q++
            val span = max(t.quant[min(q + 1, 100)] - t.quant[q], 1e-4f)
            val f = ((Y - t.quant[q]) / span).coerceIn(0f, 1f)
            val yMatched = r.quant[q] + (r.quant[min(q + 1, 100)] - r.quant[q]) * f
            val Yn = Y + (yMatched - Y) * 0.85f          // keep a little of the original so it never looks broken
            // colour: per zone, move the colour cast and spread toward the reference
            val w = zoneWeights(Y)
            var dCb = 0f; var dCr = 0f; var scale = 0f
            for (z in 0..2) {
                dCb += w[z] * (r.meanCb[z] - t.meanCb[z]); dCr += w[z] * (r.meanCr[z] - t.meanCr[z])
                scale += w[z] * (r.stdC[z] / t.stdC[z]).coerceIn(0.5f, 1.8f)
            }
            Cb = Cb * scale + dCb; Cr = Cr * scale + dCr
            lut[k++] = (Yn + 1.402f * Cr).coerceIn(0f, 1f)
            lut[k++] = (Yn - 0.344136f * Cb - 0.714136f * Cr).coerceIn(0f, 1f)
            lut[k++] = (Yn + 1.772f * Cb).coerceIn(0f, 1f)
        }
        return lut
    }

    /** Packs the table as an RGBA texture: width N*N (x = b*N + r), height N (y = g). */
    fun toGl(lut: FloatArray): ByteArray {
        val out = ByteArray(N * N * N * 4)
        for (b in 0 until N) for (g in 0 until N) for (r in 0 until N) {
            val src = ((b * N + g) * N + r) * 3
            val dst = (g * (N * N) + b * N + r) * 4
            out[dst] = (lut[src] * 255f + 0.5f).toInt().toByte()
            out[dst + 1] = (lut[src + 1] * 255f + 0.5f).toInt().toByte()
            out[dst + 2] = (lut[src + 2] * 255f + 0.5f).toInt().toByte()
            out[dst + 3] = 255.toByte()
        }
        return out
    }

    fun set(newLut: FloatArray, name: String) {
        lut = newLut; glBytes = toGl(newLut); label = name; version++
    }

    /** Applies the table to one colour (trilinear). */
    fun lookup(l: FloatArray, r: Float, g: Float, b: Float, out: FloatArray) {
        val S = N - 1
        val fr = r.coerceIn(0f, 1f) * S; val fg = g.coerceIn(0f, 1f) * S; val fb = b.coerceIn(0f, 1f) * S
        val r0 = min(fr.toInt(), S - 1); val g0 = min(fg.toInt(), S - 1); val b0 = min(fb.toInt(), S - 1)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        for (ch in 0..2) {
            fun at(x: Int, y: Int, z: Int) = l[((z * N + y) * N + x) * 3 + ch]
            val c0 = (at(r0, g0, b0) * (1 - dr) + at(r0 + 1, g0, b0) * dr) * (1 - dg) + (at(r0, g0 + 1, b0) * (1 - dr) + at(r0 + 1, g0 + 1, b0) * dr) * dg
            val c1 = (at(r0, g0, b0 + 1) * (1 - dr) + at(r0 + 1, g0, b0 + 1) * dr) * (1 - dg) + (at(r0, g0 + 1, b0 + 1) * (1 - dr) + at(r0 + 1, g0 + 1, b0 + 1) * dr) * dg
            out[ch] = c0 * (1 - db) + c1 * db
        }
    }

    /** Loads a still from a photo, or the middle frame of a video. */
    fun loadStill(ctx: Context, uri: Uri): Bitmap? = runCatching {
        val type = ctx.contentResolver.getType(uri) ?: ""
        if (type.startsWith("video")) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, uri)
                val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                mmr.getFrameAtTime(dur * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally { mmr.release() }
        } else {
            val o = BitmapFactory.Options().apply { inSampleSize = 4 }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        }
    }.getOrNull()
}
