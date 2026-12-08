# Feasibility study: converting the SquigMatch engine to Rust

Date: 2026-12-08. Branch `beta`, version 9.1.0-beta.6. Facts first (sections 1 to 5), recommendation last (section 6).

Every number carries a tag: **[measured]** = run on this machine in this study, **[counted]** = read from the repository
with a command, **[estimated]** = reasoned, not measured, **[to verify]** = not checked.

Machine: Windows 11, `py -3.10` = Python 3.10 with numpy 2.2.6 and scipy 1.15.3 **[measured]**. The Android app
pins numpy 1.23.3 and scipy 1.8.1 (from `android/app/build.gradle.kts`) **[counted]**, so phone timings are NOT covered by
the numbers below; they were not measured.

---------------------------------------------------------------------------------------------------------------------

## 1. Inventory of the engine

### 1.1 What is shipped where

- Engine = `squigmatch/` without `ui/`: 36 `.py` files, **12,270 lines** **[counted: `wc -l`]**.
- Windows UI (`squigmatch/ui`): 12,654 lines, PyQt6. Not part of an engine port **[counted]**.
- Android: Kotlin/Compose app, 21,822 lines of `.kt` **[counted]**. It runs the SAME engine through **Chaquopy**
  (`alias(libs.plugins.chaquopy)`, Python 3.10, `pip install numpy==1.23.3 scipy==1.8.1 requests`) **[counted]**.
  The `syncEngine` Gradle task copies `squigmatch/` into the app minus `ui/**`, `audio.py`, `__main__.py`.
  The Python entry point is `squigmatch_mobile/bridge.py` (1,459 lines) over `squigmatch_mobile/session.py`
  (933 lines) **[counted]**. Contract: every bridge function takes plain values and returns JSON text; slow calls
  (`load_index`, `fit`, ...) block and Kotlin polls `progress()`, `fit_progress()`, `state()` **[read from bridge.py docstring]**.
- Chaquopy was pinned to Python 3.10 because "Chaquopy publishes scipy (1.8.1) for Python 3.10 only"
  (comment in build.gradle.kts) **[counted]**. Removing scipy would lift that pin.
- Tests: 55 files, 13,840 lines, **949 collected** by pytest (`py -3.10 -m pytest --collect-only -q`) **[measured]**.
  36 of 55 test files do not import PyQt6 or `squigmatch.ui` (`grep -L`) **[counted]**; those are directly usable as an oracle.

### 1.2 Modules (lines are `wc -l`) **[counted]**

Class: **C** = pure computation, **I** = file/network/OS I/O, **P** = device protocol (bytes over a `Transport`),
**X** = platform glue.

| Module | Lines | Class | What it does | Third-party deps |
|---|---:|---|---|---|
| `dsp.py` | 318 | C | 500-point log grid, RBJ biquads, cascade response, smoothing, FR-file parse, resample | numpy, `scipy.interpolate.PchipInterpolator`, `scipy.ndimage.gaussian_filter1d` |
| `optimizer.py` | 546 | C | PEQ fit: greedy band insertion + L-BFGS-B polish rounds | numpy, `scipy.optimize.minimize` (method L-BFGS-B, with bounds and analytic gradient) |
| `compare.py` | 960 | C + small I/O | Compare view: channel views, normalise, tilt, smoothing, baseline, share links, `SetStore` JSON file | numpy |
| `manual_eq.py` | 473 | C | Manual EQ editor model | numpy |
| `loudness.py` | 130 | C | Phon normalisation (port of CrinGraph `find_offset`) | numpy |
| `band_colours.py` | 363 | C | Band colour ramps | none |
| `rigs.py` | 239 | C + I | 711 vs 5128 rig conversion | numpy |
| `measurements.py` | 128 | C | Measurement container, multi-reviewer averaging | numpy |
| `prefs.py` | 69 | C | Listener preference layer (tilt/bass/treble) | numpy |
| `export.py` | 281 | C | Equalizer APO, AutoEq, Wavelet GraphicEQ, device tables as text | numpy |
| `devices.py` | 208 | C | Device PEQ limits, quantisation | numpy |
| `squig.py` | 543 | I | squig.link directory, phonebook parse, index cache, measurement download | requests, numpy |
| `target_curves.py` | 410 | I + C | Published target curves | requests, numpy |
| `online_presets.py` | 390 | I | OPRA and AutoEq online presets | requests |
| `presets.py` | 378 | I | Preset library (JSON on disk) | none |
| `library.py` | 235 | I | Favourites / owned lists (JSON) | none |
| `updates.py` | 322 | I | Release check, download, replace the exe | requests |
| `ed25519.py` | 130 | C (crypto) | Pure-Python Ed25519 to verify update and catalogue signatures | none |
| `apo_outputs.py` | 234 | X | Windows output devices for Equalizer APO | ctypes/registry **[not read in detail]** |
| `elevate.py` | 126 | X | Admin-rights file write (Windows) | ctypes |
| `audio.py` | 302 | X | Real-time A/B audition (excluded from Android) | sounddevice, soundfile, `scipy.signal` |
| `cli.py`, `__main__.py`, `__init__.py` | 291 + 14 + 5 | X | Command line, entry point | numpy |
| `hwpeq/model.py` | 79 | P | Band/EQ/slot dataclasses, errors | none |
| `hwpeq/driver.py` | 51 | P | Driver interface and lookup | none |
| `hwpeq/registry.py` | 76 | P | Which device is this (table per family) | none |
| `hwpeq/devspec.py` | 377 | P | Schema-2 device entries | none |
| `hwpeq/catalogue.py` | 475 | P + I | Signed JSON device catalogue (uses ed25519) | none |
| `hwpeq/fiio.py` | 551 | P | FiiO USB HID PEQ | none |
| `hwpeq/ktmicro.py` | 357 | P | KT Micro USB HID PEQ | none |
| `hwpeq/walkplay.py` | 513 | P | WalkPlay USB HID PEQ | none |
| `hwpeq/gaia1.py` | 277 | P | FiiO Retro Nano, Bluetooth LE GAIA v1 | none |
| `hwpeq/gaia3.py` | 227 | P | FiiO BTR17, classic Bluetooth GAIA v3 | none |
| `hwpeq/service.py` | 639 | P | Safety rules and orchestration, called by the desktop tab and the Android bridge | none |
| `hwpeq/probe.py` | 631 | P + X | Support dump of an unknown USB device | hid |
| `hwpeq/transport.py`, `bluetooth.py`, `discovery.py`, `__init__.py` | 122 + 105 + 140 + 4 | X | Transport protocol (write/read/close), BT device classification, USB enumeration | `hid` (hidapi) |
| `hwpeq/bt_windows.py` | 551 | X | Windows Bluetooth transports | bleak, `winrt.*` (Windows only) |

Subtotals **[counted]**: pure computation about 3,715 lines (dsp, optimizer, compare, manual_eq, loudness, band_colours,
rigs, measurements, prefs, export, devices); network/file I/O about 2,700 (squig, target_curves, online_presets,
presets, library, updates, cli) plus ed25519 130; platform glue about 660 (apo_outputs, elevate, audio, hwpeq glue);
device protocol `hwpeq` 5,175 in total, of which about 3,400 is byte-level protocol logic (drivers, devspec,
catalogue, service, probe) and about 920 is transport or platform code (`bt_windows`, `discovery`, `transport`,
`bluetooth`).

Facts relevant to a port:
- Third-party surface in non-audio engine code is small: numpy (21 import sites), requests (3), hid (2), bleak/winrt
  (Windows Bluetooth only). From scipy only **three** things: `minimize(L-BFGS-B)`, `PchipInterpolator`,
  `gaussian_filter1d` (`grep` of imports) **[counted]**. `scipy.signal` is used only in `audio.py` (Windows A/B listening).
- The hardware drivers never touch USB directly. They talk to a `Transport` (write / read / close), so on Android
  Kotlin owns the USB and BLE connection and the Python driver only builds and parses bytes (`transport.py`,
  `bridge.py` "Kotlin owns the USB connection") **[counted/read]**. Bluetooth on Android is also Kotlin
  (`BleGaiaTransport.kt`); `bt_windows.py` is Windows-only.
- The engine passes JSON-like dicts and numpy arrays; the Kotlin bridge resamples every curve to 256 points.

---------------------------------------------------------------------------------------------------------------------

## 2. Measured hot spots

All numbers: this machine, Python 3.10, warm disk cache, real data from `~/.squigmatch` (index_v9_iem.json,
23,708 entries, 8.2 MB; 463 cached measurement files). Script: see "Reproduce" at the end of this section.

### 2.1 Results

| Workload | Wall time | Notes |
|---|---:|---|
| Load cached IEM index (`squig.load_cached_index`) | 82 ms min, 95 ms median (n=3) [measured] | JSON parse of 8.2 MB |
| `squig.search_index(index, "blessing")` over 23,708 entries | 44 ms (n=5) [measured] | Python loop; same for "moondrop" |
| `squig.download_measurement` from cache (2 files) | 2.7 ms (n=5) [measured] | parse of cached text |
| **PEQ fit, 10 bands** (`optimizer.fit`, default `OptimizerConfig`) | **2.68 s min, 3.07 s median (n=3)** [measured] | two real cached measurements, different IEMs |
| PEQ fit, 5 bands | 1.01 s min (n=3) [measured] | |
| `dsp.cascade_db` of the 10 fitted filters | 0.2 ms min, 0.3 ms median (n=200) [measured] | the vectorised response alone |
| `compare.render`, 6 curves, 1/6-oct smoothing | 7.1 ms min, 8.5 ms median (n=20) [measured] | |
| `compare.to_csv` of that result | 3.6 ms (n=5) [measured] | |
| Whole "match" (index 95 + search 44 + 2 loads 5 + fit about 3000 ms) | about 3.1 s [measured parts, summed] | fit is about 97% |
| Python start only (`py -3.10 -c pass`) | 105 ms median (n=5) [measured] | |
| `import numpy` | 332 ms median (n=5) [measured] | |
| `import numpy, scipy.optimize, scipy.interpolate, scipy.ndimage` | 1,406 ms median (n=5) [measured] | scipy alone is about 1.07 s |
| `import squigmatch.cli` (engine import) | 1,675 ms median (n=5) [measured] | |
| `import squigmatch.hwpeq.service` | 1,641 ms median (n=5) [measured] | |
| Frozen `dist/squigmatch-cli.exe --version` | 3.5 s median, 3.4 s min (n=3) [measured] | PyInstaller start (onefile unpack suspected, not verified) |
| `-X importtime` cumulative | `squigmatch.cli` 1,440 ms; `squigmatch.dsp` 893 ms (of which `scipy.interpolate` 856 ms); `numpy` 204 ms; `requests` 212 ms; `squigmatch.optimizer` 8 ms [measured] | |

Of the 1.6 s engine import, about 1.4 s is numpy + scipy (a scipy-free engine would skip about 1.1 s, or about 0.2 s more
without numpy) **[measured by difference]**. The engine's own code costs roughly 30 ms of import (optimizer 8, squig 8,
dsp 5.5 self time, the rest a few ms each) **[measured]**.

There is **no catalogue-wide ranking or "match all" job** in the engine: `grep` for rank/match-all finds only
`search_index` ordering and `online_presets` sorting. A "match run" is: search, load two measurements, one fit,
export. The fit is therefore the only heavy computation **[counted]**.

### 2.2 Profile of one 10-band fit (cProfile, `sort=tottime`)

Profiled total 3.42 s (cProfile overhead included; unprofiled 2.7 to 3.1 s) **[measured]**.

| Function | Calls | Self time | Where it runs |
|---|---:|---:|---|
| `dsp.biquad_coeffs` | 10,684 | 0.748 s (+0.294 s in its generator at `dsp.py:75`) | Python |
| `_Problem.__call__` (objective + gradient) | 2,665 | 0.746 s | Python |
| `_Problem._poly` | 21,366 | 0.540 s | Python |
| `scipy.optimize._lbfgsb.setulb` (the L-BFGS-B core) | 4,874 | 0.270 s | compiled Fortran/C |
| numpy `ufunc.reduce` | 30,529 | 0.132 s | compiled |
| numpy `_mean` etc | 13,378 | 0.078 s | numpy Python wrapper |
| everything else | | below 0.1 s each | |

- `minimize` was entered 101 times (`_minimize_lbfgsb`, 3.36 s cumulative) **[measured]**: the fit is many small
  L-BFGS-B runs (insert a band, polish, refine), each evaluating a 500-point, at most 10-biquad objective.
- Mean cost per objective call: 3.42 s / 2,665 = about 1.1 ms for work that is 500 points x 10 filters **[computed
  from measured]**. That is Python call and allocation overhead, not floating point work.
- Entries counted as compiled C builtins (`~` rows in cProfile) total 0.52 s = **15%** of profiled time; so about
  **85% of the fit time is Python-level code** (loops over filters, small numpy calls) **[measured]**.

Reading: a Rust port helps only that Python-level part. The compiled numeric kernels already in use (numpy ufuncs,
L-BFGS-B core) are about 15% of the fit. For `compare.render` (8 ms), indexing (44 ms and 95 ms) and measurement
parse (2.7 ms) Python is already fast enough that a user cannot perceive a gain; the 1.1 s scipy import dominates
anything else the engine does at start-up.

### 2.3 Cheaper alternative baseline (not a Rust option, measured only to bound the gain)

`cascade_db` for the final 10 filters takes 0.2 ms vectorised versus about 1.1 ms for one optimiser call **[measured]**.
This shows that restructuring `_Problem.__call__` (precompute `z` terms, one batched numpy pass for all filters
instead of per-filter `biquad_coeffs`) could plausibly give 3 to 5x on the fit without leaving Python **[estimated]**,
at the cost of numpy-level work only. That is the fair comparison for any Rust gain claim.

### 2.4 Reproduce

```
cd "C:\Users\Freddie\Documents\Claude Squig"
# index / search / fit / compare numbers (script kept outside the repo, in the session scratchpad):
#   uses squig.load_cached_index, search_index, download_measurement (network stubbed off so only cached
#   files load), optimizer.fit(src.spl, tgt.spl, OptimizerConfig(n_bands=10), valid=src.valid & tgt.valid),
#   compare.render(CompareSet with 6 CurveRef from compare.ref_from_measurement, loaded dict)
#   timing = time.perf_counter, min/median of n runs; profile = cProfile.Profile + pstats sort 'tottime'
py -3.10 -X importtime -c "import squigmatch.cli" 2> imp.txt      # import cost (cumulative column, microseconds)
sort -t'|' -k2 -n imp.txt | tail                                   # top importers
py -3.10 -c "import time,subprocess;..."                           # start-up: subprocess [py,-3.10,-c,"import squigmatch.cli"] x5, median
dist\squigmatch-cli.exe --version                                  # frozen start-up
py -3.10 -m pytest --collect-only -q | tail -1                     # 949 tests
```

The profile script was a throw-away in the session scratchpad
(`...\scratchpad\prof.py`); the five calls above are enough to rebuild it.

---------------------------------------------------------------------------------------------------------------------

## 3. What Rust would replace, and with what

Crate facts below were read from the crates.io API on 2026-12-08 (`max_stable_version`, total downloads)
**[measured: curl https://crates.io/api/v1/crates/NAME]**. Fitness for this project is **[to verify]** unless stated.

| Python today | Rust candidate | Fact checked | Gap or risk |
|---|---|---|---|
| numpy arrays | `ndarray` 0.17.2 (161 M downloads) or plain `Vec<f64>` | exists | The engine's arrays are 500-point vectors; plain slices suffice. |
| biquad coeffs, cascade response, `sos_response`, smoothing, `loudness` | plain Rust | n/a | Straightforward; about 600 lines of Python (dsp + loudness + manual_eq math). |
| `scipy.ndimage.gaussian_filter1d` (`mode="nearest"`) | hand-written (truncated Gaussian kernel, scipy default truncate=4.0 sigma) | no crate verified | About 30 lines; must copy scipy's kernel radius and edge mode to match. |
| `scipy.interpolate.PchipInterpolator` | hand-written PCHIP (Fritsch-Carlson), or the `interp` crate 2.1.2 | crate exists; PCHIP support **[to verify]** | About 50 lines; deterministic, easy to golden-test. |
| `scipy.optimize.minimize(method="L-BFGS-B", bounds, jac)` | `lbfgsb` crate 0.1.1 (21 k downloads, updated 2025-08) or `argmin` 0.11.0 (5.9 M downloads; has L-BFGS but **box constraints not confirmed**) | versions and downloads measured | **The one real gap.** No widely used pure-Rust L-BFGS-B was found. The `lbfgsb` crate is young (0.1.x) **[to verify: is it a port or FFI to the Fortran/C code, licence, Android and MSVC build]**. Options: use it; write a projected-gradient or L-BFGS with box clamping by hand; or ship the original C L-BFGS-B via FFI. Any substitute converges differently, so fits will differ slightly from Python (see section 5). |
| `levenberg-marquardt` 0.15.0 / `nalgebra` | exist | not applicable: the engine uses L-BFGS-B, not least squares | Only relevant if the optimiser is redesigned. |
| `requests` | `reqwest` 0.13.5 (1.0 G downloads) | exists | On Android, TLS root certs and a runtime need handling **[to verify]**; or let Kotlin do HTTP and pass bytes in. |
| `json`, dataclasses | `serde` / `serde_json` 1.0.157 | exists | The squig.link phonebook has irregular fields; needs `serde_json::Value` handling in `squig.parse_phonebook` (about 160 lines). |
| `hid` (hidapi) | `hidapi` 2.6.7 (11.5 M downloads) | exists | Wraps the same C library; Windows is fine; Android has no hidapi, Kotlin keeps the USB host API and the Rust driver stays transport-agnostic (as the Python drivers are now). |
| `bleak` + `winrt` (Windows BLE and RFCOMM) | `btleplug` 0.13.5 (2.2 M downloads) for BLE; `windows` 0.101.0 crate for RFCOMM (classic Bluetooth SPP, used by the BTR17 GAIA v3 driver) | exist | btleplug has no classic RFCOMM; the `windows` crate (Windows.Devices.Bluetooth.Rfcomm) would be used directly **[to verify]**. Windows-only; Android Bluetooth stays Kotlin. |
| `ed25519.py` (pure Python) | `ed25519-dalek` 3.0.0 | exists | Trivial swap; must accept the same signature and key encoding (`.sig` files, `device-catalogue*.json.sig`). |
| `sounddevice`, `soundfile`, `scipy.signal` in `audio.py` | `cpal` 0.18.2 + a decoder crate (e.g. `symphonia`, **not checked**) + hand-written biquad `sosfilt` | cpal exists | Windows-only A/B audition; port last or never (302 lines). |
| `ctypes` Windows calls (`elevate.py`, `apo_outputs.py`) | `windows` crate | exists | 360 lines, low value. |
| Chaquopy bridge (`bridge.py`) | PyO3 0.30.1 (330 M downloads) / UniFFI 0.33.0 (20.6 M) / `jni` 0.22.4 | exist | See section 4. |

Honest gaps, in order of risk:
1. **L-BFGS-B** (bounded quasi-Newton). Without it the fit changes character; this is the single place where "port the code"
   is not "translate the code". It also means the 85% Python-level time can be removed but the iteration path will not be
   bit-identical.
2. **Floating-point reproducibility**: results quantised to device steps (0.1 dB, Q steps) can flip by one step if a
   fit lands slightly differently. Exports will not be byte-identical to older releases.
3. `scipy` PCHIP and Gaussian filter: small, deterministic; low risk.
4. Everything else (HTTP, JSON, HID, signatures, text export) has a maintained Rust equivalent.

---------------------------------------------------------------------------------------------------------------------

## 4. Integration options

Tooling on this machine **[measured]**: `cargo`, `rustc`, `rustup` are **not installed** (`cargo --version` fails; no
`~/.cargo`, no `~/.rustup`). `C:\Program Files (x86)\Microsoft Visual Studio` exists (contents not inspected, so the MSVC
linker and Windows SDK are **[to verify]**). Android SDK exists at `%LOCALAPPDATA%\Android\Sdk` with
build-tools, cmdline-tools, emulator, platforms, system-images, but **no `ndk` folder** **[measured]**: an NDK would
have to be installed for any Rust-on-Android build. Python 3.10 (for the maturin target) is installed. CI is GitHub
Actions (`release.yml`) and already builds the exe, CLI and APK; it would need Rust toolchains and Android targets added.

Current binaries **[measured: `dist/` sizes, APK member sizes via zipfile]**:

| Artifact | Size | Breakdown |
|---|---:|---|
| `dist/SquigMatch.exe` | 100.0 MB | PyInstaller; contents not decomposed |
| `dist/squigmatch-cli.exe` | 98.3 MB | PyInstaller; not decomposed |
| `dist/SquigMatch.apk` | 128.7 MB file; 125.1 MB compressed members | below |

APK compressed members: `assets/chaquopy/` 80.0 MB (of which per-ABI numpy/scipy/requests bundles
`requirements-x86_64.imy` 22.6 MB, `requirements-arm64-v8a.imy` 18.3 MB, `requirements-armeabi-v7a.imy` 17.3 MB,
`requirements-common.imy` 13.6 MB, bootstrap-native 4.2 MB, stdlib about 6 MB); `lib/` 26.7 MB (x86_64 10.2, arm64 10.1,
armeabi-v7a 6.3; mostly `libpython3.10.so` 2.2 to 3.4 MB and `libcrypto_python.so` 2.7 to 4.5 MB per ABI); Kotlin/Compose
dex 13.6 MB (3 files). So the **Python payload (Chaquopy assets + native libs) is about 107 MB of 125 MB (86%)**
**[computed from measured]**. Note the APK includes the x86_64 emulator ABI, which a phone-only release would not need.

### (a) Rust core as a Python extension (PyO3 + maturin), used by the existing apps

Mechanics: a `squigmatch_core` crate with `#[pyfunction]`s for the hot path (first `fit`, then `cascade_db`, smoothing,
resample); `maturin build` produces `cp310-win_amd64` wheels for the Windows app (PyInstaller picks up the `.pyd`) and
Python code calls it where it calls `optimizer.fit` today, with the pure-Python version kept as fallback and as oracle.
On Android, the extension would need a wheel built for Chaquopy's Python 3.10 on each of arm64-v8a, armeabi-v7a and
x86_64 with the NDK, and added to the `pip { install(...) }` block or a local wheel; whether Chaquopy accepts custom
native wheels built with maturin (its own tags and sysroot) is **[to verify]**. PyO3 on Android is possible in general
**[to verify for Chaquopy specifically]**.
- Pros: incremental; every one of the 949 tests keeps working; UI and bridge untouched; each function is swapped
  and A/B-checked separately; scipy can be dropped only if all three scipy calls are replaced.
- Cons: still ships the full Python runtime (APK stays about 125 MB; scipy removal could save roughly the 58 MB of
  per-ABI `requirements-*.imy` if numpy is dropped too, which needs all numpy use gone **[estimated]**); two toolchains in CI;
  numpy 1.23 versus 2.x ABI differences if arrays are passed as `numpy` objects (avoid: pass `bytes`/lists).
- Realistic gain: the fit 3 s to roughly 0.05 to 0.3 s **[estimated: 500 points x 10 biquads is tens of microseconds
  per call in compiled code, 2,665 calls plus Python optimiser glue; not measured, no Rust here]**. Start-up gain only
  if scipy is removed (about 1.1 s **[measured by difference]**).

### (b) Rust core + Kotlin via UniFFI/JNI on Android, dropping embedded Python

Mechanics: the whole engine (sections 1 rows C, I, P) in Rust, exposed through UniFFI (0.33.0) as Kotlin bindings
(`cargo ndk` builds `.so` per ABI); `bridge.py`/`session.py` (2,393 lines) are reimplemented in Rust or Kotlin; Chaquopy and
the Python runtime are removed. Hardware transports stay in Kotlin and pass bytes, as now.
- APK effect **[estimated]**: remove about 107 MB Python payload; a Rust core with `serde_json`, HTTP and ed25519 is
  typically a few MB per ABI (no number measured); expected APK in the low tens of MB, roughly 20 to 30 MB with three ABIs
  (guess, to be replaced by a measured size after a spike). Start-up of the engine becomes milliseconds instead of the
  Python boot plus 1.4 s of numpy/scipy import (Android phone times not measured).
- Pros: smallest and fastest Android app; no Python 3.10/scipy 1.8.1 pin; one language for Windows CLI and Android.
- Cons: Windows still has the Python engine unless (c) or a second consumer of the Rust core is done; a full port of
  about 12,300 engine lines plus 2,393 bridge lines before parity; Kotlin tests (Android unit tests exist) and
  `tests/test_bridge*.py`, `test_mobile*.py` must be re-expressed; the update/signature chain changes.

### (c) Full Rust desktop app (egui / iced / Slint / Tauri) replacing PyQt6

Mechanics: Windows app and CLI in Rust, sharing the core from (b). Candidates: egui 0.38.0, iced 0.14.0, Slint 1.19.1,
Tauri 2.13.0 (web UI) **[crates.io facts measured]**. The PyQt6 UI is 12,654 lines with a custom graph, EQ editor with
knobs, theming, colour presets, Compare chart and A/B audio.
- Pros: single native exe (could be roughly a tenth of 100 MB **[estimated]**), no Python at all, no scipy import.
- Cons: largest scope; the UI rewrite has no oracle among the 949 tests (13 test files import PyQt6/ui; GUI tests are
  the hardest to port); the user-facing parity items in `docs/plans/next.md` (themes, band colours, compare, drag-and-drop
  graph editing) are all UI work; loses the Windows/Android shared Python UI-adjacent logic only if (b) is not done first.

---------------------------------------------------------------------------------------------------------------------

## 5. Effort, risk and test strategy

### 5.1 Size to port (lines are Python lines **[counted]**; Rust size and time **[estimated]**)

| Piece | Python lines | Depends on | Notes |
|---|---:|---|---|
| Fit core: `dsp` response/smoothing/resample + `optimizer` | 864 | needs L-BFGS-B decision | Option (a) first target; biggest measured win |
| Compare / manual_eq / loudness / export / devices / rigs / prefs / measurements | about 2,850 | numeric only | Needed only by (b) and (c); Python speed is already fine here (8 ms) |
| Network + storage (squig, target_curves, online_presets, presets, library, updates, ed25519) | about 2,800 | reqwest, serde, dalek | Needed by (b)/(c) only |
| `hwpeq` protocol drivers, service, catalogue | about 3,400 | none | Needs hardware re-verification (see 5.3) |
| `hwpeq` platform (HID, Windows BLE/RFCOMM) | about 1,700 incl. `probe` | hidapi, btleplug, `windows` | Windows-only |
| Android bridge/session | 2,393 | UniFFI | Option (b) only |
| PyQt6 UI | 12,654 | UI toolkit | Option (c) only |

Rule-of-thumb Rust output is usually similar to or somewhat larger than the Python source in lines **[estimated]**.
Option (a) first stage (fit core, about 900 Python lines): on the order of 1,200 to 1,800 Rust lines plus tests, about 2 to 4
focused weeks **[estimated]**, dominated by the L-BFGS-B decision. Option (b): the whole 12,300 engine plus 2,400 bridge
lines, about 15,000 Python lines, order of 3 to 6 months **[estimated]**. Option (c): add the 12,654-line UI, plus,
**[estimated]**, another 3 to 6 months. These are order-of-magnitude figures, not measured.

### 5.2 Test strategy: the Python code as oracle

- 949 tests collected; 36 of 55 test files are engine-only (no Qt). Pure functions (`dsp`, `compare.render`, `export`,
  `manual_eq`, `loudness`, `devices`) can be checked **exactly** (floating point to about 1e-9) by dumping golden JSON from
  Python (inputs plus outputs) and replaying it in Rust `#[test]`s.
- The **optimiser cannot be golden-compared exactly** if L-BFGS-B is replaced. Gate on results, not path: for a set of
  N real pairs from the cache (use the 463 cached measurements), require weighted RMSE (`OptimizeResult.rmse_db`) within a
  stated tolerance of Python's (for example not worse than +0.02 dB on 95% of pairs) and identical band count.
  The existing `tests/test_optimizer.py` expresses properties, which can be re-run against the PyO3 function with no change
  if Python calls it. Tolerances here are a proposal, not measured.
- Device drivers are byte-exact: `tests/hwpeq_sim*.py`, `test_hwpeq_*` use `FakeTransport` and can feed the same packet
  scripts to a Rust driver; assert identical bytes written and identical parse results.
- Smoke test `packaging/smoke_test.py` already requires that the exe and the Python script produce **exactly the same
  EQ**; a Rust fit would need a deliberate decision (compare to tolerance, or make the Rust fit the only fit on every
  platform) **[counted/read]**.

### 5.3 What would break or need re-verification

- **Device drivers verified on hardware** (FiiO, KT Micro, WalkPlay, GAIA v1/v3: about 3,400 lines): the
  test simulators prove bytes against the code's own model, not against a device. A Rust rewrite needs the same
  hardware re-checked on the DACs the user owns (see memory "Owned audio devices"); do not port these without that
  budget. Packet quirks are encoded in many small fixes (`test_hwpeq_device_fixes.py`) that a rewrite can silently drop.
- **Signed updates and the catalogue**: `ed25519.py` verifies `.sig` files. Switching to `ed25519-dalek` must keep
  the same keys and signature format; the update installer in `updates.py` (322 lines, replaces the running exe) is
  tied to PyInstaller layout. The Android release key and the Ed25519 update key must not change (see memory
  "Release signing keys").
- **Device catalogue** (`devices/catalogue*.json`, signed): format unchanged; code reading it must tolerate all of it.
- **Exports and saved data**: preset JSON, compare sets, share links (`encode_share` uses zlib + base64), library
  files in `~/.squigmatch` must stay byte-compatible so old data loads. Any float-rounding change shifts exported text.
- **Phone performance and numpy/scipy versions** on Android are untested here; the 3 s fit may be 2 to 3x slower on
  a phone **[estimated, not measured]**, which strengthens the case for (a) or (b) but is not proven.
- **CI**: the private release workflow has an open exit-hang blocker (docs/plans/next.md, "IN FLIGHT"); adding Rust and NDK
  targets enlarges a pipeline that is not green yet.
- **Beta/stable policy**: `main` is stable 9.0.5; Rust work can only ship on `beta`.

---------------------------------------------------------------------------------------------------------------------

## 6. Recommendation (opinion; separate from the facts above)

Verdict: a full Rust conversion is feasible but only the **fit core** has measured payback. The user-visible problem
is a 3 s fit (and a 1.1 s scipy import at start-up). The rest of the engine is already fast: compare 8 ms, index 95 ms,
search 44 ms. Do not start with Windows UI replacement (option c) or device drivers.

### Staged plan with gates

**Stage 0 (days, no Rust): baseline.** Rewrite `_Problem.__call__` and `dsp.biquad_coeffs` to batch all filters in one numpy
pass. Gate: fit 10 bands improves at least 3x on this machine with the same results (tests green). If it does, the Rust
gain over this is smaller than the headline 3 s suggests, and that changes the value of stage 1. Also run the same
fit on a real phone through the existing debug APK to get the missing Android number.

**Stage 1 (spike, about 1 week): can we build it?** Install rustup + MSVC target and Android NDK. Build a PyO3/maturin
`squigmatch_core` exposing only `cascade_db` and a objective+gradient function, call it from `optimizer._Problem`
(scipy L-BFGS-B stays). Gates: (1) `.pyd` loads in the PyInstaller exe; (2) a wheel installs under Chaquopy on the
phone and in the emulator (arm64-v8a and x86_64); (3) per-call objective cost falls from about 1.1 ms to 0.05 ms or lower;
(4) 949 tests pass with the Rust path on and off. Stop here if (2) fails: then choose between Windows-only gain and (b).

**Stage 2 (2 to 4 weeks): full Rust fit.** Port `optimizer.fit` with a bounded L-BFGS (evaluate the `lbfgsb` crate
against the original on 100+ cached pairs first). Gates: RMSE within tolerance on at least 95% of cached pairs, 10-band fit
at most 0.5 s on this machine (Python 3.0 s), identical results at device quantisation on at least 99% of pairs, plus
removal of `scipy.optimize` from the fit path.

**Stage 3 (optional, decide on data): drop scipy and numpy** (PCHIP, Gaussian filter, resample in Rust). Gate: engine
import under 0.4 s (now 1.65 s) and APK smaller by the measured amount.

**Stage 4 (only if Android size or speed still matters): option (b)** with UniFFI, after the Rust core covers the engine's
computation and storage (the 12,300-line scope), keeping Kotlin as the USB/BLE owner. Gate: Android parity tests
(`test_bridge*`, `test_mobile*`) re-expressed against the Rust API and passing; APK measured, not guessed.

**Not recommended now:** port of `hwpeq` drivers (hardware re-verification cost, no speed problem there), the
PyQt6 UI (option c), `audio.py`, `elevate.py`, `apo_outputs.py`.

Decision input needed from the user: whether the 3 s fit and the 1.1 s scipy import are what hurts (stages 0 to 3 answer
that), or whether the goal is a small, Python-free app (stage 4, much larger scope).

## Lead's check (2026-12-08)

Re-measured independently with `py -3.10 tools/bench_fit.py` (in the repo, fixed synthetic curve, no network):
one 10-band fit ≈ 3.2 s; top own-time functions are `dsp.biquad_coeffs` (14k calls), the objective `__call__`
and `optimizer._poly` — Python-level per-filter maths — while scipy's compiled L-BFGS-B (`setulb`) is ≈ 0.3 s.
This confirms finding 3 and supports doing Stage 0 (vectorise the objective in numpy) before any Rust.
The original index/search/compare timing script was not kept in the repo; only the fit is reproducible here.
