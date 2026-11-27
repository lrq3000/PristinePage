import re
import sqlite3
import unittest
from contextlib import closing

from test_ocr_index import DB, exported


class DefaultImportReceiptDiscoveryTest(unittest.TestCase):
    def test_bounded_indexed_receipt_ids_exclude_unrelated_payloads_and_surface_malformed_known_rows(self):
        source = DB.parent / "library/RoomDefaultLibraryImport.kt"
        matches = re.findall(r'RETAINED_RECEIPT_IDS\s*=\s*"""(.*?)"""', source.read_text(encoding="utf-8"), re.S)
        self.assertEqual(1, len(matches), "Missing bounded Default import receipt ID discovery")
        query, = matches
        entity = next(e for e in exported(8) if e["tableName"] == "FileTransaction")
        first = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
        second = "aaaaaaaa-aaaa-4aaa-8aaa-000000000002"
        unrelated = "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute(entity["createSql"].replace("${TABLE_NAME}", "FileTransaction"))
            for index in entity["indices"]:
                db.execute(index["createSql"].replace("${TABLE_NAME}", "FileTransaction"))

            def put(tx, kind, owner, *, attempt=1):
                db.execute("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt)
                    VALUES(?,?,?,'COMMITTED',zeroblob(65536),?,0)""", (tx, kind, owner, attempt))

            put(first, "LIBRARY_IMPORT", first)
            put(second, "LIBRARY_IMPORT", second)
            put(unrelated, "INGEST", unrelated)
            put("not a canonical ID", "LIBRARY_IMPORT", "z")
            wrong_attempt = "aaaaaaaa-aaaa-4aaa-8aaa-000000000004"
            put(wrong_attempt, "LIBRARY_IMPORT", wrong_attempt, attempt=2)
            rows = db.execute(query, ("LIBRARY_IMPORT", 2))
            self.assertEqual(["transactionId"], [column[0] for column in rows.description])
            self.assertEqual([(first,), (second,)], rows.fetchall())
            self.assertEqual([(first,), (second,), ("",), ("",)], db.execute(query, ("LIBRARY_IMPORT", 4)).fetchall())
            plan = [row[3] for row in db.execute("EXPLAIN QUERY PLAN " + query, ("LIBRARY_IMPORT", 4))]
            self.assertTrue(any("index_FileTransaction_kind_ownerId_attempt" in row and "kind=?" in row for row in plan), plan)
            self.assertFalse(any("TEMP B-TREE" in row for row in plan), plan)

    def test_the_exact_receipt_query_distinguishes_missing_from_misbinding_without_projecting_payload(self):
        source = DB.parent / "library/RoomDefaultLibraryImport.kt"
        query, = re.findall(r'private fun hasReceipt\(.*?\n\s*sql\.query\("""(.*?)"""',
                            source.read_text(encoding="utf-8"), re.S)
        entity = next(e for e in exported(8) if e["tableName"] == "FileTransaction")
        operation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
        other = "aaaaaaaa-aaaa-4aaa-8aaa-000000000002"
        kind = "LIBRARY_IMPORT"
        receipt = b"fixed test receipt"
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute(entity["createSql"].replace("${TABLE_NAME}", "FileTransaction"))

            def observed(expected):
                result = db.execute(query, (kind, operation, expected, operation)).fetchall()
                return result

            self.assertEqual([], observed(receipt))
            db.execute("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt)
                VALUES(?,?,?,'COMMITTED',?,1,42)""", (operation, kind, operation, receipt))
            self.assertEqual([(1,)], observed(receipt))
            self.assertEqual([(0,)], observed(receipt[:-1] + b"!"))
            db.execute("UPDATE FileTransaction SET ownerId=?", (other,))
            self.assertEqual([(0,)], observed(receipt))
            db.execute("UPDATE FileTransaction SET ownerId=?,payload=CAST(payload AS TEXT)", (operation,))
            self.assertEqual([(0,)], observed(receipt))


if __name__ == "__main__":
    unittest.main()
