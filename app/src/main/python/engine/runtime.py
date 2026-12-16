"""ONNX Runtime sessions on a phone: the Android twin of the desktop engine/runtime.py.

The modules of the engine (pipeline, faces, sr, tiling, jobs, verify) are the desktop's, unchanged; they
only talk to the ``Runtime`` below, which offers the same calls (``session``, ``run``, ``limit``,
``speed_fit`` ...) but runs every model on the phone's processor.

* The models are run by ONNX Runtime for Android, which lives in the app's Kotlin code. This file
  never imports onnxruntime: it asks a ``backend`` (``create(path, initializers, threads)`` -> a session
  with ``get_inputs()``, ``get_outputs()``, ``run(None, feeds)``). On the phone the backend is
  ``bx_backend.BridgeBackend`` (files + JSON to the Kotlin side), on a PC (tests) it wraps onnxruntime.
* Memory is the limit on a phone, not the speed of a graphics chip: sessions are kept in a small
  least-recently-used cache sized from the phone's RAM (``Adapter.memory_budget_mb``); the tiler is
  given a small memory budget so a tile call stays short and light.
* When a model is first loaded on this phone it runs the pack's self-test (engine/verify.py). A pass is
  remembered (``checks_file``) per phone model + ONNX Runtime version + pack, so it is done once.
* Only the compact upscaler runs here: the heavier upscalers are replaced by it (``substitute``), as the
  desktop does in compatibility mode.
"""
from __future__ import annotations

import gc
import json
import logging
import threading
import time
from collections import OrderedDict
from collections.abc import Callable, Iterable
from dataclasses import dataclass
from pathlib import Path

log = logging.getLogger(__name__)
MB = 1024 * 1024

GENERAL_MODEL = "realesr-general-x4v3"      # the small, fast upscaler: the only one used on a phone
CPU_OK = {"retinaface", "parsenet", "codeformer", "gfpgan", GENERAL_MODEL}
# Memory of the models on the processor, measured with ONNX Runtime 1.23 (tools/mem_probe.py): what a loaded
# model keeps (weights widened to 32 bit) and what one call needs on top of that at its largest input. The
# face parser is the hungry one: 1.3 GB for a single 512 px call.
FOOTPRINT_MB = {"retinaface": 180, "parsenet": 155, "codeformer": 460, "gfpgan": 415}
FOOTPRINT_SR_MB = 70
WORKING_MB = {"retinaface": 300, "parsenet": 1330, "codeformer": 680, "gfpgan": 410}
DETECT_CALL_S = 4.0             # the face detector's call, at most (it is given smaller images when slower)
SETUP_VERSION = 1               # part of the key under which self-test results are remembered


class GpuOutOfMemory(RuntimeError):
    """Out of memory while running a model (the name is the desktop engine's; there is no GPU here)."""


class GpuLost(RuntimeError):
    levels_exhausted = False


class GpuUnreliable(GpuLost):
    """A model computes wrongly on this phone."""


_OOM = ("out of memory", "outofmemory", "failed to allocate", "bad_alloc", "bad allocation", "cannot allocate",
        "alloc failed", "enomem", "oom")


def classify(e: BaseException) -> BaseException:
    msg = str(e).lower()
    if isinstance(e, MemoryError) or any(s in msg for s in _OOM):
        return GpuOutOfMemory(str(e) or "Out of memory")
    return e


@dataclass
class Adapter:
    """What the pipeline's report says about the device (the desktop's Adapter, for a phone)."""
    name: str = "This phone"
    index: int = 0
    cpu: bool = True
    key: str = "android"
    driver: str = ""
    dedicated_mb: int = 0
    shared_mb: int = 0
    integrated: bool = True
    memory_budget_mb: int = 1536
    threads: int = 4

    def as_dict(self) -> dict:
        return {"name": self.name, "index": self.index, "cpu": self.cpu, "key": self.key,
                "memory_mb": self.shared_mb, "budget_mb": self.memory_budget_mb, "threads": self.threads}


# checker(model, session, make, run) -> None if the model computes right, else what is wrong.
Checker = Callable[[str, object, Callable, Callable], "str | None"]


class Runtime:
    def __init__(self, backend, adapter: Adapter, budget_mb: int | None = None, checker: Checker | None = None,
                 checks_file: Path | None = None, pack_id: str = "", runtime_version: str = ""):
        self.backend = backend
        self.adapter = adapter
        self.device_id = adapter.index
        self.cpu = True                         # the processor is the only backend
        self._calls: dict[str, dict[int, float]] = {}   # model -> {padded input pixels: seconds of a tile call}
        self.slow_models: set[str] = set()
        self.lock = threading.Lock()            # one model call at a time
        self._cache_lock = threading.RLock()
        self._sessions: OrderedDict[str, object] = OrderedDict()
        self._key_of: dict[int, str] = {}       # id(session) -> its key
        self._footprint: dict[str, int] = {}
        self.cap = int((budget_mb or adapter.memory_budget_mb) * MB)
        self.gpu_seconds = 0.0                  # seconds spent inside model calls (the report's "gpu_seconds")
        self.lost: str | None = None
        self.checker = checker
        self.checks_file = checks_file
        self.checks_key = f"{adapter.key} | onnxruntime {runtime_version} | pack {pack_id} | setup {SETUP_VERSION}"
        self.levels: dict[str, str] = {}        # model -> "cpu" once it was made and tested
        self.check_log: dict[str, str] = {}     # model -> self-test outcome (Details screen)
        self.max_tile_budget = 768 * MB         # of working memory for one tile call, at most (see ``limit``)
        # ``derive(path)``: a tuned copy of a model file to load instead of the original (or None)
        self.derive: Callable[[Path], "Path | None"] | None = None
        self._untuned: set[str] = set()         # model files whose tuned copy did not load

    # -------------------------------------------------------------------- memory
    def memory(self) -> tuple[int, int] | None:
        used = sum(self._footprint_of(k) for k in self._sessions)
        return used, self.cap

    def limit(self) -> int:
        """Bytes the tiler may build its budget on (half of it is for one tile's working memory)."""
        return int(min(self.cap, self.max_tile_budget))

    def _footprint_of(self, key: str) -> int:
        model = key.split("@", 1)[0]
        if model in self._footprint:
            return self._footprint[model]
        return int(FOOTPRINT_MB.get(model, FOOTPRINT_SR_MB) * MB)

    def make_room(self, need: int, keep: Iterable[str] = ()) -> bool:
        """Unloads the least recently used sessions (except ``keep``) until ``need`` more bytes fit."""
        keep = set(keep)
        with self._cache_lock:
            while True:
                used = sum(self._footprint_of(k) for k in self._sessions)
                if used + need <= self.cap:
                    return True
                victim = next((k for k in self._sessions if k not in keep), None)
                if victim is None:
                    return False
                self._evict(victim, "memory is needed")

    def _evict(self, key: str, why: str) -> None:
        sess = self._sessions.pop(key, None)
        if sess is None:
            return
        self._key_of.pop(id(sess), None)
        log.info("Unloading %s (%s)", key, why)
        close = getattr(sess, "close", None)
        if close is not None:
            try:
                close()
            except Exception:  # noqa: BLE001
                log.debug("closing %s failed", key, exc_info=True)
        del sess
        gc.collect()

    def unload_all(self) -> None:
        with self._cache_lock:
            for key in list(self._sessions):
                self._evict(key, "idle")

    def loaded(self) -> list[str]:
        with self._cache_lock:
            return list(self._sessions)

    # ------------------------------------------------------------------ sessions
    def _create(self, path: Path, initializers=None):
        tuned = None
        if self.derive is not None and str(path) not in self._untuned:
            try:
                tuned = self.derive(path)
            except Exception:  # noqa: BLE001 - the original file does just as well
                log.warning("No tuned copy of %s", path.name, exc_info=True)
                self._untuned.add(str(path))
        try:
            sess = self.backend.create(str(tuned or path), initializers, self.adapter.threads)
        except Exception as e:  # noqa: BLE001
            if tuned is None:
                raise classify(e) from e
            log.warning("The tuned copy of %s does not load here (%s): using the original", path.name, e)
            self._untuned.add(str(path))
            try:
                sess = self.backend.create(str(path), initializers, self.adapter.threads)
            except Exception as e2:  # noqa: BLE001
                raise classify(e2) from e2
        sess._boostimise_level = "cpu"
        return sess

    def _create_fitting(self, key: str, path: Path, initializers=None):
        """_create; out of memory, everything else is unloaded and it is tried once more."""
        try:
            return self._create(path, initializers)
        except GpuOutOfMemory as e:
            log.warning("Loading %s ran out of memory (%s): unloading the other models", key, e)
            self.make_room(1 << 62, keep=())
            return self._create(path, initializers)

    def _store(self, key: str, sess) -> None:
        self._sessions[key] = sess
        self._key_of[id(sess)] = key

    def session(self, key: str, path: Path, initializers: dict | None = None):
        """The session of ``key`` (created on first use). ``key`` is the model's name, optionally with
        ``@variant`` (a denoise strength); ``initializers`` replace weights of the model file by name."""
        if self.lost:
            raise GpuLost(self.lost)
        model = key.split("@", 1)[0]
        with self._cache_lock:
            hit = self._sessions.get(key)
            if hit is not None:
                self._sessions.move_to_end(key)
                return hit
            self.make_room(self._footprint_of(model), keep=())
            if model not in self.levels:
                plain = self._create_fitting(model, path)
                self._test(model, path, plain)          # raises GpuUnreliable if it computes wrongly
                self.levels[model] = "cpu"
                self._store(model, plain)
                if key == model:
                    return plain
            for other in [k for k in self._sessions if k.startswith(model + "@")]:
                self._evict(other, "another variant is needed")    # one denoise blend at a time
            t0 = time.perf_counter()
            sess = self._create_fitting(key, path, initializers)
            self._store(key, sess)
            log.info("Loaded %s on %s in %.2fs", key, self.adapter.name, time.perf_counter() - t0)
            return sess

    # ---------------------------------------------------------------- self-test
    def _remembered(self) -> dict:
        try:
            return json.loads(self.checks_file.read_text(encoding="utf-8")).get(self.checks_key, {})
        except (AttributeError, OSError, ValueError):
            return {}

    def _remember(self, model: str) -> None:
        if self.checks_file is None:
            return
        try:
            data = json.loads(self.checks_file.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            data = {}
        entry = data.pop(self.checks_key, {})
        entry[model] = "ok"
        data[self.checks_key] = entry
        data = dict(list(data.items())[-6:])
        try:
            self.checks_file.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.checks_file.with_suffix(".tmp")
            tmp.write_text(json.dumps(data, indent=1), encoding="utf-8")
            tmp.replace(self.checks_file)
        except OSError as e:
            log.warning("Could not save the self-test result: %s", e)

    def _test(self, model: str, path: Path, sess) -> None:
        """Runs the pack's self-test of ``model`` once on this phone (a pass is remembered)."""
        if self.checker is None:
            return
        if self._remembered().get(model) == "ok":
            self.check_log[model] = "ok (checked earlier)"
            return
        t0 = time.perf_counter()
        problem = self.checker(model, sess, lambda inits: self._create(path, inits), self.run)
        if problem:
            self.check_log[model] = f"wrong result: {problem}"
            log.error("%s computes wrongly on %s: %s", model, self.adapter.name, problem)
            err = GpuUnreliable(f"{model} does not compute right on this phone ({problem})")
            err.levels_exhausted = True
            raise err
        self.check_log[model] = f"ok ({time.perf_counter() - t0:.1f}s)"
        self._remember(model)

    # --------------------------------------------------------------------- upscaler choice
    def substitute(self, key: str) -> str:
        """The upscaler to use in place of ``key``: the small general model, the only one a phone runs."""
        return key if key == GENERAL_MODEL else GENERAL_MODEL

    def detect_pixels(self) -> int:
        """Most pixels the face detector may be given in one call."""
        fit = self.speed_fit("retinaface")
        if fit is None:
            return 640 * 480
        a, b, _ = fit
        return int(max(160_000, min(640 * 480, (DETECT_CALL_S - a) / b if b > 0 else 640 * 480)))

    # --------------------------------------------------------------------- speed
    def note_call(self, model: str, seconds: float, pixels: int) -> None:
        """A call of ``model`` took ``seconds`` for ``pixels`` input pixels: what the tiler sizes the next
        tiles by (``speed_fit``). Calls of the same size are averaged; the eight largest sizes are kept."""
        if pixels < 4096:
            return
        calls = self._calls.setdefault(model, {})
        old = calls.get(pixels)
        calls[pixels] = seconds if old is None else 0.5 * seconds + 0.5 * old
        for px in sorted(calls)[:-8]:
            del calls[px]

    def speed_fit(self, model: str) -> tuple[float, float, int] | None:
        """How long a call of ``model`` takes on this phone as (fixed seconds a, seconds per padded input pixel
        b, pixels of the largest call measured): ``a + b * pixels``. None: nothing measured yet."""
        calls = self._calls.get(model)
        if not calls:
            return None
        px2 = max(calls)
        t2 = calls[px2]
        smaller = [p for p in calls if p * 1.5 <= px2]
        if smaller:
            px1 = max(smaller)
            t1 = calls[px1]
            if t2 > 1.15 * t1:
                b = (t2 - t1) / (px2 - px1)
                return max(t1 - b * px1, 0.0), b, px2
        return 0.0, t2 / px2, px2

    # ----------------------------------------------------------------------- run
    def run(self, sess, feeds: dict, need: int | None = None) -> list:
        """Runs ``sess``. ``need``: working memory this run takes (bytes), when it depends on the input size -
        other models are unloaded first if it would not fit."""
        if self.lost:
            raise GpuLost(self.lost)
        key = self._key_of.get(id(sess))
        if key is not None:
            extra = need if need is not None else int(WORKING_MB.get(key.split("@", 1)[0], 0) * MB)
            if extra > 0:                       # leave the call the room it needs: other models make way for it
                self.make_room(extra, keep={key})
        for attempt in (0, 1):
            try:
                return self._run(sess, feeds)
            except GpuOutOfMemory:
                if attempt or key is None or len(self._sessions) <= 1:
                    raise
                log.warning("Out of memory running %s: unloading the other models and retrying", key)
                self.make_room(1 << 62, keep={key})
        raise AssertionError("unreachable")

    def _run(self, sess, feeds) -> list:
        with self.lock:
            t0 = time.perf_counter()
            try:
                out = sess.run(None, feeds)
            except Exception as e:  # noqa: BLE001
                raise classify(e) from e
            self.gpu_seconds += time.perf_counter() - t0
            return out
