package com.orangecat.pngvlogging;

import android.app.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.zip.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;

// Orange Cat Shorts 0.03Stable (Thumbnail Maker editor reused)
public class MainActivity extends Activity {
    static final int ORANGE=Color.rgb(255,121,0), DARK=Color.rgb(23,16,46),
        GREY=Color.rgb(58,58,64), LGREY=Color.rgb(210,210,215),
        PANEL=Color.rgb(38,38,44), ROW=Color.rgb(70,70,78), ROWSEL=Color.rgb(90,90,100);
    static final String DCIM="DCIM/Orange Cat PNGVlogging";
    static final int REQ_IMAGE=1, REQ_REPLACE=2, REQ_VIDEO=3, REQ_WINDOW_IMG=4,
        REQ_GALLERY_MULTI=5, REQ_PERMS=6, REQ_FONT=7, REQ_IMPORT=8, REQ_DRIFT_OPEN=9, REQ_DRIFT_EXPORT=10;
    static final int[] PRESET_COLORS={Color.BLACK,Color.WHITE,Color.rgb(255,121,0),
        Color.RED,Color.YELLOW,Color.GREEN,Color.CYAN,Color.BLUE,Color.MAGENTA,
        Color.rgb(255,105,180),Color.rgb(128,0,255),Color.GRAY};

    SharedPreferences prefs;
    FrameLayout root;
    String screen="menu";
    final Handler ui=new Handler(Looper.getMainLooper());

    static class Effect {
        boolean on=false; float thickness=12; int color=Color.BLACK; float opacity=1f;
        float dist=18; // drop shadow distance (px below image)
        JSONObject toJson(){ JSONObject o=new JSONObject();
            try{ o.put("on",on); o.put("t",thickness); o.put("c",color);
                o.put("o",opacity); o.put("d",dist); }catch(Exception e){}
            return o; }
        static Effect fromJson(JSONObject o,int defColor){
            Effect e=new Effect(); e.color=defColor;
            if(o!=null){ e.on=o.optBoolean("on"); e.thickness=(float)o.optDouble("t",12);
                e.color=o.optInt("c",defColor); e.opacity=(float)o.optDouble("o",1);
                e.dist=(float)o.optDouble("d",18); }
            return e; }
        Effect copy(){ return fromJson(toJson(),color); }
    }
    // One image's effect set. Draw order (bottom to top): drop shadow
    // (below the image), outer glow (all around, above shadow), 2nd
    // outline, outline, then the image itself.
    static class Fx {
        Effect glow=Effect.fromJson(null,ORANGE), outline=Effect.fromJson(null,Color.BLACK),
               outline2=Effect.fromJson(null,Color.WHITE), shadow=Effect.fromJson(null,Color.BLACK);
        Fx(){ shadow.thickness=24; }
        JSONObject toJson(){ JSONObject o=new JSONObject();
            try{ o.put("glow",glow.toJson()); o.put("outline",outline.toJson());
                o.put("outline2",outline2.toJson()); o.put("shadow",shadow.toJson());
            }catch(Exception e){}
            return o; }
        static Fx fromJson(JSONObject o){
            Fx f=new Fx(); if(o==null) return f;
            f.glow=Effect.fromJson(o.optJSONObject("glow"),ORANGE);
            f.outline=Effect.fromJson(o.optJSONObject("outline"),Color.BLACK);
            f.outline2=Effect.fromJson(o.optJSONObject("outline2"),Color.WHITE);
            f.shadow=Effect.fromJson(o.optJSONObject("shadow"),Color.BLACK);
            return f; }
        Fx copy(){ return fromJson(toJson()); }
    }
    static class Inner {
        String name="", uri="";
        float cx=.5f, cy=.5f, w=1f, h=1f, rotation=0, opacity=1f, aspect=.5625f;
        boolean visible=true;
        Fx fx=new Fx();
        Bitmap bmp;
    }
    static class Layer {
        String type="image"; // image window gallery text solid
        // text layer
        String text="Your Text"; String font="Default";
        int textColor=Color.WHITE; float textSize=140;
        boolean bold=true, italic=false; int align=1; // 0 left 1 centre 2 right
        // solid layer
        String shape="rectangle"; int solidColor=Color.RED;
        Bitmap renderCache; String renderKey="";
        String name="", uri="";
        float cx=.5f, cy=.5f, w=.5f, h=.5f, rotation=0, opacity=1f, aspect=.5625f;
        boolean fixed=false;
        boolean visible=true;
        Fx fx=new Fx();
        ArrayList<Inner> inners=new ArrayList<>(); int innerSel=-1;
        ArrayList<String> gallery=new ArrayList<>(); int galleryChosen=-1;
        ArrayList<Boolean> galleryVisible=new ArrayList<>();
        ArrayList<String> galleryNames=new ArrayList<>();
        ArrayList<Fx> galleryFx=new ArrayList<>(); // per gallery image effects
        View view; Bitmap bmp;
    }
    ArrayList<Layer> layers=new ArrayList<>(); // 0 topmost
    Layer selected, transform, replaceTarget, pickTarget;
    int transformInner=-1;
    FrameLayout canvas, canvasWrap; LinearLayout layerList, propsInner;
    LinearLayout editorLeft; ScrollView propsScroll; View splitDivider;
    Layer lastPropsLayer;
    float editorSplit=.72f; boolean gallerySortMode=false, windowSortMode=false;
    TransformOverlay overlay;
    int projectIndex=-1, canvasW=1920, canvasH=1080;
    String projectName="Thumbnail"; boolean dirty=false;
    // video snap
    Uri videoUri; VideoView videoView; SeekBar scrub; TextView timeLabel;
    boolean videoPlaying=false, scrubbing=false; Runnable videoTick;

    protected void onCreate(Bundle b){
        super.onCreate(b);
        prefs=getSharedPreferences("pngvlogging",MODE_PRIVATE);
        root=new FrameLayout(this); setContentView(root);
        showShortsHome();
    }
    public void onBackPressed(){
        if(screen.equals("editor")&&shortsMode) editorBackToFrame();
        else if(screen.equals("editor")) editorBack();
        else if(screen.equals("video")) showEditor();
        else if(screen.equals("explorer")){
            if(!sPath.isEmpty()){ sPath=""; refreshExplorer(); }
            else showShortsHome();
        }
        else if(screen.equals("queue")) showExplorer();
        else if(screen.equals("trim")){ saveTrimToItem(); showQueue(); }
        else if(screen.equals("frame")){ stopFrameVideo(); showTrim(); }
        else if(screen.equals("final")) showQueue();
        else if(screen.equals("drift")) showShortsHome();
        else if(screen.equals("projects")) showShortsHome();
        else if(screen.equals("thumbpick")) showDriftEditor();
        else if(screen.equals("completed")) showDriftEditor();
        else super.onBackPressed();
    }
    int dp(float v){ return (int)(v*getResources().getDisplayMetrics().density); }
    TextView tv(String s,float sz,int col,boolean bold){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(sz); t.setTextColor(col);
        if(bold) t.setTypeface(Typeface.DEFAULT_BOLD); return t;
    }
    GradientDrawable roundBg(int color,float r){
        GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(r)); return d;
    }
    GradientDrawable roundStroke(int color,int stroke,float r){
        GradientDrawable d=roundBg(color,r); d.setStroke(dp(2),stroke); return d;
    }
    Button btn(String s,View.OnClickListener l){
        Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setTextSize(17);
        b.setTextColor(Color.WHITE); b.setBackground(roundBg(ORANGE,18));
        b.setPadding(dp(18),dp(12),dp(18),dp(12)); b.setOnClickListener(l); return b;
    }
    Button smallBtn(String s,View.OnClickListener l){
        Button b=btn(s,l); b.setTextSize(14); b.setPadding(dp(10),dp(6),dp(10),dp(6)); return b;
    }
    LinearLayout col(){ LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row(){ LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); return l; }
    LinearLayout.LayoutParams lp(int w,int h,float wt){ return new LinearLayout.LayoutParams(w,h,wt); }
    void toast(String s){ Toast.makeText(this,s,Toast.LENGTH_SHORT).show(); }
    void confirm(String title,String msg,Runnable yes){
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton("Yes",(d,w)->yes.run()).setNegativeButton("No",null).show();
    }
    // ---- visible ghost drag (Google Drive style, 0.04) ----
    // Lifted semi-transparent snapshot of the row follows the finger, the
    // original row stays behind as an orange placeholder, and siblings
    // slide to open the gap at the drop index.
    ImageView ghostView; float ghostDownRawX,ghostDownRawY,ghostSavedAlpha=1f;
    android.graphics.drawable.Drawable ghostSavedBg;
    void startGhost(View row,float rawX,float rawY){
        endGhost(null);
        if(row==null||row.getWidth()<=0||row.getHeight()<=0||root==null) return;
        try{
            Bitmap b=Bitmap.createBitmap(row.getWidth(),row.getHeight(),
                Bitmap.Config.ARGB_8888);
            row.draw(new Canvas(b));
            ImageView g=new ImageView(this); g.setImageBitmap(b);
            g.setAlpha(.85f); g.setElevation(dp(12));
            g.setScaleX(1.02f); g.setScaleY(1.02f);
            g.setClickable(false); g.setFocusable(false);
            int[] rl=new int[2],rr=new int[2];
            row.getLocationOnScreen(rl); root.getLocationOnScreen(rr);
            FrameLayout.LayoutParams gp=new FrameLayout.LayoutParams(
                row.getWidth(),row.getHeight());
            gp.leftMargin=rl[0]-rr[0]; gp.topMargin=rl[1]-rr[1];
            root.addView(g,gp); ghostView=g;
            ghostDownRawX=rawX; ghostDownRawY=rawY;
            ghostSavedBg=row.getBackground(); ghostSavedAlpha=row.getAlpha();
            GradientDrawable ph=new GradientDrawable();
            ph.setColor(Color.argb(45,255,121,0)); ph.setCornerRadius(dp(14));
            ph.setStroke(dp(2),ORANGE);
            row.setBackground(ph); row.setAlpha(.45f);
            android.view.ViewParent par=row.getParent();
            while(par!=null){ par.requestDisallowInterceptTouchEvent(true);
                par=par.getParent(); }
        }catch(Exception ignored){ ghostView=null; }
    }
    void moveGhost(float rawX,float rawY){
        if(ghostView==null) return;
        ghostView.setTranslationX(rawX-ghostDownRawX);
        ghostView.setTranslationY(rawY-ghostDownRawY);
    }
    void endGhost(View row){
        if(ghostView!=null){
            if(ghostView.getParent()!=null)
                ((ViewGroup)ghostView.getParent()).removeView(ghostView);
            ghostView=null;
        }
        if(row!=null){
            if(ghostSavedBg!=null) row.setBackground(ghostSavedBg);
            row.setAlpha(ghostSavedAlpha); clearGhostShifts(row);
        }
        ghostSavedBg=null;
    }
    void shiftGhostSiblings(View row,int from,int to,int rowH){
        if(row==null||!(row.getParent() instanceof ViewGroup)) return;
        ViewGroup parent=(ViewGroup)row.getParent();
        int offset=parent.indexOfChild(row)-from;
        for(int i=0;i<parent.getChildCount();i++){
            View c=parent.getChildAt(i); if(c==row) continue;
            int li=i-offset; float ty=0;
            if(from<to&&li>from&&li<=to) ty=-rowH;
            else if(to<from&&li>=to&&li<from) ty=rowH;
            c.animate().translationY(ty).setDuration(150).start();
        }
    }
    void clearGhostShifts(View row){
        if(row==null||!(row.getParent() instanceof ViewGroup)) return;
        ViewGroup parent=(ViewGroup)row.getParent();
        for(int i=0;i<parent.getChildCount();i++){
            View c=parent.getChildAt(i);
            c.animate().cancel(); c.setTranslationY(0);
        }
    }
    CheckBox check(String label,boolean on,java.util.function.Consumer<Boolean> fn){
        CheckBox c=new CheckBox(this); c.setText(label); c.setTextColor(Color.WHITE); c.setChecked(on);
        c.setOnCheckedChangeListener((v,checked)->fn.accept(checked)); return c;
    }
    interface SeekFn{ void apply(int v); }
    SeekBar.OnSeekBarChangeListener seek(SeekFn f){
        return new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int v,boolean u){ if(u)f.apply(v); }
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
        };
    }
    EditText dialogField(LinearLayout parent,String hint,String val){
        parent.addView(tv(hint,13,Color.DKGRAY,false));
        EditText e=new EditText(this); e.setText(val); e.setSingleLine(true); parent.addView(e); return e;
    }
    void markDirty(){ dirty=true; editorMarkDirtyHook(); }

    // ---------- project store ----------
    JSONArray projects(){
        try{ return new JSONArray(prefs.getString("projects","[]")); }
        catch(Exception e){ return new JSONArray(); }
    }
    void saveProjects(JSONArray a){ prefs.edit().putString("projects",a.toString()).apply(); }
    JSONObject layerToJson(Layer l){
        JSONObject o=new JSONObject();
        try{
            o.put("type",l.type); o.put("name",l.name); o.put("uri",l.uri);
            o.put("cx",l.cx); o.put("cy",l.cy); o.put("w",l.w); o.put("h",l.h);
            o.put("rotation",l.rotation); o.put("opacity",l.opacity); o.put("aspect",l.aspect);
            o.put("fixed",l.fixed); o.put("visible",l.visible);
            o.put("text",l.text); o.put("font",l.font);
            o.put("textColor",l.textColor); o.put("textSize",l.textSize);
            o.put("bold",l.bold); o.put("italic",l.italic); o.put("align",l.align);
            o.put("shape",l.shape); o.put("solidColor",l.solidColor);
            o.put("glow",l.fx.glow.toJson()); o.put("outline",l.fx.outline.toJson());
            o.put("outline2",l.fx.outline2.toJson()); o.put("shadow",l.fx.shadow.toJson());
            JSONArray ins=new JSONArray();
            for(Inner in:l.inners){ JSONObject io=new JSONObject();
                io.put("name",in.name); io.put("uri",in.uri);
                io.put("cx",in.cx); io.put("cy",in.cy); io.put("w",in.w); io.put("h",in.h);
                io.put("rotation",in.rotation); io.put("opacity",in.opacity); io.put("aspect",in.aspect);
                io.put("visible",in.visible); io.put("fx",in.fx.toJson());
                ins.put(io); }
            o.put("inners",ins); o.put("innerSel",l.innerSel);
            JSONArray g=new JSONArray(); for(String u:l.gallery) g.put(u);
            o.put("gallery",g); o.put("galleryChosen",l.galleryChosen);
            JSONArray gv=new JSONArray();
            for(int i=0;i<l.gallery.size();i++) gv.put(i<l.galleryVisible.size()?l.galleryVisible.get(i):true);
            o.put("galleryVisible",gv);
            JSONArray gn=new JSONArray();
            for(int i=0;i<l.gallery.size();i++)
                gn.put(i<l.galleryNames.size()?l.galleryNames.get(i):nameOf(Uri.parse(l.gallery.get(i))));
            o.put("galleryNames",gn);
            JSONArray gf=new JSONArray();
            for(int i=0;i<l.gallery.size();i++)
                gf.put((i<l.galleryFx.size()?l.galleryFx.get(i):new Fx()).toJson());
            o.put("galleryFx",gf);
        }catch(Exception e){}
        return o;
    }
    Layer layerFromJson(JSONObject o){
        Layer l=new Layer();
        l.type=o.optString("type","image"); l.name=o.optString("name","Layer");
        l.uri=o.optString("uri");
        l.cx=(float)o.optDouble("cx",.5); l.cy=(float)o.optDouble("cy",.5);
        l.w=(float)o.optDouble("w",.5); l.h=(float)o.optDouble("h",.5);
        l.rotation=(float)o.optDouble("rotation",0); l.opacity=(float)o.optDouble("opacity",1);
        l.aspect=(float)o.optDouble("aspect",.5625); l.fixed=o.optBoolean("fixed");
        l.visible=o.optBoolean("visible",true);
        l.text=o.optString("text","Your Text"); l.font=o.optString("font","Default");
        l.textColor=o.optInt("textColor",Color.WHITE);
        l.textSize=(float)o.optDouble("textSize",140);
        l.bold=o.optBoolean("bold",true); l.italic=o.optBoolean("italic");
        l.align=o.optInt("align",1);
        l.shape=o.optString("shape","rectangle");
        l.solidColor=o.optInt("solidColor",Color.RED);
        l.fx=Fx.fromJson(o); // flat glow/outline/outline2/shadow keys
        JSONArray ins=o.optJSONArray("inners");
        if(ins!=null) for(int i=0;i<ins.length();i++){ JSONObject io=ins.optJSONObject(i);
            if(io==null) continue; Inner in=new Inner();
            in.name=io.optString("name"); in.uri=io.optString("uri");
            in.cx=(float)io.optDouble("cx",.5); in.cy=(float)io.optDouble("cy",.5);
            in.w=(float)io.optDouble("w",1); in.h=(float)io.optDouble("h",1);
            in.rotation=(float)io.optDouble("rotation",0);
            in.opacity=(float)io.optDouble("opacity",1);
            in.aspect=(float)io.optDouble("aspect",.5625);
            in.visible=io.optBoolean("visible",true);
            in.fx=Fx.fromJson(io.optJSONObject("fx"));
            l.inners.add(in); }
        l.innerSel=o.optInt("innerSel",l.inners.isEmpty()?-1:0);
        JSONArray g=o.optJSONArray("gallery");
        if(g!=null) for(int i=0;i<g.length();i++) l.gallery.add(g.optString(i));
        JSONArray gv=o.optJSONArray("galleryVisible");
        for(int i=0;i<l.gallery.size();i++)
            l.galleryVisible.add(gv==null||i>=gv.length()||gv.optBoolean(i,true));
        JSONArray gn=o.optJSONArray("galleryNames");
        for(int i=0;i<l.gallery.size();i++)
            l.galleryNames.add(gn!=null&&i<gn.length()&&!gn.optString(i).isEmpty()?
                gn.optString(i):nameOf(Uri.parse(l.gallery.get(i))));
        JSONArray gf=o.optJSONArray("galleryFx");
        for(int i=0;i<l.gallery.size();i++)
            l.galleryFx.add(Fx.fromJson(gf!=null&&i<gf.length()?gf.optJSONObject(i):null));
        l.galleryChosen=o.optInt("galleryChosen",l.gallery.isEmpty()?-1:0);
        ensureGallery(l);
        return l;
    }
    void commitProject(){
        JSONArray ps=projects();
        try{
            JSONObject p=(projectIndex>=0&&projectIndex<ps.length())?
                ps.optJSONObject(projectIndex):null;
            if(p==null){ p=new JSONObject(); ps.put(p); projectIndex=ps.length()-1; }
            p.put("name",projectName); p.put("canvasW",canvasW); p.put("canvasH",canvasH);
            JSONArray ls=new JSONArray(); for(Layer l:layers) ls.put(layerToJson(l));
            p.put("layers",ls);
            saveProjects(ps); dirty=false; toast("Project saved");
        }catch(Exception e){ toast("Save failed"); }
    }

    // ---------- menu: like PNGtuber create-model ----------
    void showMenu(){
        screen="menu"; transform=null;
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(24),dp(16),dp(24),dp(16));
        TextView title=tv("🐱  Orange Cat Thumbnail Maker",28,ORANGE,true);
        m.addView(title);
        m.addView(tv("0.10 — tap a project to open",13,LGREY,false));
        LinearLayout menuBtns=row();
        Button create=btn("+ Create New Project",v->createDialog());
        menuBtns.addView(create,lp(dp(340),dp(60),0));
        Button imp=btn("Import Project",v->pickImportProject());
        LinearLayout.LayoutParams ip=lp(dp(240),dp(60),0); ip.leftMargin=dp(10);
        menuBtns.addView(imp,ip);
        Button fonts=btn("Add Fonts",v->pickFonts());
        LinearLayout.LayoutParams fp2=lp(dp(200),dp(60),0); fp2.leftMargin=dp(10);
        menuBtns.addView(fonts,fp2);
        LinearLayout.LayoutParams cp=lp(-1,dp(60),0);
        cp.topMargin=dp(14); cp.bottomMargin=dp(14); m.addView(menuBtns,cp);
        if(!customFontNames().isEmpty())
            m.addView(tv("Fonts added: "+String.join(", ",customFontNames()),
                13,LGREY,false));
        JSONArray ps=projects();
        if(ps.length()==0)
            m.addView(tv("No projects yet. Create your first thumbnail!",16,Color.WHITE,false));
        ScrollView sv=new ScrollView(this);
        GridLayout grid=new GridLayout(this); grid.setColumnCount(2);
        sv.addView(grid);
        for(int i=0;i<ps.length();i++){
            JSONObject p=ps.optJSONObject(i); if(p==null) continue;
            final int idx=i;
            LinearLayout card=col(); card.setPadding(dp(14),dp(12),dp(14),dp(12));
            card.setBackground(roundStroke(PANEL,ORANGE,18));
            // thumbnail preview of the project composition
            Bitmap preview=projectPreview(p);
            if(preview!=null){
                ImageView iv=new ImageView(this);
                iv.setImageBitmap(preview);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setBackground(roundBg(Color.BLACK,12));
                iv.setAdjustViewBounds(true);
                LinearLayout.LayoutParams ivp=lp(-1,dp(170),0);
                ivp.bottomMargin=dp(8); card.addView(iv,ivp);
            }else{
                TextView empty=tv("Empty project",14,LGREY,false);
                empty.setGravity(Gravity.CENTER);
                empty.setBackground(roundBg(Color.BLACK,12));
                LinearLayout.LayoutParams evp=lp(-1,dp(90),0);
                evp.bottomMargin=dp(8); card.addView(empty,evp);
            }
            TextView nm=tv(p.optString("name","Thumbnail"),19,Color.WHITE,true);
            card.addView(nm);
            int lc=p.optJSONArray("layers")==null?0:p.optJSONArray("layers").length();
            card.addView(tv(p.optInt("canvasW",1920)+" × "+p.optInt("canvasH",1080)
                +"  •  "+lc+" layers",14,LGREY,false));
            LinearLayout br=row();
            br.addView(smallBtn("Open",v->openProject(idx)));
            Button ham=smallBtn("☰",v->projectMenu(idx));
            LinearLayout.LayoutParams hp=lp(-2,-2,0); hp.leftMargin=dp(8); br.addView(ham,hp);
            LinearLayout.LayoutParams bp=lp(-1,-2,0); bp.topMargin=dp(10); card.addView(br,bp);
            card.setOnClickListener(v->openProject(idx));
            card.setOnLongClickListener(v->{ projectMenu(idx); return true; });
            GridLayout.LayoutParams gp=new GridLayout.LayoutParams();
            gp.width=dp(340); gp.height=GridLayout.LayoutParams.WRAP_CONTENT;
            gp.setMargins(dp(6),dp(6),dp(6),dp(6));
            grid.addView(card,gp);
        }
        m.addView(sv,lp(-1,0,1));
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
    }

    // Render a small preview of a saved project composition for the menu card.
    Bitmap projectPreview(JSONObject p){
        try{
            int pw=Math.max(16,p.optInt("canvasW",1920));
            int ph=Math.max(16,p.optInt("canvasH",1080));
            JSONArray ls=p.optJSONArray("layers");
            if(ls==null||ls.length()==0) return null;
            float scale=Math.min(640f/pw,640f/ph);
            int tw=Math.max(32,(int)(pw*scale)), th=Math.max(32,(int)(ph*scale));
            Bitmap out=Bitmap.createBitmap(tw,th,Bitmap.Config.ARGB_8888);
            Canvas c=new Canvas(out);
            c.drawColor(Color.BLACK);
            for(int i=ls.length()-1;i>=0;i--){
                JSONObject o=ls.optJSONObject(i); if(o==null) continue;
                Layer l=layerFromJson(o);
                // decode small for preview speed
                if(l.type.equals("image")&&l.uri!=null&&!l.uri.isEmpty())
                    l.bmp=decode(Uri.parse(l.uri),640);
                for(Inner in:l.inners)
                    if(in.uri!=null&&!in.uri.isEmpty())
                        in.bmp=decode(Uri.parse(in.uri),640);
                if(l.type.equals("gallery")&&l.galleryChosen>=0
                        &&l.galleryChosen<l.gallery.size())
                    l.bmp=decode(Uri.parse(l.gallery.get(l.galleryChosen)),640);
                float w=l.w*tw, h=l.h*th;
                float x=l.cx*tw-w/2, y=l.cy*th-h/2;
                c.save();
                c.rotate(l.rotation,l.cx*tw,l.cy*th);
                c.translate(x,y);
                drawLayer(c,l,w,h,pw,ph,false);
                c.restore();
            }
            return out;
        }catch(Exception e){ return null; }
    }
    void projectMenu(int idx){
        JSONArray ps=projects(); JSONObject p=ps.optJSONObject(idx); if(p==null) return;
        new AlertDialog.Builder(this).setTitle(p.optString("name","Thumbnail"))
            .setItems(new String[]{"Open","Rename","Duplicate","Export","Delete"},(d,w)->{
                if(w==0) openProject(idx);
                else if(w==1){
                    LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
                    EditText e=dialogField(f,"Project name",p.optString("name"));
                    new AlertDialog.Builder(this).setTitle("Rename project").setView(f)
                        .setPositiveButton("Save",(dd,ww)->{
                            try{ p.put("name",e.getText().toString().trim().isEmpty()?
                                "Thumbnail":e.getText().toString().trim());
                                saveProjects(ps); showMenu(); }catch(Exception ex){}
                        }).setNegativeButton("Cancel",null).show();
                }else if(w==2){
                    try{ JSONObject copy=new JSONObject(p.toString());
                        copy.put("name",p.optString("name","Thumbnail")+" Copy");
                        JSONArray na=new JSONArray();
                        for(int j=0;j<ps.length();j++){ na.put(ps.get(j)); if(j==idx) na.put(copy); }
                        saveProjects(na); showMenu();
                    }catch(Exception ex){}
                }else if(w==3){
                    loadProjectState(idx); exportDialog();
                }else confirm("Delete project?",
                    "Delete \""+p.optString("name")+"\"?",()->{
                        ps.remove(idx); saveProjects(ps); showMenu(); });
            }).show();
    }
    void createDialog(){
        LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
        EditText name=dialogField(f,"Project name","Thumbnail "+(projects().length()+1));
        EditText wF=dialogField(f,"Canvas width", "1920");
        EditText hF=dialogField(f,"Canvas height","1080");
        wF.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        hF.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        Button swap=new Button(this); swap.setText("⇄ Swap width / height"); swap.setAllCaps(false);
        swap.setOnClickListener(v->{ String t=wF.getText().toString();
            wF.setText(hF.getText().toString()); hF.setText(t); });
        f.addView(swap);
        new AlertDialog.Builder(this).setTitle("Create New Project").setView(f)
            .setPositiveButton("Create",(d,w)->{
                int cw=1920,ch=1080;
                try{ cw=Math.max(16,Math.min(8000,Integer.parseInt(wF.getText().toString().trim()))); }catch(Exception e){}
                try{ ch=Math.max(16,Math.min(8000,Integer.parseInt(hF.getText().toString().trim()))); }catch(Exception e){}
                projectName=name.getText().toString().trim().isEmpty()?
                    "Thumbnail":name.getText().toString().trim();
                canvasW=cw; canvasH=ch; projectIndex=-1;
                layers.clear(); selected=null; transform=null; dirty=true;
                commitProject(); showEditor();
            }).setNegativeButton("Cancel",null).show();
    }
    void openProject(int idx){
        if(loadProjectState(idx)) showEditor();
    }
    boolean loadProjectState(int idx){
        JSONArray ps=projects(); JSONObject p=ps.optJSONObject(idx);
        if(p==null) return false;
        projectIndex=idx; projectName=p.optString("name","Thumbnail");
        canvasW=p.optInt("canvasW",1920); canvasH=p.optInt("canvasH",1080);
        layers.clear(); selected=null; transform=null; dirty=false;
        JSONArray ls=p.optJSONArray("layers");
        if(ls!=null) for(int i=0;i<ls.length();i++){
            JSONObject o=ls.optJSONObject(i); if(o!=null) layers.add(layerFromJson(o)); }
        if(!layers.isEmpty()) selected=layers.get(0);
        return true;
    }

    // ---------- editor (Broadcaster scene layout) ----------
    void showEditor(){
        screen="editor";
        root.removeAllViews(); root.setBackgroundColor(Color.rgb(30,30,34));
        LinearLayout main=row(); main.setPadding(dp(10),dp(10),dp(10),dp(10));
        LinearLayout left=col();
        TextView h=tv(projectName+" — "+canvasW+" × "+canvasH,20,Color.WHITE,true);
        h.setGravity(Gravity.CENTER_VERTICAL); left.addView(h,lp(-1,dp(48),0));
        canvasWrap=new FrameLayout(this); canvasWrap.setBackgroundColor(Color.rgb(20,20,24));
        canvas=new FrameLayout(this); canvas.setBackgroundColor(Color.BLACK);
        canvas.setClipChildren(true);
        TextView cl=tv(canvasW+" × "+canvasH,13,Color.GRAY,false);
        cl.setPadding(dp(8),dp(4),0,0);
        canvas.addView(cl,new FrameLayout.LayoutParams(-2,-2));
        overlay=new TransformOverlay(this); overlay.setVisibility(View.GONE);
        canvasWrap.addView(canvas,new FrameLayout.LayoutParams(dp(640),dp(360),Gravity.CENTER));
        editorLeft=left;
        editorSplit=prefs.getFloat("editorSplit",.72f);
        left.addView(canvasWrap,lp(-1,0,editorSplit));
        splitDivider=new View(this);
        splitDivider.setBackground(roundBg(ORANGE,6));
        splitDivider.setContentDescription("Drag to resize editing area and properties");
        splitDivider.setOnTouchListener((view,e)->{
            if(e.getAction()==MotionEvent.ACTION_DOWN
                    ||e.getAction()==MotionEvent.ACTION_MOVE){
                if(view.getParent()!=null)
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                int[] loc=new int[2]; editorLeft.getLocationOnScreen(loc);
                float avail=editorLeft.getHeight()-dp(48)-dp(16);
                if(avail>0){
                    float y=e.getRawY()-loc[1]-dp(48);
                    editorSplit=Math.max(.35f,Math.min(.85f,y/avail));
                    canvasWrap.setLayoutParams(lp(-1,0,editorSplit));
                    if(propsScroll!=null)
                        propsScroll.setLayoutParams(lp(-1,0,1f-editorSplit));
                    canvasWrap.post(this::fitCanvasToWrap);
                }
                return true;
            }
            if(e.getAction()==MotionEvent.ACTION_UP
                    ||e.getAction()==MotionEvent.ACTION_CANCEL){
                prefs.edit().putFloat("editorSplit",editorSplit).apply();
                canvasWrap.post(this::fitCanvasToWrap);
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams divp=lp(-1,dp(16),0);
        divp.topMargin=dp(4); divp.bottomMargin=dp(4);
        left.addView(splitDivider,divp);
        ScrollView psv=new ScrollView(this); propsScroll=psv;
        propsInner=col(); propsInner.setPadding(dp(12),dp(8),dp(12),dp(8));
        propsInner.setBackground(roundStroke(PANEL,ORANGE,14));
        psv.addView(propsInner);
        left.addView(psv,lp(-1,0,1f-editorSplit));
        main.addView(left,lp(0,-1,3));
        LinearLayout right=col(); right.setBackground(roundBg(GREY,14));
        right.setPadding(dp(10),dp(10),dp(10),dp(10));
        LinearLayout.LayoutParams rp=lp(0,-1,1); rp.leftMargin=dp(10);
        LinearLayout sb=row();
        Button save=shortsMode?btn(pngThumbMode?"Done":"Queue",v->editorQueueNext())
            :btn("Save",v->confirm("Save project?",
            "Save \""+projectName+"\"?",this::commitProject));
        Button back=btn("Back",v->{ if(shortsMode) editorBackToFrame(); else editorBack(); });
        LinearLayout.LayoutParams sp=lp(0,dp(54),1); sp.rightMargin=dp(8);
        sb.addView(save,sp); sb.addView(back,lp(0,dp(54),1));
        right.addView(sb);
        if(!shortsMode){
            Button exp=btn("Export thumbnail",v->exportDialog());
            LinearLayout.LayoutParams ep=lp(-1,dp(54),0); ep.topMargin=dp(8); right.addView(exp,ep);
        }
        Button add=btn("+  Add",v->addDialog());
        LinearLayout.LayoutParams addp=lp(-1,dp(56),0); addp.topMargin=dp(10);
        right.addView(add,addp);
        TextView lh=tv("Layers (long-press, drag across layers)",13,Color.WHITE,true);
        lh.setPadding(0,dp(12),0,dp(6)); right.addView(lh);
        ScrollView sv=new ScrollView(this); layerList=col(); sv.addView(layerList);
        right.addView(sv,lp(-1,0,1));
        if(shortsMode) right.addView(templatePanel());
        main.addView(right,rp);
        root.addView(main,new FrameLayout.LayoutParams(-1,-1));
        canvasWrap.post(this::fitCanvasToWrap);
        rebuildCanvas(); refreshLayers(); refreshProps();
    }
    void fitCanvasToWrap(){
        if(canvasWrap==null||canvas==null||canvasWrap.getWidth()==0) return;
        float availW=canvasWrap.getWidth()-dp(8), availH=canvasWrap.getHeight()-dp(8);
        float scale=Math.min(availW/canvasW,availH/canvasH);
        int w=Math.max(dp(80),(int)(canvasW*scale)), h=Math.max(dp(80),(int)(canvasH*scale));
        canvas.setLayoutParams(new FrameLayout.LayoutParams(w,h,Gravity.CENTER));
        canvas.post(this::layoutLayers);
    }
    void editorBack(){
        if(!dirty){ showMenu(); return; }
        new AlertDialog.Builder(this).setTitle("Unsaved changes")
            .setMessage("Changes are not saved. Leave without saving?")
            .setPositiveButton("Yes",(d,w)->showMenu())
            .setNegativeButton("No",null).show();
    }
    void addDialog(){
        new AlertDialog.Builder(this).setTitle("Add to thumbnail")
            .setItems(new String[]{"Image","Video Screenshot","Window","Gallery",
                "Text","Solids"},(d,w)->{
                if(w==0) pickImage(REQ_IMAGE,null);
                else if(w==1) pickVideo();
                else if(w==2){
                    Layer l=new Layer(); l.type="window"; l.name="Window";
                    l.w=.5f; l.h=.5f; l.aspect=(float)(l.h*canvasH)/(l.w*canvasW);
                    addLayer(l);
                }else if(w==3){
                    Layer l=new Layer(); l.type="gallery"; l.name="Gallery";
                    l.w=.5f; l.h=.5f; l.aspect=(float)(l.h*canvasH)/(l.w*canvasW);
                    addLayer(l);
                    toast("Gallery added — add images in Properties below");
                }else if(w==4){
                    Layer l=new Layer(); l.type="text"; l.name="Text";
                    l.text="Your Text"; l.w=.65f; l.h=.24f;
                    l.aspect=(float)(l.h*canvasH)/(l.w*canvasW);
                    // default outline so text pops on a thumbnail
                    l.fx.outline.on=true; l.fx.outline.thickness=10;
                    l.fx.outline.color=Color.BLACK;
                    addLayer(l);
                    toast("Text added — edit it in Properties below");
                }else{
                    Layer l=new Layer(); l.type="solid"; l.name="Solid";
                    l.shape="rectangle"; l.solidColor=Color.RED;
                    l.w=.4f; l.h=.4f; l.aspect=(float)(l.h*canvasH)/(l.w*canvasW);
                    addLayer(l);
                    toast("Solid added — pick shape/colour in Properties below");
                }
            }).show();
    }
    void pickImage(int req,Layer target){
        pickTarget=target;
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("image/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        if(req==REQ_IMAGE||req==REQ_WINDOW_IMG)
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i,req);
    }
    void pickVideo(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("video/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i,REQ_VIDEO);
    }
    void pickGalleryMulti(Layer target){
        pickTarget=target;
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("image/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i,REQ_GALLERY_MULTI);
    }
    String nameOf(Uri uri){
        String n=uri.getLastPathSegment(); if(n==null) return "Image";
        int s=n.lastIndexOf('/'); if(s>=0) n=n.substring(s+1);
        int c=n.lastIndexOf(':'); if(c>=0) n=n.substring(c+1);
        return n;
    }
    Bitmap decode(Uri uri){ return decode(uri,1600); }
    Bitmap decode(Uri uri,int maxDim){
        try{
            BitmapFactory.Options o=new BitmapFactory.Options(); o.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){
                BitmapFactory.decodeStream(in,null,o); }
            int sample=1; while(o.outWidth/sample>maxDim||o.outHeight/sample>maxDim) sample*=2;
            o.inJustDecodeBounds=false; o.inSampleSize=sample;
            try(InputStream in=getContentResolver().openInputStream(uri)){
                return BitmapFactory.decodeStream(in,null,o); }
        }catch(Exception e){ return null; }
    }
    void sizeFromAspect(Layer l,float wFrac){
        l.w=wFrac; l.h=wFrac*l.aspect*canvasW/canvasH;
        if(l.h>1f){ l.h=1f; l.w=l.h*canvasH/(l.aspect*canvasW); }
    }
    void addLayer(Layer l){
        layers.add(0,l); selected=l; markDirty();
        if(screen.equals("editor")){ rebuildCanvas(); refreshLayers(); refreshProps(); }
        toast("Added. Double-tap it (or its layer) to transform, double-tap again to confirm.");
    }
    protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(handleDriftActivityResult(req,res,data)) return;
        if(res!=RESULT_OK||data==null){ pickTarget=null; replaceTarget=null; return; }
        if(req==REQ_FONT){ addFontsFrom(data); return; }
        if(req==REQ_IMPORT){
            Uri u=data.getData();
            if(u!=null) importProject(u);
            return;
        }
        if(req==REQ_GALLERY_MULTI){
            ArrayList<Uri> uris=new ArrayList<>();
            if(data.getClipData()!=null)
                for(int i=0;i<data.getClipData().getItemCount();i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            else if(data.getData()!=null) uris.add(data.getData());
            Layer g=pickTarget; pickTarget=null;
            if(g!=null){
                boolean wasEmpty=g.gallery.isEmpty();
                for(Uri u:uris){
                    try{ getContentResolver().takePersistableUriPermission(u,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION); }catch(Exception e){}
                    g.gallery.add(u.toString()); g.galleryVisible.add(true);
                    g.galleryNames.add(nameOf(u)); g.galleryFx.add(new Fx());
                }
                if(wasEmpty&&!g.gallery.isEmpty()) g.galleryChosen=0;
                ensureGallery(g);
                g.bmp=null; selected=g; markDirty(); rebuildCanvas(); refreshLayers(); refreshProps();
            }
            return;
        }
        if(req==REQ_IMAGE||req==REQ_WINDOW_IMG){
            ArrayList<Uri> uris=new ArrayList<>();
            if(data.getClipData()!=null)
                for(int i=0;i<data.getClipData().getItemCount();i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            else if(data.getData()!=null) uris.add(data.getData());
            if(uris.isEmpty()){ pickTarget=null; return; }
            for(Uri u:uris) try{ getContentResolver()
                .takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }catch(Exception e){}
            if(req==REQ_WINDOW_IMG&&pickTarget!=null){
                Layer win=pickTarget; pickTarget=null;
                // add in selection order, first selected topmost
                for(int i=uris.size()-1;i>=0;i--){
                    Uri u=uris.get(i);
                    Inner in=new Inner(); in.uri=u.toString(); in.name=nameOf(u);
                    in.bmp=decode(u);
                    if(in.bmp!=null) in.aspect=(float)in.bmp.getHeight()/in.bmp.getWidth();
                    float winAspect=(win.h*canvasH)/(win.w*canvasW);
                    in.w=1f; in.h=in.aspect/winAspect;
                    if(in.h<1f){ in.h=1f; in.w=winAspect/in.aspect; }
                    win.inners.add(0,in);
                }
                win.innerSel=0; selected=win; markDirty();
                rebuildCanvas(); refreshLayers(); refreshProps();
                toast(uris.size()+" image(s) added into window");
                return;
            }
            Layer first=null;
            for(int i=uris.size()-1;i>=0;i--){
                Uri u=uris.get(i);
                Layer l=new Layer(); l.type="image"; l.uri=u.toString(); l.name=nameOf(u);
                l.bmp=decode(u);
                if(l.bmp!=null) l.aspect=(float)l.bmp.getHeight()/l.bmp.getWidth();
                sizeFromAspect(l,.5f);
                // slight cascade so multiple images don't hide each other
                float off=Math.min(.18f,i*.04f);
                l.cx=Math.min(.9f,.5f+off); l.cy=Math.min(.9f,.5f+off);
                layers.add(0,l); if(first==null||i==0) first=l;
            }
            selected=first; markDirty();
            rebuildCanvas(); refreshLayers(); refreshProps();
            toast(uris.size()+" image(s) added. Double-tap to transform.");
            return;
        }
        Uri uri=data.getData(); if(uri==null) return;
        try{ getContentResolver().takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION); }catch(Exception e){}
        if(req==REQ_VIDEO){ videoUri=uri; showVideoSnap(); return; }
        if(req==REQ_REPLACE&&replaceTarget!=null){
            replaceTarget.uri=uri.toString(); replaceTarget.name=nameOf(uri);
            replaceTarget.bmp=decode(uri);
            if(replaceTarget.bmp!=null){
                replaceTarget.aspect=(float)replaceTarget.bmp.getHeight()/replaceTarget.bmp.getWidth();
                sizeFromAspect(replaceTarget,replaceTarget.w);
            }
            replaceTarget=null; markDirty(); rebuildCanvas(); refreshLayers(); refreshProps();
            return;
        }
        if(req==REQ_WINDOW_IMG&&pickTarget!=null){
            Layer win=pickTarget; pickTarget=null;
            Inner in=new Inner(); in.uri=uri.toString(); in.name=nameOf(uri);
            in.bmp=decode(uri);
            if(in.bmp!=null) in.aspect=(float)in.bmp.getHeight()/in.bmp.getWidth();
            // fill window width initially (cover-ish), centred
            float winAspect=(win.h*canvasH)/(win.w*canvasW);
            in.w=1f; in.h=in.aspect/winAspect;
            if(in.h<1f){ in.h=1f; in.w=winAspect/in.aspect; }
            win.inners.add(0,in); win.innerSel=0; selected=win; markDirty();
            rebuildCanvas(); refreshLayers(); refreshProps();
            return;
        }
        Layer l=new Layer(); l.type="image"; l.uri=uri.toString(); l.name=nameOf(uri);
        l.bmp=decode(uri);
        if(l.bmp!=null) l.aspect=(float)l.bmp.getHeight()/l.bmp.getWidth();
        sizeFromAspect(l,.5f); addLayer(l);
    }

    // ---------- canvas rendering ----------
    class LayerView extends View {
        final Layer layer;
        LayerView(Context c,Layer l){ super(c); layer=l; }
        protected void onDraw(Canvas c){
            drawLayer(c,layer,getWidth(),getHeight(),canvasW,canvasH,true);
        }
    }
    // Draw one layer into a rect of wPx x hPx (its own box). scaleRef = canvas px size
    // for effect thickness conversion: thickness is in canvas pixels.
    // editorGuide: dashed outline/labels for Window/Gallery, editor only, never exported.
    // Window/Gallery backgrounds are transparent (clear) in editor and export.
    void drawLayer(Canvas c,Layer l,float wPx,float hPx,int refW,int refH,boolean editorGuide){
        if(!l.visible) return; // eye off: hidden in editor, preview and export
        float unit=wPx/Math.max(1f,l.w*refW); // view px per canvas px
        if(l.type.equals("text")||l.type.equals("solid")){
            Bitmap bmp=renderTextSolid(l,wPx,hPx,unit);
            if(bmp!=null){
                if(l.fx.glow.on||l.fx.outline.on||l.fx.outline2.on||l.fx.shadow.on)
                    drawImageWithEffects(c,bmp,l.fx,l.opacity,0,0,wPx,hPx,unit);
                else{
                    // no effects: fill the whole transformed area exactly
                    // (rectangle covers the entire selection)
                    Paint pp=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
                    pp.setAlpha((int)(255*Math.max(0,Math.min(1,l.opacity))));
                    c.drawBitmap(bmp,null,new RectF(0,0,wPx,hPx),pp);
                }
            }
        }else if(l.type.equals("image")){
            if(l.bmp==null&&l.uri!=null&&!l.uri.isEmpty()) l.bmp=decode(Uri.parse(l.uri));
            if(l.bmp!=null) drawImageWithEffects(c,l.bmp,l.fx,l.opacity,0,0,wPx,hPx,unit);
            else drawPlaceholder(c,wPx,hPx,"🖼 "+l.name);
        }else if(l.type.equals("window")){
            c.save(); c.clipRect(0,0,wPx,hPx);
            // clear/transparent background: no fill, layers below show through
            for(int i=l.inners.size()-1;i>=0;i--){
                Inner in=l.inners.get(i);
                if(!in.visible) continue;
                if(in.bmp==null&&in.uri!=null&&!in.uri.isEmpty()) in.bmp=decode(Uri.parse(in.uri));
                if(in.bmp==null) continue;
                float iw=in.w*wPx, ih=in.h*hPx;
                float ix=in.cx*wPx-iw/2, iy=in.cy*hPx-ih/2;
                c.save();
                c.rotate(in.rotation,in.cx*wPx,in.cy*hPx);
                drawImageWithEffects(c,in.bmp,in.fx,in.opacity*l.opacity,
                    ix,iy,iw,ih,unit);
                c.restore();
            }
            c.restore();
            if(editorGuide){
                Paint border=new Paint(Paint.ANTI_ALIAS_FLAG);
                border.setStyle(Paint.Style.STROKE); border.setStrokeWidth(Math.max(2,dp(2)));
                border.setColor(l.fixed?ORANGE:Color.WHITE);
                border.setPathEffect(new DashPathEffect(new float[]{dp(8),dp(6)},0));
                c.drawRect(1,1,wPx-1,hPx-1,border);
                if(l.inners.isEmpty()) drawPlaceholder(c,wPx,hPx,"Window"+(l.fixed?" (fixed)":""));
            }
            // empty window exports nothing
        }else if(l.type.equals("gallery")){
            c.save(); c.clipRect(0,0,wPx,hPx);
            // clear/transparent background: no fill, layers below show through
            Bitmap bmp=galleryBitmap(l);
            if(bmp!=null){
                // fit (contain) inside gallery area
                float s=Math.min(wPx/bmp.getWidth(),hPx/bmp.getHeight());
                float dw=bmp.getWidth()*s, dh=bmp.getHeight()*s;
                // active image's effects, scaling with the whole gallery
                drawImageWithEffects(c,bmp,galleryFxOf(l),l.opacity,
                    (wPx-dw)/2,(hPx-dh)/2,dw,dh,unit);
            }
            c.restore();
            if(editorGuide){
                Paint border=new Paint(Paint.ANTI_ALIAS_FLAG);
                border.setStyle(Paint.Style.STROKE); border.setStrokeWidth(Math.max(2,dp(2)));
                border.setColor(l.fixed?ORANGE:Color.CYAN);
                border.setPathEffect(new DashPathEffect(new float[]{dp(8),dp(6)},0));
                c.drawRect(1,1,wPx-1,hPx-1,border);
                if(bmp==null) drawPlaceholder(c,wPx,hPx,l.gallery.isEmpty()?
                    "Gallery — add images in Properties below":
                    "Gallery image could not load — pick another below");
            }
            // empty gallery exports nothing
        }
    }
    // Heal gallery state from older projects: drop blank entries, backfill
    // names, and make sure exactly one valid image is chosen (no eye flag:
    // the highlighted/selected image is the only one shown).
    void ensureGallery(Layer l){
        for(int i=l.gallery.size()-1;i>=0;i--){
            String u=l.gallery.get(i);
            if(u==null||u.isEmpty()){
                l.gallery.remove(i);
                if(i<l.galleryVisible.size()) l.galleryVisible.remove(i);
                if(i<l.galleryNames.size()) l.galleryNames.remove(i);
                if(i<l.galleryFx.size()) l.galleryFx.remove(i);
            }
        }
        while(l.galleryVisible.size()<l.gallery.size()) l.galleryVisible.add(true);
        while(l.galleryNames.size()<l.gallery.size())
            l.galleryNames.add(nameOf(Uri.parse(l.gallery.get(l.galleryNames.size()))));
        while(l.galleryFx.size()<l.gallery.size()) l.galleryFx.add(new Fx());
        int old=l.galleryChosen;
        if(l.gallery.isEmpty()) l.galleryChosen=-1;
        else if(l.galleryChosen<0||l.galleryChosen>=l.gallery.size()) l.galleryChosen=0;
        if(l.galleryChosen!=old) l.bmp=null;
    }
    Fx galleryFxOf(Layer l){
        ensureGallery(l);
        return l.galleryChosen>=0&&l.galleryChosen<l.galleryFx.size()?
            l.galleryFx.get(l.galleryChosen):new Fx();
    }
    String galleryName(Layer l,int i){
        ensureGallery(l);
        return i>=0&&i<l.galleryNames.size()?l.galleryNames.get(i):"Image";
    }
    Bitmap galleryBitmap(Layer l){
        ensureGallery(l);
        if(l.galleryChosen<0) return null;
        if(l.bmp==null) l.bmp=decode(Uri.parse(l.gallery.get(l.galleryChosen)));
        return l.bmp;
    }
    static final String[] FONT_NAMES={"Default","Sans","Serif","Monospace",
        "Cursive","Condensed","Black"};
    static final String[] SHAPE_KEYS={"rectangle","circle","arrow",
        "curveLeft","curveRight"};
    static final String[] SHAPE_NAMES={"Square / Rectangle","Circle",
        "Straight Arrow","Curve Arrow Left","Curve Arrow Right"};
    ArrayList<String> customFontNames(){
        ArrayList<String> names=new ArrayList<>();
        try{
            JSONArray a=new JSONArray(prefs.getString("customFonts","[]"));
            for(int i=0;i<a.length();i++){
                String n=a.optJSONObject(i)==null?"":a.optJSONObject(i).optString("name");
                if(!n.isEmpty()&&customFontFile(n).exists()) names.add(n);
            }
        }catch(Exception e){}
        return names;
    }
    File customFontFile(String name){
        return new File(new File(getFilesDir(),"fonts"),
            name.replaceAll("[^A-Za-z0-9 _-]","_")+".font");
    }
    String[] allFontNames(){
        ArrayList<String> all=new ArrayList<>(Arrays.asList(FONT_NAMES));
        all.addAll(customFontNames());
        return all.toArray(new String[0]);
    }
    final HashMap<String,Typeface> fontCache=new HashMap<>();
    Typeface fontTypeface(String font,boolean bold,boolean italic){
        int style0=(bold?Typeface.BOLD:0)|(italic?Typeface.ITALIC:0);
        if(font!=null&&customFontNames().contains(font)){
            try{
                Typeface base=fontCache.get(font);
                if(base==null){
                    base=Typeface.createFromFile(customFontFile(font));
                    fontCache.put(font,base);
                }
                return Typeface.create(base,style0);
            }catch(Exception e){ /* fall through to built-ins */ }
        }
        String fam=null;
        switch(font==null?"":font){
            case "Sans": fam="sans-serif"; break;
            case "Serif": fam="serif"; break;
            case "Monospace": fam="monospace"; break;
            case "Cursive": fam="cursive"; break;
            case "Condensed": fam="sans-serif-condensed"; break;
            case "Black": fam="sans-serif-black"; break;
            default: fam=null;
        }
        int style=(bold?Typeface.BOLD:0)|(italic?Typeface.ITALIC:0);
        try{
            return fam==null?Typeface.create(Typeface.DEFAULT,style)
                            :Typeface.create(fam,style);
        }catch(Exception e){ return Typeface.create(Typeface.DEFAULT,style); }
    }
    // Curve-arrow outline traced from the reference image, normalised
    // to its bounding box (x right, y down). Left-pointing as traced;
    // Curve Arrow Right mirrors it.
    static final float[][] CURVE_ARROW_PTS={
        {.9871f,0f},{.9903f,.009f},{.9952f,.0527f},{1f,.1325f},
        {.9984f,.2289f},{.9919f,.2892f},{.9823f,.3434f},{.9629f,.4127f},
        {.9419f,.4654f},{.9177f,.512f},{.8726f,.5768f},{.8516f,.6009f},
        {.8145f,.637f},{.7581f,.6807f},{.6952f,.7184f},{.6226f,.7515f},
        {.5387f,.7801f},{.4403f,.8042f},{.3323f,.8208f},{.3306f,.8268f},
        {.3339f,.8404f},{.3758f,1f},{0f,.7123f},{.0081f,.7033f},
        {.3742f,.4232f},{.3758f,.4262f},{.3306f,.5949f},{.3323f,.6009f},
        {.3823f,.5994f},{.4387f,.5934f},{.4806f,.5858f},{.5403f,.5708f},
        {.5984f,.5497f},{.6435f,.5286f},{.7145f,.4849f},{.7532f,.4548f},
        {.8048f,.4051f},{.8452f,.3569f},{.8871f,.2937f},{.929f,.2093f},
        {.9532f,.1446f},{.9742f,.0693f}};
    // Shape path in a w x h box. Rectangle fills the whole box; circle
    // is the inscribed ellipse; arrows follow Cat's reference images.
    Path solidPath(String shape,float w,float h){
        Path path=new Path();
        switch(shape==null?"":shape){
            case "circle":
                path.addOval(new RectF(0,0,w,h),Path.Direction.CW); break;
            case "arrow": {
                float[][] pts={{0,.32f},{.58f,.32f},{.58f,.08f},{1,.5f},
                    {.58f,.92f},{.58f,.68f},{0,.68f}};
                path.moveTo(pts[0][0]*w,pts[0][1]*h);
                for(int i=1;i<pts.length;i++) path.lineTo(pts[i][0]*w,pts[i][1]*h);
                path.close(); break; }
            case "curveLeft": case "curveRight": {
                // Traced from Cat's reference image
                // (down-left-icon_933463-490.jpg): red mask contour,
                // simplified polygon, 99.4% silhouette match.
                // Same outline as curve-arrow.svg in the project.
                float[][] pts=CURVE_ARROW_PTS;
                path.moveTo(pts[0][0]*w,pts[0][1]*h);
                for(int i=1;i<pts.length;i++)
                    path.lineTo(pts[i][0]*w,pts[i][1]*h);
                path.close();
                if(shape.equals("curveRight")){
                    Matrix m=new Matrix(); m.setScale(-1,1,w/2f,0);
                    path.transform(m);
                }
                break; }
            default: // rectangle / square: entire selection area
                path.addRect(new RectF(0,0,w,h),Path.Direction.CW);
        }
        return path;
    }
    // Base bitmap for a text/solid layer at its box size (cached).
    // Effects are applied over this by drawImageWithEffects, same as
    // image layers. unit = view px per canvas px (text size scaling).
    Bitmap renderTextSolid(Layer l,float wPx,float hPx,float unit){
        int bw=Math.max(8,Math.min(2400,Math.round(wPx)));
        int bh=Math.max(8,Math.min(2400,Math.round(hPx)));
        float fontPx=l.textSize*Math.max(.01f,unit);
        String key=l.type+"|"+bw+"x"+bh+"|"+l.text+"|"+l.font+"|"+l.textColor
            +"|"+Math.round(fontPx)+"|"+l.bold+"|"+l.italic+"|"+l.align
            +"|"+l.shape+"|"+l.solidColor;
        if(l.renderCache!=null&&key.equals(l.renderKey)) return l.renderCache;
        Bitmap bmp=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(bmp);
        if(l.type.equals("solid")){
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(l.solidColor); p.setStyle(Paint.Style.FILL);
            c.drawPath(solidPath(l.shape,bw,bh),p);
        }else{
            android.text.TextPaint tp=new android.text.TextPaint(
                Paint.ANTI_ALIAS_FLAG);
            tp.setColor(l.textColor);
            tp.setTextSize(Math.max(8,fontPx*bw/Math.max(1f,wPx)));
            tp.setTypeface(fontTypeface(l.font,l.bold,l.italic));
            android.text.Layout.Alignment al=l.align==0?
                android.text.Layout.Alignment.ALIGN_NORMAL:
                l.align==2?android.text.Layout.Alignment.ALIGN_OPPOSITE:
                android.text.Layout.Alignment.ALIGN_CENTER;
            String txt=l.text==null||l.text.isEmpty()?" ":l.text;
            android.text.StaticLayout sl=android.text.StaticLayout.Builder
                .obtain(txt,0,txt.length(),tp,Math.max(8,bw-dp(8)))
                .setAlignment(al).setLineSpacing(0,1.05f)
                .setIncludePad(false).build();
            c.save();
            c.translate(dp(4),Math.max(0,(bh-sl.getHeight())/2f));
            sl.draw(c);
            c.restore();
        }
        if(l.renderCache!=null) l.renderCache.recycle();
        l.renderCache=bmp; l.renderKey=key;
        return bmp;
    }
    void drawPlaceholder(Canvas c,float w,float h,String text){
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(LGREY); p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(Math.max(dp(12),Math.min(dp(20),w/12)));
        c.drawText(text,w/2,h/2,p);
    }
    Bitmap silhouette(Bitmap src,int color){ return silhouette(src,color,0); }
    Bitmap silhouette(Bitmap src,int color,int maxDim){
        int w=src.getWidth(), h=src.getHeight();
        if(maxDim>0&&Math.max(w,h)>maxDim){
            float f=(float)maxDim/Math.max(w,h);
            w=Math.max(1,Math.round(w*f)); h=Math.max(1,Math.round(h*f));
        }
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new PorterDuffColorFilter(color,PorterDuff.Mode.SRC_IN));
        c.drawBitmap(src,null,new RectF(0,0,w,h),p);
        return out;
    }
    // Soft spread of a silhouette all around dst (glow / drop shadow):
    // rings of offset copies with falling alpha, so the effect truly
    // surrounds the image shape instead of a blur that bitmap scaling
    // shrinks away under the outlines.
    void drawSpread(Canvas c,Bitmap sil,RectF dst,float radius,float alpha){
        if(radius<=0||alpha<=0) return;
        float a=(float)(1-Math.pow(1-Math.min(.95f,alpha),1.0/8));
        float[] frac={1f,.72f,.45f,.2f};
        float[] fade={.45f,.7f,.9f,1f};
        for(int ring=0;ring<frac.length;ring++){
            float r=radius*frac[ring];
            int steps=Math.max(12,Math.min(28,(int)(r*1.4f)));
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            p.setAlpha((int)(255*Math.max(0,Math.min(1,a*fade[ring]))));
            for(int i=0;i<steps;i++){
                double ang=2*Math.PI*i/steps;
                RectF rr=new RectF(dst);
                rr.offset((float)(Math.cos(ang)*r),(float)(Math.sin(ang)*r));
                c.drawBitmap(sil,null,rr,p);
            }
        }
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        p.setAlpha((int)(255*Math.max(0,Math.min(1,a))));
        c.drawBitmap(sil,null,dst,p);
    }
    // Effects order, bottom to top: drop shadow (offset below the
    // image) -> outer glow (all around, above the shadow, extending
    // past the outlines so it is never covered) -> 2nd outline ->
    // outline -> image.
    void drawImageWithEffects(Canvas c,Bitmap bmp,Fx fx,float opacity,
                              float x,float y,float w,float h,float unit){
        float tGlow=fx.glow.on?fx.glow.thickness*unit:0;
        float tOut=fx.outline.on?fx.outline.thickness*unit:0;
        float tOut2=fx.outline2.on?fx.outline2.thickness*unit:0;
        float outlineExtent=(fx.outline.on||fx.outline2.on)?tOut+tOut2:0;
        float glowExtent=fx.glow.on?outlineExtent+tGlow:0;
        float shSpread=fx.shadow.on?fx.shadow.thickness*unit:0;
        float shDist=fx.shadow.on?fx.shadow.dist*unit:0;
        float padX=Math.max(glowExtent,Math.max(outlineExtent,shSpread))+2;
        float padTop=Math.max(glowExtent,
            Math.max(outlineExtent,shSpread-shDist))+2;
        float padBot=Math.max(glowExtent,
            Math.max(outlineExtent,shDist+shSpread))+2;
        // keep the image itself at least ~40% of the box
        float shrink=Math.min(1f,Math.min(
            (w*.3f)/Math.max(1,padX),(h*.3f)/Math.max(1,Math.max(padTop,padBot))));
        padX*=shrink; padTop*=shrink; padBot*=shrink;
        float fxScale=shrink; // effect extents shrink with the padding
        RectF dst=new RectF(x+padX,y+padTop,x+w-padX,y+h-padBot);
        if(dst.width()<=4||dst.height()<=4) dst=new RectF(x,y,x+w,y+h);
        // 1) drop shadow, below everything, offset downwards
        if(fx.shadow.on){
            Bitmap sil=silhouette(bmp,fx.shadow.color,640);
            RectF sd=new RectF(dst); sd.offset(0,shDist*fxScale);
            drawSpread(c,sil,sd,Math.max(1,shSpread*fxScale),
                fx.shadow.opacity*opacity);
            sil.recycle();
        }
        // 2) outer glow, all around, above the shadow
        if(fx.glow.on){
            Bitmap sil=silhouette(bmp,fx.glow.color,640);
            drawSpread(c,sil,dst,Math.max(1,glowExtent*fxScale),
                fx.glow.opacity*opacity);
            sil.recycle();
        }
        // 3) 2nd outline (outer), then outline over it
        if(fx.outline2.on) drawOutline(c,bmp,dst,(tOut+tOut2)*fxScale,
            fx.outline2.color,fx.outline2.opacity*opacity);
        if(fx.outline.on) drawOutline(c,bmp,dst,tOut*fxScale,fx.outline.color,
            fx.outline.opacity*opacity);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        p.setAlpha((int)(255*Math.max(0,Math.min(1,opacity))));
        c.drawBitmap(bmp,null,dst,p);
    }
    void drawOutline(Canvas c,Bitmap bmp,RectF dst,float radius,int color,float alpha){
        if(radius<=0) return;
        Bitmap sil=silhouette(bmp,color);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        p.setAlpha((int)(255*Math.max(0,Math.min(1,alpha))));
        int steps=Math.max(12,Math.min(36,(int)(radius*2)));
        for(int i=0;i<steps;i++){
            double a=2*Math.PI*i/steps;
            RectF r=new RectF(dst);
            r.offset((float)(Math.cos(a)*radius),(float)(Math.sin(a)*radius));
            c.drawBitmap(sil,null,r,p);
        }
        c.drawBitmap(sil,null,dst,p);
        sil.recycle();
    }
    void rebuildCanvas(){
        if(canvas==null) return;
        for(int i=canvas.getChildCount()-1;i>=1;i--) canvas.removeViewAt(i);
        for(int i=layers.size()-1;i>=0;i--){
            Layer l=layers.get(i);
            LayerView v=new LayerView(this,l);
            l.view=v; attachLayerGestures(l,v);
            canvas.addView(v,new FrameLayout.LayoutParams(dp(200),dp(112)));
        }
        canvas.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        overlay.setVisibility(transform!=null?View.VISIBLE:View.GONE);
        canvas.post(this::layoutLayers);
    }
    void layoutLayers(){
        if(canvas==null||canvas.getWidth()==0) return;
        for(Layer l:layers){
            if(l.view==null) continue;
            int w=Math.max(dp(20),(int)(canvas.getWidth()*l.w));
            int h=Math.max(dp(20),(int)(canvas.getHeight()*l.h));
            FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(w,h);
            p.leftMargin=(int)(l.cx*canvas.getWidth()-w/2f);
            p.topMargin=(int)(l.cy*canvas.getHeight()-h/2f);
            l.view.setLayoutParams(p); l.view.setRotation(l.rotation);
            l.view.invalidate();
        }
        if(overlay!=null&&transform!=null) overlay.invalidate();
    }
    void attachLayerGestures(Layer l,View v){
        GestureDetector gd=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDoubleTap(MotionEvent e){ enterTransform(l,-1); return true; }
            public boolean onSingleTapConfirmed(MotionEvent e){
                selected=l; refreshLayers(); refreshProps(); return true; }
        });
        v.setOnTouchListener((view,e)->{ gd.onTouchEvent(e); return true; });
    }
    void enterTransform(Layer l,int innerIdx){
        if(innerIdx<0&&(l.type.equals("window")||l.type.equals("gallery"))&&l.fixed){
            toast(l.name+" is fixed. Unfix it in Properties to move/resize.");
            selected=l; refreshLayers(); refreshProps(); return;
        }
        selected=l; transform=l; transformInner=innerIdx;
        if(innerIdx>=0) l.innerSel=innerIdx;
        if(overlay!=null){ overlay.setVisibility(View.VISIBLE); overlay.bringToFront(); }
        refreshLayers(); refreshProps(); layoutLayers();
        toast("Transform: drag move, dots resize, outside rotate, pinch scale, double-tap confirm");
    }
    void exitTransform(){
        if(transform==null){ if(overlay!=null) overlay.setVisibility(View.GONE); return; }
        if(overlay!=null) overlay.setVisibility(View.GONE);
        transform=null; transformInner=-1; markDirty();
        refreshLayers(); refreshProps(); layoutLayers();
    }
    // transform target rect in canvas fractions: cx,cy,w,h,rotation
    float[] targetRect(){
        if(transform==null) return null;
        if(transformInner>=0&&transformInner<transform.inners.size()){
            Inner in=transform.inners.get(transformInner);
            float cx=transform.cx+(in.cx-.5f)*transform.w;
            float cy=transform.cy+(in.cy-.5f)*transform.h;
            return new float[]{cx,cy,in.w*transform.w,in.h*transform.h,
                transform.rotation+in.rotation};
        }
        return new float[]{transform.cx,transform.cy,transform.w,transform.h,
            transform.rotation};
    }
    void applyTargetRect(float cx,float cy,float w,float h,float rot){
        if(transform==null) return;
        w=Math.max(.02f,w); h=Math.max(.02f,h);
        if(transformInner>=0&&transformInner<transform.inners.size()){
            Inner in=transform.inners.get(transformInner);
            in.cx=.5f+(cx-transform.cx)/transform.w;
            in.cy=.5f+(cy-transform.cy)/transform.h;
            in.w=w/transform.w; in.h=h/transform.h;
            in.rotation=rot-transform.rotation;
        }else{
            transform.cx=cx; transform.cy=cy; transform.w=w; transform.h=h;
            transform.rotation=rot;
            transform.aspect=(h*canvasH)/(w*canvasW);
        }
        layoutLayers();
    }
    class TransformOverlay extends View {
        final Paint boxPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint handlePaint=new Paint(Paint.ANTI_ALIAS_FLAG);
        GestureDetector gestures; ScaleGestureDetector scaleGestures;
        int dragMode; float lastX,lastY,startAngle,startRotation,startDist;
        float[] startRect;
        TransformOverlay(Context c){
            super(c);
            boxPaint.setColor(Color.WHITE); boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(dp(2));
            handlePaint.setColor(Color.WHITE); handlePaint.setStyle(Paint.Style.FILL);
            scaleGestures=new ScaleGestureDetector(c,
                new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                    public boolean onScale(ScaleGestureDetector d){
                        float[] r=targetRect(); if(r==null) return false;
                        float f=d.getScaleFactor();
                        applyTargetRect(r[0],r[1],r[2]*f,r[3]*f,r[4]);
                        return true;
                    }
                });
            gestures=new GestureDetector(c,new GestureDetector.SimpleOnGestureListener(){
                public boolean onDoubleTap(MotionEvent e){ exitTransform(); return true; }
            });
        }
        float cxPx(){ float[] r=targetRect(); return r==null?getWidth()/2f:r[0]*getWidth(); }
        float cyPx(){ float[] r=targetRect(); return r==null?getHeight()/2f:r[1]*getHeight(); }
        float wPx(){ float[] r=targetRect(); return r==null?0:r[2]*getWidth(); }
        float hPx(){ float[] r=targetRect(); return r==null?0:r[3]*getHeight(); }
        float rot(){ float[] r=targetRect(); return r==null?0:r[4]; }
        PointF toLocal(float x,float y){
            if(transform==null) return new PointF(0,0);
            double rad=Math.toRadians(-rot());
            float dx=x-cxPx(), dy=y-cyPx();
            return new PointF((float)(dx*Math.cos(rad)-dy*Math.sin(rad)),
                              (float)(dx*Math.sin(rad)+dy*Math.cos(rad)));
        }
        PointF[] handlePoints(){
            if(transform==null) return new PointF[0];
            float hw=wPx()/2, hh=hPx()/2;
            float[][] local={{-hw,-hh},{0,-hh},{hw,-hh},{hw,0},
                             {hw,hh},{0,hh},{-hw,hh},{-hw,0}};
            PointF[] out=new PointF[8];
            double rad=Math.toRadians(rot());
            for(int i=0;i<8;i++) out[i]=new PointF(
                cxPx()+(float)(local[i][0]*Math.cos(rad)-local[i][1]*Math.sin(rad)),
                cyPx()+(float)(local[i][0]*Math.sin(rad)+local[i][1]*Math.cos(rad)));
            return out;
        }
        protected void onDraw(Canvas c){
            if(transform==null) return;
            PointF[] h=handlePoints(); if(h.length<8) return;
            for(int i=0;i<8;i+=2)
                c.drawLine(h[i].x,h[i].y,h[(i+2)%8].x,h[(i+2)%8].y,boxPaint);
            float r=dp(10);
            for(PointF p:h){
                c.drawRect(p.x-r,p.y-r,p.x+r,p.y+r,handlePaint);
                c.drawRect(p.x-r,p.y-r,p.x+r,p.y+r,boxPaint);
            }
            c.drawCircle(cxPx(),cyPx(),dp(4),handlePaint);
        }
        public boolean onTouchEvent(MotionEvent e){
            if(transform==null) return false;
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
            scaleGestures.onTouchEvent(e);
            if(transform==null) return true;
            if(e.getPointerCount()>1) return true;
            gestures.onTouchEvent(e);
            if(transform==null) return true; // double-tap confirm (0.02 Broadcaster crash)
            float x=e.getX(), y=e.getY();
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN: {
                    dragMode=0; startRect=targetRect();
                    PointF[] h=handlePoints(); float touchR=dp(28);
                    for(int i=0;i<8;i++)
                        if(Math.hypot(x-h[i].x,y-h[i].y)<=touchR){
                            dragMode=(i%2==0)?2:(i==3||i==7)?3:4; break; }
                    if(dragMode==0){
                        PointF p=toLocal(x,y);
                        boolean inside=Math.abs(p.x)<=wPx()/2&&Math.abs(p.y)<=hPx()/2;
                        dragMode=inside?1:5;
                    }
                    startDist=(float)Math.hypot(x-cxPx(),y-cyPx());
                    startAngle=(float)Math.toDegrees(Math.atan2(y-cyPx(),x-cxPx()));
                    startRotation=rot(); lastX=x; lastY=y; break; }
                case MotionEvent.ACTION_MOVE: {
                    if(transform==null||startRect==null){ dragMode=0; break; }
                    float[] r=targetRect(); if(r==null) break;
                    if(dragMode==1){
                        applyTargetRect(r[0]+(x-lastX)/getWidth(),
                            r[1]+(y-lastY)/getHeight(),r[2],r[3],r[4]);
                    }else if(dragMode==2){
                        float d=(float)Math.hypot(x-cxPx(),y-cyPx());
                        if(startDist>0){ float f=Math.max(.03f,d/startDist);
                            applyTargetRect(startRect[0],startRect[1],
                                startRect[2]*f,startRect[3]*f,r[4]); }
                    }else if(dragMode==3){
                        PointF p=toLocal(x,y);
                        applyTargetRect(r[0],r[1],Math.abs(p.x)*2/getWidth(),r[3],r[4]);
                    }else if(dragMode==4){
                        PointF p=toLocal(x,y);
                        applyTargetRect(r[0],r[1],r[2],Math.abs(p.y)*2/getHeight(),r[4]);
                    }else if(dragMode==5){
                        float a=(float)Math.toDegrees(Math.atan2(y-cyPx(),x-cxPx()));
                        applyTargetRect(r[0],r[1],r[2],r[3],startRotation+(a-startAngle));
                    }
                    lastX=x; lastY=y; break; }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: dragMode=0; break;
            }
            return true;
        }
    }

    // ---------- layers ----------
    String layerIcon(Layer l){
        switch(l.type){
            case "window": return "🪟 ";
            case "gallery": return "🖼️ ";
            case "text": return "🔤 ";
            case "solid": return "🟥 ";
            default: return "🖼 ";
        }
    }
    void refreshLayers(){
        if(layerList==null) return;
        layerList.removeAllViews();
        if(layers.isEmpty()){
            layerList.addView(tv("No layers yet.\nTap + Add.",14,LGREY,false)); return;
        }
        for(Layer l:layers){
            LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(6),dp(4),dp(6),dp(4));
            r.setBackground(roundBg(l==transform?ORANGE:(l==selected?ROWSEL:ROW),14));
            TextView name=tv(layerIcon(l)+l.name+
                ((l.type.equals("window")||l.type.equals("gallery"))&&l.fixed?" 🔒":""),
                15,l.visible?Color.WHITE:Color.GRAY,l==selected);
            name.setPadding(dp(6),dp(10),dp(6),dp(10));
            GestureDetector gd=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
                public boolean onDoubleTap(MotionEvent e){
                    if(transform==l&&transformInner<0) exitTransform();
                    else enterTransform(l,-1);
                    return true;
                }
                public boolean onSingleTapConfirmed(MotionEvent e){
                    selected=l; refreshLayers(); refreshProps(); return true; }
            });
            final float[] startY=new float[1]; final boolean[] dragging=new boolean[1];
            final float[] lastRaw={0,0}; final int[] origIdx={-1};
            name.setOnLongClickListener(view->{
                dragging[0]=true; origIdx[0]=layers.indexOf(l);
                startGhost(r,lastRaw[0],lastRaw[1]);
                toast("Drag up/down to rearrange"); return true;
            });
            name.setOnTouchListener((view,e)->{
                gd.onTouchEvent(e);
                lastRaw[0]=e.getRawX(); lastRaw[1]=e.getRawY();
                if(e.getAction()==MotionEvent.ACTION_DOWN) startY[0]=e.getRawY();
                if(dragging[0]&&e.getAction()==MotionEvent.ACTION_MOVE){
                    // Broadcaster style: swap in list only, no row rebuild
                    // mid-drag, so one drag crosses multiple layers.
                    float dy=e.getRawY()-startY[0]; int idx=layers.indexOf(l);
                    while(dy<-dp(40)&&idx>0){ Collections.swap(layers,idx,idx-1);
                        idx--; dy+=dp(40); startY[0]-=dp(40); }
                    while(dy>dp(40)&&idx<layers.size()-1){
                        Collections.swap(layers,idx,idx+1);
                        idx++; dy-=dp(40); startY[0]+=dp(40); }
                    moveGhost(e.getRawX(),e.getRawY());
                    shiftGhostSiblings(r,origIdx[0],idx,r.getHeight()+dp(6));
                    return true;
                }
                if(e.getAction()==MotionEvent.ACTION_UP
                        ||e.getAction()==MotionEvent.ACTION_CANCEL){
                    if(dragging[0]){ dragging[0]=false; endGhost(r); markDirty();
                        rebuildCanvas(); refreshLayers(); }
                }
                return false;
            });
            r.addView(name,lp(0,-2,1));
            Button eye=smallBtn(l.visible?"👁":"🙈",v->{
                l.visible=!l.visible; markDirty();
                if(!l.visible&&transform==l){ transform=null; transformInner=-1;
                    if(overlay!=null) overlay.setVisibility(View.GONE); }
                rebuildCanvas(); refreshLayers(); refreshProps();
                toast(l.visible?"Layer shown":"Layer hidden"); });
            LinearLayout.LayoutParams eyep=lp(dp(52),dp(46),0); eyep.rightMargin=dp(6);
            r.addView(eye,eyep);
            Button ham=smallBtn("☰",v->layerMenu(l));
            r.addView(ham,lp(dp(52),dp(46),0));
            LinearLayout.LayoutParams p=lp(-1,-2,0); p.bottomMargin=dp(6);
            layerList.addView(r,p);
        }
    }
    void layerMenu(Layer l){
        if(shortsMode&&l.name.equals("(Base Layer)")){
            toast("(Base Layer) is the screenshot — it stays at the bottom");
            return;
        }
        String[] items=
            new String[]{"Rename","Duplicate","Move up","Move down","Delete"};
        new AlertDialog.Builder(this).setTitle(l.name)
            .setItems(items,
            (d,w0)->{
                int w=w0;
                int idx=layers.indexOf(l);
                if(w==0){
                    LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
                    EditText e=dialogField(f,"Layer name",l.name);
                    new AlertDialog.Builder(this).setTitle("Rename layer").setView(f)
                        .setPositiveButton("Save",(dd,ww)->{
                            l.name=e.getText().toString().trim().isEmpty()?
                                l.name:e.getText().toString().trim();
                            markDirty(); refreshLayers(); refreshProps();
                        }).setNegativeButton("Cancel",null).show();
                }else if(w==1){
                    Layer copy=layerFromJson(layerToJson(l));
                    copy.name=l.name+" Copy";
                    copy.cx=Math.min(.95f,l.cx+.03f); copy.cy=Math.min(.95f,l.cy+.03f);
                    layers.add(Math.max(0,idx),copy); selected=copy; markDirty();
                    rebuildCanvas(); refreshLayers(); refreshProps();
                }else if(w==2&&idx>0){
                    Collections.swap(layers,idx,idx-1); markDirty();
                    rebuildCanvas(); refreshLayers();
                }else if(w==3&&idx<layers.size()-1){
                    Collections.swap(layers,idx,idx+1); markDirty();
                    rebuildCanvas(); refreshLayers();
                }else if(w==4) confirm("Delete layer?","Delete \""+l.name+"\"?",()->{
                    layers.remove(l);
                    if(selected==l)selected=null;
                    if(transform==l){ transform=null; transformInner=-1; }
                    markDirty(); rebuildCanvas(); refreshLayers(); refreshProps();
                });
            }).show();
    }
    void fitToScreen(Layer l){
        confirm("Fit to screen size?",
            "Resize \""+l.name+"\" to fit the "+canvasW+" × "+canvasH+
            " canvas? No stretching.",()->{
                float a=l.aspect>0?l.aspect:.5625f;
                float wf=Math.min(1f,(float)canvasH/(a*canvasW));
                l.w=wf; l.h=wf*a*canvasW/canvasH; l.cx=.5f; l.cy=.5f; l.rotation=0;
                markDirty(); layoutLayers(); refreshProps();
            });
    }

    // ---------- properties ----------
    void refreshProps(){
        if(propsInner==null) return;
        // keep scroll position when rebuilding the same layer's
        // properties (e.g. toggling an effect at the gallery bottom)
        final int keepScroll=(propsScroll!=null&&selected!=null
            &&selected==lastPropsLayer)?propsScroll.getScrollY():0;
        lastPropsLayer=selected;
        propsInner.removeAllViews();
        propsInner.addView(tv("Properties",17,ORANGE,true));
        if(selected==null){ propsInner.addView(tv("Select a layer.",14,LGREY,false)); return; }
        Layer l=selected;
        String kind=l.type.substring(0,1).toUpperCase()+l.type.substring(1);
        propsInner.addView(tv(kind+": "+l.name,14,Color.WHITE,false));
        if(l.type.equals("solid")) solidShapeColourProps(l); // shape first, colour below
        LinearLayout fr=row();
        Button fit=smallBtn("Fit to screen size (no stretching)",v->fitToScreen(l));
        fr.addView(fit,lp(0,dp(46),1));
        if(l.type.equals("window")||l.type.equals("gallery")){
            Button fix=smallBtn(l.fixed?"Unfix":"Fix",v->{
                l.fixed=!l.fixed; markDirty();
                if(l.fixed&&transform==l&&transformInner<0) exitTransform();
                rebuildCanvas(); refreshLayers(); refreshProps();
                toast(l.fixed?"Fixed — locked in place":"Unfixed — can move/resize");
            });
            LinearLayout.LayoutParams fp2=lp(dp(110),dp(46),0); fp2.leftMargin=dp(8);
            fr.addView(fix,fp2);
        }
        LinearLayout.LayoutParams frp=lp(-1,-2,0);
        frp.topMargin=dp(8); frp.bottomMargin=dp(8); propsInner.addView(fr,frp);
        propsInner.addView(tv("Opacity",14,LGREY,false));
        SeekBar op=new SeekBar(this); op.setMax(100); op.setProgress((int)(l.opacity*100));
        op.setOnSeekBarChangeListener(seek(v->{
            l.opacity=v/100f; layoutLayers(); markDirty(); }));
        propsInner.addView(op);
        if(l.type.equals("image")){
            Button rep=smallBtn("Replace image",v->{ replaceTarget=l; pickImage(REQ_REPLACE,null); });
            propsInner.addView(rep,lp(dp(220),dp(46),0));
            addFxProps(propsInner,l.fx,this::layoutLayers,this::refreshProps);
        }else if(l.type.equals("window")) windowProps(l);
        else if(l.type.equals("gallery")) galleryProps(l);
        else if(l.type.equals("text")) textProps(l);
        else if(l.type.equals("solid"))
            addFxProps(propsInner,l.fx,this::layoutLayers,this::refreshProps);
        Button del=smallBtn("Remove layer",v->confirm("Delete layer?",
            "Delete \""+l.name+"\"?",()->{
                layers.remove(l); if(selected==l)selected=null;
                if(transform==l){ transform=null; transformInner=-1; }
                markDirty(); rebuildCanvas(); refreshLayers(); refreshProps();
            }));
        LinearLayout.LayoutParams p=lp(dp(220),dp(46),0); p.topMargin=dp(10);
        propsInner.addView(del,p);
        if(keepScroll>0&&propsScroll!=null)
            propsScroll.post(()->propsScroll.scrollTo(0,keepScroll));
    }
    // Colour swatches + hex, shared by effects / text / solids.
    void colorProps(LinearLayout parent,String label,
                    java.util.function.IntSupplier get,
                    java.util.function.IntConsumer set,
                    Runnable onChange,Runnable rebuild){
        parent.addView(tv(label,14,LGREY,false));
        LinearLayout sw=row();
        for(int col:PRESET_COLORS){
            Button b=new Button(this); b.setText(get.getAsInt()==col?"✓":"");
            b.setTextColor(col==Color.WHITE||col==Color.YELLOW?Color.BLACK:Color.WHITE);
            b.setBackground(roundStroke(col,get.getAsInt()==col?ORANGE:Color.GRAY,10));
            b.setOnClickListener(v->{ set.accept(col); markDirty();
                onChange.run(); rebuild.run(); });
            LinearLayout.LayoutParams sp=lp(dp(40),dp(40),0); sp.rightMargin=dp(4);
            sw.addView(b,sp);
        }
        HorizontalScrollView hsv=new HorizontalScrollView(this); hsv.addView(sw);
        parent.addView(hsv);
        LinearLayout hr=row(); hr.setGravity(Gravity.CENTER_VERTICAL);
        EditText hex=new EditText(this);
        hex.setText(String.format("#%06X",get.getAsInt()&0xFFFFFF));
        hex.setSingleLine(true); hex.setTextColor(Color.WHITE);
        hex.setBackground(roundStroke(Color.rgb(48,42,70),ORANGE,10));
        hex.setPadding(dp(8),dp(4),dp(8),dp(4));
        hr.addView(hex,lp(dp(140),-2,0));
        Button apply=smallBtn("Apply hex",v->{
            try{ set.accept(Color.parseColor(hex.getText().toString().trim()));
                markDirty(); onChange.run(); rebuild.run(); }
            catch(Exception ex){ toast("Use #RRGGBB"); }
        });
        LinearLayout.LayoutParams ap=lp(-2,-2,0); ap.leftMargin=dp(8); hr.addView(apply,ap);
        parent.addView(hr);
    }
    // Dropdown-style button opening a list (shape / font / align).
    Button dropdownBtn(String label,String[] items,int sel,
                       java.util.function.IntConsumer pick){
        Button b=smallBtn(label+": "+items[Math.max(0,Math.min(sel,items.length-1))]+"  ▾",
            v->new AlertDialog.Builder(this).setTitle(label)
                .setItems(items,(d,w)->pick.accept(w)).show());
        b.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        b.setPadding(dp(14),dp(8),dp(14),dp(8));
        return b;
    }
    // Solids: shape dropdown is the first option on top, colour below it.
    void solidShapeColourProps(Layer l){
        int sel=0;
        for(int i=0;i<SHAPE_KEYS.length;i++) if(SHAPE_KEYS[i].equals(l.shape)) sel=i;
        Button shapeBtn=dropdownBtn("Shape",SHAPE_NAMES,sel,w->{
            l.shape=SHAPE_KEYS[w]; markDirty(); layoutLayers(); refreshProps();
        });
        LinearLayout.LayoutParams shp=lp(-1,dp(50),0);
        shp.topMargin=dp(8); shp.bottomMargin=dp(8);
        propsInner.addView(shapeBtn,shp);
        colorProps(propsInner,"Colour",()->l.solidColor,
            c->{ l.solidColor=c; },this::layoutLayers,this::refreshProps);
        propsInner.addView(tv(
            "The solid fills its transformed area (rectangle covers the whole selection). Double-tap to transform.",
            12,LGREY,false));
    }
    // Text properties: editable text, font, colour, size, bold/italic,
    // alignment, then all the image effects.
    void textProps(Layer l){
        TextView t=tv("Text",16,ORANGE,true); t.setPadding(0,dp(12),0,dp(2));
        propsInner.addView(t);
        EditText et=new EditText(this);
        et.setText(l.text); et.setTextColor(Color.WHITE); et.setTextSize(18);
        et.setBackground(roundStroke(Color.rgb(48,42,70),ORANGE,10));
        et.setPadding(dp(10),dp(8),dp(10),dp(8));
        et.setMinLines(1); et.setMaxLines(4);
        et.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){
                l.text=a.toString();
                if(l.name.equals("Text")||l.name.startsWith("Text:"))
                    l.name=a.toString().trim().isEmpty()?"Text":
                        "Text: "+a.toString().trim().split("\n")[0];
                markDirty(); layoutLayers();
            }
            public void afterTextChanged(android.text.Editable e){}
        });
        propsInner.addView(et,lp(-1,-2,0));
        String[] fontNames=allFontNames();
        int fsel=0;
        for(int i=0;i<fontNames.length;i++) if(fontNames[i].equals(l.font)) fsel=i;
        Button fontBtn=dropdownBtn("Font",fontNames,fsel,w->{
            l.font=fontNames[w]; markDirty(); layoutLayers(); refreshProps();
        });
        LinearLayout.LayoutParams fbp=lp(-1,dp(50),0);
        fbp.topMargin=dp(8); fbp.bottomMargin=dp(4);
        propsInner.addView(fontBtn,fbp);
        // preview the chosen font on the button itself
        fontBtn.setTypeface(fontTypeface(l.font,l.bold,l.italic));
        colorProps(propsInner,"Font colour",()->l.textColor,
            c->{ l.textColor=c; },this::layoutLayers,this::refreshProps);
        TextView sz=tv("Font size: "+Math.round(l.textSize)+" px",14,LGREY,false);
        propsInner.addView(sz);
        SeekBar ss=new SeekBar(this); ss.setMax(400);
        ss.setProgress((int)Math.min(400,l.textSize));
        ss.setOnSeekBarChangeListener(seek(v->{
            l.textSize=Math.max(16,v); sz.setText("Font size: "+v+" px");
            layoutLayers(); markDirty(); }));
        propsInner.addView(ss);
        LinearLayout br=row();
        br.addView(check("Bold",l.bold,on->{
            l.bold=on; markDirty(); layoutLayers(); refreshProps(); }));
        CheckBox it=check("Italic",l.italic,on->{
            l.italic=on; markDirty(); layoutLayers(); refreshProps(); });
        LinearLayout.LayoutParams itp=lp(-2,-2,0); itp.leftMargin=dp(16);
        br.addView(it,itp);
        propsInner.addView(br);
        Button alignBtn=dropdownBtn("Align",
            new String[]{"Left","Centre","Right"},l.align,w->{
                l.align=w; markDirty(); layoutLayers(); refreshProps();
            });
        LinearLayout.LayoutParams alp=lp(-1,dp(50),0);
        alp.topMargin=dp(6); alp.bottomMargin=dp(4);
        propsInner.addView(alignBtn,alp);
        addFxProps(propsInner,l.fx,this::layoutLayers,this::refreshProps);
    }
    // All effect controls for one image: Outer Glow (all around, above
    // shadow), Outline, 2nd Outline, Drop Shadow (below). onChange =
    // redraw; rebuild = re-show controls (toggle/colour changes).
    void addFxProps(LinearLayout parent,Fx fx,Runnable onChange,Runnable rebuild){
        effectProps(parent,"Outer Glow",fx.glow,false,onChange,rebuild);
        effectProps(parent,"Outline",fx.outline,false,onChange,rebuild);
        effectProps(parent,"2nd Outline (over Outline)",fx.outline2,false,onChange,rebuild);
        effectProps(parent,"Drop Shadow",fx.shadow,true,onChange,rebuild);
    }
    void effectProps(LinearLayout parent,String label,Effect e,boolean isShadow,
                     Runnable onChange,Runnable rebuild){
        TextView t=tv(label,16,ORANGE,true); t.setPadding(0,dp(12),0,dp(2));
        parent.addView(t);
        parent.addView(check(label+" on",e.on,on->{
            e.on=on; markDirty(); onChange.run(); rebuild.run(); }));
        if(!e.on) return;
        String sizeLabel=isShadow?"Shadow size":label.equals("Outer Glow")?
            "Glow size":"Thickness";
        TextView th=tv(sizeLabel+": "+Math.round(e.thickness)+" px",14,LGREY,false);
        parent.addView(th);
        SeekBar ts=new SeekBar(this); ts.setMax(80);
        ts.setProgress((int)Math.min(80,e.thickness));
        ts.setOnSeekBarChangeListener(seek(v->{
            e.thickness=Math.max(1,v); th.setText(sizeLabel+": "+v+" px");
            onChange.run(); markDirty(); }));
        parent.addView(ts);
        if(isShadow){
            TextView dl=tv("Distance below: "+Math.round(e.dist)+" px",14,LGREY,false);
            parent.addView(dl);
            SeekBar ds=new SeekBar(this); ds.setMax(80);
            ds.setProgress((int)Math.min(80,e.dist));
            ds.setOnSeekBarChangeListener(seek(v->{
                e.dist=v; dl.setText("Distance below: "+v+" px");
                onChange.run(); markDirty(); }));
            parent.addView(ds);
        }
        colorProps(parent,"Colour",()->e.color,c->{ e.color=c; },
            onChange,rebuild);
        parent.addView(tv("Effect opacity",14,LGREY,false));
        SeekBar os=new SeekBar(this); os.setMax(100); os.setProgress((int)(e.opacity*100));
        os.setOnSeekBarChangeListener(seek(v->{
            e.opacity=v/100f; onChange.run(); markDirty(); }));
        parent.addView(os);
    }
    // Window inner image Properties pop-up: preview at the top showing
    // the effect live, controls below, Done saves, Cancel discards.
    // Preview is a pre-rendered bitmap in an ImageView (the old custom
    // View onDraw could come up blank in the dialog on Cat's tablet).
    Bitmap innerPreviewBitmap(Layer win,Inner in,Fx work,float opacity){
        Bitmap bmp=null;
        if(in.uri!=null&&!in.uri.isEmpty()) bmp=decode(Uri.parse(in.uri),800);
        if(bmp==null) bmp=in.bmp;
        int W=760,H=460;
        Bitmap out=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        c.drawColor(Color.rgb(24,24,30));
        if(bmp==null){ drawPlaceholder(c,W,H,"No image"); return out; }
        float sc=Math.min((W-48f)/bmp.getWidth(),(H-48f)/bmp.getHeight());
        float dw=bmp.getWidth()*sc, dh=bmp.getHeight()*sc;
        float unit=dw/Math.max(1f,in.w*win.w*canvasW);
        drawImageWithEffects(c,bmp,work,opacity,
            (W-dw)/2,(H-dh)/2,dw,dh,Math.max(.05f,Math.min(4f,unit)));
        return out;
    }
    void windowInnerProps(Layer win,Inner in){
        final Fx work=in.fx.copy();
        final float[] workOpacity={in.opacity};
        LinearLayout box=col(); box.setPadding(dp(16),dp(10),dp(16),dp(6));
        box.setBackgroundColor(PANEL);
        final ImageView preview=new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackgroundColor(Color.rgb(24,24,30));
        preview.setImageBitmap(innerPreviewBitmap(win,in,work,workOpacity[0]));
        box.addView(preview,lp(-1,dp(260),0));
        ScrollView sv=new ScrollView(this);
        LinearLayout controls=col(); sv.addView(controls);
        box.addView(sv,lp(-1,dp(400),0));
        Runnable refreshPreview=()->
            preview.setImageBitmap(
                innerPreviewBitmap(win,in,work,workOpacity[0]));
        // rebuild controls in place (toggle/colour), keep preview live
        final Runnable[] rebuildRef=new Runnable[1];
        rebuildRef[0]=()->{
            controls.removeAllViews();
            controls.addView(tv("Image opacity",14,LGREY,false));
            SeekBar os=new SeekBar(this); os.setMax(100);
            os.setProgress((int)(workOpacity[0]*100));
            os.setOnSeekBarChangeListener(seek(v->{
                workOpacity[0]=v/100f; refreshPreview.run(); }));
            controls.addView(os);
            addFxProps(controls,work,refreshPreview,rebuildRef[0]);
            refreshPreview.run();
        };
        rebuildRef[0].run();
        AlertDialog dlg=new AlertDialog.Builder(this)
            .setTitle("Properties — "+in.name)
            .setView(box)
            .setPositiveButton("Done",(d,w)->{
                in.fx=work; in.opacity=workOpacity[0]; markDirty();
                rebuildCanvas(); refreshProps();
                toast("Saved "+in.name+" properties");
            })
            .setNegativeButton("Cancel",null)
            .create();
        dlg.show();
        // re-render once the dialog is actually on screen, belt and braces
        preview.post(refreshPreview);
    }
    // 4-per-row thumbnail grid cell shared by Window/Gallery properties.
    LinearLayout thumbCell(Bitmap bmp,String label,boolean chosen,boolean vis){
        LinearLayout cell=col(); cell.setPadding(dp(4),dp(4),dp(4),dp(4));
        cell.setBackground(roundStroke(chosen?Color.rgb(140,70,0):ROW,chosen?ORANGE:Color.GRAY,12));
        ImageView iv=new ImageView(this);
        if(bmp!=null) iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAlpha(vis?1f:.35f);
        iv.setBackground(roundBg(Color.BLACK,8));
        cell.addView(iv,lp(-1,dp(64),0));
        TextView nm=tv((chosen?"✓ ":"")+label,11,vis?Color.WHITE:Color.GRAY,chosen);
        nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cell.addView(nm);
        return cell;
    }
    GridLayout thumbGrid(){
        GridLayout g=new GridLayout(this); g.setColumnCount(4); return g;
    }
    GridLayout.LayoutParams cellParams(){
        GridLayout.LayoutParams gp=new GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED,1f),
            GridLayout.spec(GridLayout.UNDEFINED));
        gp.width=0; gp.height=GridLayout.LayoutParams.WRAP_CONTENT;
        gp.setMargins(dp(3),dp(3),dp(3),dp(3));
        return gp;
    }
    void windowProps(Layer l){
        TextView t=tv("Window layers (masked inside)",16,ORANGE,true);
        t.setPadding(0,dp(12),0,dp(4)); propsInner.addView(t);
        LinearLayout r0=row();
        r0.addView(smallBtn("+ Add images",v->pickImage(REQ_WINDOW_IMG,l)));
        propsInner.addView(r0);
        propsInner.addView(tv(
            "Layers inside the window, listed below. Tap to select, long-press and drag up/down to sort. Eye shows/hides, ☰ for more.",
            12,LGREY,false));
        if(l.inners.isEmpty())
            propsInner.addView(tv("No images in window yet.",13,LGREY,false));
        for(int i=0;i<l.inners.size();i++){
            Inner in=l.inners.get(i); final int idx=i;
            if(in.bmp==null&&in.uri!=null&&!in.uri.isEmpty())
                in.bmp=decode(Uri.parse(in.uri),320);
            boolean sel=idx==l.innerSel;
            LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(6),dp(4),dp(6),dp(4));
            r.setBackground(roundStroke(sel?ROWSEL:ROW,sel?ORANGE:Color.GRAY,14));
            ImageView iv=new ImageView(this);
            if(in.bmp!=null) iv.setImageBitmap(in.bmp);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setAlpha(in.visible?1f:.35f);
            iv.setBackground(roundBg(Color.BLACK,8));
            r.addView(iv,lp(dp(64),dp(46),0));
            TextView name=tv(in.name,15,in.visible?Color.WHITE:Color.GRAY,sel);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(dp(8),dp(10),dp(6),dp(10));
            r.addView(name,lp(0,-2,1));
            View.OnClickListener select=v->{
                l.innerSel=l.inners.indexOf(in); refreshProps(); };
            iv.setOnClickListener(select); name.setOnClickListener(select);
            // Long-press drag up/down to sort (layers inside window),
            // swap in list only, no row rebuild mid-drag.
            final float[] startY=new float[1]; final boolean[] dragging=new boolean[1];
            final float[] lastRaw={0,0}; final int[] origIdx={-1};
            View.OnLongClickListener longDrag=view->{
                dragging[0]=true; l.innerSel=l.inners.indexOf(in);
                origIdx[0]=l.innerSel;
                startGhost(r,lastRaw[0],lastRaw[1]);
                toast("Drag up/down to sort"); return true;
            };
            iv.setOnLongClickListener(longDrag);
            name.setOnLongClickListener(longDrag);
            View.OnTouchListener dragTouch=(view,e)->{
                lastRaw[0]=e.getRawX(); lastRaw[1]=e.getRawY();
                if(e.getAction()==MotionEvent.ACTION_DOWN) startY[0]=e.getRawY();
                if(dragging[0]&&e.getAction()==MotionEvent.ACTION_MOVE){
                    float dy=e.getRawY()-startY[0]; int cur=l.inners.indexOf(in);
                    while(dy<-dp(48)&&cur>0){
                        Collections.swap(l.inners,cur,cur-1);
                        cur--; dy+=dp(48); startY[0]-=dp(48); }
                    while(dy>dp(48)&&cur>=0&&cur<l.inners.size()-1){
                        Collections.swap(l.inners,cur,cur+1);
                        cur++; dy-=dp(48); startY[0]+=dp(48); }
                    l.innerSel=cur;
                    moveGhost(e.getRawX(),e.getRawY());
                    shiftGhostSiblings(r,origIdx[0],cur,r.getHeight()+dp(6));
                    return true;
                }
                if(e.getAction()==MotionEvent.ACTION_UP
                        ||e.getAction()==MotionEvent.ACTION_CANCEL){
                    if(dragging[0]){ dragging[0]=false; endGhost(r); markDirty();
                        rebuildCanvas(); refreshProps(); }
                }
                return false;
            };
            iv.setOnTouchListener(dragTouch);
            name.setOnTouchListener(dragTouch);
            Button eye=smallBtn(in.visible?"👁":"🙈",v->{
                in.visible=!in.visible; markDirty();
                rebuildCanvas(); refreshProps();
                toast(in.visible?"Shown":"Hidden"); });
            LinearLayout.LayoutParams eyep=lp(dp(52),dp(46),0); eyep.rightMargin=dp(6);
            r.addView(eye,eyep);
            Button ham=smallBtn("☰",v->windowInnerMenu(l,in));
            r.addView(ham,lp(dp(52),dp(46),0));
            LinearLayout.LayoutParams rp=lp(-1,-2,0); rp.bottomMargin=dp(6);
            propsInner.addView(r,rp);
        }
        if(l.innerSel>=0&&l.innerSel<l.inners.size()){
            Inner in=l.inners.get(l.innerSel);
            Button tr=smallBtn("Transform selected image",
                v->enterTransform(l,l.inners.indexOf(in)));
            LinearLayout.LayoutParams trp=lp(dp(280),dp(46),0); trp.topMargin=dp(8);
            propsInner.addView(tr,trp);
            propsInner.addView(tv("Selected window image opacity",14,LGREY,false));
            SeekBar os=new SeekBar(this); os.setMax(100);
            os.setProgress((int)(in.opacity*100));
            os.setOnSeekBarChangeListener(seek(v->{
                in.opacity=v/100f; layoutLayers(); markDirty(); }));
            propsInner.addView(os);
        }
    }
    void windowInnerMenu(Layer l,Inner in){
        new AlertDialog.Builder(this).setTitle(in.name)
            .setItems(new String[]{"Transform","Properties","Rename","Duplicate",
                "Move up","Move down","Delete"},(d,w)->{
                int idx=l.inners.indexOf(in); if(idx<0) return;
                if(w==0) enterTransform(l,idx);
                else if(w==1) windowInnerProps(l,in);
                else if(w==2){
                    LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
                    EditText e=dialogField(f,"Layer name",in.name);
                    new AlertDialog.Builder(this).setTitle("Rename layer").setView(f)
                        .setPositiveButton("Save",(dd,ww)->{
                            in.name=e.getText().toString().trim().isEmpty()?
                                in.name:e.getText().toString().trim();
                            markDirty(); refreshProps();
                        }).setNegativeButton("Cancel",null).show();
                }else if(w==3){
                    Inner copy=new Inner();
                    copy.name=in.name+" Copy"; copy.uri=in.uri;
                    copy.cx=in.cx; copy.cy=in.cy; copy.w=in.w; copy.h=in.h;
                    copy.rotation=in.rotation; copy.opacity=in.opacity;
                    copy.aspect=in.aspect; copy.visible=in.visible; copy.bmp=in.bmp;
                    copy.fx=in.fx.copy();
                    l.inners.add(idx,copy); l.innerSel=idx; markDirty();
                    rebuildCanvas(); refreshProps();
                }else if(w==4&&idx>0){
                    Collections.swap(l.inners,idx,idx-1); l.innerSel=idx-1;
                    markDirty(); rebuildCanvas(); refreshProps();
                }else if(w==5&&idx<l.inners.size()-1){
                    Collections.swap(l.inners,idx,idx+1); l.innerSel=idx+1;
                    markDirty(); rebuildCanvas(); refreshProps();
                }else if(w==6) confirm("Delete window image?",
                    "Delete \""+in.name+"\" from this window?",()->{
                        int c=l.inners.indexOf(in); if(c<0) return;
                        l.inners.remove(c);
                        l.innerSel=l.inners.isEmpty()?-1:
                            Math.min(c,l.inners.size()-1);
                        markDirty(); rebuildCanvas(); refreshProps(); });
            }).show();
    }
    // Gallery properties: list like Window layers (small thumbnail + name),
    // but NO eye and NO inner transform — only the 1 highlighted/selected
    // image shows on canvas, scaling with the whole gallery area.
    void galleryProps(Layer l){
        ensureGallery(l);
        TextView t=tv("Gallery images",16,ORANGE,true);
        t.setPadding(0,dp(12),0,dp(4)); propsInner.addView(t);
        propsInner.addView(tv(l.gallery.size()+" images saved in project"+
            (l.galleryChosen>=0?", showing "+galleryName(l,l.galleryChosen):"")+
            " — only the highlighted image shows",14,LGREY,false));
        LinearLayout r0=row();
        r0.addView(smallBtn("+ Add images",v->pickGalleryMulti(l)));
        propsInner.addView(r0);
        propsInner.addView(tv(
            "Tap an image to select it — only 1 selected (highlighted) and only that image shows, scaling with the gallery. Long-press and drag up/down to sort. ☰ for rename/duplicate/delete.",
            12,LGREY,false));
        if(l.gallery.isEmpty())
            propsInner.addView(tv("No images in gallery yet — tap + Add images.",13,LGREY,false));
        for(int i=0;i<l.gallery.size();i++){
            final int idx=i; final String uri=l.gallery.get(i);
            boolean sel=idx==l.galleryChosen;
            LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(6),dp(4),dp(6),dp(4));
            r.setBackground(roundStroke(sel?ROWSEL:ROW,sel?ORANGE:Color.GRAY,14));
            ImageView iv=new ImageView(this);
            Bitmap thumb=decode(Uri.parse(uri),320);
            if(thumb!=null) iv.setImageBitmap(thumb);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(roundBg(Color.BLACK,8));
            r.addView(iv,lp(dp(64),dp(46),0));
            TextView name=tv((sel?"✓ ":"")+galleryName(l,idx),15,Color.WHITE,sel);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(dp(8),dp(10),dp(6),dp(10));
            r.addView(name,lp(0,-2,1));
            View.OnClickListener select=v->{
                if(idx<0||idx>=l.gallery.size()) return;
                l.galleryChosen=idx; l.bmp=null; markDirty();
                rebuildCanvas(); refreshProps(); };
            iv.setOnClickListener(select); name.setOnClickListener(select);
            r.setOnClickListener(select);
            // Long-press drag up/down to sort, swap in list only,
            // no row rebuild mid-drag (same as Window layers).
            final float[] startY=new float[1]; final boolean[] dragging=new boolean[1];
            final int[] cur={idx}; final float[] lastRaw={0,0};
            View.OnLongClickListener longDrag=view->{
                dragging[0]=true; cur[0]=idx;
                startGhost(r,lastRaw[0],lastRaw[1]);
                toast("Drag up/down to sort"); return true;
            };
            iv.setOnLongClickListener(longDrag);
            name.setOnLongClickListener(longDrag);
            View.OnTouchListener dragTouch=(view,e)->{
                lastRaw[0]=e.getRawX(); lastRaw[1]=e.getRawY();
                if(e.getAction()==MotionEvent.ACTION_DOWN) startY[0]=e.getRawY();
                if(dragging[0]&&e.getAction()==MotionEvent.ACTION_MOVE){
                    float dy=e.getRawY()-startY[0];
                    while(dy<-dp(48)&&cur[0]>0){
                        swapGallery(l,cur[0],cur[0]-1);
                        cur[0]--; dy+=dp(48); startY[0]-=dp(48); }
                    while(dy>dp(48)&&cur[0]>=0&&cur[0]<l.gallery.size()-1){
                        swapGallery(l,cur[0],cur[0]+1);
                        cur[0]++; dy-=dp(48); startY[0]+=dp(48); }
                    moveGhost(e.getRawX(),e.getRawY());
                    shiftGhostSiblings(r,idx,cur[0],r.getHeight()+dp(6));
                    return true;
                }
                if(e.getAction()==MotionEvent.ACTION_UP
                        ||e.getAction()==MotionEvent.ACTION_CANCEL){
                    if(dragging[0]){ dragging[0]=false; endGhost(r);
                        l.bmp=null; markDirty();
                        rebuildCanvas(); refreshProps(); }
                }
                return false;
            };
            iv.setOnTouchListener(dragTouch);
            name.setOnTouchListener(dragTouch);
            Button ham=smallBtn("☰",v->galleryMenu(l,idx));
            r.addView(ham,lp(dp(52),dp(46),0));
            LinearLayout.LayoutParams rp=lp(-1,-2,0); rp.bottomMargin=dp(6);
            propsInner.addView(r,rp);
        }
        // Effects at the bottom of the gallery, for the active image
        if(l.galleryChosen>=0&&l.galleryChosen<l.gallery.size()){
            TextView et=tv("Effects — "+galleryName(l,l.galleryChosen)+
                " (active image)",16,ORANGE,true);
            et.setPadding(0,dp(14),0,dp(2)); propsInner.addView(et);
            propsInner.addView(tv(
                "These apply to the highlighted image above and scale with the gallery.",
                12,LGREY,false));
            addFxProps(propsInner,galleryFxOf(l),
                this::layoutLayers,this::refreshProps);
        }
    }
    void galleryMenu(Layer l,int idx){
        if(idx<0||idx>=l.gallery.size()) return;
        new AlertDialog.Builder(this).setTitle(galleryName(l,idx))
            .setItems(new String[]{"Select","Rename","Duplicate",
                "Move up","Move down","Delete"},(d,w)->{
                if(idx<0||idx>=l.gallery.size()) return;
                if(w==0){
                    l.galleryChosen=idx; l.bmp=null; markDirty();
                    rebuildCanvas(); refreshProps();
                }else if(w==1){
                    LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
                    EditText e=dialogField(f,"Image name",galleryName(l,idx));
                    new AlertDialog.Builder(this).setTitle("Rename image").setView(f)
                        .setPositiveButton("Save",(dd,ww)->{
                            ensureGallery(l);
                            String n=e.getText().toString().trim();
                            if(!n.isEmpty()&&idx<l.galleryNames.size())
                                l.galleryNames.set(idx,n);
                            markDirty(); refreshProps();
                        }).setNegativeButton("Cancel",null).show();
                }else if(w==2){
                    ensureGallery(l);
                    l.gallery.add(idx,l.gallery.get(idx));
                    l.galleryVisible.add(idx,true);
                    l.galleryFx.add(idx,l.galleryFx.get(idx+1).copy());
                    l.galleryNames.add(idx,galleryName(l,idx+1)+" Copy");
                    l.galleryChosen=idx; l.bmp=null; markDirty();
                    rebuildCanvas(); refreshProps();
                }else if(w==3&&idx>0){
                    swapGallery(l,idx,idx-1); l.bmp=null; markDirty();
                    rebuildCanvas(); refreshProps();
                }else if(w==4&&idx<l.gallery.size()-1){
                    swapGallery(l,idx,idx+1); l.bmp=null; markDirty();
                    rebuildCanvas(); refreshProps();
                }else if(w==5) confirm("Delete gallery image?",
                    "Delete \""+galleryName(l,idx)+"\" from this gallery?",()->{
                        if(idx<0||idx>=l.gallery.size()) return;
                        l.gallery.remove(idx);
                        if(idx<l.galleryVisible.size()) l.galleryVisible.remove(idx);
                        if(idx<l.galleryNames.size()) l.galleryNames.remove(idx);
                        if(idx<l.galleryFx.size()) l.galleryFx.remove(idx);
                        if(l.galleryChosen==idx)
                            l.galleryChosen=l.gallery.isEmpty()?-1:
                                Math.min(idx,l.gallery.size()-1);
                        else if(l.galleryChosen>idx) l.galleryChosen--;
                        ensureGallery(l);
                        l.bmp=null; markDirty(); rebuildCanvas(); refreshProps(); });
            }).show();
    }
    void swapGallery(Layer l,int a,int b){
        ensureGallery(l);
        Collections.swap(l.gallery,a,b);
        Collections.swap(l.galleryVisible,a,b);
        Collections.swap(l.galleryNames,a,b);
        Collections.swap(l.galleryFx,a,b);
        if(l.galleryChosen==a) l.galleryChosen=b;
        else if(l.galleryChosen==b) l.galleryChosen=a;
    }
    // ---------- video screenshot (trimmer-like, one marker) ----------
    void showVideoSnap(){
        screen="video";
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(20),dp(14),dp(20),dp(14));
        TextView h=tv("Video Screenshot — scrub to the frame, Snap",22,ORANGE,true);
        m.addView(h);
        videoView=new VideoView(this);
        videoView.setVideoURI(videoUri);
        FrameLayout vf=new FrameLayout(this); vf.setBackgroundColor(Color.BLACK);
        vf.addView(videoView,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        m.addView(vf,lp(-1,0,1));
        timeLabel=tv("0:00 / 0:00",15,Color.WHITE,true);
        timeLabel.setGravity(Gravity.CENTER); m.addView(timeLabel);
        scrub=new SeekBar(this); scrub.setMax(1000);
        scrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int v,boolean u){
                if(u&&videoView!=null&&videoView.getDuration()>0){
                    int pos=(int)(videoView.getDuration()*v/1000f);
                    videoView.seekTo(pos); updateTimeLabel(pos);
                }
            }
            public void onStartTrackingTouch(SeekBar s){ scrubbing=true; }
            public void onStopTrackingTouch(SeekBar s){ scrubbing=false; }
        });
        m.addView(scrub);
        LinearLayout br=row(); br.setGravity(Gravity.CENTER);
        Button play=btn("▶ Play",v->{
            if(videoView.isPlaying()){ videoView.pause(); videoPlaying=false; }
            else{ videoView.start(); videoPlaying=true; }
            ((Button)v).setText(videoPlaying?"⏸ Pause":"▶ Play");
        });
        Button snap=btn("📸 Snap",v->snapFrame());
        Button done=btn("Done",v->{
            if(videoView!=null) videoView.stopPlayback();
            videoPlaying=false; showEditor();
        });
        br.addView(play,lp(dp(180),dp(58),0));
        LinearLayout.LayoutParams s1=lp(dp(180),dp(58),0); s1.leftMargin=dp(12);
        br.addView(snap,s1);
        LinearLayout.LayoutParams s2=lp(dp(180),dp(58),0); s2.leftMargin=dp(12);
        br.addView(done,s2);
        m.addView(br);
        m.addView(tv("Snap adds the frame to your thumbnail and stays here for more snaps. Done returns to the editor.",
            13,LGREY,false));
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
        videoView.setOnPreparedListener(mp->{
            videoView.seekTo(1); updateTimeLabel(0); startVideoTick(); });
    }
    String fmtTime(int ms){
        int s=Math.max(0,ms/1000);
        return (s/60)+":"+String.format("%02d",s%60);
    }
    void updateTimeLabel(int pos){
        if(timeLabel!=null&&videoView!=null)
            timeLabel.setText(fmtTime(pos)+" / "+fmtTime(Math.max(0,videoView.getDuration())));
    }
    void startVideoTick(){
        if(videoTick!=null) ui.removeCallbacks(videoTick);
        videoTick=()->{
            if(screen.equals("video")&&videoView!=null){
                int dur=videoView.getDuration(), pos=videoView.getCurrentPosition();
                if(dur>0&&!scrubbing){ scrub.setProgress((int)(1000f*pos/dur)); updateTimeLabel(pos); }
                ui.postDelayed(videoTick,200);
            }
        };
        ui.post(videoTick);
    }
    void snapFrame(){
        if(videoView==null||videoUri==null) return;
        int pos=videoView.getCurrentPosition();
        new Thread(()->{
            Bitmap frame=null;
            try{
                MediaMetadataRetriever r=new MediaMetadataRetriever();
                r.setDataSource(this,videoUri);
                frame=r.getFrameAtTime(pos*1000L,MediaMetadataRetriever.OPTION_CLOSEST);
                r.release();
            }catch(Exception e){}
            if(frame==null){ ui.post(()->toast("Could not grab frame")); return; }
            Uri saved=saveBitmapToDcim(frame,DCIM+"/Screenshots",
                "snap-"+System.currentTimeMillis()+".png",Bitmap.CompressFormat.PNG);
            final Bitmap f=frame;
            ui.post(()->{
                Layer l=new Layer(); l.type="image";
                l.name="Screenshot "+fmtTime(pos);
                l.uri=saved!=null?saved.toString():"";
                l.bmp=f; l.aspect=(float)f.getHeight()/f.getWidth();
                sizeFromAspect(l,.6f);
                layers.add(0,l); selected=l; markDirty();
                toast(saved!=null?"Snapped into thumbnail":"Snapped (save to DCIM failed)");
            });
        }).start();
    }
    Uri saveBitmapToDcim(Bitmap bmp,String relPath,String name,Bitmap.CompressFormat fmt){
        try{
            ContentValues v=new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME,name);
            v.put(MediaStore.Images.Media.MIME_TYPE,
                fmt==Bitmap.CompressFormat.PNG?"image/png":"image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH,relPath);
            Uri uri=getContentResolver().insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v);
            if(uri==null) return null;
            try(OutputStream out=getContentResolver().openOutputStream(uri)){
                bmp.compress(fmt,95,out);
            }
            return uri;
        }catch(Exception e){ return null; }
    }

    // ---------- export ----------
    void exportDialog(){
        new AlertDialog.Builder(this).setTitle("Export")
            .setItems(new String[]{"PSD","CSP","OCTHUMB","PNG","JPG"},
            (d,w)->exportFormat(w)).show();
    }
    void exportFormat(int w){
        if(w==2) exportOcthumb();
        else if(w==3) exportThumbnail(true);
        else if(w==4) exportThumbnail(false);
        else exportLayered(w==0);
    }
    // Flattened composite at canvas size.
    Bitmap renderComposite(boolean blackBg){
        Bitmap out=Bitmap.createBitmap(canvasW,canvasH,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        if(blackBg) c.drawColor(Color.BLACK);
        for(int i=layers.size()-1;i>=0;i--){
            Layer l=layers.get(i);
            float w=l.w*canvasW, h=l.h*canvasH;
            float x=l.cx*canvasW-w/2, y=l.cy*canvasH-h/2;
            c.save();
            c.rotate(l.rotation,l.cx*canvasW,l.cy*canvasH);
            c.translate(x,y);
            if(l.type.equals("image")&&l.uri!=null&&!l.uri.isEmpty()){
                Bitmap big=decode(Uri.parse(l.uri),2400);
                if(big!=null){ Bitmap old=l.bmp; l.bmp=big;
                    drawLayer(c,l,w,h,canvasW,canvasH,false); l.bmp=old; }
                else drawLayer(c,l,w,h,canvasW,canvasH,false);
            }else drawLayer(c,l,w,h,canvasW,canvasH,false);
            c.restore();
        }
        return out;
    }
    // One layer rendered alone on a full-canvas transparent bitmap.
    // Visibility/opacity are carried by the file format, not baked in.
    Bitmap renderLayerFull(Layer l){
        Bitmap out=Bitmap.createBitmap(canvasW,canvasH,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        boolean vis=l.visible; float op=l.opacity;
        l.visible=true; l.opacity=1f;
        float w=l.w*canvasW, h=l.h*canvasH;
        c.save();
        c.rotate(l.rotation,l.cx*canvasW,l.cy*canvasH);
        c.translate(l.cx*canvasW-w/2,l.cy*canvasH-h/2);
        if(l.type.equals("image")&&l.uri!=null&&!l.uri.isEmpty()){
            Bitmap big=decode(Uri.parse(l.uri),2400);
            if(big!=null){ Bitmap old=l.bmp; l.bmp=big;
                drawLayer(c,l,w,h,canvasW,canvasH,false); l.bmp=old; }
            else drawLayer(c,l,w,h,canvasW,canvasH,false);
        }else drawLayer(c,l,w,h,canvasW,canvasH,false);
        c.restore();
        l.visible=vis; l.opacity=op;
        return out;
    }
    // Window inner rendered alone full-canvas (unmasked; the folder
    // mask clips it in PSD/CSP). Effects/solids rasterised.
    Bitmap renderInnerFull(Layer win,Inner in){
        Bitmap out=Bitmap.createBitmap(canvasW,canvasH,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        float w=win.w*canvasW, h=win.h*canvasH;
        c.save();
        c.rotate(win.rotation,win.cx*canvasW,win.cy*canvasH);
        c.translate(win.cx*canvasW-w/2,win.cy*canvasH-h/2);
        Bitmap bmp=null;
        if(in.uri!=null&&!in.uri.isEmpty()) bmp=decode(Uri.parse(in.uri),2400);
        if(bmp==null) bmp=in.bmp;
        if(bmp!=null){
            float iw=in.w*w, ih=in.h*h;
            c.save();
            c.rotate(in.rotation,in.cx*w,in.cy*h);
            drawImageWithEffects(c,bmp,in.fx,in.opacity,
                in.cx*w-iw/2,in.cy*h-ih/2,iw,ih,1f);
            c.restore();
        }
        c.restore();
        return out;
    }
    // One Gallery image rendered as it appears when active, full-canvas.
    Bitmap renderGalleryChildFull(Layer g,int idx){
        Bitmap out=Bitmap.createBitmap(canvasW,canvasH,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        float w=g.w*canvasW, h=g.h*canvasH;
        c.save();
        c.rotate(g.rotation,g.cx*canvasW,g.cy*canvasH);
        c.translate(g.cx*canvasW-w/2,g.cy*canvasH-h/2);
        Bitmap bmp=decode(Uri.parse(g.gallery.get(idx)),2400);
        if(bmp!=null){
            float sc=Math.min(w/bmp.getWidth(),h/bmp.getHeight());
            float dw=bmp.getWidth()*sc, dh=bmp.getHeight()*sc;
            Fx fx=idx<g.galleryFx.size()?g.galleryFx.get(idx):new Fx();
            drawImageWithEffects(c,bmp,fx,1f,(w-dw)/2,(h-dh)/2,dw,dh,1f);
        }
        c.restore();
        return out;
    }
    PsdCodec.LayerData rasterData(String name,boolean visible,float opacity,
            Bitmap bmp){
        PsdCodec.LayerData ld=new PsdCodec.LayerData();
        ld.name=name==null||name.isEmpty()?"Layer":name;
        ld.visible=visible; ld.opacity=opacity;
        ld.left=0; ld.top=0; ld.width=canvasW; ld.height=canvasH;
        ld.argb=new int[canvasW*canvasH];
        bmp.getPixels(ld.argb,0,canvasW,0,0,canvasW,canvasH);
        bmp.recycle();
        return ld;
    }
    // PSD/CSP structure: Window = folder with mask, objects inside;
    // Gallery = folder with all images inside, only the active visible;
    // everything else (text/solids/effects) rasterised per layer.
    PsdCodec.Doc buildLayeredDoc(){
        PsdCodec.Doc doc=new PsdCodec.Doc();
        doc.width=canvasW; doc.height=canvasH;
        for(Layer l:layers){
            if(l.type.equals("window")){
                PsdCodec.LayerData folder=new PsdCodec.LayerData();
                folder.folder=true;
                folder.name=l.name==null||l.name.isEmpty()?"Window":l.name;
                folder.visible=l.visible; folder.opacity=l.opacity;
                // mask = window rectangle (rotated), cropped to its bbox
                Bitmap mb=Bitmap.createBitmap(canvasW,canvasH,
                    Bitmap.Config.ARGB_8888);
                Canvas mc=new Canvas(mb);
                float w=l.w*canvasW, h=l.h*canvasH;
                mc.save();
                mc.rotate(l.rotation,l.cx*canvasW,l.cy*canvasH);
                Paint wp=new Paint(); wp.setColor(Color.WHITE);
                mc.drawRect(l.cx*canvasW-w/2,l.cy*canvasH-h/2,
                    l.cx*canvasW+w/2,l.cy*canvasH+h/2,wp);
                mc.restore();
                int[] px=new int[canvasW*canvasH];
                mb.getPixels(px,0,canvasW,0,0,canvasW,canvasH);
                mb.recycle();
                int x0=canvasW,y0=canvasH,x1=-1,y1=-1;
                for(int y=0;y<canvasH;y++) for(int x=0;x<canvasW;x++)
                    if((px[y*canvasW+x]>>>24)!=0){
                        if(x<x0)x0=x; if(x>x1)x1=x;
                        if(y<y0)y0=y; if(y>y1)y1=y;
                    }
                if(x1<0){ x0=0; y0=0; x1=0; y1=0; }
                folder.maskLeft=x0; folder.maskTop=y0;
                folder.maskWidth=x1-x0+1; folder.maskHeight=y1-y0+1;
                folder.mask=new byte[folder.maskWidth*folder.maskHeight];
                for(int y=0;y<folder.maskHeight;y++)
                    for(int x=0;x<folder.maskWidth;x++)
                        folder.mask[y*folder.maskWidth+x]=
                            (byte)(px[(y0+y)*canvasW+x0+x]>>>24);
                for(Inner in:l.inners)
                    folder.children.add(rasterData(in.name,in.visible,
                        in.opacity,renderInnerFull(l,in)));
                doc.layers.add(folder);
            }else if(l.type.equals("gallery")){
                ensureGallery(l);
                PsdCodec.LayerData folder=new PsdCodec.LayerData();
                folder.folder=true;
                folder.name=l.name==null||l.name.isEmpty()?"Gallery":l.name;
                folder.visible=l.visible; folder.opacity=l.opacity;
                for(int i=0;i<l.gallery.size();i++)
                    folder.children.add(rasterData(galleryName(l,i),
                        i==l.galleryChosen,1f,renderGalleryChildFull(l,i)));
                doc.layers.add(folder);
            }else{
                doc.layers.add(rasterData(l.name,l.visible,l.opacity,
                    renderLayerFull(l)));
            }
        }
        Bitmap comp=renderComposite(false);
        doc.composite=new int[canvasW*canvasH];
        comp.getPixels(doc.composite,0,canvasW,0,0,canvasW,canvasH);
        comp.recycle();
        return doc;
    }
    String safeName(){
        String safe=projectName.replaceAll("[^A-Za-z0-9 _-]","").trim();
        return safe.isEmpty()?"thumbnail":safe;
    }
    Uri saveBytesToDocuments(byte[] bytes,String name,String mime){
        try{
            ContentValues v=new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
            v.put(MediaStore.MediaColumns.MIME_TYPE,mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                "Documents/Orange Cat Thumbnail Maker");
            Uri uri=getContentResolver().insert(
                MediaStore.Files.getContentUri("external"),v);
            if(uri==null) return null;
            try(OutputStream out=getContentResolver().openOutputStream(uri)){
                out.write(bytes);
            }
            return uri;
        }catch(Exception e){ return null; }
    }
    byte[] writeClip(PsdCodec.Doc doc) throws Exception {
        byte[] template;
        try(InputStream in=getResources().openRawResource(R.raw.csp_template);
            ByteArrayOutputStream o=new ByteArrayOutputStream()){
            byte[] buf=new byte[65536]; int n;
            while((n=in.read(buf))>0) o.write(buf,0,n);
            template=o.toByteArray();
        }
        // CanvasPreview: composite scaled to max 1240 wide, PNG
        Bitmap comp=Bitmap.createBitmap(doc.width,doc.height,
            Bitmap.Config.ARGB_8888);
        comp.setPixels(doc.composite,0,doc.width,0,0,doc.width,doc.height);
        int pw=Math.min(1240,doc.width);
        int ph=Math.max(1,Math.round(doc.height*pw/(float)doc.width));
        Bitmap prev=Bitmap.createScaledBitmap(comp,pw,ph,true);
        ByteArrayOutputStream png=new ByteArrayOutputStream();
        prev.compress(Bitmap.CompressFormat.PNG,100,png);
        comp.recycle(); prev.recycle();
        return CspCodec.write(doc,template,png.toByteArray(),pw,ph,
            getCacheDir());
    }
    void exportLayered(boolean psd){
        toast("Exporting "+(psd?"PSD":"CSP")+"…");
        new Thread(()->{
            try{
                PsdCodec.Doc doc=buildLayeredDoc();
                byte[] bytes=psd?PsdCodec.write(doc):writeClip(doc);
                String name=safeName()+"-"+System.currentTimeMillis()
                    +(psd?".psd":".clip");
                Uri saved=saveBytesToDocuments(bytes,name,
                    psd?"image/vnd.adobe.photoshop":"application/octet-stream");
                ui.post(()->toast(saved!=null?
                    "Exported to Documents/Orange Cat Thumbnail Maker/"+name:
                    "Export failed"));
            }catch(Exception e){
                ui.post(()->toast("Export failed: "+e.getMessage()));
            }
        }).start();
    }
    void exportThumbnail(boolean png){
        new Thread(()->{
            try{
                Bitmap out=renderComposite(!png);
                Uri saved=saveBitmapToDcim(out,DCIM,
                    safeName()+"-"+System.currentTimeMillis()+(png?".png":".jpg"),
                    png?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG);
                ui.post(()->toast(saved!=null?
                    "Exported to DCIM/Orange Cat Thumbnail Maker/":
                    "Export failed"));
            }catch(Exception e){
                ui.post(()->toast("Export failed: "+e.getMessage()));
            }
        }).start();
    }

    // ---------- fonts ----------
    void pickFonts(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        i.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{
            "font/ttf","font/otf","application/x-font-ttf",
            "application/x-font-otf","application/octet-stream"});
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i,REQ_FONT);
    }
    void addFontsFrom(Intent data){
        ArrayList<Uri> uris=new ArrayList<>();
        if(data.getClipData()!=null)
            for(int i=0;i<data.getClipData().getItemCount();i++)
                uris.add(data.getClipData().getItemAt(i).getUri());
        else if(data.getData()!=null) uris.add(data.getData());
        new Thread(()->{
            int added=0; StringBuilder failed=new StringBuilder();
            for(Uri u:uris){
                String fileName=nameOf(u);
                String lower=fileName.toLowerCase(Locale.US);
                if(!lower.endsWith(".ttf")&&!lower.endsWith(".otf")){
                    failed.append(fileName).append(" "); continue;
                }
                String name=fileName.substring(0,fileName.length()-4)
                    .replaceAll("[_\\-]+"," ").trim();
                if(name.isEmpty()) name="Custom Font";
                try{
                    File dir=new File(getFilesDir(),"fonts"); dir.mkdirs();
                    File dest=customFontFile(name);
                    try(InputStream in=getContentResolver().openInputStream(u);
                        OutputStream out=new FileOutputStream(dest)){
                        byte[] buf=new byte[65536]; int n;
                        while((n=in.read(buf))>0) out.write(buf,0,n);
                    }
                    // validate it really is a font
                    Typeface tf=Typeface.createFromFile(dest);
                    if(tf==null) throw new IOException("not a font");
                    fontCache.put(name,tf);
                    JSONArray a=new JSONArray(prefs.getString("customFonts","[]"));
                    boolean exists=false;
                    for(int i=0;i<a.length();i++)
                        if(a.optJSONObject(i)!=null
                            &&name.equals(a.optJSONObject(i).optString("name")))
                            exists=true;
                    if(!exists){
                        JSONObject o=new JSONObject(); o.put("name",name); a.put(o);
                        prefs.edit().putString("customFonts",a.toString()).apply();
                    }
                    added++;
                }catch(Exception e){ failed.append(fileName).append(" "); }
            }
            final int addedF=added; final String failedF=failed.toString();
            ui.post(()->{
                toast(addedF>0?addedF+" font(s) added — pick in Text font menu"
                    :"No fonts added"+(failedF.isEmpty()?"":" ("+failedF.trim()+")"));
                if(screen.equals("menu")) showMenu();
                else if(screen.equals("editor")) refreshProps();
            });
        }).start();
    }

    // ---------- import project (PSD / CSP) ----------
    void pickImportProject(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{
            "image/vnd.adobe.photoshop","application/octet-stream","*/*"});
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i,REQ_IMPORT);
    }
    byte[] readAll(Uri uri) throws IOException {
        try(InputStream in=getContentResolver().openInputStream(uri);
            ByteArrayOutputStream o=new ByteArrayOutputStream()){
            byte[] buf=new byte[65536]; int n;
            while((n=in.read(buf))>0) o.write(buf,0,n);
            return o.toByteArray();
        }
    }
    String saveImportedPng(PsdCodec.LayerData ld){
        int w=Math.max(1,ld.width), h=Math.max(1,ld.height);
        Bitmap bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        if(ld.width>0&&ld.height>0&&ld.argb.length>=ld.width*ld.height)
            bmp.setPixels(ld.argb,0,ld.width,0,0,ld.width,ld.height);
        Uri saved=saveBitmapToDcim(bmp,DCIM+"/Imported",
            "layer-"+System.currentTimeMillis()+"-"
            +Math.abs((ld.name+System.nanoTime()).hashCode())+".png",
            Bitmap.CompressFormat.PNG);
        bmp.recycle();
        return saved!=null?saved.toString():"";
    }
    // Flatten nested folders to their raster descendants (topmost first).
    void flattenRaster(PsdCodec.LayerData ld,
            ArrayList<PsdCodec.LayerData> out){
        if(ld.folder){ for(PsdCodec.LayerData c:ld.children)
            flattenRaster(c,out); }
        else out.add(ld);
    }
    int[] unionBounds(ArrayList<PsdCodec.LayerData> list,int W,int H){
        int x0=W,y0=H,x1=-1,y1=-1;
        for(PsdCodec.LayerData c:list){
            if(c.width<=0||c.height<=0) continue;
            x0=Math.min(x0,c.left); y0=Math.min(y0,c.top);
            x1=Math.max(x1,c.left+c.width-1);
            y1=Math.max(y1,c.top+c.height-1);
        }
        if(x1<0) return new int[]{0,0,W,H};
        return new int[]{x0,y0,x1-x0+1,y1-y0+1};
    }
    // Import rule: folder WITH masking -> Window (objects inside),
    // folder WITHOUT masking -> Gallery (all images, active = visible
    // one). All layers rasterised; clipping/layer masks already baked.
    Layer convertImported(PsdCodec.LayerData ld,PsdCodec.Doc doc){
        Layer l=new Layer();
        l.name=ld.name; l.visible=ld.visible; l.opacity=ld.opacity;
        if(ld.folder&&ld.mask!=null){
            l.type="window";
            int bx=ld.maskLeft, by=ld.maskTop;
            int bw=Math.max(1,ld.maskWidth), bh=Math.max(1,ld.maskHeight);
            l.cx=(bx+bw/2f)/doc.width; l.cy=(by+bh/2f)/doc.height;
            l.w=(float)bw/doc.width; l.h=(float)bh/doc.height;
            l.aspect=(float)bh/bw;
            ArrayList<PsdCodec.LayerData> flat=new ArrayList<>();
            for(PsdCodec.LayerData c:ld.children) flattenRaster(c,flat);
            for(PsdCodec.LayerData c:flat){
                Inner in=new Inner();
                in.name=c.name; in.visible=c.visible; in.opacity=c.opacity;
                in.uri=saveImportedPng(c);
                in.cx=(c.left+c.width/2f-bx)/bw;
                in.cy=(c.top+c.height/2f-by)/bh;
                in.w=(float)Math.max(1,c.width)/bw;
                in.h=(float)Math.max(1,c.height)/bh;
                in.aspect=c.width>0?(float)c.height/c.width:.5625f;
                l.inners.add(in);
            }
            l.innerSel=l.inners.isEmpty()?-1:0;
        }else if(ld.folder){
            l.type="gallery";
            ArrayList<PsdCodec.LayerData> flat=new ArrayList<>();
            for(PsdCodec.LayerData c:ld.children) flattenRaster(c,flat);
            int[] b=unionBounds(flat,doc.width,doc.height);
            l.cx=(b[0]+b[2]/2f)/doc.width; l.cy=(b[1]+b[3]/2f)/doc.height;
            l.w=(float)b[2]/doc.width; l.h=(float)b[3]/doc.height;
            l.aspect=(float)b[3]/Math.max(1,b[2]);
            int chosen=-1;
            for(int i=0;i<flat.size();i++){
                PsdCodec.LayerData c=flat.get(i);
                l.gallery.add(saveImportedPng(c));
                l.galleryNames.add(c.name);
                l.galleryVisible.add(true);
                l.galleryFx.add(new Fx());
                if(chosen<0&&c.visible) chosen=i;
            }
            l.galleryChosen=flat.isEmpty()?-1:(chosen<0?0:chosen);
            ensureGallery(l);
        }else{
            l.type="image";
            l.uri=saveImportedPng(ld);
            l.w=(float)Math.max(1,ld.width)/doc.width;
            l.h=(float)Math.max(1,ld.height)/doc.height;
            l.cx=(ld.left+ld.width/2f)/doc.width;
            l.cy=(ld.top+ld.height/2f)/doc.height;
            l.aspect=ld.width>0?(float)ld.height/ld.width:.5625f;
        }
        return l;
    }
    void importProject(Uri uri){
        String fileName=nameOf(uri);
        toast("Importing "+fileName+"…");
        new Thread(()->{
            try{
                byte[] data=readAll(uri);
                if(data.length>=2&&data[0]=='P'&&data[1]=='K'){
                    importOcthumb(data,fileName);
                    return;
                }
                PsdCodec.Doc doc;
                String note="";
                if(data.length>=4&&data[0]=='8'&&data[1]=='B'
                        &&data[2]=='P'&&data[3]=='S'){
                    doc=PsdCodec.read(data);
                }else if(data.length>=8
                        &&new String(data,0,8,"ISO-8859-1").equals("CSFCHUNK")){
                    doc=CspCodec.read(data,getCacheDir());
                }else throw new IOException(
                    "Not a PSD, CSP (.clip) or OCTHUMB file");
                if(doc.layers.isEmpty()){
                    if(doc.previewPng!=null){
                        Bitmap bmp=BitmapFactory.decodeByteArray(
                            doc.previewPng,0,doc.previewPng.length);
                        if(bmp!=null){
                            PsdCodec.LayerData flat=new PsdCodec.LayerData();
                            flat.name="Flattened";
                            flat.width=bmp.getWidth();
                            flat.height=bmp.getHeight();
                            flat.argb=new int[flat.width*flat.height];
                            bmp.getPixels(flat.argb,0,flat.width,0,0,
                                flat.width,flat.height);
                            doc.layers.add(flat);
                            note="flattened preview";
                        }
                    }
                    if(doc.layers.isEmpty()&&doc.composite!=null){
                        PsdCodec.LayerData flat=new PsdCodec.LayerData();
                        flat.name="Flattened"; flat.width=doc.width;
                        flat.height=doc.height; flat.argb=doc.composite;
                        doc.layers.add(flat);
                        note="flattened (no readable layers)";
                    }
                    if(doc.layers.isEmpty())
                        throw new IOException("No layers found in file");
                }
                String base=fileName.replaceAll("\\.[^.]+$","").trim();
                if(base.isEmpty()) base="Imported";
                JSONArray layerArr=new JSONArray();
                for(PsdCodec.LayerData ld:doc.layers)
                    layerArr.put(layerToJson(convertImported(ld,doc)));
                JSONObject p=new JSONObject();
                p.put("name",base); p.put("canvasW",doc.width);
                p.put("canvasH",doc.height); p.put("layers",layerArr);
                JSONArray ps=projects(); ps.put(p); saveProjects(ps);
                final int idx=ps.length()-1;
                final String noteF=note;
                final int count=doc.layers.size();
                ui.post(()->{
                    toast("Imported "+count+" layer(s)"
                        +(noteF.isEmpty()?"":" — "+noteF));
                    openProject(idx);
                });
            }catch(Exception e){
                ui.post(()->toast("Import failed: "+e.getMessage()));
            }
        }).start();
    }

    // ---------- OCTHUMB native editable project ----------
    // Zip: project.json (full editor state) + assets/ + fonts/.
    // Importable on another device via Import Project.
    void exportOcthumb(){
        toast("Exporting OCTHUMB…");
        new Thread(()->{
            try{
                HashMap<String,String> assetMap=new HashMap<>();
                HashMap<String,byte[]> entries=new LinkedHashMap<>();
                int[] counter={0};
                java.util.function.Function<String,String> mapUri=u->{
                    if(u==null||u.isEmpty()) return u;
                    if(assetMap.containsKey(u)) return assetMap.get(u);
                    try{
                        byte[] bytes=readAll(Uri.parse(u));
                        String nm=nameOf(Uri.parse(u));
                        String ext=".png";
                        int dot=nm.lastIndexOf('.');
                        if(dot>0&&nm.length()-dot<=5)
                            ext=nm.substring(dot).toLowerCase(Locale.US);
                        String path="assets/asset"+(counter[0]++)+ext;
                        entries.put(path,bytes);
                        assetMap.put(u,path);
                        return path;
                    }catch(Exception e){ return u; }
                };
                JSONArray layerArr=new JSONArray();
                for(Layer l:layers){
                    JSONObject o=layerToJson(l);
                    if(o.has("uri")) o.put("uri",mapUri.apply(o.optString("uri")));
                    JSONArray ins=o.optJSONArray("inners");
                    if(ins!=null) for(int i=0;i<ins.length();i++){
                        JSONObject io=ins.optJSONObject(i);
                        if(io!=null) io.put("uri",mapUri.apply(io.optString("uri")));
                    }
                    JSONArray g=o.optJSONArray("gallery");
                    if(g!=null) for(int i=0;i<g.length();i++)
                        g.put(i,mapUri.apply(g.optString(i)));
                    layerArr.put(o);
                    if(l.type.equals("text")&&customFontNames().contains(l.font)){
                        File ff=customFontFile(l.font);
                        if(ff.exists())
                            entries.put("fonts/"+l.font+".font",readFileBytes(ff));
                    }
                }
                JSONObject proj=new JSONObject();
                proj.put("format","octhumb"); proj.put("version",1);
                proj.put("name",projectName);
                proj.put("canvasW",canvasW); proj.put("canvasH",canvasH);
                proj.put("layers",layerArr);
                ByteArrayOutputStream zipBytes=new ByteArrayOutputStream();
                try(ZipOutputStream z=new ZipOutputStream(zipBytes)){
                    z.putNextEntry(new ZipEntry("project.json"));
                    z.write(proj.toString().getBytes("UTF-8"));
                    z.closeEntry();
                    for(Map.Entry<String,byte[]> e:entries.entrySet()){
                        z.putNextEntry(new ZipEntry(e.getKey()));
                        z.write(e.getValue());
                        z.closeEntry();
                    }
                }
                String name=safeName()+"-"+System.currentTimeMillis()+".octhumb";
                Uri saved=saveBytesToDocuments(zipBytes.toByteArray(),name,
                    "application/octet-stream");
                ui.post(()->toast(saved!=null?
                    "Exported to Documents/Orange Cat Thumbnail Maker/"+name:
                    "Export failed"));
            }catch(Exception e){
                ui.post(()->toast("Export failed: "+e.getMessage()));
            }
        }).start();
    }
    byte[] readFileBytes(File f) throws IOException {
        try(InputStream in=new FileInputStream(f);
            ByteArrayOutputStream o=new ByteArrayOutputStream()){
            byte[] buf=new byte[65536]; int n;
            while((n=in.read(buf))>0) o.write(buf,0,n);
            return o.toByteArray();
        }
    }
    void importOcthumb(byte[] data,String fileName) throws Exception {
        HashMap<String,byte[]> entries=new HashMap<>();
        try(ZipInputStream z=new ZipInputStream(
                new ByteArrayInputStream(data))){
            ZipEntry e;
            byte[] buf=new byte[65536];
            while((e=z.getNextEntry())!=null){
                ByteArrayOutputStream o=new ByteArrayOutputStream();
                int n; while((n=z.read(buf))>0) o.write(buf,0,n);
                entries.put(e.getName(),o.toByteArray());
            }
        }
        byte[] projBytes=entries.get("project.json");
        if(projBytes==null)
            throw new IOException("Not an OCTHUMB project (no project.json)");
        JSONObject proj=new JSONObject(new String(projBytes,"UTF-8"));
        // fonts first, so text layers find them
        for(Map.Entry<String,byte[]> e:entries.entrySet()){
            if(!e.getKey().startsWith("fonts/")) continue;
            String fontName=e.getKey().substring(6)
                .replaceAll("\\.font$","");
            try{
                File dir=new File(getFilesDir(),"fonts"); dir.mkdirs();
                File dest=customFontFile(fontName);
                try(FileOutputStream fos=new FileOutputStream(dest)){
                    fos.write(e.getValue());
                }
                Typeface tf=Typeface.createFromFile(dest);
                if(tf!=null){
                    fontCache.put(fontName,tf);
                    JSONArray a=new JSONArray(
                        prefs.getString("customFonts","[]"));
                    boolean exists=false;
                    for(int i=0;i<a.length();i++)
                        if(a.optJSONObject(i)!=null&&fontName.equals(
                            a.optJSONObject(i).optString("name"))) exists=true;
                    if(!exists){
                        JSONObject o=new JSONObject(); o.put("name",fontName);
                        a.put(o);
                        prefs.edit().putString("customFonts",a.toString())
                            .apply();
                    }
                }
            }catch(Exception ex){}
        }
        // assets -> DCIM, rewrite paths to uris
        HashMap<String,String> uriMap=new HashMap<>();
        java.util.function.Function<String,String> mapPath=path->{
            if(path==null||!entries.containsKey(path)) return path;
            if(uriMap.containsKey(path)) return uriMap.get(path);
            try{
                Bitmap bmp=BitmapFactory.decodeByteArray(
                    entries.get(path),0,entries.get(path).length);
                String uri="";
                if(bmp!=null){
                    Uri saved=saveBitmapToDcim(bmp,DCIM+"/Imported",
                        "asset-"+System.currentTimeMillis()+"-"
                        +Math.abs(path.hashCode())+".png",
                        Bitmap.CompressFormat.PNG);
                    bmp.recycle();
                    uri=saved!=null?saved.toString():"";
                }else{
                    Uri saved=saveBytesToDocuments(entries.get(path),
                        path.substring(path.lastIndexOf('/')+1),
                        "application/octet-stream");
                    uri=saved!=null?saved.toString():"";
                }
                uriMap.put(path,uri);
                return uri;
            }catch(Exception ex){ return ""; }
        };
        JSONArray layerArr=proj.optJSONArray("layers");
        if(layerArr==null) layerArr=new JSONArray();
        for(int i=0;i<layerArr.length();i++){
            JSONObject o=layerArr.optJSONObject(i); if(o==null) continue;
            if(o.has("uri")) o.put("uri",mapPath.apply(o.optString("uri")));
            JSONArray ins=o.optJSONArray("inners");
            if(ins!=null) for(int j=0;j<ins.length();j++){
                JSONObject io=ins.optJSONObject(j);
                if(io!=null) io.put("uri",mapPath.apply(io.optString("uri")));
            }
            JSONArray g=o.optJSONArray("gallery");
            if(g!=null) for(int j=0;j<g.length();j++)
                g.put(j,mapPath.apply(g.optString(j)));
        }
        JSONObject p=new JSONObject();
        String base=proj.optString("name",
            fileName.replaceAll("\\.[^.]+$",""));
        p.put("name",base.isEmpty()?"Imported":base);
        p.put("canvasW",proj.optInt("canvasW",1920));
        p.put("canvasH",proj.optInt("canvasH",1080));
        p.put("layers",layerArr);
        JSONArray ps=projects(); ps.put(p); saveProjects(ps);
        final int idx=ps.length()-1;
        ui.post(()->{
            toast("Imported OCTHUMB project");
            openProject(idx);
        });
    }

    // ================= Orange Cat Shorts =================
    static class VFile{ Uri uri; String name="",path=""; long size,date,added,dur; }
    static class SItem{
        Uri uri; String name="",path=""; long size,date,dur;
        long startMs=-1,endMs=-1,frameMs=-1;
        boolean skippedThumb=false,done=false,isThumb=false; int channel=1; float volume=1f;
        long tlStartMs=-1; int kind=0; String text=""; // kind 0 video, 2 text, 3 subtitle; channel 1 V1,2 V2,3 Graphic,4 Text,5 Subtitle
        String layersJson=null,thumbFile=null,baseFile=null;
        int canvasW=1920,canvasH=1080;
        SItem(){}
        SItem(VFile f){ uri=f.uri; name=f.name; path=f.path; size=f.size; date=f.date; dur=f.dur; }
    }
    final ArrayList<SItem> sQueue=new ArrayList<>();
    final ArrayList<VFile> sAll=new ArrayList<>();
    boolean sLoaded=false,sLoading=false,sGrid=true,sSortAsc=false,shortsMode=false;
    String sLoc="Recent",sPath="",sSort="Date";
    int sShowLimit=240;
    final LinkedHashSet<String> sSel=new LinkedHashSet<>();
    LinearLayout sContent,sSide; TextView sCrumb,sSelCount; ScrollView sContentScroll;
    Button sSortBtn,sViewBtn;
    int sIndex=-1;
    final java.util.concurrent.ExecutorService sThumbPool=
        java.util.concurrent.Executors.newFixedThreadPool(4);
    final java.util.Set<String> sThumbInFlight=
        java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    final android.util.LruCache<String,Bitmap> sThumbCache=
        new android.util.LruCache<String,Bitmap>(24*1024*1024){
            protected int sizeOf(String k,Bitmap b){ return b.getByteCount(); } };
    // per-screen undo (10 steps, resets every screen)
    final ArrayDeque<String> sUndoStack=new ArrayDeque<>(),sRedoStack=new ArrayDeque<>();
    java.util.function.Supplier<String> sStateSupplier=null;
    java.util.function.Consumer<String> sStateRestore=null;
    void resetUndo(java.util.function.Supplier<String> sup,
            java.util.function.Consumer<String> res){
        sUndoStack.clear(); sRedoStack.clear();
        sStateSupplier=sup; sStateRestore=res;
    }
    void pushUndoState(){
        if(sStateSupplier==null) return;
        String st=sStateSupplier.get();
        if(!sUndoStack.isEmpty()&&sUndoStack.peek().equals(st)) return;
        sUndoStack.push(st);
        while(sUndoStack.size()>10) sUndoStack.removeLast();
        sRedoStack.clear();
    }
    void doUndo(){
        if(sUndoStack.isEmpty()||sStateRestore==null){ toast("Nothing to undo"); return; }
        if(sStateSupplier!=null) sRedoStack.push(sStateSupplier.get());
        sStateRestore.accept(sUndoStack.pop());
    }
    void doRedo(){
        if(sRedoStack.isEmpty()||sStateRestore==null){ toast("Nothing to redo"); return; }
        if(sStateSupplier!=null) sUndoStack.push(sStateSupplier.get());
        sStateRestore.accept(sRedoStack.pop());
    }
    public boolean dispatchKeyEvent(KeyEvent ev){
        if(ev.getAction()==KeyEvent.ACTION_DOWN){
            boolean ctrl=ev.isCtrlPressed(),shift=ev.isShiftPressed();
            if(ctrl&&ev.getKeyCode()==KeyEvent.KEYCODE_Z){
                if(shift) doRedo(); else doUndo(); return true; }
            if(ctrl&&ev.getKeyCode()==KeyEvent.KEYCODE_Y){ doRedo(); return true; }
            if(screen.equals("trim")){
                if(ev.getKeyCode()==KeyEvent.KEYCODE_SPACE){ trimTogglePlay(); return true; }
                if(ev.getKeyCode()==KeyEvent.KEYCODE_DPAD_LEFT){
                    trimSeek(tPlayhead-(shift?30000:5000)); return true; }
                if(ev.getKeyCode()==KeyEvent.KEYCODE_DPAD_RIGHT){
                    trimSeek(tPlayhead+(shift?30000:5000)); return true; }
                if(ev.getKeyCode()==KeyEvent.KEYCODE_LEFT_BRACKET){ trimSnap(true); return true; }
                if(ev.getKeyCode()==KeyEvent.KEYCODE_RIGHT_BRACKET){ trimSnap(false); return true; }
            }
        }
        return super.dispatchKeyEvent(ev);
    }
    String fmtMs(long ms){
        if(ms<0) ms=0; long s=ms/1000;
        return (s/60)+":"+String.format(Locale.US,"%02d",s%60);
    }
    String fmtSize(long b){
        if(b<1024) return b+" B";
        if(b<1024*1024) return String.format(Locale.US,"%.0f KB",b/1024f);
        if(b<1024L*1024*1024) return String.format(Locale.US,"%.2f MB",b/1048576f);
        return String.format(Locale.US,"%.2f GB",b/1073741824f);
    }
    String fmtDate(long sec){
        if(sec<=0) return "";
        return new java.text.SimpleDateFormat("d MMM yyyy h:mm a",Locale.US)
            .format(new java.util.Date(sec*1000));
    }
    void loadThumb(ImageView iv,Uri uri,int px){
        if(uri==null){ iv.setImageBitmap(null); return; }
        final int fpx=320; px=fpx; // one size bucket: grid/list/queue share cached thumbs
        String key=uri.toString()+"@"+px;
        if(key.equals(iv.getTag())&&iv.getDrawable()!=null) return;
        iv.setTag(key);
        Bitmap c=sThumbCache.get(key);
        if(c!=null){ iv.setImageBitmap(c); return; }
        iv.setBackgroundColor(Color.rgb(52,52,60));
        if(!sThumbInFlight.add(key)) return; // already loading, no duplicate work
        sThumbPool.execute(()->{
            Bitmap b=null;
            try{ b=getContentResolver().loadThumbnail(uri,new android.util.Size(fpx,fpx),null); }
            catch(Exception e){
                try{ MediaMetadataRetriever r=new MediaMetadataRetriever();
                    r.setDataSource(this,uri);
                    b=r.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    r.release();
                    if(b!=null&&Math.max(b.getWidth(),b.getHeight())>fpx){
                        float sc=fpx/(float)Math.max(b.getWidth(),b.getHeight());
                        b=Bitmap.createScaledBitmap(b,Math.max(1,(int)(b.getWidth()*sc)),
                            Math.max(1,(int)(b.getHeight()*sc)),true);
                    }
                }catch(Exception ignored){}
            }
            sThumbInFlight.remove(key);
            if(b!=null){ sThumbCache.put(key,b); final Bitmap fb=b;
                ui.post(()->{ if(key.equals(iv.getTag())) iv.setImageBitmap(fb); }); }
        });
    }
    // ---------- front screen ----------
    void showShortsHome(){
        screen="home"; shortsMode=false; resetUndo(null,null);
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setGravity(Gravity.CENTER_HORIZONTAL);
        m.setPadding(dp(32),dp(32),dp(32),dp(32));
        TextView t=tv("🐱  Orange Cat PNGVlogging",32,ORANGE,true);
        t.setGravity(Gravity.CENTER); m.addView(t,lp(-1,-2,0));
        TextView v=tv("0.02",15,LGREY,false); v.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp=lp(-1,-2,0); vp.topMargin=dp(6); m.addView(v,vp);
        Button sel=btn("Select Videos",x->showExplorer());
        LinearLayout.LayoutParams sp=lp(dp(420),dp(76),0); sp.topMargin=dp(56);
        m.addView(sel,sp);
        Button load=btn("Load Projects",x->showDriftProjects());
        LinearLayout.LayoutParams lp2=lp(dp(420),dp(76),0); lp2.topMargin=dp(16);
        m.addView(load,lp2);
        if(!sQueue.isEmpty()){
            Button q=btn("Queue ("+sQueue.size()+")",x->showQueue());
            LinearLayout.LayoutParams qp=lp(dp(420),dp(64),0); qp.topMargin=dp(16);
            m.addView(q,qp);
        }
        if(!clips.isEmpty()){
            Button e=btn("Editor ("+clips.size()+" clips)",x->showDriftEditor());
            LinearLayout.LayoutParams ep=lp(dp(420),dp(64),0); ep.topMargin=dp(16);
            m.addView(e,ep);
        }
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
    }
    // ---------- file explorer ----------
    boolean hasVideoPerm(){
        String p=Build.VERSION.SDK_INT>=33?
            "android.permission.READ_MEDIA_VIDEO":"android.permission.READ_EXTERNAL_STORAGE";
        return checkSelfPermission(p)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    void showExplorer(){
        screen="explorer";
        resetUndo(()->String.join("\n",sSel),st->{
            sSel.clear();
            if(!st.isEmpty()) for(String u:st.split("\n")) sSel.add(u);
            refreshSelectionUI();
        });
        root.removeAllViews(); root.setBackgroundColor(Color.WHITE);
        LinearLayout main=row();
        // left sidebar (My Files look)
        ScrollView sideScroll=new ScrollView(this);
        sideScroll.setBackgroundColor(Color.rgb(247,247,250));
        sSide=col(); sSide.setPadding(dp(10),dp(14),dp(10),dp(14));
        sideScroll.addView(sSide);
        main.addView(sideScroll,lp(dp(250),-1,0));
        LinearLayout right=col(); right.setPadding(dp(16),dp(12),dp(16),dp(12));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        sCrumb=tv("",17,Color.rgb(30,30,40),true);
        top.addView(sCrumb,lp(0,-2,1));
        sSelCount=tv("",15,Color.rgb(90,90,100),false);
        top.addView(sSelCount,lp(-2,-2,0));
        Button dots=smallBtn("⋮",x->explorerDots());
        dots.setTextColor(Color.rgb(30,30,40)); dots.setBackground(roundBg(Color.rgb(235,235,240),12));
        LinearLayout.LayoutParams dp2=lp(dp(52),dp(48),0); dp2.leftMargin=dp(8);
        top.addView(dots,dp2);
        right.addView(top,lp(-1,-2,0));
        LinearLayout bar=row(); bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barp=lp(-1,-2,0); barp.topMargin=dp(10); barp.bottomMargin=dp(10);
        Button addQ=btn("Add to Queue",x->addSelectedToQueue());
        bar.addView(addQ,lp(dp(220),dp(56),0));
        Button next=btn("Next",x->explorerNext());
        LinearLayout.LayoutParams np=lp(dp(180),dp(56),0); np.leftMargin=dp(12);
        bar.addView(next,np);
        View spacer=new View(this); bar.addView(spacer,lp(0,1,1));
        Button sortBtn=smallBtn("Sort: "+sSort+(sSortAsc?" ↑":" ↓"),x->sortDialog());
        sSortBtn=sortBtn;
        sortBtn.setTextColor(Color.rgb(30,30,40));
        sortBtn.setBackground(roundBg(Color.rgb(235,235,240),12));
        bar.addView(sortBtn,lp(-2,dp(48),0));
        Button viewBtn=smallBtn(sGrid?"☰ List":"▦ Grid",x->{
            sGrid=!sGrid; sViewBtn.setText(sGrid?"☰ List":"▦ Grid"); refreshExplorer(); });
        sViewBtn=viewBtn;
        viewBtn.setTextColor(Color.rgb(30,30,40));
        viewBtn.setBackground(roundBg(Color.rgb(235,235,240),12));
        LinearLayout.LayoutParams vbp=lp(-2,dp(48),0); vbp.leftMargin=dp(8);
        bar.addView(viewBtn,vbp);
        right.addView(bar,barp);
        ScrollView cs=new ScrollView(this); sContentScroll=cs;
        sContent=col(); cs.addView(sContent);
        right.addView(cs,lp(-1,0,1));
        main.addView(right,lp(0,-1,1));
        root.addView(main,new FrameLayout.LayoutParams(-1,-1));
        buildSidebar(); refreshExplorer();
        if(!hasVideoPerm()){
            String p=Build.VERSION.SDK_INT>=33?
                "android.permission.READ_MEDIA_VIDEO":"android.permission.READ_EXTERNAL_STORAGE";
            requestPermissions(new String[]{p},REQ_PERMS);
        }else if(!sLoaded&&!sLoading) loadAllVideos();
    }
    void showExplorerKeep(){ // rebuild keeping undo stack
        ArrayDeque<String> u=new ArrayDeque<>(sUndoStack),r=new ArrayDeque<>(sRedoStack);
        showExplorer();
        sUndoStack.clear(); sUndoStack.addAll(u);
        sRedoStack.clear(); sRedoStack.addAll(r);
    }
    public void onRequestPermissionsResult(int req,String[] perms,int[] res){
        super.onRequestPermissionsResult(req,perms,res);
        if(req==REQ_PERMS){
            if(hasVideoPerm()) loadAllVideos();
            else { toast("Video permission needed to show your videos"); refreshExplorer(); }
        }
    }
    void loadAllVideos(){
        sLoading=true; refreshExplorer();
        new Thread(()->{
            ArrayList<VFile> out=new ArrayList<>();
            try{
                String[] cols={MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DATE_MODIFIED,MediaStore.Video.Media.DATE_ADDED,
                    MediaStore.Video.Media.DURATION,MediaStore.Video.Media.RELATIVE_PATH};
                try(Cursor c=getContentResolver().query(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,cols,null,null,
                        MediaStore.Video.Media.DATE_MODIFIED+" DESC")){
                    if(c!=null) while(c.moveToNext()){
                        VFile f=new VFile();
                        f.uri=ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,c.getLong(0));
                        f.name=c.getString(1)==null?"video":c.getString(1);
                        f.size=c.getLong(2); f.date=c.getLong(3); f.added=c.getLong(4);
                        f.dur=c.getLong(5);
                        f.path=c.getString(6)==null?"":c.getString(6);
                        if(!f.path.isEmpty()&&!f.path.endsWith("/")) f.path+="/";
                        out.add(f);
                    }
                }
            }catch(Exception e){}
            ui.post(()->{ sAll.clear(); sAll.addAll(out);
                sLoaded=true; sLoading=false; refreshExplorer(); });
        }).start();
    }
    String[] sideItems(){
        return new String[]{"Recent","Favourites","Downloads","Documents","Images",
            "Audio files","Videos","Internal storage"};
    }
    void buildSidebar(){
        if(sSide==null) return;
        sSide.removeAllViews();
        String[] icons={"🕘","⭐","⬇","📄","🖼","🎵","🎬","📱"};
        String[] items=sideItems();
        for(int i=0;i<items.length;i++){
            final String loc=items[i];
            Button b=new Button(this);
            b.setText(icons[i]+"  "+loc); b.setAllCaps(false); b.setTextSize(17);
            b.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);
            b.setTextColor(Color.rgb(25,25,35));
            b.setBackground(roundBg(loc.equals(sLoc)?Color.rgb(225,228,238):Color.TRANSPARENT,14));
            b.setPadding(dp(14),dp(12),dp(10),dp(12));
            b.setOnClickListener(x->{ sLoc=loc; sPath=""; sShowLimit=240; buildSidebar(); refreshExplorer(); });
            LinearLayout.LayoutParams p=lp(-1,-2,0); p.bottomMargin=dp(4);
            sSide.addView(b,p);
            if(loc.equals("Recent")||loc.equals("Videos")){
                View div=new View(this); div.setBackgroundColor(Color.rgb(215,215,222));
                LinearLayout.LayoutParams dv=lp(-1,dp(1),0);
                dv.topMargin=dp(6); dv.bottomMargin=dp(10); sSide.addView(div,dv);
            }
        }
    }
    ArrayList<String> favourites(){
        ArrayList<String> out=new ArrayList<>();
        try{ JSONArray a=new JSONArray(prefs.getString("favourites","[]"));
            for(int i=0;i<a.length();i++) out.add(a.optString(i)); }catch(Exception e){}
        return out;
    }
    void saveFavourites(ArrayList<String> favs){
        JSONArray a=new JSONArray(); for(String f:favs) a.put(f);
        prefs.edit().putString("favourites",a.toString()).apply();
    }
    void explorerDots(){
        boolean fav=favourites().contains(sPath)&&!sPath.isEmpty();
        String[] opts=sPath.isEmpty()?
            new String[]{"Add current path to Favourites (open a folder first)"}:
            new String[]{fav?"Remove this path from Favourites":"Add this path to Favourites",
                "Sort by…","Grid / detail list"};
        new AlertDialog.Builder(this).setTitle(sPath.isEmpty()?"Internal storage":sPath)
            .setItems(opts,(d,w)->{
                if(sPath.isEmpty()){ toast("Open a folder first, then add it to Favourites"); return; }
                if(w==0){
                    ArrayList<String> favs=favourites();
                    if(fav){ favs.remove(sPath); toast("Removed from Favourites"); }
                    else if(!favs.contains(sPath)){ favs.add(sPath); toast("Added to Favourites: "+sPath); }
                    saveFavourites(favs); refreshExplorer();
                }else if(w==1) sortDialog();
                else { sGrid=!sGrid;
                    if(sViewBtn!=null) sViewBtn.setText(sGrid?"☰ List":"▦ Grid");
                    refreshExplorer(); }
            }).show();
    }
    void sortDialog(){
        String[] opts={"Date edited / created","Name","Size",
            sSortAsc?"Descending":"Ascending"};
        new AlertDialog.Builder(this).setTitle("Sort by").setItems(opts,(d,w)->{
            if(w==0) sSort="Date"; else if(w==1) sSort="Name";
            else if(w==2) sSort="Size"; else sSortAsc=!sSortAsc;
            if(sSortBtn!=null)
                sSortBtn.setText("Sort: "+sSort+(sSortAsc?" ↑":" ↓"));
            refreshExplorer();
        }).show();
    }
    Comparator<VFile> vComparator(){
        Comparator<VFile> c;
        if(sSort.equals("Name")) c=Comparator.comparing(f->f.name.toLowerCase(Locale.US));
        else if(sSort.equals("Size")) c=Comparator.comparingLong(f->f.size);
        else c=Comparator.comparingLong(f->Math.max(f.date,f.added));
        return sSortAsc?c:c.reversed();
    }
    // videos visible in current location/path + subfolder names
    ArrayList<VFile> visibleVideos(ArrayList<String> foldersOut){
        ArrayList<VFile> out=new ArrayList<>();
        if(sLoc.equals("Recent")||sLoc.equals("Videos")){
            out.addAll(sAll);
        }else if(sLoc.equals("Favourites")){
            // bookmark grid handled separately; inside a favourite browse like a folder
            if(!sPath.isEmpty()){
                LinkedHashSet<String> folders=new LinkedHashSet<>();
                for(VFile f:sAll) if(f.path.startsWith(sPath)){
                    String rest=f.path.substring(sPath.length());
                    int sl=rest.indexOf('/');
                    if(sl>0) folders.add(sPath+rest.substring(0,sl+1));
                    else out.add(f);
                }
                foldersOut.addAll(folders);
            }
        }else{
            String[] prefixes;
            switch(sLoc){
                case "Downloads": prefixes=new String[]{"Download/","Downloads/"}; break;
                case "Documents": prefixes=new String[]{"Documents/"}; break;
                case "Images": prefixes=new String[]{"DCIM/","Pictures/"}; break;
                case "Audio files": prefixes=new String[]{"Music/","Audiobooks/","Recordings/","Podcasts/"}; break;
                default: prefixes=new String[]{""}; break; // Internal storage
            }
            String base=sPath;
            if(base.isEmpty()&&prefixes.length==1) base=prefixes[0];
            LinkedHashSet<String> folders=new LinkedHashSet<>();
            for(VFile f:sAll){
                boolean inLoc=false;
                for(String p:prefixes) if(f.path.startsWith(p)) inLoc=true;
                if(!inLoc) continue;
                if(base.isEmpty()){
                    // top of Internal storage / multi-prefix: first segment is a folder
                    String rest=f.path;
                    int sl=rest.indexOf('/');
                    if(sl>0) folders.add(rest.substring(0,sl+1));
                    else if(rest.isEmpty()) out.add(f);
                }else if(f.path.startsWith(base)){
                    String rest=f.path.substring(base.length());
                    int sl=rest.indexOf('/');
                    if(sl>0) folders.add(base+rest.substring(0,sl+1));
                    else out.add(f);
                }
            }
            foldersOut.addAll(folders);
        }
        out.sort(vComparator());
        return out;
    }
    String crumbText(){
        if(sLoc.equals("Favourites")&&sPath.isEmpty()) return "Favourites";
        if(!sPath.isEmpty()) return "Internal storage  ›  "+sPath.replace("/","  ›  ").replaceAll("  ›  $","");
        return sLoc;
    }
    void refreshExplorer(){
        if(sContent==null||!screen.equals("explorer")) return;
        final int keepScroll=sContentScroll==null?0:sContentScroll.getScrollY();
        sCrumb.setText(crumbText());
        sSelCount.setText(sSel.isEmpty()?"":sSel.size()+" selected");
        sContent.removeAllViews();
        if(!hasVideoPerm()){
            sContent.addView(tv("Allow video access to show your videos here.",17,Color.DKGRAY,false));
            Button b=btn("Allow access",x->showExplorer());
            LinearLayout.LayoutParams p=lp(dp(260),dp(56),0); p.topMargin=dp(16);
            sContent.addView(b,p); return;
        }
        if(sLoading&&sAll.isEmpty()){
            sContent.addView(tv("Loading videos…",17,Color.DKGRAY,false)); return; }
        if(sLoc.equals("Favourites")&&sPath.isEmpty()){ refreshFavourites(); return; }
        ArrayList<String> folders=new ArrayList<>();
        ArrayList<VFile> vids=visibleVideos(folders);
        // sort folders by same rule using aggregate size/date
        folders.sort((a,b)->{
            if(sSort.equals("Name"))
                return (sSortAsc?1:-1)*a.compareToIgnoreCase(b);
            long av=0,bv=0;
            for(VFile f:sAll){
                if(f.path.startsWith(a)) av=sSort.equals("Size")?av+f.size:Math.max(av,Math.max(f.date,f.added));
                if(f.path.startsWith(b)) bv=sSort.equals("Size")?bv+f.size:Math.max(bv,Math.max(f.date,f.added));
            }
            return (sSortAsc?1:-1)*Long.compare(av,bv);
        });
        if(folders.isEmpty()&&vids.isEmpty()){
            sContent.addView(tv("No videos here.",17,Color.DKGRAY,false)); return;
        }
        boolean moreVids=vids.size()>sShowLimit;
        if(moreVids) vids=new ArrayList<>(vids.subList(0,sShowLimit));
        if(sGrid){
            int cols=Math.max(3,getResources().getDisplayMetrics().widthPixels/dp(190));
            LinearLayout gridRow=null; int col=0;
            ArrayList<View> cells=new ArrayList<>();
            for(String fo:folders) cells.add(folderCell(fo));
            for(VFile f:vids) cells.add(videoCell(f));
            for(View cell:cells){
                if(col==0){ gridRow=row(); sContent.addView(gridRow,lp(-1,-2,0)); }
                LinearLayout.LayoutParams p=lp(0,-2,1);
                p.rightMargin=dp(8); p.bottomMargin=dp(8);
                gridRow.addView(cell,p);
                col=(col+1)%cols;
            }
            while(col!=0&&gridRow!=null){
                gridRow.addView(new View(this),lp(0,1,1)); col=(col+1)%cols; }
        }else{
            for(String fo:folders) sContent.addView(folderRow(fo));
            for(VFile f:vids) sContent.addView(videoRow(f));
        }
        if(moreVids){
            Button more=btn("Show more videos",x->{ sShowLimit+=240; refreshExplorer(); });
            LinearLayout.LayoutParams mp=lp(dp(320),dp(56),0);
            mp.topMargin=dp(12); mp.bottomMargin=dp(16);
            sContent.addView(more,mp);
        }
        if(sContentScroll!=null&&keepScroll>0)
            sContentScroll.post(()->sContentScroll.scrollTo(0,keepScroll));
    }
    String folderLabel(String path){
        String p=path.endsWith("/")?path.substring(0,path.length()-1):path;
        int sl=p.lastIndexOf('/'); return sl>=0?p.substring(sl+1):p;
    }
    View folderCell(String path){
        LinearLayout c=col(); c.setPadding(dp(10),dp(14),dp(10),dp(10));
        c.setBackground(roundStroke(Color.rgb(255,243,214),Color.rgb(230,190,90),14));
        TextView ic=tv("📁",40,Color.rgb(200,150,30),false); ic.setGravity(Gravity.CENTER);
        c.addView(ic,lp(-1,-2,0));
        TextView nm=tv(folderLabel(path),15,Color.rgb(30,30,40),true);
        nm.setGravity(Gravity.CENTER); nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(nm,lp(-1,-2,0));
        int n=0; for(VFile f:sAll) if(f.path.startsWith(path)) n++;
        TextView sub=tv(n+" video"+(n==1?"":"s"),13,Color.GRAY,false);
        sub.setGravity(Gravity.CENTER); c.addView(sub,lp(-1,-2,0));
        c.setOnClickListener(x->{ sPath=path; sShowLimit=240; refreshExplorer(); });
        c.setOnLongClickListener(x->{ favouriteMenu(path); return true; });
        return c;
    }
    View folderRow(String path){
        LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10),dp(10),dp(10),dp(10));
        r.addView(tv("📁",30,Color.rgb(200,150,30),false),lp(dp(56),-2,0));
        LinearLayout mid=col();
        mid.addView(tv(folderLabel(path),17,Color.rgb(30,30,40),true));
        int n=0; for(VFile f:sAll) if(f.path.startsWith(path)) n++;
        mid.addView(tv(path+" · "+n+" videos",13,Color.GRAY,false));
        r.addView(mid,lp(0,-2,1));
        r.setOnClickListener(x->{ sPath=path; sShowLimit=240; refreshExplorer(); });
        r.setOnLongClickListener(x->{ favouriteMenu(path); return true; });
        return r;
    }
    void favouriteMenu(String path){
        boolean fav=favourites().contains(path);
        new AlertDialog.Builder(this).setTitle(path)
            .setItems(new String[]{fav?"Remove from Favourites":"Add to Favourites","Open"},
            (d,w)->{
                if(w==1){ sPath=path; refreshExplorer(); return; }
                ArrayList<String> favs=favourites();
                if(fav) favs.remove(path); else if(!favs.contains(path)) favs.add(path);
                saveFavourites(favs); toast(fav?"Removed from Favourites":"Added to Favourites");
                refreshExplorer();
            }).show();
    }
    void refreshFavourites(){
        ArrayList<String> favs=favourites();
        if(favs.isEmpty()){
            sContent.addView(tv("No favourite paths yet. Open a folder and tap ⋮ to add it.",
                17,Color.DKGRAY,false)); return;
        }
        ArrayList<String> sorted=new ArrayList<>(favs);
        sorted.sort((a,b)->{
            if(sSort.equals("Name")) return (sSortAsc?1:-1)*a.compareToIgnoreCase(b);
            long av=0,bv=0;
            for(VFile f:sAll){
                if(f.path.startsWith(a)) av=sSort.equals("Size")?av+f.size:Math.max(av,Math.max(f.date,f.added));
                if(f.path.startsWith(b)) bv=sSort.equals("Size")?bv+f.size:Math.max(bv,Math.max(f.date,f.added));
            }
            return (sSortAsc?1:-1)*Long.compare(av,bv);
        });
        int cols=Math.max(3,getResources().getDisplayMetrics().widthPixels/dp(210));
        LinearLayout gridRow=null; int col=0;
        for(String path:sorted){
            if(col==0){ gridRow=row(); sContent.addView(gridRow,lp(-1,-2,0)); }
            LinearLayout c=col(); c.setPadding(dp(10),dp(10),dp(10),dp(10));
            c.setBackground(roundStroke(Color.WHITE,Color.rgb(220,220,228),14));
            ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            VFile first=null;
            for(VFile f:sAll) if(f.path.startsWith(path)){ first=f; break; }
            if(first!=null) loadThumb(iv,first.uri,320);
            else iv.setBackgroundColor(Color.rgb(255,243,214));
            c.addView(iv,lp(-1,dp(110),0));
            TextView nm=tv("⭐ "+folderLabel(path),15,Color.rgb(30,30,40),true);
            nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(nm,lp(-1,-2,0));
            TextView sub=tv(path,12,Color.GRAY,false);
            sub.setSingleLine(true); sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(sub,lp(-1,-2,0));
            final String pth=path;
            c.setOnClickListener(x->{ sPath=pth; sShowLimit=240; refreshExplorer(); });
            c.setOnLongClickListener(x->{ favouriteMenu(pth); return true; });
            LinearLayout.LayoutParams p=lp(0,-2,1); p.rightMargin=dp(8); p.bottomMargin=dp(8);
            gridRow.addView(c,p);
            col=(col+1)%cols;
        }
        while(col!=0&&gridRow!=null){ gridRow.addView(new View(this),lp(0,1,1)); col=(col+1)%cols; }
    }
    void toggleSelect(VFile f){
        pushUndoState();
        String k=f.uri.toString();
        if(sSel.contains(k)) sSel.remove(k); else sSel.add(k);
        refreshSelectionUI();
    }
    // update ticks/borders/count in place; rebuilding the whole grid on
    // every tick blanked all thumbnails and reset scroll (the flicker)
    void refreshSelectionUI(){
        if(sSelCount!=null)
            sSelCount.setText(sSel.isEmpty()?"":sSel.size()+" selected");
        if(sContent==null) return;
        updateSelectionIn(sContent);
    }
    void updateSelectionIn(View v){
        Object tag=v.getTag();
        if(tag instanceof String&&((String)tag).startsWith("vid:")){
            boolean sel=sSel.contains(((String)tag).substring(4));
            View tick=v.findViewWithTag("tick");
            if(tick instanceof TextView){
                TextView tv=(TextView)tick;
                tv.setText(sel?"✓":"○");
                if(sGrid){
                    tv.setTextColor(Color.WHITE);
                    tv.setBackground(roundBg(sel?ORANGE:Color.argb(140,60,60,70),20));
                }else tv.setTextColor(sel?ORANGE:Color.GRAY);
            }
            if(sGrid) v.setBackground(roundStroke(Color.WHITE,
                sel?ORANGE:Color.rgb(220,220,228),sel?3:1));
            else v.setBackground(roundStroke(sel?Color.rgb(255,240,225):Color.WHITE,
                sel?ORANGE:Color.rgb(230,230,236),sel?2:1));
        }
        if(v instanceof android.view.ViewGroup){
            android.view.ViewGroup g=(android.view.ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++) updateSelectionIn(g.getChildAt(i));
        }
    }
    void attachVideoGestures(View v,VFile f){
        GestureDetector gd=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){ return true; }
            public boolean onSingleTapConfirmed(MotionEvent e){ toggleSelect(f); return true; }
            public boolean onDoubleTap(MotionEvent e){
                showPreview(f.uri,f.name,0,f.dur); return true; }
        });
        v.setOnTouchListener((view,e)->{
            if(e.getButtonState()==MotionEvent.BUTTON_SECONDARY
                    &&e.getAction()==MotionEvent.ACTION_DOWN){
                showPreview(f.uri,f.name,0,f.dur); return true;
            }
            return gd.onTouchEvent(e);
        });
    }
    View videoCell(VFile f){
        boolean sel=sSel.contains(f.uri.toString());
        FrameLayout c=new FrameLayout(this);
        c.setBackground(roundStroke(Color.WHITE,sel?ORANGE:Color.rgb(220,220,228),sel?3:1));
        LinearLayout inner=col(); inner.setPadding(dp(6),dp(6),dp(6),dp(8));
        ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv,f.uri,320);
        inner.addView(iv,lp(-1,dp(110),0));
        TextView nm=tv(f.name,14,Color.rgb(30,30,40),false);
        nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nmp=lp(-1,-2,0); nmp.topMargin=dp(6);
        inner.addView(nm,nmp);
        inner.addView(tv(fmtSize(f.size)+" · "+fmtDate(Math.max(f.date,f.added))
            +(f.dur>0?" · "+fmtMs(f.dur):""),12,Color.GRAY,false),lp(-1,-2,0));
        c.addView(inner,new FrameLayout.LayoutParams(-1,-2));
        TextView tick=tv(sel?"✓":"○",20,sel?Color.WHITE:Color.WHITE,true);
        tick.setGravity(Gravity.CENTER);
        tick.setBackground(roundBg(sel?ORANGE:Color.argb(140,60,60,70),20));
        FrameLayout.LayoutParams tp=new FrameLayout.LayoutParams(dp(40),dp(40));
        tp.gravity=Gravity.TOP|Gravity.LEFT; tp.leftMargin=dp(10); tp.topMargin=dp(10);
        tick.setTag("tick");
        c.addView(tick,tp);
        c.setTag("vid:"+f.uri.toString());
        attachVideoGestures(c,f);
        return c;
    }
    View videoRow(VFile f){
        boolean sel=sSel.contains(f.uri.toString());
        LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8),dp(8),dp(8),dp(8));
        r.setBackground(roundStroke(sel?Color.rgb(255,240,225):Color.WHITE,
            sel?ORANGE:Color.rgb(230,230,236),sel?2:1));
        TextView tick=tv(sel?"✓":"○",20,sel?ORANGE:Color.GRAY,true);
        tick.setGravity(Gravity.CENTER); tick.setTag("tick");
        r.addView(tick,lp(dp(44),dp(44),0));
        ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv,f.uri,240);
        r.addView(iv,lp(dp(96),dp(64),0));
        LinearLayout mid=col(); mid.setPadding(dp(12),0,0,0);
        TextView nm=tv(f.name,17,Color.rgb(30,30,40),false);
        nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(nm);
        mid.addView(tv(fmtDate(Math.max(f.date,f.added))
            +(f.dur>0?" · "+fmtMs(f.dur):""),13,Color.GRAY,false));
        r.addView(mid,lp(0,-2,1));
        r.addView(tv(fmtSize(f.size),14,Color.GRAY,false),lp(-2,-2,0));
        r.setTag("vid:"+f.uri.toString());
        attachVideoGestures(r,f);
        return r;
    }
    void addSelectedToQueue(){
        if(sSel.isEmpty()){ toast("Tick some videos first"); return; }
        int added=0;
        for(VFile f:sAll) if(sSel.contains(f.uri.toString())){
            sQueue.add(new SItem(f)); added++; }
        sSel.clear();
        toast(added+" added to queue ("+sQueue.size()+" in queue)");
        refreshSelectionUI();
    }
    void explorerNext(){
        if(sQueue.isEmpty()&&!sSel.isEmpty()) addSelectedToQueue();
        if(sQueue.isEmpty()){ toast("Queue is empty — tick videos and Add to Queue"); return; }
        showQueue();
    }
    // ---------- preview (play/scrub, no editing, OK closes) ----------
    void showPreview(Uri uri,String name,long rangeStart,long rangeEnd){
        LinearLayout m=col(); m.setPadding(dp(20),dp(12),dp(20),dp(12));
        m.setBackgroundColor(Color.rgb(24,24,30));
        TextView t=tv(name,18,Color.WHITE,true); t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        m.addView(t,lp(-1,-2,0));
        FrameLayout box=new FrameLayout(this); box.setBackgroundColor(Color.BLACK);
        VideoView vv=new VideoView(this);
        box.addView(vv,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        LinearLayout.LayoutParams bp=lp(-1,dp(420),0); bp.topMargin=dp(10);
        m.addView(box,bp);
        SeekBar seek=new SeekBar(this); seek.setMax(1000);
        m.addView(seek,lp(-1,-2,0));
        LinearLayout br=row(); br.setGravity(Gravity.CENTER_VERTICAL);
        Button play=btn("▶ Play",null);
        TextView time=tv("0:00 / 0:00",15,LGREY,false);
        LinearLayout.LayoutParams tlp=lp(0,-2,1); tlp.leftMargin=dp(16);
        br.addView(play,lp(dp(170),dp(56),0)); br.addView(time,tlp);
        m.addView(br,lp(-1,-2,0));
        AlertDialog dlg=new AlertDialog.Builder(this).setView(m)
            .setPositiveButton("OK",null).create();
        final boolean[] scrubbing={false};
        final Runnable[] tick={null};
        play.setOnClickListener(x->{
            if(vv.isPlaying()){ vv.pause(); play.setText("▶ Play"); }
            else{
                if(rangeEnd>rangeStart&&vv.getCurrentPosition()>=rangeEnd)
                    vv.seekTo((int)rangeStart);
                vv.start(); play.setText("❚❚ Pause");
            }
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(!user) return;
                int dur=vv.getDuration(); if(dur<=0) return;
                long lo=rangeStart, hi=rangeEnd>rangeStart?rangeEnd:dur;
                vv.seekTo((int)(lo+p*(hi-lo)/1000));
            }
            public void onStartTrackingTouch(SeekBar s){ scrubbing[0]=true; }
            public void onStopTrackingTouch(SeekBar s){ scrubbing[0]=false; }
        });
        vv.setVideoURI(uri);
        vv.setOnPreparedListener(mp->{
            vv.seekTo((int)Math.max(1,rangeStart));
            tick[0]=new Runnable(){ public void run(){
                if(!dlg.isShowing()) return;
                int dur=vv.getDuration(),pos=vv.getCurrentPosition();
                if(rangeEnd>rangeStart&&pos>=rangeEnd&&vv.isPlaying()){
                    vv.pause(); vv.seekTo((int)rangeEnd); play.setText("▶ Play"); pos=(int)rangeEnd;
                }
                long lo=rangeStart,hi=rangeEnd>rangeStart?rangeEnd:Math.max(dur,1);
                if(!scrubbing[0]&&hi>lo)
                    seek.setProgress((int)(1000*Math.max(0,pos-lo)/(hi-lo)));
                time.setText(fmtMs(Math.max(0,pos-lo))+" / "+fmtMs(hi-lo));
                ui.postDelayed(this,200);
            }};
            ui.post(tick[0]);
        });
        vv.setOnErrorListener((mp,w,e)->{ toast("Preview could not play this file"); return true; });
        dlg.setOnDismissListener(d->{ try{ vv.stopPlayback(); }catch(Exception ignored){} });
        dlg.show();
    }
    // ---------- queue ----------
    String queueState(){
        JSONArray a=new JSONArray();
        for(SItem it:sQueue) a.put(it.uri.toString());
        return a.toString();
    }
    void restoreQueueState(String st){
        try{
            JSONArray a=new JSONArray(st);
            ArrayList<SItem> keep=new ArrayList<>(sQueue);
            sQueue.clear();
            for(int i=0;i<a.length();i++){
                String u=a.optString(i); SItem found=null;
                for(SItem it:keep) if(it.uri.toString().equals(u)){ found=it; break; }
                if(found!=null){ sQueue.add(found); keep.remove(found); }
                else for(VFile f:sAll) if(f.uri.toString().equals(u)){
                    sQueue.add(new SItem(f)); break; }
            }
        }catch(Exception e){}
        if(screen.equals("queue")) showQueueKeep();
    }
    void showQueueKeep(){
        ArrayDeque<String> u=new ArrayDeque<>(sUndoStack),r=new ArrayDeque<>(sRedoStack);
        showQueue();
        sUndoStack.clear(); sUndoStack.addAll(u);
        sRedoStack.clear(); sRedoStack.addAll(r);
    }
    void showQueue(){
        screen="queue";
        resetUndo(this::queueState,this::restoreQueueState);
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(24),dp(16),dp(24),dp(16));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        Button back=btn("← Back",x->showExplorer());
        top.addView(back,lp(dp(170),dp(56),0));
        TextView t=tv("  Queue ("+sQueue.size()+")",26,ORANGE,true);
        top.addView(t,lp(0,-2,1));
        Button next=btn("Next",x->{
            if(sQueue.isEmpty()){ toast("Queue is empty"); return; }
            sIndex=0; startVideoStep();
        });
        top.addView(next,lp(dp(200),dp(56),0));
        m.addView(top,lp(-1,-2,0));
        m.addView(tv("Drag ≡ to reorder — ghost follows your finger · long-press removes · double-tap previews",
            13,LGREY,false),lp(-1,-2,0));
        ScrollView sv=new ScrollView(this);
        LinearLayout list=col(); sv.addView(list);
        LinearLayout.LayoutParams svp=lp(-1,0,1); svp.topMargin=dp(12);
        m.addView(sv,svp);
        for(int i=0;i<sQueue.size();i++) list.addView(queueRow(i,sv));
        if(sQueue.isEmpty())
            list.addView(tv("Nothing in the queue yet.",17,LGREY,false));
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
    }
    View queueRow(int idx,ScrollView sv){
        SItem it=sQueue.get(idx);
        LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12),dp(10),dp(12),dp(10));
        r.setBackground(roundBg(PANEL,16));
        LinearLayout.LayoutParams rp=lp(-1,dp(118),0); rp.bottomMargin=dp(10);
        r.setLayoutParams(rp);
        r.addView(tv((idx+1)+".",18,ORANGE,true),lp(dp(44),-2,0));
        ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv,it.uri,320);
        r.addView(iv,lp(dp(150),dp(96),0));
        LinearLayout mid=col(); mid.setPadding(dp(14),0,0,0);
        TextView nm=tv(it.name,18,Color.WHITE,true);
        nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(nm);
        mid.addView(tv(fmtMs(it.dur)+" · "+fmtSize(it.size)
            +(it.done?" · ✓ done":""),14,LGREY,false));
        r.addView(mid,lp(0,-2,1));
        TextView handle=tv("≡",30,LGREY,true); handle.setGravity(Gravity.CENTER);
        handle.setPadding(dp(16),dp(24),dp(8),dp(24));
        r.addView(handle,lp(-2,-1,0));
        // Drag reorder over multiple rows: translate, drop by row delta.
        // 0.01 crash: disallow-intercept was requested on the row only, so
        // the ScrollView stole the vertical drag, sent ACTION_CANCEL, and
        // the handler rebuilt the whole screen mid-touch. Now: disallow on
        // every ancestor, CANCEL just resets, and any rebuild is posted
        // after the touch sequence ends.
        final float[] downY={0}; final int[] fromIdx={idx};
        handle.setOnTouchListener((v,e)->{
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN: {
                    downY[0]=e.getRawY(); fromIdx[0]=sQueue.indexOf(it);
                    android.view.ViewParent par=v.getParent();
                    while(par!=null){
                        par.requestDisallowInterceptTouchEvent(true);
                        par=par.getParent();
                    }
                    if(sv!=null) sv.requestDisallowInterceptTouchEvent(true);
                    startGhost(r,e.getRawX(),e.getRawY());
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    moveGhost(e.getRawX(),e.getRawY());
                    int from=fromIdx[0];
                    int rowH=Math.max(1,r.getHeight()+dp(10));
                    int delta=Math.round((e.getRawY()-downY[0])/rowH);
                    int to=Math.max(0,Math.min(sQueue.size()-1,from+delta));
                    shiftGhostSiblings(r,from,to,rowH);
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    endGhost(r); return true;
                case MotionEvent.ACTION_UP: {
                    float dy=e.getRawY()-downY[0];
                    endGhost(r);
                    int from=fromIdx[0];
                    if(from<0||from>=sQueue.size()||sQueue.get(from)!=it)
                        from=sQueue.indexOf(it);
                    if(from<0) return true;
                    int rowH=Math.max(1,r.getHeight()+dp(10));
                    int delta=Math.round(dy/rowH);
                    int to=Math.max(0,Math.min(sQueue.size()-1,from+delta));
                    if(to==from) return true; // no move: no rebuild at all
                    pushUndoState();
                    SItem moved=sQueue.remove(from);
                    sQueue.add(to,moved);
                    ui.post(this::showQueueKeep);
                    return true;
                }
            }
            return false;
        });
        GestureDetector gd=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){ return true; }
            public boolean onDoubleTap(MotionEvent e){
                showPreview(it.uri,it.name,0,it.dur); return true; }
            public void onLongPress(MotionEvent e){
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Remove from queue?")
                    .setMessage(it.name)
                    .setPositiveButton("Remove",(d,w)->{
                        pushUndoState(); sQueue.remove(it);
                        ui.post(MainActivity.this::showQueueKeep); })
                    .setNegativeButton("Cancel",null).show();
            }
        });
        r.setOnTouchListener((v,e)->{
            if(e.getButtonState()==MotionEvent.BUTTON_SECONDARY
                    &&e.getAction()==MotionEvent.ACTION_DOWN){
                pushUndoState(); sQueue.remove(it);
                toast("Removed from queue");
                ui.post(this::showQueueKeep); return true;
            }
            return gd.onTouchEvent(e);
        });
        return r;
    }
    // ---------- trim (1:1 Nip Manual Trim) ----------
    VideoView tVideo; SeekBar tScrub; TextView tStamps,tPlayheadLabel,tStatus;
    Button tPlayBtn; TimelineViewS tTimeline;
    long tDur=0,tStart=0,tEnd=0,tPlayhead=0,tViewStart=0,tViewDur=0;
    boolean tPrepared=false,tScrubbing=false; Runnable tTick;
    float[] tPeaks=null; long tPeaksBucket=100,tPeaksReady=0;
    boolean tPeaksLoading=false; int tPeaksPct=0; String tPeaksError=null;
    volatile int tWaveToken=0;
    SItem curItem(){ return sIndex>=0&&sIndex<sQueue.size()?sQueue.get(sIndex):null; }
    void startVideoStep(){
        SItem it=curItem(); if(it==null){ showDriftEditor(); return; }
        if(it.startMs<0){ it.startMs=0; it.endMs=it.dur; }
        showTrim();
    }
    void showTrim(){
        SItem it=curItem(); if(it==null){ showQueue(); return; }
        screen="trim";
        tStart=it.startMs; tEnd=it.endMs>it.startMs?it.endMs:it.dur;
        tDur=it.dur; tPlayhead=tStart; tViewStart=0; tViewDur=tDur;
        resetUndo(()->tStart+","+tEnd,st->{
            String[] p=st.split(","); tStart=Long.parseLong(p[0]); tEnd=Long.parseLong(p[1]);
            trimLabels(); if(tTimeline!=null) tTimeline.invalidate();
        });
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(20),dp(14),dp(20),dp(14));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        Button back=btn("← Back",x->{ saveTrimToItem(); showQueue(); });
        top.addView(back,lp(dp(170),dp(56),0));
        TextView t=tv("  Manual Trim — Video "+(sIndex+1)+" of "+sQueue.size()+" · "+clips.size()+" clips",24,ORANGE,true);
        top.addView(t,lp(0,-2,1));
        Button addTrim=btn("Additional Trim",x->{
            if(tEnd<=tStart){ toast("End must be after start"); return; }
            saveTrimToItem(); addCurrentClip();
            it.startMs=0; it.endMs=it.dur; showTrim();
            toast("Clip added — trim the same video again");
        });
        top.addView(addTrim,lp(dp(240),dp(56),0));
        Button next=btn("Next",x->{
            if(tEnd<=tStart){ toast("End must be after start"); return; }
            saveTrimToItem(); addCurrentClip();
            if(sIndex+1<sQueue.size()){ sIndex++; startVideoStep(); }
            else showDriftEditor();
        });
        LinearLayout.LayoutParams nxp=lp(dp(200),dp(56),0); nxp.leftMargin=dp(10);
        top.addView(next,nxp);
        m.addView(top,lp(-1,-2,0));
        TextView file=tv(it.name,14,LGREY,false); file.setSingleLine(true);
        file.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams fp=lp(-1,-2,0); fp.topMargin=dp(8); fp.bottomMargin=dp(6);
        m.addView(file,fp);
        FrameLayout box=new FrameLayout(this); box.setBackgroundColor(Color.BLACK);
        tVideo=new VideoView(this);
        box.addView(tVideo,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        m.addView(box,lp(-1,0,1));
        tScrub=new SeekBar(this); tScrub.setMax(1000);
        tScrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(user&&tDur>0) trimSeek(p*tDur/1000); }
            public void onStartTrackingTouch(SeekBar s){ tScrubbing=true; }
            public void onStopTrackingTouch(SeekBar s){ tScrubbing=false; }
        });
        m.addView(tScrub,lp(-1,-2,0));
        LinearLayout btnRow=row(); btnRow.setGravity(Gravity.CENTER);
        tPlayBtn=roundBtnS("▶","Play",x->trimTogglePlay());
        btnRow.addView(tPlayBtn);
        btnRow.addView(roundBtnS("↻","Restart",x->{
            pushUndoState(); tStart=0; tEnd=tDur; trimSeek(0);
            trimLabels(); if(tTimeline!=null) tTimeline.invalidate(); }));
        btnRow.addView(roundBtnS("◎←","Snap\nStart",x->trimSnap(true)));
        btnRow.addView(roundBtnS("◎→","Snap\nEnd",x->trimSnap(false)));
        btnRow.addView(roundBtnS("−","Zoom −",x->trimZoom(0.5f)));
        btnRow.addView(roundBtnS("+","Zoom +",x->trimZoom(2f)));
        m.addView(btnRow,lp(-1,-2,0));
        LinearLayout stampRow=row(); stampRow.setGravity(Gravity.BOTTOM);
        tStamps=tv("",14,Color.WHITE,false); tStamps.setSingleLine(true);
        stampRow.addView(tStamps,lp(0,-2,1));
        tPlayheadLabel=tv(fmtMs(tPlayhead),14,Color.WHITE,false);
        stampRow.addView(tPlayheadLabel,lp(-2,-2,0));
        m.addView(stampRow,lp(-1,-2,0));
        LinearLayout statusRow=row(); statusRow.setGravity(Gravity.BOTTOM);
        tStatus=tv("Preview loading",13,LGREY,false);
        statusRow.addView(tStatus,lp(0,-2,1));
        statusRow.addView(roundBtnS("↩","Undo",x->doUndo()));
        statusRow.addView(roundBtnS("↪","Redo",x->doRedo()));
        m.addView(statusRow,lp(-1,-2,0));
        tTimeline=new TimelineViewS();
        boolean land=getResources().getConfiguration().orientation
            ==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        m.addView(tTimeline,lp(-1,dp(land?84:132),0));
        m.addView(tv("Drag markers/playhead · pinch timeline to zoom · drag top strip to scroll",
            11,LGREY,false),lp(-1,-2,0));
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
        tPrepared=false;
        tVideo.setVideoURI(it.uri);
        tVideo.setOnPreparedListener(mp->{
            tPrepared=true;
            if(mp.getDuration()>0){ tDur=mp.getDuration();
                if(tEnd<=tStart||tEnd>tDur) tEnd=tDur;
                if(tViewDur<=0||tViewDur>tDur){ tViewDur=tDur; tViewStart=0; } }
            tStatus.setText("Preview ready");
            if(tPlayhead>0) tVideo.seekTo((int)tPlayhead);
            trimLabels(); if(tTimeline!=null) tTimeline.invalidate();
        });
        tVideo.setOnErrorListener((mp,w,e)->{
            tStatus.setText("Preview loading");
            toast("Preview could not play this file (codec?) — trimming may still work");
            return true;
        });
        tVideo.setOnCompletionListener(mp->trimPlayBtn());
        trimLabels();
        if(tTick!=null) ui.removeCallbacks(tTick);
        tTick=new Runnable(){ public void run(){
            if(!screen.equals("trim")) return;
            if(tVideo!=null&&tPrepared&&tVideo.isPlaying()){
                tPlayhead=tVideo.getCurrentPosition();
                if(tEnd>tStart&&tPlayhead>=tEnd){ tVideo.pause(); trimSeek(tEnd); }
                trimLabels(); if(tTimeline!=null) tTimeline.invalidate(); trimPlayBtn();
            }
            ui.postDelayed(this,100);
        }};
        ui.postDelayed(tTick,100);
        int token=++tWaveToken;
        final Uri uri=it.uri; final long dur=Math.max(tDur,1000);
        new Thread(()->decodeWaveformS(uri,dur,token)).start();
    }
    void saveTrimToItem(){
        SItem it=curItem(); if(it==null) return;
        it.startMs=tStart; it.endMs=tEnd;
        if(tVideo!=null&&tVideo.isPlaying()) tVideo.pause();
    }
    Button roundBtnS(String glyph,String label,View.OnClickListener l){
        Button b=new Button(this); b.setText(glyph); b.setAllCaps(false);
        b.setTextSize(20); b.setTextColor(Color.WHITE);
        android.graphics.drawable.GradientDrawable g=new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.rgb(255,178,94),ORANGE,Color.rgb(240,100,0)});
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        b.setBackground(g); b.setOnClickListener(l);
        b.setContentDescription(label);
        LinearLayout.LayoutParams p=lp(dp(64),dp(64),0);
        p.leftMargin=dp(6); p.rightMargin=dp(6); p.topMargin=dp(6); p.bottomMargin=dp(6);
        b.setLayoutParams(p);
        return b;
    }
    void trimSeek(long ms){
        tPlayhead=Math.max(0,Math.min(tDur,ms));
        if(tVideo!=null&&tPrepared) tVideo.seekTo((int)tPlayhead);
        trimLabels(); if(tTimeline!=null) tTimeline.invalidate();
    }
    void trimTogglePlay(){
        if(tVideo==null) return;
        if(tVideo.isPlaying()) tVideo.pause();
        else{
            if(tPlayhead<tStart||tPlayhead>=tEnd) trimSeek(tStart);
            tVideo.start();
        }
        trimPlayBtn();
    }
    void trimPlayBtn(){
        if(tPlayBtn!=null)
            tPlayBtn.setText(tVideo!=null&&tVideo.isPlaying()?"❚❚":"▶");
    }
    void trimSnap(boolean isStart){
        pushUndoState();
        if(isStart) tStart=Math.min(tPlayhead,tEnd);
        else tEnd=Math.max(tPlayhead,tStart);
        trimLabels(); if(tTimeline!=null) tTimeline.invalidate();
    }
    void trimZoom(float factor){
        if(tDur<=0) return;
        long center=tPlayhead;
        long nd=(long)(tViewDur/factor);
        nd=Math.max(1000,Math.min(tDur,nd));
        tViewStart=Math.max(0,Math.min(tDur-nd,center-nd/2));
        tViewDur=nd;
        if(tTimeline!=null) tTimeline.invalidate();
    }
    void trimLabels(){
        if(tStamps!=null) tStamps.setText(fmtMs(tStart)+" – "+fmtMs(tEnd)
            +"  ("+fmtMs(Math.max(0,tEnd-tStart))+")");
        if(tPlayheadLabel!=null) tPlayheadLabel.setText(fmtMs(tPlayhead));
        if(tScrub!=null&&tDur>0&&!tScrubbing)
            tScrub.setProgress((int)(tPlayhead*1000/tDur));
    }
    class TimelineViewS extends View{
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final ScaleGestureDetector pinch;
        int dragMode=0; float lastX; boolean moved;
        TimelineViewS(){
            super(MainActivity.this);
            setBackground(roundBg(PANEL,14));
            pinch=new ScaleGestureDetector(MainActivity.this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                    public boolean onScale(ScaleGestureDetector d){
                        if(tDur<=0||tViewDur<=0) return true;
                        float fx=d.getFocusX(); long ft=xToTime(fx);
                        long nd=(long)(tViewDur/d.getScaleFactor());
                        nd=Math.max(1000,Math.min(tDur,nd));
                        float frac=getWidth()==0?0.5f:fx/getWidth();
                        tViewStart=Math.max(0,Math.min(tDur-nd,ft-(long)(frac*nd)));
                        tViewDur=nd; invalidate(); return true;
                    }
                });
        }
        long xToTime(float x){
            if(getWidth()==0||tViewDur<=0) return 0;
            return tViewStart+(long)(x/getWidth()*tViewDur);
        }
        float timeToX(long t){
            if(tViewDur<=0) return 0;
            return (float)(t-tViewStart)/tViewDur*getWidth();
        }
        protected void onDraw(Canvas c){
            super.onDraw(c);
            int w=getWidth(),h=getHeight();
            if(tDur<=0){
                paint.setColor(LGREY); paint.setTextSize(dp(13));
                c.drawText("Waveform timeline",dp(12),h/2f,paint); return;
            }
            if(tViewDur<=0){ tViewDur=tDur; tViewStart=0; }
            float sx=timeToX(tStart),ex=timeToX(tEnd),px=timeToX(tPlayhead);
            paint.setColor(Color.argb(110,0,0,0));
            c.drawRect(0,0,Math.max(0,sx),h,paint);
            c.drawRect(Math.min(w,ex),0,w,h,paint);
            float[] pk=tPeaks;
            if(pk!=null){
                int bars=Math.max(1,w/dp(3));
                for(int i=0;i<bars;i++){
                    long t0=tViewStart+tViewDur*i/bars;
                    long t1=tViewStart+tViewDur*(i+1)/bars;
                    float peak=0;
                    if(tPeaksLoading&&t0>tPeaksReady) continue;
                    int b0=(int)(t0/tPeaksBucket),b1=Math.max(b0+1,(int)(t1/tPeaksBucket));
                    for(int b=b0;b<b1&&b<pk.length;b++)
                        if(b>=0&&pk[b]>peak) peak=pk[b];
                    float x=i*(float)w/bars;
                    float bh=Math.max(dp(2),peak*(h-dp(16)));
                    boolean inSel=t0>=tStart&&t0<=tEnd;
                    paint.setColor(inSel?Color.rgb(0x9F,0xC3,0xE8):Color.rgb(0x5E,0x6E,0x96));
                    c.drawRect(x,(h-bh)/2f,x+dp(2),(h+bh)/2f,paint);
                }
            }else if(!tPeaksLoading){
                paint.setColor(LGREY); paint.setTextSize(dp(12));
                c.drawText(tPeaksError!=null?tPeaksError:
                    "No waveform (audio could not be decoded)",dp(12),h/2f,paint);
            }
            if(tPeaksLoading){
                paint.setColor(LGREY); paint.setTextSize(dp(12));
                c.drawText("Waveform loading… "+tPeaksPct+"%",dp(12),dp(16),paint);
            }else if(pk!=null&&tPeaksError!=null){
                paint.setColor(LGREY); paint.setTextSize(dp(12));
                c.drawText(tPeaksError,dp(12),dp(16),paint);
            }
            paint.setColor(ORANGE); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            c.drawRect(Math.max(1,sx),1,Math.min(w-1,ex),h-1,paint);
            paint.setStyle(Paint.Style.FILL);
            drawHandle(c,sx,h); drawHandle(c,ex,h);
            paint.setColor(Color.WHITE); paint.setStrokeWidth(dp(2));
            c.drawLine(px,0,px,h,paint);
            android.graphics.Path tri=new android.graphics.Path();
            tri.moveTo(px-dp(6),0); tri.lineTo(px+dp(6),0); tri.lineTo(px,dp(9)); tri.close();
            c.drawPath(tri,paint);
        }
        void drawHandle(Canvas c,float x,int h){
            paint.setColor(ORANGE);
            RectF r=new RectF(x-dp(7),h/2f-dp(20),x+dp(7),h/2f+dp(20));
            c.drawRoundRect(r,dp(7),dp(7),paint);
            paint.setColor(Color.WHITE);
            c.drawRect(x-dp(1),h/2f-dp(10),x+dp(1),h/2f+dp(10),paint);
        }
        public boolean onTouchEvent(MotionEvent ev){
            if(tDur<=0) return true;
            pinch.onTouchEvent(ev);
            if(ev.getPointerCount()>1){ dragMode=0; return true; }
            float x=ev.getX(),y=ev.getY();
            switch(ev.getActionMasked()){
                case MotionEvent.ACTION_DOWN:{
                    moved=false; lastX=x;
                    float sx=timeToX(tStart),ex=timeToX(tEnd);
                    if(y<dp(18)&&tViewDur<tDur) dragMode=4;
                    else if(Math.abs(x-sx)<dp(28)){ dragMode=1; pushUndoState(); }
                    else if(Math.abs(x-ex)<dp(28)){ dragMode=2; pushUndoState(); }
                    else{ dragMode=3; trimSeek(xToTime(x)); }
                    return true;
                }
                case MotionEvent.ACTION_MOVE:{
                    moved=true;
                    long t=Math.max(0,Math.min(tDur,xToTime(x)));
                    if(dragMode==1){ tStart=Math.min(t,tEnd); trimLabels(); }
                    else if(dragMode==2){ tEnd=Math.max(t,tStart); trimLabels(); }
                    else if(dragMode==3) trimSeek(t);
                    else if(dragMode==4){
                        long dt=(long)((lastX-x)/getWidth()*tViewDur);
                        tViewStart=Math.max(0,Math.min(tDur-tViewDur,tViewStart+dt));
                    }
                    lastX=x; invalidate(); return true;
                }
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    if((dragMode==1||dragMode==2)&&!moved&&!sUndoStack.isEmpty())
                        sUndoStack.pop();
                    dragMode=0; return true;
            }
            return true;
        }
    }
    // waveform decode: first audio track, progressive peaks, stall/deadline guards (Nip)
    void decodeWaveformS(Uri uri,long dur,int token){
        long bucketMs=Math.max(100,dur/4000);
        int buckets=(int)Math.max(1,dur/bucketMs+1);
        float[] arr=new float[buckets];
        tPeaksBucket=bucketMs; tPeaks=arr; tPeaksReady=0; tPeaksPct=0;
        tPeaksError=null; tPeaksLoading=true;
        ui.post(()->{ if(tTimeline!=null) tTimeline.invalidate(); });
        try{
            int track=-1;
            MediaExtractor probe=new MediaExtractor();
            try{
                probe.setDataSource(this,uri,null);
                for(int i=0;i<probe.getTrackCount();i++){
                    String mime=probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                    if(mime!=null&&mime.startsWith("audio/")){ track=i; break; }
                }
            }finally{ probe.release(); }
            if(track<0) throw new Exception("no audio track");
            long deadline=System.currentTimeMillis()
                +Math.min(180000,Math.max(60000,dur/4));
            decodePeaksS(uri,track,arr,dur,bucketMs,token,deadline);
            if(token!=tWaveToken) return;
            tPeaksReady=dur; tPeaksPct=100;
        }catch(Exception e){
            if(token!=tWaveToken) return;
            boolean any=false; for(float v:arr) if(v>0){ any=true; break; }
            if(any) tPeaksError="Waveform partial ("+e.getMessage()
                +") — preview and markers still work";
            else{ tPeaks=null;
                tPeaksError="No waveform (audio could not be decoded: "+e.getMessage()
                    +") — preview and markers still work"; }
        }finally{
            if(token==tWaveToken){ tPeaksLoading=false;
                ui.post(()->{ if(tTimeline!=null) tTimeline.invalidate(); }); }
        }
    }
    void decodePeaksS(Uri uri,int track,float[] peaks,long dur,long bucketMs,
            int token,long deadline) throws Exception{
        MediaExtractor ex=new MediaExtractor();
        MediaCodec codec=null;
        try{
            ex.setDataSource(this,uri,null);
            MediaFormat fmt=ex.getTrackFormat(track);
            String mime=fmt.getString(MediaFormat.KEY_MIME);
            ex.selectTrack(track);
            codec=MediaCodec.createDecoderByType(mime);
            codec.configure(fmt,null,null,0); codec.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            boolean inDone=false,outDone=false;
            long lastProgress=System.currentTimeMillis();
            int sampleStride=16; long sampleCount=0;
            while(!outDone){
                if(token!=tWaveToken) throw new Exception("cancelled");
                if(System.currentTimeMillis()>deadline)
                    throw new Exception("waveform timed out");
                if(System.currentTimeMillis()-lastProgress>12000)
                    throw new Exception("audio decode stalled");
                if(!inDone){
                    int inIdx=codec.dequeueInputBuffer(10000);
                    if(inIdx>=0){
                        java.nio.ByteBuffer in=codec.getInputBuffer(inIdx);
                        int size=ex.readSampleData(in,0);
                        if(size<0){
                            codec.queueInputBuffer(inIdx,0,0,0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone=true;
                        }else{
                            codec.queueInputBuffer(inIdx,0,size,ex.getSampleTime(),0);
                            ex.advance();
                        }
                    }
                }
                int outIdx=codec.dequeueOutputBuffer(info,10000);
                if(outIdx>=0){
                    lastProgress=System.currentTimeMillis();
                    if(info.size>0){
                        java.nio.ByteBuffer out=codec.getOutputBuffer(outIdx);
                        out.position(info.offset); out.limit(info.offset+info.size);
                        long ptsMs=info.presentationTimeUs/1000;
                        int bucket=(int)(ptsMs/bucketMs);
                        // 16-bit PCM peaks, strided
                        while(out.remaining()>=2){
                            short s=out.getShort();
                            if((sampleCount++%sampleStride)==0&&bucket>=0&&bucket<peaks.length){
                                float v=Math.abs(s)/32768f;
                                if(v>peaks[bucket]) peaks[bucket]=v;
                            }
                        }
                        int pct=(int)Math.max(0,Math.min(100,ptsMs*100/Math.max(1,dur)));
                        if(pct!=tPeaksPct){
                            tPeaksPct=pct; tPeaksReady=ptsMs;
                            ui.post(()->{ if(tTimeline!=null) tTimeline.invalidate(); });
                        }
                    }
                    codec.releaseOutputBuffer(outIdx,false);
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0) outDone=true;
                }
            }
        }finally{
            if(codec!=null){ try{ codec.stop(); }catch(Exception ignored){}
                try{ codec.release(); }catch(Exception ignored){} }
            ex.release();
        }
    }
    // ---------- frame pick (within trimmed range, single preview) ----------
    // Cat 0.02: only 1 preview; whichever frame it stops on is auto-picked;
    // play controls; selection only from the trimmed range. The old
    // separate "Selected frame" still lagged behind a retriever backlog
    // and looked stuck, so it is gone: the preview IS the pick.
    VideoView fVideo; SeekBar fScrub; TextView fTime; Button fPlayBtn;
    long fPos=0; boolean fScrubbing=false; Runnable fTick;
    long clampFrame(long pos){
        SItem it=curItem(); if(it==null) return pos;
        return Math.max(it.startMs,Math.min(it.endMs,pos));
    }
    void captureStoppedFrame(){
        // auto-pick: wherever playback/scrub stops, clamped to trimmed range
        if(fVideo!=null){
            try{ fPos=clampFrame(fVideo.getCurrentPosition()); }
            catch(Exception ignored){ fPos=clampFrame(fPos); }
        }else fPos=clampFrame(fPos);
        SItem it=curItem(); if(it!=null) it.frameMs=fPos;
        if(it!=null&&it.endMs>it.startMs&&fScrub!=null)
            fScrub.setProgress((int)(1000*(fPos-it.startMs)/(it.endMs-it.startMs)));
        frameTimeLabel();
    }
    void framePlayPause(){
        SItem it=curItem(); if(it==null||fVideo==null) return;
        if(fVideo.isPlaying()){
            fVideo.pause(); captureStoppedFrame();
            if(fPlayBtn!=null) fPlayBtn.setText("▶ Play");
        }else{
            if(fPos>=it.endMs) frameSeek(it.startMs);
            else if(fVideo.getCurrentPosition()<it.startMs
                    ||fVideo.getCurrentPosition()>it.endMs)
                fVideo.seekTo((int)fPos);
            fVideo.start();
            if(fPlayBtn!=null) fPlayBtn.setText("❚❚ Pause");
        }
    }
    void showFramePick(){
        SItem it=curItem(); if(it==null){ showQueue(); return; }
        screen="frame";
        it.frameMs=clampFrame(it.frameMs<0?it.startMs:it.frameMs);
        fPos=it.frameMs;
        resetUndo(()->String.valueOf(fPos),st->{ frameSeek(Long.parseLong(st)); });
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(20),dp(14),dp(20),dp(14));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        Button back=btn("← Back",x->{
            if(fVideo!=null&&fVideo.isPlaying()) fVideo.pause();
            captureStoppedFrame(); stopFrameVideo(); showTrim(); });
        top.addView(back,lp(dp(170),dp(56),0));
        TextView t=tv("  Pick a frame — Video "+(sIndex+1)+" of "+sQueue.size(),24,ORANGE,true);
        top.addView(t,lp(0,-2,1));
        Button skip=btn("Skip",x->confirmSkip());
        LinearLayout.LayoutParams skp=lp(dp(160),dp(56),0); skp.rightMargin=dp(10);
        top.addView(skip,skp);
        Button next=btn("Next",x->{
            if(fVideo!=null&&fVideo.isPlaying()) fVideo.pause();
            captureStoppedFrame();
            it.skippedThumb=false; stopFrameVideo();
            openThumbnailStep();
        });
        top.addView(next,lp(dp(200),dp(56),0));
        m.addView(top,lp(-1,-2,0));
        m.addView(tv(it.name+"  ·  trimmed "+fmtMs(it.startMs)+" – "+fmtMs(it.endMs)
            +"  ·  stop on a frame to pick it",14,LGREY,false),lp(-1,-2,0));
        FrameLayout box=new FrameLayout(this); box.setBackgroundColor(Color.BLACK);
        fVideo=new VideoView(this);
        box.addView(fVideo,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        box.setOnClickListener(x->framePlayPause());
        LinearLayout.LayoutParams midp=lp(-1,0,1); midp.topMargin=dp(10);
        m.addView(box,midp);
        fScrub=new SeekBar(this); fScrub.setMax(1000);
        fScrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(!user) return;
                // scrub maps only across the trimmed range
                long pos=it.startMs+p*(it.endMs-it.startMs)/1000;
                fPos=clampFrame(pos);
                if(fVideo!=null) fVideo.seekTo((int)fPos);
                frameTimeLabel();
            }
            public void onStartTrackingTouch(SeekBar s){
                fScrubbing=true; pushUndoState();
                if(fVideo!=null&&fVideo.isPlaying()){
                    fVideo.pause();
                    if(fPlayBtn!=null) fPlayBtn.setText("▶ Play");
                }
            }
            public void onStopTrackingTouch(SeekBar s){
                fScrubbing=false; captureStoppedFrame();
            }
        });
        m.addView(fScrub,lp(-1,-2,0));
        // play controls: start / -5s / play-pause / +5s / end, all clamped
        LinearLayout br=row(); br.setGravity(Gravity.CENTER_VERTICAL);
        Button toStart=btn("⏮ Start",x->{ pushUndoState(); frameSeek(it.startMs); });
        br.addView(toStart,lp(dp(150),dp(56),0));
        Button back5=btn("−5s",x->{ pushUndoState(); frameSeek(fPos-5000); });
        LinearLayout.LayoutParams b5p=lp(dp(110),dp(56),0); b5p.leftMargin=dp(10);
        br.addView(back5,b5p);
        fPlayBtn=btn("▶ Play",x->framePlayPause());
        LinearLayout.LayoutParams pp=lp(dp(190),dp(56),0); pp.leftMargin=dp(10);
        br.addView(fPlayBtn,pp);
        Button fwd5=btn("+5s",x->{ pushUndoState(); frameSeek(fPos+5000); });
        LinearLayout.LayoutParams f5p=lp(dp(110),dp(56),0); f5p.leftMargin=dp(10);
        br.addView(fwd5,f5p);
        Button toEnd=btn("End ⏭",x->{ pushUndoState(); frameSeek(it.endMs); });
        LinearLayout.LayoutParams tep=lp(dp(150),dp(56),0); tep.leftMargin=dp(10);
        br.addView(toEnd,tep);
        fTime=tv("",15,LGREY,false);
        LinearLayout.LayoutParams ftp=lp(0,-2,1); ftp.leftMargin=dp(16);
        br.addView(fTime,ftp);
        m.addView(br,lp(-1,-2,0));
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
        fVideo.setVideoURI(it.uri);
        fVideo.setOnPreparedListener(mp->{
            fVideo.seekTo((int)Math.max(1,clampFrame(fPos))); });
        fVideo.setOnErrorListener((mp,w,e)->{ toast("Preview could not play this file"); return true; });
        frameTimeLabel();
        if(fTick!=null) ui.removeCallbacks(fTick);
        fTick=new Runnable(){ public void run(){
            if(!screen.equals("frame")) return;
            if(fVideo!=null&&fVideo.isPlaying()){
                long pos=fVideo.getCurrentPosition();
                if(pos>=it.endMs){
                    fVideo.pause(); fPos=it.endMs;
                    fVideo.seekTo((int)fPos);
                    if(fPlayBtn!=null) fPlayBtn.setText("▶ Play");
                    it.frameMs=fPos;
                }else if(pos<it.startMs){
                    fVideo.seekTo((int)it.startMs); fPos=it.startMs;
                }else fPos=pos;
                if(!fScrubbing&&it.endMs>it.startMs)
                    fScrub.setProgress((int)(1000*(fPos-it.startMs)/(it.endMs-it.startMs)));
                frameTimeLabel();
            }
            ui.postDelayed(this,100);
        }};
        ui.postDelayed(fTick,100);
        if(it.endMs>it.startMs)
            fScrub.setProgress((int)(1000*(fPos-it.startMs)/(it.endMs-it.startMs)));
    }
    void frameSeek(long pos){
        SItem it=curItem(); if(it==null) return;
        boolean wasPlaying=fVideo!=null&&fVideo.isPlaying();
        if(wasPlaying) fVideo.pause();
        fPos=clampFrame(pos);
        it.frameMs=fPos;
        if(fVideo!=null) fVideo.seekTo((int)fPos);
        if(it.endMs>it.startMs&&fScrub!=null)
            fScrub.setProgress((int)(1000*(fPos-it.startMs)/(it.endMs-it.startMs)));
        if(fPlayBtn!=null) fPlayBtn.setText("▶ Play");
        frameTimeLabel();
    }
    void frameTimeLabel(){
        SItem it=curItem(); if(it==null||fTime==null) return;
        fTime.setText(fmtMs(fPos)+"  (trimmed "+fmtMs(it.startMs)+" – "+fmtMs(it.endMs)+")");
    }
    void stopFrameVideo(){
        if(fTick!=null) ui.removeCallbacks(fTick);
        if(fVideo!=null){ try{ fVideo.stopPlayback(); }catch(Exception ignored){} }
    }
    void confirmSkip(){
        SItem it=curItem(); if(it==null) return;
        new AlertDialog.Builder(this)
            .setTitle("Skip thumbnail?")
            .setMessage("Skip the thumbnail for \""+it.name+"\"? The trimmed video "
                +"will be queued as-is, with no thumbnail first frame.")
            .setPositiveButton("Skip",(d,w)->{
                if(fVideo!=null&&fVideo.isPlaying()) fVideo.pause();
                captureStoppedFrame(); it.skippedThumb=true; it.done=true;
                it.thumbFile=null; it.layersJson=null;
                stopFrameVideo(); advanceAfterVideo();
            })
            .setNegativeButton("Cancel",null).show();
    }
    void advanceAfterVideo(){
        if(sIndex+1<sQueue.size()){ sIndex++; startVideoStep(); }
        else showFinalReview();
    }
    // ---------- thumbnail step (Thumbnail Maker editor + templates) ----------
    String sLastLayers=null; long sLastMark=0;
    String layersState(){
        JSONArray a=new JSONArray();
        for(Layer l:layers) a.put(layerToJson(l));
        return a.toString();
    }
    void restoreLayersState(String st){
        try{
            JSONArray a=new JSONArray(st);
            layers.clear(); selected=null; transform=null;
            for(int i=0;i<a.length();i++){
                JSONObject o=a.optJSONObject(i);
                if(o!=null) layers.add(layerFromJson(o));
            }
            if(!layers.isEmpty()) selected=layers.get(0);
            sLastLayers=st;
            rebuildCanvas(); refreshLayers(); refreshProps();
        }catch(Exception e){}
    }
    void editorMarkDirtyHook(){
        if(!shortsMode||!screen.equals("editor")) return;
        String cur=layersState();
        if(sLastLayers==null){ sLastLayers=cur; return; }
        if(cur.equals(sLastLayers)) return;
        long now=System.currentTimeMillis();
        if(now-sLastMark<900) return; // coalesce slider/text bursts
        sUndoStack.push(sLastLayers);
        while(sUndoStack.size()>10) sUndoStack.removeLast();
        sRedoStack.clear();
        sLastLayers=cur; sLastMark=now;
    }
    void openThumbnailStep(){
        SItem it=pngThumbMode?thumbSource:curItem(); if(it==null){ showQueue(); return; }
        toast("Loading frame…");
        new Thread(()->{
            Bitmap frame=null;
            try{ MediaMetadataRetriever r=new MediaMetadataRetriever();
                r.setDataSource(this,it.uri);
                frame=r.getFrameAtTime(it.frameMs*1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST);
                r.release();
            }catch(Exception ignored){}
            if(frame==null){ ui.post(()->toast("Could not grab that frame")); return; }
            // cap canvas long edge at 1920
            int w=frame.getWidth(),h=frame.getHeight();
            float sc=Math.min(1f,1920f/Math.max(w,h));
            int cw=Math.max(16,Math.round(w*sc)),ch=Math.max(16,Math.round(h*sc));
            Bitmap baseBmp=(cw==w&&ch==h)?frame:
                Bitmap.createScaledBitmap(frame,cw,ch,true);
            File dir=new File(getFilesDir(),"pngvlogging"); dir.mkdirs();
            File baseFile=new File(dir,"base-"+sIndex+"-"+System.currentTimeMillis()+".png");
            try(FileOutputStream o=new FileOutputStream(baseFile)){
                baseBmp.compress(Bitmap.CompressFormat.PNG,100,o);
            }catch(Exception e){
                ui.post(()->toast("Could not save frame")); return;
            }
            it.baseFile=baseFile.getAbsolutePath();
            it.canvasW=cw; it.canvasH=ch;
            final Bitmap fb=baseBmp;
            ui.post(()->{
                shortsMode=true;
                projectName=it.name.replaceAll("\\.[^.]+$","");
                canvasW=cw; canvasH=ch; projectIndex=-1; dirty=false;
                layers.clear(); selected=null; transform=null;
                Layer base=new Layer();
                base.type="image"; base.name="(Base Layer)";
                base.uri=Uri.fromFile(baseFile).toString();
                base.bmp=fb; base.cx=.5f; base.cy=.5f; base.w=1f; base.h=1f;
                base.aspect=(float)ch/cw;
                if(it.layersJson!=null){
                    // returning: restore layers, Base Layer screenshot replaced
                    try{
                        JSONArray a=new JSONArray(it.layersJson);
                        for(int i=0;i<a.length();i++){
                            JSONObject o=a.optJSONObject(i); if(o==null) continue;
                            if(o.optString("name").equals("(Base Layer)")) continue;
                            layers.add(layerFromJson(o));
                        }
                    }catch(Exception ignored){}
                }
                layers.add(base); // bottom
                if(!layers.isEmpty()) selected=layers.get(0);
                resetUndo(this::layersState,this::restoreLayersState);
                sLastLayers=layersState(); sLastMark=0;
                showEditor();
            });
        }).start();
    }
    Layer baseLayer(){
        for(Layer l:layers) if(l.name.equals("(Base Layer)")) return l;
        return null;
    }
    void editorQueueNext(){
        if(pngThumbMode){ finishPngThumbnail(); return; }
        SItem it=curItem(); if(it==null) return;
        // render thumbnail composite for first frame + final list
        new Thread(()->{
            Bitmap comp=null; File thumbFile=null;
            try{
                comp=renderComposite(true);
                File dir=new File(getFilesDir(),"pngvlogging"); dir.mkdirs();
                thumbFile=new File(dir,"thumb-"+sIndex+"-"+System.currentTimeMillis()+".png");
                try(FileOutputStream o=new FileOutputStream(thumbFile)){
                    comp.compress(Bitmap.CompressFormat.PNG,100,o);
                }
            }catch(Exception e){}
            final File tf=thumbFile;
            ui.post(()->{
                it.layersJson=layersState();
                it.thumbFile=tf!=null?tf.getAbsolutePath():null;
                it.skippedThumb=false; it.done=true;
                shortsMode=false;
                advanceAfterVideo();
            });
        }).start();
    }
    void editorBackToFrame(){
        if(pngThumbMode){ shortsMode=false; pngThumbMode=false; showThumbPick(); return; }
        SItem it=curItem();
        if(it!=null) it.layersJson=layersState();
        shortsMode=false;
        showFramePick();
    }
    // templates: everything except (Base Layer)
    JSONArray templates(){
        try{ return new JSONArray(prefs.getString("templates","[]")); }
        catch(Exception e){ return new JSONArray(); }
    }
    void saveTemplates(JSONArray a){
        prefs.edit().putString("templates",a.toString()).apply();
    }
    View templatePanel(){
        LinearLayout p=col(); p.setPadding(dp(10),dp(8),dp(10),dp(8));
        p.setBackground(roundBg(PANEL,14));
        LinearLayout.LayoutParams pp=lp(-1,-2,0); pp.topMargin=dp(10);
        p.setLayoutParams(pp);
        LinearLayout head=row(); head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(tv("Template",16,ORANGE,true),lp(0,-2,1));
        Button cog=smallBtn("⚙",x->templateManage());
        head.addView(cog,lp(dp(56),dp(48),0));
        p.addView(head,lp(-1,-2,0));
        JSONArray ts=templates();
        String[] names=new String[Math.max(1,ts.length())];
        if(ts.length()==0) names[0]="No templates yet";
        for(int i=0;i<ts.length();i++)
            names[i]=ts.optJSONObject(i)==null?"Template":
                ts.optJSONObject(i).optString("name","Template");
        Button drop=smallBtn("Apply template  ▾",x->{
            JSONArray cur=templates();
            if(cur.length()==0){ toast("No templates yet — Save Template first"); return; }
            String[] ns=new String[cur.length()];
            for(int i=0;i<cur.length();i++)
                ns[i]=cur.optJSONObject(i).optString("name","Template");
            new AlertDialog.Builder(this).setTitle("Apply template")
                .setItems(ns,(d,w)->applyTemplate(cur.optJSONObject(w))).show();
        });
        LinearLayout.LayoutParams dp3=lp(-1,dp(50),0); dp3.topMargin=dp(6);
        p.addView(drop,dp3);
        Button save=smallBtn("Save Template",x->saveTemplateDialog());
        LinearLayout.LayoutParams sp2=lp(-1,dp(50),0); sp2.topMargin=dp(6);
        p.addView(save,sp2);
        return p;
    }
    void applyTemplate(JSONObject t){
        if(t==null) return;
        pushUndoState();
        Layer base=baseLayer();
        layers.clear();
        JSONArray ls=t.optJSONArray("layers");
        if(ls!=null) for(int i=0;i<ls.length();i++){
            JSONObject o=ls.optJSONObject(i); if(o==null) continue;
            if(o.optString("name").equals("(Base Layer)")) continue;
            layers.add(layerFromJson(o));
        }
        if(base!=null) layers.add(base);
        selected=layers.isEmpty()?null:layers.get(0);
        transform=null; sLastMark=System.currentTimeMillis(); markDirty();
        sLastLayers=layersState();
        rebuildCanvas(); refreshLayers(); refreshProps();
        toast("Template applied: "+t.optString("name"));
    }
    void saveTemplateDialog(){
        LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
        EditText name=dialogField(f,"Template name","Template "+(templates().length()+1));
        new AlertDialog.Builder(this).setTitle("Save Template (save as)")
            .setView(f)
            .setPositiveButton("Save",(d,w)->{
                String n=name.getText().toString().trim();
                if(n.isEmpty()) n="Template";
                JSONArray ts=templates();
                // always save-as, never overwrite: suffix duplicates
                String base=n; int k=2; boolean clash=true;
                while(clash){
                    clash=false;
                    for(int i=0;i<ts.length();i++)
                        if(ts.optJSONObject(i)!=null
                                &&ts.optJSONObject(i).optString("name").equals(n)){
                            clash=true; n=base+" ("+(k++)+")"; break; }
                }
                try{
                    JSONObject t=new JSONObject();
                    t.put("name",n); t.put("created",System.currentTimeMillis());
                    t.put("canvasW",canvasW); t.put("canvasH",canvasH);
                    JSONArray ls=new JSONArray();
                    for(Layer l:layers)
                        if(!l.name.equals("(Base Layer)")) ls.put(layerToJson(l));
                    t.put("layers",ls);
                    ts.put(t); saveTemplates(ts);
                    toast("Template saved: "+n);
                    showEditor(); // refresh template panel
                }catch(Exception e){ toast("Save template failed"); }
            })
            .setNegativeButton("Cancel",null).show();
    }
    void templateManage(){
        JSONArray ts=templates();
        if(ts.length()==0){ toast("No templates yet"); return; }
        LinearLayout m=col(); m.setPadding(dp(16),dp(8),dp(16),dp(8));
        ScrollView sv=new ScrollView(this); LinearLayout list=col(); sv.addView(list);
        m.addView(sv,lp(-1,dp(420),0));
        AlertDialog dlg=new AlertDialog.Builder(this)
            .setTitle("Template management").setView(m)
            .setPositiveButton("Done",(d,w)->showEditor()).create();
        Runnable[] refresh={null};
        refresh[0]=()->{
            list.removeAllViews();
            JSONArray cur=templates();
            for(int i=0;i<cur.length();i++){
                final int idx=i;
                JSONObject t=cur.optJSONObject(i); if(t==null) continue;
                LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(dp(8),dp(8),dp(8),dp(8));
                r.setBackground(roundBg(ROW,12));
                LinearLayout.LayoutParams rp=lp(-1,-2,0); rp.bottomMargin=dp(8);
                r.setLayoutParams(rp);
                LinearLayout mid=col();
                mid.addView(tv(t.optString("name","Template"),16,Color.WHITE,true));
                int lc=t.optJSONArray("layers")==null?0:t.optJSONArray("layers").length();
                mid.addView(tv(lc+" layers",13,LGREY,false));
                r.addView(mid,lp(0,-2,1));
                Button up=smallBtn("↑",x->{
                    JSONArray a=templates();
                    if(idx>0) try{
                        JSONObject tmp=a.optJSONObject(idx);
                        a.put(idx,a.optJSONObject(idx-1)); a.put(idx-1,tmp);
                        saveTemplates(a); refresh[0].run();
                    }catch(Exception ignored){}
                });
                r.addView(up,lp(dp(52),dp(48),0));
                Button down=smallBtn("↓",x->{
                    JSONArray a=templates();
                    if(idx<a.length()-1) try{
                        JSONObject tmp=a.optJSONObject(idx);
                        a.put(idx,a.optJSONObject(idx+1)); a.put(idx+1,tmp);
                        saveTemplates(a); refresh[0].run();
                    }catch(Exception ignored){}
                });
                r.addView(down,lp(dp(52),dp(48),0));
                Button ren=smallBtn("Rename",x->{
                    LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
                    EditText name=dialogField(f,"Template name",
                        t.optString("name","Template"));
                    name.setSelection(name.getText().length());
                    new AlertDialog.Builder(this).setTitle("Rename template")
                        .setView(f)
                        .setPositiveButton("Rename",(d,w)->{
                            String n=name.getText().toString().trim();
                            if(n.isEmpty()){ toast("Name cannot be empty"); return; }
                            JSONArray a=templates();
                            if(idx<0||idx>=a.length()) return;
                            // never overwrite another template's name: suffix
                            String base=n; int k=2; boolean clash=true;
                            while(clash){
                                clash=false;
                                for(int j=0;j<a.length();j++)
                                    if(j!=idx&&a.optJSONObject(j)!=null
                                            &&a.optJSONObject(j).optString("name").equals(n)){
                                        clash=true; n=base+" ("+(k++)+")"; break; }
                            }
                            try{
                                JSONObject nt=a.optJSONObject(idx);
                                if(nt!=null){ nt.put("name",n); a.put(idx,nt); }
                                saveTemplates(a);
                                toast("Template renamed: "+n);
                                refresh[0].run();
                            }catch(Exception e){ toast("Rename failed"); }
                        })
                        .setNegativeButton("Cancel",null).show();
                });
                LinearLayout.LayoutParams renp=lp(-2,dp(48),0); renp.leftMargin=dp(8);
                r.addView(ren,renp);
                Button del=smallBtn("Delete",x->confirm("Delete template?",
                    t.optString("name"),()->{
                        JSONArray a=templates();
                        JSONArray b=new JSONArray();
                        for(int j=0;j<a.length();j++) if(j!=idx) b.put(a.optJSONObject(j));
                        saveTemplates(b); refresh[0].run();
                    }));
                LinearLayout.LayoutParams delp=lp(-2,dp(48),0); delp.leftMargin=dp(8);
                r.addView(del,delp);
                list.addView(r);
            }
        };
        refresh[0].run();
        LinearLayout sortRow=row();
        Button sortName=smallBtn("Sort A–Z",x->{
            sortTemplates(true); refresh[0].run(); });
        sortRow.addView(sortName,lp(0,dp(50),1));
        Button sortNew=smallBtn("Sort newest",x->{
            sortTemplates(false); refresh[0].run(); });
        LinearLayout.LayoutParams snp=lp(0,dp(50),1); snp.leftMargin=dp(8);
        sortRow.addView(sortNew,snp);
        m.addView(sortRow,lp(-1,-2,0));
        dlg.show();
    }
    void sortTemplates(boolean byName){
        JSONArray ts=templates();
        ArrayList<JSONObject> list=new ArrayList<>();
        for(int i=0;i<ts.length();i++) if(ts.optJSONObject(i)!=null) list.add(ts.optJSONObject(i));
        if(byName) list.sort(Comparator.comparing(
            t->t.optString("name").toLowerCase(Locale.US)));
        else list.sort((a,b)->Long.compare(b.optLong("created"),a.optLong("created")));
        JSONArray out=new JSONArray();
        for(JSONObject t:list) out.put(t);
        saveTemplates(out);
    }
    // ---------- final review + render ----------
    void showFinalReview(){
        screen="final"; shortsMode=false;
        resetUndo(null,null);
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(24),dp(16),dp(24),dp(16));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        Button back=btn("← Back",x->{
            if(!sQueue.isEmpty()){ sIndex=sQueue.size()-1; startVideoStep(); }
            else showQueue();
        });
        top.addView(back,lp(dp(170),dp(56),0));
        TextView t=tv("  Review ("+sQueue.size()+" videos)",26,ORANGE,true);
        top.addView(t,lp(0,-2,1));
        Button render=btn("Render",x->startRender(null));
        top.addView(render,lp(dp(220),dp(60),0));
        m.addView(top,lp(-1,-2,0));
        m.addView(tv("Double-tap a video to preview the trimmed portion",
            13,LGREY,false),lp(-1,-2,0));
        ScrollView sv=new ScrollView(this);
        LinearLayout list=col(); sv.addView(list);
        LinearLayout.LayoutParams svp=lp(-1,0,1); svp.topMargin=dp(12);
        m.addView(sv,svp);
        for(int i=0;i<sQueue.size();i++){
            SItem it=sQueue.get(i);
            LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(12),dp(10),dp(12),dp(10));
            r.setBackground(roundBg(PANEL,16));
            LinearLayout.LayoutParams rp=lp(-1,dp(118),0); rp.bottomMargin=dp(10);
            r.setLayoutParams(rp);
            r.addView(tv((i+1)+".",18,ORANGE,true),lp(dp(44),-2,0));
            ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if(it.thumbFile!=null){
                Bitmap b=BitmapFactory.decodeFile(it.thumbFile);
                if(b!=null) iv.setImageBitmap(b); else loadThumb(iv,it.uri,320);
            }else loadThumb(iv,it.uri,320);
            r.addView(iv,lp(dp(150),dp(96),0));
            LinearLayout mid=col(); mid.setPadding(dp(14),0,0,0);
            TextView nm=tv(it.name,18,Color.WHITE,true);
            nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(nm);
            mid.addView(tv("Trim "+fmtMs(it.startMs)+" – "+fmtMs(it.endMs)
                +" ("+fmtMs(Math.max(0,it.endMs-it.startMs))+")"
                +(it.skippedThumb?" · no thumbnail":" · thumbnail first frame"),
                14,LGREY,false));
            r.addView(mid,lp(0,-2,1));
            GestureDetector gd=new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener(){
                    public boolean onDown(MotionEvent e){ return true; }
                    public boolean onDoubleTap(MotionEvent e){
                        showPreview(it.uri,it.name,it.startMs,it.endMs); return true; }
                });
            r.setOnTouchListener((v,e)->gd.onTouchEvent(e));
            list.addView(r);
        }
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
    }
    volatile boolean sRenderCancel=false;
    String sRenderReport="";
    final ArrayList<SItem> sFailed=new ArrayList<>();
    final ArrayList<String[]> sOutputs=new ArrayList<>(); // name, uri
    AlertDialog sProgressDlg; TextView sProgressText; ProgressBar sProgressBar;
    void startRender(ArrayList<SItem> only){
        ArrayList<SItem> todo=only!=null?only:new ArrayList<>(sQueue);
        if(todo.isEmpty()){ toast("Nothing to render"); return; }
        sRenderCancel=false; sFailed.clear(); sOutputs.clear();
        LinearLayout box=col(); box.setPadding(dp(20),dp(16),dp(20),dp(8));
        sProgressText=tv("Starting…",15,Color.DKGRAY,false);
        box.addView(sProgressText);
        sProgressBar=new ProgressBar(this,null,
            android.R.attr.progressBarStyleHorizontal);
        sProgressBar.setMax(100);
        sProgressBar.getProgressDrawable().setTint(ORANGE);
        box.addView(sProgressBar);
        sProgressDlg=new AlertDialog.Builder(this).setTitle("Render")
            .setView(box).setCancelable(false)
            .setNegativeButton("Cancel",(d,w)->sRenderCancel=true).show();
        new Thread(()->{
            StringBuilder report=new StringBuilder();
            for(int i=0;i<todo.size();i++){
                SItem it=todo.get(i);
                if(sRenderCancel){ report.append("(cancelled)\n"); break; }
                final int idx=i;
                ui.post(()->{
                    sProgressText.setText((idx+1)+" / "+todo.size()+"  "+it.name);
                    sProgressBar.setProgress(idx*100/todo.size());
                });
                try{
                    String[] out=renderItem(it,pct->ui.post(()->
                        sProgressBar.setProgress((idx*100+pct)/todo.size())));
                    sOutputs.add(out);
                    report.append("✓ ").append(it.name).append(" → ").append(out[0])
                        .append("  (").append(fmtMs(it.startMs)).append(" → ")
                        .append(fmtMs(it.endMs)).append(")")
                        .append(it.skippedThumb?"":" · thumbnail first frame")
                        .append("\n");
                }catch(Exception e){
                    sFailed.add(it);
                    report.append("✗ ").append(it.name).append(" — ")
                        .append(e.getMessage()).append("\n");
                }
            }
            sRenderReport=report.toString().trim();
            if(sRenderReport.isEmpty()) sRenderReport="Nothing was rendered.";
            ui.post(()->{
                if(sProgressDlg!=null) sProgressDlg.dismiss();
                showCompletedS();
            });
        }).start();
    }
    void showCompletedS(){
        screen="completed"; resetUndo(null,null);
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setGravity(Gravity.CENTER_HORIZONTAL);
        m.setPadding(dp(32),dp(24),dp(32),dp(24));
        TextView title=tv("Completed",34,ORANGE,true); title.setGravity(Gravity.CENTER);
        m.addView(title,lp(-1,-2,0));
        ScrollView sv=new ScrollView(this);
        sv.setBackground(roundBg(PANEL,16));
        LinearLayout body=col(); body.setPadding(dp(16),dp(14),dp(16),dp(14));
        body.addView(tv(sRenderReport+"\n\nSaved to: DCIM/Orange Cat PNGVlogging",
            15,Color.WHITE,false));
        if(!sOutputs.isEmpty()){
            body.addView(tv("\nTap an output name to play it:",13,LGREY,false));
            for(String[] out:sOutputs){
                TextView row=tv("▶  "+out[0],16,Color.rgb(255,178,94),true);
                row.setPadding(dp(8),dp(12),dp(8),dp(12));
                row.setBackground(roundBg(ROW,10));
                LinearLayout.LayoutParams rp=lp(-1,-2,0); rp.topMargin=dp(8);
                row.setLayoutParams(rp);
                final String uri=out[1];
                row.setOnClickListener(x->{
                    Intent i=new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(Uri.parse(uri),"video/*");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try{ startActivity(i); }
                    catch(Exception e){ toast("No video player found"); }
                });
                body.addView(row);
            }
        }
        sv.addView(body);
        LinearLayout.LayoutParams svp=lp(-1,0,1); svp.topMargin=dp(16);
        m.addView(sv,svp);
        if(!sFailed.isEmpty()){
            Button redo=btn("Redo Failed Exports ("+sFailed.size()+")",
                x->startRender(new ArrayList<>(sFailed)));
            LinearLayout.LayoutParams rp=lp(-1,dp(60),0); rp.topMargin=dp(12);
            m.addView(redo,rp);
        }
        Button cont=btn("Back to Editor",x->showDriftEditor());
        LinearLayout.LayoutParams cp=lp(-1,dp(60),0); cp.topMargin=dp(12);
        m.addView(cont,cp);
        Button quit=btn("Quit",x->finish());
        LinearLayout.LayoutParams qp=lp(-1,dp(60),0); qp.topMargin=dp(12);
        m.addView(quit,qp);
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
    }
    interface PctCbS{ void onPct(int pct); }
    String uniqueOutName(String sourceName){
        String base=sourceName.replaceAll("\\.[^.]+$","")
            .replaceAll("[\\\\/:*?\"<>|]","_");
        if(base.isEmpty()) base="pngvlog";
        HashSet<String> existing=new HashSet<>();
        try(Cursor c=getContentResolver().query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                MediaStore.MediaColumns.RELATIVE_PATH+" LIKE ?",
                new String[]{"DCIM/Orange Cat PNGVlogging%"},null)){
            if(c!=null) while(c.moveToNext()) existing.add(c.getString(0));
        }catch(Exception ignored){}
        String cand=base+".mp4"; int n=1;
        while(existing.contains(cand))
            cand=String.format(Locale.US,"%s%02d.mp4",base,n++);
        return cand;
    }
    Uri createOutVideo(String name) throws Exception{
        ContentValues v=new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        v.put(MediaStore.MediaColumns.MIME_TYPE,"video/mp4");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH,"DCIM/Orange Cat PNGVlogging");
        v.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri uri=getContentResolver().insert(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,v);
        if(uri==null) throw new Exception("could not create output");
        return uri;
    }
    void finishOutVideo(Uri uri,boolean ok){
        if(ok){
            ContentValues v=new ContentValues();
            v.put(MediaStore.MediaColumns.IS_PENDING,0);
            try{ getContentResolver().update(uri,v,null,null); }catch(Exception ignored){}
        }else{
            try{ getContentResolver().delete(uri,null,null); }catch(Exception ignored){}
        }
    }
    String[] renderItem(SItem it,PctCbS cb) throws Exception{
        if(it.skippedThumb||it.thumbFile==null) return streamCopyTrim(it,cb);
        return transcodeWithThumbnail(it,cb);
    }
    // Nip stream-copy trim (lossless, keyframe at-or-before start)
    String[] streamCopyTrim(SItem it,PctCbS cb) throws Exception{
        String outName=uniqueOutName(it.name);
        Uri outUri=createOutVideo(outName);
        MediaExtractor ex=new MediaExtractor();
        MediaMuxer muxer=null; ParcelFileDescriptor pfd=null; boolean ok=false;
        try{
            ex.setDataSource(this,it.uri,null);
            pfd=getContentResolver().openFileDescriptor(outUri,"w");
            if(pfd==null) throw new Exception("could not open output file");
            muxer=new MediaMuxer(pfd.getFileDescriptor(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int tc=ex.getTrackCount();
            int[] muxTrack=new int[tc]; long[] lastPts=new long[tc];
            Arrays.fill(muxTrack,-1); Arrays.fill(lastPts,-1);
            int kept=0;
            for(int i=0;i<tc;i++){
                MediaFormat f=ex.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime==null||!(mime.startsWith("video/")||mime.startsWith("audio/")))
                    continue;
                ex.selectTrack(i);
                if(mime.startsWith("video/")&&f.containsKey(MediaFormat.KEY_ROTATION))
                    muxer.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION));
                muxTrack[i]=muxer.addTrack(f); kept++;
            }
            if(kept==0) throw new Exception("no video/audio tracks found");
            long startUs=it.startMs*1000,endUs=it.endMs*1000;
            ex.seekTo(startUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            muxer.start();
            java.nio.ByteBuffer buf=java.nio.ByteBuffer.allocate(2*1024*1024);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long baseUs=-1; int lastPct=-1;
            while(true){
                if(sRenderCancel) throw new Exception("cancelled");
                int track=ex.getSampleTrackIndex();
                if(track<0) break;
                long pts=ex.getSampleTime();
                if(pts>endUs) break;
                long sz=ex.getSampleSize();
                if(sz<0||sz>Integer.MAX_VALUE) break;
                if(sz>buf.capacity()) buf=java.nio.ByteBuffer.allocate((int)sz);
                buf.clear();
                int read=ex.readSampleData(buf,0);
                if(read<0) break;
                if(muxTrack[track]>=0){
                    if(baseUs<0) baseUs=pts;
                    long outPts=Math.max(0,pts-baseUs);
                    if(outPts<=lastPts[track]) outPts=lastPts[track]+1;
                    lastPts[track]=outPts;
                    info.offset=0; info.size=read; info.presentationTimeUs=outPts;
                    info.flags=(ex.getSampleFlags()
                        &MediaExtractor.SAMPLE_FLAG_SYNC)!=0
                        ?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                    muxer.writeSampleData(muxTrack[track],buf,info);
                }
                ex.advance();
                if(cb!=null&&endUs>startUs){
                    int pct=(int)Math.max(0,Math.min(100,
                        (pts-startUs)*100/(endUs-startUs)));
                    if(pct!=lastPct){ lastPct=pct; cb.onPct(pct); }
                }
            }
            muxer.stop(); ok=true;
        }finally{
            if(muxer!=null){ try{ muxer.release(); }catch(Exception ignored){} }
            ex.release();
            if(pfd!=null){ try{ pfd.close(); }catch(Exception ignored){} }
            finishOutVideo(outUri,ok);
        }
        if(cb!=null) cb.onPct(100);
        return new String[]{outName,outUri.toString()};
    }
    // Transcode trimmed range with thumbnail as the very first frame,
    // then mux source audio (offset by one frame) with the new video.
    String[] transcodeWithThumbnail(SItem it,PctCbS cb) throws Exception{
        Bitmap thumb=BitmapFactory.decodeFile(it.thumbFile);
        if(thumb==null) throw new Exception("thumbnail image missing");
        // probe source video
        int srcW=0,srcH=0,rotation=0,fps=30; long srcBitrate=0;
        MediaExtractor probe=new MediaExtractor();
        try{
            probe.setDataSource(this,it.uri,null);
            for(int i=0;i<probe.getTrackCount();i++){
                MediaFormat f=probe.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){
                    srcW=f.getInteger(MediaFormat.KEY_WIDTH);
                    srcH=f.getInteger(MediaFormat.KEY_HEIGHT);
                    if(f.containsKey(MediaFormat.KEY_ROTATION))
                        rotation=f.getInteger(MediaFormat.KEY_ROTATION);
                    if(f.containsKey(MediaFormat.KEY_FRAME_RATE)){
                        int fr=f.getInteger(MediaFormat.KEY_FRAME_RATE);
                        if(fr>0&&fr<=240) fps=fr;
                    }
                    if(f.containsKey(MediaFormat.KEY_BIT_RATE))
                        srcBitrate=f.getInteger(MediaFormat.KEY_BIT_RATE);
                    break;
                }
            }
        }finally{ probe.release(); }
        if(srcW<=0||srcH<=0) throw new Exception("no video track found");
        boolean swap=(rotation==90||rotation==270);
        int outW=swap?srcH:srcW, outH=swap?srcW:srcH;
        outW=Math.max(16,outW&~1); outH=Math.max(16,outH&~1);
        long frameDurUs=1000000L/fps;
        File temp=new File(getCacheDir(),"render-video-only.mp4");
        if(temp.exists()) temp.delete();
        transcodeVideoOnly(it,thumb,srcW,srcH,outW,outH,rotation,fps,
            srcBitrate,frameDurUs,temp,cb);
        // final mux: temp video + source audio offset by one frame
        String outName=uniqueOutName(it.name);
        Uri outUri=createOutVideo(outName);
        boolean ok=false;
        MediaExtractor vex=new MediaExtractor(),aex=new MediaExtractor();
        MediaMuxer muxer=null; ParcelFileDescriptor pfd=null;
        try{
            vex.setDataSource(temp.getAbsolutePath());
            aex.setDataSource(this,it.uri,null);
            pfd=getContentResolver().openFileDescriptor(outUri,"w");
            if(pfd==null) throw new Exception("could not open output file");
            muxer=new MediaMuxer(pfd.getFileDescriptor(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vTrack=-1,aMux=-1; int[] aTracks=new int[aex.getTrackCount()];
            Arrays.fill(aTracks,-1);
            for(int i=0;i<vex.getTrackCount();i++){
                String mime=vex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){
                    vex.selectTrack(i); vTrack=muxer.addTrack(vex.getTrackFormat(i));
                }
            }
            if(vTrack<0) throw new Exception("rendered video track missing");
            for(int i=0;i<aex.getTrackCount();i++){
                MediaFormat f=aex.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("audio/")){
                    aex.selectTrack(i);
                    try{ aTracks[i]=muxer.addTrack(f); }catch(Exception ignored){}
                }
            }
            long startUs=it.startMs*1000,endUs=it.endMs*1000;
            aex.seekTo(startUs,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            muxer.start();
            java.nio.ByteBuffer buf=java.nio.ByteBuffer.allocate(2*1024*1024);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long lastVPts=-1; long[] lastAPts=new long[aex.getTrackCount()];
            Arrays.fill(lastAPts,-1);
            boolean vDone=false,aDone=false;
            while(!vDone||!aDone){
                if(sRenderCancel) throw new Exception("cancelled");
                long vPts=vDone?Long.MAX_VALUE:vex.getSampleTime();
                if(vPts<0){ vDone=true; vPts=Long.MAX_VALUE; }
                int aTrack=aDone?-1:aex.getSampleTrackIndex();
                long aPtsRaw=aTrack<0?Long.MAX_VALUE:aex.getSampleTime();
                long aPts=aPtsRaw==Long.MAX_VALUE?Long.MAX_VALUE:
                    aPtsRaw-startUs+frameDurUs;
                if(aTrack<0||aPtsRaw>endUs){ aDone=true; aPts=Long.MAX_VALUE; }
                if(vDone&&aDone) break;
                if(vPts<=aPts){
                    long sz=vex.getSampleSize();
                    if(sz<0){ vDone=true; continue; }
                    if(sz>buf.capacity()) buf=java.nio.ByteBuffer.allocate((int)sz);
                    buf.clear(); int read=vex.readSampleData(buf,0);
                    if(read<0){ vDone=true; continue; }
                    long outPts=Math.max(0,vPts);
                    if(outPts<=lastVPts) outPts=lastVPts+1;
                    lastVPts=outPts;
                    info.offset=0; info.size=read; info.presentationTimeUs=outPts;
                    info.flags=(vex.getSampleFlags()
                        &MediaExtractor.SAMPLE_FLAG_SYNC)!=0
                        ?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                    muxer.writeSampleData(vTrack,buf,info);
                    vex.advance();
                }else{
                    if(aTracks[aTrack]<0||aPtsRaw<startUs){ aex.advance(); continue; }
                    long sz=aex.getSampleSize();
                    if(sz<0){ aex.advance(); continue; }
                    if(sz>buf.capacity()) buf=java.nio.ByteBuffer.allocate((int)sz);
                    buf.clear(); int read=aex.readSampleData(buf,0);
                    if(read<0){ aex.advance(); continue; }
                    long outPts=Math.max(0,aPts);
                    if(outPts<=lastAPts[aTrack]) outPts=lastAPts[aTrack]+1;
                    lastAPts[aTrack]=outPts;
                    info.offset=0; info.size=read; info.presentationTimeUs=outPts;
                    info.flags=(aex.getSampleFlags()
                        &MediaExtractor.SAMPLE_FLAG_SYNC)!=0
                        ?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                    muxer.writeSampleData(aTracks[aTrack],buf,info);
                    aex.advance();
                }
            }
            muxer.stop(); ok=true;
        }finally{
            if(muxer!=null){ try{ muxer.release(); }catch(Exception ignored){} }
            vex.release(); aex.release();
            if(pfd!=null){ try{ pfd.close(); }catch(Exception ignored){} }
            finishOutVideo(outUri,ok);
            temp.delete();
        }
        if(cb!=null) cb.onPct(100);
        return new String[]{outName,outUri.toString()};
    }
    void transcodeVideoOnly(SItem it,Bitmap thumb,int srcW,int srcH,
            int outW,int outH,int rotation,int fps,long srcBitrate,
            long frameDurUs,File temp,PctCbS cb) throws Exception{
        // thumbnail fitted (centre-crop) to output size
        Bitmap fitted;
        float sc=Math.max(outW/(float)thumb.getWidth(),outH/(float)thumb.getHeight());
        int sw=Math.round(thumb.getWidth()*sc),sh=Math.round(thumb.getHeight()*sc);
        Bitmap scaled=Bitmap.createScaledBitmap(thumb,sw,sh,true);
        fitted=Bitmap.createBitmap(scaled,(sw-outW)/2,(sh-outH)/2,outW,outH);
        MediaExtractor ex=new MediaExtractor();
        MediaCodec decoder=null,encoder=null;
        MediaMuxer muxer=null;
        android.graphics.SurfaceTexture st=null;
        android.view.Surface decSurface=null,encSurface=null;
        GlEnv gl=null;
        try{
            ex.setDataSource(this,it.uri,null);
            int vTrack=-1; MediaFormat vFmt=null;
            for(int i=0;i<ex.getTrackCount();i++){
                MediaFormat f=ex.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){ vTrack=i; vFmt=f; break; }
            }
            if(vTrack<0) throw new Exception("no video track found");
            ex.selectTrack(vTrack);
            long bitrate=srcBitrate>0?srcBitrate:
                (long)outW*outH*fps*15/100;
            bitrate=Math.max(2000000,Math.min(16000000,bitrate));
            MediaFormat encFmt=MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,outW,outH);
            encFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE,(int)bitrate);
            encFmt.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            encFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
            encoder=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(encFmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            encSurface=encoder.createInputSurface();
            encoder.start();
            gl=new GlEnv(encSurface,outW,outH);
            st=new android.graphics.SurfaceTexture(gl.extTex);
            st.setDefaultBufferSize(srcW,srcH);
            decSurface=new android.view.Surface(st);
            decoder=MediaCodec.createDecoderByType(vFmt.getString(MediaFormat.KEY_MIME));
            decoder.configure(vFmt,decSurface,null,0);
            decoder.start();
            muxer=new MediaMuxer(temp.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            final Object frameLock=new Object();
            final boolean[] frameReady={false};
            st.setOnFrameAvailableListener(s->{
                synchronized(frameLock){ frameReady[0]=true; frameLock.notifyAll(); }
            });
            long startUs=it.startMs*1000,endUs=it.endMs*1000;
            ex.seekTo(startUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            // first frame: thumbnail at t=0
            gl.drawBitmap(fitted);
            gl.swap(0);
            int muxTrack=-1; boolean muxStarted=false;
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            boolean inDone=false,outDone=false;
            long lastOutPts=-1; int lastPct=-1;
            long deadline=System.currentTimeMillis()
                +Math.max(120000,(it.endMs-it.startMs)*4);
            while(!outDone){
                if(sRenderCancel) throw new Exception("cancelled");
                if(System.currentTimeMillis()>deadline)
                    throw new Exception("render timed out");
                if(!inDone){
                    int inIdx=decoder.dequeueInputBuffer(10000);
                    if(inIdx>=0){
                        java.nio.ByteBuffer in=decoder.getInputBuffer(inIdx);
                        int size=ex.readSampleData(in,0);
                        long pts=ex.getSampleTime();
                        if(size<0||pts>endUs){
                            decoder.queueInputBuffer(inIdx,0,0,0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone=true;
                        }else{
                            decoder.queueInputBuffer(inIdx,0,size,pts,0);
                            ex.advance();
                        }
                    }
                }
                int outIdx=decoder.dequeueOutputBuffer(info,10000);
                if(outIdx>=0){
                    boolean eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    boolean render=info.size>0&&info.presentationTimeUs>=startUs
                        &&info.presentationTimeUs<=endUs;
                    if(render){
                        synchronized(frameLock){ frameReady[0]=false; }
                    }
                    decoder.releaseOutputBuffer(outIdx,render);
                    if(render){
                        synchronized(frameLock){
                            long waitUntil=System.currentTimeMillis()+2000;
                            while(!frameReady[0]
                                    &&System.currentTimeMillis()<waitUntil)
                                frameLock.wait(100);
                        }
                        st.updateTexImage();
                        float[] mtx=new float[16];
                        st.getTransformMatrix(mtx);
                        gl.drawExternal(mtx,rotation);
                        long outPts=frameDurUs+(info.presentationTimeUs-startUs);
                        if(outPts<=lastOutPts) outPts=lastOutPts+frameDurUs/2;
                        lastOutPts=outPts;
                        gl.swap(outPts*1000);
                        if(cb!=null&&endUs>startUs){
                            int pct=(int)Math.max(0,Math.min(95,
                                (info.presentationTimeUs-startUs)*95/(endUs-startUs)));
                            if(pct!=lastPct){ lastPct=pct; cb.onPct(pct); }
                        }
                    }
                    if(eos) outDone=true;
                }
                // drain encoder
                while(true){
                    int encIdx=encoder.dequeueOutputBuffer(info,0);
                    if(encIdx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        if(muxStarted) throw new Exception("encoder format changed twice");
                        muxTrack=muxer.addTrack(encoder.getOutputFormat());
                        muxer.start(); muxStarted=true;
                    }else if(encIdx>=0){
                        java.nio.ByteBuffer out=encoder.getOutputBuffer(encIdx);
                        if(info.size>0&&muxStarted
                                &&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                            out.position(info.offset);
                            out.limit(info.offset+info.size);
                            muxer.writeSampleData(muxTrack,out,info);
                        }
                        encoder.releaseOutputBuffer(encIdx,false);
                        if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0) break;
                    }else break;
                }
            }
            encoder.signalEndOfInputStream();
            boolean encDone=false;
            long encDeadline=System.currentTimeMillis()+30000;
            while(!encDone&&System.currentTimeMillis()<encDeadline){
                int encIdx=encoder.dequeueOutputBuffer(info,10000);
                if(encIdx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    if(!muxStarted){
                        muxTrack=muxer.addTrack(encoder.getOutputFormat());
                        muxer.start(); muxStarted=true;
                    }
                }else if(encIdx>=0){
                    java.nio.ByteBuffer out=encoder.getOutputBuffer(encIdx);
                    if(info.size>0&&muxStarted
                            &&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        out.position(info.offset);
                        out.limit(info.offset+info.size);
                        muxer.writeSampleData(muxTrack,out,info);
                    }
                    encoder.releaseOutputBuffer(encIdx,false);
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0) encDone=true;
                }
            }
            if(!muxStarted) throw new Exception("encoder produced no output");
            muxer.stop();
        }finally{
            if(muxer!=null){ try{ muxer.release(); }catch(Exception ignored){} }
            if(decoder!=null){ try{ decoder.stop(); }catch(Exception ignored){}
                try{ decoder.release(); }catch(Exception ignored){} }
            if(encoder!=null){ try{ encoder.stop(); }catch(Exception ignored){}
                try{ encoder.release(); }catch(Exception ignored){} }
            if(decSurface!=null) decSurface.release();
            if(st!=null) st.release();
            if(gl!=null) gl.release();
            if(encSurface!=null) encSurface.release();
            ex.release();
        }
    }
    // minimal EGL/GLES2 for decoder->encoder surface rendering
    static class GlEnv{
        android.opengl.EGLDisplay display;
        android.opengl.EGLContext context;
        android.opengl.EGLSurface surface;
        int extTex,progExt,progBmp; int w,h;
        final float[] quad={
            -1,-1, 1,-1, -1,1, 1,1 };
        final float[] uv={ 0,0, 1,0, 0,1, 1,1 };
        GlEnv(android.view.Surface surf,int w,int h) throws Exception{
            this.w=w; this.h=h;
            display=android.opengl.EGL14.eglGetDisplay(
                android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver=new int[2];
            android.opengl.EGL14.eglInitialize(display,ver,0,ver,1);
            int[] cfgAttr={android.opengl.EGL14.EGL_RED_SIZE,8,
                android.opengl.EGL14.EGL_GREEN_SIZE,8,
                android.opengl.EGL14.EGL_BLUE_SIZE,8,
                android.opengl.EGL14.EGL_ALPHA_SIZE,8,
                android.opengl.EGL14.EGL_RENDERABLE_TYPE,4, // ES2
                0x3142,1, // EGL_RECORDABLE_ANDROID
                android.opengl.EGL14.EGL_NONE};
            android.opengl.EGLConfig[] cfgs=new android.opengl.EGLConfig[1];
            int[] num=new int[1];
            if(!android.opengl.EGL14.eglChooseConfig(display,cfgAttr,0,cfgs,0,1,num,0)
                    ||num[0]==0) throw new Exception("no EGL config");
            int[] ctxAttr={android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION,2,
                android.opengl.EGL14.EGL_NONE};
            context=android.opengl.EGL14.eglCreateContext(display,cfgs[0],
                android.opengl.EGL14.EGL_NO_CONTEXT,ctxAttr,0);
            int[] surfAttr={android.opengl.EGL14.EGL_NONE};
            surface=android.opengl.EGL14.eglCreateWindowSurface(
                display,cfgs[0],surf,surfAttr,0);
            if(!android.opengl.EGL14.eglMakeCurrent(display,surface,surface,context))
                throw new Exception("eglMakeCurrent failed");
            android.opengl.GLES20.glViewport(0,0,w,h);
            int[] tex=new int[1];
            android.opengl.GLES20.glGenTextures(1,tex,0);
            extTex=tex[0];
            android.opengl.GLES20.glBindTexture(
                android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,extTex);
            android.opengl.GLES20.glTexParameteri(
                android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                android.opengl.GLES20.GL_TEXTURE_MIN_FILTER,
                android.opengl.GLES20.GL_LINEAR);
            android.opengl.GLES20.glTexParameteri(
                android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                android.opengl.GLES20.GL_TEXTURE_MAG_FILTER,
                android.opengl.GLES20.GL_LINEAR);
            android.opengl.GLES20.glTexParameteri(
                android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                android.opengl.GLES20.GL_TEXTURE_WRAP_S,
                android.opengl.GLES20.GL_CLAMP_TO_EDGE);
            android.opengl.GLES20.glTexParameteri(
                android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                android.opengl.GLES20.GL_TEXTURE_WRAP_T,
                android.opengl.GLES20.GL_CLAMP_TO_EDGE);
            String vs="attribute vec4 aPos; attribute vec2 aUv;"
                +"uniform mat4 uMtx; varying vec2 vUv;"
                +"void main(){ gl_Position=aPos;"
                +" vUv=(uMtx*vec4(aUv,0.0,1.0)).xy; }";
            progExt=program(vs,
                "#extension GL_OES_EGL_image_external : require\n"
                +"precision mediump float; varying vec2 vUv;"
                +"uniform samplerExternalOES uTex;"
                +"void main(){ gl_FragColor=texture2D(uTex,vUv); }");
            progBmp=program(vs,
                "precision mediump float; varying vec2 vUv;"
                +"uniform sampler2D uTex;"
                +"void main(){ gl_FragColor=texture2D(uTex,vUv); }");
        }
        int shader(int type,String src){
            int s=android.opengl.GLES20.glCreateShader(type);
            android.opengl.GLES20.glShaderSource(s,src);
            android.opengl.GLES20.glCompileShader(s);
            return s;
        }
        int program(String vs,String fs){
            int p=android.opengl.GLES20.glCreateProgram();
            android.opengl.GLES20.glAttachShader(p,
                shader(android.opengl.GLES20.GL_VERTEX_SHADER,vs));
            android.opengl.GLES20.glAttachShader(p,
                shader(android.opengl.GLES20.GL_FRAGMENT_SHADER,fs));
            android.opengl.GLES20.glLinkProgram(p);
            return p;
        }
        java.nio.FloatBuffer fb(float[] a){
            java.nio.ByteBuffer bb=java.nio.ByteBuffer.allocateDirect(a.length*4);
            bb.order(java.nio.ByteOrder.nativeOrder());
            java.nio.FloatBuffer f=bb.asFloatBuffer(); f.put(a); f.position(0);
            return f;
        }
        void draw(int prog,int texTarget,int tex,float[] mtx){ draw(prog,texTarget,tex,mtx,true); }
        void draw(int prog,int texTarget,int tex,float[] mtx,boolean clear){
            if(clear){ android.opengl.GLES20.glClearColor(0,0,0,1);
                android.opengl.GLES20.glClear(android.opengl.GLES20.GL_COLOR_BUFFER_BIT); }
            else{ android.opengl.GLES20.glEnable(android.opengl.GLES20.GL_BLEND);
                android.opengl.GLES20.glBlendFunc(android.opengl.GLES20.GL_SRC_ALPHA,
                    android.opengl.GLES20.GL_ONE_MINUS_SRC_ALPHA); }
            android.opengl.GLES20.glUseProgram(prog);
            int aPos=android.opengl.GLES20.glGetAttribLocation(prog,"aPos");
            int aUv=android.opengl.GLES20.glGetAttribLocation(prog,"aUv");
            int uMtx=android.opengl.GLES20.glGetUniformLocation(prog,"uMtx");
            int uTex=android.opengl.GLES20.glGetUniformLocation(prog,"uTex");
            android.opengl.GLES20.glActiveTexture(android.opengl.GLES20.GL_TEXTURE0);
            android.opengl.GLES20.glBindTexture(texTarget,tex);
            android.opengl.GLES20.glUniform1i(uTex,0);
            android.opengl.GLES20.glUniformMatrix4fv(uMtx,1,false,mtx,0);
            android.opengl.GLES20.glEnableVertexAttribArray(aPos);
            android.opengl.GLES20.glVertexAttribPointer(aPos,2,
                android.opengl.GLES20.GL_FLOAT,false,0,fb(quad));
            android.opengl.GLES20.glEnableVertexAttribArray(aUv);
            android.opengl.GLES20.glVertexAttribPointer(aUv,2,
                android.opengl.GLES20.GL_FLOAT,false,0,fb(uv));
            android.opengl.GLES20.glDrawArrays(
                android.opengl.GLES20.GL_TRIANGLE_STRIP,0,4);
            android.opengl.GLES20.glDisableVertexAttribArray(aPos);
            android.opengl.GLES20.glDisableVertexAttribArray(aUv);
            if(!clear) android.opengl.GLES20.glDisable(android.opengl.GLES20.GL_BLEND);
            android.opengl.GLES20.glFinish();
        }
        void drawBitmap(Bitmap bmp){ drawBitmap(bmp,false); }
        void drawBitmapOverlay(Bitmap bmp){ drawBitmap(bmp,true); }
        void drawBitmap(Bitmap bmp,boolean overlay){
            int[] tex=new int[1];
            android.opengl.GLES20.glGenTextures(1,tex,0);
            android.opengl.GLES20.glBindTexture(
                android.opengl.GLES20.GL_TEXTURE_2D,tex[0]);
            android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D,
                android.opengl.GLES20.GL_TEXTURE_MIN_FILTER,
                android.opengl.GLES20.GL_LINEAR);
            android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D,
                android.opengl.GLES20.GL_TEXTURE_MAG_FILTER,
                android.opengl.GLES20.GL_LINEAR);
            android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D,
                android.opengl.GLES20.GL_TEXTURE_WRAP_S,
                android.opengl.GLES20.GL_CLAMP_TO_EDGE);
            android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D,
                android.opengl.GLES20.GL_TEXTURE_WRAP_T,
                android.opengl.GLES20.GL_CLAMP_TO_EDGE);
            android.opengl.GLUtils.texImage2D(
                android.opengl.GLES20.GL_TEXTURE_2D,0,bmp,0);
            // bitmap rows top-down vs GL bottom-up: flip V
            float[] mtx=new float[16];
            android.opengl.Matrix.setIdentityM(mtx,0);
            android.opengl.Matrix.translateM(mtx,0,0,1,0);
            android.opengl.Matrix.scaleM(mtx,0,1,-1,1);
            draw(progBmp,android.opengl.GLES20.GL_TEXTURE_2D,tex[0],mtx,!overlay);
            android.opengl.GLES20.glDeleteTextures(1,tex,0);
        }
        void drawExternal(float[] stMtx,int rotation){
            float[] mtx=stMtx;
            if(rotation!=0){
                // rotate UV sampling around centre to upright the frame
                float[] rot=new float[16],tmp=new float[16];
                android.opengl.Matrix.setIdentityM(rot,0);
                android.opengl.Matrix.translateM(rot,0,.5f,.5f,0);
                android.opengl.Matrix.rotateM(rot,0,-rotation,0,0,1);
                android.opengl.Matrix.translateM(rot,0,-.5f,-.5f,0);
                android.opengl.Matrix.multiplyMM(tmp,0,stMtx,0,rot,0);
                mtx=tmp;
            }
            draw(progExt,android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,extTex,mtx);
        }
        void swap(long presentationNs){
            android.opengl.EGLExt.eglPresentationTimeANDROID(
                display,surface,presentationNs);
            android.opengl.EGL14.eglSwapBuffers(display,surface);
        }
        void release(){
            try{
                android.opengl.EGL14.eglMakeCurrent(display,
                    android.opengl.EGL14.EGL_NO_SURFACE,
                    android.opengl.EGL14.EGL_NO_SURFACE,
                    android.opengl.EGL14.EGL_NO_CONTEXT);
                android.opengl.EGL14.eglDestroySurface(display,surface);
                android.opengl.EGL14.eglDestroyContext(display,context);
                android.opengl.EGL14.eglTerminate(display);
            }catch(Exception ignored){}
        }
    }

    // ================= Orange Cat PNGVlogging =================
    // Behaviour/layout reference: Shorts flow + Drift-style editor.
    // No Drift (GPL) code copied.
    final ArrayList<SItem> clips=new ArrayList<>(); // timeline, channel 1 default
    String driftProjectName="PNGVlog";
    int driftSel=-1; long driftPlayhead=0; boolean driftPlaying=false;
    VideoView dVideo; ImageView dThumbImg; TextView dTime,dInspector;
    TimelineDrift dTimeline; Runnable dTick; int dPlayingIdx=-1;
    boolean pngThumbMode=false; SItem thumbSource=null; long thumbPickPos=0;
    String thumbLayersJson=null;
    void addCurrentClip(){
        ensureTimelinePositions();
        SItem it=curItem(); if(it==null) return;
        SItem c=new SItem(); c.uri=it.uri; c.name=it.name; c.path=it.path;
        c.size=it.size; c.date=it.date; c.dur=it.dur;
        c.startMs=it.startMs; c.endMs=it.endMs; c.channel=1;
        c.tlStartMs=trackEnd(1);
        clips.add(c);
    }
    long clipDur(SItem c){ return Math.max(0,c.endMs-c.startMs); }
    long clipEnd(SItem c){ return Math.max(0,c.tlStartMs)+clipDur(c); }
    int clipRowOf(SItem c){
        if(c.kind==2) return 0; if(c.kind==3) return 1;
        return c.isThumb?2:(c.channel==2?3:(c.channel==3?4:2)); }
    int channelForRow(int r){ return r==0?4:r==1?5:r==3?2:r==4?3:1; }
    // Legacy clips (0.01/0.02, no tlStartMs) were packed in list order: keep that.
    void ensureTimelinePositions(){
        long acc=0; boolean any=false;
        for(SItem c:clips) if(c.tlStartMs>=0){ any=true; break; }
        for(SItem c:clips){
            if(c.tlStartMs<0){ c.tlStartMs=any?trackEnd(c.channel):acc; }
            acc=Math.max(acc,clipEnd(c));
        }
    }
    long trackEnd(int channel){
        long e=0;
        for(SItem c:clips) if(c.channel==channel&&c.tlStartMs>=0)
            e=Math.max(e,clipEnd(c));
        return e;
    }
    long timelineDur(){
        ensureTimelinePositions();
        long t=0; for(SItem c:clips) t=Math.max(t,clipEnd(c)); return t; }
    boolean overlapsOnTrack(SItem self,int channel,long start,long dur){
        for(SItem c:clips){
            if(c==self||c.channel!=channel||c.tlStartMs<0) continue;
            if(start<clipEnd(c)&&c.tlStartMs<start+dur) return true;
        }
        return false;
    }
    // Nearest free start on a track for a clip of dur, preferring desired.
    long resolvePlacement(SItem self,int channel,long desired,long dur){
        desired=Math.max(0,desired);
        if(!overlapsOnTrack(self,channel,desired,dur)) return desired;
        long best=-1,bestDist=Long.MAX_VALUE;
        ArrayList<Long> cand=new ArrayList<>();
        cand.add(0L);
        for(SItem c:clips){
            if(c==self||c.channel!=channel||c.tlStartMs<0) continue;
            cand.add(clipEnd(c)); cand.add(Math.max(0,c.tlStartMs-dur));
        }
        for(long cd:cand){
            if(overlapsOnTrack(self,channel,cd,dur)) continue;
            long dist=Math.abs(cd-desired);
            if(dist<bestDist){ bestDist=dist; best=cd; }
        }
        return best>=0?best:trackEnd(channel);
    }
    int clipPriority(SItem c){ // preview/export topmost video clip
        if(c.isThumb) return 0;
        return c.channel==3?3:c.channel==2?2:1; }
    // Topmost visible video/thumb clip at pos; -1 = gap (off[0]=pos).
    int clipAt(long pos,long[] off){
        ensureTimelinePositions();
        int best=-1,bestPri=-1;
        for(int i=0;i<clips.size();i++){
            SItem c=clips.get(i);
            if(c.kind!=0) continue;
            if(!dTrackVis[clipRowOf(c)]) continue;
            if(pos>=c.tlStartMs&&pos<clipEnd(c)&&clipPriority(c)>bestPri){
                best=i; bestPri=clipPriority(c); }
        }
        if(off!=null) off[0]=best>=0?pos-clips.get(best).tlStartMs:pos;
        return best;
    }
    SItem activeTextClip(long pos,int kind){
        ensureTimelinePositions();
        for(SItem c:clips) if(c.kind==kind&&dTrackVis[clipRowOf(c)]
            &&pos>=c.tlStartMs&&pos<clipEnd(c)) return c;
        return null;
    }
    long clipStartPos(int idx){
        ensureTimelinePositions();
        return idx>=0&&idx<clips.size()?clips.get(idx).tlStartMs:0; }
    static class Seg{ SItem c; long s,e; Seg(SItem c,long s,long e){this.c=c;this.s=s;this.e=e;} }
    // Visible video timeline split at every clip boundary; c==null = gap.
    ArrayList<Seg> timelineSegments(){
        ensureTimelinePositions();
        java.util.TreeSet<Long> pts=new java.util.TreeSet<>();
        pts.add(0L); pts.add(timelineDur());
        for(SItem c:clips){ if(c.kind!=0||!dTrackVis[clipRowOf(c)]) continue;
            pts.add(c.tlStartMs); pts.add(clipEnd(c)); }
        ArrayList<Long> list=new ArrayList<>(pts);
        ArrayList<Seg> out=new ArrayList<>();
        for(int i=0;i+1<list.size();i++){
            long s=list.get(i),e=list.get(i+1); if(e<=s) continue;
            long[] off={0}; int idx=clipAt(s,off);
            out.add(new Seg(idx>=0?clips.get(idx):null,s,e));
        }
        return out;
    }
    long snapTimelineTime(long t,long dur){
        if(!dSnap) return Math.max(0,t);
        long thresh=Math.max(80,(long)(dp(12)/Math.max(0.0005f,
            dTimeline!=null?dTimeline.pxPerMs:0.02f)));
        long best=Math.max(0,t),bestD=thresh;
        ArrayList<Long> pts=new ArrayList<>();
        pts.add(0L); pts.add(driftPlayhead);
        for(SItem c:clips){ pts.add(c.tlStartMs); pts.add(clipEnd(c)); }
        for(long pt:pts){
            if(Math.abs(pt-t)<bestD){ bestD=Math.abs(pt-t); best=pt; }
            if(dur>0&&Math.abs(pt-(t+dur))<bestD){ bestD=Math.abs(pt-(t+dur)); best=pt-dur; }
        }
        return Math.max(0,best);
    }

    // ---------- Drift-style editor (0.02: 1:1 Drift screenshot layout) ----------
    // Layout/behaviour reference only; no Drift (GPL) code copied.
    static final int DBG=Color.rgb(16,16,18), DPANEL=Color.rgb(24,24,27),
        DPANEL2=Color.rgb(34,34,38), DBORDER=Color.rgb(48,48,54),
        DTEXT=Color.rgb(238,238,240), DMUTED=Color.rgb(165,165,172),
        DYELLOW=Color.rgb(255,192,64), DTEAL=Color.rgb(120,205,190);
    boolean dMediaGrid=true, dMediaSortName=false, dSnap=true, dFullscreen=false;
    float dZoomFactor=1f; float dScrollPx=0;
    final boolean[] dTrackVis={true,true,true,true,true};
    final boolean[] dTrackMute={false,false,false,false,false};
    Button dPlayBtn, dTlPlayBtn; TextView dZoomLabel, dTlTime;
    String dWorkspace="Edit"; boolean dCutMode=false; int dImportChannel=1;
    String dSearchText=""; int dMediaScrollY=0,dInspScrollY=0;
    TextView dTextOverlay,dSubOverlay; ScrollView dMediaScroll,dInspScroll;
    View dSideLeft, dInspectorPanel, dTimelineWrap;
    EditText dMediaSearch;
    final ArrayList<View> dMediaCards=new ArrayList<>();
    final ArrayDeque<String> dUndoStack=new ArrayDeque<>(), dRedoStack=new ArrayDeque<>();
    MediaPlayer dPlayer=null;
    final android.util.LruCache<String,Bitmap> dFrameCache=
        new android.util.LruCache<String,Bitmap>(32*1024*1024){
            protected int sizeOf(String k,Bitmap b){ return b.getByteCount(); } };
    final java.util.Set<String> dFrameInFlight=
        java.util.Collections.synchronizedSet(new HashSet<>());

    Button dBtn(String s,int fg,int bg,float rad,float sz,View.OnClickListener l){
        Button b=new Button(this); b.setText(s); b.setAllCaps(false);
        b.setTextSize(sz); b.setTextColor(fg); b.setBackground(roundBg(bg,rad));
        b.setPadding(dp(10),dp(4),dp(10),dp(4)); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setOnClickListener(l); return b;
    }
    Button dIcon(String s,boolean sel,View.OnClickListener l){
        Button b=dBtn(s,sel?DYELLOW:DMUTED,sel?DPANEL2:Color.TRANSPARENT,8,15,l);
        b.setPadding(dp(2),dp(2),dp(2),dp(2)); return b;
    }
    String fmtTC(long ms){
        if(ms<0)ms=0; long s=ms/1000; int f=(int)((ms%1000)*30/1000);
        return String.format(Locale.US,"%02d:%02d:%02d:%02d",s/3600,(s/60)%60,s%60,f);
    }
    String fmtRuler(long ms){
        long s=Math.max(0,ms)/1000;
        return String.format(Locale.US,"%02d:%02d",s/60,s%60);
    }
    void pushDriftUndo(){
        try{ dUndoStack.push(driftProjectJson().toString());
            while(dUndoStack.size()>20) dUndoStack.removeLast();
            dRedoStack.clear(); }catch(Exception ignored){}
    }
    void driftUndoRedo(boolean undo){
        ArrayDeque<String> from=undo?dUndoStack:dRedoStack;
        ArrayDeque<String> to=undo?dRedoStack:dUndoStack;
        if(from.isEmpty()){ toast(undo?"Nothing to undo":"Nothing to redo"); return; }
        try{ to.push(driftProjectJson().toString());
            long ph=driftPlayhead; int sel=driftSel;
            loadDriftProjectJson(new JSONObject(from.pop()));
            driftPlayhead=Math.min(ph,Math.max(0,timelineDur()-1));
            driftSel=Math.min(sel,clips.size()-1); showDriftEditor();
        }catch(Exception e){ toast("Undo failed"); }
    }
    Bitmap frameBitmap(Uri uri,long ms){
        if(uri==null) return null;
        long bucket=(ms/1000)*1000;
        String key=uri+"@"+bucket;
        Bitmap c=dFrameCache.get(key); if(c!=null) return c;
        if(!dFrameInFlight.add(key)) return null;
        sThumbPool.execute(()->{
            Bitmap b=null;
            try{ MediaMetadataRetriever r=new MediaMetadataRetriever();
                r.setDataSource(this,uri);
                b=r.getFrameAtTime(bucket*1000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                r.release();
                if(b!=null&&b.getHeight()>96){
                    float sc=96f/b.getHeight();
                    b=Bitmap.createScaledBitmap(b,Math.max(1,(int)(b.getWidth()*sc)),96,true);
                }
            }catch(Exception ignored){}
            dFrameInFlight.remove(key);
            if(b!=null){ dFrameCache.put(key,b);
                ui.post(()->{ if(dTimeline!=null&&screen.equals("drift")) dTimeline.invalidate(); }); }
        });
        return null;
    }
    void applyDriftVolume(){
        if(dPlayer==null) return;
        float v=1f;
        if(dPlayingIdx>=0&&dPlayingIdx<clips.size()){
            SItem c=clips.get(dPlayingIdx);
            int r=clipRowOf(c);
            v=dTrackMute[r]?0f:c.volume;
        }
        try{ dPlayer.setVolume(v,v); }catch(Exception ignored){}
    }

    void showDriftEditor(){
        boolean entering=!screen.equals("drift");
        screen="drift"; shortsMode=false;
        ensureTimelinePositions();
        if(entering) driftSel=-1; // inspector empty state, like Drift
        if(driftSel>=clips.size()) driftSel=clips.size()-1;
        // Preview is recreated below: unbind old clip index (0.02 black-preview
        // bug), preserve search/scroll, resume playback after seek.
        if(dMediaSearch!=null) dSearchText=dMediaSearch.getText().toString();
        if(dMediaScroll!=null) dMediaScrollY=dMediaScroll.getScrollY();
        if(dInspScroll!=null) dInspScrollY=dInspScroll.getScrollY();
        boolean wasPlaying=driftPlaying;
        dPlayingIdx=-1; dPlayer=null;
        root.removeAllViews(); root.setBackgroundColor(DBG);
        LinearLayout m=col(); m.setPadding(dp(6),dp(4),dp(6),dp(4));

        // ===== top bar =====
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        Button proj=dBtn("●  "+driftProjectName+"  ▾",DTEXT,DPANEL2,8,13,x->{
            new AlertDialog.Builder(this).setTitle(driftProjectName)
                .setItems(new String[]{"Home","Load Projects","Save Project","Select Videos"},
                (d,w)->{ stopDrift();
                    if(w==0) showShortsHome();
                    else if(w==1) showDriftProjects();
                    else if(w==2) saveDriftProjectDialog();
                    else showExplorer(); }).show();
        });
        proj.setTextColor(DTEXT);
        top.addView(proj,lp(-2,dp(38),0));
        top.addView(dBtn("▣ Save",DMUTED,Color.TRANSPARENT,8,13,
            x->saveDriftProjectDialog()),lp(-2,dp(38),0));
        top.addView(dBtn("▭ Video",DMUTED,Color.TRANSPARENT,8,13,
            x->{ stopDrift(); showExplorer(); }),lp(-2,dp(38),0));
        // centre workspace / search pill
        LinearLayout pill=row(); pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(roundBg(DPANEL2,9)); pill.setPadding(dp(8),0,dp(8),0);
        pill.addView(dBtn("Workspace:  "+dWorkspace+"  ▾",DTEXT,Color.TRANSPARENT,8,12,
            x->showWorkspaceMenu()),lp(-2,dp(36),0));
        pill.addView(dBtn("⌕  Search  Ctrl+K",DMUTED,Color.TRANSPARENT,8,12,x->{
            if(dMediaSearch!=null){ dMediaSearch.requestFocus();
                android.view.inputmethod.InputMethodManager imm=
                    (android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
                if(imm!=null) imm.showSoftInput(dMediaSearch,0); } }),lp(-2,dp(36),0));
        LinearLayout.LayoutParams pillP=lp(0,dp(38),1);
        pillP.leftMargin=dp(20); pillP.rightMargin=dp(20);
        top.addView(pill,pillP);
        top.addView(dBtn("⚙ Settings",DMUTED,Color.TRANSPARENT,8,13,x->{
            new AlertDialog.Builder(this).setTitle("Settings")
                .setItems(new String[]{dSnap?"Snap: On":"Snap: Off","Workspace…",
                    "Reset Timeline Zoom","Load Projects","Save Project"},(d,w)->{
                    if(w==0){ dSnap=!dSnap; showDriftEditor(); }
                    else if(w==1) showWorkspaceMenu();
                    else if(w==2){ dZoomFactor=1f; dScrollPx=0; showDriftEditor(); }
                    else if(w==3){ stopDrift(); showDriftProjects(); }
                    else saveDriftProjectDialog(); }).show();
        }),lp(-2,dp(38),0));
        top.addView(dBtn("✦ Extras",DMUTED,Color.TRANSPARENT,8,13,x->{
            new AlertDialog.Builder(this).setTitle("Extras")
                .setItems(new String[]{"Add Text","Add Subtitle","Add Media to Graphic 1",
                    "Thumbnail…","Export…"},(d,w)->{
                    if(w==0) addTextClipDialog(2);
                    else if(w==1) addTextClipDialog(3);
                    else if(w==2){ dImportChannel=3; toast("Tap media to add to Graphic 1"); }
                    else if(w==3){ stopDrift(); showThumbPick(); }
                    else exportTimelineDialog(); }).show();
        }),lp(-2,dp(38),0));
        // Thumbnail button immediately left of Export (Cat spec)
        Button thumbBtn=dBtn("Thumbnail",DTEXT,DPANEL2,9,13,
            x->{ stopDrift(); showThumbPick(); });
        LinearLayout.LayoutParams tbp=lp(-2,dp(40),0); tbp.leftMargin=dp(8);
        top.addView(thumbBtn,tbp);
        Button exp=dBtn("⇪ Export",Color.BLACK,DYELLOW,9,14,x->exportTimelineDialog());
        exp.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams expP=lp(-2,dp(40),0); expP.leftMargin=dp(8);
        top.addView(exp,expP);
        m.addView(top,lp(-1,dp(46),0));

        // ===== middle: media rail+grid | preview | inspector =====
        LinearLayout mid=row();
        LinearLayout.LayoutParams midp=lp(-1,0,1); midp.topMargin=dp(4);

        // --- left: icon rail + media panel ---
        LinearLayout left=row(); left.setBackground(roundStroke(DPANEL,DBORDER,10));
        LinearLayout rail=col(); rail.setGravity(Gravity.CENTER_HORIZONTAL);
        rail.setPadding(dp(2),dp(8),dp(2),dp(8));
        String[] railIcons={"🎞","T","≣","▭"};
        String[] railNames={"Media (Video 1)","Text","Captions","Graphic 1"};
        for(int i=0;i<railIcons.length;i++){ final int ri=i;
            boolean sel=(ri==0&&dImportChannel==1)||(ri==3&&dImportChannel==3);
            Button rb=dIcon(railIcons[i],sel,x->{
                if(ri==0){ dImportChannel=1; toast("Tap media to add to Video 1"); showDriftEditor(); }
                else if(ri==1) addTextClipDialog(2);
                else if(ri==2) addTextClipDialog(3);
                else { dImportChannel=3; toast("Tap media to add to Graphic 1"); showDriftEditor(); }
            });
            rb.setContentDescription(railNames[i]);
            LinearLayout.LayoutParams rbp=lp(dp(38),dp(40),0); rbp.bottomMargin=dp(4);
            rail.addView(rb,rbp);
        }
        left.addView(rail,lp(dp(44),-1,0));
        View railDiv=new View(this); railDiv.setBackgroundColor(DBORDER);
        left.addView(railDiv,lp(dp(1),-1,0));

        LinearLayout media=col(); media.setPadding(dp(10),dp(10),dp(10),dp(8));
        LinearLayout mTop=row(); mTop.setGravity(Gravity.CENTER_VERTICAL);
        mTop.addView(dBtn("T  Add Text",DTEXT,DPANEL2,8,12,
            x->addTextClipDialog(2)),lp(0,dp(36),1));
        Button imp=dBtn("⇪ Import  ▾",DTEXT,DPANEL2,8,12,
            x->{ stopDrift(); showExplorer(); });
        LinearLayout.LayoutParams impP=lp(0,dp(36),1); impP.leftMargin=dp(8);
        mTop.addView(imp,impP);
        media.addView(mTop,lp(-1,-2,0));
        LinearLayout mSearch=row(); mSearch.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams msP=lp(-1,-2,0); msP.topMargin=dp(10);
        dMediaSearch=new EditText(this); dMediaSearch.setHint("Search media");
        dMediaSearch.setTextSize(12); dMediaSearch.setTextColor(DTEXT);
        dMediaSearch.setHintTextColor(DMUTED); dMediaSearch.setSingleLine(true);
        dMediaSearch.setBackground(roundBg(DPANEL2,8));
        dMediaSearch.setPadding(dp(10),dp(6),dp(10),dp(6));
        dMediaSearch.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                String q=s.toString().toLowerCase(Locale.US);
                for(View card:dMediaCards){
                    Object tag=card.getTag();
                    card.setVisibility(q.isEmpty()||(tag!=null&&
                        tag.toString().toLowerCase(Locale.US).contains(q))?View.VISIBLE:View.GONE);
                }
            }
            public void afterTextChanged(android.text.Editable s){}
        });
        mSearch.addView(dMediaSearch,lp(0,dp(36),1));
        mSearch.addView(dIcon("▦",dMediaGrid,x->{ dMediaGrid=true; showDriftEditor(); }),
            lp(dp(34),dp(36),0));
        mSearch.addView(dIcon("☰",!dMediaGrid,x->{ dMediaGrid=false; showDriftEditor(); }),
            lp(dp(34),dp(36),0));
        mSearch.addView(dIcon("⇅",dMediaSortName,x->{
            dMediaSortName=!dMediaSortName; showDriftEditor(); }),lp(dp(34),dp(36),0));
        media.addView(mSearch,msP);

        ScrollView msv=new ScrollView(this); dMediaScroll=msv;
        LinearLayout mlist=col(); msv.addView(mlist);
        LinearLayout.LayoutParams msvP=lp(-1,0,1); msvP.topMargin=dp(8);
        media.addView(msv,msvP);
        LinkedHashMap<String,SItem> srcs=new LinkedHashMap<>();
        for(SItem q:sQueue) if(q.uri!=null) srcs.put(q.uri.toString(),q);
        for(SItem c:clips) if(c.uri!=null&&!srcs.containsKey(c.uri.toString()))
            srcs.put(c.uri.toString(),c);
        ArrayList<SItem> srcList=new ArrayList<>(srcs.values());
        if(dMediaSortName) Collections.sort(srcList,(a,b)->a.name.compareToIgnoreCase(b.name));
        else Collections.sort(srcList,(a,b)->Long.compare(b.date,a.date));
        dMediaCards.clear();
        if(srcList.isEmpty())
            mlist.addView(tv("No footage yet.\nImport media to begin.",13,DMUTED,false));
        if(dMediaGrid){
            LinearLayout gridRow=null;
            for(int i=0;i<srcList.size();i++){
                SItem src=srcList.get(i);
                if(i%2==0){ gridRow=row();
                    LinearLayout.LayoutParams grP=lp(-1,-2,0);
                    if(i>0) grP.topMargin=dp(10);
                    mlist.addView(gridRow,grP); }
                View card=mediaCard(src,true);
                LinearLayout.LayoutParams cp=lp(0,-2,1);
                if(i%2==1) cp.leftMargin=dp(10);
                gridRow.addView(card,cp);
                dMediaCards.add(card);
            }
            if(srcList.size()%2==1&&gridRow!=null){
                View sp=new View(this);
                LinearLayout.LayoutParams spP=lp(0,-2,1); spP.leftMargin=dp(10);
                gridRow.addView(sp,spP);
            }
        }else{
            for(SItem src:srcList){
                View card=mediaCard(src,false);
                LinearLayout.LayoutParams cp=lp(-1,-2,0); cp.bottomMargin=dp(8);
                mlist.addView(card,cp);
                dMediaCards.add(card);
            }
        }
        if(!dSearchText.isEmpty()) dMediaSearch.setText(dSearchText);
        left.addView(media,lp(0,-1,1));
        dSideLeft=left;
        mid.addView(left,lp(0,-1,25));

        // --- preview ---
        LinearLayout prev=col(); prev.setBackground(roundStroke(DPANEL,DBORDER,10));
        prev.setPadding(dp(8),dp(8),dp(8),dp(4));
        FrameLayout box=new FrameLayout(this); box.setBackgroundColor(Color.BLACK);
        dVideo=new VideoView(this);
        box.addView(dVideo,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        dThumbImg=new ImageView(this); dThumbImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        dThumbImg.setVisibility(View.GONE);
        box.addView(dThumbImg,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        dTextOverlay=tv("",26,Color.WHITE,true); dTextOverlay.setGravity(Gravity.CENTER);
        dTextOverlay.setShadowLayer(6,0,2,Color.BLACK); dTextOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams toP=new FrameLayout.LayoutParams(-1,-2,Gravity.TOP);
        toP.topMargin=dp(18); box.addView(dTextOverlay,toP);
        dSubOverlay=tv("",20,Color.WHITE,true); dSubOverlay.setGravity(Gravity.CENTER);
        dSubOverlay.setShadowLayer(6,0,2,Color.BLACK); dSubOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams soP=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        soP.bottomMargin=dp(18); box.addView(dSubOverlay,soP);
        prev.addView(box,lp(-1,0,1));
        LinearLayout tr=row(); tr.setGravity(Gravity.CENTER_VERTICAL);
        dTime=tv(fmtTC(driftPlayhead)+" / "+fmtTC(timelineDur()),12,DMUTED,false);
        tr.addView(dTime,lp(dp(190),-2,0));
        LinearLayout transport=row(); transport.setGravity(Gravity.CENTER);
        transport.addView(dIcon("⏮",false,x->driftStepClip(-1)),lp(dp(36),dp(36),0));
        transport.addView(dIcon("⏪",false,x->driftSeek(driftPlayhead-5000)),lp(dp(36),dp(36),0));
        transport.addView(dIcon("◀",false,x->driftSeek(driftPlayhead-33)),lp(dp(32),dp(36),0));
        dPlayBtn=dIcon(driftPlaying?"⏸":"▶",false,x->driftTogglePlay());
        transport.addView(dPlayBtn,lp(dp(40),dp(36),0));
        transport.addView(dIcon("▶|",false,x->driftSeek(driftPlayhead+33)),lp(dp(32),dp(36),0));
        transport.addView(dIcon("⏩",false,x->driftSeek(driftPlayhead+5000)),lp(dp(36),dp(36),0));
        transport.addView(dIcon("⏭",false,x->driftStepClip(1)),lp(dp(36),dp(36),0));
        tr.addView(transport,lp(0,-2,1));
        tr.addView(dIcon("⛶",dFullscreen,x->{
            dFullscreen=!dFullscreen; applyWorkspaceVisibility();
        }),lp(dp(38),dp(36),0));
        prev.addView(tr,lp(-1,dp(40),0));
        LinearLayout.LayoutParams prevP=lp(0,-1,49);
        prevP.leftMargin=dp(6); prevP.rightMargin=dp(6);
        mid.addView(prev,prevP);

        // --- inspector ---
        LinearLayout insp=col(); insp.setBackground(roundStroke(DPANEL,DBORDER,10));
        insp.setPadding(dp(14),dp(12),dp(14),dp(12));
        buildInspectorContent(insp);
        dInspectorPanel=insp;
        mid.addView(insp,lp(0,-1,25));
        m.addView(mid,midp);

        // ===== timeline =====
        LinearLayout tlWrap=col(); tlWrap.setBackground(roundStroke(DPANEL,DBORDER,10));
        LinearLayout tlBar=row(); tlBar.setGravity(Gravity.CENTER_VERTICAL);
        tlBar.setPadding(dp(8),dp(4),dp(8),dp(4));
        Button impMedia=dBtn("+ Import media",Color.BLACK,DYELLOW,8,12,
            x->{ stopDrift(); showExplorer(); });
        impMedia.setTypeface(Typeface.DEFAULT_BOLD);
        tlBar.addView(impMedia,lp(-2,dp(34),0));
        dTlPlayBtn=dIcon(driftPlaying?"⏸":"▶",false,x->driftTogglePlay());
        tlBar.addView(dTlPlayBtn,lp(dp(34),dp(34),0));
        dTlTime=tv(fmtRuler(driftPlayhead)+" / "+fmtRuler(timelineDur()),12,DMUTED,false);
        tlBar.addView(dTlTime,lp(dp(110),-2,0));
        tlBar.addView(dIcon("➤",!dCutMode,x->{ dCutMode=false; showDriftEditor(); }),
            lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("✂",dCutMode,x->{
            if(dCutMode){ pushDriftUndo(); splitAtPlayhead(); }
            else { dCutMode=true; toast("Cut: tap a clip to split there"); showDriftEditor(); }
        }),lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("⧉",false,x->duplicateSelected()),lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("↶",false,x->driftUndoRedo(true)),lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("↷",false,x->driftUndoRedo(false)),lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("🗑",false,x->deleteSelected()),lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("···",false,x->toast(
            "Drag clip to move · drag edges to trim · scrub ruler · pinch zoom · drag empty area to pan")),
            lp(dp(34),dp(34),0));
        View spacer=new View(this); tlBar.addView(spacer,lp(0,-2,1));
        tlBar.addView(dIcon("🧲",dSnap,x->{ dSnap=!dSnap;
            toast("Snap "+(dSnap?"on":"off")); showDriftEditor(); }),
            lp(dp(36),dp(34),0));
        tlBar.addView(dIcon("◎",false,x->driftSeek(driftPlayhead)),lp(dp(34),dp(34),0));
        tlBar.addView(dIcon("⌕−",false,x->setDriftZoom(dZoomFactor*0.7f)),lp(dp(38),dp(34),0));
        SeekBar zoomBar=new SeekBar(this); zoomBar.setMax(100);
        zoomBar.setProgress(zoomToProgress(dZoomFactor));
        zoomBar.setOnSeekBarChangeListener(seek(v->{
            dZoomFactor=progressToZoom(v);
            if(dZoomLabel!=null) dZoomLabel.setText(
                String.format(Locale.US,"%.2f×",dZoomFactor));
            if(dTimeline!=null) dTimeline.invalidate(); }));
        tlBar.addView(zoomBar,lp(dp(150),-2,0));
        dZoomLabel=tv(String.format(Locale.US,"%.2f×",dZoomFactor),12,DMUTED,false);
        tlBar.addView(dZoomLabel,lp(dp(52),-2,0));
        tlBar.addView(dIcon("⌕+",false,x->setDriftZoom(dZoomFactor*1.4f)),lp(dp(38),dp(34),0));
        tlBar.addView(dIcon("⇔",false,x->setDriftZoom(1f)),lp(dp(34),dp(34),0));
        tlWrap.addView(tlBar,lp(-1,dp(42),0));
        View tlDiv=new View(this); tlDiv.setBackgroundColor(DBORDER);
        tlWrap.addView(tlDiv,lp(-1,dp(1),0));
        dTimeline=new TimelineDrift();
        tlWrap.addView(dTimeline,lp(-1,0,1));
        dTimelineWrap=tlWrap;
        LinearLayout.LayoutParams tlP=lp(-1,dp(272),0); tlP.topMargin=dp(6);
        m.addView(tlWrap,tlP);

        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
        applyWorkspaceVisibility();
        if(dMediaScroll!=null) dMediaScroll.post(()->dMediaScroll.scrollTo(0,dMediaScrollY));
        if(dInspScroll!=null) dInspScroll.post(()->dInspScroll.scrollTo(0,dInspScrollY));
        driftSeek(Math.min(driftPlayhead,Math.max(0,timelineDur()-1)));
        if(wasPlaying&&dVideo!=null&&dPlayingIdx>=0&&dPlayingIdx<clips.size()
                &&!clips.get(dPlayingIdx).isThumb){
            try{ dVideo.start(); }catch(Exception ignored){} }
        if(dTick!=null) ui.removeCallbacks(dTick);
        dTick=new Runnable(){ public void run(){
            if(!screen.equals("drift")) return;
            if(driftPlaying) driftTick();
            ui.postDelayed(this,100);
        }};
        ui.postDelayed(dTick,100);
    }
    void duplicateSelected(){
        if(driftSel<0||driftSel>=clips.size()){ toast("Select a clip first"); return; }
        ensureTimelinePositions(); pushDriftUndo();
        SItem c=clips.get(driftSel); SItem n=copyClip(c);
        n.tlStartMs=resolvePlacement(n,n.channel,clipEnd(c),clipDur(n));
        clips.add(n); driftSel=clips.size()-1;
        refreshInspector(); driftSeek(driftPlayhead);
    }
    void deleteSelected(){
        if(driftSel<0||driftSel>=clips.size()){ toast("Select a clip first"); return; }
        pushDriftUndo(); clips.remove(driftSel); driftSel=-1;
        refreshInspector(); driftSeek(Math.min(driftPlayhead,Math.max(0,timelineDur()-1)));
    }
    void moveSelectedNeighbor(int dir){
        if(driftSel<0||driftSel>=clips.size()) return;
        ensureTimelinePositions();
        SItem c=clips.get(driftSel); SItem best=null;
        for(SItem o:clips){
            if(o==c||o.channel!=c.channel) continue;
            if(dir<0&&o.tlStartMs<c.tlStartMs&&(best==null||o.tlStartMs>best.tlStartMs)) best=o;
            if(dir>0&&o.tlStartMs>c.tlStartMs&&(best==null||o.tlStartMs<best.tlStartMs)) best=o;
        }
        if(best==null){ toast(dir<0?"No clip to the left on this track"
            :"No clip to the right on this track"); return; }
        pushDriftUndo();
        long a=c.tlStartMs,b=best.tlStartMs;
        // swap starts; if durations differ and that overlaps, resolve each
        c.tlStartMs=-1; best.tlStartMs=-1;
        c.tlStartMs=resolvePlacement(c,c.channel,b,clipDur(c));
        best.tlStartMs=resolvePlacement(best,best.channel,a,clipDur(best));
        refreshInspector(); driftSeek(driftPlayhead);
    }
    void buildInspectorContent(LinearLayout insp){
        insp.removeAllViews();
        if(driftSel<0||driftSel>=clips.size()){
            LinearLayout empty=col(); empty.setGravity(Gravity.CENTER);
            TextView ic=tv("⚙",30,DMUTED,false); ic.setGravity(Gravity.CENTER);
            ic.setBackground(roundBg(DPANEL2,12)); ic.setPadding(dp(16),dp(12),dp(16),dp(12));
            empty.addView(ic,lp(-2,-2,0));
            TextView h=tv("It's empty here",16,DTEXT,true); h.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams hP=lp(-1,-2,0); hP.topMargin=dp(18);
            empty.addView(h,hP);
            TextView sub=tv("Click a clip on the timeline to edit its properties",
                12,DMUTED,false);
            sub.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams sP=lp(-1,-2,0); sP.topMargin=dp(8);
            empty.addView(sub,sP);
            insp.addView(empty,lp(-1,0,1));
            dInspector=null;
        }else{
            SItem c=clips.get(driftSel);
            ScrollView isv=new ScrollView(this); dInspScroll=isv; LinearLayout ilist=col();
            isv.addView(ilist); insp.addView(isv,lp(-1,0,1));
            dInspector=tv(c.name,14,DTEXT,true); ilist.addView(dInspector);
            String trackName=c.isThumb?"Thumbnail · 1 frame":c.kind==2?"Text 1":
                c.kind==3?"Subtitle 1":c.channel==2?"Video 2":
                c.channel==3?"Graphic 1":"Video 1";
            ilist.addView(tv(trackName+" · timeline "+fmtMs(c.tlStartMs)
                +" – "+fmtMs(clipEnd(c))
                +(c.kind==0&&!c.isThumb?"\nsource "+fmtMs(c.startMs)+" – "
                    +fmtMs(c.endMs):"")
                +" ("+fmtMs(clipDur(c))+")",12,DMUTED,false));
            if(c.kind!=0){
                Button eb=dBtn("Edit Text",DTEXT,DPANEL2,8,13,x->{
                    LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
                    EditText e=dialogField(f,"Text",c.text);
                    new AlertDialog.Builder(this).setTitle("Edit Text").setView(f)
                        .setPositiveButton("Save",(d,w)->{ pushDriftUndo();
                            c.text=e.getText().toString().trim(); c.name=c.text;
                            refreshInspector(); driftSeek(driftPlayhead); })
                        .setNegativeButton("Cancel",null).show();
                });
                LinearLayout.LayoutParams ebP=lp(-1,dp(40),0); ebP.topMargin=dp(8);
                ilist.addView(eb,ebP);
            }
            String[] acts={"✂ Split at Playhead","⧉ Duplicate","🗑 Delete",
                "◀ Move Left","Move Right ▶"};
            for(int i=0;i<acts.length;i++){ final int ai=i;
                Button ab=dBtn(acts[i],DTEXT,DPANEL2,8,13,x->{
                    if(ai==0){ pushDriftUndo(); splitAtPlayhead(); }
                    else if(ai==1) duplicateSelected();
                    else if(ai==2) deleteSelected();
                    else if(ai==3) moveSelectedNeighbor(-1);
                    else moveSelectedNeighbor(1);
                });
                ab.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams abP=lp(-1,dp(40),0); abP.topMargin=dp(8);
                ilist.addView(ab,abP);
            }
            if(c.kind==0){
            TextView chT=tv("Track",12,DMUTED,true);
            LinearLayout.LayoutParams chTP=lp(-1,-2,0); chTP.topMargin=dp(14);
            ilist.addView(chT,chTP);
            LinearLayout ch=row();
            String[] chNames={"Video 1","Video 2","Graphic"};
            for(int n=1;n<=3;n++){ final int cn=n;
                Button cb=dBtn(chNames[n-1],c.channel==cn?Color.BLACK:DTEXT,
                    c.channel==cn?DYELLOW:DPANEL2,8,12,x->{
                        if(c.isThumb){ toast("Thumbnail stays on Video 1"); return; }
                        pushDriftUndo();
                        long want=c.tlStartMs; c.channel=cn;
                        c.tlStartMs=resolvePlacement(c,cn,want,clipDur(c));
                        refreshInspector(); driftSeek(driftPlayhead); });
                LinearLayout.LayoutParams cbP=lp(0,dp(36),1);
                if(n>1) cbP.leftMargin=dp(6);
                ch.addView(cb,cbP);
            }
            LinearLayout.LayoutParams chP=lp(-1,-2,0); chP.topMargin=dp(6);
            ilist.addView(ch,chP);
            }
            if(c.kind==0){
            TextView volT=tv("Volume "+Math.round(c.volume*100)+"%",12,DMUTED,true);
            LinearLayout.LayoutParams volTP=lp(-1,-2,0); volTP.topMargin=dp(14);
            ilist.addView(volT,volTP);
            SeekBar vol=new SeekBar(this); vol.setMax(100);
            vol.setProgress(Math.round(c.volume*100));
            vol.setOnSeekBarChangeListener(seek(v->{
                c.volume=v/100f; volT.setText("Volume "+v+"%"); applyDriftVolume(); }));
            ilist.addView(vol,lp(-1,-2,0));
            }
            if(!c.isThumb){
                TextView trT=tv("Trim (scrub, then snap)",12,DMUTED,true);
                LinearLayout.LayoutParams trTP=lp(-1,-2,0); trTP.topMargin=dp(10);
                ilist.addView(trT,trTP);
                Button s1=dBtn("Snap Start to Playhead in Clip",DTEXT,DPANEL2,8,12,x->{
                    long off=driftPlayhead-c.tlStartMs;
                    if(off>0&&off<clipDur(c)){ pushDriftUndo();
                        if(c.kind==0) c.startMs+=off; else c.endMs-=off;
                        c.tlStartMs+=off; refreshInspector(); driftSeek(driftPlayhead); }
                    else toast("Move playhead inside the clip"); });
                LinearLayout.LayoutParams s1P=lp(-1,dp(38),0); s1P.topMargin=dp(6);
                ilist.addView(s1,s1P);
                Button s2=dBtn("Snap End to Playhead in Clip",DTEXT,DPANEL2,8,12,x->{
                    long off=driftPlayhead-c.tlStartMs;
                    if(off>0&&off<clipDur(c)){ pushDriftUndo(); c.endMs=c.startMs+off;
                        refreshInspector(); driftSeek(driftPlayhead); }
                    else toast("Move playhead inside the clip"); });
                LinearLayout.LayoutParams s2P=lp(-1,dp(38),0); s2P.topMargin=dp(6);
                ilist.addView(s2,s2P);
            }
        }
    }
    float progressToZoom(int p){ return (float)(0.5*Math.pow(40,p/100.0)); }
    int zoomToProgress(float z){
        return Math.max(0,Math.min(100,(int)Math.round(
            100*Math.log(Math.max(0.5f,z)/0.5)/Math.log(40)))); }
    void setDriftZoom(float z){
        dZoomFactor=Math.max(0.5f,Math.min(20f,z));
        if(dZoomFactor<=1f) dScrollPx=0;
        if(dZoomLabel!=null) dZoomLabel.setText(
            String.format(Locale.US,"%.2f×",dZoomFactor));
        if(dTimeline!=null) dTimeline.invalidate();
    }
    void showWorkspaceMenu(){
        String[] names={"Edit","Media","Timeline","Preview"};
        new AlertDialog.Builder(this).setTitle("Workspace")
            .setItems(names,(d,w)->{ dWorkspace=names[w]; dFullscreen=false;
                showDriftEditor(); }).show();
    }
    void applyWorkspaceVisibility(){
        boolean preview=dFullscreen||dWorkspace.equals("Preview");
        boolean media=dWorkspace.equals("Media");
        boolean timeline=dWorkspace.equals("Timeline");
        if(dSideLeft!=null) dSideLeft.setVisibility(
            (preview||timeline)?View.GONE:View.VISIBLE);
        if(dInspectorPanel!=null) dInspectorPanel.setVisibility(
            (preview||timeline||media)?View.GONE:View.VISIBLE);
        if(dTimelineWrap!=null) dTimelineWrap.setVisibility(
            preview?View.GONE:View.VISIBLE);
    }
    void refreshInspector(){
        if(dInspectorPanel!=null&&screen.equals("drift"))
            buildInspectorContent((LinearLayout)dInspectorPanel);
        if(dTimeline!=null) dTimeline.invalidate();
    }
    void addTextClipDialog(int kind){
        LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
        EditText e=dialogField(f,kind==2?"Text":"Subtitle","");
        new AlertDialog.Builder(this).setTitle(kind==2?"Add Text":"Add Subtitle")
            .setView(f).setPositiveButton("Add",(d,w)->{
                String t=e.getText().toString().trim();
                if(t.isEmpty()){ toast("Enter text first"); return; }
                ensureTimelinePositions(); pushDriftUndo();
                SItem c=new SItem(); c.kind=kind; c.text=t; c.name=t;
                c.channel=kind==2?4:5; c.startMs=0; c.endMs=3000; c.dur=3000;
                c.tlStartMs=resolvePlacement(c,c.channel,driftPlayhead,3000);
                clips.add(c); driftSel=clips.size()-1;
                driftPlayhead=c.tlStartMs;
                toast((kind==2?"Text":"Subtitle")+" added at "+fmtMs(c.tlStartMs));
                showDriftEditor();
            }).setNegativeButton("Cancel",null).show();
    }
    View mediaCard(SItem src,boolean grid){
        boolean added=false;
        for(SItem c:clips) if(c.uri!=null&&src.uri!=null&&
            c.uri.toString().equals(src.uri.toString())){ added=true; break; }
        LinearLayout card=col(); card.setTag(src.name);
        FrameLayout thumbBox=new FrameLayout(this);
        thumbBox.setBackground(roundBg(DPANEL2,8));
        ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv,src.uri,320);
        thumbBox.addView(iv,new FrameLayout.LayoutParams(-1,-1));
        if(added){
            TextView badge=tv("Added",10,Color.WHITE,false);
            badge.setBackground(roundBg(Color.argb(170,0,0,0),5));
            badge.setPadding(dp(6),dp(2),dp(6),dp(2));
            FrameLayout.LayoutParams bp=new FrameLayout.LayoutParams(-2,-2,
                Gravity.TOP|Gravity.START);
            bp.leftMargin=dp(6); bp.topMargin=dp(6);
            thumbBox.addView(badge,bp);
        }
        TextView dur=tv(fmtRuler(src.dur),10,Color.WHITE,false);
        dur.setBackground(roundBg(Color.argb(170,0,0,0),5));
        dur.setPadding(dp(6),dp(2),dp(6),dp(2));
        FrameLayout.LayoutParams dp2=new FrameLayout.LayoutParams(-2,-2,
            Gravity.BOTTOM|Gravity.START);
        dp2.leftMargin=dp(6); dp2.bottomMargin=dp(6);
        thumbBox.addView(dur,dp2);
        card.addView(thumbBox,lp(-1,grid?dp(78):dp(56),0));
        TextView nm=tv(src.name,11,DTEXT,false);
        nm.setSingleLine(true); nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nmP=lp(-1,-2,0); nmP.topMargin=dp(5);
        card.addView(nm,nmP);
        card.setOnClickListener(x->{
            ensureTimelinePositions(); pushDriftUndo();
            SItem c=new SItem(); c.uri=src.uri;c.name=src.name;c.path=src.path;
            c.size=src.size;c.date=src.date;c.dur=src.dur;
            c.startMs=0;c.endMs=src.dur;c.channel=dImportChannel;
            c.tlStartMs=resolvePlacement(c,c.channel,driftPlayhead,clipDur(c));
            clips.add(c);
            driftSel=clips.size()-1;
            toast("Added to "+(c.channel==3?"Graphic 1":"Video 1")
                +" at "+fmtMs(c.tlStartMs));
            showDriftEditor();
        });
        card.setOnLongClickListener(x->{
            showPreview(src.uri,src.name,0,src.dur); return true; });
        return card;
    }
    void driftStepClip(int dir){
        ensureTimelinePositions();
        long best=-1;
        for(SItem c:clips){
            if(c.kind!=0) continue;
            if(dir>0&&c.tlStartMs>driftPlayhead+1&&(best<0||c.tlStartMs<best)) best=c.tlStartMs;
            if(dir<0&&c.tlStartMs<driftPlayhead-1&&(best<0||c.tlStartMs>best)) best=c.tlStartMs;
        }
        driftSeek(best>=0?best:(dir>0?timelineDur()-1:0));
    }
    SItem copyClip(SItem c){
        SItem n=new SItem(); n.uri=c.uri;n.name=c.name;n.path=c.path;n.size=c.size;
        n.date=c.date;n.dur=c.dur;n.startMs=c.startMs;n.endMs=c.endMs;
        n.channel=c.channel;n.volume=c.volume;n.isThumb=c.isThumb;
        n.tlStartMs=c.tlStartMs;n.kind=c.kind;n.text=c.text;
        n.thumbFile=c.thumbFile;n.layersJson=c.layersJson; return n;
    }
    void splitAtPlayhead(){ splitClipAt(driftPlayhead); }
    void splitClipAt(long pos){
        ensureTimelinePositions();
        int idx=-1;
        if(driftSel>=0&&driftSel<clips.size()){
            SItem sc=clips.get(driftSel);
            if(pos>sc.tlStartMs&&pos<clipEnd(sc)) idx=driftSel;
        }
        if(idx<0){ long[] off={0}; idx=clipAt(pos,off); }
        if(idx<0){ toast("Move playhead inside a clip"); return; }
        SItem c=clips.get(idx); long off=pos-c.tlStartMs;
        if(c.isThumb||off<=0||off>=clipDur(c)){ toast("Move playhead inside a clip"); return; }
        SItem n=copyClip(c);
        if(c.kind==0) n.startMs=c.startMs+off; else { n.startMs=0; n.endMs=clipDur(c)-off; }
        n.tlStartMs=pos;
        c.endMs=c.startMs+off; clips.add(n); driftSel=idx;
        refreshInspector(); driftSeek(driftPlayhead);
    }
    void stopDrift(){
        driftPlaying=false; dPlayingIdx=-1;
        if(dVideo!=null){ try{ if(dVideo.isPlaying())dVideo.pause(); }catch(Exception ignored){} }
    }
    void updateTextOverlays(){
        SItem t=activeTextClip(driftPlayhead,2);
        SItem sub=activeTextClip(driftPlayhead,3);
        if(dTextOverlay!=null){
            dTextOverlay.setText(t==null?"":t.text);
            dTextOverlay.setVisibility(t==null?View.GONE:View.VISIBLE); }
        if(dSubOverlay!=null){
            dSubOverlay.setText(sub==null?"":sub.text);
            dSubOverlay.setVisibility(sub==null?View.GONE:View.VISIBLE); }
    }
    void driftSeek(long pos){
        long total=timelineDur();
        driftPlayhead=Math.max(0,Math.min(Math.max(0,total-1),pos));
        if(dTime!=null) dTime.setText(fmtTC(driftPlayhead)+" / "+fmtTC(total));
        if(dTlTime!=null) dTlTime.setText(fmtRuler(driftPlayhead)+" / "+fmtRuler(total));
        if(dTimeline!=null) dTimeline.invalidate();
        updateTextOverlays();
        if(dVideo==null) return;
        long[] off={0}; int idx=clips.isEmpty()?-1:clipAt(driftPlayhead,off);
        if(idx<0){ // gap: black preview, playhead still advances in tick
            if(dThumbImg!=null) dThumbImg.setVisibility(View.GONE);
            dVideo.setVisibility(View.INVISIBLE);
            try{ if(dVideo.isPlaying()) dVideo.pause(); }catch(Exception ignored){}
            dPlayingIdx=-2; return;
        }
        SItem c=clips.get(idx);
        dVideo.setVisibility(View.VISIBLE);
        if(c.isThumb){
            if(dThumbImg!=null&&c.thumbFile!=null){
                dThumbImg.setImageBitmap(BitmapFactory.decodeFile(c.thumbFile));
                dThumbImg.setVisibility(View.VISIBLE);
            }
            try{ if(dVideo.isPlaying()) dVideo.pause(); }catch(Exception ignored){}
            dPlayingIdx=idx; return;
        }
        if(dThumbImg!=null) dThumbImg.setVisibility(View.GONE);
        if(dPlayingIdx!=idx){
            dPlayingIdx=idx; dVideo.setVideoURI(c.uri);
            final long seek=c.startMs+off[0];
            dVideo.setOnPreparedListener(mp->{ dPlayer=mp; applyDriftVolume();
                dVideo.seekTo((int)seek);
                if(driftPlaying) dVideo.start(); });
        }else{
            // scrub/transport while playing: force seek if far from video pos
            try{
                long expected=c.tlStartMs+Math.max(0,dVideo.getCurrentPosition()-c.startMs);
                if(!driftPlaying||Math.abs(expected-driftPlayhead)>500)
                    dVideo.seekTo((int)(c.startMs+off[0]));
            }catch(Exception ignored){}
        }
    }
    void driftTogglePlay(){
        if(clips.isEmpty()){ toast("No clips yet"); return; }
        driftPlaying=!driftPlaying;
        if(dPlayBtn!=null) dPlayBtn.setText(driftPlaying?"⏸":"▶");
        if(dTlPlayBtn!=null) dTlPlayBtn.setText(driftPlaying?"⏸":"▶");
        if(driftPlaying){
            if(driftPlayhead>=timelineDur()-50) driftPlayhead=0;
            dPlayingIdx=-1; driftSeek(driftPlayhead);
            if(dVideo!=null&&dPlayingIdx>=0&&!clips.get(dPlayingIdx).isThumb){
                try{ dVideo.start(); }catch(Exception ignored){}
            }
        }else if(dVideo!=null&&dVideo.isPlaying()) dVideo.pause();
    }
    void driftTick(){
        long total=timelineDur();
        if(clips.isEmpty()){ driftPlaying=false; return; }
        long[] off={0}; int idx=clipAt(driftPlayhead,off);
        if(idx<0||clips.get(idx).isThumb){
            // gap or thumbnail frame: advance on the clock
            driftPlayhead+=100;
            if(driftPlayhead>=total){
                driftPlaying=false; driftPlayhead=Math.max(0,total-1);
                if(dPlayBtn!=null)dPlayBtn.setText("▶");
                if(dTlPlayBtn!=null)dTlPlayBtn.setText("▶");
            }
            dPlayingIdx=-1; driftSeek(driftPlayhead);
            if(driftPlaying&&dVideo!=null&&dPlayingIdx>=0
                    &&!clips.get(dPlayingIdx).isThumb)
                try{dVideo.start();}catch(Exception ignored){}
        }else if(dVideo!=null){
            SItem c=clips.get(idx);
            try{
                long srcPos=dVideo.getCurrentPosition();
                if(srcPos>=c.endMs-30){
                    driftPlayhead=Math.min(total,clipEnd(c));
                    if(driftPlayhead>=total-10){
                        driftPlaying=false; driftPlayhead=Math.max(0,total-1);
                        dVideo.pause();
                        if(dPlayBtn!=null)dPlayBtn.setText("▶");
                        if(dTlPlayBtn!=null)dTlPlayBtn.setText("▶");
                        driftSeek(driftPlayhead);
                    }else{
                        dPlayingIdx=-1; driftSeek(driftPlayhead);
                        if(driftPlaying&&dVideo!=null&&dPlayingIdx>=0
                                &&!clips.get(dPlayingIdx).isThumb)
                            try{dVideo.start();}catch(Exception ignored){}
                    }
                }else{
                    driftPlayhead=c.tlStartMs+Math.max(0,srcPos-c.startMs);
                    updateTextOverlays();
                }
            }catch(Exception ignored){}
        }
        if(dTime!=null) dTime.setText(fmtTC(driftPlayhead)+" / "+fmtTC(total));
        if(dTlTime!=null) dTlTime.setText(fmtRuler(driftPlayhead)+" / "+fmtRuler(total));
        if(dTimeline!=null) dTimeline.invalidate();
    }
    class TimelineDrift extends View{
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        float pxPerMs=0.02f;
        int dragIdx=-1; float downX,downY,downScroll; boolean moved=false,panMode=false;
        float pinchDist=0;
        // drag state: mode 0 move, 1 trim-left, 2 trim-right
        int dragMode=0; long grabOffMs=0,dragTlStart=0,dragStartMs=0,dragEndMs=0;
        int dragChannel=1; boolean dragActive=false;
        final String[] trackNames={"Text 1","Subtitle 1","Video 1","Video 2","Graphic 1"};
        final int[] rowDp={28,28,58,44,44};
        TimelineDrift(){ super(MainActivity.this); setBackgroundColor(DPANEL); }
        float headerW(){ return dp(96); }
        float rulerH(){ return dp(24); }
        float rowY(int r){ float y=rulerH(); for(int i=0;i<r;i++) y+=dp(rowDp[i]); return y; }
        float xFor(long t){ return headerW()+t*pxPerMs-dScrollPx; }
        long tFor(float x){ return Math.max(0,(long)((x-headerW()+dScrollPx)/pxPerMs)); }
        int rowForY(float y){
            for(int r=0;r<5;r++) if(y>=rowY(r)&&y<rowY(r)+dp(rowDp[r])) return r;
            return -1;
        }
        int clipRow(SItem c){ return clipRowOf(c); }
        long dispStart(SItem c,int i){
            return dragActive&&i==dragIdx?dragTlStart:c.tlStartMs; }
        long dispDur(SItem c,int i){
            return dragActive&&i==dragIdx&&dragMode!=0
                ?Math.max(33,dragEndMs-dragStartMs):Math.max(33,clipDur(c)); }
        int dispRow(SItem c,int i){
            if(dragActive&&i==dragIdx&&dragMode==0){
                SItem tmp=copyClip(c); tmp.channel=dragChannel; return clipRowOf(tmp); }
            return clipRowOf(c); }
        protected void onDraw(Canvas cv){
            super.onDraw(cv); int w=getWidth(),h=getHeight();
            ensureTimelinePositions();
            long total=Math.max(1000,timelineDur());
            float fit=(w-headerW()-dp(16))/(float)total;
            pxPerMs=Math.max(0.0005f,fit*dZoomFactor);
            float maxScroll=Math.max(0,total*pxPerMs-(w-headerW()-dp(8)));
            dScrollPx=Math.max(0,Math.min(maxScroll,dScrollPx));
            if(driftPlaying){
                float px=xFor(driftPlayhead);
                if(px>w-dp(30)) dScrollPx=Math.min(maxScroll,dScrollPx+(px-(w-dp(80))));
            }
            for(int r=0;r<5;r++){
                float y=rowY(r), rh=dp(rowDp[r]);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(r%2==0?Color.rgb(22,22,25):Color.rgb(19,19,22));
                cv.drawRect(headerW(),y,w,y+rh,paint);
                paint.setColor(DBORDER); paint.setStrokeWidth(1);
                cv.drawLine(headerW(),y+rh,w,y+rh,paint);
            }
            paint.setStyle(Paint.Style.FILL); paint.setColor(Color.rgb(22,22,25));
            cv.drawRect(headerW(),0,w,rulerH(),paint);
            paint.setTextSize(dp(10)); paint.setColor(DMUTED);
            long step=1000; while(step*pxPerMs<dp(76)) step*=2;
            while(step>250&&(step/2)*pxPerMs>=dp(76)) step/=2;
            long t0=Math.max(0,(tFor(headerW())/step)*step);
            for(long t=t0;t<=timelineDur()+step;t+=step){
                float x=xFor(t); if(x>w) break; if(x<headerW()) continue;
                paint.setColor(DBORDER); paint.setStrokeWidth(1);
                cv.drawLine(x,rulerH()-dp(7),x,rulerH(),paint);
                paint.setColor(DMUTED);
                cv.drawText(fmtRuler(t),x+dp(4),dp(15),paint);
            }
            // clips at their timeline positions (gaps stay empty)
            for(int i=0;i<clips.size();i++){
                SItem c=clips.get(i);
                int r=dispRow(c,i);
                float y=rowY(r)+dp(3), hh=dp(rowDp[r])-dp(6);
                float x=xFor(dispStart(c,i));
                float ww=Math.max(dp(8),dispDur(c,i)*pxPerMs-2);
                if(x+ww<headerW()||x>w) continue;
                RectF rect=new RectF(Math.max(x,headerW()),y,x+ww,y+hh);
                paint.setStyle(Paint.Style.FILL);
                boolean dim=!dTrackVis[r];
                if(c.kind!=0){
                    paint.setColor(dim?Color.rgb(60,80,78):DTEAL);
                    cv.drawRoundRect(rect,dp(5),dp(5),paint);
                    cv.save(); cv.clipRect(rect);
                    paint.setColor(Color.rgb(10,30,28)); paint.setTextSize(dp(11));
                    cv.drawText(c.text,rect.left+dp(6),y+hh/2+dp(4),paint);
                    cv.restore();
                }else if(c.isThumb){
                    paint.setColor(DYELLOW);
                    cv.drawRoundRect(rect,dp(5),dp(5),paint);
                    if(c.thumbFile!=null){
                        Bitmap tb=BitmapFactory.decodeFile(c.thumbFile);
                        if(tb!=null) cv.drawBitmap(tb,null,rect,paint);
                    }
                }else{
                    paint.setColor(Color.rgb(38,42,52));
                    cv.drawRoundRect(rect,dp(5),dp(5),paint);
                    if(dTrackVis[r]){
                        float tileW=hh*16f/9f;
                        long srcBase=dragActive&&i==dragIdx&&dragMode!=0
                            ?dragStartMs:c.startMs;
                        cv.save(); cv.clipRect(rect);
                        for(float tx=x;tx<x+ww;tx+=tileW){
                            long srcMs=srcBase+(long)((tx+tileW/2-x)/pxPerMs);
                            Bitmap fb=frameBitmap(c.uri,
                                Math.max(c.startMs,Math.min(c.endMs-1,srcMs)));
                            RectF tile=new RectF(tx,y,Math.min(tx+tileW,x+ww),y+hh);
                            if(fb!=null) cv.drawBitmap(fb,null,tile,paint);
                            else{ paint.setColor(Color.rgb(52,58,72));
                                cv.drawRect(tile,paint); }
                        }
                        cv.restore();
                    }
                    cv.save(); cv.clipRect(rect);
                    paint.setColor(Color.argb(165,10,10,14));
                    cv.drawRect(rect.left,y,rect.right,y+dp(17),paint);
                    paint.setColor(Color.WHITE); paint.setTextSize(dp(10));
                    cv.drawText(c.name,rect.left+dp(6),y+dp(13),paint);
                    cv.restore();
                }
                if(i==driftSel||(dragActive&&i==dragIdx)){
                    paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2));
                    paint.setColor(DYELLOW);
                    cv.drawRoundRect(rect,dp(5),dp(5),paint);
                    paint.setStyle(Paint.Style.FILL);
                    // edge trim handles
                    paint.setColor(DYELLOW);
                    cv.drawRect(rect.left,y,rect.left+dp(4),y+hh,paint);
                    cv.drawRect(rect.right-dp(4),y,rect.right,y+hh,paint);
                }
            }
            if(clips.isEmpty()){
                paint.setColor(DMUTED); paint.setTextSize(dp(13));
                cv.drawText("No clips — Import media, queue, trim",
                    headerW()+dp(18),rowY(2)+dp(34),paint);
            }
            // 0.04 ghost drag: dashed placeholder at the clip's original
            // spot, semi-transparent wash + orange outline on the clip at
            // its drag position (engine/placement logic unchanged).
            if(dragActive&&dragIdx>=0&&dragIdx<clips.size()){
                SItem dc=clips.get(dragIdx);
                int orow=clipRowOf(dc);
                float oy=rowY(orow)+dp(3), oh=dp(rowDp[orow])-dp(6);
                float ox=xFor(dc.tlStartMs);
                float ow=Math.max(dp(8),clipDur(dc)*pxPerMs-2);
                RectF orect=new RectF(Math.max(ox,headerW()),oy,ox+ow,oy+oh);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(45,255,121,0));
                cv.drawRoundRect(orect,dp(5),dp(5),paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2));
                paint.setColor(ORANGE);
                paint.setPathEffect(new DashPathEffect(
                    new float[]{dp(6),dp(4)},0));
                cv.drawRoundRect(orect,dp(5),dp(5),paint);
                paint.setPathEffect(null);
                int grow=dispRow(dc,dragIdx);
                float gy=rowY(grow)+dp(3), gh=dp(rowDp[grow])-dp(6);
                float gx=xFor(dispStart(dc,dragIdx));
                float gw=Math.max(dp(8),dispDur(dc,dragIdx)*pxPerMs-2);
                RectF grect=new RectF(Math.max(gx,headerW()),gy,gx+gw,gy+gh);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(70,255,255,255));
                cv.drawRoundRect(grect,dp(5),dp(5),paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2));
                paint.setColor(ORANGE);
                cv.drawRoundRect(grect,dp(5),dp(5),paint);
                paint.setStyle(Paint.Style.FILL);
            }
            // header column
            paint.setStyle(Paint.Style.FILL); paint.setColor(DPANEL);
            cv.drawRect(0,0,headerW(),h,paint);
            paint.setColor(DBORDER); paint.setStrokeWidth(1);
            cv.drawLine(headerW(),0,headerW(),h,paint);
            paint.setColor(DMUTED); paint.setTextSize(dp(16));
            cv.drawText("+",headerW()/2-dp(5),dp(18),paint);
            for(int r=0;r<5;r++){
                float y=rowY(r), rh=dp(rowDp[r]);
                paint.setColor(DBORDER); paint.setStrokeWidth(1);
                cv.drawLine(0,y+rh,headerW(),y+rh,paint);
                paint.setColor(Color.rgb(90,90,98)); paint.setTextSize(dp(10));
                cv.drawText("⋮⋮",dp(5),y+rh/2+dp(4),paint);
                paint.setColor(DMUTED); paint.setTextSize(dp(11));
                cv.drawText(trackNames[r],dp(20),y+dp(17),paint);
                float cy=y+rh-dp(11);
                if(r==2||r==3||r==4){
                    paint.setColor(dTrackMute[r]?Color.rgb(90,90,98):DMUTED);
                    android.graphics.Path sp=new android.graphics.Path();
                    float sx=dp(24);
                    sp.moveTo(sx,cy-dp(3)); sp.lineTo(sx+dp(4),cy-dp(3));
                    sp.lineTo(sx+dp(8),cy-dp(7)); sp.lineTo(sx+dp(8),cy+dp(7));
                    sp.lineTo(sx+dp(4),cy+dp(3)); sp.lineTo(sx,cy+dp(3));
                    sp.close(); paint.setStyle(Paint.Style.FILL); cv.drawPath(sp,paint);
                    if(dTrackMute[r]){ paint.setStrokeWidth(dp(1.5f));
                        cv.drawLine(sx,cy+dp(7),sx+dp(10),cy-dp(7),paint); }
                }
                float ex=headerW()-dp(20);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(1.5f));
                paint.setColor(dTrackVis[r]?DMUTED:Color.rgb(80,80,88));
                cv.drawOval(new RectF(ex-dp(8),cy-dp(5),ex+dp(8),cy+dp(5)),paint);
                paint.setStyle(Paint.Style.FILL);
                if(dTrackVis[r]) cv.drawCircle(ex,cy,dp(2.5f),paint);
                else{ paint.setStrokeWidth(dp(1.5f));
                    cv.drawLine(ex-dp(8),cy+dp(6),ex+dp(8),cy-dp(6),paint); }
            }
            float px=xFor(driftPlayhead);
            if(px>=headerW()&&px<=w){
                paint.setColor(DYELLOW); paint.setStrokeWidth(dp(2));
                cv.drawLine(px,0,px,h,paint);
                android.graphics.Path tri=new android.graphics.Path();
                tri.moveTo(px-dp(6),0); tri.lineTo(px+dp(6),0);
                tri.lineTo(px,dp(9)); tri.close();
                paint.setStyle(Paint.Style.FILL); cv.drawPath(tri,paint);
            }
        }
        int hitClip(float x,float y){
            int r=rowForY(y); if(r<0) return -1;
            long t=tFor(x); int best=-1;
            for(int i=0;i<clips.size();i++){
                SItem c=clips.get(i);
                if(clipRowOf(c)!=r) continue;
                if(t>=c.tlStartMs&&t<clipEnd(c)) best=i;
            }
            return best;
        }
        public boolean onTouchEvent(MotionEvent ev){
            float x=ev.getX(),y=ev.getY();
            if(ev.getPointerCount()==2){
                float dx=ev.getX(0)-ev.getX(1), dy=ev.getY(0)-ev.getY(1);
                float dist=(float)Math.sqrt(dx*dx+dy*dy);
                if(ev.getActionMasked()==MotionEvent.ACTION_MOVE&&pinchDist>0){
                    dZoomFactor=Math.max(0.5f,Math.min(20f,
                        dZoomFactor*dist/pinchDist));
                    if(dZoomLabel!=null) dZoomLabel.setText(
                        String.format(Locale.US,"%.2f×",dZoomFactor));
                    invalidate();
                }
                pinchDist=dist; dragIdx=-1; dragActive=false; return true;
            }
            pinchDist=0;
            switch(ev.getActionMasked()){
                case MotionEvent.ACTION_DOWN:{
                    downX=x; downY=y; downScroll=dScrollPx; moved=false; panMode=false;
                    dragActive=false;
                    if(x<headerW()){
                        if(y<rulerH()){ stopDrift(); showExplorer(); return true; }
                        int r=rowForY(y);
                        if(r>=0){
                            if(x>headerW()-dp(34)){
                                dTrackVis[r]=!dTrackVis[r];
                                invalidate(); driftSeek(driftPlayhead); }
                            else if(r>=2&&x<dp(48)){
                                dTrackMute[r]=!dTrackMute[r];
                                applyDriftVolume(); invalidate(); }
                        }
                        dragIdx=-3; return true;
                    }
                    if(y<rulerH()){
                        long t=snapTimelineTime(tFor(x),0);
                        driftSeek(t); dragIdx=-2; return true;
                    }
                    int idx=hitClip(x,y);
                    if(idx>=0){
                        SItem c=clips.get(idx);
                        dragIdx=idx; driftSel=idx;
                        dragTlStart=c.tlStartMs; dragStartMs=c.startMs;
                        dragEndMs=c.endMs; dragChannel=c.channel;
                        grabOffMs=tFor(x)-c.tlStartMs;
                        float cx=xFor(c.tlStartMs), cw=clipDur(c)*pxPerMs;
                        if(c.isThumb) dragMode=0;
                        else if(x-cx<dp(16)&&cw>dp(40)) dragMode=1;
                        else if(cx+cw-x<dp(16)&&cw>dp(40)) dragMode=2;
                        else dragMode=0;
                        refreshInspector(); invalidate();
                    }else{ dragIdx=-4; panMode=true; }
                    return true;
                }
                case MotionEvent.ACTION_MOVE:{
                    if(Math.abs(x-downX)>dp(8)||Math.abs(y-downY)>dp(8)) moved=true;
                    if(dragIdx==-2){
                        driftSeek(snapTimelineTime(tFor(x),0)); return true;
                    }
                    if(panMode){ dScrollPx=Math.max(0,downScroll-(x-downX));
                        invalidate(); return true; }
                    if(dragIdx>=0&&moved&&!dCutMode){
                        SItem c=clips.get(dragIdx);
                        if(c.isThumb){ invalidate(); return true; }
                        dragActive=true;
                        if(dragMode==0){
                            int r=rowForY(y);
                            if(c.kind==0&&r>=2&&r<=4) dragChannel=channelForRow(r);
                            long want=snapTimelineTime(tFor(x)-grabOffMs,clipDur(c));
                            dragTlStart=resolvePlacement(c,dragChannel,want,clipDur(c));
                        }else if(dragMode==1){
                            long endTl=c.tlStartMs+clipDur(c);
                            long want=snapTimelineTime(tFor(x),0);
                            long maxStart=endTl-100;
                            long minStart=c.kind==0
                                ?c.tlStartMs-c.startMs:0;
                            // also cannot overlap previous clip on track
                            for(SItem o:clips) if(o!=c&&o.channel==c.channel
                                    &&clipEnd(o)<=c.tlStartMs)
                                minStart=Math.max(minStart,clipEnd(o));
                            dragTlStart=Math.max(minStart,Math.min(maxStart,want));
                            long delta=dragTlStart-c.tlStartMs;
                            if(c.kind==0){ dragStartMs=c.startMs+delta; dragEndMs=c.endMs; }
                            else { dragStartMs=0; dragEndMs=clipDur(c)-delta; }
                        }else{
                            long wantEnd=snapTimelineTime(tFor(x),0);
                            long minEnd=c.tlStartMs+100;
                            long maxEnd=c.kind==0
                                ?c.tlStartMs+(c.dur-c.startMs):Long.MAX_VALUE/4;
                            for(SItem o:clips) if(o!=c&&o.channel==c.channel
                                    &&o.tlStartMs>=clipEnd(c))
                                maxEnd=Math.min(maxEnd,o.tlStartMs);
                            long endTl=Math.max(minEnd,Math.min(maxEnd,wantEnd));
                            dragTlStart=c.tlStartMs; dragStartMs=c.startMs;
                            dragEndMs=c.startMs+(endTl-c.tlStartMs);
                        }
                        invalidate(); return true;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:{
                    if(dragIdx==-2||dragIdx==-3||dragIdx==-4){
                        if(dragIdx==-4&&!moved){
                            driftSel=-1; refreshInspector(); invalidate(); }
                        dragIdx=-1; panMode=false; return true;
                    }
                    if(dragIdx>=0){
                        SItem c=clips.get(dragIdx);
                        if(dCutMode&&!moved){
                            driftSel=dragIdx; pushDriftUndo();
                            splitClipAt(tFor(downX));
                        }else if(dragActive&&moved&&!c.isThumb){
                            boolean changed=dragTlStart!=c.tlStartMs
                                ||dragChannel!=c.channel
                                ||dragStartMs!=c.startMs||dragEndMs!=c.endMs;
                            if(changed){
                                pushDriftUndo();
                                c.tlStartMs=dragTlStart; c.channel=dragChannel;
                                c.startMs=dragStartMs; c.endMs=dragEndMs;
                                if(c.kind!=0) c.dur=c.endMs;
                            }
                            refreshInspector(); driftSeek(driftPlayhead);
                        }else if(!moved){
                            driftSeek(tFor(downX));
                        }
                        dragIdx=-1; dragActive=false; invalidate(); return true;
                    }
                    return true;
                }
            }
            return true;
        }
    }

    // ---------- thumbnail from timeline ----------
    void showThumbPick(){
        if(clips.stream().noneMatch(c->!c.isThumb)){
            toast("Add clips first, then Thumbnail"); showDriftEditor(); return; }
        screen="thumbpick";
        // default pick: current playhead (skip thumb frame itself)
        thumbPickPos=Math.max(0,driftPlayhead);
        long[] o={0}; int idx=clipAt(thumbPickPos,o);
        if(idx>=0&&clips.get(idx).isThumb) thumbPickPos=clipEnd(clips.get(idx));
        root.removeAllViews(); root.setBackgroundColor(DARK);
        LinearLayout m=col(); m.setPadding(dp(20),dp(14),dp(20),dp(14));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(btn("← Back",x->showDriftEditor()),lp(dp(170),dp(56),0));
        top.addView(tv("  Pick a frame from the timeline",24,ORANGE,true),lp(0,-2,1));
        top.addView(btn("Use Frame",x->useThumbFrame()),lp(dp(220),dp(56),0));
        m.addView(top,lp(-1,-2,0));
        ImageView iv=new ImageView(this); iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams ivp=lp(-1,0,1); ivp.topMargin=dp(10); m.addView(iv,ivp);
        TextView label=tv("",15,LGREY,false); m.addView(label);
        SeekBar scrub=new SeekBar(this); scrub.setMax(1000);
        long total=Math.max(1,timelineDur());
        scrub.setProgress((int)(thumbPickPos*1000/total));
        Runnable[] loadFrame={null};
        loadFrame[0]=()->{
            long[] off={0}; int i2=clipAt(thumbPickPos,off);
            if(i2<0){ label.setText(fmtMs(thumbPickPos)+" / "+fmtMs(total)
                +" · gap — scrub to footage"); return; }
            SItem c=clips.get(i2);
            if(c.isThumb){ label.setText("Thumbnail frame — scrub to footage"); return; }
            long srcPos=c.startMs+off[0];
            label.setText(fmtMs(thumbPickPos)+" / "+fmtMs(total)+" · "+c.name+" @ "+fmtMs(srcPos));
            new Thread(()->{
                Bitmap b=null;
                try{ MediaMetadataRetriever r=new MediaMetadataRetriever();
                    r.setDataSource(this,c.uri);
                    b=r.getFrameAtTime(srcPos*1000L,MediaMetadataRetriever.OPTION_CLOSEST);
                    r.release(); }catch(Exception ignored){}
                final Bitmap fb=b;
                ui.post(()->{ if(fb!=null&&screen.equals("thumbpick")) iv.setImageBitmap(fb); });
            }).start();
        };
        scrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(user){ thumbPickPos=p*total/1000; loadFrame[0].run(); } }
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){ loadFrame[0].run(); }
        });
        m.addView(scrub,lp(-1,-2,0));
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
        loadFrame[0].run();
    }
    void useThumbFrame(){
        long[] off={0}; int idx=clipAt(thumbPickPos,off);
        if(idx<0){ toast("Pick a footage frame, not a gap"); return; }
        SItem c=clips.get(idx);
        if(c.isThumb){ toast("Pick a footage frame"); return; }
        thumbSource=copyClip(c);
        thumbSource.frameMs=c.startMs+off[0];
        thumbSource.layersJson=thumbLayersJson;
        pngThumbMode=true;
        openThumbnailStep();
    }
    void finishPngThumbnail(){
        new Thread(()->{
            Bitmap comp=null; File tf=null;
            try{
                comp=renderComposite(true);
                File dir=new File(getFilesDir(),"pngvlogging"); dir.mkdirs();
                tf=new File(dir,"thumbnail-"+System.currentTimeMillis()+".png");
                try(FileOutputStream o=new FileOutputStream(tf)){
                    comp.compress(Bitmap.CompressFormat.PNG,100,o); }
            }catch(Exception e){}
            final File ftf=tf;
            ui.post(()->{
                if(ftf==null){ toast("Thumbnail render failed"); return; }
                thumbLayersJson=layersState();
                ensureTimelinePositions();
                boolean hadThumb=clips.stream().anyMatch(c->c.isThumb);
                pushDriftUndo();
                clips.removeIf(c->c.isThumb);
                if(!hadThumb) for(SItem c:clips) c.tlStartMs+=33;
                SItem t=new SItem(); t.name="Thumbnail"; t.isThumb=true;
                t.channel=1; t.startMs=0; t.endMs=33; t.dur=33; t.tlStartMs=0;
                t.thumbFile=ftf.getAbsolutePath(); t.layersJson=thumbLayersJson;
                t.canvasW=canvasW; t.canvasH=canvasH;
                clips.add(0,t); driftSel=0; driftPlayhead=0;
                pngThumbMode=false; shortsMode=false;
                toast("Thumbnail added at front (1 frame)");
                showDriftEditor();
            });
        }).start();
    }

    // ---------- Drift projects ----------
    JSONObject driftProjectJson() throws Exception{
        ensureTimelinePositions();
        JSONObject o=new JSONObject();
        o.put("app","Orange Cat PNGVlogging"); o.put("format","driftproj");
        o.put("version",1); o.put("name",driftProjectName);
        JSONArray a=new JSONArray();
        for(SItem c:clips){
            JSONObject co=new JSONObject();
            co.put("name",c.name); co.put("uri",c.uri==null?"":c.uri.toString());
            co.put("path",c.path); co.put("size",c.size); co.put("date",c.date);
            co.put("dur",c.dur); co.put("startMs",c.startMs); co.put("endMs",c.endMs);
            co.put("channel",c.channel); co.put("volume",c.volume);
            co.put("tlStartMs",c.tlStartMs); co.put("kind",c.kind);
            co.put("text",c.text);
            co.put("isThumb",c.isThumb); co.put("thumbFile",c.thumbFile==null?"":c.thumbFile);
            co.put("layersJson",c.layersJson==null?"":c.layersJson);
            a.put(co);
        }
        o.put("clips",a);
        o.put("workspace",dWorkspace);
        JSONArray tv=new JSONArray(),tm=new JSONArray();
        for(int i=0;i<5;i++){ tv.put(dTrackVis[i]); tm.put(dTrackMute[i]); }
        o.put("trackVis",tv); o.put("trackMute",tm);
        JSONArray q=new JSONArray();
        for(SItem it:sQueue){ JSONObject qo=new JSONObject();
            qo.put("name",it.name); qo.put("uri",it.uri==null?"":it.uri.toString());
            qo.put("path",it.path); qo.put("size",it.size); qo.put("date",it.date);
            qo.put("dur",it.dur); q.put(qo); }
        o.put("footage",q);
        return o;
    }
    void loadDriftProjectJson(JSONObject o){
        driftProjectName=o.optString("name","PNGVlog");
        clips.clear(); sQueue.clear(); driftSel=-1; driftPlayhead=0;
        JSONArray a=o.optJSONArray("clips");
        if(a!=null) for(int i=0;i<a.length();i++){
            JSONObject co=a.optJSONObject(i); if(co==null) continue;
            SItem c=new SItem(); c.name=co.optString("name");
            String u=co.optString("uri"); c.uri=u.isEmpty()?null:Uri.parse(u);
            c.path=co.optString("path"); c.size=co.optLong("size");
            c.date=co.optLong("date"); c.dur=co.optLong("dur");
            c.startMs=co.optLong("startMs"); c.endMs=co.optLong("endMs");
            c.channel=co.optInt("channel",1); c.volume=(float)co.optDouble("volume",1);
            c.tlStartMs=co.has("tlStartMs")?co.optLong("tlStartMs"):-1;
            c.kind=co.optInt("kind",0); c.text=co.optString("text");
            c.isThumb=co.optBoolean("isThumb");
            String tf=co.optString("thumbFile"); c.thumbFile=tf.isEmpty()?null:tf;
            String lj=co.optString("layersJson"); c.layersJson=lj.isEmpty()?null:lj;
            if(c.isThumb) thumbLayersJson=c.layersJson;
            clips.add(c);
        }
        dWorkspace=o.optString("workspace","Edit");
        JSONArray tv=o.optJSONArray("trackVis"),tm=o.optJSONArray("trackMute");
        if(tv!=null) for(int i=0;i<Math.min(5,tv.length());i++) dTrackVis[i]=tv.optBoolean(i,true);
        if(tm!=null) for(int i=0;i<Math.min(5,tm.length());i++) dTrackMute[i]=tm.optBoolean(i,false);
        JSONArray q=o.optJSONArray("footage");
        if(q!=null) for(int i=0;i<q.length();i++){
            JSONObject qo=q.optJSONObject(i); if(qo==null) continue;
            SItem it=new SItem(); it.name=qo.optString("name");
            String u=qo.optString("uri"); it.uri=u.isEmpty()?null:Uri.parse(u);
            it.path=qo.optString("path"); it.size=qo.optLong("size");
            it.date=qo.optLong("date"); it.dur=qo.optLong("dur");
            it.startMs=0; it.endMs=it.dur; sQueue.add(it);
        }
        ensureTimelinePositions();
    }
    JSONArray driftProjectsList(){
        try{ return new JSONArray(prefs.getString("driftProjects","[]")); }
        catch(Exception e){ return new JSONArray(); }
    }
    void saveDriftProjectDialog(){
        LinearLayout f=col(); f.setPadding(dp(20),dp(8),dp(20),0);
        EditText e=dialogField(f,"Project name",driftProjectName);
        new AlertDialog.Builder(this).setTitle("Save Project").setView(f)
            .setPositiveButton("Save",(d,w)->{
                String n=e.getText().toString().trim();
                if(!n.isEmpty()) driftProjectName=n;
                try{
                    JSONArray list=driftProjectsList(); boolean found=false;
                    for(int i=0;i<list.length();i++){
                        JSONObject p=list.optJSONObject(i);
                        if(p!=null&&p.optString("name").equals(driftProjectName)){
                            list.put(i,driftProjectJson()); found=true; break; }
                    }
                    if(!found) list.put(driftProjectJson());
                    prefs.edit().putString("driftProjects",list.toString()).apply();
                    toast("Project saved: "+driftProjectName);
                    showDriftEditor();
                }catch(Exception ex){ toast("Save failed: "+ex.getMessage()); }
            })
            .setNeutralButton("Export .driftproj…",(d,w)->{
                String n=e.getText().toString().trim();
                if(!n.isEmpty()) driftProjectName=n;
                Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/json");
                i.putExtra(Intent.EXTRA_TITLE,driftProjectName+".driftproj");
                startActivityForResult(i,REQ_DRIFT_EXPORT);
            })
            .setNegativeButton("Cancel",null).show();
    }
    void showDriftProjects(){
        screen="projects";
        root.removeAllViews(); root.setBackgroundColor(Color.rgb(24,24,30));
        LinearLayout m=col(); m.setPadding(dp(24),dp(16),dp(24),dp(16));
        LinearLayout top=row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(btn("← Back",x->showShortsHome()),lp(dp(170),dp(56),0));
        top.addView(tv("  Load Projects",26,ORANGE,true),lp(0,-2,1));
        top.addView(btn("Open .driftproj…",x->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("*/*");
            startActivityForResult(i,REQ_DRIFT_OPEN);
        }),lp(dp(300),dp(56),0));
        m.addView(top,lp(-1,-2,0));
        m.addView(tv("Drift main page — open a project to edit, or Select Videos to start new.",
            13,LGREY,false));
        ScrollView sv=new ScrollView(this); LinearLayout list=col(); sv.addView(list);
        LinearLayout.LayoutParams svp=lp(-1,0,1); svp.topMargin=dp(12); m.addView(sv,svp);
        JSONArray ps=driftProjectsList();
        if(ps.length()==0) list.addView(tv("No saved projects yet.",16,LGREY,false));
        for(int i=0;i<ps.length();i++){
            JSONObject p=ps.optJSONObject(i); if(p==null) continue;
            final int idx=i;
            LinearLayout r=row(); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(14),dp(12),dp(14),dp(12)); r.setBackground(roundBg(PANEL,14));
            LinearLayout.LayoutParams rp=lp(-1,-2,0); rp.bottomMargin=dp(10); r.setLayoutParams(rp);
            int cc=p.optJSONArray("clips")==null?0:p.optJSONArray("clips").length();
            r.addView(tv(p.optString("name","PNGVlog")+"\n"+cc+" clips",16,Color.WHITE,true),lp(0,-2,1));
            r.addView(smallBtn("Open",x->{ loadDriftProjectJson(p); showDriftEditor(); }));
            r.addView(smallBtn("Delete",x->confirm("Delete project?",
                p.optString("name"),()->{
                    JSONArray l=driftProjectsList(); l.remove(idx);
                    prefs.edit().putString("driftProjects",l.toString()).apply();
                    showDriftProjects(); })));
            list.addView(r);
        }
        root.addView(m,new FrameLayout.LayoutParams(-1,-1));
    }
    boolean handleDriftActivityResult(int req,int res,Intent data){
        if(req!=REQ_DRIFT_OPEN&&req!=REQ_DRIFT_EXPORT) return false;
        if(res!=RESULT_OK||data==null||data.getData()==null) return true;
        Uri uri=data.getData();
        if(req==REQ_DRIFT_EXPORT){
            new Thread(()->{
                try(OutputStream o=getContentResolver().openOutputStream(uri)){
                    o.write(driftProjectJson().toString(2).getBytes("UTF-8"));
                    ui.post(()->toast("Project exported"));
                }catch(Exception e){ ui.post(()->toast("Export failed: "+e.getMessage())); }
            }).start();
        }else{
            new Thread(()->{
                try{
                    ByteArrayOutputStream bos=new ByteArrayOutputStream();
                    try(InputStream in=getContentResolver().openInputStream(uri)){
                        byte[] buf=new byte[8192]; int n;
                        while((n=in.read(buf))>0) bos.write(buf,0,n);
                    }
                    JSONObject o=new JSONObject(bos.toString("UTF-8"));
                    ui.post(()->{ loadDriftProjectJson(o); showDriftEditor(); });
                }catch(Exception e){
                    ui.post(()->toast("Could not open project: "+e.getMessage()));
                }
            }).start();
        }
        return true;
    }

    final java.util.HashMap<String,Bitmap> dOverlayCache=new java.util.HashMap<>();
    Bitmap textOverlayBitmap(long posMs,int w,int h){
        SItem t=activeTextClip(posMs,2), sub=activeTextClip(posMs,3);
        if(t==null&&sub==null) return null;
        String key=w+"x"+h+"|"+(t==null?"":t.text)+"|"+(sub==null?"":sub.text);
        Bitmap cached=dOverlayCache.get(key); if(cached!=null) return cached;
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas cv=new Canvas(b);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextAlign(Paint.Align.CENTER); paint.setTypeface(Typeface.DEFAULT_BOLD);
        if(t!=null){
            paint.setTextSize(h*0.055f);
            paint.setColor(Color.BLACK); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(h*0.008f);
            cv.drawText(t.text,w/2f,h*0.12f,paint);
            paint.setStyle(Paint.Style.FILL); paint.setColor(Color.WHITE);
            cv.drawText(t.text,w/2f,h*0.12f,paint);
        }
        if(sub!=null){
            paint.setTextSize(h*0.045f);
            paint.setColor(Color.BLACK); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(h*0.007f);
            cv.drawText(sub.text,w/2f,h*0.93f,paint);
            paint.setStyle(Paint.Style.FILL); paint.setColor(Color.WHITE);
            cv.drawText(sub.text,w/2f,h*0.93f,paint);
        }
        dOverlayCache.put(key,b);
        return b;
    }

    // ---------- export timeline ----------
    void exportTimelineDialog(){
        if(clips.stream().noneMatch(c->!c.isThumb)){ toast("No clips to export"); return; }
        new AlertDialog.Builder(this).setTitle("Export")
            .setMessage(driftProjectName+"\n"+clips.size()+" clips · "+fmtMs(timelineDur())
                +"\nGaps export as black, top track wins overlaps, text/subtitles burn in."
                +"\nMuted/hidden tracks are excluded. Clip volume is preview-only."
                +"\nSaved to DCIM/Orange Cat PNGVlogging (never overwrites).")
            .setPositiveButton("Export",(d,w)->startTimelineExport())
            .setNegativeButton("Cancel",null).show();
    }
    void startTimelineExport(){
        sRenderCancel=false; sOutputs.clear(); sFailed.clear();
        sProgressDlg=new AlertDialog.Builder(this).setTitle("Exporting…")
            .setMessage("0%").setCancelable(false)
            .setNegativeButton("Cancel",(d,w)->sRenderCancel=true).show();
        new Thread(()->{
            String report;
            try{
                String[] out=exportTimeline(pct->ui.post(()->{
                    if(sProgressDlg!=null) sProgressDlg.setMessage(pct+"%"); }));
                sOutputs.add(out);
                report="✓ "+out[0]+"\n"+clips.size()+" clips · "+fmtMs(timelineDur());
            }catch(Exception e){
                report="✗ Export failed — "+e.getMessage();
            }
            sRenderReport=report;
            ui.post(()->{ if(sProgressDlg!=null)sProgressDlg.dismiss(); showCompletedS(); });
        }).start();
    }
    String[] exportTimeline(PctCbS cb) throws Exception{
        // probe first footage clip for output size/fps
        ensureTimelinePositions();
        SItem first=null;
        for(SItem c:clips) if(c.kind==0&&!c.isThumb&&dTrackVis[clipRowOf(c)]
                &&(first==null||c.tlStartMs<first.tlStartMs)) first=c;
        if(first==null) throw new Exception("no footage clips");
        int srcW=0,srcH=0,rotation=0,fps=30; long srcBitrate=0;
        MediaExtractor probe=new MediaExtractor();
        try{
            probe.setDataSource(this,first.uri,null);
            for(int i=0;i<probe.getTrackCount();i++){
                MediaFormat f=probe.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){
                    srcW=f.getInteger(MediaFormat.KEY_WIDTH);
                    srcH=f.getInteger(MediaFormat.KEY_HEIGHT);
                    if(f.containsKey(MediaFormat.KEY_ROTATION)) rotation=f.getInteger(MediaFormat.KEY_ROTATION);
                    if(f.containsKey(MediaFormat.KEY_FRAME_RATE)){
                        int fr=f.getInteger(MediaFormat.KEY_FRAME_RATE);
                        if(fr>0&&fr<=240) fps=fr; }
                    if(f.containsKey(MediaFormat.KEY_BIT_RATE)) srcBitrate=f.getInteger(MediaFormat.KEY_BIT_RATE);
                    break;
                }
            }
        }finally{ probe.release(); }
        if(srcW<=0) throw new Exception("no video track in first clip");
        boolean swap=(rotation==90||rotation==270);
        int outW=Math.max(16,(swap?srcH:srcW)&~1), outH=Math.max(16,(swap?srcW:srcH)&~1);
        long frameDurUs=1000000L/fps;
        File temp=new File(getCacheDir(),"pngvlog-video-only.mp4");
        if(temp.exists()) temp.delete();
        transcodeTimelineVideoOnly(outW,outH,fps,srcBitrate,frameDurUs,temp,cb);
        // mux temp video + sequential source audio
        String outName=uniqueOutName(driftProjectName);
        Uri outUri=createOutVideo(outName); boolean ok=false;
        MediaExtractor vex=new MediaExtractor(); MediaMuxer muxer=null;
        ParcelFileDescriptor pfd=null;
        try{
            vex.setDataSource(temp.getAbsolutePath());
            pfd=getContentResolver().openFileDescriptor(outUri,"w");
            if(pfd==null) throw new Exception("could not open output");
            muxer=new MediaMuxer(pfd.getFileDescriptor(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vTrack=-1;
            for(int i=0;i<vex.getTrackCount();i++){
                String mime=vex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){
                    vex.selectTrack(i); vTrack=muxer.addTrack(vex.getTrackFormat(i)); }
            }
            if(vTrack<0) throw new Exception("rendered video missing");
            // audio format from first clip with audio
            MediaFormat aFmt=null;
            for(SItem c:clips){ if(c.isThumb) continue;
                MediaExtractor ap=new MediaExtractor();
                try{ ap.setDataSource(this,c.uri,null);
                    for(int i=0;i<ap.getTrackCount();i++){
                        MediaFormat f=ap.getTrackFormat(i);
                        String mime=f.getString(MediaFormat.KEY_MIME);
                        if(mime!=null&&mime.startsWith("audio/")){ aFmt=f; break; } }
                }catch(Exception ignored){} finally{ ap.release(); }
                if(aFmt!=null) break;
            }
            int aMux=-1;
            if(aFmt!=null){ try{ aMux=muxer.addTrack(aFmt); }catch(Exception ignored){ aMux=-1; } }
            muxer.start();
            java.nio.ByteBuffer buf=java.nio.ByteBuffer.allocate(2*1024*1024);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long lastV=-1;
            while(true){
                if(sRenderCancel) throw new Exception("cancelled");
                int tr=vex.getSampleTrackIndex(); if(tr<0) break;
                long pts=vex.getSampleTime(); long sz=vex.getSampleSize();
                if(sz<0) break;
                if(sz>buf.capacity()) buf=java.nio.ByteBuffer.allocate((int)sz);
                buf.clear(); int read=vex.readSampleData(buf,0); if(read<0) break;
                long outPts=Math.max(0,pts); if(outPts<=lastV) outPts=lastV+1; lastV=outPts;
                info.offset=0; info.size=read; info.presentationTimeUs=outPts;
                info.flags=(vex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0
                    ?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                muxer.writeSampleData(vTrack,buf,info); vex.advance();
            }
            if(aMux>=0){
                long lastA=-1;
                String wantMime=aFmt.getString(MediaFormat.KEY_MIME);
                int wantRate=aFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ?aFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE):-1;
                int wantCh=aFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ?aFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT):-1;
                for(Seg seg:timelineSegments()){
                    SItem c=seg.c;
                    if(c==null||c.isThumb||dTrackMute[clipRowOf(c)]) continue;
                    long offsetUs=seg.s*1000L;
                    long srcStartMs=c.startMs+(seg.s-c.tlStartMs);
                    long srcEndMs=c.startMs+(seg.e-c.tlStartMs);
                    MediaExtractor aex=new MediaExtractor();
                    try{
                        aex.setDataSource(this,c.uri,null);
                        int at=-1;
                        for(int i=0;i<aex.getTrackCount();i++){
                            MediaFormat f=aex.getTrackFormat(i);
                            String mime=f.getString(MediaFormat.KEY_MIME);
                            if(mime!=null&&mime.equals(wantMime)
                                &&(!f.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                                    ||f.getInteger(MediaFormat.KEY_SAMPLE_RATE)==wantRate)
                                &&(!f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                                    ||f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==wantCh)){
                                at=i; break; }
                        }
                        if(at>=0){
                            aex.selectTrack(at);
                            long startUs=srcStartMs*1000,endUs=srcEndMs*1000;
                            aex.seekTo(startUs,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                            while(true){
                                if(sRenderCancel) throw new Exception("cancelled");
                                int tr=aex.getSampleTrackIndex(); if(tr<0) break;
                                long pts=aex.getSampleTime(); if(pts>endUs) break;
                                long sz=aex.getSampleSize(); if(sz<0) break;
                                if(pts>=startUs){
                                    if(sz>buf.capacity()) buf=java.nio.ByteBuffer.allocate((int)sz);
                                    buf.clear(); int read=aex.readSampleData(buf,0);
                                    if(read<0) break;
                                    long outPts=offsetUs+(pts-startUs);
                                    if(outPts<=lastA) outPts=lastA+1; lastA=outPts;
                                    info.offset=0; info.size=read;
                                    info.presentationTimeUs=Math.max(0,outPts);
                                    info.flags=(aex.getSampleFlags()
                                        &MediaExtractor.SAMPLE_FLAG_SYNC)!=0
                                        ?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                                    muxer.writeSampleData(aMux,buf,info);
                                }
                                aex.advance();
                            }
                        }
                    }catch(Exception e){
                        if("cancelled".equals(e.getMessage())) throw e;
                    }finally{ aex.release(); }
                }
            }
            muxer.stop(); ok=true;
        }finally{
            if(muxer!=null){ try{muxer.release();}catch(Exception ignored){} }
            vex.release();
            if(pfd!=null){ try{pfd.close();}catch(Exception ignored){} }
            finishOutVideo(outUri,ok); temp.delete();
        }
        if(cb!=null) cb.onPct(100);
        return new String[]{outName,outUri.toString()};
    }
    void transcodeTimelineVideoOnly(int outW,int outH,int fps,long srcBitrate,
            long frameDurUs,File temp,PctCbS cb) throws Exception{
        MediaCodec encoder=null; MediaMuxer muxer=null;
        android.view.Surface encSurface=null; GlEnv gl=null;
        long totalMs=Math.max(1,timelineDur());
        try{
            long bitrate=srcBitrate>0?srcBitrate:(long)outW*outH*fps*15/100;
            bitrate=Math.max(2000000,Math.min(16000000,bitrate));
            MediaFormat encFmt=MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,outW,outH);
            encFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE,(int)bitrate);
            encFmt.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            encFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
            encoder=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(encFmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            encSurface=encoder.createInputSurface(); encoder.start();
            gl=new GlEnv(encSurface,outW,outH);
            muxer=new MediaMuxer(temp.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] muxTrack={-1}; boolean[] muxStarted={false};
            dOverlayCache.clear();
            Bitmap black=Bitmap.createBitmap(outW,outH,Bitmap.Config.ARGB_8888);
            black.eraseColor(Color.BLACK);
            for(Seg seg:timelineSegments()){
                if(sRenderCancel) throw new Exception("cancelled");
                SItem c=seg.c;
                if(c==null||c.isThumb){
                    Bitmap fitted=black;
                    if(c!=null){
                        Bitmap thumb=BitmapFactory.decodeFile(c.thumbFile);
                        if(thumb==null) throw new Exception("thumbnail image missing");
                        float sc=Math.max(outW/(float)thumb.getWidth(),
                            outH/(float)thumb.getHeight());
                        int sw=Math.round(thumb.getWidth()*sc),
                            sh=Math.round(thumb.getHeight()*sc);
                        Bitmap scaled=Bitmap.createScaledBitmap(thumb,sw,sh,true);
                        fitted=Bitmap.createBitmap(scaled,(sw-outW)/2,(sh-outH)/2,outW,outH);
                    }
                    for(long tUs=seg.s*1000L;tUs<seg.e*1000L;tUs+=frameDurUs){
                        gl.drawBitmap(fitted);
                        Bitmap ov=textOverlayBitmap(tUs/1000,outW,outH);
                        if(ov!=null) gl.drawBitmapOverlay(ov);
                        gl.swap(tUs*1000);
                        drainEncoder(encoder,muxer,muxTrack,muxStarted,false);
                    }
                    if(cb!=null) cb.onPct((int)Math.min(95,seg.e*95/Math.max(1,totalMs)));
                    continue;
                }
                SItem sub=copyClip(c);
                sub.startMs=c.startMs+(seg.s-c.tlStartMs);
                sub.endMs=c.startMs+(seg.e-c.tlStartMs);
                transcodeClipInto(sub,gl,encoder,muxer,muxTrack,muxStarted,
                    seg.s*1000L,frameDurUs,cb,totalMs);
            }
            encoder.signalEndOfInputStream();
            drainEncoder(encoder,muxer,muxTrack,muxStarted,true);
            if(!muxStarted[0]) throw new Exception("encoder produced no output");
            muxer.stop();
        }finally{
            if(muxer!=null){ try{muxer.release();}catch(Exception ignored){} }
            if(encoder!=null){ try{encoder.stop();}catch(Exception ignored){}
                try{encoder.release();}catch(Exception ignored){} }
            if(gl!=null) gl.release();
            if(encSurface!=null) encSurface.release();
        }
    }
    void drainEncoder(MediaCodec encoder,MediaMuxer muxer,int[] muxTrack,
            boolean[] muxStarted,boolean eos) throws Exception{
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        long deadline=System.currentTimeMillis()+(eos?30000:0);
        while(true){
            int idx=encoder.dequeueOutputBuffer(info,eos?10000:0);
            if(idx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                if(!muxStarted[0]){
                    muxTrack[0]=muxer.addTrack(encoder.getOutputFormat());
                    muxer.start(); muxStarted[0]=true;
                }
            }else if(idx>=0){
                java.nio.ByteBuffer out=encoder.getOutputBuffer(idx);
                if(info.size>0&&muxStarted[0]
                        &&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                    out.position(info.offset); out.limit(info.offset+info.size);
                    muxer.writeSampleData(muxTrack[0],out,info);
                }
                encoder.releaseOutputBuffer(idx,false);
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0) break;
            }else{
                if(!eos) break;
                if(System.currentTimeMillis()>deadline) break;
            }
        }
    }
    long transcodeClipInto(SItem c,GlEnv gl,MediaCodec encoder,MediaMuxer muxer,
            int[] muxTrack,boolean[] muxStarted,long offsetUs,long frameDurUs,
            PctCbS cb,long totalMs) throws Exception{
        MediaExtractor ex=new MediaExtractor(); MediaCodec decoder=null;
        android.graphics.SurfaceTexture st=null; android.view.Surface decSurface=null;
        try{
            ex.setDataSource(this,c.uri,null);
            int vTrack=-1; MediaFormat vFmt=null; int rotation=0;
            for(int i=0;i<ex.getTrackCount();i++){
                MediaFormat f=ex.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){
                    vTrack=i; vFmt=f;
                    if(f.containsKey(MediaFormat.KEY_ROTATION))
                        rotation=f.getInteger(MediaFormat.KEY_ROTATION);
                    break; }
            }
            if(vTrack<0) throw new Exception("no video track: "+c.name);
            ex.selectTrack(vTrack);
            int srcW=vFmt.getInteger(MediaFormat.KEY_WIDTH);
            int srcH=vFmt.getInteger(MediaFormat.KEY_HEIGHT);
            st=new android.graphics.SurfaceTexture(gl.extTex);
            st.setDefaultBufferSize(srcW,srcH);
            decSurface=new android.view.Surface(st);
            decoder=MediaCodec.createDecoderByType(vFmt.getString(MediaFormat.KEY_MIME));
            decoder.configure(vFmt,decSurface,null,0); decoder.start();
            final Object lock=new Object(); final boolean[] ready={false};
            st.setOnFrameAvailableListener(s->{
                synchronized(lock){ ready[0]=true; lock.notifyAll(); } });
            long startUs=c.startMs*1000,endUs=c.endMs*1000;
            ex.seekTo(startUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            boolean inDone=false,outDone=false; long lastPts=-1;
            long deadline=System.currentTimeMillis()+Math.max(120000,clipDur(c)*4);
            while(!outDone){
                if(sRenderCancel) throw new Exception("cancelled");
                if(System.currentTimeMillis()>deadline)
                    throw new Exception("render timed out: "+c.name);
                if(!inDone){
                    int inIdx=decoder.dequeueInputBuffer(10000);
                    if(inIdx>=0){
                        java.nio.ByteBuffer in=decoder.getInputBuffer(inIdx);
                        int size=ex.readSampleData(in,0); long pts=ex.getSampleTime();
                        if(size<0||pts>endUs){
                            decoder.queueInputBuffer(inIdx,0,0,0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone=true;
                        }else{ decoder.queueInputBuffer(inIdx,0,size,pts,0); ex.advance(); }
                    }
                }
                int outIdx=decoder.dequeueOutputBuffer(info,10000);
                if(outIdx>=0){
                    boolean eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    boolean render=info.size>0&&info.presentationTimeUs>=startUs
                        &&info.presentationTimeUs<=endUs;
                    if(render) synchronized(lock){ ready[0]=false; }
                    decoder.releaseOutputBuffer(outIdx,render);
                    if(render){
                        synchronized(lock){
                            long waitUntil=System.currentTimeMillis()+2000;
                            while(!ready[0]&&System.currentTimeMillis()<waitUntil)
                                lock.wait(100);
                        }
                        st.updateTexImage();
                        float[] mtx=new float[16]; st.getTransformMatrix(mtx);
                        gl.drawExternal(mtx,rotation);
                        Bitmap ov=textOverlayBitmap(
                            offsetUs/1000+(info.presentationTimeUs-startUs)/1000,
                            gl.w,gl.h);
                        if(ov!=null) gl.drawBitmapOverlay(ov);
                        long outPts=offsetUs+(info.presentationTimeUs-startUs);
                        if(outPts<=lastPts) outPts=lastPts+frameDurUs/2;
                        lastPts=outPts; gl.swap(outPts*1000);
                        if(cb!=null){
                            long doneMs=(offsetUs+(info.presentationTimeUs-startUs))/1000;
                            cb.onPct((int)Math.max(0,Math.min(95,doneMs*95/totalMs)));
                        }
                    }
                    if(eos) outDone=true;
                }
                drainEncoder(encoder,muxer,muxTrack,muxStarted,false);
            }
            return offsetUs+clipDur(c)*1000L;
        }finally{
            if(decoder!=null){ try{decoder.stop();}catch(Exception ignored){}
                try{decoder.release();}catch(Exception ignored){} }
            if(decSurface!=null) decSurface.release();
            if(st!=null) st.release();
            ex.release();
        }
    }

}
