"""Use original v1 exported Room tables and the app's exact additive migration SQL."""

from pathlib import Path
import re
import json
from uuid import UUID
import sqlite3
import unittest

import test_room_schema


ROOT = Path(__file__).resolve().parents[2]
DB = ROOT / "data/src/main/kotlin/app/pristinepage/data/db"
LIBRARY = DB.parent / "library"


def migrate(db):
    migration = DB / "AtelierDraftMigration.kt"
    if not migration.is_file():
        raise AssertionError("The Atelier staging migration is absent")
    statements = re.findall(r'db\.execSQL\("""(.*?)"""\)', migration.read_text(encoding="utf-8"), re.S)
    if not statements:
        raise AssertionError("No testable actual migration DDL")
    with db:
        for statement in statements:
            db.execute(statement)


class AtelierStageSchemaTest(unittest.TestCase):
    def setUp(self):
        self.fixture = test_room_schema.RoomSchemaTest()
        self.db = self.fixture.open_schema()
        self.addCleanup(self.fixture.doCleanups)

    def test_additive_migration_keeps_original_bindings_recipes_and_pending_batch(self):
        self.fixture.seed_source(self.db)
        with self.db:
            self.fixture.insert_page(self.db)
            self.db.execute("INSERT INTO SourceReference VALUES ('PAGE','page','source',0)")
            self.db.execute("""INSERT INTO ImportSession(sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt)
                VALUES ('batch','BATCH','doc','WAITING_SELECTION',?,0,10)""", ("b" * 64,))
        tables = ("Document", "Source", "SourceBlob", "Page", "RecipeRevision", "SourceReference", "ImportSession")
        before = {table: self.db.execute(f"SELECT * FROM {table}").fetchall() for table in tables}
        migrate(self.db)
        self.assertEqual(before, {table: self.db.execute(f"SELECT * FROM {table}").fetchall() for table in tables})
        self.assertEqual([], self.db.execute("SELECT * FROM AtelierDraft").fetchall())
        self.assertEqual([], self.db.execute("PRAGMA foreign_key_check").fetchall())

    def test_staging_documents_are_unique_and_must_exist(self):
        migrate(self.db)
        values = lambda i: (str(UUID(int=i)), str(UUID(int=1)), None, None, "ACQUIRING", 1, 0, None, None, 0)
        insert = """INSERT INTO AtelierDraft
            (draftId,stagingDocumentId,targetDocumentId,targetRevision,state,generation,step,selectedPageId,committedDocumentId,createdAt)
            VALUES (?,?,?,?,?,?,?,?,?,?)"""
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.db.execute(insert, values(2))
        with self.db:
            self.db.execute("INSERT INTO Document VALUES (?,'Scan',1,'ACTIVE',0,0,NULL)", (str(UUID(int=1)),))
            self.db.execute(insert, values(2))
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.db.execute(insert, values(3))

    def test_late_ingest_is_refused_after_freeze_and_for_a_previous_batch_after_reopen(self):
        migrate(self.db)
        self.db.execute("INSERT INTO Document VALUES ('stage','Scan',1,'ACTIVE',0,0,NULL)")
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt,activeBatchId)
            VALUES ('draft','stage','ACQUIRING',1,0,0,'first')""")
        source = (DB / "AtelierDraftDao.kt").read_text(encoding="utf-8")
        hidden = re.search(r'HIDDEN_ATELIER_DOCUMENT = """(.*?)"""', source, re.S)[1]
        sql = next(q for q in re.findall(r'@Query\("""(.*?)"""\)', source, re.S) if "AND NOT EXISTS" in q)
        sql = sql.replace("$HIDDEN_ATELIER_DOCUMENT", hidden)
        refused = lambda batch: self.db.execute(sql, {"id": "stage", "batchId": batch}).fetchone()[0]
        self.assertEqual(0, refused("first"))
        self.db.execute("UPDATE AtelierDraft SET state='EDITING', generation=2, activeBatchId=NULL")
        self.assertEqual(1, refused("first"))
        self.db.execute("UPDATE AtelierDraft SET state='ACQUIRING', generation=3, activeBatchId='second'")
        self.assertEqual(1, refused("first"))
        self.assertEqual(0, refused("second"))

    def test_empty_discarded_selected_draft_does_not_block_exact_terminal_receipt(self):
        migrate(self.db)
        source = (LIBRARY / "SelectedAtelierDraftSettlement.kt").read_text(encoding="utf-8")
        bindings = (LIBRARY / "SelectedAtelierDraftBindings.kt").read_text(encoding="utf-8")
        limit = int(re.search(r"const val MAX_DRAFTS = (\d+)", bindings)[1])
        admitted = re.search(r'private const val ADMITTED_ABANDONED_DRAFT =\s*"""(.*?)"""', source, re.S)[1]
        query = re.search(r'private fun readTerminalDraftIds.*?database.rawQuery\("""(.*?)"""', source, re.S)[1]
        query = query.replace("${ADMITTED_ABANDONED_DRAFT}", admitted).replace("${maxDrafts + 1}", str(limit + 1))
        completed, discarded, published, empty, batch = (str(UUID(int=index)) for index in range(1, 6))
        for album in (published, empty):
            self.db.execute("INSERT INTO Document VALUES (?,'Synthetic',1,'ACTIVE',0,0,NULL)", (album,))
        self.db.execute("""INSERT INTO AtelierDraft
            (draftId,stagingDocumentId,state,generation,step,createdAt,committedDocumentId,receiptPageIds)
            VALUES (?,?,'COMMITTED',4,2,0,?,'receipt')""", (completed, published, published))
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
            VALUES (?,?,'ABANDONED',2,0,0)""", (discarded, empty))
        self.assertEqual({(completed, published), (discarded, empty)}, set(self.db.execute(query, (completed,))))
        self.db.execute("UPDATE AtelierDraft SET activeBatchId=? WHERE draftId=?", (batch, discarded))
        self.assertEqual({(completed, published), (None, empty)}, set(self.db.execute(query, (completed,))))

    def test_non_empty_abandoned_draft_keeps_its_exact_committed_import_terminal(self):
        migrate(self.db)
        source = (LIBRARY / "SelectedAtelierDraftSettlement.kt").read_text(encoding="utf-8")
        bindings = (LIBRARY / "SelectedAtelierDraftBindings.kt").read_text(encoding="utf-8")
        limit = int(re.search(r"const val MAX_DRAFTS = (\d+)", bindings)[1])
        admitted = re.search(r'private const val ADMITTED_ABANDONED_DRAFT =\s*"""(.*?)"""', source, re.S)[1]
        terminal = re.search(r'private fun readTerminalDraftIds.*?database.rawQuery\("""(.*?)"""', source, re.S)[1]
        terminal = terminal.replace("${ADMITTED_ABANDONED_DRAFT}", admitted).replace("${maxDrafts + 1}", str(limit + 1))
        completed, discarded, published, abandoned = (str(UUID(int=index)) for index in range(1, 5))
        published_page, abandoned_page, published_blob, abandoned_blob = (str(UUID(int=index)) for index in range(5, 9))
        published_source, abandoned_source, published_tx, abandoned_tx = (str(UUID(int=index)) for index in range(9, 13))
        published_item, abandoned_item, published_batch, abandoned_batch = (str(UUID(int=index)) for index in range(13, 17))
        self.seed_committed_import(published, published_page, published_source, published_blob, published_tx, published_item, published_batch, "a")
        self.seed_committed_import(abandoned, abandoned_page, abandoned_source, abandoned_blob, abandoned_tx, abandoned_item, abandoned_batch, "b")
        self.db.execute("""INSERT INTO AtelierDraft
            (draftId,stagingDocumentId,state,generation,step,createdAt,committedDocumentId,receiptPageIds)
            VALUES (?,?,'COMMITTED',4,2,0,?,'receipt')""", (completed, published, published))
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
            VALUES (?,?,'ABANDONED',3,2,0)""", (discarded, abandoned))
        self.assertEqual({(completed, published), (discarded, abandoned)}, set(self.db.execute(terminal, (completed,))))
        self.assertIsNone(self.terminal_session_refusal(published), "A retained committed import is not a pending session")
        self.assertEqual(
            {(published, published_page, published_tx, published_blob), (abandoned, abandoned_page, abandoned_tx, abandoned_blob)},
            {(row[0], row[1], row[2], row[3]) for row in self.terminal_import_rows(published) if row[7] == 1},
        )
        self.db.execute("UPDATE AtelierDraft SET activeBatchId=? WHERE draftId=?", (abandoned_batch, discarded))
        self.assertEqual({(completed, published), (None, abandoned)}, set(self.db.execute(terminal, (completed,))))
        self.assertIsNotNone(self.terminal_session_refusal(published), "An abandoned writer must not pass as terminal")
        self.assertEqual({(published, published_page, published_tx, published_blob)},
            {(row[0], row[1], row[2], row[3]) for row in self.terminal_import_rows(published) if row[7] == 1})

    def test_committed_batch_needs_a_committed_item(self):
        document, _, _, _, _, _, _ = self.seed_terminal_import()
        self.db.execute("""INSERT INTO ImportSession
            (sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt)
            VALUES (?,'BATCH',?,'COMMITTED',?,0,10)""", (str(UUID(int=20)), document, "d" * 64))
        self.assertEqual([1], [row[7] for row in self.terminal_import_rows(document)])
        self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_committed_item_needs_its_own_transaction_and_page_evidence(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        self.db.execute("""INSERT INTO ImportSession
            (sessionId,parentSessionId,kind,documentId,selectionOrdinal,plannedPageId,state,expectedMembershipToken,transactionId,createdAt,expiresAt)
            VALUES (?,?,'ITEM',?,1,?,'COMMITTED',?,?,0,10)""",
            (str(UUID(int=18)), batch, document, str(UUID(int=19)), "f" * 64, str(UUID(int=20))))
        self.assertEqual([1], [row[7] for row in self.terminal_import_rows(document)])
        self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_committed_item_needs_a_same_document_batch(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        abandoned = str(UUID(int=20))
        self.db.execute("INSERT INTO Document VALUES (?,'Synthetic',1,'ACTIVE',0,0,NULL)", (abandoned,))
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
            VALUES (?,?,'ABANDONED',2,0,0)""", (str(UUID(int=21)), abandoned))
        self.db.execute("UPDATE ImportSession SET documentId=? WHERE sessionId=?", (abandoned, batch))
        self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_canceled_item_with_a_dangling_transaction_is_refused(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        self.insert_canceled_sibling(document, batch)
        self.db.execute("UPDATE ImportSession SET transactionId=? WHERE kind='ITEM' AND state='CANCELED'",
                        (str(UUID(int=20)),))
        self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_canceled_item_requires_a_canonical_reserved_page_id(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        self.insert_canceled_sibling(document, batch)
        for invalid in ("x" * 36, "abcd0000-0000-0000-0000-00000000000F", "abcd-000-0000-0000-0000-00000000000f"):
            with self.subTest(planned=invalid):
                self.db.execute("UPDATE ImportSession SET plannedPageId=? WHERE kind='ITEM' AND state='CANCELED'", (invalid,))
                self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_canceled_item_cannot_retain_a_provider_reference_or_a_page(self):
        document, _, source, _, _, _, batch = self.seed_terminal_import()
        self.insert_canceled_sibling(document, batch)
        with self.subTest(retained="provider reference"):
            self.db.execute("UPDATE ImportSession SET uriText='content://synthetic/pending' WHERE kind='ITEM' AND state='CANCELED'")
            self.assertIsNotNone(self.terminal_session_refusal(document))
        self.db.execute("UPDATE ImportSession SET uriText=NULL WHERE kind='ITEM' AND state='CANCELED'")
        with self.subTest(retained="page"):
            page = str(UUID(int=19))
            self.db.execute("INSERT INTO Page VALUES (?,?,?,1,'ACTIVE',1,NULL,0)", (page, document, source))
            self.db.execute("INSERT INTO RecipeRevision VALUES (?,1,?,1,?,?,NULL,0)", (page, source, b"recipe", "c" * 64))
            self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_contiguous_integer_reservation_ordinals_are_required(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        self.insert_canceled_sibling(document, batch)
        for ordinal in (None, -1, 1.5, 2, 8):
            with self.subTest(ordinal=ordinal):
                self.db.execute("UPDATE ImportSession SET selectionOrdinal=? WHERE kind='ITEM' AND state='CANCELED'", (ordinal,))
                self.assertIsNotNone(self.terminal_session_refusal(document))

    def test_batch_has_no_item_fields_and_retains_only_a_selection_token(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        for field, value in (("plannedPageId", str(UUID(int=20))), ("selectionOrdinal", 0),
                             ("parentSessionId", batch), ("transactionId", str(UUID(int=21))),
                             ("uriText", "content://synthetic/batch")):
            with self.subTest(field=field):
                self.db.execute(f"UPDATE ImportSession SET {field}=? WHERE sessionId=?", (value, batch))
                refusal = self.terminal_session_refusal(document)
                self.db.execute(f"UPDATE ImportSession SET {field}=NULL WHERE sessionId=?", (batch,))
                self.assertIsNotNone(refusal)

    def test_a_purported_committed_retry_is_not_admitted(self):
        document, _, _, _, transaction, _, _ = self.seed_terminal_import()
        self.db.execute("UPDATE FileTransaction SET attempt=2 WHERE transactionId=?", (transaction,))
        self.assertEqual([0], [row[7] for row in self.terminal_import_rows(document)])

    def test_committed_byte_counts_cannot_be_narrowed_from_fractional_values(self):
        document, _, _, blob, transaction, _, _ = self.seed_terminal_import()
        self.db.execute("UPDATE SourceBlob SET byteCount=4.5 WHERE sourceBlobId=?", (blob,))
        self.db.execute("UPDATE FileTransaction SET expectedByteCount=4.5 WHERE transactionId=?", (transaction,))
        self.assertEqual([0], [row[7] for row in self.terminal_import_rows(document)])

    def test_empty_canceled_batch_and_mixed_canceled_batch_are_terminal(self):
        document, _, _, _, _, _, batch = self.seed_terminal_import()
        self.db.execute("UPDATE ImportSession SET state='CANCELED',errorCode='CANCELED',uriText=? WHERE sessionId=?",
                        ("photo-selection-v1:" + "a" * 64, batch))
        self.insert_canceled_sibling(document, batch)
        self.db.execute("""INSERT INTO ImportSession
            (sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt,errorCode)
            VALUES (?,'BATCH',?,'CANCELED',?,0,10,'CANCELED')""",
            (str(UUID(int=20)), document, "b" * 64))
        self.assertIsNone(self.terminal_session_refusal(document))
        self.assertEqual([1], [row[7] for row in self.terminal_import_rows(document)])

    def test_parent_empty_only_predicate_rejected_the_retained_non_empty_draft(self):
        migrate(self.db)
        completed, discarded, published, retained = (str(UUID(int=index)) for index in range(1, 5))
        self.seed_committed_import(published, str(UUID(int=5)), str(UUID(int=6)), str(UUID(int=7)),
                                   str(UUID(int=8)), str(UUID(int=9)), str(UUID(int=10)), "a")
        self.seed_committed_import(retained, str(UUID(int=11)), str(UUID(int=12)), str(UUID(int=13)),
                                   str(UUID(int=14)), str(UUID(int=15)), str(UUID(int=16)), "b")
        self.db.execute("""INSERT INTO AtelierDraft
            (draftId,stagingDocumentId,state,generation,step,createdAt,committedDocumentId,receiptPageIds)
            VALUES (?,?,'COMMITTED',4,2,0,?,'receipt')""", (completed, published, published))
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
            VALUES (?,?,'ABANDONED',3,2,0)""", (discarded, retained))
        parent = """SELECT CASE WHEN typeof(draftId)='text' AND length(CAST(draftId AS BLOB))=36 AND
            (draftId IS ? OR (state='ABANDONED' AND activeBatchId IS NULL AND committedDocumentId IS NULL AND receiptPageIds IS NULL
                AND targetDocumentId IS NULL AND targetRevision IS NULL
                AND NOT EXISTS (SELECT 1 FROM Page WHERE documentId IS d.stagingDocumentId)
                AND NOT EXISTS (SELECT 1 FROM ImportSession WHERE documentId IS d.stagingDocumentId)))
            THEN draftId END FROM AtelierDraft d LIMIT 9"""
        observed = list(self.db.execute(parent, (completed,)))
        self.assertIn((completed,), observed)
        self.assertNotIn((discarded,), observed, "The parent predicate must reject the retained non-empty draft")
        self.assertIn((None,), observed)

    def test_quarantined_retry_transaction_is_not_admitted(self):
        migrate(self.db)
        document, page, source, blob = (str(UUID(int=index)) for index in range(1, 5))
        transaction, item, batch = (str(UUID(int=index)) for index in range(5, 8))
        retry = str(UUID(int=8))
        self.seed_committed_import(document, page, source, blob, transaction, item, batch, "a")
        self.db.execute("""INSERT INTO FileTransaction
            (transactionId,kind,ownerId,state,stagingPath,finalPath,sealSha256,expectedByteSha256,expectedByteCount,
             payload,attempt,errorCode,updatedAt)
            VALUES (?,'INGEST',?,'QUARANTINED',?,?,?,NULL,NULL,X'01',2,'INTEGRITY_FAILED',0)""",
            (retry, item, "staging/" + retry + "/original.part", "sources/" + blob + "/original.bin", "e" * 64))
        rows = self.terminal_import_rows(document)
        self.assertEqual(1, sum(1 for row in rows if row[7] == 1), "Only the committed import is admitted")
        self.assertEqual(1, sum(1 for row in rows if row[7] == 0), "A quarantined retry must not pass the CASE")

    def terminal_query(self, query_marker):
        source = (LIBRARY / "SelectedAtelierDraftSettlement.kt").read_text(encoding="utf-8")
        bindings = (LIBRARY / "SelectedAtelierDraftBindings.kt").read_text(encoding="utf-8")
        repository = (LIBRARY.parent / "repository/RoomAtelierDrafts.kt").read_text(encoding="utf-8")
        drafts = int(re.search(r"const val MAX_DRAFTS = (\d+)", bindings)[1])
        items = int(re.search(r"const val MAX_ITEMS_PER_DRAFT = (\d+)", repository)[1])
        admitted = re.search(r'private const val ADMITTED_ABANDONED_DRAFT =\s*"""(.*?)"""', source, re.S)[1]
        query = next(q for q in re.findall(r'database.rawQuery\("""(.*?)"""', source, re.S) if query_marker in q)
        return (query.replace("${ADMITTED_ABANDONED_DRAFT}", admitted)
                .replace("$TERMINAL_IMPORT_LOOKAHEAD", str(drafts * items + 1))
                .replace("${RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT}", str(items)))

    def terminal_session_refusal(self, document):
        return self.db.execute(self.terminal_query("FROM Job"), (document,)).fetchone()

    def terminal_import_rows(self, document):
        return list(self.db.execute(self.terminal_query("FROM FileTransaction t LEFT JOIN"), (document,)))

    def seed_terminal_import(self):
        migrate(self.db)
        ids = tuple(str(UUID(int=index)) for index in range(1, 8))
        self.seed_committed_import(*ids, "a")
        return ids

    def insert_canceled_sibling(self, document, batch):
        self.db.execute("""INSERT INTO ImportSession
            (sessionId,parentSessionId,kind,documentId,selectionOrdinal,plannedPageId,state,expectedMembershipToken,createdAt,expiresAt,errorCode)
            VALUES (?,?,'ITEM',?,1,?,'CANCELED',?,0,10,'CANCELED')""",
            (str(UUID(int=18)), batch, document, str(UUID(int=19)), "f" * 64))

    def seed_committed_import(self, document, page, source, blob, transaction, item, batch, digest):
        sha = digest * 64
        self.db.execute("INSERT INTO Document VALUES (?,'Synthetic',1,'ACTIVE',0,0,NULL)", (document,))
        self.db.execute("""INSERT INTO SourceBlob VALUES (?,?,4,'image/png',3,2,?,'READY',1,?,0)""",
            (blob, sha, "sources/" + blob + "/original.bin", transaction))
        self.db.execute("""INSERT INTO Source VALUES (?,?,?,3,2,1,'srgb-v1',NULL,1,'READY',0)""", (source, blob, sha))
        self.db.execute("INSERT INTO Page VALUES (?,?,?,1,'ACTIVE',0,NULL,0)", (page, document, source))
        self.db.execute("INSERT INTO RecipeRevision VALUES (?,1,?,1,?,?,NULL,0)", (page, source, b"recipe", "c" * 64))
        self.db.execute("""INSERT INTO ImportSession
            (sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt)
            VALUES (?,'BATCH',?,'COMMITTED',?,0,10)""", (batch, document, "d" * 64))
        self.db.execute("""INSERT INTO ImportSession
            (sessionId,parentSessionId,kind,documentId,anchorPageId,selectionOrdinal,plannedPageId,uriText,state,
             expectedMembershipToken,transactionId,createdAt,expiresAt,errorCode)
             VALUES (?,?,'ITEM',?,NULL,0,?,NULL,'COMMITTED',?,?,0,10,NULL)""",
             (item, batch, document, page, "f" * 64, transaction))
        self.db.execute("""INSERT INTO FileTransaction
            (transactionId,kind,ownerId,state,stagingPath,finalPath,sealSha256,expectedByteSha256,expectedByteCount,
             payload,attempt,errorCode,updatedAt)
            VALUES (?,'INGEST',?,'COMMITTED',?,?,?,?,4,X'01',1,NULL,0)""",
            (transaction, item, "staging/" + transaction + "/original.part",
             "sources/" + blob + "/original.bin", "e" * 64, sha))

    def test_room_exported_v2_and_v1_migration_have_equivalent_staging_layout(self):
        migrate(self.db)
        # SCHEMAS names the exported-schema directory; version 2 is the staging layout this fixture migrates to.
        exported = test_room_schema.SCHEMAS / "2.json"
        entity = next(e for e in json.loads(exported.read_text(encoding="utf-8"))["database"]["entities"] if e["tableName"] == "AtelierDraft")
        with sqlite3.connect(":memory:") as generated:
            generated.execute(entity["createSql"].replace("${TABLE_NAME}", "AtelierDraft"))
            for index in entity["indices"]:
                generated.execute(index["createSql"].replace("${TABLE_NAME}", "AtelierDraft"))
            for pragma in ("table_info", "foreign_key_list", "index_list"):
                self.assertEqual(
                    self.db.execute(f"PRAGMA {pragma}(AtelierDraft)").fetchall(),
                    generated.execute(f"PRAGMA {pragma}(AtelierDraft)").fetchall(),
                )

    def test_copy_attempt_count_keeps_retired_and_partial_owners_charged(self):
        migrate(self.db)
        self.db.executemany("INSERT INTO Document VALUES (?,'Scan',1,'ACTIVE',0,0,NULL)", [("stage",), ("unrelated",)])
        self.db.executemany("""INSERT INTO ImportSession
            (sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt) VALUES (?,?,?,'INGESTING',?,0,10)""",
            [(owner, kind, album, "a" * 64) for owner, kind, album in
             [("one", "ITEM", "stage"), ("two", "ITEM", "stage"), ("elsewhere", "ITEM", "unrelated"), ("batch", "BATCH", "stage")]])
        self.db.executemany("""INSERT INTO FileTransaction
            (transactionId,kind,ownerId,state,payload,attempt,updatedAt) VALUES (?,?,?,?,X'01',?,0)""",
            [("a", "INGEST", "one", "QUARANTINED", 1), ("b", "INGEST", "one", "RETRYABLE", 2),
             ("c", "INGEST", "two", "CANCELED", 1), ("d", "INGEST", "elsewhere", "COPYING", 1),
             ("e", "EXPORT", "one", "COPYING", 1), ("f", "INGEST", "batch", "COPYING", 1)])
        source = (DB / "AtelierDraftDao.kt").read_text(encoding="utf-8")
        query = re.search(r'@Query\("""([^"]+)"""\)\s*abstract fun retainedCopyAttempts', source)
        self.assertIsNotNone(query, "No registered SQLite attempt-count query")
        self.assertEqual((3,), self.db.execute(query[1], {"id": "stage"}).fetchone())
        self.assertEqual((1,), self.db.execute(query[1], {"id": "unrelated"}).fetchone())

    def test_only_the_frozen_generation_resolves_a_document_for_draft_editing(self):
        migrate(self.db)
        document = str(UUID(int=1))
        self.db.execute("INSERT INTO Document VALUES (?,'Scan',1,'ACTIVE',0,0,NULL)", (document,))
        self.db.execute("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
            VALUES ('draft',?,'EDITING',4,1,0)""", (document,))
        source = (DB / "AtelierDraftDao.kt").read_text(encoding="utf-8")
        query = re.search(r'@Query\("""([^"]+)"""\)\s*abstract fun editingDocument', source)
        self.assertIsNotNone(query, "No registered draft-generation editing query")
        resolve = lambda owner, generation: self.db.execute(query[1], {"id": owner, "generation": generation}).fetchone()
        self.assertEqual((document,), resolve("draft", 4))
        self.assertIsNone(resolve("draft", 3))
        self.assertIsNone(resolve("other", 4))
        self.db.execute("UPDATE AtelierDraft SET state='ACQUIRING',generation=5")
        self.assertIsNone(resolve("draft", 5))
        self.db.execute("UPDATE AtelierDraft SET state='EDITING',generation=6")
        self.assertEqual((document,), resolve("draft", 6))
        self.assertIsNone(resolve("draft", 4))

    def test_publication_requires_exact_page_and_recipe_source_owners(self):
        migrate(self.db)
        self.fixture.seed_source(self.db)
        self.fixture.insert_page(self.db)
        source = (DB / "AtelierDraftDao.kt").read_text(encoding="utf-8")
        query = re.search(r'@Query\("""([^"]+)"""\)\s*abstract fun publicationHasPins', source)
        self.assertIsNotNone(query, "No registered exact publication ownership query")
        def has_pins():
            return self.db.execute(query[1], {"source": "source", "page": "page", "history": "recipe-v1/page/1"}).fetchone()[0]
        self.assertEqual(0, has_pins())
        self.db.execute("INSERT INTO SourceReference VALUES ('PAGE','page','source',0)")
        self.db.execute("INSERT INTO SourceReference VALUES ('RECIPE_HISTORY','recipe-v1/page/2','source',0)")
        self.assertEqual(0, has_pins())
        self.db.execute("INSERT INTO SourceReference VALUES ('RECIPE_HISTORY','recipe-v1/page/1','source',0)")
        self.assertEqual(1, has_pins())

    def test_receipt_guard_rejects_a_non_integer_generation_before_room_can_narrow_it(self):
        migrate(self.db)
        document, draft = (str(UUID(int=i)) for i in (1, 2))
        self.db.execute("INSERT INTO Document VALUES (?,'Scan',1,'ACTIVE',0,0,NULL)", (document,))
        self.db.execute("""INSERT INTO AtelierDraft
            (draftId,stagingDocumentId,state,generation,step,createdAt,committedDocumentId,receiptPageIds)
            VALUES (?,?,'COMMITTED',5,2,0,?,'receipt')""", (draft, document, document))
        source = (DB / "AtelierDraftDao.kt").read_text(encoding="utf-8")
        query = re.search(r'@Query\("""([^"]+)"""\)\s*abstract fun publicationReceiptIsBounded', source)
        self.assertIsNotNone(query)
        bounded = lambda: self.db.execute(query[1], {"id": draft, "limit": 1400}).fetchone()[0]
        self.assertEqual(1, bounded())
        self.db.execute("UPDATE AtelierDraft SET generation=5.25")
        self.assertEqual(0, bounded())

    def test_retention_budget_charges_copy_attempts_across_drafts_not_draft_rows(self):
        migrate(self.db)
        source = (DB / "AtelierDraftDao.kt").read_text(encoding="utf-8")
        query = re.search(r'@Query\("""([^"]+)"""\)\s*abstract fun retainedStagingCopyAttempts', source)
        self.assertIsNotNone(query)
        count = lambda limit=16: self.db.execute(query[1], {"limit": limit}).fetchone()[0]
        self.db.execute("INSERT INTO Document VALUES ('stage','Scan',1,'ACTIVE',0,0,NULL)")
        self.db.execute("""INSERT INTO AtelierDraft(draftId,stagingDocumentId,state,generation,step,createdAt)
             VALUES ('draft','stage','ACQUIRING',1,0,0)""")
        self.assertEqual(0, count(), "An empty active draft owns no copy")
        self.db.execute("UPDATE AtelierDraft SET state='ABANDONED'")
        self.assertEqual(0, count())
        self.db.execute("""INSERT INTO ImportSession(sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt)
            VALUES ('item','ITEM','stage','COMMITTED',?,0,10)""", ("a" * 64,))
        self.db.execute("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt)
            VALUES ('saved','INGEST','item','COMMITTED',X'01',1,0)""")
        self.assertEqual(1, count(), "Abandoned originals still belong to the draft")
        self.db.execute("""UPDATE AtelierDraft SET state='COMMITTED',generation=2,step=2,targetDocumentId='target',
            targetRevision=1,committedDocumentId='target'""")
        self.assertEqual(1, count(), "An unsupported COMMITTED row cannot release a charge")
        self.db.execute("UPDATE AtelierDraft SET receiptPageIds=?", ("atelier-publish-v1\n1\ntarget\n" + "a" * 200,))
        self.assertEqual(0, count(), "An appended original already belongs to the saved library")
        self.db.execute("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt)
            VALUES ('failed','INGEST','item','QUARANTINED',X'01',2,0)""")
        self.assertEqual(1, count(), "A successful album does not uncharge a retained partial")
        self.db.execute("INSERT INTO Document VALUES ('stage2','Scan',1,'ACTIVE',0,0,NULL)")
        self.db.execute("""INSERT INTO AtelierDraft(draftId,stagingDocumentId,state,generation,step,createdAt)
             VALUES ('draft2','stage2','ACQUIRING',1,0,0)""")
        self.db.execute("""INSERT INTO ImportSession(sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt)
            VALUES ('active-item','ITEM','stage2','INGESTING',?,0,10)""", ("a" * 64,))
        self.db.executemany("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt)
            VALUES (?,'INGEST','active-item','INTENT',X'01',?,0)""",
            [(f"active-{i}", i) for i in range(1, 16)])
        self.assertEqual(16, count(), "An outstanding reservation counts before copying any bytes")
        self.assertEqual(15, count(15), "The admission query stops after finding the needed number of rows")


if __name__ == "__main__":
    unittest.main()
