# New editor (Premiere layout)
Top left sources/footage tabs Videos,Images,Music,Templates,Library. Drag video/music/image import into correct tabs. Templates later. Library smaller tabs PNGtuber,Image,Music, more later.
Timeline Premiere video+audio, linked video/audio moving, upper tracks on top, drag on top makes new track, track height resize drag edge, reset button same size. Bottom left tools bar select/drag, cut, more later. Copy paste.
Properties window blank first.
Preview format/encoding/buttons below as so far. Color scheme as so far.
Top right export and save working file.
Exe opens straight to editor.
Two instances: Short Editor and Vtuber Editor.
Editors horizontal only until later (no vertical builds).
Keep both as editor until Cat tells split.
Bug: drag and drop not working (Windows test).
Sources display thumbnails, right scrollbar, below slider adjust thumbnail size.
Bug Add to Timeline does not work; drag-drop to timeline wanted.
Properties split upper/lower; upper preview selected source mini player/image/music. Remove Add to Timeline.
Library/sources thumbnail grid name below, grid adjusts window+thumbnail size. Panels resizable by edge.
Video tracks dark orange, audio dark purple. Tools side of timeline not top.
Tools side bar like reference, tool name after 2s hover.
Scroll timeline left/right; playhead left/right arrows.
V0.02 delivered 2026-12-14: horizontal only, drag-drop import + thumbnail-to-timeline, thumbnail grid/slider/scrollbar, no Add button, Properties upper source mini player, resizable panels, dark orange/purple tracks, side tools 2s hover, scroll L/R, arrows. QtMultimedia now bundled (was missing V0.01).
Split editor from shorts now; moving forward editor is editor.
Do not upload zip files to Drive unless prompted.
Timeline clip start first frame thumbnail preview.
Linked horizontal only, channels don't change vertically.
Bug Source Preview play does not work.
Audio waveform; main preview ~2fps bug, need smooth libmpv.
Double-click layer/preview transform resize; Enter/Space exit.
Space play; overlapping clips not allowed same track.
Overlap snap to layer below (adjacent end).
Per channel lock+visibility toggle, mute audio.
Bug drag video up creates many empty tracks.
Create only 1 new channel per drag; release+move again another.
Middle-click drag pan timeline.
Source properties: name textbox rename, replace footage, open footage folder (remove Android).
Timeline video/image properties name separate sources, opacity, resize X/Y%, rotation, transform preview too.
Reset default in properties.
Audio dB +/-. Reference https://www.youtube.com/watch?v=f6UkJrfe5ww
V0.03 built 2026-12-14: Editor only horizontal (Shorts split out), first-frame clip thumb, waveform, linked horizontal only, overlap snap, lock/visibility/mute, 1 new channel/drag, middle pan, source/timeline properties, audio dB, libmpv Preview+Source Preview, Free Transform per actual reference video (proportional default, Shift free, Alt centre, anchor drag, right-click flip/rotate, Ctrl+T, Enter/Space exit, Esc cancel). No Drive zip.
V0.04 built 2026-12-14: no feature changes, regression tests ALL OK, chat dl only.
Cut clip cuts audio too 2 clips move separately.
Refs https://youtu.be/oUlpbue-Gw0 https://youtu.be/h6oxKf7m3OM
Timeline refs editor+shorts scene2.
Rotation value drag L/R adjust degrees, similarly numeric fields.
Overlap preview/render top channel on top composition.
Premiere drag/drop timeline, clip behaviour, tools, preview compositing, excluding properties.
Keep double-click transform, preview trigger Premiere style.

V0.05 built: Premiere trim/ripple/razor/QW, canvas H/V top, grey pasteboard, backing/grid, preview zoom, scrub numeric, composite preview, undo/redo 15. Chat only.
Bug many black command prompt windows.
Bug V0.05 many black ffmpeg command windows, playback no audio -> V0.06 CREATE_NO_WINDOW everywhere, mpv mute/volume after load.
