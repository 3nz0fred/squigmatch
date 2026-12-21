import numpy as np
import pytest

from squigmatch import dsp, eq_shapes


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
