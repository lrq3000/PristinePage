"""Read-only evidence helpers; an admitted LDPlayer runner must supply all guest access."""
from contextlib import closing
from hashlib import sha256
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
from urllib.parse import unquote

import run_library_folder_picker_ldplayer as checks
from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence

FOLDER = r"PristinePage-tree-[a-f0-9]{12}"
HEX = r"[a-f0-9]{64}"
CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsExportsTheSelectedLibraryWithoutChangingItsSourceOrGrants"


def lines(*fields):
    return "\n".join(fields) + "\n"


def digest(value):
    return sha256(value.encode("ascii")).hexdigest()


def sealed_fields(value, count, maximum):
    error = "The Selected backup journal record is not canonical"
    checks.need(isinstance(value, str) and 0 < len(value) <= maximum and re.fullmatch(r"(?:[ -~]+\n)+", value), error)
    fields = value.splitlines()
    checks.need(len(fields) == count and digest(lines(*fields[:-1])) == fields[-1], error)
    return fields


def verify_selected_receipt(*, source, destination, operation, pointer, source_grant, source_marker, intent, completion):
    """Join the exact retained source binding to the independent private terminal envelope."""
    error = "The backup receipt does not bind the confirmed Selected source and destination"
    checks.need(source != destination and all(re.fullmatch(FOLDER, folder) for folder in (source, destination))
                and re.fullmatch(checks.UUID_TEXT, operation), error)
    issuing = sealed_fields(pointer, 7, 320)
    grant = sealed_fields(source_grant, 5, 4352)
    source_tip = checks.parse_move_fixture_marker(source_marker)
    checks.need(issuing[0] == "pristinepage-active-library-v2" and issuing[1] == source_tip[1] and
                re.fullmatch(r"[1-9][0-9]{0,18}", issuing[2]) and 2 <= int(issuing[2]) < 2**63 and
                re.fullmatch(checks.UUID_TEXT, issuing[3]) and issuing[4] == source_tip[2] and
                issuing[5] == digest(source_grant + source_marker) and
                grant[:2] == ["pristinepage-library-grant-v1", issuing[3]] and grant[2] in ("1", "3"), error)
    checks.require_bound_recipe_grant_destination(grant[3], f"/sdcard/Documents/{source}")
    fields = sealed_fields(intent, 23, 5000)
    checks.need(fields[:4] == ["pristinepage-selected-library-export-intent-v1", operation, *issuing[1:3]] and
                operation != issuing[3] and
                re.fullmatch(r"0|[1-9][0-9]{0,18}", fields[4]) and int(fields[4]) < 2**63 and
                re.fullmatch(r"[1-9][0-9]{0,18}", fields[5]) and int(fields[5]) < 2**63 and
                fields[18:21] == issuing[3:6] and re.fullmatch(HEX, fields[21]), error)
    target = sealed_fields(lines(*fields[6:11]), 5, 4352)
    checks.need(target[:3] == ["pristinepage-library-grant-v1", operation, "3"], error)
    checks.require_bound_recipe_grant_destination(target[3], f"/sdcard/Documents/{destination}")
    backup = checks.parse_move_fixture_marker(lines(*fields[11:18]))
    checks.need(backup[1] != source_tip[1] and backup[2] != source_tip[2] and backup[3] == "-" and
                completion == lines("pristinepage-selected-library-export-complete-v1", operation, digest(intent)), error)
    return backup[1], backup[2], int(backup[4]), backup[5]


def selected_settings_export_command(source, destination):
    checks.need(source != destination and all(re.fullmatch(FOLDER, folder) for folder in (source, destination)),
                "A Selected export requires two separate synthetic folders")
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
             "-e", "libraryFixtureFolder", destination, "-e", "librarySelectedBackupSourceFolder", source, checks.RUNNER)


def observe_selected_source_verification(private, pointer, source_marker):
    fields = sealed_fields(pointer, 7, 320)
    marker = checks.parse_move_fixture_marker(source_marker)
    checks.need(re.fullmatch(checks.UUID_TEXT, fields[3]) and fields[4] == marker[2],
                "The exact Selected source generation verification is not bound to the pointer")
    path = f"files/library-settings/folder-verifications/{fields[3]}-{fields[4]}"
    verification, proof = checks.read_stable_move_leaf(private, path, 256)
    checks.need(verification == source_marker, "The exact Selected source generation verification differs from the granted marker")
    return path, proof


def require_source_grant_delta(prior, current, wanted_uri):
    new_grants = set(current) - set(prior)
    checks.need(set(prior).issubset(current) and len(new_grants) == 1 and
                next(iter(new_grants))[:4] == (wanted_uri, True, "com.android.externalstorage", 3),
                "The exact source grant was not retained or destination access was persisted")


def verify_destination_parent(destination, child, witnessed_node):
    checks.need(child["directories"].get(f"/sdcard/Documents/{destination}") == witnessed_node,
                "The closed backup is not under its exact pre-writer destination parent")


def require_selected_backup_spends(records, leaves, destination_tree, parent, root, directories):
    checks.require_bound_recipe_grant_destination(destination_tree, parent)
    selected_id = unquote(destination_tree.rsplit("/", 1)[1])
    root_id = f"{selected_id}/{root.rsplit('/', 1)[1]}"
    checks.need(root == f"{parent}/{root_id.rsplit('/', 1)[1]}", "The backup child is not under its exact Files parent")

    def directory_row(document_id, path):
        node = re.fullmatch(r"directory:([0-9]+):([1-9][0-9]*)", directories.get(path, ""))
        checks.need(node, "The publication parent is not an independently identified directory")
        return f"{document_id}\t({node[1]}, {node[2]})"

    common = [directory_row(selected_id, parent), directory_row(root_id, root),
              directory_row(f"{root_id}/staging", f"{root}/staging")]
    parents = {name: digest("\n".join([*common, directory_row(f"{root_id}/{name}", f"{root}/{name}")]))
               for name in ("objects", "catalogs", "generations")}
    expected = {digest(path) + ".spent": proof for path, proof in leaves.items()}
    checks.need(records.keys() == expected.keys(), "The Selected attempt does not have every exact publication spend")
    for path, (content, length, node) in leaves.items():
        key = digest(path)
        spend = records[key + ".spent"]
        try:
            checks.verify_library_move_spend(spend, key, length, content, final_node=node)
            checks.need(spend.splitlines()[2] == parents[path.split("/", 1)[0]],
                        "The exact publication spend does not bind the independently observed parents")
        except (RuntimeError, UnicodeError) as invalid:
            raise RuntimeError("An exact publication spend does not match its closed leaf") from invalid


def observe_private_backup_attempt(private, attempt):
    def node():
        result = private("stat", "-c", "%F:%d:%i", attempt).strip()
        checks.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", result), "The private backup is not an identified directory")
        return result

    before = node()
    inventory = private("ls", "-A", "-1", attempt).splitlines()
    checks.need(2 <= len(inventory) <= 32 and len(inventory) == len(set(inventory)) and
                all(name in {"catalog.sqlite", "export.catalog.owner", "export.intent", "export.complete", "export.ack"} or
                    re.fullmatch(HEX + r"\.spent", name) for name in inventory), "The exact synthetic attempt has unexpected leaves")
    records = {name: checks.read_stable_move_leaf(private, f"{attempt}/{name}", 2 * 1024 * 1024, text=False)[1]
               for name in inventory}
    checks.need(node() == before and sorted(private("ls", "-A", "-1", attempt).splitlines()) == sorted(inventory),
                "The private backup attempt changed during readback")
    return dict(node=before, leaves=records)


def require_private_catalog_anchor(private, attempt, records):
    names = ("catalog.sqlite", "export.catalog.owner")
    identities = [private("stat", "-c", "%d:%i:%h", f"{attempt}/{name}").strip() for name in names]
    checks.need(identities == [":".join((*records[name]["node"][:2], "2")) for name in names] and identities[0] == identities[1],
                "The staged catalog does not have exactly two exact private names on the same inode")


def observe_backup_child(adb, destination, receipt):
    """Verify one newly published child, its closed marker/catalog and every projected original in the admitted guest."""
    library, generation, extent, catalog_hash = receipt
    checks.need(re.fullmatch(FOLDER, destination) and all(re.fullmatch(checks.UUID_TEXT, value) for value in (library, generation))
                and type(extent) is int and 512 <= extent <= 2 * 1024 * 1024 and extent % 512 == 0
                and re.fullmatch(HEX, catalog_hash), "Invalid exact Selected backup destination proof")
    parent = f"/sdcard/Documents/{destination}"
    folder = f"PristinePage-backup-{generation}"
    root = f"{parent}/{folder}"
    catalog_path = f"{root}/catalogs/{generation}.sqlite"
    expected_marker = lines("pristinepage-library-v1", library, generation, "-", "8", str(extent), catalog_hash)

    def shell(*args):
        return adb("shell", *args)

    def require_listing(path, expected):
        observed = shell("ls", "-A", "-1", path).splitlines()
        checks.need(sorted(observed) == sorted(expected), "Unexpected Selected backup children")

    def directory_nodes():
        paths = (parent, root, *(f"{root}/{name}" for name in ("catalogs", "generations", "objects", "staging")))
        nodes = {path: shell("stat", "-c", "%F:%d:%i", path).strip() for path in paths}
        checks.need(all(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", value) for value in nodes.values()) and
                    len(nodes) == len(set(nodes.values())), "The selected backup directories are not distinct physical nodes")
        return nodes

    directories = directory_nodes()
    require_listing(parent, [folder])
    require_listing(root, ["catalogs", "generations", "objects", "staging"])
    require_listing(f"{root}/catalogs", [f"{generation}.sqlite"])
    require_listing(f"{root}/generations", [f"{generation}.complete"])
    require_listing(f"{root}/staging", [])
    marker, marker_proof = checks.read_stable_move_leaf(shell, f"{root}/generations/{generation}.complete", 256)
    _, catalog_proof = checks.read_stable_move_leaf(shell, catalog_path, 2 * 1024 * 1024, text=False)
    checks.need(marker == expected_marker and catalog_proof["sha256"] == catalog_hash and
                int(catalog_proof["node"][2]) == extent, "The closed Selected backup differs from its private receipt")
    names = shell("ls", "-A", "-1", f"{root}/objects").splitlines()
    checks.need(0 < len(names) <= 16 and len(set(names)) == len(names) and all(re.fullmatch(HEX, name) for name in names),
                "The synthetic Selected backup did not contain its bounded distinct originals")
    originals = {}
    object_nodes = {}
    for name in names:
        _, proof = checks.read_stable_move_leaf(shell, f"{root}/objects/{name}", 2 * 1024 * 1024, text=False)
        checks.need(proof["sha256"] == name, "The Selected backup object bytes do not match their name")
        originals[name] = int(proof["node"][2])
        object_nodes[name] = proof["node"]
    require_listing(f"{root}/objects", names)
    require_listing(parent, [folder])
    checks.need(directory_nodes() == directories, "The Selected backup directories changed during readback")
    return dict(folder=root, catalogPath=catalog_path, directories=directories, marker=marker_proof, catalog=catalog_proof,
                originals=originals, objectNodes=object_nodes)


def verify_saved_projection(source, exported, originals):
    """Compare the closed SQLite rows of two bounded synthetic catalogs without using the app's projection code."""
    cli = shutil.which("sqlite3")
    checks.need(cli is not None, "The existing FTS4-capable SQLite CLI is required")
    # Compare complete authoritative rows, omitting only the reusable counters and private job/transaction tables.
    queries = {
        "Document": "* ORDER BY documentId",
        "Page": "* ORDER BY documentId, ordinal, pageId",
        "LibraryScanName": "* ORDER BY pageId",
        "RecipeRevision": "* ORDER BY pageId, recipeRevision",
        "UndoEntry": "* ORDER BY undoId",
        "SourceCaptureDay": "* ORDER BY sourceBlobId",
        "OcrResult": "* ORDER BY pageId",
        "SourceBlob": "sourceBlobId,byteSha256,byteCount,mime,encodedWidth,encodedHeight,relativePath,state,ingestTransactionId,createdAt ORDER BY sourceBlobId",
        "Source": "sourceId,sourceBlobId,pixelSha256,width,height,exifOrientation,conversionFingerprint,profileSha256,state,createdAt ORDER BY sourceId",
    }

    def read(path):
        path = Path(path).resolve(strict=True)
        checks.need(0 < path.stat().st_size <= 2 * 1024 * 1024 and
                    not any(Path(str(path) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")),
                    "The Selected export witness needs closed, bounded SQLite catalogs")
        integrity = subprocess.run([cli, "-batch", "-bail", "-readonly", str(path),
                                    "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                                   capture_output=True, text=True, timeout=15, check=True)
        checks.need(integrity.stdout.splitlines() == ["ok"], "The Selected export witness catalog failed integrity")
        with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
            version = db.execute("PRAGMA user_version").fetchone()
            identity = db.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchall()
            schema = [row for row in db.execute("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name LIMIT 129")
                      if row != ("table", "android_metadata", "android_metadata", "CREATE TABLE android_metadata (locale TEXT)")]
            checks.need(version == (8,) and len(schema) <= 128 and len(identity) == 1 and
                        isinstance(identity[0][0], str) and re.fullmatch(r"[0-9a-f]{32}", identity[0][0]),
                        "The selected catalog does not have its portable SQLite schema")
            rows = {}
            for table, query in queries.items():
                projection, order = query.split(" ORDER BY ", 1)
                rows[table] = db.execute(f"SELECT {projection} FROM {table} ORDER BY {order} LIMIT 129").fetchall()
            entries = db.execute("SELECT byteSha256,byteCount FROM SourceBlob LIMIT 129").fetchall()
            checks.need(all(len(items) <= 128 for items in rows.values()) and 0 < len(entries) <= 128 and
                        dict(entries) == originals and all(originals.get(name) == size for name, size in entries),
                        "The selected catalog did not project the independently verified originals")
            return rows, schema, identity

    expected, expected_schema, expected_identity = read(source)
    actual, actual_schema, actual_identity = read(exported)
    checks.need(expected_schema == actual_schema and expected_identity == actual_identity,
                "The Selected backup differs from the independently generated portable SQLite schema")
    checks.need(expected["Document"] and expected["Page"] and expected["RecipeRevision"] and expected == actual,
                "The Selected backup lost or changed saved catalog rows")


def run_selected_export_witness(run, adb, refresh_target, command, preserve, *,
                                case=CASE, prefix="selected-export", timeout=300, on_terminal_failure=None):
    def read_boot():
        result = adb("shell", "settings", "get", "global", "boot_count").strip()
        checks.need(re.fullmatch(r"[1-9][0-9]{0,9}", result) and int(result) < 2**31, "The exact writer boot is unavailable")
        return result

    refresh_target()
    boot = read_boot()

    def require_boot():
        refresh_target()
        checks.need(read_boot() == boot, "The Selected Export writer boot changed")

    run.writer_may_be_active = True
    try:
        transcript = adb(*command, timeout=timeout, allowed=(0, 1))
        run.path(f"{prefix}-instrumentation.txt").write_text(transcript, encoding="utf-8")
        result = checks.read_results(transcript, (case,))
    except BaseException as failure:
        try:
            run.save(run.path(f"{prefix}-writer-uncertain.json"),
                     dict(boot=boot, generation=run.generation, failureType=type(failure).__name__, replayPermitted=False), durable=True)
            require_boot()
            await_writer_exit_with_evidence(run, adb, None, require_boot, f"{prefix}-writer-process-refusal.json")
            require_boot()
            # A same-boot snapshot still cannot exclude an instrumentation dispatch queued in Android.
            run.save(run.path(f"{prefix}-writer-process-observation.json"),
                     dict(boot=boot, packagesAbsentAtObservation=True, dispatchEnded=False, replayPermitted=False), durable=True)
        except Exception as observation:
            failure.add_note(f"{prefix} process observation unavailable: {observation}")
        failure.add_note("Exact instrumentation termination is unproved; no normal readback or shutdown is admitted.")
        raise
    run.writer_may_be_active = False
    try:
        if result == ([], [case]) and on_terminal_failure is not None:
            on_terminal_failure()
    finally:
        preserve()
    checks.need(result == ([case], []), f"The one-shot {prefix} witness did not pass; do not replay")


def exercise_selected_settings_export(run, adb, refresh_target, storage, fixture, inventory, source, destination):
    """One real writer on the caller's exact admitted app/test pair. The caller owns install, boot and verified release."""
    command = selected_settings_export_command(source, destination)
    source_path, destination_path = (f"/sdcard/Documents/{folder}" for folder in (source, destination))
    checks.need(0 < len(inventory) <= 20, "Require the independently authored populated source fixture")
    marker_leaf, = (leaf for leaf in inventory if leaf.startswith("generations/"))
    catalog_leaf, = (leaf for leaf in inventory if leaf.startswith("catalogs/"))

    def shell(*args):
        return adb("shell", *args)

    def private(*args):
        return adb("shell", "run-as", checks.APP, *args)

    def read_private(path, limit):
        return checks.read_stable_move_leaf(private, path, limit)

    def source_nodes():
        proofs = {}
        checks.verify_unchanged_settings_destination(adb, source_path, inventory)
        for relative in (".", "catalogs", "generations", "objects"):
            value = shell("stat", "-c", "%F:%d:%i", source_path if relative == "." else f"{source_path}/{relative}").strip()
            checks.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", value), "Selected source directory identity is unavailable")
            proofs[relative] = value
        checks.need(len(set(proofs.values())) == len(proofs), "Selected source directory identities overlap")
        for relative, expected in sorted(inventory.items()):
            _, proof = checks.read_stable_move_leaf(shell, f"{source_path}/{relative}", 2 * 1024 * 1024, text=False)
            checks.need(proof["sha256"] == expected, "The independent source inventory changed")
            proofs[relative] = proof
        return proofs

    refresh_target()
    checks.require_selected_cold_process(adb, None)
    prior_grants = checks.read_app_persisted_grants(adb, with_created=True)
    baseline = source_nodes()
    destination_node = shell("stat", "-c", "%F:%d:%i", destination_path).strip()
    checks.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", destination_node) and
                destination_node != baseline["."] and not shell("ls", "-A", "-1", destination_path).strip(),
                "Require one fresh empty non-aliased Selected Export parent")
    run.save(run.path("selected-export-before.json"), dict(source=baseline, destinationNode=destination_node, grants=prior_grants), durable=True)
    checks.spend_settings_retry(storage, "selected-settings-export-v1",
                                dict(generation=run.generation, source=source, destination=destination))
    def preserve():
        refresh_target()
        after = source_nodes()
        run.save(run.path("selected-export-source-after.json"), after, durable=True)
        checks.need(after == baseline and shell("stat", "-c", "%F:%d:%i", destination_path).strip() == destination_node,
                    "The source or exact destination parent changed; do not repeat the test")
    run_selected_export_witness(run, adb, refresh_target, command, preserve)
    witness_path = f"files/library-settings-selected-backup-evidence-{destination}"
    witness_text, witness_proof = read_private(witness_path, 1024)
    witness = witness_text.splitlines()
    checks.need(len(witness) == 11 and witness[:2] == [source, destination] and
                 all(re.fullmatch(checks.UUID_TEXT, value) for value in witness[2:5]) and
                 witness[5] == f"PristinePage-backup-{witness[4]}" and re.fullmatch(HEX, witness[6]) and
                 all(re.fullmatch(r"[1-9][0-9]{0,6}", value) for value in witness[7:10]) and re.fullmatch(HEX, witness[10]),
                "The native witness did not bind one exact Selected publication")
    operation = witness[2]
    private_settings = "files/library-settings"
    pointer, pointer_proof = read_private(f"{private_settings}/active-library", 320)
    checks.need(digest(pointer) == witness[6], "The exact Selected source pointer changed")
    source_id = sealed_fields(pointer, 7, 320)[3]
    checks.need(re.fullmatch(checks.UUID_TEXT, source_id), "Unexpected private Selected source identifier")
    grant, grant_proof = read_private(f"{private_settings}/folder-grants/{source_id}", 4352)
    source_marker = checks.read_stable_move_leaf(shell, f"{source_path}/{marker_leaf}", 256)[0]
    attempt = f"files/library-out-{operation}"
    intent, intent_proof = read_private(f"{attempt}/export.intent", 5000)
    completion, completion_proof = read_private(f"{attempt}/export.complete", 256)
    receipt = verify_selected_receipt(source=source, destination=destination, operation=operation, pointer=pointer,
                                      source_grant=grant, source_marker=source_marker,
                                      intent=intent,
                                      completion=completion)
    verification_path, verification_proof = observe_selected_source_verification(private, pointer, source_marker)
    checks.need(list(receipt[:2]) == witness[3:5] and intent.splitlines()[21] == witness[10],
                "The live Selected witness and the receipt's generation or source root differ")
    child = observe_backup_child(adb, destination, receipt)
    verify_destination_parent(destination, child, destination_node)
    intent_fields = intent.splitlines()
    checks.need(intent_fields[4:6] == destination_node.split(":")[1:],
                "The exact Selected intent does not identify the independently observed destination directory")
    copied = run.path("selected-export-catalog.sqlite")
    adb("pull", child["catalogPath"], copied, timeout=25)
    original = fixture / catalog_leaf
    checks.need(copied.stat().st_size == receipt[2] and checks.sha(copied) == receipt[3] and
                checks.sha(original) == inventory[catalog_leaf], "The selected catalog changed across the host readback")
    verify_saved_projection(original, copied, child["originals"])
    grants = checks.read_app_persisted_grants(adb, with_created=True)
    require_source_grant_delta(prior_grants, grants, grant.splitlines()[3])
    private_attempt = observe_private_backup_attempt(private, attempt)
    leaves = private_attempt["leaves"]
    spends = {}
    for name in leaves:
        if name.endswith(".spent"):
            spend, proof = read_private(f"{attempt}/{name}", 512)
            checks.need(proof == leaves[name], "A Selected publication spend changed")
            spends[name] = spend
    generation = receipt[1]
    require_selected_backup_spends(spends, {
        f"catalogs/{generation}.sqlite": (receipt[3], receipt[2], child["catalog"]["node"][:2]),
        f"generations/{generation}.complete": (child["marker"]["sha256"], int(child["marker"]["node"][2]), child["marker"]["node"][:2]),
        **{f"objects/{key}": (key, length, child["objectNodes"][key][:2]) for key, length in child["originals"].items()},
    }, intent_fields[9], destination_path, child["folder"], child["directories"])
    checks.need(leaves.keys() == spends.keys() | {"catalog.sqlite", "export.catalog.owner", "export.intent", "export.complete"} and
                leaves["catalog.sqlite"] == leaves["export.catalog.owner"] and leaves["catalog.sqlite"]["sha256"] == receipt[3] and
                int(leaves["catalog.sqlite"]["node"][2]) == receipt[2] and
                leaves["export.intent"] == intent_proof and leaves["export.complete"] == completion_proof,
                "The Selected backup did not retain its exact committed private attempt")
    require_private_catalog_anchor(private, attempt, leaves)
    checks.need(source_nodes() == baseline and observe_backup_child(adb, destination, receipt) == child,
                 "The independently verified source or backup changed during final readback")
    for path, budget, proof in ((witness_path, 1024, witness_proof), (f"{private_settings}/active-library", 320, pointer_proof),
                                (f"{private_settings}/folder-grants/{source_id}", 4352, grant_proof),
                                (verification_path, 256, verification_proof)):
        checks.need(read_private(path, budget)[1] == proof, "A private Selected export binding changed during final readback")
    checks.need(observe_private_backup_attempt(private, attempt) == private_attempt, "The committed private Selected attempt changed")
    run.save(run.path("selected-export-outcome.json"),
             dict(operation=operation, receipt=receipt, child=child, grants=grants, replayPermitted=False,
                   privateAttempt=private_attempt, privateBindings=dict(pointer=pointer_proof, grant=grant_proof,
                                                                         verification=verification_proof, witness=witness_proof)), durable=True)
    return operation
