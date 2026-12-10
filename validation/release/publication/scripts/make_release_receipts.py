"""Generate deterministic receipts for the signed model-inclusive release AAB/APK.

Run from the repository root after :app:bundleRelease and :app:assembleRelease.
The model entries are asserted by exact path, size and SHA-256, so a missing or
unverified publication model fails the receipt step instead of appearing as a
successful inventory. Set PRISTINEPAGE_RELEASE_AAB and PRISTINEPAGE_RELEASE_APK
to receipt an already-retained pair outside the build tree, and
PRISTINEPAGE_RELEASE_ARTIFACT_LABEL to name its dist directory.
"""

import hashlib
import json
import os
import shutil
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(".").resolve()
AAB = Path(os.environ.get("PRISTINEPAGE_RELEASE_AAB", ROOT / "app/build/outputs/bundle/release/app-release.aab")).resolve()
APK = Path(os.environ.get("PRISTINEPAGE_RELEASE_APK", ROOT / "app/build/outputs/apk/release/app-release.apk")).resolve()
OUT = ROOT / "validation/release/publication/receipts"
EXTERNAL_ARTIFACTS = "PRISTINEPAGE_RELEASE_AAB" in os.environ or "PRISTINEPAGE_RELEASE_APK" in os.environ
if EXTERNAL_ARTIFACTS and "PRISTINEPAGE_RELEASE_MANIFEST" not in os.environ:
    raise SystemExit(
        "Set PRISTINEPAGE_RELEASE_MANIFEST to the merged manifest from the same build "
        "when receipting an external AAB/APK pair."
    )
MANIFEST = Path(os.environ.get("PRISTINEPAGE_RELEASE_MANIFEST", ROOT / "app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")).resolve()
ARTIFACT_LABEL = os.environ.get("PRISTINEPAGE_RELEASE_ARTIFACT_LABEL", "release-models-signing-publication")

EXPECTED_MODELS = {
    "docquadnet256_trained_opset17.ort": (
        13_404_960,
        "f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a",
    ),
    "uvdoc-inference.onnx": (
        31_684_150,
        "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6",
    ),
    "gcdrnet_gcnet_sim.onnx": (
        5_958_076,
        "403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3",
    ),
    "gcdrnet_drnet_sim.onnx": (
        16_015_066,
        "98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94",
    ),
}


def sha_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_tsv(name: str, rows: list[tuple]) -> None:
    header = "path\tbytes\tcompressed_bytes\tsha256\n"
    body = "\n".join("\t".join(map(str, row)) for row in rows)
    (OUT / name).write_text(header + body + "\n", encoding="utf-8")


def inventory(archive_path: Path, prefix: str, signer_label: str) -> dict:
    rows: list[tuple] = []
    libs: list[tuple] = []
    tess: list[tuple] = []
    ocr_notices: list[tuple] = []
    app_notices: list[tuple] = []
    models: list[tuple] = []
    meta_inf: list[tuple] = []
    with zipfile.ZipFile(archive_path) as archive:
        for info in sorted(archive.infolist(), key=lambda item: item.filename):
            if info.is_dir():
                continue
            data = archive.read(info)
            row = (info.filename, info.file_size, info.compress_size, sha_bytes(data))
            rows.append(row)
            low = info.filename.lower()
            if info.filename.startswith(prefix + "lib/"):
                libs.append(row)
            if info.filename.startswith(prefix + "assets/ocr-local/tessdata/"):
                tess.append(row)
            if info.filename.startswith(prefix + "assets/ocr-local/notices/"):
                ocr_notices.append(row)
            if info.filename.startswith(prefix + "assets/notices/"):
                app_notices.append(row)
            if info.filename.upper().startswith("META-INF/"):
                meta_inf.append(row)
            if info.filename.startswith(prefix + "assets/models/"):
                models.append(row)

    write_tsv(f"{signer_label}-entries.tsv", rows)
    write_tsv(f"{signer_label}-native-libs.tsv", libs)
    write_tsv(f"{signer_label}-ocr-assets.tsv", tess)
    write_tsv(f"{signer_label}-ocr-notices.tsv", ocr_notices)
    write_tsv(f"{signer_label}-app-notices.tsv", app_notices)
    write_tsv(f"{signer_label}-models.tsv", models)
    write_tsv(f"{signer_label}-meta-inf.tsv", meta_inf)

    by_name = {row[0].rsplit("/", 1)[-1]: row for row in models}
    if set(by_name) != set(EXPECTED_MODELS):
        raise SystemExit(f"{archive_path}: bundled model set mismatch: {sorted(by_name)}")
    expected_paths = {f"{prefix}assets/models/{name}" for name in EXPECTED_MODELS}
    model_like_paths = {
        name for name in archive.namelist()
        if name.lower().endswith((".onnx", ".ort"))
    }
    if model_like_paths != expected_paths:
        raise SystemExit(
            f"{archive_path}: model-like entries outside the intended paths: "
            f"{sorted(model_like_paths - expected_paths)}"
        )
    for name, (expected_bytes, expected_sha) in EXPECTED_MODELS.items():
        row = by_name[name]
        if row[1] != expected_bytes or row[3] != expected_sha:
            raise SystemExit(
                f"{archive_path}: model mismatch for {name}: {row[1]} bytes {row[3]}"
            )
    model_total = sum(row[1] for row in models)
    if model_total != 67_062_252:
        raise SystemExit(f"{archive_path}: model total {model_total} is not 67,062,252")

    try:
        build_output = str(archive_path.relative_to(ROOT)).replace("\\", "/")
    except ValueError:
        build_output = None
    summary = {
        "artifact": f"dist/{ARTIFACT_LABEL}/{archive_path.name}",
        "build_output": build_output,
        "bytes": archive_path.stat().st_size,
        "sha256": sha_file(archive_path),
        "entries": len(rows),
        "compressed_total": sum(row[2] for row in rows),
        "uncompressed_total": sum(row[1] for row in rows),
        "native_libs": [
            {"path": row[0], "bytes": row[1], "compressed": row[2], "sha256": row[3]}
            for row in libs
        ],
        "native_libs_total_bytes": sum(row[1] for row in libs),
        "ocr_asset_files": len(tess),
        "ocr_asset_bytes": sum(row[1] for row in tess),
        "app_notice_files": len(app_notices),
        "app_notice_bytes": sum(row[1] for row in app_notices),
        "ocr_notice_files": len(ocr_notices),
        "ocr_notice_bytes": sum(row[1] for row in ocr_notices),
        "model_files": len(models),
        "model_bytes": model_total,
        "models": [
            {"path": row[0], "bytes": row[1], "compressed": row[2], "sha256": row[3]}
            for row in models
        ],
        "meta_inf_files": [row[0] for row in meta_inf],
        "abis": sorted({
            row[0].split("/")[2 if prefix == "base/" else 1]
            for row in libs
            if row[0].startswith(prefix + "lib/")
        }),
    }
    if prefix == "base/":
        summary["base_compressed"] = sum(row[2] for row in rows if row[0].startswith("base/"))
        summary["base_uncompressed"] = sum(row[1] for row in rows if row[0].startswith("base/"))
        summary["modules"] = sorted({row[0].split("/", 1)[0] for row in rows})
        summary["has_bundle_config"] = any(row[0] == "BundleConfig.pb" for row in rows)
        summary["has_base_manifest"] = any(row[0] == "base/manifest/AndroidManifest.xml" for row in rows)
    return summary


OUT.mkdir(parents=True, exist_ok=True)
aab = inventory(AAB, "base/", "aab")
apk = inventory(APK, "", "apk")
if not MANIFEST.is_file():
    raise SystemExit(f"manifest receipt source missing: {MANIFEST}")
manifest_root = ET.parse(MANIFEST).getroot()
if manifest_root.get("package") != "app.pristinepage":
    raise SystemExit(f"{MANIFEST}: package is {manifest_root.get('package')!r}, expected 'app.pristinepage'")
android = "{http://schemas.android.com/apk/res/android}"
expected_code = os.environ.get("PRISTINEPAGE_RELEASE_VERSION_CODE")
expected_name = os.environ.get("PRISTINEPAGE_RELEASE_VERSION_NAME")
if expected_code is not None and manifest_root.get(android + "versionCode") != expected_code:
    raise SystemExit(f"{MANIFEST}: versionCode {manifest_root.get(android + 'versionCode')!r} != {expected_code!r}")
if expected_name is not None and manifest_root.get(android + "versionName") != expected_name:
    raise SystemExit(f"{MANIFEST}: versionName {manifest_root.get(android + 'versionName')!r} != {expected_name!r}")
shutil.copyfile(MANIFEST, OUT / "merged-release-manifest.xml")
(OUT / "aab-summary.json").write_text(json.dumps(aab, indent=2) + "\n", encoding="utf-8")
(OUT / "apk-summary.json").write_text(json.dumps(apk, indent=2) + "\n", encoding="utf-8")
print(json.dumps({"aab": {k: aab[k] for k in ("bytes", "sha256", "model_files", "model_bytes")},
                  "apk": {k: apk[k] for k in ("bytes", "sha256", "model_files", "model_bytes")}}, indent=2))
