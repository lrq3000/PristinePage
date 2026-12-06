"""Desktop CPU witness for the exact published Paddle UVDoc ONNX; synthetic pixels only."""

import argparse
import hashlib
import json
from pathlib import Path
import time

import numpy as np

EXPECTED_BYTES = 31_684_150
EXPECTED_SHA256 = "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6"


def resize_rgb8(image, width, height):
    """Independent half-pixel/clamped RGB8 oracle, binary64 weights and half-up quantization."""
    h, w, _ = image.shape
    x = np.clip((np.arange(width) + 0.5) * w / width - 0.5, 0, w - 1)
    y = np.clip((np.arange(height) + 0.5) * h / height - 0.5, 0, h - 1)
    i, j = x.astype(int), y.astype(int)
    a, b = (x - i)[None, :, None], (y - j)[:, None, None]
    ii, jj = np.minimum(i + 1, w - 1), np.minimum(j + 1, h - 1)
    value = ((1-a)*(1-b)*image[j[:, None], i] + a*(1-b)*image[j[:, None], ii]
             + (1-a)*b*image[jj[:, None], i] + a*b*image[jj[:, None], ii])
    return np.floor(value + 0.5).clip(0, 255).astype(np.uint8)


def main():
    import onnxruntime as ort

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("asset", type=Path)
    parser.add_argument("--wrapper-fixture", type=Path, help="New private directory for synthetic JVM wrapper parity inputs")
    args = parser.parse_args()
    with args.asset.open("rb") as stream:
        asset = stream.read(EXPECTED_BYTES + 1)
    digest = hashlib.sha256(asset).hexdigest()
    if len(asset) != EXPECTED_BYTES or digest != EXPECTED_SHA256:
        raise SystemExit("Local asset does not match the pinned Paddle UVDoc identity")
    ort.disable_telemetry_events()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    start = time.perf_counter()
    session = ort.InferenceSession(asset, sess_options=options, providers=["CPUExecutionProvider"])
    load_ms = (time.perf_counter() - start) * 1000
    for actual, name in ((session.get_inputs(), "image"), (session.get_outputs(), "fetch_name_0")):
        if len(actual) != 1 or actual[0].name != name or actual[0].type != "tensor(float)":
            raise SystemExit(f"Unexpected graph port: {actual}")
        if len(actual[0].shape) != 4 or actual[0].shape[1] != 3:
            raise SystemExit(f"Unexpected graph shape: {actual[0].shape}")

    observations = []
    for height, width in ((96, 128), (145, 89)):
        coords = np.indices((height, width))
        # Asymmetric colored edges and interior lines make H/W or output-plane mistakes visible.
        image = np.full((1, 3, height, width), 0.62, dtype=np.float32)
        image[0, 0, :, : width // 3] = 0.9
        image[0, 2, :, width // 2 :] = 0.25
        image[0, :, (coords[0] % 15 == 7) & (coords[1] > 8) & (coords[1] < width - 9)] = 0.08
        start = time.perf_counter()
        (output,) = session.run(["fetch_name_0"], {"image": image})
        run_ms = (time.perf_counter() - start) * 1000
        if output.shape != image.shape or output.dtype != np.float32 or not np.isfinite(output).all():
            raise SystemExit("Unexpected output extents, dtype or nonfinite values")
        if output.min() < -1e-6 or output.max() > 1 + 1e-6:
            raise SystemExit("Output left the expected encoded-color range")
        if np.array_equal(output, image):
            raise SystemExit("No output change on synthetic input")
        observations.append({"input_shape": list(image.shape), "output_shape": list(output.shape),
                             "min": float(output.min()), "max": float(output.max()),
                             "mean_abs_change": float(np.mean(np.abs(output - image))), "cpu_run_ms": round(run_ms, 1)})
    # For a shared nonnegative grid sampler, constant ordered planes preserve their ratios even at black outside support.
    markers = np.empty((1, 3, 97, 131), dtype=np.float32)
    markers[0, 0], markers[0, 1], markers[0, 2] = 0.8, 0.4, 0.2
    (sampled,) = session.run(["fetch_name_0"], {"image": markers})
    if sampled.shape != markers.shape or not np.isfinite(sampled).all() or sampled[0, 0].max() <= 0.5:
        raise SystemExit("Constant channel marker control failed")
    ratio_error = max(np.max(np.abs(sampled[0, 0] - 2 * sampled[0, 1])),
                      np.max(np.abs(sampled[0, 1] - 2 * sampled[0, 2])))
    if ratio_error > 1e-6:
        raise SystemExit("Output changed channel order or failed constant-plane ratio")
    # This asymmetrical RGB8 source exercises the reviewed PaddleX wrapper convention through the real graph.
    rgb = np.zeros((3000, 4000, 3), dtype=np.uint8)
    rgb[:, :2000, 0] = 255
    rgb[:, 2000:, 2] = 255
    rgb[:, :, 1] = np.arange(3000, dtype=np.uint16)[:, None] * 2 + np.arange(4000, dtype=np.uint16)[None, :]
    working = resize_rgb8(rgb, 712, 534)
    bgr_chw = np.ascontiguousarray(working[:, :, ::-1].transpose(2, 0, 1)[None], dtype=np.float32) / 255
    (corrected,) = session.run(["fetch_name_0"], {"image": bgr_chw})
    if corrected.shape != bgr_chw.shape or not np.isfinite(corrected).all():
        raise SystemExit("Incorrect bounded tensor result")
    rgb_out = resize_rgb8((corrected[0].transpose(1, 2, 0) * 255).clip(0, 255)[:, :, ::-1].astype(np.uint8), 1024, 768)
    left = rgb_out[384, 128].tolist()
    right = rgb_out[384, -128].tolist()
    if left[::2] != [255, 0] or right[::2] != [0, 255]:
        raise SystemExit(f"Red/blue landmarks were lost or exchanged: {left}, {right}")
    if args.wrapper_fixture is not None:
        args.wrapper_fixture.mkdir(parents=True, exist_ok=False)
        rgb.tofile(args.wrapper_fixture / "oriented.rgb8")
        bgr_chw.astype("<f4").tofile(args.wrapper_fixture / "input.f32le")
        corrected.astype("<f4").tofile(args.wrapper_fixture / "output.f32le")
        rgb_out.tofile(args.wrapper_fixture / "rectified.rgb8")
    print(json.dumps({"runtime": ort.__version__, "providers": session.get_providers(), "asset_sha256": digest,
                      "source_wh": [4000, 3000], "model_wh": [712, 534], "preview_wh": [1024, 768],
                      "input_float_count": int(bgr_chw.size), "output_byte_count": int(rgb_out.size),
                      "preview_sha256": hashlib.sha256(rgb_out.tobytes()).hexdigest(),
                      "red_marker_rgb": left, "blue_marker_rgb": right,
                      "load_ms": round(load_ms, 1), "max_constant_channel_ratio_error": float(ratio_error),
                      "observations": observations}, indent=2))


if __name__ == "__main__":
    main()
