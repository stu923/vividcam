package com.mashok.vividcam

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Moves an AI mask from one frame to another by following how the picture moved (block matching on small
 * greyscale frames). Used on slower phones, where the AI cannot look at every single frame.
 */
object MaskMotion {
    private const val B = 16

    private class Flow(val bw: Int, val bh: Int, val dx: FloatArray, val dy: FloatArray)

    /** For each block of [to]: where the same content is in [from]. */
    private fun flow(from: ByteArray, to: ByteArray, w: Int, h: Int): Flow {
        // whole-picture movement first
        var gx = 0; var gy = 0; var best = Long.MAX_VALUE
        fun global(dx: Int, dy: Int): Long {
            var s = 0L; var n = 0
            var y = max(2, 2 - dy); val y1 = min(h - 2, h - 2 - dy)
            while (y < y1) {
                var x = max(2, 2 - dx); val x1 = min(w - 2, w - 2 - dx)
                val a = y * w; val b = (y + dy) * w + dx
                while (x < x1) { s += abs((to[a + x].toInt() and 255) - (from[b + x].toInt() and 255)); n++; x += 5 }
                y += 5
            }
            return if (n == 0) Long.MAX_VALUE else s * 1000 / n + (abs(dx) + abs(dy)) * 4
        }
        for (dy in -16..16 step 2) for (dx in -32..32 step 2) { val c = global(dx, dy); if (c < best) { best = c; gx = dx; gy = dy } }
        val cx = gx; val cy = gy
        for (dy in cy - 1..cy + 1) for (dx in cx - 1..cx + 1) { val c = global(dx, dy); if (c < best) { best = c; gx = dx; gy = dy } }

        val bw = (w + B - 1) / B; val bh = (h + B - 1) / B
        val fx = FloatArray(bw * bh); val fy = FloatArray(bw * bh)
        for (j in 0 until bh) for (i in 0 until bw) {
            val x0 = min(i * B, w - B); val y0 = min(j * B, h - B)
            var bc = Int.MAX_VALUE; var bx = gx; var by = gy
            fun tryAt(dx: Int, dy: Int) {
                if (x0 + dx < 0 || y0 + dy < 0 || x0 + dx + B > w || y0 + dy + B > h) return
                var s = 3 * (abs(dx - gx) + abs(dy - gy))       // stay with the picture unless there is a real reason
                var y = 0
                while (y < B) {
                    val a = (y0 + y) * w + x0; val b = (y0 + dy + y) * w + x0 + dx
                    var x = y and 1
                    while (x < B) { s += abs((to[a + x].toInt() and 255) - (from[b + x].toInt() and 255)); x += 2 }
                    if (s >= bc) return
                    y++
                }
                bc = s; bx = dx; by = dy
            }
            tryAt(gx, gy)
            for (dy in -6..6) for (dx in -6..6) { tryAt(gx + dx, gy + dy) }
            if (gx != 0 || gy != 0) for (dy in -6..6) for (dx in -6..6) tryAt(dx, dy)
            fx[j * bw + i] = bx.toFloat(); fy[j * bw + i] = by.toFloat()
        }
        return Flow(bw, bh, median(fx, bw, bh), median(fy, bw, bh))
    }

    private fun median(a: FloatArray, w: Int, h: Int): FloatArray {
        val t = FloatArray(9)
        return FloatArray(a.size) { k ->
            val x = k % w; val y = k / w; var n = 0
            for (j in -1..1) for (i in -1..1) t[n++] = a[(y + j).coerceIn(0, h - 1) * w + (x + i).coerceIn(0, w - 1)]
            t.sort(); t[4]
        }
    }

    private fun warp(mask: ByteArray, f: Flow, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val v = ((y + 0.5f) / B - 0.5f).coerceIn(0f, f.bh - 1f); val v0 = v.toInt(); val v1 = min(v0 + 1, f.bh - 1); val dv = v - v0
            for (x in 0 until w) {
                val u = ((x + 0.5f) / B - 0.5f).coerceIn(0f, f.bw - 1f); val u0 = u.toInt(); val u1 = min(u0 + 1, f.bw - 1); val du = u - u0
                fun mix4(a: FloatArray) = (a[v0 * f.bw + u0] * (1 - du) + a[v0 * f.bw + u1] * du) * (1 - dv) + (a[v1 * f.bw + u0] * (1 - du) + a[v1 * f.bw + u1] * du) * dv
                val sx = (x + mix4(f.dx) + 0.5f).toInt().coerceIn(0, w - 1); val sy = (y + mix4(f.dy) + 0.5f).toInt().coerceIn(0, h - 1)
                out[y * w + x] = (mask[sy * w + sx].toInt() and 255).toFloat()
            }
        }
        return out
    }

    /** Mask for a frame between two AI masks; [t] = 0 at the first, 1 at the second (which may be missing at the end). */
    fun between(luma: ByteArray, lumaA: ByteArray, maskA: ByteArray, lumaB: ByteArray?, maskB: ByteArray?, t: Float, w: Int, h: Int): ByteArray {
        val a = warp(maskA, flow(lumaA, luma, w, h), w, h)
        if (lumaB == null || maskB == null) return ByteArray(w * h) { a[it].toInt().toByte() }
        val b = warp(maskB, flow(lumaB, luma, w, h), w, h)
        return ByteArray(w * h) { (a[it] * (1 - t) + b[it] * t).toInt().toByte() }
    }
}
