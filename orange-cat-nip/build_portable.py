"""Assemble the Video Trimmer Windows portable folder and zip.

Inputs (shared with Episode to Montage): build/downloads/ in the
episode-to-montage project — python-embed.zip, PySide6-Essentials +
shiboken6 win_amd64 wheels, ffmpeg-win.zip (gyan.dev essentials), and
the zig cross-compiler in build/tools/zig.
Output: dist/Video Trimmer/ and the delivery zip in the goal files
folder. The version appears only in the zip filename.

V0.13Stable packaging (Cat): ONE zip containing
  Dev/Video Trimmer Horizontal/   (dev build, horizontal)
  Dev/Video Trimmer Vertical/     (dev build, vertical layout,
                                   vertical.json marker)
  Stable/Video Trimmer/           (stable build, horizontal only,
                                   NOT labelled horizontal)
Same code/features in all three; every exe carries the orange
cat icon (assets/app-icon.ico, same artwork as the Android APK
launcher icon) embedded via a Windows resource (.rc).
"""

import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SHARED = Path.home() / "workspace" / "episode-to-montage"
DOWNLOADS = SHARED / "build" / "downloads"
# One zip: Dev (horizontal + vertical) and Stable (horizontal
# only, folder/exe simply "Video Trimmer" — no orientation label).
# (zip prefix, folder/exe name, vertical layout?)
BUILDS = (("Dev", "Orange Cat Nip Horizontal", False),
          ("Dev", "Orange Cat Nip Vertical", True),
          ("Stable", "Orange Cat Nip", False))
ZIP_NAME = "Orange-Cat-Nip-V0.14Stable-Windows-Portable.zip"
ZIP_PATH = (Path.home() / "workspace" / "goals"
            / "offline-video-editing-software-for-windows-and-android"
            / "files" / ZIP_NAME)


def extract(zip_path: Path, dest: Path):
    dest.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(zip_path) as zf:
        zf.extractall(dest)


def build_one(PREFIX, APP_NAME, VERTICAL_BUILD):
    DIST = ROOT / "dist" / PREFIX / APP_NAME
    if DIST.exists():
        shutil.rmtree(DIST)
    DIST.mkdir(parents=True)

    # App source (visible code files) + README + meow.
    for name in ("app.py", "gui.py", "trimmer_core.py", "theme.py",
                 "preview.py", "mpv_player.py", "launcher.c"):
        shutil.copy2(ROOT / "src" / name, DIST / name)
    readme = (ROOT / ("README-vertical.md" if VERTICAL_BUILD
                      else "README.md")).read_text(encoding="utf-8")
    # Name this folder's own exe (Stable is plain "Video Trimmer").
    readme = readme.replace("Video Trimmer Horizontal", APP_NAME).replace("Video Trimmer Vertical", APP_NAME).replace("# Video Trimmer", "# Orange Cat Nip").replace("version of Video Trimmer", "version of Orange Cat Nip")
    (DIST / "README.md").write_text(readme, encoding="utf-8")
    if VERTICAL_BUILD:
        # Marker that switches gui.py to the vertical layout.
        (DIST / "vertical.json").write_text(
            '{\n  "vertical": true,\n'
            '  "note": "Phone-format vertical layout. Delete this '
            'file to run the normal wide layout."\n}\n',
            encoding="utf-8")
    (DIST / "assets").mkdir()
    # Built-in meow: Cat's selected clean meow (candidate B).
    shutil.copy2(ROOT / "assets" / "meow-selected.wav",
                 DIST / "assets" / "meow.wav")
    # Orange cat icon, same artwork as the Android APK launcher.
    shutil.copy2(ROOT / "assets" / "app-icon.ico",
                 DIST / "assets" / "app-icon.ico")
    shutil.copy2(ROOT / "assets" / "app-icon.png",
                 DIST / "assets" / "app-icon.png")
    # Windows resource embedding that icon into the exe.
    (DIST / "launcher.rc").write_text(
        '1 ICON "assets/app-icon.ico"\n', encoding="utf-8")
    (DIST / "settings.json").write_text("{}\n", encoding="utf-8")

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
    # QtCore/QtGui/QtWidgets; keep those DLLs/pyds, the Windows
    # platform plugin, image formats and the software-GL fallback.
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
        "Qt6RemoteObjects", "Qt6Scxml", "Qt6StateMachine",
        "Qt6TextToSpeech", "Qt6VirtualKeyboard", "Qt6Wayland",
        "Qt6SpatialAudio",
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
                       ("qt6core", "qt6gui", "qt6widgets", "qt6multimedia")):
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
                (licenses_dir / "FFmpeg-LICENSE.txt").write_bytes(
                    zf.read(name))

    # Bundled libmpv (official mpv-player-windows build, shared with
    # Episode to Montage): smooth Manual Trim / two-startings preview.
    mpv_dll = SHARED / "build" / "mpv-win" / "libmpv-2.dll"
    assert mpv_dll.is_file(), "libmpv-2.dll missing (episode-to-montage/build/mpv-win/)"
    shutil.copy2(mpv_dll, tools_dir / "libmpv-2.dll")
    for src_name, dest_name in (
            ("mpv-LICENSE.txt", "mpv-LICENSE-GPL-2.0.txt"),
            ("mpv-Copyright.txt", "mpv-Copyright.txt")):
        src = DOWNLOADS / src_name
        if src.is_file():
            shutil.copy2(src, licenses_dir / dest_name)

    # Licence texts for Python / PySide6 / shiboken6 where present.
    src = python_dir / "LICENSE.txt"
    if src.is_file():
        shutil.copy2(src, licenses_dir / "Python-LICENSE.txt")
    for dist_info in site_packages.glob("*.dist-info"):
        for licence in dist_info.glob("licenses/*"):
            if licence.is_file():
                shutil.copy2(licence, licenses_dir /
                             f"{dist_info.name.split('-')[0]}-{licence.name}")
    lgpl = DOWNLOADS / "LGPL-3.0.txt"
    if lgpl.is_file():
        shutil.copy2(lgpl, licenses_dir / "Qt-PySide6-LGPL-3.0.txt")

    # Native launcher exe (cross-compiled, GUI subsystem, static).
    zig = SHARED / "build" / "tools" / "zig" / "zig"
    gcc = shutil.which("x86_64-w64-mingw32-gcc")
    if not zig.is_file() and not gcc:
        sys.exit("No Windows cross-compiler found (zig or mingw-w64)")
    exe_path = DIST / f"{APP_NAME}.exe"
    rc_path = DIST / "launcher.rc"
    if zig.is_file():
        cmd = [str(zig), "cc", "-target", "x86_64-windows-gnu", "-O2",
               "-municode", "-Wl,--subsystem,windows",
               "-o", str(exe_path), str(ROOT / "src" / "launcher.c"),
               str(rc_path)]
    else:
        windres = shutil.which("x86_64-w64-mingw32-windres")
        assert windres, "mingw windres needed to embed the exe icon"
        res_obj = DIST / "launcher-res.o"
        subprocess.run([windres, str(rc_path), "-O", "coff",
                        "-o", str(res_obj)], check=True, cwd=DIST)
        cmd = [gcc, "-O2", "-mwindows", "-municode", "-static",
               "-o", str(exe_path), str(ROOT / "src" / "launcher.c"),
               str(res_obj)]
    subprocess.run(cmd, check=True, cwd=DIST)
    # Verify the orange cat icon really is embedded in the exe.
    exe_bytes = exe_path.read_bytes()
    assert b".rsrc" in exe_bytes and exe_bytes.count(b"\x89PNG") >= 5, \
        f"icon resource missing from {exe_path}"
    print(f"icon embedded: {exe_path.name} "
          f"({exe_bytes.count(bytes([0x89]) + b'PNG')} icon images)")
    print("launcher:", exe_path, exe_path.stat().st_size, "bytes")
    exe_path.with_suffix(".pdb").unlink(missing_ok=True)

    total = sum(p.stat().st_size for p in DIST.rglob("*") if p.is_file())
    print(f"{PREFIX}/{APP_NAME}: portable folder {total / 1e6:.1f} MB")
    return DIST


def main():
    dists = [build_one(prefix, app_name, vertical)
             for prefix, app_name, vertical in BUILDS]
    # One zip: Dev/ (horizontal + vertical) and Stable/ (the
    # horizontal build as plain "Video Trimmer"). Folder names
    # carry no version; version only in the zip filename.
    ZIP_PATH.parent.mkdir(parents=True, exist_ok=True)
    if ZIP_PATH.exists():
        ZIP_PATH.unlink()
    with zipfile.ZipFile(ZIP_PATH, "w", zipfile.ZIP_DEFLATED,
                         compresslevel=6) as zf:
        for dist in dists:
            for path in sorted(dist.rglob("*")):
                if path.is_file():
                    zf.write(path, dist.relative_to(ROOT / "dist") /
                             path.relative_to(dist))
    print(f"zip: {ZIP_PATH} ({ZIP_PATH.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
