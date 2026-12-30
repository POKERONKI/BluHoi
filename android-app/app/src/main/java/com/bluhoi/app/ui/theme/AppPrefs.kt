package com.bluhoi.app.ui.theme

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Режим оформления: системный, принудительно светлый или принудительно тёмный. */
enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "Система"),
    LIGHT("light", "Светлая"),
    DARK("dark", "Тёмная");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * Лёгкое хранилище пользовательских настроек в SharedPreferences.
 * Состояние лежит в StateFlow, поэтому изменения применяются без перезапуска.
 */
object AppPrefs {
    private const val FILE_NAME = "bluhoi_prefs"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_GAMEMODE_IDLE = "gamemode_idle_dim"
    private const val KEY_AUDIO_BUFFER_MS = "audio_buffer_ms"

    /** Допустимые границы и шаг лимита аудиобуфера (мс). */
    const val AUDIO_BUFFER_MIN_MS = 25
    const val AUDIO_BUFFER_MAX_MS = 120
    const val AUDIO_BUFFER_STEP_MS = 5
    const val AUDIO_BUFFER_DEFAULT_MS = 65

    private var prefs: SharedPreferences? = null

    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _gameModeIdleDim = MutableStateFlow(true)
    val gameModeIdleDim: StateFlow<Boolean> = _gameModeIdleDim.asStateFlow()

    private val _audioBufferMs = MutableStateFlow(AUDIO_BUFFER_DEFAULT_MS)
    val audioBufferMs: StateFlow<Int> = _audioBufferMs.asStateFlow()

    fun init(context: Context) {
        val application = context.applicationContext
        val shared = application.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        prefs = shared
        _themeMode.value = ThemeMode.fromKey(shared.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.key))
        _gameModeIdleDim.value = shared.getBoolean(KEY_GAMEMODE_IDLE, true)
        _audioBufferMs.value = clampBufferMs(shared.getInt(KEY_AUDIO_BUFFER_MS, AUDIO_BUFFER_DEFAULT_MS))
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        prefs?.edit()?.putString(KEY_THEME_MODE, mode.key)?.apply()
    }

    fun setGameModeIdleDim(enabled: Boolean) {
        _gameModeIdleDim.value = enabled
        prefs?.edit()?.putBoolean(KEY_GAMEMODE_IDLE, enabled)?.apply()
    }

    /** Сохраняет лимит аудиобуфера (25..120 мс, шаг 5 мс). Читается сервисом на лету. */
    fun setAudioBufferMs(value: Int) {
        val clamped = clampBufferMs(value)
        if (_audioBufferMs.value == clamped) return
        _audioBufferMs.value = clamped
        prefs?.edit()?.putInt(KEY_AUDIO_BUFFER_MS, clamped)?.apply()
    }

    fun clampBufferMs(value: Int): Int {
        val bounded = value.coerceIn(AUDIO_BUFFER_MIN_MS, AUDIO_BUFFER_MAX_MS)
        val snapped = ((bounded + AUDIO_BUFFER_STEP_MS / 2) / AUDIO_BUFFER_STEP_MS) * AUDIO_BUFFER_STEP_MS
        return snapped.coerceIn(AUDIO_BUFFER_MIN_MS, AUDIO_BUFFER_MAX_MS)
    }
}
