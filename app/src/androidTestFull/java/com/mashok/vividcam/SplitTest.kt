package com.mashok.vividcam

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A person moving fast across the frame. The copied look turns only the background blue, so any lag is visible. */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class SplitTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val dir get() = ctx.filesDir
    private val video by lazy { File(dir, "in.mp4").also { f -> inst.context.assets.open("pan.mp4").use { i -> f.outputStream().use { i.copyTo(it) } } } }

    /** Reads the frame number printed in the picture the app decoded, and returns the true outline for that frame. */
    private fun fakeAi() {
        val full = inst.context.assets.open("person.png").use { android.graphics.BitmapFactory.decodeStream(it) }
        VideoMaskBuilder.testAi = { b ->
            var n = 0
            for (k in 0 until 9) if ((b.getPixel(((k + 0.5f) * b.width / 9).toInt(), (14f * b.height / 640).toInt()) shr 16 and 255) > 130) n = n or (1 shl k)
            val x = Math.round(140 + 140 * Math.sin(2 * Math.PI * n / 90)).toInt()
            ByteArray(b.width * b.height) { i -> full.getPixel(((i % b.width + 0.5f) * 360 / b.width).toInt() + x, ((i / b.width + 0.5f) * 640 / b.height).toInt()).toByte() }
        }
    }

    private fun params(): Params {
        fakeAi()
        val n = ToneMatch.N; val lut = FloatArray(n * n * n * 3); var k = 0
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) { lut[k++] = r / (n - 1f); lut[k++] = g / (n - 1f); lut[k++] = 1f }
        ToneMatch.set(lut, "test")
        return Params().also { it[P.MATCH] = 100f; it[P.MATCH_BG_ONLY] = 100f }
    }

    private fun export(name: String, stride: Int) {
        val p = params(); val t0 = SystemClock.elapsedRealtime()
        val m = VideoMaskBuilder.build(ctx, Uri.fromFile(video), stride) {}
        assertNotNull(m); m!!
        File(dir, "$name.txt").writeText("masks ${m.size} size ${m.w}x${m.h} took ${SystemClock.elapsedRealtime() - t0}ms\n" + (0 until m.size).joinToString(" ") { m.ptsAt(it).toString() })
        VideoFx.periodUs = 0; VideoFx.masks = m
        val latch = CountDownLatch(1); var err: Exception? = null
        inst.runOnMainSync {
            Transformer.Builder(ctx).addListener(object : Transformer.Listener {
                override fun onCompleted(c: Composition, r: ExportResult) { latch.countDown() }
                override fun onError(c: Composition, r: ExportResult, e: ExportException) { err = e; latch.countDown() }
            }).build().start(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(video)))
                .setEffects(Effects(emptyList(), listOf<Effect>(CineEffect { p }))).build(), File(dir, "$name.mp4").absolutePath)
        }
        latch.await(300, TimeUnit.SECONDS)
        assertNull(err)
    }

    @Test fun exportEveryFrame() = export("every", 1)
    @Test fun exportSlowPhone() = export("slow", 3)

    @Test fun livePreview() {
        val p = params()
        val a = inst.startActivitySync(Intent(ctx, VideoEditorActivity::class.java).setData(Uri.fromFile(video)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as VideoEditorActivity
        inst.runOnMainSync { a.panel!!.setParams(p) }
        val end = SystemClock.elapsedRealtime() + 300_000
        while (VideoFx.masks == null && SystemClock.elapsedRealtime() < end) Thread.sleep(200)
        assertNotNull(VideoFx.masks)
        val log = StringBuilder("period ${VideoFx.periodUs}\n")
        fun state(tag: String) = inst.runOnMainSync {
            val pl = a.player!!; val r = VideoFx.lastTimeUs; val m = VideoFx.masks!!
            log.append("$tag pos ${pl.currentPosition} playing ${pl.isPlaying} state ${pl.playbackState} err ${pl.playerError} raw $r mask ${m.ptsAt(m.indexAt(r))} dropped ${pl.videoDecoderCounters?.droppedBufferCount} drawn ${pl.videoDecoderCounters?.renderedOutputBufferCount}\n")
        }
        for (i in 0 until 60) { state("play"); Thread.sleep(500) }
        // force the failure the library produced on a slow device, and check that the preview comes back
        inst.runOnMainSync { a.player!!.stop(); a.player!!.prepare() }
        inst.runOnMainSync { a.player!!.pause() }
        for (i in 0 until 14) {
            inst.runOnMainSync { a.player!!.seekTo(200L + i * 470L) }
            Thread.sleep(2500); state("seek$i")
            val b = inst.uiAutomation.takeScreenshot()
            File(dir, "live_%02d.png".format(i)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        File(dir, "live.txt").writeText(log.toString())
        inst.runOnMainSync { a.finish() }
    }
}
