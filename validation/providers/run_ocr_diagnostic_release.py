"""Verify the exact 0.10.2 app/test pair on the released 0.10.1 LDPlayer guest."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import tempfile
import uuid
from contextlib import closing

from prepare_ocr_local_app import RAW, REBUILT_STAGE
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, exact_apk, install_flags, load_allocator, need, passed_case, run_type, sha


PURPOSE = "pristinepage-0.10.1-device-qualification"
PREDECESSOR = {
    APP: "e2a6e3ba9d23921cffad00c51320bc76fb07ec7f8e05dd5dee203b610de299b1",
    TEST: "e96910aeb70627442395a17a2ad219a2988aa6e96e81b365c2fc280fa0dfeb3a",
}
FIRST_TEST = "3f3bca5524c25778b4436e78c6fc246e1d805f4d4804f55c58a618feec39b745"
DIAGNOSTICS_TEST = "app.pristinepage.ocr.LocalOcrNativeDiagnosticsTest"
CASES = (
    ((DIAGNOSTICS_TEST, "missingPackPathsStayOutOfBothNativeSinks"), ("pre-jni", "missing-pack"), 105),
    ((DIAGNOSTICS_TEST, "normalEnglishRecognitionStaysOutOfNativeSinks"), ("native-recognition",), 105),
    (("app.pristinepage.ocr.LocalOcrImportJourneyTest", "importedScansAreRecognizedAutomaticallyAndHomeOpensTheSecondPage"),
     ("saved-recognition",), 360),
    (("app.pristinepage.CaptureEntryJourneyTest", "actualFilesSelectionCommitsAndReopensTheCompleteSyntheticHdrSource"),
     (), 180),
)


def check_diagnostics(output, case, phases):
    status_items = re.compile(r"(?m)^(INSTRUMENTATION_STATUS: [^\n]*\n)+INSTRUMENTATION_STATUS_CODE: 65[ \t]*\n")
    output = output.replace("\r\n", "\n")
    evidence = {}
    for data in status_items.finditer(output):
        names = re.findall(r"(?m)^INSTRUMENTATION_STATUS: ocrDiagnosticPhase=([a-z-]+)[ \t]*$", data[0])
        counts = re.findall(r"(?m)^INSTRUMENTATION_STATUS: ocrDiagnosticCounts=(\d+):(\d+):(\d+):(\d+)[ \t]*$", data[0])
        need(len(names) == len(counts) == 1 and names[0] not in evidence, "Bad native sink evidence")
        observed = list(map(int, counts[0]))
        need(observed[1::2] == [0, 0], "Native diagnostic disclosure detected")
        need(names[0] != "missing-pack" or observed[0] > 0, "Missing native pack-open message")
        evidence[names[0]] = observed
    need(tuple(evidence) == phases and passed_case(status_items.sub("", output), case),
         "Exact instrumented case or diagnostic phase did not complete")
    return evidence


def inspect_saved_ocr(run, adb):
    evidence_directory = run.raw
    with tempfile.TemporaryDirectory(prefix="ocr-state-", dir=evidence_directory) as scratch:
        run.raw = Path(scratch)
        try:
            path = run.copy_scheduler_database(adb, "databases", "pristinepage.db")
            with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as database:
                rows = database.execute("""SELECT j.state, j.attempt, j.errorCode, w.resultJobId IS NOT NULL
                    FROM Document d JOIN Page p ON p.documentId=d.documentId
                    LEFT JOIN OcrPageWork w ON w.pageId=p.pageId LEFT JOIN Job j ON j.jobId=w.jobId
                    WHERE d.title LIKE 'Synthetic OCR import %' LIMIT 16""").fetchall()
            path = run.copy_scheduler_database(adb, "no_backup", "androidx.work.workdb")
            with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as database:
                wakes = database.execute("""SELECT state, run_attempt_count, COUNT(*) FROM WorkSpec
                    WHERE worker_class_name = ? GROUP BY state, run_attempt_count""",
                    ("app.pristinepage.ocr.SavedOcrPageWorker",)).fetchall()
        finally:
            run.raw = evidence_directory
    run.save(run.path("saved-ocr-state.json"), {"fixturePageStates": rows, "wakeGroups": wakes}, durable=True)
    print(f"Saved OCR fixture page state/starts/error/result: {rows}; wake groups: {wakes}", flush=True)


def exercise(guest, app, app_sha, test, test_sha, inspect_after_timeout=False, native_only=False):
    need(re.fullmatch(r"agent-pristinepage-qual-[a-f0-9]{12}", guest)
         and not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Require the admitted local LDPlayer guest")
    stage = RAW / REBUILT_STAGE
    proofs = {APP: exact_apk(app, app_sha, stage, False), TEST: exact_apk(test, test_sha, stage, True)}
    need("versionCode='27' versionName='0.10.2-debug'" in proofs[APP]["badging"], "Wrong release app version")
    prefix = "picker-adapter-ocr-diagnostics"
    output = RAW.parent / "storage" / (prefix + "-" + uuid.uuid4().hex[:12])
    need(output.resolve() == output, "Device evidence must stay in the local worktree")
    output.mkdir(parents=True)
    with (output / (prefix + "-artifacts.json")).open("x", encoding="utf-8") as evidence:
        json.dump({"apks": list(proofs.values())}, evidence, indent=2)
    ns = load_allocator(Path.cwd().resolve(), guest, output, f"ocr-diagnostic-release-{os.environ['OPENCODE_SESSION_ID']}")

    def admit(record):
        need(Path(record["worktree"]).name == "device-qualification" and record["purpose"] == PURPOSE,
             "This is not the released 0.10.1 qualification guest")
        need(min(shutil.disk_usage(Path.cwd()).free, shutil.disk_usage(ns["CONSOLE"].parent / "vms").free) >= 15 * 1024**3,
             "Insufficient disk for a retained qualification guest")

    # Keep the existing guest purpose and worktree attribution. The allocator scopes every ADB action.
    run = run_type(ns, purpose=PURPOSE, operation="PristinePage native OCR diagnostics", admit_released=admit)(prefix, None, 0)
    try:
        run.prepare(False, None, False)
        verify_target(run, ns)
        adb = [ns["ADB"], "-s", run.serial]
        current = {name: run.installed_hash(name) for name in (APP, TEST)}
        final = {APP: app_sha, TEST: test_sha}
        previous_test = FIRST_TEST if current[APP] == app_sha and current[TEST] == FIRST_TEST else PREDECESSOR[TEST]
        need(current[APP] in (PREDECESSOR[APP], app_sha) and current[TEST] in (previous_test, test_sha),
             "Installed packages do not match the admitted predecessor or candidate")
        if inspect_after_timeout:
            need(current == final, "Inspection requires the already installed exact candidate")
        for name, apk in ((APP, app), (TEST, test)):
            flags = install_flags(name, current[name], final[name], previous_test, PREDECESSOR[APP],
                                  require_installed=True)
            if flags is not None:
                verify_target(run, ns)
                need(sha(apk) == final[name], "APK identity changed immediately before install")
                output_text = run.command([*adb, "install", *flags, "--no-streaming", apk], timeout=180)
                need(output_text.strip().splitlines()[-1:] == ["Success"], "Scoped update was not acknowledged")
            need(run.installed_hash(name) == final[name], "Installed APK is not byte-identical")
        need(run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
             == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong instrumentation registration")
        run.save(run.path("installed.json"), {"before": current, "after": final}, durable=True)
        if inspect_after_timeout:
            verify_target(run, ns)
            inspect_saved_ocr(run, adb)
        for index, (case, phases, timeout) in enumerate(CASES):
            if (inspect_after_timeout and phases) or (native_only and case[0] != DIAGNOSTICS_TEST):
                continue
            verify_target(run, ns)
            output_text = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", "#".join(case), RUNNER],
                                      timeout=timeout, allowed=(0, 1))
            result = check_diagnostics(output_text, case, phases)
            run.save(run.path(f"case-{index}.json"), {"case": "#".join(case), "counts": result}, durable=True)
            print(f"{case[1]}: {result}", flush=True)
    finally:
        run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest")
    parser.add_argument("app", type=lambda p: Path(p).resolve())
    parser.add_argument("app_sha")
    parser.add_argument("test", type=lambda p: Path(p).resolve())
    parser.add_argument("test_sha")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--inspect-after-timeout", action="store_true", help="read saved OCR states and run only the independent Files case")
    mode.add_argument("--native-only", action="store_true", help="run only the named native-boundary tests")
    exercise(**vars(parser.parse_args()))
