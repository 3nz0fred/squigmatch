"""The new Windows app's icon file is the app's own artwork (squigmatch/ui/icon.py) in every size Windows asks for."""
import struct
from pathlib import Path

import pytest

pytest.importorskip("PyQt6")

from PyQt6.QtGui import QImage  # noqa: E402

from squigmatch.ui import icon  # noqa: E402

ICO = Path(__file__).resolve().parents[1] / "android" / "desktop" / "src" / "desktopMain" / "resources" / "squigmatch.ico"


def entries():
    data = ICO.read_bytes()
    reserved, kind, count = struct.unpack_from("<HHH", data, 0)
    assert (reserved, kind) == (0, 1)
    for i in range(count):
        width, height, _c, _r, _planes, bits, length, offset = struct.unpack_from("<BBBBHHII", data, 6 + 16 * i)
        assert width == height and bits == 32
        yield width or 256, QImage.fromData(data[offset:offset + length], "PNG")


def test_it_holds_every_size():
    found = dict(entries())
    assert sorted(found) == [16, 24, 32, 48, 64, 128, 256]
    assert all((img.width(), img.height()) == (n, n) for n, img in found.items())


def test_it_is_the_apps_own_artwork():
    for n, img in entries():
        want = icon.render(n)
        got = img.convertToFormat(want.format())
        off = [abs(a - b) for y in range(n) for x in range(n)
               for a, b in zip(got.pixelColor(x, y).getRgb(), want.pixelColor(x, y).getRgb())]
        # anti-aliasing may differ a little between Qt versions; a different picture differs a lot
        assert sum(off) / len(off) < 2.0, n
