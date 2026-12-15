"""squigmatch/data/default_scheme.json: Android's resolved default colours (written by the Kotlin test
DefaultSchemeExportTest) and the loaders in squigmatch.ui.themes."""
import re
import unittest

from squigmatch.ui import themes

HEX = re.compile(r"^#[0-9A-F]{6}$")
CURVES = {"target", "source", "post", "eq", "error"}


class DefaultSchemeTest(unittest.TestCase):
    def test_roles_have_every_key(self):
        want = set(themes.generate_roles({"seed": "#415F91"}, True))
        for family in ("dark", "black", "light"):
            roles = themes.default_roles(family)
            self.assertEqual(set(roles), want, family)
            for k, v in roles.items():
                self.assertRegex(v, HEX, f"{family}.{k}")

    def test_black_is_black(self):
        self.assertEqual(themes.default_roles("black")["surface"], "#000000")

    def test_unknown_family_raises(self):
        with self.assertRaises(KeyError):
            themes.default_roles("sepia")

    def test_chart_has_five_curves(self):
        for light in (False, True):
            chart = themes.default_chart(light)
            self.assertEqual(set(chart), CURVES)
            for k, v in chart.items():
                self.assertRegex(v, HEX, k)
        self.assertNotEqual(themes.default_chart(True), themes.default_chart(False))

    def test_loaders_return_copies(self):
        themes.default_roles("dark")["primary"] = "#123456"
        self.assertNotEqual(themes.default_roles("dark")["primary"], "#123456")


if __name__ == "__main__":
    unittest.main()
