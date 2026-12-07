"""Compare the protected GC-only Android outputs with the installed desktop design study.

The design study used the already installed desktop ONNX Runtime 1.26.0
oracle. The Android side uses the exact ONNX Runtime 1.32.0 AAR. The accepted
candidate profile permits at most one 8-bit level of difference from the
float64 study proxy; this script records every fixture and refuses larger
differences. It is a GC-only parity check, not provider or fidelity acceptance.
"""

from __future__ import annotations

if not __debug__:
    raise RuntimeError("Optimized Python execution is not authorized for this operational checker")

import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from PIL import Image

PAGES = (
    "white-faint-pencil",
    "cream-dark-ink",
    "colored-content",
    "shadowed-color",
    "shadow-gradient",
    "low-contrast-text",
    "large-soft-shadow",
    "large-page-shadow",
)
STRENGTHS = ("0.25", "0.5")


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android", type=Path, required=True, help="Pulled Android appearance output directory")
    parser.add_argument("--design", type=Path, required=True, help="Retained desktop design-pages directory")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    rows = []
    worst = (0, 0.0, "")
    exact = 0
    for page in PAGES:
        for strength in STRENGTHS:
            android_path = args.android / f"{page}-s{strength}.png"
            design_path = args.design / f"{page}-gc_mobile_protected_s{strength}.png"
            if not android_path.is_file() or not design_path.is_file():
                raise RuntimeError(f"Missing GC-only parity image: {android_path} / {design_path}")
            android = np.asarray(Image.open(android_path).convert("RGB"), dtype=np.int16)
            design = np.asarray(Image.open(design_path).convert("RGB"), dtype=np.int16)
            if android.shape != design.shape:
                raise RuntimeError(f"GC-only parity extent changed for {page}/{strength}: {android.shape} != {design.shape}")
            delta = np.abs(android - design)
            maximum = int(delta.max())
            mean = float(delta.mean())
            if maximum == 0:
                exact += 1
            if maximum > worst[0] or (maximum == worst[0] and mean > worst[1]):
                worst = (maximum, mean, f"{page}/{strength}")
            if maximum > 1:
                raise RuntimeError(f"GC-only parity exceeds one 8-bit level for {page}/{strength}: {maximum}")
            rows.append({
                "page": page,
                "strength": strength,
                "width": int(android.shape[1]),
                "height": int(android.shape[0]),
                "androidSha256": sha(android_path),
                "designSha256": sha(design_path),
                "maxAbs": maximum,
                "meanAbs": mean,
                "changedChannels": int((delta > 0).sum()),
            })
    result = {
        "fixtures": rows,
        "pages": len(PAGES),
        "strengths": len(STRENGTHS),
        "runs": len(rows),
        "exactRuns": exact,
        "worstMaxAbs": worst[0],
        "worstMeanAbs": worst[1],
        "worstFixture": worst[2],
        "thresholdMaxAbs": 1,
        "desktopOracle": "installed ONNX Runtime 1.26.0 design study",
        "androidRuntime": "ONNX Runtime Android 1.32.0 CPU",
    }
    args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: result[key] for key in ("runs", "exactRuns", "worstMaxAbs", "worstMeanAbs", "worstFixture")}))


if __name__ == "__main__":
    main()
