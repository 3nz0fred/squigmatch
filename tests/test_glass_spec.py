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
    assert "backdrop_blobs" not in g
    assert g["backdrop"] == dict(
        blobs=[["primary", 0.15, 0.20, 0.45], ["secondary", 0.85, 0.30, 0.45], ["tertiary", 0.50, 0.95, 0.55]],
        stops=[0.55, 0.30, 0.0], wash_cap=[0.20, 0.32, 0.44, 0.55], radius_basis="max_side", blur_factor=4)
    assert g["plot_alpha_min"] == 0.80 and g["chip_alpha_min"] == 0.75
    assert g["knob"] == dict(
        track_alpha=0.25, arc_width_px=7, cap_top_alpha=0.55, cap_bottom_alpha=0.12, design_px=120, arc_min_px=3,
        arc_radius=44, cap_radius=32, arc_start_deg=225, arc_sweep_deg=270, track_light_factor=0.5,
        cap_rim_px=1.2, cap_rim_alpha_dark=0.7, cap_rim_alpha_light=0.45, hover_alpha=0.08, drag_alpha=0.16,
        highlight_alpha=0.28, highlight_dy=-14, highlight_rx=20, highlight_ry=9, pointer_radius=24,
        pointer_dot_px=4, pointer_dot_min_px=2)
    assert g["ball"] == dict(
        fill_alpha=0.55, rim_px=1.5, highlight_alpha=0.6, highlight_x=0.32, highlight_y=0.28, highlight_radius=0.17,
        disabled_fill_alpha=0.12, rim_alpha_dark=0.9, rim_alpha_light=0.6, chip_rim_alpha=0.55,
        chip_highlight_factor=0.5)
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


def _edit(fn):
    def make():
        d = _good()
        fn(d["styles"]["glass"])
        return json.dumps(d)
    return make


_BROKEN = [
    _edit(lambda g: g.pop("backdrop")),
    _edit(lambda g: g.__setitem__("backdrop_blobs", g.pop("backdrop")["blobs"])),     # the old flat shape
    _edit(lambda g: g["backdrop"].__setitem__("blobs", [])),
    _edit(lambda g: g["backdrop"].__setitem__("stops", [0.5, 0.2])),
    _edit(lambda g: g["backdrop"].__setitem__("stops", [0.5, "x", 0])),
    _edit(lambda g: g["backdrop"].__setitem__("radius_basis", 3)),
    _edit(lambda g: g["backdrop"].pop("blur_factor")),
    _edit(lambda g: g.pop("plot_alpha_min")),
    _edit(lambda g: g.__setitem__("chip_alpha_min", True)),
    _edit(lambda g: g["knob"].pop("design_px")),
    _edit(lambda g: g["ball"].pop("highlight_x")),
]


@pytest.mark.parametrize("content", _BROKEN)
def test_incomplete_glass_values_fall_back(tmp_path, content):
    p = tmp_path / "styles.json"
    p.write_text(content(), encoding="utf-8")
    assert gs.load_styles(p) == {"current": {}}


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


# ---- backdrop_peak_alpha (D1) and the blob colour keys (D2)
def test_peak_alpha_stops_partway():
    # white text on a black window over a pale pink blob: 0.50 is the strongest that still reads
    a = gs.backdrop_peak_alpha(["#FFFFFF"], ["#FFD6E6"], "#000000")
    assert a == 0.5
    assert gs.contrast_ratio("#FFFFFF", gs.composite("#FFD6E6", 0.50, "#000000")) >= 4.5
    assert gs.contrast_ratio("#FFFFFF", gs.composite("#FFD6E6", 0.55, "#000000")) < 4.5


def test_peak_alpha_starts_where_asked_and_steps_by_005():
    assert gs.backdrop_peak_alpha(["#FFFFFF"], ["#FFFFFF"], "#000000") == 0.45
    assert gs.backdrop_peak_alpha(["#FFFFFF"], ["#FFFFFF"], "#000000", start=0.30) == 0.30


def test_peak_alpha_hits_the_floor():
    assert gs.backdrop_peak_alpha(["#777777"], ["#FFD6E6"], "#000000") == 0.10
    assert gs.backdrop_peak_alpha(["#777777"], ["#FFD6E6"], "#000000", floor=0.2) == 0.2


def test_peak_alpha_skips_a_text_colour_that_fails_on_the_plain_window():
    assert gs.contrast_ratio("#555555", "#000000") < 4.5
    both = gs.backdrop_peak_alpha(["#FFFFFF", "#555555"], ["#FFD6E6"], "#000000")
    assert both == gs.backdrop_peak_alpha(["#FFFFFF"], ["#FFD6E6"], "#000000") == 0.5
    assert gs.backdrop_peak_alpha(["#555555"], ["#FFD6E6"], "#000000") == 0.55      # nothing left to protect


def test_one_contrast_formula():
    from squigmatch.ui import themes
    assert gs.contrast_ratio is themes.contrast_ratio and gs.luminance is themes.luminance
    assert not hasattr(gs, "_lin") and not hasattr(gs, "_luminance")
    # the sRGB threshold is 0.04045: byte 10 (0.0392) is on the linear branch, byte 11 (0.0431) on the power branch
    assert gs.luminance("#0A0A0A") == pytest.approx(0.0 + 10 / 255 / 12.92)
    assert gs.luminance("#0B0B0B") == pytest.approx(((11 / 255 + 0.055) / 1.055) ** 2.4)


def test_strip_alpha_is_the_max_over_the_text_colours_it_carries():
    backs = ["#FFD6E6", "#000000"]
    one = {t: gs.safe_panel_alpha(t, "#000000", backs, 0.14) for t in ("#FFFFFF", "#CCCCCC")}
    assert one["#CCCCCC"] > one["#FFFFFF"]
    assert gs.strip_alpha(["#FFFFFF", "#CCCCCC"], "#000000", backs, "#000000", 0.14) == one["#CCCCCC"]


def test_strip_alpha_skips_colours_failing_on_the_plain_window_and_defaults_to_start():
    assert gs.contrast_ratio("#555555", "#000000") < 4.5
    backs = ["#FFD6E6", "#000000"]
    assert gs.strip_alpha(["#FFFFFF", "#555555"], "#000000", backs, "#000000", 0.14) ==         gs.safe_panel_alpha("#FFFFFF", "#000000", backs, 0.14)
    assert gs.strip_alpha(["#555555"], "#000000", backs, "#000000", 0.14) == 0.14


def test_status_pill_alpha_never_worse_than_the_plain_window_and_capped_at_one():
    backs = ["#FFD6E6", "#102030", "#000000"]
    a = gs.status_pill_alpha(["#FF453A"], "#000000", backs, 0.14)
    own = gs.contrast_ratio("#FF453A", "#000000")
    assert 0.14 <= a < 1.0
    for b in backs:
        assert gs.contrast_ratio("#FF453A", gs.composite("#000000", a, b)) >= min(4.5, own)
    prev = round(a - 0.05, 2)
    assert prev < 0.14 or any(gs.contrast_ratio("#FF453A", gs.composite("#000000", prev, b)) < min(4.5, own) for b in backs)
    # a colour that fails 4.5 on the plain window is held to its own contrast, not skipped
    assert gs.contrast_ratio("#777777", "#FFFFFF") < 4.5
    b2 = gs.status_pill_alpha(["#777777"], "#FFFFFF", ["#000000"], 0.55)
    assert b2 == 1.0 or gs.contrast_ratio("#777777", gs.composite("#FFFFFF", b2, "#000000")) >= gs.contrast_ratio("#777777", "#FFFFFF")
    assert gs.status_pill_alpha(["#777777"], "#FFFFFF", ["#101010"], 0.55) <= 1.0


def test_blob_colour_keys():
    assert [gs.blob_colour_key(r) for r in ("primary", "secondary", "tertiary")] == [
        "GLASS_PRIMARY", "GLASS_SECONDARY", "GLASS_TERTIARY"]
    assert gs.blob_colour_key("nope") == "GLASS_PRIMARY"
