# Episode to Montage — Windows portable v1 spec

Confirmed by Cat 2026-12-13. Android deferred; bring requirements up again at conversion.

## User flow
- Portable Windows exe in a folder with its code files visible. Fully offline at runtime.
- Start screen: open-file button + drag-and-drop area; output-folder button (remember last output folder); completion-sound option to upload own audio (wav/mp3, or mp4 with audio extracted by app); built-in meow by default.
- Loading multiple videos adds them to a queue. Each queued video becomes its own separate montage, processed sequentially.
- 5 Mins / 10 Mins choice applies to whole queue. 10 minutes is a single file (120 clips), not parts.
- In the 5/10-min portion: Review checkbox (off = fully automated; on = review chosen clips before rendering each file) and exclusion timecode ranges in their own small scrollable corner. Each row has two HH:MM:SS textboxes prefilled 00:00:00; + button adds another row below. If all rows are 00:00:00–00:00:00, auto-detection of OP/ED/ads is used. As soon as any non-zero range is entered, auto-detection turns OFF entirely: only the user-entered ranges are excluded (correction from Cat, 2026-12-13).
- Progress bar, current file, Cancel. A failed file is skipped, queue continues, failures reported at end.
- Completion: play meow/custom sound once when whole queue finishes, show "Completed" with Continue (return to start screen, clear queue) or Quit.

## Montage rules (Episodic Review Montage doc, 13 Dec 2026 + general montage instructions)
- Single source per montage. Exact 5.000s clips, scrambled/non-sequential, hard cuts, no transitions/titles/watermark, no audio stream.
- 5 min = 60 clips / 300.000s; 10 min = 120 clips / 600.000s.
- Skip opening, ending, title logo, post-credits, previews, advertisements (auto-detect best effort when no user ranges entered; user exclusion ranges only — auto-detect off — when any non-zero range is entered).
- Clip selection best-effort offline heuristics favouring action-filled clips: motion/scene/audio-energy scoring, still-frame rejection (frame-pair mean absolute difference test from guidelines), spread across source, avoid adjacent/overlapping windows where possible. Priority intent: transformations, finishers, kaiju/monster/hero/armored fights ~80%, intense human scenes otherwise — note honestly in README that semantic detection is heuristic in v1.
- If not enough distinct qualifying clips: offset variants (>=2.5s shift) then exact repeats spaced as far apart as possible. Notify repeats ONLY in filename, e.g. `Name_montage_5min_repeats-12.mp4`. No popup for repeats.
- Output: 1920x1080 always, source fps kept (never halved), H.264 CRF 17 preset veryfast yuv420p, lanczos scale, 4:3 pillarbox (never stretch/crop), encode once from source (chunked render + stream-copy concat acceptable), verify with ffprobe (exact duration, 1920x1080, fps, single video stream, no audio) before reporting success.
- Naming: `<source name>_montage_5min.mp4` / `_10min`, repeat suffix when applicable, never overwrite (`-02`, `-03`...).
- Never delete source files. Clean own temp files. Remember last output folder and custom sound choice in settings file in app folder.

## Packaging
- Portable folder (zipped for delivery): `Episode to Montage.exe` launcher, visible source code files, bundled Python runtime + GUI library, bundled ffmpeg/ffprobe Windows binaries, built-in meow sound, README. No installer, no internet needed at runtime. Unsigned exe SmartScreen warning noted in README.
- Deliver zip under the goal files folder; also upload to Cat's Drive folder "Naomi - 2nd PC Coder Test" if size permits.

## Testing
- Core logic unit tests + end-to-end render on synthetic videos on Linux (same core code, Linux ffmpeg): exact duration/resolution/fps/no-audio, exclusion ranges respected, repeat filename suffix, no-overwrite naming, queue of 2 files, cancel/failure handling where feasible.
- GUI code at minimum import/compile-checked; Windows exe cannot be run on Linux build machine, so state that Cat's PC test is the final check.

## Theme (Cat, 2026-12-13)
Orange and dark navy purple theme, white words throughout the app.

## Theme (Cat, 2026-12-13)
- Dark navy purple backgrounds, white words/text, vivid orange as the standout accent colour (primary buttons, highlights, selection, progress bar). Ensure contrast/readability across queue, review, timecode panel, progress and Completed screens.
UI reference image supplied by Cat: `ui-reference.png` in project folder (style reference only — vivid orange circular/rounded accents, purple panels, dark base, white words; do not copy logos/branding/artwork).
Buttons: cat-head shape or cat pawprint design inside rounded rectangles where possible, white readable labels.
First build version name: V0.01, in the zip filename only.
Correction: V0.01 named ONLY in the zip filename, not displayed in app/README/folder.
Versioning: Cat approved V0.01 as "not bad" (2026-12-13). Next edit/build is V0.02 in zip filename, incrementing thereafter (V0.03, ...). Version only in zip filename.
V0.02 edits are being collected; do NOT start building until Cat says to build. First edit: replace built-in meow with a clean meow extracted from https://www.youtube.com/watch?v=7-n6wkDcXlU (mofusand Episode 2, 53s), no extra noise/music. Candidates extracted to assets/meow-candidates/ for Cat to pick.
Cat selected meow candidate B (from 15.3s) on 2026-12-13; saved as assets/meow-selected.wav to become built-in meow in V0.02 when Cat says to build.

## V0.02 changes collected (do not build until Cat says to build)
1. Built-in meow replaced with selected candidate B (assets/meow-selected.wav).
2. Add an "Open Output Folder" option after export is done (Completed screen).
3. Add a "library" folder inside the portable app folder — Cat will explain its purpose later; do not design its contents yet.
4. Add a secondary folder inside the main portable folder containing another app called "Exclude Maker" — Cat will explain later; do not design it yet.

## Exclude Maker + library (Cat explained 2026-12-13; still do not build until Cat says to build)
- Exclude Maker is a secondary app in its own folder inside the main portable folder. Opens like video-editing software: video preview, timeline, OK button.
- Top buttons: Load and Exclude. Load opens a video file (mp4, mkv, all common formats).
- Front and back markers on the timeline can be scrolled/dragged; highlighted area between them is the selection. Markers snap to the playhead when dragged close.
- Preview play/pause via button or spacebar. Left/right arrow keys move the playhead along the timeline.
- Zoom timeline in/out. Restart button resets markers to start and end.
- Exclude button exports the highlighted area as a small but recognizable file WITH audio, into the library folder.
- Main software uses the library folder to scan episodes for OPs and EDs to exclude (match library clips against the episode).
- If an exclude is detected within the last 20% of the episode, treat it as an exclude and include nothing beyond it. Option checkbox to include post-credits.
- In the main app's exclude-timestamp (timecode) option, add a target button. Target opens an in-app version of Exclude Maker; clicking Exclude there creates/fills the timestamps in the timecode row.

### Exclude Maker / library answers (Cat, 2026-12-13)
1. Library matching is fuzzy, not 100%: OP/ED visuals may change slightly per episode; app should still find OP/ED start and end. Library files are named by series (e.g. Kamen Rider MY-TH, Kamen Rider Decade, Omegahorn), inferred from the filenames loaded for montaging.
2. Library scanning is controlled by a checkbox labelled "Extra checks included".
3. Exclude export auto-names OP if the highlighted area is in the first half of the episode, ED if in the second half. No overwriting: numbering starts OP 01 / ED 01; a second OP for a similar show becomes OP 02, etc. (series name + OP/ED + number).
4. The OK button is renamed "Finish": standalone Exclude Maker closes; in-app version returns to the main screen. In-app Exclude creates/fills timestamps.
5. One range at a time; marker reset is manual only (Restart button). Exporting twice without moving markers: popup notifying it has already been done, with a meow; click OK to close the popup.
6. Post-credits checkbox with 5/10-min options, unticked by default; when ticked ED is still excluded but post-credit scenes are included.
7. Timeline zoom by buttons only. Mouse scroll moves the playhead: scroll up = forward, scroll down = back/rewind. Left/right arrows also move playhead.
8. Exclude Maker shares the main folder's bundled runtime/FFmpeg, with its own exe and code files in its subfolder.
- "Extra checks included" checkbox is OFF by default. Add a "?" next to it that explains the option when hovered for more than 1.5 seconds. Add "?" help icons with the same 1.5s hover explanation to ALL checkboxes (Review, Extra checks included, Include post-credits, and any others).
- If series cannot be inferred from filename, scan the whole library. If a series appears under multiple names, add the alias(es) to the library filename separated by " + " (Windows-safe substitute for "/"), e.g. "Kamen Rider MY-TH + MYTH OP 01.mp4", so inference can match any of the names.
- Series inference filename examples from Cat (screenshot saved as filename-examples.png): "[Anony] Agito - Psychic War [1080p] [WEB-DL] [AMZN] [46CFB727].mkv", "[ChouEiyuuSubs] Kakusei Hunter Omegahorn - 15.mkv", "[EarthlySubs] AGITO - Psychic War [412DC10F].mkv", "[EternalCheeser] Kamen Rider My-Th - 10 [2930FDFB].mkv", "[My-TheriousG] Kamen Rider My-Th - 09.mkv". Inference must strip [release group] prefixes, episode numbers, quality/source tags and [hash] brackets, and normalise case/punctuation (Agito = AGITO, My-Th = MY-TH) so the same series matches across release groups.
- Ignore fansub/release group names when inferring series (e.g. [Anony], [ChouEiyuuSubs], [EarthlySubs], [EternalCheeser], [My-TheriousG] are not part of the series name).
- Library scan must double-check with a semi (fuzzy) visual match, not audio alone: if the OP/ED song plays as an insert song during a scene, audio may match but visuals differ — do not exclude unless visuals also semi-match the library clip.
- Semi-visual matching threshold must be lenient, not too strict: slight OP/ED visual changes between episodes should still pass, while a different scene (insert song) should fail.
- Add "Include full video" checkbox, unchecked by default, with ? help. Exact meaning to confirm with Cat.
- "Include full video" confirmed: skips all OP/ED checks (auto-detection + library Extra checks + post-credits cutoff) so clips can come from the full video including OP/ED. Manual exclusion timestamp rows still apply.
- Both apps: end report / Completed screen includes a "Redo failed exports" option when any exports failed, re-running only failed files with same settings. (Added to V0.02 build in progress.)
- Completed screen: if any exports failed, "Redo Failed Exports" option re-runs only the failed files with the same settings (Cat, 2026-12-13; applies to Episode to Montage now and Video Trimmer later).
- Next edit: drag and drop video file into standalone Exclude Maker (in addition to Load button). Also apply to in-app Exclude Maker if sensible.
- Next edit: Exclude Maker video preview is very laggy (Cat tested V0.02). Make preview efficient and smooth like an actual video editor: hardware-accelerated decode where possible, low-res/proxy preview or cached frames, fast scrubbing/seeking without re-decoding whole file, timeline thumbnails/waveform cached, playhead/marker dragging decoupled from decode. Applies standalone + in-app.
- Next edit: black command/console window pops up when scrubbing in Exclude Maker and when exporting montage (Cat tested). Suppress all console windows for every subprocess (ffmpeg/ffprobe) on Windows (CREATE_NO_WINDOW / hidden startup info) in main app, Exclude Maker standalone + in-app, and Video Trimmer.
- Next edit: per-video exclusion timestamps in main montage app — option to click/select a queued video and apply different exclusion timestamps to that video, instead of one set for whole queue. Target Exclude Maker fills timestamps for selected video.
- Per-video timestamps: by default all videos use the global timestamps; per-video set overrides global for that video only.
- Next edit: extra mode "Range selection" in main montage app. Opens like Exclude Maker; user sets start and end markers; montage clips only from everything in between that range.
- Next edit: in all editors (Exclude Maker standalone + in-app, Range selection), add "Snap Start" and "Snap End" buttons that move the start or end marker to the current playhead position.
- Marker constraint in all editors: start marker cannot go behind/after end marker, end marker cannot go in front of/before start marker (clamp dragging and Snap Start/End so start < end always).
- Next edit: audio playback in all editors in all situations (Exclude Maker standalone + in-app, Range selection) — preview plays with sound, synced to playhead/scrubbing.
- Range selection mode allows only 1 video at a time.
- Range selection answers (Cat): ignores ALL excludes; it is a mode of its own — export button is "Montage Now" (not Exclude), with a Yes/No confirmation popup before export. Only 1 video at a time.
- Editors: audio volume slider at the side. Brief proxy/cache preparation on load is OK for smooth preview. Exclude Maker drag-and-drop loads only 1 file at a time. Snap Start/End keyboard shortcuts [ and ].
- Per-video timestamps: badge on queued videos with own settings + clear back to global; before export, if any queued videos have varied non-global settings, show a confirmation screen listing all videos in queue and their settings.
- PNGTuber study is separate from software builds.
- V0.03 add: Save preset timestamps — save/load/delete named exclusion-timestamp presets, apply to global or per-video timestamps, stored in portable folder.
- Next build launch redesign: app launches into a main screen with options: Auto montage, Selection Montage, Exclusion Creation, Output folder, Settings.
- Settings: user can change sounds; manage timestamp presets — reorder, rename, delete, edit.
- Output folder must be set before montage options (Auto montage, Selection Montage) can be accessed; disable/prompt until set.
- Library scan rule (Cat confirmed): no custom timestamps = library OP/ED scan ALWAYS runs. Extra checks included is only an option when custom timestamps exist.
- BUG V0.03 (Cat screenshot): Exclusion Creation preview blank/no preview shown while preparing proxy. Fix preview display on Windows and add a loading/progress bar below for proxy preparation.
- UI BUG V0.03: Montage Length page does not show which timestamps apply to which queued video. Fix: list queued videos on timestamp page, each showing applied source (Global / Own timestamps with ranges summary), click to select/edit that video, clear indication of currently editing target.
- Screen redesign: NO more global timestamps. Each queued video has its own timestamps only (none by default = auto/library scan). Presets apply to selected video.
- Montage screen shows list of videos to output.
- Click a video in output list to edit its timestamps.
- Output time options: 5 mins, 10 mins, and Custom.
- Montage screen uses full screen layout like screenshot, plus list of videos, no global option.
- Click item in video list, edit that video's options individually there (timestamps, output time 5/10/Custom, per-video options).
- Notice when clicking into a video item: any individual changes will overwrite global options for that 1 video only.
- Individual-overwrite notice is just a note at the top of the screen, not a popup.
- Global options still exist but do not label them "global" on screen.
- Individual video editing can access timestamp presets.
- Remove orange Global timestamps bar.
- V0.04 BUG: preview shows but play button does not work properly, very slow and laggy, blurry proxy. Fix playback performance + quality in all editors.
- V0.05: native preview playback fix (see BUILD-STATE), individual editing as separate page on file click with back to list.
- After preview fix: use Cat samples/episodes in ~/workspace/montage-check/downloads/ (4 montages, OP, 6 episodes) to finetune image recognition / OP-ED detection and clip selection.
- V0.06: preview playback via embedded libmpv (hwdec, original file, no proxy); Qt/proxy fallback only. Montage engine unchanged.
- Selection Montage fix: selected area is area TO BE montaged, not excluded (verify output uses selected ranges only).
- Selection Montage "Add segment": after first segment, add another timestamp set; segments may overlap if user wants; while selecting 2nd/3rd, previous selected areas marked green on timeline for reference.
- Selection Montage wording: do not mention exclusion filter; just say only selected range(s) will be used for montage.
- Selection Montage: Clear option to clear previously selected timestamps/segments.
- BUG: after clicking Montage and minimizing, window cannot be reopened/restored until complete. Fix window restore/progress responsiveness during export.
- BUG V0.06 Selection Montage: Completed screen all 4 buttons (Open Output Folder, Redo Failed Exports, Continue, Quit) do not work.
- BUG: output verification failed duration 299.800s expected 300.000s (selection montage ep13 mkv) — fix exact duration / tolerance.
- Selection Montage: Finish button renamed Back.
- BUG window: once minimized even when not rendering, window cannot reopen properly; Cat must minimize other windows to see it (restore/z-order/activation broken, likely libmpv wid embedding).
- BUG: clicking ◎ target in Individual Options does not open editor to select range.
- BUG: minus (-) remove range button does not work in Individual Options.
- BUG UI: preset dropdown text white on white, cannot see.
- Timecode input: single digit auto-pads (8 -> 08).
- V0.07: all above Selection/button/window/preset/timecode fixes + recognition finetune built.
- BUG V0.07: Exclusion Creation Back clicked, app crashed (no video loaded).
- Clarified: crash on Back after excluding a file in Exclusion Creation.
- Ctrl+Z undo for timeline selection (montage editors).
- Ctrl+Z undo limited to last 5 moves.
- Ctrl+Z cache erased when leaving editing screen.
- BUG V0.07 Selection Montage: Not Responding on Loading preview for long file Zeztz into the dream day 1.mp4 01:52:39.
- BUG V0.07 Selection Montage crashes when Back clicked.
- Preview status text: only "Preview ready" or "Preview loading", nothing else (no libmpv/hardware decoding mention).
- Undo button (turning arrow icon) in editors, same as Ctrl+Z.
- Redo button (reverse turning arrow) next to undo.
- Redo shortcut Ctrl+Shift+Z.
- Undo/redo buttons orange circle white icon style reference saved.
- Play button icon orange circle white triangle.
- Restart icon circular arrows orange style.
- Snap Start pin arrow-left centre, Snap End pin arrow-right centre.
- Zoom plus/minus icons.
- Transport layout media-player style round buttons.
- Play toggles to pause when playing.
- Paw texture behind round buttons low opacity.
- Paw texture cancelled.
- Selection Montage: remove timer/output-length option screen, open selection editor directly.
- Selection Montage: when video loaded, instantly open editor.
- Selection Montage: clicking Montage Now triggers choice of timing (output length) then confirmation/export.
- Editor layout uses round icon buttons same as trimmer (play/pause, restart, snap pins, zoom, undo/redo corner).
- Icon buttons hover tooltip explains function.
- Icon tooltip after 2 second hover.
- Selected range label just timestamps no explanation.
- Icons softer nicer.
- All buttons soft style.
- V0.09: horizontal + vertical in one zip (2 folders), Selection editor-first + timing on Montage Now, round icon buttons + undo/redo corner + 2s hover, Preview ready/loading only. Built.
- Audio slider side of preview.
- Never overlap preview.
- Sound slider right side of preview.
- Remove Selection Montage button from Montage Length screen both formats.
- V0.10: sound slider right side of preview both orientations; soft nicer all buttons/icons (gradients, soft borders/shadows, soft glyphs); selected range timestamps only, playhead time right above undo; buttons below preview, timeline bottom, never overlap preview; Selection video loaded instantly opens editor with no intermediate Choose/Open page (main Selection goes straight to file chooser); Selection Montage button removed from Montage Length screen both formats; icon hover explain 2s kept; detection unchanged.
- Range timestamps single line.
- Selection Montage opens drag-and-drop screen first; once video loaded/dropped editor opens instantly.
- V0.11: Selection drag-and-drop screen first built.
- BUG Exclude Maker in-app: Exclude fills timecode then auto-creates new 00:00:00 row; clicking Exclude again updates 2nd and makes 3rd 00:00:00 row (rows keep spawning).
- V0.12: Exclude Maker in-app Exclude fills current row, creates new 00:00:00 row below; next Exclude fills that row, creates another below; exactly one trailing 00:00:00, previous filled rows never overwritten. Reset This Video fixed: always clickable with a video selected, clears timestamps to single 00:00:00 row and resets individual options to shared.
- V0.13: Windows only rebuild keeping all V0.12 features (Exclude fills current row/new 00:00:00 below, Reset always available clears live, Selection drag-drop then editor instantly, Montage Now timing, soft buttons, sound right, timestamps only, detection unchanged); one zip Horizontal+Vertical, version only in zip filename.
- Current detection model labelled "Lite" (2026-12-13).
- Builds may be requested Pro and Lite, e.g. V0.14LiteStable and V0.14ProStable (Pro = trained better action recognition).
- Naming: Stable suffix only when Cat says stable/tested; otherwise V0.14Lite / V0.14Pro without Stable.
- Bug 2026-12-13: Android Selection Montage length dialog no time options. Custom length minimum 1 min in all formats (allow shorter? Cat noting limit).
- Custom length allow decimals 0.5, 1.5 min etc all formats.
- Dev version orientation labelled (Horizontal/Vertical); Stable horizontal only no orientation label. Drive app folders Dev Builds / Stable Builds.
- Bug: montage Completed double-click output to open file does not work (Windows). Add like trimmer.
- App name: Orange Cat Remix.
- V0.14Lite built 2026-12-13: renamed Orange Cat Remix (files/folders/app label); Windows zip Dev Horizontal+Vertical labelled + Stable horizontal unlabelled; Android Selection Montage length dialog fixed (setMessage+setItems hid items; custom view 5/10/Custom + OK/Cancel); custom decimals 0.5/1.5 all formats (Android double minutes); Completed double-click (Windows) / tap (Android) output opens player. Lite detection unchanged.
- Remix software icon same as Orange Cat Nip for now.
