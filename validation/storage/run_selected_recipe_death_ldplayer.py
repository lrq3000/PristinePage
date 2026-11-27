"""One fresh API 28 guest, one recipe writer death, one cold Reconnect, no write replay."""

from argparse import ArgumentParser
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from uuid import uuid4

from run_settings_reconnect_ldplayer import checks as c, require_guest_documents, verify_selected_edits


def require_build_receipt(receipt, source, pair):
    c.need(0 < len(receipt) <= 65536 and json.loads(receipt) == dict(source=source, sha256=pair),
           "The retained exact build receipt does not bind this source and APK pair")


def require_released_slot(coordinator):
    """Read-only preflight; the shared allocator rechecks all of this under its lock."""
    slot = json.loads((coordinator / "allocation-owner.json").read_bytes())
    c.need(slot["state"] == "released", "Shared allocation slot is not released")
    for path in coordinator.glob("*.json"):
        record = json.loads(path.read_bytes())
        c.need(not record.get("reservedKiB", 0) and record.get("state") not in
               {"provisioning", "launching", "shutdown_failed", "launch_failed"}, "An unresolved shared claim exists")


def await_writer_exit(adb, pid, timeout=12):
    deadline = time.monotonic() + timeout

    def probe(*args, **options):
        return adb(*args, timeout=min(3, max(0.1, deadline - time.monotonic())), **options)

    while True:
        try:
            c.require_selected_cold_process(probe, pid)
            return
        except RuntimeError as refusal:
            if not str(refusal).endswith(("(package-present)", "(writer-pid-present)")) or time.monotonic() >= deadline:
                raise
            time.sleep(min(0.5, max(0.0, deadline - time.monotonic())))


def exercise(run, ns, fixture, inventory, folder, operation, adb):
    guest_root = f"/sdcard/Documents/{folder}"
    docs = require_guest_documents(adb)
    c.stage_independent_fixture_pair(adb, guest_root, folder, [(fixture, inventory)] * 2,
        lambda: c.need(require_guest_documents(adb) == docs, "The guest Documents parent changed"))
    left, right = [f"{guest_root}/{name}" for name in c.independent_fixture_children(folder)]

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    read = c.read_selected_history_record
    scope = f"files/library-recipe-death-{operation}"
    attempt = f"{scope}/catalog-recipe-attempts-v1/{operation}"
    original_marker, = (leaf for leaf in inventory if leaf.startswith("generations/"))
    previous = (fixture / original_marker).read_text(encoding="ascii")
    pointer_path = f"{scope}/library-settings/active-library"
    marker = f"generations/{operation}.complete"
    catalog = f"catalogs/{operation}.sqlite"
    stage = f"merge-staging-{operation}"

    def node(destination, leaf):
        raw = adb("shell", "stat", "-c", "%d:%i:%s:%Y:%Z", f"{destination}/{leaf}").strip()
        c.need(re.fullmatch(r"[0-9]+:[1-9][0-9]*:[0-9]+:[0-9]+:[0-9]+", raw), "Missing provider file identity")
        return raw

    fixture_nodes = {(root, leaf): node(root, leaf) for root in (left, right) for leaf in sorted(inventory)}

    def observe_publication():
        child = read(lambda *args: adb("shell", *args), f"{left}/{marker}", 256)
        fields, old = child.splitlines(), previous.splitlines()
        c.need(len(fields) == 7 and fields[:5] == [old[0], old[1], operation, old[2], old[4]]
               and re.fullmatch(r"[1-9][0-9]{0,6}", fields[5]) and int(fields[5]) <= 2 * 1024 * 1024
               and re.fullmatch(r"[a-f0-9]{64}", fields[6]), "Unexpected recipe publication")
        marker_sha = sha256(child.encode("ascii")).hexdigest()
        c.verify_unchanged_settings_destination(adb, left, inventory | {marker: marker_sha, catalog: fields[6]}, extra_names=(stage,))
        c.verify_unchanged_settings_destination(adb, right, inventory)
        c.need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip(), "Recipe provider stage is not empty")
        c.need(all(node(root, leaf) == identity for (root, leaf), identity in fixture_nodes.items()), "A preserved fixture file was replaced or rewritten")
        nodes = [node(left, leaf) for leaf in (marker, catalog)]
        return child, fields[6], nodes

    def require_no_ordinary_selection():
        # Match a successful package-private directory listing, not an ambiguous read error.
        entries = private("ls", "-A", "-1", ".").splitlines()
        if "files" in entries:
            c.need("library-settings" not in private("ls", "-A", "-1", "files").splitlines(), "Unexpected ordinary selection")

    require_no_ordinary_selection()
    c.require_cold_backup_app(adb)
    baseline = c.read_app_persisted_grants(adb)
    c.need(not baseline, "This witness requires a fresh app with no other persisted grants")
    c.recheck_target(run, ns)
    # The invocation is permanently spent even if the writer's device response is lost.
    c.spend_settings_retry(run.raw.parent, "recipe-writer-death-v1", dict(operation=operation, folder=folder, generation=run.generation))
    run.save(run.path("recipe-death-attempt.json"), {"operation": operation, "folder": folder}, durable=True)
    output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.RECIPE_DEATH_CASE,
                 "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation, c.RUNNER,
                 timeout=180, allowed=(0, 1))
    run.path("recipe-death-instrumentation.txt").write_text(output, encoding="utf-8")
    pid, pointer_hash, grant_fingerprint = c.read_recipe_writer_death(output, operation)
    c.need(grant_fingerprint == sha256(b"").hexdigest(), "The writer did not start with the verified empty grant inventory")
    c.recheck_target(run, ns)
    await_writer_exit(adb, pid)
    child, digest, nodes = observe_publication()
    pointer = read(private, pointer_path, 320)
    c.need(sha256(pointer.encode("ascii")).hexdigest() == pointer_hash, "The writer process already changed its pointer")
    granting = c.read_app_persisted_grants(adb)
    c.need(len(granting) == 1 and granting[0][1:] == (True, "com.android.externalstorage", 3),
           "Cold Reconnect needs exactly the synthetic writable grant")
    c.require_bound_recipe_grant_destination(granting[0][0], left)
    c.read_bound_recipe_evidence(adb, scope, attempt, left, previous, child, digest, captured_pointer=pointer)
    grant_id = pointer.splitlines()[3]
    grant = read(private, f"{scope}/library-settings/folder-grants/{grant_id}", 4352)
    c.need(grant.splitlines()[3] == granting[0][0], "The persisted grant is not the exact recorded grant URI")
    revision_spend = f"{scope}/catalog-revision-spends/{operation}.spent"
    prior_spend = read(private, revision_spend, 1024)
    c.need(prior_spend == "pristinepage-catalog-revision-spent-v1\n" + previous + child, "The exact revision was not durably spent")
    expected_records = {"recipe-edit.intent", "recipe-edit.complete"}
    expected_records.update({sha256(leaf.encode("ascii")).hexdigest() + ".spent" for leaf in (marker, catalog)})

    def private_records(directory):
        return {leaf: read(private, f"{directory}/{leaf}", 1024) for leaf in sorted(expected_records)}

    retained_records = private_records(attempt)
    run.save(run.path("recipe-death-pre-reconnect.json"), {"pid": pid, "pointerSha256": pointer_hash,
             "catalogSha256": digest, "publishedNodes": nodes,
             "retainedRecordHashes": {leaf: sha256(value.encode("ascii")).hexdigest() for leaf, value in retained_records.items()},
             "revisionSpendSha256": sha256(prior_spend.encode("ascii")).hexdigest()}, durable=True)
    c.recheck_target(run, ns)
    c.require_selected_cold_process(adb, pid)
    try:
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.RECIPE_COLD_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation,
                     "-e", "libraryRecipeDeathPreviousPid", pid, "-e", "libraryRecipeDeathPointer", pointer_hash,
                     "-e", "libraryRecipeDeathGrantInventory", grant_fingerprint, c.RUNNER, timeout=90)
        run.path("recipe-death-reconnect-instrumentation.txt").write_text(output, encoding="utf-8")
        c.need(c.read_results(output, (c.RECIPE_COLD_CASE,)) == ([c.RECIPE_COLD_CASE], []), "Cold recipe Reconnect did not pass")
    except Exception as failure:
        try:
            c.recheck_target(run, ns)
            intact = observe_publication() == (child, digest, nodes)
            run.save(run.path("recipe-death-reconnect-refusal.json"), {
                "publicationMatches": intact, "grantMatchesStartingInventory": c.read_app_persisted_grants(adb) == baseline,
                "replayPermitted": False,
            }, durable=True)
        except Exception as observation:
            failure.add_note(f"Read-only preservation could not be confirmed: {observation}")
        raise
    c.recheck_target(run, ns)
    c.need(observe_publication() == (child, digest, nodes), "Reconnect republished or replaced the recipe")
    archived = f"{scope}/catalog-recipe-acknowledged-v1/{operation}"
    c.need(private_records(archived) == retained_records and read(private, revision_spend, 1024) == prior_spend,
           "Cold Reconnect replaced prior private write evidence")
    c.need(c.read_app_persisted_grants(adb) == baseline, "Cold recipe witness changed the starting grant inventory")
    require_no_ordinary_selection()
    return verify_selected_edits(run, adb, private, folder, [operation], fixture, inventory, cold_recipe_writer=True)


def main():
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned worktree and default scoped ADB")
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--app-sha256", required=True)
    parser.add_argument("--test-sha256", required=True)
    parser.add_argument("--build-receipt", type=Path, required=True,
                        help="Reviewed local build receipt binding commit and both APK SHA-256 values")
    parser.add_argument("--fresh-guest", required=True, help="New, unique agent-pristinepage-tree-<12 lowercase hex> name")
    args = parser.parse_args()
    source = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    c.need(source == args.commit and not subprocess.check_output(["git", "status", "--porcelain"], text=True),
           "Require the exact clean committed candidate")
    receipt = args.build_receipt
    c.need(receipt.is_file() and 0 < receipt.stat().st_size <= 65536, "Missing bounded local build receipt")
    receipt_bytes = receipt.read_bytes()
    pair = {c.APP: args.app_sha256, c.TEST: args.test_sha256}
    require_build_receipt(receipt_bytes, source, pair)
    c.need(re.fullmatch(r"agent-pristinepage-tree-[a-f0-9]{12}", args.fresh_guest), "Invalid isolated guest name")
    parent = c.ROOT / "validation/raw/storage"
    c.need(parent.resolve() == parent and parent.is_dir() and not (parent / "settings-retry-spent-recipe-writer-death-v1.json").exists(),
           "This writer admission is already spent or its evidence path changed")
    provisioning_id = "recipe-writer-death-fresh-guest-v1"
    c.need(not (parent / f"settings-retry-spent-{provisioning_id}.json").exists(), "The fresh guest allowance was already assigned")
    c.need(shutil.disk_usage(c.ROOT).free >= 17 * 1024**3, "Need headroom for the verified APK pair and fresh guest")
    prefix = "picker-adapter-recipe-death-" + uuid4().hex[:12]
    raw = parent / prefix
    ns = c.load_allocator(c.ROOT, args.fresh_guest, raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])
    require_released_slot(ns["COORD"])
    data = {
        c.APP: (c.ROOT / "app/build/outputs/apk/debug/app-debug.apk", args.app_sha256),
        c.TEST: (c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", args.test_sha256),
    }
    proof = {package: c.exact_apk(apk, digest, c.ROOT / "validation/raw/providers/ocr-app-standard-full", package == c.TEST)
             for package, (apk, digest) in data.items()}
    c.require_independent_manifests(proof.values())
    raw.mkdir()
    retained = {}
    for package, (apk, digest) in data.items():
        target = raw / f"{package}.apk"
        with apk.open("rb") as input_file, target.open("xb") as output_file:
            shutil.copyfileobj(input_file, output_file)
        c.need(c.sha(target) == digest, "Copied APK changed")
        retained[package] = target
    fixture = raw / "synthetic-library"
    inventory = c.make_fixture(fixture, with_scan=True)
    operation, folder = str(uuid4()), "PristinePage-tree-" + uuid4().hex[:12]
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="utf-8") as output:
        json.dump({"source": source, "proof": proof, "fixture": inventory, "folder": folder, "operation": operation,
                   "buildReceiptSha256": sha256(receipt_bytes).hexdigest()}, output)
        output.flush()
        os.fsync(output.fileno())

    class RecipeRun(c.run_type(ns, purpose="pristinepage-library-app-tree", operation="PristinePage selected recipe writer death",
                               fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3))):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    run = RecipeRun(prefix, None, 0)
    try:
        require_released_slot(ns["COORD"])
        # Even a failed provisioning or install spends this run's sole permission to create a guest.
        c.spend_settings_retry(parent, provisioning_id, dict(guest=args.fresh_guest, generation=run.generation, commit=source))
        c.wait_for_allocator(run, lambda: run.prepare(True, None, True), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == 28, "Recipe death fixture requires API 28")

        def adb(*a, **kw):
            return run.command([ns["ADB"], "-s", run.serial, *a], **kw)

        c.need(not adb("shell", "pm", "list", "packages", c.APP).strip(), "Unexpected already installed app")
        for package, apk in retained.items():
            c.recheck_target(run, ns)
            c.need(c.sha(apk) == data[package][1], "Retained APK changed before install")
            flags = ["-t"] if package == c.TEST else []
            c.need("Success" in adb("install", *flags, apk, timeout=120), "Exact package install failed")
            c.need(run.installed_hash(package) == data[package][1], "Installed package digest changed")
        c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})",
               "Wrong installed instrumentation target")
        result = exercise(run, ns, fixture, inventory, folder, operation, adb)
        run.save(run.path("outcomes.json"), result, durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Recipe writer exited; cold Reconnect adopted the verified publication and the guest was released.", flush=True)


if __name__ == "__main__":
    main()
