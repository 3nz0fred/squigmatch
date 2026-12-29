"""Optional Windows idle memory probe for a portable Compose folder and JDK 17 jcmd."""
import argparse
from pathlib import Path
import subprocess
import tempfile
import time

import psutil
import profile_windows as profile


def probe(pair, seed, jcmd, output):
    output.mkdir(parents=True, exist_ok=False)
    folder = pair.resolve() / "Compose"
    with tempfile.TemporaryDirectory(prefix="squigmatch-test-") as tmp:
        home = Path(tmp)
        profile.prepare(seed, home)
        env = profile.environment(home)
        env["JAVA_TOOL_OPTIONS"] += " -XX:NativeMemoryTracking=summary"
        started = time.perf_counter()
        proc = subprocess.Popen([folder / "SquigMatch.exe"], cwd=folder, env=env)
        root = psutil.Process(proc.pid)
        tree = {root}
        try:
            for sec in (8, 25, 45):
                time.sleep(max(0, started + sec - time.perf_counter()))
                tree.update(root.children(recursive=True))
                active = [p for p in tree if p.is_running()]
                workers = [p for p in active if p.name().lower() == "squigmatch-sidecar.exe"]
                if len(workers) != 1:
                    raise RuntimeError("Expected one bundled worker")
                jvm = workers[0].parent()
                if jvm not in tree:
                    raise RuntimeError("Worker parent outside the test process tree")
                front = [p.memory_info() for p in active if p not in workers]
                print(sec, "frontend MiB WS/private, worker WS", *[round(x / 1048576, 2) for x in
                      (sum(m.rss for m in front), sum(m.private for m in front), workers[0].memory_info().rss)], flush=True)
                for command in (["GC.heap_info"], ["VM.native_memory", "summary", "scale=KB"]):
                    result = subprocess.run([jcmd, str(jvm.pid), *command], text=True,
                                            capture_output=True, timeout=10, check=True)
                    (output / f"{sec}-{command[0]}.txt").write_text(result.stdout, encoding="utf8")
            hwnd = profile.window({p.pid for p in tree}, False)
            if not hwnd or not profile.user.PostMessageW(hwnd, 0x10, 0, 0):
                raise RuntimeError("Close failed")
            if proc.wait(timeout=12) or psutil.wait_procs(list(tree), timeout=5)[1]:
                raise RuntimeError("Unclean exit")
        finally:
            if root.is_running():
                tree.update(root.children(recursive=True))
            for p in tree:
                if p.is_running():
                    p.kill()
            psutil.wait_procs(list(tree), timeout=5)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("pair", "seed", "jcmd", "output"):
        parser.add_argument(name, type=Path)
    probe(**vars(parser.parse_args()))
