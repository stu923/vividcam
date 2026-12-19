package com.mashok.mydm

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity

class MainActivity : ComponentActivity() {
    private val bg = Color.parseColor("#0A0A0C")
    private val card = Color.parseColor("#17171C")
    private val chipC = Color.parseColor("#26262E")
    private val accent = Color.parseColor("#4F8CFF")
    private val fg = Color.parseColor("#EDEDED")
    private val dim = Color.parseColor("#8A8A94")

    private lateinit var input: EditText
    private lateinit var engineLine: TextView
    private lateinit var resultBox: LinearLayout
    private lateinit var bgBox: LinearLayout
    private lateinit var listBox: LinearLayout
    private val refresh: () -> Unit = { render() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun round(color: Int, r: Int = 14) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun button(t: String, color: Int, textColor: Int = fg, onClick: () -> Unit) = TextView(this).apply {
        this.text = t; textSize = 14f; setTextColor(textColor); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        background = round(color); setPadding(dp(14), dp(10), dp(14), dp(10)); setOnClickListener { onClick() }
    }
    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg); setPadding(dp(16), dp(36), dp(16), dp(16)) }
        root.addView(label("MyDM", 28f, fg, true))
        engineLine = label("", 12f, dim).apply { setPadding(0, dp(2), 0, dp(14)); setOnClickListener { Engine.updateEngine() } }
        root.addView(engineLine)

        input = EditText(this).apply {
            hint = "Paste a video link here"; setHintTextColor(dim); setTextColor(fg); textSize = 15f
            inputType = InputType.TYPE_TEXT_VARIATION_URI; maxLines = 2
            background = round(card); setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        root.addView(input, lp(MATCH, WRAP))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Paste", chipC) { paste() }, lp(0, dp(46), 1f).apply { setMargins(0, dp(10), dp(6), 0) })
        row.addView(button("Find video", accent, Color.WHITE) { find() }, lp(0, dp(46), 2f).apply { setMargins(dp(6), dp(10), 0, 0) })
        root.addView(row)

        bgBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bgBox, lp(MATCH, WRAP))
        resultBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(resultBox, lp(MATCH, WRAP).apply { topMargin = dp(14) })

        root.addView(label("DOWNLOADS", 12f, accent, true).apply { setPadding(0, dp(18), 0, dp(6)) })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listBox) }, lp(MATCH, 0, 1f))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleShare(intent) }
    override fun onStart() { super.onStart(); Engine.addListener(refresh); render(); backgroundRow() }

    /** Phones (Samsung, Infinix...) stop apps in the background to save battery. One tap lets downloads keep running. */
    private fun backgroundRow() {
        bgBox.removeAllViews()
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        bgBox.addView(button("Allow background downloads", chipC, accent) {
            runCatching {
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
            }.onFailure { runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
        }, lp(MATCH, dp(42)).apply { topMargin = dp(10) })
        bgBox.addView(label("Tap once so the phone does not stop downloads when you leave the app or lock the screen.", 12f, dim).apply { setPadding(0, dp(4), 0, 0) })
    }
    override fun onStop() { super.onStop(); Engine.removeListener(refresh) }

    private fun firstUrl(s: String?): String? = s?.let { Regex("https?://\\S+").find(it)?.value }

    /** Share a link from YouTube, TikTok, a browser... straight into the app. */
    private fun handleShare(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) firstUrl(i.getStringExtra(Intent.EXTRA_TEXT))?.let { input.setText(it); find() }
    }

    private fun paste() {
        val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val u = firstUrl(t)
        if (u == null) toast("No link found in the clipboard") else { input.setText(u); find() }
    }

    private fun find() {
        val url = firstUrl(input.text.toString())
        if (url == null) { toast("Paste a link first"); return }
        if (!Engine.ready) { toast("The engine is still starting, try again in a moment"); return }
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        resultBox.removeAllViews()
        resultBox.addView(label("Looking for the video and its qualities…", 13f, dim))
        Engine.fetchInfo(url) { info, err -> showResult(info, err) }
    }

    private fun fmtSize(b: Long) = when {
        b <= 0 -> ""
        b >= 1L shl 30 -> String.format("%.1f GB", b / 1073741824.0)
        else -> String.format("%.0f MB", b / 1048576.0)
    }

    private fun showResult(info: VideoInfo?, err: String?) {
        resultBox.removeAllViews()
        if (info == null) {
            val raw = err ?: "unknown error"
            resultBox.addView(label("Could not get this video: " + Engine.friendly(raw), 13f, Color.parseColor("#FF6B6B")))
            val host = runCatching { android.net.Uri.parse(firstUrl(input.text.toString())).host }.getOrNull()
            if (Engine.needsSignIn(raw) && host != null) {
                resultBox.addView(button("Sign in to $host", accent, Color.WHITE) {
                    startActivity(Intent(this, SignInActivity::class.java).putExtra("host", host))
                }, lp(MATCH, dp(46)).apply { topMargin = dp(8) })
                resultBox.addView(label("Sign in once, tap Done, then tap Find video again. Your login stays on this phone.", 12f, dim).apply { setPadding(0, dp(6), 0, 0) })
            } else resultBox.addView(label("The engine was refreshed and retried automatically. If the link opens in a browser, try again later.", 12f, dim))
            return
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(card); setPadding(dp(14), dp(12), dp(14), dp(12)) }
        box.addView(label(info.title, 15f, fg, true).apply { maxLines = 2 })
        val dur = if (info.durationSec > 0) "  -  ${info.durationSec / 60}:${String.format("%02d", info.durationSec % 60)}" else ""
        box.addView(label(info.site + dur + "  -  tap a quality to download", 12f, dim).apply { setPadding(0, dp(2), 0, dp(8)) })
        var rowV: LinearLayout? = null
        info.qualities.forEachIndexed { i, q ->
            if (i % 2 == 0) { rowV = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; box.addView(rowV) }
            val s = fmtSize(q.sizeBytes)
            val b = button(q.label + (if (s.isEmpty()) "" else "\n$s"), if (q.height >= 2160) accent else chipC) {
                Engine.enqueue(info, q); toast("Download started - you can leave the app, it keeps going"); resultBox.removeAllViews(); input.setText("")
            }
            b.textSize = 13f
            rowV!!.addView(b, lp(0, dp(54), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        if (info.qualities.size % 2 == 1) rowV!!.addView(View(this), lp(0, 1, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        resultBox.addView(box)
    }

    private fun render() {
        engineLine.text = Engine.engineStatus + "  (tap to update)"
        listBox.removeAllViews()
        if (Engine.downloads.isEmpty()) { listBox.addView(label("Nothing yet. Paste a link, or share one into MyDM from any app. Share to \"MyDM Quick\" to download in the background without opening the app.", 13f, dim)); return }
        for (d in Engine.downloads) {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(card); setPadding(dp(14), dp(10), dp(14), dp(10)) }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            titles.addView(label(d.title, 14f, fg, true).apply { maxLines = 1 })
            titles.addView(label(d.quality.label + "  -  " + d.status, 12f, if (d.state == State.ERROR) Color.parseColor("#FF6B6B") else dim).apply { maxLines = 3 })
            head.addView(titles, lp(0, WRAP, 1f))
            when (d.state) {
                State.RUNNING, State.QUEUED -> head.addView(button("Cancel", chipC) { Engine.cancel(d) }, lp(WRAP, dp(40)))
                State.DONE -> head.addView(button("Open", accent, Color.WHITE) { open(d) }, lp(WRAP, dp(40)))
                else -> head.addView(button("Remove", chipC) { Engine.downloads.remove(d); render() }, lp(WRAP, dp(40)))
            }
            box.addView(head)
            if (d.state == State.RUNNING || d.state == State.QUEUED) {
                box.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100; progress = d.progress.toInt(); isIndeterminate = d.state == State.QUEUED || d.progress <= 0f
                    progressTintList = ColorStateList.valueOf(accent)
                }, lp(MATCH, WRAP).apply { topMargin = dp(6) })
            }
            listBox.addView(box, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        }
    }

    private fun open(d: Download) {
        val u = d.saved ?: return
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, d.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { toast("No app found to open this file") }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
