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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.exifinterface.media.ExifInterface
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

class PhotoEditorActivity : ComponentActivity() {
    companion object { const val PREVIEW = 900 }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    private var preview: Bitmap? = null
    private var shown: Bitmap? = null
    private lateinit var image: ImageView
    private lateinit var status: TextView
    private var panel: ControlsPanel? = null
    private lateinit var uri: Uri
    @Volatile private var masks: Masks? = null
    private var matchInfo: TextView? = null
    private val pickRef = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> u?.let { copyLookFrom(it) } }

    private fun copyLookFrom(ref: Uri) {
        val target = preview ?: return
        status.text = "Copying the look…"
        worker.execute {
            val still = ToneMatch.loadStill(this, ref)
            if (still != null) ToneMatch.set(ToneMatch.build(target, still), "reference ${Store.stamp().takeLast(4)}")
            main.post {
                if (still == null) { toast("Could not read that file"); return@post }
                matchInfo?.text = "Copying: your reference. Use the slider below to set how strong."
                val pp = panel ?: return@post
                val np = pp.params.copy(); if (np[P.MATCH] == 0f) np[P.MATCH] = 100f
                pp.setParams(np)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent.data ?: run { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Theme.BG) }
        root.addView(topBar("Photo", { finish() }, "Save") { save() })
        val frame = FrameLayout(this).apply { setBackgroundColor(Theme.BG) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        image.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> preview?.let { image.setImageBitmap(it); status.text = "Original" }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> shown?.let { image.setImageBitmap(it); status.text = "Edited" }
            }
            true
        }
        status = overlayLabel()
        frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        frame.addView(status)
        root.addView(frame, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.15f))
        setContentView(root)

        status.text = "Loading…"
        worker.execute {
            val bmp = runCatching { loadBitmap(uri, PREVIEW) }.getOrNull()
            main.post {
                if (bmp == null) { toast("Could not open this photo"); finish(); return@post }
                preview = bmp
                image.setImageBitmap(bmp)
                val lite = BuildConfig.FLAVOR == "lite"
                val (matchView, info) = matchPanel(
                    onPick = { pickRef.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    onClear = { ToneMatch.clear(); info0()?.text = "Cleared."; panel?.let { render(it.params) } })
                matchInfo = info
                val p = ControlsPanel(this, Presets.start(this), if (lite) setOf("Subject", "Background") else emptySet(),
                    extras = mapOf("Match" to matchView)) { render(it) }
                panel = p
                root.addView(p, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                // find subject / face / hair / clothes / background with the on-phone AI
                if (!lite) worker.execute {
                    val m = Segmenter.run(this, bmp)
                    masks = m
                    main.post {
                        toast(if (m == null) "AI layers unavailable on this photo"
                              else if (m.isPerson) "Person found: Subject & Background tabs ready"
                              else "Subject found: Subject & Background tabs ready")
                        panel?.let { render(it.params) }
                    }
                }
            }
        }
    }

    private fun info0() = matchInfo

    private fun render(p: Params) {
        val src = preview ?: return
        val gen = generation.incrementAndGet()
        val snap = p.copy()
        worker.execute {
            if (gen != generation.get()) return@execute
            val out = PhotoPipeline.process(src, snap, masks)
            main.post {
                if (gen == generation.get()) {
                    shown = out; image.setImageBitmap(out)
                    status.text = "Hold to compare"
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
                val out = PhotoPipeline.process(full, p, masks)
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
