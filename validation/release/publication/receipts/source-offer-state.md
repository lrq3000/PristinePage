# Source offer state - 0.19.0 pre-substitution build

Historical record for the accepted `9b2f598f` build. The integrated rebuilt artifact supersedes this offer with the 1,516-byte / `26825b02…` offer in [`offer-rebuild/`](offer-rebuild/).

Source path: app/src/main/assets/notices/SOURCE-OFFER.txt
Source bytes: 1860
Source SHA-256: e1319c9ca12ceffb63eba95ea57b282bd796001ebec59a3f2719785d1c150184
Packaged path: assets/notices/SOURCE-OFFER.txt
Packaged AAB bytes/hash: 1860 / e1319c9ca12ceffb63eba95ea57b282bd796001ebec59a3f2719785d1c150184 (base/assets/notices/SOURCE-OFFER.txt)
Packaged APK bytes/hash: 1860 / e1319c9ca12ceffb63eba95ea57b282bd796001ebec59a3f2719785d1c150184 (assets/notices/SOURCE-OFFER.txt)

## Exact identities named by the offer

- Application license: GNU Affero General Public License version 3 (AGPL-3.0).
- Public repository: https://github.com/lrq3000/PristinePage
- Release candidate preparation branch: feat/release-models-signing
- Public sanitized main base: b8bcc94c4d40b4dbb4aecce655a13f42fde0352a
- Artifact/hash record location: validation/release/publication/RELEASE-IDENTITY.md

## Current artifact source

The 0.19.0 artifact was built from clean integration worktree HEAD 9b2f598f (integration/release-models-signing-clean). The packaged SOURCE-OFFER.txt does not name 9b2f598f or a final release tag; it still names the historical branch/base template. This is a template, not an upload-ready corresponding-source offer.

## Required substitution before upload

Before any store submission, the release owner must publish the exact final public commit (or the exact release patch series) and substitute that commit/tag in SOURCE-OFFER.txt. Because the offer is packaged in the application, the substitution requires a rebuild, re-sign, fresh artifact hashes and receipts, and a fresh release-boundary review before upload. The current AAB/APK are not upload-ready and no upload is authorized.
