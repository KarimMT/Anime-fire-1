package com.animefire.km.data

import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.TimeUnit

/** WitAnime + Anime4up lookup, ported from the CloudStream providers in arprov (Anime4upProvider.kt). */
object SiteSources {
    private const val WIT = "https://witanime.site"
    private const val A4U = "https://w1.anime4up.rest"
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    data class Found(val sources: List<Source>, val failed: List<String>)

    private val cache = HashMap<String, Pair<Long, Found>>()
    private val jar = object : CookieJar {
        private val store = java.util.concurrent.ConcurrentHashMap<String, Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { cookies.forEach { store[it.domain + it.name] = it } }
        override fun loadForRequest(url: HttpUrl) = store.values.filter { it.matches(url) }
    }
    private val client = OkHttpClient.Builder().cookieJar(jar).callTimeout(15, TimeUnit.SECONDS).build()
    private val noRedirect = client.newBuilder().followRedirects(false).build()

    private fun req(url: String, h: Map<String, String> = emptyMap()) =
        Request.Builder().url(url).header("User-Agent", UA).apply { h.forEach { header(it.key, it.value) } }

    private fun text(url: String, ref: String? = null): String =
        client.newCall(req(url, ref?.let { mapOf("Referer" to it) } ?: emptyMap()).build()).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code}" }
            it.body!!.string()
        }

    private fun doc(url: String) = Jsoup.parse(text(url), url)
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Exact normalized title match only, so another season is never picked by mistake. */
    private fun findAnime(titles: List<String>, search: (String) -> Document): String? {
        for (t in titles) {
            val hit = search(enc(t)).select("a[href*=/anime/]").firstOrNull { a ->
                val name = a.selectFirst("img")?.attr("alt")?.ifBlank { null }
                    ?: a.selectFirst("h1,h2,h3")?.text() ?: a.text()
                norm(name) == norm(t)
            }
            if (hit != null) return hit.attr("abs:href")
        }
        return null
    }

    private fun findEpisode(d: Document, selector: String, n: Int): String? {
        val links = d.select(selector).filter { it.attr("abs:href").isNotEmpty() }
        if (n <= 0) return links.firstOrNull()?.attr("abs:href")
        return links.firstOrNull { a ->
            val url = java.net.URLDecoder.decode(a.attr("abs:href"), "UTF-8").trimEnd('/')
            val num = Regex("""(?:/|-)(\d+)$""").find(url)?.groupValues?.get(1)
                ?: Regex("""الحلقة\s*(\d+)""").find(a.text())?.groupValues?.get(1)
            num?.toIntOrNull() == n
        }?.attr("abs:href")
    }

    private fun source(site: String, url: String, quality: String, dl: Boolean): Source {
        val host = url.substringAfter("//").substringBefore('/').removePrefix("www.")
        val type = if (Extractors.isPage(url)) "" else "embed"
        return Source("$site · $host" + if (quality.isEmpty()) "" else " · $quality", url, type, quality, dl)
    }

    private fun witanime(titles: List<String>, n: Int): List<Source> {
        val anime = findAnime(titles) { doc("$WIT/browse?search=$it") } ?: return emptyList()
        val ep = findEpisode(doc(anime), "a[href*=/watch/]", n) ?: return emptyList()
        val page = doc(ep)
        val h = mapOf(
            "X-CSRF-TOKEN" to page.select("meta[name=csrf-token]").attr("content"),
            "X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json", "Referer" to ep,
        )
        fun post(url: String) = noRedirect.newCall(req(url, h).post(FormBody.Builder().build()).build()).execute()
        val json = post(ep.trimEnd('/') + "/sources").use { check(it.isSuccessful); JSONObject(it.body!!.string()) }
        val out = mutableListOf<Source>()
        for ((group, kind, dl) in listOf(Triple("players", "stream", false), Triple("downloads", "download", true))) {
            val o = json.optJSONObject(group) ?: continue
            for (q in o.keys()) {
                val arr = o.optJSONArray(q) ?: continue
                for (i in 0 until arr.length()) runCatching {
                    val token = arr.getJSONObject(i).getString("token")
                    post("$WIT/watch/$kind-source/$token").close()
                    noRedirect.newCall(req("$WIT/watch/$kind-gate/$token").build()).execute().use { r ->
                        val links = r.header("Location")?.let { listOf(it) }
                            ?: Jsoup.parse(r.body!!.string()).select("iframe[src]").map { it.attr("src") }
                        links.filter { it.startsWith("http") }.forEach { out += source("WitAnime", it, q, dl) }
                    }
                }
            }
        }
        return out
    }

    private fun anime4up(titles: List<String>, n: Int): List<Source> {
        val anime = findAnime(titles) { doc("$A4U/?search_param=animes&s=$it") } ?: return emptyList()
        val ep = findEpisode(doc(anime), "#episodesList a[href*=/episode/], .episodes-list a, .DivEpisodesList a, div.anime-card-poster a", n)
            ?: return emptyList()
        val page = doc(ep)
        val links = (page.select("[data-watch],[data-embed]").map { it.attr("data-watch").ifBlank { it.attr("data-embed") } } +
            page.select("iframe[src]").map { it.attr("abs:src") }).filter { it.startsWith("http") }.distinct()
        return links.map { link ->
            val stream = if (Extractors.isPage(link)) null else runCatching {
                Regex("""(?:let|const|var)\s+streamUrl\s*=\s*["']([^"']+)["']""").find(text(link, ep))?.groupValues?.get(1)
            }.getOrNull()
            if (stream == null) source("Anime4up", link, "", false) else {
                Extractors.putHeaders(stream, mapOf("Referer" to link))
                Source("Anime4up HLS", stream, "hls", "", false)
            }
        }
    }

    /** Both sites run in parallel; one failing never hides the other's results. */
    suspend fun find(titles: List<String>, episode: Int): Found = withContext(Dispatchers.IO) {
        val names = titles.filter { it.isNotBlank() }.distinct()
        val key = names.joinToString() + "#" + episode
        synchronized(cache) { cache[key] }?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.let { return@withContext it.second }
        val results = listOf("WitAnime" to ::witanime, "Anime4up" to ::anime4up)
            .map { (site, f) -> async { site to runCatching { f(names, episode) } } }.awaitAll()
        val found = Found(
            results.flatMap { it.second.getOrDefault(emptyList()) }.distinctBy { it.url },
            results.filter { it.second.isFailure }.map { it.first },
        )
        if (found.failed.isEmpty()) synchronized(cache) { cache[key] = System.currentTimeMillis() to found }
        found
    }
}
