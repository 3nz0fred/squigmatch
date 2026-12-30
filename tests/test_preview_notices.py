import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "packaging"))
import check_preview_notices as notices
sys.path.pop(0)


@pytest.fixture
def preview(tmp_path):
    app = tmp_path / "app"
    app.mkdir()
    for name in ("desktop-desktop", "jna-5.17.0", "skiko-awt-runtime-windows-x64-0.150.2", "haze-jvm"):
        (app / f"{name}-{'a' * 30}.jar").touch()
    legal = tmp_path / "runtime/legal/java.base"
    legal.mkdir(parents=True)
    (legal / "LICENSE").touch()
    (tmp_path / "runtime/release").write_text('MODULES="java.base"')
    return tmp_path


def test_preview_and_all_allowed_engine_packages_have_notices(preview):
    notices.check_notices(preview)


def test_unknown_jar_is_not_covered_by_a_similar_name(preview):
    (preview / "app/jna-extra-1.0.jar").touch()
    with pytest.raises(ValueError, match="jna-extra"):
        notices.check_notices(preview)


def test_missing_engine_notice(preview, tmp_path):
    copy = tmp_path / "notices.md"
    copy.write_text(notices.NOTICES.read_text(encoding="utf-8").replace("`cffi`", ""), encoding="utf-8")
    with pytest.raises(ValueError, match="cffi"):
        notices.check_notices(preview, copy)


def test_missing_runtime_licence(preview):
    (preview / "runtime/release").write_text('MODULES="java.base java.desktop"')
    with pytest.raises(ValueError, match="licence for java.desktop"):
        notices.check_notices(preview)
