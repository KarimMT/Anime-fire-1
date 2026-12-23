package com.animefire.km.data

import android.content.Context
import android.os.Environment
import java.io.File
import java.util.Locale

sealed class DlState {
    object Missing : DlState()
    object Failed : DlState()
    data class Running(val pct: Int, val got: Long, val total: Long, val speed: Long) : DlState()
    data class Paused(val pct: Int, val got: Long, val total: Long) : DlState()
    data class Done(val file: File, val size: Long) : DlState()
}

/** Stored record for one episode download. status: running | paused | failed | done */
data class DlRec(val name: String, val src: String, val status: String, val total: Long, val legacy: Boolean = false)

/** Remembers which downloaded file belongs to which episode ("contentId|episodeId") so it can be played offline. */
object LocalDownloads {
    private const val SEP = '\u0001'
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("af_dl", Context.MODE_PRIVATE)
    fun dir(ctx: Context): File? = ctx.applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

    private fun capPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("af_dl_cap", Context.MODE_PRIVATE)

    /** URL + headers (cookies / referer) of a download captured by the in-app browser, kept so it can be resumed. */
    fun saveCaptured(ctx: Context, key: String, url: String, headers: Map<String, String>) {
        val j = org.json.JSONObject().put("u", url).put("h", org.json.JSONObject(headers))
        capPrefs(ctx).edit().putString(key, j.toString()).apply()
    }

    fun captured(ctx: Context, key: String): Pair<String, Map<String, String>>? {
        val v = capPrefs(ctx).getString(key, null) ?: return null
        return try {
            val j = org.json.JSONObject(v)
            val h = j.optJSONObject("h")
            val m = LinkedHashMap<String, String>()
            h?.keys()?.forEach { k -> m[k] = h.getString(k) }
            j.getString("u") to m
        } catch (_: Exception) { null }
    }

    fun targetFile(ctx: Context, name: String): File? = dir(ctx)?.let { File(it, name) }
    fun partFile(ctx: Context, name: String): File? = dir(ctx)?.let { File(it, "$name.part") }

    fun rec(ctx: Context, key: String): DlRec? {
        val v = prefs(ctx).getString(key, null) ?: return null
        if (v.startsWith("v2$SEP")) {
            val p = v.split(SEP)
            if (p.size < 5) return null
            return DlRec(p[1], p[2], p[3], p[4].toLongOrNull() ?: 0L)
        }
        // legacy format from the DownloadManager version: "id|name"
        val i = v.indexOf('|')
        if (i <= 0) return null
        return DlRec(v.substring(i + 1), "", "done", 0L, legacy = true)
    }

    fun save(ctx: Context, key: String, r: DlRec) {
        prefs(ctx).edit().putString(key, listOf("v2", r.name, r.src, r.status, r.total.toString()).joinToString(SEP.toString())).apply()
    }

    fun setStatus(ctx: Context, key: String, status: String) {
        rec(ctx, key)?.let { if (!it.legacy) save(ctx, key, it.copy(status = status)) }
    }

    fun setTotal(ctx: Context, key: String, total: Long) {
        rec(ctx, key)?.let { if (!it.legacy) save(ctx, key, it.copy(total = total)) }
    }

    fun state(ctx: Context, key: String): DlState {
        val r = rec(ctx, key) ?: return DlState.Missing
        val f = targetFile(ctx, r.name)
        val done = f != null && f.exists() && f.length() > 0
        val hls = r.name.endsWith("/index.m3u8")
        val size = if (!done) 0L else if (hls) treeSize(f!!.parentFile!!) else f!!.length()
        if (r.legacy) return if (done) DlState.Done(f!!, size) else DlState.Missing
        if (r.status == "done") return if (done) DlState.Done(f!!, size) else DlState.Missing
        val p = DownloadEngine.prog(key)
        val partLen = f?.let { if (hls) it.parentFile?.let(::treeSize) ?: 0L else partialBytes(it) } ?: 0L
        val got = if (DownloadEngine.isActive(key) && p != null) p.got else partLen
        val total = if (p != null && p.total > 0) p.total else r.total
        val pct = if (total > 0) (got * 100 / total).toInt().coerceIn(0, 100) else 0
        return when {
            DownloadEngine.isActive(key) -> DlState.Running(pct, got, total, p?.speed ?: 0L)
            r.status == "failed" -> DlState.Failed
            else -> DlState.Paused(pct, got, total) // paused, or interrupted by the app being killed
        }
    }

    /** The finished local file for this episode, or null. */
    fun localFile(ctx: Context, key: String): File? = (state(ctx, key) as? DlState.Done)?.file

    fun delete(ctx: Context, key: String) {
        DownloadEngine.cancel(key)
        val r = rec(ctx, key)
        if (r != null) {
            targetFile(ctx, r.name)?.let { f ->
                if (r.name.endsWith("/index.m3u8")) f.parentFile?.deleteRecursively() else deleteDownloadFiles(f)
            }
        }
        prefs(ctx).edit().remove(key).apply()
        capPrefs(ctx).edit().remove(key).apply()
    }

    private fun treeSize(d: File): Long = d.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun fmtSize(b: Long): String =
        if (b >= 1_073_741_824L) String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
        else String.format(Locale.US, "%.1f MB", b / 1_048_576.0)

    fun fmtSpeed(bps: Long): String = String.format(Locale.US, "%.1f MB/s", bps / 1_048_576.0)
}
