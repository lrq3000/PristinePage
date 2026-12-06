"""Reproduce the offline coordinator test's crop controls without the model or a Kotlin renderer."""
import hashlib
import numpy as np
from probe_uvdoc_cpu import resize_rgb8


if __name__ == "__main__":
    y = np.arange(3000, dtype=np.uint16)[:, None]
    x = np.arange(4000, dtype=np.uint16)[None, :]
    rgb = np.empty((3000, 4000, 3), dtype=np.uint8)
    rgb[:, :, 0] = x + 3 * y
    rgb[:, :, 1] = 2 * x + y
    rgb[:, :, 2] = 127 + x - y
    print("Full-page RGB8 preview", hashlib.sha256(resize_rgb8(resize_rgb8(rgb, 712, 534), 1024, 768).tobytes()).hexdigest())
    crop = rgb[31:1831, 19:3223]
    working = resize_rgb8(crop, 712, 400)
    bgr = np.ascontiguousarray(working[:, :, ::-1].transpose(2, 0, 1), dtype="<f4") / 255
    print("BGR float32 LE", hashlib.sha256(bgr.tobytes()).hexdigest())
    output = resize_rgb8(working, 1024, 575)
    print("RGB8 preview", hashlib.sha256(output.tobytes()).hexdigest())
