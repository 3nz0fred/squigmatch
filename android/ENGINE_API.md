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
| `load(kind, side, id, variant=0, every=False)` | JSON state | *blocking*: downloads (every reviewer's median when `every`), then returns `state(kind)`. A negative `id` means saved item `-(id + 1)` (so Variant / Every reviewer work on saved items). |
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

## Manual EQ
The manual EQ editor's model is `squigmatch/manual_eq.py` (no Qt); these three functions move EQs between the
app and the text files. The curve maths for the editor runs in Kotlin, so only text I/O goes through Python.
An EQ is passed as JSON: `{"preamp": -5.8, "bands": [{"type": "PK", "fc": 105, "gain": 4.1, "q": 0.7, "enabled": true}]}`
with `type` one of `PK`, `LSC`, `HSC`; `enabled: false` is a bypassed band (kept, but not in curves or the
Wavelet export). Limits: 12 bands, fc 20-20000 Hz, gain ±30 dB, Q 0.1-30, preamp -30...0 dB.

| Function | Returns | Notes |
|---|---|---|
| `eq_from_text(text)` | JSON `{"preamp", "bands", "warnings"}` | Reads Equalizer APO and AutoEq ParametricEQ text (`Preamp:`, `Filter n: ON|OFF PK|LS|LSC|LSQ|HS|HSC|HSQ|PEQ Fc .. Hz Gain .. dB Q ..`, `#` comments, CRLF, dots as decimal points). Unknown filter types and unreadable lines are skipped, each reported once in `warnings`. Never raises for bad content. |
| `eq_export(json_eq, fmt)` | JSON `{"name", "text"}` | `fmt`: `"apo"` (Equalizer APO / Poweramp / Peace, name `Manual EQ.txt`), `"autoeq"` (AutoEq ParametricEQ layout, `Manual EQ.txt`), `"wavelet"` (GraphicEQ from the enabled bands, `Manual EQ (Wavelet).txt`). Bypassed bands are written as `OFF` lines in the APO/AutoEq text. Raises `ValueError` for an unknown format. |
| `eq_from_fit(kind)` | JSON `{"preamp", "bands", "warnings"}` | The current session's fitted filters (fit plus preferences) with `preamp = dsp.preamp_for`; `bands` empty and preamp 0 when nothing is fitted. A fit with more than 12 filters opens with its 12 strongest (largest |gain|) and a note in `warnings`. |

## Presets (library and online search)
The preset library is `squigmatch/presets.py` (one library for both kinds, stored in `CONFIG_DIR/presets.json`,
written atomically; a damaged file is moved to `presets.json.bak` and the library starts empty). Online presets
come from `squigmatch/online_presets.py`: the OPRA database and the AutoEq index, each cached 7 days under
`CONFIG_DIR/cache/`. A preset is `{"id", "name", "eq", "source", "author", "details", "kind", "favourite",
"created", "updated", "notes", "stats"}`, where `eq` is the manual EQ JSON above (it may have more than 12
bands when it came from online; opening it in the editor keeps the 12 strongest) and `source` is `"mine"`,
`"autoeq"` or `"opra"`. `stats` is `{"preamp", "filters" (enabled bands), "fits" (true when the bands fit 12),
"source_label"}`. Errors are raised with a message the user can read as it is.

| Function | Returns | Notes |
|---|---|---|
| `presets_list(filter, query)` | JSON list of presets | `filter`: `"all"` or `"favourites"`; `query`: every word must match name, author or details. Sorted by name. |
| `presets_save(name, eq_json, kind)` | JSON preset | New preset in My Library. `kind`: `"iem"`, `"headphone"` or `""`. |
| `presets_rename(id, name)` | JSON preset | |
| `presets_delete(id)` | `None` | |
| `presets_favourite(id, on)` | JSON preset | |
| `presets_duplicate(id)` | JSON preset | Name gets " (copy)"; not a favourite. |
| `presets_export(id, fmt)` | JSON `{"name", "text"}` | `fmt`: `"apo"`, `"autoeq"` or `"wavelet"`. |
| `presets_import_text(name, text)` | JSON `{"preset", "warnings"}` | An APO / AutoEq text as one new preset named `name` (the file name). Raises when the text has no preamp and no filters. |
| `presets_export_all(which)` | JSON `{"name", "text"}` | `which`: `"all"` or `"favourites"`; a `.json` file that `presets_import_all` reads. |
| `presets_import_all(text)` | JSON `{"added", "skipped", "warnings"}` | Merges a SquigMatch library `.json`. A preset whose id is already there gets a new id; an identical one is skipped. |
| `online_search(query, source, kind)` | JSON list of results | `source`: `"all"`, `"autoeq"` or `"opra"`; `kind`: `"iem"`, `"headphone"` or `null`. **Blocking** the first time (downloads the indexes; then cached 7 days, the old copy is used if a download fails). Each result: `{"source", "id", "label", "author", "details", "kind", "notes", ...}`. |
| `online_preview(result_json)` | JSON preset | Fetches the EQ to look at (**blocking** for AutoEq) without saving anything; its `id` is not a library id. |
| `online_open(result_json)` | JSON preset | Fetches the EQ (**blocking** for AutoEq) and saves a copy to My Library; an identical copy already there is returned instead. Pass the result object from `online_search` as it came. |
| `online_progress()` | `str` | Latest index or download message; poll while `online_search` or `online_open` runs. |

Attribution to show in the app (both indexes are used under their licences): "Online presets from AutoEq (MIT)
and OPRA (CC BY-SA 4.0)", with the links `https://github.com/jaakkopasanen/AutoEq` and
`https://github.com/opra-project/OPRA`.
