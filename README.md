# Boostimise Enhancer for Android

The phone version of **Boostimise Enhancer** (the Windows app in `../boostimise-enhancer-software`). It does the same
things: sign in with Google, upscale 2× / 4×, restore faces and old photos, four enhancement modes with the same
fine-tuning controls, before/after compare with zoom, downloads as PNG / JPG / ZIP, the dashboard with the daily
usage chart, plans, and the same daily limits (it uses the same Supabase account, plans and quota as the Windows
app, so a photo enhanced on the phone counts in the same day).

Photos are **uploaded to the Boostimise enhancement server** (`boostimise-backend`, the same API the website uses)
and enhanced there. The phone needs an internet connection; nothing extra is downloaded after installing. The
server address is `app_settings.api_base` in Supabase (built-in default `https://bmapi.boostimise.com`).

## Install it on a phone

Requirements: Android 10 or newer and an internet connection.

1. Copy `dist/Boostimise-Enhancer-1.2.0.apk` to the phone (USB cable, cloud drive, e-mail to yourself …).
2. Open it from the phone's *Files* app. Android asks once to allow installing from that app
   (*Settings → Install unknown apps*): allow it for the app you opened the file from.
3. Google Play Protect may say the app is "unrecognised" because it is not from the Play Store and is signed with a
   test key. Choose **More details → Install anyway**.
4. Open **Boostimise Enhancer**, press **Continue with Google** (the sign-in page opens in the browser and returns
   to the app), and enter the mobile number once.

Photos can also be sent to the app from the gallery (*Share → Boostimise Enhancer*).

## Notes

* When a newer version is published, the app shows **Update now**: it downloads the APK and opens Android's
  installer (the first time Android asks to allow installs from Boostimise).
* The server has to be running; while it can't be reached, photos say so and can be tried again.
* While photos are being enhanced Android shows a notification (it keeps the work alive when the screen is off).
* Results are saved to *Pictures/Boostimise* (PNG / JPG) and ZIPs to *Downloads*; **Share** opens Android's share sheet.
  The server keeps a result for one hour.
* The APK is signed with a debug key: updates install over it only when they are signed with the same key, so keep
  `android-tools\android-home\debug.keystore` if you want to update by hand later (or uninstall first).

## Building it yourself

The build tools (Java 17, the Android SDK, Gradle) were installed to `C:\Users\<you>\android-tools` (nothing else on
the PC was changed; delete that folder to remove them). Everything is run through `tools\gradle.cmd`:

```powershell
tools\gradle.cmd :app:assembleRelease      # → app\build\outputs\apk\release\app-release.apk
tools\gradle.cmd :app:compileDebugKotlin   # a quick compile check
tools\gradle.cmd :core:cli --args="help"   # the PC checks of the server / sign-in code (see below)
```

`tools\gradle.cmd` also makes Gradle work on Windows builds where Java's internal pipe fails (see
`android-tools\patches\README.txt`). The APK is signed with a debug key kept inside `android-tools\android-home`
(enough for sideloading; a Play Store release needs your own upload key).

The checks of the Kotlin code (`server` does one real enhancement, `supabase-public` only reads public data):

```powershell
tools\gradle.cmd :core:cli --args="server C:\path\to\photo.jpg"
tools\gradle.cmd :core:cli --args="pkce"
tools\gradle.cmd :core:cli --args="auth-server"
tools\gradle.cmd :core:cli --args="zoom-check tools/.work/zoom/oracle.txt"   # after tools\zoom_oracle.py
```

### Other tools

| File | What it is for |
| --- | --- |
| `tools/zoom_oracle.py` | reference data from Pillow for the zoom arithmetic (`core/ZoomMath.kt`), used by `zoom-check` |
| `tools/gen_icons.py` | turns the Lucide icon names used by the screens into `ui/IconData.kt` |
| `tools/make_icons.py` | makes the launcher icon and the in-app logo from the Windows app's artwork |

### Layout

```
core/    plain Kotlin (also runs on a PC): server calls, Supabase calls, Google sign-in redirect server, zoom arithmetic
app/     the Android app: ui/ (Jetpack Compose screens), EnhanceQueue, AccountRepo, ServerLink, ServerEngine, WorkService …
tools/   build and test helpers (above)
dist/    the finished APK (not committed)
```

Backend: the Supabase project of the Windows app (`https://pfdpgttxobqcirfzgrjo.supabase.co`) with its publishable
key; the Google sign-in comes back to `http://127.0.0.1:53214/auth/callback` (the same address the Windows app
uses, which the backend already allows).
