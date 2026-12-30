"""ADB reverse-port supervisor with USB/Wi‑Fi connection modes and pairing helpers."""

from __future__ import annotations

import logging
import os
import shutil
import subprocess
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from .protocol import AUDIO_PORT, GAMEPAD_PORT

log = logging.getLogger("bluhoi.adb")

POLL_SECONDS = 2.0
PAIR_TIMEOUT_SECONDS = 10.0
CONNECT_TIMEOUT_SECONDS = 8.0

MODE_USB = "usb"
MODE_WIFI = "wifi"
MODE_ALL = "all"
VALID_MODES = (MODE_USB, MODE_WIFI, MODE_ALL)


@dataclass(frozen=True)
class AdbStatus:
    state: str = "starting"
    message: str = "Проверка ADB…"
    serial: str | None = None
    adb_path: str | None = None
    reversed_ports: bool = False
    mode: str = MODE_USB
    transport: str = ""


def find_adb() -> str | None:
    """Locate adb in the environment, PATH, or the standard Android SDK install path."""
    candidates: list[str | None] = [os.environ.get("BLUHOI_ADB"), os.environ.get("ADB_PATH")]
    which = shutil.which("adb")
    if which:
        candidates.append(which)
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        candidates.append(str(Path(local_app_data) / "Android" / "Sdk" / "platform-tools" / "adb.exe"))
    candidates.extend(
        [
            r"C:\Android\platform-tools\adb.exe",
            str(Path.home() / "Android" / "Sdk" / "platform-tools" / "adb.exe"),
        ]
    )
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return candidate
    return None


def is_wireless_serial(serial: str) -> bool:
    """Wireless ADB serials look like `192.168.1.50:5555` or mDNS `adb-..._adb-tls-connect._tcp`."""
    return ":" in serial or "_adb-tls-connect" in serial


class AdbBridge:
    """Checks `adb devices` every two seconds and restores both reverse tunnels.

    Modes:
      * ``usb`` (default) — cable only, wireless transports are ignored so the
        cable keeps priority with ~1 ms ping.
      * ``wifi`` — wireless transports only.
      * ``all`` — USB first, then wireless.
    """

    def __init__(self, on_status: Callable[[AdbStatus], None], mode: str = MODE_USB) -> None:
        self._on_status = on_status
        self._stop = threading.Event()
        self._force = threading.Event()
        self._thread: threading.Thread | None = None
        self._lock = threading.Lock()
        self._reversed_serial: str | None = None
        self._last_status: AdbStatus | None = None
        self._mode = mode if mode in VALID_MODES else MODE_USB

    # ------------------------------------------------------------------ mode
    @property
    def mode(self) -> str:
        return self._mode

    def set_mode(self, mode: str) -> None:
        if mode not in VALID_MODES:
            raise ValueError(f"Неизвестный режим ADB: {mode}")
        with self._lock:
            if self._mode == mode:
                return
            self._mode = mode
            self._reversed_serial = None
        self.reconnect_now()

    @property
    def status(self) -> AdbStatus:
        return self._last_status or AdbStatus()

    # --------------------------------------------------------------- lifecycle
    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop.clear()
        self._force.set()
        self._thread = threading.Thread(target=self._loop, name="BluHoi-ADB", daemon=True)
        self._thread.start()

    def reconnect_now(self) -> None:
        """Run an immediate probe and re-apply the port mappings."""
        self._force.set()

    def stop(self) -> None:
        self._stop.set()
        self._force.set()
        thread = self._thread
        self._thread = None
        if thread is not None and thread.is_alive():
            thread.join(timeout=3.0)

    def _loop(self) -> None:
        while not self._stop.is_set():
            force = self._force.is_set()
            self._force.clear()
            try:
                status = self._probe(force=force)
            except Exception as exc:  # keep the supervisor alive on unexpected OS errors
                log.exception("ADB probe failed")
                status = AdbStatus("error", f"Сбой проверки ADB: {exc}", adb_path=find_adb(), mode=self._mode)
            self._publish(status)
            self._force.wait(POLL_SECONDS)

    def _publish(self, status: AdbStatus) -> None:
        if status == self._last_status:
            return
        self._last_status = status
        try:
            self._on_status(status)
        except Exception:
            log.exception("ADB status callback failed")

    # --------------------------------------------------------------- adb runner
    @staticmethod
    def _run(adb: str, args: list[str], timeout: float = 5.0) -> subprocess.CompletedProcess[str]:
        kwargs: dict[str, object] = {
            "capture_output": True,
            "text": True,
            "encoding": "utf-8",
            "errors": "replace",
            "timeout": timeout,
            "check": False,
        }
        if os.name == "nt":
            kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        return subprocess.run([adb, *args], **kwargs)  # type: ignore[arg-type]

    # ------------------------------------------------------------------- probe
    def _select_device(self, online: list[str]) -> str | None:
        """Pick the online device matching the active mode."""
        mode = self._mode
        wireless = [s for s in online if is_wireless_serial(s)]
        usb = [s for s in online if not is_wireless_serial(s)]
        if mode == MODE_USB:
            return usb[0] if usb else None
        if mode == MODE_WIFI:
            return wireless[0] if wireless else None
        # MODE_ALL: cable always wins because its ping is ~1 ms.
        return usb[0] if usb else (wireless[0] if wireless else None)

    def _probe(self, force: bool) -> AdbStatus:
        adb = find_adb()
        if not adb:
            self._reversed_serial = None
            return AdbStatus(
                "no_adb",
                "adb не найден: установите Android SDK Platform-Tools или добавьте adb в PATH.",
                mode=self._mode,
            )

        try:
            result = self._run(adb, ["devices"])
        except subprocess.TimeoutExpired:
            return AdbStatus("error", "adb devices не ответил вовремя.", adb_path=adb, mode=self._mode)
        except OSError as exc:
            return AdbStatus("error", f"Не удалось запустить adb: {exc}", adb_path=adb, mode=self._mode)

        if result.returncode != 0:
            detail = (result.stderr or result.stdout or "").strip().splitlines()
            message = detail[-1] if detail else f"код возврата {result.returncode}"
            return AdbStatus("error", f"adb devices: {message}", adb_path=adb, mode=self._mode)

        online: list[str] = []
        waiting: list[tuple[str, str]] = []
        for raw_line in result.stdout.splitlines():
            line = raw_line.strip()
            if not line or line.startswith("List of devices") or line.startswith("*"):
                continue
            parts = line.split()
            if len(parts) < 2:
                continue
            serial, state = parts[0], parts[1]
            if state == "device":
                online.append(serial)
            else:
                waiting.append((serial, state))

        serial = self._select_device(online)
        if not online or serial is None:
            self._reversed_serial = None
            if self._mode == MODE_USB and any(is_wireless_serial(s) for s in online):
                return AdbStatus(
                    "no_device",
                    "Подключён только Wi‑Fi ADB. Включите режим «USB + Wi‑Fi» или подключите кабель.",
                    adb_path=adb,
                    mode=self._mode,
                )
            if self._mode == MODE_WIFI and any(not is_wireless_serial(s) for s in online):
                return AdbStatus(
                    "no_device",
                    "Подключён только USB. Переключитесь на «USB + Wi‑Fi» или выполните adb connect.",
                    adb_path=adb,
                    mode=self._mode,
                )
            if waiting:
                wserial, state = waiting[0]
                if state == "unauthorized":
                    return AdbStatus(
                        "unauthorized",
                        "Подтвердите отладку по USB на экране телефона.",
                        serial=wserial,
                        adb_path=adb,
                        mode=self._mode,
                    )
                if state == "offline":
                    return AdbStatus(
                        "offline",
                        "Телефон виден ADB, но находится в состоянии offline. Переподключите кабель.",
                        serial=wserial,
                        adb_path=adb,
                        mode=self._mode,
                    )
                return AdbStatus(
                    "no_device",
                    f"Телефон в состоянии «{state}». Разблокируйте его и разрешите отладку.",
                    serial=wserial,
                    adb_path=adb,
                    mode=self._mode,
                )
            return AdbStatus(
                "no_device",
                "Телефон не найден. Подключите его по USB и включите отладку.",
                adb_path=adb,
                mode=self._mode,
            )

        need_reverse = force or self._reversed_serial != serial
        if need_reverse:
            ok, detail = self._apply_reverse(adb, serial)
            if not ok:
                self._reversed_serial = None
                return AdbStatus(
                    "error",
                    f"Не удалось включить ADB reverse: {detail}",
                    serial=serial,
                    adb_path=adb,
                    mode=self._mode,
                )
            self._reversed_serial = serial

        extra = f" (+{len(online) - 1})" if len(online) > 1 else ""
        kind = "Wi‑Fi-мост активен" if is_wireless_serial(serial) else "USB-мост активен"
        return AdbStatus(
            "online",
            f"{kind}: tcp:{GAMEPAD_PORT} и tcp:{AUDIO_PORT} проброшены на ПК.",
            serial=serial + extra,
            adb_path=adb,
            reversed_ports=True,
            mode=self._mode,
            transport="wifi" if is_wireless_serial(serial) else "usb",
        )

    def _apply_reverse(self, adb: str, serial: str) -> tuple[bool, str]:
        for port in (GAMEPAD_PORT, AUDIO_PORT):
            result = self._run(adb, ["-s", serial, "reverse", f"tcp:{port}", f"tcp:{port}"])
            if result.returncode != 0:
                lines = (result.stderr or result.stdout or "").strip().splitlines()
                return False, lines[-1] if lines else f"порт {port}: код {result.returncode}"
        log.info("ADB reverse restored for %s on ports %s and %s", serial, GAMEPAD_PORT, AUDIO_PORT)
        return True, ""

    # --------------------------------------------------------------- Wi‑Fi ADB
    def pair_wifi(self, ip_port: str, pairing_code: str) -> tuple[bool, str]:
        """Run `adb pair <ip_port> <pairing_code>` with a 10 s timeout."""
        target = (ip_port or "").strip()
        code = (pairing_code or "").strip()
        if not target or ":" not in target:
            return False, "Укажите адрес сопряжения в формате IP:Порт, например 192.168.1.50:37821."
        if not code:
            return False, "Введите 6-значный код сопряжения из настроек разработчика."

        adb = find_adb()
        if not adb:
            return False, "adb не найден: установите Android SDK Platform-Tools или добавьте adb в PATH."

        try:
            result = self._run(adb, ["pair", target, code], timeout=PAIR_TIMEOUT_SECONDS)
        except subprocess.TimeoutExpired:
            return False, "adb pair не ответил за 10 секунд. Проверьте IP, порт и код."
        except OSError as exc:
            return False, f"Не удалось запустить adb: {exc}"

        output = ((result.stdout or "") + "\n" + (result.stderr or "")).strip()
        last_line = output.splitlines()[-1] if output else ""
        if result.returncode == 0 and "Successfully paired" in output:
            log.info("Paired with %s via Wi‑Fi ADB", target)
            self.reconnect_now()
            return True, f"Сопряжение выполнено: {target}"
        if result.returncode == 0 and "pair" in output.lower() and "fail" not in output.lower():
            log.info("adb pair output: %s", last_line)
            self.reconnect_now()
            return True, last_line or f"Сопряжение выполнено: {target}"
        detail = last_line or f"код возврата {result.returncode}"
        return False, f"Ошибка сопряжения: {detail}"

    def connect_wifi(self, ip_port: str) -> tuple[bool, str]:
        """Run `adb connect <ip_port>` and immediately reverse-forward both ports."""
        target = (ip_port or "").strip()
        if not target or ":" not in target:
            return False, "Укажите адрес подключения в формате IP:Порт, например 192.168.1.50:5555."

        adb = find_adb()
        if not adb:
            return False, "adb не найден: установите Android SDK Platform-Tools или добавьте adb в PATH."

        try:
            result = self._run(adb, ["connect", target], timeout=CONNECT_TIMEOUT_SECONDS)
        except subprocess.TimeoutExpired:
            return False, "adb connect не ответил вовремя. Проверьте Wi‑Fi и IP телефона."
        except OSError as exc:
            return False, f"Не удалось запустить adb: {exc}"

        output = ((result.stdout or "") + "\n" + (result.stderr or "")).strip()
        last_line = output.splitlines()[-1] if output else ""
        connected = result.returncode == 0 and (
            "connected to" in output.lower() or "already connected to" in output.lower()
        )
        if not connected:
            detail = last_line or f"код возврата {result.returncode}"
            return False, f"Не удалось подключиться: {detail}"

        ok, detail = self._apply_reverse(adb, target)
        if not ok:
            return False, f"Подключено, но reverse не сработал: {detail}"
        self._reversed_serial = target
        if self._mode == MODE_USB:
            # Wireless connection was explicitly asked for: keep it visible in status.
            self.set_mode(MODE_ALL)
        else:
            self.reconnect_now()
        log.info("Connected to %s via Wi‑Fi ADB; reverse ports %s/%s applied", target, GAMEPAD_PORT, AUDIO_PORT)
        return True, f"Подключено по Wi‑Fi: {target}"
