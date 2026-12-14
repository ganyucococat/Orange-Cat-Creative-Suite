"""Exclude Maker — standalone entry point.

Run by "Exclude Maker.exe" using the main folder's bundled Python
runtime. Shares the main folder's runtime/, tools/ and library/.
Fully offline: no network access is used at runtime.
"""

import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent          # Exclude Maker folder
MAIN_DIR = HERE.parent                          # main portable folder
for folder in (str(HERE), str(MAIN_DIR)):
    if folder not in sys.path:
        sys.path.insert(0, folder)

from exclude_maker import main

if __name__ == "__main__":
    raise SystemExit(main(MAIN_DIR))
