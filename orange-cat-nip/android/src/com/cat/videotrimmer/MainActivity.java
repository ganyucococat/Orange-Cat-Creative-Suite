package com.cat.videotrimmer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Bitmap;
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
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Video Trimmer V0.12 (Android) — framework APIs only, no AndroidX, fully offline.
 * Portrait = vertical layout, landscape = horizontal layout (rotation relayouts
 * in place via configChanges, state is kept in fields).
 * Export is a stream copy (MediaExtractor -> MediaMuxer): all video/audio tracks,
 * cut starts at the keyframe at-or-before the chosen start. It is NOT a
 * frame-accurate re-encode and NOT fragmented/Hybrid MP4 (see README).
 */
public class MainActivity extends Activity {

    // ---- theme ----
    // Exact Windows (vertical) palette from src/theme.py.
    static final int NAVY = Color.rgb(0x17, 0x10, 0x2E);       // #17102E
    static final int NAVY2 = Color.rgb(0x2A, 0x1D, 0x52);      // panel #2A1D52
    static final int MUTED_PURPLE = Color.rgb(0x4A, 0x37, 0x85);
    static final int ORANGE = Color.rgb(0xFF, 0x79, 0x00);     // #FF7900
    static final int ORANGE_SOFT = Color.rgb(0xFF, 0xA8, 0x5C);
    static final int WHITE = Color.WHITE;
    static final int MUTED = Color.rgb(0xE6, 0xE0, 0xFF);      // soft white

    static final int REQ_AUTO = 1, REQ_MANUAL = 2, REQ_TREE = 3, REQ_SOUND = 4;
    static final String DEFAULT_REL_PATH = "DCIM/Trimmed edits";

    enum Screen { HOME, AUTO, MANUAL, SETTINGS, COMPLETED }

    Screen screen = Screen.HOME;
    SharedPreferences prefs;
    Handler ui = new Handler(Looper.getMainLooper());

    // ---- auto queue ----
    static class Item {
        Uri uri; String name; String status = "Queued";
        long startMs, endMs; boolean done, failed;
    }
    List<Item> queue = new ArrayList<>();
    boolean autoRunning = false;
    int selectedQueue = -1;
    boolean returnHomeAfterTree = false;
    List<Item> lastFailed = new ArrayList<>();
    String completedReport = "";
    // V0.12: outputs of the last run, tappable on Completed to play.
    // Item.uri = output Uri (MediaStore or SAF), Item.name = output name.
    List<Item> completedOutputs = new ArrayList<>();

    // ---- manual editor state (survives rotation) ----
    Uri manualUri; String manualName = "";
    long durationMs = 0, startMs = 0, endMs = 0, playheadMs = 0;
    volatile float[] peaks = null; // 0..1 peaks, first audio track (V0.12)
    volatile long peaksBucketMs = 100;
    volatile boolean peaksLoading = false;
    volatile int peaksProgress = 0;      // 0..100 while loading
    volatile long peaksReadyMs = 0;      // decoded up to here (progressive)
    volatile String peaksError = null;   // fallback message, never a hang
    volatile int waveformToken = 0;      // bump to cancel waveform decode
    long viewStartMs = 0, viewDurMs = 0; // timeline zoom window
    Deque<long[]> undoStack = new ArrayDeque<>(), redoStack = new ArrayDeque<>();
    float volume = 0.8f;

    // live manual views (rebuilt on rotation)
    VideoView videoView; MediaPlayer playerRef; TextView statusText, stampsText, playheadText;
    SeekBar scrubBar; TimelineView timeline; Button playBtn;
    boolean prepared = false, scrubbing = false;
    Runnable ticker;

    volatile boolean exportCancelled = false;
    AlertDialog progressDialog; ProgressBar progressBar; TextView progressText;

    // ================= lifecycle =================
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("trimmer", MODE_PRIVATE);
        showHome();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        // Relayout for portrait (vertical) / landscape (horizontal), keeping state.
        if (screen == Screen.MANUAL) { savePlayhead(); showManual(false); }
        else if (screen == Screen.AUTO) showAuto();
        else if (screen == Screen.SETTINGS) showSettings();
        else if (screen == Screen.COMPLETED) showCompleted();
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

    // ================= small UI helpers =================
    int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    GradientDrawable roundBg(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp((int) radiusDp));
        return g;
    }

    /** Windows vertical purple button: #6B54B8 -> #4A3785 -> #3D2C72, soft border. */
    GradientDrawable purpleBg(float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(0x6B,0x54,0xB8), MUTED_PURPLE, Color.rgb(0x3D,0x2C,0x72)});
        g.setCornerRadius(dp((int) radiusDp));
        g.setStroke(dp(2), Color.rgb(0x7A,0x63,0xC4));
        return g;
    }

    /** Windows vertical orange primary: #FFA040 -> #FF7900 -> #F06400, soft border. */
    GradientDrawable orangeBg(float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(0xFF,0xA0,0x40), ORANGE, Color.rgb(0xF0,0x64,0x00)});
        g.setCornerRadius(dp((int) radiusDp));
        g.setStroke(dp(2), Color.rgb(0xFF,0xB0,0x66));
        return g;
    }

    GradientDrawable panelBg(float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(NAVY2); g.setCornerRadius(dp((int) radiusDp));
        g.setStroke(dp(2), MUTED_PURPLE);
        return g;
    }

    /** Drawn pawprint motif (same vector idea as Windows theme.py). */
    Bitmap pawBitmap(int sizeDp, int color) {
        int size = dp(sizeDp);
        Bitmap bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        float u = size / 64f;
        c.drawOval(new RectF(18*u, 34*u, 46*u, 56*u), paint);
        float[][] toes = {{8,22,11,15},{21,12,12,16},{36,12,12,16},{48,22,11,15}};
        for (float[] t : toes) c.drawOval(new RectF(t[0]*u, t[1]*u, (t[0]+t[2])*u, (t[1]+t[3])*u), paint);
        return bm;
    }

    /** Drawn cat-head motif (ears + round head, navy eyes), as Windows. */
    Bitmap catBitmap(int sizeDp, int color) {
        int size = dp(sizeDp);
        Bitmap bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        float u = size / 64f;
        Path earL = new Path(); earL.moveTo(10*u,30*u); earL.lineTo(14*u,6*u); earL.lineTo(30*u,20*u); earL.close();
        Path earR = new Path(); earR.moveTo(54*u,30*u); earR.lineTo(50*u,6*u); earR.lineTo(34*u,20*u); earR.close();
        c.drawPath(earL, paint); c.drawPath(earR, paint);
        c.drawOval(new RectF(8*u, 18*u, 56*u, 58*u), paint);
        paint.setColor(NAVY);
        c.drawOval(new RectF(22*u, 36*u, 28*u, 44*u), paint);
        c.drawOval(new RectF(36*u, 36*u, 42*u, 44*u), paint);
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
        // Windows uses Segoe UI; Android's sans-serif bold is the closest match.
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setLineSpacing(0, 1.08f);
        return t;
    }

    void soften(Button b) {
        b.setAllCaps(false);
        b.setTextColor(WHITE);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setStateListAnimator(null);
        b.setElevation(dp(4)); // gentle drop shadow, like Windows soften_button
    }

    /** Standard Windows-vertical button: purple, 54dp tall, paw icon. */
    Button pill(String label) {
        Button b = new Button(this);
        b.setText(label); b.setTextSize(17);
        soften(b);
        b.setBackground(orangeBg(26));
        b.setCompoundDrawablesWithIntrinsicBounds(
                new BitmapDrawable(getResources(), catBitmap(26, WHITE)), null, null, null);
        b.setCompoundDrawablePadding(dp(10));
        b.setPadding(dp(20), dp(12), dp(20), dp(12));
        b.setMinHeight(dp(landscape() ? 52 : 58));
        return b;
    }

    Button ghostPill(String label) {
        Button b = pill(label);
        b.setBackground(purpleBg(24));
        b.setCompoundDrawablesWithIntrinsicBounds(
                new BitmapDrawable(getResources(), pawBitmap(20, WHITE)), null, null, null);
        b.setMinHeight(dp(landscape() ? 50 : 54));
        return b;
    }

    /** Front-menu button, Windows vertical: full width, 88dp, 21sp bold.
        Primary = orange + cat icon; secondary = purple + paw icon. */
    Button menuButton(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label); b.setTextSize(21);
        soften(b);
        b.setBackground(primary ? orangeBg(28) : purpleBg(28));
        b.setCompoundDrawablesWithIntrinsicBounds(
                new BitmapDrawable(getResources(),
                        primary ? catBitmap(30, WHITE) : pawBitmap(30, WHITE)), null, null, null);
        b.setCompoundDrawablePadding(dp(12));
        b.setPadding(dp(20), dp(16), dp(20), dp(16));
        b.setMinHeight(dp(landscape() ? 68 : 88));
        return b;
    }

    LinearLayout.LayoutParams fullBtnLp(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topMarginDp);
        return lp;
    }

    /** Cat-badge + 27sp title + soft-white subtitle, exactly the Windows header. */
    LinearLayout headerBlock(String title, String subtitle) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.TOP);
        ImageView badge = motifView(true, 44, ORANGE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(48), dp(48));
        blp.rightMargin = dp(10);
        row.addView(badge, blp);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text(title, 27, WHITE, true));
        if (subtitle != null && !subtitle.isEmpty())
            titles.addView(text(subtitle, 14, MUTED, false));
        row.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    /** Round soft orange touch button with caption under it (62dp portrait,
        44dp undo/redo corner), radial-gradient like Windows roundTransport. */
    View roundBtn(String glyph, String caption, View.OnClickListener click) {
        return roundBtn(glyph, caption, click, false);
    }

    View roundBtn(String glyph, String caption, View.OnClickListener click, boolean corner) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        Button b = new Button(this);
        b.setText(glyph); b.setTextColor(WHITE);
        b.setTextSize(corner ? 17 : 20);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setAllCaps(false); b.setContentDescription(caption);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientCenter(0.35f, 0.28f);
        int size = dp(corner ? 44 : (landscape() ? 54 : 62));
        g.setGradientRadius(size * 0.95f);
        g.setColors(new int[]{Color.rgb(0xFF,0xB2,0x5E), ORANGE, Color.rgb(0xF0,0x64,0x00)});
        g.setStroke(dp(2), Color.rgb(0xFF,0xB0,0x66));
        b.setBackground(g);
        b.setStateListAnimator(null);
        b.setElevation(dp(4));
        b.setPadding(0, 0, 0, 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        b.setMinWidth(size); b.setMinHeight(size);
        b.setOnClickListener(click);
        b.setOnLongClickListener(v -> { toast(caption); return true; });
        col.addView(b);
        TextView cap = text(caption, 12, WHITE, true);
        cap.setGravity(Gravity.CENTER);
        cap.setMaxLines(2);
        col.addView(cap);
        col.setTag(b);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.leftMargin = dp(3); clp.rightMargin = dp(3);
        col.setLayoutParams(clp);
        return col;
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    LinearLayout rootCol() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);
        // Windows vertical margins: 20-24dp sides, 24-28dp top/bottom.
        root.setPadding(dp(landscape() ? 28 : 22), dp(landscape() ? 16 : 24),
                dp(landscape() ? 28 : 22), dp(landscape() ? 16 : 24));
        return root;
    }

    View spacer(int hDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(hDp)));
        return v;
    }

    View stretch() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1));
        return v;
    }

    void styleSeek(SeekBar sb) {
        sb.getProgressDrawable().setTint(ORANGE);
        sb.getThumb().setTint(WHITE);
    }

    /** Dark navy-purple dialogs to match the Windows theme. */
    AlertDialog styleDialog(AlertDialog d) {
        if (d.getWindow() != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(NAVY2); bg.setCornerRadius(dp(24));
            bg.setStroke(dp(2), MUTED_PURPLE);
            d.getWindow().setBackgroundDrawable(bg);
        }
        for (int which : new int[]{AlertDialog.BUTTON_POSITIVE,
                AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
            Button b = d.getButton(which);
            if (b != null) {
                b.setTextColor(ORANGE_SOFT);
                b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                b.setAllCaps(false);
            }
        }
        int titleId = getResources().getIdentifier("alertTitle", "id", "android");
        TextView t = titleId != 0 ? d.findViewById(titleId) : null;
        if (t != null) { t.setTextColor(WHITE); t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD)); }
        TextView m = d.findViewById(android.R.id.message);
        if (m != null) m.setTextColor(MUTED);
        return d;
    }

    static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000, cs = (ms % 1000) / 10;
        return String.format(Locale.US, "%02d:%02d.%02d", s / 60, s % 60, cs);
    }

    // ================= settings accessors =================
    int frameBuffer() { return prefs.getInt("frameBuffer", 4); }
    boolean soundOn() { return prefs.getBoolean("soundOn", true); }
    String customSoundPath() { return prefs.getString("customSound", null); }
    String outputTree() { return prefs.getString("outputTree", null); }
    String outputLabel() {
        String t = outputTree();
        if (t == null) return DEFAULT_REL_PATH;
        String l = prefs.getString("outputLabel", null);
        return l != null ? l : "Chosen folder";
    }

    // ================= HOME =================
    void showHome() {
        screen = Screen.HOME; stopTicker();
        LinearLayout root = rootCol();
        root.setPadding(dp(landscape() ? 36 : 24), dp(landscape() ? 18 : 28),
                dp(landscape() ? 36 : 24), dp(landscape() ? 18 : 28));
        root.addView(headerBlock("Video Trimmer",
                "Auto Trim removes blank silence front/back; Manual Trim keeps "
                + "the range you mark. Fully offline."));
        root.addView(stretch());
        if (landscape()) {
            LinearLayout row = new LinearLayout(this);
            Button auto = menuButton("Auto Trim", true);
            auto.setOnClickListener(v -> showAuto());
            Button manual = menuButton("Manual Trim", true);
            manual.setOnClickListener(v -> { resetManual(); showManual(true); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = dp(8);
            row.addView(auto, lp);
            row.addView(manual, new LinearLayout.LayoutParams(0, -2, 1));
            root.addView(row);
        } else {
            Button auto = menuButton("Auto Trim", true);
            auto.setOnClickListener(v -> showAuto());
            root.addView(auto, fullBtnLp(0));
            Button manual = menuButton("Manual Trim", true);
            manual.setOnClickListener(v -> { resetManual(); showManual(true); });
            root.addView(manual, fullBtnLp(16));
        }
        // Output Folder lives in Settings only (Cat, V0.11), not on startup.
        Button settings = menuButton("Settings", false);
        settings.setOnClickListener(v -> showSettings());
        root.addView(settings, fullBtnLp(16));
        root.addView(stretch());
        root.addView(stretch());
        root.setMinimumHeight(getResources().getDisplayMetrics().heightPixels - dp(80));
        ScrollView sv = new ScrollView(this); sv.addView(root); sv.setBackgroundColor(NAVY);
        setContentView(sv);
    }

    void pickOutputTree() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_TREE);
    }

    void resetManual() {
        manualUri = null; manualName = ""; durationMs = 0;
        startMs = endMs = playheadMs = 0; peaks = null;
        waveformToken++; peaksLoading = false; peaksProgress = 0;
        peaksReadyMs = 0; peaksError = null;
        viewStartMs = viewDurMs = 0; undoStack.clear(); redoStack.clear();
        prepared = false;
    }

    // ================= SETTINGS =================
    void showSettings() {
        screen = Screen.SETTINGS; stopTicker();
        LinearLayout root = rootCol();
        root.addView(headerBlock("Settings", "Completion sound (meow) and frame buffer."));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(spacer(16));

        body.addView(text("Completion Sound", 17, ORANGE, true));
        TextView sndState = text(soundLabel(), 14, WHITE, false);
        body.addView(sndState);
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

        body.addView(text("Frame Buffer", 17, ORANGE, true));
        body.addView(text("Frames kept before the first content and after the "
                + "last content. Saved automatically.", 13, MUTED, false));
        LinearLayout fbRow = new LinearLayout(this);
        fbRow.setGravity(Gravity.CENTER_VERTICAL);
        fbRow.setBackground(panelBg(12));
        fbRow.setPadding(dp(8), dp(4), dp(8), dp(4));
        Button minus = ghostPill("−");
        TextView fbVal = text(frameBuffer() + "", 18, WHITE, true);
        fbVal.setGravity(Gravity.CENTER);
        Button plus = ghostPill("+");
        minus.setOnClickListener(v -> { setFrameBuffer(frameBuffer() - 1); fbVal.setText(frameBuffer() + ""); });
        plus.setOnClickListener(v -> { setFrameBuffer(frameBuffer() + 1); fbVal.setText(frameBuffer() + ""); });
        fbRow.addView(minus, new LinearLayout.LayoutParams(dp(72), -2));
        fbRow.addView(fbVal, new LinearLayout.LayoutParams(0, -2, 1));
        fbRow.addView(plus, new LinearLayout.LayoutParams(dp(72), -2));
        LinearLayout.LayoutParams fblp = new LinearLayout.LayoutParams(-1, -2);
        fblp.topMargin = dp(10);
        body.addView(fbRow, fblp);
        Button fbReset = ghostPill("Reset to Default (4)");
        fbReset.setOnClickListener(v -> { setFrameBuffer(4); fbVal.setText("4"); });
        body.addView(fbReset, fullBtnLp(12));
        body.addView(spacer(20));

        body.addView(text("Output Folder", 17, ORANGE, true));
        TextView outState = text("Exports go to: " + outputLabel(), 14, WHITE, false);
        body.addView(outState);
        Button choose = ghostPill("Choose Folder…");
        choose.setOnClickListener(v -> { returnHomeAfterTree = false; pickOutputTree(); });
        body.addView(choose, fullBtnLp(12));
        Button dflt = ghostPill("Use Default (" + DEFAULT_REL_PATH + ")");
        dflt.setOnClickListener(v -> {
            prefs.edit().remove("outputTree").remove("outputLabel").apply();
            outState.setText("Exports go to: " + outputLabel());
        });
        body.addView(dflt, fullBtnLp(12));
        body.addView(spacer(16));
        body.addView(text("Same filename as the source, never overwriting (01, 02, … are added). "
                + "Source files are never deleted or modified. No internet permission — fully offline.", 13, MUTED, false));
        body.addView(spacer(12));

        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> showHome());
        root.addView(back, fullBtnLp(12));
        setContentView(root);
    }

    String soundLabel() {
        if (!soundOn()) return "Off — no sound when trimming finishes.";
        return customSoundPath() != null ? "Custom sound uploaded." : "Built-in meow.";
    }

    void setFrameBuffer(int n) {
        prefs.edit().putInt("frameBuffer", Math.max(0, Math.min(30, n))).apply();
    }

    LinearLayout headerRow(String title, View.OnClickListener back) {
        return headerBlock(title, "");
    }

    // ================= file picking (SAF) =================
    void pickFile(int req, String mime, boolean multiple) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        if (multiple) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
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
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        } catch (Exception ignored) {}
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
        } else if (req == REQ_MANUAL && data.getData() != null) {
            takePersist(data.getData(), data.getFlags());
            loadManual(data.getData());
        } else if (req == REQ_TREE && data.getData() != null) {
            Uri tree = data.getData();
            takePersist(tree, data.getFlags());
            String label = "Chosen folder";
            try {
                String docId = DocumentsContract.getTreeDocumentId(tree);
                label = docId.substring(docId.lastIndexOf(':') + 1);
                if (label.isEmpty()) label = docId;
            } catch (Exception ignored) {}
            prefs.edit().putString("outputTree", tree.toString()).putString("outputLabel", label).apply();
            toast("Output folder: " + label);
            if (returnHomeAfterTree) { returnHomeAfterTree = false; showHome(); }
            else showSettings();
        } else if (req == REQ_SOUND && data.getData() != null) {
            Uri u = data.getData();
            String name = displayName(u);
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
                } catch (Exception e) {
                    ui.post(() -> toast("Could not copy that sound"));
                }
            }).start();
        }
    }

    // ================= AUTO TRIM =================
    LinearLayout autoListBox;

    void showAuto() {
        screen = Screen.AUTO; stopTicker();
        LinearLayout root = rootCol();
        root.addView(headerBlock("Auto Trim",
                "Each video is trimmed separately, in queue order, same filename out."));
        root.addView(spacer(14));
        TextView drop = text("Tap here to load video files", 17, WHITE, true);
        drop.setGravity(Gravity.CENTER);
        GradientDrawable dz = new GradientDrawable();
        dz.setColor(NAVY2); dz.setCornerRadius(dp(24));
        dz.setStroke(dp(3), ORANGE, dp(10), dp(7));
        drop.setBackground(dz);
        drop.setPadding(dp(20), dp(20), dp(20), dp(20));
        drop.setMinHeight(dp(landscape() ? 84 : 140));
        drop.setOnClickListener(v -> pickFile(REQ_AUTO, "video/*", true));
        root.addView(drop, new LinearLayout.LayoutParams(-1, -2));
        Button load = pill("Load Files…");
        load.setOnClickListener(v -> pickFile(REQ_AUTO, "video/*", true));
        root.addView(load, fullBtnLp(14));
        TextView qLabel = text("Queue", 17, ORANGE, true);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
        qlp.topMargin = dp(14); qlp.bottomMargin = dp(6);
        root.addView(qLabel, qlp);
        ScrollView sv = new ScrollView(this);
        sv.setBackground(panelBg(16));
        autoListBox = new LinearLayout(this);
        autoListBox.setOrientation(LinearLayout.VERTICAL);
        autoListBox.setPadding(dp(6), dp(6), dp(6), dp(6));
        sv.addView(autoListBox);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        refreshAutoList();
        Button remove = ghostPill("Remove Selected");
        remove.setOnClickListener(v -> {
            if (!autoRunning && selectedQueue >= 0 && selectedQueue < queue.size()) {
                queue.remove(selectedQueue); selectedQueue = -1; refreshAutoList();
            } else if (!autoRunning) toast("Tap a queue item to select it first");
        });
        Button clear = ghostPill("Clear Queue");
        clear.setOnClickListener(v -> { if (!autoRunning) { queue.clear(); selectedQueue = -1; refreshAutoList(); } });
        if (landscape()) {
            LinearLayout row = new LinearLayout(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = dp(8); lp.topMargin = dp(12);
            row.addView(remove, lp);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
            lp2.topMargin = dp(12);
            row.addView(clear, lp2);
            root.addView(row);
        } else {
            root.addView(remove, fullBtnLp(12));
            root.addView(clear, fullBtnLp(12));
        }
        TextView out = text("Output: " + outputLabel(), 13, MUTED, false);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, -2);
        olp.topMargin = dp(12);
        root.addView(out, olp);
        Button trim = pill("Trim now");
        trim.setOnClickListener(v -> startAuto(queue));
        root.addView(trim, fullBtnLp(12));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> { if (!autoRunning) showHome(); });
        root.addView(back, fullBtnLp(12));
        setContentView(root);
    }

    void refreshAutoList() {
        if (autoListBox == null) return;
        ui.post(() -> {
            if (autoListBox == null) return;
            autoListBox.removeAllViews();
            if (queue.isEmpty()) {
                TextView t = text("No videos yet.\nTap Load Files… and pick one or more videos.", 15, MUTED, false);
                t.setPadding(dp(10), dp(10), dp(10), dp(10));
                autoListBox.addView(t);
                return;
            }
            for (int i = 0; i < queue.size(); i++) {
                Item it = queue.get(i);
                TextView row = text((i + 1) + ". " + it.name + "\n     " + it.status,
                        15, WHITE, i == selectedQueue);
                row.setPadding(dp(10), dp(12), dp(10), dp(12));
                if (i == selectedQueue) row.setBackground(orangeBg(10));
                final int idx = i;
                row.setOnClickListener(v -> { selectedQueue = idx; refreshAutoList(); });
                autoListBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
        });
    }

    void startAuto(List<Item> items) {
        if (autoRunning) return;
        List<Item> todo = new ArrayList<>();
        for (Item it : items) if (!it.done) { it.failed = false; it.status = "Queued"; todo.add(it); }
        if (todo.isEmpty()) { toast("Load at least one video first"); return; }
        autoRunning = true; exportCancelled = false;
        completedOutputs = new ArrayList<>();
        showProgress("Auto Trim", todo.size());
        processAuto(todo, 0, new ArrayList<>());
    }

    void processAuto(List<Item> todo, int idx, List<String> report) {
        if (exportCancelled || idx >= todo.size()) {
            autoRunning = false;
            hideProgress();
            lastFailed = new ArrayList<>();
            for (Item it : todo) if (it.failed) lastFailed.add(it);
            completedReport = report.isEmpty() ? "Nothing was trimmed." : String.join("\n", report);
            if (exportCancelled) completedReport += "\n(cancelled)";
            queue.removeIf(it -> it.done);
            playCompletionSound(false);
            showCompleted();
            return;
        }
        Item it = todo.get(idx);
        it.status = "Analysing…"; refreshAutoList();
        updateProgress(idx, todo.size(), it.name + "  analysing 0%");
        new Thread(() -> {
            try {
                Analysis a = analyse(it.uri,
                        pct -> updateProgress(idx, todo.size(),
                                it.name + "  analysing " + pct + "%"));
                long[] two = twoStartings(a);
                if (two != null) {
                    ui.post(() -> styleDialog(new AlertDialog.Builder(this)
                            .setTitle("Two startings?")
                            .setMessage(it.name + "\n\nThe front looks like a start, a stop, silence, "
                                    + "then a fresh start.\n\nStart A: " + fmt(two[0]) + "\nStart B: " + fmt(two[1])
                                    + "\n\nWhich starting should be used?")
                            .setPositiveButton("Start A (" + fmt(two[0]) + ")", (d, w) ->
                                    exportAutoItem(todo, idx, report, it, two[0], a.endMs))
                            .setNegativeButton("Start B (" + fmt(two[1]) + ")", (d, w) ->
                                    exportAutoItem(todo, idx, report, it, two[1], a.endMs))
                            .setNeutralButton("Skip file", (d, w) -> {
                                it.status = "Skipped (two startings)";
                                report.add("⏭ " + it.name + " — skipped");
                                processAuto(todo, idx + 1, report);
                            })
                            .setCancelable(false)
                            .show()));
                } else {
                    exportAutoItem(todo, idx, report, it, a.startMs, a.endMs);
                }
            } catch (Exception e) {
                if (exportCancelled) {
                    ui.post(() -> processAuto(todo, idx + 1, report));
                    return;
                }
                // Never hang / lose the file: if silence analysis cannot decode
                // this audio (unsupported codec / stall / timeout), export the
                // full range and say so plainly in the report.
                long dur = probeDurationMs(it.uri);
                if (dur > 0) {
                    report.add("⚠ " + it.name + " — silence analysis failed ("
                            + e.getMessage() + "); exported untrimmed");
                    exportAutoItem(todo, idx, report, it, 0, dur);
                } else {
                    it.failed = true; it.status = "Failed: " + e.getMessage();
                    report.add("✗ " + it.name + " — " + e.getMessage());
                    ui.post(() -> { refreshAutoList(); processAuto(todo, idx + 1, report); });
                }
            }
        }).start();
    }

    void exportAutoItem(List<Item> todo, int idx, List<String> report, Item it, long start, long end) {
        new Thread(() -> {
            try {
                ui.post(() -> { it.status = "Trimming " + fmt(start) + " → " + fmt(end) + "…"; refreshAutoList(); });
                ExportResult res = exportTrim(it.uri, it.name, start, end,
                        pct -> updateProgress(idx, todo.size(),
                                it.name + "  trimming " + (50 + pct / 2) + "%"));
                String outName = res.name;
                Item out = new Item(); out.uri = res.uri; out.name = res.name;
                synchronized (completedOutputs) { completedOutputs.add(out); }
                it.done = true; it.status = "Done → " + outName;
                report.add("✓ " + it.name + " → " + outName + "  (" + fmt(start) + " → " + fmt(end) + ")");
            } catch (Exception e) {
                it.failed = true; it.status = "Failed: " + e.getMessage();
                report.add("✗ " + it.name + " — " + e.getMessage());
            }
            ui.post(() -> { refreshAutoList(); processAuto(todo, idx + 1, report); });
        }).start();
    }

    // ================= audio analysis (peaks / silence) =================
    static class Analysis {
        float[] peaks; long durationMs, startMs, endMs; float threshold; double fps;
    }

    long probeDurationMs(Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d != null ? Long.parseLong(d) : 0;
        } catch (Exception e) { return 0; } finally { try { r.release(); } catch (Exception ignored) {} }
    }

    double probeFps(Uri uri) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(this, uri, null);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    int fps = f.getInteger(MediaFormat.KEY_FRAME_RATE);
                    if (fps > 0 && fps <= 240) return fps;
                }
            }
        } catch (Exception ignored) {} finally { ex.release(); }
        return 30;
    }

    /**
     * V0.11 root-cause fix for Auto Trim stuck at 0%: V0.10 decoded the
     * ENTIRE file, every audio track, with no progress updates and no stall
     * timeout — a codec that stalls (Cat's file also showed "audio could not
     * be decoded" for the waveform) hung the progress popup forever.
     * Now: only head/tail windows are decoded for silence detection (the
     * middle is content by definition), every decode reports progress, a
     * 12 s no-progress stall aborts that track, and the whole analysis has
     * a hard deadline. Manual waveform still decodes the full file, but
     * with the same stall protection.
     */
    interface PctCb { void onPct(int pct); }
    static final long DECODE_STALL_MS = 12000;
    static final long ANALYSIS_DEADLINE_MS = 90000;
    static final long ANALYSIS_WINDOW_MS = 180000; // 3 min head / 3 min tail

    List<Integer> audioTrackIndexes(Uri uri) throws Exception {
        MediaExtractor probe = new MediaExtractor();
        List<Integer> tracks = new ArrayList<>();
        try {
            probe.setDataSource(this, uri, null);
            for (int i = 0; i < probe.getTrackCount(); i++) {
                String mime = probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) tracks.add(i);
            }
        } finally { probe.release(); }
        return tracks;
    }

    /**
     * V0.12 waveform fix. V0.11 decoded EVERY audio track, full file,
     * every sample, with a 10-minute deadline, and only showed anything
     * after it all finished — Cat saw "Waveform loading…" for 5 minutes.
     * Now: FIRST audio track only, low-resolution buckets (<= ~4000),
     * strided sample scan, peaks array published immediately and filled
     * progressively (timeline redraws as they arrive), 12 s stall abort,
     * bounded overall deadline, cancellable via waveformToken, and on
     * failure a fallback message (partial waveform kept if any arrived)
     * instead of hanging. Runs on its own thread; preview is never blocked.
     */
    void decodeWaveform(Uri uri, long durationMs, int token) {
        long dur = Math.max(durationMs, 1000);
        long bucketMs = Math.max(100, dur / 4000);
        int buckets = (int) Math.max(1, dur / bucketMs + 1);
        float[] arr = new float[buckets];
        peaksBucketMs = bucketMs;
        peaks = arr; peaksReadyMs = 0; peaksProgress = 0; peaksError = null;
        peaksLoading = true;
        ui.post(() -> { if (timeline != null) timeline.invalidate(); });
        try {
            List<Integer> tracks = audioTrackIndexes(uri);
            if (tracks.isEmpty()) throw new Exception("no audio track");
            long deadline = System.currentTimeMillis()
                    + Math.min(180000, Math.max(60000, dur / 4));
            decodeTrackWindow(uri, tracks.get(0), arr, 0, dur, bucketMs, 16,
                    pct -> {
                        if (token != waveformToken) return;
                        peaksProgress = pct;
                        peaksReadyMs = dur * pct / 100;
                        ui.post(() -> { if (timeline != null) timeline.invalidate(); });
                    },
                    deadline, () -> token != waveformToken);
            if (token != waveformToken) return;
            peaksReadyMs = dur; peaksProgress = 100;
        } catch (Exception e) {
            if (token != waveformToken) return;
            boolean any = false;
            for (float v : arr) if (v > 0) { any = true; break; }
            if (any) {
                peaksError = "Waveform partial (" + e.getMessage()
                        + ") — preview and markers still work";
            } else {
                peaks = null;
                peaksError = "No waveform (audio could not be decoded: "
                        + e.getMessage() + ") — preview and markers still work";
            }
        } finally {
            if (token == waveformToken) {
                peaksLoading = false;
                ui.post(() -> { if (timeline != null) timeline.invalidate(); });
            }
        }
    }

    /**
     * Decode one audio track between startMs..endMs into per-100ms peaks.
     * Aborts on cancel, on deadline, or if the codec makes no progress for
     * DECODE_STALL_MS (the V0.10 hang). Progress = position inside window.
     */
    void decodeTrackWindow(Uri uri, int track, float[] peaks,
                           long startMs, long endMs, PctCb cb, long deadlineMs)
            throws Exception {
        decodeTrackWindow(uri, track, peaks, startMs, endMs, 100, 1, cb,
                deadlineMs, () -> exportCancelled);
    }

    void decodeTrackWindow(Uri uri, int track, float[] peaks,
                           long startMs, long endMs, long bucketMs, int strideFrames,
                           PctCb cb, long deadlineMs,
                           java.util.function.BooleanSupplier cancelled)
            throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(this, uri, null);
            MediaFormat fmt = ex.getTrackFormat(track);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            ex.selectTrack(track);
            if (startMs > 0) ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            int sampleRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 48000;
            int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            long lastProgressAt = System.currentTimeMillis();
            long lastPctAt = 0;
            while (!outputDone) {
                if (cancelled.getAsBoolean()) throw new Exception("cancelled");
                long now = System.currentTimeMillis();
                if (now > deadlineMs) throw new Exception("analysis timed out");
                if (now - lastProgressAt > DECODE_STALL_MS)
                    throw new Exception("audio decoder stalled");
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(50000);
                    if (inIdx >= 0) {
                        long sampleTimeUs = ex.getSampleTime();
                        if (sampleTimeUs < 0 || sampleTimeUs > endMs * 1000) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            ByteBuffer in = codec.getInputBuffer(inIdx);
                            int size;
                            try { size = ex.readSampleData(in, 0); }
                            catch (Exception tooBig) { size = -2; }
                            if (size == -2) { // sample bigger than codec buffer: skip it
                                codec.queueInputBuffer(inIdx, 0, 0, sampleTimeUs, 0);
                                if (!ex.advance()) inputDone = true;
                                lastProgressAt = now;
                            } else if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, sampleTimeUs, 0);
                                ex.advance();
                                lastProgressAt = now;
                                if (cb != null && now - lastPctAt > 250) {
                                    lastPctAt = now;
                                    long span = Math.max(1, endMs - startMs);
                                    int pct = (int) Math.min(100, Math.max(0,
                                            (sampleTimeUs / 1000 - startMs) * 100 / span));
                                    cb.onPct(pct);
                                }
                            }
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 50000);
                if (outIdx >= 0) {
                    lastProgressAt = System.currentTimeMillis();
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0)
                        outputDone = true;
                    if (info.size > 0) {
                        ByteBuffer out = codec.getOutputBuffer(outIdx);
                        out.position(info.offset); out.limit(info.offset + info.size);
                        long ptsMs = info.presentationTimeUs / 1000;
                        int perBucket = Math.max(1,
                                (int) (sampleRate * (long) channels * bucketMs / 1000));
                        int total = out.remaining() / 2;
                        int step = Math.max(1, strideFrames) * Math.max(1, channels);
                        for (int idx = 0; idx < total; idx += step) {
                            short smp = out.getShort(info.offset + idx * 2);
                            float v = Math.abs(smp) / 32768f;
                            int b = (int) ((ptsMs + (idx / perBucket) * bucketMs) / bucketMs);
                            if (b >= 0 && b < peaks.length && v > peaks[b]) peaks[b] = v;
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    lastProgressAt = System.currentTimeMillis();
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} codec.release(); }
            ex.release();
        }
    }

    void decodeWindowAllTracks(Uri uri, List<Integer> tracks, float[] peaks,
                               long startMs, long endMs, PctCb cb, long deadlineMs)
            throws Exception {
        Exception lastErr = null; int ok = 0;
        for (int track : tracks) {
            try {
                decodeTrackWindow(uri, track, peaks, startMs, endMs, cb, deadlineMs);
                ok++;
            } catch (Exception e) {
                lastErr = e;
                if (exportCancelled) throw e;
                // one bad/stalling track must not hang the rest
            }
        }
        if (ok == 0) throw lastErr != null ? lastErr : new Exception("audio decode failed");
    }

    Analysis analyse(Uri uri, PctCb cb) throws Exception {
        Analysis a = new Analysis();
        a.durationMs = probeDurationMs(uri);
        if (a.durationMs <= 0) throw new Exception("could not read duration");
        a.fps = probeFps(uri);
        List<Integer> tracks = audioTrackIndexes(uri);
        if (tracks.isEmpty()) throw new Exception("no audio track to analyse");
        int buckets = (int) Math.max(1, a.durationMs / 100 + 1);
        a.peaks = new float[buckets];
        long deadline = System.currentTimeMillis() + ANALYSIS_DEADLINE_MS;
        long dur = a.durationMs;
        long headEnd = Math.min(dur, ANALYSIS_WINDOW_MS);
        long tailStart = Math.max(headEnd, dur - ANALYSIS_WINDOW_MS);
        // Head window = analysis 0..25%, tail window = 25..50% of the bar.
        decodeWindowAllTracks(uri, tracks, a.peaks, 0, headEnd,
                pct -> { if (cb != null) cb.onPct(pct / 4); }, deadline);
        if (tailStart < dur) {
            decodeWindowAllTracks(uri, tracks, a.peaks, tailStart, dur,
                    pct -> { if (cb != null) cb.onPct(25 + pct / 4); }, deadline);
        } else if (cb != null) cb.onPct(50);
        // Middle (not decoded) is content by definition.
        for (int i = (int) (headEnd / 100); i < Math.min(buckets, tailStart / 100); i++)
            a.peaks[i] = 1f;
        // Threshold from decoded windows only: guideline -35 dB ≈ 0.0178,
        // raised if the room tone (10th percentile) is louder.
        List<Float> win = new ArrayList<>();
        for (int i = 0; i < Math.min(buckets, headEnd / 100 + 1); i++) win.add(a.peaks[i]);
        for (int i = (int) (tailStart / 100); i < buckets; i++) win.add(a.peaks[i]);
        float[] sorted = new float[win.size()];
        for (int i = 0; i < win.size(); i++) sorted[i] = win.get(i);
        java.util.Arrays.sort(sorted);
        float floor = sorted.length == 0 ? 0
                : sorted[Math.min(sorted.length - 1, sorted.length / 10)];
        a.threshold = Math.min(0.12f, Math.max(0.0178f, floor * 4f));
        // Extend head/tail windows if they are still all silence at the edge
        // (blank longer than one window), up to the deadline.
        int first = firstContent(a.peaks, a.threshold, 0);
        while (first >= headEnd / 100 - 2 && headEnd < tailStart
                && System.currentTimeMillis() < deadline) {
            long next = Math.min(tailStart, headEnd + ANALYSIS_WINDOW_MS);
            decodeWindowAllTracks(uri, tracks, a.peaks, headEnd, next, null, deadline);
            headEnd = next;
            first = firstContent(a.peaks, a.threshold, 0);
        }
        int last = lastContent(a.peaks, a.threshold);
        while (last <= tailStart / 100 + 2 && tailStart > headEnd
                && System.currentTimeMillis() < deadline) {
            long prev = Math.max(headEnd, tailStart - ANALYSIS_WINDOW_MS);
            decodeWindowAllTracks(uri, tracks, a.peaks, prev, tailStart, null, deadline);
            tailStart = prev;
            last = lastContent(a.peaks, a.threshold);
        }
        if (cb != null) cb.onPct(50);
        if (first < 0) throw new Exception("no sound found (all silence?)");
        long bufferMs = Math.round(frameBuffer() * 1000.0 / a.fps);
        a.startMs = Math.max(0, first * 100L - bufferMs);
        a.endMs = Math.min(a.durationMs, (last + 1) * 100L + bufferMs);
        return a;
    }

    int firstContent(float[] p, float thr, int from) {
        for (int i = from; i < p.length; i++) {
            if (p[i] > thr) {
                int hits = 0;
                for (int j = i; j < Math.min(p.length, i + 3); j++) if (p[j] > thr) hits++;
                if (hits >= 2 || i == p.length - 1) return i;
            }
        }
        return -1;
    }

    int lastContent(float[] p, float thr) {
        for (int i = p.length - 1; i >= 0; i--) {
            if (p[i] > thr) {
                int hits = 0;
                for (int j = i; j >= Math.max(0, i - 2); j--) if (p[j] > thr) hits++;
                if (hits >= 2 || i == 0) return i;
            }
        }
        return -1;
    }

    /** Two startings: content, then >=1s silence, then content again, all in first 20 s. */
    long[] twoStartings(Analysis a) {
        int limit = Math.min(a.peaks.length, 200); // 20 s
        int first = firstContent(a.peaks, a.threshold, 0);
        if (first < 0 || first >= limit) return null;
        int i = first;
        // walk through first content (allow short pauses < 1 s)
        int silenceRun = 0, gapStart = -1;
        while (i < limit) {
            if (a.peaks[i] <= a.threshold) {
                if (silenceRun == 0) gapStart = i;
                silenceRun++;
                if (silenceRun >= 10 && gapStart - first >= 5) { // >=1s gap after >=0.5s content
                    int second = firstContent(a.peaks, a.threshold, i);
                    if (second > 0 && second < limit) {
                        long bufferMs = Math.round(frameBuffer() * 1000.0 / a.fps);
                        return new long[]{
                                Math.max(0, first * 100L - bufferMs),
                                Math.max(0, second * 100L - bufferMs)};
                    }
                    return null;
                }
            } else silenceRun = 0;
            i++;
        }
        return null;
    }

    // ================= MANUAL TRIM =================
    void loadManual(Uri uri) {
        resetManual();
        manualUri = uri; manualName = displayName(uri);
        showManual(true);
        new Thread(() -> {
            long d = probeDurationMs(uri);
            ui.post(() -> {
                if (durationMs == 0 && d > 0) {
                    durationMs = d; endMs = d; viewDurMs = d; viewStartMs = 0;
                    refreshManualLabels();
                    if (timeline != null) timeline.invalidate();
                }
            });
            decodeWaveform(uri, Math.max(d, 1000), waveformToken);
        }).start();
    }

    void showManual(boolean fresh) {
        screen = Screen.MANUAL;
        LinearLayout root = rootCol();
        root.setPadding(dp(16), dp(18), dp(16), dp(18));

        // Windows vertical: cat badge + title, Load/Back side by side,
        // Trim Now full width under them. Landscape: one compact row.
        Button load = ghostPill("Load");
        load.setOnClickListener(v -> pickFile(REQ_MANUAL, "video/*", false));
        Button back = ghostPill("← Back");
        back.setOnClickListener(v -> confirmLeaveManual());
        Button trim = pill("Trim Now");
        trim.setOnClickListener(v -> trimManual());
        if (landscape()) {
            LinearLayout header = new LinearLayout(this);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.addView(motifView(true, 44, ORANGE),
                    new LinearLayout.LayoutParams(dp(48), dp(48)));
            TextView title = text(" Manual Trim", 27, WHITE, true);
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(load, new LinearLayout.LayoutParams(dp(150), -2));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(170), -2);
            tlp.leftMargin = dp(8); tlp.rightMargin = dp(8);
            header.addView(trim, tlp);
            header.addView(back, new LinearLayout.LayoutParams(dp(150), -2));
            root.addView(header);
        } else {
            root.addView(headerBlock("Manual Trim", ""));
            LinearLayout loadBack = new LinearLayout(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = dp(10); lp.topMargin = dp(10);
            loadBack.addView(load, lp);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
            lp2.topMargin = dp(10);
            loadBack.addView(back, lp2);
            root.addView(loadBack);
            root.addView(trim, fullBtnLp(10));
        }
        TextView fileLabel = text(manualUri == null
                ? "No video loaded — tap Load to pick a video. Mark start and end; "
                  + "everything before start and after end is trimmed out."
                : manualName, 14, MUTED, false);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.topMargin = dp(10); flp.bottomMargin = dp(6);
        root.addView(fileLabel, flp);

        // preview + volume slider at its side (never overlaps the preview)
        LinearLayout previewRow = new LinearLayout(this);
        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setBackgroundColor(Color.BLACK);
        videoView = new VideoView(this);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        previewBox.addView(videoView, vlp);
        if (manualUri == null) {
            TextView hint = text("Tap Load… to pick a video", 16, MUTED, false);
            hint.setGravity(Gravity.CENTER);
            previewBox.addView(hint, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        }
        previewRow.addView(previewBox, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout volCol = new LinearLayout(this);
        volCol.setOrientation(LinearLayout.VERTICAL);
        volCol.setGravity(Gravity.CENTER_HORIZONTAL);
        volCol.addView(text("🔊", 14, MUTED, false));
        SeekBar vol = new SeekBar(this);
        vol.setMax(100); vol.setProgress((int) (volume * 100));
        vol.setRotation(-90);
        vol.setContentDescription("Volume");
        styleSeek(vol);
        LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(dp(150), dp(40));
        volLp.topMargin = dp(58); volLp.bottomMargin = dp(58);
        volCol.addView(vol, volLp);
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                volume = p / 100f; applyVolume();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        previewRow.addView(volCol, new LinearLayout.LayoutParams(dp(52), -1));
        root.addView(previewRow, new LinearLayout.LayoutParams(-1, 0, 1));

        // scrub bar below preview
        scrubBar = new SeekBar(this);
        scrubBar.setMax(1000);
        scrubBar.setContentDescription("Scrub");
        styleSeek(scrubBar);
        scrubBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user && durationMs > 0) seekTo(p * durationMs / 1000);
            }
            public void onStartTrackingTouch(SeekBar s) { scrubbing = true; }
            public void onStopTrackingTouch(SeekBar s) { scrubbing = false; }
        });
        root.addView(scrubBar);

        // round soft orange transport below preview, Windows order:
        // Play, Restart, Snap Start, Snap End, Zoom -, Zoom +
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setGravity(Gravity.CENTER);
        View playWrap = roundBtn("▶", "Play", v -> togglePlay());
        playBtn = (Button) playWrap.getTag();
        btnRow.addView(playWrap);
        btnRow.addView(roundBtn("↻", "Restart", v -> {
            if (manualUri != null) { pushUndo(); startMs = 0; endMs = durationMs; seekTo(0); refreshManualLabels(); if (timeline != null) timeline.invalidate(); }
        }));
        btnRow.addView(roundBtn("◎←", "Snap\nStart", v -> snap(true)));
        btnRow.addView(roundBtn("◎→", "Snap\nEnd", v -> snap(false)));
        btnRow.addView(roundBtn("−", "Zoom −", v -> zoomTimeline(0.5f)));
        btnRow.addView(roundBtn("+", "Zoom +", v -> zoomTimeline(2f)));
        root.addView(btnRow);

        // Keep timestamps left (timestamps only, single line);
        // playhead time right. Status left; undo/redo corner right,
        // directly above the timeline.
        LinearLayout stampRow = new LinearLayout(this);
        stampRow.setGravity(Gravity.BOTTOM);
        stampsText = text("", 14, WHITE, false);
        stampsText.setSingleLine(true);
        stampRow.addView(stampsText, new LinearLayout.LayoutParams(0, -2, 1));
        playheadText = text(fmt(playheadMs), 14, WHITE, false);
        stampRow.addView(playheadText);
        root.addView(stampRow);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.BOTTOM);
        statusText = text("Preview loading", 13, MUTED, false);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, -2, 1));
        statusRow.addView(roundBtn("↩", "Undo", v -> undo(), true));
        statusRow.addView(roundBtn("↪", "Redo", v -> redo(), true));
        root.addView(statusRow);

        // waveform timeline at the bottom
        timeline = new TimelineView();
        root.addView(timeline, new LinearLayout.LayoutParams(-1, dp(landscape() ? 84 : 132)));
        root.addView(text("Drag markers/playhead · pinch timeline to zoom · drag top strip to scroll", 11, MUTED, false));

        setContentView(root);
        prepared = false;
        if (manualUri != null) {
            videoView.setVideoURI(manualUri);
            videoView.setOnPreparedListener(mp -> {
                prepared = true; playerRef = mp;
                if (durationMs == 0) {
                    durationMs = mp.getDuration(); endMs = durationMs;
                    viewDurMs = durationMs; viewStartMs = 0;
                }
                statusText.setText("Preview ready");
                applyVolume();
                if (playheadMs > 0) videoView.seekTo((int) playheadMs);
                refreshManualLabels();
                if (timeline != null) timeline.invalidate();
            });
            videoView.setOnErrorListener((mp, what, extra) -> {
                statusText.setText("Preview loading");
                toast("Preview could not play this file (codec?) — trimming may still work");
                return true;
            });
            videoView.setOnCompletionListener(mp -> { refreshPlayBtn(); });
        } else {
            statusText.setText("Preview loading");
        }
        refreshManualLabels();
        startTicker();
    }

    void confirmLeaveManual() {
        if (manualUri == null) { showHome(); return; }
        styleDialog(new AlertDialog.Builder(this)
                .setTitle("Leave Manual Trim?")
                .setMessage("The loaded footage and markers will be cleared.")
                .setPositiveButton("Yes, leave", (d, w) -> { resetManual(); showHome(); })
                .setNegativeButton("Stay", null)
                .show());
    }

    @Override public void onBackPressed() {
        if (screen == Screen.MANUAL) confirmLeaveManual();
        else if (screen == Screen.HOME) super.onBackPressed();
        else if (!autoRunning) showHome();
    }

    void applyVolume() {
        // VideoView keeps its MediaPlayer private; reach it reflectively for volume.
        // If that ever fails the slider is harmless and system volume still applies.
        try {
            if (playerRef != null) playerRef.setVolume(volume, volume);
        } catch (Exception ignored) {}
    }

    void seekTo(long ms) {
        playheadMs = Math.max(0, Math.min(durationMs, ms));
        if (videoView != null && prepared) videoView.seekTo((int) playheadMs);
        refreshManualLabels();
        if (timeline != null) timeline.invalidate();
    }

    void togglePlay() {
        if (videoView == null || manualUri == null) { toast("Load a video first"); return; }
        if (videoView.isPlaying()) videoView.pause();
        else {
            if (playheadMs < startMs || playheadMs >= endMs) seekTo(startMs);
            videoView.start();
        }
        refreshPlayBtn();
    }

    void refreshPlayBtn() {
        if (playBtn != null)
            playBtn.setText(videoView != null && videoView.isPlaying() ? "❚❚" : "▶");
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
        refreshManualLabels(); if (timeline != null) timeline.invalidate();
    }

    void redo() {
        if (redoStack.isEmpty()) { toast("Nothing to redo"); return; }
        undoStack.push(new long[]{startMs, endMs});
        long[] s = redoStack.pop(); startMs = s[0]; endMs = s[1];
        refreshManualLabels(); if (timeline != null) timeline.invalidate();
    }

    void snap(boolean isStart) {
        if (manualUri == null) return;
        pushUndo();
        if (isStart) startMs = Math.min(playheadMs, endMs);
        else endMs = Math.max(playheadMs, startMs);
        refreshManualLabels(); if (timeline != null) timeline.invalidate();
    }

    void zoomTimeline(float factor) {
        if (durationMs <= 0) return;
        long center = playheadMs;
        long newDur = (long) (viewDurMs / factor);
        newDur = Math.max(1000, Math.min(durationMs, newDur));
        viewStartMs = Math.max(0, Math.min(durationMs - newDur, center - newDur / 2));
        viewDurMs = newDur;
        if (timeline != null) timeline.invalidate();
    }

    void refreshManualLabels() {
        if (stampsText != null)
            stampsText.setText(fmt(startMs) + " – " + fmt(endMs));
        if (playheadText != null) playheadText.setText(fmt(playheadMs));
        if (scrubBar != null && durationMs > 0 && !scrubbing)
            scrubBar.setProgress((int) (playheadMs * 1000 / durationMs));
    }

    void startTicker() {
        stopTicker();
        ticker = new Runnable() {
            public void run() {
                if (screen != Screen.MANUAL) return;
                if (videoView != null && prepared && videoView.isPlaying()) {
                    playheadMs = videoView.getCurrentPosition();
                    if (endMs > startMs && playheadMs >= endMs) {
                        videoView.pause(); seekTo(endMs);
                    }
                    refreshManualLabels();
                    if (timeline != null) timeline.invalidate();
                    refreshPlayBtn();
                }
                ui.postDelayed(this, 100);
            }
        };
        ui.postDelayed(ticker, 100);
    }

    void stopTicker() { if (ticker != null) ui.removeCallbacks(ticker); }

    void trimManual() {
        if (manualUri == null) { toast("Load a video first"); return; }
        if (endMs <= startMs) { toast("End must be after start"); return; }
        if (videoView != null && videoView.isPlaying()) videoView.pause();
        exportCancelled = false;
        completedOutputs = new ArrayList<>();
        showProgress("Manual Trim", 1);
        final Uri uri = manualUri; final String name = manualName;
        final long s = startMs, e = endMs;
        new Thread(() -> {
            try {
                ExportResult res = exportTrim(uri, name, s, e,
                        pct -> updateProgress(0, 1, name + "  " + pct + "%"));
                Item out = new Item(); out.uri = res.uri; out.name = res.name;
                completedOutputs.add(out);
                completedReport = "✓ " + name + " → " + res.name + "  (" + fmt(s) + " → " + fmt(e) + ")";
                lastFailed = new ArrayList<>();
            } catch (Exception ex) {
                completedReport = "✗ " + name + " — " + ex.getMessage();
                Item it = new Item(); it.uri = uri; it.name = name; it.failed = true;
                it.startMs = s; it.endMs = e;
                lastFailed = new ArrayList<>(); lastFailed.add(it);
            }
            ui.post(() -> { hideProgress(); playCompletionSound(false); showCompleted(); });
        }).start();
    }

    // keyboard (Bluetooth / tablet keyboards): space, arrows, [ ], Ctrl+Z / Ctrl+Shift+Z
    @Override public boolean dispatchKeyEvent(KeyEvent ev) {
        if (screen == Screen.MANUAL && ev.getAction() == KeyEvent.ACTION_DOWN) {
            boolean ctrl = ev.isCtrlPressed(), shift = ev.isShiftPressed();
            switch (ev.getKeyCode()) {
                case KeyEvent.KEYCODE_SPACE: togglePlay(); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_LEFT_BRACKET: break;
                default: break;
            }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) { seekTo(playheadMs - (shift ? 30000 : 5000)); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) { seekTo(playheadMs + (shift ? 30000 : 5000)); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_LEFT_BRACKET) { snap(true); return true; }
            if (ev.getKeyCode() == KeyEvent.KEYCODE_RIGHT_BRACKET) { snap(false); return true; }
            if (ctrl && ev.getKeyCode() == KeyEvent.KEYCODE_Z) { if (shift) redo(); else undo(); return true; }
            if (ctrl && ev.getKeyCode() == KeyEvent.KEYCODE_Y) { redo(); return true; }
        }
        return super.dispatchKeyEvent(ev);
    }

    // ================= waveform timeline =================
    class TimelineView extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ScaleGestureDetector pinch;
        int dragMode = 0; // 0 none, 1 start, 2 end, 3 playhead, 4 pan
        float lastX;
        boolean moved;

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
                            viewDurMs = newDur;
                            invalidate();
                            return true;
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
                c.drawText(manualUri == null ? "Waveform timeline" : "Preview loading", dp(12), h / 2f, paint);
                return;
            }
            if (viewDurMs <= 0) { viewDurMs = durationMs; viewStartMs = 0; }
            float sx = timeToX(startMs), ex = timeToX(endMs), px = timeToX(playheadMs);
            // dim outside selection
            paint.setColor(Color.argb(110, 0, 0, 0));
            c.drawRect(0, 0, Math.max(0, sx), h, paint);
            c.drawRect(Math.min(w, ex), 0, w, h, paint);
            // waveform peaks (progressive: only the decoded part is drawn)
            float[] pk = peaks;
            if (pk != null) {
                int bars = Math.max(1, w / dp(3));
                for (int i = 0; i < bars; i++) {
                    long t0 = viewStartMs + viewDurMs * i / bars;
                    long t1 = viewStartMs + viewDurMs * (i + 1) / bars;
                    float peak = 0;
                    if (peaksLoading && t0 > peaksReadyMs) continue;
                    int b0 = (int) (t0 / peaksBucketMs),
                        b1 = Math.max(b0 + 1, (int) (t1 / peaksBucketMs));
                    for (int b = b0; b < b1 && b < pk.length; b++)
                        if (b >= 0 && pk[b] > peak) peak = pk[b];
                    float x = i * (float) w / bars;
                    float bh = Math.max(dp(2), peak * (h - dp(16)));
                    boolean inSel = t0 >= startMs && t0 <= endMs;
                    paint.setColor(inSel ? Color.rgb(0x9F,0xC3,0xE8) : Color.rgb(0x5E,0x6E,0x96));
                    c.drawRect(x, (h - bh) / 2f, x + dp(2), (h + bh) / 2f, paint);
                }
            } else if (!peaksLoading) {
                paint.setColor(MUTED); paint.setTextSize(dp(12));
                c.drawText(peaksError != null ? peaksError
                        : "No waveform (audio could not be decoded)",
                        dp(12), h / 2f, paint);
            }
            if (peaksLoading) {
                paint.setColor(MUTED); paint.setTextSize(dp(12));
                c.drawText("Waveform loading… " + peaksProgress + "%",
                        dp(12), dp(16), paint);
            } else if (pk != null && peaksError != null) {
                paint.setColor(MUTED); paint.setTextSize(dp(12));
                c.drawText(peaksError, dp(12), dp(16), paint);
            }
            // selection border
            paint.setColor(ORANGE); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2));
            c.drawRect(Math.max(1, sx), 1, Math.min(w - 1, ex), h - 1, paint);
            paint.setStyle(Paint.Style.FILL);
            // handles
            drawHandle(c, sx, h); drawHandle(c, ex, h);
            // playhead
            paint.setColor(WHITE); paint.setStrokeWidth(dp(2));
            c.drawLine(px, 0, px, h, paint);
            android.graphics.Path tri = new android.graphics.Path();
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
                    float sx = timeToX(startMs), ex = timeToX(endMs), px = timeToX(playheadMs);
                    if (y < dp(18) && viewDurMs < durationMs) dragMode = 4; // top strip pans
                    else if (Math.abs(x - sx) < dp(28)) { dragMode = 1; pushUndo(); }
                    else if (Math.abs(x - ex) < dp(28)) { dragMode = 2; pushUndo(); }
                    else { dragMode = 3; seekTo(xToTime(x)); }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    moved = true;
                    long t = Math.max(0, Math.min(durationMs, xToTime(x)));
                    if (dragMode == 1) { startMs = Math.min(t, endMs); refreshManualLabels(); }
                    else if (dragMode == 2) { endMs = Math.max(t, startMs); refreshManualLabels(); }
                    else if (dragMode == 3) seekTo(t);
                    else if (dragMode == 4) {
                        long dt = (long) ((lastX - x) / getWidth() * viewDurMs);
                        viewStartMs = Math.max(0, Math.min(durationMs - viewDurMs, viewStartMs + dt));
                    }
                    lastX = x; invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if ((dragMode == 1 || dragMode == 2) && !moved) {
                        // tap on a handle without moving: drop the undo entry we pushed
                        if (!undoStack.isEmpty()) undoStack.pop();
                    }
                    dragMode = 0;
                    return true;
            }
            return true;
        }
    }

    // ================= export (stream copy) =================
    interface ProgressCb { void onPct(int pct); }

    static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        String b = dot > 0 ? name.substring(0, dot) : name;
        return b.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    Set<String> existingOutputNames() {
        Set<String> names = new HashSet<>();
        String tree = outputTree();
        try {
            if (tree == null) {
                Uri col = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                try (Cursor c = getContentResolver().query(col,
                        new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                        MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                        new String[]{DEFAULT_REL_PATH + "%"}, null)) {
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

    String uniqueName(String sourceName) {
        String base = baseName(sourceName);
        Set<String> existing = existingOutputNames();
        String candidate = base + ".mp4";
        int n = 1;
        while (existing.contains(candidate)) {
            candidate = String.format(Locale.US, "%s%02d.mp4", base, n++);
        }
        return candidate;
    }

    Uri createOutput(String displayName) throws Exception {
        String tree = outputTree();
        if (tree == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, DEFAULT_REL_PATH);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (uri == null) throw new Exception("could not create output in " + DEFAULT_REL_PATH);
            return uri;
        }
        Uri treeUri = Uri.parse(tree);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri,
                DocumentsContract.getTreeDocumentId(treeUri));
        Uri uri = DocumentsContract.createDocument(getContentResolver(), parent, "video/mp4", displayName);
        if (uri == null) throw new Exception("could not create output in chosen folder");
        return uri;
    }

    void finishOutput(Uri uri) {
        if (outputTree() == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            try { getContentResolver().update(uri, v, null, null); } catch (Exception ignored) {}
        }
    }

    /**
     * Stream-copy trim: every video/audio track, samples between the keyframe
     * at-or-before startMs and endMs, timestamps rebased. Fast and lossless,
     * but the cut can begin up to one GOP before the chosen start, and the
     * result is a regular MP4 (not fragmented/Hybrid). Codecs the MP4 muxer
     * cannot hold will fail honestly rather than silently dropping tracks.
     */
    static class ExportResult { String name; Uri uri; }

    ExportResult exportTrim(Uri src, String sourceName, long start, long end, ProgressCb cb) throws Exception {
        String outName = uniqueName(sourceName);
        Uri outUri = createOutput(outName);
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer muxer = null;
        ParcelFileDescriptor pfd = null;
        boolean ok = false;
        try {
            ex.setDataSource(this, src, null);
            pfd = getContentResolver().openFileDescriptor(outUri, "w");
            if (pfd == null) throw new Exception("could not open output file");
            muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            int trackCount = ex.getTrackCount();
            int[] muxTrack = new int[trackCount];
            long[] lastPts = new long[trackCount];
            java.util.Arrays.fill(muxTrack, -1);
            java.util.Arrays.fill(lastPts, -1);
            int kept = 0;
            for (int i = 0; i < trackCount; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null || !(mime.startsWith("video/") || mime.startsWith("audio/"))) continue;
                ex.selectTrack(i);
                if (mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_ROTATION))
                    muxer.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION));
                muxTrack[i] = muxer.addTrack(f);
                kept++;
            }
            if (kept == 0) throw new Exception("no video/audio tracks found");

            long startUs = start * 1000, endUs = end * 1000;
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            muxer.start();
            ByteBuffer buf = ByteBuffer.allocate(2 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long baseUs = -1;
            int lastPct = -1;
            while (true) {
                if (exportCancelled) throw new Exception("cancelled");
                int track = ex.getSampleTrackIndex();
                if (track < 0) break;
                long pts = ex.getSampleTime();
                if (pts > endUs) break;
                int size = ex.getSampleSize() > Integer.MAX_VALUE ? -1 : (int) ex.getSampleSize();
                if (size < 0) break;
                if (size > buf.capacity()) buf = ByteBuffer.allocate(size);
                buf.clear();
                int read = ex.readSampleData(buf, 0);
                if (read < 0) break;
                if (muxTrack[track] >= 0) {
                    if (baseUs < 0) baseUs = pts;
                    long outPts = Math.max(0, pts - baseUs);
                    if (outPts <= lastPts[track]) outPts = lastPts[track] + 1;
                    lastPts[track] = outPts;
                    info.offset = 0; info.size = read;
                    info.presentationTimeUs = outPts;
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
            muxer.stop();
            ok = true;
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) {} }
            ex.release();
            if (pfd != null) { try { pfd.close(); } catch (Exception ignored) {} }
            if (ok) finishOutput(outUri);
            else { try { getContentResolver().delete(outUri, null, null); } catch (Exception ignored) {} }
        }
        if (cb != null) cb.onPct(100);
        ExportResult r = new ExportResult(); r.name = outName; r.uri = outUri;
        return r;
    }

    // ================= progress / completed / sound =================
    void showProgress(String title, int total) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(8));
        progressText = text("Starting…", 15, WHITE, false);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.getProgressDrawable().setTint(ORANGE);
        box.addView(progressText);
        box.addView(progressBar);
        progressDialog = styleDialog(new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> exportCancelled = true)
                .show());
    }

    void updateProgress(int idx, int total, String label) {
        ui.post(() -> {
            if (progressText != null)
                progressText.setText((total > 1 ? (idx + 1) + " / " + total + "  " : "") + label);
            if (progressBar != null) {
                int pct = 0;
                int sp = label.lastIndexOf(' ');
                if (label.endsWith("%") && sp > 0) {
                    try { pct = Integer.parseInt(label.substring(sp + 1, label.length() - 1)); }
                    catch (Exception ignored) {}
                }
                progressBar.setProgress(total > 1 ? (idx * 100 + pct) / total : pct);
            }
        });
    }

    void hideProgress() {
        if (progressDialog != null) { progressDialog.dismiss(); progressDialog = null; }
    }

    void showCompleted() {
        screen = Screen.COMPLETED; stopTicker();
        LinearLayout root = rootCol();
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView paw = motifView(false, landscape() ? 72 : 110, ORANGE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(landscape() ? 72 : 110), dp(landscape() ? 72 : 110));
        plp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(paw, plp);
        TextView title = text("Completed", 34, ORANGE, true); title.setGravity(Gravity.CENTER);
        root.addView(title);
        root.addView(spacer(12));
        ScrollView sv = new ScrollView(this);
        sv.setBackground(panelBg(16));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView report = text(completedReport + "\n\nSaved to: " + outputLabel(), 15, WHITE, false);
        body.addView(report);
        // V0.12: tap an output name to play it (no Open Output Folder).
        List<Item> outs;
        synchronized (completedOutputs) { outs = new ArrayList<>(completedOutputs); }
        if (!outs.isEmpty()) {
            TextView hint = text("\nTap an output name to play it:", 13, MUTED, false);
            body.addView(hint);
            for (Item out : outs) {
                TextView row = text("▶  " + out.name, 16, ORANGE_SOFT, true);
                row.setPadding(dp(8), dp(12), dp(8), dp(12));
                row.setBackground(panelBg(10));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.topMargin = dp(8);
                final Uri outUri = out.uri;
                row.setOnClickListener(v -> playOutput(outUri));
                body.addView(row, rlp);
            }
        }
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        if (!lastFailed.isEmpty()) {
            Button redo = ghostPill("Redo Failed Exports (" + lastFailed.size() + ")");
            redo.setOnClickListener(v -> {
                List<Item> failed = new ArrayList<>(lastFailed);
                if (failed.size() == 1 && failed.get(0).endMs > failed.get(0).startMs
                        && failed.get(0).uri != null && manualUri != null
                        && failed.get(0).uri.equals(manualUri)) {
                    showManual(false);
                    trimManual();
                } else {
                    for (Item it : failed) { it.done = false; if (!queue.contains(it)) queue.add(it); }
                    showAuto();
                    startAuto(failed);
                }
            });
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

    /** V0.12: open a finished output in the user's video player. */
    void playOutput(Uri uri) {
        if (uri == null) { toast("Output file not found"); return; }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "video/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(i); }
        catch (Exception e) {
            toast("No video player found — the file is in " + outputLabel());
        }
    }

    void playCompletionSound(boolean test) {
        if (!test && !soundOn()) return;
        new Thread(() -> {
            try {
                MediaPlayer mp = new MediaPlayer();
                String custom = customSoundPath();
                if (custom != null && new File(custom).exists()) {
                    mp.setDataSource(custom);
                } else {
                    AssetFileDescriptor afd = getAssets().openFd("meow.wav");
                    mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                    afd.close();
                }
                mp.setOnCompletionListener(MediaPlayer::release);
                mp.prepare();
                mp.start();
            } catch (Exception ignored) {}
        }).start();
    }
}
