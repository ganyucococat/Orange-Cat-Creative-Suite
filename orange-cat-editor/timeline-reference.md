# Timeline reference — Orange Cat Editor / Shorts

Sources given by Cat 2026-12-14:
- https://youtu.be/oUlpbue-Gw0
- https://youtu.be/h6oxKf7m3OM
Cat: "Download these 2 videos and see how the timeline works", after: "When I cut the clip in the timeline it cuts the audio too and it becomes 2 clips, so it can move separately."

## Verification status — WATCHED
- Downloaded 2026-12-14 with yt-dlp at 480p + English auto-subtitles; inspected full transcripts and extracted frames/contact sheets at the timeline sections. No build made from this.
- Video 1: **"Learn Premiere Pro in 10 minutes - Beginner Tutorial"**, Gavin Herman, 10:36, uploaded 2023-12-29 (Premiere 24.1). Chapters: 0:51 Importing Assets, 1:26 Setting up a Sequence, 2:50 Essential Tools, 6:14 Keyframing, 8:55 Music & Audio.
- Video 2: **"Adobe Premiere Pro Tutorial for Beginners (Complete Guide)"**, Justin Brown - Primal Video, 34:57. Timeline chapters: 1:25 Interface, 3:22 Import, 4:16 Timeline/sequence, 5:50 Navigate timeline, 6:59 In/out points, 9:00 Trim, 10:22 Razor, 11:33 Ripple delete, 15:03 B-roll/overlay, 16:49 Titles, 18:46 Transitions, 22:04 Speed, 26:10 Music/SFX, 27:35 Audio levels/ducking.
- Both are Premiere Pro beginner tutorials. Behaviour below is what they actually show/say, mapped to Cat's editor. Cat's own stated requirements remain authoritative where they differ.

## Cat's stated requirements (authoritative, already in SPEC.md)
- Premiere layout: Sources top-left (Videos/Images/Music/Templates/Library tabs, drag-in imports to correct tab), Properties, Preview with buttons below, timeline bottom, tools at side of timeline (Photoshop-style bar, name after 2s hover), Export + Save Working File top right, navy/purple + vivid orange theme.
- Timeline video channels dark orange, audio dark purple. First-frame thumbnail at start of timeline video clips; audio shown as waveform.
- Linked video+audio move together **horizontally only** — changing video channel does not change audio channel, and vice versa.
- Upper video track composites on top. Dragging above current track creates a new track, **only 1 new channel per drag**; release and move again for another. Track height resize by dragging header edge + Reset Track Size.
- **Overlapping clips not allowed** on a channel; overlap snaps adjacent to the clip/layer below.
- Per-channel lock (nothing can move or enter) + visibility toggle; mute for audio.
- Scroll = timeline left/right; playhead moves with left/right arrows; middle-click drag pans timeline up/down/left/right; Space = play/pause; copy-paste works.
- **Cut: cutting a timeline clip also cuts its linked audio; it becomes 2 clips that can move separately** (Cat 2026-12-14). I.e. each resulting video piece keeps its own linked audio piece; the two resulting pairs are independent of each other.
- Editor horizontal only; editor is editor, Shorts is Shorts. Shorts Scene 2 timeline mirrors Editor. Do not upload zips to Drive unless Cat prompts.

## Timeline anatomy as shown
- Video tracks (V1, V2, V3…) stacked **above**, audio tracks (A1, A2, A3…) **below**, divided by a horizontal line (V1 9:09 "audio tracks below this line, everything above are video tracks"; V2 5:45 video track across top, audio of that clip below it).
- A clip with sound lands as a **linked pair**: video block on a V track + audio block directly under it on an A track, same start/end. Frames show the pair highlighted together when selected, video block carrying thumbnail(s) + clip name, audio block carrying the waveform (V2 6:15, 9:35, 10:45).
- Track headers on the left (V1/V2…, A1/A2… with lock/eye/mute-type toggles). Tools are a narrow vertical bar at the left of the timeline panel (Selection, Track Select, Ripple/Rolling/Rate Stretch, Razor, Pen, Type in V1 2:50–5:00).
- Ruler with timecode across the top of the timeline; vertical **playhead** line spans all tracks; Program/Preview shows the frame at the playhead (V1 1:45 dragging playhead scrubs preview).
- Clips butt end-to-end on a track with a visible edit point; empty space is a **gap** (black in preview). Upper-track clips (B-roll, titles, graphics) sit above the main clip and cover it where they overlap in time, while lower audio keeps playing (V2 15:45, 17:30).
- Sequence settings (resolution/fps) come from the first clip dragged to the timeline; changeable afterwards, which re-crops/scales existing clips (V1 1:30–2:30, V2 4:16–5:45).

## Adding clips
- Drag footage from Project/Sources onto the timeline: creates the sequence if empty, otherwise drops at the position/track under the cursor; next clip dragged beside the previous one snaps to its end for a seamless cut (V1 1:30, 2:30; V2 4:15, 7:00).
- **In/out points before adding:** double-click source opens it in Source Preview; **I** marks in, **O** marks out; dragging from preview then adds only that section (V2 6:59–7:45, repeated for B-roll 15:15 and music 26:30). This matches Cat's Shorts Scene 1 markers / double-click source player.
- Music/SFX drag onto an audio track the same way; it is just another clip — move, trim start/end, fade in/out (V2 26:10–27:00; V1 9:00–10:00 audio below video, ends aligned to video end).
- Titles/text and graphic templates are also timeline clips on upper video tracks: lengthen/shorten, move, fade, double-click to edit (V1 5:00; V2 16:49–18:45).

## Navigation / zoom / playhead
- **Space** plays/pauses; click or drag on the ruler to jump/scrub the playhead (V2 6:30). Left/right arrows step frame by frame (used for keyframes in V1 6:45; Cat already requires arrows = playhead).
- Timeline horizontal zoom: **+ / −** keys (V1 9:05) and the zoom slider/scrollbar under the timeline (V2 6:45). Zooming changes only view scale, never clip timing.
- Track height: **Ctrl +/−** (Windows) grows/shrinks video tracks, **Alt +/−** audio tracks; appearance only (V2 6:00–6:30, on-screen caption). Cat's version: drag header edge + Reset button — keep Cat's, keys optional.
- Panels themselves resize by dragging edges and can be rearranged; workspaces are presets (V2 2:15–3:15). Cat: resizable panels, fixed layout — no workspace system needed.

## Selection and moving
- **Selection tool (V)** is the default: click clip to select, drag to move, drag clip **edges** to trim (below). Linked audio/video select and move as one pair (frames V2 9:35–11:00).
- Marquee: drag a box over multiple clips to select them together; then move/delete as a group (V1 3:45, V2 14:45).
- **Track Select Forward (A)**: click selects everything to the right of the click point on that track/all tracks; hold for Track Select Backward (Shift+A in Premiere). For shifting a whole tail of the edit at once (V1 3:45–4:15). Not yet in Cat's editor — candidate addition.
- Moving a clip into occupied space: Premiere normally blocks/overwrites depending on drop; **Cat's rule wins**: no overlap, snap adjacent after the clip below/before.
- Copy-paste: Ctrl+C / Ctrl+V duplicates clips (also Paste Attributes for effects, V2 31:45). Cat already requires copy-paste.

## Trimming (edge drag) — important, three flavours
1. **Normal trim (red edge cursor):** drag clip start/end edge to shorten/lengthen (limited by source handles). Shortening leaves a **gap**; drag clip back or delete the gap to close it (V2 9:30–10:00; V1 3:00 drag end to playhead).
2. **Ripple trim (yellow edge cursor, hold Ctrl/Cmd while dragging edge):** same edge drag but everything after shifts with it — **no gap left** (V2 10:00–10:15, also used to close an existing gap 11:15).
3. **Rate Stretch (R):** drag clip end to change **speed** instead of duration-in-source: shorter = faster, longer = slower (V1 4:15–4:45). Same result via right-click Speed/Duration % (200% = twice as fast, 50% = half, reverse + optical flow options, V2 22:04).
- **Snapping:** clip edges snap to playhead and to neighbouring clip edges; toggle is the magnet/"Snap in Timeline" button (V1 3:15). Cat's editor should snap edges to playhead + adjacent clips, with the same on/off toggle.
- Waveform is the trimming guide for speech: silence gaps are visible, trim to them (V2 9:00–9:30). Keep Cat's waveform prominent enough for this.

## Cutting (razor) — Cat's latest point
- **Razor tool (C)**: click anywhere on a clip to split it at that point; repeat for multiple cuts. **Ctrl+K** cuts at the playhead without switching tools (V2 10:22–11:30; V1 4:45 razor "make cuts in your footage as you like").
- The cut goes through the **linked pair**: video and its audio split at the same time, producing two independent linked pairs that can be selected, moved, trimmed or deleted separately (visible in V2 10:45 frame: both V and A blocks segmented at the same points). This is exactly Cat's "cuts the audio too, becomes 2 clips, move separately".
- After cutting: Delete removes the piece and **leaves a gap**; **Alt/Option+Delete = ripple delete**, removes it and closes the gap, pulling everything after it left (V2 11:00).
- Clicking a gap selects it (highlighted); **Backspace/Delete removes the gap** and closes the edit up (V1 3:30, V2 gap handling 9:45/11:15).

## Ripple delete shortcuts Q / W (fast trimming)
- **Q = Ripple Trim/Delete Left:** from playhead back to previous cut is removed and gap closed, no pre-cut needed. **W = same to the right**, up to next cut (V2 11:33–12:39). Workflow: play/scrub, Ctrl+K at good points, Q/W to throw away bad takes. Candidate addition for Editor + Shorts Scene 2.
- Text-based editing (transcribe, delete words/pauses, timeline follows) is shown in V2 12:39–15:03 — out of scope unless Cat asks; note only.

## Layering, fades, transitions, effects on timeline
- B-roll/overlay on V2+ covers V1 picture, V1 audio continues underneath; overlay clips trim/cut/move with the same tools (V2 15:03–16:45).
- **Fade handles:** small handle at top corners of every clip; drag inward to set fade-in/out duration (video opacity and audio volume alike), shown as a diagonal line on the clip (V2 18:46–19:45). Candidate addition — simple and very Premiere.
- Transitions (cross dissolve etc.) drag from Effects onto an edit point or clip edge; double-click adjusts duration (V1 6:00, V2 19:45–20:45). Later, only if Cat asks.
- Effects/colour drag onto a clip; selected clip's settings appear in Effect Controls/Properties; delete effect to remove (V1 8:14, V2 23:10). Cat's Properties panel is the equivalent.
- Keyframes: stopwatch toggle per property (scale/position/opacity), keyframe diamonds on the clip/Effect Controls timeline, ease in/out (V1 6:14–8:14). Later, only if Cat asks.
- Audio: right-click Audio Gain (dB) shrinks/grows waveform visibly (V1 10:00); volume line on clip can be dragged; per-clip, bulk, or whole-track (mixer) levels; ducking music under dialogue (V2 27:35–29:58). Cat's audio dB +/− in Properties covers the basics.

## Mapping to Orange Cat Editor / Shorts (implementation notes)
Already matching Cat's spec/builds: V-above/A-below tracks, linked pair, first-frame thumbnail + waveform, upper track on top, drag-in import, source in/out (Shorts markers), playhead + Space + arrows, scroll/pan, lock/eye/mute, no-overlap snap-adjacent, 1 new channel per drag, Properties, transform, export.
Gaps the videos suggest, in likely priority order (build only when Cat says):
1. **Cut splits linked audio too** (Cat confirmed) — razor click and Ctrl+K at playhead; resulting pairs independent; each pair still linked horizontally, channels independent vertically (Cat).
2. **Edge trimming** by dragging clip start/end (with source-handle limits + snap to playhead/neighbours + snap toggle); normal trim leaves gap, Ctrl+edge = ripple trim (no gap).
3. **Delete vs ripple delete:** Delete leaves gap; Alt+Delete closes gap; click gap + Delete closes gap.
4. **Q/W ripple trim to playhead** (left/right to previous/next cut).
5. **Track Select Forward/Backward (A / Shift+A)** and marquee multi-select move/delete.
6. **Fade handles** on clip corners (video + audio).
7. **Rate stretch (R) / Speed-Duration %** on a clip.
8. Timeline zoom +/− keys and fit; track-height keys optional (Cat has drag + reset).
Not assumed from these videos: transitions library, effects library, keyframing UI, text-based editing, Essential Sound/ducking, Remix music tool, workspaces, multi-sequence tabs — only if Cat asks.

## Remaining questions for Cat
- Razor: click-to-cut anywhere, Ctrl+K at playhead, or both (Premiere has both)?
- Ripple behaviours (Ctrl-trim, Alt+Delete, Q/W) wanted now or later?
- Alt-click to select only video or only audio of a linked pair (Premiere unlink behaviour) — wanted, given Cat's channel-independent rule?
- Fade handles on clips wanted?

## V0.05/V0.02 research addendum (2026-12-14, more tutorials/docs)
- Program Monitor zoom: Select Zoom Level menu, Fit default; % refers to sequence frame size; lower zoom shows pasteboard around image for motion/transform; scroll/pan visible area. View zoom never changes export. Double-click image = direct manipulation handles; reduce zoom to see handles outside frame.
- Canvas = sequence Frame Size: Sequence Settings, 1920x1080 horizontal, 1080x1920 vertical; changing reframes, clips may need scale/position review. Keep-existing-settings on mismatch.
- Backing: Premiere void is black; wrench > Transparency Grid = grey/white checker. No arbitrary backing colour in Premiere. Cat wants grey outside (pasteboard) + backing choice: implement Grey pasteboard always, canvas backing Black/Grey/White/Transparency Grid; export backing colour (grid exports black).
- Trim: Selection V edge drag normal (gap), Ripple Edit B edge drag (no gap), Ctrl+edge also ripple in tutorials; Razor C click, Ctrl+K playhead selected/targeted, Ctrl+Shift+K all tracks; Delete gap, Shift+Delete ripple delete (Alt+Backspace variant), Q/W ripple trim to playhead.
- Numeric scrub: drag underlined value L/R, Shift faster, Ctrl finer, click type Enter.
Sources: Adobe Help magnification + Effect Controls scrub; Premiere tutorials search 2026-12-14.
