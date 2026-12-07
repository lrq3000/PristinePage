"""Compare the Android GCDRNet witness raw outputs with the desktop reference.

The Android run writes app-specific external files named by fixture kind; the
desktop probe writes a richer reference with the same fixture dimensions. This
comparison is diagnostics, not an acceptance tolerance: it reports every derived
maximum and mean so the candidate profile can state the measured cross-runtime
difference and its limits.
"""

from __future__ import annotations

import argparse
from array import array
import hashlib
import json
from pathlib import Path

FIXTURES = [
    ("soft-vertical", 97, 131),
    ("hard-edge", 160, 96),
    ("diagonal", 129, 97),
    ("spot", 111, 151),
    ("control", 128, 128),
]
TENSORS = ("gc_input", "shadow", "corrected", "dr_input", "restored")


def floats(path: Path) -> array:
    values = array("f")
    values.frombytes(path.read_bytes())
    if values.itemsize != 4:
        raise SystemExit("float32 is not 4 bytes on this host")
    return values


def stats(left, right) -> dict[str, object]:
    if len(left) != len(right):
        raise SystemExit(f"Extent mismatch: {len(left)} vs {len(right)}")
    maximum = 0.0
    total = 0.0
    over = 0
    for a, b in zip(left, right):
        difference = abs(float(a) - float(b))
        maximum = max(maximum, difference)
        total += difference
        if difference > 1e-5:
            over += 1
    return {
        "count": len(left),
        "max_abs": maximum,
        "mean_abs": total / max(1, len(left)),
        "values_over_1e-5": over,
    }


def rgb_stats(left: bytes, right: bytes) -> dict[str, object]:
    if len(left) != len(right):
        raise SystemExit(f"RGB extent mismatch: {len(left)} vs {len(right)}")
    differences = [abs(a - b) for a, b in zip(left, right)]
    return {
        "count": len(differences),
        "max_abs": max(differences, default=0),
        "mean_abs": sum(differences) / max(1, len(differences)),
        "channels_over_1": sum(1 for value in differences if value > 1),
        "channels_over_2": sum(1 for value in differences if value > 2),
        "channels_over_8": sum(1 for value in differences if value > 8),
        "changed_channels": sum(1 for value in differences if value != 0),
        "left_sha256": hashlib.sha256(left).hexdigest(),
        "right_sha256": hashlib.sha256(right).hexdigest(),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android", type=Path, required=True)
    parser.add_argument("--desktop", type=Path, required=True)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = {"fixtures": []}
    for kind, width, height in FIXTURES:
        desktop_prefix = args.desktop / f"{kind}-{width}x{height}"
        android_rgb = args.android / f"{kind}.rgb"
        android_output = args.android / f"{kind}.output.rgb"
        reference_rgb = desktop_prefix.with_suffix(".rgb")
        reference_output = desktop_prefix.with_suffix(".output.rgb")
        record = {
            "fixture": kind,
            "width": width,
            "height": height,
            "input": rgb_stats(android_rgb.read_bytes(), reference_rgb.read_bytes()),
            "output": rgb_stats(android_output.read_bytes(), reference_output.read_bytes()),
            "tensors": {},
        }
        for tensor in TENSORS:
            android_tensor = args.android / f"{kind}.{tensor.replace('_', '-')}.f32le"
            desktop_tensor = desktop_prefix.with_suffix(f".{tensor}.f32le")
            record["tensors"][tensor] = stats(floats(android_tensor), floats(desktop_tensor))
        report["fixtures"].append(record)
    serialized = json.dumps(report, indent=2)
    if args.output:
        args.output.write_text(serialized + "\n", encoding="utf-8")
    print(serialized)


if __name__ == "__main__":
    main()
