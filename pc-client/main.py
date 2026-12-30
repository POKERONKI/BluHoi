"""BluHoi PC client entry point.

Starts local TCP servers for gamepads (9999) and audio (9998), supervises
`adb reverse`, captures Windows audio and exposes a small tray-enabled GUI.
"""

from __future__ import annotations

import logging
import os
import queue
import sys
import tkinter as tk
from pathlib import Path
from tkinter import messagebox
from typing import Any

import customtkinter as ctk

from bluhoi_pc.app import BluHoiApp
from bluhoi_pc.gui import run_gui


def configure_logging() -> Path:
    base = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "BluHoi"
    try:
        base.mkdir(parents=True, exist_ok=True)
        log_path = base / "bluhoi.log"
        handlers: list[logging.Handler] = [
            logging.FileHandler(log_path, encoding="utf-8"),
            logging.StreamHandler(sys.stderr),
        ]
    except OSError:
        log_path = Path("bluhoi.log")
        handlers = [logging.StreamHandler(sys.stderr)]
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
        handlers=handlers,
    )
    return log_path


def show_startup_error(error: Exception) -> None:
    root = tk.Tk()
    root.withdraw()
    messagebox.showerror(
        "BluHoi",
        "Не удалось запустить BluHoi.\n\n"
        f"{error}\n\n"
        "Проверьте, что порты 9998 и 9999 не заняты другой программой, "
        "а зависимости установлены командой:\n"
        "python -m pip install -r requirements.txt",
    )
    root.destroy()


def main() -> int:
    log_path = configure_logging()
    log = logging.getLogger("bluhoi")
    log.info("Starting BluHoi PC client")
    events: "queue.Queue[dict[str, Any]]" = queue.Queue()
    app = BluHoiApp(events)
    try:
        app.start()
    except Exception as exc:
        log.exception("Startup failed")
        try:
            show_startup_error(exc)
        except Exception:
            print(f"BluHoi startup failed: {exc}", file=sys.stderr)
        app.stop()
        return 1

    log.info("BluHoi ready; log file: %s", log_path)
    try:
        run_gui(app, events)
    except KeyboardInterrupt:
        log.info("Interrupted by user")
    finally:
        app.stop()
        log.info("BluHoi stopped")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
