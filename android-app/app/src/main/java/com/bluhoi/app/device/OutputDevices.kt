package com.bluhoi.app.device

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Имя активного устройства вывода (Bluetooth-колонка/наушники либо динамик). */
object OutputDevices {

    private val typeNames = mapOf(
        AudioDeviceInfo.TYPE_BLE_HEADSET to "BLE-гарнитура",
        AudioDeviceInfo.TYPE_BLE_SPEAKER to "BLE-колонка",
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "Bluetooth-аудио",
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "Bluetooth ( Hands-free )",
        AudioDeviceInfo.TYPE_WIRED_HEADSET to "Проводная гарнитура",
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "Наушники",
        AudioDeviceInfo.TYPE_USB_HEADSET to "USB-гарнитура",
        AudioDeviceInfo.TYPE_HEARING_AID to "Слуховой аппарат",
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "Динамик",
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE to "Динамик",
        AudioDeviceInfo.TYPE_HDMI to "HDMI",
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX to "Remote submix",
    )

    fun hasBluetoothPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    fun describe(context: Context): Pair<String, Boolean> {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val preferred = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        } ?: outputs.firstOrNull { it.isSink } ?: outputs.firstOrNull()
        if (preferred == null) return "Динамик" to false
        val bluetooth = preferred.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            preferred.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            preferred.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
            preferred.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        val label = if (bluetooth && hasBluetoothPermission(context)) {
            runCatching { preferred.productName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching { preferred.address }.getOrNull()?.let { "Bluetooth · $it" }
                ?: "Bluetooth-аудио"
        } else {
            typeNames[preferred.type] ?: "Устройство вывода"
        }
        return label to bluetooth
    }
}
