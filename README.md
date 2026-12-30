# BluHoi

Низколатентный мост **Windows‑ПК ⇄ Android**: геймпады телефона (Bluetooth/USB) становятся
виртуальными Xbox 360‑контроллерами на ПК через **ViGEmBus**, а звук с ПК приходит на телефон
через **WASAPI** с задержкой в единицы миллисекунд.

Обмен идёт по сырому TCP через `adb reverse`: телефон видит сервисы ПК как `127.0.0.1`,
поэтому Wi‑Fi роутер и интернет не требуются.

```
Телефон (com.bluhoi.app)                       ПК (pc-client)
─────────────────────────────  adb reverse  ─────────────────────────────
GamepadEngine  ── 13-байтовые пакеты ──►  GamepadServer :19999 ─► ViGEmBus (4 слота)
        ▲                                         │
        └────────────── эхо-пинг 0xFF ◄───────────┘
AudioService   ◄─── PCM 48 кГц / 16 бит ─── AudioServer :19998 ◄── WASAPI (sounddevice)
```

## Возможности

* **До 4 геймпадов** одновременно: каждый Bluetooth/USB‑контроллер получает слот `0..3`
  и становится отдельным Xbox 360‑геймпадом в Windows.
* **Звук 48 кГц / 16 бит / стерео** потоком с ПК на телефон через `AudioTrack`
  `PERFORMANCE_MODE_LOW_LATENCY`, пакеты по **10 мс** (`1920` байт).
* **Регулируемый аудиобуфер** на Android (25–120 мс, пресеты «Провод / Ultra‑Low 30 мс»,
  «Bluetooth / Баланс 65 мс», «Wi‑Fi / Стабильный 95 мс»): лимит сокета применяется
  на лету, без пересборки APK.
* **ADB‑мост с автовосстановлением**: ПК‑клиент каждые 2 секунды проверяет `adb devices`
  и восстанавливает `adb reverse tcp:19999 tcp:19999` и `adb reverse tcp:19998 tcp:19998`.
* **Режимы ADB**: «Только USB» (кабель в приоритете, пинг ~1 мс) и «USB + Wi‑Fi».
* **Настройка Wi‑Fi ADB** прямо из GUI: сопряжение по 6‑значному коду (`adb pair`)
  и подключение по `IP:Порт` (`adb connect`).
* **Системный трей Windows** (pystray + Pillow) с переключением режима и автозапуском
  в трей, а также сохранением настроек в `%APPDATA%\BluHoi\config.json`.
* **Материальный тёмный интерфейс** (Material 3 / Pixel): карточки без рамок
  и теней, лавандовый акцент `#D0BCFF`, VU‑метр с пиковым значением,
  плюс быстрая кнопка `mmsys.cpl` (настройки звука Windows).

## Архитектура

### Порты и протокол

| Назначение        | Адрес                   | Формат                                   |
|-------------------|-------------------------|------------------------------------------|
| Геймпады          | `127.0.0.1:19999` (TCP) | 13‑байтовые пакеты, Big‑Endian          |
| Звук              | `127.0.0.1:19998` (TCP) | PCM 48 кГц, 16 бит, стерео, LE, 10 мс    |

Пакет геймпада (13 байт):

| Поле    | Размер   | Диапазон / значения                       |
|---------|----------|-------------------------------------------|
| SlotID  | 1 байт   | `0..3`; `0xFE` — сентинел отключения      |
| Buttons | 2 байта  | битмаска Xbox 360 (15 бит)                |
| LX, LY  | 2 байта  | signed short `-32768..32767`              |
| RX, RY  | 2 байта  | signed short `-32768..32767`              |
| LT, RT  | 1 байт   | unsigned byte `0..255`                    |

Служебные сообщения:

* `0xFF` (1 байт) — эхо‑пинг: сервер отвечает тем же байтом, телефон измеряет RTT раз в секунду
  и показывает реальный пинг моста в UI.
* 13 байт с `SlotID = 0xFE` — отключение слота: в поле `Buttons` лежит номер слота `0..3`
  либо `0xFF` («удалить все виртуальные геймпады»).

### Звук

* `48000 Hz`, 16 бит, стерео, Little‑Endian, потоком из `127.0.0.1:19998`.
* Высокоприоритетный поток Android (`Process.THREAD_PRIORITY_URGENT_AUDIO`) внутри
  `ForegroundService` с постоянным уведомлением «BluHoi Audio» и кнопкой «Стоп».
* Воспроизведение — `AudioTrack` с `PERFORMANCE_MODE_LOW_LATENCY` и `CONTENT_TYPE_MOVIE`.
* Защита от роста задержки: если в сокете накопилось больше `audioBufferMs` мс данных,
  старые байты сбрасываются, остаётся свежий чанк. Значение настраивается в
  **Настройки → «Аудиобуфер и задержка»** и применяется на лету.

### Компоненты ПК‑клиента (`pc-client/`)

| Файл                     | Назначение                                                |
|--------------------------|-----------------------------------------------------------|
| `main.py`                | Точка входа, логирование, запуск GUI                      |
| `bluhoi_pc/app.py`       | Сервисный контейнер, загрузка/сохранение `config.json`    |
| `bluhoi_pc/gui.py`       | Material 3 Dark GUI (CustomTkinter) + системный трей      |
| `bluhoi_pc/adb_bridge.py`| Супервизор ADB, `adb reverse`, `adb pair` / `connect`      |
| `bluhoi_pc/audio.py`     | WASAPI‑захват (sounddevice) и TCP‑сервер звука :19998     |
| `bluhoi_pc/gamepads.py`  | TCP‑сервер :19999 и ViGEmBus‑геймпады (4 слота)           |
| `bluhoi_pc/protocol.py`  | Формат пакетов, константы портов и аудио                  |

## Требования

### Windows

* **Python 3.11+** (проверено на 3.13) и пакеты из `pc-client/requirements.txt`:
  `customtkinter`, `sounddevice`, `vgamepad`, `pystray`, `Pillow`.
* **ViGEmBus** — драйвер виртуальных Xbox 360‑геймпадов
  ([релиз ViGEmBus](https://github.com/nefarius/ViGEmBus/releases)).
* **Android Platform‑Tools** (`adb` в `PATH` или `%LOCALAPPDATA%\Android\Sdk\platform-tools`).
* **VB‑Audio Virtual Cable** — виртуальное аудиоустройство для передачи звука
  ([VB‑AUDIO](https://vb-audio.com/Cable/)).
* Свободные порты **19998** и **19999**.

### Android

* **Android 11 (API 30)** и выше; target/compile SDK 36, JDK 17+ для сборки.
* Разрешения: `INTERNET` (loopback), `FOREGROUND_SERVICE` (+ `FOREGROUND_SERVICE_MEDIA_PLAYBACK`),
  `POST_NOTIFICATIONS`, `WAKE_LOCK`, `BLUETOOTH_CONNECT`.

## Пошаговый запуск на ПК

```powershell
cd pc-client
python -m venv .venv
.\.venv\Scripts\activate
python -m pip install -r requirements.txt
python main.py
```

1. Установите **ViGEmBus** и перезагрузите Windows (если ещё не установлен).
2. Установите **VB‑Audio Virtual Cable**: после установки появится устройство записи
   `CABLE Output (VB-Audio Virtual Cable)`. В BluHoi выберите его в поле
   «Устройство записи» (оно обычно наверху списка).
3. Чтобы звук ПК шёл на телефон, перенаправьте вывод аудио Windows на `CABLE Input`
   (Параметры звука → устройство вывода; кнопка **`mmsys.cpl`** в карточке аудио
   открывает классическую панель «Звук» Windows).
4. Подключите телефон по USB и включите «Отладку по USB». ПК‑клиент сам поднимет
   `adb reverse` для портов `19999` и `19998` и покажет «Подключено» в карточке ADB‑моста.

### ADB по Wi‑Fi

1. На телефоне: **Настройки → Система → Для разработчиков → Беспроводная отладка**.
2. В BluHoi нажмите **«Настройка Wi‑Fi ADB»**.
3. В разделе «Сопряжение устройства с помощью кода» телефон показывает `IP:порт`
   и 6‑значный код. Введите их в поля «IP:Порт сопряжения» и «6‑значный код»,
   нажмите **«Связать (adb pair)»**.
4. Введите `IP:порт` из раздела «IP‑адрес и порт» в поле «IP:Порт подключения»
   и нажмите **«Подключить по Wi‑Fi»**. Последний IP сохраняется в `config.json`.
5. Для Wi‑Fi выберите режим **«USB + Wi‑Fi»** в переключателе режима ADB.

## Пошаговый запуск на Android

1. Соберите APK:

   ```bat
   cd android-app
   gradlew.bat assembleDebug
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```

   > На Xiaomi/MIUI для `adb install` нужно включить «Отладка по USB (настройки безопасности)» —
   > иначе установка завершится с `INSTALL_FAILED_USER_RESTRICTED`.

2. Запустите **BluHoi** на телефоне. Мост геймпадов стартует автоматически;
   тап по «цветку» включает/выключает мост (`USB` / `OFF`).
3. Подключите геймпад по Bluetooth или USB. В карточке геймпадов появится имя устройства и слот.
4. Включите тумблер **«Звук с ПК»** — откроется foreground‑уведомление «BluHoi Audio».
5. При необходимости отрегулируйте буфер: **Настройки → «Аудиобуфер и задержка»**
   (ползунок 25–120 мс с шагом 5 мс или пресеты «Провод / Ultra‑Low 30 мс»,
   «Bluetooth / Баланс 65 мс», «Wi‑Fi / Стабильный 95 мс»). Значение сразу применяется
   к работающему аудиопотоку.

## Сборка автономного `.exe`

```bat
cd pc-client
build_release.bat
```

Скрипт устанавливает зависимости и `pyinstaller` (если его нет), затем собирает
`dist\BluHoi.exe` (`--onefile --noconsole`) с ресурсами `customtkinter`.

## Настройки ПК‑клиента

Файл `%APPDATA%\BluHoi\config.json` хранит:

```json
{
  "audio_device_index": null,
  "adb_mode": "usb",
  "last_wifi_ip": "",
  "minimize_to_tray": true
}
```

## Структура репозитория

```
BluHoi/
├── README.md
├── .gitignore
├── pc-client/
│   ├── main.py
│   ├── requirements.txt
│   ├── build_release.bat
│   └── bluhoi_pc/
│       ├── app.py
│       ├── gui.py
│       ├── adb_bridge.py
│       ├── audio.py
│       ├── gamepads.py
│       └── protocol.py
└── android-app/
    ├── settings.gradle.kts / build.gradle.kts / gradle.properties
    ├── gradle/wrapper/…
    └── app/src/main/
        ├── AndroidManifest.xml
        └── java/com/bluhoi/app/
            ├── BluHoiApplication.kt
            ├── MainActivity.kt
            ├── core/{Wire,GamepadEngine}.kt
            ├── audio/{AudioHub,BluHoiAudioService}.kt
            ├── device/OutputDevices.kt
            └── ui/
                ├── Shapes.kt
                ├── Dashboard.kt
                ├── settings/Settings.kt
                ├── theme/{AppPrefs,Color,Theme,Type}.kt
                └── widgets/…
```

## Проверка

```powershell
# Python-синтаксис
cd pc-client
python -m py_compile main.py bluhoi_pc\*.py

# Android-сборка
cd android-app
.\gradlew.bat assembleDebug
```

| Что проверяем         | Где смотреть                                         |
|-----------------------|------------------------------------------------------|
| Мост жив              | «цветок» на Dashboard: `USB`, подпись `BluHoi · 1 ms` |
| Задержка ввода        | бейдж «ввод» в капсуле (эхо‑пинг 1 Гц)               |
| Задержка аудио        | бейдж «аудио» (AudioTrack latency + сокет)           |
| Лимит буфера          | карточка «Звук с ПК»: «65 мс лимит»                  |
| Контроллер виден ПК   | карточка геймпадов: имя устройства, слот 0..3       |
| Звук идёт             | уведомление «BluHoi Audio» с кнопкой «Стоп»         |
