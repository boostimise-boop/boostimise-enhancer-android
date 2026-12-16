"""Copies the enhancer engine of the Windows app into the Android app.

The phone runs the *same* engine modules as the PC (analysis, face detection and restoration, the upscaler,
tiling, colour, sharpening, the job queue ...), copied unchanged; only ``engine/runtime.py`` (how models are run)
and ``engine/__init__.py`` are the phone's own. So an improvement made in boostimise-enhancer-software/engine is picked
up by the phone app by running this script again.

    boostimise-enhancer-software\.venv\Scripts\python.exe -I boostimise-android\tools\sync_engine.py          (copy)
    boostimise-enhancer-software\.venv\Scripts\python.exe -I boostimise-android\tools\sync_engine.py --check  (is it current?)
"""
from __future__ import annotations

import hashlib
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "boostimise-enhancer-software" / "engine"
DST = ROOT / "boostimise-android" / "app" / "src" / "main" / "python" / "engine"

SHARED = ["color.py", "faces.py", "image_utils.py", "jobs.py", "pipeline.py", "quality.py", "sharpening.py",
          "sr.py", "tiling.py", "verify.py"]
RECORD = DST / "SYNCED.txt"


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main(argv: list[str]) -> int:
    check = "--check" in argv
    DST.mkdir(parents=True, exist_ok=True)
    stale = []
    lines = []
    for name in SHARED:
        src, dst = SRC / name, DST / name
        if not src.is_file():
            print(f"missing in the Windows engine: {name}")
            return 2
        lines.append(f"{digest(src)}  {name}")
        if not dst.is_file() or digest(dst) != digest(src):
            stale.append(name)
            if not check:
                shutil.copyfile(src, dst)
    if check:
        if stale:
            print("out of date:", ", ".join(stale))
            return 1
        print("the phone engine is current")
        return 0
    RECORD.write_text("Copied unchanged from boostimise-enhancer-software/engine by tools/sync_engine.py (sha256 of the source):\n"
                      + "\n".join(lines) + "\n", encoding="utf-8")
    print("copied:", ", ".join(stale) if stale else "nothing new", f"({len(SHARED)} modules in {DST})")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
