"""Assemble the Windows portable folder and zip.

Inputs (build/downloads/): python-embed.zip, PySide6-Essentials +
shiboken6 win_amd64 wheels, ffmpeg-win.zip (gyan.dev essentials).
Requires x86_64-w64-mingw32-gcc for the launcher exe.
Output: the delivery zip in the goal files folder. The version
appears only in the zip filename.

V0.15Lite packaging (Cat): ONE zip with Dev/ (Orange Cat Remix
Horizontal + Vertical, orientation labelled; vertical carries
``vertical.json``) and Stable/ (Orange Cat Remix, horizontal only,
orientation NOT labelled, carries ``stable.json``).
"""

import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DOWNLOADS = ROOT / "build" / "downloads"
# One zip, two folders: horizontal + vertical orientations.
# (zip arc prefix, app/folder name, vertical, stable)
BUILDS = (("Dev/Orange Cat Remix Horizontal",
           "Orange Cat Remix Horizontal", False, False),
          ("Dev/Orange Cat Remix Vertical",
           "Orange Cat Remix Vertical", True, False),
          ("Stable/Orange Cat Remix",
           "Orange Cat Remix", False, True))
ZIP_PATH = (Path.home() / "workspace" / "goals"
            / "offline-video-editing-software-for-windows-and-android"
            / "files" / "Orange-Cat-Remix-V0.15Lite-Windows-Portable.zip")


def extract(zip_path: Path, dest: Path):
    dest.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(zip_path) as zf:
        zf.extractall(dest)


def build_one(ARC_PREFIX, APP_NAME, VERTICAL_BUILD, STABLE_BUILD=False):
    DIST = ROOT / "dist" / ARC_PREFIX
    if DIST.exists():
        shutil.rmtree(DIST)
    DIST.mkdir(parents=True)

    # App source (visible code files) + README + meow.
    for name in ("app.py", "gui.py", "montage_core.py", "exclude_core.py",
                 "exclude_maker.py", "mpv_player.py", "theme.py",
                 "launcher.c"):
        shutil.copy2(ROOT / "src" / name, DIST / name)
    shutil.copy2(ROOT / ("README-vertical.md" if VERTICAL_BUILD
                         else "README.md"), DIST / "README.md")
    if VERTICAL_BUILD:
        # Marker that switches the app to the vertical layout.
        (DIST / "vertical.json").write_text(
            '{\n  "vertical": true,\n'
            '  "note": "Phone-format vertical layout. Delete this '
            'file to run the normal wide layout."\n}\n',
            encoding="utf-8")
    if STABLE_BUILD:
        (DIST / "stable.json").write_text(
            '{\n  "stable": true,\n'
            '  "note": "Stable build; orientation not labelled."\n}\n',
            encoding="utf-8")
    (DIST / "assets").mkdir()
    # Built-in meow: Cat's selected clean meow (candidate B).
    shutil.copy2(ROOT / "assets" / "meow-selected.wav",
                 DIST / "assets" / "meow.wav")
    # Software icon: same orange-cat icon as Orange Cat Nip.
    for _icon in ("app-icon.ico", "app-icon.png"):
        shutil.copy2(ROOT / "assets" / _icon, DIST / "assets" / _icon)
    # Library folder for OP/ED exclude clips (Exclude Maker exports).
    library = DIST / "library"
    library.mkdir()
    (library / "README.txt").write_text(
        "Library folder\n"
        "==============\n\n"
        "OP/ED exclude clips made with Exclude Maker are exported here,\n"
        "named like 'Kamen Rider My-Th OP 01.mp4'. When 'Extra checks\n"
        "included' is ticked in Orange Cat Remix, episodes are scanned\n"
        "against these clips and matching OP/ED areas are excluded.\n",
        encoding="utf-8")
    # Exclude Maker secondary app folder (shares runtime/tools/library).
    exclude_dir = DIST / "Exclude Maker"
    exclude_dir.mkdir()
    for name in ("exclude_maker_app.py", "exclude_maker.py",
                 "exclude_core.py", "mpv_player.py", "launcher.c"):
        shutil.copy2(ROOT / "src" / name, exclude_dir / name)
    (DIST / "settings.json").write_text("{}\n", encoding="utf-8")
    (DIST / "presets.json").write_text("{}\n", encoding="utf-8")

    # Bundled Python runtime (embeddable) with site-packages enabled.
    python_dir = DIST / "runtime" / "python"
    extract(DOWNLOADS / "python-embed.zip", python_dir)
    pth_files = list(python_dir.glob("python*._pth"))
    assert pth_files, "embeddable python ._pth not found"
    for pth in pth_files:
        lines = [ln for ln in pth.read_text().splitlines()
                 if ln.strip() not in ("#import site", "import site")]
        lines += ["Lib\\site-packages", "import site"]
        pth.write_text("\n".join(lines) + "\n", encoding="utf-8")

    # PySide6-Essentials + shiboken6 wheels into site-packages.
    site_packages = python_dir / "Lib" / "site-packages"
    site_packages.mkdir(parents=True)
    for wheel in sorted(DOWNLOADS.glob("*.whl")):
        print("wheel:", wheel.name)
        extract(wheel, site_packages)
    # Trim Qt bulk not needed at runtime. The GUI uses only
    # QtCore/QtGui/QtWidgets; keep those DLLs/pyds, the Windows platform
    # plugin, image formats (jpeg thumbnails) and the software-GL fallback.
    pyside = site_packages / "PySide6"
    for junk in (pyside / "translations", pyside / "examples",
                 pyside / "qml", pyside / "resources",
                 pyside / "include", pyside / "typesystems"):
        shutil.rmtree(junk, ignore_errors=True)
    keep_pyd = {"QtCore", "QtGui", "QtWidgets",
                "QtMultimedia", "QtMultimediaWidgets"}
    drop_dll_prefixes = (
        "Qt6Qml", "Qt6Quick", "Qt6Designer", "Qt6Pdf", "Qt6Sql",
        "Qt6Test", "Qt6Help", "Qt6Svg", "Qt6Concurrent",
        "Qt6Xml", "Qt6PrintSupport", "Qt6UiTools",
        "Qt6Labs", "Qt6ShaderTools", "Qt6DBus", "Qt6MultimediaQuick",
        "Qt6Web", "Qt6Charts", "Qt6DataVisualization", "Qt6Positioning",
        "Qt6Sensors", "Qt6Serial", "Qt6Bluetooth", "Qt6Nfc",
        "Qt6RemoteObjects", "Qt6Scxml", "Qt6StateMachine", "Qt6TextToSpeech",
        "Qt6VirtualKeyboard", "Qt6Wayland", "Qt6SpatialAudio",
    )
    removed = 0
    for path in list(pyside.iterdir()):
        if not path.is_file():
            continue
        drop = False
        if path.suffix == ".pyd":
            drop = path.name.split(".")[0] not in keep_pyd
        elif path.suffix == ".dll":
            drop = path.name.startswith(drop_dll_prefixes)
        elif path.suffix == ".exe":
            drop = True
        if drop:
            removed += path.stat().st_size
            path.unlink()
    plugins = pyside / "plugins"
    if plugins.is_dir():
        for sub in plugins.iterdir():
            if sub.is_dir() and sub.name not in (
                    "platforms", "imageformats", "styles", "iconengines",
                    "multimedia"):
                removed += sum(p.stat().st_size for p in sub.rglob("*")
                               if p.is_file())
                shutil.rmtree(sub, ignore_errors=True)
    metatypes = pyside / "metatypes"
    if metatypes.is_dir():
        for meta in metatypes.iterdir():
            if not any(k in meta.name for k in
                       ("qt6core", "qt6gui", "qt6widgets",
                        "qt6multimedia")):
                removed += meta.stat().st_size
                meta.unlink()
    win_plugin = plugins / "multimedia" / "windowsmediaplugin.dll"
    if win_plugin.is_file():
        removed += win_plugin.stat().st_size
        win_plugin.unlink()
    print(f"pruned unused Qt files: {removed / 1e6:.0f} MB")

    # Bundled ffmpeg/ffprobe (Windows static essentials build).
    tools_dir = DIST / "tools"
    tools_dir.mkdir()
    licenses_dir = DIST / "licenses"
    licenses_dir.mkdir()
    with zipfile.ZipFile(DOWNLOADS / "ffmpeg-win.zip") as zf:
        for name in zf.namelist():
            base = Path(name).name
            if base in ("ffmpeg.exe", "ffprobe.exe"):
                (tools_dir / base).write_bytes(zf.read(name))
            elif base == "LICENSE":
                (licenses_dir / "FFmpeg-LICENSE.txt").write_bytes(zf.read(name))

    # Bundled libmpv (official mpv-player-windows libmpv build,
    # shinchiro; mpv-dev-x86_64-20261108-git-55d3feb45c.7z, MD5
    # verified against SourceForge). Editor preview playback engine:
    # embedded via wid with hardware decoding, original file direct.
    mpv_dll = ROOT / "build" / "mpv-win" / "libmpv-2.dll"
    assert mpv_dll.is_file(), "libmpv-2.dll missing (build/mpv-win/)"
    shutil.copy2(mpv_dll, tools_dir / "libmpv-2.dll")
    for src_name, dest_name in (
            ("mpv-LICENSE.txt", "mpv-LICENSE-GPL-2.0.txt"),
            ("mpv-Copyright.txt", "mpv-Copyright.txt")):
        src = DOWNLOADS / src_name
        if src.is_file():
            shutil.copy2(src, licenses_dir / dest_name)

    # Licence texts for Python / PySide6 / shiboken6 where present.
    for src, dest_name in (
        (python_dir / "LICENSE.txt", "Python-LICENSE.txt"),
    ):
        if src.is_file():
            shutil.copy2(src, licenses_dir / dest_name)
    for dist_info in site_packages.glob("*.dist-info"):
        for licence in dist_info.glob("licenses/*"):
            if licence.is_file():
                shutil.copy2(licence, licenses_dir /
                             f"{dist_info.name.split('-')[0]}-{licence.name}")

    # Native launcher exe (cross-compiled, GUI subsystem, static).
    zig = ROOT / "build" / "tools" / "zig" / "zig"
    gcc = shutil.which("x86_64-w64-mingw32-gcc")
    if not zig.is_file() and not gcc:
        sys.exit("No Windows cross-compiler found (zig or mingw-w64)")

    def compile_launcher(exe_path, defines=(), icon_ref="assets/app-icon.ico"):
        rc = exe_path.parent / "app.rc"
        rc.write_text(f'1 ICON "{icon_ref}"\n', encoding="utf-8")
        if zig.is_file():
            cmd = [str(zig), "cc", "-target", "x86_64-windows-gnu", "-O2",
                   "-municode", "-Wl,--subsystem,windows",
                   *[f"-D{d}" for d in defines],
                   "-o", str(exe_path), str(ROOT / "src" / "launcher.c"),
                   str(rc)]
        else:
            cmd = [gcc, "-O2", "-mwindows", "-municode", "-static",
                   *[f"-D{d}" for d in defines],
                   "-o", str(exe_path), str(ROOT / "src" / "launcher.c"),
                   str(rc)]
        subprocess.run(cmd, check=True, cwd=exe_path.parent)
        rc.unlink(missing_ok=True)
        print("launcher:", exe_path, exe_path.stat().st_size, "bytes")
        exe_path.with_suffix(".pdb").unlink(missing_ok=True)

    title_define = f'APP_TITLE=L"{APP_NAME}"' 
    compile_launcher(DIST / f"{APP_NAME}.exe", defines=(title_define,))
    compile_launcher(DIST / "Exclude Maker" / "Exclude Maker.exe",
                     defines=("EXCLUDE_MAKER",),
                     icon_ref="../assets/app-icon.ico")
    lgpl = DOWNLOADS / "LGPL-3.0.txt"
    if lgpl.is_file():
        shutil.copy2(lgpl, licenses_dir / "Qt-PySide6-LGPL-3.0.txt")

    total = sum(p.stat().st_size for p in DIST.rglob("*") if p.is_file())
    print(f"{APP_NAME}: portable folder {total / 1e6:.1f} MB")
    return (ARC_PREFIX, DIST)


def main():
    dists = [build_one(arc, app_name, vertical, stable)
             for arc, app_name, vertical, stable in BUILDS]
    # One zip with both orientation folders inside (folder names
    # carry no version; version only in the zip filename).
    ZIP_PATH.parent.mkdir(parents=True, exist_ok=True)
    if ZIP_PATH.exists():
        ZIP_PATH.unlink()
    with zipfile.ZipFile(ZIP_PATH, "w", zipfile.ZIP_DEFLATED,
                         compresslevel=6) as zf:
        for arc, dist in dists:
            for path in sorted(dist.rglob("*")):
                if path.is_file():
                    zf.write(path, Path(arc) /
                             path.relative_to(dist))
    print(f"zip: {ZIP_PATH} ({ZIP_PATH.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
