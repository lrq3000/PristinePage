from hashlib import sha256
from io import BytesIO, StringIO
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import warnings
from zipfile import ZipFile

import prepare_ocr_local_app as preparer
from prepare_ocr_local_app import MAXIMUM_APK_GROWTH, prepare_from_publisher, require_exact_tree, verify_expansion_size, verify_ocr_members, verify_standard_manifest


class OcrLocalAppIsolationTest(unittest.TestCase):
    def test_settings_language_codes_match_the_authenticated_publisher_catalog(self):
        source = Path(__file__).resolve().parents[2] / "app/src/main/kotlin/app/pristinepage/design/AtelierPreferences.kt"
        entries = re.findall(r'(?m)^    [A-Z][A-Z_]+\("([a-z_]+)", ', source.read_text(encoding="utf-8"))
        self.assertEqual(124, len(entries))
        self.assertEqual("f24f038021ba6658e3f9a794f1770f70ff1912b785cf3b32385fd2d7ae48e2db",
                         sha256("\n".join(sorted(entries)).encode()).hexdigest())

    def test_apk_growth_must_be_strictly_below_the_operator_limit(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            baseline, expanded = root / "base.apk", root / "new.apk"
            baseline.touch()
            with expanded.open("wb") as fake_sparse:
                fake_sparse.truncate(MAXIMUM_APK_GROWTH - 1)
                self.assertEqual(MAXIMUM_APK_GROWTH - 1, verify_expansion_size(baseline, expanded))
                fake_sparse.truncate(MAXIMUM_APK_GROWTH)
                with self.assertRaises(ValueError):
                    verify_expansion_size(baseline, expanded)

    def test_bootstrap_from_verified_input_files_without_a_probe_receipt(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            inputs = root / "publisher-inputs"
            inputs.mkdir()
            stage = root / "ocr-app-standard"
            aar = inputs / "tesseract4android.aar"
            with ZipFile(aar, "w") as wrapper:
                wrapper.writestr("classes.jar", b"jar")
            notice = inputs / "clang-notice"
            notice.write_bytes(b"clang")
            license_file = inputs / "wrapper-license.txt"
            license_file.write_bytes(b"license")
            pack = inputs / "eng.traineddata"
            pack.write_bytes(b"bad!")

            def pin(data):
                return len(data), sha256(data).hexdigest()

            with patch("prepare_ocr_local_app.RAW", root), \
                    patch("prepare_ocr_local_app.AAR", (aar.name, *pin(aar.read_bytes()))), \
                    patch("prepare_ocr_local_app.CLANG_NOTICE", pin(b"clang")), \
                    patch("prepare_ocr_local_app.NOTICES", {license_file.name: (*pin(b"license"), "tesseract4android.txt")}), \
                    patch("prepare_ocr_local_app.pack_pins", return_value={"eng": pin(b"pack")}):
                with self.assertRaises(ValueError):
                    prepare_from_publisher(stage, inputs, notice)
                self.assertFalse(stage.exists())
                pack.write_bytes(b"pack")
                prepare_from_publisher(stage, inputs, notice)
                self.assertEqual(b"pack", (stage / "assets/ocr-local/tessdata/eng.traineddata").read_bytes())
                self.assertEqual(b"jar", (stage / "classes.jar").read_bytes())
                self.assertEqual(b"license", (stage / "assets/ocr-local/notices/tesseract4android.txt").read_bytes())
                self.assertNotIn("ocr-probe", {p.name for p in stage.rglob("*")})

    def test_accepts_sdk_xmltree_application_attribute_not_a_nested_component(self):
        manifest = """N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    E: application (line=14)
      A: http://schemas.android.com/apk/res/android:name(0x01010003)="app.pristinepage.PristinePageApplication" (Raw: "app.pristinepage.PristinePageApplication")
      E: provider (line=20)
        E: meta-data (line=21)
          A: http://schemas.android.com/apk/res/android:name(0x01010003)="androidx.work.WorkManagerInitializer"
"""
        package = "package: name='app.pristinepage.debug' versionCode='8' versionName='0.5.0-debug'"
        verify_standard_manifest(package, manifest)
        nested_only = manifest.replace("    E: application (line=14)", "    E: application (line=14)\n      E: activity (line=15)").replace(
            "      A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"app.pristinepage", "        A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"app.pristinepage",
        )
        with self.assertRaises(ValueError):
            verify_standard_manifest(package, nested_only)

    def test_accepts_the_standard_application_and_rejects_old_opt_in_or_network(self):
        standard = '''E: application (line=14)
  A: android:name(0x01010003)="app.pristinepage.PristinePageApplication" (Raw: "app.pristinepage.PristinePageApplication")
  E: provider (line=20)
    A: android:name(0x01010003)="androidx.startup.InitializationProvider"
    E: meta-data (line=21)
      A: android:name(0x01010003)="androidx.work.WorkManagerInitializer"
'''
        self.assertIsNone(verify_standard_manifest("package: name='app.pristinepage.debug' versionName='0.5.0-debug'", standard))
        self.assertIsNone(verify_standard_manifest("package: name='app.pristinepage' versionName='0.5.0'", standard))
        for metadata, manifest in (
            ("package: name='app.pristinepage.debug' versionName='0.5.0-debug-ocr-local'", standard),
            ("package: name='app.pristinepage.debug' versionName='0.5.0-debug'", standard.replace("PristinePageApplication", "LocalOcrApplication")),
            ("package: name='app.pristinepage.debug' versionName='0.5.0-debug'", standard + 'A: android:name="android.permission.INTERNET"'),
        ):
            with self.subTest(metadata=metadata, manifest=manifest), self.assertRaises(ValueError):
                verify_standard_manifest(metadata, manifest)

    def test_stage_refuses_extra_files_and_equal_length_tampering(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp)
            (path / "selected").write_bytes(b"pin")
            expected = {"selected": (3, sha256(b"pin").hexdigest())}
            require_exact_tree(path, expected)
            (path / "extra").write_bytes(b"not part of the candidate")
            with self.assertRaises(ValueError):
                require_exact_tree(path, expected)
        with TemporaryDirectory() as tmp:
            path = Path(tmp)
            (path / "selected").write_bytes(b"pun")
            with self.assertRaises(ValueError):
                require_exact_tree(path, expected)

    def test_apk_requires_exact_pack_assets_and_native_libraries_and_no_probe(self):
        pack = "assets/ocr-local/tessdata/eng.traineddata"
        native = "lib/arm64-v8a/libtesseract.so"
        good = {pack: b"pack", native: b"arm64"}
        expected = {name: (len(data), sha256(data).hexdigest()) for name, data in good.items()}
        for files, accepted in (
            (good | {"classes.dex": b"rest of app"}, True),
            ({pack: good[pack]}, False),
            (good | {pack: b"hack"}, False),
            (good | {"lib/x86/libtesseract.so": b"unsupported"}, False),
            (good | {"lib/arm64-v8a/libunexpected.so": b"unreviewed"}, False),
            (good | {"assets/elsewhere/eng.traineddata": b"second pack"}, False),
            (good | {"assets/ocr-probe/controls/eng.png": b"probe"}, False),
        ):
            raw = BytesIO()
            with ZipFile(raw, "w") as writer:
                for name, data in files.items():
                    writer.writestr(name, data)
            with self.subTest(files=list(files)), ZipFile(raw) as apk:
                if accepted:
                    verify_ocr_members(apk, expected)
                else:
                    with self.assertRaises(ValueError):
                        verify_ocr_members(apk, expected)


class StandardDebugApkTest(unittest.TestCase):
    profile = ("--apk-profile", "standard-debug-r28c")
    runtime = {
        "lib/arm64-v8a/libonnxruntime.so": b"runtime",
        "lib/arm64-v8a/libonnxruntime4j_jni.so": b"bridge",
    }

    def setUp(self):
        scratch = TemporaryDirectory(prefix="ocr-debug-apk-")
        self.root = Path(scratch.name).resolve()

        def cleanup():
            scratch.cleanup()
            self.assertFalse(self.root.exists())

        self.addCleanup(cleanup)
        self.stage = self.root / "ocr-app-standard-r28c"
        self.stage.mkdir()
        self.app = self.root / "app.apk"
        self.pack = "assets/ocr-local/tessdata/eng.traineddata"
        notice = "assets/ocr-local/notices/ndk-r28c-NOTICE.toolchain.txt"
        stage_assets = {self.pack: b"pack", notice: b"notice",
                        "assets/ocr-local/notices/clang-r522817c-NOTICE.txt": b"clang"}
        self.native = {"lib/arm64-v8a/libtesseract.so": b"ocr"}
        self.base = {"lib/arm64-v8a/libbase.so": b"base"}
        self.ocr_only = stage_assets | self.native | self.base
        self.combined = self.ocr_only | self.runtime
        with ZipFile(self.stage / "tesseract4android.aar", "w") as aar:
            aar.writestr("classes.jar", b"jar")
            aar.writestr("jni/arm64-v8a/libtesseract.so", b"ocr")
        pins = {"eng": preparer.identity(b"pack")}
        for name, data in (stage_assets | {
                "classes.jar": b"jar",
                "catalog/LocalOcrCatalog.kt": preparer.catalog_bytes(pins),
                "pins.tsv": b"receipt"}).items():
            path = self.stage / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        rebuilt = {"tesseract4android.aar": preparer.identity((self.stage / "tesseract4android.aar").read_bytes()),
                   notice: preparer.identity(b"notice")}
        for name, value in {
            "RAW": self.root,
            "NOTICES": {},
            "NATIVE": ("libtesseract.so",),
            "CLANG_NOTICE": preparer.identity(b"clang"),
            "FULL_PINS": preparer.identity(b"receipt"),
            "BASE_DEBUG_NATIVE": self.pins(self.base),
        }.items():
            self.enterContext(patch.object(preparer, name, value))
        self.enterContext(patch.object(preparer, "rebuilt_pins", return_value=rebuilt))
        self.enterContext(patch.object(preparer, "expanded_pins", return_value=pins))
        self.enterContext(patch.object(preparer, "STANDARD_DEBUG_R28C_NATIVE", self.pins(self.runtime), create=True))

    @staticmethod
    def pins(contents):
        return {name: (len(data), sha256(data).hexdigest()) for name, data in contents.items()}

    def write_apk(self, files, duplicate=None):
        with ZipFile(self.app, "w") as writer:
            for name, data in files.items():
                writer.writestr(name, data)
            if duplicate:
                with warnings.catch_warnings():
                    warnings.filterwarnings("ignore", message="Duplicate name:", category=UserWarning)
                    writer.writestr(duplicate, files[duplicate])

    def run_cli(self, *args, stage=None):
        with patch.object(sys, "argv", ["prepare_ocr_local_app.py", str(stage or self.stage), *map(str, args)]), \
                patch("sys.stdout", new_callable=StringIO):
            try:
                preparer.main()
            except SystemExit as exc:
                self.fail(f"Inventory CLI exited during argument parsing: {exc.code}")

    def test_explicit_debug_profile_verifies_the_combined_inventory(self):
        self.write_apk(self.combined | {"classes.dex": b"app code"})
        self.run_cli("--apk", self.app, *self.profile)

    def test_debug_profile_requires_exact_members_and_unique_zip_names(self):
        library = "lib/arm64-v8a/libonnxruntime.so"
        for files, duplicate, error in (
            ({name: data for name, data in self.combined.items() if name != library}, None, "packaged OCR payload"),
            (self.combined | {"lib/arm64-v8a/libextra.so": b"extra"}, None, "packaged OCR payload"),
            (self.combined | {library: b"too long"}, None, "packaged OCR extent"),
            (self.combined | {library: b"altered"}, None, "SHA-256"),
            (self.combined | {"classes.dex": b"app code"}, "classes.dex", "Duplicate APK ZIP entries"),
            (self.combined | {"assets/elsewhere/extra.traineddata": b"pack"}, None, "packaged OCR payload"),
        ):
            with self.subTest(error=error, duplicate=duplicate):
                self.write_apk(files, duplicate)
                with self.assertRaisesRegex(ValueError, error):
                    self.run_cli("--apk", self.app, *self.profile)

    def test_historical_modes_still_reject_the_combined_inventory(self):
        for args, accepted in (
            (("--apk", self.app), self.ocr_only),
            (("--default-debug", self.app), self.base),
            (("--without-ocr", self.app), {}),
        ):
            with self.subTest(mode=args[0]):
                self.write_apk(accepted)
                self.run_cli(*args)
                self.write_apk(self.combined)
                with self.assertRaisesRegex(ValueError, "packaged OCR payload"):
                    self.run_cli(*args)

    def test_debug_profile_refuses_wrong_stage(self):
        self.write_apk(self.combined)
        with self.assertRaisesRegex(ValueError, "requires the exact r28c OCR stage"):
            self.run_cli("--apk", self.app, *self.profile, stage=self.root / "ocr-app-standard-full")

    def test_only_the_explicit_profile_can_read_the_canonical_stage(self):
        elsewhere = self.root / "other" / self.stage.name
        self.write_apk(self.combined)
        with patch.object(preparer, "RAW", self.root / "worker"), \
                patch.object(preparer, "canonical_raw", return_value=self.root):
            self.run_cli("--apk", self.app, *self.profile)
            with self.assertRaisesRegex(ValueError, "under ignored validation storage"):
                self.run_cli("--apk", self.app, *self.profile, stage=elsewhere)
            with self.assertRaisesRegex(ValueError, "under ignored validation storage"):
                self.run_cli("--apk", self.app)

    def test_debug_profile_still_authenticates_the_stage(self):
        self.write_apk(self.combined)
        (self.stage / self.pack).write_bytes(b"hack")
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            self.run_cli("--apk", self.app, *self.profile)
