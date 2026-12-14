"""Core model/export for Editor (no GUI).

V0.03: Editor split from Shorts (Shorts is separate, not built here).
Linked video+audio move horizontally together only -- changing the video
channel does not change the audio channel and vice versa. Overlapping
clips on a track are not allowed: a clip dropped/moved into an overlap
snaps to the end of the clip below it (adjacent, no overlap). Channels
have lock / visibility (video) / mute (audio). Timeline clips carry
name (separate from Sources), opacity, resize X/Y %, rotation, position
and audio gain dB; export applies all of them.
"""
from __future__ import annotations
import json, math, shutil, struct, subprocess, uuid
from dataclasses import dataclass, field, asdict, replace
from pathlib import Path

VIDEO_EXT={".mp4",".mkv",".mov",".webm",".avi",".m4v",".ts"}
IMAGE_EXT={".png",".jpg",".jpeg",".webp",".bmp",".gif"}
AUDIO_EXT={".mp3",".wav",".m4a",".aac",".ogg",".flac"}

def classify(path):
    e=Path(path).suffix.lower()
    return "video" if e in VIDEO_EXT else "image" if e in IMAGE_EXT else "audio" if e in AUDIO_EXT else None


CREATE_NO_WINDOW = 0x08000000

def hidden_subprocess_kwargs(platform_name=None):
    """Suppress black console windows on Windows for EVERY subprocess
    (ffmpeg/ffprobe thumbnails, posters, waveform, probe, export).
    Cat V0.05: many ffmpeg.exe console windows stacked up, making both
    builds impossible to run. Same helper as Orange Cat Nip/Remix."""
    name = platform_name if platform_name is not None else __import__("os").name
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

def find_tool(name):
    here=Path(__file__).resolve().parent
    for c in (here/"tools"/f"{name}.exe", here/"tools"/name):
        if c.is_file(): return str(c)
    return shutil.which(name) or name

def probe(path, ffprobe=None):
    ffprobe=ffprobe or find_tool("ffprobe")
    try:
        r=run_hidden([ffprobe,"-v","error","-show_entries",
          "stream=codec_type,width,height,r_frame_rate:format=duration",
          "-of","json",str(path)],capture_output=True,text=True,timeout=30)
        d=json.loads(r.stdout or "{}")
    except Exception:
        return {"duration":5.0,"has_audio":False,"has_video":classify(path)=="video","width":0,"height":0,"fps":30.0}
    dur=float(d.get("format",{}).get("duration") or 5.0)
    vs=[s for s in d.get("streams",[]) if s.get("codec_type")=="video"]
    au=any(s.get("codec_type")=="audio" for s in d.get("streams",[]))
    fps=30.0
    if vs:
        try:
            a,b=vs[0].get("r_frame_rate","30/1").split("/"); fps=float(a)/float(b or 1)
        except Exception: pass
    return {"duration":max(.1,dur),"has_audio":au,"has_video":bool(vs),
            "width":int(vs[0].get("width") or 0) if vs else 0,
            "height":int(vs[0].get("height") or 0) if vs else 0,"fps":fps or 30.0}

def waveform_peaks(path, buckets=600, ffmpeg=None):
    """Mono peak envelope (0..1 per bucket) for timeline waveform."""
    ffmpeg=ffmpeg or find_tool("ffmpeg")
    try:
        r=run_hidden([ffmpeg,"-v","error","-i",str(path),"-vn","-ac","1",
                          "-ar","8000","-f","s16le","-"],
                         capture_output=True,timeout=120)
        raw=r.stdout
    except Exception:
        return []
    n=len(raw)//2
    if not n: return []
    samples=struct.unpack(f"<{n}h",raw[:n*2])
    per=max(1,n//max(1,buckets)); peaks=[]
    for i in range(0,n,per):
        chunk=samples[i:i+per]
        peaks.append(max(abs(s) for s in chunk)/32768.0 if chunk else 0.0)
    return peaks

@dataclass
class Clip:
    path:str; kind:str; track:str; start:float=0.0; duration:float=5.0
    source_in:float=0.0; group:str=""; id:str=field(default_factory=lambda:uuid.uuid4().hex[:10])
    display_name:str=""          # timeline rename, separate from Sources
    opacity:float=100.0          # %
    scale_x:float=100.0          # resize X %
    scale_y:float=100.0          # resize Y %
    rotation:float=0.0           # degrees, clockwise
    pos_x:float=0.0              # offset from centre, project pixels
    pos_y:float=0.0
    gain_db:float=0.0            # audio dB +/-
    flip_h:bool=False; flip_v:bool=False
    source_duration:float=0.0  # full source length for trim handles (0=unknown)
    anchor_x:float=0.0; anchor_y:float=0.0  # pivot offset, fraction of layer size
    @property
    def end(self): return self.start+self.duration
    @property
    def name(self): return self.display_name or Path(self.path).name
    def reset_transform(self):
        self.opacity=self.scale_x=self.scale_y=100.0
        self.rotation=self.pos_x=self.pos_y=self.gain_db=0.0
        self.flip_h=self.flip_v=False; self.anchor_x=self.anchor_y=0.0

@dataclass
class Track:
    id:str; kind:str; height:int=52  # kind V/A; list order top->bottom
    locked:bool=False; visible:bool=True; muted:bool=False

class Project:
    def __init__(self,name="Editor",width=1920,height=1080):
        self.name=name; self.width=width; self.height=height; self.fps=30
        self.background="#000000"  # canvas backing colour (export)
        self.sources={"video":[],"image":[],"audio":[]}
        self.source_names={}     # path -> renamed display name in Sources
        self.tracks=[Track("V3","V"),Track("V2","V"),Track("V1","V"),
                     Track("A1","A"),Track("A2","A"),Track("A3","A")]
        self.clips=[]; self.playhead=0.0
    @property
    def duration(self): return max([c.end for c in self.clips],default=0.0)
    def track(self,tid):
        return next((t for t in self.tracks if t.id==tid),None)
    def add_source(self,path):
        k=classify(path)
        if k and str(path) not in self.sources[k]: self.sources[k].append(str(path))
        return k
    def source_display(self,path):
        return self.source_names.get(str(path)) or Path(path).name
    def rename_source(self,path,name):
        if name and name.strip() and name.strip()!=Path(path).name:
            self.source_names[str(path)]=name.strip()
        else:
            self.source_names.pop(str(path),None)
    def replace_source(self,old,new):
        """Replace footage: Sources entry + every timeline clip using it."""
        k=classify(new)
        if not k: return False
        old=str(old); new=str(new)
        for kind in self.sources:
            self.sources[kind]=[new if p==old else p for p in self.sources[kind]]
        if new not in self.sources[k]: self.sources[k].append(new)
        if old in self.source_names:
            self.source_names[new]=self.source_names.pop(old)
        for c in self.clips:
            if c.path==old: c.path=new
        return True
    def _new_track(self,kind,above=True):
        nums=[int(t.id[1:]) for t in self.tracks if t.kind==kind]
        t=Track(f"{kind}{max(nums,default=0)+1}",kind)
        if kind=="V": self.tracks.insert(0,t)
        else: self.tracks.append(t)
        return t
    def _free_track(self,kind,wanted=None):
        """Wanted track if usable (right kind, unlocked), else first
        unlocked track of that kind (V: lowest first), else a new one."""
        if wanted:
            t=self.track(wanted)
            if t and t.kind==kind and not t.locked: return t
        cands=[t for t in self.tracks if t.kind==kind and not t.locked]
        if cands:
            return cands[-1] if kind=="V" else cands[0]
        return self._new_track(kind)
    def _overlap_shift(self,members,starts):
        """Extra seconds to shift the whole group so no member overlaps
        another clip on its track (snap to end of the clip below)."""
        shift=0.0
        for _ in range(64):
            moved=False
            for c,s in zip(members,starts):
                s+=shift
                for o in self.clips:
                    if o in members or o.track!=c.track: continue
                    if s < o.end-1e-6 and o.start < s+c.duration-1e-6:
                        shift+=o.end-s; moved=True; break
                if moved: break
            if not moved: break
        return shift
    def add_clip(self,path,start=None,track_id=None,info=None):
        """Add media; video with audio creates linked V+A clips.
        Locked target channel: reroutes to a free channel (nothing can
        enter a locked channel). Overlap snaps adjacent after."""
        k=classify(path)
        if not k: return []
        self.add_source(path)
        info=info or probe(path)
        dur=5.0 if k=="image" else float(info["duration"])
        if start is None:
            start=max([c.end for c in self.clips if c.kind in ("video","image")],default=0.0)
        start=max(0.0,start)
        group=uuid.uuid4().hex[:10]; made=[]
        if k in ("video","image"):
            t=self._free_track("V",track_id)
            c=Clip(str(path),k,t.id,start,dur,0.0,group,source_duration=float(info.get("duration") or 0)); made.append(c)
            if k=="video" and info.get("has_audio"):
                a=self._free_track("A","A1")
                made.append(Clip(str(path),"audio",a.id,start,dur,0.0,group,source_duration=float(info.get("duration") or 0)))
        else:
            t=self._free_track("A",track_id)
            made.append(Clip(str(path),"audio",t.id,start,dur,0.0,group,source_duration=float(info.get("duration") or 0)))
        shift=self._overlap_shift(made,[c.start for c in made])
        for c in made: c.start+=shift
        self.clips.extend(made)
        return made
    def move_group(self,clip,new_start,new_track_id=None):
        """Linked horizontal movement only: the whole group shifts in
        time, but ONLY the dragged clip may change channel -- video
        channel change leaves audio channel unchanged and vice versa.
        Locked channels: clip on one cannot move; nothing enters one.
        Overlap snaps the group adjacent after the clip below."""
        src=self.track(clip.track)
        if src and src.locked: return False
        delta=max(0.0,new_start)-clip.start
        members=[c for c in self.clips if c.group==clip.group]
        if new_track_id and new_track_id!=clip.track:
            nt=self.track(new_track_id)
            if nt and nt.kind==src.kind and not nt.locked:
                clip.track=nt.id
        starts=[max(0.0,c.start+delta) for c in members]
        shift=self._overlap_shift(members,starts)
        for c,s in zip(members,starts): c.start=s+shift
        return True
    def split_at(self,time,group=None):
        """Razor/Add Edit: cut through linked pair. Right pieces get a
        NEW group, so the two resulting pairs move separately (Cat /
        Premiere). group=None cuts every track; else only that group."""
        made=[]; new_groups={}
        for c in list(self.clips):
            if group is not None and c.group!=group: continue
            tr=self.track(c.track)
            if tr and tr.locked: continue
            if c.start+0.05<time<c.end-0.05:
                if c.group not in new_groups:
                    new_groups[c.group]=uuid.uuid4().hex[:10]
                right=replace(c,id=uuid.uuid4().hex[:10],start=time,
                              duration=c.end-time,group=new_groups[c.group],
                              source_in=c.source_in+(time-c.start))
                c.duration=time-c.start; self.clips.append(right); made.append(right)
        return made
    def delete_group(self,clip):
        if any((self.track(c.track) and self.track(c.track).locked)
               for c in self.clips if c.group==clip.group):
            return False
        self.clips=[c for c in self.clips if c.group!=clip.group]
        return True
    def _shift_downstream(self,from_time,delta,exclude_groups=()):
        for c in self.clips:
            if c.group in exclude_groups: continue
            tr=self.track(c.track)
            if tr and tr.locked: continue
            if c.start>=from_time-1e-6:
                c.start=max(0.0,c.start+delta)
    def ripple_delete_group(self,clip):
        """Shift+Delete: remove group and close the gap (all tracks
        downstream pull left by the group duration)."""
        members=[c for c in self.clips if c.group==clip.group]
        if not members: return False
        if any((self.track(c.track) and self.track(c.track).locked) for c in members):
            return False
        start=min(c.start for c in members); dur=max(c.end for c in members)-start
        self.clips=[c for c in self.clips if c.group!=clip.group]
        self._shift_downstream(start+dur-1e-6,-dur)
        return True
    def trim_group(self,clip,edge,new_time,ripple=False):
        """Premiere edge trim of the linked pair.
        edge='start'|'end'. Normal trim leaves a gap; ripple shifts
        downstream clips so no gap. Limited by source handles and by
        neighbours on the same tracks (no overlap). Returns applied
        delta (seconds the edge moved) or 0."""
        members=[c for c in self.clips if c.group==clip.group]
        if not members: return 0.0
        if any((self.track(c.track) and self.track(c.track).locked) for c in members):
            return 0.0
        old_start=min(c.start for c in members); old_end=max(c.end for c in members)
        if edge=="start":
            delta=new_time-old_start
            # source handle: cannot go before source 0
            delta=max(delta,-min(c.source_in for c in members))
            # keep at least 0.05s
            delta=min(delta,min(c.duration for c in members)-0.05)
            if not ripple:
                # neighbour before on any member track
                for c in members:
                    for o in self.clips:
                        if o.group==clip.group or o.track!=c.track: continue
                        if o.end<=c.start+1e-6:
                            delta=max(delta,o.end-c.start)
            if abs(delta)<1e-9: return 0.0
            for c in members:
                c.source_in+=delta; c.duration-=delta
                if not ripple: c.start+=delta
            if ripple:
                self._shift_downstream(old_end-1e-6,-delta,(clip.group,))
            return delta
        else:
            delta=new_time-old_end
            # source handle: cannot extend past source end (if known)
            for c in members:
                if c.source_duration:
                    delta=min(delta,c.source_duration-(c.source_in+c.duration))
            delta=max(delta,-(min(c.duration for c in members)-0.05))
            if not ripple:
                for c in members:
                    for o in self.clips:
                        if o.group==clip.group or o.track!=c.track: continue
                        if o.start>=c.end-1e-6:
                            delta=min(delta,o.start-c.end)
            if abs(delta)<1e-9: return 0.0
            for c in members:
                c.duration+=delta
            if ripple:
                self._shift_downstream(old_end-1e-6,delta,(clip.group,))
            return delta
    def ripple_trim_to_playhead(self,clip,side,playhead):
        """Q (side='start') / W (side='end') ripple trim to playhead."""
        if side=="start" and clip.start<playhead<clip.end:
            return self.trim_group(clip,"start",playhead,ripple=True)
        if side=="end" and clip.start<playhead<clip.end:
            return self.trim_group(clip,"end",playhead,ripple=True)
        return 0.0
    def visuals_at(self,time):
        """Visible visual clips at time, bottom track first (compositing:
        upper channel drawn on top)."""
        order={t.id:i for i,t in enumerate(self.tracks)}
        cand=[c for c in self.clips if c.kind in ("video","image")
              and c.start<=time<c.end
              and not (self.track(c.track) and not self.track(c.track).visible)]
        return sorted(cand,key=lambda c:-order.get(c.track,0))
    def set_canvas(self,width,height):
        self.width=int(width); self.height=int(height)
    def duplicate_group(self,clip,at=None):
        if at is None: at=clip.end
        delta=max(0.0,at)-clip.start; g=uuid.uuid4().hex[:10]; out=[]
        for c in [x for x in self.clips if x.group==clip.group]:
            tr=self.track(c.track)
            if tr and tr.locked: continue
            out.append(replace(c,id=uuid.uuid4().hex[:10],group=g,
                               start=c.start+delta))
        if out:
            shift=self._overlap_shift(out,[c.start for c in out])
            for c in out: c.start+=shift
            self.clips.extend(out)
        return out
    def top_visual_at(self,time):
        cand=[]
        for c in self.clips:
            if c.kind not in ("video","image") or not (c.start<=time<c.end):
                continue
            tr=self.track(c.track)
            if tr and not tr.visible: continue
            cand.append(c)
        if not cand: return None
        order={t.id:i for i,t in enumerate(self.tracks)}
        return min(cand,key=lambda c:order.get(c.track,99))
    def to_dict(self):
        return {"name":self.name,"width":self.width,"height":self.height,"fps":self.fps,
                "background":self.background,
                "sources":self.sources,"source_names":self.source_names,
                "tracks":[asdict(t) for t in self.tracks],
                "clips":[asdict(c) for c in self.clips],"playhead":self.playhead}
    @classmethod
    def from_dict(cls,d):
        p=cls(d.get("name","Editor"),d.get("width",1920),d.get("height",1080))
        p.fps=d.get("fps",30); p.background=d.get("background","#000000")
        p.sources=d.get("sources",p.sources)
        p.source_names=d.get("source_names",{})
        tkeys=set(Track.__dataclass_fields__); ckeys=set(Clip.__dataclass_fields__)
        p.tracks=[Track(**{k:v for k,v in t.items() if k in tkeys})
                  for t in d.get("tracks",[])] or p.tracks
        p.clips=[Clip(**{k:v for k,v in c.items() if k in ckeys})
                 for c in d.get("clips",[])]
        p.playhead=d.get("playhead",0.0)
        return p
    def save(self,path): Path(path).write_text(json.dumps(self.to_dict(),indent=2),encoding="utf-8")
    @classmethod
    def load(cls,path): return cls.from_dict(json.loads(Path(path).read_text(encoding="utf-8")))

def _even(v): return max(2,int(round(v/2.0))*2)

def export_project(project,out_path,ffmpeg=None,crf=17,progress=None,
                   thumbnail_text="",thumbnail_seconds=0.0):
    """Render timeline: upper video tracks overlay lower (hidden channels
    skipped, muted audio skipped); opacity/resize/rotation/position and
    audio gain dB applied, matching the preview transform."""
    ffmpeg=ffmpeg or find_tool("ffmpeg")
    if not project.clips: raise ValueError("Timeline is empty")
    dur=max(project.duration,0.1); W,H,fps=project.width,project.height,project.fps
    order={t.id:i for i,t in enumerate(project.tracks)}
    def visible(c):
        tr=project.track(c.track); return not tr or tr.visible
    def audible(c):
        tr=project.track(c.track); return not tr or not tr.muted
    visuals=sorted([c for c in project.clips
                    if c.kind in ("video","image") and visible(c)],
                   key=lambda c:-order.get(c.track,0))  # bottom first
    audios=[c for c in project.clips if c.kind=="audio" and audible(c)]
    bg=(getattr(project,"background","#000000") or "#000000").lstrip("#")
    if len(bg)!=6 or any(ch not in "0123456789abcdefABCDEF" for ch in bg):
        bg="000000"
    cmd=[ffmpeg,"-y","-nostdin","-f","lavfi","-i",
         f"color=c=0x{bg}:s={W}x{H}:r={fps}:d={dur:.3f}"]
    filters=[]; labels=[]
    for c in visuals:
        if c.kind=="image": cmd+=["-loop","1","-t",f"{c.duration:.3f}","-i",c.path]
        else: cmd+=["-ss",f"{c.source_in:.3f}","-t",f"{c.duration:.3f}","-i",c.path]
    audio_input_start=1+len(visuals)
    for c in audios:
        cmd+=["-ss",f"{c.source_in:.3f}","-t",f"{c.duration:.3f}","-i",c.path]
    cur="[0:v]"
    for i,c in enumerate(visuals):
        lab=f"[v{i}]"; out=f"[o{i}]"
        info=probe(c.path)
        sw,sh=info["width"] or W,info["height"] or H
        fit=min(W/sw,H/sh)                      # fit inside frame at 100%
        tw=_even(sw*fit*max(c.scale_x,1)/100.0)
        th=_even(sh*fit*max(c.scale_y,1)/100.0)
        chain=[f"scale={tw}:{th}","setsar=1",f"fps={fps}","format=rgba"]
        if c.flip_h: chain.append("hflip")
        if c.flip_v: chain.append("vflip")
        if c.opacity<99.5:
            chain.append(f"colorchannelmixer=aa={max(c.opacity,0)/100.0:.3f}")
        if abs(c.rotation)>0.01:
            rad=math.radians(c.rotation)
            chain.append(f"rotate={rad:.6f}:ow=rotw({rad:.6f}):oh=roth({rad:.6f}):c=none")
        chain.append(f"setpts=PTS-STARTPTS+{c.start:.3f}/TB")
        filters.append(f"[{i+1}:v]"+",".join(chain)+lab)
        filters.append(
            f"{cur}{lab}overlay=x='(W-w)/2+{c.pos_x:.1f}':y='(H-h)/2+{c.pos_y:.1f}'"
            f":enable='between(t,{c.start:.3f},{c.end:.3f})'{out}")
        cur=out
    if thumbnail_text and thumbnail_seconds>0:
        txt=thumbnail_text.replace("\\","\\\\").replace(":","\\:").replace("'","\\'")
        filters.append(f"{cur}drawtext=text='{txt}':fontsize={max(36,W//12)}:fontcolor=white:"
                       f"borderw=6:bordercolor=black:x=(w-text_w)/2:y=h*0.18:"
                       f"enable='lt(t,{thumbnail_seconds:.3f})'[vout]")
        cur="[vout]"
    audio_labels=[]
    for j,c in enumerate(audios):
        lab=f"[a{j}]"
        ms=int(c.start*1000)
        gain=f",volume={c.gain_db:.2f}dB" if abs(c.gain_db)>0.01 else ""
        filters.append(f"[{audio_input_start+j}:a]aresample=48000{gain},adelay={ms}|{ms}{lab}")
        audio_labels.append(lab)
    if audio_labels:
        filters.append("".join(audio_labels)+
                       f"amix=inputs={len(audio_labels)}:duration=first:dropout_transition=0[aout]")
    if not filters:
        filters.append("[0:v]null[vout]"); cur="[vout]"
    cmd+=["-filter_complex",";".join(filters),"-map",cur]
    if audio_labels: cmd+=["-map","[aout]","-c:a","aac","-b:a","192k"]
    cmd+=["-t",f"{dur:.3f}","-c:v","libx264","-crf",str(crf),"-preset","veryfast",
          "-pix_fmt","yuv420p","-r",str(fps),"-movflags","+faststart",str(out_path)]
    r=run_hidden(cmd,capture_output=True,text=True)
    if r.returncode!=0:
        raise RuntimeError((r.stderr or "ffmpeg failed")[-2000:])
    return Path(out_path)
