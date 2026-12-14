package com.cat.episodetomontage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLContext;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.egl.EGLSurface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * Orange Cat Remix V0.14Lite (Android) — framework APIs only, no AndroidX,
 * fully offline, ZERO permissions. Visuals match the vertical Windows
 * version (dark navy purple #17102E, vivid orange #FF7900 soft round
 * buttons, cat/paw motifs, same spacing/font sizes) in portrait;
 * landscape uses the horizontal arrangement. Orientation follows device.
 *
 * Engine: MediaExtractor -> MediaCodec hardware decode -> OpenGL ES
 * pillarbox to 1920x1080 -> MediaCodec H.264 hardware encode (surface)
 * -> MediaMuxer. Exact 5.000s clips, scrambled, no audio stream.
 * See README for honest limits (OP/ED detection, encoder bitrate vs CRF).
 */
public class MainActivity extends Activity {

    static final int NAVY = Color.rgb(0x17, 0x10, 0x2E);
    static final int NAVY2 = Color.rgb(0x2A, 0x1D, 0x52);
    static final int MUTED_PURPLE = Color.rgb(0x4A, 0x37, 0x85);
    static final int ORANGE = Color.rgb(0xFF, 0x79, 0x00);
    static final int ORANGE_SOFT = Color.rgb(0xFF, 0xA8, 0x5C);
    static final int WHITE = Color.WHITE;
    static final int MUTED = Color.rgb(0xE6, 0xE0, 0xFF);
    static final int GREEN = Color.rgb(0x2E, 0xCC, 0x71);

    static final int REQ_AUTO = 1, REQ_EDITOR = 2, REQ_TREE = 3, REQ_SOUND = 4, REQ_LIBTREE = 5;
    static final String DEFAULT_OUT = "DCIM/Montages";
    static final String DEFAULT_LIB = "DCIM/OP ED library";

    enum Screen { HOME, AUTO, VIDEO_OPTS, LOAD, EDITOR, SETTINGS, COMPLETED }
    enum EdMode { SELECTION, EXCLUSION, TARGET }
    Screen screen = Screen.HOME;
    SharedPreferences prefs;
    Handler ui = new Handler(Looper.getMainLooper());

    // ---------- options model ----------
    static class Opts {
        double minutes = 5;           // 5, 10, or custom (0.5, 1.5, ...)
        boolean review, postCredits, fullVideo, extraChecks;
        List<long[]> excl = new ArrayList<>(); // seconds [start,end], non-zero only
        Opts copy() {
            Opts o = new Opts(); o.minutes = minutes; o.review = review;
            o.postCredits = postCredits; o.fullVideo = fullVideo; o.extraChecks = extraChecks;
            for (long[] r : excl) o.excl.add(new long[]{r[0], r[1]});
            return o;
        }
        boolean hasCustom() { for (long[] r : excl) if (r[1] > r[0]) return true; return false; }
    }
    static String fmtMin(double m) {
        return m == Math.rint(m) ? String.valueOf((long) m)
                : String.valueOf(m);
    }
    static class Item {
        Uri uri; String name; String status = "Queued";
        Opts own; boolean hasOwn, done, failed;
        // selection-mode job
        List<long[]> selRanges; double selMinutes;
    }
    static class Preset { String name; List<long[]> ranges = new ArrayList<>(); }

    List<Item> queue = new ArrayList<>();
    Opts shared = new Opts();
    Item editingItem;                 // per-video options target (null = shared)
    List<Item> lastFailed = new ArrayList<>();
    List<Item> completedOutputs = new ArrayList<>();
    String completedReport = "";
    volatile boolean exportCancelled = false;
    boolean running = false;
    int shuffleSeed = 0;

    // ---------- editor state ----------
    EdMode edMode = EdMode.SELECTION;
    Uri edUri; String edName = "";
    long durationMs = 0, startMs = 0, endMs = 0, playheadMs = 0;
    long viewStartMs = 0, viewDurMs = 0;
    List<long[]> segments = new ArrayList<>(); // selection added segments (ms)
    Deque<long[]> undoStack = new ArrayDeque<>(), redoStack = new ArrayDeque<>();
    float volume = 0.8f;
    Item targetItem;                  // TARGET mode: item receiving timestamps
    String lastExcludeKey = "";       // double-export guard (exclusion)
    VideoView videoView; MediaPlayer playerRef;
    TextView statusText, stampsText, playheadText;
    SeekBar scrubBar; TimelineView timeline; Button playBtn;
    boolean prepared = false, scrubbing = false;
    Runnable ticker;
    AlertDialog progressDialog; ProgressBar progressBar; TextView progressText;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("montage", MODE_PRIVATE);
        showHome();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (screen == Screen.EDITOR) { savePlayhead(); showEditor(); }
        else if (screen == Screen.AUTO) showAuto();
        else if (screen == Screen.VIDEO_OPTS) showVideoOpts();
        else if (screen == Screen.SETTINGS) showSettings();
        else if (screen == Screen.COMPLETED) showCompleted();
        else if (screen == Screen.LOAD) showLoad();
        else showHome();
    }

    @Override protected void onPause() {
        super.onPause();
        if (videoView != null && videoView.isPlaying()) { savePlayhead(); videoView.pause(); refreshPlayBtn(); }
    }

    void savePlayhead() {
        if (videoView != null && prepared) {
            try { playheadMs = videoView.getCurrentPosition(); } catch (Exception ignored) {}
        }
    }

    boolean landscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    // ---------- UI helpers (vertical Windows palette/spacing) ----------
    int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    GradientDrawable purpleBg(float r) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(0x6B,0x54,0xB8), MUTED_PURPLE, Color.rgb(0x3D,0x2C,0x72)});
        g.setCornerRadius(dp((int) r)); g.setStroke(dp(2), Color.rgb(0x7A,0x63,0xC4)); return g;
    }
    GradientDrawable orangeBg(float r) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(0xFF,0xA0,0x40), ORANGE, Color.rgb(0xF0,0x64,0x00)});
        g.setCornerRadius(dp((int) r)); g.setStroke(dp(2), Color.rgb(0xFF,0xB0,0x66)); return g;
    }
    GradientDrawable panelBg(float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(NAVY2); g.setCornerRadius(dp((int) r)); g.setStroke(dp(2), MUTED_PURPLE); return g;
    }
    Bitmap pawBitmap(int sizeDp, int color) {
        int size = dp(sizeDp); Bitmap bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(color);
        float u = size / 64f;
        c.drawOval(new RectF(18*u, 34*u, 46*u, 56*u), p);
        float[][] toes = {{8,22,11,15},{21,12,12,16},{36,12,12,16},{48,22,11,15}};
        for (float[] t : toes) c.drawOval(new RectF(t[0]*u, t[1]*u, (t[0]+t[2])*u, (t[1]+t[3])*u), p);
        return bm;
    }
    Bitmap catBitmap(int sizeDp, int color) {
        int size = dp(sizeDp); Bitmap bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(color);
        float u = size / 64f;
        Path earL = new Path(); earL.moveTo(10*u,30*u); earL.lineTo(14*u,6*u); earL.lineTo(30*u,20*u); earL.close();
        Path earR = new Path(); earR.moveTo(54*u,30*u); earR.lineTo(50*u,6*u); earR.lineTo(34*u,20*u); earR.close();
        c.drawPath(earL, p); c.drawPath(earR, p);
        c.drawOval(new RectF(8*u, 18*u, 56*u, 58*u), p);
        p.setColor(NAVY);
        c.drawOval(new RectF(22*u, 36*u, 28*u, 44*u), p);
        c.drawOval(new RectF(36*u, 36*u, 42*u, 44*u), p);
        return bm;
    }
    ImageView motifView(boolean cat, int sizeDp, int color) {
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(cat ? catBitmap(sizeDp, color) : pawBitmap(sizeDp, color));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }
    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setLineSpacing(0, 1.08f);
        return t;
    }
    void soften(Button b) {
        b.setAllCaps(false); b.setTextColor(WHITE);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setStateListAnimator(null); b.setElevation(dp(4));
    }
    Button pill(String label) {
        Button b = new Button(this); b.setText(label); b.setTextSize(17); soften(b);
        b.setBackground(orangeBg(26));
        b.setCompoundDrawablesWithIntrinsicBounds(new BitmapDrawable(getResources(), catBitmap(26, WHITE)), null, null, null);
        b.setCompoundDrawablePadding(dp(10)); b.setPadding(dp(20), dp(12), dp(20), dp(12));
        b.setMinHeight(dp(landscape() ? 52 : 58)); return b;
    }
    Button ghostPill(String label) {
        Button b = pill(label); b.setBackground(purpleBg(24));
        b.setCompoundDrawablesWithIntrinsicBounds(new BitmapDrawable(getResources(), pawBitmap(20, WHITE)), null, null, null);
        b.setMinHeight(dp(landscape() ? 50 : 54)); return b;
    }
    Button menuButton(String label, boolean primary) {
        Button b = new Button(this); b.setText(label); b.setTextSize(21); soften(b);
        b.setBackground(primary ? orangeBg(28) : purpleBg(28));
        b.setCompoundDrawablesWithIntrinsicBounds(new BitmapDrawable(getResources(),
                primary ? catBitmap(30, WHITE) : pawBitmap(30, WHITE)), null, null, null);
        b.setCompoundDrawablePadding(dp(12)); b.setPadding(dp(20), dp(16), dp(20), dp(16));
        b.setMinHeight(dp(landscape() ? 68 : 88)); return b;
    }
    LinearLayout.LayoutParams fullBtnLp(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(top); return lp;
    }
    LinearLayout headerBlock(String title, String subtitle) {
        LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.TOP);
        ImageView badge = motifView(true, 44, ORANGE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(48), dp(48)); blp.rightMargin = dp(10);
        row.addView(badge, blp);
        LinearLayout titles = new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text(title, 27, WHITE, true));
        if (subtitle != null && !subtitle.isEmpty()) titles.addView(text(subtitle, 14, MUTED, false));
        row.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }
    View roundBtn(String glyph, String caption, View.OnClickListener click) { return roundBtn(glyph, caption, click, false); }
    View roundBtn(String glyph, String caption, View.OnClickListener click, boolean corner) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL); col.setGravity(Gravity.CENTER_HORIZONTAL);
        Button b = new Button(this);
        b.setText(glyph); b.setTextColor(WHITE); b.setTextSize(corner ? 17 : 20);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setAllCaps(false); b.setContentDescription(caption);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL); g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientCenter(0.35f, 0.28f);
        int size = dp(corner ? 44 : (landscape() ? 54 : 62));
        g.setGradientRadius(size * 0.95f);
        g.setColors(new int[]{Color.rgb(0xFF,0xB2,0x5E), ORANGE, Color.rgb(0xF0,0x64,0x00)});
        g.setStroke(dp(2), Color.rgb(0xFF,0xB0,0x66));
        b.setBackground(g); b.setStateListAnimator(null); b.setElevation(dp(4)); b.setPadding(0,0,0,0);
        b.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        b.setMinWidth(size); b.setMinHeight(size);
        b.setOnClickListener(click);
        b.setOnLongClickListener(v -> { toast(caption); return true; });
        col.addView(b);
        TextView cap = text(caption, 12, WHITE, true); cap.setGravity(Gravity.CENTER); cap.setMaxLines(2);
        col.addView(cap); col.setTag(b);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.leftMargin = dp(3); clp.rightMargin = dp(3); col.setLayoutParams(clp);
        return col;
    }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    LinearLayout rootCol() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(NAVY);
        root.setPadding(dp(landscape() ? 28 : 22), dp(landscape() ? 16 : 24),
                dp(landscape() ? 28 : 22), dp(landscape() ? 16 : 24));
        return root;
    }
    View spacer(int h) { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h))); return v; }
    View stretch() { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1)); return v; }
    void styleSeek(SeekBar sb) { sb.getProgressDrawable().setTint(ORANGE); sb.getThumb().setTint(WHITE); }
    AlertDialog styleDialog(AlertDialog d) {
        if (d.getWindow() != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(NAVY2); bg.setCornerRadius(dp(24)); bg.setStroke(dp(2), MUTED_PURPLE);
            d.getWindow().setBackgroundDrawable(bg);
        }
        for (int which : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
            Button b = d.getButton(which);
            if (b != null) { b.setTextColor(ORANGE_SOFT); b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD)); b.setAllCaps(false); }
        }
        int titleId = getResources().getIdentifier("alertTitle", "id", "android");
        TextView t = titleId != 0 ? d.findViewById(titleId) : null;
        if (t != null) { t.setTextColor(WHITE); t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD)); }
        TextView m = d.findViewById(android.R.id.message);
        if (m != null) m.setTextColor(MUTED);
        return d;
    }
    static String fmt(long ms) {
        if (ms < 0) ms = 0; long s = ms / 1000, cs = (ms % 1000) / 10;
        return String.format(Locale.US, "%02d:%02d.%02d", s / 60, s % 60, cs);
    }
    static String hms(long sec) {
        return String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60);
    }
    static long parseHms(String s) {
        try {
            String[] p = s.trim().split(":");
            if (p.length == 3) return Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Long.parseLong(p[2]);
            if (p.length == 2) return Long.parseLong(p[0]) * 60 + Long.parseLong(p[1]);
            return Long.parseLong(p[0]);
        } catch (Exception e) { return 0; }
    }

    // ---------- settings accessors ----------
    boolean soundOn() { return prefs.getBoolean("soundOn", true); }
    String customSoundPath() { return prefs.getString("customSound", null); }
    String outputTree() { return prefs.getString("outputTree", null); }
    String libraryTree() { return prefs.getString("libraryTree", null); }
    String outputLabel() {
        if (outputTree() == null) return DEFAULT_OUT;
        String l = prefs.getString("outputLabel", null); return l != null ? l : "Chosen folder";
    }
    String libraryLabel() {
        if (libraryTree() == null) return DEFAULT_LIB;
        String l = prefs.getString("libraryLabel", null); return l != null ? l : "Chosen folder";
    }

    // ================= HOME (front menu only: Auto/Selection/Exclusion/Settings) =================
    void showHome() {
        screen = Screen.HOME; stopTicker();
        LinearLayout root = rootCol();
        root.setPadding(dp(landscape() ? 36 : 24), dp(landscape() ? 18 : 28),
                dp(landscape() ? 36 : 24), dp(landscape() ? 18 : 28));
        root.addView(headerBlock("Orange Cat Remix",
                "Scrambled 5-second clips, no audio. Fully offline."));
        root.addView(stretch());
        Button auto = menuButton("Auto Montage", true);
        auto.setOnClickListener(v -> showAuto());
        Button sel = menuButton("Selection Montage", true);
        sel.setOnClickListener(v -> { edMode = EdMode.SELECTION; resetEditor(); showLoad(); });
        Button exc = menuButton("Exclusion Creation", true);
        exc.setOnClickListener(v -> { edMode = EdMode.EXCLUSION; resetEditor(); showLoad(); });
        Button settings = menuButton("Settings", false);
        settings.setOnClickListener(v -> showSettings());
        if (landscape()) {
            LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, -2, 1); a.rightMargin = dp(8);
            r1.addView(auto, a); r1.addView(sel, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, -2, 1); b2.rightMargin = dp(8); b2.topMargin = dp(14);
            LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(0, -2, 1); c2.topMargin = dp(14);
            r2.addView(exc, b2); r2.addView(settings, c2);
            root.addView(r1); root.addView(r2);
        } else {
            root.addView(auto, fullBtnLp(0));
            root.addView(sel, fullBtnLp(16));
            root.addView(exc, fullBtnLp(16));
            root.addView(settings, fullBtnLp(16));
        }
        root.addView(stretch()); root.addView(stretch());
        root.setMinimumHeight(getResources().getDisplayMetrics().heightPixels - dp(80));
        ScrollView sv = new ScrollView(this); sv.addView(root); sv.setBackgroundColor(NAVY);
        setContentView(sv);
    }

    void resetEditor() {
        edUri = null; edName = ""; durationMs = startMs = endMs = playheadMs = 0;
        viewStartMs = viewDurMs = 0; segments.clear();
        undoStack.clear(); redoStack.clear(); prepared = false; lastExcludeKey = "";
    }

    // ================= file picking (SAF) =================
    void pickFile(int req, String mime, boolean multiple) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType(mime);
        if (multiple) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, req);
    }
    void pickTree(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, req);
    }
    String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.getString(idx) != null) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        return "video.mp4";
    }
    void takePersist(Uri uri, int flags) {
        try { getContentResolver().takePersistableUriPermission(uri,
                flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)); }
        catch (Exception ignored) {}
    }
    String treeLabel(Uri tree) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(tree);
            String label = docId.substring(docId.lastIndexOf(':') + 1);
            return label.isEmpty() ? docId : label;
        } catch (Exception e) { return "Chosen folder"; }
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null) return;
        if (req == REQ_AUTO) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null)
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            for (Uri u : uris) {
                takePersist(u, data.getFlags());
                Item it = new Item(); it.uri = u; it.name = displayName(u);
                queue.add(it);
            }
            showAuto();
        } else if (req == REQ_EDITOR && data.getData() != null) {
            takePersist(data.getData(), data.getFlags());
            loadEditor(data.getData()); // editor opens instantly once loaded
        } else if (req == REQ_TREE && data.getData() != null) {
            takePersist(data.getData(), data.getFlags());
            prefs.edit().putString("outputTree", data.getData().toString())
                    .putString("outputLabel", treeLabel(data.getData())).apply();
            toast("Output folder: " + treeLabel(data.getData())); showSettings();
        } else if (req == REQ_LIBTREE && data.getData() != null) {
            takePersist(data.getData(), data.getFlags());
            prefs.edit().putString("libraryTree", data.getData().toString())
                    .putString("libraryLabel", treeLabel(data.getData())).apply();
            toast("OP/ED library folder: " + treeLabel(data.getData())); showSettings();
        } else if (req == REQ_SOUND && data.getData() != null) {
            Uri u = data.getData(); String name = displayName(u);
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : ".mp3";
            new Thread(() -> {
                try {
                    File f = new File(getFilesDir(), "custom_sound" + ext);
                    try (InputStream in = getContentResolver().openInputStream(u);
                         OutputStream out = new FileOutputStream(f)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    prefs.edit().putString("customSound", f.getAbsolutePath()).putBoolean("soundOn", true).apply();
                    ui.post(() -> { toast("Custom sound saved"); showSettings(); });
                } catch (Exception e) { ui.post(() -> toast("Could not copy that sound")); }
            }).start();
        }
    }

    // ================= presets =================
    List<Preset> loadPresets() {
        List<Preset> out = new ArrayList<>();
        String raw = prefs.getString("presets", "");
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] parts = line.split("\t", 2);
            if (parts.length < 1 || parts[0].isEmpty()) continue;
            Preset p = new Preset(); p.name = parts[0];
            if (parts.length == 2) for (String r : parts[1].split(",")) {
                String[] se = r.split("-");
                if (se.length == 2) p.ranges.add(new long[]{parseHms(se[0]), parseHms(se[1])});
            }
            out.add(p);
        }
        return out;
    }
    void savePresets(List<Preset> list) {
        StringBuilder sb = new StringBuilder();
        for (Preset p : list) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(p.name.replace("\t", " ").replace("\n", " ")).append("\t");
            for (int i = 0; i < p.ranges.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(hms(p.ranges.get(i)[0])).append("-").append(hms(p.ranges.get(i)[1]));
            }
        }
        prefs.edit().putString("presets", sb.toString()).apply();
    }
    String rangesSummary(List<long[]> ranges) {
        if (ranges.isEmpty()) return "none";
        StringBuilder sb = new StringBuilder();
        for (long[] r : ranges) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(hms(r[0])).append("–").append(hms(r[1]));
        }
        return sb.toString();
    }

    // ================= SETTINGS =================
    void showSettings() {
        screen = Screen.SETTINGS; stopTicker();
        LinearLayout root = rootCol();
        root.addView(headerBlock("Settings", "Sound, folders and timestamp presets."));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body); root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(spacer(16));

        body.addView(text("Completion Sound", 17, ORANGE, true));
        TextView sndState = text(soundLabel(), 14, WHITE, false); body.addView(sndState);
        Button upload = ghostPill("Upload My Sound…");
        upload.setOnClickListener(v -> pickFile(REQ_SOUND, "audio/*", false));
        body.addView(upload, fullBtnLp(12));
        Button meow = ghostPill("Use Built-in Meow");
        meow.setOnClickListener(v -> {
            prefs.edit().remove("customSound").putBoolean("soundOn", true).apply();
            sndState.setText(soundLabel()); toast("Built-in meow selected");
        });
        body.addView(meow, fullBtnLp(12));
        Button test = ghostPill("Test Sound");
        test.setOnClickListener(v -> playCompletionSound(true));
        body.addView(test, fullBtnLp(12));
        Button toggle = ghostPill(soundOn() ? "Sound: On" : "Sound: Off");
        toggle.setOnClickListener(v -> {
            prefs.edit().putBoolean("soundOn", !soundOn()).apply();
            toggle.setText(soundOn() ? "Sound: On" : "Sound: Off");
            sndState.setText(soundLabel());
        });
        body.addView(toggle, fullBtnLp(12));
        body.addView(spacer(20));

        body.addView(text("Output Folder", 17, ORANGE, true));
        body.addView(text("Montages go to: " + outputLabel(), 14, WHITE, false));
        Button choose = ghostPill("Choose Folder…");
        choose.setOnClickListener(v -> pickTree(REQ_TREE));
        body.addView(choose, fullBtnLp(12));
        Button dflt = ghostPill("Use Default (" + DEFAULT_OUT + ")");
        dflt.setOnClickListener(v -> {
            prefs.edit().remove("outputTree").remove("outputLabel").apply(); showSettings();
        });
        body.addView(dflt, fullBtnLp(12));
        body.addView(spacer(20));

        body.addView(text("OP/ED Library Folder", 17, ORANGE, true));
        body.addView(text("Exclusion clips go to: " + libraryLabel()
                + "\nAuto Montage scans this folder to find and exclude OP/EDs.", 14, WHITE, false));
        Button chooseLib = ghostPill("Choose Library Folder…");
        chooseLib.setOnClickListener(v -> pickTree(REQ_LIBTREE));
        body.addView(chooseLib, fullBtnLp(12));
        Button dfltLib = ghostPill("Use Default (" + DEFAULT_LIB + ")");
        dfltLib.setOnClickListener(v -> {
            prefs.edit().remove("libraryTree").remove("libraryLabel").apply(); showSettings();
        });
        body.addView(dfltLib, fullBtnLp(12));
        body.addView(spacer(20));

        body.addView(text("Timestamp Presets", 17, ORANGE, true));
        List<Preset> presets = loadPresets();
        if (presets.isEmpty()) body.addView(text("No presets yet. Save one from a video's options.", 13, MUTED, false));
        for (int i = 0; i < presets.size(); i++) {
            final int idx = i; Preset p = presets.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setBackground(panelBg(12)); row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
            col.addView(text(p.name, 16, WHITE, true));
            col.addView(text(rangesSummary(p.ranges), 12, MUTED, false));
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            Button up = ghostPill("↑"); up.setMinHeight(dp(44));
            up.setOnClickListener(v -> {
                List<Preset> l = loadPresets();
                if (idx > 0) { Collections.swap(l, idx, idx - 1); savePresets(l); showSettings(); }
            });
            Button down = ghostPill("↓"); down.setMinHeight(dp(44));
            down.setOnClickListener(v -> {
                List<Preset> l = loadPresets();
                if (idx < l.size() - 1) { Collections.swap(l, idx, idx + 1); savePresets(l); showSettings(); }
            });
            Button edit = ghostPill("Edit"); edit.setMinHeight(dp(44));
            edit.setOnClickListener(v -> editPresetDialog(idx));
            row.addView(up, new LinearLayout.LayoutParams(dp(56), -2));
            row.addView(down, new LinearLayout.LayoutParams(dp(56), -2));
            row.addView(edit, new LinearLayout.LayoutParams(dp(84), -2));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.topMargin = dp(10);
            body.addView(row, rlp);
        }
        body.addView(spacer(16));
        body.addView(text("Never overwriting (01, 02, … are added). Source files are never "
                + "deleted or modified. No permissions, no internet — fully offline.", 13, MUTED, false));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> showHome());
        root.addView(back, fullBtnLp(12));
        setContentView(root);
    }
    String soundLabel() {
        if (!soundOn()) return "Off — no sound when montaging finishes.";
        return customSoundPath() != null ? "Custom sound uploaded." : "Built-in meow.";
    }
    void editPresetDialog(int idx) {
        List<Preset> list = loadPresets();
        if (idx >= list.size()) return;
        Preset p = list.get(idx);
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        EditText nameIn = editField(p.name, "Preset name");
        EditText rangesIn = editField(rangesSummary(p.ranges).replace("–", "-"), "00:01:30-00:03:00, …");
        box.addView(text("Name", 13, MUTED, false)); box.addView(nameIn);
        box.addView(text("Ranges (HH:MM:SS-HH:MM:SS, comma separated)", 13, MUTED, false)); box.addView(rangesIn);
        styleDialog(new AlertDialog.Builder(this).setTitle("Edit Preset").setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    List<Preset> l = loadPresets(); Preset q = l.get(idx);
                    q.name = nameIn.getText().toString().trim().isEmpty() ? q.name : nameIn.getText().toString().trim();
                    q.ranges = parseRangesText(rangesIn.getText().toString());
                    savePresets(l); showSettings();
                })
                .setNeutralButton("Delete", (d, w) -> {
                    List<Preset> l = loadPresets(); l.remove(idx); savePresets(l); showSettings();
                })
                .setNegativeButton("Cancel", null).show());
    }
    List<long[]> parseRangesText(String s) {
        List<long[]> out = new ArrayList<>();
        for (String part : s.split(",")) {
            String[] se = part.trim().split("-");
            if (se.length == 2) {
                long a = parseHms(se[0]), b = parseHms(se[1]);
                if (b > a && !(a == 0 && b == 0)) out.add(new long[]{a, b});
            }
        }
        return out;
    }
    EditText editField(String value, String hint) {
        EditText e = new EditText(this);
        e.setText(value); e.setHint(hint); e.setTextColor(WHITE); e.setHintTextColor(MUTED);
        e.setBackground(panelBg(10)); e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setSingleLine(true);
        return e;
    }

    // ================= AUTO MONTAGE =================
    Opts optsFor(Item it) { return it.hasOwn && it.own != null ? it.own : shared; }

    void showAuto() {
        screen = Screen.AUTO; stopTicker();
        LinearLayout root = rootCol();
        root.addView(headerBlock("Auto Montage",
                "Each video becomes its own montage. Tap a video for its own options."));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body); root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(spacer(14));

        Button load = pill("Load Videos…");
        load.setOnClickListener(v -> pickFile(REQ_AUTO, "video/*", true));
        body.addView(load, fullBtnLp(0));

        if (queue.isEmpty()) {
            body.addView(spacer(14));
            body.addView(text("No videos queued yet. Load one or more episodes — "
                    + "5.000s clips, scrambled, 1920×1080, no audio.", 14, MUTED, false));
        }
        for (int i = 0; i < queue.size(); i++) {
            final Item it = queue.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setBackground(panelBg(14)); row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
            col.addView(text(it.name, 16, WHITE, true));
            Opts o = optsFor(it);
            col.addView(text((it.hasOwn ? "Own options" : "Shared options") + " · " + fmtMin(o.minutes) + " min"
                    + (o.hasCustom() ? " · excl " + rangesSummary(o.excl) : " · auto OP/ED")
                    + " · " + it.status, 12, MUTED, false));
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = ghostPill("✕"); remove.setMinHeight(dp(48));
            remove.setOnClickListener(v -> { queue.remove(it); showAuto(); });
            row.addView(remove, new LinearLayout.LayoutParams(dp(64), -2));
            row.setOnClickListener(v -> { editingItem = it; showVideoOpts(); });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.topMargin = dp(10);
            body.addView(row, rlp);
        }

        body.addView(spacer(18));
        body.addView(text("Options for all videos", 17, ORANGE, true));
        body.addView(text("Individual changes overwrite these for that one video only.", 13, MUTED, false));
        addOptsControls(body, shared, () -> showAuto());

        Button start = pill("Montage Now");
        start.setOnClickListener(v -> {
            if (pendingCommit != null) pendingCommit.run();
            if (queue.isEmpty()) { toast("Load at least one video first"); return; }
            startJobs(new ArrayList<>(queue));
        });
        body.addView(start, fullBtnLp(18));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> showHome());
        root.addView(back, fullBtnLp(12));
        setContentView(root);
    }

    void showVideoOpts() {
        screen = Screen.VIDEO_OPTS; stopTicker();
        Item it = editingItem;
        if (it == null) { showAuto(); return; }
        if (!it.hasOwn || it.own == null) { it.own = shared.copy(); it.hasOwn = true; }
        LinearLayout root = rootCol();
        root.addView(headerBlock("Video Options", it.name));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body); root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(spacer(12));
        body.addView(text("Note: individual changes overwrite the shared options for this one video only.",
                13, ORANGE_SOFT, false));
        addOptsControls(body, it.own, () -> showVideoOpts());
        Button reset = ghostPill("Reset This Video");
        reset.setOnClickListener(v -> {
            it.own = shared.copy(); // clears timestamps to one 00:00:00 row, options back to shared
            showVideoOpts(); toast("Reset to shared options");
        });
        body.addView(reset, fullBtnLp(16));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> { if (pendingCommit != null) pendingCommit.run(); showAuto(); });
        root.addView(back, fullBtnLp(12));
        setContentView(root);
    }

    /** Shared/per-video option controls: length, checkboxes with ?, timestamps, presets. */
    void addOptsControls(LinearLayout body, Opts o, Runnable refresh) {
        body.addView(spacer(10));
        body.addView(text("Output Length", 15, WHITE, true));
        LinearLayout lenRow = new LinearLayout(this);
        double[] choices = {5, 10};
        for (double c : choices) {
            Button b = o.minutes == c ? pill(fmtMin(c) + " mins") : ghostPill(fmtMin(c) + " mins");
            b.setOnClickListener(v -> { if (pendingCommit != null) pendingCommit.run(); o.minutes = c; refresh.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = dp(8); lp.topMargin = dp(8);
            lenRow.addView(b, lp);
        }
        Button custom = (o.minutes != 5 && o.minutes != 10) ? pill("Custom (" + fmtMin(o.minutes) + ")") : ghostPill("Custom");
        custom.setOnClickListener(v -> customMinutesDialog(o, refresh));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1); clp.topMargin = dp(8);
        lenRow.addView(custom, clp);
        body.addView(lenRow);

        body.addView(checkboxRow("Review", o.review,
                "Show the chosen clip timecodes before rendering each montage, so you can approve or reshuffle.",
                v -> o.review = v));
        body.addView(checkboxRow("Include post-credits", o.postCredits,
                "When an ED is detected in the last 20% of the episode, everything beyond it is normally cut off. Tick this to keep post-credit scenes (the ED itself is still excluded).",
                v -> o.postCredits = v));
        body.addView(checkboxRow("Include full video", o.fullVideo,
                "Skip all OP/ED checks (auto-detection, library scan and post-credits cutoff) so clips can come from the full video including OP/ED. Manual exclusion timestamps still apply.",
                v -> o.fullVideo = v));
        body.addView(checkboxRow("Extra checks included", o.extraChecks,
                "Also scan the OP/ED library for OP/EDs even when custom exclusion timestamps are set. With no custom timestamps, the library scan always runs.",
                v -> o.extraChecks = v));

        body.addView(spacer(14));
        body.addView(text("Exclusion Timestamps", 15, WHITE, true));
        body.addView(text("All 00:00:00 = auto-detect OP/ED (library scan always runs). "
                + "Any range entered turns auto-detection off unless Extra checks is on.", 12, MUTED, false));
        // rows: filled ranges + exactly one trailing 00:00:00 row
        List<long[]> rows = new ArrayList<>(o.excl);
        rows.add(new long[]{0, 0});
        for (int i = 0; i < rows.size(); i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
            EditText a = editField(hms(rows.get(i)[0]), "00:00:00");
            EditText b = editField(hms(rows.get(i)[1]), "00:00:00");
            a.setInputType(InputType.TYPE_CLASS_TEXT); b.setInputType(InputType.TYPE_CLASS_TEXT);
            Button target = ghostPill("◎"); target.setMinHeight(dp(48));
            target.setContentDescription("Pick range in editor");
            target.setOnClickListener(v -> {
                commitRows(o, rows, body);
                targetItem = editingItem; // may be null (shared) — handled on return
                edMode = EdMode.TARGET; resetEditor();
                pendingTargetOpts = o; pendingTargetRefresh = refresh;
                showLoad();
            });
            Button minus = ghostPill("−"); minus.setMinHeight(dp(48));
            minus.setOnClickListener(v -> {
                commitRows(o, rows, body);
                if (idx < o.excl.size()) o.excl.remove(idx);
                refresh.run();
            });
            row.addView(a, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(text(" – ", 15, WHITE, true));
            row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(62), -2); tlp.leftMargin = dp(6);
            row.addView(target, tlp);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(62), -2); mlp.leftMargin = dp(6);
            row.addView(minus, mlp);
            row.setTag(new EditText[]{a, b});
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.topMargin = dp(8);
            body.addView(row, rlp);
            rowTags.add(row);
        }
        LinearLayout btnRow = new LinearLayout(this);
        Button plus = ghostPill("+ Add Range");
        plus.setOnClickListener(v -> { commitRows(o, rows, body); o.excl.add(new long[]{0, 0}); refresh.run(); });
        Button apply = ghostPill("Apply Timestamps");
        apply.setOnClickListener(v -> { commitRows(o, rows, body); refresh.run(); toast("Timestamps applied"); });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, -2, 1); p1.rightMargin = dp(8); p1.topMargin = dp(10);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -2, 1); p2.topMargin = dp(10);
        btnRow.addView(plus, p1); btnRow.addView(apply, p2);
        body.addView(btnRow);

        LinearLayout presetRow = new LinearLayout(this);
        Button applyPreset = ghostPill("Apply Preset…");
        applyPreset.setOnClickListener(v -> {
            commitRows(o, rows, body);
            List<Preset> presets = loadPresets();
            if (presets.isEmpty()) { toast("No presets saved yet"); return; }
            String[] names = new String[presets.size()];
            for (int i = 0; i < presets.size(); i++) names[i] = presets.get(i).name;
            styleDialog(new AlertDialog.Builder(this).setTitle("Apply Preset")
                    .setItems(names, (d, w) -> {
                        o.excl = new ArrayList<>();
                        for (long[] r : presets.get(w).ranges) o.excl.add(new long[]{r[0], r[1]});
                        refresh.run();
                    }).setNegativeButton("Cancel", null).show());
        });
        Button savePreset = ghostPill("Save as Preset…");
        savePreset.setOnClickListener(v -> {
            commitRows(o, rows, body);
            if (o.excl.isEmpty()) { toast("Enter timestamps first"); return; }
            EditText nameIn = editField("", "Preset name");
            LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(12), dp(20), dp(4)); box.addView(nameIn);
            styleDialog(new AlertDialog.Builder(this).setTitle("Save Preset").setView(box)
                    .setPositiveButton("Save", (d, w) -> {
                        String n = nameIn.getText().toString().trim();
                        if (n.isEmpty()) n = "Preset";
                        List<Preset> l = loadPresets();
                        Preset p = new Preset(); p.name = n;
                        for (long[] r : o.excl) p.ranges.add(new long[]{r[0], r[1]});
                        l.add(p); savePresets(l); toast("Preset saved");
                    }).setNegativeButton("Cancel", null).show());
        });
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, -2, 1); q1.rightMargin = dp(8); q1.topMargin = dp(10);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, -2, 1); q2.topMargin = dp(10);
        presetRow.addView(applyPreset, q1); presetRow.addView(savePreset, q2);
        body.addView(presetRow);
        pendingCommit = () -> commitRows(o, rows, body);
    }
    List<View> rowTags = new ArrayList<>();
    Runnable pendingCommit;
    Opts pendingTargetOpts; Runnable pendingTargetRefresh;

    void commitRows(Opts o, List<long[]> rows, LinearLayout body) {
        // read current EditText values from tagged rows (last rows.size() entries)
        List<long[]> out = new ArrayList<>();
        int start = Math.max(0, rowTags.size() - rows.size());
        for (int i = start; i < rowTags.size(); i++) {
            EditText[] pair = (EditText[]) rowTags.get(i).getTag();
            long a = parseHms(pair[0].getText().toString());
            long b = parseHms(pair[1].getText().toString());
            if (b > a && !(a == 0 && b == 0)) out.add(new long[]{a, b});
        }
        o.excl = out;
    }

    interface BoolCb { void set(boolean v); }
    View checkboxRow(String label, boolean value, String help, BoolCb cb) {
        LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
        CheckBox cbx = new CheckBox(this);
        cbx.setText(label); cbx.setTextColor(WHITE); cbx.setTextSize(16); cbx.setChecked(value);
        cbx.setButtonTintList(android.content.res.ColorStateList.valueOf(ORANGE));
        cbx.setOnCheckedChangeListener((b, v) -> cb.set(v));
        row.addView(cbx, new LinearLayout.LayoutParams(0, -2, 1));
        Button q = ghostPill("?"); q.setMinHeight(dp(44));
        q.setContentDescription("About " + label);
        q.setOnClickListener(v -> styleDialog(new AlertDialog.Builder(this)
                .setTitle(label).setMessage(help).setPositiveButton("OK", null).show()));
        row.addView(q, new LinearLayout.LayoutParams(dp(58), -2));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.topMargin = dp(8);
        row.setLayoutParams(rlp);
        return row;
    }

    void customMinutesDialog(Opts o, Runnable refresh) {
        EditText in = editField(fmtMin(o.minutes), "Minutes (0.5–60, e.g. 0.5, 1.5)");
        in.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4)); box.addView(in);
        styleDialog(new AlertDialog.Builder(this).setTitle("Custom Length (minutes)").setView(box)
                .setPositiveButton("OK", (d, w) -> {
                    try { o.minutes = Math.max(0.5, Math.min(60, Double.parseDouble(in.getText().toString().trim()))); }
                    catch (Exception ignored) {}
                    refresh.run();
                }).setNegativeButton("Cancel", null).show());
    }

    // ================= LOAD screen (Selection / Exclusion / Target) =================
    void showLoad() {
        screen = Screen.LOAD; stopTicker();
        String title = edMode == EdMode.SELECTION ? "Selection Montage"
                : edMode == EdMode.EXCLUSION ? "Exclusion Creation" : "Pick Exclusion Range";
        String sub = edMode == EdMode.SELECTION
                ? "Load one video; only the range(s) you select will be used for the montage."
                : edMode == EdMode.EXCLUSION
                ? "Load one video and mark an OP/ED range to export into the OP/ED library."
                : "Load the episode and mark the range to exclude; Exclude fills the timestamp row.";
        LinearLayout root = rootCol();
        root.addView(headerBlock(title, sub));
        root.addView(stretch());
        // Android has no drag-and-drop file load here; SAF picker is the load route.
        LinearLayout drop = new LinearLayout(this);
        drop.setOrientation(LinearLayout.VERTICAL); drop.setGravity(Gravity.CENTER);
        drop.setBackground(panelBg(20)); drop.setPadding(dp(20), dp(36), dp(20), dp(36));
        ImageView paw = motifView(false, 72, ORANGE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(72), dp(72));
        plp.gravity = Gravity.CENTER_HORIZONTAL; drop.addView(paw, plp);
        TextView hint = text("Tap Load to pick a video\n(mp4, mkv and common formats)", 16, MUTED, false);
        hint.setGravity(Gravity.CENTER); drop.addView(hint);
        drop.setOnClickListener(v -> pickFile(REQ_EDITOR, "video/*", false));
        root.addView(drop, fullBtnLp(0));
        Button load = pill("Load");
        load.setOnClickListener(v -> pickFile(REQ_EDITOR, "video/*", false));
        root.addView(load, fullBtnLp(16));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> {
            if (edMode == EdMode.TARGET) { if (pendingTargetRefresh != null) pendingTargetRefresh.run(); else showAuto(); }
            else showHome();
        });
        root.addView(back, fullBtnLp(12));
        root.addView(stretch());
        setContentView(root);
    }

    void loadEditor(Uri uri) {
        resetEditor(); edUri = uri; edName = displayName(uri);
        showEditor(); // instantly, no intermediate page
    }

    // ================= EDITOR =================
    void showEditor() {
        screen = Screen.EDITOR;
        String title = edMode == EdMode.SELECTION ? "Selection Montage"
                : edMode == EdMode.EXCLUSION ? "Exclusion Creation" : "Pick Exclusion Range";
        LinearLayout root = rootCol();
        root.setPadding(dp(16), dp(18), dp(16), dp(18));
        Button load = ghostPill("Load");
        load.setOnClickListener(v -> pickFile(REQ_EDITOR, "video/*", false));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> leaveEditor());
        Button primary = pill(edMode == EdMode.SELECTION ? "Montage Now" : "Exclude");
        primary.setOnClickListener(v -> editorPrimary());
        if (landscape()) {
            LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
            header.addView(motifView(true, 44, ORANGE), new LinearLayout.LayoutParams(dp(48), dp(48)));
            header.addView(text(" " + title, 27, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(load, new LinearLayout.LayoutParams(dp(140), -2));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(190), -2);
            tlp.leftMargin = dp(8); tlp.rightMargin = dp(8);
            header.addView(primary, tlp);
            header.addView(back, new LinearLayout.LayoutParams(dp(140), -2));
            root.addView(header);
            if (edMode == EdMode.SELECTION) {
                LinearLayout segRow = new LinearLayout(this);
                Button add = ghostPill("Add Segment");
                add.setOnClickListener(v -> addSegment());
                Button clear = ghostPill("Clear");
                clear.setOnClickListener(v -> { segments.clear(); refreshEditorLabels(); if (timeline != null) timeline.invalidate(); toast("Segments cleared"); });
                LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, -2, 1);
                s1.rightMargin = dp(10); s1.topMargin = dp(8);
                LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, -2, 1); s2.topMargin = dp(8);
                segRow.addView(add, s1); segRow.addView(clear, s2);
                root.addView(segRow);
            } else if (edMode == EdMode.EXCLUSION) {
                Button finish = ghostPill("Finish");
                finish.setOnClickListener(v -> leaveEditor());
                root.addView(finish, fullBtnLp(8));
            }
        } else {
            root.addView(headerBlock(title, ""));
            LinearLayout loadBack = new LinearLayout(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = dp(10); lp.topMargin = dp(10);
            loadBack.addView(load, lp);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1); lp2.topMargin = dp(10);
            loadBack.addView(back, lp2);
            root.addView(loadBack);
            root.addView(primary, fullBtnLp(10));
            if (edMode == EdMode.SELECTION) {
                LinearLayout segRow = new LinearLayout(this);
                Button add = ghostPill("Add Segment");
                add.setOnClickListener(v -> addSegment());
                Button clear = ghostPill("Clear");
                clear.setOnClickListener(v -> { segments.clear(); refreshEditorLabels(); if (timeline != null) timeline.invalidate(); toast("Segments cleared"); });
                LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, -2, 1);
                s1.rightMargin = dp(10); s1.topMargin = dp(10);
                LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, -2, 1); s2.topMargin = dp(10);
                segRow.addView(add, s1); segRow.addView(clear, s2);
                root.addView(segRow);
            } else if (edMode == EdMode.EXCLUSION) {
                Button finish = ghostPill("Finish");
                finish.setOnClickListener(v -> leaveEditor());
                root.addView(finish, fullBtnLp(10));
            }
        }
        TextView fileLabel = text(edUri == null ? "No video loaded — tap Load." : edName, 14, MUTED, false);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.topMargin = dp(10); flp.bottomMargin = dp(6);
        root.addView(fileLabel, flp);

        LinearLayout previewRow = new LinearLayout(this);
        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setBackgroundColor(Color.BLACK);
        videoView = new VideoView(this);
        previewBox.addView(videoView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        previewRow.addView(previewBox, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout volCol = new LinearLayout(this);
        volCol.setOrientation(LinearLayout.VERTICAL); volCol.setGravity(Gravity.CENTER_HORIZONTAL);
        volCol.addView(text("🔊", 14, MUTED, false));
        SeekBar vol = new SeekBar(this);
        vol.setMax(100); vol.setProgress((int) (volume * 100)); vol.setRotation(-90);
        vol.setContentDescription("Volume"); styleSeek(vol);
        LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(dp(150), dp(40));
        volLp.topMargin = dp(58); volLp.bottomMargin = dp(58);
        volCol.addView(vol, volLp);
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { volume = p / 100f; applyVolume(); }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        previewRow.addView(volCol, new LinearLayout.LayoutParams(dp(52), -1));
        root.addView(previewRow, new LinearLayout.LayoutParams(-1, 0, 1));

        scrubBar = new SeekBar(this); scrubBar.setMax(1000); scrubBar.setContentDescription("Scrub"); styleSeek(scrubBar);
        scrubBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user && durationMs > 0) seekTo(p * durationMs / 1000);
            }
            public void onStartTrackingTouch(SeekBar s) { scrubbing = true; }
            public void onStopTrackingTouch(SeekBar s) { scrubbing = false; }
        });
        root.addView(scrubBar);

        LinearLayout btnRow = new LinearLayout(this); btnRow.setGravity(Gravity.CENTER);
        View playWrap = roundBtn("▶", "Play", v -> togglePlay());
        playBtn = (Button) playWrap.getTag();
        btnRow.addView(playWrap);
        btnRow.addView(roundBtn("↻", "Restart", v -> {
            if (edUri != null) { pushUndo(); startMs = 0; endMs = durationMs; seekTo(0); refreshEditorLabels(); if (timeline != null) timeline.invalidate(); }
        }));
        btnRow.addView(roundBtn("◎←", "Snap\nStart", v -> snap(true)));
        btnRow.addView(roundBtn("◎→", "Snap\nEnd", v -> snap(false)));
        btnRow.addView(roundBtn("−", "Zoom −", v -> zoomTimeline(0.5f)));
        btnRow.addView(roundBtn("+", "Zoom +", v -> zoomTimeline(2f)));
        root.addView(btnRow);

        LinearLayout stampRow = new LinearLayout(this); stampRow.setGravity(Gravity.BOTTOM);
        stampsText = text("", 14, WHITE, false); stampsText.setSingleLine(true);
        stampRow.addView(stampsText, new LinearLayout.LayoutParams(0, -2, 1));
        playheadText = text(fmt(playheadMs), 14, WHITE, false);
        stampRow.addView(playheadText);
        root.addView(stampRow);
        LinearLayout statusRow = new LinearLayout(this); statusRow.setGravity(Gravity.BOTTOM);
        statusText = text("Preview loading", 13, MUTED, false);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, -2, 1));
        statusRow.addView(roundBtn("↩", "Undo", v -> undo(), true));
        statusRow.addView(roundBtn("↪", "Redo", v -> redo(), true));
        root.addView(statusRow);

        timeline = new TimelineView();
        root.addView(timeline, new LinearLayout.LayoutParams(-1, dp(landscape() ? 84 : 132)));
        root.addView(text("Drag markers/playhead · pinch timeline to zoom · drag top strip to scroll", 11, MUTED, false));
        setContentView(root);
        prepared = false;
        if (edUri != null) {
            videoView.setVideoURI(edUri);
            videoView.setOnPreparedListener(mp -> {
                prepared = true; playerRef = mp;
                if (durationMs == 0) {
                    durationMs = mp.getDuration(); endMs = durationMs;
                    viewDurMs = durationMs; viewStartMs = 0;
                }
                statusText.setText("Preview ready");
                applyVolume();
                if (playheadMs > 0) videoView.seekTo((int) playheadMs);
                refreshEditorLabels(); if (timeline != null) timeline.invalidate();
            });
            videoView.setOnErrorListener((mp, what, extra) -> {
                statusText.setText("Preview loading");
                toast("Preview could not play this file (codec?) — export may still work");
                return true;
            });
            videoView.setOnCompletionListener(mp -> refreshPlayBtn());
        }
        refreshEditorLabels();
        startTicker();
    }

    void leaveEditor() {
        undoStack.clear(); redoStack.clear(); // cache erased on leaving
        if (edMode == EdMode.TARGET) {
            if (pendingTargetRefresh != null) pendingTargetRefresh.run(); else showAuto();
        } else showHome();
    }
    void addSegment() {
        if (edUri == null || endMs <= startMs) { toast("Mark a range first"); return; }
        segments.add(new long[]{startMs, endMs});
        toast("Segment " + segments.size() + " added (" + fmt(startMs) + " – " + fmt(endMs) + ")");
        refreshEditorLabels(); if (timeline != null) timeline.invalidate();
    }
    void editorPrimary() {
        if (edUri == null) { toast("Load a video first"); return; }
        if (endMs <= startMs) { toast("End must be after start"); return; }
        if (videoView != null && videoView.isPlaying()) videoView.pause();
        if (edMode == EdMode.TARGET) {
            // fill current row; UI then shows exactly one new trailing 00:00:00 row
            if (pendingTargetOpts != null)
                pendingTargetOpts.excl.add(new long[]{startMs / 1000, endMs / 1000});
            toast("Exclusion " + hms(startMs / 1000) + "–" + hms(endMs / 1000) + " added");
            leaveEditor();
        } else if (edMode == EdMode.EXCLUSION) {
            exportExclusion();
        } else {
            // Selection: timing choice on Montage Now, then export
            List<long[]> ranges = new ArrayList<>(segments);
            boolean dup = false;
            for (long[] r : ranges) if (r[0] == startMs && r[1] == endMs) dup = true;
            if (!dup) ranges.add(new long[]{startMs, endMs});
            // NOTE: setMessage()+setItems() hides the items on Android
            // (Cat V0.13: only Cancel showed). Use a custom view with
            // visible 5 / 10 / Custom buttons + OK/Cancel instead.
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(12), dp(20), dp(4));
            box.addView(text("Only the selected range(s) will be used for the montage ("
                    + ranges.size() + " segment(s)). Choose the output length:",
                    15, WHITE, false));
            final double[] chosen = {5};
            final Button[] lenBtns = new Button[3];
            String[] labels = {"5 mins", "10 mins", "Custom…"};
            for (int i = 0; i < 3; i++) {
                final int idx = i;
                Button b = i == 0 ? pill(labels[i]) : ghostPill(labels[i]);
                b.setOnClickListener(v -> {
                    if (idx == 2) {
                        Opts tmp = new Opts(); tmp.minutes = chosen[0];
                        customMinutesDialog(tmp, () -> {
                            chosen[0] = tmp.minutes;
                            lenBtns[2].setText("Custom (" + fmtMin(chosen[0]) + " mins)");
                        });
                    } else chosen[0] = idx == 0 ? 5 : 10;
                });
                lenBtns[i] = b;
                box.addView(b, fullBtnLp(10));
            }
            styleDialog(new AlertDialog.Builder(this)
                    .setTitle("Montage Length")
                    .setView(box)
                    .setPositiveButton("OK", (d, w) -> startSelectionJob(ranges, chosen[0]))
                    .setNegativeButton("Cancel", null).show());
        }
    }
    void startSelectionJob(List<long[]> rangesMs, double minutes) {
        Item it = new Item(); it.uri = edUri; it.name = edName;
        it.selRanges = new ArrayList<>();
        for (long[] r : rangesMs) it.selRanges.add(new long[]{r[0] / 1000, r[1] / 1000});
        it.selMinutes = minutes;
        Opts o = new Opts(); o.minutes = minutes; o.fullVideo = true;
        it.own = o; it.hasOwn = true;
        List<Item> jobs = new ArrayList<>(); jobs.add(it);
        startJobs(jobs);
    }

    void applyVolume() {
        try { if (playerRef != null) playerRef.setVolume(volume, volume); } catch (Exception ignored) {}
    }
    void seekTo(long ms) {
        playheadMs = Math.max(0, Math.min(durationMs, ms));
        if (videoView != null && prepared) videoView.seekTo((int) playheadMs);
        refreshEditorLabels(); if (timeline != null) timeline.invalidate();
    }
    void togglePlay() {
        if (videoView == null || edUri == null) { toast("Load a video first"); return; }
        if (videoView.isPlaying()) videoView.pause();
        else {
            if (playheadMs < startMs || playheadMs >= endMs) seekTo(startMs);
            videoView.start();
        }
        refreshPlayBtn();
    }
    void refreshPlayBtn() {
        if (playBtn != null) playBtn.setText(videoView != null && videoView.isPlaying() ? "❚❚" : "▶");
    }
    void pushUndo() {
        undoStack.push(new long[]{startMs, endMs});
        while (undoStack.size() > 5) undoStack.removeLast();
        redoStack.clear();
    }
    void undo() {
        if (undoStack.isEmpty()) { toast("Nothing to undo"); return; }
        redoStack.push(new long[]{startMs, endMs});
        long[] s = undoStack.pop(); startMs = s[0]; endMs = s[1];
        refreshEditorLabels(); if (timeline != null) timeline.invalidate();
    }
    void redo() {
        if (redoStack.isEmpty()) { toast("Nothing to redo"); return; }
        undoStack.push(new long[]{startMs, endMs});
        long[] s = redoStack.pop(); startMs = s[0]; endMs = s[1];
        refreshEditorLabels(); if (timeline != null) timeline.invalidate();
    }
    void snap(boolean isStart) {
        if (edUri == null) return;
        pushUndo();
        if (isStart) startMs = Math.min(playheadMs, endMs);
        else endMs = Math.max(playheadMs, startMs);
        refreshEditorLabels(); if (timeline != null) timeline.invalidate();
    }
    void zoomTimeline(float factor) {
        if (durationMs <= 0) return;
        long newDur = (long) (viewDurMs / factor);
        newDur = Math.max(1000, Math.min(durationMs, newDur));
        viewStartMs = Math.max(0, Math.min(durationMs - newDur, playheadMs - newDur / 2));
        viewDurMs = newDur;
        if (timeline != null) timeline.invalidate();
    }
    void refreshEditorLabels() {
        if (stampsText != null) {
            String s = fmt(startMs) + " – " + fmt(endMs);
            if (edMode == EdMode.SELECTION && !segments.isEmpty())
                s += "  ·  " + segments.size() + " segment(s) added";
            stampsText.setText(s);
        }
        if (playheadText != null) playheadText.setText(fmt(playheadMs));
        if (scrubBar != null && durationMs > 0 && !scrubbing)
            scrubBar.setProgress((int) (playheadMs * 1000 / durationMs));
    }
    void startTicker() {
        stopTicker();
        ticker = new Runnable() {
            public void run() {
                if (screen != Screen.EDITOR) return;
                if (videoView != null && prepared && videoView.isPlaying()) {
                    playheadMs = videoView.getCurrentPosition();
                    if (endMs > startMs && playheadMs >= endMs) { videoView.pause(); seekTo(endMs); }
                    refreshEditorLabels();
                    if (timeline != null) timeline.invalidate();
                    refreshPlayBtn();
                }
                ui.postDelayed(this, 100);
            }
        };
        ui.postDelayed(ticker, 100);
    }
    void stopTicker() { if (ticker != null) ui.removeCallbacks(ticker); }

    @Override public void onBackPressed() {
        if (screen == Screen.EDITOR) leaveEditor();
        else if (screen == Screen.HOME) super.onBackPressed();
        else if (!running) showHome();
    }

    // keyboard: space, arrows (±5s, Shift ±30s), [ ], Ctrl+Z / Ctrl+Shift+Z
    @Override public boolean dispatchKeyEvent(KeyEvent ev) {
        if (screen == Screen.EDITOR && ev.getAction() == KeyEvent.ACTION_DOWN) {
            boolean ctrl = ev.isCtrlPressed(), shift = ev.isShiftPressed();
            if (ev.getKeyCode() == KeyEvent.KEYCODE_SPACE) { togglePlay(); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) { seekTo(playheadMs - (shift ? 30000 : 5000)); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) { seekTo(playheadMs + (shift ? 30000 : 5000)); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_LEFT_BRACKET) { snap(true); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_RIGHT_BRACKET) { snap(false); return true; }
            if (ctrl && ev.getKeyCode() == KeyEvent.KEYCODE_Z) { if (shift) redo(); else undo(); return true; }
            if (shift && ev.getKeyCode() == KeyEvent.KEYCODE_Z) { redo(); return true; }
            if (ctrl && ev.getKeyCode() == KeyEvent.KEYCODE_Y) { redo(); return true; }
        }
        return super.dispatchKeyEvent(ev);
    }

    class TimelineView extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ScaleGestureDetector pinch;
        int dragMode = 0; float lastX; boolean moved;
        TimelineView() {
            super(MainActivity.this);
            setBackground(panelBg(14));
            pinch = new ScaleGestureDetector(MainActivity.this,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override public boolean onScale(ScaleGestureDetector d) {
                            if (durationMs <= 0 || viewDurMs <= 0) return true;
                            float focusX = d.getFocusX();
                            long focusTime = xToTime(focusX);
                            long newDur = (long) (viewDurMs / d.getScaleFactor());
                            newDur = Math.max(1000, Math.min(durationMs, newDur));
                            float frac = getWidth() == 0 ? 0.5f : focusX / getWidth();
                            viewStartMs = Math.max(0, Math.min(durationMs - newDur,
                                    focusTime - (long) (frac * newDur)));
                            viewDurMs = newDur; invalidate(); return true;
                        }
                    });
        }
        long xToTime(float x) {
            if (getWidth() == 0 || viewDurMs <= 0) return 0;
            return viewStartMs + (long) (x / getWidth() * viewDurMs);
        }
        float timeToX(long t) {
            if (viewDurMs <= 0) return 0;
            return (float) (t - viewStartMs) / viewDurMs * getWidth();
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            int w = getWidth(), h = getHeight();
            if (durationMs <= 0) {
                paint.setColor(MUTED); paint.setTextSize(dp(13));
                c.drawText("Preview loading", dp(12), h / 2f, paint);
                return;
            }
            if (viewDurMs <= 0) { viewDurMs = durationMs; viewStartMs = 0; }
            // previous selection segments in green
            paint.setColor(Color.argb(150, 0x2E, 0xCC, 0x71));
            for (long[] r : segments)
                c.drawRect(timeToX(r[0]), dp(6), timeToX(r[1]), h - dp(6), paint);
            float sx = timeToX(startMs), ex = timeToX(endMs), px = timeToX(playheadMs);
            paint.setColor(Color.argb(110, 0, 0, 0));
            c.drawRect(0, 0, Math.max(0, sx), h, paint);
            c.drawRect(Math.min(w, ex), 0, w, h, paint);
            paint.setColor(Color.argb(90, 0xFF, 0x79, 0x00));
            c.drawRect(Math.max(0, sx), dp(6), Math.min(w, ex), h - dp(6), paint);
            // minute ticks
            paint.setColor(MUTED); paint.setTextSize(dp(10));
            long step = viewDurMs > 20 * 60000 ? 300000 : viewDurMs > 5 * 60000 ? 60000 : 10000;
            for (long t = (viewStartMs / step) * step; t <= viewStartMs + viewDurMs; t += step) {
                float x = timeToX(t);
                paint.setStrokeWidth(dp(1)); c.drawLine(x, h - dp(14), x, h, paint);
                c.drawText(fmt(t), x + dp(2), h - dp(16), paint);
            }
            paint.setColor(ORANGE); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2));
            c.drawRect(Math.max(1, sx), 1, Math.min(w - 1, ex), h - 1, paint);
            paint.setStyle(Paint.Style.FILL);
            drawHandle(c, sx, h); drawHandle(c, ex, h);
            paint.setColor(WHITE); paint.setStrokeWidth(dp(2));
            c.drawLine(px, 0, px, h, paint);
            Path tri = new Path();
            tri.moveTo(px - dp(6), 0); tri.lineTo(px + dp(6), 0); tri.lineTo(px, dp(9)); tri.close();
            c.drawPath(tri, paint);
        }
        void drawHandle(Canvas c, float x, int h) {
            paint.setColor(ORANGE);
            RectF r = new RectF(x - dp(7), h / 2f - dp(20), x + dp(7), h / 2f + dp(20));
            c.drawRoundRect(r, dp(7), dp(7), paint);
            paint.setColor(WHITE);
            c.drawRect(x - dp(1), h / 2f - dp(10), x + dp(1), h / 2f + dp(10), paint);
        }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (durationMs <= 0) return true;
            pinch.onTouchEvent(ev);
            if (ev.getPointerCount() > 1) { dragMode = 0; return true; }
            float x = ev.getX(), y = ev.getY();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    moved = false; lastX = x;
                    float sx = timeToX(startMs), ex = timeToX(endMs);
                    if (y < dp(18) && viewDurMs < durationMs) dragMode = 4;
                    else if (Math.abs(x - sx) < dp(28)) { dragMode = 1; pushUndo(); }
                    else if (Math.abs(x - ex) < dp(28)) { dragMode = 2; pushUndo(); }
                    else { dragMode = 3; seekTo(xToTime(x)); }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    moved = true;
                    long t = Math.max(0, Math.min(durationMs, xToTime(x)));
                    if (dragMode == 1) { startMs = Math.min(t, endMs); refreshEditorLabels(); }
                    else if (dragMode == 2) { endMs = Math.max(t, startMs); refreshEditorLabels(); }
                    else if (dragMode == 3) seekTo(t);
                    else if (dragMode == 4) {
                        long dt = (long) ((lastX - x) / getWidth() * viewDurMs);
                        viewStartMs = Math.max(0, Math.min(durationMs - viewDurMs, viewStartMs + dt));
                    }
                    lastX = x; invalidate(); return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if ((dragMode == 1 || dragMode == 2) && !moved && !undoStack.isEmpty()) undoStack.pop();
                    dragMode = 0; return true;
            }
            return true;
        }
    }

    // ================= output folders (MediaStore default / SAF chosen) =================
    Set<String> existingNames(boolean library) {
        Set<String> names = new HashSet<>();
        String tree = library ? libraryTree() : outputTree();
        try {
            if (tree == null) {
                String rel = library ? DEFAULT_LIB : DEFAULT_OUT;
                Uri col = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                try (Cursor c = getContentResolver().query(col,
                        new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                        MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                        new String[]{rel + "%"}, null)) {
                    if (c != null) while (c.moveToNext()) names.add(c.getString(0));
                }
            } else {
                Uri treeUri = Uri.parse(tree);
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,
                        DocumentsContract.getTreeDocumentId(treeUri));
                try (Cursor c = getContentResolver().query(children,
                        new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                    if (c != null) while (c.moveToNext()) names.add(c.getString(0));
                }
            }
        } catch (Exception ignored) {}
        return names;
    }
    String uniqueIn(String desired, boolean library) {
        Set<String> existing = existingNames(library);
        if (!existing.contains(desired)) return desired;
        int dot = desired.lastIndexOf('.');
        String base = dot > 0 ? desired.substring(0, dot) : desired;
        String ext = dot > 0 ? desired.substring(dot) : ".mp4";
        int n = 2;
        String cand;
        do { cand = String.format(Locale.US, "%s-%02d%s", base, n++, ext); } while (existing.contains(cand));
        return cand;
    }
    Uri createOutput(String displayName, boolean library) throws Exception {
        String tree = library ? libraryTree() : outputTree();
        if (tree == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, library ? DEFAULT_LIB : DEFAULT_OUT);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (uri == null) throw new Exception("could not create output in " + (library ? DEFAULT_LIB : DEFAULT_OUT));
            return uri;
        }
        Uri treeUri = Uri.parse(tree);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri,
                DocumentsContract.getTreeDocumentId(treeUri));
        Uri uri = DocumentsContract.createDocument(getContentResolver(), parent, "video/mp4", displayName);
        if (uri == null) throw new Exception("could not create output in chosen folder");
        return uri;
    }
    void finishOutput(Uri uri, boolean library) {
        String tree = library ? libraryTree() : outputTree();
        if (tree == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            try { getContentResolver().update(uri, v, null, null); } catch (Exception ignored) {}
        }
    }
    static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        String b = dot > 0 ? name.substring(0, dot) : name;
        return b.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    // ================= series inference =================
    static String inferSeries(String filename) {
        String s = baseName(filename);
        s = s.replaceAll("\\[[^\\]]*\\]", " ");            // [group], [1080p], [hash]
        s = s.replaceAll("\\([^)]*\\)", " ");
        s = s.replaceAll("(?i)\\b(1080p|720p|480p|2160p|4k|web-?dl|webrip|bluray|hdtv|x26[45]|hevc|aac|flac)\\b", " ");
        s = s.replaceAll("(?i)\\b(episode|ep)\\s*\\d+\\b", " ");
        s = s.replaceAll("\\s+-\\s+\\d+(\\.\\d+)?\\s*$", " "); // " - 10"
        s = s.replaceAll("\\s+\\d{1,3}\\s*$", " ");
        s = s.replaceAll("[._]+", " ").replaceAll("\\s+", " ").trim();
        s = s.replaceAll("\\s+-\\s*$", "").trim();
        return s.isEmpty() ? "Series" : s;
    }
    static String norm(String s) { return s.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", ""); }

    // ================= OP/ED library =================
    static class LibClip { String name; Uri uri; }
    List<LibClip> listLibrary() {
        List<LibClip> out = new ArrayList<>();
        String tree = libraryTree();
        try {
            if (tree == null) {
                Uri col = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                try (Cursor c = getContentResolver().query(col,
                        new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME},
                        MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                        new String[]{DEFAULT_LIB + "%"}, null)) {
                    if (c != null) while (c.moveToNext()) {
                        LibClip lc = new LibClip();
                        lc.name = c.getString(1);
                        lc.uri = Uri.withAppendedPath(col, String.valueOf(c.getLong(0)));
                        out.add(lc);
                    }
                }
            } else {
                Uri treeUri = Uri.parse(tree);
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,
                        DocumentsContract.getTreeDocumentId(treeUri));
                try (Cursor c = getContentResolver().query(children,
                        new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                    if (c != null) while (c.moveToNext()) {
                        LibClip lc = new LibClip();
                        lc.name = c.getString(1);
                        lc.uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0));
                        out.add(lc);
                    }
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    static long dHash(Bitmap bm) {
        if (bm == null) return 0;
        Bitmap small = Bitmap.createScaledBitmap(bm, 9, 8, true);
        long hash = 0; int bit = 0;
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
            int a = small.getPixel(x, y), b = small.getPixel(x + 1, y);
            int ga = (Color.red(a) * 3 + Color.green(a) * 6 + Color.blue(a)) / 10;
            int gb = (Color.red(b) * 3 + Color.green(b) * 6 + Color.blue(b)) / 10;
            if (ga > gb) hash |= (1L << bit);
            bit++;
        }
        if (small != bm) small.recycle();
        return hash;
    }
    /** Frame hashes every 2s in [fromSec,toSec] via retriever (visual fingerprint). */
    List<Long> sampleHashes(Uri uri, long fromSec, long toSec) {
        List<Long> out = new ArrayList<>();
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            for (long t = fromSec; t <= toSec; t += 2) {
                if (exportCancelled) break;
                Bitmap bm = null;
                try { bm = r.getFrameAtTime(t * 1000000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC); }
                catch (Exception ignored) {}
                out.add(dHash(bm));
                if (bm != null) bm.recycle();
            }
        } catch (Exception ignored) {
        } finally { try { r.release(); } catch (Exception ignored) {} }
        return out;
    }
    File hashFile(String libName) {
        File dir = new File(getFilesDir(), "libhash"); dir.mkdirs();
        return new File(dir, baseName(libName).replaceAll("[^A-Za-z0-9]+", "_") + ".txt");
    }
    List<Long> libraryHashes(LibClip lc) {
        File f = hashFile(lc.name);
        List<Long> out = new ArrayList<>();
        try {
            if (f.exists()) {
                String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8");
                for (String line : s.split("\n")) if (!line.trim().isEmpty())
                    out.add(Long.parseUnsignedLong(line.trim(), 16));
                if (!out.isEmpty()) return out;
            }
        } catch (Exception ignored) {}
        long dur = durationSec(lc.uri);
        out = sampleHashes(lc.uri, 0, Math.max(0, dur - 1));
        saveHashes(lc.name, out);
        return out;
    }
    void saveHashes(String libName, List<Long> hashes) {
        try {
            StringBuilder sb = new StringBuilder();
            for (long h : hashes) sb.append(Long.toHexString(h)).append("\n");
            java.nio.file.Files.write(hashFile(libName).toPath(), sb.toString().getBytes("UTF-8"));
        } catch (Exception ignored) {}
    }
    long durationSec(Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d) / 1000;
        } catch (Exception e) { return 0; }
        finally { try { r.release(); } catch (Exception ignored) {} }
    }

    /**
     * Fuzzy visual OP/ED matching: lenient dHash sequence match (slight
     * per-episode visual changes pass; a different scene over the same
     * insert song fails because visuals must semi-match, not audio alone).
     * Returns exclusion ranges in seconds.
     */
    List<long[]> libraryMatches(Item it, long durSec, ProgressCb cb) {
        List<long[]> found = new ArrayList<>();
        List<LibClip> libs = listLibrary();
        if (libs.isEmpty() || durSec <= 0) return found;
        String seriesNorm = norm(inferSeries(it.name));
        List<LibClip> matched = new ArrayList<>();
        for (LibClip lc : libs) {
            String ln = norm(baseName(lc.name).replaceAll("(?i)\\b(OP|ED)\\s*\\d*\\b", " "));
            if (!ln.isEmpty() && (seriesNorm.contains(ln) || ln.contains(seriesNorm))) matched.add(lc);
        }
        if (matched.isEmpty()) matched = libs; // cannot infer: scan whole library
        // episode hashes: first 10 min (OP) + last 10 min (ED), every 2s
        long headEnd = Math.min(durSec, 600);
        long tailStart = Math.max(headEnd, durSec - 600);
        if (cb != null) cb.onPct(2);
        List<Long> head = sampleHashes(it.uri, 0, headEnd);
        List<Long> tail = tailStart < durSec ? sampleHashes(it.uri, tailStart, durSec - 1) : new ArrayList<>();
        for (LibClip lc : matched) {
            if (exportCancelled) break;
            boolean isEd = baseName(lc.name).toUpperCase(Locale.US).matches(".*\\bED\\s*\\d*$");
            List<Long> lib = libraryHashes(lc);
            if (lib.size() < 5) continue;
            List<Long> ep = isEd ? tail : head;
            long epStart = isEd ? tailStart : 0;
            int bestIdx = -1; double bestScore = 1e9;
            for (int i = 0; i + lib.size() <= ep.size(); i++) {
                double sum = 0; int good = 0;
                for (int j = 0; j < lib.size(); j++) {
                    int ham = Long.bitCount(lib.get(j) ^ ep.get(i + j));
                    sum += ham; if (ham <= 22) good++;
                }
                double avg = sum / lib.size();
                if (avg < bestScore && good >= lib.size() * 0.6) { bestScore = avg; bestIdx = i; }
            }
            // lenient threshold: avg hamming <= 18/64
            if (bestIdx >= 0 && bestScore <= 18) {
                long s = epStart + bestIdx * 2L;
                long e = s + lib.size() * 2L;
                found.add(new long[]{s, Math.min(durSec, e)});
            }
        }
        return found;
    }

    // ================= exclusion export (stream copy w/ audio to library) =================
    void exportExclusion() {
        String key = edUri + "|" + startMs + "|" + endMs;
        if (key.equals(lastExcludeKey)) {
            playCompletionSound(true);
            styleDialog(new AlertDialog.Builder(this)
                    .setTitle("Already exported")
                    .setMessage("This exact range was already exported to the OP/ED library. Move the markers to export a different range.")
                    .setPositiveButton("OK", null).show());
            return;
        }
        exportCancelled = false;
        showProgress("Exclusion Creation", 1);
        final Uri uri = edUri; final String name = edName;
        final long s = startMs, e = endMs, dur = durationMs;
        new Thread(() -> {
            try {
                String series = inferSeries(name);
                String kind = (dur > 0 && s < dur / 2) ? "OP" : "ED";
                Set<String> existing = existingNames(true);
                int n = 1; String outName;
                do { outName = String.format(Locale.US, "%s %s %02d.mp4", series, kind, n++); }
                while (existing.contains(outName));
                Uri outUri = createOutput(outName, true);
                final String fOutName = outName;
                streamCopyRange(uri, outUri, s, e, pct -> updateProgress(0, 1, fOutName + "  " + pct + "%"));
                finishOutput(outUri, true);
                // visual fingerprint for fuzzy matching later
                List<Long> hashes = sampleHashes(uri, s / 1000, Math.max(s / 1000, e / 1000 - 1));
                saveHashes(outName, hashes);
                lastExcludeKey = key;
                Item out = new Item(); out.uri = outUri; out.name = outName;
                completedOutputs = new ArrayList<>(); completedOutputs.add(out);
                completedReport = "✓ " + outName + "  (" + fmt(s) + " – " + fmt(e) + ")"
                        + "\nSaved to OP/ED library: " + libraryLabel();
                lastFailed = new ArrayList<>();
                ui.post(() -> { hideProgress(); playCompletionSound(false); showCompleted(); });
            } catch (Exception ex) {
                ui.post(() -> { hideProgress(); toast("Exclude failed: " + ex.getMessage()); });
            }
        }).start();
    }

    /** Stream-copy [startMs,endMs] all video/audio tracks (keyframe-aligned start). */
    void streamCopyRange(Uri src, Uri outUri, long start, long end, ProgressCb cb) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer muxer = null; ParcelFileDescriptor pfd = null; boolean ok = false;
        try {
            ex.setDataSource(this, src, null);
            pfd = getContentResolver().openFileDescriptor(outUri, "w");
            if (pfd == null) throw new Exception("could not open output file");
            muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int trackCount = ex.getTrackCount();
            int[] muxTrack = new int[trackCount]; long[] lastPts = new long[trackCount];
            Arrays.fill(muxTrack, -1); Arrays.fill(lastPts, -1);
            int kept = 0;
            for (int i = 0; i < trackCount; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null || !(mime.startsWith("video/") || mime.startsWith("audio/"))) continue;
                ex.selectTrack(i);
                if (mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_ROTATION))
                    muxer.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION));
                muxTrack[i] = muxer.addTrack(f); kept++;
            }
            if (kept == 0) throw new Exception("no video/audio tracks found");
            long startUs = start * 1000, endUs = end * 1000;
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            muxer.start();
            ByteBuffer buf = ByteBuffer.allocate(2 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long baseUs = -1; int lastPct = -1;
            while (true) {
                if (exportCancelled) throw new Exception("cancelled");
                int track = ex.getSampleTrackIndex();
                if (track < 0) break;
                long pts = ex.getSampleTime();
                if (pts > endUs) break;
                long sz = ex.getSampleSize();
                if (sz < 0 || sz > Integer.MAX_VALUE) break;
                if (sz > buf.capacity()) buf = ByteBuffer.allocate((int) sz);
                buf.clear();
                int read = ex.readSampleData(buf, 0);
                if (read < 0) break;
                if (muxTrack[track] >= 0) {
                    if (baseUs < 0) baseUs = pts;
                    long outPts = Math.max(0, pts - baseUs);
                    if (outPts <= lastPts[track]) outPts = lastPts[track] + 1;
                    lastPts[track] = outPts;
                    info.offset = 0; info.size = read; info.presentationTimeUs = outPts;
                    info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(muxTrack[track], buf, info);
                }
                ex.advance();
                if (cb != null && endUs > startUs) {
                    int pct = (int) Math.max(0, Math.min(100, (pts - startUs) * 100 / (endUs - startUs)));
                    if (pct != lastPct) { lastPct = pct; cb.onPct(pct); }
                }
            }
            muxer.stop(); ok = true;
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) {} }
            ex.release();
            if (pfd != null) { try { pfd.close(); } catch (Exception ignored) {} }
            if (!ok) { try { getContentResolver().delete(outUri, null, null); } catch (Exception ignored) {} }
        }
        if (cb != null) cb.onPct(100);
    }

    // ================= clip planning =================
    interface ProgressCb { void onPct(int pct); }
    static class Plan { List<Long> starts = new ArrayList<>(); int repeats; long durSec; }

    List<long[]> subtract(List<long[]> base, List<long[]> cuts) {
        List<long[]> out = new ArrayList<>();
        for (long[] b : base) {
            List<long[]> pieces = new ArrayList<>(); pieces.add(new long[]{b[0], b[1]});
            for (long[] c : cuts) {
                List<long[]> next = new ArrayList<>();
                for (long[] p : pieces) {
                    if (c[1] <= p[0] || c[0] >= p[1]) { next.add(p); continue; }
                    if (c[0] > p[0]) next.add(new long[]{p[0], c[0]});
                    if (c[1] < p[1]) next.add(new long[]{c[1], p[1]});
                }
                pieces = next;
            }
            out.addAll(pieces);
        }
        List<long[]> clean = new ArrayList<>();
        for (long[] p : out) if (p[1] - p[0] >= 5) clean.add(p);
        return clean;
    }

    /** Per-second video sample-size totals: cheap motion/detail proxy (no decode). */
    long[] secondScores(Uri uri, long durSec) {
        long[] scores = new long[(int) Math.max(1, durSec + 1)];
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(this, uri, null);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) { ex.selectTrack(i); break; }
            }
            while (true) {
                if (exportCancelled) break;
                long pts = ex.getSampleTime();
                if (pts < 0) break;
                int sec = (int) (pts / 1000000);
                if (sec >= 0 && sec < scores.length) scores[sec] += ex.getSampleSize();
                if (!ex.advance()) break;
            }
        } catch (Exception ignored) {
        } finally { ex.release(); }
        return scores;
    }

    Plan planClips(Item it, Opts o, ProgressCb cb) throws Exception {
        long dur = durationSec(it.uri);
        if (dur < 10) throw new Exception("video too short or unreadable");
        List<long[]> allowed;
        if (it.selRanges != null && !it.selRanges.isEmpty()) {
            allowed = subtract(it.selRanges, new ArrayList<>());
        } else {
            List<long[]> cuts = new ArrayList<>();
            for (long[] r : o.excl) cuts.add(new long[]{r[0], r[1]});
            boolean libScanned = false;
            if (!o.fullVideo && (!o.hasCustom() || o.extraChecks)) {
                List<long[]> lib = libraryMatches(it, dur, cb);
                libScanned = true;
                for (long[] r : lib) {
                    // ED in last 20%: cut everything beyond unless post-credits kept
                    if (r[0] >= dur * 0.8 && !o.postCredits) cuts.add(new long[]{r[0], dur});
                    else cuts.add(r);
                }
                if (lib.isEmpty() && !o.hasCustom() && dur >= 1200) {
                    // Conservative heuristic when no library match: OP/ED zones.
                    // Honest limit — see README. Library/custom/full override this.
                    cuts.add(new long[]{0, 300});
                    cuts.add(new long[]{dur - 150, dur});
                }
            }
            allowed = subtract(Collections.singletonList(new long[]{0, dur}), cuts);
        }
        if (allowed.isEmpty()) throw new Exception("no usable footage after exclusions");
        if (cb != null) cb.onPct(8);
        long[] scores = secondScores(it.uri, dur);
        int need = Math.max(1, (int) Math.round(o.minutes * 12)); // 5s clips
        // candidates every 2s inside allowed, scored by motion proxy
        List<long[]> cands = new ArrayList<>(); // [startSec, score]
        long totalAllowed = 0;
        for (long[] a : allowed) {
            totalAllowed += a[1] - a[0];
            for (long s = a[0]; s + 5 <= a[1]; s += 2) {
                long sc = 0;
                for (long t = s; t < s + 5 && t < scores.length; t++) sc += scores[(int) t];
                cands.add(new long[]{s, sc});
            }
        }
        if (cands.isEmpty()) throw new Exception("no 5s clips fit in the allowed range");
        List<Long> picked = new ArrayList<>();
        // spread: best candidate in each of `need` time bins across allowed footage
        long binSpan = Math.max(5, totalAllowed / Math.max(1, need));
        long cursor = allowed.get(0)[0];
        // map allowed-time offset -> absolute via bins over candidate list order
        int perBin = Math.max(1, cands.size() / Math.max(1, need));
        for (int b = 0; b < need; b++) {
            int from = b * perBin, to = (b == need - 1) ? cands.size() : Math.min(cands.size(), from + perBin);
            long bestStart = -1, bestScore = -1;
            for (int i = from; i < to; i++) {
                long s = cands.get(i)[0];
                boolean clash = false;
                for (long p : picked) if (Math.abs(p - s) < 5) { clash = true; break; }
                if (!clash && cands.get(i)[1] > bestScore) { bestScore = cands.get(i)[1]; bestStart = s; }
            }
            if (bestStart >= 0) picked.add(bestStart);
        }
        // fill by score, non-overlapping, then offset variants (>=3s apart)
        List<long[]> byScore = new ArrayList<>(cands);
        Collections.sort(byScore, (x, y) -> Long.compare(y[1], x[1]));
        for (long minGap : new long[]{5, 3}) {
            for (long[] c : byScore) {
                if (picked.size() >= need) break;
                boolean clash = false;
                for (long p : picked) if (Math.abs(p - c[0]) < minGap) { clash = true; break; }
                if (!clash) picked.add(c[0]);
            }
        }
        Plan plan = new Plan(); plan.durSec = dur;
        List<Long> distinct = new ArrayList<>(picked);
        Collections.shuffle(distinct, new Random(it.name.hashCode() + shuffleSeed * 7919L));
        plan.starts.addAll(distinct);
        if (distinct.size() < need) {
            plan.repeats = need - distinct.size();
            // repeats spaced as far apart as possible; notified ONLY in filename
            for (int i = 0; i < plan.repeats; i++) {
                long rep = distinct.get(i % distinct.size());
                int pos = (int) ((long) (i + 1) * plan.starts.size() / (plan.repeats + 1));
                plan.starts.add(Math.min(pos, plan.starts.size()), rep);
            }
        }
        return plan;
    }

    // ================= job runner =================
    void startJobs(List<Item> jobs) {
        if (running) { toast("Already running"); return; }
        running = true; exportCancelled = false;
        completedOutputs = new ArrayList<>();
        showProgress("Montaging", jobs.size());
        new Thread(() -> {
            StringBuilder report = new StringBuilder();
            List<Item> failed = new ArrayList<>();
            for (int idx = 0; idx < jobs.size(); idx++) {
                Item it = jobs.get(idx);
                Opts o = optsFor(it);
                final int fidx = idx;
                try {
                    if (exportCancelled) throw new Exception("cancelled");
                    updateProgress(idx, jobs.size(), it.name + "  0%");
                    Plan plan = planClips(it, o, pct -> updateProgress(fidx, jobs.size(),
                            it.name + " (scanning OP/ED)  " + pct + "%"));
                    if (o.review && it.selRanges == null) {
                        int decision = reviewDialog(it, plan);
                        while (decision == 2) { // reshuffle
                            shuffleSeed++;
                            Collections.shuffle(plan.starts,
                                    new Random(it.name.hashCode() + shuffleSeed * 7919L));
                            decision = reviewDialog(it, plan);
                        }
                        if (decision != 1) throw new Exception("skipped in review");
                    }
                    String desired = baseName(it.name) + "_montage_" + fmtMin(o.minutes) + "min"
                            + (plan.repeats > 0 ? "_repeats-" + plan.repeats : "") + ".mp4";
                    String outName = uniqueIn(desired, false);
                    Uri outUri = createOutput(outName, false);
                    try {
                        transcodeMontage(it.uri, outUri, plan.starts,
                                pct -> updateProgress(fidx, jobs.size(), it.name + "  " + pct + "%"));
                    } catch (Exception ex) {
                        try { getContentResolver().delete(outUri, null, null); } catch (Exception ignored) {}
                        throw ex;
                    }
                    finishOutput(outUri, false);
                    Item out = new Item(); out.uri = outUri; out.name = outName;
                    synchronized (completedOutputs) { completedOutputs.add(out); }
                    it.done = true; it.failed = false; it.status = "Done";
                    if (report.length() > 0) report.append("\n");
                    report.append("✓ ").append(it.name).append(" → ").append(outName);
                } catch (Exception ex) {
                    it.failed = true; it.status = "Failed";
                    failed.add(it);
                    if (report.length() > 0) report.append("\n");
                    report.append("✗ ").append(it.name).append(" — ")
                            .append(ex.getMessage() == null ? ex.toString() : ex.getMessage());
                    if (exportCancelled) break;
                }
            }
            completedReport = report.toString();
            lastFailed = failed;
            running = false;
            ui.post(() -> { hideProgress(); playCompletionSound(false); showCompleted(); });
        }).start();
    }

    /** Blocks the export thread. Returns 1 approve, 2 reshuffle, 0 skip. */
    int reviewDialog(Item it, Plan plan) {
        final int[] result = {0};
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        StringBuilder sb = new StringBuilder();
        sb.append(plan.starts.size()).append(" clips × 5.000s, scrambled:\n");
        for (int i = 0; i < plan.starts.size(); i++) {
            if (i > 0) sb.append(i % 4 == 0 ? "\n" : "  ");
            sb.append(hms(plan.starts.get(i)));
        }
        if (plan.repeats > 0) sb.append("\n(includes ").append(plan.repeats).append(" repeat(s))");
        ui.post(() -> styleDialog(new AlertDialog.Builder(this)
                .setTitle("Review — " + it.name)
                .setMessage(sb.toString())
                .setPositiveButton("Approve", (d, w) -> { result[0] = 1; latch.countDown(); })
                .setNeutralButton("Reshuffle", (d, w) -> { result[0] = 2; latch.countDown(); })
                .setNegativeButton("Skip", (d, w) -> { result[0] = 0; latch.countDown(); })
                .setCancelable(false).show()));
        try { latch.await(); } catch (InterruptedException ignored) {}
        return result[0];
    }

    // ================= progress / completed / sound =================
    void showProgress(String title, int total) {
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(8));
        progressText = text("Starting…", 15, WHITE, false);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100); progressBar.getProgressDrawable().setTint(ORANGE);
        box.addView(progressText); box.addView(progressBar);
        progressDialog = styleDialog(new AlertDialog.Builder(this)
                .setTitle(title).setView(box).setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> exportCancelled = true).show());
    }
    void updateProgress(int idx, int total, String label) {
        ui.post(() -> {
            if (progressText != null)
                progressText.setText((total > 1 ? (idx + 1) + " / " + total + "  " : "") + label);
            if (progressBar != null) {
                int pct = 0; int sp = label.lastIndexOf(' ');
                if (label.endsWith("%") && sp > 0) {
                    try { pct = Integer.parseInt(label.substring(sp + 1, label.length() - 1)); }
                    catch (Exception ignored) {}
                }
                progressBar.setProgress(total > 1 ? (idx * 100 + pct) / total : pct);
            }
        });
    }
    void hideProgress() { if (progressDialog != null) { progressDialog.dismiss(); progressDialog = null; } }

    void showCompleted() {
        screen = Screen.COMPLETED; stopTicker();
        LinearLayout root = rootCol(); root.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView paw = motifView(false, landscape() ? 72 : 110, ORANGE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                dp(landscape() ? 72 : 110), dp(landscape() ? 72 : 110));
        plp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(paw, plp);
        TextView title = text("Completed", 34, ORANGE, true); title.setGravity(Gravity.CENTER);
        root.addView(title);
        root.addView(spacer(12));
        ScrollView sv = new ScrollView(this); sv.setBackground(panelBg(16));
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(14));
        body.addView(text(completedReport, 15, WHITE, false));
        List<Item> outs;
        synchronized (completedOutputs) { outs = new ArrayList<>(completedOutputs); }
        if (!outs.isEmpty()) {
            body.addView(text("\nTap an output name to play it:", 13, MUTED, false));
            for (Item out : outs) {
                TextView row = text("▶  " + out.name, 16, ORANGE_SOFT, true);
                row.setPadding(dp(8), dp(12), dp(8), dp(12));
                row.setBackground(panelBg(10));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.topMargin = dp(8);
                final Uri outUri = out.uri;
                row.setOnClickListener(v -> playOutput(outUri));
                body.addView(row, rlp);
            }
        }
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        // NO Open Output Folder (Cat): tap output name opens the player instead.
        if (!lastFailed.isEmpty()) {
            Button redo = ghostPill("Redo Failed Exports (" + lastFailed.size() + ")");
            redo.setOnClickListener(v -> startJobs(new ArrayList<>(lastFailed)));
            root.addView(redo, fullBtnLp(12));
        }
        Button cont = pill("Continue");
        cont.setOnClickListener(v -> showHome());
        root.addView(cont, fullBtnLp(12));
        Button quit = ghostPill("Quit");
        quit.setOnClickListener(v -> finish());
        root.addView(quit, fullBtnLp(12));
        setContentView(root);
    }
    void playOutput(Uri uri) {
        if (uri == null) { toast("Output file not found"); return; }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "video/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(i); }
        catch (Exception e) { toast("No video player found — check " + outputLabel() + " / " + libraryLabel()); }
    }
    void playCompletionSound(boolean test) {
        if (!test && !soundOn()) return;
        new Thread(() -> {
            try {
                MediaPlayer mp = new MediaPlayer();
                String custom = customSoundPath();
                if (custom != null && new File(custom).exists()) mp.setDataSource(custom);
                else {
                    AssetFileDescriptor afd = getAssets().openFd("meow.wav");
                    mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                    afd.close();
                }
                mp.setOnCompletionListener(MediaPlayer::release);
                mp.prepare(); mp.start();
            } catch (Exception ignored) {}
        }).start();
    }

    // ================= montage transcode engine =================
    // MediaExtractor -> hardware MediaCodec decode -> GL pillarbox 1920x1080
    // -> hardware H.264 encode (surface) -> MediaMuxer. No audio track.
    void transcodeMontage(Uri src, Uri outUri, List<Long> startsSec, ProgressCb cb) throws Exception {
        // probe
        MediaExtractor probe = new MediaExtractor();
        probe.setDataSource(this, src, null);
        int vTrack = -1; MediaFormat vFormat = null;
        for (int i = 0; i < probe.getTrackCount(); i++) {
            MediaFormat f = probe.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) { vTrack = i; vFormat = f; break; }
        }
        if (vTrack < 0) { probe.release(); throw new Exception("no video track found"); }
        String vMime = vFormat.getString(MediaFormat.KEY_MIME);
        int srcW = vFormat.getInteger(MediaFormat.KEY_WIDTH);
        int srcH = vFormat.getInteger(MediaFormat.KEY_HEIGHT);
        int rotation = vFormat.containsKey(MediaFormat.KEY_ROTATION)
                ? vFormat.getInteger(MediaFormat.KEY_ROTATION) : 0;
        int fps = vFormat.containsKey(MediaFormat.KEY_FRAME_RATE)
                ? vFormat.getInteger(MediaFormat.KEY_FRAME_RATE) : 30;
        fps = Math.max(10, Math.min(60, fps));
        probe.release();

        MediaFormat encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080);
        encFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        encFormat.setInteger(MediaFormat.KEY_BIT_RATE, 12000000); // ~CRF17-class; HW encoder has no CRF
        encFormat.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        encFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5);
        MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        Surface encSurface = encoder.createInputSurface();
        encoder.start();

        EglCore egl = new EglCore(encSurface);
        egl.makeCurrent();
        TextureRenderer renderer = new TextureRenderer();
        renderer.init();
        SurfaceTexture st = new SurfaceTexture(renderer.textureId);
        HandlerThread ht = new HandlerThread("frame-available");
        ht.start();
        final Object frameLock = new Object();
        final boolean[] frameAvail = {false};
        st.setOnFrameAvailableListener(s -> {
            synchronized (frameLock) { frameAvail[0] = true; frameLock.notifyAll(); }
        }, new Handler(ht.getLooper()));
        Surface decSurface = new Surface(st);

        ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(outUri, "w");
        if (pfd == null) throw new Exception("could not open output file");
        MediaMuxer muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        int muxTrack = -1; boolean muxStarted = false;
        long lastOutUs = -1; int totalFrames = 0;
        MediaCodec.BufferInfo encInfo = new MediaCodec.BufferInfo();
        try {
            for (int seg = 0; seg < startsSec.size(); seg++) {
                if (exportCancelled) throw new Exception("cancelled");
                long startUs = startsSec.get(seg) * 1000000L;
                long endUs = startUs + 5000000L; // exact 5.000s clip
                long baseUs = seg * 5000000L;
                Bundle sync = new Bundle();
                sync.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                try { encoder.setParameters(sync); } catch (Exception ignored) {}

                MediaExtractor ex = new MediaExtractor();
                ex.setDataSource(this, src, null);
                ex.selectTrack(vTrack);
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                MediaCodec decoder = MediaCodec.createDecoderByType(vMime);
                decoder.configure(vFormat, decSurface, null, 0);
                decoder.start();
                boolean inputDone = false, outputDone = false;
                long segLastOffset = -1; int segFrames = 0; int idleLoops = 0;
                try {
                    while (!outputDone) {
                        if (exportCancelled) throw new Exception("cancelled");
                        if (!inputDone) {
                            int inIdx = decoder.dequeueInputBuffer(10000);
                            if (inIdx >= 0) {
                                long pts = ex.getSampleTime();
                                if (pts < 0 || pts >= endUs) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                    inputDone = true;
                                } else {
                                    ByteBuffer inBuf = decoder.getInputBuffer(inIdx);
                                    int read = ex.readSampleData(inBuf, 0);
                                    if (read < 0) {
                                        decoder.queueInputBuffer(inIdx, 0, 0, 0,
                                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                        inputDone = true;
                                    } else {
                                        decoder.queueInputBuffer(inIdx, 0, read, pts, 0);
                                        ex.advance();
                                    }
                                }
                            }
                        }
                        int outIdx = decoder.dequeueOutputBuffer(encInfo, 10000);
                        if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                            if (++idleLoops > 500) throw new Exception("decoder stalled");
                        } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            // ignore; GL viewport uses probed size
                        } else if (outIdx >= 0) {
                            idleLoops = 0;
                            long pts = encInfo.presentationTimeUs;
                            boolean render = encInfo.size > 0 && pts >= startUs && pts < endUs;
                            decoder.releaseOutputBuffer(outIdx, render);
                            if (render) {
                                synchronized (frameLock) {
                                    long deadline = System.currentTimeMillis() + 2000;
                                    while (!frameAvail[0] && System.currentTimeMillis() < deadline)
                                        frameLock.wait(Math.max(1, deadline - System.currentTimeMillis()));
                                    frameAvail[0] = false;
                                }
                                st.updateTexImage();
                                float[] stMatrix = new float[16];
                                st.getTransformMatrix(stMatrix);
                                long outUs = baseUs + (pts - startUs);
                                if (outUs <= lastOutUs) outUs = lastOutUs + 1000;
                                if (outUs >= baseUs + 5000000L) outUs = baseUs + 4999000L;
                                renderer.draw(stMatrix, srcW, srcH, rotation);
                                egl.setPresentationTime(outUs * 1000L);
                                egl.swapBuffers();
                                lastOutUs = outUs;
                                segLastOffset = pts - startUs;
                                segFrames++; totalFrames++;
                            }
                            if ((encInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                                    || pts >= endUs) outputDone = true;
                        }
                        // drain encoder
                        int[] drain = drainEncoder(encoder, muxer, muxTrack, muxStarted, false);
                        muxTrack = drain[0]; muxStarted = drain[1] == 1;
                    }
                    // pad final frame so the clip spans the full 5.000s
                    long frameDur = 1000000L / fps;
                    if (segFrames > 0 && segLastOffset < 5000000L - frameDur * 3 / 2) {
                        float[] stMatrix = new float[16];
                        st.getTransformMatrix(stMatrix);
                        long outUs = baseUs + 5000000L - frameDur;
                        if (outUs > lastOutUs) {
                            renderer.draw(stMatrix, srcW, srcH, rotation);
                            egl.setPresentationTime(outUs * 1000L);
                            egl.swapBuffers();
                            lastOutUs = outUs; totalFrames++;
                        }
                    }
                } finally {
                    try { decoder.stop(); } catch (Exception ignored) {}
                    decoder.release(); ex.release();
                }
                if (segFrames == 0) throw new Exception("no frames decoded at " + hms(startsSec.get(seg)));
                int[] drain = drainEncoder(encoder, muxer, muxTrack, muxStarted, false);
                muxTrack = drain[0]; muxStarted = drain[1] == 1;
                if (cb != null) cb.onPct(10 + (seg + 1) * 88 / startsSec.size());
            }
            encoder.signalEndOfInputStream();
            int[] drain = drainEncoder(encoder, muxer, muxTrack, muxStarted, true);
            muxTrack = drain[0]; muxStarted = drain[1] == 1;
            if (totalFrames == 0 || !muxStarted) throw new Exception("encoder produced no output");
            muxer.stop();
            if (cb != null) cb.onPct(100);
        } finally {
            try { muxer.release(); } catch (Exception ignored) {}
            try { pfd.close(); } catch (Exception ignored) {}
            try { encoder.stop(); } catch (Exception ignored) {}
            encoder.release();
            decSurface.release(); st.release();
            egl.release(); encSurface.release(); ht.quitSafely();
        }
    }

    /** Returns {muxTrack, muxStarted?1:0}. */
    int[] drainEncoder(MediaCodec encoder, MediaMuxer muxer, int muxTrack,
                       boolean muxStarted, boolean endOfStream) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int idx = encoder.dequeueOutputBuffer(info, endOfStream ? 10000 : 0);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break;
                // keep waiting briefly for EOS
                idx = encoder.dequeueOutputBuffer(info, 100000);
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) break;
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxStarted) throw new RuntimeException("encoder format changed twice");
                muxTrack = muxer.addTrack(encoder.getOutputFormat());
                muxer.start(); muxStarted = true;
                continue;
            }
            if (idx < 0) continue;
            ByteBuffer buf = encoder.getOutputBuffer(idx);
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
            if (info.size > 0 && muxStarted && buf != null) {
                buf.position(info.offset); buf.limit(info.offset + info.size);
                muxer.writeSampleData(muxTrack, buf, info);
            }
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            encoder.releaseOutputBuffer(idx, false);
            if (eos) break;
            if (!endOfStream) {
                // one pass is enough mid-stream; loop continues while data ready
                continue;
            }
        }
        return new int[]{muxTrack, muxStarted ? 1 : 0};
    }

    // ---------- EGL14 core ----------
    static class EglCore {
        android.opengl.EGLDisplay display;
        android.opengl.EGLContext context;
        android.opengl.EGLSurface surface;
        EglCore(Surface windowSurface) {
            display = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            android.opengl.EGL14.eglInitialize(display, version, 0, version, 1);
            int[] attribList = {
                    android.opengl.EGL14.EGL_RED_SIZE, 8,
                    android.opengl.EGL14.EGL_GREEN_SIZE, 8,
                    android.opengl.EGL14.EGL_BLUE_SIZE, 8,
                    android.opengl.EGL14.EGL_ALPHA_SIZE, 8,
                    android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142, 1, // EGL_RECORDABLE_ANDROID
                    android.opengl.EGL14.EGL_NONE
            };
            android.opengl.EGLConfig[] configs = new android.opengl.EGLConfig[1];
            int[] numConfigs = new int[1];
            android.opengl.EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0);
            int[] ctxAttribs = {android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    android.opengl.EGL14.EGL_NONE};
            context = android.opengl.EGL14.eglCreateContext(display, configs[0],
                    android.opengl.EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
            int[] surfAttribs = {android.opengl.EGL14.EGL_NONE};
            surface = android.opengl.EGL14.eglCreateWindowSurface(display, configs[0],
                    windowSurface, surfAttribs, 0);
        }
        void makeCurrent() {
            android.opengl.EGL14.eglMakeCurrent(display, surface, surface, context);
        }
        void setPresentationTime(long nsecs) {
            android.opengl.EGLExt.eglPresentationTimeANDROID(display, surface, nsecs);
        }
        boolean swapBuffers() {
            return android.opengl.EGL14.eglSwapBuffers(display, surface);
        }
        void release() {
            android.opengl.EGL14.eglMakeCurrent(display, android.opengl.EGL14.EGL_NO_SURFACE,
                    android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT);
            android.opengl.EGL14.eglDestroySurface(display, surface);
            android.opengl.EGL14.eglDestroyContext(display, context);
            android.opengl.EGL14.eglTerminate(display);
        }
    }

    // ---------- GL texture renderer (pillarbox, never stretch/crop) ----------
    static class TextureRenderer {
        int program, textureId, aPosition, aTextureCoord, uMVP, uST;
        final FloatBuffer vertexBuffer, texBuffer;
        TextureRenderer() {
            float[] verts = {-1,-1, 1,-1, -1,1, 1,1};
            float[] tex = {0,0, 1,0, 0,1, 1,1};
            vertexBuffer = ByteBuffer.allocateDirect(verts.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            vertexBuffer.put(verts).position(0);
            texBuffer = ByteBuffer.allocateDirect(tex.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            texBuffer.put(tex).position(0);
        }
        void init() {
            String vs = "uniform mat4 uMVPMatrix;\nuniform mat4 uSTMatrix;\n"
                    + "attribute vec4 aPosition;\nattribute vec4 aTextureCoord;\n"
                    + "varying vec2 vTextureCoord;\n"
                    + "void main() { gl_Position = uMVPMatrix * aPosition;\n"
                    + "vTextureCoord = (uSTMatrix * aTextureCoord).xy; }";
            String fs = "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\nvarying vec2 vTextureCoord;\n"
                    + "uniform samplerExternalOES sTexture;\n"
                    + "void main() { gl_FragColor = texture2D(sTexture, vTextureCoord); }";
            int vsh = loadShader(GLES20.GL_VERTEX_SHADER, vs);
            int fsh = loadShader(GLES20.GL_FRAGMENT_SHADER, fs);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vsh);
            GLES20.glAttachShader(program, fsh);
            GLES20.glLinkProgram(program);
            aPosition = GLES20.glGetAttribLocation(program, "aPosition");
            aTextureCoord = GLES20.glGetAttribLocation(program, "aTextureCoord");
            uMVP = GLES20.glGetUniformLocation(program, "uMVPMatrix");
            uST = GLES20.glGetUniformLocation(program, "uSTMatrix");
            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            textureId = textures[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        }
        int loadShader(int type, String src) {
            int sh = GLES20.glCreateShader(type);
            GLES20.glShaderSource(sh, src);
            GLES20.glCompileShader(sh);
            return sh;
        }
        void draw(float[] stMatrix, int srcW, int srcH, int rotation) {
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glViewport(0, 0, 1920, 1080);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            double aspect = (rotation == 90 || rotation == 270)
                    ? (double) srcH / srcW : (double) srcW / srcH;
            int vw, vh;
            if (aspect > 1920.0 / 1080.0) { vw = 1920; vh = (int) Math.round(1920 / aspect); }
            else { vh = 1080; vw = (int) Math.round(1080 * aspect); }
            GLES20.glViewport((1920 - vw) / 2, (1080 - vh) / 2, vw, vh);
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            vertexBuffer.position(0);
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer);
            GLES20.glEnableVertexAttribArray(aPosition);
            texBuffer.position(0);
            GLES20.glVertexAttribPointer(aTextureCoord, 2, GLES20.GL_FLOAT, false, 0, texBuffer);
            GLES20.glEnableVertexAttribArray(aTextureCoord);
            float[] mvp = new float[16];
            Matrix.setIdentityM(mvp, 0);
            if (rotation != 0) Matrix.rotateM(mvp, 0, -rotation, 0, 0, 1);
            GLES20.glUniformMatrix4fv(uMVP, 1, false, mvp, 0);
            GLES20.glUniformMatrix4fv(uST, 1, false, stMatrix, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(aPosition);
            GLES20.glDisableVertexAttribArray(aTextureCoord);
        }
    }
}
