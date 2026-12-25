package com.animefire.km.data

// Embedded-player extraction, adapted from aenima's Anime3rbParse.playerUrl()/sources() (GPL-3.0).
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object PlayerSources {
    class Stream(val url: String, val height: Int)

    private val QUALITY = Regex("""(2160|1440|1080|720|480|360)""")
    private val SOURCES = Regex("""var\s+video_sources\s*=\s*(\[.*?\])\s*;""", RegexOption.DOT_MATCHES_ALL)
    private val PLAYER_URL = Regex(""""video_url"\s*:\s*"(https?://[^"\\]+)"""")

    /** The signed player URL embedded in the episode page. */
    fun playerUrl(html: String): String? {
        // signed URLs arrive JSON-escaped: \/ and \u0026 must be decoded before matching
        val decoded = html.replace("&quot;", "\"").replace("&#34;", "\"").replace("&amp;", "&")
            .replace("\\/", "/").replace("\\u0026", "&")
        return PLAYER_URL.find(decoded)?.groupValues?.get(1)
    }

    /** Every non-premium stream the player page lists; premium entries are skipped, never unlocked. */
    fun sources(playerHtml: String): List<Stream> {
        val block = SOURCES.findAll(playerHtml).maxByOrNull { it.groupValues[1].length }?.groupValues?.get(1) ?: return emptyList()
        val arr = runCatching { Json.parseToJsonElement(block) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.filterIsInstance<JsonObject>().mapNotNull { o ->
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val src = str("src")
            if (!src.startsWith("http") || str("premium") == "true") return@mapNotNull null
            val h = (QUALITY.find(str("label").ifEmpty { str("res") }) ?: QUALITY.find(src.substringBefore('?').substringAfterLast('/')))
                ?.value?.toInt() ?: 0
            Stream(src, h)
        }.distinctBy { it.url }
    }
}
