"""Independent read-only oracle for the Settings Move from Default into a populated Files folder."""
from contextlib import closing
import json
from pathlib import Path
import re
import shutil
import sqlite3
from struct import pack
import subprocess

from selected_settings_export_readback import checks, digest, lines, sealed_fields

CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsMovesTheSyntheticDefaultIntoAPopulatedFilesLibrary"
RETAINED_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsMovesTheRetainedSyntheticDefaultIntoANewFilesLibrary"
RETAINED_CLOSE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#retainedDefaultSettingsCancelsFilesWithoutStartingAMove"
ISOLATED_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#defaultMoveToPopulatedFilesFolderRecoversWithoutReplayingTheWriter"
ISOLATED_ORIGINAL = ("ebd602840377a3b3cf763cb6828fee67861ff77c444e8fe5894457ef6d99a24d", 81)


def default_populated_move_command(folder, predecessor):
    command = move_command(CASE, folder, predecessor)
    return (*command[:-1], "-e", "libraryDefaultPopulatedMoveFixture", "fresh-synthetic", command[-1])


def retained_default_move_command(folder, predecessor, prior_folder):
    checks.independent_fixture_children(prior_folder)
    checks.need(folder.casefold() != prior_folder.casefold(), "The spent Default Move folder is not eligible for another writer")
    command = move_command(RETAINED_CASE, folder, predecessor)
    return (*command[:-1], "-e", "libraryDefaultPopulatedMoveFixture", "retained-synthetic",
            "-e", "libraryPriorMoveFixture", prior_folder, command[-1])


def retained_default_picker_close_command(folder):
    checks.independent_fixture_children(folder)
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", RETAINED_CLOSE_CASE,
            "-e", "libraryFixtureFolder", folder, checks.RUNNER)


def isolated_default_move_command(folder, predecessor):
    return move_command(ISOLATED_CASE, folder, predecessor)


def move_command(case, folder, predecessor):
    checks.independent_fixture_children(folder)
    checks.need(re.fullmatch(checks.UUID_TEXT, predecessor), "Require the exact synthetic Move predecessor")
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", case,
            "-e", "libraryFixtureFolder", folder, "-e", "libraryDestinationPredecessor", predecessor, checks.RUNNER)


def verify_isolated_move_child(predecessor_marker, generation_names, child_marker):
    error = "The exact Default Move successor is not the single direct child of the staged predecessor"
    before, child = map(checks.parse_move_fixture_marker, (predecessor_marker, child_marker))
    checks.need(before[3] == "-" and child[1] == before[1] and child[2] != before[2] and child[3] == before[2] and
                sorted(generation_names) == sorted((before[2] + ".complete", child[2] + ".complete")),
                error)
    return child[2], int(child[4]), child[5]


def require_owned_move_catalog(stage, owner, link_stats):
    checks.need(stage == owner and tuple(link_stats) == (":".join((*stage["node"][:2], "2")),) * 2,
                "The Default Move staged catalog does not have its exact private hard-link owner")
    return int(stage["node"][2]), stage["sha256"]


def observe_default_move_attempt(private, operation, payloads, candidate, *,
                                 files="files", acknowledged=True):
    """Read the ordinary Move's terminal private evidence without opening Room or mutating the guest."""
    checks.need(re.fullmatch(checks.UUID_TEXT, operation), "Invalid Default Move attempt ID")
    namespace = f"{files}/library-default-populated-move-v1"
    attempt = f"{namespace}/{operation}"
    stages = {"source.sqlite": "move-default-populated.source-owner", "catalog.sqlite": "move-default-populated.candidate-owner"}
    records = {"intent": "move-default-populated.intent", "completion": "move-default-populated.complete"}
    if acknowledged:
        records["acknowledgment"] = "move-default-populated.ack"
    spends = {checks.sha256(path.encode("ascii")).hexdigest() + ".spent": proof for path, proof in payloads.items()}
    expected = set(stages) | set(stages.values()) | set(records.values()) | set(spends)

    def observe_layout():
        checks.need(private("ls", "-A", "-1", namespace).splitlines() == [operation] and
                    sorted(private("ls", "-A", "-1", attempt).splitlines()) == sorted(expected),
                    "The fresh Default Move private inventory differs")
        nodes = tuple(private("stat", "-c", "%F:%d:%i", path).strip() for path in (namespace, attempt))
        checks.need(len(set(nodes)) == 2 and all(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", node) for node in nodes),
                    "The Default Move private directories are not distinct identified nodes")
        return nodes

    directory_nodes = observe_layout()
    leaves = {}

    def read(leaf, bound, *, text=True):
        value, fingerprint = checks.read_stable_move_leaf(private, f"{attempt}/{leaf}", bound, text=text)
        leaves[leaf] = (bound, fingerprint)
        return value, fingerprint

    def anchors():
        return {key: tuple(private("stat", "-c", "%d:%i:%h", f"{attempt}/{name}").strip() for name in (key, owner))
                for key, owner in stages.items()}

    catalog_proof = {}
    link_stats = anchors()
    for leaf, owner in stages.items():
        bound = 2 * 1024 * 1024
        catalog_proof[leaf] = require_owned_move_catalog(read(leaf, bound, text=False)[1],
                                                        read(owner, bound, text=False)[1], link_stats[leaf])
    checks.need(catalog_proof["catalog.sqlite"] == candidate and
                leaves["catalog.sqlite"][1]["node"][:2] != leaves["source.sqlite"][1]["node"][:2],
                "The Default Move private candidate differs from the exact external child or shares the source node")
    result = {key: read(leaf, 8192 if key == "intent" else 512)[0] for key, leaf in records.items()}
    for leaf, proof in spends.items():
        checks.verify_library_move_spend(read(leaf, 512)[0], leaf.removesuffix(".spent"), *proof)
    checks.need(observe_layout() == directory_nodes and anchors() == link_stats and
                all(checks.read_stable_move_leaf(private, f"{attempt}/{leaf}", bound, text=False)[1] == identity
                    for leaf, (bound, identity) in leaves.items()), "The exact Default Move private proof changed")
    return dict(result, source_catalog=catalog_proof["source.sqlite"], directory_nodes=directory_nodes,
                fingerprints={leaf: fingerprint for leaf, (_, fingerprint) in leaves.items()})


def verify_default_populated_move(*, before_pointer, after_pointer, destination, tree, boot, operation,
                                  predecessor_marker, child_marker, source_catalog, intent, completion, acknowledgment):
    """Join the record bytes to the observed markers and URI; independent filesystem root proof belongs to the caller."""
    pointer, ack = default_populated_move_delivery(before_pointer=before_pointer, destination=destination, tree=tree,
        boot=boot, operation=operation, predecessor_marker=predecessor_marker, child_marker=child_marker,
        source_catalog=source_catalog, intent=intent, completion=completion)
    checks.need(after_pointer == pointer and acknowledgment == ack, "The exact Default Move was not acknowledged")
    return operation


def verify_cold_default_populated_move(*, pending_pointer, current_pointer, acknowledgment, reader_boot, **issuing):
    """Check the preserved staged replacement before dispatch and the exact result after the same-boot reader."""
    pointer, ack = default_populated_move_delivery(**issuing)
    checks.need(pending_pointer == pointer, "The writer did not leave the exact intended pointer staged")
    if reader_boot is None:
        checks.need(current_pointer == issuing["before_pointer"] and acknowledgment is None,
                    "The writer adopted or acknowledged before ending")
    else:
        checks.need(reader_boot == issuing["boot"] and current_pointer == pointer and acknowledgment == ack,
                    "Cold populated Default Move did not adopt and acknowledge on its issuing boot")
    return issuing["operation"]


def default_populated_move_delivery(*, before_pointer, destination, tree, boot, operation, predecessor_marker,
                                    child_marker, source_catalog, intent, completion):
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
    checks.need(completion == lines("pristinepage-default-populated-move-complete-v1", operation, digest(intent)), error)
    return (checks.move_pointer(child_marker, 2, grant),
            lines("pristinepage-default-populated-move-adopted-v1", digest(completion), "2"))


def verify_returned_default_empty_move(*, origin, returned, adopted, destination, tree, operation, boot,
                                       marker, grant, source_key, intent, complete, ack, catalog, destination_descriptor):
    """Verify the recorded Default identity after explicit Return and the subsequent Empty Move."""
    library = checks.require_returned_settings_pointer(returned, origin, 3)
    child, acknowledgment = empty_default_move_evidence(library, 3, destination=destination, tree=tree, operation=operation,
        boot=boot, marker=marker, grant=grant, source_key=source_key, intent=intent, complete=complete,
        catalog=catalog, destination_descriptor=destination_descriptor)
    checks.need(adopted == child and ack == acknowledgment, "The returned Default Empty Move was not exactly acknowledged")
    return library


def verify_initial_default_cold_empty_move(*, origin, issuing, pending, active, ack, issuing_boot, observed_boot, **evidence):
    """Authenticate the complete initial Default Move, then distinguish same-boot adoption from later/unknown-boot refusal."""
    library = checks.default_settings_pointer_id(issuing, 1)
    checks.need(origin == issuing, "Cold Empty Move lost the initial Default origin")
    child, acknowledgment = empty_default_move_evidence(library, 1, boot=issuing_boot, **evidence)
    checks.need(pending == child, "The interrupted Empty Move did not retain the exact intended pointer")
    checks.need(observed_boot is None or type(observed_boot) is int and issuing_boot <= observed_boot < 2**31,
                "The observed Android boot is inconsistent")
    if observed_boot == issuing_boot:
        checks.need(active == child and ack == acknowledgment, "Cold Empty Move did not adopt and acknowledge on its issuing boot")
        return "adopted"
    checks.need(active == issuing and ack is None, "Cold Empty Move must retain both copies outside its issuing boot")
    return "retained"


def empty_default_move_evidence(library, activation, *, destination, tree, operation, boot, marker, grant,
                                source_key, intent, complete, catalog, destination_descriptor):
    error = "The Default Empty Move does not match the observed source, initial catalog and completion"
    checks.require_bound_recipe_grant_destination(tree, destination)
    fields = sealed_fields(intent, 20, 10 * 1024)
    generation = checks.parse_move_fixture_marker(marker)
    node = re.fullmatch(r"([1-9][0-9]{0,18}):(0|[1-9][0-9]{0,18}):([1-9][0-9]{0,18})", destination_descriptor)
    checks.need(node is not None and all(int(value) < 2**63 for value in node.groups()), error)
    mount, dev, inode = node.groups()
    destination_key = digest(f"pristinepage-selected-root-v1\n{tree}\nObservation(mount={mount}, identity=Identity(device={dev}, inode={inode}))")
    checks.need(type(boot) is int and 0 < boot < 2**31 and
                 fields[:7] == ["pristinepage-empty-destination-move-intent-v1", "DEFAULT", library, str(activation), str(boot), source_key, destination_key] and
                all(re.fullmatch(r"[0-9a-f]{64}", v) for v in fields[5:7]) and fields[5] != fields[6] and
                sealed_fields(grant, 5, 4352)[:4] == ["pristinepage-library-grant-v1", operation, "3", tree] and
                lines(*fields[7:12]) == grant and lines(*fields[12:19]) == marker and
                generation.groups()[:3] == (library, operation, "-") and (int(generation[4]), generation[5]) == catalog and
                 complete == lines("pristinepage-empty-destination-move-complete-v1", operation, digest(intent)), error)
    return (checks.move_pointer(marker, activation + 1, grant),
            lines("pristinepage-empty-destination-move-adopted-v1", operation, digest(complete), str(activation + 1)))


def read_synthetic_move_history(path, recipe_counts, error, *, expected_version=8, expected_identity=None):
    path = Path(path).resolve(strict=True)
    checks.need(0 < path.stat().st_size <= 2 * 1024 * 1024 and
                not any(Path(str(path) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")), error)
    document_count = len(recipe_counts)
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        checks.need(db.execute("PRAGMA user_version").fetchone() == (expected_version,), error)
        if expected_identity is not None:
            checks.need(db.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchone() ==
                        (expected_identity,), error)
        checks.need(db.execute("PRAGMA foreign_key_check").fetchone() is None and
                    db.execute("SELECT count(*) FROM Document").fetchone() == (document_count,) and
                    db.execute("SELECT count(*) FROM Page").fetchone() == (document_count,) and
                    db.execute("SELECT count(*) FROM RecipeRevision").fetchone() == (sum(recipe_counts),), error)
        rows = db.execute("""
            SELECT d.title, d.documentId, p.pageId, n.filename, p.ordinal, p.currentRecipeRevision,
                   b.byteSha256, b.byteCount, r.recipeRevision, r.parentRevision, r.canonicalRecipe, r.recipeSha256,
                   p.sourceId, r.sourceId, s.pixelSha256, s.width, s.height, s.conversionFingerprint
            FROM Document d JOIN Page p USING(documentId) JOIN LibraryScanName n USING(pageId)
            JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId) JOIN RecipeRevision r ON p.pageId=r.pageId
            ORDER BY d.title, r.recipeRevision LIMIT 5
        """).fetchall()
        entries = db.execute("SELECT byteSha256,byteCount FROM SourceBlob LIMIT 3").fetchall()
    checks.need(len(rows) == sum(recipe_counts) and all(row[12] == row[13] for row in rows), error)
    offset = 0
    for count in recipe_counts:
        history = rows[offset:offset + count]
        checks.need(all(row[:8] == history[0][:8] and row[4:6] == (0, count) and
                        row[8:10] == (revision, revision - 1 if revision > 1 else None)
                        for revision, row in enumerate(history, 1)), error)
        offset += count
    checks.need(len(entries) == document_count and dict(entries) == {row[6]: row[7] for row in rows}, error)
    return rows, dict(entries)


def verify_default_move_scan_history(source, predecessor, child, originals):
    """The ordinary Settings Move seeds a saved revision in the Default album and preserves both complete inputs."""
    error = "The reopened Default Move catalog did not preserve the two complete synthetic scan histories"
    default_rows, default_originals = read_synthetic_move_history(source, (2,), error)
    predecessor_rows, predecessor_originals = read_synthetic_move_history(predecessor, (2,), error)
    child_rows, child_originals = read_synthetic_move_history(child, (2, 2), error)
    checks.need(default_rows[0][0] == "Synthetic Settings backup" and predecessor_rows[0][0] == "Synthetic folder test" and
                default_originals.keys().isdisjoint(predecessor_originals) and
                child_rows == sorted(default_rows + predecessor_rows, key=lambda row: (row[0], row[8])) and
                child_originals == default_originals | predecessor_originals == originals, error)


def verify_isolated_default_move_history(predecessor, child, originals, conversion):
    """The isolated recovery case uses one unedited Default page; its test-owned private graph is disposed after readback."""
    error = "The isolated Default Move history did not preserve the two exact synthetic scans"
    added = dict((ISOLATED_ORIGINAL,))
    prior_rows, prior_originals = read_synthetic_move_history(predecessor, (2,), error)
    child_rows, child_originals = read_synthetic_move_history(child, (1, 2), error)
    new_page = child_rows[0]
    checks.need(re.fullmatch(r"android-imagedecoder-v2/api28/[0-9a-f]{16}/srgb-straight-white-exif-v1", conversion), error)
    # Independently derive the normalized RGB for the exact unprofiled 3×2 fixture.
    rgb = bytes.fromhex("ff000000ff000000ff3c3c3c787878ffffff")
    policy = conversion.encode("ascii")
    pixels = checks.sha256(b"pristinepage-source-pixels-v1\0" + pack(">I", len(policy)) + policy +
                           pack(">IIQ", 3, 2, len(rgb)) + rgb).hexdigest()
    recipe = json.dumps(dict(appearance={"kind": "none_v1"}, binary=None, denoise=None, detail=None, schemaVersion=1,
                             geometry=dict(kind="none_v1", outputQuarterTurns=0, schemaVersion=1,
                                           source=dict(orientationColorConversionVersion=conversion, sourcePixelHash=pixels,
                                                       sourceSize=dict(height=2, width=3)))),
                        sort_keys=True, separators=(",", ":")).encode("ascii")
    recipe_hash = checks.sha256(b"pristinepage-recipe-json-v1\0" + pack(">I", len(recipe)) + recipe).hexdigest()
    checks.need(new_page[0] == "Saved in Default before Move" and {new_page[6]: new_page[7]} == added and
                new_page[10:12] == (recipe, recipe_hash) and new_page[14:] == (pixels, 3, 2, conversion) and
                prior_rows[0][0] == "Synthetic folder test" and child_rows[1:] == prior_rows and
                prior_originals.keys().isdisjoint(added) and child_originals == prior_originals | added == originals and
                all(new_page[i] != prior_rows[0][i] for i in (1, 2, 12)), error)
    cli = shutil.which("sqlite3")
    checks.need(cli is not None, error)
    for path in (predecessor, child):
        observed = subprocess.run([cli, "-batch", "-bail", "-readonly", path, "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                                  capture_output=True, text=True, timeout=15, check=False)
        checks.need(observed.returncode == 0 and observed.stdout.splitlines() == ["ok"] and not observed.stderr, error)
