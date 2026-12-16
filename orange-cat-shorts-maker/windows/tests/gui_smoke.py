"""Offscreen GUI smoke: construct Main, walk screens with synthetic video.
Run: QT_QPA_PLATFORM=offscreen PYTHONPATH=<pyside-linux> python3 tests/gui_smoke.py
"""
import os, subprocess, sys, tempfile
from pathlib import Path
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
from PySide6.QtWidgets import QApplication
import app as appmod
import theme

tmp = Path(tempfile.mkdtemp())
src = tmp / "clip.mp4"
subprocess.run(["ffmpeg", "-y", "-f", "lavfi", "-i", "color=c=blue:s=320x240:r=10:d=3",
                "-f", "lavfi", "-i", "sine=frequency=440:d=3", "-shortest",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", str(src)],
               capture_output=True, check=True)
qapp = QApplication(sys.argv); qapp.setStyleSheet(theme.STYLESHEET)
appmod.THUMBS = appmod.Thumbs()
win = appmod.Main(); win.show(); qapp.processEvents()
assert win.stack.currentIndex() == 0
win.explorer.goto(tmp); win.show_screen(1); qapp.processEvents()
names = [win.explorer.list.item(i).text() for i in range(win.explorer.list.count())]
assert any("clip.mp4" in n for n in names), names
for i in range(win.explorer.list.count()):
    if "clip.mp4" in win.explorer.list.item(i).text():
        from PySide6.QtCore import Qt
        win.explorer.list.item(i).setCheckState(Qt.CheckState.Checked)
assert win.explorer.checked_paths() == [str(src)]
win.queue.add(win.explorer.checked_paths()); win.show_queue(); qapp.processEvents()
assert win.queue_screen.list.count() == 1
win.start_processing(); qapp.processEvents()          # trim
assert win.stack.currentIndex() == 3 and win.current_job().duration > 2.5
win.trim._set_start(0.5); win.trim._set_end(2.5); win.trim._undo(); win.trim._redo()
assert abs(win.current_job().trim_start - 0.5) < 0.01
win.trim.next_step(); qapp.processEvents()            # frame pick
assert win.stack.currentIndex() == 4
win.frame._stopped(1.2); assert abs(win.current_job().frame_time - 1.2) < 0.01
win.frame.next_step(); qapp.processEvents()           # editor
assert win.stack.currentIndex() == 5
ed = win.editor; ed.add_text(); ed.add_solid()
assert [l.kind for l in win.current_job().layers] == ["base", "text", "solid"]
name = ed.store.save("Smoke Template", win.current_job().layers)
assert name in ed.store.names(); ed.refresh_templates()
ed.template_combo.setCurrentText(name); ed.apply_template()
assert [l.kind for l in win.current_job().layers] == ["base", "text", "solid"]
ed.queue_job(); qapp.processEvents()                  # review (single job)
assert win.stack.currentIndex() == 6
assert Path(win.queue.jobs[0].thumb_png).is_file()
win.output_dir = tmp / "out"; win.start_render()
import time
for _ in range(120):
    qapp.processEvents(); time.sleep(0.25)
    if win.render.results: break
assert win.render.results and win.render.results[0][1], win.render.results
out = Path(win.render.results[0][1]); assert out.is_file() and out.stat().st_size > 0
print("GUI SMOKE PASS ->", out, out.stat().st_size)
