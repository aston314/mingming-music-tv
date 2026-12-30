"""Launcher-resource regression checks, without building an APK."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "android/app/src/main"
RES = ROOT / "res"
A = "{http://schemas.android.com/apk/res/android}"

class LauncherAssetsTests(unittest.TestCase):
    def test_manifest_uses_mask_owned_icon_on_all_sdk_levels(self):
        app = ET.parse(ROOT / "AndroidManifest.xml").getroot().find("application")
        self.assertEqual(app.get(A + "icon"), "@mipmap/ic_launcher")
        self.assertEqual(app.get(A + "roundIcon"), "@mipmap/ic_launcher")
        self.assertEqual(app.get(A + "banner"), "@drawable/tv_banner")
        adaptive = ET.parse(RES / "mipmap-anydpi-v26/ic_launcher.xml").getroot()
        self.assertEqual(adaptive.tag, "adaptive-icon")
        self.assertEqual(adaptive.find("background").get(A + "drawable"), "@color/launcher_accent")
        self.assertEqual(adaptive.find("foreground").get(A + "drawable"), "@drawable/launcher_foreground")

    def test_launcher_preserves_brand_without_old_dark_ring(self):
        original = ET.parse(RES / "drawable/ic_launcher.xml").getroot()
        legacy = ET.parse(RES / "mipmap-anydpi/ic_launcher.xml").getroot()
        foreground = ET.parse(RES / "drawable/launcher_foreground.xml").getroot()
        accent = ET.parse(RES / "values/launcher_colors.xml").getroot().find("color")
        self.assertEqual(accent.text, "#C7F38D")
        self.assertEqual(legacy.find("path").get(A + "fillColor"), accent.text)
        self.assertEqual(len(legacy.findall("path")), 1)
        self.assertEqual(len(foreground.findall(".//path")), 1)
        self.assertTrue(legacy.find("path").get(A + "pathData").startswith("M12,0H36"))
        note = original.findall("path")[-1].attrib
        self.assertEqual(legacy.find("group/path").attrib, note)
        self.assertEqual(foreground.find("group/path").attrib, note)

    def test_adaptive_mark_stays_inside_safe_mask(self):
        foreground = ET.parse(RES / "drawable/launcher_foreground.xml").getroot()
        self.assertEqual(foreground.get(A + "viewportWidth"), "108")
        self.assertEqual(foreground.get(A + "viewportHeight"), "108")
        group = foreground.find("group")
        sx, sy = (float(group.get(A + "scale" + axis)) for axis in ("X", "Y"))
        tx, ty = (float(group.get(A + "translate" + axis)) for axis in ("X", "Y"))
        # Conservative original note bounds; all corners fit the central 66px safe circle.
        for x in (13, 40):
            for y in (7, 38):
                self.assertLessEqual((sx*x + tx - 54)**2 + (sy*y + ty - 54)**2, 33**2)

if __name__ == "__main__":
    unittest.main()
