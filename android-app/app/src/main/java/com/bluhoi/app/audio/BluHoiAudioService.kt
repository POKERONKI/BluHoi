package com.bluhoi.app.audio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioDeviceInfo
import android.media.AudioDeviceCallback
import android.media.AudioManager
import android.media.AudioTrack
import android.os.IBinder
import java.util.concurrent.atomic.AtomicBoolean
import android.os.Process
import androidx.core.app.NotificationCompat
import com.bluhoi.app.MainActivity
import com.bluhoi.app.R
import com.bluhoi.app.core.Wire
import com.bluhoi.app.device.OutputDevices
import com.bluhoi.app.ui.theme.AppPrefs
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/**
 * Foreground-сервис низколатентного приёма звука с ПК.
 *
 * Поток с приоритетом THREAD_PRIORITY_URGENT_AUDIO читает сырой PCM 48 кГц / 16 бит / стерео
 * из 127.0.0.1:19998 (adb reverse) и льёт его в AudioTrack с PERFORMANCE_MODE_LOW_LATENCY
 * и минимальным буфером. Если в сокете скопилось больше 25 мс данных — старые байты сбрасываются,
 * поэтому задержка не растёт при просадках планировщика.
 */
class BluHoiAudioService : Service() {

    private var worker: Thread? = null
    private val running = AtomicBoolean(false)
    private var deviceCallback: AudioDeviceCallback? = null

    /** Активный аудиосокет: нужен, чтобы будить блокирующий read при остановке. */
    @Volatile
    private var activeSocket: Socket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        registerDeviceWatcher()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        promoteToForeground()
        if (!running.compareAndSet(false, true)) return START_STICKY
        AudioHub.update { it.copy(enabled = true, connecting = true, error = null) }
        refreshOutput()
        worker = thread(name = "BluHoi-Audio", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            audioLoop()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        // Блокирующий read в audioLoop просыпается только от закрытого сокета.
        runCatching { activeSocket?.close() }
        worker?.interrupt()
        worker?.join(1200)
        worker = null
        unregisterDeviceWatcher()
        AudioHub.resetDisabled()
        super.onDestroy()
    }

    // ------------------------------------------------------------- сервис

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.channel_description)
            setShowBadge(false)
            setSound(null, null)
            enableLights(false)
            lockscreenVisibility = NotificationCompat.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): android.app.Notification {
        val content = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, BluHoiAudioService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bluhoi)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setContentIntent(content)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(0, getString(R.string.action_stop), stop)
            .build()
    }

    private fun promoteToForeground(text: String = getString(R.string.notification_stopped)) {
        // minSdk = 30, поэтому типизированная версия startForeground доступна всегда.
        startForeground(
            NOTIFICATION_ID,
            buildNotification(text),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    private fun registerDeviceWatcher() {
        val manager = getSystemService(AudioManager::class.java)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                refreshOutput()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                refreshOutput()
            }
        }
        manager.registerAudioDeviceCallback(callback, null)
        deviceCallback = callback
    }

    private fun unregisterDeviceWatcher() {
        deviceCallback?.let {
            runCatching { getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }
        }
        deviceCallback = null
    }

    private fun refreshOutput() {
        val (label, bluetooth) = OutputDevices.describe(this)
        AudioHub.update { it.copy(output = label, outputIsBluetooth = bluetooth) }
    }

    // ------------------------------------------------------------- аудио

    private fun audioLoop() {
        var socket: Socket? = null
        var track: AudioTrack? = null
        val chunk = ByteArray(Wire.AUDIO_CHUNK_BYTES)
        val maxDriftBytes = driftLimitBytes(AppPrefs.AUDIO_BUFFER_MAX_MS)
        val scratch = ByteArray(max(maxDriftBytes, Wire.AUDIO_CHUNK_BYTES) + 4096)
        var lastUiUpdateNs = 0L
        var level = 0f

        while (running.get()) {
            try {
                AudioHub.update { it.copy(connecting = true, connected = false) }
                socket = Socket().apply {
                    tcpNoDelay = true
                    keepAlive = true
                    soTimeout = 0
                    receiveBufferSize = 32 * 1024
                    connect(InetSocketAddress(Wire.HOST, Wire.AUDIO_PORT), Wire.CONNECT_TIMEOUT_MS)
                }
                activeSocket = socket
                val input = socket.getInputStream()

                track = buildTrack()
                track.play()
                // Задержка аудиобуфера считается по playhead: сколько кадров ещё не отыграно.
                var framesWritten = 0L
                val startHead = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                val capacityMs = track.bufferCapacityInFrames.coerceAtLeast(1) * 1000L / Wire.SAMPLE_RATE

                AudioHub.update {
                    it.copy(
                        connecting = false,
                        connected = true,
                        bufferMs = 0,
                        error = null,
                    )
                }
                promoteToForeground("Звук с ПК идёт · ${capacityMs} мс ёмкость буфера")
                refreshOutput()

                while (running.get()) {
                    val pending = input.available()
                    // Лимит берётся из настройки «Аудиобуфер и задержка» и применяется на лету.
                    val driftLimit = driftLimitBytes(AppPrefs.audioBufferMs.value)
                    if (pending > driftLimit) {
                        var drop = pending - Wire.AUDIO_CHUNK_BYTES * 2
                        while (drop > 0) {
                            val n = input.read(scratch, 0, minOf(drop, scratch.size))
                            if (n <= 0) break
                            drop -= n
                        }
                    }

                    if (!readFully(input, chunk)) break

                    level = peak(chunk).coerceAtLeast(level * 0.72f)

                    val written = track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    framesWritten += written / Wire.BYTES_PER_FRAME

                    val now = System.nanoTime()
                    if (now - lastUiUpdateNs >= 60_000_000L) {
                        lastUiUpdateNs = now
                        val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                        val queuedFrames = (startHead + framesWritten - head).coerceAtLeast(0L)
                        val socketMs = input.available() * 1000L /
                            (Wire.SAMPLE_RATE.toLong() * Wire.BYTES_PER_FRAME)
                        val bufferMs = (queuedFrames * 1000L / Wire.SAMPLE_RATE + socketMs).toInt()
                        AudioHub.update {
                            it.copy(
                                level = level,
                                bufferMs = bufferMs,
                                connected = true,
                                connecting = false,
                            )
                        }
                    }
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (error: Exception) {
                if (running.get()) {
                    val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                    AudioHub.update { it.copy(connecting = true, connected = false, level = 0f, error = detail) }
                    try {
                        Thread.sleep(600)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            } finally {
                runCatching { track?.pause() }
                runCatching { track?.flush() }
                runCatching { track?.release() }
                track = null
                runCatching { socket?.close() }
                socket = null
                activeSocket = null
            }
        }

        AudioHub.update { it.copy(connecting = false, connected = false, level = 0f, bufferMs = 0) }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun buildTrack(): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(
            Wire.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(Wire.AUDIO_CHUNK_BYTES)
        val bufferSize = max(minBuffer * 2, Wire.AUDIO_CHUNK_BYTES * 4)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(Wire.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setBufferSizeInBytes(bufferSize)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** Байты, которые могут копиться в сокете для заданного лимита в миллисекундах. */
    private fun driftLimitBytes(bufferMs: Int): Int {
        val clamped = bufferMs.coerceIn(AppPrefs.AUDIO_BUFFER_MIN_MS, AppPrefs.AUDIO_BUFFER_MAX_MS)
        return (clamped.toLong() * Wire.SAMPLE_RATE * Wire.BYTES_PER_FRAME / 1000L).toInt()
    }

    private fun readFully(input: java.io.InputStream, destination: ByteArray): Boolean {
        var offset = 0
        while (offset < destination.size) {
            if (!running.get()) return false
            val read = input.read(destination, offset, destination.size - offset)
            if (read == -1) return false
            if (read > 0) {
                offset += read
            } else {
                Thread.yield()
            }
        }
        return true
    }

    private fun peak(chunk: ByteArray): Float {
        var peakValue = 0
        var index = 0
        while (index + 1 < chunk.size) {
            val sample = (chunk[index].toInt() and 0xFF) or (chunk[index + 1].toInt() shl 8)
            val signed = sample.toShort().toInt()
            val magnitude = abs(signed)
            if (magnitude > peakValue) peakValue = magnitude
            index += 2
        }
        return (peakValue / 32768f).coerceIn(0f, 1f)
    }

    companion object {
        private const val CHANNEL_ID = "bluhoi.audio"
        private const val NOTIFICATION_ID = 0xBD1
        const val ACTION_STOP = "com.bluhoi.app.action.STOP_AUDIO"

        fun start(context: Context) {
            val intent = Intent(context, BluHoiAudioService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BluHoiAudioService::class.java))
        }

        fun toggle(context: Context, enabled: Boolean) {
            if (enabled) start(context) else stop(context)
        }
    }
}
