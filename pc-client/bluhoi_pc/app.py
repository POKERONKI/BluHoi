"""Application service container used by the GUI."""

from __future__ import annotations

import json
import logging
import os
import queue
from pathlib import Path
from typing import Any

from .adb_bridge import AdbBridge, MODE_USB, VALID_MODES
from .audio import AudioCapture, AudioInput, AudioServer, find_default_input, list_audio_inputs
from .gamepads import GamepadServer, PadManager

log = logging.getLogger("bluhoi.app")

APP_DIR = Path(os.environ.get("APPDATA", Path.home())) / "BluHoi"
CONFIG_PATH = APP_DIR / "config.json"

DEFAULT_CONFIG: dict[str, Any] = {
    "audio_device_index": None,
    "adb_mode": MODE_USB,
    "last_wifi_ip": "",
    "minimize_to_tray": True,
}


def load_config() -> dict[str, Any]:
    """Read %APPDATA%\\BluHoi\\config.json, filling missing keys with defaults."""
    config = dict(DEFAULT_CONFIG)
    try:
        raw = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return config
    except Exception:
        log.warning("Could not read config %s; using defaults", CONFIG_PATH, exc_info=True)
        return config
    if not isinstance(raw, dict):
        return config
    index = raw.get("audio_device_index")
    if isinstance(index, int) and not isinstance(index, bool):
        config["audio_device_index"] = index
    mode = raw.get("adb_mode")
    if isinstance(mode, str) and mode in VALID_MODES:
        config["adb_mode"] = mode
    wifi_ip = raw.get("last_wifi_ip")
    if isinstance(wifi_ip, str):
        config["last_wifi_ip"] = wifi_ip.strip()
    tray = raw.get("minimize_to_tray")
    if isinstance(tray, bool):
        config["minimize_to_tray"] = tray
    return config


def save_config(config: dict[str, Any]) -> None:
    """Persist the user settings; failures are logged and never crash the UI."""
    try:
        APP_DIR.mkdir(parents=True, exist_ok=True)
        tmp = CONFIG_PATH.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(config, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp, CONFIG_PATH)
    except Exception:
        log.warning("Could not save config to %s", CONFIG_PATH, exc_info=True)


class BluHoiApp:
    def __init__(self, events: "queue.Queue[dict[str, Any]]") -> None:
        self.events = events
        self.config = load_config()
        self.pad_manager = PadManager(on_change=lambda: self._emit("pads"))
        self.gamepad_server = GamepadServer(
            self.pad_manager,
            on_clients=lambda count: self._emit("gamepad_clients", count),
        )
        self.audio_server = AudioServer(
            on_client_change=lambda connected: self._emit("audio_client", connected)
        )
        self.audio_capture = AudioCapture(self.audio_server.submit_chunk)
        self.adb = AdbBridge(
            on_status=lambda status: self._emit("adb", status),
            mode=str(self.config.get("adb_mode", MODE_USB)),
        )

        self.inputs: list[AudioInput] = []
        self.selected_input: AudioInput | None = None
        self.capture_enabled = True
        self.audio_error = ""
        self._started = False

    @property
    def minimize_to_tray(self) -> bool:
        return bool(self.config.get("minimize_to_tray", True))

    @property
    def last_wifi_ip(self) -> str:
        return str(self.config.get("last_wifi_ip", "") or "")

    def set_minimize_to_tray(self, enabled: bool) -> None:
        self.config["minimize_to_tray"] = bool(enabled)
        save_config(self.config)

    def remember_wifi_ip(self, ip_port: str) -> None:
        value = (ip_port or "").strip()
        if value and value != self.config.get("last_wifi_ip"):
            self.config["last_wifi_ip"] = value
            save_config(self.config)

    def _emit(self, kind: str, payload: Any = None) -> None:
        try:
            self.events.put_nowait({"kind": kind, "payload": payload})
        except queue.Full:
            pass

    def start(self) -> None:
        if self._started:
            return
        self.gamepad_server.start()
        try:
            self.audio_server.start()
        except Exception:
            self.gamepad_server.stop()
            self.pad_manager.stop()
            raise
        self.adb.start()
        self._started = True
        self.reload_audio_devices()

    def stop(self) -> None:
        if not self._started:
            return
        self._started = False
        for action in (
            self.audio_capture.stop,
            self.audio_server.stop,
            self.adb.stop,
            self.gamepad_server.stop,
            self.pad_manager.stop,
        ):
            try:
                action()
            except Exception:
                log.exception("Shutdown step failed")

    def connect_usb(self) -> None:
        self.adb.reconnect_now()

    def set_adb_mode(self, mode: str) -> None:
        self.adb.set_mode(mode)
        self.config["adb_mode"] = mode
        save_config(self.config)
        self._emit("adb_mode", mode)

    def pair_wifi_adb(self, ip_port: str, pairing_code: str) -> tuple[bool, str]:
        result = self.adb.pair_wifi(ip_port, pairing_code)
        self._emit("adb")
        return result

    def connect_wifi_adb(self, ip_port: str) -> tuple[bool, str]:
        result = self.adb.connect_wifi(ip_port)
        self.remember_wifi_ip(ip_port)
        self._emit("adb")
        return result

    def reload_audio_devices(self) -> None:
        self.inputs = list_audio_inputs()
        saved = self.config.get("audio_device_index")
        self.selected_input = None
        if isinstance(saved, int) and not isinstance(saved, bool):
            self.selected_input = next(
                (item for item in self.inputs if item.index == saved), None
            )
        if self.selected_input is None:
            self.selected_input = find_default_input(self.inputs)
        if not self.capture_enabled:
            self.audio_error = ""
            return
        if self.selected_input is None:
            self.audio_capture.stop()
            self.audio_error = "Устройства записи не найдены. Установите VB-Audio Virtual Cable."
            return
        self.start_capture(self.selected_input.index)

    def start_capture(self, device_index: int) -> None:
        if not self.capture_enabled:
            return
        item = next((entry for entry in self.inputs if entry.index == device_index), None)
        if item is None:
            self.audio_error = "Выбранное устройство записи недоступно."
            self._emit("audio")
            return
        self.selected_input = item
        if self.config.get("audio_device_index") != device_index:
            self.config["audio_device_index"] = device_index
            save_config(self.config)
        try:
            self.audio_capture.start(device_index)
            self.audio_error = ""
            log.info("Capturing from %s [%s]", item.name, item.hostapi)
        except Exception as exc:
            self.audio_capture.stop()
            self.audio_error = (
                "Не удалось открыть устройство записи в формате 48 кГц / 16 бит / стерео. "
                f"{exc}"
            )
            log.exception("Audio capture start failed")
        self._emit("audio")

    def select_input(self, device_index: int | None) -> None:
        if device_index is None:
            return
        item = next((entry for entry in self.inputs if entry.index == device_index), None)
        if item is None:
            return
        self.selected_input = item
        if self.capture_enabled:
            self.start_capture(device_index)
        else:
            self._emit("audio")

    def set_capture_enabled(self, enabled: bool) -> None:
        self.capture_enabled = bool(enabled)
        if self.capture_enabled:
            if self.selected_input is not None:
                self.start_capture(self.selected_input.index)
            else:
                self.audio_error = "Нет доступных устройств записи."
        else:
            self.audio_capture.stop()
            self.audio_error = ""
        self._emit("audio")

    def snapshot(self) -> dict[str, Any]:
        pads = self.pad_manager.snapshot()
        server = self.audio_server
        return {
            "adb": self.adb.status,
            "pads": pads,
            "gamepad_clients": self.gamepad_server.client_count,
            "audio_client": server.client_connected,
            "audio_packets": server.sent_packets,
            "audio_bytes": server.sent_bytes,
            "audio_dropped": server.dropped_chunks,
            "audio_level": server.level,
            "audio_silence_paused": server.silence_paused,
            "audio_inputs": tuple(self.inputs),
            "audio_input_index": self.selected_input.index if self.selected_input else None,
            "audio_error": self.audio_error,
            "capture_enabled": self.capture_enabled,
        }
