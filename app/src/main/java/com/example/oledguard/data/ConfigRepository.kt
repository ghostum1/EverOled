package com.example.oledguard.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

class ConfigRepository(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("oledguard", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val _state = MutableStateFlow(loadFromPrefs())
    val state: StateFlow<AppState> = _state.asStateFlow()

    fun load(): AppState = _state.value

    fun save(state: AppState) {
        val encoded = runCatching {
            json.encodeToString(AppState.serializer(), state)
        }.getOrNull() ?: return
        prefs.edit().putString(KEY_STATE, encoded).apply()
        _state.value = state
    }

    fun update(block: (AppState) -> AppState) {
        save(block(_state.value))
    }

    private fun loadFromPrefs(): AppState {
        return try {
            val raw = prefs.getString(KEY_STATE, null) ?: return AppState()
            json.decodeFromString(AppState.serializer(), raw)
        } catch (_: Exception) {
            AppState()
        }
    }

    private companion object {
        const val KEY_STATE = "state_json"
    }
}
