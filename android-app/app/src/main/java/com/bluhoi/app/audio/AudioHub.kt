package com.bluhoi.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Состояние аудиотракта для виджета звука. */
data class AudioUi(
    val enabled: Boolean = false,
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val bufferMs: Int = 0,
    val level: Float = 0f,
    val output: String = "Динамик",
    val outputIsBluetooth: Boolean = false,
    val error: String? = null,
)

/** Единая точка состояния аудио: пишет сервис, читает Compose. */
object AudioHub {
    private val _ui = MutableStateFlow(AudioUi())
    val ui: StateFlow<AudioUi> = _ui.asStateFlow()

    fun update(transform: (AudioUi) -> AudioUi) {
        _ui.value = transform(_ui.value)
    }

    fun resetDisabled() {
        _ui.value = AudioUi(
            output = _ui.value.output,
            outputIsBluetooth = _ui.value.outputIsBluetooth,
        )
    }
}
