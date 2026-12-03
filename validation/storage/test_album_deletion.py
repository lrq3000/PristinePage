"""Exercise saved-album deletion's writer predicates against exported Room v8 DDL."""

import hashlib
import json
from pathlib import Path
import re
import sqlite3
import unittest
from uuid import UUID


ROOT = Path(__file__).resolve().parents[2]
SQL = ROOT / "data/src/main/kotlin/app/pristinepage/data/db/AlbumDeletionQueries.kt"
INVENTORY_SQL = SQL.with_name("DefaultInventoryQueries.kt")
OCR_RECEIPT = SQL.parent.parent / "repository/OcrTextExportIntent.kt"
SCHEMA = ROOT / "data/schemas/app.pristinepage.data.db.PristineDatabase/8.json"


class AlbumDeletionSqlTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA foreign_keys=ON")
        for entity in json.loads(SCHEMA.read_text(encoding="utf-8"))["database"]["entities"]:
            # The predicates under test do not touch the native FTS virtual table.
            if entity["tableName"] == "OcrResultFts":
                continue
            self.db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
            for index in entity.get("indices", []):
                self.db.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        self.album, self.other, self.blob, self.source, self.page, self.tx = (
            str(UUID(int=n)) for n in range(1, 7)
        )
        self.db.executemany("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 1, 1, NULL)",
                            [(self.album,), (self.other,)])
        self.db.execute("INSERT INTO SourceBlob VALUES (?, ?, 4, 'image/png', 2, 2, ?, 'READY', 1, ?, 0)",
                        (self.blob, "b" * 64, f"sources/{self.blob}/original.bin", self.tx))
        self.db.execute("INSERT INTO Source VALUES (?, ?, ?, 2, 2, 1, 'srgb-v1', NULL, 2, 'READY', 0)",
                        (self.source, self.blob, "c" * 64))
        self.page_with_recipe(self.album, self.page, self.source)
        self.db.commit()

    def page_with_recipe(self, album, page, source):
        self.db.execute("INSERT INTO Page VALUES (?, ?, ?, 1, 'ACTIVE', 0, NULL, 0)", (page, album, source))
        self.db.execute("INSERT INTO RecipeRevision VALUES (?, 1, ?, 1, x'01', ?, NULL, 0)", (page, source, "d" * 64))
        self.db.execute("INSERT INTO SourceReference VALUES ('PAGE', ?, ?, 0)", (page, source))
        self.db.execute("INSERT INTO SourceReference VALUES ('RECIPE_HISTORY', ?, ?, 0)", (f"recipe-v1/{page}/1", source))

    def statement(self, name):
        content = SQL.read_text(encoding="utf-8") if SQL.exists() else ""
        match = re.search(rf'const val {name}\s*=\s*"""(.*?)"""', content, re.S)
        self.assertIsNotNone(match, f"Missing deletion writer predicate: {name}")
        statement = match[1]
        for bound in ("MIN_BYTES", "MAX_BYTES"):
            placeholder = "${OcrTextExportIntent." + bound + "}"
            if placeholder in statement:
                constant = re.search(rf'const val {bound}\s*=\s*(\d+)', OCR_RECEIPT.read_text(encoding="utf-8"))
                self.assertIsNotNone(constant, f"Missing canonical OCR receipt bound: {bound}")
                statement = statement.replace(placeholder, constant[1])
        if "$OCR_SUCCESSFUL_PRODUCER" not in statement:
            return statement
        dao = SQL.with_name("JobLeaseDao.kt").read_text(encoding="utf-8")
        producer = re.search(r'const val OCR_SUCCESSFUL_PRODUCER\s*=\s*"([^"]+)"', dao)
        self.assertIsNotNone(producer, "Missing shared successful OCR producer predicate")
        return statement.replace("$OCR_SUCCESSFUL_PRODUCER", producer[1])

    def query(self, name, *arguments):
        return self.db.execute(self.statement(name), arguments)

    def facts(self, album):
        return [row[:3] for row in self.query("ALBUM_FACTS", album)]

    def test_compare_and_set_tombstones_only_named_active_revision_once(self):
        self.assertEqual(0, self.query("TOMBSTONE_ALBUM", 2, 7, 7, self.album, 9).rowcount)
        self.assertEqual(1, self.query("TOMBSTONE_ALBUM", 2, 7, 7, self.album, 1).rowcount)
        self.assertEqual(0, self.query("TOMBSTONE_ALBUM", 3, 8, 8, self.album, 2).rowcount)
        self.assertEqual([(self.album, 2, "TOMBSTONED", 7), (self.other, 1, "ACTIVE", None)],
                         self.db.execute("SELECT documentId, documentRevision, lifecycle, deletedAt FROM Document ORDER BY documentId").fetchall())

    def test_rejects_another_normalization_on_the_same_blob(self):
        self.assertEqual((0,), self.query("SHARED_ALBUM_SOURCE", self.album).fetchone())
        second = str(UUID(int=20))
        self.db.execute("INSERT INTO Source VALUES (?, ?, ?, 2, 2, 1, 'srgb-v2', NULL, 2, 'READY', 0)",
                        (second, self.blob, "e" * 64))
        self.db.execute("UPDATE SourceBlob SET sourceCount=2 WHERE sourceBlobId=?", (self.blob,))
        self.page_with_recipe(self.other, str(UUID(int=21)), second)
        self.assertEqual((1,), self.query("SHARED_ALBUM_SOURCE", self.album).fetchone())

    def test_rejects_same_source_owned_by_another_saved_or_hidden_album(self):
        self.page_with_recipe(self.other, str(UUID(int=21)), self.source)
        self.assertEqual((1,), self.query("SHARED_ALBUM_SOURCE", self.album).fetchone())
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
            VALUES ('synthetic-staging',?,'ABANDONED',1,0,0)""", (self.other,))
        self.assertEqual((1,), self.query("SHARED_ALBUM_SOURCE", self.album).fetchone())

    def test_correct_refcount_does_not_authorize_an_uncovered_pin(self):
        self.assertEqual((0,), self.query("UNCOVERED_OWNER", self.album).fetchone())
        self.db.execute("INSERT INTO SourceReference VALUES ('UNKNOWN', ?, ?, 0)", (self.tx, self.source))
        self.db.execute("UPDATE Source SET refCount=3 WHERE sourceId=?", (self.source,))
        self.assertEqual((1,), self.query("UNCOVERED_OWNER", self.album).fetchone())

    def test_new_same_album_artifact_and_share_change_the_actual_bound_projection(self):
        before = self.facts(self.album)
        snapshot, artifact, share = (str(UUID(int=n)) for n in (10, 11, 12))
        self.db.execute("INSERT INTO ExportSnapshot VALUES (?, ?, 1, ?, x'01', 'PRIVATE_READY', 0, 900)",
                        (snapshot, self.album, "f" * 64))
        self.db.execute("INSERT INTO ExportArtifact VALUES (?, ?, 0, 'image/jpeg', 'artifact', ?, 5, 1, 'VERIFIED', 'READY', 0)",
                        (artifact, snapshot, "8" * 64))
        self.db.execute("INSERT INTO ShareLease VALUES (?, ?, 'share', 'ACTIVE', 0, 800, NULL)", (share, artifact))
        after = self.facts(self.album)
        self.assertEqual({
            ("SNAPSHOT", snapshot, "PRIVATE_READY"),
            ("ARTIFACT", artifact, "READY"),
            ("SHARE", share, "ACTIVE/800"),
        }, set(after) - set(before))
        self.assertEqual((1,), self.db.execute("SELECT documentRevision FROM Document WHERE documentId=?", (self.album,)).fetchone())
        self.assertEqual((0,), self.query("UNCOVERED_OWNER", self.album).fetchone())

    def test_logical_tombstone_keeps_v8_names_history_and_foreign_payload_references(self):
        self.db.execute("UPDATE Page SET currentRecipeRevision=2 WHERE pageId=?", (self.page,))
        self.db.execute("INSERT INTO RecipeRevision VALUES (?, 2, ?, 1, x'02', ?, 1, 0)", (self.page, self.source, "d" * 64))
        self.db.execute("INSERT INTO LibraryScanName VALUES (?, ?, 'Synthetic.jpg', 'synthetic.jpg')", (self.page, self.album))
        reference = f"synthetic foreign payload {self.page}".encode()
        self.db.execute("INSERT INTO UndoEntry VALUES (?, ?, ?, ?, 'PAGE_REMOVE', 1, 90, 'EXPIRED')",
                        (self.tx, self.other, reference, reference))
        self.assertEqual(1, self.query("TOMBSTONE_ALBUM", 2, 7, 7, self.album, 1).rowcount)
        self.db.commit()
        self.assertEqual([], self.db.execute("PRAGMA foreign_key_check").fetchall())
        self.assertEqual([(self.page,)], self.db.execute("SELECT pageId FROM LibraryScanName").fetchall())
        self.assertEqual([(1,), (2,)], self.db.execute("SELECT recipeRevision FROM RecipeRevision ORDER BY recipeRevision").fetchall())
        self.assertEqual([(reference, reference)], self.db.execute("SELECT beforeState,afterState FROM UndoEntry").fetchall())
        self.assertEqual([(self.blob,)], self.db.execute("SELECT sourceBlobId FROM SourceBlob").fetchall())

    def test_direct_unknown_album_journal_and_asset_pin_are_projected(self):
        self.db.execute("""INSERT INTO FileTransaction VALUES (?, 'FUTURE_OPERATION', ?, 'INTENT',
                        NULL, NULL, NULL, NULL, NULL, zeroblob(90), 1, NULL, 7)""", (self.tx, self.album))
        self.db.execute("INSERT INTO AssetPin VALUES ('DOCUMENT', ?, ?, 'fixture', x'01')", (self.album, "a" * 64))
        self.assertIn(("UNKNOWN_JOURNAL", self.tx, f"{self.album}/FUTURE_OPERATION/INTENT/1/7"),
                      self.facts(self.album))
        self.assertIn(("ASSET_PIN", self.album, f"DOCUMENT/{'a' * 64}"), self.facts(self.album))
        self.assertEqual([], self.facts(self.other))

    def test_journal_inventory_limits_only_count_album_owned_rows(self):
        self.db.executemany("""INSERT INTO FileTransaction VALUES (?, 'FUTURE_OPERATION', ?, 'INTENT',
                            NULL, NULL, NULL, NULL, NULL, x'01', ?, NULL, 7)""",
                            [(str(UUID(int=n+50)), self.other, n+1) for n in range(2049)])
        self.db.executemany("INSERT INTO AssetPin VALUES ('DOCUMENT', ?, ?, 'fixture', x'01')",
                            [(self.other, f"{n:064x}") for n in range(2049)])
        self.assertEqual(5, len(self.query("ALBUM_FACTS", self.album).fetchall()))
        self.assertEqual(2049, len(self.query("ALBUM_FACTS", self.other).fetchall()))

    def test_obsolete_ocr_pin_and_render_journal_are_bound_to_this_album(self):
        ocr, render, journal, current = (str(UUID(int=n)) for n in (10, 11, 12, 13))
        digest = "f" * 64
        self.db.executemany("""INSERT INTO Job VALUES (?, ?, ?, ?, NULL, NULL, x'01', ?, 1, NULL, NULL, 1, NULL, NULL, 0, 0)""",
                            [(ocr, "PAGE_OCR", f"ocr-page-v2/{self.page}/1", digest, "RUNNING"),
                             (current, "PAGE_OCR", f"ocr-page-v2/{self.page}/2", digest, "PENDING"),
                             (render, "PAGE_RENDER", "page-render-v1:fixture", digest, "RUNNING")])
        self.db.execute("INSERT INTO OcrPageWork VALUES (?, ?, 2, ?, 1, NULL, NULL)", (self.page, current, digest))
        self.db.executemany("INSERT INTO SourceReference VALUES ('JOB', ?, ?, 0)", [(ocr, self.source), (render, self.source)])
        self.db.execute("""INSERT INTO FileTransaction VALUES (?, 'RENDER', ?, 'INTENT',
                        NULL, NULL, NULL, NULL, NULL, x'01', 1, NULL, 7)""", (journal, render))
        before = self.facts(self.album)
        self.assertIn(("OCR_JOB", ocr, f"{self.page}/{self.source}/RUNNING/{digest}/1/1"), before)
        self.assertIn(("OCR_JOB", current, f"{self.page}/{self.source}/PENDING/{digest}/2/1"), before)
        self.assertIn(("OCR", self.page, f"{current}/2/{digest}/1"), before)
        self.assertIn(("JOURNAL", journal, f"{render}/RENDER/INTENT/1/7"), before)
        self.db.execute("UPDATE FileTransaction SET state='SEALED' WHERE transactionId=?", (journal,))
        self.assertIn(("JOURNAL", journal, f"{render}/RENDER/SEALED/1/7"), self.facts(self.album))
        self.assertEqual([], self.facts(self.other))

    def insert_committed_text_export(self):
        producer, artifact, txn = (str(UUID(int=n)) for n in (10, 11, 12))
        job_input = "\0".join(("pristinepage-ocr-page-v2", self.album, self.page, self.source, "1")).encode()
        self.db.execute("""INSERT INTO Job VALUES (?, 'PAGE_OCR', ?, ?, NULL, NULL, ?, 'SUCCEEDED',
                         1, NULL, NULL, 1, NULL, NULL, 0, 0)""", (producer, f"ocr-page-v2/{self.page}/1", "f" * 64, job_input))
        payload = "\0".join(("pristinepage-ocr-text-export-v1", txn, artifact, producer, "f" * 64, "e" * 64, "21")).encode()
        self.db.execute("""INSERT INTO FileTransaction VALUES (?, 'OCR_TEXT', ?, 'COMMITTED',
                         NULL, NULL, NULL, ?, 21, ?, 1, NULL, 0)""", (txn, artifact, "e" * 64, payload))
        return producer, artifact, txn, payload

    def test_export_text_from_the_same_album_remains_in_the_disclosed_footprint(self):
        producer, artifact, txn, payload = self.insert_committed_text_export()
        for owner in (artifact, f"ocr:{producer}/{artifact}"):
            with self.subTest(owner=owner):
                self.db.execute("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?", (owner, txn))
                rows = self.query("ALBUM_FACTS", self.album).fetchall()
                self.assertIn(("TEXT_EXPORT", txn, "COMMITTED", None, payload, owner, 1, "e" * 64, 21), rows)
                self.assertIn(("JOURNAL", txn, f"{owner}/OCR_TEXT/COMMITTED/1/0", "COMMITTED"),
                              [row[:4] for row in rows])
                self.assertFalse(any(row[0] == "UNKNOWN_JOURNAL" for row in rows))
        self.assertEqual([], self.facts(self.other))
        self.db.execute("UPDATE FileTransaction SET payload=? WHERE transactionId=?", (payload.replace(b"f" * 64, b"a" * 64), txn))
        self.assertIn(("TEXT_EXPORT", txn, "UNVERIFIED"), self.facts(self.album))
        plan = [step[3] for step in self.db.execute("EXPLAIN QUERY PLAN " + self.statement("ALBUM_FACTS"), (self.album,))]
        self.assertTrue(any("SEARCH modern" in step and "kind=? AND ownerId>? AND ownerId<?" in step for step in plan), plan)

    def assert_one_unresolved_text_export(self, album, txn, owner):
        bound = [row for row in self.query("ALBUM_FACTS", album) if row[1] == txn]
        self.assertCountEqual([
            ("TEXT_EXPORT", txn, "UNVERIFIED", None, None, None, None, None, None),
            ("UNKNOWN_JOURNAL", txn, f"{owner}/OCR_TEXT/COMMITTED/1/0", "COMMITTED", None, None, None, None, None),
        ], bound)

    def test_receipt_album_retains_unresolved_modern_owner_with_no_job(self):
        producer, artifact, txn, _ = self.insert_committed_text_export()
        self.db.execute("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?", (f"ocr:{producer}/{artifact}", txn))
        self.assertIn(("TEXT_EXPORT", txn, "COMMITTED"), self.facts(self.album))
        other_before = self.query("ALBUM_FACTS", self.other).fetchall()
        before = self.db.execute("SELECT payload, expectedByteSha256, expectedByteCount, updatedAt FROM FileTransaction").fetchone()
        missing = str(UUID(int=20))
        self.assertIsNone(self.db.execute("SELECT jobId FROM Job WHERE jobId=?", (missing,)).fetchone())
        wrong_owner = f"ocr:{missing}/{artifact}"
        self.db.execute("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?", (wrong_owner, txn))

        self.assert_one_unresolved_text_export(self.album, txn, wrong_owner)
        self.assertEqual(other_before, self.query("ALBUM_FACTS", self.other).fetchall())
        self.assertEqual(before, self.db.execute(
            "SELECT payload, expectedByteSha256, expectedByteCount, updatedAt FROM FileTransaction").fetchone())

    def test_legacy_owner_artifact_mismatch_remains_unresolved(self):
        _, _, txn, _ = self.insert_committed_text_export()
        wrong_owner = str(UUID(int=20))
        self.db.execute("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?", (wrong_owner, txn))
        self.assert_one_unresolved_text_export(self.album, txn, wrong_owner)
        self.assertEqual([], self.facts(self.other))

    def test_other_job_in_the_same_album_does_not_duplicate_a_receipt_attribution(self):
        _, artifact, txn, _ = self.insert_committed_text_export()
        other_job = str(UUID(int=20))
        self.db.execute("""INSERT INTO Job VALUES (?, 'PAGE_OCR', ?, ?, NULL, NULL, ?, 'SUCCEEDED',
                          1, NULL, NULL, 1, NULL, NULL, 0, 0)""",
                        (other_job, f"ocr-page-v2/{self.page}/2", "f" * 64,
                         f"pristinepage-ocr-page-v2\0{self.album}\0".encode()))
        wrong_owner = f"ocr:{other_job}/{artifact}"
        self.db.execute("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?", (wrong_owner, txn))
        self.assert_one_unresolved_text_export(self.album, txn, wrong_owner)
        self.assertEqual([], self.facts(self.other))

    def test_owner_job_in_another_album_blocks_each_attributed_album_once(self):
        _, artifact, txn, _ = self.insert_committed_text_export()
        other_page, other_job, unrelated = (str(UUID(int=n)) for n in (20, 21, 22))
        self.page_with_recipe(self.other, other_page, self.source)
        self.db.execute("""INSERT INTO Job VALUES (?, 'PAGE_OCR', ?, ?, NULL, NULL, ?, 'SUCCEEDED',
                          1, NULL, NULL, 1, NULL, NULL, 0, 0)""",
                        (other_job, f"ocr-page-v2/{other_page}/1", "f" * 64,
                         f"pristinepage-ocr-page-v2\0{self.other}\0".encode()))
        self.db.execute("INSERT INTO Document VALUES (?, 'Unrelated', 1, 'ACTIVE', 1, 1, NULL)", (unrelated,))
        wrong_owner = f"ocr:{other_job}/{artifact}"
        self.db.execute("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?", (wrong_owner, txn))

        self.assert_one_unresolved_text_export(self.other, txn, wrong_owner)
        self.assert_one_unresolved_text_export(self.album, txn, wrong_owner)
        self.assertEqual([], self.facts(unrelated))

    def test_count_only_damage_changes_the_deletion_proof_for_either_owner(self):
        producer, artifact, txn, payload = self.insert_committed_text_export()
        for owner in (artifact, f"ocr:{producer}/{artifact}"):
            self.db.execute("UPDATE FileTransaction SET ownerId=?, payload=? WHERE transactionId=?", (owner, payload, txn))
            before = self.query("ALBUM_FACTS", self.album).fetchall()
            for count in (b"2x", b"20"):
                with self.subTest(owner=owner, count=count):
                    damaged = payload[:-2] + count
                    self.db.execute("UPDATE FileTransaction SET payload=? WHERE transactionId=?", (damaged, txn))
                    after = self.query("ALBUM_FACTS", self.album).fetchall()
                    self.assertNotEqual(before, after, f"Count {count!r} was invisible in the deletion projection")
                    self.assertIn(("TEXT_EXPORT", txn, "COMMITTED", None, damaged, owner, 1, "e" * 64, 21), after)
                    self.assertCountEqual([row[:4] for row in before], [row[:4] for row in after])

    def test_receipt_proof_does_not_coerce_damaged_journal_scalar_types(self):
        _, owner, txn, payload = self.insert_committed_text_export()
        self.db.execute("""UPDATE FileTransaction SET expectedByteSha256=CAST(expectedByteSha256 AS BLOB),
                         expectedByteCount='21x', attempt='1x' WHERE transactionId=?""", (txn,))
        self.assertIn(("TEXT_EXPORT", txn, "COMMITTED", None, payload, owner, None, None, None),
                      self.query("ALBUM_FACTS", self.album).fetchall())

    def test_committed_modern_text_export_with_pending_producer_is_unverified(self):
        self.assert_contradictory_text_export_is_unverified(modern=True)

    def test_legacy_text_export_with_damaged_tag_is_attributed_but_unverified(self):
        self.assert_contradictory_text_export_is_unverified(modern=False)

    def assert_contradictory_text_export_is_unverified(self, modern):
        producer, artifact, txn = (str(UUID(int=n)) for n in (10, 11, 12))
        job_input = "\0".join(("pristinepage-ocr-page-v2", self.album, self.page, self.source, "1",
                              "d" * 64, "c" * 64, "1", "fixture", "1", "AUTOMATIC", "1", "eng", "e" * 64)).encode()
        digest = hashlib.sha256(job_input).hexdigest()
        state, attempt = ("PENDING", 0) if modern else ("SUCCEEDED", 1)
        self.db.execute("""INSERT INTO Job VALUES (?, 'PAGE_OCR', ?, ?, NULL, NULL, ?, ?,
                         ?, NULL, NULL, ?, NULL, NULL, 0, 0)""",
                        (producer, f"ocr-page-v2/{self.page}/1", digest, job_input, state, attempt, attempt))
        tag = "pristinepage-ocr-text-export-v1" if modern else "pristinepage-ocr-text-export-x1"
        payload = "\0".join((tag, txn, artifact, producer, digest, "e" * 64, "21")).encode()
        owner = f"ocr:{producer}/{artifact}" if modern else artifact
        self.db.execute("""INSERT INTO FileTransaction VALUES (?, 'OCR_TEXT', ?, 'COMMITTED',
                        NULL, NULL, NULL, NULL, NULL, ?, 1, NULL, 0)""", (txn, owner, payload))
        self.assertIn(("TEXT_EXPORT", txn, "UNVERIFIED", None, None, None, None, None, None),
                      self.query("ALBUM_FACTS", self.album).fetchall())
        self.assertIn(("UNKNOWN_JOURNAL", txn, f"{owner}/OCR_TEXT/COMMITTED/1/0"), self.facts(self.album))
        self.assertEqual([], self.facts(self.other))

    def test_inventory_separates_a_metadata_receipt_from_file_authority(self):
        source = INVENTORY_SQL.read_text(encoding="utf-8")
        query = re.search(r'const val JOURNAL_PROJECTION\s*=\s*"""(.*?)"""', source, re.S)[1]
        self.db.execute("INSERT INTO Confirmation VALUES (?, ?, 1, 'DELETE_DOCUMENT', 1, 100, 7)", (self.tx, self.album))
        self.query("TOMBSTONE_ALBUM", 2, 7, 7, self.album, 1)
        self.db.execute("""INSERT INTO FileTransaction VALUES (?, 'DELETE_DOCUMENT', ?, 'COMMITTED',
                        NULL, NULL, NULL, NULL, NULL, zeroblob(90), 1, NULL, 7)""", (self.tx, self.album))
        self.assertEqual("METADATA_ONLY", self.db.execute(query).fetchone()[12])
        self.db.execute("UPDATE FileTransaction SET finalPath='synthetic unexpected locator' WHERE transactionId=?", (self.tx,))
        self.assertIsNone(self.db.execute(query).fetchone()[12])
