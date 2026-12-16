"""Headless tests: queue, templates, undo, unique output, render first-frame."""
import json, subprocess, sys, tempfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
import core
from core import Job, Layer, Queue, TemplateStore, UndoStack

def test_queue():
    q = Queue(); q.add(["a.mp4", "b.txt", "c.mkv", "d.mov"])
    assert [Path(j.path).name for j in q.jobs] == ["a.mp4", "c.mkv", "d.mov"]
    q.move(0, 2); assert [Path(j.path).name for j in q.jobs] == ["c.mkv", "d.mov", "a.mp4"]
    q.move(2, 0); q.remove(1)
    assert [Path(j.path).name for j in q.jobs] == ["a.mp4", "d.mov"]
    print("queue ok")

def test_undo():
    u = UndoStack()
    for i in range(15): u.push(i)
    assert len(u.stack) == 10
    assert u.undo(99) == 14 and u.redo(14) == 99
    u.reset(); assert u.undo(1) is None
    print("undo ok")

def test_templates(tmp):
    store = TemplateStore(Path(tmp) / "templates")
    img = Path(tmp) / "pic.png"; img.write_bytes(b"\x89PNG fake")
    layers = [Layer(kind="base", name="(Base Layer)"),
              Layer(kind="text", name="Text", text="HELLO", outline_width=6),
              Layer(kind="solid", name="Solid", shape="curve_right"),
              Layer(kind="image", name="pic.png", image_path=str(img))]
    a = store.save("My Template", layers)
    b = store.save("My Template", layers)  # never overwrite
    assert (a, b) == ("My Template", "My Template 01"), (a, b)
    loaded = store.load(a)
    assert [l.kind for l in loaded] == ["text", "solid", "image"]  # base excluded
    assert Path(loaded[2].image_path).is_file()
    c = store.rename(b, "My Template")     # duplicate -> suffixed
    assert c == "My Template 02", c
    store.sort("az"); assert store.names() == sorted(store.names(), key=str.lower)
    store.reorder(list(reversed(store.names())))
    store.delete(c); assert c not in store.names()
    print("templates ok", store.names())

def test_unique(tmp):
    d = Path(tmp); (d / "clip.mp4").write_bytes(b"x"); (d / "clip 01.mp4").write_bytes(b"x")
    assert core.unique_output(d, "clip").name == "clip 02.mp4"
    print("unique ok")

def test_render(tmp):
    tmp = Path(tmp)
    src = tmp / "src.mp4"
    # 3s red video + sine audio, 320x240@10fps
    subprocess.run(["ffmpeg", "-y", "-f", "lavfi", "-i", "color=c=red:s=320x240:r=10:d=3",
                    "-f", "lavfi", "-i", "sine=frequency=440:d=3", "-shortest",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", str(src)],
                   capture_output=True, check=True)
    info = core.probe(src); assert info["width"] == 320 and abs(info["duration"] - 3) < 0.3, info
    assert core.has_audio(src)
    peaks = core.waveform_peaks("ffmpeg", src); assert len(peaks) > 100 and max(peaks) > 0.1
    # green thumbnail composite png
    thumb = tmp / "thumb.png"
    subprocess.run(["ffmpeg", "-y", "-f", "lavfi", "-i", "color=c=green:s=320x240", "-frames:v", "1", str(thumb)],
                   capture_output=True, check=True)
    job = Job(str(src), trim_start=1.0, trim_end=2.0, duration=3.0, width=320, height=240, fps=10)
    job.frame_time = 5.0; job.clamp_frame(); assert job.frame_time < 2.0
    dest = tmp / "out.mp4"
    cmd = core.render_cmd("ffmpeg", job, dest, thumb_png=str(thumb), has_audio_flag=True)
    r = subprocess.run(cmd, capture_output=True, text=True)
    assert r.returncode == 0, r.stderr[-2000:]
    out = core.probe(dest)
    # 1s trimmed + 1 frame @10fps = 1.1s
    assert abs(out["duration"] - 1.1) < 0.25, out
    # first frame green, second frame red: sample mean colour via ffmpeg signalstats/crop+avg
    def frame_rgb(t):
        raw = subprocess.run(["ffmpeg", "-v", "error", "-ss", str(t), "-i", str(dest),
                              "-frames:v", "1", "-vf", "scale=1:1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                             capture_output=True, check=True).stdout
        return tuple(raw[:3])
    f0, f1 = frame_rgb(0), frame_rgb(0.5)
    assert f0[1] > 100 and f0[0] < 80, f"first frame not green: {f0}"
    assert f1[0] > 150 and f1[1] < 80, f"later frame not red: {f1}"
    # skipped = trim only
    job.skipped = True; dest2 = tmp / "out2.mp4"
    r = subprocess.run(core.render_cmd("ffmpeg", job, dest2, thumb_png=str(thumb), has_audio_flag=True),
                       capture_output=True, text=True)
    assert r.returncode == 0, r.stderr[-2000:]
    assert abs(core.probe(dest2)["duration"] - 1.0) < 0.25
    print("render ok first-frame green, then red; durations", out["duration"])

if __name__ == "__main__":
    test_queue(); test_undo()
    with tempfile.TemporaryDirectory() as tmp:
        test_templates(tmp); test_unique(tmp); test_render(tmp)
    print("ALL PASS")
