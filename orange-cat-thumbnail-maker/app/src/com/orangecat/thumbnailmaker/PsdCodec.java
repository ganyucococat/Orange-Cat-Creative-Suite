package com.orangecat.thumbnailmaker;

import java.io.*;
import java.util.*;
import java.util.zip.Inflater;

// Layered PSD reader/writer with folder (lsct) and layer-mask support,
// modelled on a real Clip Studio Paint PSD export (PSD_Sample.psd):
// bottom-to-top records, </Layer set> bounding divider, children, then
// the folder header (carrying the mask channel -2 for a masked folder).
// Pure Java (pixels as ARGB ints) so it can be unit-tested off-device.
// Layer lists are topmost-first, matching the editor.
// Import rules: a folder WITH a mask becomes a Window, a folder
// WITHOUT a mask becomes a Gallery (handled by the caller); clipping
// masks and ordinary layer masks are baked into the raster alpha here.
public class PsdCodec {
    public static class LayerData {
        public String name="Layer";
        public boolean visible=true;
        public float opacity=1f;
        public int left=0, top=0, width=0, height=0;
        public int[] argb=new int[0]; // width*height, row-major
        public boolean folder=false;
        public ArrayList<LayerData> children=new ArrayList<>(); // topmost first
        // folder/layer mask (greyscale plane), null when none
        public int maskLeft=0, maskTop=0, maskWidth=0, maskHeight=0;
        public byte[] mask=null;
        public boolean clip=false; // clipping mask (baked on read)
    }
    public static class Doc {
        public int width, height;
        public ArrayList<LayerData> layers=new ArrayList<>(); // topmost first
        public int[] composite; // width*height ARGB, may be null on read
        public byte[] previewPng; // CSP CanvasPreview, may be null
    }

    // ---------- writing ----------
    static void w16(OutputStream o,int v) throws IOException {
        o.write((v>>8)&255); o.write(v&255); }
    static void w32(OutputStream o,long v) throws IOException {
        o.write((int)(v>>24)&255); o.write((int)(v>>16)&255);
        o.write((int)(v>>8)&255); o.write((int)v&255); }
    static void wStr(OutputStream o,String s) throws IOException {
        o.write(s.getBytes("ISO-8859-1")); }

    static byte[] packBits(byte[] row){
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        int i=0, n=row.length;
        while(i<n){
            int run=1;
            while(i+run<n&&run<128&&row[i+run]==row[i]) run++;
            if(run>=3){
                o.write(257-run); o.write(row[i]); i+=run;
            }else{
                int start=i; i+=run;
                while(i<n&&i-start<128){
                    int r=1;
                    while(i+r<n&&r<3&&row[i+r]==row[i]) r++;
                    if(r>=3) break;
                    i+=r;
                }
                int len=Math.min(128,i-start);
                o.write(len-1); o.write(row,start,len);
                i=start+len;
            }
        }
        return o.toByteArray();
    }
    static byte[] channelRle(byte[] plane,int w,int h) throws IOException {
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        w16(o,1); // RLE
        byte[][] rows=new byte[h][];
        for(int y=0;y<h;y++){
            byte[] row=Arrays.copyOfRange(plane,y*w,(y+1)*w);
            rows[y]=packBits(row);
            w16(o,rows[y].length);
        }
        for(byte[] r:rows) o.write(r);
        return o.toByteArray();
    }
    static byte[] plane(int[] argb,int w,int h,int shift){
        byte[] p=new byte[w*h];
        for(int i=0;i<w*h&&i<argb.length;i++) p[i]=(byte)(argb[i]>>shift);
        return p;
    }
    // Crop a full-canvas layer to its non-transparent bounds (children and
    // top-level raster layers are rendered full-canvas by the caller).
    static LayerData cropped(LayerData l,int cw,int ch){
        if(l.folder||l.width!=cw||l.height!=ch||l.left!=0||l.top!=0) return l;
        int x0=cw,y0=ch,x1=-1,y1=-1;
        for(int y=0;y<ch;y++) for(int x=0;x<cw;x++){
            int idx=y*cw+x;
            if(idx<l.argb.length&&((l.argb[idx]>>>24)!=0)){
                if(x<x0)x0=x; if(x>x1)x1=x; if(y<y0)y0=y; if(y>y1)y1=y;
            }
        }
        LayerData r=new LayerData();
        r.name=l.name; r.visible=l.visible; r.opacity=l.opacity;
        r.folder=l.folder; r.children=l.children; r.clip=l.clip;
        r.mask=l.mask; r.maskLeft=l.maskLeft; r.maskTop=l.maskTop;
        r.maskWidth=l.maskWidth; r.maskHeight=l.maskHeight;
        if(x1<0){ r.left=0; r.top=0; r.width=0; r.height=0; r.argb=new int[0]; return r; }
        r.left=x0; r.top=y0; r.width=x1-x0+1; r.height=y1-y0+1;
        r.argb=new int[r.width*r.height];
        for(int y=0;y<r.height;y++)
            System.arraycopy(l.argb,(y0+y)*cw+x0,r.argb,y*r.width,r.width);
        return r;
    }

    static class Rec {
        LayerData l; int lsct=0; // 1 folder header, 3 bounding divider
        byte[][] chData; int[] chIds;
    }
    static void flatten(ArrayList<LayerData> topFirst,int W,int H,
            ArrayList<Rec> out) throws IOException {
        // file order is bottom-to-top
        for(int i=topFirst.size()-1;i>=0;i--){
            LayerData l=topFirst.get(i);
            if(l.folder){
                Rec div=new Rec(); div.lsct=3;
                div.l=new LayerData(); div.l.name="</Layer set>";
                div.l.visible=false; div.l.opacity=0;
                out.add(div);
                flatten(l.children,W,H,out);
                Rec head=new Rec(); head.lsct=1; head.l=l;
                out.add(head);
            }else{
                Rec r=new Rec(); r.l=cropped(l,W,H);
                out.add(r);
            }
        }
    }
    static void addBlock(ByteArrayOutputStream extra,String key,byte[] body)
            throws IOException {
        wStr(extra,"8BIM"); wStr(extra,key); w32(extra,body.length);
        extra.write(body);
        if(body.length%2==1) extra.write(0);
    }
    public static byte[] write(Doc doc) throws IOException {
        int W=doc.width, H=doc.height;
        ArrayList<Rec> recs=new ArrayList<>();
        flatten(doc.layers,W,H,recs);
        int[] shifts={24,16,8,0};
        // pre-encode channels
        for(Rec r:recs){
            LayerData l=r.l;
            if(r.lsct!=0){
                int nch=(l.mask!=null)?5:4;
                r.chIds=new int[nch]; r.chData=new byte[nch][];
                int[] ids={-1,0,1,2};
                for(int c=0;c<4;c++){ r.chIds[c]=ids[c];
                    r.chData[c]=new byte[]{0,0}; }
                if(l.mask!=null){
                    r.chIds[4]=-2;
                    r.chData[4]=channelRle(l.mask,l.maskWidth,l.maskHeight);
                }
            }else{
                r.chIds=new int[]{-1,0,1,2};
                r.chData=new byte[4][];
                for(int c=0;c<4;c++)
                    r.chData[c]=channelRle(
                        plane(l.argb,l.width,l.height,shifts[c]),
                        l.width,l.height);
            }
        }
        ByteArrayOutputStream li=new ByteArrayOutputStream();
        w16(li,recs.size()); // positive, like the CSP sample
        for(Rec r:recs){
            LayerData l=r.l;
            if(r.lsct!=0){ w32(li,0); w32(li,0); w32(li,0); w32(li,0); }
            else{
                w32(li,l.top); w32(li,l.left);
                w32(li,l.top+l.height); w32(li,l.left+l.width);
            }
            w16(li,r.chIds.length);
            for(int c=0;c<r.chIds.length;c++){
                w16(li,r.chIds[c]); w32(li,r.chData[c].length); }
            wStr(li,"8BIM"); wStr(li,"norm");
            li.write(Math.max(0,Math.min(255,Math.round(l.opacity*255))));
            li.write(0); // clipping
            li.write(l.visible?0:2); // flags: bit1 = hidden (CSP sample)
            li.write(0); // filler
            ByteArrayOutputStream extra=new ByteArrayOutputStream();
            if(l.mask!=null){
                w32(extra,20);
                w32(extra,l.maskTop); w32(extra,l.maskLeft);
                w32(extra,l.maskTop+l.maskHeight);
                w32(extra,l.maskLeft+l.maskWidth);
                extra.write(0); extra.write(0); extra.write(0); extra.write(0);
            }else w32(extra,0);
            w32(extra,0); // blending ranges
            String nm=l.name==null?"Layer":l.name;
            byte[] nb=nm.getBytes("ISO-8859-1");
            int nameLen=Math.min(255,nb.length);
            extra.write(nameLen); extra.write(nb,0,nameLen);
            int pad=(4-((1+nameLen)%4))%4;
            for(int k=0;k<pad;k++) extra.write(0);
            if(r.lsct!=0){
                ByteArrayOutputStream lsct=new ByteArrayOutputStream();
                w32(lsct,r.lsct); wStr(lsct,"8BIM"); wStr(lsct,"norm");
                addBlock(extra,"lsct",lsct.toByteArray());
            }
            addBlock(extra,"lspf",new byte[4]);
            ByteArrayOutputStream luni=new ByteArrayOutputStream();
            w32(luni,nm.length());
            for(char ch:nm.toCharArray()) w16(luni,ch);
            addBlock(extra,"luni",luni.toByteArray());
            ByteArrayOutputStream tsly=new ByteArrayOutputStream();
            w32(tsly,r.lsct==3?0:1);
            addBlock(extra,"tsly",tsly.toByteArray());
            byte[] eb=extra.toByteArray();
            w32(li,eb.length); li.write(eb);
        }
        for(Rec r:recs) for(byte[] c:r.chData) li.write(c);
        byte[] liBytes=li.toByteArray();
        if(liBytes.length%2==1) liBytes=Arrays.copyOf(liBytes,liBytes.length+1);

        ByteArrayOutputStream o=new ByteArrayOutputStream();
        wStr(o,"8BPS"); w16(o,1);
        o.write(new byte[6]);
        w16(o,3); w32(o,H); w32(o,W); w16(o,8); w16(o,3); // RGB, 8-bit
        w32(o,0); // colour mode data
        w32(o,0); // image resources
        ByteArrayOutputStream lm=new ByteArrayOutputStream();
        w32(lm,liBytes.length); lm.write(liBytes);
        w32(lm,0); // global layer mask info
        byte[] lmBytes=lm.toByteArray();
        w32(o,lmBytes.length); o.write(lmBytes);
        // composite image data, RLE, planar RGB
        int[] comp=doc.composite!=null?doc.composite:new int[W*H];
        w16(o,1);
        byte[][][] compRows=new byte[3][][];
        int[] compShifts={16,8,0};
        for(int c=0;c<3;c++){
            byte[] pl=plane(comp,W,H,compShifts[c]);
            compRows[c]=new byte[H][];
            for(int y=0;y<H;y++){
                compRows[c][y]=packBits(Arrays.copyOfRange(pl,y*W,(y+1)*W));
                w16(o,compRows[c][y].length);
            }
        }
        for(int c=0;c<3;c++) for(byte[] r:compRows[c]) o.write(r);
        return o.toByteArray();
    }

    // ---------- reading ----------
    static class Rd {
        final byte[] b; int p=0;
        Rd(byte[] b){ this.b=b; }
        int u8() throws IOException { if(p>=b.length) throw new EOFException();
            return b[p++]&255; }
        int i8() throws IOException { return (byte)u8(); }
        int u16() throws IOException { return (u8()<<8)|u8(); }
        int i16() throws IOException { return (short)u16(); }
        long u32() throws IOException {
            return ((long)u8()<<24)|((long)u8()<<16)|((long)u8()<<8)|u8(); }
        int i32() throws IOException { return (int)u32(); }
        String str(int n) throws IOException {
            if(p+n>b.length) throw new EOFException();
            String s=new String(b,p,n,"ISO-8859-1"); p+=n; return s; }
        void skip(long n) throws IOException {
            if(n<0||p+n>b.length) throw new EOFException("truncated PSD");
            p+=n; }
        byte[] bytes(int n) throws IOException {
            if(n<0||p+n>b.length) throw new EOFException();
            byte[] r=Arrays.copyOfRange(b,p,p+n); p+=n; return r; }
    }
    static byte[] unpackBits(Rd r,int expected) throws IOException {
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        while(o.size()<expected){
            int n=r.i8();
            if(n>=0){ o.write(r.bytes(n+1)); }
            else if(n!=-128){ int v=r.u8(); for(int i=0;i<1-n;i++) o.write(v); }
        }
        byte[] a=o.toByteArray();
        return a.length==expected?a:Arrays.copyOf(a,expected);
    }
    static byte[] decodeChannel(Rd r,int len,int w,int h,int depth)
            throws IOException {
        int start=r.p;
        if(len<2||w<=0||h<=0){ r.p=start+Math.max(0,len); return new byte[Math.max(0,w*h)]; }
        int comp=r.u16();
        int bytesPerSample=depth/8;
        int rowBytes=w*bytesPerSample;
        byte[] raw=new byte[rowBytes*h];
        if(comp==0){
            raw=r.bytes(Math.min(raw.length,len-2));
            if(raw.length<rowBytes*h) raw=Arrays.copyOf(raw,rowBytes*h);
        }else if(comp==1){
            int[] counts=new int[h];
            for(int y=0;y<h;y++) counts[y]=r.u16();
            for(int y=0;y<h;y++){
                int rowStart=r.p;
                byte[] row=unpackBits(r,rowBytes);
                System.arraycopy(row,0,raw,y*rowBytes,rowBytes);
                r.p=rowStart+counts[y];
            }
        }else if(comp==2||comp==3){
            byte[] z=r.bytes(len-2);
            Inflater inf=new Inflater();
            inf.setInput(z);
            try{
                int got=0;
                while(got<raw.length){
                    int n=inf.inflate(raw,got,raw.length-got);
                    if(n==0) break; got+=n;
                }
            }catch(Exception e){ throw new IOException("PSD ZIP channel: "+e.getMessage()); }
            inf.end();
            if(comp==3){
                for(int y=0;y<h;y++)
                    for(int x=bytesPerSample;x<rowBytes;x++)
                        raw[y*rowBytes+x]+=raw[y*rowBytes+x-bytesPerSample];
            }
        }else throw new IOException("Unsupported PSD compression "+comp);
        r.p=start+len;
        if(depth==8) return raw;
        byte[] plane=new byte[w*h];
        for(int i=0;i<w*h;i++) plane[i]=raw[i*bytesPerSample];
        return plane;
    }

    static class ReadRec { LayerData l; int[] chIds; int[] chLens; int lsct=0; }
    public static Doc read(byte[] data) throws IOException {
        Rd r=new Rd(data);
        if(!r.str(4).equals("8BPS")) throw new IOException("Not a PSD file");
        int version=r.u16();
        if(version!=1) throw new IOException("PSB (large document) not supported");
        r.skip(6);
        int channels=r.u16();
        int H=r.i32(), W=r.i32();
        int depth=r.u16(), mode=r.u16();
        if(W<=0||H<=0||W>30000||H>30000) throw new IOException("Bad PSD size");
        if(depth!=8&&depth!=16)
            throw new IOException("Only 8/16-bit PSD supported (this is "+depth+"-bit)");
        if(mode!=3&&mode!=1)
            throw new IOException("Only RGB/greyscale PSD supported (colour mode "+mode+")");
        r.skip(r.u32()); // colour mode data
        r.skip(r.u32()); // image resources
        Doc doc=new Doc(); doc.width=W; doc.height=H;
        long lmLen=r.u32();
        int lmEnd=r.p+(int)lmLen;
        ArrayList<LayerData> fileOrder=new ArrayList<>(); // bottom-to-top, flat
        ArrayList<Integer> fileLsct=new ArrayList<>();
        if(lmLen>0){
            long liLen=r.u32();
            if(liLen>0){
                int count=Math.abs(r.i16());
                ArrayList<ReadRec> recs=new ArrayList<>();
                for(int i=0;i<count;i++){
                    ReadRec rec=new ReadRec(); rec.l=new LayerData();
                    int top=r.i32(), left=r.i32(), bottom=r.i32(), right=r.i32();
                    rec.l.top=top; rec.l.left=left;
                    rec.l.width=Math.max(0,right-left);
                    rec.l.height=Math.max(0,bottom-top);
                    int nch=r.u16();
                    rec.chIds=new int[nch]; rec.chLens=new int[nch];
                    for(int c=0;c<nch;c++){ rec.chIds[c]=r.i16(); rec.chLens[c]=r.i32(); }
                    r.skip(4); r.skip(4); // 8BIM + blend key
                    rec.l.opacity=r.u8()/255f;
                    rec.l.clip=r.u8()!=0;
                    int flags=r.u8();
                    rec.l.visible=(flags&2)==0;
                    r.u8(); // filler
                    long extraLen=r.u32();
                    int extraEnd=r.p+(int)extraLen;
                    long maskLen=r.u32();
                    if(maskLen>=16){
                        int mt=r.i32(), ml=r.i32(), mb=r.i32(), mrr=r.i32();
                        rec.l.maskTop=mt; rec.l.maskLeft=ml;
                        rec.l.maskWidth=Math.max(0,mrr-ml);
                        rec.l.maskHeight=Math.max(0,mb-mt);
                        r.skip(maskLen-16);
                    }else r.skip(maskLen);
                    r.skip(r.u32()); // blending ranges
                    int nameLen=r.u8();
                    String name=r.str(nameLen);
                    int pad=(4-((1+nameLen)%4))%4;
                    r.skip(pad);
                    rec.l.name=name.isEmpty()?"Layer":name;
                    while(r.p+12<=extraEnd){
                        String sig=r.str(4);
                        if(!sig.equals("8BIM")&&!sig.equals("8B64")) break;
                        String key=r.str(4);
                        long blen=r.u32();
                        int bEnd=r.p+(int)blen;
                        if(key.equals("luni")&&blen>=4){
                            int chars=r.i32();
                            StringBuilder sb=new StringBuilder();
                            for(int k=0;k<chars&&r.p+2<=bEnd;k++)
                                sb.append((char)r.u16());
                            if(sb.length()>0) rec.l.name=sb.toString();
                        }else if(key.equals("lsct")&&blen>=4){
                            rec.lsct=r.i32();
                        }
                        r.p=bEnd;
                        if(blen%2==1) r.p++;
                    }
                    r.p=extraEnd;
                    recs.add(rec);
                }
                for(ReadRec rec:recs){
                    int w=rec.l.width, h=rec.l.height;
                    byte[] alpha=null,red=null,green=null,blue=null,grey=null;
                    for(int c=0;c<rec.chIds.length;c++){
                        int len=rec.chLens[c];
                        int id=rec.chIds[c];
                        if(id==-2||id==-3){
                            // user layer mask, sized by the mask rectangle
                            if(rec.l.maskWidth>0&&rec.l.maskHeight>0&&len>2)
                                rec.l.mask=decodeChannel(r,len,
                                    rec.l.maskWidth,rec.l.maskHeight,depth);
                            else r.skip(Math.max(0,len));
                            continue;
                        }
                        if(w==0||h==0||len<=2){ r.skip(Math.max(0,len)); continue; }
                        byte[] plane=decodeChannel(r,len,w,h,depth);
                        switch(id){
                            case -1: alpha=plane; break;
                            case 0: if(mode==1) grey=plane; else red=plane; break;
                            case 1: green=plane; break;
                            case 2: blue=plane; break;
                            default: break;
                        }
                    }
                    if(rec.lsct==1||rec.lsct==2){
                        rec.l.folder=true;
                        rec.l.width=0; rec.l.height=0; rec.l.argb=new int[0];
                    }else if(w>0&&h>0){
                        rec.l.argb=new int[w*h];
                        for(int i=0;i<w*h;i++){
                            int a=alpha!=null?alpha[i]&255:255;
                            int rr,gg,bb;
                            if(mode==1){ rr=gg=bb=grey!=null?grey[i]&255:0; }
                            else{
                                rr=red!=null?red[i]&255:0;
                                gg=green!=null?green[i]&255:0;
                                bb=blue!=null?blue[i]&255:0;
                            }
                            rec.l.argb[i]=(a<<24)|(rr<<16)|(gg<<8)|bb;
                        }
                    }
                    fileOrder.add(rec.l);
                    fileLsct.add(rec.lsct);
                }
            }
            r.p=lmEnd;
        }
        // composite (fallback / preview)
        try{
            if(r.p+2<=data.length){
                int comp=r.u16();
                int rowBytes=W*(depth/8);
                byte[][] planes=new byte[channels][];
                if(comp==1){
                    int[][] counts=new int[channels][H];
                    for(int c=0;c<channels;c++)
                        for(int y=0;y<H;y++) counts[c][y]=r.u16();
                    for(int c=0;c<channels;c++){
                        planes[c]=new byte[W*H];
                        for(int y=0;y<H;y++){
                            int rowStart=r.p;
                            byte[] row=unpackBits(r,rowBytes);
                            for(int x=0;x<W;x++)
                                planes[c][y*W+x]=row[x*(depth/8)];
                            r.p=rowStart+counts[c][y];
                        }
                    }
                }else if(comp==0){
                    for(int c=0;c<channels;c++){
                        planes[c]=new byte[W*H];
                        for(int i=0;i<W*H;i++){
                            planes[c][i]=(byte)r.u8();
                            r.skip(depth/8-1);
                        }
                    }
                }
                if(channels>0&&planes[0]!=null){
                    doc.composite=new int[W*H];
                    for(int i=0;i<W*H;i++){
                        int a=channels>3?planes[3][i]&255:255;
                        int rr,gg,bb;
                        if(mode==1){ rr=gg=bb=planes[0][i]&255;
                            if(channels>1) a=planes[1][i]&255; }
                        else{
                            rr=planes[0][i]&255;
                            gg=channels>1?planes[1][i]&255:0;
                            bb=channels>2?planes[2][i]&255:0;
                        }
                        doc.composite[i]=(a<<24)|(rr<<16)|(gg<<8)|bb;
                    }
                }
            }
        }catch(Exception e){ /* composite optional */ }
        doc.layers=buildTree(fileOrder,fileLsct,W,H);
        bakeMasks(doc.layers,W,H);
        return doc;
    }

    // Flat bottom-to-top records -> topmost-first tree. A divider (lsct 3)
    // opens a folder's children; the folder header (lsct 1/2) closes it.
    static ArrayList<LayerData> buildTree(ArrayList<LayerData> flat,
            ArrayList<Integer> lsct,int W,int H){
        ArrayDeque<ArrayList<LayerData>> stack=new ArrayDeque<>();
        stack.push(new ArrayList<>()); // bottom-to-top accumulator
        for(int i=0;i<flat.size();i++){
            LayerData l=flat.get(i); int t=lsct.get(i);
            if(t==3){
                stack.push(new ArrayList<>());
            }else if(t==1||t==2){
                ArrayList<LayerData> kids=stack.size()>1?stack.pop()
                    :new ArrayList<>();
                // kids accumulated bottom-to-top; store topmost-first
                for(int k=kids.size()-1;k>=0;k--) l.children.add(kids.get(k));
                stack.peek().add(l);
            }else{
                if(l.width>0&&l.height>0) stack.peek().add(l);
            }
        }
        while(stack.size()>1){
            ArrayList<LayerData> kids=stack.pop();
            stack.peek().addAll(kids);
        }
        ArrayList<LayerData> bottomFirst=stack.pop();
        ArrayList<LayerData> topFirst=new ArrayList<>();
        for(int i=bottomFirst.size()-1;i>=0;i--) topFirst.add(bottomFirst.get(i));
        return topFirst;
    }

    // Bake ordinary layer masks and clipping masks into raster alpha.
    // Folder masks are kept (they mark a Window). Clipping: a clipped
    // layer's alpha is multiplied by the alpha of the nearest
    // non-clipped layer below it in the same parent.
    static void bakeMasks(ArrayList<LayerData> topFirst,int W,int H){
        LayerData base=null;
        for(int i=topFirst.size()-1;i>=0;i--){
            LayerData l=topFirst.get(i);
            if(l.folder){
                bakeMasks(l.children,W,H);
                if(!l.clip) base=l;
                continue;
            }
            if(l.mask!=null){
                for(int y=0;y<l.height;y++) for(int x=0;x<l.width;x++){
                    int mx=l.left+x-l.maskLeft, my=l.top+y-l.maskTop;
                    int mv=(mx>=0&&my>=0&&mx<l.maskWidth&&my<l.maskHeight
                        &&my*l.maskWidth+mx<l.mask.length)
                        ?l.mask[my*l.maskWidth+mx]&255:0;
                    int idx=y*l.width+x;
                    int a=(l.argb[idx]>>>24)*mv/255;
                    l.argb[idx]=(a<<24)|(l.argb[idx]&0xFFFFFF);
                }
                l.mask=null; l.maskWidth=0; l.maskHeight=0;
            }
            if(l.clip&&base!=null&&!base.folder){
                for(int y=0;y<l.height;y++) for(int x=0;x<l.width;x++){
                    int bx=l.left+x-base.left, by=l.top+y-base.top;
                    int ba=(bx>=0&&by>=0&&bx<base.width&&by<base.height)
                        ?base.argb[by*base.width+bx]>>>24:0;
                    int idx=y*l.width+x;
                    int a=(l.argb[idx]>>>24)*ba/255;
                    l.argb[idx]=(a<<24)|(l.argb[idx]&0xFFFFFF);
                }
            }
            if(!l.clip) base=l;
        }
    }
}
