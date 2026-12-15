# Windows build — runbook

**Fully tested end-to-end on 2026-09-09** (via SSH — `ssh user@100.71.5.65`,
Tailscale, see the project's `MEMORY.md`) — unpackaged windowed/`/s`/`/c`,
the PyInstaller build, and the real OS-triggered screensaver (registry +
reboot to pick it up) all confirmed working by Egor watching the actual
screen. The steps below are what actually worked, not a guess.

## 0. Get the app running unpackaged first

```powershell
cd matrix-rain-locker
python -m venv .venv
.venv\Scripts\python.exe -m pip install --upgrade pip   # NOT pip.exe directly —
                                                          # it can't self-upgrade while running
.venv\Scripts\python.exe -m pip install -r requirements.txt
```

Copy `assets\atlas_combined.png` and `assets\atlas.json` over from the Mac
build (portable data files — msdfgen doesn't need to be built on Windows at
all).

```powershell
.venv\Scripts\python.exe -m matrixrain --width 1200 --height 800
```

## 1. Test the screensaver entry point unpackaged

```powershell
.venv\Scripts\python.exe windows\scr_entry.py /s      # fullscreen
.venv\Scripts\python.exe windows\scr_entry.py /c      # settings GUI
```

## 2. Build with PyInstaller — exact working command

```powershell
.venv\Scripts\pyinstaller.exe --onedir --noconsole --name matrixrain windows\scr_entry.py `
    --paths "C:\full\path\to\matrix-rain-locker" `
    --hidden-import moderngl_window.context.pyglet `
    --hidden-import moderngl_window.context.pyglet.window `
    --hidden-import moderngl_window.context.pyglet.keys `
    --add-data "matrixrain\renderer\shaders;matrixrain\renderer\shaders"
```

All three flag groups are **required**, not optional extras — without them
the build "succeeds" (no error) but crashes at runtime. Found by building
without `--noconsole` first to see the traceback, three times in a row:

1. **`--paths`**: without it, PyInstaller can't resolve `import matrixrain`
   at all (it's a sibling of `windows\`, not a subpackage of it) —
   `ModuleNotFoundError: No module named 'matrixrain'`. Point it at the repo
   root (absolute path).
2. **`--hidden-import moderngl_window.context.pyglet*`**: `moderngl-window`
   picks its window backend via a dynamic string-based `importlib.import_module`
   call, invisible to PyInstaller's static analysis —
   `ModuleNotFoundError: No module named 'moderngl_window.context.pyglet'`.
3. **`--add-data ...shaders;...shaders`**: the `.glsl` shader source files
   are read via plain file I/O at runtime (`renderer/engine.py`'s
   `_shader()`), not imported — PyInstaller only bundles files reachable via
   `import`, so these have to be listed explicitly or you get
   `FileNotFoundError: ...\_internal\matrixrain\renderer\shaders\....glsl`.

**Debugging tip**: build once *without* `--noconsole` (as a differently-named
`--name`, e.g. `matrixrain_debug`) whenever something breaks after packaging
— `--noconsole` swallows all output including tracebacks, so you're flying
blind otherwise. Redirect stdout/stderr to a file when running it
(`matrixrain_debug.exe /s > out.log 2>&1`) since there's still no visible
console window to read from directly when launched outside a terminal.

Copy `config\` and `assets\` into the output folder next to the exe, then
rename:

```powershell
Copy-Item config dist\matrixrain\config -Recurse
Copy-Item assets dist\matrixrain\assets -Recurse
Rename-Item dist\matrixrain\matrixrain.exe dist\matrixrain\matrixrain.scr
```

(`matrixrain/config.py`'s frozen-path fix points `PROJECT_ROOT` at
`sys.executable`'s own folder, which is why `config/`/`assets/` need to sit
right next to the exe rather than being bundled via `--add-data` too.)

## 3. Install

```powershell
.\windows\install.ps1 -ScrPath "C:\full\path\to\dist\matrixrain\matrixrain.scr" -WaitMinutes 10
```

(Right-click -> "Install" in Explorer is the documented alternative and
should also work, but wasn't the one actually tested — `install.ps1` was.)

**Important gotcha found during testing**: writing `SCRNSAVE.EXE` /
`ScreenSaveActive` / `ScreenSaveTimeOut` to the registry is **not enough** to
take effect in an already-running desktop session — Windows' running
screensaver idle-timer doesn't re-read the registry live just because the
values changed. Confirmed on this machine: waited 15+ minutes idle after
`install.ps1`, `powercfg /requests` showed nothing blocking it, real idle
time (`GetLastInputInfo`) was genuinely accumulating — the screensaver still
never fired until **the machine was rebooted** (a plain sign-out/sign-in
should also work, and is less disruptive than a full reboot, but reboot is
what was actually tested here). After reboot, Windows' own idle timer fired
correctly on its own and launched `matrixrain.scr` — no custom code
involved at that point, this is stock Windows behavior once the setting is
freshly loaded at logon.

Either way: go to **Settings -> Personalization -> Lock screen -> Screen
saver settings** and tick **"On resume, display logon screen"** yourself —
`install.ps1` deliberately does not touch that setting. That's the real
password protection (`ScreenSaverIsSecure` in the registry), independent of
whatever the screensaver itself does.

## 3b. Build a real installer wizard instead (optional)

`windows/install.ps1` above is a script, not a double-click installer — for
a proper wizard with an uninstaller, build `windows/setup.iss` with
[Inno Setup](https://jrsoftware.org/isinfo.php) 6.x:

```powershell
& "C:\Program Files (x86)\Inno Setup 6\ISCC.exe" windows\setup.iss
```

Run from the repo root (the .iss's `SourceDir=..` expects that). Output:
`windows\installer_output\MatrixRainSetup.exe`. It packages the already-built
`dist\matrixrain\` folder (build it first per step 2 above), so `dist\matrixrain\`
must exist and be current before compiling — the installer doesn't invoke
PyInstaller itself.

Same no-admin philosophy as `install.ps1`: `PrivilegesRequired=lowest`,
installs to `{userappdata}\MatrixRain`, writes only `HKCU\Control
Panel\Desktop` (no `HKLM`, no System32 copy). The uninstaller only clears
`SCRNSAVE.EXE` if it still points at this install (checked in `[Code]`) —
won't clobber a different screensaver the user switched to later.

**Not tested with a real click-through of the wizard** — compiled
successfully and the resulting .exe's file size looks right (~26 MB, whole
PyInstaller bundle), but running the actual install flow needs an
interactive desktop session (same limitation as testing the .scr itself —
see the SSH GUI-testing note in this project's MEMORY.md).

## 4. First-run friction to expect

- **SmartScreen/Defender may flag the unsigned exe** — not hit during
  testing on this machine, but expected in general for unsigned PyInstaller
  builds; "More info" -> "Run anyway" if it happens.
- **Preview thumbnail** (the little animated preview in Settings) is not
  implemented — `scr_entry.py`'s `/p` handler just returns immediately.
  Not tested since there's nothing to see; deliberately out of scope for v1.
