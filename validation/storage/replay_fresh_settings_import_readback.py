"""Recheck an anchored Settings restore and its separately recorded, read-only catalog observation."""
from collections import defaultdict
import json
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from types import SimpleNamespace

from fresh_settings_import_readback import CASE, c, readback


def replay(history, readback_name, readback_hash, writer_name, writer_hash, scratch_parent):
    c.need(re.fullmatch(r"picker-adapter-fresh-settings-roundtrip-[a-f0-9]{12}", writer_name) and
           re.fullmatch(r"picker-adapter-settings-roundtrip-readback-[a-f0-9]{12}", readback_name),
           "The evidence directories are not scoped to this Settings journey")
    reader = c.settings_run_anchors(history / readback_name, readback_hash)
    writer = c.settings_run_anchors(history / writer_name, writer_hash)
    original = json.loads(writer("artifacts.json"))
    checked = json.loads(reader("artifacts.json"))
    c.need(checked["readbackSource"] == writer_hash and checked["candidate"] == original["candidate"] and
           checked["receipt"] == original["receipt"] and c.read_results(writer("instrumentation.txt"), (CASE,)) == ([CASE], []),
           "The scoped readback does not follow the exact passing Settings witness")
    source_trace = list(map(json.loads, writer("commands.jsonl").splitlines()))
    read_trace = list(map(json.loads, reader("commands.jsonl").splitlines()))
    launches = [row["argv"] for row in source_trace if len(row["argv"]) >= 7 and row.get("exit") == 0
                and row["argv"][-3] == "libraryFixtureDirectoryNode" and row["argv"][-1] == c.RUNNER and CASE in row["argv"]]
    c.need(len(launches) == 1 and launches[0][-6] == "libraryFixtureFolder", "Expected one admitted Settings operation")
    fixture, node = launches[0][-5], launches[0][-2]
    c.need(re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", fixture) and re.fullmatch(r"[0-9]+:[1-9][0-9]*", node)
           and not any("instrument" in row["argv"] or "install" in row["argv"] for row in read_trace), "Invalid read-only observation")

    def capture(trace):
        entries = defaultdict(set)
        for row in trace:
            argv = row["argv"]
            if len(argv) >= 4 and row.get("exit") == 0 and argv[1:3] == launches[0][1:3] and argv[3] in {"shell", "pull"}:
                entries[tuple(argv[3:])].add(row["stdout"])
        return entries

    before, after = map(capture, (source_trace, read_trace))

    def exact(entries, args):
        values = entries.get(args, set())
        c.need(len(values) == 1, f"Cannot prove a unique captured outcome for {args[0:2]}")
        return next(iter(values))

    scope = f"files/library-fresh-roundtrip-{fixture}"
    journal = ("shell", "run-as", c.APP)
    for leaf in (f"{scope}/restored.txt", f"{scope}/target/databases/pristinepage.db"):
        for command in (("sha256sum", leaf), ("stat", "-c", "%F:%d:%i:%s:%Y:%Z", leaf)):
            c.need(exact(before, journal + command) == exact(after, journal + command), "The exact restored fixture changed")

    def adb(*args, timeout=None):
        if args[0] != "pull":
            return exact(after, args)
        remote, local = args[1:]
        c.need(re.fullmatch(rf"/sdcard/Documents/{fixture}/PristinePage-backup-{c.UUID_TEXT}/catalogs/{c.UUID_TEXT}\.sqlite", remote)
               and local.name == "fresh-restore-backup.sqlite", "Unrecognized backup copy")
        source = history / readback_name / f"{readback_name}-{local.name}"
        exact(after, ("pull", remote, str(source)))
        # The ordinary oracle checks the retained bytes against the captured device-side extent and digest.
        maximum = 2 << 20
        with source.open("rb") as original:
            catalog = original.read(maximum + 1)
        c.need(0 < len(catalog) <= maximum, "The retained backup exceeds its fixture budget")
        with local.open("xb") as target:
            target.write(catalog)
        return ""

    with TemporaryDirectory(prefix="pristinepage-offline-roundtrip-proof-", dir=scratch_parent) as scratch:
        result = readback(SimpleNamespace(path=lambda name: Path(scratch) / name), adb,
                          lambda *args: adb(*journal, *args), fixture, node)
    probes = [key for key in before if key[:2] == ("shell", "sha256sum")
              and key[-1].startswith(f"/sdcard/Documents/{fixture}/")
              and key[-1].endswith(f"/catalogs/{result['generation']}.sqlite")]
    c.need(len(probes) == 1 and exact(before, probes[0]).split() == [result["backupSha256"], probes[0][-1]],
           "The backup is not the one independently seen on the issuing boot")
    return result
