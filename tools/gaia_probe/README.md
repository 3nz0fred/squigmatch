# GAIA-over-BLE probe (FiiO Bluetooth PEQ research)

Throwaway test scripts used on 2026-12-05 against a FiiO Retro Nano from Windows. These are not part of the app.
See `docs/plans/fiio-bluetooth-peq.md` section 10 for the results. Needs `py -3.10 -m pip install bleak winrt-Windows.Devices.Bluetooth.Rfcomm winrt-Windows.Devices.Enumeration winrt-Windows.Networking sounddevice`.

- `sdp.py MAC` lists the classic RFCOMM services and the LE GATT services (read-only).
- `pair2.py MAC` does an LE pairing. Put the device in pairing mode first.
- `silence.py SECONDS DEVICE_INDEX` streams silence. The DSP must be running for EQ reads and writes (otherwise status 06).
- `gaia.py` is the client: `Gaia.cmd`, `get_param(band, field)`, `set_param(band, field, raw, recalc)`, and `session()` with retries.
- `t1.py` takes a snapshot. `t2.py` runs single writes. `t3.py` writes and verifies a full 10-band fit. `t4.py` probes the master gain.
- `snapshot_before.json` is the Retro Nano's state before any writes.
