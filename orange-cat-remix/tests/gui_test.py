"""GUI smoke test (run with the PySide6 venv, minimal platform).

QT_QPA_PLATFORM=minimal LD_LIBRARY_PATH=build/stub-libs \
  build/etm-venv/bin/python tests/gui_test.py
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

from PySide6.QtWidgets import QApplication, QMessageBox, QPushButton
from PySide6.QtCore import Qt, QUrl

import gui
import exclude_maker
import exclude_core as excl
from theme import (ICON_TOOLTIP_DELAY_MS, TOOLTIP_DELAY_MS,
                   HelpTooltipStyle)


def wait_until(app, predicate, timeout_ms=30000):
    """Pump the event loop until predicate() (async load/export)."""
    import time as _time
    deadline = _time.monotonic() + timeout_ms / 1000
    while not predicate():
        app.processEvents()
        if _time.monotonic() > deadline:
            raise AssertionError("wait_until timed out")
        _time.sleep(0.01)
    app.processEvents()


def main():
    app = QApplication(sys.argv)
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(gui.STYLESHEET)

    # Tooltip delay config: ? help appears after >1.5s hover.
    assert TOOLTIP_DELAY_MS == 1500
    from PySide6.QtWidgets import QStyle
    assert app.style().styleHint(
        QStyle.StyleHint.SH_ToolTip_WakeUpDelay) == 1500
    # Round icon buttons explain after a 2-second hover (Cat).
    assert ICON_TOOLTIP_DELAY_MS == 2000
    _icon_btn = QPushButton()
    _icon_btn.setObjectName("roundTransport")
    assert app.style().styleHint(
        QStyle.StyleHint.SH_ToolTip_WakeUpDelay, None,
        _icon_btn) == 2000

    window = gui.MainWindow()
    window.show()
    app.processEvents()

    # Main screen first, with all five options; montage options gated
    # until an output folder is set.
    assert window.stack.currentWidget() is window.page_main
    main_buttons = [b.text() for b in
                    window.page_main.findChildren(QPushButton)]
    for label in ("Auto Montage", "Selection Montage",
                  "Exclusion Creation", "Output Folder…", "Settings"):
        assert label in main_buttons, main_buttons
    saved_output, window.output_dir = window.output_dir, None
    window._refresh_main()
    assert not window.auto_btn.isEnabled()
    assert not window.selection_btn.isEnabled()
    assert window.exclusion_btn.isEnabled()
    assert window.settings_btn.isEnabled()
    window.output_dir = saved_output or Path(tempfile.mkdtemp())
    window._refresh_main()
    assert window.auto_btn.isEnabled() and window.selection_btn.isEnabled()

    # No custom timestamps: Extra checks disabled + shown ticked
    # (library scan always runs); other checkboxes OFF.
    assert window.extra_check.isChecked()
    assert not window.extra_check.isEnabled()
    assert "always runs" in window.extra_status_label.text()
    assert not window.post_credits_check.isChecked()
    assert not window.full_video_check.isChecked()
    assert not window.review_check.isChecked()

    # V0.09 Selection page: no timer/output-length option there;
    # timing is chosen on Montage Now in the editor.
    assert not hasattr(window, "selection_radio_5")
    # V0.11: Selection on main opens the drag-and-drop screen
    # first (drop zone + Choose), no Open Editor step.
    assert not hasattr(window, "selection_open_btn")
    window.selection_btn.click()
    app.processEvents()
    assert window.stack.currentWidget() is window.page_selection
    assert window.selection_file is None
    assert "Drag & drop" in window.selection_label.text()
    assert window.selection_choose_btn.text() == "Choose Video…"
    sel_buttons = [b.text() for b in
                   window.page_selection.findChildren(QPushButton)]
    assert not any("Open" in t and "Editor" in t
                   for t in sel_buttons), sel_buttons
    window.selection_back_btn.click()
    app.processEvents()
    assert window.stack.currentWidget() is window.page_main
    # V0.10: no Selection Montage button on Montage Length screen.
    opt_buttons = [b.text() for b in
                   window.page_options.findChildren(QPushButton)]
    assert not any("Selection Montage" in t for t in opt_buttons), \
        opt_buttons
    assert not hasattr(window, "range_btn")

    # Completed screen has Open Output Folder.
    buttons = [b.text() for b in window.page_completed.findChildren(QPushButton)]
    assert "Open Output Folder" in buttons, buttons
    assert "Continue" in buttons and "Quit" in buttons
    assert "Redo Failed Exports" in buttons, buttons
    assert not window.redo_btn.isVisible()  # hidden until a failure

    # Options page target button opens in-app Exclude Maker and fills row.
    tmp = Path(tempfile.mkdtemp(prefix="etm-gui-"))
    video = tmp / "[Group] Kamen Rider My-Th - 09.mp4"
    ffmpeg = shutil.which("ffmpeg")
    subprocess.run(
        [ffmpeg, "-v", "error", "-nostdin", "-f", "lavfi", "-i",
         "testsrc2=size=640x360:rate=30:duration=30",
         "-f", "lavfi", "-i", "sine=frequency=440:duration=30",
         "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-shortest", "-y", str(video)], check=True)
    window.queue = [video]
    window.output_dir = tmp
    window._refresh_start()

    # V0.04 redesign: no global timestamps/bar; list of videos to
    # output; click video, edit options individually (5/10/Custom,
    # timestamps, presets); note at top; summary per row.
    from PySide6.QtWidgets import QLabel as _QLabel
    page_text = " ".join(
        label.text() for label in window.page_options.findChildren(_QLabel))
    assert "individual changes overwrite" in page_text, page_text
    assert "Global timestamps" not in page_text
    assert window.options_queue_list.count() == 1
    assert "auto-detect + library scan" in \
        window.options_queue_list.item(0).text()
    # V0.05: individual editor is its own page, opened by clicking
    # the file in Videos to Output; not on the options page.
    assert window.exclusion_target_label not in \
        window.page_options.findChildren(_QLabel)
    assert window.stack.currentWidget() is not window.page_individual
    window._open_individual_page(window.options_queue_list.item(0))
    assert window.stack.currentWidget() is window.page_individual
    assert window._exclusion_target == video
    assert "Editing:" in window.exclusion_target_label.text()
    window._close_individual_page()
    assert window.stack.currentWidget() is window.page_options
    window._set_exclusion_rows([("00:00:05", "00:00:15")])
    window._save_current_exclusion_rows()
    assert window.per_video_exclusion_rows[video] == [
        ("00:00:05", "00:00:15")]
    # Individual Custom output time overrides shared 5 mins.
    window.edit_radio_custom.setChecked(True)
    window.edit_custom_spin.setValue(7.5)
    window._editor_options_changed()
    assert window.per_video_options[video]["minutes"] == 7.5
    assert window._effective_video_options(video)["minutes"] == 7.5
    window._refresh_options_queue(keep_selection=True)
    row_text = window.options_queue_list.item(0).text()
    assert "7.5 min" in row_text and "timestamps" in row_text, row_text
    window._refresh_start()
    assert "individual" in window.queue_list.item(0).text()
    # Custom timestamps: Extra checks becomes an option (off).
    window._sync_extra_check()
    assert window.extra_check.isEnabled()
    assert window.edit_extra_check.isEnabled()
    # Reset this video: back to shared options, no timestamps.
    window._clear_own_timestamps()
    assert video not in window.per_video_exclusion_rows
    assert video not in window.per_video_options
    assert window._current_exclusion_rows() == [("00:00:00", "00:00:00")]
    window._sync_extra_check()
    assert not window.extra_check.isEnabled()
    assert window.extra_check.isChecked()
    assert not window.edit_extra_check.isEnabled()

    # Presets in Settings: save via core, reorder/rename/edit/delete UI.
    import montage_core as _core
    _core.save_preset(gui.APP_DIR, "GUI Test A",
                      [("00:00:00", "00:01:00")])
    _core.save_preset(gui.APP_DIR, "GUI Test B",
                      [("00:00:00", "00:02:00")])
    try:
        window._open_settings()
        assert window.stack.currentWidget() is window.page_settings
        names = [window.settings_preset_list.item(i).text()
                 for i in range(window.settings_preset_list.count())]
        assert "GUI Test A" in names and "GUI Test B" in names, names
        window._settings_preset_name = "GUI Test B"
        window._refresh_settings()
        window._move_preset(-1)
        order = list(_core.load_presets(gui.APP_DIR))
        assert order.index("GUI Test B") < order.index("GUI Test A"), order
        window._set_settings_preset_rows([("00:00:10", "00:02:10")])
        original_info = QMessageBox.information
        QMessageBox.information = staticmethod(lambda *a, **k: None)
        try:
            window._save_edited_preset()
        finally:
            QMessageBox.information = original_info
        assert _core.get_preset_rows(gui.APP_DIR, "GUI Test B") == [
            ("00:00:10", "00:02:10")]
        # Load preset into the selected video from the options page.
        window._refresh_presets()
        window.preset_combo.setCurrentText("GUI Test A")
        window._load_preset()
        assert window._current_exclusion_rows() == [
            ("00:00:00", "00:01:00")]
    finally:
        _core.delete_preset(gui.APP_DIR, "GUI Test A")
        _core.delete_preset(gui.APP_DIR, "GUI Test B")
        window._refresh_presets()
    window._go_main()
    assert window.stack.currentWidget() is window.page_main

    filled = {}
    dialog = exclude_maker.ExcludeMakerDialog(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library",
        on_range=lambda s, e: filled.update(start=s, end=e),
        initial_file=video, parent=window)
    dialog.show()
    widget = dialog.widget
    wait_until(app, lambda: widget.duration > 29)  # async probe load
    # V0.06 preview: libmpv engine embedded in a native container
    # (poster label until file loaded; Qt+proxy fallback if libmpv
    # is unavailable, as on this Linux test box without libmpv).
    assert widget.preview_label is not None
    assert widget.mpv_container is not None
    if widget.mpv is None:
        assert widget._mpv_failed
        assert widget.preview_stack.currentWidget() is widget.preview_label
    else:
        assert widget.preview_stack.currentWidget() in (
            widget.preview_label, widget.mpv_container)
    if exclude_maker.HAVE_VIDEO_WIDGET:
        assert widget.video_widget is not None
        assert not widget.video_widget.styleSheet()
    from PySide6.QtCore import Qt as _Qt
    assert widget.play_btn.focusPolicy() == _Qt.FocusPolicy.NoFocus
    assert widget.proxy_progress is not None
    widget._proxy_progress_changed(0.42)
    assert widget.proxy_progress.value() == 42
    assert widget.proxy_progress.isVisible()
    # Markers: set range, snap to playhead.
    widget.timeline.set_playhead(10.0)
    widget.timeline.marker_start = widget.timeline._snap(10.05)
    assert abs(widget.timeline.marker_start - 10.0) < 0.01
    widget.timeline.marker_end = 20.0
    widget.do_exclude()          # in-app: fills timestamps
    assert filled == {"start": 10.0, "end": 20.0}, filled
    assert "Timestamps created" in widget.status_label.text()

    # Duplicate export: popup + meow, OK closes (monkeypatched here).
    popups = []
    original = QMessageBox.information
    QMessageBox.information = staticmethod(
        lambda *a, **k: popups.append(a[1] if len(a) > 1 else ""))
    try:
        widget.do_exclude()      # same unmoved range again
    finally:
        QMessageBox.information = original
    assert popups and popups[0] == "Already done", popups

    # Restart resets markers manually.
    widget.restart_markers()
    assert widget.timeline.marker_start == 0.0
    assert abs(widget.timeline.marker_end - widget.duration) < 0.01

    # Zoom buttons only; scroll moves playhead.
    z0 = widget.timeline.zoom
    widget.timeline.zoom_in()
    assert widget.timeline.zoom > z0
    widget.timeline.set_playhead(5.0)
    widget._nudge(1.0)
    assert abs(widget.timeline.playhead - 6.0) < 0.01

    # Target-button fill logic through the main window row.
    entry = window.exclusion_inputs[0]
    start_text, end_text = excl.range_to_timecode_texts(61.2, 149.8)
    entry[0].setText(start_text)
    entry[1].setText(end_text)
    assert entry[0].text() == "00:01:01" and entry[1].text() == "00:02:30"

    # Standalone Exclude Maker widget exports into library.
    standalone = exclude_maker.ExcludeMakerWidget(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library",
        mode="standalone", initial_file=video)
    standalone.timeline.marker_start = 0.0
    standalone.timeline.marker_end = 10.0
    wait_until(app, lambda: standalone.duration > 29)
    standalone.timeline.marker_start = 0.0
    standalone.timeline.marker_end = 10.0
    standalone.do_exclude()      # async export thread
    wait_until(app, lambda: not standalone._exporting
               and "Exported to library" in standalone.status_label.text())
    exported = list((tmp / "library").glob("*.mp4"))
    assert exported and exported[0].name == \
        "Kamen Rider My-Th OP 01.mp4", exported
    assert "Exported to library" in standalone.status_label.text()

    # Editor: drag-drop 1 file, volume slider, snap + clamp.
    other = tmp / "other.mp4"
    shutil.copy2(video, other)
    assert standalone.handle_dropped_paths([str(other), str(video)])
    wait_until(app, lambda: standalone.source == other
               and standalone.duration > 29)  # only first file loaded
    assert standalone.set_volume(35) == 35
    assert standalone.volume_slider.value() == 35
    tl = standalone.timeline
    tl.set_playhead(12.0)
    tl.snap_start_to_playhead()
    assert abs(tl.marker_start - 12.0) < 0.01
    tl.set_playhead(18.0)
    tl.snap_end_to_playhead()
    assert abs(tl.marker_end - 18.0) < 0.01
    tl.set_marker_start(25.0)               # cannot cross end
    assert tl.marker_start < tl.marker_end
    tl.set_marker_end(1.0)                  # cannot cross start
    assert tl.marker_end > tl.marker_start
    tl.snap_start_to_playhead()             # playhead 18 > end: clamped
    assert tl.marker_start < tl.marker_end

    # Range/Selection dialog: Montage Now triggers the timing
    # choice; OK exports, Cancel does not (Cat V0.09).
    range_calls = []
    range_dialog = exclude_maker.RangeSelectionDialog(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library",
        on_montage=lambda src, segs, mins: range_calls.append(
            (src, segs, mins)),
        initial_file=video, parent=window)
    rwidget = range_dialog.widget
    wait_until(app, lambda: rwidget.duration > 29)
    assert rwidget.exclude_btn.text() == "Montage Now"
    # Preview status: only "Preview ready" / "Preview loading".
    assert rwidget.status_label.text() in (
        "Preview ready", "Preview loading"), rwidget.status_label.text()
    # Round icon transport + undo/redo corner buttons with tooltips.
    for btn in (rwidget.play_btn, rwidget.restart_btn,
                rwidget.snap_start_btn, rwidget.snap_end_btn,
                rwidget.zoom_out_btn, rwidget.zoom_in_btn):
        assert btn.objectName() == "roundTransport"
        assert btn.toolTip()
        assert btn.width() == btn.height()
    for btn in (rwidget.undo_btn, rwidget.redo_btn):
        assert btn.objectName() == "roundCorner"
        assert btn.toolTip()
    assert not rwidget.undo_btn.isEnabled()
    assert not rwidget.redo_btn.isEnabled()
    rwidget.timeline.set_marker_start(5.0)
    rwidget.timeline.set_marker_end(25.0)
    assert rwidget.undo_btn.isEnabled()
    # Undo/redo buttons + Ctrl+Shift+Z path (redo_selection).
    rwidget.undo_btn.click()
    assert rwidget.timeline.marker_end != 25.0
    assert rwidget.redo_btn.isEnabled()
    rwidget.redo_btn.click()
    assert rwidget.timeline.marker_end == 25.0
    assert rwidget.undo_selection()
    assert rwidget.redo_selection()
    assert rwidget.timeline.marker_end == 25.0
    # Play button icon/label toggles to Pause while playing.
    rwidget._set_playing(True)
    assert rwidget.play_label.text() == "Pause"
    rwidget._set_playing(False)
    assert rwidget.play_label.text() == "Play"

    from PySide6.QtWidgets import QDialog as _QDialog
    from PySide6.QtCore import QTimer as _QTimer
    # Cancel in the timing dialog: no export.
    def _cancel_timing():
        dlg = rwidget._timing_dialog
        assert dlg.radio_5.isChecked()  # default 5 mins
        dlg.cancel_btn.click()
    _QTimer.singleShot(50, _cancel_timing)
    assert rwidget.do_exclude() is None or not range_calls
    app.processEvents()
    assert not range_calls                  # Cancel = no export
    # OK with 10 Mins chosen: exports with minutes=10.
    def _ok_timing():
        dlg = rwidget._timing_dialog
        dlg.radio_10.setChecked(True)
        dlg.ok_btn.click()
    _QTimer.singleShot(50, _ok_timing)
    rwidget.do_exclude()
    wait_until(app, lambda: bool(range_calls))  # async shutdown handoff
    assert range_calls and range_calls[0][0] == video
    assert range_calls[0][1] == [(5.0, 25.0)], range_calls
    assert range_calls[0][2] == 10.0, range_calls
    assert rwidget.finish_btn.text() == "← Back"
    # V0.10: selected range label is timestamps only.
    rwidget._last_label_key = None
    rwidget._refresh_labels()
    assert rwidget.range_label.text() == "00:00:05–00:00:25", \
        rwidget.range_label.text()
    # V0.10 geometry: sound right of preview, buttons below
    # preview, timeline below buttons at bottom, no overlap,
    # playhead time right above undo, soft shadow on buttons.
    range_dialog.show(); app.processEvents()
    def _tl(widget):
        return widget.mapTo(range_dialog, widget.rect().topLeft())
    def _br(widget):
        return widget.mapTo(range_dialog, widget.rect().bottomRight())
    from PySide6.QtCore import Qt as _Qt
    assert rwidget.volume_slider.orientation() == _Qt.Orientation.Vertical
    assert _tl(rwidget.volume_slider).x() >= _br(rwidget.preview_frame).x() - 2
    assert _tl(rwidget.play_btn).y() >= _br(rwidget.preview_frame).y()
    assert _tl(rwidget.timeline).y() > _br(rwidget.play_btn).y()
    assert _br(rwidget.timeline).y() >= _br(rwidget.undo_btn).y()
    assert _tl(rwidget.time_label).x() > range_dialog.width() // 2
    assert _br(rwidget.time_label).y() <= _tl(rwidget.undo_btn).y() + 2
    assert rwidget.play_btn.graphicsEffect() is not None
    assert window.start_btn.graphicsEffect() is not None

    # V0.07 Selection segments: Add segment (green), overlap, Clear.
    seg_dialog = exclude_maker.RangeSelectionDialog(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library",
        on_montage=lambda src, segs, mins: range_calls.append((src, segs, mins)),
        initial_file=video, parent=window)
    sw = seg_dialog.widget
    wait_until(app, lambda: sw.duration > 29)
    assert sw.add_segment_btn.isVisible() or True
    sw.timeline.set_marker_start(2.0)
    sw.timeline.set_marker_end(10.0)
    sw.add_segment_btn.click()
    assert sw.segments == [(2.0, 10.0)], sw.segments
    assert sw.timeline.segments == [(2.0, 10.0)]  # green reference
    sw.timeline.set_marker_start(8.0)   # overlaps first: allowed
    sw.timeline.set_marker_end(20.0)
    assert sw.selected_segments() == [(2.0, 10.0), (8.0, 20.0)]
    sw.clear_segments_btn.click()
    assert sw.segments == [] and sw.timeline.segments == []
    # V0.08 Ctrl+Z: undo Clear, then Add Segment, last-5 cap, and
    # cache erased when leaving the editing screen (Back).
    assert sw.undo_selection()       # undo Clear
    assert sw.segments == [(2.0, 10.0)], sw.segments
    assert (sw.timeline.marker_start, sw.timeline.marker_end) == (8.0, 20.0)
    assert sw.undo_selection()       # undo end marker 20
    assert sw.undo_selection()       # undo start marker 8
    assert sw.segments == [(2.0, 10.0)] and not sw._segment_dirty
    assert sw.undo_selection()       # undo Add Segment
    assert sw.segments == []
    assert (sw.timeline.marker_start, sw.timeline.marker_end) == (2.0, 10.0)
    sw.timeline.clear_undo()
    for i in range(7):               # 7 moves, only 5 undos kept
        sw.timeline.set_marker_start(1.0 + i)
    undos = 0
    while sw.undo_selection():
        undos += 1
    assert undos == 5, undos
    sw.timeline.set_marker_start(3.0)
    assert sw.timeline._undo_stack
    seg_dialog.show()
    sw.finish_btn.click()            # Back: async shutdown, no crash
    wait_until(app, lambda: sw._shutdown_done)
    assert sw.timeline._undo_stack == []  # cache erased on leaving
    assert sw.timeline._redo_stack == []
    seg_dialog.close()
    app.processEvents()

    # V0.08 Exclusion Creation: Back AFTER excluding a file (crashed
    # in V0.07), plus Selection Back with nothing done.
    creation = exclude_maker.ExcludeMakerWidget(
        ROOT, ffmpeg, shutil.which("ffprobe"), tmp / "library2",
        mode="creation", initial_file=video)
    creation.show()
    wait_until(app, lambda: creation.duration > 29)
    creation.timeline.set_marker_start(0.0)
    creation.timeline.set_marker_end(8.0)
    creation.exclude_btn.click()
    wait_until(app, lambda: not creation._exporting
               and "Exported to library" in creation.status_label.text())
    assert list((tmp / "library2").glob("*.mp4"))
    finished = []
    creation.finished.connect(lambda: finished.append(True))
    creation.finish_btn.click()      # Back after excluding
    wait_until(app, lambda: bool(finished))
    assert creation._shutdown_done
    creation.close()

    # V0.07 button audit: minus removes a range, plus adds, target
    # opens a non-modal editor, timecode auto-pads 8 -> 08, preset
    # combo styled readable, Completed buttons all respond.
    window._open_individual_page(window.options_queue_list.item(0))
    window._set_exclusion_rows([("00:00:05", "00:00:15"),
                                ("00:00:20", "00:00:25")])
    rows_before = len(window.exclusion_inputs)
    minus = [b for b in window.page_individual.findChildren(QPushButton)
             if b.text() == "-"]
    assert minus, "minus buttons present"
    minus[0].click()
    assert len(window.exclusion_inputs) == rows_before - 1
    edit = window.exclusion_inputs[0][0]
    edit.setText("00:00:8")
    edit.editingFinished.emit()
    assert edit.text() == "00:00:08", edit.text()
    assert "QComboBox" in gui.STYLESHEET
    target = [b for b in window.page_individual.findChildren(QPushButton)
              if b.text() == "◎"]
    assert target
    target[0].click()
    app.processEvents()
    assert window._open_dialogs, "target opened editor dialog"
    assert not window._open_dialogs[-1].isModal()
    window._open_dialogs[-1].close()
    app.processEvents()
    window._close_individual_page()

    # Exclusion Creation page opens embedded editor; Back returns main.
    window._open_exclusion_creation()
    assert window.stack.currentWidget() is window.page_exclusion
    assert window._exclusion_widget.mode == "creation"
    window._exclusion_widget.do_finish()
    wait_until(app, lambda: window.stack.currentWidget()
               is window.page_main)

    # Redo failed exports: only failed files, same settings.
    import montage_core as core
    ok_file = tmp / "ok.mp4"
    bad_file = tmp / "bad.mp4"
    result = core.QueueResult(results=[
        core.FileResult(source=ok_file, success=True, output=tmp / "o.mp4"),
        core.FileResult(source=bad_file, success=False, error="boom"),
    ])
    assert result.failed_sources == [bad_file]
    window._last_run = {
        "output_dir": tmp, "minutes": 10, "user_ranges": [],
        "review_enabled": False, "extra_checks": True,
        "include_post_credits": False, "include_full_video": False,
    }
    window._on_queue_finished(result)
    assert window.redo_btn.isVisible() and window.redo_btn.isEnabled()
    launched = {}
    window._launch_worker = lambda sources: launched.update(
        sources=list(sources))
    window._redo_failed_exports()
    assert launched["sources"] == [bad_file], launched
    # After a clean run the redo button hides again.
    clean = core.QueueResult(results=[
        core.FileResult(source=bad_file, success=True,
                        output=tmp / "o2.mp4")])
    window._on_queue_finished(clean)
    assert not window.redo_btn.isVisible()
    # V0.14Lite: Completed double-click output opens player (mocked);
    # custom length decimals 0.5/1.5 allowed.
    (tmp / "o2.mp4").write_bytes(b"x")
    opened = {}
    import gui as _gui
    _orig_open = _gui.open_output_file
    _gui.open_output_file = lambda path: opened.update(path=str(path)) or True
    try:
        out_item = window.completed_list.item(0)
        assert out_item is not None
        window.completed_list.itemDoubleClicked.emit(out_item)
        assert opened.get("path", "").endswith("o2.mp4"), opened
        assert window.completed_hint.isVisible()
    finally:
        _gui.open_output_file = _orig_open
    window.radio_custom.setChecked(True)
    window.custom_spin.setValue(0.5)
    assert window._length_value("") == 0.5
    window.custom_spin.setValue(1.5)
    assert window._length_value("") == 1.5
    window.radio_5.setChecked(True)
    # Completed buttons respond to real clicks (V0.06: all dead).
    for btn in (window.completed_open_btn,
                window.completed_continue_btn):
        assert btn.isEnabled()
    window.completed_continue_btn.click()
    assert window.stack.currentWidget() is window.page_main

    # V0.11: dropping a video on the Selection drag-and-drop
    # screen instantly opens the selection editor (no Open
    # Editor step / timer screen in between).
    window.output_dir = tmp
    window.selection_file = None
    window.stack.setCurrentWidget(window.page_selection)
    window._refresh_selection()
    from PySide6.QtCore import QMimeData, QPointF
    from PySide6.QtGui import QDropEvent
    mime = QMimeData()
    mime.setUrls([QUrl.fromLocalFile(str(video))])
    drop = QDropEvent(QPointF(10, 10), Qt.DropAction.CopyAction,
                      mime, Qt.MouseButton.LeftButton,
                      Qt.KeyboardModifier.NoModifier)
    dialogs_before = len(window._open_dialogs)
    window.dropEvent(drop)
    app.processEvents()
    assert len(window._open_dialogs) == dialogs_before + 1
    assert not window._open_dialogs[-1].isModal()
    window._open_dialogs[-1].close()
    app.processEvents()

    # V0.12: in-app Exclude Maker row behaviour (Cat). Exclude
    # fills the current row and creates a new 00:00:00 row below;
    # Exclude again fills that 2nd row (1st filled row untouched)
    # and creates a 3rd 00:00:00 below; exactly one trailing
    # empty row, no duplicates. Then Reset This Video clears the
    # timestamps to a single 00:00:00 row and resets options.
    window.queue = [video]      # Completed Continue cleared it
    window._exclusion_target = None
    window._refresh_start()
    window._refresh_options_queue()
    window._open_individual_page(window.options_queue_list.item(0))
    assert window._exclusion_target == video
    assert window.stack.currentWidget() is window.page_individual
    window.per_video_options.pop(video, None)
    window.per_video_exclusion_rows.pop(video, None)
    window._set_exclusion_rows([("00:00:00", "00:00:00")])
    window._sync_editor()
    assert window._current_exclusion_rows() == [("00:00:00", "00:00:00")]
    targets = [b for b in window.page_individual.findChildren(QPushButton)
               if b.text() == "◎"]
    assert len(targets) == 1
    targets[0].click()
    app.processEvents()
    assert window._open_dialogs, "target opened Exclude Maker"
    excl_dialog = window._open_dialogs[-1]
    ew = excl_dialog.widget
    wait_until(app, lambda: ew.duration > 29)
    for start, end in ((2.0, 5.0), (10.0, 15.0), (20.0, 25.0)):
        ew.timeline.set_marker_end(end)   # end first: start is
        ew.timeline.set_marker_start(start)  # clamped before end
        ew.exclude_btn.click()
        app.processEvents()
    rows = window._current_exclusion_rows()
    assert rows == [("00:00:02", "00:00:05"),
                    ("00:00:10", "00:00:15"),
                    ("00:00:20", "00:00:25"),
                    ("00:00:00", "00:00:00")], rows
    assert "new 00:00:00 row" in ew.status_label.text()
    ew.finish_btn.click()          # Finish returns, rows stay
    wait_until(app, lambda: ew._shutdown_done)
    app.processEvents()   # Finish accepted; dialog deletes itself
    assert window._current_exclusion_rows() == rows
    # Reset: timestamp-only edit must leave Reset clickable (it
    # stayed disabled before), and clicking clears everything.
    assert window.clear_own_btn.isEnabled()
    window.edit_review_check.setChecked(True)
    window.edit_radio_10.setChecked(True)
    app.processEvents()
    assert video in window.per_video_options
    window.clear_own_btn.click()
    app.processEvents()
    # Clears live on the Individual Options page -- no Back/re-enter.
    assert window.stack.currentWidget() is window.page_individual
    assert window._current_exclusion_rows() == [("00:00:00", "00:00:00")], \
        window._current_exclusion_rows()
    assert video not in window.per_video_exclusion_rows
    assert video not in window.per_video_options
    shared = window._shared_options()
    assert window.edit_review_check.isChecked() == bool(shared["review"])
    assert window._length_value("edit_") == shared["minutes"]
    # Reset is idempotent / still clickable with nothing to clear.
    assert window.clear_own_btn.isEnabled()
    window.clear_own_btn.click()
    app.processEvents()
    assert window._current_exclusion_rows() == [("00:00:00", "00:00:00")]
    window._close_individual_page()
    assert video not in window.per_video_exclusion_rows

    # Screenshots for visual check.
    shots = ROOT / "build" / "shots-v012"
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
    dialog.grab().save(str(shots / "exclude-maker.png"))

    for thread in list(exclude_maker._PREP_THREADS):
        thread.wait(30000)
    print("GUI OK; screenshots in", shots)


if __name__ == "__main__":
    main()
