"""Draw the Android launcher icons from the desktop icon code (squigmatch/ui/icon.py).

    python packaging/android/make_icons.py

Writes packaging/android/icons/squigmatch-{round,square,adaptive}-<size>.png, the names Briefcase looks for.
"""
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).resolve().parent / "icons"
sys.path.insert(0, str(ROOT))
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QRectF, Qt  # noqa: E402
from PyQt6.QtGui import QGuiApplication, QImage, QPainter, QPainterPath  # noqa: E402

ROUND = (48, 72, 96, 144, 192)
SQUARE = (48, 72, 96, 144, 192, 320, 480, 640, 960, 1280)
ADAPTIVE = (108, 162, 216, 324, 432)  # foreground layer: Android crops it to a shape, keep art in the middle 2/3


def main():
    _app = QGuiApplication.instance() or QGuiApplication(["icons"])  # noqa: F841
    from squigmatch.ui.icon import render
    OUT.mkdir(parents=True, exist_ok=True)

    def canvas(size, inner, clip_round=False):
        img = QImage(size, size, QImage.Format.Format_ARGB32)
        img.fill(Qt.GlobalColor.transparent)
        p = QPainter(img)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if clip_round:
            path = QPainterPath()
            path.addEllipse(QRectF(0, 0, size, size))
            p.setClipPath(path)
        off = (size - inner) // 2
        p.drawImage(off, off, render(inner))
        p.end()
        return img

    for n in ROUND:
        canvas(n, int(n * 1.12), clip_round=True).save(str(OUT / f"squigmatch-round-{n}.png"))
    for n in SQUARE:
        canvas(n, n).save(str(OUT / f"squigmatch-square-{n}.png"))
    for n in ADAPTIVE:
        canvas(n, int(n * 0.62)).save(str(OUT / f"squigmatch-adaptive-{n}.png"))
    print(f"Wrote {len(ROUND) + len(SQUARE) + len(ADAPTIVE)} icons to {OUT}")


if __name__ == "__main__":
    main()
