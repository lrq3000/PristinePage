"""Authored-page design study for a bounded GCDRNet illumination/appearance path.

This is evidence and design only. It uses the existing private GC/DR graphs and
the already installed desktop ONNX Runtime 1.26.0 oracle; no provider, registry,
UI, persistence, model download or device operation is added. It generates six
deterministic synthetic pages, evaluates the GC-only product field at strengths
0.25/0.5/0.75 with and without an auto-protection mask (highlight and local-detail
protection), the low-opacity GC+DR image, no correction, and an independent
arithmetic port of the existing classical `paper_gain_v1` comparator.

The metrics are defined by the script and the proposed coordinator thresholds are
recorded in the candidate profile; they are not accepted thresholds.
"""

from __future__ import annotations

import argparse
from difflib import SequenceMatcher
import json
import math
import shutil
import subprocess
from pathlib import Path
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(Path(__file__).resolve().parent))
from probe_gcdrnet_cpu import compose  # noqa: E402

FIXTURES = [
    ("white-faint-pencil", 320, 240, "faint pencil note"),
    ("cream-dark-ink", 300, 220, "dark ink 1234"),
    ("colored-content", 320, 240, "color 2026"),
    ("shadow-gradient", 320, 240, "shadow gradient"),
    ("low-contrast-text", 320, 240, "low contrast text"),
    ("large-soft-shadow", 360, 260, "large soft shadow"),
]
STRENGTHS = (0.75, 0.5, 0.25)
TESSERACT = shutil.which("tesseract")


def y8(rgb: np.ndarray) -> np.ndarray:
    red = rgb[..., 0].astype(np.int32)
    green = rgb[..., 1].astype(np.int32)
    blue = rgb[..., 2].astype(np.int32)
    return (77 * red + 150 * green + 29 * blue) // 256


def round_byte(values: np.ndarray) -> np.ndarray:
    return np.clip(np.floor(values + 0.5), 0, 255).astype(np.uint8)


def mask_from_draw(width: int, height: int, draw, color=255) -> np.ndarray:
    image = Image.new("L", (width, height), 0)
    draw(ImageDraw.Draw(image), color)
    return np.asarray(image, dtype=np.uint8) > 0


def make_page(kind: str, width: int, height: int) -> tuple[np.ndarray, dict[str, np.ndarray], tuple[int, int, int, int], str]:
    font = ImageFont.load_default(size=28)
    small = ImageFont.load_default(size=20)
    paper = (245, 243, 238)
    image = Image.new("RGB", (width, height), paper)
    draw = ImageDraw.Draw(image)
    faint_mask = np.zeros((height, width), dtype=bool)
    text_mask = np.zeros((height, width), dtype=bool)
    color_mask = np.zeros((height, width), dtype=bool)
    crop = (0, 0, width, 110)
    if kind == "white-faint-pencil":
        draw.text((24, 24), "faint pencil note", font=font, fill=(223, 220, 213))
        draw.line([(28, 96), (width - 28, 96)], fill=(221, 218, 211), width=2)
        draw.line([(28, 108), (width - 48, 108)], fill=(219, 216, 209), width=2)
        draw.line([(28, 120), (width - 70, 120)], fill=(222, 219, 212), width=2)
        draw.text((24, 156), "faint print", font=small, fill=(198, 196, 190))
        faint_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, 24), "faint pencil note", font=font, fill=c))
        faint_mask |= mask_from_draw(width, height, lambda d, c: [d.line([(28, y), (width - 28, y)], fill=c, width=2) for y in (96, 108, 120)])
        text_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, 156), "faint print", font=small, fill=c))
        phrase = "faint pencil note"
    elif kind == "cream-dark-ink":
        image.paste((238, 228, 205), (0, 0, width, height))
        draw = ImageDraw.Draw(image)
        draw.text((24, 24), "dark ink 1234", font=font, fill=(35, 30, 28))
        draw.text((24, 78), "cream paper", font=font, fill=(48, 42, 38))
        draw.rectangle([width - 72, height - 66, width - 24, height - 20], fill=(205, 45, 40))
        text_mask |= mask_from_draw(width, height, lambda d, c: [d.text((24, y), text, font=font, fill=c) for y, text in ((24, "dark ink 1234"), (78, "cream paper"))])
        color_mask |= mask_from_draw(width, height, lambda d, c: d.rectangle([width - 72, height - 66, width - 24, height - 20], fill=c))
        crop = (0, 0, width, 115)
        phrase = "dark ink 1234"
    elif kind == "colored-content":
        draw.text((24, 24), "color 2026", font=font, fill=(145, 25, 25))
        for x, y, color in ((26, 100, (220, 40, 40)), (86, 100, (40, 185, 70)), (146, 100, (45, 70, 215)), (206, 100, (225, 195, 45))):
            draw.rectangle([x, y, x + 40, y + 40], fill=color)
        for y, color in ((170, (160, 30, 30)), (200, (30, 120, 60)), (230, (30, 50, 170))):
            draw.line([(26, y), (width - 30, y)], fill=color, width=4)
        text_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, 24), "color 2026", font=font, fill=c))
        color_mask |= mask_from_draw(width, height, lambda d, c: [d.rectangle([x, y, x + 40, y + 40], fill=c) for x, y in ((26, 100), (86, 100), (146, 100), (206, 100))])
        color_mask |= mask_from_draw(width, height, lambda d, c: [d.line([(26, y), (width - 30, y)], fill=c, width=4) for y in (170, 200, 230)])
        crop = (0, 0, width, 110)
        phrase = "color 2026"
    elif kind == "shadow-gradient":
        draw.text((24, 24), "shadow gradient", font=font, fill=(55, 50, 46))
        draw.text((24, 112), "faint in shadow", font=small, fill=(195, 192, 185))
        text_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, 24), "shadow gradient", font=font, fill=c))
        faint_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, 112), "faint in shadow", font=small, fill=c))
        shade = 0.35 + 0.65 * (np.arange(height)[:, None] / max(1, height - 1))
        rgb = np.asarray(image, dtype=np.float64) * shade[..., None]
        rgb = np.clip(np.rint(rgb), 0, 255).astype(np.uint8)
        shadow_mask = np.broadcast_to(shade < 0.85, (height, width)).copy()
        boundary = shadow_boundary(shadow_mask)
        phrase = "shadow gradient"
        luma = y8(rgb)
        paper_mask = ~(faint_mask | text_mask | color_mask)
        highlight = paper_mask & (luma > 220)
        return rgb, {"faint": faint_mask, "text": text_mask, "color": color_mask, "shadow": shadow_mask, "boundary": boundary, "highlight": highlight, "paper": paper_mask}, crop, phrase
    elif kind == "low-contrast-text":
        draw.text((24, 24), "low contrast text", font=font, fill=(205, 203, 198))
        draw.text((24, 80), "faint words here", font=small, fill=(212, 210, 205))
        for y in (118, 126, 134):
            draw.line([(28, y), (width - 40, y)], fill=(225, 223, 218), width=1)
        text_mask |= mask_from_draw(width, height, lambda d, c: [d.text((24, y), text, font=font if y == 24 else small, fill=c) for y, text in ((24, "low contrast text"), (80, "faint words here"))])
        faint_mask |= mask_from_draw(width, height, lambda d, c: [d.line([(28, y), (width - 40, y)], fill=c, width=1) for y in (118, 126, 134)])
        crop = (0, 0, width, 112)
        phrase = "low contrast text"
    elif kind == "large-soft-shadow":
        draw.text((24, 24), "large soft shadow", font=font, fill=(42, 38, 34))
        draw.text((24, height - 38), "faint 2026", font=small, fill=(200, 198, 192))
        draw.rectangle([width - 86, height - 92, width - 36, height - 42], fill=(205, 45, 40))
        text_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, 24), "large soft shadow", font=font, fill=c))
        faint_mask |= mask_from_draw(width, height, lambda d, c: d.text((24, height - 38), "faint 2026", font=small, fill=c))
        color_mask |= mask_from_draw(width, height, lambda d, c: d.rectangle([width - 86, height - 92, width - 36, height - 42], fill=c))
        yy, xx = np.mgrid[0:height, 0:width]
        d = np.sqrt(((xx - width / 2) / (width * 0.48)) ** 2 + ((yy - height / 2) / (height * 0.45)) ** 2)
        shade = 0.25 + 0.75 * np.clip(d, 0, 1)
        rgb = np.asarray(image, dtype=np.float64) * shade[..., None]
        rgb = np.clip(np.rint(rgb), 0, 255).astype(np.uint8)
        shadow_mask = shade < 0.80
        boundary = shadow_boundary(shadow_mask)
        phrase = "large soft shadow"
        luma = y8(rgb)
        paper_mask = ~(faint_mask | text_mask | color_mask)
        highlight = paper_mask & (luma > 220)
        crop = (0, 0, width, 112)
        return rgb, {"faint": faint_mask, "text": text_mask, "color": color_mask, "shadow": shadow_mask, "boundary": boundary, "highlight": highlight, "paper": paper_mask}, crop, phrase
    else:
        raise ValueError(kind)
    rgb = np.asarray(image, dtype=np.uint8)
    luma = y8(rgb)
    paper_mask = ~(faint_mask | text_mask | color_mask)
    return rgb, {
        "faint": faint_mask, "text": text_mask, "color": color_mask,
        "shadow": np.zeros((height, width), dtype=bool),
        "boundary": np.zeros((height, width), dtype=bool),
        "highlight": paper_mask & (luma > 220), "paper": paper_mask,
    }, crop, phrase


def shadow_boundary(mask: np.ndarray) -> np.ndarray:
    inner = mask.copy()
    for shift, axis in ((1, 0), (-1, 0), (1, 1), (-1, 1)):
        inner &= np.roll(mask, shift, axis=axis)
    return mask & ~inner


def background(luma: np.ndarray) -> np.ndarray:
    padded = np.pad(luma, 3, mode="edge")
    windows = np.lib.stride_tricks.sliding_window_view(padded, (7, 7)).reshape(luma.shape[0], luma.shape[1], 49)
    return np.median(windows, axis=2)


def local_contrast(image: np.ndarray, mask: np.ndarray, reference: np.ndarray | None = None) -> float:
    if not mask.any():
        return 0.0
    luma = y8(image).astype(np.float64)
    reference = background(luma) if reference is None else reference
    return float(np.abs(luma[mask] - reference[mask]).mean())


def srgb_to_lab(rgb: np.ndarray) -> np.ndarray:
    values = rgb.astype(np.float64) / 255.0
    linear = np.where(values <= 0.04045, values / 12.92, ((values + 0.055) / 1.055) ** 2.4)
    matrix = np.array([[0.4124564, 0.3575761, 0.1804375], [0.2126729, 0.7151522, 0.0721750], [0.0193339, 0.1191920, 0.9503041]])
    xyz = linear @ matrix.T
    xyz /= np.array([0.95047, 1.0, 1.08883])
    f = np.where(xyz > 0.008856, np.cbrt(xyz), 7.787 * xyz + 16.0 / 116.0)
    return np.stack((116 * f[..., 1] - 16, 500 * (f[..., 0] - f[..., 1]), 200 * (f[..., 1] - f[..., 2])), axis=-1)


def delta_e(left: np.ndarray, right: np.ndarray, mask: np.ndarray) -> tuple[float, float]:
    if not mask.any():
        return 0.0, 0.0
    distance = np.linalg.norm(srgb_to_lab(left) - srgb_to_lab(right), axis=-1)
    return float(distance[mask].mean()), float(distance[mask].max())


def text_similarity(image: np.ndarray, crop: tuple[int, int, int, int], phrase: str) -> tuple[float, str]:
    if TESSERACT is None:
        return 0.0, "tesseract-absent"
    x0, y0, x1, y1 = crop
    path = Path(__file__).with_name("_ocr.png")
    Image.fromarray(image[y0:y1, x0:x1]).save(path)
    try:
        result = subprocess.run([TESSERACT, str(path), "stdout", "--psm", "6"], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=20)
        text = " ".join(result.stdout.split()).strip().lower()
    except Exception:
        text = ""
    finally:
        path.unlink(missing_ok=True)
    normalized = " ".join(phrase.lower().split())
    return SequenceMatcher(None, normalized, text).ratio(), text


def auto_protection(image: np.ndarray) -> np.ndarray:
    luma = y8(image).astype(np.float64)
    high = np.clip((luma - 195.0) / 45.0, 0.0, 1.0)
    padded = np.pad(luma, 2, mode="edge")
    windows = np.lib.stride_tricks.sliding_window_view(padded, (5, 5)).reshape(luma.shape[0], luma.shape[1], 25)
    detail = np.clip((windows.max(axis=2) - windows.min(axis=2) - 12.0) / 28.0, 0.0, 1.0)
    maximum = image.max(axis=2).astype(np.float64)
    minimum = image.min(axis=2).astype(np.float64)
    chroma = np.clip((maximum - minimum - 20.0) / 60.0, 0.0, 1.0)
    return np.maximum(np.maximum(high, detail), chroma)


def gc_only(source: np.ndarray, result: dict, strength: float, protection: np.ndarray | None) -> np.ndarray:
    height, width = source.shape[:2]
    pad_top, pad_left = result["pad_top"], result["pad_left"]
    field = result["shadow"][0, :, pad_top : pad_top + height, pad_left : pad_left + width].astype(np.float64)
    gain = np.clip(1.0 / np.maximum(field, 1.0 / 255.0), 1.0, 3.0)
    source_bgr = source[:, :, ::-1].transpose(2, 0, 1).astype(np.float64)
    candidate_bgr = np.clip(np.floor(source_bgr * gain + 0.5), 0, 255)
    candidate = candidate_bgr[::-1].transpose(1, 2, 0)
    p = np.zeros((height, width)) if protection is None else protection
    alpha = strength * (1.0 - p)
    mixed = (1.0 - alpha[..., None]) * source.astype(np.float64) + alpha[..., None] * candidate
    return np.clip(np.floor(mixed + 0.5), 0, 255).astype(np.uint8)


def mix(source: np.ndarray, result: np.ndarray, strength: float) -> np.ndarray:
    mixed = (1.0 - strength) * source.astype(np.float64) + strength * result.astype(np.float64)
    return np.clip(np.floor(mixed + 0.5), 0, 255).astype(np.uint8)


def paper_gain(source: np.ndarray, target: int = 245, max_gain: float = 3.0, strength: float = 1.0) -> np.ndarray:
    """Independent arithmetic port of the shipped `paper_gain_v1`; exact Kotlin bytes are not claimed."""
    height, width = source.shape[:2]
    luma = y8(source)
    side = max(16, (max(width, height) + 39) // 40)
    gw, gh = (width + side - 1) // side, (height + side - 1) // side
    paper = np.zeros((gh, gw, 3), dtype=np.float64)
    levels = np.zeros((gh, gw), dtype=np.int32)
    flat = np.zeros((gh, gw), dtype=bool)
    for by in range(gh):
        for bx in range(gw):
            x0, y0 = bx * side, by * side
            x1, y1 = min(width, x0 + side), min(height, y0 + side)
            cell = luma[y0:y1, x0:x1]
            rgb = source[y0:y1, x0:x1]
            count = cell.size
            histogram = np.bincount(cell.ravel(), minlength=256)
            median = int(np.searchsorted(np.cumsum(histogram), (count + 1) // 2, side="left"))
            cumulative = 0
            cutoff = 0
            for value in range(255, -1, -1):
                cumulative += histogram[value]
                if 4 * cumulative >= count:
                    cutoff = value
                    break
            selected = cell >= cutoff
            means = rgb[selected].mean(axis=0)
            paper[by, bx] = means
            levels[by, bx] = y8(np.rint(means).astype(np.uint8)[None, None, :])[0, 0]
            flat[by, bx] = levels[by, bx] - median <= 6
    typical = int(np.sort(levels.ravel())[levels.size // 2])
    valid = (levels >= 0.7 * typical) | (flat & (levels >= 0.3 * typical))
    if not valid.any():
        paper[:] = typical
    else:
        while not valid.all():
            frozen = valid.copy()
            for y in range(gh):
                for x in range(gw):
                    if frozen[y, x]:
                        continue
                    neighbours = []
                    for dy in (-1, 0, 1):
                        for dx in (-1, 0, 1):
                            nx, ny = x + dx, y + dy
                            if 0 <= nx < gw and 0 <= ny < gh and frozen[ny, nx]:
                                neighbours.append(paper[ny, nx])
                    if neighbours:
                        paper[y, x] = np.mean(neighbours, axis=0)
                        valid[y, x] = True
    for _ in range(2):
        smoothed = paper.copy()
        for y in range(gh):
            for x in range(gw):
                y0, y1 = max(0, y - 1), min(gh, y + 2)
                x0, x1 = max(0, x - 1), min(gw, x + 2)
                smoothed[y, x] = paper[y0:y1, x0:x1].mean(axis=(0, 1))
        paper = smoothed
    gains = np.clip(target / np.maximum(1.0, paper), 1.0, max_gain)
    ys, xs = np.mgrid[0:height, 0:width]
    u = np.clip((xs + 0.5) / side - 0.5, 0, gw - 1)
    v = np.clip((ys + 0.5) / side - 0.5, 0, gh - 1)
    x0 = np.floor(u).astype(int); x1 = np.minimum(x0 + 1, gw - 1)
    y0 = np.floor(v).astype(int); y1 = np.minimum(y0 + 1, gh - 1)
    tx = u - x0; ty = v - y0
    sampled = np.empty((height, width, 3))
    for c in range(3):
        tl = gains[y0, x0, c]; tr = gains[y0, x1, c]; bl = gains[y1, x0, c]; br = gains[y1, x1, c]
        left = tl + (bl - tl) * ty
        right = tr + (br - tr) * ty
        sampled[..., c] = left + (right - left) * tx
    candidate = np.clip(np.floor(source.astype(np.float64) * sampled + 0.5), 0, 255)
    mixed = (1.0 - strength) * source.astype(np.float64) + strength * candidate
    return np.clip(np.floor(mixed + 0.5), 0, 255).astype(np.uint8)


def metrics(source: np.ndarray, output: np.ndarray, masks: dict[str, np.ndarray], crop, phrase: str) -> dict[str, object]:
    source_luma = y8(source).astype(np.float64)
    output_luma = y8(output).astype(np.float64)
    source_bg = background(source_luma)
    output_bg = background(output_luma)
    content = masks["faint"] | masks["text"] | masks["color"]
    source_clipped = np.any((source == 0) | (source == 255), axis=2)
    output_clipped = np.any((output == 0) | (output == 255), axis=2)
    content_clip = output_clipped & content & ~source_clipped
    faint_src = local_contrast(source, masks["faint"], source_bg)
    faint_out = local_contrast(output, masks["faint"], output_bg)
    text_src = local_contrast(source, masks["text"], source_bg)
    text_out = local_contrast(output, masks["text"], output_bg)
    color_mean, color_max = delta_e(source, output, masks["color"])
    source_similarity, source_text = text_similarity(source, crop, phrase)
    output_similarity, output_text = text_similarity(output, crop, phrase)
    boundary = masks["boundary"]
    halo = float(np.maximum(output_luma - output_bg, 0)[boundary].mean()) if boundary.any() else 0.0
    return {
        "white_clip_fraction": round(float((output == 255).mean()), 4),
        "black_clip_fraction": round(float((output == 0).mean()), 4),
        "content_clip_fraction": round(float(content_clip.sum() / max(1, content.sum())), 5),
        "faint_source_contrast": round(faint_src, 2),
        "faint_output_contrast": round(faint_out, 2),
        "faint_retention": round(faint_out / faint_src, 3) if faint_src else 1.0,
        "text_source_contrast": round(text_src, 2),
        "text_output_contrast": round(text_out, 2),
        "text_retention": round(text_out / text_src, 3) if text_src else 1.0,
        "shadow_lift": round(float((output_luma - source_luma)[masks["shadow"]].mean()), 2) if masks["shadow"].any() else 0.0,
        "highlight_lift": round(float((output_luma - source_luma)[masks["highlight"]].mean()), 2) if masks["highlight"].any() else 0.0,
        "color_delta_e_mean": round(color_mean, 2),
        "color_delta_e_max": round(color_max, 2),
        "halo_score": round(halo, 2),
        "ocr_source_similarity": round(source_similarity, 3),
        "ocr_output_similarity": round(output_similarity, 3),
        "ocr_source_text": source_text,
        "ocr_output_text": output_text,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gc", type=Path, required=True)
    parser.add_argument("--dr", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--pages", type=Path)
    args = parser.parse_args()
    import onnxruntime as ort
    ort.disable_telemetry_events()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    gc = ort.InferenceSession(str(args.gc), sess_options=options, providers=["CPUExecutionProvider"])
    dr = ort.InferenceSession(str(args.dr), sess_options=options, providers=["CPUExecutionProvider"])
    if args.pages:
        args.pages.mkdir(parents=True, exist_ok=True)
    records = []
    for kind, width, height, phrase in FIXTURES:
        source, masks, crop, phrase = make_page(kind, width, height)
        result = compose(source.tobytes(), width, height, gc, dr)
        dr_output = np.frombuffer(result["output"], dtype=np.uint8).reshape(height, width, 3)
        protection = auto_protection(source)
        modes = {
            "none": source,
            "paper_gain_1.0": paper_gain(source, strength=1.0),
            "paper_gain_0.5": paper_gain(source, strength=0.5),
            "gc_dr_full": dr_output,
            "gc_dr_mix0.5": mix(source, dr_output, 0.5),
            "gc_dr_mix0.25": mix(source, dr_output, 0.25),
        }
        for strength in STRENGTHS:
            modes[f"gc_mobile_s{strength:g}"] = gc_only(source, result, strength, None)
            modes[f"gc_mobile_protected_s{strength:g}"] = gc_only(source, result, strength, protection)
        fixture = {"fixture": kind, "width": width, "height": height, "modes": {}}
        for name, output in modes.items():
            fixture["modes"][name] = metrics(source, output, masks, crop, phrase)
            if args.pages and name in {"none", "paper_gain_1.0", "gc_dr_full", "gc_mobile_protected_s0.5", "gc_mobile_protected_s0.75"}:
                Image.fromarray(output).save(args.pages / f"{kind}-{name}.png")
        Image.fromarray(source).save(args.pages / f"{kind}-source.png") if args.pages else None
        records.append(fixture)
        print(kind, json.dumps({name: {"white": value["white_clip_fraction"], "content_clip": value["content_clip_fraction"],
                                         "faint": value["faint_retention"], "text": value["text_retention"],
                                         "shadow": value["shadow_lift"], "high": value["highlight_lift"],
                                         "dE": value["color_delta_e_mean"], "halo": value["halo_score"],
                                         "ocr": value["ocr_output_similarity"]}
                                for name, value in fixture["modes"].items()}), flush=True)
    args.output.write_text(json.dumps(records, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"tesseract": TESSERACT, "pillow": Image.__version__}))


if __name__ == "__main__":
    main()
