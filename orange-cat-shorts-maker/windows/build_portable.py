"""Build Orange Cat Shorts 0.04Stable Windows portable zip.

Pattern (Orange Cat suite): bundled Python embeddable + PySide6 win_amd64
wheels (Essentials pruned + Addons QtMultimedia only) + ffmpeg.exe/ffprobe.exe
+ zig-cc launcher exe with icon. Downloads cached in build/downloads
(downloaded here if missing). No installer, no registry.
Output: dist/Orange Cat Shorts/ and ../Orange-Cat-Shorts-0.04Stable-Windows-Portable.zip
"""
import shutil, struct, subprocess, sys, tarfile, urllib.request, zipfile, zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DL = ROOT / "build" / "downloads"
DIST = ROOT / "dist" / "Orange Cat Shorts"
ZIP = ROOT.parent / "Orange-Cat-Shorts-0.04Stable-Windows-Portable.zip"
PYSIDE_VER = "6.8.1"

DOWNLOADS = {
    "python-embed.zip": "https://www.python.org/ftp/python/3.12.8/python-3.12.8-embed-amd64.zip",
    "ffmpeg-win.zip": "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip",
    "zig.tar.xz": "https://ziglang.org/download/0.13.0/zig-linux-x86_64-0.13.0.tar.xz",
}

def ensure_downloads():
    DL.mkdir(parents=True, exist_ok=True)
    for name, url in DOWNLOADS.items():
        if not (DL / name).is_file():
            print("download", url)
            urllib.request.urlretrieve(url, DL / name)
    if not list(DL.glob("PySide6*.whl")):
        subprocess.run([sys.executable, "-m", "pip", "download", "--dest", str(DL),
                        "--platform", "win_amd64", "--python-version", "312",
                        "--implementation", "cp", "--abi", "cp312", "--only-binary=:all:",
                        f"PySide6=={PYSIDE_VER}"], check=True)

# ---- icon: Cat's extracted Orange Cat Shorts icon, PNG-in-ICO ----
# Source: workspace/orange-cat-icons/extracted_reduced/ (1000x1000).
# Requires Pillow on the build machine (present on Loreen's VM).
ICON_SRC = ROOT.parent.parent / "orange-cat-icons" / "extracted_reduced" / "Orange Cat Shorts.png"
def make_ico(path):
    from PIL import Image
    import io
    src = Image.open(ICON_SRC).convert("RGBA")
    sizes = [256, 64, 48, 32, 16]
    pngs = []
    for size in sizes:
        buf = io.BytesIO()
        src.resize((size, size), Image.LANCZOS).save(buf, "PNG")
        pngs.append(buf.getvalue())
    header = struct.pack("<HHH", 0, 1, len(sizes))
    offset = len(header) + 16 * len(sizes); entries = b""
    for size, png in zip(sizes, pngs):
        entries += struct.pack("<BBBBHHII", size % 256, size % 256, 0, 0, 1, 32, len(png), offset)
        offset += len(png)
    path.write_bytes(header + entries + b"".join(pngs))
    (path.with_suffix(".png")).write_bytes(pngs[0])  # 256px, window icon

def extract(z, d):
    d.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(z) as zf: zf.extractall(d)

def build():
    ensure_downloads()
    if DIST.exists(): shutil.rmtree(DIST)
    DIST.mkdir(parents=True)
    for f in ("app.py", "core.py", "theme.py", "launcher.c"):
        shutil.copy2(ROOT / "src" / f, DIST / f)
    shutil.copy2(ROOT / "README.md", DIST / "README.md")
    (DIST / "assets").mkdir(); make_ico(DIST / "assets" / "app-icon.ico")
    # python runtime
    py = DIST / "runtime" / "python"; extract(DL / "python-embed.zip", py)
    for pth in py.glob("python*._pth"):
        lines = [l for l in pth.read_text().splitlines() if l.strip() not in ("#import site", "import site")]
        pth.write_text("\n".join(lines + ["Lib\\site-packages", "import site"]) + "\n")
    sp = py / "Lib" / "site-packages"; sp.mkdir(parents=True)
    for whl in sorted(DL.glob("*.whl")):
        if "Addons" in whl.name:  # QtMultimedia only
            with zipfile.ZipFile(whl) as zf:
                for n in zf.namelist():
                    base = Path(n).name
                    keep = (n in ("PySide6/QtMultimedia.pyd", "PySide6/QtMultimediaWidgets.pyd",
                                  "PySide6/Qt6Multimedia.dll", "PySide6/Qt6MultimediaWidgets.dll",
                                  "PySide6/plugins/multimedia/ffmpegmediaplugin.dll",
                                  "PySide6/plugins/multimedia/windowsmediaplugin.dll")
                            or (n.startswith("PySide6/") and base.startswith(
                                ("avcodec-", "avformat-", "avutil-", "swresample-", "swscale-"))
                                and base.endswith(".dll")))
                    if keep:
                        dest = sp / n; dest.parent.mkdir(parents=True, exist_ok=True)
                        dest.write_bytes(zf.read(n))
            continue
        extract(whl, sp)
    pyside = sp / "PySide6"
    for junk in ("translations", "examples", "qml", "resources", "include", "typesystems", "glue", "metatypes"):
        shutil.rmtree(pyside / junk, ignore_errors=True)
    keep = {"QtCore", "QtGui", "QtWidgets", "QtMultimedia", "QtMultimediaWidgets"}
    drop = ("Qt6MultimediaQuick", "Qt6Qml", "Qt6Quick", "Qt6Designer", "Qt6Pdf", "Qt6Sql", "Qt6Test",
            "Qt6Help", "Qt6Svg", "Qt6Concurrent", "Qt6Xml", "Qt6PrintSupport", "Qt6UiTools", "Qt6Labs",
            "Qt6ShaderTools", "Qt6DBus", "Qt6Web", "Qt6Charts", "Qt6DataVisualization", "Qt6Positioning",
            "Qt6Sensors", "Qt6Serial", "Qt6Bluetooth", "Qt6Nfc", "Qt6RemoteObjects", "Qt6Scxml",
            "Qt6StateMachine", "Qt6TextToSpeech", "Qt6VirtualKeyboard", "Qt6Wayland", "Qt6SpatialAudio",
            "Qt6OpenGL", "Qt6Network")
    for path in list(pyside.iterdir()):
        if not path.is_file(): continue
        if (path.suffix == ".pyd" and path.name.split(".")[0] not in keep) or \
           (path.suffix == ".dll" and path.name.startswith(drop)) or path.suffix in (".exe", ".pyi"):
            path.unlink()
    plugins = pyside / "plugins"
    if plugins.is_dir():
        for sub in plugins.iterdir():
            if sub.is_dir() and sub.name not in ("platforms", "imageformats", "styles", "iconengines", "multimedia"):
                shutil.rmtree(sub, ignore_errors=True)
    # ffmpeg
    tools = DIST / "tools"; tools.mkdir(); lic = DIST / "licenses"; lic.mkdir()
    with zipfile.ZipFile(DL / "ffmpeg-win.zip") as zf:
        for n in zf.namelist():
            b = Path(n).name
            if b in ("ffmpeg.exe", "ffprobe.exe"): (tools / b).write_bytes(zf.read(n))
            elif b == "LICENSE": (lic / "FFmpeg-LICENSE.txt").write_bytes(zf.read(n))
    if (py / "LICENSE.txt").is_file(): shutil.copy2(py / "LICENSE.txt", lic / "Python-LICENSE.txt")
    # launcher exe via zig cc
    zig_dir = ROOT / "build" / "zig"
    if not (zig_dir / "zig").is_file():
        zig_dir.mkdir(parents=True, exist_ok=True)
        with tarfile.open(DL / "zig.tar.xz") as tf:
            for m in tf.getmembers():
                m.name = "/".join(Path(m.name).parts[1:])
                if m.name: tf.extract(m, zig_dir)
        (zig_dir / "zig").chmod(0o755)
    rc = DIST / "app.rc"; rc.write_text('1 ICON "assets/app-icon.ico"\n')
    exe = DIST / "Orange Cat Shorts.exe"
    subprocess.run([str(zig_dir / "zig"), "cc", "-target", "x86_64-windows-gnu", "-O2", "-municode",
                    "-Wl,--subsystem,windows", '-DAPP_TITLE=L"Orange Cat Shorts"',
                    "-o", str(exe), str(ROOT / "src" / "launcher.c"), str(rc)],
                   check=True, cwd=DIST)
    rc.unlink(); exe.with_suffix(".pdb").unlink(missing_ok=True)
    total = sum(p.stat().st_size for p in DIST.rglob("*") if p.is_file())
    print(f"dist {DIST} {total/1e6:.0f} MB, exe {exe.stat().st_size} bytes")
    ZIP.unlink(missing_ok=True)
    with zipfile.ZipFile(ZIP, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for p in sorted(DIST.rglob("*")):
            if p.is_file(): zf.write(p, Path("Orange Cat Shorts") / p.relative_to(DIST))
    print("zip", ZIP, ZIP.stat().st_size)

if __name__ == "__main__":
    build()
