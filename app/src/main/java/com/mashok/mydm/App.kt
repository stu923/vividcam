package com.mashok.mydm

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Engine.start(this)
    }
}

/** One quality the video can be downloaded in. height: >0 = video up to that height, 0 = best, -1 = audio only. */
class Quality(val label: String, val height: Int, val sizeBytes: Long)

class VideoInfo(val url: String, val title: String, val durationSec: Int, val site: String, val qualities: List<Quality>)

enum class State { QUEUED, RUNNING, DONE, ERROR, CANCELLED }

class Download(val id: String, val url: String, val title: String, val quality: Quality) {
    @Volatile var state = State.QUEUED
    @Volatile var progress = 0f
    @Volatile var status = "Waiting…"
    @Volatile var saved: Uri? = null
    @Volatile var mime = "video/mp4"
}

object Engine {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()          // engine start, updates, info
    private val pool = Executors.newFixedThreadPool(2)            // two downloads at a time
    private lateinit var app: Context

    @Volatile var ready = false
    @Volatile var engineStatus = "Starting the download engine…"
    val downloads = CopyOnWriteArrayList<Download>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyUi() = main.post { listeners.forEach { it() } }

    fun activeCount() = downloads.count { it.state == State.QUEUED || it.state == State.RUNNING }

    fun start(ctx: Context) {
        app = ctx.applicationContext
        io.execute {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
                engineStatus = "Engine ready (${version()})"
                notifyUi()
                // sites change often: refresh the engine automatically once a day
                val sp = app.getSharedPreferences("mydm", Context.MODE_PRIVATE)
                if (System.currentTimeMillis() - sp.getLong("lastUpdate", 0L) > 24L * 3600 * 1000) updateNow()
            } catch (e: Throwable) {
                engineStatus = "Engine failed to start: ${e.message}"
                notifyUi()
            }
        }
    }

    private fun version(): String = runCatching { YoutubeDL.getInstance().versionName(app) }.getOrNull() ?: "built-in"

    private fun updateNow() {
        engineStatus = "Updating engine…"; notifyUi()
        engineStatus = try {
            YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
            app.getSharedPreferences("mydm", Context.MODE_PRIVATE).edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
            "Engine up to date (${version()})"
        } catch (e: Throwable) {
            "Engine update failed (no internet?) - using ${version()}"
        }
        notifyUi()
    }

    fun updateEngine() { if (ready) io.execute { updateNow() } }

    private var lastRepair = 0L
    /** A link failed: sites change, so refresh the engine (at most every 10 min) and say whether a retry makes sense. */
    @Synchronized private fun repair(): Boolean {
        if (System.currentTimeMillis() - lastRepair < 10 * 60 * 1000) return false
        lastRepair = System.currentTimeMillis()
        updateNow()
        return true
    }

    private fun cookies(req: YoutubeDLRequest) {
        val f = Cookies.file(app)
        if (f.exists() && f.length() > 30) req.addOption("--cookies", f.absolutePath)
    }

    /** Turns the engine's technical error into a short, plain one. */
    fun friendly(raw: String): String {
        val m = raw.lines().lastOrNull { it.isNotBlank() } ?: return "Unknown error"
        val l = m.lowercase()
        return when {
            needsSignIn(m) -> "This site wants you to sign in before it gives the video."
            "drm" in l -> "This video is copy-protected (DRM). No downloader can save it."
            "unsupported url" in l -> "No video was found at this link."
            "not found" in l || "404" in l || "unavailable" in l || "removed" in l -> "The video was not found (deleted, private, or a wrong link)."
            "unable to download" in l || "timed out" in l || "network" in l || "resolve" in l -> "Network problem. Check your internet and try again."
            else -> m.removePrefix("ERROR: ").take(220)
        }
    }
    fun needsSignIn(raw: String): Boolean {
        val l = raw.lowercase()
        return "sign in" in l || "logged-in" in l || "log in" in l || "login" in l || "--cookies" in l || "private" in l && "account" in l
    }

    private fun size(f: JSONObject): Long {
        val a = f.optLong("filesize", 0L)
        return if (a > 0) a else f.optLong("filesize_approx", 0L)
    }

    /** Asks the site which qualities exist. Calls back on the main thread. */
    fun fetchInfo(url: String, retried: Boolean = false, done: (VideoInfo?, String?) -> Unit) {
        io.execute {
            try {
                val req = YoutubeDLRequest(url)
                req.addOption("-J"); req.addOption("--no-playlist"); req.addOption("--no-warnings")
                cookies(req)
                val out = YoutubeDL.getInstance().execute(req, null, null).out
                val line = out.lines().lastOrNull { it.trim().startsWith("{") } ?: throw Exception("No video found at this link")
                val j = JSONObject(line)
                val formats = j.optJSONArray("formats")
                val byHeight = HashMap<Int, Long>()
                var audio = 0L; var hasAudio = false
                if (formats != null) for (i in 0 until formats.length()) {
                    val f = formats.getJSONObject(i)
                    val v = f.optString("vcodec", "none"); val a = f.optString("acodec", "none")
                    val h = f.optInt("height", 0)
                    if (v != "none" && h > 0) byHeight[h] = maxOf(byHeight[h] ?: 0L, size(f))
                    else if (v == "none" && a != "none") { hasAudio = true; audio = maxOf(audio, size(f)) }
                }
                val qs = ArrayList<Quality>()
                qs.add(Quality("Best available", 0, 0L))
                byHeight.keys.sortedDescending().forEach { h ->
                    val name = when { h >= 4320 -> "8K"; h >= 2160 -> "4K"; h >= 1440 -> "2K"; else -> "" }
                    val s = byHeight[h] ?: 0L
                    qs.add(Quality("${h}p" + (if (name.isEmpty()) "" else " $name"), h, if (s > 0) s + audio else 0L))
                }
                qs.add(Quality("Audio only (MP3)", -1, if (hasAudio) audio else 0L))
                val info = VideoInfo(url, j.optString("title", "video"), j.optInt("duration", 0), j.optString("extractor_key", ""), qs)
                main.post { done(info, null) }
            } catch (e: Throwable) {
                if (!retried && repair()) { fetchInfo(url, true, done); return@execute }
                val msg = e.message ?: "Unknown error"
                main.post { done(null, msg) }
            }
        }
    }

    fun enqueue(info: VideoInfo, q: Quality) {
        val d = Download(System.currentTimeMillis().toString(), info.url, info.title, q)
        downloads.add(0, d)
        notifyUi()
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        pool.execute { run(d) }
    }

    fun cancel(d: Download) {
        if (d.state == State.QUEUED || d.state == State.RUNNING) {
            d.state = State.CANCELLED; d.status = "Cancelled"
            runCatching { YoutubeDL.getInstance().destroyProcessById(d.id) }
            notifyUi()
        }
    }

    private fun run(d: Download, retried: Boolean = false) {
        if (d.state == State.CANCELLED) return
        val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "tmp/${d.id}")
        try {
            dir.mkdirs()
            d.state = State.RUNNING; d.status = "Starting…"; notifyUi()
            val req = YoutubeDLRequest(d.url)
            req.addOption("-o", dir.absolutePath + "/%(title).100B.%(ext)s")
            req.addOption("--no-playlist"); req.addOption("--no-mtime"); req.addOption("--no-warnings")
            req.addOption("--concurrent-fragments", 4)
            cookies(req)
            val h = d.quality.height
            if (h < 0) {
                req.addOption("-f", "ba/b"); req.addOption("-x"); req.addOption("--audio-format", "mp3")
                d.mime = "audio/mpeg"
            } else {
                req.addOption("-f", if (h == 0) "bv*+ba/b" else "bv*[height<=$h]+ba/b[height<=$h]/b")
                req.addOption("-S", "res,vcodec:h264,acodec:m4a")
                req.addOption("--merge-output-format", "mp4")
            }
            var last = 0L
            YoutubeDL.getInstance().execute(req, d.id) { progress, eta, _ ->
                d.progress = progress.coerceIn(0f, 100f)
                d.status = if (progress >= 100f) "Finishing…" else "${progress.toInt()}%" + (if (eta > 0) "  -  ${eta / 60}m ${eta % 60}s left" else "")
                val now = System.currentTimeMillis()
                if (now - last > 400) { last = now; notifyUi() }
            }
            if (d.state == State.CANCELLED) return
            d.status = "Saving…"; notifyUi()
            val file = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.maxByOrNull { it.length() }
                ?: throw Exception("Download finished but no file was produced")
            d.saved = save(file, h < 0, d)
            d.progress = 100f; d.state = State.DONE
            d.status = "Saved to " + (if (h < 0) "Music/MyDM" else "Movies/MyDM")
        } catch (e: Throwable) {
            if (d.state != State.CANCELLED && !retried && d.progress < 1f) {
                d.status = "Failed once - refreshing the engine and retrying…"; notifyUi()
                if (repair()) { runCatching { dir.deleteRecursively() }; run(d, true); return }
            }
            if (d.state != State.CANCELLED) {
                d.state = State.ERROR
                d.status = friendly(e.message ?: "Failed")
            }
        } finally {
            runCatching { dir.deleteRecursively() }
            notifyUi()
        }
    }

    private fun save(file: File, audio: Boolean, d: Download): Uri {
        val ext = file.extension.lowercase()
        val mime = when (ext) {
            "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "opus", "ogg" -> "audio/ogg"
            else -> if (audio) "audio/*" else "video/*"
        }
        d.mime = mime
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (audio) "Music/MyDM" else "Movies/MyDM")
        }
        val collection = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val uri = app.contentResolver.insert(collection, values) ?: throw Exception("Could not create the file in storage")
        app.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
            ?: throw Exception("Could not write to storage")
        return uri
    }
}
