# SPDX-License-Identifier: GPL-3.0-or-later
"""macOS standalone Settings .app entry point — see app_entry.py's docstring
for why this can't just freeze matrixrain/settings_gui.py directly."""

import sys
from pathlib import Path

if not getattr(sys, "frozen", False):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from matrixrain import settings_gui  # noqa: E402

if __name__ == "__main__":
    settings_gui.main()
