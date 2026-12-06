"""Background tasks for the GUI.

* Every task belongs to a *channel* ("source", "target", "optimizer", ...). Only the newest task in a
  channel may deliver results, so a slow old download can never overwrite a newer selection.
* Tasks stay referenced until their thread has finished (no "QThread destroyed while running").
* Exceptions inside a task become a `failed` callback instead of killing the app.
"""
from __future__ import annotations

import atexit
# Imported here, before end_all_tasks is registered: threading runs its exit hooks newest first, so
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
_exit_hook_registered = False


def end_all_tasks(wait_ms: int = 1500) -> None:
    """Stop every worker thread that is still running, ending any that ignore the request. Destroying a running
    QThread (what happens to them when the interpreter exits) aborts the process under PySide6."""
    import os
    import sys
    debug = os.environ.get("SQUIGMATCH_EXIT_DEBUG") == "1"
    say = (lambda m: print(f"[exit] {m}", file=sys.stderr, flush=True)) if debug else (lambda m: None)
    tasks = [t for t in list(_live) if t.isRunning()]
    say(f"end_all_tasks: {len(tasks)} running of {len(_live)} known")
    for t in tasks:
        t.request_stop()
    deadline = time.monotonic() + wait_ms / 1000.0
    for t in tasks:
        t.wait(max(0, int((deadline - time.monotonic()) * 1000)))
    for t in tasks:
        if t.isRunning():
            say(f"terminating {getattr(t.fn, '__qualname__', t.fn)!r}")
            t.terminate()
            ok = t.wait(1000)
            say(f"  terminated: {ok}, still running: {t.isRunning()}")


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
                threading._register_atexit(end_all_tasks)
            except AttributeError:
                atexit.register(end_all_tasks)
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
        # A thread stuck in a network call can't be asked to stop. Destroying a running QThread aborts the process
        # under PySide6, so as the app is closing, end any such thread instead (nothing it did matters any more).
        for task in tasks:
            if task.isRunning():
                task.terminate()
                task.wait(1000)


def _safe_call(fn, arg):
    try:
        fn(arg)
    except Exception as e:  # noqa: BLE001
        log_exception(type(e), e, e.__traceback__)
        from .errors import show_error
        show_error("Unexpected error", "".join(traceback.format_exception_only(type(e), e)).strip())
