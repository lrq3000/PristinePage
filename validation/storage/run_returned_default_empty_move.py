"""One explicit Settings Return, then one ordinary Empty Move only after independent Default readback."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from default_empty_move_readback import note_empty_directory, verify_empty_move_publication
from default_populated_move_readback import observe_default_move_attempt, sealed_fields
from run_default_settings_import_ldplayer import write_inputs
from run_default_settings_import_readback import require_unrelated_installer_or_idle
from run_isolated_selected_import_recovery_ldplayer import require_isolated_files_manifest
from run_ordinary_default_move_ldplayer import c, default_move_source_identity
from run_retained_default_move_ldplayer import (PURPOSE, await_idle_move_installer, destination_snapshot, last_event, observe_destination, package_starts,
                                                 require_local_transport, require_next_instrumentation_start, require_released_slot)
from run_retained_default_move_readback import readback_anchors
from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence, require_build_receipt, require_guest_documents
from run_settings_move_interlock_ldplayer import install_successor


RETURN_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsReturnsToTheRetainedDefaultAfterPopulatedMove"
EMPTY_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsMovesTheReturnedDefaultIntoAnEmptyFilesFolder"
REVIEW = "ordinary-returned-default-empty-move-review.json"
ADMIT = "ordinary-returned-default-empty-move-claim-v1"
INSTALL = "ordinary-returned-default-empty-move-test-install-v1"
RETURN = "ordinary-returned-default-empty-move-return-v1"
EMPTY = "ordinary-returned-default-empty-move-confirm-v1"


def retained_default_binding(outcome, origin, physical):
    intent = sealed_fields(outcome["private"]["intent"], 34, 8192)
    library = c.default_settings_pointer_id(origin, 1)
    c.need(library and intent[:4] == ["pristinepage-default-populated-move-intent-v1", library, "1", str(outcome["writerBoot"])] and
           intent[11] == physical["sourceKey"], "The original Default is not bound to the accepted populated Move")
    return library


def read_bound_review(storage, review):
    readback, writer, apk_run = (review[key] for key in ("readbackRun", "writerRun", "apkRun"))
    for name, kind in ((readback, "retained-default-move-readback"), (writer, "retained-default-move"), (apk_run, "apk-qualification")):
        c.need(re.fullmatch(rf"picker-adapter-{kind}-[a-f0-9]{{12}}", name), "Unexpected exact review input")
    anchor = c.settings_run_anchors(storage / readback, review["readbackManifestSha256"])
    outcome, claim, inputs, shutdown = (json.loads(anchor(f"{key}.json")) for key in ("outcome", "claim", "artifacts", "shutdown"))
    receipt, _, _, assets, prior, old, old_snapshot, writer_boot = readback_anchors(storage, writer, review["writerReleaseSha256"])
    pair, previous = review["sha256"], assets["review"]["sha256"]
    manifest = storage / readback / f"{readback}-final-manifest.json"
    c.need(review["guest"] == claim["name"] == assets["review"]["guest"] and review["guest"] and
           inputs["prior"] == writer and inputs["priorSha256"] == c.sha(receipt) and
           inputs["installed"] == previous and inputs["priorBoot"] == writer_boot == outcome["writerBoot"] and
           type(outcome["readbackBoot"]) is int and writer_boot < outcome["readbackBoot"] < 2**31 and
           all(outcome[key] is False for key in ("replayPermitted", "installDispatched", "appLaunchDispatched", "providerWriterDispatched")) and
           outcome["scopedProcessesAbsentDuringObservation"] is True and outcome["separateSpentDestinationPreserved"] is True and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and claim["generation"] == shutdown["generation"] and
           set(pair) == {c.APP, c.TEST} and pair[c.APP] == previous[c.APP] and pair[c.TEST] != previous[c.TEST],
           "The explicit Return must start on the independently verified populated Move with an exact test-only successor")
    source = storage / readback / f"{readback}-default-move-source.sqlite"
    extent, digest = outcome["private"]["source_catalog"]
    c.need((source.stat().st_size, c.sha(source)) == (extent, digest), "The independent closed Default source changed")
    package = storage / apk_run
    build_receipt = package / "build-receipt.json"
    c.need(c.sha(build_receipt) == review["buildReceiptSha256"], "The test-only build receipt changed")
    require_build_receipt(build_receipt.read_bytes(), review["source"], pair)
    artifacts = {name: package / f"{name}.apk" for name in pair}
    sdk = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
           for name, path in artifacts.items()}
    c.require_independent_manifests(sdk.values())
    require_isolated_files_manifest(sdk[c.TEST]["manifest"])
    return outcome, claim, manifest, source, assets, prior, old, old_snapshot, previous, artifacts


def main(args):
    c.need(__debug__ and len(args) == 1 and re.fullmatch(r"[a-f0-9]{64}", args[0]) and Path.cwd().resolve() == c.ROOT and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES) and shutil.which("sqlite3"),
           "Require the exact local reviewed Empty Move admission")
    storage = c.ROOT / "validation/raw/storage"
    seal = storage / REVIEW
    digest = args[0]
    c.need(0 < seal.stat().st_size <= 8192 and c.sha(seal) == digest, "The exact Empty Move seal changed")
    review = json.loads(seal.read_bytes())
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(head == review["harness"] and not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]) and
           re.fullmatch(r"[a-f0-9]{40}", review["source"]) and
           subprocess.run(["git", "diff", "--quiet", review["source"], head, "--", *c.INPUTS]).returncode == 0,
           "Exact APK inputs or reviewed branch changed")
    outcome, claim, manifest, source, assets, prior, old, old_snapshot, previous, artifacts = read_bound_review(storage, review)
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    label = "picker-adapter-returned-default-empty-move-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, review["guest"], raw, "pristinepage-returned-default-move-" + os.environ["OPENCODE_SESSION_ID"])
    spends = [storage / f"settings-retry-spent-{key}.json" for key in (ADMIT, INSTALL, RETURN, EMPTY)]
    pair = review["sha256"]

    def admit(record):
        c.need(c.sha(seal) == digest and not any(p.exists() for p in spends) and
               c.sha(manifest) == review["readbackManifestSha256"] and
               min(shutil.disk_usage(p).free for p in (c.ROOT, ns["CONSOLE"].parent / "vms")) >= 13 * 1024**3,
               "Another Empty Move admission has spent the run, or its exact evidence or headroom changed")
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)

    def claim_spend(generation):
        c.spend_settings_retry(storage, ADMIT, dict(generation=generation, predecessor=claim["generation"], review=digest))

    require_released_slot(ns["COORD"])
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    left, _ = c.independent_fixture_children(folder)
    raw.mkdir()
    write_inputs(raw, label, dict(review=review, folder=folder, readback=review["readbackManifestSha256"]))
    Run = c.run_type(ns, purpose=PURPOSE, operation="PristinePage explicit Return and Empty Settings Move",
                     admit_released=admit, before_claim=claim_spend)
    run = Run(label, None, 0)
    uncertain = None
    exited_phase = None
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        target = [ns["ADB"], "-s", run.serial]
        adb = lambda *argv, **options: run.command([*target, *argv], **options)
        private = lambda *argv: adb("shell", "run-as", c.APP, *argv)
        boot_cmd = ("shell", "settings", "get", "global", "boot_count")
        boot = adb(*boot_cmd).strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", boot) and outcome["readbackBoot"] < int(boot) < 2**31,
               "The new Android boot does not match the retained successor handoff")
        anchor = last_event(adb)
        pointer, origin_path = ("files/library-settings/" + name for name in ("active-library", "default-origin"))
        origin = c.read_stable_move_leaf(private, origin_path, 320)[0]
        grants = tuple(tuple(grant) for grant in outcome["grants"])
        original = dict(path=outcome["originalPath"], proof=dict(outcome["original"], node=tuple(outcome["original"]["node"])))
        populated = destination_snapshot(outcome["publication"])
        physical = default_move_source_identity(private)
        default_id = retained_default_binding(outcome, origin, physical)
        selected_id = outcome["pointer"].splitlines()[1]
        operation = outcome["operation"]
        intent = outcome["private"]["intent"].splitlines(keepends=True)
        c.need(default_id != selected_id and re.fullmatch(c.UUID_TEXT, selected_id) and re.fullmatch(c.UUID_TEXT, operation),
               "Invalid exact retained library identities")
        populated_grant = "".join(intent[4:9])
        populated_marker = "".join(intent[26:33])
        populated_payloads = {leaf: (int(proof["node"][2]), proof["sha256"]) for leaf, proof in populated["proofs"].items()
                              if leaf not in assets["inventory"]}

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28 and adb(*boot_cmd).strip() == boot, "Exact scoped execution boot changed")

        def quiet(starts):
            current()
            c.require_selected_cold_process(adb, None)
            c.need(package_starts(adb, anchor) == starts, "Unexpected package process before the next operation")

        def preserve():
            journal = observe_default_move_attempt(private, operation, populated_payloads,
                (populated["payload"]["extent"], populated["payload"]["sha256"]))
            source = default_move_source_identity(private)
            now_origin = c.read_stable_move_leaf(private, origin_path, 320)[0]
            c.need(retained_default_binding(outcome, now_origin, source) == default_id and
                   json.loads(json.dumps(journal)) == outcome["private"] and
                   c.read_stable_move_leaf(private, f"files/library-settings/folder-grants/{operation}", 4352)[0] == populated_grant and
                   c.read_stable_move_leaf(private, f"files/library-settings/folder-verifications/{operation}-{operation}", 256)[0] == populated_marker and
                   observe_destination(adb, assets["folder"], assets["inventory"], before=prior) == populated and
                   observe_destination(adb, old["folder"], old["inventory"]) == old_snapshot and
                   now_origin == origin and
                   c.read_stable_move_leaf(private, original["path"], 81, text=False)[1] == original["proof"] and
                   source == physical, "The old copies or their physical identities changed")

        def inventory():
            return c.read_app_persisted_grants(adb, with_created=True)

        def idle(probe):
            c.need(require_unrelated_installer_or_idle(probe, play_session=tuple(assets["review"]["playUpdate"]), allow_progress=True,
                                                        observe_commit=True) == "idle", "Expected an idle installer before a test-only update")

        def instrument(case, admission, before, *extra):
            nonlocal uncertain, exited_phase
            quiet(before)
            c.spend_settings_retry(storage, admission, dict(generation=run.generation, review=digest, boot=boot, folder=folder))
            uncertain = admission
            output = adb("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", case,
                         "-e", "libraryExpectedDefaultId", default_id, *extra, c.RUNNER, timeout=200, allowed=(0, 1))
            run.path(f"{admission}-instrumentation.txt").write_text(output, encoding="utf8")
            result = c.read_results(output, (case,))
            current()
            after = package_starts(adb, anchor)
            pid = str(require_next_instrumentation_start(before, after))
            await_writer_exit_with_evidence(run, adb, pid, current, f"{admission}-process-refusal.json")
            quiet(after)
            run.save(run.path(f"{admission}-processes.json"), dict(pid=pid, starts=after, boot=boot), durable=True)
            exited_phase = admission
            c.need(result == ([case], []), "The confirmed action failed and must not be replayed")
            return after

        quiet([])
        preserve()
        c.need(c.read_stable_move_leaf(private, pointer, 320)[0] == outcome["pointer"] and inventory() == grants,
               "The verified populated selection is not still active")
        uncertain = INSTALL
        try:
            await_idle_move_installer(adb, tuple(assets["review"]["playUpdate"]), current)
            install_successor(run, adb, current, previous, pair, artifacts, digest, grants, admission=INSTALL, test_only=True,
                              require_installer=idle)
        except BaseException:
            if not spends[1].exists():
                uncertain = None
            raise
        uncertain = None
        starts = instrument(RETURN_CASE, RETURN, [], "-e", "libraryExpectedSelectedId", selected_id)
        returned = c.read_stable_move_leaf(private, pointer, 320)[0]
        c.need(c.require_returned_settings_pointer(returned, origin, 3) == default_id and inventory() == grants and
               "library-empty-move-v1" not in private("ls", "-A", "-1", "files").splitlines(),
               "Explicit Return did not establish the exact empty-Move starting graph")
        preserve()
        quiet(starts)
        run.save(run.path("returned-default.json"), dict(pointer=returned, original=original, grants=grants, physical=physical), durable=True)
        uncertain = None

        docs = require_guest_documents(adb)
        root = f"/sdcard/Documents/{folder}"
        uncertain = "stage-empty-fixture"
        adb("shell", "mkdir", root)
        adb("shell", "mkdir", f"{root}/{left}")
        empty = note_empty_directory(adb, folder)
        c.need(require_guest_documents(adb) == docs, "The fresh empty folder is not in the exact local Documents parent")
        run.save(run.path("positive-empty.json"), dict(boot=boot, folder=folder, destination=empty[0], directories=empty[1]), durable=True)
        preserve()
        c.need(note_empty_directory(adb, folder) == empty and c.read_stable_move_leaf(private, pointer, 320)[0] == returned and
               inventory() == grants, "The exact returned Default or positively empty folder changed before Move")
        starts = instrument(EMPTY_CASE, EMPTY, starts, "-e", "libraryFixtureFolder", folder)
        moved = verify_empty_move_publication(run, adb, private, folder, empty, boot=int(boot), origin=origin, returned=returned,
                                              original=original, prior_catalog=source, grants=grants)
        preserve()
        quiet(starts)
        c.need(require_guest_documents(adb) == docs and {name: run.installed_hash(name) for name in pair} == pair,
               "The final observed host inputs changed")
        run.save(run.path("outcome.json"), moved, durable=True)
        uncertain = None
    finally:
        if run.claimed:
            if uncertain:
                run.save(run.path("uncertain.json"), dict(generation=run.generation, phase=uncertain, folder=folder,
                         replayPermitted=False), durable=True)
            if not uncertain or exited_phase == uncertain:
                c.close_owned(run)
    print("Verified explicit Return to the original Default and one ordinary Empty Move without changing the earlier folders.")


if __name__ == "__main__":
    main(sys.argv[1:])
