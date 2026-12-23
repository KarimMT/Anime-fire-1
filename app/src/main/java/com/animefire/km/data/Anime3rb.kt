package com.animefire.km.data

// anime3rb JSON API reader, adapted from the aenima project (GPL-3.0).
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

private const val BASE = "https://anime3rb.com"
private const val PAGES = 8

private fun JSONObject.s(k: String) = if (isNull(k)) "" else optString(k).trim()
private fun JSONArray?.objs() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

class Anime3rb(private val client: OkHttpClient, private val dir: File) {
    /** Every title seen so far (lists, search, detail), so that any card can be opened. */
    private val seen = ConcurrentHashMap<String, Content>()
    /** Alternative names per id, used for exact title matching. */
    val altNames = ConcurrentHashMap<String, List<String>>()
    private val lists = ConcurrentHashMap<String, Pair<Long, List<Content>>>()

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val cache = File(dir, "a3_" + path.hashCode())
        try {
            var code = 0
            for (attempt in 0..2) {
                val req = Request.Builder().url(BASE + path).header("User-Agent", MANGA_UA).header("Accept-Language", "ar").build()
                client.newCall(req).execute().use { r ->
                    code = r.code
                    if (r.isSuccessful) return@withContext r.body!!.string().also { runCatching { cache.writeText(it) } }
                }
                if (code != 503 && code != 429) break
                delay(600L * (attempt + 1))
            }
            throw IOException("anime3rb HTTP $code")
        } catch (e: Exception) {
            if (e is CancellationException || !cache.exists()) throw e
            cache.readText()
        }
    }

    private fun content(o: JSONObject): Content? {
        val slug = o.s("slug").ifEmpty { return null }
        val alt = o.optJSONArray("alternative_names")?.let { a -> (0 until a.length()).joinToString(" ") { a.optString(it) } }.orEmpty()
        val type = o.optJSONObject("type")?.s("slug").orEmpty()
        val movie = type == "movie"
        val year = o.s("released_at").take(4)
        val raw = o.s("status").lowercase()
        val past = (year.toIntOrNull() ?: 9999) < java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val status = when {
            "finish" in raw || "complet" in raw || raw == "ended" -> "completed"
            raw in listOf("running", "airing", "ongoing", "currently_airing") -> "ongoing"
            past -> "completed"
            else -> "upcoming"
        }
        val src = if (movie) listOf(Source("", "$BASE/episode/$slug/1", "", "", true)) else emptyList()
        val c = Content(
            id = "a3-$slug", isMovie = movie, titleAr = o.s("name").ifEmpty { slug }, titleEn = alt, titleJa = "",
            poster = o.s("poster_url"), backdrop = o.s("cover_url"), rating = 0.0, year = year, status = status,
            format = if (movie) "" else type.ifEmpty { "tv" },
            genres = o.optJSONArray("genres").objs().joinToString(",") { it.s("name").ifEmpty { it.s("slug") } },
            views = 0, created = 0, seasonYear = year.toIntOrNull() ?: 0, seasonName = "", seasons = "", eps = "", age = "",
            source = "", epDuration = "", duration = "", airedFrom = o.s("released_at").take(10), airedTo = "", nextEp = 0,
            desc = o.s("plot_summary").ifEmpty { o.s("plot") }, studio = "", trailer = "", parent = "", seasonNo = 0,
            seasonTitle = "", seasonsList = emptyList(), sources = src, downloads = src,
        )
        seen[c.id] = c
        altNames[c.id] = o.optJSONArray("alternative_names")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        return c
    }

    /** Newest additions first (the site's default order). */
    suspend fun list(movies: Boolean): List<Content> {
        val key = if (movies) "movie" else "all"
        lists[key]?.let { if (System.currentTimeMillis() - it.first < 600_000) return it.second }
        val out = ArrayList<Content>()
        for (p in 1..PAGES) {
            val root = try { JSONObject(get("/api/v1/titles?page=$p" + if (movies) "&type=movie" else "")) }
            catch (e: Exception) { if (e is CancellationException || out.isEmpty()) throw e; break }
            root.optJSONArray("data").objs().forEach { o -> content(o)?.let { if (it.isMovie == movies) out.add(it) } }
            if (p >= (root.optJSONObject("meta")?.optInt("last_page", p) ?: p)) break
        }
        // keep the site's order under the app's "recent" sort
        val ranked = out.distinctBy { it.id }.mapIndexed { i, c -> c.copy(created = (out.size - i).toLong()) }
        lists[key] = System.currentTimeMillis() to ranked
        return ranked
    }

    suspend fun search(q: String): List<Content> =
        JSONObject(get("/api/v1/search?q=" + URLEncoder.encode(q, "UTF-8"))).optJSONArray("data").objs().mapNotNull(::content)

    private suspend fun detail(id: String) = JSONObject(get("/api/v1/titles/" + id.removePrefix("a3-"))).getJSONObject("data")

    suspend fun find(id: String): Content? = seen[id] ?: content(detail(id))

    suspend fun episodes(id: String): List<Episode> {
        val slug = id.removePrefix("a3-")
        return detail(id).optJSONArray("episodes").objs().mapNotNull { e ->
            val n = e.s("number").toIntOrNull() ?: return@mapNotNull null
            val src = listOf(Source("", "$BASE/episode/$slug/$n", "", "", true))
            Episode("$id-$n", n, 1, e.s("name"), 0, src, src, "", "")
        }.sortedBy { it.number }
    }

    suspend fun latestEpisodes(): List<MediaCard> =
        JSONObject(get("/api/v1/home")).optJSONObject("data")?.optJSONObject("latest_videos")?.optJSONArray("items").objs().mapNotNull { row ->
            val a = row.optJSONObject("title")?.let(::content) ?: return@mapNotNull null
            val n = row.optJSONObject("episode")?.s("number")?.toIntOrNull() ?: return@mapNotNull null
            MediaCard("anime", a.id, a.titleAr, a.poster, 0.0, "", "حلقة $n", "${a.id}-$n", n)
        }
}
