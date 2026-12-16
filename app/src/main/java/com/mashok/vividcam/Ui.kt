package com.mashok.vividcam

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.OutputStream

object Theme {
    val BG = Color.parseColor("#0A0A0C")
    val PANEL = Color.parseColor("#141418")
    val CHIP = Color.parseColor("#22222A")
    val ACCENT = Color.parseColor("#F5C542")
    val TEXT = Color.parseColor("#EDEDED")
    val DIM = Color.parseColor("#8A8A94")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.rounded(color: Int, radiusDp: Int = 22) = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(radiusDp).toFloat()
}

fun Context.button(text: String, onClick: () -> Unit) = TextView(this).apply {
    this.text = text
    setTextColor(Theme.TEXT); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
    gravity = Gravity.CENTER
    background = rounded(Theme.CHIP, 14)
    setPadding(dp(16), dp(10), dp(16), dp(10))
    isClickable = true
    setOnClickListener { onClick() }
}

fun Context.chip(text: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
    this.text = text
    textSize = 13f
    setTextColor(if (selected) Color.BLACK else Theme.TEXT)
    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    background = rounded(if (selected) Theme.ACCENT else Theme.CHIP)
    setPadding(dp(14), dp(8), dp(14), dp(8))
    setOnClickListener { onClick() }
}

/** Tabs (Looks + sections) and the sliders of the selected tab. */
class ControlsPanel(
    ctx: Context, initial: Params, hide: Set<String> = emptySet(),
    private val hideParams: Set<P> = emptySet(),
    private val extras: Map<String, View> = emptyMap(),
    private val onChange: (Params) -> Unit,
) : LinearLayout(ctx) {
    var params: Params = initial.copy()
        private set
    private val bars = HashMap<P, SeekBar>()
    private val values = HashMap<P, TextView>()
    private var silent = false
    private var selectedLook: String? = null
    private val tabRow = LinearLayout(ctx).apply { orientation = HORIZONTAL; setPadding(ctx.dp(8), 0, ctx.dp(8), 0) }
    private val sliderBox = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(ctx.dp(18), ctx.dp(4), ctx.dp(18), ctx.dp(24)) }
    private val sectionViews = LinkedHashMap<String, MutableList<View>>()
    private val tabs = listOf("Looks") + P.values().map { it.section }.distinct().filter { it !in hide }
    private var tab = "Looks"

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.PANEL)
        addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(tabRow) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8) })

        for (p in P.values()) {
            if (p in hideParams) continue
            val label = TextView(ctx).apply { text = p.label; setTextColor(Theme.TEXT); textSize = 14f }
            val value = TextView(ctx).apply { setTextColor(Theme.ACCENT); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END }
            val head = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(value)
                setPadding(0, ctx.dp(12), 0, 0)
            }
            val bar = SeekBar(ctx).apply {
                max = p.max - p.min
                progressTintList = ColorStateList.valueOf(Theme.ACCENT)
                thumbTintList = ColorStateList.valueOf(Theme.ACCENT)
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#3A3A44"))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        params[p] = (progress + p.min).toFloat()
                        value.text = params[p].toInt().toString()
                        if (fromUser) selectedLook = null
                        if (!silent) onChange(params)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }
            head.setOnLongClickListener { bar.progress = (if (p == P.VIVID) 100 else 0) - p.min; true }
            values[p] = value; bars[p] = bar
            sectionViews.getOrPut(p.section) { mutableListOf() }.apply { add(head); add(bar) }
        }
        addView(ScrollView(ctx).apply { addView(sliderBox) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        buildTabs()
        setParams(initial)
        showTab(tab)
    }

    private fun buildTabs() {
        tabRow.removeAllViews()
        tabs.forEach { t ->
            tabRow.addView(context.chip(t, t == tab) { tab = t; buildTabs(); showTab(t) },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(context.dp(4), context.dp(4), context.dp(4), context.dp(4)) })
        }
    }

    private fun showTab(t: String) {
        sliderBox.removeAllViews()
        if (t == "Looks") { buildLooks(); return }
        extras[t]?.let { v -> (v.parent as? LinearLayout)?.removeView(v); sliderBox.addView(v) }
        sectionViews[t]?.forEach { v -> (v.parent as? LinearLayout)?.removeView(v); sliderBox.addView(v) }
    }

    fun setParams(p: Params) {
        silent = true
        params = p.copy()
        for (k in P.values()) {
            bars[k]?.progress = (p[k] - k.min).toInt().coerceIn(0, k.max - k.min)
            values[k]?.text = p[k].toInt().toString()
        }
        silent = false
        onChange(params)
    }

    private fun buildLooks() {
        val all = Presets.all(context)
        val names = all.keys.toList() + "+ Save my look"
        var row: LinearLayout? = null
        names.forEachIndexed { i, name ->
            if (i % 3 == 0) { row = LinearLayout(context).apply { orientation = HORIZONTAL }; sliderBox.addView(row) }
            val v = if (name == "+ Save my look") context.chip(name, false) { askSave() }.apply { background = context.rounded(Color.parseColor("#2B3A8F")) }
            else context.chip(name, name == selectedLook) { setParams(all[name]!!); selectedLook = name; showTab("Looks") }
            v.gravity = Gravity.CENTER
            row!!.addView(v, LayoutParams(0, context.dp(46), 1f).apply { setMargins(context.dp(4), context.dp(4), context.dp(4), context.dp(4)) })
        }
        val pad = (3 - names.size % 3) % 3
        repeat(pad) { row!!.addView(View(context), LayoutParams(0, 1, 1f)) }
        sliderBox.addView(TextView(context).apply {
            text = "Pick a look, then fine-tune it in the other tabs.\nHold the picture to compare with the original. Long-press a slider name to reset it."
            setTextColor(Theme.DIM); textSize = 12f; setPadding(context.dp(4), context.dp(12), 0, 0)
        })
    }

    private fun askSave() {
        val input = EditText(context).apply { hint = "Name for this look" }
        AlertDialog.Builder(context).setTitle("Save this look").setView(input)
            .setPositiveButton("Save") { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) { Presets.save(context, n, params); showTab("Looks") }
            }.setNegativeButton("Cancel", null).show()
    }
}

/** Top bar: back, title, primary action. */
fun Context.topBar(title: String, onBack: () -> Unit, actionText: String, onAction: () -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setBackgroundColor(Theme.BG)
    setPadding(dp(8), dp(8), dp(8), dp(8))
    addView(button("‹") { onBack() }.apply { textSize = 22f; setPadding(dp(16), 0, dp(16), dp(2)) },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)))
    addView(TextView(context).apply { text = title; setTextColor(Theme.TEXT); textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(14), 0, 0, 0) },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    addView(button(actionText) { onAction() }.apply { background = rounded(Theme.ACCENT, 14); setTextColor(Color.BLACK) },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)))
}

fun Context.overlayLabel() = TextView(this).apply {
    setTextColor(Color.WHITE); textSize = 12f
    background = rounded(Color.parseColor("#99000000"), 10)
    setPadding(dp(10), dp(4), dp(10), dp(4))
    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.START).apply { setMargins(dp(10), dp(10), 0, 0) }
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
    this.text = text; setTextColor(Theme.TEXT); textSize = 30f; typeface = Typeface.DEFAULT_BOLD
    setPadding(dp(4), dp(28), dp(4), dp(4))
}

fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

/** "Match" tab content: pick a reference photo/video whose light & colour should be copied. */
fun Context.matchPanel(onPick: () -> Unit, onClear: () -> Unit): Pair<View, TextView> {
    val info = TextView(this).apply {
        setTextColor(Theme.DIM); textSize = 12f; setPadding(dp(4), dp(10), 0, dp(4))
        text = if (ToneMatch.label.isEmpty()) "Copy the lighting and colour grade of any photo or video (a movie still, a reference edit...)."
               else "Copying: ${ToneMatch.label}"
    }
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(button("🎨 Pick reference photo / video") { onPick() }.apply { background = rounded(Theme.ACCENT, 14); setTextColor(Color.BLACK) },
        LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(0, dp(10), dp(6), 0) })
    row.addView(button("Clear") { onClear() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(46)).apply { setMargins(dp(6), dp(10), 0, 0) })
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(row); addView(info) }
    return box to info
}
