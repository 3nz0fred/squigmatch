# SquigMatch roadmap

The [engine/beta preview](plans/engine-beta.md) has its own portable builds and startup baseline. Stable and beta release channels remain separate.

Stable releases come from `main`; betas come from `beta`. Each phase ships as its own beta.

## Done

| Phase | What | Release |
|---|---|---|
| 1 | MIT licence, README, landing page, public repo | 8.0.1 (stable) |
| 2 | Graph: sound regions, colours, random, fullscreen, zoom | 8.1.0 beta |
| 3 | Settings: dark / light / true-black, profiles, one-click updater | 8.2.0-beta.2 |
| 4 | Manual EQ editor, up to 12 bands (PC + Android) | 8.3.0-beta.2 |
| 5 | Preset library: My Library, Favourites, Discover (AutoEQ, OPRA) | 8.4.0-beta.1 |
| – | Hardening from the 8.4 review | 8.5.0-beta.1 |
| 6 | Device PEQ: FiiO, WalkPlay, KT Micro over USB (PC + Android) | 8.6.0-beta.1 |
| – | Target curves, Equalizer APO profile per output device, colour schemes, Air region, loading screen, Device EQ redesign (slot cards, fit preview, undo, every slot read), faster editor | 9.0.0 (stable) |
| – | Windows installer (`SquigMatch-Setup.exe`), third-party notices and privacy notes | 9.0.0 (stable) |
| – | Compare tab, theme gallery and Glass style, Load EQ to slot, device EQ over Bluetooth (FiiO Retro Nano and BTR17), rig converter (711 ↔ 5128), more supported DACs | 9.1.0 (stable) |
| – | Safer backup before a device write (9.1.1); saved lists, settings, comparisons and presets are protected from damaged files and a second window, safer share codes and downloads (9.1.2) | 9.1.2 (stable) |
| – | Connected device in Fit EQ with matching limits, new Match and Compare screens and EQ shapes on Android, Find similar on Windows and Android | 9.2.0-beta.5 (beta) |

## Next

**Local update · 30 December 2026.** Windows EQ engine work is complete on the performance branch. See the [handoff](plans/handoff-2026-12-29.md), [review](plans/eq-engine-review-2026-12-29.md) and [engineering sequence](plans/roadmap.md). The [Compose preview installer](../windows-preview/README.md#installed-windows-preview) now passes local
install, upgrade, self-test and uninstall checks with its own data folder. The [Windows checkpoint](plans/windows-checkpoint-2026-12-30.md)
records the remaining candidate checks. Release decisions remain separate.

1. **9.2.0-beta.6**: safer device writes, undo and restore; safer Equalizer APO profiles; the redesigned Match and
   Compare screens on the phone. It comes out after write tests on real devices.
2. **New EQ tab** is in the local beta source. Verify starting from a fit, a saved EQ, a file or a blank one,
   adding a shape and tone and fine-tuning bands on the phone and desktop.
3. **New Windows app**: built from the same screens as the Android app. It is in the source on the `beta` branch, not in
   the downloads yet. Done in the source: custom theme editor, Equalizer APO profile per output, About and update check,
   preset import and export, band menu, icon. Still to do: building a rig converter from two databases, start-up
   defaults, own file in Listen, chart zoom, sleep and resume, installer and start-up time.
4. **9.2.0 stable**: the new Windows app next to the current one.
5. The current Windows app is retired only when the new one does everything it does.

## Earlier plans

### 8.5 – Hardening (from the [8.4 review](review-8.4-response.md)) — done in 8.5.0-beta.1, except where noted

1. **Signing and updates (security first)**
   - Private Android release key in CI secrets; remove the debug keystore.
     *Current Android users must reinstall once.*
   - Signed `SHA256SUMS` (Ed25519) on every release, verified by both updaters.
   - OPRA over HTTPS.
   - `%` escaping in the update script; `per_page=100` on the releases API.
2. **Equalizer APO without repeated UAC** (the elevated command no longer runs a script from Temp and the window
   stays responsive; the one-time setup below is *not* done)
   - One-time elevated setup: a `ProgramData` profile folder plus a single `Include:` line in `config.txt`.
   - Elevation wait moved off the GUI thread.
3. **Audio**
   - Crossfades on A/B, mode and filter-structure changes.
   - Atomic state for every engine flag; preallocated buffers.
   - Honest "delta" wording.
4. **DSP parity**
   - Preamp from the kept bands on both platforms.
   - Shelf Q defaults to 0.707 on import; import keeps the 12 strongest bands.
   - Android peak search matches Python; shared test vectors both platforms must pass.
   - `refine()` leave-one-out by subtraction.
5. **Android lifecycle**
   - Gate the kind toggle until the engine is ready; show engine start-up failure.
   - `setKind()` keeps update/download state, cancels jobs, clears stale IDs.
   - Variant and Every-reviewer controls work for saved items.
6. **Desktop performance**
   - Drag updates coalesced to the frame rate.
   - One peak search per refresh.
   - Superseded tasks stopped; shutdown with one deadline.
   - One User-Agent built from the version.

### R1 – Rust core spike (time-boxed, then go/no-go) — deferred, see the [feasibility study](plans/rust-feasibility.md)

- Port `dsp` and `optimizer` to a `squigmatch-core` crate, with analytical gradients.
- Bind it to the desktop through PyO3 and to Android through UniFFI.
- Parity with the current Python within 1e-6 dB; benchmark a 100-band fit.
- **Go:**
  - R2: Android drops Chaquopy, `bridge.py`, `session.py` and `Biquad.kt`.
  - R3: the desktop moves to the core module by module, with native audio.
  - R4: one shared Session for both apps.
- **No-go:** remove scipy from Android and move Chaquopy to a supported Python.

### 6 – Device PEQ and DAC settings — done (8.6.0-beta.1, polished in 9.0.0)

Shipped: FiiO, WalkPlay and KT Micro over USB on PC and Android, DAC settings on WalkPlay, an Equalizer APO
profile per output device (9.0.0), and the FiiO Retro Nano and BTR17 over Bluetooth (9.1.0). Still open: Qudelix (needs Bluetooth LE) and Topping. The original plan:

- Hardware parametric EQ:
  - read and write;
  - slots, with naming;
  - upload, copy/paste;
  - choose the active slot.
- Planned brands: FiiO, Qudelix, Topping, CrinEar, Walk Play.
- DAC settings where the protocol is known.
- Software EQ per output device (Equalizer APO on Windows).
- Device protocol code is written once, in the shared core.

### Later

- R8 minify for the Android release (needs Chaquopy keep rules, or comes free with R2).
