package com.mashok.vividcam

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private var pendingPhoto: Uri? = null
    private var pendingVideo: Uri? = null

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = pendingPhoto
        if (ok && u != null) openPhoto(u) else u?.let { contentResolver.delete(it, null, null) }
    }
    private val takeVideo = registerForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        val u = pendingVideo
        if (ok && u != null) openVideo(u) else u?.let { contentResolver.delete(it, null, null) }
    }
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(::openPhoto) }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(::openVideo) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Theme.BG)
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        root.addView(title("VividCam"))
        root.addView(TextView(this).apply {
            text = "iPhone Vivid look & cinematic tools"
            setTextColor(Theme.DIM); textSize = 14f; setPadding(dp(4), 0, 0, dp(24))
        })
        fun card(icon: String, label: String, sub: String, action: () -> Unit) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                background = rounded(Theme.CHIP, 18); setPadding(dp(18), dp(16), dp(18), dp(16))
                isClickable = true; setOnClickListener { action() }
                addView(TextView(context).apply { text = icon; textSize = 26f; setPadding(0, 0, dp(16), 0) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply { text = label; setTextColor(Theme.TEXT); textSize = 17f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
                    addView(TextView(context).apply { text = sub; setTextColor(Theme.DIM); textSize = 13f })
                })
            }
            root.addView(c, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(6), 0, dp(6)) })
        }
        card("📷", "Take photo", "Shoot, then edit") {
            pendingPhoto = Store.newImageUri(this, "IMG_${Store.stamp()}.jpg", "VividCam/Originals")
            pendingPhoto?.let { takePhoto.launch(it) } ?: toast("Could not create photo file")
        }
        card("🎥", "Record video", "Record, then edit") {
            pendingVideo = Store.newVideoUri(this, "VID_${Store.stamp()}.mp4", "VividCam/Originals")
            pendingVideo?.let { takeVideo.launch(it) } ?: toast("Could not create video file")
        }
        card("🖼", "Edit a photo", "From your gallery") {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        card("🎞", "Edit a video", "From your gallery") {
            pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }

        // start mode: Shop look or from scratch
        root.addView(TextView(this).apply {
            text = "WHEN I OPEN A PHOTO OR VIDEO, START WITH"; setTextColor(Theme.ACCENT); textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(4), dp(24), 0, dp(8))
        })
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun refreshMode() {
            modeRow.removeAllViews()
            val scratch = Presets.startFromScratch(this)
            modeRow.addView(chip("Shop look", !scratch) { Presets.setStartFromScratch(this, false); refreshMode() }.apply { gravity = android.view.Gravity.CENTER },
                lp(0, dp(46), 1f).apply { setMargins(0, 0, dp(6), 0) })
            modeRow.addView(chip("No filter (from scratch)", scratch) { Presets.setStartFromScratch(this, true); refreshMode() }.apply { gravity = android.view.Gravity.CENTER },
                lp(0, dp(46), 1f).apply { setMargins(dp(6), 0, 0, 0) })
        }
        refreshMode()
        root.addView(modeRow)
        root.addView(TextView(this).apply {
            text = "Saved to Pictures/VividCam and Movies/VividCam"
            setTextColor(Theme.DIM); textSize = 12f; setPadding(dp(4), dp(20), 0, 0)
        })
        setContentView(android.widget.ScrollView(this).apply { setBackgroundColor(Theme.BG); addView(root) })
    }

    private fun openPhoto(u: Uri) = startActivity(Intent(this, PhotoEditorActivity::class.java).setData(u)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    private fun openVideo(u: Uri) = startActivity(Intent(this, VideoEditorActivity::class.java).setData(u)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}
