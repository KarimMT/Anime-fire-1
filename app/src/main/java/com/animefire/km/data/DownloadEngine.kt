package com.animefire.km.data

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.animefire.km.MainActivity
import com.animefire.km.R
import com.animefire.km.ui.normSrc
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * In-app downloader: HTTP Range based, so a download can be paused and resumed (also after the app is closed).
 * The partial data lives in "<name>.part" and is renamed to "<name>" when complete.
 */
object DownloadEngine {
    class Prog { @Volatile var got = 0L; @Volatile var total = -1L; @Volatile var speed = 0L }

    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val calls = ConcurrentHashMap<String, MutableSet<Call>>()
    private val progress = ConcurrentHashMap<String, Prog>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()

    fun isActive(key: String) = jobs[key]?.isActive == true
    fun activeKeys(): List<String> = jobs.filter { it.value.isActive }.keys.toList()
    fun activeCount() = activeKeys().size
    fun prog(key: String): Prog? = progress[key]

    /** Start (or continue, if the same file is already partially downloaded) a download. */
    fun start(ctx: Context, key: String, src: String, name: String, firstUrl: String?, headers: Map<String, String>? = null) {
        val app = ctx.applicationContext
        val old = LocalDownloads.rec(app, key)
        if (old != null && !old.legacy && old.status != "done" && old.src == src && old.name == name) {
            if (firstUrl != null && headers != null) LocalDownloads.saveCaptured(app, key, firstUrl, headers)
            resume(app, key, firstUrl); return
        }
        LocalDownloads.delete(app, key)
        LocalDownloads.save(app, key, DlRec(name, src, "running", 0L))
        // a download captured by the in-app browser: remember its URL + cookies so pause / resume keeps working
        if (firstUrl != null && headers != null) LocalDownloads.saveCaptured(app, key, firstUrl, headers)
        launch(app, key, firstUrl)
    }

    fun resume(ctx: Context, key: String, firstUrl: String? = null) {
        val app = ctx.applicationContext
        val r = LocalDownloads.rec(app, key) ?: return
        if (r.legacy || isActive(key)) return
        LocalDownloads.setStatus(app, key, "running")
        launch(app, key, firstUrl)
    }

    fun pause(ctx: Context, key: String) {
        if (!isActive(key)) return
        LocalDownloads.setStatus(ctx.applicationContext, key, "paused")
        jobs[key]?.cancel()
        cancelCalls(key)
    }

    fun pauseAll(ctx: Context) = activeKeys().forEach { pause(ctx, it) }

    fun cancel(key: String) {
        jobs[key]?.cancel()
        cancelCalls(key)
        progress.remove(key)
    }

    private fun cancelCalls(key: String) { calls[key]?.toList()?.forEach { it.cancel() } }

    private fun track(key: String, c: Call) { calls.getOrPut(key) { ConcurrentHashMap.newKeySet() }.add(c) }

    private fun launch(app: Context, key: String, firstUrl: String?) {
        if (isActive(key)) return
        val job = scope.launch(start = CoroutineStart.LAZY) { run(app, key, firstUrl) }
        jobs[key] = job
        job.invokeOnCompletion { jobs.remove(key, job); calls.remove(key); DownloadService.sync(app) }
        job.start()
        DownloadService.sync(app)
    }

    private suspend fun run(app: Context, key: String, firstUrl: String?) {
        val self = currentCoroutineContext().job
        val rec = LocalDownloads.rec(app, key) ?: return
        val dir = LocalDownloads.dir(app)
        if (dir == null) { LocalDownloads.setStatus(app, key, "failed"); return }
        dir.mkdirs()
        val out = File(dir, rec.name)
        val hls = rec.name.endsWith("/index.m3u8")
        val p = progress.getOrPut(key) { Prog() }
        p.speed = 0L
        var lastT = 0L
        var lastB = -1L
        val onProgress: (Long, Long) -> Unit = { got, total ->
            self.ensureActive()
            synchronized(p) {
                p.got = got
                p.total = total
                val now = System.currentTimeMillis()
                if (lastB < 0) { lastT = now; lastB = got }
                else if (now - lastT >= 1000) {
                    p.speed = (got - lastB) * 1000 / (now - lastT)
                    lastT = now; lastB = got
                    if (total > 0) LocalDownloads.setTotal(app, key, total)
                }
            }
        }
        var first = firstUrl
        // a fresh link for every attempt: signed links expire
        for (attempt in 0 until 4) {
            var retry = true
            try {
                val cap = LocalDownloads.captured(app, key)
                val url = first ?: cap?.first ?: Extractors.resolve(rec.src, force = true)?.let { normSrc(it) } ?: throw IOException("resolve")
                first = null
                val headers = LinkedHashMap<String, String>()
                headers["User-Agent"] = UA
                headers.putAll(Extractors.headersFor(url))
                cap?.takeIf { it.first == url }?.second?.let { headers.putAll(it) }
                val ok = if (hls) {
                    HlsDownloader(client) { track(key, it) }.download(url, headers, out.parentFile!!, onProgress = onProgress)
                    true
                } else {
                    val o = ParallelDownloader(client) { track(key, it) }.download(url, headers, out, onProgress = onProgress)
                    if (o is ParallelDownloader.Outcome.Failed) retry = o.retryable
                    o is ParallelDownloader.Outcome.Done
                }
                self.ensureActive()
                if (ok) {
                    LocalDownloads.setStatus(app, key, "done")
                    progress.remove(key)
                    notifyDone(app, (if (hls) rec.name.substringBefore(".hls/") else rec.name))
                    return
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e.message?.startsWith("unsupported") == true || e.message == "live stream") retry = false
            }
            if (self.isCancelled) return // paused or deleted by the user
            if (!retry || attempt == 3) break
            delay(1500L * (attempt + 1))
        }
        if (!self.isCancelled) LocalDownloads.setStatus(app, key, "failed")
    }

    private fun notifyDone(app: Context, name: String) {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            DownloadService.ensureChannel(app)
            val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(app, DownloadService.CH).setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("اكتمل التحميل").setContentText(name).setContentIntent(open).setAutoCancel(true).build()
            NotificationManagerCompat.from(app).notify(name.hashCode(), n)
        } catch (_: Exception) {
        }
    }
}
