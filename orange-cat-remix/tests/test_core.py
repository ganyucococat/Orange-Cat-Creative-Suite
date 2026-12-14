"""Unit tests for montage_core (run: python -m pytest tests/ or unittest)."""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))

import montage_core as core


def cand(start, score=1.0, qualified=True):
    return core.Candidate(start=start, score=score, qualified=qualified)


class TimecodeTests(unittest.TestCase):
    def test_parse(self):
        self.assertEqual(core.parse_timecode("00:00:00"), 0)
        self.assertEqual(core.parse_timecode("00:01:30"), 90)
        self.assertEqual(core.parse_timecode("01:02:03"), 3723)
        self.assertEqual(core.parse_timecode(" 00:00:05 "), 5)

    def test_parse_invalid(self):
        for bad in ("", "abc", "00:60:00", "00:00:60", "1:2", "00-00-00"):
            with self.assertRaises(ValueError, msg=bad):
                core.parse_timecode(bad)

    def test_format_round_trip(self):
        for secs in (0, 5, 90, 3723):
            self.assertEqual(core.parse_timecode(core.format_timecode(secs)), secs)


class ExclusionTests(unittest.TestCase):
    def test_all_zero_means_autodetect(self):
        ranges = core.normalise_user_ranges(
            [("00:00:00", "00:00:00"), ("00:00:00", "00:00:00")])
        self.assertEqual(ranges, [])
        self.assertTrue(core.auto_detect_enabled(ranges))

    def test_any_range_turns_autodetect_off(self):
        ranges = core.normalise_user_ranges(
            [("00:00:00", "00:00:00"), ("00:01:30", "00:03:00")])
        self.assertEqual(len(ranges), 1)
        self.assertFalse(core.auto_detect_enabled(ranges))

    def test_bad_rows(self):
        with self.assertRaises(ValueError):
            core.normalise_user_ranges([("00:03:00", "00:01:00")])
        with self.assertRaises(ValueError):
            core.normalise_user_ranges([("banana", "00:01:00")])
        with self.assertRaises(ValueError):
            core.normalise_user_ranges([("00:00:00", "00:01:00"), ("x", "y")])

    def test_overlap(self):
        ranges = [core.ExclusionRange(90, 180)]
        self.assertTrue(core.is_excluded(85, 95, ranges))
        self.assertTrue(core.is_excluded(100, 105, ranges))
        self.assertTrue(core.is_excluded(175, 185, ranges))
        self.assertFalse(core.is_excluded(80, 90, ranges))
        self.assertFalse(core.is_excluded(180, 185, ranges))

    def test_merge(self):
        merged = core.merge_ranges([
            core.ExclusionRange(10, 20), core.ExclusionRange(15, 30),
            core.ExclusionRange(50, 60)])
        self.assertEqual(merged, [core.ExclusionRange(10, 30),
                                  core.ExclusionRange(50, 60)])


class NamingTests(unittest.TestCase):
    def test_filename(self):
        self.assertEqual(core.output_filename("Ep 01.mkv", 5, 0),
                         "Ep 01_montage_5min.mp4")
        self.assertEqual(core.output_filename("Movie.mp4", 10, 0),
                         "Movie_montage_10min.mp4")
        self.assertEqual(core.output_filename("Ep 01.mkv", 5, 12),
                         "Ep 01_montage_5min_repeats-12.mp4")

    def test_never_overwrite(self):
        with tempfile.TemporaryDirectory() as tmp:
            first = core.unique_output_path(tmp, "Ep.mkv", 5, 0)
            first.write_bytes(b"x")
            second = core.unique_output_path(tmp, "Ep.mkv", 5, 0)
            self.assertEqual(second.name, "Ep_montage_5min-02.mp4")
            second.write_bytes(b"x")
            third = core.unique_output_path(tmp, "Ep.mkv", 5, 0)
            self.assertEqual(third.name, "Ep_montage_5min-03.mp4")


class SelectionTests(unittest.TestCase):
    def test_spacing_and_count(self):
        candidates = [cand(float(s), score=100 - s) for s in range(0, 1500, 5)]
        picks, repeats = core.select_clips(candidates, 60, duration=1500)
        self.assertEqual(len(picks), 60)
        self.assertEqual(repeats, 0)
        starts = sorted(p.start for p in picks)
        gaps = [b - a for a, b in zip(starts, starts[1:])]
        self.assertGreaterEqual(min(gaps), 5.0)  # never overlapping

    def test_spread_across_source(self):
        candidates = [cand(float(s), score=1.0) for s in range(0, 1500, 5)]
        picks, _ = core.select_clips(candidates, 60, duration=1500)
        starts = [p.start for p in picks]
        self.assertLess(min(starts), 300)
        self.assertGreater(max(starts), 1100)

    def test_scarce_forces_repeats(self):
        candidates = [cand(0.0, 3), cand(10.0, 2), cand(20.0, 1)]
        picks, repeats = core.select_clips(candidates, 12, duration=30)
        self.assertEqual(len(picks), 12)
        self.assertGreater(repeats, 0)
        self.assertEqual(repeats,
                         sum(1 for p in picks if p.kind in ("offset", "repeat")))

    def test_offset_before_exact_repeat(self):
        candidates = [cand(100.0, 5), cand(200.0, 4)]
        picks, repeats = core.select_clips(candidates, 6, duration=400)
        kinds = [p.kind for p in picks]
        self.assertIn("offset", kinds)
        offsets = [p for p in picks if p.kind == "offset"]
        for pick in offsets:
            self.assertTrue(
                min(abs(pick.start - 100), abs(pick.start - 200)) >= 2.5)

    def test_no_candidates_raises(self):
        with self.assertRaises(core.MontageError):
            core.select_clips([], 60, duration=1500)

    def test_unqualified_used_before_repeats(self):
        candidates = [cand(0.0, 5, True), cand(50.0, 4, False),
                      cand(100.0, 3, False)]
        picks, repeats = core.select_clips(candidates, 3, duration=200)
        self.assertEqual(len(picks), 3)
        self.assertEqual(repeats, 0)

    def test_scramble_not_sequential_and_repeats_spaced(self):
        picks = [core.ClipPick(start=float(s * 20)) for s in range(30)]
        picks += [core.ClipPick(start=0.0, kind="repeat"),
                  core.ClipPick(start=0.0, kind="repeat")]
        ordered = core.scramble_picks(picks, seed=42)
        self.assertEqual(len(ordered), len(picks))
        starts = [p.start for p in ordered]
        self.assertNotEqual(starts, sorted(starts))
        zero_positions = [i for i, s in enumerate(starts) if s == 0.0]
        gaps = [b - a for a, b in zip(zero_positions, zero_positions[1:])]
        self.assertTrue(all(g >= 3 for g in gaps), zero_positions)

    def test_replace_rejected(self):
        candidates = [cand(float(s), score=1.0) for s in range(0, 600, 10)]
        picks, _ = core.select_clips(candidates, 10, duration=600)
        rejected_starts = {picks[0].start, picks[1].start}
        new_picks, repeats = core.replace_rejected(
            picks, [0, 1], candidates, duration=600)
        self.assertEqual(len(new_picks), 10)
        new_starts = [p.start for p in new_picks]
        for start in rejected_starts:
            self.assertNotIn(start, new_starts)


class CandidateBuildingTests(unittest.TestCase):
    def _analysis(self, duration=300, motion_value=20.0, brightness=120.0):
        info = core.VideoInfo(path=Path("x.mp4"), duration=duration,
                              width=1920, height=1080, fps=30, has_audio=False)
        analysis = core.SourceAnalysis(info=info)
        frames = int(duration / 0.5)
        analysis.brightness = [brightness] * frames
        analysis.motion = [motion_value] * (frames - 1)
        return analysis

    def test_exclusions_respected(self):
        analysis = self._analysis()
        exclusions = [core.ExclusionRange(60, 120)]
        candidates = core.build_candidates(analysis, exclusions)
        for c in candidates:
            self.assertFalse(60 <= c.start < 120, c)
            self.assertFalse(c.start < 120 and c.start + 5 > 60, c)

    def test_still_windows_unqualified(self):
        analysis = self._analysis(motion_value=0.5)
        candidates = core.build_candidates(analysis, [])
        self.assertTrue(candidates)
        self.assertTrue(all(not c.qualified for c in candidates))

    def test_moving_windows_qualified(self):
        analysis = self._analysis(motion_value=20.0)
        candidates = core.build_candidates(analysis, [])
        self.assertTrue(all(c.qualified for c in candidates))

    def test_black_windows_unqualified(self):
        analysis = self._analysis(brightness=2.0)
        candidates = core.build_candidates(analysis, [])
        self.assertTrue(all(not c.qualified for c in candidates))

    def test_autodetect_excludes_black_leader(self):
        analysis = self._analysis(duration=600)
        for i in range(20):  # first 10s black
            analysis.brightness[i] = 2.0
        ranges = core.auto_detect_exclusions(analysis)
        self.assertTrue(any(r.start == 0 and r.end >= 9 for r in ranges))

    def test_autodetect_finds_song_op_and_credits_ed(self):
        # Sample-derived (2026-12-13): loud steady song 60-150s (OP),
        # loud steady credits with high edge / calm motion at the tail.
        analysis = self._analysis(duration=1440, motion_value=12.0)
        frames = len(analysis.brightness)
        analysis.audio_rms = [0.02] * frames
        analysis.edge = [6.0] * frames
        for i in range(int(60 / 0.5), int(150 / 0.5)):  # OP song
            analysis.audio_rms[i] = 0.08
            analysis.motion[i] = 40.0
            analysis.edge[i] = 9.0
        for i in range(int(1320 / 0.5), frames):  # ED credits + preview
            analysis.audio_rms[i] = 0.07
            if i < len(analysis.motion):
                analysis.motion[i] = 8.0
            analysis.edge[i] = 12.0
        ranges = core.auto_detect_exclusions(analysis)
        self.assertTrue(any(r.start <= 70 and r.end >= 140 for r in ranges),
                        ranges)
        self.assertTrue(any(r.start <= 1340 and r.end == 1440
                            for r in ranges), ranges)

    def test_autodetect_no_song_no_false_segment(self):
        # Dialogue-like varying audio must not become an OP/ED segment.
        analysis = self._analysis(duration=1440, motion_value=12.0)
        frames = len(analysis.brightness)
        analysis.audio_rms = [0.01 if (i // 10) % 2 else 0.05
                              for i in range(frames)]
        analysis.edge = [6.0] * frames
        ranges = core.auto_detect_exclusions(analysis)
        self.assertFalse(any(r.end - r.start >= 50 for r in ranges), ranges)

    def test_tiered_selection_clusters_in_action(self):
        # High-score cluster must beat evenly-spread low-score windows
        # (ep13 regression: action picks 23/60 -> 34/60).
        candidates = []
        for start in range(0, 1000, 5):
            score = 2.0 if 400 <= start < 600 else 0.3
            candidates.append(core.Candidate(start=float(start), score=score,
                                             qualified=True))
        picks, _ = core.select_clips(candidates, 20, duration=1000)
        in_cluster = sum(1 for p in picks if 400 <= p.start < 600)
        self.assertGreaterEqual(in_cluster, 11)  # >half, vs ~4 if evenly spread


class SettingsTests(unittest.TestCase):
    def test_round_trip(self):
        with tempfile.TemporaryDirectory() as tmp:
            core.save_settings(Path(tmp), {"output_dir": "/tmp/out",
                                           "sound": "custom"})
            loaded = core.load_settings(Path(tmp))
            self.assertEqual(loaded["output_dir"], "/tmp/out")
            self.assertEqual(loaded["sound"], "custom")

    def test_missing_settings(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(core.load_settings(Path(tmp)), {})


if __name__ == "__main__":
    unittest.main()


class V003CoreTests(unittest.TestCase):
    def test_hidden_subprocess_kwargs_windows(self):
        kwargs = core.hidden_subprocess_kwargs("nt")
        self.assertEqual(kwargs["creationflags"], core.CREATE_NO_WINDOW)
        self.assertEqual(core.hidden_subprocess_kwargs("posix"), {})

    def test_per_video_ranges_global_default(self):
        a, b = Path("a.mp4"), Path("b.mp4")
        global_ranges = [core.ExclusionRange(0, 90)]
        own = {a: [core.ExclusionRange(10, 20)]}
        self.assertEqual(core.effective_user_ranges(a, global_ranges, own),
                         [core.ExclusionRange(10, 20)])
        self.assertEqual(core.effective_user_ranges(b, global_ranges, own),
                         global_ranges)
        self.assertTrue(core.has_varied_settings([a, b], own))
        self.assertFalse(core.has_varied_settings([a, b], None))
        lines = core.queue_settings_lines(
            [a, b], None, own, minutes=5, per_file_minutes={a: 7.5})
        self.assertIn("7.5 min", lines[0])
        self.assertIn("timestamps", lines[0])
        self.assertIn("auto-detect + library scan", lines[1])
        self.assertNotIn("global", " ".join(lines).lower())
        self.assertEqual(core.clips_for_minutes(5), 60)
        self.assertEqual(core.clips_for_minutes(10), 120)
        self.assertEqual(core.clips_for_minutes(7.5), 90)
        self.assertEqual(core.effective_minutes(a, 5, {a: 3}), 3.0)
        self.assertTrue(core.has_varied_settings(
            [a, b], None, {a: 3}, 5))

    def test_timecode_autopad_single_digit(self):
        self.assertEqual(core.parse_timecode("00:00:8"), 8)
        self.assertEqual(core.parse_timecode("0:1:8"), 68)
        self.assertEqual(core.normalise_timecode_text("00:00:8"),
                         "00:00:08")
        self.assertEqual(core.normalise_timecode_text("banana"), "banana")
        ranges = core.normalise_user_ranges([("00:00:8", "00:01:9")])
        self.assertEqual([(r.start, r.end) for r in ranges], [(8, 69)])

    def test_selection_segments_overlap_merged(self):
        # Overlapping segments allowed; only selected ranges used.
        ranges = core.range_selection_exclusions(
            [(10, 60), (50, 90), (200, 240)], duration=300)
        self.assertEqual([(r.start, r.end) for r in ranges],
                         [(0, 10), (90, 200), (240, 300)])
        segs = core.normalise_selection_segments(
            [(50, 90), (10, 60)], 300)
        self.assertEqual([(r.start, r.end) for r in segs], [(10, 90)])

    def test_range_selection_exclusions_ignore_inside(self):
        ranges = core.range_selection_exclusions(60, 180, 300)
        self.assertEqual(ranges, [core.ExclusionRange(0, 60),
                                  core.ExclusionRange(180, 300)])
        self.assertTrue(core.range_mode_allowed(1))
        self.assertFalse(core.range_mode_allowed(2))
        with self.assertRaises(core.MontageError):
            core.range_selection_exclusions(10, 12, 300)

    def test_library_scan_rule(self):
        manual = [core.ExclusionRange(55, 56)]
        # No custom timestamps: always runs, whatever the checkbox.
        self.assertTrue(core.library_scan_enabled([], False))
        self.assertTrue(core.library_scan_enabled([], True))
        # Custom timestamps: Extra checks decides.
        self.assertFalse(core.library_scan_enabled(manual, False))
        self.assertTrue(core.library_scan_enabled(manual, True))
        # Full-video / range mode skip it entirely.
        self.assertFalse(core.library_scan_enabled(
            [], True, include_full_video=True))
        self.assertFalse(core.library_scan_enabled(
            [], True, range_selection=(0, 60)))

    def test_presets_save_load_edit_rename_reorder_delete(self):
        with tempfile.TemporaryDirectory() as tmp:
            app = Path(tmp)
            core.save_preset(app, "OP only",
                             [("00:00:00", "00:01:30")])
            core.save_preset(app, "OP+ED",
                             [("00:00:00", "00:01:30"),
                              ("00:22:00", "00:23:30")])
            self.assertEqual(list(core.load_presets(app)),
                             ["OP only", "OP+ED"])
            self.assertEqual(core.get_preset_rows(app, "OP only"),
                             [("00:00:00", "00:01:30")])
            core.edit_preset(app, "OP only",
                             [("00:00:05", "00:01:35")])
            self.assertEqual(core.get_preset_rows(app, "OP only"),
                             [("00:00:05", "00:01:35")])
            self.assertEqual(list(core.load_presets(app)),
                             ["OP only", "OP+ED"])  # order kept on edit
            core.move_preset(app, "OP+ED", -1)
            self.assertEqual(list(core.load_presets(app)),
                             ["OP+ED", "OP only"])
            core.rename_preset(app, "OP only", "Opening")
            self.assertEqual(list(core.load_presets(app)),
                             ["OP+ED", "Opening"])  # position kept
            with self.assertRaises(ValueError):
                core.rename_preset(app, "Opening", "OP+ED")
            with self.assertRaises(ValueError):
                core.save_preset(app, "bad", [("x", "00:01:00")])
            core.delete_preset(app, "Opening")
            self.assertEqual(list(core.load_presets(app)), ["OP+ED"])
