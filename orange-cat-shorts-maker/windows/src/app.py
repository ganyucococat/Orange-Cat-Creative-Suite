"""Orange Cat Shorts 0.04Stable - Windows portable (PySide6).
Flow mirrors Android 0.02: Select Files -> explorer -> queue -> per video
trim -> frame pick -> thumbnail editor (+templates) -> review -> render.
"""
from __future__ import annotations
import json, os, string, subprocess, sys, tempfile, threading
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import core
from core import Job, Layer, Queue, TemplateStore, UndoStack
import theme

from PySide6.QtCore import Qt, QUrl, QSize, QTimer, QRunnable, QThreadPool, QObject, Signal, QRectF, QPointF
from PySide6.QtGui import (QPixmap, QImage, QPainter, QColor, QPen, QFont, QIcon,
                           QShortcut, QKeySequence, QPolygonF, QPainterPath)
from PySide6.QtWidgets import *
from PySide6.QtMultimedia import QMediaPlayer, QAudioOutput
from PySide6.QtMultimediaWidgets import QVideoWidget

APP_DIR = Path(__file__).resolve().parent
FFMPEG = core.find_tool("ffmpeg", APP_DIR)
FFPROBE = core.find_tool("ffprobe", APP_DIR)
DATA = core.app_data_dir(APP_DIR)
TMP = Path(tempfile.mkdtemp(prefix="orangecat-shorts-"))
POOL = QThreadPool.globalInstance()

# ---------- thumbnails (async ffmpeg frame grab, cached) ----------
class _ThumbSignals(QObject):
    done = Signal(str, str)  # key, png path
class _ThumbJob(QRunnable):
    def __init__(self, key, src, t, dest, sig):
        super().__init__(); self.key, self.src, self.t, self.dest, self.sig = key, src, t, dest, sig
    def run(self):
        try:
            subprocess.run(core.extract_frame_cmd(FFMPEG, self.src, self.t, self.dest, 320),
                           capture_output=True, timeout=60)
        except Exception:
            pass
        self.sig.done.emit(self.key, str(self.dest))
class Thumbs(QObject):
    ready = Signal(str, QPixmap)
    def __init__(self):
        super().__init__(); self.cache = {}; self.pending = set()
        self.sig = _ThumbSignals(); self.sig.done.connect(self._done)
    def get(self, path, t=0.5):
        key = f"{path}@{t:.2f}"
        if key in self.cache: return self.cache[key]
        if key not in self.pending:
            self.pending.add(key)
            dest = TMP / (f"thumb{abs(hash(key))}.png")
            POOL.start(_ThumbJob(key, path, t, dest, self.sig))
        return None
    def _done(self, key, dest):
        self.pending.discard(key)
        pm = QPixmap(dest)
        if not pm.isNull():
            self.cache[key] = pm; self.ready.emit(key, pm)
THUMBS = None  # created after QApplication

def btn(text, primary=False, tip=""):
    b = QPushButton(text)
    if primary: b.setObjectName("primary")
    if tip: b.setToolTip(tip)
    return b

# ---------- video player ----------
class Player(QWidget):
    position_changed = Signal(float)
    stopped_at = Signal(float)   # pause / scrub end -> auto-pick hook
    def __init__(self, parent=None):
        super().__init__(parent)
        self.range_lo, self.range_hi = 0.0, None
        self.video = QVideoWidget(); self.video.setMinimumHeight(260)
        self.player = QMediaPlayer(self); self.audio = QAudioOutput(self)
        self.player.setAudioOutput(self.audio); self.player.setVideoOutput(self.video)
        self.slider = QSlider(Qt.Orientation.Horizontal); self.slider.setRange(0, 10000)
        self.time_lbl = QLabel("0:00.00 / 0:00.00")
        self.play_btn = btn("▶ Play", primary=True)
        row = QHBoxLayout()
        self.b_start, self.b_back, self.b_fwd, self.b_end = btn("⏮ Start"), btn("−5s"), btn("+5s"), btn("End ⏭")
        for w in (self.b_start, self.b_back, self.play_btn, self.b_fwd, self.b_end, self.time_lbl):
            row.addWidget(w)
        lay = QVBoxLayout(self); lay.addWidget(self.video, 1); lay.addWidget(self.slider); lay.addLayout(row)
        self.play_btn.clicked.connect(self.toggle)
        self.b_start.clicked.connect(lambda: self.seek(self.range_lo))
        self.b_end.clicked.connect(lambda: self.seek((self.range_hi or self.duration()) - 0.05))
        self.b_back.clicked.connect(lambda: self.seek(self.position() - 5))
        self.b_fwd.clicked.connect(lambda: self.seek(self.position() + 5))
        self.player.positionChanged.connect(self._on_pos)
        self.player.playbackStateChanged.connect(
            lambda s: self.play_btn.setText("⏸ Pause" if s == QMediaPlayer.PlaybackState.PlayingState else "▶ Play"))
        self._scrubbing = False
        self.slider.sliderPressed.connect(lambda: setattr(self, "_scrubbing", True))
        self.slider.sliderReleased.connect(self._scrub_done)
        self.slider.valueChanged.connect(self._slider_moved)
    def load(self, path, lo=0.0, hi=None, autoplay=False):
        self.range_lo, self.range_hi = lo, hi
        self.player.setSource(QUrl.fromLocalFile(str(path)))
        QTimer.singleShot(60, lambda: self.seek(lo))
        if autoplay: QTimer.singleShot(120, self.player.play)
    def duration(self): return self.player.duration() / 1000.0
    def position(self): return self.player.position() / 1000.0
    def clamp(self, t):
        hi = self.range_hi if self.range_hi is not None else (self.duration() or t)
        return min(max(t, self.range_lo), max(self.range_lo, hi - 0.02))
    def seek(self, t): self.player.setPosition(int(self.clamp(t) * 1000))
    def toggle(self):
        if self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
            self.player.pause(); self.stopped_at.emit(self.position())
        else:
            if self.range_hi and self.position() >= self.range_hi - 0.05: self.seek(self.range_lo)
            self.player.play()
    def pause(self):
        if self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
            self.player.pause(); self.stopped_at.emit(self.position())
    def _on_pos(self, ms):
        t = ms / 1000.0
        if self.range_hi is not None and t >= self.range_hi:
            self.player.pause(); self.seek(self.range_hi - 0.05); self.stopped_at.emit(self.position()); return
        if not self._scrubbing and self.duration():
            self.slider.blockSignals(True)
            self.slider.setValue(int(10000 * t / self.duration())); self.slider.blockSignals(False)
        self.time_lbl.setText(f"{core.fmt_time(t)} / {core.fmt_time(self.duration())}")
        self.position_changed.emit(t)
    def _slider_moved(self, v):
        if self._scrubbing and self.duration():
            self.seek(self.duration() * v / 10000.0)
    def _scrub_done(self):
        self._scrubbing = False; self.stopped_at.emit(self.position())

class PreviewDialog(QDialog):
    def __init__(self, path, lo=0.0, hi=None, parent=None):
        super().__init__(parent); self.setWindowTitle(Path(path).name); self.resize(900, 620)
        self.player = Player(); self.player.load(path, lo, hi, autoplay=True)
        ok = btn("OK", primary=True); ok.clicked.connect(self.accept)
        lay = QVBoxLayout(self); lay.addWidget(QLabel(Path(path).name)); lay.addWidget(self.player, 1); lay.addWidget(ok)
    def done(self, r): self.player.pause(); self.player.player.stop(); super().done(r)

# ---------- layer painting (canvas + export share this) ----------
def draw_layer(p: QPainter, lay: Layer, W: float, H: float, base_pix=None, img_cache=None):
    if not lay.visible: return
    r = QRectF(lay.x * W, lay.y * H, lay.w * W, lay.h * H)
    p.save(); p.setOpacity(max(0.0, min(1.0, lay.opacity)))
    if lay.kind in ("base", "image"):
        pix = base_pix if lay.kind == "base" else (img_cache or {}).get(lay.image_path)
        if pix is None and lay.image_path and Path(lay.image_path).is_file():
            pix = QPixmap(lay.image_path)
            if img_cache is not None: img_cache[lay.image_path] = pix
        if pix and not pix.isNull():
            if lay.kind == "base":  # cover whole canvas
                p.drawPixmap(QRectF(0, 0, W, H), pix, QRectF(pix.rect()))
            else:
                p.drawPixmap(r, pix, QRectF(pix.rect()))
        p.restore(); return
    def shape_path(rect):
        path = QPainterPath(); x, y, w, h = rect.x(), rect.y(), rect.width(), rect.height()
        if lay.shape == "circle": path.addEllipse(rect)
        elif lay.shape == "arrow":
            pts = [(x, y+h*0.35), (x+w*0.62, y+h*0.35), (x+w*0.62, y+h*0.08), (x+w, y+h*0.5),
                   (x+w*0.62, y+h*0.92), (x+w*0.62, y+h*0.65), (x, y+h*0.65)]
            path.addPolygon(QPolygonF([QPointF(a, b) for a, b in pts])); path.closeSubpath()
        elif lay.shape in ("curve_left", "curve_right"):
            s = 1 if lay.shape == "curve_right" else -1
            cx = x + w/2
            path.moveTo(cx - s*w*0.42, y + h*0.95)
            path.cubicTo(cx - s*w*0.42, y + h*0.35, cx + s*w*0.05, y + h*0.30, cx + s*w*0.30, y + h*0.22)
            path.lineTo(cx + s*w*0.18, y + h*0.02); path.lineTo(cx + s*w*0.48, y + h*0.16)
            path.lineTo(cx + s*w*0.30, y + h*0.44); path.lineTo(cx + s*w*0.24, y + h*0.30)
            path.cubicTo(cx - s*w*0.02, y + h*0.42, cx - s*w*0.16, y + h*0.55, cx - s*w*0.16, y + h*0.95)
            path.closeSubpath()
        else: path.addRect(rect)
        return path
    if lay.kind == "solid":
        path = shape_path(r)
        if lay.shadow:
            p.save(); p.translate(H*0.008, H*0.008); p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(0, 0, 0, 140)); p.drawPath(path); p.restore()
        if lay.glow_width > 0:
            for i in range(3, 0, -1):
                p.setPen(QPen(QColor(lay.glow_color), lay.glow_width * H/1080 * i/2))
                p.setBrush(Qt.BrushStyle.NoBrush); p.drawPath(path)
        p.setBrush(QColor(lay.color))
        if lay.outline_width > 0: p.setPen(QPen(QColor(lay.outline_color), lay.outline_width * H/1080))
        else: p.setPen(Qt.PenStyle.NoPen)
        p.drawPath(path); p.restore(); return
    if lay.kind == "text":
        font = QFont(lay.font); font.setPixelSize(max(8, int(lay.font_size * H)))
        font.setBold(lay.bold); font.setItalic(lay.italic); p.setFont(font)
        flags = Qt.AlignmentFlag.AlignCenter | Qt.TextFlag.TextWordWrap
        if lay.shadow:
            p.setPen(QColor(0, 0, 0, 160)); p.drawText(r.translated(H*0.006, H*0.006), flags, lay.text)
        if lay.glow_width > 0:
            p.setPen(QColor(lay.glow_color))
            d = lay.glow_width * H/1080
            for dx, dy in ((-d,0),(d,0),(0,-d),(0,d),(-d,-d),(d,d),(-d,d),(d,-d)):
                p.drawText(r.translated(dx, dy), flags, lay.text)
        if lay.outline_width > 0:
            p.setPen(QColor(lay.outline_color))
            d = max(1.0, lay.outline_width * H/1080)
            for dx in (-d, 0, d):
                for dy in (-d, 0, d):
                    if dx or dy: p.drawText(r.translated(dx, dy), flags, lay.text)
        p.setPen(QColor(lay.color)); p.drawText(r, flags, lay.text)
    p.restore()

def render_composite(job: Job, base_png: str, dest: str):
    W = job.width or 1920; H = job.height or 1080
    scale = min(1.0, 1920 / max(W, 1)); W, H = int(W*scale)//2*2, int(H*scale)//2*2
    img = QImage(W, H, QImage.Format.Format_RGB32); img.fill(QColor("#000000"))
    p = QPainter(img); p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setRenderHint(QPainter.RenderHint.TextAntialiasing)
    base = QPixmap(base_png)
    for lay in job.layers: draw_layer(p, lay, W, H, base_pix=base, img_cache={})
    p.end(); img.save(dest, "PNG"); return dest

# ---------- Explorer ----------
class Explorer(QWidget):
    def __init__(self, main):
        super().__init__(); self.main = main
        self.cwd = Path.home(); self.mode = "folder"  # folder|favourites
        self.sort_mode, self.sort_rev, self.grid = "date", True, True
        self.undo = UndoStack()
        self.favourites = main.settings.get("favourites", [])
        top = QHBoxLayout()
        self.back_btn = btn("← Back"); self.back_btn.clicked.connect(lambda: main.show_screen(0))
        self.crumb = QHBoxLayout(); self.crumb_w = QWidget(); self.crumb_w.setLayout(self.crumb)
        self.dots = btn("⋮"); self.dots.setToolTip("Add / remove favourite path")
        self.dots.clicked.connect(self.dots_menu)
        self.sort_combo = QComboBox(); self.sort_combo.addItems(["Sort: Date", "Sort: Name", "Sort: Size"])
        self.sort_combo.currentIndexChanged.connect(self._sort_changed)
        self.dir_btn = btn("↓"); self.dir_btn.clicked.connect(self._dir_toggle)
        self.view_btn = btn("☰ List"); self.view_btn.clicked.connect(self._view_toggle)
        self.count_lbl = QLabel("0 selected"); self.count_lbl.setObjectName("section")
        self.add_btn = btn("Add to Queue"); self.add_btn.clicked.connect(self.add_to_queue)
        self.next_btn = btn("Next →", primary=True); self.next_btn.clicked.connect(self.go_next)
        for w in (self.back_btn, self.crumb_w, self.dots, self.sort_combo, self.dir_btn,
                  self.view_btn, self.count_lbl, self.add_btn, self.next_btn):
            top.addWidget(w)
        top.setStretch(1, 1)
        self.sidebar = QVBoxLayout()
        home = Path.home()
        places = [("★ Favourites", None), ("Downloads", home/"Downloads"), ("Documents", home/"Documents"),
                  ("Images", home/"Pictures"), ("Audio", home/"Music"), ("Videos", home/"Videos"),
                  ("Home", home)]
        for label, path in places:
            b = btn(label); b.setObjectName("side")
            b.clicked.connect(lambda _=False, p=path: self.show_favourites() if p is None else self.goto(p))
            self.sidebar.addWidget(b)
        for d in self.drives():
            b = btn(f"Drive {d}"); b.setObjectName("side")
            b.clicked.connect(lambda _=False, p=Path(d): self.goto(p)); self.sidebar.addWidget(b)
        self.sidebar.addStretch(1)
        side_w = QWidget(); side_w.setLayout(self.sidebar); side_w.setFixedWidth(190)
        self.list = QListWidget(); self.list.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.list.setIconSize(QSize(180, 102)); self.list.itemDoubleClicked.connect(self._double)
        self.list.itemClicked.connect(self._clicked)
        self.list.itemChanged.connect(lambda _i: self._update_count())
        self.list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.list.customContextMenuRequested.connect(self._context)
        body = QHBoxLayout(); body.addWidget(side_w); body.addWidget(self.list, 1)
        lay = QVBoxLayout(self); lay.addLayout(top); lay.addLayout(body, 1)
        THUMBS.ready.connect(lambda _k, _pm: self._refresh_icons())
        QShortcut(QKeySequence("Ctrl+Z"), self, activated=self._undo)
    def drives(self):
        if sys.platform.startswith("win"):
            return [f"{c}:\\" for c in string.ascii_uppercase if Path(f"{c}:\\").exists()]
        return ["/"]
    def _sort_changed(self, i):
        self.sort_mode = ["date", "name", "size"][i]; self.refresh()
    def _dir_toggle(self):
        self.sort_rev = not self.sort_rev; self.dir_btn.setText("↓" if self.sort_rev else "↑"); self.refresh()
    def _view_toggle(self):
        self.grid = not self.grid; self.view_btn.setText("☰ List" if self.grid else "▦ Grid"); self.refresh()
    def goto(self, path):
        path = Path(path)
        if path.is_dir(): self.cwd, self.mode = path, "folder"; self.refresh()
        else: QMessageBox.information(self, "Orange Cat Shorts", f"Folder not found:\n{path}")
    def show_favourites(self): self.mode = "favourites"; self.refresh()
    def dots_menu(self):
        m = QMenu(self)
        if str(self.cwd) in self.favourites:
            m.addAction("Remove current folder from Favourites", lambda: self._fav_remove(str(self.cwd)))
        else:
            m.addAction("Add current folder to Favourites", lambda: self._fav_add(str(self.cwd)))
        m.exec(self.dots.mapToGlobal(self.dots.rect().bottomLeft()))
    def _fav_add(self, p):
        if p not in self.favourites: self.favourites.append(p); self.main.save_settings()
        if self.mode == "favourites": self.refresh()
    def _fav_remove(self, p):
        if p in self.favourites: self.favourites.remove(p); self.main.save_settings()
        self.refresh()
    def _context(self, pos):
        item = self.list.itemAt(pos)
        if not item: return
        m = QMenu(self); path = item.data(Qt.ItemDataRole.UserRole)
        if self.mode == "favourites":
            m.addAction("Open", lambda: self.goto(path))
            m.addAction("Remove from Favourites", lambda: self._fav_remove(path))
        elif Path(path).is_dir():
            m.addAction("Open", lambda: self.goto(path))
            m.addAction("Add to Favourites", lambda: self._fav_add(path))
        else:
            m.addAction("Preview", lambda: PreviewDialog(path, parent=self).exec())
            m.addAction("Add folder to Favourites", lambda: self._fav_add(str(Path(path).parent)))
        m.exec(self.list.mapToGlobal(pos))
    def refresh(self):
        # breadcrumb
        while self.crumb.count():
            w = self.crumb.takeAt(0).widget()
            if w: w.deleteLater()
        if self.mode == "favourites":
            self.crumb.addWidget(QLabel("★ Favourites")); self.crumb.addStretch(1)
        else:
            parts = list(reversed([self.cwd] + list(self.cwd.parents)))
            for i, part in enumerate(parts):
                b = btn(part.name or str(part)); b.setFlat(True)
                b.clicked.connect(lambda _=False, p=part: self.goto(p)); self.crumb.addWidget(b)
                if i < len(parts) - 1: self.crumb.addWidget(QLabel(">"))
            self.crumb.addStretch(1)
        self.list.clear()
        self.list.setViewMode(QListView.ViewMode.IconMode if self.grid else QListView.ViewMode.ListMode)
        self.list.setResizeMode(QListView.ResizeMode.Adjust)
        self.list.setSpacing(8); self.list.setWordWrap(True)
        if self.mode == "favourites":
            for p in self.favourites:
                it = QListWidgetItem(f"📁 {Path(p).name or p}\n{p}")
                it.setData(Qt.ItemDataRole.UserRole, p); self.list.addItem(it)
            self._update_count(); return
        try: entries = list(self.cwd.iterdir())
        except OSError as e:
            QMessageBox.warning(self, "Orange Cat Shorts", str(e)); return
        folders = [e for e in entries if e.is_dir() and not e.name.startswith(".")]
        videos = [e for e in entries if e.is_file() and core.is_video(e)]
        folders = core.sort_entries(folders, "name", False)
        videos = core.sort_entries(videos, self.sort_mode, self.sort_rev if self.sort_mode != "name" else not self.sort_rev)
        for f in folders:
            it = QListWidgetItem(f"📁 {f.name}"); it.setData(Qt.ItemDataRole.UserRole, str(f))
            it.setSizeHint(QSize(200, 140) if self.grid else QSize(400, 44)); self.list.addItem(it)
        import datetime
        for v in videos:
            st = v.stat()
            when = datetime.datetime.fromtimestamp(st.st_mtime).strftime("%Y-%m-%d %H:%M")
            label = f"{v.name}\n{core.human_size(st.st_size)} · {when}" if self.grid else \
                    f"{v.name}    {when}    {core.human_size(st.st_size)}"
            it = QListWidgetItem(label); it.setData(Qt.ItemDataRole.UserRole, str(v))
            it.setCheckState(Qt.CheckState.Unchecked)
            it.setSizeHint(QSize(200, 150) if self.grid else QSize(400, 64))
            pm = THUMBS.get(str(v))
            if pm: it.setIcon(QIcon(pm))
            self.list.addItem(it)
        self._update_count()
    def _refresh_icons(self):
        for i in range(self.list.count()):
            it = self.list.item(i); path = it.data(Qt.ItemDataRole.UserRole)
            if path and core.is_video(path) and it.icon().isNull():
                pm = THUMBS.cache.get(f"{path}@0.50")
                if pm: it.setIcon(QIcon(pm))
    def checked_paths(self):
        return [self.list.item(i).data(Qt.ItemDataRole.UserRole) for i in range(self.list.count())
                if self.list.item(i).checkState() == Qt.CheckState.Checked]
    def _update_count(self):
        n = len(self.checked_paths())
        self.count_lbl.setText(f"{n} selected" + (f" · Queue ({len(self.main.queue.jobs)})" if self.main.queue.jobs else ""))
    def _clicked(self, item):
        if self.mode == "favourites":
            self.goto(item.data(Qt.ItemDataRole.UserRole))
    def _double(self, item):
        path = item.data(Qt.ItemDataRole.UserRole)
        if self.mode == "favourites" or Path(path).is_dir(): self.goto(path)
        else: PreviewDialog(path, parent=self).exec()
    def add_to_queue(self):
        paths = self.checked_paths() or [i.data(Qt.ItemDataRole.UserRole) for i in self.list.selectedItems()
                                          if core.is_video(i.data(Qt.ItemDataRole.UserRole))]
        if not paths:
            QMessageBox.information(self, "Orange Cat Shorts", "Tick videos first, then Add to Queue."); return
        self.undo.push(self.checked_paths())
        self.main.queue.add(paths)
        for i in range(self.list.count()): self.list.item(i).setCheckState(Qt.CheckState.Unchecked)
        self._update_count()
        QMessageBox.information(self, "Orange Cat Shorts", f"Added {len(paths)} to Queue ({len(self.main.queue.jobs)} total).")
    def go_next(self):
        if not self.main.queue.jobs: self.add_to_queue()
        if self.main.queue.jobs: self.main.show_queue()
    def _undo(self):
        prev = self.undo.undo(self.checked_paths())
        if prev is None: return
        for i in range(self.list.count()):
            it = self.list.item(i)
            if core.is_video(it.data(Qt.ItemDataRole.UserRole)):
                it.setCheckState(Qt.CheckState.Checked if it.data(Qt.ItemDataRole.UserRole) in prev else Qt.CheckState.Unchecked)

# ---------- Queue ----------
class QueueScreen(QWidget):
    def __init__(self, main):
        super().__init__(); self.main = main; self.undo = UndoStack()
        title = QLabel("Queue"); title.setObjectName("title")
        self.list = QListWidget(); self.list.setIconSize(QSize(160, 90))
        self.list.setDragDropMode(QAbstractItemView.DragDropMode.InternalMove)
        self.list.setDefaultDropAction(Qt.DropAction.MoveAction)
        self.list.itemDoubleClicked.connect(lambda it: PreviewDialog(it.data(Qt.ItemDataRole.UserRole), parent=self).exec())
        self.list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.list.customContextMenuRequested.connect(self._context)
        self.list.model().rowsMoved.connect(self._moved)
        back = btn("← Back"); back.clicked.connect(lambda: main.show_screen(1))
        nxt = btn("Next →", primary=True); nxt.clicked.connect(main.start_processing)
        row = QHBoxLayout(); row.addWidget(back); row.addStretch(1); row.addWidget(nxt)
        lay = QVBoxLayout(self); lay.addWidget(title)
        lay.addWidget(QLabel("Drag to reorder (over multiple rows). Right-click to remove. Double-click to preview."))
        lay.addWidget(self.list, 1); lay.addLayout(row)
        THUMBS.ready.connect(lambda _k, _pm: self._icons())
        QShortcut(QKeySequence("Ctrl+Z"), self, activated=self._undo)
        QShortcut(QKeySequence("Delete"), self, activated=self._remove_selected)
    def refresh(self):
        self.title_n = len(self.main.queue.jobs)
        self.list.clear()
        for j in self.main.queue.jobs:
            it = QListWidgetItem(f"{Path(j.path).name}\n{j.path}")
            it.setData(Qt.ItemDataRole.UserRole, j.path); it.setSizeHint(QSize(600, 104))
            pm = THUMBS.get(j.path)
            if pm: it.setIcon(QIcon(pm))
            self.list.addItem(it)
    def _icons(self):
        for i in range(self.list.count()):
            it = self.list.item(i)
            if it.icon().isNull():
                pm = THUMBS.cache.get(f"{it.data(Qt.ItemDataRole.UserRole)}@0.50")
                if pm: it.setIcon(QIcon(pm))
    def _sync(self):
        self.main.queue.restore_order([self.list.item(i).data(Qt.ItemDataRole.UserRole)
                                       for i in range(self.list.count())])
    def _moved(self, *_a):
        self.undo.push(self.main.queue.snapshot()); self._sync()
    def _context(self, pos):
        it = self.list.itemAt(pos)
        if not it: return
        m = QMenu(self)
        m.addAction("Preview", lambda: PreviewDialog(it.data(Qt.ItemDataRole.UserRole), parent=self).exec())
        m.addAction("Remove from Queue", lambda: self._remove(self.list.row(it)))
        m.exec(self.list.mapToGlobal(pos))
    def _remove_selected(self):
        if self.list.currentRow() >= 0: self._remove(self.list.currentRow())
    def _remove(self, idx):
        self.undo.push([j.path for j in self.main.queue.jobs])
        self.main.queue.remove(idx); self.refresh()
    def _undo(self):
        prev = self.undo.undo(self.main.queue.snapshot())
        if prev is not None:
            # re-add removed jobs by path
            have = {j.path for j in self.main.queue.jobs}
            for p in prev:
                if p not in have: self.main.queue.jobs.append(Job(p))
            self.main.queue.restore_order(prev); self.refresh()

# ---------- Waveform / trim ----------
class Waveform(QWidget):
    markers_changed = Signal()
    seek_requested = Signal(float)
    def __init__(self):
        super().__init__(); self.setMinimumHeight(110)
        self.peaks, self.duration, self.start, self.end, self.playhead = [], 0, 0, 0, 0
        self.view_lo, self.view_hi = 0.0, 0.0; self._drag = None
    def set_job(self, duration, start, end):
        self.duration, self.start, self.end = duration, start, end
        self.view_lo, self.view_hi = 0.0, duration; self.update()
    def zoom(self, factor):
        span = (self.view_hi - self.view_lo) * factor
        span = min(max(span, 1.0), self.duration or span)
        c = self.playhead
        self.view_lo = max(0.0, min(c - span/2, (self.duration or span) - span))
        self.view_hi = self.view_lo + span; self.update()
    def _x(self, t): return (t - self.view_lo) / max(0.001, self.view_hi - self.view_lo) * self.width()
    def _t(self, x): return self.view_lo + x / max(1, self.width()) * (self.view_hi - self.view_lo)
    def paintEvent(self, _e):
        p = QPainter(self); W, H = self.width(), self.height()
        p.fillRect(0, 0, W, H, QColor(theme.PANEL))
        # trimmed-out shading
        p.fillRect(0, 0, int(self._x(self.start)), H, QColor(0, 0, 0, 120))
        p.fillRect(int(self._x(self.end)), 0, W, H, QColor(0, 0, 0, 120))
        if self.peaks:
            p.setPen(QPen(QColor(theme.ORANGE), 1))
            n = len(self.peaks)
            for i, pk in enumerate(self.peaks):
                t = self.duration * i / n
                if not (self.view_lo <= t <= self.view_hi): continue
                x = self._x(t); h = max(2, pk * (H - 16))
                p.drawLine(int(x), int((H-h)/2), int(x), int((H+h)/2))
        else:
            p.setPen(QColor(theme.SOFT)); p.drawText(10, H//2, "Waveform loading / no audio…")
        for t, col in ((self.start, "#2ECC71"), (self.end, "#E74C3C")):
            p.setPen(QPen(QColor(col), 4)); p.drawLine(int(self._x(t)), 0, int(self._x(t)), H)
        p.setPen(QPen(QColor("#FFFFFF"), 2)); p.drawLine(int(self._x(self.playhead)), 0, int(self._x(self.playhead)), H)
    def mousePressEvent(self, e):
        t = self._t(e.position().x())
        if abs(t - self.start) < (self.view_hi-self.view_lo)*0.02: self._drag = "start"
        elif abs(t - self.end) < (self.view_hi-self.view_lo)*0.02: self._drag = "end"
        else: self._drag = "seek"; self.seek_requested.emit(min(max(t, 0), self.duration))
    def mouseMoveEvent(self, e):
        if not self._drag: return
        t = min(max(self._t(e.position().x()), 0), self.duration)
        if self._drag == "start": self.start = min(t, self.end - 0.04)
        elif self._drag == "end": self.end = max(t, self.start + 0.04)
        else: self.seek_requested.emit(t); return
        self.update(); self.markers_changed.emit()
    def mouseReleaseEvent(self, _e): self._drag = None

class _WaveSignals(QObject): done = Signal(list)
class TrimScreen(QWidget):
    def __init__(self, main):
        super().__init__(); self.main = main; self.job = None; self.undo = UndoStack()
        self.title = QLabel("Trim"); self.title.setObjectName("title")
        self.player = Player(); self.wave = Waveform()
        self.info = QLabel(""); self.info.setObjectName("note")
        row = QHBoxLayout()
        self.b_restart = btn("↺ Restart"); self.b_snap_s = btn("Snap Start"); self.b_snap_e = btn("Snap End")
        self.b_zin = btn("Zoom +"); self.b_zout = btn("Zoom −")
        for b in (self.b_restart, self.b_snap_s, self.b_snap_e, self.b_zin, self.b_zout): row.addWidget(b)
        row.addStretch(1)
        back = btn("← Back"); back.clicked.connect(lambda: main.show_screen(2))
        nxt = btn("Next →", primary=True); nxt.clicked.connect(self.next_step)
        row.addWidget(back); row.addWidget(nxt)
        lay = QVBoxLayout(self); lay.addWidget(self.title); lay.addWidget(self.player, 1)
        lay.addWidget(self.wave); lay.addWidget(self.info); lay.addLayout(row)
        self.player.position_changed.connect(self._pos)
        self.wave.seek_requested.connect(self.player.seek)
        self.wave.markers_changed.connect(self._markers)
        self.b_restart.clicked.connect(lambda: self.player.seek(self.job.trim_start if self.job else 0))
        self.b_snap_s.clicked.connect(lambda: self._set_start(self.player.position()))
        self.b_snap_e.clicked.connect(lambda: self._set_end(self.player.position()))
        self.b_zin.clicked.connect(lambda: self.wave.zoom(0.5))
        self.b_zout.clicked.connect(lambda: self.wave.zoom(2.0))
        self.sig = _WaveSignals(); self.sig.done.connect(self._wave_done)
        for seq, fn in (("Space", self.player.toggle), ("Left", lambda: self.player.seek(self.player.position()-1)),
                        ("Right", lambda: self.player.seek(self.player.position()+1)),
                        ("Shift+Left", lambda: self.player.seek(self.player.position()-5)),
                        ("Shift+Right", lambda: self.player.seek(self.player.position()+5)),
                        ("[", lambda: self._set_start(self.player.position())),
                        ("]", lambda: self._set_end(self.player.position())),
                        ("Ctrl+Z", self._undo), ("Ctrl+Y", self._redo)):
            QShortcut(QKeySequence(seq), self, activated=fn)
    def load(self, job, idx, total):
        self.job = job; self.undo.reset()
        if not job.duration:
            info = core.probe(job.path, FFPROBE); job.duration, job.width, job.height, job.fps = \
                info["duration"], info["width"], info["height"], info["fps"]
        if job.trim_end <= job.trim_start: job.trim_end = job.duration
        self.title.setText(f"Trim — Video {idx+1} of {total}: {Path(job.path).name}")
        self.player.load(job.path, 0, None)
        self.wave.set_job(job.duration, job.trim_start, job.trim_end); self.wave.peaks = []
        self._info()
        path = job.path
        def work():
            self.sig.done.emit(core.waveform_peaks(FFMPEG, path))
        threading.Thread(target=work, daemon=True).start()
    def _wave_done(self, peaks): self.wave.peaks = peaks; self.wave.update()
    def _pos(self, t): self.wave.playhead = t; self.wave.update()
    def _info(self):
        j = self.job
        self.info.setText(f"Start {core.fmt_time(j.trim_start)} · End {core.fmt_time(j.effective_end())} · "
                          f"Length {core.fmt_time(j.effective_end()-j.trim_start)} · "
                          "Space play · ←/→ 1s · Shift+←/→ 5s · [ start · ] end · Ctrl+Z undo")
    def _push(self): self.undo.push((self.job.trim_start, self.job.trim_end))
    def _markers(self):
        self.job.trim_start, self.job.trim_end = self.wave.start, self.wave.end; self._info()
    def _set_start(self, t):
        self._push(); self.job.trim_start = min(max(0, t), self.job.effective_end()-0.04)
        self.wave.start = self.job.trim_start; self.wave.update(); self._info()
    def _set_end(self, t):
        self._push(); self.job.trim_end = max(min(self.job.duration, t), self.job.trim_start+0.04)
        self.wave.end = self.job.trim_end; self.wave.update(); self._info()
    def _undo(self):
        prev = self.undo.undo((self.job.trim_start, self.job.trim_end))
        if prev: self.job.trim_start, self.job.trim_end = prev; self.wave.start, self.wave.end = prev; self.wave.update(); self._info()
    def _redo(self):
        nxt = self.undo.redo((self.job.trim_start, self.job.trim_end))
        if nxt: self.job.trim_start, self.job.trim_end = nxt; self.wave.start, self.wave.end = nxt; self.wave.update(); self._info()
    def next_step(self):
        self.player.pause(); self.job.clamp_frame()
        if not (self.job.trim_start <= self.job.frame_time < self.job.effective_end()):
            self.job.frame_time = self.job.trim_start
        self.main.show_frame_pick()

class FramePickScreen(QWidget):
    def __init__(self, main):
        super().__init__(); self.main = main; self.job = None; self.undo = UndoStack()
        self.title = QLabel("Pick a frame"); self.title.setObjectName("title")
        self.player = Player()
        self.info = QLabel(""); self.info.setObjectName("note")
        back = btn("← Back"); back.clicked.connect(lambda: main.show_trim())
        skip = btn("Skip"); skip.clicked.connect(self.skip)
        nxt = btn("Next →", primary=True); nxt.clicked.connect(self.next_step)
        row = QHBoxLayout(); row.addWidget(back); row.addStretch(1); row.addWidget(skip); row.addWidget(nxt)
        lay = QVBoxLayout(self); lay.addWidget(self.title); lay.addWidget(self.player, 1)
        lay.addWidget(self.info); lay.addLayout(row)
        self.player.stopped_at.connect(self._stopped)
        self.player.position_changed.connect(lambda t: self._info(t))
        for seq, fn in (("Space", self.player.toggle),
                        ("Left", lambda: self.player.seek(self.player.position()-1)),
                        ("Right", lambda: self.player.seek(self.player.position()+1)),
                        ("Ctrl+Z", self._undo)):
            QShortcut(QKeySequence(seq), self, activated=fn)
    def load(self, job, idx, total):
        self.job = job; self.undo.reset(); job.clamp_frame()
        self.title.setText(f"Pick a frame — Video {idx+1} of {total}: {Path(job.path).name}")
        self.player.load(job.path, job.trim_start, job.effective_end())
        QTimer.singleShot(150, lambda: self.player.seek(job.frame_time))
        self._info(job.frame_time)
    def _info(self, t):
        self.info.setText(f"Frame at {core.fmt_time(t)} (trimmed range only "
                          f"{core.fmt_time(self.job.trim_start)} – {core.fmt_time(self.job.effective_end())}). "
                          "The frame it stops on is auto-picked.")
    def _stopped(self, t):
        self.undo.push(self.job.frame_time)
        self.job.frame_time = t; self.job.clamp_frame(); self._info(self.job.frame_time)
    def _undo(self):
        prev = self.undo.undo(self.job.frame_time)
        if prev is not None:
            self.job.frame_time = prev; self.player.seek(prev); self._info(prev)
    def skip(self):
        r = QMessageBox.warning(self, "Skip thumbnail?",
            "Skip the thumbnail for this video? It will be queued as trimmed video only.",
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No)
        if r != QMessageBox.StandardButton.Yes: return
        self.player.pause(); self.job.skipped = True; self.job.layers = []; self.job.thumb_png = ""
        self.main.advance_job()
    def next_step(self):
        self.player.pause(); self.job.skipped = False
        self.job.frame_time = self.player.position(); self.job.clamp_frame()
        base = TMP / f"base_{self.main.job_idx}.png"
        subprocess.run(core.extract_frame_cmd(FFMPEG, self.job.path, self.job.frame_time, base, 1920),
                       capture_output=True, timeout=60)
        self.main.base_png = str(base)
        if not self.job.layers or self.job.layers[0].kind != "base":
            self.job.layers = [Layer(kind="base", name="(Base Layer)", x=0, y=0, w=1, h=1)] + \
                              [l for l in self.job.layers if l.kind != "base"]
        self.main.show_editor()

# ---------- Thumbnail editor ----------
class Canvas(QWidget):
    changed = Signal(); selection_changed = Signal()
    def __init__(self, editor):
        super().__init__(); self.editor = editor; self.setMinimumSize(480, 300)
        self.img_cache = {}; self._drag = None; self._last = None
    def rect_fit(self):
        job = self.editor.job
        ar = (job.width or 16) / max(1, job.height or 9)
        w = min(self.width(), self.height() * ar); h = w / ar
        return QRectF((self.width()-w)/2, (self.height()-h)/2, w, h)
    def paintEvent(self, _e):
        p = QPainter(self); p.fillRect(self.rect(), QColor("#0E0A20"))
        r = self.rect_fit(); p.save(); p.translate(r.x(), r.y())
        p.setClipRect(QRectF(0, 0, r.width(), r.height()))
        base = QPixmap(self.editor.main.base_png) if self.editor.main.base_png else None
        for lay in self.editor.job.layers:
            draw_layer(p, lay, r.width(), r.height(), base_pix=base, img_cache=self.img_cache)
        sel = self.editor.selected()
        if sel and sel.kind != "base":
            sr = QRectF(sel.x*r.width(), sel.y*r.height(), sel.w*r.width(), sel.h*r.height())
            p.setPen(QPen(QColor(theme.ORANGE), 2, Qt.PenStyle.DashLine)); p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawRect(sr)
            p.setBrush(QColor(theme.ORANGE)); p.setPen(Qt.PenStyle.NoPen)
            for cx, cy in ((sr.x(), sr.y()), (sr.right(), sr.y()), (sr.x(), sr.bottom()), (sr.right(), sr.bottom())):
                p.drawRect(QRectF(cx-6, cy-6, 12, 12))
        p.restore()
    def _to_frac(self, pos):
        r = self.rect_fit()
        return ((pos.x()-r.x())/max(1, r.width()), (pos.y()-r.y())/max(1, r.height()))
    def mousePressEvent(self, e):
        fx, fy = self._to_frac(e.position()); job = self.editor.job
        sel = self.editor.selected()
        if sel and sel.kind != "base":
            for cx, cy in ((sel.x, sel.y), (sel.x+sel.w, sel.y), (sel.x, sel.y+sel.h), (sel.x+sel.w, sel.y+sel.h)):
                if abs(fx-cx) < 0.03 and abs(fy-cy) < 0.04:
                    self._drag = "scale"; self._last = (fx, fy); self.editor.push_undo(); return
        for i in range(len(job.layers)-1, 0, -1):
            lay = job.layers[i]
            if lay.visible and lay.x <= fx <= lay.x+lay.w and lay.y <= fy <= lay.y+lay.h:
                self.editor.select(i); self._drag = "move"; self._last = (fx, fy)
                self.editor.push_undo(); return
        self.editor.select(0)
    def mouseMoveEvent(self, e):
        if not self._drag: return
        fx, fy = self._to_frac(e.position()); dx, dy = fx-self._last[0], fy-self._last[1]
        sel = self.editor.selected()
        if not sel or sel.kind == "base": return
        if self._drag == "move": sel.x += dx; sel.y += dy
        else:
            sel.w = max(0.02, sel.w + dx); sel.h = max(0.02, sel.h + dy)
            if sel.kind == "text": sel.font_size = max(0.01, sel.h * 0.55)
        self._last = (fx, fy); self.update()
    def mouseReleaseEvent(self, _e):
        if self._drag: self.changed.emit()
        self._drag = None

class TemplateManageDialog(QDialog):
    def __init__(self, store, parent=None):
        super().__init__(parent); self.store = store; self.setWindowTitle("Manage Templates"); self.resize(420, 480)
        self.list = QListWidget(); self.refresh()
        row = QHBoxLayout()
        for label, fn in (("Rename", self.rename), ("Delete", self.delete), ("↑", lambda: self.move(-1)),
                          ("↓", lambda: self.move(1)), ("Sort A–Z", lambda: self.sort("az")),
                          ("Sort Newest", lambda: self.sort("newest"))):
            b = btn(label); b.clicked.connect(fn); row.addWidget(b)
        ok = btn("Done", primary=True); ok.clicked.connect(self.accept)
        lay = QVBoxLayout(self); lay.addWidget(self.list, 1); lay.addLayout(row); lay.addWidget(ok)
    def refresh(self, keep=None):
        self.list.clear(); self.list.addItems(self.store.names())
        if keep and keep in self.store.names(): self.list.setCurrentRow(self.store.names().index(keep))
    def current(self):
        it = self.list.currentItem(); return it.text() if it else None
    def rename(self):
        cur = self.current()
        if not cur: return
        name, ok = QInputDialog.getText(self, "Rename Template", "New name:", text=cur)
        if ok and name.strip(): self.refresh(self.store.rename(cur, name.strip()))
    def delete(self):
        cur = self.current()
        if cur and QMessageBox.question(self, "Delete Template", f"Delete '{cur}'?") == QMessageBox.StandardButton.Yes:
            self.store.delete(cur); self.refresh()
    def move(self, d):
        names = self.store.names(); cur = self.current()
        if not cur: return
        i = names.index(cur); j = i + d
        if 0 <= j < len(names):
            names[i], names[j] = names[j], names[i]; self.store.reorder(names); self.refresh(cur)
    def sort(self, mode): self.store.sort(mode); self.refresh(self.current())

class EditorScreen(QWidget):
    def __init__(self, main):
        super().__init__(); self.main = main; self.job = None; self.sel_idx = 0
        self.undo = UndoStack(); self.store = TemplateStore(DATA / "templates")
        self.title = QLabel("Thumbnail"); self.title.setObjectName("title")
        self.canvas = Canvas(self)
        # right panel
        right = QVBoxLayout()
        add_row = QHBoxLayout()
        for label, fn in (("+ Text", self.add_text), ("+ Image", self.add_image), ("+ Solid", self.add_solid)):
            b = btn(label); b.clicked.connect(fn); add_row.addWidget(b)
        right.addLayout(add_row)
        self.prop_text = QLineEdit(); self.prop_text.setPlaceholderText("Text")
        self.prop_text.textChanged.connect(lambda t: self._set("text", t))
        self.prop_shape = QComboBox(); self.prop_shape.addItems(
            ["rectangle", "circle", "arrow", "curve_left", "curve_right"])
        self.prop_shape.currentTextChanged.connect(lambda t: self._set("shape", t))
        self.prop_opacity = QSlider(Qt.Orientation.Horizontal); self.prop_opacity.setRange(0, 100)
        self.prop_opacity.valueChanged.connect(lambda v: self._set("opacity", v/100))
        self.prop_outline = QSlider(Qt.Orientation.Horizontal); self.prop_outline.setRange(0, 40)
        self.prop_outline.valueChanged.connect(lambda v: self._set("outline_width", float(v)))
        self.prop_glow = QSlider(Qt.Orientation.Horizontal); self.prop_glow.setRange(0, 40)
        self.prop_glow.valueChanged.connect(lambda v: self._set("glow_width", float(v)))
        self.prop_shadow = QCheckBox("Drop shadow")
        self.prop_shadow.toggled.connect(lambda v: self._set("shadow", v))
        self.prop_bold = QCheckBox("Bold"); self.prop_bold.toggled.connect(lambda v: self._set("bold", v))
        self.prop_italic = QCheckBox("Italic"); self.prop_italic.toggled.connect(lambda v: self._set("italic", v))
        self.colour_btn = btn("Colour"); self.colour_btn.clicked.connect(lambda: self._pick_colour("color"))
        self.outline_btn = btn("Outline colour"); self.outline_btn.clicked.connect(lambda: self._pick_colour("outline_color"))
        self.glow_btn = btn("Glow colour"); self.glow_btn.clicked.connect(lambda: self._pick_colour("glow_color"))
        for w in (QLabel("Properties"), self.prop_text, self.prop_shape,
                  QLabel("Opacity"), self.prop_opacity, QLabel("Outline"), self.prop_outline,
                  QLabel("Outer glow"), self.prop_glow, self.prop_shadow, self.prop_bold, self.prop_italic):
            right.addWidget(w)
        crow = QHBoxLayout()
        for b in (self.colour_btn, self.outline_btn, self.glow_btn): crow.addWidget(b)
        right.addLayout(crow)
        right.addWidget(QLabel("Layers (top = front)"))
        self.layers_list = QListWidget()
        self.layers_list.currentRowChanged.connect(self._layer_row)
        self.layers_list.itemChanged.connect(self._eye)
        right.addWidget(self.layers_list, 1)
        lrow = QHBoxLayout()
        for label, fn in (("↑ Front", lambda: self.move_layer(1)), ("↓ Back", lambda: self.move_layer(-1)),
                          ("Delete", self.delete_layer)):
            b = btn(label); b.clicked.connect(fn); lrow.addWidget(b)
        right.addLayout(lrow)
        # template window at bottom of right layers area
        right.addWidget(QLabel("Templates"))
        trow = QHBoxLayout()
        self.template_combo = QComboBox()
        apply_b = btn("Apply"); apply_b.clicked.connect(self.apply_template)
        cog = btn("⚙"); cog.setToolTip("Manage templates"); cog.clicked.connect(self.manage_templates)
        trow.addWidget(self.template_combo, 1); trow.addWidget(apply_b); trow.addWidget(cog)
        right.addLayout(trow)
        save_b = btn("Save Template"); save_b.clicked.connect(self.save_template)
        right.addWidget(save_b)
        right_w = QWidget(); right_w.setLayout(right); right_w.setFixedWidth(330)
        body = QHBoxLayout(); body.addWidget(self.canvas, 1); body.addWidget(right_w)
        back = btn("← Back"); back.clicked.connect(lambda: main.show_frame_pick())
        queue_b = btn("Queue →", primary=True); queue_b.clicked.connect(self.queue_job)
        brow = QHBoxLayout(); brow.addWidget(back); brow.addStretch(1); brow.addWidget(queue_b)
        lay = QVBoxLayout(self); lay.addWidget(self.title); lay.addLayout(body, 1); lay.addLayout(brow)
        QShortcut(QKeySequence("Ctrl+Z"), self, activated=self._undo)
        QShortcut(QKeySequence("Ctrl+Y"), self, activated=self._redo)
        QShortcut(QKeySequence("Delete"), self, activated=self.delete_layer)
    def load(self, job, idx, total):
        self.job = job; self.undo.reset(); self.sel_idx = 0; self.canvas.img_cache = {}
        self.title.setText(f"Thumbnail — Video {idx+1} of {total}: {Path(job.path).name}")
        self.refresh_templates(); self.refresh_layers(); self.canvas.update()
    def selected(self):
        if self.job and 0 <= self.sel_idx < len(self.job.layers): return self.job.layers[self.sel_idx]
        return None
    def select(self, i): self.sel_idx = i; self.refresh_layers()
    def push_undo(self):
        self.undo.push([l.to_dict() for l in self.job.layers])
    def _undo(self):
        prev = self.undo.undo([l.to_dict() for l in self.job.layers])
        if prev is not None:
            base = self.job.layers[0]
            self.job.layers = [base] + [Layer.from_dict(d) for d in prev if d.get("kind") != "base"]
            self.sel_idx = 0; self.refresh_layers(); self.canvas.update()
    def _redo(self):
        nxt = self.undo.redo([l.to_dict() for l in self.job.layers])
        if nxt is not None:
            base = self.job.layers[0]
            self.job.layers = [base] + [Layer.from_dict(d) for d in nxt if d.get("kind") != "base"]
            self.sel_idx = 0; self.refresh_layers(); self.canvas.update()
    def refresh_layers(self):
        self.layers_list.blockSignals(True); self.layers_list.clear()
        for i in range(len(self.job.layers)-1, -1, -1):
            lay = self.job.layers[i]
            it = QListWidgetItem(lay.name); it.setData(Qt.ItemDataRole.UserRole, i)
            it.setCheckState(Qt.CheckState.Checked if lay.visible else Qt.CheckState.Unchecked)
            self.layers_list.addItem(it)
            if i == self.sel_idx: self.layers_list.setCurrentItem(it)
        self.layers_list.blockSignals(False)
        sel = self.selected()
        if sel:
            for w, val in ((self.prop_text, sel.text),):
                w.blockSignals(True); w.setText(val); w.blockSignals(False)
            self.prop_shape.blockSignals(True); self.prop_shape.setCurrentText(sel.shape); self.prop_shape.blockSignals(False)
            for w, v in ((self.prop_opacity, int(sel.opacity*100)), (self.prop_outline, int(sel.outline_width)),
                         (self.prop_glow, int(sel.glow_width))):
                w.blockSignals(True); w.setValue(v); w.blockSignals(False)
            for w, v in ((self.prop_shadow, sel.shadow), (self.prop_bold, sel.bold), (self.prop_italic, sel.italic)):
                w.blockSignals(True); w.setChecked(v); w.blockSignals(False)
        self.canvas.update()
    def _layer_row(self, row):
        if row >= 0:
            self.sel_idx = self.layers_list.item(row).data(Qt.ItemDataRole.UserRole); self.canvas.update()
            self.refresh_layers()
    def _eye(self, item):
        i = item.data(Qt.ItemDataRole.UserRole)
        self.job.layers[i].visible = item.checkState() == Qt.CheckState.Checked
        self.canvas.update()
    def _set(self, field, value):
        sel = self.selected()
        if sel and sel.kind != "base":
            setattr(sel, field, value); self.canvas.update()
    def _pick_colour(self, field):
        sel = self.selected()
        if not sel or sel.kind == "base": return
        self.push_undo()
        c = QColorDialog.getColor(QColor(getattr(sel, field)), self)
        if c.isValid(): setattr(sel, field, c.name()); self.canvas.update()
    def add_text(self):
        self.push_undo()
        self.job.layers.append(Layer(kind="text", name="Text", text="Text", x=0.25, y=0.4, w=0.5, h=0.18,
                                     font_size=0.1, outline_width=6))
        self.sel_idx = len(self.job.layers)-1; self.refresh_layers()
    def add_solid(self):
        self.push_undo()
        self.job.layers.append(Layer(kind="solid", name="Solid", shape=self.prop_shape.currentText(),
                                     x=0.35, y=0.4, w=0.3, h=0.18, color=theme.ORANGE))
        self.sel_idx = len(self.job.layers)-1; self.refresh_layers()
    def add_image(self):
        path, _ = QFileDialog.getOpenFileName(self, "Add Image", str(Path.home()),
                                              "Images (*.png *.jpg *.jpeg *.webp *.bmp *.gif)")
        if not path: return
        self.push_undo()
        self.job.layers.append(Layer(kind="image", name=Path(path).name, image_path=path,
                                     x=0.3, y=0.3, w=0.4, h=0.4))
        self.sel_idx = len(self.job.layers)-1; self.refresh_layers()
    def move_layer(self, d):
        i = self.sel_idx; j = i + d
        if i <= 0 or not (1 <= j < len(self.job.layers)): return
        self.push_undo(); self.job.layers[i], self.job.layers[j] = self.job.layers[j], self.job.layers[i]
        self.sel_idx = j; self.refresh_layers()
    def delete_layer(self):
        if self.sel_idx <= 0: return  # base layer guarded
        self.push_undo(); self.job.layers.pop(self.sel_idx)
        self.sel_idx = max(0, self.sel_idx-1); self.refresh_layers()
    # templates
    def refresh_templates(self):
        cur = self.template_combo.currentText()
        self.template_combo.clear(); self.template_combo.addItems(self.store.names())
        if cur in self.store.names(): self.template_combo.setCurrentText(cur)
    def apply_template(self):
        name = self.template_combo.currentText()
        if not name: return
        self.push_undo()
        base = self.job.layers[0]
        self.job.layers = [base] + self.store.load(name)
        self.sel_idx = 0; self.refresh_layers()
    def save_template(self):
        name, ok = QInputDialog.getText(self, "Save Template",
            "Template name (always saved as new, never overwrites):")
        if not ok or not name.strip(): return
        actual = self.store.save(name.strip(), self.job.layers)
        self.refresh_templates(); self.template_combo.setCurrentText(actual)
        QMessageBox.information(self, "Orange Cat Shorts", f"Template saved as '{actual}'.")
    def manage_templates(self):
        TemplateManageDialog(self.store, self).exec(); self.refresh_templates()
    def queue_job(self):
        dest = TMP / f"composite_{self.main.job_idx}.png"
        render_composite(self.job, self.main.base_png, str(dest))
        self.job.thumb_png = str(dest)
        self.main.advance_job()

# ---------- Review + Render ----------
class ReviewScreen(QWidget):
    def __init__(self, main):
        super().__init__(); self.main = main
        title = QLabel("Review"); title.setObjectName("title")
        self.list = QListWidget(); self.list.setIconSize(QSize(192, 108))
        self.list.itemDoubleClicked.connect(self._preview)
        self.out_lbl = QLabel("")
        pick = btn("Output Folder…"); pick.clicked.connect(self.pick_out)
        back = btn("← Back"); back.clicked.connect(lambda: main.show_screen(2))
        render = btn("Render", primary=True); render.clicked.connect(main.start_render)
        row = QHBoxLayout(); row.addWidget(back); row.addWidget(pick); row.addWidget(self.out_lbl, 1); row.addWidget(render)
        lay = QVBoxLayout(self); lay.addWidget(title)
        lay.addWidget(QLabel("Double-click a video to preview its trimmed portion."))
        lay.addWidget(self.list, 1); lay.addLayout(row)
    def refresh(self):
        self.list.clear(); self.out_lbl.setText(str(self.main.output_dir))
        for j in self.main.queue.jobs:
            tag = "trim only (thumbnail skipped)" if j.skipped else "thumbnail first frame"
            it = QListWidgetItem(f"{Path(j.path).name}\n{core.fmt_time(j.trim_start)} – "
                                 f"{core.fmt_time(j.effective_end())} · {tag}")
            it.setData(Qt.ItemDataRole.UserRole, j.path); it.setSizeHint(QSize(700, 118))
            src = j.thumb_png if (j.thumb_png and Path(j.thumb_png).is_file()) else None
            if src: it.setIcon(QIcon(QPixmap(src)))
            else:
                pm = THUMBS.get(j.path, j.trim_start + 0.1)
                if pm: it.setIcon(QIcon(pm))
            self.list.addItem(it)
    def _preview(self, item):
        job = self.main.queue.jobs[self.list.row(item)]
        PreviewDialog(job.path, job.trim_start, job.effective_end(), parent=self).exec()
    def pick_out(self):
        d = QFileDialog.getExistingDirectory(self, "Output Folder", str(self.main.output_dir))
        if d:
            self.main.output_dir = Path(d); self.main.settings["output_dir"] = d
            self.main.save_settings(); self.out_lbl.setText(d)

class RenderScreen(QWidget):
    progress = Signal(int, str); finished = Signal(list)
    def __init__(self, main):
        super().__init__(); self.main = main; self.cancel = False; self.results = []
        self.title = QLabel("Rendering…"); self.title.setObjectName("title")
        self.bar = QProgressBar(); self.log = QPlainTextEdit(); self.log.setReadOnly(True)
        self.cancel_btn = btn("Cancel"); self.cancel_btn.clicked.connect(self._cancel)
        self.open_btn = btn("Open Output Folder"); self.open_btn.clicked.connect(self._open_out)
        self.redo_btn = btn("Redo Failed"); self.redo_btn.clicked.connect(lambda: main.start_render(only_failed=True))
        self.cont_btn = btn("Continue", primary=True); self.cont_btn.clicked.connect(main.reset_flow)
        self.quit_btn = btn("Quit"); self.quit_btn.clicked.connect(QApplication.quit)
        row = QHBoxLayout()
        for b in (self.cancel_btn, self.open_btn, self.redo_btn, self.cont_btn, self.quit_btn): row.addWidget(b)
        lay = QVBoxLayout(self); lay.addWidget(self.title); lay.addWidget(self.bar)
        lay.addWidget(self.log, 1); lay.addLayout(row)
        self.progress.connect(self._progress); self.finished.connect(self._finished)
    def start(self, jobs):
        self.cancel = False; self.title.setText("Rendering…"); self.log.clear()
        self.bar.setRange(0, max(1, len(jobs))); self.bar.setValue(0)
        for b in (self.open_btn, self.redo_btn, self.cont_btn, self.quit_btn): b.setEnabled(False)
        self.cancel_btn.setEnabled(True)
        threading.Thread(target=self._work, args=(list(jobs),), daemon=True).start()
    def _work(self, jobs):
        results = []
        for i, job in enumerate(jobs):
            if self.cancel:
                results.append((job, None, "cancelled")); continue
            dest = core.unique_output(self.main.output_dir, Path(job.path).stem, ".mp4")
            self.progress.emit(i, f"Rendering {Path(job.path).name} → {dest.name}")
            try:
                cmd = core.render_cmd(FFMPEG, job, dest,
                                      thumb_png=job.thumb_png if not job.skipped else None,
                                      has_audio_flag=core.has_audio(job.path, FFPROBE))
                proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True)
                _o, err = proc.communicate()
                if self.cancel: proc.kill()
                if proc.returncode == 0 and dest.is_file() and dest.stat().st_size > 0:
                    results.append((job, str(dest), ""))
                else:
                    results.append((job, None, (err or "ffmpeg failed")[-500:]))
                    if dest.exists(): dest.unlink()
            except Exception as e:
                results.append((job, None, str(e)))
            self.progress.emit(i + 1, "")
        self.results = results; self.finished.emit(results)
    def _cancel(self): self.cancel = True; self.log.appendPlainText("Cancelling after current file…")
    def _progress(self, v, msg):
        self.bar.setValue(v)
        if msg: self.log.appendPlainText(msg)
    def _finished(self, results):
        ok = [r for r in results if r[1]]; bad = [r for r in results if not r[1]]
        self.title.setText("Completed" if not bad else "Completed with failures")
        self.log.appendPlainText(f"\nCompleted: {len(ok)} rendered, {len(bad)} failed.")
        for _j, dest, _e in ok: self.log.appendPlainText(f"✓ {dest}")
        for j, _d, e in bad: self.log.appendPlainText(f"✗ {Path(j.path).name}: {e}")
        self.cancel_btn.setEnabled(False)
        for b in (self.open_btn, self.cont_btn, self.quit_btn): b.setEnabled(True)
        self.redo_btn.setEnabled(bool(bad))
    def _open_out(self):
        QDesktopServices_open(str(self.main.output_dir))

def QDesktopServices_open(path):
    from PySide6.QtGui import QDesktopServices
    QDesktopServices.openUrl(QUrl.fromLocalFile(path))

# ---------- Main ----------
class Main(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle(f"Orange Cat Shorts {core.VERSION}")
        self.setWindowIcon(theme.app_icon()); self.resize(1280, 820)
        self.queue = Queue(); self.job_idx = 0; self.base_png = ""
        self.settings_file = DATA / "settings.json"
        try: self.settings = json.loads(self.settings_file.read_text(encoding="utf-8"))
        except Exception: self.settings = {}
        self.output_dir = Path(self.settings.get("output_dir") or core.default_output_dir())
        # front
        front = QWidget(); fl = QVBoxLayout(front); fl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        t = QLabel("🐱 Orange Cat Shorts"); t.setObjectName("title"); t.setAlignment(Qt.AlignmentFlag.AlignCenter)
        sub = QLabel("Trim · pick a frame · thumbnail first frame"); sub.setObjectName("note")
        sub.setAlignment(Qt.AlignmentFlag.AlignCenter)
        sel = btn("Select Files", primary=True); sel.setMinimumWidth(320)
        sel.clicked.connect(lambda: (self.explorer.refresh(), self.show_screen(1)))
        fl.addWidget(t); fl.addWidget(sub); fl.addWidget(sel, alignment=Qt.AlignmentFlag.AlignCenter)
        self.explorer = Explorer(self); self.queue_screen = QueueScreen(self)
        self.trim = TrimScreen(self); self.frame = FramePickScreen(self)
        self.editor = EditorScreen(self); self.review = ReviewScreen(self)
        self.render = RenderScreen(self)
        self.stack = QStackedWidget()
        for w in (front, self.explorer, self.queue_screen, self.trim, self.frame,
                  self.editor, self.review, self.render):
            self.stack.addWidget(w)
        self.setCentralWidget(self.stack)
    def save_settings(self):
        self.settings["favourites"] = self.explorer.favourites
        self.settings_file.write_text(json.dumps(self.settings, indent=1), encoding="utf-8")
    def show_screen(self, i): self.stack.setCurrentIndex(i)
    def show_queue(self): self.queue_screen.refresh(); self.show_screen(2)
    def start_processing(self):
        if not self.queue.jobs:
            QMessageBox.information(self, "Orange Cat Shorts", "Queue is empty."); return
        self.job_idx = 0; self.show_trim()
    def current_job(self): return self.queue.jobs[self.job_idx]
    def show_trim(self):
        self.trim.load(self.current_job(), self.job_idx, len(self.queue.jobs)); self.show_screen(3)
    def show_frame_pick(self):
        self.frame.load(self.current_job(), self.job_idx, len(self.queue.jobs)); self.show_screen(4)
    def show_editor(self):
        self.editor.load(self.current_job(), self.job_idx, len(self.queue.jobs)); self.show_screen(5)
    def advance_job(self):
        self.job_idx += 1
        if self.job_idx < len(self.queue.jobs): self.show_trim()
        else: self.review.refresh(); self.show_screen(6)
    def start_render(self, only_failed=False):
        self.output_dir.mkdir(parents=True, exist_ok=True)
        jobs = [r[0] for r in self.render.results if not r[1]] if only_failed else self.queue.jobs
        self.show_screen(7); self.render.start(jobs)
    def reset_flow(self):
        self.queue = Queue(); self.job_idx = 0; self.show_screen(0)

def main():
    global THUMBS
    app = QApplication(sys.argv)
    app.setApplicationName("Orange Cat Shorts"); app.setStyleSheet(theme.STYLESHEET)
    THUMBS = Thumbs()
    win = Main(); win.show()
    sys.exit(app.exec())

if __name__ == "__main__":
    main()
