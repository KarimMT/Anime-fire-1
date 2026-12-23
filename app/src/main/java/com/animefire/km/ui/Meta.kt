@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package com.animefire.km.ui

import androidx.compose.runtime.*
import androidx.compose.ui.text.font.*
import com.animefire.km.R
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

val AfFont = FontFamily(listOf(400, 500, 700).map {
    Font(R.font.roboto, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})

/** HD cover, score and status from AniList (the catalogue's own images are small and it has no rating). */
data class Meta(val cover: String, val score: Double?, val status: String?)

private val metas = java.util.concurrent.ConcurrentHashMap<String, Meta>()
private val gate = Semaphore(2)
private val http = OkHttpClient()
private fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

private suspend fun fetchMeta(title: String): Meta? = gate.withPermit {
    metas[title]?.let { return@withPermit it }
    withContext(Dispatchers.IO) {
        runCatching {
            val query = "query(\$s:String){Page(perPage:5){media(search:\$s,type:ANIME){title{romaji english} synonyms coverImage{extraLarge} averageScore status}}}"
            val body = JSONObject().put("query", query).put("variables", JSONObject().put("s", title)).toString()
            http.newCall(Request.Builder().url("https://graphql.anilist.co").post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                check(r.isSuccessful)
                val list = JSONObject(r.body!!.string()).getJSONObject("data").getJSONObject("Page").getJSONArray("media")
                // exact title only, so another season's art is never shown
                val m = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { o ->
                    val t = o.getJSONObject("title")
                    val syn = o.optJSONArray("synonyms")
                    (listOf(t.optString("romaji"), t.optString("english")) + (0 until (syn?.length() ?: 0)).map { syn!!.getString(it) })
                        .any { key(it) == key(title) }
                }
                val found = Meta(
                    m?.optJSONObject("coverImage")?.optString("extraLarge").orEmpty(),
                    m?.optInt("averageScore")?.takeIf { it > 0 }?.let { it / 10.0 },
                    when (m?.optString("status")) { "FINISHED" -> "completed"; "RELEASING" -> "ongoing"; "NOT_YET_RELEASED" -> "upcoming"; else -> null },
                )
                metas[title] = found
                found
            }
        }.getOrNull()
    }
}

@Composable
fun rememberMeta(title: String): Meta? {
    val m by produceState(metas[title], title) { value = fetchMeta(title) }
    return m
}

fun Meta?.coverOr(url: String) = this?.cover?.ifEmpty { null } ?: url
