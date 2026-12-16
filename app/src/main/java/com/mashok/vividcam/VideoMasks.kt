package com.mashok.vividcam

/** Subject masks for a video, one small greyscale image per sampled frame (255 = subject). */
class VideoMasks(
    val w: Int, val h: Int,
    val frames: List<ByteArray>,
    val masksPerSecond: Float,
    val durationUs: Long,
    val rotation: Int,          // video rotation metadata (0/90/180/270)
) {
    fun indexAt(timeUs: Long): Int {
        if (frames.isEmpty()) return 0
        var t = timeUs
        if (t > 100_000_000_000L) t -= 1_000_000_000_000L          // ExoPlayer's renderer offset
        if (durationUs > 0) t = ((t % durationUs) + durationUs) % durationUs
        return ((t / 1_000_000.0) * masksPerSecond).toInt().coerceIn(0, frames.size - 1)
    }
}

/** Shared state for the video effect (set by the editor, read every frame by the shader). */
object VideoFx {
    @Volatile var masks: VideoMasks? = null
}
