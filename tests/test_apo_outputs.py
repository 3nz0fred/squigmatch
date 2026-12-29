"""Equalizer APO per-output profiles: the config.txt block, assignments file, registry parsing, choice logic."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from squigmatch import apo_outputs, export
from tests.two_procs import run_two

A, B, C, D = "{aaaa}", "{bbbb}", "{cccc}", "{dddd}"
USER = "Preamp: -3 dB\nInclude: mine.txt\n"


class FakeReg(apo_outputs.RegistryReader):
    def __init__(self, tree):
        self.tree = tree  # {path: {"values": {...}}}

    def subkeys(self, path):
        pre = path + "\\"
        return sorted({p[len(pre):].split("\\")[0] for p in self.tree if p.startswith(pre)})

    def values(self, path):
        return dict(self.tree.get(path, {}))


def endpoint(tree, guid, name, dev, state, fx=None):
    base = f"{apo_outputs.RENDER_KEY}\\{guid}"
    tree[base] = {"DeviceState": state}
    tree[base + "\\Properties"] = {apo_outputs.FRIENDLY_NAME: name, apo_outputs.INTERFACE_NAME: dev}
    if fx is not None:
        tree[base + "\\FxProperties"] = {"{x},1": fx}


class BlockTests(unittest.TestCase):
    def test_no_assignments_is_the_old_form(self):
        self.assertEqual(export.apo_set_assignments(USER, "P.txt", {}, [A, B]),
                         export.apo_set_active_include(USER, "P.txt"))
        self.assertEqual(export.apo_set_assignments(USER, None, {}, [A]), USER)

    def test_per_output_and_default(self):
        out = export.apo_set_assignments(USER, "def.txt", {A: "hp.txt", B: "sp.txt"}, [A, B, C, D])
        self.assertEqual(out, f"{USER}\n{export.APO_MARKER_MULTI}\nDevice: all\nDevice: {A}\nInclude: hp.txt\n"
                              f"Device: {B}\nInclude: sp.txt\nDevice: {C}; {D}\nInclude: def.txt\nDevice: all\n"
                              f"{export.APO_END_MARKER}\n")
        self.assertTrue(export.apo_has_managed_include(out))

    def test_per_output_only_and_everything_assigned(self):
        out = export.apo_set_assignments(USER, None, {A: "hp.txt"}, [A, B])
        self.assertNotIn("def", out)
        self.assertEqual(out.count("Include:"), 2)  # the user's own + hp
        full = export.apo_set_assignments(USER, "def.txt", {A: "hp.txt", B: "sp.txt"}, [A, B])
        self.assertNotIn("Include: def.txt", full)     # only remembered, for when an output is freed
        self.assertEqual(export.apo_read_block(full)["default"], "def.txt")

    def test_channel_reset_and_idempotent(self):
        user = "Channel: L\nPreamp: -1 dB"
        out = export.apo_set_assignments(user, "d.txt", {A: "a.txt"}, [A, B])
        self.assertIn("Device: all\nChannel: all\nDevice: {aaaa}", out)
        self.assertEqual(export.apo_set_assignments(out, "d.txt", {A: "a.txt"}, [A, B]), out)

    def test_round_trip_removal(self):
        multi = export.apo_set_assignments(USER, "d.txt", {A: "a.txt"}, [A, B])
        self.assertEqual(export.apo_set_assignments(multi, None, {}, [A, B]), USER)
        simple = export.apo_set_active_include(USER, "x.txt")
        self.assertEqual(export.apo_set_assignments(simple, None, {}, []), USER)
        # old block -> new block and back to old
        both = export.apo_set_assignments(simple, "d.txt", {A: "a.txt"}, [A, B])
        self.assertEqual(both.count(export.APO_MAIN_CONFIG), 0)
        self.assertNotIn("x.txt", both)
        back = export.apo_set_assignments(both, "x.txt", {}, [A, B])
        self.assertEqual(back, simple)
        legacy = USER + "Include: squigmatch.txt\n"
        self.assertEqual(export.apo_set_assignments(legacy, "d.txt", {A: "a.txt"}, [A, B]).count("squigmatch.txt"), 0)

    def test_managed_default(self):
        self.assertEqual(export.apo_managed_default(export.apo_set_active_include(USER, "x.txt")), "x.txt")
        self.assertEqual(export.apo_managed_default(USER + "\nInclude: squigmatch.txt\n"), "squigmatch.txt")
        self.assertIsNone(export.apo_managed_default(export.apo_set_assignments(USER, "d", {A: "a"}, [A])))
        self.assertIsNone(export.apo_managed_default(USER))

    def test_bytes_encoding_bom_endings(self):
        raw = b"Preamp: -3 dB\r\nInclude: mine.txt\r\n"
        for bom, enc in ((b"", "utf-8"), (b"\xef\xbb\xbf", "utf-8"), (b"\xff\xfe", "utf-16-le")):
            data = bom + raw.decode().encode(enc)
            out = export.apo_updated_config_assignments(data, "d.txt", {A: "a.txt"}, [A, B])
            self.assertTrue(out.startswith(bom))
            text = out[len(bom):].decode(enc)
            self.assertTrue(text.startswith(raw.decode()))
            self.assertNotIn("\n", text.replace("\r\n", ""))
            again = export.apo_updated_config_assignments(out, "d.txt", {A: "a.txt"}, [A, B])
            self.assertEqual(again, out)
        with self.assertRaises(UnicodeEncodeError):
            export.apo_updated_config_assignments(b"Preamp: \xe9\r\n", "\u0394.txt", {A: "\u0394.txt"}, [A])


class SharedAssignmentFileTests(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dir = Path(d.name)
        self.path = self.dir / "apo-outputs.json"
        self.data = apo_outputs.apply_choice({"default": None, "outputs": {}}, A, "a.txt", "Headphones (KA15)")

    def test_two_processes_both_keep_their_assignments(self):
        run_two(self.dir, """
from squigmatch import apo_outputs, apo_push
for i in range(10):
    with apo_push.apo_lock():
        data = apo_outputs.load_assignments()
        assert apo_outputs.save_assignments(apo_outputs.apply_choice(data, f"{{{tag}-{i}}}", "a.txt", "x"))
""")
        self.assertEqual(len(apo_outputs.load_assignments(self.path)["outputs"]), 20)

    def test_a_leftover_temporary_file_does_not_stop_a_save(self):
        (self.dir / "apo-outputs.json.tmp").mkdir()      # the one fixed name every app used to write to
        self.assertTrue(apo_outputs.save_assignments(self.data, self.path))

    def test_an_unreadable_file_is_not_saved_over(self):
        self.assertTrue(apo_outputs.save_assignments(self.data, self.path))
        before = self.path.read_bytes()
        refused = PermissionError(13, "Access is denied")
        with mock.patch.object(Path, "read_bytes", side_effect=refused), \
                mock.patch.object(Path, "read_text", side_effect=refused):
            self.assertFalse(apo_outputs.save_assignments({"default": "d.txt", "outputs": {}}, self.path))
        self.assertEqual(self.path.read_bytes(), before)

    def test_a_damaged_file_is_moved_aside_and_kept(self):
        self.path.write_bytes(b"{not json")
        self.assertTrue(apo_outputs.save_assignments(self.data, self.path))
        self.assertEqual((self.dir / "apo-outputs.json.bak").read_bytes(), b"{not json")

    def test_a_save_after_a_failed_load_keeps_the_names_of_outputs(self):
        self.assertTrue(apo_outputs.save_assignments(self.data, self.path))
        unnamed = apo_outputs.apply_choice({"default": None, "outputs": {}}, A, "a.txt")
        self.assertTrue(apo_outputs.save_assignments(unnamed, self.path))
        self.assertEqual(apo_outputs.load_assignments(self.path)["outputs"][A]["label"], "Headphones (KA15)")


class AssignmentFileTests(unittest.TestCase):
    def test_roundtrip_atomic_and_corrupt(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "sub" / "apo-outputs.json"
            self.assertEqual(apo_outputs.load_assignments(p), {"default": None, "outputs": {}})
            data = apo_outputs.apply_choice({"default": None, "outputs": {}}, A, "a.txt", "Headphones (KA15)")
            data = apo_outputs.apply_choice(data, None, "d.txt")
            self.assertTrue(apo_outputs.save_assignments(data, p))
            self.assertFalse(list(p.parent.glob("*.tmp")))
            self.assertEqual(apo_outputs.load_assignments(p), data)
            self.assertEqual(apo_outputs.per_output_files(data), {A: "a.txt"})
            p.write_text("{not json", encoding="utf-8")
            self.assertEqual(apo_outputs.load_assignments(p), {"default": None, "outputs": {}})
            p.write_text(json.dumps({"default": 5, "outputs": {A: {"file": ""}, B: 3}}), encoding="utf-8")
            self.assertEqual(apo_outputs.load_assignments(p), {"default": None, "outputs": {}})

    def test_choice_and_removal_do_not_mutate(self):
        base = {"default": "d.txt", "outputs": {A: {"file": "a.txt", "label": "A"}}}
        new = apo_outputs.apply_choice(base, B, "b.txt")
        self.assertEqual(base["outputs"].keys(), {A})
        self.assertEqual(new["outputs"][B], {"file": "b.txt", "label": B})
        self.assertEqual(apo_outputs.remove_assignment(new, A)["outputs"].keys(), {B})
        self.assertIsNone(apo_outputs.remove_assignment(new, None)["default"])


class OutputListTests(unittest.TestCase):
    APO = "{eacd2258-fcac-4ff4-b36d-419e924a6d79}"
    OTHER = "{11111111-2222-3333-4444-555555555555}"

    def test_parse(self):
        tree = {}
        cl = apo_outputs.CLSID_KEY
        tree[f"{cl}\\{self.APO}"] = {"": "Equalizer APO"}
        tree[f"{cl}\\{self.OTHER}"] = {"": "Something else"}
        endpoint(tree, "{g1}", "Speakers", "Realtek", 4, fx=self.APO)
        endpoint(tree, "{g2}", "Headphones", "FIIO KA15", 1, fx=self.APO.upper())
        endpoint(tree, "{g3}", "Monitor", "HDMI", 0x10000001, fx=[self.OTHER])  # flag bits + REG_MULTI_SZ
        outs = apo_outputs.parse_outputs(FakeReg(tree))
        self.assertEqual([o.guid for o in outs], ["{g2}", "{g3}", "{g1}"])  # active first
        self.assertEqual(outs[0].label, "Headphones (FIIO KA15)")
        self.assertEqual([o.apo_installed for o in outs], [True, False, True])
        self.assertEqual([o.active for o in outs], [True, True, False])

    def test_pickable_hides_remembered_outputs_unless_assigned(self):
        outs = [apo_outputs.Output("{g1}", "Headphones", "KA15", 1, True),
                apo_outputs.Output("{g2}", "Old monitor", "HDMI", 4, False),
                apo_outputs.Output("{G3}", "Speakers", "BTR17", 4, True)]
        a = {"default": None, "outputs": {"{g3}": {"file": "x.txt", "label": "Speakers"}}}
        self.assertEqual([o.guid for o in apo_outputs.pickable(outs, a)], ["{g1}", "{G3}"])

    def test_unknown_when_no_apo_clsid_and_never_raises(self):
        tree = {}
        endpoint(tree, "{g1}", "Speakers", "Realtek", 1)
        self.assertIsNone(apo_outputs.parse_outputs(FakeReg(tree))[0].apo_installed)

        class Boom(apo_outputs.RegistryReader):
            def subkeys(self, path):
                raise RuntimeError

        self.assertEqual(apo_outputs.list_outputs(Boom()), [])


class ChoiceTests(unittest.TestCase):
    def test_choices(self):
        from squigmatch.ui.workspace import output_choices
        outs = [apo_outputs.Output("{g1}", "Headphones", "KA15", 1, False), apo_outputs.Output("{g2}", "Speakers", "", 4, True)]
        rows = output_choices(outs, {"default": None, "outputs": {}})
        self.assertEqual(rows[0][:2], ("All outputs", ""))
        self.assertIn("Configurator", rows[1][0])
        self.assertEqual(len(rows), 2)  # the unplugged output without a profile of its own is not offered
        assigned = {"default": None, "outputs": {"{g2}": {"file": "s.txt", "label": "Speakers"}}}
        rows = output_choices(outs, assigned)
        self.assertEqual(rows[0][0], "All other outputs")
        self.assertTrue(rows[2][0].endswith("(not connected)") and not rows[2][2])

    def test_current_assignments_follow_config(self):
        from unittest import mock
        from squigmatch.ui import workspace
        saved = {"default": "d.txt", "outputs": {A: {"file": "a.txt", "label": "A"}}}
        with mock.patch.object(apo_outputs, "load_assignments", return_value=saved):
            managed = export.apo_set_assignments(USER, "d.txt", {A: "a.txt"}, [A, B])
            self.assertEqual(workspace.current_assignments(managed.encode())[0], saved)
            # the block was deleted by hand: nothing SquigMatch remembered applies any more
            self.assertEqual(workspace.current_assignments(USER.encode())[0], {"default": None, "outputs": {}})
        with mock.patch.object(apo_outputs, "load_assignments", return_value={"default": None, "outputs": {}}):
            old = export.apo_set_active_include(USER, "x.txt")
            self.assertEqual(workspace.current_assignments(old.encode())[0]["default"], "x.txt")


if __name__ == "__main__":
    unittest.main()
