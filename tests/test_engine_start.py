"""The start values the apps show for a default nobody set are the ones the engine really starts with."""
import re
from pathlib import Path

from squigmatch_mobile import session as sm

SETTINGS = Path(__file__).parents[1] / "android/shared/src/commonMain/kotlin/app/squigmatch/shared/settings/AppSettings.kt"


def test_engine_start_values_match_the_apps(tmp_path):
    from squigmatch import devices, library

    s = sm.Session("iem", library.Library(tmp_path / "library.json"), devices.load_devices())
    body = SETTINGS.read_text(encoding="utf-8").split("object EngineStart {")[1].split("}")[0]
    shown = dict(re.findall(r"const val (\w+) = (\w+)", body))
    assert shown == {
        "BANDS": str(s.n_bands), "MAX_OUT": str(s.max_out).lower(), "SHELVES": str(s.use_shelves).lower(),
        "SMOOTH": str(s.smoothing).lower(), "LAYER": str(s.layer_prefs).lower(),
    }
