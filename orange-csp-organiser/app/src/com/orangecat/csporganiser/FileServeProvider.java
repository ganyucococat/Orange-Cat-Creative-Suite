package com.orangecat.csporganiser;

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

/** Serves files to other apps (Clip Studio Paint etc.) as content://
 *  URIs. 0.04 handed out file:// URIs, which Android blocks
 *  (FileUriExposedException at targetSdk 34) -- that is why .clip files
 *  showed "No app can open this file" instead of opening in CSP.
 *  URI path = the file's absolute path, so it still ends in ".clip"
 *  for intent filters that match on the path. Read+write: CSP needs
 *  to save back into the same file. */
public class FileServeProvider extends ContentProvider {
    public static Uri uriFor(File f) {
        return new Uri.Builder().scheme("content")
                .authority("com.orangecat.csporganiser.files")
                .path(f.getAbsolutePath()).build();
    }
    private File fileOf(Uri u) { return new File(u.getPath()); }

    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri u, String mode)
            throws FileNotFoundException {
        // parseMode handles "r", "w", "rw", "rwt", "wa" etc. CSP may
        // open read-only first, then read-write when saving.
        int m = ParcelFileDescriptor.parseMode(mode == null ? "r" : mode);
        return ParcelFileDescriptor.open(fileOf(u), m);
    }
    @Override public String getType(Uri u) {
        String n = fileOf(u).getName();
        int d = n.lastIndexOf('.');
        String e = d > 0 ? n.substring(d + 1).toLowerCase() : "";
        // IANA-registered Celsys type for .clip (image/vnd.clip, 2025).
        if (e.equals("clip")) return "image/vnd.clip";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m == null ? "application/octet-stream" : m;
    }
    @Override public Cursor query(Uri u, String[] proj, String s, String[] a, String o) {
        File f = fileOf(u);
        MatrixCursor c = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
