package com.mashok.vividcam

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.exifinterface.media.ExifInterface
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

class PhotoEditorActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    private var preview: Bitmap? = null
    private var shown: Bitmap? = null
    private lateinit var image: ImageView
    private lateinit var status: TextView
    private var panel: ControlsPanel? = null
    private lateinit var uri: Uri

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent.data ?: run { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
        image.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> preview?.let { image.setImageBitmap(it) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> shown?.let { image.setImageBitmap(it) }
            }
            true
        }
        status = TextView(this).apply { setTextColor(Color.LTGRAY); textSize = 12f; setPadding(dp(10), dp(4), dp(10), dp(4)) }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Reset to Shop") { panel?.setParams(Presets.default()) }, lp(0, dp(48), 1f))
        actions.addView(button("💾 Save photo") { save() }.apply { setBackgroundColor(Color.parseColor("#2E7D32")) }, lp(0, dp(48), 1f))

        root.addView(image, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.1f))
        root.addView(status)
        root.addView(actions)
        setContentView(root)

        status.text = "Loading…"
        worker.execute {
            val bmp = runCatching { loadBitmap(uri, 1280) }.getOrNull()
            main.post {
                if (bmp == null) { toast("Could not open this photo"); finish(); return@post }
                preview = bmp
                val p = ControlsPanel(this, Presets.default()) { render(it) }
                panel = p
                root.addView(p, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                render(p.params)
            }
        }
    }

    private fun render(p: Params) {
        val src = preview ?: return
        val gen = generation.incrementAndGet()
        val snap = p.copy()
        status.text = "Updating…"
        worker.execute {
            if (gen != generation.get()) return@execute
            val out = PhotoPipeline.process(src, snap)
            main.post {
                if (gen == generation.get()) {
                    shown = out; image.setImageBitmap(out)
                    status.text = "Hold the picture to compare with the original"
                }
            }
        }
    }

    private fun save() {
        val p = panel?.params?.copy() ?: return
        status.text = "Saving full size…"
        generation.incrementAndGet()
        worker.execute {
            val result = runCatching {
                val full = loadBitmap(uri, 4096)
                val out = PhotoPipeline.process(full, p)
                val dest = Store.newImageUri(this, "VividCam_${Store.stamp()}.jpg", "VividCam") ?: error("no file")
                Store.write(this, dest) { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            }
            main.post {
                if (result.isSuccess) { status.text = "Saved to Pictures/VividCam"; toast("Saved to Pictures/VividCam") }
                else { status.text = "Save failed"; toast("Save failed: ${result.exceptionOrNull()?.message}") }
            }
        }
    }

    /** Decode with EXIF rotation, longest side <= maxSide. */
    private fun loadBitmap(u: Uri, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        var bmp = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: error("decode failed")
        val longest = max(bmp.width, bmp.height)
        if (longest > maxSide) {
            val s = maxSide.toFloat() / longest
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
        }
        val rot = contentResolver.openInputStream(u)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        return bmp
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }
}
