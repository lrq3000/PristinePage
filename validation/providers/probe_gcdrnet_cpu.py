"""Desktop CPU oracle for the privately acquired Sdcb GCDRNet 1.0.0 graphs.

This probe implements the publisher's documented composition from the exact
source commit: interleaved BMP/PNG-style RGB is read here and converted to the
publisher's BGR24 input; top/left replicate padding reaches a multiple of 32;
GC-Net produces the shading field; corrected = clamp(input / max(shading, 1e-6),
0, 1); DR-Net consumes [original, corrected] in six channels; its absolute image
is cropped and rounded to bytes. Alpha is not part of this opaque pipeline.

It never fetches files and never reads user data. The local graph paths and the
expected SHA-256 values are supplied by the caller. `--reference-dir` writes the
raw tensors and output bytes used to compare the Android runtime against this
desktop run; those files stay in the private evidence tree.

The installed desktop runtime is 1.26.0. The project has no separately acquired
desktop 1.32 bundle, and the acquisition exception forbids fetching one, so the
desktop graph check is at 1.26.0 while Android uses the pinned 1.32 AAR.
"""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import time

import numpy as np
import onnxruntime as ort

PINNED = {
    "gc": (5_958_076, "403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3"),
    "dr": (16_015_066, "98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94"),
}
EPSILON = 1e-6


def digest(path: Path, expected: tuple[int, str]) -> tuple[bytes, str]:
    data = path.read_bytes()
    if len(data) != expected[0]:
        raise SystemExit(f"{path.name}: {len(data)} bytes, expected {expected[0]}")
    sha = hashlib.sha256(data).hexdigest()
    if sha != expected[1]:
        raise SystemExit(f"{path.name}: {sha}, expected {expected[1]}")
    return data, sha


def synthetic_page(width: int, height: int, kind: str) -> bytes:
    """Deterministic integer-only RGB page. Mirrors the Kotlin fixture formula.

    The page contains a paper tone, dark text bars, faint strokes, a saturated
    colour block, and one of several illumination patterns. Keeping the formula
    integer-only makes host/Android fixture generation independently repeatable.
    """
    rgb = bytearray(width * height * 3)
    for y in range(height):
        for x in range(width):
            if kind == "soft-vertical":
                shade = 60 + (195 * y) // max(1, height - 1)
            elif kind == "hard-edge":
                shade = 70 if 25 * width // 100 <= x < 38 * width // 100 else 228
            elif kind == "diagonal":
                shade = 80 + (175 * (x + y)) // max(1, width + height - 2)
            elif kind == "spot":
                cx, cy = width // 3, height // 2
                dx = abs(x - cx) * 100 // max(1, width)
                dy = abs(y - cy) * 100 // max(1, height)
                shade = 65 + min(160, (dx + dy) * 2)
            elif kind == "control":
                shade = 242
            else:
                raise ValueError(kind)
            r = (238 * shade) // 255
            g = (235 * shade) // 255
            b = (226 * shade) // 255
            # Dark text bars: five rows with stepped lengths.
            row = y * 20 // max(1, height)
            if y * 20 % max(1, height) < max(1, height) // 40 and 2 <= row <= 6:
                start = width * 12 // 100
                end = min(width - width * 8 // 100, start + width * (70 - 7 * row) // 100)
                if start <= x < end:
                    r, g, b = 42, 38, 34
            # Faint pencil-like stroke, only in the middle third.
            if y == height // 2 + 3 and width * 20 // 100 <= x < width * 80 // 100:
                r, g, b = 212, 207, 198
            # Saturated patch to expose a channel swap.
            if height * 70 // 100 <= y < height * 82 // 100 and width * 62 // 100 <= x < width * 78 // 100:
                if x < width * 67 // 100:
                    r, g, b = 220, 45, 40
                elif x < width * 72 // 100:
                    r, g, b = 40, 190, 70
                else:
                    r, g, b = 45, 70, 215
            base = (y * width + x) * 3
            rgb[base : base + 3] = bytes((r, g, b))
    return bytes(rgb)


def pad_bgr_nchw(rgb: bytes, width: int, height: int) -> tuple[np.ndarray, int, int]:
    pad_top = (-height) & 31
    pad_left = (-width) & 31
    padded_h = height + pad_top
    padded_w = width + pad_left
    tensor = np.empty((1, 3, padded_h, padded_w), dtype=np.float32)
    for channel, source_index in ((0, 2), (1, 1), (2, 0)):  # B, G, R
        for y in range(padded_h):
            source_row = max(0, y - pad_top)
            offset = source_row * width * 3
            for x in range(padded_w):
                source_column = min(max(0, x - pad_left), width - 1)
                tensor[0, channel, y, x] = rgb[offset + source_column * 3 + source_index] / 255.0
    return tensor, pad_top, pad_left


def compose(
    rgb: bytes, width: int, height: int, gc: ort.InferenceSession, dr: ort.InferenceSession
) -> dict[str, np.ndarray | bytes | int]:
    gc_input, pad_top, pad_left = pad_bgr_nchw(rgb, width, height)
    padded_h = height + pad_top
    padded_w = width + pad_left
    shadow = gc.run(["output"], {"input": gc_input})[0]
    if shadow.shape != gc_input.shape:
        raise SystemExit(f"GC output {shadow.shape} does not match padded input {gc_input.shape}")
    corrected = np.clip(gc_input / np.maximum(shadow, EPSILON), 0.0, 1.0).astype(np.float32)
    dr_input = np.concatenate((gc_input, corrected), axis=1)
    restored = dr.run(["output"], {"input": dr_input})[0]
    expected = (1, 3, padded_h, padded_w)
    if restored.shape != expected:
        raise SystemExit(f"DR output {restored.shape}, expected {expected}")
    rounded = np.floor(np.clip(restored, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)
    output = bytearray(width * height * 3)
    for y in range(height):
        for x in range(width):
            destination = (y * width + x) * 3
            source = (y + pad_top) * padded_w + (x + pad_left)
            output[destination] = int(rounded[0, 2, y + pad_top, x + pad_left])  # R from BGR ch2
            output[destination + 1] = int(rounded[0, 1, y + pad_top, x + pad_left])
            output[destination + 2] = int(rounded[0, 0, y + pad_top, x + pad_left])
    return {
        "gc_input": gc_input,
        "shadow": shadow,
        "corrected": corrected,
        "dr_input": dr_input,
        "restored": restored,
        "output": bytes(output),
        "pad_top": pad_top,
        "pad_left": pad_left,
    }


def region_mean(rgb: bytes, width: int, x0: int, x1: int, y0: int, y1: int) -> float:
    total = 0
    count = 0
    for y in range(y0, y1):
        for x in range(x0, x1):
            offset = (y * width + x) * 3
            total += rgb[offset] + rgb[offset + 1] + rgb[offset + 2]
            count += 3
    return total / max(1, count)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gc", type=Path, required=True)
    parser.add_argument("--dr", type=Path, required=True)
    parser.add_argument("--reference-dir", type=Path, help="Private directory for raw desktop references")
    parser.add_argument("--output", type=Path, help="Write the JSON report here")
    args = parser.parse_args()
    _, gc_sha = digest(args.gc, PINNED["gc"])
    _, dr_sha = digest(args.dr, PINNED["dr"])
    ort.disable_telemetry_events()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    gc = ort.InferenceSession(str(args.gc), sess_options=options, providers=["CPUExecutionProvider"])
    dr = ort.InferenceSession(str(args.dr), sess_options=options, providers=["CPUExecutionProvider"])
    for session, channels in ((gc, 3), (dr, 6)):
        info = session.get_inputs()
        if len(info) != 1 or info[0].name != "input" or info[0].type != "tensor(float)":
            raise SystemExit(f"Unexpected input contract: {[(x.name, x.type, x.shape) for x in info]}")
        if info[0].shape[:2] != [1, channels]:
            raise SystemExit(f"Unexpected input channels: {info[0].shape}")
    if args.reference_dir:
        args.reference_dir.mkdir(parents=True, exist_ok=True)
    fixtures = [
        (97, 131, "soft-vertical"),
        (160, 96, "hard-edge"),
        (129, 97, "diagonal"),
        (111, 151, "spot"),
        (128, 128, "control"),
    ]
    records = []
    for width, height, kind in fixtures:
        rgb = synthetic_page(width, height, kind)
        start = time.perf_counter()
        first = compose(rgb, width, height, gc, dr)
        elapsed = (time.perf_counter() - start) * 1000
        start = time.perf_counter()
        second = compose(rgb, width, height, gc, dr)
        repeat_ms = (time.perf_counter() - start) * 1000
        differences = {
            key: float(np.max(np.abs(first[key] - second[key])))
            for key in ("gc_input", "shadow", "corrected", "dr_input", "restored")
        }
        output = first["output"]
        output_again = second["output"]
        dark = region_mean(rgb, width, 0, width, 0, max(1, height // 4))
        light = region_mean(rgb, width, 0, width, 3 * height // 4, height)
        restored_dark = region_mean(output, width, 0, width, 0, max(1, height // 4))
        restored_light = region_mean(output, width, 0, width, 3 * height // 4, height)
        record = {
            "fixture": kind,
            "width": width,
            "height": height,
            "pad_top": first["pad_top"],
            "pad_left": first["pad_left"],
            "input_rgb_sha256": hashlib.sha256(rgb).hexdigest(),
            "output_rgb_sha256": hashlib.sha256(output).hexdigest(),
            "output_equals_repeat": output == output_again,
            "max_abs_repeat_difference": differences,
            "gc_input_range": [float(first["gc_input"].min()), float(first["gc_input"].max())],
            "shadow_range": [float(first["shadow"].min()), float(first["shadow"].max())],
            "corrected_range": [float(first["corrected"].min()), float(first["corrected"].max())],
            "restored_range": [float(first["restored"].min()), float(first["restored"].max())],
            "source_region_mean": [round(dark, 3), round(light, 3)],
            "restored_region_mean": [round(restored_dark, 3), round(restored_light, 3)],
            "shadow_lift": round(restored_dark - dark, 3),
            "highlight_change": round(restored_light - light, 3),
            "milliseconds": round(elapsed, 1),
            "repeat_milliseconds": round(repeat_ms, 1),
        }
        records.append(record)
        if args.reference_dir:
            prefix = args.reference_dir / f"{kind}-{width}x{height}"
            prefix.with_suffix(".rgb").write_bytes(rgb)
            prefix.with_suffix(".output.rgb").write_bytes(output)
            for key in ("gc_input", "shadow", "corrected", "dr_input", "restored"):
                prefix.with_suffix(f".{key}.f32le").write_bytes(
                    np.ascontiguousarray(first[key], dtype="<f4").tobytes()
                )
            prefix.with_suffix(".json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(record))
    report = {
        "runtime": ort.__version__,
        "providers": gc.get_providers(),
        "gc_sha256": gc_sha,
        "dr_sha256": dr_sha,
        "epsilon": EPSILON,
        "fixtures": records,
    }
    if args.output:
        args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"runtime": report["runtime"], "fixtures": len(records)}))


if __name__ == "__main__":
    main()
