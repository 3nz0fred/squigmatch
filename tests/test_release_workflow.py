"""What a release publishes (.github/workflows/release.yml): each file built by one job, signed, and under its fixed name."""
import base64
import hashlib
import importlib.util
import re
from pathlib import Path

import pytest

from squigmatch import ed25519, updates

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github" / "workflows" / "release.yml"
pytestmark = pytest.mark.skipif(not WORKFLOW.exists(), reason="only in a repository checkout")
# every updater looks for its file by name, so an old version needs these to stay as they are
CURRENT = {"SquigMatch.exe", "SquigMatch-Setup.exe", "squigmatch-cli.exe", "SquigMatch.py", "SquigMatch.apk"}
PREVIEW = "SquigMatch-Desktop-Setup.exe"
KEY = bytes(range(32))


def jobs() -> dict:
    """Each job's text. No YAML library: the tests don't install one."""
    text = WORKFLOW.read_text(encoding="utf-8").split("\njobs:\n", 1)[1]
    parts = re.split(r"^  (\w+):\n", text, flags=re.M)
    return dict(zip(parts[1::2], parts[2::2]))


def uploads(job: str) -> set:
    step = job.split("uses: actions/upload-artifact", 1)
    return set(re.findall(r"dist/([\w.-]+)", step[1])) if len(step) == 2 else set()


def published() -> list:
    return [f.removeprefix("dist/") for f in re.search(r'files="([^"]+)"', jobs()["publish"]).group(1).split()]


def test_exactly_these_files_are_published():
    assert sorted(published()) == sorted(CURRENT | {PREVIEW})


def test_each_file_comes_from_one_job_and_the_current_apps_from_their_own():
    built = {name: uploads(job) for name, job in jobs().items() if uploads(job)}
    assert built == {"windows": CURRENT - {"SquigMatch.apk"}, "android": {"SquigMatch.apk"}, "desktop": {PREVIEW}}


def test_publishing_waits_for_every_other_job_and_only_happens_for_a_tag():
    all_jobs = jobs()
    publish = all_jobs.pop("publish")
    assert set(re.search(r"needs: \[([^\]]+)\]", publish).group(1).split(", ")) == set(all_jobs)
    assert "if: startsWith(github.ref, 'refs/tags/')" in publish
    assert all("gh release" not in job for job in all_jobs.values())


def test_the_preview_is_tested_before_it_is_handed_over_and_has_no_secret():
    job = jobs()["desktop"]
    assert job.index("build_compose_desktop.py") < job.index("build_preview_installer.py --test") < job.index("upload-artifact")
    assert "secrets." not in job and "contents: read" in job


def test_every_published_file_is_in_the_signed_list(tmp_path, monkeypatch):
    assert "sign_release.py $files" in jobs()["publish"] and '"$GITHUB_REF_NAME" $files dist/SHA256SUMS dist/SHA256SUMS.sig' in jobs()["publish"]
    spec = importlib.util.spec_from_file_location("squigmatch_sign_release", ROOT / "packaging" / "sign_release.py")
    tool = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(tool)
    public = base64.b64encode(ed25519.public_key(KEY)).decode()
    monkeypatch.setattr(tool, "UPDATE_PUBLIC_KEY", public)
    monkeypatch.setenv("UPDATE_SIGNING_KEY", base64.b64encode(KEY).decode())
    files = [tmp_path / name for name in published()]
    for f in files:
        f.write_bytes(f.name.encode())
    assert tool.main([str(f) for f in files]) == 0
    sums, signature = (tmp_path / "SHA256SUMS").read_bytes(), (tmp_path / "SHA256SUMS.sig").read_text()
    for name in CURRENT | {PREVIEW}:
        assert updates.expected_sha256(sums, signature, name, public) == hashlib.sha256(name.encode()).hexdigest()
