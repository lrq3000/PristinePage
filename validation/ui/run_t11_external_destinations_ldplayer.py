"""T-11 external destination witness for ordinary and selected album PDF exports.

Runs the two app journeys on one exclusively claimed API 28 guest. The test
APK supplies a local create-capable DocumentsProvider for the production
ACTION_CREATE_DOCUMENT/Save as path and a local ACTION_SEND recipient selected
through the real system chooser. No real external app, service or network is
used.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import uuid

if not __debug__:
    raise RuntimeError("Optimized Python is prohibited by the allocator")

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "providers"))
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, load_allocator, need, run_type, sha

PURPOSE = "pristinepage-t11-external-destinations"
ORDINARY = "app.pristinepage.AlbumExportJourneyTest#ordinaryAlbumPdfIsVerifiedAndSharedThroughTheFileProvider"
SELECTED = "app.pristinepage.AlbumExportJourneyTest#selectedPagesExportWithFrozenOrderRecipesAndSharedBytes"
MANIFEST = Path("validation/raw/ui/t11-external-destination-apks.json")
ORDINARY_WITNESS = "cache/t11-pdf-share-witness"
SELECTED_WITNESS = "cache/t11-selected-witness"
DESTINATION_AUTHORITY = "com.pristinepage.export.fixture.documents"


def sha368(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def require_files(manifest, root, head):
    data = json.loads((root / manifest).read_text(encoding="utf-8"))
    need(Path(data["worktree"]).resolve() == root, "The APK manifest belongs to another worktree")
    retained = root / "validation/raw/ui/apk-by-sha256"
    paths = {}
    for role in ("app", "test"):
        path = (root / data[role]["retained"]).resolve(strict=True)
        need(retained.resolve() in path.parents, f"The {role} APK is outside its digest store")
        need(sha(path) == data[role]["sha256"], f"Retained {role} APK changed")
        paths[role] = path
    need(re.fullmatch(r"[a-f0-9]{40}", data["sourceCommit"]) is not None, "Malformed APK source commit")
    ancestor = subprocess.run(["git", "merge-base", "--is-ancestor", data["sourceCommit"], head], cwd=root)
    need(ancestor.returncode == 0, "The APK source commit is not an ancestor of the runner candidate")
    # A later validation-only commit may carry this runner. The APK inputs themselves must be unchanged.
    diff = subprocess.run(["git", "diff", "--name-only", data["sourceCommit"], head], cwd=root,
                          capture_output=True, text=True, check=True).stdout
    changed = [line for line in diff.splitlines() if line and not line.startswith(("validation/", "docs/"))]
    need(not changed, f"APK inputs changed after the retained build: {', '.join(changed[:5])}")
    return data, paths["app"], paths["test"]


def drop_package(run, adb, package):
    present = run.command([*adb, "shell", "pm", "list", "packages", package], timeout=30)
    if f"package:{package}" in present.splitlines():
        run.command([*adb, "shell", "pm", "uninstall", package], timeout=60)


def pull_binary(run, adb, remote, destination):
    command = [*adb, "exec-out", "run-as", APP, "cat", remote]
    with destination.open("xb") as stream:
        subprocess.run(command, stdout=stream, stderr=subprocess.PIPE, timeout=120, check=True)
    need(destination.stat().st_size > 0, f"Empty pulled evidence: {remote}")
    return {"path": str(destination), "bytes": destination.stat().st_size, "sha256": sha(destination)}


def capture_crash(run, adb, output, stage):
    """Capture crash evidence before any assertion can shut the guest down."""
    for box in ("data_app_crash", "system_app_crash", "SYSTEM_TOMBSTONE"):
        text = run.command([*adb, "shell", "dumpsys", "dropbox", "--print", box], timeout=60, allowed=(0, 1))
        (output / f"dropbox-{stage}-{box}.txt").write_text(text, encoding="utf-8")
    listing = run.command([*adb, "shell", "ls", "-lt", "/data/tombstones"], timeout=30, allowed=(0, 1))
    (output / f"tombstones-{stage}.txt").write_text(listing, encoding="utf-8")
    for line in listing.splitlines():
        name = line.split()[-1] if line.split() else ""
        if re.fullmatch(r"tombstone_\d+", name):
            text = run.command([*adb, "shell", "cat", f"/data/tombstones/{name}"], timeout=60, allowed=(0, 1))
            (output / f"tombstone-{stage}-{name}.txt").write_text(text, encoding="utf-8")
            break


def pdf_pages(path):
    data = path.read_bytes()
    need(data[:5] == b"%PDF-", f"{path.name} is not a PDF")
    boxes = [(int(width), int(height)) for width, height in
             re.findall(rb"/MediaBox\s*\[\s*0\s+0\s+(\d+)\s+(\d+)\s*\]", data)]
    counts = [int(value) for value in re.findall(rb"/Count\s+(\d+)", data)]
    need(boxes and 2 in counts, f"The PDF page geometry is missing: {path.name}")
    return boxes


def jpeg_size(path):
    with path.open("rb") as stream:
        need(stream.read(2) == b"\xff\xd8", f"{path.name} is not a JPEG")
        while True:
            marker = stream.read(2)
            need(len(marker) == 2 and marker[0] == 0xFF, f"Malformed JPEG marker in {path.name}")
            code = marker[1]
            if code in (0xD8, 0xD9):
                continue
            length = struct.unpack(">H", stream.read(2))[0]
            if code in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                stream.read(1)
                height, width = struct.unpack(">HH", stream.read(4))
                return width, height
            stream.seek(length - 2, 1)


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t11-external-[a-f0-9]{12}", args.guest), "Require the T-11 external guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
    dirty = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all"], capture_output=True, text=True,
                           check=True).stdout.strip()
    need(dirty == "", f"The candidate worktree is dirty:\n{dirty}")
    manifest, app, test = require_files(MANIFEST, root, head)
    output = root / "validation/raw/ui" / f"t11-external-destinations-{uuid.uuid4().hex[:12]}"
    need(output.resolve() == output and root in output.resolve().parents, "Evidence must stay in the local worktree")
    output.mkdir(parents=True)
    print(f"Evidence: {output}", flush=True)

    prefix = f"picker-adapter-{args.guest[-12:]}"
    (output / f"{prefix}-artifacts.json").write_text(json.dumps({
        "app": {"path": str(app), "sha256": manifest["app"]["sha256"], "bytes": app.stat().st_size},
        "test": {"path": str(test), "sha256": manifest["test"]["sha256"], "bytes": test.stat().st_size},
        "sourceCommit": manifest["sourceCommit"], "runnerHead": head,
    }, indent=2), encoding="utf-8")
    owner = f"t11-external-{os.environ.get('OPENCODE_SESSION_ID', 'local')}"
    ns = load_allocator(root, args.guest, output, owner)
    adb = None
    run = run_type(ns, purpose=PURPOSE, operation="T-11 external destination witness",
                   fresh_disk_floor_gib=16)(prefix, None, 0)
    try:
        run.prepare(not args.reuse, None, not args.reuse)
        adb = [ns["ADB"], "-s", run.serial]
        need(run.owned().get("api") == 28, "The external destination witness requires API 28")
        verify_target(run, ns)
        capture_crash(run, adb, output, "before")
        drop_package(run, adb, TEST)
        drop_package(run, adb, APP)
        for package, path, digest in ((APP, app, manifest["app"]["sha256"]), (TEST, test, manifest["test"]["sha256"])):
            installed = run.command([*adb, "install", "-r", "--no-streaming", str(path)], timeout=240)
            need(installed.strip().splitlines()[-1:] == ["Success"], "The APK install was not acknowledged")
            need(run.installed_hash(package) == digest, "Installed APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registry == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong app test registration")
        run.command([*adb, "shell", "pm", "clear", APP], timeout=60)
        run.command([*adb, "shell", "pm", "clear", TEST], timeout=60, allowed=(0, 1))
        run.command([*adb, "logcat", "-c"])
        run.save(run.path("install.json"), {"app": manifest["app"], "test": manifest["test"], "registration": registry},
                 durable=True)

        results = {}
        for name, case in (("ordinary", ORDINARY), ("selected", SELECTED)):
            verify_target(run, ns)
            result = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", case, RUNNER], timeout=480)
            (output / f"instrumentation-{name}.txt").write_text(result, encoding="utf-8")
            # Capture the whole crash buffer before any assertion can enter the shutdown path.
            logcat = run.command([*adb, "logcat", "-d", "-b", "all", "-v", "threadtime"], timeout=60, allowed=(0, 1))
            (output / f"logcat-{name}.txt").write_text(logcat, encoding="utf-8")
            capture_crash(run, adb, output, name)
            failure = re.search(r"(?m)^(?:java\.lang\.|android\.)[A-Za-z.]+(?:Error|Exception): (.+)$", result)
            tail = "\n".join(result.splitlines()[-14:])
            need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result),
                 f"The {name} external journey did not pass: {failure.group(1) if failure else 'no assertion detail'}\n{tail}")
            need(not re.search(r"(?m)^(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED):", result),
                 f"The {name} external journey failed or aborted")
            results[name] = True

        def pull_witness(remote, name):
            destination = output / "witness" / name
            destination.mkdir(parents=True, exist_ok=True)
            listing = run.command([*adb, "shell", "run-as", APP, "ls", "-1", remote], timeout=30, allowed=(0, 1))
            for entry in (line.strip() for line in listing.splitlines()):
                if re.fullmatch(r"[A-Za-z0-9._-]{1,100}\.(pdf|jpg|zip|json)", entry):
                    pull_binary(run, adb, f"{remote}/{entry}", destination / entry)

        pull_witness(ORDINARY_WITNESS, "ordinary")
        pull_witness(SELECTED_WITNESS, "selected")
        ordinary = output / "witness" / "ordinary"
        selected = output / "witness" / "selected"
        ordinary_receipt = json.loads((ordinary / "receipt.json").read_text(encoding="utf-8"))
        selected_receipt = json.loads((selected / "receipt.json").read_text(encoding="utf-8"))

        need(ordinary_receipt.get("saveAsAction") == "android.intent.action.CREATE_DOCUMENT"
             and ordinary_receipt.get("saveAsType") == "application/pdf", "Ordinary Save as action/type differs")
        need(ordinary_receipt.get("cancelNoDestination") is True and ordinary_receipt.get("conflictExistingUnchanged") is True
             and ordinary_receipt.get("failureRefused") is True, "An ordinary Save as failure/cancel/conflict marker is missing")
        need(ordinary_receipt.get("providerReadback") is True and ordinary_receipt.get("shareRevoked") is True,
             "An ordinary share marker is missing")
        ordinary_destination = ordinary_receipt["destination"]
        ordinary_recipient = ordinary_receipt["recipient"]
        ordinary_pdf_sha = ordinary_receipt["pdfSha256"]
        for name in ("export.pdf", "shared.pdf", "ordinary-destination.pdf", "ordinary-received.pdf"):
            need(sha(ordinary / name) == ordinary_pdf_sha, f"Ordinary {name} differs from the private PDF")
        need(ordinary_destination["sha256"] == ordinary_pdf_sha and ordinary_destination["bytes"] == (ordinary / "ordinary-destination.pdf").stat().st_size,
             "The ordinary destination record differs")
        need(ordinary_recipient["sha256"] == ordinary_pdf_sha and ordinary_recipient["bytes"] == (ordinary / "ordinary-received.pdf").stat().st_size,
             "The ordinary recipient record differs")
        need(ordinary_destination["uri"].startswith(f"content://{DESTINATION_AUTHORITY}/document/"),
             "The ordinary destination is not the local document provider")
        need(ordinary_recipient["uri"].startswith(f"content://{APP}.finished-exports/"),
             "The ordinary recipient URI is not the app FileProvider")
        need(pdf_pages(ordinary / "ordinary-destination.pdf") == [tuple(size) for size in ordinary_receipt["pageSizes"]],
             "The ordinary destination page shapes differ")
        need(pdf_pages(ordinary / "ordinary-received.pdf") == [tuple(size) for size in ordinary_receipt["pageSizes"]],
             "The ordinary recipient page shapes differ")
        need((ordinary / "ordinary-received.pdf").read_bytes() == (ordinary / "ordinary-destination.pdf").read_bytes(),
             "The ordinary recipient copy differs from the destination")
        need(ordinary_receipt.get("saveAsTitle") and ordinary_receipt["saveAsTitle"].endswith(".pdf"),
             "The ordinary Save as title is missing")

        need(selected_receipt.get("selectedSaveAsAction") == "android.intent.action.CREATE_DOCUMENT"
             and selected_receipt.get("selectedSaveAsType") == "application/pdf", "Selected Save as action/type differs")
        need(selected_receipt.get("selectedPositions") == [1, 3], "The selected positions differ")
        need(selected_receipt.get("pdfPageSizes") == [[320, 512], [512, 288]], "The selected PDF page sizes differ")
        need(selected_receipt.get("dirtyDraftExportDisabled") is True, "The selected dirty gate is missing")
        need(selected_receipt.get("providerReadback") is True and selected_receipt.get("shareRevoked") is True,
             "A selected share marker is missing")
        selected_destination = selected_receipt["selectedDestination"]
        selected_recipient = selected_receipt["selectedRecipient"]
        selected_pdf_sha = selected_receipt["pdfSha256"]
        for name in ("selected.pdf", "shared.pdf", "selected-destination.pdf", "selected-received.pdf"):
            need(sha(selected / name) == selected_pdf_sha, f"Selected {name} differs from the private PDF")
        need(selected_destination["sha256"] == selected_pdf_sha and selected_destination["bytes"] == (selected / "selected-destination.pdf").stat().st_size,
             "The selected destination record differs")
        need(selected_recipient["sha256"] == selected_pdf_sha and selected_recipient["bytes"] == (selected / "selected-received.pdf").stat().st_size,
             "The selected recipient record differs")
        need(selected_destination["uri"].startswith(f"content://{DESTINATION_AUTHORITY}/document/"),
             "The selected destination is not the local document provider")
        need(selected_recipient["uri"].startswith(f"content://{APP}.finished-exports/"),
             "The selected recipient URI is not the app FileProvider")
        need(pdf_pages(selected / "selected-destination.pdf") == [tuple(size) for size in selected_receipt["pdfPageSizes"]],
             "The selected destination page shapes differ")
        need(pdf_pages(selected / "selected-received.pdf") == [tuple(size) for size in selected_receipt["pdfPageSizes"]],
             "The selected recipient page shapes differ")
        need((selected / "selected-received.pdf").read_bytes() == (selected / "selected-destination.pdf").read_bytes(),
             "The selected recipient copy differs from the destination")
        need(selected_receipt.get("saveAsTitle") or selected_receipt.get("selectedSaveAsTitle"), "The selected Save as title is missing")
        # The selected PDF identity rows were already checked against the live database by the app test.
        need(len(selected_receipt.get("pdfIdentity", [])) == 2, "The selected PDF identity rows are missing")

        run.save(run.path("run-complete.json"), {
            "app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"], "sourceCommit": manifest["sourceCommit"],
            "runnerHead": head, "cases": results, "ordinary": ordinary_receipt, "selected": selected_receipt,
        }, durable=True)
        print(json.dumps({"app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"],
                          "ordinaryPdf": ordinary_pdf_sha, "selectedPdf": selected_pdf_sha,
                          "ordinaryDestination": ordinary_destination["uri"],
                          "selectedDestination": selected_destination["uri"]}), flush=True)
    finally:
        try:
            if adb is not None:
                run.command([*adb, "shell", "pm", "clear", APP], timeout=60, allowed=(0, 1))
                drop_package(run, adb, TEST)
        finally:
            run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Guest name: agent-pristinepage-t11-external-<12 hex>")
    parser.add_argument("--reuse", action="store_true", help="Reuse the stopped-released T-11 external guest")
    run_guest(parser.parse_args())
