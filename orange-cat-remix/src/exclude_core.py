"""Exclude Maker / library logic for Orange Cat Remix.

No GUI dependencies. Two jobs:

1. Library clip naming: infer the series from an episode filename
   (ignoring fansub/release groups, episode numbers, quality tags and
   hashes), auto-name OP (first half) / ED (second half), number
   OP 01, OP 02, ... and never overwrite. Series aliases live in the
   library filename separated by " + " (Windows-safe substitute for "/").

2. Library scanning ("Extra checks included"): find where a library
   OP/ED clip occurs inside an episode. Matching is fuzzy: an audio
   fingerprint correlation finds candidate offsets, then a lenient
   semi-visual match double-checks them, so an OP song played as an
   insert song over a different scene is NOT excluded, while slight
   OP/ED visual changes between episodes still pass.
"""

from __future__ import annotations

import array
import hashlib
import math
import os
import re
import subprocess
import tempfile
from dataclasses import dataclass, field
from pathlib import Path

import montage_core as core

AUDIO_FRAME_SECONDS = 0.5
AUDIO_BANDS = 12
VISUAL_FRAME_SECONDS = 1.0
VISUAL_W, VISUAL_H = 32, 18
# Thresholds finetuned 2026-12-13 on Cat's samples: the real My-Th OP
# inside ep13 scored audio 0.892 / visual 0.828, while the best false
# candidates across 5 unrelated episodes peaked at audio 0.733 and
# visual 0.133 (insert-song style matches). 0.75/0.30 keeps a wide
# safety margin both ways and stays lenient for slight visual changes
# between episodes (Cat: semi-visual match must not be too strict).
AUDIO_MATCH_THRESHOLD = 0.75
VISUAL_MATCH_THRESHOLD = 0.30
VISUAL_ONLY_THRESHOLD = 0.72


# --------------------------------------------------------------------------
# Series inference from filenames
# --------------------------------------------------------------------------

_TAG_TOKENS = {
    "1080p", "720p", "480p", "2160p", "4k", "web", "dl", "webdl", "amzn",
    "nf", "hulu", "cr", "x264", "x265", "h264", "h265", "hevc", "avc",
    "aac", "flac", "opus", "10bit", "8bit", "bd", "bluray", "dvd",
    "hdtv", "remux", "multi", "subs", "sub", "raw", "v2", "v3",
}
_EPISODE_PATTERNS = [
    re.compile(r"\bS\d{1,2}E\d{1,3}\b", re.I),
    re.compile(r"\bEP?\s?\d{1,4}\b", re.I),
    re.compile(r"#\s?\d{1,4}\b"),
    re.compile(r"第\s?\d{1,4}\s?[話话集]"),
    re.compile(r"[-–—]\s?\d{1,4}\s*$"),
    re.compile(r"\s\d{1,4}\s*$"),
]


def infer_series(filename: str) -> str | None:
    """Infer the series display name from an episode filename.

    Fansub/release groups, episode numbers, quality/source tags and
    hash brackets are ignored. Returns None when nothing usable remains.
    """
    name = Path(str(filename)).stem
    # Strip leading [group] / (group) prefixes repeatedly (fansub groups).
    while True:
        stripped = re.sub(r"^\s*[\[(][^\])]*[\])]\s*", "", name)
        if stripped == name:
            break
        name = stripped
    # Remove bracketed tags anywhere: [1080p] [WEB-DL] [AMZN] [46CFB727]
    name = re.sub(r"[\[(][^\])]*[\])]", " ", name)
    # Dots/underscores as separators (release naming), keep hyphens.
    name = name.replace("_", " ").replace(".", " ")
    for pattern in _EPISODE_PATTERNS:
        name = pattern.sub(" ", name)
    tokens = []
    for token in name.split():
        if token in ("-", "–", "—"):
            if tokens:
                tokens.append("-")
            continue
        low = token.lower().strip("-–—")
        if not low or low in _TAG_TOKENS:
            continue
        if re.fullmatch(r"[0-9a-f]{8}", low):      # hash remnant
            continue
        if re.fullmatch(r"\d{3,4}p", low):
            continue
        tokens.append(token)
    series = " ".join(tokens).strip(" -–—")
    series = re.sub(r"\s+", " ", series)
    # A trailing bare number is an episode number, not part of the title,
    # unless it is the whole remaining name.
    series = re.sub(r"\s[-–—]?\s?\d{1,4}$", "", series).strip(" -–—") \
        if len(series.split()) > 1 else series
    if not series or not re.search(r"[A-Za-z]", series):
        return None
    return series


def normalise_series(series: str) -> str:
    """Case/punctuation-insensitive key: Agito = AGITO, My-Th = MY-TH."""
    return re.sub(r"[^a-z0-9]+", "", str(series).lower())


def _series_similarity(a: str, b: str) -> float:
    na, nb = normalise_series(a), normalise_series(b)
    if not na or not nb:
        return 0.0
    if na == nb:
        return 1.0
    if na in nb or nb in na:
        return 0.85
    ta = set(re.findall(r"[a-z0-9]+", a.lower()))
    tb = set(re.findall(r"[a-z0-9]+", b.lower()))
    if not ta or not tb:
        return 0.0
    return len(ta & tb) / max(len(ta), len(tb))


# --------------------------------------------------------------------------
# Library clip naming
# --------------------------------------------------------------------------

_LIBRARY_RE = re.compile(
    r"^(?P<names>.+?)\s+(?P<kind>OP|ED)\s+(?P<num>\d{1,3})$", re.I)


@dataclass
class LibraryClip:
    path: Path
    aliases: list           # series display names (aliases split by " + ")
    kind: str               # "OP" or "ED"
    number: int

    @property
    def series(self) -> str:
        return self.aliases[0] if self.aliases else ""


def parse_library_filename(filename: str) -> LibraryClip | None:
    stem = Path(str(filename)).stem
    m = _LIBRARY_RE.match(stem.strip())
    if not m:
        return None
    aliases = [a.strip() for a in m.group("names").split(" + ") if a.strip()]
    if not aliases:
        return None
    return LibraryClip(path=Path(filename), aliases=aliases,
                       kind=m.group("kind").upper(),
                       number=int(m.group("num")))


def list_library(library_dir) -> list[LibraryClip]:
    library_dir = Path(library_dir)
    if not library_dir.is_dir():
        return []
    clips = []
    for path in sorted(library_dir.iterdir()):
        if path.is_file() and path.suffix.lower() in core.VIDEO_EXTENSIONS:
            clip = parse_library_filename(path.name)
            if clip is not None:
                clip.path = path
                clips.append(clip)
            else:
                # Unnamed library files still scan (whole-library mode);
                # treat the stem as its series name.
                clips.append(LibraryClip(
                    path=path, aliases=[path.stem], kind="", number=0))
    return clips


def op_or_ed(start: float, end: float, duration: float) -> str:
    """OP if the highlighted area is in the first half, else ED."""
    midpoint = (start + end) / 2.0
    return "OP" if duration <= 0 or midpoint < duration / 2.0 else "ED"


def _safe_filename_part(text: str) -> str:
    cleaned = re.sub(r'[\\/:*?"<>|]', " ", str(text))
    return re.sub(r"\s+", " ", cleaned).strip()


def library_clip_filename(series: str, kind: str, number: int,
                          aliases=()) -> str:
    names = [_safe_filename_part(series)]
    for alias in aliases:
        alias = _safe_filename_part(alias)
        if alias and normalise_series(alias) not in {
                normalise_series(n) for n in names}:
            names.append(alias)
    return f"{' + '.join(names)} {kind.upper()} {number:02d}.mp4"


def next_library_path(library_dir, series: str, kind: str,
                      aliases=()) -> Path:
    """Next free library path: OP 01, then OP 02, ... never overwrite.

    Existing clips for the same series (normalised match, any alias)
    and kind set the numbering; their alias names are carried into the
    new filename so inference can match any of the names.
    """
    library_dir = Path(library_dir)
    kind = kind.upper()
    existing = [c for c in list_library(library_dir) if c.kind == kind]
    same = [c for c in existing
            if any(normalise_series(a) == normalise_series(series)
                   for a in c.aliases)]
    number = max((c.number for c in same), default=0) + 1
    merged_aliases = list(aliases)
    for clip in same:
        for alias in clip.aliases:
            if normalise_series(alias) != normalise_series(series):
                merged_aliases.append(alias)
    while True:
        candidate = library_dir / library_clip_filename(
            series, kind, number, merged_aliases)
        if not candidate.exists():
            return candidate
        number += 1


def select_library_clips(library_dir, episode_filename: str):
    """Pick library clips relevant to an episode.

    Series inferred from the episode filename (fansub groups ignored)
    and matched against library aliases. If the series cannot be
    inferred, or nothing matches it, scan the whole library.
    Returns (clips, inferred_series_or_None).
    """
    clips = list_library(library_dir)
    series = infer_series(episode_filename)
    if series is None or not clips:
        return clips, series
    exact = [c for c in clips
             if any(normalise_series(a) == normalise_series(series)
                    for a in c.aliases)]
    if exact:
        return exact, series
    fuzzy = [c for c in clips
             if any(_series_similarity(a, series) >= 0.6
                    for a in c.aliases)]
    if fuzzy:
        return fuzzy, series
    return clips, series  # cannot match a series: scan whole library


# --------------------------------------------------------------------------
# Duplicate-export guard (same unmoved range exported twice)
# --------------------------------------------------------------------------

class DuplicateExportTracker:
    """Remember the last exported range per source file.

    Exporting again without moving the markers is a duplicate: the GUI
    shows an "already done" popup with a meow instead of re-exporting.
    Moving either marker (or loading another file) clears the guard.
    """

    def __init__(self):
        self._last: tuple | None = None  # (source, start, end)

    def is_duplicate(self, source, start: float, end: float) -> bool:
        if self._last is None:
            return False
        last_source, last_start, last_end = self._last
        return (str(source) == last_source
                and abs(start - last_start) < 0.05
                and abs(end - last_end) < 0.05)

    def record(self, source, start: float, end: float):
        self._last = (str(source), float(start), float(end))

    def clear(self):
        self._last = None


def range_to_timecode_texts(start: float, end: float) -> tuple[str, str]:
    """HH:MM:SS texts covering a range (start floored, end ceiled)."""
    return (core.format_timecode(math.floor(max(0.0, start))),
            core.format_timecode(math.ceil(max(0.0, end))))


# --------------------------------------------------------------------------
# Exporting a library clip (small but recognisable, with audio)
# --------------------------------------------------------------------------

def export_library_clip(source, start: float, end: float, library_dir,
                        ffmpeg: str, ffprobe: str,
                        series: str | None = None,
                        aliases=()) -> Path:
    """Export the highlighted area into the library folder.

    480p-class H.264 + AAC audio, auto-named OP/ED by position with
    series inferred from the source filename, numbered, no overwrite.
    """
    source = Path(source)
    if end <= start:
        raise core.MontageError("The highlighted area is empty.")
    info = core.probe_video(source, ffprobe)
    start = max(0.0, start)
    end = min(end, info.duration)
    kind = op_or_ed(start, end, info.duration)
    series = series or infer_series(source.name) or source.stem
    library_dir = Path(library_dir)
    library_dir.mkdir(parents=True, exist_ok=True)
    dest = next_library_path(library_dir, series, kind, aliases)
    cmd = [
        ffmpeg, "-y", "-v", "error",
        "-ss", f"{start:.3f}", "-to", f"{end:.3f}", "-i", str(source),
        "-map", "0:v:0",
    ]
    if info.has_audio:
        cmd += ["-map", "0:a:0"]
    cmd += [
        "-vf", "scale='min(854,iw)':-2:flags=lanczos,fps=fps=30",
        "-c:v", "libx264", "-crf", "28", "-preset", "veryfast",
        "-pix_fmt", "yuv420p",
    ]
    if info.has_audio:
        cmd += ["-c:a", "aac", "-b:a", "96k"]
    cmd += ["-movflags", "+faststart", str(dest)]
    proc = core.run_hidden(cmd, stdout=subprocess.PIPE,
                           stderr=subprocess.PIPE, check=False)
    if proc.returncode != 0 or not dest.is_file() or dest.stat().st_size == 0:
        dest.unlink(missing_ok=True)
        raise core.MontageError(
            "Could not export the highlighted area: "
            + proc.stderr.decode("utf-8", "replace")[-300:])
    return dest


# --------------------------------------------------------------------------
# Audio / visual features for fuzzy library matching
# --------------------------------------------------------------------------

def _decode_pipe(cmd, cancel_event=None) -> bytes:
    proc = core.popen_hidden(cmd, stdout=subprocess.PIPE,
                             stderr=subprocess.DEVNULL)
    chunks = []
    try:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                proc.kill()
                raise core.CancelledError()
            chunk = proc.stdout.read(1 << 16)
            if not chunk:
                break
            chunks.append(chunk)
    finally:
        if proc.stdout is not None:
            proc.stdout.close()
        proc.wait()
    return b"".join(chunks)


def _fft(values):
    """Iterative radix-2 FFT (len must be a power of two)."""
    import cmath
    n = len(values)
    j = 0
    for i in range(1, n):
        bit = n >> 1
        while j & bit:
            j ^= bit
            bit >>= 1
        j |= bit
        if i < j:
            values[i], values[j] = values[j], values[i]
    length = 2
    while length <= n:
        wlen = cmath.exp(-2j * math.pi / length)
        half = length // 2
        for i in range(0, n, length):
            w = 1 + 0j
            for k in range(half):
                u = values[i + k]
                v = values[i + k + half] * w
                values[i + k] = u + v
                values[i + k + half] = u - v
                w *= wlen
        length *= 2
    return values


def audio_features(path, ffmpeg: str, cancel_event=None) -> list:
    """Log band-energy fingerprint: one normalised vector per 0.5s.

    Returns [] when the file has no usable audio.
    """
    import array as _array
    raw = _decode_pipe([
        ffmpeg, "-v", "error", "-i", str(path),
        "-map", "0:a:0", "-ac", "1", "-ar", "8000",
        "-f", "s16le", "-",
    ], cancel_event)
    if len(raw) < 8000:
        return []
    samples = _array.array("h")
    samples.frombytes(raw[:len(raw) - (len(raw) % 2)])
    frame = int(8000 * AUDIO_FRAME_SECONDS)
    # Band edges (Hz), log-spaced 100..4000.
    edges = [100 * (40 ** (i / AUDIO_BANDS)) for i in range(AUDIO_BANDS + 1)]
    window = 256                      # 32ms at 8kHz, 31.25Hz per bin
    hann = [0.5 - 0.5 * math.cos(2 * math.pi * i / (window - 1))
            for i in range(window)]
    features = []
    for start in range(0, len(samples) - frame + 1, frame):
        spectrum = [0.0] * (window // 2)
        # Average power spectra of 4 sub-windows across the 0.5s frame.
        for sub in range(4):
            offset = start + sub * (frame // 4)
            values = [complex(samples[offset + i] * hann[i], 0.0)
                      for i in range(window)]
            _fft(values)
            for k in range(window // 2):
                v = values[k]
                spectrum[k] += v.real * v.real + v.imag * v.imag
        bands = []
        for b in range(AUDIO_BANDS):
            lo = int(edges[b] / 4000 * len(spectrum))
            hi = max(lo + 1, int(edges[b + 1] / 4000 * len(spectrum)))
            power = sum(spectrum[lo:hi]) / max(1, hi - lo)
            bands.append(math.log10(power + 1.0))
        mean = sum(bands) / len(bands)
        centred = [v - mean for v in bands]
        norm = math.sqrt(sum(v * v for v in centred)) or 1.0
        features.append(tuple(v / norm for v in centred))
    return features


def visual_features(path, ffmpeg: str, cancel_event=None) -> list:
    """Downsampled grayscale frame vectors, one per second."""
    raw = _decode_pipe([
        ffmpeg, "-v", "error", "-i", str(path),
        "-map", "0:v:0", "-vf",
        f"fps=1,scale={VISUAL_W}:{VISUAL_H}:flags=bilinear,format=gray",
        "-f", "rawvideo", "-",
    ], cancel_event)
    size = VISUAL_W * VISUAL_H
    features = []
    for start in range(0, len(raw) - size + 1, size):
        frame = raw[start:start + size]
        mean = sum(frame) / size
        centred = [v - mean for v in frame]
        norm = math.sqrt(sum(v * v for v in centred)) or 1.0
        features.append(tuple(v / norm for v in centred))
    return features


def _cosine(a, b) -> float:
    return sum(x * y for x, y in zip(a, b))


def audio_match_scores(episode: list, clip: list) -> list:
    """Cosine score of the clip fingerprint at every 0.5s offset."""
    if not episode or not clip or len(clip) > len(episode):
        return []
    flat_ep = [v for frame in episode for v in frame]
    flat_clip = [v for frame in clip for v in frame]
    dim = len(clip[0])
    clip_norm = math.sqrt(sum(v * v for v in flat_clip)) or 1.0
    # Prefix sums of squares for sliding episode-window norms.
    prefix = [0.0]
    for v in flat_ep:
        prefix.append(prefix[-1] + v * v)
    window = len(flat_clip)
    scores = []
    from operator import mul
    for offset in range(len(episode) - len(clip) + 1):
        start = offset * dim
        dot = sum(map(mul, flat_ep[start:start + window], flat_clip))
        ep_norm = math.sqrt(max(prefix[start + window] - prefix[start],
                                1e-9))
        scores.append(dot / (ep_norm * clip_norm))
    return scores


def visual_similarity(episode: list, clip: list, offset_seconds: float,
                      clip_duration: float) -> float:
    """Lenient semi-visual match at a candidate offset (0..1-ish).

    Compares sampled frames across the clip; slight visual changes
    between episodes still score high, a different scene scores low.
    """
    if not episode or not clip:
        return 0.0
    scores = []
    steps = max(4, int(clip_duration // 2))
    for i in range(steps + 1):
        frac = i / steps
        clip_idx = min(len(clip) - 1, int(frac * len(clip)))
        ep_idx = int(round((offset_seconds + frac * clip_duration)
                           / VISUAL_FRAME_SECONDS))
        if 0 <= ep_idx < len(episode):
            scores.append(_cosine(episode[ep_idx], clip[clip_idx]))
    if not scores:
        return 0.0
    # Median-ish: ignore the single worst frame (a changed cutaway).
    scores.sort()
    trimmed = scores[1:] if len(scores) > 4 else scores
    return sum(trimmed) / len(trimmed)


@dataclass
class LibraryMatch:
    clip: LibraryClip
    start: float
    end: float
    audio_score: float
    visual_score: float


def match_clip(episode_audio, episode_visual, clip_audio, clip_visual,
               episode_duration: float, clip_duration: float,
               clip: LibraryClip | None = None) -> LibraryMatch | None:
    """Find a library clip inside an episode, or None.

    Audio fingerprint proposes candidate offsets; each must also pass
    the lenient semi-visual check (insert-song protection). Without
    audio, falls back to a stricter visual-only search.
    """
    if clip_duration <= 0 or clip_duration > episode_duration:
        return None
    if episode_audio and clip_audio:
        scores = audio_match_scores(episode_audio, clip_audio)
        order = sorted(range(len(scores)), key=lambda i: -scores[i])
        tried: list[float] = []
        for offset_frames in order[:200]:
            if scores[offset_frames] < AUDIO_MATCH_THRESHOLD:
                break
            offset = offset_frames * AUDIO_FRAME_SECONDS
            if any(abs(offset - t) < clip_duration / 2 for t in tried):
                continue
            tried.append(offset)
            visual = visual_similarity(
                episode_visual, clip_visual, offset, clip_duration)
            if visual >= VISUAL_MATCH_THRESHOLD:
                return LibraryMatch(
                    clip=clip, start=offset,
                    end=min(episode_duration, offset + clip_duration),
                    audio_score=scores[offset_frames], visual_score=visual)
            if len(tried) >= 6:
                break
        return None
    # Visual-only fallback (no audio on either side).
    if episode_visual and clip_visual:
        best = None
        max_offset = int(episode_duration - clip_duration)
        for offset in range(0, max_offset + 1, 2):
            visual = visual_similarity(
                episode_visual, clip_visual, float(offset), clip_duration)
            if best is None or visual > best[1]:
                best = (float(offset), visual)
        if best and best[1] >= VISUAL_ONLY_THRESHOLD:
            return LibraryMatch(
                clip=clip, start=best[0],
                end=min(episode_duration, best[0] + clip_duration),
                audio_score=0.0, visual_score=best[1])
    return None


def apply_last_20_percent(ranges, duration: float,
                          include_post_credits: bool):
    """An exclude detected in the last 20% cuts off everything beyond
    it, unless post-credits are included (then only the exclude itself
    is removed and scenes after it stay)."""
    result = []
    cutoff = duration * 0.8
    for r in ranges:
        if r.start >= cutoff and not include_post_credits:
            result.append(core.ExclusionRange(r.start, duration))
        else:
            result.append(r)
    return core.merge_ranges(result)


def scan_library(episode_path, episode_duration: float, library_dir,
                 ffmpeg: str, ffprobe: str,
                 include_post_credits: bool = False,
                 cancel_event=None, progress_cb=None):
    """Scan an episode against relevant library clips.

    Returns (exclusion_ranges, matches). Never raises for a bad library
    clip; that clip is skipped.
    """
    clips, _series = select_library_clips(
        library_dir, Path(episode_path).name)
    if not clips:
        return [], []
    episode_audio = audio_features(episode_path, ffmpeg, cancel_event)
    episode_visual = visual_features(episode_path, ffmpeg, cancel_event)
    matches: list[LibraryMatch] = []
    for i, clip in enumerate(clips):
        if cancel_event is not None and cancel_event.is_set():
            raise core.CancelledError()
        if progress_cb:
            progress_cb(i / max(len(clips), 1),
                        f"Extra checks: scanning library "
                        f"({clip.path.name})…")
        try:
            info = core.probe_video(clip.path, ffprobe)
            clip_audio = audio_features(clip.path, ffmpeg, cancel_event)
            clip_visual = visual_features(clip.path, ffmpeg, cancel_event)
        except core.CancelledError:
            raise
        except Exception:
            continue
        match = match_clip(episode_audio, episode_visual,
                           clip_audio, clip_visual,
                           episode_duration, info.duration, clip=clip)
        if match is not None:
            matches.append(match)
    ranges = [core.ExclusionRange(m.start, m.end) for m in matches]
    ranges = apply_last_20_percent(ranges, episode_duration,
                                   include_post_credits)
    return ranges, matches


# --------------------------------------------------------------------------
# Smooth editor preview: proxy + cached timeline thumbnails / waveform
#
# The V0.02 preview decoded the full-resolution source directly, which
# was very laggy when scrubbing. Like a real video editor, a small
# proxy (854 wide/30fps, keyframe every second, audio included) is
# once per file (brief preparation on load, approved by Cat) and cached
# in the temp folder; scrubbing/seeking then decodes the proxy, and
# marker/playhead dragging never waits on decode. Timeline thumbnails
# and waveform peaks are extracted once and cached alongside.
# --------------------------------------------------------------------------

PREVIEW_CACHE_DIRNAME = "episode-to-montage-preview-cache"
PROXY_MAX_WIDTH = 854
THUMBNAIL_COUNT = 60


def preview_cache_dir() -> Path:
    path = Path(tempfile.gettempdir()) / PREVIEW_CACHE_DIRNAME
    path.mkdir(parents=True, exist_ok=True)
    return path


def _cache_key(source) -> str:
    source = Path(source)
    try:
        stat = source.stat()
        stamp = f"{stat.st_mtime_ns}:{stat.st_size}"
    except OSError:
        stamp = "missing"
    return hashlib.sha1(
        f"{source.resolve()}|{stamp}".encode("utf-8")).hexdigest()[:20]


def proxy_cache_path(source, cache_dir=None) -> Path:
    cache = Path(cache_dir) if cache_dir else preview_cache_dir()
    return cache / f"proxy854-{_cache_key(source)}.mp4"


def proxy_command(source, dest, ffmpeg: str, hwaccel: bool = True) -> list:
    """ffmpeg command for the smooth-preview proxy (audio included)."""
    cmd = [ffmpeg, "-v", "error", "-nostdin", "-nostats",
           "-progress", "pipe:1"]
    if hwaccel:
        # Hardware decode where the machine supports it; the caller
        # retries without this flag if it fails.
        cmd += ["-hwaccel", "auto"]
    cmd += [
        "-i", str(source),
        "-map", "0:v:0", "-map", "0:a:0?",
        "-vf", (f"scale='min({PROXY_MAX_WIDTH},iw)':-2:flags=bilinear,"
                "fps=fps=30"),
        "-c:v", "libx264", "-preset", "ultrafast", "-crf", "26",
        # Leave CPU for playback while the proxy prepares.
        "-threads", "2",
        "-pix_fmt", "yuv420p",
        # Keyframe every second: seeking/scrubbing lands fast.
        "-force_key_frames", "expr:gte(t,n_forced*1)",
        "-c:a", "aac", "-b:a", "96k", "-ac", "2",
        "-movflags", "+faststart",
        "-y", str(dest),
    ]
    return cmd


def ensure_preview_proxy(source, ffmpeg: str, cache_dir=None,
                         cancel_event=None, duration: float = 0.0,
                         progress_cb=None) -> Path | None:
    """Return a cached proxy path, generating it if needed.

    progress_cb(fraction) reports generation progress (ffmpeg
    -progress out_time / duration) so the editor can show a loading
    bar instead of a blank, apparently stuck preview. Returns None
    if generation fails. Never raises for a bad source.
    """
    source = Path(source)
    dest = proxy_cache_path(source, cache_dir)
    if dest.is_file() and dest.stat().st_size > 0:
        if progress_cb:
            progress_cb(1.0)
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(".tmp.mp4")
    for hwaccel in (True, False):
        if cancel_event is not None and cancel_event.is_set():
            return None
        try:
            proc = core.popen_hidden(
                proxy_command(source, tmp, ffmpeg, hwaccel=hwaccel),
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                text=True)
        except OSError:
            continue
        try:
            if proc.stdout is not None:
                for line in proc.stdout:
                    if cancel_event is not None and cancel_event.is_set():
                        proc.kill()
                        break
                    if progress_cb and duration > 0 and "=" in line:
                        key, _, value = line.partition("=")
                        if key.strip() in ("out_time_ms", "out_time_us"):
                            try:
                                seconds = int(value) / 1_000_000.0
                            except ValueError:
                                continue
                            progress_cb(max(0.0, min(
                                0.99, seconds / duration)))
            proc.wait(timeout=1800)
            if proc.stdout is not None:
                proc.stdout.close()
        except (OSError, subprocess.TimeoutExpired):
            proc.kill()
            tmp.unlink(missing_ok=True)
            continue
        if proc.returncode == 0 and tmp.is_file() and tmp.stat().st_size:
            tmp.replace(dest)
            if progress_cb:
                progress_cb(1.0)
            return dest
        tmp.unlink(missing_ok=True)
    return None


def poster_frame_path(source, cache_dir=None) -> Path:
    cache = Path(cache_dir) if cache_dir else preview_cache_dir()
    return cache / f"poster854-{_cache_key(source)}.jpg"


def extract_poster_frame(source, ffmpeg: str, at_seconds: float = 1.0,
                         cache_dir=None) -> Path | None:
    """One frame, extracted fast (input seek), so the preview area is
    never blank while the proxy is still being prepared."""
    source = Path(source)
    dest = poster_frame_path(source, cache_dir)
    if dest.is_file() and dest.stat().st_size > 0:
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    for at in (max(0.0, at_seconds), 0.0):
        cmd = [ffmpeg, "-v", "error", "-nostdin",
               "-ss", f"{at:.3f}", "-i", str(source),
               "-frames:v", "1",
               "-vf", f"scale='min({PROXY_MAX_WIDTH},iw)':-2:flags=bilinear",
               "-q:v", "4", "-y", str(dest)]
        try:
            proc = core.run_hidden(cmd, stdout=subprocess.PIPE,
                                   stderr=subprocess.PIPE, check=False,
                                   timeout=60)
        except (OSError, subprocess.TimeoutExpired):
            continue
        if proc.returncode == 0 and dest.is_file() and dest.stat().st_size:
            return dest
    dest.unlink(missing_ok=True)
    return None


def extract_frame_at(source, ffmpeg: str, at_seconds: float,
                     dest) -> Path | None:
    """Single frame at a time (fallback scrubbing when the media
    player cannot render video)."""
    dest = Path(dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    cmd = [ffmpeg, "-v", "error", "-nostdin",
           "-ss", f"{max(0.0, at_seconds):.3f}", "-i", str(source),
           "-frames:v", "1",
           "-vf", f"scale='min({PROXY_MAX_WIDTH},iw)':-2:flags=bilinear",
           "-q:v", "4", "-y", str(dest)]
    try:
        proc = core.run_hidden(cmd, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, check=False,
                               timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return dest if (proc.returncode == 0 and dest.is_file()
                    and dest.stat().st_size) else None


def thumbnail_strip_paths(source, cache_dir=None,
                          count: int = THUMBNAIL_COUNT) -> list[Path]:
    cache = Path(cache_dir) if cache_dir else preview_cache_dir()
    key = _cache_key(source)
    return [cache / f"thumb-{key}-{i:02d}.jpg" for i in range(count)]


def ensure_timeline_thumbnails(source, duration: float, ffmpeg: str,
                               cache_dir=None,
                               count: int = THUMBNAIL_COUNT) -> list:
    """Cached evenly-spaced timeline thumbnails: [(time, Path), ...].

    One ffmpeg pass extracts the whole strip; later loads reuse it.
    Missing/failed frames are simply omitted.
    """
    if duration <= 0 or count <= 0:
        return []
    paths = thumbnail_strip_paths(source, cache_dir, count)
    times = [(i + 0.5) * duration / count for i in range(count)]
    if not all(p.is_file() and p.stat().st_size for p in paths):
        paths[0].parent.mkdir(parents=True, exist_ok=True)
        interval = duration / count
        pattern = str(paths[0].parent /
                      f"thumb-{_cache_key(source)}-%02d.jpg")
        # -skip_frame nokey: decode keyframes only. Without it the
        # fps filter decodes EVERY frame of the whole file -- a
        # 1:52:39 movie saturated the CPU and the editor window went
        # Not Responding while loading (Cat, V0.07).
        cmd = [ffmpeg, "-v", "error", "-nostdin",
               "-skip_frame", "nokey", "-i", str(source),
               "-vf", (f"fps=1/{interval:.4f},"
                       "scale=128:-2:flags=bilinear"),
               "-frames:v", str(count), "-q:v", "6",
               "-start_number", "0", "-y", pattern]
        try:
            core.run_hidden(cmd, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, check=False,
                            timeout=600)
        except (OSError, subprocess.TimeoutExpired):
            pass
    return [(t, p) for t, p in zip(times, paths)
            if p.is_file() and p.stat().st_size]


def waveform_peaks(source, ffmpeg: str, buckets: int = 240,
                   cancel_event=None) -> list[float]:
    """Normalised 0..1 audio peaks for the timeline waveform (cached
    by the caller). Empty list when there is no usable audio."""
    cmd = [ffmpeg, "-v", "error", "-nostdin", "-i", str(source),
           "-map", "0:a:0", "-ac", "1", "-ar", "4000",
           "-f", "s16le", "-"]
    try:
        data = _decode_pipe(cmd, cancel_event=cancel_event)
    except Exception:
        return []
    samples = array.array("h")
    samples.frombytes(data[:len(data) - (len(data) % 2)])
    if len(samples) < buckets:
        return []
    per = len(samples) // buckets
    peaks = []
    for i in range(buckets):
        chunk = samples[i * per:(i + 1) * per]
        peak = max(max(chunk), -min(chunk)) if chunk else 0
        peaks.append(peak / 32768.0)
    top = max(peaks) or 1.0
    return [min(1.0, p / top) for p in peaks]


def first_dropped_video(paths) -> Path | None:
    """Drag-and-drop helper: only the first dropped video is loaded."""
    for raw in paths or []:
        path = Path(raw)
        if path.is_file() and path.suffix.lower() in core.VIDEO_EXTENSIONS:
            return path
    return None
