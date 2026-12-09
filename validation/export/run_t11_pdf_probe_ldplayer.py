"""Measure the native PDF writer envelope on one exclusively claimed LDPlayer API 28 guest.

Installs the image module's self-target test APK only, runs the mixed-aspect PDF write/readback probe, and keeps
the instrumentation profile string. No app install, external provider or model is involved.
"""

import argparse
import json
import os
from pathlib import Path
import re
import sys
import uuid

if not __debug__:
    raise RuntimeError("Optimized Python is prohibited by the allocator")

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "providers"))
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import TEST, load_allocator, need, run_type, sha

PURPOSE = "pristinepage-t11-pdf-profile"
CASE = "app.pristinepage.image.export.AlbumPdfExportTest#recordMemoryThroughRepeatedMixedAspectCandidateWritesAndReadback"
APK = Path(r"validation/raw/export/apk-by-sha256/7ea91287f252fc66e16ab06b7aeb10e4c71d635cf5a142f34aec3de8170d0d20.apk")


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t11-[a-f0-9]{12}", args.guest), "Require the new T-11 guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess_head()
    dirty = subprocess_run(["git", "status", "--porcelain", "--untracked-files=all"])
    need(dirty.strip() == "", f"The candidate worktree is dirty:\n{dirty}")
    apk = (root / APK).resolve(strict=True)
    need(sha(apk) == "7ea91287f252fc66e16ab06b7aeb10e4c71d635cf5a142f34aec3de8170d0d20",
         "The retained image test APK changed")
    output = root / "validation/raw/export" / f"t11-pdf-probe-{uuid.uuid4().hex[:12]}"
    need(root in output.resolve().parents, "Evidence must stay in the local worktree")
    output.mkdir(parents=True)
    print(f"Evidence: {output}", flush=True)

    prefix = f"picker-adapter-{args.guest[-12:]}"
    (output / f"{prefix}-artifacts.json").write_text(json.dumps({
        "apk": {"path": str(apk), "sha256": sha(apk), "bytes": apk.stat().st_size}, "runnerHead": head,
    }, indent=2), encoding="utf-8")
    owner = f"t11-{os.environ.get('OPENCODE_SESSION_ID', 'local')}"
    ns = load_allocator(root, args.guest, output, owner)
    run = run_type(ns, purpose=PURPOSE, operation="T-11 PDF writer envelope probe",
                   fresh_disk_floor_gib=16)(prefix, None, 0)
    try:
        run.prepare(True, None, True)
        adb = [ns["ADB"], "-s", run.serial]
        need(run.owned().get("api") == 28, "The PDF profile requires API 28")
        verify_target(run, ns)
        installed = run.command([*adb, "install", "-r", "--no-streaming", str(apk)], timeout=240)
        need(installed.strip().splitlines()[-1:] == ["Success"], "The image test APK install was not acknowledged")
        need(run.installed_hash(TEST) == sha(apk), "Installed image test APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", TEST]).splitlines()
        need(registry == [f"instrumentation:{TEST}/androidx.test.runner.AndroidJUnitRunner (target={TEST})"],
             "Wrong self-target test registration")
        run.command([*adb, "shell", "pm", "clear", TEST], timeout=60, allowed=(0, 1))
        result = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", CASE,
                              f"{TEST}/androidx.test.runner.AndroidJUnitRunner"], timeout=420)
        (output / "instrumentation.txt").write_text(result, encoding="utf-8")
        need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result), "The PDF profile probe did not pass")
        profile = re.search(r"(?ms)^INSTRUMENTATION_RESULT: pristinepage_pdf_profile=(.*?)(?=^\w|\Z)", result)
        need(profile is not None, "The instrumentation profile string is missing")
        (output / "profile.txt").write_text(profile.group(1), encoding="utf-8")
        run.save(run.path("profile.json"), {"sourceCommit": head, "apk": sha(apk),
                                            "profile": profile.group(1), "case": CASE}, durable=True)
        print(profile.group(1), flush=True)
    finally:
        run.command([*adb, "shell", "pm", "clear", TEST], timeout=60, allowed=(0, 1)) if "adb" in locals() else None
        run.close_owned()


def subprocess_head():
    import subprocess
    return subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()


def subprocess_run(args):
    import subprocess
    return subprocess.run(args, capture_output=True, text=True, check=True).stdout


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Guest name: agent-pristinepage-t11-<12 hex>")
    run_guest(parser.parse_args())
