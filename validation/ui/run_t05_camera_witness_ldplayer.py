"""T-05 synthetic-camera witness on one exclusively claimed LDPlayer guest.

The exact retained APK pair is installed on a fresh API 28 guest whose VM definition has no webcam passthrough.
The real CaptureEntryJourneyTest opens the camera, presses the shutter, saves the committed page through the
wizard, reopens it, and writes the captured JPEG and a receipt into app-private evidence. No webcam, phone,
network input or real photograph is used.
"""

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
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, load_allocator, need, run_type, sha

PURPOSE = "pristinepage-t05-camera-witness"
CASE = "app.pristinepage.CaptureEntryJourneyTest#livePreviewCapturesAndSavesOnePage"
MANIFEST = Path("validation/raw/ui/t05-camera-witness-apks.json")


def instrument(run, adb, timeout=360):
    argv = [*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, RUNNER]
    return run.command(argv, timeout=timeout)


def require_files(manifest, root):
    data = json.loads((root / manifest).read_text(encoding="utf-8"))
    need(Path(data["worktree"]).resolve() == root, "The APK manifest belongs to another worktree")
    retained_root = (root / "validation/raw/ui/apk-by-sha256").resolve()
    for role in ("app", "test"):
        path = (root / data[role]["retained"]).resolve(strict=True)
        need(retained_root in path.parents, f"The {role} APK is outside the digest store")
        need(sha(path) == data[role]["sha256"], f"Retained {role} APK changed")
    ancestry = subprocess.run(["git", "merge-base", "--is-ancestor", data["sourceCommit"], "HEAD"],
                              capture_output=True).returncode
    need(ancestry == 0, "The APK source commit is not an ancestor of the candidate")
    return data, (root / data["app"]["retained"]).resolve(strict=True), (root / data["test"]["retained"]).resolve(strict=True)


def pull_binary(run, adb, remote, destination):
    command = [*adb, "exec-out", "run-as", APP, "cat", remote]
    with destination.open("xb") as stream:
        subprocess.run(command, stdout=stream, stderr=subprocess.PIPE, timeout=60, check=True)
    need(destination.stat().st_size > 0, f"Empty pulled evidence: {remote}")
    return {"path": str(destination), "bytes": destination.stat().st_size, "sha256": sha(destination)}


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t05-[a-f0-9]{12}", args.guest), "Require the new T-05 guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
    dirty = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all"], capture_output=True, text=True,
                           check=True).stdout.strip()
    need(dirty == "", f"The candidate worktree is dirty:\n{dirty}")
    manifest, app, test = require_files(MANIFEST, root)
    output = root / "validation/raw/ui" / f"t05-camera-witness-{uuid.uuid4().hex[:12]}"
    need(output.resolve() == output and root in output.resolve().parents, "Evidence must stay in the local worktree")
    output.mkdir(parents=True)
    print(f"Evidence: {output}", flush=True)

    prefix = f"picker-adapter-{args.guest[-12:]}"
    (output / f"{prefix}-artifacts.json").write_text(json.dumps({
        "app": {"path": str(app), "sha256": manifest["app"]["sha256"], "bytes": app.stat().st_size},
        "test": {"path": str(test), "sha256": manifest["test"]["sha256"], "bytes": test.stat().st_size},
        "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head,
    }, indent=2), encoding="utf-8")
    owner = f"t05-{os.environ.get('OPENCODE_SESSION_ID', 'local')}"
    ns = load_allocator(root, args.guest, output, owner)
    adb = None
    run = run_type(ns, purpose=PURPOSE, operation="T-05 synthetic camera witness",
                   fresh_disk_floor_gib=16)(prefix, None, 0)
    try:
        run.prepare(not args.reuse, None, not args.reuse)
        adb = [ns["ADB"], "-s", run.serial]
        need(run.owned().get("api") == 28, "The synthetic-camera witness requires API 28")
        verify_target(run, ns)
        vbox = ns["CONSOLE"].parent / "vms" / f"leidian{run.index}" / "leidian.vbox"
        need(vbox.is_file(), "The claimed guest definition is absent")
        definition = vbox.read_text(encoding="utf-8", errors="replace")
        passthrough = [line.strip() for line in definition.splitlines()
                       if re.search(r"Webcam|VideoCapture|hostwebcam|USBDevice", line, re.I)]
        need(not passthrough, f"The guest exposes a webcam or USB passthrough: {passthrough}")
        shutil.copyfile(vbox, output / "guest.vbox")
        camera = run.command([*adb, "shell", "dumpsys", "media.camera"], timeout=30)
        (output / "media-camera.txt").write_text(camera, encoding="utf-8")
        devices = re.search(r"Number of camera devices: (\d+)", camera)
        need(devices is not None and 1 <= int(devices[1]) <= 2,
             "The guest camera enumeration is missing or outside the expected built-in count")
        need("EXTERNAL" not in camera, "The guest camera enumeration includes an external device")
        run.save(run.path("synthetic-input.json"), {
            "vmDefinition": str(vbox), "vboxSha256": sha(output / "guest.vbox"),
            "webcamOrUsbPassthrough": passthrough, "cameraDeviceCount": int(devices[1]),
            "mediaCameraCaptured": True, "captureCase": CASE,
            "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head,
        }, durable=True)

        for package, path, digest in ((APP, app, manifest["app"]["sha256"]), (TEST, test, manifest["test"]["sha256"])):
            installed = run.command([*adb, "install", "-r", "--no-streaming", str(path)], timeout=240)
            need(installed.strip().splitlines()[-1:] == ["Success"], "The APK install was not acknowledged")
            need(run.installed_hash(package) == digest, "Installed APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registry == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong test registration")
        run.command([*adb, "shell", "pm", "clear", APP], timeout=60)
        run.command([*adb, "shell", "pm", "grant", APP, "android.permission.CAMERA"], timeout=30)
        granted = run.command([*adb, "shell", "dumpsys", "package", APP])
        need("android.permission.CAMERA" in granted, "The camera permission is not present")
        run.command([*adb, "logcat", "-c"])
        run.save(run.path("install.json"), {"app": manifest["app"], "test": manifest["test"], "registration": registry},
                 durable=True)

        verify_target(run, ns)
        result = instrument(run, adb)
        (output / "instrumentation.txt").write_text(result, encoding="utf-8")
        # Always retain the safe diagnostics, including a failed capture's stage JPEG and the app log.
        evidence_dir = output / "captured"
        evidence_dir.mkdir(exist_ok=True)
        listing = run.command([*adb, "shell", "run-as", APP, "ls", "-1", "cache/t05-capture-witness"],
                              timeout=30, allowed=(0, 1))
        for name in (line.strip() for line in listing.splitlines()):
            if re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.(jpg|json|png)", name):
                pull_binary(run, adb, f"cache/t05-capture-witness/{name}", evidence_dir / name)
        logcat = run.command([*adb, "logcat", "-d", "-v", "threadtime", "-s", "CameraX:*", "PristinePage:*", "*:S"],
                             timeout=30, allowed=(0, 1))
        (output / "logcat.txt").write_text(logcat, encoding="utf-8")
        failure = re.search(r"(?m)^java\.lang\.AssertionError: (.+)$", result)
        need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result),
             f"The camera witness did not pass: {failure.group(1) if failure else 'no assertion detail'}")
        need(not re.search(r"(?m)^(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED):", result),
             "The camera witness failed or aborted")
        fields = dict(re.findall(r"(?m)^INSTRUMENTATION_(?:STATUS|RESULT): ([A-Za-z0-9]+)=(.+)$", result))
        need(fields.get("captureFirstPreview") == "rendered", "The first wizard preview was not rendered")
        need(re.fullmatch(r"[a-f0-9]{64}", fields.get("captureSha256", "")) is not None, "Malformed capture digest")
        need(fields.get("captureReopen") == f"page {fields.get('capturePageId')}",
             "The reopen marker does not name the captured page")
        need(fields.get("captureReopenPage") == fields.get("capturePageId"), "The reopened page identity differs")
        need(fields.get("captureReopenSource") == fields.get("captureSourceId"), "The reopened source identity differs")

        original = run.evidence(evidence_dir / "original.jpg")
        need(original["sha256"] == fields["captureSha256"], "The pulled JPEG is not the captured source")
        parsed = json.loads((evidence_dir / "receipt.json").read_text(encoding="utf-8"))
        need(parsed.get("sha256") == fields["captureSha256"], "The app receipt does not match the captured source")
        need(parsed.get("pageId") == fields.get("capturePageId") and parsed.get("sourceId") == fields.get("captureSourceId"),
             "The app receipt names a different page or source")
        need(parsed.get("byteCount") == original["bytes"], "The app receipt byte count differs from the pulled JPEG")
        need(str(parsed.get("width")) == fields.get("captureWidth") and str(parsed.get("height")) == fields.get("captureHeight"),
             "The app receipt dimensions differ from the instrumentation result")
        need(parsed.get("observedDigest") == fields["captureSha256"], "The observed stage digest differs from the captured source")
        need((evidence_dir / "viewfinder.png").is_file(), "The viewfinder screenshot is missing")
        need(Path(original["path"]).read_bytes()[:2] == b"\xff\xd8", "The captured source is not a JPEG")
        run.save(run.path("run-complete.json"), {
            "app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"], "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head,
            "case": CASE, "capture": fields, "original": original, "receipt": parsed,
            "webcamPassthrough": passthrough, "vboxSha256": sha(output / "guest.vbox"), "viewfinder": run.evidence(evidence_dir / "viewfinder.png"),
        }, durable=True)
        print(json.dumps({"app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"],
                          "sha256": fields["captureSha256"], "width": fields.get("captureWidth"),
                          "height": fields.get("captureHeight")}), flush=True)
    finally:
        try:
            if adb is not None:
                # The capture-entry validation requires the app camera permission to be restored.
                run.command([*adb, "shell", "pm", "revoke", APP, "android.permission.CAMERA"], timeout=30, allowed=(0, 1))
                run.command([*adb, "shell", "pm", "clear", APP], timeout=60, allowed=(0, 1))
                restored = run.command([*adb, "shell", "dumpsys", "package", APP], timeout=30, allowed=(0, 1))
                (output / "camera-permission-restored.txt").write_text(restored, encoding="utf-8")
        finally:
            run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Guest name: agent-pristinepage-t05-<12 hex>")
    parser.add_argument("--reuse", action="store_true", help="Reuse the already provisioned, released guest")
    run_guest(parser.parse_args())



