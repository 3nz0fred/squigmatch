# Device EQ (hardware PEQ on DACs and dongles)

SquigMatch reads and writes the parametric EQ that is stored *inside* USB DACs and dongles. A fit or a manual EQ
can then play on any phone or computer the dongle is plugged into. Protocols come from
[docs/device-protocols-research.md](device-protocols-research.md). They are ported from devicePEQ (0BSD) and
fiio-k13-control (MIT); no vendor bundle is copied. Both projects are credited in the README and in THIRD_PARTY_NOTICES.md.

## Supported devices

| Family | Devices (examples) | Read | Write | Slots | DAC settings |
|---|---|---|---|---|---|
| FiiO HID | KA15, KA17, BTR13/17, Retro Nano, SnowSky Melody, QX13, K13, JA11 | yes | yes | user slots, select, EQ off | – |
| WalkPlay HID | TRN Black Pearl, CrinEar Protocol Max, EPZ TP13/TP35, Tanchjim, NiceHCK, Truthear KeyX… | yes | yes | one "Custom" slot, EQ on/off | DAC filter, gain mode (high/low) |
| KT Micro HID | JM12 (KT02H20) / Kiwi Ears Allegro Mini, AD1 / Chu2 / Tanchjim Bunny, Fission | yes | yes | Custom on/off | – |
| FiiO Bluetooth | BTR17, Retro Nano, BTR7/13/15/19/25, K7, K9, K13, Q7, Q15, EH11, EH13, FW3, FW5, UTWS5 (most untested) | yes | yes | user slots, select, EQ off where the model has it | – |

Not supported, with the reason shown in the app:
- **FiiO BTR5 2021 and BTR11:** no USB PEQ is known, and SquigMatch has no Bluetooth channel for them (the BTR11 has no Bluetooth control channel at all).
- **Moondrop Dawn Pro 2, FreeDSP Mini and DUSK-SP:** recognised, but their protocols have no driver yet.
- **FiiO K15, K17, K17 R2R, K19 and KG13:** FiiO's web app uses a USB serial port for the first four and other formats for all but the K15.
- **WalkPlay product ids 2000-20FF and 2300-23FF** (schemes 17 and 19): another chip with another protocol.
- **Other devices with id 31B2:0111** (Kiwi Ears Allegro Pro, Tanchjim One DSP): some devices with this id store half of
  every frequency, and reading back can't show whether this one does.
- **Kiwi Ears Chorus and S-Link:** not written to, because their register table is only partly documented.
- **Qudelix 5K:** needs Bluetooth LE.
- **Topping D90 MQA:** has no PEQ.
- **Conexant:** write-only, so we can't read back what was written.

Unknown dongles are listed with their USB VID:PID, so users can report them.

## Adding a device: the signed device list

The protocols (FiiO, WalkPlay, KT Micro) are code and ship with the app; which USB ids use which protocol and
parameters is data. Besides the tables built into each family module, the app downloads a signed **device list**
(`devices/catalogue.json` in this repository, published as the `devices` GitHub release, not an app release) whose
entries add devices or override built-in ones. **Adding a device on a supported chip means editing
`devices/catalogue-v2.json` and pushing to `main`; a new protocol needs an app release.** Its fields are described in
[devices/README.md](../devices/README.md). Current versions read `catalogue-v2.json` first. The example below is the
older schema 1 format of `catalogue.json`, which is kept for installed apps.

```json
{"schema": 1, "version": 2, "min_app": "9.0.4", "devices": [
  {"family": "walkplay", "vid": 13058, "pid": 17384, "name": "TTGK TE-C", "scheme": 16, "verified": false, "note": ""}]}
```

- Raise `version` with every change (the app never replaces a list with a lower version); `min_app` is the oldest
  app that may read it.
- Common keys: `family` (`walkplay`, `fiio`, `ktmicro`), `vid`, `pid` (numbers; decimal in JSON), `name` (60
  characters), optional `tokens` (upper-case words of the USB product name; an entry with tokens only matches a
  device whose name has one of them), `verified` (default false), `note` (300 characters).
- `walkplay`: `scheme` (one of `walkplay.SCHEMES`). `fiio`: `report_id`, `bands`, `gain`, `types` (`TYPES_3` /
  `TYPES_7`), `users` (`USERS_A` / `USERS_B` / `USERS_K` / `USERS_JA11` or `[[id, name], ...]`), `factory`, `off`, `save` (`v1` /
  `v2`), `pregain_step`, `slot_echo`. `ktmicro`: `bands`, `types` (`PK` / `SHELVES`), `gain`, `q`, `pregain_reg`,
  `pregain`, `compensate2x`, `regs`, `base`. The exact ranges are checked in each module's `from_catalogue`.
- An exact vid+pid entry wins over the built-in tables; then entries matched by `tokens`. An entry is only looked at
  in its own family's `match`, so it cannot move a device from one family to another.
- The `Device list` workflow (`.github/workflows/devices.yml`) validates the file, signs it with the release signing
  key (`packaging/sign_catalogue.py`) and uploads `catalogue.json`, `catalogue-v2.json` and their `.sig` files. Test a change locally
  with `python -c "from squigmatch.hwpeq import catalogue; print(catalogue.parse(open('devices/catalogue.json','rb').read(), check_app=False)[2])"`:
  an empty list means every entry is valid.
- In the app (`squigmatch/hwpeq/catalogue.py`): the lists are cached as `device-catalogue-v2.json` and `device-catalogue.json`, each with a `.sig`, in the config
  folder, verified against the update key every time it is loaded, and refreshed at most once a day (start-up, when
  update checks are on) or on demand ("Check for new devices" in Settings; `hw_catalogue_refresh` on Android). A
  bad signature, another `schema`, a too-new `min_app` or a file over 256 KB ignores the whole list; a single invalid
  entry is skipped with its reason in the status.

### Finding out what to put in an entry: Dump for support

For a dongle that is listed as unsupported (or a new model on a known chip), plug it in and use **Device EQ >
More > Dump for support...** (on Android: the same action on the device's card). Show all USB devices first if it
isn't listed. It takes a few seconds and then shows text to **Copy** or **Save...** (`squigmatch-dump-<vid>-<pid>.txt`)
that you can attach to an issue. It only *reads* from the device: it sends nothing but the read commands the
drivers already use (WalkPlay band and pre-gain reads, FiiO GET band count / slot / pre-gain / band, KT Micro register
reads), never a write, save, slot switch or reset.

The dump has the USB ids and strings, the HID interfaces, the HID report descriptor parsed into report ids (a
protocol is only tried when the descriptor, or without one the USB vendor id, says the device can take it), every
packet sent and received with what it means, SquigMatch's verdict for the id, and, when the device answered, a
**suggested entry** for `devices/catalogue-v2.json` (`verified` is false; the `note` says how sure the guess is, for
example which WalkPlay scheme the band count and filter types match). To add the device, put that entry in
`devices/catalogue-v2.json` as described above (or send the dump with an issue). Code: `squigmatch/hwpeq/probe.py`;
Android: `hw_probe` in `android/ENGINE_API.md`.

## What you see on the PC and on Android

* **The playing slot is read on connect.** When you plug a DAC in, or choose it while the Device EQ tab is open,
  SquigMatch reads only the active slot, so the audio is not switched. Other slots are read when you ask for them.
  The **refresh button** looks for devices again and re-reads every slot.
* **Slots a unit doesn't have are hidden.** The registry lists the slots a model can have (the SnowSky Melody's
  lists USER1 to USER10), but a unit may have fewer (say three). A slot the device refuses to answer for is hidden.
* **Slot cards.** Each slot shows a thumbnail of its curve. Click a slot to see its EQ on the graph and compare
  slots. A device can only report the playing slot, so the others show what SquigMatch last read, wrote or
  restored there.
* **Fit preview before every write.** One graph shows your EQ and the device's version of it, how close they are
  and, in plain words, what had to change. An EQ with more bands or filter types than the device can store is
  re-fitted to the same curve within the device's limits, and kept as loud as the original.
* **FiiO models with a fixed band count** (the KA15 always keeps 10 bands) are written padded with flat bands, so
  fewer bands, including "Reset slot to flat", leave nothing of the old EQ behind.
* **Undo** for the last device action (switching slots, EQ on/off, DAC settings, writes), a visible
  **Restore backup** button and **Reset slot to flat**.
* **Any device with an audio output** is listed, even if its name doesn't say "DAC". Mice, keyboards and other
  non-audio USB devices are hidden ("Show all USB devices" brings them back).
* On Android the same applies: only the active slot is read when a USB device is attached or chosen (a Bluetooth
  device is read only when you ask), refresh re-reads every slot, and slots the unit doesn't have are hidden.

## Safety rules (all families)

1. **Never send** WalkPlay `0x05` / `0x16` / `0x17` (erase flash, factory reset), FiiO `0x1C` (reset all) or `0x21` (factory reset), or any command
   not listed in the research doc.
2. **Back up before every write.** Read the slot first and save it to
   `CONFIG_DIR/device-backups/<vid>-<pid>-<serial or name>/<timestamp>-<slot>.json`. **Restore backup** writes it
   back.
3. **Verify after every write.** Read the slot again and compare each value within the device's rounding step.
   A mismatch is reported as an error showing both values; it never fails silently. KT Micro dongles restart after a
   save: the driver opens a new connection (`Transport.reopen`) before it reads.
4. **Fit before writing.** Clamp to the device's limits (`DeviceProfile`) and keep the strongest bands if there are
   too many. Refuse filter types the device can't do, saying which band and why; never relabel a shelf as a peak.
   Compute the pregain so the result doesn't clip (`dsp.preamp_for`), clamped to the device's pregain range.
5. **One operation at a time per device.** Each device has a lock, so two writes never interleave. The lock also holds
   against a second SquigMatch window.
6. **Only write what can be undone.** A write is refused if SquigMatch could not write back what the slot holds now.
7. **Restores are safe to undo.** What a restore is about to replace is saved first, and only this device's own backups
   can be restored. On Android you can pick which backup to restore.

## Python core: `squigmatch/hwpeq/`

No Qt anywhere in this package; the desktop and Android (through the bridge) both use it.

```python
# model.py
@dataclass(frozen=True)
class HwBand:            # one band as stored on the device
    type: str            # "PK" | "LSC" | "HSC" | "LPQ" | "HPQ" | "BP" | "AP" (dsp/APO names; LPQ/HPQ/BP/AP only where supported)
    fc: float            # Hz
    gain: float          # dB
    q: float
    enabled: bool = True
    code: int | None = None  # the device's own type code when the app has no name for it; only a restore sends it

@dataclass(frozen=True)
class HwEq:
    bands: tuple[HwBand, ...]
    pregain: float = 0.0  # dB (FiiO "global gain", WalkPlay 0x03, KT 0x66)

@dataclass(frozen=True)
class Slot:
    id: int               # the device's own id (FiiO 160..169, KA15 7/8/9, WalkPlay 101 …)
    name: str             # "USER1", "Custom", "Jazz" …
    writable: bool        # factory presets are read-only

@dataclass(frozen=True)
class DeviceInfo:
    key: str              # stable id for backups and settings: f"{vid:04x}:{pid:04x}:{serial or product}"
    vid: int; pid: int
    product: str          # USB product string
    family: str           # "fiio" | "walkplay" | "ktmicro" | "gaia1" | "gaia3" | "unsupported"
    model: str            # friendly name: "FiiO KA15"
    profile: DeviceProfile          # from squigmatch/devices.py: bands, gain/Q/fc ranges, shelves, steps
    types: tuple[str, ...]          # filter types it can store
    slots: tuple[Slot, ...]
    disabled_slot: int | None       # selecting this turns EQ off (FiiO), else None
    pregain_range: tuple[float, float]
    note: str = ""        # e.g. "not supported: EQ is Bluetooth-only"

# transport.py
class Transport(Protocol):
    def write(self, report_id: int, payload: bytes) -> None: ...      # payload WITHOUT the id
    def read(self, timeout_ms: int) -> tuple[int, bytes] | None: ...  # (report_id, payload) or None on timeout
    def close(self) -> None: ...

class FakeTransport:     # tests: records writes; replies come from a callable(report_id, payload) -> list of replies
class HidapiTransport:   # desktop: `hid` package (hidapi). Opens by path, pads to the report length, report id first.

# discovery.py (identify() is in registry.py)
@dataclass(frozen=True)
class UsbCandidate:       # what the platform reports for one USB HID interface
    vid: int; pid: int; product: str; manufacturer: str; serial: str
    path: str                     # hidapi path (desktop) or an Android device name
    interface: int; usage_page: int

def identify(c: UsbCandidate) -> DeviceInfo   # registry lookup; family "unsupported" with a note when unknown
def list_desktop() -> list[tuple[UsbCandidate, DeviceInfo]]   # hidapi enumerate, one entry per physical device
                                                              # (pick the interface the family needs), [] if hidapi missing

# driver.py
class Driver(ABC):        # one per family; built with (DeviceInfo, Transport)
    def read_slot(self) -> int | None             # the active slot
    def read_eq(self) -> HwEq                     # the active slot's EQ
    def write_eq(self, eq: HwEq, slot: int) -> None   # write + save to flash in `slot`, then make it active
    def select_slot(self, slot: int) -> None
    def set_enabled(self, on: bool) -> None
    def dac_settings(self) -> dict                # {} where unsupported; WalkPlay: {"filter": 1..5, "gain_mode": 0|1}
    def set_dac_setting(self, name: str, value) -> None

def driver_for(info: DeviceInfo, transport: Transport) -> Driver

# service.py: what the UIs and the bridge call (safety rules 2–5 live here, not in the drivers)
def fit_for_device(eq: ManualEq | list[PEQFilter], info: DeviceInfo) -> tuple[HwEq, list[str]]   # (eq, warnings)
def write_with_backup(driver, info, eq: HwEq, slot: int) -> dict   # {"backup": path, "verified": bool, "diffs": [...]}
def restore_last_backup(driver, info) -> dict
def to_manual_eq(eq: HwEq) -> ManualEq                              # for "open in the EQ editor"
```

Drivers: `fiio.py`, `walkplay.py`, `ktmicro.py`, plus `registry.py` (VID/PID/product-name tables, limits per
model, slot maps). Packet encode/decode are **pure functions**, tested against bytes from the devicePEQ captures.
A missed reply raises `DeviceTimeout`; a malformed reply raises `DeviceProtocolError`. Both are shown to the user
in plain words.

WalkPlay band writes include the RBJ biquad at Fs 96000, scaled by 2^30 (research doc §2). Use `dsp.biquad_coeffs`
for the maths.

## Desktop (PyQt6): new "Device EQ" tab

- **Device list:** a Refresh button, then name + family + "supported / not supported (why)". It notices when a
  device is plugged in or unplugged (poll every 2 s while the tab is visible).
- **Slots:** a list, active slot marked. **Rename** stores names locally per device key, since most devices can't
  store names. **Activate**, **EQ on/off**.
- **Current EQ:** graph + band table read from the device. Actions:
  - **Edit in EQ editor:** loads it as the manual EQ.
  - **Load EQ to slot:** from **Current** (the EQ editor, the last IEM or headphone fit, or the clipboard),
    **Saved Presets** or **Recent**; fitted with warnings shown, confirm, backup, write, verify.
  - **Copy EQ / Paste EQ:** a local clipboard of one EQ, so a slot can be copied to another slot or another device.
  - **Reset to flat**, **Undo** and **Restore backup**.
- **DAC settings** (WalkPlay only): DAC filter, gain mode.
- All device I/O runs on `TaskRunner` (never the GUI thread), one operation at a time.
- `hidapi` becomes an optional dependency. Without it, the tab says how to get it (the exe bundles it).

## Android

- **Kotlin transport:** `UsbHidTransport(UsbManager, UsbDevice)`.
  - Asks for USB permission, then claims the HID interface.
  - `write` uses the interrupt OUT endpoint, or `controlTransfer` SET_REPORT when there is none.
  - `read` uses the interrupt IN endpoint with a timeout.
  - It is handed to Python (Chaquopy) as an object with `write(int, byte[])`, `read(int): byte[]?` and `close()`.
    `squigmatch_mobile/bridge.py` wraps it in a `Transport`.
- **Bridge calls** (documented in ENGINE_API.md), all JSON:
  - `hw_identify(vid, pid, product, manufacturer, serial)`
  - `hw_read(transport, info_json)` returns `{slot, eq}`
  - `hw_write(transport, info_json, eq_json, slot)` returns `{backup, verified, diffs, warnings}`
  - `hw_select(…)`, `hw_enable(…)`, `hw_restore(…)`, `hw_fit(eq_json, info_json)`
  - `hw_dac(…)` / `hw_set_dac(…)`
- **Compose:** the **Device** tab in the bottom bar.
  - It shows the same actions as the PC tab.
  - It reacts to the USB device-attached intent filter.
  - It covers the Material 3 Expressive look, a confirmation sheet before writing, and a result sheet showing the
    verify outcome.

## Tests

- **Pure packet tests:** for every command, build the packet, then parse the capture's reply bytes.
- **Driver tests on `FakeTransport`:** a scripted device that stores bands and answers reads, covering:
  - a round trip (write then read gives the same EQ within the step);
  - band-count probing (WalkPlay);
  - a timeout;
  - a refused filter type.
- **`fit_for_device` tests:** too many bands, a shelf on a device with no shelves, clamping, pregain.
- **Service tests:** a backup file is written before any write packet; a verify mismatch is reported.
- **Android:** a unit test for the Kotlin transport's report framing; bridge tests on the Python side.
- **On real hardware:** FiiO KA15, FiiO BTR17, SnowSky Melody, SnowSky Retro Nano, TRN Black Pearl, Tanchjim Bunny G
  DSP, CrinEar Protocol Max and Moondrop CHU II DSP. The app's "Copy device report" button copies the VID/PID, interfaces, report sizes and the
  last 20 packets each way, for bug reports.
