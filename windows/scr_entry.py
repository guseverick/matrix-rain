# SPDX-License-Identifier: GPL-3.0-or-later
"""Windows .scr entry point.

Windows invokes a screensaver executable with one of:
  /s          run fullscreen (Windows calls this itself after its own idle
              timer elapses — Settings -> Screen saver settings -> Wait).
              No custom idle-detection daemon needed here, unlike macOS.
  /c          show the config dialog (also the default with no args at all,
              e.g. double-clicking the .scr in Explorer, or right-click ->
              "Configure"). Reuses the existing Tkinter settings_gui.py
              rather than building a second settings UI.
  /p <hwnd>   render a live preview into the given window (the little
              thumbnail in Settings). NOT IMPLEMENTED for v1 — returns
              immediately. See windows/README.md.
  /a <hwnd>   change-password dialog — Windows-95-only per Microsoft's own
              docs; ignored.

This contract is unchanged since Windows 95 and confirmed current on
Windows 10/11 (learn.microsoft.com/.../screen-saver-command-line).

Unlike macOS's legacyScreenSaver.appex sandbox (which blocks spawning a
Python subprocess entirely — see matrix-rain-locker/MEMORY.md), a
traditional desktop .scr runs as an ordinary user-mode process, so this can
just call straight into the existing cross-platform matrixrain package.
"""

import os
import subprocess
import sys
from datetime import datetime
from pathlib import Path

if getattr(sys, "frozen", False):
    # PyInstaller --onedir: config/ and assets/ are copied next to the exe;
    # matrixrain/ itself is bundled into the frozen app, no path juggling
    # needed for the import below.
    pass
else:
    # Running unfrozen (python windows/scr_entry.py ...) for local testing —
    # make sure the project root is importable.
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))


def _parse_args(argv):
    """Returns (mode, hwnd) — mode in {"s", "c", "p", "a", "ingest"}, hwnd a string or None."""
    mode, hwnd = "c", None  # no args -> config, matching Explorer double-click
    args = argv[1:]
    i = 0
    while i < len(args):
        raw = args[i]
        flag = raw.lower().lstrip("/-")
        if flag.startswith("s"):
            mode = "s"
        elif flag.startswith("c"):
            mode = "c"
            if ":" in raw:
                hwnd = raw.split(":", 1)[1]
        elif flag.startswith("p"):
            mode = "p"
            if ":" in raw:
                hwnd = raw.split(":", 1)[1]
            elif i + 1 < len(args):
                hwnd = args[i + 1]
                i += 1
        elif flag.startswith("a"):
            mode = "a"
        elif flag == "ingest":
            # Internal-only, never sent by Windows itself (not part of the
            # /s /c /p /a contract) — settings_gui.py's "Обновить заголовки
            # сейчас" button relaunches the frozen exe with this flag, since
            # a frozen build has no .venv/python.exe to run `-m matrixrain.ingest`.
            mode = "ingest"
        i += 1
    return mode, hwnd


def _log_path() -> Path:
    base = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "matrix-rain"
    base.mkdir(parents=True, exist_ok=True)
    return base / "scr.log"


def _foreground_window_is_fullscreen() -> bool:
    """True if the current foreground window's rect covers the whole monitor
    IT'S ACTUALLY ON — catches both true exclusive fullscreen AND "borderless
    windowed fullscreen" (most modern games' default), which Windows' own
    screensaver-suppression heuristic often misses, letting its idle timer
    fire mid-game. Checks against the window's own monitor (via
    MonitorFromWindow), not just the primary one — a game fullscreen on a
    secondary monitor would otherwise never match. A few pixels of tolerance
    absorb the invisible DWM border some undecorated windows report via
    GetWindowRect."""
    import ctypes
    from ctypes import wintypes

    class MONITORINFO(ctypes.Structure):
        _fields_ = [
            ("cbSize", wintypes.DWORD),
            ("rcMonitor", wintypes.RECT),
            ("rcWork", wintypes.RECT),
            ("dwFlags", wintypes.DWORD),
        ]

    user32 = ctypes.windll.user32
    hwnd = user32.GetForegroundWindow()
    if not hwnd:
        return False
    rect = wintypes.RECT()
    if not user32.GetWindowRect(hwnd, ctypes.byref(rect)):
        return False

    MONITOR_DEFAULTTONEAREST = 2
    monitor = user32.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST)
    if not monitor:
        return False
    info = MONITORINFO()
    info.cbSize = ctypes.sizeof(MONITORINFO)
    if not user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
        return False

    mon = info.rcMonitor
    tolerance = 4  # pixels
    return (rect.left <= mon.left + tolerance and rect.top <= mon.top + tolerance
            and rect.right >= mon.right - tolerance and rect.bottom >= mon.bottom - tolerance)


def _display_sleep_prevented() -> bool:
    """Best-effort: True if some process holds a DISPLAY power request —
    `powercfg /requests` lists these (Chrome/VLC/etc. take one while video is
    actively playing, windowed or not — the Windows equivalent of macOS's
    `pmset -g assertions` check in macos/idle_watcher.py). `powercfg /requests`
    needs an elevated (Administrator) process to return real data; the .scr
    normally runs as the logged-in user, not elevated, so this silently comes
    back empty in the common case — same fail-open behavior as any other
    error here (falls back to Windows' own idle timer / the fullscreen check
    above only)."""
    try:
        out = subprocess.run(["powercfg", "/requests"], capture_output=True,
                             text=True, timeout=5).stdout
    except (OSError, subprocess.TimeoutExpired):
        return False
    in_display = False
    for line in out.splitlines():
        stripped = line.strip()
        if stripped.endswith(":"):
            in_display = (stripped == "DISPLAY:")
            continue
        if in_display and stripped and stripped != "None.":
            return True
    return False


def _run(mode, hwnd):
    if mode == "s":
        from matrixrain import config as config_mod
        cfg = config_mod.load()
        skip_fullscreen = bool(cfg.get("idle.skip_if_fullscreen_app", True)) and _foreground_window_is_fullscreen()
        skip_display_sleep = bool(cfg.get("idle.respect_display_sleep", True)) and _display_sleep_prevented()
        if skip_fullscreen or skip_display_sleep:
            reason = "fullscreen app active" if skip_fullscreen else "display-sleep prevented (video playing?)"
            with open(_log_path(), "a", encoding="utf-8") as f:
                f.write(f"{datetime.now().isoformat()}: skipped, {reason}\n")
            return
        from matrixrain.__main__ import run
        # close_on_any_input=True: a real .scr must exit on ANY mouse/key
        # input (not just Esc) so Windows can show the lock screen on resume.
        run(cfg, fullscreen=True, width=1280, height=720, close_on_any_input=True)
    elif mode == "c":
        from matrixrain import settings_gui
        settings_gui.main()
    elif mode == "p":
        # Preview thumbnail embedding is real extra work (rendering into a
        # foreign HWND) — v1 just shows nothing rather than pretending to.
        return
    elif mode == "ingest":
        from matrixrain import ingest
        ingest.main()
    else:  # "a" — Windows-95-only password dialog, not applicable here
        return


def main():
    mode, hwnd = _parse_args(sys.argv)
    try:
        _run(mode, hwnd)
    except Exception:
        # Built with --noconsole (see windows/README.md), so an unhandled
        # exception here would otherwise vanish completely — Windows just
        # re-arms the idle timer and retries forever with zero diagnostics.
        import traceback
        try:
            with open(_log_path(), "a", encoding="utf-8") as f:
                f.write(f"\n--- {datetime.now().isoformat()} mode={mode!r} ---\n")
                traceback.print_exc(file=f)
        except OSError:
            pass  # nothing more we can do without a console
        raise


if __name__ == "__main__":
    main()
