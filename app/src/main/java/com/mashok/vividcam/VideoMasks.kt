package com.mashok.vividcam

import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * One subject mask (255 = subject) for EVERY frame of a video, stored with that frame's real timestamp.
 * Masks are upright (video rotation already applied) and kept compressed, so long clips stay small in memory.
 */
class VideoMasks(val w: Int, val h: Int, private val pts: LongArray, private val packed: List<ByteArray>, private val durationUs: Long) {
    val size get() = pts.size
    private val gap = if (pts.size > 1) (pts.last() - pts.first()) / (pts.size - 1) else 33_333L

    fun ptsAt(i: Int) = pts[i]

    /** The mask that belongs to the frame shown at this time (nearest timestamp). */
    fun indexAt(timeUs: Long): Int {
        var t = timeUs
        if (t >= 500_000_000_000L) t -= 1_000_000_000_000L          // ExoPlayer's renderer offset
        val dur = if (VideoFx.periodUs > 0) VideoFx.periodUs else durationUs
        if (dur > 0 && (t < 0 || t > pts.last() + gap)) t = ((t % dur) + dur) % dur     // the preview loops
        val k = pts.binarySearch(t)
        if (k >= 0) return k
        val hi = -k - 1
        if (hi <= 0) return 0
        if (hi >= pts.size) return pts.size - 1
        return if (t - pts[hi - 1] <= pts[hi] - t) hi - 1 else hi
    }

    fun mask(i: Int): ByteArray {
        val out = ByteArray(w * h)
        val inf = Inflater()
        try { inf.setInput(packed[i]); var n = 0; while (n < out.size && !inf.finished()) { val r = inf.inflate(out, n, out.size - n); if (r == 0) break; n += r } } finally { inf.end() }
        return out
    }

    companion object {
        fun pack(m: ByteArray): ByteArray {
            val d = Deflater(Deflater.BEST_SPEED)
            try {
                d.setInput(m); d.finish()
                val buf = ByteArray(m.size + 1024); var n = 0
                while (!d.finished()) { val r = d.deflate(buf, n, buf.size - n); if (r == 0) break; n += r }
                return buf.copyOf(n)
            } finally { d.end() }
        }
    }
}

/** Shared state for the video effect (set by the editor, read every frame by the shader). */
object VideoFx {
    @Volatile var masks: VideoMasks? = null
    /** Exact length of one preview loop, from the player. */
    @Volatile var periodUs = 0L
    /** Raw time of the last drawn frame (for tests). */
    @Volatile var lastTimeUs = 0L
}
