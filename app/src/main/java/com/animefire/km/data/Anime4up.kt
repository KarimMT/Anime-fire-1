package com.animefire.km.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Anime4up (animee4up.com): search, anime details + full episode list, and — once an episode is opened —
 * its watch servers and download links.
 *
 * The episode page itself only carries signed tokens. The real link comes back from a POST to the same
 * page with `?a4sl_media=1` and the form body `ep`, `kind` (`watch` / `download`), `id` (the token):
 *  - watch    -> JSON `{ play, embed }` (an embed/player URL)
 *  - download -> 303 redirect whose Location is the file page
 *
 * Note: the site answers 403 when a GET carries an `Accept` header, so it is only sent on the POST.
 */
object Anime4up {
    const val BASE = "https://animee4up.com"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val TTL = 10 * 60_000L
    private const val TTL_SEARCH = 5 * 60_000L

    data class Card(val title: String, val url: String, val image: String = "", val type: String = "", val story: String = "")
    data class EpRef(val number: Int?, val title: String, val url: String)
    data class Anime(
        val url: String, val title: String, val story: String, val genres: List<String>,
        val info: Map<String, String>, val image: String, val episodes: List<EpRef>, val pages: Int = 1,
    )
    data class Server(val name: String, val quality: String, val featured: Boolean, val token: String,
                      val play: String = "", val embed: String = "")
    data class Download(val server: String, val quality: String, val lang: String, val token: String, val url: String = "")
    data class Episode(
        val url: String, val title: String, val number: Int?, val animeUrl: String, val episodeId: String,
        val servers: List<Server>, val downloads: List<Download>,
    )

    /** Ready-to-use app sources: [watch] for the player, [downloads] for the download sheet. */
    class Links(val watch: List<Source>, val downloads: List<Source>)

    private val jar = object : CookieJar {
        private val store = ConcurrentHashMap<String, Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { cookies.forEach { store[it.name] = it } }
        override fun loadForRequest(url: HttpUrl) = store.values.filter { it.matches(url) }
    }
    private val client = OkHttpClient.Builder().cookieJar(jar)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).callTimeout(50, TimeUnit.SECONDS).build()
    private val noRedirect = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private val searchCache = ConcurrentHashMap<String, Pair<Long, List<Card>>>()
    private val animeCache = ConcurrentHashMap<String, Pair<Long, Anime>>()
    private val episodeCache = ConcurrentHashMap<String, Pair<Long, Episode>>()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun hostOf(u: String) = Regex("^https?://([^/:?#]+)", RegexOption.IGNORE_CASE).find(u.trim())
        ?.groupValues?.get(1)?.lowercase()?.removePrefix("www.").orEmpty()

    // ------------------------------------------------------------------ http
    private fun get(url: String, referer: String? = null): String {
        val rb = Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "ar,en;q=0.9")
        if (referer != null) rb.header("Referer", referer)
        client.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) error("Anime4up HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    private fun mediaUrl(epUrl: String): String {
        val u = epUrl.trim().substringBefore('#')
        return u + (if (u.contains('?')) "&" else "?") + "a4sl_media=1"
    }

    private fun mediaPost(epUrl: String, epId: String, token: String, kind: String) =
        Request.Builder().url(mediaUrl(epUrl)).header("User-Agent", UA)
            .header("Accept", "application/json").header("Referer", epUrl).header("Origin", BASE)
            .header("X-Requested-With", "XMLHttpRequest")
            .post(FormBody.Builder().add("ep", epId).add("kind", kind).add("id", token).build()).build()

    /** POST kind=watch -> (play, embed). */
    private fun watchLink(epUrl: String, epId: String, token: String): Pair<String, String>? {
        client.newCall(mediaPost(epUrl, epId, token, "watch")).execute().use { r ->
            if (!r.isSuccessful) return null
            val j = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrNull() ?: return null
            val play = j.optString("play").trim()
            if (!play.startsWith("http")) return null
            return play to j.optString("embed").trim()
        }
    }

    /** POST kind=download -> the 303 Location (the file page). */
    private fun downloadLink(epUrl: String, epId: String, token: String): String? {
        noRedirect.newCall(mediaPost(epUrl, epId, token, "download")).execute().use { r ->
            r.header("Location")?.takeIf { it.isNotEmpty() }?.let { loc ->
                val abs = r.request.url.resolve(loc)?.toString()
                if (!abs.isNullOrEmpty()) return abs
            }
            val j = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrNull() ?: return null
            for (k in listOf("url", "download", "link")) {
                val v = j.optString(k).trim()
                if (v.startsWith("http")) return v
            }
            return null
        }
    }

    // ---------------------------------------------------------------- search
    private fun parseCards(html: String): List<Card> {
        val doc = Jsoup.parse(html, BASE)
        val out = ArrayList<Card>()
        val seen = HashSet<String>()
        for (card in doc.select("div.anime-card-themex")) {
            val a = card.select("a[href*=/anime/]").firstOrNull() ?: continue
            val url = a.absUrl("href").ifEmpty { a.attr("href") }
            if (!url.contains("/anime/") || !seen.add(url)) continue
            val img = card.selectFirst("img")
            val box = card.selectFirst(".anime-card-title")
            val title = box?.attr("title").orEmpty().trim()
                .ifEmpty { a.attr("aria-label").trim() }
                .ifEmpty { img?.attr("alt").orEmpty().trim() }
                .ifEmpty { card.selectFirst("h3")?.text().orEmpty().trim() }
            out += Card(
                title = title,
                url = url,
                image = img?.let { it.attr("src").ifEmpty { it.attr("data-image") } }.orEmpty(),
                type = card.selectFirst(".anime-card-type")?.text().orEmpty().trim(),
                story = box?.attr("data-content").orEmpty().trim(),
            )
        }
        return out
    }

    suspend fun search(query: String, limit: Int = 20): List<Card> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val hit = searchCache[q]
        val list = if (hit != null && System.currentTimeMillis() - hit.first < TTL_SEARCH) hit.second
        else parseCards(get("$BASE/?s=" + enc(q))).also { searchCache[q] = System.currentTimeMillis() to it }
        if (limit > 0) list.take(limit) else list
    }

    // ----------------------------------------------------------------- anime
    private fun animeUrl(s: String): String {
        val t = s.trim()
        return when {
            t.startsWith("http") -> t
            t.startsWith("/") -> BASE + t
            t.contains("/anime/") -> "$BASE/" + t.trimStart('/')
            else -> "$BASE/anime/${t.trim('/')}/"
        }
    }

    private fun parseEpisodes(doc: Document): List<EpRef> {
        val out = ArrayList<EpRef>()
        val seen = HashSet<String>()
        for (a in doc.select("#episodesList .ep_num a[href], .ep_num a[href]")) {
            val url = a.absUrl("href").ifEmpty { a.attr("href") }
            if (!url.startsWith("http") || !seen.add(url)) continue
            val label = a.text().trim()
            val num = Regex("(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("(?:/|-)(\\d+)/?$").find(url.substringBefore('?'))?.groupValues?.get(1)?.toIntOrNull()
            out += EpRef(num, label, url)
        }
        return out
    }

    private fun pageEpisodes(url: String, page: Int): List<EpRef> =
        parseEpisodes(Jsoup.parse(get(url.trimEnd('/') + "/page/$page/", url), url))

    suspend fun anime(urlOrSlug: String, allPages: Boolean = true): Anime = withContext(Dispatchers.IO) {
        val url = animeUrl(urlOrSlug)
        animeCache[url]?.takeIf { System.currentTimeMillis() - it.first < TTL }?.let { return@withContext it.second }
        val html = get(url)
        val doc = Jsoup.parse(html, url)
        val title = doc.selectFirst("h1.anime-details-title")?.text()?.trim().orEmpty()
            .ifEmpty { doc.title().substringBefore('|').trim() }
        val story = doc.selectFirst(".anime-story")?.text()?.trim().orEmpty()
        val genres = doc.select("ul.anime-genres a").map { it.text().trim() }.filter { it.isNotEmpty() }
        val info = LinkedHashMap<String, String>()
        for (el in doc.select(".anime-info")) {
            val label = el.selectFirst("span")?.text()?.trim()?.trimEnd(':', '：') ?: continue
            val value = el.clone().also { c -> c.select("span").remove() }.text().trim()
            if (label.isNotEmpty() && value.isNotEmpty()) info[label] = value
        }
        val image = doc.selectFirst(".anime-thumbnail img")?.let { it.absUrl("src").ifEmpty { it.attr("src") } }.orEmpty()
        val pages = Regex("data-max-pages=\"(\\d+)\"").find(html)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 300) ?: 1
        val eps = ArrayList(parseEpisodes(doc))
        if (allPages && pages > 1) {
            for (p in 2..pages) {
                val more = try { pageEpisodes(url, p) } catch (e: Exception) { if (e is CancellationException) throw e; emptyList() }
                if (more.isEmpty()) break
                eps += more
            }
        }
        Anime(url, title, story, genres, info, image, eps.distinctBy { it.url }, pages)
            .also { animeCache[url] = System.currentTimeMillis() to it }
    }

    // --------------------------------------------------------------- episode
    suspend fun episode(url: String, resolveWatch: Boolean = false, resolveDownload: Boolean = false): Episode =
        withContext(Dispatchers.IO) {
            val u = if (url.startsWith("http")) url.trim() else "$BASE/" + url.trimStart('/')
            val cached = episodeCache[u]?.takeIf { System.currentTimeMillis() - it.first < TTL }?.second
            if (cached != null) {
                val missingWatch = resolveWatch && cached.servers.isNotEmpty() &&
                    cached.servers.none { it.play.isNotEmpty() || it.embed.isNotEmpty() }
                val missingDl = resolveDownload && cached.downloads.isNotEmpty() &&
                    cached.downloads.none { it.url.isNotEmpty() }
                if (!missingWatch && !missingDl) return@withContext cached
            }
            val html = get(u)
            val doc = Jsoup.parse(html, u)
            val title = doc.selectFirst("h1")?.text()?.trim().orEmpty().ifEmpty { doc.title().substringBefore('|').trim() }
            val number = Regex("الحلقة\\s*(\\d+)").find(title)?.groupValues?.get(1)?.toIntOrNull()
            val animeUrl = doc.select("a[href*=/anime/]").firstOrNull()?.absUrl("href").orEmpty()
            val epId = Regex("episodeId\\s*=\\s*(\\d+)").find(html)?.groupValues?.get(1)
                ?: Regex("\"ep(?:isode)?_?id\"\\s*:\\s*\"?(\\d+)").find(html)?.groupValues?.get(1) ?: ""
            val servers = doc.select("#episode-servers li[data-watch]").mapNotNull { li ->
                val token = li.attr("data-watch").trim()
                if (token.isEmpty()) return@mapNotNull null
                val name = li.selectFirst(".watch-server-name")?.text()?.trim().orEmpty()
                    .ifEmpty { li.selectFirst("a")?.attr("aria-label").orEmpty().removePrefix("تشغيل سيرفر").trim() }
                Server(name, li.selectFirst(".quality")?.text()?.trim().orEmpty(), li.hasClass("watch-server-featured"), token)
            }
            val downloads = doc.select("#download tr").mapNotNull { tr ->
                val token = tr.selectFirst("[data-a4sl-download]")?.attr("data-a4sl-download")?.trim().orEmpty()
                if (token.isEmpty()) return@mapNotNull null
                Download(
                    tr.selectFirst(".server-name")?.text()?.trim().orEmpty(),
                    tr.selectFirst(".td-quality")?.text()?.trim().orEmpty(),
                    tr.selectFirst(".td-lang")?.text()?.trim().orEmpty(),
                    token,
                )
            }
            var out = Episode(u, title, number, animeUrl, epId, servers, downloads)
            if (epId.isNotEmpty() && (resolveWatch || resolveDownload)) {
                val sw = if (resolveWatch) servers.map { s ->
                    runCatching { watchLink(u, epId, s.token) }.getOrNull()
                        ?.let { s.copy(play = it.first, embed = it.second) } ?: s
                } else servers
                val dl = if (resolveDownload) downloads.map { d ->
                    runCatching { downloadLink(u, epId, d.token) }.getOrNull()?.let { d.copy(url = it) } ?: d
                } else downloads
                out = out.copy(servers = sw, downloads = dl)
            }
            episodeCache[u] = System.currentTimeMillis() to out
            out
        }

    // ---------------------------------------------------------------- latest
    suspend fun latest(limit: Int = 20): List<Card> = withContext(Dispatchers.IO) {
        val doc = Jsoup.parse(get("$BASE/"), BASE)
        val out = ArrayList<Card>()
        val seen = HashSet<String>()
        for (a in doc.select("a[href*=/episode/]")) {
            val url = a.absUrl("href").ifEmpty { a.attr("href") }
            if (!url.contains("/episode/") || !seen.add(url)) continue
            var title = a.text().trim()
            if (title.isEmpty()) {
                val tail = url.trimEnd('/').substringAfterLast('/')
                title = runCatching { URLDecoder.decode(tail, "UTF-8") }.getOrDefault(tail).replace('-', ' ')
            }
            out += Card(title, url)
            if (limit > 0 && out.size >= limit) break
        }
        out
    }

    // ------------------------------------------------- app integration (links)
    private fun normTitle(s: String): String {
        val t = s.lowercase().replace(Regex("[\u064B-\u0652\u0640]"), "").filter { it.isLetterOrDigit() }
        return t.removePrefix("انمي").removePrefix("anime")
            .removeSuffix("مترجم").removeSuffix("مترجمة").removeSuffix("مدبلج")
    }

    /** Exact normalized title match only, so another season / movie is never picked by mistake. */
    private suspend fun findAnime(titles: List<String>): Anime? {
        for (t in titles) {
            val want = normTitle(t)
            if (want.length < 2) continue
            val cards = try { search(t) } catch (e: Exception) { if (e is CancellationException) throw e; continue }
            val hit = cards.firstOrNull { normTitle(it.title) == want } ?: continue
            val a = try { anime(hit.url, allPages = false) } catch (e: Exception) { if (e is CancellationException) throw e; null }
            if (a != null) return a
        }
        return null
    }

    /** The episode with this number; episodes are listed newest-first, so older ones need their page. */
    private suspend fun findEpisode(a: Anime, number: Int): EpRef? {
        if (number <= 0) return a.episodes.firstOrNull()
        a.episodes.firstOrNull { it.number == number }?.let { return it }
        var page = 2
        while (page <= a.pages) {
            val eps = try { pageEpisodes(a.url, page) } catch (e: Exception) { if (e is CancellationException) throw e; emptyList() }
            if (eps.isEmpty()) break
            eps.firstOrNull { it.number == number }?.let { return it }
            val min = eps.mapNotNull { it.number }.minOrNull() ?: break
            if (min < number) break
            page++
        }
        return null
    }

    private fun watchSource(s: Server): Source? {
        val url = s.play.ifEmpty { s.embed }.trim()
        if (!url.startsWith("http")) return null
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val type = when {
            Extractors.isPage(url) -> ""                       // the app's extractors resolve this host (MEGA, mp4upload ...)
            path.endsWith(".m3u8") -> "hls"
            Regex("\\.(mp4|m4v|mkv|webm|mov)$").containsMatchIn(path) -> "video"
            else -> "external"                                 // embed page without an extractor: opened in a browser
        }
        return Source("Anime4up · ${s.name.ifEmpty { hostOf(url) }}", url, type, s.quality, false)
    }

    private fun downloadSource(d: Download): Source? {
        val url = d.url.trim()
        if (!url.startsWith("http")) return null
        return Source("Anime4up · ${d.server.ifEmpty { hostOf(url) }}", url, "", d.quality, true)
    }

    /**
     * Everything the app needs for one episode of a title (matched by name): the watch servers and the
     * download links, both already resolved to their real URLs.
     */
    suspend fun linksFor(titles: List<String>, episodeNumber: Int): Links = withContext(Dispatchers.IO) {
        val names = titles.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val a = findAnime(names) ?: return@withContext Links(emptyList(), emptyList())
        val ref = findEpisode(a, episodeNumber) ?: return@withContext Links(emptyList(), emptyList())
        val info = episode(ref.url, resolveWatch = true, resolveDownload = true)
        Links(info.servers.mapNotNull { watchSource(it) }, info.downloads.mapNotNull { downloadSource(it) })
    }
}
