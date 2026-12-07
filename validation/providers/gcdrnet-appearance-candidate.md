# GCDRNet appearance candidate: private acquisition and CPU qualification

Status: **candidate, not accepted provider**. This record qualifies one privately acquired appearance/illumination model pair for a bounded T-08 evaluation. It does not add a registry-selectable provider, does not change the default APK, does not establish release rights, and does not claim document-fidelity or device-quality acceptance. The exact authority is the [T08-GCDRNET-QUAL-01 entry](../../docs/specs/OPERATIONAL_PLAN.md#t08-gcdrnet-qual-01---private-gcdrnet-appearance-candidate-qualification).

## Candidate integration status, 7 December 2026

The operator requested debug candidate integration. The debug application now contains the protected GC-only panel, private runtime, recipe persistence, batch presets and named-JPEG GC pin provenance. This does not change the accepted-provider status, the release factory, registry activation, model distribution or any open fidelity/rights gate in this record.

## Coordinator disposition, 6 December 2026

The coordinator accepted the documented **ONNX Runtime 1.26.0 desktop / exact 1.32.0 Android** cross-version substitute for candidate qualification only. The approved target runtime is the Android 1.32.0 AAR, and that exact runtime produced the five device outputs; all five final RGB images are byte-identical to the desktop oracle and the worst raw difference is 2.3246e-6, at float-noise scale. Acquiring a desktop 1.32 package would expand the operator's bounded “no other dependency” exception without adding target-runtime evidence. This disposition does not accept the provider, does not waive the publisher-golden, representative-page fidelity, rights or upstream-weight-authority gaps, and does not authorize any new dependency. A future provider-acceptance gate must either run desktop ONNX Runtime 1.32 with the exact package and hash, or explicitly renew this waiver.

## 1. Exact package and asset identities

| Item | Observed value |
|---|---|
| NuGet package | `Sdcb.SimdGcdrNet.Models` `1.0.0`, official NuGet feed |
| Package bytes | 20,316,178 |
| Package SHA-512 (base64) | `WqjwFG/uA4bN0Gh3gQk27ZVm3oxMhvdUcViXsYH3FoX664AftVqFVSLBsoSU5qMA9huBkjXWcvrwrysxJzeUUA==` |
| Package SHA-256 (computed) | `a4402d22d9715535187b3b866bc404152fb164d5446499e24195ffac1e9665d3` |
| Publisher repository commit | `2b8fdfe238e4c9c1e87fa7cafe852ac26c0e0070` |
| Package signature | NuGet.org repository signature verified by `dotnet nuget verify --all`; signer `CN=NuGet.org Repository by Microsoft`, certificate SHA-256 `1F4B311D9ACC115C8DC8018B5A49E00FCE6DA8E2855F9F014CA6F34570BC482D` |
| Declared license | MIT expression in the nuspec; full MIT text in `THIRD-PARTY-NOTICES.txt` |
| Standalone `LICENSE` in package | **Absent**; the exact repository file was fetched from the pinned commit (1,153 bytes, SHA-256 `c1b2f8a420b840767ddcf33f5018eda11bb6978b4e19069ca2e9d64de6d5418a`) |
| Notices bytes / SHA-256 | 2,674 / `ceaac498e807acd72aa96da519991f6821542af25fd606a1ab75c71af02de706` |
| Embedded assembly | `lib/net10.0/Sdcb.SimdGcdrNet.Models.dll`, 21,980,672 bytes, SHA-256 `d669303a61a7e63043f23517ef17ad03062ca346e7a29a886ab6408cf3e917a9` |

The package does not contain loose `.onnx` files. It embeds the two graphs as managed manifest resources inside the .NET 10 assembly, matching the package description and the published graph sizes. They were extracted with a read-only metadata reader, without executing the assembly or installing .NET 10 packages.

| Graph | Bytes | SHA-256 | Git blob SHA-1 |
|---|---:|---|---|
| `gcdrnet_gcnet_sim.onnx` | 5,958,076 | `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3` | `82c2bbd4dc93f22de397344fa94d1e56b697ee49` |
| `gcdrnet_drnet_sim.onnx` | 16,015,066 | `98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94` | `91f1d580939b430d2050242ed7a617a7bfac4a2d` |

Both Git blob identities match the expected published values exactly. The package size, SHA-512 and both graph sizes also match the authorization. Model bytes remain under the private `.local-evidence/gcdrnet-1.0.0/` tree, outside Git and both APKs; `evidence-manifest.json` there records the asset and study digests it lists, but it is not a complete digest list of every private artifact.

## 2. Graph contract inspection

Both graphs were parsed without the `onnx` Python package, using the dependency-free reader in [inspect_gcdrnet_onnx.py](inspect_gcdrnet_onnx.py). The full node inventory is retained privately in `graph-inspection.json` (SHA-256 `7acae0cb29849dccfd8ea94dbea33ffe90bc4dad6cd2217e2cc1dad064b01d72`).

| Property | GC-Net | DR-Net |
|---|---|---|
| IR version | 10 | 10 |
| Opset imports | default domain 18 | default domain 18 |
| Producer | `pytorch` 2.14.1+cu126, ONNX simplifier metadata | same |
| Graph name | `main_graph` | `main_graph` |
| Input | `input`, FLOAT32 `[1,3,H,W]`, H/W symbolic | `input`, FLOAT32 `[1,6,H,W]`, H/W symbolic |
| Output | `output`, FLOAT32 `[1,3,32*(((H//8)-1)//4)+32,32*(((W//8)-1)//4)+32]` | same three-channel shape |
| Operator count | 460 | 460 |
| Non-default domains | none | none |
| Contrib/custom operators | none | none |
| Output head | one sigmoid | one sigmoid |

The complete operator inventory is identical: `Add` 31, `Concat` 60, `Conv` 15, `Div` 10, `Erf` 4, `Gemm` 8, `LayerNormalization` 10, `MaxPool` 3, `Mod` 40, `Mul` 12, `Pad` 16, `Relu` 9, `Reshape` 64, `Resize` 5, `Shape` 42, `Sigmoid` 1, `Slice` 88, `Split` 8, `Squeeze` 2, `Transpose` 32. All are standard ONNX opset-18 operators supported by the pinned ONNX Runtime 1.32 Android CPU package; the separate runtime-operator gate is still measured on the device rather than inferred from metadata.

The symbolic output expression is a rounding artifact for non-multiple-of-32 inputs: it returns the nearest multiple of 32 (down for remainders 0–7, up for 8–31). The adapter therefore always pads to a multiple of 32 and rejects a direct unpadded graph call; for every padded input used here the output extent equals the padded input exactly.

The exact publisher source at commit `2b8fdfe2` was read to confirm the composition rather than guessing from tensor names. It confirms: interleaved BGR24 input, float division by 255, top/left replicate padding (`ph=(-height)&31`, `pw=(-width)&31`), GC shading, `corrected = clamp(input / max(shadow,1e-6), 0,1)`, DR input `[original, corrected]` in six channels, absolute sigmoid DR output, crop back, and `(int)(value*255+0.5)` byte conversion. Alpha is copied from the source for four-byte formats.

## 3. Candidate profile identity and specification differences

The proposed identity is `gcdr_gcdr_sdcb_v1`, contract version 1, runtime `onnxruntime-android-1.32.0-cpu`, precision FP32. It is deliberately distinct from the specification's `gcdr_gcdr_product_v1`:

- The source-reference profile has no divisor epsilon; this publisher composition uses `max(shadow, 1e-6)`. The earlier mobile field profile uses `minDivisor=1/255` and `maxGain=3`, which is a different algorithm. Folding this candidate into either existing ID would silently change an accepted profile field.
- The upstream source truncates `(float*255).astype(uint8)`; this publisher uses round-to-nearest `(int)(v*255+0.5)`. The candidate uses the publisher rule, which is closer to the shared `roundByte` intent but remains an explicit source-versus-product difference.
- The publisher accepts BGR24/BGRA32/RGB24/RGBA32 and preserves alpha in four-byte formats. The shared product raster is opaque RGB8 with alpha composited at decode, so alpha preservation is not applicable to this opaque path; any future alpha-capable consumer must not silently drop it.
- There is no fixed 512 or 1024 working cap: inference runs at the padded native input size. Memory admission for a realistic page is therefore a separate gate, not established by the small synthetic fixtures.

The bridge returns the raw publisher output; it does not implement the shared strength/protection blend, and it does not claim provider-descriptor fields such as supported dimensions, mask support, thread requirements or a memory estimate. Those are acceptance-time integration obligations, not part of this candidate path. No `gcdr_gcdr_product_v1` registry entry, recipe variant or provider card is added by this record.

## 4. Desktop CPU composition

The project has no separately acquired desktop ONNX Runtime 1.32 bundle, and the acquisition exception forbids fetching another dependency. The desktop oracle therefore ran the already installed ONNX Runtime **1.26.0** CPU provider with one intra-op and one inter-op thread, arena and memory-pattern disabled. The Android witness uses the pinned 1.32.0 AAR; the cross-version difference is measured rather than claimed away.

The probe [probe_gcdrnet_cpu.py](probe_gcdrnet_cpu.py) composes the publisher contract on five deterministic integer-only synthetic pages: a soft vertical shadow, a hard vertical edge, a diagonal desk shadow, a localized spot shadow, and a flat control. Each page contains dark text bars, a faint low-contrast stroke, and saturated red/green/blue patches. The desktop report is `desktop-report.json` (SHA-256 `c8ed2465261efa14fe0bd7e475c27508d7d8e8538f3a43970d621964274a9663`).

| Fixture | Size | Pad top/left | Output range | Shadow lift | Highlight change | Repeat |
|---|---:|---:|---|---:|---:|---|
| soft-vertical | 97×131 | 29/31 | 0.0319–1.0000 | +179.6 | +42.5 | bit-identical |
| hard-edge | 160×96 | 0/0 | 0.0221–1.0000 | +38.6 | +37.6 | bit-identical |
| diagonal | 129×97 | 31/31 | 0.0252–0.9999 | +128.9 | +74.6 | bit-identical |
| spot | 111×151 | 9/17 | 0.0333–1.0000 | +83.5 | +79.4 | bit-identical |
| control | 128×128 | 0/0 | 0.0201–0.9999 | +34.3 | +33.2 | bit-identical |

All five pages produced finite GC shading and DR output, exact repeat equality for every intermediate tensor, and output extents equal to the requested page. Desktop composed time was 38–47 ms per page in this Python harness; that is a desktop reference, not an Android or handset latency claim.

### What the synthetic outputs show, and their limits

The model behaves as an absolute appearance/illumination restorer, not as a shadow-specific mask or a conservative gain. On the flat control it still lifted the page from a mean of about 220.7 to 255.0 and saturated 96.9% of output channels at 255. The absolute local contrast of the synthetic faint stroke collapsed from 15.00 to 0.00 on the control, from 51.77 to 2.09 on the diagonal page and from 58.00 to 0.37 on the soft-vertical page; it fell from 110.10 to 75.78 on the spot page and rose from 27.74 to 39.95 on the hard-edge page. These exact values are generated by [analyze_gcdrnet_quality.py](analyze_gcdrnet_quality.py) and retained as `desktop-local-contrast.json` (SHA-256 `a3bc5d7a452612ab1009cf2f054805675406151b483b5e84055ec44979148f71`). They are a fidelity warning, not a pass: the fixtures are synthetic, the stroke is lighter than the shadowed paper in some pages, and the model may classify it as illumination.

There is no hard-shadow-specific mask, no representative real page, no OCR/legibility measurement, no paper-color reference, and no fidelity acceptance in this evidence. The model's strong whitening and clipping mean it cannot be described as preserving faint marks merely because its output looks clean.

### Fidelity follow-up: GC-only field versus GC+DR

The bounded follow-up used the existing five desktop fixtures and their retained GC tensors. It evaluates the specified `gcdr_gc_mobile_v1` field composition: for these pages the 512-pixel working-long-edge cap is non-binding, so the working and full rasters are identical; the field uses `minDivisor=1/255`, `maxGain=3`, identity half-pixel lifting and `roundByte(input * gain)`. The candidate is blended with the original using the shared binary64 strength/protection formula at protection 0 and strengths 1.0, 0.75, 0.5 and 0.25. The GC+DR absolute output is the existing full-strength result. The exact table is generated by [analyze_gcdrnet_fidelity.py](analyze_gcdrnet_fidelity.py) and retained as `desktop-fidelity.json` (SHA-256 `0e36572d52c8db9ec83e7f5d7337d84dccb56ad2dc8907b408666ef7a97e750d`).

| Fixture | Source faint | GC+DR white / faint | GC 1.0 white / faint | GC 0.75 white / faint | GC 0.5 white / faint | GC 0.25 white / faint |
|---|---:|---:|---:|---:|---:|---:|
| soft-vertical | 58.00 | 96.6% / 0.37 | 62.0% / 12.89 | 0.0% / 24.05 | 0.0% / 35.54 | 0.0% / 46.55 |
| hard-edge | 27.74 | 84.2% / 39.95 | 62.5% / 34.68 | 0.0% / 32.83 | 0.0% / 31.11 | 0.0% / 29.51 |
| diagonal | 51.77 | 95.6% / 2.09 | 82.7% / 9.30 | 0.0% / 19.80 | 0.0% / 30.61 | 0.0% / 41.03 |
| spot | 110.10 | 71.4% / 75.78 | 44.5% / 94.79 | 0.0% / 98.51 | 0.0% / 102.52 | 0.0% / 106.15 |
| control | 15.00 | 96.9% / 0.00 | 69.4% / 12.17 | 0.0% / 13.04 | 0.0% / 13.44 | 0.0% / 14.24 |

No mode produced black clipping. The full-strength GC+DR output clips 71.4–96.9% of channels and collapses faint contrast to 0.00–2.09 on the control, diagonal and soft-vertical pages; it is not fidelity-safe. GC-only at strength 1.0 still clips 44.5–82.7% of channels, so it is not a full-strength substitute. GC-only at 0.75, 0.5 and 0.25 clips no channels and retains 38–96% of the source faint contrast on soft-vertical, diagonal and spot, 87–95% on the control, and slightly changes the hard-edge mark. It still lifts highlights (+16.6 to +38.8 levels at 0.5 and +25.0 to +58.0 at 0.75), so “no clipping” is not the same as faithful appearance.

**Viability conclusion:** no tested mode establishes document fidelity. GC+DR and GC-only at full strength are not viable as uncontrolled absolute appearance outputs. The GC-only field path at a moderate strength is the only bounded candidate worth further product work, and then only with strength/protection controls and representative real-page, white-paper, colored-content and text-legibility evaluation. This is a synthetic-page qualification, not provider integration or visual acceptance.

### Design follow-up

The eight-authored-page design study in [gcdrnet-illumination-design.md](gcdrnet-illumination-design.md) gives a **conditional go** for a protected GC-only field provider at strength 0.25–0.50 (default 0.50) and a **no-go** for full GC+DR, unprotected high-strength GC-only and the studied-but-unoffered 0.75 mode. The revised per-pixel protection (no blur, local-paper ink test, 8/8 chroma ramp) passes the proposed authored-page gates at 0.50: zero new content/white/black clipping, faint retention 0.774–1.306, text retention 0.883–1.023, color ΔE mean ≤0.41 and max ≤3.91, highlight lift ≤2.43, shadowed-paper lift 38.08–53.25, one-pixel text edge with 0.81-level excess beyond it, and no OCR regression. The color gate does not cover a documented minor row-banding artifact on the shadowed pastel; real-page visual review must check it. The 960×720 page exercises the 512×384 working raster. The earlier 0.50/0.75 mask produced a visible text-adjacent box and a boundary-only halo metric missed it; the revised profile and full radial/edge metrics are documented in the design record. The proposed numeric gates are a coordinator decision, not an accepted threshold. The frozen profile hash is `123ec9c3cd4cd725ec459d6d4455fd57135f50f5371d2f07123035dbf77ca9a5`; the rejected GC+DR bridge identity `gcdr_gcdr_sdcb_v1` is not reused for this GC-only variant. The provider descriptor, recipe/persistence impact, UI activation plan and bounded acceptance plan are in that design document; no provider, registry entry, UI or persistence is activated.

## 5. Android qualification path

The qualification path is debug-only and test-only. `GcdrNetQualificationCpu` is compiled into the `image-android` debug variant; it has no registry entry, recipe, UI action, default-APK wiring or release counterpart. It installs the two graphs through the existing private `ModelAssetStore` with exact byte counts and SHA-256 values, leases them for the CPU session lifetime, and runs the publisher composition. The release app is unchanged.

The app/test pair was built from the exact source in this worktree with the existing S-01/I-01 development key. The retained guest already carried an earlier `app.pristinepage.debug` package signed by a different key, so replacing it would have destroyed retained app data. The qualification build therefore used a separate, local-only application ID, `app.pristinepage.qualification.debug` (test package `app.pristinepage.qualification.test`), installed alongside the guest's existing package. It is not a product build, not the default APK and not a release artifact. The qualification packages were removed after the run; the existing package and its data were not replaced.

| Artifact | Bytes | SHA-256 |
|---|---:|---|
| `app.pristinepage.qualification.debug` app APK (versionCode 30, versionName 0.12.0-debug) | 254,927,927 | `bea1a0fe95427bf9023562a41f5b771d602b50fa2d47492be6f10bda9adecd59` |
| `app.pristinepage.qualification.test` test APK | 5,117,402 | `43a3130114662689a10926987d051505a1cf703431c034eba1fe19bbdcf120e4` |

Both verify against certificate SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. The merged app manifest declares no `INTERNET` or `ACCESS_NETWORK_STATE` permission and no `ai.onnxruntime.TelemetryInitializer`; the merged instrumentation manifest also has neither network permission. Neither APK contains an `.onnx` entry or a `gcdrnet` path. The runtime checks its exact version `1.32.0`, requires the CPU provider, and calls `setTelemetry(false)` before creating a session. The instrumentation witness asserts those merged-manifest and APK-content facts on the installed package before inference. The AAR itself still declares both network permissions and the telemetry initializer; the boundary is merge-level (`tools:node="remove"` in `image-android/src/debug/AndroidManifest.xml`) plus the explicit telemetry disable, not an intrinsic property of the AAR. The automated witness checks the target app's requested permissions/providers; the exact test APK was separately inspected and requests only `android.permission.REORDER_TASKS`, with no network permission. The test source assertion is narrower than that host check.

### Reproducible qualification build

The committed local init script [gcdrnet-qualification.init.gradle](gcdrnet-qualification.init.gradle) records the qualification package identity and signer override; it is not applied to an ordinary build. The historical APK was built with an equivalent retained local script whose package-ID lines are identical, and the artifacts are identified by their exact hashes rather than by a byte-for-byte rebuild claim. The committed script's package-ID effect was verified statically against the retained script and the existing APK metadata; the historical APKs were not rebuilt with it. With the existing S-01 keystore path in `GCDRNET_S01_KEY` and `GCDRNET_QUALIFICATION_ID=app.pristinepage.qualification`, the exact build command is:

```powershell
.\gradlew.bat --offline --no-daemon --console=plain --max-workers=2 --dependency-verification=strict '-Pandroid.builder.sdkDownload=false' -I validation/providers/gcdrnet-qualification.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
```

The script sets the app ID and `applicationId + ".test"` test ID and points the existing `localDevelopment` signer at the supplied keystore. The pinned offline toolchain and dependency cache are the project's existing ones. The recipe and package identity are reproducible; byte-for-byte APK rebuild is not claimed because Android packaging and signing can embed timestamps.

### Installed device witness

The single witness ran on the exclusively claimed, released guest `agent-pristinepage-t03-7f30440b7a49`, observed as index 1, serial `emulator-5556`, API 28, ABIs `x86_64,x86,arm64-v8a,armeabi-v7a,armeabi`. The `LdNatNetwork1` definition pre-existed; this run started its helper engine (PID 15,212) because the previous helper had exited, and did not create or remove a host NAT network. The allocator record now names this worktree and this run's shutdown evidence; the guest was stopped and its usage claim released. At the end of this run both original player and VM processes had exited and the guest record was stopped-released; the later process state is outside this evidence.

The exact app/test pair was used over its own qualification packages only: app SHA-256 `bea1a0fe95427bf9023562a41f5b771d602b50fa2d47492be6f10bda9adecd59`, test SHA-256 `43a3130114662689a10926987d051505a1cf703431c034eba1fe19bbdcf120e4`, both matching the installed `base.apk` bytes. The app was reinstalled in the successful run after the bridge fix. The test package had been installed by the immediately preceding failed instrumentation attempt from the same final APK bytes; the successful run rehashed the installed `base.apk` to that exact digest before running and did not install a substitute. The pre-existing `app.pristinepage.debug` and `app.pristinepage.debug.test` packages were not replaced or uninstalled. After the outputs were pulled, the qualification packages were removed (`Success` for both) so the guest was left with its prior app/test packages and data. Instrumentation reported `OK (1 test)`; no test failure or skip is counted as a pass.

The witness imported the two graphs through `ModelAssetStore` into the qualification app's private no-backup store, verified their exact lengths and SHA-256 values, and composed the five fixtures. The five synthetic inputs were byte-identical to the desktop fixtures (their SHA-256 values match the desktop report), and every final RGB output was **byte-identical** to the desktop oracle: maximum and mean absolute channel differences were 0 for all five pages.

| Fixture | Size | Pad top/left | Cold load | First total | Warm total | GC | DR | Output SHA-256 match |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| soft-vertical | 97×131 | 29/31 | 931 ms | 1,179 ms | 110 ms | 131 ms | 96 ms | exact |
| hard-edge | 160×96 | 0/0 | 931 ms | 83 ms | 90 ms | 29 ms | 53 ms | exact |
| diagonal | 129×97 | 31/31 | 931 ms | 107 ms | 106 ms | 34 ms | 69 ms | exact |
| spot | 111×151 | 9/17 | 931 ms | 115 ms | 110 ms | 30 ms | 84 ms | exact |
| control | 128×128 | 0/0 | 931 ms | 95 ms | 92 ms | 32 ms | 61 ms | exact |

The first row's "first total" includes the one-time session creation and the first composition; subsequent rows are warm runs. The 931 ms cold load is the session-creation time for both graphs. These are single-run emulator wall times, not handset latency or thermal evidence. The raw tensor comparison was also very close across the 1.26.0 desktop x86 and 1.32.0 Android arm64 runtimes: the worst absolute difference was 2.3246e-6 (spot/restored), the worst mean was 1.2224e-7, and no tensor value differed by more than 1e-5. The final byte path is exact because the publisher rounding absorbs those sub-1e-5 raw differences on these fixtures; a different fixture near a rounding boundary could still expose a one-level difference.

Process-wide memory, read from `/proc/self/status`, started at `VmHWM 213,148 KiB` (`VmRSS 211,476 KiB`) and reached a maximum `VmHWM 303,804 KiB` (`VmRSS 301,072 KiB`) after the five pages. The high-water increase is 90,656 KiB (88.5 MiB) for the entire app/test process, not an isolated native ORT allocation. The app baseline includes normal process startup; the inference-only native peak was not isolated. No memory rejection, link failure, nonfinite tensor, range violation or repeat difference occurred.

The test also passed the boundary assertions on the installed qualification package: no `INTERNET` or `ACCESS_NETWORK_STATE` permission, no `ai.onnxruntime.TelemetryInitializer`, no `.onnx`/`gcdrnet` entry in either APK, and a debuggable merged application. The test-only synthetic-provider authority now derives from `${applicationId}`; for the standard test package it resolves to the same `app.pristinepage.debug.test.documents` value, while the qualification package receives its own authority.

### Failed attempts and recovery

The first attempt on the claimed guest found its pre-existing app package signed by a different key; the install was refused before any package or data replacement, and the guest was stopped. A try on another released guest stopped before launch because its `LdNatNetwork` was absent; the allocator record was reconciled with `recovery-never-launched.json` (no runtime processes, guest stopped, reservation cleared). A qualification test build then collided with the retained test package's synthetic-document provider; the test manifest was changed to derive the authority from the application ID. Two harness defects were caught by the real inference: a UUID parser rejected the 32-hex fixture token, and the DR output-shape check incorrectly expected six channels instead of three. Both were corrected before the successful run. None of these is a model or quality failure; they are retained as integration evidence.

### Device limits

The device evidence is five small synthetic pages on one CPU-only emulator session. It does not establish realistic full-page memory, latency, thermal behavior, multi-page export, cancellation under load, physical-device performance or representative-page fidelity. The desktop oracle is ONNX Runtime 1.26.0 rather than the requested 1.32.0 because no desktop 1.32 artifact was available under the bounded exception; the Android execution is the exact 1.32.0 AAR. The publisher C# engine golden was not reproduced because that would require the separate .NET 10 `Sdcb.SimdGcdrNet` package. The output saturation and faint-mark loss described above remain visible on these synthetic pages and are not resolved by byte parity. The pre-existing app package was positively observed before the rejected default install. No post-run listing of the pre-existing test package was captured; the guest was stopped and released under this run's record. No command targeted either retained package; only the qualification IDs were installed or uninstalled. An independent review noted a rare failure-path lease leak in `GcdrNetQualificationCpu.openSessions` if the DR lease acquisition throws after the GC lease is held; the successful path did not exercise it, and it remains a candidate-code cleanup item rather than a provider finding.

## 6. Rights and release boundaries

The nuspec declares MIT for the models package; the notices contain the full MIT text naming the upstream GCDRNet weights (Copyright 2024 Jiaxin Zhang) and the Sdcb packaging code. The package does not carry a standalone `LICENSE` file, and the exact repository license was fetched from the pinned commit. The upstream GCDRNet external checkpoint's own weight terms remain the residual rights question: the Sdcb package states that it follows the upstream MIT weights, but that statement is a packaging claim, not an independently verified grant from the original weight authors. The inference engine `Sdcb.SimdGcdrNet` is a separate Apache-2.0 package and was not acquired or used.

The ONNX Runtime Android AAR remains debug-only with unresolved native notice correspondence; the exact AAR is 59,335,382 bytes, SHA-256 `8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628`. Model redistribution, default-APK bundling, an app Internet permission, production signing, physical-device use and public release remain unapproved.

## 7. Open gates and conclusion

This is a candidate profile only. The independent review of the candidate, the disposition and the fidelity follow-up is complete, with no remaining Critical or Important finding; the coordinator accepted the 1.26.0/1.32.0 cross-version substitute for candidate qualification only. The following remain open: the publisher C# golden (not reproduced because it would require another dependency); realistic full-page memory and latency; representative permission-cleared real-page fidelity, including faint strokes and colored content; a dedicated shadow-specific evaluation; provider/recipe persistence; and final rights clearance. A future provider-acceptance gate must run desktop ONNX Runtime 1.32 with the exact package and hash or explicitly renew the waiver. The candidate must not be shown as a selectable provider until those gates pass.

The fidelity follow-up adds a sharper limit: no tested mode establishes document fidelity. GC+DR and GC-only at full strength are not viable uncontrolled absolute appearance outputs; GC-only at moderate strength is the only bounded candidate for further work and still lifts highlights. The evidence supports one limited conclusion: the exact package can be acquired, the two embedded graphs match their published blob identities, the graphs declare a clean standard opset-18 contract, the composed pipeline runs deterministically on the desktop oracle on five synthetic pages, and the Android 1.32.0 runtime reproduces the final bytes exactly on those pages. It does not support provider acceptance, document fidelity, handset speed, or release use.
