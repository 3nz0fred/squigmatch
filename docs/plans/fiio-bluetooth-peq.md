# FiiO Bluetooth PEQ: feasibility research

**Superseded:** Bluetooth PEQ for the Retro Nano and BTR17 is built (9.1.0); see [device-peq.md](../device-peq.md).

Date: 2026-12-05. Research only; no code changed. Everything not tied to a URL is marked INFERRED.

## 1. Verdict

**Possible: yes, in principle. Ready to build: no.** The Bluetooth PEQ command set for the user's BTR17, BTR11 and BTR5 (2021) is **not published anywhere I could find**. It has to be captured from the user's own devices with an Android HCI snoop log (section 8) before any driver is written.

- Reading and writing FiiO PEQ over Bluetooth works. FiiO's own docs say BTR17 Bluetooth PEQ is set only in FiiO Control, and an open-source project already does EQ over BLE on the FiiO EH11/EH13.
- That working protocol is **not** the USB one, and it is for a different product line. The BTR family's wire protocol is unknown.
- Confidence:
  - Bluetooth PEQ is technically doable on both platforms: **high**.
  - The BTR5 (2021) and BTR17 protocols can be captured and reproduced by someone with the devices: **medium-high**.
  - The BTR11: **medium**. Whether the BTR11 exposes PEQ at all is unconfirmed.
  - Reusing the existing USB `AA 0A`/`BB 0B` packets unchanged over Bluetooth: **low**. See section 3.
- KA15 and Melody are USB-only dongles with no Bluetooth radio. They are already covered by the USB driver and are out of scope here.

## 2. Evidence

| # | Finding | Source |
|---|---|---|
| E1 | BTR17 has two PEQ routes. Bluetooth PEQ is "set only in the FiiO Control app" on a phone. USB PEQ works from the phone app over USB, or from FiiO's web PEQ page with WebHID on a computer. The page doesn't say whether Bluetooth and USB can be used at once. | https://fiio.com/newsinfo/977153.html |
| E2 | BTR17 uses a Qualcomm QCC5181 (Bluetooth 5.4, LE Audio capable) with an XMOS XU316 USB chip and a 10-band PEQ. | https://fiio.com/BTR17 |
| E3 | BTR11 uses a **BES2700** (Bestechnic) Bluetooth chip, Bluetooth 5.3. The product page does not mention EQ or FiiO Control. | https://fiio.com/BTR11 |
| E4 | BTR5 product page: CSR8675 chip, Bluetooth 5.0, "10-band equalizer" adjustable in an app, and "does not work for LDAC". The page is not clearly the 2021 revision. | https://fiio.com/BTR5 |
| E5 | The FiiO Control App Store listing says EQ and settings "may vary" by Bluetooth and DAC chip, and lists BTR5, BTR3, Q5 and others. Release notes mention BT11, BTR13, BTR17 and a BTR7 firmware that added "PEQ filter type" editing. BTR11 is not named. | https://apps.apple.com/gb/app/fiio-control/id1485988916 |
| E6 | devicePEQ has a FiiO **BLE GATT** handler (`fiioBleHandler.js`) for EH11/EH13 and a FiiO **SPP** handler (`fiioSppSerialHandler.js`), both using the same `F1 10 ... FF` frame. It is licensed 0BSD. | https://github.com/jeromeof/devicePEQ (files under `devicePEQ/`); GATT UUIDs in https://raw.githubusercontent.com/jeromeof/devicePEQ/master/devicePEQ/bluetoothBleDeviceConfig.js; index in https://raw.githubusercontent.com/jeromeof/devicePEQ/master/devicePEQ/index.md |
| E7 | devicePEQ's `fiioUsbSerialHandler.js` (FiiO USB DSP devices over a serial port) uses the **same `AA 0A` / `BB 0B` ... `EE` frame and command numbers 0x15-0x1A as the USB HID path**. So FiiO does reuse one command protocol across USB HID and USB serial. | https://raw.githubusercontent.com/jeromeof/devicePEQ/master/devicePEQ/fiioUsbSerialHandler.js |
| E8 | Hypfer/fiio-bta30-protocol documents the **BTA30** BLE protocol (CSR8675). It uses the CSR GAIA GATT service. There is no EQ and no encryption or handshake beyond subscribing to notifications first. WTFPL licence. | https://github.com/Hypfer/fiio-bta30-protocol |
| E9 | The Pragmatic Audio web test page confirms EH11/EH13 over Web Bluetooth with read `CMD 03 0D` and write `CMD 13 0D`. | https://www.pragmaticaudio.com/bluetooth/devicePEQTest.html |
| E10 | An App Store user reports that FiiO Control settings are stored in the DAC itself, so EQ carries over to other hosts. A Head-Fi poster reports EQ-not-stored problems with the BTR15 over PC USB in UAC 2.0 mode, fixed by downgrading the app. Neither is confirmed for the user's models. | https://www.head-fi.org/threads/fiio-btr15-btr5-2021-btr5-bluetooth-dac-and-headphone-amplifier-discussion-impressions-thread.918298/post-17930395 |
| E11 | Searches for BTR5, BTR7 or BTR17 BLE UUIDs, "fiio control protocol" and "fiio btr5 ble" found **no** published or reverse-engineered protocol. No Home Assistant, ESPHome or Gadgetbridge integration was found. | (negative result across several searches) |

## 3. Protocol findings

### 3a. The existing SquigMatch USB protocol (from `squigmatch/hwpeq/fiio.py`)

- Frame: SET is `AA 0A 00 00 <cmd> <len> <data> 00 EE`. GET is `BB 0B 00 00 <cmd> <len> <data> 00 EE`.
- Reply: `BB 0B 00 <seq> <cmd> <len> <data> <crc8-maxim> EE`.
- Commands:
  - 0x15 band: index, gain (int16, dB x10), freq (uint16), Q (uint16, x100), type.
  - 0x16 slot.
  - 0x17 pre-gain.
  - 0x18 band count.
  - 0x19 / 0x21 save.
  - 0x1A on/off.
- There is no authentication. Packets are sent through the HID report `report_id` (7, or 1/2 on some models).

### 3b. Known FiiO Bluetooth protocols

**Family A: EH11/EH13 headphones over BLE** (E6, E9). Only this one is documented.

- Service `00001100-04a5-1000-1000-40ed981a04a5`.
- TX characteristic `00001101-04a5-1000-1000-40ed981a04a5` (write). EH11 uses write-without-response; EH13 uses write-with-response.
- RX characteristic `00001102-04a5-1000-1000-40ed981a04a5` (notify). The handler assumes notifications are already enabled. A real client must enable them.
- Frame: `F1 10 <len16 BE, total length> <cmd1> <cmd2> <payload> FF`. The trailing `FF` is not checked.
- Handshake (optional, errors ignored): `F1 10 00 08 00 02 01 FF`.
- Read EQ: `F1 10 00 0A 03 0D 01 00 09 FF`.
  - The reply is 80 bytes: a 9-byte header, then 10 bands of 7 bytes, then `FF`.
  - Each band is gain int16 (dB x10), freq uint16, Q uint16 (x100), type byte (0 peaking, 1 low shelf, 2 high shelf; the comments also mention 3 low-pass and 4 high-pass).
- Write one band: `F1 10 00 11 13 0D 01 <i> <i> <gain> <freq> <Q> <type> FF` (17 bytes), with a 50 ms pause between bands.
- Battery is `00 03`. EQ on/off read is `03 01`. Enable write `13 01` is unconfirmed.
- There is only one custom slot (no preset slots) and a gain range of +/-20 dB.
- No encryption or handshake is needed (E6).

**Family B: BTA30 (E8).** The service is `00001100-d102-11e1-9b23-00025b00a5a5`, the CSR GAIA service. Command characteristic is `...1101...`, response (notify) is `...1102...`, data is `...1103...`.

- The frame is a 20-bit magic `0x000A0` plus a 12-bit command id (`00 0A 04 3D` is a GET).
- No EQ commands are documented.
- INFERRED: any FiiO device on a CSR8675 (the BTR5 chip, E4) may use this same GAIA service, because FiiO built the BTA30 on the same chip family.

**What is unknown (nothing public):**
- The BTR17, BTR11 and BTR5 (2021) GATT services and packets.
- Whether the BTR17 (Qualcomm QCC5181, a GAIA-capable chip family) uses the GAIA/CSR service layout (INFERRED, plausible).
- Whether the BTR11 (BES2700) uses a Bestechnic custom service or the EH11-style `04a5` service. Unknown.
- Whether the BTR family uses BLE GATT or Classic SPP/RFCOMM. Both exist on FiiO devices (EH11 offers both with the same frame, E6). Capture will tell.

### 3c. Is the Bluetooth command set the same as USB?

- FiiO reuses one frame between USB HID and USB serial (E7).
- The one documented BLE family uses a different frame (`F1 10 ... FF`, E6).
- The BTR family is unknown. Do not assume the USB packets work over Bluetooth until a capture shows it.
- INFERRED: the BTR17 BLE PEQ is probably closer to the EH11 style or a new variant, because FiiO's phone app is a single codebase with per-model protocol handlers.

**Encryption/auth:** none found in any documented FiiO Bluetooth protocol (E6, E8). The app and device only need the OS-level Bluetooth pairing. Unknown for the BTRs.

## 4. Per-model table

| Model | BT chip | PEQ over Bluetooth in FiiO Control | PEQ over USB | Public protocol | Notes |
|---|---|---|---|---|---|
| BTR17 | QCC5181 (E2) | **Yes**, phone app only (E1) | Yes, HID. Already in `fiio.py`, slot ids unconfirmed on hardware. | None | 10 bands. The USB driver already covers it. |
| BTR11 | BES2700 (E3) | **Unconfirmed**. Not named in release notes (E5). The existing code treats it as Bluetooth-only (`BT_ONLY_TOKENS`). | None known | None | Capture first to see whether the app even offers EQ. |
| BTR5 (2021) | CSR8675 (E4) | **Yes** (a 10-band EQ is advertised, E4; the app lists BTR5, E5) | None known | None | If it follows the BTA30 pattern, GAIA over BLE (INFERRED). |
| BTR13, BTR15, BTR7, BTR3 | various | Yes per release notes (E5) for BTR13/BTR7; not verified for others | BTR13/BTR17 yes (devicePEQ) | None | Not owned by the user; not tested. |
| EH11 / EH13 (headphones) | n/a | Yes | n/a | **Yes**, `F1 10` over BLE and SPP (E6) | The only documented FiiO Bluetooth EQ. Not owned. |
| BTA30 | CSR8675 | No EQ in the documented protocol (E8) | n/a | GAIA over BLE (E8) | Useful as a template for the transport, not for EQ. |
| KA15, Melody | none | n/a | Yes, already supported | USB only | Out of scope. |

Whether Bluetooth control works while the device is connected to a PC over USB is unconfirmed (E1 is silent). See section 8 and the open questions.

## 5. Implementation plan

### Phase 0: capture (user, about 1 hour; blocks everything)
Follow section 8 for each of BTR17, BTR5 (2021) and BTR11. Output is a `.pcapng` per device plus a text note of which action was done when. The user can send these in; they contain no personal data beyond Bluetooth addresses (see the privacy note in section 8).

### Phase 1: protocol document and golden packets
- Write `docs/device-protocols-research.md` section 1b. Document service and characteristic UUIDs, frame, commands, the checksum if any, and the read and write sequences.
- Create golden-packet fixtures from the capture, in the style of the existing `tests/test_hwpeq_fiio.py`. Do not copy FiiO's app code, only record observed packets from the user's own devices.

### Phase 2: transport design (Python, `squigmatch/hwpeq/`)
The `Transport` protocol today is `write(report_id, payload)`, `read(timeout_ms) -> (report_id, payload) | None`, `close()`. A Bluetooth link has no report id, so keep the protocol unchanged and use a fixed id of 0:

- `BleTransport` (new, in a new file such as `bt_transport.py`):
  - `write()` sends the bytes to the TX characteristic, splitting at the negotiated MTU minus 3.
  - `read()` returns notification data from a queue as `(0, bytes)`.
  - It reassembles by the length field when the frame has one (EH11 style).
  - It extends `PacketLog` so "Copy device report" works.
- On Windows use **`bleak`** (WinRT backend). Run a private asyncio loop in a worker thread and expose the blocking API above. Import it lazily, like `hidapi`.
- `RfcommTransport` only if the capture shows Classic SPP. Windows can use `socket.AF_BTH` with `BTPROTO_RFCOMM` (stdlib), or a COM port that Windows creates for a paired device.
- Discovery (`discovery.py`, `registry.py`): add a `BtCandidate` next to `UsbCandidate`: name, address, service UUIDs. Match on name (`FiiO BTR17` and so on) and the advertised service UUID. Pairing and a device chooser live in the UI. Keep the `unsupported()` BT-only note for the BTR5 and BTR11 until the driver ships.
- Drivers: a new `FiioBtDriver` (new file `fiio_bt.py`) built on the same `Driver` base. Reuse the existing helpers (`encode_gain`, `encode_freq`, `encode_q`, type tables, `HwBand`/`HwEq`) where the capture shows the same field encodings. Keep the `FiioDriver` untouched.

### Phase 3: Android
- Kotlin `BluetoothGatt` wrapper that implements the same Transport contract as the existing Kotlin-backed USB one: connect, `discoverServices`, request MTU (up to 247), enable notifications by writing the CCCD descriptor, queue writes (Android allows one outstanding GATT write at a time) and deliver notifications to `read()`.
- Permissions:
  - API 31 and up: `BLUETOOTH_CONNECT` and `BLUETOOTH_SCAN`. Declare `neverForLocation` on SCAN if no beacons are used.
  - API 30 and below: `BLUETOOTH`, `BLUETOOTH_ADMIN`, and `ACCESS_FINE_LOCATION` for scanning.
  - Prefer connecting by address from the already paired (bonded) device list, which needs no scan in the common case.
- Classic SPP, if needed: `BluetoothDevice.createRfcommSocketToServiceRecord(uuid)` with the SPP UUID `00001101-0000-1000-8000-00805F9B34FB` (or the vendor UUID found in the capture).
- Gotcha: a device that is currently streaming audio to the phone over A2DP usually still accepts a separate GATT connection (INFERRED; FiiO Control does exactly this). Confirm during capture.

### Phase 4: Windows
- `bleak` over WinRT. The device must be paired in Windows settings first for most BLE audio devices, and GATT access to an audio-class device may be limited by the OS (INFERRED, test).
- Real-world constraint: if the BTR is connected to the PC over USB, its Bluetooth radio may be in a different mode or switched off. Test whether BLE stays advertising in USB mode.
- Fallback: for the BTR17, USB HID already works; Bluetooth is mainly useful for the BTR5 and BTR11 (no USB PEQ) and for phone-only use.

### Phase 5: tests
- Unit tests using `FakeTransport` with golden packets from the capture: read EQ (all bands), write band, pre-gain, save, switch preset, ack and error replies, framing across multiple notification chunks, length/CRC validation.
- A `FakeBleTransport` test that splits a reply across two notifications and checks reassembly.
- Hardware verification on the user's three devices before marking any model `verified`.

### Risks
- The protocol is proprietary and may change with firmware updates; FiiO Control and device firmware are not versioned together publicly.
- A wrong write could leave a device with a broken EQ (recoverable with a factory EQ reset in FiiO Control). Never send reset commands until their meaning is confirmed; write only after a successful read.
- BTR5 (2021) is old hardware (CSR8675); the EQ may be a fixed graphic EQ rather than parametric (E4 says "10-band equalizer"), so SquigMatch might have to map PEQ onto fixed bands or refuse. Unknown until captured.
- Windows BLE can be flaky with audio devices already connected to the PC (INFERRED).
- Simultaneous phone-control and PC-USB use is unconfirmed (E1).
- Legal: see section 8.

## 6. Reusable code and licences

| Source | Licence | Usable? |
|---|---|---|
| devicePEQ (jeromeof) | 0BSD | Yes. Only EH11/EH13 packets; credit anyway. https://github.com/jeromeof/devicePEQ |
| Hypfer/fiio-bta30-protocol | WTFPL | Yes. Documentation of the BTA30, no EQ. https://github.com/Hypfer/fiio-bta30-protocol |
| FiiO Control app / FiiO web tool code | Proprietary | Do not copy. Only observe packets. |

## 7. Not found
No GitHub project, forum thread or gist documents the BTR5, BTR11 or BTR17 Bluetooth PEQ commands (E11). The pragmaticaudio.com page mentions a `FIIO_EH11_BLE_PROTOCOL.md` in the devicePEQ repository (E6 names it), but I could not retrieve it; it is only about EH11.

## 8. Capture guide (HCI snoop log on Android)

Done on the user's own device, for interoperability with hardware they own. In many jurisdictions (for example EU Directive 2009/24/EC art. 6 and US DMCA 1201(f)) reverse engineering for interoperability is permitted. FiiO's app terms were not reviewed; capturing your own device's traffic does not modify the app. Do not publish FiiO's firmware or app binaries.

Setup:
1. Android: Settings, About phone, tap Build number 7 times to enable Developer options.
2. Developer options, **Enable Bluetooth HCI snoop log** (set to **Enabled** or "Full" on newer Android). Toggle Bluetooth off and on again. Note the time.
3. Pair the BTR with the phone. Install FiiO Control. Do **one device per capture file** if possible.

Actions in FiiO Control (note the order, the app screen and the approximate time of each):
1. Open the app and let it connect (captures the handshake and version read). Wait about 10 seconds.
2. Open the Equalizer screen (captures the read of the current EQ).
3. Change **one** band's gain only (for example band 3 from 0 to +3 dB). Wait 5 seconds.
4. Change the same band's frequency, then its Q, then its filter type (if offered). One change at a time, 5 seconds apart.
5. Change the **pre-gain**.
6. **Save** (or leave the screen and return, if there is no save button).
7. Switch preset (user 1, user 2, factory preset), then EQ off, then EQ on.
8. Close the app, reopen it and open the EQ screen again (this shows the read after a restart).

Retrieve the log:
- `adb bugreport` and extract `FS/data/misc/bluetooth/logs/btsnoop_hci.log` from the zip (location varies by phone), or `adb pull /data/misc/bluetooth/logs/btsnoop_hci.log` on rooted phones.
- Samsung and some others: dial `*#9900#` and use "Copy to SD card (include CP Ramdump)", or find `btsnoop_hci.log` in the `Android/data/...` folder; vendor paths differ.
- Send the file for each device. Remove the log when done. It contains the Bluetooth addresses and names of nearby paired devices.

Analyse in Wireshark (free):
1. Open the file. Filter `btatt` for BLE GATT or `btspp`/`btrfcomm` for Classic.
2. Find the BTR's address (filter `bthci_evt` for connection events, or `btatt.opcode == 0x10` for service discovery). **Service UUIDs** are in "Read By Group Type Response".
3. Look for **Write Request/Command** (opcode 0x12/0x52) to a handle and **Handle Value Notification** (0x1B) back. The handle that gets writes is TX; the one that sends notifications and gets a CCCD write (`0x0100`) is RX.
4. Compare packets before and after each single change. The bytes that differ are the field. Check whether the length byte and a trailing check byte change too (checksum, CRC-8 or CRC-16, or a sum).
5. Compare to the known frames: `F1 10 ... FF` (EH11), the GAIA `00 0A ...` frame (BTA30) and `AA 0A`/`BB 0B ... EE` (USB). The first bytes of the write tell which family it is.
6. For Classic, filter `btrfcomm` and note the RFCOMM channel and the SDP service UUID.

What to record: service UUID, TX/RX UUIDs, write type (with or without response), MTU, frame header, length semantics, checksum, command ids for each action, the read-all-bands reply layout, how a save or preset change is acknowledged.

## 9. Open questions for the user
1. Which of BTR17, BTR5 (2021) and BTR11 matter most? The BTR17 already has USB PEQ, so the Bluetooth work mainly helps the BTR5 and BTR11.
2. Are you willing to take the three captures (about 20 minutes each)? Which Android phone and Android version do you use?
3. Does your BTR5 (2021) and BTR11 show a 10-band **parametric** editor (frequency, gain, Q) or only a fixed-frequency graphic EQ in FiiO Control? This decides whether SquigMatch can write a PEQ at all.
4. Should Windows support be included, or Android first? (Android is the main use case for Bluetooth-only devices.)
5. Can FiiO Control control the BTR5/BTR17 while the BTR is attached to a PC over USB? Test this and tell me; it decides whether the Windows plan has any value beyond a Bluetooth-only use.
6. Is the Bluetooth driver acceptable as an experimental, write-after-read-only feature (marked "unverified" until your hardware tests pass)?

## 10. Hardware result: Retro Nano on Windows (2026-12-05)

The first real device test was done from the PC with `bleak` 3.1.0 (WinRT). Only read (GET) commands were sent; nothing was written.

- **Device:** FiiO Retro Nano, Qualcomm/CSR chip (BT vendor id 0x000A; USB `0A12:4007`).
- **Pairing:** the classic audio pairing is not enough. Control writes fail with *Insufficient Authentication* until the LE side is paired as well. This needed the device in pairing mode, then a WinRT custom pairing (ConfirmOnly, Encryption).
- **Transport:** the standard Qualcomm GAIA GATT service `00001100-d102-11e1-9b23-00025b00a5a5`.
  - Command (write) `...1101...`; response (notify) `...1102...`.
  - Subscribe to `...1102...` first.
- **Frame:** `00 0A` (vendor) + 16-bit command + payload. The reply is `00 0A` + (command | 0x8000) + status byte + payload. Status codes follow `gaia.h`: 00 OK, 01 not supported, 05 invalid parameter, 06 incorrect state.
- **API:** `GET_API_VERSION 0x0300` returns protocol 1, API 2.5. `GET_APPLICATION_VERSION 0x0304` succeeds. The BTA30-style FiiO command `0x0418` returns status 05.
- **EQ commands** (from the CSR ADK `gaia.h`, e.g. github.com/stephen-kun/csr8670 `src/lib/gaia/gaia.h`; encoding from Qualcomm GAIA Control `CustomEqualizerGaiaManager.java`):
  - `GET_EQ_CONTROL 0x0294` (preset/bank) returned 1.
  - `GET_USER_EQ_CONTROL 0x02A0` (user EQ on/off) returned 0. User EQ was off at the time.
  - `GET_USER_EQ_PARAMETER 0x029A`, payload `01, (band<<4)|field`.
    - Fields: 0 = filter type (13 = parametric), 1 = frequency (raw/3 Hz), 2 = gain (signed raw/60 dB), 3 = Q (raw/4096).
    - The reply payload is status, id hi, id lo, value (big-endian u16/s16).
  - `SET_USER_EQ_PARAMETER 0x021A`, payload `01, id, value(2), recalc(1 = apply live)`. `SET_USER_EQ_CONTROL 0x0220`. **Not yet sent.**
- **Read back:** 10 bands, all parametric (filter 13), at 32/64/125/250/500/1k/2k/4k/8k/16k Hz, 0 dB, Q 0.707–0.710. This is a flat user bank with a real parametric layout, so SquigMatch fits can be written as-is (frequency, gain and Q per band).
- **Unclear:** the master gain query (band 0, field 1) echoed id `01 03` and value `0xF600` (-42.7 dB if read as gain). Its meaning is unconfirmed.

### 10b. Write tests (user approved; the user will reset the device afterwards)
- **The DSP must be running.** EQ reads and writes return status 06 (INCORRECT_STATE) unless audio is streaming to the device. The very first reads worked only because audio happened to be playing then. Streaming silence is enough (`silence.py`). A driver must keep a silent stream open while it reads or writes, or tell the user to press play.
- **Single writes** (`SET_USER_EQ_PARAMETER 0x021A`, recalc 1) all return status 00. Read back:
  - +3 dB reads back as 178 raw (+2.97 dB);
  - 150 Hz reads back as 448 raw (149.3 Hz);
  - Q 2.0 is exact.

  The DSP rounds slightly down.
- **Full fit:** a 10-band fit with LS2 (10), 8× PEQ (13) and HS2 (11) took **40 writes in 8.4 s**, all status 00. All filter types read back correctly. Worst errors were 0.63% frequency, 0.033 dB gain and 0.0001 Q.
- **`SET_USER_EQ_CONTROL 0x0220 [1]`** returns 00, and `0x02A0` then reads 1 (user EQ on).
- **`SET_USER_EQ_GROUP_PARAMETER 0x021B`** with `count(2) + n×(id(2), value(2)) + recalc` returned 05 (invalid parameter). The layout is wrong or the command isn't supported here. Single writes are fast enough.
- **Band 0 (master gain) is unclear.** Reading field 0 or 2 echoes id `01 02` with value 0. Reading field 1 or 3 echoes id `01 03` with value `0xF600`. Writing it was not tested, because the LE link became unreachable first.
- **Firmware hazards:**
  - Reading a nonexistent band 11 dropped the LE connection. It recovered in about 30 s. Never address bands above the count.
  - Connections often fail in the first seconds. Use retries and a ~1.5 s settle after connecting.
  - After about 10 connect/disconnect cycles, the LE side went UNREACHABLE while classic audio stayed connected. It needs a power cycle. A driver should hold one connection rather than reconnect per operation.
- **Final state:** user EQ switched back off (as before), bands flat (factory defaults after the power cycle), master gain -9.97 dB (was -10.0).

### 10c. Retro Nano, after a power cycle
- **Persistence:** the user-EQ on/off flag survived the power cycle. The band values did **not**: they returned to factory flat, even though they were written more than 15 minutes earlier. A driver must re-send the EQ after each power-on (or FiiO uses a save command that only a phone capture would show).
- **Master gain** (band 0, field 1) is the preamp. It is **written in 1/60 dB but read back in 1/256 dB**: write -2600 reads -11088, both -42.7 dB. The factory value is `0xF600` read = **-10.0 dB**. Writing -600 reads back -9.97 dB. Field 3 writes are rejected (05). The reply always echoes id `01 03` for band 0.
- **Windows:** after a reconnect, bleak needs `winrt=dict(use_cached_services=False)` or it can't find the GAIA characteristics. Audio endpoints are renumbered after a reconnect, so pick the silence-stream device by name.

### 10d. BTR17: GAIA v3 over classic serial (RFCOMM)
- **Transport:** two SPP records (RFCOMM channels 11 and 12), both with service name **"GAIA"**. LE advertises (FiiO manufacturer id 0x04A5), but the LE GATT was unreachable from this PC. SPP works without any extra pairing.
- **Frame:** `FF 03 flags len` + vendor(2) + command(2) + payload, with vendor **0x001D** (Qualcomm v3). The command is `feature<<9 | type<<7 | pdu`; type 0 = command, 2 = response (e.g. `0x0A05` becomes `0x0B05`), 3 = error.
  - A v1 `GET_API_VERSION` with vendor 0x000A still answers (protocol 3, API 3.1).
- **Features** (core `get_supported_features 0x0001`): 0x66 v1 (vendor-specific, very likely FiiO), 0x0D v1, 5 music processing v1, 6 DFU v2, 7 handset service v1, 0 core v5.
- **Music processing** (feature 5; ids from the QCC514x ADK `music_processing_gaia_plugin.h`):
  - `get_eq_state 0x0A00` returns 0.
  - `get_available_eq_presets 0x0A01` returns 7 sets: 0, 1, 2, 3, 8, 9, 0x3F.
  - `get_eq_set 0x0A02` returns **0x3F (the user set)**.
  - `get_user_set_number_of_bands 0x0A04` returns **10**.
  - `get_user_eq_set_configuration 0x0A05 [start, end]` (0-based) returns start, end, then 7 bytes per band: freq u16 (Hz×3), Q u16 (×4096), type u8 (13 = PEQ), gain s16 (dB×60). The encoding is identical to the Retro Nano. The bands are 32 Hz…16 kHz, Q 0.710, flat.
  - `set_user_eq_set_configuration 0x0A06 [start, end, gain s16 × n]` sets **gains only**. A single band and all 10 bands both read back exactly, with no rounding. It works **without audio streaming**. Restored to flat.
- **Frequency, Q and filter type are not settable** through the stock Qualcomm v3 command. FiiO Control does full PEQ on the BTR17, so that most likely goes through FiiO's feature 0x66, which is undocumented. It needs a phone capture (section 8). Over USB, the existing HID driver already does full PEQ on the BTR17.

### 10e. BTR11
- Classic audio connects, but there are **no RFCOMM serial records, no LE device at its address, and no LE adverts** (a 12 s scan found the Retro Nano and BTR17 with mfr 0x04A5, but not the BTR11).
- So there is no Bluetooth control channel to work with. This matches FiiO's release notes not listing it. Confirm on the phone whether FiiO Control offers EQ for it at all.

### 10f. What this means for SquigMatch
| Device | Read EQ | Write EQ | Transport | Caveats |
|---|---|---|---|---|
| Retro Nano (CSR, GAIA v1) | Yes | **Full PEQ** (type, freq, gain, Q, preamp) | BLE GATT, LE pairing needed | Audio must be streaming; EQ lost at power-off; fragile LE link; never ask beyond band 10 |
| BTR17 (QCC, GAIA v3) | Yes (full PEQ) | **Gains only** (fixed 10 bands) via the stock command; full PEQ is in FiiO feature 0x66 (unknown) | Classic SPP "GAIA" | Full PEQ needs a capture or the USB driver |
| BTR11 (BES) | No channel found | No | n/a | Check FiiO Control |

**Still to check:**
1. Whether FiiO Control shows the values SquigMatch wrote, and whether it re-sends the EQ to the Retro Nano on connect (which would explain the lost bands).
2. The BTR17's FiiO feature 0x66 (full PEQ over Bluetooth): needs an HCI snoop capture of FiiO Control.
3. The BTR11: does FiiO Control offer EQ for it at all?
