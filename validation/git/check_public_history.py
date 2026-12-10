"""Flag likely private material in PristinePage's outgoing Git history."""

import argparse
import hashlib
import re
import subprocess
import sys


# These exact tips were verified on the public remote. A local tracking ref, a
# proposed push target, or a ref advertised by a different remote is not proof.
PUBLIC_TIPS = ("19b638b9d051fecbb6e44aa83d8f792250f4945b", "2909e007c68580591bd03916e95cb45d1ff37ef9", "e5bcef8a9a9b379ea29f0684d5883e5a24b3b958")
PUBLIC_EMAILS = {b"1118942+lrq3000@users.noreply.github.com"}
# Exact pre-noreply UVDoc branch commits retained at refs/archive/uvdoc-curved-correction-pre-noreply.
# The operator approved the GitHub noreply metadata rewrite; the trees, messages and dates were
# verified identical, and public documentation may cite these reviewed historical originals.
REVIEWED_HISTORICAL_COMMITS = {
    "8e11d97f191e273aeff6ed148e0bc8f30c587378",
    "7b5ec659cd84b3f3a5f263ed071d27e51b10d3ff",
    "df89ef05f2e0f8fcfde51cf41905ff7c9f4c5cf1",
    "81ac37a4b9d13fbaa0440694e8d5ca28f5c1e979",
    "6dd0bec8c1773d30d2419cb667ce9e3f5d3de8ff",
    "ee86b76b632878ec3a34458bea34d99145fd0282",
    "b3778ef58918db44f8a0fb47f72260551ffe3362",
    "7466bb1b21fdedc2c85ef8356328da0d82714747",
    "dddc7ad40245e770a0fc2feecb6bec95e1cfca12",
    "2641af40549e8d8fc5f8c6258f839916e02a0f28",
    "bf2d1d27ec2321672be4601ab23fb415e9c825e5",
    "128ae48857b6c78a72c94123a46a279c23bd8cec",
    "7c77d70e5b49487cc86fcdab588fd4966a5e5db1",
    "9a9256b75b2979a4f2cb0043fbd08f8e928a0738",
    # Exact pre-hardening curve/DocQuad integration originals retained only in
    # local refs (integration/neural-curves-sync-local and related branches).
    # They are not pushed; their final tree is byte-identical to the hardened
    # public branch, and public documentation may cite them as provenance.
    "f93313d27245941217cfc55f44bc6d4a5cf0c53f",
    "c945804a11af131b065efdc68fb1d18e16ec0da4",
    "effdd5d1b91255d7b73e18a9ff1ce00336f6fe0f",
    "76c2332c049a80ba00657d9b34a20aa7bc7676f3",
    "f85946a0f653412280c15449f853e0c0816087b4",
}
EMAIL = re.compile(rb"(?<![\w.+-])[\w.+-]+@(?:[\w-]+\.)+[a-z][a-z0-9-]*", re.I)
# Trusted exact-diff exceptions, not an allowlist supplied by the candidate. This historical line compares a Kotlin labeled receiver's property, not a mailbox.
REVIEWED_EMAIL_FALSE_POSITIVES = {
    ("51b972d7c69494f7be2b92448bedababebcda319",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrApplicationTest.kt",
     "7b0b3a981d05d4e0c56a4b697836f3af18ac586f26e72795272bf5afa727060e"):
        b"this@" + b"SavedOcrApplicationTest.target",
    # The fixture reads its enclosing test's baseline, then calls copy; the email regex consumes both property names.
    ("3e43ef5984f61ff2aee83c9cde38043ce27cf741",
     b"data/src/test/kotlin/app/pristinepage/data/LocalLibraryMergeCommitTest.kt",
     "4ee919e6c8f55884bad60a37dba11835238887452fdc9fb7a8a0b4f1d2b6b5aa"):
        b"this@" + b"LocalLibraryMergeCommitTest.baseline.copy",
    # The branch merge test reads the enclosing fixture's candidate through a labeled receiver, not a mailbox.
    ("fd0ed7eea36814b02a046c793efbe41cc5a755c6",
     b"data/src/test/kotlin/app/pristinepage/data/LocalLibraryMergeCommitTest.kt",
     "4d24c556c77c8abb1af5716011ebb2bf9e3ed65ca5ab064dd61ace04e38395b2"):
        b"this" + b"@" + b"LocalLibraryMergeCommitTest.candidate",
    # These three fixtures refer to their enclosing test's activation property.
    ("35e5519c1ca84ad95f8e46771bf108442311bbd0",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrAppSignalsTest.kt",
     "168e28b3c1eb9bc3657f2c81610549036965ce659663918b225568677132b73d"):
        b"this@" + b"SavedOcrAppSignalsTest.activation",
    ("35e5519c1ca84ad95f8e46771bf108442311bbd0",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrApplicationTest.kt",
     "d0884d92779b28ca8f41e6545aef965a9c224381585559f1abcf878773690a1d"):
        b"this@" + b"SavedOcrApplicationTest.activation",
    ("35e5519c1ca84ad95f8e46771bf108442311bbd0",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrApplicationTest.kt",
     "6b9369d228e6bc535777cdf23357fe744b57c63b3f021ff1e663b9727eff12ac"):
        b"this@" + b"SavedOcrApplicationTest.activation",
    # The anonymous QualifiedSession reads the enclosing Fixture's LibraryActivation.
    ("b3e1c79e6a73b036c18df3557b957a9e63ccc0c1",
     b"app/src/test/kotlin/app/pristinepage/editor/BatchEditViewModelTest.kt",
     "c006ee41deab1ef9cb2ed65aff6c5171e21caa6d31efee7b9088e5be1c389614"):
        b"this@" + b"Fixture.activation",
    # Each merge adds the same enclosing-fixture property access relative to its first parent.
    ("8b1456448dcbb173ef364ab2196065dee9f8ec7a",
     b"app/src/test/kotlin/app/pristinepage/editor/BatchEditViewModelTest.kt",
     "c006ee41deab1ef9cb2ed65aff6c5171e21caa6d31efee7b9088e5be1c389614"):
        b"this@" + b"Fixture.activation",
    ("27d3219e4951797dfdad6fe31c101d2f99520032",
     b"app/src/test/kotlin/app/pristinepage/editor/BatchEditViewModelTest.kt",
     "c006ee41deab1ef9cb2ed65aff6c5171e21caa6d31efee7b9088e5be1c389614"):
        b"this@" + b"Fixture.activation",
    # The batch truthfulness tests read the enclosing fixture's document and page
    # through a labeled receiver; the parameter names shadow the fields, so the
    # regex consumes the dotted property name. The merge adds the same two lines
    # relative to its first parent.
    ("75cefb96c75b8a3d3bfade398f7c8a45ec26d1a4",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrSchedulingTest.kt",
     "68a3515d4257c9b722b59b8db25989f9b152bdeefeef7ac7c76161e11c30f0fc"):
        b"this@" + b"SavedOcrSchedulingTest.document",
    ("75cefb96c75b8a3d3bfade398f7c8a45ec26d1a4",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrSchedulingTest.kt",
     "e31547e90b861521714e34b5ab19bdac2b5962a85d211df0c5efbea58a7d64e5"):
        b"this@" + b"SavedOcrSchedulingTest.page",
    ("6e9d7f0b1e19a94a1d3a6771fcd20770f529589f",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrSchedulingTest.kt",
     "68a3515d4257c9b722b59b8db25989f9b152bdeefeef7ac7c76161e11c30f0fc"):
        b"this@" + b"SavedOcrSchedulingTest.document",
    ("6e9d7f0b1e19a94a1d3a6771fcd20770f529589f",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrSchedulingTest.kt",
     "e31547e90b861521714e34b5ab19bdac2b5962a85d211df0c5efbea58a7d64e5"):
        b"this@" + b"SavedOcrSchedulingTest.page",
    # The feature branch's main-synchronization merge re-adds the same two lines
    # relative to its own first parent.
    ("40633216490ba2c8d361fd6fef538c0857d34834",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrSchedulingTest.kt",
     "68a3515d4257c9b722b59b8db25989f9b152bdeefeef7ac7c76161e11c30f0fc"):
        b"this@" + b"SavedOcrSchedulingTest.document",
    ("40633216490ba2c8d361fd6fef538c0857d34834",
     b"app/src/test/kotlin/app/pristinepage/ocr/SavedOcrSchedulingTest.kt",
     "e31547e90b861521714e34b5ab19bdac2b5962a85d211df0c5efbea58a7d64e5"):
        b"this@" + b"SavedOcrSchedulingTest.page",
    # The publication notice bundle reproduces unchanged third-party license
    # credits, including the upstream bzip2 and Aspell contact lines inside the
    # Apache Commons NOTICE texts. They are public license addresses on exact
    # imported lines, not private data, and the license bytes must not be edited.
    # Entries bind the squashed public source and the merge commit that adds the
    # same lines relative to main.
    ("00819e6db993bf6aeb9b4637fa86d1990750cc5f",
     b"app/src/main/assets/notices/dependency-texts/sha256-0e529f7dd092a0c4675485e14c3f79b0c2855fc84830a5b2d79564ba89f71ee6.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("00819e6db993bf6aeb9b4637fa86d1990750cc5f",
     b"app/src/main/assets/notices/dependency-texts/sha256-4b23560a504770a90d629fd835f4a2b70d775f8364a20c74b96392feeb6ae043.txt",
     "74afb4c1d35aeafd9553353189b0e2189f5dd5f9442a117af0b42f417c85076d"):
        b"jseward" + b"@" + b"acm.org",
    ("00819e6db993bf6aeb9b4637fa86d1990750cc5f",
     b"app/src/main/assets/notices/dependency-texts/sha256-791061c250425012443de2ebb80cfa6b4e7362bd3711a07f6d812bbfc0e43bd7.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("00819e6db993bf6aeb9b4637fa86d1990750cc5f",
     b"app/src/main/assets/notices/dependency-texts/sha256-8fd9818130aa4f195e6d12ab38143d75d8736ac168f572efa0db6d1beafcd682.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("00819e6db993bf6aeb9b4637fa86d1990750cc5f",
     b"app/src/main/assets/notices/dependency-texts/sha256-bcb83645cb4d1a46e551f21a53477b3f8b7518471480e1b6afe04a5f9fc3af80.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("a56c067c29f798deb66c1009af1dc10d466a99e1",
     b"app/src/main/assets/notices/dependency-texts/sha256-0e529f7dd092a0c4675485e14c3f79b0c2855fc84830a5b2d79564ba89f71ee6.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("a56c067c29f798deb66c1009af1dc10d466a99e1",
     b"app/src/main/assets/notices/dependency-texts/sha256-4b23560a504770a90d629fd835f4a2b70d775f8364a20c74b96392feeb6ae043.txt",
     "74afb4c1d35aeafd9553353189b0e2189f5dd5f9442a117af0b42f417c85076d"):
        b"jseward" + b"@" + b"acm.org",
    ("a56c067c29f798deb66c1009af1dc10d466a99e1",
     b"app/src/main/assets/notices/dependency-texts/sha256-791061c250425012443de2ebb80cfa6b4e7362bd3711a07f6d812bbfc0e43bd7.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("a56c067c29f798deb66c1009af1dc10d466a99e1",
     b"app/src/main/assets/notices/dependency-texts/sha256-8fd9818130aa4f195e6d12ab38143d75d8736ac168f572efa0db6d1beafcd682.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("a56c067c29f798deb66c1009af1dc10d466a99e1",
     b"app/src/main/assets/notices/dependency-texts/sha256-bcb83645cb4d1a46e551f21a53477b3f8b7518471480e1b6afe04a5f9fc3af80.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    # The API 26/27 feature branch's main-sync merge re-adds the same public
    # license lines relative to its first parent. The bytes are unchanged.
    ("46faffdcd0fc70daea704952fb265727d6151b55",
     b"app/src/main/assets/notices/dependency-texts/sha256-0e529f7dd092a0c4675485e14c3f79b0c2855fc84830a5b2d79564ba89f71ee6.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("46faffdcd0fc70daea704952fb265727d6151b55",
     b"app/src/main/assets/notices/dependency-texts/sha256-4b23560a504770a90d629fd835f4a2b70d775f8364a20c74b96392feeb6ae043.txt",
     "74afb4c1d35aeafd9553353189b0e2189f5dd5f9442a117af0b42f417c85076d"):
        b"jseward" + b"@" + b"acm.org",
    ("46faffdcd0fc70daea704952fb265727d6151b55",
     b"app/src/main/assets/notices/dependency-texts/sha256-791061c250425012443de2ebb80cfa6b4e7362bd3711a07f6d812bbfc0e43bd7.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("46faffdcd0fc70daea704952fb265727d6151b55",
     b"app/src/main/assets/notices/dependency-texts/sha256-8fd9818130aa4f195e6d12ab38143d75d8736ac168f572efa0db6d1beafcd682.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
    ("46faffdcd0fc70daea704952fb265727d6151b55",
     b"app/src/main/assets/notices/dependency-texts/sha256-bcb83645cb4d1a46e551f21a53477b3f8b7518471480e1b6afe04a5f9fc3af80.txt",
     "7c98052339bd6c0b1f7deedc7bbad3612a474b0b62629d6c919f19c77f0deef8"):
        b"kevina" + b"@" + b"gnu.org",
}
REVIEWED_COMMIT_TOKEN_FALSE_POSITIVES = {
    # the eight-character receipt suffix is a suffix of the retained release-models retirement-receipt
    # directory name, not a commit citation. The final docs use <receipt-id>;
    # these exact historical/merge added lines were checked as path fragments.
    ("e3d68d601b2ddfd57021093dc1ec16c8a4d91ef1", b"docs/specs/TODO.md",
     "e5a930c1bae7dd19976eacc0598242d9ce81dc7a7cea301c0461a8ab08ed553e", b"aff55" + b"23c"),
    ("e3d68d601b2ddfd57021093dc1ec16c8a4d91ef1", b"docs/wrap-ups/handoffs/export-png-api26.md",
     "2c0db0b5dd74489be252e8e5a2dfcb46a88f71b9e3cc78bdd4cfc6fc698a9a4c", b"aff55" + b"23c"),
    ("e3d68d601b2ddfd57021093dc1ec16c8a4d91ef1", b"validation/ui/t11-png-api26-receipt.md",
     "e5813f04bfa4968d7e488cca40a56bdd743d5fd6b3f7ba5d1c8bb752a758d61c", b"aff55" + b"23c"),
    ("69596662bd4cde40ffa9bbb654de37f8a72da37c", b"docs/specs/TODO.md",
     "e5a930c1bae7dd19976eacc0598242d9ce81dc7a7cea301c0461a8ab08ed553e", b"aff55" + b"23c"),
    ("69596662bd4cde40ffa9bbb654de37f8a72da37c", b"docs/wrap-ups/handoffs/export-png-api26.md",
     "2c0db0b5dd74489be252e8e5a2dfcb46a88f71b9e3cc78bdd4cfc6fc698a9a4c", b"aff55" + b"23c"),
    ("69596662bd4cde40ffa9bbb654de37f8a72da37c", b"validation/ui/t11-png-api26-receipt.md",
     "e5813f04bfa4968d7e488cca40a56bdd743d5fd6b3f7ba5d1c8bb752a758d61c", b"aff55" + b"23c"),
}


LOCAL_PATH = re.compile(rb"(?:[a-z]:[\\/]+(?:Users|Documents and Settings)[\\/]+|/(?:home|Users)/)[^\\/ \t\r\n`]+", re.I)
COMMIT_TOKEN = re.compile(rb"(?<![0-9a-f])[0-9a-f]{7,40}(?![0-9a-f])", re.I)
PRIVATE_PATH = re.compile(
    rb"(?:^|/)(?:\.worktrees|dist|validation/raw)(?:/|$)|"
    rb"(?:^|/)\.env(?:$|\.)|\.(?:apk|aab|jks|keystore|p12|pfx|key|kubeconfig)$", re.I,
)


def git(*args):
    return subprocess.run(
        ["git", "--no-replace-objects", *args], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
    ).stdout


class HistoryCheck:
    def __init__(self, tip):
        # First validate the tips and obtain the complete outgoing DAG, including
        # all second-parent commits of a merge.
        self.public = set(git("rev-list", *PUBLIC_TIPS, "--").splitlines())
        self.outgoing = git("rev-list", "--reverse", "--parents", tip,
                            *(f"^{oid}" for oid in PUBLIC_TIPS), "--").splitlines()
        self.allowed = self.public | {line.split()[0] for line in self.outgoing}
        self.checked_tokens = set()

    def inspect(self, value, reviewed_email=None, reviewed_tokens=()):
        if LOCAL_PATH.search(value):
            raise ValueError("a workstation home path needs review")
        if any(email != reviewed_email and email.lower() not in PUBLIC_EMAILS for email in EMAIL.findall(value)):
            raise ValueError("an email address needs destination approval")
        for match in COMMIT_TOKEN.finditer(value):
            token = match[0].lower()
            if token in reviewed_tokens:
                continue
            if token in self.checked_tokens:
                continue
            for oid in git("rev-parse", f"--disambiguate={token.decode('ascii')}").splitlines():
                if oid.decode("ascii") in REVIEWED_HISTORICAL_COMMITS:
                    continue
                if oid not in self.allowed and git("cat-file", "-t", oid.decode("ascii")).strip() == b"commit":
                    raise ValueError("a reference resolves to a non-public, non-outgoing commit")
            self.checked_tokens.add(token)

    def inspect_added_line(self, oid, path, line):
        # Suppress only the reviewed match on the exact original line; keep every other check active.
        key = (oid, path, hashlib.sha256(line).hexdigest()) if b"@" in line else None
        line_hash = hashlib.sha256(line).hexdigest()
        reviewed_tokens = {
            token for commit, checked_path, checked_hash, token in REVIEWED_COMMIT_TOKEN_FALSE_POSITIVES
            if commit == oid and checked_path == path and checked_hash == line_hash
        }
        self.inspect(line, REVIEWED_EMAIL_FALSE_POSITIVES.get(key), reviewed_tokens)

    def check(self):
        for line in self.outgoing:
            oid, *parents = line.decode("ascii").split()
            self.inspect(git("show", "-s", "--format=%B", oid, "--"))
            if not parents:
                raise ValueError("outgoing history is not based on a known public history")
            parent = parents[0]
            # Do not follow renames: a new spelling and copied contents both
            # need checking. Compare each commit, not just the net branch diff.
            common = ("--no-ext-diff", "--no-textconv", "--no-renames", "--no-relative",
                      "--ignore-submodules=none", "--submodule=short", "--diff-filter=ACMT")
            for path in git("diff", *common, "--name-only", "-z", parent, oid, "--").split(b"\0"):
                if PRIVATE_PATH.search(path) or any(byte < 32 or byte == 127 for byte in path):
                    raise ValueError("an outgoing file path matches a private artifact class")
                self.inspect(path)
            in_hunk = False
            path = None
            for row in git("diff", *common, "--no-color", "--text", "--unified=0",
                           "--line-prefix=", "--src-prefix=a/", "--dst-prefix=b/",
                           "--output-indicator-new=+", parent, oid, "--").split(b"\n"):
                if row.startswith(b"diff --git "):
                    in_hunk = False
                    path = None
                elif not in_hunk and row.startswith(b"+++ b/"):
                    path = row[len(b"+++ b/"):]
                elif row.startswith(b"@@ "):
                    in_hunk = True
                elif in_hunk and row.startswith(b"+"):
                    self.inspect_added_line(oid, path, row[1:])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--warn-only", action="store_true", help="Report findings without failing the check.")
    parser.add_argument("tip", help="Exact outgoing commit to inspect.")
    args = parser.parse_args()
    try:
        HistoryCheck(args.tip).check()
    except ValueError as error:
        reason = str(error)
    except (OSError, IndexError, subprocess.SubprocessError):
        reason = "outgoing content could not be inspected"
    else:
        return 0

    if args.warn_only:
        print(f"Warning from the public-history guard: {reason}.", file=sys.stderr)
        return 0
    print(f"Push blocked by the public-history guard: {reason}.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
