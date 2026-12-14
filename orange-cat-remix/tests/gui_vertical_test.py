"""Vertical-layout GUI test (phone-format window).

EPISODE_TO_MONTAGE_VERTICAL=1 QT_QPA_PLATFORM=minimal \
  LD_LIBRARY_PATH=build/stub-libs \
  build/etm-venv/bin/python tests/gui_vertical_test.py
"""

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "src"))
os.environ.setdefault("QT_QPA_PLATFORM", "minimal")
os.environ["EPISODE_TO_MONTAGE_VERTICAL"] = "1"

from PySide6.QtCore import QTimer
from PySide6.QtWidgets import QApplication, QPushButton

import gui
import exclude_maker
from theme import STYLESHEET, VERTICAL, VERTICAL_STYLESHEET, HelpTooltipStyle


def wait_until(app, predicate, timeout_ms=30000):
    import time as _time
    deadline = _time.monotonic() + timeout_ms / 1000
    while not predicate():
        app.processEvents()
        if _time.monotonic() > deadline:
            raise AssertionError("wait_until timed out")
        _time.sleep(0.01)
    app.processEvents()


def main():
    assert VERTICAL and gui.VERTICAL and exclude_maker.VERTICAL
    app = QApplication(sys.argv)
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(STYLESHEET + VERTICAL_STYLESHEET)

    window = gui.MainWindow()
    window.show()
    app.processEvents()
    # Phone-format tall narrow window (~9:19.5).
    assert window.windowTitle() == "Orange Cat Remix Vertical"
    assert (window.width(), window.height()) == (500, 1083), (
        window.width(), window.height())
    assert window.height() > window.width() * 2
    # Main buttons stacked full-width touch targets.
    for btn in (window.auto_btn, window.selection_btn,
                window.exclusion_btn, window.settings_btn):
        assert btn.height() >= 80, (btn.text(), btn.height())
        assert btn.width() > 400, (btn.text(), btn.width())
    # Selection page: no timer controls.
    assert not hasattr(window, "selection_radio_5")
    # V0.11: Selection opens drag-and-drop screen first.
    window.output_dir = Path(tempfile.mkdtemp(prefix="etm-vert-out-"))
    window._refresh_main()
    window.selection_btn.click()
    app.processEvents()
    assert window.stack.currentWidget() is window.page_selection
    assert "Drag & drop" in window.selection_label.text()
    assert window.selection_choose_btn.text() == "Choose Video…"
    assert not hasattr(window, "selection_open_btn")
    window.selection_back_btn.click()
    app.processEvents()
    assert window.stack.currentWidget() is window.page_main

    tmp = Path(tempfile.mkdtemp(prefix="etm-vert-"))
    ffmpeg = shutil.which("ffmpeg")
    video = tmp / "[Group] Kamen Rider My-Th - 09.mp4"
    subprocess.run(
        [ffmpeg, "-v", "error", "-nostdin", "-f", "lavfi", "-i",
         "testsrc2=size=640x360:rate=30:duration=30",
         "-f", "lavfi", "-i", "sine=frequency=440:duration=30",
         "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-shortest", "-y", str(video)], check=True)
    window.queue = [video]
    window.output_dir = tmp
    window._refresh_start()

    # Selection editor dialog is phone-format; round transport fits
    # the width; undo/redo corner above the timeline.
    calls = []
    dialog = exclude_maker.RangeSelectionDialog(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library",
        on_montage=lambda src, segs, mins: calls.append((src, segs, mins)),
        initial_file=video, parent=window)
    dialog.show()
    app.processEvents()
    assert (dialog.width(), dialog.height()) == (500, 1083), (
        dialog.width(), dialog.height())
    w = dialog.widget
    wait_until(app, lambda: w.duration > 29)
    assert w.status_label.text() in ("Preview ready", "Preview loading")
    for btn in (w.play_btn, w.restart_btn, w.snap_start_btn,
                w.snap_end_btn, w.zoom_out_btn, w.zoom_in_btn):
        assert btn.objectName() == "roundTransport"
        assert btn.width() == btn.height() == 62
        assert btn.toolTip()
    # Transport row fits inside the phone width.
    assert w.zoom_in_btn.mapTo(dialog, w.zoom_in_btn.rect().topRight()).x() \
        <= dialog.width()
    assert w.undo_btn.objectName() == "roundCorner"
    assert w.redo_btn.objectName() == "roundCorner"
    # Undo/redo corner sits above the timeline, right side.
    undo_y = w.undo_btn.mapTo(dialog, w.undo_btn.rect().topLeft()).y()
    timeline_y = w.timeline.mapTo(dialog, w.timeline.rect().topLeft()).y()
    assert undo_y < timeline_y
    assert w.undo_btn.mapTo(dialog, w.undo_btn.rect().topLeft()).x() \
        > dialog.width() // 2
    # V0.10: sound slider vertical on the RIGHT side of preview,
    # buttons below preview, timeline below buttons at bottom,
    # nothing overlaps preview, playhead right above undo,
    # timestamps-only range label, soft shadow buttons.
    from PySide6.QtCore import Qt
    assert w.volume_slider.orientation() == Qt.Orientation.Vertical
    def _tl(widget):
        return widget.mapTo(dialog, widget.rect().topLeft())
    def _br(widget):
        return widget.mapTo(dialog, widget.rect().bottomRight())
    assert _tl(w.volume_slider).x() >= _br(w.preview_frame).x() - 2
    assert _tl(w.play_btn).y() >= _br(w.preview_frame).y()
    assert _tl(w.timeline).y() > _br(w.play_btn).y()
    assert _tl(w.time_label).x() > dialog.width() // 2
    assert _br(w.time_label).y() <= _tl(w.undo_btn).y() + 2
    assert w.play_btn.graphicsEffect() is not None
    w.timeline.set_marker_start(5.0)
    w.timeline.set_marker_end(25.0)
    w._last_label_key = None
    w._refresh_labels()
    assert w.range_label.text() == "00:00:05–00:00:25", w.range_label.text()
    # No Selection Montage button on Montage Length screen.
    opt_buttons = [b.text() for b in
                   window.page_options.findChildren(QPushButton)]
    assert not any("Selection Montage" in t for t in opt_buttons)
    assert not hasattr(window, "selection_open_btn")
    # Markers + undo/redo buttons work.
    w.timeline.set_marker_start(5.0)
    w.timeline.set_marker_end(25.0)
    w.undo_btn.click()
    assert w.timeline.marker_end != 25.0
    w.redo_btn.click()
    assert w.timeline.marker_end == 25.0
    # Montage Now -> timing choice -> OK (Custom 7.5) exports.
    def _ok_timing():
        dlg = w._timing_dialog
        dlg.radio_custom.setChecked(True)
        dlg.custom_spin.setValue(7.5)
        dlg.ok_btn.click()
    QTimer.singleShot(50, _ok_timing)
    w.exclude_btn.click()
    wait_until(app, lambda: bool(calls))
    assert calls[0][1] == [(5.0, 25.0)] and calls[0][2] == 7.5, calls
    dialog.close()
    app.processEvents()

    # Exclusion Creation embedded editor + Back returns to main.
    window._open_exclusion_creation()
    app.processEvents()
    assert window.stack.currentWidget() is window.page_exclusion
    assert window._exclusion_widget.undo_btn is not None
    window._exclusion_widget.do_finish()
    wait_until(app, lambda: window.stack.currentWidget()
               is window.page_main)

    # Completed buttons stacked.
    window.stack.setCurrentWidget(window.page_completed)
    app.processEvents()
    assert window.completed_continue_btn.width() > 400

    shots = ROOT / "build" / "shots-v012-vertical"
    shots.mkdir(exist_ok=True)
    for name, page in (("main", window.page_main),
                       ("auto", window.page_start),
                       ("selection", window.page_selection),
                       ("settings", window.page_settings),
                       ("options", window.page_options),
                       ("individual", window.page_individual),
                       ("completed", window.page_completed)):
        window.stack.setCurrentWidget(page)
        app.processEvents()
        window.grab().save(str(shots / f"{name}.png"))
    dialog2 = exclude_maker.RangeSelectionDialog(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library",
        on_montage=lambda *a: None, initial_file=video, parent=window)
    dialog2.show()
    wait_until(app, lambda: dialog2.widget.duration > 29)
    app.processEvents()
    dialog2.grab().save(str(shots / "selection-editor.png"))
    dialog2.widget.do_finish()
    wait_until(app, lambda: dialog2.widget._shutdown_done)
    dialog2.close()

    for thread in list(exclude_maker._PREP_THREADS):
        thread.wait(30000)
    print("VERTICAL GUI OK; screenshots in", shots)


if __name__ == "__main__":
    main()
