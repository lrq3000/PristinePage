"""Retain exact test APKs under one worktree-local, bounded, append-only store."""

from contextlib import contextmanager
from datetime import date
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import shutil
import stat
from tempfile import NamedTemporaryFile


BUDGET = 1 << 30
FLOOR = 8 << 30
STORE = "apk-by-sha256"
LOCK = ".apk-retention.lock"
RUN = re.compile(r"picker-adapter-[a-z0-9-]+")
DIGEST = re.compile(r"[0-9a-f]{64}")


def linked(info):
    return stat.S_ISLNK(info.st_mode) or bool(getattr(info, "st_file_attributes", 0) & 0x400)


def plain(path, *, directory=False, missing=False):
    """Fail on redirects in any component, even when the final leaf is absent."""
    if not path.is_absolute() or ".." in path.parts:
        raise ValueError(f"expected an absolute, non-escaping path: {path}")
    for part in (*reversed(path.parents), path):
        try:
            info = part.lstat()
        except FileNotFoundError:
            if missing:
                return None
            raise
        if linked(info):
            raise ValueError(f"redirected APK retention path: {part}")
        expected = stat.S_ISDIR if directory or part != path else stat.S_ISREG
        if not expected(info.st_mode):
            raise ValueError(f"unexpected APK retention path type: {part}")
    return info


def digest_of(path):
    with path.open("rb") as stream:
        return file_digest(stream, "sha256").hexdigest()


def identity(info):
    if not info.st_ino:
        raise ValueError("APK filesystem does not report file identities")
    return info.st_dev, info.st_ino


def inventory(storage):
    """Count each retained inode once; legacy APKs and interrupted stages also cost space."""
    if not plain(storage, directory=True, missing=True):
        return dict(pinned_bytes=0, unpinned_bytes=0, blobs=0, run_paths=0, overdue=[], stages=[], locked=False)
    entries = {}
    blobs = run_paths = 0
    stages = []
    locked = plain(storage / LOCK, directory=True, missing=True) is not None
    for folder in storage.iterdir():
        if not (folder.name == STORE or RUN.fullmatch(folder.name)):
            continue
        plain(folder, directory=True)
        for path in folder.iterdir():
            if folder.name == STORE:
                stage = path.name.startswith(".stage-") and path.suffix == ".part"
                if not (stage or path.suffix == ".apk" and DIGEST.fullmatch(path.stem)):
                    raise ValueError(f"unrecognized APK store entry: {path.name}")
                if stage:
                    stages.append(path.name)
                else:
                    blobs += 1
            elif path.suffix.lower() == ".apk":
                run_paths += 1
            else:
                continue
            info = plain(path)
            entries[path.relative_to(storage).as_posix()] = identity(info), info.st_size
    pins = storage / "apk-pins.json"
    pinned = set()
    overdue = []
    if info := plain(pins, missing=True):
        if info.st_size > 64 * 1024:
            raise ValueError("APK pin file exceeds 64 KiB")
        rows = json.loads(pins.read_bytes())
        if not isinstance(rows, dict):
            raise ValueError("expected path-keyed APK pins")
        for path, row in rows.items():
            if (path not in entries or not path.lower().endswith(".apk") or not isinstance(row, dict)
                    or any(not isinstance(row.get(key), str) or not row[key].strip()
                           for key in ("sha256", "owner", "reason", "review_by"))
                    or not DIGEST.fullmatch(row["sha256"])):
                raise ValueError(f"invalid APK pin: {path}")
            reviewed = date.fromisoformat(row["review_by"])
            file_id, _ = entries[path]
            if digest_of(storage / path) != row["sha256"]:
                raise ValueError(f"APK pin digest mismatch: {path}")
            pinned.add(file_id)
            if reviewed <= date.today():
                overdue.append(path)
    sizes = dict(entries.values())
    return dict(pinned_bytes=sum(sizes[key] for key in pinned),
                unpinned_bytes=sum(size for key, size in sizes.items() if key not in pinned),
                blobs=blobs, run_paths=run_paths, overdue=sorted(overdue), stages=sorted(stages), locked=locked)


@contextmanager
def retention_lock(storage):
    # An interrupted owner leaves a visible blocker. Do not age it out or take it over.
    path = storage / LOCK
    try:
        path.mkdir()
    except FileExistsError as error:
        raise ValueError("APK retention lock exists; reconcile the exact prior owner") from error
    try:
        yield
    finally:
        path.rmdir()


def retain_apk(source, target, expected, *, budget=BUDGET):
    """Return the verified digest; `target` stays a usable ordinary APK path."""
    storage = target.parent.parent
    if (storage.parts[-3:] != ("validation", "raw", "storage")
            or not RUN.fullmatch(target.parent.name) or target.suffix != ".apk"
            or not DIGEST.fullmatch(expected)):
        raise ValueError("invalid run APK destination or SHA-256")
    plain(target.parent, directory=True)
    if plain(target, missing=True):
        raise FileExistsError(target)
    size = plain(source).st_size
    with retention_lock(storage):
        store = storage / STORE
        store.mkdir(exist_ok=True)
        plain(store, directory=True)
        blob = store / f"{expected}.apk"
        existing = plain(blob, missing=True)
        counts = inventory(storage)
        if counts["stages"] or counts["overdue"]:
            raise ValueError("reconcile pending APK stages or overdue pins before retention")
        if counts["unpinned_bytes"] + (0 if existing else size) > budget:
            raise ValueError("unpinned retained APK budget exceeded; review exact retention before retrying")
        if existing:
            if existing.st_size != size or digest_of(source) != expected or digest_of(blob) != expected:
                raise ValueError("retained or original APK digest mismatch")
        else:
            if shutil.disk_usage(store).free < FLOOR + size:
                raise ValueError("insufficient disk headroom for exact test APK retention")
            with publish_blob(source, blob, expected, size):
                os.link(blob, target)
                return expected
        os.link(blob, target)
        return expected


@contextmanager
def publish_blob(source, blob, expected, size):
    staged = None
    try:
        with NamedTemporaryFile(prefix=".stage-", suffix=".part", dir=blob.parent, delete=False) as output:
            staged = Path(output.name)
            with source.open("rb") as incoming:
                # Copy no more than the admitted size; the mutable build leaf is never linked.
                remaining = size
                while remaining:
                    block = incoming.read(min(remaining, 1 << 20))
                    if not block:
                        break
                    output.write(block)
                    remaining -= len(block)
                if remaining or incoming.read(1):
                    raise ValueError("APK size or digest changed during retention")
            output.flush()
            os.fsync(output.fileno())
        if digest_of(staged) != expected:
            raise ValueError("APK digest mismatch during retention")
        # Exclusive link publishes only complete, closed bytes. No copy fallback on unsupported filesystems.
        os.link(staged, blob)
        yield
    finally:
        if staged is not None:
            staged.unlink()
