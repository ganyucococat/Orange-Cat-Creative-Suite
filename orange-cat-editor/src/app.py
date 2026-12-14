"""Editor V0.06 — no black ffmpeg console windows (CREATE_NO_WINDOW everywhere), playback audio fix. V0.05 — Premiere-style layout, opens straight to editor.

V0.05: Premiere timeline (edge trim, Ripple Edit B / Ctrl+edge, Razor C,
Ctrl+K cut linked pair into separate pairs, Delete gap vs Shift+Delete
ripple delete, Q/W), canvas 1920x1080 horizontal/vertical choice on top,
grey pasteboard outside canvas, backing colour / transparency grid,
Preview zoom Fit/% (view only), numeric scrub-drag values, composite
preview (upper channel on top, paused exact; libmpv only while playing
so no duplicate offset frame). V0.03: Editor split from Shorts (Shorts is Shorts, separate; only the
Editor horizontal build is made here). First-frame thumbnail at timeline
clip start, audio waveform, linked horizontal-only movement (channels
independent vertically), overlap snap, lock/visibility/mute per channel,
only 1 new channel per drag, middle-click pan, source + timeline
Properties (rename/replace/open folder; opacity/resize X/Y/rotation/
reset; audio dB), double-click transform in Preview (Enter/Space exit),
Space play/pause. Main Preview and Source Preview play through embedded
libmpv (same engine as Nip/Remix; QtMultimedia gave ~2fps / dead source
preview on Cat's PC), poster-frame fallback if libmpv is unavailable.
"""
from __future__ import annotations
import hashlib, json, math, os, subprocess, sys, tempfile, threading, time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from editor_core import (Project, Clip, classify, probe, export_project,
                         find_tool, waveform_peaks,
                         run_hidden, popen_hidden)
from PySide6.QtCore import (Qt, QTimer, QMimeData, QUrl, QSize, Signal,
                            QPoint, QPointF, QRectF)
from PySide6.QtGui import (QColor, QPainter, QPen, QFont, QPixmap, QShortcut,
                           QKeySequence, QDrag, QIcon, QTransform)
from PySide6.QtWidgets import *
try:
    from mpv_player import MpvPlayer, MpvUnavailable
except Exception:
    MpvPlayer = None
    class MpvUnavailable(RuntimeError): pass
try:
    from PySide6.QtMultimedia import QMediaPlayer, QAudioOutput
    HAS_MM = True
except Exception:
    HAS_MM = False
    class _Dummy:
        def __init__(self, *a): pass
        def setAudioOutput(self, *a): pass
        def setVolume(self, *a): pass
        def setSource(self, *a): pass
        def setPosition(self, *a): pass
        def play(self): pass
        def pause(self): pass
        def position(self): return 0
        def duration(self): return 0
    QMediaPlayer = QAudioOutput = _Dummy

ROOT = Path(__file__).resolve().parent
CFG = {}
if (ROOT / "instance.json").is_file():
    CFG = json.loads((ROOT / "instance.json").read_text(encoding="utf-8"))
APP_NAME = CFG.get("name", "Editor")
DEF_W, DEF_H = 1920, 1080
SOURCE_MIME = "application/x-orange-cat-source"
THUMB_DIR = Path(tempfile.gettempdir()) / "orange-cat-editor-thumbs"

CSS = """
QWidget{background:#17102E;color:#E6E0FF;font-size:13px}
QFrame#panel{background:#241845;border:1px solid #4A3785;border-radius:10px}
QLabel#head{font-weight:bold;color:#FF7900;font-size:14px}
QPushButton{background:#4A3785;border:1px solid #6B55A8;border-radius:14px;padding:7px 14px;font-weight:bold}
QPushButton:hover{background:#5B4696} QPushButton:checked{background:#FF7900;color:white}
QPushButton#primary{background:#FF7900;color:white}
QPushButton#tool{background:#2A1D52;border:1px solid #4A3785;border-radius:8px;padding:6px 2px;font-size:17px}
QPushButton#tool:hover{background:#3D2A6E} QPushButton#tool:checked{background:#FF7900;color:white}
QTabWidget::pane{border:1px solid #4A3785;border-radius:8px;background:#241845}
QTabBar::tab{background:#2A1D52;padding:6px 8px;font-size:12px;border-radius:8px;margin:2px}
QTabBar::tab:selected{background:#FF7900;color:white;font-weight:bold}
QListWidget{background:#1D1438;border:none;border-radius:6px}
QListWidget::item{padding:4px} QListWidget::item:selected{background:#FF7900;color:white;border-radius:8px}
QLineEdit,QSpinBox,QDoubleSpinBox,QComboBox{background:#1D1438;border:1px solid #4A3785;border-radius:6px;padding:5px}
QSlider::groove:horizontal{height:8px;background:#4A3785;border-radius:4px}
QSlider::handle:horizontal{width:20px;height:20px;margin:-6px 0;border-radius:10px;background:#FF7900}
QScrollBar:vertical{background:#241845;width:14px;border-radius:7px}
QScrollBar::handle:vertical{background:#FF7900;border-radius:7px;min-height:36px}
QScrollBar::add-line:vertical,QScrollBar::sub-line:vertical{height:0}
QScrollBar:horizontal{background:#241845;height:14px;border-radius:7px}
QScrollBar::handle:horizontal{background:#FF7900;border-radius:7px;min-width:36px}
QScrollBar::add-line:horizontal,QScrollBar::sub-line:horizontal{width:0}
QSplitter::handle{background:#4A3785}
QSplitter::handle:horizontal{width:6px} QSplitter::handle:vertical{height:6px}
QToolTip{background:#2A1D52;color:#E6E0FF;border:1px solid #FF7900;padding:5px}
"""


def paths_from_mime(mime):
    paths = []
    if mime.hasUrls():
        paths += [u.toLocalFile() for u in mime.urls() if u.isLocalFile()]
    if mime.hasFormat(SOURCE_MIME):
        try:
            paths += json.loads(bytes(mime.data(SOURCE_MIME)).decode("utf-8"))
        except Exception:
            pass
    seen, out = set(), []
    for p in paths:
        if p and p not in seen:
            seen.add(p); out.append(p)
    return out


def accept_drop(event):
    if paths_from_mime(event.mimeData()):
        event.acceptProposedAction()
        return True
    event.ignore()
    return False


def placeholder_pixmap(kind, size=320):
    pix = QPixmap(size, int(size * 0.62))
    pix.fill(QColor("#3D2A6E" if kind == "audio" else "#8A4A12"))
    p = QPainter(pix)
    p.setPen(QColor("#E6E0FF")); p.setFont(QFont("", 42))
    p.drawText(pix.rect(), Qt.AlignCenter,
               {"video": "▶", "image": "🖼", "audio": "♪"}.get(kind, "?"))
    p.end()
    return pix


class ToolButton(QPushButton):
    """Photoshop-style side tool: icon only, name after 2s hover."""
    def __init__(self, icon, name):
        super().__init__(icon)
        self.setObjectName("tool"); self.tool_name = name
        self.setFixedSize(40, 40); self.setCheckable(True)
        self._timer = QTimer(self); self._timer.setSingleShot(True)
        self._timer.setInterval(2000)
        self._timer.timeout.connect(self._show_name)
    def _show_name(self):
        QToolTip.showText(self.mapToGlobal(QPoint(self.width() + 6, 8)),
                          self.tool_name, self)
    def enterEvent(self, e):
        self._timer.start(); super().enterEvent(e)
    def leaveEvent(self, e):
        self._timer.stop(); QToolTip.hideText(); super().leaveEvent(e)


class ScrubSpinBox(QDoubleSpinBox):
    """Premiere Effect Controls numeric scrub: click-hold value and drag
    left/right to adjust (Shift faster, Ctrl finer); click + type still
    works. step = value change per pixel dragged."""
    def __init__(self, step=0.5):
        super().__init__(); self.scrub_step = step
        self._scrub = None
        self.setCursor(Qt.SizeHorCursor)
        self.lineEdit().setCursor(Qt.SizeHorCursor)
    def mousePressEvent(self, e):
        if e.button() == Qt.LeftButton and e.position().x() < self.width() - 18:
            self._scrub = (e.position().x(), self.value(), False)
        super().mousePressEvent(e)
    def mouseMoveEvent(self, e):
        if self._scrub:
            x0, v0, moved = self._scrub
            dx = e.position().x() - x0
            if abs(dx) > 3:
                mult = 5.0 if e.modifiers() & Qt.ShiftModifier else \
                    0.2 if e.modifiers() & Qt.ControlModifier else 1.0
                self._scrub = (x0, v0, True)
                self.setValue(v0 + dx * self.scrub_step * mult)
                e.accept(); return
        super().mouseMoveEvent(e)
    def mouseReleaseEvent(self, e):
        moved = self._scrub[2] if self._scrub else False
        self._scrub = None
        if moved:
            self.lineEdit().deselect(); e.accept(); return
        super().mouseReleaseEvent(e)


class MpvHost(QWidget):
    """Native window libmpv renders into; created lazily on first load.
    Falls back (available=False) if libmpv missing -- caller uses poster."""
    sig_position = Signal(float)
    sig_error = Signal(str)

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setAttribute(Qt.WA_NativeWindow, True)
        self.setStyleSheet("background:black")
        self.player = None; self.failed = False; self.loaded_path = None
        self.volume = 80

    def _ensure(self):
        if self.player is not None:
            return True
        if self.failed or MpvPlayer is None:
            return False
        try:
            wid = int(self.winId())
            self.player = MpvPlayer.create(
                wid, main_dir=ROOT,
                on_position=lambda s: self.sig_position.emit(s),
                on_error=lambda m: self.sig_error.emit(m))
            return True
        except Exception:
            self.failed = True
            return False

    @property
    def available(self):
        return self.player is not None

    def load(self, path, start=0.0, paused=True):
        if not self._ensure():
            return False
        self.loaded_path = str(path)
        self.player.set_volume(self.volume)
        return self.player.load(path, start, paused)

    def play(self):
        if self.player: self.player.play()
    def pause(self):
        if self.player: self.player.pause()
    def seek(self, seconds):
        if self.player: self.player.seek(seconds)
    def set_volume(self, percent):
        self.volume = max(0, min(100, int(percent)))
        if self.player: self.player.set_volume(self.volume)
    def stop(self):
        self.loaded_path = None
        if self.player: self.player.stop()
    def close_player(self):
        if self.player:
            try: self.player.close()
            except Exception: pass
            self.player = None


class SourceList(QListWidget):
    """Thumbnail grid: name below, right scrollbar, drag out to timeline,
    drop files in to import."""
    def __init__(self, win):
        super().__init__()
        self.win = win; self.thumb = 110
        self.setViewMode(QListView.IconMode)
        self.setResizeMode(QListView.Adjust)
        self.setFlow(QListView.LeftToRight)
        self.setWrapping(True)
        self.setMovement(QListView.Static)
        self.setWordWrap(True)
        self.setUniformItemSizes(True)
        self.setSelectionMode(QAbstractItemView.ExtendedSelection)
        self.setDragEnabled(True)
        self.setDragDropMode(QAbstractItemView.DragOnly)
        self.setAcceptDrops(True)
        self.viewport().setAcceptDrops(True)
        self.setVerticalScrollBarPolicy(Qt.ScrollBarAsNeeded)
        self.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.setVerticalScrollMode(QAbstractItemView.ScrollPerPixel)
        self.apply_thumb_size(self.thumb)
        self.itemDoubleClicked.connect(
            lambda it: win.add_to_timeline(it.data(Qt.UserRole)))
        self.currentItemChanged.connect(
            lambda cur, _prev: win.preview_source(
                cur.data(Qt.UserRole) if cur else None))
    def apply_thumb_size(self, px):
        self.thumb = px
        self.setIconSize(QSize(px, int(px * 0.62)))
        self.setGridSize(QSize(px + 18, int(px * 0.62) + 44))
    def make_mime(self, items):
        paths = [i.data(Qt.UserRole) for i in items if i.data(Qt.UserRole)]
        m = QMimeData()
        m.setUrls([QUrl.fromLocalFile(p) for p in paths])
        m.setData(SOURCE_MIME, json.dumps(paths).encode("utf-8"))
        return m
    def mimeData(self, items):
        return self.make_mime(items)
    def startDrag(self, actions):
        items = self.selectedItems()
        if not items:
            return
        drag = QDrag(self)
        drag.setMimeData(self.make_mime(items))
        icon = items[0].icon()
        if not icon.isNull():
            drag.setPixmap(icon.pixmap(96, 60))
            drag.setHotSpot(QPoint(48, 30))
        drag.exec(Qt.CopyAction)
    def dragEnterEvent(self, e):
        accept_drop(e)
    def dragMoveEvent(self, e):
        accept_drop(e)
    def dropEvent(self, e):
        paths = paths_from_mime(e.mimeData())
        if paths:
            self.win.import_paths(paths); e.acceptProposedAction()
        else:
            e.ignore()


class Timeline(QWidget):
    HEADER = 92; RULER = 26
    def __init__(self, win):
        super().__init__()
        self.win = win; self.px = 28.0; self.tool = "select"
        self.selected = None; self.clipboard = None
        self._drag = None; self._resize = None; self._pan = None
        self._trim = None
        self.scroll = 0.0; self.y_scroll = 0
        self.setAcceptDrops(True)
        self.setFocusPolicy(Qt.StrongFocus)
        self.setMinimumHeight(240)
        self.setMouseTracking(True)
    @property
    def proj(self):
        return self.win.project
    def x_of(self, t):
        return self.HEADER + (t - self.scroll) * self.px
    def t_of(self, x):
        return max(0.0, self.scroll + (x - self.HEADER) / self.px)
    def track_y(self):
        y = self.RULER - self.y_scroll; out = {}
        for t in self.proj.tracks:
            out[t.id] = (y, t.height); y += t.height
        return out
    def paintEvent(self, e):
        p = QPainter(self); p.fillRect(self.rect(), QColor("#1D1438"))
        ys = self.track_y()
        for tr in self.proj.tracks:
            y, h = ys[tr.id]
            lane = "#4A2A0E" if tr.kind == "V" else "#2B1B52"
            head = "#7A3E0A" if tr.kind == "V" else "#3B2566"
            if tr.locked:
                lane = "#33241A" if tr.kind == "V" else "#241A38"
            p.fillRect(self.HEADER, y, self.width() - self.HEADER, h, QColor(lane))
            p.fillRect(0, y, self.HEADER, h, QColor(head))
            p.setPen(QColor("#FFB25E" if tr.kind == "V" else "#B9AEE0"))
            p.setFont(QFont("", 11, QFont.Bold))
            p.drawText(6, y + 20, tr.id)
            # lock + visibility/mute toggles per channel
            p.setFont(QFont("", 12))
            p.drawText(36, y + 20, "🔒" if tr.locked else "🔓")
            if tr.kind == "V":
                p.drawText(62, y + 20, "👁" if tr.visible else "🚫")
            else:
                p.drawText(62, y + 20, "🔇" if tr.muted else "🔊")
            p.setPen(QColor("#17102E")); p.drawLine(0, y + h, self.width(), y + h)
        dur = max(self.proj.duration + 10, self.scroll + 30)
        p.setPen(QColor("#B9AEE0")); p.setFont(QFont("", 9))
        step = 1 if self.px >= 45 else 2 if self.px >= 22 else 5 if self.px >= 10 else 10
        t = int(self.scroll // step) * step
        while t < dur:
            x = self.x_of(t)
            if x >= self.HEADER:
                p.drawLine(int(x), self.RULER - 8, int(x), self.height())
                p.drawText(int(x) + 2, 16, f"{int(t // 60):02d}:{int(t % 60):02d}")
            t += step
        for c in self.proj.clips:
            tr = self.proj.track(c.track)
            y, h = ys[c.track]; x = self.x_of(c.start); w = max(8, c.duration * self.px)
            if x + w < self.HEADER:
                continue
            col = {"video": "#B85C00", "image": "#D97A16", "audio": "#4A3785"}[c.kind]
            if self.selected and c.id == self.selected.id:
                col = "#FF7900" if c.kind != "audio" else "#7A5FD0"
            elif self.selected and c.group == self.selected.group:
                col = "#D97A16" if c.kind != "audio" else "#5B4696"
            dim = (tr and tr.locked) or (c.kind != "audio" and tr and not tr.visible) \
                or (c.kind == "audio" and tr and tr.muted)
            clip_x = int(max(x, self.HEADER))
            clip_w = int(w - max(0, self.HEADER - x))
            p.fillRect(clip_x, y + 3, clip_w, h - 6, QColor(col))
            if dim:
                p.fillRect(clip_x, y + 3, clip_w, h - 6, QColor(20, 14, 40, 130))
            text_x = clip_x + 5
            if c.kind in ("video", "image"):
                # first-frame thumbnail at the start of the clip
                pix = self.win.clip_thumb_pixmap(c)
                if pix is not None and not pix.isNull() and clip_w > 30:
                    th = h - 10; tw = int(th * 16 / 9)
                    if x >= self.HEADER:
                        p.drawPixmap(clip_x + 2, y + 5, tw, th, pix)
                        text_x = clip_x + tw + 6
            elif c.kind == "audio":
                peaks = self.win.waveform_for(c)
                if peaks:
                    p.setPen(QPen(QColor("#D8CEFF"), 1))
                    mid = y + h / 2; amp = (h - 14) / 2
                    n = len(peaks)
                    for px_i in range(clip_x + 2, clip_x + clip_w - 2, 2):
                        frac = ((px_i - x) / self.px + c.source_in)
                        src_dur = self.win.source_duration(c.path) or c.duration
                        idx = int(frac / max(src_dur, .1) * n)
                        if 0 <= idx < n:
                            a = max(1.0, peaks[idx] * amp)
                            p.drawLine(px_i, int(mid - a), px_i, int(mid + a))
            p.setPen(QColor("white")); p.setFont(QFont("", 9, QFont.Bold))
            p.drawText(text_x, y + 16, c.name[:42])
        x = self.x_of(self.proj.playhead)
        if x >= self.HEADER:
            p.setPen(QPen(QColor("#FF3355"), 2))
            p.drawLine(int(x), 0, int(x), self.height())
        p.end()
    def clip_at(self, pos):
        ys = self.track_y()
        for c in reversed(self.proj.clips):
            y, h = ys[c.track]
            if y <= pos.y() <= y + h and self.x_of(c.start) <= pos.x() <= self.x_of(c.end):
                return c
        return None
    def track_at(self, y):
        for tid, (ty, h) in self.track_y().items():
            if ty <= y <= ty + h:
                return tid
        return None
    def select(self, clip):
        self.selected = clip
        self.win.show_clip_properties(clip)
        self.update()
    def mousePressEvent(self, e):
        self.setFocus(); pos = e.position()
        if e.button() == Qt.MiddleButton:
            # middle-click drag pans timeline up/down, left/right
            self._pan = (pos.x(), pos.y(), self.scroll, self.y_scroll)
            return
        if e.button() != Qt.LeftButton:
            return
        ys = self.track_y()
        if pos.x() < self.HEADER:
            for tr in self.proj.tracks:
                y, h = ys[tr.id]
                if y <= pos.y() <= y + h:
                    if 32 <= pos.x() <= 56:
                        tr.locked = not tr.locked
                        self.win.status.setText(
                            f"{tr.id} {'locked — nothing can move or enter' if tr.locked else 'unlocked'}")
                        self.update(); self.win.update_preview(); return
                    if 58 <= pos.x() <= 84:
                        if tr.kind == "V":
                            tr.visible = not tr.visible
                        else:
                            tr.muted = not tr.muted
                        self.update(); self.win.update_preview(); return
                    if abs(pos.y() - (y + h)) < 5:
                        self._resize = (tr, pos.y(), h); return
                    return
        if pos.y() < self.RULER and pos.x() >= self.HEADER:
            self.win.set_playhead(self.t_of(pos.x()))
            self._drag = {"mode": "play"}; return
        c = self.clip_at(pos)
        if self.tool == "cut":
            # Razor: click cuts linked pair (Shift = every track)
            t = self.t_of(pos.x())
            if e.modifiers() & Qt.ShiftModifier or not c:
                made = self.proj.split_at(t)
            else:
                made = self.proj.split_at(t, group=c.group)
            if made:
                self.select(made[0])
            self.win.refresh(); return
        if c and self.tool in ("select", "ripple"):
            # Premiere edge trim: grab within 7px of clip start/end.
            # Ripple Edit tool (B) or Ctrl+edge = ripple (no gap).
            edge = None
            if abs(pos.x() - self.x_of(c.start)) <= 7:
                edge = "start"
            elif abs(pos.x() - self.x_of(c.end)) <= 7:
                edge = "end"
            if edge:
                tr = self.proj.track(c.track)
                if tr and tr.locked:
                    self.win.status.setText(f"{tr.id} is locked"); return
                self.select(c)
                self._trim = {"clip": c, "edge": edge,
                              "ripple": self.tool == "ripple" or
                              bool(e.modifiers() & Qt.ControlModifier)}
                self.setCursor(Qt.SizeHorCursor); return
        if c:
            self.select(c)
            tr = self.proj.track(c.track)
            if tr and tr.locked:
                self.win.status.setText(f"{tr.id} is locked")
                return
            self._drag = {"mode": "clip", "clip": c,
                          "grab": pos.x() - self.x_of(c.start),
                          "created_track": None}
        else:
            self.select(None); self.win.set_playhead(self.t_of(pos.x()))
        self.update()
    def mouseDoubleClickEvent(self, e):
        c = self.clip_at(e.position())
        if c and c.kind in ("video", "image"):
            self.select(c)
            self.win.enter_transform(c)
    def mouseMoveEvent(self, e):
        pos = e.position()
        if self._pan:
            x0, y0, s0, ys0 = self._pan
            self.scroll = max(0.0, s0 - (pos.x() - x0) / self.px)
            total_h = self.RULER + sum(t.height for t in self.proj.tracks)
            self.y_scroll = max(0, min(max(0, total_h - self.height()),
                                       int(ys0 - (pos.y() - y0))))
            self.win.sync_timeline_scroll(); self.update(); return
        if self._resize:
            tr, y0, h0 = self._resize
            tr.height = max(30, int(h0 + pos.y() - y0)); self.update(); return
        if self._trim:
            c = self._trim["clip"]; t = self.t_of(pos.x())
            # snap edge to playhead / neighbouring edges (Premiere snap)
            targets = [self.proj.playhead] + \
                [o.start for o in self.proj.clips if o.group != c.group] + \
                [o.end for o in self.proj.clips if o.group != c.group]
            for tg in targets:
                if abs(self.x_of(tg) - pos.x()) <= 8:
                    t = tg; break
            self.proj.trim_group(c, self._trim["edge"], t,
                                 ripple=self._trim["ripple"])
            self.update(); self.win.update_preview(); return
        if not self._drag:
            # hover cursor: trim bracket at clip edges, razor in cut tool
            c = self.clip_at(pos)
            if self.tool == "cut":
                self.setCursor(Qt.CrossCursor)
            elif c and (abs(pos.x() - self.x_of(c.start)) <= 7 or
                        abs(pos.x() - self.x_of(c.end)) <= 7):
                self.setCursor(Qt.SizeHorCursor)
            else:
                self.setCursor(Qt.ArrowCursor)
            return
        if self._drag["mode"] == "play":
            self.win.set_playhead(self.t_of(pos.x())); return
        c = self._drag["clip"]
        new_start = self.t_of(pos.x() - self._drag["grab"])
        tid = self.track_at(pos.y())
        ys = self.track_y(); first_v = self.proj.tracks[0]; last_a = self.proj.tracks[-1]
        # only ONE new channel per drag; release + move again for another
        if c.kind in ("video", "image") and pos.y() < ys[first_v.id][0]:
            if self._drag["created_track"] is None:
                self._drag["created_track"] = self.proj._new_track("V").id
            tid = self._drag["created_track"]
        elif c.kind == "audio" and pos.y() > ys[last_a.id][0] + ys[last_a.id][1]:
            if self._drag["created_track"] is None:
                self._drag["created_track"] = self.proj._new_track("A").id
            tid = self._drag["created_track"]
        if tid:
            tr = self.proj.track(tid)
            if tr and tr.kind != ("V" if c.kind in ("video", "image") else "A"):
                tid = c.track
        self.proj.move_group(c, new_start, tid if tid else c.track)
        self.update(); self.win.update_preview()
    def mouseReleaseEvent(self, e):
        if e.button() == Qt.MiddleButton:
            self._pan = None; return
        self._drag = None; self._resize = None; self._trim = None
        self.setCursor(Qt.ArrowCursor); self.win.refresh()
    def wheelEvent(self, e):
        delta = e.angleDelta().y() or e.angleDelta().x()
        if e.modifiers() & Qt.ControlModifier:
            self.px = max(6.0, min(120.0, self.px * (1.15 if delta > 0 else 1 / 1.15)))
            self.win.zoom_slider.setValue(int(self.px))
        else:
            self.scroll = max(0.0, self.scroll - (delta / 120.0) * 2.0)
            self.win.sync_timeline_scroll()
        self.update(); e.accept()
    def dragEnterEvent(self, e):
        accept_drop(e)
    def dragMoveEvent(self, e):
        accept_drop(e)
    def dropEvent(self, e):
        pos = e.position()
        tid = self.track_at(pos.y()); start = self.t_of(pos.x())
        ys = self.track_y(); created = {}
        for path in paths_from_mime(e.mimeData()):
            kind = classify(path)
            use_tid = tid
            if kind in ("video", "image") and pos.y() < ys[self.proj.tracks[0].id][0]:
                if "V" not in created:
                    created["V"] = self.proj._new_track("V").id
                use_tid = created["V"]
            elif kind == "audio" and pos.y() > ys[self.proj.tracks[-1].id][0] + ys[self.proj.tracks[-1].id][1]:
                if "A" not in created:
                    created["A"] = self.proj._new_track("A").id
                use_tid = created["A"]
            elif use_tid:
                tr = self.proj.track(use_tid)
                if tr and tr.locked:
                    self.win.status.setText(f"{tr.id} is locked — nothing can enter")
                    continue
            self.win.add_to_timeline(path, start, use_tid)
        e.acceptProposedAction()
    def keyPressEvent(self, e):
        if self.win.handle_key(e):
            return
        super().keyPressEvent(e)


class TransformOverlay(QWidget):
    """Photoshop Free Transform over the Preview layer (reference video
    f6UkJrfe5ww): 8 square handles + centre anchor; corner drag
    proportional by default, Shift = free X/Y, Alt = scale from centre,
    Shift+Alt = free + centre; side = one dimension (proportional unless
    Shift); drag inside = move; just outside corner = rotate (Shift
    snaps 15 deg); Alt-drag anchor moves pivot; right-click flip/rotate
    menu; live readout at cursor. Enter/Space exit (Main handles keys)."""
    def __init__(self, win, panel):
        super().__init__(panel)
        self.win = win; self.panel = panel
        self.clip = None; self.snapshot = None; self.drag = None
        self.setMouseTracking(True)
        self.setAttribute(Qt.WA_TranslucentBackground, True)
    # geometry ---------------------------------------------------------
    def frame_rect(self):
        return self.panel.frame_rect()
    def base_size(self):
        """Fitted layer size in preview px at 100%."""
        fr = self.frame_rect()
        info = self.win.probe_cache(self.clip.path) if self.clip else {}
        sw, sh = info.get("width") or 16, info.get("height") or 9
        fit = min(fr.width() / sw, fr.height() / sh)
        return sw * fit, sh * fit
    def layer_geom(self):
        """(centre QPointF, width, height, rotation rad) in preview px."""
        fr = self.frame_rect(); c = self.clip
        bw, bh = self.base_size()
        k = fr.width() / max(self.win.project.width, 1)
        centre = QPointF(fr.center().x() + c.pos_x * k,
                         fr.center().y() + c.pos_y * k)
        return centre, bw * c.scale_x / 100.0, bh * c.scale_y / 100.0, \
            math.radians(c.rotation)
    def anchor_point(self):
        centre, w, h, rad = self.layer_geom()
        c = self.clip
        local = QPointF(c.anchor_x * w, c.anchor_y * h)
        return centre + self._rot(local, rad)
    @staticmethod
    def _rot(p, rad):
        return QPointF(p.x() * math.cos(rad) - p.y() * math.sin(rad),
                       p.x() * math.sin(rad) + p.y() * math.cos(rad))
    def handles(self):
        """8 handle centres in preview coords, order NW N NE E SE S SW W."""
        centre, w, h, rad = self.layer_geom()
        pts = [(-.5, -.5), (0, -.5), (.5, -.5), (.5, 0),
               (.5, .5), (0, .5), (-.5, .5), (-.5, 0)]
        return [centre + self._rot(QPointF(x * w, y * h), rad) for x, y in pts]
    def to_local(self, pos):
        centre, w, h, rad = self.layer_geom()
        return self._rot(pos - centre, -rad)
    # paint ------------------------------------------------------------
    def paintEvent(self, e):
        if not self.clip:
            return
        p = QPainter(self); p.setRenderHint(QPainter.Antialiasing)
        hs = self.handles()
        p.setPen(QPen(QColor("#FF7900"), 1.5))
        for i in range(4):
            p.drawLine(hs[i * 2], hs[i * 2 + 2 if i < 3 else 0])
        # centre anchor crosshair
        a = self.anchor_point()
        p.setPen(QPen(QColor("white"), 1.5))
        p.drawEllipse(a, 5, 5)
        p.drawLine(QPointF(a.x() - 9, a.y()), QPointF(a.x() + 9, a.y()))
        p.drawLine(QPointF(a.x(), a.y() - 9), QPointF(a.x(), a.y() + 9))
        for hpt in hs:
            p.fillRect(QRectF(hpt.x() - 5, hpt.y() - 5, 10, 10), QColor("white"))
            p.setPen(QPen(QColor("#FF7900"), 1.5))
            p.drawRect(QRectF(hpt.x() - 5, hpt.y() - 5, 10, 10))
        if self.drag:
            c = self.clip
            txt = (f"X {c.scale_x:.0f}%  Y {c.scale_y:.0f}%  "
                   f"{c.rotation:.0f}°")
            pos = self.drag.get("pos", QPointF(10, 10))
            p.setFont(QFont("", 11, QFont.Bold))
            tw = p.fontMetrics().horizontalAdvance(txt) + 12
            box = QRectF(pos.x() + 14, pos.y() + 14, tw, 24)
            p.fillRect(box, QColor(23, 16, 46, 220))
            p.setPen(QColor("#E6E0FF")); p.drawText(box, Qt.AlignCenter, txt)
        p.end()
    # mouse ------------------------------------------------------------
    def mouseDoubleClickEvent(self, e):
        if not self.clip:
            self.win.enter_transform()
    def _hit(self, pos):
        if not self.clip:
            return None
        if (pos - self.anchor_point()).manhattanLength() < 14:
            return ("anchor", None)
        hs = self.handles()
        for i, hpt in enumerate(hs):
            if abs(pos.x() - hpt.x()) <= 8 and abs(pos.y() - hpt.y()) <= 8:
                return ("handle", i)
        centre, w, h, rad = self.layer_geom()
        local = self.to_local(pos)
        # just outside a corner = rotate zone
        for cx, cy in ((-.5, -.5), (.5, -.5), (.5, .5), (-.5, .5)):
            corner = QPointF(cx * w, cy * h)
            d = (local - corner).manhattanLength()
            if 10 < d < 34 and (abs(local.x()) > w / 2 - 4 or
                                abs(local.y()) > h / 2 - 4):
                return ("rotate", None)
        if abs(local.x()) <= w / 2 and abs(local.y()) <= h / 2:
            return ("move", None)
        return None
    def mousePressEvent(self, e):
        if not self.clip:
            return
        pos = e.position()
        if e.button() == Qt.RightButton:
            self._menu(pos); return
        if e.button() != Qt.LeftButton:
            return
        hit = self._hit(pos)
        if not hit:
            return
        kind, idx = hit
        c = self.clip
        if kind == "anchor" and not (e.modifiers() & Qt.AltModifier):
            kind = "move"  # plain drag on anchor area moves layer
        self.drag = {"kind": kind, "idx": idx, "pos": pos,
                     "start_pos": pos,
                     "scale_x": c.scale_x, "scale_y": c.scale_y,
                     "pos_x": c.pos_x, "pos_y": c.pos_y,
                     "rotation": c.rotation,
                     "anchor_x": c.anchor_x, "anchor_y": c.anchor_y,
                     "angle0": math.atan2(pos.y() - self.anchor_point().y(),
                                          pos.x() - self.anchor_point().x())}
    def mouseMoveEvent(self, e):
        pos = e.position()
        if not self.clip:
            return
        if not self.drag:
            hit = self._hit(pos)
            cursors = {"rotate": Qt.CrossCursor, "move": Qt.SizeAllCursor,
                       "anchor": Qt.SizeAllCursor}
            if hit and hit[0] == "handle":
                cursors = {0: Qt.SizeFDiagCursor, 2: Qt.SizeBDiagCursor,
                           4: Qt.SizeFDiagCursor, 6: Qt.SizeBDiagCursor,
                           1: Qt.SizeVerCursor, 5: Qt.SizeVerCursor,
                           3: Qt.SizeHorCursor, 7: Qt.SizeHorCursor}
                self.setCursor(cursors[hit[1]])
            elif hit:
                self.setCursor(cursors.get(hit[0], Qt.ArrowCursor))
            else:
                self.setCursor(Qt.ArrowCursor)
            return
        d = self.drag; d["pos"] = pos; c = self.clip
        fr = self.frame_rect()
        k = fr.width() / max(self.win.project.width, 1)
        mods = e.modifiers()
        if d["kind"] == "move":
            delta = pos - d["start_pos"]
            c.pos_x = d["pos_x"] + delta.x() / k
            c.pos_y = d["pos_y"] + delta.y() / k
        elif d["kind"] == "anchor":
            centre, w, h, rad = self.layer_geom()
            local = self.to_local(pos)
            c.anchor_x = max(-1.0, min(1.0, local.x() / max(w, 1)))
            c.anchor_y = max(-1.0, min(1.0, local.y() / max(h, 1)))
        elif d["kind"] == "rotate":
            a = self.anchor_point()
            ang = math.atan2(pos.y() - a.y(), pos.x() - a.x())
            deg = d["rotation"] + math.degrees(ang - d["angle0"])
            if mods & Qt.ShiftModifier:
                deg = round(deg / 15.0) * 15.0
            c.rotation = deg
        elif d["kind"] == "handle":
            self._resize(pos, mods)
        self.win.sync_property_fields()
        self.panel.update_composite(); self.update()
    def _resize(self, pos, mods):
        d = self.drag; c = self.clip; idx = d["idx"]
        centre, w, h, rad = self.layer_geom()
        bw, bh = self.base_size()
        # work from drag-start geometry
        w0 = bw * d["scale_x"] / 100.0; h0 = bh * d["scale_y"] / 100.0
        local = self.to_local(pos)
        # handle direction signs
        sx = {0: -1, 1: 0, 2: 1, 3: 1, 4: 1, 5: 0, 6: -1, 7: -1}[idx]
        sy = {0: -1, 1: -1, 2: -1, 3: 0, 4: 1, 5: 1, 6: 1, 7: 0}[idx]
        from_centre = bool(mods & Qt.AltModifier)
        free = bool(mods & Qt.ShiftModifier) or not self.win.ratio_locked()
        new_w, new_h = w0, h0
        if sx:
            new_w = (abs(local.x()) * 2 if from_centre
                     else sx * local.x() + w0 / 2)
        if sy:
            new_h = (abs(local.y()) * 2 if from_centre
                     else sy * local.y() + h0 / 2)
        new_w = max(8.0, new_w); new_h = max(8.0, new_h)
        if not free:
            # proportional by default (corner and side alike)
            if sx and sy:
                f = max(new_w / w0, new_h / h0)
            elif sx:
                f = new_w / w0
            else:
                f = new_h / h0
            new_w, new_h = w0 * f, h0 * f
        c.scale_x = max(1.0, new_w / bw * 100.0)
        c.scale_y = max(1.0, new_h / bh * 100.0)
        if not from_centre:
            # opposite edge stays fixed: centre shifts along rotated axes
            fr = self.frame_rect()
            k = fr.width() / max(self.win.project.width, 1)
            shift_local = QPointF(sx * (new_w - w0) / 2 if sx else 0,
                                  sy * (new_h - h0) / 2 if sy else 0)
            shift = self._rot(shift_local, rad)
            c.pos_x = d["pos_x"] + shift.x() / k
            c.pos_y = d["pos_y"] + shift.y() / k
        else:
            c.pos_x, c.pos_y = d["pos_x"], d["pos_y"]
    def mouseReleaseEvent(self, e):
        self.drag = None; self.update()
    def _menu(self, pos):
        c = self.clip
        menu = QMenu(self)
        acts = {}
        for label in ("Flip Horizontal", "Flip Vertical", "Rotate 90° CW",
                      "Rotate 90° CCW", "Rotate 180°"):
            acts[menu.addAction(label)] = label
        chosen = menu.exec(self.mapToGlobal(pos.toPoint()))
        if not chosen:
            return
        label = acts[chosen]
        if label == "Flip Horizontal": c.flip_h = not c.flip_h
        elif label == "Flip Vertical": c.flip_v = not c.flip_v
        elif label == "Rotate 90° CW": c.rotation += 90
        elif label == "Rotate 90° CCW": c.rotation -= 90
        elif label == "Rotate 180°": c.rotation += 180
        self.win.sync_property_fields()
        self.panel.update_composite(); self.update()


class PreviewPanel(QWidget):
    """Program Monitor: grey pasteboard outside the canvas frame, canvas
    backing inside (black/grey/white/transparency grid), zoom Fit/%
    (view only, Premiere Select Zoom Level), composite of all visible
    channels (upper on top) when paused/transform; libmpv smooth
    playback only while playing, sized exactly to the frame rect so
    there is never a duplicate/offset second image."""
    def __init__(self, win):
        super().__init__()
        self.win = win
        self.setMinimumSize(240, 240)
        self.setStyleSheet("background:#6E6E6E;border-radius:8px")
        self.mpv = MpvHost(self)
        self.poster = None
        self.poster_clip_id = None
        self.posters = {}           # clip_id -> QPixmap (composite)
        self.overlay = TransformOverlay(win, self)
        self.show_mpv = False
        self.zoom = None            # None=Fit, else factor of Fit
        self.pan = QPointF(0, 0)
        self.backing = "Black"      # Black/Grey/White/Grid
        self._pan_drag = None
        self.setMouseTracking(True)
    def resizeEvent(self, e):
        self._place_mpv(); self.overlay.setGeometry(self.rect())
        self.overlay.raise_()
    def frame_rect(self):
        W, H = self.win.project.width, self.win.project.height
        fit = min(self.width() / W, self.height() / H)
        k = fit * (self.zoom if self.zoom else 1.0)
        w, h = W * k, H * k
        return QRectF((self.width() - w) / 2 + self.pan.x(),
                      (self.height() - h) / 2 + self.pan.y(), w, h)
    def _place_mpv(self):
        fr = self.frame_rect().intersected(QRectF(self.rect()))
        self.mpv.setGeometry(fr.toRect())
    def set_zoom(self, zoom):
        self.zoom = zoom
        if zoom is None:
            self.pan = QPointF(0, 0)
        self._place_mpv(); self.update(); self.overlay.update()
    def set_poster(self, pixmap, clip_id):
        self.poster = pixmap; self.poster_clip_id = clip_id
        if pixmap is not None:
            self.posters[clip_id] = pixmap
        self.update_composite()
    def update_composite(self):
        # Explicit hide: a native mpv window left visible beside the
        # poster was the Shorts Scene 2 duplicate-preview bug.
        self._place_mpv()
        self.mpv.setVisible(bool(self.show_mpv))
        if not self.show_mpv:
            self.mpv.hide(); self.mpv.lower()
        self.overlay.raise_(); self.update()
    def _draw_backing(self, p, fr):
        if self.backing == "Grid":
            cell = 16
            for yy in range(int(fr.top()), int(fr.bottom()), cell):
                for xx in range(int(fr.left()), int(fr.right()), cell):
                    odd = ((xx - int(fr.left())) // cell +
                           (yy - int(fr.top())) // cell) % 2
                    p.fillRect(QRectF(xx, yy, cell, cell),
                               QColor("#BDBDBD" if odd else "#7A7A7A"))
        else:
            col = {"Black": "#000000", "Grey": "#808080",
                   "White": "#FFFFFF"}.get(self.backing, "#000000")
            p.fillRect(fr, QColor(col))
    def paintEvent(self, e):
        p = QPainter(self)
        p.fillRect(self.rect(), QColor("#6E6E6E"))   # grey pasteboard
        fr = self.frame_rect()
        p.save(); p.setClipRect(fr)                  # canvas clips content
        self._draw_backing(p, fr)
        visuals = self.win.project.visuals_at(self.win.project.playhead)
        if not self.show_mpv:
            for c in visuals:                        # bottom -> top
                pix = self.posters.get(c.id)
                if pix is None or pix.isNull():
                    if c.id == self.poster_clip_id:
                        pix = self.poster
                    else:
                        continue
                if pix is None or pix.isNull():
                    continue
                info = self.win.probe_cache(c.path)
                sw, sh = info.get("width") or 16, info.get("height") or 9
                fit = min(fr.width() / sw, fr.height() / sh)
                w = sw * fit * c.scale_x / 100.0
                h = sh * fit * c.scale_y / 100.0
                k = fr.width() / max(self.win.project.width, 1)
                centre = QPointF(fr.center().x() + c.pos_x * k,
                                 fr.center().y() + c.pos_y * k)
                p.save(); p.translate(centre); p.rotate(c.rotation)
                p.setOpacity(max(0.0, min(1.0, c.opacity / 100.0)))
                if c.flip_h: p.scale(-1, 1)
                if c.flip_v: p.scale(1, -1)
                p.drawPixmap(QRectF(-w / 2, -h / 2, w, h), pix,
                             QRectF(pix.rect()))
                p.restore()
            if not visuals:
                p.setPen(QColor("#E6E0FF")); p.setFont(QFont("", 13))
                p.drawText(fr, Qt.AlignCenter, "Preview ready")
        p.restore()
        p.setPen(QPen(QColor("#FF7900"), 1.5)); p.drawRect(fr)
        p.end()
    def mousePressEvent(self, e):
        if e.button() == Qt.MiddleButton or \
                (e.button() == Qt.LeftButton and self.zoom and
                 not self.overlay.clip):
            self._pan_drag = (e.position(), QPointF(self.pan))
    def mouseMoveEvent(self, e):
        if self._pan_drag:
            start, pan0 = self._pan_drag
            self.pan = pan0 + (e.position() - start)
            self._place_mpv(); self.update(); self.overlay.update()
    def mouseReleaseEvent(self, e):
        self._pan_drag = None
    def wheelEvent(self, e):
        if e.modifiers() & Qt.ControlModifier:
            cur = self.zoom or 1.0
            cur = max(0.1, min(4.0, cur * (1.2 if e.angleDelta().y() > 0
                                            else 1 / 1.2)))
            self.set_zoom(cur); e.accept(); return
        super().wheelEvent(e)
    def mouseDoubleClickEvent(self, e):
        self.win.enter_transform()


class SourcePreview(QWidget):
    """Upper Properties: mini player for the selected source (libmpv;
    QtMultimedia source preview did not play on Cat's PC)."""
    def __init__(self, win):
        super().__init__()
        self.win = win; self.path = None; self.kind = None
        self.playing = False; self.duration_s = 0.0
        lay = QVBoxLayout(self); lay.setContentsMargins(4, 4, 4, 4)
        head = QLabel("Source Preview"); head.setObjectName("head"); lay.addWidget(head)
        self.stack = QStackedWidget()
        self.image_label = QLabel("Select a source"); self.image_label.setAlignment(Qt.AlignCenter)
        self.image_label.setStyleSheet("background:black;border-radius:8px")
        self.stack.addWidget(self.image_label)
        self.mpv = MpvHost()
        self.stack.addWidget(self.mpv)
        lay.addWidget(self.stack, 1)
        self.name_label = QLabel(""); self.name_label.setWordWrap(True); lay.addWidget(self.name_label)
        row = QHBoxLayout()
        self.play_btn = QPushButton("▶"); self.play_btn.setFixedWidth(48)
        self.play_btn.clicked.connect(self.toggle)
        self.seek = QSlider(Qt.Horizontal); self.seek.setRange(0, 1000)
        self.seek.sliderMoved.connect(self._seek)
        self.time_label = QLabel("00:00")
        row.addWidget(self.play_btn); row.addWidget(self.seek, 1); row.addWidget(self.time_label)
        lay.addLayout(row)
        self.player = QMediaPlayer(self); self.audio_out = QAudioOutput(self)
        if HAS_MM:
            self.player.setAudioOutput(self.audio_out); self.audio_out.setVolume(.8)
        self.mpv.sig_position.connect(self._pos_s)
        self._poll = QTimer(self); self._poll.setInterval(200)
        self._poll.timeout.connect(self._poll_pos)
    def show_source(self, path):
        self.path = path; self.kind = classify(path) if path else None
        self.playing = False; self.play_btn.setText("▶"); self._poll.stop()
        self.mpv.pause()
        if HAS_MM:
            self.player.pause()
        if not path:
            self.stack.setCurrentWidget(self.image_label)
            self.image_label.setText("Select a source"); self.name_label.setText("")
            return
        self.name_label.setText(self.win.project.source_display(path))
        self.duration_s = self.win.source_duration(path)
        if self.kind == "image":
            pix = QPixmap(path)
            self.stack.setCurrentWidget(self.image_label)
            if not pix.isNull():
                self.image_label.setPixmap(pix.scaled(
                    QSize(max(self.image_label.width(), 200), max(self.image_label.height(), 140)),
                    Qt.KeepAspectRatio, Qt.SmoothTransformation))
            self.seek.setValue(0); self.time_label.setText("image")
            return
        # video/music through libmpv (poster fallback if unavailable)
        if self.mpv.load(path, 0.0, paused=True):
            self.stack.setCurrentWidget(self.mpv)
        else:
            self.stack.setCurrentWidget(self.image_label)
            self.image_label.setPixmap(placeholder_pixmap(self.kind or "audio"))
            if HAS_MM:
                self.player.setSource(QUrl.fromLocalFile(path))
                self.player.setPosition(0)
            if self.kind == "video":
                self.win.request_thumb(path, self._poster)
        self.seek.setValue(0); self.time_label.setText("00:00")
    def _poster(self, pixmap_path):
        if self.kind == "video" and pixmap_path and not self.mpv.available:
            pix = QPixmap(pixmap_path)
            if not pix.isNull():
                self.image_label.setPixmap(pix.scaled(
                    QSize(max(self.image_label.width(), 200), max(self.image_label.height(), 140)),
                    Qt.KeepAspectRatio, Qt.SmoothTransformation))
    def toggle(self):
        if not self.path or self.kind == "image":
            return
        self.playing = not self.playing
        self.play_btn.setText("⏸" if self.playing else "▶")
        if self.mpv.available:
            self.mpv.play() if self.playing else self.mpv.pause()
        elif HAS_MM:
            self.player.play() if self.playing else self.player.pause()
        self._poll.start() if self.playing else self._poll.stop()
    def _seek(self, v):
        if self.duration_s:
            t = v / 1000 * self.duration_s
            if self.mpv.available:
                self.mpv.seek(t)
            elif HAS_MM:
                self.player.setPosition(int(t * 1000))
    def _poll_pos(self):
        if not self.mpv.available and HAS_MM:
            self._pos_s(self.player.position() / 1000.0)
    def _pos_s(self, s):
        if self.duration_s:
            self.seek.setValue(int(s / self.duration_s * 1000))
        self.time_label.setText(f"{int(s // 60):02d}:{int(s % 60):02d}")


class PropertiesPanel(QWidget):
    """Lower Properties: source page / timeline visual page / audio page."""
    def __init__(self, win):
        super().__init__()
        self.win = win; self.mode = None; self.path = None; self.clip = None
        self._syncing = False
        lay = QVBoxLayout(self); lay.setContentsMargins(6, 6, 6, 6)
        head = QLabel("Properties"); head.setObjectName("head"); lay.addWidget(head)
        self.stack = QStackedWidget(); lay.addWidget(self.stack, 1)
        # blank
        blank = QLabel("Select a source or timeline clip")
        blank.setAlignment(Qt.AlignCenter); self.stack.addWidget(blank)
        # source page
        src = QWidget(); sf = QFormLayout(src)
        self.src_name = QLineEdit(); self.src_name.editingFinished.connect(self._rename_source)
        sf.addRow("Name", self.src_name)
        self.replace_btn = QPushButton("Replace Footage")
        self.replace_btn.clicked.connect(self._replace)
        sf.addRow(self.replace_btn)
        self.folder_btn = QPushButton("Open Footage Folder")
        self.folder_btn.clicked.connect(self._open_folder)
        sf.addRow(self.folder_btn)
        self.src_info = QLabel(""); self.src_info.setWordWrap(True)
        sf.addRow(self.src_info)
        self.stack.addWidget(src)
        # timeline visual page
        vis = QWidget(); vf = QFormLayout(vis)
        self.vis_name = QLineEdit(); self.vis_name.editingFinished.connect(self._rename_clip)
        vf.addRow("Name", self.vis_name)
        self.opacity = self._spin(0, 100, 100, " %", 0.5)
        self.opacity.valueChanged.connect(lambda v: self._set("opacity", v))
        vf.addRow("Opacity", self.opacity)
        self.scale_x = self._spin(1, 1000, 100, " %", 1.0)
        self.scale_x.valueChanged.connect(lambda v: self._set_scale("scale_x", v))
        vf.addRow("Resize X", self.scale_x)
        self.scale_y = self._spin(1, 1000, 100, " %", 1.0)
        self.scale_y.valueChanged.connect(lambda v: self._set_scale("scale_y", v))
        vf.addRow("Resize Y", self.scale_y)
        self.ratio_lock = QCheckBox("🔗 Keep ratio (chain)")
        self.ratio_lock.setChecked(True)
        vf.addRow(self.ratio_lock)
        self.rotation = self._spin(-3600, 3600, 0, " °", 0.5)
        self.rotation.valueChanged.connect(lambda v: self._set("rotation", v))
        vf.addRow("Rotation", self.rotation)
        self.transform_btn = QPushButton("Transform (Ctrl+T)")
        self.transform_btn.clicked.connect(lambda: win.enter_transform(self.clip))
        vf.addRow(self.transform_btn)
        reset = QPushButton("Reset to Default"); reset.clicked.connect(self._reset)
        vf.addRow(reset)
        self.stack.addWidget(vis)
        # audio page
        aud = QWidget(); af = QFormLayout(aud)
        self.aud_name = QLineEdit(); self.aud_name.editingFinished.connect(self._rename_clip)
        af.addRow("Name", self.aud_name)
        db_row = QHBoxLayout()
        minus = QPushButton("−"); minus.setFixedWidth(40)
        minus.clicked.connect(lambda: self.gain.setValue(self.gain.value() - 1))
        self.gain = self._spin(-60, 24, 0, " dB", 0.1)
        self.gain.valueChanged.connect(lambda v: self._set("gain_db", v))
        plus = QPushButton("+"); plus.setFixedWidth(40)
        plus.clicked.connect(lambda: self.gain.setValue(self.gain.value() + 1))
        db_row.addWidget(minus); db_row.addWidget(self.gain, 1); db_row.addWidget(plus)
        af.addRow("Volume", db_row)
        reset_a = QPushButton("Reset to Default"); reset_a.clicked.connect(self._reset)
        af.addRow(reset_a)
        self.stack.addWidget(aud)
    def _spin(self, lo, hi, val, suffix, step=0.5):
        s = ScrubSpinBox(step); s.setRange(lo, hi); s.setValue(val)
        s.setSuffix(suffix); s.setDecimals(1)
        s.setToolTip("Drag left/right to adjust · Shift faster · Ctrl finer")
        return s
    # show pages -------------------------------------------------------
    def show_blank(self):
        self.mode = None; self.clip = None; self.path = None
        self.stack.setCurrentIndex(0)
    def show_source(self, path):
        if not path:
            self.show_blank(); return
        self.mode = "source"; self.path = path; self.clip = None
        self._syncing = True
        self.src_name.setText(self.win.project.source_display(path))
        info = self.win.probe_cache(path)
        self.src_info.setText(
            f"{Path(path).name}\n{info.get('width',0)}×{info.get('height',0)}"
            f" · {info.get('duration',0):.1f}s")
        self._syncing = False
        self.stack.setCurrentIndex(1)
    def show_clip(self, clip):
        if not clip:
            self.show_blank(); return
        self.clip = clip; self.path = None
        self.mode = "audio" if clip.kind == "audio" else "visual"
        self.stack.setCurrentIndex(3 if clip.kind == "audio" else 2)
        self.sync_fields()
    def sync_fields(self):
        if not self.clip:
            return
        c = self.clip; self._syncing = True
        if c.kind == "audio":
            self.aud_name.setText(c.name); self.gain.setValue(c.gain_db)
        else:
            self.vis_name.setText(c.name)
            self.opacity.setValue(c.opacity)
            self.scale_x.setValue(c.scale_x); self.scale_y.setValue(c.scale_y)
            self.rotation.setValue(c.rotation)
        self._syncing = False
    # edits ------------------------------------------------------------
    def _rename_source(self):
        if self.path and not self._syncing:
            self.win.project.rename_source(self.path, self.src_name.text())
            self.win.refresh(); self.win.source_preview.show_source(self.path)
    def _replace(self):
        if not self.path:
            return
        f, _ = QFileDialog.getOpenFileName(
            self, "Replace Footage", str(Path(self.path).parent),
            "Media (*.mp4 *.mkv *.mov *.webm *.png *.jpg *.jpeg *.webp "
            "*.mp3 *.wav *.m4a *.aac *.ogg *.flac)")
        if f and self.win.project.replace_source(self.path, f):
            self.win.status.setText(f"Replaced footage with {Path(f).name}")
            self.win.preview_source(f); self.win.refresh()
    def _open_folder(self):
        if not self.path:
            return
        folder = str(Path(self.path).parent)
        try:
            if sys.platform.startswith("win"):
                os.startfile(folder)
            else:
                popen_hidden(["xdg-open", folder])
        except Exception as ex:
            self.win.status.setText(f"Could not open folder: {ex}")
    def _rename_clip(self):
        if not self.clip or self._syncing:
            return
        edit = self.aud_name if self.clip.kind == "audio" else self.vis_name
        name = edit.text().strip()
        self.clip.display_name = "" if name == Path(self.clip.path).name else name
        self.win.timeline.update()
    def _set(self, field, value):
        if self.clip and not self._syncing:
            setattr(self.clip, field, float(value))
            self.win.preview.update_composite()
            if hasattr(self.win, "schedule_undo_point"):
                self.win.schedule_undo_point()
    def _set_scale(self, field, value):
        if not self.clip or self._syncing:
            return
        c = self.clip
        old = getattr(c, field)
        setattr(c, field, float(value))
        if self.ratio_lock.isChecked() and old:
            other = "scale_y" if field == "scale_x" else "scale_x"
            setattr(c, other, getattr(c, other) * float(value) / old)
            self.sync_fields()
        self.win.preview.update_composite(); self.win.preview.overlay.update()
        if hasattr(self.win, "schedule_undo_point"):
            self.win.schedule_undo_point()
    def _reset(self):
        if self.clip:
            self.clip.reset_transform(); self.sync_fields()
            self.win.preview.update_composite(); self.win.preview.overlay.update()


class ExportDialog(QDialog):
    def __init__(self, win):
        super().__init__(win); self.win = win; self.setWindowTitle("Export")
        f = QFormLayout(self)
        self.title = QLineEdit("output"); self.folder = QLineEdit(str(Path.home()))
        browse = QPushButton("Browse"); browse.clicked.connect(self.pick)
        row = QHBoxLayout(); row.addWidget(self.folder); row.addWidget(browse)
        self.w = QSpinBox(); self.w.setRange(16, 7680); self.w.setValue(win.project.width)
        self.h = QSpinBox(); self.h.setRange(16, 7680); self.h.setValue(win.project.height)
        self.fps = QSpinBox(); self.fps.setRange(1, 120); self.fps.setValue(win.project.fps)
        self.crf = QSpinBox(); self.crf.setRange(0, 51); self.crf.setValue(17)
        self.thumb = QLineEdit(); self.thumb.setPlaceholderText("Thumbnail text (optional)")
        self.thumb_dur = QComboBox(); self.thumb_dur.addItems(["0", "0.1", "0.5", "1.0"])
        self.info = QLabel(f"MP4 H.264 · duration {win.project.duration:.1f}s")
        f.addRow("Title", self.title); f.addRow("Save to", row)
        f.addRow("Width", self.w); f.addRow("Height", self.h)
        f.addRow("FPS", self.fps); f.addRow("Quality CRF", self.crf)
        f.addRow("Thumbnail text", self.thumb)
        f.addRow("Thumbnail at beginning (s)", self.thumb_dur)
        f.addRow(self.info)
        ok = QPushButton("Export"); ok.setObjectName("primary"); ok.clicked.connect(self.accept)
        f.addRow(ok)
    def pick(self):
        d = QFileDialog.getExistingDirectory(self, "Save to", self.folder.text())
        if d:
            self.folder.setText(d)


class Main(QMainWindow):
    sig_added = Signal(str, object, object, object)
    sig_thumb = Signal(str, str)
    sig_status = Signal(str)
    sig_frame = Signal(str, str, float)
    sig_wave = Signal(str, object)

    def __init__(self):
        super().__init__()
        self.setWindowTitle(APP_NAME + " Horizontal")
        self.project = Project(APP_NAME, DEF_W, DEF_H); self.playing = False
        self.setStyleSheet(CSS); self.setAcceptDrops(True)
        icon = ROOT / "assets" / "app-icon.png"
        if icon.is_file():
            self.setWindowIcon(QIcon(str(icon)))
        self.sig_added.connect(self._added)
        self.sig_thumb.connect(self._thumb_ready)
        self.sig_status.connect(lambda m: self.status.setText(m))
        self.sig_frame.connect(self._frame_ready)
        self.sig_wave.connect(self._wave_ready)
        self._thumb_callbacks = {}; self._thumb_pix = {}
        self._wave_cache = {}; self._wave_pending = set()
        self._probe_cache = {}; self._frame_key = None
        self._mpv_clip_id = None; self._play_clock = None
        self._undo_stack = []; self._redo_stack = []; self._last_state = None
        central = QWidget(); self.setCentralWidget(central)
        root = QVBoxLayout(central)
        top = QHBoxLayout(); title = QLabel("🐾 " + APP_NAME); title.setObjectName("head")
        top.addWidget(title); top.addStretch()
        top.addWidget(QLabel("Canvas"))
        self.canvas_combo = QComboBox(); self.canvas_combo.setFocusPolicy(Qt.NoFocus)
        self.canvas_combo.addItems(["Horizontal 1920×1080",
                                    "Vertical 1080×1920",
                                    "Square 1080×1080"])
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
        self.tabs = QTabWidget(); self.lists = {}
        for key, label in (("video", "Videos"), ("image", "Images"), ("audio", "Music")):
            lst = SourceList(self); self.lists[key] = lst; self.tabs.addTab(lst, label)
        tmpl = QLabel("Templates — discuss later"); tmpl.setAlignment(Qt.AlignCenter)
        tmpl.setAcceptDrops(True)
        self.tabs.addTab(tmpl, "Templates")
        lib = QTabWidget(); self.lib_lists = {}
        for label in ("PNGtuber", "Image", "Music"):
            lst = SourceList(self); self.lib_lists[label] = lst; lib.addTab(lst, label)
        self.tabs.addTab(lib, "Library")
        self.tabs.setAcceptDrops(True)
        src_panel = QWidget(); src_box = QVBoxLayout(src_panel)
        src_box.addWidget(QLabel("Sources / Footage"))
        src_box.addWidget(self.tabs, 1)
        imp = QPushButton("Import"); imp.clicked.connect(self.import_dialog)
        src_box.addWidget(imp)
        thumb_row = QHBoxLayout()
        thumb_row.addWidget(QLabel("Thumbnail size"))
        self.thumb_slider = QSlider(Qt.Horizontal)
        self.thumb_slider.setRange(56, 200); self.thumb_slider.setValue(110)
        self.thumb_slider.valueChanged.connect(self.set_thumb_size)
        thumb_row.addWidget(self.thumb_slider, 1)
        src_box.addLayout(thumb_row)
        upper.addWidget(src_panel)

        prop_split = QSplitter(Qt.Vertical)
        self.source_preview = SourcePreview(self)
        prop_upper = QFrame(); prop_upper.setObjectName("panel")
        pu = QVBoxLayout(prop_upper); pu.addWidget(self.source_preview)
        prop_lower = QFrame(); prop_lower.setObjectName("panel")
        pl = QVBoxLayout(prop_lower)
        self.properties = PropertiesPanel(self); pl.addWidget(self.properties)
        prop_split.addWidget(prop_upper); prop_split.addWidget(prop_lower)
        prop_split.setSizes([320, 320])
        upper.addWidget(prop_split)

        prev_panel = QWidget(); prev_box = QVBoxLayout(prev_panel)
        prev_box.addWidget(QLabel("Preview"))
        self.preview = PreviewPanel(self)
        prev_box.addWidget(self.preview, 1)
        self.seek = QSlider(Qt.Horizontal); self.seek.setRange(0, 1000)
        self.seek.sliderMoved.connect(
            lambda v: self.set_playhead(v / 1000 * max(self.project.duration, 1)))
        prev_box.addWidget(self.seek)
        ctr = QHBoxLayout()
        self.play_btn = QPushButton("▶ Play"); self.play_btn.setObjectName("primary")
        self.play_btn.clicked.connect(self.toggle_play)
        restart = QPushButton("⟲ Restart"); restart.clicked.connect(lambda: self.set_playhead(0))
        self.time_label = QLabel("00:00.00")
        self.volume = QSlider(Qt.Horizontal); self.volume.setRange(0, 100)
        self.volume.setValue(80); self.volume.setFixedWidth(90)
        self.volume.valueChanged.connect(lambda _v: self._apply_volume())
        ctr.addWidget(restart); ctr.addWidget(self.play_btn); ctr.addWidget(self.time_label)
        self.preview_zoom = QComboBox(); self.preview_zoom.setFocusPolicy(Qt.NoFocus)
        self.preview_zoom.addItems(["Fit", "25%", "50%", "75%", "100%",
                                    "150%", "200%"])
        self.preview_zoom.setToolTip("Preview zoom (view only)")
        self.preview_zoom.currentTextChanged.connect(self._preview_zoom)
        ctr.addWidget(QLabel("Zoom")); ctr.addWidget(self.preview_zoom)
        self.backing_combo = QComboBox(); self.backing_combo.setFocusPolicy(Qt.NoFocus)
        self.backing_combo.addItems(["Black", "Grey", "White", "Grid"])
        self.backing_combo.setToolTip("Canvas backing colour")
        self.backing_combo.currentTextChanged.connect(self._backing_changed)
        ctr.addWidget(QLabel("Backing")); ctr.addWidget(self.backing_combo)
        ctr.addWidget(QLabel("🔊")); ctr.addWidget(self.volume)
        prev_box.addLayout(ctr)
        upper.addWidget(prev_panel)
        upper.setSizes([520, 340, 560])
        upper.setChildrenCollapsible(False)

        self.timeline = Timeline(self)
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
        timeline_panel = QWidget(); tp = QVBoxLayout(timeline_panel)
        tp.setContentsMargins(0, 0, 0, 0)
        zoom_row = QHBoxLayout(); zoom_row.addStretch()
        zoom_row.addWidget(QLabel("Zoom"))
        self.zoom_slider = QSlider(Qt.Horizontal)
        self.zoom_slider.setRange(6, 120); self.zoom_slider.setValue(28)
        self.zoom_slider.setFixedWidth(140)
        self.zoom_slider.valueChanged.connect(
            lambda v: (setattr(self.timeline, "px", float(v)), self.timeline.update()))
        zoom_row.addWidget(self.zoom_slider)
        tp.addLayout(zoom_row)
        tl_row = QHBoxLayout(); tl_row.setSpacing(0)
        tl_row.addWidget(tool_bar); tl_row.addWidget(self.timeline, 1)
        self.tl_vscroll = QScrollBar(Qt.Vertical)
        self.tl_vscroll.setRange(0, 200)
        self.tl_vscroll.valueChanged.connect(
            lambda v: (setattr(self.timeline, "y_scroll", v), self.timeline.update()))
        tl_row.addWidget(self.tl_vscroll)
        tp.addLayout(tl_row, 1)
        self.tl_scroll = QScrollBar(Qt.Horizontal)
        self.tl_scroll.setRange(0, 600); self.tl_scroll.setPageStep(30)
        self.tl_scroll.valueChanged.connect(self._tl_scroll_changed)
        tp.addWidget(self.tl_scroll)

        main_split = QSplitter(Qt.Vertical)
        main_split.addWidget(upper); main_split.addWidget(timeline_panel)
        main_split.setSizes([560, 340]); main_split.setChildrenCollapsible(False)
        root.addWidget(main_split, 1)
        self.status = QLabel(
            "Drag videos/images/music in — correct tab. Drag a thumbnail onto the timeline.")
        root.addWidget(self.status)
        self.timer = QTimer(self); self.timer.setInterval(33)
        self.timer.timeout.connect(self.tick)
        for seq, fn in (("Ctrl+S", self.save_project), ("Ctrl+E", self.export),
                        ("Ctrl+O", self.open_project)):
            QShortcut(QKeySequence(seq), self, fn)
        self.resize(1500, 900)
        self.scan_library(); self.refresh()
    # --- caches -------------------------------------------------------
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
            self.sig_thumb.emit(str(path), str(out) if out.is_file() else "")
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
            self.timeline.update()
    def clip_thumb_pixmap(self, clip):
        """First-frame thumbnail for timeline clip start."""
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
        if clip.path in self._wave_cache:
            return self._wave_cache[clip.path]
        if clip.path not in self._wave_pending:
            self._wave_pending.add(clip.path)
            def work():
                peaks = waveform_peaks(clip.path)
                self.sig_wave.emit(clip.path, peaks)
            threading.Thread(target=work, daemon=True).start()
        return []
    def _wave_ready(self, path, peaks):
        self._wave_cache[path] = peaks; self._wave_pending.discard(path)
        self.timeline.update()
    def _make_item(self, path):
        it = QListWidgetItem(self.project.source_display(path))
        it.setData(Qt.UserRole, str(path))
        it.setTextAlignment(Qt.AlignHCenter)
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
            k = self.project.add_source(p)
            if k:
                added.append((Path(p).name, k))
        if added:
            name, k = added[-1]
            tab = {"video": "Videos", "image": "Images", "audio": "Music"}[k]
            self.status.setText(f"Imported {name} → {tab} tab")
            self.tabs.setCurrentIndex({"video": 0, "image": 1, "audio": 2}[k])
        self.refresh()
    def preview_source(self, path):
        self.source_preview.show_source(path)
        self.properties.show_source(path)
    def show_clip_properties(self, clip):
        self.properties.show_clip(clip)
    def ratio_locked(self):
        return self.properties.ratio_lock.isChecked()
    def sync_property_fields(self):
        self.properties.sync_fields()
    def add_to_timeline(self, path, start=None, track_id=None):
        if not path:
            return
        self.project.add_source(path)
        self.status.setText(f"Adding {Path(path).name}…")
        def work():
            info = probe(path)
            self._probe_cache[str(path)] = info
            self.sig_added.emit(str(path), start, track_id, info)
        threading.Thread(target=work, daemon=True).start()
    def _added(self, path, start, track_id, info):
        made = self.project.add_clip(path, start, track_id, info)
        if made:
            self.timeline.select(made[0])
            self.status.setText(f"Added {Path(path).name} to timeline")
        self.refresh()
    def dragEnterEvent(self, e):
        accept_drop(e)
    def dragMoveEvent(self, e):
        accept_drop(e)
    def dropEvent(self, e):
        paths = paths_from_mime(e.mimeData())
        if paths:
            self.import_paths(paths); e.acceptProposedAction()
    # --- transform ----------------------------------------------------
    def enter_transform(self, clip=None):
        if clip is None:
            clip = self.timeline.selected
            if not clip or clip.kind == "audio":
                clip = self.project.top_visual_at(self.project.playhead)
        if not clip or clip.kind == "audio":
            self.status.setText("Select a video/image layer to transform")
            return False
        tr = self.project.track(clip.track)
        if tr and tr.locked:
            self.status.setText(f"{tr.id} is locked"); return False
        if tr and not tr.visible:
            self.status.setText(f"{tr.id} is hidden"); return False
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
        self.status.setText("Transform: drag handles · Shift free · Alt centre "
                            "· Enter/Space exit")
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
        self.status.setText("Transform applied" if commit else "Transform cancelled")
        return True
    # --- timeline scroll / tools / keys -------------------------------
    def sync_timeline_scroll(self):
        self.tl_scroll.blockSignals(True)
        self.tl_scroll.setValue(int(self.timeline.scroll))
        self.tl_vscroll.blockSignals(True)
        self.tl_vscroll.setValue(int(self.timeline.y_scroll))
        self.tl_vscroll.blockSignals(False)
        self.tl_scroll.blockSignals(False)
    def _tl_scroll_changed(self, v):
        self.timeline.scroll = float(v); self.timeline.update()
    def set_tool(self, t):
        self.timeline.tool = t
        self.tool_select.setChecked(t == "select")
        self.tool_cut.setChecked(t == "cut")
        if hasattr(self, "tool_ripple"):
            self.tool_ripple.setChecked(t == "ripple")
    # --- canvas / preview view ----------------------------------------
    def _canvas_changed(self, idx):
        sizes = [(1920, 1080), (1080, 1920), (1080, 1080)]
        w, h = sizes[idx]
        self.project.set_canvas(w, h)
        self.preview.pan = QPointF(0, 0)
        self.preview.update_composite(); self.preview.overlay.update()
        self.status.setText(f"Canvas {w}×{h} — review clip framing")
    def _preview_zoom(self, text):
        self.preview.set_zoom(None if text == "Fit"
                              else int(text.rstrip("%")) / 100.0)
    def _backing_changed(self, text):
        self.preview.backing = text
        self.project.background = {"Black": "#000000", "Grey": "#808080",
                                   "White": "#FFFFFF",
                                   "Grid": "#000000"}[text]
        self.preview.update()
    def reset_tracks(self):
        for tr in self.project.tracks:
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
            if e.key() in (Qt.Key_Left, Qt.Key_Right, Qt.Key_Up, Qt.Key_Down):
                step = 10 if e.modifiers() & Qt.ShiftModifier else 1
                c = self.preview.overlay.clip
                if e.key() == Qt.Key_Left: c.pos_x -= step
                if e.key() == Qt.Key_Right: c.pos_x += step
                if e.key() == Qt.Key_Up: c.pos_y -= step
                if e.key() == Qt.Key_Down: c.pos_y += step
                self.preview.update_composite(); self.preview.overlay.update()
                return True
        if e.matches(QKeySequence.Undo):
            return self.undo_action() if not hasattr(self, "scene") or self.scene == 2 else False
        if e.matches(QKeySequence.Redo) or (e.key() == Qt.Key_Y and e.modifiers() & Qt.ControlModifier):
            return self.redo_action() if not hasattr(self, "scene") or self.scene == 2 else False
        step = 1.0 if e.modifiers() & Qt.ShiftModifier else 1.0 / max(self.project.fps, 1)
        if e.key() == Qt.Key_Left:
            self.set_playhead(self.project.playhead - step); return True
        if e.key() == Qt.Key_Right:
            self.set_playhead(self.project.playhead + step); return True
        if e.key() == Qt.Key_T and e.modifiers() & Qt.ControlModifier:
            self.enter_transform(); return True
        if e.matches(QKeySequence.Copy) and self.timeline.selected:
            self.timeline.clipboard = self.timeline.selected; return True
        if e.matches(QKeySequence.Paste) and self.timeline.clipboard:
            made = self.project.duplicate_group(
                self.timeline.clipboard, self.project.playhead)
            if made:
                self.timeline.select(made[0])
            self.refresh(); return True
        if e.key() == Qt.Key_K and e.modifiers() & Qt.ControlModifier:
            t = self.project.playhead
            if e.modifiers() & Qt.ShiftModifier or not self.timeline.selected:
                made = self.project.split_at(t)
            else:
                made = self.project.split_at(
                    t, group=self.timeline.selected.group)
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
                side = "start" if e.key() == Qt.Key_Q else "end"
                self.project.ripple_trim_to_playhead(
                    self.timeline.selected, side, self.project.playhead)
                self.refresh(); return True
            if e.key() in (Qt.Key_Plus, Qt.Key_Equal):
                self.timeline.px = min(120.0, self.timeline.px * 1.25)
                self.zoom_slider.setValue(int(self.timeline.px))
                self.timeline.update(); return True
            if e.key() == Qt.Key_Minus:
                self.timeline.px = max(6.0, self.timeline.px / 1.25)
                self.zoom_slider.setValue(int(self.timeline.px))
                self.timeline.update(); return True
        if e.key() in (Qt.Key_Delete, Qt.Key_Backspace) and self.timeline.selected:
            ripple = bool(e.modifiers() &
                          (Qt.ShiftModifier | Qt.AltModifier))
            ok = (self.project.ripple_delete_group(self.timeline.selected)
                  if ripple else
                  self.project.delete_group(self.timeline.selected))
            if ok:
                self.timeline.select(None)
            else:
                self.status.setText("Locked channel — cannot delete")
            self.refresh(); return True
        if e.key() == Qt.Key_Space:
            self.toggle_play(); return True
        return False
    def keyPressEvent(self, e):
        if not self.handle_key(e):
            super().keyPressEvent(e)
    # --- playback/preview ---------------------------------------------
    def set_playhead(self, t):
        self.project.playhead = max(0.0, t)
        view_w = max(self.timeline.width() - self.timeline.HEADER, 100)
        x = self.timeline.x_of(self.project.playhead)
        if x < self.timeline.HEADER or x > self.timeline.width():
            self.timeline.scroll = max(0.0, self.project.playhead - 1.0)
            self.sync_timeline_scroll()
        self.timeline.update(); self.update_preview()
        t = self.project.playhead
        self.time_label.setText(f"{int(t // 60):02d}:{t % 60:05.2f}")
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
                if tr and tr.muted:
                    vol = 0
                else:
                    vol = int(max(0, min(100, vol * (10 ** (aud[0].gain_db / 20.0)))))
        self.preview.mpv.set_volume(vol)
    def toggle_play(self):
        if self.preview.overlay.clip:
            self.exit_transform(commit=True)
        self.playing = not self.playing
        self.play_btn.setText("⏸ Pause" if self.playing else "▶ Play")
        if self.playing:
            self._play_clock = time.monotonic()
            self.timer.start()
            self.source_preview.mpv.pause()  # one audio stream at a time
            self._apply_volume()
            self.update_preview()
        else:
            self.timer.stop()
            self.preview.mpv.pause()
            self.preview.show_mpv = False
            self.update_preview()
    def tick(self):
        now = time.monotonic()
        dt = now - (self._play_clock or now); self._play_clock = now
        t = self.project.playhead + dt
        if t >= max(self.project.duration, 0.1):
            self.toggle_play(); self.set_playhead(0); return
        self.set_playhead(t)
    def update_preview(self):
        visuals = self.project.visuals_at(self.project.playhead)
        c = visuals[-1] if visuals else None
        if not c:
            self.preview.show_mpv = False; self.preview.mpv.pause()
            self._mpv_clip_id = None; self.preview.update_composite(); return
        src_t = c.source_in + self.project.playhead - c.start
        if c.kind == "video" and self.playing and not self.preview.overlay.clip:
            # libmpv only while playing (smooth); paused = exact composite
            if self._mpv_clip_id != c.id:
                if self.preview.mpv.load(c.path, src_t, paused=False):
                    self._mpv_clip_id = c.id; self.preview.show_mpv = True
                    self._apply_volume(); self.preview.update_composite()
                    return
                self._mpv_clip_id = None
            else:
                self.preview.show_mpv = True; self.preview.mpv.play()
                self.preview.update_composite(); return
        self.preview.show_mpv = False; self.preview.mpv.pause()
        for vc in visuals:
            if vc.kind == "image":
                pix = QPixmap(vc.path)
                if not pix.isNull():
                    self.preview.posters[vc.id] = pix
                continue
            vt = vc.source_in + self.project.playhead - vc.start
            key = (vc.id, vc.path, round(vt, 1))
            if getattr(self, "_poster_keys", {}).get(vc.id) == key:
                continue
            if not hasattr(self, "_poster_keys"):
                self._poster_keys = {}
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
                self.sig_frame.emit(str(out), vc.id, vt)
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
            for p in self.project.sources[k]:
                lst.addItem(self._make_item(p))
            if current:
                for i in range(lst.count()):
                    if lst.item(i).data(Qt.UserRole) == current:
                        lst.setCurrentRow(i); break
            lst.blockSignals(False)
        self.tl_scroll.setRange(0, int(max(self.project.duration + 30, 60)))
        total_h = self.timeline.RULER + sum(t.height for t in self.project.tracks)
        self.tl_vscroll.setRange(0, max(0, total_h - 240))
        self.timeline.update(); self.update_preview()
    def closeEvent(self, e):
        self.preview.mpv.close_player()
        self.source_preview.mpv.close_player()
        super().closeEvent(e)
    # --- project/export -----------------------------------------------
    def save_project(self):
        path, _ = QFileDialog.getSaveFileName(
            self, "Save Working File", str(Path.home() / f"{APP_NAME}.json"),
            "Working file (*.json)")
        if path:
            self.project.save(path); self.status.setText(f"Saved {path}")
    def open_project(self):
        path, _ = QFileDialog.getOpenFileName(
            self, "Open Working File", "", "Working file (*.json)")
        if path:
            self.exit_transform(commit=True)
            self.project = Project.load(path); self.timeline.selected = None
            sizes = [(1920, 1080), (1080, 1920), (1080, 1080)]
            if (self.project.width, self.project.height) in sizes:
                self.canvas_combo.blockSignals(True)
                self.canvas_combo.setCurrentIndex(
                    sizes.index((self.project.width, self.project.height)))
                self.canvas_combo.blockSignals(False)
            self.timeline.scroll = 0; self._mpv_clip_id = None; self.refresh()
    def export(self):
        if not self.project.clips:
            QMessageBox.information(self, "Export", "Timeline is empty."); return
        d = ExportDialog(self)
        if d.exec() != QDialog.Accepted:
            return
        self.project.width = d.w.value(); self.project.height = d.h.value()
        self.project.fps = d.fps.value()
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
                export_project(self.project, out, crf=d.crf.value(),
                               thumbnail_text=d.thumb.text().strip(),
                               thumbnail_seconds=float(d.thumb_dur.currentText()))
                msg = f"Exported {out}"
            except Exception as ex:
                msg = f"Export failed: {ex}"
            self.sig_status.emit(msg)
        threading.Thread(target=work, daemon=True).start()


def main():
    app = QApplication(sys.argv); app.setApplicationName(APP_NAME)
    w = Main(); w.show(); return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
