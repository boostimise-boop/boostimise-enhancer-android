"""
Writes the reference data for the zoom arithmetic (core/ZoomMath.kt): small photos, stored the way an EXIF
orientation 1..8 says, and what Pillow - the library the Windows app's engine uses to turn a photo upright - shows
for each of them.

    boostimise-enhancer-software\\.venv\\Scripts\\python.exe -I boostimise-android\\tools\\zoom_oracle.py
    boostimise-android\\tools\\gradle.cmd :core:cli --args="zoom-check tools/.work/zoom/oracle.txt"

Every pixel of the stored photo has its own number, so the check can tell exactly where each pixel went.
Format (text): for each orientation a line "O <orientation> <stored w> <stored h> <displayed w> <displayed h>", then
the stored numbers (row by row) on one line and the displayed numbers (row by row) on the next.
"""
import pathlib
import sys

from PIL import Image

T = Image.Transpose
# The same table as PIL.ImageOps.exif_transpose.
OPS = {
    1: None, 2: T.FLIP_LEFT_RIGHT, 3: T.ROTATE_180, 4: T.FLIP_TOP_BOTTOM,
    5: T.TRANSPOSE, 6: T.ROTATE_270, 7: T.TRANSVERSE, 8: T.ROTATE_90,
}


def pixels(im: Image.Image) -> list:
    """The pixel numbers row by row (Pillow 12.3 renamed getdata)."""
    return list(im.get_flattened_data()) if hasattr(im, "get_flattened_data") else list(im.getdata())


def main() -> None:
    out_dir = pathlib.Path(__file__).resolve().parent / ".work" / "zoom"
    out_dir.mkdir(parents=True, exist_ok=True)
    sw, sh = 11, 7                                   # odd sizes: no accidental symmetry
    stored = Image.new("I", (sw, sh))
    stored.putdata(list(range(sw * sh)))
    lines = []
    for o, op in OPS.items():
        shown = stored if op is None else stored.transpose(op)
        dw, dh = shown.size
        lines.append(f"O {o} {sw} {sh} {dw} {dh}")
        lines.append(" ".join(str(v) for v in pixels(stored)))
        lines.append(" ".join(str(v) for v in pixels(shown)))
    (out_dir / "oracle.txt").write_text("\n".join(lines) + "\n", encoding="ascii")
    print(f"wrote {out_dir / 'oracle.txt'} ({len(OPS)} orientations, Pillow {Image.__version__})")


if __name__ == "__main__":
    sys.exit(main())
