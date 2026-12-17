# Orange Cat PNGVlogging — FEEDBACK

## Spec (Cat, 2026-12-17 00:24–00:41 +08)
- New app similar to Shorts Maker: **Orange Cat PNGVlogging**. Shorts flow as reference.
- Front: **Select Videos** / **Load Projects**. Load Projects opens the Drift main page at start; open/export Drift projects.
- Select Videos → file explorer → queue → trim. No thumbnails (per-video thumbnail step removed).
- After trim portion: **Additional Trim** (trim same video again) or **Next** (next video).
- After all videos: rebuild Drift 1:1-style editor (reference https://github.com/CutWire-Studios/Drift; behaviour/layout only, no GPL code copied).
- Clips auto-put into timeline **Channel 1** in clipped order. Actual footage in Drift **Footage** window.
- **Thumbnail** button left of **Export**: pick single frame from working timeline → thumbnail editor (same as Thumbnail Maker editor) → return to Drift editor, thumbnail added to front, pushing all edits/footage 1 frame backwards; thumbnail is 1 frame. Then export.

## 0.01 built 2026-12-17
- APK `Orange-Cat-PNGVlogging-0.01.apk`, package `com.orangecat.pngvlogging`, vc1/0.01, same Orange Cat cert `2ec705bb…`, landscape. No repo/Drive touched.
- Base: Shorts 0.03Stable source copied (explorer/queue/Nip manual trim/thumbnail editor/templates/render GL), rewired to PNGVlogging flow. Toolchain is a symlink to Shorts toolchain.
- Front Select Videos / Load Projects (+ Queue/Editor shortcuts when present).
- Explorer/queue/trim as Shorts; trim top: Additional Trim / Next; clips collected in order.
- Drift-style editor: Footage window left (queue sources, + adds to Channel 1, long-press preview), preview centre with sequential timeline playback, Inspector right (split/duplicate/delete/move/channel/volume/snap trim), timeline bottom V2/V1(Channel 1)/A1, ruler scrub, tap select, drag reorder, zoom. Clips auto on Channel 1 in clipped order.
- Thumbnail left of Export: timeline frame pick (scrub whole timeline) → Thumbnail Maker editor with frame as (Base Layer) + templates → Done inserts/replaces 1-frame thumbnail at front pushing footage back, returns to editor.
- Export: transcode timeline sequentially (thumbnail = first 1 frame) + sequential source audio mux, DCIM/Orange Cat PNGVlogging, never overwrite, progress/cancel, Completed screen.
- Projects: Save Project (internal list), Load Projects main page, Open/Export `.driftproj` JSON via SAF (clips/footage/thumbnail layers). NOTE: own JSON format with .driftproj name — not verified compatible with real Drift's project format.
- Not device-verified: everything on tablet; export codecs/mixed resolutions/audio format mismatch (audio only muxed when mime/rate/channels match first audio), V2/V3 channels are timeline rows only (no overlay compositing in preview/export yet), volume slider not applied in export yet, timeline drag/zoom feel, thumbnail frame accuracy.

## 0.02 built 2026-12-17 — Drift 1:1 editor layout (Cat screenshots)
- APK `Orange-Cat-PNGVlogging-0.02.apk`, vc2/0.02, same cert, updates in place. APK only, no repo/Drive.
- Editor rebuilt to Drift screenshot: dark top bar (project pill ▾ Home/Load/Save/Select, Save, Video, Workspace: Edit + Search Ctrl+K pill, Settings, Extras, bell, Agent, Thumbnail left of yellow Export).
- Left media rail icons + media panel (New Folder, Import ▾, Search media filter, grid/list/sort, 2-col grid cards with Added + duration badges, tap adds to Video 1, long-press preview).
- Preview panel with timecode + transport (prev clip/-5s/frame/play/frame/+5s/next clip) + fullscreen toggle hiding side panels/timeline.
- Inspector empty state ("It's empty here / Click a clip on the timeline…") on entering editor; selecting a clip shows dark properties (split/duplicate/delete/move, Track Video1/Video2/Graphic, volume, snap trim).
- Timeline toolbar (yellow Import media, play, time, select/cut/duplicate/undo/redo/delete, snap magnet, zoom slider + × label, fit) and tracks Text 1 / Subtitle 1 / Video 1 / Video 2 / Graphic 1 with header eye/speaker toggles, ruler, yellow playhead, filmstrip thumbnails tiled across Video clips (async frame cache), name bars, selected yellow outline, pinch zoom, pan, snap-to-clip-boundary scrub, drag reorder. Undo/redo (20 steps) for editor mutations incl. thumbnail insertion.
- Flow/thumbnail/export/projects unchanged from 0.01. Text/Subtitle/Graphic tracks are rows only (no text/subtitle editing, no overlay compositing); Extras/Agent/bell/rail non-media icons toast not-included; .driftproj still own JSON, not real-Drift verified.
- Not device-verified: layout fit on Cat's tablet, filmstrip load performance, pinch/pan feel, fullscreen toggle, undo restore.

## 0.02 device test (Cat, 2026-12-17 ~04:06–04:08 +08) — editor screen not working
- Cat: Workspace cannot be accessed; tools to edit video not working; cannot shift anything in timeline; basically nothing works in this screen; only thumbnail and render/export work.
- Diagnosis (code check, no build): 0.02 copied Drift's appearance, not its editing engine. Not frozen / no touch-blocking overlay — clip selection, Inspector, Thumbnail and Export respond.
  1. Workspace pill only focuses media search; no workspace menu exists. Extras/Agent/bell/New Folder and 9 of 10 rail icons are "not in PNGVlogging" toasts; Text 1/Subtitle 1/Graphic 1 are drawn rows with no clip type.
  2. Timeline model has no per-clip timeline position/track placement: time is derived by summing durations in list order, so clips are always packed back-to-back — no gaps, free shift, cross-track drag, or edge-trim drag. Drag handler does nothing during ACTION_MOVE and only reorders on drop onto a different clip (no-op with one clip, as in Cat's screenshot).
  3. Several tools are state-gated no-ops/stubs (Select deselects; Cut needs playhead strictly inside a clip; track eye only hides filmstrip; volume not applied in export).
  4. Preview goes black after interaction: actions rebuild whole editor incl. new VideoView without resetting dPlayingIdx, so seek targets a VideoView with no URI; only Play recovers. Rebuild also wipes search/scroll state.
- Real fix scope (awaiting Cat's build instruction — do not build early): proper timeline model (per-clip timeline start + track, gaps allowed), drag move/edge-trim during ACTION_MOVE with visual feedback, actual Workspace menu, functional rail/tools or remove stubs, persistent preview surviving editor updates. Editor-engine build, not a skin patch.

## 0.03 built 2026-12-17 — real timeline engine (Cat: "Build 0.03 with the real timeline engine")
- APK `Orange-Cat-PNGVlogging-0.03.apk`, 217,667 bytes, vc3/0.03, package `com.orangecat.pngvlogging`, same Orange Cat cert `2ec705bb…` (updates in place over 0.02), sha256 `8653098c…`. APK only, no repo/Drive touched.
- Timeline model: every clip has `tlStartMs` + track/channel; gaps allowed; legacy 0.01/0.02 projects load packed in old list order. Same-track overlaps resolved to nearest free slot; different tracks may overlap (Video 2/Graphic win preview/export over Video 1).
- Drag clip to move (live ghost, cross-track Video 1/2/Graphic, snap to playhead/clip boundaries/0 when Snap on), drag clip edges to trim (source-bounded, neighbour-bounded, min 100ms), tap select + seek, empty-area drag pans, pinch zoom, ruler scrub (force-seek while playing). Delete leaves a gap. Duplicate lands after original (nearest free). Move Left/Right swaps with same-track neighbour. Track change keeps timeline time (nearest free on new track). Split at playhead or Cut tool (tap clip to split there); second half keeps timeline position.
- Workspace pill is a real menu: Edit / Media (inspector hidden) / Timeline (media+inspector hidden) / Preview (panels+timeline hidden); Search is separate. Rail is functional only: Media (add to Video 1), Text, Captions, Graphic 1 (add media there); Extras menu functional; bell/Agent stubs removed; New Folder stub replaced with Add Text.
- Text 1 / Subtitle 1 are real clips: add at playhead (3s, nearest free), drag/edge-trim/split/delete, Edit Text in inspector, preview overlay (text top, subtitle bottom), burned into export. Track eye hides track in preview+export; speaker mutes track in preview+export audio.
- Preview black bug fixed: editor rebuild unbinds playing index, preserves media search text + scroll, resumes playback; selection/drag/inspector actions refresh inspector+timeline without rebuilding preview. Gaps preview black and playhead advances through them; thumbnail frame likewise.
- Media tap adds at playhead on the selected import track (nearest free), toast shows track+time. Trim-flow clips append at end of Video 1 in clipped order. Thumbnail insertion shifts all clips +1 frame (33ms); redoing thumbnail replaces without extra shift.
- Export honours timeline: segments split at clip boundaries, gaps = black frames, top track wins overlaps, audio offset to segment time (muted/hidden excluded), text/subtitles burned in via GL overlay. Project JSON saves tlStartMs/kind/text/workspace/track vis+mute; `.driftproj` still own JSON, not real-Drift verified.
- Honest limits / not device-verified: everything on Cat's tablet (drag feel, edge-trim hit zones, preview transitions across gaps/overlaps, export with gaps/overlaps/text). Clip volume still preview-only (export audio is stream-copied; dialog says so). No ripple delete, no edge autoscroll while dragging, no overlay compositing (top track replaces, not blends), mixed audio formats may drop mismatched segment audio as before.

## 0.04 built 2026-12-18 — new icon + visible ghost drag (APK only, no Drive/GitHub)
- APK `Orange-Cat-PNGVlogging-0.04.apk`, 250,435 bytes, vc4/0.04, package
  `com.orangecat.pngvlogging`, same Orange Cat cert `2ec705bb…` as 0.03
  (updates in place), sha256 `0997422c…`.
- New icon: Cat's `Orange Cat PNGVlogging.png`
  (orange-cat-icons/extracted_reduced/, 1000×1000) resized to 192×192
  `app/res/mipmap-xxxhdpi/ic_launcher.png`; build.sh no longer generates the
  old orange-square icon and uses `aapt2 compile --no-crunch` so the icon in
  the APK is byte/pixel-exact vs the resized art (verified by extraction).
- Visible ghost drag (Google Drive style) added to every drag-to-sort list:
  lifted semi-transparent (85%) snapshot of the row follows the finger with
  elevation/slight scale, original row stays as an orange placeholder, and
  sibling rows slide to open the gap at the drop index. Applied to: clip
  Queue (≡ handle), thumbnail-editor Layers list, Window inner layers, and
  Gallery images (long-press drags; existing swap/order logic unchanged).
- Timeline clip drag: dashed orange placeholder at the clip's original
  position/extent plus semi-transparent wash + orange outline on the clip at
  its drag position (move and edge-trim); placement/snap/engine unchanged.
- NOT device-verified: ghost feel/placeholder/sibling slide on Cat's tablet
  (queue multi-row drag, layers/window/gallery long-press drag, timeline
  drag/trim), new launcher icon appearance, plus all 0.03 items still
  awaiting her test. Repo/Drive untouched.
