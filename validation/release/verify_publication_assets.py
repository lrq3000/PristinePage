#!/usr/bin/env python3
"""Fail closed when the publication model or notice bundle is incomplete.

The Gradle publication task already refuses a missing or changed model in the private
staging directory. This companion gate extends the same exact-pin policy to the packaged
notice bundle and verifies a retained AAB/APK after packaging. It is deliberately
stdlib-only so the focused unittest and the CI source check can run without Android,
Maven or private model access.

Source mode checks every required file under app/src/main/assets/notices. Artifact mode
checks the exact required models and notices inside an AAB (base/assets/...) or APK
(assets/...). Any missing file, unexpected extra file, wrong length or wrong SHA-256
refuses the bundle; it never reports a partial success.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_MANIFEST = ROOT / "validation/release/publication/required-publication-assets.json"
DEFAULT_ASSETS = ROOT / "app/src/main/assets"
MODEL_SUFFIXES = (".onnx", ".ort")
# These files carry the application licence, the corresponding-source offer and the
# notice index. A manifest that omits one of them must fail even if the source tree
# and manifest were changed together; the exact-pin policy alone cannot detect that.
MANDATORY_NOTICES = frozenset({
    "assets/notices/SOURCE-OFFER.txt",
    "assets/notices/LICENSE-AGPL-3.0.txt",
    "assets/notices/NOTICE-INDEX.txt",
})
SHA256 = re.compile(r"[0-9a-f]{64}")


class PublicationBundleError(ValueError):
    """A required publication asset is absent, changed or unexpected."""


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def _asset(entry, prefix, label):
    if not isinstance(entry, dict):
        raise PublicationBundleError(f"{label} entry is not an object")
    path = entry.get("path")
    extent = entry.get("bytes")
    digest = entry.get("sha256")
    if (not isinstance(path, str) or not path.startswith(prefix)
            or "\\" in path or path.startswith("/") or ".." in path.split("/")):
        raise PublicationBundleError(f"{label} path is not a normalized {prefix} path: {path!r}")
    if not isinstance(extent, int) or extent <= 0:
        raise PublicationBundleError(f"{label} bytes is not a positive integer: {path}")
    if not isinstance(digest, str) or not SHA256.fullmatch(digest):
        raise PublicationBundleError(f"{label} SHA-256 is not lowercase hex: {path}")
    return {"path": path, "bytes": extent, "sha256": digest}


def _assets(entries, prefix, label):
    if not isinstance(entries, list):
        raise PublicationBundleError(f"{label} must be a list")
    result = []
    seen = set()
    for entry in entries:
        normalized = _asset(entry, prefix, label)
        if normalized["path"] in seen:
            raise PublicationBundleError(f"duplicate {label} path: {normalized['path']}")
        seen.add(normalized["path"])
        result.append(normalized)
    return result


def load_manifest(path=DEFAULT_MANIFEST):
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise PublicationBundleError(f"cannot read publication asset manifest: {error}") from error
    if not isinstance(data, dict):
        raise PublicationBundleError("publication asset manifest is not an object")
    models = _assets(data.get("models"), "assets/models/", "model")
    notices = _assets(data.get("notices"), "assets/notices/", "notice")
    if {entry["path"] for entry in models} & {entry["path"] for entry in notices}:
        raise PublicationBundleError("a path is listed as both a model and a notice")
    if not models or not notices:
        raise PublicationBundleError("publication asset manifest must list models and notices")
    notice_paths = {entry["path"] for entry in notices}
    missing = MANDATORY_NOTICES - notice_paths
    if missing:
        raise PublicationBundleError(
            f"mandatory notice missing from manifest: {', '.join(sorted(missing))}")
    return {"models": models, "notices": notices}


def _check_file(path, entry, label):
    if path.is_symlink() or not path.is_file():
        raise PublicationBundleError(f"{label} missing: {entry['path']}")
    data = path.read_bytes()
    if len(data) != entry["bytes"]:
        raise PublicationBundleError(
            f"{label} size mismatch for {entry['path']}: expected {entry['bytes']}, found {len(data)}")
    if sha256(data) != entry["sha256"]:
        raise PublicationBundleError(f"{label} hash mismatch for {entry['path']}")


def verify_source_notices(root, notices):
    """Verify the source notice tree used by the app's asset merge."""
    root = Path(root)
    notice_root = root / "notices"
    if not notice_root.is_dir() or notice_root.is_symlink():
        raise PublicationBundleError(f"notice directory missing: {notice_root}")
    expected = {entry["path"].removeprefix("assets/notices/"): entry for entry in notices}
    actual = set()
    for path in notice_root.rglob("*"):
        if path.is_symlink():
            raise PublicationBundleError(f"redirected notice input: {path}")
        if path.is_file():
            actual.add(path.relative_to(notice_root).as_posix())
    missing = sorted(expected.keys() - actual)
    extra = sorted(actual - expected.keys())
    if missing:
        raise PublicationBundleError(f"required notice missing: {', '.join(missing)}")
    if extra:
        raise PublicationBundleError(f"unexpected notice file not pinned in the manifest: {', '.join(extra)}")
    for relative, entry in expected.items():
        _check_file(notice_root / relative, entry, "notice")


def _archive_info(archive, name, label):
    try:
        info = archive.getinfo(name)
    except KeyError as error:
        raise PublicationBundleError(f"{label} missing from archive: {name}") from error
    return info


def verify_archive(path, manifest, kind):
    """Verify exact models and notices inside a retained AAB or APK."""
    if kind not in ("aab", "apk"):
        raise PublicationBundleError(f"unsupported publication artifact kind: {kind!r}")
    prefix = "base/" if kind == "aab" else ""
    path = Path(path)
    if not path.is_file():
        raise PublicationBundleError(f"publication artifact missing: {path}")
    with zipfile.ZipFile(path) as archive:
        names = set(archive.namelist())
        expected_models = {prefix + entry["path"]: entry for entry in manifest["models"]}
        expected_notices = {prefix + entry["path"]: entry for entry in manifest["notices"]}
        for name, entry in expected_models.items():
            info = _archive_info(archive, name, "model")
            if info.file_size != entry["bytes"]:
                raise PublicationBundleError(
                    f"model size mismatch for {name}: expected {entry['bytes']}, found {info.file_size}")
            if sha256(archive.read(info)) != entry["sha256"]:
                raise PublicationBundleError(f"model hash mismatch for {name}")
        for name, entry in expected_notices.items():
            info = _archive_info(archive, name, "notice")
            if info.file_size != entry["bytes"]:
                raise PublicationBundleError(
                    f"notice size mismatch for {name}: expected {entry['bytes']}, found {info.file_size}")
            if sha256(archive.read(info)) != entry["sha256"]:
                raise PublicationBundleError(f"notice hash mismatch for {name}")
        model_like = {name for name in names if name.lower().endswith(MODEL_SUFFIXES)}
        extra_models = sorted(model_like - expected_models.keys())
        if extra_models:
            raise PublicationBundleError(f"unexpected model-like entries: {', '.join(extra_models)}")
        notice_like = {name for name in names if name.startswith(prefix + "assets/notices/")}
        missing_notices = sorted(expected_notices.keys() - notice_like)
        extra_notices = sorted(notice_like - expected_notices.keys())
        if missing_notices:
            raise PublicationBundleError(f"required notice missing from archive: {', '.join(missing_notices)}")
        if extra_notices:
            raise PublicationBundleError(f"unexpected notice entries: {', '.join(extra_notices)}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    commands = parser.add_subparsers(dest="operation", required=True)
    source = commands.add_parser("source", help="verify the source notice tree")
    source.add_argument("root", nargs="?", type=Path, default=DEFAULT_ASSETS)
    artifact = commands.add_parser("artifact", help="verify a retained AAB or APK")
    artifact.add_argument("archive", type=Path)
    artifact.add_argument("--kind", choices=("aab", "apk"))
    args = parser.parse_args(argv)
    try:
        manifest = load_manifest(args.manifest)
        if args.operation == "source":
            verify_source_notices(args.root, manifest["notices"])
            print(f"publication notice source verified: {len(manifest['notices'])} notices")
        else:
            kind = args.kind or ("aab" if args.archive.suffix.lower() == ".aab" else "apk")
            verify_archive(args.archive, manifest, kind)
            print(f"publication artifact verified: {len(manifest['models'])} models, {len(manifest['notices'])} notices")
    except PublicationBundleError as error:
        print(f"publication bundle refused: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
