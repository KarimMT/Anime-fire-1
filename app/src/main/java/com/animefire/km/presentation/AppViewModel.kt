package com.animefire.km.presentation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.animefire.km.AnimeFireApp
import com.animefire.km.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data object Fail : Load<Nothing>
    data class Ok<T>(val v: T) : Load<T>
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as AnimeFireApp).container
    val repo = c.repo
    val uc = c.useCases
    val user: StateFlow<UserData> = c.store.state

    val settings = MutableStateFlow(AppSettings())
    val feed = MutableStateFlow<List<FeedItem>>(emptyList())
    val fullscreen = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            refreshSettings(false)
            launch { while (true) { delay(600_000); refreshSettings(true) } }
            delay(6_000)
            while (true) { refreshFeed(); delay(300_000) }
        }
    }

    suspend fun refreshSettings(fresh: Boolean) {
        try { settings.value = repo.settings(fresh) } catch (_: Exception) {}
    }

    suspend fun refreshFeed() {
        try {
            val f = uc.feed()
            if (c.store.snapshot().nSeen == 0L) c.store.updateNow { it.copy(nSeen = System.currentTimeMillis()) }
            feed.value = f
        } catch (_: Exception) {}
    }

    fun unseenCount(u: UserData, f: List<FeedItem>) = f.count { it.ts > u.nSeen }

    fun markNotesSeen() = c.store.update { it.copy(nSeen = System.currentTimeMillis()) }

    // ---- user data ----
    fun isFav(u: UserData, id: String) = u.fav.any { it.id == id }

    fun toggleFav(card: MediaCard): Boolean {
        val was = isFav(user.value, card.id)
        c.store.update { u -> if (was) u.copy(fav = u.fav.filter { it.id != card.id }) else u.copy(fav = listOf(card) + u.fav) }
        return !was
    }

    fun pushHistory(card: MediaCard) = c.store.update { u ->
        val h = listOf(card) + u.hist.filter { !(it.id == card.id && it.epId == card.epId) }
        u.copy(hist = h.take(40))
    }

    fun pushDownload(card: MediaCard) = c.store.update { u ->
        u.copy(dls = (listOf(card) + u.dls.filter { !(it.id == card.id && it.epId == card.epId) }).take(40))
    }

    fun clearList(key: String) = c.store.update { u ->
        when (key) { "hist" -> u.copy(hist = emptyList()); "dls" -> u.copy(dls = emptyList()); else -> u.copy(fav = emptyList()) }
    }

    fun removeFrom(key: String, card: MediaCard) = c.store.update { u ->
        when (key) {
            "hist" -> u.copy(hist = u.hist - card); "dls" -> u.copy(dls = u.dls - card); else -> u.copy(fav = u.fav - card)
        }
    }

    fun markWatched(cid: String, eid: String) = c.store.update { u ->
        val cur = u.watched[cid].orEmpty()
        if (eid in cur) u else u.copy(watched = u.watched + (cid to (cur + eid)))
    }

    fun savePosition(cid: String, eid: String, posMs: Long, ratio: Float?) = c.store.update { u ->
        u.copy(pos = u.pos + ((cid + eid) to posMs), ratio = if (ratio != null) u.ratio + ((cid + eid) to ratio) else u.ratio)
    }

    fun setServer(cid: String, eid: String, idx: Int) = c.store.update { it.copy(server = it.server + ((cid + eid) to idx)) }
    fun setTheme(t: String) = c.store.update { it.copy(theme = t) }
    fun setSkin(s: String) = c.store.update { it.copy(skin = s) }
    fun setAutoplay(b: Boolean) = c.store.update { it.copy(autoplay = b) }
    fun setSpeed(s: Float) = c.store.update { it.copy(speed = s) }
    fun setCc(b: Boolean) = c.store.update { it.copy(cc = b) }
    fun dismissAnnouncement(id: String) = c.store.update { it.copy(annSeen = id) }

    fun bump(col: String, id: String) { viewModelScope.launch { repo.bump(col, id) } }

    fun progress(u: UserData, cid: String, eid: String): Int {
        val r = u.ratio[cid + eid] ?: 0f
        return if (r >= .95f) 100 else Math.round(r * 100)
    }
}
