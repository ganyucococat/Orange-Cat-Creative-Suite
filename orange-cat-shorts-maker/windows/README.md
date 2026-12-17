# Orange Cat Shorts 0.04Stable — Windows Portable

Windows PC version of Orange Cat Shorts (Android 0.02). No installer:
extract the whole folder and run **Orange Cat Shorts.exe**.
Windows SmartScreen may warn because the exe is unsigned — choose
"More info" → "Run anyway" if you trust this copy.

## Flow
1. **Select Files** → explorer (sidebar: Favourites / Downloads / Documents /
   Images / Audio / Videos / Home / drives; breadcrumb path; ⋮ adds the
   current folder to Favourites; grid or detail list; sort date/name/size;
   video files only; tick to mass-select; double-click previews with OK).
2. **Add to Queue / Next** → queue (larger rows with start thumbnail, drag
   to reorder over multiple rows, right-click removes, double-click previews).
3. Per video: **Trim** (front/back markers, waveform, Space / arrows /
   [ ] hotkeys) → **Pick a frame** (play controls, stop frame auto-picked,
   trimmed range only; Skip queues trim-only with a warning) →
   **Thumbnail editor** (screenshot is the (Base Layer), replaced per video;
   add Text / Image / Solids — square/rectangle, circle, straight arrow,
   curve arrow left/right; drag + corner-scale; opacity, outline, glow,
   shadow; layers eye/reorder/delete; template window at the bottom of the
   right layers area: dropdown Apply, Save Template always save-as with a
   name, ⚙ manage delete/reorder/sort/rename). **Queue** moves to next video.
   Back goes to the previous step. Ctrl+Z undo, 10 steps per screen.
4. Final review list (double-click = trimmed preview) → **Render**.
   Output: trimmed video with the thumbnail composite as the exact first
   frame (skipped = trim only). Never overwrites (`name.mp4`, `name 01.mp4`…).
   Default output folder: Videos\Orange Cat Shorts (changeable in review).

Settings, favourites and templates live in `data\` beside the exe
(portable; falls back to %APPDATA% if the folder is read-only).

Bundled: Python 3.12 embeddable, PySide6 6.8.1 (QtMultimedia),
FFmpeg (gyan.dev essentials). Licenses in `licenses\`.
Rebuild: `python3 build_portable.py` (downloads cached in `build/downloads`).
