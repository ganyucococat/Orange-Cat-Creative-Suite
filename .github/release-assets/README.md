# Release assets (base64)

Downloads are published under **GitHub Releases**, clearly labelled:

- **Orange Cat Nip V0.14Stable — Stable, Dev and APK**
  (`nip-v0.14stable`): Windows portable zip containing
  `Stable/Orange Cat Nip/`, `Dev/Orange Cat Nip Horizontal/` and
  `Dev/Orange Cat Nip Vertical/`, plus `Nip-V0.14Stable.apk`.
- **Orange Cat Remix V0.15Lite — Dev, Stable folder and APK**
  (`remix-v0.15lite`): Windows portable zip containing
  `Dev/Orange Cat Remix Horizontal/`, `Dev/Orange Cat Remix Vertical/`
  and `Stable/Orange Cat Remix/`, plus `Remix-V0.15Lite.apk`.

This folder exists only because the repository is uploaded as UTF-8
text. The exact signed APKs and the small binary app assets (orange
cat icon, built-in meow) are stored here base64-encoded (`.b64`).
`.github/workflows/release.yml` decodes and SHA-256-checks them,
rebuilds the Windows portable zips from source with pinned public
dependencies (Python embeddable, PySide6, FFmpeg, libmpv, zig), and
publishes both releases with the workflow's `GITHUB_TOKEN`.

The APKs are the original signed files and are never rebuilt in CI,
so they keep installing as updates. Signing keystores are never
stored in this repository.
