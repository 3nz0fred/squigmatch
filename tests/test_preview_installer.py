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


def test_preview_shortcuts_and_process_have_their_own_taskbar_identity():
    desktop = PACKAGING.parent / "android/desktop/src/desktopMain/kotlin/app/squigmatch/desktop"
    source = (desktop / "AppIcon.kt").read_text(encoding="utf-8")
    identity = re.search(r'const val PREVIEW_APP_ID = "([^"]+)"', source).group(1)
    assert identity != "SquigMatch.App"
    script = (PACKAGING / "installer-preview.iss").read_text(encoding="utf-8")
    links = script.split("[Icons]")[1].split("[Run]")[0].strip().splitlines()
    assert len(links) == 2 and all(f'AppUserModelID: "{identity}"' in line for line in links)


def test_it_never_closes_the_app():
    assert setting("installer-preview.iss", "CloseApplications") == "no"


def test_only_preview_folders_are_cleared_and_the_config_survives_until_last():
    text = (PACKAGING / "installer-preview.iss").read_text(encoding="utf-8")
    cleared = re.findall(r"^Type: .*$", text, re.M)
    assert len(cleared) == 2 and all("Check: IsPreview" in line for line in cleared)
    # Each IsPreview call needs app\SquigMatch.cfg, including the check for runtime.
    assert [re.search(r'Name: "([^"]+)"', line).group(1) for line in cleared] == [r"{app}\runtime", r"{app}\app"]
    assert "[UninstallDelete]" not in text


def test_it_has_the_name_the_app_looks_for_in_a_release():
    view_model = (PACKAGING.parent / "android/shared/src/commonMain/kotlin/app/squigmatch/shared/about/AboutViewModel.kt").read_text(encoding="utf-8")
    asset = re.search(r'const val DESKTOP_ASSET = "([^"]+)"', view_model).group(1)
    assert setting("installer-preview.iss", "OutputBaseFilename") + ".exe" == asset
