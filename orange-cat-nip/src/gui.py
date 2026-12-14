"""GUI for Video Trimmer (PySide6).

Same UI family as Episode to Montage: dark navy purple base, muted
purple panels, vivid orange (#FF7900) accents standing out, white
words, pawprint / cat-head rounded buttons.

Launch flow: main screen with Auto Trim / Manual Trim /
Output Folder / Settings. Output folder must be set before
either trim mode unlocks. Auto Trim = drag/drop queue + Trim now;
Manual Trim = libmpv editor, mark start/end, keep between.
Completion sound + frame buffer live in Settings.
Progress/cancel, Completed screen with meow,
Continue/Quit, Open Output Folder and Redo Failed Exports.
Completed screen (V0.12): double-click an output name to open it
in the default player; Open Output Folder is kept on Windows.
Two-startings popup asks which starting to use; the queue waits.

Vertical branch (maintained alongside the normal build for Cat's
vertical testing; V0.09 ships both orientations as two folders in
one zip): when a ``vertical.json`` marker
file sits beside this code (or VIDEO_TRIMMER_VERTICAL=1), the same
app runs in a tall narrow phone-format window (~9:19.5) with
stacked, full-width, touch-friendly controls. Every feature is
identical; only the layout changes. Future trimmer changes must
be checked in BOTH layouts.
"""

from __future__ import annotations

import os
import sys
import tempfile
import threading
from pathlib import Path

from PySide6.QtCore import QEvent, Qt, QThread, Signal, QSize, QTimer, QUrl
from PySide6.QtGui import QColor, QDesktopServices, QKeySequence, QShortcut
from PySide6.QtWidgets import (
    QApplication, QDialog, QFileDialog, QGridLayout, QHBoxLayout, QLabel,
    QListWidget, QListWidgetItem, QMainWindow, QMessageBox, QProgressBar,
    QGraphicsDropShadowEffect, QPushButton, QSizePolicy, QSlider,
    QSpinBox, QStackedWidget,
    QVBoxLayout, QWidget,
)

import trimmer_core as core
from preview import PreviewWidget, TimelineWidget
from theme import (  # noqa: F401
    NAVY_PURPLE, PANEL_PURPLE, MUTED_PURPLE, ORANGE, ORANGE_HOVER,
    ORANGE_DARK, WHITE, SOFT_WHITE, STYLESHEET, TOOLTIP_DELAY_MS,
    HelpTooltipStyle, help_checkbox, _paw_pixmap, _cat_head_pixmap,
    paw_icon, cat_icon, app_icon, play_sound, transport_icon,
)

APP_DIR = Path(__file__).resolve().parent

# Vertical phone-format branch: marker file in the portable folder
# (shipped only in the 0.06vertical zip) or env override for tests.
VERTICAL = (os.environ.get("VIDEO_TRIMMER_VERTICAL") == "1"
            or (APP_DIR / "vertical.json").is_file())

# Extra stylesheet layered on the shared theme in vertical mode:
# bigger touch targets, slightly larger words, phone-like density.
VERTICAL_STYLESHEET = """
QWidget { font-size: 15px; }
QLabel#title { font-size: 27px; }
QLabel#subtitle { font-size: 14px; }
QLabel#completedTitle { font-size: 34px; }
QPushButton { min-height: 34px; padding: 12px 16px; border-radius: 24px; }
QPushButton#roundTransport {
    border-radius: 31px;
    min-width: 58px; min-height: 58px;
    max-width: 58px; max-height: 58px;
}
QPushButton#roundCorner {
    border-radius: 24px;
    min-width: 44px; min-height: 44px;
    max-width: 44px; max-height: 44px;
}
QPushButton#primary { min-height: 36px; padding: 14px 20px; }
QPushButton#menu { font-size: 20px; padding: 18px 20px; min-height: 50px; }
QPushButton#menuPrimary { font-size: 21px; padding: 18px 20px; min-height: 50px; }
QListWidget::item { padding: 12px 10px; }
QSpinBox { min-height: 34px; }
QSlider::groove:horizontal { height: 10px; border-radius: 5px;
    background-color: #4A3785; }
QSlider::handle:horizontal { width: 30px; height: 30px; margin: -11px 0;
    border-radius: 15px; background-color: #FF7900; }
"""


def open_output_file(path):
    """Open a finished output in the OS default player.

    Windows: ``os.startfile`` (the shell association, i.e. the
    default player). Elsewhere / fallback: QDesktopServices.
    Returns True if the open was handed to the OS. Module-level
    so tests can mock it without launching a real player.
    """
    path = Path(path)
    if sys.platform.startswith("win") and hasattr(os, "startfile"):
        try:
            os.startfile(str(path))  # noqa: S606 - user output file
            return True
        except OSError:
            pass  # fall through to QDesktopServices
    return bool(QDesktopServices.openUrl(QUrl.fromLocalFile(str(path))))


def soften_button(btn):
    """Soft nicer buttons (Cat): gentle drop shadow under every
    button, matching the soft 3D orange reference style."""
    shadow = QGraphicsDropShadowEffect(btn)
    shadow.setBlurRadius(14)
    shadow.setOffset(0, 4)
    shadow.setColor(QColor(0, 0, 0, 110))
    btn.setGraphicsEffect(shadow)
    return btn


class TrimWorker(QThread):
    progress = Signal(float, str)
    two_startings_requested = Signal(object)  # dict; GUI must answer
    finished_queue = Signal(object)           # core.QueueResult

    def __init__(self, sources, output_dir, ffmpeg, ffprobe, parent=None,
                 buffer_frames=core.DEFAULT_BUFFER_FRAMES, manual=None):
        super().__init__(parent)
        self.manual = manual  # (source, start, end) for Manual Trim
        self.sources = sources
        self.output_dir = output_dir
        self.ffmpeg = ffmpeg
        self.ffprobe = ffprobe
        self.buffer_frames = buffer_frames
        self.cancel_event = threading.Event()
        self._answer_event = threading.Event()
        self._answer = None

    def cancel(self):
        self.cancel_event.set()
        self._answer_event.set()  # unblock a pending two-startings popup

    def answer_two_startings(self, choice):
        self._answer = choice
        self._answer_event.set()

    def _two_startings_cb(self, source, info, two):
        self._answer_event.clear()
        self._answer = None
        self.two_startings_requested.emit({
            "source": source, "info": info, "two": two,
        })
        self._answer_event.wait()
        if self.cancel_event.is_set():
            raise core.CancelledError()
        return self._answer

    def run(self):
        if self.manual is not None:
            source, start, end = self.manual
            try:
                one = core.process_manual(
                    source, self.output_dir, self.ffmpeg, self.ffprobe,
                    start, end,
                    progress_cb=lambda f: self.progress.emit(
                        f, f"Manual trimming: {Path(source).name}"),
                    cancel_event=self.cancel_event)
                result = core.QueueResult(results=[one])
            except core.CancelledError:
                result = core.QueueResult(cancelled=True)
            self.finished_queue.emit(result)
            return
        result = core.process_queue(
            self.sources, self.output_dir, self.ffmpeg, self.ffprobe,
            two_startings_cb=self._two_startings_cb,
            progress_cb=lambda frac, msg: self.progress.emit(frac, msg),
            cancel_event=self.cancel_event,
            buffer_frames=self.buffer_frames,
        )
        self.finished_queue.emit(result)


class TwoStartingsDialog(QDialog):
    """Preview affected portion +5s (libmpv); choose Start A/B/skip.

    Shown NON-modally by the main window: modal dialogs could open
    behind it on Windows (native preview z-order), leaving every
    main-window button dead (montage V0.06 lesson)."""

    def __init__(self, parent, source, info, two, ffmpeg):
        super().__init__(parent)
        self.setWindowTitle("Two startings?")
        if VERTICAL:
            self.resize(500, 1083)  # ~9:19.5 phone format
            self.setMinimumSize(400, 720)
        else:
            self.resize(820, 680)
        self.choice = None
        self._answered = False
        layout = QVBoxLayout(self)
        layout.setContentsMargins(20, 18, 20, 18) if VERTICAL else \
            layout.setContentsMargins(24, 20, 24, 20)
        layout.setSpacing(12)
        start, end = core.two_startings_preview_range(two, info.duration)
        self.preview_start, self.preview_end = start, end
        self._source = source
        text = QLabel(
            f"The front of {source.name} looks like it has two "
            f"startings, so it has not been cut yet.\n\n"
            f"Start A — at {core.format_timecode(two.first.start)} "
            f"in the source\n"
            f"{two.pause:.1f} seconds of pause.\n"
            f"Start B — at {core.format_timecode(two.second.start)} "
            f"in the source\n\n"
            f"Preview below shows the affected portion plus "
            f"5 seconds ({core.format_timecode(start)}–"
            f"{core.format_timecode(end)}). "
            f"Should the finished video begin from Start A or Start B?")
        text.setWordWrap(True)
        layout.addWidget(text)
        self.preview = PreviewWidget(ffmpeg=ffmpeg)
        # Audio slider to the side of the preview (both
        # orientations), never overlapping it.
        self.volume = QSlider(Qt.Orientation.Vertical)
        self.volume.setRange(0, 100); self.volume.setValue(80)
        self.volume.setToolTip("Preview volume")
        self.volume.valueChanged.connect(self.preview.set_volume)
        vol_icon = QLabel("\U0001f50a")
        vol_icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        vol_box = QVBoxLayout(); vol_box.setSpacing(6)
        vol_box.addWidget(vol_icon); vol_box.addWidget(self.volume, 1)
        preview_row = QHBoxLayout(); preview_row.setSpacing(10)
        preview_row.addWidget(self.preview, 1)
        preview_row.addLayout(vol_box)
        layout.addLayout(preview_row, 1)
        self.status = QLabel("Preview loading")
        self.status.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.preview.status_changed.connect(self.status.setText)
        layout.addWidget(self.status)
        self.play_btn = QPushButton()
        self.play_btn.setObjectName("roundTransport")
        self.play_btn.setIcon(transport_icon("play"))
        self.play_btn.setIconSize(QSize(38, 38))
        self.play_btn.setFixedSize(62 if VERTICAL else 60,
                                   62 if VERTICAL else 60)
        self.play_btn.setToolTip("Play preview")
        self.play_btn.setAccessibleName("Play preview")
        self.play_btn.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        self.play_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.play_btn.clicked.connect(self.preview.toggle)
        self.preview.playing_changed.connect(self._playing_changed)
        soften_button(self.play_btn)
        layout.addWidget(self.play_btn, 0,
                         Qt.AlignmentFlag.AlignCenter)
        row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        self.btn_a = QPushButton("Start A (Starting 1)")
        self.btn_a.setObjectName("primary")
        self.btn_a.clicked.connect(lambda: self._choose(1))
        self.btn_b = QPushButton("Start B (Starting 2)")
        self.btn_b.setObjectName("primary")
        self.btn_b.clicked.connect(lambda: self._choose(2))
        self.btn_skip = QPushButton("Skip This File")
        self.btn_skip.clicked.connect(lambda: self._choose(None))
        if VERTICAL:
            for btn in (self.btn_a, self.btn_b, self.btn_skip):
                btn.setMinimumHeight(60)
        for btn in (self.btn_a, self.btn_b, self.btn_skip):
            soften_button(btn)
        row.addWidget(self.btn_a); row.addWidget(self.btn_b)
        row.addWidget(self.btn_skip)
        layout.addLayout(row)
        for keys, handler in (
                ("Left", lambda: self.preview.seek(
                    max(self.preview_start, self.preview.position - 5))),
                ("Right", lambda: self.preview.seek(
                    min(self.preview_end, self.preview.position + 5))),
                ("Space", self.preview.toggle)):
            shortcut = QShortcut(QKeySequence(keys), self)
            shortcut.setContext(Qt.ShortcutContext.ApplicationShortcut)
            shortcut.activated.connect(handler)
        # Load after the dialog is visible so libmpv gets a real
        # native window handle.
        QTimer.singleShot(0, lambda: self.preview.load(
            self._source, start=self.preview_start,
            end=self.preview_end, autoplay=True))

    def _playing_changed(self, playing):
        # Play button turns to pause while the preview is playing.
        self.play_btn.setIcon(
            transport_icon("pause" if playing else "play"))
        self.play_btn.setToolTip(
            "Pause preview" if playing else "Play preview")
        self.play_btn.setAccessibleName(
            "Pause preview" if playing else "Play preview")

    def _choose(self, choice):
        if self._answered:
            return
        self.choice = choice
        self._answered = True
        # Deferred: terminate libmpv off GUI thread, then close
        # (montage V0.08 Back-crash fix).
        self.preview.shutdown_async(lambda: self.accept())

    def closeEvent(self, event):
        if getattr(self, "_close_deferred", False):
            super().closeEvent(event); return
        if self.preview.mpv is not None:
            event.ignore()
            self._close_deferred = True
            self.preview.shutdown_async(lambda: self.close())
            return
        super().closeEvent(event)


class _WaveformThread(QThread):
    """Extract/cache the detailed timeline waveform off the GUI thread."""
    ready = Signal(object, object)  # source Path, peaks

    def __init__(self, source, ffmpeg, duration):
        super().__init__(None)
        self.source, self.ffmpeg, self.duration = source, ffmpeg, duration

    def run(self):
        self.ready.emit(self.source, core.waveform_peaks(
            self.source, self.ffmpeg, self.duration))


_WAVEFORM_THREADS = set()


class _ProbeThread(QThread):
    """ffprobe off GUI thread: sync probe froze Manual Trim load
    as Not Responding on Windows (V0.08)."""
    ready = Signal(object, object, object)  # path, info, error str
    def __init__(self, path, ffprobe):
        super().__init__(None)
        self.path, self.ffprobe = path, ffprobe
    def run(self):
        try:
            self.ready.emit(self.path,
                            core.probe_video(self.path, self.ffprobe), "")
        except Exception as exc:
            self.ready.emit(self.path, None, str(exc))

_PROBE_THREADS = set()


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("Video Trimmer Vertical" if VERTICAL
                            else "Video Trimmer")
        self.setWindowIcon(app_icon())
        if VERTICAL:
            self.resize(500, 1083)  # ~9:19.5 phone format
            self.setMinimumSize(400, 720)
        else:
            self.resize(1180, 880)
            self.setMinimumSize(1020, 700)
        self.setAcceptDrops(True)

        self.settings = core.load_settings(APP_DIR)
        self.queue: list[Path] = []
        self.output_dir: Path | None = None
        saved_output = self.settings.get("output_dir")
        if saved_output and Path(saved_output).is_dir():
            self.output_dir = Path(saved_output)
        self.worker: TrimWorker | None = None
        self._failed_sources: list[Path] = []
        self._last_output_dir: Path | None = None
        self._open_dialogs = []
        self._last_job = None  # ("auto", sources) | ("manual", (src,a,b))
        self.manual_source: Path | None = None
        self.manual_duration = 0.0
        self._manual_playing = False
        self._seek_timer = QTimer(self)
        self._seek_timer.setInterval(40); self._seek_timer.setSingleShot(True)
        self._seek_timer.timeout.connect(self._apply_manual_seek)
        self._pending_seek = None

        try:
            self.ffmpeg = core.find_tool("ffmpeg", APP_DIR)
            self.ffprobe = core.find_tool("ffprobe", APP_DIR)
            self._tools_error = ""
        except core.TrimmerError as exc:
            self.ffmpeg = self.ffprobe = ""
            self._tools_error = str(exc)

        self.stack = QStackedWidget()
        self.setCentralWidget(self.stack)
        self.page_home = self._build_home_page()
        self.page_trim = self._build_trim_page()
        self.page_manual = self._build_manual_page()
        self.page_settings = self._build_settings_page()
        self.page_progress = self._build_progress_page()
        self.page_completed = self._build_completed_page()
        # Backwards-compatible alias: the old single start page is now
        # the Trim screen.
        self.page_start = self.page_trim
        self.page_sound = self.page_settings
        for page in (self.page_home, self.page_trim, self.page_manual,
                     self.page_settings,
                     self.page_progress, self.page_completed):
            self.stack.addWidget(page)
        self.stack.setCurrentWidget(self.page_home)
        self._install_manual_shortcuts()
        self._refresh_start()
        if self._tools_error:
            QMessageBox.warning(self, "Missing tools", self._tools_error)

    # -- helpers -----------------------------------------------------------
    def _header(self, layout, title, subtitle=""):
        row = QHBoxLayout()
        badge = QLabel()
        badge_size = 44 if VERTICAL else 56
        badge.setPixmap(_cat_head_pixmap(badge_size, ORANGE))
        badge.setFixedSize(badge_size + 4, badge_size + 4)
        row.addWidget(badge)
        titles = QVBoxLayout()
        label = QLabel(title)
        label.setObjectName("title")
        label.setWordWrap(True)
        titles.addWidget(label)
        if subtitle:
            sub = QLabel(subtitle)
            sub.setObjectName("subtitle")
            sub.setWordWrap(True)
            titles.addWidget(sub)
        row.addLayout(titles, 1)
        layout.addLayout(row)

    def _activate_window(self):
        """Bring main window front, responsive (minimize/restore)."""
        if self.isMinimized():
            self.showNormal()
        self.show(); self.raise_(); self.activateWindow()

    def changeEvent(self, event):
        super().changeEvent(event)
        if event.type() == QEvent.Type.WindowStateChange:
            if not self.isMinimized():
                self.raise_(); self.activateWindow()

    def _show_dialog_nonmodal(self, dialog):
        """Never modal: a modal dialog behind the main window on
        Windows left every button dead (montage V0.06)."""
        dialog.setModal(False)
        dialog.setWindowFlag(Qt.WindowType.WindowStaysOnTopHint, True)
        dialog.setAttribute(Qt.WidgetAttribute.WA_DeleteOnClose, True)
        self._open_dialogs.append(dialog)
        dialog.finished.connect(
            lambda *_: self._open_dialogs.remove(dialog)
            if dialog in self._open_dialogs else None)
        dialog.show(); dialog.raise_(); dialog.activateWindow()
        return dialog

    def _goto(self, page):
        def _switch():
            self.stack.setCurrentWidget(page)
            for shortcut in getattr(self, "_manual_shortcuts", []):
                shortcut.setEnabled(page is self.page_manual)
            self._activate_window()
        if page is not self.page_manual and hasattr(self, "manual_preview"):
            # Leaving editing screen erases Ctrl+Z cache; preview
            # engine terminates off GUI thread and navigation is
            # deferred until gone (Back crash both orientations).
            if hasattr(self, "manual_timeline"):
                self.manual_timeline.clear_undo()
            if self.manual_preview.mpv is not None:
                self.manual_preview.shutdown_async(_switch)
                return
            self.manual_preview.shutdown()
        _switch()

    def _primary_button(self, text, icon=None):
        btn = QPushButton(text)
        btn.setObjectName("primary")
        btn.setIcon(icon or cat_icon())
        btn.setIconSize(QSize(26, 26))
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        soften_button(btn)
        if VERTICAL:
            btn.setMinimumHeight(58)
            btn.setSizePolicy(QSizePolicy.Policy.Expanding,
                              QSizePolicy.Policy.Fixed)
        return btn

    def _button(self, text, icon=None):
        btn = QPushButton(text)
        btn.setIcon(icon or paw_icon())
        btn.setIconSize(QSize(20, 20))
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        soften_button(btn)
        if VERTICAL:
            btn.setMinimumHeight(54)
            btn.setSizePolicy(QSizePolicy.Policy.Expanding,
                              QSizePolicy.Policy.Fixed)
        return btn


    def _round_button(self, kind, label, tooltip, corner=False):
        """Round orange media-player button, white icon, label under.

        Returns (column_widget, button, label_widget). No paw
        texture behind the button (Cat cancelled that)."""
        btn = QPushButton()
        btn.setObjectName("roundCorner" if corner else "roundTransport")
        btn.setIcon(transport_icon(kind))
        btn.setIconSize(QSize(30, 30) if corner else QSize(38, 38))
        btn.setToolTip(tooltip)
        btn.setAccessibleName(label.replace("\n", " "))
        btn.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        soften_button(btn)
        size = (48 if VERTICAL else 44) if corner else (62 if VERTICAL else 60)
        btn.setFixedSize(size, size)
        text = QLabel(label)
        text.setObjectName("transportLabel")
        text.setAlignment(Qt.AlignmentFlag.AlignCenter)
        column = QWidget()
        column.setObjectName("transparent")
        box = QVBoxLayout(column)
        box.setContentsMargins(0, 0, 0, 0)
        box.setSpacing(3)
        box.addWidget(btn, 0, Qt.AlignmentFlag.AlignCenter)
        box.addWidget(text)
        return column, btn, text

    # -- main screen -------------------------------------------------------
    def _menu_button(self, text, primary=False):
        btn = QPushButton(text)
        btn.setObjectName("menuPrimary" if primary else "menu")
        btn.setIcon(cat_icon() if primary else paw_icon())
        btn.setIconSize(QSize(30, 30))
        btn.setMinimumHeight(88 if VERTICAL else 72)
        if VERTICAL:
            btn.setSizePolicy(QSizePolicy.Policy.Expanding,
                              QSizePolicy.Policy.Fixed)
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        soften_button(btn)
        return btn

    def _build_home_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        if VERTICAL:
            layout.setContentsMargins(24, 28, 24, 28)
            layout.setSpacing(16)
        else:
            layout.setContentsMargins(40, 36, 40, 36)
            layout.setSpacing(16)
        self._header(layout, "Video Trimmer",
                     "Auto Trim removes blank silence front/back; "
                     "Manual Trim keeps the range you mark. Hybrid "
                     "MP4, all audio tracks, fully offline.")
        layout.addStretch(1)
        self.home_trim_btn = self._menu_button("Auto Trim", primary=True)
        self.home_trim_btn.clicked.connect(lambda: self._goto(self.page_trim))
        layout.addWidget(self.home_trim_btn)
        self.home_manual_btn = self._menu_button("Manual Trim", primary=True)
        self.home_manual_btn.clicked.connect(self._open_manual)
        layout.addWidget(self.home_manual_btn)
        self.home_gate_note = QLabel(
            "Set the output folder first to unlock Auto Trim and Manual Trim.")
        self.home_gate_note.setObjectName("note")
        self.home_gate_note.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.home_gate_note.setWordWrap(True)
        layout.addWidget(self.home_gate_note)
        output_btn = self._menu_button("Output Folder")
        output_btn.clicked.connect(self._choose_output)
        layout.addWidget(output_btn)
        self.home_output_label = QLabel("No output folder selected")
        self.home_output_label.setObjectName("note")
        self.home_output_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.home_output_label.setWordWrap(True)
        layout.addWidget(self.home_output_label)
        self.home_sound_btn = self._menu_button("Settings")
        self.home_sound_btn.clicked.connect(
            lambda: self._goto(self.page_settings))
        layout.addWidget(self.home_sound_btn)
        layout.addStretch(2)
        return page

    # -- trim screen -------------------------------------------------------
    def _build_trim_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        if VERTICAL:
            layout.setContentsMargins(20, 24, 20, 24)
            layout.setSpacing(14)
        else:
            layout.setContentsMargins(36, 30, 36, 30)
            layout.setSpacing(16)
        self._header(layout, "Auto Trim",
                     "Each video is trimmed separately, in queue "
                     "order, same filename out.")

        self.drop_label = QLabel("Drag & drop video files here")
        self.drop_label.setObjectName("dropZone")
        self.drop_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.drop_label.setWordWrap(True)
        self.drop_label.setMinimumHeight(170 if VERTICAL else 120)
        layout.addWidget(self.drop_label)

        open_btn = self._primary_button("Load Files\u2026")
        open_btn.clicked.connect(self._open_files)
        layout.addWidget(open_btn)

        queue_label = QLabel("Queue")
        queue_label.setObjectName("section")
        layout.addWidget(queue_label)
        self.queue_list = QListWidget()
        self.queue_list.setMinimumHeight(120)
        layout.addWidget(self.queue_list, 1)
        remove_btn = self._button("Remove Selected")
        remove_btn.clicked.connect(self._remove_selected)
        clear_btn = self._button("Clear Queue")
        clear_btn.clicked.connect(self._clear_queue)
        if VERTICAL:
            layout.addWidget(remove_btn)
            layout.addWidget(clear_btn)
        else:
            queue_row = QHBoxLayout()
            queue_row.setSpacing(12)
            queue_row.addWidget(remove_btn)
            queue_row.addWidget(clear_btn)
            queue_row.addStretch(1)
            layout.addLayout(queue_row)

        self.trim_output_label = QLabel("")
        self.trim_output_label.setObjectName("note")
        self.trim_output_label.setWordWrap(True)
        layout.addWidget(self.trim_output_label)

        back_btn = self._button("\u2190 Back")
        back_btn.clicked.connect(lambda: self._goto(self.page_home))
        self.trim_btn = self._primary_button("Trim now")
        if not VERTICAL:
            self.trim_btn.setMinimumWidth(240)
        self.trim_btn.clicked.connect(self._start_queue)
        if VERTICAL:
            layout.addWidget(self.trim_btn)
            layout.addWidget(back_btn)
        else:
            bottom = QHBoxLayout()
            bottom.setSpacing(12)
            bottom.addWidget(back_btn)
            bottom.addStretch(1)
            bottom.addWidget(self.trim_btn)
            layout.addLayout(bottom)
        return page

    # -- manual trim screen ------------------------------------------------
    def _build_manual_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        if VERTICAL:
            layout.setContentsMargins(16, 18, 16, 18)
            layout.setSpacing(10)
        else:
            layout.setContentsMargins(28, 22, 28, 22)
            layout.setSpacing(12)
        top = QHBoxLayout()
        badge = QLabel(); badge.setPixmap(_cat_head_pixmap(44, ORANGE))
        badge.setFixedSize(48, 48); top.addWidget(badge)
        title = QLabel("Manual Trim"); title.setObjectName("title")
        top.addWidget(title); top.addStretch(1)
        self.manual_load_btn = self._button("Load")
        self.manual_load_btn.clicked.connect(self._load_manual_file)
        self.manual_trim_btn = self._primary_button("Trim Now")
        self.manual_trim_btn.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        self.manual_trim_btn.setEnabled(False)
        self.manual_trim_btn.clicked.connect(self._start_manual)
        self.manual_back_btn = self._button("\u2190 Back")
        self.manual_back_btn.clicked.connect(self._manual_back)
        if VERTICAL:
            # Title row, then Load/Back side by side (touch-sized),
            # Trim Now full width under them.
            layout.addLayout(top)
            load_back = QHBoxLayout(); load_back.setSpacing(10)
            load_back.addWidget(self.manual_load_btn, 1)
            load_back.addWidget(self.manual_back_btn, 1)
            layout.addLayout(load_back)
            layout.addWidget(self.manual_trim_btn)
        else:
            top.addWidget(self.manual_load_btn)
            top.addWidget(self.manual_trim_btn)
            top.addWidget(self.manual_back_btn)
            layout.addLayout(top)
        self.manual_file_label = QLabel(
            "No video loaded — click Load or drag & drop a video here. "
            "Mark start and end; everything before start and after "
            "end is trimmed out.")
        self.manual_file_label.setWordWrap(True)
        layout.addWidget(self.manual_file_label)
        self.manual_preview = PreviewWidget(ffmpeg=self.ffmpeg)
        self.manual_preview.position_changed.connect(self._manual_position)
        self.manual_preview.playing_changed.connect(self._manual_playing_changed)
        self.manual_preview.status_changed.connect(
            lambda msg: self.manual_status.setText(msg))
        vol_icon = QLabel("\U0001f50a"); vol_icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        # Footage preview on top; audio slider to the SIDE of the
        # preview in both orientations, never overlapping it.
        # Buttons below the preview, timeline below the buttons.
        self.manual_volume = QSlider(Qt.Orientation.Vertical)
        self.manual_volume.setRange(0, 100); self.manual_volume.setValue(80)
        self.manual_volume.setToolTip("Preview volume")
        self.manual_volume.valueChanged.connect(self.manual_preview.set_volume)
        vol_box = QVBoxLayout(); vol_box.setSpacing(6)
        vol_box.addWidget(vol_icon); vol_box.addWidget(self.manual_volume, 1)
        preview_row = QHBoxLayout(); preview_row.setSpacing(10)
        preview_row.addWidget(self.manual_preview, 1)
        preview_row.addLayout(vol_box)
        layout.addLayout(preview_row, 1)
        # Media-player transport: seek bar, then a centred row of
        # round orange buttons with white icons (labels underneath).
        self.manual_seek = QSlider(Qt.Orientation.Horizontal)
        self.manual_seek.setObjectName("seekBar")
        self.manual_seek.setRange(0, 1000)
        self.manual_seek.setValue(0)
        self.manual_seek.setToolTip("Seek")
        self.manual_seek.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        self.manual_seek.valueChanged.connect(self._manual_seek_slider)
        layout.addWidget(self.manual_seek)
        play_col, self.manual_play_btn, self.manual_play_label = \
            self._round_button("play", "Play", "Play / pause preview")
        self.manual_play_btn.clicked.connect(self.manual_preview.toggle)
        restart_col, self.manual_restart_btn, _ = self._round_button(
            "restart", "Restart", "Reset markers to start and end")
        self.manual_restart_btn.clicked.connect(
            lambda: self.manual_timeline.reset_markers())
        snap_start_col, self.manual_snap_start_btn, _ = self._round_button(
            "snap_start", "Snap\nStart",
            "Snap start marker to the playhead ( [ )")
        self.manual_snap_start_btn.clicked.connect(
            lambda: self.manual_timeline.snap_start_to_playhead())
        snap_end_col, self.manual_snap_end_btn, _ = self._round_button(
            "snap_end", "Snap\nEnd",
            "Snap end marker to the playhead ( ] )")
        self.manual_snap_end_btn.clicked.connect(
            lambda: self.manual_timeline.snap_end_to_playhead())
        zoom_out_col, self.manual_zoom_out_btn, _ = self._round_button(
            "zoom_out", "Zoom \u2212", "Zoom timeline out")
        self.manual_zoom_out_btn.clicked.connect(
            lambda: self.manual_timeline.zoom_out())
        zoom_in_col, self.manual_zoom_in_btn, _ = self._round_button(
            "zoom_in", "Zoom +", "Zoom timeline in")
        self.manual_zoom_in_btn.clicked.connect(
            lambda: self.manual_timeline.zoom_in())
        # Buttons centred in the middle (both orientations; the
        # vertical row is catered to the phone width).
        transport = QHBoxLayout()
        transport.setSpacing(6 if VERTICAL else 14)
        transport.addStretch(1)
        for column in (play_col, restart_col, snap_start_col,
                       snap_end_col, zoom_out_col, zoom_in_col):
            transport.addWidget(column)
        transport.addStretch(1)
        layout.addLayout(transport)
        # Footage preview on top (above, stretched); waveform
        # timeline at the bottom, below the range/status labels.
        self.manual_range_label = QLabel("")
        self.manual_range_label.setWordWrap(False)  # single line (Cat)
        self.manual_range_label.setMinimumWidth(190)
        self.manual_range_label.setSizePolicy(
            QSizePolicy.Policy.Preferred, QSizePolicy.Policy.Fixed)
        self.manual_time_label = QLabel("00:00:00 / 00:00:00")
        # Keep timestamps in their original place (left, timestamps
        # only); playhead time on the right, above undo/redo.
        self.manual_time_label.setAlignment(
            Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        range_row = QHBoxLayout()
        range_row.addWidget(self.manual_range_label)
        range_row.addStretch(1)
        range_row.addWidget(self.manual_time_label)
        layout.addLayout(range_row)
        self.manual_status = QLabel("")
        self.manual_status.setObjectName("note")
        self.manual_status.setWordWrap(True)
        # Undo / redo round buttons at the top-right corner, directly
        # above the timeline (Cat's red-mark spot).
        undo_col, self.manual_undo_btn, _ = self._round_button(
            "undo", "Undo", "Undo timeline selection (Ctrl+Z)",
            corner=True)
        self.manual_undo_btn.clicked.connect(
            lambda: self.manual_timeline.undo())
        redo_col, self.manual_redo_btn, _ = self._round_button(
            "redo", "Redo", "Redo timeline selection (Ctrl+Shift+Z)",
            corner=True)
        self.manual_redo_btn.clicked.connect(
            lambda: self.manual_timeline.redo())
        status_row = QHBoxLayout()
        status_row.setSpacing(8)
        status_row.addWidget(self.manual_status, 1)
        status_row.addWidget(undo_col)
        status_row.addWidget(redo_col)
        layout.addLayout(status_row)
        self.manual_timeline = TimelineWidget()
        self.manual_timeline.changed.connect(self._refresh_manual_labels)
        self.manual_timeline.seek_requested.connect(self._manual_seek)
        layout.addWidget(self.manual_timeline)
        self._refresh_manual_labels()
        return page

    def _open_manual(self):
        self._goto(self.page_manual)
        if self.manual_source is not None:
            # Reload preview (native window was released on leaving).
            self.manual_preview.load(
                self.manual_source,
                start=self.manual_timeline.playhead)

    def _manual_back(self):
        """Back asks are-you-sure; confirming empties the editor so
        re-entering Manual Trim is a fresh screen."""
        if self.manual_source is not None:
            text = ("Are you sure you want to go back?\n\n"
                    "The loaded footage and your marked range will "
                    "be cleared from the editor.")
        else:
            text = "Are you sure you want to go back?"
        answer = QMessageBox.question(
            self, "Leave Manual Trim?", text,
            QMessageBox.StandardButton.Yes
            | QMessageBox.StandardButton.No,
            QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            return
        # Clear + navigate only after libmpv terminated off GUI
        # thread (Back crashed both orientations in V0.08).
        def _leave():
            self._clear_manual_editor_ui()
            self.stack.setCurrentWidget(self.page_home)
            for shortcut in getattr(self, "_manual_shortcuts", []):
                shortcut.setEnabled(False)
            self._activate_window()
        self.manual_preview.clear_async(_leave)

    def _clear_manual_editor(self):
        self.manual_preview.clear()
        self._clear_manual_editor_ui()

    def _clear_manual_editor_ui(self):
        self.manual_source = None
        self.manual_duration = 0.0
        self._manual_playing = False
        self._pending_seek = None
        self.manual_timeline.clear()  # also erases Ctrl+Z cache
        self.manual_file_label.setText(
            "No video loaded — click Load or drag & drop a video here. "
            "Mark start and end; everything before start and after "
            "end is trimmed out.")
        self.manual_range_label.setText("")
        self.manual_time_label.setText("00:00:00 / 00:00:00")
        self.manual_status.setText("")
        self._refresh_manual_labels()
        self.manual_play_btn.setIcon(transport_icon("play"))
        self.manual_play_label.setText("Play")
        self.manual_seek.blockSignals(True)
        self.manual_seek.setValue(0)
        self.manual_seek.blockSignals(False)
        self._refresh_start()

    def _load_manual_file(self):
        chosen, _ = QFileDialog.getOpenFileName(
            self, "Load a video to trim manually", "",
            "Videos (*.mp4 *.mkv *.avi *.mov *.wmv *.flv *.webm *.m4v "
            "*.mpg *.mpeg *.ts *.m2ts *.3gp);;All files (*.*)")
        if chosen:
            self._set_manual_source(Path(chosen))

    def _set_manual_source(self, path):
        if path.suffix.lower() not in core.VIDEO_EXTENSIONS or not path.is_file():
            QMessageBox.information(self, "No video loaded",
                                    "Please choose a video file.")
            return
        # Probe off GUI thread + Preview loading status: sync
        # ffprobe/engine creation froze window (Not Responding).
        self.manual_status.setText("Preview loading")
        self.manual_file_label.setText(path.name)
        self._manual_load_path = path
        thread = _ProbeThread(path, self.ffprobe)
        thread.ready.connect(self._manual_probe_ready)
        _PROBE_THREADS.add(thread)
        thread.finished.connect(lambda: _PROBE_THREADS.discard(thread))
        thread.start()

    def _manual_probe_ready(self, path, info, error):
        if getattr(self, "_manual_load_path", None) != path:
            return  # superseded / backed out
        if self.stack.currentWidget() is not self.page_manual:
            return
        if info is None:
            self.manual_status.setText("Preview loading")
            QMessageBox.warning(self, "Could not load video", error)
            return
        self.manual_source = path
        self.manual_duration = info.duration
        self.manual_file_label.setText(
            f"{path.name}   \u2022   {core.format_timecode(info.duration)}")
        self.manual_timeline.set_duration(info.duration)
        self.manual_timeline.set_waveform_loading(True)
        thread = _WaveformThread(path, self.ffmpeg, info.duration)
        thread.ready.connect(self._waveform_ready)
        _WAVEFORM_THREADS.add(thread)
        thread.finished.connect(
            lambda: _WAVEFORM_THREADS.discard(thread))
        thread.start()
        self.manual_preview.load(path, start=0.0)
        self._refresh_start(); self._refresh_manual_labels()

    def _manual_seek_slider(self, value):
        if self.manual_source is not None and self.manual_duration > 0:
            self.manual_timeline.set_playhead(
                value / 1000.0 * self.manual_duration, emit_seek=True)

    def _refresh_manual_labels(self):
        tl = self.manual_timeline
        if hasattr(self, "manual_seek"):
            frac = (tl.playhead / self.manual_duration
                    if self.manual_duration > 0 else 0.0)
            self.manual_seek.blockSignals(True)
            self.manual_seek.setValue(int(frac * 1000))
            self.manual_seek.blockSignals(False)
        if hasattr(self, "manual_undo_btn"):
            self.manual_undo_btn.setEnabled(bool(tl._undo_stack))
            self.manual_redo_btn.setEnabled(bool(tl._redo_stack))
        self.manual_time_label.setText(
            f"{core.format_timecode(tl.playhead)} / "
            f"{core.format_timecode(self.manual_duration)}")
        if self.manual_source is not None:
            # Just the timestamps, no explanation (Cat).
            self.manual_range_label.setText(
                f"{core.format_timecode(tl.marker_start)} \u2013 "
                f"{core.format_timecode(tl.marker_end)}")

    def _manual_position(self, seconds):
        # Don't fight an active scrub drag.
        if self.manual_timeline._drag is None:
            self.manual_timeline.set_playhead(seconds)
        self._refresh_manual_labels()

    def _manual_playing_changed(self, playing):
        self._manual_playing = playing
        # Play button turns to pause while the preview is playing.
        self.manual_play_btn.setIcon(
            transport_icon("pause" if playing else "play"))
        self.manual_play_label.setText("Pause" if playing else "Play")
        self.manual_play_btn.setToolTip(
            "Pause preview" if playing else "Play / pause preview")
        self.manual_play_btn.setAccessibleName(
            "Pause" if playing else "Play")

    def _manual_seek(self, seconds):
        self._pending_seek = seconds
        if not self._seek_timer.isActive():
            self._seek_timer.start()

    def _apply_manual_seek(self):
        if self._pending_seek is not None:
            self.manual_preview.seek(self._pending_seek, exact=False)
            self._pending_seek = None

    def _start_manual(self):
        if self._tools_error:
            QMessageBox.warning(self, "Missing tools", self._tools_error); return
        if self.manual_source is None or self.output_dir is None:
            QMessageBox.information(
                self, "Not ready",
                "Load a video and set the output folder first."); return
        self._last_output_dir = self.output_dir
        job = (self.manual_source, self.manual_timeline.marker_start,
               self.manual_timeline.marker_end)
        self._last_job = ("manual", job)
        self.manual_preview.shutdown_async(
            lambda: self._launch_worker([job[0]], manual=job))

    def _waveform_ready(self, source, peaks):
        if source == self.manual_source:
            self.manual_timeline.set_waveform(peaks)

    def _move_manual_playhead(self, step):
        if self.manual_source is not None:
            self.manual_timeline.set_playhead(
                self.manual_timeline.playhead + step, emit_seek=True)

    def _install_manual_shortcuts(self):
        """Application-wide shortcuts for Manual Trim.

        Plain keyPressEvent never fired on Cat's PC because focus sat
        on buttons / the volume slider / the native libmpv surface,
        which swallow arrow keys. QShortcut with application context
        fires regardless of focus; enabled only on the Manual page so
        Settings spinbox arrows keep working.
        """
        self._manual_shortcuts = []
        bindings = [
            ("Left", lambda: self._move_manual_playhead(-5)),
            ("Right", lambda: self._move_manual_playhead(5)),
            ("Shift+Left", lambda: self._move_manual_playhead(-30)),
            ("Shift+Right", lambda: self._move_manual_playhead(30)),
            ("Space", lambda: self.manual_preview.toggle()
             if self.manual_source is not None else None),
            ("[", lambda: self.manual_timeline.snap_start_to_playhead()),
            ("]", lambda: self.manual_timeline.snap_end_to_playhead()),
            # Ctrl+Z undo / Ctrl+Shift+Z redo, last 5 moves only.
            ("Ctrl+Z", lambda: self.manual_timeline.undo()),
            ("Ctrl+Shift+Z", lambda: self.manual_timeline.redo()),
        ]
        for keys, handler in bindings:
            shortcut = QShortcut(QKeySequence(keys), self)
            shortcut.setContext(Qt.ShortcutContext.ApplicationShortcut)
            shortcut.activated.connect(handler)
            shortcut.setEnabled(False)
            self._manual_shortcuts.append(shortcut)

    def keyPressEvent(self, event):
        if self.stack.currentWidget() is self.page_manual \
                and self.manual_source is not None:
            key = event.key()
            if event.matches(QKeySequence.StandardKey.Redo) or (
                    event.modifiers()
                    & Qt.KeyboardModifier.ControlModifier
                    and event.modifiers()
                    & Qt.KeyboardModifier.ShiftModifier
                    and key == Qt.Key.Key_Z):
                self.manual_timeline.redo(); event.accept(); return
            if event.matches(QKeySequence.StandardKey.Undo):
                self.manual_timeline.undo(); event.accept(); return
            if key == Qt.Key.Key_Space:
                self.manual_preview.toggle(); event.accept(); return
            if key == Qt.Key.Key_Left:
                self.manual_timeline.set_playhead(
                    self.manual_timeline.playhead - 5, emit_seek=True)
                event.accept(); return
            if key == Qt.Key.Key_Right:
                self.manual_timeline.set_playhead(
                    self.manual_timeline.playhead + 5, emit_seek=True)
                event.accept(); return
            if event.text() == "[":
                self.manual_timeline.snap_start_to_playhead(); return
            if event.text() == "]":
                self.manual_timeline.snap_end_to_playhead(); return
        super().keyPressEvent(event)

    # -- settings screen ---------------------------------------------------
    def _build_settings_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        if VERTICAL:
            layout.setContentsMargins(20, 24, 20, 24)
            layout.setSpacing(14)
        else:
            layout.setContentsMargins(36, 30, 36, 30)
            layout.setSpacing(16)
        self._header(layout, "Settings",
                     "Completion sound (meow) and frame buffer.")
        layout.addSpacing(12)

        sound_label = QLabel("Completion Sound")
        sound_label.setObjectName("section")
        layout.addWidget(sound_label)
        self.sound_label = QLabel()
        self.sound_label.setWordWrap(True)
        layout.addWidget(self.sound_label)
        choose_sound_btn = self._button("Upload My Sound\u2026")
        choose_sound_btn.setToolTip(
            "Upload a wav, mp3, or mp4 completion sound")
        choose_sound_btn.clicked.connect(self._choose_sound)
        builtin_btn = self._button("Use Built-in Meow")
        builtin_btn.clicked.connect(self._use_builtin_sound)
        test_btn = self._button("Test Sound")
        test_btn.clicked.connect(lambda: play_sound(self._sound_path()))
        if VERTICAL:
            layout.addWidget(choose_sound_btn)
            layout.addWidget(builtin_btn)
            layout.addWidget(test_btn)
        else:
            sound_row = QHBoxLayout()
            sound_row.setSpacing(12)
            sound_row.addWidget(choose_sound_btn)
            sound_row.addWidget(builtin_btn)
            sound_row.addWidget(test_btn)
            sound_row.addStretch(1)
            layout.addLayout(sound_row)

        layout.addSpacing(8)
        buffer_label = QLabel("Frame Buffer")
        buffer_label.setObjectName("section")
        layout.addWidget(buffer_label)
        buffer_note = QLabel(
            "Frames kept before the first content and after the "
            "last content. Saved automatically.")
        buffer_note.setObjectName("note")
        buffer_note.setWordWrap(True)
        layout.addWidget(buffer_note)
        self.buffer_spin = QSpinBox()
        self.buffer_spin.setRange(0, core.MAX_BUFFER_FRAMES)
        self.buffer_spin.setValue(core.get_buffer_frames(self.settings))
        self.buffer_spin.setMinimumWidth(90)
        if VERTICAL:
            self.buffer_spin.setMinimumHeight(56)
        self.buffer_spin.setToolTip(
            "Click to change how many frames of buffer are kept at "
            "the front and back. Saved automatically.")
        self.buffer_spin.valueChanged.connect(self._buffer_changed)
        reset_buffer_btn = self._button("Reset to Default (4)")
        reset_buffer_btn.clicked.connect(self._reset_buffer)
        if VERTICAL:
            layout.addWidget(self.buffer_spin)
            layout.addWidget(reset_buffer_btn)
        else:
            buffer_row = QHBoxLayout()
            buffer_row.setSpacing(12)
            buffer_row.addWidget(self.buffer_spin)
            buffer_row.addWidget(reset_buffer_btn)
            buffer_row.addStretch(1)
            layout.addLayout(buffer_row)

        layout.addStretch(1)
        back_btn = self._button("\u2190 Back")
        back_btn.clicked.connect(lambda: self._goto(self.page_home))
        if VERTICAL:
            layout.addWidget(back_btn)
        else:
            row = QHBoxLayout()
            row.addWidget(back_btn)
            row.addStretch(1)
            layout.addLayout(row)
        return page

    def _sound_path(self) -> Path:
        if self.settings.get("sound") == "custom":
            custom = APP_DIR / "custom_sound.wav"
            if custom.is_file():
                return custom
        return APP_DIR / "assets" / "meow.wav"

    def _refresh_start(self):
        self.queue_list.clear()
        for i, path in enumerate(self.queue, start=1):
            self.queue_list.addItem(QListWidgetItem(f"{i}.  {path.name}"))
        output_text = (str(self.output_dir) if self.output_dir
                       else "No output folder selected")
        self.home_output_label.setText(output_text)
        self.trim_output_label.setText(
            f"Output folder: {output_text}")
        # Same gate as the montage app: output folder must be set
        # before the trim option can be accessed.
        self.home_trim_btn.setEnabled(self.output_dir is not None)
        self.home_manual_btn.setEnabled(self.output_dir is not None)
        if hasattr(self, "manual_trim_btn"):
            self.manual_trim_btn.setEnabled(
                self.manual_source is not None
                and self.output_dir is not None)
        self.home_gate_note.setVisible(self.output_dir is None)
        self.sound_label.setText(
            "Custom sound" if self.settings.get("sound") == "custom"
            and (APP_DIR / "custom_sound.wav").is_file()
            else "Built-in meow")
        self.trim_btn.setEnabled(bool(self.queue)
                                 and self.output_dir is not None)

    def _add_files(self, paths):
        added = 0
        for raw in paths:
            path = Path(raw)
            if path.is_file() and path.suffix.lower() in core.VIDEO_EXTENSIONS:
                if path not in self.queue:
                    self.queue.append(path)
                    added += 1
        if added == 0 and paths:
            QMessageBox.information(
                self, "No videos added",
                "Please choose video files (mp4, mkv, avi, mov, …).")
        self._refresh_start()

    def _open_files(self):
        files, _ = QFileDialog.getOpenFileNames(
            self, "Load videos to trim", "",
            "Videos (*.mp4 *.mkv *.avi *.mov *.wmv *.flv *.webm *.m4v "
            "*.mpg *.mpeg *.ts *.m2ts *.3gp);;All files (*.*)")
        if files:
            self._add_files(files)

    def _remove_selected(self):
        rows = sorted({item.row() for item in
                       self.queue_list.selectedIndexes()}, reverse=True)
        for row in rows:
            if 0 <= row < len(self.queue):
                del self.queue[row]
        self._refresh_start()

    def _clear_queue(self):
        self.queue.clear()
        self._refresh_start()

    def _choose_output(self):
        start = str(self.output_dir) if self.output_dir else ""
        chosen = QFileDialog.getExistingDirectory(
            self, "Choose output folder", start)
        if chosen:
            self.output_dir = Path(chosen)
            self.settings["output_dir"] = chosen
            core.save_settings(APP_DIR, self.settings)
            self._refresh_start()

    def _choose_sound(self):
        chosen, _ = QFileDialog.getOpenFileName(
            self, "Choose completion sound", "",
            "Sound (*.wav *.mp3 *.mp4);;All files (*.*)")
        if not chosen:
            return
        try:
            core.prepare_custom_sound(chosen, APP_DIR, self.ffmpeg)
        except core.TrimmerError as exc:
            QMessageBox.warning(self, "Sound not accepted", str(exc))
            return
        self.settings["sound"] = "custom"
        core.save_settings(APP_DIR, self.settings)
        self._refresh_start()
        play_sound(self._sound_path())

    def _use_builtin_sound(self):
        self.settings["sound"] = "builtin"
        core.save_settings(APP_DIR, self.settings)
        self._refresh_start()
        play_sound(self._sound_path())

    def _buffer_changed(self, value):
        core.set_buffer_frames(self.settings, value)
        core.save_settings(APP_DIR, self.settings)

    def _reset_buffer(self):
        frames = core.reset_buffer_frames(self.settings)
        core.save_settings(APP_DIR, self.settings)
        self.buffer_spin.blockSignals(True)
        self.buffer_spin.setValue(frames)
        self.buffer_spin.blockSignals(False)

    def dragEnterEvent(self, event):
        if event.mimeData().hasUrls():
            event.acceptProposedAction()

    def dropEvent(self, event):
        paths = [url.toLocalFile() for url in event.mimeData().urls()
                 if url.isLocalFile()]
        if not paths:
            return
        if self.stack.currentWidget() is self.page_manual:
            self._set_manual_source(Path(paths[0]))
            return
        self._add_files(paths)
        if self.output_dir is not None:
            self._goto(self.page_trim)
        else:
            self._goto(self.page_home)
            QMessageBox.information(
                self, "Output folder needed",
                "Videos added to the queue. Set the output folder "
                "first to unlock Auto Trim and Manual Trim.")

    # -- progress page -----------------------------------------------------
    def _build_progress_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(20, 24, 20, 24) if VERTICAL else \
            layout.setContentsMargins(28, 24, 28, 24)
        layout.setSpacing(16)
        self._header(layout, "Trimming…", "You can minimize this window; trimming continues.")
        paw = QLabel()
        paw.setPixmap(_paw_pixmap(110, ORANGE))
        paw.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(paw)
        self.progress_bar = QProgressBar()
        self.progress_bar.setRange(0, 1000)
        self.progress_bar.setValue(0)
        layout.addWidget(self.progress_bar)
        self.progress_label = QLabel("Starting…")
        self.progress_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.progress_label.setWordWrap(True)
        layout.addWidget(self.progress_label)
        layout.addStretch(1)
        cancel_btn = self._button("Cancel")
        cancel_btn.clicked.connect(self._cancel_queue)
        if VERTICAL:
            layout.addWidget(cancel_btn)
        else:
            row = QHBoxLayout()
            row.addStretch(1)
            row.addWidget(cancel_btn)
            row.addStretch(1)
            layout.addLayout(row)
        return page

    # -- completed page ----------------------------------------------------
    def _build_completed_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(20, 24, 20, 24) if VERTICAL else \
            layout.setContentsMargins(28, 24, 28, 24)
        layout.setSpacing(16)
        paw = QLabel()
        paw.setPixmap(_paw_pixmap(120, ORANGE))
        paw.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(paw)
        title = QLabel("Completed")
        title.setObjectName("completedTitle")
        title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(title)
        # Hint for the double-click-to-open behaviour (V0.12).
        self.completed_hint = QLabel(
            "Double-click an output name to open it in your "
            "default player.")
        self.completed_hint.setObjectName("note")
        self.completed_hint.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.completed_hint.setWordWrap(True)
        layout.addWidget(self.completed_hint)
        # Output names as a list so each success can be
        # double-clicked open; failures carry no path and do
        # nothing on double-click.
        self.completed_list = QListWidget()
        self.completed_list.setWordWrap(True)
        self.completed_list.setSelectionMode(
            QListWidget.SelectionMode.SingleSelection)
        self.completed_list.setMinimumHeight(90)
        self.completed_list.itemDoubleClicked.connect(
            self._open_completed_item)
        layout.addWidget(self.completed_list, 1)
        # Plain-text mirror of the list (kept for tests/tools
        # that read the summary; not shown, the list is the UI).
        self.completed_summary = QLabel("")
        self.completed_summary.setVisible(False)
        layout.addWidget(self.completed_summary)
        open_folder_btn = self._button("Open Output Folder")
        self.completed_open_btn = open_folder_btn
        open_folder_btn.clicked.connect(self._open_output_folder)
        self.redo_btn = self._button("Redo Failed Exports")
        self.redo_btn.setToolTip(
            "Re-run only the files that failed, with the same settings")
        self.redo_btn.clicked.connect(self._redo_failed_exports)
        self.redo_btn.setVisible(False)
        continue_btn = self._primary_button("Continue")
        self.completed_continue_btn = continue_btn
        continue_btn.clicked.connect(self._continue_to_start)
        quit_btn = self._button("Quit")
        self.completed_quit_btn = quit_btn
        quit_btn.clicked.connect(self.close)
        if VERTICAL:
            layout.addWidget(open_folder_btn)
            layout.addWidget(self.redo_btn)
            layout.addWidget(continue_btn)
            layout.addWidget(quit_btn)
        else:
            row = QHBoxLayout()
            row.addStretch(1)
            row.addWidget(open_folder_btn)
            row.addWidget(self.redo_btn)
            row.addStretch(1)
            layout.addLayout(row)
            row2 = QHBoxLayout()
            row2.addStretch(1)
            row2.addWidget(continue_btn)
            row2.addWidget(quit_btn)
            row2.addStretch(1)
            layout.addLayout(row2)
        return page

    def _open_output_folder(self):
        folder = self._last_output_dir or self.output_dir
        if folder is not None and Path(folder).is_dir():
            QDesktopServices.openUrl(QUrl.fromLocalFile(str(folder)))

    def _set_completed_results(self, entries):
        """Fill the Completed list from (text, output_path|None)."""
        self.completed_list.clear()
        has_output = False
        for text, output in entries:
            item = QListWidgetItem(text)
            if output is not None:
                has_output = True
                item.setData(Qt.ItemDataRole.UserRole, str(output))
                item.setToolTip(
                    "Double-click to open in your default player\n"
                    f"{output}")
            self.completed_list.addItem(item)
        self.completed_summary.setText(
            "\n".join(text for text, _ in entries))
        self.completed_hint.setVisible(has_output)

    def _open_completed_item(self, item):
        """Double-click on a Completed output name -> default player."""
        if item is None:
            return False
        raw = item.data(Qt.ItemDataRole.UserRole)
        if not raw:
            return False  # failure / note row: nothing to open
        path = Path(raw)
        if not path.is_file():
            QMessageBox.information(
                self, "File not found",
                f"That output is no longer there:\n{path}")
            return False
        return open_output_file(path)

    def _continue_to_start(self):
        self.queue.clear()
        self._refresh_start()
        self._goto(self.page_home)

    _continue_to_home = _continue_to_start

    # -- two-startings popup ----------------------------------------------
    def _show_two_startings(self, payload):
        dialog = TwoStartingsDialog(
            self, payload["source"], payload["info"], payload["two"],
            self.ffmpeg)
        self._two_dialog = dialog
        def _answered(*_):
            if self.worker is not None:
                self.worker.answer_two_startings(dialog.choice)
            self._activate_window()
        dialog.finished.connect(_answered)
        self._show_dialog_nonmodal(dialog)

    # -- queue control -----------------------------------------------------
    def _start_queue(self):
        if self._tools_error:
            QMessageBox.warning(self, "Missing tools", self._tools_error)
            return
        if not self.queue or self.output_dir is None:
            QMessageBox.information(
                self, "Not ready",
                "Add at least one video and choose an output folder first.")
            return
        self._last_output_dir = self.output_dir
        self._last_job = ("auto", list(self.queue))
        self._launch_worker(list(self.queue))

    def _launch_worker(self, sources, manual=None):
        if hasattr(self, "manual_timeline"):
            self.manual_timeline.clear_undo()
        self.worker = TrimWorker(
            list(sources), self._last_output_dir or self.output_dir,
            self.ffmpeg, self.ffprobe, parent=self,
            buffer_frames=core.get_buffer_frames(self.settings),
            manual=manual)
        self.worker.progress.connect(self._on_progress)
        self.worker.two_startings_requested.connect(
            self._show_two_startings)
        self.worker.finished_queue.connect(self._on_queue_finished)
        for shortcut in getattr(self, "_manual_shortcuts", []):
            shortcut.setEnabled(False)
        self.progress_bar.setValue(0)
        self.progress_label.setText("Starting…")
        self.stack.setCurrentWidget(self.page_progress)
        self.worker.start()

    def _redo_failed_exports(self):
        """Re-run only the failed files, with the same settings."""
        if not self._failed_sources:
            return
        if self.worker is not None and self.worker.isRunning():
            return
        if self._last_job and self._last_job[0] == "manual":
            job = self._last_job[1]
            self._launch_worker([job[0]], manual=job)
        else:
            self._launch_worker(list(self._failed_sources))

    def _on_progress(self, fraction, message):
        self.progress_bar.setValue(int(fraction * 1000))
        self.progress_label.setText(message)

    def _cancel_queue(self):
        if self.worker is not None and self.worker.isRunning():
            self.progress_label.setText("Cancelling…")
            self.worker.cancel()

    def _on_queue_finished(self, result: core.QueueResult):
        if result.cancelled:
            QMessageBox.information(
                self, "Cancelled",
                "The queue was cancelled. Finished files were kept; "
                "the file in progress was discarded.")
            self._refresh_start()
            self._goto(self.page_manual
                       if self._last_job and self._last_job[0] == "manual"
                       else self.page_trim)
            return
        entries = []
        for r in result.successes:
            detail = ""
            if r.plan is not None:
                detail = (f"  (cut {core.format_timecode(r.plan.cut_in)}"
                          f"–{core.format_timecode(r.plan.cut_out)}")
                if r.plan.two_startings is not None:
                    detail += f", Starting {r.plan.chosen_starting}"
                detail += ")"
            entries.append(
                (f"✓  {r.output.name if r.output else r.source.name}"
                 f"{detail}", r.output))
        for r in result.failures:
            entries.append((f"✗  {r.source.name} — {r.error}", None))
        if not entries:
            entries.append(("Nothing was processed.", None))
        self._set_completed_results(entries)
        self._failed_sources = result.failed_sources
        self.redo_btn.setVisible(bool(self._failed_sources))
        self.redo_btn.setEnabled(bool(self._failed_sources))
        self.stack.setCurrentWidget(self.page_completed)
        self._activate_window()
        play_sound(self._sound_path())  # once, when the whole queue finishes

    def closeEvent(self, event):
        if getattr(self, "_close_deferred", False):
            super().closeEvent(event); return
        if self.manual_preview.mpv is not None:
            event.ignore()
            self._close_deferred = True
            self.manual_preview.shutdown_async(lambda: self.close())
            return
        for dialog in list(self._open_dialogs):
            dialog.close()
        if self.worker is not None and self.worker.isRunning():
            self.worker.cancel()
            self.worker.wait(5000)
        super().closeEvent(event)


def main():
    app = QApplication(sys.argv)
    app.setApplicationName("Video Trimmer Vertical" if VERTICAL
                           else "Video Trimmer")
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(STYLESHEET + VERTICAL_STYLESHEET if VERTICAL
                      else STYLESHEET)
    window = MainWindow()
    window.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
