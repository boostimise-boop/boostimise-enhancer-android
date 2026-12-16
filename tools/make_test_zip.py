"""Builds a test copy of the model pack's ZIP from the local model files (for tools/range_server.py).

    android-tools\venv-phone\Scripts\python.exe -I boostimise-android\tools\make_test_zip.py

Entries sit in a folder ("pack/"), the small ones are deflated and the big ones stored, so the downloader's
handling of both methods and of folder names is exercised. The manifest is the real one, so the app's pinned
hash accepts it.
"""
from __future__ import annotations

import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MODELS = ROOT / "boostimise-enhancer-software" / "data" / "engine" / "models-1"
OUT = Path(__file__).resolve().parent / ".work" / "pack-test.zip"

DEFLATE = {"realesr-general-x4v3.onnx", "retinaface.onnx", "selftest.npz"}


def main() -> int:
    manifest = json.loads((MODELS / "manifest.json").read_text(encoding="utf-8"))
    names = ["manifest.json"] + sorted(manifest["files"])
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUT, "w", allowZip64=True) as z:
        for name in names:
            p = MODELS / name
            if not p.is_file():
                print("missing", name)
                continue
            method = zipfile.ZIP_DEFLATED if name in DEFLATE else zipfile.ZIP_STORED
            z.write(p, f"pack/{name}", compress_type=method)
    with zipfile.ZipFile(OUT) as z:
        for i in z.infolist():
            print(f"  {i.filename:40} method {i.compress_type}  {i.compress_size:>12} / {i.file_size:>12}")
    print(f"{OUT} ({OUT.stat().st_size / 1e6:.0f} MB)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
