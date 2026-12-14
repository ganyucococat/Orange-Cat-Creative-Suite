"""Unit + integration tests for exclude_core (library / Exclude Maker)."""

import math
import shutil
import subprocess
import sys
import tempfile
import unittest
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))

import montage_core as core
import exclude_core as excl

FFMPEG = shutil.which("ffmpeg")
FFPROBE = shutil.which("ffprobe")
FAST = core.RenderSettings(crf=28, preset="ultrafast", chunk_clips=4)


class SeriesInferenceTests(unittest.TestCase):
    def test_cat_filename_examples(self):
        cases = {
            "[Anony] Agito - Psychic War [1080p] [WEB-DL] [AMZN] "
            "[46CFB727].mkv": "Agito - Psychic War",
            "[ChouEiyuuSubs] Kakusei Hunter Omegahorn - 15.mkv":
                "Kakusei Hunter Omegahorn",
            "[EarthlySubs] AGITO - Psychic War [412DC10F].mkv":
                "AGITO - Psychic War",
            "[EternalCheeser] Kamen Rider My-Th - 10 [2930FDFB].mkv":
                "Kamen Rider My-Th",
            "[My-TheriousG] Kamen Rider My-Th - 09.mkv":
                "Kamen Rider My-Th",
            "[My-TheriousG] Kamen Rider My-Th - 11.mkv":
                "Kamen Rider My-Th",
        }
        for filename, expected in cases.items():
            self.assertEqual(excl.infer_series(filename), expected, filename)

    def test_fansub_groups_ignored_same_series(self):
        a = excl.infer_series("[EternalCheeser] Kamen Rider My-Th - 10.mkv")
        b = excl.infer_series("[My-TheriousG] Kamen Rider My-Th - 09.mkv")
        self.assertEqual(excl.normalise_series(a), excl.normalise_series(b))
        self.assertEqual(
            excl.normalise_series("Agito - Psychic War"),
            excl.normalise_series("AGITO - Psychic War"))
        self.assertEqual(excl.normalise_series("Kamen Rider My-Th"),
                         excl.normalise_series("Kamen Rider MY-TH"))

    def test_uninferrable(self):
        self.assertIsNone(excl.infer_series("[Group] - 15.mkv"))
        self.assertIsNone(excl.infer_series("15.mkv"))


class LibraryNamingTests(unittest.TestCase):
    def test_op_ed_by_half(self):
        self.assertEqual(excl.op_or_ed(0, 90, 1440), "OP")
        self.assertEqual(excl.op_or_ed(1300, 1390, 1440), "ED")
        self.assertEqual(excl.op_or_ed(700, 760, 1440), "ED")

    def test_numbering_never_overwrite(self):
        with tempfile.TemporaryDirectory() as tmp:
            lib = Path(tmp)
            first = excl.next_library_path(lib, "Kamen Rider My-Th", "OP")
            self.assertEqual(first.name, "Kamen Rider My-Th OP 01.mp4")
            first.write_bytes(b"x")
            second = excl.next_library_path(lib, "KAMEN RIDER MY-TH", "OP")
            self.assertTrue(second.name.endswith("OP 02.mp4"), second.name)
            second.write_bytes(b"x")
            ed = excl.next_library_path(lib, "Kamen Rider My-Th", "ED")
            self.assertEqual(ed.name, "Kamen Rider My-Th ED 01.mp4")

    def test_alias_filename(self):
        name = excl.library_clip_filename(
            "Kamen Rider MY-TH", "OP", 1, aliases=["MYTH"])
        self.assertEqual(name, "Kamen Rider MY-TH + MYTH OP 01.mp4")
        clip = excl.parse_library_filename(name)
        self.assertEqual(clip.aliases, ["Kamen Rider MY-TH", "MYTH"])
        self.assertEqual(clip.kind, "OP")
        self.assertEqual(clip.number, 1)

    def test_select_clips_series_and_whole_library(self):
        with tempfile.TemporaryDirectory() as tmp:
            lib = Path(tmp)
            for name in ("Kamen Rider My-Th OP 01.mp4",
                         "Kakusei Hunter Omegahorn ED 01.mp4"):
                (lib / name).write_bytes(b"x")
            clips, series = excl.select_library_clips(
                lib, "[My-TheriousG] Kamen Rider My-Th - 09.mkv")
            self.assertEqual(series, "Kamen Rider My-Th")
            self.assertEqual([c.path.name for c in clips],
                             ["Kamen Rider My-Th OP 01.mp4"])
            clips, series = excl.select_library_clips(lib, "15.mkv")
            self.assertIsNone(series)
            self.assertEqual(len(clips), 2)  # whole library


class DuplicateAndTimestampTests(unittest.TestCase):
    def test_duplicate_export_detection(self):
        tracker = excl.DuplicateExportTracker()
        self.assertFalse(tracker.is_duplicate("ep.mkv", 0, 90))
        tracker.record("ep.mkv", 0, 90)
        self.assertTrue(tracker.is_duplicate("ep.mkv", 0, 90))
        self.assertFalse(tracker.is_duplicate("ep.mkv", 0, 91))   # moved
        self.assertFalse(tracker.is_duplicate("other.mkv", 0, 90))
        tracker.clear()
        self.assertFalse(tracker.is_duplicate("ep.mkv", 0, 90))

    def test_range_to_timecodes(self):
        self.assertEqual(excl.range_to_timecode_texts(61.2, 149.8),
                         ("00:01:01", "00:02:30"))


class Last20PercentTests(unittest.TestCase):
    def test_cutoff_without_post_credits(self):
        ranges = excl.apply_last_20_percent(
            [core.ExclusionRange(1300, 1390)], 1440, False)
        self.assertEqual(ranges, [core.ExclusionRange(1300, 1440)])

    def test_post_credits_kept_when_ticked(self):
        ranges = excl.apply_last_20_percent(
            [core.ExclusionRange(1300, 1390)], 1440, True)
        self.assertEqual(ranges, [core.ExclusionRange(1300, 1390)])

    def test_early_range_untouched(self):
        ranges = excl.apply_last_20_percent(
            [core.ExclusionRange(0, 90)], 1440, False)
        self.assertEqual(ranges, [core.ExclusionRange(0, 90)])


def _feature_vector(seed, dim=12):
    values = [math.sin(seed * (i + 1) * 1.7) for i in range(dim)]
    norm = math.sqrt(sum(v * v for v in values)) or 1.0
    return tuple(v / norm for v in values)


class FeatureMatchTests(unittest.TestCase):
    """Synthetic feature lists: fuzzy match + insert-song rejection."""

    def _episode(self, insert_only=False):
        # 120s episode, audio frames 0.5s, visual frames 1s.
        clip_audio = [_feature_vector(10 + i) for i in range(20)]   # 10s
        clip_visual = [_feature_vector(50 + i, 64) for i in range(10)]
        ep_audio = [_feature_vector(200 + i) for i in range(240)]
        ep_visual = [_feature_vector(300 + i, 64) for i in range(120)]
        if not insert_only:
            # OP at 20s with slight visual change (small perturbation).
            for i in range(20):
                ep_audio[40 + i] = clip_audio[i]
            for i in range(10):
                perturbed = [v + 0.05 * math.sin(i + j)
                             for j, v in enumerate(clip_visual[i])]
                norm = math.sqrt(sum(v * v for v in perturbed))
                ep_visual[20 + i] = tuple(v / norm for v in perturbed)
        # Insert song at 80s: same audio, completely different visuals.
        for i in range(20):
            ep_audio[160 + i] = clip_audio[i]
        return ep_audio, ep_visual, clip_audio, clip_visual

    def test_fuzzy_match_finds_op_not_insert(self):
        ep_a, ep_v, clip_a, clip_v = self._episode()
        match = excl.match_clip(ep_a, ep_v, clip_a, clip_v, 120, 10)
        self.assertIsNotNone(match)
        self.assertAlmostEqual(match.start, 20.0, delta=1.0)
        self.assertGreaterEqual(match.visual_score,
                                excl.VISUAL_MATCH_THRESHOLD)

    def test_insert_song_only_is_rejected(self):
        ep_a, ep_v, clip_a, clip_v = self._episode(insert_only=True)
        match = excl.match_clip(ep_a, ep_v, clip_a, clip_v, 120, 10)
        self.assertIsNone(match)


def _make_melody_wav(path, seconds=10, base=440):
    import array
    sr = 44100
    samples = array.array("h")
    notes = [1.0, 1.25, 1.5, 2.0, 1.5, 1.25, 1.125, 1.0, 1.5, 2.0]
    for i in range(sr * seconds):
        t = i / sr
        freq = base * notes[int(t) % len(notes)]
        samples.append(int(12000 * math.sin(2 * math.pi * freq * t)))
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(sr)
        wav.writeframes(samples.tobytes())


def _segment(path, lavfi_video, seconds, audio_path=None, extra_vf=""):
    cmd = [FFMPEG, "-v", "error", "-nostdin",
           "-f", "lavfi", "-i", f"{lavfi_video}=size=320x180:rate=15:"
           f"duration={seconds}"]
    if audio_path:
        cmd += ["-i", str(audio_path)]
    vf = extra_vf or "format=yuv420p"
    cmd += ["-vf", vf, "-c:v", "libx264", "-preset", "ultrafast",
            "-pix_fmt", "yuv420p"]
    if audio_path:
        cmd += ["-c:a", "aac", "-shortest"]
    cmd += ["-y", str(path)]
    subprocess.run(cmd, check=True)


@unittest.skipUnless(FFMPEG and FFPROBE, "ffmpeg required")
class SyntheticScanTests(unittest.TestCase):
    """Real ffmpeg scan: OP with slight visual change + insert song."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix="etm-exclude-"))
        tmp = cls.tmp
        melody = tmp / "melody.wav"
        other = tmp / "other.wav"
        _make_melody_wav(melody, 10, 440)
        _make_melody_wav(other, 20, 220)
        # Library OP clip: testsrc2 + melody, 10s.
        lib = tmp / "library"
        lib.mkdir()
        cls.library = lib
        _segment(lib / "Kamen Rider My-Th OP 01.mp4", "testsrc2", 10,
                 melody)
        # Episode 60s: OP 0-10 (slight brightness change), scene 10-30,
        # insert song 30-40 (same melody, smptebars), scene 40-60.
        parts = []
        _segment(tmp / "p1.mp4", "testsrc2", 10, melody,
                 extra_vf="eq=brightness=0.06:saturation=0.85")
        _segment(tmp / "p2.mp4", "rgbtestsrc", 20, other)
        _segment(tmp / "p3.mp4", "smptebars", 10, melody)
        _segment(tmp / "p4.mp4", "yuvtestsrc", 20, other)
        concat = tmp / "concat.txt"
        concat.write_text("".join(
            f"file '{tmp}/p{i}.mp4'\n" for i in range(1, 5)))
        cls.episode = tmp / "[My-TheriousG] Kamen Rider My-Th - 09.mkv"
        subprocess.run(
            [FFMPEG, "-v", "error", "-nostdin", "-f", "concat", "-safe",
             "0", "-i", str(concat), "-c", "copy", "-y",
             str(cls.episode)], check=True)
        info = core.probe_video(cls.episode, FFPROBE)
        assert abs(info.duration - 60) < 1.5, info.duration

    def test_scan_finds_op_rejects_insert(self):
        ranges, matches = excl.scan_library(
            self.episode, 60.0, self.library, FFMPEG, FFPROBE)
        self.assertEqual(len(matches), 1, matches)
        self.assertAlmostEqual(matches[0].start, 0.0, delta=2.0)
        self.assertTrue(any(r.start < 2 and r.end > 8 for r in ranges))
        self.assertFalse(any(r.overlaps(30, 40) for r in ranges),
                         f"insert song wrongly excluded: {ranges}")

    def test_export_library_clip_named_with_audio(self):
        lib = self.tmp / "library2"
        dest = excl.export_library_clip(
            self.episode, 0, 10, lib, FFMPEG, FFPROBE)
        self.assertEqual(dest.name, "Kamen Rider My-Th OP 01.mp4")
        info = core.probe_video(dest, FFPROBE)
        self.assertTrue(info.has_audio)
        self.assertLessEqual(info.width, 854)
        self.assertAlmostEqual(info.duration, 10.0, delta=0.6)
        dest2 = excl.export_library_clip(
            self.episode, 0, 10, lib, FFMPEG, FFPROBE)
        self.assertEqual(dest2.name, "Kamen Rider My-Th OP 02.mp4")

    def _candidates_for(self, manual=True, **kwargs):
        captured = {}

        def review_cb(source, info, picks, candidates):
            captured["candidates"] = candidates
            captured["picks"] = picks
            # Candidates are what these tests check; cancel before the
            # render (rendering itself is covered by the e2e test).
            raise core.CancelledError()

        out = self.tmp / f"out-{len(list(self.tmp.glob('out-*')))}"
        out.mkdir()
        manual = (core.normalise_user_ranges([("00:00:55", "00:00:56")])
                  if manual else [])
        with self.assertRaises(core.CancelledError):
            core.process_one(
                self.episode, out, minutes=5, user_ranges=manual,
                ffmpeg=FFMPEG, ffprobe=FFPROBE, clips_override=2,
                review_cb=review_cb, seed=3, render_settings=FAST,
                library_dir=self.library, **kwargs)
        self.assertIn("candidates", captured)
        return captured

    def test_extra_checks_on_excludes_op(self):
        captured = self._candidates_for(extra_checks=True)
        starts = [c.start for c in captured["candidates"]]
        self.assertFalse(any(s < 10 for s in starts), starts)

    def test_extra_checks_off_no_library_scan(self):
        captured = self._candidates_for(extra_checks=False)
        starts = [c.start for c in captured["candidates"]]
        self.assertTrue(any(s < 10 for s in starts), starts)

    def test_no_custom_timestamps_library_scan_always_runs(self):
        # Extra checks OFF, but no custom timestamps -> scan runs, OP out.
        captured = self._candidates_for(manual=False, extra_checks=False)
        starts = [c.start for c in captured["candidates"]]
        self.assertFalse(any(s < 10 for s in starts), starts)

    def test_custom_timestamps_extra_off_no_library_scan(self):
        captured = self._candidates_for(manual=True, extra_checks=False)
        starts = [c.start for c in captured["candidates"]]
        self.assertTrue(any(s < 10 for s in starts), starts)

    def test_custom_timestamps_extra_on_library_scan_added(self):
        captured = self._candidates_for(manual=True, extra_checks=True)
        starts = [c.start for c in captured["candidates"]]
        self.assertFalse(any(s < 10 for s in starts), starts)

    def test_include_full_video_skips_op_checks(self):
        captured = self._candidates_for(
            extra_checks=True, include_full_video=True)
        starts = [c.start for c in captured["candidates"]]
        # OP area available again; manual 55-56 range still applies.
        self.assertTrue(any(s < 10 for s in starts), starts)
        self.assertFalse(any(50 < s < 56 for s in starts), starts)


class PreviewProxyTests(unittest.TestCase):
    def test_proxy_command_has_audio_keyframes(self):
        cmd = excl.proxy_command(Path("in.mkv"), Path("proxy.mp4"), "ffmpeg")
        text = " ".join(cmd)
        self.assertIn("-hwaccel", text)
        self.assertIn("0:a:0?", text)          # audio included
        self.assertIn("force_key_frames", text)
        self.assertIn("854", text)
        self.assertIn("fps=fps=30", text)
        self.assertIn("-progress", text)
        cmd2 = excl.proxy_command(Path("in.mkv"), Path("p.mp4"), "ffmpeg",
                                  hwaccel=False)
        self.assertNotIn("-hwaccel", cmd2)

    def test_proxy_progress_and_poster(self):
        ffmpeg = shutil.which("ffmpeg")
        if not ffmpeg:
            self.skipTest("ffmpeg not available")
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "ep.mp4"
            subprocess.run(
                [ffmpeg, "-v", "error", "-nostdin", "-f", "lavfi",
                 "-i", "testsrc2=size=640x360:rate=30:duration=6",
                 "-f", "lavfi", "-i", "sine=frequency=440:duration=6",
                 "-c:v", "libx264", "-preset", "ultrafast",
                 "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest",
                 "-y", str(src)], check=True)
            poster = excl.extract_poster_frame(
                src, ffmpeg, 1.0, cache_dir=tmp)
            self.assertIsNotNone(poster)
            self.assertGreater(poster.stat().st_size, 0)
            seen = []
            proxy = excl.ensure_preview_proxy(
                src, ffmpeg, cache_dir=tmp, duration=6.0,
                progress_cb=seen.append)
            self.assertIsNotNone(proxy)
            self.assertTrue(seen and seen[-1] == 1.0, seen)

    def test_first_dropped_video_only_one(self):
        with tempfile.TemporaryDirectory() as tmp:
            a = Path(tmp) / "a.mp4"; a.write_bytes(b"x")
            b = Path(tmp) / "b.mkv"; b.write_bytes(b"x")
            txt = Path(tmp) / "c.txt"; txt.write_bytes(b"x")
            self.assertEqual(excl.first_dropped_video([txt, a, b]), a)
            self.assertIsNone(excl.first_dropped_video([txt]))


if __name__ == "__main__":
    unittest.main()
