import re
import unittest

from macluma_release_notes import SOURCE, automatic_notes


class ReleaseNotesTest(unittest.TestCase):
    def test_manual_gallery_and_automatic_downloads(self):
        manual = SOURCE.read_text(encoding="utf-8")
        automatic = automatic_notes(manual)
        images = re.findall(r"!\[.+?\]\(([^)]+\.png)\)", manual)
        self.assertEqual(12, len(images))
        self.assertEqual(len(images), len(set(images)))
        for image in images:
            self.assertIn(f"]({image})]({image})", manual)
        self.assertNotIn(".png", automatic)
        self.assertNotIn("gallery:", automatic)
        self.assertNotIn("### In game", automatic)
        downloads = r"/releases/download/[^/\s)]+/([^/\s)]+\.jar)"
        jars = re.findall(downloads, manual)
        self.assertEqual(3, len(set(jars)))
        self.assertEqual(jars, re.findall(downloads, automatic))
        for section in ("Choose one download", "What’s included", "Performance on my Mac", "Known limits", "Bug reports", "pull requests",
                        "Metallum by Kokodio", "Mojang"):
            self.assertIn(section, automatic)
        self.assertIn("LabPBR", automatic)
        self.assertIn("Distant Horizons", automatic)
        self.assertIn("Iris is incompatible", automatic)
        self.assertEqual(automatic, automatic_notes(automatic))

    def test_rejects_unbalanced_sections_and_unattached_images(self):
        for invalid in ("<!-- gallery:start -->", "<!-- gallery:end -->",
                        "<!-- gallery:start -->\n<!-- gallery:start -->\n<!-- gallery:end -->",
                        "![image](x.png)", "[screenshot](/releases/download/next/scene.PNG)"):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                automatic_notes("Release\n" + invalid + "\nFooter")


if __name__ == "__main__":
    unittest.main()
