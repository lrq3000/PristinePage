"""Verify the exact spent Settings Move after the host lock-label refusal, without launching either app package."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
import json
import os
from pathlib import Path
import re
import sys
from uuid import uuid4

from run_recipe_process_diagnostic_ldplayer import READBACK_RELEASE, reconciled_grant_inventory
from run_settings_move_ldplayer import (
    CASE, CORRECTED_MOVE_SPEND, EARLY_OPEN_RELEASE, GUEST_PURPOSE, admit_early_open_failure, c,
    preserve_spent_recipes, require_local_transport, require_released_slot, retained_pre_open_grants,
    verify_settings_publication,
)


MOVE_RUN = "picker-adapter-settings-move-c5ffd59fdc97"
MOVE_RELEASE = "d406a998410033d7523414a4ef78faa4066b0f1e8a0e021d0e16a692fb8891fd"
STAGE = "files/library-selected-merge-v1/merge-stages"


def exact_output(rows, args):
    outputs = {row["stdout"] for row in rows if row["argv"][3:] == args and row.get("exit") == 0}
    c.need(len(outputs) == 1, "Missing or inconsistent exact observation in the spent Settings trace")
    return next(iter(outputs))


def retained_move(raw):
    anchor = c.settings_run_anchors(raw, MOVE_RELEASE)
    claim, artifacts, initial, fixture, refusal, shutdown = (json.loads(anchor(key)) for key in
        ("claim.json", "artifacts.json", "initial.json", "settings-move-staged.json", "settings-move-refusal.json", "shutdown.json"))
    c.need(artifacts["priorRelease"] == EARLY_OPEN_RELEASE and initial == {"noOrdinarySettings": False, "boot": 10} and
           refusal == dict(lastPhase="instrumentation-returned", failureType="RuntimeError", cutover="unknown",
                           preservation="unverified", replayPermitted=False) and
           claim["generation"] == shutdown["generation"] and shutdown["originalProcesses"] == claim["runtime_processes"] and
           shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False, "The settled-witness refusal is not exact")
    folder, baseline = fixture["folder"], fixture["baseline"]
    c.independent_fixture_children(folder)
    for item in baseline["nodes"].values():
        item["node"] = tuple(item["node"])
    spend = json.loads((raw.parent / f"settings-retry-spent-{CORRECTED_MOVE_SPEND}.json").read_bytes())
    c.need(spend == dict(generation=claim["generation"], folder=folder, boot=initial["boot"]), "The settled witness lost its exact spent admission")
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    prefix = [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]]
    scoped = [row for row in trace if row["argv"][:3] == prefix]
    launches = [index for index, row in enumerate(scoped) if row["argv"][3:6] == ["shell", "am", "instrument"]]
    c.need(len(launches) == 1, "Expected one exact spent Settings instrumentation")
    index = launches[0]
    launch = scoped[index]
    before, after = scoped[:index], scoped[index + 1:]
    transcript = anchor("settings-move-instrumentation.txt")
    c.need(launch["argv"][6:] == ["-w", "-r", "-e", "class", CASE, "-e", "libraryFixtureFolder", folder, c.RUNNER] and
           launch["exit"] == 0 and launch["stdout"] == transcript and c.read_results(transcript, (CASE,)) == ([CASE], []) and
           all(not {"install", "instrument", "push", "mkdir", "rm", "force-stop"}.intersection(row["argv"][3:]) for row in after),
           "The prior launch or postflight is not the exact passed Settings witness")
    original = exact_output(before, ["shell", "run-as", c.APP, "head", "-c", "321", "files/library-settings/active-library"])
    c.need(c.default_settings_pointer_id(original, 1), "The recorded Default predecessor is not exact")
    operation = exact_output(after, ["shell", "run-as", c.APP, "ls", "-A", "-1", STAGE]).strip()
    c.need(re.fullmatch(c.UUID_TEXT, operation) and after[-1]["argv"][3:] ==
           ["shell", "run-as", c.APP, "stat", "-c", "%F:%d:%i:%s:%Y:%Z", "files/library-selected-merge-v1.lock"] and
           re.fullmatch(r"regular empty file:[0-9]+:[1-9][0-9]*:0:[0-9]+:[0-9]+\n", after[-1]["stdout"]),
           "The original host verifier did not stop at the exact empty lock label")
    return anchor, claim, artifacts, folder, operation, original, baseline, before, after


def main():
    c.need(__debug__ and len(sys.argv) == 1 and Path.cwd().resolve() == c.ROOT and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES), "Require the exact worktree and local ADB")
    storage = c.ROOT / "validation/raw/storage"
    prior = storage / MOVE_RUN
    anchor, claim, artifacts, folder, operation, origin, baseline, before, after = retained_move(prior)
    first = storage / "picker-adapter-settings-move-34f054f02a17"
    _, first_artifacts, first_folder, retained_recipes = admit_early_open_failure(first)
    old_baseline = c.settings_run_anchors(storage / "picker-adapter-recipe-readback-98337ebfbd8f", READBACK_RELEASE)
    original_grants = reconciled_grant_inventory(json.loads(row) for row in old_baseline("commands.jsonl").splitlines())

    def from_trace(rows):
        return c.read_app_persisted_grants(lambda *args, **_: exact_output(rows, list(args)))

    pre_move = retained_pre_open_grants(from_trace(before), original_grants, first_folder)
    post_move = from_trace(after)
    first_snapshot = json.loads(anchor("prior-fixtures-before.json"))
    fixtures = [(prior / f"synthetic-{name}", artifacts[f"{name}Inventory"]) for name in ("source", "destination")]
    installed = {name: proof["sha256"] for name, proof in artifacts["proof"].items()}
    manifest = prior / f"{prior.name}-final-manifest.json"
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    label = "picker-adapter-settings-move-readback-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage spent Settings Move readback", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    raw.mkdir()
    run = Run(label, None, 0)
    run.save(run.path("artifacts.json"), dict(priorRelease=MOVE_RELEASE, installedSha256=installed, operation=operation, readOnly=True), durable=True)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == 28 and {name: run.installed_hash(name) for name in installed} == installed,
               "The retained app and test packages changed")

        def adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        def private(*args):
            return adb("shell", "run-as", c.APP, *args)

        def boot():
            value = adb("shell", "settings", "get", "global", "boot_count").strip()
            c.need(re.fullmatch(r"[1-9][0-9]{0,9}", value) and int(value) <= 2**31 - 1, "Readback boot identity unavailable")
            return int(value)

        current_boot = boot()
        c.need(current_boot > 10, "Readback requires a newly claimed boot, not another writer")

        def require_current():
            c.recheck_target(run, ns)
            c.need(boot() == current_boot, "The readback boot changed")
            c.require_selected_cold_process(adb, None)

        require_current()
        c.need(c.read_app_persisted_grants(adb) == post_move, "The Settings Move grants did not survive release")
        results = verify_settings_publication(run, adb, private, folder, fixtures, 10, pre_move, baseline, require_current,
                                              initial_pointer=origin, expected_operation=operation)
        protected = preserve_spent_recipes(storage, adb, post_move, original_grants)
        c.need(protected == retained_recipes == json.loads(anchor("retained-recipes-before.json")), "An earlier recipe publication changed")
        first_after = c.observe_move_folders(adb, first_folder, first_artifacts["sourceInventory"], first_artifacts["destinationInventory"])
        c.need(json.loads(json.dumps(first_after)) == first_snapshot, "The first staged Settings pair changed")
        require_current()
        c.need(c.read_app_persisted_grants(adb) == post_move and
               {name: run.installed_hash(name) for name in installed} == installed, "The exact readback inputs changed")
        run.save(run.path("outcomes.json"), dict(results, readbackBoot=current_boot, earlierFixturesPreserved=True,
                 appLaunched=False, providerWriterLaunched=False), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified the retained Settings Move without installing, opening either app package, or writing a library.", flush=True)


if __name__ == "__main__":
    main()
