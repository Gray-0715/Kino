"""Generate Kino Desktop (.ico + PNGs) and Android (adaptive foreground/monochrome/splash) icons
from the master vector cat + play geometry (85% Windows canvas fill, 66dp Android adaptive safe zone)."""
import os
import math
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

DESKTOP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO_ROOT = os.path.dirname(DESKTOP_ROOT)
LOGO_DIR = os.path.join(DESKTOP_ROOT, "assets", "logo")
MASTER_DIR = os.path.join(REPO_ROOT, "assets", "logo")
WIN_ICON_DIR = os.path.join(DESKTOP_ROOT, "src", "main", "resources", "icons")
ANDROID_RES_DIR = os.path.join(REPO_ROOT, "kino-player", "app", "src", "main", "res")


def cubic_bezier(p0, p1, p2, p3, steps=28):
    pts = []
    for i in range(steps):
        t = i / float(steps)
        u = 1.0 - t
        x = u**3 * p0[0] + 3 * u**2 * t * p1[0] + 3 * u * t**2 * p2[0] + t**3 * p3[0]
        y = u**3 * p0[1] + 3 * u**2 * t * p1[1] + 3 * u * t**2 * p2[1] + t**3 * p3[1]
        pts.append((x, y))
    return pts


def cat_head_polygon(scale: float, ox: float, oy: float):
    """Smooth continuous cubic-bezier cat head matching assets/logo/kino-logo.svg (1024x1024 space)."""
    def p(x, y):
        return (ox + x * scale, oy + y * scale)

    pts = []
    pts += cubic_bezier(p(512, 222), p(572, 222), p(612, 232), p(650, 248), 20)
    pts.append(p(794, 128))
    pts += cubic_bezier(p(794, 128), p(824, 103), p(866, 121), p(870, 160), 20)
    pts.append(p(894, 420))
    pts += cubic_bezier(p(894, 420), p(914, 486), p(922, 544), p(912, 606), 24)
    pts += cubic_bezier(p(912, 606), p(886, 772), p(728, 914), p(512, 914), 32)
    pts += cubic_bezier(p(512, 914), p(296, 914), p(138, 772), p(112, 606), 32)
    pts += cubic_bezier(p(112, 606), p(102, 544), p(110, 486), p(130, 420), 24)
    pts.append(p(154, 160))
    pts += cubic_bezier(p(154, 160), p(158, 121), p(200, 103), p(230, 128), 20)
    pts.append(p(374, 248))
    pts += cubic_bezier(p(374, 248), p(412, 232), p(452, 222), p(512, 222), 20)
    return pts


def play_triangle_polygon(scale: float, ox: float, oy: float):
    """Rounded play triangle optically centered in 1024x1024 space."""
    def p(x, y):
        return (ox + x * scale, oy + y * scale)

    pts = []
    pts += cubic_bezier(p(412, 406), p(412, 374), p(446, 355), p(474, 371), 16)
    pts.append(p(724, 516))
    pts += cubic_bezier(p(724, 516), p(752, 532), p(752, 572), p(724, 588), 16)
    pts.append(p(474, 733))
    pts += cubic_bezier(p(474, 733), p(446, 749), p(412, 730), p(412, 698), 16)
    return pts


def make_red_gradient(size: int) -> Image.Image:
    y = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None]
    x = np.linspace(0.0, 1.0, size, dtype=np.float32)[None, :]
    t = np.clip(0.72 * y + 0.28 * x, 0.0, 1.0)
    # Bright luminous red gradient: #FF3B47 -> #E50914 -> #CC0712
    r = np.where(t < 0.5, 255.0 - 26.0 * (t * 2.0), 229.0 - 25.0 * ((t - 0.5) * 2.0))
    g = np.where(t < 0.5, 59.0 - 50.0 * (t * 2.0), 9.0 - 2.0 * ((t - 0.5) * 2.0))
    b = np.where(t < 0.5, 71.0 - 51.0 * (t * 2.0), 20.0 - 2.0 * ((t - 0.5) * 2.0))
    arr = np.stack([np.clip(r, 0, 255), np.clip(g, 0, 255), np.clip(b, 0, 255)], axis=-1).astype(np.uint8)
    return Image.fromarray(arr, "RGB").convert("RGBA")


def render_windows_icon(size: int, rounded: bool = True) -> Image.Image:
    ss = 4 if size <= 64 else 2
    S = size * ss
    # Scale so cat glyph fills ~85% of canvas
    glyph_scale = (S / 1024.0) * 1.03
    ox = (S - 1024.0 * glyph_scale) / 2.0
    oy = (S - 1024.0 * glyph_scale) / 2.0 - S * 0.01

    canvas = Image.new("RGBA", (S, S), (10, 10, 13, 255))

    # Subtle radial red backlight
    bg_glow = Image.new("L", (S, S), 0)
    ImageDraw.Draw(bg_glow).ellipse([S * 0.14, S * 0.14, S * 0.86, S * 0.88], fill=125)
    bg_glow = bg_glow.filter(ImageFilter.GaussianBlur(S * 0.13))
    bg_glow_rgba = Image.new("RGBA", (S, S), (229, 9, 20, 255))
    bg_glow_rgba.putalpha(bg_glow)
    canvas = Image.alpha_composite(canvas, bg_glow_rgba)

    cat_mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(cat_mask).polygon(cat_head_polygon(glyph_scale, ox, oy), fill=255)

    # Soft crimson outer glow
    cat_glow = cat_mask.filter(ImageFilter.GaussianBlur(S * 0.032))
    cg_rgba = Image.new("RGBA", (S, S), (255, 45, 58, 255))
    cg_rgba.putalpha(cat_glow.point(lambda p: int(p * 0.48)))
    canvas = Image.alpha_composite(canvas, cg_rgba)

    grad = make_red_gradient(S)
    grad.putalpha(cat_mask)
    canvas = Image.alpha_composite(canvas, grad)

    play_mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(play_mask).polygon(play_triangle_polygon(glyph_scale, ox, oy), fill=255)

    # Soft dark drop shadow behind white play glyph
    p_shadow = play_mask.filter(ImageFilter.GaussianBlur(S * 0.018))
    ps_rgba = Image.new("RGBA", (S, S), (10, 10, 13, 255))
    ps_rgba.putalpha(p_shadow.point(lambda p: int(p * 0.42)))
    canvas = Image.alpha_composite(canvas, ps_rgba)

    play_rgba = Image.new("RGBA", (S, S), (255, 255, 255, 255))
    play_rgba.putalpha(play_mask)
    canvas = Image.alpha_composite(canvas, play_rgba)

    if rounded:
        rmask = Image.new("L", (S, S), 0)
        r = max(2, int(round(S * 0.22)))
        ImageDraw.Draw(rmask).rounded_rectangle([0, 0, S - 1, S - 1], radius=r, fill=255)
        canvas.putalpha(rmask)

    return canvas.resize((size, size), Image.Resampling.LANCZOS)


def render_android_foreground(size: int, monochrome: bool = False, splash: bool = False) -> Image.Image:
    """Renders transparent foreground fitted inside Android's 66/108dp adaptive-icon safe zone."""
    ss = 2
    S = size * ss
    # Safe zone is 66/108 (~61.1%), cat bbox is ~80% of 1024 -> scale ~0.68 keeps ears safely inside circle mask
    fill_ratio = 0.72 if splash else 0.67
    glyph_scale = (S / 1024.0) * fill_ratio
    ox = (S - 1024.0 * glyph_scale) / 2.0
    oy = (S - 1024.0 * glyph_scale) / 2.0

    cat_mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(cat_mask).polygon(cat_head_polygon(glyph_scale, ox, oy), fill=255)

    play_mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(play_mask).polygon(play_triangle_polygon(glyph_scale, ox, oy), fill=255)

    if monochrome:
        # Monochrome layer: solid white cat silhouette with play button punched out (transparent)
        c_arr = np.array(cat_mask, dtype=np.int16)
        p_arr = np.array(play_mask, dtype=np.int16)
        alpha = np.clip(c_arr - p_arr, 0, 255).astype(np.uint8)
        out = Image.new("RGBA", (S, S), (255, 255, 255, 255))
        out.putalpha(Image.fromarray(alpha, "L"))
        return out.resize((size, size), Image.Resampling.LANCZOS)

    canvas = Image.new("RGBA", (S, S), (0, 0, 0, 0))

    # Subtle glow around cat
    cat_glow = cat_mask.filter(ImageFilter.GaussianBlur(S * 0.028))
    cg_rgba = Image.new("RGBA", (S, S), (255, 45, 58, 255))
    cg_rgba.putalpha(cat_glow.point(lambda p: int(p * 0.42)))
    canvas = Image.alpha_composite(canvas, cg_rgba)

    grad = make_red_gradient(S)
    grad.putalpha(cat_mask)
    canvas = Image.alpha_composite(canvas, grad)

    p_shadow = play_mask.filter(ImageFilter.GaussianBlur(S * 0.014))
    ps_rgba = Image.new("RGBA", (S, S), (10, 10, 13, 255))
    ps_rgba.putalpha(p_shadow.point(lambda p: int(p * 0.38)))
    canvas = Image.alpha_composite(canvas, ps_rgba)

    play_rgba = Image.new("RGBA", (S, S), (255, 255, 255, 255))
    play_rgba.putalpha(play_mask)
    canvas = Image.alpha_composite(canvas, play_rgba)

    return canvas.resize((size, size), Image.Resampling.LANCZOS)


def main():
    os.makedirs(LOGO_DIR, exist_ok=True)
    os.makedirs(MASTER_DIR, exist_ok=True)
    os.makedirs(WIN_ICON_DIR, exist_ok=True)

    # 1. Master 1024px & Windows PNGs + multi-res ICO
    master = render_windows_icon(1024, rounded=True)
    master.save(os.path.join(LOGO_DIR, "logo.png"), optimize=True)
    master.save(os.path.join(MASTER_DIR, "kino-final-1024.png"), optimize=True)

    for s in (256, 64, 32):
        render_windows_icon(s, rounded=True).save(os.path.join(WIN_ICON_DIR, f"kino-{s}.png"), optimize=True)

    ico_sizes = [16, 24, 32, 48, 64, 128, 256]
    ico_frames = [render_windows_icon(s, rounded=True) for s in ico_sizes]
    ico_path = os.path.join(WIN_ICON_DIR, "kino.ico")
    ico_frames[-1].save(
        ico_path,
        format="ICO",
        sizes=[(s, s) for s in ico_sizes],
        append_images=ico_frames[:-1],
    )
    print(f"Wrote Windows icon {ico_path} ({os.path.getsize(ico_path)} bytes) + PNGs")

    # 2. Android adaptive foreground, monochrome, and splash logos across all densities
    # Adaptive icon standard: 108dp (mdpi=108, hdpi=162, xhdpi=216, xxhdpi=324, xxxhdpi=432)
    # Splash icon standard: 288dp (mdpi=288 -> xxxhdpi=432/512)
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
        render_android_foreground(fg_px, monochrome=False, splash=False).save(
            os.path.join(d_dir, "ic_launcher_foreground.png"), optimize=True
        )
        render_android_foreground(fg_px, monochrome=True, splash=False).save(
            os.path.join(d_dir, "ic_launcher_monochrome.png"), optimize=True
        )
        render_android_foreground(splash_px, monochrome=False, splash=True).save(
            os.path.join(d_dir, "ic_splash_logo.png"), optimize=True
        )
    print(f"Wrote Android adaptive icon & splash PNGs to {ANDROID_RES_DIR}")


if __name__ == "__main__":
    main()
