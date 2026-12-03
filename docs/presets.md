# Presets and the preset library (phase 5)

Save EQs you like, keep favourites, and find ready-made EQs for your headphones or IEMs online. Works the same on
PC and Android (the library and online search live in the Python engine; Android calls it through the bridge).

## Preset
`Preset(id, name, eq, source, author, details, kind, favourite, created, updated, notes)`
* `eq` is a manual EQ (`manual_eq.ManualEq.to_dict()`: preamp + bands, any number of bands — presets from online
  can have more than the editor's 12; opening one in the editor keeps the 12 strongest with a note).
* `source`: `"mine"` (saved by you), `"autoeq"` or `"opra"` (copied from online). `author` / `details` say who made
  it and on what (e.g. "oratory1990", "Measured by crinacle on 711"). `kind`: `"iem"`, `"headphone"` or `""`.
* Stored in `CONFIG_DIR/presets.json` (atomic writes; a damaged file is kept as `.bak` and the library starts empty).

## Library operations (`squigmatch/presets.py`)
list (filter: all / favourites; text search over name, author, details), get, save (new from an EQ + name),
update EQ, rename, duplicate, delete, toggle favourite, import (Equalizer APO / AutoEQ `.txt` → one preset named
after the file; a SquigMatch library `.json` → merged, ids de-duplicated), export (one preset as APO / AutoEQ /
Wavelet text; the whole library or favourites as `.json`). Stats for the preview: preamp, number of enabled
filters, "fits N bands" for a given limit (the editor's 12, or a device's), source label.

## Discover online (`squigmatch/online_presets.py`)
* **OPRA** — https://github.com/opra-project/OPRA, data CC BY-SA 4.0 (credit shown in the app with a link).
  Download `http://opra.roonlabs.net/database_v1.jsonl` (the mirror OPRA asks open-source apps to use), ~12.6 MB,
  cached 7 days as a compact index in `CONFIG_DIR/cache/opra_index.json`. Each JSONL line is one record
  `{"type": "vendor"|"product"|"eq", "id", "data"}`, in any order: an EQ's `data.product_id` names its product, a
  product's `vendor_id` its vendor; the bands are in `data.parameters.bands`.
  EQ bands: `low_shelf` → LSC, `high_shelf` → HSC, `peak_dip` → PK; skip other types (e.g. `low_pass`) with a note;
  preamp = `parameters.gain_db`. Result label "Vendor Product", detail "author · details", kind from the product
  subtype (`in_ear`/`earbuds` → iem, `over_the_ear`/`on_ear` → headphone).
* **AutoEQ** — https://github.com/jaakkopasanen/AutoEq (MIT). Index:
  `https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/INDEX.md` (lines
  `- [Name](./source/rig%20type/Name) by source on rig`; the link is URL-encoded and ` on rig` is left out for
  sources with one rig), cached 7 days. Opening a result downloads
  `results/<path>/<Name> ParametricEQ.txt` (URL-encode each path part) and parses it with `ManualEq.from_text`.
  Kind from the path (`in-ear` → iem, `over-ear` / `on-ear` → headphone).
* `search(query, source="all"|"autoeq"|"opra", kind=None, limit=100)` — every word of the query must match
  (case-insensitive) the name/vendor/author/details; results sorted by relevance (name starts with query first).
* `fetch(result)` → a `Preset` (source "autoeq"/"opra"), **also saved to My Library** when the user opens it in the
  editor or saves it (as the design says: "Opening an online preset also saves a copy to My Library").
* Network: `requests` with User-Agent "SquigMatch", timeouts 30 s, errors raised with plain messages; never at
  import time. All tests use fakes — no network.

## Bridge (Android) — JSON in/out, add to `squigmatch_mobile/bridge.py` and `android/ENGINE_API.md`
`presets_list(filter, query)`, `presets_save(name, eq_json, kind)`, `presets_rename(id, name)`,
`presets_delete(id)`, `presets_favourite(id, on)`, `presets_duplicate(id)`, `presets_export(id, fmt)` → {name,text},
`presets_import_text(name, text)`, `presets_export_all(which)` → {name,text}, `presets_import_all(text)`,
`online_search(query, source, kind)` → results (blocking first time: downloads indexes),
`online_preview(result_json)` → preset (not saved; for looking at a result), `online_open(result_json)` → preset
(saved to the library: used by Open in editor / Save to My Library), `online_progress()` → str.

## UI (both apps) — design reference `.design/preset-library.png`
A **Preset library** window/screen: tabs **My Library · Favourites · Discover online**; header with count,
**Import** and **Export**. Left: search box (+ Search button online), source chips **All · AutoEQ · OPRA** (online
tab), kind chips **All · IEMs · Headphones**, a list of results/presets (name, author/details, source badge,
star). Right (PC) / below or a detail page (Android): name, author, **Curve | Bands** toggle (EQ curve with
numbered nodes like the editor / a band table), stat tiles **Preamp · Filters · Fits 12 bands (Yes/No) · Source**,
and buttons **Open in editor** (primary), **Save to My Library** (online) or Rename / Duplicate / Delete /
Favourite (mine), open it in the editor, then write it to a device slot from the Device EQ tab (see [device-peq.md](device-peq.md)).
Footer credits: "Online presets from AutoEQ (MIT) and OPRA (CC BY-SA 4.0)" with links.
Entry points: EQ editor (**Presets** button and **Save as preset…**), and the main window / top bar.
