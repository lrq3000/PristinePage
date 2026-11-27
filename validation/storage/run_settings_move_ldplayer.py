"""Exercise one ordinary Settings Move on the released portability app guest and independently verify both libraries."""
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

from run_recipe_process_diagnostic_ldplayer import READBACK_RELEASE, reconciled_grant_inventory
from run_retained_recipe_readback_ldplayer import (
    COLD_RECIPE_REFUSAL, COLD_RUN, LATEST_RELEASE, LATEST_RUN, ORIGINAL_RUN, RECIPE_DEATH_RELEASE, verify_publication,
)
from run_selected_recipe_death_ldplayer import (
    GUEST_PURPOSE, c, import_recipe_history, require_build_receipt, require_guest_documents,
    require_idle_installer, require_local_transport, require_released_slot,
)


DIAGNOSTIC_RELEASE = "1866990beb802b4c0a988e9228ae68c75db3a8a5f20c1638dad69130b18469f5"
EARLY_OPEN_RELEASE = "c799d8e93aa0a4269c31f4b01a43505ab6f87b53015403c893c6d287f4ac5549"
SETTINGS_MOVE_SPEND = "settings-move-and-merge-v1"
CORRECTED_MOVE_SPEND = "settings-move-fresh-after-open-race-v1"
CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsMoveMergesOnlyAfterExplicitReviewAndPreservesTheOldTree"


def bound_move_grants(actual, baseline, parent, source, destination):
    observed = set(actual)
    fresh = observed - set(baseline)
    c.need(len(observed) == len(actual) and set(baseline) <= observed and len(fresh) == 2 and
           all(item[1:] == (True, "com.android.externalstorage", 3) for item in fresh),
           "The Move did not preserve the exact prior grants and two new writable grants")
    uris = []
    for name in (source, destination):
        matched = []
        for uri, *_ in fresh:
            try:
                c.require_bound_recipe_grant_destination(uri, f"{parent}/{name}")
                matched.append(uri)
            except RuntimeError:
                continue
        c.need(len(matched) == 1, "The granted Settings location is not the exact synthetic child")
        uris.append(matched[0])
    c.need(uris[0] != uris[1], "The two Settings grants are not distinct")
    return tuple(uris)


def retained_pre_open_grants(actual, baseline, folder):
    source, _ = c.independent_fixture_children(folder)
    observed, previous = set(actual), set(baseline)
    extra = observed - previous
    c.need(len(observed) == len(actual) and previous <= observed and len(extra) <= 1,
           "The first Settings witness's exact grant inventory changed")
    for uri, persisted, provider, mode in extra:
        c.need((persisted, provider, mode) == (True, "com.android.externalstorage", 3), "The retained grant is not an exact writable Files result")
        c.require_bound_recipe_grant_destination(uri, f"/sdcard/Documents/{folder}/{source}")
    return tuple(sorted(observed))


def require_clean_working_scratch(private):
    path = "files/library-working-scratch"
    leaves = private("ls", "-A", "-1", "files").splitlines()
    if "library-working-scratch" not in leaves:
        return
    identity = private("stat", "-c", "%F:%d:%i", path)
    c.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*\n", identity) and
           private("ls", "-A", "-1", path) == "" and private("stat", "-c", "%F:%d:%i", path) == identity,
           "The retained Settings working scratch is not a stable empty directory")


def record_settings_refusal(run, phase, failure):
    run.save(run.path("settings-move-refusal.json"), dict(lastPhase=phase, failureType=type(failure).__name__,
             cutover="unknown", preservation="unverified", replayPermitted=False), durable=True)


def admit_early_open_failure(previous):
    anchor = c.settings_run_anchors(previous, EARLY_OPEN_RELEASE)
    claim, artifacts, initial, closed = (json.loads(anchor(key)) for key in ("claim.json", "artifacts.json", "initial.json", "shutdown.json"))
    transcript = anchor("settings-move-instrumentation.txt")
    commands = [json.loads(row) for row in anchor("commands.jsonl").splitlines()]
    instrument = [row for row in commands if "instrument" in row["argv"]]
    c.need(len(instrument) == 1, "Expected one spent original Settings witness")
    launch = instrument[0]
    folder = launch["argv"][-2]
    c.independent_fixture_children(folder)
    c.need(artifacts["priorRelease"] == DIAGNOSTIC_RELEASE and initial == {"noOrdinarySettings": True, "boot": 9} and
           claim["generation"] == closed["generation"] and closed["originalProcesses"] == claim["runtime_processes"] and
           closed["ownedShutdownVerified"] is True and
           closed["storageDeleted"] is False and launch["stdout"] == transcript and
           launch["argv"][:3] == [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]] and
           launch["argv"][3:] == ["shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, "-e", "libraryFixtureFolder", folder, c.RUNNER] and
           c.read_results(transcript, (CASE,)) == ([], [CASE]) and
           "The component with TestTag = 'library-storage-open' is not displayed!" in transcript and
           "LibraryFolderFilesJourneyTest.kt:381)" in transcript, "The spent Settings witness was not the exact pre-Open failure")
    raw = previous.parent
    spend = lambda key: json.loads((raw / f"settings-retry-spent-{key}.json").read_bytes())
    c.need(spend(SETTINGS_MOVE_SPEND) == dict(generation=claim["generation"], folder=folder, boot=initial["boot"]) and
           spend(SETTINGS_MOVE_SPEND + "-install") == dict(generation=claim["generation"], receiptSha256=artifacts["receiptSha256"]),
           "The original Settings writer or install spend changed")
    return claim, artifacts, folder, json.loads(anchor("retained-recipes-before.json"))


def preserve_spent_recipes(raw, adb, observed_grants, expected_grants):
    original, new = (raw / name for name in (ORIGINAL_RUN, LATEST_RUN))
    first = c.settings_run_anchors(original, RECIPE_DEATH_RELEASE)
    second = c.settings_run_anchors(new, LATEST_RELEASE)
    refusal = c.settings_run_anchors(raw / COLD_RUN, COLD_RECIPE_REFUSAL)
    old_grants, old = verify_publication(adb, original / "synthetic-library", json.loads(first("artifacts.json"))["fixture"],
                                         json.loads(first("recipe-death-attempt.json")), first("recipe-death-instrumentation.txt"),
                                         observed_grants, (), json.loads(refusal("recipe-death-pre-reconnect.json")))
    prior, recent = verify_publication(adb, new / "synthetic-library", json.loads(second("artifacts.json"))["recipeFixture"],
                                       json.loads(second("recipe-death-attempt.json")), second("recipe-death-instrumentation.txt"),
                                       observed_grants, old_grants)
    c.need(prior == expected_grants, "The two spent recipe records do not match the exact retained grants")
    return {"original": old, "later": recent}


def exercise(run, adb, private, folder, fixtures, boot, baseline_grants, require_current, spend, *, initial_pointer=None):
    parent = f"/sdcard/Documents/{folder}"
    source_files, destination_files = (entry[1] for entry in fixtures)
    documents = require_guest_documents(adb)
    c.stage_independent_fixture_pair(adb, parent, folder, fixtures,
        lambda: c.need(require_guest_documents(adb) == documents, "The guest Documents parent changed"))
    baseline = c.observe_move_folders(adb, folder, source_files, destination_files)
    require_current()
    c.require_selected_cold_process(adb, None)
    c.need(c.read_app_persisted_grants(adb) == baseline_grants, "The exact prior app grants changed before Settings")
    run.save(run.path("settings-move-staged.json"), {"folder": folder, "baseline": baseline}, durable=True)
    c.spend_settings_retry(run.raw.parent, spend, dict(generation=run.generation, folder=folder, boot=boot))
    output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, "-e", "libraryFixtureFolder", folder,
                 c.RUNNER, timeout=240, allowed=(0, 1))
    run.path("settings-move-instrumentation.txt").write_text(output, encoding="utf8")
    c.need(c.read_results(output, (CASE,)) == ([CASE], []), "The one-shot Settings Move did not pass; do not replay it")
    return verify_settings_publication(run, adb, private, folder, fixtures, boot, baseline_grants, baseline, require_current,
                                       initial_pointer=initial_pointer)


def verify_settings_publication(run, adb, private, folder, fixtures, boot, baseline_grants, baseline, require_current,
                                *, initial_pointer=None, expected_operation=None):
    """Read only: the original Android boot binds the receipt, not the boot used to inspect retained files."""
    source_name, destination_name = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    (source_fixture, source_files), (destination_fixture, destination_files) = fixtures
    source = c.parse_move_fixture_marker(baseline["source_marker"])
    destination = c.parse_move_fixture_marker(baseline["destination_marker"])
    require_current()
    proves = c.read_app_persisted_grants(adb)
    source_uri, destination_uri = bound_move_grants(proves, baseline_grants, parent, source_name, destination_name)
    stage = "files/library-selected-merge-v1/merge-stages"
    operations = private("ls", "-A", "-1", stage).splitlines()
    c.need(len(operations) == 1 and re.fullmatch(c.UUID_TEXT, operations[0]), "Expected one exact new Settings Move attempt")
    operation = operations[0]
    c.need(expected_operation is None or operation == expected_operation, "The exact retained Move operation changed")
    publication = c.observe_move_folders(adb, folder, source_files, destination_files, operation=operation, baseline=baseline)
    captured = c.observe_move_private(private, folder, operation, source[2], publication["payloads"], settings_move=True)
    issuing = captured["issuing"]
    # First use or the reconciled initial Default both yield activation 1; opening the source is 2, so the Move must be exactly 3.
    origin = captured["origin"]
    c.need(c.default_settings_pointer_id(origin, 1) and (initial_pointer is None or initial_pointer == origin),
           "Move did not retain the issuing Default library")
    pending = c.verify_pending_move_records(**captured["records"], issuing_pointer=issuing,
        issuing_pointer_sha256=publication_digest(issuing), source_marker=publication["source_marker"],
        destination_marker=publication["destination_marker"], child_marker=publication["child_marker"],
        source_uri=source_uri, destination_uri=destination_uri, boot=boot, operation=operation)
    ack = c.verify_move_acknowledgment(pending, captured["active"], captured["records"]["completion"], captured["acknowledgment"])
    catalog_digest = verify_closed_move_catalog(adb, run.path("settings-move-catalog.sqlite"), f"{parent}/{destination_name}",
        operation, publication["payloads"], source_fixture / f"catalogs/{source[2]}.sqlite",
        destination_fixture / f"catalogs/{destination[2]}.sqlite")
    require_current()
    c.need(c.observe_move_private(private, folder, operation, source[2], publication["payloads"], settings_move=True) == captured and
           c.read_app_persisted_grants(adb) == proves, "Move evidence changed during independent readback")
    run.save(run.path("verified-move-evidence.json"), dict(private=captured, publication=publication, grants=proves), durable=True)
    return dict(boot=boot, operation=operation, acknowledgmentSha256=ack, completionSha256=pending[0],
                 activePointerSha256=publication_digest(captured["active"]), sourcePreserved=True,
                 destinationCatalogSha256=catalog_digest, replayPermitted=False)


def verify_closed_move_catalog(adb, catalog, destination_root, operation, payloads, source_baseline, destination_baseline):
    leaf = f"catalogs/{operation}.sqlite"
    adb("pull", f"{destination_root}/{leaf}", catalog, timeout=25)
    size, digest = payloads[leaf]
    c.need(0 < size <= 2 * 1024 * 1024 and catalog.stat().st_size == size, "The closed Move catalog extent changed")
    catalog_digest = c.sha(catalog)
    c.need(catalog_digest == digest, "The closed Move catalog changed")
    history = import_recipe_history(catalog)
    c.verify_selected_append_catalog(catalog, c.synthetic_scan()[0], c.synthetic_scan(alternate=True)[0])
    c.need(history == import_recipe_history(destination_baseline) + import_recipe_history(source_baseline),
           "The Move lost canonical recipe history")
    return catalog_digest


def publication_digest(text):
    return sha256(text.encode("ascii")).hexdigest()


def main(receipt, digest, manifest, *, corrected=False):
    raw = c.ROOT / "validation/raw/storage"
    manifest = manifest.absolute()
    previous = manifest.parent
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES) and
           manifest.resolve(strict=True) == manifest and previous.parent == raw and
           manifest.name == f"{previous.name}-final-manifest.json", "Require the assigned worktree and exact release")
    release = EARLY_OPEN_RELEASE if corrected else DIAGNOSTIC_RELEASE
    spend = CORRECTED_MOVE_SPEND if corrected else SETTINGS_MOVE_SPEND
    if corrected:
        claim, artifacts, protected_folder, protected_recipes = admit_early_open_failure(previous)
    else:
        anchor = c.settings_run_anchors(previous, release)
        claim, artifacts, diagnostic = (json.loads(anchor(key)) for key in ("claim.json", "artifacts.json", "outcomes.json"))
        c.need(diagnostic["libraryRecoveryLaunched"] is False and diagnostic["scopedProcessesAbsent"] is True and
               artifacts["priorRelease"] == READBACK_RELEASE, "The retained no-library diagnostic is not exact")
    baseline = c.settings_run_anchors(raw / "picker-adapter-recipe-readback-98337ebfbd8f", READBACK_RELEASE)
    expected_grants = reconciled_grant_inventory(json.loads(row) for row in baseline("commands.jsonl").splitlines())
    installed = {name: info["sha256"] for name, info in artifacts["proof"].items()}
    source = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    c.need(not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]) and
           0 < receipt.stat().st_size <= 65536, "Require the clean, independently checked Settings candidate")
    content = receipt.read_bytes()
    c.need(sha256(content).hexdigest() == digest, "The exact Settings candidate receipt changed")
    pair = json.loads(content)["sha256"]
    require_build_receipt(content, source, pair)
    c.need(set(pair) == set(installed) == {c.APP, c.TEST} and pair[c.TEST] != installed[c.TEST] and
           (pair[c.APP] == installed[c.APP]) == corrected and
           shutil.disk_usage(c.ROOT).free >= 13 * 1024**3, "The exact application plus test successor cannot be admitted")
    files = {c.APP: c.ROOT / "app/build/outputs/apk/debug/app-debug.apk",
             c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}
    proof = {name: c.exact_apk(file, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
             for name, file in files.items()}
    c.require_independent_manifests(proof.values())
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    prefix = "picker-adapter-settings-move-" + uuid4().hex[:12]
    evidence = raw / prefix
    ns = c.load_allocator(c.ROOT, claim["name"], evidence, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])
    forbidden = tuple(raw / f"settings-retry-spent-{stem}.json" for stem in (spend, spend + "-install"))

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)
        c.need(not any(path.exists() for path in forbidden), "The Settings Move or its installation has already been attempted")

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage Settings Move", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    evidence.mkdir()
    retained = {}
    for name, origin in files.items():
        retained[name] = evidence / f"{name}.apk"
        with origin.open("rb") as data, retained[name].open("xb") as output:
            shutil.copyfileobj(data, output)
        c.need(c.sha(retained[name]) == pair[name], "The retained Settings candidate changed")
    fixtures = []
    for name, alternate in (("source", True), ("destination", False)):
        path = evidence / f"synthetic-{name}"
        fixtures.append((path, c.make_fixture(path, with_scan=True, alternate_scan=alternate, library=str(uuid4()))))
    with (evidence / f"{prefix}-artifacts.json").open("x", encoding="utf8") as record:
        json.dump(dict(source=source, priorRelease=release, proof=proof, receiptSha256=digest,
                       sourceInventory=fixtures[0][1], destinationInventory=fixtures[1][1]), record)
        record.flush()
        os.fsync(record.fileno())
    run = Run(prefix, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == claim["api"] == 28 and {name: run.installed_hash(name) for name in installed} == installed,
               "The released portability guest or its exact installations changed")

        def adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        def private(*args):
            return adb("shell", "run-as", c.APP, *args)

        def boot():
            value = adb("shell", "settings", "get", "global", "boot_count").strip()
            c.need(re.fullmatch(r"[1-9][0-9]{0,9}", value) and int(value) <= 2**31 - 1, "Android boot identity unavailable")
            return int(value)

        beginning = boot()
        scopes = c.recipe_private_scopes(adb)
        c.require_selected_cold_process(adb, None)
        c.need("library-selected-merge-v1" not in scopes and not any(s.startswith("library-settings-move-witness-") for s in scopes),
               "The old attempt may have started a Move")
        require_clean_working_scratch(private)
        initial_pointer = None
        actual_grants = c.read_app_persisted_grants(adb)
        if corrected:
            initial_pointer = c.read_selected_history_record(private, "files/library-settings/active-library", 320)
            c.require_initial_settings_pointer(initial_pointer, private("ls", "-A", "-1", "files/library-settings").splitlines())
            actual_grants = retained_pre_open_grants(actual_grants, expected_grants, protected_folder)
            failed_folders = c.observe_move_folders(adb, protected_folder, artifacts["sourceInventory"], artifacts["destinationInventory"])
            run.save(run.path("prior-fixtures-before.json"), failed_folders, durable=True)
        else:
            c.need("library-settings" not in scopes and actual_grants == expected_grants,
                   "Ordinary Settings or retained exact grants changed before admission")
        protected = preserve_spent_recipes(raw, adb, actual_grants, expected_grants)
        if corrected:
            c.need(protected == protected_recipes, "The first Settings witness's protected recipe evidence changed")
        run.save(run.path("retained-recipes-before.json"), protected, durable=True)
        run.save(run.path("initial.json"), {"noOrdinarySettings": initial_pointer is None, "boot": beginning}, durable=True)

        def require_current():
            c.recheck_target(run, ns)
            c.need(boot() == beginning, "The Android boot changed inside the Settings attempt")

        require_idle_installer(adb)
        require_current()
        c.spend_settings_retry(raw, spend + "-install", dict(generation=run.generation, receiptSha256=digest))
        for name in ((c.TEST,) if corrected else (c.APP, c.TEST)):
            require_current()
            c.require_selected_cold_process(adb, None)
            c.need(run.installed_hash(name) == installed[name] and c.sha(retained[name]) == pair[name], "A package changed before update")
            flags = c.install_flags(name, installed[name], pair[name], installed[c.TEST], installed[c.APP], require_installed=True)
            c.need(adb("install", *flags, "--no-streaming", retained[name], timeout=145).strip().splitlines()[-1:] == ["Success"],
                   "The exact Settings candidate installation could not be confirmed")
            c.need(run.installed_hash(name) == pair[name], "The installed Settings package differs from the checked candidate")
        c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})" and
               c.recipe_private_scopes(adb) == scopes and run.installed_hash(c.APP) == pair[c.APP],
               "The exact packages or pre-existing synthetic scopes changed")
        if corrected:
            c.need(c.read_selected_history_record(private, "files/library-settings/active-library", 320) == initial_pointer,
                   "The original Default pointer changed during the test-only update")
        require_clean_working_scratch(private)
        folder = "PristinePage-tree-" + uuid4().hex[:12]
        phase = "instrumentation-unconfirmed"
        try:
            outcome = exercise(run, adb, private, folder, fixtures, beginning, actual_grants, require_current, spend,
                               initial_pointer=initial_pointer)
            phase = "move-readback-verified-preservation-pending"
            c.need(scopes <= c.recipe_private_scopes(adb), "The earlier synthetic fixture scopes are no longer present")
            require_current()
            final = preserve_spent_recipes(raw, adb, c.read_app_persisted_grants(adb), expected_grants)
            c.need(final == protected, "The prior spent recipe publications changed during the Settings Move")
            if corrected:
                after = c.observe_move_folders(adb, protected_folder, artifacts["sourceInventory"], artifacts["destinationInventory"])
                c.need(after == failed_folders, "The fresh witness changed either previously retained folder")
                run.save(run.path("prior-fixtures-after.json"), after, durable=True)
            run.save(run.path("retained-recipes-after.json"), final, durable=True)
            run.save(run.path("outcomes.json"), outcome, durable=True)
        except Exception as failure:
            try:
                if phase == "instrumentation-unconfirmed" and run.path("settings-move-instrumentation.txt").is_file():
                    phase = "instrumentation-returned"
                record_settings_refusal(run, phase, failure)
            except Exception as evidence_error:
                failure.add_note(f"The Settings refusal record could not be saved: {type(evidence_error).__name__}")
            raise
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified the ordinary Settings Move, acknowledgments, predecessor and unchanged source inventory.", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 4 and not (len(sys.argv) == 5 and sys.argv[4] == "--after-open-race"):
        raise SystemExit("Supply the exact build receipt, its SHA-256, and the released process diagnostic manifest")
    main(Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3]), corrected=len(sys.argv) == 5)
