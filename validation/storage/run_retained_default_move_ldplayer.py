"""Admit one corrected ordinary Settings Move on the exact released synthetic Default store."""
from collections import defaultdict, deque
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from uuid import uuid4

from default_populated_move_readback import (RETAINED_CASE, RETAINED_CLOSE_CASE, retained_default_move_command,
                                             retained_default_picker_close_command)
from make_library_folder_picker_fixture import GENERATION
from run_default_settings_import_ldplayer import write_inputs
from run_default_settings_import_readback import require_unrelated_installer_or_idle
from run_isolated_default_move_recovery_ldplayer import destination_snapshot, observe_destination, record_failed_destination
from run_ordinary_default_move_ldplayer import (CASE, GUEST, HEX, ISOLATED_ORIGINAL, PROVISION, PURPOSE, WRITE, c, observe_success, retained_pair)
from run_selected_recipe_death_ldplayer import (await_writer_exit_with_evidence, require_build_receipt, require_guest_documents,
                                                INSTALLER_PROBE, require_local_transport, require_released_slot)
from run_isolated_selected_import_recovery_ldplayer import last_event, package_starts, require_instrumentation_start
from run_settings_move_cold_handoff import require_isolated_files_manifest
from run_settings_move_interlock_ldplayer import install_successor
from run_settings_move_ldplayer import require_clean_working_scratch


PRIOR_REVIEW = "ordinary-default-populated-move-retained-review.json"
PRIOR_LAUNCH = "ordinary-default-populated-move-retained-claim-v1"
PRIOR_UNSPENT = tuple(f"ordinary-default-populated-move-retained-{step}-v1" for step in ("install", "picker-close", "confirm"))
ORIGIN_REVIEW = "ordinary-default-populated-move-retained-origin-review.json"
ORIGIN_LAUNCH = "ordinary-default-populated-move-retained-claim-v2"
STAGED_INSTALLER_REVIEW = "ordinary-default-populated-move-retained-installer-review.json"
STAGED_INSTALLER_LAUNCH = "ordinary-default-populated-move-retained-claim-v3"
REVIEW = "ordinary-default-populated-move-retained-idle-install-review.json"
LAUNCH = "ordinary-default-populated-move-retained-claim-v4"
INSTALL = "ordinary-default-populated-move-retained-install-v2"
PICKER = "ordinary-default-populated-move-retained-picker-close-v2"
CONFIRM = "ordinary-default-populated-move-retained-confirm-v2"
ABSENT_JOURNALS = {"library-empty-move-v1", "library-default-populated-move-v1", "library-selected-merge-v1"}


def require_retained_release(claim, stopped, manifest, snapshot):
    c.need(snapshot.get("owner") == claim["owner"], "The sealed shutdown snapshot has a different owner")
    c.verify_bound_recipe_release(claim, stopped, manifest, snapshot)


def require_preinstall_refusal_trace(trace, claim, folder, phase):
    """Recognize only the actual read-only boundary before the missing-origin refusal."""
    c.independent_fixture_children(folder)
    adb = Path(claim["installation"]) / "adb.exe"
    target = [str(adb), "-s", claim["serial"]]
    # ADB's host-only version check is permitted. All other ADB calls must target this guest and match the observed sequence.
    calls = [row for row in trace if row["argv"][:3] == target]
    console = str(Path(claim["installation"]) / "ldconsole.exe")
    index = str(claim["index"])
    launch, quit = ([console, action, "--index", index] for action in ("launch", "quit"))
    serial = [console, "adb", "--index", index, "--command", "get-serialno"]
    allowed_host = {(str(adb), "version"), (console, "list2"),
                    (console, "adb", "--index", index, "--command", "get-serialno"),
                    (console, "launch", "--index", index), (console, "quit", "--index", index),
                    (console, "isrunning", "--index", index),
                    ("pwsh", "-NoProfile", "-Command", "(Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory")}
    host_prefix = [["get-state"], ["shell", "getprop", "sys.boot_completed"], ["shell", "pm", "path", "android"],
                   ["shell", "getprop", "ro.build.version.sdk"], ["shell", "getprop", "ro.product.cpu.abilist"]]
    private = ["shell", "run-as", c.APP]
    stat = [*private, "stat", "-c", "%F:%d:%i:%s:%Y:%Z"]

    def leaf(path):
        return [stat + [path], private + ["head", "-c", "321", path], private + ["sha256sum", path], stat + [path]]

    boot = ["shell", "settings", "get", "global", "boot_count"]
    absence = list(c.selected_process_absence_command(None)[0])
    origin = "files/library-settings/default-origin"
    expected = [boot, boot, absence,
                ["shell", 'events=$(logcat -b events -d -t 1500 -v epoch -s am_proc_start:I) || exit 72; printf "%s\\n" "$events" | tail -n 1'],
                *leaf("files/library-settings/active-library"),
                *leaf(f"files/library-default-populated-move-witness-{folder}"), stat + [origin]]
    scoped = [row["argv"][3:] for row in calls]
    c.need(all(row["argv"][:3] == target or tuple(row["argv"]) in allowed_host for row in trace) and scoped == host_prefix + expected and
           all(row["exit"] == 0 for row in calls[:-1]), "Unexpected command in the retained pre-install refusal")
    argv = [row["argv"] for row in trace]
    c.need(argv.count(launch) == argv.count(quit) == 1, "Expected one recorded retained launch and shutdown")
    start, end = argv.index(launch), argv.index(quit)
    first, last = argv.index(calls[0]["argv"]), argv.index(calls[-1]["argv"])
    c.need(start < first <= last < end and trace[start]["exit"] == trace[end]["exit"] == 0 and
           any(row["argv"] == serial and row["stdout"].strip() == claim["serial"] and row["exit"] == 0
               for row in trace[start + 1:first]) and
           [row["stdout"].strip() for row in calls[:len(host_prefix)]] ==
           ["device", "1", "package:/system/framework/framework-res.apk", "28", ",".join(claim["supported_abis"])],
           "The retained launch did not positively identify the guest and its Android readiness")
    observations = calls[len(host_prefix):]
    old = observations[0]["stdout"].strip()
    failed = observations[-1]
    c.need(re.fullmatch(r"[1-9][0-9]{0,9}", old) and int(phase["newBoot"]) < int(old) < 2**31 and
           observations[1]["stdout"].strip() == old and observations[2]["stdout"] == "selected-processes-absent:package\n" and
           re.fullmatch(r"\s*[0-9]+\.[0-9]+\s+.*\bI am_proc_start:[^\r\n]+\n", observations[3]["stdout"]) and
           failed["exit"] == 1 and failed["stdout"] == "" and
           failed["stderr"] == f"stat: '{origin}': No such file or directory\n",
           "The retained launch did not stop at the known missing-origin preflight")
    # Run the live leaf verifier against the exact recorded responses, including extent, transport digest and both stat calls.
    captured = iter(observations[4:-1])

    def private_read(*args):
        row = next(captured)
        c.need(row["argv"] == target + private + list(args), "Unexpected recorded pointer read")
        return row["stdout"]

    pointer, bound = c.read_stable_move_leaf(private_read, "files/library-settings/active-library", 320)
    prior, _ = c.read_stable_move_leaf(private_read, f"files/library-default-populated-move-witness-{folder}", 320)
    c.need(pointer == prior and c.default_settings_pointer_id(pointer, 1) and
           bound == dict(phase["pointerIdentity"], node=tuple(phase["pointerIdentity"]["node"])),
           "The refused preflight did not observe the exact preserved initial Default pointer")
    return int(old)


def require_origin_successor(prior, review):
    keys = ("guest", "failedRun", "failedInputsSha256", "failedSnapshotSha256", "failedTranscriptSha256",
            "readbackRun", "readbackManifestSha256")
    old, successor = prior["sha256"], review["sha256"]
    c.need(all(review[k] == prior[k] for k in keys) and set(old) == set(successor) == {c.APP, c.TEST} and
           old[c.APP] == successor[c.APP] and old[c.TEST] != successor[c.TEST],
           "The corrected admission changed the qualified app or earlier receipts, or did not replace the test APK")


def admit_preinstall_refusal(storage, review, preceding_claim, phase, folder):
    name = review["preflightRefusalRun"]
    c.need(re.fullmatch(r"picker-adapter-retained-default-move-[a-f0-9]{12}", name), "Unexpected retained preflight receipt")
    raw = storage / name
    manifest = raw / f"{name}-final-manifest.json"
    anchor = c.settings_run_anchors(raw, review["preflightRefusalManifestSha256"])
    proof = json.loads(manifest.read_bytes())
    claim, shutdown, inputs = (json.loads(anchor(f"{key}.json")) for key in ("claim", "shutdown", "artifacts"))
    snapshot = proof["recordSnapshot"]
    prior_seal = storage / PRIOR_REVIEW
    launch = json.loads((storage / f"settings-retry-spent-{PRIOR_LAUNCH}.json").read_bytes())
    c.need(launch == dict(generation=claim["generation"], predecessor=preceding_claim["generation"], review=c.sha(prior_seal)) and
           json.loads(prior_seal.read_bytes()) == inputs["review"] and
           inputs["review"]["guest"] == claim["name"] == preceding_claim["name"] == review["guest"] and
           all(claim[k] == preceding_claim[k] for k in ("installation", "index", "created", "worktree", "purpose", "api")) and
           claim["ownership_history"][-1]["generation"] == preceding_claim["generation"] and
           all(not (storage / f"settings-retry-spent-{key}.json").exists() for key in PRIOR_UNSPENT),
           "The exact intervening read-only claim and its unspent write gates could not be established")
    require_origin_successor(inputs["review"], review)
    processes = shutdown["after"]
    c.need(proof["generation"] == shutdown["generation"] == claim["generation"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           shutdown["originalProcesses"] == claim["runtime_processes"] and len(processes) == 2 and
           [[p["pid"], p["start"]] for p in processes] == claim["runtime_processes"] and
           all(p["running"] is False and p["wait"] == 0 and p["exit"] == 0 for p in processes),
           "The intervening preflight release does not prove both owned processes exited")
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    boot = require_preinstall_refusal_trace(trace, claim, folder, phase)
    return claim, manifest, snapshot, boot


def require_next_instrumentation_start(before, after):
    prefix_size = len(before)
    c.need(after[:prefix_size] == before, "The exact diagnostic process-start prefix was lost or changed")
    return require_instrumentation_start(after[prefix_size:])


def await_idle_move_installer(adb, session, current, *, pause=time.sleep, checks=20):
    """Read-only progress check within the current claim. An observed unrelated active session does not admit an install."""
    for turn in range(checks):
        current()
        observed = require_unrelated_installer_or_idle(adb, play_session=session, allow_progress=True, observe_commit=True)
        if observed == "idle":
            return
        if turn + 1 < checks:
            pause(3)
    raise RuntimeError("The exact unrelated installer did not close during the scoped wait; no install admitted")


def admit_installer_refusal(storage, review, preceding, phase, prior_folder, old_snapshot, inventory, previous, *, committing=False):
    kind, prior_review, prior_launch, expected = (
        ("committingInstallerRefusal", STAGED_INSTALLER_REVIEW, STAGED_INSTALLER_LAUNCH, "committing") if committing else
        ("installerRefusal", ORIGIN_REVIEW, ORIGIN_LAUNCH, "staged"))
    name = review[f"{kind}Run"]
    c.need(re.fullmatch(r"picker-adapter-retained-default-move-[a-f0-9]{12}", name), "Unexpected installer refusal receipt")
    raw = storage / name
    manifest = raw / f"{name}-final-manifest.json"
    anchor = c.settings_run_anchors(raw, review[f"{kind}ManifestSha256"])
    proof = json.loads(manifest.read_bytes())
    inputs, claim, shutdown = (json.loads(anchor(f"{key}.json")) for key in ("artifacts", "claim", "shutdown"))
    earlier, earlier_manifest, _, earlier_boot = preceding
    original = storage / prior_review
    spend = json.loads((storage / f"settings-retry-spent-{prior_launch}.json").read_bytes())
    prev_review = inputs["review"]
    c.need(json.loads(original.read_bytes()) == prev_review and
           set(prev_review) <= set(review) and all(review[key] == prev_review[key] for key in prev_review if key != "harness") and
           spend == dict(generation=claim["generation"], predecessor=earlier["generation"], review=c.sha(original)) and
           Path(claim["runtime_evidence"]) == earlier_manifest.resolve() and
           claim["ownership_history"] == earlier["ownership_history"] + [
               dict(generation=earlier["generation"], stopped=claim["stopped"], shutdown_processes=earlier["runtime_processes"])] and
           all(claim[key] == earlier[key] for key in ("name", "installation", "index", "created", "worktree", "purpose", "api")) and
           all(not (storage / f"settings-retry-spent-{key}.json").exists() for key in (INSTALL, PICKER, CONFIRM)),
           "The installer-blocked launch is not the exact unspent write continuation")
    c.need(proof["generation"] == shutdown["generation"] == claim["generation"] and
           shutdown["originalProcesses"] == claim["runtime_processes"] and len(shutdown["after"]) == 2 and
           [[p["pid"], p["start"]] for p in shutdown["after"]] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           all(p["running"] is False and p["wait"] == 0 and p["exit"] == 0 for p in shutdown["after"]),
           "The installer-blocked claim has not verified both process exits")
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    target = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    scoped = [row for row in trace if row["argv"][:3] == target]
    last_ready = max(i for i, row in enumerate(scoped) if row["argv"][3:] == ["shell", "getprop", "sys.boot_completed"] and
                     row["exit"] == 0 and row["stdout"].strip() == "1")
    c.need(scoped[-1]["argv"][3:] == INSTALLER_PROBE and all(row["exit"] == 0 for row in scoped[last_ready:]) and
           all(not {"add", "install", "instrument", "push", "mkdir", "force-stop"}.intersection(row["argv"]) for row in trace),
           "An installer refusal did not end before guest writes")
    boot_reads = [row["stdout"].strip() for row in scoped if row["argv"][-4:] == ["settings", "get", "global", "boot_count"]]
    c.need(len(boot_reads) >= 2 and len(set(boot_reads)) == 1 and re.fullmatch(r"[1-9][0-9]{0,9}", boot_reads[0]) and
           earlier_boot < int(boot_reads[0]) < 2**31, "The installer-blocked guest boot is not established")

    # Replay the retained source and protected destination observations through the same bounded readers, without ADB.
    args = [row["argv"][3:] for row in scoped]
    first = args.index(["shell", "run-as", c.APP, "stat", "-c", "%F:%d:%i", "files/library-settings"])
    reads = defaultdict(deque)
    for row in scoped[first:]:
        reads[tuple(row["argv"][3:])].append(row["stdout"])

    def read(*argv, **_options):
        queue = reads[argv]
        c.need(queue, "The retained comparison is missing an exact read")
        return queue.popleft()

    require_retained_baseline(lambda *argv: read("shell", "run-as", c.APP, *argv), read, prior_folder, phase)
    c.need(observe_destination(read, prior_folder, inventory) == old_snapshot, "The installer-blocked boot did not preserve the spent folder")
    for pkg, digest in previous.items():
        paths = {row["stdout"].strip().removeprefix("package:") for row in scoped if row["argv"][3:] == ["shell", "pm", "path", pkg]}
        c.need(len(paths) == 1 and all(any(row["argv"][3:] == ["shell", "sha256sum", path] and
                   row["stdout"].split() == [digest, path] for row in scoped) for path in paths),
               "The previously installed APKs were not matched before the installer refusal")
    result = scoped[-1]["stdout"]
    observed = require_unrelated_installer_or_idle(lambda *_: result, play_session=tuple(review["playUpdate"]),
                                                   allow_progress=True, observe_commit=committing)
    c.need(observed == expected, "The retained refusal is not the distinct observed Play installer state")
    return claim, manifest, proof["recordSnapshot"], int(boot_reads[0])


def require_retained_baseline(private, adb, folder, phase):
    settings = "files/library-settings"
    settings_node = private("stat", "-c", "%F:%d:%i", settings)
    c.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*\n", settings_node),
           "The retained Default settings directory is not a real directory")
    old_path = f"files/library-default-populated-move-witness-{folder}"
    pointer, proof = c.read_stable_move_leaf(private, f"{settings}/active-library", 320)
    prior, _ = c.read_stable_move_leaf(private, old_path, 320)
    # Initial Default has only its active pointer. The cutover creates the origin; a failed lookup is not proof of absence.
    c.require_initial_settings_pointer(pointer, private("ls", "-A", "-1", settings).splitlines())
    c.need(pointer == prior and private("stat", "-c", "%F:%d:%i", settings) == settings_node and
           proof == dict(phase["pointerIdentity"], node=tuple(phase["pointerIdentity"]["node"])),
           "The unchanged one-activation Default pointer is not independently established")
    names = private("ls", "-A", "-1", "files").splitlines()
    c.need(len(names) <= 32 and not ABSENT_JOURNALS.intersection(names) and "library-default-import-native-seed-spent" in names and
           c.read_app_persisted_grants(adb, with_created=True) == (), "Default source is not grant-free with an empty Move journal")
    sources = private("ls", "-A", "-1", "files/store/sources").splitlines()
    c.need(len(sources) == 1 and re.fullmatch(c.UUID_TEXT, sources[0]), "Expected exactly one retained seeded source")
    path = f"files/store/sources/{sources[0]}/original.bin"
    _, original = c.read_stable_move_leaf(private, path, 81, text=False)
    c.need(original == dict(phase["original"], node=tuple(phase["original"]["node"])) and
           (original["sha256"], int(original["node"][2])) == ISOLATED_ORIGINAL, "The retained Default original changed")
    return path, original


def record_terminal_failure(run, private, adb, quiescent, preserve, source, phase, old_folder, folder, inventory, before):
    # Record known observations even when the attempt cannot be classified. No failure label authorizes replay.
    result = dict(replayPermitted=False, reconciled=False)
    try:
        record_failed_destination(run, adb, quiescent, folder, inventory, before)
        result["destination"] = json.loads(run.path("isolated-move-terminal-failure.json").read_bytes())["state"]
        result["pointer"], result["pointerProof"] = c.read_stable_move_leaf(private, "files/library-settings/active-library", 320)
        result["grants"] = c.read_app_persisted_grants(adb, with_created=True)
        result["privateFiles"] = private("ls", "-A", "-1", "files").splitlines()
        c.need(len(result["privateFiles"]) <= 32, "Unexpected private terminal inventory")
        result["original"] = c.read_stable_move_leaf(private, source[0], 81, text=False)[1]
        preserve()
        result["spentDestinationPreserved"] = True
        unchanged = result["destination"] == "unchanged" and result["original"] == source[1] and not result["grants"] and \
            not ABSENT_JOURNALS.intersection(result["privateFiles"])
        try:
            require_clean_working_scratch(private)
            result["workingScratchVerified"] = True
        except (RuntimeError, subprocess.TimeoutExpired):
            result["workingScratchVerified"] = False
        exact = unchanged and result["workingScratchVerified"] and require_retained_baseline(private, adb, old_folder, phase) == source
        quiescent()
        result["reconciled"] = exact
        return exact
    finally:
        run.save(run.path("ordinary-move-terminal-failure.json"), result, durable=True)


def staged_review(storage, seal):
    review = json.loads(seal.read_bytes())
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    guest, source, pair = (review[k] for k in ("guest", "source", "sha256"))
    c.need(head == review["harness"] and re.fullmatch(GUEST, guest) and re.fullmatch(r"[0-9a-f]{40}", source) and
           set(pair) == {c.APP, c.TEST} and all(re.fullmatch(HEX, p) for p in pair.values()) and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]) and
           subprocess.run(["git", "diff", "--quiet", source, head, "--", *c.INPUTS], check=False).returncode == 0,
           "The reviewed exact harness and APK source no longer match")
    old_name, readback_name, apk_name = (review[k] for k in ("failedRun", "readbackRun", "apkRun"))
    for name, prefix in ((old_name, "ordinary-default-move"), (readback_name, "default-move-no-launch-readback"), (apk_name, "apk-qualification")):
        c.need(re.fullmatch(rf"picker-adapter-{prefix}-[a-z0-9]{{8,12}}", name), "Unexpected retained receipt location")
    old = storage / old_name
    old_inputs = old / f"{old_name}-artifacts.json"
    old_snapshot = old / f"{old_name}-ordinary-move-before.json"
    original = old / f"{old_name}-ordinary-move-instrumentation.txt"
    c.need(all(c.sha(p) == review[key] for p, key in
          ((old_inputs, "failedInputsSha256"), (old_snapshot, "failedSnapshotSha256"), (original, "failedTranscriptSha256"))) and
          c.read_results(original.read_text(encoding="utf-8"), (CASE,)) == ([], [CASE]), "The exact spent native refusal is not preserved")
    inputs = json.loads(old_inputs.read_bytes())
    before = destination_snapshot(json.loads(old_snapshot.read_bytes()))
    prior_folder = inputs["folder"]
    manifest = storage / readback_name / f"{readback_name}-final-manifest.json"
    anchor = c.settings_run_anchors(manifest.parent, review["readbackManifestSha256"])
    observations = {k: json.loads(anchor(f"{k}.json")) for k in ("artifacts", "claim", "shutdown", "phase")}
    no_launch, claim, shutdown, phase = (observations[k] for k in ("artifacts", "claim", "shutdown", "phase"))
    previous = inputs["review"]["sha256"]
    spends = [json.loads((storage / f"settings-retry-spent-{key}.json").read_bytes()) for key in (PROVISION, WRITE)]
    c.need(all(row["guest"] == guest and row["generation"] == no_launch["previous"] for row in spends) and
           spends[1]["folder"] == prior_folder and spends[1]["boot"] == phase["oldBoot"] and
           no_launch["original"] == old_name and no_launch["sha256"] == previous and no_launch["readbackOnly"] is True and
           guest == claim["name"] and shutdown["generation"] == claim["generation"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
           shutdown["originalProcesses"] == claim["runtime_processes"] and
           phase["packagesLaunched"] is False and phase["replayPermitted"] is False and phase["originalPointerMatches"] is True and
           phase["private"] == {"exists": False, "attempts": {}} and phase["grants"] == [] and
           re.fullmatch(r"[1-9][0-9]{0,9}", phase["newBoot"]) and int(phase["newBoot"]) > int(phase["oldBoot"]),
           "The exact retained no-launch proof does not authenticate the original spent guest")
    c.need(all(c.sha(path) == checksum for path, checksum in retained_pair(storage, inputs["review"]).values()),
           "A transitive predecessor APK needed by the retained guest is missing or changed")
    origin = admit_preinstall_refusal(storage, review, claim, phase, prior_folder)
    blocked = admit_installer_refusal(
        storage, review, origin, phase, prior_folder, before, inputs["inventory"], previous)
    latest_claim, latest_manifest, release_snapshot, latest_boot = admit_installer_refusal(
        storage, review, blocked, phase, prior_folder, before, inputs["inventory"], previous, committing=True)
    catalog = storage / apk_name
    receipt = catalog / "build-receipt.json"
    c.need(c.sha(receipt) == review["buildReceiptSha256"], "The successor build receipt changed")
    require_build_receipt(receipt.read_bytes(), source, pair)
    binaries = {name: catalog / f"{name}.apk" for name in pair}
    inspection = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
                  for name, path in binaries.items()}
    c.require_independent_manifests(inspection.values())
    require_isolated_files_manifest(inspection[c.TEST]["manifest"])
    return review, previous, binaries, inspection, inputs, before, latest_claim, phase, latest_manifest, release_snapshot, latest_boot


def main(args):
    c.need(__debug__ and not args and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES)
           and shutil.which("sqlite3"), "Require the exact local reviewed Settings Move continuation")
    storage = c.ROOT / "validation/raw/storage"
    seal = storage / REVIEW
    c.need(0 < seal.stat().st_size <= 8192, "No retained Settings Move review")
    seal_digest = c.sha(seal)
    review, previous, binaries, inspection, prior, old_snapshot, claim, phase, manifest, release_snapshot, previous_boot = staged_review(storage, seal)
    floor = 13 * 1024**3
    pair = review["sha256"]
    label = "picker-adapter-retained-default-move-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, review["guest"], raw, "pristinepage-retained-default-move-" + os.environ["OPENCODE_SESSION_ID"])

    def resources():
        c.need(c.sha(seal) == seal_digest and not any((storage / f"settings-retry-spent-{a}.json").exists()
               for a in (*PRIOR_UNSPENT, LAUNCH, INSTALL, PICKER, CONFIRM)) and all(shutil.disk_usage(p).free >= floor for p in (c.ROOT, ns["CONSOLE"].parent / "vms")),
               "A retained continuation admission is spent, changed, or lacks workspace headroom")

    def admit(record):
        c.need(c.sha(manifest) == review["committingInstallerRefusalManifestSha256"], "The exact installer refusal manifest changed")
        require_retained_release(claim, record, manifest, release_snapshot)
        require_local_transport(record)

    def before_claim(generation):
        resources()
        c.spend_settings_retry(storage, LAUNCH, dict(generation=generation, predecessor=claim["generation"], review=seal_digest))

    require_released_slot(ns["COORD"])
    resources()
    raw.mkdir()
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    old_folder = prior["folder"]
    command = retained_default_move_command(folder, GENERATION, old_folder)
    layout = raw / "synthetic-predecessor"
    inventory = c.make_fixture(layout, with_scan=True, library=str(uuid4()))
    write_inputs(raw, label, dict(review=review, sdkProof=inspection, folder=folder, inventory=inventory))
    Run = c.run_type(ns, purpose=PURPOSE, operation="PristinePage distinct retained Default Settings Move",
                     admit_released=admit, before_claim=before_claim)
    run = Run(label, None, 0)
    uncertain = None
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        target = ns["ADB"], "-s", run.serial
        adb = lambda *argv, **kw: run.command([*target, *argv], **kw)
        private = lambda *argv: adb("shell", "run-as", c.APP, *argv)
        boot = adb("shell", "settings", "get", "global", "boot_count").strip()

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28 and re.fullmatch(r"[1-9][0-9]{0,9}", boot) and
                   previous_boot < int(boot) < 2**31 and adb("shell", "settings", "get", "global", "boot_count").strip() == boot,
                   "The retained claim is not on the positively verified new API 28 boot")

        def preserve():
            c.need(observe_destination(adb, old_folder, prior["inventory"]) == old_snapshot,
                   "The spent destination does not match its anchored retained snapshot")

        current()
        c.require_selected_cold_process(adb, None)
        anchor = last_event(adb)
        source = require_retained_baseline(private, adb, old_folder, phase)
        preserve()
        uncertain = "install"
        try:
            session = tuple(review["playUpdate"])
            await_idle_move_installer(adb, session, current)

            def installer(probe):
                observed = require_unrelated_installer_or_idle(probe, play_session=session, allow_progress=True, observe_commit=True)
                c.need(observed == "idle", "The installer is no longer idle; no further install admitted")

            install_successor(run, adb, current, previous, pair, binaries, seal_digest, (), admission=INSTALL,
                              require_installer=installer)
            installer(adb)
        except BaseException:
            if not (storage / f"settings-retry-spent-{INSTALL}.json").exists():
                uncertain = None
            raise
        uncertain = None
        parent = f"/sdcard/Documents/{folder}"
        documents = require_guest_documents(adb)
        left, _ = c.independent_fixture_children(folder)
        adb("shell", "mkdir", parent)
        c.stage_synthetic_files(adb, layout, f"{parent}/{left}", inventory)
        before = observe_destination(adb, folder, inventory)
        run.save(run.path("ordinary-move-before.json"), before, durable=True)
        def exact_before():
            preserve()
            require_clean_working_scratch(private)
            c.need(require_retained_baseline(private, adb, old_folder, phase) == source and
                   observe_destination(adb, folder, inventory) == before and require_guest_documents(adb) == documents,
                   "The retained source or new Files destination changed")

        def run_observed(args, case, prefix, prior_starts):
            output = adb(*args, timeout=260, allowed=(0, 1))
            run.path(f"{prefix}-instrumentation.txt").write_text(output, encoding="utf8")
            result = c.read_results(output, (case,))
            current()
            starts = package_starts(adb, anchor)
            pid = str(require_next_instrumentation_start(prior_starts, starts))
            await_writer_exit_with_evidence(run, adb, pid, current, f"{prefix}-process-refusal.json")
            current()
            c.need(package_starts(adb, anchor) == starts, "A package restarted before native readback")
            run.save(run.path(f"{prefix}-package-starts.json"), dict(starts=starts, writerPid=pid, boot=boot), durable=True)
            return result, starts

        def before_spend(admission, expected_starts):
            c.require_selected_cold_process(adb, None)
            current()
            c.need(package_starts(adb, anchor) == expected_starts, "Unexpected package history before exact native admission")
            c.spend_settings_retry(storage, admission, dict(guest=review["guest"], generation=run.generation, folder=folder, boot=boot))

        exact_before()
        before_spend(PICKER, [])
        uncertain = "picker-closure"
        picker, picker_starts = run_observed(retained_default_picker_close_command(folder), RETAINED_CLOSE_CASE, "ordinary-move-picker-close", [])
        exact_before()
        c.require_selected_cold_process(adb, None)
        c.need(package_starts(adb, anchor) == picker_starts, "A package restarted after the no-writer Files diagnostic")
        uncertain = None
        c.need(picker == ([RETAINED_CLOSE_CASE], []), "The no-writer Files lifecycle did not qualify; do not dispatch Move")
        # Keep the pre-install event anchor: a start that ends between the two phases must remain observable.
        before_spend(CONFIRM, picker_starts)
        uncertain = "confirmation"
        result, starts = run_observed(command, RETAINED_CASE, "ordinary-move", picker_starts)

        def quiescent():
            current()
            c.require_selected_cold_process(adb, None)
            c.need(package_starts(adb, anchor) == starts, "A package restarted during native readback")

        if result == ([], [RETAINED_CASE]):
            if record_terminal_failure(run, private, adb, quiescent, preserve, source, phase, old_folder, folder, inventory, before):
                uncertain = None
            raise RuntimeError("The distinct retained Settings Move failed; do not replay")
        c.need(result == ([RETAINED_CASE], []) and require_guest_documents(adb) == documents, "Unexpected native result")
        observed = observe_success(run, adb, private, target, int(boot), folder, inventory, before, layout)
        preserve()
        c.need(observed["original"] == source[1] and c.read_stable_move_leaf(private, source[0], 81, text=False)[1] == source[1] and
               all(run.installed_hash(name) == pair[name] for name in pair), "The old source or installed pair changed")
        quiescent()
        run.save(run.path("ordinary-move-outcome.json"), observed, durable=True)
        uncertain = None
    finally:
        if run.claimed:
            if uncertain:
                run.save(run.path("ordinary-move-uncertain.json"),
                         dict(generation=run.generation, phase=uncertain, replayPermitted=False), durable=True)
            else:
                c.close_owned(run)
    print("Verified a distinct ordinary Default Settings Move while retaining the exact prior source and spent destination.")


if __name__ == "__main__":
    main(sys.argv[1:])
