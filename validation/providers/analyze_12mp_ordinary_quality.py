"""Measure the 12 MP synthetic ordinary-journey quality at the presented preview scale.

The source is synthetic and private. The output is the 1024x768 preview produced by
the real app graph, so the comparison is at the scale a user sees in the editor.
This is a synthetic quality observation, not representative-real-page acceptance.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image

PREVIEW = (1024, 768)
REGIONS = {
    "paper": (0.05, 0.15, 0.15, 0.25),
    "faint": (0.25, 0.15, 0.35, 0.25),
    "text": (0.25, 0.35, 0.35, 0.45),
    "color": (0.55, 0.15, 0.65, 0.25),
    "shadow": (0.85, 0.75, 0.95, 0.85),
}


def crop(image: np.ndarray, name: str) -> np.ndarray:
    x0, y0, x1, y1 = REGIONS[name]
    h, w = image.shape[:2]
    return image[int(y0 * h):int(y1 * h), int(x0 * w):int(x1 * w)]


def luma(rgb: np.ndarray) -> np.ndarray:
    values = rgb.astype(np.float64)
    return 0.299 * values[..., 0] + 0.587 * values[..., 1] + 0.114 * values[..., 2]


def retention(source: np.ndarray, output: np.ndarray, mark: str) -> float:
    source_contrast = float(luma(crop(source, "paper")).mean() - luma(crop(source, mark)).mean())
    if source_contrast <= 0:
        return 1.0
    output_contrast = float(luma(crop(output, "paper")).mean() - luma(crop(output, mark)).mean())
    return output_contrast / source_contrast


def color_delta(source: np.ndarray, output: np.ndarray) -> float:
    return float(np.abs(crop(source, "color").astype(np.float64) - crop(output, "color").astype(np.float64)).mean())


def new_clipping(source: np.ndarray, output: np.ndarray) -> float:
    source_values = source.astype(np.int16)
    output_values = output.astype(np.int16)
    source_clipped = (source_values == 0) | (source_values == 255)
    output_clipped = (output_values == 0) | (output_values == 255)
    new = output_clipped & ~source_clipped
    return float(new.mean())


def banding(output: np.ndarray) -> float:
    region = luma(crop(output, "shadow"))
    rows = region.mean(axis=1)
    return float(np.abs(np.diff(rows)).max()) if rows.size > 1 else 0.0


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--light", type=Path, required=True)
    parser.add_argument("--medium", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    source = np.asarray(Image.open(args.source).convert("RGB").resize(PREVIEW, Image.Resampling.BILINEAR))
    result = {"preview": {"width": PREVIEW[0], "height": PREVIEW[1]}, "thresholds": {
        "faintRetentionMin": 0.60, "textRetentionMin": 0.80, "newClippingMax": 0.0,
    }, "modes": {}}
    for mode, path in (("light", args.light), ("medium", args.medium)):
        output = np.asarray(Image.open(path).convert("RGB"))
        if output.shape[:2] != PREVIEW[::-1]:
            raise RuntimeError(f"Unexpected {mode} preview extent {output.shape[:2]}")
        faint = retention(source, output, "faint")
        text = retention(source, output, "text")
        shadow_lift = float(luma(crop(output, "shadow")).mean() - luma(crop(source, "shadow")).mean())
        clipping = new_clipping(source, output)
        result["modes"][mode] = {
            "faintRetention": faint,
            "textRetention": text,
            "shadowLift": shadow_lift,
            "newClippingFraction": clipping,
            "colorMeanAbsDelta": color_delta(source, output),
            "shadowBandingMaxAdjacentRowDelta": banding(output),
            "faintPass": faint >= 0.60,
            "textPass": text >= 0.80,
            "clippingPass": clipping == 0.0,
        }
    result["status"] = "pass" if all(
        value["faintPass"] and value["textPass"] and value["clippingPass"] for value in result["modes"].values()
    ) else "review"
    args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result))


if __name__ == "__main__":
    main()
