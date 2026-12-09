"""Measure the native PDF writer envelope on one exclusively claimed LDPlayer API 28 guest.

Installs the image module's self-target test APK only, runs one named mixed-aspect PDF write/readback case, and
keeps the instrumentation profile string. No app install, external provider or model is involved.

The APK and case are explicit so a diagnostic sampling case and the product profile case share the same guarded
runner without reusing a mutable build output.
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
DEFAULT_CASE = "app.pristinepage.image.export.AlbumPdfExportTest#recordMemoryThroughRepeatedMixedAspectCandidateWritesAndReadback"


def drop_package(run, adb, package):
    """Uninstall only when present; pm uninstall of an absent package exits 255."""
    present = run.command([*adb, "shell", "pm", "list", "packages", package], timeout=30)
    if f"package:{package}" in present.splitlines():
        run.command([*adb, "shell", "pm", "uninstall", package], timeout=60)


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t11-[a-f0-9]{12}", args.guest), "Require the new T-11 guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    need(re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", args.label), "Require a bounded lowercase evidence label")
    need(re.fullmatch(r"[0-9a-f]{64}", args.sha256), "Require the exact retained APK SHA-256")
    head = subprocess_head()
    dirty = subprocess_run(["git", "status", "--porcelain", "--untracked-files=all"])
    need(dirty.strip() == "", f"The candidate worktree is dirty:\n{dirty}")
    apk = (root / args.apk).resolve(strict=True)
    need(root in apk.parents, "The test APK must stay in the local worktree")
    need(sha(apk) == args.sha256, "The retained image test APK changed")
    output = root / "validation/raw/export" / f"t11-pdf-{args.label}-{uuid.uuid4().hex[:12]}"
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
        # A released guest already has local ADB enabled; re-running the config
        # rewrite refuses by design because there is no disabled setting to patch.
        run.prepare(not args.reuse, None, not args.reuse)
        adb = [ns["ADB"], "-s", run.serial]
        need(run.owned().get("api") == 28, "The PDF profile requires API 28")
        verify_target(run, ns)
        # The app test pair may have installed the same test package with a
        # different target; remove it before the image self-target APK.
        drop_package(run, adb, TEST)
        installed = run.command([*adb, "install", "-r", "--no-streaming", str(apk)], timeout=240)
        need(installed.strip().splitlines()[-1:] == ["Success"], "The image test APK install was not acknowledged")
        need(run.installed_hash(TEST) == sha(apk), "Installed image test APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", TEST]).splitlines()
        need(registry == [f"instrumentation:{TEST}/androidx.test.runner.AndroidJUnitRunner (target={TEST})"],
             "Wrong self-target test registration")
        run.command([*adb, "shell", "pm", "clear", TEST], timeout=60, allowed=(0, 1))
        result = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", args.case,
                              f"{TEST}/androidx.test.runner.AndroidJUnitRunner"], timeout=420)
        (output / "instrumentation.txt").write_text(result, encoding="utf-8")
        need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result), "The PDF probe case did not pass")
        profile = re.search(r"(?ms)^INSTRUMENTATION_RESULT: pristinepage_pdf_profile=(.*?)(?=^INSTRUMENTATION_(?:STATUS|CODE|RESULT)|\Z)", result)
        need(profile is not None, "The instrumentation profile string is missing")
        (output / "profile.txt").write_text(profile.group(1), encoding="utf-8")
        run.save(run.path("profile.json"), {"sourceCommit": head, "apk": sha(apk),
                                            "profile": profile.group(1), "case": args.case}, durable=True)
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
    parser.add_argument("--apk", required=True, help="Retained test APK path relative to the worktree")
    parser.add_argument("--sha256", required=True, help="Exact retained test APK SHA-256")
    parser.add_argument("--case", default=DEFAULT_CASE, help="Instrumentation class#method")
    parser.add_argument("--label", default="probe", help="Bounded evidence label")
    parser.add_argument("--reuse", action="store_true", help="Reuse the stopped-released T-11 guest")
    run_guest(parser.parse_args())
