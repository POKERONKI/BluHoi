@echo off
setlocal EnableExtensions

rem ============================================================
rem  BluHoi PC client -> standalone BluHoi.exe (PyInstaller)
rem  Usage: double-click or run "build_release.bat" in pc-client/
rem ============================================================

cd /d "%~dp0"

echo [1/4] Checking Python...
where python >nul 2>nul
if errorlevel 1 (
    echo Python not found in PATH. Install Python 3.11+ and retry.
    exit /b 1
)

echo [2/4] Installing dependencies...
python -m pip install --upgrade pip >nul
python -m pip install -r requirements.txt
if errorlevel 1 (
    echo Failed to install runtime dependencies.
    exit /b 1
)

echo [3/4] Ensuring PyInstaller is available...
python -m PyInstaller --version >nul 2>nul
if errorlevel 1 (
    echo PyInstaller not found, installing...
    python -m pip install pyinstaller
    if errorlevel 1 (
        echo Failed to install PyInstaller.
        exit /b 1
    )
)

echo [4/4] Building BluHoi.exe...
python -m PyInstaller ^
    --noconfirm ^
    --clean ^
    --onefile ^
    --noconsole ^
    --name BluHoi ^
    --icon=bluhoi_pc\icon.ico ^
    --add-data "bluhoi_pc\icon.ico;bluhoi_pc" ^
    --collect-data customtkinter ^
    --collect-submodules customtkinter ^
    --collect-all vgamepad ^
    --collect-all sounddevice ^
    --hidden-import pystray._win32 ^
    --hidden-import PIL.Image ^
    --hidden-import PIL.ImageDraw ^
    --hidden-import bluhoi_pc.gui ^
    --hidden-import bluhoi_pc.app ^
    --hidden-import bluhoi_pc.adb_bridge ^
    --hidden-import bluhoi_pc.audio ^
    --hidden-import bluhoi_pc.gamepads ^
    --hidden-import bluhoi_pc.protocol ^
    main.py

if errorlevel 1 (
    echo Build failed.
    exit /b 1
)

echo.
echo Done: %CD%\dist\BluHoi.exe
endlocal
exit /b 0
