# Library portability recap — merged baseline and continuation merge

This recap records the merged library portability baseline and the 8 December 2026 continuation merge. It does not replace the [acceptance record](library-portability-wrapup.md), the [remaining-work plan](library-portability-remaining-plan.md) or the [folder evidence](library-folder-android.md). It records the 8 December 2026 per-task acceptance rule: the continuation merge is not an acceptance gate for another task.

## Merged baseline

The 0.9.0 source checkpoint is `main` `83c51adf9679166f4ea8d7b609896b69b6ec6e88`, with classic merge `18b7a40db27f35667f8948ea7929d20731e149a0` and version `0.9.0` / Android code `18`. Both commits are ancestors of current `main`. The merge is a source checkpoint, not by itself full portability acceptance; it explicitly left ordinary Selected acquisition, Selected rename, Start-empty settlement and the whole scanner open.

The agreed common-journey scope was later independently accepted at level 6 on the merged `0.10.3-debug` candidate `2eb366c7b83c4cfb560241dffd88108007fc93db` (code `28`). The acceptance record is [library-portability-wrapup.md](library-portability-wrapup.md); it records J1–J11 passing at their scopes, J12 not applicable because permanent album deletion expressly ends Undo, and the functional candidate, APK identities, independent checkpoint and evidence limits. The acceptance was published at `main` `bf2c60210f0b9be92cb9cdf5bbbfb137c51b8b97`; the wrap-up candidate is an ancestor of current `main`. Read the "merged 0.9.0 baseline, level 6" label as this merged line: the 0.9.0 merge is the source baseline, and the merged 0.10.3 record is the level-6 acceptance for its agreed scope. The 0.10.3 integration is `fd8725214b99c4b46e85becdf0141e7ce343f871` on `main`.

**Merged baseline documented limits:** F5 same-boot Selected Import adoption; actual volume exhaustion (the capacity refusal used an injected insufficiency after the real descriptor check); the flat five-acquisition Downloads diagnostic; Share, external Save as and Selected album export; Start empty from a populated Default library; cancellation of a running library copy; mid-copy grant revocation; duplicate delivery after a spent confirmation; and physical/performance/TalkBack/camera/release surfaces. The J3 pass covers Default private Ready JPEG and ZIP artifacts only. No corruption, data loss or ordinary portability writer defect was established at the agreed scope. These are documented limits, not a reason to reopen the accepted baseline.

## Continuation merge

The `feat/library-portability` tip `318c43ec62c6261418872cfdcd3270f0109bcf36` is merged at `77fad900f357693cccb0bc9144c1c6dca9e8a7c3` (classic two-parent merge; parents `73351482` and `318c43ec`). Main is `bb41618f92f2853e80466cd4a97daf96a0b5a095`, which adds the exact Kotlin labeled-receiver public-history guard exception. The branch's feature and test content was already on `main` through the 0.10.3 integration `fd872521` and its successors; the merge records ancestry and the branch's remaining unique artifact, the three platform incident records. Zero branch-only source or test files, declared production symbols or test methods remain.

The merge tree delta is 24 added lines in `docs/specs/common-mistakes-and-frequently-used-commands.md`, recording three operational incidents: INC-017 API 28 DocumentsUI popups and radio mutation versus ADB; INC-018 a booted LDPlayer guest without its per-instance NAT engine; and INC-019 a cached ADB transport outliving an abrupt guest stop. The guard-exception commit `bb41618f` adds 5 lines to `validation/git/check_public_history.py` for the exact Kotlin labeled-receiver exception; no mailbox or personal address is involved. No application, data, resource, schema, dependency or build change is present. The installable app is unchanged from `73351482`.

Verification recorded in the merge intention: the merged tree's focused data tests ran 212/212 with no failures or skips. The app-module host tests were not rerun in the merge worktree because the pinned OCR AAR stage was absent; the app source is byte-identical to `main`, so the existing app-module results apply by reuse, not a fresh run. The merge adds no device or LDPlayer evidence.

## Residual limits and unresolved work

1. **Merged baseline limits:** the documented limits in the merged-baseline section above remain; the merge does not change them.
2. **Selected acquisition batch:** the unresolved acquisition batch remains uncommitted in the original worktree and outside this merge. The merge intention records that it was preserved read-only and not re-integrated. Do not clean, reset or integrate the paused worktree without a new exact authorization.
3. **No new native evidence:** the merge adds no app change and no device or runtime evidence. The existing baseline evidence continues to apply because the installable app is unchanged.
4. **Release and hardware:** physical-device behavior, performance, TalkBack, camera, release signing, publication, rights and quality remain separate. Under the 8 December 2026 rule, LDPlayer/emulator evidence is sufficient for feature validation; no physical-device or all-device matrix is required.

## Disposition

- **T-03:** accepted for the merged portability baseline and the continuation merge, with the documented limits above.
- **Library portability:** merged at `77fad900`; `main` is `bb41618f`. It is not a gate for T-10 or any other task.
- **No state change:** this recap does not authorize a merge, rebase, push, device run, build, code change, APK change, signing or publication.
