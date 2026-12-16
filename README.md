# Boostimise Enhancer for Android

The phone version of **Boostimise Enhancer** (the Windows app in `../boostimise-enhancer-software`). It does the same
things: sign in with Google, upscale 2× / 4×, restore faces and old photos, four enhancement modes with the same
fine-tuning controls, before/after compare with zoom, downloads as PNG / JPG / ZIP, the dashboard with the daily
usage chart, plans, and the same daily limits (it uses the same Supabase account, plans and quota as the Windows
app, so a photo enhanced on the phone counts in the same day).

Your photos are enhanced **on the phone**; nothing is uploaded for enhancing.

## Install it on a phone

Requirements: Android 10 or newer, a 64-bit ARM phone (nearly every phone made since 2017), about 1.5 GB free
storage (the app ≈ 80 MB, the necessary files ≈ 475 MB, plus room for results). 4 GB of memory is the minimum,
6 GB or more is comfortable (with less than ≈ 5.5 GB the face-detail step uses its lighter setting).

1. Copy `dist/Boostimise-Enhancer-1.0.0.apk` to the phone (USB cable, cloud drive, e-mail to yourself …).
2. Open it from the phone's *Files* app. Android asks once to allow installing from that app
   (*Settings → Install unknown apps*): allow it for the app you opened the file from.
3. Google Play Protect may say the app is "unrecognised" because it is not from the Play Store and is signed with a
   test key. Choose **More details → Install anyway**.
4. Open **Boostimise Enhancer**, press **Continue with Google** (the sign-in page opens in the browser and returns
   to the app), enter the mobile number once, then let it install the necessary files (≈ 475 MB, use Wi-Fi; it
   continues where it stopped if the connection drops, and keeps going with the screen off).

Photos can also be sent to the app from the gallery (*Share → Boostimise Enhancer*).

## What is the same, what is different

Same: the sign-in and accounts, daily limits (account / plan), the enhancement engine (the same Python
code, the same models and the same settings: mode, strength, denoise, sharpen, face model and fidelity, colour),
analysis, the results and their numbers, the dashboard, plans and plan requests, the "Details" log.

Different, on purpose:

* A phone is much slower than a PC with a graphics chip: the enhancer runs on the phone's processor (the safest
  choice across thousands of phone models), so a photo takes noticeably longer than on the PC (how long exactly has
  not been measured on a phone yet). Big photos are enhanced in tiles to stay within memory, and the very biggest are
  limited by the phone's memory: the photo then shows a message saying it is too large for this phone.
* While photos are being enhanced or the necessary files download, Android shows a notification (it keeps the work
  alive when the screen is off). On Android 13+ allow notifications when asked.
* The enhancer's progress is polled (every 0.6 seconds) instead of pushed.
* Results are saved to *Pictures/Boostimise* (PNG / JPG) and ZIPs to *Downloads*; **Share** opens Android's share sheet.
* There is no "desktop check-in" (that is a Windows-only feature).

## Known limits

* **Phones with 16 KB memory pages** (a few of the newest models; Android 15+ can be switched to it on Pixel 8 and
  newer) may not start the enhancer: the Python libraries NumPy, OpenCV and FreeType that the enhancer uses are only
  available here in builds with 4 KB alignment, while everything else in the app (ONNX Runtime, Python itself) is
  16 KB-aligned. If the enhancer does not get ready on such a phone, the setup screen shows the reason ("The enhancer could not start: …") and the **Details** screen (profile menu) has the log.
  Newer builds of those libraries would fix it (then re-run `tools\pc_test.py`, because the engine was tested with
  the versions pinned in `app/build.gradle.kts`).
* Only 64-bit ARM phones (arm64-v8a); not Android 9 or older (minimum Android 10).
* The APK is signed with a debug key: updates install over it only when they are signed with the same key, so keep
  `android-tools\android-home\debug.keystore` if you want to update by hand later (or uninstall first).

## Not tested on a real phone yet

The app was built and tested **without a phone** (there is no Android device or emulator on the build PC). What was
tested on the PC: the Python engine end to end with the real models (the same files the phone uses, run on the PC's
ONNX Runtime), the Kotlin code that calls ONNX Runtime (compared with Python's results, same outputs), the
download of the necessary files against a local test server (including interrupted and expired links), the Google
sign-in redirect handling, the account/plan reads against the real backend (read-only) and the app compiles and
builds. What only a phone can show: how long a photo takes, the real memory limits, and the screens' look and feel.
Please report anything odd (the **Details** screen has a *Copy* button that copies the enhancer's log).

## Building it yourself

The build tools (Java 17, the Android SDK, Gradle) were installed to `C:\Users\<you>\android-tools` (nothing else on
the PC was changed; delete that folder to remove them). Everything is run through `tools\gradle.cmd`:

```powershell
tools\gradle.cmd :app:assembleRelease      # → app\build\outputs\apk\release\app-release.apk
tools\gradle.cmd :app:compileDebugKotlin   # a quick compile check
tools\gradle.cmd :core:cli --args="help"   # the PC checks of the download / sign-in / ONNX code (see below)
```

`tools\gradle.cmd` also makes Gradle work on Windows builds where Java's internal pipe fails (see
`android-tools\patches\README.txt`). The APK is signed with a debug key kept inside `android-tools\android-home`
(enough for sideloading; a Play Store release needs your own upload key).

### The engine

`app/src/main/python` is a copy of the Windows engine (`../boostimise-enhancer-software/engine`) plus the phone adapters
(`bx_mobile.py`, `bx_backend.py`, `bx_onnx.py`). After changing the Windows engine run

```powershell
python tools\sync_engine.py          # copies the engine into app\src\main\python
python tools\sync_engine.py --check  # says whether the phone copy is current
```

Test the engine on the PC with the real models (needs the Python 3.10 environment in `android-tools\venv-phone` and
the model files of the Windows app; nothing is downloaded):

```powershell
& "$env:USERPROFILE\android-tools\venv-phone\Scripts\python.exe" -I tools\pc_test.py
```

The checks of the Kotlin code (`supabase-public` only reads public data, `zip-list` only asks the server for byte ranges of the file list):

```powershell
tools\gradle.cmd :core:cli --args="pkce"
tools\gradle.cmd :core:cli --args="auth-server"
tools\gradle.cmd :core:cli --args="ort-replay tools/.work/ortrec"       # after tools\ort_record.py
tools\gradle.cmd :core:cli --args="pack-test http://127.0.0.1:8765/pack.zip tools/.work/pack"   # with tools\range_server.py
tools\gradle.cmd :core:cli --args="zoom-check tools/.work/zoom/oracle.txt"                    # after tools\zoom_oracle.py
```

### Other tools

| File | What it is for |
| --- | --- |
| `tools/range_server.py`, `tools/make_test_zip.py` | local server (with HTTP Range and expiring links) and a small test pack, to test the download without the internet |
| `tools/ort_record.py` | records ONNX Runtime calls from Python so the Kotlin code can be compared with them |
| `tools/zoom_oracle.py` | reference data from Pillow for the zoom arithmetic (`core/ZoomMath.kt`), used by `zoom-check` |
| `tools/gen_icons.py` | turns the Lucide icon names used by the screens into `ui/IconData.kt` |
| `tools/make_icons.py` | makes the launcher icon and the in-app logo from the Windows app's artwork |
| `tools/mem_probe.py` | measures how much memory each model needs (sets the engine's memory estimates) |
| `tools/pc_bridge.py`, `tools/pc_test.py` | the phone's model bridge in Python, and a test run of the whole phone engine on the PC |

### Layout

```
core/    plain Kotlin (also runs on a PC): model-pack download, Supabase calls, Google sign-in redirect server, ONNX Runtime bridge
app/     the Android app: ui/ (Jetpack Compose screens), EnhanceQueue, AccountRepo, PackManager, EngineHost, WorkService …
tools/   build and test helpers (above)
dist/    the finished APK (not committed)
```

Backend: the Supabase project of the Windows app (`https://pfdpgttxobqcirfzgrjo.supabase.co`) with its publishable
key; the Google sign-in comes back to `http://127.0.0.1:53214/auth/callback` (the same address the Windows app
uses, which the backend already allows).
