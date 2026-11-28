"""Admit one real Selected Settings Export on an independently reviewed, isolated LDPlayer target."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from run_default_settings_import_ldplayer import read_pool_before_admission, snapshot_pool, write_inputs
from run_local_ocr_guest import inspect_fresh_registration
from run_selected_recipe_death_ldplayer import (
    GUEST_PURPOSE, ensure_guest_documents, install_exact_absent_pair, require_build_receipt, require_guest_documents,
    require_idle_installer, require_local_transport, require_released_slot,
)
from selected_settings_export_readback import checks as c, exercise_selected_settings_export, selected_settings_export_command


REVIEW = "selected-settings-export-native-review.json"
RECOVERY_REVIEW = "selected-settings-export-registration-review.json"
ADMISSION = "selected-settings-export-target-v1"
RECOVERY = "selected-settings-export-registration-recovery-v1"
WRITER = "selected-settings-export-v1"
GUEST = r"agent-pristinepage-tree-[a-f0-9]{12}"
HEX = r"[a-f0-9]{64}"
HARNESS = ("validation/storage/run_selected_settings_export_ldplayer.py", "validation/storage/selected_settings_export_readback.py")


def require_review_envelope(content, seal):
    c.need(re.fullmatch(HEX, seal) and 0 < len(content) <= 8192 and c.sha256(content).hexdigest() == seal,
           "The complete independent Selected Export review envelope changed")
    return json.loads(content)


def require_package_baseline(adb):
    c.need(adb("shell", "pm", "list", "packages", "--user", "0", "-u", c.APP) == "",
           "Selected Export cannot start on installed or retained package state")


def require_capacity(volumes, spends, floor, *, extra=0):
    c.need(min(shutil.disk_usage(path).free for path in volumes) >= floor * 1024**3 + extra,
           "The reviewed Selected Export target lacks disk headroom")
    c.need(not any(path.exists() for path in spends), "An exact Selected Export admission is already spent")


def require_reviewed_target(review, guest, pool):
    error = "Selected Export requires an exact reviewed guest and unchanged release inventory"
    c.need(re.fullmatch(GUEST, guest) and review.get("guest") == guest and review.get("generation") == pool["generation"] and
           review.get("poolSha256") == pool["sha256"], error)
    roster = {entry["name"]: entry for entry in pool["guests"]}
    shared = {"mode", "guest", "generation", "poolSha256"}
    mode = review.get("mode")
    if mode == "fresh":
        dispositions = review.get("dispositions")
        c.need(set(review) == shared | {"dispositions"} and guest not in roster and isinstance(dispositions, dict) and
               set(dispositions) == roster.keys() and all(isinstance(reason, str) and 12 <= len(reason.strip()) <= 400
               for reason in dispositions.values()), error)
    else:
        c.need(mode == "released" and set(review) == shared | {"priorGeneration"} and guest in roster, error)
        released = roster[guest]["release"]
        c.need(released["api"] == 28 and released["state"] == "stopped-released" and released["owner"] is None and
               released["shutdown_verified"] is True and released["generation"] == review["priorGeneration"] and
               released["purpose"] == GUEST_PURPOSE and not released["keep_running"] and not released["handoff_to"] and
               not released["radio_recovery_required"], error)
    return mode


def require_ended_registration_add(commands, console, guest):
    """This recovery admits only an ended add, with no subsequent configuration, launch or Android command."""
    error = "No exact ended Selected Export add without further dispatch"
    expected = ([str(console), "list2"],
                ["pwsh", "-NoProfile", "-Command", "(Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory"],
                [str(console.parent / "adb.exe"), "version"], [str(console), "add", "--name", guest])
    c.need(len(commands) == 4 and tuple(row.get("argv") for row in commands) == expected and
           all(row.get("exit") == 0 for row in commands[:3]), error)
    added = commands[-1]
    status = added.get("exit")
    c.need(type(status) is int and 0 < status < 256 and added.get("stdout") == added.get("stderr") == "" and
           "timeout" not in added, error)
    before = [line.split(",") for line in commands[0]["stdout"].splitlines()]
    c.need(all(len(row) >= 7 for row in before), error)
    return before, status


def require_recovered_registration(before, after, guest, status, installation, pins):
    c.need(sorted(row for row in after if row[1] != guest) == sorted(before),
           "The original Selected Export registration roster changed")
    index = inspect_fresh_registration(before, after, guest, installation)
    # The reviewed nonzero exit is consistent with this observed new index. Neither fact alone establishes a guest.
    c.need(index == status, "The observed registration does not match the ended add")
    vms = installation / "vms"
    config = vms / "config" / f"leidian{index}.config"
    disks = [vms / f"leidian{index}" / disk for disk in ("data.vmdk", "sdcard.vmdk")]
    c.need(config.resolve(strict=True) == config and 0 < config.stat().st_size <= 64 * 1024 and
           all(disk.stat().st_size <= 128 * 1024**2 for disk in disks), "Unexpected stopped registration extent or path")
    fields = json.loads(config.read_bytes())
    c.need(fields.get("statusSettings.playerName") == guest and fields.get("basicSettings.adbDebug", 0) == 0,
           "The stopped Selected Export guest was configured outside this recovery")
    c.need({path.name: c.sha(path) for path in (config, *disks)} == pins,
           "The independently reviewed stopped registration files changed")
    return index


def require_recovery_evidence(storage, console, guest, review):
    target = review["target"]
    hashes = ("traceSha256", "inputsSha256", "originalReviewSha256", "originalSpendSha256")
    c.need(set(target) == {"mode", "guest", "generation", "run", "registrationFiles", *hashes} and target["guest"] == guest and
           re.fullmatch(c.UUID_TEXT, target["generation"]) and
           re.fullmatch(r"picker-adapter-selected-settings-export-[a-f0-9]{12}", target["run"]) and
           all(re.fullmatch(HEX, target[key]) for key in hashes), "No exact Selected Export registration recovery review")
    prior = storage / target["run"]
    trace = prior / f"{prior.name}-commands.jsonl"
    inputs = prior / f"{prior.name}-artifacts.json"
    spend = storage / f"settings-retry-spent-{ADMISSION}.json"
    c.need(all(p.resolve(strict=True) == p and 0 < p.stat().st_size <= 65536 and c.sha(p) == target[key]
               for p, key in ((trace, "traceSha256"), (inputs, "inputsSha256"), (spend, "originalSpendSha256"))),
           "The original Selected Export registration evidence changed")
    original = require_review_envelope((storage / REVIEW).read_bytes(), target["originalReviewSha256"])
    saved = json.loads(inputs.read_bytes())
    pool = saved["pool"]
    c.need(saved["review"] == original and saved["reviewSha256"] == target["originalReviewSha256"] and
           all(original[key] == review[key] for key in ("source", "sha256", "receiptSha256")) and
           require_reviewed_target(original["target"], guest, pool) == "fresh" and
           json.loads(spend.read_bytes()) == dict(guest=guest, generation=target["generation"], receiptSha256=review["receiptSha256"],
                                                   reviewSha256=target["originalReviewSha256"], mode="fresh"),
           "The spent Selected Export registration is not bound to this guest and package pair")
    before, status = require_ended_registration_add([json.loads(line) for line in trace.read_text("utf-8").splitlines()], console, guest)
    return prior, pool, before, status


def exercise_on_installed_pair(run, adb, require_current, storage, fixture, inventory, source, destination):
    selected_settings_export_command(source, destination)
    require_current()
    parent = ensure_guest_documents(adb)

    def stable_target():
        require_current()
        c.need(require_guest_documents(adb) == parent, "The exact guest Documents directory changed")

    stable_target()
    c.stage_synthetic_files(adb, fixture, f"/sdcard/Documents/{source}", inventory)
    stable_target()
    adb("shell", "mkdir", f"/sdcard/Documents/{destination}")
    stable_target()
    return exercise_selected_settings_export(run, adb, stable_target, storage, fixture, inventory, source, destination)


def main(args):
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned checkout and existing local-only ADB")
    inventory_only = args == ["--inventory-only"]
    recovering = len(args) == 4 and args[0] == "--recover-reviewed-registration"
    c.need(inventory_only or len(args) == 4 and (recovering or args[0] == "--reviewed") and re.fullmatch(GUEST, args[1]),
           "Use --inventory-only, --reviewed GUEST BUILD_RECEIPT REVIEW_SHA256, or --recover-reviewed-registration with those arguments")
    storage = c.ROOT / "validation/raw/storage"
    label = "picker-adapter-selected-settings-export-" + uuid4().hex[:12]
    raw = storage / label
    guest = "inventory-only" if inventory_only else args[1]
    ns = c.load_allocator(c.ROOT, guest, raw, "pristinepage-selected-export-" + os.environ["OPENCODE_SESSION_ID"])

    if inventory_only:
        raw.mkdir()
        pool = read_pool_before_admission(ns, c.run_type(ns), raw, label)
        print(json.dumps(pool))
        return

    receipt, review_hash = Path(args[2]), args[3]
    seal = storage / (RECOVERY_REVIEW if recovering else REVIEW)
    c.need(0 < receipt.stat().st_size <= 65536 and 0 < seal.stat().st_size <= 8192,
           "No exact independently reviewed Selected Export pair")
    candidate = receipt.read_bytes()
    review = require_review_envelope(seal.read_bytes(), review_hash)
    expected_hash = c.sha256(candidate).hexdigest()
    source = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(set(review) == {"source", "harness", "receiptSha256", "sha256", "target"} and review["harness"] == source and
           re.fullmatch(r"[a-f0-9]{40}", review["source"]) and review["receiptSha256"] == expected_hash and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain", "--untracked-files=all"]) and
           set(subprocess.check_output(["git", "ls-tree", "-r", "--name-only", source, "--", *HARNESS], text=True).splitlines()) == set(HARNESS) and
           subprocess.run(["git", "--no-optional-locks", "diff", "--quiet", review["source"], source, "--", ".",
                           ":(exclude)docs", ":(exclude)validation"], check=False).returncode == 0,
           "The clean checkout or build differs from its independent review")
    pair = review["sha256"]
    c.need(set(pair) == {c.APP, c.TEST} and all(re.fullmatch(HEX, value) for value in pair.values()), "Invalid exact package identities")
    require_build_receipt(candidate, review["source"], pair)
    mode = review["target"]["mode"]
    c.need(mode == "registration-recovery" if recovering else mode in ("fresh", "released"), "Unknown Selected Export target mode")
    floor = 13 if mode == "released" else 16
    admission = RECOVERY if recovering else ADMISSION
    spends = [storage / f"settings-retry-spent-{token}.json" for token in (admission, WRITER)]
    volumes = c.ROOT, ns["CONSOLE"].parent / "vms"
    if recovering:
        prior, pool, before_add, add_status = require_recovery_evidence(storage, ns["CONSOLE"], guest, review)
        built = {package: prior / f"{package}.apk" for package in pair}
        inventory_prefix = prior.name
    else:
        built = {c.APP: c.ROOT / "app/build/outputs/apk/debug/app-debug.apk",
                 c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}

    require_capacity(volumes, spends, floor, extra=sum(path.stat().st_size for path in built.values()))
    raw.mkdir()
    if not recovering:
        pool = read_pool_before_admission(ns, c.run_type(ns), raw, label)
        inventory_prefix = pool.pop("inventoryPrefix")
        require_reviewed_target(review["target"], guest, pool)
    proof, sealed = {}, {}
    for package, apk in built.items():
        retained = raw / f"{package}.apk"
        with apk.open("rb") as origin, retained.open("xb") as copy:
            shutil.copyfileobj(origin, copy)
        proof[package] = c.exact_apk(retained, pair[package], c.ROOT / "validation/raw/providers/ocr-app-standard-full", package == c.TEST)
        sealed[package] = retained, pair[package]
    c.require_independent_manifests(proof.values())
    source_folder, destination = ("PristinePage-tree-" + uuid4().hex[:12] for _ in range(2))
    fixture = raw / "synthetic-selected-source"
    inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
    write_inputs(raw, label, dict(review=review, reviewSha256=review_hash, pool=pool, inventoryPrefix=inventory_prefix, proof=proof,
                                 source=source_folder, destination=destination, fixture=inventory))

    def before_claim(generation):
        require_capacity(volumes, spends, floor)
        spent = dict(guest=guest, generation=generation, receiptSha256=expected_hash, reviewSha256=review_hash, mode=mode)
        if recovering:
            spent["priorGeneration"] = review["target"]["generation"]
        c.spend_settings_retry(storage, admission, spent)

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage Selected Settings Export",
                          fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3, 4), admit_released=require_local_transport,
                          before_claim=before_claim)):
        check_initial_inventory = True
        writer_may_be_active = False

        def inventory(self):
            rows = super().inventory()
            if self.check_initial_inventory and not recovering:
                # The allocator's first inventory is inside its existing lock and precedes any guest mutation.
                require_capacity(volumes, spends, floor)
                require_reviewed_target(review["target"], guest, snapshot_pool(ns, rows))
                self.check_initial_inventory = False
            return rows

        def command(self, command, **options):
            if recovering:
                c.need(tuple(map(str, command[:2])) != (str(ns["CONSOLE"]), "add"), "The spent Selected Export add must not replay")
            return super().command(command, **options)

        def owned_provision(self, rows, generation, console):
            c.need(recovering and generation == review["target"]["generation"] and
                   snapshot_pool(ns, before_add, prior_generation=pool["generation"]) == pool,
                   "The spent Selected Export generation or other pool ownership changed")
            index = require_recovered_registration(before_add, rows, guest, add_status, console.parent, review["target"]["registrationFiles"])
            owned = super().owned_provision(rows, generation, console)
            c.need(owned["index"] == index, "The reviewed stopped registration changed during allocator recovery")
            return owned

        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    run = Run(label, None, 0)
    fresh = mode == "fresh"
    try:
        recovered_generation = review["target"]["generation"] if recovering else None
        c.wait_for_allocator(run, lambda: run.prepare(fresh, recovered_generation, fresh or recovering), before_claim=True)

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28, "The reviewed Selected Files witness requires API 28")

        def adb(*argv, **options):
            return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

        current()
        c.require_selected_cold_process(adb, None)
        require_idle_installer(adb)
        require_package_baseline(adb)
        install_exact_absent_pair(adb, run.installed_hash, sealed, current)
        c.need(set(adb("shell", "run-as", c.APP, "ls", "-A", "-1", ".").splitlines()) <= {"cache", "code_cache"},
               "The exact installed app retained private state before first launch")
        c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() ==
               f"instrumentation:{c.RUNNER} (target={c.APP})" and not c.read_app_persisted_grants(adb, with_created=True),
               "The first-use app or exact test registration is not clean")
        operation = exercise_on_installed_pair(run, adb, current, storage, fixture, inventory, source_folder, destination)
        current()
        c.need(all(run.installed_hash(package) == expected for package, expected in pair.items()),
               "The exact Selected Export package pair changed during the witness")
        outcome = run.path("selected-export-outcome.json")
        run.save(run.path("selected-export-admission-result.json"),
                 dict(generation=run.generation, operation=operation, installedSha256=pair, outcomeSha256=c.sha(outcome)), durable=True)
    finally:
        # An unproved writer is still an active consumer. Keep the exclusive claim and its exact process identities.
        if run.claimed and not run.writer_may_be_active:
            c.close_owned(run)
    print("Verified Selected Settings Export and allocator release; do not replay the writer.")


if __name__ == "__main__":
    main(sys.argv[1:])
