package com.animefire.km.data

// 3asq source adapted from the aenima project (GPL-3.0).
import android.content.Context
import android.text.Html
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

const val MANGA_SITE = "https://3asq.online"
const val MANGA_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

@Serializable
data class MangaItem(val slug: String, val title: String, val cover: String = "", val chapter: String = "", val chapterName: String = "")
data class MangaInfo(val item: MangaItem, val desc: String, val genres: List<String>)
data class Chapter(val slug: String, val name: String)

private fun text(s: String) = Html.fromHtml(s, Html.FROM_HTML_MODE_COMPACT).toString().trim()
private fun String.find1(re: String) = Regex(re).find(this)?.groupValues?.get(1)?.trim()
private const val SLUG = """/manga/([^/?#"]+)/?"""

class MangaSource(private val client: OkHttpClient) {
    private suspend fun load(url: String, body: FormBody? = null): String = withContext(Dispatchers.IO) {
        val rb = Request.Builder().url(url).header("User-Agent", MANGA_UA).header("Referer", "$MANGA_SITE/")
        if (body != null) rb.post(body).header("X-Requested-With", "XMLHttpRequest")
        client.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
    }

    suspend fun browse(popular: Boolean, page: Int, genre: String? = null): List<MangaItem> {
        val base = if (genre == null) "$MANGA_SITE/manga/" else genre
        val path = if (page > 1) "${base}page/$page/" else base
        return load("$path?m_orderby=${if (popular) "views" else "latest"}")
            .split("<div class=\"page-item-detail").drop(1).mapNotNull { c ->
                val slug = c.find1(SLUG) ?: return@mapNotNull null
                MangaItem(slug, text(c.find1("title=\"([^\"]*)\"") ?: slug), c.find1("""(?:data-src|src)="\s*(https?://[^"]+/uploads/[^"]+)"""").orEmpty())
            }.distinctBy { it.slug }
    }

    suspend fun search(q: String): List<MangaItem> {
        val json = load("$MANGA_SITE/wp-admin/admin-ajax.php", FormBody.Builder().add("action", "wp-manga-search-manga").add("title", q).build())
        val a = JSONObject(json).optJSONArray("data") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            o.optString("url").find1(SLUG)?.let { MangaItem(it, text(o.optString("title"))) }
        }
    }

    /** Returns the info plus (genre name to genre url) pairs used for category browsing. */
    suspend fun info(slug: String): Pair<MangaInfo, List<Pair<String, String>>> {
        val h = load("$MANGA_SITE/manga/$slug/")
        val title = text(h.find1("""<div class="post-title">\s*<h1>\s*([^<]+)<""") ?: slug)
        val cover = h.find1("""class="summary_image"[\s\S]{0,400}?(?:data-src|src)="([^"]+)"""").orEmpty()
        val desc = Regex("""<div class="(?:manga-excerpt|summary__content)[^"]*"[\s\S]{0,6000}?</div>""").find(h)?.value?.let(::text).orEmpty()
        val block = h.find1("""class="genres-content"([\s\S]{0,1500}?)</div>""").orEmpty()
        val genres = Regex("""<a href="([^"]+)"[^>]*>([^<]+)</a>""").findAll(block).map { text(it.groupValues[2]) to it.groupValues[1] }.toList()
        return MangaInfo(MangaItem(slug, title, cover), desc, genres.map { it.first }) to genres
    }

    /** Newest first. */
    suspend fun chapters(slug: String): List<Chapter> {
        suspend fun page(p: Int) = load("$MANGA_SITE/manga/$slug/ajax/chapters/?t=$p", FormBody.Builder().build())
        val first = page(1)
        val last = Regex("""data-page="(\d+)"""").findAll(first).maxOfOrNull { it.groupValues[1].toInt() } ?: 1
        val all = StringBuilder(first)
        for (p in 2..last.coerceAtMost(80)) all.append(page(p))
        return Regex("""<li class="wp-manga-chapter[^"]*">([\s\S]*?)</li>""").findAll(all).mapNotNull { m ->
            val b = m.groupValues[1]
            val s = b.find1("""/manga/[^/]+/([^/?#"]+)""") ?: return@mapNotNull null
            Chapter(s, text(b.find1("""<a[^>]*>([\s\S]*?)</a>""") ?: s))
        }.distinctBy { it.slug }.toList()
    }

    suspend fun pages(slug: String, chapter: String): List<String> =
        Regex("""<img[^>]+wp-manga-chapter-img[^>]*>""").findAll(load("$MANGA_SITE/manga/$slug/$chapter/")).mapNotNull { m ->
            (m.value.find1("""data-src="\s*([^"]+)"""") ?: m.value.find1("""src="\s*([^"]+)""""))?.takeIf { "/uploads/" in it }
        }.distinct().toList()
}

@Serializable
data class MangaData(
    val fav: List<MangaItem> = emptyList(), val hist: List<MangaItem> = emptyList(),
    val pos: Map<String, Int> = emptyMap(), val horizontal: Boolean = false,
)

private val Context.mangaDs by preferencesDataStore("af_manga")

/** Separate file from the anime data, so the two can never collide. */
class MangaStore(private val ctx: Context) {
    private val key = stringPreferencesKey("manga_json")
    private val json = Json { ignoreUnknownKeys = true }
    private fun decode(s: String?) = s?.let { runCatching { json.decodeFromString<MangaData>(it) }.getOrNull() } ?: MangaData()
    val data = ctx.mangaDs.data.map { decode(it[key]) }
    suspend fun snapshot() = data.first()
    suspend fun update(f: (MangaData) -> MangaData) { ctx.mangaDs.edit { it[key] = json.encodeToString(f(decode(it[key]))) } }
}
