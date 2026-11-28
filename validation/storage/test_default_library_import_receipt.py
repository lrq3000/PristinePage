"""Execute the private Default Import receipt predicate against the exported Room table."""
from contextlib import closing
import re
import sqlite3
import unittest

from test_ocr_index import ROOT, exported


class DefaultLibraryImportReceiptTest(unittest.TestCase):
    def test_two_imports_at_the_same_activation_have_independent_receipt_owners(self):
        table, = (row for row in exported(8) if row["tableName"] == "FileTransaction")
        owner, = re.findall(r'FileTransactionRow\(binding\.operationId, KIND,\s*binding\.([.\w]+),',
                            (ROOT / "data/src/main/kotlin/app/pristinepage/data/library/RoomDefaultLibraryImport.kt").read_text(encoding="utf8"))
        with closing(sqlite3.connect(":memory:")) as db:
            for ddl in (table["createSql"], *(entry["createSql"] for entry in table["indices"])):
                db.execute(ddl.replace("${TABLE_NAME}", "FileTransaction"))
            for op in ("first", "second"):
                binding = {"operationId": op, "issuedAt.libraryId": "same-library"}
                db.execute("INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt) VALUES(?,?,?,?,?,1,0)",
                           (op, "LIBRARY_IMPORT", binding[owner], "COMMITTED", op.encode("ascii")))
            self.assertEqual([("first",), ("second",)],
                             db.execute("SELECT ownerId FROM FileTransaction ORDER BY transactionId").fetchall())

    def test_only_the_exact_well_typed_terminal_receipt_confirms_the_operation(self):
        source = ROOT / "data/src/main/kotlin/app/pristinepage/data/library/RoomDefaultLibraryImport.kt"
        query, = re.findall(r'sql\.query\("""(SELECT kind=\?.*?FROM FileTransaction WHERE transactionId=\?)"""',
                            source.read_text(encoding="utf8"), re.S)
        table, = (row for row in exported(8) if row["tableName"] == "FileTransaction")
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute(table["createSql"].replace("${TABLE_NAME}", "FileTransaction"))
            operation = "11111111-1111-4111-8111-111111111111"
            owner = "22222222-2222-4222-8222-222222222222"
            proof = b"private canonical receipt bytes"
            args = ("LIBRARY_IMPORT", owner, proof, operation)
            self.assertIsNone(db.execute(query, args).fetchone())
            seed = (operation, "LIBRARY_IMPORT", owner, "COMMITTED", None, None, None, None, None, proof, 1, None, 0)
            db.execute("INSERT INTO FileTransaction VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", seed)
            self.assertEqual((1,), db.execute(query, args).fetchone())
            cases = {"kind": "INGEST", "ownerId": "other", "state": "MOVED", "attempt": 2,
                     "stagingPath": "", "finalPath": "", "sealSha256": "f" * 64, "errorCode": "",
                     "expectedByteSha256": "a" * 64, "expectedByteCount": 1, "payload": proof.decode("ascii")}
            for column, value in cases.items():
                with self.subTest(column=column):
                    db.execute("SAVEPOINT malformed")
                    try:
                        db.execute(f"UPDATE FileTransaction SET {column}=? WHERE transactionId=?", (value, operation))
                        self.assertEqual((0,), db.execute(query, args).fetchone())
                    finally:
                        db.execute("ROLLBACK TO malformed")
                        db.execute("RELEASE malformed")
            self.assertEqual((0,), db.execute(query, (*args[:2], proof + b"\0", operation)).fetchone())
