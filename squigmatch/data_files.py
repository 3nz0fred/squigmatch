"""Read a file from squigmatch/data, wherever the app is running from.

The package and the exe have the real files next to the code. The single-file script (SquigMatch.py) has no
folder to read from, so packaging/make_single_file.py embeds the data files and its importer serves them through
the standard `get_data` loader method.
"""
from __future__ import annotations

from pathlib import Path

DATA_DIR = Path(__file__).resolve().parent / "data"


def read_text(name: str) -> str:
    """The text of squigmatch/data/<name>. Raises OSError when it is in neither place."""
    try:
        return (DATA_DIR / name).read_text(encoding="utf-8")
    except OSError:
        get_data = getattr(globals().get("__loader__"), "get_data", None)
        if get_data is None:
            raise
        try:
            return get_data(f"squigmatch/data/{name}").decode("utf-8")
        except KeyError:
            raise FileNotFoundError(f"squigmatch/data/{name}") from None
