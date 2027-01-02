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
| `load_local(kind, side, name, text, mode="replace")` | JSON state | Uses the text of a REW / squig style `.txt` or `.csv` file (header lines, `#`/`*` comments, tab / space / comma / semicolon columns and decimal commas are fine; at least 20 points in 10 Hz – 24 kHz) as a side. `name` is the file name (extension dropped; a leading BOM in `text` is ignored). `mode` `"replace"` makes it the whole side; `"stack"` adds it to the side's stack (an empty side, or a target that is a target curve, is replaced instead: a curve isn't averaged with measurements). Raises `ValueError` if the text isn't a frequency response, the file is already in the stack, or its rig differs from the stack's (a file has rig `unknown` and takes on the stack's). The Windows Import file. |
| `stack_add(kind, side, id, variant=0)` | JSON state | *blocking*: downloads index entry `id` (one variant) and adds it to the side's stack (`+ Stack`; on an empty side it just loads it). Raises `ValueError` for a rig that differs from the stack's, a measurement already in the stack, or a side that changed while it downloaded. |
| `stack_all(kind, side)` | JSON state | *blocking*: `Stack all`: replaces the side with every reviewer's measurement of the loaded model (same as `load(..., every=True)` on the side's entry). Raises if the side wasn't loaded from the index. |
| `stack_remove(kind, side, index)` | JSON state | Removes member `index` (`sides[side].stack[i].index`) from the stack; removing the last one empties the side. Any fitted EQ is dropped (it was for another pair). |
| `stack_clear(kind, side)` | JSON state | Empties the side (`Clear stack`). |
| `browse(kind, filters)` | JSON `{"total", "matched", "rows"}` | The library browser (the PC library window). Uses the index already loaded; downloads nothing. `filters` is JSON: `{"scope": "all"｜"owned"｜"favourites", "text", "brand", "tips", "nozzle", "rig", "variants_only", "sort": "model"｜"brand"｜"reviewer"｜"rig"｜"variant"｜"fav"｜"mine", "desc", "limit", "offset"}` (all optional, `limit` defaults to 300, at most 2000, `offset` defaults to zero). `text` needs every word in brand, model, reviewer or a variant name; `tips` / `nozzle` need the word in a variant name (when either is set, matching variants are listed one by one, else one row per model); `rig` is exact; `variants_only` keeps models with 2+ variants. `total` = entries in the scope, `matched` = rows passing, `rows` = up to `limit` results starting at zero-based `offset` after filtering and sorting. IDs stay relative to the original index or saved list. A row: `{"label", "model", "brand", "reviewer", "rig", "variant_label", "whole", "curve", "local", "fav", "mine"}` plus `"id"`, `"variant"`, `"variants"` for an index row (`load(kind, side, id, variant)` / `stack_add`) or `"saved_id"` for a saved row (`load_saved`). |
| `browse_brands(kind, scope="all")` | JSON list | Distinct brands of the scope, case variants merged, for the brand filter. |
| `list_toggle_entry(kind, entry_key, name)` | JSON `{"in_list": bool}` | Toggle a Browse row without loading it. Use a Compare key, including negative saved IDs. Optional fields are `variant`, `whole` and the saved row's `label` for stale-row detection. |
| `toggle_list(kind, side, name)` | JSON state | `name` = `"favourites"` or `"owned"`. |

## Settings and fitting
| Function | Returns | Notes |
|---|---|---|
| `set_connected_device(info_json)` | the entry name (JSON string) or `null` | `info_json` is the selected Device EQ device (`hw_identify` JSON) or `null`/empty to clear. A supported device with a writable slot becomes the first entry of `state.devices` (plain name) and `state.connected`, and is selected for both kinds; clearing removes it and restores the previous device only where it was still selected. A repeat push of the same device never re-selects. Shelves are locked off unless the device has both LSC and HSC types. An unreadable device counts as none. |
| `set_settings(kind, json)` | JSON state | Any subset of `{"n_bands", "device", "use_shelves", "max_out", "layer_prefs", "smoothing", "agreement", "rig_comp", "norm_mode": "average"｜"frequency", "norm_hz", "limits": {"min", "max", "boost", "cut", "q", "rolloff", "cap"}, "prefs": {"tilt", "bass", "treble", "eargain"}}`. `device` is a device name from `state.devices` (plain, never with Kotlin's " (connected)" label, which is ignored); a name that isn't there keeps the current device and does not raise. A connected device (`set_connected_device`) is the first entry of `state.devices` and `state.connected`; `settings.shelves_wish` is the shelf switch as asked for while `settings.shelves_locked` forces it off. Numbers are clamped to the PC app's ranges (tilt ±3, bass/treble ±12, ear gain ±8, bands 1-100, level match 100-5000 Hz, limits as `state.settings.limit_bounds`); a value that isn't a number raises. |
| `target_curves(kind, force=False)` | JSON list | *blocking* the first time. Target curves, starred (favourite) ones first, then standard targets, then reviewers': `[{"id", "label", "name", "category", "reviewer", "rig", "starred", "sources"}]`. `target_curve_list(kind)` is the same list again, fast, after a star changed. |
| `load_curve(kind, id)` / `load_curve_ref(kind, ref_json)` | JSON state | *blocking*: make a listed curve, or a saved one (`{"name", "reviewer", "rig", "base_url", "url"}`, as `state.settings.target_curve` and profiles have it) the target. A curve can't be swapped to the source. |
| `fit(kind)` | JSON `{"ok", "message", "state"}` | *blocking*. `ok` false with a message when nothing could be fitted (not loaded, rigs differ) or the fit was discarded because the pair changed while it ran. |
| `fit_progress(kind)` | JSON `{"running", "bands", "total", "rmse", "elapsed", "stage", "eq", "history"}` | Poll every ~200 ms during `fit`. `eq` is the EQ so far on the 256-point grid (null before the first band) for the live preview; `history` is `[[bands, dB], ...]`. |
| `stop(kind)` | `None` | Ask a running fit to stop and keep its best result. |
| `export(kind, fmt)` | JSON `{"name", "text"}` | `fmt` is a key from `state.formats`. Raises when there's nothing to export. |

## `state(kind)` — everything a screen needs, as one JSON object
```json
{
  "kind": "iem", "noun": "IEM", "noun_plural": "IEMs", "index_count": 23613, "version": "7.4.0",
  "sides": {
    "source": {"loaded": true, "describe": "AFUL Performer8 by DucBloke (711)", "short": "Performer8",
               "variants": ["Default"], "variant": 0, "every": false, "favourite": false, "mine": true,
               "rig": "711", "reviewers": 1, "stacked": false,
               "stack": [{"index": 0, "name": "AFUL Performer8", "reviewer": "DucBloke", "variant": "", "rig": "711", "local": false}]},
    "target": {"loaded": false, "describe": "No target IEM yet", "short": "", "variants": [], "variant": 0,
               "every": false, "favourite": false, "mine": false, "rig": "", "reviewers": 0, "stacked": false, "stack": []}
  },
  "settings": {"n_bands": 10, "device": "Equalizer APO / Peace (PC)", "use_shelves": true, "max_out": false,
               "layer_prefs": true, "prefs": {"tilt": 0.0, "bass": 0.0, "treble": 0.0, "eargain": 0.0},
               "max_bands": 100, "device_connected": false, "shelves_locked": false, "shelves_wish": true},
  "devices": ["Equalizer APO / Peace (PC)", "..."], "connected": null,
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
`curves` also has `error_full_before` / `error_full_after` (over the matched range `range_hz`), `spread`
(`{"source"|"target": {"lo", "hi"}}` curve arrays for a side with several reviewers), `ranges` (the By frequency
range table rows), `history` (error after each band count of the last fit), and `notes` (hints such as "Press Fit
EQ ..."). `settings` also has `limits`, `effective_limits` (Max out's own while it is on), `limit_bounds`,
`smoothing`, `agreement`, `rig_comp`, `norm_mode`, `norm_hz`, `norm_hz_range`, `limit_defaults`, `locked` (settings the
chosen device fixes), `wish` (the user's own values for them), `band_cap` and `target_curve`.

Curve arrays are dB values on `freqs` (level-matched exactly as the PC app shows them); `null` when that
curve doesn't exist yet (`eq` is null with no filters; `post`/`err` null until both sides are loaded).

## Manual EQ
The manual EQ editor's model is `squigmatch/manual_eq.py` (no Qt); these three functions move EQs between the
app and the text files. The curve maths for the editor runs in Kotlin, so only text I/O goes through Python.
An EQ is passed as JSON: `{"preamp": -5.8, "bands": [{"type": "PK", "fc": 105, "gain": 4.1, "q": 0.7, "enabled": true}]}`
with `type` one of `PK`, `LSC`, `HSC`; `enabled: false` is a bypassed band (kept, but not in curves or the
Wavelet export). Limits: 12 bands, fc 20-20000 Hz, gain ±30 dB, Q 0.1-30, preamp -30...0 dB. The two export functions take more than 12 bands.

| Function | Returns | Notes |
|---|---|---|
| `eq_from_text(text)` | JSON `{"preamp", "bands", "warnings"}` | Reads Equalizer APO and AutoEq ParametricEQ text (`Preamp:`, `Filter n: ON|OFF PK|LS|LSC|LSQ|HS|HSC|HSQ|PEQ Fc .. Hz Gain .. dB Q ..`, `#` comments, CRLF, dots as decimal points). Unknown filter types and unreadable lines are skipped, each reported once in `warnings`. Never raises for bad content. The editor's "Import file…" reads the picked file and sends its text through this same call. A Wavelet `GraphicEQ:` line is fitted to bands, see below. |
| `eq_fit_stop()` | `"{}"` | Gives up on a GraphicEQ fit that is running; that `eq_from_text` call then answers with no bands and a reason. |
| `eq_export(json_eq, fmt)` | JSON `{"name", "text"}` | `fmt`: `"apo"` (Equalizer APO / Poweramp / Peace, name `Manual EQ.txt`), `"autoeq"` (AutoEq ParametricEQ layout, `Manual EQ.txt`), `"wavelet"` (GraphicEQ from the enabled bands, `Manual EQ (Wavelet).txt`). Bypassed bands are written as `OFF` lines in the APO/AutoEq text. Every band is written, also more than 12. Raises `ValueError` for an unknown format. |
| `eq_export_named(json_eq, name, fmt)` | JSON `{"name", "text"}` | As `eq_export`, with the file named after `name` (`<name>.txt`, or `<name> (Wavelet).txt`); every band is written. |
| `eq_history_list()` | JSON list `[{"id", "label", "kind", "source", "created", "band_count", "preamp", "eq"}]` | Recent EQs, newest first (at most 30). |
| `eq_history_record(label, eq_json, source, kind="")` | JSON entry | `source`: `"match"`, `"device_write"` or `"editor"`. |
| `eq_history_clear()` | `"[]"` | Empties the history. |
| `qt_import_message()` | text or `null` | Desktop: what the worker copied from the Qt app at this start (`--import-from`), given once. |
| `eq_from_fit(kind, full=False)` | JSON `{"preamp", "bands", "warnings", "filters"}` | The current session's fitted filters (fit plus preferences) with `preamp = dsp.preamp_for`; `bands` empty and preamp 0 when nothing is fitted. `filters` is how many the fit has. By default a fit with more than 12 filters opens with its 12 strongest and a note in `warnings` (editor, presets). `full=true` keeps every filter: use it for `apo_desk_*`, `ab_desk_*`, `hw_plan` / `hw_write` (the device applies its own limit). `eq_export` and `eq_export_named` write every band; `presets_save` takes at most 12. |

**GraphicEQ (Wavelet) text.** Used when there is no switched-on `Filter` line. The curve is fitted to at most 12 bands, and `preamp` is set so that preamp plus bands plays like the line (a `Preamp:` line is added to it). Preamp plus bands never goes above 0 dB: where the line does, it is lowered, and `warnings` says by how much (the other way round for a line below the -30 dB preamp floor). `warnings[0]` starts with `Wavelet`: `Wavelet fit within X dB: N bands (20 Hz to 16 kHz).`, where X is the largest difference from the line over that range, lowering left out; or `Wavelet curve ...` with the reason when `bands` is empty. Commas are read as decimal points, except thousands marks in frequencies (`10,000`); a curve wrapped over several lines is read whole or refused; unreadable points are counted and left out; above 200,000 characters or 5,000 points it is refused.

**Time.** A fit takes 0.1 to 2 s on a PC and several times that on a phone, and gives up after 20 s with what it has: call it off the UI thread and show that it is running. Only the newest fit runs; a newer curve, or `eq_fit_stop`, ends an older one.

Band colours of the EQ editor (`band-colours.json` in the data folder, the same file as the PC app's). Every change loads, edits and saves under the file's lock; each of the first four answers `{"scheme", "names", "stops": {name: ["#RRGGBB", ...]}, "editing": ["#RRGGBB", ...]}` (`editing`: the colours in use, thinned to 2-5, as a scheme editor starts).

| Function | Returns | Notes |
|---|---|---|
| `band_colours_get()` | the shape above | Built-ins, then saved schemes, then `Custom`. A missing or unreadable file gives the defaults. |
| `band_colours_save(name, stops_json)` | the shape above | 2 to 5 colours; replaces a saved scheme of that name and uses it. `ValueError` for a bad colour or a built-in name. |
| `band_colours_choose(name)` | the shape above | `ValueError` for a name that isn't offered. |
| `band_colours_delete(name)` | the shape above | The scheme in use falls back to `Sunrise`; one already gone is no error; a built-in is a `ValueError`. |
| `band_colours_preview(stops_json, n, light)` | `{"colours"}` | The ramp of `n` band colours, lowest frequency first. |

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

## Compare (many curves on one graph)
One comparison for the whole app (not per kind); the maths is `squigmatch/compare.py` (spec:
`docs/plans/squig-compare.md`). Errors are raised with a message for people, like everywhere else. `cap` is the
Android soft limit: pass `10` and the engine refuses a new curve beyond it (`ValueError`); leave it out (`None`) and
there is no limit. An already-listed curve is never refused, and every call that returns the list takes `cap` only to
echo it back as `cap` in the result.

A curve (`curves[i]` of `cmp_get`) is `{"id", "kind": "measurement"|"target"|"local", "label", "colour": "#RRGGBB",
"offset_db", "hidden", "pinned", "rig", "base_url", "model", "variant", "file", "name", "reviewer", "url",
"loaded": bool, "channels": n files, "channels_available": true when a left and a right file exist}`. Colours are
taken from a 10-colour palette (`palette` in `cmp_get`, first unused). `cmp_get` also returns `"norm":
{"mode": "band"|"hz"|"phon", "hz": 500, "phon": 60}` (`band` = the 300-3000 Hz mean is 0 dB, the default; `hz` = 0 dB
around that frequency; `phon` = squig.link's loudness match, levels land near the phon value), `"baseline_id"`,
`"smoothing_oct"` (`0` or `1/24`, `1/12`, `1/6`, `1/3`; display only), `"channel"` (`"avg"` = linear-amplitude mean of
left, right and seatings, `"L"`, `"R"`), `"count"`, `"cap"`, `"channels_available"` (any curve has both channels: enable
the channel switch), `"smoothings"`, `"norm_hz_range"`, `"norm_phon_range"`, `"offset_range"`.

| Function | Returns | Notes |
|---|---|---|
| `cmp_get(cap=None)` | JSON state (above) | |
| `cmp_add(kind, entry_key, variant=0, cap=None)` | JSON state | *blocking* (downloads; the 30-day cache applies). `entry_key` is JSON `{"id": n}` (a `search` / `browse` id) or `{"base_url", "model", "rig"}`. `variant` is an index into the entry's variants. Raises `ValueError` at the cap or for an unknown entry. |
| `cmp_add_target(target_id, kind="iem", cap=None)` | JSON state | *blocking*. `target_id` is an id from `target_curves(kind)`, or the JSON reference a profile stores (`{"name", "reviewer", "rig", "base_url", "url"}`). Drawn dashed. |
| `cmp_add_local(name, text, cap=None)` | JSON state | The text of a REW / squig `.txt` / `.csv` (as `load_local`). Raises `ValueError` if it isn't a frequency response. Local curves cannot be shared or restored from a saved set. |
| `cmp_set(patch_json, cap=None)` | JSON state | Any subset of `{"norm": {"mode", "hz" 20-20000, "phon" 10-100}, "baseline_id": id or null, "smoothing_oct", "channel", "curves": {id: {"colour", "offset_db" (±60), "hidden", "pinned", "label"}}}`. Nothing changes if any part is invalid (`ValueError`). Variant changes are `cmp_remove` + `cmp_add`. |
| `cmp_remove(curve_id, cap=None)` | JSON state | Removing the baseline curve clears the baseline. |
| `cmp_clear(keep_pinned=True, cap=None)` | JSON state | |
| `cmp_render(points=256, cap=None)` | JSON render result (below) | Fast (no network). With `cap`, only the first `cap` curves are drawn and `truncated` counts the rest. |
| `cmp_share()` | JSON `{"code": "sm2:...", "squig_link": url or null}` | `code` always round-trips the whole comparison (curves with site, variant, colour, offset, pin, plus the settings) and needs no server. `squig_link` (`<site>/?share=Name_1,Name_2`, what a squig.link graph opens) is only given when every measurement is from one site; a file name that really contains `_` is ambiguous on squig sites. |
| `cmp_import_share(text, mode="replace", cap=None)` | JSON `{"notes": [...], "state": cmp_get()}` | *blocking* (downloads every curve, six at a time). `text` is a `sm2:` code (`sm1:` codes still open) or a squig link with `?share=` (names are looked up in the loaded index, so load the index first; a link's targets are not resolved). `mode` `"replace"` or `"add"` (adds the curves only). Curves that fail to download stay listed (`loaded: false`, in `missing` when rendering) with a note. `ValueError` for text that is neither, or damaged. |
| `cmp_csv()` | JSON `{"name", "text"}` | Header `frequency_hz,<label>...`, 479 rows at 1/48 octave from 20 Hz, visible curves only, as drawn (normalised, smoothed, offset, baseline applied). |
| `cmp_sets_list()` | JSON list `[{"id", "name", "created", "updated", "curves"}]` | Newest first. Stored in `compare-sets.json`; a damaged file is moved to `.bak`. |
| `cmp_sets_save(name)` | JSON row | The same name (any case) replaces that set. |
| `cmp_sets_load(set_id, cap=None)` | JSON `{"notes", "state"}` | *blocking*. Replaces the comparison. |
| `cmp_sets_delete(set_id)` | JSON list (as `cmp_sets_list`) | |
| `cmp_to_match(curve_id, kind, side)` | JSON state of `kind` | Loads the curve on that side of Match like a normal load (a target curve only as `"target"`; a measurement found in the index keeps its variant list). The comparison is unchanged. |
| `find_similar(kind, curve_id, n=25, range_key="10k", rig_policy="same", treble_half=True, lo_hz=None, hi_hz=None, fetch_online=True)` | JSON `{"freqs", "base", "range_key", "lo_hz", "hi_hz", "rig_policy", "treble_half", "checked", "stopped", "fetched_online", "note", "similar": [...]}` | *blocking*. Ranks measurements by level-matched closeness. `curve_id` is a compare curve id, an index id or a negative saved id. At most 25 results. `range_key`: `full`, `10k`, `sub_bass`, `bass`, `low_mids`, `mids`, `presence`, `treble`, `air`. `rig_policy`: `same` or `compensated`. |
| `find_similar_progress()` | JSON `{"running", "fraction", "stage", "log", "checked", "total"}` | Poll during `find_similar`. |
| `find_similar_stop()` | JSON `{"stopped": true}` | Stops the running search. |
| `shape_bands(shapes_json, amount=4.0, reverse=False, device_json=None)` | JSON list of bands | Bands for the given EQ shape ids, optionally within device limits. |

### References, tilt and the rig converter

**References** are target curves (or a measurement added "as reference") kept in their own list, `references` in `cmp_get`
(same row shape as `curves`; `ref_cap` is 4, `ref_palette` the four muted colours). They are drawn dashed, are normalised
like every curve, are never the baseline unless `baseline_id` names one, are not touched by `cmp_clear`, do not count toward
the `cap` of curves, and are saved in sets and share codes (`sm2:`; `sm1:` codes still open, without references or tilt).
`cmp_remove(id)` also removes a reference. **Tilt** is squig.link's "Preference Adjustments" (graphtool.js `updateDF`
L1506-1527): `tilt` in `cmp_get` is `{"tilt_db_oct", "bass_db", "treble_db", "ear_db"}` (all 0 by default; `tilt_ranges`
gives each `[min, max]`: tilt ±4 dB/oct, bass and treble ±15 dB, ear ±10 dB). It is applied to references and to compared
target curves only (the series carry `"tilt": "tilt −0.8, bass +6"` and their `label` gains " (tilt −0.8)").

| Function | Returns | Notes |
|---|---|---|
| `cmp_ref_add_target(target_id, kind="iem", cap=None)` | JSON state | *blocking*. `target_id` as in `cmp_add_target`. `ValueError` for a rig-conversion or Δ curve ("…not a target…Load converter") and past 4 references ("Up to 4 references"). |
| `cmp_ref_add(kind, entry_key, variant=0, cap=None)` | JSON state | *blocking*. A measurement explicitly added as a reference (keys as `cmp_add`). |
| `cmp_ref_remove(ref_id, cap=None)` | JSON state | |
| `cmp_ref_set(patch_json, cap=None)` | JSON state | `{"references": {id: {"colour", "offset_db", "hidden", "label"}}, "tilt": {"tilt_db_oct", "bass_db", "treble_db", "ear_db"}, "baseline_id": ...}`, any subset; `"tilt": {"reset": true}` zeroes the tilt. (`cmp_set` accepts the same keys.) Nothing changes on a `ValueError`. |

**Rig converter** (711 ↔ 5128; `squigmatch/rigs.py`). A *target curve* never raises a warning or blocks anything over its
rig: it is converted when a converter is installed and both rigs are 711 / 5128, otherwise it is drawn as it is and
`render["notes"]` / `series[i]["note"]` hold one line ("JM-1 DF is a 5128 target; shown as-is on 711 measurements."). Only
IEM measurement against IEM measurement keeps `rig_warning` (which says "no compensation curve is installed": offer
*Load converter…*). A converted series has `"converted": "5128→711"` (show a badge "converted 5128→711"); Match's state has
`curves.converted` (`"converted 5128→711"` or `""`). `cmp_get().converter` is the next call's result.

| Function | Returns | Notes |
|---|---|---|
| `rig_converter()` | JSON `{"installed", "source", "points", "acknowledged", "ack_text"}` | `ack_text` is the plain-words note to show first. |
| `rig_converter_import(text, acknowledged=False)` | JSON as `rig_converter()` | `text` is a JSON file `{"source": "...", "freqs": [Hz, ...], "db": [5128 minus 711, ...]}` (8-5000 points, increasing, covering at least 100 Hz-10 kHz, within ±30 dB). `ValueError` with a message for a broken file, and with "...confirm before..." when `acknowledged` is not `true`: the app shows `ack_text` with "I understand, use it" / "Cancel" and calls again with `true`. Validate first by calling with `false`. |
| `rig_converter_remove()` | JSON as `rig_converter()` | Deletes the converter and the remembered acknowledgement. |

`cmp_render` result:
```
{"freqs": [20.0, ..., 20000.0],                  // `points` log-spaced values
 "series": [{"id": "a1b2c3d4", "label": "Kiwi Ears Performer 8s — Rev", "colour": "#E4572E", "dashed": false,
             "kind": "measurement", "db": [0.12, ...], "hidden": false, "pinned": false, "rig": "711",
             "offset_db": 0.0, "channels_available": true,
             "imbalance": {"flag": true, "worst_db": 3.0, "lo_hz": 301.0, "hi_hz": 2990.0, "score": 9.6} | null,
             "reference": false, "tilt": "", "converted": "", "note": ""}],   // references have "reference": true
 "y_range": [-15.0, 15.0], "y_center": 0.0,       // y_center is the phon value in phon mode (and 0 with a baseline)
 "baseline_id": null,
 "rig_warning": "",                                // text when the curves are from different rigs
 "rig_target": "711", "notes": [], "missing": [], "truncated": 0}
```
`imbalance.flag` is CrinGraph's "!" (show it next to the label); `worst_db` is the mean left-right difference over the
worst region (`lo_hz`..`hi_hz`). Curves from different rigs are converted to the first (or the baseline's) rig only when a
711/5128 compensation curve is installed; otherwise they are drawn as measured and `rig_warning` says so.

## Device EQ (hardware PEQ over USB)
The EQ stored inside USB DACs and dongles (`squigmatch/hwpeq/`, spec `docs/device-peq.md`). Kotlin owns the USB
connection: `device/UsbHidTransport.kt` (`UsbHidTransport(UsbManager, UsbDevice)`, needs USB permission) offers
`write(int reportId, byte[] payload)` (sends `[id] + payload` zero-padded to the interrupt OUT endpoint's packet
size, or SET_REPORT when there is none), `read(int timeoutMs): byte[]?` (`[id] + payload`, `null` on timeout) and
`close()`. It is passed as the `transport` argument; `bridge._KotlinTransport` wraps it in the Python `Transport`
protocol and keeps the last 20 packets each way per device (for `hw_report`). Open one per operation, close it
after, and run one call at a time (all of these block on the device; errors are plain-words `DeviceError`s).
`info_json` is the text `hw_identify` returned; every call re-identifies from its `vid`/`pid`/`product`/
`manufacturer`/`serial`, so limits and slots always come from the registry. EQs are the manual EQ JSON above.

| Function | Returns | Notes |
|---|---|---|
| `hw_identify(vid, pid, product, manufacturer, serial)` | JSON device | `{"key", "vid", "pid", "product", "manufacturer", "serial", "family", "model", "supported", "note", "types", "disabled_slot", "max_bands", "slots": [{"id", "name", "writable"}], "pregain_min", "pregain_max", "gain_min", "gain_max", "q_min", "q_max", "fc_min", "fc_max", "interface", "usage_page", "can_disable"}`. Never raises: an unknown device has `supported: false` and a `note` saying why. Names and serial need USB permission on Android; identify after it is granted. |
| `hw_identify_bt(name, address)` | JSON device or `null` | One bonded Bluetooth device (`BluetoothDevice.name`, `.address`): `null` when it isn't a FiiO device, else the `hw_identify` JSON (vid and pid 0, family `gaia1` / `gaia3` / `unsupported`, `key` `bt:<address lowercase, no colons>`) plus `"bt"` (`"ble"` = Retro Nano, GAIA v1 over BLE GATT; `"spp"` = BTR17, GAIA v3 over classic RFCOMM; empty when there is no channel, e.g. BTR11 with `supported: false` and a `note`), `"address"` and `"needs_audio"` (the DSP only answers while audio plays: Kotlin streams silence for the whole operation). Pass the JSON back to every other `hw_*` call: infos with `bt`/`address` are re-identified through `squigmatch.hwpeq.bluetooth.identify_bluetooth(product, address)` instead of the USB registry. Needs no transport. |
| `hw_catalogue_status()` | JSON `{"version", "source", "devices", "checked", "error", "skipped"}` | The signed device list that adds or overrides device definitions without an app release. `source` is `built-in` (version 0) or `downloaded`; `devices` is the number of valid entries; `checked` is the ISO-8601 time of the last completed download check or null; `error` is plain words or null; `skipped` lists why individual entries were ignored. Never raises. No transport. |
| `hw_catalogue_refresh(force)` | same JSON as `hw_catalogue_status` | Downloads and verifies (Ed25519, same key as app updates) a newer list; without `force` at most once per 24 h. Blocks on the network (up to ~30 s), so call it off the main thread, e.g. at start when update checks are on and from a "Check for new devices" button with `force` true. Never raises: a failure is in `error`. The next `hw_identify` uses the new list; compare `version` before and after to know whether to re-identify. |
| `hw_read(transport, info_json)` | JSON `{"slot", "eq", "pregain", "freqs", "curve_db", "dac", "slots", "disabled_slot"}` | Active slot id (null if unknown); `eq` is the editor shape plus `warnings` (bands the editor can't show, a positive pre-gain shown as 0); `pregain` is the device's own value in dB; `curve_db` is the device curve (dB, no pre-gain) at `freqs` (~256 log-spaced points). Also remembers the EQ as what that slot holds (`source` "read"; see `hw_known`). |
| `hw_fit(eq_json, info_json)` | JSON `{"eq", "warnings"}` | What the device would store (strongest bands kept, values clamped and rounded, pre-gain without clipping). Raises with the reason for a filter type the device can't store. No transport. |
| `hw_plan(eq_json, info_json, label=None)` | JSON `{"eq", "warnings", "method", "reasons", "rms_db", "max_db", "max_at_hz", "exact", "freqs", "original_db", "device_db"}` | The fit preview (`service.plan_fit`), no transport; 3 to 7 s when the EQ must be re-fitted, so run it off the main thread. `eq` is what the device would store (write that, not the original: a re-fit differs from a plain trim). `method` is `direct` / `trimmed` / `refit`; `reasons` are plain-English bullets; `rms_db`/`max_db`/`max_at_hz` say how far the device curve is from the asked one (mean level removed); `exact` is true when nothing had to change. `original_db` and `device_db` are dB at `freqs` (~256 points). Raises only for an unsupported device. |
| `hw_known(info_json)` | JSON `{"freqs", "slots": [{"slot", "eq", "pregain", "saved", "source", "curve_db"}], "missing": [ids]}` | What each slot last held (FiiO devices only report the active slot). `saved` is ISO-8601 local time, `source` is `read`, `written` or `restored`. Slots never seen are absent. No transport. |
| `hw_remember(info_json, slot, eq_json, source)` | `"{}"` | Notes what `slot` holds; `eq_json` is an editor EQ or a device EQ (`{"pregain", "bands"}`). `hw_read`, `hw_write` and `hw_restore` already do this, so Kotlin rarely needs to. |
| `hw_audio(info_json)` | `"true"` / `"false"` | Does it look like a DAC, dongle or headphone amp rather than a mouse or keyboard receiver (registry, then product-name rules; no sound-device list on Android)? The screen hides the rest unless "Show all USB devices" is on, and also counts a USB audio-class interface as audio. No transport. |
| `hw_write(transport, info_json, eq_json, slot, label="")` | JSON `{"backup", "verified", "diffs", "warnings", "state_available", "state_error"?, "slot", "eq", "pregain", "freqs", "curve_db", "dac", "slots", "disabled_slot"}` | Fits, selects and confirms the slot, backs it up, writes, reads back and compares. Raises with nothing written for an unwritable or unconfirmed slot or an EQ that can't be fitted. A failure after the backup raises problem `write_incomplete` (slot may be partly written). If only the final state read fails, the result has `state_available: false`, `slot` is the written slot, `eq` what was read back straight after writing, `dac` `{}`. `warnings` are the fit's. |
| `hw_select(transport, info_json, slot)` | `hw_read` JSON | Makes `slot` active; the slot is read back. |
| `hw_enable(transport, info_json, on)` | `hw_read` JSON plus `{"enabled"}` | EQ on or off (off may be a special slot: `disabled_slot`). |
| `hw_restore(transport, info_json, then_slot=None, backup_path=None)` | JSON `{"restored", "slot", "restored_slot", "verified", "diffs", "replaced_backup", "warnings", "state_available", "state_error"?, "active", "eq", "pregain", "freqs", "curve_db", "dac", "slots", "disabled_slot"}` | Writes `backup_path` (must be in this device's own backup folder, else problem `bad_backup`) or, without one, the newest backup taken before a write. What the slot holds is saved first (`replaced_backup`; restoring it undoes the restore). `slot` is the slot it went into; with `then_slot` (a slot id, or `disabled_slot` for "EQ off") that slot is made active afterwards; `active` is the active slot read back at the end (null if unknown). A failure after the backup raises problem `restore_incomplete`. Raises when there is no backup. |
| `hw_backups(info_json)` | JSON `{"freqs", "backups": [{"path", "slot", "slot_name", "saved", "kind", "bands", "pregain", "summary", "eq", "curve_db"}]}` | This device's backups, newest first. `kind` is `write` (taken before a write) or `restore` (what a restore replaced); `saved` is ISO-8601 local time; `bands` counts enabled bands; `summary` is a short line such as "5 bands, preamp -4 dB: 100 Hz +3, ...". No transport. |
| `hw_dac(transport, info_json)` | JSON object | DAC settings, name to value; `{}` when none. |
| `hw_set_dac(transport, info_json, name, value_json)` | JSON object | Changes one setting (`value_json` is a JSON value); returns the settings. |
| `hw_report(info_json, extra)` | `str` | Text for "Copy device report": ids, registry verdict, `extra` (Kotlin's interface and endpoint description) and the last 20 packets each way. No transport. |
| `hw_read_all(transport, info_json)` | `hw_read` JSON plus `{"read", "missing"}` | Selects and reads every slot, then selects the playing one again. `missing` lists slot ids this unit refuses. |
| `hw_read_slot(transport, info_json, slot_id)` | `hw_read` JSON plus `{"slot_id", "slot_eq", "read", "missing"}` | Reads one slot and restores the playing one. |
| `hw_dac_labels()` | JSON `{setting: {"label", "options": [{"value", "label"}]}}` | Labels for the `hw_dac` settings. No transport. |
| `hw_names(info_json)` | JSON `{slot id: name}` | The user's slot names, kept locally. No transport. |
| `hw_rename(info_json, slot, name)` | as `hw_names` | Empty `name` goes back to the device's own. No transport. |
| `hw_probe(transport, info_json, descriptor_b64)` | JSON `{"text": str, "suggestion": object\|null}` | "Dump for support" for ANY plugged-in USB device, supported or not. `info_json` is what the other `hw_*` calls take (only `vid` and `pid` are required, so a device `hw_identify` called unsupported works); `descriptor_b64` is the HID report descriptor of the interface the `transport` is open on, base64, or `""` when unknown (the probes are then chosen by USB vendor id). Sends only whitelisted READ packets (WalkPlay band and pre-gain reads, FiiO GET band count / slot / pre-gain / band, KT Micro register reads), never a write, save or reset. Takes up to ~15 s: call it off the main thread. `text` is the human-readable dump to copy, share or save (USB ids and strings, parsed descriptor, every packet sent and received, the registry's verdict, the suggested entry); `suggestion` is a `devices/catalogue-v2.json` entry draft (`family`, `vid`, `pid`, `name`, ..., `verified: false`, `note`) or `null` when nothing answered. Never raises for a silent device. |

### Bluetooth transports
Same three methods as `UsbHidTransport` (the `device/DeviceTransport.kt` interface; the report id is always 0), so every
`hw_*` call that takes a `transport` works unchanged. Needs `BLUETOOTH_CONNECT` (runtime permission on Android 12+;
only bonded devices are used, nothing is scanned). Open one per operation, close it after.

- `BleGaiaTransport(Context, address)` (Retro Nano, GAIA v1): connects GATT over LE (retried), discovers service
  `00001100-d102-11e1-9b23-00025b00a5a5`, settles ~1 s, enables notifications on `...1102...` before anything is sent.
  `write` = one write-with-response of exactly the payload to `...1101...` (serialised); each notification is one
  entry, `read` returns `[0] + value`. The LE side must be paired: an authentication failure says so in plain words.
- `SppGaiaTransport(Context, address)` (BTR17, GAIA v3): RFCOMM socket to the SPP UUID (secure, then insecure, discovery
  cancelled first). `write` sends the payload as it is (the driver builds the whole `FF 03 flags len ...` frame);
  a reader thread cuts the stream into frames (`GaiaFrameSplitter`) and `read` returns `[0] + frame`.
- `SilencePlayer(Context, address)`: 48 kHz stereo PCM16 zeros on an `AudioTrack` (media, music) pinned to the A2DP
  output when known, no audio focus requested (the user's music is neither paused nor ducked). Started before the
  connect, ~1.2 s lead-in, released after the operation. Used when `needs_audio` is true.

### Problems (errors the UI acts on)

An exception reaches Kotlin as its message only (both bridges). For errors with a code, `problem_details(message)` returns
JSON `{"code", "data"}` for that message, else `null`. Messages are one line; the last 20 are kept.

| Code | `data` | Meaning |
|---|---|---|
| `write_incomplete` | `backup`, `slot`, `device` | The slot may be partly written; restore `backup`. |
| `restore_incomplete` | `backup` (what was there before), `restoring`, `slot`, `device` | The same, during a restore. |
| `bad_backup` | `backup` | Not a readable backup of this device; nothing written. |
| `device_busy` | | Another SquigMatch window or app is using the device; nothing done. |
| `apo_reserved_name` | | The profile name is `config`, Equalizer APO's own file; nothing changed. |
| `apo_changed` | | The assignment is no longer the file that was shown; nothing removed. |
| `apo_admin_declined` | | Windows' permission question was refused; nothing changed. |
| `apo_changed_meanwhile` | | A file changed while Windows asked; nothing written. Not asked again. |
| `apo_admin_failed` | | The elevated copy failed; the message says what was left. |
| `apo_admin_timeout` | | The elevated copy didn't finish in time; the outcome is unknown. |
| `apo_foreign_file` | `file`, `path` | A file SquigMatch didn't write has that name; push again with `overwrite=true` after asking. |
| `apo_block_unreadable` | `config_path` | SquigMatch's block in config.txt was edited; nothing changed. |
| `apo_reaches_nothing` | | No output would play the profile; nothing changed. |
| `apo_encoding` | | config.txt's encoding can't hold the file name; nothing changed. |
| `apo_write_failed` | `config_backup` | Reading or writing APO's folder failed; the message says what was left. |

## Desktop Equalizer APO

| Function | Returns | Notes |
|---|---|---|
| `apo_desk_status()` | JSON `{"found", "config_dir", "default_file", "block_readable", "outputs": [{"guid", "label", "active", "apo_installed", "assigned"}], "assignments": [{"guid", "label", "file", "connected"}]}` | Assignments are read from SquigMatch's block in config.txt. `assignments` is what can be removed, unplugged outputs included; guid `""` is the default. |
| `apo_desk_remove(output_guid, expected_file, config_dir_override=None, allow_admin=False)` | JSON `{"ok", "message", "backup", "needs_admin", "record_saved"}` | Takes one profile (`""`: the default) out of SquigMatch's block, after a dated copy of config.txt. Refused when the assignment is no longer `expected_file`. |
| `apo_desk_preview(eq_json, name, output_guid=None, config_dir_override=None)` | JSON `{"file", "path", "config_path", "target", "message", "warnings", "outputs": [{"guid", "label", "active", "apo_installed", "file", "own"}], "uses_file": [labels], "keeps_own": [{"guid", "label", "file"}], "not_installed": [labels], "replaces": "none"\|"squigmatch"\|"foreign", "needs_overwrite", "config_changes", "first_time"}` | What a push would do; writes nothing. `output_guid` null means all outputs without their own profile. `first_time`: config.txt has no SquigMatch block yet. `warnings` include clipping, outputs without APO and outputs keeping their own profile. |
| `apo_desk_push(eq_json, name, output_guid=None, config_dir_override=None, overwrite=False, allow_admin=False)` | the preview's fields plus `{"ok", "config_backup", "profile_backup", "record_saved"}` | Writes the profile and SquigMatch's block, keeping the other outputs' profiles. `config_backup` is the dated copy of config.txt made first (`""` when config.txt didn't change). `overwrite` is needed for a file SquigMatch didn't write, which is copied first (`profile_backup`). Where Windows refuses the write, push and remove answer `needs_admin: true` with nothing changed; call again with `allow_admin=true` once the user agrees, which asks Windows. |

## Updates

| Function | Returns | Notes |
|---|---|---|
| `about_info()` | JSON `{"version", "licence", "repo_url", "notices"}` | For About. `notices` is the address of the third-party notices. No network. |
| `update_check(channel, asset)` | JSON `{"current", "available", "failed", "version", "page_url", "message"}` | Whether `channel` (`stable`/`beta`) has a newer release carrying the file `asset` (the app's own fixed name; used by the Compose desktop app). Reads GitHub's release list only. `page_url` is always a page of the project. A failed check is in `message`, not raised, with `failed` true. Blocks on the network (up to ~15 s). |
| `update_download(channel, asset, version)` | `{"ready", "version"}` | Windows app: downloads that release's installer and checks its signed hash and its version. `ready` is false after a cancel. |
| `update_progress()` | `{"done", "total"}` | Bytes of the running download; `total` may be null. |
| `update_cancel()` | `null` | Stops the download. |
| `update_install(app_folder)` | `{"started", "version"}` | Checks the file again and starts it; the app must close right after. Refused while something is being written. |
| `update_expected_sha256(sums_b64, signature, asset_name)` | `str` | The sha256 hex the release's `SHA256SUMS` (base64) gives for `asset_name`, only if `signature` (the `.sig` text) is SquigMatch's release key. Raises with a message for people otherwise. Kotlin hashes the download and compares. |

## The desktop worker process (`squigmatch_mobile/sidecar.py`)

The Compose desktop app (not part of the releases; the released Windows app is PyQt6 and does not use this) calls the
same `bridge.py` functions through a Python worker process. Besides the functions above it uses:

- `hw_desk_list(read_descriptors=True)`, `hw_desk_presence()`: USB and paired Bluetooth devices, as
  `[{"path", "vid", "pid", "product", "audio", "bluetooth", "connected", "info", ...}]`.
- `hw_desk_read`, `hw_desk_read_all`, `hw_desk_read_slot`, `hw_desk_write`, `hw_desk_select`, `hw_desk_enable`,
  `hw_desk_restore`, `hw_desk_dac`, `hw_desk_set_dac`, `hw_desk_probe`: the matching `hw_*` call, with the device's
  `path` in place of `transport`.
- When the desktop supplies a label, `hw_plan` includes a `naming` object with `limit`, `kind`, `advice` and `suggestion`.
  The suggestion starts unselected. The optional trailing arguments to `hw_desk_write` after `label` are
  `name=""` and `name_kind=""`. A blank name keeps the old behaviour. The worker validates a requested name
  and its rule before writing. Naming requires verified EQ readback and confirmation of the active writable
  slot under the same lock. The `local` kind only saves an app label. Read `name_result` separately from
  `verified` and `backup`. A naming failure never calls for an automatic EQ retry.
- `after_resume()` returns `{"audio_stopped": bool, "devices_skipped": int}`. It stops playback and closes idle Bluetooth links. Leased links stay open.
- `ab_desk_state()`, `ab_desk_start(eq_json, mode="eq", source="pink_noise", loudness_match=True)`,
  `ab_desk_set(eq_json=None, mode=None, source=None, loudness_match=None)`, `ab_desk_load_file(path)`,
  `ab_desk_stop()`: Listen. Each returns `{"available", "error", "sources", "playing", "mode", "source",
  "loudness_match"}`; `mode` is `orig`, `eq` or `diff`.

The worker is started with:
`py -3.10 -m squigmatch_mobile.sidecar --home <dir>` (run from the repo root). `--home` is the engine's data folder (it calls `bridge.start(home)`).

- stdin, one JSON object per line: `{"id": 1, "fn": "search", "args": ["iem", "Blessing 2"]}`.
- stdout, one JSON line per request: `{"id": 1, "ok": true, "result": "<text>"}` or `{"id": 1, "ok": false, "error": "message"}`.
- `result` is always a **string**: the text the bridge function returned (JSON text for most functions, plain text for a few such as `progress`;
  a bool, int or None is sent as its JSON text). It is the same string Chaquopy gives the Android app, so one set of parsers serves both.
- UTF-8 both ways. stdout carries protocol lines only; the engine's prints and logs go to stderr.
- Requests run concurrently on a pool of 32 threads (so `progress`/`fit_progress` can be polled during a fit; a poll never queues behind downloads); replies may come in any order and are matched by `id`.
- When stdin ends the worker exits at once, except that a `hw_desk_write` or `hw_desk_restore` that has started sending to the device is finished first (at most 30 s). One that has not started is refused with "Nothing was written." The app must not kill the worker sooner.
- Names starting with `_`, and anything that is not a function defined in `bridge.py`, answer `unknown function`. Transport-taking calls (`hw_read`, `hw_write`, ...) are Android-only.
- Kotlin side: `EngineBridge` (commonMain) is implemented by `ChaquopyBridge` (:app) and `SidecarBridge` (desktopMain); `Engine(bridge)` is the typed API.
- Timeouts are per function (`SidecarBridge.DEFAULT_TIMEOUTS`, easy to adjust; a key ending in `*` is a prefix): long calls (load, fit, downloads, presets_*, online_*) 30 minutes, polls and cheap calls (progress, fit_progress, state, cmp_get, set_settings, stop...) 15 s, anything else 120 s.
  On a timeout the bridge pings `progress("iem")` (5 s). If the worker answers, only that call fails with `EngineError("<fn> took too long.")`; if not, the worker is killed.
- Restarts: `SidecarBridge.generation` goes up on every (re)start of the worker, and `onRestart(generation)` is called after a restart (not the first start) once `start(home)` was replayed (its own 60 s timeout). It BLOCKS: it runs on the thread of the call that found the worker dead, and that call, and every other call waiting, reaches the new worker only after it has returned; engine calls made from inside it go straight through. So the UI's reload finishes before the triggering call runs on the (otherwise empty) engine. A new worker has lost its loaded models, fits and compare list, so the UI should reload its state from the engine. Error messages for a dead worker end with its last 50 stderr lines.
- A bridge function that returns Python `None` gives the text `"null"` on both platforms.
- The worker keeps a private copy of fd 1 for the protocol (fd 1 itself points at stderr) and exits when stdin closes; the desktop also stops it on JVM shutdown.
