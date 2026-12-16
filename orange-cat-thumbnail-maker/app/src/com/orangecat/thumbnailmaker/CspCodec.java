package com.orangecat.thumbnailmaker;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.zip.*;

// Clip Studio Paint .clip reader/writer, reverse-engineered from a real
// CSP file (CSP_Sample.clip): CSFCHUNK container, Head/Exta/SQLi/Foot
// CHNK chunks, embedded SQLite with the full CSP schema (shipped as a
// scrubbed template database in res/raw), Offscreen Attribute blobs
// (Parameter/InitColor/BlockSize), and BlockData external chunks of
// 256px zlib tiles (alpha plane + BGRA; single plane for masks).
// Folder with mask = Window, folder without mask = Gallery; clipping
// and ordinary layer masks are baked into raster alpha on import.
public class CspCodec {
    static final SecureRandom RND=new SecureRandom();

    // ---------- pure helpers (unit-testable off-device) ----------
    static void put32(ByteArrayOutputStream o,int v){
        o.write(v>>>24); o.write(v>>>16); o.write(v>>>8); o.write(v); }
    static void put64(ByteArrayOutputStream o,long v){
        for(int i=7;i>=0;i--) o.write((int)(v>>>(8*i))&255); }
    static void putName(ByteArrayOutputStream o,String name) throws IOException {
        put32(o,name.length());
        o.write(name.getBytes("UTF-16BE"));
    }
    // Offscreen Attribute: header (16,102,initColorLen,blockSizeLen),
    // Parameter (20 ints), InitColor, BlockSize (tile chunk sizes).
    public static byte[] attribute(int w,int h,boolean mask,int[] tileSizes)
            throws IOException {
        int tilesX=(w+255)/256, tilesY=(h+255)/256;
        ByteArrayOutputStream init=new ByteArrayOutputStream();
        putName(init,"InitColor");
        put32(init,20); put32(init,0); put32(init,0); put32(init,0); put32(init,4);
        ByteArrayOutputStream block=new ByteArrayOutputStream();
        putName(block,"BlockSize");
        put32(block,12); put32(block,tileSizes.length); put32(block,4);
        for(int s:tileSizes) put32(block,s);
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        put32(o,16); put32(o,102);
        put32(o,init.size()); put32(o,block.size());
        putName(o,"Parameter");
        int[] p=mask
            ? new int[]{w,h,tilesX,tilesY,1,1,0,1,0,0,0,1,256,0,256,256,8,8,0,0}
            : new int[]{w,h,tilesX,tilesY,33,1,4,5,65536,4,1024,1,256,65536,256,256,8,8,0,0};
        for(int v:p) put32(o,v);
        o.write(init.toByteArray());
        o.write(block.toByteArray());
        return o.toByteArray();
    }
    // One tile chunk. argb may be null (empty tile, 104 bytes).
    static byte[] tileChunk(int index,boolean mask,int[] argb256)
            throws IOException {
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        put32(body,index);
        body.write(0); body.write(mask?1:5);
        body.write(new byte[]{0,0,0,0,1,0,0,0,1,0});
        if(argb256==null){
            put32(body,0);
        }else{
            put32(body,1);
            byte[] raw;
            if(mask){
                raw=new byte[256*256];
                for(int i=0;i<256*256;i++) raw[i]=(byte)argb256[i];
            }else{
                raw=new byte[256*256*5];
                for(int i=0;i<256*256;i++){
                    int px=argb256[i];
                    raw[i]=(byte)(px>>>24);
                    int b=256*256+i*4;
                    raw[b]=(byte)px; raw[b+1]=(byte)(px>>8);
                    raw[b+2]=(byte)(px>>16); raw[b+3]=0;
                }
            }
            Deflater def=new Deflater();
            def.setInput(raw); def.finish();
            ByteArrayOutputStream z=new ByteArrayOutputStream();
            byte[] buf=new byte[65536];
            while(!def.finished()){
                int n=def.deflate(buf); z.write(buf,0,n);
            }
            def.end();
            byte[] comp=z.toByteArray();
            put32(body,comp.length+4);
            // little-endian compressed length
            body.write(comp.length); body.write(comp.length>>8);
            body.write(comp.length>>16); body.write(comp.length>>24);
            body.write(comp);
        }
        putName(body,"BlockDataEndChunk");
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        put32(o,body.size()+46);
        putName(o,"BlockDataBeginChunk");
        o.write(body.toByteArray());
        return o.toByteArray();
    }
    // Full BlockData external payload (after the extrnlid): u64 length,
    // tile chunks, BlockStatus, BlockCheckSum. Pixels are full-canvas
    // ARGB (colour) or mask values in the low byte (mask).
    // Returns payload; tileSizesOut[0] receives the per-tile chunk sizes.
    public static byte[] blockData(int w,int h,boolean mask,int[] pixels,
            int[][] tileSizesOut) throws IOException {
        int tilesX=(w+255)/256, tilesY=(h+255)/256;
        int n=tilesX*tilesY;
        int[] sizes=new int[n];
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        for(int ty=0;ty<tilesY;ty++) for(int tx=0;tx<tilesX;tx++){
            int idx=ty*tilesX+tx;
            int[] tile=new int[256*256];
            boolean any=false;
            for(int y=0;y<256;y++) for(int x=0;x<256;x++){
                int px=tx*256+x, py=ty*256+y;
                int v=(px<w&&py<h&&pixels!=null&&py*w+px<pixels.length)
                    ?pixels[py*w+px]:0;
                if(mask) v&=255;
                tile[y*256+x]=v;
                if(v!=0) any=true;
            }
            byte[] chunk=tileChunk(idx,mask,any?tile:null);
            sizes[idx]=chunk.length;
            body.write(chunk);
        }
        putName(body,"BlockStatus");
        put32(body,12); put32(body,n); put32(body,4);
        for(int i=0;i<n;i++) put32(body,1);
        putName(body,"BlockCheckSum");
        put32(body,12); put32(body,n); put32(body,4);
        for(int i=0;i<n;i++) put32(body,0);
        byte[] b=body.toByteArray();
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        put64(o,b.length);
        o.write(b);
        if(tileSizesOut!=null) tileSizesOut[0]=sizes;
        return o.toByteArray();
    }
    // Decode BlockData payload -> ARGB (colour) or mask values (mask).
    public static int[] decodeBlockData(byte[] payload,int w,int h,boolean mask)
            throws IOException {
        int[] out=new int[w*h];
        if(payload==null||payload.length<8) return out;
        long tot=0;
        for(int i=0;i<8;i++) tot=(tot<<8)|(payload[i]&255);
        int pos=8, end=(int)Math.min(payload.length,8+tot);
        int tilesX=(w+255)/256;
        while(pos+8<=end){
            int size=be32(payload,pos);
            int nameLen=be32(payload,pos+4);
            if(nameLen!=19||size<104||pos+size>end+8) break;
            int td=pos+46; // tile data start
            int index=be32(payload,td);
            int hasData=be32(payload,td+16);
            if(hasData!=0){
                int clen=be32(payload,td+20)-4;
                if(clen>0&&td+28+clen<=payload.length){
                    byte[] raw=inflate(payload,td+28,clen,
                        mask?256*256:256*256*5);
                    int tx=index%tilesX, ty=index/tilesX;
                    for(int y=0;y<256;y++) for(int x=0;x<256;x++){
                        int px=tx*256+x, py=ty*256+y;
                        if(px>=w||py>=h) continue;
                        int i=y*256+x;
                        if(mask){
                            out[py*w+px]=raw[i]&255;
                        }else{
                            int a=raw[i]&255;
                            int b=256*256+i*4;
                            int bb=raw[b]&255, g=raw[b+1]&255, rr=raw[b+2]&255;
                            out[py*w+px]=(a<<24)|(rr<<16)|(g<<8)|bb;
                        }
                    }
                }
            }
            pos+=size;
        }
        return out;
    }
    static int be32(byte[] b,int p){
        return ((b[p]&255)<<24)|((b[p+1]&255)<<16)|((b[p+2]&255)<<8)|(b[p+3]&255);
    }
    static byte[] inflate(byte[] data,int off,int len,int expected)
            throws IOException {
        Inflater inf=new Inflater();
        inf.setInput(data,off,len);
        byte[] raw=new byte[expected];
        try{
            int got=0;
            while(got<expected){
                int n=inf.inflate(raw,got,expected-got);
                if(n==0) break; got+=n;
            }
        }catch(DataFormatException e){
            throw new IOException("CSP tile inflate: "+e.getMessage());
        }finally{ inf.end(); }
        return raw;
    }
    // 64x64 thumbnail at (0,80) in a 512x512 offscreen, as in the sample.
    static int[] thumbnailPixels(int w,int h,int[] argb,boolean mask){
        int[] out=new int[512*512];
        if(argb==null) return out;
        for(int y=0;y<64;y++) for(int x=0;x<64;x++){
            int sx=Math.min(w-1,x*w/64), sy=Math.min(h-1,y*h/64);
            int v=argb[sy*w+sx];
            if(mask){
                int m=v&255;
                out[(80+y)*512+x]=0xFF000000|(m<<16)|(m<<8)|m;
            }else out[(80+y)*512+x]=v;
        }
        return out;
    }
    static String newExternalId(){
        StringBuilder sb=new StringBuilder("extrnlid");
        for(int i=0;i<16;i++) sb.append(String.format("%02X",RND.nextInt(256)));
        return sb.toString();
    }
    static String newUuid(){
        String hex="0123456789abcdef";
        StringBuilder sb=new StringBuilder();
        int[] groups={10,4,4,4,10};
        for(int g=0;g<groups.length;g++){
            if(g>0) sb.append('-');
            for(int i=0;i<groups[g];i++) sb.append(hex.charAt(RND.nextInt(16)));
        }
        return sb.toString();
    }

    // ---------- writing ----------
    static class Node {
        PsdCodec.LayerData l; // null for root
        int layerId, renderMipmap, renderThumb, maskMipmap, maskThumb;
        int nextId, firstChildId;
        ArrayList<Node> children=new ArrayList<>(); // bottom-to-top
        int[] renderPixels; // full canvas (folder composite / raster)
        int[] maskPixels;   // full canvas mask values, or null
        boolean includeBase;
        int baseInfoRender, baseInfoMask, thumbOffRender, thumbOffMask;
    }
    static class Ext { String id; byte[] body; int offset; }
    static class OffRec { int mainId,layerId; byte[] attr; String extId; }
    static class InfoRec { int mainId,layerId,offscreen,next; double scale; }
    static Node buildNode(PsdCodec.LayerData l,int W,int H){
        Node n=new Node(); n.l=l;
        if(l.folder){
            for(int i=l.children.size()-1;i>=0;i--)
                n.children.add(buildNode(l.children.get(i),W,H));
            n.renderPixels=compositeChildren(n,W,H);
            n.includeBase=false; // folder base Exta absent in sample
        }else{
            n.renderPixels=fullCanvas(l,W,H);
            n.includeBase=true;
        }
        if(l.mask!=null){
            n.maskPixels=new int[W*H];
            for(int y=0;y<l.maskHeight;y++) for(int x=0;x<l.maskWidth;x++){
                int px=l.maskLeft+x, py=l.maskTop+y;
                if(px>=0&&py>=0&&px<W&&py<H)
                    n.maskPixels[py*W+px]=l.mask[y*l.maskWidth+x]&255;
            }
        }
        return n;
    }
    static int[] fullCanvas(PsdCodec.LayerData l,int W,int H){
        int[] out=new int[W*H];
        for(int y=0;y<l.height;y++) for(int x=0;x<l.width;x++){
            int px=l.left+x, py=l.top+y;
            if(px>=0&&py>=0&&px<W&&py<H&&y*l.width+x<l.argb.length)
                out[py*W+px]=l.argb[y*l.width+x];
        }
        return out;
    }
    static int[] compositeChildren(Node folder,int W,int H){
        int[] out=new int[W*H];
        for(Node c:folder.children){ // bottom-to-top
            if(c.l!=null&&!c.l.visible) continue;
            float op=c.l!=null?c.l.opacity:1f;
            int[] src=c.renderPixels;
            for(int i=0;i<W*H;i++){
                int s=src[i];
                int sa=(int)((s>>>24)*op);
                if(sa==0) continue;
                if(c.maskPixels!=null) sa=sa*(c.maskPixels[i]&255)/255;
                int d=out[i], da=d>>>24;
                int oa=sa+da*(255-sa)/255;
                if(oa==0){ out[i]=0; continue; }
                int rr=(((s>>16)&255)*sa+((d>>16)&255)*da*(255-sa)/255)/oa;
                int gg=(((s>>8)&255)*sa+((d>>8)&255)*da*(255-sa)/255)/oa;
                int bb=((s&255)*sa+(d&255)*da*(255-sa)/255)/oa;
                out[i]=(oa<<24)|(rr<<16)|(gg<<8)|bb;
            }
        }
        if(folder.maskPixels!=null)
            for(int i=0;i<W*H;i++){
                int a=(out[i]>>>24)*(folder.maskPixels[i]&255)/255;
                out[i]=(a<<24)|(out[i]&0xFFFFFF);
            }
        return out;
    }

    public static byte[] write(PsdCodec.Doc doc,byte[] template,
            byte[] previewPng,int previewW,int previewH,File tmpDir)
            throws IOException {
        int W=doc.width, H=doc.height;
        Node root=new Node();
        root.includeBase=false;
        for(int i=doc.layers.size()-1;i>=0;i--)
            root.children.add(buildNode(doc.layers.get(i),W,H));
        root.renderPixels=doc.composite!=null?doc.composite
            :compositeChildren(root,W,H);
        // assign ids
        ArrayList<Node> all=new ArrayList<>();
        collect(root,all);
        int nextLayer=2, nextMipmap=2, nextInfo=2, nextOff=3, nextThumb=2;
        for(Node n:all){
            n.layerId=nextLayer++;
            n.renderMipmap=nextMipmap++; n.renderThumb=nextThumb++;
            if(n.maskPixels!=null){ n.maskMipmap=nextMipmap++; n.maskThumb=nextThumb++; }
        }
        // next / first-child links (bottom-to-top chains)
        link(root);
        // build external chunks first so offsets are known
        ArrayList<Ext> exts=new ArrayList<>();
        HashMap<String,byte[]> attrByExt=new HashMap<>();
        // per-node offscreen records to insert later
        ArrayList<OffRec> offs=new ArrayList<>();
        ArrayList<InfoRec> infos=new ArrayList<>();
        double[] scales={100,50,25,12.5,6.25,3.125,1.5625};
        for(Node n:all){
            // render mipmap set, then mask mipmap set
            for(int set=0;set<2;set++){
                boolean isMask=set==1;
                if(isMask&&n.maskPixels==null) continue;
                int[] pixels=isMask?n.maskPixels:n.renderPixels;
                int baseOff=nextOff; nextOff+=8;
                int firstInfo=nextInfo; nextInfo+=7;
                // base + thumbnail payloads
                int[][] sizes=new int[1][];
                byte[] baseBody=blockData(W,H,isMask,pixels,sizes);
                int[] thumbPx=thumbnailPixels(W,H,pixels,isMask);
                int[][] thumbSizes=new int[1][];
                byte[] thumbBody=blockData(512,512,false,thumbPx,thumbSizes);
                String baseId=newExternalId(), thumbId=newExternalId();
                boolean includeBase=isMask||n.includeBase;
                if(includeBase){
                    Ext e=new Ext(); e.id=baseId; e.body=baseBody; exts.add(e);
                }
                Ext te=new Ext(); te.id=thumbId; te.body=thumbBody; exts.add(te);
                // offscreen rows: base, thumb, then 6 smaller mipmaps
                OffRec base=new OffRec(); base.mainId=baseOff; base.layerId=n.layerId;
                base.attr=attribute(W,H,isMask,sizes[0]); base.extId=baseId;
                offs.add(base);
                OffRec th=new OffRec(); th.mainId=baseOff+1; th.layerId=n.layerId;
                th.attr=attribute(512,512,false,thumbSizes[0]); th.extId=thumbId;
                offs.add(th);
                for(int s=1;s<7;s++){
                    int mw=Math.max(1,(int)(W*scales[s]/100));
                    int mh=Math.max(1,(int)(H*scales[s]/100));
                    int tiles=((mw+255)/256)*((mh+255)/256);
                    int[] empty=new int[tiles]; Arrays.fill(empty,104);
                    OffRec o=new OffRec(); o.mainId=baseOff+1+s;
                    o.layerId=n.layerId;
                    o.attr=attribute(mw,mh,isMask,empty);
                    o.extId=newExternalId();
                    offs.add(o);
                }
                for(int s=0;s<7;s++){
                    InfoRec ir=new InfoRec();
                    ir.mainId=firstInfo+s; ir.layerId=n.layerId;
                    ir.scale=scales[s];
                    ir.offscreen=s==0?baseOff:baseOff+1+s;
                    ir.next=s<6?firstInfo+s+1:0;
                    infos.add(ir);
                }
                if(isMask){ n.baseInfoMask=firstInfo; n.thumbOffMask=baseOff+1; }
                else{ n.baseInfoRender=firstInfo; n.thumbOffRender=baseOff+1; }
            }
        }
        // offsets: 24 header + Head chunk (16+40) = 80
        int offset=80;
        for(Ext e:exts){
            e.offset=offset;
            offset+=16+8+e.id.length()+e.body.length;
        }
        int sqlOffset=offset;
        // ---- database from template ----
        File dbFile=new File(tmpDir,"csp_export.db");
        try(FileOutputStream fos=new FileOutputStream(dbFile)){
            fos.write(template);
        }
        SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getPath(),null,
            SQLiteDatabase.OPEN_READWRITE);
        try{
            db.execSQL("PRAGMA journal_mode=DELETE");
            db.beginTransaction();
            try{
                double cmW=W*2.54/300.0, cmH=H*2.54/300.0;
                ContentValues cv=new ContentValues();
                cv.put("CanvasWidth",cmW); cv.put("CanvasHeight",cmH);
                cv.put("CanvasResolution",300.0);
                cv.put("CanvasRootFolder",root.layerId);
                int current=root.children.isEmpty()?root.layerId
                    :root.children.get(root.children.size()-1).layerId;
                cv.put("CanvasCurrentLayer",current);
                cv.put("CanvasWorkTime",0);
                db.update("Canvas",cv,"MainId=1",null);
                cv=new ContentValues();
                cv.put("ProjectName","Thumbnail");
                cv.put("DefaultPageWidth",cmW); cv.put("DefaultPageHeight",cmH);
                cv.put("DefaultPageResolution",300.0);
                db.update("Project",cv,null,null);
                for(Node n:all){
                    cv=new ContentValues();
                    cv.put("MainId",n.layerId); cv.put("CanvasId",1);
                    boolean isRoot=n.l==null;
                    cv.put("LayerName",isRoot?"":n.l.name);
                    int type=isRoot?256:(n.l.folder
                        ?(n.maskPixels!=null?2:0):1);
                    cv.put("LayerType",type);
                    cv.put("LayerLock",0); cv.put("LayerClip",0);
                    cv.put("LayerMasking",isRoot?32
                        :(n.l.folder?(n.maskPixels!=null?34:32):0));
                    cv.put("LayerOffsetX",0); cv.put("LayerOffsetY",0);
                    cv.put("LayerRenderOffscrOffsetX",0);
                    cv.put("LayerRenderOffscrOffsetY",0);
                    cv.put("LayerMaskOffsetX",0); cv.put("LayerMaskOffsetY",0);
                    cv.put("LayerMaskOffscrOffsetX",0);
                    cv.put("LayerMaskOffscrOffsetY",0);
                    float op=isRoot?1f:n.l.opacity;
                    cv.put("LayerOpacity",Math.round(op*256));
                    cv.put("LayerComposite",0);
                    cv.put("LayerUsePaletteColor",0);
                    cv.put("LayerNoticeablePaletteColor",0);
                    cv.put("LayerPaletteRed",0); cv.put("LayerPaletteGreen",0);
                    cv.put("LayerPaletteBlue",0);
                    cv.put("LayerFolder",(isRoot||n.l.folder)?1:0);
                    boolean vis=isRoot||n.l.visible;
                    cv.put("LayerVisibility",vis?1:0);
                    cv.put("LayerSelect",0);
                    cv.put("LayerNextIndex",n.nextId);
                    cv.put("LayerFirstChildIndex",n.firstChildId);
                    cv.put("LayerUuid",newUuid());
                    cv.put("LayerRenderMipmap",n.renderMipmap);
                    cv.put("LayerLayerMaskMipmap",n.maskMipmap);
                    cv.put("LayerRenderThumbnail",n.renderThumb);
                    cv.put("LayerLayerMaskThumbnail",n.maskThumb);
                    if(!isRoot&&!n.l.folder){
                        cv.put("LayerColorTypeIndex",0);
                        cv.put("LayerColorTypeBlackChecked",1);
                        cv.put("LayerColorTypeWhiteChecked",1);
                    }
                    db.insertOrThrow("Layer",null,cv);
                    // mipmap + thumbnail rows (render, then mask)
                    for(int set=0;set<2;set++){
                        boolean isMask=set==1;
                        if(isMask&&n.maskPixels==null) continue;
                        cv=new ContentValues();
                        cv.put("MainId",isMask?n.maskMipmap:n.renderMipmap);
                        cv.put("CanvasId",1); cv.put("LayerId",n.layerId);
                        cv.put("MipmapCount",7);
                        cv.put("BaseMipmapInfo",isMask?n.baseInfoMask:n.baseInfoRender);
                        db.insertOrThrow("Mipmap",null,cv);
                        cv=new ContentValues();
                        cv.put("MainId",isMask?n.maskThumb:n.renderThumb);
                        cv.put("CanvasId",1); cv.put("LayerId",n.layerId);
                        String[] refresh={"ThumbnailSmallerNeedRefresh",
                            "ThumbnailSmallNeedRefresh","ThumbnailMiddleNeedRefresh",
                            "ThumbnailLargeNeedRefresh","ThumbnailLargerNeedRefresh",
                            "ThumbnailMiddle2xNeedRefresh","ThumbnailLarger2xNeedRefresh",
                            "ThumbnailSmallerNeedRefresh1","ThumbnailSmallNeedRefresh1",
                            "ThumbnailMiddleNeedRefresh1","ThumbnailLargeNeedRefresh1",
                            "ThumbnailLargerNeedRefresh1","ThumbnailMiddle2xNeedRefresh1",
                            "ThumbnailLarger2xNeedRefresh1"};
                        for(String col:refresh) cv.put(col,0);
                        cv.put("ThumbnailDrewMode",0);
                        cv.put("ThumbnailFixMode",-1);
                        cv.put("ThumbnailCanvasWidth",W);
                        cv.put("ThumbnailCanvasHeight",H);
                        cv.put("ThumbnailUseDrawColor",0);
                        cv.put("ThumbnailMainColorRed",0);
                        cv.put("ThumbnailMainColorGreen",0);
                        cv.put("ThumbnailMainColorBlue",0);
                        cv.put("ThumbnailSubColorRed",0);
                        cv.put("ThumbnailSubColorGreen",0);
                        cv.put("ThumbnailSubColorBlue",0);
                        // thumbnail offscreen id: base+1 of that set
                        cv.put("ThumbnailOffscreen",
                            isMask?n.thumbOffMask:n.thumbOffRender);
                        cv.put("ThumbnailColorTypeIndex",0);
                        cv.put("ThumbnailColorTypeBlack",1);
                        cv.put("ThumbnailColorTypeWhite",1);
                        cv.put("ThumbnailPrewviewColorTypeIndex",0);
                        cv.put("ThumbnailPrewviewColorTypeBlack",1);
                        cv.put("ThumbnailPrewviewColorTypeWhite",1);
                        cv.put("ThumbnailPrewviewColorTypeOpacity",1);
                        cv.put("ThumbnailPrewviewColorTypeImage",2147483648L);
                        cv.put("ThumbnailPrewviewColorTypeAlpha",2147483648L);
                        cv.put("ThumbnailPrewviewMaskBinarize",0);
                        cv.put("ThumbnailPrewviewMaskThreshold",2147483648L);
                        cv.put("ThumbnailDrewUseCanvasAspect0",1);
                        cv.put("ThumbnailDrewUseCanvasAspect1",1);
                        db.insertOrThrow("LayerThumbnail",null,cv);
                    }
                }
                for(InfoRec ir:infos){
                    cv=new ContentValues();
                    cv.put("MainId",ir.mainId); cv.put("CanvasId",1);
                    cv.put("LayerId",ir.layerId);
                    cv.put("ThisScale",ir.scale);
                    cv.put("Offscreen",ir.offscreen);
                    cv.put("NextIndex",ir.next);
                    db.insertOrThrow("MipmapInfo",null,cv);
                }
                for(OffRec o:offs){
                    cv=new ContentValues();
                    cv.put("MainId",o.mainId); cv.put("CanvasId",1);
                    cv.put("LayerId",o.layerId);
                    cv.put("Attribute",o.attr);
                    cv.put("BlockData",o.extId.getBytes("UTF-8"));
                    db.insertOrThrow("Offscreen",null,cv);
                }
                for(Ext e:exts){
                    cv=new ContentValues();
                    cv.put("ExternalID",e.id); // TEXT in sample
                    cv.put("Offset",e.offset);
                    db.insertOrThrow("ExternalChunk",null,cv);
                }
                if(previewPng!=null){
                    cv=new ContentValues();
                    cv.put("MainId",1); cv.put("CanvasId",1);
                    cv.put("ImageType",1);
                    cv.put("ImageWidth",previewW);
                    cv.put("ImageHeight",previewH);
                    cv.put("ImageData",previewPng);
                    db.insertOrThrow("CanvasPreview",null,cv);
                }
                // ElemScheme max indexes
                updateElem(db,"Offscreen",nextOff-1);
                updateElem(db,"MipmapInfo",nextInfo);
                updateElem(db,"Mipmap",nextMipmap-1);
                updateElem(db,"LayerThumbnail",nextThumb-1);
                updateElem(db,"Layer",nextLayer-1);
                updateElem(db,"LayerComp",0);
                updateElem(db,"TimeLapseBlob",0);
                updateElem(db,"TimeLapseRecord",0);
                db.setTransactionSuccessful();
            }finally{ db.endTransaction(); }
        }finally{ db.close(); }
        byte[] dbBytes=readFile(dbFile);
        // ---- assemble container ----
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        // Head: u64 256, u64 SQLi offset, u64 16, 16 random bytes
        ByteArrayOutputStream head=new ByteArrayOutputStream();
        put64(head,256); put64(head,sqlOffset); put64(head,16);
        byte[] rnd=new byte[16]; RND.nextBytes(rnd); head.write(rnd);
        putChunk(body,"Head",head.toByteArray());
        for(Ext e:exts){
            ByteArrayOutputStream p=new ByteArrayOutputStream();
            put64(p,e.id.length());
            p.write(e.id.getBytes("UTF-8"));
            p.write(e.body);
            putChunk(body,"Exta",p.toByteArray());
        }
        putChunk(body,"SQLi",dbBytes);
        putChunk(body,"Foot",new byte[0]);
        byte[] b=body.toByteArray();
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        o.write("CSFCHUNK".getBytes("ISO-8859-1"));
        put64(o,24L+b.length);
        put64(o,24);
        o.write(b);
        return o.toByteArray();
    }
    static void collect(Node n,ArrayList<Node> all){
        all.add(n);
        for(Node c:n.children) collect(c,all);
    }
    static void link(Node n){
        n.firstChildId=n.children.isEmpty()?0:n.children.get(0).layerId;
        for(int i=0;i<n.children.size();i++){
            Node c=n.children.get(i);
            c.nextId=i+1<n.children.size()?n.children.get(i+1).layerId:0;
            link(c);
        }
    }
    static void updateElem(SQLiteDatabase db,String table,int max){
        ContentValues cv=new ContentValues();
        cv.put("MaxIndex",max);
        db.update("ElemScheme",cv,"TableName=?",new String[]{table});
    }
    static void putChunk(ByteArrayOutputStream o,String name,byte[] body)
            throws IOException {
        o.write("CHNK".getBytes("ISO-8859-1"));
        o.write(name.getBytes("ISO-8859-1"));
        put64(o,body.length);
        o.write(body);
    }
    static byte[] readFile(File f) throws IOException {
        try(InputStream in=new FileInputStream(f);
            ByteArrayOutputStream o=new ByteArrayOutputStream()){
            byte[] buf=new byte[65536]; int n;
            while((n=in.read(buf))>0) o.write(buf,0,n);
            return o.toByteArray();
        }
    }

    // ---------- reading ----------
    static class LayerRow {
        int id,type,folder,vis,clip,next,firstChild,renderMipmap,maskMipmap;
        int offX,offY; float opacity; String name="";
        long drawR,drawG,drawB; int drawEnable;
    }
    public static PsdCodec.Doc read(byte[] data,File tmpDir) throws IOException {
        if(data.length<24||!new String(data,0,8,"ISO-8859-1").equals("CSFCHUNK"))
            throw new IOException("Not a CSP (.clip) file");
        HashMap<String,byte[]> exts=new HashMap<>();
        byte[] sql=null;
        int pos=24;
        while(pos+16<=data.length){
            if(!new String(data,pos,4,"ISO-8859-1").equals("CHNK")) break;
            String type=new String(data,pos+4,4,"ISO-8859-1");
            long len=0;
            for(int i=0;i<8;i++) len=(len<<8)|(data[pos+8+i]&255);
            int start=pos+16;
            if(len<0||start+len>data.length) break;
            if(type.equals("Exta")&&len>=8){
                long idLen=0;
                for(int i=0;i<8;i++) idLen=(idLen<<8)|(data[start+i]&255);
                if(idLen>0&&idLen<200&&start+8+idLen<=start+len){
                    String id=new String(data,start+8,(int)idLen,"UTF-8");
                    exts.put(id,Arrays.copyOfRange(data,
                        start+8+(int)idLen,start+(int)len));
                }
            }else if(type.equals("SQLi")){
                sql=Arrays.copyOfRange(data,start,start+(int)len);
            }
            pos=start+(int)len;
        }
        if(sql==null) throw new IOException("CSP file has no database chunk");
        File dbFile=new File(tmpDir,"csp_import.db");
        try(FileOutputStream fos=new FileOutputStream(dbFile)){ fos.write(sql); }
        SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getPath(),null,
            SQLiteDatabase.OPEN_READONLY);
        try{
            int W=0,H=0,rootId=0;
            try(Cursor c=db.rawQuery("SELECT CanvasWidth,CanvasHeight,"
                    +"CanvasResolution,CanvasRootFolder,CanvasUnit FROM Canvas",null)){
                if(c.moveToFirst()){
                    double cw=c.getDouble(0), ch=c.getDouble(1), res=c.getDouble(2);
                    int unit=c.getInt(4);
                    rootId=c.getInt(3);
                    if(unit==1&&res>0){ // cm
                        W=(int)Math.round(cw/2.54*res);
                        H=(int)Math.round(ch/2.54*res);
                    }else if(unit==2&&res>0){ // mm
                        W=(int)Math.round(cw/25.4*res);
                        H=(int)Math.round(ch/25.4*res);
                    }else{ W=(int)Math.round(cw); H=(int)Math.round(ch); }
                }
            }
            if(W<=0||H<=0) throw new IOException("CSP canvas size not found");
            PsdCodec.Doc doc=new PsdCodec.Doc();
            doc.width=W; doc.height=H;
            try(Cursor c=db.rawQuery(
                    "SELECT ImageData FROM CanvasPreview LIMIT 1",null)){
                if(c.moveToFirst()&&!c.isNull(0)) doc.previewPng=c.getBlob(0);
            }catch(Exception e){}
            // mipmap -> base offscreen; offscreen -> attribute + ext id
            HashMap<Integer,Integer> mipmapBase=new HashMap<>();
            try(Cursor c=db.rawQuery(
                    "SELECT MainId,BaseMipmapInfo FROM Mipmap",null)){
                while(c.moveToNext()) mipmapBase.put(c.getInt(0),c.getInt(1));
            }
            HashMap<Integer,Integer> infoOff=new HashMap<>();
            try(Cursor c=db.rawQuery(
                    "SELECT MainId,Offscreen FROM MipmapInfo",null)){
                while(c.moveToNext()) infoOff.put(c.getInt(0),c.getInt(1));
            }
            HashMap<Integer,byte[]> offAttr=new HashMap<>();
            HashMap<Integer,String> offExt=new HashMap<>();
            try(Cursor c=db.rawQuery(
                    "SELECT MainId,Attribute,BlockData FROM Offscreen",null)){
                while(c.moveToNext()){
                    offAttr.put(c.getInt(0),c.getBlob(1));
                    byte[] bd=c.getBlob(2);
                    if(bd!=null) offExt.put(c.getInt(0),new String(bd,"UTF-8"));
                }
            }
            HashMap<Integer,LayerRow> rows=new HashMap<>();
            try(Cursor c=db.rawQuery("SELECT MainId,LayerName,LayerType,"
                    +"LayerFolder,LayerVisibility,LayerClip,LayerNextIndex,"
                    +"LayerFirstChildIndex,LayerRenderMipmap,LayerLayerMaskMipmap,"
                    +"LayerOpacity,LayerOffsetX,LayerOffsetY,DrawColorMainRed,"
                    +"DrawColorMainGreen,DrawColorMainBlue,DrawColorEnable "
                    +"FROM Layer",null)){
                while(c.moveToNext()){
                    LayerRow r=new LayerRow();
                    r.id=c.getInt(0);
                    r.name=c.isNull(1)?"":c.getString(1);
                    r.type=c.getInt(2); r.folder=c.getInt(3);
                    r.vis=c.getInt(4); r.clip=c.getInt(5);
                    r.next=c.getInt(6); r.firstChild=c.getInt(7);
                    r.renderMipmap=c.getInt(8); r.maskMipmap=c.getInt(9);
                    r.opacity=Math.max(0,Math.min(1,c.getInt(10)/256f));
                    r.offX=c.getInt(11); r.offY=c.getInt(12);
                    r.drawR=c.getLong(13); r.drawG=c.getLong(14);
                    r.drawB=c.getLong(15); r.drawEnable=c.getInt(16);
                    rows.put(r.id,r);
                }
            }
            LayerRow root=rows.get(rootId);
            if(root==null){
                // fall back: folder with no parent reference, else all layers
                for(LayerRow r:rows.values())
                    if(r.folder!=0&&r.type==256){ root=r; break; }
            }
            if(root==null) throw new IOException("CSP layer tree not found");
            doc.layers=readChildren(root,rows,mipmapBase,infoOff,offAttr,
                offExt,exts,W,H,new HashSet<>());
            PsdCodec.bakeMasks(doc.layers,W,H);
            return doc;
        }finally{ db.close(); }
    }
    static ArrayList<PsdCodec.LayerData> readChildren(LayerRow parent,
            HashMap<Integer,LayerRow> rows,
            HashMap<Integer,Integer> mipmapBase,
            HashMap<Integer,Integer> infoOff,
            HashMap<Integer,byte[]> offAttr,
            HashMap<Integer,String> offExt,
            HashMap<String,byte[]> exts,int W,int H,HashSet<Integer> seen)
            throws IOException {
        ArrayList<PsdCodec.LayerData> bottomFirst=new ArrayList<>();
        int id=parent.firstChild;
        while(id!=0&&rows.containsKey(id)&&seen.add(id)){
            LayerRow r=rows.get(id);
            PsdCodec.LayerData l=new PsdCodec.LayerData();
            l.name=r.name==null||r.name.isEmpty()?"Layer":r.name;
            l.visible=(r.vis&1)!=0;
            l.opacity=r.opacity;
            l.clip=r.clip!=0;
            l.folder=r.folder!=0;
            if(r.maskMipmap!=0){
                int[] mask=decodeMipmap(r.maskMipmap,true,mipmapBase,infoOff,
                    offAttr,offExt,exts,W,H);
                if(mask!=null){
                    l.maskLeft=0; l.maskTop=0; l.maskWidth=W; l.maskHeight=H;
                    l.mask=new byte[W*H];
                    for(int i=0;i<W*H;i++) l.mask[i]=(byte)mask[i];
                }
            }
            if(l.folder){
                l.children=readChildren(r,rows,mipmapBase,infoOff,offAttr,
                    offExt,exts,W,H,seen);
            }else if(r.type==1584||r.drawEnable!=0){
                // Paper / monochrome fill layer: rasterise the fill colour
                int rr=comp(r.drawR), gg=comp(r.drawG), bb=comp(r.drawB);
                l.left=0; l.top=0; l.width=W; l.height=H;
                l.argb=new int[W*H];
                Arrays.fill(l.argb,0xFF000000|(rr<<16)|(gg<<8)|bb);
            }else{
                int[] px=decodeMipmap(r.renderMipmap,false,mipmapBase,infoOff,
                    offAttr,offExt,exts,W,H);
                l.left=0; l.top=0; l.width=W; l.height=H;
                l.argb=px!=null?px:new int[W*H];
                // crop to content for a sensible editor box
                PsdCodec.LayerData cropped=PsdCodec.cropped(l,W,H);
                cropped.name=l.name; cropped.visible=l.visible;
                cropped.opacity=l.opacity; cropped.clip=l.clip;
                cropped.mask=l.mask; cropped.maskLeft=l.maskLeft;
                cropped.maskTop=l.maskTop; cropped.maskWidth=l.maskWidth;
                cropped.maskHeight=l.maskHeight;
                l=cropped;
                if(l.width==0){ l.width=1; l.height=1; l.argb=new int[1]; }
            }
            bottomFirst.add(l);
            id=r.next;
        }
        ArrayList<PsdCodec.LayerData> topFirst=new ArrayList<>();
        for(int i=bottomFirst.size()-1;i>=0;i--) topFirst.add(bottomFirst.get(i));
        return topFirst;
    }
    static int comp(long v){
        if(v>255) return (int)(v>>>24)&255;
        return (int)v&255;
    }
    static int[] decodeMipmap(int mipmapId,boolean mask,
            HashMap<Integer,Integer> mipmapBase,
            HashMap<Integer,Integer> infoOff,
            HashMap<Integer,byte[]> offAttr,
            HashMap<Integer,String> offExt,
            HashMap<String,byte[]> exts,int W,int H) throws IOException {
        Integer info=mipmapBase.get(mipmapId);
        if(info==null) return null;
        Integer off=infoOff.get(info);
        if(off==null) return null;
        byte[] attr=offAttr.get(off);
        String extId=offExt.get(off);
        byte[] payload=extId!=null?exts.get(extId):null;
        if(payload==null) return null;
        int ow=W, oh=H;
        if(attr!=null&&attr.length>=50){
            // Parameter ints start after header(16)+name len(4)+name(18)
            ow=be32(attr,38); oh=be32(attr,42);
            if(ow<=0||oh<=0||ow>30000||oh>30000){ ow=W; oh=H; }
        }
        int[] px=decodeBlockData(payload,ow,oh,mask);
        if(ow==W&&oh==H) return px;
        int[] out=new int[W*H];
        for(int y=0;y<Math.min(H,oh);y++)
            System.arraycopy(px,y*ow,out,y*W,Math.min(W,ow));
        return out;
    }
}
