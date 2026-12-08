I am answering as a senior release and quality-assurance lead. After the earlier context compaction, the standing `global-user-policy` is active; I assessed closure with `when-to-wrap-up-a-feature`, `software-engineering-agentic-user-policy`, and `software-engineering-user-policy`.

**Short answer:** At the scope we agreed, the library portability feature is done. At the full wording of the original six-outcome program, it is not all done. The common-journey feature is at level 6, independently passed, and published on `main` `bf2c6021`. The acceptance record is `validation/storage/library-portability-wrapup.md`.

> **L6 complete → closed at the agreed common-journey target / no deeper round.** Journeys working: J1–J11 on the exact `0.10.3-debug` pair; J3 for Default private Ready artifacts only; J12 not applicable. Found and fixed earlier: Selected Apply, empty-folder Move, and disabled export controls. Unresolved or deferred: F5 same-boot adoption, actual volume exhaustion, flat Downloads, Share/external Save/Selected album export, populated-Default Start empty, running-copy cancellation, mid-copy revocation, post-spent duplicate delivery, physical/performance/TalkBack/camera. Evidence: independent PASS for review checkpoint `2ae5b921`, functional candidate `2eb366c7`, LDPlayer API 28; record on public `main` `bf2c6021`. Budget: the final focused batch was spent; no further hardening run is allocated. Stop: the agreed common-journey scope is met, and no open common-journey product defect or data-loss defect was established.

```openui-lang
root = Stack([verdict, matrix, scope])
verdict = Callout("Scoped library portability is closed and published. The original six-outcome program is not fully closed.", "info", "Verdict")
matrix = Table(["Journey or failure row", "Status", "Limit or remaining proof"], [["J1 — Files import, save, cold reopen", "✅ Pass", "None beyond the recorded environment"], ["J2 — Selected Apply", "✅ Pass", "None beyond the recorded environment"], ["J3 — Default JPEG and ZIP Ready", "✅ Pass", "Default private artifacts only; Share and Selected album export outside"], ["J4–J7 — backup, restore, move, open", "✅ Pass", "None beyond the recorded environment"], ["J8 — Start empty", "⚠️ Pass, scoped", "Initially empty Default and Selected; populated-Default variant not exercised"], ["J9 — Selected acquisition and append", "⚠️ Pass, scoped", "Ordinary two-page path; five-acquisition flat Downloads diagnostic did not pass"], ["J10/F2 — grant loss and Reconnect", "✅ Pass", "Real persisted grant loss and Files Reconnect; mid-copy revocation not exercised"], ["J11 — Selected rename", "✅ Pass", "None beyond the recorded environment"], ["J12 — deletion Undo", "➖ N/A", "Permanent deletion expressly ends Undo"], ["F1 — cancel", "⚠️ Pass, scoped", "Unfinished scan and Copy review; running-copy cancellation not exercised"], ["F3 — low storage", "⚠️ Pass, injected", "Real descriptor and injected insufficiency; actual volume exhaustion not tested"], ["F4 — cold unavailable Selected", "✅ Pass", "None beyond the recorded environment"], ["F5 — Selected Import recovery", "⚠️ Unverified", "Same-boot reader not dispatched; completed writer preserved, not replayed"], ["F6 — repeated import", "⚠️ Pass, scoped", "Identical backup refused; post-spent duplicate delivery not tested"]])
scope = Details("Original six-outcome program", [Table(["Outcome", "Status"], [["Common journeys and dedicated Reconnect", "✅ Closed and pushed"], ["Dead ends", "Earlier workstream; own receipts, not re-audited by this PASS"], ["Settlement hardening", "Earlier workstream; own receipts, not re-audited by this PASS"], ["Broader device matrix", "❌ Not delivered; LDPlayer API 28 only, physical gate blocked by your decision"], ["T-03 durable-store and performance", "➖ Separate gate; this PASS makes no performance claim"], ["Release and rights audit", "➖ Rights and notice closed earlier with documented limits; no 0.10.3 tag or binary release"]])])
```

### Did the wrap-up skill's requirements get met?

The substantive level 6 conditions are met:

- Real entry points and pinned candidate: actual Files, exact signed `0.10.3-debug` app and test APKs, LDPlayer API 28, synthetic data.
- Ordinary journeys and representative failures were run, not inferred from old builds.
- Cancellation, grant loss, capacity refusal, cold unavailability, and identical-backup refusal preserve the library or refuse cleanly at the recorded scopes.
- An independent reviewer verified the APK hashes, retained catalogs, source, transcripts, and Ready artifacts, and issued PASS at the agreed bar.
- The journey/failure matrix, verification limitations, and excluded surfaces are recorded in the repository.
- Feature closure is kept separate from release approval.

The formal record is not fully by the skill's letter. The skill asks for two separate consolidated lists — **known defects** and **untested paths** — with user effect, containment, revisit trigger, cost, and priority for each, plus an explicit hardening-budget note. The record has the matrix and a three-item “Verification limitations” section, and it states that no corruption, data loss, or ordinary portability writer defect was established. The other untested paths are spread through individual rows and the final scope paragraph. The substance is present; the two-list structure and the budget note are not. That is a documentation gap, not a reason to reopen the product.

**Known defects:** none identified that blocks a common journey or violates atomicity or no-data-loss behavior. The Share-provider assertion in J3, the flat Downloads timeout, and F5 are not established product defects; they are unverified or harness-bound paths.

**Untested paths:** F5 same-boot recovery, actual volume exhaustion, flat five-acquisition Downloads, Share, external Save as, Selected album export, Start empty from a populated Default library, cancellation of a running library copy, mid-copy grant revocation, duplicate delivery after a spent confirmation, and the physical/performance/TalkBack/camera surfaces.

### What “done” does not include

The final PASS does not close the broader device matrix or performance acceptance. Those were excluded by your LDPlayer-only decision and the blocked physical-device gate. It also does not close T-03 durable-store acceptance or the release/rights workstream. The current public tree is `0.10.3` source, code `28`; there is no `0.10.3` tag or binary release. The `0.10.2` debug release and AGPL source delivery are separate release gates. The earlier dead-end and settlement-hardening workstreams have their own receipts; this final record does not re-audit them.

### What a further budget would buy

- **One focused LDPlayer batch**, reusing the installed pair, to attempt F5 same-boot adoption and the flat Downloads path. Actual volume exhaustion needs a separate disposable-volume or guest check. Expected cost: one guest claim and one boot, plus a test-only build only if the instrumentation changes. No product change is expected unless a real defect appears.
- **One focused instrumentation batch** for Share, external Save as, and Selected album export. The J3 Share-provider assertion may be harness work rather than product work.
- **A docs-only acceptance-record addendum** to add the two formal lists with revisit triggers, costs, and priorities, plus the hardening-budget note. This is much cheaper than any device batch.
- **The broader device/performance/TalkBack/camera program** remains a separate hardware and authorization decision; it is not available under the current LDPlayer-only scope.

### Recommendation

Accept the scoped closure. The common journeys are proven, the atomic and no-loss behavior is verified at the recorded scopes, and no common-journey blocker is open. Do not reopen the reclaim writer or exhaustive process-death work. If you want strict compliance with the skill's record template, authorize the docs-only addendum. If you want the remaining proof gaps closed, authorize one bounded guest batch for F5, flat Downloads, actual capacity, and the export surfaces. Otherwise the agreed feature scope is closed.

Record and evidence: `validation/storage/library-portability-wrapup.md` on public `main` `bf2c6021`. Independent PASS checkpoint `2ae5b921`; functional candidate `2eb366c7b83c4cfb560241dffd88108007fc93db`; app APK `6be47726d1dc5955f9b06a5b1c31e8637ad76b40d101f1718542c854faa67622`; test APK `fcce3b0a0289705b228a7a7668bba077007bf78fbebbcf41304e4f88cd695ab3`; 141 focused JVM tests and 28 host-oracle tests passed.

*Policies active: `global-user-policy`; skills loaded for this assessment: `when-to-wrap-up-a-feature`, `software-engineering-agentic-user-policy`, `software-engineering-user-policy`.*

---

# Library portability handoff

This is the stable per-feature handoff for library portability. It records the current scope and verdict, the exact verified candidate, the canonical evidence links, and the remaining work. It is a resume map, not a second acceptance record, and it does not authorize investigation, fixes, tests, commits, merges, or publication.

The closure message above is preserved verbatim from the verified wrap-up. The authoritative journey/failure matrix and acceptance evidence are in the [library portability acceptance record](../../../validation/storage/library-portability-wrapup.md). The open project ledger is [TODO.md](../../specs/TODO.md); the publication and integration authority is [OPERATIONAL_PLAN.md](../../specs/OPERATIONAL_PLAN.md).

## Handoff metadata

| Item | Value |
|---|---|
| Task | Library portability |
| Status | Closed at the agreed common-journey bar; no open common-journey product defect |
| Handoff path | `docs/wrap-ups/handoffs/library-portability.md` |
| Closure base | `main` `bf2c60210f0b9be92cb9cdf5bbbfb137c51b8b97` (acceptance record published there) |
| Original handoff | Published at `fb3b8e09`; this moved and enriched revision is local until explicitly pushed |
| Functional candidate | `2eb366c7b83c4cfb560241dffd88108007fc93db` (`0.10.3-debug`, code `28`) |
| Acceptance record | [Library portability acceptance record](../../../validation/storage/library-portability-wrapup.md) |
| Independent review | PASS at review checkpoint `2ae5b921` |
| Environment | LDPlayer API 28, Android Files, synthetic data |
| App APK | `6be47726d1dc5955f9b06a5b1c31e8637ad76b40d101f1718542c854faa67622` |
| Test APK | `fcce3b0a0289705b228a7a7668bba077007bf78fbebbcf41304e4f88cd695ab3` |
| Signer | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| Native tests | 141 focused JVM tests and 28 host-oracle tests passed |
| Private evidence | Retained in the project's authorized local evidence store; not linked or published here |
| Push state | Closure record and original handoff are public at `fb3b8e09`; this moved and enriched handoff is local until explicitly pushed |

## Current state

The feature is closed at the agreed common-journey bar on the exact `0.10.3-debug` candidate. J1-J11 passed at their recorded scopes; J12 is not applicable because permanent album deletion expressly ends Undo. The acceptance record holds the full matrix, candidate build evidence, scopes and limitations. No open common-journey product defect was established. The remaining items are verification gaps, excluded surfaces, and separate workstreams.

**8 December 2026 continuation merge:** This accepted level-6 scope is the merged portability baseline. The `feat/library-portability` branch is merged at `77fad900` (classic merge; parents `73351482` and `318c43ec`), with `main` `bb41618f` adding the Kotlin-receiver guard exception. The branch's feature and test content was already on main through the 0.10.3 integration `fd872521`; the merge tree delta is the three incident notes (INC-017–INC-019) plus the guard exception. No application, data, schema, dependency or build change is present. The unresolved Selected acquisition batch remains uncommitted in the original worktree and outside the merge; do not clean, reset or integrate that paused worktree without a new exact authorization. The merge adds no device or runtime evidence.

## Handoff use

Read this file before resuming. It tells you what is closed, what was verified, and what remains. Recording a next step here does not authorize it; obtain the project and operator authority for device runs, writes, commits, merges, or publication. The acceptance record is the authority for the PASS; this handoff is the stable resume map.

## Canonical records

- [Library portability acceptance record](../../../validation/storage/library-portability-wrapup.md) — authoritative journey/failure matrix, candidate build evidence, scopes and limitations.
- [Project TODO](../../specs/TODO.md) — open ledger and return conditions.
- [Operational plan](../../specs/OPERATIONAL_PLAN.md) — publication and integration authority.
- The closure message above is preserved verbatim from the verified wrap-up; it is not a second source of truth.

## Start here

1. Read the [library portability acceptance record](../../../validation/storage/library-portability-wrapup.md) first. It contains the authoritative journey/failure matrix, candidate build evidence, accepted scopes, and limitations.
2. Fetch current public `main` and create a fresh worker worktree under `.worktrees/` from the exact main commit, following the project instructions. Do not reuse or modify the closed `library-portability-wrapup` checkout or another worker's worktree.
3. Use the shared LDPlayer allocator. Claim an exclusive instance, preserve unrelated guests, and do not touch the operator's personal phone.
4. Reuse the exact signed app/test pair if it is still retained and verified. Recheck the installed SHA-256 values and the instrumentation registration before any run. If a rebuild is necessary, use the recorded toolchain and strict-offline recipe in the acceptance record; do not upgrade dependencies.
5. Do not replay the spent F5 writer, the completed Start empty flow, or any prior Files result whose outcome is already settled. Preserve the retained private evidence.
6. Run only the smallest focused batch that proves the next row. Use synthetic data. Get independent review at the persistence or native boundary. Update the acceptance record or a linked handoff with exact evidence and limits. Local commits only; push or merge only with explicit authorization and an outgoing-history review.

## What is closed

The scoped PASS covers J1–J11 at the recorded scopes, with J12 not applicable because permanent album deletion expressly ends Undo. It includes real Files acquisition, save, append and cold reopen; Selected Apply and Rename; Selected backup and restore into a separately empty target; Move into an empty folder and reopen of the retained source; Start empty from initially empty Default or Selected; real persisted-grant loss and Files Reconnect; identical-backup refusal; and the recorded cancellation, prepublication capacity refusal, and cold unavailable-folder behavior.

The accepted failure rows are F1, F3, F4 and F6 at their recorded scopes. The three verification limitations are F5 same-boot adoption, actual post-staging volume exhaustion, and the opt-in flat Downloads diagnostic. The full matrix and exact evidence are in the acceptance record.

## Closure status

The handoff separates confirmed defects from open unknowns. Each open unknown names the smallest next observation or the condition that justifies returning. The acceptance record remains the evidence authority.

### Confirmed defects

None identified that blocks a common journey or violates atomicity or no-data-loss behavior. The F5 reader gap, the flat Downloads timeout, the Share-provider assertion, and the injected-capacity limit are verification or harness gaps, not established product defects. Do not describe them as product failures without a reproduction.

### Open unknowns

| Path | User effect if wrong | Containment or current limit | Smallest next observation or return trigger | Cost and priority |
|---|---|---|---|---|
| F5 same-boot Selected Import recovery | A user may not see recovery of an interrupted Selected import, even though the writer and pointer were preserved | Completed writer and issuing pointer preserved; no second provider mutation observed; reader was never dispatched on the same boot | A new writer and reader can be run on the same Android boot, or the retained evidence can be reopened under a new authorized witness | One focused guest batch; highest verification priority because it is a recovery path |
| Actual post-staging volume exhaustion | Settings could accept or refuse an export incorrectly when the real volume is full | Refusal passed with a real descriptor and an injected insufficient-capacity measurement; the volume was not actually filled | A disposable guest volume can be filled safely, or the provider can expose a real exhaustion control | One guest or disposable-volume batch; high, but destructive-adjacent; never fill the shared host volume |
| Flat Downloads five-acquisition path | Five successive saves through that instrumentation route are unproven | Ordinary two-page J9 passed on the same production APK; the dedicated empty target stayed unchanged | The debug-only flat Downloads fixture can stage and save five pages without timing out | One focused batch, plus a test-only build if the instrumentation changes; medium, harness-bound |
| Share, external Save as, Selected album export | Users cannot rely on those export paths at the accepted bar | Default JPEG and ZIP reached Ready and their bytes were independently checked; a later Share-provider assertion failed; Selected album export was disabled | A separate export instrumentation can verify the Share metadata query and the external destination | One focused instrumentation batch; high if those paths are promised, but currently outside the PASS |
| Start empty from a populated Default library | Starting empty could fail to preserve a populated Default library | Start empty passed from initially empty Default and from Selected; the populated-Default variant was not exercised | A populated Default fixture is available for a Start empty run | One UI or instrumentation batch; medium |
| Running-copy cancellation and mid-copy grant revocation | A copy cancellation or access loss could leave a partial result or an unclear recovery state | Unfinished scan cancellation and Copy review cancellation passed; an already-running copy was not exercised; mid-copy revocation remains unverified | A controlled running copy can be canceled or have its exact grant released | One guest batch; high because it is a data-safety failure path |
| Duplicate delivery after a spent confirmation | A repeated import after a spent confirmation could create a second generation | An identical backup was refused before copy review; post-spent duplicate delivery was not tested | A spent confirmation and a duplicate delivery can be prepared | One focused batch; medium |
| Physical device, performance, TalkBack, camera | Field behavior on real hardware is unknown | Explicitly excluded; LDPlayer API 28 only; no physical or performance claim | Hardware and a separate test program are authorized | Separate hardware program; release or field readiness, not this feature |
| T-03 durable-store and performance acceptance | Durable-store or performance behavior could be unproven | Separate gate; this PASS makes no schema, reclaim-writer or performance claim | The T-03 plan and its own review boundary are resumed | Separate workstream; do not conflate with this handoff |
| Release and rights audit | A binary or source release could be incomplete or non-compliant | Rights and notice review closed earlier with documented limits; 0.10.3 source is public; no 0.10.3 tag or binary release; production signing and store publication are not authorized | The release plan resumes under its own gates | Separate release workstream; not a feature defect |

## Remaining task details

### F5 — Selected Import recovery, same-boot adoption

**Goal:** Interrupt a Selected import after exact publication and before adoption, then recover the same successor on the same Android boot with no second provider mutation. The incoming and previous catalogs, originals and grants must be preserved.

**Current evidence:** One isolated writer completed. The host closed-catalog readback failed at an overlong Windows path, and the VM then powered off before the reader. A later no-writer control started from the awake, focused launcher; Android logged the exact chooser request, but the harness observed neither a foreground picker nor a result callback. The final admission found that the completed writer's boot had ended, so the same-boot reader could not run. No writer, reader or two-picker control was dispatched in the final batch.

**Resume constraints:** The completed writer is spent. Do not replay it. Do not reopen its issuing boot. The next witness needs a new writer and a reader on the same boot, with the exact receipt, predecessor, child and root verified before advancing the private pointer. If the chooser result still cannot be delivered with the launcher awake, record the exact harness limitation and do not claim a pass.

**Acceptance criteria:** The exact successor is adopted; the pointer and catalogs are unchanged except for the intended successor; no second provider mutation occurs; originals and grants survive; a cold reopen still shows the same library. A product fix is needed only if the failure is a real product defect, not a harness delivery failure.

### F3 — Actual post-staging volume exhaustion

**Goal:** Verify that the app refuses an export before intent or publication when the real selected volume is exhausted, and that the catalog, grants and destination are unchanged.

**Current evidence:** The named Settings case created the private catalog stage, verified the real Files descriptor, and injected insufficient capacity on the second measurement. Settings displayed the capacity notice and allowed Export again, with zero provider mutations and zero unresolved backup attempts. The actual guest volume was not filled.

**Resume constraints:** Use a disposable guest volume or an isolated volume with a safe cleanup path. Do not fill the shared Windows volume. Do not weaken the capacity guard to make the test easier. The test must prove refusal before any accepted incomplete artifact or new selection, not merely that a dialog appears.

**Acceptance criteria:** Refusal before intent or publication; unchanged catalog, pointer, persisted grants and destination; clear user-visible message; no unresolved attempt; safe retry after capacity is restored.

### J9/F — Flat Downloads five-acquisition path

**Goal:** Verify five successive Files acquisitions and saves through the opt-in flat Downloads instrumentation, preserving page order, IDs, recipes and originals.

**Current evidence:** The ordinary two-page J9 path passed. The opt-in five-acquisition diagnostic timed out before staging a page in the earlier attempt; the final diagnostic stopped waiting for the retained draft's Abandon confirmation. The dedicated empty target's closed catalog stayed unchanged.

**Resume constraints:** The flat Downloads edit is debug-only and was restored to its committed bytes at closure. If the test source is changed, rebuild and re-verify the test APK. Do not count the ordinary two-page J9 pass as proof of this route. If the harness still cannot stage the first page, classify it as a harness limitation rather than a product pass.

**Acceptance criteria:** Five distinct acquisitions save and catalog correctly; the target remains the only destination; originals and prior pages survive; cold reopen shows the expected order; no duplicate generation.

### Share, external Save as, Selected album export

**Goal:** Verify the three export surfaces that are outside the current PASS, including the Share-provider metadata query that failed after J3.

**Current evidence:** Default JPEG and ZIP reached Ready and were independently byte-checked. A later Share-provider assertion in the same instrumentation failed, so the whole test did not pass. Selected album export was disabled. The real Share journey remains unverified.

**Resume constraints:** Do not count Ready artifacts as a Share or external Save pass. Determine whether the J3 failure is a product state issue or a test-harness provider issue. Use a synthetic destination and synthetic image content. Do not publish user data.

**Acceptance criteria:** A real Share target receives the exact artifact; external Save as produces the expected file; Selected album export is enabled and produces the expected artifact; failures are clean and do not leave partial artifacts.

### J8 — Start empty from a populated Default library

**Goal:** Start an empty Selected or Default library while preserving a populated Default library.

**Current evidence:** Start empty passed from initially empty Default and from Selected. Start empty from a populated Default library was not exercised.

**Resume constraints:** Seed a synthetic populated Default library first. Preserve its catalog, originals and any retained backups. The new empty library must not mutate the prior Default origin.

**Acceptance criteria:** The new empty library opens; the prior populated Default library remains intact and reopenable; no originals are moved or deleted; the pointer and catalogs are correct.

### F1 — Running-copy cancellation and mid-copy grant revocation

**Goal:** Cancel an already-running library copy, or release the exact persisted grant during the copy, and verify that the app returns to the last accepted state without a partial result.

**Current evidence:** Unfinished scan cancellation and Copy review cancellation passed. Canceling an already-running copy was not exercised. Mid-copy grant revocation remains unverified.

**Resume constraints:** Use synthetic source and destination roots. Do not cancel a production copy. Preserve the source backup and destination predecessor. After an uncertain write, inspect durable state before retrying; do not replay the write.

**Acceptance criteria:** No partial published generation; the previous library remains usable; the source and destination inventories are unchanged except for intended staging cleanup; a clear recovery state is shown; the grant can be restored with Files Reconnect and the same library reopens.

### F6 — Duplicate delivery after a spent confirmation

**Goal:** Verify that a duplicate import after a spent confirmation does not create a second page, source or catalog generation.

**Current evidence:** An identical backup was refused before copy review, with the pointer, catalog, original inventory and grants unchanged. Duplicate delivery after a spent confirmation is a separate control and was not tested.

**Resume constraints:** Prepare a spent confirmation and deliver the same source again. Do not reuse the exact spent writer if its outcome is uncertain. Preserve the first accepted generation.

**Acceptance criteria:** The duplicate is refused or recognized; no second generation; the first generation and originals are unchanged; the user sees a clear result.

## Resume protocol

1. **Base:** fetch the current public `main`. The last verified closure base is `bf2c60210f0b9be92cb9cdf5bbbfb137c51b8b97`; use the fetched tip for a new worktree. Create it under `.worktrees/` from that exact tip. Do not continue in the closed wrap-up checkout.
2. **Read first:** the [library portability acceptance record](../../../validation/storage/library-portability-wrapup.md). It is the authoritative matrix and evidence record. Read the current [TODO.md](../../specs/TODO.md) and [OPERATIONAL_PLAN.md](../../specs/OPERATIONAL_PLAN.md) sections for library storage and portability integration.
3. **Device:** use the shared LDPlayer allocator with an exclusive claim. Preserve unrelated guests, the original guest and its saved album, the replacement guest and its staged fixture, and all retained disks. Do not reconnect to the operator's personal phone.
4. **Artifacts:** reuse the exact signed app/test pair if the installed SHA-256 values and instrumentation registration verify. If a rebuild is needed, use the recorded Gradle, JBR, SDK, Build Tools and strict-offline recipe. Do not upgrade dependencies or change the signing identity.
5. **Evidence:** use synthetic data. Do not replay the spent F5 writer, the completed Start empty flow, or any prior Files result. Preserve private evidence in the project's authorized local evidence store. Do not delete guests, disks, APKs or transcripts without explicit authorization.
6. **Scope discipline:** fix only a failure that blocks a common journey or violates atomicity or no-data-loss behavior. Do not reopen the reclaim writer, exhaustive process-death work, or unrelated schema work. Keep a new verification gap as a documented limitation if the harness cannot prove it.
7. **Verification:** run focused JVM and host-oracle tests first, then the smallest native batch. Get independent review at the persistence or native boundary. Record exact candidate, environment, commands, hashes, observed state and limits in the acceptance record or a linked handoff.
8. **Git:** create local conventional commits. Do not push or merge without explicit authorization and an outgoing-history review of the exact candidate. Public history must stay free of private paths, guest identifiers and unsanitized evidence.

## Evidence and retention

- Public acceptance record: [library portability acceptance record](../../../validation/storage/library-portability-wrapup.md) on `main` `bf2c6021`.
- Functional candidate: `2eb366c7b83c4cfb560241dffd88108007fc93db` (`0.10.3-debug`, version code `28`).
- App APK: `6be47726d1dc5955f9b06a5b1c31e8637ad76b40d101f1718542c854faa67622`.
- Test APK: `fcce3b0a0289705b228a7a7668bba077007bf78fbebbcf41304e4f88cd695ab3`.
- Signer: `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`.
- Tests: 141 focused JVM tests and 28 host-oracle tests passed.
- Private evidence: exact build outputs, installed identity, scoped lifecycle, native transcripts and retained receipts are in the project's authorized local evidence store and the retained LDPlayer disks. Keep them local; do not link or publish them.
- The original guest, its two-page album, the replacement guest and its staged fixture, and unrelated guests were preserved at closure. Do not treat them as disposable.

## Non-goals and boundaries

- Do not claim physical-device, performance, TalkBack or camera acceptance. Only LDPlayer API 28 was exercised.
- Do not claim a production-signed release or store publication. The release remains a debug release gate; production signing and store publication are not authorized.
- Do not claim T-03 durable-store or performance acceptance from this record. It is a separate workstream.
- Do not publish private evidence, guest identifiers, workstation paths or local receipts.
- Do not link raw reports or private locators from this public handoff.
- Do not reopen the reclaim writer or exhaustive process-death work for this feature.
- Do not treat the three verification limitations as product failures without a reproduction.

## Suggested first action

If the next task is to close a remaining proof gap, start with F5 same-boot adoption because it is the highest-value recovery path, then the actual volume exhaustion and the running-copy cancellation or mid-copy revocation. The export surfaces are the next user-facing gap if they are part of the promise. The broader device and performance program requires separate authorization. A docs-only addendum to the acceptance record is the cheapest next step if the priority is strict process compliance rather than new native evidence.

## Handoff revision

This handoff was moved from `handoffs/library-portability.md` to `docs/wrap-ups/handoffs/library-portability.md` and enriched for the wrap-up skill's stable handoff contract: canonical links, separate confirmed-defect and open-unknown lists, return conditions, and explicit non-authorization. The closure message above is unchanged. Git history retains the original location.
