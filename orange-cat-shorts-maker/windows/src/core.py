"""Orange Cat Shorts (Windows) - pure logic, no Qt. Testable headless."""
from __future__ import annotations
import copy, json, os, re, subprocess, sys
from dataclasses import dataclass, field, asdict
from pathlib import Path

VERSION = "0.03Stable"
VIDEO_EXTS = {".mp4",".mkv",".mov",".webm",".avi",".m4v",".wmv",".flv",".ts",".mts",".m2ts",".mpg",".mpeg",".3gp",".ogv",".vob",".asf",".rmvb",".divx"}

def is_video(p): return Path(p).suffix.lower() in VIDEO_EXTS

def human_size(n):
    for u in ("B","KB","MB","GB"):
        if n < 1024: return f"{n:.0f} {u}" if u=="B" else f"{n:.1f} {u}"
        n/=1024
    return f"{n:.1f} TB"

def fmt_time(s):
    s=max(0,float(s)); m,sec=divmod(s,60); h,m=divmod(int(m),60)
    return f"{h}:{m:02d}:{sec:05.2f}" if h else f"{m}:{sec:05.2f}"

def sort_entries(entries, mode="date", reverse=True):
    """entries: list of Path. mode date|name|size"""
    def key(p):
        try: st=Path(p).stat()
        except OSError: st=None
        if mode=="name": return Path(p).name.lower()
        if mode=="size": return st.st_size if st else 0
        return st.st_mtime if st else 0
    # name ascending by default sense handled by caller reverse flag
    return sorted(entries, key=key, reverse=reverse)

def unique_output(out_dir, stem, ext=".mp4"):
    """Never overwrite: name.mp4, name 01.mp4, name 02.mp4 ..."""
    out_dir=Path(out_dir); cand=out_dir/f"{stem}{ext}"
    if not cand.exists(): return cand
    for i in range(1,10000):
        cand=out_dir/f"{stem} {i:02d}{ext}"
        if not cand.exists(): return cand
    raise RuntimeError("too many outputs")

class UndoStack:
    """10 steps, per-screen (reset on screen change)."""
    def __init__(self, limit=10): self.limit=limit; self.stack=[]; self.redo_stack=[]
    def push(self, state):
        self.stack.append(copy.deepcopy(state))
        if len(self.stack)>self.limit: self.stack.pop(0)
        self.redo_stack.clear()
    def undo(self, current):
        if not self.stack: return None
        self.redo_stack.append(copy.deepcopy(current))
        return self.stack.pop()
    def redo(self, current):
        if not self.redo_stack: return None
        self.stack.append(copy.deepcopy(current))
        return self.redo_stack.pop()
    def reset(self): self.stack.clear(); self.redo_stack.clear()

@dataclass
class Layer:
    kind: str = "text"          # text|image|solid|base
    name: str = "Layer"
    x: float = 0.1; y: float = 0.1; w: float = 0.4; h: float = 0.2  # fractions of canvas
    text: str = ""; font: str = "Segoe UI"; font_size: float = 0.08  # fraction of height
    color: str = "#FFFFFF"; bold: bool = True; italic: bool = False
    shape: str = "rectangle"    # rectangle|circle|arrow|curve_left|curve_right
    image_path: str = ""        # for image layers (copied into template dir on save)
    opacity: float = 1.0
    outline_color: str = "#000000"; outline_width: float = 0.0   # px at 1080p scale ref
    glow_color: str = "#FF7900"; glow_width: float = 0.0
    shadow: bool = False
    visible: bool = True
    def to_dict(self): return asdict(self)
    @staticmethod
    def from_dict(d):
        known={f for f in Layer.__dataclass_fields__}
        return Layer(**{k:v for k,v in d.items() if k in known})

@dataclass
class Job:
    path: str
    trim_start: float = 0.0
    trim_end: float = 0.0       # 0 = full duration (resolved at trim screen)
    duration: float = 0.0
    width: int = 0; height: int = 0; fps: float = 30.0
    skipped: bool = False       # skipped frame pick -> trim only
    frame_time: float = 0.0     # absolute seconds in source
    layers: list = field(default_factory=list)  # list[Layer], base first when set
    thumb_png: str = ""         # rendered composite png path (temp)
    def effective_end(self): return self.trim_end if self.trim_end>self.trim_start else self.duration
    def clamp_frame(self):
        lo,hi=self.trim_start,self.effective_end()
        self.frame_time=min(max(self.frame_time,lo),max(lo,hi-0.001)) if hi>lo else lo
        return self.frame_time

class Queue:
    def __init__(self): self.jobs=[]
    def add(self, paths):
        added=[]
        for p in paths:
            if is_video(p):
                j=Job(str(p)); self.jobs.append(j); added.append(j)
        return added
    def remove(self, idx):
        if 0<=idx<len(self.jobs): return self.jobs.pop(idx)
    def move(self, src, dst):
        """Drag reorder over multiple rows."""
        if src==dst or not(0<=src<len(self.jobs)): return False
        dst=max(0,min(dst,len(self.jobs)-1))
        self.jobs.insert(dst,self.jobs.pop(src)); return True
    def snapshot(self): return [j.path for j in self.jobs]
    def restore_order(self, paths):
        by={j.path:j for j in self.jobs}
        self.jobs=[by[p] for p in paths if p in by]

# ---------------- templates ----------------
class TemplateStore:
    """Templates in a folder: <name>.json (+ copied images). Save-as only, never overwrite."""
    def __init__(self, folder):
        self.folder=Path(folder); self.folder.mkdir(parents=True,exist_ok=True)
        self.order_file=self.folder/"_order.json"
    def names(self):
        names=[p.stem for p in self.folder.glob("*.json") if p.name!="_order.json"]
        try: order=json.loads(self.order_file.read_text(encoding="utf-8"))
        except Exception: order=[]
        ordered=[n for n in order if n in names]+[n for n in sorted(names) if n not in order]
        return ordered
    def _save_order(self, names): self.order_file.write_text(json.dumps(names),encoding="utf-8")
    def unique_name(self, name):
        name=re.sub(r'[\\/:*?"<>|]','_',name).strip() or "Template"
        if name not in self.names(): return name
        for i in range(1,10000):
            cand=f"{name} {i:02d}"
            if cand not in self.names(): return cand
    def save(self, name, layers, copy_images_from=None):
        """Always save-as: returns actual name used (suffixed if taken). Base layer excluded."""
        actual=self.unique_name(name)
        out=[]
        for lay in layers:
            if lay.kind=="base": continue
            d=lay.to_dict()
            if lay.kind=="image" and lay.image_path and Path(lay.image_path).is_file():
                dest=self.folder/f"{actual}__{Path(lay.image_path).name}"
                if Path(lay.image_path).resolve()!=dest.resolve() if dest.exists() else True:
                    import shutil; shutil.copy2(lay.image_path,dest)
                d["image_path"]=dest.name
            out.append(d)
        (self.folder/f"{actual}.json").write_text(json.dumps({"name":actual,"layers":out},indent=1),encoding="utf-8")
        self._save_order(self.names())
        return actual
    def load(self, name):
        data=json.loads((self.folder/f"{name}.json").read_text(encoding="utf-8"))
        layers=[]
        for d in data.get("layers",[]):
            lay=Layer.from_dict(d)
            if lay.kind=="image" and lay.image_path and not Path(lay.image_path).is_absolute():
                lay.image_path=str(self.folder/lay.image_path)
            layers.append(lay)
        return layers
    def delete(self, name):
        p=self.folder/f"{name}.json"
        if p.exists(): p.unlink()
        for img in self.folder.glob(f"{name}__*"): img.unlink()
        self._save_order([n for n in self.names() if n!=name])
    def rename(self, old, new):
        if old==new: return old
        actual=self.unique_name(new)
        (self.folder/f"{old}.json").rename(self.folder/f"{actual}.json")
        # fix image refs
        data=json.loads((self.folder/f"{actual}.json").read_text(encoding="utf-8"))
        data["name"]=actual
        for d in data.get("layers",[]):
            ip=d.get("image_path","")
            if ip.startswith(old+"__"):
                newimg=actual+"__"+ip[len(old)+2:]
                src=self.folder/ip
                if src.exists(): src.rename(self.folder/newimg)
                d["image_path"]=newimg
        (self.folder/f"{actual}.json").write_text(json.dumps(data,indent=1),encoding="utf-8")
        self._save_order([actual if n==old else n for n in self.names()])
        return actual
    def reorder(self, names): self._save_order(list(names))
    def sort(self, mode):
        names=self.names()
        if mode=="az": names=sorted(names,key=str.lower)
        elif mode=="newest": names=sorted(names,key=lambda n:(self.folder/f"{n}.json").stat().st_mtime,reverse=True)
        self._save_order(names); return names

# ---------------- ffmpeg ----------------
def find_tool(name, app_dir=None):
    """Bundled tools/ first, then PATH."""
    cands=[]
    if app_dir: cands += [Path(app_dir)/"tools"/(name+".exe"), Path(app_dir)/"tools"/name]
    cands += [Path(__file__).resolve().parent/"tools"/(name+".exe"),
              Path(__file__).resolve().parent.parent/"tools"/(name+".exe")]
    for c in cands:
        if c.is_file(): return str(c)
    import shutil; return shutil.which(name) or name

def probe(path, ffprobe="ffprobe"):
    cmd=[ffprobe,"-v","error","-select_streams","v:0","-show_entries",
         "stream=width,height,r_frame_rate,avg_frame_rate,duration","-show_entries","format=duration",
         "-of","json",str(path)]
    out=subprocess.run(cmd,capture_output=True,text=True,timeout=30)
    data=json.loads(out.stdout or "{}")
    st=(data.get("streams") or [{}])[0]
    def fps(s):
        try:
            a,b=s.split("/"); return float(a)/float(b) if float(b) else 30.0
        except Exception: return 30.0
    dur=float(st.get("duration") or (data.get("format") or {}).get("duration") or 0)
    return {"width":int(st.get("width") or 0),"height":int(st.get("height") or 0),
            "fps":fps(st.get("avg_frame_rate") or st.get("r_frame_rate") or "30/1") or 30.0,
            "duration":dur}

def has_audio(path, ffprobe="ffprobe"):
    out=subprocess.run([ffprobe,"-v","error","-select_streams","a","-show_entries","stream=index",
                        "-of","csv=p=0",str(path)],capture_output=True,text=True,timeout=30)
    return bool(out.stdout.strip())

def extract_frame_cmd(ffmpeg, src, t, dest, width=640):
    return [ffmpeg,"-y","-ss",f"{max(0,t):.3f}","-i",str(src),"-frames:v","1",
            "-vf",f"scale={width}:-2",str(dest)]

def waveform_peaks(ffmpeg, src, buckets=600, timeout=120):
    """Decode mono 8kHz s16le, return list of peak amplitudes 0..1 (empty if no audio)."""
    cmd=[ffmpeg,"-v","error","-i",str(src),"-map","0:a:0","-ac","1","-ar","8000","-f","s16le","-"]
    try:
        raw=subprocess.run(cmd,capture_output=True,timeout=timeout).stdout
    except Exception:
        return []
    import array
    a=array.array("h"); a.frombytes(raw[:len(raw)//2*2])
    if not a: return []
    per=max(1,len(a)//buckets); peaks=[]
    for i in range(0,len(a),per):
        chunk=a[i:i+per]
        peaks.append(max(abs(x) for x in chunk)/32768.0 if chunk else 0)
        if len(peaks)>=buckets: break
    return peaks

def render_cmd(ffmpeg, job, dest, thumb_png=None, has_audio_flag=True):
    """Trim; if thumb_png, composite is exactly the first frame (1 frame at source fps),
    then trimmed video; audio delayed by one frame. Skipped/no-thumb = trim only.
    Re-encodes (libx264/aac) so first-frame splice is frame-accurate; even dims forced."""
    start=job.trim_start; dur=max(0.04, job.effective_end()-start)
    fps=job.fps or 30.0
    if thumb_png and not job.skipped:
        # inputs: 0=thumb image (1 frame), 1=source trimmed
        fc=(f"[0:v]scale=trunc(iw/2)*2:trunc(ih/2)*2,fps={fps:.3f},trim=end_frame=1,setpts=PTS-STARTPTS[thumb];"
            f"[1:v]scale=trunc(iw/2)*2:trunc(ih/2)*2,fps={fps:.3f},setpts=PTS-STARTPTS[vid];"
            f"[thumb][vid]concat=n=2:v=1:a=0[vout]")
        cmd=[ffmpeg,"-y","-loop","1","-i",str(thumb_png),
             "-ss",f"{start:.3f}","-t",f"{dur:.3f}","-i",str(job.path),
             "-filter_complex",fc,"-map","[vout]"]
        if has_audio_flag:
            delay_ms=int(round(1000.0/fps))
            cmd+=["-map","1:a:0?","-af",f"adelay={delay_ms}:all=1","-c:a","aac","-b:a","192k"]
        cmd+=["-c:v","libx264","-preset","veryfast","-crf","17","-pix_fmt","yuv420p",
              "-movflags","+faststart",str(dest)]
        return cmd
    cmd=[ffmpeg,"-y","-ss",f"{start:.3f}","-t",f"{dur:.3f}","-i",str(job.path),
         "-vf","scale=trunc(iw/2)*2:trunc(ih/2)*2","-c:v","libx264","-preset","veryfast",
         "-crf","17","-pix_fmt","yuv420p"]
    if has_audio_flag: cmd+=["-map","0:v:0","-map","0:a:0?","-c:a","aac","-b:a","192k"]
    cmd+=["-movflags","+faststart",str(dest)]
    return cmd

def app_data_dir(app_dir=None):
    """Portable: settings/templates beside exe if writable, else %APPDATA%/Documents fallback."""
    base=Path(app_dir) if app_dir else Path(__file__).resolve().parent
    data=base/"data"
    try:
        data.mkdir(parents=True,exist_ok=True)
        t=data/".writetest"; t.write_text("x"); t.unlink()
        return data
    except OSError:
        fb=Path(os.environ.get("APPDATA") or Path.home())/"Orange Cat Shorts"
        fb.mkdir(parents=True,exist_ok=True); return fb

def default_output_dir():
    for cand in (Path.home()/"Videos"/"Orange Cat Shorts", Path.home()/"Documents"/"Orange Cat Shorts"):
        try:
            cand.mkdir(parents=True,exist_ok=True); return cand
        except OSError: continue
    return Path.home()
