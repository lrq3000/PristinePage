"""Run the two real curve editor journeys on one explicitly authorised fresh LDPlayer guest."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid

if not __debug__:
    raise RuntimeError("Optimized Python is prohibited by the allocator")

VALIDATION = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(VALIDATION / directory) for directory in ("providers", "storage")]
from prepare_ocr_local_app import RAW, REBUILT_STAGE
from retain_test_apk import retain_apk
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, exact_apk, load_allocator, need, passed_case, run_type, sha


CASES = (
    ("manual", "visibleManualSideBowRendersSavesReopensAndExports"),
    ("bezier", "visibleBezierTangentBowRendersSavesReopensAndExports"),
)
CLASS = "app.pristinepage.EditorShapeScreenTest"
FRESH_DISK_GIB = 16


def exercise(run, ns, adb, mode, method):
    verify_target(run, ns)
    evidence_id = uuid.uuid4().hex[:12]
    transcript = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", f"{CLASS}#{method}",
                              "-e", "curveEvidence", evidence_id, RUNNER], timeout=180, allowed=(0, 1))
    verify_target(run, ns)
    logs = run.command([*adb, "logcat", "-d", "-v", "threadtime", "-s", "PristineCurveWitness:I", "*:S"])
    captures = []
    for phase in ("preview", "reopened", "export"):
        label = f"{mode}-{phase}"
        if not any(line.endswith(f"{evidence_id} {label}") for line in logs.splitlines()):
            continue
        image = run.path(f"{label}.png")
        command = [*adb, "exec-out", "run-as", APP, "cat", f"cache/curve-evidence/{evidence_id}/{label}.png"]
        with image.open("xb") as stream:
            subprocess.run(command, stdout=stream, stderr=subprocess.PIPE, timeout=30, check=True)
        with image.open("rb") as stream:
            need(stream.read(8) == b"\x89PNG\r\n\x1a\n", "Invalid screenshot")
        captures.append(run.evidence(image))
    run.save(run.path(f"{mode}-result.json"), {
        "method": method, "passed": passed_case(transcript, (CLASS, method)), "screenshots": captures,
    }, durable=True)
    need(passed_case(transcript, (CLASS, method)) and len(captures) == 3, f"{mode} editor journey incomplete")


def main(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-curve-[a-f0-9]{12}", args.guest), "Require the unique fresh curve guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True, timeout=15).stdout.strip()
    need(re.fullmatch(r"[a-f0-9]{40}", args.commit) and head == args.commit, "Wrong exact source commit")
    changes = subprocess.run(["git", "status", "--porcelain"], capture_output=True, text=True, check=True, timeout=15).stdout
    need(not changes.strip(), "The exact candidate must be committed and free of unstaged source edits")
    packages = (
        (APP, "app/build/outputs/apk/debug/app-debug.apk", args.app_sha256, False),
        (TEST, "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", args.test_sha256, True),
    )
    artifacts = {}
    for package, relative, digest, is_test in packages:
        path = (root / relative).resolve(strict=True)
        need(path == root / relative, "APK is outside the authorised output path")
        artifacts[package] = {**exact_apk(path, digest, RAW / REBUILT_STAGE, is_test),
                              "bytes": path.stat().st_size, "path": relative}
    prefix = f"picker-adapter-curve-{uuid.uuid4().hex[:12]}"
    output = root / ".local-evidence" / "curve-envelope" / prefix
    need(output.resolve() == output, "Device evidence must stay inside the worktree")
    output.mkdir(parents=True)
    retained = root / "validation" / "raw" / "storage" / prefix
    need(retained.resolve() == retained, "Retained APKs must stay inside the worktree")
    retained.mkdir(parents=True)
    for package, relative, digest, _ in packages:
        target = retained / f"{package}.apk"
        retain_apk(root / relative, target, digest)
        artifacts[package]["retainedPath"] = target.relative_to(root).as_posix()
    with (output / f"{prefix}-artifacts.json").open("x", encoding="utf-8") as file:
        json.dump({"commit": head, "artifacts": artifacts}, file, indent=2)
    print(f"Evidence: {output}", flush=True)
    ns = load_allocator(root, args.guest, output, f"curve-{os.environ['OPENCODE_SESSION_ID']}")

    def record_capacity(generation):
        # The allocator calls this while holding its lock, immediately before saving the claim.
        free = {name: shutil.disk_usage(path).free
                for name, path in (("worktree", root), ("guestDisks", ns["CONSOLE"].parent / "vms"))}
        need(min(free.values()) >= FRESH_DISK_GIB << 30, "Disk below the fresh-guest preflight")
        with (output / "claim-capacity.json").open("x", encoding="utf-8") as file:
            json.dump({"generation": generation, "freeBytes": free, "floorGiB": 8, "preflightGiB": FRESH_DISK_GIB}, file)

    run = run_type(ns, purpose="pristinepage-curve-admission", operation="PristinePage curve edit journeys",
                   fresh_disk_floor_gib=FRESH_DISK_GIB, add_statuses=(0, 1, 2, 4),
                   before_claim=record_capacity)(prefix, None, 2)
    try:
        run.prepare(create=True, recovery=None, enable_adb=True)
        verify_target(run, ns)
        adb = [ns["ADB"], "-s", run.serial]
        # A successful scoped listing admits both packages only when positively absent, before either install.
        listing = run.command([*adb, "shell", "pm", "list", "packages", APP]).splitlines()
        need(not listing, "The scoped listing did not positively establish absence of both packages")
        run.save(run.path("before-install.json"), {"serial": run.serial, "packageListing": listing}, durable=True)
        installed = {}
        for package, _, digest, is_test in packages:
            verify_target(run, ns)
            path = root / artifacts[package]["retainedPath"]
            need(sha(path) == digest, "APK identity changed immediately before install")
            flags = ["-t"] if is_test else []
            result = run.command([*adb, "install", *flags, "-R", "--no-streaming", path], timeout=180)
            need(result.strip().splitlines()[-1:] == ["Success"], "Scoped install was not acknowledged")
            installed[package] = run.installed_hash(package)
            need(installed[package] == digest, "The installed APK differs from the verified bytes")
        registration = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registration == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong test registration")
        run.save(run.path("installed.json"), {"sha256": installed, "registration": registration}, durable=True)
        for mode, method in CASES:
            exercise(run, ns, adb, mode, method)
        verify_target(run, ns)
        final = {package: run.installed_hash(package) for package in installed}
        need(final == installed, "Installed APK pair changed during the journeys")
        run.save(run.path("run-complete.json"), {"commit": head, "installed": final, "cases": [method for _, method in CASES]}, durable=True)
    finally:
        run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest")
    parser.add_argument("commit")
    parser.add_argument("app_sha256")
    parser.add_argument("test_sha256")
    main(parser.parse_args())
