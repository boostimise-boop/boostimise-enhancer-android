"""Runs the phone's enhancer engine (bx_mobile + the engine modules, with the real models) on a PC.

It is what the app does on the phone, with the Kotlin bridge replaced by tools/pc_bridge.py (onnxruntime for
Python on the processor) - same files, same JSON, same job queue. Use the phone-like Python (numpy 1.26,
Pillow 11, OpenCV 4.5) so that library differences show up here and not on the phone:

    android-tools\venv-phone\Scripts\python.exe -I boostimise-android\tools\pc_test.py [options]

  --image PATH      a photo to enhance (default: images made from the model pack's self-test pictures)
  --mode M          auto | face | restore | upscale       --scale 1|2|4
  --threads N       processor threads for the models (default 4)
  --budget-mb N     memory the models may use together (default 1800)
  --tile-mb N       memory budget of one tile call (default 768)
  --models DIR      model folder (default boostimise-enhancer-software/data/engine/models-1)
"""
from __future__ import annotations

import argparse
import json
import shutil
import sys
import threading
import time
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "boostimise-android" / "app" / "src" / "main" / "python"))
sys.path.insert(0, str(HERE))

WORK = HERE / ".work"


def make_samples(models: Path) -> dict[str, Path]:
    """Photos for the test, made from the pictures in the pack's self-test file."""
    import cv2

    out = WORK / "samples"
    out.mkdir(parents=True, exist_ok=True)
    with np.load(models / "selftest.npz") as z:
        face, retina, sr = z["image/face"], z["image/retina"], z["image/sr"]
    paths = {}

    # an old, small, noisy portrait: down-scaled, blurred, JPEG-compressed
    small = cv2.resize(face, (256, 256), interpolation=cv2.INTER_AREA)
    small = cv2.GaussianBlur(small, (0, 0), 1.2)
    rng = np.random.default_rng(3)
    small = np.clip(small.astype(np.float32) + rng.normal(0, 6, small.shape), 0, 255).astype(np.uint8)
    p = out / "portrait_small.jpg"
    cv2.imwrite(str(p), cv2.cvtColor(small, cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 45])
    paths["portrait_small"] = p

    p = out / "retina.png"
    cv2.imwrite(str(p), cv2.cvtColor(retina, cv2.COLOR_RGB2BGR))
    paths["retina"] = p

    # a bigger picture (several tiles): the face, the scene and a gradient on one canvas, as a JPEG
    h, w = 768, 1024
    canvas = np.zeros((h, w, 3), np.uint8)
    yy, xx = np.mgrid[0:h, 0:w]
    canvas[..., 0] = (xx * 255 // w).astype(np.uint8)
    canvas[..., 1] = (yy * 255 // h).astype(np.uint8)
    canvas[..., 2] = 120
    f1 = cv2.resize(face, (384, 384), interpolation=cv2.INTER_AREA)
    canvas[40:424, 40:424] = f1
    s1 = cv2.resize(sr, (480, 320), interpolation=cv2.INTER_CUBIC)
    canvas[400:720, 500:980] = s1
    r1 = cv2.resize(retina, (320, 240))
    canvas[460:700, 80:400] = r1
    canvas = cv2.GaussianBlur(canvas, (0, 0), 0.8)
    p = out / "collage.jpg"
    cv2.imwrite(str(p), cv2.cvtColor(canvas, cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 70])
    paths["collage"] = p
    return paths


class PeakWatcher(threading.Thread):
    """Samples the working set of this process (the phone's budget is memory, so it matters)."""

    def __init__(self):
        super().__init__(daemon=True)
        import psutil
        self.proc = psutil.Process()
        self.peak = 0
        self._stop = threading.Event()

    def run(self):
        while not self._stop.wait(0.05):
            self.peak = max(self.peak, self.proc.memory_info().rss)

    def stop(self) -> int:
        self._stop.set()
        return self.peak


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--image", action="append")
    ap.add_argument("--mode", default="auto")
    ap.add_argument("--scale", type=int, default=2)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--budget-mb", type=int, default=1800)
    ap.add_argument("--tile-mb", type=int, default=768)
    ap.add_argument("--models", default=str(ROOT / "boostimise-enhancer-software" / "data" / "engine" / "models-1"))
    ap.add_argument("--keep", action="store_true", help="keep the work folder of an earlier run (self-test results)")
    ap.add_argument("--max-output-mp", type=float, default=48)
    ap.add_argument("--no-parse", action="store_true", help="leave out the face parser (phones with little memory)")
    args = ap.parse_args()

    import onnxruntime as ort
    import bx_mobile
    from pc_bridge import PcBridge

    models = Path(args.models)
    if not args.keep:
        shutil.rmtree(WORK / "root", ignore_errors=True)
    images = [Path(p) for p in args.image] if args.image else list(make_samples(models).values())

    watcher = PeakWatcher()
    watcher.start()
    cfg = {"threads": args.threads, "ram_mb": 8000, "budget_mb": args.budget_mb, "tile_mb": args.tile_mb,
           "device": "PC (test)", "ort_version": ort.__version__, "max_input_mp": 40,
           "max_output_mp": args.max_output_mp, "parse_mask": not args.no_parse}
    t0 = time.time()
    h = json.loads(bx_mobile.start(PcBridge(), str(WORK / "root"), str(models), json.dumps(cfg)))
    print(f"start: {h['status']} {h.get('reason') or ''} ({time.time() - t0:.1f}s)")
    if h["status"] != "ok":
        return 2

    for step in range(len(bx_mobile.steps())):
        r = json.loads(bx_mobile.prepare(step))
        print(f"prepare {step + 1}/{r['total']}: {r.get('model')} -> {r.get('check') or r.get('error')} "
              f"({r.get('seconds')}s)  rss {watcher.peak / 1e6:.0f} MB")
        if not r["ok"]:
            return 3

    status = 0
    for img in images:
        print(f"\n=== {img.name}")
        t0 = time.time()
        a = json.loads(bx_mobile.analyze(str(img), args.scale))
        if "error" in a:
            print("analyze error:", a["error"])
            status = 4
            continue
        an = a["analysis"]
        print(f"analyze {time.time() - t0:.1f}s: {a['input']}  quality={an.get('quality_score')} "
              f"type={an.get('image_type')} faces={len(a['faces'])} recommended={a['recommended']}")
        params = {"mode": args.mode, "scale": args.scale, "face_enhance": True, "strength": 0.8,
                  "color_enhance": True, "quality": 95}
        s = json.loads(bx_mobile.submit(str(img), img.name, json.dumps(params)))
        if "error" in s:
            print("submit error:", s["error"])
            status = 5
            continue
        jid, t0, last = s["job_id"], time.time(), ""
        while True:
            jj = json.loads(bx_mobile.jobs(jid))["jobs"][0]
            line = f"{jj['status']:10} {jj['stage_label']:18} {jj['progress']:5.1f}%"
            if line != last and int(time.time() - t0) % 2 == 0:
                print(f"  {time.time() - t0:6.1f}s {line}   rss {watcher.peak / 1e6:.0f} MB")
                last = line
            if jj["status"] in ("completed", "failed", "cancelled"):
                break
            time.sleep(0.4)
        if jj["status"] != "completed":
            print("FAILED:", jj.get("error"))
            status = 6
            continue
        rep = jj["result"]
        b = rep["benchmark"]
        print(f"done in {time.time() - t0:.1f}s: {b['input']} -> {b['output']} model={b['model']} tiles={b['tiles']} "
              f"tile={b['tile_shape']} oom_retries={b['oom_retries']} faces={b['faces_detected']}/"
              f"{b['faces_restored']} where={b['device']!r} seconds={b['seconds']}")
        print("  validation:", rep.get("validation"))
        bx_mobile.wait_png(jid, 120)
        res = Path(bx_mobile.result_file(jid, "jpg"))
        png = bx_mobile.result_file(jid, "png")
        dst = WORK / "out"
        dst.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(res, dst / f"{img.stem}_enhanced_{args.scale}x.jpg")
        print(f"  result: {res.stat().st_size / 1e6:.1f} MB jpg, png {'yes' if png else 'no'} -> {dst}")

    print(f"\npeak memory of the test process: {watcher.stop() / 1e6:.0f} MB")
    print(bx_mobile.log_tail(1500))
    bx_mobile.shutdown()
    return status


if __name__ == "__main__":
    sys.exit(main())
