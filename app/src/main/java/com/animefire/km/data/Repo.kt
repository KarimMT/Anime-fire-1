package com.animefire.km.data

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Real Firebase Realtime Database REST backend (same endpoint the original app used), with offline disk cache. */
class Repo(private val ctx: Context) {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mem = HashMap<String, Pair<Long, JsonElement>>()
    private val derived = HashMap<String, Pair<JsonElement, List<Content>>>()

    private fun cacheFile(path: String) = File(ctx.cacheDir, "c_" + path.replace('/', '_'))

    fun invalidate() { mem.clear() }

    suspend fun get(path: String): JsonElement? = withContext(Dispatchers.IO) {
        val m = mem[path]
        if (m != null && System.currentTimeMillis() - m.first < 30_000) return@withContext m.second
        try {
            val req = Request.Builder().url("$DB_URL/$path.json").build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val body = r.body?.string() ?: "null"
                val el = json.parseToJsonElement(body)
                mem[path] = System.currentTimeMillis() to el
                runCatching { cacheFile(path).writeText(body) }
                el
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val f = cacheFile(path)
            val cached = if (f.exists()) runCatching { json.parseToJsonElement(f.readText()) }.getOrNull() else null
            cached ?: throw e
        }
    }

    private suspend fun derive(path: String, movie: Boolean): List<Content> {
        val o = get(path)
        val c = derived[path]
        if (o != null && c != null && c.first === o) return c.second
        val l = o.pairs().filter { it.second.notFalse("published") }.map { parseContent(it.first, it.second, movie) }
        if (o != null) derived[path] = o to l
        return l
    }

    // Anime catalogue comes from anime3rb; Firebase is kept for settings, banners and previously saved titles.
    val a3 by lazy { Anime3rb(client, ctx.cacheDir) }
    suspend fun animes() = merged(false)
    suspend fun movies() = merged(true)

    /** Titles added by the admin in Firebase. */
    suspend fun mine(movie: Boolean): List<Content> = derive(if (movie) "movies" else "anime", movie)

    private fun titleKeys(c: Content) = listOf(c.titleEn, c.titleAr, c.titleJa)
        .map { n -> n.lowercase().filter { it.isLetterOrDigit() } }.filter { it.isNotEmpty() }.toSet()

    private fun same(a: Content, b: Content) = a.isMovie == b.isMovie && titleKeys(a).any { it in titleKeys(b) }

    private val twins = java.util.concurrent.ConcurrentHashMap<String, List<Content>>()

    /** The anime3rb title with the same name as an admin title, if there is one. */
    suspend fun twin(own: Content, web: List<Content>? = null): Content? {
        val list = web ?: runCatching { a3.list(own.isMovie) }.getOrDefault(emptyList())
        list.firstOrNull { same(it, own) }?.let { return it }
        val name = own.titleEn.ifEmpty { own.titleAr }
        twins[name]?.let { return it.firstOrNull() }
        val found = runCatching { a3.search(name) }.getOrNull() ?: return null
        val match = found.firstOrNull { same(it, own) }
        twins[name] = listOfNotNull(match)
        return match
    }

    // Admin servers go after the anime3rb one, unnamed so they are labelled "server 2", "server 3"...
    private fun extra(list: List<Source>) = list.map { it.copy(name = "", quality = "") }

    private fun withServers(web: Content, own: Content) =
        web.copy(sources = web.sources + extra(own.sources), downloads = web.downloads + extra(own.downloads))

    // One entry per title: admin titles that exist on anime3rb are folded into it
    private suspend fun merged(movie: Boolean): List<Content> {
        val own = runCatching { mine(movie) }.getOrDefault(emptyList())
        val result = runCatching { a3.list(movie) }
        if (own.isEmpty()) return result.getOrThrow()
        val web = result.getOrDefault(emptyList())
        val pairs = own.chunked(6).flatMap { part ->
            coroutineScope { part.map { o -> async { o to twin(o, web) } }.awaitAll() }
        }
        val alone = pairs.filter { it.second == null }.map { it.first }
        val joined = LinkedHashMap<String, Content>()
        pairs.forEach { (o, w) -> if (w != null) joined[w.id] = withServers(joined[w.id] ?: w, o) }
        val webIds = web.map { it.id }.toSet()
        return alone + joined.values.filter { it.id !in webIds } + web.map { joined[it.id] ?: it }
    }

    suspend fun find(id: String, movie: Boolean): Content? {
        if (!id.startsWith("a3-")) return derive(if (movie) "movies" else "anime", movie).find { it.id == id }
        val web = a3.find(id) ?: return null
        val own = runCatching { mine(web.isMovie) }.getOrDefault(emptyList()).filter { same(web, it) }
        return own.fold(web) { c, o -> withServers(c, o) }
    }

    private suspend fun adminEpisodes(aid: String): List<Episode> =
        get("episodes/$aid").pairs().filter { it.second.notFalse("published") }.map { parseEpisode(it.first, it.second) }

    suspend fun episodes(aid: String): List<Episode> {
        val order = compareBy<Episode> { it.season }.thenBy { it.number }
        if (!aid.startsWith("a3-")) return adminEpisodes(aid).sortedWith(order)
        val web = runCatching { a3.episodes(aid) }
        val added = runCatching {
            val title = a3.find(aid)!!
            mine(false).filter { same(title, it) }.flatMap { adminEpisodes(it.id) }
        }.getOrDefault(emptyList())
        if (added.isEmpty()) return web.getOrThrow()
        val all = LinkedHashMap<Pair<Int, Int>, Episode>()
        web.getOrDefault(emptyList()).forEach { all[it.season to it.number] = it }
        added.forEach { e ->
            val key = e.season to e.number
            val base = all[key]
            all[key] = if (base == null)
                e.copy(id = if (e.season == 1) "$aid-${e.number}" else "$aid-${e.season}x${e.number}", sources = extra(e.sources), downloads = extra(e.downloads))
            else base.copy(
                sources = base.sources + extra(e.sources), downloads = base.downloads + extra(e.downloads),
                subtitle = base.subtitle.ifEmpty { e.subtitle }, subtitleLabel = base.subtitleLabel.ifEmpty { e.subtitleLabel },
            )
        }
        return all.values.sortedWith(order)
    }

    suspend fun allEpisodes(): Map<String, List<Episode>> =
        get("episodes").pairs().associate { (aid, o) ->
            aid to o.pairs().filter { it.second.notFalse("published") }.map { parseEpisode(it.first, it.second) }
        }

    suspend fun sections(): List<Section> = get("sections").pairs().map { (id, e) ->
        Section(id, e.str("title"), e.str("kind").ifEmpty { "recent" }, e.str("filter"), e.int("max"),
            e.str("items"), e.int("order"), e.notFalse("visible"), e.str("names"))
    }

    suspend fun section(id: String): Section? = sections().find { it.id == id }

    suspend fun banners(): List<Banner> = get("banners").pairs().map { (_, e) ->
        Banner(e.str("title"), e.str("image"), e.str("target"), e.int("order"), e.notFalse("active"),
            anime = e.str("anime"), custom = e.str("image").isNotEmpty())
    }

    suspend fun settings(fresh: Boolean = false): AppSettings {
        if (fresh) mem.remove("settings")
        return parseSettings(get("settings"))
    }

    /** View counter, same read-then-write behaviour as the original. */
    suspend fun bump(col: String, id: String) = withContext(Dispatchers.IO) {
        if (id.startsWith("a3-")) return@withContext
        try {
            val url = "$DB_URL/$col/$id/views.json"
            val n = client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                r.body?.string()?.trim()?.toDoubleOrNull()?.toLong() ?: 0L
            }
            val body = (n + 1).toString().toRequestBody("application/json".toMediaType())
            client.newCall(Request.Builder().url(url).put(body).build()).execute().close()
        } catch (_: Exception) {
        }
    }

    /** Link probe used before downloading (HTTP < 400 or 416 means reachable). */
    suspend fun probe(url: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val c = client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
            val rb = Request.Builder().url(url).header("Range", "bytes=0-0")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            Extractors.headersFor(url).forEach { (k, v) -> rb.header(k, v) }
            c.newCall(rb.build()).execute().use { r ->
                // an HTML answer is an error / interstitial page, not the file
                (r.code < 400 || r.code == 416) && r.header("Content-Type").orEmpty().lowercase().startsWith("text/html").not()
            }
        } catch (e: Exception) {
            false
        }
    }
}
