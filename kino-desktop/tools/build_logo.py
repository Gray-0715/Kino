"""Enhance Kino's original red-cat + play logo (assets/logo/logo.png) to be BIGGER and BRIGHTER
without altering the original artwork, and generate all Windows (.ico + PNGs) and Android
(adaptive foreground, monochrome, splash) icon assets."""
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

DESKTOP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO_ROOT = os.path.dirname(DESKTOP_ROOT)
LOGO_SRC = os.path.join(DESKTOP_ROOT, "assets", "logo", "logo.png")
MASTER_DIR = os.path.join(REPO_ROOT, "assets", "logo")
WIN_ICON_DIR = os.path.join(DESKTOP_ROOT, "src", "main", "resources", "icons")
ANDROID_RES_DIR = os.path.join(REPO_ROOT, "kino-player", "app", "src", "main", "res")


def extract_original_glyph_mask(src_path: str) -> Image.Image:
    """Extracts the exact red cat + play glyph mask from the original logo.png, cropped tightly to its bbox."""
    im = Image.open(src_path).convert("RGB")
    arr = np.array(im, dtype=np.float32)
    r, g, b = arr[:, :, 0], arr[:, :, 1], arr[:, :, 2]
    # Redness intensity cleanly isolates the red cat + play glyph from the dark background
    red_strength = np.clip(r - 0.55 * np.maximum(g, b), 0.0, 255.0)
    # Normalize smoothly with a clean floor to remove JPEG/dark-bg haze while keeping crisp AA edges
    norm = np.clip((red_strength - 14.0) / 145.0, 0.0, 1.0)
    # Slight gamma boost to brighten thin whiskers & tail strokes without changing shape
    alpha = np.clip(np.power(norm, 0.78) * 255.0, 0.0, 255.0).astype(np.uint8)

    ys, xs = np.where(alpha > 20)
    pad = 8
    y0 = max(0, int(ys.min()) - pad)
    y1 = min(alpha.shape[0], int(ys.max()) + pad + 1)
    x0 = max(0, int(xs.min()) - pad)
    x1 = min(alpha.shape[1], int(xs.max()) + pad + 1)

    cropped = alpha[y0:y1, x0:x1]
    # Make square centered so aspect ratio is 100% preserved
    h, w = cropped.shape
    side = max(h, w)
    sq = np.zeros((side, side), dtype=np.uint8)
    oy = (side - h) // 2
    ox = (side - w) // 2
    sq[oy:oy + h, ox:ox + w] = cropped
    return Image.fromarray(sq, "L")


def make_bright_red_gradient(size: int, top_rgb=(255, 56, 68), mid_rgb=(255, 32, 46), bot_rgb=(229, 9, 20)) -> Image.Image:
    y = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None]
    x = np.linspace(0.0, 1.0, size, dtype=np.float32)[None, :]
    t = np.clip(0.75 * y + 0.25 * x, 0.0, 1.0)
    r = np.where(t < 0.5, top_rgb[0] + (mid_rgb[0] - top_rgb[0]) * (t * 2), mid_rgb[0] + (bot_rgb[0] - mid_rgb[0]) * ((t - 0.5) * 2))
    g = np.where(t < 0.5, top_rgb[1] + (mid_rgb[1] - top_rgb[1]) * (t * 2), mid_rgb[1] + (bot_rgb[1] - mid_rgb[1]) * ((t - 0.5) * 2))
    b = np.where(t < 0.5, top_rgb[2] + (mid_rgb[2] - top_rgb[2]) * (t * 2), mid_rgb[2] + (bot_rgb[2] - mid_rgb[2]) * ((t - 0.5) * 2))
    arr = np.stack([np.clip(r, 0, 255), np.clip(g, 0, 255), np.clip(b, 0, 255)], axis=-1).astype(np.uint8)
    return Image.fromarray(arr, "RGB").convert("RGBA")


def build_glyph_on_canvas(
    glyph_mask_sq: Image.Image,
    size: int,
    fill_ratio: float,
    boost_strokes: bool = True,
    with_background: bool = True,
    rounded: bool = True,
    glow_strength: float = 0.65,
    monochrome: bool = False,
) -> Image.Image:
    ss = 4 if size <= 64 else 2
    S = size * ss

    target = max(1, int(round(S * fill_ratio)))
    resized_mask = glyph_mask_sq.resize((target, target), Image.Resampling.LANCZOS)

    # Subtle stroke thickening for small icons so whiskers, ears & tail remain razor-clear at 16px
    if boost_strokes:
        k = 5 if size <= 32 else 3
        dilated = resized_mask.filter(ImageFilter.MaxFilter(k))
        # Blend dilated & original so proportions stay faithful to the original artwork
        a_orig = np.array(resized_mask, dtype=np.float32)
        a_dil = np.array(dilated, dtype=np.float32)
        blend_w = 0.65 if size <= 32 else 0.35
        merged = np.clip(a_orig * (1.0 - blend_w) + a_dil * blend_w, 0.0, 255.0)
        # Boost mid-tones for extra punch
        merged = np.clip(np.power(merged / 255.0, 0.72) * 255.0, 0.0, 255.0).astype(np.uint8)
        resized_mask = Image.fromarray(merged, "L")

    full_mask = Image.new("L", (S, S), 0)
    off = (S - target) // 2
    full_mask.paste(resized_mask, (off, off))

    if monochrome:
        out = Image.new("RGBA", (S, S), (255, 255, 255, 255))
        out.putalpha(full_mask)
        return out.resize((size, size), Image.Resampling.LANCZOS)

    if with_background:
        canvas = Image.new("RGBA", (S, S), (10, 10, 13, 255))
        # Soft radial crimson backlight behind the original cat
        bg_glow = Image.new("L", (S, S), 0)
        ImageDraw.Draw(bg_glow).ellipse([S * 0.10, S * 0.10, S * 0.90, S * 0.90], fill=115)
        bg_glow = bg_glow.filter(ImageFilter.GaussianBlur(S * 0.14))
        bg_glow_rgba = Image.new("RGBA", (S, S), (229, 9, 20, 255))
        bg_glow_rgba.putalpha(bg_glow)
        canvas = Image.alpha_composite(canvas, bg_glow_rgba)
    else:
        canvas = Image.new("RGBA", (S, S), (0, 0, 0, 0))

    # Luminous red outer glow following the exact contours of the original cat & play button
    glyph_glow = full_mask.filter(ImageFilter.GaussianBlur(S * 0.026))
    gg_rgba = Image.new("RGBA", (S, S), (255, 45, 58, 255))
    gg_rgba.putalpha(glyph_glow.point(lambda p: int(min(255, p * glow_strength))))
    canvas = Image.alpha_composite(canvas, gg_rgba)

    # Vivid bright red gradient (#FF3844 -> #FF202E -> #E50914) applied to exact original glyph
    grad = make_bright_red_gradient(S)
    grad.putalpha(full_mask)
    canvas = Image.alpha_composite(canvas, grad)

    if with_background and rounded:
        rmask = Image.new("L", (S, S), 0)
        r = max(2, int(round(S * 0.22)))
        ImageDraw.Draw(rmask).rounded_rectangle([0, 0, S - 1, S - 1], radius=r, fill=255)
        canvas.putalpha(rmask)

    return canvas.resize((size, size), Image.Resampling.LANCZOS)


def main():
    os.makedirs(MASTER_DIR, exist_ok=True)
    os.makedirs(WIN_ICON_DIR, exist_ok=True)

    glyph = extract_original_glyph_mask(LOGO_SRC)

    # Render 2 enhanced variants of the ORIGINAL logo for side-by-side comparison
    va = build_glyph_on_canvas(glyph, 512, fill_ratio=0.86, boost_strokes=False, glow_strength=0.50)
    vb = build_glyph_on_canvas(glyph, 512, fill_ratio=0.87, boost_strokes=True, glow_strength=0.70)
    va.save(os.path.join(MASTER_DIR, "variant-a-original-bright.png"), optimize=True)
    vb.save(os.path.join(MASTER_DIR, "variant-b-original-luminous.png"), optimize=True)

    sheet = Image.new("RGBA", (1120, 660), (20, 20, 26, 255))
    sheet.paste(va, (32, 32), va)
    sheet.paste(vb, (576, 32), vb)
    for idx, boost in enumerate([False, True]):
        x0 = 32 + idx * 544
        for s, dx in [(64, 0), (48, 84), (32, 152), (16, 204)]:
            sm = build_glyph_on_canvas(glyph, s, fill_ratio=0.87, boost_strokes=boost, glow_strength=0.70 if boost else 0.50)
            sheet.paste(sm, (x0 + dx, 570 + (64 - s) // 2), sm)
    sheet.save(os.path.join(MASTER_DIR, "variants-compare.png"), optimize=True)

    # Chosen winner: Variant B (exact original cat+play artwork, bigger 87% fill, brighter #FF3844->#E50914 gradient + crisp small-size readability)
    for s in (256, 64, 32):
        build_glyph_on_canvas(glyph, s, fill_ratio=0.87, boost_strokes=True, glow_strength=0.70).save(
            os.path.join(WIN_ICON_DIR, f"kino-{s}.png"), optimize=True
        )

    ico_sizes = [16, 24, 32, 48, 64, 128, 256]
    ico_frames = [
        build_glyph_on_canvas(glyph, s, fill_ratio=0.87, boost_strokes=True, glow_strength=0.70)
        for s in ico_sizes
    ]
    ico_path = os.path.join(WIN_ICON_DIR, "kino.ico")
    ico_frames[-1].save(
        ico_path,
        format="ICO",
        sizes=[(s, s) for s in ico_sizes],
        append_images=ico_frames[:-1],
    )
    print(f"Wrote Windows icon {ico_path} ({os.path.getsize(ico_path)} bytes) from original logo.png")

    # Android adaptive icon foreground (fits 66/108dp safe zone -> ~0.64 fill), monochrome, and splash
    densities = {
        "mdpi": (108, 192),
        "hdpi": (162, 288),
        "xhdpi": (216, 384),
        "xxhdpi": (324, 480),
        "xxxhdpi": (432, 576),
    }
    for bucket, (fg_px, splash_px) in densities.items():
        d_dir = os.path.join(ANDROID_RES_DIR, f"drawable-{bucket}")
        os.makedirs(d_dir, exist_ok=True)
        build_glyph_on_canvas(glyph, fg_px, fill_ratio=0.65, boost_strokes=True, with_background=False, glow_strength=0.65).save(
            os.path.join(d_dir, "ic_launcher_foreground.png"), optimize=True
        )
        build_glyph_on_canvas(glyph, fg_px, fill_ratio=0.65, boost_strokes=True, with_background=False, monochrome=True).save(
            os.path.join(d_dir, "ic_launcher_monochrome.png"), optimize=True
        )
        build_glyph_on_canvas(glyph, splash_px, fill_ratio=0.72, boost_strokes=True, with_background=False, glow_strength=0.65).save(
            os.path.join(d_dir, "ic_splash_logo.png"), optimize=True
        )
    print(f"Wrote Android adaptive icons from original logo.png into {ANDROID_RES_DIR}")


if __name__ == "__main__":
    main()
