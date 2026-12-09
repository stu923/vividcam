package com.mashok.vividcam

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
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
    @Volatile private var current: Params = Presets.default().also { it[P.AUTO_LIGHT] = 0f }
    private var player: ExoPlayer? = null
    private var transformer: Transformer? = null
    private lateinit var status: TextView
    private lateinit var uri: Uri
    private var panel: ControlsPanel? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent.data ?: run { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val view = PlayerView(this)
        val exo = ExoPlayer.Builder(this).build()
        player = exo
        exo.setVideoEffects(listOf<Effect>(CineEffect { current }))
        exo.setMediaItem(MediaItem.fromUri(uri))
        exo.repeatMode = Player.REPEAT_MODE_ALL
        exo.prepare()
        exo.play()
        view.player = exo

        status = TextView(this).apply {
            setTextColor(Color.LTGRAY); textSize = 12f; setPadding(dp(10), dp(4), dp(10), dp(4))
            text = "Live preview. Pause the video to fine-tune on one frame."
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Reset to Shop") { panel?.setParams(Presets.default().also { it[P.AUTO_LIGHT] = 0f }) }, lp(0, dp(48), 1f))
        actions.addView(button("💾 Export video") { export() }.apply { setBackgroundColor(Color.parseColor("#2E7D32")) }, lp(0, dp(48), 1f))

        root.addView(view, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.1f))
        root.addView(status)
        root.addView(actions)
        val p = ControlsPanel(this, current) { newParams ->
            current = newParams.copy()
            val pl = player
            if (pl != null && !pl.isPlaying) pl.seekTo(pl.currentPosition) // redraw paused frame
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
                    val dest = Store.newVideoUri(this@VideoEditorActivity, "VividCam_${Store.stamp()}.mp4", "VividCam")
                    if (dest != null) {
                        Store.copyFile(this@VideoEditorActivity, out, dest)
                        status.text = "Saved to Movies/VividCam"
                        toast("Video saved to Movies/VividCam")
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
        transformer?.cancel()
        player?.release()
        player = null
    }
}
