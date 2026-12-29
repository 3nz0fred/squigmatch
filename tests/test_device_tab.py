"""The Device EQ tab, offscreen and without hardware: a simulated FiiO behind injected discover/open_transport.

Qt checks run in a subprocess (like tests/test_preset_window.py) with SQUIGMATCH_HOME on a temp folder.
"""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile, time
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-device-tab-")
from PyQt6.QtWidgets import QApplication, QMessageBox
app = QApplication(sys.argv)
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch.hwpeq.model import HwBand, HwEq
from tests.hwpeq_sim import SimFiio, candidate
from squigmatch.ui.main_window import MainWindow
from squigmatch.ui.device_tab import DeviceTab
from squigmatch.ui.fit_dialog import FitDialog

def wait_for(cond, secs=20):
    end = time.time() + secs
    while time.time() < end:
        app.processEvents()
        if cond():
            return
        time.sleep(0.01)
    raise AssertionError("timed out")

def idle(tab):
    wait_for(lambda: not tab.busy)

KA15 = candidate()
UNKNOWN = candidate(vid=0x1234, pid=0x5678, product="Mystery Dongle")
RECEIVER = candidate(vid=0x046D, pid=0xC52B, product="USB Receiver")
BANDS = [HwBand("PK", 100.0, 3.0, 1.0), HwBand("PK", 1000.0, -2.0, 1.0)]

def make(discover_result, sim=None, **kw):
    sim = sim or SimFiio(bands=BANDS, pregain=-3.0)
    w = MainWindow()
    tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: discover_result,
                    open_transport=lambda cand: FakeTransport(sim), poll_ms=0, **kw)
    return w, tab, sim

def entry(c):
    return (c, identify(c))

def loaded(tab):
    tab.refresh()
    wait_for(lambda: tab.device_combo.count() > 0)
    wait_for(lambda: tab.current is not None and not tab.busy)

def auto_fit_dialog(action="write"):
    # Make every FitDialog answer by itself; returns the list of plans it was shown.
    seen = []
    def fake_exec(self):
        seen.append(self.plan)
        {"write": self.write_btn, "editor": self.editor_btn, "cancel": self.cancel_btn}[action].click()
        return 1
    FitDialog.exec = fake_exec
    return seen
"""


class DeviceTabTests(unittest.TestCase):
    def _check(self, body):
        # Leave at once when the checks pass: tearing down several tabs, a MainWindow and finished QThreads in
        # interpreter-shutdown order crashed now and then (0xC0000005) after "OK" (the CI failure on 9.0.0).
        # A failed assert still raises before this line, so failures are still reported.
        r = _run_qt_script(HEADER + textwrap.dedent(body) + "\nsys.stdout.flush(); sys.stderr.flush()\n")  # no os._exit(0): it can crash while Qt threads exist
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_device_listed_and_read_fills_table(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            assert tab.device_combo.count() == 1 and "FiiO KA15" in tab.device_combo.itemText(0)
            assert "USB" in tab.conn_lbl.text()
            assert tab.bands_tbl.rowCount() == 2
            assert tab.bands_tbl.item(0, 2).text() == "100 Hz" and tab.bands_tbl.item(1, 3).text() == "-2.0 dB"
            active = [c for c in tab.slot_cards.values() if not c.active_chip.isHidden()]
            assert len(active) == 1 and active[0].slot_id == tab.active_slot
            assert tab.eq_switch.isChecked()
            assert "2 bands" in active[0].meta_lbl.text() and "3.0" in active[0].meta_lbl.text()
            assert tab.eq_card.title_lbl.text().startswith("Slot 01") and tab.write_btn.text() == "Write to USER1"
            assert "Device EQ" in [w.tabs.tabText(i) for i in range(w.tabs.count())]
            rep = tab.device_report()
            assert "FiiO KA15" in rep and "2972:0104" in rep.upper(), rep
            print("OK")
        """)

    def test_a_transport_that_fails_to_close_still_releases_the_device(self):
        self._check("""
            from squigmatch.hwpeq import service
            class BadClose(FakeTransport):
                def close(self):
                    raise RuntimeError("close failed")
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            tab._open = lambda cand: BadClose(sim)
            tab._run(lambda drv: drv.read_slot(), lambda r: None, modal_errors=False)
            idle(tab)
            lock = service.device_lock(tab.info().key)
            assert lock.acquire(blocking=False), "still held"
            lock.release()
            print("OK")
        """)

    def test_a_transport_that_fails_to_close_keeps_the_finished_result(self):
        self._check("""
            class BadClose(FakeTransport):
                def close(self):
                    raise RuntimeError("close failed")
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            tab._open = lambda cand: BadClose(sim)
            got, errors = [], []
            tab._run(lambda drv: drv.read_slot(), got.append, modal_errors=False, on_error=errors.append)
            idle(tab)
            assert got == [sim.active] and not errors, (got, errors)
            print("OK")
        """)

    def test_send_editor_eq_previews_with_device_and_explains_without(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            ed = w.eq_editor
            ed.model.reset(); ed.model.add(2000.0, "PK", 4.0, 1.5)
            plans = auto_fit_dialog("cancel")
            tab.send_editor_eq()
            wait_for(lambda: len(plans) == 1 and not tab.busy)
            assert "Nothing was written" in tab.status_lbl.text(), tab.status_lbl.text()
            w2, tab2, _ = make([])
            tab2.refresh(); app.processEvents()
            assert tab2.info() is None
            tab2.send_editor_eq()
            assert "ready to write" in tab2.status_lbl.text() and len(plans) == 1
            print("OK")
        """)

    def test_write_editor_to_slot_after_fit_preview(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            ed = w.eq_editor
            ed.model.reset()
            ed.model.add(2000.0, "PK", 4.0, 1.5)
            asked = []
            QMessageBox.warning = staticmethod(lambda *a, **k: asked.append("WARN " + str(a[2])))
            plans = auto_fit_dialog("write")
            calls = []
            from squigmatch.hwpeq import service
            real = service.write_with_backup
            def spy(drv, info, eq, slot):
                calls.append((info.model, eq, slot))
                return real(drv, info, eq, slot)
            service.write_with_backup = spy
            preset = next(s for s in tab.info().slots if not s.writable)
            tab.select_slot(preset.id)
            idle(tab)
            assert not tab.write_btn.isEnabled() and "built-in" in tab.write_btn.toolTip()
            tab.write_editor(); app.processEvents()
            assert "read-only" in tab.status_lbl.text() and not plans, tab.status_lbl.text()
            slot = next(s for s in tab.info().slots if s.writable)
            tab.select_slot(slot.id)
            assert tab.write_btn.isEnabled() and tab.write_btn.text() == "Write to " + slot.name
            tab.write_editor()
            wait_for(lambda: len(calls) == 1 and not tab.busy)
            assert len(plans) == 1 and plans[0].exact, plans
            model, eq, sid = calls[0]
            assert sid == slot.id and [(b.fc, b.gain) for b in eq.bands] == [(2000.0, 4.0)], eq
            assert not any(a.startswith("WARN") for a in asked), asked
            assert "checked" in tab.status_lbl.text(), tab.status_lbl.text()
            assert tab.bands_tbl.rowCount() == 1 and tab.bands_tbl.item(0, 2).text() == "2000 Hz"
            auto_fit_dialog("cancel")
            tab.write_editor()
            wait_for(lambda: not tab.busy and tab.status_lbl.text() == "Nothing was written.")
            assert len(calls) == 1
            print("OK")
        """)

    def test_fit_dialog_for_a_14_band_editor_eq_on_the_ka15(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            ed = w.eq_editor
            ed.model.reset()
            for i in range(12):
                ed.model.add(60.0 * 1.45 ** i, "PK", 3.0 if i % 2 else -2.5, 2.0)
            plans = auto_fit_dialog("write")
            written = []
            from squigmatch.hwpeq import service
            real = service.write_with_backup
            service.write_with_backup = lambda drv, info, eq, slot: (written.append(eq), real(drv, info, eq, slot))[1]
            tab.select_slot(next(s.id for s in tab.info().slots if s.writable))
            tab.write_editor()
            wait_for(lambda: len(plans) == 1)
            wait_for(lambda: len(written) == 1 and not tab.busy)
            plan = plans[0]
            assert len(plan.device.bands) <= tab.info().profile.max_bands < 12
            assert not plan.exact and plan.reasons
            assert written[0] == plan.device
            dlg = FitDialog(plan, tab.info(), "USER1")
            assert dlg.heading.text().startswith("Fitted to the FiiO KA15") and dlg.windowTitle() == "Write to USER1"
            assert dlg.table.rowCount() == len(plan.device.bands) and not dlg.reasons_lbl.isHidden()
            assert "dB" in dlg.summary.text() and dlg.write_btn.text() == "Write to USER1"
            dlg.editor_btn.click()
            assert dlg.choice == "editor"
            # "Open device version in EQ editor" loads it into the editor and writes nothing
            auto_fit_dialog("editor")
            before = len(written)
            tab.write_editor()
            wait_for(lambda: not tab.busy and "Nothing was written" in tab.status_lbl.text())
            assert len(written) == before
            assert len(w.eq_editor.model.bands) == len(plan.device.bands)
            print("OK")
        """)

    def test_connect_reads_every_slot_hides_missing_ones_and_refresh_reads_again(self):
        self._check("""
            melody = candidate(pid=0x0126, product="SNOWSKY Melody")
            sim = SimFiio(active=161, bands=BANDS, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162})
            for sid in (0, 1, 2, 3, 4, 5, 6, 160, 162):
                sim.saved[sid] = HwEq((HwBand("PK", 500.0 + sid, 1.0, 1.0),), 0.0)
            w, tab, sim = make([entry(melody)], sim=sim)
            loaded(tab)
            # Fast initial connect does not switch audio through other slots
            assert sim.active == 161 and tab.current is not None
            assert set(tab._known(tab.info())) <= {161}
            # Read all slots discovers every slot and hides missing USER4-10
            tab.read_all()
            idle(tab)
            users = [sid for sid, c in tab.slot_cards.items() if tab.info().slot(sid).writable]
            assert sorted(users) == [160, 161, 162], users          # USER4-10 aren't on this unit: hidden
            assert sim.active == 161 and tab.active_slot == 161
            known = tab._known(tab.info())
            assert {160, 161, 162} <= set(known) and known[162][0].bands[0].fc == 662.0
            # the refresh button reads every slot again, even when the device list hasn't changed
            sim.saved[160] = HwEq((HwBand("PK", 4321.0, 2.0, 1.0),), 0.0)
            tab.refresh_btn.click()
            wait_for(lambda: tab._known(tab.info()).get(160, (HwEq(()),))[0].bands[:1] == (HwBand("PK", 4321.0, 2.0, 1.0),))
            idle(tab)
            assert sim.active == 161
            print("OK")
        """)

    def test_clicking_a_slot_shows_its_remembered_eq_and_compare_overlays_it(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            users = [s for s in tab.info().slots if s.writable]
            a, b = users[0], users[1]
            assert tab.active_slot == a.id and tab.selected_id == a.id
            # clicking an unread slot lazily reads that slot and puts the playing one back
            tab.select_slot(b.id)
            idle(tab)
            assert "Last read" in tab.eq_card.caption_lbl.text(), tab.eq_card.caption_lbl.text()
            assert tab.eq_card.title_lbl.text() == "Slot 02 · USER2"
            assert sim.active == a.id, "reading that slot put the playing one back"
            # something is remembered for it: it shows
            from squigmatch.hwpeq import service
            eq = HwEq((HwBand("PK", 3000.0, 4.0, 1.0), HwBand("PK", 200.0, -2.0, 1.0), HwBand("PK", 9000.0, 1.0, 2.0)),
                      -2.0)
            tab._remember(tab.info(), b.id, eq, "written")   # as after a write: cache cleared, cards rebuilt
            tab._fill_slots()
            tab.select_slot(a.id); tab.select_slot(b.id)
            assert tab.empty_overlay.isHidden() and tab.bands_tbl.rowCount() == 3
            assert "Remembered from your write" in tab.eq_card.caption_lbl.text()
            assert tab.tile_bands.value.text() == "3" and "-2.0" in tab.tile_pre.value.text()
            assert tab.slot_cards[b.id].meta_lbl.text().startswith("3 bands")
            assert not tab.slot_cards[b.id].shown_chip.isHidden() and tab.slot_cards[a.id].shown_chip.isHidden()
            # the active slot is drawn dashed behind it; comparing it doesn't draw (or list) it a second time
            visible = lambda: [i for i in tab._over_items if i.isVisible()]
            assert len(visible()) == 1
            tab.slot_cards[a.id].compare_btn.click()
            assert tab.compare == [a.id] and len(visible()) == 1
            assert tab.legend_row.count() == 3  # shown slot, active (dashed), stretch
            tab.slot_cards[a.id].compare_btn.click()
            assert tab.compare == [] and len(visible()) == 1
            # activating reads the device and the slot becomes the live one
            tab.activate(b.id); idle(tab)
            assert tab.active_slot == b.id and not tab.slot_cards[b.id].active_chip.isHidden()
            print("OK")
        """)

    def test_copy_paste_open_in_editor_and_restore(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            auto_fit_dialog("write")
            tab.copy_eq()
            assert tab.clipboard is not None and len(tab.clipboard.bands) == 2
            assert tab.slot_cards[tab.active_slot].paste_btn.isEnabled()
            tab.open_in_editor()
            assert [b.fc for b in w.eq_editor.model.bands] == [100.0, 1000.0]
            ed = w.eq_editor
            ed.model.reset()
            ed.model.add(500.0, "PK", 3.0, 1.0)
            tab.write_editor(); wait_for(lambda: tab.bands_tbl.rowCount() == 1 and not tab.busy)
            tab.paste_eq(); wait_for(lambda: tab.bands_tbl.rowCount() == 2 and not tab.busy)
            assert "checked" in tab.status_lbl.text(), tab.status_lbl.text()
            tab.restore(); idle(tab)
            assert tab.bands_tbl.rowCount() == 1 and "Restored" in tab.status_lbl.text(), tab.status_lbl.text()
            print("OK")
        """)

    def test_eq_switch_turns_the_device_eq_off_and_on(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            assert tab.eq_switch.isChecked() and tab.eq_switch.isEnabled()
            tab.eq_switch.setChecked(False)
            wait_for(lambda: not tab.busy and "off" in tab.status_lbl.text())
            assert tab.active_slot == tab.info().disabled_slot and not tab.eq_switch.isChecked()
            tab.eq_switch.setChecked(True)
            wait_for(lambda: not tab.busy and tab.active_slot != tab.info().disabled_slot)
            assert tab.eq_switch.isChecked()
            print("OK")
        """)

    def test_unsupported_device_shows_reason(self):
        self._check("""
            w, tab, sim = make([entry(UNKNOWN)])
            tab.show_all_chk.setChecked(True)
            wait_for(lambda: tab.device_combo.count() > 0)
            wait_for(lambda: not tab.busy)
            text = tab.device_combo.itemText(0)
            tip = tab.device_combo.itemData(0, 3)
            assert "not supported" in text and "1234:5678" in tip and "Not supported" in tip, (text, tip)
            assert "Not supported" in tab.conn_lbl.text()
            assert not tab.write_btn.isEnabled() and not tab.act_read.isEnabled()
            assert tab.current is None
            print("OK")
        """)

    def test_dump_for_support_works_on_an_unsupported_device(self):
        self._check("""
            from squigmatch.ui import device_tab
            shown = []
            device_tab.DumpDialog.exec = lambda self: shown.append(self.box.toPlainText())
            sim = SimFiio(bands=BANDS)
            w = MainWindow()
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: [entry(UNKNOWN)],
                            open_transport=lambda cand: FakeTransport(sim), poll_ms=0,
                            list_interfaces=lambda vid, pid: [])
            tab.show_all_chk.setChecked(True)
            wait_for(lambda: tab.device_combo.count() > 0)
            wait_for(lambda: not tab.busy)
            assert tab.act_dump.isEnabled() and not tab.act_read.isEnabled()
            tab.dump_for_support()
            wait_for(lambda: shown and not tab.busy)
            assert "1234:5678" in shown[0] and "device dump" in shown[0], shown[0]
            assert sim.log == []     # an unknown vendor id: nothing was sent
            print("OK")
        """)

    def test_non_audio_usb_devices_are_hidden_unless_show_all(self):
        self._check("""
            found = [entry(KA15), entry(RECEIVER)]
            w, tab, sim = make(found)
            loaded(tab)
            assert tab.device_combo.count() == 1 and not tab.show_all_chk.isChecked()
            tab.show_all_chk.setChecked(True)
            wait_for(lambda: tab.device_combo.count() == 2)
            assert "USB Receiver" in tab.device_combo.itemText(1) or "Unknown" in tab.device_combo.itemText(1)
            from squigmatch.ui import ui_settings
            assert ui_settings.load_ui().get("device_show_all_usb") is True
            tab.show_all_chk.setChecked(False)
            wait_for(lambda: tab.device_combo.count() == 1)
            # nothing audio at all: an empty state that offers to show everything
            w2, tab2, _ = make([entry(RECEIVER)])
            tab2.show_all_chk.blockSignals(True); tab2.show_all_chk.setChecked(False); tab2.show_all_chk.blockSignals(False)
            tab2.show_all = False
            tab2.refresh()
            wait_for(lambda: tab2._scanned and not tab2.busy)
            assert tab2.body.currentIndex() == 1 and tab2.device_combo.count() == 0
            assert "No USB DAC with a built-in EQ found" in tab2.empty_page_title.text()
            assert "show all USB devices" in tab2.empty_page_text.text() and not tab2.empty_show_all_btn.isHidden()
            print("OK")
        """)

    def test_hidapi_missing_message_and_device_errors(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            from tests.test_hwpeq_gaia import SimRetro
            w, tab, sim = make([], hid_available=lambda: False)
            tab.refresh(); idle(tab)
            assert "hidapi" in tab.status_lbl.text() and not tab.hid_lbl.isHidden()
            assert tab.device_combo.count() == 0 and tab.refresh_btn.isEnabled()
            # Bluetooth devices still appear when hidapi is missing
            bt_info = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01", connected=True)
            w_bt, tab_bt, _ = make([(bt_windows.candidate(bt_info), bt_info)], sim=SimRetro(), hid_available=lambda: False)
            loaded(tab_bt)
            assert tab_bt.device_combo.count() == 1 and "Retro Nano" in tab_bt.device_combo.itemText(0)
            # Auto-connect read errors show the inline dismissible banner instead of a modal QMessageBox
            shown = []
            QMessageBox.warning = staticmethod(lambda *a, **k: shown.append(a[2]))
            silent = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: [entry(KA15)],
                               open_transport=lambda c: FakeTransport(lambda rid, p: []), poll_ms=0)
            silent.refresh()
            wait_for(lambda: not silent.error_banner.isHidden() and not silent.busy, 60)
            assert not shown, f"modal warning must not pop on auto-read error: {shown}"
            msg = silent.banner_lbl.text().lower()
            assert "device" in msg or "answer" in msg, msg
            assert not silent.banner_retry_btn.isHidden()
            silent.banner_dismiss_btn.click()
            assert silent.error_banner.isHidden()
            print("OK")
        """)

    def test_slot_rename_is_stored_per_device(self):
        self._check("""
            from PyQt6.QtWidgets import QInputDialog
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Jazz", True))
            second = [s for s in tab.info().slots if s.writable][1]
            tab.select_slot(second.id)
            tab.rename()
            assert tab.slot_cards[second.id].name_lbl.text() == "Jazz"
            assert tab.eq_card.title_lbl.text() == "Slot 02 · Jazz" and tab.write_btn.text() == "Write to Jazz"
            from squigmatch.ui import device_tab as dt
            assert dt.load_slot_names()[tab.info().key]
            # the small pencil on another card renames that card
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Rock", True))
            first = [s for s in tab.info().slots if s.writable][0]
            tab.slot_cards[first.id].pencil.click()
            assert tab.slot_cards[first.id].name_lbl.text() == "Rock"
            print("OK")
        """)



    def test_undo_slot_switch_write_and_reset(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            info = tab.info()
            user1, user2 = [s for s in info.slots if s.writable][:2]
            assert tab.active_slot == user1.id and not tab.undo_btn.isEnabled()
            # switching slots: Undo goes back
            tab.activate(user2.id)
            wait_for(lambda: tab.active_slot == user2.id and not tab.busy)
            assert tab.undo_btn.isEnabled() and "USER1" in tab.undo_btn.toolTip(), tab.undo_btn.toolTip()
            tab.undo()
            wait_for(lambda: tab.active_slot == user1.id and not tab.busy)
            assert not tab.undo_btn.isEnabled(), "an undo is not itself recorded"
            # a write: Undo restores the slot's old EQ and the slot that was playing
            before = sim.saved[user1.id]
            ed = w.eq_editor
            ed.model.reset()
            ed.model.add(2000.0, "PK", 4.0, 1.5)
            auto_fit_dialog("write")
            tab.select_slot(user2.id)
            tab.write_editor()
            wait_for(lambda: tab.active_slot == user2.id and not tab.busy and tab.undo_btn.isEnabled())
            written = sim.saved[user2.id]
            assert any(abs(b.gain - 4.0) < 0.05 for b in written.bands)
            tab.undo()
            wait_for(lambda: tab.active_slot == user1.id and not tab.busy)
            assert user2.id not in sim.saved or not any(abs(b.gain - 4.0) < 0.05 for b in sim.saved[user2.id].bands)
            assert sim.saved[user1.id] == before
            # reset to flat, then undo it
            tab.select_slot(user1.id)
            tab.reset_slot()
            wait_for(lambda: not tab.busy and tab.undo_btn.isEnabled())
            assert all(b.gain == 0 for b in sim.saved[user1.id].bands)
            tab.undo()
            wait_for(lambda: not tab.busy and sim.saved[user1.id] == before)
            assert tab.restore_btn.isEnabled()
            print("OK")
        """)

    def test_background_scan_never_disables_controls(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            states = []
            real = tab._sync
            tab._sync = lambda: (states.append(tab.busy), real())
            tab._scan(quiet=True)
            assert tab._scanning and not tab.busy
            wait_for(lambda: not tab._scanning)
            assert not any(states), states
            assert tab.reset_btn.isEnabled() and not tab.write_btn.isEnabled()
            from squigmatch.manual_eq import Band, ManualEq
            tab.eq_editor._replace(ManualEq(bands=[Band("PK", 1000.0, 2.0, 1.0)], preamp=0.0))
            tab.refresh_quick_load()
            assert tab.write_btn.isEnabled()
            print("OK")
        """)

    def test_bluetooth_device_is_listed_read_and_written(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            from tests.test_hwpeq_gaia import SimRetro
            info = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01")
            bt = [(bt_windows.candidate(info), info)]
            retro = SimRetro()
            w = MainWindow()
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: bt,
                            open_transport=lambda cand: FakeTransport(retro), poll_ms=0)
            loaded(tab)
            assert "Retro Nano" in tab.device_combo.itemText(0) and "Bluetooth" in tab.device_combo.itemText(0)
            assert "Bluetooth" in tab.device_report() and "0000:0000" not in tab.device_report()
            assert len(tab.entries) == 1 and tab.current is not None and all(b.gain == 0.0 for b in tab.current.bands)
            ed = w.eq_editor
            ed.model.reset(); ed.model.add(2000.0, "PK", 4.0, 1.5)
            auto_fit_dialog("write")
            tab.send_editor_eq()
            wait_for(lambda: retro.eq_on == 1 and not tab.busy)
            assert retro.params[(1, 2)] == 240 and retro.params[(1, 1)] == 6000, retro.params
            print("OK")
        """)


    def test_quick_load_current_presets_and_recent_sources(self):
        self._check("""
            from PyQt6.QtCore import Qt
            from PyQt6.QtWidgets import QPushButton
            from squigmatch import eq_history, presets, squig
            from squigmatch.dsp import PEQFilter
            from squigmatch.manual_eq import Band, ManualEq
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            auto_fit_dialog("write")

            # 1. Current tab: EQ Editor, Last IEM fit, Last Headphone fit, Clipboard
            w.eq_editor.model.reset()
            w.eq_editor.model.add(1200.0, "PK", 2.5, 1.4)
            w.workspaces[squig.KIND_IEM].base_filters = [PEQFilter("PK", 250.0, 3.0, 1.0)]
            w.workspaces[squig.KIND_HEADPHONE].base_filters = [PEQFilter("PK", 4000.0, -2.0, 1.2)]
            tab.copy_eq()
            tab.refresh_quick_load()
            assert "1 band" in tab.ql_editor_desc.text()
            assert tab.ql_iem_btn.isEnabled() and "1 band" in tab.ql_iem_desc.text() and "1 bands" not in tab.ql_iem_desc.text()
            assert tab.ql_hp_btn.isEnabled() and "1 band" in tab.ql_hp_desc.text() and "1 bands" not in tab.ql_hp_desc.text()
            assert tab.ql_clip_btn.isEnabled() and "2 bands" in tab.ql_clip_desc.text()
            tab.ql_iem_btn.click()
            idle(tab)
            assert any(abs(b.fc - 250.0) < 1 for b in sim.saved[tab.active_slot].bands)

            # 2. Saved Presets tab: favourites starred first, search filters, Write to slot opens FitDialog
            lib = w.eq_editor.presets
            p_norm = lib.save("Beta Neutral", ManualEq([Band("PK", 600.0, 1.5, 1.0)], -1.5))
            p_fav = lib.save("Zulu Bass", ManualEq([Band("LSC", 105.0, 4.0, 0.7)], -4.0))
            lib.set_favourite(p_fav.id, True)
            tab.quick_seg.buttons[1].click()
            assert tab.preset_list.count() == 2
            assert tab.preset_list.item(0).text().startswith("★ Zulu Bass")
            assert tab.preset_list.item(1).text().startswith("Beta Neutral")
            tab.preset_search.setText("Beta")
            assert tab.preset_list.count() == 1 and "Beta Neutral" in tab.preset_list.item(0).text()
            tab.preset_write_btn.click()
            idle(tab)
            assert any(abs(b.fc - 600.0) < 1 for b in sim.saved[tab.active_slot].bands)

            # 3. Recent tab: eq_history populated from match + device writes; one-click Write to slot works
            eq_history.record_eq("Recent Match EQ", {"preamp": -3.0, "bands": [
                {"type": "PK", "fc": 3500.0, "gain": 3.0, "q": 1.5, "enabled": True}
            ]}, source="match", kind="iem")
            tab.quick_seg.buttons[2].click()
            assert tab.recent_list.count() >= 2
            assert tab.recent_list.item(0).data(Qt.ItemDataRole.UserRole).label == "Recent Match EQ"
            row_widget = tab.recent_list.itemWidget(tab.recent_list.item(0))
            row_widget.findChild(QPushButton).click()
            idle(tab)
            assert any(abs(b.fc - 3500.0) < 1 for b in sim.saved[tab.active_slot].bands)
            print("OK")
        """)

    def test_multi_write_undo_stack_and_failed_restore_keeps_entry(self):
        self._check("""
            from squigmatch.hwpeq import service
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            auto_fit_dialog("write")
            users = [s for s in tab.info().slots if s.writable]
            u1, u2 = users[0], users[1]
            orig_u1 = sim.saved[u1.id]
            orig_u2 = HwEq((HwBand("PK", 777.0, -3.0, 1.0),), -1.0)
            sim.saved[u2.id] = orig_u2

            # Write #1 to u1
            w.eq_editor.model.reset(); w.eq_editor.model.add(1111.0, "PK", 2.0, 1.0)
            tab.select_slot(u1.id); idle(tab)
            tab.write_editor(); idle(tab)
            # Write #2 to u2
            w.eq_editor.model.reset(); w.eq_editor.model.add(2222.0, "PK", 4.0, 1.0)
            tab.select_slot(u2.id); idle(tab)
            tab.write_editor(); idle(tab)

            # Undo stack holds exact (backup_path, slot_id, then_slot, label) tuples
            assert len(tab._undo) == 2
            b1_path, s1_id, t1_slot, l1 = tab._undo[0][2]
            b2_path, s2_id, t2_slot, l2 = tab._undo[1][2]
            assert s1_id == u1.id and s2_id == u2.id and b1_path != b2_path

            # If restore fails, undo entry MUST NOT be popped
            from squigmatch.hwpeq.model import DeviceTimeout
            real_restore = service.restore_backup_file
            service.restore_backup_file = lambda *a, **k: (_ for _ in ()).throw(DeviceTimeout("Timed out"))
            tab.undo(); idle(tab)
            assert len(tab._undo) == 2 and tab.undo_btn.isEnabled()

            # Once restore succeeds, undoing twice restores u2 then u1 and shows the restored slot name
            service.restore_backup_file = real_restore
            tab.undo(); idle(tab)
            assert len(tab._undo) == 1 and sim.saved[u2.id] == orig_u2
            assert u2.name in tab.status_lbl.text(), tab.status_lbl.text()
            tab.undo(); idle(tab)
            assert len(tab._undo) == 0 and sim.saved[u1.id] == orig_u1 and not tab.undo_btn.isEnabled()
            assert u1.name in tab.status_lbl.text(), tab.status_lbl.text()
            print("OK")
        """)

    def test_poll_paused_under_modal_and_signature_includes_path(self):
        self._check("""
            from PyQt6.QtWidgets import QDialog
            w, tab, sim = make([entry(KA15)])
            tab.show()
            loaded(tab)
            scans = []
            tab._scan = lambda quiet=True: scans.append(quiet)
            dlg = QDialog(tab)
            dlg.setModal(True)
            dlg.show()
            app.processEvents()
            assert QApplication.activeModalWidget() is dlg
            tab._poll()
            assert scans == [], f"poll must pause while modal widget is open, got {scans}"
            dlg.close()
            app.processEvents()
            tab._poll()
            assert scans == [True]
            # _signature includes cand.path so USB unplug/replug refreshes entries
            import dataclasses
            c1 = dataclasses.replace(candidate(), path="usb-path-1")
            c2 = dataclasses.replace(candidate(), path="usb-path-2")
            assert tab._signature([entry(c1)]) != tab._signature([entry(c2)])
            print("OK")
        """)

    def test_offline_bluetooth_device_never_auto_reads_and_shows_connect_button(self):
        self._check("""
            from squigmatch.hwpeq import bluetooth, bt_windows
            from squigmatch.hwpeq.model import DeviceTimeout
            from squigmatch.ui.device_tab import plain_error
            from tests.test_hwpeq_gaia import SimRetro
            assert "cable" not in plain_error(DeviceTimeout("timeout"), bluetooth=True).lower()
            assert "cable" in plain_error(DeviceTimeout("timeout"), bluetooth=False).lower()

            off_info = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01", connected=False)
            bt = [(bt_windows.candidate(off_info), off_info)]
            opened = []
            retro = SimRetro()
            w = MainWindow()
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: bt,
                            open_transport=lambda cand: (opened.append(cand.path), FakeTransport(retro))[1],
                            poll_ms=0)
            tab.refresh()
            wait_for(lambda: tab.device_combo.count() == 1 and not tab.busy)
            assert "BT Paired (offline)" in tab.conn_lbl.text()
            assert not opened, f"offline BT device must never auto-read: {opened}"
            assert not tab.connect_read_btn.isHidden() and tab.connect_read_btn.text() == "Connect"
            assert tab.current is None
            # Explicit Connect reads active slot
            tab.connect_read_btn.click()
            wait_for(lambda: tab.current is not None and not tab.busy)
            assert len(opened) == 1 and tab.connect_read_btn.isHidden()

            # Stock GAIA v3 BTR17 (can_disable=False) disables eq_switch with clear tooltip
            from squigmatch.hwpeq import gaia3
            btr = gaia3.make_info("bt:112233445566", "FIIO BTR17", "11:22:33:44:55:66")
            btr.params["connected"] = True
            assert btr.params.get("can_disable") is False
            tab._update_conn(btr)
            tab.entries = [(bt_windows.candidate(btr), btr)]
            tab.device_combo.blockSignals(True); tab.device_combo.clear(); tab.device_combo.addItem(btr.model); tab.device_combo.setCurrentIndex(0); tab.device_combo.blockSignals(False)
            tab.active_slot = btr.slots[0].id
            tab._sync()
            assert not tab.eq_switch.isEnabled() and "can't turn EQ off" in tab.eq_switch.toolTip()
            print("OK")
        """)

    def test_slot_action_row_and_more_menu_diagnostics_only(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            for b in (tab.open_editor_btn, tab.copy_btn, tab.paste_btn, tab.reset_btn, tab.undo_btn, tab.restore_btn):
                assert b.parentWidget() is tab.eq_card, b.text()
            menu_texts = [a.text() for a in tab.more_btn.menu().actions() if not a.isSeparator()]
            assert menu_texts == [
                "Read all slots again",
                "Show all USB devices",
                "Copy device report",
                "Dump for support…",
            ], menu_texts
            print("OK")
        """)

    def test_packet_lock_and_no_off_gui_thread_calls(self):
        self._check("""
            import threading
            from squigmatch.hwpeq.driver import driver_for
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            assert hasattr(tab, "_pkt_lock")
            main_thread = threading.current_thread()
            orig_info = tab.info
            orig_slot_label = tab.slot_label
            off_thread_calls = []

            def guarded_info():
                if threading.current_thread() is not main_thread:
                    off_thread_calls.append(("info", threading.current_thread().name))
                return orig_info()

            def guarded_slot_label(info, slot_id):
                if threading.current_thread() is not main_thread:
                    off_thread_calls.append(("slot_label", threading.current_thread().name))
                return orig_slot_label(info, slot_id)

            tab.info = guarded_info
            tab.slot_label = guarded_slot_label
            tab._dac = {"filter": 0}
            tab._fill_dac({"filter": 0})

            # Trigger activate (including failure path), _write, and _set_dac
            tab.activate(8); idle(tab)
            w.eq_editor.model.reset(); w.eq_editor.model.add(1000.0, "PK", 2.0, 1.0)
            auto_fit_dialog("cancel")
            tab._write(w.eq_editor.model, "EQ editor"); idle(tab)
            # _set_dac calls drv.set_dac_setting; stub it on FiioDriver briefly or catch DeviceUnsupported cleanly
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            tab._set_dac("filter", 1); idle(tab)
            assert off_thread_calls == [], off_thread_calls
            # device_report is safe under _pkt_lock
            assert "FiiO KA15" in tab.device_report()
            print("OK")
        """)

    def test_ka15_poll_keeps_resolved_bank_and_restore_to_disabled_slot_skips_read_eq(self):
        self._check("""
            from squigmatch.hwpeq import fiio
            ka_info = identify(KA15)
            sim = SimFiio(active=160, present={0, 1, 2, 3, 4, 5, 6, 10, 160, 161, 162, 240}, bands=BANDS, pregain=-3.0)
            for sid in (161, 162):
                sim.saved[sid] = HwEq(tuple(BANDS), -1.0)
            w = MainWindow()
            tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: [(KA15, identify(KA15))],
                            open_transport=lambda cand: FakeTransport(sim), poll_ms=0)
            loaded(tab)
            assert [s.id for s in tab.info().slots if s.writable] == [160, 161, 162]
            # Polling with a fresh unresolved KA15 entry must NOT revert back to 7..9
            changed = tab._set_devices([(KA15, identify(KA15))], quiet=True)
            assert changed is False
            assert [s.id for s in tab.info().slots if s.writable] == [160, 161, 162]
            off = tab.info().disabled_slot
            assert off == 240, off  # newer-firmware USERS_B bank uses alt_off

            # Write while EQ is off, then undo (restore(..., then_slot=disabled_slot)) -> read_eq must NOT be called when EQ is off
            tab.set_enabled(False); idle(tab)
            assert tab.active_slot == off
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            auto_fit_dialog("write")
            tab.select_slot(160); idle(tab)
            w.eq_editor.model.reset(); w.eq_editor.model.add(1500.0, "PK", 3.0, 1.0)
            tab.write_editor(); idle(tab)
            assert tab.active_slot == 160

            read_eq_when_off = []
            orig_read_eq = fiio.FiioDriver.read_eq
            def checked_read_eq(self):
                if sim.active == off:
                    read_eq_when_off.append(sim.active)
                return orig_read_eq(self)
            fiio.FiioDriver.read_eq = checked_read_eq
            tab.undo(); idle(tab)
            assert tab.active_slot == off
            assert read_eq_when_off == [], read_eq_when_off
            print("OK")
        """)

    def test_paste_and_recent_preserve_pregain_unread_guard_and_verified_history(self):
        self._check("""
            from PyQt6.QtCore import Qt
            from squigmatch import eq_history
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QMessageBox.warning = staticmethod(lambda *a, **k: None)

            # 1. Unread slot guard: select unread slot 8 -> copy/edit disabled & no silent copy/open of slot 7
            tab._known_cache = None
            tab.selected_id = 8
            tab._sync()
            assert not tab.copy_btn.isEnabled() and not tab.open_editor_btn.isEnabled()
            tab.clipboard = None
            tab.copy_eq()
            assert tab.clipboard is None
            w.eq_editor.model.reset()
            tab.open_in_editor()
            assert len(w.eq_editor.model.bands) == 0

            # 2. _eq_for_fit preserves positive pregain & LPQ/HPQ/BP/AP
            hw_fit = tab._eq_for_fit({
                "preamp": 2.0,
                "bands": [{"type": "LPQ", "fc": 9000.0, "gain": 0.0, "q": 0.7, "enabled": True}],
            })
            assert isinstance(hw_fit, HwEq) and hw_fit.pregain == 2.0 and hw_fit.bands[0].type == "LPQ"

            # 3. paste_eq preserves clipboard.pregain (even stronger cut than bands alone need)
            tab.selected_id = 7
            tab._sync()
            tab.clipboard = HwEq((HwBand("PK", 1000.0, -2.0, 1.0),), -6.0)
            plans = auto_fit_dialog("write")
            tab.paste_eq(); idle(tab)
            assert plans[-1].device.pregain == -6.0
            assert sim.saved[7].pregain == -6.0

            # 4. History recorded ONLY when verified, strips prior " -> ", and stores pregain
            before_len = len(eq_history.load_history())
            sim.tamper = lambda eq: HwEq(eq.bands, 0.0)   # force verify mismatch
            w.eq_editor.model.reset(); w.eq_editor.model.add(1000.0, "PK", 2.0, 1.0)
            tab.write_editor(); idle(tab)
            assert len(eq_history.load_history()) == before_len

            sim.tamper = None
            tab._do_write(HwEq((HwBand("PK", 1200.0, 2.0, 1.0),), -3.0), tab.info().slot(7),
                         what="My EQ → Old DAC (USER2)")
            idle(tab)
            latest = eq_history.load_history()[0]
            assert latest.label == "My EQ → FiiO KA15 (USER1)", latest.label
            assert latest.eq["preamp"] == -3.0

            # 5. Nit checks: read-only write_btn text, preset selection preserved, banner dismiss styling, min width 0
            tab.selected_id = 0
            tab._sync()
            assert tab.write_btn.text() == "Write to slot"
            assert tab.banner_dismiss_btn.objectName() == "errorBannerDismiss"
            assert tab.ql_iem_desc.minimumWidth() == 0

            lib = w.eq_editor.presets
            p1 = lib.save("Alpha", w.eq_editor.model)
            p2 = lib.save("Omega", w.eq_editor.model)
            tab._populate_presets_list(reload_disk=True)
            tab.preset_list.setCurrentRow(1)
            assert tab.preset_list.currentItem().data(Qt.ItemDataRole.UserRole).id == p2.id
            tab.refresh_quick_load()
            assert tab.preset_list.currentItem().data(Qt.ItemDataRole.UserRole).id == p2.id

            # _read_done when info is None does not crash
            tab.entries = []
            tab.device_combo.clear()
            tab._read_done({"slot": None, "eq": HwEq(()), "dac": {}})
            print("OK")
        """)


if __name__ == "__main__":
    unittest.main()


class OpenDeviceTests(unittest.TestCase):
    def test_every_operation_opens_a_fresh_transport(self):
        # Regression: the lru_cache of hid_installed had slid onto open_device, so the second operation on a
        # device got the transport the first one had already closed.
        from unittest import mock
        from squigmatch.hwpeq.discovery import UsbCandidate
        from squigmatch.ui import device_tab
        cand = UsbCandidate(0x2972, 0x0104, "FiiO KA15", "FiiO", "", "path", 0, 0xFF00)
        with mock.patch.object(device_tab, "HidapiTransport", side_effect=lambda path: object()):
            self.assertIsNot(device_tab.open_device(cand), device_tab.open_device(cand))
        self.assertFalse(hasattr(device_tab.open_device, "cache_info"))
        self.assertTrue(hasattr(device_tab.hid_installed, "cache_info"))
