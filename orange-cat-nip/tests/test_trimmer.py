"""Unit tests for trimmer_core (no ffmpeg needed except naming/fs)."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))

import trimmer_core as core
from trimmer_core import Segment

passed = failed = 0


def check(name, cond):
    global passed, failed
    if cond:
        passed += 1
        print(f"  ok  {name}")
    else:
        failed += 1
        print(f"FAIL  {name}")


def windows(spec, window=0.05):
    """spec: list of (seconds, db) -> per-window dB list."""
    out = []
    for seconds, db in spec:
        out.extend([db] * int(round(seconds / window)))
    return out


# --- silence / segments ---------------------------------------------------
# 3s silence, 5s speech, 4s silence (quiet room, floor -70)
levels = windows([(3, -70), (5, -20), (4, -70)])
segs = core.segments_from_windows(levels)
check("one active segment", len(segs) == 1)
check("segment start ~3.0", abs(segs[0].start - 3.0) < 0.06)
check("segment end ~8.0", abs(segs[0].end - 8.0) < 0.06)

# room tone at -42, speech -18: threshold adapts, room tone is silence
levels = windows([(2, -42), (4, -18), (2, -42)])
segs = core.segments_from_windows(levels)
check("room tone treated as silence", len(segs) == 1
      and abs(segs[0].start - 2.0) < 0.06)

# quiet speech at -44 in a very quiet recording is kept
levels = windows([(2, -75), (4, -44), (2, -75)])
segs = core.segments_from_windows(levels)
check("quiet speech kept", len(segs) == 1
      and abs(segs[0].start - 2.0) < 0.06)

# short natural pause inside speech merges; long pause does not
levels = windows([(1, -70), (2, -20), (0.3, -70), (2, -20), (1, -70)])
check("0.3s pause merged", len(core.segments_from_windows(levels)) == 1)
levels = windows([(1, -70), (2, -20), (3, -70), (2, -20), (1, -70)])
check("3s pause separate", len(core.segments_from_windows(levels)) == 2)

# isolated click dropped
levels = windows([(2, -70), (0.05, -10), (2, -70), (3, -20), (1, -70)])
segs = core.segments_from_windows(levels)
check("click blip dropped", len(segs) == 1 and segs[0].start > 3.9)

check("all silent -> no segments",
      core.segments_from_windows(windows([(5, -70)])) == [])
check("threshold capped at -35",
      core.activity_threshold_db([-30.0] * 100) == -35.0)
check("threshold floor-limited",
      core.activity_threshold_db([-90.0] * 100) == -55.0)

# --- cut points + 4-frame buffer ------------------------------------------
segs = [Segment(3.0, 8.0)]
plan = core.cut_points(segs, duration=12.0, fps=30.0)
check("cut_in = first - 4/30", abs(plan.cut_in - (3.0 - 4 / 30)) < 1e-9)
check("cut_out = last + 4/30", abs(plan.cut_out - (8.0 + 4 / 30)) < 1e-9)
plan60 = core.cut_points(segs, duration=12.0, fps=60.0)
check("60fps buffer smaller", abs(plan60.cut_in - (3.0 - 4 / 60)) < 1e-9)
plan25 = core.cut_points([Segment(0.05, 11.99)], duration=12.0, fps=25.0)
check("cut_in clamped to 0", plan25.cut_in == 0.0)
check("cut_out clamped to duration", plan25.cut_out == 12.0)
try:
    core.cut_points([], duration=12.0, fps=30.0)
    check("empty segments raises", False)
except core.TrimmerError:
    check("empty segments raises", True)

# --- two startings ----------------------------------------------------------
two = core.detect_two_startings(
    [Segment(2.0, 5.0), Segment(8.0, 30.0), Segment(31.0, 60.0)])
check("two startings detected", two is not None)
check("pause length", two is not None and abs(two.pause - 3.0) < 1e-9)

# one continuous start with natural pauses: no trigger
check("single start, natural pauses",
      core.detect_two_startings(
          [Segment(2.0, 10.0), Segment(10.8, 25.0),
           Segment(26.0, 60.0)]) is None)
# repetition for emphasis inside one start (short gaps): no trigger
check("emphasis repetition not two startings",
      core.detect_two_startings(
          [Segment(1.0, 2.0), Segment(2.4, 3.4),
           Segment(3.8, 20.0)]) is None)
# long first talk then pause: not an abandoned starting
check("long first segment not two startings",
      core.detect_two_startings(
          [Segment(1.0, 40.0), Segment(45.0, 90.0)]) is None)
# second start too late: not near the front
check("late second start not two startings",
      core.detect_two_startings(
          [Segment(2.0, 5.0), Segment(120.0, 200.0)]) is None)
# silence then one start
check("silence then one start",
      core.detect_two_startings([Segment(5.0, 60.0)]) is None)

# chosen starting drives cut_in
segs = [Segment(2.0, 5.0), Segment(8.0, 30.0)]
two = core.detect_two_startings(segs)
p1 = core.cut_points(segs, 40.0, 30.0, chosen_starting=1, two=two)
p2 = core.cut_points(segs, 40.0, 30.0, chosen_starting=2, two=two)
check("starting 1 cut_in", abs(p1.cut_in - (2.0 - 4 / 30)) < 1e-9)
check("starting 2 cut_in", abs(p2.cut_in - (8.0 - 4 / 30)) < 1e-9)

# --- naming: same name, 01, 02 ---------------------------------------------
import tempfile
with tempfile.TemporaryDirectory() as td:
    td = Path(td)
    check("same name mp4",
          core.unique_output_path(td, "My Video.mkv").name == "My Video.mp4")
    (td / "My Video.mp4").write_bytes(b"x")
    check("01 when taken",
          core.unique_output_path(td, "My Video.mp4").name == "My Video 01.mp4")
    (td / "My Video 01.mp4").write_bytes(b"x")
    check("02 next",
          core.unique_output_path(td, "My Video.mp4").name == "My Video 02.mp4")

# --- export command ---------------------------------------------------------
info = core.VideoInfo(
    path=Path("in.mkv"), duration=100.0, width=1920, height=1080, fps=60.0,
    audio_tracks=[
        core.AudioTrack(1, "aac", 2, "stereo", 48000, "eng", "Mix"),
        core.AudioTrack(2, "aac", 1, "mono", 44100, "", "Mic"),
        core.AudioTrack(3, "aac", 6, "5.1", 48000, "", "Game"),
    ])
plan = core.TrimPlan(cut_in=2.0, cut_out=90.0,
                     first_content=2.1, last_content=89.9)
cmd = core.build_export_command(info, plan, Path("out.mp4"), "ffmpeg")
joined = " ".join(cmd)
check("maps all audio tracks",
      all(f"0:a:{i}" in cmd for i in range(3)))
check("crf17 veryfast", "-crf" in cmd and "17" in cmd
      and "veryfast" in cmd)
check("hybrid fragmented movflags",
      "+frag_keyframe+empty_moov+default_base_moof" in joined)
check("channels preserved per track",
      "-ac:a:0" in cmd and "-ac:a:1" in cmd and "-ac:a:2" in cmd
      and cmd[cmd.index("-ac:a:2") + 1] == "6")
check("sample rates preserved",
      cmd[cmd.index("-ar:a:1") + 1] == "44100")
check("channel layout preserved", "5.1" in cmd)
check("no scale/fps filters", "-vf" not in cmd and "scale" not in joined)
check("bitrates by channels",
      core.audio_bitrate_kbps(1) == 96
      and core.audio_bitrate_kbps(2) == 192
      and core.audio_bitrate_kbps(6) == 384)

# --- settings ----------------------------------------------------------------
with tempfile.TemporaryDirectory() as td:
    td = Path(td)
    core.save_settings(td, {"output_dir": "/tmp/x"})
    check("settings roundtrip",
          core.load_settings(td).get("output_dir") == "/tmp/x")
    check("settings missing -> {}",
          core.load_settings(td / "nope") == {})

# --- V0.02: hidden subprocess, buffer setting, preview range -------------
check("hidden kwargs empty off Windows",
      core.hidden_subprocess_kwargs("posix") == {})
win_kwargs = core.hidden_subprocess_kwargs("nt")
check("hidden kwargs CREATE_NO_WINDOW on Windows",
      win_kwargs.get("creationflags") == core.CREATE_NO_WINDOW)
src_text = (Path(__file__).resolve().parent.parent / "src"
            / "trimmer_core.py").read_text()
check("no bare subprocess.run/Popen outside hidden helpers",
      src_text.count("subprocess.run(") == 1
      and src_text.count("subprocess.Popen(") == 1
      and "run_hidden(" in src_text and "popen_hidden(" in src_text)
check("buffer default 4", core.get_buffer_frames({}) == 4)
settings = {}
check("buffer set+save value", core.set_buffer_frames(settings, 12) == 12
      and core.get_buffer_frames(settings) == 12)
check("buffer reset to default",
      core.reset_buffer_frames(settings) == 4
      and core.get_buffer_frames(settings) == 4)
check("buffer clamped", core.normalise_buffer_frames(-5) == 0
      and core.normalise_buffer_frames(99999) == core.MAX_BUFFER_FRAMES
      and core.normalise_buffer_frames("junk") == 4)
plan12 = core.cut_points([Segment(3.0, 8.0)], duration=12.0, fps=30.0,
                         buffer_frames=12)
check("custom buffer applied",
      abs(plan12.cut_in - (3.0 - 12 / 30)) < 1e-9
      and abs(plan12.cut_out - (8.0 + 12 / 30)) < 1e-9)
two = core.TwoStartings(first=Segment(1.0, 3.0),
                        second=Segment(6.0, 9.0), pause=3.0)
pstart, pend = core.two_startings_preview_range(two, duration=20.0)
check("preview range affected +5s", pstart == 0.0 and pend == 11.0)
pstart, pend = core.two_startings_preview_range(two, duration=10.0)
check("preview range clamped to duration", pend == 10.0)
cmd = core.preview_clip_command("in.mkv", "prev.mp4", "ffmpeg",
                                pstart, pend)
joined = " ".join(cmd)
check("preview clip has audio + small proxy",
      "0:a:0?" in cmd and "aac" in cmd and "854" in joined)

# --- V0.04 manual plan + mpv candidates ---
mp = core.manual_plan(2.0, 8.0, duration=10.0)
check("manual plan keeps marked range", mp.cut_in == 2.0 and mp.cut_out == 8.0)
mp = core.manual_plan(-5, 99, duration=10.0)
check("manual plan clamped", mp.cut_in == 0.0 and mp.cut_out == 10.0)
try:
    core.manual_plan(5.0, 5.05, duration=10.0); check("manual too short raises", False)
except core.TrimmerError:
    check("manual too short raises", True)
import mpv_player
cands = [str(c) for c in mpv_player.libmpv_candidates(Path("/app"))]
check("libmpv candidates include tools/", any("tools" in c and "libmpv" in c for c in cands))

# --- V0.05 detailed waveform peaks ---
import array as _array
samples = _array.array("h")
for i in range(4000):
    v = 16000 if 1000 <= i < 2000 else (2000 if i >= 3000 else 0)
    samples.extend([v, -v // 2])
peaks = core.peaks_from_stereo_samples(samples, 40)
check("waveform stereo channels", len(peaks) == 2 and len(peaks[0]) == 40)
check("waveform silence flat", abs(peaks[0][0][1]) < 0.01)
check("waveform loud section high", peaks[0][12][1] > 0.9)
check("waveform min/max pairs", peaks[1][12][0] < -0.4)
check("waveform bucket count bounded",
      core.waveform_bucket_count(10) == 600
      and core.waveform_bucket_count(3600) == 12000
      and core.waveform_bucket_count(392) == 7840)
check("waveform too few samples -> []",
      core.peaks_from_stereo_samples(_array.array("h", [1, 2]), 40) == [])

print(f"\n{passed} passed, {failed} failed")
sys.exit(1 if failed else 0)
