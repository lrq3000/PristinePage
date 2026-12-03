"""Reproduce the batch-editing journey on the released PristinePage qualification guest."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import uuid

if not __debug__:
    raise RuntimeError("Optimized Python is prohibited by the allocator")

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "providers"))
from prepare_ocr_local_app import RAW, REBUILT_STAGE
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, exact_apk, install_flags, load_allocator, need, passed_case, run_type, sha


PURPOSE = "pristinepage-0.10.1-device-qualification"
JOURNEY = "app.pristinepage.library.BatchEditingJourneyTest"
SAVE = (JOURNEY, "changingSelectionSavesAndReopensTheExactPagesWithOneUndo")
CONFLICT = (JOURNEY, "conflictKeepsDraftAndReadbackAllowsExplicitRetryAfterOnlyTheTitleChanged")
ACTIVATION = ("app.pristinepage.ApplicationCompositionTest", "batchDonePreviewAndUndoCannotDeliverAfterTheirIssuingActivationChanges")


def screenshot(run, adb, evidence_id, phase):
    source = f"cache/batch-edit-evidence/{evidence_id}/{phase}.png"
    destination = run.path(f"{evidence_id}-{phase}.png")
    command = [*adb, "exec-out", "run-as", APP, "cat", source]
    with destination.open("xb") as stream:
        subprocess.run(command, stdout=stream, stderr=subprocess.PIPE, timeout=30, check=True)
    with destination.open("rb") as stream:
        need(stream.read(8) == b"\x89PNG\r\n\x1a\n", "The captured screenshot is not a PNG")
    return {"argv": list(map(str, command)), **run.evidence(destination)}


def exercise(run, ns, adb, case, phases=(), font=None):
    verify_target(run, ns, retry_empty_serial=True)
    evidence_id = uuid.uuid4().hex[:12]
    args = [*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", "#".join(case)]
    if phases:
        args += ["-e", "batchEvidence", evidence_id]
    if font is not None:
        args += ["-e", "batchFontScale", font]
    output = run.command([*args, RUNNER], timeout=240, allowed=(0, 1))
    if phases:
        verify_target(run, ns, retry_empty_serial=True)
        stream = run.command([*adb, "logcat", "-d", "-v", "threadtime", "-s", "PristineBatchWitness:I", "*:S"])
        lines = [line for line in stream.splitlines() if evidence_id in line]
        # Preserve any reached screenshots on assertion failure before inspecting the final result.
        completed = [phase for phase in phases if any(line.endswith(f"{evidence_id} {phase}") for line in lines)]
        captures = [screenshot(run, adb, evidence_id, phase) for phase in completed]
        run.save(run.path(f"{evidence_id}-evidence.json"), {
            "case": "#".join(case), "fontScale": font, "logcat": lines, "screenshots": captures,
        }, durable=True)
        need(tuple(completed) == phases, "The journey did not reach every required screenshot")
    need(passed_case(output, case), f"Exact instrumented case failed: {'#'.join(case)}")
    print(f"PASS {case[1]}, font scale {font or 'guest default'}", flush=True)


def claim_when_released(run):
    deadline = time.monotonic() + 180
    announced = False
    while True:
        try:
            run.prepare(False, None, False)
            return
        except FileExistsError as error:
            if run.claimed or Path(error.filename) != run.lock or time.monotonic() >= deadline:
                raise
            if not announced:
                print("Waiting for the existing LDPlayer allocation lock to be released.", flush=True)
                announced = True
            time.sleep(3)


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-qual-[a-f0-9]{12}", args.guest), "Require the released qualification guest")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    app = (root / "app/build/outputs/apk/debug/app-debug.apk").resolve(strict=True)
    test = (root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk").resolve(strict=True)
    need(app.is_relative_to(root) and test.is_relative_to(root), "The two APKs must be built in this worktree")
    stage = RAW / REBUILT_STAGE
    app_proof = exact_apk(app, args.app_sha256, stage, False)
    test_proof = exact_apk(test, args.test_sha256, stage, True)
    # Compare against this build's metadata so the journey remains usable in later versions.
    elements = json.loads(app.with_name("output-metadata.json").read_text(encoding="utf-8"))["elements"]
    need(len(elements) == 1, "Unexpected debug output count")
    version = elements[0]
    need(f"versionCode='{version['versionCode']}' versionName='{version['versionName']}'" in app_proof["badging"],
         "Debug output metadata and APK disagree")

    prefix = "picker-adapter-fr17"
    output = RAW.parent / "storage" / f"{prefix}-{uuid.uuid4().hex[:12]}"
    need(output.resolve() == output, "Device evidence must stay in the local worktree")
    output.mkdir(parents=True)
    with (output / f"{prefix}-artifacts.json").open("x", encoding="utf-8") as evidence:
        json.dump({"apks": [app_proof, test_proof]}, evidence, indent=2)
    print(f"Evidence: {output}", flush=True)
    ns = load_allocator(root, args.guest, output, f"fr17-{os.environ['OPENCODE_SESSION_ID']}")

    def admit(record):
        need(record["purpose"] == PURPOSE and Path(record["worktree"]).name == "device-qualification",
             "This is not the released qualification guest")
        need(min(shutil.disk_usage(root).free, shutil.disk_usage(ns["CONSOLE"].parent / "vms").free) >= 15 * 1024**3,
             "Insufficient disk for a retained qualification guest")

    run = run_type(ns, purpose=PURPOSE, operation="PristinePage FR-17 batch-editing journey", admit_released=admit)(prefix, None, 0)
    try:
        claim_when_released(run)
        verify_target(run, ns)
        adb = [ns["ADB"], "-s", run.serial]
        before = {package: run.installed_hash(package) for package in (APP, TEST)}
        previous = {APP: args.previous_app, TEST: args.previous_test}
        current = {APP: args.app_sha256, TEST: args.test_sha256}
        need(before in (previous, current), "The installed pair is neither the admitted predecessor nor this candidate")
        for package, path in ((APP, app), (TEST, test)):
            flags = install_flags(package, before[package], current[package], args.previous_test, args.previous_app,
                                  require_installed=True)
            if flags is not None:
                verify_target(run, ns)
                need(sha(path) == current[package], "APK identity changed immediately before install")
                result = run.command([*adb, "install", *flags, "--no-streaming", path], timeout=180)
                need(result.strip().splitlines()[-1:] == ["Success"], "Scoped update was not acknowledged")
            need(run.installed_hash(package) == current[package], "Installed APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registry == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong test registration")
        run.save(run.path("installed.json"), {"before": before, "after": current, "registration": registry}, durable=True)
        run.command([*adb, "shell", "dumpsys", "package", APP])

        exercise(run, ns, adb, SAVE, ("draft", "saved", "reopened"))
        exercise(run, ns, adb, CONFLICT, ("conflict",))
        exercise(run, ns, adb, ACTIVATION)
        old_font = run.command([*adb, "shell", "settings", "get", "system", "font_scale"]).strip()
        need(old_font == "null" or re.fullmatch(r"[0-9]+(?:\.[0-9]+)?", old_font), "Unrecognized original font scale")
        try:
            run.command([*adb, "shell", "settings", "put", "system", "font_scale", "1.8"])
            exercise(run, ns, adb, SAVE, ("draft", "saved", "reopened"), font="1.8")
        finally:
            verify_target(run, ns)
            restore = ["delete", "system", "font_scale"] if old_font == "null" else ["put", "system", "font_scale", old_font]
            run.command([*adb, "shell", "settings", *restore])
            readback = run.command([*adb, "shell", "settings", "get", "system", "font_scale"]).strip()
            need(readback == old_font, "The guest's original font scale was not restored")
        run.save(run.path("run-complete.json"), {"installed": current, "restoredFontScale": old_font}, durable=True)
    finally:
        run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest")
    parser.add_argument("app_sha256")
    parser.add_argument("test_sha256")
    parser.add_argument("--previous-app", required=True, help="Admitted installed app SHA-256")
    parser.add_argument("--previous-test", required=True, help="Admitted installed test APK SHA-256")
    run_guest(parser.parse_args())
