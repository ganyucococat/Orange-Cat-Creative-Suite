# Orange CSP Organiser — feedback queue

## 0.01 delivered 2026-12-17
- Spec (Cat): explorer base like Shorts/editing apps; .clip canvas thumbnails like CSP Open dialog;
  multi-select; Move marks selected, button becomes Paste, navigate + Paste moves;
  Favourites directory tab; Rename single-file only; Delete warns twice, goes to trash bin (not permanent).
- Built: dark CSP-style sidebar (Recent items / Clip Studio / Favourites + fav dirs / Documents /
  Downloads / Internal storage / Trash; horizontal tabs in portrait), grid/list, sort Date/Name/Size,
  Select All/Clear, long-press file = large preview + Open, long-press folder = Open/Favourite/Select folder,
  New folder in ⋮, trash at Internal storage/Orange CSP Organiser Trash with Restore (original path kept),
  permanent delete only inside Trash (also warn twice), name collisions never overwrite (" (1)" suffix).
- .clip thumbnails: CHNKSQLi embedded SQLite -> CanvasPreview.ImageData PNG, disk-cached.
  Verified on Baltan_Base_Pose.clip (1500x1500 preview) + CSP_Sample.clip.
- Needs All Files Access (move/rename/trash in Documents/Clip Studio etc).
- NOT device-verified: permission flow, thumbnail speed on a big Clip Studio folder, move/rename/trash/restore on device.
- Awaiting Cat device test. Repo/Drive: Drive upload per instruction; no repo instruction yet.

## 0.02 built 2026-12-17 (APK only, no Drive, no repo)
- Cat: "Add create new folder in organiser app" + "And build". 0.01 already had
  "New folder here" buried in the dots menu; 0.02 makes it prominent:
  orange bold "+ New Folder" as the first top-bar action (actions in a
  horizontal scroller so nothing clips on a narrow phone), plus a
  "+ New Folder" button in an empty real folder. Dots menu entry kept,
  now sharing the same dialog.
- Dialog: "Create New Folder", shows the current folder path, asks name;
  empty/invalid chars (/ \ : * ? " < > |) rejected with a toast, existing
  name reported ("Already exists"), success toasts + refreshes (folders
  sort first). Button dimmed/disabled in Trash and in the Recent /
  Favourites virtual lists (open a real folder first).
- vc2/0.02, same package com.orangecat.csporganiser + same Orange Cat cert
  2ec705bb... (updates in place over 0.01), 37,374 bytes,
  sha256 b0b8b15d... Drive NOT uploaded (Cat: do not upload organiser;
  earlier 0.01 Drive copy deleted + bin emptied). Repo untouched.
- NOT device-verified: top-bar layout on phone/tablet, create-folder flow
  on device, plus all 0.01 items still awaiting Cat's test.

## 0.03 built 2026-12-17 (APK only, no Drive, no repo)
- Cat device test 0.02 (tablet screenshot, Clip Studio folder, 7 selected):
  "During multi select, it flickers to file format before reverting" +
  "Add back" (inside Geek Feet folder, no visible Back) + "Build".
- Root cause flicker: every tap called refresh(false) -> render() rebuilt
  ALL cells; each new ImageView was reset to its extIcon format tile
  (PNG/CLIP/PSD...) and the thumbnail reloaded async on the 3-thread pool,
  with duplicate .clip extractions queued per tap and cache evictions on
  big folders. Fix: selection (tap, Select All, Clear, Move-mark, long-press
  Select folder) now updates existing cells in place (background/stroke/
  circle only, thumbnails untouched); in-flight thumbnail loads de-duped
  and delivered to live cells; memory cache raised (maxMemory/4, cap 128MB).
  Only grid/list toggle still rebuilds (thumbnails then come from cache).
- Back: visible "← Back" button in the path row + navigation history stack
  (sidebar, folder tap, favourite open all push); system Back uses same
  goBack(); Back during Move/Paste keeps marked files; button dimmed at
  start. Leaving Trash upwards no longer leaves loc=Trash on parent folder.
- vc3/0.03, same package + Orange Cat cert 2ec705bb... (updates in place
  over 0.02), 37,374 bytes, sha256 333eafcf... Drive NOT uploaded, repo
  untouched.
- NOT device-verified: flicker gone on Cat's tablet, Back button/history
  feel, plus earlier 0.01/0.02 items (All Files Access already granted on
  her tablet per screenshot; Move/Rename/Trash/Restore/create-folder
  still to confirm).

## 0.04 built 2026-12-18 (APK only, no Drive, no repo)
- Cat (0.03 screenshot, Geek Feet folder): "Add copy, then it becomes paste" +
  "can we test a feature? When I long click, can I get open file location?
  Then the app opens the android in build explorerer the selected file
  location and open its folder?" + "Build".
- Copy: purple "Copy" button beside Move in top bar. Select files -> Copy
  marks them, button becomes "Paste (n)", navigate + Paste copies (originals
  stay). One marked set at a time: while Copy waits, Move is dimmed and vice
  versa; Cancel Copy / Cancel Move in dots menu. Paste into same folder makes
  "name (1)" copies (never overwrites); folders copy recursively (hidden
  files skipped), copy/move into itself refused, lastModified preserved,
  size-verified per file, toast "Copying..." then "Copied n". Back keeps
  marked set. Copy/Move hidden in Trash; paste into Trash refused.
- Open file location (TEST): long-press file preview now has an
  "Open file location" button; long-press folder menu and dots menu
  ("Open file location (Android Files)", current folder) also have it.
  Android has no public API to open Files/My Files highlighting a file, so
  it tries in order: (1) ACTION_VIEW on external-storage document URI
  (primary:<relative>) of the parent folder, MIME vnd.android.document/
  directory; (2) ACTION_VIEW file:// parent as resource/folder;
  (3) ACTION_OPEN_DOCUMENT picker with EXTRA_INITIAL_URI at the file
  (built-in explorer UI in that folder); (4) toast the path.
  Manifest <queries> added so resolveActivity can see Files handlers.
  Folder long-press opens that folder itself; file opens its parent folder.
- vc4/0.04, same package + Orange Cat cert 2ec705bb... (updates in place
  over 0.03), 41,470 bytes, sha256 10b5fb30... Drive NOT uploaded
  (Cat: do not upload organiser), repo untouched.
- NOT device-verified: Copy/Paste on device (incl. big .clip copy time),
  and especially whether Open file location lands in the right folder in
  Samsung My Files / Android Files on Cat's tablet, and which of the
  fallback steps actually fires there. Her test decides if it stays.

## 0.05 built 2026-12-18 (APK only, no Drive, no repo)
- Cat device test 0.04 (tablet screenshot, Kiva Kick folder): "CSP files
  not opening in CSP" + "Build". Toast in screenshot: "No app can open
  this file".
- Root cause: openFile() sent a file:// URI (blocked --
  FileUriExposedException at targetSdk 34, caught and toasted) with
  generic application/octet-stream and no package target, so Android
  found no handler. No <queries> for CSP either (package visibility).
- Research: CSP Android packages are
  jp.co.celsys.clipstudiopaint.galaxystore (Galaxy Store) and
  jp.co.celsys.clipstudiopaint.googleplay (Google Play) per Celsys;
  IANA registered image/vnd.clip for Celsys .clip in 2025-03. CSP's
  exact intent filter is not public.
- Fix: new FileServeProvider serves files as content:// (path still
  ends .clip; read+write so CSP can save back; getType image/vnd.clip;
  query gives display name/size). .clip/.cmc Open targets the installed
  CSP package (galaxystore, then googleplay, then plain; <queries>
  added) trying, in order, first that resolves: VIEW/EDIT x
  image/vnd.clip, VIEW/EDIT x application/octet-stream, VIEW */* --
  provider URI first, external-storage document URI as alternate.
  Grant read+write+persistable + ClipData + grantUriPermission.
  Other files open via chooser on the provider URI (also fixes
  file:// for images etc.). Toast "Opening in Clip Studio Paint".
- vc5/0.05, same package + Orange Cat cert 2ec705bb... (updates in
  place over 0.04), 41,470 bytes, sha256 1e844889... Drive NOT
  uploaded (Cat: do not upload organiser), repo untouched.
- NOT device-verified: which candidate CSP actually accepts on Cat's
  tablet, whether it opens the canvas (vs importing a copy), and
  whether save-back writes the original file. Her test is the proof.
  Note Artwork Organiser 0.02 has the same class of bug: it targets
  jp.co.celsys.clipstudiopaint + .galaxystore but NOT .googleplay,
  and uses octet-stream -- fix there too if Cat's CSP is Play build.

## 0.06 built 2026-12-18 (APK only, no Drive, no repo)
- Cat (0.05 screenshot, Clip Studio folder, Paste (5) waiting): "Keep back
  as it is, but after Back, add a arrow pointing backwards. That goes up
  one folder in the hirechy" [sic] + "build".
- Back unchanged (navigation history / system Back same path). New
  up-arrow (↑) button immediately after ← Back in the path row: goes to
  the parent folder. Pushes history first, so Back after going up returns
  to the child folder. Marked Move/Copy kept across Up (like Back), so
  Paste still works. Dimmed/disabled in Recent/Favourites virtual lists
  and at Internal storage root. Sidebar loc updates when landing on
  Internal storage / Documents / Clip Studio / Downloads; leaving Trash
  upwards switches loc to Internal storage.
- vc6/0.06, same package + Orange Cat cert 2ec705bb... (updates in place
  over 0.05), 41,470 bytes, sha256 d5f96db3... Drive NOT uploaded
  (Cat: do not upload organiser), repo untouched.
- NOT device-verified: up-arrow feel/placement on Cat's tablet, plus
  0.05 CSP-open test (opens canvas vs copy, save-back) still awaiting her
  result.

## 0.07 built 2026-12-18 — new icon; ghost drag n/a (APK only, no Drive/GitHub)
- APK `Orange-CSP-Organiser-0.07.apk`, 70,142 bytes, vc7/0.07, package
  `com.orangecat.csporganiser`, same Orange Cat cert `2ec705bb…` as 0.06
  (updates in place), sha256 `43eafa1e…`. Title labels bumped to 0.07.
- New icon: Cat's `Orange CSP Organiser.png`
  (orange-cat-icons/extracted_reduced/, 1000×1000) resized to 192×192
  `app/res/mipmap-xxxhdpi/ic_launcher.png`; build.sh no longer generates the
  old folder icon and uses `aapt2 compile --no-crunch` so the icon in the APK
  is byte/pixel-exact vs the resized art (verified by extraction).
- Ghost drag: n/a — no drag-to-sort exists in this app (checked: no touch/
  drag handlers at all). Favourites keep their stored order in the sidebar
  and Favourites list but are not sortable, so no sorting UI was invented
  (per brief). Everything else unchanged from 0.06.
- NOT device-verified: new launcher icon appearance, plus 0.05 CSP-open and
  0.06 up-arrow tests still awaiting Cat's result. Drive NOT uploaded
  (organiser ban), repo untouched.
