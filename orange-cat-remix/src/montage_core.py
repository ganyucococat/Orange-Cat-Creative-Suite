"""Core logic for Orange Cat Remix.

No GUI dependencies: everything here is testable on any platform with
ffmpeg/ffprobe available. The GUI (gui.py) is a thin layer over this module.

Montage rules implemented (Episodic Review Montage, 13 Dec 2026 + general
montage instructions):
  * single source per montage, exact 5.000s clips, scrambled order, hard cuts
  * 5 min = 60 clips, 10 min = 120 clips (single file)
  * skip OP/ED/title/post-credits/previews/ads: auto-detect best effort when
    the user entered no exclusion ranges; if ANY non-zero user range is
    entered, auto-detection is OFF and only the user ranges are excluded
  * action-favouring heuristic clip selection (motion / scene-change /
    audio-energy), still-frame rejection, spread across the source
  * scarce footage: offset variants (>=2.5s shift), then exact repeats
    spaced far apart; repeats are reported only in the output filename
  * output 1920x1080, source fps, H.264 CRF 17 preset veryfast, yuv420p,
    lanczos scale, pillarbox for 4:3, no audio stream, ffprobe-verified
  * never overwrite (-02, -03, ...), never delete source files
"""

from __future__ import annotations

import json
import math
import os
import random
import re
import shutil
import subprocess
import tempfile
import threading
from dataclasses import dataclass, field
from pathlib import Path

VERSION = "V0.04"  # internal only; shown only in the zip filename
APP_NAME = "Orange Cat Remix"
CLIP_SECONDS = 5.0
OUTPUT_WIDTH = 1920
OUTPUT_HEIGHT = 1080
VIDEO_EXTENSIONS = {
    ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".m4v",
    ".mpg", ".mpeg", ".ts", ".m2ts", ".3gp",
}
AUDIO_EXTENSIONS = {".wav", ".mp3"}
SOUND_EXTENSIONS = AUDIO_EXTENSIONS | {".mp4"}


class MontageError(Exception):
    """A file-level failure; the queue skips the file and continues."""


class CancelledError(Exception):
    """The user cancelled the whole queue."""


# CREATE_NO_WINDOW: never flash a black console window on Windows when
# ffmpeg/ffprobe (console programs) are launched from the GUI apps.
CREATE_NO_WINDOW = 0x08000000


def hidden_subprocess_kwargs(platform_name: str | None = None) -> dict:
    """Kwargs for subprocess.run/Popen that suppress console windows.

    On Windows: CREATE_NO_WINDOW creation flag plus a hidden
    STARTUPINFO. Everywhere else: no extra kwargs. Every subprocess in
    both apps must go through this (scrubbing, probing, exporting).
    """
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


# --------------------------------------------------------------------------
# Timecodes and exclusion ranges
# --------------------------------------------------------------------------

_TIMECODE_RE = re.compile(
    r"^\s*(\d{1,3}):([0-5]?\d):([0-5]?\d)(?:\.(\d{1,3}))?\s*$")


def parse_timecode(text: str) -> float:
    """Parse an HH:MM:SS timecode into seconds. Raises ValueError."""
    if text is None:
        raise ValueError("empty timecode")
    m = _TIMECODE_RE.match(str(text))
    if not m:
        raise ValueError(f"invalid timecode {text!r}; expected HH:MM:SS")
    hours, minutes, seconds = int(m.group(1)), int(m.group(2)), int(m.group(3))
    frac = float("0." + m.group(4)) if m.group(4) else 0.0
    return hours * 3600 + minutes * 60 + seconds + frac


def normalise_timecode_text(text: str) -> str:
    """Auto-pad a typed timecode: '00:00:8' -> '00:00:08'.

    Single-digit minutes/seconds are accepted and padded, so typing
    8 never triggers an HH:MM:SS format error. Invalid text is
    returned unchanged (validation reports it as before)."""
    try:
        return format_timecode(parse_timecode(text))
    except (ValueError, TypeError):
        return str(text)


def format_timecode(seconds: float) -> str:
    seconds = max(0.0, float(seconds))
    total = int(round(seconds))
    return f"{total // 3600:02d}:{(total % 3600) // 60:02d}:{total % 60:02d}"


@dataclass(frozen=True)
class ExclusionRange:
    start: float
    end: float

    @property
    def is_zero(self) -> bool:
        return self.start == 0 and self.end == 0

    def overlaps(self, start: float, end: float) -> bool:
        return start < self.end and end > self.start


def normalise_user_ranges(rows) -> list[ExclusionRange]:
    """Validate (start_text, end_text) rows from the GUI.

    Returns only the non-zero ranges. An empty return value means the user
    entered no ranges, so auto-detection applies. If any non-zero range is
    present, auto-detection is OFF (Cat's correction, 2026-12-13).
    Raises ValueError with a user-readable message on bad input.
    """
    ranges: list[ExclusionRange] = []
    for i, (start_text, end_text) in enumerate(rows, start=1):
        try:
            start = parse_timecode(start_text)
            end = parse_timecode(end_text)
        except ValueError:
            raise ValueError(
                f"Exclusion row {i}: timecodes must be in HH:MM:SS format."
            ) from None
        if start == 0 and end == 0:
            continue
        if end <= start:
            raise ValueError(
                f"Exclusion row {i}: end time must be after start time "
                f"(or leave both as 00:00:00)."
            )
        ranges.append(ExclusionRange(start, end))
    return ranges


def auto_detect_enabled(user_ranges) -> bool:
    """Auto-detection runs only when the user entered no ranges at all."""
    return len(user_ranges) == 0


def library_scan_enabled(user_ranges, extra_checks: bool = False,
                         include_full_video: bool = False,
                         range_selection=None) -> bool:
    """Library OP/ED scan rule (Cat, V0.03; detection engine unchanged).

    No custom timestamps: the library scan ALWAYS runs.
    Custom timestamps exist: "Extra checks included" decides whether
    the library scan is added on top of the manual ranges.
    Include-full-video and Selection/Range mode skip it entirely.
    """
    if include_full_video or range_selection is not None:
        return False
    if not user_ranges:
        return True
    return bool(extra_checks)


def effective_user_ranges(source, global_ranges, per_file_ranges=None):
    """Ranges for one queued video: its own set if it has one, else global.

    per_file_ranges maps str(source path) -> list[ExclusionRange] for
    videos with their own timestamps; missing/None means global.
    """
    if per_file_ranges:
        own = per_file_ranges.get(str(source),
                                  per_file_ranges.get(Path(source)))
        if own is not None:
            return list(own)
    return list(global_ranges or [])


def format_minutes(minutes) -> str:
    """5 -> '5', 7.5 -> '7.5' (custom output time label/filename)."""
    value = float(minutes)
    return str(int(value)) if value == int(value) else f"{value:g}"


def clips_for_minutes(minutes) -> int:
    """Exact 5s clips for an output time (5/10/Custom minutes)."""
    return max(1, int(round(float(minutes) * 12)))


def _per_file_value(mapping, source):
    if not mapping:
        return None
    return mapping.get(str(source), mapping.get(Path(source)))


def effective_minutes(source, minutes, per_file_minutes=None):
    own = _per_file_value(per_file_minutes, source)
    return float(own) if own is not None else float(minutes)


def effective_option(source, key, default, per_file_options=None):
    own = _per_file_value(per_file_options, source)
    if isinstance(own, dict) and key in own and own[key] is not None:
        return own[key]
    return default


def has_varied_settings(sources, per_file_ranges=None,
                        per_file_minutes=None, minutes=None,
                        per_file_options=None) -> bool:
    """True when any queued video overrides the shared options."""
    for source in sources:
        if _per_file_value(per_file_ranges, source) is not None:
            return True
        own_minutes = _per_file_value(per_file_minutes, source)
        if own_minutes is not None and (
                minutes is None or float(own_minutes) != float(minutes)):
            return True
        if _per_file_value(per_file_options, source):
            return True
    return False


def _ranges_text(ranges) -> str:
    if not ranges:
        return "no manual ranges (auto-detect)"
    return ", ".join(
        f"{format_timecode(r.start)}–{format_timecode(r.end)}"
        for r in ranges)


def queue_settings_lines(sources, global_ranges=None,
                         per_file_ranges=None, minutes=None,
                         per_file_minutes=None,
                         per_file_options=None) -> list[str]:
    """Confirmation lines: every queued video + applied settings.

    No global timestamps (V0.04): a video without its own ranges uses
    auto-detection + library scan. Shared options are unlabeled.
    """
    lines = []
    for i, source in enumerate(sources, start=1):
        own = _per_file_value(per_file_ranges, source)
        parts = []
        if minutes is not None or per_file_minutes:
            parts.append(
                f"{format_minutes(effective_minutes(source, minutes or 5, per_file_minutes))} min")
        if own:
            parts.append(f"★ timestamps: {_ranges_text(own)}")
        else:
            parts.append("timestamps: auto-detect + library scan")
        opts = _per_file_value(per_file_options, source) or {}
        flags = [label for key, label in (
            ("review", "review"), ("extra_checks", "extra checks"),
            ("include_post_credits", "post-credits"),
            ("include_full_video", "full video")) if opts.get(key)]
        if flags:
            parts.append("★ " + ", ".join(flags))
        lines.append(f"{i}. {Path(source).name} — " + "; ".join(parts))
    return lines


def normalise_selection_segments(segments, duration: float):
    """Selected segment(s) for Selection Montage, clamped + merged.

    Accepts one (start, end) pair or a list of pairs. Segments may
    overlap (Cat): overlapping/adjacent ones merge for clip picking,
    so no clip is double-counted. Only the selected range(s) are
    used for the montage."""
    if segments is None:
        return []
    if (isinstance(segments, (list, tuple)) and len(segments) == 2
            and all(isinstance(v, (int, float)) for v in segments)):
        segments = [segments]
    cleaned = []
    for seg in segments or []:
        start = max(0.0, min(float(duration), float(seg[0])))
        end = max(0.0, min(float(duration), float(seg[1])))
        if end > start:
            cleaned.append(ExclusionRange(start, end))
    return merge_ranges(cleaned)


def range_selection_exclusions(range_start, range_end=None,
                               duration: float = 0.0) -> list[ExclusionRange]:
    """Selection Montage: only the selected range(s) are montaged.

    Accepts (start, end, duration) or (segments, duration=...).
    Everything outside the selected segment(s) is excluded."""
    if range_end is None or isinstance(range_start, (list, tuple)) and \
            range_start and isinstance(range_start[0], (list, tuple)):
        segments = normalise_selection_segments(range_start, duration)
    else:
        segments = normalise_selection_segments(
            [(range_start, range_end)], duration)
    total = sum(seg.end - seg.start for seg in segments)
    if total < CLIP_SECONDS:
        raise MontageError(
            "The selected range is shorter than 5 seconds, so no "
            "5-second clip fits inside it. Widen the range.")
    ranges = []
    cursor = 0.0
    for seg in segments:
        if seg.start > cursor:
            ranges.append(ExclusionRange(cursor, seg.start))
        cursor = max(cursor, seg.end)
    if cursor < duration:
        ranges.append(ExclusionRange(cursor, float(duration)))
    return ranges


def range_mode_allowed(source_count: int) -> bool:
    """Range selection mode allows only 1 video at a time."""
    return source_count == 1


def is_excluded(start: float, end: float, ranges) -> bool:
    return any(r.overlaps(start, end) for r in ranges)


def merge_ranges(ranges) -> list[ExclusionRange]:
    if not ranges:
        return []
    ordered = sorted(ranges, key=lambda r: r.start)
    merged = [ordered[0]]
    for r in ordered[1:]:
        last = merged[-1]
        if r.start <= last.end:
            merged[-1] = ExclusionRange(last.start, max(last.end, r.end))
        else:
            merged.append(r)
    return merged


# --------------------------------------------------------------------------
# Tool discovery / probing
# --------------------------------------------------------------------------

def find_tool(name: str, app_dir: Path | None = None) -> str:
    """Locate ffmpeg/ffprobe: bundled tools/ folder first, then PATH."""
    candidates = []
    if app_dir is not None:
        candidates.append(Path(app_dir) / "tools" / f"{name}.exe")
        candidates.append(Path(app_dir) / "tools" / name)
    for cand in candidates:
        if cand.is_file():
            return str(cand)
    found = shutil.which(name)
    if found:
        return found
    raise MontageError(
        f"{name} was not found. The portable folder should contain "
        f"tools\\{name}.exe — please re-extract the full zip."
    )


@dataclass
class VideoInfo:
    path: Path
    duration: float
    width: int
    height: int
    fps: float
    has_audio: bool
    video_codec: str = ""


def _run_capture(cmd, timeout=120):
    return run_hidden(
        cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        timeout=timeout, check=False,
    )


def probe_video(path, ffprobe: str) -> VideoInfo:
    path = Path(path)
    if not path.is_file():
        raise MontageError(f"File not found: {path.name}")
    cmd = [
        ffprobe, "-v", "error", "-print_format", "json",
        "-show_format", "-show_streams", str(path),
    ]
    try:
        proc = _run_capture(cmd)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise MontageError(f"Could not probe {path.name}: {exc}") from exc
    if proc.returncode != 0:
        raise MontageError(
            f"Could not read {path.name} as a video file "
            f"(ffprobe error). It will be skipped."
        )
    try:
        data = json.loads(proc.stdout.decode("utf-8", "replace"))
    except json.JSONDecodeError as exc:
        raise MontageError(f"Could not probe {path.name}: {exc}") from exc
    streams = data.get("streams", [])
    video = next((s for s in streams if s.get("codec_type") == "video"), None)
    if video is None:
        raise MontageError(f"{path.name} has no video stream. It will be skipped.")
    duration = float(data.get("format", {}).get("duration") or video.get("duration") or 0)
    if duration <= 0:
        raise MontageError(f"Could not determine the duration of {path.name}.")
    fps = _parse_fps(video.get("avg_frame_rate") or video.get("r_frame_rate"))
    if fps <= 0:
        fps = 30.0
    return VideoInfo(
        path=path,
        duration=duration,
        width=int(video.get("width") or 0),
        height=int(video.get("height") or 0),
        fps=fps,
        has_audio=any(s.get("codec_type") == "audio" for s in streams),
        video_codec=str(video.get("codec_name") or ""),
    )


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


# --------------------------------------------------------------------------
# Source analysis (motion / stills / black / audio energy)
# --------------------------------------------------------------------------

@dataclass
class SourceAnalysis:
    info: VideoInfo
    step: float = 0.5                     # seconds between sampled frames
    motion: list = field(default_factory=list)    # mean abs diff per step
    brightness: list = field(default_factory=list)  # mean luma 0-255 per frame
    audio_rms: list = field(default_factory=list)   # RMS 0-1 per step
    edge: list = field(default_factory=list)  # mean horiz. gradient per frame
    # (credits text / armored detail score high, plain dialogue lower;
    # finetuned on Cat's samples 2026-12-13)

    @property
    def frames(self) -> int:
        return len(self.brightness)


def analyse_source(info: VideoInfo, ffmpeg: str, cancel_event=None,
                   progress_cb=None) -> SourceAnalysis:
    """Sample the source at 2 fps, small grayscale, and measure motion.

    Also measures per-0.5s audio RMS when an audio stream exists.
    """
    analysis = SourceAnalysis(info=info)
    # 160x54 (was 160x90): keeping the width preserves the calibrated
    # horizontal-gradient (edge) scale; fewer rows keep the
    # pure-Python per-pixel loops faster.
    width, height = 160, 54
    frame_size = width * height
    cmd = [
        ffmpeg, "-v", "error", "-i", str(info.path),
        "-map", "0:v:0", "-vf", f"fps=2,scale={width}:{height},format=gray",
        "-f", "rawvideo", "-",
    ]
    prev = None
    proc = popen_hidden(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
                raise CancelledError()
            chunk = proc.stdout.read(frame_size)
            if len(chunk) < frame_size:
                break
            analysis.brightness.append(sum(chunk) / frame_size)
            # Edge density: mean absolute horizontal gradient, sampled
            # every 2nd pixel to keep the loop cheap.
            edge_total = 0
            for row in range(height):
                base = row * width
                line = chunk[base:base + width]
                for a, b in zip(line[::2], line[1::2]):
                    edge_total += a - b if a >= b else b - a
            analysis.edge.append(edge_total / (frame_size / 2))
            if prev is not None:
                diff = 0
                # sum of absolute differences; bytes iterate as ints
                for a, b in zip(chunk, prev):
                    diff += a - b if a >= b else b - a
                analysis.motion.append(diff / frame_size)
            prev = chunk
            if progress_cb and info.duration > 0:
                done = len(analysis.brightness) * analysis.step
                progress_cb(min(1.0, done / info.duration))
    finally:
        if proc.poll() is None:
            proc.kill()
        if proc.stdout is not None:
            proc.stdout.close()
        proc.wait()
    if analysis.frames < 2:
        raise MontageError(f"Could not decode video frames from {info.path.name}.")

    if info.has_audio:
        analysis.audio_rms = _analyse_audio(info, ffmpeg, analysis.step, cancel_event)
    return analysis


def _analyse_audio(info: VideoInfo, ffmpeg: str, step: float, cancel_event=None):
    sample_rate = 8000
    per_step = int(sample_rate * step)
    cmd = [
        ffmpeg, "-v", "error", "-i", str(info.path),
        "-map", "0:a:0", "-ac", "1", "-ar", str(sample_rate),
        "-f", "s16le", "-",
    ]
    rms_values = []
    proc = popen_hidden(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
                raise CancelledError()
            chunk = proc.stdout.read(per_step * 2)
            if len(chunk) < 2:
                break
            count = len(chunk) // 2
            total = 0.0
            for i in range(count):
                sample = int.from_bytes(chunk[2 * i:2 * i + 2], "little", signed=True)
                total += sample * sample
            rms_values.append(math.sqrt(total / count) / 32768.0)
    finally:
        if proc.poll() is None:
            proc.kill()
        if proc.stdout is not None:
            proc.stdout.close()
        proc.wait()
    return rms_values


# --------------------------------------------------------------------------
# Auto-detection of OP/ED/ads (best effort; only when no user ranges)
# --------------------------------------------------------------------------

def _song_segment(analysis: SourceAnalysis, tail: bool):
    """Detect a sustained-song OP (head) or ED-credits (tail) segment.

    Finetuned 2026-12-13 on Cat's 6 sample episodes. A song segment is
    60-105s of loud, *steady* audio (low RMS variation between 5s
    bins, unlike dialogue/battle) with frequent cuts (OP) or
    credits-like edge density with calmer motion (ED). On the samples
    this found 5/6 OPs and 5/5 EDs (My-Th ep13 has no ED and was
    correctly rejected); boundaries are then expanded over adjacent
    loud bins. Returns an ExclusionRange or None. Library OP/ED
    matching remains the precise path; this is the no-library fallback.
    """
    step = analysis.step
    duration = analysis.info.duration
    rms = analysis.audio_rms
    edge = analysis.edge
    motion = analysis.motion
    if len(rms) < 200 or len(edge) < 200 or duration < 600:
        return None
    ordered = sorted(rms)
    median_rms = ordered[len(ordered) // 2]
    if median_rms <= 0:
        return None
    if tail:
        zone_lo, zone_hi = max(0.0, duration - 360.0), duration
    else:
        # OPs can start late after a cold open (My-Th 182s, Blazar
        # 148s in the samples) but not beyond ~200s.
        zone_lo, zone_hi = 0.0, min(duration, 360.0)

    def segment_stats(start, end):
        i0, i1 = int(start / step), int(end / step)
        window = rms[i0:i1]
        if len(window) < 100:
            return None
        bins = []
        bin_len = max(1, int(5.0 / step))
        for b in range(0, len(window) - bin_len + 1, bin_len):
            bins.append(sum(window[b:b + bin_len]) / bin_len)
        if not bins:
            return None
        mean_rms = sum(window) / len(window)
        bin_mean = sum(bins) / len(bins)
        variance = sum((b - bin_mean) ** 2 for b in bins) / len(bins)
        cv = math.sqrt(variance) / max(bin_mean, 1e-9)
        loud = sum(1 for b in bins
                   if b > median_rms * (1.15 if tail else 1.3)) / len(bins)
        edge_mean = sum(edge[i0:i1]) / max(1, i1 - i0)
        motion_mean = sum(motion[i0:i1]) / max(1, i1 - i0) if motion else 0.0
        cuts = (sum(1 for m in motion[i0:i1] if m > 18.0)
                / max(1, i1 - i0)) if motion else 0.0
        if tail:
            score = ((mean_rms / median_rms) * loud * (1 - min(cv, 1.0))
                     * (edge_mean / 8.0) * (20.0 / max(motion_mean, 8.0)))
        else:
            score = ((mean_rms / median_rms) * loud * (1 - min(cv, 1.0))
                     * (0.7 + cuts))
        return score, cv, loud, edge_mean

    best = None
    start = zone_lo
    while start <= min(zone_hi - 50.0, 200.0 if not tail else zone_hi):
        for length in (60.0, 75.0, 90.0, 105.0):
            end = min(start + length, zone_hi)
            stats = segment_stats(start, end)
            if stats and (best is None or stats[0] > best[0]):
                best = (stats[0], start, end) + stats[1:]
        start += 5.0
    if best is None:
        return None
    score, start, end, cv, loud, edge_mean = best
    if tail:
        if score < 0.8:
            return None
    elif not (score >= 1.2
              or (score >= 0.5 and edge_mean >= 8.0 and cv <= 0.15
                  and loud >= 0.3)):
        return None

    def bin_rms(at):
        i0 = int(at / step)
        window = rms[i0:i0 + int(5.0 / step)]
        return sum(window) / len(window) if window else 0.0

    while (start - 5.0 >= zone_lo and end - start < 130.0
           and bin_rms(start - 5.0) > median_rms * 1.3):
        start -= 5.0
    while (end + 5.0 <= zone_hi and end - start < 130.0
           and bin_rms(end) > median_rms * 1.05):
        end += 5.0
    if tail:
        # ED + preview/ads after it are all excluded (guidelines).
        end = duration
    return ExclusionRange(round(start, 1), round(end, 1))


def auto_detect_exclusions(analysis: SourceAnalysis) -> list[ExclusionRange]:
    """Best-effort OP/ED/ad/title detection.

    Removes black/silent leaders and trailers, still-heavy
    (title-card-like) segments in the first/last four minutes,
    black-frame ad-break boundaries, and sustained-song OP /
    ED-credits segments (see _song_segment). User exclusion ranges
    override it completely (entering any range turns this off), and
    library OP/ED matching is the precise path when a library clip
    exists.
    """
    step = analysis.step
    duration = analysis.info.duration
    ranges: list[ExclusionRange] = []
    brightness = analysis.brightness
    motion = analysis.motion
    n = len(brightness)
    if n == 0:
        return ranges

    def t(index):
        return index * step

    # Leading / trailing black runs.
    i = 0
    while i < n and brightness[i] < 14:
        i += 1
    if i >= 2:
        ranges.append(ExclusionRange(0.0, t(i)))
    j = n - 1
    while j >= 0 and brightness[j] < 14:
        j -= 1
    if n - 1 - j >= 2:
        ranges.append(ExclusionRange(t(j + 1), duration))

    # Still-heavy segments (>=10s, mostly near-static) in head/tail zones:
    # title cards, logo holds, preview cards.
    head_end = min(duration, 240.0)
    tail_start = max(0.0, duration - 240.0)
    for zone_start, zone_end in ((0.0, head_end), (tail_start, duration)):
        idx_start = int(zone_start / step)
        idx_end = min(len(motion), int(zone_end / step))
        run_start = None
        still_in_run = 0
        for idx in range(idx_start, idx_end + 1):
            is_still = idx < idx_end and motion[idx] < 2.0
            if is_still:
                if run_start is None:
                    run_start = idx
                    still_in_run = 0
                still_in_run += 1
            else:
                if run_start is not None and still_in_run * step >= 10.0:
                    ranges.append(ExclusionRange(t(run_start), t(idx) + step))
                run_start = None
                still_in_run = 0

    # Black-frame runs in the middle (ad-break boundaries): exclude the
    # black run itself with a small margin. Clips overlapping black are
    # also rejected by scoring, so this is a belt-and-braces measure.
    idx = 0
    while idx < n:
        if brightness[idx] < 10:
            start_idx = idx
            while idx < n and brightness[idx] < 10:
                idx += 1
            if (idx - start_idx) * step >= 0.8 and 5 < t(start_idx) < duration - 5:
                ranges.append(ExclusionRange(max(0.0, t(start_idx) - 1.0),
                                             min(duration, t(idx) + 1.0)))
        else:
            idx += 1

    # Sustained-song OP / ED-credits segments (finetuned on samples).
    for tail in (False, True):
        segment = _song_segment(analysis, tail)
        if segment is not None:
            ranges.append(segment)

    return merge_ranges(ranges)


# --------------------------------------------------------------------------
# Candidate windows and clip selection
# --------------------------------------------------------------------------

@dataclass
class Candidate:
    start: float
    score: float
    still_pairs: int = 0
    qualified: bool = True


@dataclass
class ClipPick:
    start: float
    kind: str = "distinct"   # distinct | offset | repeat
    score: float = 0.0


def build_candidates(analysis: SourceAnalysis, exclusions,
                     step: float = 2.5) -> list[Candidate]:
    """Score every possible 5s window (starts every `step` seconds)."""
    duration = analysis.info.duration
    frame_step = analysis.step
    motion = analysis.motion
    brightness = analysis.brightness
    audio = analysis.audio_rms
    edge = analysis.edge
    candidates: list[Candidate] = []
    if duration < CLIP_SECONDS:
        return candidates

    # Normalisation references (robust percentiles-ish via sorted sample).
    def _ref(values, fallback):
        if not values:
            return fallback
        ordered = sorted(values)
        return max(ordered[int(0.9 * (len(ordered) - 1))], 1e-6)

    motion_ref = _ref(motion, 10.0)
    audio_ref = _ref(audio, 0.2)
    edge_ref = _ref(edge, 10.0)

    start = 0.0
    while start + CLIP_SECONDS <= duration + 1e-6:
        end = start + CLIP_SECONDS
        if not is_excluded(start, end, exclusions):
            i0 = int(start / frame_step)
            i1 = min(len(motion), int(end / frame_step))
            window_motion = motion[i0:i1]
            # Still test from the guidelines: 9 frame pairs at 0.5s spacing,
            # reject if >=4 pairs near-static (MAD < 5) or a run of 3+.
            pairs = window_motion[:9]
            still = [1 if m < 5.0 else 0 for m in pairs]
            still_pairs = sum(still)
            run = best_run = 0
            for s in still:
                run = run + 1 if s else 0
                best_run = max(best_run, run)
            qualified = not (still_pairs >= 4 or best_run >= 3)

            mean_motion = sum(window_motion) / len(window_motion) if window_motion else 0.0
            # Scene-change energy: large spikes suggest cuts/action beats.
            spikes = sum(1 for m in window_motion if m > max(18.0, motion_ref * 1.5))
            b0 = int(start / frame_step)
            b1 = min(len(brightness), int(end / frame_step))
            window_bright = brightness[b0:b1] or [0.0]
            black_fraction = sum(1 for b in window_bright if b < 12) / len(window_bright)
            if black_fraction > 0.34:
                qualified = False
            audio_score = 0.0
            if audio:
                a0 = int(start / frame_step)
                a1 = min(len(audio), int(end / frame_step))
                if a1 > a0:
                    audio_score = (sum(audio[a0:a1]) / (a1 - a0)) / audio_ref

            # Edge/detail bonus: armored/monster/transformation shots
            # carry far more fine detail than dialogue close-ups
            # (ep13 samples: edge 9.2 action vs 7.4 dialogue windows).
            edge_score = 0.0
            if edge:
                window_edge = edge[b0:b1]
                if window_edge:
                    edge_score = (sum(window_edge) / len(window_edge)) / edge_ref
            score = (
                min(mean_motion / motion_ref, 2.0) * 1.0
                + min(spikes, 4) * 0.18
                + min(audio_score, 2.0) * 0.35
                + min(edge_score, 1.5) * 0.30
                - black_fraction * 2.0
                - still_pairs * 0.12
            )
            candidates.append(Candidate(start=round(start, 3), score=score,
                                        still_pairs=still_pairs,
                                        qualified=qualified))
        start += step
    return candidates


def select_clips(candidates: list[Candidate], needed: int,
                 duration: float) -> tuple[list[ClipPick], int]:
    """Pick `needed` clips. Returns (picks in source order, repeat_count).

    Score-tiered phases (finetuned 2026-12-13 on ep13: action clips
    23/60 -> 36/60): the best-scoring qualified windows are taken
    first even at tight spacing, so picks cluster in battle/action
    segments instead of spreading evenly into dialogue. Then lower
    tiers, non-qualified windows, offset variants (>=2.5s shift from
    an already-picked window), then exact repeats. repeat_count is
    the number of offset+repeat clips (reported only in the filename).
    """
    if needed <= 0:
        return [], 0
    if not candidates:
        raise MontageError(
            "No usable footage found outside the excluded ranges. "
            "Check the exclusion timecodes."
        )
    by_score = sorted(candidates, key=lambda c: -c.score)
    # Spread tie-breaking: equal-score windows are ordered across the
    # source (bit-reversed index) so tiers cover the episode instead
    # of clustering at the start when scores are flat.
    def _spread_order(group):
        n = len(group)
        if n < 3:
            return group
        bits = max(1, (n - 1).bit_length())
        def key(i):
            return int(format(i, f"0{bits}b")[::-1], 2)
        return [group[i] for i in sorted(range(n), key=key)]
    reordered = []
    i = 0
    while i < len(by_score):
        j = i
        while j < len(by_score) and by_score[j].score == by_score[i].score:
            j += 1
        reordered.extend(_spread_order(by_score[i:j]))
        i = j
    by_score = reordered
    qualified = [c for c in by_score if c.qualified]
    unqualified = [c for c in by_score if not c.qualified]

    picks: list[ClipPick] = []
    picked_starts: list[float] = []

    def try_add(cand, min_gap, kind):
        if len(picks) >= needed:
            return False
        for s in picked_starts:
            if abs(cand.start - s) < min_gap:
                return False
        picks.append(ClipPick(start=cand.start, kind=kind, score=cand.score))
        picked_starts.append(cand.start)
        return True

    # Phase 1: score tiers of qualified windows, tight spacing allowed
    # within a tier before dropping to the next tier.
    if qualified:
        # Rank-based tiers (top 25% / 50% / 75% / all qualified).
        tiers = [qualified[:max(1, int(len(qualified) * frac))]
                 for frac in (0.25, 0.50, 0.75, 1.0)]
        # Wide-spacing pass over the top tier first (coverage), then
        # tight-spacing tiers (cluster in action segments).
        for cand in tiers[0]:
            if len(picks) >= max(1, needed // 3):
                break
            if cand.start not in picked_starts:
                try_add(cand, 20.0, "distinct")
        for tier in tiers:
            for min_gap in (12.5, 7.5, 5.0):
                for cand in tier:
                    if len(picks) >= needed:
                        break
                    if cand.start not in picked_starts:
                        try_add(cand, min_gap, "distinct")
    # Phase 4: best non-qualified windows (still-ish) before repeating.
    for min_gap in (7.5, 5.0):
        for cand in unqualified:
            if len(picks) >= needed:
                break
            if cand.start not in picked_starts:
                try_add(cand, min_gap, "distinct")

    distinct_count = len(picks)
    repeats = 0

    # Phase 5: offset variants of the best picked windows, shifted >=2.5s,
    # staying inside the source and clear of other picks by >=2.5s.
    if len(picks) < needed:
        base = sorted(picks, key=lambda p: -p.score) or [
            ClipPick(start=by_score[0].start, score=by_score[0].score)
        ]
        for shift in (2.5, -2.5, 5.0, -5.0, 7.5, -7.5):
            for pick in base:
                if len(picks) >= needed:
                    break
                new_start = round(pick.start + shift, 3)
                if new_start < 0 or new_start + CLIP_SECONDS > duration:
                    continue
                if any(abs(new_start - s) < 2.5 for s in picked_starts):
                    continue
                picks.append(ClipPick(start=new_start, kind="offset",
                                      score=pick.score))
                picked_starts.append(new_start)
                repeats += 1

    # Phase 6: exact repeats of the best windows, cycling so the same
    # window is reused as evenly as possible (spacing handled in scramble).
    if len(picks) < needed:
        base_starts = [p.start for p in sorted(picks, key=lambda p: -p.score)]
        if not base_starts:
            base_starts = [by_score[0].start]
        idx = 0
        while len(picks) < needed:
            start = base_starts[idx % len(base_starts)]
            picks.append(ClipPick(start=start, kind="repeat", score=0.0))
            repeats += 1
            idx += 1

    picks = picks[:needed]
    repeats = sum(1 for p in picks if p.kind in ("offset", "repeat"))
    _ = distinct_count
    return picks, repeats


def scramble_picks(picks: list[ClipPick], seed: int | None = None) -> list[ClipPick]:
    """Shuffle into non-sequential order.

    Avoids placing clips from nearby source positions next to each other
    (and exact repeats far apart) as far as possible.
    """
    rng = random.Random(seed)
    remaining = list(picks)
    rng.shuffle(remaining)
    ordered: list[ClipPick] = []
    while remaining:
        if not ordered:
            ordered.append(remaining.pop())
            continue
        last = ordered[-1]
        # Prefer a clip far from the previous clip's source position, and
        # not an exact repeat of any of the last few clips.
        recent_starts = [p.start for p in ordered[-6:]]
        best_i, best_key = 0, None
        for i, cand in enumerate(remaining):
            gap = abs(cand.start - last.start)
            repeat_penalty = 1000.0 if cand.start in recent_starts else 0.0
            key = min(gap, 120.0) - repeat_penalty + rng.random() * 5.0
            if best_key is None or key > best_key:
                best_key, best_i = key, i
        ordered.append(remaining.pop(best_i))
    return ordered


def replace_rejected(picks: list[ClipPick], rejected_indexes,
                     candidates: list[Candidate], duration: float):
    """Replace rejected picks (review screen) with fresh windows.

    Returns (new_picks, repeat_count). Replacements prefer qualified
    windows not already used; falls back to offset/repeat logic.
    """
    rejected = set(rejected_indexes)
    kept = [p for i, p in enumerate(picks) if i not in rejected]
    need = len(picks) - len(kept)
    if need <= 0:
        return picks, sum(1 for p in picks if p.kind in ("offset", "repeat"))
    used = {p.start for p in kept}
    # Candidates that were rejected must not come straight back.
    rejected_starts = {picks[i].start for i in rejected}
    pool = [c for c in candidates
            if c.start not in used and c.start not in rejected_starts]
    extra, _ = select_clips(pool, need, duration) if pool else ([], 0)
    # select_clips may return offset/repeat kinds relative to its own pool;
    # mark anything colliding with kept starts as a repeat.
    fixed = []
    for pick in extra:
        kind = pick.kind
        if pick.start in used and kind == "distinct":
            kind = "repeat"
        fixed.append(ClipPick(start=pick.start, kind=kind, score=pick.score))
    while len(fixed) < need:  # pool empty: repeat best kept clip
        base = max(kept, key=lambda p: p.score) if kept else picks[0]
        fixed.append(ClipPick(start=base.start, kind="repeat", score=base.score))
    new_picks = kept + fixed[:need]
    repeats = sum(1 for p in new_picks if p.kind in ("offset", "repeat"))
    return new_picks, repeats


# --------------------------------------------------------------------------
# Output naming (never overwrite; repeats only in the filename)
# --------------------------------------------------------------------------

def output_filename(source_name: str, minutes: int, repeats: int) -> str:
    stem = Path(source_name).stem
    stem = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", stem).strip().rstrip(".")
    if not stem:
        stem = "video"
    name = f"{stem}_montage_{format_minutes(minutes)}min"
    if repeats > 0:
        name += f"_repeats-{repeats}"
    return name + ".mp4"


def unique_output_path(output_dir, source_name: str, minutes: int,
                       repeats: int) -> Path:
    output_dir = Path(output_dir)
    filename = output_filename(source_name, minutes, repeats)
    candidate = output_dir / filename
    if not candidate.exists():
        return candidate
    stem = candidate.stem
    suffix = candidate.suffix
    n = 2
    while True:
        candidate = output_dir / f"{stem}-{n:02d}{suffix}"
        if not candidate.exists():
            return candidate
        n += 1


# --------------------------------------------------------------------------
# Rendering
# --------------------------------------------------------------------------

@dataclass
class RenderSettings:
    crf: int = 17
    preset: str = "veryfast"
    chunk_clips: int = 10


def _clip_filter(index: int, fps: float) -> str:
    return (
        f"[{index}:v]trim=start=0:end={CLIP_SECONDS:.3f},setpts=PTS-STARTPTS,"
        f"scale={OUTPUT_WIDTH}:{OUTPUT_HEIGHT}:force_original_aspect_ratio=decrease:flags=lanczos,"
        f"pad={OUTPUT_WIDTH}:{OUTPUT_HEIGHT}:(ow-iw)/2:(oh-ih)/2,"
        f"setsar=1,fps={fps:.6f},format=yuv420p[v{index}]"
    )


def render_montage(source: Path, ordered_picks: list[ClipPick], output_path: Path,
                   info: VideoInfo, ffmpeg: str, ffprobe: str,
                   settings: RenderSettings | None = None,
                   progress_cb=None, cancel_event=None) -> Path:
    """Render scrambled picks to output_path (chunked, then concat-copy).

    Writes to a temp file first and only moves into place after ffprobe
    verification, so a cancelled/failed render never leaves a partial
    file at the final name and never overwrites anything.
    """
    settings = settings or RenderSettings()
    output_path = Path(output_path)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    expected_duration = len(ordered_picks) * CLIP_SECONDS
    fps = info.fps if info.fps > 0 else 30.0

    tmp_dir = Path(tempfile.mkdtemp(prefix="episode-to-montage-"))
    try:
        chunks: list[Path] = []
        groups = [ordered_picks[i:i + settings.chunk_clips]
                  for i in range(0, len(ordered_picks), settings.chunk_clips)]
        for group_index, group in enumerate(groups):
            chunk_path = tmp_dir / f"chunk-{group_index:04d}.mp4"
            cmd = [ffmpeg, "-v", "error", "-nostdin"]
            for pick in group:
                cmd += ["-ss", f"{pick.start:.3f}", "-t", f"{CLIP_SECONDS:.3f}",
                        "-i", str(source)]
            filters = ";".join(_clip_filter(i, fps) for i in range(len(group)))
            concat_inputs = "".join(f"[v{i}]" for i in range(len(group)))
            filters += f";{concat_inputs}concat=n={len(group)}:v=1:a=0[outv]"
            cmd += [
                "-filter_complex", filters, "-map", "[outv]", "-an",
                "-c:v", "libx264", "-crf", str(settings.crf),
                "-preset", settings.preset, "-pix_fmt", "yuv420p",
                "-r", f"{fps:.6f}", "-progress", "pipe:1", "-nostats",
                "-y", str(chunk_path),
            ]
            base = group_index / len(groups)
            span = 1.0 / len(groups)

            def _chunk_progress(frac, base=base, span=span):
                if progress_cb:
                    progress_cb(base + span * frac)

            _run_ffmpeg_progress(cmd, group, _chunk_progress, cancel_event)
            if not chunk_path.is_file() or chunk_path.stat().st_size == 0:
                raise MontageError("Rendering failed (empty chunk produced).")
            chunks.append(chunk_path)

        final_tmp = tmp_dir / "final.mp4"
        if len(chunks) == 1:
            shutil.copyfile(chunks[0], final_tmp)
        else:
            list_file = tmp_dir / "chunks.txt"
            list_file.write_text(
                "".join(f"file '{c.as_posix()}'\n" for c in chunks),
                encoding="utf-8",
            )
            cmd = [ffmpeg, "-v", "error", "-nostdin", "-f", "concat",
                   "-safe", "0", "-i", str(list_file), "-c", "copy",
                   "-movflags", "+faststart", "-y", str(final_tmp)]
            _run_ffmpeg_progress(cmd, [], None, cancel_event)

        _verify_output(final_tmp, expected_duration, fps, ffprobe)

        if output_path.exists():  # never overwrite, even if it appeared mid-render
            output_path = unique_output_path(
                output_path.parent, output_path.name, 0, 0) \
                if False else _next_free_variant(output_path)
        shutil.move(str(final_tmp), str(output_path))
        if progress_cb:
            progress_cb(1.0)
        return output_path
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)


def _next_free_variant(path: Path) -> Path:
    n = 2
    while True:
        candidate = path.with_name(f"{path.stem}-{n:02d}{path.suffix}")
        if not candidate.exists():
            return candidate
        n += 1


def _run_ffmpeg_progress(cmd, group, progress_cb, cancel_event):
    # stderr goes to a temp file, not a pipe: an undrained stderr pipe
    # can fill up and deadlock ffmpeg while we read progress on stdout.
    stderr_file = tempfile.TemporaryFile(mode="w+", encoding="utf-8",
                                         errors="replace")
    proc = popen_hidden(cmd, stdout=subprocess.PIPE,
                            stderr=stderr_file, text=True)
    expected = max(len(group) * CLIP_SECONDS, 1.0)
    stderr_tail = []
    try:
        assert proc.stdout is not None
        for line in proc.stdout:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
                raise CancelledError()
            line = line.strip()
            if progress_cb and line.startswith("out_time_ms="):
                try:
                    done = int(line.split("=", 1)[1]) / 1_000_000.0
                    progress_cb(min(1.0, done / expected))
                except ValueError:
                    pass
        proc.wait()
        stderr_file.seek(0)
        stderr_tail = stderr_file.read().splitlines()[-5:]
    except CancelledError:
        proc.wait()
        raise
    if cancel_event is not None and cancel_event.is_set():
        raise CancelledError()
    stderr_file.close()
    if proc.returncode != 0:
        detail = " ".join(stderr_tail)[:300]
        raise MontageError(f"ffmpeg failed while rendering. {detail}".strip())


def _verify_output(path: Path, expected_duration: float, fps: float, ffprobe: str):
    info = probe_video(path, ffprobe)
    if info.width != OUTPUT_WIDTH or info.height != OUTPUT_HEIGHT:
        raise MontageError(
            f"Output verification failed: {info.width}x{info.height}, "
            f"expected {OUTPUT_WIDTH}x{OUTPUT_HEIGHT}."
        )
    if info.has_audio:
        raise MontageError("Output verification failed: audio stream present.")
    # Container duration can sit a few frames under the nominal
    # total (last-frame duration / chunk concat timestamps); 299.8s
    # for a 300s montage is a good file, not a failure (Cat V0.06).
    tolerance = max(0.35, 4.0 / fps)
    if abs(info.duration - expected_duration) > tolerance:
        raise MontageError(
            f"Output verification failed: duration {info.duration:.3f}s, "
            f"expected {expected_duration:.3f}s."
        )
    if abs(info.fps - fps) > 0.6:
        raise MontageError(
            f"Output verification failed: fps {info.fps:.3f}, expected {fps:.3f}."
        )


def extract_thumbnail(source: Path, at_seconds: float, dest: Path,
                      ffmpeg: str, width: int = 320) -> Path | None:
    dest = Path(dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    cmd = [ffmpeg, "-v", "error", "-nostdin", "-ss", f"{at_seconds:.3f}",
           "-i", str(source), "-frames:v", "1",
           "-vf", f"scale={width}:-2", "-y", str(dest)]
    try:
        proc = _run_capture(cmd, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return dest if proc.returncode == 0 and dest.is_file() else None


# --------------------------------------------------------------------------
# Completion sound handling
# --------------------------------------------------------------------------

def prepare_custom_sound(source_path, app_dir: Path, ffmpeg: str) -> Path:
    """Copy/convert a user sound (wav/mp3/mp4) to custom_sound.wav in app dir.

    For mp4 the audio track is extracted. Returns the stored wav path.
    """
    source_path = Path(source_path)
    ext = source_path.suffix.lower()
    if ext not in SOUND_EXTENSIONS:
        raise MontageError("Completion sound must be a .wav, .mp3 or .mp4 file.")
    if not source_path.is_file():
        raise MontageError(f"Sound file not found: {source_path.name}")
    dest = Path(app_dir) / "custom_sound.wav"
    tmp = Path(app_dir) / "custom_sound.tmp.wav"
    cmd = [ffmpeg, "-v", "error", "-nostdin", "-i", str(source_path),
           "-vn", "-t", "15", "-ac", "2", "-ar", "44100", "-c:a", "pcm_s16le",
           "-y", str(tmp)]
    try:
        proc = _run_capture(cmd, timeout=180)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise MontageError(f"Could not read the sound file: {exc}") from exc
    if proc.returncode != 0 or not tmp.is_file() or tmp.stat().st_size == 0:
        tmp.unlink(missing_ok=True)
        if ext == ".mp4":
            raise MontageError(
                "That mp4 has no audio track to extract, or it could not be read."
            )
        raise MontageError("That sound file could not be read.")
    tmp.replace(dest)
    return dest


# --------------------------------------------------------------------------
# Settings (stored in the app folder)
# --------------------------------------------------------------------------

def load_settings(app_dir: Path) -> dict:
    path = Path(app_dir) / "settings.json"
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, json.JSONDecodeError):
        return {}


# --------------------------------------------------------------------------
# Saved exclusion-timestamp presets (presets.json in the portable folder)
# --------------------------------------------------------------------------

def presets_path(app_dir: Path) -> Path:
    return Path(app_dir) / "presets.json"


def load_presets(app_dir: Path) -> dict:
    """{preset name: [(start_text, end_text), ...]} from presets.json."""
    try:
        data = json.loads(presets_path(app_dir).read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return {}
    if not isinstance(data, dict):
        return {}
    presets = {}
    for name, rows in data.items():
        if isinstance(rows, list):
            clean = [(str(r[0]), str(r[1])) for r in rows
                     if isinstance(r, (list, tuple)) and len(r) == 2]
            presets[str(name)] = clean or [("00:00:00", "00:00:00")]
    return presets


def _write_presets(app_dir: Path, presets: dict) -> None:
    presets_path(app_dir).write_text(
        json.dumps(presets, indent=2), encoding="utf-8")


def save_preset(app_dir: Path, name: str, rows) -> dict:
    """Save (or replace) a named timestamp preset. Validates rows."""
    name = str(name or "").strip()
    if not name:
        raise ValueError("Preset name cannot be empty.")
    clean = [(str(a), str(b)) for a, b in rows]
    normalise_user_ranges(clean)  # raises ValueError on bad timecodes
    presets = load_presets(app_dir)
    presets[name] = clean or [("00:00:00", "00:00:00")]
    _write_presets(app_dir, presets)
    return presets


def delete_preset(app_dir: Path, name: str) -> dict:
    presets = load_presets(app_dir)
    presets.pop(str(name), None)
    _write_presets(app_dir, presets)
    return presets


def get_preset_rows(app_dir: Path, name: str):
    rows = load_presets(app_dir).get(str(name))
    return list(rows) if rows is not None else None


def rename_preset(app_dir: Path, old_name: str, new_name: str) -> dict:
    """Rename a preset, keeping its position in the order."""
    old_name, new_name = str(old_name), str(new_name or "").strip()
    if not new_name:
        raise ValueError("Preset name cannot be empty.")
    presets = load_presets(app_dir)
    if old_name not in presets:
        raise ValueError(f"No preset named {old_name!r}.")
    if new_name != old_name and new_name in presets:
        raise ValueError(f"A preset named {new_name!r} already exists.")
    renamed = {(new_name if name == old_name else name): rows
               for name, rows in presets.items()}
    _write_presets(app_dir, renamed)
    return renamed


def move_preset(app_dir: Path, name: str, delta: int) -> dict:
    """Move a preset up (delta=-1) or down (delta=+1) in the order."""
    presets = load_presets(app_dir)
    names = list(presets)
    if str(name) not in names:
        raise ValueError(f"No preset named {name!r}.")
    index = names.index(str(name))
    target = max(0, min(len(names) - 1, index + int(delta)))
    names.insert(target, names.pop(index))
    reordered = {item: presets[item] for item in names}
    _write_presets(app_dir, reordered)
    return reordered


def edit_preset(app_dir: Path, name: str, rows) -> dict:
    """Replace a preset's rows (edit), keeping its name and position."""
    if str(name) not in load_presets(app_dir):
        raise ValueError(f"No preset named {name!r}.")
    return save_preset(app_dir, name, rows)


def save_settings(app_dir: Path, settings: dict) -> None:
    path = Path(app_dir) / "settings.json"
    try:
        path.write_text(json.dumps(settings, indent=2), encoding="utf-8")
    except OSError:
        pass  # portable folder may be read-only; settings are best-effort


# --------------------------------------------------------------------------
# Queue processing (used by the GUI worker thread and by tests)
# --------------------------------------------------------------------------

@dataclass
class FileResult:
    source: Path
    success: bool
    output: Path | None = None
    repeats: int = 0
    error: str = ""


@dataclass
class QueueResult:
    results: list = field(default_factory=list)
    cancelled: bool = False

    @property
    def successes(self):
        return [r for r in self.results if r.success]

    @property
    def failures(self):
        return [r for r in self.results if not r.success]

    @property
    def failed_sources(self):
        """Sources whose export failed (for "Redo failed exports")."""
        return [r.source for r in self.results if not r.success]


def process_one(source, output_dir, minutes: int, user_ranges,
                ffmpeg: str, ffprobe: str,
                clips_override: int | None = None,
                review_cb=None, progress_cb=None, cancel_event=None,
                seed: int | None = None,
                render_settings: RenderSettings | None = None,
                extra_checks: bool = False,
                include_post_credits: bool = False,
                include_full_video: bool = False,
                library_dir=None,
                range_selection=None) -> FileResult:
    """Build one montage. review_cb(source, info, picks, candidates)
    may return replacement picks (review screen) or None to keep picks.
    progress_cb(fraction, message) reports 0..1 for this file.

    extra_checks: with custom timestamps, also scan the library
    folder for OP/ED excludes. With NO custom timestamps the library
    scan always runs regardless of extra_checks.
    include_post_credits: keep scenes after a last-20% ED exclude.
    include_full_video: skip ALL OP/ED checks (auto-detection, library
    scanning, post-credits cutoff); explicit user ranges still apply.
    range_selection: (start, end) seconds — Range selection mode; clips
    only from between start and end, ignoring ALL excludes/checks.
    """
    source = Path(source)
    needed = clips_override if clips_override else clips_for_minutes(minutes)
    try:
        if cancel_event is not None and cancel_event.is_set():
            raise CancelledError()
        if progress_cb:
            progress_cb(0.0, f"Analysing {source.name}…")
        info = probe_video(source, ffprobe)
        if info.duration < CLIP_SECONDS:
            raise MontageError(
                f"{source.name} is shorter than 5 seconds and cannot be montaged."
            )

        def _analyse_progress(frac):
            if progress_cb:
                progress_cb(0.02 + 0.23 * frac, f"Analysing {source.name}…")

        analysis = analyse_source(info, ffmpeg, cancel_event, _analyse_progress)
        if range_selection is not None:
            exclusions = range_selection_exclusions(
                range_selection, duration=info.duration)
        elif include_full_video:
            # Skip all OP/ED checks; only explicit user ranges apply.
            exclusions = merge_ranges(list(user_ranges))
        elif auto_detect_enabled(user_ranges):
            exclusions = auto_detect_exclusions(analysis)
        else:
            exclusions = merge_ranges(list(user_ranges))
        if (library_dir and library_scan_enabled(
                user_ranges, extra_checks, include_full_video,
                range_selection)):
            import exclude_core as excl

            def _scan_progress(frac, message):
                if progress_cb:
                    progress_cb(0.20 + 0.05 * frac, message)

            library_ranges, _matches = excl.scan_library(
                source, info.duration, library_dir, ffmpeg, ffprobe,
                include_post_credits=include_post_credits,
                cancel_event=cancel_event, progress_cb=_scan_progress)
            exclusions = merge_ranges(list(exclusions) + library_ranges)
        candidates = build_candidates(analysis, exclusions)
        picks, repeats = select_clips(candidates, needed, info.duration)

        if review_cb is not None:
            reviewed = review_cb(source, info, picks, candidates)
            if reviewed is not None:
                picks, repeats = reviewed
            if cancel_event is not None and cancel_event.is_set():
                raise CancelledError()

        ordered = scramble_picks(picks, seed=seed)
        output_path = unique_output_path(output_dir, source.name, minutes, repeats)

        def _render_progress(frac):
            if progress_cb:
                progress_cb(0.25 + 0.75 * frac, f"Rendering {source.name}…")

        final_path = render_montage(
            source, ordered, output_path, info, ffmpeg, ffprobe,
            settings=render_settings, progress_cb=_render_progress,
            cancel_event=cancel_event,
        )
        return FileResult(source=source, success=True, output=final_path,
                          repeats=repeats)
    except CancelledError:
        raise
    except MontageError as exc:
        return FileResult(source=source, success=False, error=str(exc))
    except Exception as exc:  # never let one file kill the queue
        return FileResult(source=source, success=False,
                          error=f"Unexpected error: {exc}")


def process_queue(sources, output_dir, minutes: int, user_ranges,
                  ffmpeg: str, ffprobe: str,
                  clips_override: int | None = None,
                  review_cb=None, progress_cb=None, cancel_event=None,
                  seed: int | None = None,
                  render_settings: RenderSettings | None = None,
                  extra_checks: bool = False,
                  include_post_credits: bool = False,
                  include_full_video: bool = False,
                  library_dir=None,
                  per_file_user_ranges=None,
                  range_selection=None,
                  per_file_minutes=None,
                  per_file_options=None) -> QueueResult:
    """Process each queued video as its own montage, sequentially.

    progress_cb(fraction, message) is overall queue progress.
    A failed file is skipped and reported in the result; the queue continues.
    """
    sources = [Path(s) for s in sources]
    if range_selection is not None and not range_mode_allowed(len(sources)):
        raise MontageError(
            "Range selection mode allows only 1 video at a time.")
    result = QueueResult()
    total = max(len(sources), 1)
    for index, source in enumerate(sources):
        if cancel_event is not None and cancel_event.is_set():
            result.cancelled = True
            break

        def _file_progress(frac, message, index=index):
            if progress_cb:
                progress_cb((index + frac) / total, message)

        try:
            file_result = process_one(
                source, output_dir,
                effective_minutes(source, minutes, per_file_minutes),
                effective_user_ranges(source, user_ranges,
                                      per_file_user_ranges),
                ffmpeg, ffprobe,
                clips_override=clips_override, review_cb=review_cb,
                progress_cb=_file_progress, cancel_event=cancel_event,
                seed=seed, render_settings=render_settings,
                extra_checks=effective_option(
                    source, "extra_checks", extra_checks, per_file_options),
                include_post_credits=effective_option(
                    source, "include_post_credits",
                    include_post_credits, per_file_options),
                include_full_video=effective_option(
                    source, "include_full_video", include_full_video,
                    per_file_options),
                library_dir=library_dir,
                range_selection=range_selection,
            )
        except CancelledError:
            result.cancelled = True
            break
        result.results.append(file_result)
        if progress_cb:
            progress_cb((index + 1) / total,
                        f"Finished {source.name} ({index + 1}/{total})")
    return result
