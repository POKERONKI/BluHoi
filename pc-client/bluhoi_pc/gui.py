"""Material 3 Dark / Pixel GUI for the BluHoi PC client.

Layout
------
* Header: BluHoi badge, overall connection status, collapse-to-tray button.
* «Виртуальные геймпады»: 2×2 grid of four organic cards (slots 1–4) that
  pulse while the controller is being pressed.
* «ADB-мост»: mode switch (USB only / USB + Wi-Fi), TCP badges and the
  collapsible Wi-Fi pairing panel (adb pair / adb connect).
* «Аудиопоток (48 кГц)»: WASAPI capture device, VU meter with peak hold,
  quick button to Windows sound settings (mmsys.cpl).
* Footer: «Сворачивать в трей при закрытии» checkbox.
"""

from __future__ import annotations

import logging
import math
import os
import sys
import queue
import subprocess
import threading
import time
from typing import Any, Callable

import customtkinter as ctk
import tkinter as tk

from .adb_bridge import AdbStatus
from .app import BluHoiApp

log = logging.getLogger("bluhoi.gui")

# Material 3 Dark / Pixel palette.
BG = "#141218"
CARD = "#1D1B20"
CARD_ALT = "#2B2930"
CARD_ACTIVE = "#352D4A"
CARD_PULSE = "#4C3E7A"
STROKE = "#39344F"
TEXT = "#ECE6F0"
MUTED = "#CAC4D0"
DIM = "#8D8796"
ACCENT = "#D0BCFF"
ACCENT_HOVER = "#E5D7FF"
ON_ACCENT = "#381E72"
GOOD = "#9BE7A8"
WARN = "#F2CE86"
BAD = "#FFB4AB"
TRACK = "#3A3546"

FONT = "Segoe UI"

MODE_LABELS = {
    "usb": "Только USB",
    "all": "USB + Wi-Fi",
    "wifi": "Wi-Fi",
}
LABEL_MODES = {label: key for key, label in MODE_LABELS.items()}


def _font(size: int, weight: str = "normal") -> tuple[str, int, str]:
    return (FONT, size, weight)


def _mix(color_a: str, color_b: str, t: float) -> str:
    """Linear blend of two #RRGGBB colors (t = 0 → a, 1 → b)."""
    t = 0.0 if t < 0.0 else 1.0 if t > 1.0 else t
    a = tuple(int(color_a[i : i + 2], 16) for i in (1, 3, 5))
    b = tuple(int(color_b[i : i + 2], 16) for i in (1, 3, 5))
    return "#%02X%02X%02X" % tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


class VuMeter:
    """Segmented horizontal level meter with a peak-hold marker."""

    SEGMENTS = 28

    def __init__(self, parent, height: int = 26) -> None:
        self.canvas = tk.Canvas(
            parent, height=height, bg=CARD, highlightthickness=0, bd=0
        )
        self.canvas.bind("<Configure>", lambda _event: self._redraw())
        self._level = 0.0
        self._peak = 0.0
        self._peak_hold_until = 0.0

    def update(self, level: float) -> None:
        now = time.monotonic()
        level = 0.0 if level != level else max(0.0, min(1.0, level))
        if level >= self._peak:
            self._peak = level
            self._peak_hold_until = now + 0.7
        elif now > self._peak_hold_until:
            self._peak = max(level, self._peak - 0.03)
        self._level = level
        self._redraw()

    @property
    def peak(self) -> float:
        return self._peak

    def _redraw(self) -> None:
        width = self.canvas.winfo_width()
        height = self.canvas.winfo_height()
        if width <= 4 or height <= 4:
            return
        self.canvas.delete("all")
        count = self.SEGMENTS
        gap = 3
        seg_w = (width - gap * (count - 1)) / count
        for index in range(count):
            fraction = (index + 1) / count
            x0 = index * (seg_w + gap)
            if fraction <= self._level:
                if fraction > 0.86:
                    color = BAD
                elif fraction > 0.66:
                    color = WARN
                else:
                    color = ACCENT
            else:
                color = TRACK
            self.canvas.create_rectangle(
                x0, 3, x0 + seg_w, height - 3, fill=color, outline=""
            )
        if self._peak > 0.01:
            px = min(width - 2, max(2, self._peak * width))
            self.canvas.create_rectangle(px - 1.5, 0, px + 1.5, height, fill=TEXT, outline="")


class BluHoiWindow:
    def __init__(
        self,
        app: BluHoiApp,
        events: "queue.Queue[dict[str, Any]]",
        on_quit: Callable[[], None],
    ) -> None:
        self.app = app
        self.events = events
        self._on_quit = on_quit
        self._closing = False
        self._dirty = True
        self._cache: dict[str, Any] = {}
        self._combo_labels: list[str] = []
        self._combo_updating = False
        self._mode_syncing = False
        self._connect_pending_until = 0.0
        self._wifi_open = False
        self._pairing = False
        self._tray = None
        self._tray_available = False
        self._tray_mode_shown: str = ""
        self._shown_level = -1.0
        self._shown_peak = -1.0

        ctk.set_appearance_mode("dark")
        ctk.set_default_color_theme("blue")
        self.root = ctk.CTk()
        self.root.title("BluHoi")
        base_dir = getattr(sys, "_MEIPASS", os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
        ico_path = os.path.join(base_dir, "bluhoi_pc", "icon.ico")
        if os.path.exists(ico_path):
            self.root.iconbitmap(ico_path)
        self.root.geometry("700x920")
        self.root.minsize(680, 860)
        self.root.configure(fg_color=BG)
        self.root.protocol("WM_DELETE_WINDOW", self.on_window_close)

        self._build_layout()
        self._start_tray()
        self._refresh()
        self.root.after(100, self._pump)

    # ------------------------------------------------------------------ layout
    def _build_layout(self) -> None:
        header = ctk.CTkFrame(self.root, fg_color="transparent")
        header.pack(fill="x", padx=22, pady=(14, 8))

        badge = ctk.CTkFrame(header, width=42, height=42, corner_radius=21, fg_color=ACCENT)
        badge.pack(side="left")
        badge.pack_propagate(False)
        ctk.CTkLabel(
            badge, text="B", font=_font(21, "bold"), text_color=ON_ACCENT
        ).pack(expand=True)

        titles = ctk.CTkFrame(header, fg_color="transparent")
        titles.pack(side="left", padx=(12, 0))
        ctk.CTkLabel(
            titles, text="BluHoi", font=_font(22, "bold"), text_color=TEXT
        ).pack(anchor="w")
        ctk.CTkLabel(
            titles,
            text="Android → Windows · USB / Wi-Fi ADB-хаб",
            font=_font(11),
            text_color=DIM,
        ).pack(anchor="w")

        self.collapse_button = ctk.CTkButton(
            header,
            text="—",
            command=self.hide_to_tray,
            width=34,
            height=34,
            corner_radius=17,
            fg_color=CARD_ALT,
            hover_color=STROKE,
            text_color=MUTED,
            font=_font(15, "bold"),
        )
        self.collapse_button.pack(side="right", padx=(8, 0))

        status_box = ctk.CTkFrame(header, fg_color="transparent")
        status_box.pack(side="right")
        self.header_dot = ctk.CTkLabel(
            status_box, text="●", font=_font(13, "bold"), text_color=MUTED
        )
        self.header_dot.pack(side="left", padx=(0, 5))
        self.header_status = ctk.CTkLabel(
            status_box, text="Запуск…", font=_font(12, "bold"), text_color=MUTED
        )
        self.header_status.pack(side="left")

        self.content = ctk.CTkScrollableFrame(
            self.root,
            fg_color="transparent",
            corner_radius=0,
            scrollbar_button_color=TRACK,
            scrollbar_button_hover_color=STROKE,
        )
        self.content.pack(fill="both", expand=True, padx=12, pady=(0, 0))
        content = ctk.CTkFrame(self.content, fg_color="transparent")
        content.pack(fill="both", expand=True, padx=10, pady=(0, 4))

        self._build_pads_card(content)
        self._build_adb_card(content)
        self._build_audio_card(content)
        self._build_footer()

    def _card(self, parent) -> ctk.CTkFrame:
        return ctk.CTkFrame(parent, corner_radius=20, fg_color=CARD, border_width=0)

    # ------------------------------------------------------------ gamepads 2×2
    def _build_pads_card(self, parent) -> None:
        card = self._card(parent)
        card.pack(fill="x", pady=(0, 10))
        inner = ctk.CTkFrame(card, fg_color="transparent")
        inner.pack(fill="x", padx=16, pady=14)

        row = ctk.CTkFrame(inner, fg_color="transparent")
        row.pack(fill="x", pady=(0, 8))
        ctk.CTkLabel(
            row, text="Виртуальные геймпады", font=_font(15, "bold"), text_color=TEXT
        ).pack(side="left")
        self.pads_summary = ctk.CTkLabel(
            row, text="0 / 4", font=_font(11, "bold"), text_color=MUTED
        )
        self.pads_summary.pack(side="right")

        grid = ctk.CTkFrame(inner, fg_color="transparent")
        grid.pack(fill="x")
        grid.grid_columnconfigure(0, weight=1, uniform="pad")
        grid.grid_columnconfigure(1, weight=1, uniform="pad")

        self.pad_rows: list[dict[str, Any]] = []
        for index in range(4):
            column, row_index = index % 2, index // 2
            pad_card = ctk.CTkFrame(
                grid, fg_color=CARD_ALT, corner_radius=20, height=72
            )
            pad_card.grid(
                row=row_index, column=column, sticky="nsew", padx=4, pady=4
            )
            pad_card.grid_propagate(False)

            top = ctk.CTkFrame(pad_card, fg_color="transparent")
            top.pack(fill="x", padx=12, pady=(9, 0))
            dot = ctk.CTkLabel(
                top,
                text=str(index + 1),
                width=22,
                height=22,
                corner_radius=11,
                fg_color=TRACK,
                text_color=MUTED,
                font=_font(10, "bold"),
            )
            dot.pack(side="left")
            dot.pack_propagate(False)
            state = ctk.CTkLabel(top, text="свободен", font=_font(10, "bold"), text_color=DIM)
            state.pack(side="right")

            name = ctk.CTkLabel(
                pad_card,
                text="Слот свободен",
                font=_font(12, "bold"),
                text_color=DIM,
                anchor="w",
            )
            name.pack(fill="x", padx=12, pady=(4, 0))

            detail = ctk.CTkLabel(
                pad_card,
                text="Xbox 360 · ViGEmBus",
                font=_font(10),
                text_color=DIM,
                anchor="w",
            )
            detail.pack(fill="x", padx=12)

            self.pad_rows.append(
                {
                    "frame": pad_card,
                    "dot": dot,
                    "name": name,
                    "state": state,
                    "detail": detail,
                }
            )

        self.pads_error = ctk.CTkLabel(
            inner,
            text="",
            font=_font(11),
            text_color=BAD,
            justify="left",
            anchor="w",
            wraplength=600,
        )

    # ------------------------------------------------------------------- ADB
    def _build_adb_card(self, parent) -> None:
        card = self._card(parent)
        card.pack(fill="x", pady=(0, 10))
        inner = ctk.CTkFrame(card, fg_color="transparent")
        inner.pack(fill="x", padx=16, pady=14)

        row = ctk.CTkFrame(inner, fg_color="transparent")
        row.pack(fill="x")
        ctk.CTkLabel(
            row, text="ADB-мост", font=_font(15, "bold"), text_color=TEXT
        ).pack(side="left")
        self.adb_badge = ctk.CTkLabel(
            row,
            text="проверка",
            font=_font(11, "bold"),
            text_color=MUTED,
            fg_color=CARD_ALT,
            corner_radius=10,
            padx=10,
            pady=3,
        )
        self.adb_badge.pack(side="right")

        self.adb_detail = ctk.CTkLabel(
            inner,
            text="Проверка ADB…",
            font=_font(12),
            text_color=MUTED,
            justify="left",
            anchor="w",
            wraplength=600,
        )
        self.adb_detail.pack(fill="x", pady=(6, 2))

        self.adb_path = ctk.CTkLabel(
            inner,
            text="ADB: поиск…",
            font=_font(10),
            text_color=DIM,
            justify="left",
            anchor="w",
            wraplength=600,
        )
        self.adb_path.pack(fill="x")

        chips = ctk.CTkFrame(inner, fg_color="transparent")
        chips.pack(fill="x", pady=(8, 0))
        self.port_badges: list[ctk.CTkLabel] = []
        for text in ("TCP 19999 · геймпады", "TCP 19998 · звук"):
            label = ctk.CTkLabel(
                chips,
                text=text,
                font=_font(10, "bold"),
                text_color=ACCENT,
                fg_color=CARD_ALT,
                corner_radius=10,
                padx=10,
                pady=3,
            )
            label.pack(side="left", padx=(0, 6))
            self.port_badges.append(label)

        mode_row = ctk.CTkFrame(inner, fg_color="transparent")
        mode_row.pack(fill="x", pady=(10, 0))
        ctk.CTkLabel(
            mode_row, text="Режим подключения", font=_font(11), text_color=DIM
        ).pack(side="left")
        self.mode_switch = ctk.CTkSegmentedButton(
            mode_row,
            values=["Только USB", "USB + Wi-Fi"],
            command=self._on_mode_change,
            height=28,
            corner_radius=14,
            fg_color=CARD_ALT,
            selected_color=ACCENT,
            selected_hover_color=ACCENT_HOVER,
            unselected_color=CARD_ALT,
            unselected_hover_color=STROKE,
            text_color=ON_ACCENT,
            font=_font(11, "bold"),
        )
        self.mode_switch.set("Только USB")
        self.mode_switch.pack(side="right")

        self.wifi_button = ctk.CTkButton(
            inner,
            text="Настройка Wi-Fi ADB",
            command=self._toggle_wifi_panel,
            height=30,
            corner_radius=15,
            fg_color=CARD_ALT,
            hover_color=STROKE,
            text_color=ACCENT,
            font=_font(12, "bold"),
        )
        self.wifi_button.pack(fill="x", pady=(8, 0))

        self.wifi_panel = ctk.CTkFrame(inner, fg_color=CARD_ALT, corner_radius=18)
        wifi = self.wifi_panel

        ctk.CTkLabel(
            wifi,
            text="Сопряжение по Wi-Fi (Android 11+)",
            font=_font(12, "bold"),
            text_color=TEXT,
            anchor="w",
        ).pack(fill="x", padx=12, pady=(10, 6))

        pair_row = ctk.CTkFrame(wifi, fg_color="transparent")
        pair_row.pack(fill="x", padx=12, pady=(0, 4))
        self.wifi_pair_addr = ctk.CTkEntry(
            pair_row,
            placeholder_text="IP:Порт сопряжения · 192.168.1.50:37821",
            font=_font(12),
            height=32,
            corner_radius=12,
            fg_color=CARD,
            border_width=0,
            text_color=TEXT,
        )
        self.wifi_pair_addr.pack(side="left", fill="x", expand=True, padx=(0, 6))
        self.wifi_pair_code = ctk.CTkEntry(
            pair_row,
            placeholder_text="6-значный код",
            font=_font(12),
            height=32,
            width=110,
            corner_radius=12,
            fg_color=CARD,
            border_width=0,
            text_color=TEXT,
        )
        self.wifi_pair_code.pack(side="left", padx=(0, 6))

        self.wifi_pair_button = ctk.CTkButton(
            pair_row,
            text="Связать (adb pair)",
            command=self._click_pair,
            height=32,
            width=130,
            corner_radius=16,
            fg_color=ACCENT,
            hover_color=ACCENT_HOVER,
            text_color=ON_ACCENT,
            font=_font(11, "bold"),
        )
        self.wifi_pair_button.pack(side="left")

        self.wifi_pair_result = ctk.CTkLabel(
            wifi,
            text="",
            font=_font(10),
            text_color=MUTED,
            justify="left",
            anchor="w",
            wraplength=540,
        )
        self.wifi_pair_result.pack(fill="x", padx=12)

        connect_row = ctk.CTkFrame(wifi, fg_color="transparent")
        connect_row.pack(fill="x", padx=12, pady=(8, 0))
        self.wifi_connect_addr = ctk.CTkEntry(
            connect_row,
            placeholder_text="IP:Порт подключения · 192.168.1.50:5555",
            font=_font(12),
            height=32,
            corner_radius=12,
            fg_color=CARD,
            border_width=0,
            text_color=TEXT,
        )
        self.wifi_connect_addr.pack(side="left", fill="x", expand=True, padx=(0, 6))
        self.wifi_connect_button = ctk.CTkButton(
            connect_row,
            text="Подключить по Wi-Fi",
            command=self._click_connect_wifi,
            height=32,
            width=150,
            corner_radius=16,
            fg_color="#2E6BE6",
            hover_color="#4C82F0",
            text_color=TEXT,
            font=_font(11, "bold"),
        )
        self.wifi_connect_button.pack(side="left")

        self.wifi_connect_result = ctk.CTkLabel(
            wifi,
            text="",
            font=_font(10),
            text_color=MUTED,
            justify="left",
            anchor="w",
            wraplength=540,
        )
        self.wifi_connect_result.pack(fill="x", padx=12, pady=(0, 8))

        self.connect_button = ctk.CTkButton(
            inner,
            text="Подключить USB",
            command=self._click_connect,
            height=34,
            corner_radius=17,
            fg_color=ACCENT,
            hover_color=ACCENT_HOVER,
            text_color=ON_ACCENT,
            font=_font(13, "bold"),
        )
        self.connect_button.pack(fill="x", pady=(9, 0))

    # ------------------------------------------------------------------ audio
    def _build_audio_card(self, parent) -> None:
        card = self._card(parent)
        card.pack(fill="x", pady=(0, 10))
        inner = ctk.CTkFrame(card, fg_color="transparent")
        inner.pack(fill="x", padx=16, pady=14)

        row = ctk.CTkFrame(inner, fg_color="transparent")
        row.pack(fill="x")
        ctk.CTkLabel(
            row, text="Аудиопоток (48 кГц)", font=_font(15, "bold"), text_color=TEXT
        ).pack(side="left")
        self._capture_var = ctk.BooleanVar(value=self.app.capture_enabled)
        self.capture_switch = ctk.CTkSwitch(
            row,
            text="Захват",
            variable=self._capture_var,
            command=self._toggle_capture,
            font=_font(11),
            text_color=MUTED,
            progress_color=ACCENT,
            button_color=ACCENT,
            button_hover_color=ACCENT_HOVER,
            fg_color=TRACK,
            width=92,
        )
        self.capture_switch.pack(side="right")

        ctk.CTkLabel(
            inner,
            text="Устройство записи · выберите CABLE Output (VB-Audio Virtual Cable)",
            font=_font(10),
            text_color=DIM,
            anchor="w",
        ).pack(fill="x", pady=(7, 3))

        device_row = ctk.CTkFrame(inner, fg_color="transparent")
        device_row.pack(fill="x", pady=(0, 8))
        self.audio_combo = ctk.CTkComboBox(
            device_row,
            values=["Поиск устройств…"],
            command=self._select_device,
            state="readonly",
            height=34,
            corner_radius=13,
            fg_color=CARD_ALT,
            border_width=0,
            button_color=TRACK,
            button_hover_color="#4B4560",
            dropdown_fg_color=CARD_ALT,
            dropdown_hover_color=CARD_ACTIVE,
            dropdown_text_color=TEXT,
            text_color=TEXT,
            font=_font(12),
            dropdown_font=_font(12),
        )
        self.audio_combo.pack(side="left", fill="x", expand=True, padx=(0, 8))
        self.sound_settings_button = ctk.CTkButton(
            device_row,
            text="mmsys.cpl",
            command=self._open_sound_settings,
            height=34,
            width=104,
            corner_radius=17,
            fg_color=CARD_ALT,
            hover_color=STROKE,
            text_color=ACCENT,
            font=_font(11, "bold"),
        )
        self.sound_settings_button.pack(side="right")

        meter_row = ctk.CTkFrame(inner, fg_color="transparent")
        meter_row.pack(fill="x", pady=(0, 4))
        self.audio_meter = VuMeter(meter_row, height=26)
        self.audio_meter.canvas.pack(side="left", fill="x", expand=True, padx=(0, 10))
        level_box = ctk.CTkFrame(meter_row, fg_color="transparent")
        level_box.pack(side="right")
        self.audio_percent = ctk.CTkLabel(
            level_box, text="0%", width=44, font=_font(12, "bold"), text_color=TEXT
        )
        self.audio_percent.pack(anchor="e")
        self.audio_peak = ctk.CTkLabel(
            level_box, text="пик 0%", width=44, font=_font(9), text_color=DIM
        )
        self.audio_peak.pack(anchor="e")

        self.audio_status = ctk.CTkLabel(
            inner,
            text="Ожидание подключения Android",
            font=_font(12, "bold"),
            text_color=MUTED,
            anchor="w",
        )
        self.audio_status.pack(fill="x", pady=(6, 0))

        self.audio_stats = ctk.CTkLabel(
            inner,
            text="48 кГц · 16 бит · стерео · пакеты по 10 мс",
            font=_font(10),
            text_color=DIM,
            justify="left",
            anchor="w",
            wraplength=600,
        )
        self.audio_stats.pack(fill="x", pady=(2, 0))

    def _build_footer(self) -> None:
        footer = ctk.CTkFrame(self.root, fg_color="transparent")
        footer.pack(fill="x", padx=22, pady=(0, 12))

        self._tray_on_close_var = ctk.BooleanVar(value=self.app.minimize_to_tray)
        self.tray_on_close = ctk.CTkCheckBox(
            footer,
            text="Сворачивать в трей при закрытии",
            variable=self._tray_on_close_var,
            command=self._toggle_minimize_to_tray,
            font=_font(11),
            text_color=MUTED,
            fg_color=ACCENT,
            hover_color=ACCENT_HOVER,
            checkmark_color=ON_ACCENT,
            border_color=STROKE,
            border_width=1,
            checkbox_width=18,
            checkbox_height=18,
            corner_radius=6,
        )
        self.tray_on_close.pack(side="left")
        ctk.CTkButton(
            footer,
            text="В трей",
            command=self.hide_to_tray,
            width=84,
            height=27,
            corner_radius=13,
            fg_color=CARD_ALT,
            hover_color=STROKE,
            text_color=MUTED,
            font=_font(11, "bold"),
        ).pack(side="right")

    # ------------------------------------------------------------------ tray
    def _tray_mode_text(self, _item=None) -> str:
        return f"Режим: {MODE_LABELS.get(self.app.adb.mode, 'Только USB')}"

    def _start_tray(self) -> None:
        try:
            import pystray
            from PIL import Image, ImageDraw
        except Exception:
            log.warning("pystray/Pillow unavailable; window close will exit", exc_info=True)
            return

        try:
            image = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
            draw = ImageDraw.Draw(image)

            for petal in range(8):
                angle = petal * math.pi / 4
                cx = 32 + math.cos(angle) * 14
                cy = 32 + math.sin(angle) * 14
                draw.ellipse((cx - 12, cy - 12, cx + 12, cy + 12), fill=(208, 188, 255, 255))
            draw.ellipse((21, 21, 43, 43), fill=(103, 80, 164, 255))
            draw.ellipse((27, 27, 37, 37), fill=(234, 221, 255, 255))

            menu = pystray.Menu(
                pystray.MenuItem(
                    "Открыть BluHoi",
                    lambda icon, item: self.events.put({"kind": "show"}),
                    default=True,
                ),
                pystray.MenuItem(
                    self._tray_mode_text,
                    lambda icon, item: self.events.put({"kind": "tray_toggle_mode"}),
                ),
                pystray.MenuItem(
                    "Подключить USB",
                    lambda icon, item: self.events.put({"kind": "connect"}),
                ),
                pystray.Menu.SEPARATOR,
                pystray.MenuItem(
                    "Выход",
                    lambda icon, item: self.events.put({"kind": "quit"}),
                ),
            )
            self._tray = pystray.Icon("BluHoi", image, "BluHoi — USB-хаб", menu)
            self._tray_available = True
            self._tray_mode_shown = self.app.adb.mode
            threading.Thread(target=self._run_tray, name="BluHoi-Tray", daemon=True).start()
        except Exception:
            log.warning("Could not create tray icon", exc_info=True)
            self._tray = None
            self._tray_available = False

    def _run_tray(self) -> None:
        try:
            if self._tray is not None:
                self._tray.run()
        except Exception:
            log.warning("Tray icon loop stopped", exc_info=True)
            self._tray_available = False

    def _refresh_tray_menu(self) -> None:
        if not self._tray_available or self._tray is None:
            return
        if self._tray_mode_shown == self.app.adb.mode:
            return
        self._tray_mode_shown = self.app.adb.mode
        try:
            self._tray.update_menu()
        except Exception:
            log.debug("Tray menu update failed", exc_info=True)

    def on_window_close(self) -> None:
        """WM_DELETE_WINDOW: honour «Сворачивать в трей при закрытии»."""
        if self._tray_available and self.app.minimize_to_tray:
            self.root.withdraw()
        else:
            self.request_quit()

    def hide_to_tray(self) -> None:
        if self._tray_available:
            self.root.withdraw()
        else:
            self.request_quit()

    def show_window(self) -> None:
        if self._closing:
            return
        try:
            self.root.deiconify()
            self.root.lift()
            self.root.focus_force()
        except Exception:
            log.exception("Could not restore window")

    def request_quit(self) -> None:
        if self._closing:
            return
        self._closing = True
        tray = self._tray
        self._tray = None
        if tray is not None:
            try:
                tray.stop()
            except Exception:
                log.debug("Tray stop failed", exc_info=True)
        try:
            self._on_quit()
        finally:
            try:
                self.root.quit()
                self.root.destroy()
            except Exception:
                pass

    # ------------------------------------------------------------------ actions
    def _click_connect(self) -> None:
        self._connect_pending_until = time.monotonic() + 1.6
        self._dirty = True
        self.app.connect_usb()
        self._refresh()

    def _toggle_capture(self) -> None:
        self.app.set_capture_enabled(bool(self._capture_var.get()))
        self._dirty = True
        self._refresh()

    def _toggle_minimize_to_tray(self) -> None:
        self.app.set_minimize_to_tray(bool(self._tray_on_close_var.get()))

    def _select_device(self, label: str) -> None:
        if self._combo_updating:
            return
        for item in self.app.inputs:
            if item.label == label:
                self.app.select_input(item.index)
                self._dirty = True
                self._refresh()
                return

    def _open_sound_settings(self) -> None:
        """Open the classic Windows Sound control panel applet (mmsys.cpl)."""
        try:
            if os.name == "nt":
                subprocess.Popen(
                    ["control.exe", "mmsys.cpl"],
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                )
            else:
                os.startfile("mmsys.cpl")  # type: ignore[attr-defined]
        except Exception:
            log.warning("Could not open mmsys.cpl", exc_info=True)

    # ------------------------------------------------------------ ADB mode / Wi-Fi
    def _on_mode_change(self, value: str) -> None:
        if self._mode_syncing:
            return
        mode = LABEL_MODES.get(value)
        if not mode or mode == self.app.adb.mode:
            return
        self.app.set_adb_mode(mode)
        self._dirty = True
        self._refresh()

    def _toggle_wifi_panel(self) -> None:
        self._wifi_open = not self._wifi_open
        if self._wifi_open:
            self.wifi_panel.pack(fill="x", pady=(8, 0))
            self.wifi_button.configure(text="Скрыть Wi-Fi сопряжение")
        else:
            self.wifi_panel.pack_forget()
            self.wifi_button.configure(text="Настройка Wi-Fi ADB")

    def _click_pair(self) -> None:
        if self._pairing:
            return
        ip_port = self.wifi_pair_addr.get().strip()
        code = self.wifi_pair_code.get().strip()
        if not ip_port or not code:
            self._show_pair_result(False, "Заполните IP:Порт сопряжения и 6-значный код.")
            return
        self._pairing = True
        self.wifi_pair_button.configure(state="disabled", text="Сопряжение…")
        threading.Thread(
            target=self._pair_worker,
            args=(ip_port, code),
            name="BluHoi-Pair",
            daemon=True,
        ).start()

    def _pair_worker(self, ip_port: str, code: str) -> None:
        ok, message = self.app.pair_wifi_adb(ip_port, code)
        try:
            self.events.put_nowait(
                {"kind": "wifi_result", "action": "pair", "ok": ok, "message": message}
            )
        except queue.Full:
            pass

    def _click_connect_wifi(self) -> None:
        ip_port = self.wifi_connect_addr.get().strip()
        if not ip_port:
            self._show_connect_result(False, "Укажите IP:Порт подключения, например 192.168.1.50:5555.")
            return
        self.wifi_connect_button.configure(state="disabled", text="Подключение…")
        threading.Thread(
            target=self._connect_worker,
            args=(ip_port,),
            name="BluHoi-WifiConnect",
            daemon=True,
        ).start()

    def _connect_worker(self, ip_port: str) -> None:
        ok, message = self.app.connect_wifi_adb(ip_port)
        try:
            self.events.put_nowait(
                {"kind": "wifi_result", "action": "connect", "ok": ok, "message": message}
            )
        except queue.Full:
            pass

    def _show_pair_result(self, ok: bool, message: str) -> None:
        self.wifi_pair_result.configure(text=message, text_color=GOOD if ok else BAD)

    def _show_connect_result(self, ok: bool, message: str) -> None:
        self.wifi_connect_result.configure(text=message, text_color=GOOD if ok else BAD)

    # ------------------------------------------------------------------ refresh
    def _set(self, key: str, widget, **kwargs: Any) -> None:
        signature = tuple(sorted(kwargs.items()))
        if self._cache.get(key) == signature:
            return
        self._cache[key] = signature
        widget.configure(**kwargs)

    def _pump(self) -> None:
        if self._closing:
            return
        try:
            while True:
                try:
                    event = self.events.get_nowait()
                except queue.Empty:
                    break
                kind = event.get("kind")
                if kind == "quit":
                    self.request_quit()
                    return
                if kind == "show":
                    self.show_window()
                elif kind == "connect":
                    self._click_connect()
                elif kind == "tray_toggle_mode":
                    new_mode = "all" if self.app.adb.mode == "usb" else "usb"
                    self.app.set_adb_mode(new_mode)
                    self._dirty = True
                elif kind == "wifi_result":
                    action = event.get("action")
                    ok = bool(event.get("ok"))
                    message = str(event.get("message") or "")
                    if action == "pair":
                        self._pairing = False
                        self.wifi_pair_button.configure(state="normal", text="Связать (adb pair)")
                        self._show_pair_result(ok, message)
                    else:
                        self.wifi_connect_button.configure(state="normal", text="Подключить по Wi-Fi")
                        self._show_connect_result(ok, message)
                    self._dirty = True
                elif kind == "adb":
                    self._connect_pending_until = 0.0
                    self._dirty = True
                elif kind == "adb_mode":
                    self._dirty = True
                else:
                    self._dirty = True
        except Exception:
            log.exception("Event pump failed")
        try:
            self._refresh()
        except Exception:
            log.exception("GUI refresh failed")
        if not self._closing:
            self.root.after(100, self._pump)

    def _refresh(self) -> None:
        snap = self.app.snapshot()
        self._refresh_adb(snap["adb"], snap["gamepad_clients"])
        self._refresh_pads(snap["pads"], snap["gamepad_clients"])
        self._refresh_audio(snap)
        self._dirty = False

    def _refresh_adb(self, status: AdbStatus, gamepad_clients: int) -> None:
        badge_map = {
            "starting": ("проверка", MUTED),
            "no_adb": ("ADB не найден", BAD),
            "no_device": ("нет телефона", WARN),
            "unauthorized": ("разрешите ADB", WARN),
            "offline": ("offline", WARN),
            "online": ("подключено", GOOD),
            "error": ("ошибка ADB", BAD),
        }
        badge_text, badge_color = badge_map.get(status.state, ("неизвестно", MUTED))
        self._set("adb_badge_text", self.adb_badge, text=badge_text, text_color=badge_color)
        self._set("adb_detail", self.adb_detail, text=status.message, text_color=TEXT if status.state == "online" else MUTED)
        adb_text = f"ADB: {status.adb_path}" if status.adb_path else "ADB: не найден в PATH и Android SDK"
        self._set("adb_path", self.adb_path, text=adb_text)

        online = status.state == "online"
        port_color = GOOD if online else MUTED
        for index, badge in enumerate(self.port_badges):
            self._set(f"port_badge_{index}", badge, text_color=port_color)

        # Синхронизация переключателя режима с реальным состоянием моста
        label = MODE_LABELS.get(self.app.adb.mode, "Только USB")
        if self.mode_switch.get() != label:
            self._mode_syncing = True
            try:
                self.mode_switch.set(label)
            finally:
                self._mode_syncing = False
        self._refresh_tray_menu()

        if time.monotonic() < self._connect_pending_until:
            button_text = "Проверка…"
        elif status.state == "online":
            button_text = "Переподключить USB" if status.transport != "wifi" else "Переподключить"
        else:
            button_text = "Подключить USB"
        self._set("connect_text", self.connect_button, text=button_text)

        if status.state == "online" and gamepad_clients > 0:
            header_text, header_color = "ADB · геймпады на связи", GOOD
        elif status.state == "online":
            header_text, header_color = "ADB готов · ждём BluHoi", ACCENT
        elif status.state in ("no_device", "unauthorized", "offline", "starting"):
            header_text, header_color = "Ожидание подключения", WARN
        else:
            header_text, header_color = "Требуется внимание", BAD
        self._set("header_dot", self.header_dot, text_color=header_color)
        self._set("header_status", self.header_status, text=header_text, text_color=header_color)

    def _refresh_pads(self, pads, clients: int) -> None:
        active = sum(1 for slot in pads.slots if slot.active)
        summary = f"{active} / 4"
        if clients > 0:
            summary += " · Android на связи"
        self._set("pads_summary", self.pads_summary, text=summary, text_color=ACCENT if clients > 0 else MUTED)

        # Плавная пульсация карточки, пока с контроллера идёт ввод.
        phase = 0.5 + 0.5 * math.sin(time.monotonic() * 2.0 * math.pi * 1.4)
        for slot in pads.slots:
            widgets = self.pad_rows[slot.index]
            if slot.active and slot.pressing:
                frame_color = _mix(CARD_ACTIVE, CARD_PULSE, phase)
                dot_color = _mix(ACCENT, "#FFFFFF", phase * 0.45)
                dot_text = ON_ACCENT
                name_text = "Ввод с контроллера"
                name_color = TEXT
                detail_text = "нажатие активно"
                detail_color = GOOD
                state_text = "АКТИВЕН"
                state_color = GOOD
            elif slot.active:
                frame_color = CARD_ACTIVE
                dot_color = "#5C4B8A"
                dot_text = ACCENT
                name_text = "Xbox 360 подключён"
                name_color = TEXT
                detail_text = "ViGEmBus · ожидание ввода"
                detail_color = DIM
                state_text = "ожидание"
                state_color = MUTED
            else:
                frame_color = CARD_ALT
                dot_color = TRACK
                dot_text = DIM
                name_text = "Слот свободен"
                name_color = DIM
                detail_text = "Xbox 360 · ViGEmBus"
                detail_color = DIM
                state_text = "свободен"
                state_color = DIM
            self._set(f"pad_frame_{slot.index}", widgets["frame"], fg_color=frame_color)
            self._set(
                f"pad_dot_{slot.index}",
                widgets["dot"],
                fg_color=dot_color,
                text_color=dot_text,
            )
            self._set(f"pad_name_{slot.index}", widgets["name"], text=name_text, text_color=name_color)
            self._set(f"pad_detail_{slot.index}", widgets["detail"], text=detail_text, text_color=detail_color)
            self._set(f"pad_state_{slot.index}", widgets["state"], text=state_text, text_color=state_color)

        if pads.error:
            self.pads_error.configure(text=pads.error)
            if not self.pads_error.winfo_manager():
                self.pads_error.pack(fill="x", pady=(6, 0))
        elif self.pads_error.winfo_manager():
            self.pads_error.pack_forget()

    def _refresh_audio(self, snap: dict[str, Any]) -> None:
        inputs = snap["audio_inputs"]
        labels = [item.label for item in inputs]
        if labels != self._combo_labels:
            self._combo_labels = labels
            self._combo_updating = True
            try:
                if labels:
                    self.audio_combo.configure(values=labels, state="readonly")
                else:
                    self.audio_combo.configure(values=["Нет доступных устройств"], state="disabled")
                    self.audio_combo.set("Нет доступных устройств")
            finally:
                self._combo_updating = False

        selected_index = snap["audio_input_index"]
        selected_label = next((item.label for item in inputs if item.index == selected_index), None)
        if selected_label and self.audio_combo.get() != selected_label:
            self._combo_updating = True
            try:
                self.audio_combo.set(selected_label)
            finally:
                self._combo_updating = False

        enabled = bool(snap["capture_enabled"])
        if self._capture_var.get() != enabled:
            self._capture_var.set(enabled)

        client = bool(snap["audio_client"])
        error = str(snap["audio_error"] or "")
        if error:
            status_text, status_color = "Захват недоступен", BAD
        elif not enabled:
            status_text, status_color = "Захват звука выключен", MUTED
        elif client:
            status_text, status_color = "Телефон принимает звук", GOOD
        else:
            status_text, status_color = "Ожидание подключения Android", WARN
        self._set("audio_status_text", self.audio_status, text=status_text, text_color=status_color)

        level = float(snap["audio_level"])
        level = 0.0 if not enabled else max(0.0, min(1.0, level))
        self.audio_meter.update(level)
        percent = int(round(level * 100))
        peak_percent = int(round(self.audio_meter.peak * 100))
        if percent != self._shown_level:
            self._shown_level = percent
            self._set("audio_percent", self.audio_percent, text=f"{percent}%")
        if peak_percent != self._shown_peak:
            self._shown_peak = peak_percent
            self._set("audio_peak", self.audio_peak, text=f"пик {peak_percent}%")

        packets = int(snap["audio_packets"])
        if error:
            stats_text = error
            stats_color = BAD
        elif not enabled:
            stats_text = "48 кГц · 16 бит · стерео · пакеты по 10 мс"
            stats_color = DIM
        else:
            silence = "тишина на паузе" if snap["audio_silence_paused"] else "тишина не копится"
            stats_text = f"48 кГц · 16 бит · стерео · 10 мс · пакетов: {packets} · {silence}"
            stats_color = DIM
        self._set("audio_stats", self.audio_stats, text=stats_text, text_color=stats_color)


def run_gui(app: BluHoiApp, events: "queue.Queue[dict[str, Any]]") -> None:
    window: BluHoiWindow | None = None

    def shutdown() -> None:
        app.stop()

    window = BluHoiWindow(app, events, on_quit=shutdown)
    try:
        window.root.mainloop()
    finally:
        if not window._closing:
            shutdown()
