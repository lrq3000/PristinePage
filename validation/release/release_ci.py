#!/usr/bin/env python3
"""CI helpers for PR selection, pinned OCR staging and append-only release publication."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib

from build_source_release import (
    CANDIDATE, FULL_OCR, LICENSES, LOCK, NOTICE, REPO, SUMS, VERSION, archive_entries,
    checksums, file_pin, git, promote, read_lock, regular, require, verify,
    verify_assets, verify_groups, verify_pin,
)


REPOSITORY = "lrq3000/PristinePage"
REMOTE = f"https://github.com/{REPOSITORY}"
STAGE = REPO / "validation/raw/providers/ocr-app-standard-r28c"
PROVIDER = REPO / "validation/providers/prepare_ocr_local_app.py"


def command(*args):
    return subprocess.check_output(args, text=True).strip()


def remote_pr_refs(pr):
    prefix = f"refs/pull/{pr}/"
    response = command("git", "ls-remote", REMOTE + ".git", prefix + "head", prefix + "merge")
    return {ref.removeprefix(prefix): oid for oid, ref in (line.split() for line in response.splitlines())}


def select_pr_ref(pr, ref):
    require(re.fullmatch(r"[1-9][0-9]*", pr), "PR number must be a positive integer")
    refs = remote_pr_refs(pr)
    if not ref:
        ref = f"refs/pull/{pr}/merge"
    if ref in (f"refs/pull/{pr}/head", f"refs/pull/{pr}/merge"):
        ref = refs.get(ref.rsplit("/", 1)[-1], "")
    require(re.fullmatch(r"[0-9a-f]{40}", ref) and ref in refs.values(),
            "Select this PR's current head or merge ref, or its exact SHA")
    return ref


def release_version(tag):
    match = re.fullmatch(f"v({VERSION})(?:-debug)?", tag)
    require(match and match[1] != "0.10.2",
            "Use an existing vMAJOR.MINOR.PATCH[-debug] binary tag; 0.10.2 is immutable")
    return match[1]


def validate_release_tag(tag):
    version = release_version(tag)
    commit = git(REPO, "rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}").decode().strip()
    git(REPO, "merge-base", "--is-ancestor", commit, "refs/remotes/origin/main")
    catalog = tomllib.loads(git(REPO, "show", f"{commit}:gradle/libs.versions.toml").decode())
    require(catalog["versions"]["appVersionName"] == version, "Tag version differs from the app version")
    return version, commit


def pinned_inputs(bundle, output, native):
    lock = read_lock(LOCK)
    verify_assets(bundle, lock, "ocr")
    upstream = FULL_OCR + "tesseract4android.aar"

    def selected(name):
        if native:
            return name == upstream
        return name in (CANDIDATE, NOTICE, LICENSES) or name.startswith(FULL_OCR)

    with tempfile.TemporaryDirectory(prefix=".ocr-inputs-", dir=output.parent) as temp:
        temp = Path(temp)
        entries, kept = archive_entries(bundle / lock["archive"], lock["archive_root"], temp, selected)
        verify_groups(entries, lock, kept)
        stage = temp / "outputs"
        stage.mkdir()
        for name, entry in entries.items():
            if entry.path is not None:
                target = stage / (Path(name).name if native else name)
                target.parent.mkdir(parents=True, exist_ok=True)
                entry.path.rename(target)
        if not native:
            STAGE.parent.mkdir(parents=True, exist_ok=True)
            subprocess.run([sys.executable, "-B", PROVIDER, STAGE, "--from-rebuilt", stage / FULL_OCR,
                            "--rebuilt-aar", stage / CANDIDATE, "--toolchain-notice", stage / NOTICE], check=True)
            # Only the exact binary notice companion is passed to the later APK packaging step.
            licenses = stage / LICENSES
            stage = temp / "companion"
            stage.mkdir()
            verify_and_copy(licenses, stage / "LICENSES.zip")
        promote(stage, output)


def native_evidence(native, output):
    evidence = ["tesseract4android.aar", "commands.json", "native-build.log", "ninja-commands.txt",
                "native/compile_commands.json"]
    for name in ("jpeg", "pngx", "leptonica", "tesseract"):
        evidence.extend(f"native/{name}.{kind}" for kind in ("map", "archives.tsv"))
    output.mkdir()
    pins = {}
    for entry in evidence:
        source = native / entry
        target = output / source.name
        verify_and_copy(source, target)
        pins[target.name] = file_pin(target)
    (output / SUMS).write_bytes(checksums(pins))


def verify_and_copy(source, target):
    pin = file_pin(source)
    with source.open("rb") as origin, target.open("xb") as destination:
        shutil.copyfileobj(origin, destination)
    verify_pin(target, pin)


def apk_name(version):
    return f"PristinePage-{version}-debug-arm64-v8a.apk"


def binary_assets(directory, version):
    names = {apk_name(version), "LICENSES.zip"}
    require({p.name for p in directory.iterdir()} == names | {SUMS}, "Unexpected binary artifact inventory")
    pins = {name: file_pin(directory / name) for name in names}
    regular(directory / SUMS)
    require((directory / SUMS).read_bytes() == checksums(pins), "Incorrect binary SHA256SUMS")
    return {**pins, SUMS: file_pin(directory / SUMS)}


def package_binary(version, apk, notices, output):
    require(re.fullmatch(VERSION, version) and version != "0.10.2", "Invalid debug release version")
    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"
    subprocess.run([sdk / "apksigner", "verify", "--verbose", "--print-certs", apk], check=True)
    subprocess.run([sdk / "zipalign", "-c", "-P", "16", "4", apk], check=True)
    badging = command(sdk / "aapt2", "dump", "badging", apk)
    require(re.search(rf"(?m)^package: name='app\.pristinepage\.debug'.* versionName='{re.escape(version)}-debug'",
                      badging) and "native-code: 'arm64-v8a'" in badging.splitlines(), "Unexpected debug APK identity")
    subprocess.run([sys.executable, "-B", PROVIDER, STAGE, "--apk", apk], check=True)
    output.mkdir()
    verify_and_copy(apk, output / apk_name(version))
    verify_and_copy(notices / "LICENSES.zip", output / "LICENSES.zip")
    (output / SUMS).write_bytes(checksums({path.name: file_pin(path) for path in output.iterdir()}))
    binary_assets(output, version)


class ReleaseStore:
    """GitHub transport. Digests come from the release Assets API, with byte readback for older assets."""

    def api(self, endpoint, *args):
        data = command("gh", "api", f"repos/{REPOSITORY}/{endpoint}", *args)
        return json.loads(data) if data else None

    def find(self, tag):
        pages = self.api("releases?per_page=100", "--paginate", "--slurp")
        matches = [release for page in pages for release in page if release["tag_name"] == tag]
        require(len(matches) <= 1, f"Multiple releases for {tag}")
        return matches[0] if matches else None

    def verify_tag(self, tag, commit, *, optional=False):
        ref = "refs/tags/" + tag
        response = command("git", "ls-remote", REMOTE + ".git", ref, ref + "^{}")
        found = {name: oid for oid, name in (line.split() for line in response.splitlines())}
        require((not found and optional) or found.get(ref + "^{}", found.get(ref)) == commit,
                f"Remote tag {tag} does not identify the expected commit")
        return bool(found)

    def asset_pins(self, release):
        pages = self.api(f"releases/{release['id']}/assets?per_page=100", "--paginate", "--slurp")
        result = {}
        for asset in (asset for page in pages for asset in page):
            name, digest = asset["name"], asset.get("digest") or ""
            require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", name)
                    and name not in result and asset["state"] == "uploaded",
                    f"Unexpected existing release asset: {name}")
            if re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
                result[name] = {"size": asset["size"], "sha256": digest.removeprefix("sha256:")}
                continue
            with tempfile.TemporaryDirectory(prefix="release-asset-") as temp:
                target = Path(temp) / name
                with target.open("xb") as file:
                    subprocess.run(["gh", "api", f"repos/{REPOSITORY}/releases/assets/{asset['id']}",
                                    "-H", "Accept: application/octet-stream"], stdout=file, check=True)
                result[name] = file_pin(target)
                require(result[name]["size"] == asset["size"], f"Could not read the bytes of {name}")
        return result

    def create(self, tag, commit, body, *, binary):
        args = ["gh", "release", "create", tag, "--repo", REPOSITORY, "--draft", "--prerelease", "--latest=false",
                "--target", commit, "--title", f"PristinePage {tag}", "--notes", body]
        if binary:
            args.append("--verify-tag")
        subprocess.run(args, check=True)
        return self.find(tag)

    def edit(self, release, **changes):
        data = json.dumps(changes)
        subprocess.run(["gh", "api", f"repos/{REPOSITORY}/releases/{release['id']}", "--method", "PATCH",
                        "--input", "-"], input=data, text=True, check=True, stdout=subprocess.DEVNULL)

    def upload(self, tag, asset):
        subprocess.run(["gh", "release", "upload", tag, asset, "--repo", REPOSITORY], check=True)


def compare_remote(observed, expected, *, complete=False):
    require(not (observed.keys() - expected.keys()), "Unexpected existing release assets; reconcile before publishing")
    for name, pin in observed.items():
        require(pin == expected[name], f"Existing release asset mismatch: {name}")
    if complete:
        require(observed == expected, "Source or binary release assets are incomplete")


def publish_assets(remote, tag, commit, directory, pins, body, *, binary):
    tagged = remote.verify_tag(tag, commit, optional=not binary)
    release = remote.find(tag)
    if not tagged and release:
        require(release["draft"] and release["target_commitish"] == commit, f"Wrong draft target for {tag}")
    existing = remote.asset_pins(release) if release else {}
    compare_remote(existing, pins)
    for name, pin in pins.items():
        verify_pin(directory / name, pin)
    if release is None:
        release = remote.create(tag, commit, body, binary=binary)
        require(release is not None and release["draft"], "Expected a new draft release")
        tagged = remote.verify_tag(tag, commit, optional=not binary)
        require(tagged or release["target_commitish"] == commit, f"Wrong draft target for {tag}")
        existing = remote.asset_pins(release)
        compare_remote(existing, pins)
    elif binary:
        old_body = release["body"] or ""
        if not old_body.startswith(body + "\n\n") and old_body != body:
            require("**Corresponding Source:**" not in old_body, "Existing Corresponding Source link needs review")
            remote.edit(release, body=f"{body}\n\n{old_body}" if old_body else body)
    for name in sorted(pins.keys() - existing.keys()):
        verify_pin(directory / name, pins[name])
        remote.upload(tag, directory / name)
    compare_remote(remote.asset_pins(release), pins, complete=True)
    if release["draft"]:
        remote.verify_tag(tag, commit, optional=not binary)
        remote.edit(release, draft=False, make_latest="false")
    remote.verify_tag(tag, commit)
    published = remote.find(tag)
    require(published is not None and not published["draft"], f"Release {tag} is not public")
    if binary:
        require((published["body"] or "").startswith(body), "Corresponding Source link is not prominent")
    compare_remote(remote.asset_pins(published), pins, complete=True)


def publish(kind, tag, commit, binary, source):
    version = release_version(tag)
    require(re.fullmatch(r"[0-9a-f]{40}", commit), "Expected an exact release commit")
    pins = binary_assets(binary, version)
    verify(source, read_lock(LOCK), apk=binary / apk_name(version))
    manifest = json.loads((source / "source-manifest.json").read_bytes())
    require(manifest["app_source_commit"] == commit and manifest["version"] == version,
            "Source manifest identifies a different release tag or commit")
    source_pins = {path.name: file_pin(path) for path in source.iterdir()}
    remote = ReleaseStore()
    source_tag = f"v{version}-source"
    if kind == "source":
        remote.verify_tag(tag, commit)
        binary_release = remote.find(tag)
        if binary_release:
            compare_remote(remote.asset_pins(binary_release), pins)
        publish_assets(remote, source_tag, commit, source, source_pins,
                       f"Corresponding Source (AGPL-3.0) for `{apk_name(version)}`. See `SOURCE-DELIVERY.md`.",
                       binary=False)
    else:
        remote.verify_tag(source_tag, commit)
        published = remote.find(source_tag)
        require(published is not None and not published["draft"], "Corresponding Source must be public first")
        compare_remote(remote.asset_pins(published), source_pins, complete=True)
        body = f"**Corresponding Source:** [PristinePage {version} source and build inputs]({REMOTE}/releases/tag/{source_tag})"
        publish_assets(remote, tag, commit, binary, pins, body, binary=True)


def step_outputs(**values):
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8", newline="\n") as output:
        for key, value in values.items():
            output.write(f"{key}={value}\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    pr = commands.add_parser("pr")
    pr.add_argument("number")
    pr.add_argument("ref", nargs="?", default="")
    resolve = commands.add_parser("tag")
    resolve.add_argument("tag")
    ocr = commands.add_parser("stage-ocr")
    ocr.add_argument("bundle", type=Path)
    ocr.add_argument("output", type=Path)
    ocr.add_argument("--native", action="store_true")
    native = commands.add_parser("native-evidence")
    native.add_argument("native", type=Path)
    native.add_argument("output", type=Path)
    binary = commands.add_parser("package-binary")
    binary.add_argument("version")
    for name in ("apk", "notices", "output"):
        binary.add_argument(name, type=Path)
    upload = commands.add_parser("publish")
    upload.add_argument("kind", choices=("source", "binary"))
    upload.add_argument("tag")
    upload.add_argument("commit")
    upload.add_argument("binary", type=Path)
    upload.add_argument("source", type=Path)
    args = parser.parse_args()
    try:
        if args.operation == "pr":
            step_outputs(commit=select_pr_ref(args.number, args.ref))
        elif args.operation == "tag":
            version, commit = validate_release_tag(args.tag)
            step_outputs(version=version, commit=commit, tag=args.tag)
        elif args.operation == "stage-ocr":
            pinned_inputs(args.bundle, args.output, args.native)
        elif args.operation == "native-evidence":
            native_evidence(args.native, args.output)
        elif args.operation == "package-binary":
            package_binary(args.version, args.apk, args.notices, args.output)
        elif args.operation == "publish":
            publish(args.kind, args.tag, args.commit, args.binary, args.source)
    except (ValueError, KeyError, OSError, subprocess.SubprocessError) as error:
        parser.exit(1, f"CI or release refused: {error}\n")


if __name__ == "__main__":
    main()
