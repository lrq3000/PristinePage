"""One CPU-only LDPlayer witness for the private Sdcb GCDRNet candidate.

The runner reuses the pinned shared LDPlayer allocator in
validation/decode/run_picker_adapter.py, claims exactly one released guest under
the host-wide coordination directory, installs the exact debug app/test pair from
this worktree, pushes the two private graphs to a guest staging directory, runs
the instrumentation witness, pulls only synthetic outputs, and verifies graceful
shutdown and allocator release. It never deletes a guest, changes another guest,
opens a physical device, publishes an APK or merges anything.
"""

from __future__ import annotations

if not __debug__:
    raise RuntimeError("Optimized Python execution is not authorized for this operational runner")

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]
ALLOCATOR = "c13b2a312fa935b0f9bb4b97e05bf9e71bd4ac16d7c61e382cb8383140a01310"
COORD = Path(os.environ["LOCALAPPDATA"]) / "agent-emulators/ldplayer"
CONSOLE = Path(r"C:\LDPlayer\LDPlayer9\ldconsole.exe")
ADB = CONSOLE.with_name("adb.exe")
SIGNER = "7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee"
APP = "app.pristinepage.debug"
TEST = "app.pristinepage.debug.test"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "app.pristinepage.provider.GcdrNetQualificationTest"
APPEARANCE_TEST_CLASS = "app.pristinepage.provider.GcdrNetAppearanceProviderTest"
PERSISTENCE_TEST_CLASS = "app.pristinepage.provider.GcdrNetAppearancePersistenceTest"
J1_METHOD = "twelveMegapixelOrdinaryJourneyAndBatch"
OTHER_PERSISTENCE_METHODS = (
    "providerRecipeSavesReopensAndRendersThroughTheApplication",
    "providerRecipeExportsOneNamedJpegAndPinsItsExactGcAsset",
    "combinedUvAndGcRecipeSavesRendersAndExportsBothPins",
    "providerBatchAppliesToTwoPages",
    "cameraSourceAtFourThousandTargetRefusesBeforeFreeze",
    "twelveMegapixelZipAndClassicalBoundary",
    "providerZipExportsAndPdfUsesTheGlobalProfileGate",
    "providerZipPostFreezeFailureRetiresPins",
    "ordinarySafeFailureMatrix",
)
PAGE_NAMES = {
    "white-faint-pencil", "cream-dark-ink", "colored-content", "shadowed-color",
    "shadow-gradient", "low-contrast-text", "large-soft-shadow", "large-page-shadow",
}
GC_SHA256 = "403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3"
DR_SHA256 = "98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94"
UVDOC_SHA256 = "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6"
UVDOC_BYTES = 31_684_150
GC_BYTES = 5_958_076
DR_BYTES = 16_015_066


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def host_json(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def load_allocator(root: Path, guest: str, raw: Path, owner: str):
    path = root / "validation/decode/run_picker_adapter.py"
    need(sha(path) == ALLOCATOR, "Shared allocator driver changed")
    code = path.read_text(encoding="utf-8")
    for old, new, count in (
        ('ROOT = Path(r"X:\\local-workspace\\.worktrees\\paperlight-v1")', f"ROOT = Path({str(root)!r})", 1),
        ('NAME = "LOCAL_TEST_INSTANCE"', f"NAME = {guest!r}", 1),
        ('OWNER = "LOCAL_SESSION"', f"OWNER = {owner!r}", 1),
        ('        self.raw = ROOT / "validation/raw/decode"', f"        self.raw = Path({str(raw)!r})", 1),
        ('assert re.fullmatch(r"picker-adapter-[a-z0-9-]+", prefix)', 'assert re.fullmatch(r"gcdrnet-[0-9a-f]+", prefix)', 1),
        ('record["installation"] == str(CONSOLE.parent) and record["name"] == NAME and record["index"] == 2',
         'record["installation"] == str(CONSOLE.parent) and record["name"] == NAME and record["index"] == self.index', 1),
        ('                        lines = [line.strip() for line in self.command([CONSOLE, "adb", "--index", "2", "--command", "get-serialno"]).splitlines() if line.strip()]\n                        serial = lines[0] if len(lines) == 1 and lines[0].startswith("emulator-") else None',
         '                        serial = self.serial_or_none()', 1),
        ('                        state = self.command([ADB, "-s", serial, "get-state"], allowed=(0, 1)).strip()\n                        boot = self.command([ADB, "-s", serial, "shell", "getprop", "sys.boot_completed"], allowed=(0, 1)).strip()\n                        package = self.command([ADB, "-s", serial, "shell", "pm", "path", "android"], allowed=(0, 1)).strip()',
         '                        ready = self.adb_ready(serial)\n                        if ready is None:\n                            time.sleep(2)\n                            continue\n                        state, boot, package = ready', 1),
        ('"--index", "2"', '"--index", str(self.index)', 4),
    ):
        need(code.count(old) == count, f"Shared allocator adapter no longer matches: {old!r}")
        code = code.replace(old, new)
    namespace = {"__name__": "_gcdrnet_allocator", "__file__": str(path)}
    exec(compile(code, str(path), "exec"), namespace)
    return namespace


def host_tool(name: str) -> Path:
    sdk_value = os.environ.get("ANDROID_HOME")
    need(sdk_value, "ANDROID_HOME is required for APK identity inspection")
    sdk = Path(sdk_value)
    for build_tools in sorted((sdk / "build-tools").glob("*"), reverse=True):
        candidate = build_tools / name
        if candidate.is_file():
            return candidate
    raise RuntimeError(f"Missing Android build tool {name}")


def inspect_apk(path: Path) -> dict:
    need(path.is_file(), f"Missing APK {path}")
    badging = subprocess.run(
        [str(host_tool("aapt2.exe")), "dump", "badging", str(path)],
        check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
    ).stdout
    package = re.search(r"^package: name='([^']+)' versionCode='([^']*)' versionName='([^']*)'", badging, re.M)
    need(package is not None, f"Cannot parse badging for {path}")
    certificates = subprocess.run(
        [str(host_tool("apksigner.bat")), "verify", "--print-certs", str(path)],
        check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
    ).stdout
    digest = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})", certificates)
    need(digest is not None and digest.group(1) == SIGNER, f"Unexpected signer for {path}")
    return {
        "path": str(path),
        "bytes": path.stat().st_size,
        "sha256": sha(path),
        "package": package.group(1),
        "versionCode": int(package.group(2)) if package.group(2) else None,
        "versionName": package.group(3),
        "certificateSha256": digest.group(1),
    }


def main() -> None:
    global APP, TEST
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--guest", required=True, help="Exact released LDPlayer record name")
    parser.add_argument("--index", required=True, type=int, help="Observed current index of that guest")
    parser.add_argument("--fixture", default=uuid.uuid4().hex)
    parser.add_argument("--app-package", default=APP)
    parser.add_argument("--test-package", default=TEST)
    parser.add_argument("--app-apk", type=Path, default=ROOT / "app/build/outputs/apk/debug/app-debug.apk")
    parser.add_argument("--test-apk", type=Path, default=ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
    parser.add_argument("--models", type=Path, default=ROOT / ".local-evidence/gcdrnet-1.0.0/graphs")
    parser.add_argument("--pages", type=Path, default=ROOT / ".local-evidence/gcdrnet-1.0.0/design-pages")
    parser.add_argument("--desktop-reference", type=Path, default=ROOT / ".local-evidence/gcdrnet-1.0.0/desktop-reference")
    parser.add_argument("--uvdoc-model", type=Path, required=True, help="Exact private UVDoc ONNX model for the combined witness")
    options = parser.parse_args()
    APP = options.app_package
    TEST = options.test_package

    need(Path.cwd().resolve() == ROOT.resolve(), "Run from the assigned worktree root")
    need(re.fullmatch(r"[0-9a-f]{32}", options.fixture) is not None, "Fixture token must be 32 lowercase hex characters")
    fixture = options.fixture
    raw = ROOT / ".local-evidence/gcdrnet-device"
    raw.mkdir(parents=True, exist_ok=True)
    prefix = f"gcdrnet-{fixture}"
    artifacts_path = raw / f"{prefix}-artifacts.json"
    need(not artifacts_path.exists(), "A witness with this fixture token already exists")
    source_commit = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, check=True,
        stdout=subprocess.PIPE, text=True).stdout.strip()
    need(re.fullmatch(r"[0-9a-f]{40}", source_commit) is not None, "Source commit is not exact")

    gc = options.models / "gcdrnet_gcnet_sim.onnx"
    dr = options.models / "gcdrnet_drnet_sim.onnx"
    need(gc.stat().st_size == GC_BYTES and sha(gc) == GC_SHA256, "GC graph identity changed")
    need(dr.stat().st_size == DR_BYTES and sha(dr) == DR_SHA256, "DR graph identity changed")
    uvdoc = options.uvdoc_model
    need(uvdoc.stat().st_size == UVDOC_BYTES and sha(uvdoc) == UVDOC_SHA256, "UVDoc graph identity changed")
    app = inspect_apk(options.app_apk)
    test = inspect_apk(options.test_apk)
    need(app["package"] == APP and test["package"] == TEST, "APK package identity changed")
    need(app["versionCode"] is not None, "App APK has no versionCode")
    artifacts_path.write_text(json.dumps({
        "sourceCommit": source_commit,
        "sources": {
            "gc": {"path": str(gc), "bytes": GC_BYTES, "sha256": GC_SHA256},
            "dr": {"path": str(dr), "bytes": DR_BYTES, "sha256": DR_SHA256},
            "uvdoc": {"path": str(uvdoc), "bytes": UVDOC_BYTES, "sha256": UVDOC_SHA256},
        },
        "artifacts": {"app": app, "test": test},
    }, indent=2) + "\n", encoding="utf-8")

    record_path = COORD / f"{options.guest}.json"
    need(record_path.is_file(), "No allocator record for the requested guest")
    record = host_json(record_path)
    need(record.get("installation") == str(CONSOLE.parent), "Guest installation differs")
    need(record.get("index") == options.index, "Guest index changed")
    need(record.get("owner") is None and record.get("state") == "stopped-released", "Guest is not released")
    need(record.get("shutdown_verified") is True and not record.get("keep_running") and not record.get("handoff_to"),
         "Guest release is not clean")
    need(record.get("created_by_agent") is True, "Guest is not agent-created")
    need(not (COORD / "allocation.lock").exists(), "Another allocator operation holds the shared lock")
    slot = host_json(COORD / "allocation-owner.json")
    need(slot.get("state") == "released", "The shared allocation slot is not released")

    owner = f"gcdrnet-{os.environ.get('OPENCODE_SESSION_ID', 'session')}"
    namespace = load_allocator(ROOT, options.guest, raw, owner)
    base = namespace["PickerAdapterRun"]

    class Run(base):
        nat = None

        def exact(self, rows):
            matches = [row for row in rows if row[1] == namespace["NAME"]]
            need(len(matches) == 1 and int(matches[0][0]) == self.index, "Owned guest identity changed")
            return matches[0]

        def observe_nat(self, query):
            rows = self.command(["pwsh", "-NoProfile", "-Command", query], timeout=45).splitlines()
            observed = []
            for line in rows:
                if "|" not in line:
                    continue
                pid, command_line = line.split("|", 1)
                need(pid.isdigit() and command_line, "Malformed LDPlayer NAT engine observation")
                observed.append((int(pid), command_line))
            return observed

        def record_nat(self):
            """Record the per-instance NAT helper established by the normal LDPlayer launch."""
            network = f"LdNatNetwork{self.index}"
            query = ("$rows = @(Get-CimInstance Win32_Process -Filter \"Name='VBoxNetNAT.exe'\" | "
                     "ForEach-Object { \"$($_.ProcessId)|$($_.CommandLine)\" }); "
                     "[Console]::Out.Write(($rows -join \"`n\"))")
            for pid, command_line in self.observe_nat(query):
                if f"--network {network} " in command_line + " ":
                    state = self.process(pid)
                    need(state is not None and state["running"], "Observed LDPlayer NAT engine is not running")
                    self.nat = {"pid": pid, "network": network, "start": state["start"], "source": "ldplayer-launch"}
                    self.save(self.path("nat.json"), self.nat)
                    return
            raise RuntimeError("LDPlayer did not start the expected NAT engine")

        def serial_or_none(self):
            try:
                output = self.command([CONSOLE, "adb", "--index", str(self.index), "--command", "get-serialno"], timeout=15)
            except subprocess.TimeoutExpired:
                return None
            lines = [line.strip() for line in output.splitlines() if line.strip()]
            return lines[0] if len(lines) == 1 and lines[0].startswith("emulator-") else None

        def adb_ready(self, serial):
            try:
                state = self.command([ADB, "-s", serial, "get-state"], allowed=(0, 1)).strip()
                boot = self.command([ADB, "-s", serial, "shell", "getprop", "sys.boot_completed"], allowed=(0, 1)).strip()
                package = self.command([ADB, "-s", serial, "shell", "pm", "path", "android"], allowed=(0, 1)).strip()
            except subprocess.TimeoutExpired:
                return None
            return state, boot, package

        def adb(self, *arguments, timeout=30, allowed=(0,)):
            return self.command([str(ADB), "-s", self.serial, *map(str, arguments)], timeout=timeout, allowed=allowed)

        def installed_hash_optional(self, package):
            paths = [line for line in self.adb("shell", "pm", "path", package, allowed=(0, 1)).splitlines() if line.startswith("package:")]
            if not paths:
                return None
            need(len(paths) == 1, f"Ambiguous package path for {package}")
            return self.adb("shell", "sha256sum", paths[0][8:]).split()[0]

        def install(self, artifact, role):
            before = self.installed_hash_optional(artifact["package"])
            if before != artifact["sha256"]:
                flags = ["-r", "--no-streaming"]
                if role == "test":
                    flags.insert(0, "-t")
                result = self.adb("install", *flags, artifact["path"], timeout=300, allowed=(0, 1))
                if "Success" not in result:
                    need("VERSION_DOWNGRADE" in result or "downgrade" in result.lower(),
                         f"{role} install failed: {result}")
                    flags.append("-d")
                    result = self.adb("install", *flags, artifact["path"], timeout=300, allowed=(0, 1))
                need("Success" in result, f"{role} install did not succeed: {result}")
            after = self.installed_hash_optional(artifact["package"])
            need(after == artifact["sha256"], f"{role} installed bytes differ: {before} -> {after}")
            dump = self.adb("shell", "dumpsys", "package", artifact["package"], timeout=60)
            self.path(f"{role}-package.txt").write_text(dump, encoding="utf-8")
            if artifact["versionCode"] is not None:
                need(re.search(r"versionCode=" + str(artifact["versionCode"]) + r"\b", dump) is not None,
                     f"{role} versionCode is not the exact built artifact")
            return {"before": before, "installed": after, "artifact": artifact}

        def install_and_test(self):
            need(self.serial is not None, "No claimed serial")
            api = int(self.adb("shell", "getprop", "ro.build.version.sdk").strip())
            abis = self.adb("shell", "getprop", "ro.product.cpu.abilist").strip()
            need(api == 28 and "arm64-v8a" in abis, "Claimed guest cannot run the exact arm64 library")
            memory_before = self.adb("shell", "dumpsys", "meminfo", APP, timeout=30, allowed=(0, 1))
            self.path("meminfo-before.txt").write_text(memory_before, encoding="utf-8")
            installed = {"app": self.install(app, "app"), "test": self.install(test, "test")}
            registry = self.adb("shell", "pm", "list", "instrumentation", APP)
            self.path("registry.txt").write_text(registry, encoding="utf-8")
            need(f"instrumentation:{TEST}/{RUNNER} (target={APP})" in registry, "Exact instrumentation is not registered")

            remote = f"/data/local/tmp/gcdrnet-{fixture}"
            self.adb("shell", "rm", "-rf", remote, allowed=(0, 1))
            self.adb("shell", "mkdir", "-p", remote)
            self.adb("shell", "mkdir", "-p", f"{remote}/pages")
            for local, name, digest in ((gc, "gcdrnet_gcnet_sim.onnx", GC_SHA256), (dr, "gcdrnet_drnet_sim.onnx", DR_SHA256),
                                        (uvdoc, "inference.onnx", UVDOC_SHA256)):
                self.adb("push", local, f"{remote}/{name}", timeout=180)
                staged = self.adb("shell", "sha256sum", f"{remote}/{name}").split()
                need(len(staged) == 2 and staged[0] == digest, f"Staged model changed: {name}")
            for page in sorted(options.pages.glob("*-source.png")):
                self.adb("push", page, f"{remote}/pages/{page.name}", timeout=120)
                staged = self.adb("shell", "sha256sum", f"{remote}/pages/{page.name}").split()
                need(len(staged) == 2 and staged[0] == sha(page), f"Staged page changed: {page.name}")
            staged_names = {path.name.removesuffix("-source.png") for path in options.pages.glob("*-source.png")}
            need(staged_names == PAGE_NAMES, f"Authored appearance page set changed: {sorted(staged_names)}")
            # The persistence witness appends each marker. A same-fixture rerun
            # must not compare against stale duplicate lines.
            self.adb("shell", "rm", "-f", f"/sdcard/Android/data/{APP}/files/gcdrnet-persistence-{fixture}.txt", allowed=(0, 1))
            self.adb("logcat", "-c", timeout=30)

            def instrument(expression: str, label: str) -> str:
                run_output = self.adb(
                    "shell", "am", "instrument", "-w", "-r",
                    "-e", "class", expression, "-e", "gcdrnetFixture", fixture,
                    f"{TEST}/{RUNNER}",
                    timeout=1800, allowed=(0,),
                )
                self.path(f"instrumentation-{label}.txt").write_text(run_output, encoding="utf-8")
                return run_output

            # Isolate the process-memory witness in a clean instrumentation
            # process. The other eleven tests, including the 12 MP ZIP and
            # 7.08 MP fixtures, are a separate process and have no absolute
            # process-memory assertion.
            j1_output = instrument(f"{PERSISTENCE_TEST_CLASS}#{J1_METHOD}", "j1")
            need("OK (1 test)" in j1_output, f"The isolated J1 memory witness did not pass: {j1_output[-3000:]}")
            need("FAILURES!!!" not in j1_output, "The isolated J1 memory witness reported failures")
            remaining_expression = ",".join(
                [TEST_CLASS, APPEARANCE_TEST_CLASS] +
                [f"{PERSISTENCE_TEST_CLASS}#{method}" for method in OTHER_PERSISTENCE_METHODS]
            )
            remaining_output = instrument(remaining_expression, "remaining")
            need("OK (11 tests)" in remaining_output, f"The remaining eleven tests did not pass: {remaining_output[-3000:]}")
            need("FAILURES!!!" not in remaining_output, "The remaining eleven tests reported failures")
            output = ("J1 isolated process:\n" + j1_output + "\nRemaining matrix:\n" + remaining_output)
            self.path("instrumentation.txt").write_text(output, encoding="utf-8")
            logcat = self.adb("shell", "logcat", "-d", "-v", "time", "-s", "GcdrNetWitness:I", "GcdrNetAppearanceWitness:I", timeout=60)
            self.path("witness.txt").write_text(logcat, encoding="utf-8")
            memory_after = self.adb("shell", "dumpsys", "meminfo", APP, timeout=30, allowed=(0, 1))
            self.path("meminfo-after.txt").write_text(memory_after, encoding="utf-8")

            remote_output = f"/sdcard/Android/data/{APP}/files/gcdrnet-{fixture}"
            pull_parent = raw / f"{prefix}-pull"
            need(not pull_parent.exists(), "Synthetic pull directory already exists")
            pull_parent.mkdir(parents=True)
            self.adb("pull", remote_output, pull_parent, timeout=180)
            android_dir = pull_parent / f"gcdrnet-{fixture}"
            need(android_dir.is_dir(), "Pulled synthetic output directory is missing")
            appearance_remote = f"/sdcard/Android/data/{APP}/files/gcdrnet-appearance-{fixture}"
            appearance_parent = raw / f"{prefix}-appearance"
            need(not appearance_parent.exists(), "Appearance pull directory already exists")
            appearance_parent.mkdir(parents=True)
            self.adb("pull", appearance_remote, appearance_parent, timeout=180)
            appearance_dir = appearance_parent / f"gcdrnet-appearance-{fixture}"
            need(appearance_dir.is_dir(), "Pulled appearance output directory is missing")
            appearance_result = appearance_dir / "result.tsv"
            need(appearance_result.is_file() and len(appearance_result.read_text(encoding="utf-8").splitlines()) == 16,
                 "Appearance result does not contain sixteen runs")
            worst_millis = max(int(line.split("\t")[3]) for line in appearance_result.read_text(encoding="utf-8").splitlines())
            worst_pss = max(int(line.split("\t")[5]) for line in appearance_result.read_text(encoding="utf-8").splitlines())
            memory_result = appearance_dir / "memory.tsv"
            need(memory_result.is_file() and len(memory_result.read_text(encoding="utf-8").splitlines()) == 16,
                 "Appearance memory result does not contain sixteen runs")
            memory_rows = [line.split("\t") for line in memory_result.read_text(encoding="utf-8").splitlines()]
            worst_charge = max(int(row[3]) for row in memory_rows)
            reserves = {int(row[4]) for row in memory_rows}
            need(reserves == {64 * 1024 * 1024}, f"Appearance reserve changed: {sorted(reserves)}")
            worst_pss_delta = max(int(row[6]) for row in memory_rows)
            worst_native_delta = max(int(row[8]) for row in memory_rows)
            gc_parity = raw / f"{prefix}-gc-parity.json"
            gc_comparison = subprocess.run(
                [sys.executable, "-B", str(ROOT / "validation/providers/compare_gcdrnet_gc_parity.py"),
                 "--android", str(appearance_dir), "--design", str(options.pages), "--output", str(gc_parity)],
                check=False, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
            )
            need(gc_comparison.returncode == 0, f"GC-only parity comparison failed: {gc_comparison.stderr}")
            gc_summary = host_json(gc_parity)
            need(gc_summary["worstMaxAbs"] <= 1, f"GC-only parity differs by {gc_summary['worstMaxAbs']} levels")
            self.path("gc-parity-summary.txt").write_text(gc_comparison.stdout, encoding="utf-8")
            persistence_remote = f"/sdcard/Android/data/{APP}/files/gcdrnet-persistence-{fixture}.txt"
            persistence_local = raw / f"{prefix}-persistence.txt"
            need(not persistence_local.exists(), "Persistence evidence file already exists")
            self.adb("pull", persistence_remote, persistence_local, timeout=60)
            need(persistence_local.is_file(), "Pulled persistence evidence is missing")
            persistence_evidence = persistence_local.read_text(encoding="utf-8").splitlines()
            need(sorted(persistence_evidence) == sorted([
                "save-reopen-render OK", "named-jpeg-pin OK", "combined-uv-gc-export OK",
                "batch-provider-ok", "12mp-ordinary-ok", "12mp-batch-ok", "12mp-safe-failure-ok",
                "safe-failure-ok", "zip-pdf-boundary-ok", "camera-source-boundary-ok",
                "12mp-zip-ok", "12mp-classical-refusal-ok", "zip-post-freeze-retire-ok",
                "zip-after-acquire-retire-ok", "zip-staged-cancel-retire-ok", "zip-orphan-sweep-ok",
                "zip-retryable-cancel-retire-ok", "7mp-classical-ok",
            ]), f"Persistence evidence is incomplete: {persistence_evidence}")
            twelve_remote = f"/sdcard/Android/data/{APP}/files/gcdrnet-12mp-{fixture}"
            twelve_parent = raw / f"{prefix}-12mp"
            need(not twelve_parent.exists(), "12 MP pull directory already exists")
            twelve_parent.mkdir(parents=True)
            self.adb("pull", twelve_remote, twelve_parent, timeout=240)
            twelve_dir = twelve_parent / f"gcdrnet-12mp-{fixture}"
            need(twelve_dir.is_dir(), "Pulled 12 MP output directory is missing")
            for name in ("source.png", "light.png", "medium.png", "journey.tsv"):
                need((twelve_dir / name).is_file(), f"12 MP output is missing {name}")
            quality_path = raw / f"{prefix}-12mp-quality.json"
            quality = subprocess.run(
                [sys.executable, "-B", str(ROOT / "validation/providers/analyze_12mp_ordinary_quality.py"),
                 "--source", str(twelve_dir / "source.png"), "--light", str(twelve_dir / "light.png"),
                 "--medium", str(twelve_dir / "medium.png"), "--output", str(quality_path)],
                check=False, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
            )
            need(quality.returncode == 0, f"12 MP quality analysis failed: {quality.stderr}")
            quality_summary = host_json(quality_path)
            self.path("12mp-quality-summary.txt").write_text(quality.stdout, encoding="utf-8")
            twelve_zip_remote = f"/sdcard/Android/data/{APP}/files/gcdrnet-12mp-zip-{fixture}"
            twelve_zip_parent = raw / f"{prefix}-12mp-zip"
            need(not twelve_zip_parent.exists(), "12 MP ZIP pull directory already exists")
            twelve_zip_parent.mkdir(parents=True)
            self.adb("pull", twelve_zip_remote, twelve_zip_parent, timeout=240)
            twelve_zip_dir = twelve_zip_parent / f"gcdrnet-12mp-zip-{fixture}"
            need(twelve_zip_dir.is_dir() and (twelve_zip_dir / "zip-classical.tsv").is_file(),
                 "Pulled 12 MP ZIP evidence is missing")
            twelve_zip_summary = (twelve_zip_dir / "zip-classical.tsv").read_text(encoding="utf-8")
            camera_remote = f"/sdcard/Android/data/{APP}/files/gcdrnet-camera-{fixture}"
            camera_parent = raw / f"{prefix}-camera"
            need(not camera_parent.exists(), "Camera boundary pull directory already exists")
            camera_parent.mkdir(parents=True)
            self.adb("pull", camera_remote, camera_parent, timeout=240)
            camera_dir = camera_parent / f"gcdrnet-camera-{fixture}"
            need(camera_dir.is_dir() and (camera_dir / "camera.tsv").is_file(),
                 "Pulled camera source boundary evidence is missing")
            camera_summary = (camera_dir / "camera.tsv").read_text(encoding="utf-8")
            self.path("camera-source-boundary.txt").write_text(camera_summary, encoding="utf-8")
            parity = raw / f"{prefix}-parity.json"
            comparison = subprocess.run(
                [sys.executable, "-B", str(ROOT / "validation/providers/compare_gcdrnet_parity.py"),
                 "--android", str(android_dir), "--desktop", str(options.desktop_reference), "--output", str(parity)],
                check=False, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
            )
            need(comparison.returncode == 0, f"Parity comparison failed: {comparison.stderr}")
            self.path("parity-summary.txt").write_text(comparison.stdout, encoding="utf-8")
            summary = host_json(parity)
            worst = max(
                (item["output"]["max_abs"], item["output"]["mean_abs"], item["fixture"])
                for item in summary["fixtures"]
            )
            need(worst[0] <= 8, f"Android/desktop RGB differs by {worst[0]} levels on {worst[2]}")
            # Remove only this run's qualification packages. The retained guest's
            # pre-existing app/test packages and their data were never replaced.
            cleanup = {}
            for role, package in (("test", TEST), ("app", APP)):
                cleanup[role] = self.adb("uninstall", package, timeout=60, allowed=(0, 1)).strip()
            result = {
                "fixture": fixture,
                "sourceCommit": source_commit,
                "guest": options.guest,
                "index": self.index,
                "serial": self.serial,
                "api": api,
                "abis": abis,
                "app": app,
                "test": test,
                "installed": installed,
                "cleanup": cleanup,
                "nat": self.nat,
                "models": {
                    "gc": {"bytes": GC_BYTES, "sha256": GC_SHA256},
                    "dr": {"bytes": DR_BYTES, "sha256": DR_SHA256},
                    "uvdoc": {"path": str(uvdoc), "bytes": UVDOC_BYTES, "sha256": UVDOC_SHA256},
                },
                "instrumentation": "OK (1 test) + OK (11 tests)",
                "twelveMegapixel": str(twelve_dir),
                "twelveMegapixelJourney": (twelve_dir / "journey.tsv").read_text(encoding="utf-8"),
                "twelveMegapixelQuality": quality_summary,
                "twelveMegapixelQualityFile": str(quality_path),
                "twelveMegapixelZip": twelve_zip_summary,
                "twelveMegapixelZipFile": str(twelve_zip_dir / "zip-classical.tsv"),
                "cameraSourceBoundary": camera_summary,
                "cameraSourceBoundaryFile": str(camera_dir / "camera.tsv"),
                "parityWorstRgbMaxAbs": worst[0],
                "parityWorstRgbMeanAbs": worst[1],
                "parityFixture": worst[2],
                "androidOutput": str(android_dir),
                "appearanceOutput": str(appearance_dir),
                "appearanceRuns": 16,
                "appearanceWorstMillis": worst_millis,
                "appearanceWorstPssBytes": worst_pss,
                "appearanceWorstChargeBytes": worst_charge,
                "appearanceReserveBytes": next(iter(reserves)),
                "appearanceWorstPssDeltaBytes": worst_pss_delta,
                "appearanceWorstNativeHeapDeltaBytes": worst_native_delta,
                "appearanceMemoryOutput": str(memory_result),
                "gcParityRuns": gc_summary["runs"],
                "gcParityExactRuns": gc_summary["exactRuns"],
                "gcParityWorstMaxAbs": gc_summary["worstMaxAbs"],
                "gcParityWorstMeanAbs": gc_summary["worstMeanAbs"],
                "gcParityWorstFixture": gc_summary["worstFixture"],
                "gcParity": str(gc_parity),
                "persistenceEvidence": persistence_evidence,
                "persistenceEvidenceFile": str(persistence_local),
                "parity": str(parity),
            }
            self.path("result.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
            print(json.dumps({"installed": {role: value["installed"] for role, value in installed.items()},
                              "parityWorstRgbMaxAbs": worst[0], "serial": self.serial}), flush=True)

    run = Run(prefix, {}, 0)
    run.index = options.index
    try:
        run.claim()
        run.record_nat()
        run.install_and_test()
    finally:
        if run.claimed:
            run.shutdown()


if __name__ == "__main__":
    main()
