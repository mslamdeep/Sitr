"""Exercise all installed locales, including direction, switching and persistence."""
import ast
import io
import os
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from sitr import i18n

HERE = Path(__file__).resolve().parents[1]
ROOT = HERE.parent


class LanguageTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.asset = io.BytesIO()
        with zipfile.ZipFile(cls.asset, "w") as apk:
            for file in (ROOT / "app/src/main/assets/i18n").glob("*.tsv"):
                apk.write(file, f"assets/i18n/{file.name}")
        cls.tables = {lang: i18n.catalog(lang, cls.asset) for lang in i18n.LANGUAGES}

    def setUp(self):
        self.addCleanup(i18n.select, "ar")

    def test_all_static_labels_are_translated(self):
        needed = set()
        for path in (HERE / "sitr").glob("*.py"):
            tree = ast.parse(path.read_text("utf-8"))
            for node in ast.walk(tree):
                if (isinstance(node, ast.Call) and getattr(node.func, "id", None) == "tr" and
                        isinstance(node.args[0], ast.Constant)):
                    needed.add(node.args[0].value)
                if (isinstance(node, ast.Assign) and getattr(node.targets[0], "id", None) == "ERRORS"):
                    needed.update(ast.literal_eval(node.value).values())
        self.assertGreater(len(needed), 190)
        for lang, catalog in self.tables.items():
            with self.subTest(lang=lang):
                self.assertFalse(needed - catalog.keys())
                for label in needed:
                    self.assertTrue(catalog[label].strip())
                    if lang not in ("ar", "ur"):
                        self.assertNotRegex(catalog[label], r"[ء-ي]")

    def test_languages_match_windows_and_site(self):
        source = (ROOT / "activator/src/ui/I18n.cs").read_text("utf-8")
        values = re.search(r"Tags=\{([^}]+)\}", source)[1].replace('"', '').split(',')
        self.assertEqual(list(i18n.LANGUAGES), values)
        self.assertEqual(set(i18n.LANGUAGES), {"ar", *(p.stem for p in (ROOT / "site/i18n").glob("*.json"))})

    def test_switching_direction_and_reopening(self):
        with tempfile.TemporaryDirectory() as config, patch.dict(os.environ, XDG_CONFIG_HOME=config), \
                patch.object(i18n, "catalog", side_effect=self.tables.__getitem__):
            for code in self.tables:
                with self.subTest(lang=code):
                    self.assertTrue(i18n.select(code, save=True))
                    self.assertTrue(i18n.select("ar"))
                    i18n.restore()
                    self.assertEqual(i18n.tag(), code)
                    self.assertEqual(i18n.rtl(), code in ("ar", "ur"))
                    self.assertEqual(i18n.tr("حماية الحاسوب"), self.tables[code]["حماية الحاسوب"])
                    self.assertEqual(i18n.tr("Pixel 9"), "Pixel 9")
            i18n._preference().write_text("../broken")
            i18n.restore()
            self.assertEqual(i18n.tag(), "ar")

    def test_errors_do_not_corrupt_active_language(self):
        with patch.object(i18n, "catalog", side_effect=self.tables.__getitem__):
            self.assertTrue(i18n.select("fr"))
        self.assertFalse(i18n.select("../fr"))
        with patch.object(i18n, "catalog", side_effect=ValueError):
            self.assertFalse(i18n.select("hi"))
        self.assertEqual(i18n.tag(), "fr")
        self.assertFalse(i18n.rtl())
