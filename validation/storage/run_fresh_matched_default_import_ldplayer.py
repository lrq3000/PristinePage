"""One fresh synthetic Default baseline and same-boot Import delivery lane; never resume an old admission."""
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from uuid import uuid4
from zipfile import ZipFile

from default_populated_move_readback import read_synthetic_move_history
from matched_default_import_fixture import MAX_CATALOG, make_matched_import_fixture
from matched_default_import_readback import INTENTS, STAGES, observe_attempts
from retain_test_apk import inventory as apk_inventory
from run_default_settings_import_ldplayer import observe_source, write_inputs
from run_matched_default_import_ldplayer import MATCH_CASE, ORIGINAL, READ_CASE, TEST_CLASS, WITHHOLD_CASE, closing_matched_guest
from run_ordinary_default_move_ldplayer import c, default_move_source_identity, require_add_registration, require_fresh_default
from run_retained_default_move_ldplayer import last_event, package_starts, require_next_instrumentation_start
from run_selected_recipe_death_ldplayer import (
    INSTALLER_PROBE, await_writer_exit_with_evidence, ensure_guest_documents, install_exact_absent_pair, require_build_receipt, require_headless_test_successor,
    require_guest_documents, require_idle_installer, require_released_slot,
)
from run_settings_move_cold_handoff import require_isolated_files_manifest
from selected_import_picker_diagnostic import CASE as PICKER_CASE, run_picker_result_diagnostic


LANE = "fresh-matched-default-v1"
REVIEW = f"{LANE}-review.json"
REPLACEMENT_LANE = "fresh-matched-default-v2"
REPLACEMENT_REVIEW = f"{REPLACEMENT_LANE}-review.json"
SEED_CASE = f"{TEST_CLASS}#settingsExportsTheFreshMatchedDefaultBaseline"
PICKER_GUARD_CASE = f"{TEST_CLASS}#coldPickerGuardBlocksOnlyTheExactFilesAction"
MIN_FREE = 23 * 1024**3  # 16 GiB provisioning floor plus up to 7 GiB for this run's single new guest.
HEX = r"[a-f0-9]{64}"
PHASES = ("provision", "install", "stage-baseline", "seed-and-export", "stage-source", "two-confirmations", "withhold-delivery",
          "read-settings", "stage-picker", "two-picker-no-writer")
THROUGH_SEED = frozenset(PHASES[:4])


class NativePhases:
    def __init__(self, spend):
        self.spend = spend
        self.pending = self.last = None

    def start(self, phase, boot):
        c.need(self.pending is None, "A prior native phase did not end")
        self.spend(phase, boot)
        self.pending = self.last = phase

    def end(self, phase):
        c.need(self.pending == phase, "Cannot clear a different or inactive native phase")
        self.pending = None


def require_empty_pool(guest, current, reviewed, disk_dirs):
    c.need(re.fullmatch(r"agent-pristinepage-tree-[0-9a-f]{12}", guest) and current == reviewed == [] and not disk_dirs,
           "The reviewed empty pool or its guest disk inventory changed")


def require_replacement_pool(guest, current, review, disk_dirs, raw_record, process):
    """Treat the old released guest as a protected bystander, never the target."""
    error = "The exact protected stopped guest or fresh replacement slot changed"
    c.need(current == review["pool"] and len(current) == 1 and
           sha256(raw_record).hexdigest() == review["preservedRecordSha256"], error)
    index, preserved, *fields = current[0]
    c.need(re.fullmatch(r"(?:0|[1-9][0-9]*)", index) and fields[2:5] == ["0", "-1", "-1"] and
           all(re.fullmatch(r"agent-pristinepage-tree-[a-f0-9]{12}", label) for label in (preserved, guest)) and
           preserved != guest and disk_dirs == {f"leidian{index}"}, error)
    record = json.loads(raw_record)
    generation = record["generation"]
    cleanup = record["cleanup_attempt"]
    ended = record["shutdown_processes"]
    c.need(record["name"] == preserved and record["index"] == int(index) and record["state"] == "stopped-released" and
           record["owner"] is None and record["consumers"] == [] and record["shutdown_verified"] is True and
           record["keep_running"] is False and record["handoff_to"] is None and not record.get("reservedKiB") and
           re.fullmatch(rf"(?:{c.UUID_TEXT}|[a-f0-9]{{32}})", generation) and
           generation == record["claim_generation"] == cleanup["generation"] and cleanup["state"] == "completed" and
           len(ended) == 2 and ended[0][0] != ended[1][0] and
           all(type(value) is int and value > 0 for identity in ended for value in identity), error)
    for pid, started in ended:
        observed = process(pid)
        c.need(observed is None or observed["start"] != started or observed["running"] is False, error)


def read_play_installer(result):
    match = re.fullmatch(r"\s*Active install sessions:[ \t]*\n(.*?)^Historical install sessions:[ \t]*\n.*?"
                         r"^Legacy install sessions:[ \t]*\n[ \t]*\{\}[ \t]*\s*", result, re.MULTILINE | re.DOTALL)
    error = "An active installer cannot be attributed to the unrelated Play services update"
    c.need(len(result) <= 256 * 1024 and match and all(result.count(f"{name} install sessions:") == 1
           for name in ("Active", "Historical", "Legacy")), error)
    active = match[1].strip()
    blocks = re.split(r"\n  (?=Session )", active) if active else []
    c.need(len(blocks) <= 3, error)
    sessions = {}
    for block in blocks:
        line = " ".join(block.split())
        system_stage = re.fullmatch(
            r"Session ([1-9][0-9]{0,9}): userId=0 mOriginalInstallerUid=1000 mInstallerPackageName=com\.android\.coreservice mInstallerUid=1000"
            r" createdMillis=([1-9][0-9]{12}) stageDir=/data/app/vmdl\1\.tmp stageCid=null"
            r" mode=1 installFlags=0x12 installLocation=1 sizeBytes=(?:7667712|12698527) appPackageName=null appIcon=false appLabel=null"
            r" originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null volumeUuid=null grantedRuntimePermissions=null"
            r" installerPackageName=null (mClientProgress=0\.0 mProgress=0\.0 mSealed=false mPermissionsManuallyAccepted=false"
            r" mRelinquished=false mDestroyed=false mFds=0 mBridges=[01]"
            r"|mClientProgress=1\.0 mProgress=0\.90000004 mSealed=true mPermissionsManuallyAccepted=false"
            r" mRelinquished=true mDestroyed=false mFds=0 mBridges=1) mFinalStatus=0 mFinalMessage=null", line)
        if system_stage:
            session, created, state = system_stage.groups()
            package, uid, committing = "com.android.coreservice", "1000", "mSealed=true" in state
        else:
            session, uid, created, package, committing = read_play_store_session(line, error)
        c.need(package not in sessions and all(key[0] != session for key, _ in sessions.values()), error)
        sessions[package] = ((session, uid, created), committing)
    return sessions


def read_play_store_session(line, error):
    state = re.fullmatch(
        r"Session ([1-9][0-9]{0,9}): userId=0 mOriginalInstallerUid=10031 mInstallerPackageName=com\.android\.vending mInstallerUid=10031"
        r" createdMillis=([1-9][0-9]{12}) stageDir=/data/app/vmdl\1\.tmp stageCid=null"
        r" mode=1 installFlags=(0x4012|0xc012) installLocation=1 sizeBytes=-1 appPackageName=(com\.google\.android\.gms|com\.android\.vending) appIcon=false"
        r" appLabel=[^=]{1,100} originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null"
        r" volumeUuid=null grantedRuntimePermissions=null installerPackageName=null"
        r" mClientProgress=(0(?:\.[0-9]{1,10})?|1\.0) mProgress=(0(?:\.[0-9]{1,10})?|1\.0)"
        r" (mSealed=false mPermissionsManuallyAccepted=false mRelinquished=false mDestroyed=false mFds=[0-9]{1,3} mBridges=[0-9]{1,3}"
        r"|mSealed=true mPermissionsManuallyAccepted=false mRelinquished=true mDestroyed=false mFds=0 mBridges=[14])"
        r" mFinalStatus=0 mFinalMessage=null", line)
    c.need(state, error)
    session, created, flags, package, client_progress, progress, status = state.groups()
    committing = status.startswith("mSealed=true")
    # The retained image may queue its own Play Store update without opening any installer writer.
    queued_store = (client_progress == progress == "0.0" and status.endswith("mFds=0 mBridges=0"))
    c.need((flags, package) in {("0x4012", "com.google.android.gms"), ("0xc012", "com.android.vending")} and
           (package != "com.android.vending" or committing or queued_store) and
           (not committing or client_progress == "1.0"), error)
    return session, "10031", created, package, committing


def require_no_candidate_install(adb, current=lambda: None, *, pause=time.sleep):
    """After exact installs, wait read-only for a positively attributed Play commit; it grants no admission while active."""
    result = adb(*INSTALLER_PROBE)
    try:
        require_idle_installer(lambda *_: result)
        return
    except RuntimeError:
        pass
    sessions = read_play_installer(result)
    if not any(committing for _, committing in sessions.values()):
        return
    for _ in range(8):
        pause(2)
        current()
        observed = read_play_installer(adb(*INSTALLER_PROBE))
        c.need(all(package in sessions and key == sessions[package][0] and (not sessions[package][1] or committing)
                   for package, (key, committing) in observed.items()), "The exact committing Play update set changed")
        if not any(committing for _, committing in observed.values()):
            return
        sessions = observed
    raise RuntimeError("The exact unrelated installer did not close during the scoped wait")


def require_seed_continuation(spent, seed, boot):
    c.need(spent == THROUGH_SEED and seed["instrumentSucceeded"] is True and seed["processAbsent"] is True and
           type(seed["pid"]) is int and 1 <= seed["pid"] < 10**9 and
           all(re.fullmatch(r"[1-9][0-9]{0,9}", value) and int(value) < 2**31 for value in (boot, seed["boot"])) and
           int(boot) > int(seed["boot"]), "The exact ended seed, unspent Import suffix or later boot is not verified")
    return boot


def owned_scratch_is_empty(private, *, allow_absent=False):
    scratch = "files/library-working-scratch"
    status = private("sh", "-c", f"'if test ! -e {scratch} && test ! -L {scratch}; then echo absent; "
                    f"elif test -d {scratch} && test ! -L {scratch}; then echo present; else exit 71; fi'").strip()
    return (allow_absent and status == "absent") or (status == "present" and private("ls", "-A", "-1", scratch).splitlines() == [])


def witness_fields(witness, library):
    lines = witness.splitlines(keepends=True)
    c.need(len(lines) == 8 and lines[0] == "fresh-matched-default-v1\n" and
           lines[1] == library + "\n" and all(re.fullmatch(c.UUID_TEXT + "\n", field) for field in lines[1:7]) and
           len(set(lines[1:7])) == 6 and lines[7] == f"PristinePage-backup-{lines[6]}",
           "The fresh Default baseline witness is not bound to the exact pointer and backup")
    return [line[:-1] for line in lines[2:]]


def baseline_fields(witness, marker, library):
    doc, page, source, backup, generation, name = witness_fields(witness, library)
    fields = marker.splitlines(keepends=True)
    c.need(len(fields) == 7 and fields[:5] == ["pristinepage-library-v1\n", backup + "\n", generation + "\n", "-\n", "8\n"] and
           re.fullmatch(r"[1-9][0-9]{0,6}\n", fields[5]) and int(fields[5]) <= MAX_CATALOG and
           re.fullmatch(HEX + "\n", fields[6]), "The exact fresh backup marker is unavailable")
    return [doc, page, source], name, generation, int(fields[5]), fields[6][:-1]


def qualify(storage, review, head, *, extra_cases=()):
    def git(*args):
        return subprocess.check_output(["git", "--no-optional-locks", *args], text=True, timeout=15).strip()

    pair, source = review["sha256"], review["source"]
    # The existing sealed local review identifies the exact previously qualified bundle without publishing private pins.
    previous_digest = review.get("previousReceiptSha256")
    c.need(isinstance(previous_digest, str) and re.fullmatch(HEX, previous_digest), "Missing reviewed predecessor receipt digest")
    previous = storage / f"picker-adapter-apk-qualification-{previous_digest[:12]}"
    with (previous / "build-receipt.json").open("rb") as receipt:
        prior_bytes = receipt.read(64 * 1024 + 1)
    c.need(0 < len(prior_bytes) <= 64 * 1024 and sha256(prior_bytes).hexdigest() == previous_digest,
           "Prior independently qualified build receipt changed")
    prior = json.loads(prior_bytes)
    require_headless_test_successor(prior["sha256"], pair)
    c.need(prior["source"] == review["appSource"] and
           all(c.sha(previous / f"{name}.apk") == digest for name, digest in prior["sha256"].items()),
           "The unchanged application or its exact qualified predecessor is unavailable")
    c.need(head == git("rev-parse", "HEAD") and not git("status", "--porcelain") and
           re.fullmatch(r"[0-9a-f]{40}", source) and re.fullmatch(r"[0-9a-f]{40}", review["appSource"]) and
           not git("diff", "--name-only", source, head, "--", *c.INPUTS) and
           not git("diff", "--name-only", review["appSource"], source, "--", *c.INPUTS,
                   ":(exclude)app/src/androidTest", ":(exclude)data/src/androidTest") and
           set(pair) == {c.APP, c.TEST} and all(re.fullmatch(HEX, digest) for digest in pair.values()) and
           re.fullmatch(r"picker-adapter-apk-qualification-[0-9a-f]{12}", review["apkRun"]),
           "The exact clean harness and test-only Android candidate changed")
    package = storage / review["apkRun"]
    receipt = package / "build-receipt.json"
    c.need(c.sha(receipt) == review["buildReceiptSha256"], "The exact build receipt changed")
    require_build_receipt(receipt.read_bytes(), source, pair)
    apks = {name: (package / f"{name}.apk", pair[name]) for name in (c.APP, c.TEST)}
    pins = json.loads((storage / "apk-pins.json").read_bytes())
    measured = apk_inventory(storage)
    c.need(not measured["locked"] and not measured["overdue"] and not measured["stages"] and measured["unpinned_bytes"] <= 1 << 30 and
           all(pins.get(path.relative_to(storage).as_posix(), {}).get("sha256") == digest for path, digest in apks.values()),
           "Exact app/test pins or retained APK headroom are unavailable")
    proof = {name: c.exact_apk(path, digest, c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
             for name, (path, digest) in apks.items()}
    c.require_independent_manifests(proof.values())
    require_isolated_files_manifest(proof[c.TEST]["manifest"])
    wanted = {case.split("#")[1].encode("ascii") + b"\0" for case in
              (SEED_CASE, MATCH_CASE, WITHHOLD_CASE, READ_CASE, PICKER_CASE, *extra_cases)}
    with ZipFile(apks[c.TEST][0]) as archive:
        for leaf in archive.namelist():
            if wanted and re.fullmatch(r"classes(?:[1-9][0-9]*)?\.dex", leaf):
                dex = archive.read(leaf)
                wanted = {name for name in wanted if name not in dex}
    c.need(not wanted, "The planned provider-free instrumentation entries are absent")
    return apks, proof


def continued_delivery_witnesses(leaf, extent):
    c.need(type(extent) is int and extent in (3, 4), "Unsupported retained Import extent")
    return (leaf, leaf + "-successor") if extent == 3 else (leaf + "-successor", leaf + "-fifth")


def exercise(run, ns, phases, folder, backup_folder, picker_folder, apks, *, preinstalled=False, seeded=None, retained=None, selected_folder=None):
    target = (ns["ADB"], "-s", run.serial)
    adb = lambda *args, **kw: run.command([*target, *args], **kw)
    private = lambda *args: adb("shell", "run-as", c.APP, *args)
    boot = adb("shell", "settings", "get", "global", "boot_count").strip()
    c.need(run.owned()["api"] == 28 and re.fullmatch(r"[1-9][0-9]{0,9}", boot) and int(boot) < 2**31,
           "The exact API 28 boot is unavailable")
    if seeded is not None:
        c.need(preinstalled and boot == seeded, "The retained seed is not on the exact admitted boot")
    c.need(retained is None or seeded is not None, "Retained Import attempts require the exact continued guest")
    pair = {name: digest for name, (_, digest) in apks.items()}
    starts, pids = [], set()

    def current():
        c.recheck_target(run, ns)
        c.need(adb("shell", "settings", "get", "global", "boot_count").strip() == boot, "The exact Android boot changed")

    post_install = preinstalled

    def quiet():
        current()
        if post_install:
            require_no_candidate_install(adb, current)
        else:
            require_idle_installer(adb)
        c.require_selected_cold_process(adb, None)
        c.need(package_starts(adb, anchor) == starts, "An unexpected app or test process started")

    def instrument(phase, case, *args):
        nonlocal starts
        quiet()
        phases.start(phase, boot)
        output = adb("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", case,
                     "-e", "libraryFreshMatchedDefault", "1", *args, c.RUNNER,
                     timeout={"seed-and-export": 260, "two-confirmations": 480}.get(phase, 260), allowed=(0, 1))
        run.path(f"{phase}-instrumentation.txt").write_text(output, encoding="utf8")
        current()
        after = package_starts(adb, anchor)
        pid = str(require_next_instrumentation_start(starts, after))
        c.need(pid not in pids, "The next case must run in a different app process on the same boot")
        await_writer_exit_with_evidence(run, adb, pid, current, f"{phase}-process-refusal.json")
        starts = after
        quiet()
        run.save(run.path(f"{phase}-process.json"), dict(pid=pid, boot=boot, starts=starts), durable=True)
        pids.add(pid)
        result = c.read_results(output, (case,))
        c.need(result in (([case], []), ([], [case])), f"{phase} has no exact terminal result")
        phases.end(phase)
        c.need(result == ([case], []), f"{phase} did not pass; do not replay it")
        return int(pid)

    current()
    anchor = last_event(adb)
    quiet()
    if preinstalled:
        c.need({name: run.installed_hash(name) for name in pair} == pair, "Do not reinstall or change the exact retained first-install pair")
    else:
        phases.start("install", boot)
        install_exact_absent_pair(adb, run.installed_hash, apks, current)
        post_install = True
        quiet()
        phases.end("install")
    c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})" and
           c.read_app_persisted_grants(adb, with_created=True) == (), "Expected the exact grant-free first installation")
    backup_parent = f"/sdcard/Documents/{backup_folder}"
    if seeded is not None:
        documents = require_guest_documents(adb)
    elif preinstalled:
        require_fresh_default(adb)
        documents = require_guest_documents(adb)
        c.need(not adb("shell", "ls", "-A", "-1", backup_parent).strip(), "The admitted backup parent is not empty")
    else:
        require_fresh_default(adb)
        phases.start("stage-baseline", boot)
        documents = ensure_guest_documents(adb)
        adb("shell", "mkdir", backup_parent)
        c.need(require_guest_documents(adb) == documents and not adb("shell", "ls", "-A", "-1", backup_parent).strip(),
               "The new Settings backup parent is not empty")
        phases.end("stage-baseline")
    if seeded is None:
        instrument("seed-and-export", SEED_CASE, "-e", "libraryFixtureFolder", backup_folder)
    pointer_path = "files/library-settings/active-library"
    pointer = c.read_stable_move_leaf(private, pointer_path, 320)
    c.require_initial_settings_pointer(pointer[0], private("ls", "-A", "-1", "files/library-settings").splitlines())
    library = c.default_settings_pointer_id(pointer[0], 1)
    physical = default_move_source_identity(private)
    sources = private("ls", "-A", "-1", "files/store/sources").splitlines()
    c.need(len(sources) == 1 and re.fullmatch(c.UUID_TEXT, sources[0]), "Expected one owned synthetic Default original")
    original_path = f"files/store/sources/{sources[0]}/original.bin"
    original = c.read_stable_move_leaf(private, original_path, len(ORIGINAL), text=False)[1]
    c.need((int(original["node"][2]), original["sha256"]) == (len(ORIGINAL), sha256(ORIGINAL).hexdigest()),
           "The original native Default bytes differ")
    base_witness = c.read_stable_move_leaf(private, f"files/library-fresh-matched-baseline-{backup_folder}", 512)[0]
    *_, generation, backup_name = witness_fields(base_witness, library)
    backup_root = f"{backup_parent}/{backup_name}"
    marker_path = f"{backup_root}/generations/{generation}.complete"
    c.need(adb("shell", "ls", "-A", "-1", backup_parent).splitlines() == [backup_name] and
           re.fullmatch(r"regular file:(?:[1-9][0-9]?|1[0-9]{2}|2[0-4][0-9]|25[0-6])",
                        adb("shell", "stat", "-c", "%F:%s", marker_path).strip()), "Missing exact closed synthetic backup")
    baseline_marker = adb("shell", "cat", marker_path)
    identity, _, _, extent, digest = baseline_fields(base_witness, baseline_marker, library)
    baseline = run.path("fresh-baseline.sqlite")
    c.verify_closed_backup(adb, backup_root, generation, baseline_marker)
    adb("pull", f"{backup_root}/catalogs/{generation}.sqlite", baseline, timeout=20)
    c.need((baseline.stat().st_size, c.sha(baseline)) == (extent, digest), "The pulled closed catalog changed")
    rows, objects = read_synthetic_move_history(baseline, (2,), "Invalid fresh Default history")
    c.need([rows[0][i] for i in (1, 2, 12)] == identity and objects == {original["sha256"]: len(ORIGINAL)},
           "The closed Default catalog does not bind the original")
    seed_proof = dict(pointer=pointer, physical=physical, source=identity, original=original, witness=base_witness, exportMarker=baseline_marker)
    run.save(run.path("baseline.json"), dict(boot=boot, **seed_proof), durable=True)
    if retained is None:
        c.need(not {"library-default-import-intents", "library-default-import-stages"}.intersection(
            private("ls", "-A", "-1", "files/store").splitlines()), "The new Default operation baseline differs")
        incoming = run.raw / "synthetic-matched-backup"
        incoming_id, incoming_generation = str(uuid4()), str(uuid4())
        files = make_matched_import_fixture(incoming, baseline, digest, ORIGINAL, incoming_id, incoming_generation,
                                            replace_saved_ocr=True)
        marker = (incoming / "generations" / f"{incoming_generation}.complete").read_text("ascii")
        parent = f"/sdcard/Documents/{folder}"
        left, _ = c.independent_fixture_children(folder)
        quiet()
        phases.start("stage-source", boot)
        c.need(require_guest_documents(adb) == documents, "The guest-local Documents parent changed")
        adb("shell", "mkdir", parent)
        c.stage_synthetic_files(adb, incoming, f"{parent}/{left}", files)
        nodes = observe_source(adb, folder, files)
        phases.end("stage-source")
    else:
        c.need(json.loads(json.dumps(seed_proof)) == retained["baseline"], "The retained export or Default originals have changed")
        files, marker = retained["files"], retained["marker"]
        nodes = observe_source(adb, folder, files)
        c.need(json.loads(json.dumps(nodes)) == retained["sourceNodes"], "A retained incoming source node changed")

    def stable(*, allow_absent_scratch=False, check_grants=True):
        quiet()
        c.need(c.read_stable_move_leaf(private, pointer_path, 320) == pointer and
               private("ls", "-A", "-1", "files/library-settings").splitlines() == ["active-library"] and
               default_move_source_identity(private) == physical and require_guest_documents(adb) == documents and
               (not check_grants or c.read_app_persisted_grants(adb, with_created=True) == ()) and
               private("ls", "-A", "-1", "files/store/sources").splitlines() == sources and
               c.read_stable_move_leaf(private, original_path, len(ORIGINAL), text=False)[1] == original and
               owned_scratch_is_empty(private, allow_absent=allow_absent_scratch) and
               observe_source(adb, folder, files) == nodes and c.sha(baseline) == digest,
               "The initial Default, exact grant inventory, originals, source or owned scratch changed")
        c.verify_closed_backup(adb, backup_root, generation, baseline_marker)

    def observe(operations):
        now = adb("shell", "date", "+%s").strip()
        c.need(re.fullmatch(r"[1-9][0-9]{9}", now), "Require the observed guest clock for Undo expiry")
        return observe_attempts(run, private, target, operations, library, marker, baseline, int(now) * 1000 + 999, activation=1)

    stable(allow_absent_scratch=True)
    args = ("-e", "libraryFixtureFolder", folder, "-e", "libraryExpectedDefaultId", library)
    witness_path = f"files/library-matched-import-delivery-{folder}"
    count_args = ()
    if retained is None:
        instrument("two-confirmations", MATCH_CASE, *args)
        matched = c.read_stable_move_leaf(private, f"files/library-matched-import-witness-{folder}", 768)[0].splitlines()
        c.need(len(matched) == 10 and matched[:4] == ["matched-default-import-v1", *identity] and
               all(re.fullmatch(c.UUID_TEXT, token) for token in (matched[4], *matched[6:])) and re.fullmatch(HEX, matched[5]),
               "The two Settings confirmations did not name the native Default baseline")
        operations = matched[6:8]
        earlier = observe(operations)
        c.need([earlier[op]["producer"] for op in operations] == matched[8:], "Live and closed confirmed OCR producers differ")
        stable()
        run.save(run.path("matched-repeated.json"), dict(witness=matched, attempts=earlier, sourceNodes=nodes), durable=True)
        instrument("withhold-delivery", WITHHOLD_CASE, *args)
    else:
        operations = list(retained["attempts"])
        prior_count = len(operations)
        prior_leaf, next_leaf = continued_delivery_witnesses(witness_path, prior_count)
        earlier = observe(operations)
        c.need(json.loads(json.dumps(earlier)) == retained["attempts"] and
               c.read_stable_move_leaf(private, prior_leaf, 38)[0] == operations[-1] + "\n",
               "A retained writer or last withheld delivery changed")
        # Qualify the corrected read-only Activity path before admitting another native writer.
        instrument("picker-guard-control", PICKER_GUARD_CASE)
        instrument("read-original-settings", READ_CASE, "-e", "libraryExpectedDefaultId", library,
                   "-e", "libraryExpectedImportOperation", operations[-1], "-e", "libraryExpectedImportProducer",
                   earlier[operations[-1]]["producer"], "-e", "libraryExpectedImportDocument", identity[0],
                   "-e", "libraryExpectedImportPage", identity[1], "-e", "libraryExpectedImportSource", identity[2],
                   "-e", "libraryExpectedCompletedImportCount", str(prior_count))
        stable()
        c.need(observe(operations) == earlier, "The read-only qualification changed a retained Import")
        count_args = ("-e", "libraryExpectedCompletedImportCount", str(prior_count + 1))
        instrument("withhold-delivery-successor", WITHHOLD_CASE, *args, "-e", "libraryExpectedPriorImportCount", str(prior_count))
        witness_path = next_leaf
    lost = c.read_stable_move_leaf(private, witness_path, 38)[0]
    c.need(re.fullmatch(c.UUID_TEXT + r"\n", lost) and lost[:-1] not in operations, "The new withheld operation is not distinct")
    operations.append(lost[:-1])
    triple = observe(operations)
    c.need(all(triple[op] == value for op, value in earlier.items()), "An earlier confirmed attempt changed")
    stable()
    run.save(run.path("undelivered-commit.json"), dict(operation=lost[:-1], attempts=triple), durable=True)
    instrument("read-settings" if retained is None else "read-settings-successor", READ_CASE, "-e", "libraryExpectedDefaultId", library,
               "-e", "libraryExpectedImportOperation", operations[-1], "-e", "libraryExpectedImportProducer",
               triple[operations[-1]]["producer"], "-e", "libraryExpectedImportDocument", identity[0],
               "-e", "libraryExpectedImportPage", identity[1], "-e", "libraryExpectedImportSource", identity[2], *count_args)
    stable()
    c.need(observe(operations) == triple and {name: run.installed_hash(name) for name in pair} == pair,
           "The cold Settings visit replayed the Import or the exact package pair changed")
    run.save(run.path("outcome.json"), dict(boot=boot, library=library, activation=1, operations=operations, attempts=triple,
             settingsConfirmations=2, callerCanceledAfterCommit=True, coldSettingsWithoutProvider=True, replayPermitted=False), durable=True)

    # A separate no-writer admission uses two disjoint trees; neither tree can become the later Selected writer's input.
    fixtures = []
    for side in ("left", "right"):
        fixture = run.raw / f"synthetic-picker-{side}"
        fixtures.append((fixture, c.make_fixture(fixture, with_scan=True, library=str(uuid4()))))
    picker_root = f"/sdcard/Documents/{picker_folder}"
    c.stage_independent_fixture_pair(adb, picker_root, picker_folder, fixtures, lambda: phases.start("stage-picker", boot))
    phases.end("stage-picker")
    quiet()
    diagnostic_anchor = last_event(adb)

    def picker_ended():
        nonlocal starts
        after = package_starts(adb, anchor)
        need_pid = str(require_next_instrumentation_start(starts, after))
        c.need(need_pid not in pids, "The picker diagnostic did not use its own app process")
        starts = after
        pids.add(need_pid)
        phases.end("two-picker-no-writer")

    run_picker_result_diagnostic(run, adb, private, current, boot, diagnostic_anchor, picker_folder,
                                 tuple(files for _, files in fixtures), str(uuid4()),
                                 lambda: phases.start("two-picker-no-writer", boot), picker_ended, stable)
    c.need(observe(operations) == triple, "The no-writer picker changed a previously verified private Import record")
    if selected_folder is not None:
        from run_isolated_selected_import_recovery_ldplayer import exercise_cold_import

        c.need(selected_folder not in {folder, backup_folder, picker_folder}, "Selected Import needs independent fresh trees")

        def preserved():
            # The Selected witness independently checks its one new grant; the Default pointer, catalog history and originals must still match.
            stable(check_grants=False)
            return observe(operations)

        exercise_cold_import(run, adb, private, current, boot, selected_folder, instrument, phases.start, phases.end, preserved)


def main(args):
    replacing = len(args) == 2 and args[0] == "--replacement"
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and (len(args) == 1 or replacing) and re.fullmatch(HEX, args[-1]) and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES) and shutil.which("sqlite3"),
           "Require the sealed fresh local run and the retained SQLite CLI")
    storage = c.ROOT / "validation/raw/storage"
    lane, review_name = (REPLACEMENT_LANE, REPLACEMENT_REVIEW) if replacing else (LANE, REVIEW)
    seal = storage / review_name
    digest = args[-1]
    raw_review = seal.read_bytes()
    c.need(0 < len(raw_review) <= 4096 and sha256(raw_review).hexdigest() == digest, "The fresh native review changed")
    review = json.loads(raw_review)
    guest = review["guest"]
    apks, proof = qualify(storage, review, review["harness"])
    label = "picker-adapter-fresh-matched-default-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, guest, raw, "pristinepage-fresh-matched-" + os.environ["OPENCODE_SESSION_ID"])
    vms = ns["CONSOLE"].parent / "vms"
    context = dict(guest=guest, review=digest)
    spend_keys = tuple(f"{lane}-{phase}" for phase in PHASES)

    def resources():
        c.need(not any((storage / f"settings-retry-spent-{key}.json").exists() for key in spend_keys) and
               min(shutil.disk_usage(path).free for path in (c.ROOT, vms)) >= MIN_FREE,
               "The fresh admission is spent or lacks its 16 GiB floor plus guest growth reserve")

    def validate_pool(rows, process):
        require_released_slot(ns["COORD"])
        slot = json.loads((ns["COORD"] / "allocation-owner.json").read_bytes())
        c.need(slot["generation"] == review["allocatorGeneration"] and re.fullmatch(c.UUID_TEXT, slot["generation"]),
               "The exact reviewed allocator release changed")
        disks = {path.name for path in vms.glob("leidian*")}
        if replacing:
            c.need(len(rows) == 1 and re.fullmatch(r"agent-pristinepage-tree-[a-f0-9]{12}", rows[0][1]),
                   "Unknown bystander registration")
            record = (ns["COORD"] / f"{rows[0][1]}.json").read_bytes()
            require_replacement_pool(guest, rows, review, disks, record, process)
        else:
            require_empty_pool(guest, rows, review["pool"], disks)

    def before_claim(generation):
        resources()
        c.spend_settings_retry(storage, spend_keys[0], dict(context, generation=generation))

    class Run(c.run_type(ns, purpose=lane, operation="PristinePage fresh matched Default", fresh_disk_floor_gib=23,
                         add_statuses=range(256), before_claim=before_claim)):
        seen_initial = False
        add_status = None

        def inventory(self):
            rows = super().inventory()
            if not self.seen_initial:
                resources()
                validate_pool(rows, self.process)
                self.seen_initial = True
            elif self.add_status is not None:
                require_add_registration(review["pool"], rows, guest, self.add_status)
                self.add_status = None
            return rows

        def command(self, argv, **kw):
            if list(argv) != [ns["CONSOLE"], "add", "--name", guest]:
                return super().command(argv, **kw)
            position = self.transcript.stat().st_size
            result = super().command(argv, **kw)
            with self.transcript.open("rb") as log:
                log.seek(position)
                ended = json.loads(log.read(8192))
            c.need(ended["argv"] == list(map(str, argv)) and type(ended["exit"]) is int, "Unknown one-shot registration status")
            self.add_status = ended["exit"]
            return result

    resources()
    require_released_slot(ns["COORD"])
    raw.mkdir()
    print(f"Fresh native evidence: {raw}", flush=True)
    folder, backup_folder, picker_folder = ("PristinePage-tree-" + uuid4().hex[:12] for _ in range(3))
    write_inputs(raw, label, dict(review=review, sdkProof=proof, folder=folder, backupFolder=backup_folder, pickerFolder=picker_folder))
    run = Run(label, None, 0)

    def admit(phase, boot):
        c.spend_settings_retry(storage, f"{lane}-{phase}", dict(context, generation=run.generation, boot=boot))

    phases = NativePhases(admit)

    growth = [sys.executable, "-X", "utf8", "-B", str(c.ROOT / "validation/storage/report_build_growth.py"),
              "app/build/outputs", "data/build/outputs", raw.relative_to(c.ROOT).as_posix(),
              "--external", str(vms), "--external", os.environ["PRISTINEPAGE_FRESH_RUN_TEMP"],
              "--apk-budget-bytes", str(1 << 30)]
    before = raw.with_name(f"{label}-growth-before.json")
    after = raw.with_name(f"{label}-growth-after.json")
    with before.open("xb") as report:
        subprocess.run([*growth, "--min-free-bytes", str(MIN_FREE)], stdout=report, timeout=60, check=True)

    try:
        try:
            c.wait_for_allocator(run, lambda: run.prepare(True, None, True), before_claim=True)
            exercise(run, ns, phases, folder, backup_folder, picker_folder, apks)
        except BaseException:
            if run.claimed:
                run.save(run.path("stopped-before-full-acceptance.json"),
                         dict(generation=run.generation, lastSpentPhase=phases.last, pending=phases.pending, replayPermitted=False), durable=True)
            raise
        finally:
            if run.claimed:
                close(run, ns, phases)
    finally:
        with after.open("xb") as report:
            subprocess.run([*growth, "--baseline", str(before), "--min-free-bytes", str(8 << 30)],
                           stdout=report, timeout=60, check=True)


def close(run, ns, phases):
    # Never release based on a timeout or an old process observation.
    if phases.pending:
        run.save(run.path("cleanup-pending.json"), dict(generation=run.generation, phase=phases.pending,
                 reason="native-dispatch-not-terminal", replayPermitted=False), durable=True)
        raise RuntimeError("Native dispatch not reconciled; retained the exclusive guest claim")
    # A resumed installation may already be ready before any new phase has been spent.
    if phases.last is None and run.owned()["state"] in {"provisioning", "launching"}:
        c.close_owned(run)
        return
    adb = lambda *argv, **kw: run.command([ns["ADB"], "-s", run.serial, *argv], **kw)

    def absent():
        def current():
            c.recheck_target(run, ns)

        current()
        require_no_candidate_install(adb, current)
        c.require_selected_cold_process(adb, None)

    closing_matched_guest(absent, lambda: run.save(run.path("cleanup-pending.json"),
        dict(generation=run.generation, phase=phases.last, reason="process-absence-or-shutdown-lock-not-verified"), durable=True),
        run.close_owned)
    from run_library_restore_ldplayer import release_proof
    release_proof(run)


if __name__ == "__main__":
    main(sys.argv[1:])
