# Orange Artwork Organiser — feedback queue

## 0.01 built 2026-12-17 (APK only, Drive explicitly cancelled by Cat)
- Spec (Cat): front grid of ongoing artwork thumbnails + hamburger + size slider;
  top Add Artwork / Create Project Folder / Manage Projects; project folders in
  the grid, enter to see collection, breadcrumb Box > Project > … (nested ok);
  create asks name; rename folders via hamburger; Add opens inbuilt explorer,
  CSP/PSD/JPG/PNG/other images, added items appear in grid; drag-drop rearrange;
  PSD/CSP/image canvas thumbnails; Drive-style sorting; grid display, name +
  hamburger below thumbnail; directory only (no files saved in app); hamburger
  rename; tap file = notes (to-do/progress coming soon, shown greyed);
  notes follow wherever moved in app; hamburger Delete = directory only, not
  actual file; double-tap file opens CSP, double-tap folder enters.
- Built as specced. Directory metadata (folders/entries/notes/order) in internal
  artwork-organiser.json; artwork files referenced by path, never copied.
  Re-adding an existing file moves its entry (notes kept). Missing file shows ?,
  hamburger Locate file re-points the entry (notes kept).
  Drag: long-press then drag to rearrange (switches sort to Manual); hold over a
  folder ~0.65s and release to move into it; hamburger Move to… also there.
  Folder thumbnail = first artwork inside + 📁 count badge; 📝 badge = has notes.
  .clip thumb = CanvasPreview PNG (same as CSP Organiser); .psd = resource 1036
  JPEG (BGR swapped), fallback composite decode (8-bit RGB/grey raw/PackBits);
  verified resource present in PSD_Sample.psd. Open via own content provider
  (read+write grant), .clip targeted at CSP package if installed, else chooser.
  Needs All Files Access.
- NOT device-verified: drag feel/dwell-move, double-tap vs tap-notes timing,
  CSP actually opening the .clip (package name/grant), PSD thumb colours,
  slider/grid on phone + tablet.
- Awaiting Cat device test. No Drive, no repo (no instruction).

## 0.02 built 2026-12-18 (APK only, no Drive, no repo)
- Cat: "Build that feature into the art organiser as well" — the CSP
  Organiser 0.04 "Open file location" test feature, same implementation:
  tries ACTION_VIEW on the external-storage document URI of the file's
  parent folder (DocumentsUI/Files/My Files directory view), then
  file:// resource/folder, then system document picker
  (ACTION_OPEN_DOCUMENT + EXTRA_INITIAL_URI) at the file, then toasts
  the path. No public API highlights the file itself, so it opens its
  folder. Manifest <queries> intents added (same as CSP Organiser) so
  resolveActivity can see the built-in handlers.
- Entry points: artwork ☰ menu "Open file location"; purple button in
  the tap-file notes preview (notes saved first); long-press a file or
  folder in the inbuilt Add/Locate explorer. Long-press on the main
  grid stays drag-to-rearrange (not hijacked). Project folders are
  directory-only, so no location option for them.
- vc2/0.02, same package/cert, updates in place over 0.01; title now
  shows 0.02. sha256 0fa97f2e…
- NOT device-verified: whether Open file location lands in the right
  folder in Samsung My Files / Android Files and which fallback fires
  (same open test as CSP Organiser 0.04), plus all 0.01 items.

## 0.03 built 2026-12-18 (APK only, no Drive, no repo)
- Cat's full spec: breadcrumb ~100% bigger (30sp); main cards like PNG
  Camera Model Editor (big thumbnail, progress bar directly under it,
  name, Open/Notes/Progress/☰ buttons; folders Enter/☰ only); status
  word under buttons; "⚠ Unlinked" under thumbnail if file missing;
  top-right Urgent + Awaiting Review buttons opening Box > Urgent /
  Box > Awaiting Review virtual views (items stay in original place,
  both statuses allowed, folders can be marked too).
- Ghost drag (lifted semi-transparent copy + placeholder gap, others
  shift) on main grid/list, checklist, template list, widget list, tab
  list, tab contents; drag onto folder (hold ~0.65s) moves in;
  right-click (mouse secondary) = same menu as ☰. Menu: Open, Notes,
  Progress, Duplicate (copies actual file in original location +
  entry with notes/progress/status), Relink (explorer, keeps
  notes/progress/status), Rename, Move to…, Open file location,
  Widget (choose widget+tab, ✓ toggles), Urgent/Awaiting toggles,
  Delete (directory only, also removed from widget tabs).
- Notes screen: back top-left, thumbnail top, rich text (bold, italic,
  underline, font size, highlight, text colour, bullets), auto-save;
  formatting persisted (HTML + exact span JSON), plain notes migrate.
- Progress: Art / Animation / Custom + saved templates picker;
  checklist tick = strikethrough, add/edit items, per-item ☰
  Delete/Duplicate/Rename, ghost sort; ⚙ save current checklist as
  named template (ticked state excluded), change/clear; templates
  ghost-sort/rename/duplicate/delete; applying over ticked progress
  asks first. Progress bar = % ticked (0 if none).
- Open: .clip/.psd straight into CSP (CSP Organiser 0.05 fix synced:
  content:// read+write, image/vnd.clip, galaxystore+googleplay+plain
  packages, <queries>, VIEW/EDIT candidates); images ask Open in CSP
  or Open with….
- Explorer (Add/Relink) follows CSP Organiser 1:1 as applicable:
  sidebar/tabs (Recent/Clip Studio/Favourites/Documents/Downloads/
  Internal storage), ← Back + ↑, sort, grid/list, multi-select with
  in-place selection (no flicker), Select All/Clear, + New Folder,
  ⋮ menu, long-press preview/folder menu, favourites. Image/CSP/PSD
  only for Add. (CSP's Move/Copy/Rename/Delete/Trash real-file ops
  not applicable to a picker, not included.)
- Widget: ☰ → Widget (single entry). Add widget, rows Rename / Add
  to screen / Duplicate / Delete / Edit, ghost sort. Edit: tabs
  add/rename/duplicate/delete/ghost-sort + special Urgent and
  Awaiting Review tabs; tap tab to sort/remove its items (removing
  from tab only). Home-screen widget 4x4 default, resizable,
  browser-like tabs, item cards (thumbnail, progress bar, name,
  Open/Notes/Progress/Move, status/unlink); Notes/Progress open in
  app, Back returns to home screen; Open as in app; no adding files
  from widget. HONEST LIMIT: RemoteViews cannot true-drag between
  tabs — implemented Move button on item, then tap target tab.
- New launcher icon from Cat's 1000x1000 artwork, all densities +
  adaptive. Data migration: existing entries/folders/notes/order
  preserved (new fields default empty). vc3/0.03, same package/cert
  2ec705bb… as 0.02 (updates in place), 230,672 bytes,
  sha256 3fd4485b…
- NOT device-verified: everything above on Cat's tablet/phone —
  ghost drag feel, right-click, rich notes rendering/autosave,
  CSP opening .clip/.psd + image ask, widget placement/tabs/Move,
  pin-widget prompt, explorer parity, icon masking.
