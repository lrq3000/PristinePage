"""Rebuild the four pinned OCR ELF objects and capture the actual link inputs."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tarfile
from zipfile import ZIP_STORED, ZipFile, ZipInfo

from prepare_ocr_android_probe import AAR, verify_file


COMMIT = "15c534717b1cb58261b58d4e4c1200c7f81f668c"
TREE = "4c35df3f5406f10506c7f1a057ed01a01434f3f6"
TESSEDIT = "tesseract4android/src/main/cpp/tesseract/src/src/ccmain/tessedit.cpp"
TESSEDIT_BLOB = "c751888359d271bbc26d26d39efbd3ade1a9a03b"
NDK = "28.2.13676358"
CMAKE = "3.22.1"
TARGETS = ("jpeg", "pngx", "leptonica", "tesseract")
TARGET_FOLDERS = ("libjpeg", "libpng", "leptonica", "tesseract")
HERE = Path(__file__).resolve().parent


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def build(repo, output, sdk):
    git = ["git", "-C", repo, "--no-replace-objects"]
    for spec, expected in ((f"{COMMIT}^{{commit}}", COMMIT), (f"{COMMIT}^{{tree}}", TREE),
                           (f"{COMMIT}:{TESSEDIT}", TESSEDIT_BLOB)):
        observed = subprocess.check_output([*git, "rev-parse", "--verify", spec], text=True).strip()
        if observed != expected:
            raise ValueError(f"{spec}: expected {expected}, observed {observed}")
    ndk = sdk / "ndk" / NDK
    cmake_package = sdk / "cmake" / CMAKE
    cmake = cmake_package / "bin"
    if f"Pkg.Revision = {NDK}" not in (ndk / "source.properties").read_text().splitlines():
        raise ValueError("Unexpected NDK revision")
    if f"Pkg.Revision = {CMAKE}" not in (cmake_package / "source.properties").read_text().splitlines():
        raise ValueError("Unexpected CMake revision")
    cmake_version = subprocess.check_output([cmake / "cmake", "--version"], text=True).splitlines()[0]
    notice = ndk / "NOTICE.toolchain"
    notice_hash = sha(notice)
    output.mkdir()
    source = output / "src"
    source.mkdir()
    # Read only exact Git objects, never build from a dirty working copy or change the retained repository.
    archive_path = output / "upstream.tar"
    subprocess.run([*git, "archive", "--format=tar", f"--output={archive_path}", COMMIT], check=True)
    with tarfile.open(archive_path) as archive:
        archive.extractall(source, filter="data")
    archive_path.unlink()
    patch = apply_patch(source)
    build_dir = output / "native"
    native_source = source / "tesseract4android/src/main/cpp"
    prefix_map = f"-ffile-prefix-map={source.as_posix()}=/src/Tesseract4Android"
    configure = [
        cmake / "cmake", "-S", native_source, "-B", build_dir, "-G", "Ninja",
        f"-DCMAKE_MAKE_PROGRAM={(cmake / 'ninja').as_posix()}",
        f"-DCMAKE_TOOLCHAIN_FILE={(ndk / 'build/cmake/android.toolchain.cmake').as_posix()}",
        "-DANDROID_ABI=arm64-v8a", "-DANDROID_PLATFORM=android-21", "-DANDROID_STL=c++_static",
        "-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON",
        "-DCMAKE_OBJECT_PATH_MAX=190",
        f"-DCMAKE_C_FLAGS={prefix_map}", f"-DCMAKE_CXX_FLAGS={prefix_map}",
        f"-DCMAKE_PROJECT_INCLUDE={(HERE / 'tesseract4android-link-evidence.cmake').as_posix()}",
    ]
    build_command = [cmake / "cmake", "--build", build_dir, "--parallel", "4", "--target", *TARGETS]
    with (output / "commands.json").open("x", encoding="utf-8") as evidence:
        json.dump({"configure": list(map(str, configure)), "build": list(map(str, build_command)),
                   "commit": COMMIT, "tree": TREE, "tessedit": TESSEDIT_BLOB, "patchSha256": sha(patch),
                   "ndk": NDK, "toolchainNoticeSha256": notice_hash, "cmake": cmake_version}, evidence, indent=2)
    with (output / "native-build.log").open("xb") as log:
        subprocess.run(configure, stdout=log, stderr=subprocess.STDOUT, check=True)
        subprocess.run(build_command, stdout=log, stderr=subprocess.STDOUT, check=True)
    verify_outputs(output, cmake)


def apply_patch(source):
    patch = HERE / "tesseract4android-4.9.0-diagnostics.patch"
    # Git must not discover the enclosing application repo and silently skip upstream-only paths.
    env = dict(os.environ, GIT_CEILING_DIRECTORIES=str(source.parent))
    for mode in (["--check"], []):
        subprocess.run(["git", "apply", "--verbose", *mode, patch], cwd=source, env=env, check=True)
    if b'OCR_PACK_OPEN_FAILED\\n' not in (source / TESSEDIT).read_bytes():
        raise ValueError("The diagnostic patch did not modify the extracted upstream source")
    return patch


def verify_outputs(output, cmake):
    build_dir = output / "native"
    with (output / "ninja-commands.txt").open("xb") as log:
        subprocess.run([cmake / "ninja", "-C", build_dir, "-t", "commands", *TARGETS], stdout=log, check=True)
    for target, folder in zip(TARGETS, TARGET_FOLDERS, strict=True):
        elf = build_dir / folder / f"lib{target}.so"
        for suffix in (".map", ".archives.tsv"):
            path = build_dir / f"{target}{suffix}"
            if not path.stat().st_size:
                raise ValueError(f"Empty {target} linker evidence: {suffix}")
        if target == "tesseract":
            data = elf.read_bytes()
            obsolete = (b"Error opening data file %s", b"Warning: TESSDATA_PREFIX %s",
                        b"Failed to open %s for writing params.", b"not present in %s!!")
            if any(marker in data for marker in obsolete) or b"OCR_PACK_OPEN_FAILED\n\0" not in data:
                raise ValueError("The rebuilt ELF did not pass the pack-open diagnostic string check")
        print(f"{elf.name} {elf.stat().st_size} {sha(elf)}", flush=True)


def package(output, upstream_aar, sdk):
    # Keep the byte-identical publisher Java/manifest resources; the app ships only arm64.
    verify_file(upstream_aar, *AAR[1:])
    libraries = {
        f"jni/arm64-v8a/lib{target}.so": output / "native" / folder / f"lib{target}.so"
        for target, folder in zip(TARGETS, TARGET_FOLDERS, strict=True)
    }
    with ZipFile(upstream_aar) as upstream:
        retained = {name: upstream.read(name) for name in upstream.namelist()
                    if not name.startswith("jni/") and not name.endswith("/")}
    strip = sdk / "ndk" / NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
    stripped = output / "stripped"
    stripped.mkdir()
    replacement = {}
    for name, path in libraries.items():
        target = stripped / path.name
        subprocess.run([strip, "--strip-unneeded", "-o", target, path], check=True)
        data = target.read_bytes()
        if not data.startswith(b"\x7fELF\x02\x01") or data[18:20] != b"\xb7\x00":
            raise ValueError(f"{name}: rebuilt object is not little-endian AArch64 ELF64")
        replacement[name] = data
        print(f"{name} {len(data)} {sha(target)}", flush=True)
    destination = output / AAR[0]
    with ZipFile(destination, "x", compression=ZIP_STORED) as rebuilt:
        for name, data in sorted({**retained, **replacement}.items()):
            rebuilt.writestr(ZipInfo(name), data)
    print(f"{destination.name} {destination.stat().st_size} {sha(destination)}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("upstream_git", type=Path)
    parser.add_argument("output", type=Path, help="new, private output directory")
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"), required=not os.environ.get("ANDROID_HOME"))
    parser.add_argument("--upstream-aar", type=Path, help="also create an ARM64 AAR using the pinned upstream Java resources")
    parser.add_argument("--package-only", action="store_true", help="package the four libraries from a completed build")
    args = parser.parse_args()
    if args.package_only and not args.upstream_aar:
        parser.error("--package-only needs the exact --upstream-aar")
    if not args.package_only:
        build(args.upstream_git.resolve(), args.output.resolve(), Path(args.sdk).resolve())
    if args.upstream_aar:
        package(args.output.resolve(), args.upstream_aar.resolve(), Path(args.sdk).resolve())
