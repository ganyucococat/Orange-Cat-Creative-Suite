"""Exclude Maker — mark an OP/ED area and export it to the library.

Standalone app (its own folder inside the main portable folder, sharing
the main runtime/FFmpeg) and an in-app version opened from the main
app's target button, where Exclude creates/fills the timestamps.

Controls (Cat's spec):
  * Load (mp4/mkv/common formats) and Exclude buttons on top, Finish
    button (standalone closes; in-app returns to the main screen)
  * video preview, play/pause by button or spacebar
  * timeline with draggable front/back markers marking the highlighted
    area; markers snap to the playhead when dragged close
  * left/right arrows move the playhead; mouse scroll up = forward,
    down = back/rewind; zoom by buttons only
  * Restart resets markers to start/end (manual reset only)
  * one range at a time; exporting the same unmoved range twice shows
    an "already done" popup with a meow (OK closes the popup)
"""

from __future__ import annotations

import os
import sys
import threading
import time
from pathlib import Path

from PySide6.QtCore import QObject, Qt, QThread, QTimer, QUrl, Signal
from PySide6.QtGui import QColor, QKeySequence, QPainter, QPixmap, QShortcut
from PySide6.QtCore import QSize
from PySide6.QtWidgets import (
    QApplication, QDialog, QDoubleSpinBox, QFileDialog, QFrame,
    QGridLayout, QHBoxLayout, QLabel, QMainWindow, QMessageBox,
    QProgressBar, QPushButton, QRadioButton, QSizePolicy, QSlider,
    QStackedLayout, QVBoxLayout, QWidget,
)

import montage_core as core
import exclude_core as excl
from theme import (
    MUTED_PURPLE, NAVY_PURPLE, ORANGE, PANEL_PURPLE, STYLESHEET,
    VERTICAL, VERTICAL_STYLESHEET, WHITE,
    HelpTooltipStyle, app_icon, cat_icon, paw_icon, play_sound,
    soften_button, transport_icon, _cat_head_pixmap,
)

try:  # QtMultimedia ships in the portable runtime (Addons wheel).
    # V0.05 playback: native QVideoWidget rendering (GPU, no per-frame
    # CPU readback). V0.04 rendered QVideoSink frames into a QLabel via
    # frame.toImage()+smooth-scale on the GUI thread; on Windows that
    # queued up until the displayed frame lagged ~a minute behind the
    # playhead and scrubbing did not work. The V0.03 blank
    # QVideoWidget had the dashed drop-zone stylesheet (background +
    # padding) painted over its surface; now the widget itself is
    # unstyled black inside a styled frame, the poster frame stays
    # visible until the first real frame arrives, and a watchdog
    # falls back to poster/thumbnails if frames stop, so the preview
    # is never blank and never silently stale.
    from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer, QVideoSink
    HAVE_MULTIMEDIA = True
except Exception:  # pragma: no cover - fallback preview
    HAVE_MULTIMEDIA = False
try:
    from PySide6.QtMultimediaWidgets import QVideoWidget
    HAVE_VIDEO_WIDGET = HAVE_MULTIMEDIA
except Exception:  # pragma: no cover
    HAVE_VIDEO_WIDGET = False

# V0.06 preview engine: embedded libmpv (mpv) with hardware decoding,
# playing the original file directly -- no proxy transcode. QtMultimedia
# delivered ~1 frame per 20s on Cat's Windows PC in both V0.04 and
# V0.05, so it is now only the fallback if libmpv cannot load.
try:
    import mpv_player
    HAVE_MPV_MODULE = True
except Exception:  # pragma: no cover
    mpv_player = None
    HAVE_MPV_MODULE = False


class _MpvBridge(QObject):
    """Marshal libmpv event-thread callbacks onto the GUI thread."""

    position = Signal(float)
    pause_changed = Signal(bool)
    file_loaded = Signal()
    end_file = Signal(int)
    error = Signal(str)

VIDEO_FILTER = (
    "Videos (*.mp4 *.mkv *.avi *.mov *.wmv *.flv *.webm *.m4v "
    "*.mpg *.mpeg *.ts *.m2ts *.3gp);;All files (*.*)")


class TimelineWidget(QWidget):
    """Timeline with highlighted area, front/back markers, playhead."""

    changed = Signal()          # markers or playhead moved
    seek_requested = Signal(float)

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setMinimumHeight(74)
        self.setMouseTracking(True)
        self.duration = 0.0
        self.marker_start = 0.0
        self.marker_end = 0.0
        self.playhead = 0.0
        self.zoom = 1.0           # 1 = whole video visible
        self.view_start = 0.0     # seconds at left edge when zoomed
        self._drag = None         # "start" | "end" | "playhead"
        self.segments = []        # committed selected segments (green)
        self.thumbnails = []      # [(time, QPixmap)] cached strip
        self.waveform = []        # normalised peaks 0..1
        self._static_cache = None  # pre-rendered ticks/thumbs/waveform
        self._static_key = None
        self.min_gap = 0.1        # start always stays before end
        # Ctrl+Z undo / Ctrl+Shift+Z redo: last 5 moves only.
        self._undo_stack = []
        self._redo_stack = []
        self._drag_start_state = None
        self._drag_undo_pushed = False
        self.extra_state = None   # editor-owned state (segment dirty)

    def set_segments(self, segments):
        """Previous selected segments, painted green for reference."""
        self.segments = [(float(a), float(b)) for a, b in segments or []]
        self.update()

    # -- undo (Ctrl+Z, last 5 selection moves) ---------------------------
    def _selection_state(self):
        return (self.marker_start, self.marker_end, self.playhead,
                tuple(self.segments), self.extra_state)

    def push_undo(self, state=None):
        state = self._selection_state() if state is None else state
        if self._undo_stack and self._undo_stack[-1] == state:
            return
        self._undo_stack.append(state)
        del self._undo_stack[:-5]  # keep only the last 5 moves
        self._redo_stack.clear()   # a new move clears redo

    def _restore_state(self, state):
        start, end, playhead, segments, extra = state
        self.marker_start, self.marker_end = start, end
        self.playhead = max(0.0, min(self.duration, playhead))
        self.segments = list(segments)
        self.extra_state = extra
        self._clamp_view()
        self.update()
        self.changed.emit()

    def undo(self):
        """Restore the previous timeline selection; False if none."""
        if not self._undo_stack:
            return False
        self._redo_stack.append(self._selection_state())
        del self._redo_stack[:-5]
        self._restore_state(self._undo_stack.pop())
        return True

    def redo(self):
        """Re-apply an undone selection move; False if none."""
        if not self._redo_stack:
            return False
        self._undo_stack.append(self._selection_state())
        del self._undo_stack[:-5]
        self._restore_state(self._redo_stack.pop())
        return True

    def clear_undo(self):
        """Erase the undo/redo cache (leaving the editing screen)."""
        self._undo_stack.clear()
        self._redo_stack.clear()
        self._drag_start_state = None
        self._drag_undo_pushed = False

    def _note_selection_move(self):
        """Record pre-move state for Ctrl+Z (once per drag gesture)."""
        if self._drag in ("start", "end"):
            if not self._drag_undo_pushed:
                self.push_undo(self._drag_start_state)
                self._drag_undo_pushed = True
        else:
            self.push_undo()

    def set_timeline_assets(self, thumbnails, waveform):
        """Cached thumbnail strip + waveform peaks (painted, not decoded
        on drag, so scrubbing stays smooth)."""
        self.thumbnails = list(thumbnails or [])
        self.waveform = list(waveform or [])
        self._static_cache = None
        self.update()

    # -- markers: snap + clamp (start < end always) ----------------------
    def set_marker_start(self, t: float):
        new = max(0.0, min(float(t), self.marker_end - self.min_gap))
        if new != self.marker_start:
            self._note_selection_move()
            self.marker_start = new
        self.update()
        self.changed.emit()
        return self.marker_start

    def set_marker_end(self, t: float):
        new = min(self.duration,
                  max(float(t), self.marker_start + self.min_gap))
        if new != self.marker_end:
            self._note_selection_move()
            self.marker_end = new
        self.update()
        self.changed.emit()
        return self.marker_end

    def snap_start_to_playhead(self):
        """Snap Start: move the start marker to the playhead."""
        return self.set_marker_start(self.playhead)

    def snap_end_to_playhead(self):
        """Snap End: move the end marker to the playhead."""
        return self.set_marker_end(self.playhead)

    # -- geometry ------------------------------------------------------
    def view_span(self) -> float:
        return self.duration / self.zoom if self.duration else 1.0

    def _clamp_view(self):
        span = self.view_span()
        self.view_start = max(0.0, min(self.view_start,
                                       max(0.0, self.duration - span)))

    def time_to_x(self, t: float) -> float:
        span = self.view_span() or 1.0
        return (t - self.view_start) / span * max(1, self.width())

    def x_to_time(self, x: float) -> float:
        span = self.view_span() or 1.0
        t = self.view_start + x / max(1, self.width()) * span
        return max(0.0, min(self.duration, t))

    def set_duration(self, duration: float):
        self.duration = max(0.0, duration)
        self.marker_start = 0.0
        self.marker_end = self.duration
        self.playhead = 0.0
        self.zoom = 1.0
        self.view_start = 0.0
        self.clear_undo()
        self.update()
        self.changed.emit()

    def reset_markers(self, record_undo=True):
        if record_undo and (self.marker_start, self.marker_end) != \
                (0.0, self.duration):
            self._note_selection_move()
        self.marker_start = 0.0
        self.marker_end = self.duration
        self.update()
        self.changed.emit()

    def set_playhead(self, t: float, emit_seek=False):
        self.playhead = max(0.0, min(self.duration, t))
        # Keep the playhead visible when zoomed in.
        span = self.view_span()
        if self.playhead < self.view_start:
            self.view_start = self.playhead
        elif self.playhead > self.view_start + span:
            self.view_start = self.playhead - span
        self._clamp_view()
        self.update()
        self.changed.emit()
        if emit_seek:
            self.seek_requested.emit(self.playhead)

    def zoom_in(self):
        self._set_zoom(min(40.0, self.zoom * 1.6))

    def zoom_out(self):
        self._set_zoom(max(1.0, self.zoom / 1.6))

    def _set_zoom(self, zoom: float):
        centre = self.playhead
        self.zoom = zoom
        self.view_start = centre - self.view_span() / 2
        self._clamp_view()
        self.update()
        self.changed.emit()

    def _snap(self, t: float) -> float:
        """Snap a dragged marker to the playhead when close (<=10px)."""
        if abs(self.time_to_x(t) - self.time_to_x(self.playhead)) <= 10:
            return self.playhead
        return t

    # -- painting --------------------------------------------------------
    def paintEvent(self, event):
        # Static layer (track, ticks, thumbnails, waveform) is cached in
        # a pixmap; per-frame repaints during playback only draw the
        # highlight, markers and playhead over it.
        key = (self.width(), self.height(), round(self.duration, 3),
               round(self.zoom, 4), round(self.view_start, 3),
               len(self.thumbnails), len(self.waveform))
        if self._static_cache is None or self._static_key != key:
            self._static_cache = self._render_static()
            self._static_key = key
        painter = QPainter(self)
        painter.drawPixmap(0, 0, self._static_cache)
        if self.duration > 0:
            painter.setRenderHint(QPainter.RenderHint.Antialiasing)
            w = self.width()
            track_y, track_h = 26, 22
            painter.setPen(Qt.PenStyle.NoPen)
            # Previous selected segments in green (reference while
            # choosing the next segment; overlaps are allowed).
            green = QColor("#2ECC71")
            green.setAlpha(150)
            painter.setBrush(green)
            for seg_start, seg_end in self.segments:
                gx1 = max(0, self.time_to_x(seg_start))
                gx2 = min(w, self.time_to_x(seg_end))
                if gx2 > gx1:
                    painter.drawRoundedRect(int(gx1), track_y,
                                            int(gx2 - gx1), track_h,
                                            11, 11)
            x1 = self.time_to_x(self.marker_start)
            x2 = self.time_to_x(self.marker_end)
            highlight = QColor(ORANGE)
            highlight.setAlpha(110)
            painter.setBrush(highlight)
            painter.drawRoundedRect(int(max(0, x1)), track_y,
                                    int(min(w, x2) - max(0, x1)),
                                    track_h, 11, 11)
            for t in (self.marker_start, self.marker_end):
                x = self.time_to_x(t)
                if -12 <= x <= w + 12:
                    painter.setBrush(QColor(WHITE))
                    painter.drawRoundedRect(int(x) - 5, track_y - 12,
                                            10, track_h + 24, 5, 5)
                    painter.setBrush(QColor(ORANGE))
                    painter.drawEllipse(int(x) - 3, track_y - 8, 6, 6)
            x = self.time_to_x(self.playhead)
            if 0 <= x <= w:
                painter.setBrush(QColor(WHITE))
                painter.drawRect(int(x) - 1, 4, 3, self.height() - 8)
                painter.setBrush(QColor(ORANGE))
                painter.drawEllipse(int(x) - 6, 0, 13, 13)
        painter.end()

    def _render_static(self):
        pix = QPixmap(max(1, self.width()), max(1, self.height()))
        pix.fill(Qt.GlobalColor.transparent)
        painter = QPainter(pix)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        w = self.width()
        track_y, track_h = 26, 22
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(PANEL_PURPLE))
        painter.drawRoundedRect(0, track_y, w, track_h, 11, 11)
        if self.duration > 0:
            painter.setBrush(QColor(MUTED_PURPLE))
            t = 0.0
            while t <= self.duration:
                x = self.time_to_x(t)
                if 0 <= x <= w:
                    painter.drawRect(int(x), track_y + 4, 2, track_h - 8)
                t += 60.0
            for thumb_time, thumb in self.thumbnails:
                x = self.time_to_x(thumb_time)
                if -64 <= x <= w + 64 and not thumb.isNull():
                    painter.drawPixmap(int(x) - 20, track_y,
                                       40, track_h, thumb)
            if self.waveform:
                painter.setBrush(QColor(WHITE))
                count = len(self.waveform)
                for i, peak in enumerate(self.waveform):
                    t = (i + 0.5) * self.duration / count
                    x = self.time_to_x(t)
                    if 0 <= x <= w:
                        bar = max(1, int(peak * (track_h - 4)))
                        painter.drawRect(
                            int(x), track_y + (track_h - bar) // 2, 1, bar)
        painter.end()
        return pix

    # -- mouse / wheel ---------------------------------------------------
    def mousePressEvent(self, event):
        if self.duration <= 0:
            return
        x = event.position().x()
        candidates = {
            "start": abs(x - self.time_to_x(self.marker_start)),
            "end": abs(x - self.time_to_x(self.marker_end)),
            "playhead": abs(x - self.time_to_x(self.playhead)),
        }
        nearest = min(candidates, key=candidates.get)
        self._drag = nearest if candidates[nearest] <= 14 else "playhead"
        self._drag_start_state = self._selection_state()
        self._drag_undo_pushed = False
        self._apply_drag(x)

    def mouseMoveEvent(self, event):
        if self._drag and self.duration > 0:
            self._apply_drag(event.position().x())

    def mouseReleaseEvent(self, event):
        was_drag = self._drag
        self._drag = None
        self._drag_start_state = None
        self._drag_undo_pushed = False
        if was_drag == "playhead":
            # Land exactly where the scrub ended, frame included.
            self.seek_requested.emit(self.playhead)

    def _apply_drag(self, x: float):
        t = self.x_to_time(x)
        if self._drag == "start":
            self.set_marker_start(self._snap(t))
        elif self._drag == "end":
            self.set_marker_end(self._snap(t))
        else:
            # Playhead moves instantly; the (throttled) seek follows, so
            # dragging never waits on decode.
            self.set_playhead(t, emit_seek=True)

    def keyPressEvent(self, event):
        if event.matches(QKeySequence.StandardKey.Redo):
            self.redo()
            event.accept()
            return
        if event.matches(QKeySequence.StandardKey.Undo):
            self.undo()
            event.accept()
            return
        super().keyPressEvent(event)

    def wheelEvent(self, event):
        """Scroll up = playhead forward, down = back/rewind."""
        if self.duration <= 0:
            return
        delta = event.angleDelta().y()
        if delta == 0:
            return
        step = 5.0 if delta > 0 else -5.0
        self.set_playhead(self.playhead + step, emit_seek=True)
        event.accept()


_PREP_THREADS = set()   # keep prep threads alive past dialog close


class _PreviewPrepThread(QThread):
    """Prepare the smooth-preview proxy + timeline assets off the GUI
    thread, so the editor stays responsive while they are built."""

    ready = Signal(object)   # dict: source/proxy/thumbnails/waveform
    poster_ready = Signal(object)   # Path of instant poster frame
    progress = Signal(float)        # proxy generation 0..1

    def __init__(self, source, duration, ffmpeg, parent=None,
                 make_proxy=True):
        super().__init__(parent)
        self.source = Path(source)
        self.duration = duration
        self.ffmpeg = ffmpeg
        # libmpv plays the original smoothly, so the proxy transcode
        # (minutes of CPU for an episode) is skipped entirely; it is
        # only built for the QtMultimedia fallback path.
        self.make_proxy = make_proxy
        self.cancel_event = threading.Event()

    def run(self):
        # Background prep must never starve the preview/UI, however
        # long the file is (1:52:39 movie hung V0.07 as Not Responding
        # while thumbnails decoded the whole file at full priority).
        self.setPriority(QThread.Priority.LowPriority)
        poster = excl.extract_poster_frame(self.source, self.ffmpeg, 1.0)
        if poster is not None and not self.cancel_event.is_set():
            self.poster_ready.emit(poster)
        if self.cancel_event.is_set():
            return
        proxy = None
        if self.make_proxy:
            proxy = excl.ensure_preview_proxy(
                self.source, self.ffmpeg, duration=self.duration,
                cancel_event=self.cancel_event,
                progress_cb=lambda f: self.progress.emit(f))
        if self.cancel_event.is_set():
            return
        # Paths only: QPixmap must be created on the GUI thread.
        thumbs = excl.ensure_timeline_thumbnails(
            self.source, self.duration, self.ffmpeg)
        if self.cancel_event.is_set():
            return
        peaks = excl.waveform_peaks(
            self.source, self.ffmpeg, cancel_event=self.cancel_event)
        if self.cancel_event.is_set():
            return
        self.ready.emit({"source": self.source, "proxy": proxy,
                         "thumbnails": thumbs, "waveform": peaks})


class _ProbeThread(QThread):
    """ffprobe off the GUI thread: loading a long/large file must
    never freeze the window (Not Responding)."""
    probed = Signal(object, object, object)  # path, info|None, error

    def __init__(self, path, ffprobe, parent=None):
        super().__init__(parent)
        self.path = Path(path)
        self.ffprobe = ffprobe

    def run(self):
        try:
            info = core.probe_video(self.path, self.ffprobe)
            self.probed.emit(self.path, info, None)
        except Exception as exc:  # MontageError or unexpected
            self.probed.emit(self.path, None, str(exc))


class _ExportThread(QThread):
    """Library-clip export off the GUI thread (ffmpeg encode)."""
    done = Signal(object, object)  # dest Path|None, error str|None

    def __init__(self, source, start, end, library_dir, ffmpeg,
                 ffprobe, parent=None):
        super().__init__(parent)
        self.args = (source, start, end, library_dir, ffmpeg, ffprobe)

    def run(self):
        try:
            dest = excl.export_library_clip(*self.args)
            self.done.emit(dest, None)
        except Exception as exc:
            self.done.emit(None, str(exc))


class ExcludeMakerWidget(QWidget):
    """The Exclude Maker screen (standalone window or in-app dialog)."""

    finished = Signal()

    def __init__(self, main_dir: Path, ffmpeg: str, ffprobe: str,
                 library_dir: Path, mode: str = "standalone",
                 on_range=None, initial_file: Path | None = None,
                 parent=None, on_montage=None, default_minutes=5.0):
        super().__init__(parent)
        self.main_dir = Path(main_dir)
        self.ffmpeg = ffmpeg
        self.ffprobe = ffprobe
        self.library_dir = Path(library_dir)
        self.mode = mode       # standalone|inapp|range|creation
        self.on_range = on_range            # in-app: callback(start, end)
        self.on_montage = on_montage  # range: callback(src, segments, mins)
        self.default_minutes = float(default_minutes or 5.0)
        self.volume = 80                    # editor audio volume 0..100
        self._prep_thread = None
        self._proxy_path = None
        self._pending_seek = None
        self._player_failed = False
        self._frames_shown = 0
        self._poster_pixmap = None
        self._last_frame_time = None   # media time of last shown frame
        self._last_frame_wall = 0.0    # wall clock of last shown frame
        self._native_failed = False
        self._last_position_update = 0.0
        self._last_label_second = -1
        self._converting = False
        self._first_frame_requested = False
        self._load_generation = 0    # stale async loads are ignored
        self._probe_thread = None
        self._export_thread = None
        self._exporting = False
        self._shutdown_done = False
        self._shutdown_pending = False
        self._close_requested = False
        self.mpv = None                 # libmpv engine (V0.06)
        self._mpv_failed = False        # libmpv unusable -> Qt fallback
        self._mpv_bridge = _MpvBridge(self)
        self._mpv_bridge.position.connect(self._mpv_position)
        self._mpv_bridge.pause_changed.connect(self._mpv_pause_changed)
        self._mpv_bridge.file_loaded.connect(self._mpv_file_loaded)
        self._mpv_bridge.end_file.connect(self._mpv_end_file)
        self._mpv_bridge.error.connect(self._mpv_error)
        self.setAcceptDrops(True)           # drag & drop a video in
        self.source: Path | None = None
        self.duration = 0.0
        self.segments = []        # committed Selection segments
        self._segment_dirty = True  # current markers count as a segment
        self._tracker = excl.DuplicateExportTracker()
        self._playing = False
        self._fallback_timer = QTimer(self)
        self._fallback_timer.setInterval(200)
        self._fallback_timer.timeout.connect(self._fallback_tick)
        # Throttled seeking: scrubbing updates the playhead instantly,
        # the decoder only seeks ~12x/sec so it never lags the drag.
        self._seek_timer = QTimer(self)
        self._seek_timer.setInterval(40)
        self._seek_timer.setSingleShot(True)
        self._seek_timer.timeout.connect(self._apply_pending_seek)
        # Stale-frame watchdog: if playback time advances but no new
        # frame arrives, fall back to poster/thumbnail at the playhead
        # instead of leaving a stale frame on screen.
        self._watchdog = QTimer(self)
        self._watchdog.setInterval(1000)
        self._watchdog.timeout.connect(self._watchdog_tick)
        self._watchdog.start()

        layout = QVBoxLayout(self)
        if VERTICAL:
            layout.setContentsMargins(16, 14, 16, 14)
            layout.setSpacing(10)
        else:
            layout.setContentsMargins(22, 18, 22, 18)
            layout.setSpacing(12)

        # Top row: Load / Exclude / Finish (stacked grid if vertical)
        top = QHBoxLayout()
        badge = QLabel()
        badge_size = 40 if VERTICAL else 44
        badge.setPixmap(_cat_head_pixmap(badge_size, ORANGE))
        badge.setFixedSize(badge_size + 4, badge_size + 4)
        top.addWidget(badge)
        title = QLabel(
            "Selection Montage" if mode == "range"
            else "Exclusion Creation" if mode == "creation"
            else "Exclude Maker")
        title.setObjectName("title")
        title.setWordWrap(True)
        top.addWidget(title)
        top.addStretch(1)
        self.load_btn = self._button("Load", paw_icon())
        self.load_btn.clicked.connect(self.load_file)
        self.exclude_btn = QPushButton(
            "Montage Now" if mode == "range" else "Exclude")
        self.exclude_btn.setObjectName("primary")
        self.exclude_btn.setIcon(cat_icon())
        self.exclude_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.exclude_btn.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        soften_button(self.exclude_btn)
        self.exclude_btn.clicked.connect(self.do_exclude)
        self.finish_btn = self._button(
            "← Back" if mode in ("creation", "range") else "Finish",
            paw_icon())
        self.finish_btn.clicked.connect(self.do_finish)
        self.add_segment_btn = self._button("Add Segment", paw_icon())
        self.add_segment_btn.setToolTip(
            "Keep this selected range and choose another one; "
            "segments may overlap")
        self.add_segment_btn.clicked.connect(self.add_segment)
        self.add_segment_btn.setVisible(mode == "range")
        self.clear_segments_btn = self._button("Clear", paw_icon())
        self.clear_segments_btn.setToolTip(
            "Clear previously selected timestamps")
        self.clear_segments_btn.clicked.connect(self.clear_segments)
        self.clear_segments_btn.setVisible(mode == "range")
        if VERTICAL:
            layout.addLayout(top)
            grid = QGridLayout()
            grid.setSpacing(8)
            grid.addWidget(self.load_btn, 0, 0)
            grid.addWidget(self.finish_btn, 0, 1)
            if mode == "range":
                grid.addWidget(self.add_segment_btn, 1, 0)
                grid.addWidget(self.clear_segments_btn, 1, 1)
                grid.addWidget(self.exclude_btn, 2, 0, 1, 2)
            else:
                grid.addWidget(self.exclude_btn, 1, 0, 1, 2)
            for btn in (self.load_btn, self.finish_btn,
                        self.add_segment_btn, self.clear_segments_btn,
                        self.exclude_btn):
                btn.setFixedHeight(52)
            layout.addLayout(grid)
        else:
            top.addWidget(self.load_btn)
            top.addWidget(self.add_segment_btn)
            top.addWidget(self.clear_segments_btn)
            top.addWidget(self.exclude_btn)
            top.addWidget(self.finish_btn)
            layout.addLayout(top)

        self.file_label = QLabel(
            "No video loaded — click Load or drag & drop a video here.")
        self.file_label.setWordWrap(True)
        layout.addWidget(self.file_label)

        # Preview: native QVideoWidget (GPU) stacked over the poster /
        # fallback label. The poster shows instantly and stays until
        # the first real frame arrives, so it is never blank; the
        # dashed frame styling lives on the container, never on the
        # video surface itself.
        preview_row = QHBoxLayout()
        preview_row.setSpacing(10)
        self.preview_frame = QFrame()
        self.preview_frame.setObjectName("previewFrame")
        self.preview_frame.setMinimumHeight(240 if VERTICAL else 300)
        stack = QStackedLayout(self.preview_frame)
        stack.setContentsMargins(10, 10, 10, 10)
        self.preview_label = QLabel(
            "Preview\n\nLoad a video, or drag & drop one here.")
        self.preview_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.preview_label.setWordWrap(True)
        from PySide6.QtWidgets import QSizePolicy
        self.preview_label.setSizePolicy(
            QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Ignored)
        stack.addWidget(self.preview_label)
        # Native child window libmpv renders into (wid embedding).
        self.mpv_container = QWidget()
        self.mpv_container.setAttribute(
            Qt.WidgetAttribute.WA_NativeWindow, True)
        self.mpv_container.setAttribute(
            Qt.WidgetAttribute.WA_DontCreateNativeAncestors, True)
        self.mpv_container.setAutoFillBackground(True)
        mpv_palette = self.mpv_container.palette()
        mpv_palette.setColor(mpv_palette.ColorRole.Window, QColor("black"))
        self.mpv_container.setPalette(mpv_palette)
        stack.addWidget(self.mpv_container)
        self.video_widget = None
        if HAVE_MULTIMEDIA:
            self.player = QMediaPlayer(self)
            self.audio = QAudioOutput(self)
            self.player.setAudioOutput(self.audio)
            if HAVE_VIDEO_WIDGET:
                self.video_widget = QVideoWidget()
                self.video_widget.setAspectRatioMode(
                    Qt.AspectRatioMode.KeepAspectRatio)
                self.video_widget.setAttribute(
                    Qt.WidgetAttribute.WA_StyledBackground, False)
                self.video_widget.setAutoFillBackground(False)
                palette = self.video_widget.palette()
                palette.setColor(palette.ColorRole.Window,
                                 QColor("black"))
                self.video_widget.setPalette(palette)
                self.player.setVideoOutput(self.video_widget)
                stack.addWidget(self.video_widget)
            else:  # pragma: no cover - label fallback path
                self.video_sink = QVideoSink(self)
                self.player.setVideoSink(self.video_sink)
            sink = self.player.videoSink()
            if sink is not None:
                sink.videoFrameChanged.connect(self._on_video_frame)
            self.player.positionChanged.connect(self._player_position)
            self.player.mediaStatusChanged.connect(self._media_status)
            self.player.playbackStateChanged.connect(self._player_state)
            self.player.errorOccurred.connect(self._player_error)
        else:
            self.player = None
        self.preview_stack = stack
        preview_row.addWidget(self.preview_frame, 1)
        # Sound slider on the RIGHT side of the preview in both
        # orientations (Cat), never under it / overlapping it.
        self.volume_slider = QSlider(Qt.Orientation.Vertical)
        self.volume_slider.setRange(0, 100)
        self.volume_slider.setValue(self.volume)
        self.volume_slider.setToolTip("Preview volume")
        self.volume_slider.valueChanged.connect(self.set_volume)
        volume_box = QVBoxLayout()
        volume_icon = QLabel("🔊")
        volume_icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        volume_box.addWidget(volume_icon)
        volume_box.addWidget(self.volume_slider, 1)
        preview_row.addLayout(volume_box)
        layout.addLayout(preview_row, 1)
        # Proxy loading bar directly below the preview.
        self.proxy_progress = QProgressBar()
        self.proxy_progress.setRange(0, 100)
        self.proxy_progress.setValue(0)
        self.proxy_progress.setFormat("Preview loading")
        self.proxy_progress.setVisible(False)
        layout.addWidget(self.proxy_progress)

        # Transport row: media-player style round orange buttons,
        # white icons, labels underneath, centred (Cat). Hovering an
        # icon explains it after 2 seconds. No paw texture.
        transport = QHBoxLayout()
        transport.setSpacing(4 if VERTICAL else 12)
        transport.addStretch(1)
        play_col, self.play_btn, self.play_label = self._round_button(
            "play", "Play", "Play / pause the preview (Space)")
        self.play_btn.clicked.connect(self.toggle_play)
        restart_col, self.restart_btn, _ = self._round_button(
            "restart", "Restart",
            "Restart: reset the markers to the start and end")
        self.restart_btn.clicked.connect(self.restart_markers)
        snap_start_col, self.snap_start_btn, _ = self._round_button(
            "snap_start", "Snap Start",
            "Snap Start: move the start marker to the playhead  [")
        self.snap_start_btn.clicked.connect(
            lambda: self.timeline.snap_start_to_playhead())
        snap_end_col, self.snap_end_btn, _ = self._round_button(
            "snap_end", "Snap End",
            "Snap End: move the end marker to the playhead  ]")
        self.snap_end_btn.clicked.connect(
            lambda: self.timeline.snap_end_to_playhead())
        zoom_out_col, self.zoom_out_btn, _ = self._round_button(
            "zoom_out", "Zoom −", "Zoom the timeline out")
        self.zoom_out_btn.clicked.connect(lambda: self.timeline.zoom_out())
        zoom_in_col, self.zoom_in_btn, _ = self._round_button(
            "zoom_in", "Zoom +", "Zoom the timeline in")
        self.zoom_in_btn.clicked.connect(lambda: self.timeline.zoom_in())
        for col in (play_col, restart_col, snap_start_col, snap_end_col,
                    zoom_out_col, zoom_in_col):
            transport.addWidget(col)
        transport.addStretch(1)
        layout.addLayout(transport)

        # Info row above the timeline: selected timestamps only on
        # the left (no explanation), playhead time on the right
        # above undo/redo (Cat). Undo/redo turning arrows sit at
        # the top-right corner directly above the timeline.
        info_row = QHBoxLayout()
        info_left = QVBoxLayout()
        info_left.setSpacing(2)
        self.range_label = QLabel("—")
        self.range_label.setWordWrap(True)
        info_left.addWidget(self.range_label)
        self.status_label = QLabel("")
        self.status_label.setWordWrap(True)
        info_left.addWidget(self.status_label)
        info_row.addLayout(info_left, 1)
        info_right = QVBoxLayout()
        info_right.setSpacing(2)
        self.time_label = QLabel("00:00:00 / 00:00:00")
        self.time_label.setAlignment(
            Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        self.time_label.setFixedWidth(156)
        info_right.addWidget(self.time_label)
        corner_row = QHBoxLayout()
        corner_row.addStretch(1)
        undo_col, self.undo_btn, _ = self._round_button(
            "undo", "Undo",
            "Undo the last timeline selection move (Ctrl+Z, last 5)",
            corner=True)
        self.undo_btn.clicked.connect(self.undo_selection)
        redo_col, self.redo_btn, _ = self._round_button(
            "redo", "Redo",
            "Redo the undone timeline selection move "
            "(Ctrl+Shift+Z, last 5)", corner=True)
        self.redo_btn.clicked.connect(self.redo_selection)
        corner_row.addWidget(undo_col)
        corner_row.addWidget(redo_col)
        info_right.addLayout(corner_row)
        info_row.addLayout(info_right)
        layout.addLayout(info_row)

        # Timeline at the very bottom, below the buttons (Cat);
        # nothing overlaps the preview.
        self.timeline = TimelineWidget()
        self.timeline.changed.connect(self._timeline_changed)
        self.timeline.seek_requested.connect(self._seek)
        layout.addWidget(self.timeline)

        # Keyboard: space play/pause, arrows move playhead.
        for key, handler in (
                ("Space", self.toggle_play),
                ("Left", lambda: self._nudge(-1.0)),
                ("Right", lambda: self._nudge(1.0)),
                ("Shift+Left", lambda: self._nudge(-10.0)),
                ("Shift+Right", lambda: self._nudge(10.0)),
                ("[", lambda: self.timeline.snap_start_to_playhead()),
                ("]", lambda: self.timeline.snap_end_to_playhead()),
                ("Ctrl+Z", self.undo_selection),
                ("Ctrl+Shift+Z", self.redo_selection)):
            shortcut = QShortcut(QKeySequence(key), self)
            shortcut.setContext(Qt.ShortcutContext.WidgetWithChildrenShortcut)
            shortcut.activated.connect(handler)

        if initial_file is not None and Path(initial_file).is_file():
            self.set_source(Path(initial_file))

    def _button(self, text, icon):
        btn = QPushButton(text)
        btn.setIcon(icon)
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        # NoFocus: otherwise Space re-triggers the focused button AND
        # the play/pause shortcut, toggling twice (broken play button).
        btn.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        soften_button(btn)
        return btn

    def _round_button(self, kind, label, tooltip, corner=False):
        """Round orange media-player button, white icon, label under.

        Returns (column_widget, button, label_widget)."""
        btn = QPushButton()
        btn.setObjectName("roundCorner" if corner else "roundTransport")
        btn.setIcon(transport_icon(kind))
        btn.setIconSize(QSize(30, 30) if corner else QSize(38, 38))
        btn.setToolTip(tooltip)
        btn.setAccessibleName(label)
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        # NoFocus: Space must not re-trigger the focused button.
        btn.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        soften_button(btn)
        size = (48 if VERTICAL else 44) if corner else \
            (62 if VERTICAL else 60)
        btn.setFixedSize(size, size)
        text = QLabel(label)
        text.setObjectName("transportLabel")
        text.setAlignment(Qt.AlignmentFlag.AlignCenter)
        text.setFixedWidth(72 if VERTICAL else 84)
        column = QWidget()
        column.setObjectName("transparent")
        box = QVBoxLayout(column)
        box.setContentsMargins(0, 0, 0, 0)
        box.setSpacing(3)
        box.addWidget(btn, 0, Qt.AlignmentFlag.AlignCenter)
        box.addWidget(text)
        return column, btn, text

    def _set_playing(self, playing):
        """Play button turns to a pause icon while playing."""
        self._playing = bool(playing)
        if hasattr(self, "play_btn"):
            self.play_btn.setIcon(
                transport_icon("pause" if playing else "play"))
            self.play_btn.setToolTip(
                "Pause the preview (Space)" if playing
                else "Play the preview (Space)")
            self.play_label.setText("Pause" if playing else "Play")

    def _sync_undo_buttons(self):
        if hasattr(self, "undo_btn"):
            self.undo_btn.setEnabled(bool(self.timeline._undo_stack))
            self.redo_btn.setEnabled(bool(self.timeline._redo_stack))

    # -- drag & drop (only 1 file at a time) ------------------------------
    def dragEnterEvent(self, event):
        if event.mimeData().hasUrls():
            event.acceptProposedAction()

    def dropEvent(self, event):
        paths = [url.toLocalFile() for url in event.mimeData().urls()
                 if url.isLocalFile()]
        self.handle_dropped_paths(paths)
        event.acceptProposedAction()

    def handle_dropped_paths(self, paths) -> bool:
        """Load only the first dropped video; ignore the rest."""
        chosen = excl.first_dropped_video(paths)
        if chosen is None:
            return False
        self.set_source(chosen)
        return True

    def set_volume(self, value: int):
        """Editor preview volume (slider at the side), 0..100."""
        self.volume = max(0, min(100, int(value)))
        if getattr(self, "volume_slider", None) is not None and \
                self.volume_slider.value() != self.volume:
            self.volume_slider.setValue(self.volume)
        if self.mpv is not None:
            self.mpv.set_volume(self.volume)
        if self.player is not None:
            self.audio.setVolume(self.volume / 100.0)
        return self.volume

    # -- loading ---------------------------------------------------------
    def load_file(self):
        chosen, _ = QFileDialog.getOpenFileName(
            self, "Load a video", "", VIDEO_FILTER)
        if chosen:
            self.set_source(Path(chosen))

    def set_source(self, path: Path):
        """Load a video without freezing the window: ffprobe runs on
        a worker thread and the preview engine starts after the
        editor has painted, so even a 1:52:39 movie loads with the
        UI responsive (V0.07 went Not Responding here)."""
        path = Path(path)
        self._load_generation += 1
        generation = self._load_generation
        self._shutdown_done = False
        self._shutdown_pending = False
        self.timeline.clear_undo()
        self._sync_undo_buttons()
        self.file_label.setText(f"{path.name}   •   loading…")
        self.status_label.setText("Preview loading")
        self.preview_stack.setCurrentWidget(self.preview_label)
        self.preview_label.setPixmap(QPixmap())
        self.preview_label.setText("Preview loading")
        thread = _ProbeThread(path, self.ffprobe, None)
        _PREP_THREADS.add(thread)
        thread.finished.connect(lambda: _PREP_THREADS.discard(thread))
        thread.probed.connect(
            lambda p, info, err, g=generation:
            self._source_probed(g, p, info, err))
        self._probe_thread = thread
        thread.start()

    def _source_probed(self, generation, path, info, error):
        if generation != self._load_generation or self._shutdown_done:
            return  # a newer file (or Back) superseded this load
        if info is None:
            QMessageBox.warning(self, "Could not load video",
                                error or "Could not load video.")
            self.status_label.setText("")
            self.preview_label.setText(
                "Preview\n\nLoad a video, or drag & drop one here.")
            return
        self._apply_source(path, info)

    def _apply_source(self, path: Path, info):
        # Cancel prep for any previous file before switching.
        if self._prep_thread is not None:
            self._prep_thread.cancel_event.set()
        self.source = path
        self.duration = info.duration
        self.segments = []
        self._segment_dirty = True
        self.timeline.set_segments([])
        self.timeline.extra_state = True
        self._tracker.clear()
        self.timeline.set_duration(info.duration)
        series = excl.infer_series(path.name)
        self.file_label.setText(
            f"{path.name}   •   {core.format_timecode(info.duration)}"
            + (f"   •   series: {series}" if series else ""))
        self.status_label.setText("Preview loading")
        self._proxy_path = None
        self._player_failed = False
        self._frames_shown = 0
        self._poster_pixmap = None
        self._last_frame_time = None
        self._last_frame_wall = 0.0
        self._native_failed = False
        self._last_position_update = 0.0
        self._last_label_second = -1
        self._converting = False
        self._first_frame_requested = False
        self.preview_stack.setCurrentWidget(self.preview_label)
        self.preview_label.setPixmap(QPixmap())
        self.preview_label.setText("Preview loading")
        self.proxy_progress.setValue(0)
        self.proxy_progress.setVisible(False)
        self.timeline.set_timeline_assets([], [])
        self._playing = False
        self._set_playing(False)
        self._refresh_labels()
        generation = self._load_generation
        # Start the preview engine on the next event-loop turn so the
        # editor paints (and stays responsive) first.
        QTimer.singleShot(
            0, lambda g=generation: self._start_preview(g, path, info))

    def _start_preview(self, generation, path, info):
        if generation != self._load_generation or self._shutdown_done:
            return
        if self._ensure_mpv():
            # libmpv plays the original directly (hardware decoding);
            # poster shows until mpv reports the file loaded, and no
            # proxy transcode is started at all.
            self.mpv.set_volume(self.volume)
            self.mpv.load(path, paused=True)
            self._start_preview_prep(path, info.duration, make_proxy=False)
        else:
            self.status_label.setText("Preview loading")
            self.proxy_progress.setVisible(True)
            if self.player is not None:
                self.audio.setVolume(self.volume / 100.0)
                self.player.setSource(QUrl.fromLocalFile(str(path)))
                self.player.setPosition(0)
            self._start_preview_prep(path, info.duration, make_proxy=True)

    def _start_preview_prep(self, path, duration, make_proxy=True):
        if not self.ffmpeg:
            self.status_label.setText("Preview ready")
            self.proxy_progress.setVisible(False)
            return
        # No Qt parent: closing the editor must not destroy a running
        # prep thread (proxy generation finishes harmlessly in cache).
        thread = _PreviewPrepThread(path, duration, self.ffmpeg, None,
                                    make_proxy=make_proxy)
        thread.ready.connect(self._preview_ready)
        thread.poster_ready.connect(self._poster_ready)
        thread.progress.connect(self._proxy_progress_changed)
        _PREP_THREADS.add(thread)
        thread.finished.connect(lambda: _PREP_THREADS.discard(thread))
        self._prep_thread = thread
        thread.start()

    def _proxy_progress_changed(self, fraction):
        self.proxy_progress.setVisible(True)
        self.proxy_progress.setValue(int(max(0.0, min(1.0, fraction)) * 100))

    def _poster_ready(self, poster):
        if self._shutdown_done or self._shutdown_pending:
            return
        pix = QPixmap(str(poster))
        if pix.isNull():
            return
        self._poster_pixmap = pix
        if self._frames_shown == 0:
            self._show_pixmap(pix)

    def _show_pixmap(self, pix):
        if pix is None or pix.isNull():
            return
        size = self.preview_frame.size()
        width = max(320, size.width() - 28)
        height = max(180, size.height() - 28)
        self.preview_label.setText("")
        self.preview_label.setPixmap(pix.scaled(
            width, height, Qt.AspectRatioMode.KeepAspectRatio,
            Qt.TransformationMode.FastTransformation))

    def _on_video_frame(self, frame):
        # Native path: QVideoWidget renders the frame itself; this
        # handler only records that frames are flowing (cheap, no
        # conversion, no queue of stale frames to process).
        try:
            start = frame.startTime()
        except Exception:
            start = -1
        self._frames_shown += 1
        self._last_frame_wall = time.monotonic()
        if start is not None and start >= 0:
            self._last_frame_time = start / 1_000_000.0
        if self.video_widget is not None:
            if (not self._native_failed
                    and self.preview_stack.currentWidget()
                    is not self.video_widget):
                self.preview_stack.setCurrentWidget(self.video_widget)
            return
        # Label fallback (no QVideoWidget): convert, but drop stale
        # frames and never queue behind a slow conversion.
        if self._converting:
            return
        if (self._last_frame_time is not None and self.player is not None
                and self._last_frame_time
                < self.player.position() / 1000.0 - 0.5):
            return  # stale: a newer frame is coming
        self._converting = True
        try:
            image = frame.toImage()
            if not image.isNull():
                self._show_pixmap(QPixmap.fromImage(image))
        except Exception:
            pass
        finally:
            self._converting = False

    def _watchdog_tick(self):
        """Displayed frame must match the playhead: if playback is
        advancing but no frame has arrived for >2.5s, the native
        surface is stuck — show the frame at the playhead instead."""
        if (self.player is None or self.source is None
                or self._native_failed or self.video_widget is None):
            return
        playing = self.player.playbackState() == \
            QMediaPlayer.PlaybackState.PlayingState
        if not playing:
            return
        if time.monotonic() - self._last_frame_wall <= 2.5:
            return
        self._native_failed = True
        self.preview_stack.setCurrentWidget(self.preview_label)
        self._show_fallback_frame(self.timeline.playhead)
        self.status_label.setText("Preview ready")

    def _player_error(self, error, error_string=""):
        # Never leave a blank preview: fall back to poster/thumbnail
        # frames for scrubbing and say so.
        if self.source is None:
            return
        self._player_failed = True
        self.preview_stack.setCurrentWidget(self.preview_label)
        if self._poster_pixmap is not None and self._frames_shown == 0:
            self._show_pixmap(self._poster_pixmap)
        self.status_label.setText("Preview ready")

    def _preview_ready(self, payload):
        if self._shutdown_done or self._shutdown_pending:
            return
        if payload.get("source") != self.source:
            return  # a newer file was loaded meanwhile
        thumbs = []
        for item in payload.get("thumbnails") or []:
            if isinstance(item, (list, tuple)) and len(item) == 2:
                pix = QPixmap(str(item[1]))
                if not pix.isNull():
                    thumbs.append((item[0], pix))
        self.timeline.set_timeline_assets(thumbs, payload.get("waveform"))
        self.proxy_progress.setValue(100)
        self.proxy_progress.setVisible(False)
        if self._frames_shown == 0:
            self._show_fallback_frame(self.timeline.playhead)
        proxy = payload.get("proxy")
        if self.mpv is not None:
            return  # libmpv preview of the original; assets only
        if proxy is not None and self.player is not None:
            # Swap to the proxy, keeping position / volume / play state,
            # so scrubbing and playback decode the small file.
            position = self.timeline.playhead
            was_playing = self.player.playbackState() == \
                QMediaPlayer.PlaybackState.PlayingState
            self._proxy_path = Path(proxy)
            self._last_frame_wall = time.monotonic()
            self.player.setSource(QUrl.fromLocalFile(str(proxy)))
            self.audio.setVolume(self.volume / 100.0)
            self.player.setPosition(int(position * 1000))
            if was_playing:
                self.player.play()
            self.status_label.setText("Preview ready")
        elif proxy is not None:
            self._proxy_path = Path(proxy)
            self.status_label.setText("Preview ready")
        else:
            self.status_label.setText("Preview ready")


    # -- libmpv preview engine (V0.06) -----------------------------------
    def _ensure_mpv(self) -> bool:
        """Start libmpv embedded in the preview container, once.

        Returns False (and remembers) if libmpv is missing/fails, so
        the editor uses the QtMultimedia + proxy fallback instead."""
        if self.mpv is not None:
            return True
        if self._mpv_failed or not HAVE_MPV_MODULE:
            return False
        if os.environ.get("ETM_DISABLE_MPV"):
            self._mpv_failed = True
            return False
        try:
            wid = int(self.mpv_container.winId())
            bridge = self._mpv_bridge
            self.mpv = mpv_player.MpvPlayer.create(
                wid, main_dir=self.main_dir,
                on_position=lambda t: bridge.position.emit(t),
                on_pause_changed=lambda v: bridge.pause_changed.emit(v),
                on_file_loaded=lambda: bridge.file_loaded.emit(),
                on_end_file=lambda r: bridge.end_file.emit(r),
                on_error=lambda m: bridge.error.emit(m))
        except Exception as exc:
            self._mpv_failed = True
            self.mpv = None
            self.status_label.setText("Preview loading")
            return False
        return True

    def _close_mpv(self):
        if self.mpv is not None:
            try:
                self.mpv.close()
            except Exception:
                pass
            self.mpv = None

    def _close_mpv_async(self):
        mpv, self.mpv = self.mpv, None
        if mpv is not None:
            threading.Thread(target=lambda: mpv.close(),
                             name="libmpv-close", daemon=True).start()

    def _mpv_file_loaded(self):
        if self.mpv is None or self.source is None:
            return
        self.preview_stack.setCurrentWidget(self.mpv_container)
        self._frames_shown += 1
        self.status_label.setText("Preview ready")
        # Land exactly on the playhead frame while paused.
        self.mpv.seek(self.timeline.playhead, exact=True)

    def _mpv_position(self, seconds: float):
        if self.timeline._drag == "playhead":
            return
        now = time.monotonic()
        if now - self._last_position_update < 1 / 30:
            return
        self._last_position_update = now
        self.timeline.set_playhead(seconds)

    def _mpv_pause_changed(self, paused: bool):
        self._set_playing(not paused)

    def _mpv_end_file(self, reason: int):
        # keep-open=yes holds the last frame; just reset transport.
        self._set_playing(False)

    def _mpv_error(self, message: str):
        if self.source is None or self._shutdown_done:
            return
        self._close_mpv_async()
        self._mpv_failed = True
        self.preview_stack.setCurrentWidget(self.preview_label)
        if self._poster_pixmap is not None:
            self._show_pixmap(self._poster_pixmap)
        # Fall back to QtMultimedia + proxy for this file.
        self.status_label.setText("Preview loading")
        self.proxy_progress.setValue(0)
        self.proxy_progress.setVisible(True)
        if self.player is not None:
            self.audio.setVolume(self.volume / 100.0)
            self.player.setSource(QUrl.fromLocalFile(str(self.source)))
            self.player.setPosition(int(self.timeline.playhead * 1000))
        self._start_preview_prep(self.source, self.duration,
                                 make_proxy=True)

    # -- playback ----------------------------------------------------------
    def toggle_play(self):
        if self.source is None:
            return
        if self.mpv is not None:
            if self._playing:
                self.mpv.pause()
                self._set_playing(False)
            else:
                if self.timeline.playhead >= self.duration - 0.05:
                    self.mpv.seek(0.0, exact=True)
                    self.timeline.set_playhead(0.0)
                self.mpv.play()
                self._set_playing(True)
        elif self.player is not None and not self._player_failed:
            if self.player.playbackState() == \
                    QMediaPlayer.PlaybackState.PlayingState:
                self.player.pause()
                self._set_playing(False)
            else:
                self._last_frame_wall = time.monotonic()
                self.player.play()
                self._set_playing(True)
        else:
            self._playing = not self._playing
            if self._playing:
                self._fallback_timer.start()
            else:
                self._fallback_timer.stop()
            self._set_playing(self._playing)

    def _media_status(self, status):
        # Once loaded, re-apply the position so a paused preview gets
        # its first frame (matching the playhead) without pressing play.
        try:
            loaded = status in (
                QMediaPlayer.MediaStatus.LoadedMedia,
                QMediaPlayer.MediaStatus.BufferedMedia)
        except Exception:
            loaded = False
        if (loaded and self.player is not None and self.source is not None
                and self._frames_shown == 0
                and not getattr(self, "_first_frame_requested", False)):
            self._first_frame_requested = True
            if self.player.playbackState() != \
                    QMediaPlayer.PlaybackState.PlayingState:
                self.player.setPosition(
                    int(self.timeline.playhead * 1000))

    def _player_position(self, position_ms: int):
        # Avoid feedback loop while dragging; throttle repaints so
        # position updates never starve frame delivery.
        if self.timeline._drag == "playhead":
            return
        now = time.monotonic()
        if now - self._last_position_update < 1 / 30:
            return
        self._last_position_update = now
        self.timeline.set_playhead(position_ms / 1000.0)

    def _player_state(self, state):
        playing = state == QMediaPlayer.PlaybackState.PlayingState
        self._set_playing(playing)

    def _fallback_tick(self):
        t = self.timeline.playhead + 0.2
        if t >= self.duration:
            t = self.duration
            self.toggle_play()
        self.timeline.set_playhead(t)
        self._show_fallback_frame(t)

    def _show_fallback_frame(self, t: float):
        # Cached timeline thumbnails only — no ffmpeg (and no console
        # window) is spawned while scrubbing.
        if self.source is None:
            return
        thumbs = self.timeline.thumbnails
        if not thumbs:
            if self._poster_pixmap is not None:
                self._show_pixmap(self._poster_pixmap)
            return
        _time, pix = min(thumbs, key=lambda item: abs(item[0] - t))
        self._show_pixmap(pix)

    def _seek(self, t: float):
        """Seek now, then throttle repeats during a drag (latest wins,
        so the frame always lands on the final scrub position)."""
        self._pending_seek = float(t)
        if not self._seek_timer.isActive():
            self._apply_pending_seek()
            self._seek_timer.start()
        if self._native_failed or self._player_failed:
            self._show_fallback_frame(float(t))

    def _apply_pending_seek(self):
        if self._pending_seek is None:
            return
        t, self._pending_seek = self._pending_seek, None
        if self.mpv is not None and self.source is not None:
            # Keyframe-fast while dragging, exact frame on release /
            # nudge / scroll, so scrubbing never waits on decode.
            self.mpv.seek(t, exact=self.timeline._drag != "playhead")
        elif (self.player is not None and not self._player_failed
                and self.source is not None):
            self._last_frame_wall = time.monotonic()
            self.player.setPosition(int(t * 1000))
            if self._frames_shown == 0 or self._native_failed:
                self._show_fallback_frame(t)
        elif self.source is not None:
            self._show_fallback_frame(t)

    def _nudge(self, seconds: float):
        if self.duration <= 0:
            return
        self.timeline.set_playhead(
            self.timeline.playhead + seconds, emit_seek=True)

    def restart_markers(self):
        self.timeline.reset_markers()
        self._segment_dirty = True
        self.timeline.extra_state = True

    def undo_selection(self):
        """Ctrl+Z: undo the last timeline selection move (max 5)."""
        return self._apply_undo_redo(self.timeline.undo)

    def redo_selection(self):
        """Ctrl+Shift+Z: redo the undone selection move (max 5)."""
        return self._apply_undo_redo(self.timeline.redo)

    def _apply_undo_redo(self, action):
        self._syncing_undo = True
        try:
            ok = action()
        finally:
            self._syncing_undo = False
        if not ok:
            self._sync_undo_buttons()
            return False
        self.segments = list(self.timeline.segments)
        if self.timeline.extra_state is not None:
            self._segment_dirty = bool(self.timeline.extra_state)
        self._last_label_key = None
        self._refresh_labels()
        self._sync_undo_buttons()
        return True

    def _timeline_changed(self):
        if getattr(self, "_syncing_undo", False):
            self._refresh_labels()
            return
        # Any marker move makes the current range a live segment
        # again (after Add Segment it starts inactive).
        if self.mode == "range" and not self._segment_dirty:
            # Re-arm only when the markers actually move away from
            # the full-range reset (playhead moves do not count).
            tl = self.timeline
            if (abs(tl.marker_start) > 0.01
                    or abs(tl.marker_end - self.duration) > 0.01):
                self._segment_dirty = True
        self.timeline.extra_state = self._segment_dirty
        self._refresh_labels()

    # -- Selection segments (Add segment / Clear) -------------------------
    def selected_segments(self):
        """Committed segments + current markers if they are live."""
        segments = list(self.segments)
        if self._segment_dirty and self.duration > 0:
            segments.append((self.timeline.marker_start,
                             self.timeline.marker_end))
        return segments

    def add_segment(self):
        """Keep the current range (shown green) and choose another.
        Segments may overlap if the user wants."""
        if self.source is None or self.duration <= 0:
            QMessageBox.information(
                self, "No video loaded",
                "Click Load and choose a video first.")
            return False
        self.timeline.push_undo()
        self.segments.append((self.timeline.marker_start,
                              self.timeline.marker_end))
        self.timeline.set_segments(self.segments)
        self._segment_dirty = False
        self._arming_segment = True
        try:
            self.timeline.reset_markers(record_undo=False)
        finally:
            self._arming_segment = False
        self._segment_dirty = False
        self.timeline.extra_state = False
        self.status_label.setText(
            f"{len(self.segments)} segment(s) selected (green). "
            f"Mark another range, or Montage Now.")
        self._refresh_labels()
        return True

    def clear_segments(self):
        """Clear previously selected timestamps/segments."""
        self.timeline.push_undo()
        self.segments = []
        self.timeline.set_segments([])
        self._arming_segment = True
        try:
            self.timeline.reset_markers(record_undo=False)
        finally:
            self._arming_segment = False
        self._segment_dirty = True
        self.timeline.extra_state = True
        self.status_label.setText("Selected timestamps cleared.")
        self._refresh_labels()
        return True

    def _refresh_labels(self):
        self._sync_undo_buttons()
        tl = self.timeline
        second = int(tl.playhead)
        marker_key = (round(tl.marker_start, 2), round(tl.marker_end, 2),
                      second)
        if getattr(self, "_last_label_key", None) == marker_key:
            return
        self._last_label_key = marker_key
        self.time_label.setText(
            f"{core.format_timecode(tl.playhead)} / "
            f"{core.format_timecode(self.duration)}")
        if self.duration > 0:
            if self.mode == "range":
                chosen = self.selected_segments()
                # Timestamps only, no explanation (Cat).
                self.range_label.setText(", ".join(
                    f"{core.format_timecode(a)}–{core.format_timecode(b)}"
                    for a, b in chosen) or "—")
            else:
                self.range_label.setText(
                    f"{core.format_timecode(tl.marker_start)}"
                    f"–{core.format_timecode(tl.marker_end)}")

    # -- exclude / finish --------------------------------------------------
    def _meow_path(self) -> Path:
        return self.main_dir / "assets" / "meow.wav"

    def _duplicate_popup(self):
        play_sound(self._meow_path())
        QMessageBox.information(
            self, "Already done",
            "This highlighted area has already been done. "
            "Move the markers if you want to make another one.")

    def do_exclude(self):
        if self.source is None or self.duration <= 0:
            QMessageBox.information(
                self, "No video loaded",
                "Click Load and choose a video first.")
            return
        start = self.timeline.marker_start
        end = self.timeline.marker_end
        if self.mode == "range":
            self._montage_now(self.selected_segments())
            return
        if self._tracker.is_duplicate(self.source, start, end):
            self._duplicate_popup()
            return
        if self.mode == "inapp":
            if self.on_range is not None:
                self.on_range(start, end)
            self._tracker.record(self.source, start, end)
            start_text, end_text = excl.range_to_timecode_texts(start, end)
            self.status_label.setText(
                f"Timestamps created: {start_text} – {end_text}. "
                f"A new 00:00:00 row is ready below it — mark another "
                f"range and press Exclude again, or Finish to return.")
            return
        # Standalone/creation: export highlighted area into the
        # library on a worker thread -- the ffmpeg encode must not
        # freeze the window, and Back stays safe afterwards.
        if self._exporting:
            return
        self._exporting = True
        self.exclude_btn.setEnabled(False)
        self.finish_btn.setEnabled(False)
        self.status_label.setText("Exporting to library…")
        source = self.source
        thread = _ExportThread(source, start, end, self.library_dir,
                               self.ffmpeg, self.ffprobe, None)
        _PREP_THREADS.add(thread)
        thread.finished.connect(lambda: _PREP_THREADS.discard(thread))
        thread.done.connect(
            lambda dest, err: self._export_done(source, start, end,
                                                dest, err))
        self._export_thread = thread
        thread.start()

    def _export_done(self, source, start, end, dest, error):
        self._exporting = False
        self.exclude_btn.setEnabled(True)
        self.finish_btn.setEnabled(True)
        if error or dest is None:
            QMessageBox.warning(self, "Export failed",
                                error or "Export failed.")
            self.status_label.setText("")
            return
        self._tracker.record(source, start, end)
        self.status_label.setText(f"Exported to library: {dest.name}")
        play_sound(self._meow_path())

    def _montage_now(self, segments):
        """Selection: Montage Now triggers the timing choice.

        Choose 5 / 10 / Custom minutes, click OK, then export.
        Only the selected range(s) will be used for montage."""
        if isinstance(segments, (int, float)):
            segments = [(segments, segments)]
        segments = list(segments)
        listing = ", ".join(
            f"{core.format_timecode(a)} – {core.format_timecode(b)}"
            for a, b in segments)
        dialog = QDialog(self)
        dialog.setWindowTitle("Montage Now")
        dialog.setWindowIcon(app_icon())
        if VERTICAL:
            dialog.resize(460, 520)
        layout = QVBoxLayout(dialog)
        layout.setContentsMargins(24, 20, 24, 20)
        layout.setSpacing(12)
        heading = QLabel("Montage Now")
        heading.setObjectName("title")
        layout.addWidget(heading)
        info = QLabel(
            f"Montage {self.source.name} using only the selected "
            f"range(s): {listing}.\n"
            f"Only the selected range(s) will be used for montage.")
        info.setWordWrap(True)
        layout.addWidget(info)
        timing_label = QLabel("Output time")
        timing_label.setObjectName("section")
        layout.addWidget(timing_label)
        radio_5 = QRadioButton("5 Mins")
        radio_10 = QRadioButton("10 Mins")
        radio_custom = QRadioButton("Custom")
        spin = QDoubleSpinBox()
        spin.setRange(0.5, 60.0)
        spin.setSingleStep(0.5)
        spin.setDecimals(1)
        spin.setSuffix(" mins")
        spin.setFixedWidth(120)
        default = self.default_minutes
        if default == 10.0:
            radio_10.setChecked(True)
            spin.setValue(10.0)
        elif default == 5.0:
            radio_5.setChecked(True)
            spin.setValue(5.0)
        else:
            radio_custom.setChecked(True)
            spin.setValue(default)
        spin.setEnabled(radio_custom.isChecked())
        for radio in (radio_5, radio_10, radio_custom):
            radio.toggled.connect(
                lambda *_: spin.setEnabled(radio_custom.isChecked()))
        timing_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        for radio in (radio_5, radio_10, radio_custom):
            timing_row.addWidget(radio)
        timing_row.addWidget(spin)
        if not VERTICAL:
            timing_row.addStretch(1)
        layout.addLayout(timing_row)
        # Exposed for tests / inspection.
        dialog.radio_5, dialog.radio_10 = radio_5, radio_10
        dialog.radio_custom, dialog.custom_spin = radio_custom, spin
        self._timing_dialog = dialog
        button_row = QHBoxLayout()
        cancel_btn = soften_button(QPushButton("Cancel"))
        cancel_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        cancel_btn.clicked.connect(dialog.reject)
        ok_btn = soften_button(QPushButton("OK"))
        ok_btn.setObjectName("primary")
        ok_btn.setIcon(cat_icon())
        ok_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        ok_btn.clicked.connect(dialog.accept)
        dialog.ok_btn, dialog.cancel_btn = ok_btn, cancel_btn
        button_row.addStretch(1)
        button_row.addWidget(cancel_btn)
        button_row.addWidget(ok_btn)
        layout.addLayout(button_row)
        if dialog.exec() != QDialog.DialogCode.Accepted:
            return False
        if radio_10.isChecked():
            minutes = 10.0
        elif radio_custom.isChecked():
            minutes = float(spin.value())
        else:
            minutes = 5.0
        self.default_minutes = minutes
        source = self.source
        # Shut the preview engine down BEFORE handing off, but off
        # the GUI thread: mpv_terminate_destroy on the GUI thread can
        # deadlock/crash on Windows while its GPU window still needs
        # window messages pumped (Back crash, Cat V0.07).
        def _handoff():
            if self.on_montage is not None:
                self.on_montage(source, segments, minutes)
            self.finished.emit()
        self.shutdown_async(_handoff)
        return True

    def shutdown(self):
        """Synchronous teardown for app exit / tests. Prefer
        shutdown_async() from button handlers (Back/Finish)."""
        if self._shutdown_done:
            return
        self._begin_shutdown()
        self._close_mpv()
        self._finish_shutdown()

    def shutdown_async(self, callback=None):
        """Stop the preview engine without blocking/crashing the GUI.

        V0.07 crashed on Back (Exclusion Creation after excluding,
        Selection Montage): shutdown() called mpv_terminate_destroy
        and QWidget.destroy() on the native preview windows on the
        GUI thread, then the dialog/page closed around them. Now:
        native windows are only hidden (never destroyed while in the
        layout), mpv is stopped and terminated on a worker thread
        while the event loop keeps pumping window messages, and the
        caller is notified only once the engine is really gone."""
        if self._shutdown_done:
            if callback is not None:
                callback()
            return
        if self._shutdown_pending:
            if callback is not None:
                self._shutdown_callbacks.append(callback)
            return
        self._shutdown_pending = True
        self._shutdown_callbacks = [callback] if callback else []
        self._begin_shutdown()
        mpv, self.mpv = self.mpv, None
        if mpv is None:
            self._finish_shutdown()
            return
        try:
            mpv.stop()
        except Exception:
            pass
        done = threading.Event()

        def _close():
            try:
                mpv.close()
            except Exception:
                pass
            done.set()
        threading.Thread(target=_close, name="libmpv-close",
                         daemon=True).start()
        deadline = time.monotonic() + 5.0

        def _poll():
            if done.is_set() or time.monotonic() > deadline:
                self._finish_shutdown()
            else:
                QTimer.singleShot(50, _poll)
        QTimer.singleShot(50, _poll)

    def _begin_shutdown(self):
        self._load_generation += 1  # ignore in-flight async loads
        self.timeline.clear_undo()  # Ctrl+Z cache erased on leaving
        if self._prep_thread is not None:
            self._prep_thread.cancel_event.set()
        if self.player is not None:
            try:
                self.player.stop()
                self.player.setSource(QUrl())
            except Exception:
                pass
        self._fallback_timer.stop()
        self._watchdog.stop()
        self._seek_timer.stop()
        self._set_playing(False)
        # Hide native preview windows; do NOT destroy() them while
        # they are still in the layout / dialog is closing.
        self.preview_stack.setCurrentWidget(self.preview_label)
        for widget in (getattr(self, "mpv_container", None),
                       getattr(self, "video_widget", None)):
            if widget is not None:
                widget.hide()

    def _finish_shutdown(self):
        self._shutdown_done = True
        self._shutdown_pending = False
        callbacks = getattr(self, "_shutdown_callbacks", [])
        self._shutdown_callbacks = []
        for callback in callbacks:
            callback()

    def do_finish(self):
        """Back / Finish: shut down safely, then leave the editor."""
        if self._exporting:
            return
        self.shutdown_async(lambda: self.finished.emit())

    def closeEvent(self, event):
        if self._shutdown_done:
            super().closeEvent(event)
            return
        # Defer the close until the preview engine has stopped;
        # closing the window around a live libmpv child crashed.
        event.ignore()
        if not self._close_requested:
            self._close_requested = True
            self.shutdown_async(lambda: self.close())


class ExcludeMakerDialog(QDialog):
    """In-app Exclude Maker; Exclude fills timestamps, Finish returns."""

    def __init__(self, main_dir, ffmpeg, ffprobe, library_dir,
                 on_range, initial_file=None, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Exclude Maker")
        self.setWindowIcon(app_icon())
        self.resize(500, 1083) if VERTICAL else self.resize(880, 720)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        self.widget = ExcludeMakerWidget(
            main_dir, ffmpeg, ffprobe, library_dir, mode="inapp",
            on_range=on_range, initial_file=initial_file, parent=self)
        self.widget.finished.connect(self.accept)
        layout.addWidget(self.widget)

    def closeEvent(self, event):
        if self.widget._shutdown_done:
            super().closeEvent(event)
            return
        event.ignore()
        self.widget.shutdown_async(lambda: self.close())


class RangeSelectionDialog(QDialog):
    """Range selection mode (1 video): Montage Now exports the range."""

    def __init__(self, main_dir, ffmpeg, ffprobe, library_dir,
                 on_montage, initial_file=None, parent=None,
                 default_minutes=5.0):
        super().__init__(parent)
        self.setWindowTitle("Range Selection")
        self.setWindowIcon(app_icon())
        self.resize(500, 1083) if VERTICAL else self.resize(880, 720)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        self.widget = ExcludeMakerWidget(
            main_dir, ffmpeg, ffprobe, library_dir, mode="range",
            on_montage=on_montage, initial_file=initial_file, parent=self,
            default_minutes=default_minutes)
        self.widget.finished.connect(self.accept)
        layout.addWidget(self.widget)

    def closeEvent(self, event):
        if self.widget._shutdown_done:
            super().closeEvent(event)
            return
        event.ignore()
        self.widget.shutdown_async(lambda: self.close())


class ExcludeMakerWindow(QMainWindow):
    def __init__(self, main_dir: Path):
        super().__init__()
        self.setWindowTitle(
            "Exclude Maker Vertical" if VERTICAL else "Exclude Maker")
        self.setWindowIcon(app_icon())
        if VERTICAL:
            self.resize(500, 1083)
            self.setMinimumSize(400, 720)
        else:
            self.resize(920, 760)
            self.setMinimumSize(760, 580)
        try:
            ffmpeg = core.find_tool("ffmpeg", main_dir)
            ffprobe = core.find_tool("ffprobe", main_dir)
            error = ""
        except core.MontageError as exc:
            ffmpeg = ffprobe = ""
            error = str(exc)
        self.widget = ExcludeMakerWidget(
            main_dir, ffmpeg, ffprobe, main_dir / "library",
            mode="standalone", parent=self)
        self.widget.finished.connect(self.close)
        self.setCentralWidget(self.widget)
        if error:
            QMessageBox.warning(self, "Missing tools", error)


def main(main_dir: Path | None = None):
    """Standalone entry. main_dir is the main portable folder (parent of
    the Exclude Maker folder) holding runtime/, tools/, library/."""
    os.environ.setdefault(
        "QT_FFMPEG_DECODING_HW_DEVICE_TYPES", "d3d11va,dxva2,cuda")
    if main_dir is None:
        here = Path(__file__).resolve().parent
        main_dir = here.parent if here.name == "Exclude Maker" else here
    app = QApplication(sys.argv)
    app.setApplicationName(
        "Exclude Maker Vertical" if VERTICAL else "Exclude Maker")
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(STYLESHEET + VERTICAL_STYLESHEET
                      if VERTICAL else STYLESHEET)
    window = ExcludeMakerWindow(Path(main_dir))
    window.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
