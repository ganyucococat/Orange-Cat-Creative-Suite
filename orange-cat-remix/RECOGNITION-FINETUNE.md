# Video Recognition Finetune — 2026-12-13

Samples: `~/workspace/montage-check/downloads/` (4 My-Th montages, My-Th OP 01,
6 episodes). Contact sheets: `recognition/sheets/` (head/tail per episode,
montage09/11/12/13, ep13-full). Cached features: `recognition/cache/`,
analysis script `recognition/analyze.py`, segment stats
`recognition/segment-stats.txt`, montage13 source map
`recognition/montage13-map.json`. No zip built (Cat tests V0.06 preview first);
changes below are in app code, ready for the next build.

## 1. Library OP/ED matching (fuzzy audio/visual)

- Real match: My-Th OP 01 inside ep13 at **182.0–272.4s**, audio **0.892**,
  visual **0.828**.
- Best false candidates (same OP clip vs 5 unrelated episodes): audio peaks
  Kuuga 0.725, Dyna 0.658, Dynazenon 0.706, Omegahorn 0.690, Blazar 0.733;
  their visual scores were 0.014 / 0.041 / 0.133 / 0.029 / −0.043.
- Insert-song guard: audio alone can exceed the old 0.70 threshold on
  unrelated footage; the visual check is what rejects it, with a huge margin
  (false ≤0.133 vs true 0.828).
- **Change** (`src/exclude_core.py`): `AUDIO_MATCH_THRESHOLD` 0.70 → **0.75**,
  `VISUAL_MATCH_THRESHOLD` 0.50 → **0.30** (more lenient for slight
  per-episode visual changes, per Cat's semi-visual rule, while still
  >2× above the worst false visual score). Visual-only threshold unchanged
  at 0.72 (no sample evidence to move it).

## 2. Ground truth OP/ED (inspection, ±5s) and generic auto-detect

| Episode | OP (ground truth) | ED/preview (ground truth) | Before | After |
|---|---|---|---|---|
| Kuuga 02 | ~40–118 | ED ~1317–1377, preview 1382–1412 | fragments only | 40–115, 1322–end |
| Dyna 31 | 0–~105 | ED ~1365–1432, preview 1435–1470 | 89–104, 1452–1467 | 25–104, 1365–end |
| Dynazenon 02 | 0–~90 | ED ~1331–1421 | 341–347 (story), tail fragment | 0–90, 1341–end |
| Omegahorn 19 | ~0–70 (+title ~115) | ED ~1300–1382, preview 1385–1410 | 23–26, 581–584 | 10–75, 1300–end |
| My-Th 13 | 182–272 (exact, library) | no ED; preview ~1409–1444 | black fragments at OP edges | 185–260, no false ED |
| Blazar 07 | ~148–248 (+ads ~250–300) | ED ~1628–1706, ads/preview 1706–1768 | mid-episode fragments | 170–230, 1633–end |

- **Change** (`src/montage_core.py`): new `_song_segment()` detector —
  60–105s of loud, *steady* audio (low RMS variation across 5s bins, unlike
  dialogue/battle) with frequent cuts (OP, head zone, start ≤200s for cold
  opens) or credits-like edge density + calmer motion (ED, tail zone,
  extended to end so preview/ads are excluded too). Boundaries expanded over
  adjacent loud bins. Result on samples: OP found 6/6 (partial boundaries on
  Dyna/Blazar/My-Th), ED found 5/5, My-Th correctly has no ED segment.
- `SourceAnalysis.edge` added (mean horizontal gradient, sampled);
  analysis frame 160×54 (was 160×90) to keep pure-Python loops fast while
  preserving the calibrated edge scale.
- Library matching remains the precise path; this is the no-library
  fallback. Ads after Blazar's OP (~250–300s) are still not detected
  generically — library/manual ranges cover that.

## 3. Clip selection quality

- Montages 09/11/12/13 midpoint-frame counts: armored/monster/action roughly
  18/59, 12/59, 20/60, ~24/60 — far below the guideline 80% target.
- Montage13 mapped back to ep13 (`montage13-map.json`): it is exactly the
  old heuristic's picks, including 1 OP clip (251s) and 2 preview clips
  (1416s, 1436s) because no exclusion was applied. With OP+preview excluded,
  old selection put **23/60** picks in ep13's action segments
  (0–20, 55–85, 560–670, 770–850, 950–1150). Root cause: wide-spacing-first
  phases spread picks evenly into dialogue before tightening.
- **Changes** (`src/montage_core.py`):
  - Score-tiered selection: wide-spacing pass over the top quartile
    (coverage, capped at ⅓ of picks), then tight-spacing (12.5/7.5/5s)
    within rank tiers (top 25/50/75/100% qualified) so picks cluster in
    battle segments; spread tie-breaking for equal scores.
  - Edge/detail bonus in candidate score (ep13: edge 9.2 action vs 7.4
    dialogue windows), still-pair penalty 0.08 → 0.12.
- **After: 34/60 action picks (38% → 57%)**, 0 repeats, on ep13 with
  OP+preview excluded. Still not 80% — that needs semantic recognition
  (armor/monster detection) beyond motion/audio/edge heuristics; noted as a
  future option, not claimed here.

## Tests

- `python3 -m unittest tests.test_core tests.test_exclude` — **58 tests OK**
  (3 new: song OP + credits ED detection, no false segment on dialogue-like
  audio, tiered selection clustering; existing insert-song/library tests
  pass with new thresholds).
- Sample validation re-run against cached features for all 6 episodes
  (table above) and ep13 selection metric.
- Not built into a zip; GUI/e2e unaffected (no UI change), not re-run.

## Limitations

- Ground truth ±5s from 5s-sampled contact sheets (My-Th OP exact via
  library match). Omegahorn head segment identity (OP vs cold-open action)
  is inferred from loud/steady audio + title card.
- Generic detector tuned on 6 episodes; other series/mastering may differ.
  Thresholds are conservative (miss rather than falsely exclude story).
- Colour/skin features were started but not completed/used; edge+motion+
  audio only.
