# Public clone Git history guard

**Disabled since 5 December 2026.** The operator made the guard optional in the public-development clone and its linked worktrees. Source stays in `validation/git/`: [`public-pre-push`](public-pre-push), [`check_public_history.py`](check_public_history.py), [`verify_public_identity.py`](verify_public_identity.py), and [`test_public_history.py`](test_public_history.py). Git's default shared installation paths are `<common Git directory>/hooks/pre-push` and `<common Git directory>/hooks/check_public_history.py`. Both are absent in the disabled clone, with `core.hooksPath` unset. The original, unchanged installed files and their `SHA256SUMS` are retained locally under `<common Git directory>/hooks-disabled/public-history-guard-20261205/`. Use `git rev-parse --path-format=absolute --git-common-dir` to locate that directory from either checkout. A fresh clone does not install the guard automatically.

Public history must remain free of private data. Review all outgoing commits, including merge-side ancestry, and verify the exact destination and explicit refspec before every authorized public push. The guard is recommended as a second check. The public-development clone's repository-local GitHub noreply identity and `push.default=nothing` still apply.

## Run a one-off check without installing

From a reviewed checkout of the public clone, use the commands below (Git Bash on Windows; use `python3` if `python` is unavailable elsewhere). Substitute the exact outgoing commit for `HEAD` when reviewing a different candidate. The Python CLI checks commit content and paths; the last command exercises the full hook against a proposed `main` update, including commit identity and ref checks, without pushing. Use a reviewed copy of the tooling that the candidate cannot modify.

```sh
python -B validation/git/check_public_history.py HEAD
python -B validation/git/check_public_history.py --warn-only HEAD
tip=$(git rev-parse --verify 'HEAD^{commit}')
printf '%s %s %s %040d\n' "$tip" "$tip" refs/heads/main 0 |
  PRISTINEPAGE_PUBLIC_HISTORY_MODE=warn sh validation/git/public-pre-push origin unused
```

In block mode a finding or failed inspection yields exit 1. In warn-only mode it prints a warning to stderr and exits 0; a normal finding does not block a push. A failed prerequisite can stop inspection early. An empty warning stream means only that the checks that ran found nothing. The full hook checks raw author and committer email, archive/tag/deletion attempts and complete history. Its content pass walks all commits outside its pinned public tips, including merge-side commits, and inspects messages, changed paths and added lines for locally resolvable 7–40-digit commit citations, workstation home paths, unapproved email addresses and selected private artifact paths. Unresolved hex strings are left to review. Diagnostics omit suspect values. Automated matching can miss secrets, personal information, external private links, metadata in opaque files and references absent from the local object database.

## Re-enable the shared hook on demand

Run this from the root of a **reviewed checkout** using POSIX shell or Git Bash. It uses the default shared hook locations and refuses existing files or an alternate hook path. The helper is installed before Git's entry point. The hook needs LF line endings and an executable bit on Unix; Python 3 must be on `PATH` (`python` on Windows, `python3` elsewhere). Coordinate with other users of the shared hooks directory before changing it.

```sh
(
  set -eu
  if git config --get-all core.hooksPath; then
    printf '%s\n' 'Resolve the existing core.hooksPath before installing.' >&2
    exit 1
  fi
  hooks=$(git rev-parse --path-format=absolute --git-path hooks)
  mkdir -p "$hooks"
  for file in "$hooks/pre-push" "$hooks/check_public_history.py"; do
    if [ -e "$file" ] || [ -L "$file" ]; then
      printf '%s\n' "Preserve the existing file before installing: $file" >&2
      exit 1
    fi
  done
  install -m 644 validation/git/check_public_history.py "$hooks/check_public_history.py"
  install -m 755 validation/git/public-pre-push "$hooks/pre-push"
)
```

A fresh install blocks by default. To make that installation warn-only across linked worktrees, run `git config --local pristinepage.publicHistoryMode warn`. To return to blocking, run `git config --local pristinepage.publicHistoryMode block`. For a single invocation, `PRISTINEPAGE_PUBLIC_HISTORY_MODE=warn` (or `block`) overrides Git configuration; an invalid nonempty mode is refused. Installing the hook is necessary for either mode to run automatically during a push.

Run `python -B validation/git/test_public_history.py --shell "<Git for Windows>/bin/bash.exe"` to exercise the tracked hook offline in both modes. After installation, run `PRISTINEPAGE_PUBLIC_HISTORY_MODE=block python -B validation/git/verify_public_identity.py --shell "<Git for Windows>/bin/bash.exe"` to verify the installed bytes and exercise blocking behavior against local `main` without pushing. Omit `--shell` on POSIX; `--candidate <commit>` selects a different exact tip for the installed verifier.

## Rollback

To turn the guard off again, verify the installed files match the reviewed pair, then move them to a new retained directory under `<common Git directory>/hooks-disabled/`. Move `pre-push` first, keep the dated original archive intact, and verify both installed files are absent and `git config --get-all core.hooksPath` returns no value. If you set a mode for this install, remove that setting with `git config --local --unset pristinepage.publicHistoryMode` and clear any environment override.

To restore the exact pre-disable **blocking** installation instead of installing the current source, verify the original archived files against `SHA256SUMS` and copy them to the same vacant hook paths, helper first, with the permissions above. Retain the archive. Its original hook predates warn-only mode; install the current reviewed pair to use warn-only.


## Reviewed commit-token path fragments

The broad 7–40 hex token matcher can match a directory-name fragment. The exact `aff55`/`23c` suffix in the retained release-models retirement-receipt path is a path fragment, not a commit citation. The final docs use `<receipt-id>`; the exact historical and integration-merge added lines are keyed in `REVIEWED_COMMIT_TOKEN_FALSE_POSITIVES`. A different line, path, commit or token does not inherit the exception.

## Troubleshooting: Kotlin labeled receivers flagged as email

The error `an email address needs destination approval` can be raised for a Kotlin expression such as `this@Outer` followed immediately by `.property`. The email matcher sees one address-shaped token; Kotlin interprets it as access to a property on the labeled receiver. The same text in a string literal, comment, path, or commit message does not establish that it is Kotlin code. Inspect the match in context before classifying it.

1. Inspect the outgoing commit diffs, including each merge parent’s incoming history, using the reviewed guard’s match rules. Record the commit, path, line digest and classification locally without printing or pasting unreviewed matches. A final-tree search can miss a match on a line that was later removed. Treat an ambiguous match as unapproved.
2. For new code, use an explicit local receiver variable or write `(this@Outer).property` so the email matcher never sees the combined token. For a confirmed false positive already present in exact history that must be retained, have a reviewer check the original added line and add one entry to `REVIEWED_EMAIL_FALSE_POSITIVES` in a trusted copy of the checker. Each entry binds the full introducing commit, repository-relative file path, SHA-256 of the exact added line (without the diff prefix or line ending), the exact matched token, and a reason. The candidate must not approve its own exception.
3. Keep real emails and ambiguous matches out of public history. Do not exempt all Kotlin files, all tokens beginning with `this@`, or an entire commit. The existing tests verify that the reviewed historical line passes, the same line in another commit is flagged, and address-like text in a Kotlin string is flagged. After independent review, run the tracked tests and the reviewed checker against the exact outgoing candidate. If the hook is installed, update the reviewed pair together and verify the installed bytes.

For the library portability checkpoint, an independent reviewer verified the four original added lines in `3e43ef598` and `35e5519c1` against their first parents, including their byte digests, exact tokens and enclosing Kotlin code. One line was removed later; the other three use explicit receiver parentheses in the merged tree. The exact historical exceptions retain the original commits without approving the same text in a new commit.

## Reviewed third-party license-email exceptions

The signed publication package adds unchanged Apache Commons NOTICE texts that carry upstream bzip2 and Aspell license credits. Two public upstream contact addresses appear in five exact added lines. Those lines are required third-party license bytes, not personal or private data, and must not be edited to satisfy the matcher. The exact `(commit, path, sha256(line))` keys for the squashed public source and the merge commit are in `REVIEWED_EMAIL_FALSE_POSITIVES`; neither entry exempts another line, another commit or another license file. The merge-side entries exist because the integration merge adds the same lines relative to its first parent.
