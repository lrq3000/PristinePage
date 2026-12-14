# Repair D0 — private draft core handoff

## Verdict

**ACCEPT for the private-component boundary only.** This does not accept the Repair pipeline. The review recorded **0 Critical, 4 Important, and 6 Minor** findings. The reviewed candidate is `13ce8c03f10360a6e294f985d13596963d302896`, with sole parent `3ebf425d238ac54d48363720ab5fe30ac85b39ea`. The test-only follow-up is `b21b97f7243f6b1b970023be65ab05a53519d720`, directly atop the reviewed candidate. It changes no production bytes.

The reviewer reproduced the candidate and the five file SHA-256 digests and Git blob IDs, and verified the retained GREEN XMLs and logs: `RepairRasterTest` **5/5** and `RepairDraftTest` **3/3** on the reviewed candidate. No fresh Gradle run was allowed for the review. Those pre-mutation GREEN results are verified evidence for the committed candidate, not runs executed by the reviewer or during this handoff.

| Candidate file | Git blob | File SHA-256 |
|---|---|---|
| `app/src/main/kotlin/app/pristinepage/editor/repair/RepairDraft.kt` | `1ca25d33d2e1367f2940c136d7e4079f8667eb9c` | `43d9ca2c2823cf94f9398ea7bb82da11ffcfb1f7901cdf2b3f080b69064515e0` |
| `app/src/test/kotlin/app/pristinepage/editor/repair/RepairDraftTest.kt` | `7dc92f76e0f1d79457a6ce36c73f0b1295cbc030` | `9ab96a22b18f7090325181cb8720da37026e7dd73153f04cf107d7a6d835b163` |
| `image-android/src/main/kotlin/app/pristinepage/image/repair/RepairComposite.kt` | `f739e0cf3a044abec64d434ab9cc616ecfead4f7` | `fd4b4fc2d4c065c6b31174f835f12f9a81e18a8fceefabd13ede4b6c5760c0d3` |
| `image-android/src/main/kotlin/app/pristinepage/image/repair/RepairRaster.kt` | `9b6aaf73a34e905330df1e77068d6e00f8261764` | `89a6861a923e9bcb9b21dc435ae3f1c85026c810ef140f7c441cba0238d7d3e9` |
| `image-android/src/test/kotlin/app/pristinepage/image/repair/RepairRasterTest.kt` | `867c735128938f5f8a8dda4bdd1991933c5d25e9` | `409b267c3ded4b8d879c653ccc61d2777bb8588a41705e056ab961f26b0564a1` |

## Review conditions

- **I1 — Closed:** Byte-exact composition needed a selection with both a non-zero prefix and a non-zero suffix. The interior-selection witness and its runtime mutation result close this condition.
- **I2 — D1 obligation:** The caller must stage the output, verify it before acceptance, and discard the stage on any exception. A compositor refusal is not atomic on its output stream; the stage may contain partial bytes.
- **I3 — D2 entry condition:** The controller must derive the need for scan review from the media before D2 relies on the draft gate. The D0 state machine enforces the supplied review requirement; it does not classify the media.
- **I4 — Decoder obligation:** Explicitly map corrupt decoded dimensions that make `PixelSize` throw to a controlled refusal before downstream code relies on the result.

## Interior witness and runtime mutation

`interiorSelectionPreservesBothExteriorSpans` uses a synthetic **5 × 4 RGB8** raster and `RectPx(1,1,2,2)`. The test contains a literal 60-byte expected array, including both exterior spans of each affected row. Its independently computed SHA-256 is `092f480379fc6a8fbd513b49e3ab50a0b4875948ece5eac8644c66f1f18e31f5`.

The temporary `RepairComposite` mutation changed only the trailing copy to `transferRepairBytes(input, null, suffix, buffer)`. The code compiled and the witness failed at runtime with **60 bytes expected, 48 actual**. The first mismatch was at byte 24: expected `24`, got `30`. Gradle and the terminal wrapper returned exit 1, with five image tests passing and one intended failure.

| Run | Evidence | XML SHA-256 |
|---|---|---|
| Image before mutation | Exit 0; 6/6 | `856754cecb1448ee0fd5fca9e7eabd91c1ef19ccfc91b786158b69c66134b65b` |
| App before mutation | Exit 0; 3/3 | `7102d983e6dcf9a6b9fb61ccc7a5a969c713a0620146e0291d8771d596b46fd0` |
| Image with null sink | Exit 1; five passed, one intended runtime failure | `1ad2c4081e9409d1dbf13b32ee26c84ba4bfb72c0569f1dae41b6e127dc26266` |
| Image after restore | Exit 0; 6/6 | `36e7860057377d20afbdf087a113ac64f94b66c905b1e3e0d02ac43b3682a2c2` |
| App after restore | Exit 0; `UP-TO-DATE`; reused the pre-mutation 3/3 | `7102d983e6dcf9a6b9fb61ccc7a5a969c713a0620146e0291d8771d596b46fd0` |

`RepairComposite.kt` was restored to Git blob `f739e0cf3a044abec64d434ab9cc616ecfead4f7` and SHA-256 `fd4b4fc2d4c065c6b31174f835f12f9a81e18a8fceefabd13ede4b6c5760c0d3`. All production files match `13ce8c03` byte for byte. The coordinator accepted the pre-mutation app 3/3 as evidence for unchanged app-module inputs. The app suite was not freshly re-executed after restore. The private release receipt, SHA-256 `eb41da598abdbff16545c81afe4578b164027920ca65e672251fc2ded1015f6e`, records release at `2026-12-12T21:24:38.360950Z`, retirement of the private stage, preservation of the primary source, and zero remaining build writers.

## Evidence limits

This witness closes the runtime-RED gap only for the trailing exterior-byte rule; it does not cover every composition edge. No provider, model, UI, or device work was performed. There is no D1 or D2 acceptance and no performance, quality, or persistence evidence. Staging atomicity and derivation of the scan-review requirement remain D1 and D2 obligations, respectively.
