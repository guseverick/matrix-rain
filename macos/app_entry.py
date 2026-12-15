# SPDX-License-Identifier: GPL-3.0-or-later
"""macOS standalone .app entry point.

PyInstaller needs a real script here, not `matrixrain/__main__.py` run
directly — that file uses package-relative imports (`from . import config`),
which don't survive being frozen as the entry script itself. Same reason
windows/scr_entry.py exists as a sibling to the matrixrain package instead of
freezing __main__.py directly.
"""

import sys
from pathlib import Path

if not getattr(sys, "frozen", False):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from matrixrain import config as config_mod  # noqa: E402
from matrixrain.__main__ import run  # noqa: E402


def main():
    cfg = config_mod.load()
    run(cfg, fullscreen=False, width=1280, height=800)


if __name__ == "__main__":
    main()
