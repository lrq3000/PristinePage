"""Verify a real populated Default Settings Import on a separately admitted, fresh synthetic LDPlayer guest."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from run_selected_recipe_death_ldplayer import (
    c, ensure_guest_documents, install_exact_absent_pair, require_build_receipt, require_guest_documents,
    require_idle_installer, require_released_slot,
)
from run_local_ocr_guest import inspect_fresh_registration


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsCopiesIntoTheExistingDefaultRoomStoreWithoutSwitchingOrWritingTheSource"
PURPOSE = "pristinepage-library-default-import"
REVIEW = "default-settings-import-native-review.json"
SPEND = "default-settings-import-populated-fresh-v1"
PROVISION = "default-settings-import-fresh-allocation-v1"
PROVISION_RECOVERY = "default-settings-import-registration-recovery-v1"
REFUSED_RUN = "picker-adapter-default-folder-import-b4a845e1a0a8"
REFUSED_GENERATION = "fae50055-b97c-4c83-b856-bded9db11702"
REFUSED_TRACE = "144f85d7292fd0ebb3d9fe3a681355e4c92ec0e096e69bc34a8f04acc815aa85"
REFUSED_INPUT = "6d48b53236f99a130dfd0196f16c2abb413623830144acd3a10bf7e04cf5c253"
REFUSED_SPEND = "724e12d8e3dfb4825b317991b6f14364cbac92183d3b45ba3cc7d89dc0cf82cf"
REFUSED_GUEST = "agent-pristinepage-tree-5238305e4c13"


def default_import_command(folder, digest, extent):
    c.independent_fixture_children(folder)
    if not re.fullmatch(r"[a-f0-9]{64}", digest) or type(extent) is not int or not 1 <= extent <= 100 * 1024 * 1024:
        raise ValueError("Require an exact synthetic Files original")
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
            "-e", "libraryFixtureFolder", folder, "-e", "libraryFixtureOriginal", digest,
            "-e", "libraryFixtureOriginalBytes", str(extent), "-e", "libraryDefaultImportFreshSeed", "1", c.RUNNER)


def observe_source(adb, folder, inventory):
    name, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    root = f"{parent}/{name}"

    def identities():
        result = {}
        for leaf in (".", "catalogs", "generations", "objects", *sorted(inventory)):
            kind = "regular file" if leaf in inventory else "directory"
            path = root if leaf == "." else f"{root}/{leaf}"
            value = adb("shell", "stat", "-c", "%F:%d:%i", path).strip()
            c.need(re.fullmatch(rf"{kind}:[0-9]+:[1-9][0-9]*", value), "The exact synthetic source node is unavailable")
            result[leaf] = value
        return result

    c.need(adb("shell", "ls", "-A", "-1", parent).splitlines() == [name], "The synthetic source has unexpected siblings")
    before = identities()
    c.verify_unchanged_settings_destination(adb, root, inventory)
    c.need(identities() == before and adb("shell", "ls", "-A", "-1", parent).splitlines() == [name],
           "The synthetic source changed during independent verification")
    return before


def is_exact_fresh_allocation(command, console, guest):
    return tuple(map(str, command)) == (str(console), "add", "--name", guest)


def require_exact_stopped_registration(before, after, guest, add_exit):
    c.need(add_exit == 4 and len(after) == len(before) + 1 and
           sorted(before) == sorted(row for row in after if row[1] != guest), "The exact original registration inventory changed")
    new = [row for row in after if row[1] == guest]
    c.need(len(new) == 1 and new[0][4:7] == ["0", "-1", "-1"] and
           new[0][0] == "4" and all(row[0] != "4" for row in before), "The exact fresh registration is not stopped or no longer unique")
    return int(new[0][0])


def prior_creation_refusal(storage, console, guest, digest, review):
    retained = storage / REFUSED_RUN
    spend = storage / f"settings-retry-spent-{PROVISION}.json"
    trace = retained / f"{REFUSED_RUN}-commands.jsonl"
    inputs = retained / f"{REFUSED_RUN}-artifacts.json"
    c.need(guest == REFUSED_GUEST and c.sha(trace) == REFUSED_TRACE and c.sha(inputs) == REFUSED_INPUT and c.sha(spend) == REFUSED_SPEND,
           "Require the exact retained registration refusal and provision spend")
    pinned = json.loads(inputs.read_bytes())
    c.need(pinned["review"] == review and json.loads(spend.read_bytes()) ==
           dict(guest=guest, generation=REFUSED_GENERATION, receiptSha256=digest), "The spent registration does not bind this receipt")
    rows = [json.loads(line) for line in trace.read_text("utf8").splitlines()]
    c.need(len(rows) == 4 and rows[0]["argv"] == [str(console), "list2"] and rows[0]["exit"] == 0 and
           is_exact_fresh_allocation(rows[-1]["argv"], console, guest) and rows[-1]["exit"] == 4 and
           not rows[-1]["stdout"] and not rows[-1]["stderr"], "The retained refusal did not stop before configuration, launch and Android")
    before = [line.split(",") for line in rows[0]["stdout"].splitlines()]
    return retained, pinned["pool"], before, rows[-1]["exit"]


def fresh_allocator(ns):
    # LDPlayer emitted 3 after successful registration before. The shared allocator still proves the exact new stopped guest and its disks, and never repeats add.
    return c.run_type(ns, purpose=PURPOSE, operation="PristinePage populated Default Import",
                      fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3))


def snapshot_pool(ns, rows, *, prior_generation=None):
    coordinator = ns["COORD"]
    if prior_generation is None:
        require_released_slot(coordinator)
        prior_generation = json.loads((coordinator / "allocation-owner.json").read_bytes()).get("generation", "")
    c.need(re.fullmatch(c.UUID_TEXT, prior_generation), "The shared slot has no exact release generation")
    official = {row[1]: row for row in rows}
    c.need(len(official) == len(rows), "LDPlayer inventory has duplicate names")
    snapshot = []
    for name, row in sorted(official.items()):
        record_path = coordinator / f"{name}.json" if re.fullmatch(r"[a-zA-Z0-9_.-]{1,100}", name) else None
        record = json.loads(record_path.read_bytes()) if record_path is not None and record_path.is_file() else {}
        keys = ("installation", "index", "api", "purpose", "state", "generation", "owner", "shutdown_verified",
                "keep_running", "handoff_to", "radio_recovery_required", "shutdown_processes")
        snapshot.append(dict(index=int(row[0]), name=name, androidStarted=int(row[4]), playerPid=int(row[5]), vmPid=int(row[6]),
                             release={key: record.get(key) for key in keys}))
    digest = sha256(json.dumps(snapshot, separators=(",", ":"), sort_keys=True, ensure_ascii=True).encode("ascii")).hexdigest()
    return {"generation": prior_generation, "sha256": digest, "guests": snapshot}


def write_inputs(raw, prefix, inputs):
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="utf-8") as file:
        json.dump(inputs, file)
        file.flush()
        os.fsync(file.fileno())


def read_pool_before_admission(ns, base, raw, label):
    # The real run needs its own untouched transcript at construction. Route list2 through an independent prefix.
    prefix = label + "-inventory"
    write_inputs(raw, prefix, {"inventoryOnly": True})
    probe = base(prefix, None, 0)
    return dict(snapshot_pool(ns, probe.inventory()), inventoryPrefix=prefix)


def verified_artifacts(receipt, digest, review, guest, pool, *, retained_build=False):
    c.need(len(receipt) <= 65536 and re.fullmatch(r"[a-f0-9]{64}", digest) and sha256(receipt).hexdigest() == digest,
           "The exact Default Import build receipt changed")
    source = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]), "Require the clean reviewed source")
    if retained_build:
        old = review["source"]
        c.need(re.fullmatch(r"[a-f0-9]{40}", old), "Invalid retained build source")
        c.need(subprocess.run(["git", "merge-base", "--is-ancestor", old, source]).returncode == 0,
               "The recovery driver must descend from the exact reviewed APK tree")
        modified = subprocess.check_output(["git", "diff", "--name-only", old, source], text=True).splitlines()
        c.need(set(modified) <= {"validation/storage/run_default_settings_import_ldplayer.py",
                                 "validation/storage/test_default_settings_import_journey.py"}, "Only the recovery driver may differ from the admitted build")
        source = old
    c.need(set(review) == {"source", "receiptSha256", "sha256", "reuse"} and review["source"] == source
           and review["receiptSha256"] == digest and set(review["sha256"]) == {c.APP, c.TEST}, "No exact independent build review")
    reuse = review["reuse"]
    dispositions = reuse.get("dispositions")
    c.need(reuse == dict(decision="no-compatible-released-guest", guest=guest, releasedGeneration=pool["generation"],
           poolSha256=pool["sha256"], dispositions=dispositions) and isinstance(dispositions, dict) and
           set(dispositions) == {entry["name"] for entry in pool["guests"]} and
           all(isinstance(reason, str) and 8 <= len(reason) <= 400 for reason in dispositions.values()),
           "The reviewed reuse-first disposition of the exact pool changed")
    c.need(all(re.fullmatch(r"[a-f0-9]{64}", value) for value in review["sha256"].values()), "Malformed APK identities")
    require_build_receipt(receipt, source, review["sha256"])
    return source, review["sha256"]


def main(args):
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned checkout and the existing local ADB transport")
    inventory_only = args == ["--inventory-only"]
    recovering = len(args) == 4 and args[0] == "--recover-reviewed-registration"
    c.need(inventory_only or recovering or len(args) == 4 and args[0] == "--fresh-reviewed",
           "Use --inventory-only, --fresh-reviewed GUEST RECEIPT SHA256, or the exact reviewed registration recovery")
    storage = c.ROOT / "validation/raw/storage"
    guest = "inventory-only" if inventory_only else args[1]
    c.need(inventory_only or re.fullmatch(r"agent-pristinepage-tree-[a-f0-9]{12}", guest), "Require the exact reviewed fresh guest name")
    label = "picker-adapter-default-folder-import-" + uuid4().hex[:12]
    raw = storage / label
    raw.mkdir()
    ns = c.load_allocator(c.ROOT, guest, raw, "pristinepage-default-import-" + os.environ["OPENCODE_SESSION_ID"])
    base = fresh_allocator(ns)
    if inventory_only:
        print(json.dumps(read_pool_before_admission(ns, base, raw, label)))
        return
    build, digest = Path(args[2]), args[3]
    seal = storage / REVIEW
    c.need(seal.is_file() and 0 < seal.stat().st_size <= 4096 and 0 < build.stat().st_size <= 65536, "Missing exact independent review inputs")
    review = json.loads(seal.read_bytes())
    if recovering:
        retained, original_pool, before_add, add_exit = prior_creation_refusal(storage, ns["CONSOLE"], guest, digest, review)
        inventory_prefix = REFUSED_RUN
    else:
        original_pool = read_pool_before_admission(ns, base, raw, label)
        inventory_prefix = original_pool.pop("inventoryPrefix")
    source, pair = verified_artifacts(build.read_bytes(), digest, review, guest, original_pool, retained_build=recovering)
    spends = tuple(storage / f"settings-retry-spent-{token}.json"
                   for token in (PROVISION_RECOVERY if recovering else PROVISION, SPEND))
    c.need(not any(path.exists() for path in spends), "The Default Import witness or its allocation step is already spent")
    built = {c.APP: c.ROOT / "app/build/outputs/apk/debug/app-debug.apk",
             c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}
    def require_disk(extra=0):
        c.need(min(shutil.disk_usage(path).free for path in (c.ROOT, ns["CONSOLE"].parent / "vms")) >=
               16 * 1024**3 + extra, "Not enough room for the exact fresh test and retained pair")
    require_disk(0 if recovering else sum(path.stat().st_size for path in built.values()))
    artifacts, proof = {}, {}
    for package, path in built.items():
        target = (retained if recovering else raw) / f"{package}.apk"
        if not recovering:
            with path.open("rb") as old, target.open("xb") as copied:
                shutil.copyfileobj(old, copied)
        proof[package] = c.exact_apk(target, pair[package], c.ROOT / "validation/raw/providers/ocr-app-standard-full", package == c.TEST)
        artifacts[package] = (target, pair[package])
    c.require_independent_manifests(proof.values())
    write_inputs(raw, label, dict(review=review, pool=original_pool, inventoryPrefix=inventory_prefix, source=source, proof=proof))

    class Run(base):
        def __init__(self):
            super().__init__(label, None, 0)
            self.check_fresh_pool = True

        def inventory(self):
            rows = super().inventory()
            if self.check_fresh_pool and not recovering:
                # First inventory inside prepare is after acquisition of the existing allocator's lock.
                c.need(snapshot_pool(ns, rows) == original_pool and
                       all(row[1] != guest for row in rows) and not any(path.exists() for path in spends),
                       "Fresh guest or its reviewed pool admission changed")
                self.check_fresh_pool = False
            return rows

        def command(self, command, **options):
            if recovering:
                c.need(tuple(map(str, command[:2])) != (str(ns["CONSOLE"]), "add"),
                       "The already-spent LDPlayer add must never replay")
            if is_exact_fresh_allocation(command, ns["CONSOLE"], guest):
                c.spend_settings_retry(storage, PROVISION, dict(guest=guest, generation=self.generation, receiptSha256=digest))
            return super().command(command, **options)

        def owned_provision(self, rows, generation, console):
            c.need(recovering and generation == REFUSED_GENERATION and not any(path.exists() for path in spends),
                   "The exact registration recovery is spent or no longer current")
            index = require_exact_stopped_registration(before_add, rows, guest, add_exit)
            c.need(inspect_fresh_registration(before_add, rows, guest, console.parent) == index and
                   snapshot_pool(ns, before_add, prior_generation=original_pool["generation"]) == original_pool,
                   "The retained disks or reuse-first pool changed")
            config = console.parent / "vms/config" / f"leidian{index}.config"
            c.need(config.resolve(strict=True) == config and 0 < config.stat().st_size <= 64 * 1024,
                   "The stopped registration has no canonical configuration")
            fields = json.loads(config.read_bytes())
            c.need(fields.get("statusSettings.playerName") == guest and fields.get("basicSettings.adbDebug", 0) == 0,
                   "The initial stopped registration was configured outside this recovery")
            record = super().owned_provision(rows, generation, console)
            require_disk()
            c.spend_settings_retry(storage, PROVISION_RECOVERY, dict(guest=guest, priorGeneration=generation,
                                   generation=self.generation, receiptSha256=digest))
            return record

    run = Run()
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    fixture = raw / "synthetic-source"
    inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
    original, payload, _ = c.synthetic_scan()
    c.need((fixture / "objects" / original).read_bytes() == payload and inventory[f"objects/{original}"] == original,
           "The fixture differs from its independently expected original")
    try:
        c.wait_for_allocator(run, lambda: run.prepare(not recovering, REFUSED_GENERATION if recovering else None, True),
                             before_claim=True)

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned().get("api") == 28, "The reviewed fresh Files journey requires API 28")

        def adb(*argv, **options):
            return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

        current()
        require_idle_installer(adb)
        install_exact_absent_pair(adb, run.installed_hash, artifacts, current)
        c.require_selected_cold_process(adb, None)
        c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() ==
               f"instrumentation:{c.RUNNER} (target={c.APP})", "The reviewed runner did not register")
        documents = ensure_guest_documents(adb)
        grants = c.read_app_persisted_grants(adb, with_created=True)
        c.need(not grants, "Fresh Default must not hold retained grants")
        parent = f"/sdcard/Documents/{folder}"
        name, _ = c.independent_fixture_children(folder)
        current()
        c.need(require_guest_documents(adb) == documents, "Documents parent changed")
        adb("shell", "mkdir", parent)
        c.stage_synthetic_files(adb, fixture, f"{parent}/{name}", inventory)
        before = observe_source(adb, folder, inventory)
        run.save(run.path("source-before.json"), dict(folder=folder, original=original, extent=len(payload),
                 nodes=before, inventory=inventory, grants=grants), durable=True)
        current()
        c.require_selected_cold_process(adb, None)
        c.spend_settings_retry(storage, SPEND, dict(guest=guest, generation=run.generation, folder=folder, receiptSha256=digest))
        passed = False
        try:
            result = adb(*default_import_command(folder, original, len(payload)), timeout=205, allowed=(0, 1))
            run.path("instrumentation.txt").write_text(result, encoding="utf-8")
            passed = c.read_results(result, (CASE,)) == ([CASE], [])
        finally:
            current()
            observed = observe_source(adb, folder, inventory)
            after_grants = c.read_app_persisted_grants(adb, with_created=True)
            run.save(run.path("source-after.json"), dict(nodes=observed, grants=after_grants,
                     unchanged=observed == before and require_guest_documents(adb) == documents), durable=True)
        c.need(passed and observed == before and after_grants == grants and require_guest_documents(adb) == documents and
               all(run.installed_hash(pkg) == digest for pkg, digest in pair.items()),
               "The Default Import or its independent preservation check did not pass; do not replay")
        run.save(run.path("outcome.json"), dict(populatedDefaultImport=True, sourceUnchanged=True, exactGrantsRestored=True,
                 replayPermitted=False), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified actual populated Default Settings Import and unchanged Files source.")


if __name__ == "__main__":
    main(sys.argv[1:])
