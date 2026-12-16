"""How the engine runs a model on the phone: through ONNX Runtime for Android, which lives in the app's Kotlin code.

The Kotlin side (core/OrtBridge.kt) offers three calls that take and return JSON strings; the tensors
themselves travel as raw files (little-endian, C order) in a cache folder, so nothing big has to pass through
the Java heap or a string:

  create(request)   {"model": path, "threads": n, "inits": {"file": path, "index": [{"name", "dtype", "shape",
                    "offset", "nbytes"}]}|null}
                    -> {"ok": true, "id": n, "inputs": [{"name", "shape", "type"}], "outputs": [...], "ms": t}
  run(request)      {"id": n, "feeds": [{"name", "dtype", "shape", "file"}], "out_dir": path, "tag": text}
                    -> {"ok": true, "outputs": [{"name", "dtype", "shape", "file"}], "ms": t}
  close(id)

``ok: false`` carries ``error`` (text). ``AndroidSession`` wraps this to look like an onnxruntime
InferenceSession, which is all the engine needs (``get_inputs``, ``get_outputs``, ``run``). The same
protocol is spoken by tools/pc_bridge.py (onnxruntime for Python) so the engine can be tested on a PC.
"""
from __future__ import annotations

import json
import logging
import os
import uuid
from pathlib import Path

import numpy as np

log = logging.getLogger(__name__)

_NAMES = {np.dtype(n): n for n in ("float32", "float16", "float64", "int64", "int32", "int8", "uint8", "bool")}
_TYPES = {"float32": "tensor(float)", "float16": "tensor(float16)", "float64": "tensor(double)",
          "int64": "tensor(int64)", "int32": "tensor(int32)", "int8": "tensor(int8)", "uint8": "tensor(uint8)",
          "bool": "tensor(bool)"}


class NodeArg:
    """What onnxruntime's ``get_inputs()`` entries offer (name, shape, type)."""

    def __init__(self, name: str, shape: list, type_: str):
        self.name = name
        self.shape = [d if isinstance(d, int) and d > 0 else None for d in shape]
        self.type = type_

    def __repr__(self) -> str:
        return f"NodeArg(name={self.name!r}, shape={self.shape}, type={self.type!r})"


class BridgeError(RuntimeError):
    pass


def _dtype_name(arr: np.ndarray) -> str:
    try:
        return _NAMES[arr.dtype]
    except KeyError:
        raise BridgeError(f"unsupported tensor type {arr.dtype}") from None


class AndroidSession:
    def __init__(self, backend: "BridgeBackend", sid: int, inputs: list[dict], outputs: list[dict], path: str):
        self._backend = backend
        self._id: int | None = sid
        self._path = path
        self._inputs = [NodeArg(i["name"], i["shape"], i["type"]) for i in inputs]
        self._outputs = [NodeArg(o["name"], o["shape"], o["type"]) for o in outputs]
        self._want = {i.name: i.type for i in self._inputs}

    def get_inputs(self) -> list[NodeArg]:
        return list(self._inputs)

    def get_outputs(self) -> list[NodeArg]:
        return list(self._outputs)

    def run(self, output_names, feeds: dict, run_options=None) -> list[np.ndarray]:
        if self._id is None:
            raise BridgeError("the model was unloaded")
        tmp = self._backend.tmp
        tag = uuid.uuid4().hex[:10]
        files: list[str] = []
        req_feeds = []
        try:
            for i, (name, arr) in enumerate(feeds.items()):
                want = self._want.get(name, "")
                if "float16" in want and arr.dtype != np.float16:
                    arr = arr.astype(np.float16)
                elif "(float)" in want and arr.dtype != np.float32:
                    arr = arr.astype(np.float32)
                arr = np.ascontiguousarray(arr)
                f = os.path.join(tmp, f"in-{tag}-{i}.bin")
                arr.tofile(f)
                files.append(f)
                req_feeds.append({"name": name, "dtype": _dtype_name(arr), "shape": list(arr.shape), "file": f})
            resp = json.loads(self._backend.bridge.run(json.dumps(
                {"id": self._id, "feeds": req_feeds, "out_dir": tmp, "tag": tag})))
            for o in resp.get("outputs", []):
                files.append(o["file"])
            if not resp.get("ok"):
                raise BridgeError(resp.get("error") or "the model could not be run")
            outs = []
            for o in resp["outputs"]:
                dt = np.dtype(o["dtype"])
                a = np.fromfile(o["file"], dtype=dt)
                outs.append(a.reshape(o["shape"]))
            if output_names:
                by = {o["name"]: a for o, a in zip(resp["outputs"], outs)}
                outs = [by[n] for n in output_names]
            return outs
        finally:
            for f in files:
                try:
                    os.remove(f)
                except OSError:
                    pass

    def close(self) -> None:
        sid, self._id = self._id, None
        if sid is not None:
            try:
                self._backend.bridge.close(sid)
            except Exception:  # noqa: BLE001 - at shutdown the bridge may be gone
                log.debug("closing session %s failed", sid, exc_info=True)

    def __del__(self):
        try:
            self.close()
        except Exception:  # noqa: BLE001
            pass


class BridgeBackend:
    """``create(path, initializers, threads)`` -> session, the call the engine's Runtime makes."""

    def __init__(self, bridge, tmp_dir: str | Path):
        self.bridge = bridge
        self.tmp = str(tmp_dir)
        Path(self.tmp).mkdir(parents=True, exist_ok=True)
        for old in Path(self.tmp).glob("*.bin"):         # leftovers of an earlier run
            try:
                old.unlink()
            except OSError:
                pass

    def create(self, path: str, initializers: dict | None, threads: int) -> AndroidSession:
        inits = None
        init_file = None
        try:
            if initializers:
                init_file = os.path.join(self.tmp, f"inits-{uuid.uuid4().hex[:10]}.bin")
                index, off = [], 0
                with open(init_file, "wb") as f:
                    for name, arr in initializers.items():
                        arr = np.ascontiguousarray(arr)
                        data = arr.tobytes()
                        f.write(data)
                        index.append({"name": name, "dtype": _dtype_name(arr), "shape": list(arr.shape),
                                      "offset": off, "nbytes": len(data)})
                        off += len(data)
                inits = {"file": init_file, "index": index}
            resp = json.loads(self.bridge.create(json.dumps(
                {"model": str(path), "threads": int(threads), "inits": inits})))
            if not resp.get("ok"):
                raise BridgeError(resp.get("error") or "the model could not be loaded")
            return AndroidSession(self, int(resp["id"]), resp["inputs"], resp["outputs"], str(path))
        finally:
            if init_file:                    # the app keeps its own mapping of the file while the session lives
                try:
                    os.remove(init_file)
                except OSError:
                    pass
