"""T-11 selected-subset PDF/image export and share witness on one LDPlayer guest.

Runs the focused self-target Room freeze guards first, then the ordinary app
journey with explicit batch selection, saved recipes, selected PDF/ZIP/JPEG
artifacts and the selected PDF provider share. No external destination or
recipient is selected.
"""

import argparse
import io
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import uuid
import zipfile

if not __debug__:
    raise RuntimeError("Optimized Python is prohibited by the allocator")

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "providers"))
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import APP, RUNNER, TEST, load_allocator, need, run_type, sha

PURPOSE = "pristinepage-t11-selected-export"
DATA_CASES = (
    "app.pristinepage.data.RoomExportSnapshotIntegrationTest#selectedSubsetFreezesOnlyThosePagesInAlbumOrderWithTheirRecipes",
    "app.pristinepage.data.RoomExportSnapshotIntegrationTest#selectedPositionsMustNameTheSameSettingsPages",
)
CASE = "app.pristinepage.AlbumExportJourneyTest#selectedPagesExportWithFrozenOrderRecipesAndSharedBytes"
MANIFEST = Path("validation/raw/ui/t11-selected-export-apks.json")
WITNESS = "cache/t11-selected-witness"


def require_files(manifest, root, head):
    data = json.loads((root / manifest).read_text(encoding="utf-8"))
    need(Path(data["worktree"]).resolve() == root, "The APK manifest belongs to another worktree")
    retained = {"app": root / "validation/raw/ui/apk-by-sha256",
                "test": root / "validation/raw/ui/apk-by-sha256",
                "dataTest": root / "validation/raw/export/apk-by-sha256"}
    paths = {}
    for role in ("app", "test", "dataTest"):
        path = (root / data[role]["retained"]).resolve(strict=True)
        need(retained[role].resolve() in path.parents, f"The {role} APK is outside its digest store")
        need(sha(path) == data[role]["sha256"], f"Retained {role} APK changed")
        paths[role] = path
    ancestry = subprocess.run(["git", "merge-base", "--is-ancestor", data["sourceCommit"], "HEAD"],
                              capture_output=True).returncode
    need(ancestry == 0, "The APK source commit is not an ancestor of the candidate")
    need(data["sourceCommit"] == head, "The APK source commit is not the exact runner candidate")
    return data, paths["app"], paths["test"], paths["dataTest"]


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


def jpeg_size_bytes(data):
    with io.BytesIO(data) as stream:
        need(stream.read(2) == b"\xff\xd8", "JPEG has no SOI marker")
        while True:
            marker = stream.read(2)
            need(len(marker) == 2 and marker[0] == 0xFF, "Malformed JPEG marker")
            code = marker[1]
            if code in (0xD8, 0xD9):
                continue
            length = struct.unpack(">H", stream.read(2))[0]
            if code in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                stream.read(1)
                height, width = struct.unpack(">HH", stream.read(4))
                return width, height
            stream.seek(length - 2, 1)


def jpeg_size(path):
    return jpeg_size_bytes(path.read_bytes())


def pdf_page_sizes(path):
    data = path.read_bytes()
    need(data[:5] == b"%PDF-", f"{path.name} is not a PDF")
    boxes = [(int(width), int(height)) for width, height in
             re.findall(rb"/MediaBox\s*\[\s*0\s+0\s+(\d+)\s+(\d+)\s*\]", data)]
    counts = [int(value) for value in re.findall(rb"/Count\s+(\d+)", data)]
    need(len(boxes) == 2 and 2 in counts, f"The selected PDF page geometry is missing: {path.name}")
    return boxes


def run_guest(args):
    root = Path.cwd().resolve()
    need(re.fullmatch(r"agent-pristinepage-t11-selected-[a-f0-9]{12}", args.guest), "Require the T-11 selected guest name")
    need(not any(os.environ.get(key) for key in LOCAL_ADB_OVERRIDES), "Do not replace the local shared ADB server")
    head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
    dirty = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all"], capture_output=True, text=True,
                           check=True).stdout.strip()
    dirty_lines = [line for line in dirty.splitlines() if line.strip()]
    docs_only = all(line[2:].lstrip().startswith(("docs/", "validation/")) for line in dirty_lines)
    need(not dirty_lines or (args.allow_docs_dirty and docs_only),
         f"The candidate worktree is dirty outside docs/validation:\n{dirty}")
    manifest, app, test, data_test = require_files(MANIFEST, root, head)
    output = root / "validation/raw/ui" / f"t11-selected-export-{uuid.uuid4().hex[:12]}"
    need(output.resolve() == output and root in output.resolve().parents, "Evidence must stay in the local worktree")
    output.mkdir(parents=True)
    print(f"Evidence: {output}", flush=True)

    prefix = f"picker-adapter-{args.guest[-12:]}"
    (output / f"{prefix}-artifacts.json").write_text(json.dumps({
        "app": {"path": str(app), "sha256": manifest["app"]["sha256"], "bytes": app.stat().st_size},
        "test": {"path": str(test), "sha256": manifest["test"]["sha256"], "bytes": test.stat().st_size},
        "dataTest": {"path": str(data_test), "sha256": manifest["dataTest"]["sha256"], "bytes": data_test.stat().st_size},
        "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head,
    }, indent=2), encoding="utf-8")
    owner = f"t11-selected-{os.environ.get('OPENCODE_SESSION_ID', 'local')}"
    ns = load_allocator(root, args.guest, output, owner)
    adb = None
    run = run_type(ns, purpose=PURPOSE, operation="T-11 selected-subset export and share",
                   fresh_disk_floor_gib=16)(prefix, None, 0)
    try:
        run.prepare(not args.reuse, None, not args.reuse)
        adb = [ns["ADB"], "-s", run.serial]
        need(run.owned().get("api") == 28, "The selected export witness requires API 28")
        verify_target(run, ns)

        # Focused Room freeze guards run in the data module's self-target APK.
        drop_package(run, adb, TEST)
        installed = run.command([*adb, "install", "-r", "--no-streaming", str(data_test)], timeout=240)
        need(installed.strip().splitlines()[-1:] == ["Success"], "The data test APK install was not acknowledged")
        need(run.installed_hash(TEST) == manifest["dataTest"]["sha256"], "Installed data test APK is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", TEST]).splitlines()
        need(registry == [f"instrumentation:{TEST}/androidx.test.runner.AndroidJUnitRunner (target={TEST})"],
             "Wrong data self-target test registration")
        run.command([*adb, "shell", "pm", "clear", TEST], timeout=60)
        data_results = []
        for index, case in enumerate(DATA_CASES, 1):
            result = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", case,
                                  f"{TEST}/androidx.test.runner.AndroidJUnitRunner"], timeout=240)
            (output / f"instrumentation-data-{index}.txt").write_text(result, encoding="utf-8")
            need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result), f"The data guard did not pass: {case}")
            data_results.append({"case": case, "passed": True})
        drop_package(run, adb, TEST)

        # The ordinary app pair performs the selected UI export and share.
        installed = run.command([*adb, "install", "-r", "--no-streaming", str(app)], timeout=240)
        need(installed.strip().splitlines()[-1:] == ["Success"], "The app install was not acknowledged")
        need(run.installed_hash(APP) == manifest["app"]["sha256"], "Installed app is not byte-identical")
        installed = run.command([*adb, "install", "-r", "--no-streaming", str(test)], timeout=240)
        need(installed.strip().splitlines()[-1:] == ["Success"], "The app test install was not acknowledged")
        need(run.installed_hash(TEST) == manifest["test"]["sha256"], "Installed app test is not byte-identical")
        registry = run.command([*adb, "shell", "pm", "list", "instrumentation", APP]).splitlines()
        need(registry == [f"instrumentation:{RUNNER} (target={APP})"], "Wrong app test registration")
        run.command([*adb, "shell", "pm", "clear", APP], timeout=60)
        run.command([*adb, "logcat", "-c"])
        run.save(run.path("install.json"), {"app": manifest["app"], "test": manifest["test"],
                                            "dataTest": manifest["dataTest"], "registration": registry}, durable=True)

        verify_target(run, ns)
        result = run.command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, RUNNER], timeout=480)
        (output / "instrumentation.txt").write_text(result, encoding="utf-8")
        failure = re.search(r"(?m)^(?:java\.lang\.|android\.)[A-Za-z.]+(?:Error|Exception): (.+)$", result)
        need(re.search(r"(?m)^OK \(1 test\)[ \r]*$", result),
             f"The selected export journey did not pass: {failure.group(1) if failure else 'no assertion detail'}")
        need(not re.search(r"(?m)^(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED):", result),
             "The selected export journey failed or aborted")

        evidence_dir = output / "witness"
        evidence_dir.mkdir(exist_ok=True)
        listing = run.command([*adb, "shell", "run-as", APP, "ls", "-1", WITNESS], timeout=30, allowed=(0, 1))
        for name in (line.strip() for line in listing.splitlines()):
            if re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.(pdf|zip|jpg|json)", name):
                pull_binary(run, adb, f"{WITNESS}/{name}", evidence_dir / name)
        logcat = run.command([*adb, "logcat", "-d", "-v", "threadtime", "-s", "PristinePage:*", "AndroidRuntime:*", "*:S"],
                             timeout=30, allowed=(0, 1))
        (output / "logcat.txt").write_text(logcat, encoding="utf-8")

        receipt = json.loads((evidence_dir / "receipt.json").read_text(encoding="utf-8"))
        pdf = run.evidence(evidence_dir / "selected.pdf")
        shared = run.evidence(evidence_dir / "shared.pdf")
        archive = run.evidence(evidence_dir / "selected.zip")
        image = run.evidence(evidence_dir / "selected.jpg")
        need(pdf["sha256"] == receipt["pdfSha256"] and pdf["bytes"] == receipt["pdfBytes"],
             "The pulled selected PDF differs from the receipt")
        need(shared["sha256"] == receipt["sharedPdfSha256"] == pdf["sha256"],
             "The provider PDF differs from the selected PDF")
        need(archive["sha256"] == receipt["zipSha256"] and archive["bytes"] == receipt["zipBytes"],
             "The pulled selected ZIP differs from the receipt")
        need(image["sha256"] == receipt["jpegSha256"] and image["bytes"] == receipt["jpegBytes"],
             "The pulled selected JPEG differs from the receipt")
        need(receipt.get("selectedPositions") == [1, 3] and receipt.get("pdfPages") == 2
             and receipt.get("pdfPageSizes") == [[320, 512], [512, 288]], "The selected PDF identity differs")
        need(receipt.get("providerReadback") is True and receipt.get("chooserDismissed") is True
             and receipt.get("shareRevoked") is True, "A share witness marker is missing")
        selected_ids = receipt.get("selectedPageIds")
        need(isinstance(selected_ids, list) and len(selected_ids) == 2 and len(set(selected_ids)) == 2
             and all(re.fullmatch(r"[0-9a-f-]{36}", value) for value in selected_ids),
             "The selected page IDs are missing or malformed")
        need(isinstance(receipt.get("batchSavedRevision"), int) and receipt["batchSavedRevision"] > 1,
             "The saved batch revision is missing")
        positions = receipt["selectedPositions"]

        def identity(key, expected_positions, expected_ids):
            records = receipt.get(key)
            need(isinstance(records, list) and len(records) == len(expected_positions),
                 f"The {key} record count differs")
            need([record.get("position") for record in records] == expected_positions,
                 f"The {key} positions differ")
            need([record.get("pageId") for record in records] == expected_ids,
                 f"The {key} page IDs differ")
            for record in records:
                need(isinstance(record.get("recipeRevision"), int) and record["recipeRevision"] > 0,
                     f"The {key} recipe revision is malformed")
                need(re.fullmatch(r"[0-9a-f]{64}", record.get("recipeSha256", "")) is not None,
                     f"The {key} recipe hash is malformed")
                need(isinstance(record.get("outputWidth"), int) and record["outputWidth"] > 0
                     and isinstance(record.get("outputHeight"), int) and record["outputHeight"] > 0,
                     f"The {key} output size is malformed")
            return records

        pdf_records = identity("pdfIdentity", positions, selected_ids)
        zip_records = identity("zipIdentity", positions, selected_ids)
        jpeg_records = identity("jpegIdentity", [3], [selected_ids[1]])
        pdf_sizes = pdf_page_sizes(evidence_dir / "selected.pdf")
        need([list(size) for size in pdf_sizes] == receipt["pdfPageSizes"], "The parsed PDF page sizes differ")
        need([(record["outputWidth"] // 2, record["outputHeight"] // 2) for record in pdf_records] == pdf_sizes,
             "The PDF identity output sizes do not match the parsed pages")
        with zipfile.ZipFile(evidence_dir / "selected.zip") as zipped:
            names = zipped.namelist()
            need(names == receipt.get("zipEntries") and len(names) == 2
                 and names[0].endswith("_1.jpg") and names[1].endswith("_3.jpg"), "The selected ZIP entries differ")
            members = [zipped.read(name) for name in names]
            for name, member in zip(names, members):
                need(member[:2] == b"\xff\xd8", f"{name} is not a JPEG member")
            member_sizes = [jpeg_size_bytes(member) for member in members]
        need(member_sizes == [(record["outputWidth"], record["outputHeight"]) for record in zip_records],
             "The ZIP identity output sizes do not match the member JPEGs")
        need(jpeg_size(evidence_dir / "selected.jpg") ==
             (jpeg_records[0]["outputWidth"], jpeg_records[0]["outputHeight"]),
             "The JPEG identity output size does not match the file")
        need(receipt.get("dirtyDraftExportDisabled") is True, "The dirty-draft export gate is missing")
        for path in (evidence_dir / "selected.pdf", evidence_dir / "shared.pdf"):
            need(path.read_bytes()[:5] == b"%PDF-", f"{path.name} is not a PDF")
        need((evidence_dir / "selected.jpg").read_bytes()[:2] == b"\xff\xd8", "The selected JPEG has no SOI marker")
        width, height = jpeg_size(evidence_dir / "selected.jpg")
        need([width, height] == receipt.get("jpegSize") == [1024, 576], "The selected JPEG dimensions differ")
        run.save(run.path("run-complete.json"), {
            "app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"],
            "dataTest": manifest["dataTest"]["sha256"], "apkSourceCommit": manifest["sourceCommit"], "runnerHead": head,
            "case": CASE, "dataCases": data_results, "pdf": pdf, "shared": shared, "zip": archive, "jpeg": image,
            "receipt": receipt,
        }, durable=True)
        print(json.dumps({"app": manifest["app"]["sha256"], "test": manifest["test"]["sha256"],
                          "dataTest": manifest["dataTest"]["sha256"], "pdfSha256": pdf["sha256"],
                          "zipSha256": archive["sha256"], "jpegSha256": image["sha256"],
                          "pages": receipt["pages"] if "pages" in receipt else receipt["pdfPages"]}), flush=True)
    finally:
        try:
            if adb is not None:
                run.command([*adb, "shell", "pm", "clear", APP], timeout=60, allowed=(0, 1))
                drop_package(run, adb, TEST)
        finally:
            run.close_owned()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Guest name: agent-pristinepage-t11-selected-<12 hex>")
    parser.add_argument("--reuse", action="store_true", help="Reuse the stopped-released T-11 selected guest")
    parser.add_argument("--allow-docs-dirty", action="store_true",
                        help="Allow uncommitted docs/validation evidence while the exact APK source is clean")
    run_guest(parser.parse_args())
