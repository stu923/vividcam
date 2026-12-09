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
            setBackgroundColor(Color.parseColor("#0B0B0D"))
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        root.addView(title("VividCam"))
        root.addView(TextView(this).apply {
            text = "iPhone Vivid look + cinematic tools for photos and videos.\nDefault look: Shop."
            setTextColor(Color.LTGRAY); textSize = 14f; setPadding(0, 0, 0, dp(24))
        })
        fun add(label: String, action: () -> Unit) =
            root.addView(button(label, action), lp(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)).apply { setMargins(0, dp(8), 0, dp(8)) })

        add("📷  Take photo") {
            pendingPhoto = Store.newImageUri(this, "IMG_${Store.stamp()}.jpg", "VividCam/Originals")
            pendingPhoto?.let { takePhoto.launch(it) } ?: toast("Could not create photo file")
        }
        add("🎥  Record video") {
            pendingVideo = Store.newVideoUri(this, "VID_${Store.stamp()}.mp4", "VividCam/Originals")
            pendingVideo?.let { takeVideo.launch(it) } ?: toast("Could not create video file")
        }
        add("🖼  Edit a photo from gallery") {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        add("🎞  Edit a video from gallery") {
            pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
        root.addView(TextView(this).apply {
            text = "Saved photos: Pictures/VividCam\nSaved videos: Movies/VividCam\n\nTip: press and hold the picture to see the original. Long-press a slider name to reset it."
            setTextColor(Color.GRAY); textSize = 12f; setPadding(0, dp(24), 0, 0)
        })
        setContentView(root)
    }

    private fun openPhoto(u: Uri) = startActivity(Intent(this, PhotoEditorActivity::class.java).setData(u)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    private fun openVideo(u: Uri) = startActivity(Intent(this, VideoEditorActivity::class.java).setData(u)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}
