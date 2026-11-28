"""One ordinary Settings Move of fresh synthetic Default data into a populated Files library."""
from contextlib import closing
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
from uuid import uuid4

from default_populated_move_readback import (CASE, ISOLATED_ORIGINAL, checks as c, default_populated_move_command,
    observe_default_move_attempt, verify_default_move_scan_history, verify_default_populated_move)
from make_library_folder_picker_fixture import GENERATION, synthetic_scan
from run_default_settings_import_ldplayer import is_exact_fresh_allocation, snapshot_pool, write_inputs
from run_isolated_default_move_recovery_ldplayer import observe_destination, record_failed_destination
from run_isolated_selected_import_recovery_ldplayer import last_event, package_starts, require_instrumentation_start
from run_selected_recipe_death_ldplayer import (await_writer_exit_with_evidence, ensure_guest_documents,
    install_exact_absent_pair, require_guest_documents, require_idle_installer, require_released_slot)


PURPOSE = "pristinepage-library-default-move"
REVIEW = "ordinary-default-populated-move-review.json"
PROVISION = "ordinary-default-populated-move-provision-v1"
WRITE = "ordinary-default-populated-move-settings-v1"
GUEST = r"agent-pristinepage-tree-[0-9a-f]{12}"
APK_RUN = r"picker-adapter-selected-settings-export-[0-9a-f]{12}"
HEX = r"[0-9a-f]{64}"


def require_fresh_pool(guest, current, reviewed):
    c.need(re.fullmatch(GUEST, guest) and current == reviewed and
           not any(row["name"] == guest for row in current["guests"]),
           "The reviewed fresh Default Move pool or unoccupied registration changed")


def copy_closed_private_catalog(target, path, destination, proof):
    extent, digest = proof
    # exec-out preserves binary bytes and head caps the pipe even if the file is substituted.
    with destination.open("xb") as output:
        observed = subprocess.run([*target, "exec-out", "run-as", c.APP, "head", "-c", str(extent + 1), path],
                                  stdout=output, stderr=subprocess.PIPE, timeout=20, check=True)
    c.need(not observed.stderr and destination.stat().st_size == extent and c.sha(destination) == digest,
           "The closed private source copy does not match the anchored catalog")


def require_fresh_default(adb):
    forbidden = ("files/library-settings", "files/store", "databases/pristinepage.db",
                 "files/library-default-populated-move-v1", "files/library-default-import-native-seed-spent")
    script = " && ".join(f"test ! -e {path} && test ! -L {path}" for path in forbidden)
    c.need(adb("shell", f"run-as {c.APP} sh -c '{script} && printf fresh-default'").strip() == "fresh-default",
           "The installed app already has Default data, an active selection, or a prior seed")


def observe_success(run, adb, private, target, boot, folder, inventory, before, fixture):
    after = observe_destination(adb, folder, inventory, before=before)
    payload = after["payload"]
    operation = payload["operation"]
    path = payload["catalog"].rsplit("/", 2)[0]
    prior, child = before["marker"], f"generations/{operation}.complete"
    proof = after["proofs"]
    marker, marker_proof = c.read_stable_move_leaf(lambda *args: adb("shell", *args), f"{path}/{child}", 256)
    c.need(marker_proof == proof[child], "The exact external child changed")
    added = {leaf: (int(node["node"][2]), node["sha256"]) for leaf, node in proof.items() if leaf not in inventory}
    candidate = (payload["extent"], payload["sha256"])
    private_attempt = observe_default_move_attempt(private, operation, added, candidate)

    settings = "files/library-settings"
    old_pointer = f"files/library-default-populated-move-witness-{folder}"
    roots = {old_pointer: 320, f"{settings}/default-origin": 320, f"{settings}/active-library": 320,
             f"{settings}/folder-grants/{operation}": 4352, f"{settings}/folder-verifications/{operation}-{operation}": 256}
    observed = {leaf: c.read_stable_move_leaf(private, leaf, bound) for leaf, bound in roots.items()}
    pointer_before, pointer_after = (observed[leaf][0] for leaf in (old_pointer, f"{settings}/active-library"))
    grant = observed[f"{settings}/folder-grants/{operation}"][0]
    tree = sealed_tree(grant)
    c.need(observed[f"{settings}/default-origin"][0] == pointer_before and
           observed[f"{settings}/folder-verifications/{operation}-{operation}"][0] == marker and
           private_attempt["intent"].splitlines()[4:9] == grant.splitlines(),
           "The exact Default origin, selected grant or generation verification differs")
    verify_default_populated_move(before_pointer=pointer_before, after_pointer=pointer_after, destination=path, tree=tree,
        boot=boot, operation=operation, predecessor_marker=prior, child_marker=marker,
        **{key: private_attempt[key] for key in ("source_catalog", "intent", "completion", "acknowledgment")})

    def require_grant():
        grants = c.read_app_persisted_grants(adb, with_created=True)
        c.need(len(grants) == 1 and grants[0][:4] == (tree, True, "com.android.externalstorage", 3),
               "The adopted destination is not the only exact writable grant")
        return grants

    grants = require_grant()
    source = run.path("default-move-source.sqlite")
    merged = run.path("default-move-child.sqlite")
    prior_catalog = fixture / "catalogs" / f"{GENERATION}.sqlite"
    copy_closed_private_catalog(target, f"files/library-default-populated-move-v1/{operation}/source.sqlite",
                                source, private_attempt["source_catalog"])
    adb("pull", payload["catalog"], merged, timeout=25)
    c.need((merged.stat().st_size, c.sha(merged)) == candidate and
           c.sha(prior_catalog) == inventory[f"catalogs/{GENERATION}.sqlite"], "The exact Move catalogs changed during delivery")
    originals = {leaf.removeprefix("objects/"): int(node["node"][2]) for leaf, node in proof.items()
                 if leaf.startswith("objects/") and leaf.removeprefix("objects/") == node["sha256"]}
    predecessor_original, predecessor_bytes, _ = synthetic_scan()
    expected = dict((ISOLATED_ORIGINAL, (predecessor_original, len(predecessor_bytes))))
    verify_default_move_scan_history(source, prior_catalog, merged, originals)
    c.need(originals == expected, "The closed Move did not preserve the two exact synthetic originals")
    with closing(sqlite3.connect(source.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        (blob,), = db.execute("SELECT sourceBlobId FROM SourceBlob LIMIT 2").fetchall()
    c.need(re.fullmatch(c.UUID_TEXT, blob), "Invalid Default original identity")
    original = f"files/store/sources/{blob}/original.bin"
    _, original_proof = c.read_stable_move_leaf(private, original, 81, text=False)
    c.need((original_proof["sha256"], int(original_proof["node"][2])) == ISOLATED_ORIGINAL,
           "The exact old Default original is not retained")
    canonical = private("readlink", "-f", "files/store").strip()
    c.need(canonical in {f"/data/{parent}/{c.APP}/files/store" for parent in ("user/0", "data")},
           "The canonical Default storage path is not independently established")
    store_node = re.fullmatch(r"directory:([0-9]+):([1-9][0-9]*)", private("stat", "-c", "%F:%d:%i", "files/store").strip())
    db_node = re.fullmatch(r"regular file:([0-9]+):([1-9][0-9]*)",
                           private("stat", "-c", "%F:%d:%i", "databases/pristinepage.db").strip())
    c.need(store_node is not None and db_node is not None, "The retained Default physical storage is not identified")
    dev, inode = store_node.groups()
    store_key = c.sha256(f"{dev}\n{inode}\n{canonical}".encode("ascii")).hexdigest()
    dev, inode = db_node.groups()
    source_key = c.sha256(f"pristinepage-default-move-source-v1\n{store_key}\n{dev}\n{inode}\n".encode("ascii")).hexdigest()
    c.need(private_attempt["intent"].splitlines()[11] == source_key,
           "The Default Move intent is not bound to the retained Default root and database")
    for catalog, expected_proof in ((source, private_attempt["source_catalog"]), (merged, candidate)):
        result = subprocess.run([shutil.which("sqlite3"), "-batch", "-bail", "-readonly", catalog,
                                 "PRAGMA integrity_check; PRAGMA foreign_key_check;"], capture_output=True, text=True,
                                check=True, timeout=15)
        c.need(result.stdout.splitlines() == ["ok"] and not result.stderr and
               (catalog.stat().st_size, c.sha(catalog)) == expected_proof, "The closed Move catalog changed or failed SQLite checks")
    c.need(observe_default_move_attempt(private, operation, added, candidate) == private_attempt and require_grant() == grants and
           observe_destination(adb, folder, inventory, before=before) == after and
           all(c.read_stable_move_leaf(private, leaf, bound, text=False)[1] == observed[leaf][1] for leaf, bound in roots.items()) and
           c.read_stable_move_leaf(private, original, 81, text=False)[1] == original_proof and
           private("readlink", "-f", "files/store").strip() == canonical and
           private("stat", "-c", "%F:%d:%i", "files/store").strip() == store_node[0] and
           private("stat", "-c", "%F:%d:%i", "databases/pristinepage.db").strip() == db_node[0] and
           private("ls", "-A", "-1", "files/library-working-scratch").splitlines() == [],
           "The rechecked Default Move evidence or private scratch changed")
    return dict(operation=operation, pointer=pointer_after, grants=grants, original=original_proof, private=private_attempt,
                publication=after, replayPermitted=False)


def sealed_tree(grant):
    fields = grant.splitlines()
    c.need(len(fields) == 5 and fields[0] == "pristinepage-library-grant-v1", "Invalid private Move grant")
    return fields[3]


def main(args):
    c.need(__debug__ and not args and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES),
           "Use only the exact reviewed local ordinary Default Move admission")
    storage = c.ROOT / "validation/raw/storage"
    seal = storage / REVIEW
    c.need(0 < seal.stat().st_size <= 16384 and shutil.which("sqlite3"), "Missing the reviewed admission or SQLite reader")
    review = json.loads(seal.read_bytes())
    guest, apk_run, source, pair = (review[k] for k in ("guest", "apkRun", "source", "sha256"))
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    c.need(head == review["harness"] and re.fullmatch(GUEST, guest) and re.fullmatch(APK_RUN, apk_run) and
           re.fullmatch(r"[0-9a-f]{40}", source) and not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]),
           "The exact reviewed harness, APK source or synthetic guest changed")
    changes = subprocess.check_output(["git", "diff", "--name-only", source, head, "--", *c.INPUTS], text=True).splitlines()
    c.need(set(changes) <= {"app/src/androidTest/kotlin/app/pristinepage/LibraryFolderFilesJourneyTest.kt"} and
           set(pair) == {c.APP, c.TEST} and all(re.fullmatch(HEX, value) for value in pair.values()), "Production APK inputs changed")
    artifacts = {name: (storage / apk_run / f"{name}.apk", digest) for name, digest in pair.items()}
    proof = {name: c.exact_apk(apk, digest, c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
             for name, (apk, digest) in artifacts.items()}
    c.require_independent_manifests(proof.values())
    label = "picker-adapter-ordinary-default-move-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, guest, raw, "pristinepage-default-move-" + os.environ["OPENCODE_SESSION_ID"])
    spends = [storage / f"settings-retry-spent-{key}.json" for key in (PROVISION, WRITE)]

    def resources():
        c.need(not any(p.exists() for p in spends) and
               min(shutil.disk_usage(path).free for path in (c.ROOT, ns["CONSOLE"].parent / "vms")) >= 16 * 1024**3,
               "Ordinary Default Move admission is spent or the fresh disk floor is unavailable")

    class Run(c.run_type(ns, purpose=PURPOSE, operation="PristinePage ordinary Default Settings Move",
                         fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3))):
        writer_may_be_active = False
        before_registration = True

        def inventory(self):
            rows = super().inventory()
            if self.before_registration:
                resources()
                require_fresh_pool(guest, snapshot_pool(ns, rows), review["pool"])
                self.before_registration = False
            return rows

        def command(self, command, **kw):
            if is_exact_fresh_allocation(command, ns["CONSOLE"], guest):
                c.spend_settings_retry(storage, PROVISION, dict(guest=guest, generation=self.generation, artifacts=pair))
            return super().command(command, **kw)

    require_released_slot(ns["COORD"])
    resources()
    raw.mkdir()
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    fixture = raw / "synthetic-predecessor"
    inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
    write_inputs(raw, label, dict(review=review, sdkProof=proof, folder=folder, inventory=inventory))
    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(True, None, True), before_claim=True)
        target = (ns["ADB"], "-s", run.serial)

        def adb(*argv, **kw):
            return run.command([*target, *argv], **kw)

        def private(*argv):
            return adb("shell", "run-as", c.APP, *argv)

        boot = adb("shell", "settings", "get", "global", "boot_count").strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", boot) and int(boot) < 2**31, "The fresh Android boot is unavailable")

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28 and adb("shell", "settings", "get", "global", "boot_count").strip() == boot,
                   "The admitted API 28 boot changed")

        current()
        require_idle_installer(adb)
        anchor = last_event(adb)
        install_exact_absent_pair(adb, run.installed_hash, artifacts, current)
        c.require_selected_cold_process(adb, None)
        c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})" and
               c.read_app_persisted_grants(adb) == (), "Require the checked runner and a grant-free synthetic app")
        require_fresh_default(adb)
        documents = ensure_guest_documents(adb)
        parent = f"/sdcard/Documents/{folder}"
        left, _ = c.independent_fixture_children(folder)
        current()
        c.need(require_guest_documents(adb) == documents, "The admitted Documents parent changed")
        adb("shell", "mkdir", parent)
        c.stage_synthetic_files(adb, fixture, f"{parent}/{left}", inventory)
        before = observe_destination(adb, folder, inventory)
        run.save(run.path("ordinary-move-before.json"), before, durable=True)
        current()
        c.need(require_guest_documents(adb) == documents and c.read_app_persisted_grants(adb) == () and
               observe_destination(adb, folder, inventory) == before and not package_starts(adb, anchor),
               "The fresh Default Move baseline changed")
        require_fresh_default(adb)
        c.require_selected_cold_process(adb, None)
        current()
        c.spend_settings_retry(storage, WRITE, dict(guest=guest, generation=run.generation, folder=folder, boot=boot))
        run.writer_may_be_active = True
        output = adb(*default_populated_move_command(folder, GENERATION), timeout=260, allowed=(0, 1))
        run.path("ordinary-move-instrumentation.txt").write_text(output, encoding="utf8")
        result = c.read_results(output, (CASE,))
        c.need(result in (([CASE], []), ([], [CASE])), "The exact Settings Move terminal result is uncertain; retain the claim")
        current()
        starts = package_starts(adb, anchor)
        pid = str(require_instrumentation_start([row for row in starts if f",{c.TEST}," not in row]))
        await_writer_exit_with_evidence(run, adb, pid, current, "ordinary-move-process-refusal.json")
        current()
        c.need(package_starts(adb, anchor) == starts, "A scoped app process restarted before exact terminal readback")
        run.save(run.path("ordinary-move-package-starts.json"), dict(starts=starts, writerPid=pid, boot=boot), durable=True)
        run.writer_may_be_active = False
        if result == ([], [CASE]):
            record_failed_destination(run, adb, current, folder, inventory, before)
            raise RuntimeError("The one-shot ordinary Default Move failed; do not replay")
        c.need(require_guest_documents(adb) == documents, "The admitted Documents parent changed after Move")
        observed = observe_success(run, adb, private, target, int(boot), folder, inventory, before, fixture)
        current()
        c.need({name: run.installed_hash(name) for name in pair} == pair, "The installed package pair changed")
        run.save(run.path("ordinary-move-outcome.json"), observed, durable=True)
    finally:
        if run.claimed and not run.writer_may_be_active:
            c.close_owned(run)
    print("Verified one ordinary Default Settings Move into a populated Files library; old Default original retained.")


if __name__ == "__main__":
    main(sys.argv[1:])
