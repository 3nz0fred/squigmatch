"""The desktop engine folder: what the package check refuses, the lock it is built from and the frozen import check."""
import ast
import importlib.util
import json
import os
import re
import subprocess
import sys
import unittest
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
if not (ROOT / "packaging" / "check_bundle.py").exists():
    raise unittest.SkipTest("packaging/ is not part of the single-file script")


def load(name):
    spec = importlib.util.spec_from_file_location("squigmatch_packaging_" + name, ROOT / "packaging" / (name + ".py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


check_bundle = load("check_bundle")
build = load("build_compose_desktop")


def engine_folder(tmp_path, *extra):
    """A small stand-in for a built engine folder."""
    folder = tmp_path / "engine"
    for part in ("_internal/numpy/core", "_internal/scipy", "_internal/numpy-2.2.6.dist-info", "_internal/squigmatch/data", *extra):
        (folder / part).mkdir(parents=True, exist_ok=True)
        (folder / part / "a.bin").write_bytes(b"x" * 10)
    (folder / "squigmatch-sidecar.exe").write_bytes(b"MZ")
    (folder / "_internal" / "_socket.pyd").write_bytes(b"x")
    (folder / "_internal" / "python310.dll").write_bytes(b"x")
    for name in needed_files():
        (folder / "_internal" / name).parent.mkdir(parents=True, exist_ok=True)
        (folder / "_internal" / name).write_bytes(b"x")
    return folder


def needed_files():
    """What the engine reads as files, so no import notices when one is gone (paths under _internal)."""
    data = sorted("squigmatch/data/" + f.name for f in (ROOT / "squigmatch" / "data").iterdir() if f.is_file())
    assert "squigmatch/data/themes.json" in data
    return ["certifi/cacert.pem", "THIRD_PARTY_NOTICES.md", *data]


def no_archive(_exe):
    return ["os", "json.decoder", "numpy.linalg", "squigmatch_mobile.bridge", "winrt.system"]


def test_a_clean_folder_passes(tmp_path):
    assert check_bundle.check(engine_folder(tmp_path), archive=no_archive) == []


@pytest.mark.parametrize("extra", ["_internal/torch/lib", "_internal/pandas-2.0.0.dist-info"])
def test_an_unlisted_package_fails(tmp_path, extra):
    problems = check_bundle.check(engine_folder(tmp_path, extra), archive=no_archive)
    assert len(problems) == 1 and ("torch" in problems[0] or "pandas" in problems[0])


def test_an_unlisted_package_inside_the_exe_archive_fails(tmp_path):
    problems = check_bundle.check(engine_folder(tmp_path), archive=lambda e: no_archive(e) + ["matplotlib.pyplot"])
    assert len(problems) == 1 and "matplotlib" in problems[0]


def test_an_unlisted_library_beside_the_packages_fails(tmp_path):
    folder = engine_folder(tmp_path)
    (folder / "_internal" / "cudart64_12.dll").write_bytes(b"x")
    problems = check_bundle.check(folder, archive=no_archive)
    assert len(problems) == 1 and "cudart64_12.dll" in problems[0]


@pytest.mark.parametrize("extra", ["_internal/PyQt6/Qt6", "_internal/PyQt6_sip-13.0.dist-info", "_internal/PySide6"])
def test_qt_fails_even_if_someone_lists_it(tmp_path, extra):
    allowed = check_bundle.ALLOWED | {"PyQt6", "PyQt6_sip", "PySide6"}
    problems = check_bundle.check(engine_folder(tmp_path, extra), allowed=allowed, archive=no_archive)
    assert len(problems) == 1 and "never" in problems[0]


def test_an_oversized_folder_fails(tmp_path):
    folder = engine_folder(tmp_path)
    with open(folder / "_internal" / "numpy" / "big.bin", "wb") as f:
        f.truncate(3 * 1024 * 1024)
    problems = check_bundle.check(folder, max_mb=2, archive=no_archive)
    assert len(problems) == 1 and "MB" in problems[0]


def test_a_folder_that_is_not_an_engine_fails(tmp_path):
    assert "squigmatch-sidecar.exe" in check_bundle.check(tmp_path, archive=no_archive)[0]


@pytest.mark.parametrize("how", ["missing", "empty"])
@pytest.mark.parametrize("name", needed_files())
def test_a_missing_or_empty_file_the_engine_reads_fails(tmp_path, name, how):
    folder = engine_folder(tmp_path)
    target = folder / "_internal" / name
    if how == "missing":
        target.unlink()
    else:
        target.write_bytes(b"")
    problems = check_bundle.check(folder, archive=no_archive)
    assert len(problems) == 1 and name in problems[0]


def test_the_package_list_is_the_same_for_the_same_folder(tmp_path):
    folder = engine_folder(tmp_path)
    assert check_bundle.packages(folder, no_archive) == ["certifi", "numpy", "scipy", "squigmatch", "squigmatch_mobile", "winrt"]


def test_cli_and_engine_leave_qt_to_the_gui(tmp_path):
    env = dict(os.environ, SQUIGMATCH_HOME=str(tmp_path), SQUIGMATCH_NO_DEVICE_SCAN="1")
    env.pop("PYQTGRAPH_QT_LIB", None)
    probe = """
import os, sys
import squigmatch.cli, squigmatch_mobile.bridge, squigmatch.qt_import
assert "PYQTGRAPH_QT_LIB" not in os.environ
assert not any(m.startswith(("PyQt", "PySide", "pyqtgraph", "squigmatch.ui")) for m in sys.modules)
import squigmatch.ui
assert os.environ["PYQTGRAPH_QT_LIB"] == "PyQt6"
"""
    subprocess.run([sys.executable, "-c", probe], cwd=ROOT, env=env, timeout=90, check=True)


def test_generated_script_only_requires_qt_for_gui_modes(tmp_path):
    script = load("make_single_file").build(tmp_path / "SquigMatch.py")
    probe = """
import importlib.util, runpy, sys
single = runpy.run_path(sys.argv[1])
from squigmatch.__main__ import wants_gui
find = importlib.util.find_spec
importlib.util.find_spec = lambda name: None if name in ("PyQt6", "pyqtgraph") else find(name)
for args in ([], ["gui"], ["--self-test"]):
    sys.argv[1:] = args
    assert single["_missing_dependencies"](wants_gui()) == ["PyQt6", "pyqtgraph"]
sys.argv[1:] = ["--help"]
assert not single["_missing_dependencies"](wants_gui())
assert "squigmatch.ui" not in sys.modules
raise SystemExit(single["_main"]())
"""
    result = subprocess.run([sys.executable, "-c", probe, str(script)], cwd=tmp_path,
                            capture_output=True, text=True, timeout=90,
                            env=dict(os.environ, SQUIGMATCH_HOME=str(tmp_path), SQUIGMATCH_NO_DEVICE_SCAN="1"))
    assert result.returncode == 0 and "match" in result.stdout, result.stderr


def test_headless_build_is_separate_and_needs_no_qt_artwork(tmp_path, monkeypatch):
    pack = load("build")
    monkeypatch.setattr(pack.sys, "platform", "win32")
    calls = []
    monkeypatch.setattr(pack, "pyinstaller", lambda *args, **kwargs: calls.append((args, kwargs)))
    monkeypatch.setattr(pack, "make_icon", lambda *_: pytest.fail("Qt icon generator was used"))
    assert pack.main(["--headless-cli", "--dist", str(tmp_path)]) == 0
    (args, options), = calls
    assert args[:3] == ("entry_headless.py", "squigmatch-cli-headless", False)
    assert args[3].is_file() and args[-1] == tmp_path
    assert options == {"headless": True}
    assert not list(tmp_path.iterdir())


def test_every_device_module_is_in_the_import_check():
    wanted = check_bundle.import_modules()
    for py in (ROOT / "squigmatch" / "hwpeq").glob("*.py"):
        name = "squigmatch.hwpeq" + ("" if py.stem == "__init__" else "." + py.stem)
        assert name in wanted
    for third in ("hid", "sounddevice", "bleak", "winrt.windows.devices.enumeration", "numpy", "scipy.signal", "squigmatch_mobile.bridge"):
        assert third in wanted
    assert not [m for m in wanted if m.startswith("squigmatch.ui")]


def test_nothing_in_the_engine_imports_a_module_the_check_skips():
    skipped = {n.rsplit(".", 1)[1] for n in check_bundle.NOT_IN_ENGINE}
    engine = [ROOT.joinpath(*m.split(".")).with_suffix(".py") for m in check_bundle.import_modules()]
    for py in (p for p in engine if p.is_file()):
        for node in ast.walk(ast.parse(py.read_text(encoding="utf-8"))):
            if isinstance(node, ast.ImportFrom) and (node.level or (node.module or "").startswith("squigmatch")):
                names = {a.name for a in node.names} | set((node.module or "").split("."))
                assert not names & skipped, f"{py.name} imports {names & skipped}: take it off NOT_IN_ENGINE"


def run_import_check(tmp_path, *names):
    env = dict(os.environ, SQUIGMATCH_NO_DEVICE_SCAN="1", SQUIGMATCH_HOME=str(tmp_path / "squigmatch-test"))
    done = subprocess.run([sys.executable, "-m", "squigmatch_mobile.sidecar", "--home", env["SQUIGMATCH_HOME"], "--import-check", *names],
                          cwd=ROOT, env=env, capture_output=True, text=True, timeout=120)
    return done.returncode, json.loads(done.stdout.strip().splitlines()[-1])


def test_the_import_check_reports_each_failure(tmp_path):
    code, report = run_import_check(tmp_path, "squigmatch.dsp", "squigmatch.no_such_module")
    assert code == 1 and report["checked"] == 2 and list(report["failed"]) == ["squigmatch.no_such_module"]


def test_the_import_check_does_not_start_the_sound_system(tmp_path):
    pytest.importorskip("sounddevice")
    code, report = run_import_check(tmp_path, "sounddevice", "squigmatch.audio")
    assert code == 0, report
    assert report["sound_started"] is False


def lock_lines(name):
    out = {}
    for line in (ROOT / name).read_text(encoding="utf-8").splitlines():
        m = re.match(r"^([A-Za-z0-9_.\-]+)\s*([=<>!~][^;#]*)", line)
        if m:
            out[m.group(1).lower().replace("_", "-")] = m.group(2).strip()
    return out


def test_the_engine_lock_agrees_with_the_app_lock_and_has_no_qt():
    engine, app = lock_lines("requirements-engine.txt"), {**lock_lines("requirements-lock.txt"), **lock_lines("requirements-build.txt")}
    assert not [n for n in engine if n.startswith(("pyqt", "pyside", "pytest"))]
    assert {n: v for n, v in engine.items() if n in app and app[n].startswith("==") and app[n] != v} == {}
    shipped = {n for n in app if not n.startswith(("pyqt", "pytest"))}
    assert shipped <= set(engine)


def test_the_winrt_modules_frozen_in_are_the_ones_locked():
    locked = {n.replace("-", ".") for n in lock_lines("requirements-engine.txt") if n.startswith("winrt-windows")}
    assert {m for m in build.WINRT_MODULES} <= locked
    assert "winrt.windows.devices.enumeration" in build.WINRT_MODULES


def test_a_missing_java_is_named(tmp_path):
    env = {"JAVA_HOME": str(tmp_path / "nothing"), "ANDROID_HOME": str(tmp_path), "PATH": ""}
    assert "Java" in build.missing_toolchain(env, tmp_path)


def fake_jdk(tmp_path):
    jdk = tmp_path / "jdk"
    (jdk / "bin").mkdir(parents=True)
    for tool in ("java", "jpackage"):
        (jdk / "bin" / (tool + (".exe" if os.name == "nt" else ""))).write_bytes(b"")
    return jdk


def test_a_missing_android_sdk_is_named(tmp_path):
    env = {"JAVA_HOME": str(fake_jdk(tmp_path)), "PATH": ""}
    assert "Android" in build.missing_toolchain(env, tmp_path)
    (tmp_path / "local.properties").write_text("sdk.dir=" + (tmp_path / "gone").as_posix(), encoding="utf-8")
    assert "Android" in build.missing_toolchain(env, tmp_path)


@pytest.mark.parametrize("how", ["env", "file"])
def test_java_and_android_found(tmp_path, how):
    env = {"JAVA_HOME": str(fake_jdk(tmp_path)), "PATH": ""}
    sdk = tmp_path / "sdk"
    sdk.mkdir()
    if how == "env":
        env["ANDROID_HOME"] = str(sdk)
    else:   # the way Android Studio writes it: the drive colon escaped
        (tmp_path / "local.properties").write_text("sdk.dir=" + sdk.as_posix().replace(":", "\\:"), encoding="utf-8")
    assert build.missing_toolchain(env, tmp_path) is None


def recorder(monkeypatch, fail_on=None):
    """Stands in for build.run: keeps the commands, runs none, and can fail at the one that names [fail_on]."""
    ran = []

    def run(cmd, cwd=None, dry_run=False, env=None):
        ran.append([str(c) for c in cmd])
        if fail_on and any(fail_on in str(c) for c in cmd):
            raise subprocess.CalledProcessError(1, cmd)

    monkeypatch.setattr(build, "run", run)
    return ran


def test_the_environment_is_never_made_in_the_repository():
    with pytest.raises(SystemExit, match="outside the repository"):
        build.fresh_env(ROOT / "build" / "engine-env", dry_run=True)


@pytest.mark.parametrize("levels", [0, 1])
def test_an_environment_that_holds_the_repository_is_never_emptied(tmp_path, monkeypatch, levels):
    outer = tmp_path / "env"
    repo = outer.joinpath(*["sub"] * levels, "repo")
    repo.mkdir(parents=True)
    (repo / "work.txt").write_text("mine", encoding="utf-8")
    (outer / "pyvenv.cfg").write_text("home = x", encoding="utf-8")
    (outer / build.ENV_MARKER).write_text("", encoding="utf-8")   # even one this script made
    monkeypatch.setattr(build, "ROOT", repo.resolve())
    recorder(monkeypatch)
    with pytest.raises(SystemExit, match="holds the repository"):
        build.fresh_env(outer)
    assert (repo / "work.txt").read_text(encoding="utf-8") == "mine"


@pytest.mark.parametrize("files", [["keep.txt"], ["keep.txt", "pyvenv.cfg"]])
def test_a_folder_this_script_did_not_make_is_never_emptied(tmp_path, monkeypatch, files):
    for name in files:   # with pyvenv.cfg: an ordinary environment of the user's
        (tmp_path / name).write_text("mine", encoding="utf-8")
    recorder(monkeypatch)
    with pytest.raises(SystemExit, match="not made by this script"):
        build.fresh_env(tmp_path)
    assert (tmp_path / "keep.txt").read_text(encoding="utf-8") == "mine"


@pytest.mark.parametrize("before", ["absent", "empty"])
def test_the_scripts_own_environment_is_emptied_and_made_again(tmp_path, monkeypatch, before):
    env_dir = tmp_path / "env"
    if before == "empty":
        env_dir.mkdir()
    ran = recorder(monkeypatch)
    build.fresh_env(env_dir)
    (env_dir / "old.txt").write_text("from the last build", encoding="utf-8")
    build.fresh_env(env_dir)
    assert not (env_dir / "old.txt").exists() and (env_dir / build.ENV_MARKER).is_file()
    assert len(ran) == 6


def test_an_environment_that_failed_to_build_can_be_built_again(tmp_path, monkeypatch):
    env_dir = tmp_path / "env"
    recorder(monkeypatch, fail_on="venv")
    with pytest.raises(subprocess.CalledProcessError):
        build.fresh_env(env_dir)
    (env_dir / "half.txt").write_text("x", encoding="utf-8")
    recorder(monkeypatch)
    build.fresh_env(env_dir)
    assert not (env_dir / "half.txt").exists()


def test_preview_audit_uses_the_isolated_build_interpreter_and_final_image(monkeypatch, tmp_path):
    calls = []
    monkeypatch.setattr(build, "run", lambda cmd, **kwargs: calls.append((cmd, kwargs)))
    build.audit_preview(tmp_path)
    (cmd, options), = calls
    assert Path(cmd[0]) == build._env_python(tmp_path)
    assert Path(cmd[1]).name == "check_preview_notices.py"
    assert Path(cmd[2]) == build.GRADLE_DIST_OUT
    assert "PYTHONPATH" not in options["env"]


def step(cmd):
    """Which step of the engine build a command is."""
    if "PyInstaller" in cmd:
        return "freeze"
    if any(c.endswith("check_bundle.py") for c in cmd):
        return "bundle check"
    if "venv" in cmd:
        return "venv"
    if "install" in cmd:
        assert cmd[-2] == "-r" and cmd[-1].endswith("requirements-engine.txt")
        return "install"
    return " ".join(cmd[1:4])


STEPS = ["venv", "install", "-m pip check", "freeze", "bundle check"]


def test_the_engine_is_built_in_order_and_checked_last(tmp_path, monkeypatch):
    ran = recorder(monkeypatch)
    built = build.build_sidecar(dry_run=True, env_dir=tmp_path / "env", out=tmp_path / "out")
    assert [step(c) for c in ran] == STEPS
    assert str(built) in ran[-1]
    notices = f"{ROOT / 'THIRD_PARTY_NOTICES.md'}{os.pathsep}."
    assert ran[3][ran[3].index(notices) - 1] == "--add-data"


@pytest.mark.parametrize("passes", [True, False])
def test_only_a_checked_engine_is_staged(tmp_path, monkeypatch, passes):
    staged = tmp_path / "resources" / "sidecar"
    monkeypatch.setattr(build, "SIDECAR_DIST", tmp_path / "dist")
    monkeypatch.setattr(build, "SIDECAR_WORK", tmp_path / "work")
    monkeypatch.setattr(build, "APP_RES_WINDOWS", staged)
    (tmp_path / "dist" / "squigmatch-sidecar").mkdir(parents=True)
    (tmp_path / "dist" / "squigmatch-sidecar" / "new.bin").write_bytes(b"new")
    staged.mkdir(parents=True)
    (staged / "old.bin").write_bytes(b"old")
    ran = recorder(monkeypatch, fail_on=None if passes else "check_bundle.py")
    if passes:
        build.build_sidecar(env_dir=tmp_path / "env")
    else:
        with pytest.raises(subprocess.CalledProcessError):
            build.build_sidecar(env_dir=tmp_path / "env")
    assert [step(c) for c in ran] == STEPS
    assert [f.name for f in staged.iterdir()] == ["new.bin" if passes else "old.bin"]


def code_of(path):
    """A Kotlin file without its comments."""
    text = re.sub(r"/\*.*?\*/", "", (ROOT / path).read_text(encoding="utf-8"), flags=re.S)
    return "\n".join(re.sub(r"(^|\s)//.*", "", line) for line in text.splitlines())


def test_the_window_and_the_launcher_use_the_apps_icon():
    desktop = "android/desktop/"
    assert re.search(r"\bwindow\.setAppIcon\(\)", code_of(desktop + "src/desktopMain/kotlin/app/squigmatch/desktop/Main.kt"))
    named = re.search(r'\biconFile\.set\(project\.file\("([^"]+)"\)\)', code_of(desktop + "build.gradle.kts"))
    assert named and named.group(1).endswith("/squigmatch.ico") and (ROOT / desktop / named.group(1)).is_file()


def test_the_build_sees_no_packages_or_libraries_of_this_pc(monkeypatch):
    monkeypatch.setenv("PYTHONPATH", "C:/elsewhere")
    monkeypatch.setenv("PATH", os.pathsep.join(["C:/cuda/bin", os.environ.get("PATH", "")]))
    env = build.clean_env(Path("C:/x/env"))
    assert "PYTHONPATH" not in env and "cuda" not in env["PATH"] and env["PYTHONNOUSERSITE"] == "1"


@pytest.mark.parametrize("msi", [True, False])
def test_windows_packaging_defaults_to_the_icon_subset(monkeypatch, msi):
    commands = []
    monkeypatch.setattr(build, "run", lambda command, **options: commands.append((command, options)))
    build.build_desktop(msi=msi, dry_run=True)
    build.build_desktop(msi=msi, dry_run=True, full_icons=True)
    assert "-PfullIcons=false" in commands[0][0]
    assert "-PfullIcons=true" in commands[1][0]
    assert commands[0][1]["env"]["SQUIGMATCH_BUILD_PYTHON"] == sys.executable
