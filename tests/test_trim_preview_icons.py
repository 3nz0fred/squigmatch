"""Minimal archives exercise the optional desktop icon copy without requiring Gradle."""
import sys
from pathlib import Path
from zipfile import ZipFile

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "packaging"))
import trim_preview_icons as trim
sys.path.pop(0)

ADD = trim.PREFIX + "rounded/AddKt"
BACK = trim.PREFIX + "automirrored/rounded/ArrowBackKt"
UNUSED = trim.PREFIX + "filled/UnusedKt"


def archive(folder, module, entries):
    jar = folder / (module + "-1.7.3-" + "a" * 32 + ".jar")
    with ZipFile(jar, "w") as z:
        for name, data in entries.items():
            z.writestr(name, data)
    return jar


@pytest.fixture
def image(tmp_path, monkeypatch):
    src = tmp_path / "original"
    folder = src / "app"
    folder.mkdir(parents=True)
    core = archive(folder, "material-icons-core-desktop", {
        ADD + ".class": "L" + BACK + ";", trim.PREFIX + "Icons.class": "support",
        "META-INF/LICENSE": "keep this",
    })
    extra = archive(folder, "material-icons-extended-desktop", {
        BACK + ".class": "vector", UNUSED + ".class": "drop this",
    })
    archive(folder, "feature", {"Example.class": ADD.replace("/", ".")})
    (folder / "SquigMatch.cfg").write_text(core.name + "\n" + extra.name)
    monkeypatch.setattr(trim, "check_notices", lambda path: None)
    return src


def test_transitive_icons_and_metadata_are_preserved_in_a_separate_copy(image, tmp_path):
    output = tmp_path / "small"
    original = (image / "app/SquigMatch.cfg").read_bytes()
    report = trim.trim(image, output)
    assert report["icons"] == sorted(n.replace("/", ".") for n in (ADD, BACK))
    assert (image / "app/SquigMatch.cfg").read_bytes() == original
    names = (output / "app/SquigMatch.cfg").read_text().splitlines()
    with ZipFile(output / "app" / names[0]) as core, ZipFile(output / "app" / names[1]) as extra:
        assert core.read("META-INF/LICENSE") == b"keep this"
        assert core.read(trim.PREFIX + "Icons.class") == b"support"
        assert extra.read(BACK + ".class") == b"vector"
        assert UNUSED + ".class" not in extra.namelist()
    with pytest.raises(ValueError, match="new output"):
        trim.trim(image, output)


@pytest.mark.parametrize("issue", ["signed", "missing", "launcher"])
def test_rejects_unsafe_or_incomplete_input(image, tmp_path, issue):
    folder = image / "app"
    if issue == "signed":
        with ZipFile(next(folder.glob("material-icons-core*.jar")), "a") as jar:
            jar.writestr("META-INF/SIGN.SF", "signature")
    elif issue == "missing":
        archive(folder, "broken", {"Broken.class": trim.PREFIX + "rounded/MissingKt"})
    else:
        (folder / "SquigMatch.cfg").write_text("no JAR references")
    output = tmp_path / "small"
    with pytest.raises(ValueError, match="unsigned|Unresolved|launcher"):
        trim.trim(image, output)
    assert not output.exists()
