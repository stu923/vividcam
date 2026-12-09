package com.mashok.vividcam

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.OutputStream

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.button(text: String, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    setTextColor(Color.WHITE)
    setBackgroundColor(Color.parseColor("#2A2A2E"))
    setOnClickListener { onClick() }
}

/** Presets row + all sliders. Calls onChange whenever the look changes. */
class ControlsPanel(ctx: Context, initial: Params, private val onChange: (Params) -> Unit) : LinearLayout(ctx) {
    var params: Params = initial.copy()
        private set
    private val bars = HashMap<P, SeekBar>()
    private val labels = HashMap<P, TextView>()
    private var silent = false
    private val presetRow = LinearLayout(ctx).apply { orientation = HORIZONTAL }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor("#111114"))
        addView(HorizontalScrollView(ctx).apply { addView(presetRow) })
        rebuildPresets()

        val list = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(ctx.dp(12), 0, ctx.dp(12), ctx.dp(24)) }
        var section = ""
        for (p in P.values()) {
            if (p.section != section) {
                section = p.section
                list.addView(TextView(ctx).apply {
                    text = section.uppercase()
                    setTextColor(Color.parseColor("#F5C542")); typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, ctx.dp(14), 0, ctx.dp(2))
                })
            }
            val label = TextView(ctx).apply { setTextColor(Color.LTGRAY); textSize = 13f }
            val bar = SeekBar(ctx).apply {
                max = p.max - p.min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        params[p] = (progress + p.min).toFloat()
                        updateLabel(p)
                        if (!silent) onChange(params)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }
            // double-tap a label to reset that slider to 0
            label.setOnLongClickListener { setValue(p, if (p == P.VIVID) 100f else 0f); true }
            labels[p] = label; bars[p] = bar
            list.addView(label); list.addView(bar)
        }
        addView(ScrollView(ctx).apply { addView(list) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        setParams(initial)
    }

    private fun updateLabel(p: P) {
        labels[p]?.text = "${p.label}:  ${params[p].toInt()}"
    }

    private fun setValue(p: P, v: Float) {
        bars[p]?.progress = (v - p.min).toInt()
    }

    fun setParams(p: Params) {
        silent = true
        params = p.copy()
        for (k in P.values()) {
            bars[k]?.progress = (p[k] - k.min).toInt().coerceIn(0, k.max - k.min)
            updateLabel(k)
        }
        silent = false
        onChange(params)
    }

    fun rebuildPresets() {
        presetRow.removeAllViews()
        val ctx = context
        Presets.all(ctx).forEach { (name, p) ->
            presetRow.addView(ctx.button(name) { setParams(p) }.apply {
                setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.dp(44)).apply { setMargins(ctx.dp(4), ctx.dp(6), 0, ctx.dp(6)) })
        }
        presetRow.addView(ctx.button("+ Save my look") { askSave() }.apply { setBackgroundColor(Color.parseColor("#3D5AFE")) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.dp(44)).apply { setMargins(ctx.dp(4), ctx.dp(6), ctx.dp(4), ctx.dp(6)) })
    }

    private fun askSave() {
        val input = EditText(context).apply { hint = "Preset name" }
        AlertDialog.Builder(context).setTitle("Save this look").setView(input)
            .setPositiveButton("Save") { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) { Presets.save(context, n, params); rebuildPresets() }
            }.setNegativeButton("Cancel", null).show()
    }
}

object Store {
    fun newImageUri(ctx: Context, name: String, folder: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$folder")
        }
        return ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
    }

    fun newVideoUri(ctx: Context, name: String, folder: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/$folder")
        }
        return ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
    }

    fun write(ctx: Context, uri: Uri, block: (OutputStream) -> Unit) {
        ctx.contentResolver.openOutputStream(uri)?.use(block)
    }

    fun copyFile(ctx: Context, file: File, uri: Uri) = write(ctx, uri) { out -> file.inputStream().use { it.copyTo(out) } }

    fun stamp() = System.currentTimeMillis().toString()
}

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

fun Context.title(text: String) = TextView(this).apply {
    this.text = text; setTextColor(Color.WHITE); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
    gravity = Gravity.CENTER; setPadding(dp(8), dp(24), dp(8), dp(16))
}

fun View.lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
