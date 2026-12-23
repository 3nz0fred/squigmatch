# Response to the 8.4.0-beta review

**Historical:** this describes 8.4.0-beta.1, not today's code. The hardening shipped in 8.5.0-beta.1, with the exceptions noted in [ROADMAP.md](ROADMAP.md).

Each point in the external review of 8.4.0-beta.1 was checked against the code before deciding what to do with it.
Verdicts:

- **Confirmed**: the code does what the review says.
- **Partly**: the finding is real but some detail is wrong.
- **Wrong**: the code does not do this.

Every accepted item has a slot in [ROADMAP.md](ROADMAP.md).

**Summary.**
- The two most serious points are real and are fixed first:
  - the Android release signing key is public;
  - neither updater checks what it downloads.
- Most of the DSP, concurrency and lifecycle points are real but small. They become one hardening release.
- Three points are wrong: the optimizer `log(0)` risk, the 480k-sample FFT on the audio thread, and the Android start-up crash.
- The Rust proposal is taken seriously but not adopted blind. It gets a time-boxed spike with a go/no-go decision.

## Security and supply chain

| # | Review point | Verdict | What we found | Action | Slot |
|---|---|---|---|---|---|
| S1 | Release APK signed with the committed debug keystore (password `android`); minify off | **Confirmed** | `build.gradle.kts` signs release with `packaging/android/debug.keystore`, which is in the public repo. | New private release key held only in CI secrets; delete the debug keystore from the repo. Turning on R8 minify is a separate, lower-priority item (it needs Chaquopy keep rules). | 8.5 hardening |
| S2 | Updater installs APKs with no verification, so a public key means anyone can ship an "update" | **Confirmed** | Android refuses an update signed by a different key, but because the key is public that check protects nothing today. | S1 fixes the root cause. S5 adds an integrity check. | 8.5 |
| — | *Side effect of S1* | — | Changing the signing key means Android will not install the new build over the old one. | Every current Android user uninstalls once, then installs again. Release notes and the in-app updater say so. Do it now, while the user base is small. | 8.5 |
| S3 | UAC TOCTOU: elevated PowerShell runs `copy.ps1` from user-writable `%TEMP%`; 120 s wait on the GUI thread | **Confirmed** (low security impact; real freeze) | Exploiting it needs code already running as the same user, which could edit APO's config anyway. The UI freeze is real: up to 2 minutes if the UAC prompt is left open. | **Done in 8.5, differently from the review.** The commands now go on the elevated process's command line (`-EncodedCommand`, which nothing can change once it starts), together with the SHA-256 of every staged file. All the files are read and checked before anything is copied; if any changed, nothing is written. No log file is written back into Temp. The wait no longer freezes the window. We did **not** adopt the user-writable `Include:` folder: APO config can load VST plugins, so a folder any program can write would let that program put code into the Windows audio engine. That is a worse trade than one UAC prompt per push. | 8.5 |
| S4 | `_cmd_quote()` leaves `%VAR%` expansion live in the update batch script | **Partly** | Stripping `"` is harmless because Windows paths can't contain it. `%` is real: a profile folder may contain `%`, which would make the path wrong and the update fail. It is not command injection. | Escape `%` as `%%`, or drop the batch script for a tiny PowerShell or exe-side swap. | 8.5 |
| S5 | No hash or signed manifest before replacing or executing binaries (desktop and Android) | **Confirmed** | Only the byte count is checked. HTTPS protects the transfer, but not a tampered release asset or a compromised account. | **Done in 8.5.** The release workflow publishes `SHA256SUMS` and `SHA256SUMS.sig`, signed with an Ed25519 key held only in CI secrets (pure-Python verifier checked against the RFC 8032 test vector). The Windows updater refuses unsigned releases, a bad signature or a hash mismatch, and deletes the download. On Android, the APK's own signature (now a private key, S1) is what the system installer enforces on every update. | 8.5 |
| S6 | Unauthenticated GitHub API: rate limit 60/h per IP; first page only (30 releases) | **Partly** | True on both platforms, once per launch. A rate-limited check is now silent (fixed in 8.4.0-beta.1). Pagination matters only once there are more than 30 releases. | Add `per_page=100`. Optionally read the `latest` endpoint plus a small `channels.json` asset instead of the list. | 8.5 |
| S7 | OPRA fetched over plain HTTP | **Confirmed** | `https://opra.roonlabs.net/database_v1.jsonl` answers HTTP/2 200. It is only EQ data, never executed, but it could still be tampered with on the way. | Switch to HTTPS (one line). | 8.5 |

## DSP, optimizer and real-time audio

| # | Review point | Verdict | What we found | Action | Slot |
|---|---|---|---|---|---|
| D1 | Unfloored `log(abs2(n))` can give NaN gradients | **Wrong** | The optimizer only uses peaking and shelf RBJ stages with finite gain (max ±30 dB). Their zeros never sit on the unit circle, so `|H|` can't reach 0. | No change needed. A floor can be added for consistency at no cost. | — |
| D2 | Complex-step does ~4 biquad evaluations per objective | **Confirmed** (a performance point, not a bug) | 1 real + 3 complex calls. Fits already run in seconds. | Analytical real gradients. Done in the Rust spike (R1) if that goes ahead; otherwise as a Python optimisation. | R1 |
| D3 | `refine()` is O(K²) and drops its evaluation count | **Confirmed** (small) | Runs only for K ≤ 24 and at most 6 rounds. The evaluation counter is understated. | Leave-one-out by subtracting each band's dB from the total; count evaluations. | 8.5 |
| D4 | Shelf with no Q defaults to 1.0, not 0.707; import keeps the first 12 lines, not the 12 strongest | **Confirmed** | Affects hand-written and third-party files only; the fitter always writes a Q. | Default shelves to 0.707; use `strongest_filters()` in `from_text()`. | 8.5 |
| D5 | Desktop `load_fit()` uses `preamp_for(filters)`, the bridge uses `preamp_for(kept)` | **Confirmed**, but the conclusion is wrong | Desktop errs on the safe side (more headroom), so it does not clip. The real problem is that the two platforms disagree. | Use `kept` on both. | 8.5 |
| D6 | Android clipping check on a 256-point grid, `cos`/`sin` in the inner loop | **Partly** | The 256-point grid is for drawing only. The clipping check uses 801 points with no refinement. Python uses 5,000 points plus refinement, so a narrow high-Q peak can be under-read by a fraction of a dB. | Match Python's search: precompute the trig and add local refinement. Add shared test vectors so both platforms must agree. | 8.5 |
| A1 | Audio callback allocates and runs Python under the GIL | **Confirmed** (small) | The allocations are small (1024-frame blocks). The GIL is the bigger risk for underruns. | Preallocate the work buffers. The real fix is native audio (R1/R3). | 8.5 / R |
| A2 | `buffer_for()` can run a 480k-sample FFT on the audio thread | **Wrong** | Every path makes the buffer *before* setting `source`, so the audio thread only ever reads it from the cache. | None. Add an assert or test so it stays true. | — |
| A3 | `source`/`mode`/`loudness_match` read outside the atomic state tuple | **Partly** | The docstring promises no lock. At worst one 21 ms block uses a stale flag. | Move all three into the `_state` tuple (cheap and tidy). | 8.5 |
| A4 | Band-count change zeroes filter state (pop); A/B has no crossfade | **Confirmed** | Audible clicks, which spoil blind A/B listening. | A 20–30 ms equal-power crossfade on A/B, mode switches and filter-structure changes. | 8.5 |
| A5 | "Delta" mode isn't silent where the EQ is flat | **Partly** ("loud" overstates it) | Measured: about −14 dB residual 1.5 octaves from a +6 dB peak, caused by phase. The comment is wrong. | Fix the comment and the tooltip. Optionally subtract a phase-matched reference so the delta reflects magnitude only. | 8.5 |

## Concurrency, lifecycle and performance

| # | Review point | Verdict | What we found | Action | Slot |
|---|---|---|---|---|---|
| C1 | `engine!!` crashes if tapped before the engine starts | **Partly**: no crash | Every `engine!!` is inside a guarded block and the cards are gated. The IEM/Headphones toggle isn't gated, so tapping it early shows an error message. A failed engine start leaves the app stuck on "Starting…". | Gate the toggle; show a real error when the engine fails to start. | 8.5 |
| C2 | `setKind()` wipes update/download state, keeps stale IDs, doesn't cancel jobs | **Confirmed** | Can start a duplicate APK download, lose an offered update, or load the wrong entry after switching. | Keep app-wide state outside the per-kind reset; clear `lastHit`; cancel search and load jobs. | 8.5 |
| C3 | Saved items: Variant and Every-reviewer controls do nothing | **Confirmed** | The controls are visible and enabled but do nothing, silently. | Remember the loaded entry per side, including for saved items. | 8.5 |
| C4 | Bridge: unlocked index read, JSON round-trip on fit, full state on every settings change | **Confirmed** (low) | About 1,800 numbers per settings tick. | Lock the read; drop the round-trip; return only what changed. Superseded if the Rust core goes ahead. | 8.5 / R |
| C5 | Drag recomputes the peak search on every mouse move | **Partly** | `set_filters` does *not* run the peak search (the preamp is passed in). There is one 5k-point search plus a redraw per move, unthrottled. | Coalesce drag updates to one per frame (~16 ms timer). | 8.5 |
| C6 | `Workspace._refresh()` runs the peak search up to 3× per spin-box change | **Confirmed** | Three searches when filters exist. | Compute the preamp once per refresh and pass it down. | 8.5 |
| C7 | Superseded tasks keep running; shutdown waits on each thread in turn | **Confirmed** | Results are thrown away correctly, but the work still runs. | Stop superseded tasks on the same channel; set every stop flag first, then wait with one shared deadline; pass the stop flag into downloads. | 8.5 |
| C8 | Hard-coded `USER_AGENT "SquigMatch/7.1"`; sessions never closed | **Confirmed** | Three different User-Agent strings in the codebase. | One User-Agent built from `__version__`; close sessions when a pool finishes. | 8.5 |

## Architecture: move the core to Rust?

**Facts checked**
- Android pins Python 3.10, numpy 1.23.3 and scipy 1.8.1. Python 3.10 reached end of life in October 2026.
- The desktop lock file uses numpy 2.2.6 and scipy 1.15.3 (it is `requirements.txt`, not `pyproject.toml`).
- Desktop `workspace.py` (78 KB) does not use the `Session` class from `squigmatch_mobile/session.py`.
- Android keeps its own `Biquad.kt` and its own undo/redo.

The duplication and the pinned stack are real.

**Our position:** agreed in direction, not yet committed. A full rewrite is weeks of work and risks the parity that the tests protect today. So:

- **R1 – Rust core spike (time-boxed):**
  - Port `dsp` and `optimizer` (with analytical real gradients) to a `squigmatch-core` crate.
  - Expose it through PyO3 for the desktop and UniFFI for Android.
  - Check it against the current Python with the existing tests (within 1e-6 dB) and benchmark a 100-band fit.
  - Go/no-go on numbers, not assumptions.
- **If go:**
  - **R2:** Android drops Chaquopy, `bridge.py`, `session.py` and `Biquad.kt` for the Rust core.
  - **R3:** the desktop moves to the core module by module, with native audio and crossfades.
  - **R4:** one shared `Session` state machine for both apps.
- **If no-go:** remove the scipy dependency on Android by porting PCHIP, the Gaussian smoothing and the box-constrained optimizer, then move Chaquopy to a supported Python.

**When:** Phase 6 (device EQ) adds USB/HID protocol code for several brands. That code should be written **once**, in whatever the core becomes. So the order is: 8.5 hardening → R1 spike → decision → Phase 6.
