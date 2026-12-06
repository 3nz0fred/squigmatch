"""Background tasks for the GUI.

* Every task belongs to a *channel* ("source", "target", "optimizer", ...). Only the newest task in a
  channel may deliver results, so a slow old download can never overwrite a newer selection.
* Tasks stay referenced until their thread has finished (no "QThread destroyed while running").
* Exceptions inside a task become a `failed` callback instead of killing the app.
"""
from __future__ import annotations

import atexit
# Imported here, before _exit_hook is registered: threading runs its exit hooks newest first, so
# concurrent.futures' own hook (which joins the pool threads) must be registered BEFORE ours, or it runs first and
# deadlocks against tasks still submitting work to a pool (seen on CI: Python hung at exit mid-download).
import concurrent.futures.thread  # noqa: F401
import itertools
import threading
import time
import traceback
import weakref

from PySide6.QtCore import QObject, QThread, Signal, Slot

from .errors import log_exception


_live: "weakref.WeakSet[Task]" = weakref.WeakSet()
# Tasks still running when their runner shut down. Held here so a running QThread is never destroyed (that aborts the
# process under PySide6); they end on their own, or the process exit hook below ends the process around them.
_abandoned: "set[Task]" = set()
_exit_hook_registered = False
exit_code: int | None = None   # set by the app's main() so a hard exit keeps the real exit code


def _say(msg: str) -> None:
    import os
    import sys
    if os.environ.get("SQUIGMATCH_EXIT_DEBUG") == "1":
        print(f"[exit] {msg}", file=sys.stderr, flush=True)


def end_all_tasks(wait_ms: int = 1500) -> list:
    """Ask every running task to stop and wait for them (one shared deadline). Returns the ones still running.

    Threads are never killed: a thread killed while it holds one of Python's locks (a thread pool's, the import
    lock...) leaves it held forever, which hung or crashed the process at exit (seen on CI). A task stuck in a
    network call is left to finish; at process exit, _exit_hook ends the process around it."""
    tasks = [t for t in list(_live) if t.isRunning()]
    for t in tasks:
        t.request_stop()
    deadline = time.monotonic() + wait_ms / 1000.0
    for t in tasks:
        t.wait(max(0, int((deadline - time.monotonic()) * 1000)))
    stuck = [t for t in tasks if t.isRunning()]
    _abandoned.update(stuck)
    _say(f"end_all_tasks: {len(tasks)} running, {len(stuck)} still running after {wait_ms} ms")
    return stuck


def _died_at_top_level() -> bool:
    """True when the main script ended with an uncaught exception (Python then exits with code 1). sys.last_* alone
    can't tell: PySide also sets them for an exception in a slot, which the app logs and survives. The outermost
    frame of the traceback says which: module level of __main__ for the script, a function for a slot."""
    import sys
    tb = getattr(sys, "last_traceback", None)
    if tb is None:
        return False
    frame = tb.tb_frame
    return frame.f_code.co_name == "<module>" and frame.f_globals.get("__name__") == "__main__"


def _exit_hook() -> None:
    """Runs at interpreter exit, before Python joins its thread pools (threading exit hooks run newest first; see
    the import above). With tasks still running, the normal shutdown would deadlock against them (a task holding
    a thread pool's lock) or crash (a QThread running Python while the interpreter is torn down). So in that case
    the process ends now, with its exit code, after flushing logs and output. The other exit handlers are skipped
    on purpose: PySide's own destroys the QApplication, which Qt aborts on while QThreads still run. Windows are
    already closed and settings saved by then (app.main calls destroy_windows after the event loop)."""
    stuck = end_all_tasks()
    if not stuck:
        return
    import logging
    import os
    import sys
    code = exit_code if exit_code is not None else (1 if _died_at_top_level() else 0)
    _say(f"{len(stuck)} task(s) still running at exit: ending the process (code {code})")
    try:
        bt = sys.modules.get("squigmatch.hwpeq.bt_windows")
        if bt is not None:   # release Bluetooth links (its own atexit handler won't run after a hard exit)
            try:
                bt.POOL.close_all()
            except Exception:  # noqa: BLE001
                pass
        logging.shutdown()
    finally:
        for stream in (sys.stdout, sys.stderr):
            try:
                stream.flush()
            except Exception:  # noqa: BLE001
                pass
        if sys.platform == "win32":
            # os._exit still runs every DLL's detach code (ExitProcess), and Qt's crashes while one of its threads
            # is mid-call (0xC0000005). TerminateProcess ends the process without it. Output is flushed above.
            import ctypes
            k32 = ctypes.windll.kernel32
            k32.GetCurrentProcess.restype = ctypes.c_void_p
            k32.TerminateProcess(ctypes.c_void_p(k32.GetCurrentProcess()), code)
        os._exit(code)


class Task(QThread):
    done = Signal(int, object)
    failed = Signal(int, str)
    progress = Signal(int, object)

    def __init__(self, req_id: int, fn):
        super().__init__()
        self.req_id = req_id
        self.fn = fn
        self._stop = threading.Event()
        global _exit_hook_registered
        if not _exit_hook_registered:
            try:   # runs before concurrent.futures' own exit hook, so a task can't be left submitting to a dead pool
                threading._register_atexit(_exit_hook)
            except AttributeError:
                atexit.register(_exit_hook)
            _exit_hook_registered = True
        _live.add(self)

    def request_stop(self):
        self._stop.set()

    def run(self):
        try:
            result = self.fn(lambda info: self.progress.emit(self.req_id, info), self._stop.is_set)
        except Exception as e:  # noqa: BLE001 - reported to the user, never fatal
            log_exception(type(e), e, e.__traceback__)
            self.failed.emit(self.req_id, f"{type(e).__name__}: {e}")
        else:
            self.done.emit(self.req_id, result)


class TaskRunner(QObject):
    """Lives in the GUI thread, so task signals are delivered there (queued)."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self._ids = itertools.count(1)
        self._tasks: dict[int, tuple] = {}   # req_id -> (task, channel, on_done, on_failed, on_progress)
        self._latest: dict[str, int] = {}

    def start(self, channel: str, fn, on_done, on_failed=None, on_progress=None) -> Task:
        """fn(report, should_stop) runs in a worker thread; callbacks run in the GUI thread."""
        rid = next(self._ids)
        old = self._tasks.get(self._latest.get(channel))
        if old is not None:
            old[0].request_stop()  # superseded: its result is discarded, so stop the work too
        task = Task(rid, fn)
        self._tasks[rid] = (task, channel, on_done, on_failed, on_progress)
        self._latest[channel] = rid
        task.done.connect(self._on_done)
        task.failed.connect(self._on_failed)
        task.progress.connect(self._on_progress)
        task.finished.connect(self._on_finished)
        task.start()
        return task

    def _current(self, rid):
        entry = self._tasks.get(rid)
        if entry is not None and self._latest.get(entry[1]) == rid:
            return entry
        return None

    @Slot(int, object)
    def _on_done(self, rid, result):
        entry = self._current(rid)
        if entry is not None:
            _safe_call(entry[2], result)

    @Slot(int, str)
    def _on_failed(self, rid, message):
        entry = self._current(rid)
        if entry is not None and entry[3] is not None:
            _safe_call(entry[3], message)

    @Slot(int, object)
    def _on_progress(self, rid, info):
        entry = self._current(rid)
        if entry is not None and entry[4] is not None:
            _safe_call(entry[4], info)

    @Slot()
    def _on_finished(self):
        task = self.sender()
        if isinstance(task, Task):
            self._tasks.pop(task.req_id, None)

    def is_running(self, channel: str) -> bool:
        rid = self._latest.get(channel)
        entry = self._tasks.get(rid) if rid is not None else None
        return entry is not None and entry[0].isRunning()

    def stop(self, channel: str):
        rid = self._latest.get(channel)
        entry = self._tasks.get(rid) if rid is not None else None
        if entry is not None:
            entry[0].request_stop()

    def shutdown(self, timeout_ms=2000):
        """Stop everything at once, then wait for all threads against one shared deadline."""
        tasks = [entry[0] for entry in list(self._tasks.values())]
        for task in tasks:
            task.request_stop()
        deadline = time.monotonic() + timeout_ms / 1000.0
        for task in tasks:
            task.wait(max(0, int((deadline - time.monotonic()) * 1000)))
        # A thread stuck in a network call can't be asked to stop, and killing it can leave a Python lock held
        # forever. Keep it referenced (destroying a running QThread aborts the process under PySide6) and let it
        # finish; at process exit, tasks._exit_hook ends the process around it.
        _abandoned.update(task for task in tasks if task.isRunning())


def _safe_call(fn, arg):
    try:
        fn(arg)
    except Exception as e:  # noqa: BLE001
        log_exception(type(e), e, e.__traceback__)
        from .errors import show_error
        show_error("Unexpected error", "".join(traceback.format_exception_only(type(e), e)).strip())
