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
