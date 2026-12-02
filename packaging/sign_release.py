"""Write SHA256SUMS and SHA256SUMS.sig for the release files (run by the release workflow before publishing).

    python packaging/sign_release.py dist/SquigMatch.exe dist/squigmatch-cli.exe ...

The Ed25519 private key comes from the UPDATE_SIGNING_KEY environment variable (base64, 32 bytes; a GitHub secret).
The two files are written next to the first file. The updaters only install a download whose hash is in a
SHA256SUMS signed by this key (squigmatch/updates.py: UPDATE_PUBLIC_KEY).
"""
from __future__ import annotations

import base64
import hashlib
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from squigmatch import ed25519  # noqa: E402
from squigmatch.updates import SIG_NAME, SUMS_NAME, UPDATE_PUBLIC_KEY  # noqa: E402


def main(argv: list[str]) -> int:
    files = [Path(a) for a in argv]
    if not files:
        print("usage: sign_release.py FILE...", file=sys.stderr)
        return 2
    key = os.environ.get("UPDATE_SIGNING_KEY", "").strip()
    if not key:
        print("Error: UPDATE_SIGNING_KEY is not set", file=sys.stderr)
        return 1
    seed = base64.b64decode(key, validate=True)
    if base64.b64encode(ed25519.public_key(seed)).decode() != UPDATE_PUBLIC_KEY:
        print("Error: UPDATE_SIGNING_KEY does not match UPDATE_PUBLIC_KEY in squigmatch/updates.py", file=sys.stderr)
        return 1
    lines = [f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}" for f in files]
    sums = ("\n".join(lines) + "\n").encode("utf-8")
    out = files[0].parent
    (out / SUMS_NAME).write_bytes(sums)
    (out / SIG_NAME).write_text(base64.b64encode(ed25519.sign(seed, sums)).decode() + "\n", encoding="ascii")
    print(sums.decode(), end="")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
