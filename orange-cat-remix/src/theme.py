"""Shared theme for Orange Cat Remix and Exclude Maker.

Dark navy purple base, muted purple panels, vivid orange (#FF7900)
rounded/circular accent elements standing out, white words, clean bold
layout (Cat's reference image; no copied logos/artwork). Buttons are
rounded rectangles with pawprint / cat-head motifs drawn as vector
shapes.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

from PySide6.QtCore import Qt
from PySide6.QtGui import QColor, QIcon, QPainter, QPixmap
from PySide6.QtWidgets import (
    QCheckBox, QGraphicsDropShadowEffect, QHBoxLayout, QLabel,
    QProxyStyle, QSizePolicy, QStyle, QWidget,
)

# Hover time before a "?" help explanation appears (Cat: >1.5 seconds).
TOOLTIP_DELAY_MS = 1500
# Hover time before a round icon-button explanation appears (Cat: 2s).
ICON_TOOLTIP_DELAY_MS = 2000

# Vertical phone-format branch (maintained alongside the horizontal
# build for Cat's vertical testing; V0.09 ships both orientations as
# two folders in one zip): a ``vertical.json`` marker beside this
# code (shipped only in the Vertical folder) or the env override for
# tests switches the same app to a tall narrow stacked layout.
# Every feature is identical; only the layout changes. Future
# changes must be checked in BOTH layouts.
VERTICAL = (os.environ.get("EPISODE_TO_MONTAGE_VERTICAL") == "1"
            or (Path(__file__).resolve().parent
                / "vertical.json").is_file())
# Stable build: horizontal only, orientation NOT labelled (Cat).
STABLE = (Path(__file__).resolve().parent / "stable.json").is_file()
APP_DISPLAY_NAME = ("Orange Cat Remix Vertical" if VERTICAL else
                    "Orange Cat Remix" if STABLE else
                    "Orange Cat Remix Horizontal")

# Extra stylesheet layered on the shared theme in vertical mode:
# bigger touch targets, phone-like density.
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
QLabel#transportLabel { font-size: 11px; }
QCheckBox, QRadioButton { font-size: 13px; }
QPushButton#menu { font-size: 20px; padding: 18px 20px; min-height: 50px; }
QPushButton#menuPrimary { font-size: 21px; padding: 18px 20px; min-height: 50px; }
QListWidget::item { padding: 12px 10px; }
QSlider::groove:horizontal { height: 10px; border-radius: 5px;
    background-color: #4A3785; }
QSlider::handle:horizontal { width: 30px; height: 30px; margin: -11px 0;
    border-radius: 15px; background-color: #FF7900; }
"""


class HelpTooltipStyle(QProxyStyle):
    """Makes tooltips wait TOOLTIP_DELAY_MS before appearing."""

    def styleHint(self, hint, option=None, widget=None, returnData=None):
        if hint == QStyle.StyleHint.SH_ToolTip_WakeUpDelay:
            # Round icon buttons explain themselves after a 2-second
            # hover (Cat); "?" help keeps its >1.5-second delay.
            if widget is not None and widget.objectName() in (
                    "roundTransport", "roundCorner"):
                return ICON_TOOLTIP_DELAY_MS
            return TOOLTIP_DELAY_MS
        return super().styleHint(hint, option, widget, returnData)


def soften_button(btn):
    """Soft nicer buttons (Cat): gentle drop shadow under every
    button, matching the soft 3D orange reference style."""
    shadow = QGraphicsDropShadowEffect(btn)
    shadow.setBlurRadius(14)
    shadow.setOffset(0, 4)
    shadow.setColor(QColor(0, 0, 0, 110))
    btn.setGraphicsEffect(shadow)
    return btn


def help_checkbox(text: str, explanation: str):
    """A checkbox with a "?" help icon beside it.

    Hovering the "?" for more than 1.5 seconds explains the option.
    Returns (row_widget, checkbox).
    """
    row = QWidget()
    row.setObjectName("transparent")
    layout = QHBoxLayout(row)
    layout.setContentsMargins(0, 0, 0, 0)
    layout.setSpacing(6)
    checkbox = QCheckBox(text)
    checkbox.setSizePolicy(QSizePolicy.Policy.Maximum,
                           QSizePolicy.Policy.Preferred)
    help_icon = QLabel("?")
    help_icon.setObjectName("helpIcon")
    help_icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
    help_icon.setFixedSize(22, 22)
    help_icon.setToolTip(explanation)
    help_icon.setCursor(Qt.CursorShape.WhatsThisCursor)
    layout.addWidget(checkbox)
    layout.addWidget(help_icon)
    layout.addStretch(1)
    return row, checkbox


# Palette
NAVY_PURPLE = "#17102E"      # dark navy purple base
PANEL_PURPLE = "#2A1D52"     # panel
MUTED_PURPLE = "#4A3785"     # muted purple shapes / secondary surfaces
ORANGE = "#FF7900"           # vivid orange accent
ORANGE_HOVER = "#FF8F2E"
ORANGE_DARK = "#D96500"
WHITE = "#FFFFFF"
SOFT_WHITE = "#E6E0FF"

STYLESHEET = f"""
QMainWindow, QWidget {{
    background-color: {NAVY_PURPLE};
    color: {WHITE};
    font-family: "Segoe UI", sans-serif;
    font-size: 14px;
}}
QLabel {{ color: {WHITE}; background: transparent; }}
QLabel#title {{ font-size: 30px; font-weight: 800; color: {WHITE}; }}
QLabel#subtitle {{ font-size: 14px; color: {SOFT_WHITE}; }}
QLabel#section {{ font-size: 17px; font-weight: 700; color: {ORANGE}; }}
QLabel#completedTitle {{ font-size: 40px; font-weight: 800; color: {ORANGE}; }}
QLabel#dropZone {{
    background-color: {PANEL_PURPLE};
    border: 3px dashed {ORANGE};
    border-radius: 24px;
    color: {WHITE};
    font-size: 17px; font-weight: 700;
    padding: 28px;
}}
QWidget#transparent {{ background: transparent; }}
QFrame#previewFrame {{
    background-color: {PANEL_PURPLE};
    border: 3px dashed {ORANGE};
    border-radius: 24px;
}}
/* Native video surface: a styled background painted over QVideoWidget
   is what blanked the V0.03 preview, so it stays plain black. */
QVideoWidget {{ background-color: black; border: none; padding: 0px; }}
QWidget#panel {{
    background-color: {PANEL_PURPLE};
    border-radius: 20px;
}}
QPushButton {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #6B54B8, stop:0.55 {MUTED_PURPLE}, stop:1 #3D2C72);
    color: {WHITE};
    border: 2px solid #7A63C4;
    border-radius: 22px;
    padding: 10px 20px;
    font-weight: 700;
    min-height: 22px;
}}
QPushButton:hover {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #7A63C4, stop:1 #4A3785);
    border-color: {ORANGE};
}}
QPushButton:pressed {{ background-color: {PANEL_PURPLE}; }}
QPushButton:disabled {{ background-color: #33265E; color: #9A8FC4; border-color: #33265E; }}
QPushButton#primary {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #FFA040, stop:0.55 {ORANGE}, stop:1 #F06400);
    border: 2px solid #FFB066;
    color: {WHITE};
    font-size: 16px;
    border-radius: 26px;
    padding: 13px 30px;
}}
QPushButton#primary:hover {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #FFB25E, stop:1 #FF7E14);
    border-color: #FFC07A;
}}
QPushButton#primary:pressed {{ background-color: {ORANGE_DARK}; }}
QPushButton#primary:disabled {{ background-color: #7A4A22; border-color: #7A4A22; color: #E8D8C8; }}
QPushButton#roundAccent {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFB25E, stop:0.45 {ORANGE}, stop:1 #F06400);
    border: 2px solid #FFB066;
    border-radius: 26px;
    color: {WHITE};
    font-weight: 800;
    min-width: 52px; min-height: 52px;
    padding: 4px;
}}
QPushButton#roundAccent:hover {{ background-color: {ORANGE_HOVER}; }}
QPushButton#smallRound {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFB25E, stop:0.45 {ORANGE}, stop:1 #F06400);
    border: 2px solid #FFB066;
    border-radius: 17px;
    color: {WHITE};
    font-weight: 800; font-size: 17px;
    min-width: 34px; min-height: 34px; max-width: 34px; max-height: 34px;
    padding: 0px;
}}
QPushButton#smallRound:hover {{ background-color: {ORANGE_HOVER}; }}
/* Media-player transport: round vivid-orange circle, white icon
   (Cat's button-style reference). No paw texture behind buttons. */
QPushButton#roundTransport {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFB25E, stop:0.45 {ORANGE}, stop:1 #F06400);
    border: 2px solid #FFB066;
    border-radius: 30px;
    color: {WHITE};
    min-width: 56px; min-height: 56px;
    max-width: 56px; max-height: 56px;
    padding: 0px;
}}
QPushButton#roundTransport:hover {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFC07A, stop:0.5 {ORANGE_HOVER}, stop:1 #F47300);
    border-color: #FFC07A;
}}
QPushButton#roundTransport:pressed {{
    background-color: qradialgradient(cx:0.4, cy:0.35, radius:0.95,
        stop:0 {ORANGE}, stop:1 {ORANGE_DARK});
}}
QPushButton#roundTransport:disabled {{
    background-color: #B35A00; border-color: #B35A00;
}}
QPushButton#roundCorner {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFB25E, stop:0.45 {ORANGE}, stop:1 #F06400);
    border: 2px solid #FFB066;
    border-radius: 22px;
    color: {WHITE};
    min-width: 40px; min-height: 40px;
    max-width: 40px; max-height: 40px;
    padding: 0px;
}}
QPushButton#roundCorner:hover {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFC07A, stop:0.5 {ORANGE_HOVER}, stop:1 #F47300);
    border-color: #FFC07A;
}}
QPushButton#roundCorner:pressed {{
    background-color: qradialgradient(cx:0.4, cy:0.35, radius:0.95,
        stop:0 {ORANGE}, stop:1 {ORANGE_DARK});
}}
QPushButton#roundCorner:disabled {{
    background-color: #B35A00; border-color: #B35A00;
}}
QLabel#transportLabel {{
    font-size: 12px; font-weight: 700; color: {WHITE};
}}
QPushButton#menu {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #6B54B8, stop:0.55 {MUTED_PURPLE}, stop:1 #3D2C72);
    border: 2px solid #7A63C4;
    border-radius: 28px;
    color: {WHITE};
    font-size: 20px; font-weight: 800;
    padding: 16px 30px;
    text-align: center;
}}
QPushButton#menu:hover {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #7A63C4, stop:1 #4A3785);
    border-color: {ORANGE};
}}
QPushButton#menuPrimary {{
    background-color: qradialgradient(cx:0.35, cy:0.28, radius:0.95,
        stop:0 #FFB25E, stop:0.45 {ORANGE}, stop:1 #F06400);
    border: 2px solid #FFB066;
    border-radius: 28px;
    color: {WHITE};
    font-size: 22px; font-weight: 800;
    padding: 16px 30px;
    text-align: center;
}}
QPushButton#menuPrimary:hover {{
    background-color: qlineargradient(x1:0, y1:0, x2:0, y2:1,
        stop:0 #FFB25E, stop:1 #FF7E14);
    border-color: #FFC07A;
}}
QPushButton#menuPrimary:disabled {{
    background-color: #7A4A22; border-color: #7A4A22; color: #E8D8C8;
}}
QListWidget {{
    background-color: {PANEL_PURPLE};
    color: {WHITE};
    border: 2px solid {MUTED_PURPLE};
    border-radius: 16px;
    padding: 6px;
}}
QListWidget::item {{ padding: 7px 10px; border-radius: 10px; color: {WHITE}; }}
QListWidget::item:selected {{ background-color: {ORANGE}; color: {WHITE}; font-weight: 700; }}
QLineEdit {{
    background-color: {NAVY_PURPLE};
    color: {WHITE};
    border: 2px solid {MUTED_PURPLE};
    border-radius: 12px;
    padding: 7px 10px;
    font-family: Consolas, monospace;
    font-weight: 700;
    selection-background-color: {ORANGE};
}}
QLineEdit:focus {{ border-color: {ORANGE}; }}
QComboBox, QDoubleSpinBox, QSpinBox {{
    background-color: {NAVY_PURPLE};
    color: {WHITE};
    border: 2px solid {MUTED_PURPLE};
    border-radius: 12px;
    padding: 7px 10px;
    font-weight: 700;
    selection-background-color: {ORANGE};
    selection-color: {WHITE};
}}
QComboBox:focus, QDoubleSpinBox:focus, QSpinBox:focus {{
    border-color: {ORANGE};
}}
QComboBox::drop-down {{ border: none; width: 26px; }}
QComboBox QAbstractItemView {{
    background-color: {PANEL_PURPLE};
    color: {WHITE};
    border: 2px solid {ORANGE};
    selection-background-color: {ORANGE};
    selection-color: {WHITE};
    outline: none;
}}
QCheckBox, QRadioButton {{ color: {WHITE}; font-weight: 700; spacing: 10px; background: transparent; }}
QCheckBox::indicator, QRadioButton::indicator {{
    width: 22px; height: 22px;
    border: 2px solid {ORANGE};
    background-color: {PANEL_PURPLE};
}}
QCheckBox::indicator {{ border-radius: 7px; }}
QRadioButton::indicator {{ border-radius: 11px; }}
QCheckBox::indicator:checked, QRadioButton::indicator:checked {{
    background-color: {ORANGE};
}}
QProgressBar {{
    background-color: {PANEL_PURPLE};
    border: 2px solid {MUTED_PURPLE};
    border-radius: 16px;
    color: {WHITE};
    font-weight: 800;
    text-align: center;
    min-height: 30px;
}}
QProgressBar::chunk {{ background-color: {ORANGE}; border-radius: 13px; }}
QScrollArea {{ background: transparent; border: none; }}
QScrollBar:vertical {{ background: {PANEL_PURPLE}; width: 14px; border-radius: 7px; }}
QScrollBar::handle:vertical {{ background: {ORANGE}; border-radius: 7px; min-height: 30px; }}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{ height: 0px; }}
QMessageBox {{ background-color: {PANEL_PURPLE}; }}
QMessageBox QLabel {{ color: {WHITE}; }}
QLabel#helpIcon {{
    background-color: {ORANGE};
    color: {WHITE};
    border-radius: 11px;
    font-weight: 800;
    font-size: 13px;
}}
QDialog {{ background-color: {NAVY_PURPLE}; }}
QToolTip {{
    background-color: {PANEL_PURPLE};
    color: {WHITE};
    border: 2px solid {ORANGE};
    border-radius: 10px;
    padding: 8px;
    font-size: 13px;
}}
"""


# --------------------------------------------------------------------------
# Drawn motifs: pawprint and cat head (vector ellipses / polygon ears)
# --------------------------------------------------------------------------

def _paw_pixmap(size=64, colour=WHITE):
    pix = QPixmap(size, size)
    pix.fill(Qt.GlobalColor.transparent)
    painter = QPainter(pix)
    painter.setRenderHint(QPainter.RenderHint.Antialiasing)
    painter.setBrush(QColor(colour))
    painter.setPen(Qt.PenStyle.NoPen)
    s = size / 64.0
    # main pad
    painter.drawEllipse(int(18 * s), int(34 * s), int(28 * s), int(22 * s))
    # toes
    for x, y, w, h in ((8, 22, 11, 15), (21, 12, 12, 16),
                       (36, 12, 12, 16), (48, 22, 11, 15)):
        painter.drawEllipse(int(x * s), int(y * s), int(w * s), int(h * s))
    painter.end()
    return pix


def _cat_head_pixmap(size=64, colour=WHITE):
    from PySide6.QtCore import QPoint
    from PySide6.QtGui import QPolygon
    pix = QPixmap(size, size)
    pix.fill(Qt.GlobalColor.transparent)
    painter = QPainter(pix)
    painter.setRenderHint(QPainter.RenderHint.Antialiasing)
    painter.setBrush(QColor(colour))
    painter.setPen(Qt.PenStyle.NoPen)
    s = size / 64.0
    # ears
    painter.drawPolygon(QPolygon([
        QPoint(int(14 * s), int(30 * s)), QPoint(int(16 * s), int(8 * s)),
        QPoint(int(30 * s), int(20 * s)),
    ]))
    painter.drawPolygon(QPolygon([
        QPoint(int(50 * s), int(30 * s)), QPoint(int(48 * s), int(8 * s)),
        QPoint(int(34 * s), int(20 * s)),
    ]))
    # head
    painter.drawEllipse(int(10 * s), int(18 * s), int(44 * s), int(38 * s))
    # eyes (cut out in navy purple)
    painter.setBrush(QColor(NAVY_PURPLE))
    painter.drawEllipse(int(22 * s), int(34 * s), int(6 * s), int(8 * s))
    painter.drawEllipse(int(36 * s), int(34 * s), int(6 * s), int(8 * s))
    painter.end()
    return pix


def paw_icon(colour=WHITE):
    return QIcon(_paw_pixmap(64, colour))


def cat_icon(colour=WHITE):
    return QIcon(_cat_head_pixmap(64, colour))


def app_icon():
    """Window icon: same orange-cat icon as Orange Cat Nip."""
    from pathlib import Path as _P
    for _cand in (_P(__file__).resolve().parent / "assets" / "app-icon.png",
                  _P(__file__).resolve().parent.parent / "assets" / "app-icon.png"):
        if _cand.is_file():
            return QIcon(str(_cand))
    # fallback drawn icon
    pix = QPixmap(128, 128)
    pix.fill(Qt.GlobalColor.transparent)
    painter = QPainter(pix)
    painter.setRenderHint(QPainter.RenderHint.Antialiasing)
    painter.setBrush(QColor(ORANGE))
    painter.setPen(Qt.PenStyle.NoPen)
    painter.drawRoundedRect(4, 4, 120, 120, 30, 30)
    painter.drawPixmap(24, 24, _paw_pixmap(80, WHITE))
    painter.end()
    return QIcon(pix)


def transport_icon(kind, colour=WHITE):
    """Soft white transport glyph for the round orange buttons.

    kind: play, pause, restart, snap_start, snap_end, zoom_in,
    zoom_out, undo, redo. Drawn vector-style (no copied artwork),
    soft/nice like Cat's reference: rounded joins/caps and a soft
    dark-orange shadow under the white glyph (3D feel). Play =
    white triangle, restart = circular arrows, snap = location
    pin with an arrow in its centre circle (left for Snap Start,
    right for Snap End), undo/redo = turning arrows.
    """
    from PySide6.QtCore import QPoint, QRectF
    from PySide6.QtGui import QPen, QPolygon
    size = 96
    pix = QPixmap(size, size)
    pix.fill(Qt.GlobalColor.transparent)

    def paint(painter, glyph, cutout):
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        painter.setBrush(QColor(glyph))
        # Thick round-joined pen in the glyph colour softens every
        # polygon corner (play triangle, pin point, arrow heads).
        soft = QPen(QColor(glyph), 7)
        soft.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
        soft.setCapStyle(Qt.PenCapStyle.RoundCap)
        painter.setPen(soft)
        if kind == "play":
            painter.drawPolygon(QPolygon([
                QPoint(36, 25), QPoint(36, 71), QPoint(73, 48)]))
        elif kind == "pause":
            painter.setPen(Qt.PenStyle.NoPen)
            painter.drawRoundedRect(28, 22, 15, 52, 7, 7)
            painter.drawRoundedRect(53, 22, 15, 52, 7, 7)
        elif kind == "zoom_in":
            painter.setPen(Qt.PenStyle.NoPen)
            painter.drawRoundedRect(20, 42, 56, 12, 6, 6)
            painter.drawRoundedRect(42, 20, 12, 56, 6, 6)
        elif kind == "zoom_out":
            painter.setPen(Qt.PenStyle.NoPen)
            painter.drawRoundedRect(20, 42, 56, 12, 6, 6)
        elif kind in ("snap_start", "snap_end"):
            # Location pin: round head + soft point at the bottom.
            painter.drawEllipse(24, 12, 48, 48)
            painter.drawPolygon(QPolygon([
                QPoint(34, 46), QPoint(62, 46), QPoint(48, 83)]))
            # Centre circle cut out, arrow inside it.
            painter.setPen(Qt.PenStyle.NoPen)
            painter.setBrush(QColor(cutout))
            painter.drawEllipse(31, 19, 34, 34)
            painter.setBrush(QColor(glyph))
            painter.setPen(soft)
            if kind == "snap_start":  # arrow pointing left
                painter.drawPolygon(QPolygon([
                    QPoint(57, 28), QPoint(57, 44), QPoint(39, 36)]))
            else:  # arrow pointing right
                painter.drawPolygon(QPolygon([
                    QPoint(39, 28), QPoint(39, 44), QPoint(57, 36)]))
        elif kind in ("restart", "undo", "redo"):
            pen = QPen(QColor(glyph), 11)
            pen.setCapStyle(Qt.PenCapStyle.RoundCap)
            painter.setPen(pen)
            painter.setBrush(Qt.BrushStyle.NoBrush)
            rect = QRectF(20, 20, 56, 56)
            if kind == "restart":
                # Two circular arrows chasing each other.
                painter.drawArc(rect, 40 * 16, 130 * 16)
                painter.drawArc(rect, 220 * 16, 130 * 16)
                painter.setPen(soft)
                painter.setBrush(QColor(glyph))
                painter.drawPolygon(QPolygon([  # head, top-right
                    QPoint(66, 14), QPoint(84, 30), QPoint(62, 33)]))
                painter.drawPolygon(QPolygon([  # head, bottom-left
                    QPoint(30, 82), QPoint(12, 66), QPoint(34, 63)]))
            elif kind == "undo":
                # Turning arrow curving back to the left.
                painter.drawArc(rect, -60 * 16, 220 * 16)
                painter.setPen(soft)
                painter.setBrush(QColor(glyph))
                painter.drawPolygon(QPolygon([
                    QPoint(16, 35), QPoint(39, 24), QPoint(37, 48)]))
            else:  # redo: mirror of undo, turning to the right
                painter.drawArc(rect, 240 * 16, -220 * 16)
                painter.setPen(soft)
                painter.setBrush(QColor(glyph))
                painter.drawPolygon(QPolygon([
                    QPoint(80, 35), QPoint(57, 24), QPoint(59, 48)]))

    painter = QPainter(pix)
    # Soft shadow pass, then the white glyph on top.
    painter.save()
    painter.translate(0, 3)
    paint(painter, QColor(150, 55, 0, 120), QColor(190, 85, 0, 120))
    painter.restore()
    paint(painter, colour, ORANGE)
    painter.end()
    return QIcon(pix)



def play_sound(wav_path: Path):
    """Play a wav once, async. Windows winsound; silent no-op elsewhere."""
    try:
        if sys.platform.startswith("win"):
            import winsound
            winsound.PlaySound(str(wav_path),
                               winsound.SND_FILENAME | winsound.SND_ASYNC)
    except Exception:
        pass


