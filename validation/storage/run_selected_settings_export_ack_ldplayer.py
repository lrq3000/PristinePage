"""Acknowledge one verified Selected Export using only the already installed test pair."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from run_default_settings_import_ldplayer import write_inputs
from run_selected_recipe_death_ldplayer import GUEST_PURPOSE, require_local_transport, require_released_slot
from selected_settings_export_readback import (
    CASE as WRITER_CASE, FOLDER, HEX, checks as c, digest, observe_backup_child, observe_private_backup_attempt,
    observe_selected_source_verification, require_private_catalog_anchor, run_selected_export_witness, verify_selected_receipt,
)


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsAcknowledgesTheRetainedSelectedBackupWithoutProviderAccess"
ADMISSION = "selected-settings-export-ack-v1"


def acknowledgment_command(destination, operation, intent):
    c.need(re.fullmatch(FOLDER, destination) and re.fullmatch(c.UUID_TEXT, operation) and re.fullmatch(HEX, intent),
           "The Selected history witness requires its exact export and private intent")
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
            "-e", "libraryFixtureFolder", destination, "-e", "librarySelectedBackupOperation", operation,
            "-e", "librarySelectedBackupIntent", intent, c.RUNNER)


def verify_archived_attempt(before, after, acknowledgment):
    retained = {leaf: evidence for leaf, evidence in before["leaves"].items() if leaf not in ("catalog.sqlite", "export.catalog.owner")}
    c.need("export.ack" not in retained and after["node"] == before["node"] and
           set(after["leaves"]) == retained.keys() | {"export.ack"} and
           all(after["leaves"][leaf] == evidence for leaf, evidence in retained.items()) and
           after["leaves"]["export.ack"]["sha256"] == acknowledgment,
           "Selected archival did not retain the exact attempt and every terminal/spend record")


def require_unacknowledged_attempt(records, receipt, exact_writer):
    c.need({"catalog.sqlite", "export.catalog.owner", "export.intent", "export.complete"} <= records.keys() and
           records["catalog.sqlite"] == records["export.catalog.owner"] and
           records["catalog.sqlite"]["sha256"] == receipt[3] and
           int(records["catalog.sqlite"]["node"][2]) == receipt[2] and "export.ack" not in records,
           "The Selected attempt is not a verified unacknowledged closed pair")
    c.need(records == exact_writer and sum(name.endswith(".spent") for name in records) >= 3,
           "The Selected attempt does not match the exact writer evidence")


def preserved_json(value):
    return json.loads(json.dumps(value))


def run_selected_ack_witness(run, adb, current, command, preserve):
    run_selected_export_witness(run, adb, current, command, preserve, case=CASE, prefix="selected-ack", timeout=100)


def observe_retained_selected_export(adb, current, inputs, outcome, baseline):
    """Recheck the independently verified external and private writer bindings, without accessing the attempt's live/archive state."""
    current()
    source, destination = (inputs[key] for key in ("source", "destination"))
    inventory = inputs["fixture"]
    c.need(all(re.fullmatch(FOLDER, folder) for folder in (source, destination)) and source != destination,
           "The retained Selected Export has invalid witness paths")
    source_root = f"/sdcard/Documents/{source}"
    marker_leaf, = (leaf for leaf in inventory if leaf.startswith("generations/"))

    def guest(*args):
        return adb("shell", *args)

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    def read_private(file, budget):
        return c.read_stable_move_leaf(private, file, budget)

    c.verify_unchanged_settings_destination(adb, source_root, inventory)
    expected = baseline["source"]
    for relative, proof in expected.items():
        if relative in inventory:
            _, actual = c.read_stable_move_leaf(guest, f"{source_root}/{relative}", 2 * 1024 * 1024, text=False)
            c.need(preserved_json(actual) == proof, "The selected source leaf changed")
        else:
            c.need(guest("stat", "-c", "%F:%d:%i", source_root if relative == "." else f"{source_root}/{relative}").strip() == proof,
                    "The selected source directory changed")
    child = observe_backup_child(adb, destination, outcome["receipt"])
    c.need(preserved_json(child) == outcome["child"] and
           child["directories"][f"/sdcard/Documents/{destination}"] == baseline["destinationNode"],
            "The exact published child or destination changed")
    c.need(preserved_json(c.read_app_persisted_grants(adb, with_created=True)) == outcome["grants"],
            "The exact grant inventory changed")
    pointer, pointer_proof = read_private("files/library-settings/active-library", 320)
    c.need(preserved_json(pointer_proof) == outcome["privateBindings"]["pointer"], "The exact Selected pointer changed")
    source_grant = pointer.splitlines()[3]
    c.need(re.fullmatch(c.UUID_TEXT, source_grant), "The current Selected grant is not exact")
    grant, grant_proof = read_private(f"files/library-settings/folder-grants/{source_grant}", 4352)
    marker = c.read_stable_move_leaf(guest, f"{source_root}/{marker_leaf}", 256)[0]
    _, verification = observe_selected_source_verification(private, pointer, marker)
    witness, witness_proof = read_private(f"files/library-settings-selected-backup-evidence-{destination}", 1024)
    c.need(preserved_json(grant_proof) == outcome["privateBindings"]["grant"] and
           preserved_json(verification) == outcome["privateBindings"]["verification"] and
           preserved_json(witness_proof) == outcome["privateBindings"]["witness"],
            "The exact Selected source grant or native writer witness changed")
    return pointer, grant, witness, marker


def exercise_acknowledgment(run, adb, current, storage, inputs, outcome, baseline):
    destination, operation = inputs["destination"], outcome["operation"]
    c.need(re.fullmatch(c.UUID_TEXT, operation), "The retained Selected Export has an invalid operation")
    stage_name = f"library-out-{operation}"
    active = f"files/{stage_name}"
    archived = f"files/library-backup-acknowledged/{stage_name}"

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    def observe():
        return observe_retained_selected_export(adb, current, inputs, outcome, baseline)

    c.require_selected_cold_process(adb, None)
    pointer, grant, witness, marker = observe()
    before = observe_private_backup_attempt(private, active)
    records = before["leaves"]
    writer = outcome["privateAttempt"]
    c.need(before["node"] == writer["node"], "The exact writer attempt directory changed")
    require_unacknowledged_attempt(preserved_json(records), outcome["receipt"], writer["leaves"])
    intent, _ = c.read_stable_move_leaf(private, f"{active}/export.intent", 5000)
    completion, _ = c.read_stable_move_leaf(private, f"{active}/export.complete", 256)
    intent_hash = digest(intent)
    c.need(intent_hash == records["export.intent"]["sha256"] and digest(completion) == records["export.complete"]["sha256"] and
           list(verify_selected_receipt(source=inputs["source"], destination=destination, operation=operation, pointer=pointer,
                                        source_grant=grant, source_marker=marker, intent=intent, completion=completion)) == outcome["receipt"],
           "The exact Selected receipt is no longer bound to the verified export")
    run.save(run.path("selected-ack-before.json"), before, durable=True)
    current()
    c.require_selected_cold_process(adb, None)
    c.need(observe_private_backup_attempt(private, active) == before, "The private attempt changed before acknowledgment")
    require_private_catalog_anchor(private, active, before["leaves"])
    c.spend_settings_retry(storage, ADMISSION, dict(generation=run.generation, operation=operation, intentSha256=intent_hash))
    def preserve():
        c.need(observe() == (pointer, grant, witness, marker), "Acknowledgment changed the selected pointer, grant, or writer evidence")

    run_selected_ack_witness(run, adb, current, acknowledgment_command(destination, operation, intent_hash), preserve)
    c.need(stage_name not in private("ls", "-A", "-1", "files").splitlines(), "The active attempt still exists")
    after = observe_private_backup_attempt(private, archived)
    verify_archived_attempt(before, after, digest(f"pristinepage-selected-library-export-acknowledged-v1\n{operation}\n{intent_hash}\n"))
    return dict(operation=operation, attempt=after, providerReads=0, providerMutations=[0, 0, 0],
                sourceAndDestinationUnchanged=True, replayPermitted=False)


def seal_acknowledgment_outcome(run, pair, outcome):
    c.need({name: run.installed_hash(name) for name in pair} == pair, "The exact pair changed during acknowledgment")
    run.save(run.path("selected-ack-outcome.json"), dict(outcome, installedSha256=pair), durable=True)


def main(args):
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES)
           and len(args) == 2 and re.fullmatch(r"picker-adapter-selected-settings-export-[a-f0-9]{12}", args[0]) and
           re.fullmatch(HEX, args[1]), "Require the exact stopped Selected Export run and manifest SHA-256")
    storage = c.ROOT / "validation/raw/storage"
    previous = storage / args[0]
    anchor = c.settings_run_anchors(previous, args[1])
    manifest = previous / f"{previous.name}-final-manifest.json"
    release = json.loads(manifest.read_bytes())
    claim, shutdown, inputs, outcome, baseline, admitted = (json.loads(anchor(name)) for name in
        ("claim.json", "shutdown.json", "artifacts.json", "selected-export-outcome.json", "selected-export-before.json",
         "selected-export-admission-result.json"))
    pair = inputs["review"]["sha256"]
    harness = inputs["review"]["harness"]
    current_revision = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(set(pair) == {c.APP, c.TEST} and all(re.fullmatch(HEX, value) for value in pair.values()) and
           all(c.sha(previous / f"{name}.apk") == value for name, value in pair.items()) and
           re.fullmatch(r"[a-f0-9]{40}", harness) and not subprocess.check_output(
               ["git", "--no-optional-locks", "status", "--porcelain", "--untracked-files=all"]) and
           subprocess.run(["git", "--no-optional-locks", "diff", "--quiet", harness, current_revision, "--", ".",
                           ":(exclude)docs", ":(exclude)validation"], check=False).returncode == 0,
           "The retained APK pair or Android inputs changed")
    c.need(release["generation"] == claim["generation"] == shutdown["generation"] and claim["api"] == 28 and
           claim["runtime_processes"] == shutdown["originalProcesses"] and shutdown["ownedShutdownVerified"] is True and
           shutdown["storageDeleted"] is False and outcome["replayPermitted"] is False and
           admitted == dict(generation=claim["generation"], operation=outcome["operation"], installedSha256=pair,
                            outcomeSha256=c.sha(previous / f"{previous.name}-selected-export-outcome.json")) and
           c.read_results(anchor("selected-export-instrumentation.txt"), (WRITER_CASE,)) == ([WRITER_CASE], []) and
           json.loads(anchor("selected-export-source-after.json")) == baseline["source"],
           "The earlier Selected Export did not leave a verified preserved release")
    label = "picker-adapter-selected-settings-export-ack-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-selected-export-ack-" + os.environ["OPENCODE_SESSION_ID"])
    spend = storage / f"settings-retry-spent-{ADMISSION}.json"

    def preflight():
        require_released_slot(ns["COORD"])
        c.need(not spend.exists() and min(shutil.disk_usage(path).free for path in
               (c.ROOT, ns["CONSOLE"].parent / "vms")) >= 13 * 1024**3, "Selected acknowledgment is spent or has insufficient capacity")

    def admit(record):
        preflight()
        c.verify_bound_recipe_release(claim, record, manifest, release["recordSnapshot"])
        require_local_transport(record)

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage Selected Export history", admit_released=admit)):
        writer_may_be_active = False

        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    preflight()
    raw.mkdir()
    write_inputs(raw, label, dict(previous=args[1], operation=outcome["operation"], installedSha256=pair, replayPermitted=False))
    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28, "Wrong Selected Export acknowledgment API")

        def adb(*argv, **options):
            return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

        current()
        c.need({name: run.installed_hash(name) for name in pair} == pair and
               adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})",
               "The installed pair or runner no longer matches its release")
        result = exercise_acknowledgment(run, adb, current, storage, inputs, outcome, baseline)
        current()
        seal_acknowledgment_outcome(run, pair, result)
    finally:
        if run.claimed and not run.writer_may_be_active:
            c.close_owned(run)
    print("Verified private Selected Export acknowledgment with unchanged external libraries and verified allocator release.")


if __name__ == "__main__":
    main(sys.argv[1:])
