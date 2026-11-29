# Engine bridge: what the Kotlin app calls in Python

The native Android app (Kotlin + Jetpack Compose) runs the same matching engine as the PC app, through
Chaquopy. Everything goes through one Python module, `squigmatch_mobile/bridge.py`, whose functions take
and return **JSON strings** (or plain str / int / bool), so the Kotlin side never handles Python objects.

`kind` is `"iem"` or `"headphone"`; `side` is `"source"` or `"target"`. Every call that can fail raises a
Python exception whose message is shown to the user as is (Kotlin sees a `PyException`). Calls marked
*blocking* are made from a background coroutine (`Dispatchers.IO`); all others are fast.

## Lifecycle
| Function | Returns | Notes |
|---|---|---|
| `start(home)` | `None` | Call once, first. `home` = app files dir + `/squigmatch`. Sets `SQUIGMATCH_HOME` before the engine is imported; creates one Session per kind. Safe to call again (no-op). |
| `load_index(kind, force=False)` | JSON `{"count": n}` | *blocking* (first run ≈ 1 min, then cached). |
| `progress(kind)` | `str` | Latest index/download/fit status message for that kind (poll while a blocking call runs). |

## Finding and loading
| Function | Returns | Notes |
|---|---|---|
| `search(kind, text)` | JSON list of hits | Up to 40. `[{"id", "label", "model", "brand", "reviewer", "rig", "variants": [names]}]`. `id` is stable until the index is rebuilt. Fewer than 2 characters → `[]`. |
| `load(kind, side, id, variant=0, every=False)` | JSON state | *blocking*: downloads (every reviewer's median when `every`), then returns `state(kind)`. |
| `load_saved(kind, side, saved_id)` | JSON state | *blocking*: load an item from `state.saved`. |
| `swap(kind)` | JSON state | |
| `toggle_list(kind, side, name)` | JSON state | `name` = `"favourites"` or `"owned"`. |

## Settings and fitting
| Function | Returns | Notes |
|---|---|---|
| `set_settings(kind, json)` | JSON state | Any subset of `{"n_bands", "device", "use_shelves", "max_out", "layer_prefs", "prefs": {"tilt", "bass", "treble", "eargain"}}`. `device` is a device name from `state.devices`. |
| `fit(kind)` | JSON `{"ok", "message", "state"}` | *blocking*. `ok` false with a message when nothing could be fitted (not loaded, rigs differ) or the fit was discarded because the pair changed while it ran. |
| `fit_progress(kind)` | JSON `{"running", "bands", "total", "rmse", "elapsed", "stage"}` | Poll every ~200 ms during `fit`. |
| `stop(kind)` | `None` | Ask a running fit to stop and keep its best result. |
| `export(kind, fmt)` | JSON `{"name", "text"}` | `fmt` is a key from `state.formats`. Raises when there's nothing to export. |

## `state(kind)` — everything a screen needs, as one JSON object
```json
{
  "kind": "iem", "noun": "IEM", "noun_plural": "IEMs", "index_count": 23613, "version": "7.4.0",
  "sides": {
    "source": {"loaded": true, "describe": "AFUL Performer8 by DucBloke (711)", "short": "Performer8",
               "variants": ["Default"], "variant": 0, "every": false, "favourite": false, "mine": true,
               "rig": "711", "reviewers": 1},
    "target": {"loaded": false, "describe": "No target IEM yet", "short": "", "variants": [], "variant": 0,
               "every": false, "favourite": false, "mine": false, "rig": "", "reviewers": 0}
  },
  "settings": {"n_bands": 10, "device": "Equalizer APO / Peace (PC)", "use_shelves": true, "max_out": false,
               "layer_prefs": true, "prefs": {"tilt": 0.0, "bass": 0.0, "treble": 0.0, "eargain": 0.0},
               "max_bands": 100},
  "devices": ["Equalizer APO / Peace (PC)", "..."],
  "presets": [5, 8, 10, 15, 20, 30, 50, 100], "placebo_bands": 30, "placebo": "",
  "formats": [{"key": "wavelet", "label": "Wavelet (GraphicEQ)"}, "..."],
  "saved": [{"id": 0, "label": "AFUL Performer8 — DucBloke | 711", "list": "owned"}, "..."],
  "curves": {
    "freqs": [20.0, "... 256 log-spaced Hz ...", 20000.0],
    "src": [...] | null, "tgt": [...] | null, "tgt_raw": [...] | null,
    "post": [...] | null, "eq": [...] | null, "err": [...] | null,
    "filters": [{"type": "PK", "fc": 2795.6, "gain": 4.08, "q": 2.58, "role": "fitted" | "preference"}],
    "preamp": -5.2, "error_before": 1.46 | null, "error_after": 0.12 | null,
    "warn": "", "fit_ok": true
  },
  "summary": "Error up to 8 kHz: 1.46 dB → 0.12 dB\n10 filters, preamp -5.2 dB",
  "filter_lines": "Preamp -5.16 dB\n 1. LSC ...",
  "problems": ["..."]
}
```
Curve arrays are dB values on `freqs` (level-matched exactly as the PC app shows them); `null` when that
curve doesn't exist yet (`eq` is null with no filters; `post`/`err` null until both sides are loaded).
