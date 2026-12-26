package com.mashok.vividcam

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Finds the subject in every few frames of a video (about 12 per second) with the on-phone AI. */
object VideoMaskBuilder {
    const val AVAILABLE = true
    private const val MASK_SIDE = 288

    private fun segmenter(ctx: Context, model: String) = ImageSegmenter.createFromOptions(ctx,
        ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(model).build())
            .setRunningMode(RunningMode.IMAGE)
            .setOutputConfidenceMasks(true)
            .setOutputCategoryMask(false)
            .build())

    /** Background confidence (channel 0) turned into a subject mask of size w x h. */
    private fun subject(seg: ImageSegmenter, bmp: Bitmap): FloatArray? {
        val res = seg.segment(BitmapImageBuilder(bmp).build())
        val m = res.confidenceMasks().orElse(null)?.firstOrNull() ?: return null
        val buf = ByteBufferExtractor.extract(m).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val arr = FloatArray(buf.remaining()); buf.get(arr)
        val bg = if (m.width != bmp.width || m.height != bmp.height) Masks.resize(arr, m.width, m.height, bmp.width, bmp.height) else arr
        return FloatArray(bg.size) { 1f - bg[it] }
    }

    fun build(ctx: Context, uri: Uri, progress: (Int) -> Unit): VideoMasks? = runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return@runCatching null
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val count = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
            // more masks per second on short clips, fewer on long ones so memory stays sane
            val perSec = if (durMs > 30000) 8f else 12f
            val samples = max(1, (durMs / 1000f * perSec).roundToInt())
            var seg: ImageSegmenter? = null
            var w = 0; var h = 0
            val frames = ArrayList<ByteArray>(samples)
            try {
                for (i in 0 until samples) {
                    val tUs = (i / perSec * 1_000_000L).toLong()
                    val frame: Bitmap? = if (count != null && count > 0) {
                        val idx = min(count - 1, (tUs / 1000.0 / durMs * count).toInt())
                        runCatching { mmr.getFrameAtIndex(idx) }.getOrNull()
                    } else null
                    val f = frame ?: mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    val s = MASK_SIDE.toFloat() / max(f.width, f.height)
                    var small = Bitmap.createScaledBitmap(f, max(1, (f.width * s).toInt()), max(1, (f.height * s).toInt()), true)
                    if (small.config != Bitmap.Config.ARGB_8888) small = small.copy(Bitmap.Config.ARGB_8888, false)
                    if (small !== f) f.recycle()
                    if (seg == null) {
                        // people -> person model, otherwise the general object model
                        val person = segmenter(ctx, "selfie_multiclass.tflite")
                        val m = subject(person, small)
                        if (m != null && m.average() > 0.03) seg = person
                        else { person.close(); seg = segmenter(ctx, "deeplab_v3.tflite") }
                    }
                    val m = subject(seg!!, small) ?: continue
                    w = small.width; h = small.height
                    frames.add(ByteArray(m.size) { (m[it].coerceIn(0f, 1f) * 255f).toInt().toByte() })
                    small.recycle()
                    progress((i + 1) * 100 / samples)
                }
            } finally { seg?.close() }
            if (frames.isEmpty()) null else VideoMasks(w, h, frames, perSec, durMs * 1000L, rot)
        } finally { mmr.release() }
    }.getOrNull()
}
