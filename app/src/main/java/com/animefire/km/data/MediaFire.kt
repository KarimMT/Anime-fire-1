package com.animefire.km.data

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Turns a MediaFire page link (mediafire.com/file/...) into the current direct download link,
 * which is what ExoPlayer / DownloadManager need. Direct links expire, so results are cached briefly
 * and re-resolved on demand.
 */
object MediaFire {
    private val PAGE = Regex("^https?://(www\\.|m\\.)?mediafire\\.com/", RegexOption.IGNORE_CASE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private val cache = ConcurrentHashMap<String, Pair<Long, String>>()
    private const val TTL_MS = 10 * 60_000L
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    fun isPage(url: String) = PAGE.containsMatchIn(url.trim())

    /** Returns a playable/downloadable URL, or null if a MediaFire page could not be resolved. */
    suspend fun resolve(url: String, force: Boolean = false): String? {
        val u = url.trim()
        if (!isPage(u)) return normSrcLocal(u)
        val hit = cache[u]
        if (!force && hit != null && System.currentTimeMillis() - hit.first < TTL_MS) return hit.second
        val direct = withContext(Dispatchers.IO) { fetch(u) } ?: return null
        cache[u] = System.currentTimeMillis() to direct
        return direct
    }

    fun invalidate(url: String) { cache.remove(url.trim()) }

    private fun normSrcLocal(u: String) = u

    private const val UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    /** mediafire.com/view/ID, /download/ID, /?ID, /file_premium/ID ... -> the canonical file page. */
    private fun canonical(u: String): String {
        val id = Regex("""mediafire\.com/(?:file|view|download|file_premium)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1)
            ?: Regex("""mediafire\.com/\?([A-Za-z0-9]{8,})""", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1)
        return if (id != null) "https://www.mediafire.com/file/$id" else u
    }

    /** Desktop page first (most stable markup), then the mobile one; a different markup/UA often succeeds when the other fails. */
    private fun fetch(pageUrl: String): String? {
        val url = canonical(pageUrl)
        for (ua in listOf(UA_DESKTOP, UA)) {
            val r = try { fetchOnce(url, ua) } catch (e: Exception) { if (e is CancellationException) throw e; null }
            if (r != null) return r
        }
        return null
    }

    private fun fetchOnce(pageUrl: String, ua: String): String? {
        val req = Request.Builder().url(pageUrl).header("User-Agent", ua)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9").header("Referer", "https://www.mediafire.com/").build()
        return client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val type = r.header("Content-Type").orEmpty().lowercase()
            // Already a file (redirected straight to the download host)
            if (!type.startsWith("text/html")) return@use r.request.url.toString()
            extract(r.body?.string().orEmpty())
        }
    }

    private fun decodeB64(b: String): String? {
        val t = b.trim().let { it + "=".repeat((4 - it.length % 4) % 4) }
        for (flag in intArrayOf(Base64.DEFAULT, Base64.URL_SAFE)) {
            val r = runCatching { String(Base64.decode(t, flag), Charsets.UTF_8).trim() }.getOrNull()
            if (r != null && r.startsWith("http")) return r
        }
        return null
    }

    private fun abs(u: String) = clean(if (u.startsWith("//")) "https:$u" else u)

    private fun extract(raw: String): String? {
        if (raw.isEmpty()) return null
        val html = raw.replace("\\/", "/")
        // 1) Scrambled (base64) link used by newer pages (any quote style)
        Regex("""data-scrambled-url\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)
            ?.let { decodeB64(it) }?.let { return clean(it) }
        // 2) The download button's href (only if it points at a MediaFire download host)
        Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).map { it.value }
            .filter { it.contains("downloadButton") || it.contains("Download file", true) }
            .forEach { tag ->
                Regex("""href\s*=\s*["']((?:https?:)?//download[^"']+)["']""").find(tag)?.groupValues?.get(1)?.let { return abs(it) }
            }
        // 3) Any direct-download host URL in the page
        Regex("""(?:https?:)?//download[0-9]*\.mediafire\.com/[^"'\s<>\\]+""").find(html)?.value?.let { return abs(it) }
        return null
    }

    private fun clean(u: String) = u.replace("&amp;", "&").trim()
}
