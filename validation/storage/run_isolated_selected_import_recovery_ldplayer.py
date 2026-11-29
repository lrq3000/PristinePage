"""One same-process Selected Import recovery witness on the retained Export guest."""

from contextlib import closing
import json
import os
from pathlib import Path
import re
from shlex import quote
import shutil
import sqlite3
import subprocess
import sys
from uuid import uuid4

from retain_test_apk import retain_apk
from run_default_settings_import_ldplayer import write_inputs
from run_isolated_default_move_recovery_ldplayer import observe_destination
from run_selected_recipe_death_ldplayer import (
    GUEST_PURPOSE, await_writer_exit_with_evidence, grant_fingerprint, require_guest_documents, require_local_transport, require_released_slot,
)
from run_selected_settings_export_ack_ldplayer import c, observe_retained_selected_export, preserved_json
from run_settings_move_cold_handoff import require_isolated_files_manifest
from run_settings_move_interlock_ldplayer import install_successor, verify_reviewed_successor
from selected_settings_export_readback import HEX, observe_private_backup_attempt, sealed_fields


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#reconnectAdoptsACompletedSelectedImportWithoutReplayingTheWriter"
COLD_WRITE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#withholdsSelectedImportBeforePointerReplacement"
COLD_READ_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#coldProcessReconnectsTheCompletedSelectedImport"
INSTALL = "isolated-selected-import-reviewed-test-install-v1"
WRITE = "isolated-selected-import-recovery-v1"
REVIEW = "isolated-selected-import-recovery-review.json"
START = re.compile(r"\bI am_proc_start:\s*\[0,[1-9][0-9]*,[0-9]+,"
                   r"app\.pristinepage\.debug(?:\.test)?(?::[^,]+)?,")
INSTRUMENTED_START = re.compile(r"\s*[0-9]+\.[0-9]+\s+[0-9]+\s+[0-9]+\s+I am_proc_start:\s*"
                                r"\[0,([1-9][0-9]{0,8}),[0-9]+,app\.pristinepage\.debug,"
                                r"(?:added application,app\.pristinepage\.debug|instrumentation,"
                                r"app\.pristinepage\.debug\.test/androidx\.test\.runner\.AndroidJUnitRunner)\]")


def new_package_starts(anchor, log):
    rows = log.splitlines()
    c.need(anchor and rows.count(anchor) == 1, "The scoped process-start log has no unique surviving anchor")
    return [row for row in rows[rows.index(anchor) + 1:] if START.search(row)]


def last_event(adb):
    # A scoped infrastructure marker, never a body from another event tag or a destructive log clear.
    command = 'events=$(logcat -b events -d -t 1500 -v epoch -s am_proc_start:I) || exit 72; printf "%s\\n" "$events" | tail -n 1'
    rows = adb("shell", command, timeout=8).splitlines()
    events = [row for row in rows if re.match(r"^\s*[0-9]+\.[0-9]+\s+.*\bI am_proc_start:", row)]
    c.need(len(events) == 1 and len(events[0]) <= 2048, "The scoped process-start log anchor is unknown")
    return events[0]


def package_starts(adb, anchor):
    # A row limit counts unrelated events before tag filtering. Search the existing ring, then require the exact anchor.
    command = "events=$(logcat -b events -d -v epoch -s am_proc_start:I) || exit 72; "
    command += f"printf '%s\\n' \"$events\" | grep -F -e {quote(anchor)} -e ',app.pristinepage.debug'"
    log = adb("shell", command, timeout=10)
    c.need(len(log.encode("utf8")) <= 64 * 1024, "The scoped process-start window exceeds its budget")
    return new_package_starts(anchor, log)


def require_instrumentation_start(starts, expected_pid=None):
    event = INSTRUMENTED_START.fullmatch(starts[0]) if len(starts) == 1 else None
    c.need(event is not None and (expected_pid is None or int(event[1]) == expected_pid),
           "Require exactly one attributed instrumentation start and no companion process")
    return int(event[1])


def run_observed_import(run, adb, current, command, preserve, terminal_failure, quiet_anchor, private, scope, challenge, spend):
    current()
    c.require_selected_cold_process(adb, None)
    c.need(not package_starts(adb, quiet_anchor), "A scoped package started during installation or fixture staging")
    current()
    spend()
    run.writer_may_be_active = True
    try:
        output = adb(*command, timeout=275, allowed=(0, 1))
        run.path("selected-import-instrumentation.txt").write_text(output, encoding="utf8")
        result = c.read_results(output, (CASE,))
        c.need(result in (([CASE], []), ([], [CASE])), "Uncertain isolated Import dispatch; do not release or replay")
        current()
        starts = package_starts(adb, quiet_anchor)
        pid = require_instrumentation_start(starts)
        await_writer_exit_with_evidence(run, adb, str(pid), current, "selected-import-process-refusal.json")
        current()
        c.need(package_starts(adb, quiet_anchor) == starts, "A scoped package started after the exact instrumentation")
        if result == ([CASE], []):
            evidence, _ = c.read_stable_move_leaf(private, f"files/{scope}/import-process-proof.txt", 128)
            c.need(evidence == f"{challenge}\n{pid}\n", "The native Import proof does not belong to the identified PID and challenge")
        run.save(run.path("selected-import-package-starts.json"), dict(pid=pid, starts=starts, challenge=challenge), durable=True)
        current()
    except BaseException as failure:
        try:
            run.save(run.path("selected-import-writer-uncertain.json"),
                     dict(generation=run.generation, failure=type(failure).__name__, replayPermitted=False), durable=True)
        except Exception as secondary:
            failure.add_note(f"Could not save uncertainty evidence: {secondary}")
        raise
    run.writer_may_be_active = False
    if result == ([], [CASE]):
        terminal_failure()
    preserve()
    c.need(result == ([CASE], []), "The one-shot isolated Selected Import reported a terminal failure; do not replay")


def verify_exact_histories(left, right, child):
    def read(path):
        c.need(0 < path.stat().st_size <= 2 * 1024 * 1024 and
               not any(Path(str(path) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")),
               "The Selected Import history requires an exact closed catalog")
        with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
            history = db.execute("""
                SELECT n.filename,p.pageId,p.sourceId,p.currentRecipeRevision,
                       r.recipeRevision,r.parentRevision,r.sourceId,r.recipeSchemaVersion,r.canonicalRecipe,r.recipeSha256,
                       s.sourceBlobId,s.pixelSha256,s.width,s.height,s.exifOrientation,s.conversionFingerprint,s.profileSha256,
                       b.byteSha256,b.byteCount,b.mime,b.encodedWidth,b.encodedHeight,b.relativePath
                  FROM Page p JOIN LibraryScanName n USING(pageId) JOIN RecipeRevision r USING(pageId)
                  JOIN Source s ON s.sourceId=p.sourceId JOIN SourceBlob b ON b.sourceBlobId=s.sourceBlobId
                 ORDER BY n.filename,r.recipeRevision LIMIT 5
            """).fetchall()
            pins = db.execute("""
                SELECT ownerType,ownerId,sourceId FROM SourceReference
                WHERE ownerType IN ('PAGE','RECIPE_HISTORY') ORDER BY ownerType,ownerId,sourceId LIMIT 7
            """).fetchall()
        return history, pins

    (a, p), (b, q), (actual, pins) = map(read, (left, right, child))
    c.need(len(a) == len(b) == 2 and actual == sorted(a + b, key=lambda row: (row[0], row[4])),
           "Selected Import did not preserve exact canonical recipe history and original bindings")
    c.need(len(p) == len(q) == 3 and pins == sorted(p + q), "Selected Import did not preserve exact logical source pins")


def require_cutover(pointer, predecessor, child, grant, destination, *, before_adoption=False):
    fields = sealed_fields(grant, 5, 4352)
    c.need(fields[0] == "pristinepage-library-grant-v1" and fields[2] == "3", "Invalid isolated writer grant")
    c.require_bound_recipe_grant_destination(fields[3], destination)
    issuing = c.move_pointer(predecessor, 2, grant)
    expected = issuing if before_adoption else c.move_pointer(child, 3, grant)
    c.need(pointer == expected, "Invalid isolated Selected Import pointer cutover")
    return issuing


def verify_descriptor_proof(text, source, destination, destination_uri, roots, payloads):
    rows = text.splitlines()
    c.need(len(rows) == 9 and rows[0] == "import-descriptor-v1" and rows[3] == destination_uri,
           "The isolated Import descriptor evidence is not bound to its exact trees")
    src_uri, dst_uri = rows[1], rows[3]
    c.require_bound_recipe_grant_destination(src_uri, source)
    c.require_bound_recipe_grant_destination(dst_uri, destination)

    def directory(value):
        c.need(re.fullmatch(r"[1-9][0-9]{0,18}:[0-9]{1,19}:[1-9][0-9]{0,18}", value),
               "Invalid descriptor-backed directory identity")
        return value.split(":")

    def root_key(uri, node):
        mount, dev, inode = directory(node)
        return c.sha256(f"pristinepage-selected-root-v1\n{uri}\nObservation(mount={mount}, identity=Identity(device={dev}, inode={inode}))"
                        .encode("ascii")).hexdigest()

    c.need((root_key(dst_uri, rows[4]), root_key(src_uri, rows[2])) == roots and
           rows[2] != rows[4] and directory(rows[2])[:2] == directory(rows[4])[:2],
           "The descriptor identities do not match both independent intent roots")
    root = c.unquote(dst_uri.rsplit("/", 1)[1])
    generation, = (leaf.removeprefix("generations/").removesuffix(".complete")
                   for leaf in payloads if leaf.startswith("generations/"))
    stage = f"{root}/merge-staging-{generation}"
    root_mount, root_dev, root_inode = directory(rows[4])
    stage_mount, stage_dev, stage_inode = directory(rows[5])
    c.need((root_mount, root_dev) == (stage_mount, stage_dev) and root_inode != stage_inode,
           "The exact provider staging directory is not disjoint")
    parents, parent_nodes, final_nodes = {}, set(), set()
    for row in rows[6:]:
        leaf, parent, final = row.split("\t")
        mount, dev, inode = directory(parent)
        final_node = final.split(":")
        c.need(leaf in payloads and leaf not in parents and (mount, dev) == (root_mount, root_dev) and
               re.fullmatch(r"[0-9]+:[1-9][0-9]*", final) and final_node[0] == root_dev and
               inode not in {root_inode, stage_inode} and inode not in parent_nodes and final not in final_nodes,
               "Invalid published descriptor identity")
        parent_nodes.add(inode)
        final_nodes.add(final)
        common = f"{root}\t({root_dev}, {root_inode})\n"
        field = (common + common + f"{stage}\t({stage_dev}, {stage_inode})\n"
                 f"{root}/{leaf.split('/')[0]}\t({dev}, {inode})")
        parents[leaf] = c.sha256(field.encode("ascii")).hexdigest(), tuple(final_node)
    c.need(parents.keys() == payloads.keys(), "Missing exact published descriptor identity")
    return parents


def selected_pending_pointer_leaf(settings_names):
    pending = {leaf for leaf in settings_names if re.fullmatch(r"\.active-library-[0-9]{1,20}\.pending", leaf)}
    c.need(len(pending) == 1 and settings_names == pending | {"active-library", "default-origin", "folder-grants", "folder-verifications"},
           "Unexpected private selection records in the isolated Selected witness")
    return next(iter(pending))


def observe_recovered_import(run, adb, private, folder, prior, incoming, before, catalogs, *, pending_operation=None, cold=False):
    left, right = c.independent_fixture_children(folder)
    destination, source = (f"/sdcard/Documents/{folder}/{name}" for name in (left, right))
    scope = f"files/library-import-cutover-{folder}"
    recorded = {}

    def read(path, maximum, *, text=True):
        value, fingerprint = c.read_stable_move_leaf(private, path, maximum, text=text)
        recorded[path] = (maximum, fingerprint)
        return value, fingerprint

    pointer_path = f"{scope}/library-settings/active-library"
    pointer, pointer_node = read(pointer_path, 320)
    fields = sealed_fields(pointer, 7, 320)
    grant_id, operation = fields[3], fields[4] if pending_operation is None else pending_operation
    c.need(all(re.fullmatch(c.UUID_TEXT, item) for item in (grant_id, operation)), "Invalid isolated Selected pointer identities")
    after = c.observe_move_folders(adb, folder, incoming, prior, operation=operation, baseline=before, destination_first=True)
    grant, _ = read(f"{scope}/library-settings/folder-grants/{grant_id}", 4352)
    predecessor = require_cutover(pointer, after["destination_marker"], after["child_marker"], grant, destination,
                                 before_adoption=pending_operation is not None)
    for marker in (after["destination_marker"], after["child_marker"]):
        generation = c.parse_move_fixture_marker(marker)[2]
        expected = f"{scope}/library-settings/folder-verifications/{grant_id}-{generation}"
        c.need(read(expected, 256)[0] == marker, "A private Selected Import generation record differs from its external marker")
    if cold:
        settings = f"{scope}/library-settings"
        settings_before = set(private("ls", "-A", "-1", settings).splitlines())
        stage = selected_pending_pointer_leaf(settings_before)
        staged_pointer, staged_node = read(f"{settings}/{stage}", 320)
        c.need(staged_pointer == c.move_pointer(after["child_marker"], 3, grant) and
               staged_node["node"][:2] != pointer_node["node"][:2],
               "The interrupted pointer stage does not bind the exact completed child")
        origin = read(f"{settings}/default-origin", 320)[0]
        c.need(c.default_settings_pointer_id(origin, 1) is not None, "The isolated Default origin is invalid")
    journal = f"{scope}/library-selected-merge-v1/merge-stages"
    c.need(private("ls", "-A", "-1", journal).splitlines() == [operation], "Require exactly one isolated Selected Import attempt")
    attempt = f"{journal}/{operation}"
    intent, _ = read(f"{attempt}/merge.intent", 4096)
    completion, _ = read(f"{attempt}/selected-merge.complete", 4096)
    roots = c.verify_settings_import_records(intent, completion, after["destination_marker"], after["source_marker"],
                                             after["child_marker"], grant, predecessor)
    catalog_name = f"catalogs/{operation}.sqlite"
    extent, digest = after["payloads"][catalog_name]
    _, saved = read(f"{attempt}/catalog.sqlite", 2 * 1024 * 1024, text=False)
    c.need((int(saved["node"][2]), saved["sha256"]) == (extent, digest), "Private and external Import catalogs differ")
    descriptor, _ = read(f"{scope}/import-descriptor-proof.txt", 4096)
    nodes = verify_descriptor_proof(descriptor, source, destination, grant.splitlines()[3], roots, after["payloads"])
    spends = {}
    for leaf, proof in after["payloads"].items():
        key = c.sha256(leaf.encode("ascii")).hexdigest()
        spend, spend_identity = read(f"{attempt}/{key}.spent", 512)
        parent_hash, node = nodes[leaf]
        c.verify_library_move_spend(spend, key, *proof, final_node=node)
        c.need(spend.splitlines()[2] == parent_hash, "A Selected Import spend does not bind the held parent descriptors")
        spends[key] = spend_identity
    expected_leaves = {"catalog.sqlite", "merge.intent", "selected-merge.complete"} | {f"{key}.spent" for key in spends}
    local = run.path("selected-import-child.sqlite")
    if not local.exists():
        adb("pull", f"{destination}/{catalog_name}", local, timeout=25)
    c.need(local.stat().st_size == extent and c.sha(local) == digest, "The exact copied catalog changed")
    verify_exact_histories(*catalogs, local)
    c.verify_selected_append_catalog(local, c.synthetic_scan()[0], c.synthetic_scan(alternate=True)[0])
    cli = shutil.which("sqlite3")
    c.need(cli is not None, "Require the existing SQLite integrity reader")
    # Both phases reopen the same authenticated closed bytes; deep retained run paths need the Windows long-path VFS.
    database, vfs = str(local.resolve(strict=True)), []
    if os.name == "nt":
        vfs = ["-vfs", "win32-longpath"]
        database = "\\\\?\\UNC\\" + database[2:] if database.startswith("\\\\") else "\\\\?\\" + database
    check = subprocess.run([cli, "-batch", "-bail", "-readonly", *vfs, database, "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                           capture_output=True, text=True, timeout=15, check=True)
    c.need(check.stdout.splitlines() == ["ok"] and not check.stderr and local.stat().st_size == extent and c.sha(local) == digest and
           c.observe_move_folders(adb, folder, incoming, prior, operation=operation, baseline=before, destination_first=True) == after and
           set(private("ls", "-A", "-1", attempt).splitlines()) == expected_leaves and
           (not cold or set(private("ls", "-A", "-1", settings).splitlines()) == settings_before) and
           all(c.read_stable_move_leaf(private, path, maximum, text=False)[1] == fingerprint
               for path, (maximum, fingerprint) in recorded.items()),
           "The independent Selected Import catalog or publication changed")
    return dict(operation=operation, pointer=pointer, pointerNode=pointer_node, publication=after, spends=spends,
                stable={path: proof for path, (_, proof) in recorded.items() if path != pointer_path},
                grant=grant, replayPermitted=False)


def verify_cold_import_transition(issuing, adopted):
    published = issuing["publication"]
    expected = c.move_pointer(published["child_marker"], 3, issuing["grant"])
    c.need(issuing["pointer"] == c.move_pointer(published["destination_marker"], 2, issuing["grant"]) != expected == adopted["pointer"]
           and issuing["pointerNode"]["node"][:2] != adopted["pointerNode"]["node"][:2]
           and all(issuing[key] == adopted[key] for key in ("operation", "publication", "spends", "stable", "grant", "replayPermitted")),
           "Cold Reconnect did not retain the exact completed Import and replace only the selection")
    return expected


def exercise_cold_import(run, adb, private, current, boot, folder, instrument, start_stage, end_stage, preserved):
    """Run only after a separately authenticated real two-picker diagnostic; no earlier writer may enter."""
    c.independent_fixture_children(folder)
    quiet = c.read_app_persisted_grants(adb, with_created=True)
    c.need(len(quiet) < 8, "The cold Selected Import grant inventory needs one spare slot for readback")
    paths = [run.raw / name for name in ("synthetic-selected-destination", "synthetic-selected-incoming")]
    fixtures = [c.make_fixture(path, with_scan=True, alternate_scan=index == 1, library=str(uuid4()))
                for index, path in enumerate(paths)]
    prior, incoming = fixtures
    catalogs = [path / next(leaf for leaf in entries if leaf.startswith("catalogs/")) for path, entries in zip(paths, fixtures)]
    scope = f"files/library-import-cutover-{folder}"
    root = f"/sdcard/Documents/{folder}"
    dest = f"{root}/{c.independent_fixture_children(folder)[0]}"
    c.need(f"library-import-cutover-{folder}" not in private("ls", "-A", "-1", "files").splitlines(),
           "The exact new isolated Selected Import scope is occupied")
    grants_digest = grant_fingerprint([row[:4] for row in quiet])
    docs = require_guest_documents(adb)
    challenge = str(uuid4())
    baseline = preserved()
    def admit_stage():
        current()
        c.need(require_guest_documents(adb) == docs, "Documents parent changed")
        start_stage("stage-cold-selected-import", boot)
    c.stage_independent_fixture_pair(adb, root, folder, tuple(zip(paths, fixtures)), admit_stage)
    before = c.observe_move_folders(adb, folder, incoming, prior, destination_first=True)
    end_stage("stage-cold-selected-import")
    run.save(run.path("cold-selected-import-before.json"), dict(boot=boot, folder=folder, grants=quiet, fixtures=fixtures,
             publication=before, challenge=challenge), durable=True)
    common = ("-e", "libraryFixtureFolder", folder, "-e", "libraryImportChallenge", challenge, "-e", "librarySelectedImportBoot", boot)
    pid = instrument("cold-selected-import-write", COLD_WRITE_CASE, *common,
                     "-e", "libraryIncomingObject", c.synthetic_scan(alternate=True)[0])
    current()
    text, witness = c.read_stable_move_leaf(private, f"{scope}/cold-import-issuing-proof.txt", 280)
    fields = text.splitlines()
    c.need(len(fields) == 6 and fields[:3] == [challenge, str(pid), boot] and fields[-1] == grants_digest and
           re.fullmatch(c.UUID_TEXT, fields[3]) and re.fullmatch(HEX, fields[4]), "The writer proof does not bind this PID and fixture")
    operation, predecessor = fields[3:5]
    grants = c.read_app_persisted_grants(adb, with_created=True)
    delta = set(grants) - set(quiet)
    c.need(set(quiet) <= set(grants) and len(delta) == 1 and len(grants) == len(quiet) + 1,
           "Only the exact new Selected destination grant may remain")
    uri, prefix, provider, mode, created = next(iter(delta))
    c.need((prefix, provider, mode) == (True, "com.android.externalstorage", 3) and created > 0, "The destination grant is not exact")
    c.require_bound_recipe_grant_destination(uri, dest)
    issuing = observe_recovered_import(run, adb, private, folder, prior, incoming, before, catalogs, pending_operation=operation, cold=True)
    c.need(issuing["grant"].splitlines()[3] == uri and c.sha256(issuing["pointer"].encode("ascii")).hexdigest() == predecessor
           and preserved() == baseline and require_guest_documents(adb) == docs, "The completed pre-adoption Import or prior state changed")
    run.save(run.path("cold-selected-import-pending.json"), dict(boot=boot, pid=pid, grants=grants, evidence=issuing), durable=True)
    reader = instrument("cold-selected-import-read", COLD_READ_CASE, *common, "-e", "librarySelectedImportOperation", operation,
                        "-e", "librarySelectedImportWriterPid", str(pid), "-e", "librarySelectedImportIssuingPointer", predecessor,
                        "-e", "librarySelectedImportPriorGrants", grants_digest)
    current()
    adopted = observe_recovered_import(run, adb, private, folder, prior, incoming, before, catalogs, cold=True)
    expected = verify_cold_import_transition(issuing, adopted)
    read, _ = c.read_stable_move_leaf(private, f"{scope}/cold-import-adopted-proof.txt", 226)
    c.need(reader != pid and read == f"{challenge}\n{reader}\n{boot}\n{operation}\n{c.sha256(expected.encode('ascii')).hexdigest()}\n"
           and c.read_stable_move_leaf(private, f"{scope}/cold-import-issuing-proof.txt", 280, text=False)[1] == witness
           and c.read_app_persisted_grants(adb, with_created=True) == grants and preserved() == baseline and
           require_guest_documents(adb) == docs, "The cold Selected readback did not preserve source, grants and earlier evidence")
    run.save(run.path("cold-selected-import-outcome.json"), dict(boot=boot, writerPid=pid, readerPid=reader, operation=operation,
             providerWriterReplayed=False, predecessorPreserved=True, sourceUnchanged=True, incomingGrantUnwound=True,
             adopted=adopted), durable=True)


def main(args):
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES)
           and len(args) == 2 and re.fullmatch(HEX, args[1]), "Require the exact reviewed test successor receipt")
    storage = c.ROOT / "validation/raw/storage"
    receipt = Path(args[0])
    review_path = storage / REVIEW
    c.need(0 < receipt.stat().st_size <= 65536 and 0 < review_path.stat().st_size <= 4096, "Missing bounded build or review receipt")
    content = receipt.read_bytes()
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(c.sha256(content).hexdigest() == args[1] and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain", "--untracked-files=all"]),
           "Require the clean reviewed harness")
    review = json.loads(review_path.read_bytes())
    pair = verify_reviewed_successor(content, head, review["candidate"])
    c.need(subprocess.run(["git", "diff", "--quiet", review["candidate"]["source"], head, "--", ".", ":(exclude)docs",
                           ":(exclude)validation"], check=False).returncode == 0, "Reviewed harness changed Android inputs")
    release, stopped, ack_raw, export_raw = (review[key] for key in ("release", "run", "ack", "export"))
    c.need(re.fullmatch(HEX, release) and all(re.fullmatch(pattern + r"[0-9a-f]{12}", value) for value, pattern in (
        (stopped, "picker-adapter-isolated-default-move-"), (ack_raw, "picker-adapter-selected-settings-export-ack-"),
        (export_raw, "picker-adapter-selected-settings-export-"))), "Unrecognized preserved release chain")
    stopped, ack_raw, export_raw = (storage / name for name in (stopped, ack_raw, export_raw))
    anchor = c.settings_run_anchors(stopped, release)
    manifest = stopped / f"{stopped.name}-final-manifest.json"
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    claim, shutdown, previous_run, outcome = (json.loads(anchor(key)) for key in
        ("claim.json", "shutdown.json", "artifacts.json", "isolated-move-outcome.json"))
    previous_move_before = json.loads(anchor("isolated-move-before.json"))
    for row in previous_move_before["proofs"].values():
        row["node"] = tuple(row["node"])
    old_pair = previous_run["installedSha256"]
    c.need(old_pair[c.APP] == pair[c.APP] and old_pair[c.TEST] != pair[c.TEST] and outcome["replayPermitted"] is False and
           shutdown["ownedShutdownVerified"] and shutdown["storageDeleted"] is False and
           claim["runtime_processes"] == shutdown["originalProcesses"] and claim["generation"] == shutdown["generation"] == snapshot["generation"],
           "The retained release and test-only successor do not match")
    ack_anchor = c.settings_run_anchors(ack_raw, previous_run["previous"])
    export_anchor = c.settings_run_anchors(export_raw, previous_run["export"])
    ack = json.loads(ack_anchor("selected-ack-outcome.json"))
    exported, export_outcome, export_before = (json.loads(export_anchor(key)) for key in
        ("artifacts.json", "selected-export-outcome.json", "selected-export-before.json"))
    c.need(ack["installedSha256"] == old_pair == exported["review"]["sha256"] and ack["operation"] == export_outcome["operation"] and
           ack["sourceAndDestinationUnchanged"] is True and ack["providerMutations"] == [0, 0, 0] and
           all(c.sha(export_raw / f"{name}.apk") == digest for name, digest in old_pair.items()),
           "The protected Export/ACK pair changed")
    test = c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    proof = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
             for name, path in ((c.TEST, test), (c.APP, export_raw / f"{c.APP}.apk"))}
    c.require_independent_manifests(proof.values())
    require_isolated_files_manifest(proof[c.TEST]["manifest"])
    label = f"picker-adapter-isolated-selected-import-{uuid4().hex[:12]}"
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, f"pristinepage-isolated-selected-import-{os.environ['OPENCODE_SESSION_ID']}")

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)
        c.need(record["api"] == 28 and all(not (storage / f"settings-retry-spent-{key}.json").exists() for key in (INSTALL, WRITE))
               and min(shutil.disk_usage(path).free for path in (c.ROOT, ns["CONSOLE"].parent / "vms")) >= 13 * 1024**3 + test.stat().st_size,
               "Require an unspent isolated test and enough space for the exact retained guest")

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage isolated Selected Import recovery", admit_released=admit)):
        writer_may_be_active = False

        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    admit(json.loads((ns["COORD"] / f"{claim['name']}.json").read_bytes()))
    raw.mkdir()
    folder = f"PristinePage-tree-{uuid4().hex[:12]}"
    paths = [raw / name for name in ("synthetic-destination", "synthetic-incoming")]
    fixtures = [c.make_fixture(path, with_scan=True, alternate_scan=index == 1, library=str(uuid4()))
                for index, path in enumerate(paths)]
    prior, incoming = fixtures
    sealed = raw / f"{c.TEST}.apk"
    retain_apk(test, sealed, pair[c.TEST])
    write_inputs(raw, label, dict(review=review, priorRelease=release, folder=folder, predecessor=prior, incoming=incoming))
    run = Run(label, None, 0)
    boot = None

    def current():
        c.recheck_target(run, ns)
        if boot is not None:
            c.need(adb("shell", "settings", "get", "global", "boot_count").strip() == boot,
                   "The exact isolated Import Android boot changed")

    def adb(*argv, **options):
        return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

    def private(*argv):
        return adb("shell", "run-as", c.APP, *argv)

    def protected():
        observed = observe_retained_selected_export(adb, current, exported, export_outcome, export_before)
        archive = f"files/library-backup-acknowledged/library-out-{ack['operation']}"
        c.need(preserved_json(observe_private_backup_attempt(private, archive)) == ack["attempt"] and
               f"library-out-{ack['operation']}" not in private("ls", "-A", "-1", "files").splitlines(),
               "The protected private Export ACK or its retired active attempt changed")
        earlier_move = observe_destination(adb, previous_run["folder"], previous_run["inventory"], before=previous_move_before)
        c.need(preserved_json(earlier_move) == outcome["publication"], "The earlier isolated Default Move publication changed")
        return observed

    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        current()
        boot = adb("shell", "settings", "get", "global", "boot_count").strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", boot) and int(boot) < 2**31 and
               adb("shell", "getprop", "ro.build.version.sdk").strip() == "28", "Require the live API 28 boot")
        documents = require_guest_documents(adb)
        c.require_selected_cold_process(adb, None)
        retained = protected()
        grants = c.read_app_persisted_grants(adb, with_created=True)
        roots = set(private("ls", "-A", "-1", "files").splitlines())
        isolated = f"library-import-cutover-{folder}"
        c.need(isolated not in roots, "The exact new fixture scope is occupied")

        def require_destination_parent():
            current()
            c.need(require_guest_documents(adb) == documents, "The exact Documents parent changed")

        require_destination_parent()
        c.require_selected_cold_process(adb, None)
        install_start = last_event(adb)
        try:
            install_successor(run, adb, require_destination_parent, old_pair, pair, {c.TEST: sealed}, args[1], grants,
                              admission=INSTALL, test_only=True)
            require_destination_parent()
            c.require_selected_cold_process(adb, None)
            install_launches = package_starts(adb, install_start)
            run.save(run.path("selected-import-install-package-starts.json"), install_launches, durable=True)
            c.need(not install_launches, "A package started before the isolated Import admission")
        except BaseException:
            # Admission is recorded before dispatch. A spent install without positive readback must retain the claim.
            run.writer_may_be_active = (storage / f"settings-retry-spent-{INSTALL}.json").exists()
            raise
        c.stage_independent_fixture_pair(adb, f"/sdcard/Documents/{folder}", folder, tuple(zip(paths, fixtures)), require_destination_parent)
        before = c.observe_move_folders(adb, folder, incoming, prior, destination_first=True)

        def preserve():
            c.need(protected() == retained and require_guest_documents(adb) == documents and
                   set(private("ls", "-A", "-1", "files").splitlines()) in (roots, roots | {isolated}) and
                   c.read_app_persisted_grants(adb, with_created=True) == grants and
                   {name: run.installed_hash(name) for name in pair} == pair, "Protected files, grants or package identity changed")

        def terminal_failure():
            require_destination_parent()
            parent = f"/sdcard/Documents/{folder}"
            target, source = c.independent_fixture_children(folder)
            locations = (parent, f"{parent}/{source}", f"{parent}/{target}", f"{parent}/{target}/generations")
            listings = {path: adb("shell", f"ls -A -1 {path} 2>&1 | head -c 8192", timeout=8) for path in locations}
            c.need(all(len(value.encode("utf8")) < 8192 for value in listings.values()), "Terminal fixture readback exceeds its budget")
            run.save(run.path("selected-import-terminal-failure.json"),
                     dict(boot=boot, listings=listings, replayPermitted=False), durable=True)

        preserve()
        run.save(run.path("selected-import-before.json"), before, durable=True)
        c.require_selected_cold_process(adb, None)
        missing = c.synthetic_scan(alternate=True)[0]
        challenge = str(uuid4())

        def spend():
            c.spend_settings_retry(storage, WRITE, dict(generation=run.generation, folder=folder, release=release, challenge=challenge))

        command = ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                   "-e", "libraryFixtureFolder", folder, "-e", "libraryIncomingObject", missing,
                   "-e", "runnerOwnsMoveActivity", "1", "-e", "libraryImportChallenge", challenge, c.RUNNER)
        run_observed_import(run, adb, require_destination_parent, command, preserve, terminal_failure,
                            install_start, private, isolated, challenge, spend)
        catalogs = [path / next(leaf for leaf in entries if leaf.startswith("catalogs/"))
                    for path, entries in zip(paths, fixtures)]
        readback = observe_recovered_import(run, adb, private, folder, prior, incoming, before, catalogs)
        preserve()
        run.save(run.path("selected-import-outcome.json"), dict(readback=readback, isolatedSameProcess=True), durable=True)
    finally:
        if run.claimed and not run.writer_may_be_active:
            c.close_owned(run)
    print("Verified one isolated Selected Import recovery without writer replay; no process-death or ordinary Settings claim.")


if __name__ == "__main__":
    main(sys.argv[1:])
