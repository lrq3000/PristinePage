"""Independent exact record, same slot and appended history checks for matched Default imports."""
from contextlib import closing
from hashlib import sha256
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess

from default_populated_move_readback import checks as c, read_synthetic_move_history
from matched_default_import_fixture import INDEXED, MAX_CATALOG, VERBATIM, verify_match_intent
from run_ordinary_default_move_ldplayer import copy_closed_private_catalog


INTENTS = "files/store/library-default-import-intents"
STAGES = "files/store/library-default-import-stages"
UNDO_ROW = "SELECT undoId,documentId,beforeState,afterState,action,appliedDocumentRevision,expiresAt,state FROM UndoEntry LIMIT 2"


def observe_attempts(run, private, target, operations, library, marker, baseline, observed_by_ms, *, activation=5):
    expected = set(operations)
    c.need(len(expected) == len(operations) in (2, 3, 4, 5) and all(re.fullmatch(c.UUID_TEXT, op) for op in operations),
           "The two fresh confirmations and any interrupted operation must be distinct")
    c.need(all(private("ls", "-A", "-1", folder).splitlines() == sorted(expected) for folder in (INTENTS, STAGES)),
           "Unexpected Default Import operation inventory")
    baseline_rows, baseline_objects = read_synthetic_move_history(baseline, (2,), "Invalid retained Default history")
    with closing(sqlite3.connect(Path(baseline).resolve().as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        retained_undo, = db.execute(UNDO_ROW).fetchall()
        c.need(db.execute("SELECT ownerType,ownerId,sourceId FROM SourceReference WHERE ownerType='UNDO' LIMIT 2").fetchall() ==
               [("UNDO", retained_undo[0], baseline_rows[0][12])], "The authenticated Default Undo owner differs")
    proofs = {}
    producers = set()
    for index, op in enumerate(operations, 1):
        intent_dir, stage_dir = f"{INTENTS}/{op}", f"{STAGES}/{op}"
        intent_path, stage_path = f"{intent_dir}/intent", f"{stage_dir}/candidate.sqlite"
        c.need(private("ls", "-A", "-1", intent_dir).splitlines() == ["intent"] and
               private("ls", "-A", "-1", stage_dir).splitlines() == ["candidate.sqlite"],
               "Unexpected private matched-import entries")
        text, intent = c.read_stable_move_leaf(private, intent_path, 512)
        candidate = c.read_stable_move_leaf(private, stage_path, MAX_CATALOG, text=False)[1]
        bound = verify_match_intent(text, op, library, marker, activation=activation)
        c.need((int(candidate["node"][2]), candidate["sha256"]) == bound, "The private candidate changed")
        output = run.path(f"matched-candidate-{op}.sqlite")
        if not output.exists():
            copy_closed_private_catalog(target, stage_path, output, bound)
        c.need((output.stat().st_size, c.sha(output)) == bound, "The closed independent matched catalog changed")
        producer = verify_matched_history(output, baseline_rows, baseline_objects, index, retained_undo, observed_by_ms)
        c.need(producer not in producers, "A fresh acceptance reused the earlier OCR producer")
        producers.add(producer)
        c.need(c.read_stable_move_leaf(private, intent_path, 512, text=False)[1] == intent and
               c.read_stable_move_leaf(private, stage_path, MAX_CATALOG, text=False)[1] == candidate,
               "The independent readback did not preserve the exact intent or catalog")
        proofs[op] = dict(intent=intent, candidate=candidate, producer=producer)
    return proofs


def verify_matched_history(catalog, baseline_rows, baseline_objects, confirmations, retained_undo, observed_by_ms):
    error = "The closed matched catalog did not preserve scan identity and appended history"
    revision = 2 + 2 * confirmations
    catalog = Path(catalog).resolve(strict=True)
    c.need(type(confirmations) is int and 1 <= confirmations <= 5 and 0 < catalog.stat().st_size <= MAX_CATALOG and
           not any(Path(str(catalog) + ext).exists() for ext in ("-wal", "-shm", "-journal")), error)
    first, second = baseline_rows
    with closing(sqlite3.connect(catalog.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        c.need(db.execute("PRAGMA user_version").fetchone() == (8,) and all(
            db.execute(f"SELECT count(*) FROM {table}").fetchone() == (count,)
            for table, count in (("Document", 1), ("Page", 1), ("Source", 1), ("SourceBlob", 1),
                                 ("RecipeRevision", revision), ("UndoEntry", 1), ("OcrResult", 1), ("Job", 1))), error)
        rows = db.execute("""
            SELECT d.title,d.documentId,p.pageId,n.filename,p.ordinal,p.currentRecipeRevision,b.byteSha256,b.byteCount,
                   p.sourceId,s.pixelSha256,s.width,s.height,s.conversionFingerprint
            FROM Document d JOIN Page p USING(documentId) JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId)
            JOIN LibraryScanName n ON n.pageId=p.pageId AND n.documentId=d.documentId LIMIT 2
        """).fetchall()
        c.need(rows == [(*first[:5], revision, *first[6:8], first[12], *first[14:18])] and
               db.execute("SELECT byteSha256,byteCount FROM SourceBlob").fetchall() == list(baseline_objects.items()), error)
        history = db.execute("""
            SELECT recipeRevision,parentRevision,recipeSha256,canonicalRecipe,pageId,sourceId FROM RecipeRevision ORDER BY recipeRevision LIMIT ?
        """, (revision + 1,)).fetchall()
        c.need(history == [
            (i, i - 1 if i % 2 == 0 else None, prior[11], prior[10], prior[2], prior[12])
            for i in range(1, revision + 1) for prior in (first if i % 2 else second,)
        ], error)
        pins = db.execute("SELECT ownerType,ownerId,sourceId FROM SourceReference ORDER BY ownerType,ownerId LIMIT ?", (revision + 3,)).fetchall()
        undo, = db.execute(UNDO_ROW).fetchall()
        expected = sorted([("PAGE", first[2], first[12]), ("UNDO", retained_undo[0], first[12])] +
                          [("RECIPE_HISTORY", f"recipe-v1/{first[2]}/{i}", first[12]) for i in range(1, revision + 1)])
        expired = retained_undo[-1] == "AVAILABLE" and undo[-1] == "EXPIRED" and retained_undo[-2] <= observed_by_ms
        c.need(undo[:-1] == retained_undo[:-1] and (undo[-1] == retained_undo[-1] or expired) and pins == expected and
               db.execute("SELECT refCount FROM Source").fetchone() == (len(expected),), error)
        row, = db.execute("""
            SELECT r.recipeRevision,r.sourcePixelSha256,r.indexedText,r.verbatimText,r.engineId,r.engineVersion,r.layout,
                   w.jobId,w.resultJobId,w.inputSha256,w.inputBytes,w.generation,w.projectionVersion,j.state,j.input,
                   j.canonicalInputSha256,j.idempotenceKey
            FROM OcrResult r JOIN OcrPageWork w ON w.pageId=r.pageId JOIN Job j ON w.resultJobId=j.jobId WHERE r.pageId=?
        """, (first[2],)).fetchall()
        producer, generation, wire = row[7], row[11], row[14]
        c.need(type(generation) is int and generation > 0 and
               row[:7] == (revision, first[14], INDEXED, VERBATIM, "fixture-ocr", 1, "SPARSE_TEXT") and
               row[8:11] == (producer, sha256(wire).hexdigest(), len(wire)) and row[12:14] == (1, "SUCCEEDED") and
               row[15:] == (row[9], f"ocr-page-v2/{first[2]}/{generation}") and re.fullmatch(c.UUID_TEXT, producer) and
               wire.decode("ascii").split("\0") == ["pristinepage-ocr-page-v2", first[1], first[2], first[12], str(revision), second[11],
                   first[14], str(generation), "fixture-ocr", "1", "SPARSE_TEXT", "1", "eng", "e" * 64], error)
    sql = "PRAGMA integrity_check; PRAGMA foreign_key_check; SELECT hex(verbatimText) FROM OcrResult JOIN OcrResultFts ON OcrResult.rowid=OcrResultFts.docid WHERE OcrResultFts MATCH 'archive';"
    database = str(catalog)
    vfs = []
    if os.name == "nt":
        # The external CLI needs both the long-path VFS and a verbatim path; a relative path still resolves to the same overlong name. Query the original read-only, without staging another catalog.
        vfs = ["-vfs", "win32-longpath"]
        database = "\\\\?\\UNC\\" + database[2:] if database.startswith("\\\\") else "\\\\?\\" + database
    result = subprocess.run([shutil.which("sqlite3"), "-batch", "-bail", "-readonly", *vfs, database, sql],
                             capture_output=True, encoding="utf-8", check=True, timeout=15)
    c.need(result.stdout.splitlines() == ["ok", VERBATIM.encode("utf-8").hex().upper()] and not result.stderr, error)
    return producer
