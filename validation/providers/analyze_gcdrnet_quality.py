"""Reproduce the synthetic-page contrast and saturation figures in the candidate profile.

The desktop probe stores each fixture's source RGB, final RGB and per-page report.
This script computes the local-neighbor faint-stroke contrast used in the profile:
at the fixture's faint-stroke row it compares the stroke luminance with the mean
of the rows two pixels above and below, samples the middle 60% of the width, and
reports the absolute mean signed difference. It also reports the fraction of final
channels equal to 255 and copies the region means already recorded by the probe.

It uses only the standard library and the retained private reference directory.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

FIXTURES = [
    ("soft-vertical", 97, 131),
    ("hard-edge", 160, 96),
    ("diagonal", 129, 97),
    ("spot", 111, 151),
    ("control", 128, 128),
]


def luminance(rgb: bytes, width: int, x: int, y: int) -> float:
    offset = (y * width + x) * 3
    return (rgb[offset] + rgb[offset + 1] + rgb[offset + 2]) / 3.0


def local_contrast(rgb: bytes, width: int, height: int) -> float:
    row = height // 2 + 3
    values = []
    for x in range(width * 20 // 100, width * 80 // 100):
        neighbour = (luminance(rgb, width, x, row - 2) + luminance(rgb, width, x, row + 2)) / 2.0
        values.append(neighbour - luminance(rgb, width, x, row))
    return abs(sum(values) / max(1, len(values)))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference-dir", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = {item["fixture"]: item for item in json.loads(args.report.read_text(encoding="utf-8"))["fixtures"]}
    result = []
    for kind, width, height in FIXTURES:
        source = (args.reference_dir / f"{kind}-{width}x{height}.rgb").read_bytes()
        output = (args.reference_dir / f"{kind}-{width}x{height}.output.rgb").read_bytes()
        record = report[kind]
        result.append(
            {
                "fixture": kind,
                "width": width,
                "height": height,
                "source_local_stroke_contrast": round(local_contrast(source, width, height), 2),
                "output_local_stroke_contrast": round(local_contrast(output, width, height), 2),
                "white_channel_fraction": round(sum(1 for value in output if value == 255) / len(output), 4),
                "source_region_mean": record["source_region_mean"],
                "restored_region_mean": record["restored_region_mean"],
                "shadow_lift": record["shadow_lift"],
                "highlight_change": record["highlight_change"],
            }
        )
    serialized = json.dumps(result, indent=2)
    if args.output:
        args.output.write_text(serialized + "\n", encoding="utf-8")
    print(serialized)


if __name__ == "__main__":
    main()
