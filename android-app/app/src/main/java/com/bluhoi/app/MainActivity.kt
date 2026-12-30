package com.bluhoi.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bluhoi.app.audio.AudioHub
import com.bluhoi.app.audio.AudioUi
import com.bluhoi.app.audio.BluHoiAudioService
import com.bluhoi.app.core.LinkUi
import com.bluhoi.app.ui.BluHoiDashboard
import com.bluhoi.app.ui.settings.BluHoiSettings
import com.bluhoi.app.ui.theme.AppPrefs
import com.bluhoi.app.ui.theme.BluHoiTheme
import com.bluhoi.app.ui.theme.ThemeMode
import com.bluhoi.app.ui.widgets.GameModeOverlay
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val engine by lazy { (application as BluHoiApplication).gamepads }

    /** Показан ли сейчас тёмный энергосберегающий оверлей. */
    private val idleOverlay = MutableStateFlow(false)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val idleRunnable = Runnable {
        if (engine.ui.value.gameMode && AppPrefs.gameModeIdleDim.value) idleOverlay.value = true
    }

    private var permissionLauncher: ActivityResultLauncher<Array<String>>? = null
    private var pendingAudioEnable = false

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) {
            engine.onDeviceLost(deviceId)
        }
    }

    private val inputMgr: InputManager?
        get() = getSystemService(InputManager::class.java)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPrefs.init(this)
        engine.deviceProvider = { deviceId -> inputMgr?.getInputDevice(deviceId) }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )

        permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { grants ->
            val notifications = grants[Manifest.permission.POST_NOTIFICATIONS] ?: true
            if (pendingAudioEnable) {
                pendingAudioEnable = false
                if (notifications) BluHoiAudioService.start(this) else AudioHub.update {
                    it.copy(error = "Нет разрешения на уведомления")
                }
            }
        }
        requestStartupPermissions()

        setContent {
            val themeMode by AppPrefs.themeMode.collectAsState()
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            // Иконки статус-бара и навигации следуют за темой: на тёмном фоне — светлые.
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    ) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    ) { darkTheme },
                )
                onDispose { }
            }

            BluHoiTheme(darkTheme = darkTheme) {
                Root()
            }
        }
    }

    @Composable
    private fun Root() {
        val link by engine.ui.collectAsStateWithLifecycle()
        val audio by AudioHub.ui.collectAsStateWithLifecycle()
        val overlay by idleOverlay.collectAsState()
        var showSettings by rememberSaveable { mutableStateOf(false) }

        Box(modifier = Modifier.fillMaxSize()) {
            Crossfade(
                targetState = showSettings,
                animationSpec = tween(220),
                label = "screen",
            ) { settings ->
                if (settings) {
                    BluHoiSettings(onBack = { showSettings = false })
                } else {
                    BluHoiDashboard(
                        link = link,
                        audio = audio,
                        onToggleLink = { engine.toggle() },
                        onToggleAudio = { enable -> toggleAudio(enable) },
                        onOpenSettings = { showSettings = true },
                    )
                }
            }
            if (overlay) {
                GameModeOverlay(
                    statusLine = statusLine(link, audio),
                    onDismiss = { poke() },
                )
            }
        }

        LaunchedEffect(link.gameMode) {
            setKeepScreenOn(link.gameMode)
            if (!link.gameMode) idleOverlay.value = false
        }
    }

    private fun statusLine(link: LinkUi, audio: AudioUi): String = buildString {
        append(if (link.connected) "USB · ${link.pingMs} ms" else "мост офлайн")
        append(" · ")
        append(if (audio.enabled && audio.connected) "звук ${audio.bufferMs} ms" else "звук выключен")
        append(" · геймпадов: ${link.attachedCount}")
    }

    private fun toggleAudio(enable: Boolean) {
        if (!enable) {
            BluHoiAudioService.stop(this)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingAudioEnable = true
            permissionLauncher?.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            return
        }
        BluHoiAudioService.start(this)
    }

    private fun requestStartupPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (needed.isNotEmpty()) {
            permissionLauncher?.launch(needed.toTypedArray())
        }
    }

    /** Любое касание/кнопка: снимаем оверлей и перезапускаем 30-секундный таймер бездействия. */
    private fun poke() {
        if (idleOverlay.value) idleOverlay.value = false
        mainHandler.removeCallbacks(idleRunnable)
        if (AppPrefs.gameModeIdleDim.value) {
            mainHandler.postDelayed(idleRunnable, IDLE_TIMEOUT_MS)
        }
    }

    private fun setKeepScreenOn(keep: Boolean) {
        if (keep) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onResume() {
        super.onResume()
        inputMgr?.registerInputDeviceListener(deviceListener, mainHandler)
        poke()
    }

    override fun onPause() {
        runCatching { inputMgr?.unregisterInputDeviceListener(deviceListener) }
        mainHandler.removeCallbacks(idleRunnable)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) poke()
    }

    // ------------------------------------------------------------- перехват ввода

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        poke()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (engine.onGenericMotionEvent(event)) {
            poke()
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (engine.onKeyEvent(event)) {
            poke()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (engine.onKeyEvent(event)) {
            poke()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private companion object {
        /** 30 с бездействия экрана в Game Mode — тёмный энергосберегающий оверлей. */
        const val IDLE_TIMEOUT_MS = 30_000L
    }
}
