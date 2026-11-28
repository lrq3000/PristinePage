"""Report logical file bytes in selected build outputs. Reads only; never removes files."""

from argparse import ArgumentParser
from collections import defaultdict
import heapq
import json
from pathlib import Path
import shutil
import stat

from retain_test_apk import inventory, linked, plain


def report(root, outputs, seen=None):
    groups = defaultdict(int)
    skipped = []
    largest = []
    counts = {"files": 0, "directories": 0}
    if seen is None:
        seen = set()
    for output in outputs:
        start = root
        for component in output.parts:
            start = start / component
            try:
                info = start.lstat()
            except FileNotFoundError:
                break  # A cold worktree may not have this output yet.
            if linked(info):
                skipped.append(start.relative_to(root).as_posix())
                break
            if not stat.S_ISDIR(info.st_mode):
                raise ValueError(f"output directory expected: {output.as_posix()}")
        else:
            pending = [start]
            while pending:
                path = pending.pop()
                info = path.lstat()
                relative = path.relative_to(root)
                if linked(info):
                    skipped.append(relative.as_posix())
                elif stat.S_ISDIR(info.st_mode):
                    if path != start:
                        counts["directories"] += 1
                    pending.extend(sorted(path.iterdir(), reverse=True))
                elif stat.S_ISREG(info.st_mode):
                    counts["files"] += 1
                    identity = (info.st_dev, info.st_ino)
                    if info.st_nlink > 1:
                        if not info.st_ino:
                            raise ValueError(f"cannot deduplicate linked file: {relative.as_posix()}")
                        if identity in seen:
                            continue
                        seen.add(identity)
                    group = (output / path.relative_to(start).parts[0]).as_posix()
                    groups[group] += info.st_size
                    item = (info.st_size, relative.as_posix())
                    if len(largest) < 10:
                        heapq.heappush(largest, item)
                    else:
                        heapq.heappushpop(largest, item)
    return {
        "root": root.as_posix(), "outputs": [path.as_posix() for path in outputs],
        "logical_bytes": dict(groups), "total_logical_bytes": sum(groups.values()),
        "skipped_links": sorted(skipped), "volume_free_bytes": shutil.disk_usage(root).free,
        "counts": counts,
        "largest_files": [{"path": path, "logical_bytes": size} for size, path in sorted(largest, reverse=True)],
    }


def external_report(root, seen):
    if plain(root, directory=True, missing=True):
        return report(root, (Path("."),), seen)
    # Scratch should be absent before allocation and after teardown. Still measure its target volume.
    ancestor = next(parent for parent in root.parents if parent.is_dir())
    return dict(logical_bytes={}, total_logical_bytes=0, skipped_links=[], largest_files=[],
                counts={"files": 0, "directories": 0},
                volume_free_bytes=shutil.disk_usage(ancestor).free)


def byte_deltas(old, new):
    return {key: new.get(key, 0) - old.get(key, 0) for key in sorted(old.keys() | new.keys())
            if new.get(key, 0) != old.get(key, 0)}

def compare(before, current):
    current["delta_bytes"] = byte_deltas(before["logical_bytes"], current["logical_bytes"])
    if "counts" in before:
        current["delta_counts"] = {key: count - before["counts"][key] for key, count in current["counts"].items()}
    current["volume_free_delta_bytes"] = current["volume_free_bytes"] - before["volume_free_bytes"]


def main():
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("outputs", type=Path, nargs="+", help="non-overlapping output directories relative to the checkout")
    cli.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    cli.add_argument("--baseline", type=Path, help="previous JSON report for the same checkout and output paths")
    cli.add_argument("--external", type=Path, action="append", default=[], help="explicit external scratch or output root (repeatable; never pass the OS temp parent)")
    cli.add_argument("--apk-budget-bytes", type=int, help="inventory scoped retained APKs and exit 1 when the budget or retention health check fails")
    cli.add_argument("--min-free-bytes", type=int, help="exit 1 below this free space on any scanned volume (include expected peak when checking before a build)")
    args = cli.parse_args()
    try:
        root = args.root.absolute()
        plain(root, directory=True)
        outputs = sorted(args.outputs)
        for index, output in enumerate(outputs):
            if output.anchor or not output.parts or ".." in output.parts:
                raise ValueError(f"output is outside the approved checkout subdirectories: {output}")
            if any(output.is_relative_to(previous) for previous in outputs[:index]):
                raise ValueError(f"output directories overlap: {output}")
        externals = sorted(path.absolute() for path in args.external)
        # Do not resolve a symlink into an independently owned checkout or temporary area.
        for index, external in enumerate(externals):
            if (external == Path(external.anchor) or external.is_relative_to(root) or root.is_relative_to(external)
                    or any(external.is_relative_to(previous) or previous.is_relative_to(external)
                           for previous in externals[:index])):
                raise ValueError(f"external output roots overlap or cover a volume: {external}")
        shared = set()
        current = report(root, outputs, shared)
        current["external"] = {path.as_posix(): external_report(path, shared) for path in externals}
        if args.apk_budget_bytes is not None:
            if args.apk_budget_bytes < 0:
                raise ValueError("negative APK budget")
            current["retained_apks"] = inventory(root / "validation/raw/storage")
        violations = []
        if apks := current.get("retained_apks"):
            if apks["unpinned_bytes"] > args.apk_budget_bytes:
                violations.append("retained APK budget exceeded")
            if apks["overdue"] or apks["stages"] or apks["locked"]:
                violations.append("unreconciled APK retention lock, stage, or overdue pin")
        if args.min_free_bytes is not None:
            if args.min_free_bytes < 0:
                raise ValueError("negative volume floor")
            for name, scan in [(root.as_posix(), current), *current["external"].items()]:
                if scan["volume_free_bytes"] < args.min_free_bytes:
                    violations.append(f"insufficient free space: {name}")
        current["violations"] = violations
        if args.baseline:
            before = json.loads(args.baseline.read_text(encoding="utf-8"))
            if (before["root"], before["outputs"]) != (current["root"], current["outputs"]):
                raise ValueError("baseline belongs to another checkout or different output paths")
            if (before.get("external", {}).keys() != current["external"].keys()
                    or ("retained_apks" in before) != ("retained_apks" in current)):
                raise ValueError("baseline does not cover the same external roots and APK scope")
            compare(before, current)
            for name, scan in current["external"].items():
                compare(before["external"][name], scan)
            if apks:
                current["retained_apk_delta_bytes"] = {key: apks[key] - before["retained_apks"][key]
                                                      for key in ("pinned_bytes", "unpinned_bytes")}
    except (OSError, ValueError, KeyError, TypeError) as error:
        cli.error(str(error))
    print(json.dumps(current, indent=2, sort_keys=True))
    return bool(violations)


if __name__ == "__main__":
    raise SystemExit(main())
