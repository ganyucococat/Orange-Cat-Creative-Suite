# Orange Cat Remix — Android V0.14Lite

Install `Remix-V0.14Lite.apk` by sideloading (tap the file, allow install
from that source if Android asks). Android 10 or newer. It is signed with
its own permanent key, so future versions install as updates over this
one — do not uninstall between versions.

Fully offline: the app requests **zero permissions** (no internet, no
storage). Files are picked with the Android file picker; exports go to
**DCIM/Montages** and OP/ED library clips to **DCIM/OP ED library** by
default. Both folders can be changed in **Settings** (output folder lives
in Settings only, not on the front menu). Front menu: Auto Montage /
Selection Montage / Exclusion Creation / Settings. Orientation follows
the device (portrait = vertical Windows layout, landscape = horizontal),
with the same dark navy purple / vivid orange soft-button look.

## Modes

- **Auto Montage** — load one or more videos (multi-pick); each becomes
  its own montage, queued in order. Shared options (5 / 10 / Custom
  minutes, Review, Include post-credits, Include full video, Extra checks
  included — each with a `?` explanation, exclusion timestamp rows with
  `+`/`−`/◎ target picker, presets) apply to all; tap a video for its
  own options (note at top: individual changes overwrite the shared
  options for that one video only), including Reset This Video.
  All-zero timestamps = auto OP/ED handling with the library scan always
  running; any custom range turns auto-detection off unless Extra checks
  is on. Review shows the chosen clip timecodes before rendering
  (Approve / Reshuffle / Skip).
- **Selection Montage** — Load screen, then the editor opens instantly.
  Mark start/end, Add Segment (previous segments shown green, overlaps
  allowed), Clear, Back; Montage Now asks the length (5/10/Custom) then
  exports using only the selected range(s).
- **Exclusion Creation** — mark an OP/ED range and Exclude exports it
  (with audio) into the OP/ED library, auto-named
  `<Series> OP 01.mp4` / `ED 01.mp4` from the filename (first/second half
  of the episode), never overwriting. Exporting the same range twice
  without moving the markers pops up a notice with a meow. Finish/Back
  returns home. The ◎ target in timestamp rows opens the same editor
  in-app; Exclude there fills the current row and leaves exactly one new
  00:00:00 row below.
- **Settings** — completion sound (built-in meow or upload your own
  wav/mp3; test + on/off), output folder, OP/ED library folder, and
  timestamp presets (reorder ↑/↓, rename, edit ranges, delete).

Editors: preview with audio and a volume slider at the side (never
overlapping the preview), round soft transport buttons (Play/Pause,
Restart, Snap Start, Snap End, Zoom −/+), undo/redo corner (last 5
moves), timestamps on one line, Preview ready/loading only. Touch:
drag markers/playhead, tap to scrub, pinch timeline to zoom, drag the
top strip to scroll. Keyboard: Space play/pause, ←/→ ±5s (Shift ±30s),
`[`/`]` snap start/end, Ctrl+Z undo, Ctrl+Shift+Z / Shift+Z redo.

After export there is **no Open Output Folder** — tap an output name on
the Completed screen to play it. Redo Failed Exports re-runs only the
failed files; Continue returns home; Quit closes. The meow (or your
custom sound) plays once when a run finishes. Progress shows per file
with Cancel; a failed file is skipped and reported at the end.

## Montage rules & honest Android limits

- Exact 5.000s clips (60 = 5 min, 120 = 10 min), scrambled/non-sequential,
  hard cuts, **no audio stream**, 1920×1080 always (4:3 pillarboxed,
  never stretched/cropped), source frame rate kept. Hardware
  MediaCodec decode → OpenGL pillarbox → hardware H.264 encode at
  12 Mbit/s (the hardware encoder has no CRF 17 / preset veryfast —
  12 Mbit/s is the closest equivalent; quality is device-dependent).
  Clip boundaries are frame-accurate in presentation time; the final
  frame of a clip is held if needed so each clip spans 5.000s.
- Naming `<source>_montage_5min.mp4` (or `_10min`/custom), repeats only
  in the filename (`_repeats-12`), never overwriting (`-02`, `-03`, …).
  Sources are never deleted or modified.
- Clip choice favours motion/detail (per-second encoded-size proxy,
  spread across the episode) — it cannot semantically recognise
  transformations/finishers/kaiju fights, so the ~80% action guideline
  is best-effort only, as on Windows.
- OP/ED detection: the library scan fuzzy-matches visuals (lenient
  frame-hash sequence match every 2s over the first/last 10 minutes;
  slight per-episode OP/ED changes pass, and an insert song over a
  different scene does not match because visuals must semi-match).
  Scanning can take up to about a minute per episode. Series is inferred
  from filenames ignoring fansub groups, episode numbers, quality tags
  and hashes; if it cannot be inferred the whole library is scanned.
  An ED detected in the last 20% cuts off everything beyond it unless
  Include post-credits is ticked.
- With **no library match and no custom timestamps** on a 20+ minute
  episode, a conservative heuristic excludes the first 5 minutes and
  last 2.5 minutes (typical OP/ED zones) — this can cut real content;
  add library clips, set custom timestamps, or tick Include full video
  to override. Shorter videos get no heuristic exclusion.
- Exclusion library clips are stream-copied at source resolution with
  audio (recognisable, not downscaled), starting at the keyframe
  at-or-before the marked start. Codecs the MP4 muxer cannot hold
  (some MKV audio/video codecs) will fail honestly in the report.
- Preview depends on the device decoder; a file that will not preview
  may still montage. Rotation metadata is applied best-effort.
- Not yet tested on a real device — Cat's phone/tablet test is the
  final check, especially encoder behaviour on long episodes.
