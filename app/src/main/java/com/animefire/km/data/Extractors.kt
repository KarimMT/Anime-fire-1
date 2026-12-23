package com.animefire.km.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Turns "embed page" links (mp4upload, streamtape, doodstream, ok.ru, Google Drive and packed-JS players such as
 * StreamWish / FileMoon / MixDrop ...) into a direct video URL that ExoPlayer can play, plus the headers that host
 * requires (usually Referer). MediaFire pages are delegated to [MediaFire]. Results are cached briefly because
 * these links expire.
 *
 * Hosts change their pages often: when one stops working, only its small `run*` function needs updating.
 */
object Extractors {
    class Result(val url: String, val headers: Map<String, String>)
    private class Page(val body: String, val url: String)

    private const val UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private const val TTL_MS = 8 * 60_000L
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).build()
    private val cache = ConcurrentHashMap<String, Pair<Long, Result>>()
    private val heads = ConcurrentHashMap<String, Map<String, String>>()

    /** anime3rb pages that never carry a video (home, title/genre lists, account, premium ...); every other page is tried. */
    private val A3_NOT_VIDEO = Regex("""^https?://[^/]+/?(?:$|[?#]|(?:titles|genre|login|register|premium|stremio|iptv|hevc|download|search|user|notifications)(?:[/?#]|$))""", RegexOption.IGNORE_CASE)

    private val PACKED_HOSTS = listOf(
        "streamwish", "wishembed", "hlswish", "awish", "strwish", "sfastwish", "dwish", "wishfast", "swhoi", "embedwish",
        "filelions", "vidhide", "vidhidepro", "filemoon", "moonplayer", "mixdrop", "mxdrop", "mdfx9dc8n", "vidmoly",
        "uqload", "upstream", "vtube", "streamhub", "luluvdo", "lulustream",
    )

    private fun hostOf(u: String) = Regex("^https?://([^/:?#]+)", RegexOption.IGNORE_CASE).find(u.trim())?.groupValues?.get(1)?.lowercase()?.removePrefix("www.")

    private fun kindOf(u: String): String? {
        if (Mega.isLink(u)) return "mega"
        val h = hostOf(u) ?: return null
        return when {
            h.endsWith("mp4upload.com") -> "mp4upload"
            h.contains("streamtape") || h.contains("strtape") || h.startsWith("stape.") -> "streamtape"
            h.contains("dood") || h.contains("d000d") || h.contains("d0o0d") || h.contains("ds2play") || h.contains("ds2video") || h.startsWith("dsvplay") -> "dood"
            h == "ok.ru" || h == "m.ok.ru" || h == "odnoklassniki.ru" -> if (Regex("""(?:videoembed|video)/\d+""").containsMatchIn(u)) "okru" else null
            h == "gofile.io" -> if (Regex("""/d/[A-Za-z0-9]+""").containsMatchIn(u)) "gofile" else null
            h == "drive.google.com" -> if (Regex("""/file/d/[\w-]+|[?&]id=[\w-]+""").containsMatchIn(u)) "drive" else null
            (h.startsWith("anime3rb.") || h.contains(".anime3rb.")) && !h.endsWith(".app") -> if (A3_NOT_VIDEO.containsMatchIn(u)) null else "anime3rb"
            PACKED_HOSTS.any { h.contains(it) } -> "generic"
            else -> null
        }
    }

    /** True when [url] must be resolved to a direct link before playing (MediaFire or any supported host). */
    fun isPage(url: String) = MediaFire.isPage(url) || kindOf(url) != null

    /** Headers (Referer ...) to send when requesting a URL returned by [resolve]. */
    fun headersFor(url: String): Map<String, String> = heads[url] ?: emptyMap()

    fun putHeaders(url: String, h: Map<String, String>) { heads[url] = h }

    fun invalidate(url: String) { Mega.invalidateLink(url); MediaFire.invalidate(url); cache.remove(url.trim()); qcache.remove(url.trim().substringBefore('#')) }

    suspend fun resolve(url: String, force: Boolean = false): String? {
        val u = url.trim()
        val kind = kindOf(u)
        if (kind == null || MediaFire.isPage(u)) return MediaFire.resolve(u, force)
        if (kind == "mega") return Mega.playerUrl(u)   // decrypted on the fly by MegaDataSource, nothing to fetch here
        val hit = cache[u]
        if (!force && hit != null && System.currentTimeMillis() - hit.first < TTL_MS) return hit.second.url
        val r = withContext(Dispatchers.IO) {
            try {
                when (kind) {
                    "mp4upload" -> runMp4upload(u)
                    "streamtape" -> runStreamtape(u)
                    "dood" -> runDood(u)
                    "okru" -> runOkru(u)
                    "drive" -> runDrive(u)
                    "gofile" -> runGofile(u)
                    "anime3rb" -> runAnime3rb(u)
                    else -> runGeneric(u)
                }
            } catch (e: Exception) { if (e is CancellationException) throw e; null }
        } ?: return null
        heads[r.url] = r.headers
        cache[u] = System.currentTimeMillis() to r
        return r.url
    }

    // ---------------------------------------------------------------- hosts

    private fun runMp4upload(u: String): Result? {
        val id = Regex("""mp4upload\.com/(?:embed-)?([A-Za-z0-9]+)""").find(u)?.groupValues?.get(1) ?: return null
        val ref = "https://www.mp4upload.com/"
        val page = get("https://www.mp4upload.com/embed-$id.html", ref) ?: return null
        val t = withUnpacked(page.body)
        val link = Regex("""src\s*[:(]\s*["'](https?://[^"']+\.mp4[^"']*)["']""").find(t)?.groupValues?.get(1)
            ?: Regex("""["'](https?://[^"']+\.mp4[^"']*)["']""").find(t)?.groupValues?.get(1) ?: return null
        return Result(clean(link), mapOf("Referer" to ref))
    }

    private fun runStreamtape(u: String): Result? {
        val id = Regex("""/(?:e|v|d)/([A-Za-z0-9]+)""").find(u)?.groupValues?.get(1) ?: return null
        val host = hostOf(u) ?: return null
        val page = get("https://$host/e/$id", "https://$host/") ?: return null
        val exprs = Regex("""getElementById\(['"](?:robotlink|ideoooolink|norobotlink)['"]\)\.innerHTML\s*=\s*([^;]+);""")
            .findAll(page.body).map { it.groupValues[1] }.toList()
        for (e in exprs.reversed()) {
            val first = Regex("""^\s*['"]([^'"]+)['"]""").find(e)?.groupValues?.get(1) ?: continue
            var tail = ""
            Regex("""\(\s*['"]([^'"]+)['"]\s*\)\.substring\((\d+)\)(?:\.substring\((\d+)\))?""").find(e)?.let { m ->
                var t = m.groupValues[1].substring(m.groupValues[2].toInt().coerceAtMost(m.groupValues[1].length))
                m.groupValues[3].toIntOrNull()?.let { n -> t = t.substring(n.coerceAtMost(t.length)) }
                tail = t
            }
            val s = (first + tail).trimStart('/')
            val full = if (s.startsWith("get_video")) "https://$host/$s" else "https://$s"
            return Result(clean(full), mapOf("Referer" to "https://$host/"))
        }
        return null
    }

    private fun runDood(u: String): Result? {
        val id = Regex("""/(?:e|d|v)/([A-Za-z0-9]+)""").find(u)?.groupValues?.get(1) ?: return null
        val h0 = hostOf(u) ?: return null
        val page = get("https://$h0/e/$id", "https://$h0/") ?: return null
        val host = hostOf(page.url) ?: h0                      // dood domains redirect between mirrors
        val md5 = Regex("""/pass_md5/[^'"]+""").find(page.body)?.value ?: return null
        val token = md5.substringAfterLast('/')
        val base = get("https://$host$md5", page.url)?.body?.trim() ?: return null
        if (!base.startsWith("http")) return null
        val alnum = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = (1..10).map { alnum.random() }.joinToString("")
        return Result("$base$rnd?token=$token&expiry=${System.currentTimeMillis()}", mapOf("Referer" to "https://$host/"))
    }

    private fun runOkru(u: String): Result? {
        val id = Regex("""(?:videoembed|video)/(\d+)""").find(u)?.groupValues?.get(1) ?: return null
        val page = get("https://ok.ru/videoembed/$id", "https://ok.ru/") ?: return null
        val t = page.body.replace("&quot;", "\"").replace("&amp;", "&")
            .replace("\\\\u0026", "&").replace("\\u0026", "&").replace("\\\"", "\"").replace("\\\\/", "/").replace("\\/", "/")
        Regex("\"hlsManifestUrl\":\"([^\"]+)\"").find(t)?.groupValues?.get(1)?.let { return Result(clean(it), mapOf("Referer" to "https://ok.ru/")) }
        val order = listOf("full", "hd", "sd", "low", "lowest", "mobile")
        val best = Regex("\"name\":\"(\\w+)\",\"url\":\"([^\"]+)\"").findAll(t)
            .map { it.groupValues[1] to it.groupValues[2] }.filter { it.second.startsWith("http") }
            .sortedBy { order.indexOf(it.first).let { i -> if (i < 0) 99 else i } }.firstOrNull() ?: return null
        return Result(clean(best.second), mapOf("Referer" to "https://ok.ru/"))
    }

    /** Public files only. Private files fail at playback and the player offers "open link". */
    /** XFileSharing hosts (uqload ...): the player lives on /embed-CODE.html, not on the /d/CODE_n download page. */
    private fun normalizeEmbed(u: String): String {
        val h = hostOf(u) ?: return u
        if (!h.contains("uqload")) return u
        val code = Regex("""uqload\.[a-z]+/(?:embed-|d/)?([a-z0-9]{8,16})(?:_[nhlo])?(?:\.html)?""", RegexOption.IGNORE_CASE)
            .find(u)?.groupValues?.get(1) ?: return u
        return "https://$h/embed-$code.html"
    }

    // ---- Gofile: guest account -> /contents with the dynamic X-Website-Token -> file link + accountToken cookie.
    // The token formula and salt are what the website currently uses; they change from time to time, in which
    // case this returns null and the app falls back to the in-app browser / external download.
    @Volatile private var gofileSalt = "gf2026x"
    private fun sha256Hex(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun refreshGofileSalt() {
        try {
            val js = get("https://gofile.io/dist/js/wt.obf.js", "https://gofile.io/")?.body.orEmpty()
            Regex("""["'](gf\d{4}[a-z0-9]{1,4})["']""").find(js)?.groupValues?.get(1)?.let { gofileSalt = it }
        } catch (_: Exception) {}
    }

    private fun runGofile(u: String): Result? {
        val id = Regex("""gofile\.io/d/([A-Za-z0-9]+)""").find(u)?.groupValues?.get(1) ?: return null
        val ua = UA
        val acc = client.newCall(Request.Builder().url("https://api.gofile.io/accounts").header("User-Agent", ua)
            .post("{}".toRequestBody("application/json".toMediaType())).build()).execute().use { it.body?.string().orEmpty() }
        val token = JSONObject(acc).optJSONObject("data")?.optString("token").orEmpty()
        if (token.isEmpty()) return null
        refreshGofileSalt()
        for (salt in listOf(gofileSalt, "gf2026x").distinct()) {
            val wt = sha256Hex("$ua::en-GB::$token::${System.currentTimeMillis() / 1000 / 14400}::$salt")
            val req = Request.Builder()
                .url("https://api.gofile.io/contents/$id?contentFilter=&page=1&pageSize=1000&sortField=name&sortDirection=1")
                .header("User-Agent", ua).header("Authorization", "Bearer $token").header("X-Website-Token", wt)
                .header("X-BL", "en-GB").header("Referer", "https://gofile.io/").build()
            val txt = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val j = try { JSONObject(txt) } catch (_: Exception) { continue }
            if (j.optString("status") != "ok") continue
            val data = j.optJSONObject("data") ?: continue
            val kids = data.optJSONObject("children") ?: data.optJSONObject("contents") ?: continue
            var best: JSONObject? = null
            for (k in kids.keys()) {
                val f = kids.optJSONObject(k) ?: continue
                if (f.optString("type", "file") != "file" || f.optString("link").isEmpty()) continue
                val isVideo = f.optString("mimetype").startsWith("video") || Regex("""\.(mp4|mkv|webm|m4v|mov)$""", RegexOption.IGNORE_CASE).containsMatchIn(f.optString("name"))
                if (best == null || (isVideo && !(best.optString("mimetype").startsWith("video")))) best = f
            }
            val link = best?.optString("link").orEmpty()
            if (link.isNotEmpty()) return Result(link, mapOf("Cookie" to "accountToken=$token", "Referer" to "https://gofile.io/", "User-Agent" to ua))
        }
        return null
    }

    /** One quality of an anime3rb episode. The signed link is only valid for a few hours. */
    class Quality(val height: Int, val hevc: Boolean, val size: String, val url: String, val group: String = "",
                  val version: Int = 0, val alternates: List<String> = emptyList()) {
        val key: String get() = (if (group.isNotEmpty()) Integer.toHexString(group.hashCode()) + "_" else "") + "${height}p" + (if (hevc) "-hevc" else "")
        val label: String get() = if (height > 0) "$height" else "أصلية"   // the number only
    }

    private val qcache = ConcurrentHashMap<String, Pair<Long, List<Quality>>>()

    /** Key ("720p") of the quality the user picked last; it is the default for the next anime3rb episode. */
    @Volatile var preferredQuality: String = ""

    fun isAnime3rb(u: String) = kindOf(u.trim()) == "anime3rb"

    /** Source URL to store with a download, so that a paused download is resumed from the SAME quality. */
    fun withQuality(pageUrl: String, q: Quality) = pageUrl.substringBefore('#') + "#q=" + q.key

    private fun wantedKey(u: String) = u.substringAfter("#q=", "").takeIf { it.isNotEmpty() }

    /** All qualities offered by an anime3rb episode page, best first (H.264 before HEVC at the same height). */
    suspend fun qualities(url: String, force: Boolean = false): List<Quality> {
        val u = url.trim().substringBefore('#')
        if (kindOf(u) != "anime3rb") return emptyList()
        val hit = qcache[u]
        if (!force && hit != null && System.currentTimeMillis() - hit.first < TTL_MS) return hit.second
        val list = withContext(Dispatchers.IO) {
            try { parseAnime3rb(u) } catch (e: Exception) { if (e is CancellationException) throw e; emptyList() }
        }
        if (list.isNotEmpty()) qcache[u] = System.currentTimeMillis() to list
        return list
    }

    /** One entry per resolution for the pickers (H.264 preferred over HEVC). */
    fun onePerHeight(list: List<Quality>): List<Quality> =
        list.sortedBy { it.hevc }.distinctBy { it.height }.sortedByDescending { it.height }

    /** Default quality: the user's last choice when this episode has it, else the best non-HEVC one. */
    fun pickQuality(list: List<Quality>): Quality? =
        list.firstOrNull { it.key == preferredQuality } ?: list.firstOrNull { !it.hevc } ?: list.firstOrNull()

    /**
     * anime3rb.com episode page -> signed direct-download links (`/download/<uuid>?expires=..&signature=..`).
     * Each quality label ("[1080p]", "[1080p HEVC]") sits in the markup just before its link and the size
     * ("[404.12 ميغابايت]") inside it.
     */
    private fun parseAnime3rb(u: String): List<Quality> {
        val page = getRetry(u, "https://anime3rb.com/") ?: return emptyList()
        val html = page.body.replace("&amp;", "&").replace("\\/", "/")
        val origin = Regex("^(https?://[^/]+)", RegexOption.IGNORE_CASE).find(page.url)?.groupValues?.get(1) ?: "https://anime3rb.com"
        val href = Regex("""href\s*=\s*["']((?:https?://[^"'\s]*)?/download/[0-9a-fA-F-]{36}\?[^"'\s]+)["']""")
        val qual = Regex("""(\d{3,4})p(\s*HEVC)?""", RegexOption.IGNORE_CASE)
        val sizeRx = Regex("""\[\s*([\d.,]+)\s*(ميغابايت|ميجابايت|غيغابايت|جيجابايت|MB|GB)\s*\]""", RegexOption.IGNORE_CASE)
        val tags = Regex("<[^>]*>")
        val hdr = mapOf("Referer" to "$origin/", "User-Agent" to UA)
        val grp = Regex("""ترجمة\s+([^\[\]]{1,40}?)\s+(?:جودة|تحميل|\[)""")   // "ترجمة Crunchyroll" heading of a download section
        val out = ArrayList<Quality>()
        var prevEnd = 0
        var group = ""
        for (m in href.findAll(html)) {
            val label = html.substring(prevEnd, m.range.first).replace(tags, " ").takeLast(400)
            prevEnd = m.range.last + 1
            grp.findAll(label).lastOrNull()?.let { group = it.groupValues[1].trim() }
            val q = qual.findAll(label).lastOrNull()
            val inner = html.substring(prevEnd, minOf(html.length, prevEnd + 400)).substringBefore("</a>").replace(tags, " ")
            val size = sizeRx.find(inner)?.let { it.groupValues[1] + " " + it.groupValues[2] } ?: ""
            val link = clean(m.groupValues[1].let { if (it.startsWith("/")) origin + it else it })
            out += Quality(q?.groupValues?.get(1)?.toIntOrNull() ?: 0, !q?.groupValues?.get(2).isNullOrBlank(), size, link, group)
        }
        // translation groups are only told apart when the page really offers more than one; otherwise they are ignored
        val groups = out.map { it.group }.distinct()
        val flat = if (groups.size > 1) out else out.map { Quality(it.height, it.hevc, it.size, it.url) }
        val order = groups.withIndex().associate { it.value to it.index }
        // second extractor: the streams of the embedded player; merged with the page's download links
        val streams = runCatching {
            val player = PlayerSources.playerUrl(page.body) ?: return@runCatching emptyList<Quality>()
            val ref = Regex("^(https?://[^/]+)").find(player)?.groupValues?.get(1) ?: origin
            val ph = mapOf("Referer" to "$ref/", "User-Agent" to UA)
            val html2 = getRetry(player, page.url)?.body ?: return@runCatching emptyList<Quality>()
            PlayerSources.sources(html2).map { s -> heads[s.url] = ph; Quality(s.height, false, "", s.url) }
        }.getOrDefault(emptyList())
        flat.forEach { heads[it.url] = hdr }
        val list = (flat + streams).groupBy { it.key }.values.map { same ->
            val q = same.first()
            val played = streams.map { it.url }.toSet()   // player streams are tried before download-page links
            val urls = same.map { it.url }.distinct().sortedBy { if (it in played) 0 else 1 }
            val v = if (groups.size > 1 && q.group.isNotEmpty()) (order[q.group] ?: 0) + 1 else 0
            Quality(q.height, q.hevc, q.size, urls.first(), q.group, v, urls.drop(1))
        }
            .sortedWith(compareBy<Quality> { order[it.group] ?: 0 }.thenByDescending { it.height }.thenBy { it.hevc })
        return list
    }

    private fun getRetry(url: String, referer: String): Page? {
        for (attempt in 0..2) {
            get(url, referer)?.let { return it }
            if (attempt < 2) Thread.sleep(600L * (attempt + 1))
        }
        return null
    }

    private fun runAnime3rb(u: String): Result? {
        val list = parseAnime3rb(u.substringBefore('#'))
        val want = wantedKey(u)
        // a stored quality ("#q=720p", set by downloads) must resolve to exactly that file, never to another one
        val q = if (want != null) list.firstOrNull { it.key == want } else pickQuality(list)
        return q?.let { Result(it.url, heads[it.url].orEmpty()) }
    }

    private fun runDrive(u: String): Result? {
        val id = Regex("""/file/d/([\w-]+)""").find(u)?.groupValues?.get(1)
            ?: Regex("""[?&]id=([\w-]+)""").find(u)?.groupValues?.get(1) ?: return null
        return Result("https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t", emptyMap())
    }

    /** StreamWish / FileMoon / MixDrop / Uqload ...: find the m3u8 / mp4 in the page or in its packed JS. */
    private fun runGeneric(u0: String): Result? {
        val u = normalizeEmbed(u0)
        val origin = Regex("^(https?://[^/]+)", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1) ?: return null
        val page = get(u, "$origin/") ?: return null
        val t = withUnpacked(page.body).replace("\\/", "/")
        val m3u8 = Regex("""["']((?:https?:)?//[^"'\s\\]+?\.m3u8[^"'\s\\]*)["']""").find(t)?.groupValues?.get(1)
        val mp4 = Regex("""["']((?:https?:)?//[^"'\s\\]+?\.mp4[^"'\s\\]*)["']""").find(t)?.groupValues?.get(1)
        val wurl = Regex("""wurl\s*=\s*["']([^"']+)["']""").find(t)?.groupValues?.get(1)       // MixDrop
        val link = m3u8 ?: mp4 ?: wurl ?: return null
        val full = clean(if (link.startsWith("//")) "https:$link" else link)
        val po = Regex("^(https?://[^/]+)").find(page.url)?.groupValues?.get(1) ?: origin
        return Result(full, mapOf("Referer" to "$po/", "Origin" to po))
    }

    // ---------------------------------------------------------------- helpers

    private fun clean(u: String) = u.replace("&amp;", "&").replace("\\u0026", "&").trim()

    private fun get(url: String, referer: String?): Page? {
        val rb = Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "en-US,en;q=0.9")
        if (referer != null) rb.header("Referer", referer)
        return client.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) null else Page(r.body?.string().orEmpty(), r.request.url.toString())
        }
    }

    /** Page text followed by the decoded content of every `eval(function(p,a,c,k,e,d)...)` block (Dean Edwards packer). */
    private fun withUnpacked(html: String): String {
        val sb = StringBuilder(html)
        Regex("""\}\('(.*?)',\s*(\d+),\s*(\d+),\s*'(.*?)'\.split\('\|'\)""", RegexOption.DOT_MATCHES_ALL).findAll(html).forEach { m ->
            runCatching { sb.append('\n').append(unpack(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[4].split("|"))) }
        }
        return sb.toString()
    }

    private fun unpack(payload: String, radix: Int, words: List<String>): String {
        val p = payload.replace("\\'", "'").replace("\\\\", "\\")
        fun digit(c: Char) = when (c) { in '0'..'9' -> c - '0'; in 'a'..'z' -> c - 'a' + 10; in 'A'..'Z' -> c - 'A' + 36; else -> 99 }
        return Regex("""\b\w+\b""").replace(p) { m ->
            var n = 0; var ok = true
            for (c in m.value) { val d = digit(c); if (d >= radix) { ok = false; break }; n = n * radix + d }
            val w = if (ok) words.getOrNull(n) else null
            if (w.isNullOrEmpty()) m.value else w
        }
    }
}
