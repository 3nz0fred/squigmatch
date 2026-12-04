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
