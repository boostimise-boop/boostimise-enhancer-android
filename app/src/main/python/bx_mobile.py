"""The phone app's entry points into the enhancer engine (called from Kotlin through Chaquopy).

Everything takes and returns plain text or numbers (JSON where there is structure), so the Kotlin side needs
no knowledge of Python objects. It is the phone's version of engine/server.py: the same checks, the same job
registry (engine/jobs.py), the same results, without HTTP.

  start(bridge, root, models_dir, cfg)      builds the engine on the phone's processor (``bridge``: OrtBridge)
  health()                                   state, queue, limits (JSON, like /api/health)
  prepare(step)                              loads + checks one model (the setup page's "n of 5")
  analyze(path, scale)                       analysis + faces + recommended settings (like /api/analyze)
  submit(path, name, params)                 starts an enhancement (like /api/enhance)
  jobs(ids)                                  the state of jobs (like /api/jobs)
  cancel(id) / delete(id)
  result_file(id, kind) / wait_png(id, s)    where the result is (jpg | png | preview)
  unload() / details() / log_tail(n) / shutdown()
"""
from __future__ import annotations

import gc
import json
import logging
import os
import platform
import re
import shutil
import sys
import threading
import time
from logging.handlers import RotatingFileHandler
from pathlib import Path

MB = 1024 * 1024
MODES = {"auto", "face", "restore", "upscale"}
FACE_MODELS = {"auto", "codeformer", "gfpgan", "compare"}
EXT_FOR = {"JPEG": "jpg", "PNG": "png", "WEBP": "webp"}
# the models the phone uses (manifest keys) and the order they are made ready in on the setup page
PREPARE_STEPS = ["realesr-general-x4v3", "retinaface", "parsenet", "codeformer", "gfpgan"]
NEEDED = PREPARE_STEPS + ["realesr-general-dni"]
DEVICE_LABEL = "this phone"
UPSCALER = "realesr-general-x4v3"


def steps(cfg: dict | None = None) -> list[str]:
    """The models to make ready. On a phone with little memory the face parser (1.3 GB for one call) is left out:
    the engine then blends restored faces with a soft oval instead of the parsed face shape."""
    c = _S.get("cfg", {}) if cfg is None else cfg
    return [s for s in PREPARE_STEPS if s != "parsenet" or c.get("parse_mask", True)]


def _derive(path: Path) -> Path | None:
    """The upscaler, declared as ONNX operator set 15. ONNX Runtime takes a newer PRelu layer apart into five
    slow operators; declared as 15, its own PRelu kernel runs: 2.4 times faster, the result is identical
    (checked with onnxruntime 1.23 on a PC). The copy is made from the verified original, once."""
    manifest, root = _S.get("manifest") or {}, _S.get("root")
    info = (manifest.get("models") or {}).get(UPSCALER)
    if not info or root is None or path.name != info["file"]:
        return None
    sha = ((manifest.get("files") or {}).get(path.name) or {}).get("sha256", "")[:8] or str(path.stat().st_size)
    out = Path(root) / "derived" / f"{path.stem}-{sha}-o15.onnx"
    if out.is_file() and out.stat().st_size > 0:
        return out
    import bx_onnx

    raw = path.read_bytes()
    if dict(bx_onnx.opsets(raw)).get("", 0) <= 15 or b"PRelu" not in raw:
        return None
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".tmp")
    tmp.write_bytes(bx_onnx.set_opset(raw, 15))
    tmp.replace(out)
    log.info("Made a tuned copy of %s", path.name)
    return out

log = logging.getLogger("bx")
_lock = threading.RLock()
_S: dict = {"state": "stopped", "reason": None}


class ApiError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code, self.message = code, message


def _error(code: str, message: str) -> str:
    return json.dumps({"error": {"code": code, "message": message}})


def _setup_logging(root: Path) -> None:
    lg = logging.getLogger()
    lg.setLevel(logging.INFO)
    if not any(getattr(h, "_bx", False) for h in lg.handlers):
        fmt = logging.Formatter("%(asctime)s %(levelname)s %(name)s: %(message)s", "%H:%M:%S")
        fh = RotatingFileHandler(root / "engine.log", maxBytes=600_000, backupCount=1, encoding="utf-8")
        fh.setFormatter(fmt)
        fh._bx = True  # type: ignore[attr-defined]
        lg.addHandler(fh)
        sh = logging.StreamHandler(sys.stderr)
        sh.setFormatter(logging.Formatter("%(name)s: %(message)s"))
        sh._bx = True  # type: ignore[attr-defined]
        lg.addHandler(sh)


def _need_ready():
    if _S.get("state") != "ok":
        raise ApiError("engine_starting", _S.get("reason") or "The enhancer is starting.")
    return _S["jm"]


def _limits() -> dict:
    c = _S.get("cfg", {})
    return {"max_input_megapixels": float(c.get("max_input_mp", 40)),
            "max_output_megapixels": float(c.get("max_output_mp", 48)),
            "formats": ["jpg", "jpeg", "png", "webp"]}


def _max_scale(w: int, h: int) -> int:
    lim = _limits()["max_output_megapixels"]
    return max([k for k in (1, 2, 4) if w * h * k * k / 1e6 <= lim], default=1)


# ----------------------------------------------------------------------------------------------- start
def start(bridge, root: str, models_dir: str, cfg_json: str = "{}") -> str:
    """Builds the engine. ``cfg``: threads, ram_mb, budget_mb, tile_mb, device, ort_version, max_input_mp,
    max_output_mp, call_s. Returns health()."""
    with _lock:
        if _S.get("state") == "ok":
            return health()
        t0 = time.time()
        root_p = Path(root)
        root_p.mkdir(parents=True, exist_ok=True)
        _setup_logging(root_p)
        cfg = json.loads(cfg_json or "{}")
        _S.update(state="starting", reason=None, cfg=cfg, root=root_p, started=t0)
        try:
            models = Path(models_dir)
            manifest = json.loads((models / "manifest.json").read_text(encoding="utf-8"))
            wanted = steps(cfg) + ["realesr-general-dni"]
            missing = [m for m in wanted if m not in manifest["models"]
                       or not (models / manifest["models"][m]["file"]).is_file()]
            if missing:
                raise FileNotFoundError("Some of the necessary files are missing: " + ", ".join(missing))

            from engine import ENGINE_VERSION, jobs as jobs_mod, sr as sr_mod
            from engine.jobs import JobManager
            from engine.pipeline import EnhancementPipeline
            from engine.runtime import Adapter, Runtime
            from engine.verify import SelfTest

            from bx_backend import BridgeBackend

            sr_mod.CPU_CALL_S = float(cfg.get("call_s", 6.0))     # length of one tile call on the processor
            jobs_mod.JOB_TIMEOUT_S = 3 * 3600                      # a phone takes minutes for a big photo
            jobs_mod.RESULT_TTL_S = 6 * 3600                       # results stay until the user removes them (or 6 h)
            jobs_mod.IDLE_UNLOAD_S = 90                            # models leave the memory after 1.5 idle minutes
            jobs_mod.MIN_FREE_DISK_MB = 300

            ad = Adapter(name=str(cfg.get("device") or "This phone"), shared_mb=int(cfg.get("ram_mb", 0)),
                         memory_budget_mb=int(cfg.get("budget_mb", 1536)), threads=max(1, int(cfg.get("threads", 4))))
            backend = BridgeBackend(bridge, root_p / "tensors")
            rt = Runtime(backend, ad, budget_mb=ad.memory_budget_mb, checker=SelfTest(models, manifest),
                         checks_file=root_p / "selftest.json", pack_id=str(manifest.get("pack", "")),
                         runtime_version=str(cfg.get("ort_version", "")))
            rt.max_tile_budget = int(cfg.get("tile_mb", 768)) * MB
            rt.derive = _derive
            use = manifest
            if not cfg.get("parse_mask", True):                    # no face parser: the pipeline uses oval masks
                use = dict(manifest, models={k: v for k, v in manifest["models"].items() if k != "parsenet"})
            jm = JobManager(root_p / "jobs", lambda: EnhancementPipeline(rt, models, use), DEVICE_LABEL)
            jm.on_idle = rt.unload_all
            jm.start()
            _S.update(state="ok", reason=None, rt=rt, jm=jm, manifest=manifest, models=models, backend=backend,
                      version=ENGINE_VERSION)
            log.info("Enhancer ready on %s: %d threads, %d MB budget, tiles of %d MB (%.1fs)", ad.name, ad.threads,
                     ad.memory_budget_mb, rt.max_tile_budget // MB, time.time() - t0)
        except Exception as e:  # noqa: BLE001
            log.exception("The enhancer could not start")
            _S.update(state="unavailable", reason=f"{type(e).__name__}: {e}")
        return health()


def shutdown() -> str:
    with _lock:
        jm, rt = _S.get("jm"), _S.get("rt")
        if jm:
            jm.stop()
        if rt:
            rt.unload_all()
        _S.update(state="stopped")
    return json.dumps({"ok": True})


# ---------------------------------------------------------------------------------------------- health
def health() -> str:
    jm, rt = _S.get("jm"), _S.get("rt")
    free_mb = None
    root = _S.get("root")
    try:
        if root:
            free_mb = shutil.disk_usage(root).free // MB
    except OSError:
        pass
    out = {
        "status": _S.get("state"), "reason": _S.get("reason") if _S.get("state") != "ok" else None,
        "version": _S.get("version"), "local": True, "device": DEVICE_LABEL,
        "queue": {"waiting": jm.waiting(), **jm.counts()} if jm else {},
        "processed": jm.processed if jm else 0, "limits": _limits(), "disk_free_mb": free_mb,
        "uptime_seconds": round(time.time() - _S["started"], 1) if "started" in _S else 0,
        "models_loaded": rt.loaded() if rt else [],
    }
    return json.dumps(out)


def prepare(step: int) -> str:
    """Makes model number ``step`` ready (loads it; the first time on this phone it is also checked against the
    pack's reference results). The setup page shows "n of N"."""
    try:
        _need_ready()
        rt, models, manifest = _S["rt"], _S["models"], _S["manifest"]
        todo = steps()
        key = todo[int(step)]
        t0 = time.time()
        rt.session(key, models / manifest["models"][key]["file"])
        rt.unload_all()
        gc.collect()
        return json.dumps({"ok": True, "step": int(step), "total": len(todo), "model": key,
                           "seconds": round(time.time() - t0, 1), "check": rt.check_log.get(key)})
    except Exception as e:  # noqa: BLE001
        log.exception("Preparing step %s failed", step)
        return json.dumps({"ok": False, "step": int(step), "total": len(steps()),
                           "error": f"{type(e).__name__}: {e}"})


# --------------------------------------------------------------------------------------------- analysis
def analyze(path: str, scale: int = 2) -> str:
    from engine.image_utils import ImageValidationError, decode_image
    from engine.jobs import to_jsonable

    try:
        jm = _need_ready()
        if int(scale) not in (1, 2, 4):
            raise ApiError("invalid_parameters", "scale must be 1, 2 or 4")
        img = decode_image(Path(path), int(_limits()["max_input_megapixels"] * 1e6))
        jm.touch()
        res = jm.pipeline.quick_analysis(img.rgb, img.format, img.jpeg_quality, img.was_grayscale, int(scale))
        w, h = img.width, img.height
        res["input"] = {"width": w, "height": h, "format": img.format, "max_scale": _max_scale(w, h)}
        del img
        gc.collect()
        return json.dumps(to_jsonable(res))
    except ApiError as e:
        return _error(e.code, e.message)
    except ImageValidationError as e:
        return _error(e.code, str(e))
    except MemoryError:
        return _error("out_of_memory", "Not enough memory (RAM) to look at this photo.")
    except Exception as e:  # noqa: BLE001
        log.exception("Analysis failed")
        return _error("analysis_failed", f"{type(e).__name__}: {e}")


# ---------------------------------------------------------------------------------------------- submit
def _num(v, name: str, kind=float, default=None):
    if v is None or (isinstance(v, str) and v.strip() == ""):
        return default
    try:
        return kind(v)
    except (TypeError, ValueError):
        raise ApiError("invalid_parameters", f"{name}: Input should be a valid number") from None


def _bool(v, name: str, default: bool) -> bool:
    if v is None:
        return default
    if isinstance(v, bool):
        return v
    s = str(v).strip().lower()
    if s in ("true", "1", "yes", "on"):
        return True
    if s in ("false", "0", "no", "off"):
        return False
    raise ApiError("invalid_parameters", f"{name}: Input should be a valid boolean")


def enhance_params(f: dict) -> dict:
    """The settings of an enhancement, checked like the desktop server's enhance_params."""
    from engine.sr import VARIANTS

    p = {
        "mode": f.get("mode", "auto"),
        "scale": _num(f.get("scale"), "scale", int, 2),
        "face_enhance": _bool(f.get("face_enhance"), "face_enhance", True),
        "face_model": f.get("face_model", "auto"),
        "fidelity": _num(f.get("fidelity"), "fidelity"),
        "strength": _num(f.get("strength"), "strength", float, 0.8),
        "denoise": _num(f.get("denoise"), "denoise"),
        "sharpen": _num(f.get("sharpen"), "sharpen"),
        "color_enhance": _bool(f.get("color_enhance"), "color_enhance", True),
        "quality": _num(f.get("quality"), "quality", int, 95),
        "sr_model": f.get("sr_model", "auto"),
    }
    errors = []
    if p["mode"] not in MODES:
        errors.append(f"mode must be one of {sorted(MODES)}")
    if p["scale"] not in (1, 2, 4):
        errors.append("scale must be 1, 2 or 4")
    if p["face_model"] not in FACE_MODELS:
        errors.append(f"face_model must be one of {sorted(FACE_MODELS)}")
    if p["sr_model"] != "auto" and p["sr_model"] not in VARIANTS:
        errors.append(f"sr_model must be 'auto' or one of {sorted(VARIANTS)}")
    for name in ("strength", "fidelity", "denoise", "sharpen"):
        v = p[name]
        if v is not None and not (0.0 <= v <= 1.0):
            errors.append(f"{name} must be between 0 and 1")
    if not (1 <= p["quality"] <= 100):
        errors.append("quality must be between 1 and 100")
    if errors:
        raise ApiError("invalid_parameters", "; ".join(errors))
    return p


def safe_display_name(name: str | None) -> str:
    base = re.split(r"[\\/]", name or "")[-1]
    stem = re.sub(r"[^\w .()-]", "_", base.rsplit(".", 1)[0] if "." in base else base).strip(" .") or "photo"
    return stem[:100]


def submit(path: str, name: str, params_json: str) -> str:
    """Starts an enhancement of the photo at ``path`` (a copy is made: the original stays where it is)."""
    from engine.image_utils import ImageValidationError, probe_image
    from engine.jobs import Job, QueueFull

    tmp = None
    try:
        jm = _need_ready()
        params = enhance_params(json.loads(params_json or "{}"))
        lim = _limits()
        src = Path(path)
        if not src.is_file() or src.stat().st_size == 0:
            raise ApiError("empty_file", "The photo could not be read.")
        free_mb = shutil.disk_usage(jm.output_dir).free // MB
        if free_mb < 600:
            raise ApiError("insufficient_disk_space", f"This phone is low on storage ({free_mb} MB free).")
        job_id = jm.new_id()
        tmp = jm.upload_dir / f"{job_id}.upload"
        shutil.copyfile(src, tmp)
        try:
            fmt, w, h = probe_image(tmp, int(lim["max_input_megapixels"] * 1e6))
        except ImageValidationError as e:
            raise ApiError(e.code, str(e)) from None
        scale = params["scale"]
        out_mp = w * h * scale * scale / 1e6
        if out_mp > lim["max_output_megapixels"]:
            smaller = [k for k in (4, 2, 1) if w * h * k * k / 1e6 <= lim["max_output_megapixels"]]
            hint = f" Use {smaller[0]}x instead." if smaller else " Use a smaller photo."
            raise ApiError("output_too_large", f"{scale}x output would be {w * scale}x{h * scale} "
                                               f"({out_mp:.0f} MP); this phone's limit is "
                                               f"{lim['max_output_megapixels']:.0f} MP.{hint}")
        final = jm.upload_dir / f"{job_id}.{EXT_FOR[fmt]}"
        tmp.replace(final)
        tmp = None
        job = Job(id=job_id, params=params, input_path=final, output_dir=jm.output_dir / job_id,
                  original_name=safe_display_name(name),
                  input_info={"width": w, "height": h, "format": fmt, "bytes": final.stat().st_size,
                              "output_width": w * scale, "output_height": h * scale})
        try:
            jm.submit(job)
        except QueueFull as e:
            final.unlink(missing_ok=True)
            raise ApiError("queue_full", str(e)) from None
        return json.dumps({"job_id": job.id, "status": job.status.value, "input": job.input_info})
    except ApiError as e:
        return _error(e.code, e.message)
    except json.JSONDecodeError:
        return _error("invalid_parameters", "The settings could not be read.")
    except Exception as e:  # noqa: BLE001
        log.exception("Submit failed")
        return _error("submit_failed", f"{type(e).__name__}: {e}")
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


# ------------------------------------------------------------------------------------------------ jobs
def _public(job, position) -> dict:
    d = job.public(position)
    res = d.get("result")
    if res and isinstance(res.get("benchmark"), dict):
        res = dict(res)
        bench = dict(res["benchmark"])
        bench["device"] = DEVICE_LABEL
        bench["gpu"] = (_S.get("cfg") or {}).get("device") or "This phone"
        res["benchmark"] = bench
        d["result"] = res
    return d


def jobs(ids_csv: str) -> str:
    try:
        jm = _need_ready()
        found, missing = [], []
        for jid in [i.strip() for i in (ids_csv or "").split(",") if i.strip()]:
            job = jm.get(jid)
            if job is None:
                missing.append(jid)
            else:
                found.append(_public(job, jm.queue_position(jid)))
        return json.dumps({"jobs": found, "missing": missing})
    except ApiError as e:
        return _error(e.code, e.message)
    except Exception as e:  # noqa: BLE001
        log.exception("jobs() failed")
        return _error("jobs_failed", f"{type(e).__name__}: {e}")


def cancel(job_id: str) -> str:
    jm = _S.get("jm")
    return json.dumps({"ok": bool(jm and jm.cancel(job_id))})


def delete(job_id: str) -> str:
    jm = _S.get("jm")
    if jm and jm.valid_id(job_id):
        jm.delete(job_id)
    return json.dumps({"ok": True})


def result_file(job_id: str, kind: str) -> str:
    """Absolute path of a finished job's result (kind: jpg | png | preview), "" when it is not there."""
    jm = _S.get("jm")
    job = jm.get(job_id) if jm else None
    if job is None or job.status.value != "completed":
        return ""
    name = job.files.get(kind)
    if not name:
        return ""
    p = job.output_dir / name
    return str(p) if p.is_file() else ""


def wait_png(job_id: str, timeout_s: int = 120) -> bool:
    jm = _S.get("jm")
    job = jm.get(job_id) if jm else None
    if job is None:
        return False
    job.png_ready.wait(timeout_s)
    return "png" in job.files


def unload() -> str:
    rt = _S.get("rt")
    if rt:
        rt.unload_all()
    gc.collect()
    return json.dumps({"ok": True})


# ----------------------------------------------------------------------------------------------- details
def details() -> str:
    import numpy

    info = {"python": sys.version.split()[0], "platform": platform.platform(), "numpy": numpy.__version__}
    try:
        import cv2
        info["opencv"] = cv2.__version__
    except Exception as e:  # noqa: BLE001
        info["opencv"] = f"not available ({e})"
    try:
        from PIL import Image
        info["pillow"] = Image.__version__
    except Exception as e:  # noqa: BLE001
        info["pillow"] = f"not available ({e})"
    rt, jm = _S.get("rt"), _S.get("jm")
    info.update({
        "state": _S.get("state"), "reason": _S.get("reason"), "config": _S.get("cfg", {}),
        "models_loaded": rt.loaded() if rt else [], "self_test": dict(rt.check_log) if rt else {},
        "gpu_seconds": round(rt.gpu_seconds, 1) if rt else 0, "queue": jm.counts() if jm else {},
        "processed": jm.processed if jm else 0,
    })
    return json.dumps(info)


def log_tail(max_chars: int = 6000) -> str:
    root = _S.get("root")
    try:
        text = (Path(root) / "engine.log").read_text(encoding="utf-8", errors="replace")
    except (OSError, TypeError):
        return ""
    return text[-int(max_chars):]


def ping() -> str:
    """Is Python, with numpy / OpenCV / Pillow, up on this phone?"""
    import cv2
    import numpy as np
    from PIL import Image

    return f"python {sys.version.split()[0]}, numpy {np.__version__}, opencv {cv2.__version__}, pillow {Image.__version__}"
