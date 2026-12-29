"""About and the update check of the new desktop app (bridge.about_info / update_check). No test uses the network."""
import json
from unittest import mock

import pytest

from squigmatch import __version__, updates
from squigmatch_mobile import bridge

ASSET = "SquigMatch-Desktop-Setup.exe"
PAGE = "https://github.com/3nz0fred/squigmatch/releases/tag/"


def release(tag, *names, pre=False, draft=False, page=None):
    return {"tag_name": tag, "prerelease": pre, "draft": draft, "html_url": PAGE + tag if page is None else page,
            "assets": [{"name": n, "browser_download_url": f"{PAGE}{tag}/{n}"} for n in names]}


def check(releases, channel="stable", current="9.1.0"):
    """update_check against `releases`, with every other way to the network closed."""
    def refuse(*_a, **_k):
        raise AssertionError("nothing else may be fetched")
    with mock.patch.object(updates, "fetch_releases", return_value=releases), \
            mock.patch.object(updates, "download", refuse), mock.patch("requests.get", refuse), \
            mock.patch("squigmatch.__version__", current):
        return json.loads(bridge.update_check(channel, ASSET))


def test_about_names_the_version_licence_and_project():
    info = json.loads(bridge.about_info())
    assert info["version"] == __version__
    assert info["licence"] == "MIT"
    assert info["repo_url"] == "https://github.com/3nz0fred/squigmatch"
    assert info["notices"].startswith(info["repo_url"] + "/")


def test_a_newer_release_is_offered_with_its_page():
    got = check([release("v9.2.0", ASSET)])
    assert got == {"current": "9.1.0", "available": True, "failed": False, "version": "9.2.0", "page_url": PAGE + "v9.2.0",
                   "message": "SquigMatch 9.2.0 is available."}


@pytest.mark.parametrize("tag", ["v9.1.0", "v9.0.0"])
def test_the_same_or_an_older_release_is_not_offered(tag):
    got = check([release(tag, ASSET)])
    assert not got["available"] and got["version"] == "" and got["page_url"] == ""
    assert got["message"] == "SquigMatch 9.1.0 is the newest stable version."


def test_a_beta_is_offered_on_the_beta_channel_only():
    releases = [release("v9.2.0-beta.6", ASSET, pre=True), release("v9.1.0", ASSET)]
    assert not check(releases, "stable")["available"]
    got = check(releases, "beta", current="9.2.0-beta.5")
    assert got["available"] and got["version"] == "9.2.0-beta.6"
    assert check(releases, "beta", current="9.2.0-beta.6")["message"].endswith("is the newest beta version.")


def test_a_release_without_the_desktop_file_is_not_offered():
    got = check([release("v9.2.0", "SquigMatch.exe", "SquigMatch-Setup.exe", "SquigMatch.apk")])
    assert not got["available"] and got["page_url"] == ""
    assert got["message"] == "No newer version of this app has been published yet."


@pytest.mark.parametrize("page", [
    "", "http://github.com/3nz0fred/squigmatch/releases", "https://example.com/3nz0fred/squigmatch/",
    "https://github.com/someone/else", "https://github.com/3nz0fred/squigmatch-evil",
    "https://github.com/3nz0fred/squigmatch/../../someone/else", "https://github.com/3nz0fred/squigmatch/%2e%2e/x",
    "file:///C:/Windows/notepad.exe",
])
def test_only_the_projects_own_pages_are_handed_on(page):
    got = check([release("v9.2.0", ASSET, page=page)])
    assert got["available"] and got["page_url"] == updates.RELEASE_PAGE


def test_a_failed_check_is_said_and_does_not_raise():
    with mock.patch.object(updates, "fetch_releases", side_effect=OSError("offline")):
        got = json.loads(bridge.update_check("stable", ASSET))
    assert got == {"current": __version__, "available": False, "failed": True, "version": "", "page_url": "",
                   "message": "Couldn't check for updates: GitHub could not be reached."}


def test_an_unknown_channel_or_no_file_name_is_refused():
    with mock.patch.object(updates, "fetch_releases", side_effect=AssertionError("must not be asked")):
        with pytest.raises(ValueError):
            bridge.update_check("nightly", ASSET)
        with pytest.raises(ValueError):
            bridge.update_check("stable", "")
