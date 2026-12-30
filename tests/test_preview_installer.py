"""The preview's installer must never take the current app's place or close a window (the rest: build_preview_installer.py)."""
import re
from pathlib import Path

PACKAGING = Path(__file__).resolve().parents[1] / "packaging"


def setting(script: str, name: str) -> str:
    return re.search(rf"^{name}=(.*)$", (PACKAGING / script).read_text(encoding="utf-8"), re.M).group(1).strip()


def test_it_shares_nothing_with_the_current_installer():
    for name in ("AppId", "AppName", "DefaultDirName", "OutputBaseFilename"):
        assert setting("installer-preview.iss", name) != setting("installer.iss", name), name
    assert setting("installer-preview.iss", "DisableDirPage") == "yes"
    assert "{group}" not in (PACKAGING / "installer-preview.iss").read_text(encoding="utf-8")


def test_it_never_closes_the_app():
    assert setting("installer-preview.iss", "CloseApplications") == "no"


def test_only_its_own_program_folders_are_cleared():
    text = (PACKAGING / "installer-preview.iss").read_text(encoding="utf-8")
    cleared = re.findall(r"^Type: .*$", text, re.M)
    assert len(cleared) == 2 and all("Check: IsPreview" in line for line in cleared)
    assert {re.search(r'Name: "([^"]+)"', line).group(1) for line in cleared} == {r"{app}\app", r"{app}\runtime"}
    assert "[UninstallDelete]" not in text


def test_it_has_the_name_the_app_looks_for_in_a_release():
    view_model = (PACKAGING.parent / "android/shared/src/commonMain/kotlin/app/squigmatch/shared/about/AboutViewModel.kt").read_text(encoding="utf-8")
    asset = re.search(r'const val DESKTOP_ASSET = "([^"]+)"', view_model).group(1)
    assert setting("installer-preview.iss", "OutputBaseFilename") + ".exe" == asset
