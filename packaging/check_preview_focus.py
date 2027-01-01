"""Exercise a disposable copy of the Windows preview with process-local AWT events."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
from contextlib import contextmanager

import profile_windows


@contextmanager
def workspace():
    root = Path(tempfile.mkdtemp(prefix="preview-focus-"))
    try:
        yield root
    finally:
        # The engine can briefly retain its executable after the window closes.
        for attempt in range(151):
            try:
                shutil.rmtree(root)
                break
            except PermissionError:
                if attempt == 150:
                    raise
                time.sleep(0.1)


def check(image):
    with workspace() as root:
        tmp = str(root)
        copy = root / "image"
        # A packaged launcher can be read-only. Leave the disposable files writable.
        shutil.copytree(image, copy, copy_function=shutil.copyfile)
        app = copy / "app"
        home = root / "home"
        home.mkdir()
        profile_windows.synthetic(root)
        profile_windows.prepare(root, home)
        env = profile_windows.environment(home)
        env.update(APPDATA=tmp, LOCALAPPDATA=tmp, USERPROFILE=tmp)
        env["JAVA_TOOL_OPTIONS"] += f' "-Duser.home={root}"'
        javac = Path(os.environ["JAVA_HOME"]) / "bin/javac.exe"
        source = Path(__file__).with_name("CheckPreview.java")
        subprocess.run([javac, "-proc:none", "-cp", str(app / "*"), "-d", app, source], check=True)
        cfg = app / "SquigMatch.cfg"
        text = cfg.read_text(encoding="utf-8")
        main = "app.mainclass=app.squigmatch.desktop.MainKt"
        if text.count(main) != 1:
            raise ValueError("Unexpected preview main class")
        cfg.write_text(text.replace(main, "app.mainclass=CheckPreview\napp.classpath=$APPDIR"), encoding="utf-8")
        result = subprocess.run([copy / "SquigMatch.exe"], env=env, cwd=root, timeout=95)
        error = root / "error.txt"
        if error.exists():
            raise RuntimeError(error.read_text(errors="replace"))
        result.check_returncode()
        if not (root / "passed.txt").is_file():
            raise RuntimeError("Preview exited before keyboard checks completed")
    print("Windows provider, Tab focus, search, Escape, Ctrl+2 and Ctrl+1 passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", type=Path)
    check(parser.parse_args().image.resolve())
