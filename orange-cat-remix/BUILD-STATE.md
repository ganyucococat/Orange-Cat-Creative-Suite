# Episode to Montage — build state checkpoint

Updated 2026-12-13 ~04:21 SGT. If credit runs out, pause; resume check
scheduled Dec 19 06:00 +08. Resume from the last verified stage below
without redoing completed work.

## Spec decisions (all confirmed by Cat)
- Windows portable exe first, Android deferred. Fully offline runtime.
- Queue: each video its own separate montage, sequential. 5/10 min for
  whole queue; 10 min = single file (120 clips).
- Review checkbox (off = fully automated; on = thumbnail review per file,
  reject/replace, then render).
- Exclusion timecode rows HH:MM:SS prefilled 00:00:00, + button adds rows,
  small scrollable panel. All-zero = auto-detect OP/ED/ads only. ANY
  non-zero range = auto-detect OFF, only user ranges excluded.
- Repeats notified ONLY in filename (`_repeats-N`), never overwrite (-02…),
  remember output folder, never delete sources, custom completion sound
  (wav/mp3/mp4-extract, trimmed 15s) + built-in meow, progress/cancel,
  failed file skipped + reported at end, Completed + Continue/Quit,
  sound once at queue end.
- Montage: exact 5.000s scrambled clips, 1920x1080, source fps,
  H.264 CRF17 veryfast yuv420p, lanczos, 4:3 pillarbox, no audio,
  ffprobe verification, heuristic clip selection (motion/scene/audio,
  still rejection), offset variants then exact repeats spaced apart.
- Theme: dark navy purple base (#17102E), muted purple panels, vivid
  orange accent (#FF7900) rounded/circular elements standing out, white
  words, bold clean layout (Cat's reference image; no logos/branding).
  Buttons rounded rectangles with drawn pawprint/cat-head motifs.
- Version V0.01 ONLY in zip filename:
  `Episode-to-Montage-V0.01-Windows-Portable.zip` in
  `~/workspace/goals/offline-video-editing-software-for-windows-and-android/files/`
  Not in app title/start screen/README/folder name. Internal
  `VERSION = "V0.01"` constant in montage_core.py is fine, not displayed.

## Done and verified
- `SPEC.md` updated with all corrections + theme.
- `src/montage_core.py` — full core (timecodes, exclusions both modes,
  analysis, auto-detect, candidates, selection/spacing/repeats, scramble,
  replace-rejected, naming, chunked render + concat, verify, thumbnails,
  custom sound, settings, queue with failure-skip/cancel).
- `src/gui.py` — PySide6 GUI, 5 pages (start/options/review/progress/
  completed), drag-drop, queue, output picker remembered, sound upload,
  5/10 radio, Review checkbox, scrollable exclusion rows with +/−,
  worker thread with review handshake, cancel, Completed + sound once.
  Theme + paw/cat icons drawn in code. Compiles (py_compile OK).
- `src/app.py` entry, `src/launcher.c` native launcher source.
- `assets/meow.wav` synthesised (75KB).
- `README.md` written (no version in it).
- `tests/test_core.py`: **25 unit tests pass** (timecode, exclusions both
  modes, naming/no-overwrite, selection spacing/spread/repeats/offset,
  scramble, replace, candidates, auto-detect black leader, settings).
- `tests/e2e_test.py`: **passes** — queue of 3 (wide 16:9 30fps, corrupt
  skipped+reported, 4:3 25fps short source → `_repeats-6` filename),
  8-clip override = 40.000s, 1920x1080, correct fps, no audio both;
  user-exclusion mode; second run no-overwrite `-02`; cancel works;
  custom sound extracted from mp4. Production-settings render check:
  2 clips CRF17 veryfast = 10.000s 1920x1080 30fps no audio.
- Downloads in `build/downloads/`: python-embed.zip (3.12.8 embed amd64),
  pyside6_essentials + shiboken6 6.12.1 win_amd64 wheels,
  ffmpeg-win.zip (gyan.dev essentials, ffmpeg 9.1, has ffmpeg/ffprobe.exe).
- `build_portable.py` written: assembles `dist/Episode to Montage/`
  (visible source, README, meow, settings.json, runtime/python embeddable
  with site-packages enabled, PySide6 pruned to Core/Gui/Widgets +
  platforms/imageformats plugins, tools/ffmpeg+ffprobe, licenses),
  compiles launcher, zips to goal files folder with V0.01 zip name.
- Zig 0.13.0 at `build/tools/zig/zig` (for launcher cross-compile if
  mingw unavailable). PySide6 Linux venv at `build/etm-venv/`
  (GUI offscreen test needs libEGL — apt install libegl1 libgl1 etc.,
  or skip and state GUI not run).
- NOTE: /tmp is only 512MB tmpfs — keep big stuff under ~/workspace.

## Remaining
1. Launcher compile: mingw apt install was running in background
   (proc_b1edf3d6a69b, log /tmp/mingw-install.log) — check
   `which x86_64-w64-mingw32-gcc`; if absent, use
   `build/tools/zig/zig cc -target x86_64-windows-gnu -mwindows -municode`
   and update build_portable.py to fall back to zig.
2. Run `python3 build_portable.py`; verify exe with `file`
   (PE32+ x86-64 Windows GUI), list dist contents + sizes, verify zip
   contents (folder `Episode to Montage/` inside, no version in folder),
   check settings.json/meow/README/source present, ffmpeg.exe present.
3. GUI check as far as possible: py_compile done; try offscreen run with
   build/etm-venv + QT_QPA_PLATFORM=offscreen after installing libegl1
   (screenshots of 5 pages, inspect theme/readability). If blocked,
   report GUI not run on Windows/Linux, Cat's PC test is final check.
4. Re-run unit + e2e tests once before final report (fast).
5. Final report to parent: zip path + size, folder contents summary,
   test numbers, limitations (heuristic clip selection, auto-detect
   best effort, unsigned SmartScreen, GUI/Windows not run here).
   Do NOT edit MEMORY.md/GOAL.md/Space, do NOT upload to Drive.

## Completed 2026-12-13
- Launcher compiled with Zig cc (mingw apt hung, killed): PE32+ GUI x86-64.
- Portable folder built: 324.0 MB unzipped (runtime 99M, tools 211M).
- Zip delivered: Episode-to-Montage-V0.01-Windows-Portable.zip, 120.7 MB,
  275 entries, top folder "Episode to Montage" (no version in folder/app/
  README; V0.01 only in zip filename). No .pdb.
- GUI exercised on Linux via PySide6 venv + minimal platform plugin +
  stub GL libs: all 5 pages render, queue/options/review-replace/progress/
  completed verified; screenshots in build/shots/ (text tofu = missing
  Linux fonts only; Windows Segoe UI expected fine).
- Unit tests 25/25 pass; e2e passes (see above). Not verified: actual
  run on Windows (launcher + bundled runtime + GUI) — Cat's PC test.

## V0.02 build (2026-12-13, Cat: "export next build") — DELIVERED to goal files
Zip: ~/workspace/goals/offline-video-editing-software-for-windows-and-android/files/Episode-to-Montage-V0.02-Windows-Portable.zip
135,491,536 bytes, 378 entries, 361.7 MB unzipped. V0.02 only in zip
filename (+ internal VERSION constant, not displayed). Both exes PE32+ GUI
x86-64. Not uploaded to Drive / Space / memory by build agent (main agent
delivers).

Implemented:
- Built-in meow = assets/meow-selected.wav (Cat's candidate B), md5 verified.
- Completed: Open Output Folder; Redo Failed Exports (only when failures;
  re-runs failed files only, same settings snapshot).
- library/ folder in portable root (+ README.txt).
- Exclude Maker/ secondary folder, own exe + code, shares main
  runtime/FFmpeg. Preview via QtMultimedia (Addons wheel now bundled:
  Qt6Multimedia(+Widgets).dll, ffmpeg media plugin, avcodec etc; windows
  media plugin pruned), ffmpeg-thumbnail fallback if import fails.
  Load/Exclude/Finish, drag markers snap-to-playhead, space/arrows
  (shift=10s), zoom buttons only, scroll up/down = playhead fwd/back,
  Restart manual reset, one range, duplicate export popup + meow.
  Export small (<=854w, CRF28, AAC) WITH audio to library, auto OP/ED by
  half, series inferred ignoring fansub groups/tags/hashes, OP 01/02
  numbering, never overwrite, aliases " + ".
- Main: Extra checks included (OFF default) library fuzzy scan: audio
  fingerprint (12-band FFT spectra, 0.5s frames) + lenient semi-visual
  match (32x18 frames, worst frame dropped); insert-song (same audio,
  different visuals) rejected. Series inferred from montage filename
  ignoring fansub groups; whole library scanned if uninferrable/no match.
  Last-20% ED cutoff unless Include post-credits ticked.
- Include full video checkbox (OFF default): skips OP/ED auto-detect,
  library scan, post-credits cutoff; manual ranges still apply.
- Target (◎) button per exclusion row opens in-app Exclude Maker;
  Exclude fills that row's timecodes; Finish returns.
- ? help icons next to all option checkboxes, tooltip delay 1500ms
  (HelpTooltipStyle). Review reject checkboxes explained by ? header.
- Bug fix: render stderr to temp file (undrained pipe could deadlock).

Tests (Linux):
- tests.test_core: 25/25 OK.
- tests.test_exclude: 19/19 OK (series inference Cat examples/fansub,
  naming/numbering/aliases, duplicate, last-20/post-credits, fuzzy match
  + insert rejection synthetic features AND real ffmpeg scan, export
  naming/audio, extra on/off, include-full-video).
- tests/e2e_test.py: E2E OK (40.000s 1920x1080 30/25fps no audio,
  failure skip, repeats-6, -02 no overwrite, cancel, custom sound).
- tests/gui_test.py (minimal platform, fallback preview): GUI OK
  (tooltip 1500ms, defaults unchecked, Open Output Folder, redo failed
  only + hide after clean run, target fill, duplicate popup, standalone
  export naming, snap/zoom/restart). Screenshots build/shots-v002/
  (tofu text = missing Linux fonts only).

Limitations: not run on actual Windows (Cat PC test is final check,
esp. QtMultimedia preview + Exclude Maker playback); unsigned exes
(SmartScreen); fuzzy matching heuristic, thresholds may need tuning on
real OP/EDs; clip selection still heuristic (no semantic kaiju/80% mix).

## V0.03 build (2026-12-13) — DELIVERED to goal files, no Drive upload
Zip: Episode-to-Montage-V0.03-Windows-Portable.zip, 135,508,869 bytes,
379 entries, 361.8 MB unzipped, both exes PE32+ GUI x86-64, version only
in zip filename. Earlier stopped attempt's partial editor/proxy/per-video
work was kept and completed (missing GUI wiring + main-screen redesign
added; QPixmap-on-worker-thread bug fixed).
Implemented: launch main screen (Auto Montage, Selection Montage,
Exclusion Creation, Output Folder, Settings; output folder must be set
before montage options unlock; Back navigation); Settings sounds +
timestamp preset reorder/rename/delete/edit; save/load/delete presets
global/per-video (presets.json); Exclude Maker drag-drop 1 file
standalone+in-app; smooth proxy preview (<=854w, 1s keyframes, audio,
hwaccel w/ fallback, cached thumbs/waveform, throttled seek) + audio
playback + side volume slider all editors; no black console windows
(CREATE_NO_WINDOW everywhere); per-video timestamps global default,
badge+clear, queue confirmation screen for non-global settings;
Selection Montage own mode 1 video, ignores all excludes, Montage Now
Yes/No; Snap Start/End + [ ] shortcuts, marker clamp start<end.
Library scan rule (detection engine/thresholds UNCHANGED): no custom
timestamps = library OP/ED scan ALWAYS runs, Extra checks checkbox
disabled/shown ticked with explanation; custom timestamps = Extra
checks decides whether scan is added on top of manual ranges.
Tests: unit 54/54 (core+exclude incl. both library-scan cases synthetic
OP/insert), e2e OK (queue/failure/repeats/cancel/custom sound/range
selection/per-video), GUI OK minimal platform (main gating, settings
presets, per-video badge/clear, Extra checks disabled/enabled states,
drag-drop 1 file, volume, snap/clamp, Montage Now Yes/No, Exclusion
Creation back-nav, redo failed; screenshots build/shots-v003/, tofu =
missing Linux fonts). Limitations: not run on Windows (proxy preview/
QtMultimedia audio on Cat PC is final check), unsigned SmartScreen,
detection/clip heuristics unchanged.

## V0.04 completed 2026-12-13
- Preview blank fix: QVideoWidget replaced by QVideoSink frames rendered
  into QLabel; instant poster frame; proxy loading bar below preview
  with ffmpeg -progress; player-error fallback to poster/thumbnails;
  proxy 480w/20fps. Ep13 test: poster 0.59s, proxy progress verified
  to 51% in 189s on shared Linux CPU (stopped; est ~6min there).
- Screen redesign: full-screen options, videos-to-output list with
  applied-settings summaries, click video to edit individually
  (5/10/Custom minutes, checkboxes, timestamps, presets), note at top,
  no global timestamps/bar, shared options unlabeled, reset per video.
- Tests: unit 55/55, e2e OK, GUI OK screenshots build/shots-v004/.
- Zip Episode-to-Montage-V0.04-Windows-Portable.zip 135,514,186 bytes,
  379 entries, PE32+ exes verified. No Drive upload.

## V0.05 completed 2026-12-13
- Playback fix all editors: native QVideoWidget (unstyled black inside
  styled frame; poster until first frame; stale-frame watchdog ->
  poster/thumbnail fallback; optimized label fallback drops stale
  frames), 854w/30fps proxy (cache-busted, 2 threads), hw-decode env,
  Qt6OpenGL+Qt6Network restored to bundle, play-button NoFocus
  (spacebar double-toggle), scrub seek latest-wins + release landing,
  timeline static-layer paint cache, position/label throttling,
  prep cancellation on close/finish.
- UI: individual editing segment is a separate page opened by
  clicking a file in Videos to Output, Back to Videos returns.
- Bench ep13 segment: 30.2fps, frame lag <=0.064s, seeks
  2/6/10/3/9.5s matched frame in 0.02-0.04s, scrub final matched.
- Tests unit 55/55, e2e OK, GUI OK shots-v005.
- Zip Episode-to-Montage-V0.05-Windows-Portable.zip 136,850,342
  bytes, 383 entries, PE32+ exes. No Drive upload.

## V0.06 completed 2026-12-13
- Preview engine replaced: embedded libmpv (official mpv-player-windows
  libmpv build mpv-dev-x86_64-20261108-git-55d3feb45c, MD5 verified;
  tools/libmpv-2.dll 121.6MB, system-DLL imports only) via wid
  embedding into native Qt container, hwdec=auto-safe, vo=gpu,
  original file direct -- NO proxy transcode when libmpv works
  (poster instant, thumbnails/waveform still cached). All editors
  (Exclusion Creation, Exclude Maker standalone/in-app, Selection).
  Scrub: keyframe seeks while dragging, exact on release; play/pause/
  space, arrows, scroll, snap, zoom, volume via mpv properties/events.
  QtMultimedia+proxy retained only as fallback if libmpv missing/
  fails (status says so). Montage engine untouched.
- Tests: unit 58/58 (incl. mock-libmpv wrapper roundtrip), e2e OK,
  GUI OK shots-v006 + mock-libmpv GUI integration (load/play/seek/
  volume/snap/fallback). No real libmpv on Linux box; Windows
  untested -- Cat PC final check (wid embedding, vulkan-1.dll import).
- Zip Episode-to-Montage-V0.06-Windows-Portable.zip 184,215,165
  bytes, 388 entries, testzip clean, PE32+ exes. No Drive upload.

## V0.07 completed 2026-12-13
- Recognition finetune included (library thresholds audio 0.75/visual
  0.30, generic song-segment OP/ED detector, score-tiered clip
  selection; see RECOGNITION-FINETUNE.md).
- ROOT CAUSE minus/target dead: QPushButton.clicked(bool) passed
  checked=False into _remove(entry=entry)/target lambda, overriding
  captured row. Fixed signatures (settings preset minus too).
- ROOT CAUSE Completed buttons dead + minimize/restore broken:
  modal editor dialog (exec) + libmpv native child left alive on
  Montage Now handoff; dialog could sit hidden behind main window,
  leaving it inactive. Fix: editor dialogs non-modal + stays-on-top
  + raise/activate, preview shutdown (mpv close + native window
  destroy) before montage handoff/finish/close, main window
  raise/activate on restore and queue finish. Export worker is
  thread-based, unaffected by minimize/not-on-top.
- Selection Montage: Add Segment (multi-segments, overlap allowed,
  previous green on timeline), Clear selected timestamps, wording
  "only the selected range(s) will be used for montage", Finish
  renamed Back. Core complement-of-union segment logic.
- Preset combo/spinbox dark styling (was white-on-white); timecode
  auto-pad 8->08 + flexible parse.
- Duration verification tolerance 0.35s (299.8 vs 300.0 at 23.976fps
  is a good file; exact 300.000 impossible frame-count-wise).
- Tests: unit 63 OK, e2e OK, GUI OK incl. real button clicks
  (minus/target/completed/add-segment/clear), shots-v007.
- Zip Episode-to-Montage-V0.07-Windows-Portable.zip 184,222,073
  bytes, 388 entries, testzip clean, PE32+ exes. No Drive upload.
  Windows untested: Cat PC final check for window restore/buttons.

## V0.08 completed 2026-12-13
- Back crash fix (Exclusion Creation after excluding; Selection
  Montage Back): shutdown no longer calls mpv_terminate_destroy +
  QWidget.destroy() on native preview windows on GUI thread.
  Native windows hidden only; mpv stopped/terminated on worker
  thread while event loop pumps; finished/close deferred until
  engine gone (5s cap); idempotent; dialog/window close deferred.
- Long-file load (1:52:39 Not Responding): ffprobe async, preview
  engine starts after first paint, prep thread low priority +
  cancellable, timeline thumbnails decode keyframes only
  (-skip_frame nokey) instead of every frame, waveform cancellable.
- Library export async (UI responsive; Back/Exclude disabled
  during export).
- Ctrl+Z undo timeline selection all editors: marker drags (once
  per gesture), Snap, Restart, Add Segment, Clear; last 5 moves;
  cache erased leaving editing screen / loading new file.
- Detection system UNCHANGED per Cat (footage passed OP check;
  ident bumper clip104 noted only, no retrain/threshold change).
- Tests unit 63 OK, e2e OK, GUI OK incl Back-after-exclude,
  Selection Back, undo chain + 5-cap + cache erase, shots-v008.

## V0.09 completed 2026-12-13
- TWO orientations like trimmer V0.07: ONE zip, 2 folders
  (Episode to Montage Horizontal 388 entries + Vertical 389 with
  vertical.json marker; phone-format 500x1083 stacked layout, same
  features; vertical maintained alongside horizontal, check both
  layouts on future changes). Zip 368,483,502 bytes, 777 entries,
  testzip clean, exes PE32+ GUI, settings/presets empty, version
  only in zip filename, no Drive upload.
- Selection Montage: timer screen removed; video loaded (choose or
  drag/drop) instantly opens editor; Montage Now triggers timing
  choice dialog (5/10/Custom, default remembered in-session/shared
  length from Auto options), OK exports, Cancel does not.
  on_montage callback now (source, segments, minutes).
- Editor round icon buttons (play/pause toggle, restart circular
  arrows, snap pins arrow L/R, zoom +/-, labels under, centred);
  undo/redo turning arrows corner above timeline, Ctrl+Z /
  Ctrl+Shift+Z last 5 each, new move clears redo, cache erased on
  leaving. Hover icon tooltip explains after 2s (ICON_TOOLTIP 2000;
  ? help stays 1.5s). No paw texture (cancelled).
- Preview status only "Preview ready" / "Preview loading".
- Detection unchanged. V0.08 Back-crash/long-load fixes kept.
- Tests: unit 63 OK, e2e OK (after clearing full /tmp), horizontal
  GUI OK shots-v009, vertical GUI OK shots-v009-vertical (new
  tests/gui_vertical_test.py). Windows untested: Cat PC final check
  (vertical window, editor buttons, timing dialog, Back flows).

## V0.10 completed 2026-12-13
- ONE zip, 2 folders Horizontal (388 entries) + Vertical (389,
  vertical.json): Episode-to-Montage-V0.10-Windows-Portable.zip
  368,484,569 bytes, 777 entries, testzip clean, exes PE32+ GUI
  x86-64, settings/presets empty, version only in zip filename,
  no Drive upload.
- Sound slider vertical on RIGHT side of preview both
  orientations (was horizontal under preview in vertical).
- Soft nicer all buttons/icons like trimmer V0.08: gradient
  purple/orange, radial round buttons, soft borders/radii,
  drop shadow via theme.soften_button on all buttons, soft
  glyphs with shadow pass (transport_icon ported from trimmer).
- Selected range label timestamps only (e.g. 00:00:05–00:00:25,
  comma list for segments); playhead time right above undo/redo;
  range/status left above timeline; timeline bottom-most below
  transport buttons; nothing overlaps preview (geometry-asserted
  both GUI tests).
- Selection: main-screen Selection Montage goes straight to file
  chooser, editor opens instantly once video loaded; intermediate
  Choose/Open page button removed (no selection_open_btn).
- Selection Montage button removed from Montage Length screen
  both formats (range_btn/_open_range_selection deleted).
- Icon hover explain 2s kept; detection unchanged; V0.09 flow
  (timing on Montage Now OK/Cancel) kept.
- Tests: unit 63 OK, e2e OK, horizontal GUI OK shots-v010,
  vertical GUI OK shots-v010-vertical (geometry: volume right,
  transport below preview, timeline below buttons, time above
  undo, timestamps-only, no Selection button on options).
  Windows untested: Cat PC final check.

## V0.11 completed 2026-12-13
- ONE zip, 2 folders Horizontal (388 entries) + Vertical (389,
  vertical.json): Episode-to-Montage-V0.11-Windows-Portable.zip
  368,484,667 bytes, 777 entries, testzip clean, exes PE32+ GUI
  x86-64, settings/presets empty, version only in zip filename,
  chat only / no Drive upload.
- Selection Montage opens drag-and-drop screen first (dashed
  drop zone + Choose Video button + Back); once video
  loaded/dropped/chosen editor opens instantly, no intermediate
  Open Editor step. Reverses V0.10 straight-to-chooser per Cat.
- All else V0.10 kept; detection unchanged.
- Tests: unit 63/63, e2e OK, horizontal GUI OK shots-v011
  (incl. real Selection click to drop screen, Back, simulated
  drop instantly opens editor), vertical GUI OK
  shots-v011-vertical. Windows untested: Cat PC final check.

## V0.12 completed 2026-12-13
- ONE zip, 2 folders Horizontal (388) + Vertical (389):
  Episode-to-Montage-V0.12-Windows-Portable.zip 368,486,935 bytes,
  777 entries, testzip clean, sha256
  96c12c5afbcc320b4525751330ffc1d4f2e8d06481a6ff23432ead9307726802,
  exes PE32+ GUI x86-64, settings/presets empty, chat only.
- In-app Exclude Maker: Exclude fills current row, creates new
  00:00:00 row below which takes next Exclude; exactly one
  trailing 00:00:00, previous filled rows never overwritten.
- Reset This Video fixed: was disabled/greyed after direct
  Individual Options changes (unsaved timestamps not counted);
  now always clickable with a video selected, clears timestamps
  live to single 00:00:00 row, options back to shared, no
  Back/re-enter needed.
- Tests: unit 63/63, e2e OK, horizontal GUI OK shots-v012
  (incl. real dialog 3x Exclude asserting 3 filled + 1 trailing
  row, Reset click live on page, idempotent), vertical GUI OK
  shots-v012-vertical. Windows untested: Cat PC final check.

## V0.14Lite completed 2026-12-13
- Orange-Cat-Remix-V0.14Lite-Windows-Portable.zip 552,731,519 bytes, 1166 entries: Dev/Orange Cat Remix Horizontal (388) + Dev/Orange Cat Remix Vertical (389, vertical.json) + Stable/Orange Cat Remix (389, stable.json, orientation unlabelled). testzip clean, exes PE32+ GUI x86-64.
- Android Remix-V0.14Lite.apk 332,670 bytes, package com.cat.episodetomontage, versionCode 14, versionName 0.14Lite, label Orange Cat Remix, same cert as V0.13, zero permissions. Drive app folder.
- Fixes: Android Selection length dialog, custom 0.5/1.5, Completed double-click/tap opens player.
- Tests: unit 63/63, e2e OK, GUI horizontal OK, vertical OK.

## V0.15Lite completed 2026-12-14
- Icon only change: same orange-cat software icon as Orange Cat Nip embedded in all Windows exes (Dev Horizontal/Vertical, Stable, Exclude Maker) + window icon; Android launcher icon already identical to Nip.
- Orange-Cat-Remix-V0.15Lite-Windows-Portable.zip 552,976,218 bytes, 1172 entries, testzip clean, chat download only (no Drive zip).
- Android Remix-V0.15Lite.apk versionCode 15, versionName 0.15Lite, same package/signing (update install), Drive app folder.
- Tests: unit 63/63, GUI horizontal OK.
