# Device EQ Overhaul Plan (USB + Bluetooth, Windows + Android)

**Created:** 2026-12-14  
**Goal:** Make Device EQ rock-solid, fast, and smooth over both USB and Bluetooth on Windows and Android, verify all five physical test devices end-to-end, and restructure the Device EQ page so common actions and saved/recent EQs are front-and-centre instead of buried in `More ▾`.

---

## Hardware Test Matrix (Devices on Hand)

| Device | Transports to Test | Current Status & Known Focus Areas |
|---|---|---|
| **FiiO BTR11** | Bluetooth | Currently unsupported/ignored (`bluetooth.py` marks generic `BTR*` as unsupported audio). Probe Classic RFCOMM SDP + BLE GATT to see what protocol/UUIDs it exposes. |
| **FiiO SnowSky Retro Nano** | USB + Bluetooth (BLE GAIA v1) | Combo USB+BT handling, `SilentStream` keep-awake & error reporting, BLE connection pooling (avoid ~10-cycle bricking), volatile band memory, `read_eq()` pad stripping, `off=11` check. |
| **FiiO BTR17** | USB + Bluetooth (SPP GAIA v3) | Verify USB protocol (`0x0088`), dual `"GAIA"` RFCOMM channels (11 & 12) fallback, USB-vs-BT PEQ clobber protection (BT is gains-only), probe vendor feature `0x66`, EQ-off switch accuracy. |
| **FiiO KA15** | USB (FiiO `0x0104`) | Fixed 10-band slots (`fill_bands` / `_kept_count()`), whole-dB pre-gain truncation quirk, slot switching smoothness. |
| **TRN Black Pearl** | USB (WalkPlay `3302:43E8`) | `v1` (`TTGK TE-C`) vs `v2` (`BLACK PEARL`, `shelf_q_scale: 1.41`) identification, pre-gain/DAC retries, `hwDac` 2 s timeout avoidance, `copy0` collision guard. |

---

## Phased Execution Plan

### Phase 0 — Live Hardware Test & Diagnostics Harness (`tools/hw_test.py`)
- Build `tools/hw_test.py` (`list`, `probe-bt <query>`, `test <query> [--mode usb|bt|all] [--roundtrip] [--slot <id>]`), writing JSON traces to `logs/hw_tests/`.
- Run baseline read-only `list` and `probe-bt` / `test` captures against each physical device as it is connected.

### Phase 1 — Transport, Discovery & Connection Stability (Windows first, then Android)
- **USB HID:**
  - Descriptor-aware report length & Report ID 0 handling in `squigmatch/hwpeq/transport.py` (`HidapiTransport`), non-blocking `_drain()` (`read(0)` without `max(..., 1)`), surface `self._dev.error()` and wrap mid-transfer `OSError`/`ValueError` into `DeviceError`.
  - Include `cand.path` in `device_tab.py:_signature()` so unplug/replug re-enumeration refreshes `self.entries`.
  - Capture `usage` and descriptor output-report info in `discovery.py`; never gate Bluetooth discovery on `hid_installed()`.
- **Bluetooth (Windows `bt_windows.py` / `bluetooth.py` / `discovery.py`):**
  - Separate *paired* from *connected / reachable*: check `ConnectionStatus` (and fast bounded connect) instead of labelling powered-off devices `"● Connected"` and hanging ~80–118 s on `read_all()`.
  - Keep Classic vs LE pairings distinct so Classic-only devices aren't probed as BLE and dual-MAC chips don't duplicate broken entries.
  - Discard dead `_Pool` leases on `DeviceTimeout` and on remote disconnect (`disconnected_callback` / EOF in `_read_loop`); move `make()` safely so concurrent `acquire()` calls don't leak transports.
  - Make `SilentStream` thread-safe against `discovery.audio_output_names()` (`sd._terminate()`/`_initialize()` race), start it only after BLE connects, and surface `SilentStream.error`.
  - Add BTR11 support if `probe-bt` reveals GAIA or FiiO protocol over BT; otherwise give a clear diagnostic reason.
  - Correlate combo USB + BT devices (same physical hardware plugged in via USB and paired via BT) so USB takes priority or warns clearly, and backups/slot names can share/link cleanly.

### Phase 2 — Protocol Driver Hardening & Hardware Verification
- **FiiO (`fiio.py`):** Slice `parse_reply()` by `payload[5]`; fix `_checked` CRC false-latching; persist `_resume_slot` in `service` across per-op driver instances; handle `K13 R2R` `switch_cmd` state; add `WAIT_SAVE` / reconnect handling for JA11; add wall-clock deadline to `_await()`; fix `_find_model()` PID matching for `0x0A12` (`Oak Nano` / `Retro Nano`).
- **WalkPlay (`walkplay.py`):** Add `resend=` retries on pre-gain & DAC settings reads; guard `copy0` when band 0 == band 1; validate `preamp_read_only` before FitDialog confirmation; reverse `hs_via_ls_preamp` on read-back; clamp `band_payload()` `fc` consistently with `biquad_ints()`.
- **KT Micro (`ktmicro.py`):** Quantize `pad_band()` consistently under `freq_scale`/`peak_q_scale`; prevent double frequency halving.
- **GAIA v1 (`gaia1.py`):** Strip trailing unused `FACTORY_BANDS` pads on `read_eq()`; support `TYPE_BYPASS = 0` on write; clean error when `SilentStream` fails.
- **GAIA v3 (`gaia3.py`):** Validate check byte & vendor ID; fall back across multiple `"GAIA"` RFCOMM channels (11 & 12); protect USB-written custom PEQ from being overwritten by BT gains-only writes; fix `disabled_slot` UI switch state when EQ-off isn't supported over BT.
- Re-run `tools/hw_test.py test --roundtrip` on all 5 physical devices and promote verified entries in `devices/catalogue-v2.json`.

### Phase 3 — Device EQ UX Restructuring & Quick-Load (Windows first, then Android)
- **Restructure the Device EQ page (promote buried `More ▾` actions):**
  - **Top bar:** Device selector + connection status + Refresh + Undo + Restore backup + EQ on/off switch + compact **More ▾** (diagnostics only: *Copy device report*, *Dump for support…*, *Show all USB devices*).
  - **Quick-Load ("Load EQ to slot") panel / bar:** Directly visible selector & one-click actions to load **Saved Presets** (from `presets.py`), **Recent Fits / Matches** (persisted history of recent IEM/headphone matches & editor EQs), **Current EQ Editor**, **Last IEM / Headphone Fit**, or **Clipboard** — making it effortless to push saved or past EQs onto a connected DAC.
  - **Selected Slot Card:** Promote **Edit in EQ editor**, **Copy EQ**, **Paste EQ**, and **Reset to flat** directly onto the slot card header/actions instead of hiding them in `More ▾`.
- **Smoothness & Data Integrity:**
  - Read the active slot first on connect, skip known `missing_slots`, stream per-slot progress, pause 2 s `_poll()` while any modal dialog is open, replace blocking `QMessageBox` auto-read error popups with an inline dismissible banner + Retry.
  - Fix multi-write Undo (target specific backup path + pop on success), atomic temp-file + `os.replace` backups, and restoring original slot if pre-write backup read fails.

### Phase 4 — Android Parity (`android/.../device/` & `squigmatch_mobile/bridge.py`)
- **USB HID:** Descriptor-aware report length & Report ID 0 handling in `HidFraming.kt`/`UsbHidTransport.kt`, `SET_REPORT` report ID prefix, `alternateSetting` matching, `singleTop` USB intent handling, clear `autoRead` on detach, standalone Read button, surface permission denial.
- **Bluetooth:** Add pooled BT transport + pooled `SilencePlayer` (with `WakeLock` protection during active ops), guard `g !== gatt` in `BleGaiaTransport.kt`, negotiate MTU, check `WRITE_TYPE` & pairing status `5`/`15`, match `"GAIA"` SDP service name + bounded connect timeout in `SppGaiaTransport.kt`, check `0x03` in `GaiaFrameSplitter`, handle BT state/bond broadcasts.
- **Bridge & ViewModel:** Fix `_hw_eq_json()` in `bridge.py` so `LPQ`/`HPQ`/`BP`/`AP`, >12 bands, and positive pre-gain are preserved losslessly; remove duplicate `readInto()` + `hwDac()` re-reads after `hwWrite`/`hwRestore`/`hwSelect`/`hwEnable`; serialize `onDeviceSelected`/`readAll`/`prepare` cleanly; fix `ChartCard` when EQ is off (`disabledSlot`).
- **UI Parity:** Apply the restructured Device EQ layout (promoted slot actions, diagnostics-only `More`, Quick-Load for Saved Presets & Recent Matches/EQs). Verify on physical Android phone via ADB.

### Phase 5 — Diagnostics, Regression Tests & Oversight Review
- Upgrade `probe.suggest()` to schema-2 (`catalogue-v2.json`) and add Bluetooth GATT/SDP diagnostic dumps.
- Add Python + Kotlin regression tests for every bug fixed, run full suites + builds, and run a `Pro` oversight review.
