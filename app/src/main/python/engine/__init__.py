"""The enhancement engine on a phone: the Windows app's engine (analysis -> plan -> faces -> upscaling ->
finishing, the tiler, the job queue), running on the phone's own processor with ONNX Runtime for Android.

Copied unchanged from boostimise-enhancer-software/engine by tools/sync_engine.py (see SYNCED.txt):
  jobs.py, pipeline.py, sr.py, faces.py, tiling.py, quality.py, color.py, sharpening.py, image_utils.py, verify.py
The phone's own:
  runtime.py    ONNX Runtime sessions through the app (Kotlin) instead of DirectML
The app talks to it through bx_mobile.py.
"""

ENGINE_VERSION = "1.0.0"
