# SquigMatch

**Engine beta preview** · [Windows builds and portable self-test](windows-preview/README.md) · [Startup and memory report](docs/plans/engine-beta.md) · [EQ review](docs/plans/eq-engine-review-2026-12-29.md)

**Make one IEM (or headphone) sound like another.** Pick what you have and what you want from any
[squig.link](https://squig.link) database (or your own measurement files), and SquigMatch fits a parametric EQ
that turns one frequency response into the other. Use it in Equalizer APO, Wavelet, Poweramp or your DAC's PEQ app.

**[Download the latest release](https://github.com/3nz0fred/squigmatch/releases/latest)**: Windows installer and
portable app, command line, Android app and a single-file Python script. Free and open source ([MIT](LICENSE)).
Project page: <https://3nz0fred.github.io/squigmatch/>.

## New in 9.2.0 (beta)

The stable version is on the [`main` branch](https://github.com/3nz0fred/squigmatch/tree/main), and the download links here give the stable release. Beta builds are the pre-releases on the [releases page](https://github.com/3nz0fred/squigmatch/releases), or choose the Beta channel in Settings.

* **Find similar** (Compare, on Windows and Android): lists the IEMs or headphones closest to a curve you have loaded, over the whole range, one frequency band or your own range.
* **New EQ tab** (Android, and the new Windows app): start from your fit, a saved EQ, a file or a blank one, pick one of 14 shapes, set six tone sliders, then fine-tune bands. Shapes and tone never overwrite your own bands. The current Windows app does not have it.
* **Connected device in Fit EQ** (Windows and Android): a connected USB or Bluetooth EQ device appears at the top of the Device list, so the fit stays within its limits, and **Send to device** writes it.
* **SquigMatch Preview** is the new Windows app built with Compose. Where a release includes `SquigMatch-Desktop-Setup.exe`, it installs alongside the usual Qt app. See the [preview guide](windows-preview/README.md#installed-windows-preview) for data import, updates and how to switch back.

![SquigMatch on Windows: fitting one IEM to another, the response chart with the EQ and error underneath](docs/screenshots/desktop.png)

<p>
  <img src="docs/screenshots/compare.png" width="49%" alt="Compare tab: overlay IEMs, headphones, references and apply squig.link tilt preferences">
  <img src="docs/screenshots/eq-editor.png" width="49%" alt="The EQ editor: coloured band points on the graph, with a knob for every band">
</p>

<p>
  <img src="docs/screenshots/device-eq.png" width="49%" alt="Device EQ: live USB/Bluetooth DAC slot EQ, promoted actions and Quick-Load panel">
  <img src="docs/screenshots/glass-style.png" width="49%" alt="Appearance: live Glass style with frosted panels and theme presets">
</p>

<p>
  <img src="docs/screenshots/android-start.png" width="180" alt="Android app: pick what you have and what you want">
  <img src="docs/screenshots/android-result.png" width="180" alt="Android app: the result graph">
  <img src="docs/screenshots/android-export.png" width="180" alt="Android app: Next steps and EQ export">
  <img src="docs/screenshots/android-editor.png" width="180" alt="Android app: EQ editor with Sunrise band points and knobs">
  <img src="docs/screenshots/android-compare.png" width="180" alt="Android app: Compare tab with frequency response curves and references">
</p>

## Contents

* [What it does](#what-it-does)
* [Ways to run it](#ways-to-run-it)
* [Android app](#android-app)
* [Command line](#command-line)
* [Compare](#compare)
* [Device EQ](#device-eq)
* [How the fit works](#how-the-fit-works)
* [How it compares](#how-it-compares)
* [Licence](#licence)

## What it does

* **Search every squig.link reviewer at once**: about 23,000 IEMs and 3,000 headphones, with each reviewer's
  tips, nozzles and modes as variants. Load one measurement, or the median of every reviewer's. Or load your own
  measurement files.
* **Fits a real parametric EQ** (peaking and shelf filters) to IEMs and headphones, with an optimiser that adds bands
  where they help most, then moves the least useful ones. 1–100 bands; presets 5, 8, 10, 15, 20, 30, 50, 100 (above
  30 is 🧪 placebo mode: it works as well as you believe it does).
* **Target curves**: fit to a curve instead of an IEM. There are the standard targets (Harman, Diffuse/Free Field,
  ISO, KEMAR/5128 DF, Etymotic, IEF Neutral…) and reviewers' own curves (Super 22, HBB's Bad Guy, Timmy, Precog and
  many more), collected from every squig.link site. Star the ones you use.
* **Max out** follows even extreme differences as closely as your device allows: 20 Hz – 16 kHz, the most gain
  and Q, no soft limits. (Above 16 kHz measurements are mostly the test rig, so no bands are spent chasing them.)
* **Your taste on top**: tilt, bass, treble and ear-gain preferences, as extra filters or fitted in.
* **EQ editor**: edit up to 12 bands by hand, or open a fit and refine it. **Add band** fills 12 fixed set points (20 Hz – 16 kHz) lowest-free-first alongside **Remove band**; drag points on the graph, or use knobs, faders or a table. Band colour schemes (Sunrise by default, or Randomise for a new one), undo and redo, Restore and Reset, and a clipping warning with *Avoid clipping*. A **preset library** keeps your EQs and favourites, and *Discover* searches about 21,000 published EQs from AutoEQ and OPRA.
* **Compare** (Windows & Android): a squig.link-style graph of up to 10 curves from any reviewer, plus dashed **References** with tilt/bass/treble/ear-gain adjustments and your own files. Level-match them, set one as the 0 dB baseline, smooth, switch between left, right and average, and send any curve straight to Match. See [Compare](#compare).
* **Device EQ (USB & Bluetooth)**: reads and writes the parametric EQ stored *inside* supported USB DACs/dongles (FiiO, WalkPlay and KT Micro families) and paired Bluetooth DACs (FiiO Retro Nano over BLE, FiiO BTR17 10-band fixed EQ over GAIA/SPP). It reads the active slot on connect, reads other slots lazily on demand, hides slots a unit doesn't have, and shows a fit preview before every write. **Load EQ to slot** lets you write from `Current`, `Saved Presets`, or `Recent` history. Each write is backed up first and read back afterwards. New dongles on supported chips arrive through a signed schema-2 device list (`devices/catalogue-v2.json`) that updates without a new app version, and **Dump for support** gathers what is needed to add one. See [Device EQ](#device-eq).
* **Device profiles** keep a fit within what your DAC's PEQ can store (bands, gain, Q, steps).
* **Equalizer APO**: *Push to Equalizer APO* saves `<source> to <target>.txt` and makes it the active profile in one
  click (asking Windows for admin rights if needed). You can use a **different profile per output device**: one for
  your DAC, another for the speakers.
* **Exports**: Equalizer APO / ParametricEQ (Poweramp, Peace), AutoEQ, Wavelet GraphicEQ, and device tables.
* **Listen before you commit**: loudness-matched A/B with test signals or your own music.
* **My IEMs, Favourites and a library** to filter everything by brand, tips, nozzle and rig.
* **Appearance, Glass style & themes**: one live gallery with **Flat** and **Glass** (frosted panels) styles, Dark, Black and Light modes, built-in presets (**Graphite**, **Slate**, **Colourful**, **Ocean**, **Forest**, **Sunset**, **High contrast**), or your own seed-colour themes — all applied instantly with no restart on both Windows and Android.
* **Two native apps on one engine**: a Material-styled Windows app (PyQt6) and an Android app in Material 3 Expressive (Jetpack Compose), both running the same tested Python matching engine. The Android app has the same fitting, Compare, target curves, EQ editor, preset library and Device EQ (over USB and Bluetooth).
* **Updates inside the app**: choose the Stable or Beta channel in Settings. Every release is signed, and the
  updater refuses a download that doesn't match.

## Ways to run it

| | What you need | How |
|---|---|---|
| **[`SquigMatch-Setup.exe`](https://github.com/3nz0fred/squigmatch/releases/latest/download/SquigMatch-Setup.exe)** (recommended) | Nothing, just Windows | Run it. It installs for your user account only, so there is no admin prompt, into your user programs folder. You get a Start-menu shortcut and, if you tick it, a desktop shortcut. Uninstall from Windows Settings > Apps. The in-app updater keeps working. |
| **[`SquigMatch.exe`](https://github.com/3nz0fred/squigmatch/releases/latest/download/SquigMatch.exe)** (portable) | Nothing, just Windows | Double-click, from anywhere. No install and no Python required. |
| **[`squigmatch-cli.exe`](https://github.com/3nz0fred/squigmatch/releases/latest/download/squigmatch-cli.exe)** | Nothing, just Windows | `squigmatch-cli.exe match "Blessing 2" "Monarch MkIV"` (same commands as below) |
| **[`SquigMatch.apk`](https://github.com/3nz0fred/squigmatch/releases/latest/download/SquigMatch.apk)** | An Android phone (Android 7 or later) | Copy it to the phone and open it to install (allow "install unknown apps" for your file manager when asked). See *Android app* below. |
| **[`SquigMatch.py`](https://github.com/3nz0fred/squigmatch/releases/latest/download/SquigMatch.py)** | Python 3.10+ and the packages in `requirements.txt` | `python SquigMatch.py` opens the app; `python SquigMatch.py match ...` runs the CLI. It's one self-contained file you can copy anywhere; rename it to `.pyw` to start without a console. |
| The package (for development) | Same as the script | Run `python -m squigmatch` from this folder |

The Windows app shows a short loading screen while it starts: its icon, then a card with a checklist that ticks off
each part as it loads.

```bash
pip install -r requirements.txt
```

`requirements.txt` gives the oldest versions that work. `requirements-lock.txt` pins the exact versions the tests
and the released exes are built with.

### Building the script, the exes and the installer

```bash
python packaging/build.py
```

This regenerates `dist/SquigMatch.py` from the package, then builds both exes with PyInstaller
(`pip install -r requirements-build.txt`). `python packaging/smoke_test.py` then checks all three files start and work.
Use `--script` to only rebuild the script, or `--onedir` to build exe folders, which start faster but aren't a single
file. The script is generated, so never edit it by hand: change the package and rebuild.

`SquigMatch-Setup.exe` is built from `SquigMatch.exe` with [Inno Setup](https://jrsoftware.org/isinfo.php)
(`packaging/installer.iss`). The release workflow does this on GitHub; to build it yourself, install Inno Setup 6,
run `packaging/build.py`, then `packaging/build_installer.py` (add `--test` to install it silently into a temp
folder, self-test the installed copy and uninstall it again).

## Android app

`SquigMatch.apk` is a native Android app (Kotlin, Jetpack Compose, Material 3 Expressive) on the same matching
engine as the PC app. It follows your phone's light/dark setting and wallpaper colours (Android 12+). A bar at the
bottom has five tabs, **Match**, **Compare**, **Editor**, **Device** and **Presets**; each keeps its place while you visit another,
and Back returns to where you came from. **Match** walks you through three numbered steps:

1. **Pick what you have and what you want:** search squig.link (results appear as you type) or load from your saved
   IEMs, pick a variant, and optionally switch on *Every reviewer (median)*. *Browse…* opens the library with
   brand / tips / nozzle / rig filters, *Import file…* uses your own `.txt` / `.csv` measurement, and *+ Stack* /
   *Stack all* average several measurements by hand (listed with a remove button each). Favourite and Mine save to
   the same kind of lists as the PC app. The target side also has *Or use a target curve* (Harman, diffuse field,
   reviewers' own curves): the target is either a model or a curve.
2. **Fit:** 1–100 bands with presets (placebo mode included), a device profile and *Max out*; shelves,
   level match, rig conversion and tilt / bass / treble / ear-gain preferences sit under *More options*. The **Fit EQ**
   bar stays at the bottom of the screen (a normal-sized button, with progress and *Stop* beside it while it runs) and
   says what is still missing. The step you are in is pinned at the top as you scroll, and a tiny graph in
   the top bar jumps to the result.
3. **Result:** the response graph with the EQ and error underneath (drag sideways or press and hold on it to read
   values), the error before and after, the filter list and a **Listen** card (loudness-matched A/B with test sounds
   or your own music, as on the PC). Then **Next steps**: *Send to DAC*, *Edit in editor* and *Save as preset*, and
   **Export** with every format on show (Wavelet GraphicEQ or the smoothed clone, ParametricEQ for Poweramp /
   Equalizer APO / Peace, or a device PEQ table; Save, Share or Copy).

The IEMs / Headphones switch at the top keeps each kind's picks and result. The first start downloads the squig.link
index (about a minute); after that it is cached for 3 days. **Editor** has Save as preset, Export, Send to DAC and
Import file; **Presets** can open a preset in the editor or send it straight to the DAC; **Device** (opens by itself
when you plug a DAC in) lets you choose what to write: the editor EQ, the last IEM or headphone fit, or the clipboard.

**Compare** puts up to 10 curves on one chart, like a squig.link graph: add IEMs or headphones by search, *Browse* or an imported file, plus target curves (dashed). Normalise by loudness, at a frequency or by phon, set any curve as the baseline to see differences, smooth, switch between average, left and right channels (a red "!" flags a left/right mismatch), and drag on the chart to read every curve at that frequency. Each curve has a sheet for colour, level offset, pin, hide and remove, and *Use as source / target* sends it to Match; Match sides have a *Compare* button too. *Share* gives a code (and a squig.link address when every curve is from one site), sets can be saved and opened, and the visible curves export as CSV. Your last comparison is restored when the app starts. **References** (their own section, up to 4) are dashed target curves behind your curves, with their own colours; they stay when you clear the list, and a **Tilt** panel at the bottom applies squig.link's tilt, bass, treble and ear-gain adjustments to them (and to compared target curves), shown in the legend.

Equalizer APO push and the command line are PC-only. Settings (in the menu at the top of Match) has themes, start-up defaults,
profiles and the one-click updater.

**Appearance & colour themes** (Settings, on Windows and Android): choose **Flat** or **Glass** style, Light, Dark or True Black mode, a preset (**Graphite**, **Slate**, **Colourful**, **Ocean**, **Forest**, **Sunset**, **High contrast**), or build your own from a seed colour (optional secondary and tertiary colours, contrast level) and save, load, rename, duplicate and delete your themes. Everything updates live with no restart. On Android 12 and newer, *Wallpaper colours* takes the colours from your wallpaper instead (choosing a colour theme turns it off). Presets live in one file, `squigmatch/data/themes.json`, shared by both apps.

### Building the APK

```bash
python packaging/build_android.py
```

This runs the Gradle build in `android/` and copies the APK to `dist/`. It needs Java 17 or newer and the Android
SDK (Android Studio's are found automatically), and **Python 3.10** on the PATH: Chaquopy, which runs the engine
on the phone, only publishes scipy for 3.10, so the APK ships numpy 1.23.3 and scipy 1.8.1. The engine's tests
pass on those versions too, and CI checks that on every push.

Published APKs are signed with a private release key that only the release workflow holds. A build you make yourself
is signed with your own Android debug key, so it won't install over the published app (uninstall that first).
Every release also carries `SHA256SUMS` and a signature (`SHA256SUMS.sig`); the Windows and Android updaters refuse
any download that doesn't match them.

**Upgrading from 8.4 or earlier on Android:** those versions were signed with a public debug key. 8.5 uses the new
private key, so Android won't install it over the old app. Export or note your saved lists, uninstall SquigMatch,
then install 8.5. Updates install in place again after that.

How it fits together: the Compose interface (`android/app/src/main/java/app/squigmatch/android/`) calls one
Python module, `squigmatch_mobile/bridge.py`, which returns JSON (the contract is in `android/ENGINE_API.md`).
`squigmatch_mobile/session.py` holds the app's logic on top of the engine. Both are tested on the PC
(`tests/test_bridge.py`, `tests/test_mobile.py`); the Gradle build copies them and the engine into the APK.

## Command line

```bash
python -m squigmatch search "blessing 2"
```

```bash
python -m squigmatch match "Blessing 2 super" "Monarch MkIV super" --tgt-variant standard --bands 10 --out eq.txt
```

```bash
python -m squigmatch match "Blessing 2" "Truthear Hexa" --stack-all --tilt -0.3 --bass 2 --device qudelix --format device
```

```bash
python -m squigmatch match --headphones "HD 600" "HD 650" --bands 10
```

* Every word of a query must appear in the model, brand, reviewer, rig or a variant name, so add the reviewer's
  name to choose whose measurement.
* `--stack-all` takes the median of every reviewer's measurement of that model on the same rig, and reports how
  many it used.
* `--format`: `apo` (default; also AutoEq ParametricEQ.txt / Peace / Poweramp), `wavelet`, `wavelet-clone`, `device`.
* `--headphones` searches and matches headphones instead of IEMs (also works with `search`).
* `python -m squigmatch devices` lists device profiles.

## Tests

```bash
python -m unittest discover -s tests -t .
```

None of the tests use the network. They include an end-to-end GUI test that runs off-screen.
`python packaging/test_single_file.py` runs the same tests against the generated single-file script.

## Versions and releases

The project is on GitHub at <https://github.com/3nz0fred/squigmatch> (public).

* **Version numbers** are `MAJOR.MINOR.PATCH` and live in one place, `squigmatch/__init__.py`. Every release has a
  git tag (`v7.1.0`) and a section in [CHANGELOG.md](CHANGELOG.md).
* **Two channels.** `main` is the stable channel: its releases are plain versions like `8.0.1` and show as *Latest*
  on GitHub. `beta` is where new features go first: its releases are pre-releases numbered `X.Y.Z-beta.N` (for
  example `8.2.0-beta.1`), marked as pre-release on GitHub and titled "(beta)".
* **Cutting a beta** is done from the `beta` branch: `python packaging/release.py cut 8.2.0-beta.1 --push`. Stable
  releases are cut from `main`, and `cut` refuses the wrong combination (a beta on `main`, or a stable version on `beta`).
* **Day to day:** commit changes as usual and describe each one under `## [Unreleased]` in the changelog. Every
  push to `main` or `beta` runs the tests on GitHub (the *Tests* workflow).
* **To release:** run the command below with the new number. It runs the tests, moves the Unreleased notes under
  the new version, sets the version in `squigmatch/__init__.py` (the Android build reads it from there too),
  commits, tags and pushes. GitHub then builds `SquigMatch.exe`, `squigmatch-cli.exe`, `SquigMatch.py`,
  `SquigMatch-Setup.exe`, `SquigMatch-Desktop-Setup.exe` (preview) and `SquigMatch.apk` on branches with the preview job.
  It smoke-tests the Windows files and publishes them
  as a release, with `SHA256SUMS` and its signature (the *Release* workflow).

```bash
python packaging/release.py cut 7.2.0 --push
```

Add `--dry-run` to see what it would do without changing anything.

## How the fit works

1. **The level difference is free.** The overall level offset is solved in closed form on every evaluation, so no band
   is spent on a broadband level difference. A small penalty keeps the EQ centred at 0 dB in the mids, so you don't
   need a bigger preamp than necessary.
2. **Bands are added one at a time.** Each new band is tried in the six residual regions with the largest weighted area,
   the best one is kept, and then all bands are re-polished together with L-BFGS-B. The error-vs-bands plot shows where
   extra bands stop paying off.
3. **Gradients are exact.** They use complex-step derivatives of the RBJ biquad coefficients. Tests check them against
   finite differences.
4. **The treble is trusted less.** Couplers aren't reliable up there, so weights roll off above 8 kHz, smoothing
   widens from 1/12 octave at 5 kHz to 1/3 octave at 10 kHz, and what the target asks for above 10 kHz is capped
   (default +6 dB relative to the mids).
5. **Inaudible bands are dropped.** Filters under 0.1 dB are removed from the result.
6. **Big band counts stay fast.** Up to 24 bands, every band is re-polished after each addition. Beyond that, only the
   new band's neighbours (within an octave) are, with a full re-polish every 10 bands and at the end.

The reported error is level-matched RMS in dB. The "≤8 kHz" figure is the one worth reading. Two earpieces of the same
IEM typically differ by 0.3–0.4 dB, so chasing results below that fits noise.

## Layout

| Module | What it does |
|---|---|
| `dsp.py` | Frequency grid, RBJ biquads, cascade response, smoothing, alias-free resampling of FR files, K-weighted loudness |
| `squig.py` | squig.link directory → IEM and headphone database URLs, phonebook parsing (brand / short names), index cache (3 days), measurement cache (30 days) |
| `library.py` | My IEMs / headphones, Favourites (`~/.squigmatch/library.json`), brand / text / tips / nozzle filters |
| `measurements.py` | `Measurement`, median stacking across reviewers, agreement weights |
| `optimizer.py` | The fit (see above) |
| `prefs.py` | Tilt, bass, treble and ear-gain preferences built from real exportable filters |
| `rigs.py` | 711 vs 5128 handling and compensation curves |
| `devices.py` | Device PEQ limits, quantization, `~/.squigmatch/devices.json` |
| `export.py` | APO / ParametricEQ, Wavelet GraphicEQ, device tables, profile names, Equalizer APO config.txt management |
| `audio.py` | Real-time A/B with lock-free state swap and loudness-matched bypass |
| `ui/` | Main window with IEMs, Headphones, Compare, EQ editor and Device EQ tabs (`workspace.py`, `compare_tab.py` + `compare_graph.py`, `eq_editor.py`, `device_tab.py`), preset and library windows, settings, loading screen, background task runner (newest result wins), crash-proof exception hooks |
| `hwpeq/` | Device EQ: USB protocols (FiiO, WalkPlay, KT Micro), slots, fit-to-device, backups, the signed device list (`catalogue.py`) and the read-only support dump (`probe.py`). No Qt, shared with Android |
| `manual_eq.py`, `presets.py`, `online_presets.py` | The EQ editor's model, the preset library, and AutoEQ / OPRA search |
| `target_curves.py` | Standard and reviewer target curves |
| `updates.py` | The signed in-app updater (Stable and Beta channels) |
| `cli.py` | Headless commands |
| `ui/icon.py` | The app icon, drawn in code (used by the window and the exe) |
| `packaging/` | `build.py` (one command builds the script and exes), `installer.iss` + `build_installer.py` (the Windows installer), `make_single_file.py`, the exe entry points, `smoke_test.py`, `release.py` (versions, changelog, tags), `sign_release.py` |
| `android/` | The Android app: Kotlin + Jetpack Compose (Gradle project), with `ENGINE_API.md` |
| `squigmatch_mobile/` | The Android app's Python side: `session.py` (logic) and `bridge.py` (what Kotlin calls) |
| `.github/workflows/` | `tests.yml` (every push, including the engine on the Android app's numpy and scipy) and `release.yml` (every version tag) |

Caches, the error log, your library and your device list live in `~/.squigmatch` (override with `SQUIGMATCH_HOME`).

## Known limits

* **Device limits.** Only Equalizer APO's limits are verified. "Qudelix-5K" has the right band count (10), but its
  gain and Q ranges are conservative guesses. (Device EQ's own limits are per model and are checked by reading back
  every write.) Add or correct devices in `~/.squigmatch/devices.json`; an example entry
  is created on first run.
* **Cross-rig matching (711 vs 5128)** is blocked unless you install a compensation curve. No curve ships with the app,
  because the two public sources of paired measurements didn't work (as of 2026-11-07): Hangout.Audio returns HTTP 403
  for its measurement files, and listener's files aren't at the path their own config declares. If you find a reviewer
  who publishes both rigs, run:
  `python -m squigmatch derive-rig-comp --db711 <url> --db5128 <url>`, or use *Load converter…* (see Rig conversion below). Target curves are never blocked by their rig.
* **Headphone rigs.** squig.link doesn't label headphone rigs, only whether a database is a 5128. SquigMatch treats
  the rest as one "hp" group. When source and target come from different reviewers it shows a note, because GRAS,
  EARS and other rigs differ. For best results use the same reviewer for both, or stack several reviewers.
* **Names come from the reviewers.** The short names in profile file names keep each reviewer's spelling (e.g.
  "hd 650"). You can edit the name in the push dialog.
* **Missing files.** Some databases list files they don't serve. For example, `squig.link/lab/hana` returned none of
  5 sampled files. Those downloads fail with a clear message, and "Stack all" skips them.

## Compare

The **Compare** tab sits between Headphones and EQ editor. Search on the left (IEMs or Headphones) and click a result
to add its curve; **Add target…** adds a standard or reviewer target (drawn dashed) and **Add file…** a measurement of
your own. Each row has a colour swatch (click to change it), an eye to hide the curve, a pin (pinned curves survive
*Clear*), a ±20 dB offset, a variant dropdown when the reviewer measured several, and a red **!** when the left and
right channels differ noticeably. The toolbar sets how curves are levelled (loudness 300–3000 Hz, at one frequency,
or squig's phon match), a baseline curve (everything is then drawn as the difference from it), smoothing, and left,
right or average (the left and right choices are available only when a curve has separate channel files). Hover the
graph for every curve's value at that frequency.

**References** are target curves kept apart from the curves you compare (JM-1 DF and Super 22 behind a Performer 5 + 2
and a Dunu SA6, say). They have their own section on the left (**Add reference target…**, up to 4), are drawn dashed
in muted colours, can be hidden, recoloured or removed on their own, are not removed by **Clear**, and are saved in sets
and share codes (`sm2:`; older `sm1:` codes still open). The **Tilt** panel under the graph is squig.link's own
"Preference Adjustments" (tilt in dB per octave, bass shelf, treble shelf, ear gain; formulas from the graph tool's
`updateDF`): it moves references and any target curve you compare, and the legend says how ("JM-1 DF (tilt −0.8)").

### Rig conversion (711 ↔ 5128)
Two IEM measurements from different rigs are not matched or compared directly. If you want a rough match anyway,
**Load converter…** (next to the rig message in Match and Compare, or in Settings) loads a JSON file
`{"source": "...", "freqs": [...], "db": [...]}` (5128 minus 711, in dB), or builds one from a reviewer's two databases.
You are told first that a conversion is an average difference between two rigs, can be several dB off for a particular
IEM (especially above about 5 kHz and with deep insertion), and is for rough matching, not as a measurement; only
**I understand, use it** switches it on. Converted curves carry a "converted 711→5128" badge, and **Remove converter** in
Settings turns it off. **Target curves are different**: a target is a shape to aim at, not a second measurement, so its
rig never blocks a fit or a comparison. It is converted when a converter is installed and both rigs are 711 / 5128;
otherwise it is used as it is, with a one-line note ("JM-1 DF is a 5128 target; shown as-is on 711 measurements").
Rig-conversion curves published as "targets" ("711 to 5128") are not offered as targets at all.

**Share…** gives a SquigMatch code that holds the whole comparison, and a squig.link `?share=` link when every
measurement is on one site; **Import…** takes either. **Export** saves the graph as PNG or the curves as CSV, and
**Save set… / Open set…** keep named comparisons. The curves you were looking at come back when you restart.
From any curve or selection you can **Use as source / target** (opens it in the IEMs or Headphones tab), **Match A to
B** (first selected is the source, second the target, then it starts the fit) or **Stack** several measurements into
one side's average.

## Device EQ

The **Device EQ** tab reads and writes the parametric EQ stored *inside* supported USB DACs/dongles (FiiO, WalkPlay and
KT Micro families — including verified FiiO KA15, FiiO BTR17, SnowSky Melody, SnowSky Retro Nano, TRN Black Pearl v1/v2, CrinEar Protocol Max, Tanchjim Bunny G DSP and Moondrop CHU II DSP) and paired Bluetooth DACs (FiiO Retro Nano full 10-band PEQ over BLE, FiiO BTR17 10-band fixed EQ over GAIA/SPP), so a fit plays on any phone or computer the dongle is plugged into. Pick a device, pick a slot, then use **Load EQ to slot** (`Current`, `Saved Presets`, or `Recent` history) or promoted actions (**Edit in EQ editor**, **Copy EQ**, **Paste EQ**, **Reset to flat**, **Undo**, **Restore backup**). Every write is fitted to the device's limits, confirmed, backed up first and read back afterwards. Planned devices using unsupported protocols (such as Moondrop Dawn Pro 2) are recognised and listed with the reason.
**Copy device report** collects what is needed for a bug report, and **Dump for support** (Windows and Android) reads,
never writes, what is needed to add a device that isn't listed yet: USB ids, the HID report descriptor, read-only
probes of the protocols the device exposes, and a suggested schema-2 device-list entry. It needs the optional `hidapi`
package (`pip install hidapi`); the exe includes it.

On connecting a DAC, SquigMatch reads the active slot right away and reads other slots lazily when you click them (or all slots on Refresh), restoring the playing slot afterwards. Slots a unit doesn't really have are hidden. Models that always keep a fixed number of bands (the FiiO KA15 keeps 10) are written with flat bands filling the rest. See
[docs/device-peq.md](docs/device-peq.md).

**The supported-device list updates without a new app version.** Device definitions for the protocols the app
already has (new USB ids, names, WalkPlay schemes, FiiO and KT Micro limits, quirks) come from a signed schema-2 list,
`devices/catalogue-v2.json` in this repository (with `devices/catalogue.json` kept for older versions). SquigMatch downloads it at most once a day when "Check for updates on start" is on, or when you press **Check for new devices** in Settings, and checks its signature (the same key as app updates) every time it is loaded; a list that fails the check is ignored. It only downloads a public file; nothing
about you or your devices is sent. New protocols still need an app update. See
[docs/device-peq.md](docs/device-peq.md#adding-a-device-the-signed-device-list).

The protocols are ported from [devicePEQ](https://github.com/jeromeof/devicePEQ) by Jerome O'Flaherty (0BSD) and
[fiio-k13-control](https://github.com/SmookeyDev/fiio-k13-control) by SmookeyDev (MIT).

## How it compares

* **SquigMatch vs. Squiglink AutoEQ:** squig.link is a browser graph tool where each reviewer hosts a separate site. SquigMatch searches all squig.link databases at once, stacks measurements across reviewers into a median, fits 1–100 parametric bands with taste preferences and device limits, includes loudness-matched A/B listening, Compare on Windows and Android, and writes directly to Equalizer APO or supported USB & Bluetooth DACs on Windows and Android.
* **SquigMatch vs. AutoEq (`jaakkopasanen/AutoEq`):** AutoEq provides pre-computed headphone EQs and a Python/web pipeline focused on target curves. SquigMatch is a native desktop and Android app (plus CLI) built around matching any IEM or headphone directly to another model or target, with a Compare tab on both platforms, interactive EQ editor, and hardware USB/Bluetooth DAC PEQ writing—plus *Discover* search across 21,000 published AutoEQ and OPRA presets.
* **Equalizer APO, Wavelet, Poweramp, and USB/Bluetooth DAC workflow:** On Windows, *Push to Equalizer APO* saves and activates a profile per output device in one click. On Android or other players, export ParametricEQ (Poweramp, Peace), Wavelet GraphicEQ, or write the fit straight into supported FiiO, WalkPlay, and KT Micro USB DACs and paired FiiO Bluetooth DACs.

## Licence

SquigMatch's own code is released under the [MIT License](LICENSE). You can use, change and share it, including
commercially, as long as the copyright and licence notice are kept.

The current Qt Windows downloads (`SquigMatch.exe`, `squigmatch-cli.exe` and `SquigMatch-Setup.exe`) bundle PyQt6 (GPL v3) and
Qt, so those binaries are distributed under GPL-3.0-compatible terms. The source for everything is in this
repository. `SquigMatch.py` has no third-party code in it; you install the packages yourself. Every bundled
component and its licence is listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Measurements come from
squig.link and its reviewers and stay their authors' property; SquigMatch downloads them on demand.

The separate [Windows preview](windows-preview/README.md#installed-windows-preview) uses Compose,
a bundled Java runtime and the Python engine. Its installer includes `LICENSE.txt`, `PRIVACY.md`
and `THIRD_PARTY_NOTICES.md`. Java module licences are in `runtime/legal`.

What the app sends and stores is in [PRIVACY.md](PRIVACY.md): no accounts, no telemetry, only downloads.
