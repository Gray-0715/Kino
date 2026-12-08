"""Pure resize/pad icon generator from the untouched source-of-truth logo (assets/logo/logo.png).
NEVER redraws, recolors, adds glow, or stylizes the logo artwork."""
import os
import numpy as np
from PIL import Image, ImageDraw

DESKTOP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO_ROOT = os.path.dirname(DESKTOP_ROOT)
LOGO_SRC = os.path.join(DESKTOP_ROOT, "assets", "logo", "logo.png")
WIN_ICON_DIR = os.path.join(DESKTOP_ROOT, "src", "main", "resources", "icons")
ANDROID_RES_DIR = os.path.join(REPO_ROOT, "kino-player", "app", "src", "main", "res")


def load_source_rgba(src_path: str):
    """Returns (original RGB image, transparent-bg RGBA image with untouched RGB pixels, monochrome alpha mask)."""
    rgb = Image.open(src_path).convert("RGB")
    arr = np.array(rgb, dtype=np.float32)
    # Source background is pure black (#000000); compute clean alpha from max channel luminance
    # without altering any RGB pixel values of the red artwork.
    max_ch = arr.max(axis=2)
    # Smoothly key out near-black background (<= 4) while keeping full opacity on artwork (>= 48)
    alpha = np.clip((max_ch - 4.0) / 44.0, 0.0, 1.0)
    alpha_u8 = (alpha * 255.0).astype(np.uint8)

    rgba_arr = np.dstack([arr.astype(np.uint8), alpha_u8])
    rgba = Image.fromarray(rgba_arr, "RGBA")
    mono_mask = Image.fromarray(alpha_u8, "L")
    return rgb, rgba, mono_mask


def pad_and_resize_rgb(rgb: Image.Image, size: int, fill_ratio: float, rounded: bool = True) -> Image.Image:
    """Resizes and centers untouched RGB logo on its own #000000 background."""
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 255))
    inner = max(1, int(round(size * fill_ratio)))
    resized = rgb.resize((inner, inner), Image.Resampling.LANCZOS).convert("RGBA")
    off = (size - inner) // 2
    canvas.paste(resized, (off, off))
    if rounded:
        ss = 4 if size <= 64 else 2
        m = Image.new("L", (size * ss, size * ss), 0)
        r = max(2, int(round(size * ss * 0.22)))
        ImageDraw.Draw(m).rounded_rectangle([0, 0, size * ss - 1, size * ss - 1], radius=r, fill=255)
        mask = m.resize((size, size), Image.Resampling.LANCZOS)
        canvas.putalpha(mask)
    return canvas


def pad_and_resize_rgba(rgba: Image.Image, size: int, fill_ratio: float) -> Image.Image:
    """Resizes and centers transparent-background untouched logo artwork into target square."""
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    inner = max(1, int(round(size * fill_ratio)))
    resized = rgba.resize((inner, inner), Image.Resampling.LANCZOS)
    off = (size - inner) // 2
    canvas.paste(resized, (off, off), resized)
    return canvas


def pad_and_resize_monochrome(mono_mask: Image.Image, size: int, fill_ratio: float) -> Image.Image:
    """Derives pure white-on-transparent shape from the logo for Android monochrome & notification icons."""
    canvas = Image.new("L", (size, size), 0)
    inner = max(1, int(round(size * fill_ratio)))
    resized = mono_mask.resize((inner, inner), Image.Resampling.LANCZOS)
    off = (size - inner) // 2
    canvas.paste(resized, (off, off))
    out = Image.new("RGBA", (size, size), (255, 255, 255, 255))
    out.putalpha(canvas)
    return out


def main():
    os.makedirs(WIN_ICON_DIR, exist_ok=True)
    rgb, rgba, mono_mask = load_source_rgba(LOGO_SRC)

    # 1. Windows: multi-res .ico (16..256) + PNGs for window title bar, tray, sidebar
    # Source already fills ~95% of its square; 0.90 fill gives clean balanced padding inside the rounded square.
    for s in (256, 64, 32):
        pad_and_resize_rgb(rgb, s, fill_ratio=0.90, rounded=True).save(
            os.path.join(WIN_ICON_DIR, f"kino-{s}.png"), optimize=True
        )

    ico_sizes = [16, 24, 32, 48, 64, 128, 256]
    ico_frames = [pad_and_resize_rgb(rgb, s, fill_ratio=0.90, rounded=True) for s in ico_sizes]
    ico_path = os.path.join(WIN_ICON_DIR, "kino.ico")
    ico_frames[-1].save(
        ico_path,
        format="ICO",
        sizes=[(s, s) for s in ico_sizes],
        append_images=ico_frames[:-1],
    )
    print(f"Wrote Windows icon {ico_path} ({os.path.getsize(ico_path)} bytes) + PNGs")

    # 2. Android: adaptive foreground (fits 66/108dp safe zone -> 0.62), monochrome, splash, and notification icon
    densities = {
        "mdpi": (108, 192, 24),
        "hdpi": (162, 288, 36),
        "xhdpi": (216, 384, 48),
        "xxhdpi": (324, 480, 72),
        "xxxhdpi": (432, 576, 96),
    }
    for bucket, (fg_px, splash_px, notif_px) in densities.items():
        d_dir = os.path.join(ANDROID_RES_DIR, f"drawable-{bucket}")
        os.makedirs(d_dir, exist_ok=True)
        pad_and_resize_rgba(rgba, fg_px, fill_ratio=0.62).save(
            os.path.join(d_dir, "ic_launcher_foreground.png"), optimize=True
        )
        pad_and_resize_monochrome(mono_mask, fg_px, fill_ratio=0.62).save(
            os.path.join(d_dir, "ic_launcher_monochrome.png"), optimize=True
        )
        pad_and_resize_rgba(rgba, splash_px, fill_ratio=0.68).save(
            os.path.join(d_dir, "ic_splash_logo.png"), optimize=True
        )
        pad_and_resize_monochrome(mono_mask, notif_px, fill_ratio=0.88).save(
            os.path.join(d_dir, "ic_notification_kino.png"), optimize=True
        )
    print(f"Wrote Android adaptive, monochrome, splash, and notification icons to {ANDROID_RES_DIR}")


if __name__ == "__main__":
    main()
