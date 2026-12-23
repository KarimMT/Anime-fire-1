package com.animefire.km.domain

import com.animefire.km.data.*
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

object Sorts {
    fun comparator(kind: String): Comparator<Content> = when (kind) {
        "top_rated" -> compareByDescending<Content> { it.rating }
        "most_viewed" -> compareByDescending<Content> { it.views }
        "season" -> compareByDescending<Content> { it.seasonYear }.thenByDescending { it.created }
        else -> compareByDescending<Content> { it.created }
    }
}

fun Content.toCard() = MediaCard(if (isMovie) "movie" else "anime", id, titleAr, poster, rating, year)

fun epCard(a: Content, e: Episode) =
    MediaCard("anime", a.id, a.titleAr, a.poster, a.rating, "", "حلقة ${e.number}", e.id, e.number)

data class SeasonEntry(val n: Int, val title: String)

class CatalogUseCases(val repo: Repo) {

    suspend fun pool(filter: String): List<Content> {
        if (filter == "movies") return repo.movies()
        var l = repo.animes()
        if (filter in listOf("ongoing", "completed", "upcoming")) l = l.filter { it.status == filter }
        if (filter == "animation") l = l.filter { it.format == "animation" }
        return l
    }

    private fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun matches(c: Content, keys: Set<String>) =
        (listOf(c.titleAr) + repo.a3.altNames[c.id].orEmpty()).any { key(it) in keys }

    private suspend fun searchSafe(q: String): List<Content> =
        try { repo.a3.search(q) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }

    private val topCache = ConcurrentHashMap<String, Pair<Long, List<Content>>>()

    /** Best titles by AniList score (anime3rb's own ratings are empty). */
    suspend fun top(filter: String): List<Content> {
        topCache[filter]?.let { if (System.currentTimeMillis() - it.first < 3_600_000) return it.second }
        val found = try { rank(filter) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        if (found.isEmpty()) return pool(filter)
        topCache[filter] = System.currentTimeMillis() to found
        return found
    }

    /** What AniList knows about a title that is shown before it is looked up on anime3rb. */
    private class Ani(val names: List<String>, val movie: Boolean)
    private val ani = ConcurrentHashMap<String, Ani>()

    private suspend fun aniList(query: String, vars: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("query", query).put("variables", vars).toString()
        repo.client.newCall(Request.Builder().url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            check(r.isSuccessful)
            JSONObject(r.body!!.string()).getJSONObject("data")
        }
    }

    private fun namesOf(o: JSONObject): List<String> {
        val t = o.getJSONObject("title")
        val syn = o.optJSONArray("synonyms")
        return (listOf("romaji", "english").map { if (t.isNull(it)) "" else t.optString(it) } +
            (0 until (syn?.length() ?: 0)).map { syn!!.getString(it) }).filter { key(it).isNotEmpty() }
    }

    /** AniList's ranking as it is. Titles already loaded from anime3rb open directly; the rest are looked up on tap. */
    private suspend fun rank(filter: String): List<Content> {
        val movie = filter == "movies"
        val vars = JSONObject().put("f", JSONArray(if (movie) listOf("MOVIE") else listOf("TV", "ONA")))
        when (filter) { "ongoing" -> vars.put("s", "RELEASING"); "completed" -> vars.put("s", "FINISHED") }
        val query = "query(\$f:[MediaFormat],\$s:MediaStatus){Page(perPage:30){media(type:ANIME,sort:SCORE_DESC,format_in:\$f,status:\$s)" +
            "{id title{romaji english} synonyms averageScore seasonYear status coverImage{extraLarge}}}}"
        val list = aniList(query, vars).getJSONObject("Page").getJSONArray("media")
        val local = try { if (movie) repo.movies() else repo.animes() }
            catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        return (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { o ->
            val names = namesOf(o)
            if (names.isEmpty()) return@mapNotNull null
            val score = o.optInt("averageScore") / 10.0
            val keys = names.map(::key).toSet()
            local.firstOrNull { matches(it, keys) }?.copy(rating = score) ?: run {
                val id = "al-" + o.getInt("id")
                ani[id] = Ani(names, movie)
                val year = o.optInt("seasonYear")
                val cover = o.optJSONObject("coverImage")?.optString("extraLarge").orEmpty()
                Content(
                    id = id, isMovie = movie, titleAr = names.first(), titleEn = names.drop(1).joinToString(" "), titleJa = "",
                    poster = cover, backdrop = "", rating = score, year = if (year > 0) "$year" else "",
                    status = when (o.optString("status")) { "RELEASING" -> "ongoing"; "NOT_YET_RELEASED" -> "upcoming"; else -> "completed" },
                    format = if (movie) "" else "tv", genres = "", views = 0, created = 0, seasonYear = year, seasonName = "",
                    seasons = "", eps = "", age = "", source = "", epDuration = "", duration = "", airedFrom = "", airedTo = "",
                    nextEp = 0, desc = "", studio = "", trailer = "", parent = "", seasonNo = 0, seasonTitle = "",
                    seasonsList = emptyList(), sources = emptyList(), downloads = emptyList(),
                )
            }
        }.distinctBy { it.id }
    }

    /** match = certain anime3rb title; otherwise the user picks from the candidates. */
    class Lookup(val match: Content?, val candidates: List<Content>)

    /** Finds an AniList title on anime3rb. Throws when the site cannot be reached, so the screen can offer a retry. */
    suspend fun lookup(id: String): Lookup {
        val a = ani[id] ?: run {
            val o = aniList("query(\$id:Int){Media(id:\$id){title{romaji english} synonyms format}}",
                JSONObject().put("id", id.removePrefix("al-").toInt())).getJSONObject("Media")
            Ani(namesOf(o), o.optString("format") == "MOVIE").also { ani[id] = it }
        }
        val keys = a.names.map(::key).toSet()
        val seen = LinkedHashMap<String, Content>()
        var error: Exception? = null
        for (name in a.names.take(4)) {
            val hits = try { repo.a3.search(name) } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e; continue }
            val same = hits.filter { it.isMovie == a.movie }
            same.firstOrNull { matches(it, keys) }?.let { return Lookup(it, emptyList()) }
            same.forEach { seen[it.id] = it }
        }
        if (seen.isEmpty()) error?.let { throw it }
        return Lookup(null, seen.values.take(12))
    }

    /** Turns what the admin typed (anime name or anime3rb link) into a title. */
    suspend fun resolve(text: String): Content? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return try {
            val slug = Regex("""anime3rb\.com/(?:titles|episode)/([^/?#\s]+)""").find(t)?.groupValues?.get(1)
            when {
                slug != null -> repo.a3.find("a3-$slug")
                t.startsWith("a3-") -> repo.a3.find(t)
                else -> searchSafe(t).let { l -> l.firstOrNull { matches(it, setOf(key(t))) } ?: l.firstOrNull() }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    /** The admin's banners, with missing title / image filled from the chosen anime. */
    suspend fun banners(): List<Banner> = repo.banners().filter { it.active }.sortedBy { it.order }.mapNotNull { b ->
        val kind = b.target.substringBefore(':', "")
        val id = b.target.substringAfter(':', "")
        val c = if (b.anime.isNotBlank()) resolve(b.anime)
            else if (id.isNotEmpty() && (b.image.isEmpty() || b.title.isEmpty())) runCatching { repo.find(id, kind == "m") }.getOrNull()
            else null
        val out = if (c == null) b else b.copy(
            title = b.title.ifEmpty { c.titleAr },
            image = b.image.ifEmpty { c.backdrop.ifEmpty { c.poster } },
            target = (if (c.isMovie) "m:" else "a:") + c.id,
        )
        out.takeIf { it.image.isNotEmpty() }
    }

    suspend fun newEpisodes(n: Int): List<MediaCard> {
        // Firebase episodes added in the last 14 days come first
        val own = runCatching {
            val since = System.currentTimeMillis() - 14L * 24 * 60 * 60 * 1000
            val titles = repo.mine(false).associateBy { it.id }
            fun ms(t: Long) = if (t < 1_000_000_000_000L) t * 1000 else t
            repo.allEpisodes().mapNotNull { (aid, eps) ->
                val a = titles[aid] ?: return@mapNotNull null
                val e = eps.filter { ms(it.created) > since }.maxByOrNull { ms(it.created) } ?: return@mapNotNull null
                val web = repo.twin(a)
                val epId = when {
                    web == null -> e.id
                    e.season == 1 -> "${web.id}-${e.number}"
                    else -> "${web.id}-${e.season}x${e.number}"   // may match an anime3rb number otherwise
                }
                ms(e.created) to (web ?: a).toCard().copy(epId = epId, epNum = e.number, badge = "حلقة ${e.number}")
            }.sortedByDescending { it.first }.map { it.second }
        }.getOrDefault(emptyList())
        val web = runCatching { repo.a3.latestEpisodes() }
        if (own.isEmpty()) return web.getOrThrow().take(n)
        return (own + web.getOrDefault(emptyList())).distinctBy { it.id to it.epNum }.take(n)
    }

    suspend fun sectionItems(s: Section, limit: Int? = null): List<MediaCard> {
        val n = limit ?: (if (s.max > 0) s.max else 15)
        return when (s.kind) {
            "new_episodes" -> newEpisodes(limit ?: 10)
            "manual" -> {
                val by = (repo.animes() + repo.movies()).associateBy { it.id }
                val picked = s.items.split(',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { id ->
                    by[id] ?: runCatching { repo.find(id, false) ?: repo.find(id, true) }.getOrNull()
                }
                val typed = s.names.lines().filter { it.isNotBlank() }.mapNotNull { resolve(it) }
                (picked + typed).distinctBy { it.id }.take(n).map { it.toCard() }
            }
            "top_rated" -> top(s.filter).take(n).map { it.toCard() }
            else -> pool(s.filter).sortedWith(Sorts.comparator(s.kind)).take(n).map { it.toCard() }
        }
    }

    suspend fun feed(): List<FeedItem> {
        val now = System.currentTimeMillis()
        // the API gives no reliable timestamp here: list the newest episodes without counting them as unread
        return repo.a3.latestEpisodes().take(40).map {
            FeedItem("${it.id}:${it.epId}", 1L, it.title, "${it.badge} جديدة", it.poster, "watch/anime/${it.id}/${it.epId}")
        }
    }

    fun seasonsOf(a: Content, el: List<Episode>): List<SeasonEntry> {
        val m = sortedMapOf<Int, String>()
        a.seasonsList.forEach { m[it.number] = it.title }
        el.forEach { if (!m.containsKey(it.season)) m[it.season] = "" }
        return m.map { (n, t) -> SeasonEntry(n, t.ifEmpty { "الموسم $n" }) }
    }

    /** Parent/child seasons grouping (empty when the anime has no related seasons). */
    fun groupOf(a: Content, all: List<Content>): List<Content> {
        val root = all.find { it.id == a.parent } ?: a
        val m = listOf(root) + all.filter { it.parent == root.id && it.id != root.id }
        if (m.size < 2) return emptyList()
        return m.sortedWith(compareBy<Content> { if (it.seasonNo > 0) it.seasonNo else if (it.id == root.id) 1 else 99 }.thenBy { it.created })
    }

    /** Next air time, repeating weekly while the anime is ongoing. */
    fun nextAir(a: Content): Long {
        var t = a.nextEp
        if (t <= 0 || a.status != "ongoing") return 0
        val week = 604_800_000L
        val now = System.currentTimeMillis()
        if (t < now) t += ((now - t) / week + 1) * week
        return t
    }
}
