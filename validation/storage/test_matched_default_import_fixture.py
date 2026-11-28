"""Host controls for the exact synthetic input to repeated Default Settings Import."""
from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

from make_library_folder_picker_fixture import make_fixture, GENERATION


@unittest.skipUnless(shutil.which("sqlite3"), "The existing FTS4 SQLite CLI is required")
class MatchedDefaultImportFixtureTest(unittest.TestCase):
    def test_preserves_recipe_bindings_and_builds_a_separate_searchable_saved_result(self):
        from matched_default_import_fixture import make_matched_import_fixture

        with TemporaryDirectory(prefix="pristinepage-matched-default-import-") as scratch:
            root = Path(scratch)
            prior = root / "prior"
            old_inventory = make_fixture(prior, with_scan=True, title="Synthetic Settings backup")
            old_path = prior / "catalogs" / (GENERATION + ".sqlite")
            old_hash = old_inventory[f"catalogs/{GENERATION}.sqlite"]
            old_original = next(path for path in (prior / "objects").iterdir() if path.stat().st_size > 500)
            fixture = root / "incoming"
            library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000081"
            generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000082"
            actual = make_matched_import_fixture(fixture, old_path, old_hash, old_original.read_bytes(), library, generation)
            catalog = fixture / f"catalogs/{generation}.sqlite"
            marker = fixture / f"generations/{generation}.complete"
            self.assertEqual({
                f"catalogs/{generation}.sqlite": sha256(catalog.read_bytes()).hexdigest(),
                f"generations/{generation}.complete": sha256(marker.read_bytes()).hexdigest(),
                f"objects/{old_original.name}": old_original.name,
            }, actual)
            self.assertEqual(old_original.read_bytes(), (fixture / "objects" / old_original.name).read_bytes())
            self.assertEqual(old_hash, sha256(old_path.read_bytes()).hexdigest())
            self.assertEqual(["pristinepage-library-v1", library, generation, "-", "8", str(catalog.stat().st_size), actual[f"catalogs/{generation}.sqlite"]],
                             marker.read_text("ascii").splitlines())
            sql = "SELECT pageId,sourceId,recipeRevision,parentRevision,recipeSha256 FROM RecipeRevision ORDER BY recipeRevision;"

            def query(path, sql):
                return subprocess.run([shutil.which("sqlite3"), "-batch", "-bail", "-readonly", path, sql], check=True,
                                      timeout=15, capture_output=True, encoding="utf-8").stdout.splitlines()

            self.assertEqual(query(old_path, sql), query(catalog, sql))
            self.assertEqual(["0"], query(old_path, "SELECT count(*) FROM Job;"))
            self.assertEqual(["2|Synthetic archive café|Synthetic archive cafe\u0301"], query(catalog,
                "SELECT r.recipeRevision,r.indexedText,r.verbatimText FROM OcrResult r JOIN OcrResultFts f ON f.docid=r.rowid WHERE OcrResultFts MATCH 'archive';"))
            self.assertEqual(["ok"], query(catalog, "PRAGMA integrity_check; PRAGMA foreign_key_check;"))
            for supplied_hash, payload in (("0" * 64, old_original.read_bytes()), (old_hash, b"incorrect original")):
                with self.subTest(hash=supplied_hash, length=len(payload)), self.assertRaises(RuntimeError):
                    make_matched_import_fixture(root / "refused", old_path, supplied_hash, payload, library, generation)
                self.assertFalse((root / "refused").exists())
