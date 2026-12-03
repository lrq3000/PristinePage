#!/usr/bin/env python3
"""Assemble or verify PristinePage Corresponding Source from reviewed, pinned inputs."""

import argparse
from dataclasses import dataclass
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tarfile
import tempfile
import urllib.request
import zipfile


HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
LOCK = HERE / "source_inputs.lock.json"
CONTENTS = "CONTENTS.tsv"
SUMS = "SHA256SUMS"
MANIFEST = "source-manifest.json"
DELIVERY = "SOURCE-DELIVERY.md"
COMPANION = "SOURCE-INPUTS.zip"
COVERAGE = "RUNTIME-SOURCE-COVERAGE.json"
FULL_OCR = "build-inputs/ocr-app-standard-full/"
PACK_PREFIX = FULL_OCR + "assets/ocr-local/tessdata/"
CANDIDATE = "build-inputs/candidate/tesseract4android.aar"
NOTICE = "third-party/ndk-r28c/NOTICE.toolchain"
LICENSES = "third-party/LICENSES.zip"
HISTORICAL_ROOT_FILES = {"BUILD-SOURCE.md", "SOURCE-SUPPLEMENT.md", "recipient-recipe.py",
                         "verify-source-supplement.py"}
GZIP_HEADER = bytes.fromhex("1f8b08000000000000ff")
GZIP_LEVEL = 4  # The published Deflate stream uses level 4, not gzip's default.
FORBIDDEN = (".apk", ".aab", ".jks", ".keystore", ".p12", ".pfx")
VERSION = r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def safe_path(name):
    parts = name.split("/")
    require(not re.search(r'[\\:<>"|?*\x00-\x1f\x7f]', name)
            and all(part not in ("", ".", "..") and not part.endswith((".", " "))
                    and not part.casefold().endswith(FORBIDDEN) for part in parts),
            f"Unsafe path: {name!r}")
    return name


class Paths:
    """Reject duplicate leaves and casefold collisions at any path component."""

    def __init__(self):
        self.leaves = set()
        self.directories = set()
        self.spelling = {}

    def add(self, name):
        safe_path(name)
        parts = name.split("/")
        for index in range(1, len(parts) + 1):
            parent = "/".join(parts[:index])
            folded = parent.casefold()
            require(parent not in self.leaves and self.spelling.setdefault(folded, parent) == parent,
                    f"Duplicate or conflicting path: {name!r}")
            if index != len(parts):
                self.directories.add(parent)
        require(name not in self.directories, f"File is also a directory: {name!r}")
        self.leaves.add(name)


def regular(path):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and not getattr(info, "st_file_attributes", 0) & 0x400,
            f"Not a regular file: {path.name}")
    return info


def digest_bytes(data):
    return hashlib.sha256(data).hexdigest()


def file_pin(path):
    info = regular(path)
    with path.open("rb") as stream:
        return {"size": info.st_size, "sha256": hashlib.file_digest(stream, "sha256").hexdigest()}


def verify_pin(path, pin):
    require(file_pin(path) == pin, f"Size or SHA-256 mismatch: {path.name}")


def json_bytes(value):
    return (json.dumps(value, indent=2, sort_keys=True) + "\n").encode()


def read_lock(path, golden=False):
    lock = json.loads(path.read_bytes())
    require(lock["schema"] == 1, "Unsupported input lock schema")
    active = {} if golden else lock.get("current", {})
    dependency_pins = lock["dependency_inputs"] | active.get("dependency_inputs", {})
    # Bind the reviewed pin values independently of checkout line endings or JSON formatting.
    return {**lock, **active, "lock_sha256": digest_bytes(json_bytes(lock)),
            "dependency_inputs": {name: pin for name, pin in dependency_pins.items() if pin is not None}}


def git(repo, *args):
    return subprocess.check_output(["git", "--no-replace-objects", "-C", repo, *args])


def git_tree(repo, ref):
    commit = git(repo, "rev-parse", "--verify", "--end-of-options", ref + "^{commit}").decode().strip()
    tree = git(repo, "rev-parse", commit + "^{tree}").decode().strip()
    entries = {}
    paths = Paths()
    for row in git(repo, "ls-tree", "-rz", tree).split(b"\0")[:-1]:
        fields, raw_name = row.split(b"\t", 1)
        mode, kind, oid = fields.decode().split()
        name = raw_name.decode()
        paths.add(name)
        require(kind == "blob" and mode in ("100644", "100755"), f"Non-regular Git path: {name}")
        entries[name] = (int(mode[-3:], 8), oid)
    return commit, tree, entries


def dependency_path(name):
    return (name.startswith("gradle/") or name in {"gradle.properties", "gradlew", "gradlew.bat"}
            or name.endswith((".gradle", ".gradle.kts", ".lockfile", "/gradle.properties", ".versions.toml"))
            or (name.startswith("validation/providers/") and not name.endswith(".md")))


def dependency_bytes(name, data):
    if name == "gradle/libs.versions.toml":
        # A reviewed dependency set can be reused for a version-only bump.
        return re.sub(rb'(?m)^(appVersion(?:Name|Code) = )"[0-9.]+"(?=\r?$)', rb'\1"<version>"', data)
    return data


@dataclass(frozen=True)
class Entry:
    name: str
    mode: int
    size: int
    sha256: str
    path: Path | None

    def line(self):
        return f"{self.name}\t{self.size}\t{self.sha256}\n"


def store(name, mode, size, source, scratch=None):
    # Flat, privately owned scratch does not interpret any archive member as a filesystem path.
    digest = hashlib.sha256()
    target = None
    if scratch is not None:
        handle, filename = tempfile.mkstemp(dir=scratch)
        target = Path(filename)
        output = os.fdopen(handle, "wb")
    else:
        output = None
    try:
        while chunk := source.read(1024 * 1024):
            digest.update(chunk)
            if output is not None:
                output.write(chunk)
    finally:
        if output is not None:
            output.close()
    return Entry(name, mode, size, digest.hexdigest(), target)


def store_bytes(name, mode, data, scratch):
    return store(name, mode, len(data), io.BytesIO(data), scratch)


def app_entries(repo, entries, lock, scratch, golden):
    files = []
    dependencies = {}
    object_format = git(repo, "rev-parse", "--show-object-format").decode().strip()
    # Read raw blobs rather than working-tree bytes or git archive's export substitutions.
    command = ["git", "--no-replace-objects", "-C", repo, "cat-file", "--batch"]
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as blobs:
        try:
            for name, (mode, oid) in entries.items():
                if golden and name in lock["app_excludes"]:
                    continue
                blobs.stdin.write(oid.encode() + b"\n")
                blobs.stdin.flush()
                observed, kind, size = blobs.stdout.readline().decode().split()
                size = int(size)
                data = blobs.stdout.read(size)
                require(observed == oid and kind == "blob" and len(data) == size and blobs.stdout.read(1) == b"\n"
                        and hashlib.new(object_format, f"blob {size}\0".encode() + data).hexdigest() == oid,
                        f"Exported Git blob mismatch: {name}")
                if dependency_path(name):
                    dependencies[name] = digest_bytes(dependency_bytes(name, data))
                files.append(store_bytes("PristinePage/" + name, mode, data, scratch))
        finally:
            blobs.stdin.close()
            blobs.stdout.close()
        require(blobs.wait() == 0, "Git blob export failed")
    changed = sorted(name for name in dependencies.keys() | lock["dependency_inputs"].keys()
                     if dependencies.get(name) != lock["dependency_inputs"].get(name))
    require(not changed, f"Reviewed dependency inputs changed: {', '.join(changed)}")
    return files


def inventory(entries):
    return ("path\tbytes\tsha256\n" + "".join(entry.line() for entry in sorted(entries, key=lambda e: e.name)
                                              if entry.name != CONTENTS)).encode()


def archive_entries(archive, root, scratch=None, save=lambda _: False, canonical=False):
    paths = Paths()
    files = {}
    kept = {}
    previous = ""
    with archive.open("rb") as raw:
        if canonical:
            require(raw.read(10) == GZIP_HEADER, "Unexpected gzip header")
            raw.seek(0)
        # gzip.GzipFile closes the CRC/size check only after EOF, even if TAR parsing stops at its zero blocks.
        with gzip.GzipFile(fileobj=raw) as compressed, tarfile.open(fileobj=compressed, mode="r|") as tar:
            for member in tar:
                require(member.type == tarfile.REGTYPE and member.sparse is None, f"Non-regular TAR entry: {member.name}")
                paths.add(member.name)
                require(member.name.startswith(root + "/"), f"Unexpected TAR root: {member.name}")
                name = member.name[len(root) + 1:]
                if canonical:
                    require(previous < name and member.mode in (0o644, 0o755)
                            and (member.mtime, member.uid, member.gid, member.uname, member.gname) == (0, 0, 0, "", "")
                            and set(member.pax_headers) <= {"path"}, f"Noncanonical TAR entry: {name}")
                previous = name
                mode = 0o755 if member.mode & 0o111 else 0o644
                with tar.extractfile(member) as source:
                    if name in (CONTENTS, FULL_OCR + "pins.tsv"):
                        kept[name] = source.read()
                        source = io.BytesIO(kept[name])
                    files[name] = store(name, mode, member.size, source, scratch if save(name) else None)
            while compressed.read(1024 * 1024):
                pass
    return files, kept


def matches_group(name, group):
    return any(name.startswith(path) if path.endswith("/") else name == path for path in group["paths"])


def verify_groups(files, lock, kept, omitted=()):
    covered = set()
    for name, pin in lock["groups"].items():
        if name in omitted:
            continue
        group = [entry for entry in files.values() if matches_group(entry.name, pin)]
        group_names = {entry.name for entry in group}
        require(not group_names & covered, f"Overlapping source input group: {name}")
        covered.update(group_names)
        require(len(group) == pin["files"] and digest_bytes(inventory(group).split(b"\n", 1)[1]) == pin["sha256"],
                f"Source input group differs: {name}")
    require(covered == set(files) - {CONTENTS}, "Unreviewed source input paths")
    rows = kept[FULL_OCR + "pins.tsv"].decode().splitlines()
    require(rows[0] == "code\tbytes\tsha256", "Invalid OCR pack receipt header")
    observed = {}
    for row in rows[1:]:
        code, size, digest = row.split("\t")
        require(re.fullmatch(r"[a-z0-9_]+", code) and code != "osd" and code not in observed,
                f"Invalid or duplicate OCR pack: {code}")
        observed[code] = (int(size), digest)
    expected = {name.removeprefix(PACK_PREFIX).removesuffix(".traineddata"): (entry.size, entry.sha256)
                for name, entry in files.items() if name.startswith(PACK_PREFIX) and name.endswith(".traineddata")}
    require(len(observed) == lock["ocr_pack_count"] and observed == expected, "OCR pack receipt differs from payload")


def verify_zip(path):
    paths = Paths()
    with zipfile.ZipFile(path) as archive:
        for entry in archive.infolist():
            paths.add(entry.orig_filename)
            kind = stat.S_IFMT(entry.external_attr >> 16)
            require(not entry.is_dir() and kind in (0, stat.S_IFREG), f"Non-regular ZIP entry: {entry.filename}")
        require(archive.testzip() is None, "Damaged source companion ZIP")


def write_tar(path, root, entries):
    paths = Paths()
    with path.open("xb") as file, gzip.GzipFile(filename="", mode="wb", fileobj=file, mtime=0,
                                              compresslevel=GZIP_LEVEL) as compressed:
        with tarfile.open(fileobj=compressed, mode="w", format=tarfile.PAX_FORMAT) as tar:
            for entry in sorted(entries, key=lambda e: e.name):
                paths.add(entry.name)
                member = tarfile.TarInfo(f"{root}/{entry.name}")
                member.size, member.mode = entry.size, entry.mode
                with entry.path.open("rb") as content:
                    tar.addfile(member, content)


def checksums(pins):
    return "".join(f"{pin['sha256']}  {name}\n" for name, pin in sorted(pins.items())).encode()


def gold_sums(pins, archive_name):
    return f"{pins[archive_name]['sha256']}  {archive_name}\n{pins[COMPANION]['sha256']}  {COMPANION}\n".encode()


def asset_names(lock, kind):
    if kind == "ocr":
        return [lock["archive"]]
    return list(lock["assets"]) if kind == "golden" else [lock["archive"], COMPANION, COVERAGE, DELIVERY]


def verify_assets(bundle, lock, kind):
    for name in asset_names(lock, kind):
        require("/" not in safe_path(name), f"Invalid asset filename: {name}")
        verify_pin(bundle / name, lock["assets"][name])


def fresh_output(output):
    require(output.parent.is_dir() and not os.path.lexists(output), "Output must be absent in an existing parent")
    return tempfile.TemporaryDirectory(prefix=f".{output.name}-", dir=output.parent)


def promote(stage, output):
    # A concurrent builder can only publish a nonempty directory. Neither NTFS nor POSIX permits replacing it.
    require(not os.path.lexists(output), "Output already exists")
    stage.rename(output)


def build(args, lock):
    require(re.fullmatch(VERSION, args.version), "Version must be numeric major.minor.patch")
    require(args.golden == (args.version == "0.10.2"), "0.10.2 is reserved for offline golden reproduction")
    require(args.golden or args.apk, "A new source release requires the exact APK")
    require(not os.path.lexists(args.output), "Output already exists")
    verify_assets(args.bundle, lock, "golden" if args.golden else "source")
    verify_zip(args.bundle / COMPANION)
    commit, tree, git_entries = git_tree(args.repo, args.ref)
    if args.golden:
        require(commit == lock["golden"]["commit"] and tree == lock["golden"]["tree"], "Wrong golden app Git tree")
    apk = ({"name": args.apk.name, **file_pin(args.apk)} if args.apk else lock["golden"]["apk"])
    require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*\.apk", apk["name"]), "Use a portable debug APK filename")
    if args.golden:
        require(apk == lock["golden"]["apk"], "Wrong golden APK")
    if args.dry_run:
        assemble(args, lock, git_entries, commit, tree, apk)
        print(f"Dry run validated {commit} and the pinned inputs; no output written")
        return
    with fresh_output(args.output) as temporary:
        temporary = Path(temporary)
        scratch = temporary / "payload"
        scratch.mkdir()
        stage = temporary / "release"
        stage.mkdir()
        assemble(args, lock, git_entries, commit, tree, apk, scratch, stage)
        verify(stage, lock, args.golden, args.apk)
        promote(stage, args.output)
    print(f"Verified source release: {args.output}")


def assemble(args, lock, git_entries, commit, tree, apk, scratch=None, stage=None):
    app = app_entries(args.repo, git_entries, lock, scratch, args.golden)
    inputs, kept = archive_entries(args.bundle / lock["archive"], lock["archive_root"], scratch,
                                   lambda name: name != CONTENTS and not name.startswith("PristinePage/"),
                                   canonical=args.golden)
    verify_groups(inputs, lock, kept)
    archived_app = {name: entry for name, entry in inputs.items() if name.startswith("PristinePage/")}
    if args.golden:
        require({e.name: (e.mode, e.sha256) for e in app} ==
                {name: (e.mode, e.sha256) for name, e in archived_app.items()}, "Golden app archive differs from Git")
        require(inventory(inputs.values()) == kept[CONTENTS], "Golden CONTENTS.tsv differs")
    if stage is None:
        return
    payload = [entry for name, entry in inputs.items() if name not in archived_app and name != CONTENTS]
    root = f"PristinePage-{args.version}-source"
    archive_name = f"{root}.tar.gz"
    if args.golden:
        archive_name = lock["archive"]
    else:
        payload = [entry for entry in payload if entry.name not in HISTORICAL_ROOT_FILES]
        payload.append(store_bytes("BUILD-SOURCE.md", 0o644, instructions(commit, apk), scratch))
        historical_delivery = (args.bundle / DELIVERY).read_bytes()
        payload.append(store_bytes("dependency-source/DELIVERY-REFERENCE.md", 0o644, historical_delivery, scratch))
    payload.extend(app)
    tsv = inventory(payload)
    payload.append(store_bytes(CONTENTS, 0o644, tsv, scratch))
    write_tar(stage / archive_name, root, payload)
    for name in (COMPANION, COVERAGE):
        shutil.copyfile(args.bundle / name, stage / name)
    release_pins = {name: file_pin(stage / name) for name in (archive_name, COMPANION, COVERAGE)}
    if args.golden:
        verify_pin(stage / archive_name, lock["assets"][archive_name])
        for name in (DELIVERY, MANIFEST):
            shutil.copyfile(args.bundle / name, stage / name)
        (stage / SUMS).write_bytes(gold_sums(release_pins, archive_name))
        return
    (stage / DELIVERY).write_bytes(instructions(commit, apk))
    release_pins[DELIVERY] = file_pin(stage / DELIVERY)
    (stage / MANIFEST).write_bytes(json_bytes({
        "schema": 1, "license": "AGPL-3.0", "version": args.version, "app_source_commit": commit,
        "app_git_tree": tree, "apk": apk, "archive": archive_name, "files": len(payload),
        "contents_sha256": digest_bytes(tsv), "assets": release_pins,
        "source_inputs_lock_sha256": lock["lock_sha256"],
    }))
    (stage / SUMS).write_bytes(checksums({**release_pins, MANIFEST: file_pin(stage / MANIFEST)}))


def instructions(commit, apk):
    return f"""# PristinePage debug — Corresponding Source

`PristinePage/` contains the exact Git source at `{commit}` (AGPL-3.0). The binary is `{apk['name']}`, {apk['size']} bytes, SHA-256 `{apk['sha256']}`. Verify the source assets against `SHA256SUMS` and the binary binding against `source-manifest.json`.

The TAR contains the pinned Tesseract4Android source, upstream commit/tree provenance, the exact runtime build inputs and 124 recognition packs, the APK's pinned diagnostic AAR, dependency source and notices. Keep `SOURCE-INPUTS.zip` with the TAR. `RUNTIME-SOURCE-COVERAGE.json` describes the reviewed dependency set; historical APK class counts, prior build observations and review limitations are historical. See `COMPONENT-SOURCE.md` and `dependency-source/DELIVERY-REFERENCE.md` for exact upstream checkout, build rules, and unresolved upstream reproducibility limits.

To stage the APK inputs from a trusted extraction, work in `PristinePage/`. Copy `../build-inputs/ocr-app-standard-full/` to `validation/raw/providers/ocr-app-standard-full/`, then run:

```sh
python -B validation/providers/prepare_ocr_local_app.py validation/raw/providers/ocr-app-standard-r28c --from-rebuilt validation/raw/providers/ocr-app-standard-full --rebuilt-aar ../build-inputs/candidate/tesseract4android.aar --toolchain-notice ../third-party/ndk-r28c/NOTICE.toolchain
```

Use the checked-in wrapper, JDK 21, Android compile SDK 37 and Build Tools 36.0.0. Use a prepopulated checksum-verified dependency cache with `./gradlew :verifyBundledOcr --offline --dependency-verification=strict`, then `./gradlew :app:assembleDebug --offline --dependency-verification=strict` with your own debug keystore as documented in `PristinePage/validation/release/README.md`. The publisher's ephemeral signing key is not distributed; a recipient build need not reproduce the APK hash or upgrade an earlier installation.

For native reproduction using Windows, obtain the exact upstream Git commit named in `provenance/` and run `PristinePage/validation/providers/build_ocr_diagnostic_runtime.py` with the pinned publisher AAR, NDK 28.2.13676358 and CMake 3.22.1. Any new AAR is separate build evidence and requires review before replacing the APK's pinned input.
""".encode()


def verify(output, lock, golden=False, apk=None):
    require(output.is_dir() and not output.is_symlink(), "Invalid source release directory")
    names = {path.name for path in output.iterdir()}
    if golden:
        require(names == set(lock["assets"]), "Unexpected golden output inventory")
        verify_assets(output, lock, "golden")
        if apk:
            require({"name": apk.name, **file_pin(apk)} == lock["golden"]["apk"], "Wrong golden APK")
        return
    regular(output / MANIFEST)
    manifest = json.loads((output / MANIFEST).read_bytes())
    require(manifest["schema"] == 1 and manifest["license"] == "AGPL-3.0", "Invalid source manifest")
    require(manifest["source_inputs_lock_sha256"] == lock["lock_sha256"], "Source manifest uses a different input lock")
    version = manifest["version"]
    require(re.fullmatch(VERSION, version) and version != "0.10.2", "Invalid source manifest version")
    root = f"PristinePage-{version}-source"
    archive_name = f"{root}.tar.gz"
    assets = manifest["assets"]
    require(manifest["archive"] == archive_name and set(assets) == {archive_name, COMPANION, DELIVERY, COVERAGE},
            "Invalid source manifest inventory")
    require(names == set(assets) | {SUMS, MANIFEST}, "Unexpected source release inventory")
    for name, pin in assets.items():
        verify_pin(output / name, pin)
    for name in (COMPANION, COVERAGE):
        verify_pin(output / name, lock["assets"][name])
    regular(output / SUMS)
    require((output / SUMS).read_bytes() == checksums({**assets, MANIFEST: file_pin(output / MANIFEST)}),
            "Incorrect SHA256SUMS")
    if apk:
        require(manifest["apk"] == {"name": apk.name, **file_pin(apk)}, "Source manifest binds a different APK")
    require((output / DELIVERY).read_bytes() == instructions(manifest["app_source_commit"], manifest["apk"]),
            "Source delivery guide differs from its manifest")
    verify_zip(output / COMPANION)
    files, kept = archive_entries(output / archive_name, root, canonical=True)
    require(len(files) == manifest["files"] and inventory(files.values()) == kept[CONTENTS]
            and digest_bytes(kept[CONTENTS]) == manifest["contents_sha256"], "Incorrect TAR file inventory")
    build_guide = files.pop("BUILD-SOURCE.md")
    require(build_guide.sha256 == assets[DELIVERY]["sha256"], "Incorrect embedded build guide")
    reference = files.pop("dependency-source/DELIVERY-REFERENCE.md")
    require(reference.sha256 == lock["assets"][DELIVERY]["sha256"], "Incorrect dependency delivery reference")
    third_party = {name: entry for name, entry in files.items() if not name.startswith("PristinePage/")}
    verify_groups(third_party, lock, kept, omitted=("app", "historical"))


def fetch_bundle(args, lock):
    # A public asset is an origin; its authenticated content identity is always the lock, never the URL.
    require(re.fullmatch(r"https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/releases/download/[A-Za-z0-9_.-]+",
                         args.release_url), "Use an HTTPS GitHub public release asset base URL")
    with fresh_output(args.output) as temporary:
        stage = Path(temporary) / "bundle"
        stage.mkdir()
        for name in asset_names(lock, args.kind):
            require("/" not in safe_path(name), "Invalid asset filename")
            pin = lock["assets"][name]
            with urllib.request.urlopen(f"{args.release_url}/{name}", timeout=60) as source:
                with (stage / name).open("xb") as destination:
                    remaining = pin["size"]
                    while remaining and (chunk := source.read(min(remaining, 1024 * 1024))):
                        destination.write(chunk)
                        remaining -= len(chunk)
                    require(not remaining and not source.read(1), f"Wrong downloaded size: {name}")
            verify_pin(stage / name, pin)
        promote(stage, args.output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for command in ("build", "verify", "fetch"):
        sub = commands.add_parser(command)
        sub.add_argument("--lock", type=Path, default=LOCK)
        sub.add_argument("--output", type=Path, required=True)
        if command in ("build", "verify"):
            sub.add_argument("--golden", action="store_true")
            sub.add_argument("--apk", type=Path)
        if command == "build":
            sub.add_argument("--repo", type=Path, default=REPO)
            sub.add_argument("--ref", required=True)
            sub.add_argument("--version", required=True)
            sub.add_argument("--bundle", type=Path, required=True)
            sub.add_argument("--dry-run", action="store_true")
        if command == "fetch":
            sub.add_argument("--release-url", help="optional mirror of the pinned public assets")
            sub.add_argument("--kind", choices=("ocr", "source", "golden"), default="source")
    args = parser.parse_args()
    try:
        golden = getattr(args, "golden", False) or getattr(args, "kind", None) == "golden"
        lock = read_lock(args.lock, golden)
        if args.command == "build":
            build(args, lock)
        elif args.command == "verify":
            verify(args.output, lock, args.golden, args.apk)
            print(f"Verified source release: {args.output}")
        else:
            args.release_url = args.release_url or lock["public_release_url"]
            fetch_bundle(args, lock)
    except (ValueError, KeyError, OSError, tarfile.TarError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Source release refused: {error}\n")


if __name__ == "__main__":
    main()
