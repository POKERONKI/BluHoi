package com.bluhoi.app

import android.app.Application
import com.bluhoi.app.core.GamepadEngine

/** Держит единственную игру геймпадных движков на всё время жизни процесса. */
class BluHoiApplication : Application() {

    /** Мост геймпадов живёт в процессе: его состояние видят Activity и Dashboard. */
    val gamepads: GamepadEngine by lazy { GamepadEngine() }

    override fun onCreate() {
        super.onCreate()
        // Геймпадный мост стартует сразу: переподключение к ПК происходит автоматически.
        gamepads.start()
    }
}
