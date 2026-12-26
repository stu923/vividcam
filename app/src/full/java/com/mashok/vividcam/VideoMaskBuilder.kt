package com.mashok.vividcam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max

/**
 * Finds the subject in a video with the on-phone AI and gives every frame its own mask, tied to the frame's
 * real timestamp. Fast phones run the AI on every frame; slower ones on every 2nd-3rd frame (never more than
 * 0.1 s apart) and the masks in between follow the movement of the picture.
 */
object VideoMaskBuilder {
    const val AVAILABLE = true
    private const val SIDE = 288
    private const val TAG = "VideoMask"
    /** Replaces the AI in emulator tests (emulators cannot run it). */
    internal var testAi: ((Bitmap) -> ByteArray)? = null

    private class Frame(val pts: Long, val luma: ByteArray)

    private class Ai(val ctx: Context) {
        var seg: ImageSegmenter? = null
        private fun open(model: String) = ImageSegmenter.createFromOptions(ctx,
            ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(model).build())
                .setRunningMode(RunningMode.IMAGE).setOutputConfidenceMasks(true).setOutputCategoryMask(false).build())

        private fun run(s: ImageSegmenter, bmp: Bitmap): FloatArray {
            val m = s.segment(BitmapImageBuilder(bmp).build()).confidenceMasks().get().first()   // 0 = background
            val buf = ByteBufferExtractor.extract(m).order(ByteOrder.nativeOrder()).asFloatBuffer()
            val arr = FloatArray(buf.remaining()); buf.get(arr)
            val bg = if (m.width != bmp.width || m.height != bmp.height) Masks.resize(arr, m.width, m.height, bmp.width, bmp.height) else arr
            return FloatArray(bg.size) { 1f - bg[it] }
        }

        fun mask(bmp: Bitmap): ByteArray {
            testAi?.let { return it(bmp) }
            var s = seg
            var r: FloatArray? = null
            if (s == null) {        // people -> person model, otherwise the general object model
                s = open("selfie_multiclass.tflite")
                r = run(s, bmp)
                if (r.average() <= 0.03) { s.close(); s = open("deeplab_v3.tflite"); r = null }
                seg = s
            }
            val v = r ?: run(s!!, bmp)
            return ByteArray(v.size) { (v[it].coerceIn(0f, 1f) * 255f).toInt().toByte() }
        }
        fun close() { seg?.close(); seg = null }
    }

    /** Receives every frame in order, decides which ones the AI looks at, and fills in the rest. */
    private class Collector(val ai: Ai, val forcedStride: Int) {
        var w = 0; var h = 0
        val pts = ArrayList<Long>(); val packed = ArrayList<ByteArray>()
        private val waiting = ArrayList<Frame>()
        private var keyA: Frame? = null; private var maskA: ByteArray? = null
        private var n = 0; private var nextKey = 0; private var stride = 1

        fun add(pt: Long, argb: IntArray, luma: ByteArray, fw: Int, fh: Int) {
            if (pts.isNotEmpty() && pt <= (waiting.lastOrNull()?.pts ?: pts.last())) return
            w = fw; h = fh
            val f = Frame(pt, luma)
            if (n == nextKey) {
                val bmp = Bitmap.createBitmap(argb, fw, fh, Bitmap.Config.ARGB_8888)
                val t0 = SystemClock.elapsedRealtime()
                val m = ai.mask(bmp)
                val ms = SystemClock.elapsedRealtime() - t0
                bmp.recycle()
                flush(f, m)
                if (n == 2) {       // first run is a warm-up, so judge the speed on the third
                    val frameUs = (pt - pts[0]) / 2f
                    val widest = max(1, (100_000f / frameUs).toInt())
                    stride = if (forcedStride > 0) forcedStride else ceil(ms * 1000f / frameUs / 2.5f).toInt().coerceIn(1, widest)
                    Log.i(TAG, "AI ${ms}ms per frame, frame gap ${frameUs / 1000}ms, AI on every $stride frame(s)")
                }
                nextKey = n + stride
            } else waiting.add(f)
            n++
        }

        private fun flush(b: Frame?, mb: ByteArray?) {
            val a = keyA; val ma = maskA
            if (a != null && ma != null) for (f in waiting) {
                val t = if (b == null) 0f else (f.pts - a.pts).toFloat() / (b.pts - a.pts)
                put(f.pts, MaskMotion.between(f.luma, a.luma, ma, b?.luma, mb, t, w, h))
            }
            waiting.clear()
            if (b != null && mb != null) { put(b.pts, mb); keyA = b; maskA = mb }
        }
        private fun put(p: Long, m: ByteArray) { pts.add(p); packed.add(VideoMasks.pack(m)) }
        fun finish() = flush(null, null)
    }

    /** Small upright copy of a decoded frame (colour + greyscale). */
    private fun shrink(img: Image, rot: Int, out: (IntArray, ByteArray, Int, Int) -> Unit) {
        val c = img.cropRect; val sw = c.width(); val sh = c.height()
        val turned = rot == 90 || rot == 270
        val uw = if (turned) sh else sw; val uh = if (turned) sw else sh
        val s = SIDE.toFloat() / max(uw, uh)
        val w = max(32, (uw * s).toInt()); val h = max(32, (uh * s).toInt())
        val yp = img.planes[0]; val up = img.planes[1]; val vp = img.planes[2]
        val yb = yp.buffer; val ub = up.buffer; val vb = vp.buffer
        val hi = if (img.format == ImageFormat.YCBCR_P010) 1 else 0        // 10-bit video: use the top 8 bits
        val argb = IntArray(w * h); val luma = ByteArray(w * h)
        val step = max(1, (0.5f / s).toInt())
        for (y in 0 until h) for (x in 0 until w) {
            val ux = ((x + 0.5f) * uw / w).toInt(); val uy = ((y + 0.5f) * uh / h).toInt()
            val sx0: Int; val sy0: Int
            when (rot) {
                90 -> { sx0 = uy; sy0 = sh - 1 - ux }
                180 -> { sx0 = sw - 1 - ux; sy0 = sh - 1 - uy }
                270 -> { sx0 = sw - 1 - uy; sy0 = ux }
                else -> { sx0 = ux; sy0 = uy }
            }
            val px = c.left + sx0; val py = c.top + sy0
            val px2 = if (sx0 + step < sw) px + step else px; val py2 = if (sy0 + step < sh) py + step else py
            fun lum(a: Int, b: Int) = yb.get(b * yp.rowStride + a * yp.pixelStride + hi).toInt() and 255
            val Y = (lum(px, py) + lum(px2, py) + lum(px, py2) + lum(px2, py2)) / 4
            val U = (ub.get((py / 2) * up.rowStride + (px / 2) * up.pixelStride + hi).toInt() and 255) - 128
            val V = (vb.get((py / 2) * vp.rowStride + (px / 2) * vp.pixelStride + hi).toInt() and 255) - 128
            val yy = 1.164f * (Y - 16)
            val r = (yy + 1.793f * V).toInt().coerceIn(0, 255); val g = (yy - 0.213f * U - 0.533f * V).toInt().coerceIn(0, 255); val b = (yy + 2.112f * U).toInt().coerceIn(0, 255)
            argb[y * w + x] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            luma[y * w + x] = Y.toByte()
        }
        out(argb, luma, w, h)
    }

    private fun MediaFormat.int(k: String, d: Int) = if (containsKey(k)) getInteger(k) else d

    private fun decode(ctx: Context, uri: Uri, col: Collector, rot: Int, progress: (Long) -> Unit) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val mc = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = mc
            mc.configure(fmt, null, null, 0); mc.start()
            val info = MediaCodec.BufferInfo(); var fed = false; var done = false
            var idleSince = SystemClock.elapsedRealtime()
            while (!done) {
                if (Thread.interrupted()) throw InterruptedException()
                if (!fed) {
                    val i = mc.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val n = ex.readSampleData(mc.getInputBuffer(i)!!, 0)
                        if (n < 0) { mc.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { mc.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = mc.dequeueOutputBuffer(info, 5000)
                if (o >= 0) {
                    idleSince = SystemClock.elapsedRealtime()
                    if (info.size > 0 && info.presentationTimeUs >= 0) {
                        val img = mc.getOutputImage(o) ?: error("decoder gives no image")
                        img.use { shrink(it, rot) { argb, luma, w, h -> col.add(info.presentationTimeUs, argb, luma, w, h) } }
                        progress(info.presentationTimeUs)
                    }
                    mc.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                } else if (SystemClock.elapsedRealtime() - idleSince > 10_000) error("decoder stalled")
            }
            col.finish()
        } finally { runCatching { codec?.stop() }; runCatching { codec?.release() }; ex.release() }
    }

    /** Slow but safe route for videos whose decoder does not hand out readable frames. */
    private fun decodeSlow(ctx: Context, uri: Uri, mmr: MediaMetadataRetriever, col: Collector, progress: (Long) -> Unit) {
        val times = ArrayList<Long>()
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            ex.selectTrack((0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") })
            while (ex.sampleTime >= 0) { times.add(ex.sampleTime); if (!ex.advance()) break }
        } finally { ex.release() }
        times.sort()
        for (t in times) {
            if (Thread.interrupted()) throw InterruptedException()
            val f = mmr.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val s = SIDE.toFloat() / max(f.width, f.height)
            val w = max(32, (f.width * s).toInt()); val h = max(32, (f.height * s).toInt())
            val soft = if (f.config == Bitmap.Config.ARGB_8888) f else f.copy(Bitmap.Config.ARGB_8888, false)
            val small = Bitmap.createScaledBitmap(soft, w, h, true)
            val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
            col.add(t, px, ByteArray(px.size) { val c = px[it]; ((((c shr 16) and 255) * 54 + ((c shr 8) and 255) * 183 + (c and 255) * 19) shr 8).toByte() }, w, h)
            progress(t)
        }
        col.finish()
    }

    fun build(ctx: Context, uri: Uri, forcedStride: Int = 0, progress: (Int) -> Unit): VideoMasks? {
        val mmr = MediaMetadataRetriever()
        val ai = Ai(ctx)
        try {
            mmr.setDataSource(ctx, uri)
            val durUs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null) * 1000L
            val rot = ((mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) + 360) % 360
            var last = -1
            val report = { t: Long -> val p = (t * 100 / max(1L, durUs)).toInt().coerceIn(0, 100); if (p != last) { last = p; progress(p) } }
            var col = Collector(ai, forcedStride)
            try { decode(ctx, uri, col, rot, report) }
            catch (e: InterruptedException) { throw e }
            catch (e: Exception) {
                Log.w(TAG, "fast route failed, using the slow one", e)
                col = Collector(ai, forcedStride); decodeSlow(ctx, uri, mmr, col, report)
            }
            return if (col.pts.isEmpty()) null else VideoMasks(col.w, col.h, col.pts.toLongArray(), col.packed, durUs)
        } catch (e: Exception) {
            Log.w(TAG, "no masks", e)
            return null
        } finally { ai.close(); mmr.release() }
    }
}
