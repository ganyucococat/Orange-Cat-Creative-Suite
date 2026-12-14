# Video Trimmer V0.13Stable — Android

Fully offline Android version of Video Trimmer. Trims blank silence from the
front and back of videos (Auto Trim), or lets you mark the exact range to keep
(Manual Trim). Restyled (V0.10) to look as similar as possible to the Vertical
Windows version: cat-badge header, big full-width soft purple/orange
menu buttons (88dp, bold white text, paw/cat icons), dashed-orange
load zone, stacked full-width buttons on every screen, round orange
transport with captions, and the same navy-purple palette (#17102E /
#2A1D52 / #4A3785 / #FF7900). V0.13Stable: same features as V0.12;
this is the stable baseline — install it fresh, and every later
version installs as an update over it (same package + signing key,
versionCode 13 and rising; see SIGNING.md in the source). V0.12 fixes: waveform no longer sits on "Waveform loading…" for minutes
(first audio track only, low-resolution buckets, strided scan, progressive
rendering with % as peaks arrive, 12 s decoder-stall abort, partial/fallback
message instead of hanging, cancellable by leaving/loading another file,
preview never blocked); "Open Output Folder" removed entirely — instead,
tap an output name on the Completed screen to play it in your video player.
Kept from V0.11: Auto Trim head/tail analysis with live progress and
untrimmed-export fallback, Output Folder setting in Settings only.

## Install

1. Copy `Trim-V0.13Stable.apk` to your phone/tablet (Android 10 or newer).
2. Tap it and allow **Install unknown apps** for your Files/Gallery app if
   Android asks. This is a debug-signed sideload APK (not from Play Store),
   so Android will warn that the developer is unknown — that is expected.
3. Open **Video Trimmer**. No account, no internet, no setup.
4. Future versions: just install the newer APK over this one — it
   updates in place and keeps your settings.

## Permissions

- **No internet permission at all** — the app cannot go online.
- **No storage permission.** Videos are picked with Android's own file picker,
  and exports are saved through MediaStore (default folder) or into a folder
  you choose yourself. Android 10+ scoped storage handles the rest.

## How to use

- **Orientation follows the device**: portrait = vertical layout,
  landscape = horizontal layout. Rotating mid-edit keeps your markers,
  playhead, waveform and zoom.
- **Auto Trim**: tap **Load Files…**, pick one or more videos (multi-pick),
  then **Trim now**. Each video is analysed (all audio tracks together) and
  the blank silence at the front/back is removed, keeping the frame buffer
  (default 4 frames, adjustable in Settings). If the front looks like two
  startings (a start, a stop, silence, then a fresh start within 20 s), a
  popup asks **Start A / Start B / Skip file** — it never guesses.
- **Manual Trim**: **Load…** one video. Preview (hardware decoding) on top,
  volume slider at the side of the preview, scrub bar and round buttons
  (Restart, Play/Pause, Snap Start, Snap End, Zoom −/+) below the preview,
  timestamps on one line at the left, playhead time at the right above the
  undo/redo buttons, waveform timeline at the bottom. Preview status shows
  only **Preview ready** / **Preview loading**. **Back** asks are-you-sure
  and clears the footage, so re-entering is a fresh editor.
  - Touch: tap/drag on the timeline to move the playhead, drag the orange
    start/end markers, **pinch the timeline to zoom in/out**, drag the top
    strip of the timeline to scroll when zoomed. Long-press a round button
    to see its name.
  - Keyboard (Bluetooth/tablet): **Space** play/pause, **←/→** ∓5 s
    (**Shift** = 30 s), **[** snap start, **]** snap end,
    **Ctrl+Z** undo / **Ctrl+Shift+Z** redo (last 5 marker moves).
- **Settings**: frame buffer (default 4, reset button), completion sound
  on/off, **upload a custom sound** (picked via the file picker, copied into
  app storage, with a Test button; built-in meow otherwise), and the
  **output folder**.
- **Output folder**: default is **DCIM/Trimmed edits** (shows in Gallery).
  In Settings you can choose any other folder instead; the choice is
  remembered. Output filename is the same as the source (`.mp4`), never
  overwriting — `01`, `02`, … are added if the name is taken. Source files
  are never deleted or modified.
- **Completed** screen: report, **tap an output name to play it**,
  **Continue**, **Quit**, and **Redo Failed Exports** if anything failed. A meow (or your
  custom sound) plays when trimming finishes.

## Honest limits vs the Windows version

- **Export is a lossless stream copy, not a re-encode.** All video/audio
  tracks are copied as-is (fast, no quality loss, keeps resolution/frame
  rate), but the cut starts at the **keyframe at-or-before** your chosen
  start, so up to a second or so of extra footage can remain at the front
  depending on the source. It is **not frame-accurate** and **not
  Hybrid/fragmented MP4** — a regular MP4 is written. If writing is
  interrupted, that one output may be unplayable (the source is untouched).
- Codecs the Android MP4 muxer cannot hold (some HEVC/AV1/Opus-in-MP4
  combinations, DRM, subtitle/data tracks) will fail with a message in the
  report or be left out (subtitle/data tracks are not copied) rather than
  silently producing a broken file. H.264 + AAC — the common case — works.
- Silence detection is audio-based (adaptive threshold from the −35 dB
  guideline, all audio tracks merged). Very quiet speech, loud room tone or
  music-only intros can occasionally fool it — check the first outputs.
  A video with no audio track cannot be auto-trimmed (Manual Trim still
  works, without a waveform).
- The waveform is a peak view of the first audio track only (not separate
  stereo channels like Windows, and other tracks are not merged in).
- Preview uses Android's hardware decoder; a codec your device cannot
  decode may not preview even if trimming would work.
- Built and signature-verified on Linux; **V0.09 was tested by Cat on a real device (functionality OK);
  V0.13Stable has not yet been device-tested.

## Source / rebuilding

Source is in `~/workspace/video-trimmer/android/` (single framework-only Java
file, no Gradle/AndroidX): `src/com/cat/videotrimmer/MainActivity.java`,
`AndroidManifest.xml`, `res/`, `assets/meow.wav`, and `build_apk.sh`, which
downloads its own JDK 17 + Android platform 34 / build-tools 34.0.0 into
`toolchain/` on first run and produces `Trim-V0.13Stable.apk`
(min Android 10 / API 29, target API 34, debug-signed).
