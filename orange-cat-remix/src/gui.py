"""GUI for Orange Cat Remix (PySide6).

Theme (Cat's reference): dark navy purple base, muted purple panels,
vivid orange (#FF7900) rounded/circular accent elements standing out,
white words, clean bold layout. Buttons are rounded rectangles with
pawprint / cat-head motifs drawn as vector shapes (no copied artwork).
"""

from __future__ import annotations

import os
import shutil
import sys
import tempfile
import threading
from pathlib import Path

from PySide6.QtCore import Qt, QThread, QTimer, Signal, QSize, QUrl
from PySide6.QtGui import QDesktopServices
from PySide6.QtGui import QColor, QIcon, QPainter, QPixmap, QFont
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QComboBox, QFileDialog, QGridLayout,
    QHBoxLayout, QInputDialog, QLabel, QLineEdit, QListWidget,
    QListWidgetItem, QMainWindow, QMessageBox, QProgressBar, QPushButton,
    QDoubleSpinBox, QRadioButton, QScrollArea, QSizePolicy,
    QStackedWidget, QVBoxLayout,
    QWidget,
)

import montage_core as core
import exclude_core as excl
from theme import (  # noqa: F401  (re-exported for tests/tools)
    NAVY_PURPLE, PANEL_PURPLE, MUTED_PURPLE, ORANGE, ORANGE_HOVER,
    ORANGE_DARK, WHITE, SOFT_WHITE, STYLESHEET, TOOLTIP_DELAY_MS,
    ICON_TOOLTIP_DELAY_MS, VERTICAL, VERTICAL_STYLESHEET,
    HelpTooltipStyle, help_checkbox, _paw_pixmap, _cat_head_pixmap,
    APP_DISPLAY_NAME,
    paw_icon, cat_icon, app_icon, play_sound, soften_button,
    transport_icon,
)

APP_DIR = Path(__file__).resolve().parent


def open_output_file(path):
    """Open a finished output in the OS default player (Cat: double-
    click Completed output name, like Orange Cat Nip). Windows uses
    os.startfile (shell association); fallback QDesktopServices.
    Module-level so tests can mock it."""
    path = Path(path)
    if sys.platform.startswith("win") and hasattr(os, "startfile"):
        try:
            os.startfile(str(path))  # noqa: S606 - user output file
            return True
        except OSError:
            pass
    return bool(QDesktopServices.openUrl(QUrl.fromLocalFile(str(path))))

# --------------------------------------------------------------------------
# Worker thread
# --------------------------------------------------------------------------

class MontageWorker(QThread):
    progress = Signal(float, str)
    review_requested = Signal(object)   # dict payload; GUI must answer
    finished_queue = Signal(object)     # core.QueueResult

    def __init__(self, sources, output_dir, minutes, user_ranges,
                 ffmpeg, ffprobe, review_enabled, parent=None,
                 extra_checks=False, include_post_credits=False,
                 include_full_video=False, library_dir=None,
                 per_file_user_ranges=None, range_selection=None,
                 per_file_minutes=None, per_file_options=None):
        super().__init__(parent)
        self.sources = sources
        self.output_dir = output_dir
        self.minutes = minutes
        self.user_ranges = user_ranges
        self.ffmpeg = ffmpeg
        self.ffprobe = ffprobe
        self.review_enabled = review_enabled
        self.extra_checks = extra_checks
        self.include_post_credits = include_post_credits
        self.include_full_video = include_full_video
        self.library_dir = library_dir
        self.per_file_user_ranges = per_file_user_ranges
        self.range_selection = range_selection
        self.per_file_minutes = per_file_minutes
        self.per_file_options = per_file_options
        self.cancel_event = threading.Event()
        self._review_event = threading.Event()
        self._review_answer = None

    def cancel(self):
        self.cancel_event.set()
        self._review_event.set()  # unblock a pending review

    def answer_review(self, picks_and_repeats):
        self._review_answer = picks_and_repeats
        self._review_event.set()

    def _review_cb(self, source, info, picks, candidates):
        if not core.effective_option(source, "review",
                                     self.review_enabled,
                                     self.per_file_options):
            return None
        self._review_event.clear()
        self._review_answer = None
        self.review_requested.emit({
            "source": source, "info": info,
            "picks": picks, "candidates": candidates,
        })
        self._review_event.wait()
        if self.cancel_event.is_set():
            raise core.CancelledError()
        return self._review_answer

    def run(self):
        result = core.process_queue(
            self.sources, self.output_dir, self.minutes, self.user_ranges,
            self.ffmpeg, self.ffprobe,
            review_cb=self._review_cb,
            progress_cb=lambda frac, msg: self.progress.emit(frac, msg),
            cancel_event=self.cancel_event,
            extra_checks=self.extra_checks,
            include_post_credits=self.include_post_credits,
            include_full_video=self.include_full_video,
            library_dir=self.library_dir,
            per_file_user_ranges=self.per_file_user_ranges,
            range_selection=self.range_selection,
            per_file_minutes=self.per_file_minutes,
            per_file_options=self.per_file_options,
        )
        self.finished_queue.emit(result)


# --------------------------------------------------------------------------
# Main window
# --------------------------------------------------------------------------

class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle(APP_DISPLAY_NAME)
        self.setWindowIcon(app_icon())
        if VERTICAL:
            self.resize(500, 1083)  # ~9:19.5 phone format
            self.setMinimumSize(400, 720)
        else:
            self.resize(1180, 880)
            self.setMinimumSize(1020, 740)
        self.setAcceptDrops(True)

        self.settings = core.load_settings(APP_DIR)
        self.queue: list[Path] = []
        self.output_dir: Path | None = None
        saved_output = self.settings.get("output_dir")
        if saved_output and Path(saved_output).is_dir():
            self.output_dir = Path(saved_output)
        self.worker: MontageWorker | None = None
        self._failed_sources: list[Path] = []
        self._last_run: dict | None = None
        # No global timestamps : each video has its own ranges,
        # none by default. Shared options above the list are unlabeled;
        # individual edits overwrite them for that 1 video only.
        self.per_video_exclusion_rows: dict = {}   # Path -> rows
        self.per_video_options: dict = {}          # Path -> overrides
        self._exclusion_target = None              # selected video
        self._syncing_options = False
        self._extra_checks_pref = False  # user's choice when it applies
        self.selection_file: Path | None = None
        self._exclusion_widget = None
        self._settings_preset_name = None
        self._review_payload = None
        self._open_dialogs = []   # non-modal editor dialogs (kept alive)
        self._review_checks: list[QCheckBox] = []
        self._thumb_dir = Path(tempfile.mkdtemp(prefix="episode-to-montage-thumbs-"))

        try:
            self.ffmpeg = core.find_tool("ffmpeg", APP_DIR)
            self.ffprobe = core.find_tool("ffprobe", APP_DIR)
            self._tools_error = ""
        except core.MontageError as exc:
            self.ffmpeg = self.ffprobe = ""
            self._tools_error = str(exc)

        self.stack = QStackedWidget()
        self.setCentralWidget(self.stack)
        self.page_main = self._build_main_page()
        self.page_start = self._build_start_page()
        self.page_selection = self._build_selection_page()
        self.page_exclusion = self._build_exclusion_page()
        self.page_settings = self._build_settings_page()
        self.page_options = self._build_options_page()
        self.page_individual = self._build_individual_page()
        self.page_review = self._build_review_page()
        self.page_progress = self._build_progress_page()
        self.page_completed = self._build_completed_page()
        for page in (self.page_main, self.page_start, self.page_selection,
                     self.page_exclusion, self.page_settings,
                     self.page_options, self.page_individual,
                     self.page_review,
                     self.page_progress, self.page_completed):
            self.stack.addWidget(page)
        self.stack.setCurrentWidget(self.page_main)
        self._refresh_start()
        if self._tools_error:
            QMessageBox.warning(self, "Missing tools", self._tools_error)

    # -- helpers -----------------------------------------------------------
    def _show_editor_dialog(self, dialog):
        """Show an editor dialog NON-modally, raised and activated.

        V0.06 used dialog.exec(): on Windows the modal editor could
        open behind the main window (libmpv native child / z-order),
        leaving the main window inactive with every button dead --
        Completed buttons, target, minus -- and minimize/restore
        broken. Non-modal + raise/activate can never block the main
        window, even if the dialog ends up behind it."""
        dialog.setModal(False)
        dialog.setWindowFlag(Qt.WindowType.WindowStaysOnTopHint, True)
        dialog.setAttribute(Qt.WidgetAttribute.WA_DeleteOnClose, True)
        self._open_dialogs.append(dialog)
        dialog.finished.connect(
            lambda *_: self._open_dialogs.remove(dialog)
            if dialog in self._open_dialogs else None)
        dialog.show()
        dialog.raise_()
        dialog.activateWindow()
        return dialog

    def _activate_window(self):
        """Bring the main window back to the front, responsive."""
        if self.isMinimized():
            self.showNormal()
        self.show()
        self.raise_()
        self.activateWindow()

    def changeEvent(self, event):
        super().changeEvent(event)
        from PySide6.QtCore import QEvent
        if event.type() == QEvent.Type.WindowStateChange:
            if not self.isMinimized():
                # Restored from minimize: make sure we are on top and
                # active (native preview children broke this in V0.06).
                self.raise_()
                self.activateWindow()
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

    def _primary_button(self, text, icon=None):
        btn = QPushButton(text)
        btn.setObjectName("primary")
        btn.setIcon(icon or cat_icon())
        btn.setIconSize(QSize(26, 26))
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        if VERTICAL:
            btn.setMinimumHeight(58)
            btn.setSizePolicy(QSizePolicy.Policy.Expanding,
                              QSizePolicy.Policy.Fixed)
        soften_button(btn)
        return btn

    def _button(self, text, icon=None):
        btn = QPushButton(text)
        btn.setIcon(icon or paw_icon())
        btn.setIconSize(QSize(20, 20))
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        if VERTICAL:
            btn.setMinimumHeight(54)
            btn.setSizePolicy(QSizePolicy.Policy.Expanding,
                              QSizePolicy.Policy.Fixed)
        soften_button(btn)
        return btn

    @staticmethod
    def _page_margins(layout):
        if VERTICAL:
            layout.setContentsMargins(20, 18, 20, 18)
        else:
            layout.setContentsMargins(28, 24, 28, 24)


    # -- main screen -------------------------------------------------------
    def _build_main_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        self._page_margins(layout)
        layout.setSpacing(16 if VERTICAL else 14)
        self._header(layout, "Orange Cat Remix",
                     "Choose what to do. Fully offline.")
        self.main_output_label = QLabel("")
        self.main_output_label.setWordWrap(True)
        layout.addWidget(self.main_output_label)
        self.auto_btn = self._primary_button("Auto Montage")
        self.auto_btn.clicked.connect(self._open_auto_montage)
        self.selection_btn = self._primary_button("Selection Montage")
        self.selection_btn.clicked.connect(self._open_selection_montage)
        self.exclusion_btn = self._button("Exclusion Creation")
        self.exclusion_btn.clicked.connect(self._open_exclusion_creation)
        self.main_output_btn = self._button("Output Folder…")
        self.main_output_btn.clicked.connect(self._choose_output)
        self.main_open_output_btn = self._button("Open Output Folder")
        self.main_open_output_btn.clicked.connect(self._open_output_folder)
        self.settings_btn = self._button("Settings")
        self.settings_btn.clicked.connect(self._open_settings)
        for btn in (self.auto_btn, self.selection_btn, self.exclusion_btn,
                    self.main_output_btn, self.main_open_output_btn,
                    self.settings_btn):
            if VERTICAL:
                btn.setObjectName(
                    "menuPrimary" if btn in (self.auto_btn,
                                             self.selection_btn)
                    else "menu")
                btn.setMinimumHeight(88)
            else:
                btn.setMinimumHeight(52)
            layout.addWidget(btn)
        layout.addStretch(1)
        return page

    def _refresh_main(self):
        if not hasattr(self, "auto_btn"):
            return
        ready = self.output_dir is not None
        self.auto_btn.setEnabled(ready)
        self.selection_btn.setEnabled(ready)
        self.main_open_output_btn.setEnabled(ready)
        tip = "" if ready else "Set the output folder first"
        self.auto_btn.setToolTip(tip)
        self.selection_btn.setToolTip(tip)
        self.main_output_label.setText(
            f"Output folder: {self.output_dir}" if ready else
            "⚠ Set the Output Folder first — montage options unlock "
            "once it is set.")

    def _require_output(self) -> bool:
        if self.output_dir is not None:
            return True
        QMessageBox.information(
            self, "Output folder needed",
            "Set the output folder first, then the montage options "
            "will unlock.")
        self._choose_output()
        return self.output_dir is not None

    def _open_auto_montage(self):
        if self._require_output():
            self._refresh_start()
            self.stack.setCurrentWidget(self.page_start)

    def _open_selection_montage(self):
        # V0.11 (Cat): Selection Montage opens the drag-and-drop
        # screen first. Once a video is loaded (dropped or chosen)
        # the selection editor opens instantly -- no intermediate
        # Open Editor step.
        if self._require_output():
            self.selection_file = None
            self._refresh_selection()
            self.stack.setCurrentWidget(self.page_selection)

    def _open_settings(self):
        self._refresh_settings()
        self.stack.setCurrentWidget(self.page_settings)

    def _go_main(self):
        self._refresh_start()
        self.stack.setCurrentWidget(self.page_main)

    # -- selection montage page --------------------------------------------
    # No timer/output-length option here (Cat): choose or drop one
    # video and the selection editor opens instantly. The timing
    # choice happens when Montage Now is clicked in the editor.
    def _build_selection_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        self._page_margins(layout)
        layout.setSpacing(14)
        self._header(layout, "Selection Montage",
                     "One video at a time. Only the selected "
                     "range(s) will be used for montage.")
        self.selection_label = QLabel(
            "Drag & drop one video here\n"
            "The editor opens as soon as a video is loaded.")
        self.selection_label.setObjectName("dropZone")
        self.selection_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.selection_label.setMinimumHeight(170 if VERTICAL else 96)
        self.selection_label.setWordWrap(True)
        layout.addWidget(self.selection_label)
        self.selection_choose_btn = self._primary_button("Choose Video…")
        self.selection_choose_btn.clicked.connect(
            self._choose_selection_file)
        layout.addWidget(self.selection_choose_btn)
        layout.addStretch(1)
        self.selection_back_btn = self._button("← Back")
        self.selection_back_btn.clicked.connect(self._go_main)
        layout.addWidget(self.selection_back_btn)
        return page

    def _refresh_selection(self):
        if not hasattr(self, "selection_label"):
            return
        self.selection_label.setText(
            self.selection_file.name if self.selection_file else
            "Drag & drop one video here\n"
            "The editor opens as soon as a video is loaded.")

    def _choose_selection_file(self):
        chosen, _ = QFileDialog.getOpenFileName(
            self, "Choose one video", "",
            "Videos (*.mp4 *.mkv *.avi *.mov *.wmv *.flv *.webm *.m4v "
            "*.mpg *.mpeg *.ts *.m2ts *.3gp);;All files (*.*)")
        if chosen:
            self.selection_file = Path(chosen)
            self._refresh_selection()
            self._open_selection_editor()  # instantly open the editor

    def _open_selection_editor(self):
        if not self._require_output() or self.selection_file is None:
            return
        from exclude_maker import RangeSelectionDialog
        dialog = RangeSelectionDialog(
            APP_DIR, self.ffmpeg, self.ffprobe, APP_DIR / "library",
            on_montage=lambda src, segments, minutes:
                self._start_range_montage(src, segments, minutes),
            initial_file=self.selection_file, parent=self)
        self._show_editor_dialog(dialog)

    def _start_range_montage(self, source, segments, minutes):
        self._last_run = {
            "output_dir": self.output_dir,
            "minutes": minutes,
            "user_ranges": [],
            "review_enabled": False,
            "extra_checks": False,
            "include_post_credits": False,
            "include_full_video": False,
            "per_file_user_ranges": None,
            "range_selection": [(float(a), float(b))
                                  for a, b in segments],
        }
        self._launch_worker([Path(source)])

    # -- exclusion creation page -------------------------------------------
    def _build_exclusion_page(self):
        page = QWidget()
        self.exclusion_page_layout = QVBoxLayout(page)
        self.exclusion_page_layout.setContentsMargins(0, 0, 0, 0)
        return page

    def _open_exclusion_creation(self):
        from exclude_maker import ExcludeMakerWidget
        if self._exclusion_widget is not None:
            self.exclusion_page_layout.removeWidget(self._exclusion_widget)
            self._exclusion_widget.deleteLater()
        widget = ExcludeMakerWidget(
            APP_DIR, self.ffmpeg, self.ffprobe, APP_DIR / "library",
            mode="creation", parent=self.page_exclusion)
        widget.finished.connect(self._go_main)
        self._exclusion_widget = widget
        self.exclusion_page_layout.addWidget(widget)
        self.stack.setCurrentWidget(self.page_exclusion)

    # -- settings page ------------------------------------------------------
    def _build_settings_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        self._page_margins(layout)
        layout.setSpacing(12)
        self._header(layout, "Settings",
                     "Completion sound and timestamp presets.")
        sound_title = QLabel("Completion Sound")
        sound_title.setObjectName("section")
        layout.addWidget(sound_title)
        self.settings_sound_label = QLabel("")
        layout.addWidget(self.settings_sound_label)
        sound_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        choose_btn = self._button(
            "Upload My Sound…" if VERTICAL
            else "Upload My Sound… (wav / mp3 / mp4)")
        choose_btn.clicked.connect(self._choose_sound)
        builtin_btn = self._button("Use Built-in Meow")
        builtin_btn.clicked.connect(self._use_builtin_sound)
        test_btn = self._button("Test Sound")
        test_btn.clicked.connect(lambda: play_sound(self._sound_path()))
        for btn in (choose_btn, builtin_btn, test_btn):
            sound_row.addWidget(btn)
        layout.addLayout(sound_row)

        preset_title = QLabel("Timestamp Presets")
        preset_title.setObjectName("section")
        layout.addWidget(preset_title)
        preset_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        self.settings_preset_list = QListWidget()
        self.settings_preset_list.setMinimumHeight(110)
        self.settings_preset_list.currentRowChanged.connect(
            self._settings_preset_changed)
        preset_row.addWidget(self.settings_preset_list, 1)
        preset_buttons = QVBoxLayout()
        self.preset_up_btn = self._button("Move Up")
        self.preset_up_btn.clicked.connect(lambda: self._move_preset(-1))
        self.preset_down_btn = self._button("Move Down")
        self.preset_down_btn.clicked.connect(lambda: self._move_preset(1))
        self.preset_rename_btn = self._button("Rename…")
        self.preset_rename_btn.clicked.connect(self._rename_preset)
        self.preset_delete_settings_btn = self._button("Delete")
        self.preset_delete_settings_btn.clicked.connect(
            self._delete_settings_preset)
        for btn in (self.preset_up_btn, self.preset_down_btn,
                    self.preset_rename_btn,
                    self.preset_delete_settings_btn):
            preset_buttons.addWidget(btn)
        preset_buttons.addStretch(1)
        preset_row.addLayout(preset_buttons)
        layout.addLayout(preset_row)

        edit_title = QLabel("Edit selected preset")
        edit_title.setObjectName("section")
        layout.addWidget(edit_title)
        self.settings_preset_rows_layout = QVBoxLayout()
        self.settings_preset_rows_layout.setSpacing(8)
        layout.addLayout(self.settings_preset_rows_layout)
        self.settings_preset_inputs = []
        edit_row = QHBoxLayout()
        add_btn = QPushButton("+")
        soften_button(add_btn)
        add_btn.setObjectName("smallRound")
        add_btn.setFixedSize(34, 34)
        add_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        add_btn.clicked.connect(lambda: self._add_settings_preset_row())
        edit_row.addWidget(add_btn)
        edit_row.addWidget(QLabel("Add another range"))
        edit_row.addStretch(1)
        self.preset_edit_save_btn = self._primary_button(
            "Save Edited Preset")
        self.preset_edit_save_btn.clicked.connect(self._save_edited_preset)
        edit_row.addWidget(self.preset_edit_save_btn)
        layout.addLayout(edit_row)
        layout.addStretch(1)
        back_btn = self._button("← Back")
        back_btn.clicked.connect(self._go_main)
        layout.addWidget(back_btn)
        return page

    def _refresh_settings(self):
        if not hasattr(self, "settings_preset_list"):
            return
        self.settings_sound_label.setText(
            "Custom sound" if self.settings.get("sound") == "custom"
            and (APP_DIR / "custom_sound.wav").is_file()
            else "Built-in meow")
        current = self._settings_preset_name
        names = list(core.load_presets(APP_DIR))
        self.settings_preset_list.blockSignals(True)
        self.settings_preset_list.clear()
        for name in names:
            self.settings_preset_list.addItem(QListWidgetItem(name))
        row = names.index(current) if current in names else (
            0 if names else -1)
        self.settings_preset_list.setCurrentRow(row)
        self.settings_preset_list.blockSignals(False)
        self._settings_preset_changed(row)

    def _settings_preset_changed(self, row):
        names = list(core.load_presets(APP_DIR))
        self._settings_preset_name = (
            names[row] if 0 <= row < len(names) else None)
        rows = (core.get_preset_rows(APP_DIR, self._settings_preset_name)
                if self._settings_preset_name else None)
        self._set_settings_preset_rows(
            rows or [("00:00:00", "00:00:00")])
        enabled = self._settings_preset_name is not None
        for btn in (self.preset_up_btn, self.preset_down_btn,
                    self.preset_rename_btn,
                    self.preset_delete_settings_btn,
                    self.preset_edit_save_btn):
            btn.setEnabled(enabled)

    def _add_settings_preset_row(self, start="00:00:00", end="00:00:00"):
        row_widget = QWidget()
        row_widget.setObjectName("transparent")
        row = QHBoxLayout(row_widget)
        row.setContentsMargins(0, 0, 0, 0)
        start_edit, end_edit = QLineEdit(start), QLineEdit(end)
        for edit in (start_edit, end_edit):
            edit.setMaxLength(8)
            edit.setFixedWidth(110)
            edit.setAlignment(Qt.AlignmentFlag.AlignCenter)
            self._autopad_timecode(edit)
        remove_btn = QPushButton("-")
        soften_button(remove_btn)
        remove_btn.setObjectName("smallRound")
        remove_btn.setFixedSize(34, 34)
        remove_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        row.addWidget(QLabel("From"))
        row.addWidget(start_edit)
        row.addWidget(QLabel("to"))
        row.addWidget(end_edit)
        row.addWidget(remove_btn)
        row.addStretch(1)
        entry = (start_edit, end_edit, row_widget)
        self.settings_preset_inputs.append(entry)
        self.settings_preset_rows_layout.addWidget(row_widget)

        def _remove(_checked=False, entry=entry):
            if len(self.settings_preset_inputs) <= 1:
                entry[0].setText("00:00:00")
                entry[1].setText("00:00:00")
                return
            self.settings_preset_inputs.remove(entry)
            entry[2].setParent(None)
            entry[2].deleteLater()

        remove_btn.clicked.connect(_remove)
        return entry

    def _set_settings_preset_rows(self, rows):
        for _s, _e, widget in list(self.settings_preset_inputs):
            widget.setParent(None)
            widget.deleteLater()
        self.settings_preset_inputs = []
        for start, end in rows or [("00:00:00", "00:00:00")]:
            self._add_settings_preset_row(str(start), str(end))

    def _move_preset(self, delta):
        if not self._settings_preset_name:
            return
        core.move_preset(APP_DIR, self._settings_preset_name, delta)
        self._refresh_settings()
        self._refresh_presets()

    def _rename_preset(self):
        if not self._settings_preset_name:
            return
        name, ok = QInputDialog.getText(
            self, "Rename preset", "New preset name:",
            text=self._settings_preset_name)
        if not ok or not name.strip():
            return
        try:
            core.rename_preset(
                APP_DIR, self._settings_preset_name, name.strip())
        except ValueError as exc:
            QMessageBox.warning(self, "Rename preset", str(exc))
            return
        self._settings_preset_name = name.strip()
        self._refresh_settings()
        self._refresh_presets()

    def _delete_settings_preset(self):
        if not self._settings_preset_name:
            return
        answer = QMessageBox.question(
            self, "Delete preset",
            f"Delete preset '{self._settings_preset_name}'?",
            QMessageBox.StandardButton.Yes
            | QMessageBox.StandardButton.No,
            QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            return
        core.delete_preset(APP_DIR, self._settings_preset_name)
        self._settings_preset_name = None
        self._refresh_settings()
        self._refresh_presets()

    def _save_edited_preset(self):
        if not self._settings_preset_name:
            return
        rows = [(s.text(), e.text())
                for s, e, _ in self.settings_preset_inputs]
        try:
            core.edit_preset(APP_DIR, self._settings_preset_name, rows)
        except ValueError as exc:
            QMessageBox.warning(self, "Check preset timecodes", str(exc))
            return
        self._refresh_settings()
        self._refresh_presets()
        QMessageBox.information(
            self, "Preset saved",
            f"Preset '{self._settings_preset_name}' updated.")

    # -- start page (Auto Montage) -----------------------------------------
    def _build_start_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        self._page_margins(layout)
        layout.setSpacing(14)
        self._header(layout, "Auto Montage",
                     "Drop episode videos in, get a scrambled action montage. "
                     "Fully offline.")

        self.drop_label = QLabel(
            "Drag & drop video files here\n"
            "Each video becomes its own separate montage"
        )
        self.drop_label.setObjectName("dropZone")
        self.drop_label.setWordWrap(True)
        self.drop_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.drop_label.setMinimumHeight(170 if VERTICAL else 104)
        layout.addWidget(self.drop_label)

        open_btn = self._primary_button("Open Files…")
        open_btn.clicked.connect(self._open_files)
        layout.addWidget(open_btn)

        queue_label = QLabel("Queue")
        queue_label.setObjectName("section")
        layout.addWidget(queue_label)
        self.queue_list = QListWidget()
        self.queue_list.setMinimumHeight(92)
        layout.addWidget(self.queue_list, 1)
        queue_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        remove_btn = self._button("Remove Selected")
        remove_btn.clicked.connect(self._remove_selected)
        clear_btn = self._button("Clear Queue")
        clear_btn.clicked.connect(self._clear_queue)
        queue_row.addWidget(remove_btn)
        queue_row.addWidget(clear_btn)
        if not VERTICAL:
            queue_row.addStretch(1)
        layout.addLayout(queue_row)

        output_label = QLabel("Output Folder")
        output_label.setObjectName("section")
        layout.addWidget(output_label)
        output_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        self.output_label = QLabel("No output folder selected")
        self.output_label.setWordWrap(True)
        output_btn = self._button("Choose Output Folder…")
        output_btn.clicked.connect(self._choose_output)
        output_row.addWidget(self.output_label, 1)
        output_row.addWidget(output_btn)
        layout.addLayout(output_row)

        nav_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        back_btn = self._button("← Back")
        back_btn.clicked.connect(self._go_main)
        nav_row.addWidget(back_btn)
        if not VERTICAL:
            nav_row.addStretch(1)
        self.next_btn = self._primary_button("Next: Montage Options  →")
        self.next_btn.clicked.connect(
            lambda: self.stack.setCurrentWidget(self.page_options))
        nav_row.addWidget(self.next_btn)
        layout.addLayout(nav_row)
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
            badge = ("  ★ individual"
                     if path in self.per_video_options or
                     self.per_video_exclusion_rows.get(path) else "")
            self.queue_list.addItem(
                QListWidgetItem(f"{i}.  {path.name}{badge}"))
        if hasattr(self, "options_queue_list"):
            self._refresh_options_queue()
        self._refresh_main()
        self._refresh_selection()
        self.output_label.setText(
            str(self.output_dir) if self.output_dir
            else "No output folder selected")
        if hasattr(self, "settings_sound_label"):
            self.settings_sound_label.setText(
                "Custom sound" if self.settings.get("sound") == "custom"
                and (APP_DIR / "custom_sound.wav").is_file()
                else "Built-in meow")
        self.next_btn.setEnabled(bool(self.queue) and self.output_dir is not None)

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
            self, "Open episode videos", "",
            "Videos (*.mp4 *.mkv *.avi *.mov *.wmv *.flv *.webm *.m4v "
            "*.mpg *.mpeg *.ts *.m2ts *.3gp);;All files (*.*)")
        if files:
            self._add_files(files)

    def _remove_selected(self):
        rows = sorted({item.row() for item in
                       self.queue_list.selectedIndexes()}, reverse=True)
        for row in rows:
            if 0 <= row < len(self.queue):
                self.per_video_exclusion_rows.pop(self.queue[row], None)
                self.per_video_options.pop(self.queue[row], None)
                del self.queue[row]
        self._refresh_start()

    def _clear_queue(self):
        self.queue.clear()
        self.per_video_exclusion_rows.clear()
        self.per_video_options.clear()
        self._exclusion_target = None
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
        except core.MontageError as exc:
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

    # drag & drop (whole window)
    def dragEnterEvent(self, event):
        if event.mimeData().hasUrls():
            event.acceptProposedAction()

    def dropEvent(self, event):
        paths = [url.toLocalFile() for url in event.mimeData().urls()
                 if url.isLocalFile()]
        if not paths:
            return
        current = self.stack.currentWidget()
        if current is self.page_exclusion:
            return  # the editor widget handles its own drop (1 file)
        if current is self.page_selection:
            import exclude_core as _excl
            chosen = _excl.first_dropped_video(paths)
            if chosen is not None:
                self.selection_file = chosen
                self._refresh_selection()
                self._open_selection_editor()  # instantly open editor
            return
        if current in (self.page_main, self.page_start):
            self._add_files(paths)
            if self._require_output():
                self.stack.setCurrentWidget(self.page_start)

    # -- options page (full-screen redesign) ------------------------
    # Shared options at the top (unlabeled); list of videos to output;
    # click a video to edit its options individually (timestamps,
    # output time 5/10/Custom, checkboxes, presets). Individual
    # changes overwrite the shared options for that 1 video only.
    # There are NO global timestamps: each video has its own ranges,
    # none by default (auto-detect + library scan).
    def _length_controls(self, prefix):
        row = QGridLayout() if VERTICAL else QHBoxLayout()
        radio_5 = QRadioButton("5 Mins")
        radio_10 = QRadioButton("10 Mins")
        radio_custom = QRadioButton("Custom")
        spin = QDoubleSpinBox()
        spin.setRange(0.5, 60.0)
        spin.setSingleStep(0.5)
        spin.setDecimals(1)
        spin.setValue(3.0)
        spin.setSuffix(" mins")
        spin.setFixedWidth(110)
        spin.setEnabled(False)
        radio_5.setChecked(True)
        for i, radio in enumerate((radio_5, radio_10, radio_custom)):
            radio.setFont(QFont("Segoe UI", 14, QFont.Weight.Bold))
            if VERTICAL:
                row.addWidget(radio, 0, i)
            else:
                row.addWidget(radio)
        if VERTICAL:
            row.addWidget(spin, 1, 0, 1, 2)
        else:
            row.addWidget(spin)
            row.addStretch(1)
        setattr(self, f"{prefix}radio_5", radio_5)
        setattr(self, f"{prefix}radio_10", radio_10)
        setattr(self, f"{prefix}radio_custom", radio_custom)
        setattr(self, f"{prefix}custom_spin", spin)
        return row

    def _length_value(self, prefix) -> float:
        if getattr(self, f"{prefix}radio_10").isChecked():
            return 10.0
        if getattr(self, f"{prefix}radio_custom").isChecked():
            return float(getattr(self, f"{prefix}custom_spin").value())
        return 5.0

    def _set_length_controls(self, prefix, minutes):
        minutes = float(minutes)
        spin = getattr(self, f"{prefix}custom_spin")
        if minutes == 5.0:
            getattr(self, f"{prefix}radio_5").setChecked(True)
        elif minutes == 10.0:
            getattr(self, f"{prefix}radio_10").setChecked(True)
        else:
            getattr(self, f"{prefix}radio_custom").setChecked(True)
            spin.setValue(minutes)
        spin.setEnabled(
            getattr(self, f"{prefix}radio_custom").isChecked())

    def _shared_options(self) -> dict:
        return {
            "minutes": self._length_value(""),
            "review": self.review_check.isChecked(),
            "extra_checks": self._extra_checks_pref,
            "include_post_credits": self.post_credits_check.isChecked(),
            "include_full_video": self.full_video_check.isChecked(),
        }

    def _effective_video_options(self, path) -> dict:
        options = self._shared_options()
        override = self.per_video_options.get(path) or {}
        options.update(override)
        return options

    def _video_summary(self, path) -> str:
        options = self._effective_video_options(path)
        rows = [r for r in self.per_video_exclusion_rows.get(path) or []
                if tuple(r) != ("00:00:00", "00:00:00")]
        parts = [f"{core.format_minutes(options['minutes'])} min"]
        if rows:
            parts.append("★ timestamps " + ", ".join(
                f"{a}–{b}" for a, b in rows))
        else:
            parts.append("auto-detect + library scan")
        flags = [label for key, label in (
            ("review", "review"), ("extra_checks", "extra checks"),
            ("include_post_credits", "post-credits"),
            ("include_full_video", "full video")) if options.get(key)]
        if flags:
            parts.append(", ".join(flags))
        if path in self.per_video_options or rows:
            parts.append("★ individual")
        return "; ".join(parts)

    def _build_options_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        if VERTICAL:
            layout.setContentsMargins(20, 14, 20, 14)
        else:
            layout.setContentsMargins(24, 14, 24, 14)
        layout.setSpacing(8)
        self._header(
            layout, "Montage Length",
            "Note: individual changes overwrite the options above "
            "for that 1 video only. Each video is its own montage.")
        layout.addLayout(self._length_controls(""))
        checks_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        review_row, self.review_check = help_checkbox(
            "Review clips (off = fully automated)",
            "Review: before rendering each file, see thumbnail strips "
            "of the chosen clips and tick any to reject and replace.")
        extra_row, self.extra_check = help_checkbox(
            "Extra checks included",
            "Extra checks included: with custom timestamps, also scan "
            "the library for OP/ED. With NO custom timestamps the "
            "library scan always runs.")
        self.extra_check.setChecked(False)
        self.extra_check.toggled.connect(self._extra_check_toggled)
        post_row, self.post_credits_check = help_checkbox(
            "Include post-credits",
            "Keep post-credit scenes after a last-20% ED exclude "
            "(the ED itself is still excluded).")
        full_row, self.full_video_check = help_checkbox(
            "Include full video",
            "Skip all OP/ED checks; manual timestamps still apply.")
        for row in (review_row, extra_row, post_row, full_row):
            checks_row.addWidget(row)
        if not VERTICAL:
            checks_row.addStretch(1)
        layout.addLayout(checks_row)
        self.extra_status_label = QLabel("")
        self.extra_status_label.setWordWrap(True)
        layout.addWidget(self.extra_status_label)
        for radio in (self.radio_5, self.radio_10, self.radio_custom):
            radio.toggled.connect(self._shared_options_changed)
        self.custom_spin.valueChanged.connect(
            self._shared_options_changed)
        for check in (self.review_check, self.post_credits_check,
                      self.full_video_check):
            check.toggled.connect(self._shared_options_changed)

        # Full-width list of videos to output. The individual editor
        # is NOT shown here: clicking a file opens its own page.
        list_title = QLabel("Videos to Output")
        list_title.setObjectName("section")
        layout.addWidget(list_title)
        layout.addWidget(QLabel(
            "Click a video to edit its individual options."))
        self.options_queue_list = QListWidget()
        self.options_queue_list.setWordWrap(True)
        self.options_queue_list.setHorizontalScrollBarPolicy(
            Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.options_queue_list.currentRowChanged.connect(
            self._exclusion_target_changed)
        self.options_queue_list.itemClicked.connect(
            self._open_individual_page)
        layout.addWidget(self.options_queue_list, 1)
        button_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        back_btn = self._button("← Back")
        back_btn.clicked.connect(
            lambda: self.stack.setCurrentWidget(self.page_start))
        self.start_btn = self._primary_button("Start Montage")
        self.start_btn.clicked.connect(self._start_queue)
        button_row.addWidget(back_btn)
        if not VERTICAL:
            button_row.addStretch(1)
        button_row.addWidget(self.start_btn)
        layout.addLayout(button_row)
        return page

    def _build_individual_page(self):
        """Individual editing page: only shown after clicking a file
        in the Videos to Output list; Back returns to that list."""
        page = QWidget()
        layout = QVBoxLayout(page)
        if VERTICAL:
            layout.setContentsMargins(20, 14, 20, 14)
        else:
            layout.setContentsMargins(24, 14, 24, 14)
        layout.setSpacing(8)
        self._header(
            layout, "Individual Options",
            "Note: individual changes overwrite the shared options "
            "for that 1 video only.")
        right = layout
        self.exclusion_target_label = QLabel("No video selected")
        self.exclusion_target_label.setObjectName("section")
        self.exclusion_target_label.setWordWrap(True)
        right.addWidget(self.exclusion_target_label)
        right.addLayout(self._length_controls("edit_"))
        edit_checks = QVBoxLayout() if VERTICAL else QHBoxLayout()
        erow, self.edit_review_check = help_checkbox(
            "Review", "Review this video's clips before rendering.")
        xrow, self.edit_extra_check = help_checkbox(
            "Extra checks included",
            "With custom timestamps, also scan the library for OP/ED. "
            "No custom timestamps: library scan always runs.")
        prow, self.edit_post_credits_check = help_checkbox(
            "Include post-credits", "Keep post-credit scenes.")
        frow, self.edit_full_video_check = help_checkbox(
            "Include full video", "Skip all OP/ED checks for this video.")
        for row in (erow, xrow, prow, frow):
            edit_checks.addWidget(row)
        if not VERTICAL:
            edit_checks.addStretch(1)
        right.addLayout(edit_checks)
        excl_title = QLabel("Exclude Time Ranges  (optional)")
        excl_title.setObjectName("section")
        right.addWidget(excl_title)
        preset_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        preset_row.addWidget(QLabel("Preset:"))
        self.preset_combo = QComboBox()
        self.preset_combo.setMinimumWidth(120 if VERTICAL else 150)
        preset_row.addWidget(self.preset_combo, 1)
        self.preset_load_btn = self._button("Load Preset")
        self.preset_load_btn.clicked.connect(self._load_preset)
        self.preset_save_btn = self._button("Save Preset…")
        self.preset_save_btn.clicked.connect(self._save_preset)
        self.preset_delete_btn = self._button("Delete Preset")
        self.preset_delete_btn.clicked.connect(self._delete_preset)
        preset_row.addWidget(self.preset_load_btn)
        preset_row.addWidget(self.preset_save_btn)
        preset_row.addWidget(self.preset_delete_btn)
        right.addLayout(preset_row)
        excl_help = QLabel(
            "All rows 00:00:00 = auto-detect OP/ED/ads + library scan. "
            "Any range entered turns auto-detection OFF for this video. "
            "◎ marks a range visually with Exclude Maker.")
        excl_help.setWordWrap(True)
        right.addWidget(excl_help)
        panel = QWidget()
        panel.setObjectName("panel")
        self.exclusion_panel = panel
        panel_layout = QVBoxLayout(panel)
        panel_layout.setContentsMargins(14, 12, 14, 12)
        self.exclusion_rows_layout = QVBoxLayout()
        self.exclusion_rows_layout.setSpacing(8)
        panel_layout.addLayout(self.exclusion_rows_layout)
        add_row = QHBoxLayout()
        add_row_btn = QPushButton("+")
        soften_button(add_row_btn)
        add_row_btn.setObjectName("smallRound")
        add_row_btn.setToolTip("Add another exclusion range")
        add_row_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        add_row_btn.setFixedSize(34, 34)
        add_row_btn.clicked.connect(lambda: self._add_exclusion_row())
        add_row.addWidget(add_row_btn)
        add_row.addWidget(QLabel("Add another range"))
        add_row.addStretch(1)
        panel_layout.addLayout(add_row)
        panel_layout.addStretch(1)
        scroll = QScrollArea()
        self.exclusion_scroll = scroll
        scroll.setWidgetResizable(True)
        scroll.setWidget(panel)
        scroll.setMinimumHeight(110)
        right.addWidget(scroll, 1)
        self.clear_own_btn = self._button(
            "Reset This Video" if VERTICAL
            else "Reset This Video (use options above)")
        self.clear_own_btn.clicked.connect(self._clear_own_timestamps)
        self.clear_own_btn.setEnabled(False)
        right.addWidget(self.clear_own_btn)
        self.exclusion_inputs: list[tuple[QLineEdit, QLineEdit, QWidget]] = []
        self._add_exclusion_row()
        self._update_exclusion_panel_height()
        for radio in (self.edit_radio_5, self.edit_radio_10,
                      self.edit_radio_custom):
            radio.toggled.connect(self._editor_options_changed)
        self.edit_custom_spin.valueChanged.connect(
            self._editor_options_changed)
        for check in (self.edit_review_check, self.edit_extra_check,
                      self.edit_post_credits_check,
                      self.edit_full_video_check):
            check.toggled.connect(self._editor_options_changed)
        self._refresh_options_queue()
        self._refresh_presets()
        self._sync_extra_check()
        self._sync_editor()

        button_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        back_btn = self._button("← Back to Videos")
        back_btn.clicked.connect(self._close_individual_page)
        button_row.addWidget(back_btn)
        if not VERTICAL:
            button_row.addStretch(1)
        layout.addLayout(button_row)
        return page

    def _open_individual_page(self, item=None):
        row = self.options_queue_list.row(item) if item is not None \
            else self.options_queue_list.currentRow()
        if 0 <= row < len(self.queue):
            if self._exclusion_target != self.queue[row]:
                self._exclusion_target_changed(row)
            self._sync_editor()
            self._update_exclusion_target_label()
            self.stack.setCurrentWidget(self.page_individual)

    def _close_individual_page(self):
        self._save_current_exclusion_rows()
        self._refresh_options_queue(keep_selection=True)
        self._sync_extra_check()
        self.stack.setCurrentWidget(self.page_options)

    def _shared_options_changed(self, *_args):
        if getattr(self, "_syncing_options", False):
            return
        self.custom_spin.setEnabled(self.radio_custom.isChecked())
        if self._exclusion_target is not None and \
                self._exclusion_target not in self.per_video_options:
            self._sync_editor()
        self._refresh_options_queue(keep_selection=True)

    def _editor_options_changed(self, *_args):
        if getattr(self, "_syncing_options", False):
            return
        self.edit_custom_spin.setEnabled(
            self.edit_radio_custom.isChecked())
        path = self._exclusion_target
        if path is None:
            return
        self.per_video_options[path] = {
            "minutes": self._length_value("edit_"),
            "review": self.edit_review_check.isChecked(),
            "extra_checks": self.edit_extra_check.isChecked(),
            "include_post_credits":
                self.edit_post_credits_check.isChecked(),
            "include_full_video": self.edit_full_video_check.isChecked(),
        }
        self._refresh_options_queue(keep_selection=True)
        self._update_exclusion_target_label()

    def _sync_editor(self):
        """Mirror the selected video's effective options in the editor."""
        if not hasattr(self, "edit_radio_5"):
            return
        self._syncing_options = True
        try:
            path = self._exclusion_target
            options = (self._effective_video_options(path) if path
                       else self._shared_options())
            self._set_length_controls("edit_", options["minutes"])
            self.edit_review_check.setChecked(bool(options["review"]))
            self.edit_post_credits_check.setChecked(
                bool(options["include_post_credits"]))
            self.edit_full_video_check.setChecked(
                bool(options["include_full_video"]))
            custom = bool(path) and self._video_has_custom_timestamps(path)
            self.edit_extra_check.setEnabled(custom)
            self.edit_extra_check.setChecked(
                bool(options["extra_checks"]) if custom else True)
            enabled = path is not None
            for widget in (self.edit_radio_5, self.edit_radio_10,
                           self.edit_radio_custom, self.edit_review_check,
                           self.edit_post_credits_check,
                           self.edit_full_video_check,
                           self.preset_load_btn, self.preset_save_btn):
                widget.setEnabled(enabled)
            self.edit_custom_spin.setEnabled(
                enabled and self.edit_radio_custom.isChecked())
        finally:
            self._syncing_options = False
        self._update_exclusion_target_label()

    def _video_has_custom_timestamps(self, path) -> bool:
        rows = self.per_video_exclusion_rows.get(path) or []
        if path == self._exclusion_target and hasattr(
                self, "exclusion_inputs"):
            rows = self._current_exclusion_rows()
        return any(tuple(r) != ("00:00:00", "00:00:00") for r in rows)


    def _add_exclusion_row(self):
        row_widget = QWidget()
        row_widget.setObjectName("transparent")
        row_widget.setFixedHeight(44)
        row = QHBoxLayout(row_widget)
        row.setContentsMargins(0, 0, 0, 0)
        start_edit = QLineEdit("00:00:00")
        end_edit = QLineEdit("00:00:00")
        for edit in (start_edit, end_edit):
            edit.setMaxLength(8)
            edit.setFixedWidth(92 if VERTICAL else 110)
            edit.setAlignment(Qt.AlignmentFlag.AlignCenter)
            self._autopad_timecode(edit)
        target_btn = QPushButton("◎")
        soften_button(target_btn)
        target_btn.setObjectName("smallRound")
        target_btn.setToolTip(
            "Open Exclude Maker to mark this range on the video")
        target_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        target_btn.setFixedSize(34, 34)
        remove_btn = QPushButton("-")
        soften_button(remove_btn)
        remove_btn.setObjectName("smallRound")
        remove_btn.setToolTip("Remove this range")
        remove_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        remove_btn.setFixedSize(34, 34)
        row.addWidget(QLabel("From"))
        row.addWidget(start_edit)
        row.addWidget(QLabel("to"))
        row.addWidget(end_edit)
        row.addWidget(target_btn)
        row.addWidget(remove_btn)
        row.addStretch(1)
        row.setAlignment(Qt.AlignmentFlag.AlignVCenter)
        entry = (start_edit, end_edit, row_widget)
        self.exclusion_inputs.append(entry)
        start_edit.textChanged.connect(
            lambda _t: self._sync_extra_check())
        end_edit.textChanged.connect(
            lambda _t: self._sync_extra_check())
        self.exclusion_rows_layout.addWidget(row_widget)
        self._update_exclusion_panel_height()

        def _remove(_checked=False, entry=entry):
            if len(self.exclusion_inputs) <= 1:
                entry[0].setText("00:00:00")
                entry[1].setText("00:00:00")
                return
            self.exclusion_inputs.remove(entry)
            entry[2].setParent(None)
            entry[2].deleteLater()
            self._update_exclusion_panel_height()

        remove_btn.clicked.connect(_remove)
        target_btn.clicked.connect(
            lambda _checked=False, entry=entry: self._open_exclude_maker(entry))

    @staticmethod
    def _autopad_timecode(edit):
        """8 -> 08 automatically when leaving the field."""
        def _pad(edit=edit):
            padded = core.normalise_timecode_text(edit.text())
            if padded != edit.text():
                edit.setText(padded)
        edit.editingFinished.connect(_pad)

    @staticmethod
    def _is_zero_exclusion_row(entry):
        return (entry[0].text(), entry[1].text()) == ("00:00:00", "00:00:00")

    def _delete_exclusion_row(self, entry):
        self.exclusion_inputs = [
            e for e in self.exclusion_inputs if e is not entry]
        entry[2].setParent(None)
        entry[2].deleteLater()
        self._update_exclusion_panel_height()

    def _make_exclude_fill_callback(self, entry):
        """Exclude fills the current row, then a fresh 00:00:00 row
        appears below it and becomes the current row (Cat V0.12).

        Clicking Exclude again therefore fills that 2nd row (never
        overwriting the 1st filled row) and creates a 3rd 00:00:00
        row below, and so on. Exactly one trailing 00:00:00 row is
        kept: any other all-zero rows are removed, so duplicate
        empty rows never pile up.
        """
        current = {"entry": entry}

        def _fill(start, end):
            entry_now = current["entry"]
            if not any(e is entry_now for e in self.exclusion_inputs):
                # Row was removed while the dialog was open: fall
                # back to the trailing empty row, or make one.
                zeros = [e for e in self.exclusion_inputs
                         if self._is_zero_exclusion_row(e)]
                if zeros:
                    entry_now = zeros[-1]
                else:
                    self._add_exclusion_row()
                    entry_now = self.exclusion_inputs[-1]
            start_text, end_text = excl.range_to_timecode_texts(start, end)
            entry_now[0].setText(start_text)
            entry_now[1].setText(end_text)
            # Keep exactly one trailing 00:00:00 row: drop every
            # other all-zero row, then add the fresh row below.
            for other in list(self.exclusion_inputs):
                if other is not entry_now and \
                        self._is_zero_exclusion_row(other):
                    self._delete_exclusion_row(other)
            if self._is_zero_exclusion_row(entry_now):
                # Degenerate 00:00:00-00:00:00 range: it is itself
                # the one empty row; next Exclude refills it.
                current["entry"] = entry_now
                return
            self._add_exclusion_row()
            current["entry"] = self.exclusion_inputs[-1]
            scroll = getattr(self, "exclusion_scroll", None)
            if scroll is not None:
                new_widget = current["entry"][2]
                QTimer.singleShot(
                    0, lambda: scroll.ensureWidgetVisible(new_widget))

        return _fill

    def _open_exclude_maker(self, entry):
        """Target button: in-app Exclude Maker fills this row's times,
        then a new 00:00:00 row below it takes the next Exclude."""
        from exclude_maker import ExcludeMakerDialog
        _fill = self._make_exclude_fill_callback(entry)

        dialog = ExcludeMakerDialog(
            APP_DIR, self.ffmpeg, self.ffprobe, APP_DIR / "library",
            on_range=_fill,
            initial_file=(self._exclusion_target
                          if self._exclusion_target is not None
                          else self.queue[0] if self.queue else None),
            parent=self)
        self._show_editor_dialog(dialog)

    def _update_exclusion_panel_height(self):
        rows = max(1, len(getattr(self, "exclusion_inputs", [])))
        panel = getattr(self, "exclusion_panel", None)
        if panel is not None:
            panel.setMinimumHeight(rows * 52 + 76)


    # -- Extra checks rule --------------------------------------------------
    def _has_custom_timestamps(self) -> bool:
        return any(self._video_has_custom_timestamps(path)
                   for path in self.queue)

    def _extra_check_toggled(self, checked):
        if self.extra_check.isEnabled():
            self._extra_checks_pref = bool(checked)
            self._shared_options_changed()

    def _sync_extra_check(self):
        if not hasattr(self, "extra_check"):
            return
        custom = self._has_custom_timestamps()
        self.extra_check.blockSignals(True)
        if custom:
            self.extra_check.setEnabled(True)
            self.extra_check.setChecked(self._extra_checks_pref)
            self.extra_status_label.setText(
                "Custom timestamps set on a video: Extra checks adds "
                "the library OP/ED scan on top of its ranges.")
        else:
            self.extra_check.setChecked(True)
            self.extra_check.setEnabled(False)
            self.extra_status_label.setText(
                "No custom timestamps: library OP/ED scan always runs "
                "(Extra checks is only an option with custom "
                "timestamps).")
        self.extra_check.blockSignals(False)
        if hasattr(self, "edit_extra_check"):
            self._sync_editor()

    def _current_exclusion_rows(self):
        return [(a.text(), b.text()) for a, b, _ in self.exclusion_inputs]

    def _set_exclusion_rows(self, rows):
        for _a, _b, widget in list(self.exclusion_inputs):
            widget.setParent(None)
            widget.deleteLater()
        self.exclusion_inputs = []
        for start, end in rows or [("00:00:00", "00:00:00")]:
            self._add_exclusion_row()
            self.exclusion_inputs[-1][0].setText(str(start))
            self.exclusion_inputs[-1][1].setText(str(end))
        self._update_exclusion_panel_height()

    def _save_current_exclusion_rows(self):
        rows = self._current_exclusion_rows()
        if self._exclusion_target is not None:
            if any(tuple(r) != ("00:00:00", "00:00:00") for r in rows):
                self.per_video_exclusion_rows[
                    self._exclusion_target] = rows
            else:
                self.per_video_exclusion_rows.pop(
                    self._exclusion_target, None)
        return rows

    def _refresh_options_queue(self, keep_selection=False):
        if not hasattr(self, "options_queue_list"):
            return
        if self._exclusion_target not in self.queue:
            self._exclusion_target = self.queue[0] if self.queue else None
        current = self._exclusion_target
        self.options_queue_list.blockSignals(True)
        self.options_queue_list.clear()
        for i, path in enumerate(self.queue, start=1):
            item = QListWidgetItem(
                f"{i}.  {path.name}\n      {self._video_summary(path)}")
            self.options_queue_list.addItem(item)
        if current in self.queue:
            self.options_queue_list.setCurrentRow(
                self.queue.index(current))
        self.options_queue_list.blockSignals(False)
        self._update_exclusion_target_label()

    def _update_exclusion_target_label(self):
        if not hasattr(self, "exclusion_target_label"):
            return
        path = self._exclusion_target
        if path is None:
            self.exclusion_target_label.setText(
                "No video selected — add videos first")
            self.clear_own_btn.setEnabled(False)
            return
        # Unsaved edits count too: timestamps filled/typed on this
        # page live only in exclusion_inputs until the page closes,
        # so checking saved rows alone left Reset disabled (greyed
        # out, click did nothing) after a timestamp-only edit.
        current_rows = (self._current_exclusion_rows()
                        if hasattr(self, "exclusion_inputs") else [])
        individual = (path in self.per_video_options or
                      bool(self.per_video_exclusion_rows.get(path)) or
                      len(current_rows) > 1 or
                      any(tuple(r) != ("00:00:00", "00:00:00")
                          for r in current_rows))
        self.exclusion_target_label.setText(
            f"Editing: {path.name}"
            + ("  ★ individual options" if individual else ""))
        # Reset is always clickable while a video is selected; it
        # is idempotent when there is nothing individual to clear.
        self.clear_own_btn.setEnabled(True)

    def _exclusion_target_changed(self, row):
        self._save_current_exclusion_rows()
        if 0 <= row < len(self.queue):
            self._exclusion_target = self.queue[row]
        else:
            self._exclusion_target = None
        rows = (self.per_video_exclusion_rows.get(self._exclusion_target)
                if self._exclusion_target else None)
        self._set_exclusion_rows(rows or [("00:00:00", "00:00:00")])
        self._sync_editor()
        self._refresh_options_queue(keep_selection=True)
        self._refresh_start()
        self._sync_extra_check()

    def _clear_own_timestamps(self):
        """Reset This Video: clear its timestamps back to a single
        00:00:00 row and drop its individual options, so the shared
        options above apply again (Cat V0.12)."""
        if self._exclusion_target is None:
            return
        self.per_video_exclusion_rows.pop(self._exclusion_target, None)
        self.per_video_options.pop(self._exclusion_target, None)
        # Single empty row, whatever was there (filled rows plus the
        # trailing 00:00:00 row from Exclude Maker included).
        self._set_exclusion_rows([("00:00:00", "00:00:00")])
        # Options back to shared; _sync_editor's guard stops the
        # widget signals recreating per-video options while syncing.
        self._sync_editor()
        self._refresh_options_queue(keep_selection=True)
        self._refresh_start()
        self._sync_extra_check()
        self._update_exclusion_target_label()

    def _refresh_presets(self):
        if not hasattr(self, "preset_combo"):
            return
        current = self.preset_combo.currentText()
        names = list(core.load_presets(APP_DIR))
        self.preset_combo.blockSignals(True)
        self.preset_combo.clear()
        self.preset_combo.addItems(names)
        if current in names:
            self.preset_combo.setCurrentText(current)
        self.preset_combo.blockSignals(False)
        enabled = bool(names)
        self.preset_load_btn.setEnabled(enabled)
        self.preset_delete_btn.setEnabled(enabled)

    def _load_preset(self):
        name = self.preset_combo.currentText()
        rows = core.get_preset_rows(APP_DIR, name) if name else None
        if rows is None:
            QMessageBox.information(
                self, "No preset", "Save a timestamp preset first.")
            return
        self._set_exclusion_rows(rows)
        self._save_current_exclusion_rows()
        self._sync_editor()
        self._refresh_options_queue(keep_selection=True)
        self._update_exclusion_target_label()
        self._refresh_start()
        self._sync_extra_check()

    def _save_preset(self):
        name, ok = QInputDialog.getText(
            self, "Save preset timestamps", "Preset name:")
        if not ok or not name.strip():
            return
        try:
            core.save_preset(APP_DIR, name.strip(),
                             self._current_exclusion_rows())
        except ValueError as exc:
            QMessageBox.warning(self, "Check exclusion timecodes", str(exc))
            return
        self._refresh_presets()
        self.preset_combo.setCurrentText(name.strip())
        QMessageBox.information(
            self, "Preset saved", f"Preset '{name.strip()}' saved.")

    def _delete_preset(self):
        name = self.preset_combo.currentText()
        if not name:
            return
        answer = QMessageBox.question(
            self, "Delete preset", f"Delete preset '{name}'?",
            QMessageBox.StandardButton.Yes
            | QMessageBox.StandardButton.No,
            QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            return
        core.delete_preset(APP_DIR, name)
        self._refresh_presets()

    # -- review page -------------------------------------------------------
    def _build_review_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        self._page_margins(layout)
        layout.setSpacing(12)
        self._header(layout, "Review Clips",
                     "Tick any clips to reject, then replace them or render.")
        review_help = QLabel("?  Reject checkboxes: ticked clips are "
                             "replaced with other action clips.")
        review_help.setToolTip(
            "Tick a clip's reject checkbox to swap it for another "
            "qualifying clip before rendering.")
        layout.addWidget(review_help)
        self.review_file_label = QLabel("")
        self.review_file_label.setObjectName("section")
        self.review_file_label.setWordWrap(True)
        layout.addWidget(self.review_file_label)

        self.review_grid_host = QWidget()
        self.review_grid_host.setObjectName("transparent")
        self.review_grid = QGridLayout(self.review_grid_host)
        self.review_grid.setSpacing(12)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setWidget(self.review_grid_host)
        layout.addWidget(scroll, 1)

        button_row = QVBoxLayout() if VERTICAL else QHBoxLayout()
        replace_btn = self._button("Reject Ticked & Replace")
        replace_btn.clicked.connect(self._review_replace)
        render_btn = self._primary_button("Render This File")
        render_btn.clicked.connect(self._review_proceed)
        cancel_btn = self._button("Cancel Queue")
        cancel_btn.clicked.connect(self._cancel_queue)
        button_row.addWidget(cancel_btn)
        if not VERTICAL:
            button_row.addStretch(1)
        button_row.addWidget(replace_btn)
        button_row.addWidget(render_btn)
        layout.addLayout(button_row)
        return page

    def _show_review(self, payload):
        self._review_payload = payload
        self._populate_review_grid()
        self.stack.setCurrentWidget(self.page_review)

    def _populate_review_grid(self):
        payload = self._review_payload
        source, picks = payload["source"], payload["picks"]
        self.review_file_label.setText(
            f"{source.name} — {len(picks)} clips chosen. "
            f"Tick clips to reject.")
        while self.review_grid.count():
            item = self.review_grid.takeAt(0)
            if item.widget():
                item.widget().deleteLater()
        self._review_checks = []
        columns = 2 if VERTICAL else 4
        for i, pick in enumerate(picks):
            cell = QWidget()
            cell.setObjectName("panel")
            cell.setFixedWidth(208)
            cell_layout = QVBoxLayout(cell)
            cell_layout.setContentsMargins(8, 8, 8, 8)
            thumb_label = QLabel("…")
            thumb_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
            thumb_label.setMinimumSize(180, 102)
            thumb_path = self._thumb_dir / f"thumb-{i:03d}.jpg"
            made = core.extract_thumbnail(
                source, pick.start + 2.5, thumb_path, self.ffmpeg)
            if made is not None:
                pix = QPixmap(str(made))
                if not pix.isNull():
                    thumb_label.setPixmap(pix.scaled(
                        180, 102, Qt.AspectRatioMode.KeepAspectRatio,
                        Qt.TransformationMode.SmoothTransformation))
            cell_layout.addWidget(thumb_label)
            check = QCheckBox(
                f"#{i + 1}  {core.format_timecode(pick.start)}  reject")
            cell_layout.addWidget(check)
            self._review_checks.append(check)
            self.review_grid.addWidget(cell, i // columns, i % columns)

    def _review_replace(self):
        payload = self._review_payload
        rejected = [i for i, check in enumerate(self._review_checks)
                    if check.isChecked()]
        if not rejected:
            QMessageBox.information(
                self, "Nothing ticked",
                "Tick the clips you want to reject first.")
            return
        new_picks, repeats = core.replace_rejected(
            payload["picks"], rejected, payload["candidates"],
            payload["info"].duration)
        payload["picks"] = new_picks
        payload["repeats"] = repeats
        self._populate_review_grid()

    def _review_proceed(self):
        payload = self._review_payload
        rejected = [i for i, check in enumerate(self._review_checks)
                    if check.isChecked()]
        if rejected:
            picks, repeats = core.replace_rejected(
                payload["picks"], rejected, payload["candidates"],
                payload["info"].duration)
        else:
            picks = payload["picks"]
            repeats = sum(1 for p in picks
                          if p.kind in ("offset", "repeat"))
        self.stack.setCurrentWidget(self.page_progress)
        if self.worker is not None:
            self.worker.answer_review((picks, repeats))

    # -- progress page -----------------------------------------------------
    def _build_progress_page(self):
        page = QWidget()
        layout = QVBoxLayout(page)
        self._page_margins(layout)
        layout.setSpacing(16)
        self._header(layout, "Making Montages…", "Please keep this window open.")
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
        self._page_margins(layout)
        layout.setSpacing(16)
        paw = QLabel()
        paw.setPixmap(_paw_pixmap(120, ORANGE))
        paw.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(paw)
        title = QLabel("Completed")
        title.setObjectName("completedTitle")
        title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(title)
        self.completed_summary = QLabel("")
        self.completed_summary.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.completed_summary.setWordWrap(True)
        layout.addWidget(self.completed_summary)
        self.completed_hint = QLabel(
            "Double-click an output name to open it in your player")
        self.completed_hint.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.completed_hint.setVisible(False)
        layout.addWidget(self.completed_hint)
        self.completed_list = QListWidget()
        self.completed_list.setVisible(False)
        self.completed_list.itemDoubleClicked.connect(
            self._open_completed_item)
        layout.addWidget(self.completed_list)
        layout.addStretch(1)
        row = QVBoxLayout() if VERTICAL else QHBoxLayout()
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
        if not VERTICAL:
            row.addStretch(1)
        row.addWidget(open_folder_btn)
        row.addWidget(self.redo_btn)
        row.addWidget(continue_btn)
        row.addWidget(quit_btn)
        if not VERTICAL:
            row.addStretch(1)
        layout.addLayout(row)
        return page

    def _set_completed_results(self, entries):
        """Fill Completed list from (text, output_path|None)."""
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
        self.completed_list.setVisible(bool(entries))

    def _open_completed_item(self, item):
        """Double-click Completed output name -> default player."""
        if item is None:
            return False
        raw = item.data(Qt.ItemDataRole.UserRole)
        if not raw:
            return False
        path = Path(raw)
        if not path.is_file():
            QMessageBox.information(
                self, "File not found",
                f"That output is no longer there:\n{path}")
            return False
        return open_output_file(path)

    def _open_output_folder(self):
        if self.output_dir is not None and Path(self.output_dir).is_dir():
            QDesktopServices.openUrl(
                QUrl.fromLocalFile(str(self.output_dir)))

    def _continue_to_start(self):
        self.queue.clear()
        self.per_video_exclusion_rows.clear()
        self.per_video_options.clear()
        self._exclusion_target = None
        if hasattr(self, "exclusion_inputs"):
            self._set_exclusion_rows([("00:00:00", "00:00:00")])
        self._go_main()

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
        self._save_current_exclusion_rows()
        try:
            per_file_ranges = {}
            for path in self.queue:
                own = self.per_video_exclusion_rows.get(path)
                if own:
                    ranges = core.normalise_user_ranges(own)
                    if ranges:
                        per_file_ranges[path] = ranges
        except ValueError as exc:
            QMessageBox.warning(self, "Check exclusion timecodes", str(exc))
            return
        shared = self._shared_options()
        per_file_minutes = {
            path: opts["minutes"]
            for path, opts in self.per_video_options.items()
            if path in self.queue and "minutes" in opts}
        per_file_options = {
            path: {k: v for k, v in opts.items() if k != "minutes"}
            for path, opts in self.per_video_options.items()
            if path in self.queue}
        if core.has_varied_settings(
                self.queue, per_file_ranges, per_file_minutes,
                shared["minutes"], per_file_options):
            lines = core.queue_settings_lines(
                self.queue, None, per_file_ranges, shared["minutes"],
                per_file_minutes, per_file_options)
            answer = QMessageBox.question(
                self, "Confirm queue settings",
                "Some videos have individual options.\n\n"
                + "\n".join(lines)
                + "\n\nStart the montage queue?",
                QMessageBox.StandardButton.Yes
                | QMessageBox.StandardButton.No,
                QMessageBox.StandardButton.Yes)
            if answer != QMessageBox.StandardButton.Yes:
                return
        self._last_run = {
            "output_dir": self.output_dir,
            "minutes": shared["minutes"],
            "user_ranges": [],
            "review_enabled": shared["review"],
            "extra_checks": shared["extra_checks"],
            "include_post_credits": shared["include_post_credits"],
            "include_full_video": shared["include_full_video"],
            "per_file_user_ranges": per_file_ranges or None,
            "per_file_minutes": per_file_minutes or None,
            "per_file_options": per_file_options or None,
            "range_selection": None,
        }
        self._launch_worker(list(self.queue))

    def _launch_worker(self, sources):
        run = self._last_run or {}
        self.worker = MontageWorker(
            list(sources), run.get("output_dir", self.output_dir),
            run.get("minutes", 5), run.get("user_ranges", []),
            self.ffmpeg, self.ffprobe,
            review_enabled=run.get("review_enabled", False), parent=self,
            extra_checks=run.get("extra_checks", False),
            include_post_credits=run.get("include_post_credits", False),
            include_full_video=run.get("include_full_video", False),
            library_dir=APP_DIR / "library",
            per_file_user_ranges=run.get("per_file_user_ranges"),
            range_selection=run.get("range_selection"),
            per_file_minutes=run.get("per_file_minutes"),
            per_file_options=run.get("per_file_options"))
        self.worker.progress.connect(self._on_progress)
        self.worker.review_requested.connect(self._show_review)
        self.worker.finished_queue.connect(self._on_queue_finished)
        self.progress_bar.setValue(0)
        self.progress_label.setText("Starting…")
        self.stack.setCurrentWidget(self.page_progress)
        if not self.isMinimized():
            self.raise_()
            self.activateWindow()
        self.worker.start()

    def _redo_failed_exports(self):
        """Re-run only the failed files, with the same settings."""
        if not self._failed_sources or self._last_run is None:
            return
        if self.worker is not None and self.worker.isRunning():
            return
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
            self._go_main()
            return
        entries = []
        for r in result.successes:
            entries.append(
                (f"✓  {r.output.name if r.output else r.source.name}",
                 r.output))
        for r in result.failures:
            entries.append((f"✗  {r.source.name} — {r.error}", None))
        if not entries:
            entries.append(("Nothing was processed.", None))
        self._set_completed_results(entries)
        self._failed_sources = result.failed_sources
        self.redo_btn.setVisible(bool(self._failed_sources))
        self.redo_btn.setEnabled(bool(self._failed_sources))
        for btn in (self.completed_open_btn,
                    self.completed_continue_btn,
                    self.completed_quit_btn):
            btn.setEnabled(True)
        self.stack.setCurrentWidget(self.page_completed)
        # Export may have run minimized / behind other windows: the
        # Completed screen must come back responsive (Cat V0.06).
        if not self.isMinimized():
            self.raise_()
            self.activateWindow()
        play_sound(self._sound_path())  # once, when the whole queue finishes

    def closeEvent(self, event):
        if self.worker is not None and self.worker.isRunning():
            self.worker.cancel()
            self.worker.wait(5000)
        shutil.rmtree(self._thumb_dir, ignore_errors=True)
        super().closeEvent(event)


def main():
    os.environ.setdefault(
        "QT_FFMPEG_DECODING_HW_DEVICE_TYPES", "d3d11va,dxva2,cuda")
    app = QApplication(sys.argv)
    app.setApplicationName(APP_DISPLAY_NAME)
    # ? help after 1.5s hover; round icon buttons after 2s.
    app.setStyle(HelpTooltipStyle(app.style()))
    app.setStyleSheet(STYLESHEET + VERTICAL_STYLESHEET
                      if VERTICAL else STYLESHEET)
    window = MainWindow()
    window.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
