# T-10 visible page commands and batch cold readback - handoff

Date: 2026-12-09. Branch: `feat/t10-multipage-command-ui`. Base: `main` `93cea8b8f7476e1419764423930ace686cd3be05` (0.16.0, code 34). Tips: `523cd666` (feature slice), `2437d0a2` and `1893af0f` (test-oracle corrections), `08030a94` (review corrections), `ee42122f` (evidence docs), with a whitespace-only `1706bc86` reverted at `08be0754` so the app and test source remain byte-identical to the device candidate. The exact device candidate is `08030a94`; the application APK is 255,573,217 bytes, SHA-256 `02979d6f2567202509ca5acf35442f0b22073427fb830de4976e6a463e4c3fd2`; the test APK is 5,377,834 bytes, SHA-256 `d314fbb0869874fa352db9db9ecca62375ea0aa9963556af7b008e9ef6554acb`.

## Scope and verdict

**T-10's only open row is closed for feature validation on one LDPlayer API 28 guest.** The album grid now exposes an ordinary per-page overflow with Duplicate page, Move earlier, Move later and Remove page. Removal asks for confirmation; every confirmed command offers its repository Undo at the exact revision it produced; a stale command asks for an album refresh instead of overwriting newer work. The batch Done cold readback was also completed: a synthetic four-page album was saved through the real batch UI, the application process was force-stopped, and a new process read the same rotations and appearance values from the durable recipes and showed them in the batch grid.

This is not release acceptance. It does not establish physical-device behavior, performance, TalkBack or long-press interaction, Selected-folder hiding on a device, process death during the batch write, the flat five-acquisition diagnostic, or signing, rights and publication.

Receipt: [T-10 device receipt](../../../validation/ui/t10-page-commands-receipt.md). Raw device transcripts, logs and shutdown evidence are retained in the project's local evidence store, not in Git.

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| T10-J1 | Album grid -> page 2 overflow -> Duplicate page | Copy appears immediately after its source, shares the immutable source, original IDs unchanged elsewhere | Journey case 1; durable catalog and source hash | Device pass |
| T10-J2 | Overflow -> Move earlier -> Undo | Two adjacent stable page IDs swap; Undo restores the original order and consumes the notice | Journey case 1; durable order | Device pass |
| T10-J3 | Overflow -> Remove page -> Keep page | No write, no revision change, original page and bytes intact | Journey case 1; durable catalog | Device pass |
| T10-J4 | Overflow -> Remove page -> Remove page -> Undo | Survivors compact; Undo restores the exact removed page ID at its position | Journey case 1; durable order and bytes | Device pass |
| T10-J5 | Another writer renames the album, then a page command | Refresh state, no overwrite, command succeeds after refresh | Journey case 2 | Device pass |
| T10-J6 | Batch selection -> rotations and two Looks -> Done -> force-stop -> new process | Saved recipes and visible batch values survive a new process | Batch phase one + cold readback | Device pass |
| T10-J7 | All command and batch journeys | Original source bytes unchanged | Per-page source hash after each journey | Device pass |
| T10-J8 | Selected-folder album | Overflow absent because no page-membership writer exists | Code gate only | Not run on device |
| T10-J9 | New overflow with large text, TalkBack, long-press selection | Reachable labelled 48 dp control; page open and long-press still work | Code inspection only | Not run |

## Confirmed defects and open unknowns

Confirmed defects after the review corrections: none identified. The review's Important state defect (a storage-boundary failure left the next confirmed command looking unconfirmed) is fixed at `08030a94` and covered by a host regression; the two evidence-gate defects (wrong fixture authority, degrees versus quarter-turns) are fixed at `2437d0a2` and `1893af0f`.

Open unknowns, each with a return trigger:

- Selected-folder overflow absence: verified by code inspection only; the gate composes `!selectedFolder` with a real activation and the screen-idle flags. Add a screen-level or device Selected case if that gate or the command callbacks change. Cost: one short UI check.
- TalkBack, large-font and long-press interaction with the overlay: run one accessibility journey before accessibility acceptance (T-12 or the owning feature gate). Cost: one device batch.
- Physical performance, API 26/27 and camera surfaces: outside this row and covered by the separate release gates.
- Process death during a batch save (before Done returns): not exercised; the post-relaunch readback starts after a confirmed Done. Return if the batch writer changes.
- Saved-batch Undo across a new process: not promised by the batch contract; the token is session-scoped.
- The remove-Undo UI wait checks that the visible page list has four entries; the exact visible IDs are asserted in the durable catalog. A UI-ID equality assertion would strengthen the oracle without changing the observed behavior.
- APK packaging is not byte-reproducible on this host, and the two tested APKs were overwritten by later rebuilds instead of being retained. The app and test sources at the tip are byte-identical to the device candidate; the recorded hashes identify the tested build. Retain exact APKs in a digest-addressed store before any future device batch and treat any post-run source change as requiring a new run.
- The runner's full-worktree dirty check is a post-run provenance improvement; the executed run's source commit and APK hashes remain exact.

## Progress line

`L6 complete -> T-10 row closed / agreed target met | journeys working: duplicate, move+Undo, remove+confirm+Undo, stale-command refresh, batch Done cold readback, originals unchanged | issues found: one product state defect and two test-oracle defects | fixed and verified: product fix host 16/16 and app 431/431, exact device journey and cold readback pass | unresolved: accessibility/Selected device checks [deferred]; physical and release gates [separate] | evidence: one API 28 LDPlayer guest, exact APK hashes above; budget used: one device batch after environment recovery | next: T-05 camera witness or T-11 PDF, decided by the lead`

## Version

The slice adds a user-facing capability. The chronological SemVer recommendation is **0.17.0** with Android version code **35**. No dependency, schema or migration changed.
