import hashlib
import shutil
import sys
import unittest
from pathlib import Path

import pytest

PACKAGING = Path(__file__).resolve().parents[1] / "packaging"
if "smsingle" in sys.modules and not (PACKAGING / "check_preview_notices.py").is_file():
    raise unittest.SkipTest("The single-file script does not include Windows packaging tools")

sys.path.insert(0, str(PACKAGING))
import check_preview_notices as notices
sys.path.pop(0)


@pytest.fixture
def preview(tmp_path):
    (tmp_path / "SquigMatch.exe").write_bytes(b"launcher")
    app = tmp_path / "app"
    app.mkdir()
    for name in ("desktop-desktop", "jna-5.17.0", "skiko-awt-runtime-windows-x64-0.150.2", "haze-jvm"):
        (app / f"{name}-{'a' * 30}.jar").touch()
    legal = tmp_path / "runtime/legal/java.base"
    legal.mkdir(parents=True)
    (legal / "LICENSE").write_text("licence")
    (app / "icudtl.dat").write_bytes(b"data")
    (app / notices.SKIKO).write_bytes(b"dll")
    (app / (notices.SKIKO + ".sha256")).write_text(hashlib.sha256(b"dll").hexdigest())
    internal = app / "resources/sidecar/_internal"
    internal.mkdir(parents=True)
    shutil.copyfile(notices.NOTICES, internal / notices.NOTICES.name)
    bridge = tmp_path / "runtime/legal/jdk.accessibility"
    bridge.mkdir()
    (bridge / "LICENSE").write_text("licence")
    (tmp_path / "runtime/bin").mkdir()
    for dll in ("javaaccessbridge.dll", "windowsaccessbridge-64.dll"):
        (tmp_path / "runtime/bin" / dll).write_bytes(b"dll")
    (tmp_path / "runtime/release").write_text('MODULES="java.base jdk.accessibility"')
    return tmp_path


def test_preview_and_all_allowed_engine_packages_have_notices(preview):
    notices.check_notices(preview)


def test_old_runtime_can_be_checked_but_cannot_pass_a_new_build(preview):
    (preview / "runtime/release").write_text('MODULES="java.base"')
    notices.check_notices(preview)
    with pytest.raises(ValueError, match="Missing jdk.accessibility"):
        notices.check_notices(preview, exact=True)


@pytest.mark.parametrize("dll", ["javaaccessbridge.dll", "windowsaccessbridge-64.dll"])
def test_access_bridge_requires_both_libraries(preview, dll):
    (preview / "runtime/bin" / dll).unlink()
    with pytest.raises(ValueError, match=dll):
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


def test_exact_audit_reads_the_archive_and_rejects_stale_rows(preview, monkeypatch):
    monkeypatch.setattr(notices, "check", lambda folder: [])
    monkeypatch.setattr(notices, "packages", lambda folder: ["unlisted_import"])
    with pytest.raises(ValueError, match="unlisted_import"):
        notices.check_notices(preview, exact=True)
    monkeypatch.setattr(notices, "packages", lambda folder: ["cffi"])
    with pytest.raises(ValueError, match="Unused preview notice entries"):
        notices.check_notices(preview, exact=True)


def test_native_libraries_need_notices(preview):
    (preview / "app/unlisted.dll").touch()
    with pytest.raises(ValueError, match="unlisted.dll"):
        notices.check_notices(preview)


def test_wrong_skiko_file(preview):
    (preview / "app" / notices.SKIKO).write_bytes(b"bad")
    with pytest.raises(ValueError, match="checksum"):
        notices.check_notices(preview)


def test_stale_engine_notices(preview):
    (preview / "app/resources/sidecar/_internal" / notices.NOTICES.name).write_text("old")
    with pytest.raises(ValueError, match="stale"):
        notices.check_notices(preview)


@pytest.mark.parametrize("name", ["LICENSE.txt", "PRIVACY.md", "THIRD_PARTY_NOTICES.md", "app/icudtl.dat"])
def test_installed_files_must_match_build(preview, name, tmp_path_factory):
    installed = tmp_path_factory.mktemp("installed")
    shutil.copytree(preview, installed, dirs_exist_ok=True)
    for dst, src in notices.DOCUMENTS.items():
        shutil.copyfile(src, installed / dst)
    (installed / "notes.txt").write_text("user file")
    assert notices.check_installed(installed) == 3
    notices.check_installed(installed, preview)
    (installed / name).write_bytes(b"oops")
    with pytest.raises(ValueError, match="changed installed file"):
        notices.check_installed(installed, preview)


def test_upgrade_rechecks_replaced_files_and_detects_leftovers(preview, tmp_path_factory):
    installed = tmp_path_factory.mktemp("upgrade")
    shutil.copytree(preview, installed, dirs_exist_ok=True)
    for dst, src in notices.DOCUMENTS.items():
        shutil.copyfile(src, installed / dst)
    notices.check_installed(installed, preview)
    target = installed / "app/icudtl.dat"
    target.write_bytes(b"oops")
    shutil.copystat(preview / "app/icudtl.dat", target)
    with pytest.raises(ValueError, match="changed installed file"):
        notices.check_installed(installed, preview)
    shutil.copyfile(preview / "app/icudtl.dat", target)
    (installed / "app/stale.jar").touch()
    with pytest.raises(ValueError, match="Unexpected installed"):
        notices.check_installed(installed, preview)
