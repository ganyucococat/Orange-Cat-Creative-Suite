package com.orangecat.artworkorganiser;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.widget.Toast;

import java.io.File;
import java.util.Arrays;

/** Opening artwork files, shared by the main app and the home-screen
 * widget. Synced with CSP Organiser 0.05's CSP-open fix: content:// URI
 * from FileServeProvider (read+write grant so CSP can save back; file://
 * is blocked at targetSdk 34), targeted at the installed CSP package
 * (Galaxy Store jp.co.celsys.clipstudiopaint.galaxystore, then Google
 * Play .googleplay, then plain), trying IANA image/vnd.clip before
 * application/octet-stream, ACTION_VIEW before ACTION_EDIT, provider URI
 * before the external-storage document URI. .clip/.psd open in CSP;
 * images ask (in the app) Open in CSP or Open with. */
public class OpenUtil {
    static final String[] CSP_PACKAGES = {
            "jp.co.celsys.clipstudiopaint.galaxystore",
            "jp.co.celsys.clipstudiopaint.googleplay",
            "jp.co.celsys.clipstudiopaint"};

    static String extOf(File f) {
        if (f == null) return "";
        String n = f.getName(); int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(d + 1) : "";
    }
    static boolean isImage(File f) {
        return Arrays.asList("jpg","jpeg","png","webp","gif","bmp","tif","tiff","heic","heif")
                .contains(extOf(f).toLowerCase());
    }
    static String mimeOf(File f) {
        String e = extOf(f).toLowerCase();
        // IANA-registered Celsys type (image/vnd.clip, 2025); the old
        // application/octet-stream matched no handler on Cat's tablet.
        if (e.equals("clip") || e.equals("cmc")) return "image/vnd.clip";
        if (e.equals("psd")) return "image/vnd.adobe.photoshop";
        String m = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m == null ? "*/*" : m;
    }
    static Uri externalDocUri(File f) {
        File root = Environment.getExternalStorageDirectory();
        String rootPath = root.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (!p.equals(rootPath) && !p.startsWith(rootPath + "/")) return null;
        String rel = p.equals(rootPath) ? "" : p.substring(rootPath.length() + 1);
        return DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:" + rel);
    }

    /** Try to hand the file to Clip Studio Paint; first candidate CSP
     * actually resolves wins. Returns false if no CSP package matched. */
    static boolean openInCsp(Context ctx, File f) {
        Uri prov = FileServeProvider.uriFor(f);
        Uri doc = externalDocUri(f);
        String mime = mimeOf(f);
        String[][] cands = {
                {Intent.ACTION_VIEW, mime, "prov"},
                {Intent.ACTION_EDIT, mime, "prov"},
                {Intent.ACTION_VIEW, mime, "doc"},
                {Intent.ACTION_VIEW, "application/octet-stream", "prov"},
                {Intent.ACTION_EDIT, "application/octet-stream", "prov"},
                {Intent.ACTION_VIEW, "application/octet-stream", "doc"},
                {Intent.ACTION_VIEW, "*/*", "prov"},
        };
        for (String pkg : CSP_PACKAGES) {
            try { ctx.getPackageManager().getPackageInfo(pkg, 0); }
            catch (Exception notInstalled) { continue; }
            for (String[] c : cands) {
                Uri uri = c[2].equals("doc") ? doc : prov;
                if (uri == null) continue;
                try {
                    Intent i = new Intent(c[0]);
                    i.setDataAndType(uri, c[1]);
                    i.setPackage(pkg);
                    i.addCategory(Intent.CATEGORY_DEFAULT);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
                    i.setClipData(ClipData.newRawUri(f.getName(), uri));
                    if (i.resolveActivity(ctx.getPackageManager()) == null) continue;
                    try {
                        ctx.grantUriPermission(pkg, uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } catch (Exception ignored) {}
                    ctx.startActivity(i);
                    Toast.makeText(ctx, "Opening in Clip Studio Paint", Toast.LENGTH_SHORT).show();
                    return true;
                } catch (Exception ignored) { /* try next combination */ }
            }
        }
        return false;
    }

    static void openWithChooser(Context ctx, File f) {
        try {
            Uri prov = FileServeProvider.uriFor(f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(prov, mimeOf(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            i.setClipData(ClipData.newRawUri(f.getName(), prov));
            Intent ch = Intent.createChooser(i, "Open " + f.getName());
            ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(ch);
        } catch (Exception ex) {
            Toast.makeText(ctx, "No app can open this file", Toast.LENGTH_LONG).show();
        }
    }

    /** .clip/.psd straight into CSP (chooser fallback if CSP missing).
     * Images return false so the caller can ask CSP-or-chooser; pass
     * askImages=false to send images to the chooser directly. */
    static boolean openArtwork(Context ctx, File f, boolean askImages) {
        if (f == null || !f.exists()) {
            Toast.makeText(ctx, "File not found — Relink it first", Toast.LENGTH_LONG).show();
            return true;
        }
        String e = extOf(f).toLowerCase();
        if (e.equals("clip") || e.equals("cmc") || e.equals("psd")) {
            if (openInCsp(ctx, f)) return true;
            openWithChooser(ctx, f);
            return true;
        }
        if (isImage(f) && askImages) return false;
        openWithChooser(ctx, f);
        return true;
    }
}
