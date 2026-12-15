"""Live hardware diagnostic & test harness for SquigMatch Device EQ (USB + Windows Bluetooth).

Read-only by default. Use --roundtrip only when you want to test a backup-guarded write/verify/restore cycle.

Usage:
    py -3.10 tools/hw_test.py list
    py -3.10 tools/hw_test.py probe-bt "BTR11"
    py -3.10 tools/hw_test.py test "KA15" --mode usb
    py -3.10 tools/hw_test.py test "Retro Nano" --mode all --roundtrip
"""
from __future__ import annotations

import argparse
import asyncio
import datetime as dt
import json
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from squigmatch.hwpeq import (  # noqa: E402
    bluetooth,
    bt_windows,
    discovery,
    probe,
    registry,
    service,
    transport,
)
from squigmatch.hwpeq.model import DeviceError, HwBand, HwEq  # noqa: E402
from squigmatch.hwpeq.driver import driver_for  # noqa: E402

LOG_DIR = ROOT / "logs" / "hw_tests"


def _save_log(cmd: str, payload: dict) -> Path:
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    ts = dt.datetime.now().strftime("%Y%m%d_%H%M%S")
    path = LOG_DIR / f"{ts}_{cmd}.json"
    path.write_text(json.dumps(payload, indent=2, default=str), encoding="utf-8")
    return path


def _usb_snapshot() -> list[dict]:
    try:
        import hid
    except ImportError:
        return [{"error": "hidapi (hid) is not installed"}]

    rows = []
    for raw in hid.enumerate():
        vid = int(raw.get("vendor_id", 0) or 0)
        pid = int(raw.get("product_id", 0) or 0)
        prod = (raw.get("product_string") or "").strip()
        mfg = (raw.get("manufacturer_string") or "").strip()
        ser = (raw.get("serial_number") or "").strip()
        up = int(raw.get("usage_page", 0) or 0)
        usage = int(raw.get("usage", 0) or 0)
        iface = int(raw.get("interface_number", -1) if raw.get("interface_number") is not None else -1)
        path_raw = raw.get("path")
        path_str = path_raw.decode("utf-8", "replace") if isinstance(path_raw, (bytes, bytearray)) else str(path_raw or "")
        cand = discovery.UsbCandidate(vid, pid, prod, mfg, ser, path_str, iface, up)
        ident = registry.identify(cand)
        item: dict = {
            "vid_pid": f"{vid:04X}:{pid:04X}",
            "product": prod,
            "manufacturer": mfg,
            "serial": ser,
            "interface": iface,
            "usage_page": f"0x{up:04X}",
            "usage": f"0x{usage:04X}",
            "identified": None if ident is None else {
                "family": ident.family,
                "model": ident.model,
                "supported": ident.supported,
                "reason": getattr(ident, "note", "") or getattr(ident, "reason", ""),
                "key": ident.key,
            },
            "path": path_str,
        }
        # Read-only HID report descriptor inspection if vendor/audio-ish or identified
        if up >= 0xFF00 or ident is not None:
            try:
                dev = hid.device()
                dev.open_path(path_raw)
                try:
                    if hasattr(dev, "get_report_descriptor"):
                        desc = bytes(dev.get_report_descriptor() or b"")
                        item["descriptor_bytes"] = len(desc)
                        item["reports"] = probe.parse_report_descriptor(desc)
                finally:
                    dev.close()
            except Exception as e:  # noqa: BLE001
                item["descriptor_error"] = str(e)
        rows.append(item)
    return rows


async def _bt_snapshot_async() -> list[dict]:
    if not bt_windows.available():
        return [{"error": "winrt / bleak Bluetooth packages not available"}]
    from winrt.windows.devices.bluetooth import (
        BluetoothConnectionStatus,
        BluetoothDevice,
        BluetoothLEDevice,
    )
    from winrt.windows.devices.enumeration import DeviceInformation

    by_mac: dict[str, dict] = {}
    for kind, selector, opener in (
        ("classic", BluetoothDevice.get_device_selector_from_pairing_state(True), BluetoothDevice.from_id_async),
        ("le", BluetoothLEDevice.get_device_selector_from_pairing_state(True), BluetoothLEDevice.from_id_async),
    ):
        infos = await DeviceInformation.find_all_async_aqs_filter(selector)
        for d in infos:
            did = str(d.id)
            name = str(d.name or "")
            mac = ""
            if ":" in did:
                tail = did.split("-")[-1] if "-" in did else did
                if len(tail) == 17 and tail.count(":") == 5:
                    mac = tail.upper()
            entry = by_mac.setdefault(f"{kind}:{mac or did}", {
                "kind": kind,
                "name": name,
                "address": mac,
                "device_id": did,
                "connected": None,
                "identified": None,
            })
            try:
                dev = await opener(did)
                if dev is not None:
                    entry["connected"] = dev.connection_status == BluetoothConnectionStatus.CONNECTED
                    if hasattr(dev, "close"):
                        dev.close()
            except Exception as e:  # noqa: BLE001
                entry["status_error"] = str(e)
            if name and mac:
                ident = bluetooth.identify_bluetooth(name, mac)
                if ident is not None:
                    entry["identified"] = {
                        "family": ident.family,
                        "model": ident.model,
                        "supported": ident.supported,
                        "reason": getattr(ident, "note", "") or getattr(ident, "reason", ""),
                        "params": ident.params,
                    }
    return list(by_mac.values())


def cmd_list() -> int:
    usb = _usb_snapshot()
    bt = asyncio.run(_bt_snapshot_async())
    payload = {"usb": usb, "bluetooth": bt}
    log_path = _save_log("list", payload)

    print("=== USB HID Devices ===")
    for u in usb:
        if "error" in u:
            print(" ", u["error"])
            continue
        id_s = "unmatched"
        if u["identified"]:
            i = u["identified"]
            id_s = f"{i['family']} | {i['model']} ({'OK' if i['supported'] else i['reason']})"
        rep_s = f" | reports={len(u['reports'])}" if "reports" in u else ""
        print(f"  {u['vid_pid']} if={u['interface']:2d} up={u['usage_page']} usage={u['usage']} | {u['product'] or '(no name)'} -> {id_s}{rep_s}")

    print("\n=== Paired Bluetooth Devices ===")
    for b in bt:
        if "error" in b:
            print(" ", b["error"])
            continue
        conn = "CONNECTED" if b["connected"] else ("offline" if b["connected"] is False else "unknown")
        id_s = "unmatched"
        if b["identified"]:
            i = b["identified"]
            id_s = f"{i['family']} | {i['model']} ({'OK' if i['supported'] else i['reason']})"
        print(f"  [{b['kind']:7s}] {b['address'] or '?':17s} {conn:9s} | {b['name'] or '(no name)'} -> {id_s}")

    print(f"\nSaved JSON log: {log_path}")
    return 0


async def _probe_bt_async(query: str) -> dict:
    from bleak import BleakClient
    from winrt.windows.devices.bluetooth import BluetoothConnectionStatus, BluetoothDevice, BluetoothLEDevice
    from winrt.windows.devices.enumeration import DeviceInformation

    q = query.lower()
    out: dict = {"query": query, "classic": [], "le": []}

    for d in await DeviceInformation.find_all_async_aqs_filter(BluetoothDevice.get_device_selector_from_pairing_state(True)):
        name = str(d.name or "")
        did = str(d.id)
        if q not in name.lower() and q not in did.lower():
            continue
        rec: dict = {"name": name, "device_id": did, "rfcomm_services": []}
        try:
            dev = await BluetoothDevice.from_id_async(did)
            if dev is not None:
                rec["connected"] = dev.connection_status == BluetoothConnectionStatus.CONNECTED
                res = await dev.get_rfcomm_services_async()
                for svc in res.services:
                    sname = ""
                    try:
                        from winrt.windows.storage.streams import DataReader
                        attrs = await svc.get_sdp_raw_attributes_async()
                        if 0x0100 in attrs:
                            buf = attrs[0x0100]
                            dr = DataReader.from_buffer(buf)
                            raw = bytes(dr.read_byte() for _ in range(buf.length))
                            if len(raw) >= 2 and raw[0] == 0x25:
                                sname = raw[2:].decode("utf-8", "replace")
                    except Exception:
                        pass
                    rec["rfcomm_services"].append({
                        "uuid": str(svc.service_id.uuid),
                        "connection_service_name": str(getattr(svc, "connection_service_name", "")),
                        "sdp_name": sname,
                    })
                    if hasattr(svc, "close"):
                        svc.close()
                if hasattr(dev, "close"):
                    dev.close()
        except Exception as e:  # noqa: BLE001
            rec["error"] = str(e)
        out["classic"].append(rec)

    for d in await DeviceInformation.find_all_async_aqs_filter(BluetoothLEDevice.get_device_selector_from_pairing_state(True)):
        name = str(d.name or "")
        did = str(d.id)
        if q not in name.lower() and q not in did.lower():
            continue
        rec = {"name": name, "device_id": did, "gatt_services": []}
        addr = did.split("-")[-1].upper() if "-" in did else ""
        try:
            le_dev = await BluetoothLEDevice.from_id_async(did)
            if le_dev is not None:
                rec["connected"] = le_dev.connection_status == BluetoothConnectionStatus.CONNECTED
                if hasattr(le_dev, "close"):
                    le_dev.close()
            if addr and addr.count(":") == 5:
                async with BleakClient(addr, timeout=15.0) as client:
                    for s in client.services:
                        chars = []
                        for c in s.characteristics:
                            chars.append({
                                "uuid": str(c.uuid),
                                "properties": list(c.properties),
                            })
                        rec["gatt_services"].append({"uuid": str(s.uuid), "characteristics": chars})
        except Exception as e:  # noqa: BLE001
            rec["error"] = str(e)
        out["le"].append(rec)
    return out


def cmd_probe_bt(query: str) -> int:
    if not bt_windows.available():
        print("Error: winrt / bleak not available")
        return 1
    data = asyncio.run(_probe_bt_async(query))
    log_path = _save_log("probe_bt", data)
    print(json.dumps(data, indent=2))
    print(f"\nSaved JSON log: {log_path}")
    return 0


def _matching_entries(query: str, mode: str) -> list[tuple]:
    q = query.lower()
    entries = []
    if mode in ("usb", "all"):
        entries.extend(discovery.list_desktop())
    if mode in ("bt", "all"):
        entries.extend(bt_windows.list_bluetooth(force=True))
    return [
        (cand, info)
        for cand, info in entries
        if q in info.model.lower() or q in info.family.lower() or q in cand.product.lower() or q in cand.serial.lower()
    ]


def cmd_test(query: str, mode: str, roundtrip: bool, slot_arg: str | None) -> int:
    matches = _matching_entries(query, mode)
    if not matches:
        print(f"No matching devices found for query={query!r}, mode={mode}")
        return 1
    results = []
    for cand, info in matches:
        rec: dict = {
            "model": info.model,
            "family": info.family,
            "key": info.key,
            "supported": info.supported,
            "reason": getattr(info, "note", "") or getattr(info, "reason", ""),
            "path": cand.path,
        }
        if not info.supported:
            results.append(rec)
            continue
        t0 = time.perf_counter()
        tr = None
        try:
            tr = bt_windows.open_transport(cand) if bt_windows.is_bluetooth(cand) else transport.HidapiTransport(cand.path)
            rec["open_s"] = round(time.perf_counter() - t0, 3)
            drv = driver_for(info, tr)
            t1 = time.perf_counter()
            all_res = service.read_all_slots(drv, info)
            info = all_res.get("info", info)
            rec["read_all_s"] = round(time.perf_counter() - t1, 3)
            rec["active_slot"] = all_res["slot"]
            rec["missing_slots"] = sorted(all_res["missing"])
            rec["slots_read"] = {str(k): {"bands": len(v.bands), "pregain": v.pregain} for k, v in all_res["eqs"].items()}
            try:
                rec["dac_settings"] = drv.dac_settings()
            except Exception as e:  # noqa: BLE001
                rec["dac_settings_error"] = str(e)

            if roundtrip:
                target_slot = None
                if slot_arg is not None:
                    target_slot = next((s for s in info.slots if str(s.id) == slot_arg or s.name.lower() == slot_arg.lower()), None)
                else:
                    target_slot = next((s for s in info.slots if s.writable and s.id not in all_res["missing"]), None)
                if target_slot is None:
                    rec["roundtrip_error"] = "no writable slot found"
                else:
                    test_eq = HwEq(bands=(HwBand("PK", 1000.0, 0.5, 1.41),), pregain=0.0)
                    t2 = time.perf_counter()
                    w_res = service.write_with_backup(drv, info, test_eq, target_slot.id)
                    rec["roundtrip_write_s"] = round(time.perf_counter() - t2, 3)
                    rec["roundtrip_write_verified"] = w_res.get("verified")
                    rec["roundtrip_write_diffs"] = w_res.get("diffs")
                    t3 = time.perf_counter()
                    r_res = service.restore_last_backup(drv, info)
                    rec["roundtrip_restore_s"] = round(time.perf_counter() - t3, 3)
                    rec["roundtrip_restored_slot"] = r_res.get("slot")
                    rec["roundtrip_restore_verified"] = r_res.get("verified")
        except (DeviceError, OSError, Exception) as e:  # noqa: BLE001
            rec["error"] = f"{type(e).__name__}: {e}"
        finally:
            if tr is not None:
                try:
                    rec["packets"] = transport.packet_report(tr)
                    tr.close()
                except Exception:
                    pass
        results.append(rec)

    log_path = _save_log("test", {"query": query, "mode": mode, "results": results})
    print(json.dumps(results, indent=2, default=str))
    print(f"\nSaved JSON log: {log_path}")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="Live Device EQ hardware test & diagnostic harness")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("list", help="List all USB HID and paired Bluetooth devices")
    p_bt = sub.add_parser("probe-bt", help="Read-only SDP + GATT probe for a paired Bluetooth device")
    p_bt.add_argument("query", help="Name or MAC substring (e.g. BTR11, Retro Nano, BTR17)")
    p_t = sub.add_parser("test", help="Test read (and optional backup-guarded roundtrip) on matching devices")
    p_t.add_argument("query", help="Model, family, or product substring")
    p_t.add_argument("--mode", choices=("usb", "bt", "all"), default="all")
    p_t.add_argument("--roundtrip", action="store_true", help="Run backup -> test write -> verify -> restore")
    p_t.add_argument("--slot", default=None, help="Writable slot id or name for --roundtrip")
    args = ap.parse_args()
    if args.cmd == "list":
        return cmd_list()
    if args.cmd == "probe-bt":
        return cmd_probe_bt(args.query)
    return cmd_test(args.query, args.mode, args.roundtrip, args.slot)


if __name__ == "__main__":
    raise SystemExit(main())
