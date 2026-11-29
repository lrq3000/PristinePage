"""Read the spent ordinary Default Move on a later LDPlayer boot; never install or launch either package."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from run_ordinary_default_move_ldplayer import c, observe_success
from run_retained_default_move_ldplayer import (CONFIRM, INSTALL, LAUNCH, PICKER, PURPOSE, RETAINED_CASE, RETAINED_CLOSE_CASE,
    destination_snapshot, last_event, observe_destination, package_starts, require_local_transport, require_released_slot)


ADMISSION = "ordinary-default-populated-move-retained-terminal-readback-v1"


def readback_anchors(storage, name, digest):
    c.need(re.fullmatch(r"picker-adapter-retained-default-move-[a-f0-9]{12}", name) and
           re.fullmatch(r"[a-f0-9]{64}", digest), "Require the exact stopped confirmation evidence")
    raw = storage / name
    receipt = raw / f"{name}-stopped-verification-release.json"
    c.need(c.sha(receipt) == digest, "The stopped verification receipt changed")
    proof = json.loads(receipt.read_bytes())
    generation = proof["generation"]
    claim = proof["preState"]
    released = proof["stoppedRecord"]
    c.need(proof["stage"] == "verification-only-after-external-stop" and
           all(proof[key] is False for key in ("storageDeleted", "quitSent", "replayPermitted", "independentReadbackComplete")) and
           proof["exactConfirmedJourney"] is True and claim["generation"] == released["generation"] == generation and
           released["runtime_evidence"] == str(receipt.resolve()), "The prior run did not end in the required verification-only release")
    c.verify_released_independent_guest(claim, released)

    def read(suffix):
        path = raw / f"{name}-{suffix}"
        data = path.read_bytes()
        c.need(c.sha256(data).hexdigest() == proof["evidenceSha256"][suffix], "A retained terminal record changed")
        return data

    assets = json.loads(read("artifacts.json"))
    folder, review = assets["folder"], assets["review"]
    c.independent_fixture_children(folder)
    for admission in (LAUNCH, INSTALL, PICKER, CONFIRM):
        path = storage / f"settings-retry-spent-{admission}.json"
        c.need(c.sha(path) == proof["evidenceSha256"][admission] and json.loads(path.read_bytes())["generation"] == generation,
               "The exact spent admissions changed")
    starts = json.loads(read("ordinary-move-package-starts.json"))
    picker = json.loads(read("ordinary-move-picker-close-package-starts.json"))
    boot = starts["boot"]
    c.need(boot == picker["boot"] and re.fullmatch(r"[1-9][0-9]{0,9}", boot) and int(boot) < 2**31 and
           len(starts["starts"]) == 2 and starts["starts"][:1] == picker["starts"] and starts["writerPid"] != picker["writerPid"] and
           c.read_results(read("ordinary-move-instrumentation.txt").decode("utf8"), (RETAINED_CASE,)) == ([RETAINED_CASE], []) and
           c.read_results(read("ordinary-move-picker-close-instrumentation.txt").decode("utf8"), (RETAINED_CLOSE_CASE,)) ==
               ([RETAINED_CLOSE_CASE], []), "Missing the two exact closed native cases")
    original = storage / review["failedRun"]
    original_name = original.name
    c.need(re.fullmatch(r"picker-adapter-ordinary-default-move-[a-f0-9]{12}", original_name), "Unexpected earlier fixture receipt")
    inputs, observed = (original / f"{original_name}-{key}.json" for key in ("artifacts", "ordinary-move-before"))
    c.need(c.sha(inputs) == review["failedInputsSha256"] and c.sha(observed) == review["failedSnapshotSha256"],
           "The separate spent destination cannot be authenticated")
    old = json.loads(inputs.read_bytes())
    baseline = destination_snapshot(json.loads(observed.read_bytes()))
    before = destination_snapshot(json.loads(read("ordinary-move-before.json")))
    return receipt, released, read, assets, before, old, baseline, int(boot)


def main(args):
    c.need(__debug__ and len(args) == 3 and Path.cwd().resolve() == c.ROOT and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES) and shutil.which("sqlite3"),
           "Require the exact local readback and verified scoped transport")
    name, digest, head = args
    c.need(re.fullmatch(r"[a-f0-9]{40}", head) and
           subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], text=True).strip() == head and
           not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain", "--", "validation/storage"]),
           "Readback runner or its reviewed host dependencies changed")
    storage = c.ROOT / "validation/raw/storage"
    receipt, released, read, assets, before, old, baseline, writer_boot = readback_anchors(storage, name, digest)
    traces = [json.loads(line) for line in read("commands.jsonl").splitlines()]
    fork = next(i for i, row in enumerate(traces) if "instrument" in row["argv"] and RETAINED_CASE in row["argv"])
    prior_target = [str(Path(released["installation"]) / "adb.exe"), "-s", released["serial"]]

    def historical(*cmd, **_options):
        hits = [row["stdout"] for row in traces[fork + 1:] if row["argv"] == [*prior_target, *cmd] and row["exit"] == 0]
        c.need(hits and len(set(hits)) == 1, "The writer boot did not establish a stable exact readback value")
        return hits[0]

    label = "picker-adapter-retained-default-move-readback-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, released["name"], raw, "pristinepage-default-move-readback-" + os.environ["OPENCODE_SESSION_ID"])
    spent = storage / f"settings-retry-spent-{ADMISSION}.json"

    def admit(record):
        c.need(c.sha(receipt) == digest and record == released and not spent.exists() and
               min(shutil.disk_usage(p).free for p in (c.ROOT, ns["CONSOLE"].parent / "vms")) >= 13 * 1024**3,
               "Released confirmation receipt, readback spend, or disk headroom changed")
        require_local_transport(record)

    def spend(generation):
        c.spend_settings_retry(storage, ADMISSION, dict(generation=generation, prior=receipt.name, priorSha256=digest, readOnly=True))

    require_released_slot(ns["COORD"])
    raw.mkdir()
    with (raw / f"{label}-artifacts.json").open("x", encoding="ascii") as file:
        json.dump(dict(prior=name, priorSha256=digest, priorBoot=writer_boot, installed=assets["review"]["sha256"], readOnly=True), file)
        file.flush()
        os.fsync(file.fileno())
    Run = c.run_type(ns, purpose=PURPOSE, operation="PristinePage completed Default Move non-writing readback",
                     admit_released=admit, before_claim=spend)
    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        target = [ns["ADB"], "-s", run.serial]
        adb = lambda *argv, **options: run.command([*target, *argv], **options)
        private = lambda *argv: adb("shell", "run-as", c.APP, *argv)
        boot_cmd = ("shell", "settings", "get", "global", "boot_count")
        boot = adb(*boot_cmd).strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", boot) and writer_boot < int(boot) < 2**31, "Expected a positively later boot")
        anchor = last_event(adb)

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28 and adb(*boot_cmd).strip() == boot, "Readback boot changed")
            c.require_selected_cold_process(adb, None)
            c.need(not package_starts(adb, anchor), "A scoped package started during the non-writing observation")

        current()
        c.need({pkg: run.installed_hash(pkg) for pkg in (c.APP, c.TEST)} == assets["review"]["sha256"], "Exact installed pair changed")
        before_pointer = historical("shell", "run-as", c.APP, "head", "-c", "321", "files/library-settings/active-library")
        grants = c.read_app_persisted_grants(historical, with_created=True)
        outcome = observe_success(run, adb, private, target, writer_boot, assets["folder"], assets["inventory"], before,
                                  storage / name / "synthetic-predecessor")
        operation = outcome["operation"]
        for key, leaf, bound in (
            ("intent", "move-default-populated.intent", 8193),
            ("completion", "move-default-populated.complete", 513),
            ("acknowledgment", "move-default-populated.ack", 513),
        ):
            path = f"files/library-default-populated-move-v1/{operation}/{leaf}"
            c.need(outcome["private"][key] == historical("shell", "run-as", c.APP, "head", "-c", str(bound), path),
                   "Move terminal record changed across boot")
        for suffix in ("source", "child"):
            leaf = f"default-move-{suffix}.sqlite"
            c.need(c.sha(run.path(leaf)) == c.sha256(read(leaf)).hexdigest(), "A closed Move catalog changed across boot")
        prior_original = c.read_stable_move_leaf(lambda *argv: historical("shell", "run-as", c.APP, *argv),
                                                 outcome["originalPath"], 81, text=False)[1]
        c.need(outcome["pointer"] == before_pointer and outcome["grants"] == grants and
               outcome["original"] == prior_original and
               observe_destination(adb, old["folder"], old["inventory"]) == baseline,
               "Move selection, exact grant, original or earlier spent destination changed across boot")
        current()
        c.need({pkg: run.installed_hash(pkg) for pkg in (c.APP, c.TEST)} == assets["review"]["sha256"], "Exact installed pair changed")
        run.save(run.path("outcome.json"), dict(outcome, writerBoot=writer_boot, readbackBoot=int(boot),
                 appLaunchDispatched=False, installDispatched=False, providerWriterDispatched=False,
                 scopedProcessesAbsentDuringObservation=True, bootWideProcessAbsenceEstablished=False,
                 separateSpentDestinationPreserved=True), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified the spent Default Move and both retained copies on a later boot without package launch or replay.")


if __name__ == "__main__":
    main(sys.argv[1:])
