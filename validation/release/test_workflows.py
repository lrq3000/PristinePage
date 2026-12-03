import json
import re
import shutil
import subprocess
import unittest
import xml.etree.ElementTree as ET

from test_build_source_release import REPO


def workflow(name):
    path = REPO / f".github/workflows/{name}.yml"
    if shutil.which("ruby"):
        # Psych ships with Ruby on the hosted Ubuntu image; no package installation is necessary.
        return json.loads(subprocess.check_output(
            ["ruby", "-rjson", "-ryaml", "-e", "puts JSON.generate(YAML.safe_load_file(ARGV.fetch(0)))", path],
            text=True,
        ))
    import yaml  # Use an already installed parser on hosts without Ruby.
    return yaml.safe_load(path.read_text(encoding="utf-8"))


class Workflows(unittest.TestCase):
    def test_sdkmanager_install_steps_use_a_checked_path_under_android_home(self):
        expected = {("ci", "host-jvm"), ("ci", "android"), ("ci", "native-ocr"), ("release", "apk")}
        observed = set()
        for workflow_name in ("ci", "release"):
            for job_name, job in workflow(workflow_name)["jobs"].items():
                for step in job["steps"]:
                    script = step.get("run", "")
                    with self.subTest(workflow=workflow_name, job=job_name, check="no bare sdkmanager"):
                        self.assertNotRegex(script, r'(?im)^\s*(?:&\s*)?["\']?sdkmanager(?:\.bat)?(?=["\'\s]|$)')
                    package_commands = [line.strip() for line in script.splitlines()
                                        if re.search(r"'(?:platforms|build-tools|ndk|cmake);[^']+'", line)]
                    if not package_commands:
                        continue
                    observed.add((workflow_name, job_name))
                    with self.subTest(workflow=workflow_name, job=job_name):
                        if job["runs-on"] == "windows-latest":
                            self.assertIn(r'$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat', script)
                            self.assertIn("Test-Path -LiteralPath $sdk_manager -PathType Leaf", script)
                            command_prefix = '& $sdk_manager --sdk_root="$env:ANDROID_HOME" --install '
                        else:
                            self.assertIn('$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager', script)
                            self.assertIn('[ ! -x "$sdk_manager" ]', script)
                            command_prefix = '"$sdk_manager" --sdk_root="$ANDROID_HOME" --install '
                        for command in package_commands:
                            self.assertTrue(command.startswith(command_prefix), command)
        self.assertEqual(observed, expected)

    def test_android_jobs_use_the_published_api_37_sdk_package(self):
        ci = workflow("ci")["jobs"]
        release = workflow("release")["jobs"]
        for job in (ci["host-jvm"], ci["android"], release["apk"]):
            setup = " ".join(step.get("run", "") for step in job["steps"] if "sdkmanager" in step.get("run", ""))
            self.assertIn("'platforms;android-37.0'", setup)
            self.assertIn("'build-tools;36.0.0'", setup)

    def test_strict_verification_admits_linux_and_windows_aapt2_for_the_existing_agp(self):
        metadata = ET.parse(REPO / "gradle/verification-metadata.xml")
        query = ".//{*}component[@group='com.android.tools.build'][@name='aapt2'][@version='9.1.1-14792394']"
        component = metadata.find(query)
        first_party = "e7ae17af6e4093c771243e82d66462353de87befaac206bfb43e557ac1c34440"
        pins = {artifact.attrib["name"]: artifact.find("{*}sha256").attrib["value"] for artifact in component}
        self.assertEqual(pins.get("aapt2-9.1.1-14792394-linux.jar"), first_party)
        self.assertIn("aapt2-9.1.1-14792394-windows.jar", pins)

    def test_ci_is_read_only_scoped_and_cross_host(self):
        ci = workflow("ci")
        self.assertEqual(set(ci["on"]), {"pull_request", "workflow_dispatch"})
        self.assertEqual(set(ci["on"]["pull_request"]["types"]), {"opened", "synchronize", "reopened", "ready_for_review"})
        inputs = ci["on"]["workflow_dispatch"]["inputs"]
        self.assertTrue(inputs["pr"]["required"])
        self.assertFalse(inputs["ref"]["required"])
        self.assertTrue(ci["concurrency"]["cancel-in-progress"])
        self.assertEqual(ci["permissions"], {"contents": "read"})
        jobs = ci["jobs"]
        for job in ("host-jvm", "android", "source-release-tooling"):
            self.assertEqual(jobs[job]["runs-on"], "ubuntu-latest")
            self.assertIn("resolve", jobs[job]["needs"])
        self.assertEqual(jobs["native-ocr"]["runs-on"], "windows-latest")
        self.assertIn("resolve", jobs["native-ocr"]["needs"])
        self.assertIn("build_ocr_diagnostic_runtime.py", json.dumps(jobs["native-ocr"]))
        self.assertNotIn("assembleDebug", json.dumps(jobs["native-ocr"]))
        self.assertIn(":app:assembleDebugAndroidTest", json.dumps(jobs["android"]))
        self.assertIn(":app:lintDebug", json.dumps(jobs["android"]))
        self.assertNotIn("bundle", json.dumps(jobs["source-release-tooling"]).lower())
        self.assertNotRegex(json.dumps(ci), r"\bsecrets\.|GH_TOKEN|pull_request_target")
        for job in jobs.values():
            self.assertNotIn("permissions", job)
            for step in job.get("steps", []):
                if step.get("uses", "").startswith("actions/upload-artifact@"):
                    self.assertEqual(step["with"]["retention-days"], 7)

    def test_release_builds_before_source_and_publishes_source_before_binary(self):
        release = workflow("release")
        self.assertEqual(set(release["on"]), {"push", "release", "workflow_dispatch"})
        self.assertEqual(release["on"]["push"]["tags"], ["v*"])
        self.assertEqual(set(release["on"]["release"]["types"]), {"created", "published"})
        self.assertTrue(release["on"]["workflow_dispatch"]["inputs"]["tag"]["required"])
        self.assertEqual(release["permissions"], {"contents": "read"})
        self.assertFalse(release["concurrency"]["cancel-in-progress"])
        jobs = release["jobs"]
        self.assertEqual(jobs["apk"]["needs"], ["resolve"])
        self.assertEqual(set(jobs["source"]["needs"]), {"resolve", "apk"})
        self.assertEqual(set(jobs["publish-source"]["needs"]), {"resolve", "apk", "source"})
        self.assertEqual(set(jobs["publish-binary"]["needs"]), {"resolve", "apk", "source", "publish-source"})
        for name, job in jobs.items():
            self.assertEqual(job["runs-on"], "ubuntu-latest")
            if name.startswith("publish-"):
                self.assertEqual(job["permissions"], {"contents": "write"})
                self.assertEqual(job["environment"], "release")
            else:
                self.assertNotIn("permissions", job)
        self.assertNotIn("--clobber", json.dumps(release))
        self.assertNotIn("build_ocr_diagnostic_runtime.py", json.dumps(release))
        self.assertNotIn("pull_request_target", json.dumps(release))

    def test_action_refs_are_full_shas_and_checkout_never_persists_credentials(self):
        for workflow_name in ("ci", "release"):
            for job in workflow(workflow_name)["jobs"].values():
                for step in job.get("steps", []):
                    if "uses" in step:
                        self.assertRegex(step["uses"], re.compile(r"^[^@]+@[0-9a-f]{40}$"))
                    if step.get("uses", "").startswith("actions/checkout@"):
                        self.assertIs(step["with"]["persist-credentials"], False)
                    self.assertNotRegex(step.get("uses", ""), r"/cache@")
