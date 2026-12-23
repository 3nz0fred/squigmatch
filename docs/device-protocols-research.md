# Hardware PEQ USB protocols: research for SquigMatch

Research date: 2026-12-02. No code in any repo was changed. All sources were read from local shallow clones.

These notes were written before the drivers. For what SquigMatch supports now, see [device-peq.md](device-peq.md).

Primary sources (both read in full where relevant):

| Source | URL | Commit read | Licence |
|---|---|---|---|
| devicePEQ (jeromeof) | https://github.com/jeromeof/devicePEQ | `f4630d2ef8a7218e850fb5a404b8c7fb91fbd289` (default branch is `master`) | `LICENSE.txt` = **0BSD** ("Copyright 2024 Jerome O'Flaherty", "Permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby granted"). Fully compatible with MIT; no attribution even required, but credit anyway. |
| fiio-k13-control (SmookeyDev) | https://github.com/SmookeyDev/fiio-k13-control | `0475c45c51fbf358cd6c5467912e2657e3e643c8` | `LICENSE` = **MIT** (Copyright 2026 SmookeyDev). Rust + rusb, FiiO K13 R2R only. Independent confirmation of the FiiO protocol. |

Raw file URL pattern: `https://raw.githubusercontent.com/jeromeof/devicePEQ/master/<path>` (note `master`, not `main`).

**Licence caveat (applies to every family below).** The 0BSD licence covers the devicePEQ author's own code. The protocols themselves were reverse-engineered from vendors' proprietary web apps (FiiO Control web, WalkPlay `walkplay-online.js`, Topping Home web, the Qudelix plugin bundle). Facts about a wire protocol (command bytes, field layouts) are not copyrightable in most jurisdictions and interoperability reimplementation is generally fine, but do not copy any vendor bundles that are checked into devicePEQ (`walkplayJS/walkplay-online.js`, `walkplayPreprocessor/`, `Q5K/q5K-chrome-plugin.js`, `fiio-js-capture/`). Port the protocol, not those files. Also note some devicePEQ headers say "Copyright 2024 : Pragmatic Audio" while LICENSE.txt names Jerome O'Flaherty (same project; the repo-level licence governs).

**Transport summary.** Every USB family below that matters (FiiO, WalkPlay, KT Micro, Conexant, Qudelix, Topping, Fosi) is **WebHID**, i.e. ordinary HID output/input reports. All are portable to hidapi on desktop and to Android USB host (UsbDeviceConnection interrupt/`bulkTransfer` on the HID interface, or `controlTransfer` SET_REPORT). WebUSB is not used. Web Serial (CDC) is used only by JDS Labs, Tanchjim Rita, Moondrop Edge, Nothing, EarFun, Edifier and the "FiiO USB DSP" serial variant. BLE/SPP is used by FiiO EH11/EH13 and Audeze (out of scope).

Report framing for hidapi: WebHID `sendReport(id, data)` takes the payload without the report id. With hidapi you send `[id] + payload` zero-padded to the report size declared in the HID descriptor (FiiO, WalkPlay and Qudelix devices use 64-byte reports, i.e. 63 or 64 payload bytes after the id; K13 code pads to 65 including id; capture response lengths were 63 bytes for WalkPlay/Qudelix and 31-63 for FiiO depending on model; the KT Micro captures show 10-byte payloads). The exact padded length per device must be read from the descriptor at runtime; this was not verifiable without hardware.

---

## 1. FiiO USB HID PEQ  (verdict: well documented, two independent sources, reusable)

Sources:
- Handler: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/fiioUsbHidHandler.js (0BSD)
- Model table: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/usbDeviceConfig.js (vendor entry `vendorIds: [0x2972, 0x0A12]`) (0BSD)
- Constraints: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/peqConstraintsConfig.json (0BSD)
- Real captures (KA15, KA17, QX13, Melody, JA11, Oak Nano): https://github.com/jeromeof/devicePEQ/tree/master/tests/captures `fiio_*.json` (0BSD)
- Independent MIT implementation: https://github.com/SmookeyDev/fiio-k13-control/blob/main/src-tauri/src/protocol.rs and `device.rs` (MIT)

Transport: WebHID, vendor interface. K13 code uses rusb on **interface 3**, interrupt EP OUT 0x02 / EP IN 0x83, report id 0x07 (so on desktop pick the HID interface with a vendor usage page >= 0xFF00 or the one that exposes report id 7/1/2).

### IDs

| Model | VID | PID | HID report id | Source of ID |
|---|---|---|---|---|
| FiiO KA15 | 0x2972 | 0x0104 | 7 | capture `fiio_fiio_ka15.json` |
| FiiO KA17 | 0x2972 | 0x0093 | 1 | capture |
| FiiO QX13 | 0x2972 | 0x0128 | 7 | capture |
| SnowSky Melody | 0x2972 | 0x0126 | 7 | capture |
| JadeAudio JA11 | 0x2972 | 0x0102 | 2 | capture |
| FiiO Oak Nano | 0x2972 | 0x4016 | 7 | capture |
| K13 R2R | 0x2972 (10610) | not stated in code (matches any FiiO VID by product name) | 7 | fiio-k13-control |
| Retro Nano, KA15, BTR13, BTR17, K15, K17, K19, QX11, Air Amp, FP3, FG3, BT11 etc. | 0x2972 (some BT parts 0x0A12) | not in repo; matching is by USB product-name string, e.g. "RETRO NANO", "FIIO BTR17" | default 7, KA17 = 1, JA11/JIEZI = 2 | `usbDeviceConfig.js` |

**BTR5 2021 and BTR11 are NOT in devicePEQ.** The only close relatives are BTR13, BTR17, BT11 (config name "FIIO BT11") and Air Link. BTR5/BTR11 may not expose this HID PEQ at all (their EQ is done over BLE in the FiiO Control app). Treat them as unsupported until tested. Retro Nano is a FiiO product (vendor 0x2972) and is covered. "Melody" = "SNOWSKY Melody" (FiiO sub-brand), covered.

### Packet format (identical in HID, USB-serial and the K13 Rust code)

```
SET: AA 0A 00 00 <cmd> <len> <data...> 00 EE        (data length = len; K13 code adds a 0 pad before EE)
GET: BB 0B 00 00 <cmd> <len> <data...> 00 EE
```
devicePEQ builds `[AA,0A,0,0,cmd,len,data...,EE]` for SET (no extra 00 before EE on some commands, e.g. gain: `AA 0A 00 00 17 02 <hi> <lo> 00 EE` has the 00 as the final data pad; band: `AA 0A 00 00 15 08 idx gHi gLo fHi fLo qHi qLo type 00 EE`). Both are accepted by hardware, per captures. Replies come as input reports starting `BB 0B 00 <seq> <cmd> <len> ...`, with byte 3 a device sequence number (it counts the requests the device has handled) and, before the closing 0xEE, a check byte: CRC-8/MAXIM (reflected poly 0x8C, init 0, no final xor) over every byte before it. Confirmed on 13 KA15 and SnowSky Melody replies captured on Windows and Android (golden vectors in `tests/test_hwpeq_fiio.py`). The driver drops a reply whose check fails once the device has sent one that passes, and never rejects a model whose replies don't use this layout. Reply data starts at index 6.

### Commands

| Cmd | Name | SET payload | GET request / reply data (reply index) |
|---|---|---|---|
| 0x15 | Band parameters | `idx, gain_hi, gain_lo, freq_hi, freq_lo, q_hi, q_lo, type` (len 8), then 00 | GET `[idx]` len 1. Reply: idx=d[6], gain=d[7..8], freq=d[9..10], Q=d[11..12], type=d[13] |
| 0x16 | Active preset / slot | `[slot_id]` (len 1) | GET len 0. Reply slot=d[6] |
| 0x17 | Global gain (pre-gain) | `gain_hi, gain_lo` (len 2) | GET len 0. Reply gain = d[6..7] |
| 0x18 | Band count | `[count]` (len 1) | GET len 0. Reply count=d[6] |
| 0x19 | Save to flash (legacy save) | `[slot_id]` (len 1) | reply echoes slot at d[6] |
| 0x21 | Save to flash (v2) | `[slot_id]`; used when model config has `saveCommandId: 0x21` (BTR17, K17, K19) | - |
| 0x1A | EQ on/off switch | `[0|1]` | GET reply d[6] (K13 code only) |
| 0x1B | Reset current EQ | none | - |
| 0x1C | Reset all | none | constant only, unused |
| 0x1E | Channel balance | constant only, unused | - |
| 0x30 | Preset name | `idx + up to 8 ASCII bytes` | GET `[idx]` (K13 code only) |
| 0x0B | Firmware version | constant only (different headers) | not used |
| 0x07 | Global gain L/R | constant only, unused | - |

Encodings (all **big-endian**):
- Frequency: unsigned 16-bit, Hz, integer.
- Gain: signed 16-bit, value x 10 (dB), two's complement. -2.5 dB = 0xFFE7.
- Q: unsigned 16-bit, value x 100 (0.71 = 0x0047). Reading Q = 0 is treated as 1.
- Global gain: signed 16-bit x 10, BE, same as band gain. Default clamp -12..+12 (model configs may differ).
- Filter type byte: **0 = PK, 1 = LS(Q), 2 = HS(Q), 3 = BP, 4 = LP, 5 = HP, 6 = AP** (K13 README; devicePEQ only ever maps 0/1/2 itself but its config says KA15/QX11/Retro Nano etc. support "all 7 FiiO types"). K17/K19/BTR17 are PK/LS/HS only.
- Disabled band = send gain 0 (devicePEQ writes gain 0; the old gain stays active otherwise).

### Write sequence (devicePEQ `pushToDevice`)
1. 0x17 set global gain (clamped).
2. 0x18 set band count = min(n, device max).
3. wait 100 ms.
4. For each band: 0x15 set band.
5. wait 100 ms.
6. 0x19 (or 0x21 on BTR17/K17/K19) save with the **slot id** (this writes the preset to flash under that slot).
K13 code: save then sleep 200 ms and drain stale input.

### Read sequence (`pullFromDevice`)
GET 0x16 (preset), GET 0x18 (count; then GET 0x15 for each index 0..count-1), GET 0x17 (global gain). Responses arrive asynchronously, keyed by d[4] (cmd), not by order. devicePEQ waits up to 10 s for all bands.

### Presets / slots (slot ids vary per model; use the model table)
- Factory presets 0..6 (Jazz, Pop, Rock, Dance, R&B, Classic, Hip-hop) and sometimes 7 or 8 (Monitor/Retro etc.), read-only.
- User slots depend on model generation:
  - "Style A" (KA17, KA15, BTR13, K15, Q7, BT11...): USER1..USER3 (or 1..10 on K15/K13) at ids 7+ or 4/8/9 (KA17 has odd mapping: Hip-hop=7, USER1=4, USER2=8, USER3=9). KA15: USER1..3 = 7, 8, 9, "Close EQ" (off) = 10.
  - "Style B" (QX13, Retro Nano, Melody, BTR17, K13 R2R, Oak Nano): USER1..10 = ids 160..169; EQ-off = 240 (BYPASS) on most, 11 on Retro Nano.
  - K17/K19: 31 bands, USER1..10 = ids 7..16, off = 17.
- Select a preset: 0x16 set slot. Disable EQ: set slot to the model's `disabledPresetId` (10 on KA15, 11 on BT11/BTR13/Retro Nano, 240 on Style B). K13 also has the explicit 0x1A on/off switch.
- Band counts / ranges by model (from `peqConstraintsConfig.json`): KA15/KA17/BTR13/Melody/QX11/Retro Nano = 10 bands, +-12 dB; QX13/K15/K13/BR15 = 10 bands, -24..+12 dB; BTR17 = 10 bands, -24..+12, PK/LS/HS only; K17/K19 = 31 bands, -24..+12; JA11/JIEZI/default = 5 bands, +-12. Q range 0.1..10.0 in all of them. Frequency 20..20000.
- Known firmware quirks: peaking Q widens with |gain| by factor A = 10^(|gain|/40) on QX13/KA17 (devicePEQ pre-compensates: sends Q x A); shelves realise slope ~1.89x requested Q (unverified model, flag `shelfCompensation`). KA17 FiiO devices can also be driven with the same packets over USB-serial (`fiioUsbSerialHandler.js`) when exposed as CDC.

### Confidence: high for K13/KA15/KA17/QX13-class (real captures + second independent codebase). Medium for BTR17/K17/K19 (config says "canonical name from the FiiO app enum", save v2 = 0x21).

### Needs hardware testing
- Exact report size and which HID interface/usage page per model (K13 = interface 3; others unknown); descriptor must be read at runtime.
- BTR5 2021 / BTR11: whether HID PEQ exists at all.
- Whether LP/HP/BP/AP type codes 3-6 behave as listed on non-K13 models.
- Slot id maps for models not in a capture (verify GET 0x16 after selecting each slot).
- Whether every FiiO model uses the CRC-8/MAXIM check byte (confirmed on KA15 and SnowSky Melody only).
- Whether the writes are RAM-only before the save command and whether "save" interrupts audio on each model.

---

## 2. WalkPlay-chip dongles  (verdict: well documented, large device family, reusable)

Sources:
- Handler: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/walkplayHidHandler.js (0BSD)
- Protocol doc: https://github.com/jeromeof/devicePEQ/blob/master/testing/protocol-docs/walkplayHIDHandler.md (0BSD)
- Device registry: `usbDeviceConfig.js` (vendor block "WalkPlay" with 19 vendor ids and ~12 SchemeNo product-id groups) (0BSD)
- Captures: `tests/captures/walkplay_*.json`, incl. captures from the official WalkPlay site (`tests/captures/external/walkplay_szwalkplay.json`) (0BSD)
- Derived from WalkPlay's own web app (`walkplayJS/walkplay-online.js`, not 0BSD-clean, do not copy).

Transport: WebHID, **report id 0x4B (75)**; alt id 0x3C is defined but unused. Input and output both on 0x4B. Responses are prefixed with the same READ byte and command.

### IDs
Vendor ids matched: 0x0104, 0x011B, 0x011D, 0x0661, 0x0663, 0x0666, 0x0762, 0x0909, 0x0D8C, 0x2FC6, **0x3302** (most common), 0x34BE, 0x35D8 (Moondrop), 0x36A7, 0x373B, 0x60C1, 0x60E1, 0xB445, 0xB44D.
Product ids are grouped by "SchemeNo" (firmware scheme) which sets band count and filter types:

| Scheme | Bands | Gain range | Filters | Example (VID:PID, name) |
|---|---|---|---|---|
| 10 | 8 | +-10 | PK only | 0661:0881 JM98MAX |
| 11 | 8 | -12/+6 style, +-10 profile | PK, LS, LP, HP (no HS) | 3302:12CA Hi-MAX, 3302:13D4 EPZ TP13, 3302:51C0 CS43131 HiFi Audio DSP, 3302:12DB Quark2 |
| 13 | 8 or 10 (probe at connect) | +-10 | full shelves | many (0x60Cx, 0x132x, 0xB301) |
| 15 | 8 | +-10 | full shelves | 3302:4357 ddHiFi DSP Cable, 3302:43D4 Tanchjim Stargate II, 35D8:011C Moondrop Marigold |
| 16 | 10 | +-10 | full shelves | 3302:43CC CrinEar Protocol Max, 3302:4367 Tanchjim Space Pro, 3302:43E6 TP35 Pro, 3302:4333 CS43198-SGM8262-TFT-BLE |
| 17 | 5 | +-10 | no HS | 0x20xx range |
| 18 | 10 | +-10 | full shelves | 3302:39C3 NiceHCK Octave |
| 19 | 6 | +-10 | full shelves | 0x23xx |
| 20 | 10 | +-10 | PK only | 0x0883, 0x1323 |
| 21 | 8 | +-10 | PK only | 0x0880, 0x3DCx |

Consumer-dongle mapping that the repo actually states: Moondrop Dawn Pro 2 (35D8, "DAWN PRO2", uses the near-identical `moondropUsbHidHandler.js`), Moondrop Marigold/Rays/Echo A/FreeDSP-family, CrinEar Protocol Max, EPZ TP13/TP35, Tanchjim Space Pro/Stargate II/Ola II, NiceHCK Octave, Truthear KeyX, DDHiFi, JM98Max, JCally/Hi-MAX/Quark2. **Retro Nano is FiiO, not WalkPlay. TRN Black Pearl, Muse M3 and NK1 Max are not mentioned anywhere in devicePEQ** (cannot say which chip they use; check by plugging in and reading VID/PID against the lists above).

### Commands (payload after report id)

Direction byte: READ = 0x80, WRITE = 0x01. END = 0x00.

| Cmd | Name | Write | Read request -> reply |
|---|---|---|---|
| 0x09 | PEQ band | see below | `80 09 00 00 <idx> 00` -> 0x80 0x09 ... band record (no report id; idx at d[4]) |
| 0x0A | TEMP_WRITE | `01 0A 04 00 00 FF FF 00` apply registers | - |
| 0x01 | FLASH_EQ | `01 01 01 00` persist; `01 01 <en> <slot> 00` = enable/disable PEQ and select slot | - |
| 0x0C | Version | - | `80 0C 00` -> ASCII version at d[3..5] ("0.1") |
| 0x0F | Active slot | - | `80 0F 00` -> slot at d[3] (Moondrop handler); WalkPlay handler reads slot from byte 35 of the bulk `80 09 00` reply |
| 0x03 | Global gain / EQ offset | `01 03 02 00 <int8 dB>` | `80 03 00` -> int8 at d[4] |
| 0x02 | Mic gain | `01 02 02 <lo> <hi>`, s16 = dB x 32767/15 | `80 02 00` |
| 0x11 | DAC filter | `01 11 01 <1..5>` (FAST-LL, FAST-PC, SLOW-LL, SLOW-PC, NON-OS) | `80 11` -> d[3] |
| 0x16 | DAC balance | 2 writes of `01 16 04 ...` | `80 16 02 <ch> 00` |
| 0x19 | Gain mode (high/low) | `01 19 01 <0|1>` | `80 19 00` |
| 0x1B | Denoise/ENC | `01 1B 01 <0|1>` | `80 1B 00` |
| 0x1D | DAC work mode | `01 1D 01 <mode>` (0=Class AB, 1=Class H, labels vary) | `80 1D` |
| 0x05, 0x17 | erase flash / restore factory | **do not send**: the Android app names them ERASE_FLASH / RESTORE_FACTORY and they reset DAC settings | - |

Band write packet (37 bytes after id):
```
01 09 18 00 <idx> 00 00
<biquad: 5 x int32 little-endian = b0,b1,b2,-a1,-a2 normalised by a0, scaled by 2^30, RBJ cookbook at Fs=96000>   (20 bytes, offsets 7..26)
<freq u16 LE>  <Q*256 u16 LE>  <gain*256 s16 LE>  <type u8>  00  <slot u8>  00
```
Offsets in a reply (id stripped): idx d[4], freq d[27..28], Q d[29..30], gain d[31..32], type d[33], slot d[35]. Filter type byte: **1 = LS, 2 = PK, 3 = HS, 4 = LP, 5 = HP**. Gain/Q are 8.8 fixed point. Unset band = all 0xFF (freq 65535). Disabled band: all 20 biquad bytes 0 and freq/Q/gain 0. devicePEQ's own comments argue firmware computes its own coefficients from freq/Q/gain/type and the biquad bytes may be vestigial, but the official WalkPlay site sends them, so a port should send correct coefficients too.

Write sequence: for every band `01 09 ...` with 20 ms gap; wait 100 ms; if device does not handle pregain, write 0x03; `TEMP_WRITE (0x0A)`, 50 ms, `FLASH_EQ (0x01) 01 01 00`. DAC_FILTER/WORK_MODE/GAIN_MODE writes make the codec drop HID writes for ~600-700 ms (no ACK), so wait after those.
Read: loop band idx 0..max-1 with `80 09 00 00 <idx> 00`, 50 ms apart, collect replies by idx; read global gain with 0x03.
Band-count probing: bands beyond real count return factory-default or junk (freq outside 10..24000, Q 0, type outside 1..5, or an exact copy of band 0), so probe up from 0.

Known firmware quirks (measured by devicePEQ author, so reasonably trustworthy): SchemeNo11 realises frequency 2.2-2.5% low (config `freqCompensation ratio 0.9775`) and Q lower than requested at high freq (`cosNyquist`). Scheme 16 shows no frequency offset.

### Confidence: high for scheme 16/11/15 (real captures and vendor-site capture). Medium for the registry's per-PID band counts (probing at runtime recommended). The slot model is mostly a single "Custom" slot (id 101) per device, so no multi-preset storage.

### Needs hardware testing
- Report size padding on the real descriptor (captures show 63-byte replies; writes were 37 bytes).
- Whether the 20-byte biquad can be left zero on all schemes (safer: compute it).
- Actual TRN/Muse/NK1 Max chip identity.
- Whether readback reports the slot on schemes other than 16 (slot at index 35 of the bulk read).
- DAC settle timing after extras writes.

---

## 3. KT Micro and Conexant dongles

### 3a. KT Micro (VID 0x31B2)  (verdict: documented, reusable)

Sources: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/ktmicroUsbHidHandler.js and the "KT Micro" vendor block in `usbDeviceConfig.js` (0BSD); captures `tests/captures/ktmicro_*.json`.

Devices (VID:PID): Kiwi Ears Allegro Pro/Mini, JCally "KT02H20 HIFI Audio" and Tanchjim One DSP all share 31B2:0111; Chu2 DSP 31B2:0113; Tanchjim Bunny 31B2:1112; Tanchjim Fission 31B2:1119; Kiwi Ears Chorus 31B2:1132; Kiwi Ears S-Link 31B2:3016. **KT02H20: yes, it has a PEQ protocol** (capture present, 10 bands, +-12 dB, no LS/HS, no pregain, baseRegisterOffset 0x26). Plain KT0211/KT02H20 dongles with generic names need the same VID and likely work.

Transport: WebHID, **report id 0x4B**, every packet is **10 bytes**: `[reg, 0, 0, 0, op, 0, d0, d1, d2, d3]`.

| Op byte | Meaning |
|---|---|
| 0x52 ('R') | read register |
| 0x57 ('W') | write register |
| 0x53 ('S') | commit/save (reg field 0) |
| 0x43 ('C') | clear (reg 0) |

Registers: 0x24 = EQ slot / enable (read `24 00 00 00 52 00 03 00 00 00`; write slot in d0 (byte 6): 0x03 = Custom/enabled, 0x02 = EQ off); 0x66 = pre-gain (int8 dB at byte 6; written only if the device lacks internal pregain); bands: base register 0x26 (default; some models, e.g. KT_1132L and KT_3016L, have explicit tables like freq/Q = 0x35/0x36, 0x39/0x3A, 0x3B/0x3C, 0x3D/0x3F) with band i at reg `base + 2i` (gain+freq) and `base + 2i + 1` (Q+type).

Band registers:
- Gain/freq register: bytes 6..7 = gain x 10, s16 **LE**; bytes 8..9 = freq u16 **LE** (older chips store half the frequency: write f/2, read x2; flag `compensate2X`).
- Q/type register: bytes 6..7 = Q x 1000 u16 LE; byte 8 = type (0 = PK, 3 = LS, 4 = HS).
Write = write both band registers for all bands (fire-and-forget; many KT Micro parts do not ACK), optionally pregain, then commit `00 00 00 00 53 ...`, wait ~1 s. Read replies echo the register in byte 0 and op in byte 4, so matching is by (reg, op). Ranges: 5 bands, +-10..12 dB, Q 0.1..5 on most; Allegro Pro etc. 5-band with shelves; KT02H20 10-band-config PK-only per capture comment.

Confidence: high for 0111/0113/1112/1119 (real captures); medium for 1132/3016 (explicit register tables). Needs hardware testing: whether `compensate2X` applies per product, report size, how a "no ACK" write failure is detected.

### 3b. Conexant (CX31993 family, appears as Moondrop FreeDSP / ECHO-B, VID 0x35D8)  (verdict: write-only, workable but unusual)

Sources: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/conexantUsbHidHandler.js (0BSD), captures `moondrop_freedsp_conexant.json` (35D8:1496) and `moondrop_echob_conexant.json` (35D8:149B).

- WebHID, **report id 0x01**, 61-byte packets: `01 01 00 | (len | (pktId<<16)) as u32 LE | magic 0x00B307B0 u32 LE | data as u32 LE...`.
- Packet ids: 220 = save band (config frame + 4 biquad frames per band), 190 = RAM write (defined, unused), 90 = mode (`[90, modeIndex]`).
- 9 fixed bands (31, 62, 125, 250, 500, 1k, 2k, 4k, 8k Hz) with freq field accepted, 4 sample-rate biquad variants (44.1/48/96/192 kHz, index 4..7) written per band, biquad = [b0,b1,b2,-a1,-a2] x 2^30.
- Config frame data: `[0, band(1..9), freq, Q*256, type(0 PK,1 LS,2 HS), gain*256]`.
- **No read-back support** (handler returns defaults); no preamp command found.
- Generic CX31993 dongles (non-Moondrop) are not mentioned; the protocol may be Conexant's generic DSP, but only the two Moondrop PIDs are evidenced.

Confidence: medium (works per author but write-only; 0xB307B0 magic and 4-sample-rate design come from a single vendor app). Needs hardware testing: any read command, whether other CX31993 dongles share it, preamp.

---

## 4. Other families (brief, lower priority)

| Family | Transport | Source (all 0BSD, devicePEQ) | Notes |
|---|---|---|---|
| **Qudelix 5K** | WebHID, VID 0x0A12 (QCC chip) / 0x1FC9 (NXP), report ids 8 out / 9 in (7 fallback, 1 legacy; NXP uses 2 out / 1 in). Frame: `[len+1, 0x80, cmd_hi, cmd_lo, data...]`; gain x10, Q x1024, freq Hz, big-endian. Commands 0x0700.. (EqEnable, EqType, PreGain 0x0703, Gain 0x0704, Q 0x0705, Filter 0x0706, Freq 0x0707, Save 0x0708, Load 0x0709, BandParam 0x070F) | `devicePEQ/qudelixUsbHidHandler.js`, `Q5K/QUDELIX_5K_PROTOCOL.md` | **Excluded from devicePEQ's registry**: the USB HID path was write-only via WebHID on macOS (no input reports), and read needs BLE. Reverse-engineered from Qudelix's own webpack bundle (`Q5K/q5K-chrome-plugin.js`) - treat provenance with extra care. |
| **Moondrop WalkPlay family** (Dawn Pro 2, Echo A, Old Fashioned) | WebHID 0x4B | `moondropUsbHidHandler.js`, `moondropOldFashionedUsbHidHandler.js` | Same command set as WalkPlay (cmd 0x09 = band, 0x0A, 0x01 save, 0x0F active slot, 0x23 pre-gain, 0x19/0x1D DAC), 8 bands. Old Fashioned: 5 bands +-3 dB ceiling, no slots. |
| **Moondrop Edge/Edge ANC** | Web Serial | `moondropEdgeUsbSerialHandler.js` | serial, not HID |
| **JDS Labs Element IV** | Web Serial, VID 0x152A, PID 0x88FA (35066), NUL-terminated JSON (`{"Product":"JDS Labs Element IV","Action":"Describe"}`), 12-band order LS1, LS2, PK1..8, HS1, HS2 | `jdsLabsUsbSerialHandler.js`, `usbSerialDeviceConfig.js` | JSON over CDC serial, easy to port (pyserial / Android CDC) |
| **Tanchjim** | Space Pro, Ola II, Stargate II, Fission/One/Bunny are all WalkPlay or KT Micro (see 2 and 3a). Rita = serial (`ritaUsbSerialHandler.js`) | | |
| **CrinEar Protocol Max** | WalkPlay scheme 16, 3302:43CC | | |
| **Fosi Audio DS3** | WebHID, VID 0x152A PID 0x889B, report id 1, 63-byte frames | `fosiAudioUsbHidHandler.js` | experimental |

(FiiO also has a serial-DSP variant, VID 0x1A86 (6790) 'FiiO Audio DSP', same AA/BB packet format over CDC.)

---

## 5. Topping D90 MQA  (verdict: no documented USB control or PEQ)

- devicePEQ contains **no D90 reference**. Its Topping support is a single handler for the **DX1 II** (VID 0x152A, PID 0x8750; also E50 II, DX5 II in config) using a 16-byte framed protocol (`22 33 ... 66 77`, CRC-16/MODBUS, 11 bands, PK/LP/HP/LS/HS = codes 1..5, preamp raw = round(2^25 x 10^(dB/20)), per-profile `0x9cxx`/`0x9xxx` registers). Source: `devicePEQ/toppingUsbHidHandler.js` plus `testing/protocol-docs/TOPPING_*.md` (0BSD, reverse-engineered from Topping Home web JS; Topping detection is currently disabled in devicePEQ because the VID is shared with Fosi).
- Topping's own software (Topping Home app/web, Topping Tune) is marketed for newer models (E50 II, DX5 II, DX1 II, D900 reviews mention Tune PEQ). Search results do not show D90 MQA in that list, and there is no public report of PEQ on the original D90 MQA. The D90 is controlled by remote/front panel/Bluetooth app on some revisions and has no USB PEQ in anything reviewed. **This rests on absence of evidence, not on a definitive vendor statement.** Confirm by plugging it in and listing HID interfaces (any vendor-page HID collection on VID 0x152A would be worth probing).

Sources: https://github.com/jeromeof/devicePEQ/blob/master/devicePEQ/toppingUsbHidHandler.js, https://www.toppingaudio.com/download/topping-home-app, https://toppingaudio.com/download/topping-tune-peq-tuning-software (not fetched in full; search snippets only).

---

## 6. Other open-source implementations found

- fiio-k13-control (MIT) - see top. Rust/rusb, confirms FiiO packet layout, filter-type codes 0-6, preset name command 0x30, EQ switch 0x1A, and shows desktop transport via libusb claim of interface 3 (kernel driver detach on Linux).
- Web searches for Linux/Python tools covering FiiO KA15/BTR5, WalkPlay, KTMicro, Tanchjim, Qudelix found **nothing else** beyond generic HID reverse-engineering guides. A user mention of "ContourEQ" (contoureq.app, claimed open source) appeared on a forum; not verified and no repo found.
- Not covered by any source: Cirrus-based and plain KTMicro dongles without PEQ firmware, BTR5 2021, BTR11, Muse M3, TRN Black Pearl, NK1 Max.

---

## 7. Summary: what is usable

| Family | Documented | Licence | Read-back | Priority for SquigMatch |
|---|---|---|---|---|
| FiiO (KA15/17, QX13, Retro Nano, K-series, BTR13/17, JA11) | Yes (2 sources, captures) | 0BSD + MIT | Yes | 1 |
| WalkPlay + Moondrop WalkPlay-clones + Tanchjim/CrinEar/DDHiFi/EPZ/NiceHCK | Yes (captures + doc) | 0BSD | Yes | 1 |
| KT Micro (KT02H20, Kiwi Ears, Tanchjim/Chu2) | Yes (captures) | 0BSD | Yes (10-byte reg R/W) | 2 |
| Conexant (Moondrop FreeDSP / ECHO-B) | Yes, write-only | 0BSD | No | 3 |
| Qudelix 5K | Partial, USB read unreliable | 0BSD but vendor-bundle provenance | Needs BLE | skip |
| JDS Labs Element IV | JSON over serial | 0BSD | Yes | optional |
| Topping DX1 II | Yes | 0BSD | Yes | optional |
| Topping D90 MQA | None found | - | - | no |
| FiiO BTR5 2021 / BTR11 | None found | - | - | unknown |
| TRN Black Pearl / Muse M3 / NK1 Max | Not in devicePEQ | - | - | unknown |

Cross-cutting items needing hardware verification: padded report length and HID interface selection per model on Windows/hidapi and Android; kernel/driver contention (Windows exclusive HID access, Android needs per-interface `claimInterface` and may need `setConfiguration`); whether writes are acknowledged; write timing (FiiO 100 ms gaps, WalkPlay 20 ms band gap and 600-700 ms DAC settle); Q/frequency compensation per model (FiiO RBJ-gain law, WalkPlay scheme 11 frequency ratio 0.9775).


## Android USB host: keep an IN request pending (9.0.1)

FiiO dongles hold one reply at a time. On Android, reading on demand (one `bulkTransfer` per read, 1 ms reads to
drain) lost most replies: a SnowSky Melody answered every request (its sequence byte went 0, 3, 6) but only one
reply in three reached the app, and a KA15 stopped answering after a slot change. Windows' HID class driver always
keeps IN requests queued and buffers reports, which is why the same driver code worked on PC. The Android transport
now does the same: a reader thread keeps one `UsbRequest` queued on the interrupt IN endpoint and buffers every
report (32, like Windows); reads and drains only take from that buffer and never cancel a transfer.


## SnowSky Melody quirks (measured on hardware, 2026-12-04)

- **GET 0x16 doesn't report the active slot.** It answers with the first data byte of the device's previous reply:
  10 after a count GET, n after a GET of band n, 0xFF after a pre-gain GET when the pre-gain is -9 dB (FF A6). Only
  straight after a slot select (SET 0x16, whose echo carries the slot) is it true. The driver (`Model.slot_echo`)
  asks only then and otherwise answers with the slot SquigMatch last selected; when there is none yet, read-all
  finds the playing slot by matching the EQ that plays against every slot it reads.
- **Pre-gain is stored in whole dB, the fraction dropped toward 0** (-9.7, -9.5, -9.3 -> -9; -0.5 -> 0;
  -12.6 -> -12). Writes round down to the whole dB first, so the device never ends up louder than planned.
- **Q comes back about 0.3 % higher than written** (5.63 -> 5.65, 6.28 -> 6.30), on every write. Read-backs allow
  1 % in Q on every model.
- The device acknowledges every SET with an `AA 0A <seq16> <cmd> <len> <data> <crc> EE` echo, and the save (0x19)
  with a malformed `00 EE <seq>` frame; neither is a GET reply. The sequence number is 16 bits (bytes 2-3).
- User slots are 160-162 on the tested unit (163-169 are refused with 0xF0); factory presets 0-6.
