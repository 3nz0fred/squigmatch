import json
from pathlib import Path

import numpy as np
import pytest

from squigmatch import dsp, eq_shapes
from squigmatch.devices import DeviceProfile


def _resp(bands: list[dict], hz: float) -> float:
    flts = [dsp.PEQFilter.from_dict(b) for b in bands]
    return float(dsp.cascade_db(flts, np.array([hz]))[0])


def test_bass_boost_at_6db_hits_key_frequencies():
    bands = eq_shapes.shape_bands(["bass"], amount=6.0, reverse=False)
    assert len(bands) == 1
    assert bands[0]["type"] == "LSC"
    assert _resp(bands, 30.0) == pytest.approx(6.0, abs=0.8)
    assert abs(_resp(bands, 1000.0)) < 0.3


def test_reverse_negates_range_shapes():
    fwd = eq_shapes.shape_bands(["sub_bass", "male_vocals", "air"], amount=5.0, reverse=False)
    rev = eq_shapes.shape_bands(["sub_bass", "male_vocals", "air"], amount=5.0, reverse=True)
    assert len(fwd) == len(rev)
    for a, b in zip(fwd, rev):
        assert a["type"] == b["type"]
        assert a["fc"] == b["fc"]
        assert a["gain"] == pytest.approx(-b["gain"], abs=1e-6)


def test_stacking_sums_curves():
    b_only = eq_shapes.shape_bands(["bass"], amount=4.0)
    a_only = eq_shapes.shape_bands(["air"], amount=4.0)
    both = eq_shapes.shape_bands(["bass", "air"], amount=4.0)
    for hz in (30.0, 200.0, 1000.0, 15000.0):
        assert _resp(both, hz) == pytest.approx(_resp(b_only, hz) + _resp(a_only, hz), abs=1e-4)


def test_device_without_shelves_gets_peak_approximations():
    bands = eq_shapes.shape_bands(["bass", "treble"], amount=8.0, device={"shelves": False, "max_boost_db": 6.0})
    assert all(b["type"] == "PK" for b in bands)
    assert all(b["gain"] <= 6.0 for b in bands)


def test_presets_all_reference_valid_shapes():
    lib = eq_shapes.load_library()
    known = eq_shapes.all_shapes()
    for p in lib["presets"]:
        assert p["shapes"]
        for sid in p["shapes"]:
            assert sid in known
        bands = eq_shapes.shape_bands(p["shapes"], amount=p["amount"], reverse=p["reverse"])
        assert bands


def test_shapes_stay_inside_a_device_whose_shelves_take_less_than_its_peaks():
    from squigmatch.hwpeq import ktmicro

    m = next(m for m in ktmicro.MODELS if m.name == "Moondrop CHU II DSP")
    dev = DeviceProfile(m.name, max_bands=m.bands, gain_min=m.gain[0], gain_max=m.gain[1], q_min=m.q[0],
                        q_max=m.q[1], shelf_gain_min=m.shelf_gain[0], shelf_gain_max=m.shelf_gain[1],
                        shelf_q_min=m.shelf_q[0], shelf_q_max=m.shelf_q[1])
    ids = list(eq_shapes.all_shapes())
    for shape in ids:
        for reverse in (False, True):
            bands = eq_shapes.shape_bands([shape], amount=12.0, reverse=reverse, device=dev.shape_limits())
            filters = [dsp.PEQFilter(b["type"], b["fc"], b["gain"], b["q"]) for b in bands]
            assert dev.problems(filters) == [], (shape, reverse)


# ---- the layer: one shape and the tone sliders (data version 2), shared with EqLayer.kt through the golden file

GOLDEN = json.loads((Path(__file__).parent / "data" / "eq_layer_golden.json").read_text(encoding="utf-8"))


def test_the_data_holds_the_shapes_and_sliders_of_version_2():
    lib = eq_shapes.load_library()
    assert lib["version"] == 2
    assert [s["id"] for s in lib["shapes"]] == [
        "flat", "bass_lift", "deep_bass", "less_boom", "warm", "bright", "clear_voices", "softer_mids", "softer_s",
        "more_air", "v", "big_v", "w", "l"]
    assert [(t["id"], t["min"], t["max"]) for t in lib["tones"]] == [
        ("tilt", -4, 4), ("bass", -8, 8), ("warmth", -4, 4), ("voices", -4, 4), ("treble", -6, 6), ("low_volume", 0, 8)]


def test_the_golden_file_covers_every_shape_and_both_ends_of_every_slider():
    lib = eq_shapes.load_library()
    seen = {(c["shape"], c["strength"]) for c in GOLDEN if not c["tones"]}
    assert seen >= {(s["id"], pct) for s in lib["shapes"] for pct in (50, 100, 150)}
    single = {(k, v) for c in GOLDEN if c["shape"] == "flat" and len(c["tones"]) == 1 for k, v in c["tones"].items()}
    assert single >= {(t["id"], end) for t in lib["tones"] for end in (t["min"], t["max"])}


@pytest.mark.parametrize("case", GOLDEN, ids=[c["name"] for c in GOLDEN])
def test_layer_bands_match_the_golden_file_and_the_preamp_stops_clipping(case):
    r = eq_shapes.layer_bands(case["shape"], case["strength"], case["tones"], case["device"])
    assert r["bands"] == case["bands"]
    assert (r["limited"], r["approximate"]) == (case["limited"], case["approximate"])
    assert r["scale"] == pytest.approx(case["scale"], abs=1e-6)
    filters = [dsp.PEQFilter.from_dict(b) for b in r["bands"]]
    assert all(f.gain != 0.0 for f in filters)
    for fs in (44100.0, 48000.0, 96000.0):
        assert dsp.peak_gain_db(filters, fs) + case["preamp"] <= 0.001, fs
    assert dsp.peak_gain_db(filters) <= eq_shapes.MAX_BOOST_DB + 0.001


def test_the_cap_scales_every_gain_by_one_factor():
    hi = {t["id"]: t["max"] for t in eq_shapes.load_library()["tones"]}
    r = eq_shapes.layer_bands("big_v", 150, hi)
    assert r["limited"] and 0 < r["scale"] < 1
    assert max(b["gain"] for b in r["bands"]) < 9.38
    one = {b["fc"]: b["gain"] for b in r["bands"]}
    assert one[1000.0] == pytest.approx(-6.0 * r["scale"], abs=0.006)
    assert not eq_shapes.layer_bands("bass_lift", 150)["limited"]


def test_no_shelves_is_reported_as_approximate_and_damaged_values_fall_back():
    r = eq_shapes.layer_bands("bass_lift", device={"shelves": False})
    assert r["approximate"] and r["bands"][0]["type"] == "PK"
    assert eq_shapes.layer_bands("nope", float("nan"), {"bass": float("inf"), "what": 3})["bands"] == []
    assert eq_shapes.layer_bands("bass_lift", float("nan"))["bands"][0]["gain"] == 5.0
    assert eq_shapes.layer_bands("bass_lift", 900)["bands"][0]["gain"] == 7.5
    assert eq_shapes.layer_bands(tones={"treble": -40})["bands"][0]["gain"] == -6.0
