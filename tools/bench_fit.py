"""Time and profile one 10-band PEQ fit on a fixed synthetic curve (no network, deterministic).

    py -3.10 tools/bench_fit.py            # wall time of 3 fits + the top functions by own time
Used as the baseline for any speed-up of the fit (numpy batching, Rust): docs/plans/rust-feasibility.md."""
import cProfile
import pstats
import sys
import time
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from squigmatch import optimizer  # noqa: E402


def main() -> None:
    f = np.geomspace(20, 20000, 500)
    src = 3 * np.sin(np.log10(f) * 4) + np.random.default_rng(1).normal(0, 0.3, f.size)
    tgt = np.zeros_like(f)
    cfg = optimizer.OptimizerConfig(n_bands=10)
    times = []
    for _ in range(3):
        t = time.perf_counter()
        optimizer.fit(src, tgt, cfg)
        times.append(time.perf_counter() - t)
    print("fit seconds:", ", ".join(f"{t:.2f}" for t in times), f"(min {min(times):.2f})")
    pr = cProfile.Profile()
    pr.enable()
    optimizer.fit(src, tgt, cfg)
    pr.disable()
    pstats.Stats(pr).sort_stats("tottime").print_stats(8)


if __name__ == "__main__":
    main()
