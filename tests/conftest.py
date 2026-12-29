"""Shared pytest setup."""
import pytest


@pytest.fixture(autouse=True)
def _forget_selected_slots():
    """fiio keeps the slot SquigMatch last selected on each device for the life of the process (the SnowSky Melody
    can't report it); tests start without that memory so one test's selects can't leak into the next."""
    from squigmatch.hwpeq import fiio
    fiio._last_selected.clear()
    yield
    fiio._last_selected.clear()


@pytest.fixture(autouse=True)
def _never_ask_windows_for_admin_rights(monkeypatch):
    """No test may raise a real Windows permission prompt: one that needs the admin copy puts its own runner here."""
    from squigmatch import elevate

    def refuse(*_a):
        raise AssertionError("a test asked Windows for administrator permission")
    monkeypatch.setattr(elevate, "_run_elevated", refuse)
