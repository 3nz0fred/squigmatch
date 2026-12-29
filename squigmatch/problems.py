"""Errors a UI has to act on, not just show. Through both bridges (the desktop sidecar and Chaquopy) an exception
reaches Kotlin as its message only, so each problem is also noted here under that message: the UI asks for its
code and details with bridge.problem_details(message)."""
from __future__ import annotations

import threading
from collections import OrderedDict

KEEP = 20
_lock = threading.Lock()
_recent: OrderedDict = OrderedDict()


def note(message: str, code: str, data: dict) -> None:
    with _lock:
        _recent.pop(message, None)
        _recent[message] = {"code": code, "data": data}
        while len(_recent) > KEEP:
            _recent.popitem(last=False)


def details(message: str) -> dict | None:
    with _lock:
        return _recent.get(str(message or "").strip())


class Problem:
    """Mixin for an exception with a machine-readable `code` and `data`; str(e) stays plain words."""

    def __init__(self, message: str, code: str, **data):
        message = " ".join(str(message).split())   # one line, so it survives both bridges unchanged
        super().__init__(message)
        self.code, self.data = code, data
        note(message, code, data)


class EngineProblem(Problem, Exception):
    pass
