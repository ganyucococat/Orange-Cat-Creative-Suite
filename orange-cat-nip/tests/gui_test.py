"""GUI test: minimal platform, screenshots, queue + popup + redo flow."""
import os
import sys
import tempfile
import time
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "minimal")
os.environ.setdefault("VT_DISABLE_MPV", "1")  # Qt fallback on Linux test box
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
sys.path.insert(0, str(Path(__file__).resolve().parent))

from PySide6.QtCore import QPoint, Qt, QTimer
from PySide6.QtGui import QKeyEvent
from PySide6.QtCore import QEvent
from PySide6.QtWidgets import QApplication, QMessageBox, QPushButton

import gui
from theme import STYLESHEET, HelpTooltipStyle
from e2e_test import make_video

SHOTS = Path(__file__).resolve().parent.parent / "build" / "shots"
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


def key_click(app, widget, key):
    for kind in (QEvent.Type.KeyPress, QEvent.Type.KeyRelease):
        app.sendEvent(widget, QKeyEvent(kind, key, Qt.KeyboardModifier.NoModifier))


def pump_until(app, predicate, timeout=120):
    deadline = time.time() + timeout
    while time.time() < deadline:
        app.processEvents()
        if predicate():
            return True
        time.sleep(0.05)
    return predicate()


def main():
    app = QApplication(sys.argv)
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(STYLESHEET)
    window = gui.MainWindow()
    window.show()
    app.processEvents()
    check("home page screenshot", shot(window, "01-home.png"))
    check("opens on main screen",
          window.stack.currentWidget() is window.page_home)
    # Output gate: clear any saved output to prove Trim locks.
    window.output_dir = None
    window._refresh_start()
    app.processEvents()
    check("auto+manual locked until output folder set",
          not window.home_trim_btn.isEnabled()
          and not window.home_manual_btn.isEnabled()
          and window.home_gate_note.isVisible())
    home_texts = [b.text() for b in window.page_home.findChildren(QPushButton)]
    check("main screen 4 things",
          all(t in home_texts for t in
              ("Auto Trim", "Manual Trim", "Output Folder", "Settings")),
          str(home_texts))
    shot(window, "02-home-locked.png")
    window.stack.setCurrentWidget(window.page_settings)
    app.processEvents()
    check("settings page screenshot", shot(window, "03-settings.png"))
    window.stack.setCurrentWidget(window.page_trim)
    app.processEvents()
    check("trim page screenshot", shot(window, "04-trim.png"))
    check("trim disabled with empty queue", not window.trim_btn.isEnabled())

    work = Path(tempfile.mkdtemp(prefix="trimmer-gui-"))
    out = work / "out"
    out.mkdir()
    good = make_video(work / "Good.mp4", [(2.0, 8.0)], duration=10.0,
                      size="640x360")
    two = make_video(work / "Two Starts.mp4", [(1.0, 3.0), (6.0, 9.0)],
                     duration=11.0, size="640x360")
    corrupt = work / "broken.mp4"
    corrupt.write_bytes(b"junk" * 500)

    window._add_files([str(good), str(two), str(corrupt)])
    window.output_dir = out
    window._refresh_start()
    app.processEvents()
    check("queue shows 3 files", window.queue_list.count() == 3)
    check("trim enabled", window.trim_btn.isEnabled())
    check("home trim unlocked with output folder",
          window.home_trim_btn.isEnabled()
          and not window.home_gate_note.isVisible())
    shot(window, "05-queued.png")

    # Manual Trim page: load, markers, transport buttons click.
    window.home_manual_btn.click(); app.processEvents()
    check("manual button opens manual page",
          window.stack.currentWidget() is window.page_manual)
    window._set_manual_source(good)
    pump_until(app, lambda: window.manual_source == good, timeout=30)
    check("manual source loaded, trim enabled",
          window.manual_source == good and window.manual_trim_btn.isEnabled())
    got_wave = pump_until(app, lambda: bool(window.manual_timeline.waveform),
                          timeout=30)
    check("detailed waveform loaded", got_wave
          and len(window.manual_timeline.waveform) == 2
          and len(window.manual_timeline.waveform[0]) >= 600,
          str([len(c) for c in window.manual_timeline.waveform]))
    # V0.09: pinch zoom (touch) + Ctrl+wheel (touchpad), single line
    tl0 = window.manual_timeline
    z0 = tl0.zoom
    tl0.pinch_zoom(2.0, tl0.width() / 2)
    check("pinch zoom in timeline", tl0.zoom > z0, str(tl0.zoom))
    tl0.pinch_zoom(0.25, tl0.width() / 2)
    check("pinch zoom out timeline", tl0.zoom >= 1.0)
    check("keep timestamps single line",
          not window.manual_range_label.wordWrap()
          and "\n" not in window.manual_range_label.text())
    check("preview status ready/loading only",
          window.manual_status.text() in ("Preview ready", "Preview loading", ""))
    check("timeline taller for waveform",
          window.manual_timeline.minimumHeight() >= 130)
    check("round orange transport buttons with icons",
          all(b.width() == b.height() == 60 and not b.icon().isNull()
              and b.objectName() == "roundTransport" for b in (
                  window.manual_play_btn, window.manual_restart_btn,
                  window.manual_snap_start_btn,
                  window.manual_snap_end_btn,
                  window.manual_zoom_out_btn,
                  window.manual_zoom_in_btn)),
          str([(b.width(), b.height()) for b in (
              window.manual_play_btn, window.manual_snap_start_btn)]))
    check("preview status only ready/loading",
          window.manual_status.text() in ("Preview ready",
                                          "Preview loading"),
          repr(window.manual_status.text()))
    undo_pos = window.manual_undo_btn.mapTo(window.page_manual, QPoint(0, 0))
    redo_pos = window.manual_redo_btn.mapTo(window.page_manual, QPoint(0, 0))
    check("undo/redo corner buttons above timeline",
          undo_pos.y() < window.manual_timeline.geometry().top()
          and redo_pos.x() > undo_pos.x() + window.manual_undo_btn.width()
          and redo_pos.x() + window.manual_redo_btn.width()
          >= window.page_manual.width() - 60
          and not window.manual_undo_btn.icon().isNull()
          and not window.manual_redo_btn.icon().isNull(),
          f"{window.manual_undo_btn.geometry()} "
          f"{window.manual_redo_btn.geometry()} "
          f"page {window.page_manual.width()}")
    # Transport centred in the middle.
    play_c = window.manual_play_btn.mapTo(
        window.page_manual, QPoint(30, 0)).x()
    zoom_c = window.manual_zoom_in_btn.mapTo(
        window.page_manual, QPoint(30, 0)).x()
    check("transport buttons centred",
          abs((play_c + zoom_c) / 2 - window.page_manual.width() / 2) < 60,
          f"play {play_c} zoom {zoom_c} page {window.page_manual.width()}")
    # Arrow keys must move the play marker even when focus is on the
    # volume slider / a button (Cat's V0.04 bug).
    window.manual_timeline.set_playhead(2.0)
    window.manual_volume.setFocus(); app.processEvents()
    key_click(app, window.manual_volume, Qt.Key.Key_Right)
    app.processEvents()
    check("right arrow moves play marker (slider focus)",
          abs(window.manual_timeline.playhead - 7.0) < 0.01,
          str(window.manual_timeline.playhead))
    window.manual_restart_btn.setFocus(); app.processEvents()
    key_click(app, window.manual_restart_btn, Qt.Key.Key_Left)
    app.processEvents()
    check("left arrow moves play marker (button focus)",
          abs(window.manual_timeline.playhead - 2.0) < 0.01,
          str(window.manual_timeline.playhead))
    window.manual_timeline.set_playhead(2.0)
    window.manual_snap_start_btn.click()
    window.manual_timeline.set_playhead(8.0)
    window.manual_snap_end_btn.click(); app.processEvents()
    check("snap start/end markers",
          abs(window.manual_timeline.marker_start - 2.0) < 0.01
          and abs(window.manual_timeline.marker_end - 8.0) < 0.01)
    window.manual_zoom_in_btn.click(); window.manual_zoom_out_btn.click()
    play_icon_key = window.manual_play_btn.icon().cacheKey()
    window.manual_play_btn.click(); app.processEvents()
    check("play button turns to pause while playing",
          window.manual_play_label.text() == "Pause"
          and window.manual_play_btn.icon().cacheKey() != play_icon_key,
          window.manual_play_label.text())
    window.manual_play_btn.click(); app.processEvents()
    check("pause button turns back to play",
          window.manual_play_label.text() == "Play")
    shot(window, "05b-manual.png")
    window.manual_restart_btn.click()
    check("restart resets markers",
          window.manual_timeline.marker_start == 0.0
          and abs(window.manual_timeline.marker_end
                  - window.manual_duration) < 0.01)
    # Layout: footage preview top, waveform timeline bottom.
    check("preview top, waveform timeline bottom",
          window.manual_preview.geometry().top()
          < window.manual_timeline.geometry().top()
          and window.manual_timeline.geometry().bottom()
          >= window.page_manual.height() - 40,
          f"{window.manual_preview.geometry()} vs "
          f"{window.manual_timeline.geometry()} page "
          f"{window.page_manual.height()}")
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

    # Ctrl+Z undo: last 5 selection moves only.
    tl = window.manual_timeline
    tl.clear_undo()
    for i in range(1, 8):  # 7 moves: start = 0.5, 1.0, ... 3.5
        tl.set_marker_start(i * 0.5)
    undone = 0
    while tl.undo():
        undone += 1
    check("ctrl+z undoes only last 5 moves",
          undone == 5 and abs(tl.marker_start - 1.0) < 0.01,
          f"undone={undone} start={tl.marker_start}")
    # Ctrl+Z shortcut itself (application-wide, slider focus).
    tl.set_marker_start(4.0); app.processEvents()
    window.manual_volume.setFocus(); app.processEvents()
    for kind in (QEvent.Type.KeyPress, QEvent.Type.KeyRelease):
        app.sendEvent(window.manual_volume, QKeyEvent(
            kind, Qt.Key.Key_Z, Qt.KeyboardModifier.ControlModifier))
    app.processEvents()
    check("ctrl+z shortcut undoes selection (slider focus)",
          abs(tl.marker_start - 1.0) < 0.01, str(tl.marker_start))
    # Redo button + Ctrl+Shift+Z re-apply the undone move.
    check("redo button enabled after undo",
          window.manual_redo_btn.isEnabled())
    window.manual_redo_btn.click(); app.processEvents()
    check("redo button re-applies selection",
          abs(tl.marker_start - 4.0) < 0.01, str(tl.marker_start))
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
    check("ctrl+shift+z shortcut redoes selection",
          abs(tl.marker_start - 4.0) < 0.01, str(tl.marker_start))
    shot(window, "05c-manual-undo.png")
    # Back: are-you-sure No keeps footage; Yes empties editor.
    answers = iter([QMessageBox.StandardButton.No,
                    QMessageBox.StandardButton.Yes])
    asked = []
    orig_question = QMessageBox.question
    def fake_question(*args, **kwargs):
        asked.append(args[2] if len(args) > 2 else "")
        return next(answers)
    QMessageBox.question = staticmethod(fake_question)
    try:
        window.manual_back_btn.click(); app.processEvents()
        check("back asks are-you-sure, No stays in editor",
              bool(asked) and "Are you sure" in asked[0]
              and window.stack.currentWidget() is window.page_manual
              and window.manual_source == good)
        window.manual_back_btn.click(); app.processEvents()
    finally:
        QMessageBox.question = orig_question
    check("manual back Yes -> home, footage emptied",
          window.stack.currentWidget() is window.page_home
          and window.manual_source is None
          and window.manual_duration == 0.0
          and window.manual_timeline.duration == 0.0
          and not window.manual_timeline.waveform
          and window.manual_preview.source is None
          and not window.manual_trim_btn.isEnabled())
    check("ctrl+z cache erased after leaving editor",
          not tl.undo() and tl._undo_stack == [])
    window.home_manual_btn.click(); app.processEvents()
    check("re-entering manual trim is a fresh screen",
          window.stack.currentWidget() is window.page_manual
          and window.manual_source is None
          and "No video loaded" in window.manual_file_label.text()
          and window.manual_range_label.text() == ""
          and window.manual_time_label.text() == "00:00:00 / 00:00:00")
    shot(window, "05d-manual-fresh.png")
    # Leave fresh editor (confirm Yes) before Auto Trim flow.
    QMessageBox.question = staticmethod(
        lambda *a, **k: QMessageBox.StandardButton.Yes)
    try:
        window.manual_back_btn.click(); app.processEvents()
    finally:
        QMessageBox.question = orig_question
    window.home_trim_btn.click(); app.processEvents()
    check("auto button opens auto page",
          window.stack.currentWidget() is window.page_trim)

    # Buffer setting: change, saved, reset to default.
    window.buffer_spin.setValue(12)
    app.processEvents()
    check("buffer spin saves setting",
          gui.core.get_buffer_frames(window.settings) == 12)
    window._reset_buffer()
    check("buffer reset to 4",
          window.buffer_spin.value() == 4
          and gui.core.get_buffer_frames(window.settings) == 4)

    # Auto-answer the two-startings preview dialog with Start B.
    popup_seen = []

    def answer_popup():
        for widget in app.topLevelWidgets():
            if isinstance(widget, gui.TwoStartingsDialog) and widget.isVisible():
                labels = " ".join(
                    lbl.text() for lbl in widget.findChildren(gui.QLabel))
                popup_seen.append(labels)
                shot(window, "06-two-startings-popup.png")
                for btn in widget.findChildren(QPushButton):
                    if "Start B" in btn.text():
                        btn.click()
                        return
        QTimer.singleShot(200, answer_popup)

    QTimer.singleShot(500, answer_popup)
    window._start_queue()
    app.processEvents()
    shot(window, "07-progress.png")
    done = pump_until(
        app,
        lambda: window.stack.currentWidget() is window.page_completed)
    check("queue completes to Completed page", done)
    check("two-startings preview shown with Start A/B timestamps",
          bool(popup_seen) and "Start A" in popup_seen[0]
          and "Start B" in popup_seen[0]
          and "plus" in popup_seen[0],
          str(popup_seen)[:200])
    summary = window.completed_summary.text()
    print("  summary:\n" + "\n".join("    " + ln
                                     for ln in summary.splitlines()))
    check("summary lists successes + failure",
          "✓" in summary and "✗" in summary and "broken.mp4" in summary)
    check("outputs written same-name",
          (out / "Good.mp4").is_file() and (out / "Two Starts.mp4").is_file())
    check("redo button visible (1 failure)", window.redo_btn.isVisible()
          and window.redo_btn.isEnabled())
    shot(window, "08-completed.png")

    # V0.12: double-click an output name opens default player
    # (mocked); failure row does nothing; hint + Open Output
    # Folder button both present.
    check("completed hint shown",
          window.completed_hint.isVisible()
          and "Double-click" in window.completed_hint.text())
    check("completed list rows carry output paths",
          window.completed_list.count() >= 3
          and any(window.completed_list.item(i).data(
              gui.Qt.ItemDataRole.UserRole) == str(out / "Good.mp4")
              for i in range(window.completed_list.count())))
    played = []
    orig_open_output = gui.open_output_file
    gui.open_output_file = lambda p: played.append(str(p)) or True
    try:
        for i in range(window.completed_list.count()):
            item = window.completed_list.item(i)
            if "Good.mp4" in item.text():
                window.completed_list.itemDoubleClicked.emit(item)
            if "broken.mp4" in item.text():
                window.completed_list.itemDoubleClicked.emit(item)
        app.processEvents()
    finally:
        gui.open_output_file = orig_open_output
    check("double-click output opens it (mocked), failure no-op",
          played == [str(out / "Good.mp4")], str(played))
    check("open output folder kept on completed",
          window.completed_open_btn.isVisible()
          and window.completed_open_btn.text() == "Open Output Folder")

    # Redo failed exports: only broken.mp4 re-runs, fails again.
    window.redo_btn.click()
    done = pump_until(
        app,
        lambda: window.stack.currentWidget() is window.page_completed
        and "broken.mp4" in window.completed_summary.text()
        and "Good.mp4" not in window.completed_summary.text())
    check("redo re-runs failed only", done,
          window.completed_summary.text()[:200])
    shot(window, "09-completed-redo.png")

    # Completed buttons audit: every button clickable/working.
    opened = []
    gui.QDesktopServices.openUrl = staticmethod(
        lambda url: opened.append(url.toLocalFile()) or True)
    check("completed buttons enabled",
          window.completed_open_btn.isEnabled()
          and window.completed_continue_btn.isEnabled()
          and window.completed_quit_btn.isEnabled()
          and window.redo_btn.isEnabled())
    window.completed_open_btn.click(); app.processEvents()
    check("open output folder button works", opened == [str(out)], str(opened))
    # Continue returns to the main screen with cleared queue.
    window.completed_continue_btn.click()
    app.processEvents()
    check("continue -> main screen, queue cleared",
          window.stack.currentWidget() is window.page_home
          and window.queue_list.count() == 0)
    window.completed_quit_btn.click(); app.processEvents()
    check("quit button closes window", not window.isVisible())
    print(f"\n{passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
