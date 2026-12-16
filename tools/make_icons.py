"""Makes the app icon and the in-app logo from the Windows app's artwork (boostimise-enhancer-software/assets).

Run:  boostimise-enhancer-software\.venv\Scripts\python.exe -I boostimise-android\tools\make_icons.py
"""
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "boostimise-enhancer-software" / "assets"
RES = ROOT / "boostimise-android" / "app" / "src" / "main" / "res"


def on_white(path: Path) -> Image.Image:
    """The artwork laid over white (the PNGs have a transparent background)."""
    im = Image.open(path).convert("RGBA")
    bg = Image.new("RGBA", im.size, (255, 255, 255, 255))
    return Image.alpha_composite(bg, im).convert("RGB")


def content_box(im: Image.Image, tol: int = 24) -> tuple[int, int, int, int]:
    """Bounding box of everything that is not (nearly) white."""
    from PIL import ImageChops
    bg = Image.new("RGB", im.size, (255, 255, 255))
    diff = ImageChops.difference(im, bg).convert("L").point(lambda v: 255 if v > tol else 0)
    return diff.getbbox() or (0, 0, *im.size)


def main() -> None:
    icon = on_white(ASSETS / "icon.png")
    box = content_box(icon)
    logo = icon.crop(box)
    # adaptive icon: 108 dp canvas (432 px at 4x), the picture inside the 66 % safe zone
    canvas = Image.new("RGB", (432, 432), (255, 255, 255))
    side = 262
    s = side / max(logo.size)
    fg = logo.resize((max(1, round(logo.width * s)), max(1, round(logo.height * s))), Image.LANCZOS)
    canvas.paste(fg, ((432 - fg.width) // 2, (432 - fg.height) // 2))
    out = RES / "drawable-nodpi"
    out.mkdir(parents=True, exist_ok=True)
    canvas.save(out / "ic_launcher_foreground.png", optimize=True)

    full = on_white(ASSETS / "logo-full.png")
    full.thumbnail((720, 720), Image.LANCZOS)
    full.save(out / "bx_logo_full.png", optimize=True)
    mark = logo.copy()
    mark.thumbnail((256, 256), Image.LANCZOS)
    mark.save(out / "bx_mark.png", optimize=True)
    print("icon box", box, "-> foreground", canvas.size, "| full logo", full.size, "| mark", mark.size)


if __name__ == "__main__":
    main()
