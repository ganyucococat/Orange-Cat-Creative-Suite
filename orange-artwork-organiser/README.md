# Orange Artwork Organiser
Android artwork directory app: project folders + references to artwork files
in place (no copies saved in the app). Big thumbnail cards (.clip
CanvasPreview, .psd embedded thumbnail/composite, images) with progress bar
under the thumbnail, name, Open/Notes/Progress/☰ buttons (folders Enter/☰),
thumbnail-size slider, ghost drag to rearrange (drag onto a folder to move
in), Drive-style sorting, Urgent / Awaiting Review virtual views
(Box > Urgent), rich-text notes and Art/Animation/Custom progress checklists
with saved templates, all tied to the entry wherever it moves. Delete
removes the directory entry only. .clip/.psd open in Clip Studio Paint
(content:// read+write, image/vnd.clip, Galaxy/Play CSP packages); images
ask Open in CSP or Open with. Add/Relink explorer follows CSP Organiser
(sidebar, Back/up, sort, grid/list, multi-select, favourites).
Home-screen widget (☰ → Widget): configurable tabbed widgets, 4x4
resizable, item cards with Open/Notes/Progress; move between tabs via the
item Move button then tapping the target tab (RemoteViews cannot
true-drag). Package com.orangecat.artworkorganiser. Build: ./build.sh
