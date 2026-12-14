# Orange Cat Remix Vertical

A fully offline Windows portable app that turns episode videos into
scrambled action montages, following the Episodic Review Montage rules.
Phone-format vertical window (tall and narrow, stacked
touch-friendly controls); same features as the Horizontal version.
Dark navy purple theme with white words and vivid orange accents,
pawprint / cat-head button motifs. 🐾

## How to use

1. Extract the whole zip to a folder (keep all files together).
2. This zip contains **Dev** (Orange Cat Remix Horizontal +
   Orange Cat Remix Vertical, orientation labelled) and **Stable**
   (Orange Cat Remix). Open a folder and double-click its exe.
   - The exe is unsigned, so Windows SmartScreen may show a warning the
     first time. Choose **More info → Run anyway** if you trust this copy.
3. The app opens on a **main screen**: **Auto Montage**,
   **Selection Montage**, **Exclusion Creation**, **Output Folder**,
   and **Settings**. The **output folder must be set first** (it is
   remembered) before the montage options unlock.
4. **Auto Montage:** drag & drop video files into the window, or click
   **Open Files…**. Multiple videos form a queue; each video becomes
   its **own separate montage**, processed one after another.
5. In **Settings** you can change the completion sound (upload
   `.wav`, `.mp3`, or `.mp4` — audio is extracted from mp4 and trimmed
   to 15 seconds — or use the built-in meow 🐱) and manage timestamp
   presets: reorder, rename, delete, and edit them.
6. Click **Next**, choose **5 Mins** (60 clips) or **10 Mins**
   (120 clips, single file) for the whole queue.
7. Optional checkboxes (hover the **?** beside each for an explanation):
   - **Review clips** — see thumbnails of the chosen clips for each file
     before rendering, reject clips, and get replacements.
     Unticked = fully automated.
   - **Extra checks included** — with **no custom timestamps**, the
     `library` OP/ED scan **always runs** and this checkbox is
     disabled. It is only an option when custom timestamps exist,
     deciding whether the library scan is added on top of your ranges.
     The scan excludes OP/ED clips made with Exclude Maker,
     using fuzzy audio matching double-checked with a lenient
     semi-visual match, so an OP song played as an insert song over a
     different scene is not excluded. The series is inferred from the
     episode filename, ignoring fansub group names; if it cannot be
     inferred, the whole library is scanned.
   - **Include post-credits** — when an ED exclude is detected in the
     last 20% of the episode, normally nothing beyond it is included.
     Tick this to keep post-credit scenes (the ED itself is still
     excluded).
   - **Include full video** — skip all OP/ED checks (auto-detection
     and library Extra checks), so clips can come from the full video
     including OP/ED. Manual exclusion timestamps you enter still
     apply.
8. Optional exclusion ranges: enter `HH:MM:SS` – `HH:MM:SS` ranges to
   exclude (press **+** for more rows; the list scrolls).
   - **All rows `00:00:00`–`00:00:00`:** the app auto-detects and skips
     opening / ending / title / preview / advertisement segments
     (best effort).
   - **Any range entered:** auto-detection turns **OFF** completely and
     only your entered ranges are excluded, plus library OP/ED if
     **Extra checks included** is ticked.
   - The **◎ target button** beside a range opens Exclude Maker in-app:
     mark the area on the video, click **Exclude** to fill in the
     timestamps, then **Finish** to return.
   - The screen lists the **videos to output**, each with its applied
     settings. Clicking a video opens its **individual options page**
     (output time **5 / 10 / Custom** minutes, checkboxes, Exclude
     Time Ranges, presets, **Reset This Video**); **← Back to Videos**
     returns to the list. A note at the top reminds you individual
     changes overwrite the shared options for that 1 video only. There are no
     global timestamps; a video with no ranges uses auto-detection +
     library scan. **Reset This Video** clears its individual edits.
     If any video has individual settings, a confirmation screen lists
     the whole queue before exporting.
   - **Preset** row: save the selected video's timestamps as a named
     preset, load a preset into the selected video, or delete one.
     Presets are stored in `presets.json` and managed in Settings.
9. **Start Montage.** Progress and the current file are shown; **Cancel**
   stops the queue. A file that fails is skipped and reported at the end.
10. When the whole queue finishes, the meow / your sound plays once and
    **Completed** appears. **Open Output Folder** opens the export
    folder, **Continue** returns to the main screen, **Quit** exits.
    If any exports failed, **Redo Failed Exports** re-runs only the
    failed files with the same settings.

## Selection Montage

**Selection Montage** (main screen) works on **one video at a time**:
choose the video and the selection editor opens instantly once it
is loaded (no intermediate Choose/Open page, no timer screen first). Set the start and end
markers, then **Montage Now** — that triggers the timing choice
(5 Mins / 10 Mins / Custom); click **OK** to export.
**Add Segment** keeps the current range (shown green on the timeline)
and lets you choose another; segments may overlap. **Clear** clears
previously selected timestamps. Only the selected range(s) will be
used for montage. **Back** returns to the main screen.

## Exclude Maker and the library

**Exclusion Creation** on the main screen opens the same editor inside
the app to create library OP/ED clips. Editors support drag & drop
(one file), smooth libmpv preview (hardware decoding, original file, no proxy wait) with audio and a volume slider at the
right side of the preview in both orientations, soft round orange **Play/Pause**, **Restart**, **Snap Start** / **Snap End**
(shortcuts `[` and `]`) and **Zoom +/−** icon buttons — hover an icon
for 2 seconds to see what it does — plus **Undo** / **Redo** turning
arrows at the corner above the timeline (**Ctrl+Z** / **Ctrl+Shift+Z**,
last 5 moves, cache erased when you leave the editor). Buttons sit
below the preview and the timeline at the bottom; nothing overlaps
the preview. The selected range shows timestamps only, with the
playhead time on the right above Undo/Redo. Markers can
never cross (start always stays before end). The preview status only
ever says **Preview ready** or **Preview loading**. No
black command windows pop up while scrubbing or exporting.

The **`Exclude Maker`** folder inside this folder contains a second
app (sharing this folder's runtime and FFmpeg). Double-click
**`Exclude Maker.exe`** to open it standalone, or use the ◎ target
button in the main app for the in-app version.

1. **Load** a video (mp4, mkv, and other common formats), or drag &
   drop one file into the editor. A poster frame shows immediately and
   preview plays through the bundled libmpv engine with hardware
   decoding, so playback and scrubbing stay smooth like a video
   editor; a poster frame shows instantly while it loads. (If libmpv
   ever fails to load, it falls back to a proxy preview with a
   loading bar below the preview.)
2. Preview with the play button or **spacebar**; **left/right arrows**
   move the playhead (Shift = bigger steps); **mouse scroll** up moves
   forward, down rewinds; **Zoom +/−** buttons zoom the timeline.
3. Drag the **front/back markers** to highlight an area — they snap to
   the playhead when dragged close. **Restart** resets the markers to
   the start and end (markers never reset on their own).
4. **Exclude** exports the highlighted area as a small, recognisable
   file with audio into the **`library`** folder, auto-named by series
   (inferred from the filename, fansub groups ignored) and position:
   first half = `Series OP 01.mp4`, second half = `Series ED 01.mp4`,
   then `OP 02`, … — never overwriting. A series known by multiple
   names can carry aliases in the filename separated by ` + `.
   Exporting the same unmoved range twice shows an "already done"
   popup with a meow instead of exporting again.
5. **Finish** closes the standalone app / returns to the main screen
   in-app. In-app, **Exclude** fills in the timestamps instead of
   exporting a library file.

## Output

- File name: `<episode name>_montage_5min.mp4` (or `_10min`).
  If footage was scarce and clips had to repeat, the name says so, e.g.
  `Ep 01_montage_5min_repeats-12.mp4` — that filename note is the only
  repeats notification. Existing files are never overwritten; a new
  version gets `-02`, `-03`, …
- Exact 5.000-second clips, scrambled (non-sequential), hard cuts,
  no transitions, titles, watermark, or audio.
- 1920×1080 always, source frame rate kept, H.264 CRF 17 preset
  `veryfast`, yuv420p, lanczos scaling. 4:3 sources keep pillarbox bars
  (never stretched or cropped). Outputs are verified with ffprobe
  (duration, resolution, fps, no audio) before being reported.
- Expect large files: roughly 450–550 MB for 5 minutes at 1080p60,
  about double for 10 minutes.
- Your source videos are **never deleted or modified**. The app only
  cleans up its own temporary files.
- Settings (last output folder, completion sound choice) are stored in
  `settings.json` in this folder. No internet is used at runtime.

## Honest limitations of clip selection

The app works fully offline, so it cannot truly *see* kaiju, heroes,
transformations or finishers the way a person can. It scores candidate
5-second windows with motion, scene-change and audio-energy heuristics,
rejects majority-still windows (the guidelines' frame-pair test) and
black/title-like segments, spreads picks across the episode, and avoids
overlapping windows where possible. That favours action-filled clips,
but some dialogue or human-only clips can still slip in, and
auto-detection of openings/endings/ads is best effort, not exact.
Use the **Review** checkbox and/or exclusion ranges when you want
control. If an episode has too little usable action, offset variants
(shifted ≥2.5s) and then exact repeats spaced far apart fill the
length, noted only in the filename.

## What's in this folder

- `Orange Cat Remix*.exe` — small launcher (source: `launcher.c`)
- `app.py`, `gui.py`, `montage_core.py`, `exclude_core.py`,
  `exclude_maker.py`, `theme.py` — the apps' source code, visible and
  editable; `montage_core.py` holds montage logic, `exclude_core.py`
  holds library naming/scanning logic
- `library/` — OP/ED exclude clips made with Exclude Maker
- `Exclude Maker/` — the Exclude Maker app (exe + code), sharing this
  folder's runtime, tools, and library
- `assets/meow.wav` — built-in completion meow
- `runtime/python/` — bundled Python runtime + PySide6 GUI library
- `tools/ffmpeg.exe`, `tools/ffprobe.exe` — bundled FFmpeg binaries
- `settings.json` — created/updated by the app (output folder, sound)
- `presets.json` — saved exclusion-timestamp presets
- `custom_sound.wav` — created only if you upload your own sound
- `licenses/` — third-party licence texts (Python, Qt/PySide6, FFmpeg)

No installer is needed and nothing is written to the registry. To
uninstall, delete the folder.
