"""The phone's model bridge (core/OrtBridge.kt) in Python, on onnxruntime for PC.

It speaks the same JSON + raw-file protocol as the Kotlin bridge (see app/src/main/python/bx_backend.py), so the
phone's engine code - bx_mobile.py, bx_backend.py and the engine modules - can be run and tested on a PC
exactly as the app runs them. ``tools/ort_record.py`` records its requests and ``gradle :core:cli --args="ort-replay ..."`` runs the same
requests through the Kotlin bridge and compares the two.
"""
from __future__ import annotations

import json
import os
import threading
import time

import numpy as np
import onnxruntime as ort

_TYPES = {"float32": "tensor(float)", "float16": "tensor(float16)", "float64": "tensor(double)",
          "int64": "tensor(int64)", "int32": "tensor(int32)", "int8": "tensor(int8)", "uint8": "tensor(uint8)",
          "bool": "tensor(bool)"}
_ORT_TO_NAME = {"tensor(float)": "float32", "tensor(float16)": "float16", "tensor(double)": "float64",
                "tensor(int64)": "int64", "tensor(int32)": "int32", "tensor(int8)": "int8",
                "tensor(uint8)": "uint8", "tensor(bool)": "bool"}


def _shape(shape) -> list[int]:
    return [d if isinstance(d, int) else -1 for d in shape]


class PcBridge:
    def __init__(self):
        self._sessions: dict[int, tuple[ort.InferenceSession, list]] = {}
        self._next = 1
        self._lock = threading.Lock()

    def create(self, req_json: str) -> str:
        try:
            t0 = time.perf_counter()
            req = json.loads(req_json)
            so = ort.SessionOptions()
            so.intra_op_num_threads = max(1, int(req.get("threads", 4)))
            so.inter_op_num_threads = 1
            so.enable_cpu_mem_arena = False
            so.enable_mem_pattern = False
            so.add_session_config_entry("session.intra_op.allow_spinning", "0")
            keep = []
            inits = req.get("inits")
            if inits:
                with open(inits["file"], "rb") as f:
                    blob = f.read()
                for e in inits["index"]:
                    dt = np.dtype(e["dtype"])
                    arr = np.frombuffer(blob, dtype=dt, count=e["nbytes"] // dt.itemsize, offset=e["offset"])
                    val = ort.OrtValue.ortvalue_from_numpy(arr.reshape(e["shape"]).copy())
                    so.add_initializer(e["name"], val)
                    keep.append(val)
            sess = ort.InferenceSession(req["model"], so, providers=["CPUExecutionProvider"])
            with self._lock:
                sid, self._next = self._next, self._next + 1
                self._sessions[sid] = (sess, keep)
            return json.dumps({
                "ok": True, "id": sid, "ms": round((time.perf_counter() - t0) * 1000),
                "inputs": [{"name": i.name, "shape": _shape(i.shape), "type": i.type} for i in sess.get_inputs()],
                "outputs": [{"name": o.name, "shape": _shape(o.shape), "type": o.type} for o in sess.get_outputs()]})
        except Exception as e:  # noqa: BLE001
            return json.dumps({"ok": False, "error": f"{type(e).__name__}: {e}"})

    def run(self, req_json: str) -> str:
        try:
            t0 = time.perf_counter()
            req = json.loads(req_json)
            sess, _ = self._sessions[int(req["id"])]
            feeds = {}
            for f in req["feeds"]:
                a = np.fromfile(f["file"], dtype=np.dtype(f["dtype"]))
                feeds[f["name"]] = a.reshape(f["shape"])
            outs = sess.run(None, feeds)
            res = []
            for i, (o, meta) in enumerate(zip(outs, sess.get_outputs())):
                o = np.ascontiguousarray(o)
                path = os.path.join(req["out_dir"], f"out-{req['tag']}-{i}.bin")
                o.tofile(path)
                res.append({"name": meta.name, "dtype": _ORT_TO_NAME[meta.type], "shape": list(o.shape), "file": path})
            return json.dumps({"ok": True, "outputs": res, "ms": round((time.perf_counter() - t0) * 1000)})
        except Exception as e:  # noqa: BLE001
            return json.dumps({"ok": False, "outputs": [], "error": f"{type(e).__name__}: {e}"})

    def close(self, sid: int) -> None:
        with self._lock:
            self._sessions.pop(int(sid), None)
