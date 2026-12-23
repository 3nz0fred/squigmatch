# GAIA-over-BLE probe (FiiO Bluetooth PEQ research)

Throwaway test scripts used on 2026-12-05 against a FiiO Retro Nano from Windows. These are not part of the app.
See `docs/plans/fiio-bluetooth-peq.md` section 10 for the results. Needs `py -3.10 -m pip install bleak winrt-Windows.Devices.Bluetooth.Rfcomm winrt-Windows.Devices.Enumeration winrt-Windows.Networking sounddevice`.

- `sdp.py MAC` lists the classic RFCOMM services and the LE GATT services (read-only).
- `pair2.py MAC` does an LE pairing. Put the device in pairing mode first.
- `silence.py SECONDS DEVICE_NAME` streams silence (part of the output device's name, WASAPI). The DSP must be running for EQ reads and writes (otherwise status 06).
- `gaia.py` is the client: `Gaia.cmd`, `get_param(band, field)`, `set_param(band, field, raw, recalc)`, and `session()` with retries.
- `t1.py` takes a snapshot. `t2.py` runs single writes. `t3.py` writes and verifies a full 10-band fit. `t4.py` probes the master gain.
- `snapshot_before.json` is the Retro Nano's state before any writes.
- `scan.py` scans for BLE devices. `sppinfo.py MAC` shows the serial port records.
- `t5.py` reads the EQ back, `t6.py` sets the master gain to -10 dB, `t10.py` turns the user EQ off and reads it back.
- `gaia_spp.py` is the client for classic serial (BTR17); `t7.py` and `t8.py` read with it, `t9.py` writes band gains.
- `pair2.py`, `sppinfo.py`, `t7.py`, `t8.py` and `t9.py` take the address without colons. Scripts that write change the device.
