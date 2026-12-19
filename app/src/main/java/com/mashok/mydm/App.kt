package com.mashok.mydm

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("done", "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
        Engine.start(this)
    }
}

/** One quality the video can be downloaded in. height: >0 = video up to that height, 0 = best, -1 = audio only. */
class Quality(val label: String, val height: Int, val sizeBytes: Long, val direct: String? = null)

class VideoInfo(val url: String, val title: String, val durationSec: Int, val site: String, val qualities: List<Quality>)

enum class State { QUEUED, RUNNING, DONE, ERROR, CANCELLED }

class Download(val id: String, val url: String, @Volatile var title: String, @Volatile var quality: Quality, val untitled: Boolean = false) {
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

    fun isTikTok(url: String) = "tiktok.com" in url.lowercase()

    private fun safeName(t: String) = t.replace(Regex("[\\\\/:*?\"<>|%\\n\\r#]"), " ").trim().take(80).ifBlank { "TikTok video" }

    /** Backup route for TikTok when the main engine is blocked: a free web service that returns the plain video file. */
    private fun tikTokBackup(url: String): VideoInfo {
        val c = URL("https://www.tikwm.com/api/?hd=1&url=" + URLEncoder.encode(url, "UTF-8")).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
        val body = c.inputStream.bufferedReader().use { it.readText() }
        val j = JSONObject(body)
        val data = j.optJSONObject("data") ?: throw Exception("TikTok backup: " + j.optString("msg", "no video"))
        fun abs(u: String) = if (u.isEmpty() || u.startsWith("http")) u else "https://www.tikwm.com$u"
        val hd = abs(data.optString("hdplay", "")); val sd = abs(data.optString("play", "")); val music = abs(data.optString("music", ""))
        val qs = ArrayList<Quality>()
        if (hd.isNotEmpty()) qs.add(Quality("Best available", 0, data.optLong("hd_size", 0L), hd))
        if (sd.isNotEmpty()) qs.add(Quality(if (hd.isEmpty()) "Best available" else "Smaller file", 1, data.optLong("size", 0L), sd))
        if (qs.isEmpty()) throw Exception("TikTok backup: no video in this post (photo post?)")
        if (music.isNotEmpty()) qs.add(Quality("Audio only (MP3)", -1, 0L, music))
        return VideoInfo(url, safeName(data.optString("title", "")), data.optInt("duration", 0), "TikTok (backup route)", qs)
    }

    private fun info(url: String): VideoInfo {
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
        return VideoInfo(url, j.optString("title", "video"), j.optInt("duration", 0), j.optString("extractor_key", ""), qs)
    }

    /** Asks the site which qualities exist. Calls back on the main thread. */
    fun fetchInfo(url: String, retried: Boolean = false, done: (VideoInfo?, String?) -> Unit) {
        io.execute {
            try {
                val v = info(url)
                main.post { done(v, null) }
            } catch (e: Throwable) {
                if (isTikTok(url)) {
                    val v = runCatching { tikTokBackup(url) }.getOrNull()
                    if (v != null) { main.post { done(v, null) }; return@execute }
                }
                if (!retried && repair()) { fetchInfo(url, true, done); return@execute }
                val msg = e.message ?: "Unknown error"
                main.post { done(null, msg) }
            }
        }
    }

    /** Shared with "MyDM Quick": no questions, best quality, straight to the background. */
    fun quick(url: String) {
        val d = Download(System.currentTimeMillis().toString(), url, "Shared video", Quality("Best available", 0, 0L), untitled = true)
        downloads.add(0, d)
        notifyUi()
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
        pool.execute { run(d) }
    }

    private fun finished(d: Download) {
        runCatching {
            val ok = d.state == State.DONE
            val target = if (ok && d.saved != null) Intent(Intent.ACTION_VIEW).setDataAndType(d.saved, d.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                else Intent(app, MainActivity::class.java)
            val n = Notification.Builder(app, "done")
                .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle(if (ok) "Downloaded: ${d.title}" else "Download failed: ${d.title}")
                .setContentText(d.status)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(app, d.id.hashCode(), target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
            app.getSystemService(NotificationManager::class.java).notify(d.id.hashCode(), n)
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
            var w = 0
            while (!ready && w++ < 240) Thread.sleep(500)      // app was just opened by a share: wait for the engine
            val direct = d.quality.direct
            val req = YoutubeDLRequest(direct ?: d.url)
            req.addOption("-o", dir.absolutePath + (if (direct != null) "/" + safeName(d.title) + ".%(ext)s" else "/%(title).100B.%(ext)s"))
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
            if (d.untitled && direct == null) d.title = file.nameWithoutExtension
            d.saved = save(file, h < 0, d)
            d.progress = 100f; d.state = State.DONE
            d.status = "Saved to " + (if (h < 0) "Music/MyDM" else "Movies/MyDM")
        } catch (e: Throwable) {
            if (d.state != State.CANCELLED && isTikTok(d.url) && d.quality.direct == null) {
                val v = runCatching { tikTokBackup(d.url) }.getOrNull()
                if (v != null) {
                    d.quality = (if (d.quality.height < 0) v.qualities.firstOrNull { it.height < 0 } else null) ?: v.qualities.first()
                    d.title = v.title
                    d.status = "Trying the backup route…"; notifyUi()
                    runCatching { dir.deleteRecursively() }; run(d, retried); return
                }
            }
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
        if (d.state == State.DONE || d.state == State.ERROR) finished(d)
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
