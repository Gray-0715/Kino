"""Regenerate Kino Desktop .ico and .png icons from assets/logo/logo.png (or .jpg)."""
import os
import sys
import numpy as np
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LOGO_DIR = os.path.join(ROOT, "assets", "logo")
OUT_DIR = os.path.join(ROOT, "src", "main", "resources", "icons")


def find_source_logo():
    for name in ("logo.png", "logo.jpg", "logo.jpeg", "logo.webp"):
        p = os.path.join(LOGO_DIR, name)
        if os.path.isfile(p):
            return p
    raise FileNotFoundError(f"Place logo.png or logo.jpg inside {LOGO_DIR}")


def render_square_icon(src_path: str, size: int, rounded: bool = True) -> Image.Image:
    im = Image.open(src_path).convert("RGB")
    arr = np.array(im, dtype=np.float32)
    max_c = arr.max(axis=2)
    clean = np.where(max_c[:, :, None] < 4.0, 0.0, arr)
    ys, xs = np.where(max_c > 12)
    if len(xs) == 0:
        out = im.resize((size, size), Image.Resampling.LANCZOS).convert("RGBA")
    else:
        cx = (xs.min() + xs.max()) / 2.0
        cy = (ys.min() + ys.max()) / 2.0
        max_r = float(np.sqrt(((xs - cx) ** 2 + (ys - cy) ** 2).max()))
        target_r = size * 0.485
        scale = target_r / max(max_r, 1.0)
        fg_src = Image.fromarray(clean.astype(np.uint8), "RGB")
        new_w = max(1, int(round(fg_src.width * scale)))
        new_h = max(1, int(round(fg_src.height * scale)))
        resized = fg_src.resize((new_w, new_h), Image.Resampling.LANCZOS)
        paste_x = int(round(size / 2.0 - cx * scale))
        paste_y = int(round(size / 2.0 - cy * scale))
        canvas = Image.new("RGB", (size, size), (0, 0, 0))
        canvas.paste(resized, (paste_x, paste_y))
        out = canvas.convert("RGBA")

    if rounded:
        mask = Image.new("L", (size, size), 0)
        r = max(2, int(round(size * 0.22)))
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, size - 1, size - 1], radius=r, fill=255)
        out.putalpha(mask)
    return out


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    src = find_source_logo()
    print(f"Building Kino icons from {src}")

    icon_256 = render_square_icon(src, 256, rounded=True)
    icon_64 = render_square_icon(src, 64, rounded=True)
    icon_32 = render_square_icon(src, 32, rounded=True)

    icon_256.save(os.path.join(OUT_DIR, "kino-256.png"), optimize=True)
    icon_64.save(os.path.join(OUT_DIR, "kino-64.png"), optimize=True)
    icon_32.save(os.path.join(OUT_DIR, "kino-32.png"), optimize=True)

    ico_sizes = [16, 24, 32, 48, 64, 128, 256]
    ico_frames = [render_square_icon(src, s, rounded=True) for s in ico_sizes]
    ico_path = os.path.join(OUT_DIR, "kino.ico")
    ico_frames[-1].save(
        ico_path,
        format="ICO",
        sizes=[(s, s) for s in ico_sizes],
        append_images=ico_frames[:-1],
    )
    print(f"Wrote {ico_path} ({os.path.getsize(ico_path)} bytes) and PNG variants in {OUT_DIR}")


if __name__ == "__main__":
    main()
