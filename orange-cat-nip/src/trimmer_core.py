"""Core logic for Video Trimmer.

No GUI dependencies: testable anywhere with ffmpeg/ffprobe.

Rules (Horizontal Video Editing Instructions, 12 Dec 2026, EXCLUDING
subtitles; Cat's trimmer decisions, 13 Dec 2026):
  * remove blank silence at the front and back only; watching silence,
    natural pauses and laughter inside the video stay untouched
  * two-startings check at the front: if the front looks like a start,
    a clear stop, silence, then a fresh start, ASK the user which
    starting to use (callback) — never guess
  * leave a 4-frame buffer at front and back: cut in 4 frames before
    the first speech/content, cut out 4 frames after the last
  * export Hybrid MP4 (OBS-style fragmented MP4), source resolution and
    frame rate preserved, H.264 CRF 17 preset veryfast, frame-accurate
    re-encode cuts, ALL audio tracks kept with their channels, channel
    layout and sample rate
  * output filename = same name as the source (.mp4); never overwrite
    (add 01, 02, ...); never delete source files
"""

from __future__ import annotations

import array
import hashlib
import json
import math
import os
import shutil
import subprocess
import tempfile
import threading
from dataclasses import dataclass, field
from pathlib import Path

VERSION = "V0.05"  # internal only; shown only in the zip filename
APP_NAME = "Video Trimmer"
DEFAULT_BUFFER_FRAMES = 4
BUFFER_FRAMES = DEFAULT_BUFFER_FRAMES
MAX_BUFFER_FRAMES = 600
CRF = 17
PRESET = "veryfast"
VIDEO_EXTENSIONS = {
    ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".m4v",
    ".mpg", ".mpeg", ".ts", ".m2ts", ".3gp",
}


class TrimmerError(Exception):
    """A file-level failure; the queue skips the file and continues."""


class CancelledError(Exception):
    """The user cancelled the whole queue."""


CREATE_NO_WINDOW = 0x08000000


def hidden_subprocess_kwargs(platform_name=None) -> dict:
    """Suppress black console windows on Windows for every subprocess."""
    name = platform_name if platform_name is not None else os.name
    if name != "nt":
        return {}
    kwargs = {"creationflags": CREATE_NO_WINDOW}
    startupinfo = getattr(subprocess, "STARTUPINFO", None)
    if startupinfo is not None:
        info = startupinfo()
        info.dwFlags |= getattr(subprocess, "STARTF_USESHOWWINDOW", 1)
        info.wShowWindow = getattr(subprocess, "SW_HIDE", 0)
        kwargs["startupinfo"] = info
    return kwargs


def run_hidden(cmd, **kwargs):
    kwargs.update(hidden_subprocess_kwargs())
    return subprocess.run(cmd, **kwargs)


def popen_hidden(cmd, **kwargs):
    kwargs.update(hidden_subprocess_kwargs())
    return subprocess.Popen(cmd, **kwargs)


def format_timecode(seconds: float) -> str:
    seconds = max(0.0, float(seconds))
    total = int(round(seconds))
    return f"{total // 3600:02d}:{(total % 3600) // 60:02d}:{total % 60:02d}"


# --------------------------------------------------------------------------
# Tool discovery / probing
# --------------------------------------------------------------------------

def find_tool(name: str, app_dir: Path | None = None) -> str:
    """Locate ffmpeg/ffprobe: bundled tools/ folder first, then PATH."""
    if app_dir is not None:
        for cand in (Path(app_dir) / "tools" / f"{name}.exe",
                     Path(app_dir) / "tools" / name):
            if cand.is_file():
                return str(cand)
    found = shutil.which(name)
    if found:
        return found
    raise TrimmerError(
        f"{name} was not found. The portable folder should contain "
        f"tools\\{name}.exe — please re-extract the full zip."
    )


@dataclass
class AudioTrack:
    index: int                 # stream index in the source
    codec: str = ""
    channels: int = 2
    channel_layout: str = ""
    sample_rate: int = 48000
    language: str = ""
    title: str = ""


@dataclass
class VideoInfo:
    path: Path
    duration: float
    width: int
    height: int
    fps: float
    video_codec: str = ""
    audio_tracks: list = field(default_factory=list)  # list[AudioTrack]

    @property
    def has_audio(self) -> bool:
        return bool(self.audio_tracks)


def _parse_fps(value) -> float:
    if not value:
        return 0.0
    try:
        if "/" in str(value):
            num, den = str(value).split("/", 1)
            den_f = float(den)
            return float(num) / den_f if den_f else 0.0
        return float(value)
    except ValueError:
        return 0.0


def probe_video(path, ffprobe: str) -> VideoInfo:
    path = Path(path)
    if not path.is_file():
        raise TrimmerError(f"File not found: {path.name}")
    cmd = [ffprobe, "-v", "error", "-print_format", "json",
           "-show_format", "-show_streams", str(path)]
    try:
        proc = run_hidden(cmd, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, timeout=120)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise TrimmerError(f"Could not probe {path.name}: {exc}") from exc
    if proc.returncode != 0:
        raise TrimmerError(
            f"Could not read {path.name} as a video file "
            f"(ffprobe error). It will be skipped.")
    try:
        data = json.loads(proc.stdout.decode("utf-8", "replace"))
    except json.JSONDecodeError as exc:
        raise TrimmerError(f"Could not probe {path.name}: {exc}") from exc
    streams = data.get("streams", [])
    video = next((s for s in streams if s.get("codec_type") == "video"), None)
    if video is None:
        raise TrimmerError(f"{path.name} has no video stream. It will be skipped.")
    duration = float(data.get("format", {}).get("duration")
                     or video.get("duration") or 0)
    if duration <= 0:
        # Fragmented MP4 may only carry per-stream durations.
        duration = max((float(s.get("duration") or 0) for s in streams),
                       default=0.0)
    if duration <= 0:
        raise TrimmerError(f"Could not determine the duration of {path.name}.")
    fps = _parse_fps(video.get("avg_frame_rate") or video.get("r_frame_rate"))
    if fps <= 0:
        fps = 30.0
    tracks = []
    for s in streams:
        if s.get("codec_type") != "audio":
            continue
        tags = s.get("tags") or {}
        tracks.append(AudioTrack(
            index=int(s.get("index", len(tracks))),
            codec=str(s.get("codec_name") or ""),
            channels=int(s.get("channels") or 2),
            channel_layout=str(s.get("channel_layout") or ""),
            sample_rate=int(s.get("sample_rate") or 48000),
            language=str(tags.get("language") or ""),
            title=str(tags.get("title") or ""),
        ))
    return VideoInfo(
        path=path, duration=duration,
        width=int(video.get("width") or 0),
        height=int(video.get("height") or 0),
        fps=fps, video_codec=str(video.get("codec_name") or ""),
        audio_tracks=tracks,
    )


# --------------------------------------------------------------------------
# Audio activity analysis (blank-silence detection)
# --------------------------------------------------------------------------

WINDOW_SECONDS = 0.05


@dataclass(frozen=True)
class Segment:
    start: float
    end: float

    @property
    def duration(self) -> float:
        return self.end - self.start


def activity_threshold_db(window_db: list) -> float:
    """Silence threshold in dBFS.

    The Horizontal instructions start from silencedetect noise=-35dB.
    We adapt to the recording's noise floor so quiet speech is not cut
    and room tone is not kept: threshold = min(-35, floor + 12 dB),
    never below -55 dBFS.
    """
    if not window_db:
        return -35.0
    ordered = sorted(window_db)
    floor = ordered[max(0, int(len(ordered) * 0.05) - 1)]
    return max(-55.0, min(-35.0, floor + 12.0))


def segments_from_windows(window_db: list, window: float = WINDOW_SECONDS,
                          threshold_db: float | None = None,
                          merge_gap: float = 0.4,
                          min_duration: float = 0.12) -> list:
    """Active (non-silent) segments from per-window RMS levels in dBFS."""
    if threshold_db is None:
        threshold_db = activity_threshold_db(window_db)
    raw: list[Segment] = []
    start = None
    for i, db in enumerate(window_db):
        if db > threshold_db and start is None:
            start = i * window
        elif db <= threshold_db and start is not None:
            raw.append(Segment(start, i * window))
            start = None
    if start is not None:
        raw.append(Segment(start, len(window_db) * window))
    # Merge short pauses inside speech; drop isolated clicks/blips.
    merged: list[Segment] = []
    for seg in raw:
        if merged and seg.start - merged[-1].end <= merge_gap:
            merged[-1] = Segment(merged[-1].start, seg.end)
        else:
            merged.append(seg)
    return [s for s in merged if s.duration >= min_duration]


def analyse_audio_activity(info: VideoInfo, ffmpeg: str,
                           cancel_event=None) -> list:
    """Per-window RMS dBFS of all audio tracks mixed together.

    Mixing every track means content audio on any track (game, trailer,
    mic) counts as activity, so watching/content audio is never treated
    as blank silence.
    """
    if not info.audio_tracks:
        raise TrimmerError(
            f"{info.path.name} has no audio track, so blank silence "
            f"cannot be detected. It will be skipped.")
    n = len(info.audio_tracks)
    if n == 1:
        filt = "[0:a:0]aresample=16000,pan=mono|c0=c0[out]"
    else:
        inputs = "".join(f"[0:a:{i}]" for i in range(n))
        filt = (f"{inputs}amix=inputs={n}:normalize=0,"
                f"aresample=16000,pan=mono|c0=c0[out]")
    cmd = [ffmpeg, "-v", "error", "-i", str(info.path),
           "-filter_complex", filt, "-map", "[out]",
           "-f", "s16le", "-ac", "1", "-ar", "16000", "-"]
    proc = popen_hidden(cmd, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL)
    sample_rate = 16000
    window_samples = int(sample_rate * WINDOW_SECONDS)
    levels: list[float] = []
    buf = array.array("h")
    try:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
                raise CancelledError()
            chunk = proc.stdout.read(65536)
            if not chunk:
                break
            samples = array.array("h")
            samples.frombytes(chunk[:len(chunk) - (len(chunk) % 2)])
            buf.extend(samples)
            while len(buf) >= window_samples:
                win = buf[:window_samples]
                del buf[:window_samples]
                mean_sq = sum(s * s for s in win) / len(win)
                rms = math.sqrt(mean_sq) / 32768.0
                levels.append(20 * math.log10(rms) if rms > 0 else -120.0)
    finally:
        if proc.poll() is None:
            proc.kill()
        proc.wait()
    if buf:
        mean_sq = sum(s * s for s in buf) / len(buf)
        rms = math.sqrt(mean_sq) / 32768.0
        levels.append(20 * math.log10(rms) if rms > 0 else -120.0)
    if not levels:
        raise TrimmerError(
            f"Could not analyse the audio of {info.path.name}. "
            f"It will be skipped.")
    return levels


# --------------------------------------------------------------------------
# Two-startings detection + cut points
# --------------------------------------------------------------------------

@dataclass
class TwoStartings:
    first: Segment        # first starting (utterance cluster)
    second: Segment       # second starting
    pause: float          # silence between them, seconds


@dataclass
class TrimPlan:
    cut_in: float
    cut_out: float
    first_content: float
    last_content: float
    two_startings: TwoStartings | None = None
    chosen_starting: int | None = None   # 1 or 2 when asked

    @property
    def duration(self) -> float:
        return self.cut_out - self.cut_in


def utterance_clusters(segments: list, merge_gap: float = 1.0) -> list:
    """Merge active segments separated by short natural pauses."""
    clusters: list[Segment] = []
    for seg in segments:
        if clusters and seg.start - clusters[-1].end <= merge_gap:
            clusters[-1] = Segment(clusters[-1].start, seg.end)
        else:
            clusters.append(seg)
    return clusters


def detect_two_startings(segments: list) -> TwoStartings | None:
    """Heuristic front check (Horizontal instructions, section 6).

    Two startings = a start, a clear stop, silence, then a fresh start
    near the front. Repetition/self-correction inside one continuous
    start has no long silence, so it does not trigger. When in doubt we
    ask the user (popup) rather than guess.
    """
    clusters = utterance_clusters(segments)
    if len(clusters) < 2:
        return None
    first, second = clusters[0], clusters[1]
    pause = second.start - first.end
    if (first.start <= 45.0            # near the front
            and first.duration <= 20.0  # an abandoned attempt, not a talk
            and pause >= 1.8            # a clear stop + silence
            and second.start <= 90.0    # fresh start still near the front
            and second.duration >= 1.0):
        return TwoStartings(first=first, second=second, pause=pause)
    return None


def normalise_buffer_frames(value) -> int:
    try:
        frames = int(round(float(value)))
    except (TypeError, ValueError):
        return DEFAULT_BUFFER_FRAMES
    return max(0, min(MAX_BUFFER_FRAMES, frames))


def get_buffer_frames(settings: dict) -> int:
    if not isinstance(settings, dict) or "buffer_frames" not in settings:
        return DEFAULT_BUFFER_FRAMES
    return normalise_buffer_frames(settings.get("buffer_frames"))


def set_buffer_frames(settings: dict, value) -> int:
    frames = normalise_buffer_frames(value)
    settings["buffer_frames"] = frames
    return frames


def reset_buffer_frames(settings: dict) -> int:
    settings["buffer_frames"] = DEFAULT_BUFFER_FRAMES
    return DEFAULT_BUFFER_FRAMES


def two_startings_preview_range(two: TwoStartings, duration: float,
                                pad_after: float = 5.0):
    """Preview bounds: affected front portion plus 5 seconds after
    the second starting begins (clamped to the file)."""
    start = max(0.0, two.first.start - 1.0)
    end = min(float(duration), two.second.start + pad_after)
    if end <= start:
        end = min(float(duration), start + pad_after)
    return start, end


def preview_clip_command(source, dest, ffmpeg: str, start: float,
                         end: float, hwaccel: bool = True) -> list:
    cmd = [ffmpeg, "-v", "error", "-nostdin"]
    if hwaccel:
        cmd += ["-hwaccel", "auto"]
    cmd += ["-ss", f"{start:.3f}", "-to", f"{end:.3f}",
            "-i", str(source), "-map", "0:v:0", "-map", "0:a:0?",
            "-vf", "scale='min(854,iw)':-2:flags=bilinear,fps=fps=30",
            "-c:v", "libx264", "-preset", "ultrafast", "-crf", "28",
            "-pix_fmt", "yuv420p",
            "-force_key_frames", "expr:gte(t,n_forced*1)",
            "-c:a", "aac", "-b:a", "128k", "-ac", "2",
            "-movflags", "+faststart", "-y", str(dest)]
    return cmd


def extract_poster_frame(source, ffmpeg: str, at_seconds: float, dest) -> Path | None:
    """One poster frame for instant preview display (never blank)."""
    dest = Path(dest); dest.parent.mkdir(parents=True, exist_ok=True)
    for hwaccel in (True, False):
        cmd = [ffmpeg, "-v", "error", "-nostdin"]
        if hwaccel: cmd += ["-hwaccel", "auto"]
        cmd += ["-ss", f"{max(0.0, at_seconds):.3f}", "-i", str(source),
                "-frames:v", "1", "-vf", "scale='min(854,iw)':-2",
                "-q:v", "4", "-y", str(dest)]
        try:
            proc = run_hidden(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)
        except (OSError, subprocess.TimeoutExpired):
            continue
        if proc.returncode == 0 and dest.is_file() and dest.stat().st_size:
            return dest
    dest.unlink(missing_ok=True); return None


# --------------------------------------------------------------------------
# Detailed timeline waveform (Premiere-style, cached)
# --------------------------------------------------------------------------

WAVEFORM_CACHE_DIRNAME = "video-trimmer-waveform-cache"


def waveform_bucket_count(duration: float) -> int:
    """~20 peak buckets/second, bounded so long files stay light."""
    return max(600, min(12000, int(float(duration or 0) * 20)))


def _waveform_cache_path(source, buckets: int, cache_dir=None) -> Path:
    source = Path(source)
    try:
        stat = source.stat()
        stamp = f"{stat.st_mtime_ns}:{stat.st_size}"
    except OSError:
        stamp = "missing"
    key = hashlib.sha1(
        f"{source.resolve()}|{stamp}|{buckets}".encode("utf-8")
    ).hexdigest()[:20]
    cache = (Path(cache_dir) if cache_dir
             else Path(tempfile.gettempdir()) / WAVEFORM_CACHE_DIRNAME)
    return cache / f"waveform-{key}.json"


def peaks_from_stereo_samples(samples, buckets: int) -> list:
    """Interleaved s16 stereo samples -> [[(lo,hi),...] L, [...] R].

    Min/max pairs (not just peak height) so the waveform keeps its
    detailed Premiere look; normalised to the loudest peak.
    """
    frames = len(samples) // 2
    if frames < buckets or buckets <= 0:
        return []
    channels = []
    top = 1
    for ch in (0, 1):
        data = samples[ch::2]
        per = len(data) / buckets
        pairs = []
        for i in range(buckets):
            chunk = data[int(i * per):max(int((i + 1) * per),
                                           int(i * per) + 1)]
            lo, hi = min(chunk), max(chunk)
            top = max(top, hi, -lo)
            pairs.append([lo, hi])
        channels.append(pairs)
    scale = 32768.0
    # Normalise quiet recordings up so speech stays clearly visible,
    # but never amplify near-silence into fake loudness beyond full.
    gain = min(4.0, 0.98 * scale / top) if top else 1.0
    return [[[max(-1.0, lo / scale * gain), min(1.0, hi / scale * gain)]
             for lo, hi in pairs] for pairs in channels]


def waveform_peaks(source, ffmpeg: str, duration: float = 0.0,
                   buckets: int | None = None, cache_dir=None) -> list:
    """Stereo min/max waveform peaks for the Manual Trim timeline.

    Extracted once with ffmpeg and cached in the temp folder keyed by
    file path/size/mtime, so reopening the same video is instant.
    Returns [] when there is no usable audio. Never raises.
    """
    source = Path(source)
    if buckets is None:
        buckets = waveform_bucket_count(duration)
    cache_path = _waveform_cache_path(source, buckets, cache_dir)
    try:
        if cache_path.is_file() and cache_path.stat().st_size:
            data = json.loads(cache_path.read_text(encoding="utf-8"))
            if (isinstance(data, list) and len(data) == 2
                    and len(data[0]) == buckets):
                return data
    except (OSError, ValueError):
        pass
    sample_rate = int(min(16000, max(
        2000, buckets / max(float(duration or 1), 1.0) * 16)))
    cmd = [ffmpeg, "-v", "error", "-nostdin", "-i", str(source),
           "-map", "0:a:0", "-ac", "2", "-ar", str(sample_rate),
           "-f", "s16le", "-"]
    try:
        proc = run_hidden(cmd, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, timeout=900)
    except (OSError, subprocess.TimeoutExpired):
        return []
    if proc.returncode != 0 or not proc.stdout:
        return []
    samples = array.array("h")
    raw = proc.stdout[:len(proc.stdout) - (len(proc.stdout) % 2)]
    samples.frombytes(raw)
    peaks = peaks_from_stereo_samples(samples, buckets)
    if peaks:
        try:
            cache_path.parent.mkdir(parents=True, exist_ok=True)
            tmp = cache_path.with_suffix(".tmp.json")
            tmp.write_text(json.dumps(
                [[[round(lo, 4), round(hi, 4)] for lo, hi in pairs]
                 for pairs in peaks]), encoding="utf-8")
            tmp.replace(cache_path)
        except OSError:
            pass
    return peaks


def manual_plan(start: float, end: float, duration: float) -> TrimPlan:
    """Manual Trim: keep start..end, trim out before/after only."""
    start = max(0.0, min(float(start), float(duration)))
    end = max(0.0, min(float(end), float(duration)))
    if end - start < 0.1:
        raise TrimmerError("The marked range is too short to export.")
    return TrimPlan(cut_in=start, cut_out=end, first_content=start, last_content=end)


def make_preview_clip(source, ffmpeg: str, start: float, end: float,
                      dest) -> Path | None:
    """Small smooth proxy of the two-startings portion, with audio."""
    dest = Path(dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    for hwaccel in (True, False):
        try:
            proc = run_hidden(
                preview_clip_command(source, dest, ffmpeg, start, end,
                                     hwaccel=hwaccel),
                stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                timeout=600)
        except (OSError, subprocess.TimeoutExpired):
            continue
        if proc.returncode == 0 and dest.is_file() and dest.stat().st_size:
            return dest
    dest.unlink(missing_ok=True)
    return None


def cut_points(segments: list, duration: float, fps: float,
               chosen_starting: int | None = None,
               two: TwoStartings | None = None,
               buffer_frames: int = DEFAULT_BUFFER_FRAMES) -> TrimPlan:
    """Front/back cut points with the frame buffer (default 4)."""
    if not segments:
        raise TrimmerError(
            "No speech or content audio was detected, so there is "
            "nothing to trim to. The file will be skipped.")
    if fps <= 0:
        fps = 30.0
    buffer_seconds = normalise_buffer_frames(buffer_frames) / fps
    first_content = segments[0].start
    if two is not None and chosen_starting == 2:
        first_content = two.second.start
    elif two is not None and chosen_starting == 1:
        first_content = two.first.start
    last_content = segments[-1].end
    cut_in = max(0.0, first_content - buffer_seconds)
    cut_out = min(duration, last_content + buffer_seconds)
    if cut_out - cut_in < 0.1:
        raise TrimmerError(
            "The detected content is too short to export. "
            "The file will be skipped.")
    return TrimPlan(cut_in=cut_in, cut_out=cut_out,
                    first_content=first_content,
                    last_content=last_content,
                    two_startings=two, chosen_starting=chosen_starting)


# --------------------------------------------------------------------------
# Output naming: same name, never overwrite (01, 02, ...)
# --------------------------------------------------------------------------

def unique_output_path(output_dir, source_name: str) -> Path:
    output_dir = Path(output_dir)
    stem = Path(source_name).stem
    candidate = output_dir / f"{stem}.mp4"
    if not candidate.exists():
        return candidate
    n = 1
    while True:
        candidate = output_dir / f"{stem} {n:02d}.mp4"
        if not candidate.exists():
            return candidate
        n += 1


# --------------------------------------------------------------------------
# Export: Hybrid (fragmented) MP4, all audio tracks preserved
# --------------------------------------------------------------------------

def audio_bitrate_kbps(channels: int) -> int:
    if channels <= 1:
        return 96
    if channels == 2:
        return 192
    return min(64 * channels, 640)


def build_export_command(info: VideoInfo, plan: TrimPlan,
                         output_path: Path, ffmpeg: str) -> list:
    cmd = [ffmpeg, "-v", "error", "-y",
           "-ss", f"{plan.cut_in:.6f}", "-to", f"{plan.cut_out:.6f}",
           "-i", str(info.path),
           "-map", "0:v:0"]
    for i in range(len(info.audio_tracks)):
        cmd += ["-map", f"0:a:{i}"]
    cmd += ["-map_metadata", "0",
            "-c:v", "libx264", "-crf", str(CRF), "-preset", PRESET,
            "-pix_fmt", "yuv420p"]
    for i, track in enumerate(info.audio_tracks):
        cmd += [f"-c:a:{i}", "aac",
                f"-b:a:{i}", f"{audio_bitrate_kbps(track.channels)}k",
                f"-ac:a:{i}", str(track.channels),
                f"-ar:a:{i}", str(track.sample_rate)]
        if track.channel_layout:
            cmd += [f"-channel_layout:a:{i}", track.channel_layout]
        if track.language:
            cmd += [f"-metadata:s:a:{i}", f"language={track.language}"]
        if track.title:
            cmd += [f"-metadata:s:a:{i}", f"title={track.title}"]
    # Hybrid MP4: OBS-style fragmented MP4 (moof fragments, empty moov),
    # so the file stays playable even if writing is interrupted.
    cmd += ["-movflags", "+frag_keyframe+empty_moov+default_base_moof",
            "-frag_duration", "2000000",
            "-progress", "pipe:1", "-nostats",
            str(output_path)]
    return cmd


def _run_ffmpeg_progress(cmd, expected_seconds, progress_cb, cancel_event):
    proc = popen_hidden(cmd, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, text=True)
    stderr_tail: list[str] = []

    def _drain_stderr():
        for line in proc.stderr:
            stderr_tail.append(line.rstrip())
            del stderr_tail[:-20]

    thread = threading.Thread(target=_drain_stderr, daemon=True)
    thread.start()
    try:
        for line in proc.stdout:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
                proc.wait()
                raise CancelledError()
            line = line.strip()
            if line.startswith("out_time_ms=") and progress_cb:
                try:
                    done = int(line.split("=", 1)[1]) / 1_000_000.0
                except ValueError:
                    continue
                frac = done / expected_seconds if expected_seconds > 0 else 0
                progress_cb(min(1.0, max(0.0, frac)))
    finally:
        if proc.poll() is None:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
            proc.wait()
    thread.join(timeout=2)
    if cancel_event is not None and cancel_event.is_set():
        raise CancelledError()
    if proc.returncode != 0:
        tail = "\n".join(stderr_tail[-5:])
        raise TrimmerError(f"ffmpeg export failed.\n{tail}")


def verify_output(path: Path, info: VideoInfo, plan: TrimPlan,
                  ffprobe: str) -> dict:
    """Probe the finished file against the source and the plan."""
    out = probe_video(path, ffprobe)
    problems = []
    if (out.width, out.height) != (info.width, info.height):
        problems.append(
            f"resolution {out.width}x{out.height} != source "
            f"{info.width}x{info.height}")
    if abs(out.fps - info.fps) > 0.6:
        problems.append(f"fps {out.fps:.3f} != source {info.fps:.3f}")
    if len(out.audio_tracks) != len(info.audio_tracks):
        problems.append(
            f"{len(out.audio_tracks)} audio tracks != source "
            f"{len(info.audio_tracks)}")
    else:
        for want, got in zip(info.audio_tracks, out.audio_tracks):
            if got.channels != want.channels:
                problems.append(
                    f"audio track channels {got.channels} != {want.channels}")
            if got.sample_rate != want.sample_rate:
                problems.append(
                    f"audio sample rate {got.sample_rate} != "
                    f"{want.sample_rate}")
    if abs(out.duration - plan.duration) > 1.0:
        problems.append(
            f"duration {out.duration:.2f}s != expected "
            f"{plan.duration:.2f}s")
    if problems:
        raise TrimmerError("Output verification failed: "
                           + "; ".join(problems))
    return {"duration": out.duration, "width": out.width,
            "height": out.height, "fps": out.fps,
            "audio_tracks": len(out.audio_tracks),
            "size": path.stat().st_size}


def is_fragmented_mp4(path: Path) -> bool:
    """True if the MP4 carries moof fragment boxes (Hybrid MP4)."""
    try:
        with open(path, "rb") as fh:
            head = fh.read(1 << 20)
    except OSError:
        return False
    return b"moof" in head


# --------------------------------------------------------------------------
# Settings + completion sound
# --------------------------------------------------------------------------

def load_settings(app_dir: Path) -> dict:
    try:
        data = json.loads((Path(app_dir) / "settings.json")
                          .read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, json.JSONDecodeError):
        return {}


def save_settings(app_dir: Path, settings: dict) -> None:
    try:
        (Path(app_dir) / "settings.json").write_text(
            json.dumps(settings, indent=2) + "\n", encoding="utf-8")
    except OSError:
        pass


def prepare_custom_sound(source_path, app_dir: Path, ffmpeg: str) -> Path:
    """Convert an uploaded wav/mp3/mp4 completion sound to custom_sound.wav."""
    source_path = Path(source_path)
    if not source_path.is_file():
        raise TrimmerError("That sound file was not found.")
    dest = Path(app_dir) / "custom_sound.wav"
    cmd = [ffmpeg, "-v", "error", "-y", "-i", str(source_path),
           "-t", "15", "-vn", "-ac", "2", "-ar", "48000", str(dest)]
    proc = run_hidden(cmd, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, timeout=120)
    if proc.returncode != 0 or not dest.is_file():
        raise TrimmerError(
            "Could not extract audio from that file. "
            "Please choose a wav, mp3, or mp4 with sound.")
    return dest


# --------------------------------------------------------------------------
# Queue processing
# --------------------------------------------------------------------------

@dataclass
class FileResult:
    source: Path
    output: Path | None = None
    error: str = ""
    plan: TrimPlan | None = None
    verified: dict | None = None

    @property
    def ok(self) -> bool:
        return self.output is not None and not self.error


@dataclass
class QueueResult:
    results: list = field(default_factory=list)
    cancelled: bool = False

    @property
    def successes(self) -> list:
        return [r for r in self.results if r.ok]

    @property
    def failures(self) -> list:
        return [r for r in self.results if not r.ok]

    @property
    def failed_sources(self) -> list:
        return [r.source for r in self.failures]


def process_one(source, output_dir, ffmpeg, ffprobe,
                two_startings_cb=None, progress_cb=None,
                cancel_event=None,
                buffer_frames: int = DEFAULT_BUFFER_FRAMES) -> FileResult:
    """Trim one file. two_startings_cb(source, info, two) -> 1, 2 or None
    (None = skip this file). It is only called when two startings are
    detected; the queue waits for the answer."""
    source = Path(source)
    output_dir = Path(output_dir)
    output_path: Path | None = None
    try:
        if cancel_event is not None and cancel_event.is_set():
            raise CancelledError()
        info = probe_video(source, ffprobe)
        levels = analyse_audio_activity(info, ffmpeg, cancel_event)
        segments = segments_from_windows(levels)
        if not segments:
            raise TrimmerError(
                "No speech or content audio was detected in "
                f"{source.name}. It will be skipped.")
        two = detect_two_startings(segments)
        chosen = None
        if two is not None:
            if two_startings_cb is None:
                raise TrimmerError(
                    "The front appears to have two startings and no "
                    "choice was made. It will be skipped.")
            chosen = two_startings_cb(source, info, two)
            if cancel_event is not None and cancel_event.is_set():
                raise CancelledError()
            if chosen not in (1, 2):
                raise TrimmerError(
                    "Skipped: two startings at the front, no starting "
                    "was chosen.")
        plan = cut_points(segments, info.duration, info.fps,
                          chosen_starting=chosen, two=two,
                          buffer_frames=buffer_frames)
        output_dir.mkdir(parents=True, exist_ok=True)
        output_path = unique_output_path(output_dir, source.name)
        cmd = build_export_command(info, plan, output_path, ffmpeg)
        _run_ffmpeg_progress(cmd, plan.duration, progress_cb, cancel_event)
        verified = verify_output(output_path, info, plan, ffprobe)
        return FileResult(source=source, output=output_path, plan=plan,
                          verified=verified)
    except CancelledError:
        if output_path is not None:
            output_path.unlink(missing_ok=True)
        raise
    except TrimmerError as exc:
        if output_path is not None:
            output_path.unlink(missing_ok=True)
        return FileResult(source=source, error=str(exc))
    except Exception as exc:  # keep the queue going on unexpected errors
        if output_path is not None:
            output_path.unlink(missing_ok=True)
        return FileResult(source=source, error=f"Unexpected error: {exc}")


def process_manual(source, output_dir, ffmpeg, ffprobe, start, end,
                   progress_cb=None, cancel_event=None) -> FileResult:
    """Manual Trim one file between marked start/end (Hybrid MP4,
    all audio tracks, same-name/01/02 naming)."""
    source = Path(source); output_dir = Path(output_dir); output_path = None
    try:
        if cancel_event is not None and cancel_event.is_set():
            raise CancelledError()
        info = probe_video(source, ffprobe)
        plan = manual_plan(start, end, info.duration)
        output_dir.mkdir(parents=True, exist_ok=True)
        output_path = unique_output_path(output_dir, source.name)
        cmd = build_export_command(info, plan, output_path, ffmpeg)
        _run_ffmpeg_progress(cmd, plan.duration, progress_cb, cancel_event)
        verified = verify_output(output_path, info, plan, ffprobe)
        return FileResult(source=source, output=output_path, plan=plan, verified=verified)
    except CancelledError:
        if output_path is not None: output_path.unlink(missing_ok=True)
        raise
    except TrimmerError as exc:
        if output_path is not None: output_path.unlink(missing_ok=True)
        return FileResult(source=source, error=str(exc))
    except Exception as exc:
        if output_path is not None: output_path.unlink(missing_ok=True)
        return FileResult(source=source, error=f"Unexpected error: {exc}")


def process_queue(sources, output_dir, ffmpeg, ffprobe,
                  two_startings_cb=None, progress_cb=None,
                  cancel_event=None,
                  buffer_frames: int = DEFAULT_BUFFER_FRAMES) -> QueueResult:
    """Trim every queued file in order; failures are skipped + reported.

    progress_cb(fraction, message) covers the whole queue.
    """
    sources = [Path(s) for s in sources]
    result = QueueResult()
    total = max(1, len(sources))
    for i, source in enumerate(sources):
        if cancel_event is not None and cancel_event.is_set():
            result.cancelled = True
            break

        def _file_progress(frac, i=i, source=source):
            if progress_cb:
                progress_cb((i + frac) / total,
                            f"Trimming {i + 1} of {total}: {source.name}")

        if progress_cb:
            progress_cb(i / total,
                        f"Checking {i + 1} of {total}: {source.name}")
        try:
            file_result = process_one(
                source, output_dir, ffmpeg, ffprobe,
                two_startings_cb=two_startings_cb,
                progress_cb=_file_progress, cancel_event=cancel_event,
                buffer_frames=buffer_frames)
        except CancelledError:
            result.cancelled = True
            break
        result.results.append(file_result)
        if progress_cb:
            progress_cb((i + 1) / total,
                        f"Done {i + 1} of {total}: {source.name}")
    return result
