"""One same-process Selected Import recovery witness on the retained Export guest."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from retain_test_apk import retain_apk
from run_default_settings_import_ldplayer import write_inputs
from run_selected_recipe_death_ldplayer import GUEST_PURPOSE, require_guest_documents, require_local_transport, require_released_slot
from run_selected_settings_export_ack_ldplayer import c, observe_retained_selected_export, preserved_json
from run_settings_move_cold_handoff import require_isolated_files_manifest
from run_settings_move_interlock_ldplayer import install_successor, verify_reviewed_successor
from selected_settings_export_readback import HEX, observe_private_backup_attempt, run_selected_export_witness, sealed_fields


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#reconnectAdoptsACompletedSelectedImportWithoutReplayingTheWriter"
INSTALL = "isolated-selected-import-reviewed-test-install-v1"
WRITE = "isolated-selected-import-recovery-v1"
REVIEW = "isolated-selected-import-recovery-review.json"


def require_cutover(pointer, predecessor, child, grant, destination):
    fields = sealed_fields(grant, 5, 4352)
    c.need(fields[0] == "pristinepage-library-grant-v1" and fields[2] == "3", "Invalid isolated writer grant")
    c.require_bound_recipe_grant_destination(fields[3], destination)
    c.need(pointer == c.move_pointer(child, 3, grant), "Invalid isolated Selected Import pointer cutover")
    return c.move_pointer(predecessor, 2, grant)


def observe_recovered_import(run, adb, private, folder, prior, incoming, before):
    left, _ = c.independent_fixture_children(folder)
    destination = f"/sdcard/Documents/{folder}/{left}"
    scope = f"files/library-import-cutover-{folder}"
    pointer, _ = c.read_stable_move_leaf(private, f"{scope}/library-settings/active-library", 320)
    fields = sealed_fields(pointer, 7, 320)
    grant_id, operation = fields[3:5]
    c.need(all(re.fullmatch(c.UUID_TEXT, item) for item in (grant_id, operation)), "Invalid isolated Selected pointer identities")
    after = c.observe_move_folders(adb, folder, incoming, prior, operation=operation, baseline=before, destination_first=True)
    grant, _ = c.read_stable_move_leaf(private, f"{scope}/library-settings/folder-grants/{grant_id}", 4352)
    predecessor = require_cutover(pointer, after["destination_marker"], after["child_marker"], grant, destination)
    journal = f"{scope}/library-selected-merge-v1/merge-stages"
    c.need(private("ls", "-A", "-1", journal).splitlines() == [operation], "Require exactly one isolated Selected Import attempt")
    attempt = f"{journal}/{operation}"
    intent, _ = c.read_stable_move_leaf(private, f"{attempt}/merge.intent", 4096)
    completion, _ = c.read_stable_move_leaf(private, f"{attempt}/selected-merge.complete", 4096)
    c.verify_settings_import_records(intent, completion, after["destination_marker"], after["source_marker"],
                                     after["child_marker"], grant, predecessor)
    catalog_name = f"catalogs/{operation}.sqlite"
    extent, digest = after["payloads"][catalog_name]
    _, saved = c.read_stable_move_leaf(private, f"{attempt}/catalog.sqlite", 2 * 1024 * 1024, text=False)
    c.need((int(saved["node"][2]), saved["sha256"]) == (extent, digest), "Private and external Import catalogs differ")
    names = set(private("ls", "-A", "-1", attempt).splitlines())
    known = {"catalog.sqlite", "merge.intent", "selected-merge.complete"}
    c.need(known <= names, "The isolated Import attempt lost private records")
    spends = c.verify_library_move_spends(adb, attempt, names - known, after["payloads"])
    local = run.path("selected-import-child.sqlite")
    adb("pull", f"{destination}/{catalog_name}", local, timeout=25)
    c.need(local.stat().st_size == extent and c.sha(local) == digest, "The exact copied catalog changed")
    c.verify_selected_append_catalog(local, c.synthetic_scan()[0], c.synthetic_scan(alternate=True)[0])
    cli = shutil.which("sqlite3")
    c.need(cli is not None, "Require the existing SQLite integrity reader")
    check = subprocess.run([cli, "-batch", "-bail", "-readonly", local, "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                           capture_output=True, text=True, timeout=15, check=True)
    c.need(check.stdout.splitlines() == ["ok"] and not check.stderr and
           c.observe_move_folders(adb, folder, incoming, prior, operation=operation, baseline=before, destination_first=True) == after,
           "The independent Selected Import catalog or publication changed")
    return dict(operation=operation, pointer=pointer, publication=after, spends=spends, replayPermitted=False)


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
    claim, shutdown, prior, outcome = (json.loads(anchor(key)) for key in
        ("claim.json", "shutdown.json", "artifacts.json", "isolated-move-outcome.json"))
    old_pair = prior["installedSha256"]
    c.need(old_pair[c.APP] == pair[c.APP] and old_pair[c.TEST] != pair[c.TEST] and outcome["replayPermitted"] is False and
           shutdown["ownedShutdownVerified"] and shutdown["storageDeleted"] is False and
           claim["runtime_processes"] == shutdown["originalProcesses"] and claim["generation"] == shutdown["generation"] == snapshot["generation"],
           "The retained release and test-only successor do not match")
    ack_anchor = c.settings_run_anchors(ack_raw, prior["previous"])
    export_anchor = c.settings_run_anchors(export_raw, prior["export"])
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

    def current():
        c.recheck_target(run, ns)

    def adb(*argv, **options):
        return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

    def private(*argv):
        return adb("shell", "run-as", c.APP, *argv)

    def protected():
        observed = observe_retained_selected_export(adb, current, exported, export_outcome, export_before)
        archive = f"files/library-backup-acknowledged/library-out-{ack['operation']}"
        c.need(preserved_json(observe_private_backup_attempt(private, archive)) == ack["attempt"], "The protected private Export ACK changed")
        return observed

    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        current()
        c.require_selected_cold_process(adb, None)
        retained = protected()
        grants = c.read_app_persisted_grants(adb, with_created=True)
        roots = set(private("ls", "-A", "-1", "files").splitlines())
        isolated = f"library-import-cutover-{folder}"
        c.need(isolated not in roots, "The exact new fixture scope is occupied")
        try:
            install_successor(run, adb, current, old_pair, pair, {c.TEST: sealed}, args[1], grants, admission=INSTALL, test_only=True)
        except BaseException:
            # Admission is recorded before dispatch. A spent install without positive readback must retain the claim.
            run.writer_may_be_active = (storage / f"settings-retry-spent-{INSTALL}.json").exists()
            raise
        c.require_selected_cold_process(adb, None)
        documents = require_guest_documents(adb)
        c.stage_independent_fixture_pair(adb, f"/sdcard/Documents/{folder}", folder, tuple(zip(paths, fixtures)), current)
        before = c.observe_move_folders(adb, folder, incoming, prior, destination_first=True)

        def preserve():
            c.need(protected() == retained and require_guest_documents(adb) == documents and
                   set(private("ls", "-A", "-1", "files").splitlines()) in (roots, roots | {isolated}) and
                   c.read_app_persisted_grants(adb, with_created=True) == grants and
                   {name: run.installed_hash(name) for name in pair} == pair, "Protected files, grants or package identity changed")

        preserve()
        run.save(run.path("selected-import-before.json"), before, durable=True)
        c.require_selected_cold_process(adb, None)
        c.spend_settings_retry(storage, WRITE, dict(generation=run.generation, folder=folder, release=release))
        command = ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                   "-e", "libraryFixtureFolder", folder, c.RUNNER)
        run_selected_export_witness(run, adb, current, command, preserve,
                                    case=CASE, prefix="selected-import", timeout=275)
        readback = observe_recovered_import(run, adb, private, folder, prior, incoming, before)
        preserve()
        run.save(run.path("selected-import-outcome.json"), dict(readback=readback, isolatedSameProcess=True), durable=True)
    finally:
        if run.claimed and not run.writer_may_be_active:
            c.close_owned(run)
    print("Verified one isolated Selected Import recovery without writer replay; no process-death or ordinary Settings claim.")


if __name__ == "__main__":
    main(sys.argv[1:])
