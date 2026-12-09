"""T-10 visible page commands and the batch cold readback on one exclusively claimed LDPlayer guest.

The journey seeds its own synthetic albums. Phase one saves a batch Done and stops; the host then kills the app
process and runs the second test in a new process to read the saved recipes back. No network, provider asset or
physical device is involved. Evidence stays under validation/raw/ui.
"""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid

if not __debug__:
    raise RuntimeError("Optimized Python is prohibited by the allocator")

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "providers"))
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, load_allocator, need, run_type, sha

PURPOSE = "pristinepage-t10-multipage-command-ui"
JOURNEY = "app.pristinepage.library.PageCommandsJourneyTest"
BATCH = "app.pristinepage.library.BatchEditingJourneyTest"
COLD = "app.pristinepage.library.BatchColdReadbackTest"
BATCH_CASE = f"{BATCH}#changingSelectionSavesAndReopensTheExactPagesWithOneUndo"
COLD_CASE = f"{COLD}#savedBatchDoneIsDurableAndVisibleAfterRelaunch"


def instrument(run, adb, test_class, extra=(), timeout=300):
    argv = [*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", test_class]
    for key, value in extra:
        argv += ["-e", key, value]
    argv.append(RUNNER)
    return run.command(argv, timeout=timeout)


def require_ok(output, count, label):
    need(re.search(rf"(?m)^OK \({count} tests?\)[ \r]*$", output), f"{label}: Android tests did not pass")
    need(not re.search(r"(?m)^(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED):", output),
         f"{label}: instrumentation failed")
    need(output.count("INSTRUMENTATION_STATUS_CODE: 1") >= count, f"{label}: missing started cases")


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t10-[a-f0-9]{12}", args.guest), "Require the new T-10 guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
    need(re.fullmatch(r"[0-9a-f]{40}", head) is not None, "The source commit is unavailable")
    dirty = subprocess.run(["git", "status", "--porcelain", "--", "app", "data", "core", "image-android", "gradle",
                            "validation/ui/run_t10_page_commands_ldplayer.py"],
                           capture_output=True, text=True, check=True).stdout.strip()
    need(dirty == "", f"Product, test or runner sources are dirty:\n{dirty}")
    app = (root / "app/build/outputs/apk/debug/app-debug.apk").resolve(strict=True)
    test = (root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk").resolve(strict=True)
    need(app.is_relative_to(root) and test.is_relative_to(root), "The two APKs must be built in this worktree")
    app_sha, test_sha = sha(app), sha(test)
    output = root / "validation/raw/ui" / f"t10-page-commands-{uuid.uuid4().hex[:12]}"
    need(output.resolve() == output and root in output.resolve().parents, "Evidence must stay in the local worktree")
    output.mkdir(parents=True)
    prefix = f"picker-adapter-{args.guest[-12:]}"
    (output / f"{prefix}-artifacts.json").write_text(json.dumps({
        "app": {"path": str(app), "sha256": app_sha, "bytes": app.stat().st_size},
        "test": {"path": str(test), "sha256": test_sha, "bytes": test.stat().st_size},
        "sourceCommit": head, "sourceDirty": False,
    }, indent=2), encoding="utf-8")
    print(f"Evidence: {output}", flush=True)

    owner = f"t10-{os.environ.get('OPENCODE_SESSION_ID', 'local')}"
    ns = load_allocator(root, args.guest, output, owner)
    run = run_type(ns, purpose=PURPOSE, operation="T-10 page commands and batch cold readback")(prefix, None, 0)
    try:
        run.prepare(not args.reuse, None, not args.reuse)
        adb = [ns["ADB"], "-s", run.serial]
        verify_target(run, ns)
        for package, path, digest in ((APP, app, app_sha), (TEST, test, test_sha)):
            installed = run.command([*adb, "install", "-r", "--no-streaming", str(path)], timeout=240)
            need(installed.strip().splitlines()[-1:] == ["Success"], "The APK install was not acknowledged")
            need(run.installed_hash(package) == digest, "Installed APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registry == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong test registration")
        run.save(run.path("install.json"), {"app": app_sha, "test": test_sha, "registration": registry}, durable=True)

        verify_target(run, ns)
        journey = instrument(run, adb, JOURNEY)
        run.path("journey.txt").write_text(journey, encoding="utf-8")
        require_ok(journey, 2, "page commands")
        run.save(run.path("journey-result.json"), {"case": JOURNEY, "tests": 2, "result": "OK"}, durable=True)

        evidence_id = uuid.uuid4().hex[:12]
        verify_target(run, ns)
        run.command([*adb, "logcat", "-c"])
        batch = instrument(run, adb, BATCH_CASE, (("batchLeaveSaved", "true"), ("batchEvidence", evidence_id)), timeout=360)
        run.path("batch-phase1.txt").write_text(batch, encoding="utf-8")
        require_ok(batch, 1, "batch phase one")
        stream = run.command([*adb, "logcat", "-d", "-v", "threadtime", "-s", "PristineBatchWitness:I", "*:S"])
        run.path("batch-logcat.txt").write_text(stream, encoding="utf-8")
        checkpoints = [line for line in stream.splitlines() if f"{evidence_id} cold-checkpoint" in line]
        need(len(checkpoints) == 1, "The saved-batch checkpoint is missing or ambiguous")
        match = re.search(rf"{evidence_id} cold-checkpoint ([0-9a-f-]{{36}}) ([1-9][0-9]*)", checkpoints[0])
        need(match is not None, "The cold checkpoint does not carry the document and PID")
        document, dead_pid = match[1], match[2]

        run.command([*adb, "shell", "am", "force-stop", APP])
        remaining = run.command([*adb, "shell", "pidof", APP], allowed=(0, 1)).strip()
        need(remaining == "", "The old app process did not exit before the cold readback")
        verify_target(run, ns)

        cold = instrument(run, adb, COLD_CASE,
                          (("batchColdDocument", document), ("batchColdPreviousPid", dead_pid)), timeout=300)
        run.path("cold-readback.txt").write_text(cold, encoding="utf-8")
        require_ok(cold, 1, "cold readback")
        need(run.command([*adb, "shell", "pidof", APP], allowed=(0, 1)).strip() != dead_pid,
             "The readback reused the dead process identity")
        run.save(run.path("run-complete.json"), {
            "app": app_sha, "test": test_sha, "sourceCommit": head, "document": document, "deadPid": dead_pid,
            "journey": "OK (2 tests)", "batch": "OK (1 test)", "cold": "OK (1 test)",
        }, durable=True)
        print(json.dumps({"app": app_sha, "test": test_sha, "document": document, "deadPid": dead_pid}), flush=True)
    finally:
        run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Guest name: agent-pristinepage-t10-<12 hex>")
    parser.add_argument("--reuse", action="store_true", help="Reuse the already provisioned, released guest")
    run_guest(parser.parse_args())




