package com.bluhoi.app.core

import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Бинарный протокол BluHoi поверх TCP (adb reverse → 127.0.0.1).
 *
 * Пакет геймпада — ровно 13 байт, Big-Endian:
 * `slot:u8 buttons:u16 lx:i16 ly:i16 rx:i16 ry:i16 lt:u8 rt:u8`.
 * Плюс 1-байтовый эхо-пинг `0xFF` (ПК отвечает тем же байтом) и 13-байтовый
 * сентинел отключения слота: slot = `0xFE`, в поле buttons — номер слота
 * либо `0xFF` («удалить все виртуальные геймпады»). Валидные slot: 0..3.
 */
object Wire {
    const val HOST = "127.0.0.1"
    const val GAMEPAD_PORT = 19999
    const val AUDIO_PORT = 19998

    const val PACKET_SIZE = 13
    const val SLOT_COUNT = 4

    const val PING_BYTE = 0xFF
    const val DISCONNECT_SLOT = 0xFE
    const val DISCONNECT_ALL = 0xFF

    /** Период отправки пакетов: 8 мс ≈ 125 Гц, чтобы стики приходили чаще, чем кадр экрана. */
    const val SEND_PERIOD_NS = 8_000_000L

    /** Интервал эхо-пинга для измерения реального RTT USB-моста. */
    const val PING_INTERVAL_MS = 1_000L

    const val CONNECT_TIMEOUT_MS = 1_500

    /** Мёртвая зона стика (доля диапазона). */
    const val DEADZONE = 0.08f

    // Аудио: 48 кГц, 16 бит, стерео, Little-Endian PCM.
    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 2
    const val BYTES_PER_FRAME = CHANNELS * 2
    const val AUDIO_CHUNK_MS = 10
    const val AUDIO_CHUNK_BYTES = SAMPLE_RATE * CHANNELS * 2 * AUDIO_CHUNK_MS / 1000

    /** Порог накопления: больше 25 мс непрочитанных байтов — старые сбрасываются. */
    const val AUDIO_DRIFT_LIMIT_MS = 25L
    const val AUDIO_DRIFT_LIMIT_BYTES =
        (SAMPLE_RATE.toLong() * CHANNELS * 2 * AUDIO_DRIFT_LIMIT_MS / 1000L).toInt()

    // Биты маски кнопок (порядок совпадает с XINPUT_BITS на ПК).
    const val BIT_A = 0
    const val BIT_B = 1
    const val BIT_X = 2
    const val BIT_Y = 3
    const val BIT_LB = 4
    const val BIT_RB = 5
    const val BIT_BACK = 6
    const val BIT_START = 7
    const val BIT_GUIDE = 8
    const val BIT_LS = 9
    const val BIT_RS = 10
    const val BIT_DPAD_UP = 11
    const val BIT_DPAD_DOWN = 12
    const val BIT_DPAD_LEFT = 13
    const val BIT_DPAD_RIGHT = 14

    val BUTTON_LABELS = arrayOf(
        "A", "B", "X", "Y", "LB", "RB", "Back", "Start",
        "Guide", "LS", "RS", "↑", "↓", "←", "→",
    )

    /** keyCode → бит маски; null означает «не кнопка геймпада». */
    fun buttonBitForKeyCode(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> BIT_A
        KeyEvent.KEYCODE_BUTTON_B -> BIT_B
        KeyEvent.KEYCODE_BUTTON_X -> BIT_X
        KeyEvent.KEYCODE_BUTTON_Y -> BIT_Y
        KeyEvent.KEYCODE_BUTTON_L1 -> BIT_LB
        KeyEvent.KEYCODE_BUTTON_R1 -> BIT_RB
        KeyEvent.KEYCODE_BUTTON_SELECT -> BIT_BACK
        KeyEvent.KEYCODE_BUTTON_START -> BIT_START
        KeyEvent.KEYCODE_BUTTON_MODE -> BIT_GUIDE
        KeyEvent.KEYCODE_BUTTON_THUMBL -> BIT_LS
        KeyEvent.KEYCODE_BUTTON_THUMBR -> BIT_RS
        KeyEvent.KEYCODE_DPAD_UP -> BIT_DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> BIT_DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> BIT_DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> BIT_DPAD_RIGHT
        else -> null
    }

    /**
     * 13-байтовый сентинел отключения: байт 0 = 0xFE, номер слота лежит в младшем байте
     * поля Buttons (байты 1..2 Big-Endian), остальное нули.
     */
    fun packetHeader(slot: Int): ByteArray {
        val disconnect = ByteArray(PACKET_SIZE)
        disconnect[0] = DISCONNECT_SLOT.toByte()
        disconnect[1] = 0
        disconnect[2] = (slot and 0xFF).toByte()
        return disconnect
    }

    val DISCONNECT_ALL_PACKET: ByteArray = packetHeader(DISCONNECT_ALL)
    val PING_PACKET: ByteArray = byteArrayOf(PING_BYTE.toByte())
}

/** Нормализация входных значений Android в диапазон протокола. */
object AxisMapper {

    /** -1f..1f → -32768..32767 с мёртвой зоной Wire.DEADZONE. */
    fun stickAxis(value: Float): Int {
        val clamped = value.coerceIn(-1f, 1f)
        val magnitude = abs(clamped)
        if (magnitude < Wire.DEADZONE) return 0
        val scaled = (magnitude - Wire.DEADZONE) / (1f - Wire.DEADZONE)
        val signed = if (clamped < 0f) -scaled else scaled
        return (signed * 32767f).roundToInt().coerceIn(-32768, 32767)
    }

    /** Триггеры Android бывают 0..1 (покой 0) и -1..1 (покой -1) — приводим к 0..255. */
    fun triggerAxis(value: Float): Int {
        val clamped = value.coerceIn(-1f, 1f)
        val normalized = if (clamped < 0f) (clamped + 1f) * 0.5f else clamped
        return (normalized * 255f).roundToInt().coerceIn(0, 255)
    }

    /** Первый ненулевой axis из списка: у разных контроллеров оси нумеруются по-разному. */
    fun firstNonZero(event: MotionEvent, deviceId: Int, vararg axes: Int): Float {
        for (axis in axes) {
            val value = event.getAxisValue(axis, deviceId)
            if (value != 0f) return value
        }
        return 0f
    }
}

/** Иммутабельный снимок состояния контроллера для Compose. */
data class PadSnapshot(
    val slot: Int,
    val attached: Boolean,
    val deviceId: Int,
    val name: String,
    val buttons: Int,
    val lx: Float,
    val ly: Float,
    val rx: Float,
    val ry: Float,
    val lt: Float,
    val rt: Float,
) {
    val pressedLabels: List<String>
        get() = List(Wire.BUTTON_LABELS.size) { i -> i }
            .filter { buttons and (1 shl it) != 0 }
            .map { Wire.BUTTON_LABELS[it] }

    companion object {
        fun empty(slot: Int) = PadSnapshot(
            slot = slot,
            attached = false,
            deviceId = -1,
            name = "",
            buttons = 0,
            lx = 0f, ly = 0f, rx = 0f, ry = 0f, lt = 0f, rt = 0f,
        )
    }
}
