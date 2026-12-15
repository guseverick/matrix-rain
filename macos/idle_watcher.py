# SPDX-License-Identifier: GPL-3.0-or-later
"""macOS-only idle-detection launcher — the "screensaver" behavior.

Not a real Apple .saver: those run inside legacyScreenSaver.appex's App
Sandbox, which refuses to spawn a Python subprocess or read a venv outside
its container (confirmed via developer.apple.com/forums/thread/805924) —
there is no way to host this renderer that way short of rewriting it in
Swift/Metal. This does the same job — a fullscreen effect while you're away —
by watching system idle time and running the app as an ordinary subprocess.

This provides NO authentication of its own — it's dismissible by anyone via
Cmd+Tab, force-quit, or `killall matrixrain`. That's fine: macOS's own
"require password after screen saver/sleep" (System Settings -> Lock Screen)
runs independently on its own idle timer and is unaffected by whatever this
script does — it remains the actual security boundary. This script must
never grow a password/login prompt of its own; that would make it
indistinguishable from a credential-phishing overlay.

CGEventSourceSecondsSinceLastEventType needs no Accessibility/Input
Monitoring permission (unlike a global event tap), so this runs with no
permission prompt.

Also respects display-sleep power assertions (pmset -g assertions):
watching a movie in VLC/QuickTime/a browser etc. holds no mouse/keyboard
activity, but DOES hold a "prevent display sleep" assertion — exactly what
macOS's own screensaver timer checks before firing, so this decorative
overlay does the same instead of interrupting playback.
"""

import subprocess
import sys
import time
from pathlib import Path

from Quartz import CGEventSourceSecondsSinceLastEventType, kCGEventSourceStateCombinedSessionState, kCGAnyInputEventType

PROJECT_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(PROJECT_ROOT))
from matrixrain import config as config_mod  # noqa: E402

POLL_SECONDS = 1.0
# Below this, treat it as "the user is back" (mirrors a fresh key/mouse event).
ACTIVE_THRESHOLD = 1.5
# How often to re-read config.toml — lets toggling [idle] enabled/trigger_seconds
# in settings_gui.py take effect without reinstalling/restarting this agent.
CONFIG_RELOAD_SECONDS = 5.0
# If the launched app exits sooner than this after starting, treat it as a
# crash (bad venv, missing dependency, GL failure) rather than a normal
# "user pressed Esc" exit, and back off instead of relaunching every second.
CRASH_MIN_HEALTHY_SECONDS = 5.0
CRASH_BACKOFF_SECONDS = 30.0
# How often to shell out to `pmset -g assertions` — cheap but not free, no
# need to run it every POLL_SECONDS tick.
ASSERTION_CHECK_SECONDS = 3.0


def idle_seconds() -> float:
    return CGEventSourceSecondsSinceLastEventType(
        kCGEventSourceStateCombinedSessionState, kCGAnyInputEventType
    )


def display_sleep_prevented() -> bool:
    """True if some app currently holds a PreventUserIdleDisplaySleep power
    assertion (video players, screen-share, etc. all set this while active)."""
    try:
        out = subprocess.run(["pmset", "-g", "assertions"], capture_output=True,
                             text=True, timeout=2).stdout
    except (OSError, subprocess.TimeoutExpired):
        return False
    for line in out.splitlines():
        line = line.strip()
        if line.startswith("PreventUserIdleDisplaySleep"):
            parts = line.split()
            return len(parts) >= 2 and parts[-1] != "0"
    return False


def launch_app() -> subprocess.Popen:
    python = PROJECT_ROOT / ".venv" / "bin" / "python"
    return subprocess.Popen([str(python), "-m", "matrixrain", "--fullscreen"],
                            cwd=str(PROJECT_ROOT))


def _stop(proc: subprocess.Popen):
    proc.terminate()
    try:
        proc.wait(timeout=3)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait()


def main():
    # Runs continuously regardless of [idle] enabled — never exits on its own
    # while disabled, since launchd's KeepAlive would just respawn it in a
    # tight loop (and spam idle_watcher.log). Toggling the setting in
    # settings_gui.py takes effect within CONFIG_RELOAD_SECONDS.
    print("idle_watcher: watching", flush=True)

    proc: subprocess.Popen | None = None
    proc_started_at = 0.0
    next_launch_allowed = 0.0
    next_config_reload = 0.0
    next_assertion_check = 0.0
    sleep_prevented = False
    enabled = True
    trigger = 300.0
    respect_display_sleep = True

    while True:
        now = time.monotonic()
        if now >= next_config_reload:
            cfg = config_mod.load()
            was_enabled = enabled
            enabled = bool(cfg.get("idle.enabled", True))
            trigger = float(cfg.get("idle.trigger_seconds", 300))
            respect_display_sleep = bool(cfg.get("idle.respect_display_sleep", True))
            if enabled != was_enabled:
                print(f"idle_watcher: [idle] enabled -> {enabled}", flush=True)
            next_config_reload = now + CONFIG_RELOAD_SECONDS

        if respect_display_sleep and now >= next_assertion_check:
            was_prevented = sleep_prevented
            sleep_prevented = display_sleep_prevented()
            if sleep_prevented != was_prevented:
                print(f"idle_watcher: display-sleep prevented (movie playing?) -> {sleep_prevented}", flush=True)
            next_assertion_check = now + ASSERTION_CHECK_SECONDS
        elif not respect_display_sleep:
            sleep_prevented = False

        if not enabled:
            if proc is not None:
                print("idle_watcher: disabled while overlay was showing, stopping it", flush=True)
                _stop(proc)
                proc = None
            time.sleep(POLL_SECONDS)
            continue

        idle = idle_seconds()

        if proc is not None:
            if proc.poll() is not None:
                if time.monotonic() - proc_started_at < CRASH_MIN_HEALTHY_SECONDS:
                    print("idle_watcher: app exited right after launch (crash?), backing off", flush=True)
                    next_launch_allowed = time.monotonic() + CRASH_BACKOFF_SECONDS
                proc = None  # exited on its own (e.g. Esc pressed inside it, or crashed)
            elif idle < ACTIVE_THRESHOLD:
                print("idle_watcher: activity detected, stopping overlay", flush=True)
                _stop(proc)
                proc = None
            elif sleep_prevented:
                # Rare: playback started right as the overlay launched (no mouse/
                # keyboard event to trigger the branch above, e.g. remote-controlled).
                print("idle_watcher: display-sleep now prevented, stopping overlay", flush=True)
                _stop(proc)
                proc = None

        elif idle >= trigger and time.monotonic() >= next_launch_allowed and not sleep_prevented:
            print(f"idle_watcher: idle {idle:.0f}s >= {trigger:g}s, launching overlay", flush=True)
            try:
                proc = launch_app()
                proc_started_at = time.monotonic()
            except OSError as e:
                print(f"idle_watcher: failed to launch app: {e}", flush=True)
                next_launch_allowed = time.monotonic() + CRASH_BACKOFF_SECONDS

        time.sleep(POLL_SECONDS)


if __name__ == "__main__":
    main()
