# FEEDBACK

- 2026-12-16 Cat: create Orange Cat Shorts Maker, Creative Suite spot, do not update repo unless prompted.
- Local spot only so far (`suite-staging/orange-cat-shorts-maker/README.md`), repo untouched.

## Spec collected 2026-12-16 18:59-19:12 +08 (in progress, do not build yet)

Cat paused mid-spec at: queue Next, "Then the process goes according like this." Awaiting her continuation. No build instruction yet.

### Front screen / file explorer (Android first, PC conversion later)
- Front screen has **Select Files**; clicking it opens the next screen: a file explorer (Android/PC build, focus Android now, convert PC later).
- Explorer looks like Cat's screenshots: Google Files-style grid (breadcrumb path on top, thumbnail grid with name + size/date) and Samsung My Files-style layout (left sidebar, breadcrumb `Internal storage > Documents`, folder/video grid, sort control top right).
  - Refs: `workspace/user/media_library/image/Screenshot_20261216_190006_Files.jpg`, `Screenshot_20261216_190057_My_Files.jpg`, `Screenshot_20261216_190615_My_Files.jpg`, `Screenshot_20261216_190629_My_Files.jpg`
- File path (breadcrumb) above.
- Left side: **Recent** (Android only), and mostly what the My Files screenshot shows (Downloads, Documents, Images, Audio files, Videos, Installation files, Internal storage, etc. — exact set to confirm if it matters, since only video files are shown).
- **Favourite paths**: below Recent, above Downloads.
  - Click the **⋮ (3 dots) on the right** to add a path to favourites.
  - Clicking Favourites displays bookmarked paths on the right as thumbnails in grid format.
  - Click a favourite and it goes to that location.
- Files and favourites in the viewer can **sort by date edited/created, name, or size**.
- **Only shows video files** — mp4, mkv, everything (all video formats).
- **Mass select** videos (tick each selected, selected-count like screenshot "5 selected").
- **Double-click/tap a video** opens a **preview screen**: play, scrub, etc. No editing. Click **OK** to close.
- Allow **detail list format** too (list view: thumbnail, name, date/time, size on right — per screenshot), as well as grid.

### Queue
- Two buttons above (in explorer): **Add to Queue** and **Next**.
  - Add to Queue adds the selected videos to the queue.
  - Next moves to the queue screen.
- Queue screen refers to the **trimmer** (Orange Cat Nip Auto Trim): after inserting videos it becomes a queue list — show that.
- Each video is **a bit larger in the queue list**, with a **thumbnail preview at the start of the video** in the queue.
- **Drag to shift positions**; must be able to **drag over multiple videos each time** (long-distance reorder in one drag).
- **Long-click (or right-click)** to remove from queue.
- **Double-click** in queue opens the same preview window as before.
- Once done, click **Next** — then the process goes on from there (Cat to continue spec).

### Process per video (Cat 2026-12-16 19:17-19:21 +08, build instructed)
- Video 1: trimming mode, 1:1 copy of trimmer manual (front/back markers, waveform, hotkeys). Next.
- Show trimmed range, pick a single frame. Next. Skip option on screenshot selection: warning; if skipped, instantly queue what is done, go next video or final review.
- Open screenshot in Thumbnail Maker editor; right layers area bottom add template window. Save template = texts/arrows/images/galleries etc; screenshot registered as (Base Layer), replaced each video. Dropdown pick template to apply. Cogwheel template management: delete, reorder, sort. Save template always save-as, never overwrites, name input.
- Done: click Queue, process goes to Video 2, repeat all steps.
- Back button any point before Queue goes previous step.
- Ctrl+Z undo only per screen, resets next step, keep 10 steps.
- Last video done: full list, double-click preview trimmed portion, last button Render.
- Render: trim like trimmer, first frame of video is thumbnail shot. Render finish follow trimmer (completed/report).
- Build 0.01 instructed 19:21:52. No repo update unless Cat prompts, no Drive.

## 0.01 built 2026-12-16
- APK `Orange-Cat-Shorts-Maker-0.01.apk`, package `com.orangecat.shortsmaker`, vc1/0.01, cert SHA-256 `2ec705bb…` same as other Orange Cat apps. No repo/Drive touched.
- Explorer: MediaStore videos only (all formats), My Files sidebar Recent/Favourites/Downloads/Documents/Images/Audio files/Videos/Internal storage, breadcrumb, ⋮ add/remove favourite path, favourites bookmark grid, sort date/name/size + direction, grid/detail list, mass-select ticks + count, double-tap preview play/scrub OK, Add to Queue/Next above. Paged 240 + Show more.
- Queue: larger rows, start thumbnail, ≡ drag reorder over multiple, long-press remove (right-click removes instantly), double-tap preview, Back/Next.
- Trim: Nip Manual Trim layout/transport (Play/Restart/Snap Start/Snap End/Zoom), waveform decode first audio track progressive with stall guards, markers drag/pinch/pan, hotkeys Space/arrows/Shift+arrows/[/]/Ctrl+Z/Y.
- Frame pick within trimmed range, still preview, Skip warning -> queue as-is next/review.
- Thumbnail: full Thumbnail Maker editor reused, screenshot = (Base Layer) bottom (delete-guarded, replaced per video), template panel bottom of right layers area: Apply dropdown, Save Template save-as name never overwrite (suffix), ⚙ manage delete/↑↓ reorder/sort A-Z/newest. Queue button advances; Back returns frame pick keeping layers.
- Undo Ctrl+Z/Ctrl+Shift+Z/Ctrl+Y 10 steps per screen, resets each screen (explorer selection, queue order/removal, trim markers, frame position, editor layers coalesced).
- Final review list + thumbnail, double-tap trimmed preview, Render.
- Render: thumbnail = transcode (GL decoder->encoder) with thumbnail composite as very first frame (1 frame at source fps), then trimmed video, source audio muxed offset one frame; skipped = Nip stream-copy trim. Output DCIM/Orange Cat Shorts Maker, same filename never overwrite (01,02), progress/cancel, Completed report + tap-to-play outputs + Redo Failed + Continue/Quit.
- Not device-verified: explorer permission/MediaStore paths on Cat tablet, drag feel, waveform, template flow, transcode first-frame/audio sync/rotation direction, render codecs (mkv/HEVC etc may fail honestly).

## 0.01 device-test feedback queued 2026-12-16 19:53-20:00 +08 (collecting, do not build until Cat says build)
1. File explorer: a lot of flickering.
2. Queue: crashes when sorting order / reordering (screenshot Queue (3), then home screen; `Screenshot_20261216_195411.jpg`, `Screenshot_20261216_195420_One_UI_Home.jpg`).
3. Frame pick ("Pick a frame"): add play controls here (`Screenshot_20261216_195558.jpg`).
4. Frame pick: whichever frame it stops on is auto-picked; only need 1 preview, not the separate left preview + right "Selected frame" (`Screenshot_20261216_195633.jpg`).
5. Frame pick: cannot change the selected frame in this view (selected frame stuck, does not follow the stopped/scrubbed frame).
6. Template management: add a Rename option for templates (currently only reorder up/down, Delete, Sort A-Z/newest; `Screenshot_20261216_195909.jpg`).
7. Frame selection should only be from the trimmed range (`Screenshot_20261216_200007.jpg`, Video 3 of 3).

## 0.02 built 2026-12-16 (Cat "Rebuild" 20:07 +08)
- APK `Orange-Cat-Shorts-Maker-0.02.apk` 173K, vc2/0.02, package `com.orangecat.shortsmaker`, cert SHA-256 `2ec705bb…` identical 0.01, updates in place. No repo/Drive.
- Cat confirmed 0.01: Render works, final review + thumbnail part all good — untouched.
- Explorer flicker: root cause full grid rebuild (240 cells, thumbnails blanked, scroll reset) on every tick/sort/view + duplicate thumbnail loads. Fix: selection ticks/borders/count update in place, sort/view refresh content only (labels in place), scroll preserved, thumbnail loads deduped in-flight + one 320px cache bucket shared grid/list/queue, loading no longer blanks existing content.
- Queue sort/reorder crash: root cause disallow-intercept requested on row only, ScrollView stole vertical drag -> ACTION_CANCEL -> whole screen rebuilt mid-touch. Fix: disallow on all ancestors + ScrollView, CANCEL only resets translation, no rebuild if no move, rebuild posted after touch ends, index guards. Remove rebuilds also posted.
- Frame pick: single preview only (separate Selected frame still removed — its retriever backlog made selection look stuck), stop frame auto-picked (pause/scrub-stop/Next/Back/Skip capture current position), play controls ⏮ Start / −5s / Play-Pause / +5s / End ⏭ + tap preview toggles, scrub/play/step all clamped to trimmed range only, playback pauses at trim end, frameMs clamped when trim changes.
- Template management: Rename button per template, prefilled dialog, duplicate name suffixed never overwrites another.
- Not device-verified: flicker gone on tablet, queue drag over multiple rows no crash, frame stop-pick accuracy, rename flow.

## 0.03Stable built 2026-12-16 (Cat confirmed 0.02 works perfect, rename to Orange Cat Shorts)
- APK `Orange-Cat-Shorts-0.03Stable.apk` 176,707 bytes, vc3/0.03Stable, package `com.orangecat.shortsmaker` unchanged, cert SHA-256 `2ec705bb4f594ff837bae214aa74b1231e7c72d6fcc6505809286d0b8b11a8ff` identical to 0.02 — updates in place. No repo/Drive.
- Renamed display only: manifest label + home title "Orange Cat Shorts", home version text "0.03Stable". No functional changes from 0.02.
- DCIM output folder KEPT as `DCIM/Orange Cat Shorts Maker` (decision: do not orphan existing renders / break unique-name check); Completed screen "Saved to:" string kept matching the real folder.
- Verified: aapt2 badging package/versionCode 3/versionName 0.03Stable/label Orange Cat Shorts; apksigner cert matches 0.02.
- SHA-256 APK: `5ca04380d78a2b45beee0f6b59193bb2608a2664f3f101352004c4fe25f7faeb`.

## 0.03Stable + Windows + Drive/repo 2026-12-16 (Cat trigger)
- Cat: 0.02 works perfect, rename Orange Cat Shorts, stable, exe version to Drive, repo update APK+exe, note in shorts-editor succeeding product.
- Android 0.03Stable vc3 same package/cert. Windows portable zip 122MB (PySide6, unsigned exe, not run on Windows yet; core+GUI smoke pass headless).
- Drive Output: Windows zip anyone-with-link https://drive.google.com/file/d/1DtCg29IZwfFTqHW7YHRZnuEoojW2h4EZ/view?usp=drivesdk (127,454,777 bytes verified). APK also uploaded Output (176,707 bytes) but anyone-sharing approval timed out — not retried, needs Cat approval.
- Repo Creative Suite commit ae0a2adc51315bb18c88dc1ed8d5525ce9aa8f76: orange-cat-shorts-maker/ android+windows source, release-assets APK.b64 + launcher exe.b64 (full 122MB zip exceeds 16MiB snapshot limit, Drive link+sha in README, build_portable.py reproduces), shorts-editor/README succeeding-product note.

## 0.04Stable (2026-12-18, icon only)
- Cat: "Stable apps stable next icon only." Icon-only stable bump from
  0.03Stable, Android + Windows. No ghost drag or other code changes
  (queue/layer drag behaviour exactly as 0.03Stable; template list is
  up/down buttons, unchanged).
- Android: new launcher icon from
  `orange-cat-icons/extracted_reduced/Orange Cat Shorts.png` (192px
  xxxhdpi, build.sh resizes it, aapt2 --no-crunch, pixels exact).
  Built 0.04Stable (vc4, package com.orangecat.shortsmaker, cert
  SHA-256 2ec705bb... identical to 0.03Stable, updates in place),
  `Orange-Cat-Shorts-0.04Stable.apk` 209,475 bytes,
  sha256 5a9dd41a095028bc1f9217a7223e5242e0e7b62092c0bbaa1636cf613fd59c3e.
  Verified badging label/version/icon; icon pixel-identical to resized
  source; no ghost code in dex.
- Windows: `Orange-Cat-Shorts-0.04Stable-Windows-Portable.zip`
  127,620,124 bytes,
  sha256 56a350ba863be6b31dd3eb5f28cf3af90e9f2df38abf0d76ea65905a3c7c77cd.
  build_portable.py now builds app-icon.ico (256/64/48/32/16 PNG-in-ICO,
  needs Pillow on build machine) + assets/app-icon.png (256px) from the
  same extracted icon; exe embeds the new icon (verified 256px PNG in
  exe resources), window icon loads assets/app-icon.png with drawn-icon
  fallback, VERSION 0.04Stable in zip. Unsigned exe, not run on Windows.
- No Drive/GitHub. Not device-verified: new icons on launcher/Windows,
  install-over-0.03Stable.
