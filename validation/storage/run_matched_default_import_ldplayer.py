"""Retained Default Return, two separate Settings confirmations, lost delivery and a read-only Settings check."""
from base64 import b64decode
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from default_populated_move_readback import ISOLATED_ORIGINAL, observe_default_move_attempt, read_synthetic_move_history, sealed_fields
from matched_default_import_fixture import MAX_CATALOG, make_matched_import_fixture
from matched_default_import_readback import INTENTS, STAGES, observe_attempts
from run_default_settings_import_ldplayer import observe_source, write_inputs
from run_default_settings_import_readback import require_unrelated_installer_or_idle
from run_library_restore_ldplayer import release_proof
from run_ordinary_default_move_ldplayer import c, default_move_source_identity
from run_retained_default_move_ldplayer import (
    PURPOSE, await_idle_move_installer, destination_snapshot, last_event, observe_destination, package_starts, require_local_transport,
    require_next_instrumentation_start, require_released_slot,
)
from run_returned_default_empty_move import EMPTY, EMPTY_CASE, RETURN, RETURN_CASE, read_bound_review, retained_default_binding
from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence, require_build_receipt, require_guest_documents
from run_settings_move_cold_handoff import require_isolated_files_manifest
from run_settings_move_interlock_ldplayer import install_successor


STEM = "matched-default-import"
REVIEW = f"ordinary-{STEM}-review.json"
RESUME_REVIEW = f"ordinary-{STEM}-delivery-review.json"
RECOVERED_REVIEW = f"ordinary-{STEM}-delivery-after-stopped-review.json"
CLAIM, INSTALL, RESTORE, MATCH, WITHHOLD, READ = (f"{STEM}-{phase}-v1"
    for phase in ("claim", "install", "return", "two-confirmations", "post-commit-delivery", "retained-settings"))
RESUME_CLAIM = f"{STEM}-delivery-claim-v1"
RECOVERED_CLAIM = f"{STEM}-delivery-after-stopped-claim-v1"
TEST_CLASS = "app.pristinepage.LibraryFolderFilesJourneyTest"
RESTORE_CASE, MATCH_CASE, WITHHOLD_CASE, READ_CASE = (f"{TEST_CLASS}#{case}" for case in
    ("settingsReturnsToTheRetainedDefaultAfterEmptyMove", "settingsConfirmsTheSameMatchedDefaultBackupTwice",
     "cancelsMatchedDefaultImportCallerAfterItsExactCommit", "settingsFindsTheUndeliveredMatchedDefaultImport"))
ORIGINAL = b64decode("iVBORw0KGgoAAAANSUhEUgAAAAMAAAACCAIAAAASFvFNAAAAGElEQVR4nGP4z8DAAME2NjYVFRX///8HAD+JCBdips5AAAAAAElFTkSuQmCC")


def bound_empty_move(storage, review):
    name = review["emptyRun"]
    c.need(re.fullmatch(r"picker-adapter-returned-default-empty-move-[a-f0-9]{12}", name), "Invalid retained Empty Move input")
    raw = storage / name
    m = raw / f"{name}-final-manifest.json"
    anchor = c.settings_run_anchors(raw, review["emptyRelease"])
    outcome, claim, shutdown, assets, stage = (json.loads(anchor(f"{leaf}.json")) for leaf in
        ("outcome", "claim", "shutdown", "artifacts", "positive-empty"))
    snapshot = json.loads(m.read_bytes())["recordSnapshot"]
    for case, phase in ((RETURN_CASE, RETURN), (EMPTY_CASE, EMPTY)):
        c.need(c.read_results(anchor(f"{phase}-instrumentation.txt"), (case,)) == ([case], []), "The exact Empty Move input lacks native proof")
    c.need(claim["name"] == review["guest"] == assets["review"]["guest"] and claim["generation"] == shutdown["generation"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           len(shutdown["after"]) == 2 and all(row["wait"] == row["exit"] == 0 and row["running"] is False for row in shutdown["after"]) and
           outcome["replayPermitted"] is False and outcome["activation"] == 4 and assets["folder"] == stage["folder"],
           "The Empty Move release does not support this retained guest handoff")
    populated, _, _, catalog, writer, prior, old, old_snapshot, _, _ = read_bound_review(storage, assets["review"])
    return outcome, claim, m, snapshot, assets, stage, populated, catalog, writer, prior, old, old_snapshot


def exact_pair(storage, review, previous):
    pair = review["sha256"]
    c.need(re.fullmatch(r"picker-adapter-apk-qualification-[a-f0-9]{12}", review["apkRun"]) and
           set(pair) == set(previous) == {c.APP, c.TEST} and pair[c.APP] == previous[c.APP] and pair[c.TEST] != previous[c.TEST],
           "Expected a distinct test-only successor and unchanged app")
    package = storage / review["apkRun"]
    receipt = package / "build-receipt.json"
    c.need(c.sha(receipt) == review["buildReceiptSha256"], "The exact matched test build receipt changed")
    require_build_receipt(receipt.read_bytes(), review["source"], pair)
    artifacts = {name: package / f"{name}.apk" for name in pair}
    proof = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
             for name, path in artifacts.items()}
    c.require_independent_manifests(proof.values())
    require_isolated_files_manifest(proof[c.TEST]["manifest"])
    return artifacts


def require_resume_spends(spends, prior_review, generation, prior_release, folder, boot):
    base = dict(generation=generation, review=prior_review, folder=folder)
    c.need(spends == {
        CLAIM: dict(base, prior=prior_release), INSTALL: dict(generation=generation, receiptSha256=prior_review),
        RESTORE: dict(base, boot=boot), MATCH: dict(base, boot=boot),
    }, "The completed prefix or unspent delivery suffix changed")


def spent_records(storage):
    records = {}
    for phase in (CLAIM, INSTALL, RESTORE, MATCH, RESUME_CLAIM, RECOVERED_CLAIM, WITHHOLD, READ):
        path = storage / f"settings-retry-spent-{phase}.json"
        if path.exists():
            c.need(path.resolve(strict=True) == path and 0 < path.stat().st_size <= 2048, "Invalid Import spend record")
            records[phase] = json.loads(path.read_bytes())
    return records


def require_stopped_resume_spend(spends, first_start):
    c.need(not {READ, WITHHOLD, RECOVERED_CLAIM}.intersection(spends) and spends.get(RESUME_CLAIM) == first_start,
           "The exact verification-only startup spend changed or the delivery suffix is no longer fresh")
    return {phase: value for phase, value in spends.items() if phase != RESUME_CLAIM}


def require_launch_headroom(workspace_free, guest_free, *, after_stopped):
    c.need(min(workspace_free, guest_free) >= (14 if after_stopped else 13) * 1024**3,
           "The workspace or guest volume lacks the required readback headroom")


def closing_matched_guest(require_absent, record_blocked, shutdown):
    try:
        require_absent()
    except Exception:
        record_blocked()
        raise
    try:
        # No allocator wait/retry may reuse the preceding Android process observation.
        shutdown()
    except FileExistsError:
        record_blocked()
        raise


def bound_match_resume(storage, resume, review, original_claim):
    name, digest = resume["stoppedRun"], resume["stoppedRelease"]
    c.need(re.fullmatch(rf"picker-adapter-{STEM}-[a-f0-9]{{12}}", name) and re.fullmatch(r"[a-f0-9]{64}", digest),
           "Invalid completed Import prefix release")
    raw = storage / name
    manifest = raw / f"{name}-final-manifest.json"
    c.need(0 < manifest.stat().st_size <= 64 * 1024, "Invalid completed Import manifest extent")
    anchor = c.settings_run_anchors(raw, digest)
    claim, shutdown, artifacts, returned, incomplete = (json.loads(anchor(f"{leaf}.json")) for leaf in
        ("claim", "shutdown", "artifacts", "returned-default", "uncertain"))
    prior_processes = []
    seen = set()
    for phase, case in ((RESTORE, RESTORE_CASE), (MATCH, MATCH_CASE)):
        c.need(c.read_results(anchor(f"{phase}-instrumentation.txt"), (case,)) == ([case], []),
               "The retained Settings prefix does not have two passing native phases")
        process = json.loads(anchor(f"{phase}-process.json"))
        c.need(process["boot"] == returned["boot"] and process["pid"] not in seen and process["pid"] ==
               str(require_next_instrumentation_start(prior_processes, process["starts"])), "The retained app PID differs")
        seen.add(process["pid"])
        prior_processes = process["starts"]
    generation, folder, boot = claim["generation"], artifacts["folder"], returned["boot"]
    c.independent_fixture_children(folder)
    c.need(claim["name"] == original_claim["name"] == review["guest"] and artifacts["review"] == review and
           generation == shutdown["generation"] and claim["runtime_processes"] == shutdown["originalProcesses"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           len(shutdown["after"]) == 2 and all(p["wait"] == p["exit"] == 0 and not p["running"] for p in shutdown["after"]) and
           incomplete == dict(generation=generation, phase=MATCH, replayPermitted=False) and
           re.fullmatch(r"[1-9][0-9]{0,9}", boot), "The preserved partial run is not the exact stopped Import prefix")

    stopped_after = resume.get("verificationOnly")
    first_start = None
    if stopped_after is not None:
        claim, manifest, boot_floor, first_start = bound_stopped_resume(
            storage, stopped_after, claim, resume, folder, old_boot=int(boot))
    else:
        boot_floor = int(boot)

    def unspent():
        spends = spent_records(storage)
        if first_start is not None:
            spends = require_stopped_resume_spend(spends, first_start)
        require_resume_spends(spends, resume["priorReview"], generation, original_claim["generation"], folder, boot)

    unspent()
    trace = anchor("commands.jsonl")
    c.need(len(trace) <= 512 * 1024, "The retained matched Import trace exceeds its budget")
    witness = f"files/library-matched-import-witness-{folder}"
    calls = [json.loads(line) for line in trace.splitlines()]

    def read_record(*args):
        prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"], "shell", "run-as", c.APP]
        rows = [row for row in calls if row["argv"] == [*prefix, *args]]
        c.need(rows and all(row["exit"] == 0 and row["stdout"] == rows[0]["stdout"] for row in rows),
               "The retained trace lacks the exact stable match witness")
        return rows[0]["stdout"]

    text, proof = c.read_stable_move_leaf(read_record, witness, 768)
    fields = text.splitlines()
    c.need(len(fields) == 10 and re.fullmatch(c.UUID_TEXT, fields[6]), "The retained witness has no exact first operation")
    first = fields[6]
    first_intent = c.read_stable_move_leaf(read_record, f"{INTENTS}/{first}/intent", 512)[1]
    first_candidate = c.read_stable_move_leaf(read_record, f"{STAGES}/{first}/candidate.sqlite", MAX_CATALOG, text=False)[1]
    return dict(raw=raw, claim=claim, manifest=manifest, snapshot=json.loads(manifest.read_bytes())["recordSnapshot"], boot_floor=boot_floor,
                returned=returned, folder=folder, inventory=artifacts["source"], nodes=json.loads(anchor("source-before.json")),
                witness=(text, proof), first=(first, first_intent, first_candidate), require_unspent=unspent)


def bound_stopped_resume(storage, ended, predecessor, resume, folder, *, old_boot):
    name, digest = ended["releaseRun"], ended["release"]
    c.need(re.fullmatch(r"picker-adapter-matched-default-stopped-[a-f0-9]{12}", name) and re.fullmatch(r"[a-f0-9]{64}", digest),
           "Invalid verification-only release identity")
    previous_seal = storage / RESUME_REVIEW
    c.need(0 < previous_seal.stat().st_size <= 8192 and c.sha(previous_seal) == ended["review"],
           "The intervening read-only startup review changed")
    earlier = json.loads(previous_seal.read_bytes())
    c.need(all(earlier[key] == resume[key] for key in ("priorReview", "stoppedRun", "stoppedRelease")) and
           "verificationOnly" not in earlier, "The prior delivery admission bound a different original prefix")
    raw = storage / name
    anchor = c.settings_run_anchors(raw, digest)
    retained = json.loads(anchor("retained-pre-writer.json"))
    stopped_proof = json.loads(anchor("shutdown.json"))
    original = retained["run"]
    # This is a separately reviewed exact trace, not a classifier for arbitrary shell commands.
    c.need(original == ended["readOnlyRun"] and re.fullmatch(rf"picker-adapter-{STEM}-[a-f0-9]{{12}}", original) and
           retained["digest"]["trace"] == ended["readOnlyTrace"] and retained["stoppedBeforeAnyNewWriter"] is True,
           "This is not a retained pre-writer refusal")
    ended_raw = storage / original
    observed = {}
    for key, leaf in (("trace", "commands.jsonl"), ("claim", "claim.json"), ("pending", "cleanup-pending.json")):
        path = ended_raw / f"{original}-{leaf}"
        c.need(path.resolve(strict=True) == path and 0 < path.stat().st_size <= 512 * 1024 and
               c.sha(path) == retained["digest"][key], "The retained failed boot admission changed")
        observed[key] = path.read_bytes()
    claim, pending = map(json.loads, (observed["claim"], observed["pending"]))
    c.need(claim["name"] == predecessor["name"] and claim["installation"] == predecessor["installation"] and
           claim["index"] == predecessor["index"] and claim["serial"] == predecessor["serial"] and
           stopped_proof["verificationOnly"] is True and stopped_proof["ownedShutdownVerified"] is True and
           stopped_proof["storageDeleted"] is False and stopped_proof["generation"] == pending["generation"] == claim["generation"] and
           stopped_proof["originalProcesses"] == claim["runtime_processes"] and len(stopped_proof["after"]) == 2 and
           all(p is None or (p["wait"] == 0 and not p["running"]) for p in stopped_proof["after"]) and
           pending["phase"] is None and pending["replayPermitted"] is False and
           re.fullmatch(r"[1-9][0-9]{0,9}", pending["boot"]) and int(pending["boot"]) > old_boot,
           "The intervening release is not exact pre-writer process exit proof")
    return claim, raw / f"{name}-final-manifest.json", int(pending["boot"]), dict(
        generation=claim["generation"], review=ended["review"], folder=folder, prior=predecessor["generation"])


def main(args):
    continuation = {"--delivery-only": RESUME_REVIEW, "--delivery-after-stopped": RECOVERED_REVIEW}
    c.need(__debug__ and len(args) in (1, 2) and (len(args) == 1 or args[0] in continuation) and
           re.fullmatch(r"[a-f0-9]{64}", args[-1]) and Path.cwd().resolve() == c.ROOT and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES) and shutil.which("sqlite3"), "Require exact reviewed local Import")
    digest = args[-1]
    storage = c.ROOT / "validation/raw/storage"
    seal = storage / (continuation[args[0]] if len(args) == 2 else REVIEW)
    c.need(0 < seal.stat().st_size <= 8192 and c.sha(seal) == digest, "The exact Import seal changed")
    review = json.loads(seal.read_bytes())
    resume = review if len(args) == 2 else None
    if resume is not None:
        c.need(("verificationOnly" in resume) == (args[0] == "--delivery-after-stopped"),
               "The reviewed delivery route does not match its release")
        prior_seal = storage / REVIEW
        c.need(0 < prior_seal.stat().st_size <= 8192 and c.sha(prior_seal) == resume["priorReview"],
               "The original matched Import approval changed")
        review = json.loads(prior_seal.read_bytes())
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(head == (resume or review)["harness"] and re.fullmatch(r"[a-f0-9]{40}", review["source"]) and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]) and
           subprocess.run(["git", "diff", "--quiet", review["source"], head, "--", *c.INPUTS]).returncode == 0,
           "The exact Import source or runner changed")
    empty, claim, manifest, snapshot, assets, stage, populated, source, writer, prior, old, old_snapshot = bound_empty_move(storage, review)
    previous, pair = assets["review"]["sha256"], review["sha256"]
    packages = exact_pair(storage, review, previous)
    retained = bound_match_resume(storage, resume, review, claim) if resume else None
    if retained:
        claim, manifest, snapshot = (retained[k] for k in ("claim", "manifest", "snapshot"))
    folder = retained["folder"] if retained else "PristinePage-tree-" + uuid4().hex[:12]
    child, _ = c.independent_fixture_children(folder)
    label = f"picker-adapter-{STEM}-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, review["guest"], raw, f"pristinepage-{STEM}-" + os.environ["OPENCODE_SESSION_ID"])
    spent = {phase: storage / f"settings-retry-spent-{phase}.json" for phase in
             (CLAIM, INSTALL, RESTORE, MATCH, RESUME_CLAIM, RECOVERED_CLAIM, WITHHOLD, READ)}
    library = empty["library"]
    grants = tuple(tuple(grant) for grant in empty["grants"])
    original = empty["original"]
    original_path = original["path"]
    original_proof = dict(original["proof"], node=tuple(original["proof"]["node"]))
    c.need((c.sha256(ORIGINAL).hexdigest(), len(ORIGINAL)) == ISOLATED_ORIGINAL and original_proof["sha256"] == ISOLATED_ORIGINAL[0],
           "Unexpected exact synthetic original")

    def spend(phase, generation, **kwargs):
        c.spend_settings_retry(storage, phase, dict(generation=generation, review=digest, folder=folder, **kwargs))

    def admit(stopped):
        if retained:
            retained["require_unspent"]()
        expected_release = (resume.get("verificationOnly", {}).get("release", resume["stoppedRelease"]) if resume else review["emptyRelease"])
        c.need(c.sha(seal) == digest and c.sha(manifest) == expected_release and
               (retained or not any(path.exists() for path in spent.values())), "Missing exact fresh operation spends or evidence")
        require_launch_headroom(*(shutil.disk_usage(p).free for p in (c.ROOT, ns["CONSOLE"].parent / "vms")),
                                after_stopped=bool(resume and "verificationOnly" in resume))
        c.verify_bound_recipe_release(claim, stopped, manifest, snapshot)
        require_local_transport(stopped)

    require_released_slot(ns["COORD"])
    raw.mkdir()
    fixture = (retained["raw"] if retained else raw) / "synthetic-matched-source"
    if retained:
        source_inventory = retained["inventory"]
        c.need(len(source_inventory) == 3 and all(re.fullmatch(rf"(?:generations/{c.UUID_TEXT}\.complete|catalogs/{c.UUID_TEXT}\.sqlite|objects/[a-f0-9]{{64}})", leaf) and
               c.sha(fixture / leaf) == value for leaf, value in source_inventory.items()), "The retained synthetic fixture changed")
        marker_leaf, = (leaf for leaf in source_inventory if leaf.startswith("generations/"))
    else:
        generation = str(uuid4())
        source_inventory = make_matched_import_fixture(fixture, source, populated["private"]["source_catalog"][1], ORIGINAL, str(uuid4()), generation)
        marker_leaf = f"generations/{generation}.complete"
    marker = (fixture / marker_leaf).read_bytes().decode("ascii")
    write_inputs(raw, label, dict(review=review, folder=folder, source=source_inventory, **({"continuation": resume} if resume else {})))
    claim_phase = RECOVERED_CLAIM if resume and "verificationOnly" in resume else RESUME_CLAIM if retained else CLAIM
    Run = c.run_type(ns, purpose=PURPOSE, operation="PristinePage retained matched Default Settings Import",
                     admit_released=admit, before_claim=lambda generation: spend(claim_phase, generation, prior=claim["generation"]))
    run = Run(label, None, 0)
    uncertain = exited = None
    require_absent = None
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        target = [ns["ADB"], "-s", run.serial]
        adb = lambda *args, **options: run.command([*target, *args], **options)
        private = lambda *args: adb("shell", "run-as", c.APP, *args)
        boot_cmd = ("shell", "settings", "get", "global", "boot_count")
        boot = None

        def current():
            c.recheck_target(run, ns)
            c.need(boot is not None and run.owned()["api"] == 28 and adb(*boot_cmd).strip() == boot, "The owned Import boot changed")

        def require_absent():
            current()
            c.require_selected_cold_process(adb, None)
            current()

        count = adb(*boot_cmd).strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", count) and int(count) < 2**31, "No exact current Android boot")
        boot = count
        c.need((retained["boot_floor"] if retained else int(stage["boot"])) < int(boot), "No exact later retained boot")
        anchor = last_event(adb)
        starts = []
        pids = set()

        def quiet():
            require_absent()
            c.need(package_starts(adb, anchor) == starts, "An extra package process started outside this exact phase")

        pointer_path = "files/library-settings/active-library"
        origin_path = "files/library-settings/default-origin"
        origin = c.read_stable_move_leaf(private, origin_path, 320)[0]
        physical = default_move_source_identity(private)
        c.need(retained_default_binding(populated, origin, physical) == library, "The original Default changed")
        empty_root = stage["destination"]
        binding = sealed_fields(empty["private"]["intent"], 20, 10240)
        op = empty["operation"]
        empty_marker = "\n".join(binding[12:19]) + "\n"
        empty_grant = "\n".join(binding[7:12]) + "\n"
        empty_inventory = {f"objects/{ISOLATED_ORIGINAL[0]}": ISOLATED_ORIGINAL[0],
                           f"generations/{op}.complete": c.sha256(empty_marker.encode("ascii")).hexdigest(),
                           f"catalogs/{op}.sqlite": empty["catalog"][1]}
        retained_receipts = {f"files/library-empty-move-v1/{op}/move-empty.{leaf}": empty["private"][key]
                             for leaf, key in (("intent", "intent"), ("complete", "complete"), ("ack", "ack"))}
        before_populated = destination_snapshot(populated["publication"])
        populated_op = populated["operation"]
        populated_intent = populated["private"]["intent"].splitlines(keepends=True)
        populated_payloads = {leaf: (int(proof["node"][2]), proof["sha256"]) for leaf, proof in before_populated["proofs"].items()
                              if leaf not in writer["inventory"]}
        populated_catalog = before_populated["payload"]["extent"], before_populated["payload"]["sha256"]
        docs = require_guest_documents(adb)

        def preserve(pointer):
            c.need(c.read_stable_move_leaf(private, pointer_path, 320)[0] == pointer and
                   c.read_stable_move_leaf(private, origin_path, 320)[0] == origin and
                   default_move_source_identity(private) == physical and c.read_app_persisted_grants(adb, with_created=True) == grants and
                   c.read_stable_move_leaf(private, original_path, 81, text=False)[1] == original_proof and
                   require_guest_documents(adb) == docs, "The exact Default storage, pointer or grants changed")
            c.need(observe_destination(adb, writer["folder"], writer["inventory"], before=prior) == before_populated and
                   observe_destination(adb, old["folder"], old["inventory"]) == old_snapshot, "An earlier spent destination changed")
            c.need(all(adb("shell", "stat", "-c", "%F:%d:%i", path).strip() == node for path, node in stage["directories"].items()) and
                   adb("shell", "ls", "-A", "-1", empty_root.rsplit("/", 1)[0]).splitlines() == [empty_root.rsplit("/", 1)[1]] and
                   adb("shell", "ls", "-A", "-1", f"{empty_root}/staging").splitlines() == [], "The verified empty Move root changed")
            c.verify_unchanged_settings_destination(adb, empty_root, empty_inventory, extra_names={"staging"})
            c.need(c.read_stable_move_leaf(private, f"files/library-settings/folder-grants/{op}", 4352)[0] == empty_grant and
                   c.read_stable_move_leaf(private, f"files/library-settings/folder-verifications/{op}-{op}", 256)[0] == empty_marker and
                   all(c.read_stable_move_leaf(private, path, 10240)[0] == text for path, text in retained_receipts.items()),
                   "The earlier retained Empty Move evidence changed")
            journal = observe_default_move_attempt(private, populated_op, populated_payloads, populated_catalog)
            c.need(json.loads(json.dumps(journal)) == populated["private"] and
                   c.read_stable_move_leaf(private, f"files/library-settings/folder-grants/{populated_op}", 4352)[0] == "".join(populated_intent[4:9]) and
                   c.read_stable_move_leaf(private, f"files/library-settings/folder-verifications/{populated_op}-{populated_op}", 256)[0] == "".join(populated_intent[26:33]),
                   "The earlier populated Move journal, grant or marker changed")

        def instrument(phase, case, *extra):
            nonlocal starts, uncertain, exited
            c.need(not retained or phase in (WITHHOLD, READ), "Delivery-only continuation cannot replay the completed prefix")
            quiet()
            if phase == WITHHOLD:
                c.need(not spent[WITHHOLD].exists() and not spent[READ].exists(), "Delivery suffix is no longer unspent")
            spend(phase, run.generation, boot=boot)
            uncertain = phase
            # The paired confirmation includes two bounded Files reviews and the preceding natural OCR settlement. Leave enough time to collect its terminal verdict instead of cutting off a live writer.
            timeout = 480 if phase == MATCH else 260
            output = adb("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", case,
                         "-e", "libraryExpectedDefaultId", library, *extra, c.RUNNER, timeout=timeout, allowed=(0, 1))
            run.path(f"{phase}-instrumentation.txt").write_text(output, encoding="utf8")
            result = c.read_results(output, (case,))
            after = package_starts(adb, anchor)
            pid = str(require_next_instrumentation_start(starts, after))
            c.need(pid not in pids, "The next witness has no distinct PID on this exact boot")
            await_writer_exit_with_evidence(run, adb, pid, current, f"{phase}-process-refusal.json")
            starts = after
            quiet()
            run.save(run.path(f"{phase}-process.json"), dict(pid=pid, starts=starts, boot=boot), durable=True)
            pids.add(pid)
            exited = phase
            c.need(result == ([case], []), "The exact Import phase failed or lost delivery; no replay")

        quiet()
        if retained:
            prefix = retained["returned"]
            returned = prefix["pointer"]
            c.need(c.require_returned_settings_pointer(returned, origin, 5) == library and prefix["physical"] == physical and
                   tuple(map(tuple, prefix["grants"])) == grants, "The intervening Return does not bind the original Default")
            preserve(returned)
            source_nodes = retained["nodes"]
        else:
            preserve(empty["pointer"])
            play = tuple(writer["review"]["playUpdate"])
            await_idle_move_installer(adb, play, current)
            uncertain = INSTALL
            try:
                def idle(probe):
                    c.need(require_unrelated_installer_or_idle(probe, play_session=play, allow_progress=True, observe_commit=True) == "idle",
                           "Missing a positively idle installer")
                install_successor(run, adb, current, previous, pair, packages, digest, grants, admission=INSTALL,
                                  test_only=True, require_installer=idle)
            except BaseException:
                if not spent[INSTALL].exists():
                    uncertain = None
                raise
            uncertain = None
            instrument(RESTORE, RESTORE_CASE)
            returned = c.read_stable_move_leaf(private, pointer_path, 320)[0]
            c.need(c.require_returned_settings_pointer(returned, origin, 5) == library and
                   not {"library-default-import-intents", "library-default-import-stages"}.intersection(private("ls", "-A", "-1", "files/store").splitlines()),
                   "The original Default has not been independently restored without prior imports")
            preserve(returned)
            parent, source_tree = f"/sdcard/Documents/{folder}", f"/sdcard/Documents/{folder}/{child}"
            quiet()
            c.need(require_guest_documents(adb) == docs and c.read_stable_move_leaf(private, pointer_path, 320)[0] == returned,
                   "The exact staging parent or returned Default changed")
            uncertain = "stage-matched-source"
            adb("shell", "mkdir", parent)
            c.stage_synthetic_files(adb, fixture, source_tree, source_inventory)
            source_nodes = observe_source(adb, folder, source_inventory)
        run.save(run.path("returned-default.json"), dict(boot=boot, pointer=returned, physical=physical, grants=grants), durable=True)
        run.save(run.path("source-before.json"), source_nodes, durable=True)
        uncertain = None

        def stable():
            quiet()
            preserve(returned)
            c.need(observe_source(adb, folder, source_inventory) == source_nodes and
                   private("ls", "-A", "-1", "files/store/sources").splitlines() == [original_path.split("/")[-2]] and
                   private("ls", "-A", "-1", "files/library-working-scratch").splitlines() == [] and
                   {name: run.installed_hash(name) for name in pair} == pair, "The original, private scratch or source changed during Import")

        def attempts(operations):
            now = adb("shell", "date", "+%s").strip()
            c.need(re.fullmatch(r"[1-9][0-9]{9}", now), "Require the guest's observed wall clock for Undo expiry")
            return observe_attempts(run, private, target, operations, library, marker, source, int(now) * 1000 + 999)

        extra = ("-e", "libraryFixtureFolder", folder)
        stable()
        if not retained:
            instrument(MATCH, MATCH_CASE, *extra)
        match_path = f"files/library-matched-import-witness-{folder}"
        witness = c.read_stable_move_leaf(private, match_path, 768)
        if retained:
            c.need(witness == retained["witness"], "The prior confirmation witness changed after its exact process exit")
        matched = witness[0].splitlines()
        c.need(len(matched) == 10 and matched[0] == "matched-default-import-v1" and
               all(re.fullmatch(c.UUID_TEXT, field) for field in [*matched[1:5], *matched[6:10]]) and
               re.fullmatch(r"[a-f0-9]{64}", matched[5]), "Invalid repeated confirmation evidence")
        baseline, _ = read_synthetic_move_history(source, (2,), "Invalid retained Default history")
        c.need(matched[1:4] == [baseline[0][i] for i in (1, 2, 12)], "The native witness named a different Default scan")
        ops = matched[6:8]
        twice = attempts(ops)
        if retained:
            first, intent, candidate = retained["first"]
            c.need(first == ops[0] and twice[first]["intent"] == intent and twice[first]["candidate"] == candidate,
                   "The first closed attempt no longer matches the native prefix trace")
        c.need([twice[op]["producer"] for op in ops] == matched[8:10], "The closed candidates did not match the live OCR producers")
        stable()
        run.save(run.path("matched-repeated.json"), dict(evidence=matched, attempts=twice), durable=True)
        uncertain = None
        instrument(WITHHOLD, WITHHOLD_CASE, *extra)
        lost = c.read_stable_move_leaf(private, f"files/library-matched-import-delivery-{folder}", 38)[0]
        c.need(re.fullmatch(c.UUID_TEXT + r"\n", lost) and lost[:-1] not in ops, "Missing separate undelivered operation")
        ops.append(lost[:-1])
        triple = attempts(ops)
        c.need(all(triple[key] == value for key, value in twice.items()), "An earlier confirmed receipt changed")
        stable()
        run.save(run.path("undelivered-commit.json"), dict(operation=ops[-1], attempts=triple), durable=True)
        uncertain = None
        instrument(READ, READ_CASE, "-e", "libraryExpectedImportOperation", ops[-1],
                   "-e", "libraryExpectedImportProducer", triple[ops[-1]]["producer"],
                   "-e", "libraryExpectedImportDocument", matched[1], "-e", "libraryExpectedImportPage", matched[2],
                   "-e", "libraryExpectedImportSource", matched[3])
        stable()
        c.need(attempts(ops) == triple, "Settings replayed or changed a matched import")
        run.save(run.path("outcome.json"), dict(library=library, activation=5, operations=ops, attempts=triple,
                 settingsConfirmations=2, callerCanceledAfterCommit=True, recoveredInSettingsWithoutProvider=True, replayPermitted=False), durable=True)
        uncertain = None
    finally:
        if run.claimed:
            if uncertain:
                run.save(run.path("uncertain.json"), dict(generation=run.generation, phase=uncertain, replayPermitted=False), durable=True)
            if uncertain is None or exited == uncertain:
                if require_absent is None:
                    # No successful ready-guest admission or dispatch occurred; the allocator owns partial boot cleanup.
                    c.close_owned(run)
                else:
                    closing_matched_guest(require_absent, lambda: run.save(run.path("cleanup-pending.json"),
                        dict(generation=run.generation, boot=boot, phase=uncertain,
                             reason="app-process-or-shutdown-lock-not-verified", replayPermitted=False), durable=True),
                        run.close_owned)
                    release_proof(run)


if __name__ == "__main__":
    main(sys.argv[1:])
