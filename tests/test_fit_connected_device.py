"""Fit EQ for the connected USB/Bluetooth EQ device: the combo entry, shelves, Send to device, the DeviceTab signal."""
import json
import textwrap
import unittest
from pathlib import Path

from tests.test_audio_and_ui import _run_qt_script
from tests.test_device_tab import HEADER

EXTRA = r"""
from squigmatch.devices import DeviceProfile
from squigmatch.hwpeq.model import DeviceInfo, Slot
from squigmatch import squig

def fake(name="Fake DAC", types=("PK", "LSC", "HSC"), writable=True, family="fiio", key="k1", bands=5, gain=6.0):
    return DeviceInfo(key=key, vid=1, pid=2, product=name, family=family, model=name,
                      profile=DeviceProfile(name, max_bands=bands, gain_min=-gain, gain_max=gain, q_max=4.0),
                      types=types, slots=(Slot(1, "USER1", writable),), disabled_slot=None, pregain_range=(-10.0, 0.0))

def ws_of(w):
    return w.workspaces[squig.KIND_IEM]
"""


class FitConnectedDeviceTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + EXTRA + textwrap.dedent(body) + "\nprint('OK')\nsys.stdout.flush(); sys.stderr.flush()\n")
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_entry_appears_selected_and_sets_limits(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            n = ws.device_combo.count()
            ws.set_connected_device(fake())
            assert ws.device_combo.count() == n + 1
            assert ws.device_combo.itemText(0) == "Fake DAC (connected)"
            assert ws.device_combo.currentIndex() == 0
            assert ws._device().name == "Fake DAC"
            assert ws.bands_spin.maximum() == 5, ws.bands_spin.maximum()
            assert ws.boost_spin.maximum() == 6.0 and ws.cut_spin.minimum() == -6.0 and ws.q_spin.maximum() == 4.0
            assert ws.shelves_chk.isEnabled() and ws._device_index("Fake DAC") == 0
            ws.set_connected_device(fake(bands=7))        # update in place, not a second entry
            assert ws.device_combo.count() == n + 1 and ws.bands_spin.maximum() == 7
        """)

    def test_disconnect_restores_previous_selection(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.device_combo.setCurrentIndex(2)
            before = ws._device().name; n = ws.device_combo.count()
            ws.set_connected_device(fake())
            ws.set_connected_device(None)
            assert ws.device_combo.count() == n and ws._device().name == before
            assert ws.bands_spin.maximum() == min(100, ws._device().max_bands)
            ws.set_connected_device(fake()); ws.device_combo.setCurrentIndex(2)   # user moved away, then it leaves
            moved = ws._device().name
            ws.set_connected_device(None)
            assert ws.device_combo.count() == n and ws._device().name == moved, (ws._device().name, moved)
        """)

    def test_shelves_need_lsc_and_hsc(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.shelves_chk.setChecked(True)
            ws.set_connected_device(fake(types=("PK",)))
            assert not ws.shelves_chk.isEnabled() and not ws.shelves_chk.isChecked()
            ws.device_combo.setCurrentIndex(1)
            assert ws.shelves_chk.isEnabled() and ws.shelves_chk.isChecked()
            ws.device_combo.setCurrentIndex(0)
            assert not ws.shelves_chk.isEnabled()
            ws.set_connected_device(fake(types=("PK", "LSC")))      # one shelf type is not enough
            assert not ws.shelves_chk.isEnabled()
            ws.set_connected_device(None)
            assert ws.shelves_chk.isEnabled() and ws.shelves_chk.isChecked()
        """)

    def test_saved_settings_have_the_shape_the_new_app_imports(self):
        """tests/data/qt_ui.json is what the new Windows app's import tests read (QtImportTest.kt)."""
        sample = json.loads((Path(__file__).parent / "data" / "qt_ui.json").read_text(encoding="utf-8"))
        self._check("""
            sample = SAMPLE
            from squigmatch.ui import ui_settings
            w = MainWindow(); ws = ws_of(w)
            curve = dict(sample["profiles"]["Night"]["target_curve"])
            ws.target_curve = lambda: curve
            snap = ws.settings_snapshot()
            assert ui_settings.save_defaults(sample["defaults"]) and ui_settings.edit_profiles(lambda p: p.update(Night=snap))
            assert ui_settings.save_look(sample["style"], sample["theme"], sample["theme_id"])
            assert ui_settings.store_custom_theme("Dusk", sample["custom_themes"]["Dusk"]) == ""
            assert ui_settings.set_setting("update_channel", "beta") and ui_settings.set_setting("check_updates", False)
            from squigmatch.manual_eq import ManualEq
            assert ui_settings.set_setting("manual_eq", ManualEq.from_dict(sample["manual_eq"]).to_dict())
            saved = ui_settings.load_ui()
            assert saved["manual_eq"] == sample["manual_eq"]
            def shape(v):
                return {k: shape(x) for k, x in v.items()} if isinstance(v, dict) else type(v).__name__
            for key in sample:
                assert shape(saved[key]) == shape(sample[key]), (key, shape(saved[key]), shape(sample[key]))
            assert ui_settings.load_defaults() == sample["defaults"]
            assert ui_settings.load_theme_id() == "custom:Dusk" and ui_settings.load_style() == "glass"
        """.replace("SAMPLE", repr(sample)))

    def test_send_button(self):
        self._check("""
            from squigmatch.dsp import PEQFilter
            w = MainWindow(); ws = ws_of(w)
            calls = []
            w.device_tab.write_fit = lambda kind, slot_id=None: calls.append(kind)
            assert ws.send_btn.isHidden()
            ws.base_filters = [PEQFilter("PK", 1000.0, 2.0, 1.0)]
            ws._update_send_btn()
            assert ws.send_btn.isHidden()                       # a fit, but no connected device
            ws.set_connected_device(fake())
            assert not ws.send_btn.isHidden()
            assert ws.send_btn.toolTip() == "Write this fit to Fake DAC (shows a preview first)"
            ws.send_btn.click()
            assert calls == [squig.KIND_IEM] and w.tabs.currentWidget() is w.device_tab
            ws.device_combo.setCurrentIndex(1)
            assert ws.send_btn.isHidden()
            ws.device_combo.setCurrentIndex(0); ws.base_filters = []; ws._update_send_btn()
            assert ws.send_btn.isHidden()                       # connected, but no fit yet
        """)

    def test_clearing_the_fit_hides_send(self):
        self._check("""
            from squigmatch.dsp import PEQFilter
            w = MainWindow(); ws = ws_of(w)
            ws.base_filters = [PEQFilter("PK", 1000.0, 2.0, 1.0)]
            ws.set_connected_device(fake())
            assert not ws.send_btn.isHidden()
            ws._measurements_changed("source")                  # a new source clears the fit
            assert ws.base_filters == [] and ws.send_btn.isHidden()
        """)

    def test_shelves_wish_survives_a_no_shelf_device(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.set_connected_device(fake(types=("PK",)))
            ws.apply_snapshot({"device": "Fake DAC", "switches": {"shelves": False}})
            assert not ws.shelves_chk.isChecked() and ws.settings_snapshot()["switches"]["shelves"] is False
            ws.device_combo.setCurrentIndex(1)                  # Generic: shelves were asked off, so they stay off
            assert not ws.shelves_chk.isChecked() and ws.shelves_chk.isEnabled()
            ws.device_combo.setCurrentIndex(0)
            ws.apply_snapshot({"device": "Fake DAC", "switches": {"shelves": True}})
            assert not ws.shelves_chk.isChecked()               # forced off ...
            assert ws.settings_snapshot()["switches"]["shelves"] is True    # ... but saved as asked
            ws.device_combo.setCurrentIndex(1)
            assert ws.shelves_chk.isChecked()
        """)

    def test_a_device_greys_out_what_it_fixes_and_leaving_restores_the_users_values(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.apply_snapshot({"device": ws.device_combo.itemText(ws.device_combo.count() - 1).rstrip(" *"),
                               "bands": 10, "limits": {"boost": 20.0, "cut": -8.0, "q": 10.0}})
            ws.set_connected_device(fake(bands=5, gain=6.0))
            assert ws.bands_spin.value() == 5 and ws.bands_spin.maximum() == 5
            chips = ws.bands_seg.buttons
            from squigmatch.ui.workspace import BAND_PRESETS
            assert [b.isEnabled() for b in chips] == [n <= 5 for n in BAND_PRESETS]
            assert "Fake DAC" in chips[-1].toolTip()
            assert ws.boost_spin.value() == 6.0 and not ws.boost_spin.isEnabled()      # 20 dB asked, the device has 6
            assert ws.boost_spin.toolTip() == "Set by Fake DAC"
            assert ws.cut_spin.value() == -6.0 and not ws.cut_spin.isEnabled()
            assert ws.q_spin.value() == 4.0 and not ws.q_spin.isEnabled()
            assert ws.min_spin.isEnabled() and ws.max_spin.isEnabled()                  # the device doesn't fix these
            snap = ws.settings_snapshot()                                                # a profile keeps the wish
            assert snap["bands"] == 10 and snap["limits"]["boost"] == 20.0 and snap["limits"]["q"] == 10.0, snap
            assert snap["limits"]["cut"] == -8.0
            assert ws._config().n_bands == 5 and ws._config().max_boost_db == 6.0
            ws.device_combo.setCurrentIndex(ws._device_index("Equalizer APO / Peace (PC)"))
            assert ws.bands_spin.value() == 10 and all(b.isEnabled() for b in chips)
            assert ws.boost_spin.value() == 20.0 and ws.boost_spin.isEnabled() and ws.boost_spin.toolTip() == ""
            assert ws.cut_spin.value() == -8.0 and ws.q_spin.value() == 10.0
            assert ws.settings_snapshot()["bands"] == 10
        """)

    def test_a_value_inside_the_devices_range_is_kept_and_only_the_range_narrows(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.apply_snapshot({"device": "Equalizer APO / Peace (PC)", "bands": 4, "limits": {"boost": 3.0}})
            ws.set_connected_device(fake(bands=5, gain=12.0))
            assert ws.bands_spin.value() == 4 and ws.boost_spin.value() == 3.0
            assert ws.boost_spin.isEnabled() and ws.boost_spin.maximum() == 12.0
            ws.boost_spin.setValue(9.0)                                       # the user's own change sticks
            ws.set_connected_device(None)
            assert ws.boost_spin.value() == 9.0 and ws.bands_spin.value() == 4
        """)

    def test_a_profile_loaded_on_a_device_keeps_its_wish_and_max_out_gives_the_limits_back(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.set_connected_device(fake(bands=5, gain=6.0))
            ws.apply_snapshot({"device": "Fake DAC", "bands": 30, "limits": {"boost": 15.0}})
            assert ws.bands_spin.value() == 5 and ws.boost_spin.value() == 6.0
            assert ws.settings_snapshot()["bands"] == 30 and ws.settings_snapshot()["limits"]["boost"] == 15.0
            ws.max_out_chk.setChecked(True)
            ws.max_out_chk.setChecked(False)
            assert ws.boost_spin.value() == 6.0 and not ws.boost_spin.isEnabled()
            assert ws.settings_snapshot()["limits"]["boost"] == 15.0
            ws.set_connected_device(None)
            assert ws.bands_spin.value() == 30 and ws.boost_spin.value() == 15.0
        """)

    def test_a_band_change_made_while_capped_becomes_the_wish(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.set_connected_device(fake(bands=5, gain=6.0))
            ws.apply_snapshot({"device": "Fake DAC", "bands": 30})
            assert ws.bands_spin.value() == 5 and ws.settings_snapshot()["bands"] == 30
            ws.bands_spin.setValue(3)                              # the user picks 3 (a chip click does the same)
            assert ws.settings_snapshot()["bands"] == 3, ws.settings_snapshot()["bands"]
            ws.device_combo.setCurrentIndex(1)                     # leaving the device keeps the user's 3
            assert ws.bands_spin.value() == 3
        """)

    def test_a_switched_off_bluetooth_selection_moves_to_a_connected_device_without_a_read(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            btr = bluetooth.identify_bluetooth("FIIO BTR17", "AA:BB:CC:DD:EE:01", connected=False)
            found, presence, opened = [(bt_windows.candidate(btr), btr)], [(bt_windows.candidate(btr), btr)], []
            w = MainWindow(); ws = ws_of(w)
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: list(found), discover_presence=lambda: list(presence),
                            open_transport=lambda cand: (opened.append(cand), FakeTransport(sim))[1],
                            poll_ms=0, hidden_poll_ms=0)
            tab.connected_changed.connect(ws.set_connected_device)
            tab.refresh(); wait_for(lambda: tab.device_combo.count() > 0); idle(tab)
            assert ws._connected_info is None
            opened.clear()
            presence[:] = presence + [entry(KA15)]                 # a USB device appears while the tab is hidden
            tab._poll_hidden(); wait_for(lambda: ws._connected_info is not None); idle(tab)
            assert "KA15" in ws._connected_info.model or ws._connected_info.supported
            assert opened == [] and sim.log == [] and tab._needs_read, (opened, sim.log)
        """)

    def test_a_deliberate_selection_of_an_offline_bluetooth_entry_is_not_taken_away(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            def bt(connected):
                info = bluetooth.identify_bluetooth("FIIO BTR17", "AA:BB:CC:DD:EE:01", connected=connected)
                return (bt_windows.candidate(info), info)
            state = {"bt": bt(True)}
            def full(): return [entry(KA15), state["bt"]]
            w = MainWindow(); ws = ws_of(w)
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=full, discover_presence=full,
                            open_transport=lambda cand: FakeTransport(sim), poll_ms=0, hidden_poll_ms=0)
            tab.connected_changed.connect(ws.set_connected_device)
            tab.refresh(); wait_for(lambda: tab.device_combo.count() == 2); idle(tab)
            row = next(n for n, (c, i) in enumerate(tab.entries) if "BTR17" in i.model.upper() or i.key.startswith("bt:"))
            tab.device_combo.setCurrentIndex(row); tab.device_combo.activated.emit(row)     # the user picks the BTR17
            idle(tab)
            state["bt"] = bt(False)                                # ... and it is switched off
            tab._poll_hidden(); wait_for(lambda: ws._connected_info is None); idle(tab)
            assert tab.device_combo.currentIndex() == row and tab.info().key.startswith("bt:"), tab.info().key
            tab._poll_hidden(); idle(tab)
            assert tab.device_combo.currentIndex() == row and ws._connected_info is None     # Fit just has nothing to offer
        """)

    def test_a_winrt_failure_during_the_hidden_refresh_keeps_the_entry_and_the_offer(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows, discovery
            states = [[{"name": "FIIO BTR17", "address": "AA:BB:CC:DD:EE:01", "classic_paired": True,
                        "classic_connected": True, "le_paired": False, "le_connected": False}]]
            bt_windows._cache = None
            bt_windows._paired_states = lambda: states[0]
            discovery.list_desktop = lambda read_descriptors=True: []
            w = MainWindow(); ws = ws_of(w)
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=discovery.list_all_desktop,
                            discover_presence=discovery.list_presence_desktop,
                            open_transport=lambda cand: (_ for _ in ()).throw(AssertionError("opened")), poll_ms=0, hidden_poll_ms=0)
            tab.connected_changed.connect(ws.set_connected_device)
            tab.refresh(); wait_for(lambda: ws._connected_info is not None); idle(tab)
            states[0] = None                                       # WinRT fails
            tab._poll_hidden(); idle(tab)
            import time; time.sleep(0.3); app.processEvents()
            assert ws._connected_info is not None and tab.entries and "(connected)" in ws.device_combo.itemText(0)
        """)

    def test_startup_scan_finds_the_device(self):
        self._check("""
            from squigmatch.hwpeq import discovery
            from squigmatch.ui import device_tab as dt
            os.environ.pop("SQUIGMATCH_NO_DEVICE_SCAN", None)
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            discovery.list_all_desktop = lambda: [entry(KA15)]
            dt.open_device = lambda cand: FakeTransport(sim)
            w = MainWindow(); ws = ws_of(w)
            wait_for(lambda: "(connected)" in ws.device_combo.itemText(0))
            assert ws.device_combo.currentIndex() == 0
        """)

    def test_write_fit_rescans_and_refuses_when_gone(self):
        self._check("""
            from squigmatch.dsp import PEQFilter
            seen = auto_fit_dialog("write")
            found = [entry(KA15)]
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            w = MainWindow()
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: found,
                            open_transport=lambda cand: FakeTransport(sim), poll_ms=0)
            got = []; tab.connected_changed.connect(got.append)
            loaded(tab)
            w.workspaces["iem"].base_filters = [PEQFilter("PK", 1000.0, 2.0, 1.0)]
            found.clear()                                       # unplugged before Send
            n = len(sim.log)
            tab.write_fit("iem"); idle(tab)
            assert "no longer connected" in tab.status_lbl.text(), tab.status_lbl.text()
            assert seen == [] and len(sim.log) == n and got[-1] is None, (seen, got)
        """)

    def test_write_fit_refuses_when_another_device_answers(self):
        self._check("""
            from squigmatch.dsp import PEQFilter
            seen = auto_fit_dialog("write")
            melody = candidate(pid=0x0126, product="SNOWSKY Melody")
            found = [entry(KA15)]
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            w = MainWindow()
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: found,
                            open_transport=lambda cand: FakeTransport(sim), poll_ms=0)
            loaded(tab)
            w.workspaces["iem"].base_filters = [PEQFilter("PK", 1000.0, 2.0, 1.0)]
            found[:] = [entry(melody)]                          # a different device answers the rescan
            n = len(sim.log)
            tab.write_fit("iem")
            wait_for(lambda: "device changed" in tab.status_lbl.text())
            assert tab.status_lbl.text().startswith("The connected device changed"), tab.status_lbl.text()
            idle(tab)
            assert seen == [], seen                             # no fit preview was even shown
            assert not [e for e in sim.log[n:] if e[1]], sim.log[n:]    # reading the new device is fine; no set command

        """)

    def test_startup_scan_retries_once_after_a_dropped_result(self):
        self._check("""
            from PyQt6.QtWidgets import QWidget
            from squigmatch.hwpeq import discovery
            from squigmatch.ui import device_tab as dt
            os.environ.pop("SQUIGMATCH_NO_DEVICE_SCAN", None)
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            discovery.list_all_desktop = lambda: [entry(KA15)]
            dt.open_device = lambda cand: FakeTransport(sim)
            calls, modal = [], QWidget()
            dt.QApplication.activeModalWidget = staticmethod(lambda: (calls.append(1), modal if len(calls) == 1 else None)[1])
            w = MainWindow(); ws = ws_of(w)
            wait_for(lambda: len(calls) >= 1)
            assert "(connected)" not in ws.device_combo.itemText(0)   # the first result was dropped
            wait_for(lambda: "(connected)" in ws.device_combo.itemText(0), secs=10)   # the retry, 3 s later, found it
        """)

    def test_paired_but_switched_off_bluetooth_device_is_not_offered(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            def bt(connected):
                info = bluetooth.identify_bluetooth("FIIO BTR17", "AA:BB:CC:DD:EE:01", connected=connected)
                return [(bt_windows.candidate(info), info)]
            found = bt(False)
            w = MainWindow(); ws = ws_of(w)
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: found,
                            open_transport=lambda cand: (_ for _ in ()).throw(AssertionError("opened")), poll_ms=0)
            got = []; tab.connected_changed.connect(got.append)
            tab.connected_changed.connect(ws.set_connected_device)
            tab.refresh(); wait_for(lambda: tab.device_combo.count() > 0); idle(tab)
            assert "BTR17" in tab.device_combo.itemText(0)       # Device EQ still lists the paired device
            assert ws._connected_info is None and got == [], got    # but Fit EQ is not offered it
            found[:] = bt(True)                                   # switched on
            tab.refresh(); wait_for(lambda: got); idle(tab)
            assert ws._connected_info is not None and "(connected)" in ws.device_combo.itemText(0)
        """)

    def test_hidden_refresh_drops_a_device_switched_off_and_never_touches_it(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            def bt(connected):
                info = bluetooth.identify_bluetooth("FIIO BTR17", "AA:BB:CC:DD:EE:01", connected=connected)
                return [(bt_windows.candidate(info), info)]
            full = bt(True)
            presence = bt(True)
            opened, full_calls, presence_calls = [], [], []
            def full_discover():
                full_calls.append(1); return list(full)
            def presence_discover():
                presence_calls.append(1); return list(presence)
            w = MainWindow(); ws = ws_of(w)
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=full_discover, discover_presence=presence_discover,
                            open_transport=lambda cand: (opened.append(cand), FakeTransport(sim))[1],
                            poll_ms=0, hidden_poll_ms=0)
            tab.connected_changed.connect(ws.set_connected_device)
            tab.refresh(); wait_for(lambda: ws._connected_info is not None); idle(tab)
            opened.clear(); n_full = len(full_calls); n_log = len(sim.log)
            assert not tab.isVisible()
            presence[:] = bt(False)                               # the device is switched off; the tab stays hidden
            tab._poll_hidden(); wait_for(lambda: ws._connected_info is None)
            idle(tab)
            assert len(presence_calls) == 1 and len(full_calls) == n_full    # the light look, not the full scan
            assert "(connected)" not in ws.device_combo.itemText(0)
            assert tab.entries and tab.entries[0][1].params["connected"] is False
            presence[:] = bt(True)                                # and on again
            tab._poll_hidden(); wait_for(lambda: ws._connected_info is not None)
            idle(tab)
            assert opened == [] and len(sim.log) == n_log, (opened, sim.log[n_log:])   # nothing was opened or sent
        """)

    def test_hidden_refresh_finds_a_new_device_without_reading_it(self):
        self._check("""
            found, presence, opened = [], [], []
            w = MainWindow(); ws = ws_of(w)
            sim = SimFiio(bands=BANDS, pregain=-3.0)
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: list(found), discover_presence=lambda: list(presence),
                            open_transport=lambda cand: (opened.append(cand), FakeTransport(sim))[1],
                            poll_ms=0, hidden_poll_ms=0)
            tab.connected_changed.connect(ws.set_connected_device)
            tab.refresh(); idle(tab)
            presence[:] = [entry(KA15)]
            tab._poll_hidden(); wait_for(lambda: ws._connected_info is not None); idle(tab)
            assert opened == [] and sim.log == [], (opened, sim.log)
            assert tab._needs_read                                 # read when the tab is shown, not before
            presence.clear()
            tab._poll_hidden(); wait_for(lambda: ws._connected_info is None)     # unplugged
        """)

    def test_signal_and_unsupported_or_readonly_never_appear(self):
        self._check("""
            got = []
            w, tab, sim = make([entry(KA15)])
            tab.connected_changed.connect(got.append)
            loaded(tab)
            assert got and got[-1] is not None and got[-1].supported, got
            n = len(got)
            tab.refresh(); wait_for(lambda: not tab.busy); app.processEvents()
            assert len(got) == n, "emitted again for an unchanged device"
            w2, tab2, _ = make([entry(UNKNOWN)])
            got2 = []; tab2.connected_changed.connect(got2.append)
            tab2.show_all_chk.setChecked(True); wait_for(lambda: tab2.device_combo.count() > 0); app.processEvents()
            assert tab2.entries and not tab2.entries[0][1].supported
            assert not [g for g in got2 if g is not None], got2
            import dataclasses
            ro = dataclasses.replace(identify(KA15), slots=(Slot(1, "Preset", False),))
            w3, tab3, _ = make([(KA15, ro)])
            got3 = []; tab3.connected_changed.connect(got3.append)
            tab3.refresh(); wait_for(lambda: tab3.device_combo.count() > 0); app.processEvents()
            assert tab3.info() is not None and not [g for g in got3 if g is not None], got3
        """)


if __name__ == "__main__":
    unittest.main()
