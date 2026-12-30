package com.bluhoi.app.core

import android.os.Process
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Снимок состояния USB-моста для Dashboard. */
data class LinkUi(
    val enabled: Boolean = false,
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val pingMs: Int = -1,
    val error: String? = null,
    val pads: List<PadSnapshot> = listOf(
        PadSnapshot.empty(0),
        PadSnapshot.empty(1),
        PadSnapshot.empty(2),
        PadSnapshot.empty(3),
    ),
) {
    val attachedCount: Int get() = pads.count { it.attached }
    val gameMode: Boolean get() = enabled && attachedCount > 0
}

private const val DPAD_BITS =
    (1 shl Wire.BIT_DPAD_UP) or (1 shl Wire.BIT_DPAD_DOWN) or
        (1 shl Wire.BIT_DPAD_LEFT) or (1 shl Wire.BIT_DPAD_RIGHT)

/**
 * TCP-клиент порта 19999: отправляет 13-байтовые пакеты слотов 0..3, измеряет реальный
 * RTT эхо-пингом `0xFF` раз в секунду и перехватывает ввод всех подключённых геймпадов,
 * автоматически назначая каждому deviceId свободный слот.
 */
class GamepadEngine {

    /** Раскладка осей: Xbox-подобная (RX/RY — правый стик, Z/RZ — триггеры) и PS-подобная. */
    private class PadLayout(hasRxRy: Boolean) {
        val rightStickX: Int = if (hasRxRy) MotionEvent.AXIS_RX else MotionEvent.AXIS_Z
        val rightStickY: Int = if (hasRxRy) MotionEvent.AXIS_RY else MotionEvent.AXIS_RZ
        val leftTrigger: Int = if (hasRxRy) MotionEvent.AXIS_Z else MotionEvent.AXIS_BRAKE
        val rightTrigger: Int = if (hasRxRy) MotionEvent.AXIS_RZ else MotionEvent.AXIS_GAS

        companion object {
            val STANDARD = PadLayout(hasRxRy = true)
        }
    }

    private inner class Slot {
        var deviceId: Int = -1
        var name: String = ""
        var layout: PadLayout = PadLayout.STANDARD
        var buttons: Int = 0
        var hatBits: Int = 0
        var lx: Int = 0
        var ly: Int = 0
        var rx: Int = 0
        var ry: Int = 0
        var lt: Int = 0
        var rt: Int = 0
        var lastInputNs: Long = 0L

        fun reset() {
            buttons = 0
            hatBits = 0
            lx = 0; ly = 0; rx = 0; ry = 0
            lt = 0; rt = 0
        }
    }

    private val slots = Array(Wire.SLOT_COUNT) { Slot() }
    private val lock = ReentrantLock()
    private val running = AtomicBoolean(false)
    private val dirty = AtomicBoolean(true)

    private val _ui = MutableStateFlow(LinkUi())
    val ui: StateFlow<LinkUi> = _ui.asStateFlow()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var worker: Thread? = null

    /** Выставляется из MainActivity: по deviceId нужны имя контроллера и диапазоны осей. */
    @Volatile
    var deviceProvider: ((Int) -> InputDevice?) = { null }

    val isEnabled: Boolean get() = running.get()

    fun toggle() {
        if (running.get()) stop() else start()
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        _ui.value = _ui.value.copy(enabled = true, connecting = true, error = null)
        worker = thread(name = "BluHoi-Link", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
            linkLoop()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        val sock = socket
        if (sock != null) {
            try {
                sock.outputStream.write(Wire.DISCONNECT_ALL_PACKET)
                sock.outputStream.flush()
            } catch (_: Exception) {
            }
        }
        inLock {
            slots.forEach { slot ->
                slot.deviceId = -1
                slot.name = ""
                slot.reset()
            }
        }
        try {
            sock?.close()
        } catch (_: Exception) {
        }
        worker?.join(800)
        worker = null
        dirty.set(true)
        publish()
    }

    // ------------------------------------------------------------------ ввод

    fun onKeyEvent(event: KeyEvent): Boolean {
        val bit = Wire.buttonBitForKeyCode(event.keyCode) ?: return false
        if (!isGamepadSource(event.source)) return false
        val slotIndex = inLock { assignSlot(event.deviceId) }
        if (slotIndex < 0) return false
        val slot = slots[slotIndex]
        if (event.action == KeyEvent.ACTION_DOWN) {
            slot.buttons = slot.buttons or (1 shl bit)
        } else {
            slot.buttons = slot.buttons and (1 shl bit).inv()
        }
        slot.lastInputNs = System.nanoTime()
        dirty.set(true)
        return true
    }

    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!isGamepadSource(event.source)) return false
        val slotIndex = inLock { assignSlot(event.deviceId) }
        if (slotIndex < 0) return false
        val slot = slots[slotIndex]
        val id = event.deviceId

        val lx = AxisMapper.firstNonZero(event, id, MotionEvent.AXIS_X)
        val ly = AxisMapper.firstNonZero(event, id, MotionEvent.AXIS_Y)
        val rx = AxisMapper.firstNonZero(event, id, MotionEvent.AXIS_RX, slot.layout.rightStickX)
        val ry = AxisMapper.firstNonZero(event, id, MotionEvent.AXIS_RY, slot.layout.rightStickY)
        val lt = AxisMapper.firstNonZero(
            event, id,
            MotionEvent.AXIS_LTRIGGER, slot.layout.leftTrigger, MotionEvent.AXIS_BRAKE,
        )
        val rt = AxisMapper.firstNonZero(
            event, id,
            MotionEvent.AXIS_RTRIGGER, slot.layout.rightTrigger, MotionEvent.AXIS_GAS,
        )
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X, id)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y, id)

        slot.lx = AxisMapper.stickAxis(lx)
        slot.ly = AxisMapper.stickAxis(-ly) // Android: вниз = +, XInput: вверх = +
        slot.rx = AxisMapper.stickAxis(rx)
        slot.ry = AxisMapper.stickAxis(-ry)
        slot.lt = AxisMapper.triggerAxis(lt)
        slot.rt = AxisMapper.triggerAxis(rt)

        var hatBits = 0
        if (hatY <= -0.5f) hatBits = hatBits or (1 shl Wire.BIT_DPAD_UP)
        if (hatY >= 0.5f) hatBits = hatBits or (1 shl Wire.BIT_DPAD_DOWN)
        if (hatX <= -0.5f) hatBits = hatBits or (1 shl Wire.BIT_DPAD_LEFT)
        if (hatX >= 0.5f) hatBits = hatBits or (1 shl Wire.BIT_DPAD_RIGHT)
        slot.hatBits = hatBits

        slot.lastInputNs = System.nanoTime()
        dirty.set(true)
        return true
    }

    /** Система сообщила об удалении контроллера — освобождаем слот и гасимpad на ПК. */
    fun onDeviceLost(deviceId: Int) {
        val released = inLock {
            val index = slots.indexOfFirst { it.deviceId == deviceId }
            if (index < 0) {
                -1
            } else {
                slots[index].deviceId = -1
                slots[index].name = ""
                slots[index].reset()
                index
            }
        }
        if (released >= 0) {
            dirty.set(true)
            sendDisconnect(released)
            publish()
        }
    }

    private fun isGamepadSource(source: Int): Boolean =
        source and InputDevice.SOURCE_JOYSTICK != 0 || source and InputDevice.SOURCE_GAMEPAD != 0

    // ------------------------------------------------------------------ слоты

    /** Вызывается только под lock(). */
    private fun assignSlot(deviceId: Int): Int {
        if (deviceId < 0) return -1
        val existing = slots.indexOfFirst { it.deviceId == deviceId }
        if (existing >= 0) return existing
        val free = slots.indexOfFirst { it.deviceId < 0 }
        if (free < 0) return -1
        val device = deviceProvider(deviceId)
        val hasRxRy = device?.motionRanges?.any { it.axis == MotionEvent.AXIS_RX } ?: true
        slots[free].apply {
            this.deviceId = deviceId
            this.name = device?.name?.takeIf { it.isNotBlank() } ?: "Геймпад #${free + 1}"
            this.layout = PadLayout(hasRxRy)
            reset()
            this.lastInputNs = System.nanoTime()
        }
        dirty.set(true)
        return free
    }

    private fun sendDisconnect(slotIndex: Int) {
        val sock = socket ?: return
        try {
            sock.outputStream.write(Wire.packetHeader(slotIndex))
            sock.outputStream.flush()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ сеть

    private fun linkLoop() {
        val buffer = ByteBuffer.allocate(Wire.SLOT_COUNT * Wire.PACKET_SIZE).order(ByteOrder.BIG_ENDIAN)
        val scratch = ByteArray(4096)
        while (running.get()) {
            var sock: Socket? = null
            try {
                sock = Socket().apply {
                    tcpNoDelay = true
                    keepAlive = true
                    soTimeout = 0
                    connect(InetSocketAddress(Wire.HOST, Wire.GAMEPAD_PORT), Wire.CONNECT_TIMEOUT_MS)
                }
                socket = sock
                inLock { slots.forEach { it.reset() } }
                _ui.value = _ui.value.copy(connecting = false, connected = true, error = null, pingMs = -1)
                dirty.set(true)

                val input = sock.getInputStream()
                val output = sock.getOutputStream()
                var nextSendNs = System.nanoTime()
                var lastPublishNs = 0L
                var lastPingMs = System.currentTimeMillis() - Wire.PING_INTERVAL_MS
                var pingInFlight = false
                var pingSentNs = 0L

                while (running.get()) {
                    val now = System.nanoTime()

                    if (now >= nextSendNs) {
                        val written = inLock { encodeSlots(buffer) }
                        if (written > 0) {
                            output.write(buffer.array(), 0, written)
                            output.flush()
                        }
                        nextSendNs += Wire.SEND_PERIOD_NS
                        if (nextSendNs < now) nextSendNs = now
                    }

                    val wallMs = System.currentTimeMillis()
                    if (!pingInFlight && wallMs - lastPingMs >= Wire.PING_INTERVAL_MS) {
                        output.write(Wire.PING_PACKET)
                        output.flush()
                        pingInFlight = true
                        pingSentNs = System.nanoTime()
                        lastPingMs = wallMs
                    }

                    val available = input.available()
                    if (available > 0) {
                        val read = input.read(scratch, 0, minOf(available, scratch.size))
                        if (read > 0 && pingInFlight) {
                            for (i in 0 until read) {
                                if (scratch[i].toInt() and 0xFF == Wire.PING_BYTE) {
                                    val rttMs = ((System.nanoTime() - pingSentNs) / 1_000_000L)
                                        .toInt().coerceIn(0, 9_999)
                                    _ui.value = _ui.value.copy(pingMs = rttMs)
                                    pingInFlight = false
                                    break
                                }
                            }
                        }
                    }

                    if (dirty.compareAndSet(true, false) || now - lastPublishNs >= 33_000_000L) {
                        lastPublishNs = now
                        publish()
                    }

                    val remainingNs = nextSendNs - System.nanoTime()
                    if (remainingNs > 1_500_000L) {
                        Thread.sleep((remainingNs / 1_000_000L).coerceAtLeast(1L))
                    }
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (error: Exception) {
                if (running.get()) {
                    val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                    _ui.value = _ui.value.copy(
                        connecting = true,
                        connected = false,
                        pingMs = -1,
                        error = detail,
                    )
                    try {
                        Thread.sleep(700)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            } finally {
                socket = null
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
            }
        }
        _ui.value = _ui.value.copy(connecting = false, connected = false, pingMs = -1)
        publish()
    }

    /** Записывает буфер пакетов активных слотов; вызывается под lock(). */
    private fun encodeSlots(buffer: ByteBuffer): Int {
        buffer.clear()
        for (index in slots.indices) {
            val slot = slots[index]
            if (slot.deviceId < 0) continue
            val merged = (slot.buttons and DPAD_BITS.inv()) or slot.hatBits
            buffer.put((index and 0xFF).toByte())
            buffer.putShort((merged and 0x7FFF).toShort())
            buffer.putShort(slot.lx.toShort())
            buffer.putShort(slot.ly.toShort())
            buffer.putShort(slot.rx.toShort())
            buffer.putShort(slot.ry.toShort())
            buffer.put((slot.lt and 0xFF).toByte())
            buffer.put((slot.rt and 0xFF).toByte())
        }
        return buffer.position()
    }

    private fun publish() {
        val pads = ArrayList<PadSnapshot>(Wire.SLOT_COUNT)
        inLock {
            for (index in slots.indices) {
                val slot = slots[index]
                pads += if (slot.deviceId < 0) {
                    PadSnapshot.empty(index)
                } else {
                    PadSnapshot(
                        slot = index,
                        attached = true,
                        deviceId = slot.deviceId,
                        name = slot.name,
                        buttons = (slot.buttons and DPAD_BITS.inv()) or slot.hatBits,
                        lx = slot.lx / 32767f,
                        ly = slot.ly / 32768f,
                        rx = slot.rx / 32767f,
                        ry = slot.ry / 32768f,
                        lt = slot.lt / 255f,
                        rt = slot.rt / 255f,
                    )
                }
            }
        }
        val current = _ui.value
        val next = current.copy(
            enabled = running.get(),
            connecting = running.get() && socket == null,
            connected = running.get() && socket != null,
            pads = pads,
        )
        if (next != current) _ui.value = next
    }

    private inline fun <T> inLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
