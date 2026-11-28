"""Independent read-only oracle for the Settings Move from Default into a populated Files folder."""
from contextlib import closing
from pathlib import Path
import re
import sqlite3

from selected_settings_export_readback import checks, digest, lines, sealed_fields

CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsMovesTheSyntheticDefaultIntoAPopulatedFilesLibrary"


def default_populated_move_command(folder, predecessor):
    checks.independent_fixture_children(folder)
    checks.need(re.fullmatch(checks.UUID_TEXT, predecessor), "Require the exact synthetic Move predecessor")
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
            "-e", "libraryFixtureFolder", folder, "-e", "libraryDestinationPredecessor", predecessor,
            "-e", "libraryDefaultPopulatedMoveFixture", "fresh-synthetic", checks.RUNNER)


def require_owned_move_catalog(stage, owner, link_stats):
    checks.need(stage == owner and tuple(link_stats) == (":".join((*stage["node"][:2], "2")),) * 2,
                "The Default Move staged catalog does not have its exact private hard-link owner")
    return int(stage["node"][2]), stage["sha256"]


def verify_default_populated_move(*, before_pointer, after_pointer, destination, tree, boot, operation,
                                  predecessor_marker, child_marker, source_catalog, intent, completion, acknowledgment):
    """Join the record bytes to the observed markers and URI; independent filesystem root proof belongs to the caller."""
    error = "The Default Move receipt does not match the observed source, predecessor, child, grant and adoption"
    source_library = checks.default_settings_pointer_id(before_pointer, 1)
    checks.need(source_library is not None and type(boot) is int and 0 < boot < 2**31, error)
    checks.require_bound_recipe_grant_destination(tree, destination)
    fields = sealed_fields(intent, 34, 8192)
    checks.need(fields[:4] == ["pristinepage-default-populated-move-intent-v1", source_library, "1", str(boot)], error)
    grant = lines(*fields[4:9])
    checks.need(sealed_fields(grant, 5, 4352)[:4] == ["pristinepage-library-grant-v1", operation, "3", tree], error)
    source_marker = lines(*fields[19:26])
    source, predecessor, child = map(checks.parse_move_fixture_marker, (source_marker, predecessor_marker, child_marker))
    checks.need(source[1] == source_library and source[3] == "-" and source[1] != predecessor[1] and
                len({source[2], predecessor[2], child[2]}) == 3 and predecessor[3] not in {source[2], child[2]} and
                (int(source[4]), source[5]) == source_catalog and
                child[1] == predecessor[1] and child[2] == operation and child[3] == predecessor[2], error)
    checks.verify_selected_append_records(lines(*fields[9:33]), None, predecessor_marker, source_marker, child_marker)
    checks.need(completion == lines("pristinepage-default-populated-move-complete-v1", operation, digest(intent)) and
                acknowledgment == lines("pristinepage-default-populated-move-adopted-v1", digest(completion), "2") and
                after_pointer == checks.move_pointer(child_marker, 2, grant), error)
    return operation


def verify_default_move_scan_history(source, predecessor, child, originals):
    """The synthetic inputs are separate one-page albums; they must retain both exact recipes and original byte identities."""
    error = "The reopened Default Move catalog did not preserve the two complete synthetic scan histories"

    def read(path, document_count):
        path = Path(path).resolve(strict=True)
        checks.need(0 < path.stat().st_size <= 2 * 1024 * 1024 and
                    not any(Path(str(path) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")), error)
        with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
            checks.need(db.execute("PRAGMA user_version").fetchone() == (8,) and
                        db.execute("PRAGMA foreign_key_check").fetchone() is None and
                        db.execute("SELECT count(*) FROM Document").fetchone() == (document_count,) and
                        db.execute("SELECT count(*) FROM Page").fetchone() == (document_count,) and
                        db.execute("SELECT count(*) FROM RecipeRevision").fetchone() == (2 * document_count,), error)
            rows = db.execute("""
                SELECT d.title, d.documentId, p.pageId, n.filename, p.ordinal, p.currentRecipeRevision,
                       b.byteSha256, b.byteCount, r.recipeRevision, r.parentRevision, r.canonicalRecipe, r.recipeSha256,
                       p.sourceId, r.sourceId
                FROM Document d JOIN Page p USING(documentId) JOIN LibraryScanName n USING(pageId)
                JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId) JOIN RecipeRevision r ON p.pageId=r.pageId
                ORDER BY d.title, r.recipeRevision LIMIT 5
            """).fetchall()
            entries = db.execute("SELECT byteSha256,byteCount FROM SourceBlob LIMIT 3").fetchall()
        checks.need(len(rows) == 2 * document_count and all(row[12] == row[13] for row in rows) and all(
            first[:8] == second[:8] and first[4:6] == (0, 2) and first[8:10] == (1, None) and second[8:10] == (2, 1)
            for first, second in zip(rows[::2], rows[1::2], strict=True)), error)
        checks.need(len(entries) == document_count and dict(entries) == {row[6]: row[7] for row in rows}, error)
        return rows, dict(entries)

    default_rows, default_originals = read(source, 1)
    predecessor_rows, predecessor_originals = read(predecessor, 1)
    child_rows, child_originals = read(child, 2)
    checks.need(default_rows[0][0] == "Synthetic Settings backup" and predecessor_rows[0][0] == "Synthetic folder test" and
                default_originals.keys().isdisjoint(predecessor_originals) and
                child_rows == sorted(default_rows + predecessor_rows, key=lambda row: (row[0], row[8])) and
                child_originals == default_originals | predecessor_originals == originals, error)
