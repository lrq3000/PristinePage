# Evidence-loss incident: 0.14.0-debug neural-curves APK pair

**Status:** Unresolved evidence loss. No recovery is claimed.
**Date recorded:** 10 December 2026.
**Incident class:** Storage-cleanup deletion of retained verification binaries.
**Affected worktree:** `neural-curves-sync-local`.
**Affected record:** the 7 December 2026 neural curves and DocQuad device witness for `0.14.0-debug`.

## Summary

On 10 December 2026, during storage cleanup in the `neural-curves-sync-local` worktree, the retained `0.14.0-debug` application and instrumentation APK pair was deleted. The cleanup intended to keep the pair, but its keep-set comparison used raw path strings across forward-slash and backslash forms, so the keep entries did not match the deletion candidates. Both recorded paths are now absent. A bounded search found no loose copy. The run receipt, screenshots, witness log and handoff remain, but the binaries cannot be rehashed at their recorded paths. No recovery is claimed.

## Lost artifacts

The paths below are relative to the `neural-curves-sync-local` worktree root. Both files are absent as of this record.

| Role | Artifact | Package | Recorded path | Bytes | SHA-256 |
|---|---|---|---|---|---|
| Application APK | `app-debug.apk` | `app.pristinepage.debug` | `app/build/outputs/apk/debug/app-debug.apk` | 256,059,656 | `155bdc29f8a5bdb2763811b8901350e7022bfc4bebd2e0f7e1688ed545e4120e` |
| Instrumentation APK | `app-debug-androidTest.apk` | `app.pristinepage.debug.test` | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | 6,553,637 | `dc93bc30d4e676063f0bc3c206687dd511e705f32b20231be9d647d24eadf543` |

Both APKs were version `0.14.0-debug`, Android version code 32. The application package is the development suffix of `app.pristinepage`; the test package is the corresponding instrumentation identity. The recorded signer certificate SHA-256 for both is `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`.

## Intended keep set and cause

The intended keep set included the two APK paths above. The owning receipt records those paths with forward slashes, for example `app/build/outputs/apk/debug/app-debug.apk`. The cleanup candidate enumeration used native Windows separator forms, for example `app\build\outputs\apk\debug\app-debug.apk`. The guard compared the raw strings rather than normalizing separators, so neither keep entry matched its candidate. The pair was then treated as disposable build output and removed.

Illustrative failure:

| Form | Path |
|---|---|
| Keep entry | `app/build/outputs/apk/debug/app-debug.apk` |
| Candidate | `app\build\outputs\apk\debug\app-debug.apk` |
| Raw equality | false |

Evidence limit: the exact cleanup command, its input list and its console output were not retained. The separator mismatch is the recorded incident cause from the cleanup report; it was not replayed for this record. The exact deletion timestamp is also not retained; 10 December 2026 is the incident date.

## Deletion scope

The deletion removed the two APK files at the recorded paths. The containing `app/build/outputs` subtree is absent; `app/build` remains as an empty directory. The principal run evidence was not deleted. The following files were verified present while writing this record:

| Retained file | Bytes | Role |
|---|---:|---|
| `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/results.json` | 5,690 | Run result, commit, artifact paths, sizes, hashes and installed hashes |
| `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/picker-adapter-sync-86b9edb2bfae-artifacts.json` | 1,853 | Artifact identity record |
| `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/installed.json` | 710 | Installed package hashes before and after installation |
| `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/picker-adapter-sync-86b9edb2bfae-final-manifest.json` | 60,806 | Final run manifest |
| `.local-evidence/sync/logs/device-run-correction.log` | 5,549 | Corrected device-run output and final result |
| `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/manual-preview.png` | 76,696 | Manual-curve screenshot evidence |
| `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/bezier-preview.png` | 60,082 | Bézier-curve screenshot evidence |

This record does not assert that every historical local file was audited. It does assert that the two APKs are gone and that the principal receipt and device evidence remain. No other worktree or evidence file was modified to produce this record.

## Searches and no-copy result

Searches performed for this record on 10 December 2026:

1. **Exact digest text search.** The full application and test SHA-256 values were searched across the project checkout, including ignored local-evidence trees and every registered worktree. Matches were limited to the handoff, the TODO entry, `results.json`, `artifacts.json`, `installed.json` and the device-run log. No APK payload matched.
2. **Exact byte-length search.** Every file named `*.apk` under the project checkout, every registered worktree, the session temporary root and sibling repositories under the local Git root was checked against 256,059,656 and 6,553,637 bytes. No APK had either exact length.
3. **Filename search.** The search found unrelated `app-debug.apk` and `app-debug-androidTest.apk` files from other builds and projects. The only pair in the project root is dated 6 December 2026 and is 254,861,931 bytes and 5,088,676 bytes; it is not the lost pair.
4. **Recorded-path check.** `Test-Path -LiteralPath` returns false for both recorded APK paths. `app/build/outputs` is absent.
5. **Emulator inventory.** The stopped index-8 guest named in the handoff is no longer present in the current LDPlayer VM inventory; only indices 0 and 1 remain. No VM disk was mounted or extracted, so its contents are not counted as a verified copy.

A loose copy of the exact bytes cannot have a different byte length. A copy inside an archive, a Gradle build-cache entry, a backup, another volume or a VM disk would not be found by this search. Those locations were not scanned or extracted and are not counted as recovered evidence. The result is: **no verified copy found; no recovery claimed**.

## Receipt that remains but cannot be rehashed

The retained receipt identifies the lost bytes precisely:

- `results.json` records the producing source commit, both artifact paths, both byte lengths, both SHA-256 values, both package names, the signer certificate, version `0.14.0-debug` and version code 32.
- `artifacts.json` records the same artifact identity from the producing run.
- `installed.json` records the hashes read back from the installed packages after installation.
- `device-run-correction.log` records the artifact identity at the start of the corrected device run and the five passing journeys.
- `docs/wrap-ups/handoffs/neural-curves-sync.md` and the T06 curve-admission entry in `docs/specs/TODO.md` cite the same pair as the tested artifacts.

The receipt is sufficient to identify what was lost. It is not sufficient to restore it, and it cannot be used to prove the bytes still exist. A rehash at `app/build/outputs/apk/debug/app-debug.apk` or `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` fails because the files are absent.

## Impact on the 0.14.0 curve and DocQuad device record

The 7 December 2026 device record passed five journeys on this exact pair: the Manual side-bow save/reopen/export, the Bézier tangent-bow save/reopen/export, the DocQuad first-import/review/discard/accept/adjust/save/reopen/export, the DocQuad plus Neural medium appearance save/reopen/export, and the ordinary classical library/editor path. The host record reports 2,618 executed tests with 0 failures and 0 errors, 1 skipped, and lint 0 errors. The results, screenshots, witness lines and final manifest remain.

The pass remains a historical observation; this incident does not erase the recorded outcomes. The artifact-level binding is no longer independently verifiable. The project cannot re-install, re-hash or re-run the exact tested binaries, and cannot demonstrate that a future APK is the same evidence. The packaging-delta analysis recorded for this pair, including the +990,446-byte application growth and the test-APK growth, remains a recorded measurement but cannot be re-measured from the lost bytes.

No substitute artifact exists. The `0.15.0` candidate is application/test-source-identical to the reviewed producing tree, but the handoff records that no `0.15.0` APK was installed or tested. A rebuild from the producing source would be a new artifact even if its SHA-256 matched. It must not be presented as the lost pair or as a continuation of the 7 December device evidence without a new run and a new receipt.

## Recovery recipe (not executed)

The release build was running and CPU/disk were constrained when this record was written. **The rebuild was not started.** The recipe below is for a later authorised attempt.

### Source commit and worktree

The producing source commit is recorded in the retained `results.json` and `artifacts.json` receipts (private evidence) as `fix(provider): correct DocQuad label note and order-independence`, committed 7 December 2026 20:41:41 +0100. It is a local-only commit and is not published here. The local evidence records it as the artifact commit, and the device runner asserted a clean tracked tree at that commit.

The existing local `neural-curves-sync-local` worktree is at a later local-only handoff commit (`docs(handoff): record the corrected DocQuad witness and packaging limits`). The difference from the producing commit is one file: `docs/wrap-ups/handoffs/neural-curves-sync.md`, with 44 insertions and 39 deletions. Application, test, resource and build inputs are byte-identical. The worktree is therefore source-equivalent for compilation but is not the receipt's exact source commit.

For a receipt-bound reproduction, create a new detached worktree at the exact producing commit recorded in `results.json`. Do not build in the existing evidence-owning worktree. If the coordinator explicitly accepts source equivalence, a clean checkout of the source-equivalent local handoff tip would compile the same tracked inputs, but it would still not be the exact receipt commit and would still write build outputs into an evidence worktree. The detached exact-commit worktree is the safer and more defensible choice.

### Variant and signing identity

- Variant: standard `debug` application and `debugAndroidTest` instrumentation.
- Application ID: `app.pristinepage.debug`.
- Test package: `app.pristinepage.debug.test`.
- Version name: `0.14.0-debug`; version code: 32.
- Build inputs recorded in the project version catalog: Gradle wrapper 9.3.1, Android Gradle Plugin 9.1.1, Kotlin 2.3.21, compileSdk 37, targetSdk 36, minSdk 26, Build Tools 36.0.0, JBR 21.0.8.
- Signing: the existing S-01/I-01 local development identity, supplied through `.local-evidence/sync/signing.init.gradle` and the `PRISTINEPAGE_S01_KEY` environment variable. The signer certificate SHA-256 is `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. Release signing is not involved; the release build type has `signingConfig = null`.
- The keystore path, alias and passwords are deliberately not recorded here. They must be supplied from the existing local development setup, not recreated or committed.

### Producing command

The retained build logs contain Gradle output but not the original argv. The command below is the project's documented strict-offline assembly recipe and is consistent with the retained 7 December 2026 build log: a single-use daemon, Gradle 9.3.1, `:app:assembleDebug` and `:app:assembleDebugAndroidTest`, exit 0 in 32 seconds. It is a reconstruction of the invocation, not a captured argv.

```text
gradlew.bat --offline --no-daemon --console=plain --max-workers=4 --dependency-verification=strict -Pandroid.builder.sdkDownload=false -I .local-evidence/sync/signing.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
```

`gradle.properties` also sets `org.gradle.jvmargs=-Xmx4g`, `org.gradle.workers.max=4`, `org.gradle.daemon=false` and `android.builder.sdkDownload=false`. Under the current release-build contention, `--max-workers=2` is a reasonable scheduling cap; the worker count does not change the APK bytes. Do not use `clean`, `--rerun-tasks`, a different signing key, release signing or connected-device tasks.

### Expected outputs and target identities

| Output | Package | Bytes | SHA-256 | Version | Signer certificate SHA-256 |
|---|---|---:|---|---|---|
| `app/build/outputs/apk/debug/app-debug.apk` | `app.pristinepage.debug` | 256,059,656 | `155bdc29f8a5bdb2763811b8901350e7022bfc4bebd2e0f7e1688ed545e4120e` | `0.14.0-debug` (32) | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `app.pristinepage.debug.test` | 6,553,637 | `dc93bc30d4e676063f0bc3c206687dd511e705f32b20231be9d647d24eadf543` | instrumentation | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |

A rebuild is not guaranteed to be byte-identical. The handoff itself records that the APK-to-commit binding relied on clean-tree state, modification times and DEX strings, not a reproducible build. The SHA-256 values are the comparison target, not a promised result. If a rebuilt pair matches both values, label it as a reconstructed byte-identical copy, not as the original evidence. If it differs, retain it as a new artifact with a new receipt and do not substitute it for the lost pair.

### Verification after rebuild

1. Check both exact paths with `Test-Path -LiteralPath`; require both files present.
2. Record byte length and SHA-256 for both; compare with the target table.
3. Run `apksigner verify --print-certs` and require the signer certificate above.
4. Run `aapt2 dump badging` and require the package names and version `0.14.0-debug` / code 32 for the application APK.
5. Run `zipalign -c -P 16 4` on both.
6. If device revalidation is authorised later, exclusively claim a guest through the shared allocator, verify installed hashes, and write a new run directory and receipt. Do not overwrite or re-label the 7 December 2026 evidence.
7. Before any subsequent cleanup, create a normalized keep manifest with relative path, byte length and SHA-256; verify it after cleanup and fail closed on any mismatch.

### Disk and time estimate

At the time of this record the working volume reported 20,501,561,344 bytes free (19.09 GiB), below the project's approximately 20 GiB storage-audit trigger and about 11 GiB above the 8 GiB floor. The release build was still running. A fresh detached-worktree debug build is estimated to need roughly 1.5–3 GiB of scratch, dominated by intermediates, native-library merging, DEX/resources and the 244 MiB application APK itself; the test APK is 6.25 MiB. With warm local Gradle caches and 2–4 workers, expect roughly 5–10 minutes, plus under a minute for hashing and SDK verification. A cold configuration or heavy contention could take longer. Do not start until the release build has finished, the build-growth preflight passes and the storage checkpoint has been reconciled. These are estimates, not measurements of the missing build.

## Corrective rule

The following rule applies to every future cleanup that can touch retained evidence:

1. **Normalize before comparing.** Convert every keep entry and every candidate to a canonical absolute path, trim trailing separators, replace `\` with `/`, and compare case-insensitively on Windows. Never compare a receipt path with a native enumeration path as raw strings.
2. **Verify the keep set before deleting.** Resolve every keep entry with `Test-Path -LiteralPath`; require it to exist and match its recorded byte length and SHA-256. If any keep entry is missing, unreadable or changed, abort the cleanup. Do not treat an unmatched keep entry as permission to delete.
3. **Use `-LiteralPath`.** Use it for `Test-Path`, `Get-Item`, `Get-FileHash` and removal. Do not let wildcard or bracket characters in a keep path expand. Do not pass a directory when the evidence is a specific file.
4. **Subtract and print the exact deletion set.** Enumerate candidates, subtract the normalized keep set, and print every target with its byte length and digest before deletion. Refuse the whole batch if any candidate cannot be normalized or if a keep entry is a parent or child of a deletion target.
5. **Re-hash retained evidence before and after cleanup.** Produce a manifest of relative path, byte length and SHA-256 before the operation; re-hash after it; require equality for every retained file. Keep the manifest and the cleanup receipt with the evidence, not only a list of paths.
6. **Fail closed.** A separator mismatch, a missing keep file, an unreadable hash or an ambiguous parent directory must stop the operation. Cleanup convenience never outranks evidence preservation.

## Evidence limits and disposition

- No recovery is claimed. The lost pair is not present at either recorded path, and no verified loose copy was found.
- The cleanup command, input list, console output and exact deletion timestamp were not retained; the separator-mismatch cause is recorded from the cleanup report and was not replayed.
- Archives, Gradle build-cache entries, backups, other volumes and VM disks were not scanned or extracted. They are not counted as copies.
- The historical handoff and TODO entries are left unchanged. This file is the incident note; it does not rewrite the 7 December 2026 device record or convert the loss into a pass.
- The record is stored in `validation/storage/` so it is visible to the canonical documentation base. No other evidence file or worktree was modified.
