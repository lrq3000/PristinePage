"""Qualify one isolated populated Default Move recovery on the already ACK-released APK pair."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from default_populated_move_readback import ISOLATED_CASE, ISOLATED_ORIGINAL, isolated_default_move_command, verify_isolated_default_move_history, verify_isolated_move_child
from make_library_folder_picker_fixture import GENERATION, synthetic_scan
from run_default_settings_import_ldplayer import write_inputs
from run_selected_recipe_death_ldplayer import GUEST_PURPOSE, require_guest_documents, require_local_transport, require_released_slot
from run_selected_settings_export_ack_ldplayer import CASE as ACK_CASE, WRITER_CASE, c, observe_retained_selected_export, preserved_json
from selected_settings_export_readback import HEX, observe_private_backup_attempt, run_selected_export_witness


ADMISSION = "isolated-default-populated-move-recovery-v1"


def observe_destination(adb, folder, inventory, *, before=None):
    left, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    root = f"{parent}/{left}"
    marker_leaf = f"generations/{GENERATION}.complete"
    error = "The exact isolated Default Move destination or predecessor changed"

    def guest(*args):
        return adb("shell", *args)

    def listing(path):
        return guest("ls", "-A", "-1", path).splitlines()

    def node(path):
        observed = guest("stat", "-c", "%F:%d:%i", path).strip()
        c.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", observed), error)
        return observed

    marker, marker_proof = c.read_stable_move_leaf(guest, f"{root}/{marker_leaf}", 256)
    c.need(marker_proof["sha256"] == inventory[marker_leaf] and listing(parent) == [left], error)
    expected = dict(inventory)
    extra = set()
    payload = None
    if before is not None:
        names = listing(f"{root}/generations")
        found = [name for name in names if name != f"{GENERATION}.complete"]
        c.need(len(found) == 1 and re.fullmatch(c.UUID_TEXT + r"\.complete", found[0]), error)
        new_leaf = f"generations/{found[0]}"
        new_marker, proof = c.read_stable_move_leaf(guest, f"{root}/{new_leaf}", 256)
        operation, length, digest = verify_isolated_move_child(marker, names, new_marker)
        child_catalog = f"catalogs/{operation}.sqlite"
        original_name, original_bytes = ISOLATED_ORIGINAL
        original = f"objects/{original_name}"
        c.need(original not in inventory, error)
        expected.update({new_leaf: proof["sha256"], child_catalog: digest, original: original_name})
        stage = f"merge-staging-{operation}"
        c.need(listing(f"{root}/{stage}") == [], error)
        extra.add(stage)
        payload = dict(operation=operation, catalog=f"{root}/{child_catalog}", extent=length, sha256=digest,
                       original=f"{root}/{original}", originalExtent=original_bytes)
    c.verify_unchanged_settings_destination(adb, root, expected, extra_names=extra)
    directories = {path: node(path) for path in (parent, root, *(f"{root}/{name}" for name in ("catalogs", "generations", "objects", *sorted(extra))))}
    c.need(len(set(directories.values())) == len(directories), error)
    proofs = {leaf: c.read_stable_move_leaf(guest, f"{root}/{leaf}", 2 * 1024 * 1024, text=False)[1] for leaf in expected}
    c.need(all(p["sha256"] == expected[leaf] for leaf, p in proofs.items()) and proofs[marker_leaf] == marker_proof, error)
    if before is not None:
        c.need(before["marker"] == marker and all(proofs.get(leaf) == p for leaf, p in before["proofs"].items()) and
               all(directories.get(path) == n for path, n in before["directories"].items()) and
               int(proofs[child_catalog]["node"][2]) == length and int(proofs[original]["node"][2]) == original_bytes, error)
    else:
        predecessor = c.parse_move_fixture_marker(marker)
        catalog = proofs[f"catalogs/{GENERATION}.sqlite"]
        c.need(predecessor[2] == GENERATION and predecessor[3] == "-" and
               int(predecessor[4]) == int(catalog["node"][2]) and predecessor[5] == catalog["sha256"], error)
    return dict(marker=marker, directories=directories, proofs=proofs, payload=payload)


def destination_snapshot(before):
    """Restore the typed stat tuples after JSON receipt persistence; compare every observed field."""
    return dict(before, proofs={leaf: dict(proof, node=tuple(proof["node"])) for leaf, proof in before["proofs"].items()})


def record_failed_destination(run, adb, current, folder, inventory, before):
    left, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    root = f"{parent}/{left}"
    result = dict(fixture=folder, terminalFailure=True, replayPermitted=False, state="partial-or-unverified", listings={})
    try:
        current()
        for path in (parent, root, *(f"{root}/{name}" for name in ("catalogs", "generations", "objects"))):
            # Bound provider-controlled filenames in diagnostics without interpreting them as paths or actions.
            result["listings"][path] = adb("shell", f"ls -A -1 {path} 2>&1 | head -c 8192", timeout=10)
        if any(len(value.encode("utf-8")) >= 8192 or len(value.splitlines()) > 16 for value in result["listings"].values()):
            return
        before = destination_snapshot(before)
        try:
            if observe_destination(adb, folder, inventory) == before:
                result["state"] = "unchanged"
        except (RuntimeError, AssertionError, subprocess.TimeoutExpired):
            try:
                result["observation"] = observe_destination(adb, folder, inventory, before=before)
                result["state"] = "published-child-observed"
            except (RuntimeError, AssertionError, subprocess.TimeoutExpired) as failure:
                result["readbackRefusal"] = type(failure).__name__
    finally:
        run.save(run.path("isolated-move-terminal-failure.json"), result, durable=True)


def main(args):
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES)
           and len(args) == 4 and re.fullmatch(r"picker-adapter-selected-settings-export-ack-[a-f0-9]{12}", args[0]) and
           re.fullmatch(HEX, args[1]) and re.fullmatch(r"picker-adapter-selected-settings-export-[a-f0-9]{12}", args[2]) and
           re.fullmatch(r"[a-f0-9]{40}", args[3]), "Require the exact ACK release, writer run, and reviewed recovery harness")
    storage = c.ROOT / "validation/raw/storage"
    acknowledged, writer = storage / args[0], storage / args[2]
    read_ack = c.settings_run_anchors(acknowledged, args[1])
    load = lambda anchor, name: json.loads(anchor(name))
    manifest = acknowledged / f"{acknowledged.name}-final-manifest.json"
    release = json.loads(manifest.read_bytes())
    claim, shutdown, ack_inputs, ack = (load(read_ack, name) for name in ("claim.json", "shutdown.json", "artifacts.json", "selected-ack-outcome.json"))
    read_writer = c.settings_run_anchors(writer, ack_inputs["previous"])
    inputs, outcome, baseline = (load(read_writer, name) for name in ("artifacts.json", "selected-export-outcome.json", "selected-export-before.json"))
    pair = inputs["review"]["sha256"]
    source = inputs["review"]["source"]
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip()
    changes = subprocess.check_output(["git", "diff", "--name-only", source, head, "--", ".", ":(exclude)docs", ":(exclude)validation"],
                                      text=True).splitlines()
    c.need(head == args[3] and not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain", "--untracked-files=all"]) and
           changes == ["app/src/androidTest/kotlin/app/pristinepage/LibraryFolderFilesJourneyTest.kt"] and
           set(pair) == {c.APP, c.TEST} and all(c.sha(writer / f"{name}.apk") == digest for name, digest in pair.items()) and
           pair == ack["installedSha256"] == ack_inputs["installedSha256"], "The reviewed driver or exact retained APK pair changed")
    c.need(ack["operation"] == outcome["operation"] == ack_inputs["operation"] and ack["replayPermitted"] is False and
           ack["providerReads"] == 0 and ack["providerMutations"] == [0, 0, 0] and ack["sourceAndDestinationUnchanged"] is True and
           claim["api"] == 28 and claim["generation"] == shutdown["generation"] == release["generation"] and
           claim["runtime_processes"] == shutdown["originalProcesses"] and shutdown["ownedShutdownVerified"] is True and
           shutdown["storageDeleted"] is False and c.read_results(read_ack("selected-ack-instrumentation.txt"), (ACK_CASE,)) == ([ACK_CASE], []) and
           c.read_results(read_writer("selected-export-instrumentation.txt"), (WRITER_CASE,)) == ([WRITER_CASE], []),
           "The exact Selected Export and private ACK release did not verify")
    label = "picker-adapter-isolated-default-move-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-isolated-default-move-" + os.environ["OPENCODE_SESSION_ID"])
    spend = storage / f"settings-retry-spent-{ADMISSION}.json"

    def admit(record):
        require_released_slot(ns["COORD"])
        c.need(not spend.exists() and min(shutil.disk_usage(path).free for path in (c.ROOT, ns["CONSOLE"].parent / "vms")) >= 13 * 1024**3,
               "Isolated Move recovery already spent or insufficient retained-guest capacity")
        c.verify_bound_recipe_release(claim, record, manifest, release["recordSnapshot"])
        require_local_transport(record)

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage isolated Default Move recovery", admit_released=admit)):
        writer_may_be_active = False

        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    admit(json.loads((ns["COORD"] / f"{claim['name']}.json").read_bytes()))
    raw.mkdir()
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    fixture = raw / "synthetic-predecessor"
    inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
    write_inputs(raw, label, dict(previous=args[1], export=ack_inputs["previous"], harness=head, installedSha256=pair,
                                  folder=folder, inventory=inventory, isolatedSameProcess=True))
    run = Run(label, None, 0)

    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28, "Wrong API for the isolated Files recovery")

        def adb(*argv, **options):
            return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

        def private(*argv):
            return adb("shell", "run-as", c.APP, *argv)

        def protected():
            observed = observe_retained_selected_export(adb, current, inputs, outcome, baseline)
            archived = f"files/library-backup-acknowledged/library-out-{ack['operation']}"
            c.need(preserved_json(observe_private_backup_attempt(private, archived)) == ack["attempt"] and
                   f"library-out-{ack['operation']}" not in private("ls", "-A", "-1", "files").splitlines(),
                   "The exact Selected archive or active inventory changed")
            return observed

        current()
        c.require_selected_cold_process(adb, None)
        c.need({name: run.installed_hash(name) for name in pair} == pair and
               adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})",
               "The retained recovery runner or installed pair changed")
        retained = protected()
        fingerprint = adb("shell", "getprop", "ro.build.fingerprint").strip()
        c.need(re.fullmatch(r"[A-Za-z0-9_./:-]{12,256}", fingerprint), "The exact Android decode fingerprint is unavailable")
        conversion = f"android-imagedecoder-v2/api28/{c.sha256(fingerprint.encode('ascii')).hexdigest()[:16]}/srgb-straight-white-exif-v1"
        private_before = private("ls", "-A", "-1", "files").splitlines()
        c.need(not any(leaf.startswith("default-populated-move-") for leaf in private_before), "Existing isolated recovery scratch needs reconciliation")
        documents = require_guest_documents(adb)
        parent = f"/sdcard/Documents/{folder}"
        left, _ = c.independent_fixture_children(folder)
        adb("shell", "mkdir", parent)
        c.stage_synthetic_files(adb, fixture, f"{parent}/{left}", inventory)
        before = observe_destination(adb, folder, inventory)
        run.save(run.path("isolated-move-before.json"), before, durable=True)
        current()
        c.need(require_guest_documents(adb) == documents and protected() == retained and
               observe_destination(adb, folder, inventory) == before, "Unchanged admitted recovery baseline required")
        c.require_selected_cold_process(adb, None)
        c.spend_settings_retry(storage, ADMISSION, dict(generation=run.generation, folder=folder, predecessor=GENERATION, release=args[1]))

        def preserve():
            c.need(protected() == retained and require_guest_documents(adb) == documents and
                   private("ls", "-A", "-1", "files").splitlines() == private_before,
                   "The isolated Move changed an unrelated private attempt, Files scope, or retained Selected proof")

        run_selected_export_witness(run, adb, current, isolated_default_move_command(folder, GENERATION), preserve,
                                    case=ISOLATED_CASE, prefix="isolated-default-move", timeout=275,
                                    on_terminal_failure=lambda: record_failed_destination(run, adb, current, folder, inventory, before))
        after = observe_destination(adb, folder, inventory, before=before)
        result = after["payload"]
        pulled = run.path("isolated-move-child.sqlite")
        adb("pull", result["catalog"], pulled, timeout=25)
        prior = fixture / "catalogs" / f"{GENERATION}.sqlite"
        c.need(pulled.stat().st_size == result["extent"] and c.sha(pulled) == result["sha256"] and
               c.sha(prior) == inventory[f"catalogs/{GENERATION}.sqlite"], "The closed catalog changed across independent readback")
        first_name, first_payload, _ = synthetic_scan()
        verify_isolated_default_move_history(prior, pulled, dict((ISOLATED_ORIGINAL, (first_name, len(first_payload)))), conversion)
        c.need(observe_destination(adb, folder, inventory, before=before) == after, "The exact recovered publication changed")
        preserve()
        c.need({name: run.installed_hash(name) for name in pair} == pair, "The retained installed bytes changed")
        run.save(run.path("isolated-move-outcome.json"), dict(publication=after, replayPermitted=False, isolatedSameProcess=True), durable=True)
    finally:
        if run.claimed and not run.writer_may_be_active:
            c.close_owned(run)
    print("Verified one isolated populated Default Move recovery and allocator release. This was neither Settings nor process death.")


if __name__ == "__main__":
    main(sys.argv[1:])
