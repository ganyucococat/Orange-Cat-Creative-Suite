# Orange Cat Creative Suite

Source code for Cat's offline video tools:

- `orange-cat-nip/` — Orange Cat Nip video trimmer (Windows + Android)
- `orange-cat-remix/` — Orange Cat Remix episode-to-montage maker (Windows + Android)
- `orange-cat-editor/` — Orange Cat Editor (Windows, horizontal)
- `shorts-editor/` — Shorts Editor (Windows, horizontal; Scene 1 selection, Scene 2 editor)

## Downloads (GitHub Releases)

Stable, Dev and APK downloads are under **Releases**:

- **Orange Cat Nip V0.14Stable — Stable, Dev and APK**: Windows
  portable zip with `Stable/Orange Cat Nip/`,
  `Dev/Orange Cat Nip Horizontal/` and `Dev/Orange Cat Nip Vertical/`,
  plus the Android `Nip-V0.14Stable.apk`.
- **Orange Cat Remix V0.15Lite — Dev, Stable folder and APK**:
  Windows portable zip with `Dev/Orange Cat Remix Horizontal/`,
  `Dev/Orange Cat Remix Vertical/` and `Stable/Orange Cat Remix/`,
  plus the Android `Remix-V0.15Lite.apk`.

This repository contains UTF-8 source, specs, tests and build scripts.
Build outputs, portable runtimes, training data, toolchains and
signing keystores are not included. The exact signed APKs and small
binary app assets (icon, meow) are stored base64-encoded under
`.github/release-assets/` so the release workflow can publish them;
see that folder's README.
