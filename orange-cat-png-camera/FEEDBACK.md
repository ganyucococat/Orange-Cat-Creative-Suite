# OrangeCatPng feedback queue

Workflow (Cat, 2026-12-14, reiterated 23:45): work internally; GitHub is
manual-trigger only — do not update GitHub until Cat explicitly tells you
to (V0.19 was pushed, commit 34e4f72; V0.20–V0.21 were not). Only build
next version when Cat says so, after all feedback is in.

## Done in V0.05 (delivered 2026-12-14, awaiting Cat's further feedback)
- [x] Model editor: icons on each slot showing which PNG goes where
      (mouth open/closed x eyes open/closed face icons, PRISM style)
- [x] Mouth should keep moving during recording (mic shared between
      mouth detection and recorder)
- [x] Recording: record internally within the app (render green BG + model
      directly to encoder), no Android screen-record prompt, green BG only

## Queued for next build (V0.06) — do not build until Cat says so
- [ ] BUG V0.05: recorded MP4 duration/timestamps wrong (player shows
      119:18:22 / 59:39:08 for a seconds-long clip). Video surface frame
      timestamps are boot-clock based; normalise PTS per track to start at 0.
- [ ] Blinking more natural: interval 10-30s between blinks (random in
      that range), eyes closed for 0.5s each blink
- [ ] Double blink: roughly 1 in 5-10 blinks is a double blink
      (Cat wrote "1 in 50-10", interpreted as 5-10; confirm if wrong)
      Double blink pattern: 0.5s closed, 0.5s open, 0.5s closed, 0.5s open,
      then back to the 10-30s interval

## For next build (V0.07)
- [ ] Re-skin to Orange Cat Creative Suite theme: navy purple #17102E base,
      panel #2A1D52, muted purple #4A3785, orange #FF7900 accent,
      purple-gradient menu buttons (rounded, orange border on press),
      orange-gradient primary buttons, white bold text, soft white #E6E0FF
      subtitles, orange section headings, paw/cat motifs, orange cat icon
      on navy. Model Mode green backdrop stays green.
- [ ] Screen rotation follows device (remove portrait lock; recording
      resolution follows current orientation)
- [ ] Model Mode top-left: turning-arrow + lock button. Unlocked by
      default (rotation follows device); tap to lock current orientation,
      tap again to unlock
- [ ] Model Mode Settings with tabs:
      General: audio sensitivity, background colour
      Animation: slide ON/OFF toggles (orange ON / purple OFF, paw knob,
      mockup approved 2026-12-14) for Blinking, Double Blink, Breathing,
      Talk Bounce, Sway, Shake
      Emotes: split into Auto and Hotkey (DEFERRED to build after next)
      Animation options (Cat final list): Blinking, Breathing,
      Bounce (talk bounce, NOT simple up-down; reference coming),
      Float (with a bar slider, presumably amount/speed)
      Float motion confirmed: slow sway up/down + left/right, no size
      change (ref float-reference.mp4). PNG gets an invisible ~50px border
      around it; sway happens within that border. Slider controls amount.
      Bounce: squash-and-stretch anchored at bottom (stuck to floor),
      fast (~0.45s cycle, ref bounce-floor-fast-reference.mp4).
      Trigger: ONE bounce each time mouth swaps open<->closed on audio.
      Bounce floor = bottom edge of the image border itself (not the
      50px float leeway).
      Bounce also has a slider: how much it bounces (squash amount).
- [ ] Model editor: "Auto Resize" ON/OFF toggle at top of screen
      (behaviour details coming from Cat)
      Auto Resize ON: all state images normalised to the same size in
      Model Mode (e.g. 100x200 + 200x400 -> all shown at 100x200,
      i.e. smallest image's dimensions) so model doesn't jump between states.
      If aspect ratios differ, scale to the shorter dimension
      (fit within smallest width/height, keep proportions, no stretch).

## Emotes build (after V0.07)
- [ ] Model editor: uploaded model labelled "Main". "+" button below adds
      a named Emote with its own 4 state images (same editor layout).
      Unlimited emotes per model.
- [ ] Each emote has an Active ON/OFF toggle (behaviour to discuss later)
- [ ] If a model/emote has no blinking-eye images, it still bounces
      between open/closed mouth (blink states optional, mouth states core)
- [ ] Emote with no open/close mouth pair = still frame.
      Emote with open/close eyes but no mouth pair = blinking only.
      In both cases (still frame / blinking only) bounce animation
      still plays on audio.
- [ ] Model with no name given auto-named Model 01, Model 02, ...
- [ ] Unnamed emotes auto-named Emote 01, Emote 02, ... per model
- [ ] Main model follows same rules as emotes if missing mouth/eye pairs
      (still frame / blinking only / mouth only; bounce still plays)
- [ ] Emote Auto (instead of MOZ-3 TR keyword): any emote with Active ON
      is added into the auto-switch mix
- [ ] Silent emote option (like MOZ-3 SL): choose silent emote + seconds
      of silence before switching to it
- [ ] Model editor: each emote also has a "Silent Mode" ON/OFF toggle
      (marks it as a silent emote)
      Only ONE emote per model can have Silent Mode on (selecting another
      turns the previous off).
- [ ] Background image: Settings General > Background > Image option opens
      gallery window (grid), + adds via file explorer, copied to DCIM app
      folder (Backgrounds). Long-press image -> Delete? Yes/No -> deletes
      from app + DCIM. Resize option: pinch in/out + drag to transform
      background. Background image ON/OFF toggle.
      Layers top->bottom: Buttons (not recorded), PNGtuber, Image (if on),
      Flat Colour.
      "+" add-expression button sits ABOVE the Save button in model editor.
- [ ] Editor: "Model name" label above name field; "(Main)" section header
      under Auto Resize, each expression its own labelled section
- [ ] Editor header: Back top-left, Save top-right, title centred.
      Back with unsaved changes -> "Are you sure?" Yes/No prompt.
- [ ] Delete model: prompt twice (two confirmations)
      Model delete does NOT delete files in DCIM folder (unlike BG images).
- [ ] Auto switch mode option: Timer or Pitch.
      Random pick never repeats same emote twice in a row.
      Minimum duration for switched emote setting, default 3 seconds.
- [ ] Editor: Add Expression (and rebuilds) must maintain scroll position,
      not jump back to top.
- [ ] Settings opens as a smaller pop-up window (dialog overlay), not full screen.
- [ ] Bounce: 1 single bop only per trigger.
- [ ] Settings pop-up opens on General tab first.
- [ ] Animation descriptions: Blinking "Auto Blinking", Breathing
      "Breathing animation", Bounce "Bounce when talking",
      Float "Model swaying Movement".
- [ ] New animation: Popping - "Pops when Talking".
      Popping = increase overall size by up to 20% when talking.
      One pop per trigger, just like bounce.
      Popping amount slider (up to 20%).
- [ ] Custom BG colour: colour wheel + brightness bar picker.
      Custom colour is last option; re-clicking keeps/opens with same colour.
- [ ] BUG: Emotes Active toggle in Settings does not save (cannot set active).
      Fix persistence (meta file + prefs fallback, synchronous write).
- [ ] Auto/Hotkey switch tabs styled like browser tabs.
- [ ] Timer/Pitch positions swapped (Pitch first, Timer second).
- [ ] Pitch is default auto mode on install; mode choice must save/persist.
- [ ] Timer selected: additional option below to type the timing, default 10 sec.
- [ ] Hotkey tab: keep empty for now (remove tap-to-show buttons), later.
- [ ] General: live audio level bar next to audio sensitivity slider.
- [ ] Resize Background screen displays the model too (current scene settings).
- [ ] Settings: add "Scene" tab after Emotes.
      Scene: save current scene as a preset.
      Scene presets list can be moved up/down (reorder).
      Scene presets: rename + delete.
      Preset saves: all Animation settings, General settings, background
      image, and model transformation (position/scale/rotation).
      On app open, load last used scene.
      Preset also saves which model is selected.
      Settings folder: DCIM app folder / Settings (advised; settings may
      reset for now, fix persistence later).
      Create Settings folder in DCIM app folder; do NOT save settings there
      yet. REMIND Cat at each new build whether to turn settings-saving on,
      if she didn't specify.
      Popping: on every mouth swap.
      Timer timing: after returning to base (Main), hold 10 sec (typed
      value), then next emote.
- [ ] Long-click a model (gallery) triggers Delete Model pop-up.
- [ ] New emote/expression is Active ON by default.
- [ ] BUG: Save failed "could not read image" (likely re-copying existing
      DCIM images / URI permission lost). Skip unchanged existing images,
      handle unreadable gracefully.
- [ ] Popping faster. Popping + Bounce trigger: mouth switching to OPEN only
      (not on close).
- [ ] When Popping/Bounce turned on, a Continuous option appears for each.
      Off by default.
- [ ] Emote swapping pattern: Main > Emote > Main > Emote (always returns
      to Main between emotes).
      Emote switches back after setting amount (default 3) to +2 seconds
      (random in that range).
      Timer 10s trigger only counts while in Main.
- [ ] General: Reset Model Position button.
      Reset Model Position asks confirmation before resetting.
- [ ] Hotkeys: on-screen hotkey buttons, white at 20% opacity.
      Default 8 hotkeys, circle buttons, left side of screen.
      Hotkey column draggable up/down, bounded within its box/screen area.
- [ ] Settings > Hotkeys: "Reposition Hotkey Bar" option at top.
      Reposition: move hotkey bar + transform size etc like a model.
      Hotkeys named 01, 02, 03, 04... and can be renamed.
      Hotkey name shown in dark grey inside circle button, with opacity setting.
      Clicking a hotkey in settings: pick which emote to link it to.
      Emote/hotkey link settings saved to the model itself, not the scene.
      Hotkey settings order: Reposition; Opacity slider (steps of 10%,
      minimum 10%? "minimum 1" - clarify); Trigger settings.
      Trigger: Timer (default) - key seconds, default 3; press-and-hold 2s
      holds emote in place, tap again releases. Click to change: 1 tap
      changes to emote, tap to release. Triggered emotes overwrite auto;
      when changing back always go to Main.
      Hotkey behaviour: tap another hotkey while one active -> emote changes
      to new one, timer resets (both Timer and Click-to-change).
      Main as hotkey emote: returns to Main and resets all timers.
      Click-to-change same emote twice -> back to Main.
- [ ] BUG: Delete model does not work (hidden list not persisting / race).
      Fix with prefs-backed hidden set, synchronous.
- [ ] Delete Expression button next to each emote in editor.
      Delete Expression: warning prompt first.
- [ ] Below Delete Model in editor: Duplicate Model.
- [ ] BUG: Back without saving still applies model changes (editor mutates
      live model objects). Deep-copy editor state; discard on back.
- [ ] Android system Back triggers in-app Back, on all settings pages only
      (editor/setup/settings). Not Model Mode.
      Android Back in Model Mode: pop-up "press once more to return",
      second press returns to main screen.
- [ ] BUG: Hotkey bar moving/reposition not working.
- [ ] Hotkey opacity also affects font/name opacity.
- [ ] Hotkey row: explicit "Set Emote" button next to Rename.
- [ ] Selecting emote for hotkey: thumbnail grid, not text list.
- [ ] Emotes Auto settings: remove per-line Active explanation; header
      "Set Active" above toggles (right side) with smaller explanation below.
- [ ] BUG: Auto emote not working properly (see video 2026-12-14 22:23).
- [ ] Recording notifications: "Recording started" / "Recording saved" /
      "Saving failed".
- [ ] Settings: Video Quality, default High (= current 16Mbps full res).
- [ ] Clarifications 2026-12-14 22:30 (Cat: some messages got lost; queued
      list already shown to her in chat, awaiting her missing items):
      Hotkey opacity minimum is 1% (steps of 10% above that, default 20%).
      Set Emote + Rename both in button format (display).
      Emote thumbnail picker: grid of 3 per row.
      Android Back Model Mode pop-up message fades after 1 second.
      BUG: "No model yet" toast shown even though model (Kochi) on screen.
      Auto emote video detail: not returning to Main/default, swapping
      randomly emote-to-emote (not via Main), then stopped swapping;
      hotkey 01 worked fine. Fix: auto/pitch triggers only count in Main,
      emote always returns to Main after 3-5s hold.
      Erratic auto + emote stops happen when recording is ON (mic contention /
      audio thread). Ensure mouth/pitch/emote keep running while recording.
- [ ] Audio mix threshold bar: slower decay going down (peak fall-off).
- [ ] Choose recording location setting.
- [ ] Reset All Settings (General only) to default.
- [ ] Delete Expression: small button on the right (not full-width).
- [ ] BUG: Deleted expression reappears after save (DCIM files reload).
      Track deleted expressions in model meta / hide on load.
- [ ] BUG: Auto pitch expression change not working.
- [ ] Delete model: ask whether model files should also be deleted.
      If no: move model files to a trashcan folder in Models folder.
- [ ] Editor: tapping outside text field disengages typing/keyboard;
      expression header updates to typed name.
- [ ] BUG: Auto does not hold Main 10 seconds, just jumps (pitch triggers
      immediately on return to Main). Enforce Main hold before next auto.
- [ ] Slider to adjust Model Change speed (Main hold seconds, default 10).
      Pitch respects it too.
- [ ] Bounce rework: model pulled upwards (stretch), finishes with 20%
      stretch-squish bounce.
- [ ] BUG: Active settings from model editor not reflected in Emotes
      settings (Nyazuu/Wave on, Emote 01/04/05/06 off mismatch).
- [ ] All sliders: position must reflect numeric value; label updates live
      while sliding. Default Model Change speed 10.
- [ ] Custom colour: allow hex code entry.

## V0.21 delivered 2026-12-14 23:57 +08 (awaiting Cat's testing)
- Camera mode: Camera On and Back swap positions
- Photo capture black: composite camera TextureView bitmap + model; model position is Cat's doing
- Camera chooser pop-up (front/back/connected webcam)
- Active settings saved to DCIM settings
- Landscape camera warped/stretched: still reported on V0.20, NOT claimed
  fixed in V0.21 delivery — unverified until Cat confirms
- GitHub manual trigger only, stop until Cat tells (no GitHub for V0.20–V0.21)

## V0.22–V0.24 delivered 2026-12-15 00:13–00:26 +08 (awaiting Cat's testing)
- V0.22: Active read from DCIM `emotes.txt` (newest file) as source of truth so Editor and Settings match. Cat confirmed 00:23 +08: "The active is fixed."
- V0.23: snap sound 2 (analog shutter, Cat's pick) on photo, beep 2 (rising, Cat's pick) on recording start, camera buffer aspect fix attempt.
- Cat 00:24 +08: camera photo composite works, but orientation still wrong — NOT claimed fixed in V0.24, treat as open/unverified.
- V0.24 (Cat: "Build now"): labels show destination/action (Camera On→Camera Off, Camera mode toggle→Studio, and vice versa), photo/video icon moved down beside capture. Cat also said "in cameramode, video should show" (video recording should include camera feed) just before build; V0.24 delivery did not claim this — verify with Cat / in code before claiming.
- No GitHub update for V0.22–V0.24 (manual trigger only).

## V0.25 delivered 2026-12-15 00:37 +08 — Cat confirmed "All fixed" 00:40 +08
- Proper Camera2 configureTransform (sensor orientation + display rotation
  + supported preview size); gallery moved back down, camera/video mode
  position maintained; vertical OK per Cat.
- No GitHub update (manual trigger only).

## Snapshot mode spec — collecting, DO NOT BUILD until Cat says build
Cat 2026-12-15 00:40–00:47 +08, spec still in progress when chat went quiet:
- Snapshot mode is a watered-down Camera mode; it enters a mode same as
  Camera mode (supersedes earlier choose model/image on click idea).
- Immediately start the scene with camera on.
- Only backdrop settings removed (Settings otherwise stays).
- Camera On/Off removed.
- Scenes removed.
- Model is default centre with default size on first load; after that,
  keep model position settings.
- Snapshot saves its own "Scene": model position/settings kept after first
  load (Cat 2026-12-15 01:09 +08).
- Select Model: add "Add Still Image" option at the bottom of the window;
  opens file explorer, user picks an image to load in place of the model.
- Settings saved in Snapshot remain in Snapshot only, including model
  choice/still image, breathing and animations. Model settings like
  expression stay the same as all places (shared).
- All modes: Mute button on the right side of Record; mutes mic and
  detection.
- Remove Record in Camera mode and Snapshot (capture button already
  records).

## V0.26 delivered 2026-12-15 01:13 +08 (Cat: "Build now"; awaiting testing)
- Snapshot enters camera-on, no Camera On/Off or Studio toggle there,
  Record removed in Camera/Snapshot, Mute added all modes, Add Still
  Image in Select Model.
- OPEN / not yet fully done (flagged to Cat in V0.26 delivery):
  Snapshot-only settings/backdrop/scene isolation not yet fully
  separated — Snapshot settings (model/still image, breathing,
  animations, position as its own "Scene") must stay in Snapshot only,
  while expression/model settings remain shared. Verify in code and
  finish on next build Cat authorises; do not build until she says so.
- No GitHub update (manual trigger only).

## V0.27-0.28Stable delivered 2026-12-15 01:19-01:47 +08
- V0.27 (Cat: "Rebuild" after Snapshot position/settings not saving): Snapshot position/size/rotation saves on transform commit, restores on entry.
- Cat 01:23 +08: remove Scene tab in Snapshot; everything else unchanged if not broken.
- Cat 01:24-01:27 +08: export as **Orange Cat PNG Camera**, label **0.28Stable**, update APK changing on-system app name (same package); app name moving forward is Orange Cat PNG Camera. Make GitHub APK release, put APK in Google Drive, update repo, and add source to Creative Suite repo as one of the apps.
- Delivered ~01:47 +08: `Orange-Cat-PNG-Camera-0.28Stable.apk`; Drive Loreen - Chrome Tab > Output, anyone-with-link https://drive.google.com/file/d/1ZPAFqg4JsZKUOt912c-f_h0kLsVLqauY/view?usp=drivesdk (sharing changed at Cat's request 01:48 +08).
- GitHub source pushed at Cat's trigger: PNGtuber_Systems commit `3946b2f`; Creative Suite `orange-cat-png-camera/` commit `15ef636`.
- OPEN: GitHub APK release not done - connector has no create-release/APK-upload tool, flagged to Cat; do not claim done. Snapshot-only settings/backdrop isolation (V0.26 flag) not claimed fixed in V0.27/0.28Stable.
- GitHub manual-trigger only resumes after this authorised push.

## 0.32 (2026-12-15, NOT stable until Cat confirms; 0.31Stable kept in Drive)
- Photo/video switch lag in Camera + Snapshot: toggle now in-place icon +
  capture colour (grey/red) instantly, fixed-size toggle (no relayout),
  no rebuild/camera restart/decode/disk on toggle.
- Root causes also fixed: display bitmaps downsampled to max 2048px
  (full-res only when copying into DCIM), single animation loop and
  single blink chain (rebuilds used to stack loops), no DCIM model scan
  on entering model mode when already loaded, Mute and Camera On/Off
  in-place instead of full screen rebuild, autoResize pref cached out
  of draw loop, skip invalidate when nothing animating.
- Awaiting Cat device test on lagging phone. No GitHub.
- Cat 2026-12-15 10:49 +08: lag was phone problem, all fixed; reverted to
  0.31Stable, deleted all 0.32 APKs (Drive + local). Lag fixes kept in source.
- Cat 10:50 +08 new bug: 00.00 timer above does not move on all modes.
  Rebuilt 0.32 (code 34) 10:50: timer now shown in Studio/Camera/Snapshot,
  counts up mm.ss while recording (100ms tick, elapsedRealtime), resets to
  00.00 on stop/failure. Root cause: timerText was created with static
  "00.00", only in Camera mode, and never updated (recordStartMs unused).
  Chat delivery only, no Drive/GitHub. 0.31Stable untouched. Not stable
  until Cat confirms. Awaiting device test.

## 0.33 (2026-12-15, NOT stable until Cat confirms; 0.31Stable untouched)
- Cat: new mic setting under General, pick connected mic like camera
  chooser; default priority USB Mic > Device Mic > Bluetooth.
- Built 0.33 (code 35): Settings > General "Mic: ..." button below Camera
  chooser; pop-up lists Auto (USB > Device > Bluetooth) + connected input
  devices (AudioManager GET_DEVICES_INPUTS) with name + type
  (USB/Device/Wired/Bluetooth/HDMI/Line-in/Dock), tick on current choice.
  Choice persists in prefs + DCIM Settings/settings.txt
  (chosenMicKey/chosenMicName; key = type|product|address).
  Preferred device applied via AudioRecord.setPreferredDevice for mouth
  detection (startMic) and recording (InternalRecorder). Chosen mic
  disconnected -> falls back to Auto priority; label shows
  "(not connected, using Auto)". Changing mic restarts detection mic
  in place if running and not recording.
- Chat delivery only, no Drive/GitHub. Awaiting Cat device test with
  USB/Bluetooth mics; Bluetooth SCO routing not verified off-device.
- Update 2026-12-15 ~10:58 +08: 0.33 Drive link given to Cat at her request (to share): https://drive.google.com/file/d/16svH3RcDdhFunIVqcs8UVe3H6PLLmWav/view?usp=drivesdk — supersedes "chat delivery only" above. Still NOT stable until Cat confirms; 0.31Stable remains stable. No GitHub.
- Promoted 2026-12-15 11:08 +08 at Cat confirmation: 0.33 is now
  0.33Stable. Drive Output: https://drive.google.com/file/d/1yCtaN5qgMoeiHWo9k2zu3Ij7qg6XGnq1/view?usp=drivesdk
  (anyone-with-link); previous PNG Camera Drive APKs (0.31Stable, 0.33)
  permanently deleted. Repos updated: PNGtuber_Systems da71b9f,
  Creative Suite f119220. Note: GitHub push tool rejects binary files,
  so app/res/raw/*.mp3 not pushed (same as previous stable pushes).

## 0.34 (2026-12-16)
- Cat: export/import in PNG Camera, same DCIM > Orange Cat Back Ups
  folder, single zip; PNG exports importable into Broadcaster and
  Broadcaster model exports importable into PNG.
- Built 0.34 (code 36, same cert, updates in place). Settings > General
  "Backup / Export / Import": Backup Now (models/emotes, backgrounds,
  stills, settings.txt/last-model/hidden-models in one
  OrangeCatPNGCamera-Backup-<stamp>.zip), Restore from Backup,
  Export Model (zip), Import Model (zip). Export/Import also on
  Edit Model gallery.
- Shared model format both apps: OrangeCatModel-<name>-<stamp>.zip with
  model.json + models/<Model>/<state>.png, Emotes/, emotes.txt,
  hotkeys.txt. Import accepts model zip OR either app's full backup zip
  (models only), renames on clash "Name (2)"; restore overwrites.
  Zip picker lists DCIM/Orange Cat Back Ups + "Pick zip file..." SAF
  (needed cross-app: scoped storage hides other app's zip).
- Select Model: 2 tabs Models / Images, both 3-per-row grid. Images =
  persistent stills gallery DCIM/Orange Cat PNGtuber/Stills; "+ Add
  Image" copies picked image there and uses it; tap still to use;
  long-click delete with confirm. Old Add Still Image neutral button
  replaced by Images tab; picks elsewhere also save into Stills.
- Home title fixed to "Orange Cat PNG Camera 0.34" (was stale 0.28Stable).
- No GitHub/Drive. Not device-verified: backup/restore round-trip,
  cross-import both ways, stills gallery add/tap/delete.

## 0.35 (2026-12-16)
- Broadcaster backup failed on device: DCIM not allowed as primary
  directory for MediaStore Files zip (only Download/Documents).
  Cat: export to Documents.
- Built 0.35 (code 37, same cert, updates in place). BACKUP_DIR now
  Documents/Orange Cat Back Ups for backup, model export,
  restore/import listing (SAF picker kept). UI text + home title 0.35.
- No GitHub/Drive. Not device-verified: backup in Documents.

## 0.36 (2026-12-16)
- Cat: Export Model in Edit Model screen; Select Model Images tab
  broken (double dialog) + lag; PNG model edit same format/layout as
  Broadcaster Model Editor, 1 import button, hamburger popup same
  Edit/Duplicate/Export (zip)/Delete.
- Built 0.36 (code 38, same cert, updates in place). Gallery rebuilt
  Broadcaster-style: back + Model Editor header, + Make New Model /
  Import Model row, note, 3-per-row cards (preview/name/Main+N
  expressions/Open+☰), spacers keep 1/3 width. No top Export button;
  export via hamburger or Edit Model screen button (unsaved-changes
  warning, exports saved DCIM version). Settings export/import buttons
  removed (Backup/Restore only).
- Select Model fix: single dialog, tabs rebuild content in place (no
  dismiss/re-show stacking); MediaStore load off UI thread with
  Loading state; thumbnails async downsampled 384px + cache (was
  ensureBitmaps full model + 512px decode per cell on UI thread);
  still names from the same query (no per-item displayName query);
  delete still updates list in place.
- No GitHub/Drive. Not device-verified: Images tab switch/delete,
  gallery cards, export from Edit/hamburger.

## 0.37 (2026-12-16)
- Cat: zip importer selects but import fails; importing model or zip
  triggers rename popup, original name prefilled but editable.
- Root causes: deleted models only hidden via hidden-models.txt, so
  re-import under that name stayed invisible; SAF picker filtered
  application/zip only; ZipFile cache copy + silent extraction
  failures; duplicate-suffix state filenames ignored by loaders;
  full backup included hidden (deleted) models.
- Built 0.37 (code 39, same cert, updates in place). Zip import:
  broad mime picker + persistable grant, peek names first, rename
  popup per model (prefilled, clash note, Cancel aborts), streaming
  extraction (nested/backslash/root-state), normalised state
  filenames, insert retries, detailed failures, imported names
  un-hidden. Backup export skips hidden models. Restore unchanged
  (no rename popup). No GitHub/Drive.
- Verified: builds, cert identical to 0.36, dex strings, synthetic zip
  simulation. Not device-verified: zip import on tablet.

## 0.37Stable (2026-12-16)
- Cat: compile once more, update repo, build as stable; delete PNG APK
  from Drive, empty bin, replace with new.
- Built 0.37Stable (code 39, same cert, updates in place).
- Drive Output anyone-with-link:
  https://drive.google.com/file/d/1SI1Sacfk0rSIPUY8S3rgUOhgRpstCGfn/view?usp=drivesdk
  Old 0.33Stable permanently deleted; bin verified empty.
- Repos at Cat trigger: PNGtuber_Systems 23e57ee, Creative Suite
  f7cf598. Binary mp3/icon excluded from snapshot push as before.

## 0.38 (2026-12-17)
- Cat (JB Sentral test): horizontal camera preview correct but saved
  photo rotated sideways; vertical saved OK. Fix: cameraBitmapUpright()
  rotates the raw TextureView frame back upright in landscape (direction
  by display rotation, flipped for front camera) and centre-crop fills;
  used by photo composite and recording drawScene. Portrait untouched.
- Home: Vlog below Snapshot (same as Snapshot, starts in video;
  Snapshot starts in photo).
- Square toggle between Select Model and Settings: black bars outside
  centred square (top/bottom vertical, left/right horizontal), photo
  saved centre-cropped square, recording square dimensions with scene
  transformed into the square. Persisted in prefs.
- Video/Photo button between Settings and Camera On/Off (label = mode
  it switches to); old camera/video icon toggle by capture removed;
  gallery button stays.
- Model not selected (not in transform): pinch zooms camera
  (SCALER_CROP_REGION, clamp max digital zoom); single tap focuses
  (AF/AE metering region + trigger, white ring); double-tap outside
  model returns to continuous auto focus. Transform pinch unchanged.
- Built 0.38 (code 40, same cert, updates in place). Drive Output
  anyone-with-link at Cat request. No GitHub.
- Not device-verified: horizontal saved photo/video orientation,
  square crop framing, zoom/focus on Cat tablet.
- 0.38 Drive Output anyone-with-link:
  https://drive.google.com/file/d/1WVsGaWnkQ9vc7Ua-DDoVISofYyMg1JG-/view?usp=drivesdk

## 0.39 (2026-12-17)
- Cat 0.38 test: horizontal saved photo upright but stretched; videos
  (both orientations, samples inspected: 2880x1800 + 1800x2880) model
  on black, no camera background; vertical photo OK.
- Causes: recording drawScene excluded camera when rec size == view
  size (full quality); cameraBitmapUpright requested w x h sideways
  frame and scaled by w/h, stretching background.
- Fix: recording always includes camera; UI-thread cached camera frame
  (~30fps) for recorder thread; landscape raw requested at swapped
  h x w and rotated into exactly w x h, no scale. Portrait untouched.
- Built 0.39 (code 41, same cert, updates in place). Drive Output
  anyone-with-link at Cat request:
  https://drive.google.com/file/d/1RvjBGfvH0q347VKKT9lKvZ4Iebyw3UiZ/view?usp=drivesdk
  No GitHub.
- Not device-verified: horizontal photo aspect/FOV vs preview, video
  camera background + frame rate, square recording.

## 0.40 (2026-12-17)
- Cat 0.39 test: video quality lower on High; app lags when recording
  camera video; clarified frame rate, not resolution.
- Causes: UI-thread fresh full-display camera bitmap + rotated copy every
  33ms (GC lag, dropped frames); software-canvas composite at display
  size; encoder capped 16Mbps + 1s keyframes at 2880x1800/30
  (~0.10 bits/pixel); pitch autocorrelation twice per PCM chunk.
- Fix (output resolution unchanged): dedicated camera-cache thread,
  triple reused buffers, cache capped at camera-native 1920 long edge;
  hardware-canvas encoder composite; bitrate scaled by pixels/quality
  (High ~0.22 bpp, ~34Mbps at 2880x1800, clamped to encoder range),
  AVC High profile/level when supported, VBR, 2s keyframes, no B-frames,
  repeat-previous-frame on late frames; pitch throttled to ~8/sec;
  expression bitmaps pre-decoded before recording; scene scaled to
  recording size at Medium/Low. Research: efficient path is GPU
  composite (Camera2 -> external-OES texture -> GL -> encoder surface);
  0.40 removes the CPU copies/allocations first, GL renderer is the
  next step if frame rate still drops on device.
- Built 0.40 (code 42, same cert, updates in place). No GitHub.
- Not device-verified: recording frame rate/lag, High quality, hardware
  canvas on Cat tablet, square/Medium/Low framing.
- 0.40 Drive Output anyone-with-link:
  https://drive.google.com/file/d/1JEDZ2omPVsdDeKQyn3k31yYoYylqJH6H/view?usp=drivesdk

## 0.40Stable (2026-12-17)
- Cat confirmed 0.40 works; promoted stable, update repo.
- Built 0.40Stable (code 42, same cert, updates in place over 0.40).
  APK sha256 58291b96...
- Drive Output anyone-with-link:
  https://drive.google.com/file/d/1Nl6rj1S6vlLwF3wK_r81v_lJ3Pz7rxBM/view?usp=drivesdk
  Older Drive APKs (0.37Stable/0.38/0.39/0.40) left in place — no
  deletion instruction this time.
- Repos at Cat trigger: PNGtuber_Systems 89a2d311,
  Creative Suite ba919b6d. Binary mp3/icon excluded from snapshot
  push as before.

## 0.41 (2026-12-17)
- Cat: move gallery icon between Video and Back in top bar and centre
  the shutter button (portrait + landscape screenshots); single image
  must not auto-revert to PNGtuber when pitch changes - stay until she
  manually changes back.
- Cause: applyStill overwrote the model's 4 state bitmaps but left its
  emotes live, so a pitch trigger swapped in an emote expression.
- Fix: stillImageActive lock set by applyStill (and Snapshot still
  restore); tickExpressions (pitch/timer/silent) and hotkeys blocked
  while locked; activeBitmaps returns the still regardless of
  model/emote state (covers DCIM reload swapping currentModel).
  Manual Select Model clears the lock and reloads the model's real
  state bitmaps (still-overwritten ones dropped first).
- Gallery: top-bar button between Video and Back in camera modes
  (Snapshot/Vlog: Video | gallery | Back; Camera: after Camera
  On/Off, before Back). Removed from capture controls; shutter alone
  centred - bottom-centre portrait, right-centre landscape (symmetric
  margins). Studio unchanged (no gallery/shutter, as before).
- Built 0.41 (code 43, same cert, updates in place over 0.40Stable),
  sha256 b871cfa9... Drive Output anyone-with-link:
  https://drive.google.com/file/d/1SImx9O1HfAi_vQR9_Ovce-YplOknaHpw/view?usp=drivesdk
  No GitHub. Not stable until Cat confirms.
- Not device-verified: gallery position/shutter centring on Cat's
  phone/tablet portrait+landscape, still staying through pitch
  changes, manual model re-select restoring PNGtuber.

## 0.42 (2026-12-17)
- Cat: Brightness feature with on/off in Settings. When on, drag finger
  up/down on the camera feed while the model is not selected to adjust
  camera brightness/exposure.
- Built 0.42 (code 44, same cert, updates in place over 0.41),
  sha256 84dfefd3... Drive Output anyone-with-link:
  https://drive.google.com/file/d/16pb_y-3jCaZU4f4geNnltA-6IXwWV6IE/view?usp=drivesdk
  No GitHub. Not stable until Cat confirms.
- Settings > General "Brightness" toggle (after Camera chooser, before
  Mic), default ON, persisted in prefs + DCIM Settings/settings.txt
  (brightnessDragOn). Turning it off resets exposure to normal (0) and
  disables the drag.
- Drag: vertical drag on camera feed while not in model transform
  (editing) adjusts Camera2 AE compensation
  (CONTROL_AE_EXPOSURE_COMPENSATION, range/step from camera
  characteristics, clamped). Up = brighter, down = darker; full-height
  drag spans the whole AE range. Engages past a 24dp vertical-dominant
  threshold so tap-to-focus and double-tap-outside auto focus still
  work; pinch zoom takes over if a second finger lands. Allowed while
  recording. On-screen vertical level + sun mark + EV value shown while
  dragging and briefly after. Exposure value itself is session-only
  (not persisted); toggle is persisted.
- Not device-verified: drag feel/sensitivity and AE range on Cat's
  phone/tablet (front + back camera), indicator placement, tap focus /
  pinch zoom / model transform not regressing, toggle off resetting.

## 0.42Stable (2026-12-17)
- Cat: "Make this stable now" (21:06 +08). Promoted 0.42 to stable;
  stable only this time, no repo update.
- Built 0.42Stable (code 44, same cert, updates in place over 0.42),
  sha256 4c0b4b79... Same code as 0.42; only versionName/home title
  changed to 0.42Stable.
- Drive Output anyone-with-link:
  https://drive.google.com/file/d/1a4JpihBiwejky_Eah0sMrMscSzyaHsX_/view?usp=drivesdk
  Older Drive APKs left in place — no deletion instruction.
- No GitHub touched.

## 0.43Stable (2026-12-18)
- Cat: "Stable apps stable next icon only." Icon-only stable bump from
  0.42Stable: new launcher icon from
  `orange-cat-icons/extracted_reduced/Orange Cat PNG Camera.png`
  (192px xxxhdpi, build.sh now resizes that file, aapt2 --no-crunch so
  pixels are exact). No ghost drag / no other code changes (no
  drag-to-sort exists in this app: model/emote/hotkey lists are not
  sortable, scene presets are up/down buttons only).
- Built 0.43Stable (vc45, package com.orangecat.pngtuber, cert SHA-256
  2ec705bb... identical to 0.42Stable, updates in place),
  `Orange-Cat-PNG-Camera-0.43Stable.apk` 168,570 bytes,
  sha256 58a1ca0858baef7104b7a41df3181be9ad860976e5e23de0774b9a10b877946d.
  Verified badging label/version/icon path; APK icon pixel-identical to
  resized source. No Drive/GitHub.
- Not device-verified: new icon on launcher, install-over-0.42Stable.
