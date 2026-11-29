"""Host controls for the exact synthetic input to repeated Default Settings Import."""
from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

from make_library_folder_picker_fixture import make_fixture, GENERATION


class MatchedDefaultImportResumeTest(unittest.TestCase):
    def test_shutdown_requires_fresh_process_absence_even_after_known_exit(self):
        from run_matched_default_import_ldplayer import closing_matched_guest

        calls = []

        def busy():
            calls.append("observed")
            raise RuntimeError("unexpected app process")

        def blocked():
            calls.append("cleanup obligation")

        with self.assertRaisesRegex(RuntimeError, "unexpected app process"):
            closing_matched_guest(busy, blocked, lambda: calls.append("quit"))
        self.assertEqual(["observed", "cleanup obligation"], calls)
        calls.clear()
        closing_matched_guest(lambda: calls.append("absent"), blocked, lambda: calls.append("quit"))
        self.assertEqual(["absent", "quit"], calls)

    def test_shutdown_lock_contention_does_not_retry_with_stale_absence(self):
        from run_matched_default_import_ldplayer import closing_matched_guest

        calls = []

        def contend():
            calls.append("lock attempt")
            raise FileExistsError("allocator busy")

        with self.assertRaisesRegex(FileExistsError, "allocator busy"):
            closing_matched_guest(lambda: calls.append("absent"), lambda: calls.append("cleanup obligation"), contend)
        self.assertEqual(["absent", "lock attempt", "cleanup obligation"], calls)

    def test_resume_admits_only_exact_completed_pair_with_no_delivery_spend(self):
        from run_matched_default_import_ldplayer import CLAIM, INSTALL, RESTORE, MATCH, RESUME_CLAIM, WITHHOLD, READ, require_resume_spends

        prior = "a" * 64
        generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000080"
        release = "aaaaaaaa-aaaa-4aaa-8aaa-000000000081"
        folder = "PristinePage-tree-aaaaaaaaaaaa"
        base = dict(generation=generation, review=prior, folder=folder)
        spends = {CLAIM: dict(base, prior=release), INSTALL: dict(generation=generation, receiptSha256=prior),
                  RESTORE: dict(base, boot="9"), MATCH: dict(base, boot="9")}
        check = lambda observed: require_resume_spends(observed, prior, generation, release, folder, "9")
        check(spends)
        for phase in (RESUME_CLAIM, WITHHOLD, READ):
            with self.subTest(spent=phase), self.assertRaises(RuntimeError):
                check(dict(spends, **{phase: {}}))
        for phase in (CLAIM, INSTALL, RESTORE, MATCH):
            with self.subTest(missing=phase), self.assertRaises(RuntimeError):
                check({key: value for key, value in spends.items() if key != phase})
        for changed in (dict(spends[MATCH], boot="8"), dict(spends[MATCH], folder="PristinePage-tree-bbbbbbbbbbbb")):
            with self.subTest(wrong=changed), self.assertRaises(RuntimeError):
                check(dict(spends, **{MATCH: changed}))

    def test_ended_boot_allows_only_the_exact_read_only_startup_spend(self):
        from run_matched_default_import_ldplayer import RESUME_CLAIM, READ, RECOVERED_CLAIM, WITHHOLD, require_stopped_resume_spend

        base = {str(key): {} for key in ("initial-claim", "install", "return", "match")}
        first_start = dict(generation="aaaaaaaa-aaaa-4aaa-8aaa-000000000080", review="b" * 64,
                           folder="PristinePage-tree-aaaaaaaaaaaa", prior="aaaaaaaa-aaaa-4aaa-8aaa-000000000081")
        observed = dict(base, **{RESUME_CLAIM: first_start})
        self.assertEqual(base, require_stopped_resume_spend(observed, first_start))
        for phase in (RECOVERED_CLAIM, READ, WITHHOLD):
            with self.subTest(spent=phase), self.assertRaises(RuntimeError):
                require_stopped_resume_spend(dict(observed, **{phase: {}}), first_start)
        with self.assertRaises(RuntimeError):
            require_stopped_resume_spend(dict(observed, **{RESUME_CLAIM: dict(first_start, review="c" * 64)}), first_start)

    def test_after_stopped_launch_requires_fourteen_gib_on_both_volumes(self):
        from run_matched_default_import_ldplayer import require_launch_headroom

        floor = 14 * 2**30
        require_launch_headroom(floor, floor, after_stopped=True)
        for workspace, guest in ((floor - 1, floor), (floor, floor - 1)):
            with self.subTest(workspace=workspace, guest=guest), self.assertRaisesRegex(RuntimeError, "headroom"):
                require_launch_headroom(workspace, guest, after_stopped=True)


@unittest.skipUnless(shutil.which("sqlite3"), "The existing FTS4 SQLite CLI is required")
class MatchedDefaultImportFixtureTest(unittest.TestCase):
    def test_readback_rejects_a_match_with_any_new_original_or_wrong_activation(self):
        from matched_default_import_fixture import verify_match_intent

        operation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000083"
        library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000081"
        generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000082"
        marker = f"pristinepage-library-v1\n{library}\n{generation}\n-\n8\n4096\n{'c' * 64}\n"
        completion = f"pristinepage-default-import-complete-v1\n{operation}\n{library}\n5\n4096\n{'b' * 64}\n" + marker
        header = f"pristinepage-default-import-intent-v1\n{'a' * 64}\n"
        self.assertEqual((4096, "b" * 64), verify_match_intent(header + "0\n" + completion, operation, library, marker))
        for changed in (header + "0\n" + completion.replace("\n5\n", "\n1\n"),
                         header + f"1\n{library}\n81\n{'d' * 64}\n" + completion,
                         header + "0\n" + completion.replace(generation, operation)):
            with self.subTest(intent=changed), self.assertRaises(RuntimeError):
                verify_match_intent(changed, operation, library, marker)

    def test_fresh_default_requires_activation_one_not_the_historical_return(self):
        from matched_default_import_fixture import verify_match_intent

        operation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000083"
        library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000081"
        generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000082"
        marker = f"pristinepage-library-v1\n{library}\n{generation}\n-\n8\n4096\n{'c' * 64}\n"
        raw = (f"pristinepage-default-import-intent-v1\n{'a' * 64}\n0\n"
               f"pristinepage-default-import-complete-v1\n{operation}\n{library}\n1\n4096\n{'b' * 64}\n{marker}")
        self.assertEqual((4096, "b" * 64), verify_match_intent(raw, operation, library, marker, activation=1))
        with self.assertRaisesRegex(RuntimeError, "exact owner"):
            verify_match_intent(raw.replace("\n1\n4096", "\n5\n4096"), operation, library, marker, activation=1)

    def test_replaces_only_the_bound_ocr_on_the_disposable_copy(self):
        from matched_default_import_fixture import make_matched_import_fixture

        with TemporaryDirectory(prefix="pristinepage-matched-default-ocr-") as scratch:
            root = Path(scratch)
            base = root / "base"
            inventory = make_fixture(base, with_scan=True, title="Synthetic Settings backup")
            catalog_key = f"catalogs/{GENERATION}.sqlite"
            original = max((base / "objects").iterdir(), key=lambda leaf: leaf.stat().st_size).read_bytes()
            old_id = "aaaaaaaa-aaaa-4aaa-8aaa-000000000101"
            old_generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000102"
            old = root / "old"
            make_matched_import_fixture(old, base / catalog_key, inventory[catalog_key], original, old_id, old_generation)
            anchor = old / "catalogs" / f"{old_generation}.sqlite"
            cli = shutil.which("sqlite3")
            subprocess.run([cli, "-batch", "-bail", anchor, "UPDATE OcrResult SET indexedText='prior',verbatimText=NULL;"],
                           check=True, timeout=15)
            expected = sha256(anchor.read_bytes()).hexdigest()
            fresh = root / "fresh"
            generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000104"
            make_matched_import_fixture(fresh, anchor, expected, original, "aaaaaaaa-aaaa-4aaa-8aaa-000000000103",
                                        generation, replace_saved_ocr=True)
            self.assertEqual(expected, sha256(anchor.read_bytes()).hexdigest())
            self.assertEqual(["1|Synthetic archive café|Synthetic archive cafe\u0301"], subprocess.run(
                [cli, "-batch", "-bail", "-readonly", fresh / "catalogs" / f"{generation}.sqlite",
                 "SELECT (SELECT count(*) FROM Job),indexedText,verbatimText FROM OcrResult;"],
                check=True, timeout=15, capture_output=True, encoding="utf-8").stdout.splitlines())
            refused = root / "refused"
            with self.assertRaises(RuntimeError):
                make_matched_import_fixture(refused, anchor, expected, original, "aaaaaaaa-aaaa-4aaa-8aaa-000000000103", generation)
            self.assertFalse(refused.exists())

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

    def test_closed_matched_projection_requires_exact_history_undo_and_saved_producer(self):
        from default_populated_move_readback import read_synthetic_move_history
        from matched_default_import_fixture import make_matched_import_fixture, PRODUCER
        from matched_default_import_readback import verify_matched_history

        with TemporaryDirectory(prefix="pristinepage-matched-default-import-") as scratch:
            root = Path(scratch)
            prior = root / "prior"
            inv = make_fixture(prior, with_scan=True, title="Synthetic Settings backup")
            source = prior / "catalogs" / (GENERATION + ".sqlite")
            rows, objects = read_synthetic_move_history(source, (2,), "synthetic fixture")
            first, latest = rows
            doc, page, sid = first[1], first[2], first[12]
            encoded = b"\0".join(str(value).encode("ascii") for value in
                ("pristinepage-ocr-page-v2", doc, page, sid, 4, latest[11], first[14], 1, "fixture-ocr", 1, "SPARSE_TEXT", 1, "eng", "e" * 64))
            fingerprint = sha256(encoded).hexdigest()
            fixture = root / "incoming"
            marker = "aaaaaaaa-aaaa-4aaa-8aaa-000000000082"
            make_matched_import_fixture(fixture, source, inv[f"catalogs/{GENERATION}.sqlite"], (prior / "objects" / first[6]).read_bytes(),
                                        "aaaaaaaa-aaaa-4aaa-8aaa-000000000081", marker)
            candidate = fixture / "catalogs" / f"{marker}.sqlite"
            undo = "aaaaaaaa-aaaa-4aaa-8aaa-000000000099"
            before, after = (f'{{"version":1,"pages":[{{"pageId":"{page}","sourceId":"{sid}","recipeRevision":{revision}}}]}}'.encode("ascii")
                             for revision in (1, 2))
            expiry = 1_800_000_000_000
            retained_undo = (undo, doc, before, after, "RECIPE_EDIT", 3, expiry, "AVAILABLE")
            sql = f'''
BEGIN;
INSERT INTO RecipeRevision SELECT pageId,3,sourceId,recipeSchemaVersion,canonicalRecipe,recipeSha256,NULL,createdAt
  FROM RecipeRevision WHERE recipeRevision=1;
INSERT INTO RecipeRevision SELECT pageId,4,sourceId,recipeSchemaVersion,canonicalRecipe,recipeSha256,3,createdAt
  FROM RecipeRevision WHERE recipeRevision=2;
UPDATE Page SET currentRecipeRevision=4;
INSERT INTO UndoEntry VALUES ('{undo}','{doc}',X'{before.hex()}',X'{after.hex()}','RECIPE_EDIT',3,{expiry},'AVAILABLE');
INSERT INTO SourceReference VALUES ('UNDO','{undo}','{sid}',0),('RECIPE_HISTORY','recipe-v1/{page}/3','{sid}',0),
  ('RECIPE_HISTORY','recipe-v1/{page}/4','{sid}',0);
UPDATE Source SET refCount=6;
UPDATE OcrResult SET recipeRevision=4;
UPDATE OcrPageWork SET inputBytes={len(encoded)},inputSha256='{fingerprint}';
UPDATE Job SET input=X'{encoded.hex()}',canonicalInputSha256='{fingerprint}';
COMMIT;
'''

            def execute(statement):
                subprocess.run([shutil.which("sqlite3"), "-batch", "-bail", candidate], check=True, timeout=15,
                               input=statement, capture_output=True, encoding="utf-8")

            execute(sql)
            def verify(now=expiry - 1):
                return verify_matched_history(candidate, rows, objects, 1, retained_undo, now)

            self.assertEqual(PRODUCER, verify())
            # The actual runner's nested worktree and receipt name can exceed SQLite's default Windows VFS limit.
            long_path = root / ("readback-" + "x" * 120) / ("candidate-" + "y" * 130 + ".sqlite")
            long_path.parent.mkdir()
            shutil.copyfile(candidate, long_path)
            self.assertGreater(len(str(long_path.resolve())), 260)
            self.assertEqual(PRODUCER, verify_matched_history(long_path, rows, objects, 1, retained_undo, expiry - 1))
            self.assertEqual(candidate.read_bytes(), long_path.read_bytes())
            self.assertEqual([long_path], list(long_path.parent.iterdir()))
            execute("UPDATE UndoEntry SET afterState=beforeState;")
            with self.assertRaises(RuntimeError):
                verify()
            execute(f"UPDATE UndoEntry SET afterState=X'{retained_undo[3].hex()}';")
            execute("UPDATE UndoEntry SET state='EXPIRED';")
            with self.assertRaises(RuntimeError):
                verify()
            self.assertEqual(PRODUCER, verify(expiry))
            def append_until(start, target):
                successor = encoded.replace(b"\x004\x00", f"\0{target}\0".encode(), 1)
                successor_hash = sha256(successor).hexdigest()
                for revision in range(start, target + 1):
                    parent = "NULL" if revision % 2 else str(revision - 1)
                    execute(f"""
                        INSERT INTO RecipeRevision SELECT pageId,{revision},sourceId,recipeSchemaVersion,
                            canonicalRecipe,recipeSha256,{parent},createdAt FROM RecipeRevision WHERE recipeRevision={2 - revision % 2};
                        INSERT INTO SourceReference VALUES ('RECIPE_HISTORY','recipe-v1/{page}/{revision}','{sid}',0);
                    """)
                execute(f"""
                    UPDATE Page SET currentRecipeRevision={target};
                    UPDATE Source SET refCount={target + 2};
                    UPDATE OcrResult SET recipeRevision={target};
                    UPDATE OcrPageWork SET inputBytes={len(successor)},inputSha256='{successor_hash}';
                    UPDATE Job SET input=X'{successor.hex()}',canonicalInputSha256='{successor_hash}';
                """)

            append_until(5, 10)
            self.assertEqual(PRODUCER, verify_matched_history(candidate, rows, objects, 4, retained_undo, expiry))
            append_until(11, 12)
            self.assertEqual(PRODUCER, verify_matched_history(candidate, rows, objects, 5, retained_undo, expiry))
            execute("UPDATE RecipeRevision SET parentRevision=2 WHERE recipeRevision=4;")
            with self.assertRaises(RuntimeError):
                verify_matched_history(candidate, rows, objects, 5, retained_undo, expiry)
