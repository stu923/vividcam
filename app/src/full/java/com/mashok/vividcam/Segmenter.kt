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

