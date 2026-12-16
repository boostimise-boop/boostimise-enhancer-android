"""Records what the phone engine asks of its model runner, to replay it through the Kotlin runner (core/OrtBridge.kt).

    android-tools\venv-phone\Scripts\python.exe -I boostimise-android\tools\ort_record.py

It runs the engine's start-up checks (every model is created and run on the pack's reference inputs, including the
blended upscaler weights) with the PC bridge, and keeps every request, answer and tensor file in
tools/.work/ortrec. Then:

    tools\gradle.cmd :core:cli --args="ort-replay tools/.work/ortrec"

feeds the same requests to OrtBridge (ONNX Runtime's Java API, the same calls the app makes) and compares what
comes back with what Python's ONNX Runtime computed.
"""
from __future__ import annotations

import json
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "boostimise-android" / "app" / "src" / "main" / "python"))
sys.path.insert(0, str(HERE))

REC = HERE / ".work" / "ortrec"


class RecordingBridge:
    def __init__(self, inner):
        self.inner = inner
        self.seq = 0
        self.log = open(REC / "session.jsonl", "w", encoding="utf-8")

    def _copy(self, path: str, tag: str) -> str:
        dst = REC / "files" / f"{self.seq:04d}-{tag}-{Path(path).name}"
        shutil.copyfile(path, dst)
        return str(dst.relative_to(REC)).replace("\\", "/")

    def _write(self, rec: dict) -> None:
        self.log.write(json.dumps(rec) + "\n")
        self.log.flush()

    def create(self, req_json: str) -> str:
        self.seq += 1
        req = json.loads(req_json)
        rec_req = json.loads(req_json)
        if req.get("inits"):
            rec_req["inits"]["file"] = self._copy(req["inits"]["file"], "inits")
        resp_json = self.inner.create(req_json)
        self._write({"seq": self.seq, "op": "create", "req": rec_req, "resp": json.loads(resp_json)})
        return resp_json

    def run(self, req_json: str) -> str:
        self.seq += 1
        req = json.loads(req_json)
        rec_req = json.loads(req_json)
        for f_rec, f in zip(rec_req["feeds"], req["feeds"]):
            f_rec["file"] = self._copy(f["file"], "in")
        resp_json = self.inner.run(req_json)
        resp = json.loads(resp_json)
        for o in resp.get("outputs", []):
            o["file"] = self._copy(o["file"], "out")
        self._write({"seq": self.seq, "op": "run", "req": rec_req, "resp": resp})
        return resp_json

    def close(self, sid: int) -> None:
        self.seq += 1
        self._write({"seq": self.seq, "op": "close", "id": int(sid)})
        self.inner.close(sid)


def main() -> int:
    import bx_mobile
    import onnxruntime as ort
    from pc_bridge import PcBridge

    shutil.rmtree(REC, ignore_errors=True)
    (REC / "files").mkdir(parents=True)
    models = ROOT / "boostimise-enhancer-software" / "data" / "engine" / "models-1"
    bridge = RecordingBridge(PcBridge())
    cfg = {"threads": 4, "ram_mb": 8000, "budget_mb": 3000, "tile_mb": 768, "device": "PC (record)",
           "ort_version": ort.__version__}
    health = json.loads(bx_mobile.start(bridge, str(REC / "root"), str(models), json.dumps(cfg)))
    print("start:", health["status"], health.get("reason") or "")
    if health["status"] != "ok":
        return 2
    for step in range(len(bx_mobile.steps())):
        r = json.loads(bx_mobile.prepare(step))
        print(f"  prepare {step + 1}/{r['total']} {r.get('model')}: {r.get('check') or r.get('error')}")
        if not r["ok"]:
            return 3
    bx_mobile.shutdown()
    bridge.log.close()
    n = sum(1 for _ in open(REC / "session.jsonl", encoding="utf-8"))
    size = sum(p.stat().st_size for p in (REC / "files").iterdir())
    print(f"recorded {n} calls, {size / 1e6:.1f} MB of tensors in {REC}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
