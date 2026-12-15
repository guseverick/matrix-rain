# matrix-rain

**Matrix rain as a screensaver for Windows, macOS and Android — with real
headlines the rain decodes on the fly.**

[Русская версия →](README.md) · [Install & configure →](docs/INSTALL.en.md) ·
[Architecture →](ARCHITECTURE.md)

![The rain decoding a headline](docs/demo.gif)

---

## What this is

Streams of code flow **horizontally, left to right** — and draw a headline as they
pass: a flickering scramble runs ahead of the emerging text, and the settled letters
stay behind in a different colour. The Cyrillic face is **custom-made** in the
Matrix-Code style: a monolinear 123/1024 em stroke, square terminals, and 45° cuts
instead of curves.

The renderer is a port of the [Rezmason/matrix](https://github.com/Rezmason/matrix)
GPGPU pipeline (rain, bloom, palette, MSDF glyphs) from WebGL/regl to Python +
moderngl (OpenGL 3.3 core). The text reveal logic is inspired by
[meanwhile](https://github.com/tomdavenport/meanwhile).

Headlines come from RSS (e.g. BBC World, Lenta.ru) and local sources — that
needs an internet connection; without one, the saver runs on built-in phrases.

**This is a decorative screensaver, not a security tool.** It does not prompt
for a password or lock you out — actual screen security is handled by your
OS's own lock mechanism everywhere (see [Other platforms](#other-platforms)
below). The original Linux project this version was forked from included a
full locker built on `xsecurelock` + PAM — that part was not carried over and
was dropped when this fork moved to a cross-platform renderer.

## Features

- **Headlines from any SQLite database.** Point it at a file, name the columns, and
  the saver shows recent rows from the last N hours, re-reading once an hour. No
  database? It runs on built-in phrases.
- **Careful typography.** Long headlines are split into two balanced lines at a word
  boundary.
- **Film-grade bloom** — highpass → blur pyramid → composite; palettes
  (classic-green, amber, ice-blue, red or your own) and dozens of settings in a
  single commented TOML file.
- **The typeface is yours to redraw**: glyphs are defined as axial skeletons in a
  plain Python file, and rebuilding the atlas is one command.

<img src="docs/rain.jpg" alt="Rain with phrases" width="50%">

## Requirements

| | |
|---|---|
| OS | Windows 10+, macOS, Android — see [Other platforms](#other-platforms) |
| GPU | OpenGL 3.3+ |
| Python (building from source) | 3.11+ |
| Atlas build tools | `cmake`, `g++`, `make`, `curl`, `git` — to build msdfgen |

## Other platforms

The matrix rain is available as a screensaver/standalone app; screen security
everywhere is handled by the OS's own lock mechanism, not custom code — none of
the platforms below have a password or lock built into the project itself.

| Platform | What it is | Download |
|---|---|---|
| Windows | `.scr` screensaver + installer (Inno Setup); hooks into Windows' native screen lock | [MatrixRainSetup.exe](https://github.com/guseverick/matrix-rain/releases/latest) |
| macOS | Standalone app, triggered on idle via `launchd` | [MatrixRain.dmg](https://github.com/guseverick/matrix-rain/releases/latest) |
| Android | APK (debug build) | [MatrixRain-debug.apk](https://github.com/guseverick/matrix-rain/releases/latest) |

## Installation

```sh
git clone https://github.com/guseverick/matrix-rain.git
cd matrix-rain
./install.sh
```

`install.sh` is idempotent and does everything for you: creates a venv on Python
3.11+, installs the dependencies, builds msdfgen, downloads the original Matrix
atlas and generates the combined atlas with the Cyrillic glyphs.

For details, including a manual install and idle auto-locking, see
[docs/INSTALL.en.md](docs/INSTALL.en.md).

## Running it

```sh
# Screensaver across all monitors; any key or mouse movement exits
.venv/bin/python -m matrixrain --standalone

# A single window at a given geometry (for debugging and tuning)
.venv/bin/python -m matrixrain --geometry 1920x1080+0+0
```

## Where the headlines come from

By default (`[feed] db = ""`) there is no database and the built-in phrases are
shown — the project works immediately after installation. To show your own records,
point it at **any** SQLite database that has a title column and a timestamp column:

```toml
[feed]
db = "~/.local/share/matrix-rain/headlines.db"
db_table = "posts"
db_title_column = "title"
db_time_column = "created_at"
window_hours = 20        # take rows from the last 20 hours
refresh_seconds = 3600   # re-read once an hour
```

The file is opened **read-only** and never modified. Rows with an empty timestamp are
ignored, duplicates are collapsed, and junk is filtered out by the `exclude` regexes.
No database ships with this project — the data source is entirely yours.

## Configuration

Every setting is documented inline in [config/default.toml](config/default.toml):
palettes, rain speed and density, glyph size, text reveal timings, bloom, and
per-monitor overrides.

Copy the file and change only the keys you need:

```sh
mkdir -p ~/.config/matrix-rain
cp config/default.toml ~/.config/matrix-rain/config.toml
```

Layers are applied in this order: built-in defaults → your file → the
`[monitor.<name>]` section → command-line flags.

## Redrawing the typeface

Glyphs are axial polylines in [atlas/skeletons.py](atlas/skeletons.py) — plain
coordinates in a unit square. After editing:

```sh
.venv/bin/python atlas/build_atlas.py            # rebuild the atlas
.venv/bin/python atlas/preview.py "HELLO"        # quick preview without GL
```

> Fun fact: the original Matrix-Code set has no digit 6 — ours does.

## Limitations

- **No screen security on any platform** — this is a decorative screensaver, not
  a security tool. Actual locking is the OS's job.
- **A true native `.saver` on macOS is not possible** with this stack: the
  `legacyScreenSaver.appex` sandbox blocks spawning a Python subprocess. Instead,
  the app is launched on idle via `launchd` (idle-watcher).
- There is no automated test suite in the repository — verification was done by hand.

## How it works

A detailed walkthrough of the original Linux/X11 version this fork was based on
lives in [ARCHITECTURE.md](ARCHITECTURE.md) (in Russian): the render frame graph
and every shader, MSDF atlas generation.

## License

[GNU General Public License v3.0 or later](LICENSE).

This project contains ports of MIT-licensed code
([Rezmason/matrix](https://github.com/Rezmason/matrix),
[meanwhile](https://github.com/tomdavenport/meanwhile)); their copyright notices are
preserved in [NOTICE](NOTICE), as the MIT license requires.

The original Matrix MSDF atlas is **not stored** in this repository — it is
downloaded by `atlas/fetch_assets.sh` at install time. The Matrix glyph shapes were
reconstructed by the community from franchise promotional material; keep that in mind
for commercial use.

## Authors

- **Erick Gusev** ([@guseverick](https://github.com/guseverick)) — author and
  owner of this version: requirements, direction, design decisions, acceptance,
  the Windows/macOS/Android ports.
- **Claude** (Anthropic) — implementation: the render pipeline port, window layer,
  Cyrillic atlas generator and documentation.

## Acknowledgements

The original project idea and the Matrix-Code-style Cyrillic typeface design
are from [Black Triangle](https://github.com/HelpFreedom) (original
[matrix-rain-saver](https://github.com/HelpFreedom/matrix-rain-saver)). This
version is an independent fork — the cross-platform ports and further
development happened separately.
