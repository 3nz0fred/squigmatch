"""Signed releases: Ed25519 (RFC 8032 vector), SHA256SUMS checking, refusing unsigned or tampered downloads."""
import base64
import hashlib
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from squigmatch import ed25519, updates

RFC_SECRET = bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
RFC_PUBLIC = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
RFC_SIG = ("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd"
           "25bf5f0595bbe24655141438e7a100b")
SEED = bytes(range(32))
PUB_B64 = base64.b64encode(ed25519.public_key(SEED)).decode()


def _signed(sums: bytes, seed=SEED) -> str:
    return base64.b64encode(ed25519.sign(seed, sums)).decode()


class Ed25519Tests(unittest.TestCase):
    def test_rfc8032_vector(self):
        self.assertEqual(ed25519.public_key(RFC_SECRET).hex(), RFC_PUBLIC)
        sig = ed25519.sign(RFC_SECRET, b"")
        self.assertEqual(sig.hex(), RFC_SIG)
        self.assertTrue(ed25519.verify(bytes.fromhex(RFC_PUBLIC), b"", sig))

    def test_rejects_changes_and_garbage(self):
        sig = ed25519.sign(SEED, b"hello")
        pub = ed25519.public_key(SEED)
        self.assertFalse(ed25519.verify(pub, b"hellO", sig))
        self.assertFalse(ed25519.verify(pub, b"hello", sig[:-1] + bytes([sig[-1] ^ 1])))
        self.assertFalse(ed25519.verify(pub, b"hello", b"x" * 10))
        self.assertFalse(ed25519.verify(b"\xff" * 32, b"hello", sig))


class SumsTests(unittest.TestCase):
    SUMS = (f"{'a' * 64}  SquigMatch.exe\n{'b' * 64} *SquigMatch.apk\nnot a line\n").encode()

    def test_good_signature_gives_hashes(self):
        got = updates.verified_sums(self.SUMS, _signed(self.SUMS), PUB_B64)
        self.assertEqual(got, {"SquigMatch.exe": "a" * 64, "SquigMatch.apk": "b" * 64})

    def test_tampered_list_or_wrong_key_refused(self):
        sig = _signed(self.SUMS)
        with self.assertRaises(updates.UpdateVerificationError):
            updates.verified_sums(self.SUMS.replace(b"a", b"c"), sig, PUB_B64)
        with self.assertRaises(updates.UpdateVerificationError):
            updates.verified_sums(self.SUMS, _signed(self.SUMS, bytes(32)), PUB_B64)
        with self.assertRaises(updates.UpdateVerificationError):
            updates.verified_sums(self.SUMS, "not base64!", PUB_B64)

    def test_expected_sha256_names_the_file_or_refuses(self):
        sig = _signed(self.SUMS)
        self.assertEqual(updates.expected_sha256(self.SUMS, sig, "SquigMatch.apk", PUB_B64), "b" * 64)
        with self.assertRaises(updates.UpdateVerificationError):
            updates.expected_sha256(self.SUMS, sig, "Other.apk", PUB_B64)
        with self.assertRaises(updates.UpdateVerificationError):
            updates.expected_sha256(self.SUMS + b"\n", sig, "SquigMatch.apk", PUB_B64)

    def test_shipped_public_key_is_well_formed(self):
        self.assertEqual(len(base64.b64decode(updates.UPDATE_PUBLIC_KEY)), 32)


def _release(names):
    return {"assets": [{"name": n, "browser_download_url": f"https://x.invalid/{n}"} for n in names]}


class DownloadVerifiedTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.payload = b"new exe bytes"

    def _run(self, release, sums_hash=None, payload=None):
        sums = f"{sums_hash or hashlib.sha256(self.payload).hexdigest()}  SquigMatch.exe\n".encode()
        fetched = {"https://x.invalid/SHA256SUMS": sums, "https://x.invalid/SHA256SUMS.sig": _signed(sums).encode()}

        def fake_download(url, dest, progress=None, should_stop=None):
            Path(dest).write_bytes(payload if payload is not None else self.payload)
            return Path(dest)
        with mock.patch.object(updates, "UPDATE_PUBLIC_KEY", PUB_B64), \
                mock.patch.object(updates, "_fetch_bytes", side_effect=lambda u, **_: fetched[u]), \
                mock.patch.object(updates, "download", side_effect=fake_download):
            return updates.download_verified(release, "SquigMatch.exe", self.dir / "SquigMatch.exe.new")

    def test_matching_download_is_kept(self):
        path = self._run(_release(["SquigMatch.exe", "SHA256SUMS", "SHA256SUMS.sig"]))
        self.assertEqual(path.read_bytes(), self.payload)

    def test_hash_mismatch_is_deleted(self):
        with self.assertRaises(updates.UpdateVerificationError):
            self._run(_release(["SquigMatch.exe", "SHA256SUMS", "SHA256SUMS.sig"]), payload=b"tampered")
        self.assertFalse((self.dir / "SquigMatch.exe.new").exists())

    def test_unsigned_release_refused(self):
        with self.assertRaises(updates.UpdateVerificationError):
            self._run(_release(["SquigMatch.exe"]))


class BatchQuotingTests(unittest.TestCase):
    def test_percent_is_doubled(self):
        self.assertEqual(updates._cmd_quote(r"C:\Users\a%PATH%b\x.exe"), r'"C:\Users\a%%PATH%%b\x.exe"')


if __name__ == "__main__":
    unittest.main()
