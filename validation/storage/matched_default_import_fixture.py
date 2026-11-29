"""Derive a new synthetic portable backup from a pinned, closed test catalog; never mutate that input."""
from contextlib import closing
from hashlib import sha256
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess

from make_library_folder_picker_fixture import UUID


VERBATIM = "Synthetic archive cafe\u0301"
INDEXED = "Synthetic archive café"
PRODUCER = "53cb80f3-4d57-46cb-becc-40da329ea70f"
MAX_CATALOG = 2 * 1024 * 1024


def verify_match_intent(intent, operation, library, expected_marker, *, activation=5):
    """A matched confirmation can append history but must not authorize any original copy."""
    rows = intent.splitlines(keepends=True)
    if not (len(rows) == 16 and rows[0] == "pristinepage-default-import-intent-v1\n" and
            re.fullmatch(r"[a-f0-9]{64}\n", rows[1]) and rows[2] == "0\n" and
            type(activation) is int and activation in (1, 5) and
            rows[3:7] == ["pristinepage-default-import-complete-v1\n", operation + "\n", library + "\n", f"{activation}\n"] and
            all(re.fullmatch(UUID, token) for token in (operation, library)) and
            re.fullmatch(r"[1-9][0-9]{0,6}\n", rows[7]) and int(rows[7]) <= MAX_CATALOG and
            re.fullmatch(r"[a-f0-9]{64}\n", rows[8]) and "".join(rows[9:]) == expected_marker):
        raise RuntimeError("The confirmed matched Import does not name the exact owner, source and zero new originals")
    return int(rows[7]), rows[8][:-1]


def make_matched_import_fixture(destination: Path, closed: Path, expected: str, original: bytes, library: str, generation: str,
                                *, replace_saved_ocr=False):
    """Preserve page, source and recipes; omit incoming Undo and supply one bound synthetic saved OCR result."""
    def need(condition):
        if not condition:
            raise RuntimeError("The exact synthetic matched Default Import fixture did not verify")

    need(library != generation and all(re.fullmatch(UUID, value) for value in (library, generation)) and
         re.fullmatch(r"[a-f0-9]{64}", expected) and 0 < len(original) <= 128 * 1024 and not closed.is_symlink())
    closed = closed.resolve(strict=True)
    need(not any(c in closed.as_posix() for c in '"\r\n') and closed.is_file() and 0 < closed.stat().st_size <= MAX_CATALOG and
         not any(Path(str(closed) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")) and
         sha256(closed.read_bytes()).hexdigest() == expected)
    digest = sha256(original).hexdigest()
    with closing(sqlite3.connect(closed.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        need(db.execute("PRAGMA user_version").fetchone() == (8,) and
             db.execute("SELECT title FROM Document LIMIT 2").fetchall() == [("Synthetic Settings backup",)] and
             db.execute("SELECT byteSha256,byteCount FROM SourceBlob LIMIT 2").fetchall() == [(digest, len(original))])
        rows = db.execute("""
            SELECT p.documentId,p.pageId,p.sourceId,r.recipeRevision,r.recipeSha256,s.pixelSha256,s.refCount
            FROM Page p JOIN RecipeRevision r ON r.pageId=p.pageId AND r.sourceId=p.sourceId
                        JOIN Source s ON p.sourceId=s.sourceId
            WHERE p.state='ACTIVE' AND p.ordinal=0 AND p.currentRecipeRevision=r.recipeRevision LIMIT 2
        """).fetchall()
        need(len(rows) == 1 and db.execute("SELECT count(*) FROM Page").fetchone() == (1,) and
             db.execute("SELECT count(*) FROM RecipeRevision").fetchone() == (2,))
        doc, page, source, revision, recipe, pixels, references = rows[0]
        need(all(re.fullmatch(UUID, field) for field in (doc, page, source)) and revision == 2 and
             all(re.fullmatch(r"[a-f0-9]{64}", field) for field in (recipe, pixels)))
        counts = tuple(db.execute(f"SELECT count(*) FROM {table}").fetchone()[0] for table in ("Job", "OcrPageWork", "OcrResult"))
        if replace_saved_ocr and counts == (1, 1, 1):
            # A real baseline export may already hold a saved result. Only its exact, sole producing chain may be superseded, and only in the disposable derivative.
            need(db.execute("""
                SELECT w.pageId,r.recipeRevision,r.sourcePixelSha256
                FROM OcrPageWork w JOIN Job j ON w.jobId=j.jobId AND w.resultJobId=j.jobId
                JOIN OcrResult r ON w.pageId=r.pageId
                WHERE j.kind='PAGE_OCR' AND j.state='SUCCEEDED' AND j.canonicalInputSha256=w.inputSha256
                LIMIT 2
            """).fetchall() == [(page, revision, pixels)])
        else:
            need(counts == (0, 0, 0))
        undo = db.execute("SELECT documentId,action FROM UndoEntry LIMIT 2").fetchall()
        counts = db.execute("SELECT ownerType,count(*) FROM SourceReference WHERE sourceId=? GROUP BY ownerType", (source,)).fetchall()
        need(undo in ([], [(doc, "RECIPE_EDIT")]) and counts == [("PAGE", 1), ("RECIPE_HISTORY", 2)] + ([("UNDO", 1)] if undo else []) and
             references == 3 + len(undo) and db.execute("SELECT count(*) FROM SourceReference").fetchone() == (references,))

    cli = shutil.which("sqlite3")
    need(cli is not None)
    fields = ("pristinepage-ocr-page-v2", doc, page, source, revision, recipe, pixels, 1, "fixture-ocr", 1, "SPARSE_TEXT", 1, "eng", "e" * 64)
    binding = b"\0".join(str(field).encode("ascii") for field in fields)
    binding_digest = sha256(binding).hexdigest()
    indexed, verbatim = INDEXED.encode("utf-8").hex(), VERBATIM.encode("utf-8").hex()
    destination.mkdir()
    for namespace in ("catalogs", "generations", "objects"):
        (destination / namespace).mkdir()
    catalog = destination / "catalogs" / f"{generation}.sqlite"
    # The installed CLI supports the production FTS4 schema; Python's bundled SQLite on the development host does not.
    commands = f'''.restore "{closed.as_posix()}"
PRAGMA foreign_keys=ON;
BEGIN;
DELETE FROM OcrResult;
DELETE FROM OcrPageWork;
DELETE FROM Job WHERE kind='PAGE_OCR';
DELETE FROM SourceReference WHERE ownerType='UNDO' AND sourceId='{source}';
DELETE FROM UndoEntry WHERE documentId='{doc}';
UPDATE Source SET refCount=3 WHERE sourceId='{source}' AND refCount={references};
INSERT INTO Job VALUES ('{PRODUCER}','PAGE_OCR','ocr-page-v2/{page}/1','{binding_digest}',NULL,NULL,X'{binding.hex()}','SUCCEEDED',1,NULL,NULL,1,NULL,NULL,0,0);
INSERT INTO OcrPageWork VALUES ('{page}','{PRODUCER}',1,'{binding_digest}',{len(binding)},'{PRODUCER}',1);
INSERT INTO OcrResult (pageId,recipeRevision,sourcePixelSha256,engineId,engineVersion,layout,indexedText,verbatimText)
    VALUES ('{page}',{revision},'{pixels}','fixture-ocr',1,'SPARSE_TEXT',CAST(X'{indexed}' AS TEXT),CAST(X'{verbatim}' AS TEXT));
COMMIT;
PRAGMA integrity_check;
PRAGMA foreign_key_check;
SELECT r.pageId,hex(r.verbatimText) FROM OcrResult r JOIN OcrResultFts f ON f.docid=r.rowid WHERE OcrResultFts MATCH 'archive';
'''
    result = subprocess.run([cli, "-batch", "-bail", catalog], input=commands, capture_output=True, encoding="utf-8", check=True, timeout=15)
    need(result.stdout.splitlines() == ["ok", f"{page}|{verbatim.upper()}"] and not result.stderr and
         sha256(closed.read_bytes()).hexdigest() == expected and 0 < catalog.stat().st_size <= MAX_CATALOG and
         [leaf.name for leaf in catalog.parent.iterdir()] == [catalog.name])
    content = catalog.read_bytes()
    catalog_digest = sha256(content).hexdigest()
    marker = (f"pristinepage-library-v1\n{library}\n{generation}\n-\n8\n{len(content)}\n{catalog_digest}\n").encode("ascii")
    with (destination / "objects" / digest).open("xb") as stream:
        stream.write(original)
    with (destination / "generations" / f"{generation}.complete").open("xb") as stream:
        stream.write(marker)
    return {f"catalogs/{catalog.name}": catalog_digest, f"generations/{generation}.complete": sha256(marker).hexdigest(),
            f"objects/{digest}": digest}
