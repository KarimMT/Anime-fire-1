package com.animefire.km.data

import kotlinx.serialization.Serializable

// Set with the AF_DB_URL environment variable at build time (see README). Never hardcode the real address.
const val DB_URL = com.animefire.km.BuildConfig.DB_URL
const val APP_VERSION = 1 // compared with "upd_version" from the admin panel (same as the original app)

data class Source(
    val name: String, val url: String, val type: String, val quality: String, val dl: Boolean,
)

data class SeasonInfo(val number: Int, val title: String)

data class Content(
    val id: String,
    val isMovie: Boolean,
    val titleAr: String,
    val titleEn: String,
    val titleJa: String,
    val poster: String,
    val backdrop: String,
    val rating: Double,
    val year: String,
    val status: String,
    val format: String,
    val genres: String,
    val views: Long,
    val created: Long,
    val seasonYear: Int,
    val seasonName: String,
    val seasons: String,
    val eps: String,
    val age: String,
    val source: String,
    val epDuration: String,
    val duration: String,
    val airedFrom: String,
    val airedTo: String,
    val nextEp: Long,
    val desc: String,
    val studio: String,
    val trailer: String,
    val parent: String,
    val seasonNo: Int,
    val seasonTitle: String,
    val seasonsList: List<SeasonInfo>,
    val sources: List<Source>,
    val downloads: List<Source>,
) {
    val genreList: List<String>
        get() = genres.split(',', '،').map { it.trim() }.filter { it.isNotEmpty() }
}

data class Episode(
    val id: String,
    val number: Int,
    val season: Int,
    val title: String,
    val created: Long,
    val sources: List<Source>,
    val downloads: List<Source>,
    val subtitle: String,
    val subtitleLabel: String,
    val arc: String = "",          // optional arc name (shown as a header above the arc's episodes)
    val filler: Boolean = false,   // optional filler flag (shown as a badge)
)

data class Section(
    val id: String, val title: String, val kind: String, val filter: String,
    val max: Int, val items: String, val order: Int, val visible: Boolean, val names: String = "",
)

data class Banner(
    val title: String, val image: String, val target: String,
    val order: Int, val active: Boolean, val fresh: Boolean = false,
    val anime: String = "",        // anime3rb name or link typed in the admin panel
    val custom: Boolean = false,   // the admin chose the image, never replace it
)

data class AppSettings(
    val appName: String = "", val accent: String = "", val maint: Boolean = false, val maintMsg: String = "",
    val updOn: Boolean = false, val updVersion: Int = 0, val updTitle: String = "", val updMsg: String = "",
    val updUrl: String = "", val annOn: Boolean = false, val annId: String = "", val annText: String = "",
    val annImage: String = "", val annLink: String = "", val annIcon: String = "", val appLogo: String = "",
    val adsOn: Boolean = false, val adsGame: String = "", val adsPlacement: String = "",
    val adsMsg: String = "", val adsSticker: String = "", val adsTest: Boolean = false, val bannerAuto: Boolean = false,
)

/** Lightweight card used in rows, grids, favorites, history and downloads (persisted as JSON). */
@Serializable
data class MediaCard(
    val kind: String, // "anime" | "movie"
    val id: String,
    val title: String,
    val poster: String = "",
    val rating: Double = 0.0,
    val meta: String = "",
    val badge: String = "",
    val epId: String = "",
    val epNum: Int = 0,
)

data class FeedItem(val key: String, val ts: Long, val title: String, val sub: String, val poster: String, val route: String)

@Serializable
data class UserData(
    val fav: List<MediaCard> = emptyList(),
    val hist: List<MediaCard> = emptyList(),
    val dls: List<MediaCard> = emptyList(),
    val watched: Map<String, List<String>> = emptyMap(),
    val pos: Map<String, Long> = emptyMap(),
    val ratio: Map<String, Float> = emptyMap(),
    val server: Map<String, Int> = emptyMap(),
    val theme: String = "dark",
    val skin: String = "",
    val autoplay: Boolean = true,
    val speed: Float = 1f,
    val cc: Boolean = true,
    val annSeen: String = "",
    val nSeen: Long = 0L,
    val nLast: Long = 0L,
)
