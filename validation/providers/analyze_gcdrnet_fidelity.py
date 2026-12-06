"""Bounded GC-only field versus GC+DR absolute-output fidelity follow-up.

Reads the five retained desktop fixtures and their GC tensors. The GC-only path
is the specified product field adaptation `gcdr_gc_mobile_v1` for these pages:
workingLongEdge 512 is non-binding because every page is at most 160 pixels on
its long edge, so the working and full rasters are identical; the field is lifted
with identity half-pixel bilinear, the divisor floor is 1/255, the gain ceiling
is 3, and the candidate is roundByte(input * gain). The candidate is blended with
the input using the shared binary64 strength/protection formula at protection 0
and strengths 0.25, 0.5, 0.75 and 1.0. The GC+DR absolute output is compared on
the same pages.

No new dependency, model, asset or device operation is used.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np

FIXTURES = [
    ("soft-vertical", 97, 131, 29, 31),
    ("hard-edge", 160, 96, 0, 0),
    ("diagonal", 129, 97, 31, 31),
    ("spot", 111, 151, 9, 17),
    ("control", 128, 128, 0, 0),
]
STRENGTHS = (1.0, 0.75, 0.5, 0.25)


def load_floats(path: Path, shape: tuple[int, ...]) -> np.ndarray:
    values = np.frombuffer(path.read_bytes(), dtype="<f4").astype(np.float64)
    if values.size != int(np.prod(shape)):
        raise SystemExit(f"{path.name}: {values.size} values, expected {np.prod(shape)}")
    return values.reshape(shape)


def local_contrast(rgb: np.ndarray) -> float:
    height, width = rgb.shape[:2]
    row = height // 2 + 3
    x0, x1 = width * 20 // 100, width * 80 // 100
    neighbours = (rgb[row - 2, x0:x1].mean(axis=1) + rgb[row + 2, x0:x1].mean(axis=1)) / 2.0
    return abs(float((neighbours - rgb[row, x0:x1].mean(axis=1)).mean()))


def region_means(rgb: np.ndarray) -> tuple[float, float]:
    height = rgb.shape[0]
    top = rgb[: max(1, height // 4)].mean()
    bottom = rgb[3 * height // 4 :].mean()
    return float(top), float(bottom)


def metrics(source: np.ndarray, output: np.ndarray) -> dict[str, object]:
    source_dark, source_light = region_means(source)
    output_dark, output_light = region_means(output)
    return {
        "white_channel_fraction": round(float((output == 255).mean()), 4),
        "black_channel_fraction": round(float((output == 0).mean()), 4),
        "source_faint_contrast": round(local_contrast(source), 2),
        "output_faint_contrast": round(local_contrast(output), 2),
        "source_region_mean": [round(source_dark, 3), round(source_light, 3)],
        "output_region_mean": [round(output_dark, 3), round(output_light, 3)],
        "shadow_lift": round(output_dark - source_dark, 3),
        "highlight_change": round(output_light - source_light, 3),
        "mean_luma": round(float(output.mean()), 3),
        "sha256": __import__("hashlib").sha256(output.astype(np.uint8).tobytes()).hexdigest(),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    records = []
    for kind, width, height, pad_top, pad_left in FIXTURES:
        prefix = args.reference_dir / f"{kind}-{width}x{height}"
        source = np.frombuffer(prefix.with_suffix(".rgb").read_bytes(), dtype=np.uint8).reshape(height, width, 3)
        gc = load_floats(prefix.with_suffix(".gc_input.f32le"), (1, 3, height + pad_top, width + pad_left))
        shadow = load_floats(prefix.with_suffix(".shadow.f32le"), (1, 3, height + pad_top, width + pad_left))
        gc = gc[:, :, pad_top : pad_top + height, pad_left : pad_left + width]
        shadow = shadow[:, :, pad_top : pad_top + height, pad_left : pad_left + width]
        gain = np.clip(1.0 / np.maximum(shadow, 1.0 / 255.0), 1.0, 3.0)
        candidate_bgr = np.clip(np.floor(gc * 255.0 * gain + 0.5), 0.0, 255.0)
        candidate = candidate_bgr[0][::-1].transpose(1, 2, 0)  # BGR planar -> RGB HWC
        candidate = np.rint(candidate).astype(np.uint8)
        gc_dr = np.frombuffer(prefix.with_suffix(".output.rgb").read_bytes(), dtype=np.uint8).reshape(height, width, 3)
        fixture = {"fixture": kind, "width": width, "height": height, "modes": {}}
        fixture["modes"]["gc_plus_dr"] = metrics(source, gc_dr)
        for strength in STRENGTHS:
            blended = np.floor(
                (1.0 - strength) * source.astype(np.float64) + strength * candidate.astype(np.float64) + 0.5
            )
            blended = np.clip(blended, 0.0, 255.0).astype(np.uint8)
            fixture["modes"][f"gc_mobile_s{strength:g}"] = metrics(source, blended)
        records.append(fixture)
    serialized = json.dumps(records, indent=2)
    if args.output:
        args.output.write_text(serialized + "\n", encoding="utf-8")
    print(serialized)


if __name__ == "__main__":
    main()
