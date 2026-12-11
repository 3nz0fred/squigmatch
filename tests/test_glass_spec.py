import json

import pytest

from squigmatch.ui import glass_spec as gs


def test_file_has_every_key():
    data = json.loads(gs.DATA_FILE.read_text(encoding="utf-8"))
    assert data["schema"] == 1
    s = gs.load_styles()
    assert s["current"] == {}
    g = s["glass"]
    assert {k: g[k] for k in ("panel_alpha_dark", "panel_alpha_light", "blur_px", "radius_px", "edge_alpha",
                              "top_highlight_alpha", "shadow_alpha", "shadow_blur_px")} == dict(
        panel_alpha_dark=0.14, panel_alpha_light=0.55, blur_px=18, radius_px=18, edge_alpha=0.35,
        top_highlight_alpha=0.45, shadow_alpha=0.25, shadow_blur_px=24)
    assert g["backdrop_blobs"] == [["primary", 0.15, 0.20, 0.45], ["secondary", 0.85, 0.30, 0.45],
                                   ["tertiary", 0.50, 0.95, 0.55]]
    assert g["knob"] == dict(track_alpha=0.25, arc_width_px=7, cap_top_alpha=0.55, cap_bottom_alpha=0.12)
    assert g["ball"] == dict(fill_alpha=0.55, rim_px=1.5, highlight_alpha=0.6)
    assert gs.STYLES == ("current", "glass")
    assert gs.glass_values() == g


def _good():
    return json.loads(gs.DATA_FILE.read_text(encoding="utf-8"))


def _bad_schema():
    d = _good(); d["schema"] = 2
    return json.dumps(d)


def _no_blur():
    d = _good(); del d["styles"]["glass"]["blur_px"]
    return json.dumps(d)


@pytest.mark.parametrize("content", [None, "{", _bad_schema, _no_blur])
def test_broken_file_falls_back(tmp_path, content, caplog):
    p = tmp_path / "styles.json"
    if content is not None:
        p.write_text(content() if callable(content) else content, encoding="utf-8")
    with caplog.at_level("WARNING"):
        assert gs.load_styles(p) == {"current": {}}
    assert any("Glass style unavailable" in r.message for r in caplog.records)


def test_contrast_ratio_known_values():
    assert gs.contrast_ratio("#000000", "#FFFFFF") == pytest.approx(21.0)
    assert gs.contrast_ratio("#777777", "#FFFFFF") == pytest.approx(4.48, abs=0.01)


def test_composite():
    assert gs.composite("#FFFFFF", 0.5, "#000000") == "#808080"
    assert gs.composite("#123456", 1.0, "#FFFFFF") == "#123456"


def test_safe_alpha_raises_until_readable():
    # stops at the first 0.05 step that reaches 4.5:1 over the backdrop
    a = gs.safe_panel_alpha("#FFFFFF", "#000000", ["#FFD6E6"], 0.14)
    assert a == pytest.approx(0.49)
    assert gs.contrast_ratio("#FFFFFF", gs.composite("#000000", a, "#FFD6E6")) >= 4.5
    assert gs.contrast_ratio("#FFFFFF", gs.composite("#000000", 0.44, "#FFD6E6")) < 4.5
    b = gs.safe_panel_alpha("#000000", "#FFFFFF", ["#202020"], 0.14)
    assert b == pytest.approx(0.39)
    assert gs.contrast_ratio("#000000", gs.composite("#FFFFFF", b, "#202020")) >= 4.5
    assert gs.contrast_ratio("#000000", gs.composite("#FFFFFF", 0.34, "#202020")) < 4.5


def test_safe_alpha_caps_when_never_readable():
    assert gs.safe_panel_alpha("#FFFFFF", "#FFFFFF", ["#FFD6E6"], 0.14) == 0.85


def test_safe_alpha_unchanged_when_already_readable():
    assert gs.safe_panel_alpha("#000000", "#FFFFFF", ["#FFFFFF"], 0.55) == 0.55
