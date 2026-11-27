"""One API 28 guest for recipe death and cold Reconnect, with an optional isolated Move witness."""

from argparse import ArgumentParser
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from urllib.parse import quote
from uuid import uuid4

from run_settings_reconnect_ldplayer import checks as c, import_recipe_history, require_guest_documents, verify_selected_edits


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


def require_fresh_admission(receipt, slot, *, source, guest, include_move, rows):
    """Bind the coordinator's reuse-first decision to the current clean candidate, batch and pool."""
    c.need(slot.get("state") == "released" and re.fullmatch(c.UUID_TEXT, slot.get("generation", "")),
           "The reviewed fresh admission requires the exact released allocator generation")
    current = sha256(json.dumps(rows, separators=(",", ":"), sort_keys=True).encode("ascii")).hexdigest()
    c.need(receipt == dict(decision="no-compatible-released-guest", source=source, guest=guest, includeMove=include_move,
                           releasedGeneration=slot["generation"], inventorySha256=current),
           "No exact coordinator reuse-first decision for the current pool and batch")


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


MOVE_SPEND = "move-writer-death-v1"


def exercise_move(run, adb, folder, fixtures, *, require_target):
    """One spent writer, then at most one independently gated private recovery phase on that same guest."""
    c.need(not (run.raw.parent / f"settings-retry-spent-{MOVE_SPEND}.json").exists(), "The Move writer admission is already spent")
    (source_fixture, source_files), (destination_fixture, destination_files) = fixtures
    parent = f"/sdcard/Documents/{folder}"
    source_name, destination_name = c.independent_fixture_children(folder)
    scope = f"library-move-death-{folder}"

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    def read_boot():
        observed = adb("shell", "settings", "get", "global", "boot_count").strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", observed) and int(observed) <= 2**31 - 1,
               "Cannot observe a positive Android boot count")
        return int(observed)

    def require_grants():
        actual = c.read_app_persisted_grants(adb)
        c.need(len(actual) == 2 and all(entry[1:] == (True, "com.android.externalstorage", 3) for entry in actual),
               "Move recovery requires exactly the two writable synthetic grants")
        selected = []
        for name in (source_name, destination_name):
            child = f"{folder}/{name}"
            expected = {"content://com.android.externalstorage.documents/tree/" + quote(doc, safe="")
                        for doc in (f"home:{child}", f"primary:Documents/{child}")}
            matching = [entry[0] for entry in actual if entry[0] in expected]
            c.need(len(matching) == 1, "A persisted grant did not identify the exact selected Move child")
            selected.extend(matching)
        return tuple(selected)

    require_target()
    c.require_cold_backup_app(adb)
    boot = read_boot()
    docs = require_guest_documents(adb)
    starting_files = set(private("ls", "-A", "-1", "files").splitlines())
    c.need(not c.read_app_persisted_grants(adb) and not {"library-settings", scope} & starting_files,
           "The Move witness needs an untouched ordinary selection and no persisted grants")
    c.stage_independent_fixture_pair(adb, parent, folder, fixtures,
        lambda: c.need(require_guest_documents(adb) == docs, "The guest Documents parent changed"))
    baseline = c.observe_move_folders(adb, folder, source_files, destination_files)
    source = c.parse_move_fixture_marker(baseline["source_marker"])
    destination = c.parse_move_fixture_marker(baseline["destination_marker"])
    require_target()
    c.need(read_boot() == boot, "The Android boot changed before the Move writer")
    c.spend_settings_retry(run.raw.parent, MOVE_SPEND, dict(generation=run.generation, folder=folder, boot=boot))
    phase = "writer-spent"
    operation, pid, publication, prior, pinned = None, None, None, None, None
    checks = dict.fromkeys(("processAbsence", "boot", "documents", "providerInventory", "privateEvidence", "grants", "ordinaryFiles"), "unknown")

    def observe_folders():
        return c.observe_move_folders(adb, folder, source_files, destination_files, operation=operation, baseline=baseline)

    def observe_private():
        return c.observe_move_private(private, folder, operation, source[2], publication["payloads"])

    try:
        run.save(run.path("move-death-fixture.json"), {"boot": boot, "folder": folder, "baseline": baseline}, durable=True)
        writer = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.MOVE_DEATH_CASE,
                     "-e", "libraryFixtureFolder", folder, c.RUNNER, timeout=240, allowed=(0, 1))
        run.path("move-death-instrumentation.txt").write_text(writer, encoding="utf-8")
        operation, pid, pointer_sha, grant_fingerprint = c.read_move_writer_death(writer, source[1], destination[1])
        c.need(grant_fingerprint == sha256(b"").hexdigest(), "The Move writer did not start with the verified empty grant inventory")
        phase = "armed-crash-observed"
        require_target()
        await_writer_exit(adb, pid)
        phase = "writer-absence-verified"
        c.need(read_boot() == boot and require_guest_documents(adb) == docs, "The Move boot or Documents parent changed")
        uris = require_grants()
        publication = observe_folders()
        prior = observe_private()
        pinned = c.verify_pending_move_private(prior, source_marker=publication["source_marker"], destination_marker=publication["destination_marker"],
            child_marker=publication["child_marker"], source_uri=uris[0], destination_uri=uris[1], boot=boot, operation=operation,
            issuing_pointer_sha256=pointer_sha)
        catalog = run.path("move-death-catalog.sqlite")
        leaf = f"catalogs/{operation}.sqlite"
        adb("pull", f"{parent}/{destination_name}/{leaf}", catalog, timeout=25)
        c.need((catalog.stat().st_size, c.sha(catalog)) == publication["payloads"][leaf], "The actual closed Move catalog changed")
        history = import_recipe_history(catalog)  # This first SQL open enforces a closed catalog with no sidecars.
        c.verify_selected_append_catalog(catalog, c.synthetic_scan()[0], c.synthetic_scan(alternate=True)[0])
        c.need(history == import_recipe_history(destination_fixture / f"catalogs/{destination[2]}.sqlite") +
               import_recipe_history(source_fixture / f"catalogs/{source[2]}.sqlite"), "The Move catalog lost canonical recipe history")
        run.save(run.path("move-death-pre-cold.json"), {"pid": pid, "boot": boot, "operation": operation, "publication": publication,
                 "private": prior, "expectedPointer": pinned[1], "completionSha256": pinned[0], "grants": uris}, durable=True)
        phase = "pre-cold-evidence-pinned"
        require_target()
        c.need(read_boot() == boot and require_grants() == uris, "The Move boot or grant identity changed at cold admission")
        c.require_selected_cold_process(adb, pid)
        phase = "cold-landing-uncertain"
        cold = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.MOVE_COLD_CASE, "-e", "libraryFixtureFolder", folder,
                   "-e", "libraryMoveDeathOperation", operation, "-e", "libraryMoveDeathPreviousPid", pid,
                   "-e", "libraryMoveDeathPointer", pointer_sha, "-e", "libraryMoveDeathDestination", destination[1],
                   "-e", "libraryMoveDeathGrantInventory", grant_fingerprint, c.RUNNER, timeout=180)
        run.path("move-death-cold-instrumentation.txt").write_text(cold, encoding="utf-8")
        c.need(c.read_results(cold, (c.MOVE_COLD_CASE,)) == ([c.MOVE_COLD_CASE], []), "Cold Move did not pass")
        phase = "cold-instrumentation-returned"
        require_target()
        await_writer_exit(adb, pid)
        c.need(read_boot() == boot and require_guest_documents(adb) == docs and observe_folders() == publication,
               "Cold Move changed its boot, parent or external file inventory")
        after = observe_private()
        c.verify_move_private_transition(prior, after, pinned)
        c.need(not c.read_app_persisted_grants(adb) and set(private("ls", "-A", "-1", "files").splitlines()) == starting_files | {scope},
               "Cold Move did not restore its starting grant and ordinary app-file inventory")
        return {"operation": operation, "boot": boot, "private": after, "catalogSha256": publication["payloads"][leaf][1],
                "completionSha256": pinned[0], "providerInventoryUnchanged": True, "grantsRestored": True}
    except Exception as failure:
        def check(label, read):
            try:
                checks[label] = "verified" if read() else "changed"
            except Exception:
                pass

        # Never probe mutable evidence if the scoped process-absence fence cannot be established.
        if phase not in {"writer-spent", "armed-crash-observed"}:
            try:
                require_target()
                c.require_selected_cold_process(adb, pid)
                checks["processAbsence"] = "verified"
            except Exception:
                pass
        if checks["processAbsence"] == "verified":
            check("boot", lambda: read_boot() == boot)
            if checks["boot"] == "verified":
                check("documents", lambda: require_guest_documents(adb) == docs)
                if checks["documents"] == "verified" and publication is not None:
                    check("providerInventory", lambda: observe_folders() == publication)
                    if pinned is not None:
                        check("privateEvidence", lambda: bool(c.verify_move_private_transition(prior, observe_private(), pinned)))
                check("grants", lambda: not c.read_app_persisted_grants(adb))
                check("ordinaryFiles", lambda: set(private("ls", "-A", "-1", "files").splitlines()) == starting_files | {scope})
        try:
            run.save(run.path("move-death-refusal.json"), {"lastPhase": phase, "failureType": type(failure).__name__,
                     "pid": pid, "operation": operation, "checks": checks, "replayPermitted": False}, durable=True)
        except Exception as record_failure:
            failure.add_note(f"Durable Move refusal record could not be saved: {record_failure}")
        raise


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
    parser.add_argument("--fresh-admission", type=Path, required=True,
                        help="Local coordinator decision: no compatible released guest, bound to the allocator generation and exact pool inventory")
    parser.add_argument("--include-move", action="store_true", help="After recipe recovery, spend one separate synthetic Move witness in this same claim")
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
    admission = args.fresh_admission
    c.need(admission.is_file() and 0 < admission.stat().st_size <= 65536, "Missing bounded coordinator reuse-first decision")
    admission_bytes = admission.read_bytes()
    fresh_admission = json.loads(admission_bytes)
    parent = c.ROOT / "validation/raw/storage"
    c.need(parent.resolve() == parent and parent.is_dir() and not (parent / "settings-retry-spent-recipe-writer-death-v1.json").exists(),
           "This writer admission is already spent or its evidence path changed")
    c.need(not args.include_move or not (parent / f"settings-retry-spent-{MOVE_SPEND}.json").exists(), "The Move writer admission is already spent")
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
    move_fixtures = []
    if args.include_move:
        for side, alternate in (("source", True), ("destination", False)):
            path = raw / f"synthetic-move-{side}"
            move_fixtures.append((path, c.make_fixture(path, with_scan=True, alternate_scan=alternate, library=str(uuid4()))))
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="utf-8") as output:
        json.dump({"source": source, "proof": proof, "fixture": inventory, "folder": folder, "operation": operation,
                    "buildReceiptSha256": sha256(receipt_bytes).hexdigest(),
                    "freshAdmissionSha256": sha256(admission_bytes).hexdigest(), "includeMove": args.include_move}, output)
        output.flush()
        os.fsync(output.fileno())

    class RecipeRun(c.run_type(ns, purpose="pristinepage-library-app-tree", operation="PristinePage selected recipe writer death",
                                fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3))):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

        def inventory(self):
            rows = super().inventory()
            if not self.claimed:
                # prepare calls this before it records any claim or launches, while it holds the shared allocator lock.
                require_released_slot(ns["COORD"])
                require_fresh_admission(fresh_admission, json.loads(self.slot.read_text()), source=source, guest=args.fresh_guest,
                                        include_move=args.include_move, rows=rows)
                c.spend_settings_retry(parent, provisioning_id, dict(guest=args.fresh_guest, generation=self.generation, commit=source))
            return rows

    run = RecipeRun(prefix, None, 0)
    try:
        require_released_slot(ns["COORD"])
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
        if args.include_move:
            prior = json.loads(run.path("recipe-death-pre-reconnect.json").read_text("utf-8"))

            def require_move_target():
                c.recheck_target(run, ns)
                c.need(all(run.installed_hash(package) == expected for package, expected in pair.items()),
                       "The verified APK pair changed")

            await_writer_exit(adb, prior["pid"])
            move = exercise_move(run, adb, "PristinePage-tree-" + uuid4().hex[:12], move_fixtures, require_target=require_move_target)
            run.save(run.path("move-death-outcomes.json"), move, durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Recipe writer exited; cold Reconnect adopted the verified publication and the guest was released.", flush=True)
    if args.include_move:
        print("Move writer exited; cold recovery adopted the exact child and both folder inventories were preserved.", flush=True)


if __name__ == "__main__":
    main()
