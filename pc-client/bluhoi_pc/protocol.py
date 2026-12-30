"""Shared wire format and low-latency audio constants for BluHoi."""

from __future__ import annotations

import struct
from dataclasses import dataclass

HOST = "127.0.0.1"
GAMEPAD_PORT = 19999
AUDIO_PORT = 19998

# 13-byte gamepad packet: slot, buttons, LX, LY, RX, RY, LT, RT.
PACKET = struct.Struct("!BHhhhhBB")
PACKET_SIZE = PACKET.size

# 1-byte echo ping (never a valid slot id), 13-byte controller disconnect sentinel.
PING_BYTE = 0xFF
DISCONNECT_SLOT = 0xFE
PAD_TIMEOUT_SECONDS = 3.0

SLOT_A = 1 << 0
SLOT_B = 1 << 1
SLOT_X = 1 << 2
SLOT_Y = 1 << 3
SLOT_LB = 1 << 4
SLOT_RB = 1 << 5
SLOT_BACK = 1 << 6
SLOT_START = 1 << 7
SLOT_GUIDE = 1 << 8
SLOT_LS = 1 << 9
SLOT_RS = 1 << 10
SLOT_DPAD_UP = 1 << 11
SLOT_DPAD_DOWN = 1 << 12
SLOT_DPAD_LEFT = 1 << 13
SLOT_DPAD_RIGHT = 1 << 14

# Order matches protocol bits 0..14. Values are XInput / XUSB button masks.
XINPUT_BUTTON_MASKS = (
    0x1000,  # A
    0x2000,  # B
    0x4000,  # X
    0x8000,  # Y
    0x0100,  # LB
    0x0200,  # RB
    0x0020,  # Back
    0x0010,  # Start
    0x0400,  # Guide
    0x0040,  # Left stick
    0x0080,  # Right stick
    0x0001,  # D-Pad up
    0x0002,  # D-Pad down
    0x0004,  # D-Pad left
    0x0008,  # D-Pad right
)
XINPUT_DPAD_MASK = 0x0001 | 0x0002 | 0x0004 | 0x0008

# Audio: 48 kHz, signed 16-bit little-endian PCM, stereo, 5 ms per packet.
SAMPLE_RATE = 48000
CHANNELS = 2
BYTES_PER_SAMPLE = 2
BYTES_PER_FRAME = CHANNELS * BYTES_PER_SAMPLE
CHUNK_MS = 10
CHUNK_FRAMES = SAMPLE_RATE * CHUNK_MS // 1000
CHUNK_BYTES = CHUNK_FRAMES * BYTES_PER_FRAME
SILENCE_LIMIT_MS = 150
SILENCE_LIMIT_CHUNKS = SILENCE_LIMIT_MS // CHUNK_MS
ZERO_CHUNK = bytes(CHUNK_BYTES)
AUDIO_QUEUE_CHUNKS = 12

# Limits for values arriving from the phone.
AXIS_MIN = -32768
AXIS_MAX = 32767
TRIGGER_MIN = 0
TRIGGER_MAX = 255


def clamp(value: int, low: int, high: int) -> int:
    return low if value < low else high if value > high else value


@dataclass(frozen=True)
class PadState:
    """Normalized state carried by one 13-byte packet."""

    buttons: int = 0
    lx: int = 0
    ly: int = 0
    rx: int = 0
    ry: int = 0
    lt: int = 0
    rt: int = 0

    @classmethod
    def from_packet(cls, data: bytes | bytearray | memoryview) -> tuple[int, "PadState"]:
        slot, buttons, lx, ly, rx, ry, lt, rt = PACKET.unpack(data)
        return slot, cls(
            buttons=buttons & 0x7FFF,
            lx=clamp(lx, AXIS_MIN, AXIS_MAX),
            ly=clamp(ly, AXIS_MIN, AXIS_MAX),
            rx=clamp(rx, AXIS_MIN, AXIS_MAX),
            ry=clamp(ry, AXIS_MIN, AXIS_MAX),
            lt=clamp(lt, TRIGGER_MIN, TRIGGER_MAX),
            rt=clamp(rt, TRIGGER_MIN, TRIGGER_MAX),
        )

    def pack(self, slot: int) -> bytes:
        return PACKET.pack(
            slot & 0xFF,
            self.buttons & 0x7FFF,
            clamp(self.lx, AXIS_MIN, AXIS_MAX),
            clamp(self.ly, AXIS_MIN, AXIS_MAX),
            clamp(self.rx, AXIS_MIN, AXIS_MAX),
            clamp(self.ry, AXIS_MIN, AXIS_MAX),
            clamp(self.lt, TRIGGER_MIN, TRIGGER_MAX),
            clamp(self.rt, TRIGGER_MIN, TRIGGER_MAX),
        )

    def xinput_buttons(self) -> int:
        mask = 0
        for bit, xinput_mask in enumerate(XINPUT_BUTTON_MASKS):
            if self.buttons & (1 << bit):
                mask |= xinput_mask
        return mask


def disconnect_packet(slot: int) -> bytes:
    """13-byte sentinel asking the PC to remove one virtual pad (0xFF removes all)."""
    return PACKET.pack(DISCONNECT_SLOT, slot & 0xFF, 0, 0, 0, 0, 0, 0)


def ping_packet() -> bytes:
    return bytes((PING_BYTE,))
