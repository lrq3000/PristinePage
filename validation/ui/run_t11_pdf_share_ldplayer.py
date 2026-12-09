"""T-11 ordinary-album PDF and FileProvider share witness on one LDPlayer guest.

Installs the exact retained app and test pair on the exclusively claimed API 28
guest, runs the ordinary-album UI journey, and pulls the app-private PDF, the
provider-read copy and the receipt. No external share recipient is selected.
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

PURPOSE = "pristinepage-t11-pdf-profile"
CASE = "app.pristinepage.AlbumExportJourneyTest#ordinaryAlbumPdfIsVerifiedAndSharedThroughTheFileProvider"
MANIFEST = Path("validation/raw/ui/t11-pdf-share-apks.json")
WITNESS = "cache/t11-pdf-share-witness"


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
        subprocess.run(command, stdout=stream, stderr=subprocess.PIPE, timeout=120, check=True)
    need(destination.stat().st_size > 0, f"Empty pulled evidence: {remote}")
    return {"path": str(destination), "bytes": destination.stat().st_size, "sha256": sha(destination)}


def drop_package(run, adb, package):
    """Uninstall only when present; pm uninstall of an absent package exits 255."""
    present = run.command([*adb, "shell", "pm", "list", "packages", package], timeout=30)
    if f"package:{package}" in present.splitlines():
        run.command([*adb, "shell", "pm", "uninstall", package], timeout=60)


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t11-[a-f0-9]{12}", args.guest), "Require the T-11 guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
    dirty = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all"], capture_output=True, text=True,
                           check=True).stdout.strip()
    need(dirty == "", f"The candidate worktree is dirty:\n{dirty}")
    manifest, app, test = require_files(MANIFEST, root)
    output = root / "validation/raw/ui" / f"t11-pdf-share-{uuid.uuid4().hex[:12]}"
    need(output.resolve() == output and root in output.resolve().parents, "Evidence must stay in the local worktree")
    output.mkdir(parents=True)
    print(f"Evidence: {output}", flush=True)

    prefix = f"picker-adapter-{args.guest[-12:]}"
    (output / f"{prefix}-artifacts.json").write_text(json.dumps({
        "app": {"path": str(app), "sha256": manifest["app"]["sha256"], "bytes": app.stat().st_size},
        "test": {"path": str(test), "sha256": manifest["test"]["sha256"], "bytes": test.stat().st_size},
        "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head,
    }, indent=2), encoding="utf-8")
    owner = f"t11-{os.environ.get('OPENCODE_SESSION_ID', 'local')}"
    ns = load_allocator(root, args.guest, output, owner)
    adb = None
    run = run_type(ns, purpose=PURPOSE, operation="T-11 ordinary PDF and share journey",
                   fresh_disk_floor_gib=16)(prefix, None, 0)
    try:
        run.prepare(not args.reuse, None, not args.reuse)
        adb = [ns["ADB"], "-s", run.serial]
        need(run.owned().get("api") == 28, "The PDF share witness requires API 28")
        verify_target(run, ns)
        # The image module's self-target test APK shares this test package but has
        # a different instrumentation target. Remove it before the app pair.
        drop_package(run, adb, TEST)
        drop_package(run, adb, APP)
        for package, path, digest in ((APP, app, manifest["app"]["sha256"]), (TEST, test, manifest["test"]["sha256"])):
            installed = run.command([*adb, "install", "-r", "--no-streaming", str(path)], timeout=240)
            need(installed.strip().splitlines()[-1:] == ["Success"], "The APK install was not acknowledged")
            need(run.installed_hash(package) == digest, "Installed APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registry == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong app test registration")
        run.command([*adb, "shell", "pm", "clear", APP], timeout=60)
        run.command([*adb, "logcat", "-c"])
        run.save(run.path("install.json"), {"app": manifest["app"], "test": manifest["test"], "registration": registry},
                 durable=True)

        verify_target(run, ns)
        result = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, RUNNER], timeout=420)
        (output / "instrumentation.txt").write_text(result, encoding="utf-8")
        failure = re.search(r"(?m)^(?:java\.lang\.|android\.)[A-Za-z.]+(?:Error|Exception): (.+)$", result)
        need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result),
             f"The PDF share journey did not pass: {failure.group(1) if failure else 'no assertion detail'}")
        need(not re.search(r"(?m)^(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED):", result),
             "The PDF share journey failed or aborted")

        evidence_dir = output / "witness"
        evidence_dir.mkdir(exist_ok=True)
        listing = run.command([*adb, "shell", "run-as", APP, "ls", "-1", WITNESS], timeout=30, allowed=(0, 1))
        for name in (line.strip() for line in listing.splitlines()):
            if re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.(pdf|json)", name):
                pull_binary(run, adb, f"{WITNESS}/{name}", evidence_dir / name)
        logcat = run.command([*adb, "logcat", "-d", "-v", "threadtime", "-s", "PristinePage:*", "AndroidRuntime:*", "*:S"],
                             timeout=30, allowed=(0, 1))
        (output / "logcat.txt").write_text(logcat, encoding="utf-8")

        receipt = json.loads((evidence_dir / "receipt.json").read_text(encoding="utf-8"))
        exported = run.evidence(evidence_dir / "export.pdf")
        shared = run.evidence(evidence_dir / "shared.pdf")
        need(exported["sha256"] == receipt["pdfSha256"], "Pulled private PDF differs from the receipt")
        need(shared["sha256"] == receipt["shareSha256"], "Pulled provider PDF differs from the receipt")
        need(exported["sha256"] == shared["sha256"], "Provider copy differs from the private PDF")
        need(exported["bytes"] == receipt["pdfBytes"] and shared["bytes"] == receipt["shareBytes"],
             "Pulled PDF byte counts differ from the receipt")
        need(receipt.get("pages") == 2 and receipt.get("pageSizes") == [[512, 320], [288, 512]],
             "The PDF page count or mixed-aspect sizes differ")
        need(receipt.get("providerReadback") is True and receipt.get("chooserDismissed") is True
             and receipt.get("shareRevoked") is True, "A share witness marker is missing")
        for path in (evidence_dir / "export.pdf", evidence_dir / "shared.pdf"):
            need(path.read_bytes()[:5] == b"%PDF-", f"{path.name} is not a PDF")
        run.save(run.path("run-complete.json"), {
            "app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"],
            "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head, "case": CASE,
            "export": exported, "shared": shared, "receipt": receipt,
        }, durable=True)
        print(json.dumps({"app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"],
                          "pdfSha256": exported["sha256"], "pages": receipt["pages"]}), flush=True)
    finally:
        try:
            if adb is not None:
                run.command([*adb, "shell", "pm", "clear", APP], timeout=60, allowed=(0, 1))
        finally:
            run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Guest name: agent-pristinepage-t11-<12 hex>")
    parser.add_argument("--reuse", action="store_true", help="Reuse the stopped-released T-11 guest")
    run_guest(parser.parse_args())
