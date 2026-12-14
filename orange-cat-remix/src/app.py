"""Orange Cat Remix — entry point.

Run by "Orange Cat Remix.exe" using the bundled Python runtime.
Fully offline: no network access is used at runtime.
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from gui import main

if __name__ == "__main__":
    raise SystemExit(main())
