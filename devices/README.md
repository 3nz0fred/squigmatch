# Device lists

SquigMatch learns about USB DACs from two signed JSON files, published as the `devices` GitHub release (not an app
release). Protocol code ships with the app; these files only add or correct device definitions for the families the
app already has drivers for (WalkPlay, FiiO, KT Micro, Moondrop, and Qudelix to read only).

| File | Schema | Read by |
|---|---|---|
| `catalogue.json` (+ `.sig`) | 1 | every version; **leave it untouched**, installed apps depend on it |
| `catalogue-v2.json` (+ `.sig`) | 2 | newer versions, tried first; they fall back to `catalogue.json` when it is missing, unsigned, too new or invalid |

Each file is cached separately (`device-catalogue-v2.json`, `device-catalogue.json`) and its Ed25519 signature is
checked on every load. The whole file is ignored when its signature, schema or `min_app` is wrong; one invalid entry
is skipped with a reason (shown in the app's device-list status) and the rest still load. Unknown fields are ignored.
Unknown quirk names reject the entry.

## Schema 2 entry

Family fields are the same as in schema 1 (`scheme` for walkplay; `report_id`, `users`, `factory`, `off`, `save`,
`switch`, `slot_echo` for fiio; `base`, `regs`, `pregain_reg` for ktmicro). On top of them:

| Field | Meaning |
|---|---|
| `name`, `vid`, `pid` | display name and USB ids (whole numbers) |
| `tokens` | upper-case words of the USB product name, matched as whole words. Used to tell devices that share an id apart (31B2:0111 is the Allegro Mini, `ALLEGRO MINI`, or the JM12, `KT02H20`), or to match by name (Retro Nano on 0A12:4007). For walkplay (schema 2 only) they just narrow an exact id match: a name alone never claims a walkplay device, because its vendor ids are shared by many makers |
| `family` | `walkplay`, `fiio`, `ktmicro`, `moondrop`, `qudelix` (read only); or, with `status: "planned"`, `moondrop_freedsp1` |
| `status`, `reason` | `supported` (default) or `planned`: recognised, no driver yet. A planned entry needs a plain `reason`; the app shows the device as recognised and refuses to write |
| `bands` | how many bands the DAC stores |
| `filters` | any of `PK LSC HSC LPQ HPQ BP AP` the DAC can store |
| `gain`, `shelf_gain` | `[min, max]` dB; `shelf_gain` is for shelves when it differs |
| `q`, `shelf_q` | `[min, max]`; `shelf_q` for shelves when it differs. These are the values as the user sets them (before any scale quirk) |
| `freq` | `[min, max]` Hz |
| `preamp`, `preamp_step`, `preamp_writable` | pre-gain range, its step (0.1, 0.5 or 1.0 dB) and whether it can be written |
| `slots` | user slots the DAC keeps (fiio: how many of `users` are used) |
| `tested` | list of `developer`, `test rig`, `community`, or `["untested"]` |
| `verified` | confirmed on hardware by SquigMatch itself (shown as verified in the app) |
| `note` | short text shown with the device |
| `quirks` | object of named corrections, below |

## Quirks

Opt-in per entry, applied by the drivers to what goes on the wire and undone on what is read back, so everything
above the driver works in the user's own terms.

| Quirk | Value | Effect | Families |
|---|---|---|---|
| `shelf_q_scale` | number | write a shelf's Q times this (1.41: the shelf plays as set) | all |
| `peak_q_scale` | number | write a PEAK's Q times this (K13) | all |
| `shelf_gain_scale` | number | write a shelf's gain times this (0.5: the DAC plays shelves at twice the stored gain) | all |
| `freq_scale` | number | write every frequency times this (0.5: the chip computes filters as if the stream ran at 24 kHz). Same as schema 1's `compensate2x` | all |
| `fill_bands` | true | the DAC always holds `bands` bands: pad with flat 0 dB bands. Walkplay and ktmicro drivers always do | fiio (no-op elsewhere) |
| `write_pacing_ms` | 0-2000 | wait this long after each band write (K13: 300) | all |
| `fs_hz` | 8000-384000 | design WalkPlay biquads for this sample rate (Protocol Micro, Echo-A: 93750) | walkplay |
| `preamp_read_only` | true | never write the pre-gain; send only when the profile's pre-gain equals the DAC's | walkplay |
| `preamp_must_equal` | number | the pre-gain is fixed at this value, never written (EPZ TP65: 0) | all |
| `no_preamp` | true | the DAC has no pre-gain (0 dB, never read or written; the Retro Nano never answers the pre-gain request over USB) | all |
| `preamp_offset_db` | -30 to 30 | the pre-gain register holds the pre-gain plus this many dB: added on write, taken off on read (JA11: 12, so an intended -24..0 dB is stored as -12..12) | fiio |
| `hs_via_ls_preamp` | true | the DSP has no high shelf. A high shelf of g dB is written as a low shelf of -g dB and g dB is added to the pre-gain (RBJ: a high shelf is the same filter as a low shelf with the gain flipped, times a gain of g). g is rounded to a whole dB because the pre-gain register is whole dB. The write is refused when the resulting pre-gain is outside `preamp`; a read returns the low shelf and the summed pre-gain, and verification compares in those terms. List `HSC` in `filters` for these DACs (Protocol Micro, Echo-A; not tested on hardware yet) | walkplay |

Fiio `users` sets: `USERS_A` (7-9), `USERS_B` (160-169), `USERS_K` (7-16), `USERS_JA11` (3 only; the JA11's "EQ off"
is slot 4, so give it `"factory": []`) or an explicit `[[id, name], ...]`.

## Publishing

Pushing a change of either file to `main` signs and publishes both lists.

1. Edit `catalogue-v2.json` (bump `version`; keep `schema` at 2). Run
   `py -3.10 -m pytest -q tests/test_hwpeq_catalogue_v2.py` and `tests/test_hwpeq_catalogue.py`.
2. Merge to `main`. `.github/workflows/devices.yml` validates and signs both files with the `UPDATE_SIGNING_KEY`
   secret (`python packaging/sign_catalogue.py devices/catalogue-v2.json`) and uploads
   `catalogue.json`, `catalogue-v2.json` and their `.sig` files to the `devices` release.
3. `sign_catalogue.py` takes a file path, reads the schema from the file, refuses a file the app would skip entries
   of, and reads the key only from the environment. It never prints or creates keys.
