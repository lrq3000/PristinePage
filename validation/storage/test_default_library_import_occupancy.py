"""Check that exact scalar vacancy witnesses see private rows omitted by portable projection."""
from contextlib import closing
import re
import sqlite3
import unittest

from test_ocr_index import ROOT, exported


class DefaultLibraryImportVacancyTest(unittest.TestCase):
    def test_tombstoned_album_and_hidden_blob_locator_are_not_vacant(self):
        file = ROOT / "data/src/main/kotlin/app/pristinepage/data/library/RoomDefaultLibraryImport.kt"
        query, = re.findall(r'private const val PRIVATE_ID_OCCUPANCY = "(SELECT .+?)"', file.read_text(encoding="utf8"))
        query = query.replace(r"\$", "$")
        schema = {row["tableName"]: row for row in exported(8)}
        with closing(sqlite3.connect(":memory:")) as db:
            for name in ("Document", "SourceBlob"):
                table = schema[name]
                for statement in (table["createSql"], *(idx["createSql"] for idx in table["indices"])):
                    db.execute(statement.replace("${TABLE_NAME}", name))
            db.execute("INSERT INTO Document VALUES ('tombstone','Retired album',1,'DELETED',1,2,2)")
            db.execute("""INSERT INTO SourceBlob VALUES
                ('hidden','abcd',3,'image/png',1,1,'sources/other/original.bin','QUARANTINED',0,'txn',1)""")
            for table, key, reserved, fresh in (("Document", "documentId", "tombstone", "fresh"),
                    ("SourceBlob", "sourceBlobId", "hidden", "other"),
                    ("SourceBlob", "relativePath", "sources/other/original.bin", "sources/fresh/original.bin")):
                with self.subTest(table=table, key=key):
                    sql = query.replace("$table", table).replace("$key", key).replace("$parameters", "?,?")
                    self.assertEqual((1,), db.execute(sql, (fresh, reserved)).fetchone())
                    self.assertIsNone(db.execute(sql, (fresh, fresh)).fetchone())
