"""Run the two existing Move interlock controls in fresh isolated scopes, with no APK replacement."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from run_recipe_process_diagnostic_ldplayer import READBACK_RELEASE, reconciled_grant_inventory
from run_selected_recipe_death_ldplayer import await_writer_exit, require_build_receipt, require_idle_installer
from run_settings_move_ldplayer import (
    GUEST_PURPOSE, admit_early_open_failure, c, preserve_spent_recipes, publication_digest, require_guest_documents, require_local_transport,
    require_released_slot, verify_closed_move_catalog,
)
from run_settings_move_readback_ldplayer import MOVE_RUN, retained_move, retry_read_once


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#competingSelectedApplyCannotStrandAnInterruptedMove"
LATE_GRANT_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#moveDoesNotAcknowledgeAfterLosingTheDestinationWriteGrant"
PRIOR = "picker-adapter-settings-move-readback-4279c7cd20f6"
RELEASE = "7ac9d43f0ce69cfb06c5e8590b0875c09a10c97fc27e3159cc76d64764c5f1a1"
PHASES = ("issuing", "adopted")
ISSUING_RUN = "picker-adapter-settings-move-interlock-b32865241882"
ISSUING_RELEASE = "8eb54e354ee786bc342787a90ef44288deeeac6cdbc0b2a0a6f57bf3971d4919"
ADOPTED_REFUSAL_RUN = "picker-adapter-settings-move-interlock-db977dd15f20"
ADOPTED_REFUSAL_RELEASE = "3dbedcc072b4be56597a71ae33b2acbe4cfe5408d44b7df18331e6ad6a1e29db"
ADOPTED_GRANT_RUN = "picker-adapter-settings-move-interlock-1d4b05532d3c"
ADOPTED_GRANT_RELEASE = "12bea93c4a93e478e12c6c53b544a8f5836fd37a9ca8bdf9ec90175114d83166"
ADOPTED_TRANSPORT_RUN = "picker-adapter-settings-move-interlock-a3fad9c06ca0"
ADOPTED_TRANSPORT_RELEASE = "9282a6db31cf132a466ae08c12ee91d1ab6aca6cedd8266fe7b769c624da49b3"


def frozen(value):
    """Compare native observations with the exact JSON representation retained by the previous run."""
    return json.loads(json.dumps(value))


def prior_move(storage):
    prior = storage / PRIOR
    anchor = c.settings_run_anchors(prior, RELEASE)
    claim, artifacts, outcome, evidence = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "outcomes.json", "verified-move-evidence.json"))
    writer = storage / MOVE_RUN
    writer_anchor, writer_claim, build, folder, operation, _, baseline, _, _ = retained_move(writer)
    pair = {name: proof["sha256"] for name, proof in build["proof"].items()}
    grants = c.read_app_persisted_grants(
        lambda *args, **_: retained_output(anchor("commands.jsonl"), args), with_created=True)
    c.need(claim["name"] == writer_claim["name"] and artifacts["readOnly"] is True and
           artifacts["operation"] == outcome["operation"] == operation and artifacts["installedSha256"] == pair and
           set(pair) == {c.APP, c.TEST} and outcome["boot"] == 10 and outcome["readbackBoot"] == 12 and
           outcome["earlierFixturesPreserved"] is True and outcome["sourcePreserved"] is True and
           all(outcome[key] is False for key in ("replayPermitted", "appLaunched", "providerWriterLaunched")) and
           outcome["activePointerSha256"] == publication_digest(evidence["private"]["active"]) and
           len(grants) == 4 and frozen([grant[:-1] for grant in grants]) == evidence["grants"],
           "The prior ordinary Settings Move is not the exact completed release")
    first = storage / "picker-adapter-settings-move-34f054f02a17"
    _, first_build, first_folder, recipes = admit_early_open_failure(first)
    old = c.settings_run_anchors(storage / "picker-adapter-recipe-readback-98337ebfbd8f", READBACK_RELEASE)
    original_grants = reconciled_grant_inventory(json.loads(row) for row in old("commands.jsonl").splitlines())
    manifest = prior / f"{PRIOR}-final-manifest.json"
    return claim, manifest, pair, grants, (build, folder, operation, baseline, evidence), (
        first_build, first_folder, json.loads(writer_anchor("prior-fixtures-before.json")), recipes, original_grants,
    )


def retained_output(trace, args):
    responses = set()
    for line in trace.splitlines():
        row = json.loads(line)
        if row.get("exit") == 0 and tuple(row["argv"][3:]) == args:
            responses.add(c.parse_app_persisted_grants(row["stdout"], with_created=True))
            last = row["stdout"]
    c.need(len(responses) == 1, "The released API 28 grant creation inventory is missing or inconsistent")
    return last


def observe_isolated(attempt, adb, private):
    folder, source_files, destination_files, operation, baseline, source, late_grant_loss = attempt
    _, destination_name = c.independent_fixture_children(folder)
    publication = c.observe_move_folders(adb, folder, source_files, destination_files, operation=operation, baseline=baseline)
    destination = f"/sdcard/Documents/{folder}/{destination_name}"
    nodes = {leaf: publication["nodes"][f"{destination}/{leaf}"]["node"][:2] for leaf in publication["payloads"]}
    captured = c.observe_move_private(private, folder, operation, source, publication["payloads"], interlock=True,
                                      final_nodes=nodes, late_grant_loss=late_grant_loss)
    return publication, captured


def phase_command(folder, phase):
    launch = ("shell", "am", "instrument", "-w", "-r", "-e", "class", case_for(phase), "-e", "libraryFixtureFolder", folder)
    if phase != "late-grant":
        launch += ("-e", "libraryMoveInterruption", phase.removesuffix("-fresh"))
    return (*launch, c.RUNNER)


def case_for(phase):
    c.need(phase in (*PHASES, "adopted-fresh", "late-grant"), "Unknown interlock witness")
    return LATE_GRANT_CASE if phase == "late-grant" else CASE


def retained_fixtures(raw, phase, folder, baseline):
    fixtures = []
    for role, name in zip(("source", "destination"), c.independent_fixture_children(folder), strict=True):
        root = raw / f"{phase}-{role}"
        endpoint = f"/sdcard/Documents/{folder}/{name}/"
        inventory = {path.removeprefix(endpoint): proof["sha256"] for path, proof in baseline["nodes"].items() if path.startswith(endpoint)}
        c.need(len(inventory) == 4 and
               all(re.fullmatch(rf"catalogs/{c.UUID_TEXT}\.sqlite|generations/{c.UUID_TEXT}\.complete|objects/[a-f0-9]{{64}}", leaf) and
                   root.joinpath(leaf).is_file() and c.sha(root / leaf) == value for leaf, value in inventory.items()),
               "A retained interlock fixture changed")
        fixtures.append((root, inventory))
    for item in baseline["nodes"].values():
        item["node"] = tuple(item["node"])
    return fixtures


def retained_issuing(storage, pair, old_claim):
    raw = storage / ISSUING_RUN
    anchor = c.settings_run_anchors(raw, ISSUING_RELEASE)
    claim, inputs, staged, refusal, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "issuing-baseline.json", "issuing-refusal.json", "shutdown.json"))
    folder, baseline, boot = (staged[key] for key in ("folder", "baseline", "boot"))
    c.independent_fixture_children(folder)
    spent = json.loads((storage / "settings-retry-spent-settings-move-interlock-issuing-v1.json").read_bytes())
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    scoped = [row for row in trace if row["argv"][:3] == prefix]
    launches = [index for index, row in enumerate(scoped) if row["argv"][3:6] == ["shell", "am", "instrument"]]
    c.need(len(launches) == 1, "The spent issuing case must have exactly one launch")
    launch = scoped[launches[0]]
    post = scoped[launches[0] + 1:]
    c.need(claim["name"] == old_claim["name"] and claim["ownership_history"][-1]["generation"] == old_claim["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs == dict(priorRelease=RELEASE, installedSha256=pair, phases=list(PHASES), installsPermitted=False) and
           boot == 13 and spent == dict(generation=claim["generation"], phase="issuing", boot=boot, folder=folder) and
           refusal == dict(lastPhase="instrumentation-returned", failureType="RuntimeError", preservation="unverified", replayPermitted=False) and
           launch["argv"][3:] == list(phase_command(folder, "issuing")) and launch["exit"] == 0 and
           launch["stdout"] == anchor("issuing-instrumentation.txt") and c.read_results(launch["stdout"], (CASE,)) == ([CASE], []) and
           bool(post) and all(len(row["argv"]) == 5 and row["argv"][3] == "shell" and "ps -A -o PID,NAME" in row["argv"][4]
                              and row["exit"] == 71 and row["stdout"] == "selected-processes-refused:package-present\n" for row in post),
           "The retained issuing result is not the exact passed transcript and subsequent process refusal")
    fixtures = retained_fixtures(raw, "issuing", folder, baseline)
    return claim, raw / f"{raw.name}-final-manifest.json", (folder, fixtures, baseline, boot)


def retained_adopted_refusal(storage, pair, old_claim):
    raw = storage / ADOPTED_REFUSAL_RUN
    anchor = c.settings_run_anchors(raw, ADOPTED_REFUSAL_RELEASE)
    claim, inputs, staged, refusal, shutdown, verified = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "adopted-baseline.json", "adopted-refusal.json", "shutdown.json", "issuing-verified.json"))
    folder, baseline, boot = (staged[key] for key in ("folder", "baseline", "boot"))
    c.independent_fixture_children(folder)
    spent = json.loads((storage / "settings-retry-spent-settings-move-interlock-adopted-v1.json").read_bytes())
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    launches = [row for row in trace if "instrument" in row["argv"]]
    native = anchor("adopted-instrumentation.txt")
    c.need(claim["name"] == old_claim["name"] and claim["ownership_history"][-1]["generation"] == old_claim["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs == dict(priorRelease=ISSUING_RELEASE, installedSha256=pair, phases=["adopted"], installsPermitted=False) and
           boot == 14 and verified["writerBoot"] == 13 and spent == dict(generation=claim["generation"], phase="adopted", boot=boot, folder=folder) and
           refusal == dict(lastPhase="instrumentation-returned", failureType="RuntimeError", preservation="unverified", replayPermitted=False) and
           len(launches) == 1 and launches[0]["argv"][:3] == [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]] and
           launches[0]["argv"][3:] == list(phase_command(folder, "adopted")) and launches[0]["stdout"] == native and
           c.read_results(native, (CASE,)) == ([], [CASE]) and
           "INSTRUMENTATION_STATUS: stack=java.lang.IllegalStateException: Files did not return after the one exact selection\n" in native and
           "LibraryFolderFilesJourneyTest.withIndependentFilesSelections(LibraryFolderFilesJourneyTest.kt:2243)" in native,
           "The retained adopted result is not the exact Files-return refusal")
    fixtures = retained_fixtures(raw, "adopted", folder, baseline)
    return claim, raw / f"{raw.name}-final-manifest.json", (folder, fixtures, baseline, boot, verified)


def require_adopted_picker_grants(previous, observed, folder):
    left, _ = c.independent_fixture_children(folder)
    original, actual = set(previous), set(observed)
    extra = actual - original
    c.need(len(actual) == len(observed) and original <= actual and len(extra) == 1,
           "The failed picker did not preserve the exact four grants and leave only one new grant")
    uri, prefix, provider, mode, created = next(iter(extra))
    c.need((prefix, provider, mode) == (True, "com.android.externalstorage", 3) and type(created) is int and created > 0,
           "The failed picker left an unsupported grant")
    c.require_bound_recipe_grant_destination(uri, f"/sdcard/Documents/{folder}/{left}")


def retained_adopted_grant(storage, pair, old_claim, original_grants, failed_folder):
    raw = storage / ADOPTED_GRANT_RUN
    anchor = c.settings_run_anchors(raw, ADOPTED_GRANT_RELEASE)
    claim, inputs, shutdown = (json.loads(anchor(key)) for key in ("claim.json", "artifacts.json", "shutdown.json"))
    trace = anchor("commands.jsonl")
    scoped = [row for line in trace.splitlines() if (row := json.loads(line))["argv"][1:3] == ["-s", claim["serial"]]]
    c.need(claim["name"] == old_claim["name"] and claim["ownership_history"][-1]["generation"] == old_claim["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs == dict(priorRelease=ADOPTED_REFUSAL_RELEASE, installedSha256=pair, phases=[], installsPermitted=False) and
           all(not {"install", "instrument", "push", "mkdir", "rm", "force-stop"}.intersection(row["argv"][3:]) for row in scoped) and
           {row["stdout"] for row in scoped if row["argv"][3:] == ["shell", "settings", "get", "global", "boot_count"]} == {"15\n"},
           "The late grant observation is not the exact released read-only batch")
    grants = c.read_app_persisted_grants(lambda *args, **_: retained_output(trace, args), with_created=True)
    require_adopted_picker_grants(original_grants, grants, failed_folder)
    return claim, raw / f"{raw.name}-final-manifest.json", grants


def retained_readiness_timeout(storage, pair, old_claim):
    raw = storage / ADOPTED_TRANSPORT_RUN
    anchor = c.settings_run_anchors(raw, ADOPTED_TRANSPORT_RELEASE)
    manifest = raw / f"{raw.name}-final-manifest.json"
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    artifacts, closed = (json.loads(anchor(file)) for file in ("artifacts.json", "shutdown.json"))
    before_exit = [row for line in anchor("commands.jsonl").splitlines() if
                   Path((row := json.loads(line))["argv"][0]).name.lower() == "adb.exe"]
    exe = str(Path(snapshot["installation"]) / "adb.exe")
    scoped = before_exit[1:]
    c.need(artifacts == dict(priorRelease=ADOPTED_GRANT_RELEASE, installedSha256=pair, phases=[], installsPermitted=False) and
           snapshot["name"] == old_claim["name"] and snapshot["ownership_history"][-1]["generation"] == old_claim["generation"] and
           snapshot["serial"] is None and snapshot["reservedKiB"] == 4 * 1024 * 1024 and snapshot["generation"] == closed["generation"] and
           snapshot["runtime_processes"] == closed["originalProcesses"] and closed["ownedShutdownVerified"] is True and
           closed["usageReleased"] is False and closed["storageDeleted"] is False and before_exit[0]["argv"] == [exe, "version"] and
           len(scoped) == 4 and all(row["argv"][:3] == [exe, "-s", scoped[-1]["argv"][2]] for row in scoped) and
           [row["argv"][3:] for row in scoped] == [["get-state"], ["shell", "getprop", "sys.boot_completed"],
               ["shell", "pm", "path", "android"], ["shell", "getprop", "ro.build.version.sdk"]] and
           [row.get("exit") for row in scoped] == [0, 0, 0, None] and scoped[-1].get("timeout") == 15,
           "The retained release is not the exact read-only Android SDK readiness timeout")
    return snapshot, manifest


def verify_phase(run, adb, private, require_current, starting_grants, phase, boot, folder, fixtures, baseline):
    originals = f"/sdcard/Documents/{folder}"
    source_name, destination_name = c.independent_fixture_children(folder)
    scope = f"library-move-interlock-{folder}"
    (source_fixture, source_files), (destination_fixture, destination_files) = fixtures
    source = c.parse_move_fixture_marker(baseline["source_marker"])[2]
    dest = c.parse_move_fixture_marker(baseline["destination_marker"])[2]
    entries = private("ls", "-A", "-1", f"files/{scope}/library-selected-merge-v1/merge-stages").splitlines()
    c.need(len(entries) == 1 and re.fullmatch(c.UUID_TEXT, entries[0]), "Expected one exact isolated Move")
    operation = entries[0]
    late_grant_loss = phase == "late-grant"
    attempt = folder, source_files, destination_files, operation, baseline, source, late_grant_loss
    published, captured = observe_isolated(attempt, adb, private)
    c.need(c.default_settings_pointer_id(captured["origin"], 1), "The isolated origin is not the exact Default form")
    records = captured["records"]
    source_uri, destination_uri = [records[name].splitlines()[3] for name in ("source_grant", "destination_grant")]
    for uri, name in ((source_uri, source_name), (destination_uri, destination_name)):
        c.require_bound_recipe_grant_destination(uri, f"{originals}/{name}")
    # Pre-recovery activation is a native assertion; recompute the unique final pointer from the bound receipt.
    issuing = c.move_pointer(published["source_marker"], 2, records["source_grant"])
    pending = c.verify_pending_move_records(**records, source_marker=published["source_marker"],
        destination_marker=published["destination_marker"], child_marker=published["child_marker"], source_uri=source_uri,
        destination_uri=destination_uri, boot=boot, operation=operation, issuing_pointer=issuing,
        issuing_pointer_sha256=publication_digest(issuing))
    if late_grant_loss:
        c.need(captured["acknowledgment"] is None, "A refused Move may not acknowledge delivery")
        c.verify_move_recovery_records(pending, adopted_pointer=captured["active"],
                                       observed_completion_sha256=publication_digest(records["completion"]))
        ack = None
    else:
        ack = c.verify_move_acknowledgment(pending, captured["active"], records["completion"], captured["acknowledgment"])
    catalog = verify_closed_move_catalog(adb, run.path(f"{phase}-catalog.sqlite"), f"{originals}/{destination_name}",
        operation, published["payloads"], source_fixture / f"catalogs/{source}.sqlite",
        destination_fixture / f"catalogs/{dest}.sqlite")
    require_current()
    c.need(c.read_app_persisted_grants(adb, with_created=True) == starting_grants, "The exact grant inventory changed after interlock recovery")
    run.save(run.path(f"{phase}-verified.json"), dict(operation=operation, private=captured, publication=published, writerBoot=boot,
             acknowledgmentSha256=ack, destinationCatalogSha256=catalog), durable=True)
    return scope, attempt, (published, captured)


def exercise_phase(run, adb, private, require_current, starting_grants, starting_leaves, phase, boot, folder, fixtures):
    originals = f"/sdcard/Documents/{folder}"
    scope = f"library-move-interlock-{folder}"
    require_current()
    c.need(scope not in starting_leaves and c.read_app_persisted_grants(adb, with_created=True) == starting_grants,
           "Interlock test requires a new private scope and unchanged grants")
    parent = require_guest_documents(adb)
    c.stage_independent_fixture_pair(adb, originals, folder, fixtures,
        lambda: c.need(require_guest_documents(adb) == parent, "The guest Documents parent changed"))
    baseline = c.observe_move_folders(adb, folder, fixtures[0][1], fixtures[1][1])
    require_current()
    c.need(set(private("ls", "-A", "-1", "files").splitlines()) == starting_leaves and
           c.read_app_persisted_grants(adb, with_created=True) == starting_grants, "Staging changed the app scope or exact grants")
    run.save(run.path(f"{phase}-baseline.json"), dict(folder=folder, baseline=baseline, boot=boot), durable=True)
    c.spend_settings_retry(run.raw.parent, f"settings-move-interlock-{phase}-v1",
                           dict(generation=run.generation, phase=phase, boot=boot, folder=folder))
    step = "instrumentation-unconfirmed"
    try:
        output = adb(*phase_command(folder, phase), timeout=240, allowed=(0, 1))
        run.path(f"{phase}-instrumentation.txt").write_text(output, encoding="utf8")
        step = "instrumentation-returned"
        case = case_for(phase)
        c.need(c.read_results(output, (case,)) == ([case], []), f"The {phase} interlock did not pass; do not replay it")
        try:
            await_writer_exit(adb, None)
        except RuntimeError as failure:
            # A returned test is not positive process termination. Capture only the app/test start events for diagnosis.
            try:
                command = ("set -o pipefail; logcat -b events -d -t 150 -v brief -s am_proc_start:I | "
                           r"""grep -E ',app\.pristinepage\.debug(\.test)?(:[^, ]+)?,|$^' || [ "$?" = 1 ]""")
                run.path(f"{phase}-scoped-starts.txt").write_text(adb("shell", command, timeout=15), encoding="utf8")
            except Exception as observation:
                failure.add_note(f"Scoped process start events unavailable: {type(observation).__name__}")
            raise
        require_current()
        c.need(set(private("ls", "-A", "-1", "files").splitlines()) == starting_leaves | {scope} and
               c.read_app_persisted_grants(adb, with_created=True) == starting_grants,
               "The test changed ordinary private leaves or changed retained grants")
        return verify_phase(run, adb, private, require_current, starting_grants, phase, boot, folder, fixtures, baseline)
    except Exception as failure:
        run.save(run.path(f"{phase}-refusal.json"), dict(lastPhase=step, failureType=type(failure).__name__,
                 preservation="unverified", replayPermitted=False), durable=True)
        raise


def check_successor(receipt, digest, installed):
    c.need(re.fullmatch(r"[0-9a-f]{64}", digest) and 0 < receipt.stat().st_size <= 65536, "Invalid exact build receipt")
    content = receipt.read_bytes()
    current = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(c.sha256(content).hexdigest() == digest and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]),
           "Require the clean checked source and exact development receipt")
    pair = json.loads(content)["sha256"]
    require_build_receipt(content, current, pair)
    c.need(set(pair) == set(installed) and all(pair[name] != installed[name] for name in pair) and
           shutil.disk_usage(c.ROOT).free >= 13 * 1024**3, "The corrected interlock pair or disk is not eligible")
    files = {c.APP: c.ROOT / "app/build/outputs/apk/debug/app-debug.apk",
             c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}
    inspection = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full",
                                   name == c.TEST) for name, path in files.items()}
    c.require_independent_manifests(inspection.values())
    return pair, files, inspection


def install_successor(run, adb, require_current, previous, pair, retained, digest, grants):
    require_current()
    require_idle_installer(adb)
    c.spend_settings_retry(run.raw.parent, "settings-move-interlock-reviewed-install-v1",
                           dict(generation=run.generation, receiptSha256=digest))
    for name in (c.APP, c.TEST):
        require_current()
        c.need(run.installed_hash(name) == previous[name] and c.sha(retained[name]) == pair[name],
               "A package or retained APK changed before the exact qualified update")
        flags = c.install_flags(name, previous[name], pair[name], previous[c.TEST], previous[c.APP], require_installed=True)
        c.need(adb("install", *flags, "--no-streaming", retained[name], timeout=145).strip().splitlines()[-1:] == ["Success"],
               "The exact update could not be confirmed")
        c.need(run.installed_hash(name) == pair[name], "Installed successor bytes did not match")
    require_current()
    c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})" and
           c.read_app_persisted_grants(adb, with_created=True) == grants, "The successor changed instrumentation or retained grants")


def main():
    args = sys.argv[1:]
    build_receipt = None
    if len(args) == 3 and args[0] == "--verify-adopted-successor":
        build_receipt = Path(args[1]), args[2]
        args = ["--after-adopted-readiness-timeout"]
    c.need(__debug__ and args in ([], ["--after-issuing-process-refusal"], ["--reconcile-adopted-picker"],
           ["--after-adopted-grant-observation"], ["--after-adopted-readiness-timeout"]) and Path.cwd().resolve() == c.ROOT and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES), "Require the exact worktree and local ADB")
    storage = c.ROOT / "validation/raw/storage"
    claim, manifest, pair, grants, ordinary, earlier = prior_move(storage)
    build, ordinary_folder, operation, baseline, evidence = ordinary
    retained = None
    refused_adopted = None
    phases = PHASES
    prior_release = RELEASE
    if args:
        claim, manifest, retained = retained_issuing(storage, pair, claim)
        phases = ("adopted",)
        prior_release = ISSUING_RELEASE
    if args and args != ["--after-issuing-process-refusal"]:
        claim, manifest, refused_adopted = retained_adopted_refusal(storage, pair, claim)
        phases = ()
        prior_release = ADOPTED_REFUSAL_RELEASE
    if args in (["--after-adopted-grant-observation"], ["--after-adopted-readiness-timeout"]):
        claim, manifest, grants = retained_adopted_grant(storage, pair, claim, grants, refused_adopted[0])
        prior_release = ADOPTED_GRANT_RELEASE
    if args == ["--after-adopted-readiness-timeout"]:
        claim, manifest = retained_readiness_timeout(storage, pair, claim)
        prior_release = ADOPTED_TRANSPORT_RELEASE
    old_pair = pair
    checked = None
    if build_receipt is not None:
        checked = check_successor(*build_receipt, pair)
        phases = ("adopted-fresh", "late-grant")
    phase_spends = [storage / f"settings-retry-spent-settings-move-interlock-{phase}-v1.json" for phase in phases]
    if checked is not None:
        phase_spends.append(storage / "settings-retry-spent-settings-move-interlock-reviewed-install-v1.json")
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    if prior_release == ADOPTED_TRANSPORT_RELEASE:
        # This timed-out launch reached shutdown with a reserved RAM slot; the verified terminal allocator left none.
        snapshot = dict(snapshot, reservedKiB=0)
    label = "picker-adapter-settings-move-interlock-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)
        c.need(not any(path.exists() for path in phase_spends), "An interlock control is already spent; do not replay it")

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage Settings Move interlock", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    raw.mkdir()
    sealed = {}
    installed_input = dict(priorRelease=prior_release, installedSha256=old_pair, phases=list(phases), installsPermitted=checked is not None)
    if checked is not None:
        pair, files, inspection = checked
        for name, path in files.items():
            sealed[name] = raw / f"{name}.apk"
            with path.open("rb") as source, sealed[name].open("xb") as result:
                shutil.copyfileobj(source, result)
            c.need(c.sha(sealed[name]) == pair[name], "The retained interlock candidate changed")
        installed_input.update(successorSha256=pair, proof=inspection, receiptSha256=build_receipt[1])
    with (raw / f"{label}-artifacts.json").open("x", encoding="ascii") as inputs:
        json.dump(installed_input, inputs)
        inputs.flush()
        os.fsync(inputs.fileno())
    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == 28 and {name: run.installed_hash(name) for name in old_pair} == old_pair,
               "The exact installed app or test changed")

        def raw_adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        retry_available = True

        def rebind_read():
            nonlocal retry_available
            c.need(retry_available, "The bounded readback transport retry is already used")
            retry_available = False
            require_current()

        def adb(*args, **options):
            return retry_read_once(raw_adb, rebind_read, *args, **options)

        def private(*args):
            return adb("shell", "run-as", c.APP, *args)

        def boot():
            text = adb("shell", "settings", "get", "global", "boot_count").strip()
            c.need(re.fullmatch(r"[1-9][0-9]{0,9}", text) and int(text) <= 2**31 - 1, "Android boot identity is unavailable")
            return int(text)

        starting_boot = boot()

        def require_current():
            c.recheck_target(run, ns)
            c.need(boot() == starting_boot, "The Android boot changed in the interlock batch")
            c.require_selected_cold_process(adb, None)

        require_current()
        original_boot = 15 if prior_release in (ADOPTED_GRANT_RELEASE, ADOPTED_TRANSPORT_RELEASE) else 14 if refused_adopted is not None else 13 if retained else 12
        c.need(starting_boot > original_boot and adb("shell", "pm", "list", "instrumentation", c.APP).strip() ==
               f"instrumentation:{c.RUNNER} (target={c.APP})", "The interlock entry is not the exact released Android test")
        c.need(c.read_app_persisted_grants(adb, with_created=True) == grants, "The retained exact grant inventory changed")
        leaves = set(private("ls", "-A", "-1", "files").splitlines())
        expected = {f"library-move-interlock-{retained[0]}"} if retained is not None else set()
        c.need({x for x in leaves if x.startswith("library-move-interlock-")} == expected, "Unexpected private interlock scopes")

        def check_ordinary():
            retained = evidence["publication"]
            current = c.observe_move_folders(adb, ordinary_folder, build["sourceInventory"], build["destinationInventory"],
                                             operation=operation, baseline=baseline)
            source = c.parse_move_fixture_marker(current["source_marker"])[2]
            captured = c.observe_move_private(private, ordinary_folder, operation, source, current["payloads"], settings_move=True)
            c.need(frozen(current) == retained and frozen(captured) == evidence["private"] and
                   c.read_app_persisted_grants(adb, with_created=True) == grants, "The completed ordinary Move or its grants changed")

        first_build, first_folder, first_baseline, recipes, original_grants = earlier

        def check_earlier():
            c.need(frozen(c.observe_move_folders(adb, first_folder, first_build["sourceInventory"], first_build["destinationInventory"])) ==
                   first_baseline and preserve_spent_recipes(storage, adb, tuple(grant[:-1] for grant in grants), original_grants) == recipes,
                   "An earlier retained fixture or spent recipe changed")

        check_ordinary()
        check_earlier()
        cases = []
        if retained is not None:
            old_folder, old_fixtures, old_baseline, writer_boot = retained
            _, attempt, verified = verify_phase(run, adb, private, require_current, grants, "issuing", writer_boot,
                                                 old_folder, old_fixtures, old_baseline)
            cases.append((attempt, verified))
        if refused_adopted is not None:
            failed_folder, fixtures, preflight, failed_boot, pinned = refused_adopted

            def check_failed_adopted():
                c.need(cases and frozen(cases[0][1]) == [pinned["publication"], pinned["private"]] and
                       c.observe_move_folders(adb, failed_folder, fixtures[0][1], fixtures[1][1]) == preflight and
                       c.read_app_persisted_grants(adb, with_created=True) == grants,
                       "The failed adopted picker, issuing publication, or prior grants changed")

            check_failed_adopted()
            require_current()
            c.need({name: run.installed_hash(name) for name in old_pair} == old_pair, "The exact installed pair changed during readback")
            run.save(run.path("picker-reconciled.json"), dict(issuingVerified=True, failedAdoptedPickerBoot=failed_boot, readbackBoot=starting_boot,
                unchangedFailedFixture=True, adoptedInterlockVerified=False, appLaunched=False, installsPermitted=False,
                retainedGrantCount=len(grants), replayPermitted=False), durable=True)
            if checked is None:
                print("Verified the retained adopted picker fixture and issuing outcome without opening either package.", flush=True)
                return
            install_successor(run, adb, require_current, old_pair, pair, sealed, build_receipt[1], grants)
            c.need(set(private("ls", "-A", "-1", "files").splitlines()) == leaves, "APK updates changed the retained app's private inventory")
        for phase in phases:
            name = "PristinePage-tree-" + uuid4().hex[:12]
            fixtures = []
            for role, alternate in (("source", True), ("destination", False)):
                target = raw / f"{phase}-{role}"
                fixtures.append((target, c.make_fixture(target, with_scan=True, alternate_scan=alternate, library=str(uuid4()))))
            scope, attempt, verified = exercise_phase(run, adb, private, require_current, grants, leaves, phase, starting_boot, name, fixtures)
            leaves.add(scope)
            for earlier_attempt, earlier_verified in cases:
                c.need(observe_isolated(earlier_attempt, adb, private) == earlier_verified,
                       "The new control changed an earlier interlock's durable evidence")
            cases.append((attempt, verified))
            c.need(c.read_selected_history_record(private, "files/library-settings/active-library", 320) ==
                   evidence["private"]["active"], "A competing control changed the ordinary Settings pointer")
        check_ordinary()
        check_earlier()
        if refused_adopted is not None:
            check_failed_adopted()
        require_current()
        c.need(c.read_app_persisted_grants(adb, with_created=True) == grants and {name: run.installed_hash(name) for name in pair} == pair,
               "The retained grant inventory or exact package pair changed")
        run.save(run.path("outcomes.json"), dict(phases=["issuing", *phases] if retained else list(phases),
                 issuingBoot=retained[3] if retained else starting_boot,
                 adoptedBoot=starting_boot, earlierFixturesPreserved=True, providerCallCountProven=False,
                 processDeathExercised=False), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified both issuing and adopted Move interlocks without replaying either control.", flush=True)


if __name__ == "__main__":
    main()
