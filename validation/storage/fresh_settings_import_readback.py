"""Independent closed-catalog readback for the exact Settings export and fresh Default import."""

from contextlib import closing
from hashlib import sha256
import re
import sqlite3

from default_retirement_readback import c, private_catalog
from default_populated_move_readback import ISOLATED_ORIGINAL

CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsRestoresTheExactExportIntoAFreshDefaultLibrary"


def snapshot(path):
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        c.need(db.execute("PRAGMA integrity_check").fetchall() == [("ok",)] and
               db.execute("PRAGMA foreign_key_check").fetchone() is None, "The closed round-trip catalog failed SQLite integrity")
        albums = db.execute("SELECT documentId,title FROM Document ORDER BY documentId").fetchall()
        pages = db.execute("""
            SELECT p.documentId,p.pageId,p.sourceId,p.ordinal,p.currentRecipeRevision,n.filename,
                   s.pixelSha256,s.width,s.height,s.exifOrientation,s.conversionFingerprint,s.profileSha256,b.byteSha256,b.byteCount
            FROM Page p JOIN LibraryScanName n USING(pageId,documentId) JOIN Source s USING(sourceId)
            JOIN SourceBlob b USING(sourceBlobId) ORDER BY p.documentId,p.ordinal
        """).fetchall()
        recipes = db.execute("""
            SELECT pageId,recipeRevision,parentRevision,recipeSha256,canonicalRecipe FROM RecipeRevision ORDER BY pageId,recipeRevision
        """).fetchall()
        expected_text = "Synthetic archive cafe\u0301"
        ocr = db.execute("""
            SELECT w.pageId,w.resultJobId,r.recipeRevision,r.verbatimText,r.indexedText,j.state,
                   r.sourcePixelSha256,r.engineId,r.engineVersion,r.layout,j.canonicalInputSha256,j.input
            FROM OcrPageWork w JOIN Job j ON w.resultJobId=j.jobId JOIN OcrResult r ON r.pageId=w.pageId
            JOIN Page p ON p.pageId=w.pageId AND p.currentRecipeRevision=r.recipeRevision
            JOIN Source s ON s.sourceId=p.sourceId AND s.pixelSha256=r.sourcePixelSha256
        """).fetchall()
        c.need(len(ocr) == 1 and ocr[0][3:6] == (expected_text, "Synthetic archive café", "SUCCEEDED"),
               "The expected saved OCR producer and text must be retained")
        undo = db.execute("SELECT undoId,documentId,action,state FROM UndoEntry WHERE action='PAGE_REORDER'").fetchall()
        return albums, pages, recipes, ocr[0], undo


def readback(run, adb, private, folder, parent_node):
    c.need(re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", folder), "Invalid synthetic Settings round-trip root")
    scope = f"files/library-fresh-roundtrip-{folder}"
    proof, _ = c.read_stable_move_leaf(private, f"{scope}/restored.txt", 768)
    operation, name, generation, album, page, duplicate, source, producer, digest = proof.splitlines()
    c.need(all(re.fullmatch(c.UUID_TEXT, value) for value in (operation, generation, album, page, duplicate, source, producer)) and
           page != duplicate and name == f"PristinePage-backup-{generation}" and digest == ISOLATED_ORIGINAL[0],
           "The issued round-trip proof is not exact")
    frozen, _ = c.read_stable_move_leaf(private, f"{scope}/backup-before.txt", 384)
    destination = f"/sdcard/Documents/{folder}/{name}"
    leaves = (f"generations/{generation}.complete", f"catalogs/{generation}.sqlite", f"objects/{digest}")
    guest = lambda *args: adb("shell", *args)
    marker, marker_proof = c.read_stable_move_leaf(guest, f"{destination}/{leaves[0]}", 256)
    observed = [marker_proof, c.read_stable_move_leaf(guest, f"{destination}/{leaves[1]}", 2 << 20, text=False)[1],
                c.read_stable_move_leaf(guest, f"{destination}/{leaves[2]}", ISOLATED_ORIGINAL[1], text=False)[1]]
    c.need([":".join((*leaf["node"][:2], leaf["sha256"])) for leaf in observed] == frozen.splitlines() and
           (observed[2]["sha256"], int(observed[2]["node"][2])) == ISOLATED_ORIGINAL,
           "The exact pre-confirmation backup changed")
    c.need(guest("ls", "-A", "-1", f"/sdcard/Documents/{folder}").splitlines() == [name] and
           set(guest("ls", "-A", "-1", destination).splitlines()) == {"catalogs", "generations", "objects", "staging"} and
           guest("ls", "-A", "-1", f"{destination}/staging").strip() == "" and
           all(guest("ls", "-A", "-1", f"{destination}/{leaf.split('/')[0]}").splitlines() == [leaf.split("/")[1]] for leaf in leaves),
           "The backup contains unexpected objects or generations")
    file = run.path("fresh-restore-backup.sqlite")
    adb("pull", f"{destination}/{leaves[1]}", file, timeout=25)
    c.need(c.sha(file) == observed[1]["sha256"] and file.stat().st_size == int(observed[1]["node"][2]),
           "The pulled backup is not the authenticated closed catalog")
    fields = c.parse_move_fixture_marker(marker)
    c.need(fields.groups()[1:] == (generation, "-", str(file.stat().st_size), c.sha(file)),
           "The created backup marker does not bind the catalog")
    issuer = f"{scope}/source/files"
    issuing, _ = c.read_stable_move_leaf(private, f"{issuer}/library-settings/active-library", 320)
    library = c.default_settings_pointer_id(issuing, 1)
    attempt = f"{issuer}/library-out-{operation}"
    records = {f"{attempt}/{leaf}": c.read_stable_move_leaf(private, f"{attempt}/{leaf}", bound)[1]
               for leaf, bound in (("export.intent", 5000), ("export.complete", 512))}
    c.verify_backup_death_intent(adb, f"{scope}/source", operation, folder, marker,
        {"files": {path: (int(record["node"][2]), record["sha256"]) for path, record in records.items()}})
    intent, proof = c.read_stable_move_leaf(private, f"{attempt}/export.intent", 5000)
    c.need(proof == records[f"{attempt}/export.intent"] and library is not None and
           intent.splitlines()[2:6] == [library, "1", *parent_node.split(":")],
           "The private completion does not bind its exact issuing activation and physical export parent")
    source_file, restored_file = (run.path(f"fresh-restore-{side}.sqlite") for side in ("source", "target"))
    source_nodes = set()
    for side, path in (("source", source_file), ("target", restored_file)):
        database = f"{scope}/{side}/databases/pristinepage.db"
        private_catalog(private, database, path)
        with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro&immutable=1", uri=True)) as closed:
            originals = closed.execute("SELECT sourceBlobId FROM SourceBlob ORDER BY sourceBlobId").fetchall()
        c.need(1 <= len(originals) <= 2 and all(re.fullmatch(c.UUID_TEXT, row[0]) for row in originals),
               "The fresh restore store has an unexpected original inventory")
        for (blob,) in originals:
            root = f"{scope}/{side}/files/store/sources/{blob}/original.bin"
            _, physical = c.read_stable_move_leaf(private, root, ISOLATED_ORIGINAL[1], text=False)
            c.need((physical["sha256"], int(physical["node"][2])) == ISOLATED_ORIGINAL,
                   "A privately owned original has different bytes from the selected backup")
            node = tuple(physical["node"][:2])
            if side == "source":
                source_nodes.add(node)
            else:
                c.need(node not in source_nodes, "The restored store still depends on the issuing private original")
    original, backup, restored = map(snapshot, (source_file, file, restored_file))
    documents, pages, history, saved, undone = backup
    roster = [row for row in pages if row[0] == album]
    c.need(original == backup and {title for _, title in documents} == {"Portable two-page album", "Portable appendix"} and
           len(pages) == 3 and [row[1:5] for row in roster] == [(duplicate, source, 0, 1), (page, source, 1, 2)] and
           len({row[5] for row in roster}) == 2 and all(tuple(row[-2:]) == ISOLATED_ORIGINAL for row in pages) and
           [row[1] for row in history if row[0] == page] == [1, 2] and
           all(sha256(b"pristinepage-recipe-json-v1\0" + len(row[4]).to_bytes(4, "big") + row[4]).hexdigest() == row[3]
               for row in history) and
           saved[:3] == (page, producer, 2) and len(undone) == 1 and undone[0][1:] == (album, "PAGE_REORDER", "AVAILABLE"),
           "The exported catalog differs from the exact source or lacks its ordered pages, history, text or Undo")
    restored_documents, restored_pages, restored_history, restored_ocr, restored_undo = restored
    c.need(restored_documents == documents and restored_history == history and restored_ocr == saved and
           [row[1] for row in restored_pages if row[0] == album] == [page, duplicate] and
           sorted(row[:3] + row[4:] for row in restored_pages) == sorted(row[:3] + row[4:] for row in pages) and
           restored_undo == [undone[0][:3] + ("APPLIED",)],
           "The fresh target did not preserve the catalog or execute the exact restored reorder Undo")
    return dict(operation=operation, generation=generation, backupSha256=c.sha(file), albumCount=2, pageCount=3,
                restoredOcrProducer=producer, reopenedUndo=True, backupUnchanged=True)
