"""Independently read the closed state of one synthetic Default retirement fixture."""

from base64 import b64decode
from contextlib import closing
import os
import re
import shutil
import sqlite3
import subprocess

from default_populated_move_readback import ISOLATED_ORIGINAL, checks as c, read_synthetic_move_history, sealed_fields
from run_ordinary_default_move_ldplayer import default_move_source_identity


RETIRE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#confirmedRetirementReclaimsOnlyTheDefaultOriginalAfterAnAcknowledgedMove"
PIN_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#retirementRefusesAnOldOriginalStillPinnedByItsFrozenExport"
INTERRUPTED_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#interruptedRetirementKeepsTheExactPrivateCustodyCopy"

PORTABLE_V8_IDENTITY = "651bb494aea4ddf4c27c21a98d1289fb"
PRIVATE_V9_IDENTITY = "79c1f803c740ccd084ecb9a90a6141ce"


def verify_retirement_history(portable, private_v9, error):
    with portable.open("rb") as source:
        c.need(source.read(20)[18:20] == b"\x01\x01", error)
    history = read_synthetic_move_history(portable, (1,), error, expected_version=8, expected_identity=PORTABLE_V8_IDENTITY)
    private = read_synthetic_move_history(private_v9, (1,), error, expected_version=9, expected_identity=PRIVATE_V9_IDENTITY)
    c.need(history == private, error)
    return history


def private_catalog(private, remote, path):
    maximum = 2 * 1024 * 1024
    parent, name = remote.rsplit("/", 1)
    c.need(private("ls", "-A", "-1", parent).splitlines() == [name], "The retained private catalog has sidecars")
    _, before = c.read_stable_move_leaf(private, remote, maximum, text=False)
    # run-as reads only the bounded fixture database. No copy is written to shared storage in the guest.
    encoded = private("sh", "-c", f"'head -c {maximum + 1} {remote} | base64'")
    body = b64decode("".join(encoded.splitlines()), validate=True)
    c.need(len(body) == int(before["node"][2]) and c.sha256(body).hexdigest() == before["sha256"] and
           c.read_stable_move_leaf(private, remote, maximum, text=False)[1] == before and
           private("ls", "-A", "-1", parent).splitlines() == [name], "The retained private catalog changed")
    with path.open("xb") as copy:
        copy.write(body)
    return before


def custody_inventory(path, digest, extent, pinned):
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro&immutable=1", uri=True)) as database:
        c.need(database.execute("PRAGMA foreign_key_check").fetchone() is None, "Invalid private retirement catalog")
        rows = database.execute("""
            SELECT b.sourceBlobId, t.transactionId, t.sealSha256
            FROM SourceBlob b JOIN FileTransaction t ON t.transactionId=b.ingestTransactionId
            JOIN ImportSession i ON i.transactionId=t.transactionId AND i.sessionId=t.ownerId
            WHERE b.byteSha256=? AND b.byteCount=? AND t.kind='INGEST' AND t.state='COMMITTED' AND i.state='COMMITTED'
            LIMIT 2
        """, (digest, extent)).fetchall()
        pins = database.execute("""
            SELECT e.snapshotId, a.artifactId, a.byteSha256, a.byteCount, t.transactionId, t.sealSha256
            FROM ExportPage e JOIN SourceBlob b ON b.sourceBlobId=e.sourceBlobId
            JOIN ExportSnapshot s ON s.snapshotId=e.snapshotId
            JOIN ExportArtifact a ON a.snapshotId=s.snapshotId AND a.ordinal=0
            JOIN FileTransaction t ON t.finalPath=a.relativePath AND t.kind='EXPORT' AND t.state='COMMITTED'
            JOIN SourceReference r ON r.sourceId=e.sourceId AND r.ownerType='EXPORT_PAGE'
                AND r.ownerId='export-page-v1/' || e.snapshotId || '/' || e.ordinal
            WHERE b.byteSha256=? AND b.byteCount=? AND e.ordinal=0 AND s.state='PRIVATE_READY' AND a.state='READY'
            LIMIT 2
        """, (digest, extent)).fetchall()
    c.need(len(rows) == 1 and len(pins) == int(pinned), "The exact private ingest or frozen owner is missing")
    return rows[0], pins[0] if pinned else None


def readback(run, adb, private, folder, empty, boot, grants, *, pinned, interrupted=False):
    root, nodes = empty
    left, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    scope = f"files/library-default-retirement-{folder}"
    files = f"{scope}/files"
    store = f"{files}/store"
    settings = f"{files}/library-settings"
    retirement = f"{files}/library-default-retirement-v1"
    digest, extent = ISOLATED_ORIGINAL
    error = "The closed Default retirement fixture differs from the expected state"
    guest = lambda *args: adb("shell", *args)
    retained_leaves = {}

    def leaf(path, limit, *, text=True):
        value, identity = c.read_stable_move_leaf(private, path, limit, text=text)
        retained_leaves[path] = (limit, identity)
        return value, identity

    c.need(root == f"{parent}/{left}" and set(nodes) == {parent, root} and
           all(guest("stat", "-c", "%F:%d:%i", path).strip() == node for path, node in nodes.items()) and
           guest("ls", "-A", "-1", parent).splitlines() == [left], error)
    marker_names = guest("ls", "-A", "-1", f"{root}/generations").splitlines()
    c.need(len(marker_names) == 1 and re.fullmatch(c.UUID_TEXT + r"\.complete", marker_names[0]), error)
    operation = marker_names[0].removesuffix(".complete")
    marker_path = f"generations/{operation}.complete"
    marker, _ = c.read_stable_move_leaf(guest, f"{root}/{marker_path}", 256)
    fields = c.parse_move_fixture_marker(marker)
    c.need(fields[2] == operation and fields[3] == "-", error)
    catalog = f"catalogs/{operation}.sqlite"

    def hash_record(body):
        return c.sha256(body.encode("ascii")).hexdigest()

    published = {marker_path: hash_record(marker), catalog: fields[5], f"objects/{digest}": digest}
    c.verify_unchanged_settings_destination(adb, root, published, extra_names={"staging"})
    c.need(guest("ls", "-A", "-1", f"{root}/staging").splitlines() == [], error)
    grants_now = c.read_app_persisted_grants(adb, with_created=True)
    added = set(grants_now) - set(grants)
    c.need(set(grants) <= set(grants_now) and len(added) == 1, error)
    grant, _ = leaf(f"{settings}/folder-grants/{operation}", 4352)
    grant_fields = sealed_fields(grant, 5, 4352)
    tree = grant_fields[3]
    c.require_bound_recipe_grant_destination(tree, root)
    c.need(grant_fields[:3] == ["pristinepage-library-grant-v1", operation, "3"] and
           next(iter(added))[:4] == (tree, True, "com.android.externalstorage", 3), error)
    origin, _ = leaf(f"{settings}/default-origin", 320)
    pointer, _ = leaf(f"{settings}/active-library", 320)
    verification, _ = leaf(f"{settings}/folder-verifications/{operation}-{operation}", 256)
    c.need(c.default_settings_pointer_id(origin, 1) == fields[1] and verification == marker and
           pointer == c.move_pointer(marker, 2, grant), error)
    attempt = f"{files}/library-empty-move-v1/{operation}"
    completion, _ = leaf(f"{attempt}/move-empty.complete", 512)
    ack, _ = leaf(f"{attempt}/move-empty.ack", 512)
    intent, _ = leaf(f"{attempt}/move-empty.intent", 10 * 1024)
    intent_fields = sealed_fields(intent, 20, 10 * 1024)
    before, _ = leaf(f"{scope}/retirement-before.txt", 512)
    before_lines = before.splitlines()
    c.need(len(before_lines) == 6 and before == "\n".join(before_lines) + "\n" and
           before_lines[:2] == ["pristinepage-default-retirement-before-v1", operation] and
           re.fullmatch(r"[1-9][0-9]*:[0-9]+:[1-9][0-9]*", before_lines[2]) and
           all(re.fullmatch(r"[0-9a-f]{64}", value) for value in before_lines[3:5]) and
           re.fullmatch(c.UUID_TEXT, before_lines[5]), error)
    mount, device, inode = before_lines[2].split(":")
    destination_key = hash_record(f"pristinepage-selected-root-v1\n{tree}\nObservation(mount={mount}, identity=Identity(device={device}, inode={inode}))")
    physical = default_move_source_identity(private, scope + "/")
    c.need(intent_fields[:5] == ["pristinepage-empty-destination-move-intent-v1", "DEFAULT", fields[1], "1", boot] and
           intent_fields[5:7] == [physical["sourceKey"], destination_key] and
           "\n".join(intent_fields[7:12]) + "\n" == grant and "\n".join(intent_fields[12:19]) + "\n" == marker and
           completion == f"pristinepage-empty-destination-move-complete-v1\n{operation}\n{hash_record(intent)}\n" and
           ack == f"pristinepage-empty-destination-move-adopted-v1\n{operation}\n{hash_record(completion)}\n2\n", error)
    c.need(not (pinned and interrupted), "The retirement fixture must exercise one disposition")
    prefix = "retirement-pinned" if pinned else "retirement-interrupted" if interrupted else "retirement-removed"
    local_database = run.path(prefix + "-private.sqlite")
    private_db = private_catalog(private, f"{scope}/databases/pristinepage.db", local_database)
    retained_leaves[f"{scope}/databases/pristinepage.db"] = (2 * 1024 * 1024, private_db)
    (local, transaction, seal_hash), frozen = custody_inventory(local_database, digest, extent, pinned)
    c.need(all(re.fullmatch(c.UUID_TEXT, value) for value in (local, transaction)) and
           private_db["sha256"] == before_lines[3] and seal_hash == before_lines[4] and local == before_lines[5] and
           private("ls", "-A", "-1", f"{store}/sources").splitlines() == [local], error)
    source = f"{store}/sources/{local}"
    _, seal = leaf(f"{store}/staging/{transaction}/seal.json", 1024 * 1024, text=False)
    c.need(seal["sha256"] == seal_hash, error)
    c.need(set(private("ls", "-A", "-1", source).splitlines()) == ({"original.bin", "unrelated-fixture"} if pinned else {"unrelated-fixture"}) and
           private("cat", f"{source}/unrelated-fixture") == "keep this", error)
    if pinned:
        snapshot, artifact, artifact_hash, artifact_bytes, export_tx, export_seal = frozen
        c.need(all(re.fullmatch(c.UUID_TEXT, value) for value in (snapshot, artifact, export_tx)) and
               export_tx != transaction and 0 < artifact_bytes <= 2 * 1024 * 1024 and
               re.fullmatch(r"[0-9a-f]{64}", export_seal), error)
        export_path = f"{store}/exports/{snapshot}/{artifact}.bin"
        export_seal_path = f"{store}/staging/{export_tx}/derived-seal.json"
        _, exported = leaf(export_path, artifact_bytes, text=False)
        _, derived_seal = leaf(export_seal_path, 1024 * 1024, text=False)
        c.need((exported["sha256"], int(exported["node"][2])) == (artifact_hash, artifact_bytes) and
               derived_seal["sha256"] == export_seal, error)
        _, retained = leaf(f"{source}/original.bin", extent, text=False)
        c.need("library-default-retirement-v1" not in private("ls", "-A", "-1", files).splitlines() and
               (retained["sha256"], int(retained["node"][2])) == (digest, extent), error)
    else:
        terminal_name = "original.owner" if interrupted else "retirement.complete"
        c.need(set(private("ls", "-A", "-1", retirement).splitlines()) == {"retirement.intent", terminal_name}, error)
        record, _ = leaf(f"{retirement}/retirement.intent", 384)
        c.need(record == f"pristinepage-default-retirement-intent-v1\n{operation}\n{hash_record(ack)}\n{pointer.splitlines()[5]}\n{local}\n{extent}\n{digest}\n", error)
        if interrupted:
            _, custody = leaf(f"{retirement}/original.owner", extent, text=False)
            c.need((custody["sha256"], int(custody["node"][2])) == (digest, extent), error)
        else:
            terminal, _ = leaf(f"{retirement}/retirement.complete", 128)
            c.need(terminal == f"pristinepage-default-retirement-complete-v1\n{hash_record(record)}\n", error)
    path = run.path(prefix + "-destination.sqlite")
    c.need(not path.exists(), "The new independent catalog evidence path is already occupied")
    adb("pull", f"{root}/{catalog}", path, timeout=30)
    c.need((path.stat().st_size, c.sha(path)) == (int(fields[4]), fields[5]), error)
    history, originals = verify_retirement_history(path, local_database, error)
    c.need(len(history) == 1 and history[0][0] == "Synthetic Default retirement" and originals == {digest: extent}, error)
    sqlite = shutil.which("sqlite3")
    c.need(sqlite is not None, "The independent SQLite reader is unavailable")
    database = str(path.resolve(strict=True))
    vfs = []
    if os.name == "nt":
        vfs = ["-vfs", "win32-longpath"]
        database = "\\\\?\\UNC\\" + database[2:] if database.startswith("\\\\") else "\\\\?\\" + database
    cli = subprocess.run([sqlite, "-batch", "-bail", "-readonly", *vfs, database, "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                         check=True, capture_output=True, text=True, timeout=15)
    c.need(cli.stdout.splitlines() == ["ok"] and not cli.stderr, error)
    verified = dict(boot=boot, operation=operation, folder=folder, pointer=pointer, database=private_db, seal=seal, root=root,
                    nodes=nodes, source=source, retirement=retirement, retainedLeaves=retained_leaves, published=published,
                    destinationSha256=fields[5], original=digest, pinned=pinned, interrupted=interrupted, grants=grants_now,
                    replayPermitted=False)
    run.save(run.path(prefix + "-outcome.json"), verified, durable=True)
    return verified


def require_preserved(adb, private, evidence):
    root = evidence["root"]
    source, retirement, pinned = (evidence[key] for key in ("source", "retirement", "pinned"))
    error = "A verified earlier retirement fixture changed"
    c.verify_unchanged_settings_destination(adb, root, evidence["published"], extra_names={"staging"})
    c.need(all(adb("shell", "stat", "-c", "%F:%d:%i", path).strip() == expected for path, expected in evidence["nodes"].items()) and
           adb("shell", "ls", "-A", "-1", f"{root}/staging").splitlines() == [] and
           set(private("ls", "-A", "-1", source).splitlines()) == ({"original.bin", "unrelated-fixture"} if pinned else {"unrelated-fixture"}) and
           private("cat", f"{source}/unrelated-fixture") == "keep this", error)
    if pinned:
        directory, reserved = retirement.rsplit("/", 1)
        c.need(reserved not in private("ls", "-A", "-1", directory).splitlines(), error)
    else:
        terminal_name = "original.owner" if evidence["interrupted"] else "retirement.complete"
        c.need(set(private("ls", "-A", "-1", retirement).splitlines()) == {"retirement.intent", terminal_name}, error)
    scope = source.split("/files/store/")[0]
    c.need(private("ls", "-A", "-1", f"{scope}/databases").splitlines() == ["pristinepage.db"], error)
    c.need(all(c.read_stable_move_leaf(private, path, limit, text=False)[1] == identity
               for path, (limit, identity) in evidence["retainedLeaves"].items()), error)
    c.need(private("ls", "-A", "-1", f"{scope}/databases").splitlines() == ["pristinepage.db"], error)
