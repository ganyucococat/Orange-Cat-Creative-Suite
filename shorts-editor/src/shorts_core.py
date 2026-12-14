"""Shorts Editor core: clipping selections -> real timeline.

Scene 1 selections are appended to the end of channel 1 (V1/A1) in
Scene 2. The append point follows whichever of V1/A1 ends later
(audio longer -> follow audio, video longer -> follow video), so
nothing overlaps. Locked channel 1 reroutes to a free channel
(nothing can enter a locked channel, as in Editor).
"""
from __future__ import annotations
import uuid
from dataclasses import dataclass
from editor_core import Project, Clip, classify, probe

@dataclass
class Selection:
    path: str
    start: float = 0.0   # source in-point (s)
    end: float = 0.0     # source out-point (s)
    @property
    def duration(self):
        return max(0.0, self.end - self.start)

def channel1_end(project):
    """Append point: later of V1 end / A1 end."""
    ends = [c.end for c in project.clips if c.track in ("V1", "A1")]
    return max(ends, default=0.0)

def append_selection(project, sel, info=None):
    """Append one selection at end of channel 1. Returns made clips."""
    kind = classify(sel.path)
    if not kind or sel.duration <= 0:
        return []
    project.add_source(sel.path)
    info = info or probe(sel.path)
    start = channel1_end(project)
    group = uuid.uuid4().hex[:10]
    made = []
    if kind in ("video", "image"):
        t = project._free_track("V", "V1")
        made.append(Clip(str(sel.path), kind, t.id, start, sel.duration,
                         sel.start, group,
                         source_duration=float(info.get("duration") or 0)))
        if kind == "video" and info.get("has_audio"):
            a = project._free_track("A", "A1")
            made.append(Clip(str(sel.path), "audio", a.id, start,
                             sel.duration, sel.start, group,
                             source_duration=float(info.get("duration") or 0)))
    else:
        a = project._free_track("A", "A1")
        made.append(Clip(str(sel.path), "audio", a.id, start,
                         sel.duration, sel.start, group,
                         source_duration=float(info.get("duration") or 0)))
    # safety: never overlap on a track (snap adjacent after)
    shift = project._overlap_shift(made, [c.start for c in made])
    for c in made:
        c.start += shift
    project.clips.extend(made)
    return made

def append_selections(project, selections, infos=None):
    made_all = []
    for i, sel in enumerate(selections):
        info = infos[i] if infos and i < len(infos) else None
        made_all.extend(append_selection(project, sel, info))
    return made_all

def build_export_project(selections, width=1080, height=1920, fps=30):
    """Scene 1 export: selections back-to-back on channel 1."""
    p = Project("Shorts Editor", width, height)
    p.fps = fps
    append_selections(p, selections)
    return p
