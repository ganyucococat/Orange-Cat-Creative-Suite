# Transform reference — Orange Cat Editor

Source given by Cat 2026-12-14: https://www.youtube.com/watch?v=f6UkJrfe5ww
Cat: "Watch this video regarding how I wan the transform to work" / "download it and watch"

## Verification status — WATCHED
- Downloaded 2026-12-14 with yt-dlp (480p MP4, 125s, 4.1 MB) + English auto-subtitles; inspected transcript and extracted frames/contact sheets.
- Video: **"Free Transform & Rotate - Explained & Demonstrated [Photoshop Tutorial for Beginners]"**, channel **Photoshop Apprentice**, uploaded 2024-03-04. Chapters: 0:09 Free Transform, 1:14 Rotate.
- It is Photoshop Free Transform on a blue rectangle layer. Behaviour below is what the video actually shows/says, mapped to Cat's editor. Cat's own stated requirements remain authoritative where they differ/add (double-click entry, Spacebar exit, Properties fields).

## Cat's stated requirements (authoritative)
- Double-clicking the layer in the timeline OR in the preview window lets you resize the image/video with transform tools.
- Enter or Spacebar exits transform. (Outside transform, Spacebar = play/pause.)
- Timeline video/image Properties: Name/rename (separate from base copy in Sources), Opacity, Resize X/Y %, Rotation. Resize and rotation also controllable via transformation in the preview window.
- Reset to default button in Properties.
- Audio Properties: dB + / - options (not transform).
- Editor horizontal only; editor is editor, Shorts is Shorts. Do not upload zips to Drive unless Cat prompts.

## What the video shows (actual transform behaviour)

### Entering / exiting
- 0:11–0:21 Entry in Photoshop: Edit menu > Free Transform, or **Ctrl+T (PC) / Cmd+T (Mac)**. For our editor keep Cat's double-click entry and also add Ctrl+T on selected timeline layer (same mode).
- 0:22–0:25 On entry, multiple little square handles appear around the object: bounding box with 8 handles (4 corners + 4 side midpoints), thin outline, centre anchor point.
- 1:36–1:42 Confirm: click confirm (✓) in the options bar **or press Enter** to apply. Our editor: Enter commits/exits (Cat), Spacebar also exits/commits (Cat; must not toggle playback on that press). Add a ✓ confirm affordance if an options/properties bar is shown. Esc-cancel is standard Photoshop but NOT shown in video — keep as cancel/revert, flag to Cat.

### Resize / scale
- 0:25–0:32 Click and drag the square handles to adjust size. **By default the ratio is fixed (proportional)** — dragging a corner scales X and Y together.
- Live size readout next to cursor while dragging (frame ~0:24 shows `W: 499 px / H: 499 px` tooltip).
- 0:32–0:42 Size can also be adjusted in detail in the Free Transform **options bar** (frame ~0:36: X, Y position px; W %, H %; chain-link = fixed ratio; angle; H/V skew fields; Interpolation). Deselecting the fixed-ratio/chain link lets you adjust without keeping ratio — i.e. free X/Y.
- 0:42–0:48 **Holding Shift while dragging also adjusts without keeping ratio fixed** (Shift inverts the default: proportional → free X/Y).
- 0:48–0:54 **Holding Alt (Option) makes transform start from the centre of the object** — scale symmetrically from centre/anchor instead of opposite edge fixed.
- 0:54–1:00 **Shift+Alt together** = free-ratio + from-centre combined ("transform like a crazy" in narration; frames show skewed/free distortion of rectangle).
- Side handles scale one dimension; with ratio fixed they still keep proportion in Photoshop unless Shift/chain off. Our Properties Resize X/Y % must stay in sync: corner drag proportional updates X=Y; Shift-drag / chain-off updates X and Y independently.

### Anchor point
- 1:01–1:10 **Hold Alt and drag the anchor point directly** to move it; subsequent scale/rotate pivots around the moved anchor. So anchor IS draggable in the reference — implement draggable centre anchor (Alt-drag, and plain drag on anchor crosshair is acceptable), Reset restores centre.

### Right-click menu / flip
- 1:10–1:16 Right-click during Free Transform to try a different **flip**. Frame ~1:12 menu actually lists: Scale, Rotate, Skew, Distort, Perspective, Warp (+ warp splits/guides), Rotate 180°, Rotate 90° Clockwise, Rotate 90° Counter Clockwise, **Flip Horizontal, Flip Vertical** (Flip Horizontal highlighted).
- Narration only demonstrates flip; skew/distort/perspective/warp are visible in menu but not taught. For our editor: implement right-click in transform with at least Flip Horizontal / Flip Vertical + Rotate 90° CW/CCW / 180°. Skew/Distort/Perspective/Warp: do not build unless Cat asks (menu presence alone is not a request).

### Rotate
- 1:17–1:27 Put mouse on/just outside any corner, rotation icon/cursor appears; click and drag to rotate around anchor/centre.
- 1:27–1:34 **Hold Shift while rotating = rotate 15° at a time** (snap increments).
- Rotation value synced to options-bar angle field / our Properties Rotation.

### General
- 1:43–1:48 Free Transform can be applied to all types of layers. For us: video and image timeline layers (not audio; audio gets dB).
- Transform is non-destructive session: adjust repeatedly, then confirm once. One session = one undo step.

## Mapping to Orange Cat Editor implementation
- Enter: double-click timeline clip or layer in Preview (Cat), or Ctrl+T with clip selected. Bounding box + 8 small square handles + centre anchor over layer in Preview, theme orange/white, handles usable even if layer extends past frame.
- Drag inside box = move. Corner drag = proportional resize (default). Shift+corner = free X/Y. Side drag = one dimension (proportional unless Shift / ratio-unlocked). Alt+drag handle = scale from centre/anchor. Shift+Alt = free + from centre.
- Properties: Resize X %, Y %, Rotation °, Opacity, Name, Reset; add ratio-lock (chain) toggle mirroring options bar, default ON. Typing values updates box; dragging updates fields + live W/H (or X%/Y%) tooltip at cursor.
- Rotate cursor just outside corners; drag rotates about anchor; Shift snaps 15°.
- Alt-drag anchor (or drag anchor crosshair) moves pivot; Reset = X/Y 100%, rotation 0°, opacity 100%, centred, anchor centre, no flip.
- Right-click in transform: Flip Horizontal, Flip Vertical, Rotate 90° CW, Rotate 90° CCW, Rotate 180°.
- Exit/commit: Enter, Spacebar (Cat), or ✓. Locked channel: no transform. Hidden channel: no transform until visible. Timeline instance only, never Sources base. Export must match preview transform.
- Smooth preview required (current ~2fps bug); dragging must update interactively from cached frame, not full re-decode per move.

## Resolved / remaining questions
- RESOLVED by video: corner proportional by default, Shift = free; Alt = from centre; anchor draggable (Alt-drag); Shift-rotate snaps 15°; right-click flip exists.
- Remaining for Cat: Esc cancel vs keep; skew/distort/perspective/warp wanted or not; touch pinch scale/rotate.
