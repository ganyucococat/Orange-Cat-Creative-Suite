"""Smooth preview (libmpv) + timeline for Manual Trim / two-startings.

libmpv plays the original directly with hardware decoding (same
engine as Episode to Montage V0.06+). If libmpv cannot load, falls
back to QtMultimedia; a poster frame shows instantly either way so
the preview is never blank. Native preview windows are released on
shutdown() -- orphan native children broke minimize/restore and
left main-window buttons dead in montage V0.06, so editors must
shutdown() when leaving/closing.
"""

from __future__ import annotations

import os
import tempfile
import threading
import time
from pathlib import Path

from PySide6.QtCore import QEvent, QObject, Qt, QThread, QTimer, QUrl, Signal
from PySide6.QtGui import QColor, QFont, QKeySequence, QPainter, QPixmap
from PySide6.QtWidgets import QGestureRecognizer
try:
    from PySide6.QtWidgets import QPinchGesture
except Exception:
    QPinchGesture = None
from PySide6.QtWidgets import (
    QFrame, QLabel, QSizePolicy, QStackedLayout, QWidget,
)

try:
    from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
    from PySide6.QtMultimediaWidgets import QVideoWidget
    HAS_MULTIMEDIA = True
except Exception:
    HAS_MULTIMEDIA = False

try:
    import mpv_player
    HAS_MPV_MODULE = True
except Exception:
    mpv_player = None
    HAS_MPV_MODULE = False

import trimmer_core as core
from theme import MUTED_PURPLE, ORANGE, PANEL_PURPLE, WHITE

APP_DIR = Path(__file__).resolve().parent


class _MpvBridge(QObject):
    position = Signal(float)
    pause_changed = Signal(bool)
    file_loaded = Signal()
    end_file = Signal(int)
    error = Signal(str)


class _PosterThread(QThread):
    ready = Signal(object)

    def __init__(self, source, ffmpeg, at, dest):
        super().__init__(None)  # no Qt parent: outlives page switches
        self.source, self.ffmpeg, self.at, self.dest = source, ffmpeg, at, dest

    def run(self):
        self.ready.emit(core.extract_poster_frame(
            self.source, self.ffmpeg, self.at, self.dest))


_POSTER_THREADS = set()


class PreviewWidget(QFrame):
    """Video preview: libmpv first, QtMultimedia fallback, poster."""

    position_changed = Signal(float)
    playing_changed = Signal(bool)
    status_changed = Signal(str)
    range_ended = Signal()

    def __init__(self, ffmpeg="", parent=None):
        super().__init__(parent)
        self.ffmpeg = ffmpeg
        self.setObjectName("previewFrame")
        self.setMinimumHeight(280)
        self.source = None
        self.range_start = 0.0
        self.range_end = None
        self.position = 0.0
        self.playing = False
        self.volume = 80
        self.mpv = None
        self._mpv_failed = False
        self._loaded = False
        self._poster = None
        self._load_generation = 0
        self._shutdown_pending = False
        self._shutdown_callbacks = []
        self._autoplay = False
        self._watchdog = QTimer(self)
        self._watchdog.setSingleShot(True)
        self._watchdog.timeout.connect(self._load_watchdog)
        self._tmpdir = Path(tempfile.mkdtemp(prefix="trimmer-poster-"))
        self._bridge = _MpvBridge(self)
        self._bridge.position.connect(self._on_position)
        self._bridge.pause_changed.connect(self._on_pause)
        self._bridge.file_loaded.connect(self._on_file_loaded)
        self._bridge.end_file.connect(lambda _r: self._on_pause(True))
        self._bridge.error.connect(self._on_mpv_error)

        stack = QStackedLayout(self)
        stack.setContentsMargins(10, 10, 10, 10)
        self.label = QLabel("Preview\n\nLoad a video to preview it here.")
        self.label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.label.setWordWrap(True)
        self.label.setSizePolicy(QSizePolicy.Policy.Ignored,
                                 QSizePolicy.Policy.Ignored)
        stack.addWidget(self.label)
        # Native child libmpv renders into (wid embedding). The
        # styled frame is this QFrame, never the surface itself.
        self.mpv_container = QWidget()
        self.mpv_container.setAttribute(Qt.WidgetAttribute.WA_NativeWindow, True)
        self.mpv_container.setAttribute(
            Qt.WidgetAttribute.WA_DontCreateNativeAncestors, True)
        self.mpv_container.setAutoFillBackground(True)
        pal = self.mpv_container.palette()
        pal.setColor(pal.ColorRole.Window, QColor("black"))
        self.mpv_container.setPalette(pal)
        stack.addWidget(self.mpv_container)
        self.video_widget = None
        self.player = None
        self.audio = None
        if HAS_MULTIMEDIA:
            self.player = QMediaPlayer(self)
            self.audio = QAudioOutput(self)
            self.audio.setVolume(0.8)
            self.player.setAudioOutput(self.audio)
            self.video_widget = QVideoWidget()
            self.video_widget.setAspectRatioMode(
                Qt.AspectRatioMode.KeepAspectRatio)
            self.video_widget.setAttribute(
                Qt.WidgetAttribute.WA_StyledBackground, False)
            pal = self.video_widget.palette()
            pal.setColor(pal.ColorRole.Window, QColor("black"))
            self.video_widget.setPalette(pal)
            self.player.setVideoOutput(self.video_widget)
            stack.addWidget(self.video_widget)
            self.player.positionChanged.connect(
                lambda ms: self._on_position(ms / 1000.0))
            self.player.playbackStateChanged.connect(
                lambda st: self._on_pause(
                    st != QMediaPlayer.PlaybackState.PlayingState))
            self.player.errorOccurred.connect(
                lambda _e, msg="": self.status_changed.emit(
                    "Preview loading"))
        self.stack = stack
        self.stack.setCurrentWidget(self.label)

    # -- engine ------------------------------------------------------
    def _ensure_mpv(self):
        if self.mpv is not None:
            return True
        if self._mpv_failed or not HAS_MPV_MODULE:
            return False
        if os.environ.get("VT_DISABLE_MPV") == "1":
            self._mpv_failed = True
            return False
        try:
            wid = int(self.mpv_container.winId())
            self.mpv = mpv_player.MpvPlayer.create(
                wid, main_dir=APP_DIR,
                on_position=self._bridge.position.emit,
                on_pause_changed=self._bridge.pause_changed.emit,
                on_file_loaded=self._bridge.file_loaded.emit,
                on_end_file=self._bridge.end_file.emit,
                on_error=self._bridge.error.emit)
        except Exception:
            self.mpv = None
            self._mpv_failed = True
            return False
        return True

    @property
    def engine_name(self):
        return "libmpv" if self.mpv is not None else "Qt fallback"

    def load(self, path, start=0.0, end=None, autoplay=False):
        # Async-friendly load (V0.09): never probe/create the native
        # engine synchronously in a button handler -- that froze the
        # window as "Not Responding / Preview loading" on Windows.
        # Poster extracts on a thread; engine starts after the page
        # has painted; a watchdog falls back instead of blank.
        self._load_generation += 1
        gen = self._load_generation
        self.source = Path(path)
        self.range_start = max(0.0, float(start))
        self.range_end = None if end is None else float(end)
        self.position = self.range_start
        self._loaded = False
        self._poster = None
        self._autoplay = autoplay
        self.stack.setCurrentWidget(self.label)
        self.label.setPixmap(QPixmap())
        self.label.setText("Preview loading")
        self.status_changed.emit("Preview loading")
        if self.ffmpeg:
            dest = self._tmpdir / f"poster-{gen}.jpg"
            thread = _PosterThread(self.source, self.ffmpeg,
                                   self.range_start + 0.5, dest)
            thread.ready.connect(
                lambda p, g=gen: self._poster_ready(p, g))
            _POSTER_THREADS.add(thread)
            thread.finished.connect(lambda: _POSTER_THREADS.discard(thread))
            thread.start()
        self._watchdog.start(10000)
        QTimer.singleShot(30, lambda g=gen: self._start_engine(g))

    def _start_engine(self, gen):
        if gen != self._load_generation or self.source is None:
            return
        if self._shutdown_pending:
            return
        if self._ensure_mpv():
            self.mpv.set_volume(self.volume)
            self.mpv.load(self.source, start_seconds=self.range_start,
                          paused=not self._autoplay)
        elif self.player is not None:
            self.audio.setVolume(self.volume / 100.0)
            self.player.setSource(QUrl.fromLocalFile(str(self.source)))
            self.player.setPosition(int(self.range_start * 1000))
            self.stack.setCurrentWidget(self.video_widget)
            self._loaded = True
            self._watchdog.stop()
            self.status_changed.emit("Preview ready")
            if self._autoplay:
                self.player.play()
        else:
            self._show_poster()
            self.status_changed.emit(
                "Preview ready" if self._poster is not None
                else "Preview loading")

    def _load_watchdog(self):
        """Engine never reported loaded: show poster/Qt fallback,
        never a blank Preview loading forever."""
        if self._loaded or self.source is None:
            return
        if self.mpv is not None:
            # Treat as failed engine, fall back once.
            self._on_mpv_error("preview load timeout")
            return
        self._show_poster()
        self.status_changed.emit(
            "Preview ready" if self._poster is not None
            else "Preview loading")

    def _poster_ready(self, path, gen=None):
        if gen is not None and gen != self._load_generation:
            return
        if path is None or self.source is None:
            return  # editor was emptied; don't resurrect footage
        pix = QPixmap(str(path))
        if pix.isNull():
            return
        self._poster = pix
        if not self._loaded:
            self._show_poster()

    def _show_poster(self):
        if self._poster is None:
            return
        size = self.size()
        self.label.setText("")
        self.label.setPixmap(self._poster.scaled(
            max(320, size.width() - 28), max(180, size.height() - 28),
            Qt.AspectRatioMode.KeepAspectRatio,
            Qt.TransformationMode.FastTransformation))
        self.stack.setCurrentWidget(self.label)

    def _on_file_loaded(self):
        self._loaded = True
        self._watchdog.stop()
        self.status_changed.emit("Preview ready")
        if self.mpv is not None:
            self.stack.setCurrentWidget(self.mpv_container)

    def _on_mpv_error(self, message):
        # Fall back once to Qt/poster instead of a dead preview.
        if self.mpv is not None:
            try:
                self.mpv.close()
            except Exception:
                pass
            self.mpv = None
        self._mpv_failed = True
        self._loaded = False
        self._watchdog.stop()
        if self.source is not None and self.player is not None:
            self.player.setSource(QUrl.fromLocalFile(str(self.source)))
            self.player.setPosition(int(self.position * 1000))
            self.stack.setCurrentWidget(self.video_widget)
            self._loaded = True
            self.status_changed.emit("Preview ready")
        else:
            self._show_poster()
            self.status_changed.emit("Preview loading")

    def _on_position(self, seconds):
        self.position = float(seconds)
        self.position_changed.emit(self.position)
        if (self.range_end is not None and self.playing
                and self.position >= self.range_end):
            self.pause()
            self.seek(self.range_end, exact=True)
            self.range_ended.emit()

    def _on_pause(self, paused):
        self.playing = not paused
        self.playing_changed.emit(self.playing)

    # -- transport -----------------------------------------------------
    def play(self):
        if self.range_end is not None and self.position >= self.range_end - 0.05:
            self.seek(self.range_start, exact=True)
        if self.mpv is not None:
            self.mpv.play()
        elif self.player is not None:
            self.player.play()

    def pause(self):
        if self.mpv is not None:
            self.mpv.pause()
        elif self.player is not None:
            self.player.pause()
        self._on_pause(True)

    def toggle(self):
        if self.playing:
            self.pause()
        else:
            self.play()

    def seek(self, seconds, exact=True):
        seconds = max(0.0, float(seconds))
        self.position = seconds
        if self.mpv is not None:
            self.mpv.seek(seconds, exact=exact)
        elif self.player is not None:
            self.player.setPosition(int(seconds * 1000))

    def set_volume(self, percent):
        self.volume = max(0, min(100, int(percent)))
        if self.mpv is not None:
            self.mpv.set_volume(self.volume)
        if self.audio is not None:
            self.audio.setVolume(self.volume / 100.0)

    def clear(self):
        """Empty the preview completely (fresh editor screen)."""
        self._load_generation += 1
        self._watchdog.stop()
        self.shutdown()
        self._empty_ui()

    def clear_async(self, callback=None):
        self._load_generation += 1
        self._watchdog.stop()
        def _done():
            self._empty_ui()
            if callback is not None:
                callback()
        self.shutdown_async(_done)

    def _empty_ui(self):
        self.source = None
        self.range_start = 0.0
        self.range_end = None
        self.position = 0.0
        self._poster = None
        self.label.setPixmap(QPixmap())
        self.label.setText("Preview\n\nLoad a video to preview it here.")
        self.stack.setCurrentWidget(self.label)

    def shutdown(self):
        """Synchronous teardown for app exit/tests. Prefer
        shutdown_async() from button handlers (Back)."""
        self._load_generation += 1
        self._watchdog.stop()
        if self.mpv is not None:
            mpv, self.mpv = self.mpv, None
            try:
                mpv.stop()
            except Exception:
                pass
            try:
                mpv.close()
            except Exception:
                pass
        self._stop_qt_player()
        self.playing = False
        self._loaded = False
        self.stack.setCurrentWidget(self.label)

    def _stop_qt_player(self):
        if self.player is not None:
            try:
                self.player.stop()
                self.player.setSource(QUrl())
            except Exception:
                pass

    def shutdown_async(self, callback=None):
        """Port of montage V0.08 Back-crash fix: hide native window
        (never destroy while in layout), terminate libmpv on a
        worker thread while GUI keeps pumping messages, defer the
        caller's navigation until engine is really gone (5s cap).
        Idempotent; callbacks queue while pending."""
        self._load_generation += 1
        self._watchdog.stop()
        if self._shutdown_pending:
            if callback is not None:
                self._shutdown_callbacks.append(callback)
            return
        mpv, self.mpv = self.mpv, None
        self._stop_qt_player()
        self.playing = False
        self._loaded = False
        self.stack.setCurrentWidget(self.label)
        if mpv is None:
            if callback is not None:
                callback()
            return
        self._shutdown_pending = True
        self._shutdown_callbacks = [callback] if callback else []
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
                self._shutdown_pending = False
                callbacks, self._shutdown_callbacks = \
                    self._shutdown_callbacks, []
                for cb in callbacks:
                    cb()
            else:
                QTimer.singleShot(50, _poll)
        QTimer.singleShot(50, _poll)


class TimelineWidget(QWidget):
    """Premiere-style timeline: ruler, clear detailed stereo audio
    waveform, highlighted keep-range, draggable markers, playhead,
    zoom. Waveform peaks are cached by the caller (trimmer_core) and
    painted from a static pixmap, so playback/scrubbing stay smooth."""

    changed = Signal()
    seek_requested = Signal(float)

    TRACK_Y = 24
    TRACK_H = 92

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setMinimumHeight(132)
        self.setMouseTracking(True)
        self.setFocusPolicy(Qt.FocusPolicy.StrongFocus)
        # Touch: tap/drag markers+playhead (mouse events are
        # synthesised from touch), pinch zoom via gesture, scroll.
        self.setAttribute(Qt.WidgetAttribute.WA_AcceptTouchEvents, True)
        if QPinchGesture is not None:
            self.grabGesture(Qt.GestureType.PinchGesture)
        self._pinch_start_zoom = None
        self._pinch_centre_time = None
        self.duration = 0.0
        self.marker_start = 0.0
        self.marker_end = 0.0
        self.playhead = 0.0
        self.zoom = 1.0
        self.view_start = 0.0
        self._drag = None
        self.min_gap = 0.1
        self.waveform = []          # [[(lo,hi),...] L, [...] R]
        self.waveform_loading = False
        self._static_cache = None
        self._static_key = None
        # Ctrl+Z undo / Ctrl+Shift+Z redo: previous selection
        # states, last 5 moves only each way.
        self._undo_stack = []
        self._redo_stack = []
        self._drag_start_state = None
        self._drag_undo_pushed = False

    # -- undo (Ctrl+Z, last 5 selection moves) ---------------------------
    def _selection_state(self):
        return (self.marker_start, self.marker_end, self.playhead)

    def _push_undo(self, state=None):
        # A fresh selection move invalidates the redo history.
        self._redo_stack.clear()
        state = self._selection_state() if state is None else state
        if self._undo_stack and self._undo_stack[-1] == state:
            return
        self._undo_stack.append(state)
        del self._undo_stack[:-5]  # keep only the last 5 moves

    def _restore_selection(self, state):
        start, end, playhead = state
        self.marker_start, self.marker_end = start, end
        self.playhead = max(0.0, min(self.duration, playhead))
        self._clamp_view()
        self.update(); self.changed.emit()
        self.seek_requested.emit(self.playhead)

    def undo(self):
        """Restore the previous timeline selection; False if none."""
        if not self._undo_stack:
            return False
        self._redo_stack.append(self._selection_state())
        del self._redo_stack[:-5]
        self._restore_selection(self._undo_stack.pop())
        return True

    def redo(self):
        """Re-apply an undone timeline selection; False if none."""
        if not self._redo_stack:
            return False
        self._undo_stack.append(self._selection_state())
        del self._undo_stack[:-5]
        self._restore_selection(self._redo_stack.pop())
        return True

    def clear_undo(self):
        """Erase the Ctrl+Z / Ctrl+Shift+Z cache (leaving screen)."""
        self._undo_stack.clear()
        self._redo_stack.clear()
        self._drag_start_state = None
        self._drag_undo_pushed = False

    def clear(self):
        """Empty the timeline completely (fresh editor screen)."""
        self.duration = 0.0
        self.marker_start = self.marker_end = self.playhead = 0.0
        self.zoom, self.view_start = 1.0, 0.0
        self._drag = None
        self.waveform = []
        self.waveform_loading = False
        self._static_cache = None
        self.clear_undo()
        self.update(); self.changed.emit()

    def set_waveform(self, peaks):
        self.waveform = list(peaks or [])
        self.waveform_loading = False
        self._static_cache = None
        self.update()

    def set_waveform_loading(self, loading=True):
        self.waveform_loading = bool(loading)
        if loading:
            self.waveform = []
            self._static_cache = None
        self.update()

    def set_duration(self, duration):
        self.duration = max(0.0, float(duration))
        self.marker_start, self.marker_end = 0.0, self.duration
        self.playhead, self.zoom, self.view_start = 0.0, 1.0, 0.0
        self.waveform = []
        self._static_cache = None
        self.clear_undo()
        self.update(); self.changed.emit()

    def reset_markers(self):
        if (self.marker_start, self.marker_end) != (0.0, self.duration):
            self._push_undo()
        self.marker_start, self.marker_end = 0.0, self.duration
        self.update(); self.changed.emit()

    def _note_selection_move(self):
        """Record pre-move state for Ctrl+Z (once per drag gesture)."""
        if self._drag in ("start", "end"):
            if not self._drag_undo_pushed:
                self._push_undo(self._drag_start_state)
                self._drag_undo_pushed = True
        else:
            self._push_undo()

    def set_marker_start(self, t):
        new = max(0.0, min(float(t), self.marker_end - self.min_gap))
        if new != self.marker_start:
            self._note_selection_move()
            self.marker_start = new
        self.update(); self.changed.emit()
        return self.marker_start

    def set_marker_end(self, t):
        new = min(self.duration,
                  max(float(t), self.marker_start + self.min_gap))
        if new != self.marker_end:
            self._note_selection_move()
            self.marker_end = new
        self.update(); self.changed.emit()
        return self.marker_end

    def snap_start_to_playhead(self):
        return self.set_marker_start(self.playhead)

    def snap_end_to_playhead(self):
        return self.set_marker_end(self.playhead)

    def view_span(self):
        return self.duration / self.zoom if self.duration else 1.0

    def _clamp_view(self):
        span = self.view_span()
        self.view_start = max(0.0, min(self.view_start,
                                       max(0.0, self.duration - span)))

    def time_to_x(self, t):
        return (t - self.view_start) / (self.view_span() or 1.0) * max(1, self.width())

    def x_to_time(self, x):
        t = self.view_start + x / max(1, self.width()) * self.view_span()
        return max(0.0, min(self.duration, t))

    def set_playhead(self, t, emit_seek=False):
        self.playhead = max(0.0, min(self.duration, float(t)))
        span = self.view_span()
        if self.playhead < self.view_start:
            self.view_start = self.playhead
        elif self.playhead > self.view_start + span:
            self.view_start = self.playhead - span
        self._clamp_view()
        self.update(); self.changed.emit()
        if emit_seek:
            self.seek_requested.emit(self.playhead)

    def zoom_in(self):
        self._set_zoom(min(40.0, self.zoom * 1.6))

    def zoom_out(self):
        self._set_zoom(max(1.0, self.zoom / 1.6))

    def _set_zoom(self, zoom, centre_time=None, centre_frac=0.5):
        self.zoom = max(1.0, min(40.0, float(zoom)))
        centre = self.playhead if centre_time is None else centre_time
        self.view_start = centre - self.view_span() * centre_frac
        self._clamp_view(); self.update(); self.changed.emit()

    def pinch_zoom(self, scale_factor, centre_x=None):
        """Pinch in/out: scale timeline zoom, anchored at the
        pinch centre so the time under the fingers stays put."""
        if self.duration <= 0 or scale_factor <= 0:
            return self.zoom
        if centre_x is None:
            centre_x = self.width() / 2
        centre_time = self.x_to_time(centre_x)
        frac = centre_x / max(1, self.width())
        self._set_zoom(self.zoom * scale_factor,
                       centre_time=centre_time, centre_frac=frac)
        return self.zoom

    def event(self, event):
        if (QPinchGesture is not None
                and event.type() == QEvent.Type.Gesture):
            gesture = event.gesture(Qt.GestureType.PinchGesture)
            if gesture is not None and self.duration > 0:
                state = gesture.state()
                if state == Qt.GestureState.GestureStarted:
                    self._pinch_start_zoom = self.zoom
                    centre = gesture.centerPoint()
                    self._pinch_centre_time = self.x_to_time(centre.x())
                    self._pinch_centre_frac = \
                        centre.x() / max(1, self.width())
                    self._drag = None  # pinch wins over marker drag
                elif state in (Qt.GestureState.GestureUpdated,
                               Qt.GestureState.GestureFinished):
                    if self._pinch_start_zoom:
                        self._set_zoom(
                            self._pinch_start_zoom
                            * gesture.totalScaleFactor(),
                            centre_time=self._pinch_centre_time,
                            centre_frac=getattr(
                                self, "_pinch_centre_frac", 0.5))
                if state in (Qt.GestureState.GestureFinished,
                             Qt.GestureState.GestureCanceled):
                    self._pinch_start_zoom = None
                event.accept()
                return True
        return super().event(event)

    def _snap(self, t):
        return self.playhead if abs(
            self.time_to_x(t) - self.time_to_x(self.playhead)) <= 10 else t

    # -- painting --------------------------------------------------------
    def _ruler_step(self):
        span = self.view_span()
        for step in (1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800):
            if span / step <= 12:
                return step
        return 3600

    def _render_static(self):
        """Ruler + detailed stereo waveform, cached in a pixmap."""
        pix = QPixmap(max(1, self.width()), max(1, self.height()))
        pix.fill(Qt.GlobalColor.transparent)
        painter = QPainter(pix)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, track_y, track_h = self.width(), self.TRACK_Y, self.TRACK_H
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor("#1d1440"))
        painter.drawRoundedRect(0, track_y, w, track_h, 8, 8)
        if self.duration > 0:
            # Time ruler with labels (Premiere-style).
            step = self._ruler_step()
            font = QFont()
            font.setPointSize(8)
            painter.setFont(font)
            t = int(self.view_start // step) * step
            while t <= self.view_start + self.view_span() + step:
                x = self.time_to_x(t)
                if 0 <= x <= w:
                    painter.setPen(QColor(MUTED_PURPLE))
                    painter.drawLine(int(x), track_y - 6, int(x), track_y)
                    painter.setPen(QColor(WHITE))
                    label = core.format_timecode(t)
                    painter.drawText(int(x) + 3, track_y - 8, label)
                    painter.setPen(Qt.PenStyle.NoPen)
                t += step
            if self.waveform:
                self._paint_waveform(painter, w, track_y, track_h)
            elif self.waveform_loading:
                painter.setPen(QColor(WHITE))
                painter.drawText(12, track_y + track_h // 2,
                                 "Loading audio waveform\u2026")
            else:
                painter.setPen(QColor(WHITE))
                painter.drawText(12, track_y + track_h // 2,
                                 "No audio waveform")
        painter.end()
        return pix

    def _paint_waveform(self, painter, w, track_y, track_h):
        """Per-pixel min/max aggregation: detailed at every zoom."""
        channels = self.waveform[:2]
        lane_h = track_h / max(1, len(channels))
        buckets = len(channels[0]) if channels else 0
        if not buckets:
            return
        span = self.view_span() or 1.0
        for ch, pairs in enumerate(channels):
            lane_y = track_y + ch * lane_h
            mid = lane_y + lane_h / 2
            amp = lane_h / 2 - 3
            # Lane separator + centre line.
            painter.setPen(QColor("#3a2a6e"))
            painter.drawLine(0, int(mid), w, int(mid))
            if ch:
                painter.drawLine(0, int(lane_y), w, int(lane_y))
            painter.setPen(QColor("#a8d8ff"))
            for x in range(w):
                t0 = self.view_start + x / max(1, w) * span
                t1 = self.view_start + (x + 1) / max(1, w) * span
                i0 = max(0, min(buckets - 1,
                                int(t0 / self.duration * buckets)))
                i1 = max(i0 + 1, min(buckets,
                                     int(t1 / self.duration * buckets) + 1))
                lo = min(p[0] for p in pairs[i0:i1])
                hi = max(p[1] for p in pairs[i0:i1])
                y1 = mid - hi * amp
                y2 = mid - lo * amp
                if y2 - y1 < 1:
                    y2 = y1 + 1
                painter.drawLine(x, int(y1), x, int(y2))
            painter.setPen(QColor(WHITE))
            painter.drawText(6, int(lane_y) + 13, "L" if ch == 0 else "R")
        painter.setPen(Qt.PenStyle.NoPen)

    def paintEvent(self, event):
        key = (self.width(), self.height(), round(self.duration, 3),
               round(self.zoom, 4), round(self.view_start, 3),
               len(self.waveform[0]) if self.waveform else 0,
               self.waveform_loading)
        if self._static_cache is None or self._static_key != key:
            self._static_cache = self._render_static()
            self._static_key = key
        painter = QPainter(self)
        painter.drawPixmap(0, 0, self._static_cache)
        if self.duration > 0:
            painter.setRenderHint(QPainter.RenderHint.Antialiasing)
            w, track_y, track_h = self.width(), self.TRACK_Y, self.TRACK_H
            painter.setPen(Qt.PenStyle.NoPen)
            x1 = self.time_to_x(self.marker_start)
            x2 = self.time_to_x(self.marker_end)
            # Dim the trimmed-out parts, keep waveform readable.
            dim = QColor(0, 0, 0, 110)
            painter.setBrush(dim)
            if x1 > 0:
                painter.drawRect(0, track_y, int(min(w, x1)), track_h)
            if x2 < w:
                painter.drawRect(int(max(0, x2)), track_y,
                                 int(w - max(0, x2)), track_h)
            # Keep-range border.
            painter.setPen(QColor(ORANGE))
            painter.setBrush(Qt.BrushStyle.NoBrush)
            painter.drawRoundedRect(int(max(0, x1)), track_y,
                                    int(min(w, x2) - max(0, x1)),
                                    track_h, 8, 8)
            painter.setPen(Qt.PenStyle.NoPen)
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

    def mousePressEvent(self, event):
        if self.duration <= 0:
            return
        x = event.position().x()
        cand = {"start": abs(x - self.time_to_x(self.marker_start)),
                "end": abs(x - self.time_to_x(self.marker_end)),
                "playhead": abs(x - self.time_to_x(self.playhead))}
        nearest = min(cand, key=cand.get)
        self._drag = nearest if cand[nearest] <= 14 else "playhead"
        self._drag_start_state = self._selection_state()
        self._drag_undo_pushed = False
        self._apply_drag(x)

    def mouseMoveEvent(self, event):
        if self._drag and self.duration > 0:
            self._apply_drag(event.position().x())

    def mouseReleaseEvent(self, event):
        was, self._drag = self._drag, None
        self._drag_start_state = None
        self._drag_undo_pushed = False
        if was == "playhead":
            self.seek_requested.emit(self.playhead)

    def _apply_drag(self, x):
        t = self.x_to_time(x)
        if self._drag == "start":
            self.set_marker_start(self._snap(t))
        elif self._drag == "end":
            self.set_marker_end(self._snap(t))
        else:
            self.set_playhead(t, emit_seek=True)

    def wheelEvent(self, event):
        if self.duration <= 0:
            return
        # Windows touchpad pinch arrives as Ctrl+wheel; mouse
        # Ctrl+wheel too. Plain scroll moves the playhead.
        if event.modifiers() & Qt.KeyboardModifier.ControlModifier:
            delta = event.angleDelta().y()
            if delta == 0:
                delta = event.pixelDelta().y()
            if delta:
                factor = 1.0015 ** delta
                self.pinch_zoom(factor, event.position().x())
            event.accept()
            return
        if event.angleDelta().y() == 0 and event.pixelDelta().y() == 0:
            return
        dy = event.angleDelta().y() or event.pixelDelta().y()
        step = 5.0 if dy > 0 else -5.0
        self.set_playhead(self.playhead + step, emit_seek=True)
        event.accept()

    def keyPressEvent(self, event):
        if event.matches(QKeySequence.StandardKey.Redo) or (
                event.modifiers() & Qt.KeyboardModifier.ControlModifier
                and event.modifiers() & Qt.KeyboardModifier.ShiftModifier
                and event.key() == Qt.Key.Key_Z):
            self.redo(); event.accept(); return
        if event.matches(QKeySequence.StandardKey.Undo):
            self.undo(); event.accept(); return
        # Arrow keys move the play marker when the timeline has focus
        # (application shortcuts in gui.py cover every other focus).
        if self.duration > 0 and event.key() in (
                Qt.Key.Key_Left, Qt.Key.Key_Right):
            step = -5.0 if event.key() == Qt.Key.Key_Left else 5.0
            if event.modifiers() & Qt.KeyboardModifier.ShiftModifier:
                step *= 6
            self.set_playhead(self.playhead + step, emit_seek=True)
            event.accept()
            return
        super().keyPressEvent(event)
