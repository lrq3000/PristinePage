"""Host control for selecting one genuine ingest separately from frozen export ownership."""

from base64 import b64encode
from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

from default_retirement_readback import custody_inventory, private_catalog
from make_library_folder_picker_fixture import make_fixture


class DefaultRetirementReadbackTest(unittest.TestCase):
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
