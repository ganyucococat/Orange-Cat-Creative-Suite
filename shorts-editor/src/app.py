"""Shorts Editor V0.03 — no black ffmpeg console windows, playback audio fix. V0.02 — Premiere timeline/canvas/preview (see Editor V0.05), Scene 2 preview duplicate fixed, properties right. V0.01 — horizontal window, opens to Scene 1.

Scene 1 (default, like Remix Selection Montage): Sources left
(Editor thumbnail grid, drag files in, double-click/tap a source
opens a player window), Preview right, 1 video + 1 audio channel
timeline (first-frame thumbnail, waveform) with start/end markers.
Drag a source onto the timeline to enter clipping mode.
Add Selection saves the marked portion and resets the markers;
Next puts current + previous selections into the Real timeline.
Scene 2 (proper editor, mirrors Editor): tools left of timeline,
mute/lock/visibility, linked audio (horizontal only), move up/down
to create multiple channels (1 per drag), no overlap, double-click
preview/timeline layer for transform in the Preview. Right buttons:
Add new clips (back to Scene 1; new clips append to the end of
channel 1, following the longer of video/audio), PNGtuber
(disabled for now). Export button on top in both scenes.
Preview plays through embedded libmpv, poster fallback.
"""
from __future__ import annotations
import hashlib, json, math, os, subprocess, sys, tempfile, threading, time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from editor_core import (Project, Clip, classify, probe, export_project,
                         find_tool, waveform_peaks,
                         run_hidden, popen_hidden)
from shorts_core import Selection, append_selections, build_export_project
from editor_app import (CSS, SourceList, Timeline, PreviewPanel,
                        PropertiesPanel, SourcePreview, ExportDialog,
                        ToolButton, paths_from_mime, accept_drop,
                        placeholder_pixmap, THUMB_DIR)
from PySide6.QtCore import Qt, QTimer, QSize, Signal, QPoint, QPointF
from PySide6.QtGui import QColor, QPainter, QPen, QFont, QPixmap, QShortcut, QKeySequence, QIcon
from PySide6.QtWidgets import *

ROOT = Path(__file__).resolve().parent
APP_NAME = "Shorts Editor"
DEF_W, DEF_H = 1080, 1920  # Shorts output; window itself is horizontal

def fmt(t):
    return f"{int(t // 60):02d}:{t % 60:05.2f}"

class ClipTimeline(QWidget):
    """Scene 1 timeline: one video channel (thumbnail at start) over
    one audio channel (waveform), start/end markers, playhead."""
    HEADER = 52; RULER = 26; LANE = 62
    def __init__(self, win):
        super().__init__()
        self.win = win; self.px = 28.0; self.scroll = 0.0
        self._drag = None
        self.setAcceptDrops(True); self.setFocusPolicy(Qt.StrongFocus)
        self.setMinimumHeight(self.RULER + self.LANE * 2 + 8)
        self.setMouseTracking(True)
    def x_of(self, t):
        return self.HEADER + (t - self.scroll) * self.px
    def t_of(self, x):
        return max(0.0, self.scroll + (x - self.HEADER) / self.px)
    def paintEvent(self, e):
        win = self.win; p = QPainter(self)
        p.fillRect(self.rect(), QColor("#1D1438"))
        lanes = (("V1", self.RULER, "#4A2A0E", "#7A3E0A"),
                 ("A1", self.RULER + self.LANE, "#2B1B52", "#3B2566"))
        for tid, y, lane, head in lanes:
            p.fillRect(self.HEADER, y, self.width() - self.HEADER, self.LANE, QColor(lane))
            p.fillRect(0, y, self.HEADER, self.LANE, QColor(head))
            p.setPen(QColor("#FFB25E" if tid == "V1" else "#B9AEE0"))
            p.setFont(QFont("", 11, QFont.Bold)); p.drawText(8, y + 22, tid)
        dur = max(win.clip_duration + 10, self.scroll + 30)
        p.setPen(QColor("#B9AEE0")); p.setFont(QFont("", 9))
        step = 1 if self.px >= 45 else 2 if self.px >= 22 else 5 if self.px >= 10 else 10
        t = int(self.scroll // step) * step
        while t < dur:
            x = self.x_of(t)
            if x >= self.HEADER:
                p.drawLine(int(x), self.RULER - 8, int(x), self.height())
                p.drawText(int(x) + 2, 16, f"{int(t // 60):02d}:{int(t % 60):02d}")
            t += step
        if win.clip_path:
            x0, x1 = self.x_of(0), self.x_of(win.clip_duration)
            # selected region
            sx, ex = self.x_of(win.marker_start), self.x_of(win.marker_end)
            for y in (self.RULER, self.RULER + self.LANE):
                p.fillRect(int(max(sx, self.HEADER)), y + 3,
                           int(max(0, ex - max(sx, self.HEADER))),
                           self.LANE - 6, QColor(255, 121, 0, 70))
            kind = classify(win.clip_path)
            if kind in ("video", "image"):
                y = self.RULER
                p.fillRect(int(max(x0, self.HEADER)), y + 3,
                           int(max(0, x1 - max(x0, self.HEADER))),
                           self.LANE - 6, QColor("#B85C00"))
                pix = win.clip_thumb_pixmap(Clip(win.clip_path, kind, "V1"))
                text_x = int(max(x0, self.HEADER)) + 5
                if pix is not None and not pix.isNull() and x0 >= self.HEADER:
                    th = self.LANE - 10; tw = int(th * 16 / 9)
                    p.drawPixmap(int(x0) + 2, y + 5, tw, th, pix)
                    text_x = int(x0) + tw + 6
                p.setPen(QColor("white")); p.setFont(QFont("", 9, QFont.Bold))
                p.drawText(text_x, y + 16, Path(win.clip_path).name[:48])
            if kind == "audio" or win.clip_info.get("has_audio"):
                y = self.RULER + self.LANE
                p.fillRect(int(max(x0, self.HEADER)), y + 3,
                           int(max(0, x1 - max(x0, self.HEADER))),
                           self.LANE - 6, QColor("#4A3785"))
                peaks = win.waveform_for_path(win.clip_path)
                if peaks:
                    p.setPen(QPen(QColor("#D8CEFF"), 1))
                    mid = y + self.LANE / 2; amp = (self.LANE - 14) / 2
                    n = len(peaks)
                    for px_i in range(int(max(x0, self.HEADER)) + 2, int(x1) - 2, 2):
                        idx = int((px_i - x0) / self.px /
                                  max(win.clip_duration, .1) * n)
                        if 0 <= idx < n:
                            a = max(1.0, peaks[idx] * amp)
                            p.drawLine(px_i, int(mid - a), px_i, int(mid + a))
                p.setPen(QColor("white")); p.setFont(QFont("", 9, QFont.Bold))
                p.drawText(int(max(x0, self.HEADER)) + 5, y + 16,
                           Path(win.clip_path).name[:48])
            # markers
            for tval in (win.marker_start, win.marker_end):
                x = self.x_of(tval)
                if x >= self.HEADER:
                    p.fillRect(int(x) - 4, self.RULER, 8,
                               self.LANE * 2, QColor("#FF7900"))
                    p.setPen(QColor("white"))
                    p.drawLine(int(x), self.RULER, int(x), self.RULER + self.LANE * 2)
            x = self.x_of(win.project.playhead)
            if x >= self.HEADER:
                p.setPen(QPen(QColor("#FF3355"), 2))
                p.drawLine(int(x), 0, int(x), self.height())
        else:
            p.setPen(QColor("#E6E0FF")); p.setFont(QFont("", 12))
            p.drawText(self.rect(), Qt.AlignCenter,
                       "Drag a source here to start clipping")
        p.end()
    def mousePressEvent(self, e):
        self.setFocus(); pos = e.position()
        if e.button() == Qt.MiddleButton:
            self._drag = ("pan", pos.x(), self.scroll); return
        if e.button() != Qt.LeftButton or not self.win.clip_path:
            return
        for name, tval in (("start", self.win.marker_start),
                           ("end", self.win.marker_end)):
            if abs(pos.x() - self.x_of(tval)) <= 8 and pos.y() >= self.RULER:
                self.win.push_marker_undo()
                self._drag = (name,); return
        self.win.set_playhead(self.t_of(pos.x()))
        self._drag = ("play",)
    def mouseMoveEvent(self, e):
        if not self._drag:
            return
        pos = e.position(); win = self.win
        if self._drag[0] == "pan":
            self.scroll = max(0.0, self._drag[2] - (pos.x() - self._drag[1]) / self.px)
            self.update(); return
        t = min(max(self.t_of(pos.x()), 0.0), win.clip_duration)
        if self._drag[0] == "start":
            win.set_markers(min(t, win.marker_end - 0.05), win.marker_end)
        elif self._drag[0] == "end":
            win.set_markers(win.marker_start, max(t, win.marker_start + 0.05))
        else:
            win.set_playhead(t)
    def mouseReleaseEvent(self, e):
        self._drag = None
    def wheelEvent(self, e):
        delta = e.angleDelta().y() or e.angleDelta().x()
        if e.modifiers() & Qt.ControlModifier:
            self.px = max(6.0, min(120.0, self.px * (1.15 if delta > 0 else 1 / 1.15)))
        else:
            self.scroll = max(0.0, self.scroll - (delta / 120.0) * 2.0)
        self.update(); e.accept()
    def dragEnterEvent(self, e): accept_drop(e)
    def dragMoveEvent(self, e): accept_drop(e)
    def dropEvent(self, e):
        paths = paths_from_mime(e.mimeData())
        if paths:
            self.win.import_paths(paths)
            self.win.start_clipping(paths[0])
            e.acceptProposedAction()
        else:
            e.ignore()
    def keyPressEvent(self, e):
        if not self.win.handle_key(e):
            super().keyPressEvent(e)

class PlayerDialog(QDialog):
    """Double-click/tap a source: player window previewing it."""
    def __init__(self, win, path):
        super().__init__(win)
        self.setWindowTitle(Path(path).name)
        self.resize(720, 520)
        lay = QVBoxLayout(self)
        self.player = SourcePreview(win)
        lay.addWidget(self.player, 1)
        close = QPushButton("Close"); close.clicked.connect(self.accept)
        lay.addWidget(close)
        self.player.show_source(path)
    def done(self, r):
        self.player.mpv.pause(); self.player.mpv.close_player()
        super().done(r)

class Main(QMainWindow):
    sig_thumb = Signal(str, str)
    sig_status = Signal(str)
    sig_frame = Signal(str, str, float)
    sig_wave = Signal(str, object)
    sig_added = Signal(str, object, object, object)

    def __init__(self):
        super().__init__()
        self.setWindowTitle(APP_NAME + " Horizontal")
        self.real_project = Project(APP_NAME, DEF_W, DEF_H)
        self.clip_project = Project(APP_NAME, DEF_W, DEF_H)
        self.project = self.clip_project  # Scene 1 default
        self.scene = 1; self.playing = False
        self.clip_path = None; self.clip_info = {}; self.clip_duration = 0.0
        self.marker_start = 0.0; self.marker_end = 0.0
        self.marker_dirty = False
        self.selections = []
        self._marker_undo = []; self._marker_redo = []
        self.setStyleSheet(CSS); self.setAcceptDrops(True)
        icon = ROOT / "assets" / "app-icon.png"
        if icon.is_file():
            self.setWindowIcon(QIcon(str(icon)))
        self.sig_thumb.connect(self._thumb_ready)
        self.sig_status.connect(lambda m: self.status.setText(m))
        self.sig_frame.connect(self._frame_ready)
        self.sig_wave.connect(self._wave_ready)
        self.sig_added.connect(self._added)
        self._thumb_callbacks = {}; self._thumb_pix = {}
        self._wave_cache = {}; self._wave_pending = set()
        self._probe_cache = {}; self._frame_key = None
        self._mpv_clip_id = None; self._play_clock = None
        self._undo_stack = []; self._redo_stack = []; self._last_state = None

        central = QWidget(); self.setCentralWidget(central)
        root = QVBoxLayout(central)
        top = QHBoxLayout()
        title = QLabel("🐾 " + APP_NAME); title.setObjectName("head")
        top.addWidget(title)
        self.scene_label = QLabel("Scene 1 — Clipping")
        top.addWidget(self.scene_label); top.addStretch()
        top.addWidget(QLabel("Canvas"))
        self.canvas_combo = QComboBox(); self.canvas_combo.setFocusPolicy(Qt.NoFocus)
        self.canvas_combo.addItems(["Horizontal 1920×1080",
                                    "Vertical 1080×1920",
                                    "Square 1080×1080"])
        self.canvas_combo.setCurrentIndex(1)  # Shorts default vertical
        self.canvas_combo.currentIndexChanged.connect(self._canvas_changed)
        top.addWidget(self.canvas_combo)
        for label, fn in (("Open", self.open_project),
                          ("Save Working File", self.save_project),
                          ("Export", self.export)):
            b = QPushButton(label)
            if label == "Export":
                b.setObjectName("primary")
            b.clicked.connect(fn); top.addWidget(b)
        root.addLayout(top)

        upper = QSplitter(Qt.Horizontal)
        # Sources left (Editor thumbnail layout)
        self.tabs = QTabWidget(); self.lists = {}; self.lib_lists = {}
        for key, label in (("video", "Videos"), ("image", "Images"),
                           ("audio", "Music")):
            lst = self._source_list(); self.lists[key] = lst
            self.tabs.addTab(lst, label)
        tmpl = QLabel("Templates — discuss later"); tmpl.setAlignment(Qt.AlignCenter)
        self.tabs.addTab(tmpl, "Templates")
        lib = QTabWidget()
        for label in ("PNGtuber", "Image", "Music"):
            lst = self._source_list(); self.lib_lists[label] = lst
            lib.addTab(lst, label)
        self.tabs.addTab(lib, "Library")
        src_panel = QWidget(); src_box = QVBoxLayout(src_panel)
        src_box.addWidget(QLabel("Sources / Footage"))
        src_box.addWidget(self.tabs, 1)
        imp = QPushButton("Import"); imp.clicked.connect(self.import_dialog)
        src_box.addWidget(imp)
        thumb_row = QHBoxLayout(); thumb_row.addWidget(QLabel("Thumbnail size"))
        self.thumb_slider = QSlider(Qt.Horizontal)
        self.thumb_slider.setRange(56, 200); self.thumb_slider.setValue(110)
        self.thumb_slider.valueChanged.connect(self.set_thumb_size)
        thumb_row.addWidget(self.thumb_slider, 1)
        src_box.addLayout(thumb_row)
        upper.addWidget(src_panel)
        # Preview right
        prev_panel = QWidget(); prev_box = QVBoxLayout(prev_panel)
        prev_box.addWidget(QLabel("Preview"))
        self.preview = PreviewPanel(self)
        prev_box.addWidget(self.preview, 1)
        self.seek = QSlider(Qt.Horizontal); self.seek.setRange(0, 1000)
        self.seek.sliderMoved.connect(
            lambda v: self.set_playhead(v / 1000 * max(self.project.duration, 1)))
        prev_box.addWidget(self.seek)
        ctr = QHBoxLayout(); ctr.addStretch()
        self.transport = {}
        for label, fn in (("▶\nPlay", self.toggle_play),
                          ("⟲\nRestart", lambda: self.set_playhead(
                              self.marker_start if self.scene == 1 else 0)),
                          ("◎←\nSnap Start", lambda: self.snap(True)),
                          ("◎→\nSnap End", lambda: self.snap(False)),
                          ("−\nZoom", lambda: self.zoom_timeline(1 / 1.25)),
                          ("+\nZoom", lambda: self.zoom_timeline(1.25))):
            b = QPushButton(label); b.setFixedSize(64, 52)
            b.setStyleSheet("QPushButton{background:#FF7900;color:white;"
                            "border-radius:26px;font-weight:bold;font-size:11px}")
            b.clicked.connect(fn); ctr.addWidget(b)
            self.transport[label.split("\n")[1]] = b
        self.play_btn = self.transport["Play"]
        ctr.addStretch()
        self.time_label = QLabel("00:00.00"); ctr.addWidget(self.time_label)
        self.preview_zoom = QComboBox(); self.preview_zoom.setFocusPolicy(Qt.NoFocus)
        self.preview_zoom.addItems(["Fit", "25%", "50%", "75%", "100%",
                                    "150%", "200%"])
        self.preview_zoom.currentTextChanged.connect(
            lambda t: self.preview.set_zoom(
                None if t == "Fit" else int(t.rstrip("%")) / 100.0))
        ctr.addWidget(QLabel("Zoom")); ctr.addWidget(self.preview_zoom)
        self.backing_combo = QComboBox(); self.backing_combo.setFocusPolicy(Qt.NoFocus)
        self.backing_combo.addItems(["Black", "Grey", "White", "Grid"])
        self.backing_combo.currentTextChanged.connect(self._backing_changed)
        ctr.addWidget(QLabel("Backing")); ctr.addWidget(self.backing_combo)
        ctr.addWidget(QLabel("🔊"))
        self.volume = QSlider(Qt.Horizontal); self.volume.setRange(0, 100)
        self.volume.setValue(80); self.volume.setFixedWidth(80)
        self.volume.valueChanged.connect(lambda _v: self._apply_volume())
        ctr.addWidget(self.volume)
        prev_box.addLayout(ctr)
        upper.addWidget(prev_panel)
        upper.setSizes([520, 760]); upper.setChildrenCollapsible(False)

        # info row: selection timestamps left, playhead + undo/redo right
        info = QHBoxLayout()
        self.sel_label = QLabel(""); info.addWidget(self.sel_label)
        info.addStretch()
        self.playhead_label = QLabel("00:00.00"); info.addWidget(self.playhead_label)
        self.undo_btn = QPushButton("↩ Undo"); self.undo_btn.clicked.connect(self.marker_undo)
        self.redo_btn = QPushButton("↪ Redo"); self.redo_btn.clicked.connect(self.marker_redo)
        info.addWidget(self.undo_btn); info.addWidget(self.redo_btn)

        # bottom: tools (Scene 2) + timeline stack + right buttons
        self.clip_timeline = ClipTimeline(self)
        self.timeline = Timeline(self)
        self.timeline_stack = QStackedWidget()
        self.timeline_stack.addWidget(self.clip_timeline)
        self.timeline_stack.addWidget(self.timeline)
        tool_bar = QWidget(); tool_bar.setFixedWidth(48)
        tb = QVBoxLayout(tool_bar); tb.setContentsMargins(4, 4, 4, 4); tb.setSpacing(4)
        self.tool_select = ToolButton("↖", "Select / Drag Tool")
        self.tool_cut = ToolButton("✂", "Razor / Cut Tool (C)")
        self.tool_ripple = ToolButton("⇥", "Ripple Edit Tool (B)")
        self.tool_select.setChecked(True)
        self.tool_select.clicked.connect(lambda: self.set_tool("select"))
        self.tool_cut.clicked.connect(lambda: self.set_tool("cut"))
        self.tool_ripple.clicked.connect(lambda: self.set_tool("ripple"))
        reset = ToolButton("⟲", "Reset Track Size"); reset.setCheckable(False)
        reset.clicked.connect(self.reset_tracks)
        tb.addWidget(self.tool_select); tb.addWidget(self.tool_cut)
        tb.addWidget(self.tool_ripple)
        tb.addWidget(reset); tb.addStretch()
        self.tool_bar = tool_bar
        # right buttons
        right = QWidget(); right.setFixedWidth(235)
        rb = QVBoxLayout(right); rb.setContentsMargins(6, 0, 0, 0)
        self.scene1_buttons = QWidget(); s1 = QVBoxLayout(self.scene1_buttons)
        s1.setContentsMargins(0, 0, 0, 0)
        self.add_sel_btn = QPushButton("Add Selection")
        self.add_sel_btn.clicked.connect(self.add_selection)
        self.next_btn = QPushButton("Next"); self.next_btn.setObjectName("primary")
        self.next_btn.clicked.connect(self.next_scene)
        self.sel_count = QLabel("Selections: 0"); self.sel_count.setWordWrap(True)
        s1.addWidget(self.add_sel_btn); s1.addWidget(self.next_btn)
        s1.addWidget(self.sel_count); s1.addStretch()
        self.scene2_buttons = QWidget(); s2 = QVBoxLayout(self.scene2_buttons)
        s2.setContentsMargins(0, 0, 0, 0)
        self.add_clips_btn = QPushButton("Add new clips")
        self.add_clips_btn.clicked.connect(self.back_to_scene1)
        self.pngtuber_btn = QPushButton("PNGtuber")
        self.pngtuber_btn.setEnabled(False)  # not working for now
        self.pngtuber_btn.setToolTip("PNGtuber — coming later")
        s2.addWidget(self.add_clips_btn); s2.addWidget(self.pngtuber_btn)
        self.properties = PropertiesPanel(self)
        s2.addWidget(self.properties, 1)
        rb.addWidget(self.scene1_buttons); rb.addWidget(self.scene2_buttons)
        self.scene2_buttons.hide(); self.tool_bar.hide()

        zoom_row = QHBoxLayout(); zoom_row.addStretch()
        zoom_row.addWidget(QLabel("Zoom"))
        self.zoom_slider = QSlider(Qt.Horizontal)
        self.zoom_slider.setRange(6, 120); self.zoom_slider.setValue(28)
        self.zoom_slider.setFixedWidth(140)
        self.zoom_slider.valueChanged.connect(self._zoom_slider)
        zoom_row.addWidget(self.zoom_slider)
        timeline_panel = QWidget(); tp = QVBoxLayout(timeline_panel)
        tp.setContentsMargins(0, 0, 0, 0)
        tp.addLayout(info); tp.addLayout(zoom_row)
        tl_row = QHBoxLayout(); tl_row.setSpacing(0)
        tl_row.addWidget(tool_bar); tl_row.addWidget(self.timeline_stack, 1)
        self.tl_vscroll = QScrollBar(Qt.Vertical); self.tl_vscroll.setRange(0, 200)
        self.tl_vscroll.valueChanged.connect(
            lambda v: (setattr(self.timeline, "y_scroll", v), self.timeline.update()))
        tl_row.addWidget(self.tl_vscroll); tl_row.addWidget(right)
        tp.addLayout(tl_row, 1)
        self.tl_scroll = QScrollBar(Qt.Horizontal)
        self.tl_scroll.setRange(0, 600); self.tl_scroll.setPageStep(30)
        self.tl_scroll.valueChanged.connect(self._tl_scroll_changed)
        tp.addWidget(self.tl_scroll)

        main_split = QSplitter(Qt.Vertical)
        main_split.addWidget(upper); main_split.addWidget(timeline_panel)
        main_split.setSizes([560, 340]); main_split.setChildrenCollapsible(False)
        root.addWidget(main_split, 1)
        self.status = QLabel("Scene 1: drag files into Sources, drag a source "
                             "onto the timeline to clip it. Double-click a "
                             "source to preview it in a player window.")
        root.addWidget(self.status)
        self.timer = QTimer(self); self.timer.setInterval(33)
        self.timer.timeout.connect(self.tick)
        for seq, fn in (("Ctrl+S", self.save_project), ("Ctrl+E", self.export)):
            QShortcut(QKeySequence(seq), self, fn)
        self.resize(1500, 900)
        self.scan_library(); self.refresh(); self._update_scene_ui()

    @staticmethod
    def _safe_emit(signal, *args):
        try:
            signal.emit(*args)
        except Exception:
            pass  # window closed while a worker was finishing
    def _source_list(self):
        lst = SourceList(self)
        # Shorts difference: double-click/tap opens a player window,
        # it does not add to the timeline.
        try:
            lst.itemDoubleClicked.disconnect()
        except Exception:
            pass
        lst.itemDoubleClicked.connect(
            lambda it: self.open_player(it.data(Qt.UserRole)))
        return lst
    def open_player(self, path):
        if path:
            PlayerDialog(self, path).exec()
    # --- caches (Editor adapters) ------------------------------------
    def probe_cache(self, path):
        if str(path) not in self._probe_cache:
            self._probe_cache[str(path)] = probe(path)
        return self._probe_cache[str(path)]
    def source_duration(self, path):
        return self.probe_cache(path).get("duration", 0.0)
    def set_thumb_size(self, px):
        for lst in list(self.lists.values()) + list(self.lib_lists.values()):
            lst.apply_thumb_size(px)
    def request_thumb(self, path, callback=None):
        kind = classify(path)
        if kind == "image":
            if callback: callback(path)
            return path
        if kind != "video":
            if callback: callback("")
            return ""
        THUMB_DIR.mkdir(parents=True, exist_ok=True)
        key = hashlib.sha1(str(path).encode()).hexdigest()[:20]
        out = THUMB_DIR / f"{key}.jpg"
        if out.is_file() and out.stat().st_size > 0:
            if callback: callback(str(out))
            return str(out)
        if callback:
            self._thumb_callbacks.setdefault(str(path), []).append(callback)
        def work():
            for ss in ("0", "1"):
                r = run_hidden(
                    [find_tool("ffmpeg"), "-v", "error", "-ss", ss, "-i", str(path),
                     "-frames:v", "1", "-vf", "scale=320:-2", "-y", str(out)],
                    capture_output=True, timeout=30)
                if r.returncode == 0 and out.is_file():
                    break
            self._safe_emit(self.sig_thumb, str(path), str(out) if out.is_file() else "")
        threading.Thread(target=work, daemon=True).start()
        return ""
    def _thumb_ready(self, path, thumb):
        for cb in self._thumb_callbacks.pop(path, []):
            cb(thumb)
        if thumb:
            self._thumb_pix[path] = QPixmap(thumb)
            for lst in list(self.lists.values()) + list(self.lib_lists.values()):
                for i in range(lst.count()):
                    it = lst.item(i)
                    if it.data(Qt.UserRole) == path:
                        it.setIcon(QIcon(thumb))
            self.timeline.update(); self.clip_timeline.update()
    def clip_thumb_pixmap(self, clip):
        if clip.path in self._thumb_pix:
            return self._thumb_pix[clip.path]
        if clip.kind == "image":
            pix = QPixmap(clip.path); self._thumb_pix[clip.path] = pix
            return pix
        thumb = self.request_thumb(clip.path)
        if thumb:
            self._thumb_pix[clip.path] = QPixmap(thumb)
            return self._thumb_pix[clip.path]
        return None
    def waveform_for(self, clip):
        return self.waveform_for_path(clip.path)
    def waveform_for_path(self, path):
        if path in self._wave_cache:
            return self._wave_cache[path]
        if path not in self._wave_pending:
            self._wave_pending.add(path)
            def work():
                self._safe_emit(self.sig_wave, path, waveform_peaks(path))
            threading.Thread(target=work, daemon=True).start()
        return []
    def _wave_ready(self, path, peaks):
        self._wave_cache[path] = peaks; self._wave_pending.discard(path)
        self.timeline.update(); self.clip_timeline.update()
    def _make_item(self, path):
        it = QListWidgetItem(self.real_project.source_display(path))
        it.setData(Qt.UserRole, str(path)); it.setTextAlignment(Qt.AlignHCenter)
        kind = classify(path)
        if kind == "image":
            it.setIcon(QIcon(str(path)))
        elif kind == "video":
            thumb = self.request_thumb(path)
            it.setIcon(QIcon(thumb) if thumb else QIcon(placeholder_pixmap("video")))
        else:
            it.setIcon(QIcon(placeholder_pixmap("audio")))
        return it
    # --- sources ------------------------------------------------------
    def scan_library(self):
        base = ROOT / "library"
        for label, lst in self.lib_lists.items():
            d = base / label; d.mkdir(parents=True, exist_ok=True)
            for p in sorted(d.iterdir()):
                if p.is_file() and classify(p):
                    lst.addItem(self._make_item(str(p)))
    def import_dialog(self):
        files, _ = QFileDialog.getOpenFileNames(
            self, "Import", "",
            "Media (*.mp4 *.mkv *.mov *.webm *.png *.jpg *.jpeg *.webp "
            "*.mp3 *.wav *.m4a *.aac *.ogg *.flac)")
        self.import_paths(files)
    def import_paths(self, paths):
        added = []
        for p in paths:
            k = self.real_project.add_source(p)
            self.clip_project.add_source(p)
            if k:
                added.append((Path(p).name, k))
        if added:
            name, k = added[-1]
            self.status.setText(f"Imported {name} → "
                                f"{ {'video':'Videos','image':'Images','audio':'Music'}[k] } tab")
            self.tabs.setCurrentIndex({"video": 0, "image": 1, "audio": 2}[k])
        self.refresh()
    def preview_source(self, path):
        if path:
            self.properties.show_source(path)
            self.status.setText(f"{Path(path).name} — drag onto timeline to "
                                "clip, double-click to preview")
    def show_clip_properties(self, clip):
        self.properties.show_clip(clip)
    def ratio_locked(self):
        return self.properties.ratio_lock.isChecked()
    def sync_property_fields(self):
        self.properties.sync_fields()
    def dragEnterEvent(self, e): accept_drop(e)
    def dragMoveEvent(self, e): accept_drop(e)
    def dropEvent(self, e):
        paths = paths_from_mime(e.mimeData())
        if paths:
            self.import_paths(paths); e.acceptProposedAction()
    # --- Scene 1 clipping ---------------------------------------------
    def start_clipping(self, path):
        if not path or not classify(path):
            return False
        self.import_paths([path])
        info = self.probe_cache(path); self.clip_info = info
        kind = classify(path)
        self.clip_path = str(path)
        self.clip_duration = 5.0 if kind == "image" else float(info["duration"])
        # pseudo-project so Preview shows this clip (1V + 1A)
        self.clip_project = Project(APP_NAME, self.real_project.width, self.real_project.height)
        self.clip_project.background = self.real_project.background
        self.clip_project.sources = self.real_project.sources
        from editor_core import Track
        self.clip_project.tracks = [Track("V1", "V"), Track("A1", "A")]
        group = "clip"
        if kind in ("video", "image"):
            self.clip_project.clips.append(
                Clip(str(path), kind, "V1", 0.0, self.clip_duration, 0.0, group))
        if kind == "audio" or info.get("has_audio"):
            self.clip_project.clips.append(
                Clip(str(path), "audio", "A1", 0.0, self.clip_duration, 0.0, group))
        self.marker_start, self.marker_end = 0.0, self.clip_duration
        self.marker_dirty = False
        self._marker_undo.clear(); self._marker_redo.clear()
        self._mpv_clip_id = None; self._frame_key = None
        self.scene = 1; self.project = self.clip_project
        self.clip_timeline.scroll = 0.0
        self.set_playhead(0.0)
        self._update_scene_ui(); self.refresh()
        self.status.setText(f"Clipping {Path(path).name}: set start/end "
                            "markers, Add Selection or Next")
        return True
    def set_markers(self, start, end):
        self.marker_start = max(0.0, start)
        self.marker_end = min(self.clip_duration, end)
        self.marker_dirty = True
        self._update_labels(); self.clip_timeline.update()
    def push_marker_undo(self):
        self._marker_undo.append((self.marker_start, self.marker_end))
        self._marker_undo = self._marker_undo[-15:]; self._marker_redo.clear()
    def marker_undo(self):
        if self._marker_undo:
            self._marker_redo.append((self.marker_start, self.marker_end))
            s, e = self._marker_undo.pop(); self.set_markers(s, e)
    def marker_redo(self):
        if self._marker_redo:
            self._marker_undo.append((self.marker_start, self.marker_end))
            s, e = self._marker_redo.pop(); self.set_markers(s, e)
    def current_selection(self):
        if self.clip_path and self.marker_end > self.marker_start:
            return Selection(self.clip_path, self.marker_start, self.marker_end)
        return None
    def pending_selections(self):
        out = list(self.selections)
        cur = self.current_selection()
        if cur and (self.marker_dirty or not out):
            out.append(cur)
        return out
    def add_selection(self):
        cur = self.current_selection()
        if not cur:
            self.status.setText("Drag a source onto the timeline first"); return
        self.selections.append(cur)
        # reset start/end markers
        self.marker_start, self.marker_end = 0.0, self.clip_duration
        self.marker_dirty = False
        self._marker_undo.clear(); self._marker_redo.clear()
        self.set_playhead(0.0); self._update_labels()
        self.clip_timeline.update()
        self.status.setText(f"Selection saved ({fmt(cur.start)} – "
                            f"{fmt(cur.end)}). Markers reset.")
    def next_scene(self):
        pending = self.pending_selections()
        if not pending:
            self.status.setText("Nothing selected yet — drag a source onto "
                                "the timeline"); return
        infos = [self.probe_cache(s.path) for s in pending]
        made = append_selections(self.real_project, pending, infos)
        self.selections = []; self.marker_dirty = False
        self.scene = 2; self.project = self.real_project
        self._mpv_clip_id = None; self._frame_key = None
        if made:
            self.timeline.select(made[0])
            self.set_playhead(made[0].start)
        self._last_state = None; self._update_scene_ui(); self.refresh()
        self.status.setText("Scene 2 — Real timeline. Add new clips goes "
                            "back to Scene 1.")
    def back_to_scene1(self):
        self.exit_transform(commit=True)
        if self.playing:
            self.toggle_play()
        self.scene = 1; self.project = self.clip_project
        self._mpv_clip_id = None; self._frame_key = None
        self._last_state = None; self._update_scene_ui(); self.refresh()
        self.status.setText("Scene 1 — create more clips; they will be "
                            "added to the end of channel 1")
    def _update_scene_ui(self):
        self.scene_label.setText("Scene 1 — Clipping" if self.scene == 1
                                 else "Scene 2 — Real Timeline")
        self.timeline_stack.setCurrentIndex(0 if self.scene == 1 else 1)
        self.scene1_buttons.setVisible(self.scene == 1)
        self.scene2_buttons.setVisible(self.scene == 2)
        self.tool_bar.setVisible(self.scene == 2)
        self.undo_btn.setVisible(self.scene == 1)
        self.redo_btn.setVisible(self.scene == 1)
        self._update_labels()
    def _update_labels(self):
        if self.scene == 1 and self.clip_path:
            self.sel_label.setText(f"{fmt(self.marker_start)} – {fmt(self.marker_end)}")
        elif self.scene == 1:
            self.sel_label.setText("")
        else:
            self.sel_label.setText(f"{len(self.real_project.clips)} clips · "
                                   f"{fmt(self.real_project.duration)}")
        self.sel_count.setText(f"Selections: {len(self.selections)}")
        self.playhead_label.setText(fmt(self.project.playhead))
    def snap(self, start):
        if self.scene == 1:
            self.set_playhead(self.marker_start if start else self.marker_end)
        else:
            c = self.timeline.selected
            self.set_playhead(c.start if (c and start) else
                              c.end if c else 0.0)
    def zoom_timeline(self, factor):
        tl = self.clip_timeline if self.scene == 1 else self.timeline
        tl.px = max(6.0, min(120.0, tl.px * factor))
        self.zoom_slider.setValue(int(tl.px)); tl.update()
    def _zoom_slider(self, v):
        self.clip_timeline.px = float(v); self.timeline.px = float(v)
        self.clip_timeline.update(); self.timeline.update()
    # --- Scene 2 editor adapters ---------------------------------------
    def add_to_timeline(self, path, start=None, track_id=None):
        if self.scene != 2 or not path:
            if path and self.scene == 1:
                self.start_clipping(path)
            return
        self.real_project.add_source(path)
        def work():
            info = probe(path); self._probe_cache[str(path)] = info
            self._safe_emit(self.sig_added, str(path), start, track_id, info)
        threading.Thread(target=work, daemon=True).start()
    def _added(self, path, start, track_id, info):
        made = self.real_project.add_clip(path, start, track_id, info)
        if made:
            self.timeline.select(made[0])
        self.refresh()
    def enter_transform(self, clip=None):
        if self.scene != 2:
            return False
        if clip is None:
            clip = self.timeline.selected
            if not clip or clip.kind == "audio":
                clip = self.project.top_visual_at(self.project.playhead)
        if not clip or clip.kind == "audio":
            self.status.setText("Select a video/image layer to transform")
            return False
        tr = self.project.track(clip.track)
        if tr and (tr.locked or not tr.visible):
            self.status.setText(f"{tr.id} is {'locked' if tr.locked else 'hidden'}")
            return False
        if self.playing:
            self.toggle_play()
        if not (clip.start <= self.project.playhead < clip.end):
            self.set_playhead(clip.start + 0.01)
        self.timeline.select(clip)
        ov = self.preview.overlay
        ov.clip = clip
        ov.snapshot = (clip.opacity, clip.scale_x, clip.scale_y, clip.rotation,
                       clip.pos_x, clip.pos_y, clip.flip_h, clip.flip_v,
                       clip.anchor_x, clip.anchor_y)
        self.preview.show_mpv = False
        self.update_preview(); ov.update(); ov.setFocus()
        self.status.setText("Transform: drag handles · Shift free · Alt "
                            "centre · Enter/Space exit")
        return True
    def exit_transform(self, commit=True):
        ov = self.preview.overlay
        if not ov.clip:
            return False
        if not commit and ov.snapshot:
            (ov.clip.opacity, ov.clip.scale_x, ov.clip.scale_y, ov.clip.rotation,
             ov.clip.pos_x, ov.clip.pos_y, ov.clip.flip_h, ov.clip.flip_v,
             ov.clip.anchor_x, ov.clip.anchor_y) = ov.snapshot
        ov.clip = None; ov.snapshot = None; ov.drag = None
        self.sync_property_fields(); self.update_preview(); ov.update()
        self.check_undo_point()
        return True
    def sync_timeline_scroll(self):
        self.tl_scroll.blockSignals(True)
        self.tl_scroll.setValue(int(self.timeline.scroll))
        self.tl_vscroll.blockSignals(True)
        self.tl_vscroll.setValue(int(self.timeline.y_scroll))
        self.tl_vscroll.blockSignals(False); self.tl_scroll.blockSignals(False)
    def _tl_scroll_changed(self, v):
        self.timeline.scroll = float(v); self.clip_timeline.scroll = float(v)
        self.timeline.update(); self.clip_timeline.update()
    def set_tool(self, t):
        self.timeline.tool = t
        self.tool_select.setChecked(t == "select")
        self.tool_cut.setChecked(t == "cut")
        if hasattr(self, "tool_ripple"):
            self.tool_ripple.setChecked(t == "ripple")
    def _canvas_changed(self, idx):
        w, h = [(1920, 1080), (1080, 1920), (1080, 1080)][idx]
        for proj in (self.real_project, self.clip_project):
            proj.set_canvas(w, h)
        self.preview.pan = QPointF(0, 0)
        self.preview.update_composite(); self.preview.overlay.update()
        self.status.setText(f"Canvas {w}×{h} — review clip framing")
    def _backing_changed(self, text):
        self.preview.backing = text
        bg = {"Black": "#000000", "Grey": "#808080", "White": "#FFFFFF",
              "Grid": "#000000"}[text]
        self.real_project.background = bg; self.clip_project.background = bg
        self.preview.update()
    def reset_tracks(self):
        for tr in self.real_project.tracks:
            tr.height = 52
        self.timeline.update()

    # --- undo/redo: last 15 actions -----------------------------------
    def _undo_state(self):
        d = self.project.to_dict(); d["playhead"] = 0.0; return d
    def check_undo_point(self):
        if getattr(self, "_undo_restoring", False):
            return
        if hasattr(self, "scene") and self.scene != 2:
            return
        cur = self._undo_state()
        if getattr(self, "_last_state", None) is None:
            self._last_state = cur; return
        if cur != self._last_state:
            self._undo_stack.append(self._last_state)
            self._undo_stack = self._undo_stack[-15:]
            self._redo_stack.clear(); self._last_state = cur
    def schedule_undo_point(self):
        if not hasattr(self, "_undo_timer"):
            self._undo_timer = QTimer(self); self._undo_timer.setSingleShot(True)
            self._undo_timer.setInterval(800)
            self._undo_timer.timeout.connect(self.check_undo_point)
        self._undo_timer.start()
    def _restore_state(self, state):
        from editor_core import Project as _P
        playhead = self.project.playhead
        restored = _P.from_dict(state); restored.playhead = playhead
        if hasattr(self, "real_project"):
            self.real_project = restored; self.project = restored
        else:
            self.project = restored
        self.timeline.selected = None; self._mpv_clip_id = None
        self._poster_keys = {}
        sizes = [(1920, 1080), (1080, 1920), (1080, 1080)]
        if (restored.width, restored.height) in sizes and hasattr(self, "canvas_combo"):
            self.canvas_combo.blockSignals(True)
            self.canvas_combo.setCurrentIndex(sizes.index((restored.width, restored.height)))
            self.canvas_combo.blockSignals(False)
        self._undo_restoring = True
        try:
            self.refresh()
        finally:
            self._undo_restoring = False
        self._last_state = self._undo_state()
    def undo_action(self):
        if not self._undo_stack:
            self.status.setText("Nothing to undo"); return False
        self._redo_stack.append(self._undo_state())
        self._redo_stack = self._redo_stack[-15:]
        self._restore_state(self._undo_stack.pop())
        self.status.setText("Undo"); return True
    def redo_action(self):
        if not self._redo_stack:
            self.status.setText("Nothing to redo"); return False
        self._undo_stack.append(self._undo_state())
        self._undo_stack = self._undo_stack[-15:]
        self._restore_state(self._redo_stack.pop())
        self.status.setText("Redo"); return True
    def handle_key(self, e):
        focus = QApplication.focusWidget()
        if isinstance(focus, QLineEdit):
            return False
        if isinstance(focus, (QSpinBox, QDoubleSpinBox, QComboBox)) and \
                not (e.modifiers() & Qt.ControlModifier):
            return False
        if self.preview.overlay.clip:
            if e.key() in (Qt.Key_Return, Qt.Key_Enter, Qt.Key_Space):
                self.exit_transform(commit=True); return True
            if e.key() == Qt.Key_Escape:
                self.exit_transform(commit=False); return True
        if e.matches(QKeySequence.Undo):
            return self.undo_action() if not hasattr(self, "scene") or self.scene == 2 else False
        if e.matches(QKeySequence.Redo) or (e.key() == Qt.Key_Y and e.modifiers() & Qt.ControlModifier):
            return self.redo_action() if not hasattr(self, "scene") or self.scene == 2 else False
        step = 1.0 if e.modifiers() & Qt.ShiftModifier else 1.0 / 30
        if e.key() == Qt.Key_Left:
            self.set_playhead(self.project.playhead - step); return True
        if e.key() == Qt.Key_Right:
            self.set_playhead(self.project.playhead + step); return True
        if e.key() == Qt.Key_Space:
            self.toggle_play(); return True
        if self.scene == 1:
            if e.key() == Qt.Key_BracketLeft:
                self.push_marker_undo()
                self.set_markers(self.project.playhead, self.marker_end); return True
            if e.key() == Qt.Key_BracketRight:
                self.push_marker_undo()
                self.set_markers(self.marker_start, self.project.playhead); return True
            if e.matches(QKeySequence.Undo):
                self.marker_undo(); return True
            if e.matches(QKeySequence.Redo):
                self.marker_redo(); return True
            return False
        if e.key() == Qt.Key_T and e.modifiers() & Qt.ControlModifier:
            self.enter_transform(); return True
        if e.matches(QKeySequence.Copy) and self.timeline.selected:
            self.timeline.clipboard = self.timeline.selected; return True
        if e.matches(QKeySequence.Paste) and self.timeline.clipboard:
            made = self.project.duplicate_group(self.timeline.clipboard,
                                                self.project.playhead)
            if made:
                self.timeline.select(made[0])
            self.refresh(); return True
        if e.key() == Qt.Key_K and e.modifiers() & Qt.ControlModifier:
            t = self.project.playhead
            made = (self.project.split_at(t)
                    if e.modifiers() & Qt.ShiftModifier
                    or not self.timeline.selected
                    else self.project.split_at(
                        t, group=self.timeline.selected.group))
            if made:
                self.timeline.select(made[0])
            self.refresh(); return True
        if not (e.modifiers() & (Qt.ControlModifier | Qt.AltModifier)):
            if e.key() == Qt.Key_V:
                self.set_tool("select"); return True
            if e.key() == Qt.Key_C:
                self.set_tool("cut"); return True
            if e.key() == Qt.Key_B:
                self.set_tool("ripple"); return True
            if e.key() in (Qt.Key_Q, Qt.Key_W) and self.timeline.selected:
                self.project.ripple_trim_to_playhead(
                    self.timeline.selected,
                    "start" if e.key() == Qt.Key_Q else "end",
                    self.project.playhead)
                self.refresh(); return True
        if e.key() in (Qt.Key_Delete, Qt.Key_Backspace) and self.timeline.selected:
            ripple = bool(e.modifiers() & (Qt.ShiftModifier | Qt.AltModifier))
            ok = (self.project.ripple_delete_group(self.timeline.selected)
                  if ripple else self.project.delete_group(self.timeline.selected))
            if ok:
                self.timeline.select(None)
            else:
                self.status.setText("Locked channel — cannot delete")
            self.refresh(); return True
        return False
    def keyPressEvent(self, e):
        if not self.handle_key(e):
            super().keyPressEvent(e)
    # --- playback/preview ----------------------------------------------
    def set_playhead(self, t):
        limit = self.clip_duration if self.scene == 1 else max(self.project.duration, 0.0)
        self.project.playhead = max(0.0, min(t, limit) if limit else max(0.0, t))
        self.timeline.update(); self.clip_timeline.update()
        self.update_preview(); self._update_labels()
        t = self.project.playhead
        self.time_label.setText(fmt(t))
        if self.project.duration:
            self.seek.blockSignals(True)
            self.seek.setValue(int(t / self.project.duration * 1000))
            self.seek.blockSignals(False)
    def _apply_volume(self):
        vol = self.volume.value()
        c = self.project.top_visual_at(self.project.playhead)
        if c:
            aud = [a for a in self.project.clips if a.group == c.group
                   and a.kind == "audio"]
            if aud:
                tr = self.project.track(aud[0].track)
                vol = 0 if (tr and tr.muted) else int(max(0, min(100,
                    vol * (10 ** (aud[0].gain_db / 20.0)))))
        self.preview.mpv.set_volume(vol)
    def toggle_play(self):
        if self.preview.overlay.clip:
            self.exit_transform(commit=True)
        if self.scene == 1 and self.clip_path and \
                not (self.marker_start <= self.project.playhead < self.marker_end):
            self.set_playhead(self.marker_start)
        self.playing = not self.playing
        self.play_btn.setText("⏸\nPause" if self.playing else "▶\nPlay")
        if self.playing:
            self._play_clock = time.monotonic(); self.timer.start()
            self._apply_volume()
            self.update_preview()
        else:
            self.timer.stop(); self.preview.mpv.pause()
            self.preview.show_mpv = False; self.update_preview()
    def tick(self):
        now = time.monotonic()
        dt = now - (self._play_clock or now); self._play_clock = now
        t = self.project.playhead + dt
        limit = self.marker_end if (self.scene == 1 and self.clip_path) \
            else max(self.project.duration, 0.1)
        if t >= limit:
            self.toggle_play()
            self.set_playhead(self.marker_start if self.scene == 1 else 0)
            return
        self.set_playhead(t)
    def update_preview(self):
        visuals = self.project.visuals_at(self.project.playhead)
        c = visuals[-1] if visuals else None
        if not c:
            self.preview.show_mpv = False; self.preview.mpv.pause()
            self._mpv_clip_id = None; self.preview.update_composite(); return
        src_t = c.source_in + self.project.playhead - c.start
        if c.kind == "video" and self.playing and not self.preview.overlay.clip:
            if self._mpv_clip_id != c.id:
                if self.preview.mpv.load(c.path, src_t, paused=False):
                    self._mpv_clip_id = c.id; self.preview.show_mpv = True
                    self._apply_volume(); self.preview.update_composite(); return
                self._mpv_clip_id = None
            else:
                self.preview.show_mpv = True; self.preview.mpv.play()
                self.preview.update_composite(); return
        # paused/transform: exact composite, mpv hidden (no duplicate)
        self.preview.show_mpv = False; self.preview.mpv.pause()
        for vc in visuals:
            if vc.kind == "image":
                pix = QPixmap(vc.path)
                if not pix.isNull():
                    self.preview.posters[vc.id] = pix
                continue
            vt = vc.source_in + self.project.playhead - vc.start
            key = (vc.id, vc.path, round(vt, 1))
            if not hasattr(self, "_poster_keys"):
                self._poster_keys = {}
            if self._poster_keys.get(vc.id) == key:
                continue
            self._poster_keys[vc.id] = key
            def work(vc=vc, vt=vt):
                THUMB_DIR.mkdir(parents=True, exist_ok=True)
                out = THUMB_DIR / ("frame-" + hashlib.sha1(
                    f"{vc.path}|{vt:.1f}".encode()).hexdigest()[:12] + ".jpg")
                if not out.is_file():
                    run_hidden([find_tool("ffmpeg"), "-v", "error",
                                    "-ss", str(vt), "-i", vc.path,
                                    "-frames:v", "1", "-y", str(out)],
                                   capture_output=True, timeout=30)
                self._safe_emit(self.sig_frame, str(out), vc.id, vt)
            threading.Thread(target=work, daemon=True).start()
        self.preview.update_composite()
    def _frame_ready(self, path, clip_id, _t):
        pix = QPixmap(path)
        if not pix.isNull():
            self.preview.set_poster(pix, clip_id)
    def refresh(self):
        self.check_undo_point()
        for k, lst in self.lists.items():
            current = lst.currentItem().data(Qt.UserRole) if lst.currentItem() else None
            lst.blockSignals(True); lst.clear()
            for p in self.real_project.sources[k]:
                lst.addItem(self._make_item(p))
            if current:
                for i in range(lst.count()):
                    if lst.item(i).data(Qt.UserRole) == current:
                        lst.setCurrentRow(i); break
            lst.blockSignals(False)
        self.tl_scroll.setRange(0, int(max(self.project.duration + 30, 60)))
        total_h = self.timeline.RULER + sum(t.height for t in self.real_project.tracks)
        self.tl_vscroll.setRange(0, max(0, total_h - 240))
        self.timeline.update(); self.clip_timeline.update()
        self.update_preview(); self._update_labels()
    def closeEvent(self, e):
        self.preview.mpv.close_player()
        super().closeEvent(e)
    # --- project/export --------------------------------------------------
    def save_project(self):
        path, _ = QFileDialog.getSaveFileName(
            self, "Save Working File", str(Path.home() / f"{APP_NAME}.json"),
            "Working file (*.json)")
        if path:
            self.real_project.save(path); self.status.setText(f"Saved {path}")
    def open_project(self):
        path, _ = QFileDialog.getOpenFileName(
            self, "Open Working File", "", "Working file (*.json)")
        if path:
            self.exit_transform(commit=True)
            self.real_project = Project.load(path)
            self.scene = 2; self.project = self.real_project
            self.timeline.selected = None; self._mpv_clip_id = None
            self._update_scene_ui(); self.refresh()
    def export(self):
        if self.scene == 1:
            pending = self.pending_selections()
            if not pending:
                QMessageBox.information(self, "Export",
                                        "Select a clip first (Scene 1).")
                return
            proj = build_export_project(pending, self.real_project.width, self.real_project.height)
            proj.background = self.real_project.background
        else:
            if not self.real_project.clips:
                QMessageBox.information(self, "Export", "Timeline is empty.")
                return
            proj = self.real_project
        saved = self.project; self.project = proj
        try:
            d = ExportDialog(self)
            accepted = d.exec() == QDialog.Accepted
        finally:
            self.project = saved
        if not accepted:
            return
        proj.width = d.w.value(); proj.height = d.h.value(); proj.fps = d.fps.value()
        out = Path(d.folder.text()) / (d.title.text().strip() or "output")
        if out.suffix.lower() != ".mp4":
            out = out.with_suffix(".mp4")
        if out.exists():
            n = 2
            while out.with_name(f"{out.stem}-{n:02d}.mp4").exists():
                n += 1
            out = out.with_name(f"{out.stem}-{n:02d}.mp4")
        self.status.setText("Exporting…")
        def work():
            try:
                export_project(proj, out, crf=d.crf.value(),
                               thumbnail_text=d.thumb.text().strip(),
                               thumbnail_seconds=float(d.thumb_dur.currentText()))
                msg = f"Exported {out}"
            except Exception as ex:
                msg = f"Export failed: {ex}"
            self._safe_emit(self.sig_status, msg)
        threading.Thread(target=work, daemon=True).start()

def main():
    app = QApplication(sys.argv); app.setApplicationName(APP_NAME)
    w = Main(); w.show(); return app.exec()

if __name__ == "__main__":
    raise SystemExit(main())
