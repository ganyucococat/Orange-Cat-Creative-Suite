package com.orangecat.pngtuber;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.pm.ActivityInfo;
import android.widget.SeekBar;
import android.widget.Switch;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

// OrangeCatPng 0.28Stable
// Model = 4 states (PRISM Live style): mouth open/closed x eyes open/closed.
// Models + recordings live in DCIM/Orange Cat PNGtuber so they survive updates;
// everything outside DCIM is treated as disposable cache.
public class MainActivity extends Activity {
    static final String DCIM_ROOT = "DCIM/Orange Cat PNGtuber";
    static final String DCIM_MODELS = DCIM_ROOT + "/Models";
    // state index: 0 closed mouth/open eyes, 1 open mouth/open eyes,
    //              2 closed mouth/closed eyes, 3 open mouth/closed eyes
    static final String[] STATE_FILES = {
            "closed-mouth-open-eyes", "open-mouth-open-eyes",
            "closed-mouth-closed-eyes", "open-mouth-closed-eyes"};
    static final String[] STATE_LABELS = {
            "Closed mouth\nOpen eyes", "Open mouth\nOpen eyes",
            "Closed mouth\nClosed eyes", "Open mouth\nClosed eyes"};
    static final int REQ_PICK = 10, REQ_PROJECTION = 11, REQ_PERMS = 12;

    final Handler ui = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;

    // ---- model data ----
    static class Expression {
        String name;
        Uri[] stateUris = new Uri[4];
        Bitmap[] bitmaps = new Bitmap[4];
        boolean active, silent;
    }
    static class Model {
        String name;
        Uri[] stateUris = new Uri[4];      // DCIM copies (Main)
        Bitmap[] bitmaps = new Bitmap[4];
        java.util.List<Expression> expressions = new ArrayList<>();
    }
    final Map<String, Model> models = new LinkedHashMap<>();
    Model currentModel;

    // ---- editor state ----
    String editingName;                     // null = new model
    final Uri[] editorUris = new Uri[4];
    final Bitmap[] editorBitmaps = new Bitmap[4];
    ImageView[] slotViews;
    EditText nameField;
    int pickSlot = -1;
    int pickExpr = -1;                     // -1 = Main
    boolean editorDirty;
    static class EditorExpr {
        String name = "";
        String origName = "";
        Uri[] uris = new Uri[4];
        Bitmap[] bitmaps = new Bitmap[4];
        ImageView[] views = new ImageView[4];
        EditText nameField;
        boolean active, silent;
    }
    final java.util.List<EditorExpr> editorExprs = new ArrayList<>();
    Model editingExisting;
    LinearLayout editorRoot;
    // emote runtime
    Expression currentExpr;                // null = Main
    int silentSeconds = 10;
    long lastAudioMs, lastExprSwitchMs;
    boolean exprHotkeyMode;
    boolean autoPitchMode;                 // false = Timer, true = Pitch
    int minEmoteSeconds = 3;
    volatile double baselinePitch;
    volatile boolean pitchTrigger;
    boolean animPopping;
    float poppingAmount = 0.1f;
    long popStartMs;
    int customBgColor = Color.rgb(0, 255, 0);
    volatile double currentRms;
    AlertDialog settingsDialog;
    int timerSeconds = 10;
    ScrollView editorScroll;
    boolean sceneApplied;
    boolean bounceContinuous, poppingContinuous;
    long emoteHoldUntil;
    Expression lastAutoExpr;
    // hotkeys
    static class Hotkey { String name; String emote; }
    java.util.List<Hotkey> hotkeys = new ArrayList<>();
    float hotkeyOpacity = 0.20f;
    float barX = 12, barY = 90, barScale = 1f;
    boolean hotkeyTimerMode = true;
    int hotkeyTimerSeconds = 3;
    Expression hotkeyExpr;
    long hotkeyUntil;
    boolean hotkeyHeld;
    LinearLayout hotkeyBar;
    boolean repositionMode;
    String screen = "home";
    java.util.List<String> deletedExprNames = new ArrayList<>();
    long lastBackPressMs;
    int modelChangeSeconds = 5;
    boolean cameraMode, cameraOn, frontCamera, photoMode = true;
    boolean snapshotMode, vlogMode, squareMode, muted;
    android.graphics.Bitmap stillBitmap;
    // Single-image (still) lock: once Cat manually switches to a still
    // image it stays until she manually selects a model again. Auto
    // emote switching (pitch/timer/silent) must not revert it to the
    // PNGtuber model/emotes on its own.
    boolean stillImageActive;
    final android.graphics.Bitmap[] stillStateBitmaps =
            new android.graphics.Bitmap[4];
    View squareOverlay;
    Button captureButton, videoPhotoButton;
    GradientDrawable captureDrawable;
    // camera zoom / focus
    float cameraZoom = 1f, maxDigitalZoom = 1f;
    android.hardware.camera2.CameraCaptureSession cameraSession;
    android.hardware.camera2.CaptureRequest.Builder previewBuilder;
    android.graphics.Rect activeArray;
    android.hardware.camera2.params.MeteringRectangle focusRegion;
    boolean cameraFacingFront;
    // Brightness/exposure drag (Settings > General on/off, default on):
    // drag up/down on the camera feed while the model is not selected
    // (not in transform) to adjust AE compensation. Up = brighter.
    boolean brightnessDragOn = true;
    int exposureCompensation = 0;      // in camera AE steps
    int exposureMin = 0, exposureMax = 0;
    float exposureStepEv = 0f;         // EV per step
    boolean animLoopRunning, blinkScheduled, autoResizeCached = true;
    int settingsTab = 0, settingsScrollY = 0;
    String chosenCameraId;
    String chosenMicKey, chosenMicName; // null = Auto (USB > Device > Bluetooth)
    ScrollView settingsScroll;
    android.view.TextureView cameraTexture;
    android.hardware.camera2.CameraDevice cameraDevice;
    TextView timerText;
    long recordStartMs;
    // Recording timer (all modes): counts up while recording, 00.00 otherwise.
    final Runnable timerTick = new Runnable() {
        public void run() {
            if (!recording) { resetTimerText(); return; }
            updateTimerText();
            ui.postDelayed(this, 100);
        }
    };
    void updateTimerText() {
        if (timerText == null) return;
        long sec = Math.max(0, (android.os.SystemClock.elapsedRealtime() - recordStartMs) / 1000);
        timerText.setText(String.format(Locale.US, "%02d.%02d", sec / 60, sec % 60));
    }
    void resetTimerText() {
        ui.removeCallbacks(timerTick);
        if (timerText != null) timerText.setText("00.00");
    }
    void startTimer() {
        recordStartMs = android.os.SystemClock.elapsedRealtime();
        ui.removeCallbacks(timerTick);
        updateTimerText();
        ui.postDelayed(timerTick, 100);
    }
    int videoQuality = 2; // 0 Low 1 Medium 2 High(default)
    String recordDirUri, recordDirName;

    // ---- model mode ----
    ModelView modelView;
    LinearLayout modelButtons;
    boolean mouthOpen, eyesClosed;
    long mouthHoldUntil;
    AudioRecord mic;
    Thread micThread;
    volatile boolean micRunning;
    final Random random = new Random();
    // settings (General + Animation)
    float sensitivity = 0.045f;
    int bgColor = Color.rgb(0, 255, 0);
    boolean animBlinking = true, animBreathing = true, animBounce = true, animFloat = false;
    float bounceAmount = 0.1f, floatAmount = 0.1f;
    boolean orientationLocked;
    boolean bgImageOn;
    String bgImageName;
    Bitmap bgBitmap;
    final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    float bgScale = 1f, bgOffX, bgOffY;
    static final int REQ_BG_PICK = 13, REQ_REC_DIR = 14, REQ_STILL = 15;
    static final int REQ_IMPORT_ZIP = 16, REQ_RESTORE_ZIP = 17;
    long bounceStartMs;
    long lastPitchDetectMs;

    // ---- recording ----
    MediaProjection projection;
    VirtualDisplay virtualDisplay;
    MediaRecorder recorder;
    ParcelFileDescriptor recordPfd;
    Uri recordUri;
    boolean recording;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("orangecatpng", MODE_PRIVATE);
        wipeCacheOnVersionChange();
        requestNeededPermissions();
        loadSettings();
        loadSettingsFromDcim();
        loadModelsFromDcim();
        new Thread(() -> writeDcimText(DCIM_ROOT + "/Settings/", ".keep",
                "OrangeCatPng settings folder\n")).start();
        showHome();
    }

    // New build installed over old: delete all data outside DCIM (cache/settings),
    // then rebuild state from DCIM only.
    void wipeCacheOnVersionChange() {
        String version = "0.00";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) {}
        if (!version.equals(prefs.getString("installedVersion", null))) {
            deleteRecursive(getCacheDir());
            String last = readLastSelectedFromDcim();
            prefs.edit().clear()
                    .putString("installedVersion", version)
                    .putString("lastModel", last)
                    .apply();
        }
    }

    void deleteRecursive(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        if (!f.equals(getCacheDir())) f.delete();
    }

    void requestNeededPermissions() {
        List<String> want = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            want.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            want.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!want.isEmpty()) requestPermissions(want.toArray(new String[0]), REQ_PERMS);
    }

    // ================= DCIM storage =================
    void loadModelsFromDcim() {
        models.clear();
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH};
        String sel = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?";
        try (Cursor c = getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, sel,
                new String[]{DCIM_MODELS + "/%"}, MediaStore.Images.Media.DISPLAY_NAME)) {
            java.util.Set<String> hidden = readHiddenModels();
            if (c != null) while (c.moveToNext()) {
                long id = c.getLong(0);
                String display = c.getString(1);
                String rel = c.getString(2);
                if (display == null || rel == null) continue;
                String[] parts = rel.replaceAll("/+$", "").split("/");
                // .../Models/<model>/  or  .../Models/<model>/Emotes/<emote>/
                int mi = java.util.Arrays.asList(parts).indexOf("Models");
                if (mi < 0 || mi + 1 >= parts.length) continue;
                String modelName = parts[mi + 1];
                if (hidden.contains(modelName) || "Trashcan".equals(modelName)) continue;
                String base = display.replaceAll("\\.[^.]+$", "");
                Uri uri = Uri.withAppendedPath(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, String.valueOf(id));
                for (int i = 0; i < 4; i++) {
                    if (!STATE_FILES[i].equals(base)) continue;
                    Model m = models.computeIfAbsent(modelName, n -> {
                        Model mm = new Model(); mm.name = n; return mm;
                    });
                    if (parts.length == mi + 2) {
                        m.stateUris[i] = uri;
                    } else if (parts.length == mi + 4 && "Emotes".equals(parts[mi + 2])) {
                        String emoteName = parts[mi + 3];
                        Expression ex = null;
                        for (Expression e : m.expressions)
                            if (e.name.equals(emoteName)) ex = e;
                        if (ex == null) {
                            ex = new Expression(); ex.name = emoteName;
                            m.expressions.add(ex);
                        }
                        ex.stateUris[i] = uri;
                    }
                }
            }
            for (Model m : models.values()) readEmoteMeta(m);
        } catch (Exception e) {
            toast("Could not read models from DCIM: " + e.getMessage());
        }
        // drop incomplete models from gallery? keep, editor can fix them
        String last = prefs.getString("lastModel", null);
        if (last != null && models.containsKey(last)) currentModel = models.get(last);
        else if (!models.isEmpty()) currentModel = models.values().iterator().next();
    }


    java.util.Set<String> readHiddenModels() {
        java.util.Set<String> out = new java.util.HashSet<>(
                prefs.getStringSet("hiddenModels", new java.util.HashSet<>()));
        String txt = readDcimText(DCIM_ROOT + "/", "hidden-models.txt");
        if (txt != null) for (String line : txt.split("\n"))
            if (!line.trim().isEmpty()) out.add(line.trim());
        return out;
    }
    void writeHiddenModels(java.util.Set<String> hidden) {
        writeDcimText(DCIM_ROOT + "/", "hidden-models.txt",
                String.join("\n", hidden));
    }
    String readDcimText(String rel, String name) {
        try (Cursor c = getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID},
                MediaStore.Files.FileColumns.DISPLAY_NAME + "=?",
                new String[]{name}, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")) {
            if (c != null && c.moveToFirst()) {
                Uri uri = Uri.withAppendedPath(
                        MediaStore.Files.getContentUri("external"),
                        String.valueOf(c.getLong(0)));
                try (InputStream in = getContentResolver().openInputStream(uri);
                     java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                    byte[] buf = new byte[4096]; int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    return bos.toString("UTF-8");
                }
            }
        } catch (Exception ignored) {}
        return null;
    }
    void writeDcimText(String rel, String name, String text) {
        try {
            getContentResolver().delete(MediaStore.Files.getContentUri("external"),
                    MediaStore.Files.FileColumns.RELATIVE_PATH + "=? AND " +
                            MediaStore.Files.FileColumns.DISPLAY_NAME + "=?",
                    new String[]{rel, name});
            ContentValues v = new ContentValues();
            v.put(MediaStore.Files.FileColumns.DISPLAY_NAME, name);
            v.put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain");
            v.put(MediaStore.Files.FileColumns.RELATIVE_PATH, rel);
            Uri uri = getContentResolver().insert(
                    MediaStore.Files.getContentUri("external"), v);
            if (uri != null) try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                out.write(text.getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }
    void readEmoteMeta(Model m) {
        for (Expression e : m.expressions) {
            String key = "emote|" + m.name + "|" + e.name;
            if (prefs.contains(key + "|active"))
                e.active = prefs.getBoolean(key + "|active", false);
            if (prefs.contains(key + "|silent"))
                e.silent = prefs.getBoolean(key + "|silent", false);
        }
        String txt = readDcimText(DCIM_MODELS + "/" + m.name + "/", "emotes.txt");
        if (txt == null) return;
        // prefs (latest toggle) win over file
        java.util.Map<String, Boolean> prefActive = new java.util.HashMap<>();
        for (Expression e : m.expressions) {
            String key = "emote|" + m.name + "|" + e.name;
            if (prefs.contains(key + "|active"))
                prefActive.put(e.name, prefs.getBoolean(key + "|active", false));
        }
        for (String line : txt.split("\n")) {
            String[] f = line.split("\t");
            if (f.length < 3) continue;
            for (Expression e : m.expressions) if (e.name.equals(f[0])) {
                e.active = "1".equals(f[1]);
                e.silent = "1".equals(f[2]);
            }
        }
    }
    void writeEmoteMeta(Model m) {
        SharedPreferences.Editor ed = prefs.edit();
        for (Expression e : m.expressions) {
            String key = "emote|" + m.name + "|" + e.name;
            ed.putBoolean(key + "|active", e.active)
              .putBoolean(key + "|silent", e.silent);
        }
        ed.commit();
        StringBuilder sb = new StringBuilder();
        for (Expression e : m.expressions)
            sb.append(e.name).append("\t").append(e.active ? 1 : 0)
              .append("\t").append(e.silent ? 1 : 0).append("\n");
        writeDcimText(DCIM_MODELS + "/" + m.name + "/", "emotes.txt", sb.toString());
    }

    // Display decode is downsampled (max 2048px): full-res model PNGs drawn
    // scaled every animation frame caused severe lag on weaker phones.
    Bitmap loadBitmap(Uri uri) { return loadBitmap(uri, 2048); }
    Bitmap loadBitmapFull(Uri uri) { return loadBitmap(uri, 0); }
    Bitmap loadBitmap(Uri uri, int maxDim) {
        if (uri == null) return null;
        try {
            if (maxDim <= 0) {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    return BitmapFactory.decodeStream(in);
                }
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            int sample = 1;
            while (o.outWidth / sample > maxDim || o.outHeight / sample > maxDim) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, o);
            }
        } catch (Exception e) { return null; }
    }

    void ensureBitmaps(Model m) {
        if (m == null) return;
        for (int i = 0; i < 4; i++)
            if (m.bitmaps[i] == null) m.bitmaps[i] = loadBitmap(m.stateUris[i]);
        // Partial states: missing mouth pair = still/blinking only,
        // missing eye pair = mouth only. Map each state to the closest
        // available image (same eyes first, then same mouth, then any).
        Bitmap[] src = m.bitmaps.clone();
        for (int i = 0; i < 4; i++) {
            if (src[i] != null) continue;
            int sameEyes = i ^ 1, sameMouth = i ^ 2, opposite = i ^ 3;
            m.bitmaps[i] = src[sameEyes] != null ? src[sameEyes]
                    : src[sameMouth] != null ? src[sameMouth] : src[opposite];
        }
    }

    void ensureExprBitmaps(Expression e) {
        if (e == null) return;
        for (int i = 0; i < 4; i++)
            if (e.bitmaps[i] == null) e.bitmaps[i] = loadBitmap(e.stateUris[i]);
        Bitmap[] src = e.bitmaps.clone();
        for (int i = 0; i < 4; i++) {
            if (src[i] != null) continue;
            int sameEyes = i ^ 1, sameMouth = i ^ 2, opposite = i ^ 3;
            e.bitmaps[i] = src[sameEyes] != null ? src[sameEyes]
                    : src[sameMouth] != null ? src[sameMouth] : src[opposite];
        }
    }
    Bitmap[] activeBitmaps() {
        // Still lock wins over model/emote state (also covers a DCIM
        // reload swapping currentModel while Select Model is open).
        if (stillImageActive && stillBitmap != null) return stillStateBitmaps;
        if (currentModel == null) return null;
        if (currentExpr != null) { ensureExprBitmaps(currentExpr); return currentExpr.bitmaps; }
        ensureBitmaps(currentModel);
        return currentModel.bitmaps;
    }

    // Copy an image into DCIM/Orange Cat PNGtuber/Models/<model>/<state>.png
    Uri copyImageToDcim(Uri source, String modelName, int state) throws Exception {
        return copyImageToDcim(source, modelName, null, state);
    }
    Uri copyImageToDcim(Uri source, String modelName, String emoteName, int state) throws Exception {
        Bitmap bmp = loadBitmapFull(source);
        if (bmp == null) throw new Exception("Could not read image");
        String rel = DCIM_MODELS + "/" + modelName + "/" +
                (emoteName == null ? "" : "Emotes/" + emoteName + "/");
        try {
            getContentResolver().delete(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Images.Media.RELATIVE_PATH + "=? AND " +
                            MediaStore.Images.Media.DISPLAY_NAME + "=?",
                    new String[]{rel, STATE_FILES[state] + ".png"});
        } catch (Exception ignored) {}
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, STATE_FILES[state] + ".png");
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, rel);
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new Exception("Could not create file in DCIM");
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Images.Media.IS_PENDING, 0);
        getContentResolver().update(uri, done, null, null);
        return uri;
    }

    void writeLastSelectedToDcim(String name) {
        // best effort: a small text marker inside DCIM so it survives updates
        try {
            String rel = DCIM_ROOT + "/";
            getContentResolver().delete(MediaStore.Files.getContentUri("external"),
                    MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " +
                            MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    new String[]{rel, "last-model.txt"});
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, "last-model.txt");
            v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            Uri uri = getContentResolver().insert(
                    MediaStore.Files.getContentUri("external"), v);
            if (uri != null) try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                out.write(name.getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    String readLastSelectedFromDcim() {
        try (Cursor c = getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " +
                        MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{DCIM_ROOT + "/", "last-model.txt"}, null)) {
            if (c != null && c.moveToFirst()) {
                Uri uri = Uri.withAppendedPath(
                        MediaStore.Files.getContentUri("external"), String.valueOf(c.getLong(0)));
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[256]; int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    return bos.toString("UTF-8").trim();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ================= UI helpers =================
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // Orange Cat Creative Suite theme
    static final int NAVY = Color.rgb(0x17, 0x10, 0x2E);
    static final int PANEL = Color.rgb(0x2A, 0x1D, 0x52);
    static final int MUTED = Color.rgb(0x4A, 0x37, 0x85);
    static final int ORANGE = Color.rgb(0xFF, 0x79, 0x00);
    static final int SOFT = Color.rgb(0xE6, 0xE0, 0xFF);

    GradientDrawable grad(int top, int bottom, int border, int radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(2), border);
        return g;
    }
    GradientDrawable menuGrad() {
        return grad(Color.rgb(0x6B,0x54,0xB8), Color.rgb(0x3D,0x2C,0x72),
                Color.rgb(0x7A,0x63,0xC4), 28);
    }
    GradientDrawable primaryGrad() {
        return grad(Color.rgb(0xFF,0xA0,0x40), Color.rgb(0xF0,0x64,0x00),
                Color.rgb(0xFF,0xB0,0x66), 28);
    }
    void styleButton(Button b, boolean primary) {
        b.setBackground(primary ? primaryGrad() : menuGrad());
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
    }

    Button bigButton(String text, View.OnClickListener click) {
        return bigButton(text, click, false);
    }
    Button bigButton(String text, View.OnClickListener click, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(20);
        b.setAllCaps(false);
        styleButton(b, primary);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72));
        lp.setMargins(dp(24), dp(10), dp(24), dp(10));
        b.setLayoutParams(lp);
        return b;
    }

    TextView title(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(30);
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(32), dp(16), dp(16));
        return t;
    }

    @Override public void onBackPressed() {
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.dismiss(); return;
        }
        if ("editor".equals(screen)) { editorBack(); return; }
        if ("gallery".equals(screen)) { showHome(); return; }
        if ("model".equals(screen)) {
            long now = System.currentTimeMillis();
            if (now - lastBackPressMs < 2000) {
                lastBackPressMs = 0; stopMic(); showHome();
            } else {
                lastBackPressMs = now;
                Toast.makeText(this, "Press back once more to return",
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }
        super.onBackPressed();
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ================= Home =================
    void showHome() {
        screen = "home";
        stopMic();
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(NAVY);
        root.addView(title("Orange Cat PNG Camera\n0.43Stable"));
        root.addView(bigButton("PNGtuber Studio", v -> { cameraMode = false; snapshotMode = false; vlogMode = false; showModelMode(); }, true));
        root.addView(bigButton("PNGtuber Camera", v -> { cameraMode = true; snapshotMode = false; vlogMode = false; photoMode = true; showModelMode(); }));
        root.addView(bigButton("Snapshot", v -> { cameraMode = true; snapshotMode = true; vlogMode = false; cameraOn = true; photoMode = true; showModelMode(); }));
        root.addView(bigButton("Vlog", v -> { cameraMode = true; snapshotMode = true; vlogMode = true; cameraOn = true; photoMode = false; showModelMode(); }));
        root.addView(bigButton("Edit Model", v -> showSetupGallery()));
        setContentView(root);
    }

    // ================= Model Set Up: gallery =================
    // Model gallery: same format/layout as Broadcaster Model Editor -
    // header, Make New + one Import button, 3-per-row cards, Open + menu.
    // Export lives in the card menu and the Edit Model screen, not on top.
    void showSetupGallery() {
        screen = "gallery";
        loadModelsFromDcim();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);
        root.setPadding(dp(24), dp(16), dp(24), dp(16));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Button back = smallButton("\u2190", v -> showHome());
        head.addView(back, new LinearLayout.LayoutParams(dp(64), dp(50)));
        TextView ht = new TextView(this);
        ht.setText("Model Editor");
        ht.setTextColor(ORANGE);
        ht.setTypeface(Typeface.DEFAULT_BOLD);
        ht.setTextSize(24);
        ht.setPadding(dp(14), 0, 0, 0);
        head.addView(ht);
        root.addView(head);
        LinearLayout br = new LinearLayout(this);
        br.setOrientation(LinearLayout.HORIZONTAL);
        Button make = new Button(this);
        make.setText("+ Make New Model"); make.setAllCaps(false);
        styleButton(make, true);
        make.setOnClickListener(v -> showEditor(null));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(56), 1);
        bp.topMargin = dp(12); bp.rightMargin = dp(10);
        br.addView(make, bp);
        Button imp = new Button(this);
        imp.setText("Import Model"); imp.setAllCaps(false);
        styleButton(imp, true);
        imp.setOnClickListener(v -> importModelPick());
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(0, dp(56), 1);
        bp2.topMargin = dp(12);
        br.addView(imp, bp2);
        root.addView(br);
        TextView note = new TextView(this);
        note.setText("Models save to DCIM/Orange Cat PNGtuber/Models");
        note.setTextColor(SOFT);
        note.setTextSize(13);
        note.setPadding(0, dp(8), 0, dp(4));
        root.addView(note);
        ScrollView sv = new ScrollView(this);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        sv.addView(grid);
        List<Model> list = new ArrayList<>(models.values());
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No models yet. Make new, or import one.");
            empty.setTextColor(SOFT); empty.setTextSize(15);
            grid.addView(empty);
        }
        LinearLayout curRow = null; int colIdx = 0;
        for (Model model : list) {
            if (colIdx % 3 == 0) {
                curRow = new LinearLayout(this);
                curRow.setOrientation(LinearLayout.HORIZONTAL);
                grid.addView(curRow);
            }
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.rgb(38, 38, 44));
            bg.setCornerRadius(dp(18));
            bg.setStroke(dp(2), ORANGE);
            card.setBackground(bg);
            card.setPadding(dp(10), dp(10), dp(10), dp(10));
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setBackgroundColor(NAVY);
            loadThumbAsync(iv, modelThumbUri(model));
            card.addView(iv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
            TextView nm = new TextView(this);
            nm.setText(model.name);
            nm.setTextColor(Color.WHITE);
            nm.setTypeface(Typeface.DEFAULT_BOLD);
            nm.setTextSize(17);
            nm.setPadding(0, dp(8), 0, 0);
            card.addView(nm);
            int expr = model.expressions == null ? 0 : model.expressions.size();
            TextView sub = new TextView(this);
            sub.setText("Main + " + expr + " expression" + (expr == 1 ? "" : "s"));
            sub.setTextColor(SOFT); sub.setTextSize(13);
            card.addView(sub);
            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            Button open = new Button(this);
            open.setText("Open"); open.setAllCaps(false); open.setTextSize(15);
            styleButton(open, true);
            open.setOnClickListener(v -> showEditor(model));
            Button menu = new Button(this);
            menu.setText("\u2630"); menu.setAllCaps(false); menu.setTextSize(15);
            styleButton(menu, true);
            menu.setOnClickListener(v -> modelCardMenu(model));
            LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(0, dp(48), 1);
            op.rightMargin = dp(8); op.topMargin = dp(8);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, dp(48), 1);
            mp.topMargin = dp(8);
            btnRow.addView(open, op); btnRow.addView(menu, mp);
            card.addView(btnRow);
            card.setOnClickListener(v -> showEditor(model));
            card.setOnLongClickListener(v -> { modelCardMenu(model); return true; });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            cp.setMargins(dp(6), dp(6), dp(6), dp(6));
            curRow.addView(card, cp); colIdx++;
        }
        if (curRow != null) while (colIdx % 3 != 0) {
            View sp = new View(this);
            LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(0, dp(10), 1);
            sp2.setMargins(dp(6), dp(6), dp(6), dp(6));
            curRow.addView(sp, sp2); colIdx++;
        }
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    // Same hamburger popup as Broadcaster: Edit / Duplicate / Export / Delete
    void modelCardMenu(Model model) {
        new AlertDialog.Builder(this).setTitle(model.name)
                .setItems(new String[]{"Edit", "Duplicate", "Export (zip)", "Delete"},
                        (d, w) -> {
                            if (w == 0) showEditor(model);
                            else if (w == 1) duplicateModel(model);
                            else if (w == 2) exportModelRun(model.name);
                            else confirmDelete(model);
                        }).show();
    }

    Uri modelThumbUri(Model m) {
        if (m == null || m.stateUris == null) return null;
        for (Uri u : m.stateUris) if (u != null) return u;
        return null;
    }

    // Downsampled async thumbnails with cache - decoding full model PNGs
    // on the UI thread in grid cells caused the Select Model lag.
    final Map<String, Bitmap> thumbCache = new LinkedHashMap<>();
    void loadThumbAsync(ImageView iv, Uri uri) {
        if (uri == null) { iv.setImageBitmap(null); return; }
        String key = uri.toString();
        iv.setTag(key);
        Bitmap cached;
        synchronized (thumbCache) { cached = thumbCache.get(key); }
        if (cached != null) { iv.setImageBitmap(cached); return; }
        iv.setImageBitmap(null);
        new Thread(() -> {
            Bitmap b = loadBitmap(uri, 384);
            if (b != null) synchronized (thumbCache) {
                if (thumbCache.size() > 120) thumbCache.clear();
                thumbCache.put(key, b);
            }
            ui.post(() -> { if (key.equals(iv.getTag()) && b != null) iv.setImageBitmap(b); });
        }).start();
    }

    // ================= Model Set Up: editor (PRISM style slots) =================

    void showEditor(Model existing) {
        screen = "editor";
        editingExisting = existing;
        editingName = existing == null ? null : existing.name;
        editorDirty = false;
        deletedExprNames.clear();
        editorExprs.clear();
        for (int i = 0; i < 4; i++) {
            editorUris[i] = existing == null ? null : existing.stateUris[i];
            editorBitmaps[i] = existing == null ? null : loadBitmap(editorUris[i]);
        }
        if (existing != null) for (Expression e : existing.expressions) {
            EditorExpr ee = new EditorExpr();
            ee.name = e.name; ee.active = e.active; ee.silent = e.silent;
            for (int i = 0; i < 4; i++) {
                ee.uris[i] = e.stateUris[i];
                ee.bitmaps[i] = loadBitmap(ee.uris[i]);
            }
            editorExprs.add(ee);
        }
        buildEditor(existing);
    }

    void buildEditor(Model existing) {
        final int keepScroll = editorScroll == null ? 0 : editorScroll.getScrollY();
        ScrollView scroll = new ScrollView(this);
        editorScroll = scroll;
        LinearLayout root = new LinearLayout(this);
        editorRoot = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);
        // header: Back top-left, title centre, Save top-right
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(12), dp(12), dp(4));
        header.addView(smallButton("Back", v -> editorBack()));
        TextView ht = title(existing == null ? "Make New Model" : "Edit Model");
        ht.setPadding(dp(8), dp(8), dp(8), dp(8));
        header.addView(ht, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button saveBtn = smallButton("Save", v -> saveModel());
        styleButton(saveBtn, true);
        header.addView(saveBtn);
        root.addView(header);

        TextView nameLabel = new TextView(this);
        nameLabel.setText("Model name");
        nameLabel.setTextColor(ORANGE);
        nameLabel.setTypeface(Typeface.DEFAULT_BOLD);
        nameLabel.setTextSize(17);
        nameLabel.setPadding(dp(24), dp(12), dp(24), 0);
        root.addView(nameLabel);
        String prevName = nameField == null ? null : nameField.getText().toString();
        nameField = new EditText(this);
        nameField.setHint("Model name");
        nameField.setTextColor(Color.WHITE);
        nameField.setHintTextColor(SOFT);
        nameField.setInputType(InputType.TYPE_CLASS_TEXT);
        if (prevName != null && !prevName.isEmpty()) nameField.setText(prevName);
        else if (existing != null) nameField.setText(existing.name);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(dp(24), dp(4), dp(24), dp(8));
        nameField.setLayoutParams(nlp);
        nameField.addTextChangedListener(new android.text.TextWatcher() {
            public void afterTextChanged(android.text.Editable e) { editorDirty = true; }
            public void beforeTextChanged(CharSequence a, int b, int c, int d) {}
            public void onTextChanged(CharSequence a, int b, int c, int d) {}
        });
        root.addView(nameField);

        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(dp(24), dp(8), dp(24), dp(8));
        TextView autoLabel = new TextView(this);
        autoLabel.setText("Auto Resize");
        autoLabel.setTextColor(Color.WHITE);
        autoLabel.setTypeface(Typeface.DEFAULT_BOLD);
        autoLabel.setTextSize(18);
        autoRow.addView(autoLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch autoSwitch = new Switch(this);
        autoSwitch.setChecked(prefs.getBoolean("autoResize", true));
        autoSwitch.setOnCheckedChangeListener((b, checked) ->
                prefs.edit().putBoolean("autoResize", checked).apply());
        autoRow.addView(autoSwitch);
        root.addView(autoRow);

        // Main section
        root.addView(sectionHeader("Main"));
        slotViews = new ImageView[4];
        addSlotGrid(root, -1, editorBitmaps, slotViews);

        // Expression sections
        for (int ei = 0; ei < editorExprs.size(); ei++) {
            final int idx = ei;
            EditorExpr ee = editorExprs.get(ei);
            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            nameRow.setPadding(dp(24), dp(16), dp(24), dp(4));
            TextView el = new TextView(this);
            el.setText("Expression name");
            el.setTextColor(ORANGE);
            el.setTypeface(Typeface.DEFAULT_BOLD);
            el.setTextSize(17);
            nameRow.addView(el);
            ee.nameField = new EditText(this);
            ee.nameField.setHint("Emote name");
            ee.nameField.setTextColor(Color.WHITE);
            ee.nameField.setHintTextColor(SOFT);
            ee.nameField.setText(ee.name);
            final TextView[] headerRef = new TextView[1];
            ee.nameField.addTextChangedListener(new android.text.TextWatcher() {
                public void afterTextChanged(android.text.Editable e) {
                    ee.name = e.toString(); editorDirty = true;
                    if (headerRef[0] != null)
                        headerRef[0].setText("(" + (ee.name.isEmpty() ? "Emote" : ee.name) + ")");
                }
                public void beforeTextChanged(CharSequence a, int b, int c, int d) {}
                public void onTextChanged(CharSequence a, int b, int c, int d) {}
            });
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            elp.setMargins(dp(16), 0, 0, 0);
            nameRow.addView(ee.nameField, elp);
            root.addView(nameRow);
            TextView secHeader = sectionHeader(ee.name.isEmpty() ? "Emote" : ee.name);
            headerRef[0] = secHeader;
            root.addView(secHeader);
            LinearLayout toggles = new LinearLayout(this);
            toggles.setOrientation(LinearLayout.HORIZONTAL);
            toggles.setPadding(dp(24), dp(4), dp(24), dp(4));
            toggles.addView(toggleWithLabel("Active", ee.active, c -> {
                ee.active = c; editorDirty = true;
            }));
            toggles.addView(toggleWithLabel("Silent Mode", ee.silent, c -> {
                ee.silent = c; editorDirty = true;
                if (c) {
                    for (EditorExpr other : editorExprs)
                        if (other != ee) other.silent = false;
                    buildEditor(editingExisting);  // refresh single-silent
                }
            }));
            root.addView(toggles);
            LinearLayout delRow = new LinearLayout(this);
            delRow.setOrientation(LinearLayout.HORIZONTAL);
            delRow.setGravity(Gravity.END);
            delRow.setPadding(dp(24), dp(4), dp(24), dp(4));
            delRow.addView(smallButton("Delete Expression", v ->
                new AlertDialog.Builder(this)
                        .setTitle("Delete expression?")
                        .setMessage("Delete \"" + (ee.name.isEmpty() ? "this emote" : ee.name)
                                + "\" from this model?")
                        .setPositiveButton("Delete", (d, w) -> {
                            if (!ee.name.isEmpty()) deletedExprNames.add(ee.name);
                            editorExprs.remove(ee);
                            editorDirty = true;
                            buildEditor(editingExisting);
                        })
                        .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                }).show()));
            root.addView(delRow);
            addSlotGrid(root, idx, ee.bitmaps, ee.views);
        }

        root.addView(bigButton("+ Add Expression", v -> {
            EditorExpr ee = new EditorExpr();
            ee.active = true;
            editorExprs.add(ee);
            editorDirty = true;
            buildEditor(editingExisting);
        }, true));
        if (existing != null) {
            root.addView(bigButton("Export Model (zip)", v -> {
                if (editorDirty) {
                    new AlertDialog.Builder(this)
                            .setTitle("Unsaved changes")
                            .setMessage("Export uses the saved model in DCIM. "
                                    + "Save first to include your changes, or export "
                                    + "the saved version now?")
                            .setPositiveButton("Export saved", (d, w) -> exportModelRun(existing.name))
                            .setNegativeButton("Cancel", null).show();
                } else exportModelRun(existing.name);
            }));
            root.addView(bigButton("Delete Model", v -> confirmDelete(existing)));
            root.addView(bigButton("Duplicate Model", v -> duplicateModel(existing)));
        }
        root.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                View focus = getCurrentFocus();
                if (focus instanceof EditText) {
                    focus.clearFocus();
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager)
                                    getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                }
            }
            return false;
        });
        scroll.addView(root);
        setContentView(scroll);
        if (keepScroll > 0) scroll.post(() -> scroll.scrollTo(0, keepScroll));
    }

    TextView sectionHeader(String text) {
        TextView t = new TextView(this);
        t.setText("(" + text + ")");
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(20);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(14), dp(16), dp(6));
        return t;
    }

    LinearLayout toggleWithLabel(String label, boolean on,
                                 java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(16);
        row.addView(t);
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, c) -> onChange.accept(c));
        row.addView(sw);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        row.setLayoutParams(lp);
        return row;
    }

    void addSlotGrid(LinearLayout root, int exprIdx, Bitmap[] bitmaps, ImageView[] views) {
        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int i = row * 2 + col;
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackgroundColor(PANEL);
                cell.setPadding(dp(8), dp(8), dp(8), dp(8));
                ImageView icon = new ImageView(this);
                icon.setImageBitmap(faceIcon(i));
                cell.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));
                ((LinearLayout.LayoutParams) icon.getLayoutParams()).gravity =
                        Gravity.CENTER_HORIZONTAL;
                ImageView img = new ImageView(this);
                img.setScaleType(ImageView.ScaleType.FIT_CENTER);
                img.setBackgroundColor(MUTED);
                if (bitmaps[i] != null) img.setImageBitmap(bitmaps[i]);
                else img.setImageResource(android.R.drawable.ic_menu_add);
                img.setOnClickListener(v -> { pickExpr = exprIdx; pickImage(i); });
                views[i] = img;
                cell.addView(img, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));
                TextView label = new TextView(this);
                label.setText(STATE_LABELS[i]);
                label.setGravity(Gravity.CENTER);
                label.setTextColor(SOFT);
                cell.addView(label);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                clp.setMargins(dp(8), dp(8), dp(8), dp(8));
                r.addView(cell, clp);
            }
            root.addView(r);
        }
    }

    void editorBack() {
        if (!editorDirty) { nameField = null; showSetupGallery(); return; }
        new AlertDialog.Builder(this)
                .setTitle("Are you sure?")
                .setMessage("You have unsaved changes. Go back without saving?")
                .setPositiveButton("Yes", (d, w) -> {
                    nameField = null; editorExprs.clear();
                    loadModelsFromDcim(); showSetupGallery();
                })
                .setNegativeButton("No", null)
                .show();
    }

    // PRISM-style face icon: shows which mouth/eyes state a slot wants.
    Bitmap faceIcon(int state) {
        boolean mouth = (state & 1) != 0;
        boolean eyesClosed = (state & 2) != 0;
        int size = dp(112);
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.rgb(255, 140, 0));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(4));
        c.drawCircle(size / 2f, size / 2f, size * 0.42f, p);
        p.setColor(Color.BLACK);
        float eyeY = size * 0.42f, eyeDx = size * 0.16f, cx = size / 2f;
        if (eyesClosed) {
            p.setStrokeWidth(dp(4));
            c.drawLine(cx - eyeDx - dp(8), eyeY, cx - eyeDx + dp(8), eyeY, p);
            c.drawLine(cx + eyeDx - dp(8), eyeY, cx + eyeDx + dp(8), eyeY, p);
        } else {
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx - eyeDx, eyeY, dp(6), p);
            c.drawCircle(cx + eyeDx, eyeY, dp(6), p);
        }
        float mouthY = size * 0.66f;
        if (mouth) {
            p.setStyle(Paint.Style.FILL);
            c.drawOval(new RectF(cx - dp(12), mouthY - dp(14), cx + dp(12), mouthY + dp(14)), p);
        } else {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(4));
            c.drawLine(cx - dp(14), mouthY, cx + dp(14), mouthY, p);
        }
        return b;
    }

    void pickImage(int slot) {
        pickSlot = slot;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, REQ_PICK);
    }

    void saveModel() {
        String name = nameField.getText().toString().trim()
                .replaceAll("[/\\\\:*?\"<>|]", "_");
        if (name.isEmpty()) {
            int n = 1;
            while (models.containsKey(String.format(Locale.US, "Model %02d", n))) n++;
            name = String.format(Locale.US, "Model %02d", n);
        }
        boolean anyImage = false;
        for (int i = 0; i < 4; i++) if (editorUris[i] != null) anyImage = true;
        if (!anyImage) { toast("Upload at least one image"); return; }
        // auto-name unnamed emotes per model
        java.util.Set<String> usedNames = new java.util.HashSet<>();
        for (EditorExpr ee : editorExprs) {
            ee.name = ee.name.trim().replaceAll("[/\\\\:*?\"<>|]", "_");
            if (!ee.name.isEmpty()) usedNames.add(ee.name);
        }
        for (EditorExpr ee : editorExprs) if (ee.name.isEmpty()) {
            int n = 1;
            while (usedNames.contains(String.format(Locale.US, "Emote %02d", n))) n++;
            ee.name = String.format(Locale.US, "Emote %02d", n);
            usedNames.add(ee.name);
        }
        final String saveName = name;
        toast("Saving…");
        new Thread(() -> {
            try {
                Model orig = editingExisting;
                if (orig != null) for (EditorExpr ee2 : editorExprs)
                    if (!ee2.origName.isEmpty() && !ee2.origName.equals(ee2.name.trim()))
                        deletedExprNames.add(ee2.origName);
                if (orig != null) for (String dn : deletedExprNames)
                    for (Expression oe : orig.expressions)
                        if (oe.name.equals(dn))
                            for (int i = 0; i < 4; i++)
                                if (oe.stateUris[i] != null) {
                                    try { getContentResolver().delete(oe.stateUris[i], null, null); }
                                    catch (Exception ignored) {}
                                }
                for (int i = 0; i < 4; i++) {
                    if (editorUris[i] == null) continue;
                    if (orig != null && saveName.equals(orig.name)
                            && editorUris[i].equals(orig.stateUris[i])) continue;
                    copyImageToDcim(editorUris[i], saveName, i);
                }
                for (EditorExpr ee : editorExprs)
                    for (int i = 0; i < 4; i++) {
                        if (ee.uris[i] == null) continue;
                        boolean unchanged = false;
                        if (orig != null && saveName.equals(orig.name))
                            for (Expression oe : orig.expressions)
                                if (oe.name.equals(ee.name)
                                        && ee.uris[i].equals(oe.stateUris[i]))
                                    unchanged = true;
                        if (!unchanged)
                            copyImageToDcim(ee.uris[i], saveName, ee.name, i);
                    }
                ui.post(() -> {
                    loadModelsFromDcim();
                    Model saved = models.get(saveName);
                    if (saved != null) {
                        for (Expression e : saved.expressions)
                            for (EditorExpr ee : editorExprs)
                                if (e.name.equals(ee.name)) {
                                    e.active = ee.active; e.silent = ee.silent;
                                }
                        writeEmoteMeta(saved);
                        selectModel(saved);
                    }
                    editorDirty = false;
                    toast("Saved to DCIM/Orange Cat PNGtuber/Models/" + saveName);
                    showSetupGallery();
                });
            } catch (Exception e) {
                ui.post(() -> toast("Save failed: " + e.getMessage()));
            }
        }).start();
    }

    void duplicateModel(Model m) {
        String base = m.name + " Copy";
        String copyName = base;
        int n = 2;
        while (models.containsKey(copyName)) copyName = base + " " + (n++);
        final String dest = copyName;
        toast("Duplicating…");
        new Thread(() -> {
            try {
                for (int i = 0; i < 4; i++)
                    if (m.stateUris[i] != null) copyImageToDcim(m.stateUris[i], dest, i);
                for (Expression e : m.expressions)
                    for (int i = 0; i < 4; i++)
                        if (e.stateUris[i] != null)
                            copyImageToDcim(e.stateUris[i], dest, e.name, i);
                ui.post(() -> {
                    loadModelsFromDcim();
                    Model copy = models.get(dest);
                    if (copy != null) {
                        for (Expression ce : copy.expressions)
                            for (Expression oe : m.expressions)
                                if (ce.name.equals(oe.name)) {
                                    ce.active = oe.active; ce.silent = oe.silent;
                                }
                        writeEmoteMeta(copy);
                    }
                    toast("Duplicated as " + dest);
                    showSetupGallery();
                });
            } catch (Exception e) {
                ui.post(() -> toast("Duplicate failed: " + e.getMessage()));
            }
        }).start();
    }

    void copyImageToDcimPath(Uri src, String relPath, String baseName) throws Exception {
        Bitmap bmp = loadBitmapFull(src);
        if (bmp == null) throw new Exception("could not read image");
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, baseName + ".png");
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, relPath);
        Uri out = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        try (java.io.OutputStream os = getContentResolver().openOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
    }

    void confirmDelete(Model m) {
        new AlertDialog.Builder(this)
                .setTitle("Delete model?")
                .setMessage("Delete \"" + m.name + "\" from the app?")
                .setPositiveButton("Delete", (d, w) ->
                    new AlertDialog.Builder(this)
                            .setTitle("Delete model files too?")
                            .setMessage("Yes: delete files from DCIM. No: move files to Models/Trashcan/" + m.name + ".")
                            .setPositiveButton("Yes, delete files", (d2, w2) -> deleteModel(m, true))
                            .setNegativeButton("No, trashcan", (d2, w2) -> deleteModel(m, false))
                            .setNeutralButton("Cancel", null)
                            .show())
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                })
                .show();
    }

    void deleteModel(Model m, boolean deleteFiles) {
        java.util.Set<String> hidden = readHiddenModels();
        hidden.add(m.name);
        prefs.edit().putStringSet("hiddenModels", new java.util.HashSet<>(hidden)).commit();
        if (currentModel == m) currentModel = null;
        models.remove(m.name);
        new Thread(() -> {
            try {
                if (!deleteFiles) {
                    for (int i = 0; i < 4; i++)
                        if (m.stateUris[i] != null)
                            copyImageToDcimPath(m.stateUris[i],
                                    DCIM_MODELS + "/Trashcan/" + m.name + "/", STATE_FILES[i]);
                    for (Expression e : m.expressions)
                        for (int i = 0; i < 4; i++)
                            if (e.stateUris[i] != null)
                                copyImageToDcimPath(e.stateUris[i],
                                        DCIM_MODELS + "/Trashcan/" + m.name + "/Emotes/" + e.name + "/",
                                        STATE_FILES[i]);
                }
                for (int i = 0; i < 4; i++)
                    if (m.stateUris[i] != null)
                        try { getContentResolver().delete(m.stateUris[i], null, null); }
                        catch (Exception ignored) {}
                for (Expression e : m.expressions)
                    for (int i = 0; i < 4; i++)
                        if (e.stateUris[i] != null)
                            try { getContentResolver().delete(e.stateUris[i], null, null); }
                            catch (Exception ignored) {}
                writeHiddenModels(hidden);
            } catch (Exception ignored) {}
            ui.post(this::showSetupGallery);
        }).start();
        showSetupGallery();
    }

    void selectModel(Model m) {
        // Manual model selection is the way back from a single image.
        stillImageActive = false;
        hotkeyExpr = null; hotkeyHeld = false; pitchTrigger = false;
        currentModel = m;
        currentExpr = null;
        // applyStill overwrote this model's state bitmaps with the still;
        // drop those so ensureBitmaps reloads the real states.
        if (stillBitmap != null)
            for (int i = 0; i < 4; i++)
                if (m.bitmaps[i] == stillBitmap) m.bitmaps[i] = null;
        lastAudioMs = System.currentTimeMillis();
        lastExprSwitchMs = System.currentTimeMillis();
        ensureBitmaps(m);
        prefs.edit().putString("lastModel", m.name).apply();
        new Thread(() -> writeLastSelectedToDcim(m.name)).start();
        if (modelView != null) modelView.setModel(m);
    }

    // ================= Model Mode =================
    void showModelMode() {
        screen = "model";
        autoResizeCached = prefs.getBoolean("autoResize", true);
        // DCIM scan on main thread is slow; models already loaded in onCreate
        // and refreshed by editor/select flows. Only scan if none loaded.
        if (models.isEmpty()) loadModelsFromDcim();
        FrameLayout root = new FrameLayout(this);
        cameraTexture = new android.view.TextureView(this);
        cameraTexture.setVisibility(cameraOn ? View.VISIBLE : View.GONE);
        root.addView(cameraTexture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modelView = new ModelView(this);
        root.addView(modelView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        squareOverlay = new View(this) {
            final Paint barPaint = new Paint();
            @Override protected void onDraw(Canvas canvas) {
                if (!squareMode) return;
                barPaint.setColor(Color.BLACK);
                int w = getWidth(), h = getHeight(), side = Math.min(w, h);
                int left = (w - side) / 2, top = (h - side) / 2;
                canvas.drawRect(0, 0, w, top, barPaint);
                canvas.drawRect(0, top + side, w, h, barPaint);
                canvas.drawRect(0, top, left, top + side, barPaint);
                canvas.drawRect(left + side, top, w, top + side, barPaint);
            }
        };
        squareOverlay.setVisibility(squareMode ? View.VISIBLE : View.GONE);
        root.addView(squareOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (currentModel != null) { ensureBitmaps(currentModel); modelView.setModel(currentModel);
            if (snapshotMode && prefs.getBoolean("snapSaved", false)) {
                modelView.post(() -> {
                    modelView.cx = prefs.getFloat("snapCx", 0.5f) * modelView.getWidth();
                    modelView.cy = prefs.getFloat("snapCy", 0.5f) * modelView.getHeight();
                    modelView.scaleX = prefs.getFloat("snapScaleX", 1f);
                    modelView.scaleY = prefs.getFloat("snapScaleY", 1f);
                    modelView.rotation = prefs.getFloat("snapRotation", 0f);
                    modelView.invalidate();
                });
            }
        }
        if (!sceneApplied) {
            sceneApplied = true;
            String last = prefs.getString("lastScene", null);
            if (last != null) for (String[] sc : loadScenes())
                if (sc[0].equals(last)) applyScene(sc);
        }
        if (snapshotMode && stillBitmap == null) {
            String su = prefs.getString("snapshotStillUri", null);
            if (su != null) {
                stillBitmap = loadBitmap(Uri.parse(su));
                if (stillBitmap != null) {
                    if (currentModel == null) { currentModel = new Model(); currentModel.name = "Still Image"; }
                    ensureBitmaps(currentModel);
                    for (int i = 0; i < 4; i++) {
                        currentModel.bitmaps[i] = stillBitmap;
                        stillStateBitmaps[i] = stillBitmap;
                    }
                    stillImageActive = true;
                    currentExpr = null; pitchTrigger = false;
                    modelView.setModel(currentModel);
                }
            }
        }
        if (currentModel == null) toast("No model yet — make one in Model Set Up");

        modelButtons = new LinearLayout(this);
        modelButtons.setOrientation(LinearLayout.HORIZONTAL);
        boolean portraitTop = getResources().getDisplayMetrics().widthPixels
                < getResources().getDisplayMetrics().heightPixels;
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP | Gravity.END;
        blp.setMargins(0, dp(12), dp(12), 0);
        modelButtons.setLayoutParams(blp);
        if (!snapshotMode) modelButtons.addView(smallButton(cameraMode ? "Studio" : "Camera", v -> {
            cameraMode = !cameraMode; settingsTab = 0; showModelMode();
        }));
        recordButton = smallButton(recording ? "\u25a0 Stop" : "\u25cf Record", v -> toggleRecording());
        if (!cameraMode) modelButtons.addView(recordButton);
        Button muteBtn = smallButton(muted ? "Unmute" : "Mute", null);
        muteBtn.setOnClickListener(v -> {
            muted = !muted;
            if (muted) { mouthOpen = false; refreshModelState(); }
            muteBtn.setText(muted ? "Unmute" : "Mute");
        });
        modelButtons.addView(muteBtn);
        modelButtons.addView(smallButton("Select Model", v -> showSelectModel()));
        Button squareBtn = smallButton(squareMode ? "Square \u2713" : "Square", null);
        squareBtn.setOnClickListener(v -> {
            squareMode = !squareMode;
            squareBtn.setText(squareMode ? "Square \u2713" : "Square");
            if (squareOverlay != null) {
                squareOverlay.setVisibility(squareMode ? View.VISIBLE : View.GONE);
                squareOverlay.invalidate();
            }
            prefs.edit().putBoolean("squareMode", squareMode).apply();
        });
        modelButtons.addView(squareBtn);
        modelButtons.addView(smallButton("Settings", v -> showSettings(settingsTab)));
        if (cameraMode) {
            videoPhotoButton = smallButton(photoMode ? "Video" : "Photo", null);
            videoPhotoButton.setOnClickListener(v -> {
                photoMode = !photoMode;
                videoPhotoButton.setText(photoMode ? "Video" : "Photo");
                if (captureDrawable != null)
                    captureDrawable.setColor(photoMode ? Color.GRAY : Color.RED);
                if (captureButton != null) captureButton.invalidate();
            });
            modelButtons.addView(videoPhotoButton);
        }
        if (cameraMode && !snapshotMode) {
            Button camBtn = smallButton(cameraOn ? "Camera Off" : "Camera On", null);
            camBtn.setOnClickListener(v -> {
                cameraOn = !cameraOn;
                camBtn.setText(cameraOn ? "Camera Off" : "Camera On");
                if (cameraTexture != null)
                    cameraTexture.setVisibility(cameraOn ? View.VISIBLE : View.GONE);
                if (cameraOn) startCamera(); else stopCamera();
                if (modelView != null) modelView.invalidate();
            });
            modelButtons.addView(camBtn);
        }
        if (cameraMode) {
            // Gallery icon in the top bar, between Video and Back
            // (after Camera On/Off in Camera mode, which sits there too).
            Button galleryBtn = smallButton("\uD83D\uDDBC",
                    v -> showCapturesGallery());
            galleryBtn.setTag("galleryBtn");
            galleryBtn.setTextSize(20);
            modelButtons.addView(galleryBtn);
        }
        modelButtons.addView(smallButton("Back", v -> { settingsTab = 0; stopMic(); stopCamera(); showHome(); }));
        if (portraitTop) {
            float wDp = getResources().getDisplayMetrics().widthPixels
                    / getResources().getDisplayMetrics().density;
            float ts = wDp < 360 ? 10 : wDp < 480 ? 12 : 14;
            for (int i = 0; i < modelButtons.getChildCount(); i++) {
                View c = modelButtons.getChildAt(i);
                if (c instanceof Button) { ((Button) c).setTextSize(
                        "galleryBtn".equals(c.getTag()) ? Math.max(ts, 18) : ts);
                    ((Button) c).setSingleLine(true);
                    c.setPadding(dp(8), dp(5), dp(8), dp(5)); }
            }
            android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.gravity = Gravity.TOP | Gravity.END;
            hlp.setMargins(dp(76), dp(12), dp(8), 0);
            hsv.setLayoutParams(hlp);
            modelButtons.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            hsv.addView(modelButtons);
            root.addView(hsv);
        } else root.addView(modelButtons);
        Button lockBtn = smallButton(orientationLocked ? "\u21bb\uD83D\uDD12" : "\u21bb\uD83D\uDD13", null);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.gravity = Gravity.TOP | Gravity.START;
        llp.setMargins(dp(12), dp(12), 0, 0);
        lockBtn.setLayoutParams(llp);
        lockBtn.setOnClickListener(v -> {
            orientationLocked = !orientationLocked;
            if (orientationLocked) {
                int rot = getWindowManager().getDefaultDisplay().getRotation();
                setRequestedOrientation(rot == android.view.Surface.ROTATION_90
                        ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        : rot == android.view.Surface.ROTATION_270
                        ? ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                        : rot == android.view.Surface.ROTATION_180
                        ? ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                        : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                lockBtn.setText("\u21bb\uD83D\uDD12");
                toast("Orientation locked");
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR);
                lockBtn.setText("\u21bb\uD83D\uDD13");
                toast("Orientation unlocked");
            }
        });
        root.addView(lockBtn);
        // Timer in ALL modes (Studio/Camera/Snapshot)
        timerText = new TextView(this);
        timerText.setText("00.00");
        timerText.setTextColor(Color.WHITE);
        timerText.setTextSize(28);
        timerText.setTypeface(Typeface.DEFAULT_BOLD);
        timerText.setShadowLayer(6, 0, 2, Color.BLACK);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tlp.setMargins(0, dp(64), 0, 0);
        timerText.setLayoutParams(tlp);
        root.addView(timerText);
        if (recording) { updateTimerText(); ui.removeCallbacks(timerTick); ui.postDelayed(timerTick, 100); }
        if (cameraMode) {
            boolean landscape = getResources().getDisplayMetrics().widthPixels
                    > getResources().getDisplayMetrics().heightPixels;
            LinearLayout controls = new LinearLayout(this);
            controls.setOrientation(landscape ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            controls.setGravity(Gravity.CENTER);
            controls.setAlpha(0.7f);
            Button capture = new Button(this);
            captureButton = capture;
            GradientDrawable cg = new GradientDrawable();
            captureDrawable = cg;
            cg.setShape(GradientDrawable.OVAL);
            cg.setColor(photoMode ? Color.GRAY : Color.RED);
            cg.setStroke(dp(5), Color.WHITE);
            capture.setBackground(cg);
            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(dp(84), dp(84));
            capLp.setMargins(dp(24), dp(24), dp(24), dp(24));
            capture.setLayoutParams(capLp);
            capture.setOnClickListener(v -> {
                if (photoMode) takePhoto(); else toggleRecording();
            });
            // Shutter alone and centred (gallery moved to the top bar):
            // bottom-centre in portrait, right-centre in landscape.
            controls.addView(capture);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    landscape ? ViewGroup.LayoutParams.WRAP_CONTENT
                            : ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.gravity = landscape ? Gravity.END | Gravity.CENTER_VERTICAL
                    : Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            if (landscape) clp.setMargins(dp(16), 0, dp(16), 0);
            else clp.setMargins(dp(16), dp(40), dp(16), dp(48));
            controls.setLayoutParams(clp);
            root.addView(controls);
            if (cameraOn) startCamera();
        }
        buildHotkeyBar(root);
        setContentView(root);
        startAnimLoop();
        // immersive: no status/nav bars, so a whole-screen recording is just
        // the green backdrop + model (buttons hide before recording starts)
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        startMic();
        scheduleBlink();
    }


    void buildHotkeyBar(FrameLayout root) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        hotkeyBar = new LinearLayout(this);
        hotkeyBar.setOrientation(LinearLayout.VERTICAL);
        for (Hotkey h : hotkeys) {
            Button b = new Button(this);
            b.setText(h.name);
            b.setTextColor(Color.argb(Math.max(10,(int)(hotkeyOpacity*255)), 64, 64, 64));
            b.setTextSize(13);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setAllCaps(false);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(Color.argb((int) (hotkeyOpacity * 255), 255, 255, 255));
            b.setBackground(g);
            int size = Math.round(dp(64) * barScale);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> triggerHotkey(h, false));
            b.setOnLongClickListener(v -> { triggerHotkey(h, true); return true; });
            hotkeyBar.addView(b);
        }
        scroll.addView(hotkeyBar);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        flp.setMargins(Math.round(dp((int) barX)), Math.round(dp((int) barY)), 0, dp(12));
        scroll.setLayoutParams(flp);
        scroll.setTag("hotkeyScroll");
        root.addView(scroll);
        if (repositionMode) {
            if (modelButtons != null) modelButtons.setVisibility(View.GONE);
            View overlay = new View(this);
            overlay.setBackgroundColor(Color.argb(60, 255, 121, 0));
            FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(
                    Math.round(dp(80) * barScale),
                    ViewGroup.LayoutParams.MATCH_PARENT);
            olp.setMargins(Math.round(dp((int) barX)), Math.round(dp((int) barY)), 0, dp(12));
            overlay.setLayoutParams(olp);
            root.addView(overlay);
            enableBarReposition(overlay, scroll);
            Button done = smallButton("Done", v -> {
                repositionMode = false; saveSettings(); showModelMode();
            });
            styleButton(done, true);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            dlp.setMargins(0, 0, 0, dp(24));
            done.setLayoutParams(dlp);
            root.addView(done);
        }
    }

    void enableBarReposition(View bar, View scroll) {
        final float[] last = new float[3];
        bar.setOnTouchListener((v, e) -> {
            if (e.getPointerCount() == 2) {
                float dist = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                if (e.getActionMasked() == MotionEvent.ACTION_MOVE && last[2] > 0) {
                    barScale = Math.max(0.5f, Math.min(2.5f, barScale * dist / last[2]));
                    saveSettings();
                    showModelMode();
                }
                last[2] = dist;
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
                lp.leftMargin = Math.max(0, lp.leftMargin + (int) (e.getRawX() - last[0]));
                lp.topMargin = Math.max(0, lp.topMargin + (int) (e.getRawY() - last[1]));
                v.setLayoutParams(lp);
                FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) scroll.getLayoutParams();
                slp.leftMargin = lp.leftMargin; slp.topMargin = lp.topMargin;
                scroll.setLayoutParams(slp);
                barX = lp.leftMargin / getResources().getDisplayMetrics().density;
                barY = lp.topMargin / getResources().getDisplayMetrics().density;
            }
            last[0] = e.getRawX(); last[1] = e.getRawY();
            if (e.getActionMasked() == MotionEvent.ACTION_UP) saveSettings();
            return true;
        });
    }

    Button smallButton(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        styleButton(b, false);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        return b;
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if ("model".equals(screen)) showModelMode();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 7 && res.length > 0
                && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
                && cameraOn) showModelMode();
    }

    void startCamera() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, 7);
            return;
        }
        if (cameraTexture == null) return;
        cameraTexture.setSurfaceTextureListener(new android.view.TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) {
                openCamera(st);
            }
            public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) {}
            public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) {
                stopCamera(); return true;
            }
            public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {}
        });
        if (cameraTexture.isAvailable()) openCamera(cameraTexture.getSurfaceTexture());
    }

    void openCamera(android.graphics.SurfaceTexture st) {
        try {
            android.hardware.camera2.CameraManager cm =
                    (android.hardware.camera2.CameraManager) getSystemService(CAMERA_SERVICE);
            String chosen = chosenCameraId;
            for (String id : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(id).get(
                        android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                int want = frontCamera
                        ? android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
                        : android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK;
                if (facing != null && facing == want) { chosen = id; break; }
                if (chosen == null) chosen = id;
            }
            if (chosen == null) return;
            // Proper Camera2 transform: sensor orientation + display rotation + preview size
            try {
                android.hardware.camera2.CameraCharacteristics ch =
                    cm.getCameraCharacteristics(chosen);
                activeArray = ch.get(android.hardware.camera2.CameraCharacteristics
                        .SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                Float mz = ch.get(android.hardware.camera2.CameraCharacteristics
                        .SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                maxDigitalZoom = mz == null ? 1f : Math.max(1f, mz);
                android.util.Range<Integer> aeRange = ch.get(
                        android.hardware.camera2.CameraCharacteristics
                        .CONTROL_AE_COMPENSATION_RANGE);
                if (aeRange != null) {
                    exposureMin = aeRange.getLower();
                    exposureMax = aeRange.getUpper();
                } else { exposureMin = 0; exposureMax = 0; }
                android.util.Rational aeStep = ch.get(
                        android.hardware.camera2.CameraCharacteristics
                        .CONTROL_AE_COMPENSATION_STEP);
                exposureStepEv = aeStep == null ? 0f : aeStep.floatValue();
                exposureCompensation = Math.max(exposureMin,
                        Math.min(exposureMax, exposureCompensation));
                Integer facingActual = ch.get(android.hardware.camera2
                        .CameraCharacteristics.LENS_FACING);
                cameraFacingFront = facingActual != null && facingActual
                        == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT;
                Integer sensor = ch.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION);
                android.hardware.camera2.params.StreamConfigurationMap map = ch.get(
                    android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                android.util.Size[] sizes = map.getOutputSizes(android.graphics.SurfaceTexture.class);
                android.util.Size preview = sizes[0];
                int vw = cameraTexture.getWidth(), vh = cameraTexture.getHeight();
                for (android.util.Size sz : sizes) {
                    if (sz.getWidth() >= 1280 && sz.getWidth() <= 1920
                        && Math.abs((float)sz.getWidth()/sz.getHeight() - 16f/9f) < 0.1f) { preview = sz; break; }
                }
                st.setDefaultBufferSize(preview.getWidth(), preview.getHeight());
                int rotation = getWindowManager().getDefaultDisplay().getRotation();
                android.graphics.Matrix matrix = new android.graphics.Matrix();
                android.graphics.RectF viewRect = new android.graphics.RectF(0, 0, vw, vh);
                android.graphics.RectF bufferRect = new android.graphics.RectF(0, 0,
                    preview.getHeight(), preview.getWidth());
                float cx = viewRect.centerX(), cy = viewRect.centerY();
                if (rotation == android.view.Surface.ROTATION_90
                    || rotation == android.view.Surface.ROTATION_270) {
                    bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY());
                    matrix.setRectToRect(viewRect, bufferRect, android.graphics.Matrix.ScaleToFit.FILL);
                    float scale = Math.max((float) vh / preview.getHeight(),
                                           (float) vw / preview.getWidth());
                    matrix.postScale(scale, scale, cx, cy);
                    matrix.postRotate(90 * (rotation - 2), cx, cy);
                } else if (rotation == android.view.Surface.ROTATION_180) {
                    matrix.postRotate(180, cx, cy);
                }
                cameraTexture.setTransform(matrix);
            } catch (Exception ignored) {}
            android.view.Surface surface = new android.view.Surface(st);
            cm.openCamera(chosen, new android.hardware.camera2.CameraDevice.StateCallback() {
                public void onOpened(android.hardware.camera2.CameraDevice cam) {
                    cameraDevice = cam;
                    try {
                        android.hardware.camera2.CaptureRequest.Builder b =
                                cam.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(surface);
                        cam.createCaptureSession(java.util.Collections.singletonList(surface),
                                new android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                    public void onConfigured(android.hardware.camera2.CameraCaptureSession ses) {
                                        cameraSession = ses;
                                        previewBuilder = b;
                                        applyCameraControls(false);
                                    }
                                    public void onConfigureFailed(android.hardware.camera2.CameraCaptureSession ses) {}
                                }, null);
                    } catch (Exception ignored) {}
                }
                public void onDisconnected(android.hardware.camera2.CameraDevice cam) { cam.close(); }
                public void onError(android.hardware.camera2.CameraDevice cam, int e) { cam.close(); }
            }, null);
        } catch (Exception e) {
            toast("Camera failed: " + e.getMessage());
        }
    }

    void stopCamera() {
        cameraSession = null;
        previewBuilder = null;
        focusRegion = null;
        if (cameraDevice != null) { cameraDevice.close(); cameraDevice = null; }
    }

    void applyCameraControls(boolean triggerFocus) {
        if (cameraSession == null || previewBuilder == null) return;
        try {
            if (activeArray != null) {
                float z = Math.max(1f, Math.min(maxDigitalZoom, cameraZoom));
                int cw = Math.round(activeArray.width() / z);
                int chh = Math.round(activeArray.height() / z);
                int left = activeArray.left + (activeArray.width() - cw) / 2;
                int top = activeArray.top + (activeArray.height() - chh) / 2;
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .SCALER_CROP_REGION,
                        new android.graphics.Rect(left, top, left + cw, top + chh));
            }
            previewBuilder.set(android.hardware.camera2.CaptureRequest
                    .CONTROL_AE_MODE, android.hardware.camera2
                    .CaptureRequest.CONTROL_AE_MODE_ON);
            previewBuilder.set(android.hardware.camera2.CaptureRequest
                    .CONTROL_AE_EXPOSURE_COMPENSATION,
                    brightnessDragOn ? Math.max(exposureMin,
                            Math.min(exposureMax, exposureCompensation)) : 0);
            if (focusRegion != null) {
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AF_MODE, android.hardware.camera2
                        .CaptureRequest.CONTROL_AF_MODE_AUTO);
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AF_REGIONS,
                        new android.hardware.camera2.params.MeteringRectangle[]{focusRegion});
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AE_REGIONS,
                        new android.hardware.camera2.params.MeteringRectangle[]{focusRegion});
            } else {
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AF_MODE, android.hardware.camera2
                        .CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AF_REGIONS, null);
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AE_REGIONS, null);
            }
            if (triggerFocus && focusRegion != null) {
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AF_TRIGGER, android.hardware.camera2
                        .CaptureRequest.CONTROL_AF_TRIGGER_START);
                cameraSession.capture(previewBuilder.build(), null, null);
                previewBuilder.set(android.hardware.camera2.CaptureRequest
                        .CONTROL_AF_TRIGGER, android.hardware.camera2
                        .CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
            }
            cameraSession.setRepeatingRequest(previewBuilder.build(), null, null);
        } catch (Exception ignored) {}
    }

    void focusCameraAt(float viewX, float viewY, int viewW, int viewH) {
        if (!cameraOn || activeArray == null || viewW <= 0 || viewH <= 0) return;
        float nx = Math.max(0f, Math.min(1f, viewX / viewW));
        float ny = Math.max(0f, Math.min(1f, viewY / viewH));
        if (cameraFacingFront) nx = 1f - nx;
        float sx = nx, sy = ny;
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        if (viewW > viewH) {
            // raw buffer is rotated 90 deg vs the upright preview in landscape
            if (rotation == android.view.Surface.ROTATION_270
                    || rotation == android.view.Surface.ROTATION_180) {
                sx = ny; sy = 1f - nx;
            } else {
                sx = 1f - ny; sy = nx;
            }
        } else if (rotation == android.view.Surface.ROTATION_180) {
            sx = 1f - nx; sy = 1f - ny;
        }
        int cx = activeArray.left + Math.round(sx * activeArray.width());
        int cy = activeArray.top + Math.round(sy * activeArray.height());
        int half = Math.max(40, Math.round(Math.min(activeArray.width(),
                activeArray.height()) * 0.06f));
        android.graphics.Rect r = new android.graphics.Rect(
                Math.max(activeArray.left, cx - half),
                Math.max(activeArray.top, cy - half),
                Math.min(activeArray.right, cx + half),
                Math.min(activeArray.bottom, cy + half));
        focusRegion = new android.hardware.camera2.params.MeteringRectangle(r, 1000);
        applyCameraControls(true);
    }

    void autoFocusCamera() {
        focusRegion = null;
        applyCameraControls(false);
    }

    boolean exposureDragSupported() {
        return brightnessDragOn && cameraMode && cameraOn
                && exposureMax > exposureMin;
    }

    void setExposureCompensation(int steps) {
        int clamped = Math.max(exposureMin, Math.min(exposureMax, steps));
        if (clamped == exposureCompensation) return;
        exposureCompensation = clamped;
        applyCameraControls(false);
    }

    float exposureEv() {
        return exposureCompensation * exposureStepEv;
    }

    // Camera bitmap matching the on-screen preview. TextureView.getBitmap
    // does not apply the preview rotation, so in horizontal (landscape) the
    // raw frame is sideways in saved photos/videos while vertical is fine.
    // Rotate the landscape frame back upright and centre-crop fill.
    // Latest camera frame for the recorder thread. 0.39 captured a fresh
    // full-display bitmap (plus a rotated copy in landscape) on the UI
    // thread every 33ms: ~40MB of allocation per frame at 2880x1800,
    // which caused GC/UI lag and dropped recording frame rate. Now a
    // dedicated thread reuses triple buffers (TextureView.getBitmap is
    // thread-safe) and caps the camera cache at the camera's native
    // 1920px long edge -- the preview stream is at most 1920 wide, so
    // capturing it at display size only upscaled. Output resolution is
    // unchanged; the model is still drawn at full recording size.
    volatile Bitmap cachedCameraFrame;
    final Bitmap[] cameraFrameBuffers = new Bitmap[3];
    Bitmap cameraRawBuffer;
    int cameraBufferIndex;
    int cameraCacheW, cameraCacheH;
    android.os.HandlerThread cameraCacheThread;
    android.os.Handler cameraCacheHandler;
    final Paint cameraRotatePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    final Matrix cameraRotateMatrix = new Matrix();
    final Canvas cameraRotateCanvas = new Canvas();
    final Runnable cameraCacheTick = new Runnable() {
        public void run() {
            if (!recording || !cameraOn) return;
            long start = android.os.SystemClock.uptimeMillis();
            updateCachedCameraFrame();
            if (cameraCacheHandler != null && recording) {
                long spent = android.os.SystemClock.uptimeMillis() - start;
                cameraCacheHandler.postDelayed(this, Math.max(1, 33 - spent));
            }
        }
    };

    Bitmap reusableBitmap(Bitmap b, int w, int h) {
        if (b != null && b.getWidth() == w && b.getHeight() == h
                && b.getConfig() == Bitmap.Config.ARGB_8888 && b.isMutable())
            return b;
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    }

    void updateCachedCameraFrame() {
        if (cameraTexture == null || !cameraTexture.isAvailable()
                || cameraCacheW <= 0 || cameraCacheH <= 0) return;
        int w = cameraCacheW, h = cameraCacheH;
        int idx = cameraBufferIndex;
        cameraBufferIndex = (cameraBufferIndex + 1) % cameraFrameBuffers.length;
        Bitmap out = reusableBitmap(cameraFrameBuffers[idx], w, h);
        cameraFrameBuffers[idx] = out;
        try {
            if (w <= h) {
                cameraTexture.getBitmap(out);
            } else {
                cameraRawBuffer = reusableBitmap(cameraRawBuffer, h, w);
                cameraTexture.getBitmap(cameraRawBuffer);
                int rotation = getWindowManager().getDefaultDisplay().getRotation();
                float angle = (rotation == android.view.Surface.ROTATION_270
                        || rotation == android.view.Surface.ROTATION_180) ? 90f : -90f;
                if (cameraFacingFront) angle = -angle;
                cameraRotateMatrix.reset();
                cameraRotateMatrix.postTranslate(-h / 2f, -w / 2f);
                cameraRotateMatrix.postRotate(angle);
                cameraRotateMatrix.postTranslate(w / 2f, h / 2f);
                cameraRotateCanvas.setBitmap(out);
                cameraRotateCanvas.drawBitmap(cameraRawBuffer,
                        cameraRotateMatrix, cameraRotatePaint);
                cameraRotateCanvas.setBitmap(null);
            }
            cachedCameraFrame = out;
        } catch (Exception ignored) {}
    }

    void startCameraCache(int viewW, int viewH) {
        stopCameraCache();
        float scale = Math.min(1f, 1920f / Math.max(viewW, viewH));
        cameraCacheW = Math.max(2, Math.round(viewW * scale)) & ~1;
        cameraCacheH = Math.max(2, Math.round(viewH * scale)) & ~1;
        updateCachedCameraFrame();  // first frame ready before encoder starts
        cameraCacheThread = new android.os.HandlerThread("ocp-camera-cache",
                android.os.Process.THREAD_PRIORITY_DISPLAY);
        cameraCacheThread.start();
        cameraCacheHandler = new android.os.Handler(cameraCacheThread.getLooper());
        cameraCacheHandler.postDelayed(cameraCacheTick, 33);
    }

    void stopCameraCache() {
        if (cameraCacheHandler != null)
            cameraCacheHandler.removeCallbacks(cameraCacheTick);
        cameraCacheHandler = null;
        if (cameraCacheThread != null) {
            cameraCacheThread.quitSafely();
            try { cameraCacheThread.join(500); } catch (Exception ignored) {}
            cameraCacheThread = null;
        }
    }

    Bitmap cameraBitmapUpright(int w, int h) {
        if (cameraTexture == null || !cameraTexture.isAvailable()) return null;
        if (w <= h) return cameraTexture.getBitmap(w, h);
        // Landscape: the raw frame holds the scene sideways. Request it at
        // swapped (portrait) dimensions so its aspect is undistorted, then
        // rotate upright into exactly w x h. (0.38 requested w x h and
        // scaled by w/h, which stretched the saved background.)
        Bitmap raw = cameraTexture.getBitmap(h, w);
        if (raw == null) return null;
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        float angle = (rotation == android.view.Surface.ROTATION_270
                || rotation == android.view.Surface.ROTATION_180) ? 90f : -90f;
        if (cameraFacingFront) angle = -angle;
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Matrix m = new Matrix();
        m.postTranslate(-h / 2f, -w / 2f);
        m.postRotate(angle);
        m.postTranslate(w / 2f, h / 2f);
        cv.drawBitmap(raw, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    void playSound(int res) {
        try { android.media.MediaPlayer mp = android.media.MediaPlayer.create(this, res);
            if (mp != null) { mp.setOnCompletionListener(m -> m.release()); mp.start(); } }
        catch (Exception ignored) {}
    }
    void takePhoto() {
        playSound(R.raw.snap);
        try {
            int w = modelView.getWidth(), h = modelView.getHeight();
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bmp);
            modelView.drawScene(cv, w, h, true);
            if (squareMode) {
                int side = Math.min(w, h);
                bmp = Bitmap.createBitmap(bmp, (w - side) / 2, (h - side) / 2,
                        side, side);
            }
            String name = "OrangeCatPng-" + new java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".png";
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, DCIM_ROOT);
            Uri out = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            try (java.io.OutputStream os = getContentResolver().openOutputStream(out)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            toast("Photo saved");
        } catch (Exception e) {
            toast("Saving failed");
        }
    }

    void showCapturesGallery() {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setType("image/*");
        try { startActivity(i); } catch (Exception e) { toast("No gallery app"); }
    }

    // Select Model: 2 tabs - Models / Images (still images gallery).
    // Every added still is copied into DCIM/Orange Cat PNGtuber/Stills so
    // it stays in the Images tab; tap one to use it as the still.
    int selectTab = 0;
    AlertDialog selectDialog;
    LinearLayout selectRoot;
    List<Model> selectModels = new ArrayList<>();
    List<Uri> selectStills = new ArrayList<>();
    List<String> selectStillNames = new ArrayList<>();
    boolean selectLoaded = false;
    void showSelectModel() { showSelectModel(selectTab); }
    void showSelectModel(int tab) {
        selectTab = tab;
        if (selectDialog != null && selectDialog.isShowing()) {
            renderSelect(tab);
            return;
        }
        selectLoaded = false;
        selectRoot = new LinearLayout(this);
        selectRoot.setOrientation(LinearLayout.VERTICAL);
        selectRoot.setBackgroundColor(NAVY);
        selectDialog = new AlertDialog.Builder(this)
                .setTitle("Select Model")
                .setView(selectRoot)
                .setNegativeButton("Cancel", null)
                .create();
        selectDialog.setOnDismissListener(d -> selectDialog = null);
        selectDialog.show();
        renderSelect(tab);
        // MediaStore queries off the UI thread (was part of the lag).
        new Thread(() -> {
            loadModelsFromDcim();
            List<Model> ms = new ArrayList<>(models.values());
            List<Uri> st = new ArrayList<>();
            List<String> sn = new ArrayList<>();
            loadStillsWithNames(st, sn);
            ui.post(() -> {
                selectModels = ms; selectStills = st; selectStillNames = sn;
                selectLoaded = true;
                if (selectDialog != null && selectDialog.isShowing())
                    renderSelect(selectTab);
            });
        }).start();
    }
    // Rebuilds the SAME dialog's content - tab switches never stack dialogs.
    void renderSelect(int tab) {
        selectTab = tab;
        if (selectRoot == null) return;
        selectRoot.removeAllViews();
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(16), dp(12), dp(16), dp(4));
        String[] tabNames = {"Models", "Images"};
        for (int i = 0; i < 2; i++) {
            final int t = i;
            Button b = new Button(this);
            b.setText(tabNames[i]);
            b.setAllCaps(false);
            styleButton(b, i == tab);
            b.setOnClickListener(v -> renderSelect(t));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1);
            lp.setMargins(dp(6), 0, dp(6), 0);
            b.setLayoutParams(lp);
            tabs.addView(b);
        }
        selectRoot.addView(tabs);
        if (!selectLoaded) {
            TextView loading = new TextView(this);
            loading.setText("Loading...");
            loading.setTextColor(Color.WHITE);
            loading.setGravity(Gravity.CENTER);
            loading.setPadding(dp(24), dp(32), dp(24), dp(32));
            selectRoot.addView(loading);
            return;
        }
        final List<Model> list = selectModels;
        final List<Uri> stills = selectStills;
        final List<String> stillNames = selectStillNames;
        if (tab == 1) {
            selectRoot.addView(bigButton("+ Add Image", v -> {
                if (selectDialog != null) selectDialog.dismiss();
                Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(it, REQ_STILL);
            }, true));
            if (stills.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("No still images yet. Add one and it will stay here.");
                empty.setTextColor(Color.WHITE);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(24), dp(24), dp(24), dp(24));
                selectRoot.addView(empty);
            }
        } else if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No models yet - make one in Edit Model, "
                    + "or use the Images tab for a still image.");
            empty.setTextColor(Color.WHITE);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(24), dp(24), dp(24));
            selectRoot.addView(empty);
        }
        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setPadding(dp(16), dp(8), dp(16), dp(16));
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(12));
        grid.setAdapter(new BaseAdapter() {
            public int getCount() { return tab == 1 ? stills.size() : list.size(); }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View convert, ViewGroup parent) {
                LinearLayout cell = new LinearLayout(MainActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackgroundColor(PANEL);
                cell.setPadding(dp(8), dp(8), dp(8), dp(8));
                ImageView img = new ImageView(MainActivity.this);
                img.setScaleType(ImageView.ScaleType.FIT_CENTER);
                loadThumbAsync(img, tab == 1 ? stills.get(i)
                        : modelThumbUri(list.get(i)));
                cell.addView(img, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
                TextView name = new TextView(MainActivity.this);
                name.setText(tab == 1 ? stillNames.get(i) : list.get(i).name);
                name.setGravity(Gravity.CENTER);
                name.setTextSize(16);
                name.setTextColor(Color.WHITE);
                cell.addView(name);
                return cell;
            }
        });
        int gridH = Math.max(dp(300),
                getResources().getDisplayMetrics().heightPixels * 55 / 100);
        selectRoot.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, gridH));
        grid.setOnItemClickListener((p, v, i, id) -> {
            if (tab == 1) applyStill(stills.get(i));
            else selectModel(list.get(i));
            if (selectDialog != null) selectDialog.dismiss();
        });
        if (tab == 1) grid.setOnItemLongClickListener((p, v, i, id) -> {
            new AlertDialog.Builder(this)
                    .setTitle("Delete still image?")
                    .setMessage(stillNames.get(i))
                    .setPositiveButton("Delete", (d, w) -> {
                        Uri dead = stills.get(i);
                        stills.remove(i); stillNames.remove(i);
                        renderSelect(1);
                        new Thread(() -> {
                            try { getContentResolver().delete(dead, null, null); }
                            catch (Exception ignored) {}
                        }).start();
                    })
                    .setNegativeButton("Cancel", null).show();
            return true;
        });
    }

    void loadStillsWithNames(List<Uri> uris, List<String> names) {
        try (Cursor c = getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME},
                MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?",
                new String[]{DCIM_ROOT + "/Stills/%"},
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (c != null) while (c.moveToNext()) {
                uris.add(Uri.withAppendedPath(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(c.getLong(0))));
                String n = c.getString(1);
                names.add(n == null ? "Image" : n);
            }
        } catch (Exception ignored) {}
    }

    String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null)
                return c.getString(0);
        } catch (Exception ignored) {}
        String seg = uri.getLastPathSegment();
        return seg == null ? "Image" : seg;
    }

    List<Uri> loadStills() {
        List<Uri> out = new ArrayList<>();
        try (Cursor c = getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID},
                MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?",
                new String[]{DCIM_ROOT + "/Stills/%"},
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (c != null) while (c.moveToNext())
                out.add(Uri.withAppendedPath(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(c.getLong(0))));
        } catch (Exception ignored) {}
        return out;
    }

    // Use a still image in place of the model (all 4 states).
    void applyStill(Uri uri) {
        Bitmap bmp = loadBitmap(uri);
        if (bmp == null) { toast("Could not load image"); return; }
        prefs.edit().putString("snapshotStillUri", uri.toString()).apply();
        stillBitmap = bmp;
        for (int i = 0; i < 4; i++) stillStateBitmaps[i] = bmp;
        stillImageActive = true;
        currentExpr = null;
        hotkeyExpr = null; hotkeyHeld = false; pitchTrigger = false;
        if (currentModel == null) {
            currentModel = new Model();
            currentModel.name = "Still Image";
            models.put(currentModel.name, currentModel);
        }
        ensureBitmaps(currentModel);
        for (int i = 0; i < 4; i++) currentModel.bitmaps[i] = bmp;
        if (modelView != null) modelView.setModel(currentModel);
        toast("Still image loaded");
    }

    // Copy a picked still into the persistent Stills gallery, then use it.
    void addStillFromPick(Uri src) {
        new Thread(() -> {
            Uri saved = null;
            try {
                String name = displayName(src);
                if (!name.contains(".")) name = name + ".png";
                String mime = getContentResolver().getType(src);
                if (mime == null) mime = "image/png";
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, mime);
                v.put(MediaStore.Images.Media.RELATIVE_PATH, DCIM_ROOT + "/Stills");
                if (Build.VERSION.SDK_INT >= 29)
                    v.put(MediaStore.Images.Media.IS_PENDING, 1);
                saved = getContentResolver().insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (saved != null) {
                    try (InputStream in = getContentResolver().openInputStream(src);
                         OutputStream out = getContentResolver().openOutputStream(saved)) {
                        byte[] buf = new byte[65536]; int n;
                        while (in != null && (n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Images.Media.IS_PENDING, 0);
                        getContentResolver().update(saved, done, null, null);
                    }
                }
            } catch (Exception ignored) { saved = null; }
            final Uri use = saved != null ? saved : src;
            ui.post(() -> applyStill(use));
        }).start();
    }

    // ---- Backup / export / import (0.34) ----
    AlertDialog backupProgress(String msg) {
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Please wait").setMessage(msg).setCancelable(false).create();
        d.show();
        return d;
    }
    void backupResult(Backup.Result r) {
        new AlertDialog.Builder(this).setTitle(r.title).setMessage(r.message)
                .setPositiveButton("OK", null).show();
    }
    void backupNow() {
        if (recording) { toast("Stop recording before backup"); return; }
        saveSettings();
        AlertDialog prog = backupProgress("Backing up models, settings, backgrounds and stills...");
        new Thread(() -> {
            Backup.Result r = Backup.exportBackup(this);
            ui.post(() -> { prog.dismiss(); backupResult(r); });
        }).start();
    }
    void exportModelPick() {
        loadModelsFromDcim();
        List<Model> list = new ArrayList<>(models.values());
        if (list.isEmpty()) { toast("No models to export"); return; }
        String[] names = new String[list.size()];
        for (int i = 0; i < list.size(); i++) names[i] = list.get(i).name;
        new AlertDialog.Builder(this).setTitle("Export model")
                .setItems(names, (d, w) -> exportModelRun(names[w])).show();
    }
    void exportModelRun(String name) {
        AlertDialog prog = backupProgress("Exporting " + name + "...");
        new Thread(() -> {
            Backup.Result r = Backup.exportModel(this, name);
            ui.post(() -> { prog.dismiss(); backupResult(r); });
        }).start();
    }
    void importModelPick() { zipPick(false); }
    void restorePick() { zipPick(true); }
    void zipPick(boolean restore) {
        AlertDialog prog = backupProgress("Looking in Documents/Orange Cat Back Ups...");
        new Thread(() -> {
            ArrayList<Backup.BackupFile> files = Backup.listBackups(this);
            ui.post(() -> {
                prog.dismiss();
                String[] labels = new String[files.size() + 1];
                for (int i = 0; i < files.size(); i++)
                    labels[i] = files.get(i).name
                            + (files.get(i).size > 0
                               ? "  -  " + Backup.humanSize(files.get(i).size) : "");
                labels[files.size()] = "Pick zip file...";
                new AlertDialog.Builder(this)
                        .setTitle(restore ? "Restore from backup" : "Import model")
                        .setMessage(files.isEmpty()
                                ? "No zip found in Documents/Orange Cat Back Ups yet. "
                                  + "Pick the zip file instead (e.g. exported "
                                  + "from Orange Cat Broadcaster)."
                                : null)
                        .setItems(labels, (d, w) -> {
                            if (w == files.size()) {
                                Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                it.setType("*/*");
                                it.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "application/octet-stream"});
                                it.addCategory(Intent.CATEGORY_OPENABLE);
                                startActivityForResult(it,
                                        restore ? REQ_RESTORE_ZIP : REQ_IMPORT_ZIP);
                            } else {
                                Backup.BackupFile b = files.get(w);
                                confirmZip(restore, b.uri, b.name);
                            }
                        }).show();
            });
        }).start();
    }
    interface ChosenNames { void done(LinkedHashMap<String, String> chosen); }
    // Rename popup on every import (Cat): original name prefilled, editable.
    void renameImportPopup(java.util.List<String> originals, int idx,
            LinkedHashMap<String, String> chosen, ChosenNames done) {
        if (idx >= originals.size()) { done.done(chosen); return; }
        String original = originals.get(idx);
        EditText field = new EditText(this);
        field.setText(original); field.setSingleLine(true);
        field.setSelectAllOnFocus(true);
        loadModelsFromDcim();
        boolean clash = models.containsKey(original);
        new AlertDialog.Builder(this).setTitle("Import model")
                .setMessage("Name for the imported model:"
                        + (clash ? "\n\n\"" + original + "\" already exists here. "
                                + "Keeping this name imports it as \"" + original
                                + " (2)\" instead." : ""))
                .setView(field)
                .setPositiveButton("Import", (d, w) -> {
                    String name = field.getText().toString().trim();
                    chosen.put(original, name.isEmpty() ? original : name);
                    renameImportPopup(originals, idx + 1, chosen, done);
                })
                .setNegativeButton("Cancel", (d, w) -> toast("Import cancelled"))
                .show();
        field.requestFocus();
    }
    void confirmZip(boolean restore, Uri uri, String name) {
        if (restore) {
            new AlertDialog.Builder(this)
                    .setTitle("Restore backup?")
                    .setMessage("Restore " + name + "?\n\nThis overwrites same-name "
                            + "models, backgrounds, stills and settings.")
                    .setPositiveButton("Restore", (d, w) -> runZip(true, uri, name, null))
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        AlertDialog prog = backupProgress("Reading " + name + "...");
        new Thread(() -> {
            ArrayList<String> found; String error = null;
            try { found = Backup.peekModelNames(this, uri, name); }
            catch (Exception e) { found = new ArrayList<>();
                error = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " - " + e.getMessage()); }
            final String err = error; final ArrayList<String> foundModels = found;
            ui.post(() -> {
                prog.dismiss();
                if (foundModels.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("Import failed")
                            .setMessage(err != null ? name + ": " + err
                                    : name + " has no models/ entries - not an "
                                    + "Orange Cat model or backup zip.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                renameImportPopup(foundModels, 0, new LinkedHashMap<>(),
                        chosen -> runZip(false, uri, name, chosen));
            });
        }).start();
    }
    void runZip(boolean restore, Uri uri, String name,
            LinkedHashMap<String, String> chosen) {
        AlertDialog prog = backupProgress(
                (restore ? "Restoring " : "Importing ") + name + "...");
        new Thread(() -> {
            Backup.Result r = restore ? Backup.restoreBackup(this, uri, name)
                    : Backup.importModels(this, uri, name, chosen);
            ui.post(() -> {
                prog.dismiss();
                if (r.ok) {
                    if (!restore && r.importedNames != null
                            && !r.importedNames.isEmpty()) {
                        // Deleted models are only hidden; an import under
                        // that name must become visible again.
                        java.util.Set<String> hidden = readHiddenModels();
                        if (hidden.removeAll(r.importedNames)) {
                            writeHiddenModels(hidden);
                            prefs.edit().putStringSet("hiddenModels",
                                    new java.util.HashSet<>(hidden)).commit();
                        }
                    }
                    loadModelsFromDcim();
                    if (restore) {
                        loadSettingsFromDcim();
                        if (currentModel != null
                                && models.containsKey(currentModel.name)) {
                            currentModel = models.get(currentModel.name);
                            ensureBitmaps(currentModel);
                            if (modelView != null) modelView.setModel(currentModel);
                        }
                    }
                    if ("gallery".equals(screen)) showSetupGallery();
                }
                backupResult(r);
            });
        }).start();
    }

    int currentState() {
        return (mouthOpen ? 1 : 0) + (eyesClosed ? 2 : 0);
    }

    int lastMouthState = -1;
    void refreshModelState() {
        int ms = mouthOpen ? 1 : 0;
        if (lastMouthState >= 0 && ms != lastMouthState && ms == 1) {
            if (animBounce) bounceStartMs = System.currentTimeMillis();
            if (animPopping) popStartMs = System.currentTimeMillis();
        }
        lastMouthState = ms;
        if (modelView != null) modelView.setState(currentState());
    }

    // Natural blinking (Cat's spec): every 10-30s, eyes closed 0.5s.
    // Roughly 1 in 5-10 blinks is a double blink:
    // 0.5s closed, 0.5s open, 0.5s closed, 0.5s open.
    int blinksUntilDouble = -1;

    void scheduleBlink() {
        if (blinkScheduled) return;
        blinkScheduled = true;
        long interval = 10_000 + random.nextInt(20_001);  // 10-30s
        ui.postDelayed(() -> { blinkScheduled = false; doBlink(); }, interval);
    }

    void doBlink() {
        if (modelView == null || !modelView.isAttachedToWindow()) return;
        if (!animBlinking) { scheduleBlink(); return; }
        if (blinksUntilDouble < 0) blinksUntilDouble = 5 + random.nextInt(6); // 5-10
        boolean doubleBlink = --blinksUntilDouble <= 0;
        if (doubleBlink) blinksUntilDouble = 5 + random.nextInt(6);
        eyesClosed = true;
        refreshModelState();
        ui.postDelayed(() -> {
            eyesClosed = false;
            refreshModelState();
            if (doubleBlink) {
                ui.postDelayed(() -> {
                    eyesClosed = true;
                    refreshModelState();
                    ui.postDelayed(() -> {
                        eyesClosed = false;
                        refreshModelState();
                        scheduleBlink();
                    }, 250);
                }, 250);
            } else {
                scheduleBlink();
            }
        }, 250);
    }

    // ---- Mic chooser (Settings > General, like camera chooser) ----
    // Auto priority: USB mic > Device mic > Bluetooth. A manually chosen
    // mic that disconnects falls back to that same priority order.
    java.util.List<AudioDeviceInfo> micDevices() {
        java.util.List<AudioDeviceInfo> out = new ArrayList<>();
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                switch (d.getType()) {
                    case AudioDeviceInfo.TYPE_BUILTIN_MIC:
                    case AudioDeviceInfo.TYPE_USB_DEVICE:
                    case AudioDeviceInfo.TYPE_USB_HEADSET:
                    case AudioDeviceInfo.TYPE_USB_ACCESSORY:
                    case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    case AudioDeviceInfo.TYPE_BLE_HEADSET:
                    case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    case AudioDeviceInfo.TYPE_HDMI:
                    case AudioDeviceInfo.TYPE_LINE_ANALOG:
                    case AudioDeviceInfo.TYPE_LINE_DIGITAL:
                    case AudioDeviceInfo.TYPE_DOCK:
                        out.add(d); break;
                    default: break;
                }
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> {
            int c = Integer.compare(micPriority(a.getType()), micPriority(b.getType()));
            return c != 0 ? c : micLabel(a).compareToIgnoreCase(micLabel(b));
        });
        return out;
    }
    int micPriority(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return 0; // USB first
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return 1;    // then device
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return 2;
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLE_HEADSET: return 3;    // then Bluetooth
            default: return 4;
        }
    }
    String micTypeLabel(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB";
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "Device";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "Wired";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLE_HEADSET: return "Bluetooth";
            case AudioDeviceInfo.TYPE_HDMI: return "HDMI";
            case AudioDeviceInfo.TYPE_LINE_ANALOG:
            case AudioDeviceInfo.TYPE_LINE_DIGITAL: return "Line-in";
            case AudioDeviceInfo.TYPE_DOCK: return "Dock";
            default: return "Mic";
        }
    }
    String micKey(AudioDeviceInfo d) {
        String addr = "";
        try { addr = d.getAddress() == null ? "" : d.getAddress(); } catch (Exception ignored) {}
        return d.getType() + "|" + d.getProductName() + "|" + addr;
    }
    String micLabel(AudioDeviceInfo d) {
        String name = d.getProductName() == null ? "" : d.getProductName().toString().trim();
        if (name.isEmpty()) name = micTypeLabel(d.getType()) + " mic";
        return name + " (" + micTypeLabel(d.getType()) + ")";
    }
    // Chosen mic if still connected, else Auto by priority; null = system default.
    AudioDeviceInfo preferredMic() {
        java.util.List<AudioDeviceInfo> devs = micDevices();
        if (chosenMicKey != null)
            for (AudioDeviceInfo d : devs)
                if (micKey(d).equals(chosenMicKey)) return d;
        return devs.isEmpty() ? null : devs.get(0);
    }
    String micSettingLabel() {
        if (chosenMicKey == null) return "Auto (USB > Device > Bluetooth)";
        for (AudioDeviceInfo d : micDevices())
            if (micKey(d).equals(chosenMicKey)) return micLabel(d);
        return (chosenMicName == null ? "Chosen mic" : chosenMicName)
                + " (not connected, using Auto)";
    }
    void applyPreferredMic(AudioRecord rec) {
        try {
            AudioDeviceInfo d = preferredMic();
            if (d != null && rec != null) rec.setPreferredDevice(d);
        } catch (Exception ignored) {}
    }

    // Mic volume -> mouth open/closed (PRISM style threshold + hold)
    void startMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions();
            return;
        }
        stopMic();
        int rate = 44100;
        int bufSize = AudioRecord.getMinBufferSize(rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        try {
            mic = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(bufSize, rate / 5));
        } catch (Exception e) { return; }
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) return;
        applyPreferredMic(mic);
        micRunning = true;
        mic.startRecording();
        micThread = new Thread(() -> {
            short[] buf = new short[1024];
            while (micRunning) {
                int n = mic.read(buf, 0, buf.length);
                if (n <= 0) continue;
                double sum = 0;
                for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                double rms = Math.sqrt(sum / n) / 32768.0;
                currentRms = rms;
                boolean open = !muted && rms > sensitivity;
                if (open) lastAudioMs = System.currentTimeMillis();
                if (autoPitchMode && rms > sensitivity * 0.6 && currentExpr == null
                        && System.currentTimeMillis() - lastPitchDetectMs >= 120) {
                    lastPitchDetectMs = System.currentTimeMillis();
                    detectPitch(buf, n, rate);
                }
                long now = System.currentTimeMillis();
                if (open) mouthHoldUntil = now + 140;
                boolean shouldOpen = now < mouthHoldUntil;
                if (shouldOpen != mouthOpen) {
                    mouthOpen = shouldOpen;
                    ui.post(this::refreshModelState);
                }
            }
        });
        micThread.start();
    }


    // Autocorrelation pitch estimate; a clear pitch shift vs the running
    // baseline triggers an emote switch (MOZ-3 TR style).
    void detectPitch(short[] buf, int n, int rate) {
        int minLag = rate / 400, maxLag = Math.min(rate / 70, n - 1);
        double best = 0; int bestLag = -1;
        for (int lag = minLag; lag <= maxLag; lag++) {
            double corr = 0;
            for (int i = 0; i + lag < n; i++) corr += (double) buf[i] * buf[i + lag];
            if (corr > best) { best = corr; bestLag = lag; }
        }
        if (bestLag <= 0) return;
        double pitch = (double) rate / bestLag;
        if (baselinePitch <= 0) { baselinePitch = pitch; return; }
        double ratio = pitch / baselinePitch;
        if (ratio > 1.18 || ratio < 0.85) {
            pitchTrigger = true;
            baselinePitch = pitch;
        } else {
            baselinePitch = baselinePitch * 0.95 + pitch * 0.05;
        }
    }

    void stopMic() {
        micRunning = false;
        if (mic != null) {
            try { mic.stop(); } catch (Exception ignored) {}
            mic.release();
            mic = null;
        }
        mouthOpen = false;
    }

    // ================= Recording (internal, green BG only) =================
    InternalRecorder internalRecorder;
    Button recordButton;

    void toggleRecording() {
        if (recording) { stopRecording(); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions();
            toast("Microphone permission needed to record");
            return;
        }
        if (currentModel == null) { toast("Select a model first"); return; }
        startRecording();
    }

    void startRecording() {
        try {
            stopMic();  // recorder owns the mic; its PCM drives the mouth
            modelView.editing = false;
            DisplayMetrics dm = new DisplayMetrics();
            getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            String fileName = "OrangeCatPng-" + stamp + ".mp4";
            if (recordDirUri != null) {
                android.provider.DocumentsContract.createDocument(
                        getContentResolver(),
                        android.provider.DocumentsContract.buildDocumentUriUsingTree(
                                Uri.parse(recordDirUri),
                                android.provider.DocumentsContract.getTreeDocumentId(
                                        Uri.parse(recordDirUri))),
                        "video/mp4", fileName);
                // find created doc
                Uri tree = Uri.parse(recordDirUri);
                Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                        tree, android.provider.DocumentsContract.getTreeDocumentId(tree));
                try (Cursor c = getContentResolver().query(children,
                        new String[]{android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                        null, null, null)) {
                    if (c != null) while (c.moveToNext())
                        if (fileName.equals(c.getString(1)))
                            recordUri = android.provider.DocumentsContract
                                    .buildDocumentUriUsingTree(tree, c.getString(0));
                }
                if (recordUri == null) throw new Exception("folder not writable");
                recordPfd = getContentResolver().openFileDescriptor(recordUri, "w");
            } else {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
                v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                v.put(MediaStore.Video.Media.RELATIVE_PATH, DCIM_ROOT);
                v.put(MediaStore.Video.Media.IS_PENDING, 1);
                recordUri = getContentResolver().insert(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
                recordPfd = getContentResolver().openFileDescriptor(recordUri, "w");
            }
            float qScale = videoQuality == 0 ? 0.5f : videoQuality == 1 ? 0.75f : 1f;
            int recW = Math.round(dm.widthPixels * qScale);
            int recH = Math.round(dm.heightPixels * qScale);
            if (squareMode) {
                int side = Math.min(recW, recH);
                recW = side; recH = side;
            }
            recW &= ~1; recH &= ~1;
            // Decode every expression now so a mid-recording emote switch
            // never decodes a PNG on the recorder/UI thread.
            if (currentModel != null)
                for (Expression e : currentModel.expressions) ensureExprBitmaps(e);
            final int viewW = modelView.getWidth(), viewH = modelView.getHeight();
            internalRecorder = new InternalRecorder(recW, recH, videoQuality,
                    (canvas, w, h) -> {
                        if (squareMode || viewW <= 0 || viewH <= 0) {
                            modelView.drawScene(canvas, w, h, true);
                        } else {
                            // Scene coordinates are view-sized; scale the
                            // whole scene to the recording size so model
                            // position/size match the preview at any quality.
                            canvas.save();
                            canvas.scale((float) w / viewW, (float) h / viewH);
                            modelView.drawScene(canvas, viewW, viewH, true);
                            canvas.restore();
                        }
                    },
                    (rms, pcm, count) -> {
                        long now = System.currentTimeMillis();
                        currentRms = rms;
                        if (!muted && rms > sensitivity) {
                            mouthHoldUntil = now + 140; lastAudioMs = now;
                        }
                        // Autocorrelation is the heaviest audio work; run
                        // it at most ~8x/sec, not twice per PCM chunk.
                        if (autoPitchMode && rms > sensitivity * 0.6
                                && currentExpr == null
                                && now - lastPitchDetectMs >= 120) {
                            lastPitchDetectMs = now;
                            detectPitch(pcm, count, 44100);
                        }
                        boolean shouldOpen = now < mouthHoldUntil;
                        if (shouldOpen != mouthOpen) {
                            mouthOpen = shouldOpen;
                            ui.post(this::refreshModelState);
                        }
                    });
            internalRecorder.setPreferredDevice(preferredMic());
            recording = true;
            if (cameraOn && viewW > 0) startCameraCache(viewW, viewH);
            internalRecorder.start(recordPfd);
            startTimer();
            if (recordButton != null) recordButton.setText("\u25a0 Stop");
            playSound(R.raw.beep);
            toast("Recording started");
        } catch (Throwable e) {
            recording = false;
            stopCameraCache();
            resetTimerText();
            toast("Saving failed");
            cleanupRecording(false);
            startMic();
        }
    }

    void stopRecording() {
        if (!recording) { resetTimerText(); return; }
        recording = false;
        resetTimerText();
        boolean ok = internalRecorder != null && internalRecorder.stop();
        stopCameraCache();
        cachedCameraFrame = null;
        internalRecorder = null;
        cleanupRecording(ok);
        if (recordButton != null) recordButton.setText("\u25cf Record");
        startMic();
        toast(ok ? "Recording saved" : "Saving failed");
    }

    void cleanupRecording(boolean keep) {
        if (recordPfd != null) {
            try { recordPfd.close(); } catch (Exception ignored) {}
            recordPfd = null;
        }
        if (recordUri != null) {
            if (recordDirUri == null) {
                if (keep) {
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Video.Media.IS_PENDING, 0);
                    getContentResolver().update(recordUri, done, null, null);
                } else {
                    getContentResolver().delete(recordUri, null, null);
                }
            } else if (!keep) {
                try {
                    android.provider.DocumentsContract.deleteDocument(
                            getContentResolver(), recordUri);
                } catch (Exception ignored) {}
            }
            recordUri = null;
        }
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_REC_DIR && result == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {}
            recordDirUri = tree.toString();
            String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
            recordDirName = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
            if (recordDirName.isEmpty()) recordDirName = "Chosen folder";
            saveSettings();
            toast("Recording location: " + recordDirName);
            showSettings(0);
            return;
        }
        if (req == REQ_BG_PICK && result == RESULT_OK && data != null && data.getData() != null) {
            Uri src = data.getData();
            new Thread(() -> {
                try {
                    Bitmap bmp = loadBitmapFull(src);
                    String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                    String name = "bg-" + stamp + ".png";
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    v.put(MediaStore.Images.Media.RELATIVE_PATH, DCIM_ROOT + "/Backgrounds/");
                    v.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Images.Media.IS_PENDING, 0);
                    getContentResolver().update(uri, done, null, null);
                    ui.post(() -> { toast("Copied to DCIM folder"); showBgGallery(); });
                } catch (Exception e) {
                    ui.post(() -> toast("Add failed: " + e.getMessage()));
                }
            }).start();
        } else if (req == REQ_STILL && result == RESULT_OK && data != null && data.getData() != null) {
            try { getContentResolver().takePersistableUriPermission(data.getData(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            addStillFromPick(data.getData());
        } else if ((req == REQ_IMPORT_ZIP || req == REQ_RESTORE_ZIP)
                && result == RESULT_OK && data != null && data.getData() != null) {
            try { getContentResolver().takePersistableUriPermission(data.getData(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            confirmZip(req == REQ_RESTORE_ZIP, data.getData(), displayName(data.getData()));
        } else if (req == REQ_PICK && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            editorDirty = true;
            if (pickExpr < 0) {
                editorUris[pickSlot] = uri;
                editorBitmaps[pickSlot] = loadBitmap(uri);
                if (slotViews != null && editorBitmaps[pickSlot] != null)
                    slotViews[pickSlot].setImageBitmap(editorBitmaps[pickSlot]);
            } else if (pickExpr < editorExprs.size()) {
                EditorExpr ee = editorExprs.get(pickExpr);
                ee.uris[pickSlot] = uri;
                ee.bitmaps[pickSlot] = loadBitmap(uri);
                if (ee.views[pickSlot] != null && ee.bitmaps[pickSlot] != null)
                    ee.views[pickSlot].setImageBitmap(ee.bitmaps[pickSlot]);
            }
        }
    }

    @Override protected void onDestroy() {
        stopMic();
        if (recording) stopRecording();
        super.onDestroy();
    }


    // ================= Settings =================

    // Settings saved in DCIM app folder / Settings (survive updates)
    void writeSettingsToDcim() {
        StringBuilder sb = new StringBuilder();
        sb.append("sensitivity=").append(sensitivity).append("\n");
        sb.append("bgColor=").append(bgColor).append("\n");
        sb.append("customBgColor=").append(customBgColor).append("\n");
        sb.append("bgImageOn=").append(bgImageOn ? 1 : 0).append("\n");
        sb.append("bgImageName=").append(bgImageName == null ? "" : bgImageName).append("\n");
        sb.append("bgScale=").append(bgScale).append("\n");
        sb.append("bgOffX=").append(bgOffX).append("\n");
        sb.append("bgOffY=").append(bgOffY).append("\n");
        sb.append("animBlinking=").append(animBlinking ? 1 : 0).append("\n");
        sb.append("animBreathing=").append(animBreathing ? 1 : 0).append("\n");
        sb.append("animBounce=").append(animBounce ? 1 : 0).append("\n");
        sb.append("bounceAmount=").append(bounceAmount).append("\n");
        sb.append("bounceContinuous=").append(bounceContinuous ? 1 : 0).append("\n");
        sb.append("animFloat=").append(animFloat ? 1 : 0).append("\n");
        sb.append("floatAmount=").append(floatAmount).append("\n");
        sb.append("animPopping=").append(animPopping ? 1 : 0).append("\n");
        sb.append("poppingAmount=").append(poppingAmount).append("\n");
        sb.append("poppingContinuous=").append(poppingContinuous ? 1 : 0).append("\n");
        sb.append("autoPitchMode=").append(autoPitchMode ? 1 : 0).append("\n");
        sb.append("minEmoteSeconds=").append(minEmoteSeconds).append("\n");
        sb.append("silentSeconds=").append(silentSeconds).append("\n");
        sb.append("timerSeconds=").append(timerSeconds).append("\n");
        sb.append("hotkeyOpacity=").append(hotkeyOpacity).append("\n");
        sb.append("barX=").append(barX).append("\n");
        sb.append("barY=").append(barY).append("\n");
        sb.append("barScale=").append(barScale).append("\n");
        sb.append("hotkeyTimerMode=").append(hotkeyTimerMode ? 1 : 0).append("\n");
        sb.append("hotkeyTimerSeconds=").append(hotkeyTimerSeconds).append("\n");
        if (currentModel != null) for (Expression e : currentModel.expressions)
            sb.append("active|").append(currentModel.name).append("|").append(e.name)
              .append("=").append(e.active ? 1 : 0).append("\n");
        sb.append("videoQuality=").append(videoQuality).append("\n");
        sb.append("chosenMicKey=").append(chosenMicKey == null ? "" : chosenMicKey.replace("\n", " ")).append("\n");
        sb.append("chosenMicName=").append(chosenMicName == null ? "" : chosenMicName.replace("\n", " ")).append("\n");
        sb.append("modelChangeSeconds=").append(modelChangeSeconds).append("\n");
        sb.append("brightnessDragOn=").append(brightnessDragOn ? 1 : 0).append("\n");
        sb.append("lastModel=").append(currentModel == null ? "" : currentModel.name).append("\n");
        sb.append("lastScene=").append(prefs.getString("lastScene", "")).append("\n");
        sb.append("scenes=").append(prefs.getString("scenes", "").replace("\n", "\\n")).append("\n");
        writeDcimText(DCIM_ROOT + "/Settings/", "settings.txt", sb.toString());
    }
    void loadSettingsFromDcim() {
        String txt = readDcimText(DCIM_ROOT + "/Settings/", "settings.txt");
        if (txt == null) return;
        java.util.Map<String, String> kv = new java.util.HashMap<>();
        for (String line : txt.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) kv.put(line.substring(0, eq), line.substring(eq + 1));
        }
        try {
            if (kv.containsKey("sensitivity")) sensitivity = Float.parseFloat(kv.get("sensitivity"));
            if (kv.containsKey("bgColor")) bgColor = Integer.parseInt(kv.get("bgColor"));
            if (kv.containsKey("customBgColor")) customBgColor = Integer.parseInt(kv.get("customBgColor"));
            if (kv.containsKey("bgImageOn")) bgImageOn = "1".equals(kv.get("bgImageOn"));
            if (kv.containsKey("bgImageName")) bgImageName = kv.get("bgImageName").isEmpty() ? null : kv.get("bgImageName");
            if (kv.containsKey("bgScale")) bgScale = Float.parseFloat(kv.get("bgScale"));
            if (kv.containsKey("bgOffX")) bgOffX = Float.parseFloat(kv.get("bgOffX"));
            if (kv.containsKey("bgOffY")) bgOffY = Float.parseFloat(kv.get("bgOffY"));
            if (kv.containsKey("animBlinking")) animBlinking = "1".equals(kv.get("animBlinking"));
            if (kv.containsKey("animBreathing")) animBreathing = "1".equals(kv.get("animBreathing"));
            if (kv.containsKey("animBounce")) animBounce = "1".equals(kv.get("animBounce"));
            if (kv.containsKey("bounceAmount")) bounceAmount = Float.parseFloat(kv.get("bounceAmount"));
            if (kv.containsKey("bounceContinuous")) bounceContinuous = "1".equals(kv.get("bounceContinuous"));
            if (kv.containsKey("animFloat")) animFloat = "1".equals(kv.get("animFloat"));
            if (kv.containsKey("floatAmount")) floatAmount = Float.parseFloat(kv.get("floatAmount"));
            if (kv.containsKey("animPopping")) animPopping = "1".equals(kv.get("animPopping"));
            if (kv.containsKey("poppingAmount")) poppingAmount = Float.parseFloat(kv.get("poppingAmount"));
            if (kv.containsKey("poppingContinuous")) poppingContinuous = "1".equals(kv.get("poppingContinuous"));
            if (kv.containsKey("autoPitchMode")) autoPitchMode = "1".equals(kv.get("autoPitchMode"));
            if (kv.containsKey("minEmoteSeconds")) minEmoteSeconds = Integer.parseInt(kv.get("minEmoteSeconds"));
            if (kv.containsKey("silentSeconds")) silentSeconds = Integer.parseInt(kv.get("silentSeconds"));
            if (kv.containsKey("timerSeconds")) timerSeconds = Integer.parseInt(kv.get("timerSeconds"));
            if (kv.containsKey("hotkeyOpacity")) hotkeyOpacity = Float.parseFloat(kv.get("hotkeyOpacity"));
            if (kv.containsKey("barX")) barX = Float.parseFloat(kv.get("barX"));
            if (kv.containsKey("barY")) barY = Float.parseFloat(kv.get("barY"));
            if (kv.containsKey("barScale")) barScale = Float.parseFloat(kv.get("barScale"));
            if (kv.containsKey("hotkeyTimerMode")) hotkeyTimerMode = "1".equals(kv.get("hotkeyTimerMode"));
            if (kv.containsKey("hotkeyTimerSeconds")) hotkeyTimerSeconds = Integer.parseInt(kv.get("hotkeyTimerSeconds"));
            if (kv.containsKey("videoQuality")) videoQuality = Integer.parseInt(kv.get("videoQuality"));
            if (kv.containsKey("chosenMicKey")) chosenMicKey = kv.get("chosenMicKey").isEmpty() ? null : kv.get("chosenMicKey");
            if (kv.containsKey("chosenMicName")) chosenMicName = kv.get("chosenMicName").isEmpty() ? null : kv.get("chosenMicName");
            if (kv.containsKey("modelChangeSeconds")) modelChangeSeconds = Integer.parseInt(kv.get("modelChangeSeconds"));
            if (kv.containsKey("brightnessDragOn")) brightnessDragOn = "1".equals(kv.get("brightnessDragOn"));
            if (kv.containsKey("lastScene") && !kv.get("lastScene").isEmpty())
                prefs.edit().putString("lastScene", kv.get("lastScene")).apply();
            if (kv.containsKey("scenes") && !kv.get("scenes").isEmpty())
                prefs.edit().putString("scenes", kv.get("scenes").replace("\\n", "\n")).apply();
            loadBgBitmap();
        } catch (Exception ignored) {}
    }
    void loadHotkeys() {
        hotkeys.clear();
        String txt = prefs.getString("hotkeys", null);
        if (txt != null) for (String line : txt.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length >= 2) {
                Hotkey h = new Hotkey(); h.name = f[0]; h.emote = f[1];
                hotkeys.add(h);
            }
        }
        if (hotkeys.isEmpty())
            for (int i = 1; i <= 8; i++) {
                Hotkey h = new Hotkey();
                h.name = String.format(Locale.US, "%02d", i);
                h.emote = "";
                hotkeys.add(h);
            }
    }
    void saveHotkeys() {
        StringBuilder sb = new StringBuilder();
        for (Hotkey h : hotkeys)
            sb.append(h.name).append("\t").append(h.emote == null ? "" : h.emote).append("\n");
        prefs.edit().putString("hotkeys", sb.toString()).apply();
        // hotkey-emote links also saved with the model itself
        if (currentModel != null) {
            String text = sb.toString();
            new Thread(() -> writeDcimText(
                    DCIM_MODELS + "/" + currentModel.name + "/", "hotkeys.txt", text)).start();
        }
    }

    void loadSettings() {
        sensitivity = prefs.getFloat("sensitivity", 0.045f);
        bgColor = prefs.getInt("bgColor", Color.rgb(0, 255, 0));
        animBlinking = prefs.getBoolean("animBlinking", true);
        animBreathing = prefs.getBoolean("animBreathing", true);
        animBounce = prefs.getBoolean("animBounce", true);
        animFloat = prefs.getBoolean("animFloat", false);
        bounceAmount = prefs.getFloat("bounceAmount", 0.1f);
        floatAmount = prefs.getFloat("floatAmount", 0.1f);
        silentSeconds = prefs.getInt("silentSeconds", 10);
        autoPitchMode = prefs.getBoolean("autoPitchMode", true);
        minEmoteSeconds = prefs.getInt("minEmoteSeconds", 3);
        animPopping = prefs.getBoolean("animPopping", false);
        poppingAmount = prefs.getFloat("poppingAmount", 0.1f);
        customBgColor = prefs.getInt("customBgColor", Color.rgb(0, 255, 0));
        timerSeconds = prefs.getInt("timerSeconds", 10);
        bounceContinuous = prefs.getBoolean("bounceContinuous", false);
        poppingContinuous = prefs.getBoolean("poppingContinuous", false);
        hotkeyOpacity = prefs.getFloat("hotkeyOpacity", 0.20f);
        barX = prefs.getFloat("barX", 12); barY = prefs.getFloat("barY", 90);
        barScale = prefs.getFloat("barScale", 1f);
        hotkeyTimerMode = prefs.getBoolean("hotkeyTimerMode", true);
        hotkeyTimerSeconds = prefs.getInt("hotkeyTimerSeconds", 3);
        loadHotkeys();
        videoQuality = prefs.getInt("videoQuality", 2);
        modelChangeSeconds = prefs.getInt("modelChangeSeconds", 5);
        frontCamera = prefs.getBoolean("frontCamera", false);
        squareMode = prefs.getBoolean("squareMode", false);
        brightnessDragOn = prefs.getBoolean("brightnessDragOn", true);
        chosenMicKey = prefs.getString("chosenMicKey", null);
        chosenMicName = prefs.getString("chosenMicName", null);
        recordDirUri = prefs.getString("recordDirUri", null);
        recordDirName = prefs.getString("recordDirName", null);
        bgImageOn = prefs.getBoolean("bgImageOn", false);
        bgImageName = prefs.getString("bgImageName", null);
        bgScale = prefs.getFloat("bgScale", 1f);
        bgOffX = prefs.getFloat("bgOffX", 0f);
        bgOffY = prefs.getFloat("bgOffY", 0f);
        loadBgBitmap();
    }
    void saveSettings() {
        if (snapshotMode && modelView != null && modelView.getWidth() > 0) {
            prefs.edit()
                .putFloat("snapCx", modelView.cx / modelView.getWidth())
                .putFloat("snapCy", modelView.cy / modelView.getHeight())
                .putFloat("snapScaleX", modelView.scaleX)
                .putFloat("snapScaleY", modelView.scaleY)
                .putFloat("snapRotation", modelView.rotation)
                .putBoolean("snapSaved", true).apply();
        }
        new Thread(this::writeSettingsToDcim).start();
        prefs.edit().putFloat("sensitivity", sensitivity).putInt("bgColor", bgColor)
                .putBoolean("animBlinking", animBlinking)
                .putBoolean("animBreathing", animBreathing)
                .putBoolean("animBounce", animBounce)
                .putBoolean("animFloat", animFloat)
                .putFloat("bounceAmount", bounceAmount)
                .putFloat("floatAmount", floatAmount)
                .putInt("silentSeconds", silentSeconds)
                .putBoolean("autoPitchMode", autoPitchMode)
                .putInt("minEmoteSeconds", minEmoteSeconds)
                .putBoolean("animPopping", animPopping)
                .putFloat("poppingAmount", poppingAmount)
                .putInt("customBgColor", customBgColor)
                .putInt("timerSeconds", timerSeconds)
                .putBoolean("bounceContinuous", bounceContinuous)
                .putBoolean("poppingContinuous", poppingContinuous)
                .putFloat("hotkeyOpacity", hotkeyOpacity)
                .putFloat("barX", barX).putFloat("barY", barY)
                .putFloat("barScale", barScale)
                .putBoolean("hotkeyTimerMode", hotkeyTimerMode)
                .putInt("hotkeyTimerSeconds", hotkeyTimerSeconds)
                .putInt("videoQuality", videoQuality)
                .putInt("modelChangeSeconds", modelChangeSeconds)
                .putBoolean("frontCamera", frontCamera)
                .putString("chosenMicKey", chosenMicKey)
                .putString("chosenMicName", chosenMicName)
                .putString("recordDirUri", recordDirUri)
                .putString("recordDirName", recordDirName)
                .putBoolean("bgImageOn", bgImageOn)
                .putString("bgImageName", bgImageName)
                .putFloat("bgScale", bgScale)
                .putFloat("bgOffX", bgOffX)
                .putFloat("bgOffY", bgOffY)
                .putBoolean("brightnessDragOn", brightnessDragOn).apply();
    }

    void startAnimLoop() {
        if (animLoopRunning) return;  // one loop only; rebuilds used to stack loops
        animLoopRunning = true;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (modelView == null || !modelView.isAttachedToWindow()
                        || !"model".equals(screen)) { animLoopRunning = false; return; }
                tickExpressions();
                long nowMs = System.currentTimeMillis();
                if (mouthOpen && animBounce && bounceContinuous
                        && nowMs - bounceStartMs > 450) bounceStartMs = nowMs;
                if (mouthOpen && animPopping && poppingContinuous
                        && nowMs - popStartMs > 180) popStartMs = nowMs;
                boolean animating = animBreathing || animFloat
                        || (animBounce && nowMs - bounceStartMs < 450)
                        || (animPopping && nowMs - popStartMs < 180)
                        || modelView.editing;
                if (animating) modelView.invalidate();
                ui.postDelayed(this, 33);
            }
        }, 33);
    }

    LinearLayout settingRow(String name, String desc, boolean on,
                            android.widget.CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(PANEL);
        row.setPadding(dp(20), dp(16), dp(20), dp(16));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView n = new TextView(this);
        n.setText(name); n.setTextColor(Color.WHITE);
        n.setTypeface(Typeface.DEFAULT_BOLD); n.setTextSize(19);
        texts.addView(n);
        TextView dsc = new TextView(this);
        dsc.setText(desc); dsc.setTextColor(SOFT); dsc.setTextSize(14);
        texts.addView(dsc);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(8), dp(16), dp(8));
        row.setLayoutParams(lp);
        return row;
    }

    LinearLayout sliderRow(String name, float value,
                           java.util.function.Consumer<Float> onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundColor(PANEL);
        row.setPadding(dp(20), dp(16), dp(20), dp(16));
        TextView n = new TextView(this);
        n.setText(name); n.setTextColor(Color.WHITE);
        n.setTypeface(Typeface.DEFAULT_BOLD); n.setTextSize(19);
        row.addView(n);
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(Math.round(value * 100));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                onChange.accept(p / 100f); saveSettings();
                String base = name.replaceAll(":.*$", "");
                n.setText(base + ": " + Math.round(p) + "%");
            }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        row.addView(bar);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(8), dp(16), dp(8));
        row.setLayoutParams(lp);
        return row;
    }


    // ---- Background image gallery (DCIM app folder / Backgrounds) ----
    java.util.List<Uri> bgGalleryUris = new ArrayList<>();
    java.util.List<String> bgGalleryNames = new ArrayList<>();

    void loadBgGallery() {
        bgGalleryUris.clear(); bgGalleryNames.clear();
        try (Cursor c = getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME},
                MediaStore.Images.Media.RELATIVE_PATH + "=?",
                new String[]{DCIM_ROOT + "/Backgrounds/"}, null)) {
            if (c != null) while (c.moveToNext()) {
                bgGalleryUris.add(Uri.withAppendedPath(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(c.getLong(0))));
                bgGalleryNames.add(c.getString(1));
            }
        } catch (Exception ignored) {}
    }

    void loadBgBitmap() {
        bgBitmap = null;
        if (bgImageName == null) return;
        loadBgGallery();
        for (int i = 0; i < bgGalleryNames.size(); i++)
            if (bgImageName.equals(bgGalleryNames.get(i)))
                bgBitmap = loadBitmap(bgGalleryUris.get(i));
    }

    void showBgGallery() {
        loadBgGallery();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);
        root.addView(title("Background Images"));
        root.addView(bigButton("+ Add Image", v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_BG_PICK);
        }, true));
        GridView grid = new GridView(this);
        grid.setNumColumns(2);
        grid.setPadding(dp(16), dp(8), dp(16), dp(16));
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(12));
        grid.setAdapter(new BaseAdapter() {
            public int getCount() { return bgGalleryUris.size(); }
            public Object getItem(int i) { return bgGalleryUris.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View convert, ViewGroup parent) {
                LinearLayout cell = new LinearLayout(MainActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackgroundColor(PANEL);
                cell.setPadding(dp(8), dp(8), dp(8), dp(8));
                ImageView img = new ImageView(MainActivity.this);
                img.setImageBitmap(loadBitmap(bgGalleryUris.get(i)));
                img.setAdjustViewBounds(true);
                img.setMaxHeight(dp(160));
                img.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cell.addView(img);
                TextView name = new TextView(MainActivity.this);
                name.setText(bgGalleryNames.get(i));
                name.setGravity(Gravity.CENTER);
                name.setTextColor(Color.WHITE);
                cell.addView(name);
                return cell;
            }
        });
        grid.setOnItemClickListener((par, v, i, id) -> {
            bgImageName = bgGalleryNames.get(i);
            bgImageOn = true;
            bgScale = 1f; bgOffX = 0; bgOffY = 0;
            loadBgBitmap();
            saveSettings();
            toast("Background set: " + bgImageName);
            showModelMode(); showSettings(0);
        });
        grid.setOnItemLongClickListener((par, v, i, id) -> {
            new AlertDialog.Builder(this)
                    .setTitle("Delete image?")
                    .setMessage("Delete \"" + bgGalleryNames.get(i) +
                            "\" from the app and the DCIM folder?")
                    .setPositiveButton("Yes", (d, w) -> {
                        try { getContentResolver().delete(bgGalleryUris.get(i), null, null); }
                        catch (Exception ignored) {}
                        if (bgGalleryNames.get(i).equals(bgImageName)) {
                            bgImageName = null; bgBitmap = null; bgImageOn = false;
                            saveSettings();
                        }
                        showBgGallery();
                    })
                    .setNegativeButton("No", null)
                    .show();
            return true;
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(bigButton("Back", v -> { showModelMode(); showSettings(0); }));
        setContentView(root);
    }

    void showBgResize() {
        FrameLayout root = new FrameLayout(this);
        BgResizeView view = new BgResizeView(this);
        root.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP | Gravity.END;
        blp.setMargins(0, dp(12), dp(12), 0);
        bar.setLayoutParams(blp);
        bar.addView(smallButton("Done", v -> { saveSettings(); showModelMode(); showSettings(0); }));
        bar.addView(smallButton("Reset", v -> {
            bgScale = 1f; bgOffX = 0; bgOffY = 0; view.invalidate();
        }));
        root.addView(bar);
        TextView hint = new TextView(this);
        hint.setText("Pinch to resize, drag to move");
        hint.setTextColor(Color.WHITE);
        hint.setTypeface(Typeface.DEFAULT_BOLD);
        hint.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.addView(hint);
        setContentView(root);
    }

    class BgResizeView extends View {
        float lastX, lastY, lastDist;
        BgResizeView(Context ctx) { super(ctx); }
        @Override protected void onDraw(Canvas canvas) {
            canvas.drawColor(bgColor);
            drawBgImage(canvas, getWidth(), getHeight());
            Bitmap[] bmps = activeBitmaps();
            if (bmps != null && bmps[0] != null) {
                Bitmap b = bmps[0];
                float fit = Math.min(getWidth() * 0.9f / b.getWidth(),
                        getHeight() * 0.9f / b.getHeight());
                float dw = b.getWidth() * fit, dh = b.getHeight() * fit;
                Matrix m = new Matrix();
                m.postScale(fit, fit);
                m.postTranslate((getWidth() - dw) / 2, (getHeight() - dh) / 2);
                canvas.drawBitmap(b, m, new Paint(
                        Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            }
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getPointerCount() == 2) {
                float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
                float dist = (float) Math.hypot(dx, dy);
                if (e.getActionMasked() == MotionEvent.ACTION_MOVE && lastDist > 0) {
                    bgScale = Math.max(0.1f, Math.min(5f, bgScale * dist / lastDist));
                    invalidate();
                }
                lastDist = dist;
            } else if (e.getPointerCount() == 1) {
                if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    bgOffX += e.getX() - lastX;
                    bgOffY += e.getY() - lastY;
                    invalidate();
                }
                lastX = e.getX(); lastY = e.getY(); lastDist = 0;
            }
            return true;
        }
    }

    void drawBgImage(Canvas canvas, int w, int h) {
        if (!bgImageOn || bgBitmap == null) return;
        float fit = Math.max((float) w / bgBitmap.getWidth(),
                (float) h / bgBitmap.getHeight()) * bgScale;
        float dw = bgBitmap.getWidth() * fit, dh = bgBitmap.getHeight() * fit;
        Matrix m = new Matrix();
        m.postScale(fit, fit);
        m.postTranslate((w - dw) / 2 + bgOffX, (h - dh) / 2 + bgOffY);
        canvas.drawBitmap(bgBitmap, m, bgPaint);
    }


    void setExpression(Expression e) {
        if (currentExpr == e) return;
        currentExpr = e;
        lastExprSwitchMs = System.currentTimeMillis();
        if (modelView != null) { modelView.baseW = 0; modelView.invalidate(); }
    }

    // Auto: Active emotes join the mix (replacing MOZ-3 TR). While talking,
    // switch randomly among Main + Active every ~5s. After silentSeconds
    // with no audio, switch to the Silent Mode emote; talking returns to Main.
    void tickExpressions() {
        if (currentModel == null) return;
        // Single image stays until Cat manually selects a model again:
        // pitch/timer/silent auto-switching must not revert it.
        if (stillImageActive) { pitchTrigger = false; return; }
        long now = System.currentTimeMillis();
        // hotkey-triggered emote overwrites auto
        if (hotkeyExpr != null || hotkeyHeld) {
            if (!hotkeyHeld && hotkeyTimerMode && now > hotkeyUntil) {
                hotkeyExpr = null;
                setExpression(null);
                lastExprSwitchMs = now;
            }
            return;
        }
        Expression silent = null;
        java.util.List<Expression> mix = new ArrayList<>();
        for (Expression e : currentModel.expressions) {
            if (e.silent) silent = e;
            if (e.active && !e.silent) mix.add(e);
        }
        boolean quiet = lastAudioMs > 0 && now - lastAudioMs > silentSeconds * 1000L;
        if (quiet && silent != null) { setExpression(silent); return; }
        if (!quiet && currentExpr != null && currentExpr.silent) {
            setExpression(null); lastExprSwitchMs = now; return;
        }
        if (mix.isEmpty()) return;
        // emote showing: hold min..min+2 seconds, then back to Main
        if (currentExpr != null) {
            pitchTrigger = false;
            if (now > emoteHoldUntil) {
                setExpression(null);
                lastExprSwitchMs = now;
            }
            return;
        }
        // in Main: timer counts here only
        boolean talking = now - lastAudioMs < 2000;
        boolean trigger;
        if (autoPitchMode) {
            trigger = pitchTrigger && talking
                    && now - lastExprSwitchMs >= modelChangeSeconds * 1000L;
            if (trigger) pitchTrigger = false;
        } else {
            trigger = now - lastExprSwitchMs >= timerSeconds * 1000L;
        }
        if (trigger) {
            java.util.List<Expression> options = new ArrayList<>(mix);
            options.remove(lastAutoExpr);
            if (options.isEmpty()) options = mix;
            Expression pick = options.get(random.nextInt(options.size()));
            lastAutoExpr = pick;
            setExpression(pick);
            emoteHoldUntil = now + (minEmoteSeconds * 1000L)
                    + random.nextInt(2001);
            lastExprSwitchMs = now;
        }
    }

    void triggerHotkey(Hotkey h, boolean longPress) {
        if (stillImageActive) return; // manual model select exits still
        long now = System.currentTimeMillis();
        Expression target = null;
        if (h.emote != null && !h.emote.isEmpty() && !"Main".equals(h.emote)
                && currentModel != null)
            for (Expression e : currentModel.expressions)
                if (e.name.equals(h.emote)) target = e;
        if (target == null) {
            // Main hotkey: return to Main, reset all timers
            hotkeyExpr = null; hotkeyHeld = false;
            setExpression(null);
            lastExprSwitchMs = now;
            return;
        }
        if (!hotkeyTimerMode && hotkeyExpr == target) {
            hotkeyExpr = null;
            setExpression(null);
            lastExprSwitchMs = now;
            return;
        }
        if (hotkeyTimerMode && longPress && hotkeyExpr == target) {
            hotkeyHeld = !hotkeyHeld;
            if (!hotkeyHeld) hotkeyUntil = now + hotkeyTimerSeconds * 1000L;
            return;
        }
        hotkeyExpr = target;
        hotkeyHeld = hotkeyTimerMode && longPress;
        hotkeyUntil = now + hotkeyTimerSeconds * 1000L;
        setExpression(target);
    }

    int emoteSubTab;  // 0 Auto, 1 Hotkey
    void addEmotesSettings(LinearLayout root) {
        // browser-style tabs: active tab merges with panel below
        LinearLayout sub = new LinearLayout(this);
        sub.setOrientation(LinearLayout.HORIZONTAL);
        sub.setPadding(dp(16), dp(12), dp(16), 0);
        String[] names = {"Auto", "Hotkey"};
        for (int i = 0; i < 2; i++) {
            final int t = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTextColor(Color.WHITE);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            GradientDrawable g = new GradientDrawable();
            g.setColor(i == emoteSubTab ? PANEL : MUTED);
            g.setCornerRadii(new float[]{dp(18), dp(18), dp(18), dp(18), 0, 0, 0, 0});
            if (i == emoteSubTab) g.setStroke(dp(2), ORANGE);
            b.setBackground(g);
            b.setOnClickListener(v -> { emoteSubTab = t; showSettings(2); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1);
            lp.setMargins(dp(3), i == emoteSubTab ? 0 : dp(8), dp(3), 0);
            b.setLayoutParams(lp);
            sub.addView(b);
        }
        root.addView(sub);
        View tabLine = new View(this);
        tabLine.setBackgroundColor(PANEL);
        root.addView(tabLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));
        if (currentModel == null) {
            TextView t = new TextView(this);
            t.setText("Select a model first");
            t.setTextColor(SOFT);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(16), dp(24), dp(16), dp(24));
            root.addView(t);
            return;
        }
        if (emoteSubTab == 0) {
            exprHotkeyMode = false;
            LinearLayout modeRow = new LinearLayout(this);
            modeRow.setOrientation(LinearLayout.HORIZONTAL);
            modeRow.setPadding(dp(16), dp(8), dp(16), dp(8));
            String[] modes = {"Pitch", "Timer"};
            for (int i = 0; i < 2; i++) {
                final boolean pitchMode = i == 0;
                Button b = new Button(this);
                b.setText(modes[i]);
                b.setAllCaps(false);
                styleButton(b, autoPitchMode == pitchMode);
                b.setOnClickListener(v -> {
                    autoPitchMode = pitchMode; saveSettings(); showSettings(2);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1);
                lp.setMargins(dp(6), 0, dp(6), 0);
                b.setLayoutParams(lp);
                modeRow.addView(b);
            }
            root.addView(modeRow);
            if (!autoPitchMode) {
                LinearLayout timerRow = new LinearLayout(this);
                timerRow.setOrientation(LinearLayout.HORIZONTAL);
                timerRow.setGravity(Gravity.CENTER_VERTICAL);
                timerRow.setBackgroundColor(PANEL);
                timerRow.setPadding(dp(20), dp(16), dp(20), dp(16));
                TextView tl = new TextView(this);
                tl.setText("Hold base for (seconds)");
                tl.setTextColor(Color.WHITE);
                tl.setTypeface(Typeface.DEFAULT_BOLD);
                tl.setTextSize(17);
                timerRow.addView(tl, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                EditText timerField = new EditText(this);
                timerField.setInputType(InputType.TYPE_CLASS_NUMBER);
                timerField.setText(String.valueOf(timerSeconds));
                timerField.setTextColor(Color.WHITE);
                timerField.setGravity(Gravity.CENTER);
                timerField.addTextChangedListener(new android.text.TextWatcher() {
                    public void afterTextChanged(android.text.Editable e) {
                        try {
                            timerSeconds = Math.max(1, Integer.parseInt(e.toString()));
                            saveSettings();
                        } catch (Exception ignored) {}
                    }
                    public void beforeTextChanged(CharSequence a, int b, int c, int d) {}
                    public void onTextChanged(CharSequence a, int b, int c, int d) {}
                });
                timerRow.addView(timerField, new LinearLayout.LayoutParams(dp(90),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                trlp.setMargins(dp(16), dp(8), dp(16), dp(8));
                timerRow.setLayoutParams(trlp);
                root.addView(timerRow);
            }
            if (autoPitchMode)
                root.addView(sliderRow("Model Change speed (seconds): " + modelChangeSeconds,
                        modelChangeSeconds / 30f,
                        v -> modelChangeSeconds = Math.max(1, Math.round(v * 30))));
            root.addView(sliderRow("Minimum emote duration (seconds): " + minEmoteSeconds,
                    minEmoteSeconds / 15f,
                    v -> minEmoteSeconds = Math.max(1, Math.round(v * 15))));
            root.addView(sliderRow("Silent after (seconds): " + silentSeconds,
                    silentSeconds / 60f,
                    v -> silentSeconds = Math.max(1, Math.round(v * 60))));
            readEmoteMeta(currentModel);
            if (currentModel.expressions.isEmpty()) {
                TextView t = new TextView(this);
                t.setText("No emotes yet \u2014 add them in Model Set Up");
                t.setTextColor(SOFT);
                t.setGravity(Gravity.CENTER);
                t.setPadding(dp(16), dp(24), dp(16), dp(24));
                root.addView(t);
            }
            if (!currentModel.expressions.isEmpty()) {
                LinearLayout hdr = new LinearLayout(this);
                hdr.setOrientation(LinearLayout.HORIZONTAL);
                hdr.setGravity(Gravity.CENTER_VERTICAL);
                hdr.setPadding(dp(24), dp(16), dp(24), dp(2));
                TextView spacer = new TextView(this);
                hdr.addView(spacer, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView sa = new TextView(this);
                sa.setText("Set Active");
                sa.setTextColor(Color.WHITE);
                sa.setTypeface(Typeface.DEFAULT_BOLD);
                sa.setTextSize(17);
                hdr.addView(sa);
                root.addView(hdr);
                TextView expl = new TextView(this);
                expl.setText("Active emotes join the auto-switch mix");
                expl.setTextColor(SOFT);
                expl.setTextSize(13);
                expl.setGravity(Gravity.END);
                expl.setPadding(dp(24), 0, dp(24), dp(6));
                root.addView(expl);
            }
            for (Expression e : currentModel.expressions) {
                root.addView(settingRow(e.name,
                        e.silent ? "Silent Mode" : "",
                        e.active, (b, c) -> {
                            e.active = c;
                            writeEmoteMeta(currentModel);
                        }));
            }
        } else {
            addHotkeySettings(root);
        }
    }


    class AudioBarView extends View {
        float displayLevel;
        AudioBarView(Context ctx) { super(ctx); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(PANEL);
            canvas.drawRoundRect(new RectF(0, 0, w, h), dp(10), dp(10), p);
            float target = (float) Math.min(1.0, currentRms / 0.15);
            if (target > displayLevel) displayLevel = target;
            else displayLevel = Math.max(target, displayLevel - 0.012f);
            float level = displayLevel;
            p.setColor(currentRms > sensitivity ? ORANGE : MUTED);
            if (level > 0)
                canvas.drawRoundRect(new RectF(0, 0, w * level, h), dp(10), dp(10), p);
            float tx = w * Math.min(1f, sensitivity / 0.15f);
            p.setColor(Color.WHITE);
            p.setStrokeWidth(dp(3));
            canvas.drawLine(tx, 0, tx, h, p);
            if (isAttachedToWindow()) postInvalidateDelayed(80);
        }
    }

    void showColorWheel() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));
        final float[] hsv = new float[3];
        Color.colorToHSV(customBgColor, hsv);
        ColorWheelView wheel = new ColorWheelView(this, hsv);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(dp(300), dp(300));
        wlp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(wheel, wlp);
        TextView bl = new TextView(this);
        bl.setText("Brightness");
        bl.setTextColor(Color.WHITE);
        bl.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(bl);
        SeekBar bright = new SeekBar(this);
        bright.setMax(100);
        bright.setProgress(Math.round(hsv[2] * 100));
        bright.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int pr, boolean u) {
                hsv[2] = pr / 100f; wheel.invalidate();
            }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        root.addView(bright);
        EditText hex = new EditText(this);
        hex.setHint("#RRGGBB");
        hex.setText(String.format("#%06X", 0xFFFFFF & Color.HSVToColor(hsv)));
        hex.setTextColor(Color.WHITE);
        hex.setHintTextColor(Color.GRAY);
        root.addView(hex);
        AlertDialog dialog = new AlertDialog.Builder(this).setView(root)
                .setPositiveButton("Pick", (d, w) -> {
                    try {
                        String hx = hex.getText().toString().trim();
                        if (!hx.startsWith("#")) hx = "#" + hx;
                        customBgColor = Color.parseColor(hx);
                    } catch (Exception e) {
                        customBgColor = Color.HSVToColor(hsv);
                    }
                    bgColor = customBgColor;
                    saveSettings();
                    showSettings(0);
                })
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                })
                .create();
        dialog.show();
    }

    class ColorWheelView extends View {
        final float[] hsv;
        ColorWheelView(Context ctx, float[] hsv) { super(ctx); this.hsv = hsv; }
        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - dp(6);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int deg = 0; deg < 360; deg += 2) {
                for (float sat = 0.15f; sat <= 1.01f; sat += 0.15f) {
                    p.setColor(Color.HSVToColor(new float[]{deg, sat, hsv[2]}));
                    float rad = (float) Math.toRadians(deg);
                    canvas.drawCircle(cx + r * sat * (float) Math.cos(rad),
                            cy + r * sat * (float) Math.sin(rad), r * 0.09f, p);
                }
            }
            float rad = (float) Math.toRadians(hsv[0]);
            float mx = cx + r * hsv[1] * (float) Math.cos(rad);
            float my = cy + r * hsv[1] * (float) Math.sin(rad);
            p.setColor(Color.WHITE);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(3));
            canvas.drawCircle(mx, my, dp(12), p);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - dp(6);
            float dx = e.getX() - cx, dy = e.getY() - cy;
            hsv[0] = (float) ((Math.toDegrees(Math.atan2(dy, dx)) + 360) % 360);
            hsv[1] = Math.min(1f, (float) Math.hypot(dx, dy) / r);
            invalidate();
            return true;
        }
    }

    // ---- Scene presets ----
    java.util.List<String[]> loadScenes() {
        java.util.List<String[]> out = new ArrayList<>();
        String txt = prefs.getString("scenes", "");
        for (String line : txt.split("\n"))
            if (!line.trim().isEmpty()) out.add(line.split("\t", -1));
        return out;
    }
    void saveScenes(java.util.List<String[]> scenes) {
        StringBuilder sb = new StringBuilder();
        for (String[] sc : scenes) sb.append(String.join("\t", sc)).append("\n");
        prefs.edit().putString("scenes", sb.toString()).apply();
    }
    String[] captureScene(String name) {
        float cx = 0.5f, cy = 0.5f, sx = 1, sy = 1, rot = 0;
        if (modelView != null && modelView.getWidth() > 0) {
            cx = modelView.cx / modelView.getWidth();
            cy = modelView.cy / modelView.getHeight();
            sx = modelView.scaleX; sy = modelView.scaleY; rot = modelView.rotation;
        }
        return new String[]{name,
                currentModel == null ? "" : currentModel.name,
                String.valueOf(bgColor), String.valueOf(customBgColor),
                bgImageOn ? "1" : "0", bgImageName == null ? "" : bgImageName,
                String.valueOf(bgScale), String.valueOf(bgOffX), String.valueOf(bgOffY),
                String.valueOf(sensitivity),
                animBlinking ? "1" : "0", animBreathing ? "1" : "0",
                animBounce ? "1" : "0", String.valueOf(bounceAmount),
                animFloat ? "1" : "0", String.valueOf(floatAmount),
                animPopping ? "1" : "0", String.valueOf(poppingAmount),
                String.valueOf(cx), String.valueOf(cy),
                String.valueOf(sx), String.valueOf(sy), String.valueOf(rot)};
    }
    void applyScene(String[] sc) {
        try {
            if (!sc[1].isEmpty() && models.containsKey(sc[1]))
                selectModel(models.get(sc[1]));
            bgColor = Integer.parseInt(sc[2]);
            customBgColor = Integer.parseInt(sc[3]);
            bgImageOn = "1".equals(sc[4]);
            bgImageName = sc[5].isEmpty() ? null : sc[5];
            bgScale = Float.parseFloat(sc[6]);
            bgOffX = Float.parseFloat(sc[7]);
            bgOffY = Float.parseFloat(sc[8]);
            sensitivity = Float.parseFloat(sc[9]);
            animBlinking = "1".equals(sc[10]);
            animBreathing = "1".equals(sc[11]);
            animBounce = "1".equals(sc[12]);
            bounceAmount = Float.parseFloat(sc[13]);
            animFloat = "1".equals(sc[14]);
            floatAmount = Float.parseFloat(sc[15]);
            animPopping = "1".equals(sc[16]);
            poppingAmount = Float.parseFloat(sc[17]);
            loadBgBitmap();
            saveSettings();
            prefs.edit().putString("lastScene", sc[0]).apply();
            if (modelView != null) {
                modelView.post(() -> {
                    modelView.cx = Float.parseFloat(sc[18]) * modelView.getWidth();
                    modelView.cy = Float.parseFloat(sc[19]) * modelView.getHeight();
                    modelView.scaleX = Float.parseFloat(sc[20]);
                    modelView.scaleY = Float.parseFloat(sc[21]);
                    modelView.rotation = Float.parseFloat(sc[22]);
                    modelView.invalidate();
                });
            }
        } catch (Exception ignored) {}
    }
    void addSceneSettings(LinearLayout root) {
        java.util.List<String[]> scenes = loadScenes();
        root.addView(bigButton("Save Current Scene as Preset", v -> {
            EditText field = new EditText(this);
            field.setHint("Preset name");
            int n = scenes.size() + 1;
            field.setText("Scene " + n);
            new AlertDialog.Builder(this).setTitle("Save Scene Preset")
                    .setView(field)
                    .setPositiveButton("Save", (d, w) -> {
                        String name = field.getText().toString().trim();
                        if (name.isEmpty()) name = "Scene " + (scenes.size() + 1);
                        scenes.add(captureScene(name));
                        saveScenes(scenes);
                        prefs.edit().putString("lastScene", name).apply();
                        showSettings(3);
                    })
                    .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                }).show();
        }, true));
        for (int i = 0; i < scenes.size(); i++) {
            final int idx = i;
            String[] sc = scenes.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(PANEL);
            row.setPadding(dp(16), dp(12), dp(16), dp(12));
            TextView name = new TextView(this);
            name.setText(sc[0]);
            name.setTextColor(Color.WHITE);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextSize(18);
            name.setOnClickListener(v -> { applyScene(sc); toast("Scene: " + sc[0]); });
            row.addView(name, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(smallButton("↑", v -> {
                if (idx > 0) {
                    java.util.Collections.swap(scenes, idx, idx - 1);
                    saveScenes(scenes); showSettings(3);
                }
            }));
            row.addView(smallButton("↓", v -> {
                if (idx < scenes.size() - 1) {
                    java.util.Collections.swap(scenes, idx, idx + 1);
                    saveScenes(scenes); showSettings(3);
                }
            }));
            row.addView(smallButton("Rename", v -> {
                EditText field = new EditText(this);
                field.setText(sc[0]);
                new AlertDialog.Builder(this).setTitle("Rename Preset")
                        .setView(field)
                        .setPositiveButton("Save", (d, w) -> {
                            sc[0] = field.getText().toString().trim();
                            saveScenes(scenes); showSettings(3);
                        })
                        .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                }).show();
            }));
            row.addView(smallButton("Delete", v -> {
                scenes.remove(idx);
                saveScenes(scenes); showSettings(3);
            }));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(16), dp(8), dp(16), dp(8));
            row.setLayoutParams(lp);
            root.addView(row);
        }
    }


    void addHotkeySettings(LinearLayout root) {
        root.addView(bigButton(repositionMode ? "Done Repositioning" : "Reposition Hotkey Bar",
                v -> {
                    repositionMode = !repositionMode;
                    if (settingsDialog != null) settingsDialog.dismiss();
                    showModelMode();
                    toast(repositionMode
                            ? "Drag bar to move, pinch to resize. Settings > Emotes > Hotkey to finish"
                            : "Hotkey bar position saved");
                    saveSettings();
                }, true));
        root.addView(sliderRow("Hotkey Opacity: " + Math.round(hotkeyOpacity * 100) + "%",
                hotkeyOpacity, v -> {
                    float stepped = Math.round(v * 10) / 10f;
                    hotkeyOpacity = Math.max(0.01f, stepped);
                }));
        LinearLayout trigRow = new LinearLayout(this);
        trigRow.setOrientation(LinearLayout.HORIZONTAL);
        trigRow.setPadding(dp(16), dp(8), dp(16), dp(8));
        String[] trig = {"Timer", "Click to change"};
        for (int i = 0; i < 2; i++) {
            final boolean timer = i == 0;
            Button b = new Button(this);
            b.setText(trig[i]);
            b.setAllCaps(false);
            styleButton(b, hotkeyTimerMode == timer);
            b.setOnClickListener(v -> {
                hotkeyTimerMode = timer; saveSettings(); showSettings(2);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1);
            lp.setMargins(dp(6), 0, dp(6), 0);
            b.setLayoutParams(lp);
            trigRow.addView(b);
        }
        root.addView(trigRow);
        if (hotkeyTimerMode) {
            LinearLayout tRow = new LinearLayout(this);
            tRow.setOrientation(LinearLayout.HORIZONTAL);
            tRow.setGravity(Gravity.CENTER_VERTICAL);
            tRow.setBackgroundColor(PANEL);
            tRow.setPadding(dp(20), dp(16), dp(20), dp(16));
            TextView tl = new TextView(this);
            tl.setText("Hotkey emote seconds");
            tl.setTextColor(Color.WHITE);
            tl.setTypeface(Typeface.DEFAULT_BOLD);
            tl.setTextSize(17);
            tRow.addView(tl, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            EditText field = new EditText(this);
            field.setInputType(InputType.TYPE_CLASS_NUMBER);
            field.setText(String.valueOf(hotkeyTimerSeconds));
            field.setTextColor(Color.WHITE);
            field.setGravity(Gravity.CENTER);
            field.addTextChangedListener(new android.text.TextWatcher() {
                public void afterTextChanged(android.text.Editable e) {
                    try {
                        hotkeyTimerSeconds = Math.max(1, Integer.parseInt(e.toString()));
                        saveSettings();
                    } catch (Exception ignored) {}
                }
                public void beforeTextChanged(CharSequence a, int b, int c, int d) {}
                public void onTextChanged(CharSequence a, int b, int c, int d) {}
            });
            tRow.addView(field, new LinearLayout.LayoutParams(dp(90),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(16), dp(8), dp(16), dp(8));
            tRow.setLayoutParams(lp);
            root.addView(tRow);
        }
        for (Hotkey h : hotkeys) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(PANEL);
            row.setPadding(dp(16), dp(12), dp(16), dp(12));
            TextView name = new TextView(this);
            name.setText(h.name + "  →  " + (h.emote == null || h.emote.isEmpty()
                    ? "(none)" : h.emote));
            name.setTextColor(Color.WHITE);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextSize(17);
            name.setOnClickListener(v -> pickHotkeyEmote(h));
            row.addView(name, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(smallButton("Set Emote", v -> pickHotkeyEmote(h)));
            row.addView(smallButton("Rename", v -> {
                EditText field = new EditText(this);
                field.setText(h.name);
                new AlertDialog.Builder(this).setTitle("Rename Hotkey")
                        .setView(field)
                        .setPositiveButton("Save", (d, w) -> {
                            h.name = field.getText().toString().trim();
                            saveHotkeys(); showSettings(2);
                        })
                        .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                }).show();
            }));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(16), dp(8), dp(16), dp(8));
            row.setLayoutParams(lp);
            root.addView(row);
        }
        root.addView(bigButton("+ Add Hotkey", v -> {
            Hotkey h = new Hotkey();
            h.name = String.format(Locale.US, "%02d", hotkeys.size() + 1);
            h.emote = "";
            hotkeys.add(h);
            saveHotkeys();
            showSettings(2);
        }));
    }

    void pickHotkeyEmote(Hotkey h) {
        java.util.List<String> options = new ArrayList<>();
        options.add("Main");
        if (currentModel != null)
            for (Expression e : currentModel.expressions) options.add(e.name);
        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setPadding(dp(12), dp(12), dp(12), dp(12));
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(10));
        grid.setBackgroundColor(NAVY);
        grid.setAdapter(new BaseAdapter() {
            public int getCount() { return options.size(); }
            public Object getItem(int i) { return options.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View convert, ViewGroup parent) {
                String name = options.get(i);
                LinearLayout cell = new LinearLayout(MainActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackgroundColor(PANEL);
                cell.setPadding(dp(6), dp(6), dp(6), dp(6));
                ImageView img = new ImageView(MainActivity.this);
                img.setAdjustViewBounds(true);
                img.setMaxHeight(dp(110));
                img.setScaleType(ImageView.ScaleType.FIT_CENTER);
                Bitmap bmp = null;
                if (currentModel != null) {
                    ensureBitmaps(currentModel);
                    if ("Main".equals(name)) {
                        for (int k = 0; k < 4 && bmp == null; k++) {
                            bmp = currentModel.bitmaps[k];
                            if (bmp == null && currentModel.stateUris[k] != null)
                                bmp = loadBitmap(currentModel.stateUris[k]);
                        }
                    } else for (Expression e : currentModel.expressions)
                        if (e.name.equals(name))
                            for (int k = 0; k < 4 && bmp == null; k++) {
                                bmp = e.bitmaps[k];
                                if (bmp == null && e.stateUris[k] != null)
                                    bmp = loadBitmap(e.stateUris[k]);
                            }
                }
                img.setImageBitmap(bmp);
                cell.addView(img);
                TextView t = new TextView(MainActivity.this);
                t.setText(name);
                t.setGravity(Gravity.CENTER);
                t.setTextColor(Color.WHITE);
                t.setTypeface(Typeface.DEFAULT_BOLD);
                cell.addView(t);
                return cell;
            }
        });
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Set emote for hotkey " + h.name)
                .setView(grid)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Add Still Image", (d, w) -> {
                    Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    it.setType("image/*"); it.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(it, REQ_STILL);
                })
                .create();
        grid.setOnItemClickListener((p, v, i, id) -> {
            h.emote = options.get(i);
            saveHotkeys();
            dlg.dismiss();
            showSettings(2);
        });
        dlg.show();
    }

    void showSettings(int tab) {
        settingsTab = tab;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(NAVY);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);
        root.addView(title("Settings"));
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(16), dp(8), dp(16), dp(8));
        String[] names = snapshotMode ? new String[]{"General", "Animation", "Emotes"} : new String[]{"General", "Animation", "Emotes", "Scene"};
        if (snapshotMode && tab > 2) tab = 0;
        for (int i = 0; i < names.length; i++) {
            final int t = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            styleButton(b, i == tab);
            b.setOnClickListener(v -> showSettings(t));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(60), 1);
            lp.setMargins(dp(6), 0, dp(6), 0);
            b.setLayoutParams(lp);
            tabs.addView(b);
        }
        root.addView(tabs);
        if (tab == 0) {
            // sensitivity: slider 0 = least sensitive, 1 = most
            root.addView(sliderRow("Audio Sensitivity",
                    1f - Math.min(1f, sensitivity / 0.15f),
                    v -> sensitivity = 0.15f * (1f - v) + 0.005f));
            AudioBarView audioBar = new AudioBarView(this);
            LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
            ablp.setMargins(dp(16), dp(4), dp(16), dp(8));
            audioBar.setLayoutParams(ablp);
            root.addView(audioBar);
            TextView bgLabel = new TextView(this);
            bgLabel.setText("Background Colour");
            bgLabel.setTextColor(ORANGE);
            bgLabel.setTypeface(Typeface.DEFAULT_BOLD);
            bgLabel.setTextSize(19);
            bgLabel.setPadding(dp(32), dp(20), dp(32), dp(8));
            root.addView(bgLabel);
            int[] colors = {Color.rgb(0,255,0), Color.rgb(0,0,255),
                    Color.rgb(255,0,255), Color.BLACK, Color.WHITE, NAVY};
            String[] cnames = {"Green", "Blue", "Magenta", "Black", "White", "Navy"};
            LinearLayout crow = new LinearLayout(this);
            crow.setOrientation(LinearLayout.HORIZONTAL);
            crow.setPadding(dp(16), dp(4), dp(16), dp(4));
            for (int i = 0; i < colors.length; i++) {
                final int c = colors[i];
                Button b = new Button(this);
                b.setText(cnames[i]);
                b.setAllCaps(false);
                b.setTextSize(12);
                GradientDrawable g = new GradientDrawable();
                g.setColor(c);
                g.setCornerRadius(dp(16));
                g.setStroke(dp(3), bgColor == c ? ORANGE : BORDER_COLOR);
                b.setBackground(g);
                b.setTextColor(c == Color.WHITE ? Color.BLACK : Color.WHITE);
                b.setOnClickListener(v -> { bgColor = c; saveSettings(); showSettings(0); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1);
                lp.setMargins(dp(4), 0, dp(4), 0);
                b.setLayoutParams(lp);
                crow.addView(b);
            }
            Button custom = new Button(this);
            custom.setText("Custom");
            custom.setAllCaps(false);
            custom.setTextSize(12);
            GradientDrawable cg = new GradientDrawable();
            cg.setColor(customBgColor);
            cg.setCornerRadius(dp(16));
            cg.setStroke(dp(3), bgColor == customBgColor ? ORANGE : BORDER_COLOR);
            custom.setBackground(cg);
            custom.setTextColor(Color.WHITE);
            custom.setOnClickListener(v -> showColorWheel());
            LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, dp(56), 1);
            clp2.setMargins(dp(4), 0, dp(4), 0);
            custom.setLayoutParams(clp2);
            crow.addView(custom);
            root.addView(crow);
            TextView vqLabel = new TextView(this);
            vqLabel.setText("Video Quality");
            vqLabel.setTextColor(Color.WHITE);
            vqLabel.setTypeface(Typeface.DEFAULT_BOLD);
            vqLabel.setTextSize(17);
            vqLabel.setPadding(dp(24), dp(16), dp(24), dp(4));
            root.addView(vqLabel);
            LinearLayout vqRow = new LinearLayout(this);
            vqRow.setOrientation(LinearLayout.HORIZONTAL);
            vqRow.setPadding(dp(16), dp(4), dp(16), dp(8));
            String[] vqNames = {"Low", "Medium", "High"};
            for (int i = 0; i < 3; i++) {
                final int q = i;
                Button qb = new Button(this);
                qb.setText(vqNames[i]);
                qb.setAllCaps(false);
                styleButton(qb, videoQuality == q);
                qb.setOnClickListener(v -> {
                    videoQuality = q; saveSettings(); showSettings(0);
                });
                LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(0, dp(56), 1);
                qlp.setMargins(dp(6), 0, dp(6), 0);
                qb.setLayoutParams(qlp);
                vqRow.addView(qb);
            }
            root.addView(vqRow);
            root.addView(bigButton("Reset Model Position", v ->
                new AlertDialog.Builder(this)
                        .setTitle("Reset model position?")
                        .setMessage("Reset the model to centre, default size and rotation?")
                        .setPositiveButton("Yes", (d, w) -> {
                            if (modelView != null) {
                                modelView.cx = -1;
                                modelView.scaleX = modelView.scaleY = 1;
                                modelView.rotation = 0;
                                modelView.baseW = 0;
                                modelView.invalidate();
                            }
                        })
                        .setNegativeButton("No", null).show()));
            root.addView(settingRow("Background Image", "Image layer over flat colour",
                    bgImageOn, (b, c) -> { bgImageOn = c; saveSettings(); }));
            root.addView(bigButton("Choose Background Image", v -> {
                if (settingsDialog != null) settingsDialog.dismiss();
                showBgGallery();
            }));
            if (bgBitmap != null)
                root.addView(bigButton("Resize Background", v -> {
                if (settingsDialog != null) settingsDialog.dismiss();
                showBgResize();
            }));
            root.addView(bigButton("Camera: " + (chosenCameraId != null ? chosenCameraId
                    : (frontCamera ? "Front" : "Back (default)")), v -> {
                try {
                    android.hardware.camera2.CameraManager cm =
                        (android.hardware.camera2.CameraManager) getSystemService(CAMERA_SERVICE);
                    String[] ids = cm.getCameraIdList();
                    String[] labels = new String[ids.length];
                    for (int i = 0; i < ids.length; i++) {
                        Integer f = cm.getCameraCharacteristics(ids[i]).get(
                            android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                        labels[i] = "Camera " + ids[i] + (f != null && f == 0 ? " (Front)"
                            : f != null && f == 1 ? " (Back)" : " (External/Webcam)");
                    }
                    new AlertDialog.Builder(this).setTitle("Choose Camera")
                        .setItems(labels, (d, w) -> {
                            chosenCameraId = ids[w]; saveSettings();
                            if (cameraOn) { stopCamera(); startCamera(); }
                            showSettings(settingsTab);
                        }).show();
                } catch (Exception e) { toast("No cameras found"); }
            }));
            root.addView(settingRow("Brightness",
                    "Drag up/down on camera to adjust exposure",
                    brightnessDragOn, (b, c) -> {
                        brightnessDragOn = c;
                        if (!c) exposureCompensation = 0;
                        saveSettings();
                        applyCameraControls(false);
                    }));
            root.addView(bigButton("Mic: " + micSettingLabel(), v -> {
                java.util.List<AudioDeviceInfo> devs = micDevices();
                String[] labels = new String[devs.size() + 1];
                labels[0] = "Auto (USB > Device > Bluetooth)"
                        + (chosenMicKey == null ? "  \u2713" : "");
                for (int i = 0; i < devs.size(); i++)
                    labels[i + 1] = micLabel(devs.get(i))
                            + (micKey(devs.get(i)).equals(chosenMicKey) ? "  \u2713" : "");
                new AlertDialog.Builder(this).setTitle("Choose Mic")
                    .setItems(labels, (d, w) -> {
                        if (w == 0) { chosenMicKey = null; chosenMicName = null; }
                        else {
                            chosenMicKey = micKey(devs.get(w - 1));
                            chosenMicName = micLabel(devs.get(w - 1));
                        }
                        saveSettings();
                        if (micRunning && !recording) startMic();
                        toast("Mic: " + micSettingLabel());
                        showSettings(settingsTab);
                    }).show();
            }));
            root.addView(bigButton("Recording Location: " + (recordDirName == null
                    ? "DCIM/Orange Cat PNGtuber" : recordDirName), v -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                startActivityForResult(intent, REQ_REC_DIR);
            }));
            if (recordDirUri != null)
                root.addView(bigButton("Reset Recording Location to Default", v -> {
                    recordDirUri = null; recordDirName = null;
                    saveSettings(); showSettings(0);
                }));
            TextView bkLabel = new TextView(this);
            bkLabel.setText("Backup / Restore");
            bkLabel.setTextColor(ORANGE);
            bkLabel.setTypeface(Typeface.DEFAULT_BOLD);
            bkLabel.setTextSize(19);
            bkLabel.setPadding(dp(32), dp(20), dp(32), dp(8));
            root.addView(bkLabel);
            TextView bkNote = new TextView(this);
            bkNote.setText("Single zip in Documents/Orange Cat Back Ups. "
                    + "Model exports import into Orange Cat Broadcaster too.");
            bkNote.setTextColor(Color.WHITE);
            bkNote.setTextSize(14);
            bkNote.setPadding(dp(32), 0, dp(32), dp(8));
            root.addView(bkNote);
            root.addView(bigButton("Backup Now", v -> backupNow()));
            root.addView(bigButton("Restore from Backup", v -> restorePick()));
        } else if (tab == 3) {
            addSceneSettings(root);
        } else if (tab == 2) {
            addEmotesSettings(root);
        } else {
            root.addView(settingRow("Blinking", "Auto Blinking",
                    animBlinking, (b, c) -> { animBlinking = c; saveSettings(); }));
            root.addView(settingRow("Breathing", "Breathing animation",
                    animBreathing, (b, c) -> { animBreathing = c; saveSettings(); }));
            root.addView(settingRow("Bounce", "Bounce when talking",
                    animBounce, (b, c) -> { animBounce = c; saveSettings(); showSettings(1); }));
            root.addView(sliderRow("Bounce Amount", bounceAmount,
                    v -> bounceAmount = v));
            if (animBounce)
                root.addView(settingRow("Bounce Continuous", "Keeps bouncing while talking",
                        bounceContinuous, (b, c) -> { bounceContinuous = c; saveSettings(); }));
            root.addView(settingRow("Float", "Model swaying Movement",
                    animFloat, (b, c) -> { animFloat = c; saveSettings(); }));
            root.addView(sliderRow("Float Amount", floatAmount,
                    v -> floatAmount = v));
            root.addView(settingRow("Popping", "Pops when Talking",
                    animPopping, (b, c) -> { animPopping = c; saveSettings(); showSettings(1); }));
            root.addView(sliderRow("Popping Amount", poppingAmount,
                    v -> poppingAmount = v));
            if (animPopping)
                root.addView(settingRow("Popping Continuous", "Keeps popping while talking",
                        poppingContinuous, (b, c) -> { poppingContinuous = c; saveSettings(); }));
        }
        root.addView(bigButton("Back", v -> {
            if (settingsDialog != null) settingsDialog.dismiss();
        }));
        scroll.addView(root);
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.setContentView(scroll);
        } else {
            settingsDialog = new AlertDialog.Builder(this).setView(scroll).create();
            settingsDialog.show();
            android.view.Window w = settingsDialog.getWindow();
            if (w != null) {
                DisplayMetrics dm = getResources().getDisplayMetrics();
                w.setLayout((int) (dm.widthPixels * 0.88), (int) (dm.heightPixels * 0.86));
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(NAVY));
            }
        }
    }
    static final int BORDER_COLOR = Color.rgb(0x7A, 0x63, 0xC4);

    // ================= Model view + Photoshop-style transform =================
    // Double-tap model = Ctrl+T (enter transform), double-tap again = Enter (commit).
    // Drag inside = move. Corner handles = proportional scale.
    // Edge handles = stretch one axis. Drag outside a corner = rotate.
    class ModelView extends View {
        Model model;
        int state;
        boolean editing;
        float cx = -1, cy, baseW, baseH, scaleX = 1, scaleY = 1, rotation;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        GestureDetector gestures;
        android.view.ScaleGestureDetector scaleGestures;
        int dragMode; // 0 none, 1 move, 2 corner, 3 edgeX, 4 edgeY, 5 rotate
        float lastX, lastY, startAngle, startRotation, startDist, startScaleX, startScaleY, pinchDist;
        float focusRingX = -1, focusRingY; long focusRingUntil;
        // brightness/exposure drag state
        boolean exposureTouchEligible, exposureDragging;
        float exposureStartX, exposureStartY;
        int exposureStartSteps;
        long exposureIndicatorUntil;

        ModelView(Context ctx) {
            super(ctx);
            boxPaint.setColor(Color.WHITE);
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(dp(2));
            handlePaint.setColor(Color.WHITE);
            handlePaint.setStyle(Paint.Style.FILL);
            scaleGestures = new android.view.ScaleGestureDetector(ctx,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScale(android.view.ScaleGestureDetector d) {
                        float f = d.getScaleFactor();
                        if (editing) {
                            scaleX = Math.max(0.05f, scaleX * f);
                            scaleY = Math.max(0.05f, scaleY * f);
                            invalidate();
                            return true;
                        }
                        if (cameraMode && cameraOn) {
                            cameraZoom = Math.max(1f, Math.min(maxDigitalZoom,
                                    cameraZoom * f));
                            applyCameraControls(false);
                            return true;
                        }
                        return false;
                    }
                });
            gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (cameraMode && cameraOn && !recording
                            && (!editing || !insideModel(e.getX(), e.getY()))) {
                        focusCameraAt(e.getX(), e.getY(), getWidth(), getHeight());
                        focusRingX = e.getX(); focusRingY = e.getY();
                        focusRingUntil = System.currentTimeMillis() + 900;
                        invalidate();
                        ui.postDelayed(() -> invalidate(), 950);
                    }
                    return true;
                }
                @Override public boolean onDoubleTap(MotionEvent e) {
                    if (recording) return true;
                    boolean inside = model != null && insideModel(e.getX(), e.getY());
                    if (!inside && cameraMode && cameraOn) {
                        autoFocusCamera();
                        focusRingX = -1;
                        invalidate();
                    }
                    if (model == null) return true;
                    if (!editing && !inside) return true;
                    editing = !editing;   // enter transform / commit
                    if (!editing) saveSettings();
                    invalidate();
                    return true;
                }
                @Override public void onLongPress(MotionEvent e) {
                    if (recording) stopRecording();
                }
            });
        }

        void setModel(Model m) {
            model = m;
            cx = -1; scaleX = scaleY = 1; rotation = 0; editing = false;
            requestLayout();
            invalidate();
        }

        void setState(int s) { if (s != state) { state = s; invalidate(); } }

        void ensureGeometry() {
            Bitmap[] bmps = activeBitmaps();
            if (model == null || bmps == null || bmps[0] == null) return;
            Bitmap b = bmps[0];
            int refW = b.getWidth(), refH = b.getHeight();
            if (autoResizeCached) {
                for (Bitmap bb : bmps) {
                    if (bb == null) continue;
                    refW = Math.min(refW, bb.getWidth());
                    refH = Math.min(refH, bb.getHeight());
                }
            }
            float fit = Math.min(getWidth() * 0.9f / refW,
                    getHeight() * 0.9f / refH);
            baseW = refW * fit;
            baseH = refH * fit;
            if (cx < 0) { cx = getWidth() / 2f; cy = getHeight() / 2f; }
        }

        float modelW() { return baseW * scaleX; }
        float modelH() { return baseH * scaleY; }

        // touch point in model-local (unrotated) coords, origin at centre
        PointF toLocal(float x, float y) {
            double rad = Math.toRadians(-rotation);
            float dx = x - cx, dy = y - cy;
            return new PointF((float) (dx * Math.cos(rad) - dy * Math.sin(rad)),
                    (float) (dx * Math.sin(rad) + dy * Math.cos(rad)));
        }

        boolean insideModel(float x, float y) {
            ensureGeometry();
            PointF p = toLocal(x, y);
            return Math.abs(p.x) <= modelW() / 2 && Math.abs(p.y) <= modelH() / 2;
        }

        PointF[] handlePoints() {
            float hw = modelW() / 2, hh = modelH() / 2;
            float[][] local = {{-hw, -hh}, {0, -hh}, {hw, -hh}, {hw, 0},
                    {hw, hh}, {0, hh}, {-hw, hh}, {-hw, 0}};
            PointF[] out = new PointF[8];
            double rad = Math.toRadians(rotation);
            for (int i = 0; i < 8; i++) {
                out[i] = new PointF(
                        cx + (float) (local[i][0] * Math.cos(rad) - local[i][1] * Math.sin(rad)),
                        cy + (float) (local[i][0] * Math.sin(rad) + local[i][1] * Math.cos(rad)));
            }
            return out;
        }

        @Override protected void onDraw(Canvas canvas) {
            drawScene(canvas, getWidth(), getHeight(), false);
            Bitmap[] bmps2 = activeBitmaps();
            if (editing && model != null && bmps2 != null && bmps2[state] != null) drawTransformBox(canvas);
            if (focusRingX >= 0 && System.currentTimeMillis() < focusRingUntil) {
                Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
                ring.setStyle(Paint.Style.STROKE);
                ring.setStrokeWidth(dp(2));
                ring.setColor(Color.WHITE);
                ring.setShadowLayer(dp(3), 0, 0, Color.BLACK);
                canvas.drawCircle(focusRingX, focusRingY, dp(34), ring);
            }
            if (exposureDragSupported()
                    && System.currentTimeMillis() < exposureIndicatorUntil) {
                // Vertical brightness level on the right edge while
                // dragging (and briefly after): top = brightest.
                float trackX = getWidth() - dp(36);
                float trackTop = getHeight() * 0.28f;
                float trackBottom = getHeight() * 0.72f;
                float frac = exposureMax > exposureMin
                        ? (float) (exposureCompensation - exposureMin)
                                / (exposureMax - exposureMin) : 0.5f;
                float knobY = trackBottom - frac * (trackBottom - trackTop);
                Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
                track.setStyle(Paint.Style.STROKE);
                track.setStrokeWidth(dp(4));
                track.setStrokeCap(Paint.Cap.ROUND);
                track.setColor(Color.argb(140, 255, 255, 255));
                track.setShadowLayer(dp(3), 0, 0, Color.BLACK);
                canvas.drawLine(trackX, trackTop, trackX, trackBottom, track);
                Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
                knob.setStyle(Paint.Style.FILL);
                knob.setColor(Color.WHITE);
                knob.setShadowLayer(dp(3), 0, 0, Color.BLACK);
                canvas.drawCircle(trackX, knobY, dp(11), knob);
                Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
                label.setColor(Color.WHITE);
                label.setTextSize(dp(15));
                label.setTypeface(Typeface.DEFAULT_BOLD);
                label.setTextAlign(Paint.Align.CENTER);
                label.setShadowLayer(dp(3), 0, 0, Color.BLACK);
                // small sun mark above the track (drawn, no glyph reliance)
                float sunY = trackTop - dp(20);
                Paint sun = new Paint(Paint.ANTI_ALIAS_FLAG);
                sun.setStyle(Paint.Style.STROKE);
                sun.setStrokeWidth(dp(2));
                sun.setColor(Color.WHITE);
                sun.setShadowLayer(dp(3), 0, 0, Color.BLACK);
                canvas.drawCircle(trackX, sunY, dp(5), sun);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    canvas.drawLine(
                            trackX + (float) Math.cos(a) * dp(8),
                            sunY + (float) Math.sin(a) * dp(8),
                            trackX + (float) Math.cos(a) * dp(11),
                            sunY + (float) Math.sin(a) * dp(11), sun);
                }
                float ev = exposureEv();
                canvas.drawText(String.format(Locale.US, "%+.1f", ev),
                        trackX, trackBottom + dp(24), label);
            }
        }

        // Green backdrop + model only. Used by the screen and by internal
        // recording, so the video never contains buttons or system UI.
        void drawScene(Canvas canvas, int w, int h) {
            // Recording path: always include the camera when it is on.
            // (The old size-equality test excluded it at full quality,
            // giving black-background videos with only the model.)
            drawScene(canvas, w, h, cameraOn);
        }

        void drawScene(Canvas canvas, int w, int h, boolean includeCamera) {
            if (squareMode && w == h && getWidth() > 0 && getHeight() > 0 && getWidth() != getHeight()
                    && (getWidth() != w || getHeight() != h)) {
                int vw = getWidth(), vh = getHeight(), side = Math.min(vw, vh);
                float scale = (float) w / side;
                canvas.save();
                canvas.scale(scale, scale);
                canvas.translate(-(vw - side) / 2f, -(vh - side) / 2f);
                drawScene(canvas, vw, vh, includeCamera);
                canvas.restore();
                return;
            }
            if (cameraOn && !includeCamera) {
            } else if (cameraOn && cameraTexture != null && cameraTexture.isAvailable()) {
                Bitmap frame = recording && cachedCameraFrame != null
                        ? cachedCameraFrame : cameraBitmapUpright(w, h);
                if (frame != null) {
                    if (frame.getWidth() == w && frame.getHeight() == h)
                        canvas.drawBitmap(frame, 0, 0, null);
                    else canvas.drawBitmap(frame, null,
                            new android.graphics.Rect(0, 0, w, h), paint);
                } else canvas.drawColor(bgColor);
            } else {
                canvas.drawColor(bgColor);
                drawBgImage(canvas, w, h);
            }
            Bitmap[] bmps = activeBitmaps();
            if (model == null || bmps == null || bmps[state] == null) {
                Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
                t.setColor(Color.BLACK);
                t.setTextSize(dp(20));
                t.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("No model selected", w / 2f, h / 2f, t);
                return;
            }
            ensureGeometry();
            Bitmap b = bmps[state];
            float drawW = modelW(), drawH = modelH();
            if (!autoResizeCached) {
                float fit = Math.min(getWidth() * 0.9f / b.getWidth(),
                        getHeight() * 0.9f / b.getHeight());
                drawW = b.getWidth() * fit * scaleX;
                drawH = b.getHeight() * fit * scaleY;
            } else {
                // fit within the shared box, shorter dimension wins, no stretch
                float fit = Math.min(modelW() / b.getWidth(), modelH() / b.getHeight());
                drawW = b.getWidth() * fit;
                drawH = b.getHeight() * fit;
            }
            long now = System.currentTimeMillis();
            float offX = 0, offY = 0, animScaleX = 1, animScaleY = 1;
            if (animFloat) {
                float leeway = 50f * floatAmount;
                offX = leeway * (float) Math.sin(now / 1000.0 * 2 * Math.PI / 5.0);
                offY = leeway * (float) Math.sin(now / 1000.0 * 2 * Math.PI / 3.6);
            }
            if (animBreathing) {
                animScaleY *= 1f + 0.012f * (float) Math.sin(now / 1000.0 * 2 * Math.PI / 3.2);
            }
            if (animBounce && bounceStartMs > 0) {
                float phase = (now - bounceStartMs) / 450f;
                if (phase < 1f) {
                    // pulled upwards (stretch), finish with 20% squish
                    float amt = bounceAmount;
                    if (phase < 0.55f) {
                        float t = (float) Math.sin(phase / 0.55f * Math.PI / 2);
                        animScaleY *= 1f + 0.25f * amt * t;
                        animScaleX *= 1f - 0.12f * amt * t;
                        offY -= 30f * amt * t;
                    } else {
                        float t = (float) Math.sin((phase - 0.55f) / 0.45f * Math.PI);
                        animScaleY *= 1f - 0.20f * amt * t;
                        animScaleX *= 1f + 0.16f * amt * t;
                    }
                }
            }
            if (animPopping && popStartMs > 0) {
                float phase = (now - popStartMs) / 180f;
                if (phase < 1f) {
                    float pop = 1f + 0.20f * poppingAmount
                            * (float) Math.sin(phase * Math.PI);
                    animScaleX *= pop;
                    animScaleY *= pop;
                }
            }
            float finalW = drawW * animScaleX, finalH = drawH * animScaleY;
            float bottom = cy + drawH / 2 + offY;  // floor = image bottom edge
            Matrix m = new Matrix();
            m.postScale(finalW / b.getWidth(), finalH / b.getHeight());
            m.postTranslate(cx + offX - finalW / 2, bottom - finalH);
            m.postRotate(rotation, cx, cy);
            canvas.drawBitmap(b, m, paint);

        }

        void drawTransformBox(Canvas canvas) {
                PointF[] h = handlePoints();
                for (int i = 0; i < 8; i++) {
                    PointF a = h[i], bb = h[(i + 1) % 8];
                    // draw box edges through corner/edge handles in order
                    if (i % 2 == 0) canvas.drawLine(a.x, a.y, h[(i + 2) % 8].x, h[(i + 2) % 8].y, boxPaint);
                }
                float r = dp(10);
                for (PointF p : h) {
                    canvas.drawRect(p.x - r, p.y - r, p.x + r, p.y + r, handlePaint);
                    canvas.drawRect(p.x - r, p.y - r, p.x + r, p.y + r, boxPaint);
                }
                canvas.drawCircle(cx, cy, dp(4), handlePaint);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            scaleGestures.onTouchEvent(e);
            if (e.getPointerCount() > 1) {
                // Pinch zoom / model pinch takes over from exposure drag.
                exposureTouchEligible = false;
                exposureDragging = false;
                return true;
            }
            gestures.onTouchEvent(e);
            // Brightness/exposure: vertical drag on the camera feed while
            // the model is not selected (not in transform). A plain tap
            // still focuses and double-tap outside still returns to auto
            // focus, because this only engages past a movement threshold.
            // Allowed while recording so brightness can be adjusted live.
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    exposureTouchEligible = exposureDragSupported() && !editing;
                    exposureDragging = false;
                    exposureStartX = e.getX();
                    exposureStartY = e.getY();
                    exposureStartSteps = exposureCompensation;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (exposureTouchEligible && !editing) {
                        float dx = e.getX() - exposureStartX;
                        float dy = e.getY() - exposureStartY;
                        if (!exposureDragging
                                && Math.abs(dy) > dp(24)
                                && Math.abs(dy) > Math.abs(dx) * 1.5f) {
                            exposureDragging = true;
                        }
                        if (exposureDragging) {
                            // Full-height drag spans the whole AE range;
                            // from centre, half a screen reaches an end.
                            float range = exposureMax - exposureMin;
                            float frac = getHeight() > 0
                                    ? -dy / getHeight() : 0f;
                            setExposureCompensation(exposureStartSteps
                                    + Math.round(frac * range));
                            exposureIndicatorUntil =
                                    System.currentTimeMillis() + 900;
                            invalidate();
                            return true;
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (exposureDragging) {
                        exposureDragging = false;
                        exposureTouchEligible = false;
                        exposureIndicatorUntil =
                                System.currentTimeMillis() + 900;
                        invalidate();
                        ui.postDelayed(() -> invalidate(), 950);
                        return true;
                    }
                    exposureTouchEligible = false;
                    break;
            }
            if (model == null || recording) return true;
            if (editing && e.getPointerCount() == 2) {
                float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
                float dist = (float) Math.hypot(dx, dy);
                if (e.getActionMasked() == MotionEvent.ACTION_MOVE && pinchDist > 0) {
                    float f = dist / pinchDist;
                    scaleX = Math.max(0.05f, scaleX * f);
                    scaleY = Math.max(0.05f, scaleY * f);
                    invalidate();
                }
                pinchDist = dist;
                return true;
            }
            pinchDist = 0;
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragMode = 0;
                    if (editing) {
                        ensureGeometry();
                        PointF[] h = handlePoints();
                        float touchR = dp(28);
                        for (int i = 0; i < 8; i++) {
                            if (Math.hypot(x - h[i].x, y - h[i].y) <= touchR) {
                                dragMode = (i % 2 == 0) ? 2 : (i == 3 || i == 7) ? 3 : 4;
                                break;
                            }
                        }
                        if (dragMode == 0) {
                            PointF p = toLocal(x, y);
                            boolean inside = Math.abs(p.x) <= modelW() / 2 &&
                                    Math.abs(p.y) <= modelH() / 2;
                            dragMode = inside ? 1 : 5;  // inside move, outside rotate
                        }
                        startDist = (float) Math.hypot(x - cx, y - cy);
                        startScaleX = scaleX; startScaleY = scaleY;
                        startAngle = (float) Math.toDegrees(Math.atan2(y - cy, x - cx));
                        startRotation = rotation;
                    }
                    lastX = x; lastY = y;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!editing || dragMode == 0) break;
                    if (dragMode == 1) {
                        cx += x - lastX; cy += y - lastY;
                    } else if (dragMode == 2) {           // corner: proportional
                        float d = (float) Math.hypot(x - cx, y - cy);
                        if (startDist > 0) {
                            float f = Math.max(0.05f, d / startDist);
                            scaleX = startScaleX * f;
                            scaleY = startScaleY * f;
                        }
                    } else if (dragMode == 3) {           // side: stretch X
                        PointF p = toLocal(x, y);
                        scaleX = Math.max(0.05f, Math.abs(p.x) * 2 / baseW);
                    } else if (dragMode == 4) {           // top/bottom: stretch Y
                        PointF p = toLocal(x, y);
                        scaleY = Math.max(0.05f, Math.abs(p.y) * 2 / baseH);
                    } else if (dragMode == 5) {           // outside: rotate
                        float a = (float) Math.toDegrees(Math.atan2(y - cy, x - cx));
                        rotation = startRotation + (a - startAngle);
                    }
                    lastX = x; lastY = y;
                    invalidate();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragMode = 0;
                    break;
            }
            return true;
        }
    }
}
