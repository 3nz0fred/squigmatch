"""The presence-only look used while Device EQ is hidden: it never reads HID descriptors, and a Windows Bluetooth
failure keeps what was known instead of dropping every paired device."""
from squigmatch.hwpeq import bt_windows, discovery


def test_presence_scan_never_reads_descriptors_and_reads_fresh_bluetooth_status(monkeypatch):
    calls = {}
    monkeypatch.setattr(discovery, "list_desktop", lambda read_descriptors=True: calls.setdefault("desc", read_descriptors) and [] or [])
    monkeypatch.setattr(bt_windows, "list_bluetooth", lambda force=False: calls.setdefault("force", force) and [] or [])
    monkeypatch.setattr(discovery, "_read_descriptor_reports", lambda path: (_ for _ in ()).throw(AssertionError("opened a HID device")))
    discovery.list_presence_desktop()
    assert calls == {"desc": False, "force": True}, calls


def test_pick_interfaces_without_a_descriptor_function_opens_nothing():
    from tests.hwpeq_sim import candidate
    from squigmatch.hwpeq.registry import identify
    cands = [candidate(), candidate()]
    assert len(discovery.pick_interfaces(cands, identify, descriptor_fn=None)) == 1


def _state(address, connected):
    return {"name": "FIIO BTR17", "address": address, "classic_paired": True, "classic_connected": connected,
            "le_paired": False, "le_connected": False}


def test_a_windows_failure_keeps_the_previous_bluetooth_entries(monkeypatch):
    monkeypatch.setattr(bt_windows, "_cache", None)
    answers = [[_state("AA:BB:CC:DD:EE:01", True)], None, [_state("AA:BB:CC:DD:EE:01", False)]]
    monkeypatch.setattr(bt_windows, "_paired_states", lambda: answers.pop(0))
    first = bt_windows.list_bluetooth(force=True)
    assert len(first) == 1 and first[0][1].params["connected"] is True
    again = bt_windows.list_bluetooth(force=True)              # Windows could not be asked: not "no devices"
    assert len(again) == 1 and again[0][1].params["connected"] is True
    later = bt_windows.list_bluetooth(force=True)              # asked again: the real status
    assert later[0][1].params["connected"] is False


def test_a_failure_with_nothing_known_is_an_empty_list(monkeypatch):
    monkeypatch.setattr(bt_windows, "_cache", None)
    monkeypatch.setattr(bt_windows, "_paired_states", lambda: None)
    assert bt_windows.list_bluetooth(force=True) == []
    assert bt_windows.paired_devices() == []
