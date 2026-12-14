"""End-to-end core test with synthetic videos (Linux ffmpeg).

Generates: a 16:9 moving source with audio, a short 4:3 source that
forces repeats, and a corrupt file. Runs a 3-file queue with a short
montage-length override (production defaults stay 5/10 minutes) and
verifies duration / 1920x1080 / fps / no-audio / naming / failure-skip.
Also tests user-exclusion mode (auto-detect OFF) and cancellation.
"""

import shutil
import subprocess
import sys
import tempfile
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
import montage_core as core

FFMPEG = shutil.which("ffmpeg")
FFPROBE = shutil.which("ffprobe")
FAST = core.RenderSettings(crf=28, preset="ultrafast", chunk_clips=4)


def make_video(path, size, fps, seconds, audio=True):
    cmd = [FFMPEG, "-v", "error", "-nostdin",
           "-f", "lavfi", "-i",
           f"testsrc2=size={size}:rate={fps}:duration={seconds}"]
    if audio:
        cmd += ["-f", "lavfi", "-i",
                f"sine=frequency=440:sample_rate=44100:duration={seconds}"]
    cmd += ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p"]
    if audio:
        cmd += ["-c:a", "aac", "-shortest"]
    cmd += ["-y", str(path)]
    subprocess.run(cmd, check=True)


def check_output(path, expected_seconds, expected_fps):
    info = core.probe_video(path, FFPROBE)
    assert (info.width, info.height) == (1920, 1080), info
    assert abs(info.duration - expected_seconds) < 0.15, info.duration
    assert abs(info.fps - expected_fps) < 0.6, info.fps
    assert not info.has_audio, "audio stream present"
    return info


def main():
    tmp = Path(tempfile.mkdtemp(prefix="etm-e2e-"))
    src_dir, out_dir = tmp / "src", tmp / "out"
    src_dir.mkdir(); out_dir.mkdir()
    wide = src_dir / "Wide Episode.mp4"      # 16:9, 30fps, 90s, audio
    four3 = src_dir / "Old Episode.mp4"      # 4:3, 25fps, 32s; exclusion leaves 3 windows -> repeats
    corrupt = src_dir / "Broken.mp4"
    make_video(wide, "640x360", 30, 90)
    make_video(four3, "640x480", 25, 32)
    corrupt.write_bytes(b"not a video at all")

    # Queue of 3 (middle one corrupt), 8 clips = 40s each, user exclusion
    # range entered => auto-detect OFF, only 00:00:00-00:00:20 excluded.
    user_ranges = core.normalise_user_ranges([("00:00:00", "00:00:20")])
    assert not core.auto_detect_enabled(user_ranges)
    progress = []
    result = core.process_queue(
        [wide, corrupt, four3], out_dir, minutes=5, user_ranges=user_ranges,
        ffmpeg=FFMPEG, ffprobe=FFPROBE, clips_override=8,
        progress_cb=lambda f, m: progress.append((f, m)),
        seed=7, render_settings=FAST)
    print("queue cancelled:", result.cancelled)
    for r in result.results:
        print(" ", r.source.name, "OK" if r.success else f"FAIL {r.error}",
              r.output.name if r.output else "", "repeats", r.repeats)
    assert not result.cancelled
    assert len(result.successes) == 2 and len(result.failures) == 1

    wide_out = result.results[0].output
    info = check_output(wide_out, 40.0, 30)
    print(f"wide: {info.width}x{info.height} {info.duration:.3f}s "
          f"{info.fps:.2f}fps audio={info.has_audio} "
          f"size={wide_out.stat().st_size}")

    four3_result = result.results[2]
    info = check_output(four3_result.output, 40.0, 25)
    print(f"4:3 : {info.width}x{info.height} {info.duration:.3f}s "
          f"{info.fps:.2f}fps audio={info.has_audio} "
          f"size={four3_result.output.stat().st_size}")
    assert four3_result.repeats > 0, "short source should force repeats"
    assert f"_repeats-{four3_result.repeats}" in four3_result.output.name

    # Sources untouched.
    assert wide.is_file() and four3.is_file() and corrupt.is_file()

    # No-overwrite: run wide again, expect -02.
    again = core.process_one(
        wide, out_dir, minutes=5, user_ranges=[], ffmpeg=FFMPEG,
        ffprobe=FFPROBE, clips_override=2, seed=7, render_settings=FAST)
    assert again.success, again.error
    print("second run (auto-detect mode):", again.output.name)
    # (name differs in repeats suffix possibly; just ensure no overwrite)
    assert again.output != wide_out and wide_out.is_file()

    # Cancellation: set the event from the first progress callback.
    cancel = threading.Event()
    def cancelling_progress(frac, msg):
        cancel.set()
    cancelled = core.process_queue(
        [wide], out_dir, minutes=5, user_ranges=[], ffmpeg=FFMPEG,
        ffprobe=FFPROBE, clips_override=8, progress_cb=cancelling_progress,
        cancel_event=cancel, render_settings=FAST)
    print("cancel test cancelled:", cancelled.cancelled)
    assert cancelled.cancelled

    # Custom sound: extract audio from an mp4.
    app_dir = tmp / "app"; app_dir.mkdir()
    sound = core.prepare_custom_sound(wide, app_dir, FFMPEG)
    assert sound.is_file() and sound.stat().st_size > 0
    print("custom sound extracted:", sound.name, sound.stat().st_size)

    # Range selection: clips only from 30-90s, all excludes ignored
    # (user range covering the whole file must not apply).
    ranged = core.process_one(
        wide, out_dir, minutes=5,
        user_ranges=core.normalise_user_ranges(
            [("00:00:00", "00:01:30")]),
        ffmpeg=FFMPEG, ffprobe=FFPROBE, clips_override=4,
        seed=11, render_settings=FAST, range_selection=(30.0, 90.0),
        extra_checks=True, library_dir=tmp / "no-library")
    assert ranged.success, ranged.error
    check_output(ranged.output, 20.0, 30)
    print("range selection:", ranged.output.name)

    # Per-video timestamps: wide uses own (none), four3 uses global.
    per_file = core.process_queue(
        [wide], out_dir, minutes=5,
        user_ranges=core.normalise_user_ranges(
            [("00:00:00", "00:01:25")]),
        ffmpeg=FFMPEG, ffprobe=FFPROBE, clips_override=2,
        seed=5, render_settings=FAST,
        per_file_user_ranges={wide: []})
    assert per_file.successes, per_file.results[0].error
    print("per-video timestamps:", per_file.successes[0].output.name)

    print("E2E OK; workdir", tmp)


if __name__ == "__main__":
    main()
