import time
import numpy as np
import pytest

from squigmatch import dsp, similar, squig
from squigmatch_mobile import bridge


def _make_measurement(model: str, reviewer: str, rig: str, curve: np.ndarray, base_url="https://example.test/", file_name=None):
    fname = file_name or model.lower().replace(" ", "_")
    return squig.Measurement(
        spl=np.asarray(curve, dtype=np.float64),
        valid=np.ones(dsp.N_FREQ_POINTS, dtype=bool),
        label=f"{model} — {reviewer}",
        model=model,
        reviewer=reviewer,
        rig=rig,
        variant="Default",
        channels=1,
        base_url=base_url,
        file=fname,
    )


def _entry(model: str, reviewer: str, rig: str = "711", base_url="https://example.test/"):
    return {
        "model": model,
        "reviewer": reviewer,
        "rig": rig,
        "base_url": base_url,
        "variants": [{"name": "Default", "file": model.lower().replace(" ", "_")}],
    }


def _bump(center_hz: float, gain_db: float, q: float = 1.2) -> np.ndarray:
    return dsp.cascade_db([dsp.PEQFilter("PK", center_hz, gain_db, q)], dsp.FREQ_GRID)


def test_find_similar_ranks_closest_first_dedupes_models_and_excludes_self():
    base_curve = _bump(100.0, 4.0)
    close_curve = _bump(100.0, 4.4)
    far_curve = _bump(100.0, 10.0)
    dup_worse = _bump(100.0, 6.0)
    offset_same = base_curve + 12.0  # level offset must be ignored

    entries = [
        _entry("Base IEM", "RevA", "711"),
        _entry("Close IEM", "RevA", "711"),
        _entry("Close IEM", "RevB", "711"),
        _entry("Far IEM", "RevC", "711"),
        _entry("Offset Twin", "RevD", "711"),
    ]
    curves = {
        ("Base IEM", "RevA"): _make_measurement("Base IEM", "RevA", "711", base_curve),
        ("Close IEM", "RevA"): _make_measurement("Close IEM", "RevA", "711", close_curve),
        ("Close IEM", "RevB"): _make_measurement("Close IEM", "RevB", "711", dup_worse),
        ("Far IEM", "RevC"): _make_measurement("Far IEM", "RevC", "711", far_curve),
        ("Offset Twin", "RevD"): _make_measurement("Offset Twin", "RevD", "711", offset_same),
    }

    out = similar.find_similar(
        base_curve=curves[("Base IEM", "RevA")],
        index=entries,
        n=25,
        range_key="10k",
        rig_policy="same",
        treble_half=True,
        base_id=0,
        loader=lambda e: curves[(e["model"], e["reviewer"])],
        fit_eq=True,
    )

    assert len(out["freqs"]) == 256
    assert out["checked"] == 4
    models = [r["model"] for r in out["similar"]]
    assert "Base IEM" not in models
    assert models == ["Offset Twin", "Close IEM", "Far IEM"]
    assert out["similar"][0]["rms"] == pytest.approx(0.0, abs=1e-3)
    assert out["similar"][1]["reviewer"] == "RevA"  # closer duplicate kept
    assert out["similar"][2]["residual"] < out["similar"][2]["rms"]
    assert len(out["similar"][2]["eq"]) == 256


def test_find_similar_range_and_treble_half_weight():
    base = np.zeros(dsp.N_FREQ_POINTS)
    treble_diff = _bump(8000.0, 6.0, q=2.0)
    bass_diff = _bump(60.0, 6.0, q=1.5)

    entries = [_entry("Treble", "R1"), _entry("Bass", "R1")]
    curves = {
        "Treble": _make_measurement("Treble", "R1", "711", treble_diff),
        "Bass": _make_measurement("Bass", "R1", "711", bass_diff),
    }
    base_m = _make_measurement("Base", "R0", "711", base)

    out_bass = similar.find_similar(base_m, entries, range_key="bass", loader=lambda e: curves[e["model"]], fit_eq=False)
    assert out_bass["similar"][0]["model"] == "Treble"  # identical in the bass

    out_half = similar.find_similar(base_m, entries, range_key="10k", treble_half=True, loader=lambda e: curves[e["model"]], fit_eq=False)
    out_full = similar.find_similar(base_m, entries, range_key="10k", treble_half=False, loader=lambda e: curves[e["model"]], fit_eq=False)
    treble_rms_half = next(r["rms"] for r in out_half["similar"] if r["model"] == "Treble")
    treble_rms_full = next(r["rms"] for r in out_full["similar"] if r["model"] == "Treble")
    assert treble_rms_half < treble_rms_full


def test_find_similar_rig_policy_same_vs_compensated_without_curve(monkeypatch):
    monkeypatch.setattr(similar.rigs, "compensation_available", lambda: False)
    base_m = _make_measurement("Base", "R0", "711", np.zeros(dsp.N_FREQ_POINTS))
    entries = [_entry("OtherRig", "R1", rig="5128"), _entry("SameRig", "R1", rig="711")]
    curves = {
        "OtherRig": _make_measurement("OtherRig", "R1", "5128", _bump(1000.0, 1.0)),
        "SameRig": _make_measurement("SameRig", "R1", "711", _bump(1000.0, 2.0)),
    }

    out = similar.find_similar(base_m, entries, rig_policy="compensated", loader=lambda e: curves[e["model"]], fit_eq=False)
    assert out["rig_policy"] == "same"
    assert "compensation curve" in out["note"]
    assert [r["model"] for r in out["similar"]] == ["SameRig"]


def test_find_similar_empty_cache_explains_gracefully():
    base_m = _make_measurement("Base", "R0", "711", np.zeros(dsp.N_FREQ_POINTS))
    out = similar.find_similar(base_m, [_entry("A", "R1")], loader=lambda e: None)
    assert out["checked"] == 0
    assert out["similar"] == []
    assert "cached" in out["note"].lower()


def test_find_similar_timing_budget_for_top_5_fits():
    base_m = _make_measurement("Base", "R0", "711", np.zeros(dsp.N_FREQ_POINTS))
    entries = [_entry(f"M{i}", "R1") for i in range(6)]
    curves = {f"M{i}": _make_measurement(f"M{i}", "R1", "711", _bump(100.0 + i * 200.0, 2.0 + i * 0.5)) for i in range(6)}

    t0 = time.monotonic()
    out = similar.find_similar(base_m, entries, n=5, loader=lambda e: curves[e["model"]], fit_eq=True)
    dt = time.monotonic() - t0
    assert len(out["similar"]) == 5
    assert dt < 15.0  # generous CI budget for 5 fast 8-band fits


def test_default_cached_loader_uses_quoted_cache_without_network(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "MEASUREMENT_CACHE", tmp_path)

    def _no_network(*_a, **_k):
        raise AssertionError("network download must never be called by find_similar")

    monkeypatch.setattr(squig, "download_measurement", _no_network)
    base_url = "https://example.test/data/"
    fname = "My Test IEM"
    cache_file = squig._cache_path(squig._url(base_url, fname + " L.txt"))
    cache_file.parent.mkdir(parents=True, exist_ok=True)
    freqs = np.geomspace(20.0, 20000.0, 32)
    cache_file.write_text("\n".join(f"{f:.1f} {60.0 + 0.01 * i:.2f}" for i, f in enumerate(freqs)) + "\n", encoding="utf-8")

    entry = {
        "model": "My Test IEM",
        "reviewer": "RevA",
        "rig": "711",
        "base_url": base_url,
        "variants": [{"name": "Default", "file": fname}],
    }
    assert similar._entry_is_cached(entry) is True
    loaded = similar._default_cached_loader(entry)
    assert loaded is not None
    assert loaded.model == "My Test IEM"
    assert loaded.channels == 1

    missing_entry = dict(entry, model="Not Cached", variants=[{"name": "Default", "file": "Missing IEM"}])
    assert similar._entry_is_cached(missing_entry) is False
    assert similar._default_cached_loader(missing_entry) is None
