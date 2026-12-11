package com.mashok.vividcam

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** Soft masks (0..1), one value per pixel of a w x h image. */
class Masks(
    val w: Int, val h: Int,
    val subject: FloatArray,
    val face: FloatArray?, val hair: FloatArray?, val clothes: FloatArray?,
    val isPerson: Boolean,
) {
    fun resized(w2: Int, h2: Int): Masks {
        if (w2 == w && h2 == h) return this
        fun rs(a: FloatArray?) = a?.let { resize(it, w, h, w2, h2) }
        return Masks(w2, h2, rs(subject)!!, rs(face), rs(hair), rs(clothes), isPerson)
    }

    companion object {
        fun resize(src: FloatArray, w: Int, h: Int, w2: Int, h2: Int): FloatArray {
            val out = FloatArray(w2 * h2)
            val sx = (w - 1).toFloat() / max(1, w2 - 1); val sy = (h - 1).toFloat() / max(1, h2 - 1)
            for (y in 0 until h2) {
                val fy = y * sy; val y0 = fy.toInt(); val y1 = min(y0 + 1, h - 1); val dy = fy - y0
                for (x in 0 until w2) {
                    val fx = x * sx; val x0 = fx.toInt(); val x1 = min(x0 + 1, w - 1); val dx = fx - x0
                    val a = src[y0 * w + x0] * (1 - dx) + src[y0 * w + x1] * dx
                    val b = src[y1 * w + x0] * (1 - dx) + src[y1 * w + x1] * dx
                    out[y * w2 + x] = a * (1 - dy) + b * dy
                }
            }
            return out
        }
    }
}

/** Finds the subject with free on-phone AI models (MediaPipe). Works offline. */
object Segmenter {
    private fun confidences(ctx: Context, model: String, bmp: Bitmap): List<FloatArray>? {
        val opts = ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(model).build())
            .setRunningMode(RunningMode.IMAGE)
            .setOutputConfidenceMasks(true)
            .setOutputCategoryMask(false)
            .build()
        val seg = ImageSegmenter.createFromOptions(ctx, opts)
        try {
            val res = seg.segment(BitmapImageBuilder(bmp).build())
            val masks: List<MPImage> = res.confidenceMasks().orElse(null) ?: return null
            return masks.map { m ->
                val buf = ByteBufferExtractor.extract(m).order(ByteOrder.nativeOrder()).asFloatBuffer()
                val arr = FloatArray(buf.remaining()); buf.get(arr)
                if (m.width != bmp.width || m.height != bmp.height) Masks.resize(arr, m.width, m.height, bmp.width, bmp.height) else arr
            }
        } finally {
            seg.close()
        }
    }

    /** Runs on a ~512px copy for speed; masks are later resized to whatever image is edited. */
    fun run(ctx: Context, src: Bitmap): Masks? = runCatching {
        val s = 512f / max(src.width, src.height)
        val bmp = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt(), (src.height * s).toInt(), true) else src
        val w = bmp.width; val h = bmp.height; val n = w * h
        // 1) person model: 0 bg, 1 hair, 2 body skin, 3 face skin, 4 clothes, 5 others
        val person = runCatching { confidences(ctx, "selfie_multiclass.tflite", bmp) }.getOrNull()
        if (person != null && person.size >= 6) {
            val subj = FloatArray(n) { 1f - person[0][it] }
            if (subj.average() > 0.03) {
                return@runCatching Masks(w, h, smooth(subj, w, h), smooth(person[3], w, h), smooth(person[1], w, h), smooth(person[4], w, h), true)
            }
        }
        // 2) any object: deeplab (0 = background)
        val any = confidences(ctx, "deeplab_v3.tflite", bmp) ?: return@runCatching null
        val subj = FloatArray(n) { 1f - any[0][it] }
        Masks(w, h, smooth(subj, w, h), null, null, null, false)
    }.getOrNull()

    private fun smooth(a: FloatArray, w: Int, h: Int) = PhotoPipeline.boxBlur(a, w, h, 1)
}

/** Applies the per-layer sliders and depth of field. */
object Layers {
    private fun cl(x: Float) = if (x < 0f) 0f else if (x > 1f) 1f else x

    fun hasEdits(p: Params) = listOf(
        P.SUBJ_LIGHT, P.SUBJ_SAT, P.SUBJ_WARMTH, P.SUBJ_CLARITY, P.FACE_LIGHT, P.FACE_WARMTH, P.FACE_SMOOTH,
        P.HAIR_LIGHT, P.CLOTH_LIGHT, P.CLOTH_SAT, P.BG_LIGHT, P.BG_SAT, P.BG_WARMTH, P.BG_BLUR, P.BG_NOISE
    ).any { p[it] != 0f }

    private fun tone(R: FloatArray, G: FloatArray, B: FloatArray, m: FloatArray, light: Float, sat: Float, warmth: Float) {
        if (light == 0f && sat == 0f && warmth == 0f) return
        val e = 2f.pow(light * 0.8f)
        for (i in R.indices) {
            val a = m[i]; if (a < 0.01f) continue
            var r = R[i] * e; var g = G[i] * e; var b = B[i] * e
            val L = 0.2126f * r + 0.7152f * g + 0.0722f * b
            r = L + (r - L) * (1 + sat); g = L + (g - L) * (1 + sat); b = L + (b - L) * (1 + sat)
            r *= 1 + 0.10f * warmth; g *= 1 + 0.02f * warmth; b *= 1 - 0.12f * warmth
            R[i] += (r - R[i]) * a; G[i] += (g - G[i]) * a; B[i] += (b - B[i]) * a
        }
    }

    fun apply(R: FloatArray, G: FloatArray, B: FloatArray, w: Int, h: Int, p: Params, raw: Masks) {
        if (!hasEdits(p)) return
        val m = raw.resized(w, h)
        val n = w * h; val big = max(w, h)
        val subj = m.subject
        val bg = FloatArray(n) { 1f - subj[it] }

        tone(R, G, B, subj, p.g(P.SUBJ_LIGHT), p.g(P.SUBJ_SAT), p.g(P.SUBJ_WARMTH))
        m.face?.let { tone(R, G, B, it, p.g(P.FACE_LIGHT), 0f, p.g(P.FACE_WARMTH)) }
        m.hair?.let { tone(R, G, B, it, p.g(P.HAIR_LIGHT), 0f, 0f) }
        m.clothes?.let { tone(R, G, B, it, p.g(P.CLOTH_LIGHT), p.g(P.CLOTH_SAT), 0f) }
        tone(R, G, B, bg, p.g(P.BG_LIGHT), p.g(P.BG_SAT), p.g(P.BG_WARMTH))

        // subject clarity (local contrast only on the subject)
        val clar = p.g(P.SUBJ_CLARITY)
        if (clar > 0f) {
            val L = FloatArray(n) { 0.2126f * R[it] + 0.7152f * G[it] + 0.0722f * B[it] }
            val bl = PhotoPipeline.boxBlur(L, w, h, max(1, big / 80))
            for (i in 0 until n) {
                val d = ((L[i] - bl[i]) * clar * 0.8f).coerceIn(-0.06f, 0.05f) * subj[i]
                R[i] += d; G[i] += d; B[i] += d
            }
        }

        // skin smoothing on the face (keeps edges: only small differences are smoothed)
        val smoothAmt = p.g(P.FACE_SMOOTH)
        val face = m.face
        if (smoothAmt > 0f && face != null) {
            val r = max(1, big / 250)
            val bR = PhotoPipeline.boxBlur(R, w, h, r); val bG = PhotoPipeline.boxBlur(G, w, h, r); val bB = PhotoPipeline.boxBlur(B, w, h, r)
            for (i in 0 until n) {
                val a = face[i] * smoothAmt * 0.8f; if (a < 0.01f) continue
                val diff = kotlin.math.abs(R[i] - bR[i]) + kotlin.math.abs(G[i] - bG[i]) + kotlin.math.abs(B[i] - bB[i])
                val keepEdges = cl(1f - (diff - 0.06f) / 0.12f)
                val k = a * keepEdges
                R[i] += (bR[i] - R[i]) * k; G[i] += (bG[i] - G[i]) * k; B[i] += (bB[i] - B[i]) * k
            }
        }

        // depth of field: background blur that grows with distance from the subject (fake 3D depth)
        val blurAmt = p.g(P.BG_BLUR)
        if (blurAmt > 0f) {
            val rNear = max(1, (big / 220f * blurAmt).toInt())
            val rFar = max(2, (big / 70f * blurAmt).toInt())
            // premultiplied blur so the subject colour does not bleed into the background
            fun bgBlur(c: FloatArray, r: Int): FloatArray {
                val num = PhotoPipeline.boxBlur(FloatArray(n) { c[it] * bg[it] }, w, h, r)
                val den = PhotoPipeline.boxBlur(bg, w, h, r)
                return FloatArray(n) { if (den[it] > 1e-3f) num[it] / den[it] else c[it] }
            }
            val depth = p.g(P.BG_DEPTH)
            // farness: 0 next to the subject, 1 far away from it
            val near = PhotoPipeline.boxBlur(subj, w, h, max(2, big / 8))
            val nR = bgBlur(R, rNear); val nG = bgBlur(G, rNear); val nB = bgBlur(B, rNear)
            val fR = bgBlur(R, rFar); val fG = bgBlur(G, rFar); val fB = bgBlur(B, rFar)
            val edge = PhotoPipeline.boxBlur(bg, w, h, max(1, big / 300))   // soft, natural edge
            for (i in 0 until n) {
                val far = cl((1f - near[i] * 2.5f)) * depth + (1f - depth) * 0.6f
                val br = nR[i] + (fR[i] - nR[i]) * far
                val bgc = nG[i] + (fG[i] - nG[i]) * far
                val bb = nB[i] + (fB[i] - nB[i]) * far
                val a = edge[i]
                R[i] += (br - R[i]) * a; G[i] += (bgc - G[i]) * a; B[i] += (bb - B[i]) * a
            }
        }

        // background grain (makes the blurred background look like a real lens/film)
        val noise = p.g(P.BG_NOISE)
        if (noise > 0f) {
            val rnd = Random(11)
            for (i in 0 until n) {
                val nz = (rnd.nextFloat() + rnd.nextFloat() - 1f) * noise * 0.06f * bg[i]
                R[i] += nz; G[i] += nz; B[i] += nz
            }
        }
    }
}
