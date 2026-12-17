package com.orangecat.artworkorganiser;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
/** Shared thumbnail extraction (main app + home-screen widget):
 * .clip CanvasPreview PNG, .psd embedded thumbnail/composite, images. */
public class ThumbUtil {
static Context appCtx;
static String extOf(File f){ if(f==null) return ""; String n=f.getName(); int d=n.lastIndexOf('.'); return d>0?n.substring(d+1):""; }
static byte[] readAll(InputStream in) throws IOException { ByteArrayOutputStream o=new ByteArrayOutputStream(); byte[] b=new byte[65536]; int n; while((n=in.read(b))>0) o.write(b,0,n); in.close(); return o.toByteArray(); }
static String sha(String s){ try{ byte[] d=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); StringBuilder sb=new StringBuilder(); for(byte x:d) sb.append(String.format("%02x",x)); return sb.toString(); }catch(Exception e){ return String.valueOf(s.hashCode()); } }
static String thumbKey(File f){ return f.getAbsolutePath()+"|"+f.lastModified()+"|"+f.length(); }
public static Bitmap makeThumb(Context ctx, File f, int maxPx) { appCtx=ctx.getApplicationContext(); return makeThumbInner(f,maxPx); }
static Bitmap makeThumbInner(File f, int maxPx) {
    try {
        String e = extOf(f).toLowerCase();
        if (e.equals("clip")) {
            byte[] png = clipPreviewPng(f);
            return png == null ? null : decodeScaled(png, maxPx);
        }
        if (e.equals("psd")) {
            byte[] jpg = psdThumbnailJpeg(f);
            if (jpg != null) {
                Bitmap b = decodeScaled(jpg, maxPx);
                return b == null ? null : swapRB(b); // PSD thumbs store BGR
            }
            return psdComposite(f, maxPx);
        }
        if (Arrays.asList("png","jpg","jpeg","webp","gif","bmp","heic","heif").contains(e)) {
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            o.inSampleSize = sample(o.outWidth, o.outHeight, maxPx);
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        }
    } catch (Exception ignored) {}
    return null;
}
static Bitmap swapRB(Bitmap b) {
    Bitmap out = b.copy(Bitmap.Config.ARGB_8888, true);
    int w = out.getWidth(), h = out.getHeight();
    int[] px = new int[w * h];
    out.getPixels(px, 0, w, 0, 0, w, h);
    for (int i = 0; i < px.length; i++) {
        int c = px[i];
        px[i] = (c & 0xFF00FF00) | ((c & 0x00FF0000) >> 16) | ((c & 0x000000FF) << 16);
    }
    out.setPixels(px, 0, w, 0, 0, w, h);
    return out;
}
static int sample(int w, int h, int max) {
    int s = 1; while (w / (s * 2) >= max && h / (s * 2) >= max) s *= 2; return s;
}
static Bitmap decodeScaled(byte[] data, int maxPx) {
    BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(data, 0, data.length, o);
    o.inSampleSize = sample(o.outWidth, o.outHeight, maxPx);
    o.inJustDecodeBounds = false;
    return BitmapFactory.decodeByteArray(data, 0, data.length, o);
}

/** .clip canvas preview: CHNKSQLi embedded SQLite -> CanvasPreview.ImageData PNG. */
static byte[] clipPreviewPng(File f) {
    File cacheDir = new File(appCtx.getCacheDir(), "clipthumbs"); cacheDir.mkdirs();
    File cached = new File(cacheDir, sha(thumbKey(f)) + ".png");
    if (cached.isFile()) {
        try { return readAll(new FileInputStream(cached)); } catch (Exception ignored) {}
    }
    File tmpDb = null;
    try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
        long[] found = findSqlChunk(raf, f.length());
        if (found == null) return null;
        tmpDb = File.createTempFile("clip", ".db", appCtx.getCacheDir());
        try (FileOutputStream out = new FileOutputStream(tmpDb)) {
            raf.seek(found[0]);
            byte[] buf = new byte[65536]; long left = found[1];
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;
                out.write(buf, 0, n); left -= n;
            }
        }
        SQLiteDatabase db = SQLiteDatabase.openDatabase(tmpDb.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READONLY);
        byte[] png = null;
        try (Cursor c = db.rawQuery(
                "SELECT ImageData FROM CanvasPreview ORDER BY ImageWidth DESC LIMIT 1", null)) {
            if (c.moveToFirst()) png = c.getBlob(0);
        } finally { db.close(); }
        if (png != null && png.length > 8) {
            try (FileOutputStream out = new FileOutputStream(cached)) { out.write(png); }
            catch (Exception ignored) {}
        }
        return png;
    } catch (Exception e) {
        return null;
    } finally {
        if (tmpDb != null) tmpDb.delete();
    }
}
static long[] findSqlChunk(RandomAccessFile raf, long len) throws IOException {
    long pos = 24;
    byte[] hdr = new byte[16];
    for (int i = 0; i < 10000 && pos + 16 <= len; i++) {
        raf.seek(pos); raf.readFully(hdr);
        if (!(hdr[0] == 'C' && hdr[1] == 'H' && hdr[2] == 'N' && hdr[3] == 'K')) break;
        String type = new String(hdr, 4, 4, StandardCharsets.US_ASCII);
        long size = 0; for (int k = 8; k < 16; k++) size = (size << 8) | (hdr[k] & 0xffL);
        if (type.equals("SQLi")) return new long[]{pos + 16, size};
        if (size < 0 || pos + 16 + size > len + 16) break;
        pos = pos + 16 + size;
    }
    byte[] sig = "CHNKSQLi".getBytes(StandardCharsets.US_ASCII);
    byte[] buf = new byte[1 << 20]; long base = 0; int carry = 0;
    raf.seek(0);
    while (base < len) {
        int n = raf.read(buf, carry, buf.length - carry);
        if (n < 0) break;
        int total = carry + n;
        for (int i = 0; i + 16 <= total; i++) {
            boolean m = true;
            for (int k = 0; k < 8; k++) if (buf[i + k] != sig[k]) { m = false; break; }
            if (m) {
                long size = 0; for (int k = 8; k < 16; k++) size = (size << 8) | (buf[i + k] & 0xffL);
                return new long[]{base - carry + i + 16, size};
            }
        }
        carry = Math.min(16, total);
        System.arraycopy(buf, total - carry, buf, 0, carry);
        base += n;
    }
    return null;
}

/** PSD embedded thumbnail: image resource 1036 (or 1033), JPEG after 28-byte header. */
static byte[] psdThumbnailJpeg(File f) {
    try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
        byte[] hdr = new byte[26]; raf.readFully(hdr);
        if (!(hdr[0] == '8' && hdr[1] == 'B' && hdr[2] == 'P' && hdr[3] == 'S')) return null;
        long pos = 26;
        long cm = readU32(raf, pos); pos += 4 + cm;
        long irLen = readU32(raf, pos); pos += 4;
        long end = pos + irLen;
        while (pos + 12 <= end) {
            raf.seek(pos);
            byte[] sig = new byte[4]; raf.readFully(sig);
            int uid = raf.readUnsignedShort();
            int nameLen = raf.readUnsignedByte();
            pos += 4 + 2 + 1 + nameLen;
            if ((1 + nameLen) % 2 == 1) pos += 1;
            long size = readU32(raf, pos); pos += 4;
            if ((uid == 1036 || uid == 1033) && size > 28) {
                raf.seek(pos);
                int format = raf.readInt();
                if (format == 1) { // kJpegRGB
                    raf.seek(pos + 28);
                    byte[] jpg = new byte[(int) (size - 28)];
                    raf.readFully(jpg);
                    return jpg;
                }
            }
            pos += size + (size % 2);
        }
    } catch (Exception ignored) {}
    return null;
}
static long readU32(RandomAccessFile raf, long pos) throws IOException {
    raf.seek(pos);
    return raf.readInt() & 0xffffffffL;
}
/** PSD composite fallback: 8-bit RGB/grey, raw or PackBits RLE, downscaled. */
static Bitmap psdComposite(File f, int maxPx) {
    try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
        byte[] hdr = new byte[26]; raf.readFully(hdr);
        if (!(hdr[0] == '8' && hdr[1] == 'B' && hdr[2] == 'P' && hdr[3] == 'S')) return null;
        int channels = ((hdr[12] & 0xff) << 8) | (hdr[13] & 0xff);
        int h = readBE32(hdr, 14), w = readBE32(hdr, 18);
        int depth = ((hdr[22] & 0xff) << 8) | (hdr[23] & 0xff);
        int mode = ((hdr[24] & 0xff) << 8) | (hdr[25] & 0xff);
        if (depth != 8 || (mode != 3 && mode != 1) || w <= 0 || h <= 0) return null;
        long pos = 26;
        pos += 4 + readU32(raf, pos);          // colour mode data
        pos += 4 + readU32(raf, pos);          // image resources
        pos += 4 + readU32(raf, pos);          // layer/mask info
        raf.seek(pos);
        int compression = raf.readUnsignedShort(); pos += 2;
        int step = Math.max(1, Math.max(w, h) / maxPx);
        int ow = Math.max(1, w / step), oh = Math.max(1, h / step);
        int[] pixels = new int[ow * oh];
        Arrays.fill(pixels, 0xFFFFFFFF);
        int useCh = Math.min(channels, mode == 3 ? 3 : 1);
        if (compression == 0) {
            for (int ch = 0; ch < useCh; ch++) {
                for (int y = 0; y < h; y++) {
                    raf.seek(pos + ((long) ch * h + y) * w);
                    byte[] line = new byte[w]; raf.readFully(line);
                    if (y % step != 0) continue;
                    int oy = y / step;
                    for (int x = 0; x < w; x += step) {
                        int v = line[x] & 0xff, idx = oy * ow + x / step;
                        if (mode == 1) pixels[idx] = 0xFF000000 | (v << 16) | (v << 8) | v;
                        else pixels[idx] = (pixels[idx] & ~(0xff << (16 - ch * 8)))
                                | (v << (16 - ch * 8)) | 0xFF000000;
                    }
                }
            }
        } else if (compression == 1) {
            // PackBits: row byte counts for all channels first
            raf.seek(pos);
            int[] counts = new int[channels * h];
            for (int i = 0; i < counts.length; i++) counts[i] = raf.readUnsignedShort();
            long dataPos = pos + (long) counts.length * 2;
            for (int ch = 0; ch < useCh; ch++) {
                long p = dataPos;
                for (int c = 0; c < ch; c++)
                    for (int y = 0; y < h; y++) p += counts[c * h + y];
                for (int y = 0; y < h; y++) {
                    int cnt = counts[ch * h + y];
                    raf.seek(p);
                    byte[] enc = new byte[cnt]; raf.readFully(enc);
                    p += cnt;
                    if (y % step != 0) continue;
                    byte[] line = unpackBits(enc, w);
                    int oy = y / step;
                    for (int x = 0; x < w; x += step) {
                        int v = line[x] & 0xff, idx = oy * ow + x / step;
                        if (mode == 1) pixels[idx] = 0xFF000000 | (v << 16) | (v << 8) | v;
                        else pixels[idx] = (pixels[idx] & ~(0xff << (16 - ch * 8)))
                                | (v << (16 - ch * 8)) | 0xFF000000;
                    }
                }
            }
        } else return null;
        return Bitmap.createBitmap(pixels, ow, oh, Bitmap.Config.ARGB_8888);
    } catch (Exception e) {
        return null;
    }
}
static int readBE32(byte[] b, int o) {
    return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16)
            | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
}
static byte[] unpackBits(byte[] enc, int w) {
    byte[] out = new byte[w];
    int i = 0, o = 0;
    while (i < enc.length && o < w) {
        int n = enc[i++];
        if (n >= 0) {
            int c = Math.min(n + 1, w - o);
            System.arraycopy(enc, i, out, o, c);
            i += n + 1; o += c;
        } else if (n != -128) {
            int c = Math.min(-n + 1, w - o);
            byte v = enc[i++];
            Arrays.fill(out, o, o + c, v);
            o += c;
        }
    }
    return out;
}

}
