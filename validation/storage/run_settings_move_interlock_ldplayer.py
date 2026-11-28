"""Read back spent Move controls; optionally admit an independently reviewed successor on fresh fixtures."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from retain_test_apk import retain_apk
from run_recipe_process_diagnostic_ldplayer import READBACK_RELEASE, reconciled_grant_inventory
from run_selected_recipe_death_ldplayer import INSTALLER_PROBE, await_writer_exit, require_build_receipt, require_idle_installer
from run_settings_move_cold_handoff import (
    COLD_SPENDS, PICKER_ADMISSION, PICKER_CASE, PICKER_DIAGNOSTIC_ADMISSION, PICKER_DIRECT_FINISH_ADMISSION, PICKER_RUNNER_OWNED_ADMISSION,
    PICKER_SELF_DEATH_ADMISSION, RUNNER_OWNED_PICKER_CASE, qualify_picker_self_death,
    confirm_no_writer_files_cancellation, diagnose_no_writer_files_cancellation, exercise_cold_settings, normalize_picker_command_exit,
    picker_only_command, require_isolated_files_manifest, require_picker_activity_diagnosis, require_returned_picker_refusal,
)
from run_settings_move_ldplayer import (
    GUEST_PURPOSE, admit_early_open_failure, c, preserve_spent_recipes, publication_digest, require_guest_documents, require_local_transport,
    require_released_slot, verify_closed_move_catalog,
)
from run_settings_move_readback_ldplayer import MOVE_RUN, exact_output, retained_move, retry_read_once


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
SUCCESSOR_REVIEW = "settings-move-interlock-successor-review.json"
COLD_SUCCESSOR_REVIEW = "settings-move-cold-successor-review.json"
INSTALL_COLD_ADMISSION = "settings-move-cold-reviewed-install-v1"
SUCCESSOR_PHASES = ("adopted-fresh", "late-grant")
INSTALL_ADMISSION = "settings-move-interlock-reviewed-install-v1"
FRESH_ADOPTED_RUN = "picker-adapter-settings-move-interlock-86477c5ab64b"
FRESH_ADOPTED_RELEASE = "d193fcaf9808936187f1e7c702843ae548a6654453af7c642280fc0991e80f17"
LATE_GRANT_RUN = "picker-adapter-settings-move-interlock-93ec5c2382d2"
LATE_GRANT_RELEASE = "ae43c2ca1c415f507d196d8e0fbaab95175d8e9a879753eb763ef744d7c99b2e"
LATE_READBACK_RUN = "picker-adapter-settings-move-interlock-b5f542152ad6"
LATE_READBACK_RELEASE = "ae4080470e16e8f760bfa5b8fec7f834154663e07d079cb4b055d4ba9a47b711"
COLD_PICKER_RUN = "picker-adapter-settings-move-interlock-8006f0e46464"
COLD_PICKER_RELEASE = "51ae109ccda68c9c10b1a1318748dc377d276d76851a6d30d004349cd270371d"
PICKER_ACTIVITY_RUN = "picker-adapter-settings-move-interlock-67006442a6ef"
PICKER_ACTIVITY_RELEASE = "468e6d782c4b4a1f9dd7fc155ad5c2f78fb511939c05e25eca670ee9fb36478b"
DIRECT_FINISH_REVIEW = "settings-move-direct-finish-successor-review.json"
INSTALL_DIRECT_FINISH = "settings-move-direct-finish-reviewed-install-v1"
DIRECT_FINISH_INSTALLED_RUN = "picker-adapter-settings-move-interlock-2be4ed1d9ebb"
DIRECT_FINISH_INSTALLED_RELEASE = "5337180d5a833c6e76f7c29595f2fc1e262216a1fc66e29e6ef9ff50cc5f2aa5"
DIRECT_FINISH_REFUSED_RUN = "picker-adapter-settings-move-interlock-ded2420fe451"
DIRECT_FINISH_REFUSED_RELEASE = "482aa02c848f1265c6c14f93135b2f416cf0f60ff9cafd7ba45b362a9f52e1b3"
RUNNER_OWNED_REVIEW = "settings-move-runner-owned-successor-review.json"
INSTALL_RUNNER_OWNED = "settings-move-runner-owned-reviewed-install-v1"
RUNNER_OWNED_REFUSED_RUN = "picker-adapter-settings-move-interlock-c8d42978aeeb"
RUNNER_OWNED_REFUSED_RELEASE = "792f64d5f1469ec45d02b28388d5cef66d52e527cadeac9becba172307f1a4cd"
SELF_DEATH_REVIEW = "settings-move-picker-self-death-successor-review.json"
INSTALL_SELF_DEATH = "settings-move-picker-self-death-reviewed-install-v1"
SCOPED_START_EVENTS = (
    "set -o pipefail; logcat -b events -d -t 150 -v brief -s am_proc_start:I | "
    r"""grep -E ',app\.pristinepage\.debug(\.test)?(:[^, ]+)?,|$^' || [ "$?" = 1 ]"""
)


def frozen(value):
    """Compare native observations with the exact JSON representation retained by the previous run."""
    return json.loads(json.dumps(value))


def failed_picker_check(observe, folder, fixtures, baseline, issuing_proof, grants):
    """Bind the original refused picker inputs once, never the later phase's locals."""
    source, destination = (fixture[1] for fixture in fixtures)

    def verify(issuing, read_grants):
        c.need(frozen(issuing) == [issuing_proof["publication"], issuing_proof["private"]] and
               observe(folder, source, destination) == baseline and read_grants() == grants,
               "The failed adopted picker, issuing publication, or prior grants changed")

    return verify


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


def verify_returned_control(trace, prefix, phase, folder, native):
    error = "The retained control is not the exact passing return followed by process-presence refusal"
    launches = [index for index, row in enumerate(trace) if row["argv"][3:6] == ["shell", "am", "instrument"]]
    c.need(len(launches) == 1, error)
    launch = trace[launches[0]]
    case = case_for(phase)
    c.need(launch["argv"] == [*prefix, *phase_command(folder, phase)] and launch["exit"] == 0 and launch["stdout"] == native and
           "Process crashed." not in native and c.read_results(native, (case,)) == ([case], []), error)
    probes = trace[launches[0] + 1:]
    if probes and probes[-1]["argv"] == [*prefix, "shell", SCOPED_START_EVENTS]:
        probes = probes[:-1]
    probe_command, _ = c.selected_process_absence_command(None)
    c.need(0 < len(probes) <= 32 and all(row["argv"] == [*prefix, *probe_command] and
           ((row.get("exit") == 71 and row.get("stdout") == "selected-processes-refused:package-present\n") or
            (row is probes[-1] and row.get("exit") is None and 0.5 <= row.get("timeout", 0) <= 3))
           for row in probes) and probes[0].get("exit") == 71, error)


def retained_fresh_adopted(storage, release, digest, previous, installed, approved):
    raw = storage / release
    anchor = c.settings_run_anchors(raw, digest)
    manifest = raw / f"{raw.name}-final-manifest.json"
    phase = SUCCESSOR_PHASES[0]
    claim, inputs, staged, refusal, shutdown, picker = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", f"{phase}-baseline.json", f"{phase}-refusal.json", "shutdown.json", "picker-reconciled.json"))
    folder, baseline, boot = (staged[key] for key in ("folder", "baseline", "boot"))
    c.independent_fixture_children(folder)
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    bound = [row for row in trace if row["argv"][:3] == prefix]
    installs = [row for row in bound if row["argv"][3:4] == ["install"]]
    phase_spend = json.loads((storage / f"settings-retry-spent-settings-move-interlock-{phase}-v1.json").read_bytes())
    install_spend = json.loads((storage / f"settings-retry-spent-{INSTALL_ADMISSION}.json").read_bytes())
    c.need(claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs["priorRelease"] == ADOPTED_TRANSPORT_RELEASE and inputs["installedSha256"] == installed and
           inputs["successorSha256"] == approved["sha256"] and inputs["independentReview"] == approved and
           inputs["receiptSha256"] == approved["receiptSha256"] and inputs["phases"] == list(SUCCESSOR_PHASES) and
           inputs["installsPermitted"] is True and picker["unchangedFailedFixture"] is True and picker["readbackBoot"] == boot > 15 and
           phase_spend == dict(generation=claim["generation"], phase=phase, boot=boot, folder=folder) and
           install_spend == dict(generation=claim["generation"], receiptSha256=approved["receiptSha256"]) and
           refusal["lastPhase"] == "awaiting-returned-control-absence" and refusal["preservation"] == "unverified" and
           refusal["replayPermitted"] is False and
           [Path(row["argv"][-1]).name for row in installs] == [f"{name}.apk" for name in (c.APP, c.TEST)] and
           all(row.get("exit") == 0 and row["stdout"].strip().splitlines()[-1:] == ["Success"] for row in installs),
           "The retained adopted successor, scoped installation or allocator release changed")
    verify_returned_control(bound, prefix, phase, folder, anchor(f"{phase}-instrumentation.txt"))
    return claim, manifest, (folder, retained_fixtures(raw, phase, folder, baseline), baseline, boot)


def verify_late_grant_handoff(adopted, spend, refusal, generation, folder, adopted_boot, late_boot):
    c.need(late_boot > adopted_boot and
           adopted == dict(writerBoot=adopted_boot, readbackBoot=late_boot, appLaunched=False, processDeathExercised=False,
                           replayPermitted=False) and
           spend == dict(generation=generation, phase="late-grant", boot=late_boot, folder=folder) and
           refusal == dict(lastPhase="instrumentation-returned", failureType="RuntimeError", preservation="unverified", replayPermitted=False),
           "The retained late-grant case is not a spent return following the independently verified adopted control")


def retained_late_grant(storage, previous, approved, adopted_boot):
    raw = storage / LATE_GRANT_RUN
    anchor = c.settings_run_anchors(raw, LATE_GRANT_RELEASE)
    manifest = raw / f"{raw.name}-final-manifest.json"
    claim, inputs, staged, refusal, shutdown, adopted, verified_adopted = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "late-grant-baseline.json", "late-grant-refusal.json", "shutdown.json",
         "fresh-adopted-reconciled.json", "adopted-fresh-verified.json"))
    folder, baseline, boot = (staged[key] for key in ("folder", "baseline", "boot"))
    c.independent_fixture_children(folder)
    spend = json.loads((storage / "settings-retry-spent-settings-move-interlock-late-grant-v1.json").read_bytes())
    verify_late_grant_handoff(adopted, spend, refusal, claim["generation"], folder, adopted_boot, boot)
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    rows = [row for line in anchor("commands.jsonl").splitlines() if (row := json.loads(line))["argv"][:3] == prefix]
    c.need(claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs == dict(priorRelease=FRESH_ADOPTED_RELEASE, installedSha256=approved["sha256"], phases=["late-grant"],
                          installsPermitted=False, independentReview=approved, returningAdoptedReadback=True, processDeathExercised=False) and
           not any(row["argv"][3:4] == ["install"] for row in rows),
           "The late-grant readback must start from the same pair with no intervening install")
    verify_returned_control(rows, prefix, "late-grant", folder, anchor("late-grant-instrumentation.txt"))
    return claim, manifest, (folder, retained_fixtures(raw, "late-grant", folder, baseline), baseline, boot, verified_adopted)


def retained_late_readback(storage, previous, approved, grants, late_boot, skipped_folder):
    raw = storage / LATE_READBACK_RUN
    anchor = c.settings_run_anchors(raw, LATE_READBACK_RELEASE)
    manifest = raw / f"{raw.name}-final-manifest.json"
    claim, inputs, phase, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "late-grant-reconciled.json", "shutdown.json"))
    trace = anchor("commands.jsonl")
    rows = [row for line in trace.splitlines() if (row := json.loads(line))["argv"][1:3] == ["-s", claim["serial"]]]
    boot = phase["readbackBoot"]
    c.need(claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and boot > late_boot and phase ==
           dict(writerBoot=late_boot, readbackBoot=boot, appLaunched=False, processDeathExercised=False, replayPermitted=False) and
           inputs == dict(priorRelease=LATE_GRANT_RELEASE, installedSha256=approved["sha256"], phases=[], installsPermitted=False,
                          independentReview=approved, returningAdoptedReadback=True, processDeathExercised=False,
                          spentLateGrantReadback=True, fixtureWritesPermitted=False, appLaunchPermitted=False) and
           all(not {"install", "instrument", "push", "mkdir", "rm", "force-stop"}.intersection(row["argv"][3:]) for row in rows) and
           {row["stdout"] for row in rows if row["argv"][3:] == ["shell", "settings", "get", "global", "boot_count"]} == {f"{boot}\n"} and
           any(row["argv"][3:] == ["shell", "ls", "-A", "-1", f"/sdcard/Documents/{skipped_folder}"] for row in rows) and
           c.read_app_persisted_grants(lambda *args, **_: retained_output(trace, args), with_created=True) == grants,
           "The released readback does not match the exact unmodified scope and late-grant proof")
    proofs = {name: json.loads(anchor(f"{name}-verified.json")) for name in ("issuing", *SUCCESSOR_PHASES)}
    return claim, manifest, (boot, proofs)


def retained_cold_picker_refusal(storage, previous, preceding_pair, grants):
    raw = storage / COLD_PICKER_RUN
    anchor = c.settings_run_anchors(raw, COLD_PICKER_RELEASE)
    claim, inputs, outcome, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "outcomes.json", "shutdown.json"))
    trace = anchor("commands.jsonl")
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    rows = [dict(row, argv=row["argv"][3:]) for line in trace.splitlines()
            if (row := json.loads(line))["argv"][:3] == prefix]
    spend = json.loads((storage / f"settings-retry-spent-{PICKER_ADMISSION}.json").read_bytes())
    install = json.loads((storage / f"settings-retry-spent-{INSTALL_COLD_ADMISSION}.json").read_bytes())
    boot, folder = spend["boot"], spend["folder"]
    review = json.loads((storage / COLD_SUCCESSOR_REVIEW).read_bytes())
    pair = inputs["successorSha256"]
    c.need(type(boot) is int and boot == 20 and
           claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           spend == dict(generation=claim["generation"], boot=boot, folder=folder) and
           install == dict(generation=claim["generation"], receiptSha256=review["receiptSha256"]) and
           inputs["priorRelease"] == LATE_READBACK_RELEASE and inputs["installedSha256"] == preceding_pair and
           inputs["coldSettingsMove"] is True and inputs["independentReview"] == review and pair == review["sha256"] and
           outcome.get("earlierFixturesPreserved") is True and
           c.read_app_persisted_grants(lambda *args, **_: retained_output(trace, args), with_created=True) == grants,
           "The cancelled Files run does not bind the exact release, package pair and grants")
    require_isolated_files_manifest(inputs["proof"][c.TEST]["manifest"])
    require_returned_picker_refusal(rows, folder, anchor("fixture-provider-picker-instrumentation.txt"))
    fixture = raw / "component-control-fixture"
    push_root = f"/sdcard/Documents/{folder}/"
    pushes = {row["argv"][2].removeprefix(push_root): Path(row["argv"][1]) for row in rows
              if len(row["argv"]) == 3 and row["argv"][0] == "push" and row["argv"][2].startswith(push_root) and row.get("exit") == 0}
    c.need(len(pushes) == 4 and all(re.fullmatch(rf"catalogs/{c.UUID_TEXT}\.sqlite|generations/{c.UUID_TEXT}\.complete|objects/[a-f0-9]{{64}}", leaf)
                                   and path == fixture / leaf for leaf, path in pushes.items()),
           "The retained cancel-only fixture does not match its original staged paths")
    inventory = {leaf: c.sha(path) for leaf, path in pushes.items()}
    for leaf, digest in inventory.items():
        target = push_root + leaf
        c.need(any(row["argv"] == ["shell", "sha256sum", target] and row.get("exit") == 0 and
                   row["stdout"].split() == [digest, target] for row in rows), "The retained fixture bytes changed")
    return claim, raw / f"{raw.name}-final-manifest.json", pair, (boot, folder, inventory)


def retained_picker_activity_diagnosis(storage, previous, pair, retained):
    raw = storage / PICKER_ACTIVITY_RUN
    anchor = c.settings_run_anchors(raw, PICKER_ACTIVITY_RELEASE)
    claim, inputs, outcome, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "outcomes.json", "shutdown.json"))
    old_boot, folder, inventory = retained
    boot = old_boot + 1
    spend = json.loads((storage / f"settings-retry-spent-{PICKER_DIAGNOSTIC_ADMISSION}.json").read_bytes())
    c.need(boot == 21 and claim["name"] == previous["name"] and
           claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           spend == dict(generation=claim["generation"], boot=boot, folder=folder) and
           inputs["priorRelease"] == COLD_PICKER_RELEASE and inputs["installedSha256"] == pair and
           inputs["pickerProcessDiagnosticOnly"] is True and inputs["installsPermitted"] is False and
           inputs["fixtureWritesPermitted"] is False and outcome.get("earlierFixturesPreserved") is True,
           "The Files activity diagnosis is not bound to the retained guest and installed pair")
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    rows = [dict(row, argv=row["argv"][3:]) for line in anchor("commands.jsonl").splitlines()
            if (row := json.loads(line))["argv"][:3] == prefix]
    c.need(all(not {"install", "install-multiple", "uninstall", "push", "mkdir", "rm", "force-stop", "reboot"}.intersection(row["argv"])
               for row in rows), "The cancel-only diagnostic contained a guest mutation")

    def observed(name):
        sample = json.loads(anchor(f"picker-diagnostic-{name}.json"))
        c.need(sample.get("status") == "observed", "Missing positive Files process diagnosis")
        return sample["value"]

    def protected_processes(name):
        sample = observed(name)
        c.need(sample["writerPid"] is None and sample["writerPresent"] is False, "The diagnostic claimed a library writer")
        return sample["packageProcesses"]

    require_picker_activity_diagnosis(rows, folder, anchor("picker-diagnostic-instrumentation.txt"),
        protected_processes("immediate-processes"), protected_processes("terminal-processes"),
        observed("before-start-events"), observed("after-start-events"), observed("before-epoch"),
        observed("immediate-before-epoch"), observed("terminal-before-epoch"))
    return claim, raw / f"{raw.name}-final-manifest.json", (boot, folder, inventory)


def retained_direct_finish_install(storage, previous, preceding, grants, retained):
    raw = storage / DIRECT_FINISH_INSTALLED_RUN
    anchor = c.settings_run_anchors(raw, DIRECT_FINISH_INSTALLED_RELEASE)
    claim, inputs, outcome, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "outcomes.json", "shutdown.json"))
    review = json.loads((storage / DIRECT_FINISH_REVIEW).read_bytes())
    pair = inputs["successorSha256"]
    spend = json.loads((storage / f"settings-retry-spent-{INSTALL_DIRECT_FINISH}.json").read_bytes())
    c.need(claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs["priorRelease"] == PICKER_ACTIVITY_RELEASE and inputs["installedSha256"] == preceding and
           inputs["testPackageOnly"] is True and inputs["directActivityFinish"] is True and inputs["coldSettingsMove"] is True and
           spend == dict(generation=claim["generation"], receiptSha256=inputs["receiptSha256"]) and
           inputs["independentReview"] == review and review["sha256"] == pair and review["receiptSha256"] == inputs["receiptSha256"] and
           pair[c.APP] == preceding[c.APP] and pair[c.TEST] != preceding[c.TEST] and
           outcome["earlierFixturesPreserved"] is True and inputs["coldAdmissions"] == [PICKER_DIRECT_FINISH_ADMISSION, *COLD_SPENDS[1:]],
           "The reviewed test-only update is not bound to the exact stopped release")
    manifest = inputs["proof"][c.TEST]["manifest"]
    require_isolated_files_manifest(manifest)
    for package, digest in pair.items():
        c.need(c.sha(raw / f"{package}.apk") == digest, "The retained installed APK artifact changed")
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    trace = anchor("commands.jsonl")
    rows = [json.loads(line) for line in trace.splitlines()]
    scoped = [dict(row, argv=row["argv"][3:]) for row in rows if row["argv"][:3] == prefix]
    installations = [(i, r) for i, r in enumerate(scoped) if r["argv"][0] in ("install", "install-multiple", "uninstall")]
    c.need(len(installations) == 1 and installations[0][1]["argv"] ==
           ["install", "-r", "-t", "--no-streaming", str(raw / f"{c.TEST}.apk")] and
           installations[0][1].get("exit") == 0 and installations[0][1]["stdout"].strip().splitlines()[-1:] == ["Success"] and
           all(not {"instrument", "force-stop", "push", "mkdir", "rm", "reboot"}.intersection(r["argv"]) for r in scoped),
           "The prior run was not exactly one test-only installation with no witness launch")
    after = [dict(row, argv=prefix + row["argv"]) for row in scoped[installations[0][0] + 1:]]
    for package, digest in pair.items():
        raw_path = exact_output(after, ["shell", "pm", "path", package]).strip()
        path = raw_path.removeprefix("package:")
        c.need(re.fullmatch(rf"/data/app/{re.escape(package)}-[A-Za-z0-9_=-]+/base\.apk", path) and
               raw_path == f"package:{path}" and exact_output(after, ["shell", "sha256sum", path]).split() == [digest, path],
               "The exact installed APK path and bytes were not observed after replacement")
    boot = retained[0] + 1
    c.need(boot == 22 and exact_output(after, ["shell", "settings", "get", "global", "boot_count"]).strip() == str(boot) and
           c.read_app_persisted_grants(lambda *args, **_: retained_output(trace, args), with_created=True) == grants,
           "The test-only replacement was not positively observed after installation")
    serial_probe = [str(Path(claim["installation"]) / "ldconsole.exe"), "adb", "--index", str(claim["index"]), "--command", "get-serialno"]
    c.need(any(r["argv"] == serial_probe and r.get("exit") == 0 and not r.get("stdout", "").strip() for r in rows),
           "The live installer did not reach the exact blank serial identity refusal")
    return claim, raw / f"{raw.name}-final-manifest.json", pair, (boot, *retained[1:])


def retained_direct_finish_refusal(storage, previous, pair, grants, retained):
    raw = storage / DIRECT_FINISH_REFUSED_RUN
    anchor = c.settings_run_anchors(raw, DIRECT_FINISH_REFUSED_RELEASE)
    claim, inputs, outcome, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "outcomes.json", "shutdown.json"))
    folder = retained[1]
    boot = retained[0] + 1
    spend = json.loads((storage / f"settings-retry-spent-{PICKER_DIRECT_FINISH_ADMISSION}.json").read_bytes())
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    trace = anchor("commands.jsonl")
    scoped = [row for line in trace.splitlines() if (row := json.loads(line))["argv"][:3] == prefix]
    launch = [row for row in scoped if "instrument" in row["argv"]]
    result = anchor("fixture-provider-picker-instrumentation.txt")
    c.need(boot == 23 and claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs["priorRelease"] == DIRECT_FINISH_INSTALLED_RELEASE and inputs["installedSha256"] == pair and
           inputs["installedContinuation"] is True and inputs["installsPermitted"] is False and outcome["earlierFixturesPreserved"] is True and
           spend == dict(generation=claim["generation"], boot=boot, folder=folder) and
           len(launch) == 1 and launch[0]["argv"] == [*prefix, *picker_only_command(folder)] and launch[0].get("exit") == 0 and
           launch[0]["stdout"] == result and c.read_results(result, (PICKER_CASE,)) == ([], [PICKER_CASE]) and
           "expected:<DESTROYED> but was:<STARTED>" in result and "LibraryFolderFilesJourneyTest.finishColdWitnessActivity" in result and
           all(not {"install", "uninstall", "install-multiple", "force-stop", "push", "mkdir", "rm", "reboot"}.intersection(row["argv"][3:]) for row in scoped) and
           exact_output(scoped, ["shell", "settings", "get", "global", "boot_count"]).strip() == str(boot) and
           c.read_app_persisted_grants(lambda *args, **_: retained_output(trace, args), with_created=True) == grants,
           "The released run is not the exact spent direct-finish cancellation refusal")
    return claim, raw / f"{raw.name}-final-manifest.json", (boot, *retained[1:])


def require_runner_owned_refusal_trace(rows, folder, test_apk, transcript):
    """Prove an exact test-only install followed by the spent cancellation, never the Move writer."""
    probes = {
        tuple(INSTALLER_PROBE), ("shell", c.APP_PERSISTED_GRANTS_COMMAND), tuple(c.selected_process_absence_command(None)[0]),
        ("get-state",), ("shell", "settings", "get", "global", "boot_count"),
        ("shell", 'test -d /sdcard/Documents && test ! -L /sdcard/Documents && stat -c "%d:%i" /sdcard/Documents'),
        *(("shell", "getprop", name) for name in ("sys.boot_completed", "ro.build.version.sdk", "ro.product.cpu.abilist")),
        *(("shell", "pm", "path", name) for name in (c.APP, c.TEST, "android")),
        ("shell", "pm", "list", "instrumentation", c.APP),
    }

    def is_readback(argv):
        if tuple(argv) in probes:
            return True
        if argv[:1] == ["pull"]:
            return len(argv) == 3 and argv[1].startswith("/sdcard/Documents/")
        if argv[:3] == ["shell", "run-as", c.APP]:
            argv = ["shell", *argv[3:]]
        # Only simple file observations were recorded here, not arbitrary shell programs.
        return (len(argv) >= 3 and argv[0] == "shell" and argv[1] in ("cat", "head", "ls", "sha256sum", "stat", "test") and
                all(re.fullmatch(r"[A-Za-z0-9./_%:=+-]+", arg) and ".." not in arg.split("/") for arg in argv[2:]))

    changes = [row for row in rows if not is_readback(row["argv"])]
    c.need(len(changes) == 2 and changes[0]["argv"] == ["install", "-r", "-t", "--no-streaming", str(test_apk)] and
           changes[0].get("exit") == 0 and changes[0].get("stdout", "").splitlines()[-1:] == ["Success"] and
           changes[1]["argv"] == list(picker_only_command(folder, runner_owned=True)) and
           changes[1].get("exit") == 0 and changes[1].get("stdout") == transcript and
           c.read_results(transcript, (RUNNER_OWNED_PICKER_CASE,)) == ([], [RUNNER_OWNED_PICKER_CASE]) and
           "The exact runner-owned Activity did not report destruction" in transcript,
           "The released run is not the exact runner-owned cancellation refusal")
    return changes


def retained_runner_owned_refusal(storage, previous, pair, grants, retained):
    raw = storage / RUNNER_OWNED_REFUSED_RUN
    anchor = c.settings_run_anchors(raw, RUNNER_OWNED_REFUSED_RELEASE)
    claim, inputs, outcome, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "outcomes.json", "shutdown.json"))
    folder = retained[1]
    boot = retained[0] + 1
    read_spend = lambda purpose: json.loads((storage / f"settings-retry-spent-{purpose}.json").read_bytes())
    installed = inputs["successorSha256"]
    manifest = raw / f"{raw.name}-final-manifest.json"
    transcript = anchor("fixture-provider-picker-instrumentation.txt")
    trace = anchor("commands.jsonl")
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    serial_probe = [str(Path(claim["installation"]) / "ldconsole.exe"), "adb", "--index", str(claim["index"]), "--command", "get-serialno"]
    rows = [json.loads(line) for line in trace.splitlines()]
    scoped = [row for row in rows if row["argv"][:3] == prefix]
    c.need(all(row["argv"][:3] == prefix or row["argv"] == [prefix[0], "version"]
               for row in rows if Path(row["argv"][0]).name.lower() == "adb.exe") and
           all(row["argv"] == serial_probe
               for row in rows if Path(row["argv"][0]).name.lower() == "ldconsole.exe" and row["argv"][1:2] == ["adb"]),
           "The spent runner-owned cancellation used an unexpected Android transport")
    exact_app, exact_test = (raw / f"{name}.apk" for name in (c.APP, c.TEST))
    c.need(boot == 24 and claim["name"] == previous["name"] and claim["ownership_history"][-1]["generation"] == previous["generation"] and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           inputs["priorRelease"] == DIRECT_FINISH_REFUSED_RELEASE and inputs["installedSha256"] == pair and
           inputs["testPackageOnly"] is True and inputs["runnerOwnedActivity"] is True and inputs["installsPermitted"] is True and
           outcome["earlierFixturesPreserved"] is True and outcome["processDeathExercised"] is False and
           set(installed) == {c.APP, c.TEST} and installed[c.APP] == pair[c.APP] and installed[c.TEST] != pair[c.TEST] and
           c.sha(exact_app) == installed[c.APP] and c.sha(exact_test) == installed[c.TEST] and
           read_spend(INSTALL_RUNNER_OWNED) == dict(generation=claim["generation"], receiptSha256=inputs["receiptSha256"]) and
           read_spend(PICKER_RUNNER_OWNED_ADMISSION) == dict(generation=claim["generation"], boot=boot, folder=folder) and
           exact_output(scoped, ["shell", "settings", "get", "global", "boot_count"]).strip() == str(boot) and
           c.read_app_persisted_grants(lambda *args, **_: retained_output("\n".join(map(json.dumps, scoped)), args), with_created=True) == grants,
           "The released run is not the exact runner-owned cancellation refusal")
    commands = [dict(row, argv=row["argv"][3:]) for row in scoped]
    install, cancel = require_runner_owned_refusal_trace(commands, folder, exact_test, transcript)
    after_install = scoped[commands.index(install) + 1:commands.index(cancel)]
    for package, digest in installed.items():
        output = exact_output(after_install, ["shell", "pm", "path", package]).strip()
        path = output.removeprefix("package:")
        c.need(re.fullmatch(rf"/data/app/{re.escape(package)}-[A-Za-z0-9_=-]+/base\.apk", path) and
               output == f"package:{path}" and exact_output(after_install, ["shell", "sha256sum", path]).split() == [digest, path],
               "The exact package bytes were not verified before the spent cancellation")
    return claim, manifest, installed, (boot, *retained[1:])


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
              acknowledgmentSha256=ack, destinationCatalogSha256=catalog,
              providerMutationAssertions=phase in SUCCESSOR_PHASES, processDeathExercised=False), durable=True)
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
        if phase == SUCCESSOR_PHASES[0]:
            step = "awaiting-returned-control-absence"
        try:
            await_writer_exit(adb, None)
        except (RuntimeError, subprocess.TimeoutExpired) as failure:
            # A returned test is not positive process termination. Capture only the app/test start events for diagnosis.
            try:
                run.path(f"{phase}-scoped-starts.txt").write_text(adb("shell", SCOPED_START_EVENTS, timeout=15), encoding="utf8")
            except Exception as observation:
                failure.add_note(f"Scoped process start events unavailable: {type(observation).__name__}")
            raise
        step = "independent-readback"
        require_current()
        c.need(set(private("ls", "-A", "-1", "files").splitlines()) == starting_leaves | {scope} and
               c.read_app_persisted_grants(adb, with_created=True) == starting_grants,
               "The test changed ordinary private leaves or changed retained grants")
        return verify_phase(run, adb, private, require_current, starting_grants, phase, boot, folder, fixtures, baseline)
    except Exception as failure:
        run.save(run.path(f"{phase}-refusal.json"), dict(lastPhase=step, failureType=type(failure).__name__,
                 preservation="unverified", replayPermitted=False), durable=True)
        raise


def verify_reviewed_successor(content, checkout, review):
    error = "The candidate does not match the independently reviewed Move successor"
    c.need(set(review) == {"source", "harness", "receiptSha256", "sha256"} and
           all(re.fullmatch(r"[0-9a-f]{40}", review[key]) for key in ("source", "harness")) and
           checkout == review["harness"] and c.sha256(content).hexdigest() == review["receiptSha256"], error)
    pair = review["sha256"]
    c.need(set(pair) == {c.APP, c.TEST} and all(re.fullmatch(r"[0-9a-f]{64}", value) for value in pair.values()), error)
    require_build_receipt(content, review["source"], pair)
    return pair


def successor_package_files(installed, pair, *, retained_app=None):
    c.need(set(pair) == set(installed) == {c.APP, c.TEST} and pair[c.TEST] != installed[c.TEST] and
           (pair[c.APP] == installed[c.APP]) == (retained_app is not None),
           "The reviewed APK changes do not match this successor's install scope")
    return {c.APP: retained_app if retained_app is not None else c.ROOT / "app/build/outputs/apk/debug/app-debug.apk",
            c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}


def check_successor(receipt, digest, installed, review_path, *, retained_app=None):
    c.need(re.fullmatch(r"[0-9a-f]{64}", digest) and 0 < receipt.stat().st_size <= 65536, "Invalid exact build receipt")
    content = receipt.read_bytes()
    current = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(c.sha256(content).hexdigest() == digest and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]),
           "Require the clean checked source and exact development receipt")
    c.need(review_path.is_file() and 0 < review_path.stat().st_size <= 4096,
           "No independent Move successor review is sealed in the fixed local path")
    approved = json.loads(review_path.read_bytes())
    pair = verify_reviewed_successor(content, current, approved)
    c.need(subprocess.run(["git", "--no-optional-locks", "diff", "--quiet", approved["source"], current, "--", ".",
                         ":(exclude)docs", ":(exclude)validation"], check=False).returncode == 0,
           "The reviewed harness and Android source have different build inputs")
    c.need(shutil.disk_usage(c.ROOT).free >= 13 * 1024**3, "Insufficient space for the checked successor")
    files = successor_package_files(installed, pair, retained_app=retained_app)
    inspection = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full",
                                   name == c.TEST) for name, path in files.items()}
    c.require_independent_manifests(inspection.values())
    return pair, files, inspection, approved


def install_successor(run, adb, require_current, previous, pair, retained, digest, grants, *, admission=INSTALL_ADMISSION,
                       test_only=False, require_installer=None):
    require_current()
    if require_installer is None:
        require_idle_installer(adb)
    names = (c.TEST,) if test_only else (c.APP, c.TEST)
    c.need(set(previous) == set(pair) == {c.APP, c.TEST} and
           all((pair[name] != previous[name]) == (name in names) for name in pair) and
           all(run.installed_hash(name) == previous[name] for name in pair), "The exact replacement scope or installed pair changed")
    for name in names:
        require_current()
        c.need(run.installed_hash(name) == previous[name],
               "A package or retained APK changed before the exact qualified update")
        flags = c.install_flags(name, previous[name], pair[name], previous[c.TEST], previous[c.APP], require_installed=True)
        if require_installer is not None:
            require_installer(adb)
        # Rehash after the last external observation, before the one-shot spend or handoff of the immutable file.
        c.need(c.sha(retained[name]) == pair[name], "A package or retained APK changed before the exact qualified update")
        if name == names[0]:
            c.spend_settings_retry(run.raw.parent, admission,
                                   dict(generation=run.generation, receiptSha256=digest))
        c.need(adb("install", *flags, "--no-streaming", retained[name], timeout=145).strip().splitlines()[-1:] == ["Success"],
               "The exact update could not be confirmed")
        c.need(run.installed_hash(name) == pair[name], "Installed successor bytes did not match")
    require_current()
    c.need(all(run.installed_hash(name) == pair[name] for name in pair) and
           adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})" and
           c.read_app_persisted_grants(adb, with_created=True) == grants, "The successor changed instrumentation or retained grants")


def verify_retained_cancel_fixture(adb, retained):
    folder, inventory = retained
    c.independent_fixture_children(folder)
    c.verify_unchanged_settings_destination(adb, f"/sdcard/Documents/{folder}", inventory)


def capture_retained_cancel_fixture(adb, retained):
    folder, inventory = retained
    verify_retained_cancel_fixture(adb, retained)
    parent = require_guest_documents(adb)
    root = f"/sdcard/Documents/{folder}"
    directories = [adb("shell", "stat", "-c", "%F:%d:%i", path).strip()
                   for path in (root, *(f"{root}/{name}" for name in ("catalogs", "generations", "objects")))]
    c.need(all(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", identity) for identity in directories) and
           len(set(directories)) == len(directories) and f"directory:{parent}" not in directories,
           "The retained cancellation directories cannot be identified independently")
    guest = lambda *args: adb("shell", *args)
    files = {leaf: c.read_stable_move_leaf(guest, f"{root}/{leaf}", 2 * 1024 * 1024, text=False)[1] for leaf in inventory}
    c.need(all(files[leaf]["sha256"] == expected for leaf, expected in inventory.items()) and
           len({tuple(proof["node"][:2]) for proof in files.values()}) == len(files),
           "The retained cancellation originals or catalog differ from their expected bytes and nodes")
    verify_retained_cancel_fixture(adb, retained)
    c.need(require_guest_documents(adb) == parent, "The cancellation Documents parent changed")
    return dict(parent=parent, directories=directories, files=files)


def require_picker_self_death_capacity(volumes, *, artifact_bytes=0):
    c.need(min(shutil.disk_usage(path).free for path in volumes) >= 13 * 1024**3 + artifact_bytes,
           "The isolated Files diagnostic does not have enough capacity")


def run_picker_self_death_after_preflight(run, adb, private, require_current, require_boot, boot, grants, retained,
                                         verify_retained, leaves, previous, pair, sealed, digest):
    require_current()
    initial = capture_retained_cancel_fixture(adb, retained)
    run.save(run.path("picker-self-death-fixture-before.json"), initial, durable=True)
    install_successor(run, adb, require_current, previous, pair, sealed, digest, grants,
                      admission=INSTALL_SELF_DEATH, test_only=True)
    c.need(set(private("ls", "-A", "-1", "files").splitlines()) == leaves, "The approved updates changed the active store")

    def preserve():
        verify_retained()
        current = capture_retained_cancel_fixture(adb, retained)
        c.need(current == initial and set(private("ls", "-A", "-1", "files").splitlines()) == leaves,
               "The exact cancellation fixture changed, or the private file inventory differs")
        c.need({name: run.installed_hash(name) for name in pair} == pair, "The diagnostic package pair changed")
        require_boot()

    qualify_picker_self_death(run, adb, require_boot, boot, grants, retained, preserve)
    run.save(run.path("picker-self-death-fixture-verified.json"), initial, durable=True)


def qualify_cold_settings_after_install(run, adb, private, require_current, require_boot, boot, grants, verify_retained,
                                       ordinary, catalog, *, retained, runner_owned):
    # The writer and Settings recovery must use the same test host whose real Files cancellation just qualified.
    confirm_no_writer_files_cancellation(run, adb, require_current, boot, grants, verify_retained,
                                         retained=retained, require_boot=require_boot, runner_owned=runner_owned)
    return exercise_cold_settings(run, adb, private, require_boot, boot, grants, ordinary, catalog, runner_owned=runner_owned)


def main():
    args = sys.argv[1:]
    build_receipt = None
    continuation = None
    run_late = False
    picker_diagnostic = args == ["--diagnose-cold-files-cancel-process"]
    self_death = len(args) == 3 and args[0] == "--qualify-files-cancel-self-death"
    installed_direct_finish = args == ["--continue-cold-settings-move-after-test-install"]
    runner_owned = len(args) == 3 and args[0] == "--qualify-cold-settings-move-runner-owned"
    direct_finish = self_death or runner_owned or installed_direct_finish or len(args) == 3 and args[0] == "--qualify-cold-settings-move-after-picker-diagnosis"
    cold_settings = not self_death and (direct_finish or len(args) == 3 and args[0] == "--qualify-cold-settings-move")
    cold_receipt = (Path(args[1]), args[2]) if (cold_settings or self_death) and not installed_direct_finish else None
    continued_late_readback = cold_settings or self_death or picker_diagnostic or args == ["--finish-late-grant-preservation-readback"]
    late_readback_only = continued_late_readback or args == ["--readback-spent-late-grant"]
    if late_readback_only:
        continuation = FRESH_ADOPTED_RUN, FRESH_ADOPTED_RELEASE
        args = ["--after-adopted-readiness-timeout"]
    if len(args) == 3 and args[0] == "--verify-adopted-successor":
        build_receipt = Path(args[1]), args[2]
        args = ["--after-adopted-readiness-timeout"]
    elif len(args) in (3, 4) and args[0] == "--readback-fresh-adopted":
        c.need(re.fullmatch(r"picker-adapter-settings-move-interlock-[0-9a-f]{12}", args[1]) and
               re.fullmatch(r"[0-9a-f]{64}", args[2]) and args[3:] in ([], ["--then-unspent-late-grant"]),
               "The adopted readback requires its exact stopped release and optional distinct late-grant admission")
        continuation = args[1], args[2]
        run_late = bool(args[3:])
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
    fresh_adopted = None
    spent_late_grant = None
    prior_reads = None
    cold_checked = None
    retained_picker = None
    if build_receipt is not None:
        checked = check_successor(*build_receipt, pair, storage / SUCCESSOR_REVIEW)
        phases = SUCCESSOR_PHASES
    if continuation is not None:
        review_path = storage / SUCCESSOR_REVIEW
        c.need(review_path.is_file() and 0 < review_path.stat().st_size <= 4096, "The independently reviewed successor is not sealed")
        approved = json.loads(review_path.read_bytes())
        current = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
        # No-install continuations use only the reviewed installed pair. Independent Android edits cannot change it;
        # the exact host runner and allocator still have to be committed.
        status_scope = ["--", "validation"] if picker_diagnostic or installed_direct_finish else []
        c.need(not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain", *status_scope]) and
               (cold_settings or self_death or picker_diagnostic or current == approved["harness"] or (late_readback_only and subprocess.run(
                   ["git", "--no-optional-locks", "diff", "--quiet", approved["harness"], current, "--", ".",
                    ":(exclude)docs", ":(exclude)validation"], check=False).returncode == 0)),
               "Require clean reviewed sources before a readback or a separately reviewed successor")
        claim, manifest, fresh_adopted = retained_fresh_adopted(storage, *continuation, claim, old_pair, approved)
        pair = old_pair = approved["sha256"]
        prior_release = continuation[1]
        phases = (SUCCESSOR_PHASES[1],) if run_late else ()
        if late_readback_only:
            claim, manifest, spent_late_grant = retained_late_grant(storage, claim, approved, fresh_adopted[3])
            prior_release = LATE_GRANT_RELEASE
        if continued_late_readback:
            claim, manifest, prior_reads = retained_late_readback(storage, claim, approved, grants, spent_late_grant[3], refused_adopted[0])
            prior_release = LATE_READBACK_RELEASE
    if picker_diagnostic or direct_finish:
        claim, manifest, pair, retained_picker = retained_cold_picker_refusal(storage, claim, old_pair, grants)
        old_pair = pair
        prior_release = COLD_PICKER_RELEASE
    if direct_finish:
        claim, manifest, retained_picker = retained_picker_activity_diagnosis(storage, claim, old_pair, retained_picker)
        prior_release = PICKER_ACTIVITY_RELEASE
    if installed_direct_finish or runner_owned or self_death:
        claim, manifest, pair, retained_picker = retained_direct_finish_install(storage, claim, old_pair, grants, retained_picker)
        old_pair = pair
        prior_release = DIRECT_FINISH_INSTALLED_RELEASE
    if runner_owned or self_death:
        claim, manifest, retained_picker = retained_direct_finish_refusal(storage, claim, old_pair, grants, retained_picker)
        prior_release = DIRECT_FINISH_REFUSED_RELEASE
    if self_death:
        claim, manifest, old_pair, retained_picker = retained_runner_owned_refusal(storage, claim, old_pair, grants, retained_picker)
        pair = old_pair
        prior_release = RUNNER_OWNED_REFUSED_RELEASE
    cold_picker_admission = PICKER_RUNNER_OWNED_ADMISSION if runner_owned else PICKER_DIRECT_FINISH_ADMISSION if direct_finish else PICKER_ADMISSION
    cold_install_admission = INSTALL_RUNNER_OWNED if runner_owned else INSTALL_DIRECT_FINISH if direct_finish else INSTALL_COLD_ADMISSION
    if cold_receipt is not None:
        review = SELF_DEATH_REVIEW if self_death else RUNNER_OWNED_REVIEW if runner_owned else DIRECT_FINISH_REVIEW if direct_finish else COLD_SUCCESSOR_REVIEW
        cold_checked = check_successor(*cold_receipt, old_pair, storage / review,
            retained_app=storage / COLD_PICKER_RUN / f"{c.APP}.apk" if direct_finish else None)
        require_isolated_files_manifest(cold_checked[2][c.TEST]["manifest"])
    phase_spends = [storage / f"settings-retry-spent-settings-move-interlock-{phase}-v1.json" for phase in phases]
    if checked is not None:
        phase_spends.append(storage / f"settings-retry-spent-{INSTALL_ADMISSION}.json")
    if fresh_adopted is not None and not run_late and not late_readback_only:
        phase_spends.append(storage / f"settings-retry-spent-settings-move-interlock-{SUCCESSOR_PHASES[1]}-v1.json")
    if cold_settings:
        cold_initial = (cold_picker_admission, *COLD_SPENDS[1:])
        phase_spends.extend(storage / f"settings-retry-spent-{spend}.json" for spend in
                            (cold_initial if installed_direct_finish else (*cold_initial, cold_install_admission)))
    if picker_diagnostic:
        phase_spends.extend(storage / f"settings-retry-spent-{spend}.json" for spend in (*COLD_SPENDS[1:], PICKER_DIAGNOSTIC_ADMISSION))
    if self_death:
        phase_spends.extend(storage / f"settings-retry-spent-{spend}.json" for spend in
                           (INSTALL_SELF_DEATH, PICKER_SELF_DEATH_ADMISSION, *COLD_SPENDS[1:]))
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    if prior_release == ADOPTED_TRANSPORT_RELEASE:
        # This timed-out launch reached shutdown with a reserved RAM slot; the verified terminal allocator left none.
        snapshot = dict(snapshot, reservedKiB=0)
    label = "picker-adapter-settings-move-interlock-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])
    volumes = c.ROOT, ns["CONSOLE"].parent / "vms"

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)
        c.need(not any(path.exists() for path in phase_spends), "An interlock control is already spent; do not replay it")
        if self_death:
            require_picker_self_death_capacity(volumes)

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage Settings Move interlock", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    if self_death:
        require_released_slot(ns["COORD"])
        c.need(not any(path.exists() for path in phase_spends), "The isolated Files diagnostic is already spent")
        require_picker_self_death_capacity(volumes, artifact_bytes=sum(path.stat().st_size for path in cold_checked[1].values()))
    raw.mkdir()
    sealed = {}
    installed_input = dict(priorRelease=prior_release, installedSha256=old_pair, phases=list(phases),
                           installsPermitted=checked is not None or cold_checked is not None)
    if continuation is not None:
        installed_input.update(independentReview=approved, returningAdoptedReadback=True, processDeathExercised=False)
    if late_readback_only:
        installed_input.update(spentLateGrantReadback=True, fixtureWritesPermitted=cold_settings, appLaunchPermitted=cold_settings)
    if cold_settings:
        installed_input.update(coldSettingsMove=True, coldAdmissions=[cold_picker_admission, *COLD_SPENDS[1:]],
                               directActivityFinish=direct_finish, testPackageOnly=direct_finish,
                               installedContinuation=installed_direct_finish, runnerOwnedActivity=runner_owned, reviewedInputs=approved["sha256"])
    if picker_diagnostic:
        installed_input.update(pickerProcessDiagnosticOnly=True, appLaunchPermitted=True)
    if self_death:
        installed_input.update(pickerSelfDeathOnly=True, appLaunchPermitted=True, testPackageOnly=True,
                               writerPermitted=False, recoveryPermitted=False)
    if (candidate := checked or cold_checked) is not None:
        pair, files, inspection, candidate_review = candidate
        for name, path in files.items():
            sealed[name] = raw / f"{name}.apk"
            retain_apk(path, sealed[name], pair[name])
        installed_input.update(successorSha256=pair, proof=inspection, receiptSha256=(build_receipt or cold_receipt)[1],
                               independentReview=candidate_review)
    with (raw / f"{label}-artifacts.json").open("x", encoding="ascii") as inputs:
        json.dump(installed_input, inputs)
        inputs.flush()
        os.fsync(inputs.fileno())
    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns, retry_empty_serial=installed_direct_finish or runner_owned or self_death)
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

        def require_boot():
            c.recheck_target(run, ns, retry_empty_serial=installed_direct_finish or runner_owned or self_death)
            c.need(boot() == starting_boot, "The Android boot changed in the interlock batch")

        def require_current():
            require_boot()
            c.require_selected_cold_process(adb, None)

        require_current()
        original_boot = (retained_picker[0] if retained_picker else prior_reads[0] if prior_reads else spent_late_grant[3] if spent_late_grant else fresh_adopted[3] if fresh_adopted else
                         15 if prior_release in (ADOPTED_GRANT_RELEASE, ADOPTED_TRANSPORT_RELEASE)
                         else 14 if refused_adopted is not None else 13 if retained else 12)
        c.need(starting_boot > original_boot and adb("shell", "pm", "list", "instrumentation", c.APP).strip() ==
               f"instrumentation:{c.RUNNER} (target={c.APP})", "The interlock entry is not the exact released Android test")
        c.need(c.read_app_persisted_grants(adb, with_created=True) == grants, "The retained exact grant inventory changed")
        leaves = set(private("ls", "-A", "-1", "files").splitlines())
        expected = {f"library-move-interlock-{retained[0]}"} if retained is not None else set()
        if fresh_adopted is not None:
            expected.add(f"library-move-interlock-{fresh_adopted[0]}")
        if spent_late_grant is not None:
            expected.add(f"library-move-interlock-{spent_late_grant[0]}")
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

        def check_earlier(current_grants=grants):
            c.need(frozen(c.observe_move_folders(adb, first_folder, first_build["sourceInventory"], first_build["destinationInventory"])) ==
                   first_baseline and preserve_spent_recipes(storage, adb, tuple(grant[:-1] for grant in current_grants), original_grants) == recipes,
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
            verify_failed_picker = failed_picker_check(lambda *args: c.observe_move_folders(adb, *args),
                                                       failed_folder, fixtures, preflight, pinned, grants)

            def check_failed_adopted():
                verify_failed_picker(cases[0][1], lambda: c.read_app_persisted_grants(adb, with_created=True))

            check_failed_adopted()
            require_current()
            c.need({name: run.installed_hash(name) for name in old_pair} == old_pair, "The exact installed pair changed during readback")
            run.save(run.path("picker-reconciled.json"), dict(issuingVerified=True, failedAdoptedPickerBoot=failed_boot, readbackBoot=starting_boot,
                unchangedFailedFixture=True, adoptedInterlockVerified=False, appLaunched=False, installsPermitted=False,
                retainedGrantCount=len(grants), replayPermitted=False), durable=True)
            if checked is None and fresh_adopted is None:
                print("Verified the retained adopted picker fixture and issuing outcome without opening either package.", flush=True)
                return
            if checked is not None:
                install_successor(run, adb, require_current, old_pair, pair, sealed, build_receipt[1], grants)
                c.need(set(private("ls", "-A", "-1", "files").splitlines()) == leaves, "APK updates changed the retained app's private inventory")
        completed = ["issuing"] if retained else []
        if fresh_adopted is not None:
            folder, fixtures, preflight, writer_boot = fresh_adopted
            phase = SUCCESSOR_PHASES[0]
            _, attempt, verified = verify_phase(run, adb, private, require_current, grants, phase, writer_boot, folder, fixtures, preflight)
            if spent_late_grant is not None:
                pinned = spent_late_grant[4]
                c.need(frozen(verified) == [pinned["publication"], pinned["private"]], "The earlier adopted readback changed")
            cases.append((attempt, verified))
            completed.append(phase)
            run.save(run.path("fresh-adopted-reconciled.json"), dict(writerBoot=writer_boot, readbackBoot=starting_boot,
                appLaunched=False, processDeathExercised=False, replayPermitted=False), durable=True)
        if spent_late_grant is not None:
            folder, fixtures, preflight, writer_boot, _ = spent_late_grant
            _, attempt, verified = verify_phase(run, adb, private, require_current, grants, "late-grant", writer_boot, folder, fixtures, preflight)
            cases.append((attempt, verified))
            completed.append("late-grant")
            run.save(run.path("late-grant-reconciled.json"), dict(writerBoot=writer_boot, readbackBoot=starting_boot,
                appLaunched=False, processDeathExercised=False, replayPermitted=False), durable=True)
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
            completed.append(phase)
            c.need(c.read_selected_history_record(private, "files/library-settings/active-library", 320) ==
                   evidence["private"]["active"], "A competing control changed the ordinary Settings pointer")
        check_ordinary()
        check_earlier()
        if refused_adopted is not None:
            check_failed_adopted()
        if prior_reads is not None:
            proofs = prior_reads[1]
            c.need(len(cases) == len(proofs) and all(frozen(result) == [proofs[name]["publication"], proofs[name]["private"]]
                   for name, (_, result) in zip(("issuing", *SUCCESSOR_PHASES), cases, strict=True)),
                   "The final preservation readback changed an already verified Move")
        require_current()
        retained_pair = old_pair if cold_settings or self_death else pair
        c.need(c.read_app_persisted_grants(adb, with_created=True) == grants and
               {name: run.installed_hash(name) for name in retained_pair} == retained_pair,
               "The retained grant inventory or exact package pair changed")
        run.save(run.path("outcomes.json"), dict(phases=completed,
                 issuingBoot=retained[3] if retained else starting_boot,
                 adoptedBoot=fresh_adopted[3] if fresh_adopted is not None else starting_boot,
                 earlierFixturesPreserved=True, providerCallCountProvenFor=[phase for phase in completed if phase in SUCCESSOR_PHASES],
                 processDeathExercised=False), durable=True)
        if cold_settings or picker_diagnostic or self_death:
            # Recheck the earlier data both before the isolated picker and after it, before the actual write spend.
            def verify_retained():
                require_boot()
                check_ordinary()
                check_earlier()
                check_failed_adopted()
                c.need(all(observe_isolated(attempt, adb, private) == result for attempt, result in cases),
                       "The no-writer Files isolation changed a prior interlock outcome")

        if picker_diagnostic:
            def observe_adb(*args, **options):
                return normalize_picker_command_exit(run.command, [ns["ADB"], "-s", run.serial, *args], **options)

            diagnose_no_writer_files_cancellation(run, adb, observe_adb, require_current, require_boot, starting_boot, grants,
                retained_picker[1:], verify_retained)
            c.need({name: run.installed_hash(name) for name in pair} == pair, "The diagnostic package pair changed")
        if self_death:
            run_picker_self_death_after_preflight(run, adb, private, require_current, require_boot, starting_boot,
                                                 grants, retained_picker[1:], verify_retained, leaves, old_pair, pair, sealed, cold_receipt[1])
        elif cold_settings:
            if direct_finish:
                verify_retained_cancel_fixture(adb, retained_picker[1:])
                require_current()
            if cold_receipt is not None:
                install_successor(run, adb, require_current, old_pair, pair, sealed, cold_receipt[1], grants,
                                   admission=cold_install_admission, test_only=direct_finish)
            c.need(set(private("ls", "-A", "-1", "files").splitlines()) == leaves, "The approved updates changed the active store")
            catalog = storage / PRIOR / f"{PRIOR}-settings-move-catalog.sqlite"
            result = qualify_cold_settings_after_install(run, adb, private, require_current, require_boot, starting_boot, grants,
                verify_retained, ordinary, catalog, retained=retained_picker[1:] if direct_finish else None, runner_owned=runner_owned)
            run.save(run.path("cold-settings-verified-before-postflight.json"), result, durable=True)
            require_current()
            c.need(c.read_app_persisted_grants(adb, with_created=True) == result["grants"] and
                   {name: run.installed_hash(name) for name in pair} == pair and
                   all(observe_isolated(attempt, adb, private) == proof for attempt, proof in cases),
                   "The cold Settings postflight changed existing artifacts or grants")
            check_earlier(result["grants"])
            verify_failed_picker(cases[0][1], lambda: tuple(grant for grant in result["grants"] if grant in grants))
            if runner_owned:
                verify_retained_cancel_fixture(adb, retained_picker[1:])
            run.save(run.path("cold-settings-outcome.json"), dict(result, isolatedFixtureProviderAbsent=True), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print(f"Verified these Move controls without replay: {', '.join(completed)}.", flush=True)
    if cold_settings:
        print("Verified real same-boot Settings Move recovery on the fixture-isolated test APK.", flush=True)
    if picker_diagnostic:
        print("Recorded cancel-only Files process observations without a writer, recovery, install, or fixture mutation.", flush=True)
    if self_death:
        print("Verified isolated Files cancellation and same-boot app process absence; neither Move admission was used.", flush=True)


if __name__ == "__main__":
    main()
