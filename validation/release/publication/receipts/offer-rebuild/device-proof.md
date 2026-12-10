# PristinePage 0.19.0 substituted-offer device proof

Date: 2026-12-10
Guest: `agent-pristinepage-batch-94ebea5ddec3`, index 1, serial `emulator-5556`, API 28
Generation: `6895f565-9436-4e9a-a795-65cc02239017`
Build commit: `e99ad9468ec94def8e6a6416a4af8801bb288aba`; offered source: `9b2f598fd2550eb44d105da1a4498b1d448b52f2`

## Installed artifact

Signed APK: `dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk`
Bytes: 303,553,679; SHA-256: `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89`

The prior package was uninstalled; the rebuilt APK was installed clean. The installed base
`/data/app/app.pristinepage-9a7vRDe_56vH4YBXE_O6gw==/base.apk` was 303,553,679 bytes with SHA-256
`c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89`, matching the retained signed APK. The package is
`app.pristinepage`, versionName 0.19.0, versionCode
38, and not debuggable: `run-as: package not debuggable: app.pristinepage`.

## Launch

First launch: 874 ms (`launch-first.txt` in the ignored evidence store). After force-stop
and relaunch: 564 ms. After applying UVDoc and relaunching: 514 ms.

## Journey

1. Clean install and launch; Home showed the private library and the empty-library state.
2. Imported synthetic `pp-019-proof.jpg` (640x480) through the system Files picker.
3. Review pages, finish importing, skip perspective (whole-image confirmation), rotation
   next, Correction: selected Neural illumination (candidate) at Medium; UI showed
   "Neural illumination selected at Medium strength." Saved album
   `pristinepage_2026-12-10_04-25-13` with one page.
4. Force-stopped and relaunched; reopened page 1 and observed
   "Requested page preview: Neural medium", proving the GC recipe persisted.
5. Exported the album as JPEG (Standard size, Maximum quality); UI showed
   "The destination copy was saved and verified." Pulled the destination copy:
   `pristinepage_2026-12-10_04-25-13_1.jpg`, 54,783 bytes, SHA-256 `a1161610fbe2475bbb7a1c55d4dba11830388c112ac35093b267d6a1f2aea984`,
   640x480.
6. Added page 2 from the synthetic image, saved it, opened page 2, selected
   "Neural curved correction" in the crop tool and observed
   "Selected: Neural curved correction (UVDoc)"; applied, force-stopped, relaunched,
   reopened page 2 and the UVDoc selection was still displayed.
7. Added page 3 from synthetic `pp-perspective.jpg`, opened Perspective, used
   "Detect page (neural)", accepted "Use these corners", advanced through rotation and
   correction, saved the album with three pages, and reopened page 3 ("Page 3 of 3").
8. The retained app-only logcat is 63,541 bytes; the proof summary recorded 63,169 at capture and the retained file received a later append. Counts: 0 `private_store_open_failed`, 0 `library-failed`, 0 `atelier-save RESOURCE_LIMIT`, 0 `FATAL EXCEPTION`, and 5 `OrtSession_run` entries. The installed package's network permission matches were 0.

Raw UI dumps, screenshots, logcat and the exported JPEG are retained in the ignored
`.local-evidence/release-0.19.0-substituted/` store; the committed receipt records the
observed states and hashes.

## Shutdown and limits

The guest was stopped and released after the proof: `isrunning=stop`, both original
processes exited, and the final allocator record is stopped-released with evidence saved
and shutdown verified. The launch-time `claim.json` snapshot retains
`evidence_saved:false` and `shutdown_verified:false` by design; the pre-release
`shutdown.json` records the verified process exits and `usageReleased:false` because the
usage release write follows that receipt. The separate final allocator record
(`allocator-final.json` in the ignored evidence store) records `owner:null`,
`state:stopped-released`, `evidence_saved:true`, `shutdown_verified:true`,
`stopped:2026-12-10T03:35:27Z` and `reservedKiB:0`. The guest disk was retained; no
remove was performed.

The proof is one synthetic page set on one warm LDPlayer API 28 emulator. The GC proof is
the provider/UI gate plus a persisted Neural medium recipe; UVDoc is selection plus a
persisted recipe; DocQuad is four-corner detection and an accepted/saved frame. None is a
representative-page fidelity, quality, physical-performance, thermal, OEM, API 26/27
export, PNG or release-quality result. No physical device was used.
