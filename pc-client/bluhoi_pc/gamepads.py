"""Low-latency gamepad TCP server and dynamic ViGEmBus Xbox 360 pads."""

from __future__ import annotations

import logging
import socket
import threading
import time
from dataclasses import dataclass
from typing import Callable

from .protocol import (
    AXIS_MAX,
    AXIS_MIN,
    DISCONNECT_SLOT,
    GAMEPAD_PORT,
    HOST,
    PACKET,
    PACKET_SIZE,
    PAD_TIMEOUT_SECONDS,
    PING_BYTE,
    PadState,
    XINPUT_BUTTON_MASKS,
    clamp,
)

try:
    import vgamepad as vg
except Exception as exc:  # the driver can be missing on the user's machine; show the reason in GUI
    vg = None
    VGAME_IMPORT_ERROR: Exception | None = exc
else:
    VGAME_IMPORT_ERROR = None

log = logging.getLogger("bluhoi.gamepads")

MAX_SLOTS = 4


@dataclass(frozen=True)
class PadSlotSnapshot:
    index: int
    active: bool
    pressing: bool
    error: str | None


@dataclass(frozen=True)
class PadsSnapshot:
    slots: tuple[PadSlotSnapshot, ...]
    error: str | None


class _VirtualPadSlot:
    def __init__(self, index: int) -> None:
        self.index = index
        self.pad = None
        self.state = PadState()
        self.last_seen = 0.0


class PadManager:
    """Owns up to four VX360Gamepad instances and keeps them in sync with phone packets."""

    def __init__(self, on_change: Callable[[], None]) -> None:
        self._on_change = on_change
        self._lock = threading.RLock()
        self._slots = [_VirtualPadSlot(i) for i in range(MAX_SLOTS)]
        self._error: str | None = None
        self._last_connect_attempt = 0.0
        self._stop = threading.Event()
        self._cleanup_thread = threading.Thread(
            target=self._cleanup_loop, name="BluHoi-PadCleanup", daemon=True
        )
        self._cleanup_thread.start()

    def snapshot(self) -> PadsSnapshot:
        with self._lock:
            slots = []
            for slot in self._slots:
                state = slot.state
                pressing = bool(
                    state.buttons
                    or state.lt > 12
                    or state.rt > 12
                    or abs(state.lx) > 3500
                    or abs(state.ly) > 3500
                    or abs(state.rx) > 3500
                    or abs(state.ry) > 3500
                )
                slots.append(
                    PadSlotSnapshot(
                        index=slot.index,
                        active=slot.pad is not None,
                        pressing=pressing if slot.pad is not None else False,
                        error=self._error,
                    )
                )
            return PadsSnapshot(tuple(slots), self._error)

    def update(self, slot_index: int, state: PadState) -> None:
        now = time.monotonic()
        with self._lock:
            slot = self._slots[slot_index]
            slot.last_seen = now
            if slot.pad is None:
                if not self._can_try_connect(now):
                    return
                self._last_connect_attempt = now
                try:
                    slot.pad = self._create_pad()
                except Exception as exc:
                    self._set_error(self._driver_error(exc))
                    return
                self._error = None
                slot.state = PadState()
                self._on_change_safe()
            if slot.state == state:
                return
            try:
                self._apply(slot.pad, slot.state, state)
            except Exception as exc:
                self._close_pad_locked(slot)
                self._set_error(f"Ошибка обновления виртуального геймпада: {exc}")
                return
            slot.state = state

    def disconnect_slot(self, slot_index: int) -> None:
        with self._lock:
            slot = self._slots[slot_index]
            had_pad = slot.pad is not None
            self._close_pad_locked(slot)
            if had_pad:
                self._on_change_safe()

    def disconnect_all(self) -> None:
        with self._lock:
            changed = False
            for slot in self._slots:
                if slot.pad is not None:
                    changed = True
                self._close_pad_locked(slot)
            if changed:
                self._on_change_safe()

    def stop(self) -> None:
        self._stop.set()
        self.disconnect_all()
        if self._cleanup_thread.is_alive():
            self._cleanup_thread.join(timeout=1.5)

    def _can_try_connect(self, now: float) -> bool:
        # Avoid hammering ViGEmBus for every 5 ms packet when the driver is missing.
        return now - self._last_connect_attempt >= 1.0

    def _create_pad(self):
        if VGAME_IMPORT_ERROR is not None or vg is None:
            raise RuntimeError(f"модуль vgamepad не загружен ({VGAME_IMPORT_ERROR})")
        return vg.VX360Gamepad()

    @staticmethod
    def _driver_error(exc: Exception) -> str:
        text = str(exc)
        if "ViGEm" in text or "vigem" in text or "0xE0000001" in text.upper():
            return (
                "Драйвер ViGEmBus не установлен или недоступен. Установите ViGEmBus "
                "и перезагрузите Windows."
            )
        return f"Не удалось создать виртуальный Xbox 360 геймпад: {text}"

    def _set_error(self, message: str) -> None:
        if self._error != message:
            self._error = message
            log.error(message)
            self._on_change_safe()

    def _on_change_safe(self) -> None:
        try:
            self._on_change()
        except Exception:
            log.exception("PadManager callback failed")

    @staticmethod
    def _xusb_button(mask: int):
        enum = getattr(vg, "XUSB_BUTTON", None)
        return enum(mask) if enum is not None else mask

    def _apply(self, pad, old: PadState, new: PadState) -> None:
        changed_buttons = old.buttons ^ new.buttons
        if changed_buttons:
            for bit, mask in enumerate(XINPUT_BUTTON_MASKS):
                flag = 1 << bit
                if not (changed_buttons & flag):
                    continue
                button = self._xusb_button(mask)
                if new.buttons & flag:
                    pad.press_button(button=button)
                else:
                    pad.release_button(button=button)

        if old.lx != new.lx or old.ly != new.ly:
            pad.left_joystick(
                x_value=clamp(new.lx, AXIS_MIN, AXIS_MAX),
                y_value=clamp(-new.ly, AXIS_MIN, AXIS_MAX),
            )
        if old.rx != new.rx or old.ry != new.ry:
            pad.right_joystick(
                x_value=clamp(new.rx, AXIS_MIN, AXIS_MAX),
                y_value=clamp(-new.ry, AXIS_MIN, AXIS_MAX),
            )
        if old.lt != new.lt:
            pad.left_trigger(value=clamp(new.lt, 0, 255))
        if old.rt != new.rt:
            pad.right_trigger(value=clamp(new.rt, 0, 255))
        pad.update()

    def _close_pad_locked(self, slot: _VirtualPadSlot) -> None:
        pad = slot.pad
        slot.pad = None
        slot.state = PadState()
        if pad is None:
            return
        try:
            pad.reset()
            pad.update()
        except Exception:
            log.debug("Could not reset virtual pad %s before removal", slot.index, exc_info=True)
        # CPython drops the last reference here; vgamepad's destructor unplugs the pad.
        del pad

    def _cleanup_loop(self) -> None:
        while not self._stop.wait(0.1):
            now = time.monotonic()
            with self._lock:
                expired = False
                for slot in self._slots:
                    if slot.pad is not None and now - slot.last_seen > PAD_TIMEOUT_SECONDS:
                        log.info("Slot %s timed out after %.1f s without packets", slot.index, PAD_TIMEOUT_SECONDS)
                        self._close_pad_locked(slot)
                        expired = True
                if expired:
                    self._on_change_safe()


class GamepadServer:
    """TCP server on 127.0.0.1:9999 speaking the 13-byte BluHoi gamepad protocol."""

    def __init__(self, pads: PadManager, on_clients: Callable[[int], None] | None = None) -> None:
        self._pads = pads
        self._on_clients = on_clients
        self._stop = threading.Event()
        self._server: socket.socket | None = None
        self._accept_thread: threading.Thread | None = None
        self._clients: set[socket.socket] = set()
        self._clients_lock = threading.Lock()

    @property
    def client_count(self) -> int:
        with self._clients_lock:
            return len(self._clients)

    def start(self) -> None:
        if self._server is not None:
            return
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            server.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            server.bind((HOST, GAMEPAD_PORT))
            server.listen(4)
            server.settimeout(0.5)
        except Exception:
            server.close()
            raise
        self._server = server
        self._stop.clear()
        self._accept_thread = threading.Thread(
            target=self._accept_loop, name="BluHoi-GamepadServer", daemon=True
        )
        self._accept_thread.start()
        log.info("Gamepad TCP server listening on %s:%s", HOST, GAMEPAD_PORT)

    def stop(self) -> None:
        self._stop.set()
        server = self._server
        self._server = None
        if server is not None:
            try:
                server.close()
            except OSError:
                pass
        with self._clients_lock:
            clients = list(self._clients)
            self._clients.clear()
        for conn in clients:
            try:
                conn.close()
            except OSError:
                pass
        thread = self._accept_thread
        self._accept_thread = None
        if thread is not None and thread.is_alive():
            thread.join(timeout=1.5)
        self._pads.disconnect_all()

    def _accept_loop(self) -> None:
        while not self._stop.is_set():
            server = self._server
            if server is None:
                break
            try:
                conn, _ = server.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            try:
                conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                conn.settimeout(0.5)
            except OSError:
                conn.close()
                continue
            with self._clients_lock:
                self._clients.add(conn)
                count = len(self._clients)
            log.info("Gamepad client connected (%d active)", count)
            self._notify_clients(count)
            threading.Thread(
                target=self._client_loop,
                args=(conn,),
                name="BluHoi-GamepadClient",
                daemon=True,
            ).start()

    def _notify_clients(self, count: int) -> None:
        if self._on_clients is None:
            return
        try:
            self._on_clients(count)
        except Exception:
            log.exception("Gamepad client callback failed")

    def _client_loop(self, conn: socket.socket) -> None:
        buffer = bytearray()
        try:
            while not self._stop.is_set():
                try:
                    data = conn.recv(4096)
                except socket.timeout:
                    continue
                except OSError:
                    break
                if not data:
                    break
                buffer.extend(data)
                while buffer:
                    head = buffer[0]
                    if head == PING_BYTE:
                        del buffer[0]
                        try:
                            conn.sendall(b"\xff")
                        except OSError:
                            return
                        continue
                    if len(buffer) < PACKET_SIZE:
                        break
                    if head == DISCONNECT_SLOT:
                        _, target, *_ = PACKET.unpack_from(buffer, 0)
                        del buffer[:PACKET_SIZE]
                        self._handle_disconnect(target & 0xFF)
                        continue
                    if 0 <= head < MAX_SLOTS:
                        slot_index, state = PadState.from_packet(memoryview(buffer)[:PACKET_SIZE])
                        del buffer[:PACKET_SIZE]
                        self._pads.update(slot_index, state)
                        continue
                    # Unknown leading byte: resynchronise on the next byte.
                    del buffer[0]
        except Exception:
            log.exception("Gamepad client loop failed")
        finally:
            try:
                conn.close()
            except OSError:
                pass
            with self._clients_lock:
                self._clients.discard(conn)
                count = len(self._clients)
            log.info("Gamepad client disconnected (%d active)", count)
            if count == 0:
                self._pads.disconnect_all()
            self._notify_clients(count)

    def _handle_disconnect(self, target: int) -> None:
        if target == 0xFF:
            self._pads.disconnect_all()
        elif 0 <= target < MAX_SLOTS:
            self._pads.disconnect_slot(target)
