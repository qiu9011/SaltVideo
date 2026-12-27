"""Mutation checks for historical packaging and title bar regressions."""
import unittest
from verify_packages import REQUIRED, source_icons, verify_icons, verify_libraries, verify_theme


class PackageProperties(unittest.TestCase):
    def test_each_referenced_icon_must_be_defined(self):
        icons = source_icons()
        verify_icons(icons, icons)
        for icon in icons:
            with self.subTest(icon=icon), self.assertRaises(ValueError):
                verify_icons(icons - {icon}, icons)
        with self.assertRaises(ValueError):
            verify_icons(icons, set())

    def test_every_required_library_must_survive(self):
        libs = sorted(f"lib/arm64-v8a/{name}" for name in REQUIRED)
        verify_libraries(libs)
        for i, lib in enumerate(libs):
            rest = libs[:i] + libs[i + 1:]
            for invalid in (rest, libs + [lib], rest + [lib.replace("arm64-v8a", "x86_64")]):
                with self.subTest(lib=lib), self.assertRaises(ValueError):
                    verify_libraries(invalid)

    def test_day_and_night_require_no_action_bar(self):
        for base in ("Theme.Material", "Theme.Material.Light"):
            theme = "@android:style/" + base
            verify_theme(theme + ".NoActionBar")
            for suffix in ("", ".DarkActionBar", ".NoActionBar.FullscreenX"):
                with self.subTest(theme=theme, suffix=suffix), self.assertRaises(ValueError):
                    verify_theme(theme + suffix)


if __name__ == "__main__":
    unittest.main()
