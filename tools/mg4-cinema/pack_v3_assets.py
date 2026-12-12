"""Stage, tight-crop/feather diff masks, verify composites, and generate manifest.json for v3 WebP packing.

Run via Blender headless so fast C PNG I/O + NumPy array ops work with zero external Python packages:
  blender -b -P tools/mg4-cinema/pack_v3_assets.py -- --raw-dir tools/mg4-cinema/frames_v3 --staged-dir tools/mg4-cinema/staged_v3
"""
import argparse
import json
import sys
from pathlib import Path

import bpy
import numpy as np


def load_rgba_top_down(path: Path) -> np.ndarray:
    im = bpy.data.images.load(str(path), check_existing=False)
    w, h = im.size[0], im.size[1]
    arr = np.empty(w * h * 4, dtype=np.float32)
    im.pixels.foreach_get(arr)
    bpy.data.images.remove(im)
    arr = arr.reshape((h, w, 4))
    return arr[::-1].copy()  # row 0 = TOP


def save_rgba_top_down(arr: np.ndarray, out_path: Path):
    h, w, _ = arr.shape
    out_path.parent.mkdir(parents=True, exist_ok=True)
    im = bpy.data.images.new(out_path.stem, width=w, height=h, alpha=True)
    flipped = np.clip(arr[::-1], 0.0, 1.0).astype(np.float32).ravel()
    im.pixels.foreach_set(flipped)
    im.filepath_raw = str(out_path)
    im.file_format = "PNG"
    im.save()
    bpy.data.images.remove(im)


def dilate_max(mask: np.ndarray, radius: int) -> np.ndarray:
    if radius <= 0:
        return mask
    h, w = mask.shape
    pad_x = np.pad(mask, ((0, 0), (radius, radius)), mode="constant")
    acc_x = np.zeros_like(mask)
    for dx in range(-radius, radius + 1):
        acc_x = np.maximum(acc_x, pad_x[:, radius + dx:radius + dx + w])
    pad_y = np.pad(acc_x, ((radius, radius), (0, 0)), mode="constant")
    acc_y = np.zeros_like(mask)
    for dy in range(-radius, radius + 1):
        acc_y = np.maximum(acc_y, pad_y[radius + dy:radius + dy + h, :])
    return acc_y


def box_blur(mask: np.ndarray, radius: int) -> np.ndarray:
    if radius <= 0:
        return mask
    h, w = mask.shape
    pad_x = np.pad(mask, ((0, 0), (radius, radius)), mode="constant")
    acc_x = np.zeros_like(mask)
    for dx in range(-radius, radius + 1):
        acc_x += pad_x[:, radius + dx:radius + dx + w]
    acc_x /= float(2 * radius + 1)
    pad_y = np.pad(acc_x, ((radius, radius), (0, 0)), mode="constant")
    acc_y = np.zeros_like(mask)
    for dy in range(-radius, radius + 1):
        acc_y += pad_y[radius + dy:radius + dy + h, :]
    acc_y /= float(2 * radius + 1)
    return acc_y


def crop_bounds(mask_2d: np.ndarray, pad: int = 8):
    h, w = mask_2d.shape
    ys, xs = np.where(mask_2d)
    if len(xs) == 0:
        return [0, 0, 16, 16]
    x0 = max(0, int(xs.min()) - pad)
    y0 = max(0, int(ys.min()) - pad)
    x1 = min(w, int(xs.max()) + 1 + pad)
    y1 = min(h, int(ys.max()) + 1 + pad)
    # Even align dimensions for crisp WebP chroma subsampling
    x0 = x0 & ~1
    y0 = y0 & ~1
    cw = max(16, (x1 - x0 + 1) & ~1)
    ch = max(16, (y1 - y0 + 1) & ~1)
    if x0 + cw > w:
        x0 = max(0, (w - cw) & ~1)
        cw = min(cw, w - x0)
    if y0 + ch > h:
        y0 = max(0, (h - ch) & ~1)
        ch = min(ch, h - y0)
    return [x0, y0, cw, ch]


def blit_wheel_affine(dst_rgb: np.ndarray, sprite_rgba: np.ndarray, basis: dict):
    """Inverse-map destination pixels inside wheel bbox via 2D affine matrix [center, u, v]."""
    H, W, _ = dst_rgb.shape
    sw_h, sw_w, _ = sprite_rgba.shape
    cx, cy = basis["center"]
    ux, uy = basis["u"]
    vx, vy = basis["v"]
    det = ux * vy - vx * uy
    if abs(det) < 1e-4:
        return
    # Bounds in destination pixel space
    rad_x = abs(ux) + abs(vx) + 4
    rad_y = abs(uy) + abs(vy) + 4
    x0 = max(0, int(cx - rad_x))
    x1 = min(W, int(cx + rad_x) + 1)
    y0 = max(0, int(cy - rad_y))
    y1 = min(H, int(cy + rad_y) + 1)
    if x1 <= x0 or y1 <= y0:
        return

    yy, xx = np.mgrid[y0:y1, x0:x1].astype(np.float32)
    dx = xx - cx
    dy = yy - cy
    # Solve [ux vx; uy vy] * [su; sv] = [dx; dy] where su, sv in [-1..+1]
    su = (vy * dx - vx * dy) / det
    sv = (-uy * dx + ux * dy) / det
    inside = (su >= -1.0) & (su <= 1.0) & (sv >= -1.0) & (sv <= 1.0)

    sx = np.clip(((su + 1.0) * 0.5 * (sw_w - 1)), 0, sw_w - 1).astype(np.int32)
    sy = np.clip(((sv + 1.0) * 0.5 * (sw_h - 1)), 0, sw_h - 1).astype(np.int32)
    samp = sprite_rgba[sy, sx]
    alpha = samp[..., 3:4] * inside[..., None]
    dst_slice = dst_rgb[y0:y1, x0:x1]
    dst_slice[..., :3] = samp[..., :3] * alpha + dst_slice[..., :3] * (1.0 - alpha)


def downsample_half(arr: np.ndarray) -> np.ndarray:
    return arr[0::2, 0::2, :]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--raw-dir", type=Path, required=True)
    parser.add_argument("--staged-dir", type=Path, required=True)
    parser.add_argument("--composite-out", type=Path, default=Path("branding/cinema/v3_composite_check.png"))
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else [])

    raw_dir = args.raw_dir.resolve()
    staged_dir = args.staged_dir.resolve()
    staged_dir.mkdir(parents=True, exist_ok=True)
    raw_manifest = json.loads((raw_dir / "manifest_raw.json").read_text(encoding="utf-8"))
    cfg = json.loads((Path(__file__).resolve().parent / "v3_scene_config.json").read_text(encoding="utf-8"))

    manifest = {
        "version": raw_manifest["version"],
        "paint": raw_manifest["paint"],
        "resolution": raw_manifest["resolution"],
        "tire_radius_m": raw_manifest["tire_radius_m"],
        "driving": {
            "base": {"dark": "drive_body_dark.webp", "light": "drive_body_light.webp"},
            "wheels": raw_manifest["driving"]["wheels"],
            "wheel_sprites": {
                "size": 256,
                "blur_threshold_kmh": cfg["driving"]["blur_threshold_kmh"],
                "dark": {"spin": "drive_wheel_spin_256_dark.webp", "blur": "drive_wheel_blur_256_dark.webp"},
                "light": {"spin": "drive_wheel_spin_256_light.webp", "blur": "drive_wheel_blur_256_light.webp"},
            },
            "glows": {},
        },
        "cruising": {
            "base": {"dark": "cruise_quarter_dark.webp", "light": "cruise_quarter_light.webp"},
            "hero_wheel": raw_manifest["cruising"]["hero_wheel"],
            "wheel_sprites": {
                "size": 512,
                "blur_threshold_kmh": cfg["driving"]["blur_threshold_kmh"],
                "dark": {"spin": "cruise_wheel_hero_spin_512_dark.webp", "blur": "cruise_wheel_hero_blur_512_light.webp".replace("light", "dark")},
                "light": {"spin": "cruise_wheel_hero_spin_512_light.webp", "blur": "cruise_wheel_hero_blur_512_light.webp"},
            },
            "dolly": {
                "duration_ms": cfg["cruising_wheel"]["dolly_duration_ms"],
                "resolution": cfg["cruising_wheel"]["dolly_resolution"],
                "dark": [f"cruise_dolly_{i:02d}_dark.webp" for i in range(1, cfg["cruising_wheel"]["dolly_frames"] + 1)],
                "light": [f"cruise_dolly_{i:02d}_light.webp" for i in range(1, cfg["cruising_wheel"]["dolly_frames"] + 1)],
            },
        },
        "cabin": {
            "native_drive": raw_manifest["cabin"]["native_drive"],
            "base": {"dark": "cabin_top_dark.webp", "light": "cabin_top_light.webp"},
            "anchors": raw_manifest["cabin"]["anchors"],
            "glows": {},
        },
        "parked": {
            "base": {"dark": "parked_base_dark.webp", "light": "parked_base_light.webp"},
            "closures": {},
            "xray": {},
        },
    }

    # 1. Stage direct base plates, wheel sprites, and dolly frames
    direct_files = []
    for theme in ("dark", "light"):
        direct_files += [
            f"drive_body_{theme}.png",
            f"cruise_quarter_{theme}.png",
            f"cabin_top_{theme}.png",
            f"parked_base_{theme}.png",
            f"drive_wheel_spin_256_{theme}.png",
            f"drive_wheel_blur_256_{theme}.png",
            f"cruise_wheel_hero_spin_512_{theme}.png",
            f"cruise_wheel_hero_blur_512_{theme}.png",
        ] + [f"cruise_dolly_{i:02d}_{theme}.png" for i in range(1, cfg["cruising_wheel"]["dolly_frames"] + 1)]

    import shutil
    for fname in direct_files:
        src = raw_dir / fname
        if src.exists():
            shutil.copy2(src, staged_dir / fname)

    # 2. Tight-crop Driving additive glows
    for gkey in ("headlight", "taillight", "brake", "turn_l", "turn_r"):
        manifest["driving"]["glows"][gkey] = {}
        for theme in ("dark", "light"):
            src = raw_dir / f"drive_glow_{gkey}_{theme}.png"
            if not src.exists():
                continue
            arr = load_rgba_top_down(src)
            lum = np.max(arr[..., :3], axis=-1)
            box = crop_bounds(lum > 0.015, pad=8)
            x, y, w, h = box
            crop = arr[y:y + h, x:x + w].copy()
            crop[..., 3] = 1.0
            save_rgba_top_down(crop, staged_dir / f"drive_glow_{gkey}_{theme}.png")
            manifest["driving"]["glows"][gkey][theme] = {
                "file": f"drive_glow_{gkey}_{theme}.webp",
                "crop": box,
            }

    # 3. Tight-crop Cabin 5 thermal masks
    for mkey in ("defrost_front", "seat_drv", "seat_pas", "wheel", "zone_air"):
        src = raw_dir / f"cabin_glow_{mkey}.png"
        if not src.exists():
            continue
        arr = load_rgba_top_down(src)
        box = crop_bounds(arr[..., 3] > 0.008, pad=8)
        x, y, w, h = box
        save_rgba_top_down(arr[y:y + h, x:x + w], staged_dir / f"cabin_glow_{mkey}.png")
        manifest["cabin"]["glows"][mkey] = {
            "file": f"cabin_glow_{mkey}.webp",
            "crop": box,
        }

    # 4. Parked closures: diff vs parked_base + core dilate + soft 6px feather + tight crop
    base_cache = {}
    for theme in ("dark", "light"):
        base_cache[theme] = load_rgba_top_down(raw_dir / f"parked_base_{theme}.png")

    for cid in ("fl", "fr", "rl", "rr", "bonnet", "boot"):
        manifest["parked"]["closures"][cid] = {}
        for theme in ("dark", "light"):
            src = raw_dir / f"parked_open_{cid}_{theme}.png"
            if not src.exists():
                continue
            open_arr = load_rgba_top_down(src)
            diff = np.max(np.abs(open_arr[..., :3] - base_cache[theme][..., :3]), axis=-1)
            core = dilate_max((diff > 0.024).astype(np.float32), radius=3)
            skirt = box_blur(box_blur(core, radius=3), radius=3)
            alpha = np.clip(np.maximum((diff > 0.032).astype(np.float32), skirt * 1.15), 0.0, 1.0)
            box = crop_bounds(alpha > 0.012, pad=4)
            x, y, w, h = box
            crop = open_arr[y:y + h, x:x + w].copy()
            crop[..., 3] = alpha[y:y + h, x:x + w]
            save_rgba_top_down(crop, staged_dir / f"parked_open_{cid}_{theme}.png")
            manifest["parked"]["closures"][cid][theme] = {
                "file": f"parked_open_{cid}_{theme}.webp",
                "crop": box,
            }

    # 5. Tight-crop Parked X-Ray overlays
    for xkey in ("battery", "tpms_fl", "tpms_fr", "tpms_rl", "tpms_rr"):
        src = raw_dir / f"parked_xray_{xkey}.png"
        if not src.exists():
            continue
        arr = load_rgba_top_down(src)
        box = crop_bounds(arr[..., 3] > 0.012, pad=8)
        x, y, w, h = box
        save_rgba_top_down(arr[y:y + h, x:x + w], staged_dir / f"parked_xray_{xkey}.png")
        manifest["parked"]["xray"][xkey] = {
            "file": f"parked_xray_{xkey}.webp",
            "crop": box,
        }

    (staged_dir / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")

    # 6. Composite verification image (2x2 @ 960x360 each -> 1920x720)
    # Panel 1: Driving Dark + FL/RL wheels + brake/headlight/turn_r ADD glows
    p1 = load_rgba_top_down(raw_dir / "drive_body_dark.png")[..., :3].copy()
    w256 = load_rgba_top_down(raw_dir / "drive_wheel_spin_256_dark.png")
    for wkey in ("rl", "fl"):
        blit_wheel_affine(p1, w256, manifest["driving"]["wheels"][wkey])
    for gkey in ("headlight", "brake", "turn_r"):
        ginfo = manifest["driving"]["glows"].get(gkey, {}).get("dark")
        if ginfo:
            x, y, w, h = ginfo["crop"]
            g_arr = load_rgba_top_down(staged_dir / f"drive_glow_{gkey}_dark.png")
            p1[y:y + h, x:x + w] = np.clip(p1[y:y + h, x:x + w] + g_arr[..., :3], 0.0, 1.0)

    # Panel 2: Cruising Light + 512 hero wheel
    p2 = load_rgba_top_down(raw_dir / "cruise_quarter_light.png")[..., :3].copy()
    w512 = load_rgba_top_down(raw_dir / "cruise_wheel_hero_spin_512_light.png")
    blit_wheel_affine(p2, w512, manifest["cruising"]["hero_wheel"])

    # Panel 3: Cabin Dark + Thermal glow masks
    p3 = load_rgba_top_down(raw_dir / "cabin_top_dark.png")[..., :3].copy()
    cabin_tints = {
        "defrost_front": np.array([0.0, 0.88, 1.0], dtype=np.float32),
        "zone_air": np.array([0.05, 0.72, 1.0], dtype=np.float32),
        "seat_drv": np.array([1.0, 0.42, 0.08], dtype=np.float32),
        "wheel": np.array([1.0, 0.56, 0.10], dtype=np.float32),
    }
    for mkey, tint in cabin_tints.items():
        minfo = manifest["cabin"]["glows"].get(mkey)
        if minfo:
            x, y, w, h = minfo["crop"]
            m_arr = load_rgba_top_down(staged_dir / f"cabin_glow_{mkey}.png")
            a = m_arr[..., 3:4] * 0.65
            p3[y:y + h, x:x + w] = np.clip(p3[y:y + h, x:x + w] + m_arr[..., :3] * tint * a, 0.0, 1.0)

    # Panel 4: Parked Light + FL, Bonnet, Boot cropped closures + Battery & TPMS X-Ray
    p4 = base_cache["light"][..., :3].copy()
    for cid in ("boot", "fl", "bonnet"):
        cinfo = manifest["parked"]["closures"].get(cid, {}).get("light")
        if cinfo:
            x, y, w, h = cinfo["crop"]
            c_arr = load_rgba_top_down(staged_dir / f"parked_open_{cid}_light.png")
            a = c_arr[..., 3:4]
            p4[y:y + h, x:x + w] = c_arr[..., :3] * a + p4[y:y + h, x:x + w] * (1.0 - a)
    for xkey in ("battery", "tpms_fl", "tpms_fr", "tpms_rl", "tpms_rr"):
        xinfo = manifest["parked"]["xray"].get(xkey)
        if xinfo:
            x, y, w, h = xinfo["crop"]
            x_arr = load_rgba_top_down(staged_dir / f"parked_xray_{xkey}.png")
            a = x_arr[..., 3:4] * 0.68
            p4[y:y + h, x:x + w] = x_arr[..., :3] * a + p4[y:y + h, x:x + w] * (1.0 - a)

    def pad_rgba(rgb):
        out = np.ones((rgb.shape[0], rgb.shape[1], 4), dtype=np.float32)
        out[..., :3] = rgb
        return downsample_half(out)

    top_row = np.concatenate([pad_rgba(p1), pad_rgba(p2)], axis=1)
    bot_row = np.concatenate([pad_rgba(p3), pad_rgba(p4)], axis=1)
    comp = np.concatenate([top_row, bot_row], axis=0)
    save_rgba_top_down(comp, args.composite_out.resolve())
    print(f"STAGED_MANIFEST={staged_dir / 'manifest.json'}", flush=True)
    print(f"COMPOSITE_CHECK={args.composite_out.resolve()}", flush=True)


if __name__ == "__main__":
    main()
