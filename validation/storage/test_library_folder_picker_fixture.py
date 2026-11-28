"""Check the Android Files witness fixture without opening or writing any real library."""

from contextlib import closing
from hashlib import sha256
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory
import unittest

from make_library_folder_picker_fixture import GENERATION, LIBRARY, make_fixture


class LibraryFolderPickerFixtureTest(unittest.TestCase):
    def setUp(self):
        owned = TemporaryDirectory(prefix="pristinepage-library-files-test-")
        self.scratch = Path(owned.name)

        def close_scratch():
            owned.cleanup()
            self.assertFalse(self.scratch.exists())

        self.addCleanup(close_scratch)

    def test_second_default_copy_can_use_a_disjoint_album_and_original(self):
        with TemporaryDirectory(prefix="pristinepage-default-repeat-fixture-") as directory:
            parent = Path(directory)
            existing, incoming = parent / "existing", parent / "incoming"
            make_fixture(existing, with_scan=True)
            album = "bbbbbbbb-bbbb-4bbb-8bbb-000000000010"
            title = "Synthetic Default repeat"
            inventory = make_fixture(incoming, with_scan=True, alternate_scan=True, document=album, title=title)

            def row(root):
                db_file = root / f"catalogs/{GENERATION}.sqlite"
                with closing(sqlite3.connect(db_file.as_uri() + "?mode=ro", uri=True)) as db:
                    return db.execute("""SELECT documentId,title,pageId,sourceBlobId,byteSha256
                        FROM Document JOIN Page USING(documentId) JOIN LibraryScanName USING(documentId,pageId)
                        JOIN Source USING(sourceId) JOIN SourceBlob USING(sourceBlobId)""").fetchone()

            old, new = row(existing), row(incoming)
            self.assertEqual((album, title), new[:2])
            self.assertTrue(all(before != after for before, after in zip(old, new)))
            self.assertEqual(new[-1], inventory[f"objects/{new[-1]}"])
        self.assertFalse(parent.exists())

    def test_exact_closed_catalog_and_independent_fixture_album(self):
        root = self.scratch / "fixture"
        hashes = make_fixture(root)
        catalog = root / f"catalogs/{GENERATION}.sqlite"
        marker = root / f"generations/{GENERATION}.complete"
        self.assertEqual({catalog.relative_to(root).as_posix(), marker.relative_to(root).as_posix()}, set(hashes))
        for relative, digest in hashes.items():
            self.assertEqual(digest, sha256((root / relative).read_bytes()).hexdigest())
        fields = marker.read_text(encoding="ascii").splitlines()
        self.assertEqual(["pristinepage-library-v1", LIBRARY, GENERATION, "-", "8",
                          str(catalog.stat().st_size), hashes[catalog.relative_to(root).as_posix()]], fields)
        with closing(sqlite3.connect(catalog.as_uri() + "?mode=ro", uri=True)) as db:
            # Host Python SQLite may omit FTS4. The independent CLI checks the full catalog at creation.
            self.assertEqual([("Synthetic folder test",)], db.execute("SELECT title FROM Document").fetchall())
            self.assertEqual((0,), db.execute("SELECT count(*) FROM Page").fetchone())
        self.assertFalse(Path(str(catalog) + "-wal").exists())

    def test_populated_catalog_names_and_authenticates_an_exact_png_and_its_history(self):
        root = self.scratch / "fixture"
        hashes = make_fixture(root, with_scan=True)
        catalog = root / f"catalogs/{GENERATION}.sqlite"
        with closing(sqlite3.connect(catalog.as_uri() + "?mode=ro", uri=True)) as db:
            name, digest, count, current = db.execute("""
                SELECT n.filename, b.byteSha256, b.byteCount, p.currentRecipeRevision
                FROM LibraryScanName n JOIN Page p USING(pageId)
                JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId)
                """).fetchone()
            self.assertEqual(("Synthetic.png", 2), (name, current))
            self.assertEqual([(1, None), (2, 1)], db.execute(
                "SELECT recipeRevision,parentRevision FROM RecipeRevision ORDER BY recipeRevision"
            ).fetchall())
        original = (root / "objects" / digest).read_bytes()
        self.assertEqual(b"\x89PNG\r\n\x1a\n", original[:8])
        self.assertEqual(count, len(original))
        self.assertEqual(digest, sha256(original).hexdigest())
        self.assertEqual(digest, hashes[f"objects/{digest}"])
        unowned = [relative for relative in hashes if relative.startswith("objects/") and relative != f"objects/{digest}"]
        self.assertEqual(1, len(unowned))
        self.assertEqual(hashes[unowned[0]], sha256((root / unowned[0]).read_bytes()).hexdigest())

    def test_existing_folder_is_left_untouched(self):
        root = self.scratch
        other = root / "keep.txt"
        other.write_bytes(b"unrelated data")
        with self.assertRaises(FileExistsError):
            make_fixture(root)
        self.assertEqual([other], list(root.iterdir()))
        self.assertEqual(b"unrelated data", other.read_bytes())

    def test_merge_input_can_exercise_one_real_missing_original_without_a_name_or_id_conflict(self):
        destination, incoming = self.scratch / "destination", self.scratch / "incoming"
        target_files = make_fixture(destination, with_scan=True)
        incoming_files = make_fixture(incoming, with_scan=True, alternate_scan=True)

        def read_original(root):
            catalog, = (root / "catalogs").glob("*.sqlite")
            with closing(sqlite3.connect(catalog.as_uri() + "?mode=ro", uri=True)) as db:
                row, = db.execute("""
                    SELECT d.title, n.filename, p.pageId, s.sourceId, b.sourceBlobId, b.byteSha256, b.byteCount
                    FROM Document d JOIN Page p USING(documentId) JOIN LibraryScanName n USING(pageId)
                    JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId)
                    """).fetchall()
                self.assertEqual([(1, None), (2, 1)], db.execute(
                    "SELECT recipeRevision,parentRevision FROM RecipeRevision ORDER BY recipeRevision"
                ).fetchall())
            reference = f"objects/{row[-2]}"
            original = (root / reference).read_bytes()
            self.assertEqual(row[-1], len(original))
            self.assertEqual(row[-2], sha256(original).hexdigest())
            return row, reference

        target, target_object = read_original(destination)
        received, received_object = read_original(incoming)
        self.assertEqual(("Synthetic folder test", "Synthetic.png"), target[:2])
        self.assertEqual(("Synthetic folder test", "Additional synthetic.png"), received[:2])
        self.assertTrue(all(left != right for left, right in zip(target[2:6], received[2:6])))
        self.assertEqual({received_object}, {path for path in incoming_files.keys() - target_files.keys() if path.startswith("objects/")})
        self.assertNotIn(target_object, incoming_files)
