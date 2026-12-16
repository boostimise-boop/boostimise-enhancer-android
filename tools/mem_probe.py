"""Measures how much memory each model takes on the processor (one fresh process per model, so nothing is shared).

    android-tools\venv-phone\Scripts\python.exe -I boostimise-android\tools\mem_probe.py [model ...]

Prints, per model: memory before loading, after loading (the steady cost of keeping it), and the peak while running
a typical input (the cost of using it). The numbers set FOOTPRINT_MB / the memory estimates in engine/runtime.py.
"""
from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MODELS = ROOT / "boostimise-enhancer-software" / "data" / "engine" / "models-1"

CASES = {                       # model -> list of (input name, shape) per run
    "retinaface": [("input", (1, 3, 480, 640)), ("input", (1, 3, 1200, 1600))],
    "parsenet": [("input", (1, 3, 512, 512))],
    "codeformer": [("input", (1, 3, 512, 512))],
    "gfpgan": [("input", (1, 3, 512, 512))],
    "realesr-general-x4v3": [("input", (1, 3, 256, 256)), ("input", (1, 3, 384, 384)), ("input", (1, 3, 512, 512)),
                             ("input", (1, 3, 640, 640))],
}


def child(model: str) -> None:
    import numpy as np
    import onnxruntime as ort
    import psutil

    proc = psutil.Process()
    rss = lambda: proc.memory_info().rss / 1e6          # noqa: E731
    peak = lambda: proc.memory_info().peak_wset / 1e6   # noqa: E731
    so = ort.SessionOptions()
    so.intra_op_num_threads = 4
    so.inter_op_num_threads = 1
    so.enable_cpu_mem_arena = False
    so.enable_mem_pattern = False
    out = {"model": model, "before_mb": round(rss())}
    t0 = time.perf_counter()
    sess = ort.InferenceSession(str(MODELS / f"{model}.onnx"), so, providers=["CPUExecutionProvider"])
    out["load_s"] = round(time.perf_counter() - t0, 2)
    out["loaded_mb"] = round(rss())
    out["loaded_peak_mb"] = round(peak())
    runs = []
    rng = np.random.default_rng(0)
    for name, shape in CASES[model]:
        feeds = {name: rng.random(shape, dtype=np.float32)}
        if model == "codeformer":
            feeds["weight"] = np.array([0.7], np.float32)
        base_peak = peak()
        t0 = time.perf_counter()
        sess.run(None, feeds)
        dt = time.perf_counter() - t0
        runs.append({"shape": list(shape), "s": round(dt, 2), "after_mb": round(rss()), "peak_mb": round(peak()),
                     "peak_grew_mb": round(peak() - base_peak)})
    out["runs"] = runs
    print(json.dumps(out))


def main() -> None:
    if len(sys.argv) > 2 and sys.argv[1] == "--child":
        child(sys.argv[2])
        return
    models = sys.argv[1:] or list(CASES)
    for m in models:
        r = subprocess.run([sys.executable, "-I", __file__, "--child", m], capture_output=True, text=True)
        if r.returncode:
            print(m, "FAILED", r.stderr[-400:])
            continue
        d = json.loads(r.stdout.strip().splitlines()[-1])
        print(f"{m}: before {d['before_mb']} MB, loaded {d['loaded_mb']} MB (peak while loading {d['loaded_peak_mb']}), "
              f"load {d['load_s']}s")
        for run in d["runs"]:
            print(f"    run {run['shape']}: {run['s']}s  after {run['after_mb']} MB  peak {run['peak_mb']} MB")


if __name__ == "__main__":
    main()
