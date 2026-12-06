"""Write FILE.sig for a device catalogue (run by .github/workflows/devices.yml before publishing).

    python packaging/sign_catalogue.py devices/catalogue.json        (schema 1)
    python packaging/sign_catalogue.py devices/catalogue-v2.json     (schema 2)

Either file works: the schema is read from the file itself and the matching rules are applied. The tool only ever
reads the key from the UPDATE_SIGNING_KEY environment variable; it never prints it and never makes one.

The signature is base64 of the Ed25519 signature over the exact bytes of FILE, made with the same key as
packaging/sign_release.py (UPDATE_SIGNING_KEY, base64, 32 bytes; a GitHub secret). The catalogue is validated
first: a file with an invalid entry, or one the app would ignore, is never signed.
"""
from __future__ import annotations

import base64
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from squigmatch import ed25519  # noqa: E402
from squigmatch.hwpeq import catalogue  # noqa: E402
from squigmatch.updates import UPDATE_PUBLIC_KEY  # noqa: E402


def main(argv: list[str]) -> int:
    if len(argv) != 1:
        print("usage: sign_catalogue.py FILE", file=sys.stderr)
        return 2
    path = Path(argv[0])
    raw = path.read_bytes()
    try:
        version, entries, skipped = catalogue.parse(raw, check_app=False, schema=catalogue.schema_of(raw))
    except catalogue.CatalogueError as e:
        print(f"Error: {e}", file=sys.stderr)
        return 1
    if skipped:
        print("Error: invalid entries, not signing:\n  " + "\n  ".join(skipped), file=sys.stderr)
        return 1
    key = os.environ.get("UPDATE_SIGNING_KEY", "").strip()
    if not key:
        print("Error: UPDATE_SIGNING_KEY is not set", file=sys.stderr)
        return 1
    seed = base64.b64decode(key, validate=True)
    if base64.b64encode(ed25519.public_key(seed)).decode() != UPDATE_PUBLIC_KEY:
        print("Error: UPDATE_SIGNING_KEY does not match UPDATE_PUBLIC_KEY in squigmatch/updates.py", file=sys.stderr)
        return 1
    sig = base64.b64encode(ed25519.sign(seed, raw)).decode()
    path.with_name(path.name + ".sig").write_text(sig + "\n", encoding="ascii")
    print(f"Signed {path.name}: schema {catalogue.schema_of(raw)}, version {version}, {len(entries)} devices")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
