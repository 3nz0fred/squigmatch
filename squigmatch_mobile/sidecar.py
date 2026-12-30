"""The engine as a worker process for the desktop app: `py -3.10 -m squigmatch_mobile.sidecar --home <dir>`.

Same functions as the Android bridge (squigmatch_mobile/bridge.py, contract android/ENGINE_API.md), driven over pipes.
stdin: one JSON object per line, {"id": 1, "fn": "search", "args": ["iem", "Blessing 2"]}.
stdout: one JSON line per request, {"id": 1, "ok": true, "result": "<the bridge's text>"} or {"id": 1, "ok": false, "error": "..."}.
`result` is always a string: the text the bridge function returned (JSON text for most, plain text for a few; a bool, int or
None is sent as its JSON text), exactly what Chaquopy hands to the Android app. Everything is UTF-8. Anything the engine
prints or logs goes to stderr: stdout carries protocol lines only. Calls run concurrently on a pool of 32 threads (a fit can be polled by
fit_progress meanwhile), replies come in any order and are matched by id. Only public bridge functions can be called.
When stdin ends the worker exits at once, except that a device write or restore that has started sending is let finish
first (for at most DRAIN_S seconds). One that hasn't started is refused with "Nothing was written." A read that is
switching slots stops early and is waited for while it selects the playing slot again; an APO push or remove is treated as a write, and one that is waiting for Windows' administrator permission is
waited for longer (ADMIN_DRAIN_S).
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import threading
from concurrent.futures import ThreadPoolExecutor

WORKERS = 32   # polls (progress, fit_progress, state) must never queue behind downloads
DRAIN_S = 30.0
ADMIN_DRAIN_S = 250.0   # Windows' own permission question (about 2 minutes), then the elevated copy (2 more)


def _result_text(value) -> str:
    return value if isinstance(value, str) else json.dumps(value, ensure_ascii=False)


def _message(exc: BaseException) -> str:
    text = str(exc).strip()
    return text or "Something went wrong."


def import_check(names: list[str]) -> int:
    """`--import-check mod ...`: import each module and print one JSON line {"checked", "failed", "sound_started"}.
    Used on the built engine (packaging/check_bundle.py). Imports only. Importing sounddevice would start the sound
    system, so its library is loaded without starting it and a stand-in takes the module's place."""
    import importlib
    import importlib.util
    import types

    failed: dict[str, str] = {}
    wanted = list(names)
    if importlib.util.find_spec("sounddevice") is not None:
        if sys.platform == "win32":
            try:
                import _sounddevice
                import _sounddevice_data
                folder = next(iter(_sounddevice_data.__path__))
                _sounddevice.ffi.dlopen(os.path.join(folder, "portaudio-binaries", "libportaudio64bit.dll"))
            except Exception as e:  # noqa: BLE001
                failed["sounddevice"] = _message(e)
        sys.modules["sounddevice"] = types.ModuleType("sounddevice")
    for name in wanted:
        try:
            importlib.import_module(name)
        except BaseException as e:  # noqa: BLE001 - every failure is reported
            failed[name] = f"{type(e).__name__}: {e}"
    started = getattr(sys.modules.get("sounddevice"), "_initialized", 0) > 0
    print(json.dumps({"checked": len(wanted), "failed": failed, "sound_started": started}), flush=True)
    return 1 if failed else 0


def main(argv: list[str] | None = None) -> int:
    # Match the Qt default before NumPy/SciPy initialise, including after an engine restart.
    if sys.platform == "win32":
        os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")
    parser = argparse.ArgumentParser(prog="squigmatch_mobile.sidecar")
    parser.add_argument("--home", required=True, help="the engine's data folder (SQUIGMATCH_HOME)")
    parser.add_argument("--import-from", metavar="FOLDER", help="the Qt app's folder, to copy its lists and presets once")
    parser.add_argument("--import-check", nargs="+", metavar="MODULE", help="import these modules, report and exit")
    args = parser.parse_args(argv)
    if args.import_check:
        os.environ["SQUIGMATCH_HOME"] = args.home
        return import_check(args.import_check)

    # Protect the protocol stream: keep a private copy of fd 1, then point fd 1 at stderr so C extensions, child
    # processes and stray prints cannot write into it.
    out = os.fdopen(os.dup(1), "wb")
    sys.stdout.flush()
    os.dup2(2, 1)
    sys.stdout = sys.stderr
    stdin = sys.stdin.buffer
    from squigmatch import app_update
    app_update.remember_env()
    os.environ["SQUIGMATCH_HOME"] = args.home

    from squigmatch.hwpeq import service
    from squigmatch_mobile import bridge   # absolute import so frozen __main__ builds work too
    if args.import_from:        # before anything opens the files it adds to
        bridge.import_from_qt(args.import_from, args.home)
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
            try:
                result = _result_text(target(*call_args))
            finally:
                service.call_finished()     # the call itself is over; the reply may never be read
            reply({"id": rid, "ok": True, "result": result})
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
        # stdin closed: the app is gone. From here on nothing new starts writing to a device.
        service.close_for_writes()
        # Best-effort Bluetooth/audio cleanup, then exit even if a call is hung.
        try:
            bridge.ab_desk_stop()
        except Exception:  # noqa: BLE001
            pass
        if not service.wait_for_writes(DRAIN_S):    # before the Bluetooth links are closed: a write may be using one
            from squigmatch import apo_push
            if apo_push.admin_pending():    # the user was asked for permission: let the answer be carried out
                service.wait_for_writes(ADMIN_DRAIN_S)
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
