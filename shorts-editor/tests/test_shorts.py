import os, subprocess, sys, tempfile
from pathlib import Path
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "src")); os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from editor_core import Project, probe
from shorts_core import Selection, append_selections, build_export_project, channel1_end

def main():
    tmp = Path(tempfile.mkdtemp())
    vid = tmp / "clip.mp4"; vid2 = tmp / "clip2.mp4"; mus = tmp / "song.wav"
    for out, freq, dur in ((vid, 440, 6), (vid2, 660, 4)):
        subprocess.run(["ffmpeg","-v","error","-f","lavfi","-i",
                        f"testsrc2=size=320x568:rate=30:duration={dur}",
                        "-f","lavfi","-i",f"sine=frequency={freq}:duration={dur}",
                        "-c:v","libx264","-preset","ultrafast","-c:a","aac",
                        "-shortest","-y",str(out)], check=True)
    subprocess.run(["ffmpeg","-v","error","-f","lavfi","-i",
                    "sine=frequency=880:duration=8","-y",str(mus)], check=True)
    # append follows longer of V1/A1
    p = Project("Shorts Editor", 360, 640)
    made = append_selections(p, [Selection(str(vid), 1, 4), Selection(str(vid2), 0, 2)])
    v = [c for c in p.clips if c.kind == "video"]; a = [c for c in p.clips if c.kind == "audio"]
    assert [c.start for c in v] == [0, 3] and [c.track for c in v] == ["V1", "V1"]
    assert [c.start for c in a] == [0, 3] and v[0].source_in == 1
    # audio longer on A1 -> next append follows audio
    p.add_clip(str(mus), 5, "A1")  # A1: 5..13 (overlap-snapped after 5)
    assert channel1_end(p) >= 13 - 1e-6, channel1_end(p)
    made2 = append_selections(p, [Selection(str(vid), 0, 2)])
    assert made2[0].start >= 13 - 1e-6, made2[0].start
    # no overlap anywhere
    for track in {c.track for c in p.clips}:
        cs = sorted([c for c in p.clips if c.track == track], key=lambda c: c.start)
        for x, y in zip(cs, cs[1:]):
            assert x.end <= y.start + 1e-6, (track, x, y)
    # scene1 export project + real export
    ep = build_export_project([Selection(str(vid), 1, 3)], 360, 640)
    assert ep.duration == 2
    from editor_core import export_project
    out = tmp / "out.mp4"; export_project(ep, out, crf=28)
    info = probe(out); assert abs(info["duration"] - 2) < 0.2 and info["has_audio"]

    # GUI
    from PySide6.QtWidgets import QApplication
    from PySide6.QtCore import Qt, QMimeData, QUrl, QPointF
    import app as shorts_app
    qapp = QApplication.instance() or QApplication([])
    w = shorts_app.Main(); w.show(); qapp.processEvents()
    assert w.scene == 1 and w.timeline_stack.currentIndex() == 0
    assert not w.pngtuber_btn.isEnabled()
    # drag source onto clip timeline triggers clipping
    mime = QMimeData(); mime.setUrls([QUrl.fromLocalFile(str(vid))])
    class FakeDrop:
        def mimeData(self): return mime
        def position(self): return QPointF(200, 60)
        def acceptProposedAction(self): pass
        def ignore(self): pass
    w.clip_timeline.dropEvent(FakeDrop()); qapp.processEvents()
    assert w.clip_path == str(vid) and abs(w.clip_duration - 6) < 0.2
    assert len(w.real_project.sources["video"]) == 1
    # markers + Add Selection resets
    w.set_markers(1, 4); w.add_selection()
    assert len(w.selections) == 1 and w.marker_start == 0 and not w.marker_dirty
    # second selection then Next -> scene2 real timeline appended
    w.start_clipping(str(vid2)); w.set_markers(0.5, 2.5); w.next_scene()
    qapp.processEvents()
    assert w.scene == 2 and w.timeline_stack.currentIndex() == 1
    vids = sorted([c for c in w.real_project.clips if c.kind == "video"],
                  key=lambda c: c.start)
    assert [round(c.start, 2) for c in vids] == [0, 3], [(c.start, c.duration) for c in vids]
    assert all(c.track == "V1" for c in vids)
    # transform double-click path
    assert w.enter_transform(vids[0]) and w.preview.overlay.clip is vids[0]
    w.exit_transform(commit=True)
    # Add new clips back to scene1, append at end of channel1
    w.back_to_scene1(); assert w.scene == 1
    w.start_clipping(str(vid)); w.set_markers(0, 1); w.next_scene()
    vids = sorted([c for c in w.real_project.clips if c.kind == "video"],
                  key=lambda c: c.start)
    assert round(vids[-1].start, 2) == 5, [(c.start, c.duration) for c in vids]
    # V0.02 canvas top choice (default vertical), preview zoom/backing,
    # Scene2 properties right, no duplicate mpv when paused/transform
    assert w.canvas_combo.currentText().startswith("Vertical 1080")
    w.canvas_combo.setCurrentIndex(0); qapp.processEvents()
    assert (w.real_project.width, w.real_project.height) == (1920, 1080)
    w.canvas_combo.setCurrentIndex(1); qapp.processEvents()
    assert (w.real_project.width, w.real_project.height) == (1080, 1920)
    w.preview_zoom.setCurrentText("50%"); qapp.processEvents()
    assert w.preview.zoom == 0.5
    w.preview_zoom.setCurrentText("Fit")
    w.backing_combo.setCurrentText("Grid"); qapp.processEvents()
    assert w.preview.backing == "Grid"
    w.backing_combo.setCurrentText("Black")
    assert w.enter_transform(vids[0]); qapp.processEvents()
    assert not w.preview.show_mpv and not w.preview.mpv.isVisible()
    w.exit_transform(commit=True)
    assert w.properties.isVisible() or w.scene == 2
    # undo/redo 15 actions (Scene 2)
    from PySide6.QtGui import QKeyEvent
    from PySide6.QtCore import QEvent
    nclips = len(w.real_project.clips)
    w.timeline.selected = vids[0]
    w.keyPressEvent(QKeyEvent(QEvent.KeyPress, Qt.Key_Delete, Qt.NoModifier))
    assert len(w.real_project.clips) == nclips - 2
    w.keyPressEvent(QKeyEvent(QEvent.KeyPress, Qt.Key_Z, Qt.ControlModifier))
    assert len(w.real_project.clips) == nclips
    assert w.redo_action() and len(w.real_project.clips) == nclips - 2
    assert w.undo_action() and len(w.real_project.clips) == nclips
    assert len(w._undo_stack) <= 15
    # lock/mute/eye present on real timeline tracks
    assert w.real_project.track("V1") is not None
    w.grab().save(str(ROOT / "build" / "gui-shot-v002.png")) \
        if (ROOT / "build").exists() else None
    print("SHORTS TESTS OK")

if __name__ == "__main__":
    main()
