# Contributing to PristinePage

PristinePage is a native, offline Android document and photo scanner. Contributions are welcome, but every contribution must be reviewed and must satisfy the contributor license process before it is merged.

## Read this first

Read [CLA.md](CLA.md) before you submit a contribution. The CLA is a Contributor License and Assignment Agreement. It assigns copyright and related rights in your contributions to the Maintainer and gives the Maintainer the right to use, modify, distribute, and relicense those contributions under any license terms. You retain the right to be credited as the author. The Project's current license remains AGPL-3.0; the CLA is a separate inbound agreement and does not replace the Project's outbound license.

The Maintainer is Stephen Karl Larroque (GitHub: `LRQ3000`), founding author and maintainer of the PristinePage project.

The CLA is version 1.0 and is governed by the laws of France, with the competent courts of France having exclusive jurisdiction.

## Contributor workflow

1. Discuss non-trivial changes in an issue before investing in a large implementation. Small fixes and documentation corrections may go directly to a pull request.
2. Fork the repository and create a focused branch from the current `main`. Do not include unrelated refactors, generated build output, private data, or third-party assets without clearance.
3. Make the smallest coherent change. Add or update tests and documentation where the change affects behavior, contracts, or user-facing text. User-facing application text and accessibility labels are written in idiomatic English.
4. Run the relevant checks locally and record the exact commands and results in the pull request. Do not claim a check passed if you did not run it.
5. Commit with clear, focused messages. Keep generated build outputs, local paths, credentials, private photographs, and local evidence out of the repository.
6. Open a pull request against `main`. Describe the problem, the approach, the tests run, the limits of the evidence, and any third-party material.
7. Post the exact acceptance phrase in the pull request discussion before requesting merge. The automated check will not pass until every required contributor has accepted.
8. Respond to review. A maintainer may ask for changes, additional tests, provenance records, or a corporate addendum.

## The CLA requirement

Every contributor must accept [CLA.md](CLA.md) before a contribution is merged. The acceptance is an affirmative signature, not an implied agreement from opening a pull request or submitting code.

Post the following exact phrase as a single line in the pull request discussion, using the GitHub account that authors the contribution:

```text
I have read and agree to the PristinePage Contributor License Agreement (CLA.md, version 1.0) and I assign my copyright and related rights in my contributions to Stephen Karl Larroque (GitHub: LRQ3000) as described in that agreement.
```

Paste the phrase as plain text. Do not add a quote marker, backticks, or extra words to the phrase line. The check matches the whole line exactly, so a changed word, punctuation mark, or version number will not count.

The automated check covers the pull request author and the authors of the pull request's Git commits whose GitHub accounts are linked. Co-authors named only in commit trailers, pair contributors, and authors with unlinked commit email addresses must be identified in the pull request and must accept the CLA as well; the maintainer must verify those acceptances manually. If a commit author is not linked to a GitHub account, amend the commit to use an email linked to the contributor's GitHub account, or ask the maintainer to verify the acceptance and record it before any administrative bypass.

Acceptance is recorded in the pull request's comment thread. The authoritative record is the acceptance comment itself: its author, body, timestamp, comment ID, and URL. The workflow reads the comment through the GitHub API and publishes a commit status. The comment thread is the signature store; there is no separate signature branch, database, or file. Maintainers must not delete or minimize acceptance comments before merge, and should preserve the comment ID and URL in the merge or release record. If an acceptance comment is edited or deleted, the workflow re-evaluates the pull request and may withdraw the passing status.

The workflow does not check out or execute pull request code. It runs from the base repository on `pull_request_target` and `issue_comment` events. Its permissions are read-only for repository contents and pull requests, with `issues: write` to maintain one prompt comment and `statuses: write` to publish the required commit status. It uses the automatic `GITHUB_TOKEN`; no personal access token or repository secret is required. The only action used is pinned to an exact commit, not a floating tag.

The workflow publishes the commit status `CLA / contributor agreement` on the pull request's head commit. The repository must require that status before merge in branch protection or a repository ruleset. The workflow alone cannot prevent a merge. The workflow takes effect only after this file is merged to the default branch; the pull request that introduces it cannot be gated by it, so the maintainer must merge that process change under the existing review rules and then enable the required status. Repository administrators can bypass required checks; they must not do so without a recorded legal acceptance of the CLA.

## Corporate contributors

If you contribute in the course of your employment or on behalf of a company, partnership, non-profit, government body, or other legal entity, the entity must accept the CLA through an authorized representative and execute the Corporate Contributor Addendum in [Exhibit A of CLA.md](CLA.md#exhibit-a--corporate-contributor-addendum).

The individual contributor must also confirm that they are authorized to submit the contribution on the entity's behalf. State the entity's legal name and the authorized signatory's GitHub handle in the pull request, and provide the completed addendum through the contact method agreed with the maintainer. Do not claim to represent an entity without authority. Until the addendum is received and verified, the contribution is not accepted for merge.

The automated check verifies individual acceptance comments. It does not verify corporate authority, signature, or entity status. A maintainer must review the addendum separately. If your employer owns the work, obtain written permission before submitting it.

## Credit policy

You retain the right to be credited as the author of your contribution. The project will use reasonable efforts to preserve your preferred name in the source distribution, an AUTHORS or credits file, or release materials for distributions that include your contribution. A general attribution file may be used.

State the credit name you want in the pull request. If you do not state one, the maintainer may use your GitHub display name or login. Do not add another person's name or affiliation without their consent. The maintainer may correct attribution for accuracy or remove credit where required by law or where it is not reasonably practicable, and will include the credit in documentation or release notes where practicable.

The credit right does not give you the right to approve, control, or withdraw your contribution or any derivative work, and it does not require attribution in every copy or in third-party distributions that the maintainer does not control.

## Third-party material and provenance

Identify any third-party code, documentation, data, image, model, font, or other material in your pull request, including its origin, version, license, and any modifications. Do not submit material that conflicts with the Project's license at the time of submission or with the rights granted in the CLA. Update [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) when the change introduces or modifies a third-party notice.

Do not copy proprietary code, assets, model weights, or datasets. A public repository or download URL does not by itself grant permission to redistribute. Do not include confidential information, personal data, private photographs, credentials, or local evidence in a contribution.

## Pull request checklist

Use the pull request template and review the full checklist below before requesting merge.

- [ ] I have read [CLA.md](CLA.md) and posted the exact acceptance phrase as a single plain-text line in this pull request.
- [ ] I am the author of the contribution, or I have authority to submit it and to make the assignment.
- [ ] I have disclosed any employer, client, or third-party interest that affects the contribution.
- [ ] All co-authors, pair contributors, and other contributors are identified, and each has accepted the CLA or has been verified by the maintainer.
- [ ] Any third-party material is identified with its source, version, license, and modifications, and its inclusion is compatible with the Project's license and the CLA.
- [ ] I have not included confidential information, personal data, private photographs, credentials, or unlicensed assets.
- [ ] The pull request targets `main`, has a focused scope, and does not include unrelated changes or generated build output.
- [ ] I have added or updated tests and documentation where the change requires them.
- [ ] I have run the relevant checks and recorded the commands and results in the pull request.
- [ ] I have stated the credit name I want, and I consent to the credit policy above.
- [ ] If I am contributing for a legal entity, I have provided the Corporate Contributor Addendum and the authorized signatory's details.

## Security reports

Do not open a public issue containing exploit details, private data, or a working attack against a user. Use GitHub's private vulnerability reporting for this repository if it is available, or contact the maintainer through GitHub `@LRQ3000` to agree on a private channel. Ordinary bugs and hardening proposals that do not contain sensitive details may be reported publicly.

## Questions

Open an issue for process questions that do not contain sensitive information, or contact the maintainer through GitHub `@LRQ3000`.
