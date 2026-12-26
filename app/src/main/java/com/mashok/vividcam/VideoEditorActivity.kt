package com.mashok.vividcam

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executors
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import java.io.File

@OptIn(UnstableApi::class)
class VideoEditorActivity : ComponentActivity() {
    @Volatile private var current: Params = Params()
    internal var player: ExoPlayer? = null
    private var transformer: Transformer? = null
    private lateinit var status: TextView
    private lateinit var uri: Uri
    internal var panel: ControlsPanel? = null
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var finding = false
    private var matchInfo: TextView? = null
    private val pickRef = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> u?.let { copyLookFrom(it) } }

    private fun redraw() {
        val pl = player
        if (pl != null && !pl.isPlaying) pl.seekTo(pl.currentPosition)
    }

    private fun copyLookFrom(ref: Uri) {
        status.text = "Copying the look…"
        worker.execute {
            val target = ToneMatch.loadStill(this, uri)
            val still = ToneMatch.loadStill(this, ref)
            if (target != null && still != null) ToneMatch.set(ToneMatch.build(target, still), "reference")
            main.post {
                if (target == null || still == null) { toast("Could not read that file"); return@post }
                matchInfo?.text = "Copying: your reference. Use the slider below to set how strong."
                status.text = "Look copied"
                val pp = panel ?: return@post
                val np = pp.params.copy(); if (np[P.MATCH] == 0f) np[P.MATCH] = 100f
                pp.setParams(np); redraw()
            }
        }
    }

    /** Runs the AI on the video once (a mask for every frame) so DoF and layers can follow the subject. */
    private fun findSubject() {
        if (finding || VideoFx.masks != null || !VideoMaskBuilder.AVAILABLE) return
        finding = true
        status.text = "Finding the subject in the video… 0%"
        worker.execute {
            val m = VideoMaskBuilder.build(this, uri) { pct -> main.post { status.text = "Finding the subject in the video… $pct%" } }
            main.post {
                finding = false
                VideoFx.masks = m
                status.text = if (m == null) "Could not find a subject in this video" else "Subject found"
                redraw()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent.data ?: run { finish(); return }
        current = Presets.start(this)
        VideoFx.masks = null
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Theme.BG) }
        root.addView(topBar("Video", { finish() }, "Export") { export() })
        val view = PlayerView(this).apply { setShutterBackgroundColor(Theme.BG) }
        val exo = ExoPlayer.Builder(this).build()
        player = exo
        exo.setVideoEffects(listOf<Effect>(CineEffect { current }))
        exo.setMediaItem(MediaItem.fromUri(uri))
        exo.repeatMode = Player.REPEAT_MODE_ALL
        VideoFx.periodUs = 0L
        exo.addListener(object : Player.Listener {
            private var lastError = 0L; private var errors = 0
            // The player library can fail when a slow phone falls behind; carry on from the same place.
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val now = android.os.SystemClock.elapsedRealtime()
                errors = if (now - lastError > 5000) 1 else errors + 1
                lastError = now
                if (errors > 3) { status.text = "Preview stopped: ${error.errorCodeName}"; return }
                if (exo.duration > 0 && exo.currentPosition > exo.duration - 200) exo.seekTo(0)
                exo.prepare()
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (!timeline.isEmpty) {
                    val d = timeline.getPeriod(0, androidx.media3.common.Timeline.Period()).durationUs
                    if (d != androidx.media3.common.C.TIME_UNSET) VideoFx.periodUs = d
                }
            }
        })
        exo.prepare()
        exo.play()
        view.player = exo
        val frame = FrameLayout(this)
        frame.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        status = overlayLabel().apply { text = "Live preview" }
        frame.addView(status)
        root.addView(frame, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.15f))
        val (matchView, info) = matchPanel(
            onPick = { pickRef.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            onClear = { ToneMatch.clear(); matchInfo?.text = "Cleared."; redraw() })
        matchInfo = info
        val matchNote = TextView(this).apply {
            setTextColor(Theme.DIM); textSize = 12f; setPadding(dp(4), dp(10), 0, 0)
            text = "The two subject sliders make the AI find the subject in the video once (takes a little while). The split appears by itself when it is done."
        }
        val matchBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(matchView); addView(matchNote)
        }
        val dofNote = TextView(this).apply {
            setTextColor(Theme.DIM); textSize = 12f; setPadding(dp(4), dp(10), 0, 0)
            text = "Moving any slider here makes the AI find the subject in the video once (takes a little while), then the blur and light follow it."
        }
        val layerParams = setOf(P.SUBJ_LIGHT, P.SUBJ_SAT, P.SUBJ_WARMTH, P.BG_LIGHT, P.BG_SAT, P.BG_WARMTH, P.BG_BLUR, P.BG_DEPTH,
            P.MATCH_BG_ONLY, P.LOOK_SUBJ_ONLY)   // the Match split needs the subject mask too
        val videoHides = setOf(P.SUBJ_CLARITY, P.FACE_LIGHT, P.FACE_WARMTH, P.FACE_SMOOTH, P.HAIR_LIGHT, P.CLOTH_LIGHT, P.CLOTH_SAT, P.BG_NOISE, P.AUTO_LIGHT) +
            (if (VideoMaskBuilder.AVAILABLE) emptySet() else setOf(P.MATCH_BG_ONLY, P.LOOK_SUBJ_ONLY))
        val p = ControlsPanel(this, current,
            hide = if (VideoMaskBuilder.AVAILABLE) emptySet() else setOf("Subject", "Background"),
            hideParams = videoHides,
            extras = mapOf("Match" to matchBox, "Background" to dofNote)) { newParams ->
            if (layerParams.any { newParams[it] != 0f }) findSubject()
            current = newParams.copy()
            redraw()
        }
        panel = p
        root.addView(p, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun export() {
        if (transformer != null) { toast("Export already running"); return }
        player?.pause()
        val snapshot = current.copy()
        val out = File(cacheDir, "vividcam_export.mp4").apply { delete() }
        val t = Transformer.Builder(this)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    transformer = null
                    val dest = Store.newVideoUri(this@VideoEditorActivity, "HamzaSk_${Store.stamp()}.mp4", "Hamza Sk")
                    if (dest != null) {
                        Store.copyFile(this@VideoEditorActivity, out, dest)
                        status.text = "Saved to Movies/Hamza Sk"
                        toast("Video saved to Movies/Hamza Sk")
                    } else status.text = "Could not save the video"
                    out.delete()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    transformer = null
                    status.text = "Export failed: ${exportException.message}"
                    toast("Export failed: ${exportException.message}")
                }
            })
            .build()
        transformer = t
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(emptyList(), listOf<Effect>(CineEffect { snapshot })))
            .build()
        t.start(item, out.absolutePath)
        val holder = ProgressHolder()
        main.post(object : Runnable {
            override fun run() {
                val tr = transformer ?: return
                if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) status.text = "Exporting… ${holder.progress}%"
                main.postDelayed(this, 500)
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
        VideoFx.masks = null
        transformer?.cancel()
        player?.release()
        player = null
    }
}
