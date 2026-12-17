# Orange CSP Organiser
Android file explorer for Clip Studio .clip files with canvas thumbnails,
multi-select Move/Paste and Copy/Paste, Favourites directories, Rename (single), and
Delete-to-Trash (warn twice) with Restore. Prominent "+ New Folder"
button in the top bar creates a folder in the current directory.
Package com.orangecat.csporganiser.
Build: ./build.sh (manual aapt2/javac/d8, shared Orange Cat toolchain symlink).
APK only — do not upload to Drive unless Cat asks.
0.03: multi-select updates cells in place (no thumbnail flicker to format
tile); visible Back button with navigation history.
0.04: Copy button becomes Paste (same-folder paste makes "name (1)" copies);
long-press "Open file location" test — opens the file's folder in Android's
built-in file explorer (document-URI directory view, picker fallback).
0.05: .clip/.cmc Open hands the file to Clip Studio Paint (Galaxy/Play
package, content:// provider URI with read+write grant,
image/vnd.clip then octet-stream, VIEW then EDIT). Fixes 0.04
"No app can open this file" (file:// URI was blocked).
0.06: Back kept as-is; ↑ button after Back goes up one folder
(parent), Back then returns to the child folder.
