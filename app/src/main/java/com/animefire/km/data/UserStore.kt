package com.animefire.km.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.userDs by preferencesDataStore("af_user")

/** Local persistence (favorites, history, downloads, progress, preferences) via DataStore. */
class UserStore(private val ctx: Context, private val scope: CoroutineScope) {
    private val key = stringPreferencesKey("user_json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val loaded = CompletableDeferred<Unit>()
    private val _state = MutableStateFlow(UserData())
    val state: StateFlow<UserData> = _state

    init {
        scope.launch {
            try {
                ctx.userDs.data.first()[key]?.let { s -> runCatching { _state.value = json.decodeFromString<UserData>(s) } }
            } finally {
                loaded.complete(Unit)
            }
        }
    }

    suspend fun snapshot(): UserData { loaded.await(); return _state.value }

    suspend fun updateNow(f: (UserData) -> UserData) {
        loaded.await()
        _state.value = f(_state.value)
        val s = json.encodeToString(_state.value)
        ctx.userDs.edit { it[key] = s }
    }

    fun update(f: (UserData) -> UserData) { scope.launch { updateNow(f) } }
}
