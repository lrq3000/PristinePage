"""Execute the candidate's actual bounded projections against the exported v8 DDL."""
import hashlib
import json
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
SCHEMA = ROOT / "data/schemas/app.pristinepage.data.db.PristineDatabase/8.json"
QUERIES = ROOT / "data/src/main/kotlin/app/pristinepage/data/db/DefaultInventoryQueries.kt"


def load_projection(name):
    source = QUERIES.read_text(encoding="utf-8")
    return re.search(rf'const val {name} = """(.*?)"""', source, re.S)[1]


class DefaultInventorySqlTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory(prefix="pristinepage-inventory-sql-")
        self.addCleanup(self.check_teardown, Path(scratch.name))
        self.addCleanup(scratch.cleanup)
        self.database_file = Path(scratch.name) / "fixture.sqlite"
        self.db = sqlite3.connect(self.database_file)
        self.addCleanup(self.db.close)
        schema = json.loads(SCHEMA.read_text(encoding="utf-8"))["database"]
        for entity in schema["entities"]:
            table = entity["tableName"]
            if entity.get("ftsVersion") or table == "OcrResultFts":
                continue
            self.db.execute(entity["createSql"].replace("${TABLE_NAME}", table))
            for index in entity.get("indices", []):
                self.db.execute(index["createSql"].replace("${TABLE_NAME}", table))
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA user_version=8")

    def check_teardown(self, path):
        self.assertFalse(path.exists())

    def test_signed_keyset_includes_malformed_ids_without_materializing_them(self):
        self.db.executemany(
            """INSERT INTO SourceBlob(rowid, sourceBlobId, byteSha256, byteCount, mime,
                        encodedWidth, encodedHeight, relativePath, state, sourceCount,
                        ingestTransactionId, createdAt) VALUES(?, ?, ?, ?, 'image/png', 1, 1, ?, 'READY', 0, ?, 0)""",
            [
                (-(2**63), "", "a" * 64, 1, "wrong1", "t" * 36),
                (-2, sqlite3.Binary(b"a" * 36), "a" * 64, 1, "wrong2", "t" * 36),
                (-1, "a" * 36 + "\0" + "x" * 600_000, "a" * 64, 1, "wrong3", "t" * 36),
                (1, "a" * 36, "a" * 64, "invalid-count", "wrong4", "t" * 36),
            ],
        )
        projection = load_projection("SOURCE_PROJECTION")
        for where, args, expected in [
            ("ORDER BY rowid LIMIT 1", (), (-(2**63), None, 1)),
            ("WHERE rowid > ? ORDER BY rowid LIMIT 1", (-(2**63),), (-2, None, 1)),
            ("WHERE rowid > ? ORDER BY rowid LIMIT 1", (-2,), (-1, None, 1)),
            ("WHERE rowid > ? ORDER BY rowid LIMIT 1", (-1,), (1, "a" * 36, None)),
        ]:
            row = self.db.execute(f"{projection} {where}", args).fetchone()
            self.assertEqual(expected, (row["key"], row["id"], row["byteCount"]))

    def test_journal_projection_does_not_materialize_oversized_or_wrong_type_fields(self):
        self.db.execute(
            """INSERT INTO FileTransaction VALUES(?, 'INGEST', ?, 'COPYING', NULL, ?, NULL,
                        NULL, 'invalid-count', zeroblob(524289), 1, NULL, 0)""",
            ("t" * 36, sqlite3.Binary(b"j" * 36), "a\0" + "x" * 600_000),
        )
        row = self.db.execute(load_projection("JOURNAL_PROJECTION")).fetchone()
        self.assertIsNone(row["owner"])
        self.assertIsNone(row["target"])
        self.assertIsNone(row["payload"])
        self.assertEqual(0, row["validNullableFields"])

    def test_journal_target_lookup_charges_nonmatching_rows_to_the_keyset(self):
        target = "sources/00000000-0000-0000-0000-000000000001/original.bin"
        for key, kind, path in [(1, "SHARE_COPY", target), (2, "INGEST", "other"), (3, "INGEST", target)]:
            self.db.execute(
                """INSERT INTO FileTransaction(rowid, transactionId, kind, ownerId, state,
                       finalPath, payload, attempt, updatedAt) VALUES(?, ?, ?, ?, 'MOVED', ?, X'01', 1, 0)""",
                (key, str(key), kind, str(key), path),
            )
        query = load_projection("JOURNAL_TARGET_PROJECTION") + "WHERE rowid > ? ORDER BY rowid LIMIT 1"
        for after, expected in [(0, (1, 0)), (1, (2, 0)), (2, (3, 1))]:
            self.assertEqual(expected, tuple(self.db.execute(query, (target, after)).fetchone()))
        plan = list(self.db.execute("EXPLAIN QUERY PLAN " + query, (target, 0)))
        self.assertTrue(any("INTEGER PRIMARY KEY (rowid>?)" in step[3] for step in plan), plan)
        self.assertFalse(any("TEMP B-TREE" in step[3] for step in plan), plan)

    def test_journal_projection_does_not_scan_an_ocr_consent_bucket(self):
        tx = "t" * 36
        self.db.execute(
            """INSERT INTO FileTransaction VALUES(?, 'OCR_TEXT', ?, 'COPYING', NULL, NULL, NULL,
                        ?, 12, X'01', 1, NULL, 0)""",
            (tx, "a" * 36, "0" * 64),
        )
        query = load_projection("JOURNAL_PROJECTION") + " WHERE transactionId = ?"

        def steps():
            count = 0

            def progress():
                nonlocal count
                count += 1
                return 0

            self.db.set_progress_handler(progress, 1)
            try:
                self.assertIsNotNone(self.db.execute(query, (tx,)).fetchone())
            finally:
                self.db.set_progress_handler(None, 0)
            return count

        empty = steps()
        self.db.executemany(
            "INSERT INTO OcrTextPublication VALUES(?, ?, 'different-owner', ?, 12, 'EXPIRED', NULL, 0)",
            ((str(i), tx, "0" * 64) for i in range(1024)),
        )
        self.assertLessEqual(steps(), empty + 32)

    def test_committed_ingest_requires_source_capture_day_and_v3_filename(self):
        source_hash = "1" * 64
        pixel_hash = "2" * 64
        path = "sources/blob/original.bin"
        self.db.execute("INSERT INTO Document VALUES('album', 'Synthetic', 2, 'ACTIVE', 1, 1, NULL)")
        self.db.execute(
            "INSERT INTO SourceBlob VALUES('blob', ?, 3, 'image/png', 2, 1, ?, 'READY', 1, 'tx', 1)",
            (source_hash, path),
        )
        self.db.execute(
            "INSERT INTO Source VALUES('source', 'blob', ?, 1, 2, 6, 'fixture', NULL, 1, 'READY', 1)",
            (pixel_hash,),
        )
        self.db.execute("INSERT INTO Page VALUES('page', 'album', 'source', 1, 'REMOVED', NULL, 1, 1)")
        self.db.execute("INSERT INTO SourceCaptureDay VALUES('blob', ?, 123)", (source_hash,))
        self.db.execute("INSERT INTO LibraryScanName VALUES('page', 'album', 'Scan.png', 'scan.png')")
        projection = load_projection("COMMITTED_INGEST_PROJECTION")
        core = ("blob", "tx", source_hash, 3, "source", "page", "album")
        bindings = (*core, "image/png", 2, 1, 1, 2, 6, "fixture", None, pixel_hash, path, 123, "Scan.png", "scan.png", 1)
        # Execute the old seven-argument query too, so the baseline fails on the ownership assertion itself.
        def verify():
            return self.db.execute(projection, bindings if "LibraryScanName" in projection else core).fetchone()

        before = tuple(verify())
        self.assertEqual((1, 1, 1, 1), before)
        self.db.execute("UPDATE SourceBlob SET sourceCount = 2")
        self.assertNotEqual(before, tuple(verify()))
        for update in (
            "UPDATE Source SET exifOrientation = 1",
            "UPDATE SourceBlob SET relativePath = 'other'",
            "UPDATE SourceBlob SET sourceCount = 0",
            "UPDATE SourceBlob SET sourceCount = -1",
            "UPDATE SourceCaptureDay SET epochDay = 999",
            "UPDATE SourceCaptureDay SET byteSha256 = 'different'",
            "UPDATE LibraryScanName SET comparisonKey = 'wrong.png'",
        ):
            with self.subTest(update=update):
                self.db.execute("SAVEPOINT edit")
                try:
                    self.db.execute(update)
                    self.assertIsNone(verify())
                finally:
                    self.db.execute("ROLLBACK TO edit")
                    self.db.execute("RELEASE edit")

    def test_populated_v8_owner_joins_do_not_change_rows_or_database_bytes(self):
        self.db.execute("INSERT INTO Document VALUES('album', 'Synthetic', 2, 'ACTIVE', 1, 1, NULL)")
        self.db.execute("INSERT INTO AtelierDraft(draftId, stagingDocumentId, state, generation, step, createdAt) "
                        "VALUES('draft', 'album', 'ACQUIRING', 1, 0, 1)")
        self.db.execute("""INSERT INTO ImportSession VALUES('batch', NULL, 'BATCH', 'album', NULL, NULL, NULL, NULL,
                         'RESERVED', 'token', NULL, 1, 2, NULL)""")
        self.db.execute("""INSERT INTO ImportSession VALUES('item', 'batch', 'ITEM', 'album', NULL, 0, 'page', NULL,
                         'INGESTING', 'token', 'current', 1, 2, NULL)""")
        self.db.commit()
        before = (list(self.db.iterdump()), hashlib.sha256(self.database_file.read_bytes()).digest())
        query = load_projection("INGEST_OWNER_PROJECTION")
        self.assertIsNotNone(self.db.execute(query, ("item", "album", "page", "current", "COPYING")).fetchone())
        self.assertIsNone(self.db.execute(query, ("item", "album", "page", "old", "COPYING")).fetchone())
        self.assertIsNotNone(self.db.execute(query, ("item", "album", "page", "old", "QUARANTINED")).fetchone())
        self.assertIsNone(self.db.execute(query, ("item", "album", "page", "current", "COMMITTED")).fetchone())
        for name in ("SOURCE_PROJECTION", "RENDER_PROJECTION", "EXPORT_PROJECTION", "MASK_PROJECTION", "JOURNAL_PROJECTION"):
            self.db.execute(load_projection(name) + "ORDER BY rowid LIMIT 1").fetchone()
        self.assertEqual(before, (list(self.db.iterdump()), hashlib.sha256(self.database_file.read_bytes()).digest()))

    def test_committed_ingest_projects_current_batch_and_refuses_a_superseded_transaction(self):
        first = "00000000-0000-0000-0000-000000000001"
        second = "00000000-0000-0000-0000-000000000002"
        self.db.execute("INSERT INTO Document VALUES('album', 'Synthetic', 2, 'ACTIVE', 1, 1, NULL)")
        for batch in (first, second):
            self.db.execute("""INSERT INTO ImportSession VALUES(?, NULL, 'BATCH', 'album', NULL, NULL, NULL, NULL,
                             'COMMITTED', 'token', NULL, 1, 2, NULL)""", (batch,))
        self.db.execute("""INSERT INTO ImportSession VALUES('item', ?, 'ITEM', 'album', NULL, 0, 'page', NULL,
                         'COMMITTED', 'token', 'tx', 1, 2, NULL)""", (first,))
        query = load_projection("INGEST_OWNER_PROJECTION")
        args = ("item", "album", "page", "tx", "COMMITTED")
        self.assertEqual(first, self.db.execute(query, args).fetchone()[0])
        self.db.execute("UPDATE ImportSession SET parentSessionId = ? WHERE sessionId = 'item'", (second,))
        self.assertEqual(second, self.db.execute(query, args).fetchone()[0])
        self.db.execute("UPDATE ImportSession SET transactionId = 'successor' WHERE sessionId = 'item'")
        self.assertIsNone(self.db.execute(query, args).fetchone())

    def test_terminal_producer_execution_attempt_and_generation_are_independent(self):
        key = "ingest-v1:item:1"
        self.db.execute("""INSERT INTO Job VALUES('job', 'RECONCILE', ?, ?, NULL, NULL, X'01',
                         'SUCCEEDED', 3, NULL, NULL, 7, NULL, NULL, 1, 2)""", (key, "a" * 64))
        query = load_projection("PRODUCER_PROJECTION") + " WHERE idempotenceKey = ?"
        witness = self.db.execute(query, (key,)).fetchone()
        self.assertEqual((3, 7), (witness["executionAttempt"], witness["leaseGeneration"]))
        self.db.execute("UPDATE Job SET leaseGeneration = 8 WHERE idempotenceKey = ?", (key,))
        self.assertEqual(8, self.db.execute(query, (key,)).fetchone()["leaseGeneration"])
