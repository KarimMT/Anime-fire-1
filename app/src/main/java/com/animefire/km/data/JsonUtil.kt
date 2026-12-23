package com.animefire.km.data

import kotlinx.serialization.json.*

fun JsonElement?.pairs(): List<Pair<String, JsonElement>> = when (this) {
    is JsonObject -> this.entries.map { it.key to it.value }
    is JsonArray -> this.mapIndexedNotNull { i, v -> if (v is JsonNull) null else i.toString() to v }
    else -> emptyList()
}

fun JsonElement?.str(k: String): String {
    val v = (this as? JsonObject)?.get(k)
    return if (v is JsonPrimitive && v !is JsonNull) v.content else ""
}

fun JsonElement?.dbl(k: String): Double = str(k).toDoubleOrNull() ?: 0.0
fun JsonElement?.lng(k: String): Long = str(k).toDoubleOrNull()?.toLong() ?: 0L
fun JsonElement?.int(k: String): Int = str(k).toDoubleOrNull()?.toInt() ?: 0

/** Firebase flags are treated as "true unless explicitly false" (same as the original `!== false`). */
fun JsonElement?.notFalse(k: String): Boolean {
    val v = (this as? JsonObject)?.get(k)
    return !(v is JsonPrimitive && v.booleanOrNull == false)
}

fun JsonElement?.isTrue(k: String): Boolean {
    val v = (this as? JsonObject)?.get(k)
    return v is JsonPrimitive && (v.booleanOrNull == true || v.content == "1")
}

fun safeUrl(u: String?): String = if (u != null && Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u.trim())) u.trim() else ""

fun parseSources(x: JsonElement?): List<Source> = x.pairs().map { it.second }.filter { it is JsonObject }.map {
    Source(it.str("name"), it.str("url"), it.str("type"), it.str("quality"), it.isTrue("dl"))
}

fun parseContent(id: String, e: JsonElement, movie: Boolean) = Content(
    id = id, isMovie = movie,
    titleAr = e.str("title_ar"), titleEn = e.str("title_en"), titleJa = e.str("title_ja"),
    poster = e.str("poster"), backdrop = e.str("backdrop"), rating = e.dbl("rating"),
    year = e.str("year"), status = e.str("status"), format = e.str("format"), genres = e.str("genres"),
    views = e.lng("views"), created = e.lng("created"), seasonYear = e.int("season_year"),
    seasonName = e.str("season_name"), seasons = e.str("seasons"), eps = e.str("eps"), age = e.str("age"),
    source = e.str("source"), epDuration = e.str("ep_duration"), duration = e.str("duration"),
    airedFrom = e.str("aired_from"), airedTo = e.str("aired_to"), nextEp = e.lng("next_ep"),
    desc = e.str("desc"), studio = e.str("studio"), trailer = e.str("trailer"),
    parent = e.str("parent"), seasonNo = e.int("season_no"), seasonTitle = e.str("season_title"),
    seasonsList = ((e as? JsonObject)?.get("seasons_list")).pairs().map { it.second }
        .map { SeasonInfo(it.int("number"), it.str("title")) }.filter { it.number > 0 },
    sources = parseSources((e as? JsonObject)?.get("sources")),
    downloads = parseSources((e as? JsonObject)?.get("downloads")),
)

fun parseEpisode(id: String, e: JsonElement) = Episode(
    id = id, number = e.int("number"), season = e.int("season").let { if (it <= 0) 1 else it },
    title = e.str("title"), created = e.lng("created"),
    sources = parseSources((e as? JsonObject)?.get("sources")),
    downloads = parseSources((e as? JsonObject)?.get("downloads")),
    subtitle = e.str("subtitle"), subtitleLabel = e.str("subtitle_label"),
    arc = e.str("arc").trim(), filler = e.isTrue("filler"),
)

fun parseSettings(e: JsonElement?) = AppSettings(
    appName = e.str("app_name"), accent = e.str("accent"), maint = e.isTrue("maint"), maintMsg = e.str("maint_msg"),
    updOn = e.isTrue("upd_on"), updVersion = e.int("upd_version"), updTitle = e.str("upd_title"),
    updMsg = e.str("upd_msg"), updUrl = e.str("upd_url"), annOn = e.isTrue("ann_on"), annId = e.str("ann_id"),
    annText = e.str("ann_text"), annImage = e.str("ann_image"), annLink = e.str("ann_link"),
    annIcon = e.str("ann_icon"), appLogo = e.str("app_logo"),
    adsOn = e.isTrue("rads_on"), adsTest = e.isTrue("rads_test"),
    adsGame = e.str("rads_game"), adsPlacement = e.str("rads_unit"),
    adsMsg = e.str("rads_msg"), adsSticker = e.str("rads_sticker"), bannerAuto = e.isTrue("banner_auto"),
)
