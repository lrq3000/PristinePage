# UVDoc large-heap qualification on retained LDPlayer index 8

**6 December 2026 — both synthetic pages passed preview, persistence and Android JPEG export.** The signed pair was built from `7c77d70e5b49487cc86fcdab588fd4966a5e5db1`; only the [coordinator entry](../../docs/specs/OPERATIONAL_PLAN.md#t08-uvdoc-device-02---uvdoc-large-heap-qualification) and [independent review record](uvdoc-curved-correction-review-128ae488.md) differ from the accepted source `128ae48857b6c78a72c94123a46a279c23bd8cec`. Index 8 was launched once and released stopped. This is a fixed-image device result, not a physical-device or release qualification.

## What ran

| Retained package | Bytes | SHA-256, identical before install and in installed `base.apk` |
|---|---:|---|
| `app.pristinepage.debug` (0.11.0-debug, code 29) | 255,806,577 | `0ae7d0a0a2b0a150bf7b2e9b7053c4448e3b0fd625a260190403424c5ea0cb8d` |
| `app.pristinepage.debug.test` | 6,329,537 | `8eb5b28ea8c3fd44be47ab4f640c45f0ca77bdd952039fa2acd8a8ba7eafdff8` |

`apksigner verify --print-certs` verified both against the existing S-01/I-01 certificate SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. The app manifest in the APK declares `largeHeap=true`. No new key, release signing or dependency acquisition. Build invocation from the assigned worktree (the local wrapper supplies the offline options shown on the second line):

```powershell
& ./.local-evidence/run-host.ps1 --no-daemon -I .local-evidence/uvdoc-device/build.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
# Underlying cached Gradle 9.3.1 invocation:
gradle.bat --offline --dependency-verification=strict --max-workers=2 --console=plain '-Pandroid.builder.sdkDownload=false' --no-daemon -I .local-evidence/uvdoc-device/build.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
```

The init script points `localDevelopment.storeFile` at the existing development keystore through `UVDOC_S01_KEY`. Build succeeded in 4m 27s (13 executed, 99 up-to-date). The retained 0.10.2 debug app rehashed unchanged: `3d3d1010ce52c280022a3b64a2f2a2e039243ff5b675a2641a6850243d785c14`.

The shared allocator verified the released guest, original process exits, API-image configuration, free RAM (37,786,796 KiB) and free disk (32,398,520,320 bytes). `ldconsole launch --index 8` was dispatched once at 12:59:56 UTC. At 13:00:20 UTC the live `LdNatNetwork8` listing contained `tcp_5555_8:tcp:[]:5571:[172.16.1.5]:5555` and helper PID 56424 matched the network and executable. Only then did index-scoped `get-serialno` return `emulator-5570`. The transport was `device`, `sys.boot_completed=1`, and the Android package manager answered. API 28 reported `x86_64,x86,arm64-v8a,armeabi-v7a,armeabi`.

Before replacement, both installed hashes matched the [previous signed pair](uvdoc-device-qualification.md). Commands below use the retained pair filenames; actual installs passed their absolute worktree paths. `pm path`, `stat` and `sha256sum` then verified both newly installed packages. `run-as app.pristinepage.debug` verified the retained private model: **31,684,150 bytes**, SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`. No model was staged or imported.

```text
adb -s emulator-5570 install -r --no-streaming app.pristinepage.debug.apk
adb -s emulator-5570 install -r -t --no-streaming app.pristinepage.debug.test.apk
adb -s emulator-5570 shell am instrument -w -r -e class app.pristinepage.UvDocNamedExportJourneyTest -e uvdocFixture true app.pristinepage.debug.test/androidx.test.runner.AndroidJUnitRunner
```

## Editor and codec results

In the debug app process, direct calls returned `ActivityManager.getMemoryClass() = 192` and `getLargeMemoryClass() = 384` MiB. A read of the live shared `ImageAllocationBudget` returned **201,326,592 bytes** of total capacity. Free values below are actual ledger observations at the UI actions, not `Runtime.freeMemory()`, RSS or hypothetical idle capacity.

| Observation | 1800 × 1280 curved page | 240 × 171 control |
|---|---:|---:|
| Free bytes before choosing the correction / reopening the saved control | 190,820,352 | 201,116,928 |
| Free bytes with the control preview displayed | — | 200,685,536 |
| Visible estimated required / available / total (MiB) | 126 / 181 / 192 | 93 / 191 / 192 |
| Free bytes immediately before **Create export** | 201,116,928 | 201,116,928 |
| Sampled native `OrtSession.run` wall time | 2.444 s | 2.475 s |
| RSS before → after preview (KiB) | 218,512 → 259,188 | 214,548 → 230,920 |
| Process lifetime peak RSS before → after (KiB) | 295,324 → 326,660 | 326,660 → 326,660 |

The debugger read the app ledger in PID 4180. For the full-page export, a second debugger observer intended to catch the internal `jpegPeakBytes` call timed out; the pre-tap reading above was recorded, the tap occurred once, and the export completed. There is no separate byte measurement inside the encoder. Native timing comes from matched entry/exit of the native overload in `am profile start --sampling 1000` ART traces, excluding Java wrappers and model construction. These are single emulator samples; the 326,660 KiB high-water mark includes the whole process.

On the large page, the first UVDoc preview visibly straightened the synthetic rows. Discard restored the previous selection; the database still showed revision 1. Choosing UVDoc again and tapping **Apply** saved revision 2. Reopening showed the corrected image, selected provider and numeric budget. The 215 × 153 displayed page area matched the pre-save corrected preview to within one 8-bit channel level. The small control reopened its existing revision 2 and rendered the selected correction again.

[Before applying UVDoc](uvdoc-device-02/full-before.png) · [Reopened full-page preview](uvdoc-device-02/full-reopened.png) · [Control preview](uvdoc-device-02/control-preview.png) · [Oversized-page refusal](uvdoc-device-02/oversize-wizard-limit.png)

For each page, **Export album → JPEG image → Standard → Create export** reached the ready dialog. Standard was selected explicitly: the large-page dialog initially showed 1024 × 728, then 1800 × 1280. Each `READY` Room artifact recorded `NAMED_ALBUM_READBACK_V1`: Android `Bitmap.compress` wrote the JPEG and `ImageDecoder` verified the output extent, encoded sampling and pixel-fidelity guard before publication. The actual private artifact bytes were then streamed to the host with `adb -s emulator-5570 exec-out run-as app.pristinepage.debug cat <verified-artifact>` and fully decoded by Pillow. No host encoder was used.

| Host-decoded Android JPEG | JPEG bytes and SHA-256 | Private original PNG after export: bytes and SHA-256 |
|---|---|---|
| [1800 × 1280](uvdoc-device-02/full.jpg) | 281,949 · `adbcea31a945586f29a91ca74a0bc7336b31f8363d1285ccc896195a72cc9626` | 325,177 · `9376a9ac93aa9c0d20c68e3ca46635858d76c799f8bdca9ce0e791a6042c1090` |
| [240 × 171](uvdoc-device-02/control.jpg) | 13,557 · `b96ed7e47af28828233c6a68cf259814a9ad0f1b95179b9376080217550ae9e9` | 42,589 · `aa5ccb2f98b867609dcf7cf2bc0e8d2e84d3bdf4fb1d89c7952cfa8f447eed82` |

Both frozen revision-2 recipes and provider manifests identified `paddle_uvdoc_image_source_v1`, variant `bgr_chw_crop_fit712_rgb8_output_v2`, profile `b336c1eaa471a4ae1d49cac90d97870f630e61e1eece037e18852767bd23ff96`, the verified asset, `onnxruntime-android-1.32.0-cpu` and `fp32`. Original-file hashes and lengths matched the synthetic PNG inputs. As a visual cross-check, the full JPEG resized bilinearly to the 215 × 153 on-screen page region differed from the reopened corrected preview by mean absolute RGB channel deltas of 7.24 / 7.19 / 6.89; against the uncorrected preview the deltas were 72.75 / 68.18 / 58.85. This is a synthetic geometry witness, not a text-legibility benchmark.

**Named export:** the exact instrumentation command above ran one test, passed (`OK (1 test)`, status code 0, instrumentation code −1). Its isolated real Room catalog checked resource refusal before a ticket or durable writes; successful Android JPEG creation; cancellation after freeze; owner-specific source and asset pin release; repeat retirement returning false; survival of the ready ticket; Android `BitmapFactory` readback; and unchanged original bytes.

**Oversized negative control:** a 4160 × 3320 synthetic PNG imported, but the scan wizard refused its preview with “The selection exceeds the page or memory allowance. Select fewer or smaller photos.” It remained at revision 1 with **zero export pages/snapshots or artifacts for that page**; the two existing successful snapshots and artifacts were unchanged in count. The wizard did not reach a UVDoc-specific numeric refusal or a named export for this page. The separate instrumentation refusal above exercised the zero-write named export path under constrained headroom.

## Review dispositions and shutdown

For the [128ae488 review](uvdoc-curved-correction-review-128ae488.md), **C** (Android codec), **D** (instrumented Room journey) and **E** (memory-class, ledger and action-time observations) are closed for this signed pair and these fixtures. **A** remains a product limitation: the image cap does not bound process-wide or native allocations. **B** remains the conservative JPEG bound, which can refuse a file smaller than its upper estimate. **F** remains attributed host-run evidence. Physical-device memory and timing, representative-page fidelity, process-death behavior and release acceptance remain unverified.

Guest-side trace files and the oversized PNG staging directory were removed. The two original synthetic pages, private model, guest disks and matched APK pair were retained. `ldconsole quit --index 8` and `VBoxManage natnetwork stop --netname LdNatNetwork8` returned 0. Player PID 30444, VM PID 75440 and network helper PID 56424 all exited with code 0; no matching helper remained. The index was stopped, its owner null, the allocation slot released and the reservation **0 KiB**. Retained `data.vmdk` and `sdcard.vmdk` were 3,108,896,768 and 115,933,184 bytes respectively.

Build-growth preflight: 20,479,918,080 bytes free, above the 16 GiB check. The same scoped outputs went from 1,731,322,469 to 1,998,542,854 logical bytes (+267,220,385), including the newly retained pair (262,136,114 bytes). Final free space was 30,764,621,824 bytes; the change in shared-volume free space is not attributable solely to this batch. The run-owned Gradle temp root was removed, no incomplete APK stages or retention violations remained, and both pairs were pinned. Raw UI dumps, traces, command transcripts, APK readbacks and the two decoded JPEG inputs are retained locally under `.local-evidence/device-02/`. No source/version changes, production signing, push or merge were part of the run.
