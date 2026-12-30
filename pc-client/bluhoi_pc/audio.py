"""WASAPI low-latency audio capture and TCP streaming to the phone."""

from __future__ import annotations

import array
import logging
import queue
import socket
import threading
from dataclasses import dataclass
from typing import Callable

import sounddevice as sd

from .protocol import (
    AUDIO_PORT,
    AUDIO_QUEUE_CHUNKS,
    CHANNELS,
    CHUNK_BYTES,
    CHUNK_FRAMES,
    HOST,
    SAMPLE_RATE,
    SILENCE_LIMIT_CHUNKS,
    ZERO_CHUNK,
)

log = logging.getLogger("bluhoi.audio")
logger = log



@dataclass(frozen=True)
class AudioInput:
    index: int
    name: str
    hostapi: str
    channels: int

    @property
    def label(self) -> str:
        return f"{self.name} · {self.hostapi}"


def list_audio_inputs() -> list[AudioInput]:
    """Return WASAPI input devices first, with CABLE Output at the top when present."""
    try:
        devices = sd.query_devices()
        hostapis = sd.query_hostapis()
    except Exception:
        log.exception("Could not enumerate audio devices")
        return []
    result: list[AudioInput] = []
    for index, device in enumerate(devices):
        try:
            channels = int(device.get("max_input_channels", 0))
            if channels <= 0:
                continue
            hostapi_index = int(device.get("hostapi", 0))
            hostapi = str(hostapis[hostapi_index].get("name", "Audio"))
            name = str(device.get("name", f"Устройство {index}"))
        except (KeyError, IndexError, TypeError, ValueError):
            continue
        result.append(AudioInput(index=index, name=name, hostapi=hostapi, channels=channels))

    def sort_key(item: AudioInput) -> tuple[int, int, str, int]:
        host_low = item.hostapi.lower()
        name_low = item.name.lower()
        wasapi_rank = 0 if "wasapi" in host_low else 1
        cable_rank = 0 if "cable output" in name_low else 1
        return (cable_rank, wasapi_rank, name_low, item.index)

    result.sort(key=sort_key)
    return result


def find_default_input(inputs: list[AudioInput]) -> AudioInput | None:
    for item in inputs:
        if "cable output" in item.name.lower():
            return item
    return inputs[0] if inputs else None


class AudioServer:
    """TCP server on 127.0.0.1:19998 plus a bounded PCM queue."""

    def __init__(self, on_client_change: Callable[[bool], None] | None = None) -> None:
        self._on_client_change = on_client_change
        self._queue: queue.Queue[bytes] = queue.Queue(maxsize=AUDIO_QUEUE_CHUNKS)
        self._stop = threading.Event()
        self._server: socket.socket | None = None
        self._client: socket.socket | None = None
        self._client_lock = threading.Lock()
        self._accept_thread: threading.Thread | None = None
        self._sender_thread: threading.Thread | None = None
        self._silent_run = 0
        self._silence_paused = False
        self.sent_packets = 0
        self.sent_bytes = 0
        self.dropped_chunks = 0
        self.level = 0.0

    @property
    def client_connected(self) -> bool:
        with self._client_lock:
            return self._client is not None

    @property
    def silence_paused(self) -> bool:
        return self._silence_paused

    def start(self) -> None:
        if self._server is not None:
            return
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            server.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            server.bind((HOST, AUDIO_PORT))
            server.listen(2)
            server.settimeout(0.5)
        except Exception:
            server.close()
            raise
        self._server = server
        self._stop.clear()
        self._accept_thread = threading.Thread(
            target=self._accept_loop, name="BluHoi-AudioAccept", daemon=True
        )
        self._sender_thread = threading.Thread(
            target=self._sender_loop, name="BluHoi-AudioSend", daemon=True
        )
        self._accept_thread.start()
        self._sender_thread.start()
        log.info("Audio TCP server listening on %s:%s", HOST, AUDIO_PORT)

    def stop(self) -> None:
        self._stop.set()
        server = self._server
        self._server = None
        if server is not None:
            try:
                server.close()
            except OSError:
                pass
        with self._client_lock:
            client = self._client
            self._client = None
        if client is not None:
            try:
                client.close()
            except OSError:
                pass
        for thread in (self._accept_thread, self._sender_thread):
            if thread is not None and thread.is_alive():
                thread.join(timeout=1.5)
        self._accept_thread = None
        self._sender_thread = None

    def submit_chunk(self, pcm: bytes) -> None:
        """Called from the PortAudio callback. Never blocks the audio callback."""
        if len(pcm) != CHUNK_BYTES:
            return
        if pcm == ZERO_CHUNK:
            self._silent_run += 1
            self._silence_paused = self._silent_run > SILENCE_LIMIT_CHUNKS
        else:
            self._silent_run = 0
            self._silence_paused = False
        try:
            self._queue.put_nowait(pcm)
        except queue.Full:
            try:
                self._queue.get_nowait()
            except queue.Empty:
                pass
            self.dropped_chunks += 1
            try:
                self._queue.put_nowait(pcm)
            except queue.Full:
                pass

    def _notify_client(self, connected: bool) -> None:
        if self._on_client_change is None:
            return
        try:
            self._on_client_change(connected)
        except Exception:
            log.exception("Audio client callback failed")

    def _drain_queue(self) -> None:
        while True:
            try:
                self._queue.get_nowait()
            except queue.Empty:
                return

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
            except OSError:
                conn.close()
                continue
            with self._client_lock:
                old = self._client
                self._client = conn
            if old is not None:
                try:
                    old.close()
                except OSError:
                    pass
            self._drain_queue()
            self.sent_packets = 0
            self.sent_bytes = 0
            self.level = 0.0
            log.info("Audio client connected")
            self._notify_client(True)

    def _sender_loop(self) -> None:
        samples = array.array("h")
        while not self._stop.is_set():
            try:
                chunk = self._queue.get(timeout=0.1)
            except queue.Empty:
                self.level *= 0.75
                if self.level < 0.004:
                    self.level = 0.0
                continue
            with self._client_lock:
                conn = self._client
            if conn is None:
                continue
            try:
                conn.sendall(chunk)
            except OSError:
                self._drop_client(conn)
                continue
            self.sent_packets += 1
            self.sent_bytes += len(chunk)
            samples = array.array("h")
            samples.frombytes(chunk)
            if samples:
                peak = max(max(samples), -min(samples)) / 32768.0
                self.level = max(peak, self.level * 0.72)
            else:
                self.level = 0.0

    def _drop_client(self, conn: socket.socket) -> None:
        notify = False
        with self._client_lock:
            if self._client is conn:
                self._client = None
                notify = True
        try:
            conn.close()
        except OSError:
            pass
        if notify:
            self.level = 0.0
            log.info("Audio client disconnected")
            self._notify_client(False)


class AudioCapture:
    """PortAudio RawInputStream configured for 48 kHz / 16-bit / stereo."""

    def __init__(self, on_chunk: Callable[[bytes], None]) -> None:
        self._on_chunk = on_chunk
        self._stream: sd.RawInputStream | None = None
        self._device_index: int | None = None
        self._lock = threading.RLock()
        self._last_status_log = 0.0

    @property
    def device_index(self) -> int | None:
        with self._lock:
            return self._device_index

    def start(self, device_index: int) -> None:
        with self._lock:
            self._stop_locked()
            stream = sd.RawInputStream(
                samplerate=SAMPLE_RATE,
                blocksize=CHUNK_FRAMES,
                device=device_index,
                channels=CHANNELS,
                dtype="int16",
                latency="low",
                callback=self._callback,
            )
            try:
                stream.start()
            except Exception:
                stream.close()
                raise
            self._stream = stream
            self._device_index = device_index
            logger.info("Audio capture started on device %s", device_index)

    def stop(self) -> None:
        with self._lock:
            self._stop_locked()

    def _stop_locked(self) -> None:
        stream = self._stream
        self._stream = None
        self._device_index = None
        if stream is None:
            return
        try:
            stream.stop()
        except Exception:
            pass
        try:
            stream.close()
        except Exception:
            pass

    def _callback(self, indata, frames, time_info, status) -> None:
        if status:
            now = time_info.inputBufferAdcTime if time_info else 0.0
            if now - self._last_status_log > 1.0:
                self._last_status_log = now
                logger.warning("PortAudio input status: %s", status)
        try:
            chunk = bytes(indata)
        except Exception:
            return
        self._on_chunk(chunk)
