"""Vertical-branch GUI test: phone-format window, stacked layout.

Run with VIDEO_TRIMMER_VERTICAL=1 (set here before importing gui).
Screenshots land in build/shots-vertical/ for visual checking.
The normal layout is covered by gui_test.py; both must pass on
every trimmer change (vertical branch maintained alongside).
"""
import os
import sys
import tempfile
import time
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "minimal")
os.environ.setdefault("VT_DISABLE_MPV", "1")  # Qt fallback on Linux
os.environ["VIDEO_TRIMMER_VERTICAL"] = "1"
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
sys.path.insert(0, str(Path(__file__).resolve().parent))

from PySide6.QtCore import QEvent, QPoint, Qt
from PySide6.QtGui import QKeyEvent
from PySide6.QtWidgets import QApplication, QMessageBox, QPushButton

import gui
from theme import STYLESHEET, HelpTooltipStyle
from e2e_test import make_video

SHOTS = Path(__file__).resolve().parent.parent / "build" / "shots-vertical"
SHOTS.mkdir(parents=True, exist_ok=True)
passed = failed = 0


def check(name, cond, extra=""):
    global passed, failed
    if cond:
        passed += 1
        print(f"  ok  {name}")
    else:
        failed += 1
        print(f"FAIL  {name} {extra}")


def shot(window, name):
    pix = window.grab()
    path = SHOTS / name
    pix.save(str(path))
    print("  shot", path, pix.width(), "x", pix.height())
    return path.is_file() and path.stat().st_size > 1000


def pump_until(app, predicate, timeout=60):
    deadline = time.time() + timeout
    while time.time() < deadline:
        app.processEvents()
        if predicate():
            return True
        time.sleep(0.05)
    return predicate()


def main():
    check("vertical mode on", gui.VERTICAL)
    app = QApplication(sys.argv)
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(STYLESHEET + gui.VERTICAL_STYLESHEET)
    window = gui.MainWindow()
    window.show()
    app.processEvents()

    # Phone-format window: tall, narrow, ~9:19.5.
    w, h = window.width(), window.height()
    check("window is phone-format ~9:19.5",
          (w, h) == (500, 1083) and abs(h / w - 19.5 / 9) < 0.02,
          f"{w}x{h}")
    check("window title says Vertical",
          window.windowTitle() == "Video Trimmer Vertical")
    check("home screenshot", shot(window, "01-home-vertical.png"))

    # Home: 4 things, stacked full-width touch buttons.
    home_btns = [window.home_trim_btn, window.home_manual_btn]
    texts = [b.text() for b in window.page_home.findChildren(QPushButton)]
    check("main screen 4 things",
          all(t in texts for t in
              ("Auto Trim", "Manual Trim", "Output Folder", "Settings")),
          str(texts))
    check("home buttons full width + touch height",
          all(b.width() >= w - 60 and b.height() >= 80
              for b in home_btns),
          str([(b.width(), b.height()) for b in home_btns]))
    check("home buttons stacked (manual below auto)",
          window.home_manual_btn.geometry().top()
          > window.home_trim_btn.geometry().bottom())

    work = Path(tempfile.mkdtemp(prefix="trimmer-vertical-"))
    out = work / "out"
    out.mkdir()
    good = make_video(work / "Good.mp4", [(2.0, 8.0)], duration=10.0,
                      size="640x360")
    window.output_dir = out
    window._refresh_start()
    app.processEvents()
    check("trim modes unlocked with output folder",
          window.home_trim_btn.isEnabled()
          and window.home_manual_btn.isEnabled())

    # Auto Trim page stacked.
    window.home_trim_btn.click(); app.processEvents()
    window._add_files([str(good)]); app.processEvents()
    check("auto page screenshot", shot(window, "02-auto-vertical.png"))
    check("trim now full width touch",
          window.trim_btn.width() >= w - 60
          and window.trim_btn.height() >= 54,
          f"{window.trim_btn.width()}x{window.trim_btn.height()}")
    window._goto(window.page_home); app.processEvents()

    # Settings stacked.
    window.stack.setCurrentWidget(window.page_settings)
    app.processEvents()
    check("settings screenshot", shot(window, "03-settings-vertical.png"))
    check("buffer spin touch height", window.buffer_spin.height() >= 54,
          str(window.buffer_spin.height()))
    window._goto(window.page_home); app.processEvents()

    # Manual Trim: preview top, waveform bottom, grid transport.
    window.home_manual_btn.click(); app.processEvents()
    window._set_manual_source(good)
    pump_until(app, lambda: window.manual_source == good, timeout=30)
    got_wave = pump_until(app, lambda: bool(window.manual_timeline.waveform),
                          timeout=30)
    check("waveform loaded", got_wave)
    check("manual screenshot", shot(window, "04-manual-vertical.png"))
    check("preview top, waveform timeline bottom",
          window.manual_preview.geometry().top()
          < window.manual_timeline.geometry().top()
          and window.manual_timeline.geometry().bottom()
          >= window.page_manual.height() - 40)
    # V0.08: audio side of preview, buttons below preview, timeline
    # below buttons, nothing overlaps the preview.
    def _rect(w):
        from PySide6.QtCore import QRect
        return QRect(w.mapTo(window.page_manual, QPoint(0, 0)), w.size())
    _prev, _vol = _rect(window.manual_preview), _rect(window.manual_volume)
    _seek, _play = _rect(window.manual_seek), _rect(window.manual_play_btn)
    _tl = _rect(window.manual_timeline)
    check("audio slider vertical, side of preview, no overlap",
          window.manual_volume.orientation() == Qt.Orientation.Vertical
          and _vol.left() >= _prev.right()
          and not _vol.intersects(_prev),
          f"prev={_prev} vol={_vol}")
    check("seek+buttons below preview, timeline below buttons, no overlap",
          _seek.top() >= _prev.bottom() and _play.top() >= _seek.bottom()
          and _tl.top() > _play.bottom()
          and not _seek.intersects(_prev) and not _play.intersects(_prev)
          and not _tl.intersects(_prev),
          f"prev={_prev} seek={_seek} play={_play} tl={_tl}")
    check("keep label timestamps only, left; playhead right above undo",
          window.manual_range_label.text().count(":") == 4
          and "Keep" not in window.manual_range_label.text()
          and "trim" not in window.manual_range_label.text()
          and _rect(window.manual_range_label).left() < _rect(window.manual_time_label).left()
          and _rect(window.manual_time_label).bottom() <= _rect(window.manual_undo_btn).top()
          and _rect(window.manual_time_label).right() >= _rect(window.manual_undo_btn).left(),
          repr(window.manual_range_label.text()))
    from theme import TOOLTIP_DELAY_MS
    check("icon tooltip explains after 2s hover",
          TOOLTIP_DELAY_MS == 2000
          and bool(window.manual_play_btn.toolTip()))
    check("all buttons soft (shadow + gradient style)",
          window.manual_play_btn.graphicsEffect() is not None
          and window.home_trim_btn.graphicsEffect() is not None
          and "qradialgradient" in STYLESHEET
          and "qlineargradient" in STYLESHEET)

    check("volume is vertical slider (side of preview)",
          window.manual_volume.orientation() == Qt.Orientation.Vertical)
    check("round orange transport buttons fit phone width",
          all(b.width() == b.height() >= 60 and not b.icon().isNull()
              for b in (window.manual_play_btn,
                        window.manual_restart_btn,
                        window.manual_snap_start_btn,
                        window.manual_snap_end_btn,
                        window.manual_zoom_out_btn,
                        window.manual_zoom_in_btn))
          and window.manual_zoom_in_btn.mapTo(window.page_manual, QPoint(window.manual_zoom_in_btn.width(), 0)).x() <= w,
          str([(b.width(), b.height()) for b in (
              window.manual_play_btn, window.manual_zoom_in_btn)]))
    check("preview status only ready/loading",
          window.manual_status.text() in ("Preview ready",
                                          "Preview loading"),
          repr(window.manual_status.text()))
    undo_pos = window.manual_undo_btn.mapTo(window.page_manual, QPoint(0, 0))
    redo_pos = window.manual_redo_btn.mapTo(window.page_manual, QPoint(0, 0))
    check("undo/redo corner buttons above timeline",
          undo_pos.y() < window.manual_timeline.geometry().top()
          and redo_pos.x() > undo_pos.x() + window.manual_undo_btn.width()
          and redo_pos.x() + window.manual_redo_btn.width() >= w - 40,
          f"{window.manual_undo_btn.geometry()} "
          f"{window.manual_redo_btn.geometry()}")
    check("load/back side by side, trim now full width below",
          window.manual_trim_btn.width() >= w - 60
          and window.manual_trim_btn.geometry().top()
          > window.manual_load_btn.geometry().bottom())

    # Arrows + Ctrl+Z (last 5) still work in vertical.
    window.manual_timeline.set_playhead(2.0)
    window.manual_volume.setFocus(); app.processEvents()
    for kind in (QEvent.Type.KeyPress, QEvent.Type.KeyRelease):
        app.sendEvent(window.manual_volume, QKeyEvent(
            kind, Qt.Key.Key_Right, Qt.KeyboardModifier.NoModifier))
    app.processEvents()
    check("right arrow moves play marker",
          abs(window.manual_timeline.playhead - 7.0) < 0.01,
          str(window.manual_timeline.playhead))
    tl = window.manual_timeline
    tl.clear_undo()
    for i in range(1, 8):
        tl.set_marker_start(i * 0.5)
    undone = 0
    while tl.undo():
        undone += 1
    check("ctrl+z undoes only last 5 moves",
          undone == 5 and abs(tl.marker_start - 1.0) < 0.01,
          f"undone={undone} start={tl.marker_start}")
    # Redo (button + Ctrl+Shift+Z) in vertical too.
    tl.set_marker_start(4.0); app.processEvents()
    window.manual_undo_btn.click(); app.processEvents()
    check("undo button undoes selection",
          abs(tl.marker_start - 1.0) < 0.01, str(tl.marker_start))
    window.manual_volume.setFocus(); app.processEvents()
    for kind in (QEvent.Type.KeyPress, QEvent.Type.KeyRelease):
        app.sendEvent(window.manual_volume, QKeyEvent(
            kind, Qt.Key.Key_Z,
            Qt.KeyboardModifier.ControlModifier
            | Qt.KeyboardModifier.ShiftModifier))
    app.processEvents()
    check("ctrl+shift+z redoes selection",
          abs(tl.marker_start - 4.0) < 0.01, str(tl.marker_start))

    # Back are-you-sure: No stays, Yes empties -> fresh re-entry.
    answers = iter([QMessageBox.StandardButton.No,
                    QMessageBox.StandardButton.Yes])
    orig_question = QMessageBox.question
    QMessageBox.question = staticmethod(
        lambda *a, **k: next(answers))
    try:
        window.manual_back_btn.click(); app.processEvents()
        check("back No stays in editor",
              window.stack.currentWidget() is window.page_manual
              and window.manual_source == good)
        window.manual_back_btn.click(); app.processEvents()
    finally:
        QMessageBox.question = orig_question
    check("back Yes empties footage, undo cache erased",
          window.stack.currentWidget() is window.page_home
          and window.manual_source is None
          and not tl.undo() and tl._undo_stack == [])
    window.home_manual_btn.click(); app.processEvents()
    check("re-entering manual trim is fresh",
          window.manual_source is None
          and "No video loaded" in window.manual_file_label.text())
    check("fresh manual screenshot", shot(window, "05-manual-fresh-vertical.png"))
    QMessageBox.question = staticmethod(
        lambda *a, **k: QMessageBox.StandardButton.Yes)
    try:
        window.manual_back_btn.click(); app.processEvents()
    finally:
        QMessageBox.question = orig_question

    # Completed page: stacked full-width buttons, Continue works.
    # V0.12: double-click output name opens default player (mocked).
    with tempfile.TemporaryDirectory() as td:
        fake_out = Path(td) / "Good.mp4"
        fake_out.write_bytes(b"x")
        window._set_completed_results(
            [("✓  Good.mp4", fake_out),
             ("✗  broken.mp4 — error", None)])
        window.redo_btn.setVisible(True)
        window.stack.setCurrentWidget(window.page_completed)
        app.processEvents()
        check("completed hint shown vertical",
              window.completed_hint.isVisible()
              and "Double-click" in window.completed_hint.text())
        played = []
        orig_open_output = gui.open_output_file
        gui.open_output_file = lambda p: played.append(str(p)) or True
        try:
            window.completed_list.itemDoubleClicked.emit(
                window.completed_list.item(0))
            window.completed_list.itemDoubleClicked.emit(
                window.completed_list.item(1))
            app.processEvents()
        finally:
            gui.open_output_file = orig_open_output
        check("double-click output opens it vertical (mocked)",
              played == [str(fake_out)], str(played))
    check("completed screenshot", shot(window, "06-completed-vertical.png"))
    comp = [window.completed_open_btn, window.redo_btn,
            window.completed_continue_btn, window.completed_quit_btn]
    check("completed buttons stacked full width",
          all(b.width() >= w - 60 and b.height() >= 54 for b in comp)
          and all(comp[i].geometry().top() > comp[i - 1].geometry().bottom()
                  for i in range(1, len(comp))),
          str([(b.width(), b.height(), b.geometry().top()) for b in comp]))
    window.completed_continue_btn.click(); app.processEvents()
    check("continue -> home", window.stack.currentWidget() is window.page_home)
    window.completed_quit_btn.click(); app.processEvents()
    check("quit closes", not window.isVisible())

    print(f"\n{passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
