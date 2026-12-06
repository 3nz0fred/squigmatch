"""App icon, drawn in code so the window, the script and the exe all share one source."""
from __future__ import annotations

import struct

from PySide6.QtCore import QBuffer, QByteArray, QIODevice, QPointF, QRectF, Qt
from PySide6.QtGui import QColor, QIcon, QImage, QPainter, QPainterPath, QPen, QPixmap

ICO_SIZES = (16, 24, 32, 48, 64, 128, 256)


def render(size: int) -> QImage:
    img = QImage(size, size, QImage.Format.Format_ARGB32)
    img.fill(Qt.GlobalColor.transparent)
    p = QPainter(img)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    s = size / 64.0
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor("#0f172a"))
    p.drawRoundedRect(QRectF(1 * s, 1 * s, 62 * s, 62 * s), 13 * s, 13 * s)

    def curve(points, color, width):
        path = QPainterPath(QPointF(points[0][0] * s, points[0][1] * s))
        for (x1, y1), (x2, y2), (x3, y3) in zip(points[1::3], points[2::3], points[3::3]):
            path.cubicTo(QPointF(x1 * s, y1 * s), QPointF(x2 * s, y2 * s), QPointF(x3 * s, y3 * s))
        pen = QPen(QColor(color), max(1.0, width * s))
        pen.setCapStyle(Qt.PenCapStyle.RoundCap)
        p.setPen(pen)
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawPath(path)

    # source (blue) and target (amber) responses that converge = "match"
    curve([(8, 26), (20, 20), (28, 40), (38, 36), (46, 33), (50, 18), (56, 30)], "#38bdf8", 4.2)
    curve([(8, 44), (20, 48), (28, 36), (38, 36), (46, 36), (50, 22), (56, 30)], "#fbbf24", 4.2)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor("#10b981"))
    p.drawEllipse(QPointF(38 * s, 36 * s), 3.6 * s, 3.6 * s)
    p.end()
    return img


def app_icon() -> QIcon:
    icon = QIcon()
    for n in ICO_SIZES:
        icon.addPixmap(QPixmap.fromImage(render(n)))
    return icon


def _png_bytes(img: QImage) -> bytes:
    data = QByteArray()
    buf = QBuffer(data)
    buf.open(QIODevice.OpenModeFlag.WriteOnly)
    img.save(buf, "PNG")
    buf.close()
    return bytes(data)


def write_ico(path) -> None:
    """Multi-resolution .ico (PNG-compressed entries, supported since Windows Vista)."""
    images = [_png_bytes(render(n)) for n in ICO_SIZES]
    header = struct.pack("<HHH", 0, 1, len(images))
    offset = 6 + 16 * len(images)
    entries, blobs = b"", b""
    for n, png in zip(ICO_SIZES, images):
        dim = 0 if n >= 256 else n  # 0 means 256 in the ICO directory
        entries += struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(png), offset)
        offset += len(png)
        blobs += png
    with open(path, "wb") as f:
        f.write(header + entries + blobs)
