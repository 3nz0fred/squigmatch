"""Write the new Windows app's icon from the app's own artwork (squigmatch/ui/icon.py, the source of the Qt app's too).

    py -3.10 packaging/make_desktop_icon.py     run again only when the artwork changes; the result is committed
"""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "android" / "desktop" / "src" / "desktopMain" / "resources" / "squigmatch.ico"

if __name__ == "__main__":
    sys.path.insert(0, str(ROOT))
    from squigmatch.ui.icon import write_ico

    write_ico(OUT)
    print(f"Wrote {OUT}")
