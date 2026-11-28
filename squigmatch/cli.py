"""Headless command line.

  python -m squigmatch search "blessing 2"
  python -m squigmatch match "Blessing 2" "Monarch MkIV" --bands 10 --out eq.txt
  python -m squigmatch match --src-file a.txt --tgt-file b.txt --format wavelet
  python -m squigmatch match --headphones "HD 600" "HD 650"
  python -m squigmatch devices
  python -m squigmatch derive-rig-comp --db711 URL --db5128 URL
"""
from __future__ import annotations

import argparse
import sys
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from pathlib import Path

import numpy as np

from . import __version__, devices, dsp, export, measurements, optimizer, prefs, rigs, squig

TRUSTED_MAX_HZ = 8000.0


def log(msg):
    print(msg, file=sys.stderr, flush=True)


def _pick_variant(entry, spec):
    if not spec:
        return entry["variants"][0]
    if spec.isdigit() and 1 <= int(spec) <= len(entry["variants"]):
        return entry["variants"][int(spec) - 1]
    for v in entry["variants"]:
        if spec.lower() in v["name"].lower():
            return v
    names = ", ".join(f"{i + 1}={v['name']}" for i, v in enumerate(entry["variants"]))
    raise SystemExit(f"No variant '{spec}' for {entry['model']}. Available: {names}")


FILE_FLAG = {"source": "--src-file", "target": "--tgt-file"}


def _load_side(index, query, file, variant, stack_all, rig, role, kind=squig.KIND_IEM):
    if file:
        m = squig.load_local_measurement(file)
        if rig:
            m.rig = rig
        return [m]
    hits = squig.search_index(index, query, rig=rig)
    if not hits:
        noun = "headphone" if kind == squig.KIND_HEADPHONE else "IEM"
        flag = " --headphones" if kind == squig.KIND_HEADPHONE else ""
        raise SystemExit(f"No {role} {noun} matches '{query}'. Try `{_prog()} search{flag} \"{query}\"`.")
    entry = hits[0]
    log(f"{role.title()}: {entry['label']}" + (f"   ({len(hits) - 1} other matches — add words to narrow)" if len(hits) > 1 else ""))
    if not stack_all:
        return [squig.download_measurement(entry, _pick_variant(entry, variant))]
    same = squig.same_model_entries(index, entry)  # the picked entry first, then every other reviewer
    with ThreadPoolExecutor(max_workers=6) as pool:
        futures = [pool.submit(squig.download_measurement, e, _pick_variant(e, variant) if e is entry else None)
                   for e in same]
    got = []
    for e, f in zip(same, futures):
        try:
            got.append(f.result())
        except Exception as err:  # noqa: BLE001
            log(f"  skipped {e['reviewer']}: {err}")
    if not got:
        raise SystemExit(f"Could not download any {role} measurement.")
    log(f"  stacked {len(got)} of {len(same)} reviewers: " + ", ".join(m.reviewer for m in got))
    return got


def _kind(a) -> str:
    return squig.KIND_HEADPHONE if getattr(a, "headphones", False) else squig.KIND_IEM


def cmd_search(a):
    index = squig.build_index(a.refresh, progress=log, kind=_kind(a))
    for e in squig.search_index(index, a.query, rig=a.rig, limit=a.limit):
        variants = " | ".join(v["name"] for v in e["variants"])
        print(f"{e['label']}\n    variants: {variants}")
    return 0


def cmd_devices(_a):
    for d in devices.load_devices():
        flag = "verified" if d.verified else "unverified"
        print(f"{d.name}  [{flag}]  bands<={d.max_bands} gain {d.gain_min:+g}..{d.gain_max:+g} dB  "
              f"Q {d.q_min:g}..{d.q_max:g}  shelves={'yes' if d.shelves else 'no'}")
    print(f"\nAdd your own in {devices.user_devices_path()}")
    return 0


def _device_by_name(name):
    devs = devices.load_devices()
    if not name:
        return devs[0]
    for d in devs:
        if name.lower() in d.name.lower():
            return d
    raise SystemExit(f"No device matching '{name}'. See `python -m squigmatch devices`.")


def cmd_match(a):
    if a.src_file and a.source and not a.target and not a.tgt_file:
        a.source, a.target = None, a.source  # `match --src-file mine.txt "Hexa"`: the one name given is the target
    for role, query, file in (("source", a.source, a.src_file), ("target", a.target, a.tgt_file)):
        if not (query or file):  # checked before the index is built, which can take a while
            raise SystemExit(f"Give a {role} search query or {FILE_FLAG[role]}.")
    need_index = not (a.src_file and a.tgt_file)
    index = squig.build_index(a.refresh, progress=log, kind=_kind(a)) if need_index else []
    src_ms = _load_side(index, a.source, a.src_file, a.src_variant, a.stack_all, a.rig, "source", _kind(a))
    tgt_ms = _load_side(index, a.target, a.tgt_file, a.tgt_variant, a.stack_all, a.rig, "target", _kind(a))
    s, t = measurements.summarize(src_ms), measurements.summarize(tgt_ms)

    comp = np.zeros_like(dsp.FREQ_GRID)
    if not rigs.rigs_compatible(s.rig, t.rig):
        if rigs.compensation_available():
            comp = rigs.compensation_db(t.rig, s.rig)
            log(f"WARNING: source {s.rig} vs target {t.rig} — applying approximate rig compensation.")
        elif a.allow_cross_rig:
            log(f"WARNING: source {s.rig} vs target {t.rig} with no compensation — treble will be wrong.")
        else:
            raise SystemExit(f"Source is {s.rig}, target is {t.rig}: rigs differ by several dB in the treble. "
                             "Pick same-rig measurements, install a compensation curve (derive-rig-comp), "
                             "or pass --allow-cross-rig.")

    p = prefs.Preferences(a.tilt, a.bass, a.treble, a.eargain)
    layer = not a.bake_prefs
    target = t.spl + comp + (0.0 if layer else prefs.preference_contour_db(p))
    pref_filters = prefs.preference_filters(p) if layer else []

    device = _device_by_name(a.device)
    cfg = optimizer.OptimizerConfig(n_bands=a.bands, min_freq=a.min_freq, max_freq=a.max_freq,
                                    max_boost_db=a.max_boost, max_cut_db=a.max_cut, max_q=a.max_q,
                                    use_shelves=not a.no_shelves, treble_rolloff_hz=a.treble_rolloff,
                                    treble_boost_cap_db=a.treble_cap, smoothing=not a.no_smoothing)
    if a.max_out:
        cfg = optimizer.max_out(cfg)
    cfg = device.apply(cfg)
    if pref_filters:
        cfg = replace(cfg, n_bands=max(1, min(cfg.n_bands, device.max_bands - len(pref_filters))))
    valid = s.valid & t.valid
    weights = measurements.agreement_weights(s, t)

    def progress(info):
        log(f"  {info['stage']:<12} error {info['rmse']:.3f} dB  ({info['elapsed']:.1f}s)")

    if cfg.n_bands > optimizer.PLACEBO_BANDS:
        log(f"Placebo mode: {cfg.n_bands} bands. Past {optimizer.PLACEBO_BANDS} you're fitting measurement noise; "
            "it works exactly as well as you believe it does.")

    res = optimizer.fit(s.spl, target, cfg, valid=valid, extra_weights=weights, progress=progress if a.verbose else None)
    filters = res.filters + pref_filters
    eq = dsp.cascade_db(filters)
    tgt_display = t.spl + comp + prefs.preference_contour_db(p)
    m = (dsp.FREQ_GRID >= cfg.min_freq) & (dsp.FREQ_GRID <= cfg.max_freq) & valid
    trusted = m & (dsp.FREQ_GRID <= TRUSTED_MAX_HZ)
    before = dsp.match_rmse(s.spl - tgt_display, trusted)
    after = dsp.match_rmse(s.spl + eq - tgt_display, trusted)
    log(f"Fitted {len(res.filters)} filters in {res.seconds:.2f}s; level-matched error <=8 kHz: {before:.2f} -> {after:.2f} dB"
        + (f" (+{len(pref_filters)} preference filters)" if pref_filters else "")
        + (f" ({res.dropped_bands} bands under 0.1 dB dropped)" if res.dropped_bands else ""))

    def name(ms):
        m0 = ms[0]
        base = m0.model + (f" [{m0.variant}]" if m0.variant and m0.variant != squig.DEFAULT_VARIANT else "")
        return base if len(ms) == 1 else f"{base} ({len(ms)}-reviewer median)"

    profile = export.profile_name(src_ms[0].short or src_ms[0].model, tgt_ms[0].short or tgt_ms[0].model)
    log(f"Profile: {profile}")
    header = [f"SquigMatch {__version__} — {len(filters)}-filter match", f"Profile: {profile}", f"Source: {name(src_ms)}",
              f"Target: {name(tgt_ms)}", f"Preferences: {p.summary()}",
              f"Level-matched error <=8 kHz: {after:.2f} dB"]
    if a.format == "apo":
        text = export.apo_text(filters, dsp.preamp_for(filters), header)
    elif a.format == "wavelet":
        text = export.wavelet_from_filters(filters)
    elif a.format == "wavelet-clone":
        text = export.wavelet_clone(s.spl, tgt_display, valid, max_boost_db=a.max_boost, treble_boost_cap_db=a.treble_cap)
    else:
        text = export.device_table_text(filters, device, dsp.preamp_for(device.quantize(filters)), header)
    if a.format in ("apo", "device"):
        for problem in device.problems(filters):
            log(f"WARNING: {problem}")
    if a.out:
        Path(a.out).write_text(text, encoding="utf-8")
        log(f"Wrote {a.out}")
    else:
        sys.stdout.write(text)
    return 0


def cmd_derive(a):
    f, db, n = rigs.derive_rig_compensation(a.db711, a.db5128, a.max_pairs, progress=log)
    p = rigs.save_user_curve(f, db, f"median of {n} pairs: {a.db711} vs {a.db5128}")
    log(f"Saved compensation from {n} IEM pairs to {p}")
    return 0


def _prog() -> str:
    """How the user started us, so --help shows a command they can actually type."""
    if getattr(sys, "frozen", False):  # squigmatch-cli.exe
        return Path(sys.executable).stem
    name = Path(sys.argv[0]).name if sys.argv and sys.argv[0] else ""
    if name.lower().startswith("squigmatch.py"):  # single-file SquigMatch.py / .pyw
        return f"python {name}"
    return "python -m squigmatch"


def _band_count(text: str) -> int:
    n = int(text)
    if n < 1:
        raise argparse.ArgumentTypeError("must be at least 1")
    return n


def build_parser():
    ap = argparse.ArgumentParser(prog=_prog(), description="Match one IEM's sound to another with PEQ.")
    ap.add_argument("--version", action="version", version=__version__)
    sub = ap.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("search", help="search the squig.link index")
    s.add_argument("query")
    s.add_argument("--rig", choices=["711", "5128", squig.HEADPHONE_RIG])
    s.add_argument("--limit", type=int, default=20)
    s.add_argument("--refresh", action="store_true", help="re-index instead of using the 3-day cache")
    s.add_argument("--headphones", action="store_true", help="search headphones instead of IEMs")
    s.set_defaults(func=cmd_search)

    m = sub.add_parser("match", help="fit an EQ that makes SOURCE sound like TARGET")
    m.add_argument("source", nargs="?")
    m.add_argument("target", nargs="?")
    m.add_argument("--src-file")
    m.add_argument("--tgt-file")
    m.add_argument("--src-variant", help="variant number (1-based) or name fragment")
    m.add_argument("--tgt-variant")
    m.add_argument("--headphones", action="store_true", help="match headphones instead of IEMs")
    m.add_argument("--rig", choices=["711", "5128", squig.HEADPHONE_RIG], help="only consider measurements from this rig")
    m.add_argument("--stack-all", action="store_true",
                   help="use the median of every reviewer's measurement of the same model on the same rig")
    m.add_argument("--allow-cross-rig", action="store_true")
    m.add_argument("--bands", type=_band_count, default=10, help="number of filters to fit (1-100)")
    m.add_argument("--min-freq", type=float, default=20.0)
    m.add_argument("--max-freq", type=float, default=16000.0)
    m.add_argument("--max-boost", type=float, default=12.0)
    m.add_argument("--max-cut", type=float, default=-18.0)
    m.add_argument("--max-q", type=float, default=10.0)
    m.add_argument("--max-out", action="store_true",
                   help="fit as closely as possible: widest range, gain and Q the device allows, no soft limits")
    m.add_argument("--no-shelves", action="store_true")
    m.add_argument("--no-smoothing", action="store_true")
    m.add_argument("--treble-rolloff", type=float, default=8000.0, help="trust the measurements less above this (Hz)")
    m.add_argument("--treble-cap", type=float, default=6.0, help="max boost above 10 kHz relative to mids (dB)")
    m.add_argument("--tilt", type=float, default=0.0, help="dB/octave, pivot 1 kHz")
    m.add_argument("--bass", type=float, default=0.0)
    m.add_argument("--treble", type=float, default=0.0)
    m.add_argument("--eargain", type=float, default=0.0)
    m.add_argument("--bake-prefs", action="store_true", help="fit preferences into the target instead of adding filters")
    m.add_argument("--device", help="device profile name fragment (see `devices`)")
    m.add_argument("--format", choices=["apo", "wavelet", "wavelet-clone", "device"], default="apo")
    m.add_argument("--out", help="write here instead of stdout")
    m.add_argument("--refresh", action="store_true")
    m.add_argument("-v", "--verbose", action="store_true")
    m.set_defaults(func=cmd_match)

    d = sub.add_parser("devices", help="list device profiles")
    d.set_defaults(func=cmd_devices)

    r = sub.add_parser("derive-rig-comp", help="build a 711->5128 compensation curve from paired measurements")
    r.add_argument("--db711", required=True, help="base URL of the reviewer's 711 database (ending in data/)")
    r.add_argument("--db5128", required=True, help="base URL of the same reviewer's 5128 database")
    r.add_argument("--max-pairs", type=int, default=60)
    r.set_defaults(func=cmd_derive)
    return ap


def main(argv=None) -> int:
    for stream in (sys.stdout, sys.stderr):  # Windows pipes default to cp1252 and mangle labels
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass
    a = build_parser().parse_args(argv)
    try:
        return a.func(a)
    except (FileNotFoundError, PermissionError, ValueError, RuntimeError) as e:
        log(f"Error: {e}")
        return 1
