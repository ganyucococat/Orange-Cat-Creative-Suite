package com.orangecat.artworkorganiser;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;

/** Serves referenced artwork files to CSP etc. as content:// URIs
 *  (read+write so CSP can save back; file:// is blocked at targetSdk 34
 *  -- synced with CSP Organiser 0.05's CSP-open fix). URI path = the
 *  file's absolute path, so it still ends in ".clip". */
public class FileServeProvider extends ContentProvider {
    public static Uri uriFor(File f) {
        return new Uri.Builder().scheme("content")
                .authority("com.orangecat.artworkorganiser.files")
                .path(f.getAbsolutePath()).build();
    }
    private File fileOf(Uri u) { return new File(u.getPath()); }

    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        int m = ParcelFileDescriptor.parseMode(mode == null ? "r" : mode);
        return ParcelFileDescriptor.open(fileOf(u), m);
    }
    @Override public String getType(Uri u) {
        String n = fileOf(u).getName();
        int d = n.lastIndexOf('.');
        String e = d > 0 ? n.substring(d + 1).toLowerCase() : "";
        // IANA-registered Celsys type for .clip (image/vnd.clip, 2025).
        if (e.equals("clip") || e.equals("cmc")) return "image/vnd.clip";
        if (e.equals("psd")) return "image/vnd.adobe.photoshop";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m == null ? "application/octet-stream" : m;
    }
    @Override public Cursor query(Uri u, String[] proj, String s, String[] a, String o) {
        File f = fileOf(u);
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
