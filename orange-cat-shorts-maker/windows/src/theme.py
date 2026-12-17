"""Orange Cat theme: navy/purple base, vivid orange accent (suite family)."""
NAVY="#17102E"; PANEL="#2A1D52"; MUTED="#4A3785"; ORANGE="#FF7900"; ORANGE_HOVER="#FF8F2E"
WHITE="#FFFFFF"; SOFT="#E6E0FF"
STYLESHEET=f"""
QMainWindow,QWidget{{background:{NAVY};color:{WHITE};font-family:"Segoe UI",sans-serif;font-size:14px}}
QLabel{{background:transparent}}
QLabel#title{{font-size:30px;font-weight:800}}
QLabel#section{{font-size:17px;font-weight:700;color:{ORANGE}}}
QLabel#note{{color:{SOFT};font-size:13px}}
QWidget#panel{{background:{PANEL};border-radius:16px}}
QPushButton{{background:qlineargradient(x1:0,y1:0,x2:0,y2:1,stop:0 #6B54B8,stop:1 #3D2C72);
 color:{WHITE};border:2px solid #7A63C4;border-radius:18px;padding:8px 16px;font-weight:700}}
QPushButton:hover{{border-color:{ORANGE}}}
QPushButton:disabled{{background:#33265E;color:#9A8FC4;border-color:#33265E}}
QPushButton#primary{{background:qlineargradient(x1:0,y1:0,x2:0,y2:1,stop:0 #FFA040,stop:1 #F06400);
 border:2px solid #FFB066;font-size:16px;border-radius:22px;padding:11px 26px}}
QPushButton#primary:hover{{background:{ORANGE_HOVER}}}
QPushButton#side{{text-align:left;border-radius:12px;padding:9px 14px}}
QListWidget,QTreeWidget{{background:{PANEL};border:2px solid {MUTED};border-radius:14px;padding:5px}}
QListWidget::item{{padding:6px;border-radius:9px}}
QListWidget::item:selected{{background:{ORANGE};font-weight:700}}
QLineEdit,QComboBox,QSpinBox,QDoubleSpinBox{{background:{NAVY};color:{WHITE};
 border:2px solid {MUTED};border-radius:10px;padding:6px 9px;font-weight:700}}
QLineEdit:focus,QComboBox:focus{{border-color:{ORANGE}}}
QComboBox QAbstractItemView{{background:{PANEL};color:{WHITE};selection-background-color:{ORANGE}}}
QCheckBox{{font-weight:700;spacing:8px;background:transparent}}
QProgressBar{{background:{PANEL};border:2px solid {MUTED};border-radius:14px;text-align:center;
 font-weight:800;min-height:28px}}
QProgressBar::chunk{{background:{ORANGE};border-radius:11px}}
QSlider::groove:horizontal{{height:6px;border-radius:3px;background:{MUTED}}}
QSlider::sub-page:horizontal{{background:{ORANGE};border-radius:3px}}
QSlider::handle:horizontal{{width:18px;height:18px;margin:-6px 0;border-radius:9px;background:{WHITE}}}
QScrollBar:vertical{{background:{PANEL};width:14px;border-radius:7px}}
QScrollBar::handle:vertical{{background:{ORANGE};border-radius:7px;min-height:30px}}
QScrollBar:horizontal{{background:{PANEL};height:14px;border-radius:7px}}
QScrollBar::handle:horizontal{{background:{ORANGE};border-radius:7px;min-width:30px}}
QMenu{{background:{PANEL};color:{WHITE};border:2px solid {MUTED};border-radius:10px}}
QMenu::item:selected{{background:{ORANGE}}}
QToolTip{{background:{PANEL};color:{WHITE};border:2px solid {ORANGE};border-radius:8px;padding:6px}}
"""
def app_icon():
    import os
    from PySide6.QtGui import QIcon as _QI
    _p=os.path.join(os.path.dirname(os.path.abspath(__file__)),"assets","app-icon.png")
    if os.path.isfile(_p): return _QI(_p)
    from PySide6.QtCore import Qt, QPoint
    from PySide6.QtGui import QColor, QIcon, QPainter, QPixmap, QPolygon
    pix=QPixmap(192,192); pix.fill(Qt.GlobalColor.transparent)
    p=QPainter(pix); p.setRenderHint(QPainter.RenderHint.Antialiasing); p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor(NAVY)); p.drawRoundedRect(0,0,192,192,42,42)
    p.setBrush(QColor(ORANGE))
    p.drawPolygon(QPolygon([QPoint(42,92),QPoint(48,26),QPoint(90,62)]))
    p.drawPolygon(QPolygon([QPoint(150,92),QPoint(144,26),QPoint(102,62)]))
    p.drawEllipse(30,54,132,114)
    p.setBrush(QColor(NAVY)); p.drawEllipse(66,102,18,24); p.drawEllipse(108,102,18,24)
    p.setBrush(QColor(WHITE)); p.drawPolygon(QPolygon([QPoint(84,128),QPoint(84,158),QPoint(112,143)]))
    p.end(); return QIcon(pix)
