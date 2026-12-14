# Video Trimmer

A fully offline Windows portable app that trims blank silence from the
front and back of videos, following the Horizontal Video Editing
Instructions (without subtitles).

## How to use

1. Unzip the portable folder anywhere (no installer, no internet).
2. Open the `Video Trimmer Horizontal` folder and run
   `Video Trimmer Horizontal.exe`.
   - The exe is unsigned, so Windows SmartScreen may warn the first
     time: choose **More info → Run anyway**.
3. The app opens on a main screen: **Auto Trim**, **Manual Trim**,
   **Output Folder**, **Settings**. Choose an **Output
   Folder** first (remembered) — both trim modes stay locked
   until one is set.
4. **Auto Trim**: drag & drop video files in, or click **Load
   Files…**. Each video is trimmed separately, in queue order.
   **Manual Trim**: load one video; the footage preview is on
   top (smooth libmpv: play/pause, scrub, Snap Start/End, zoom,
   volume; left/right arrows move the play marker, Shift+arrows
   jump 30s) and the clear, detailed Premiere-style stereo audio
   waveform timeline is at the bottom (cached after first load).
   Transport is a media-player row of round orange buttons (play
   turns to pause while playing, restart, Snap Start/End pins,
   zoom +/−) under a seek bar; undo/redo round buttons sit at
   the top-right corner above the timeline. Preview status shows
   only "Preview ready" or "Preview loading".
   Mark start and end; only the marked range is kept — everything
   before start and after end is trimmed out. **Ctrl+Z** undoes
   and **Ctrl+Shift+Z** redoes timeline selection moves (last 5
   only; the cache is erased when you leave the editing screen). **Back** asks
   are-you-sure and empties the footage, so re-entering Manual
   Trim is a fresh screen.
5. Optional, in **Settings**: upload your own completion
   sound (wav / mp3 / mp4) or keep the built-in meow, and adjust
   the frame buffer.
6. Click **Trim now** / **Trim Now**.
   - If the front of a video looks like it has two startings (a start,
     a clear stop, silence, then a fresh start), a popup shows both
     timestamps and asks which starting to use. The queue waits for
     your answer — it never guesses. You can also skip that file.
7. When the queue finishes you get a **Completed** report with a meow,
   plus **Open Output Folder**, **Continue**, **Quit**, and — if any
   exports failed — **Redo Failed Exports** (re-runs only the failed
   files with the same settings). **Double-click an output name** on
   the Completed screen to open it in your default player.

## What the trim does

- Removes blank silence at the front (before speech/content starts)
  and at the back (after it ends). Silence inside the video — watching
  a trailer, natural pauses, laughter — is left untouched.
- Leaves a **4-frame buffer** at the front and back: the cut starts
  4 frames before the first speech/content and ends 4 frames after
  the last, based on the source frame rate.
- Exports **Hybrid MP4** (OBS-style fragmented MP4, which stays
  playable even if writing is interrupted).
- Keeps **all audio tracks** with their channels, channel layout, and
  sample rate (for example a stereo mix + mono mic + 5.1 game track).
- Keeps the source resolution and frame rate. Video is H.264, CRF 17,
  preset veryfast, with frame-accurate cuts.
- Output filename is the **same name as the source** (`.mp4`). It
  never overwrites: if the name is taken it adds `01`, then `02`, …
- Source files are never deleted or modified.
- Failed files are skipped, reported at the end, and can be re-run
  with **Redo Failed Exports**.

## Notes

- Silence detection is audio-based (all tracks mixed, adaptive
  threshold starting from the guideline −35 dB). Very quiet speech,
  loud room tone, or music-only intros can occasionally fool it —
  check the first outputs, and use the two-startings popup choice
  when it appears.
- The app is fully offline. The code files (`app.py`, `gui.py`,
  `trimmer_core.py`, `preview.py`, `mpv_player.py`, `theme.py`,
  `launcher.c`) are visible in the
  folder, alongside the bundled Python runtime (`runtime/`) and
  FFmpeg (`tools/`). Licences are in `licenses/`.
- Settings (output folder, sound choice, frame buffer) are stored
  in `settings.json` in the app folder.

## Frame buffer and two-startings preview

- The frame buffer is adjustable in **Settings** (default
  4 frames, saved in `settings.json`; **Reset to Default (4)**
  restores it).
- If two startings are detected, the popup previews the affected
  portion plus 5 seconds with sound (smooth libmpv preview of the
  original; Qt fallback if libmpv cannot load), so you can choose
  Start A or Start B.
- No black command windows appear while trimming.

## Vertical version

This zip contains two folders: `Video Trimmer Horizontal` (this
one) and `Video Trimmer Vertical`, a vertical phone-format
version maintained alongside for vertical testing: same features,
tall narrow ~9:19.5 window, stacked full-width touch-friendly
controls, preview top / waveform bottom in Manual Trim. It is the
same code with a `vertical.json` marker file in its portable
folder. Future changes must be checked in both layouts.

## Touch, pinch and keyboard

Tap/drag markers and playhead, scroll to move the playhead, and
pinch on the timeline to zoom in/out (Windows touchpad pinch /
Ctrl+wheel also zooms). Keyboard still works where available:
arrows, Space, Ctrl+Z / Ctrl+Shift+Z, [ and ].
