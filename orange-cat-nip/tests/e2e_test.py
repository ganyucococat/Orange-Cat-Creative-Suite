"""End-to-end tests with synthetic videos + real ffmpeg (Linux)."""
import array
import math
import shutil
import subprocess
import sys
import tempfile
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
import trimmer_core as core

FFMPEG = shutil.which("ffmpeg")
FFPROBE = shutil.which("ffprobe")
passed = failed = 0


def check(name, cond, extra=""):
    global passed, failed
    if cond:
        passed += 1
        print(f"  ok  {name}")
    else:
        failed += 1
        print(f"FAIL  {name} {extra}")


def make_wav(path, bursts, duration, channels, rate, freq):
    """Tone bursts (start,end) in silence, all channels."""
    frames = array.array("h")
    total = int(duration * rate)
    for n in range(total):
        t = n / rate
        if any(s <= t < e for s, e in bursts):
            # amplitude-modulated tone, speech-like level ~-15 dBFS
            env = 0.6 + 0.4 * math.sin(2 * math.pi * 4 * t)
            val = int(9000 * env * math.sin(2 * math.pi * freq * t))
        else:
            val = 0
        frames.extend([val] * channels)
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(channels)
        wf.setsampwidth(2)
        wf.setframerate(rate)
        wf.writeframes(frames.tobytes())


def make_video(path, bursts, duration=14.0, fps=30, size="1280x720",
               tracks=(("stereo", 2, 48000, 440),)):
    """tracks: (layout, channels, rate, freq). Returns path."""
    tmp = Path(tempfile.mkdtemp())
    wavs = []
    for i, (layout, ch, rate, freq) in enumerate(tracks):
        wav = tmp / f"a{i}.wav"
        make_wav(wav, bursts, duration, ch, rate, freq)
        wavs.append(wav)
    cmd = [FFMPEG, "-v", "error", "-y",
           "-f", "lavfi", "-i",
           f"testsrc2=size={size}:rate={fps}:duration={duration}"]
    for wav in wavs:
        cmd += ["-i", str(wav)]
    cmd += ["-map", "0:v"]
    for i in range(len(wavs)):
        cmd += ["-map", f"{i + 1}:a"]
    cmd += ["-c:v", "libx264", "-preset", "veryfast", "-crf", "20",
            "-c:a", "aac"]
    for i, (layout, ch, rate, freq) in enumerate(tracks):
        cmd += [f"-ac:a:{i}", str(ch), f"-ar:a:{i}", str(rate),
                f"-channel_layout:a:{i}", layout]
    cmd += [str(path)]
    subprocess.run(cmd, check=True)
    shutil.rmtree(tmp, ignore_errors=True)
    return path


def main():
    work = Path(tempfile.mkdtemp(prefix="trimmer-e2e-"))
    out = work / "out"
    out.mkdir()
    print("work:", work)

    # 1. Multi-track source: content 3-11s in 14s, 3 audio tracks.
    src = make_video(
        work / "Reaction Video.mkv", [(3.0, 11.0)],
        tracks=(("stereo", 2, 48000, 440),
                ("mono", 1, 44100, 330),
                ("5.1", 6, 48000, 220)))
    info = core.probe_video(src, FFPROBE)
    check("source 3 audio tracks", len(info.audio_tracks) == 3,
          str(info.audio_tracks))
    result = core.process_queue([src], out, FFMPEG, FFPROBE)
    check("multi-track trim succeeds", len(result.successes) == 1,
          str([r.error for r in result.failures]))
    r = result.successes[0]
    check("same filename out (.mp4)",
          r.output.name == "Reaction Video.mp4", r.output.name)
    check("cut_in ~3 - 4/30", abs(r.plan.cut_in - (3.0 - 4 / 30)) < 0.15,
          f"{r.plan.cut_in:.3f}")
    check("cut_out ~11 + 4/30", abs(r.plan.cut_out - (11.0 + 4 / 30)) < 0.15,
          f"{r.plan.cut_out:.3f}")
    check("fragmented MP4 (moof)", core.is_fragmented_mp4(r.output))
    oinfo = core.probe_video(r.output, FFPROBE)
    check("output res/fps preserved",
          (oinfo.width, oinfo.height) == (1280, 720)
          and abs(oinfo.fps - 30) < 0.6, f"{oinfo.width}x{oinfo.height}@{oinfo.fps}")
    check("all tracks/channels/layouts/rates preserved",
          [(t.channels, t.channel_layout, t.sample_rate)
           for t in oinfo.audio_tracks]
          == [(2, "stereo", 48000), (1, "mono", 44100), (6, "5.1", 48000)],
          str(oinfo.audio_tracks))
    check("output duration ~8.27s", abs(oinfo.duration - 8.267) < 0.35,
          f"{oinfo.duration:.3f}")

    # 2. Re-run: never overwrite -> 01, then 02.
    result2 = core.process_queue([src], out, FFMPEG, FFPROBE)
    check("second run gets 01",
          result2.successes[0].output.name == "Reaction Video 01.mp4",
          result2.successes[0].output.name)
    result3 = core.process_queue([src], out, FFMPEG, FFPROBE)
    check("third run gets 02",
          result3.successes[0].output.name == "Reaction Video 02.mp4",
          result3.successes[0].output.name)

    # 3. Two startings: burst 1-3s, pause, burst 6-12s. Choose 2.
    src2 = make_video(work / "Two Starts.mp4", [(1.0, 3.0), (6.0, 12.0)])
    asked = {}

    def choose2(source, info, two):
        asked["two"] = two
        return 2

    res = core.process_queue([src2], out, FFMPEG, FFPROBE,
                             two_startings_cb=choose2)
    check("two-startings callback asked", "two" in asked)
    check("pause ~3s reported",
          abs(asked["two"].pause - 3.0) < 0.2, f"{asked['two'].pause:.2f}")
    check("starting 2 chosen -> cut_in ~6 - 4/30",
          len(res.successes) == 1
          and abs(res.successes[0].plan.cut_in - (6.0 - 4 / 30)) < 0.15,
          str([r.error for r in res.failures]))

    # Choose 1 instead.
    out2 = work / "out2"; out2.mkdir()
    res = core.process_queue([src2], out2, FFMPEG, FFPROBE,
                             two_startings_cb=lambda s, i, t: 1)
    check("starting 1 chosen -> cut_in ~1 - 4/30",
          len(res.successes) == 1
          and abs(res.successes[0].plan.cut_in - (1.0 - 4 / 30)) < 0.15)

    # Skip choice -> failure, no output, queue continues.
    res = core.process_queue([src2], out2, FFMPEG, FFPROBE,
                             two_startings_cb=lambda s, i, t: None)
    check("skip choice -> failed, reported",
          len(res.failures) == 1 and res.failed_sources == [src2])

    # 4. Queue with corrupt + all-silent + good; redo-failed list.
    corrupt = work / "broken.mp4"
    corrupt.write_bytes(b"not a video at all" * 100)
    silent = make_video(work / "Silent.mp4", [])
    good = make_video(work / "Good.mp4", [(2.0, 10.0)])
    res = core.process_queue([corrupt, silent, good], out, FFMPEG, FFPROBE)
    check("queue: 1 success, 2 failures skipped+reported",
          len(res.successes) == 1 and len(res.failures) == 2,
          str([(r.source.name, r.error) for r in res.results]))
    check("failed_sources for redo", res.failed_sources == [corrupt, silent])
    # Redo only the failed ones (still fail, good file not re-run).
    before = sorted(p.name for p in out.iterdir())
    res_redo = core.process_queue(res.failed_sources, out, FFMPEG, FFPROBE)
    after = sorted(p.name for p in out.iterdir())
    check("redo re-runs failed only, no new outputs",
          len(res_redo.failures) == 2 and before == after)

    # 5. 60fps buffer + vertical source still trims (normal version only).
    src60 = make_video(work / "Sixty.mp4", [(2.0, 8.0)], duration=10.0,
                       fps=60, size="720x1280")
    res = core.process_queue([src60], out, FFMPEG, FFPROBE)
    check("60fps vertical trims", len(res.successes) == 1,
          str([r.error for r in res.failures]))
    if res.successes:
        plan = res.successes[0].plan
        check("60fps 4-frame buffer",
              abs(plan.cut_in - (2.0 - 4 / 60)) < 0.1
              and abs(plan.cut_out - (8.0 + 4 / 60)) < 0.1,
              f"{plan.cut_in:.3f}-{plan.cut_out:.3f}")
        oi = core.probe_video(res.successes[0].output, FFPROBE)
        check("vertical res/fps preserved",
              (oi.width, oi.height) == (720, 1280) and abs(oi.fps - 60) < 0.6)

    # 6. Cancel before start.
    import threading
    cancel = threading.Event()
    cancel.set()
    res = core.process_queue([good], out, FFMPEG, FFPROBE,
                             cancel_event=cancel)
    check("cancel honoured", res.cancelled and not res.results)

    # 7. Manual Trim: keep 4-9s of multi-track source only.
    outm = work / "out-manual"; outm.mkdir()
    one = core.process_manual(src, outm, FFMPEG, FFPROBE, 4.0, 9.0)
    check("manual trim succeeds", one.ok, one.error)
    if one.ok:
        oi = core.probe_video(one.output, FFPROBE)
        check("manual output ~5s, fragmented, all tracks",
              abs(oi.duration - 5.0) < 0.35
              and core.is_fragmented_mp4(one.output)
              and len(oi.audio_tracks) == 3,
              f"{oi.duration:.2f}s tracks={len(oi.audio_tracks)}")
        check("manual same-name naming", one.output.name == "Reaction Video.mp4")
    one2 = core.process_manual(src, outm, FFMPEG, FFPROBE, 4.0, 9.0)
    check("manual never overwrites (01)",
          one2.ok and one2.output.name == "Reaction Video 01.mp4")

    print(f"\n{passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
