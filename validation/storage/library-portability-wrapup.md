# Library portability wrap-up — current-build status

**Open: offline packaging is blocked.** This is the local wrap-up record for `LIBRARY-PORTABILITY-01`, not feature acceptance. The candidate is `2eb366c7b83c4cfb560241dffd88108007fc93db` (`0.10.3-debug`, version code `28`), on `feat/library-portability-wrapup`. The coordinator explicitly accepted the OpenChamber-managed checkout as an exception to the usual repository-local `.worktrees/` location after Git refused relocation. The exact branch and source pin were verified again before building. The cached `origin/main` was `1d05bf875f98b753301190ad914e650dcaa37e77`. This record adds documentation only.

## Candidate and build evidence

The app and test build inputs inspected match `27d3219e4951797dfdad6fe31c101d2f99520032`. They differ from `68211260dceb939145dc681b6b193cea7dd21af0`, whose APK pair underlies the earlier platform-loss and F5 receipts. Changes include Selected archive accounting and FR-17 persistence and app wiring. The older `0.10.3-debug` designation does not identify a current-build pair. No independently verified equivalent signed pair was available for this run.

- The Windows invocation used Gradle 9.3.1, JBR 21.0.8, installed SDK 37.0/Build Tools 36.0.0, an isolated writable Gradle home, and existing dependencies read-only. The pinned 124-pack OCR stage verified. The S-01/I-01 key certificate was checked against the approved fingerprint `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. No APK reached signing or packaging.
- `gradle.bat --offline --no-daemon --console=plain --max-workers=3 --dependency-verification=strict -PpristinepageColdFilesWitness=true :app:assembleDebug :app:assembleDebugAndroidTest` exited 1 in `:app:processDebugNavigationResources` on the offline `:app:debugRuntimeClasspath` resolution. Examples: `androidx.compose.ui:ui-tooling:1.10.6`, `androidx.compose:compose-bom:2026.03.01`, `androidx.camera:camera-view:1.6.2`, and `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0`. No compile or runtime failure of a portability path was established.
- `python -B -m unittest -q test_selected_import_picker_diagnostic test_isolated_selected_import_recovery test_library_portable_originals test_library_portable_catalog_shape test_default_import_receipts` passed **28/28** from the pinned candidate with `validation/storage` on `PYTHONPATH`. These are host oracles for the picker/recovery runners, catalog, originals and receipts. They do not prove Android Files, Reconnect, or recovery. Both invocation-owned scratch roots were verified absent after the build and host tests. Build-growth preflight and comparison returned zero violations; intentional build intermediates, the verified OCR stage and the local evidence remain.
- The private evidence is in ignored `validation/raw/storage/library-portability-wrapup-build/`. Build log SHA-256: `51688a978eb1590afaa3668d97a6d37f6f81c136210c7f3e279dd4b4132cf12b`. Focused host transcript SHA-256: `767755190019eb1ec4f629e2de6c478f723def918f79d64f0b66c38d556af83f`.

## Journey and failure matrix

All prior results remain attached to their own builds. No historical run is counted as a direct pass on this candidate. See the [earlier portability receipts and continuation](library-portability-remaining-plan.md) and [ordinary Android folder evidence](library-folder-android.md).

| Row | Required observation on the settled candidate | Status at the build stop |
|---|---|---|
| J1 — Files | Choose a synthetic photo through Files, save, reopen the exact scan, and match the original bytes. | Historical pass; current equivalence not established. |
| J2 — Selected Apply | Apply a real edit following Selected acquisition, cold-reopen the same page, and verify one recipe revision with unchanged originals and other pages. | Earlier fixed-build pass; the Selected archive/edit path changed. Direct current witness unrun. |
| J3 — JPEG and album ZIP | Reach Ready and verify both completed artifacts from their confirmed inputs. | Historical scoped pass; current equivalence not established. |
| J4 — Export library backup | A completed new backup independently reopens with the same original, accepted catalog and supported saved metadata; the issuing selection stays. | Historical scoped pass; current equivalence not established. |
| J5 — Restore into an empty library | Restore that exact backup into an independently empty target; retain the backup bytes and logical page/history bindings. | Historical scoped pass; current equivalence not established. |
| J6 — Move to an empty folder | Confirm through Settings, reopen the adopted copy, and verify the preceding library still exists unmodified. | Historical scoped pass; current equivalence not established. |
| J7 — Open a recognized library | Open the exact selected generation without creating, changing, or relocating original payloads. | Historical scoped pass; current equivalence not established. |
| J8 — Start empty | Confirm a genuinely empty Selected folder and retain the prior library unchanged. | Historical scoped pass; current equivalence not established. |
| J9 — Selected acquisition and append | Acquire a real Files image, save, append in the same album, and reopen preserving prior exact page order, IDs, accepted revisions and originals. | Earlier results cover specific APKs; current Selected archive accounting changed. Direct witness unrun. |
| J10/F2 — Real grant loss and Reconnect | Revoke only the exact persisted Selected grant, show the remembered location and Reconnect without falling back to Default, reselect the same tree and reopen with unchanged catalog and originals. | Earlier unmount/restoration preserved exact state. The earlier real grant-release witness did not reach its stimulus, and it did not prove cold Reconnect after release. Current witness unrun. |
| J11 — Selected rename | Rename in the app, cold-reopen the renamed album and independently verify the same album/page/source IDs and originals. | Historical scoped pass; current witness unrun. |
| J12 — Deletion Undo | Exercise post-delete Undo only if promised by the app. | Not applicable to permanent album deletion: the current confirmation explicitly ends editing and Undo. Ordinary reversible page/recipe Undo is a separate operation. |
| F1 — Cancel Files/copy | The app returns safely to the last accepted state, retaining originals and presenting no partial result. | Historical scoped pass; current equivalence not established. |
| F3 — Low storage | The exact capacity refusal creates no accepted incomplete artifact or new selection. | Historical scoped pass; current equivalence not established. |
| F4 — Cold unavailable Selected | Cold startup preserves the remembered location and blocks dependent actions until usable access returns. | Earlier positive unavailable UI; current equivalence not established. |
| F5 — Selected Import recovery | Interrupt after exact publication and before adoption, then recover the same successor with no second provider mutation and preserve the incoming and previous catalogs and grants. | Historical controlled evidence and current host oracle coverage only. The older headless Default-backup result is a different operation. Direct current witness unrun. |
| F6 — Repeated import | An identical backup or duplicate delivery does not cause a second import or catalog generation. | Historical scoped pass; current equivalence not established. |

## Boundary and resumption

No common-journey or atomicity defect was reproduced on this candidate. The earlier picker/lifecycle and fixture limits remain visible in their receipts. No product, dependency, lockfile, schema, reclaim or process-death implementation changed.

Resume with either a provenance-verified current app/test pair or the exact approved dependencies supplied through a qualified local cache or a separately scoped restoration from their approved sources. Re-run the growth gate and the strict offline build when restoring dependencies. Independently check the APK and installed byte identities and reuse the shared allocator with a separate exclusively claimed LDPlayer guest. Start with one ordinary Files → Selected acquisition/append → Apply → cold-reopen batch; qualify rename, actual grant loss and Selected recovery under fresh fixture authority. The independent final review and closure decision are pending. No emulator was claimed or changed in this attempt; the old portability and FR-17 worktrees and the FR-17 guest were preserved.

This record grants no publication, push, remote merge, production signing/release, physical phone, camera, TalkBack or performance claim. Third-party providers and unsupported historical conversion remain outside the tested scope.
