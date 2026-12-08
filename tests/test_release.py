import importlib.util
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RELEASE_PY = ROOT / "packaging" / "release.py"

SAMPLE = """# Changelog

Intro text.

## [Unreleased]

### Added
- A new thing — with a dash.

## [7.1.0] - 2026-11-08

### Fixed
- An old bug.

## [7.0.0] - 2026-11-07

First.

[Unreleased]: https://example.test/repo/compare/v7.1.0...HEAD
[7.1.0]: https://example.test/repo/releases/tag/v7.1.0
"""


def load_release():
    spec = importlib.util.spec_from_file_location("squigmatch_release_tool", RELEASE_PY)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


@unittest.skipUnless(RELEASE_PY.exists(), "release tooling is only present in a repository checkout")
class ReleaseToolTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rel = load_release()

    def test_repository_version_matches_changelog(self):
        """The hygiene check CI runs: __version__ must equal the newest release in CHANGELOG.md."""
        version = self.rel.check(ROOT)
        from squigmatch import __version__
        self.assertEqual(version, __version__)

    def test_sections_and_notes(self):
        rel = self.rel
        self.assertEqual([(n, d) for n, d, _ in rel.sections(SAMPLE)],
                         [("Unreleased", None), ("7.1.0", "2026-11-08"), ("7.0.0", "2026-11-07")])
        self.assertEqual(rel.latest_release(SAMPLE), "7.1.0")
        self.assertEqual(rel.notes_for(SAMPLE, "7.1.0"), "### Fixed\n- An old bug.")
        self.assertEqual(rel.notes_for(SAMPLE, "7.0.0"), "First.")  # link definitions are not part of the notes
        with self.assertRaises(rel.ReleaseError):
            rel.notes_for(SAMPLE, "9.9.9")

    def test_cut_moves_unreleased_and_updates_links(self):
        rel = self.rel
        out = rel.cut(SAMPLE, "7.2.0", "2026-12-01", repo_url="https://example.test/repo")
        self.assertEqual([(n, d) for n, d, _ in rel.sections(out)][:3],
                         [("Unreleased", None), ("7.2.0", "2026-12-01"), ("7.1.0", "2026-11-08")])
        self.assertEqual(rel.notes_for(out, "7.2.0"), "### Added\n- A new thing — with a dash.")
        self.assertEqual(rel.sections(out)[0][2], "")  # fresh, empty Unreleased
        self.assertIn("[Unreleased]: https://example.test/repo/compare/v7.2.0...HEAD\n"
                      "[7.2.0]: https://example.test/repo/releases/tag/v7.2.0\n"
                      "[7.1.0]: https://example.test/repo/releases/tag/v7.1.0", out)
        self.assertEqual(rel.latest_release(out), "7.2.0")

    def test_cut_refuses_bad_input(self):
        rel = self.rel
        empty = SAMPLE.replace("### Added\n- A new thing — with a dash.\n\n", "")
        for text, version in ((empty, "7.2.0"), (SAMPLE, "7.1.0"), (SAMPLE, "7.2"), (SAMPLE.replace("[Unreleased]", "[Next]"), "7.2.0")):
            with self.assertRaises(rel.ReleaseError):
                rel.cut(text, version, "2026-12-01")

    def test_pyproject_version_helpers(self):
        rel = self.rel
        text = '[tool.briefcase]\nversion = "7.1.0"\n\n[tool.other]\nversion = "1.0"\n'
        self.assertEqual(rel.read_pyproject_version(text), "7.1.0")
        self.assertEqual(rel.set_pyproject_version(text, "7.2.0"),
                         '[tool.briefcase]\nversion = "7.2.0"\n\n[tool.other]\nversion = "1.0"\n')

    def test_version_file_helpers(self):
        rel = self.rel
        text = '"""Doc."""\n__version__ = "7.1.0"\n'
        self.assertEqual(rel.read_version(text), "7.1.0")
        self.assertEqual(rel.set_version(text, "7.2.0"), '"""Doc."""\n__version__ = "7.2.0"\n')
        self.assertLess(rel.parse_version("7.9.0"), rel.parse_version("7.10.0"))  # numeric, not alphabetical
        with self.assertRaises(rel.ReleaseError):
            rel.read_version("version = 1")

    def test_beta_versions_parse_and_order(self):
        rel = self.rel
        pv = rel.parse_version
        self.assertLess(pv("8.2.0-beta.1"), pv("8.2.0-beta.2"))
        self.assertLess(pv("8.2.0-beta.2"), pv("8.2.0"))  # a beta sorts before its stable release
        self.assertLess(pv("8.1.0"), pv("8.2.0-beta.1"))
        self.assertLess(pv("8.2.0-beta.3"), pv("8.2.0-beta.10"))  # N compares as a number
        self.assertLess(pv("8.2.0"), pv("8.2.1"))
        self.assertEqual(pv(" 8.2.0-beta.1 "), pv("8.2.0-beta.1"))
        self.assertTrue(rel.is_beta("8.2.0-beta.1"))
        self.assertFalse(rel.is_beta("8.2.0"))
        for bad in ("8.2.0-beta", "8.2.0-beta.0", "8.2.0-beta.01", "8.2.0-rc.1", "8.2", "8.2.0-beta.1-x"):
            with self.assertRaises(rel.ReleaseError, msg=bad):
                rel.parse_version(bad)
        with self.assertRaises(rel.ReleaseError):
            rel.is_beta("8.2.0-rc.1")

    def test_beta_sections_in_changelog(self):
        rel = self.rel
        out = rel.cut(SAMPLE, "7.2.0-beta.1", "2026-12-01", repo_url="https://example.test/repo")
        self.assertEqual(rel.latest_release(out), "7.2.0-beta.1")
        self.assertIn("[7.2.0-beta.1]: https://example.test/repo/releases/tag/v7.2.0-beta.1", out)
        self.assertEqual(rel.notes_for(out, "7.2.0-beta.1"), "### Added\n- A new thing — with a dash.")


@unittest.skipUnless(RELEASE_PY.exists() and shutil.which("git"), "needs the release tooling and git")
class CutReleaseInTemporaryRepoTests(unittest.TestCase):
    def setUp(self):
        self.rel = load_release()
        self.tmp = Path(tempfile.mkdtemp(prefix="squigmatch-release-"))
        (self.tmp / "squigmatch").mkdir()
        (self.tmp / "squigmatch" / "__init__.py").write_text('__version__ = "7.1.0"\n', encoding="utf-8")
        (self.tmp / "CHANGELOG.md").write_text(SAMPLE, encoding="utf-8", newline="\n")
        (self.tmp / "pyproject.toml").write_text('[tool.briefcase]\nversion = "7.1.0"\n', encoding="utf-8", newline="\n")
        for args in (["init", "-q", "-b", "main"], ["config", "user.name", "Test"], ["config", "user.email", "test@example.test"],
                     ["config", "commit.gpgsign", "false"], ["config", "tag.gpgsign", "false"],
                     ["add", "."], ["commit", "-q", "-m", "start"]):
            self.git(*args)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def git(self, *args):
        r = subprocess.run(["git", *args], cwd=self.tmp, capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def cut(self, version, **kw):
        return self.rel.cut_release(version, root=self.tmp, skip_tests=True, today="2026-12-01", say=lambda _m: None, **kw)

    def test_cut_commits_and_tags(self):
        self.assertEqual(self.cut("7.2.0"), "v7.2.0")
        self.assertEqual(self.git("status", "--porcelain"), "")
        self.assertEqual(self.git("log", "-1", "--format=%s"), "Release 7.2.0")
        self.assertEqual(self.git("describe", "--tags", "--exact-match"), "v7.2.0")
        self.assertEqual(self.rel.check(self.tmp, tag="v7.2.0"), "7.2.0")
        self.assertIn('version = "7.2.0"', (self.tmp / "pyproject.toml").read_text(encoding="utf-8"))
        self.assertNotIn(b"\r\n", (self.tmp / "CHANGELOG.md").read_bytes())
        with self.assertRaises(self.rel.ReleaseError):
            self.rel.check(self.tmp, tag="v7.3.0")
        (self.tmp / "pyproject.toml").write_text('[tool.briefcase]\nversion = "7.0.0"\n', encoding="utf-8")
        with self.assertRaisesRegex(self.rel.ReleaseError, "Android app"):
            self.rel.check(self.tmp)

    def test_dry_run_changes_nothing(self):
        head = self.git("rev-parse", "HEAD")
        self.cut("7.2.0", dry_run=True)
        self.assertEqual(self.git("rev-parse", "HEAD"), head)
        self.assertEqual(self.git("tag", "--list"), "")
        self.assertEqual(self.git("status", "--porcelain"), "")

    def test_refuses_dirty_tree_old_version_and_wrong_branch(self):
        with self.assertRaises(self.rel.ReleaseError):
            self.cut("7.1.0")  # not newer
        (self.tmp / "notes.txt").write_text("uncommitted", encoding="utf-8")
        with self.assertRaises(self.rel.ReleaseError):
            self.cut("7.2.0")
        (self.tmp / "notes.txt").unlink()
        self.git("checkout", "-q", "-b", "feature")
        with self.assertRaises(self.rel.ReleaseError):
            self.cut("7.2.0")
        with self.assertRaises(self.rel.ReleaseError):
            self.cut("7.2.0-beta.1")
        self.assertEqual(self.git("tag", "--list"), "")

    def test_main_refuses_betas(self):
        with self.assertRaisesRegex(self.rel.ReleaseError, "beta versions are cut from 'beta'"):
            self.cut("7.2.0-beta.1")
        self.assertEqual(self.git("tag", "--list"), "")
        self.assertEqual(self.git("status", "--porcelain"), "")

    def test_beta_branch_cuts_betas_and_refuses_stable(self):
        self.git("checkout", "-q", "-b", "beta")
        with self.assertRaisesRegex(self.rel.ReleaseError, "stable releases are cut from main"):
            self.cut("7.2.0")
        self.assertEqual(self.cut("7.2.0-beta.1"), "v7.2.0-beta.1")
        self.assertEqual(self.git("describe", "--tags", "--exact-match"), "v7.2.0-beta.1")
        self.assertEqual(self.git("log", "-1", "--format=%s"), "Release 7.2.0-beta.1")
        self.assertEqual(self.rel.check(self.tmp, tag="v7.2.0-beta.1"), "7.2.0-beta.1")
        with self.assertRaises(self.rel.ReleaseError):
            self.cut("7.2.0-beta.1")  # not newer than the last release
        changelog = self.tmp / "CHANGELOG.md"
        changelog.write_text(changelog.read_text(encoding="utf-8").replace(
            "## [Unreleased]\n", "## [Unreleased]\n\n### Fixed\n- Another thing.\n", 1), encoding="utf-8", newline="\n")
        self.git("commit", "-q", "-am", "more changes")
        self.assertEqual(self.cut("7.2.0-beta.2"), "v7.2.0-beta.2")
        with self.assertRaises(self.rel.ReleaseError):
            self.cut("7.2.0")  # still a stable version on beta

    def test_push_uses_the_current_branch(self):
        remote = self.tmp.parent / (self.tmp.name + "-remote.git")
        self.addCleanup(shutil.rmtree, remote, True)
        subprocess.run(["git", "init", "-q", "--bare", str(remote)], check=True)
        self.git("remote", "add", "origin", str(remote))
        self.git("checkout", "-q", "-b", "beta")
        self.cut("7.2.0-beta.1", push=True)
        refs = subprocess.run(["git", "ls-remote", "origin"], cwd=self.tmp, capture_output=True, text=True).stdout
        self.assertIn("refs/heads/beta", refs)
        self.assertIn("refs/tags/v7.2.0-beta.1", refs)
        self.assertNotIn("refs/heads/main", refs)  # nothing went to main

    def test_not_pushing_prints_the_push_command_for_the_current_branch(self):
        self.git("checkout", "-q", "-b", "beta")
        messages = []
        self.rel.cut_release("7.2.0-beta.1", root=self.tmp, skip_tests=True, today="2026-12-01", say=messages.append)
        self.assertEqual(messages[-1], "To publish it, run:  git push --atomic origin beta v7.2.0-beta.1")


if __name__ == "__main__":
    unittest.main()
