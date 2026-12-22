"""The engine as a worker process for the desktop app: `py -3.10 -m squigmatch_mobile.sidecar --home <dir>`.

Same functions as the Android bridge (squigmatch_mobile/bridge.py, contract android/ENGINE_API.md), driven over pipes.
stdin: one JSON object per line, {"id": 1, "fn": "search", "args": ["iem", "Blessing 2"]}.
stdout: one JSON line per request, {"id": 1, "ok": true, "result": "<the bridge's text>"} or {"id": 1, "ok": false, "error": "..."}.
`result` is always a string: the text the bridge function returned (JSON text for most, plain text for a few; a bool, int or
None is sent as its JSON text), exactly what Chaquopy hands to the Android app. Everything is UTF-8. Anything the engine
prints or logs goes to stderr: stdout carries protocol lines only. Calls run concurrently on a pool of 32 threads (a fit can be polled by
fit_progress meanwhile), replies come in any order and are matched by id. Only public bridge functions can be called.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import threading
from concurrent.futures import ThreadPoolExecutor

WORKERS = 32   # polls (progress, fit_progress, state) must never queue behind downloads


def _result_text(value) -> str:
    return value if isinstance(value, str) else json.dumps(value, ensure_ascii=False)


def _message(exc: BaseException) -> str:
    text = str(exc).strip()
    return text or "Something went wrong."


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="squigmatch_mobile.sidecar")
    parser.add_argument("--home", required=True, help="the engine's data folder (SQUIGMATCH_HOME)")
    args = parser.parse_args(argv)

    # Protect the protocol stream: keep a private copy of fd 1, then point fd 1 at stderr so C extensions, child
    # processes and stray prints cannot write into it.
    out = os.fdopen(os.dup(1), "wb")
    sys.stdout.flush()
    os.dup2(2, 1)
    sys.stdout = sys.stderr
    stdin = sys.stdin.buffer
    os.environ["SQUIGMATCH_HOME"] = args.home

    from squigmatch_mobile import bridge   # absolute import so frozen __main__ builds work too
    bridge.start(args.home)

    write_lock = threading.Lock()

    def reply(obj: dict) -> None:
        data = (json.dumps(obj, ensure_ascii=False) + "\n").encode("utf-8")
        with write_lock:
            out.write(data)
            out.flush()

    def handle(req: dict) -> None:
        rid = req.get("id")
        try:
            fn = req.get("fn")
            if not isinstance(fn, str) or not fn or fn.startswith("_"):
                raise ValueError(f"unknown function {fn!r}")
            target = getattr(bridge, fn, None)
            if not callable(target) or getattr(target, "__module__", None) != bridge.__name__ or isinstance(target, type):
                raise ValueError(f"unknown function {fn!r}")
            call_args = req.get("args") or []
            if not isinstance(call_args, list):
                raise ValueError("args must be a list")
            reply({"id": rid, "ok": True, "result": _result_text(target(*call_args))})
        except BaseException as e:  # noqa: BLE001 - every failure goes back to the caller
            reply({"id": rid, "ok": False, "error": _message(e)})

    with ThreadPoolExecutor(max_workers=WORKERS, thread_name_prefix="sidecar") as pool:
        for raw in iter(stdin.readline, b""):
            line = raw.decode("utf-8", errors="replace").strip()
            if not line:
                continue
            try:
                req = json.loads(line)
                if not isinstance(req, dict):
                    raise ValueError("a request is a JSON object")
            except ValueError as e:
                reply({"id": None, "ok": False, "error": f"bad request: {e}"})
                continue
            pool.submit(handle, req)
        # stdin closed: the app is gone. Best-effort Bluetooth/audio cleanup, then exit even if a call is hung.
        try:
            bridge.ab_desk_stop()
        except Exception:  # noqa: BLE001
            pass
        try:
            from squigmatch.hwpeq import bt_windows
            bt_windows.POOL.close_all()
        except Exception:  # noqa: BLE001
            pass
        out.flush()
        sys.stderr.flush()
        os._exit(0)
    return 0


if __name__ == "__main__":
    sys.exit(main())
