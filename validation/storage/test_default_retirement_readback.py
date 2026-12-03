"""Host control for selecting one genuine ingest separately from frozen export ownership."""

from base64 import b64encode
from hashlib import sha256
from pathlib import Path
from contextlib import closing
import shutil
import sqlite3
import subprocess
from tempfile import TemporaryDirectory
import unittest

import default_retirement_readback as retirement
from default_retirement_readback import custody_inventory, private_catalog
from make_library_folder_picker_fixture import make_fixture
from test_ingest_stage_reclaim import migrate


class DefaultRetirementReadbackTest(unittest.TestCase):
    def test_retirement_compares_a_private_v9_and_portable_v8_and_rejects_bad_identity(self):
        with TemporaryDirectory(prefix="retirement-versions-") as scratch:
            root = Path(scratch)
            make_fixture(root / "folder", with_scan=True)
            portable, = (root / "folder" / "catalogs").glob("*.sqlite")
            self.execute(portable, "BEGIN; UPDATE Page SET currentRecipeRevision=1; DELETE FROM RecipeRevision WHERE recipeRevision=2; COMMIT;")
            private_v9 = root / "default.db"
            shutil.copyfile(portable, private_v9)
            with closing(sqlite3.connect(private_v9)) as database:
                migrate(database)
                self.assertEqual(("wal",), database.execute("PRAGMA journal_mode=WAL").fetchone())
            self.assertEqual(b"\x02\x02", private_v9.read_bytes()[18:20])
            self.assertFalse(Path(str(private_v9) + "-wal").exists())
            self.assertTrue(retirement.verify_retirement_history(portable, private_v9, "invalid retirement pair"))
            with self.assertRaisesRegex(RuntimeError, "invalid retirement pair"):
                retirement.verify_retirement_history(portable, portable, "invalid retirement pair")
            wrong_identity = root / "wrong-identity.db"
            shutil.copyfile(private_v9, wrong_identity)
            self.execute(wrong_identity, "UPDATE room_master_table SET identity_hash='651bb494aea4ddf4c27c21a98d1289fb';")
            with self.assertRaisesRegex(RuntimeError, "invalid retirement pair"):
                retirement.verify_retirement_history(portable, wrong_identity, "invalid retirement pair")
            shutil.copyfile(portable, wrong_identity)
            self.execute(wrong_identity, "UPDATE room_master_table SET identity_hash='79c1f803c740ccd084ecb9a90a6141ce';")
            with self.assertRaisesRegex(RuntimeError, "invalid retirement pair"):
                retirement.verify_retirement_history(wrong_identity, private_v9, "invalid retirement pair")
            self.execute(wrong_identity, "PRAGMA user_version=9;")
            self.assertEqual(b"\x01\x01", wrong_identity.read_bytes()[18:20])
            with self.assertRaisesRegex(RuntimeError, "invalid retirement pair"):
                retirement.verify_retirement_history(wrong_identity, private_v9, "invalid retirement pair")
            shutil.copyfile(portable, wrong_identity)
            self.execute(wrong_identity, "PRAGMA journal_mode=WAL;")
            self.assertEqual(b"\x02\x02", wrong_identity.read_bytes()[18:20])
            with self.assertRaisesRegex(RuntimeError, "invalid retirement pair"):
                retirement.verify_retirement_history(wrong_identity, private_v9, "invalid retirement pair")

    def test_closed_catalog_copy_refuses_a_sidecar_arriving_during_readback(self):
        remote = "files/isolated/databases/pristinepage.db"
        body = b"closed synthetic catalog fixture"
        inventory = "pristinepage.db\n"

        def private(*command):
            nonlocal inventory
            if command[:1] == ("ls",):
                return inventory
            if command[:1] == ("stat",):
                return f"regular file:1:2:{len(body)}:3:3\n"
            if command == ("sha256sum", remote):
                return f"{sha256(body).hexdigest()}  {remote}\n"
            if command[:2] == ("sh", "-c"):
                inventory += "pristinepage.db-wal\n"
                return b64encode(body).decode("ascii")
            raise AssertionError(command)

        with TemporaryDirectory(prefix="retirement-sidecar-") as scratch:
            output = Path(scratch) / "private.sqlite"
            with self.assertRaisesRegex(RuntimeError, "retained private catalog changed"):
                private_catalog(private, remote, output)
            self.assertFalse(output.exists())
        self.assertFalse(Path(scratch).exists())

    def test_reads_ingest_and_separate_export_transaction_and_requires_the_owner(self):
        with TemporaryDirectory(prefix="default-retirement-readback-") as scratch:
            directory = Path(scratch)
            fixture = directory / "folder"
            make_fixture(fixture, with_scan=True)
            catalog, = (fixture / "catalogs").glob("*.sqlite")
            digest, extent = self.execute(catalog, "SELECT byteSha256,byteCount FROM SourceBlob;").split("|")
            self.execute(catalog, """
                INSERT INTO ImportSession
                  SELECT 'item',NULL,'ITEM',documentId,NULL,0,pageId,NULL,'COMMITTED','membership', 'ingest',0,1,NULL FROM Page;
                INSERT INTO FileTransaction VALUES
                  ('ingest','INGEST','item','COMMITTED',NULL,NULL,'ingest-seal',NULL,NULL,X'',1,NULL,0);
                UPDATE SourceBlob SET ingestTransactionId='ingest';
            """)
            (blob, tx, seal), export = custody_inventory(catalog, digest, int(extent), False)
            self.assertEqual(("ingest", "ingest-seal", None), (tx, seal, export))
            self.execute(catalog, """
                INSERT INTO ExportSnapshot
                  SELECT 'snapshot',documentId,documentRevision,'snapshot-hash',X'','PRIVATE_READY',0,1 FROM Document;
                INSERT INTO ExportPage
                  SELECT 'snapshot',0,p.pageId,s.sourceId,b.sourceBlobId,b.byteSha256,s.pixelSha256,s.width,s.height,
                    s.conversionFingerprint, r.recipeRevision,r.recipeSchemaVersion,r.canonicalRecipe,r.recipeSha256,
                    X'',X'','assets','renderer',1,1,1,1,'FAIL',NULL,NULL
                  FROM Page p JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId)
                  JOIN RecipeRevision r ON r.pageId=p.pageId AND r.recipeRevision=p.currentRecipeRevision;
                INSERT INTO ExportArtifact VALUES
                  ('artifact','snapshot',0,'image/jpeg','exports/snapshot/artifact.bin','artifact-hash',37,1,'verified','READY',0);
                INSERT INTO FileTransaction VALUES
                  ('export','EXPORT','assembly','COMMITTED',NULL,'exports/snapshot/artifact.bin','export-seal',NULL,NULL,X'',1,NULL,0);
                INSERT INTO SourceReference
                  SELECT 'EXPORT_PAGE','export-page-v1/snapshot/0',sourceId,0 FROM ExportPage;
            """)
            self.assertEqual(
                ((blob, "ingest", "ingest-seal"),
                 ("snapshot", "artifact", "artifact-hash", 37, "export", "export-seal")),
                custody_inventory(catalog, digest, int(extent), True),
            )
            self.execute(catalog, "DELETE FROM SourceReference WHERE ownerType='EXPORT_PAGE';")
            with self.assertRaisesRegex(RuntimeError, "frozen owner is missing"):
                custody_inventory(catalog, digest, int(extent), True)
        self.assertFalse(directory.exists())

    @staticmethod
    def execute(catalog, sql):
        return subprocess.run([shutil.which("sqlite3"), "-batch", "-bail", str(catalog)], input=sql, text=True,
                              capture_output=True, timeout=15, check=True).stdout.strip()


if __name__ == "__main__":
    unittest.main()
