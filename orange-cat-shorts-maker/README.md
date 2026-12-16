# Orange Cat Shorts 0.03Stable

Succeeding product to Shorts Editor (`shorts-editor/`). Formerly Orange Cat
Shorts Maker; Android 0.02 confirmed by Cat, renamed and promoted stable.

Flow: Select Files explorer (video files only, mass select, preview) →
queue (drag reorder) → per video trim (markers/waveform/hotkeys) → frame
pick in trimmed range (Skip option) → thumbnail editor (screenshot =
(Base Layer), templates save-as/apply/manage) → final review → Render
(trim, thumbnail composite as first frame).

## Android
- `android/` — package `com.orangecat.shortsmaker`, versionCode 3,
  versionName 0.03Stable, label Orange Cat Shorts. Build: `android/build.sh`
  (manual aapt2/javac/d8/apksigner, no Gradle; decode
  `app/res/raw/csp_template.db.b64` to `csp_template.db` first).
- APK: `release-assets/Orange-Cat-Shorts-0.03Stable.apk.b64`
  (`base64 -d` to recover; sha256 in SHA256SUMS). Also in Drive Output.

## Windows
- `windows/` — PySide6 port, same flow. `python3 windows/build_portable.py`
  downloads Python embeddable + PySide6 + FFmpeg + zig and builds
  `Orange-Cat-Shorts-0.03Stable-Windows-Portable.zip` (122 MB, unsigned exe,
  SmartScreen warning expected).
- Launcher exe: `release-assets/Orange-Cat-Shorts.exe.b64` (launcher only —
  needs the portable folder's runtime/tools; full zip is too large for this
  repo's snapshot push, so the full portable zip lives in Drive:
  https://drive.google.com/file/d/1DtCg29IZwfFTqHW7YHRZnuEoojW2h4EZ/view?usp=drivesdk
  sha256 `2a4b93120c334f544892dd3d92fdd920e55cce147e5492d1590ae7b922434bc5`).
- Windows build not yet run on a real Windows machine; core + GUI smoke
  tests pass headless (see `windows/tests/`).
