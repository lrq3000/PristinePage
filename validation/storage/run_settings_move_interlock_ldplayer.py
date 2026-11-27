"""Run the two existing Move interlock controls in fresh isolated scopes, with no APK replacement."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
import json
import os
from pathlib import Path
import re
import sys
from uuid import uuid4

from run_recipe_process_diagnostic_ldplayer import READBACK_RELEASE, reconciled_grant_inventory
from run_selected_recipe_death_ldplayer import await_writer_exit
from run_settings_move_ldplayer import (
    GUEST_PURPOSE, admit_early_open_failure, c, preserve_spent_recipes, publication_digest, require_guest_documents, require_local_transport,
    require_released_slot, verify_closed_move_catalog,
)
from run_settings_move_readback_ldplayer import MOVE_RUN, retained_move, retry_read_once


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#competingSelectedApplyCannotStrandAnInterruptedMove"
PRIOR = "picker-adapter-settings-move-readback-4279c7cd20f6"
RELEASE = "7ac9d43f0ce69cfb06c5e8590b0875c09a10c97fc27e3159cc76d64764c5f1a1"
PHASES = ("issuing", "adopted")
ISSUING_RUN = "picker-adapter-settings-move-interlock-b32865241882"
ISSUING_RELEASE = "8eb54e354ee786bc342787a90ef44288deeeac6cdbc0b2a0a6f57bf3971d4919"
ADOPTED_REFUSAL_RUN = "picker-adapter-settings-move-interlock-db977dd15f20"
ADOPTED_REFUSAL_RELEASE = "3dbedcc072b4be56597a71ae33b2acbe4cfe5408d44b7df18331e6ad6a1e29db"
ADOPTED_GRANT_RUN = "picker-adapter-settings-move-interlock-1d4b05532d3c"
ADOPTED_GRANT_RELEASE = "12bea93c4a93e478e12c6c53b544a8f5836fd37a9ca8bdf9ec90175114d83166"


def frozen(value):
    """Compare native observations with the exact JSON representation retained by the previous run."""
    return json.loads(json.dumps(value))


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
    folder, source_files, destination_files, operation, baseline, source = attempt
    _, destination_name = c.independent_fixture_children(folder)
    publication = c.observe_move_folders(adb, folder, source_files, destination_files, operation=operation, baseline=baseline)
    destination = f"/sdcard/Documents/{folder}/{destination_name}"
    nodes = {leaf: publication["nodes"][f"{destination}/{leaf}"]["node"][:2] for leaf in publication["payloads"]}
    captured = c.observe_move_private(private, folder, operation, source, publication["payloads"], interlock=True, final_nodes=nodes)
    return publication, captured


def phase_command(folder, phase):
    return ("shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, "-e", "libraryFixtureFolder", folder,
            "-e", "libraryMoveInterruption", phase, c.RUNNER)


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
    attempt = folder, source_files, destination_files, operation, baseline, source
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
    ack = c.verify_move_acknowledgment(pending, captured["active"], records["completion"], captured["acknowledgment"])
    catalog = verify_closed_move_catalog(adb, run.path(f"{phase}-catalog.sqlite"), f"{originals}/{destination_name}",
        operation, published["payloads"], source_fixture / f"catalogs/{source}.sqlite",
        destination_fixture / f"catalogs/{dest}.sqlite")
    require_current()
    c.need(c.read_app_persisted_grants(adb, with_created=True) == starting_grants, "The exact grant inventory changed after interlock recovery")
    run.save(run.path(f"{phase}-verified.json"), dict(operation=operation, private=captured, publication=published, writerBoot=boot,
             acknowledgmentSha256=ack, destinationCatalogSha256=catalog), durable=True)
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
        c.need(c.read_results(output, (CASE,)) == ([CASE], []), f"The {phase} interlock did not pass; do not replay it")
        try:
            await_writer_exit(adb, None)
        except RuntimeError as failure:
            # A returned test is not positive process termination. Capture only the app/test start events for diagnosis.
            try:
                command = ("set -o pipefail; logcat -b events -d -t 150 -v brief -s am_proc_start:I | "
                           r"""grep -E ',app\.pristinepage\.debug(\.test)?(:[^, ]+)?,|$^' || [ "$?" = 1 ]""")
                run.path(f"{phase}-scoped-starts.txt").write_text(adb("shell", command, timeout=15), encoding="utf8")
            except Exception as observation:
                failure.add_note(f"Scoped process start events unavailable: {type(observation).__name__}")
            raise
        require_current()
        c.need(set(private("ls", "-A", "-1", "files").splitlines()) == starting_leaves | {scope} and
               c.read_app_persisted_grants(adb, with_created=True) == starting_grants,
               "The test changed ordinary private leaves or changed retained grants")
        return verify_phase(run, adb, private, require_current, starting_grants, phase, boot, folder, fixtures, baseline)
    except Exception as failure:
        run.save(run.path(f"{phase}-refusal.json"), dict(lastPhase=step, failureType=type(failure).__name__,
                 preservation="unverified", replayPermitted=False), durable=True)
        raise


def main():
    args = sys.argv[1:]
    c.need(__debug__ and args in ([], ["--after-issuing-process-refusal"], ["--reconcile-adopted-picker"],
           ["--after-adopted-grant-observation"]) and Path.cwd().resolve() == c.ROOT and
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
    if args in (["--reconcile-adopted-picker"], ["--after-adopted-grant-observation"]):
        claim, manifest, refused_adopted = retained_adopted_refusal(storage, pair, claim)
        phases = ()
        prior_release = ADOPTED_REFUSAL_RELEASE
    if args == ["--after-adopted-grant-observation"]:
        claim, manifest, grants = retained_adopted_grant(storage, pair, claim, grants, refused_adopted[0])
        prior_release = ADOPTED_GRANT_RELEASE
    phase_spends = tuple(storage / f"settings-retry-spent-settings-move-interlock-{phase}-v1.json" for phase in phases)
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    label = "picker-adapter-settings-move-interlock-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)
        c.need(not any(path.exists() for path in phase_spends), "An interlock control is already spent; do not replay it")

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage Settings Move interlock", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    raw.mkdir()
    with (raw / f"{label}-artifacts.json").open("x", encoding="ascii") as inputs:
        json.dump(dict(priorRelease=prior_release, installedSha256=pair, phases=list(phases), installsPermitted=False), inputs)
        inputs.flush()
        os.fsync(inputs.fileno())
    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == 28 and {name: run.installed_hash(name) for name in pair} == pair,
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

        def require_current():
            c.recheck_target(run, ns)
            c.need(boot() == starting_boot, "The Android boot changed in the interlock batch")
            c.require_selected_cold_process(adb, None)

        require_current()
        original_boot = 15 if prior_release == ADOPTED_GRANT_RELEASE else 14 if refused_adopted is not None else 13 if retained else 12
        c.need(starting_boot > original_boot and adb("shell", "pm", "list", "instrumentation", c.APP).strip() ==
               f"instrumentation:{c.RUNNER} (target={c.APP})", "The interlock entry is not the exact released Android test")
        c.need(c.read_app_persisted_grants(adb, with_created=True) == grants, "The retained exact grant inventory changed")
        leaves = set(private("ls", "-A", "-1", "files").splitlines())
        expected = {f"library-move-interlock-{retained[0]}"} if retained is not None else set()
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

        def check_earlier():
            c.need(frozen(c.observe_move_folders(adb, first_folder, first_build["sourceInventory"], first_build["destinationInventory"])) ==
                   first_baseline and preserve_spent_recipes(storage, adb, tuple(grant[:-1] for grant in grants), original_grants) == recipes,
                   "An earlier retained fixture or spent recipe changed")

        check_ordinary()
        check_earlier()
        first_case = None
        if retained is not None:
            old_folder, old_fixtures, old_baseline, writer_boot = retained
            _, attempt, verified = verify_phase(run, adb, private, require_current, grants, "issuing", writer_boot,
                                                 old_folder, old_fixtures, old_baseline)
            first_case = attempt, verified
        if refused_adopted is not None:
            failed_folder, fixtures, preflight, failed_boot, pinned = refused_adopted
            c.need(first_case is not None and frozen(first_case[1]) == [pinned["publication"], pinned["private"]] and
                   c.observe_move_folders(adb, failed_folder, fixtures[0][1], fixtures[1][1]) == preflight and
                   c.read_app_persisted_grants(adb, with_created=True) == grants,
                   "The failed adopted picker, issuing publication, or prior grants changed")
            require_current()
            c.need({name: run.installed_hash(name) for name in pair} == pair, "The exact installed pair changed during readback")
            run.save(run.path("outcomes.json"), dict(issuingVerified=True, failedAdoptedPickerBoot=failed_boot, readbackBoot=starting_boot,
                unchangedFailedFixture=True, adoptedInterlockVerified=False, appLaunched=False, installsPermitted=False,
                retainedGrantCount=len(grants), replayPermitted=False), durable=True)
            print("Verified the retained adopted picker fixture and issuing outcome without opening either package.", flush=True)
            return
        for phase in phases:
            name = "PristinePage-tree-" + uuid4().hex[:12]
            fixtures = []
            for role, alternate in (("source", True), ("destination", False)):
                target = raw / f"{phase}-{role}"
                fixtures.append((target, c.make_fixture(target, with_scan=True, alternate_scan=alternate, library=str(uuid4()))))
            scope, attempt, verified = exercise_phase(run, adb, private, require_current, grants, leaves, phase, starting_boot, name, fixtures)
            leaves.add(scope)
            if first_case is None:
                first_case = attempt, verified
            else:
                earlier_attempt, earlier_verified = first_case
                c.need(observe_isolated(earlier_attempt, adb, private) == earlier_verified,
                       "The adopted control changed the issuing control's durable evidence")
            c.need(c.read_selected_history_record(private, "files/library-settings/active-library", 320) ==
                   evidence["private"]["active"], "A competing control changed the ordinary Settings pointer")
        check_ordinary()
        check_earlier()
        require_current()
        c.need(c.read_app_persisted_grants(adb, with_created=True) == grants and {name: run.installed_hash(name) for name in pair} == pair,
               "The retained grant inventory or exact package pair changed")
        run.save(run.path("outcomes.json"), dict(phases=list(PHASES), issuingBoot=retained[3] if retained else starting_boot,
                 adoptedBoot=starting_boot, earlierFixturesPreserved=True, providerCallCountProven=False,
                 processDeathExercised=False), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified both issuing and adopted Move interlocks without replaying either control.", flush=True)


if __name__ == "__main__":
    main()
