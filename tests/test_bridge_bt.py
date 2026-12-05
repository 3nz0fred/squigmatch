"""Bluetooth routing in the Android bridge: hw_identify_bt and _hw_info for infos with "bt"/"address".

squigmatch.hwpeq.bluetooth is written in parallel; when it isn't there yet a stand-in module is used, and when it is
its identify_bluetooth is replaced by a stub, so these tests check only the bridge's own routing."""
import importlib
import json
import sys
import types
import unittest
from unittest import mock

from squigmatch.devices import DeviceProfile
from squigmatch.hwpeq.model import DeviceInfo, Slot


def _info(name, address, bt="ble", supported=True, needs_audio=True):
    key = "bt:" + address.replace(":", "").lower()
    slots = (Slot(1, "USER1", True),) if supported else ()
    return DeviceInfo(
        key=key, vid=0, pid=0, product=name, family="gaia1" if supported else "unsupported", model=name,
        profile=DeviceProfile(name, max_bands=10 if supported else 0), types=("PK",) if supported else (),
        slots=slots, disabled_slot=None, pregain_range=(-10.0, 0.0), note="a note",
        params={"bt": bt, "address": address, "needs_audio": needs_audio, "gaia": 1} if supported else {})


def _stub(name, address):
    if "retro" in name.lower():
        return _info(name, address)
    if "btr17" in name.lower():
        return _info(name, address, bt="spp", needs_audio=False)
    if "btr11" in name.lower():
        return _info(name, address, supported=False)
    return None


class BluetoothBridgeTests(unittest.TestCase):
    def setUp(self):
        try:
            self.mod = importlib.import_module("squigmatch.hwpeq.bluetooth")
            patcher = mock.patch.object(self.mod, "identify_bluetooth", _stub)
        except ImportError:
            self.mod = types.ModuleType("squigmatch.hwpeq.bluetooth")
            self.mod.identify_bluetooth = _stub
            patcher = mock.patch.dict(sys.modules, {"squigmatch.hwpeq.bluetooth": self.mod})
        patcher.start()
        self.addCleanup(patcher.stop)
        from squigmatch_mobile import bridge
        self.bridge = bridge

    def test_identify_bt_ble(self):
        d = json.loads(self.bridge.hw_identify_bt("FiiO Retro Nano", "40:ED:98:1D:47:BF"))
        self.assertEqual((d["bt"], d["address"], d["needs_audio"]), ("ble", "40:ED:98:1D:47:BF", True))
        self.assertEqual((d["vid"], d["pid"], d["family"]), (0, 0, "gaia1"))
        self.assertTrue(d["supported"])
        self.assertEqual(d["key"], "bt:40ed981d47bf")

    def test_identify_bt_spp(self):
        d = json.loads(self.bridge.hw_identify_bt("FiiO BTR17", "AA:BB:CC:DD:EE:FF"))
        self.assertEqual((d["bt"], d["needs_audio"]), ("spp", False))

    def test_identify_bt_unsupported_keeps_note(self):
        d = json.loads(self.bridge.hw_identify_bt("FiiO BTR11", "11:22:33:44:55:66"))
        self.assertFalse(d["supported"])
        self.assertEqual(d["note"], "a note")

    def test_identify_bt_not_fiio_is_null(self):
        self.assertEqual(self.bridge.hw_identify_bt("JBL Flip 5", "11:22:33:44:55:66"), "null")

    def test_info_routes_through_identify_bluetooth(self):
        raw = self.bridge.hw_identify_bt("FiiO Retro Nano", "40:ED:98:1D:47:BF")
        info = self.bridge._hw_info(raw)
        self.assertEqual(info.key, "bt:40ed981d47bf")
        self.assertEqual(info.params["bt"], "ble")

    def test_usb_info_never_goes_to_bluetooth(self):
        with mock.patch.object(self.mod, "identify_bluetooth", side_effect=AssertionError("USB device")):
            info = self.bridge._hw_info({"vid": 0x1234, "pid": 0x5678, "product": "Mystery"})
        self.assertFalse(info.supported)

    def test_unknown_bt_info_is_an_error(self):
        with self.assertRaises(ValueError):
            self.bridge._hw_info({"vid": 0, "pid": 0, "product": "JBL", "bt": "ble", "address": "00:11:22:33:44:55"})


if __name__ == "__main__":
    unittest.main()
