package com.orangecat.csporganiser;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.LruCache;
import android.view.*;
import android.widget.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/**
 * Orange CSP Organiser 0.06
 * File explorer (Shorts-style sidebar + grid) for Clip Studio .clip files:
 * canvas thumbnails extracted from the embedded CanvasPreview PNG,
 * multi-select, Move -> Paste, Favourites directories, Rename (single),
 * Delete (warn twice) to a trash bin with Restore.
 * 0.02: prominent "+ New Folder" button in the top bar (was only in the
 * dots menu in 0.01), also offered in an empty folder.
 * 0.03: selection no longer rebuilds the whole grid (that reset every
 * thumbnail to its file-format tile while it reloaded async = the
 * multi-select flicker Cat reported); cells update in place. Visible
 * Back button + navigation history (system Back uses the same path).
 * 0.04: Copy -> Paste alongside Move -> Paste (one marked set at a time;
 * paste into the same folder makes "name (1)" copies, originals stay).
 * Long-press a file -> "Open file location" test feature: tries to open
 * the file's folder in Android's built-in file explorer (DocumentsUI /
 * Files via an external-storage document URI for the parent folder),
 * falling back to the system document picker at that location, then to
 * showing the path. No public Android API guarantees highlighting the
 * file itself, so this opens its folder.
 * 0.05: .clip files now actually open in Clip Studio Paint. 0.04 sent a
 * file:// URI (blocked: FileUriExposedException at targetSdk 34) with
 * generic application/octet-stream and no package target, so Android
 * found no handler ("No app can open this file"). Now: content:// URI
 * from FileServeProvider (read+write grant so CSP can save back),
 * targeted at the installed CSP package (Galaxy Store / Google Play /
 * plain), trying IANA image/vnd.clip then application/octet-stream,
 * ACTION_VIEW then ACTION_EDIT, provider URI then the external-storage
 * document URI (the form Files/My Files would send).
 * 0.06: Back kept as-is (navigation history); an up-arrow button right
 * after it goes up one folder in the hierarchy (parent folder), and
 * Back then returns to the folder you came from.
 */
public class MainActivity extends Activity {
    // ---------- theme ----------
    static final int BG = 0xFF242424, SIDE = 0xFF333333, CARD = 0xFF3D3D3D,
            TXT = 0xFFF2F2F2, MUT = 0xFFB8B8B8, ORANGE = 0xFFFF7900,
            PURPLE = 0xFF6C4AB6, SEL = 0xFF4A3A7A;
    int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    // ---------- state ----------
    File root;                 // internal storage
    File curDir;               // current directory (null = virtual loc: Recent/Favourites/Trash root handling uses real dir for Trash)
    String loc = "Clip Studio"; // sidebar location name
    boolean virtual = false;   // Recent / Favourites list view
    ArrayList<File> items = new ArrayList<>();
    LinkedHashSet<String> selected = new LinkedHashSet<>(); // absolute paths
    ArrayList<File> moveMarked = null; // non-null = Paste mode (move)
    ArrayList<File> copyMarked = null; // non-null = Paste mode (copy)
    boolean grid = true;
    String sort = "Date"; boolean sortAsc = false;
    LinearLayout sidebar, content;
    TextView titleTv, pathTv, selTv;
    Button moveBtn, copyBtn, renameBtn, deleteBtn, restoreBtn, newFolderBtn, backBtn, upBtn;
    ScrollView contentScroll;
    final ExecutorService pool = Executors.newFixedThreadPool(3);
    final Handler ui = new Handler(Looper.getMainLooper());
    LruCache<String, Bitmap> memCache = new LruCache<>(
            (int) Math.min(128 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 4)) {
        protected int sizeOf(String k, Bitmap b) { return b.getByteCount() / 1024; }
    };
    int loadGen = 0;
    // 0.03 flicker fix: live cell views keyed by path, so toggling selection
    // updates only the cell background/circle in place instead of rebuilding
    // the grid and resetting every thumbnail to its format tile.
    static class CellRef { View root; TextView circle; ImageView iv; }
    final HashMap<String, CellRef> cellRefs = new HashMap<>();
    // de-dupe in-flight thumbnail loads (repeated taps used to queue the
    // same .clip extraction over and over on the 3-thread pool)
    final HashSet<String> thumbInFlight = new HashSet<>();
    // navigation history for the Back button / system Back
    static class Nav { String loc; boolean virtual; File dir;
        Nav(String l, boolean v, File d) { loc = l; virtual = v; dir = d; } }
    final ArrayDeque<Nav> navStack = new ArrayDeque<>();
    void pushNav() { navStack.push(new Nav(loc, virtual, curDir)); }
    boolean canGoBack() {
        return !navStack.isEmpty()
                || (!virtual && curDir != null && !curDir.equals(root)
                    && curDir.getParentFile() != null
                    && curDir.getAbsolutePath().startsWith(root.getAbsolutePath()));
    }
    boolean goBack() {
        if (!navStack.isEmpty()) {
            Nav n = navStack.pop();
            loc = n.loc; virtual = n.virtual; curDir = n.dir;
            selected.clear(); // marked Move/Copy kept: Back during Paste must not cancel it
            buildUiKeep();
            return true;
        }
        if (!virtual && curDir != null && !curDir.equals(root)
                && curDir.getParentFile() != null
                && curDir.getAbsolutePath().startsWith(root.getAbsolutePath())) {
            curDir = curDir.getParentFile();
            if (inTrash()) loc = "Internal storage"; // leaving Trash root upwards
            selected.clear();
            buildUiKeep();
            return true;
        }
        return false;
    }

    // 0.06: up one folder in the hierarchy (distinct from Back, which
    // retraces navigation history). Pushes history first, so Back after
    // going up returns to the child folder. Marked Move/Copy kept, like
    // Back, so Paste still works after navigating up.
    boolean canGoUp() {
        return !virtual && curDir != null && !curDir.equals(root)
                && curDir.getParentFile() != null
                && curDir.getAbsolutePath().startsWith(root.getAbsolutePath());
    }
    boolean goUp() {
        if (!canGoUp()) return false;
        pushNav();
        File parent = curDir.getParentFile();
        curDir = parent;
        if (inTrash() && !parent.getAbsolutePath().startsWith(trashDir().getAbsolutePath()))
            loc = "Internal storage"; // left Trash upwards
        else if (parent.equals(root)) loc = "Internal storage";
        else if (parent.equals(new File(root, "Documents"))) loc = "Documents";
        else if (parent.equals(new File(root, "Documents/Clip Studio"))) loc = "Clip Studio";
        else if (parent.equals(new File(root, "Download"))) loc = "Downloads";
        selected.clear();
        buildUiKeep();
        return true;
    }

    File trashDir() { return new File(root, "Orange CSP Organiser Trash"); }
    File trashMeta() { return new File(trashDir(), ".meta"); }
    boolean inTrash() { return loc.equals("Trash"); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = Environment.getExternalStorageDirectory();
        if (!hasAccess()) { showPermission(); return; }
        startExplorer();
    }
    @Override protected void onResume() {
        super.onResume();
        if (content == null && hasAccess()) startExplorer();
    }

    boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }
    void showPermission() {
        LinearLayout r = col(); r.setBackgroundColor(BG); r.setPadding(dp(24), dp(40), dp(24), dp(24));
        r.addView(tv("Orange CSP Organiser 0.07", 24, ORANGE, true));
        r.addView(tv("\nThis app organises your Clip Studio files, so it needs \"All files access\" "
                + "to browse folders and move, rename and trash .clip files.\n", 16, TXT, false));
        Button g = btn("Grant All Files Access", ORANGE);
        g.setOnClickListener(x -> {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            } else requestPermissions(new String[]{
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        });
        r.addView(g);
        setContentView(r);
    }

    // ---------- layout ----------
    LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); return l; }
    TextView tv(String s, float sp, int c, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(c);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); return t;
    }
    Button btn(String s, int bg) {
        Button b = new Button(this); b.setText(s); b.setTextColor(0xFFFFFFFF);
        b.setAllCaps(false); b.setTextSize(14);
        GradientDrawable d = new GradientDrawable(); d.setColor(bg); d.setCornerRadius(dp(20));
        b.setBackground(d);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(42));
        p.setMargins(dp(3), dp(3), dp(3), dp(3)); b.setLayoutParams(p);
        b.setPadding(dp(14), 0, dp(14), 0);
        return b;
    }

    void startExplorer() {
        File cs = new File(root, "Documents/Clip Studio");
        if (cs.isDirectory()) { loc = "Clip Studio"; curDir = cs; }
        else { loc = "Documents"; curDir = new File(root, "Documents"); }
        buildUi();
        refresh();
    }

    void buildUi() {
        boolean wide = getResources().getDisplayMetrics().widthPixels
                >= getResources().getDisplayMetrics().heightPixels
                || getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density >= 600;
        LinearLayout main = col(); main.setBackgroundColor(BG);

        // top bar: title + actions. "+ New Folder" is first and orange so it
        // is prominent (0.01 hid it in the dots menu); actions sit in a
        // horizontal scroller so nothing is clipped on a narrow phone.
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(6), dp(2));
        titleTv = tv("Orange CSP Organiser 0.07", 17, ORANGE, true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));
        newFolderBtn = btn("+ New Folder", ORANGE);
        newFolderBtn.setTypeface(Typeface.DEFAULT_BOLD);
        newFolderBtn.setOnClickListener(x -> onNewFolder());
        moveBtn = btn("Move", PURPLE); moveBtn.setOnClickListener(x -> onMovePaste());
        copyBtn = btn("Copy", PURPLE); copyBtn.setOnClickListener(x -> onCopyPaste());
        renameBtn = btn("Rename", PURPLE); renameBtn.setOnClickListener(x -> onRename());
        restoreBtn = btn("Restore", PURPLE); restoreBtn.setOnClickListener(x -> onRestore());
        deleteBtn = btn("Delete", 0xFFB03A3A); deleteBtn.setOnClickListener(x -> onDelete());
        Button dots = btn("⋮", CARD); dots.setOnClickListener(x -> onDots());
        LinearLayout actions = row(); actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(newFolderBtn);
        actions.addView(moveBtn); actions.addView(copyBtn);
        actions.addView(renameBtn); actions.addView(restoreBtn);
        actions.addView(deleteBtn); actions.addView(dots);
        HorizontalScrollView actionScroll = new HorizontalScrollView(this);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.addView(actions);
        top.addView(actionScroll, new LinearLayout.LayoutParams(0, -2, 2));
        main.addView(top);

        LinearLayout sub = row(); sub.setGravity(Gravity.CENTER_VERTICAL);
        sub.setPadding(dp(8), 0, dp(8), dp(4));
        backBtn = btn("← Back", CARD);
        backBtn.setOnClickListener(x -> { if (!goBack()) toast("Already at the start"); });
        sub.addView(backBtn);
        upBtn = btn("\u2191", CARD);
        upBtn.setTextSize(18); upBtn.setTypeface(Typeface.DEFAULT_BOLD);
        upBtn.setContentDescription("Up one folder");
        upBtn.setOnClickListener(x -> { if (!goUp()) toast("Already at the top folder"); });
        sub.addView(upBtn);
        pathTv = tv("", 13, MUT, false); pathTv.setSingleLine(true);
        pathTv.setEllipsize(android.text.TextUtils.TruncateAt.START);
        sub.addView(pathTv, new LinearLayout.LayoutParams(0, -2, 1));
        selTv = tv("", 13, ORANGE, true); sub.addView(selTv);
        Button all = btn("Select All", CARD); all.setOnClickListener(x -> {
            for (File f : items) if (f.isFile()) selected.add(f.getAbsolutePath());
            updateSelectionUi();
        });
        Button clr = btn("Clear", CARD); clr.setOnClickListener(x -> { selected.clear(); updateSelectionUi(); });
        sub.addView(all); sub.addView(clr);
        main.addView(sub);

        LinearLayout body = wide ? row() : col();
        sidebar = wide ? col() : row();
        sidebar.setBackgroundColor(SIDE);
        if (wide) {
            ScrollView ss = new ScrollView(this); ss.addView(sidebar);
            body.addView(ss, new LinearLayout.LayoutParams(dp(190), -1));
        } else {
            HorizontalScrollView hs = new HorizontalScrollView(this); hs.addView(sidebar);
            body.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        }
        content = col();
        contentScroll = new ScrollView(this); contentScroll.addView(content);
        body.addView(contentScroll, new LinearLayout.LayoutParams(-1, -1, 1));
        main.addView(body, new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
        buildSidebar(wide);
        updateBar();
    }

    String[] locs() {
        return new String[]{"Recent items", "Clip Studio", "Favourites", "Documents",
                "Downloads", "Internal storage", "Trash"};
    }
    File locDir(String l) {
        switch (l) {
            case "Clip Studio": return new File(root, "Documents/Clip Studio");
            case "Documents": return new File(root, "Documents");
            case "Downloads": return new File(root, "Download");
            case "Trash": return trashDir();
            default: return root;
        }
    }
    void buildSidebar(boolean wide) {
        sidebar.removeAllViews();
        if (wide) {
            TextView h = tv("Open", 20, TXT, true);
            h.setPadding(dp(14), dp(12), dp(8), dp(8)); sidebar.addView(h);
        }
        for (String l : locs()) {
            if (l.equals("Clip Studio") && !locDir(l).isDirectory()) continue;
            TextView t = tv((l.equals("Favourites") ? "★ " : l.equals("Trash") ? "🗑 " : "📁 ") + l,
                    15, l.equals(loc) ? ORANGE : TXT, l.equals(loc));
            t.setPadding(dp(14), dp(11), dp(14), dp(11));
            t.setSingleLine(true);
            t.setOnClickListener(x -> {
                if (l.equals(loc) && ((l.equals("Recent items") || l.equals("Favourites")) == virtual)
                        && (virtual || (curDir != null && curDir.equals(locDir(l))))) return;
                pushNav();
                loc = l; selected.clear();
                virtual = l.equals("Recent items") || l.equals("Favourites");
                curDir = virtual ? null : locDir(l);
                if (inTrash()) trashDir().mkdirs();
                buildSidebar(wide); refresh();
            });
            sidebar.addView(t);
        }
        // favourite directories listed under the tab (wide only, like CSP's list)
        if (wide) {
            for (String f : favourites()) {
                File d = new File(f);
                TextView t = tv("   " + d.getName(), 14, MUT, false);
                t.setPadding(dp(14), dp(8), dp(8), dp(8)); t.setSingleLine(true);
                t.setOnClickListener(x -> {
                    pushNav();
                    loc = "Favourites"; virtual = false; curDir = d; selected.clear();
                    buildSidebar(true); refresh();
                });
                t.setOnLongClickListener(x -> { favMenu(d); return true; });
                sidebar.addView(t);
            }
        }
    }

    // ---------- favourites ----------
    ArrayList<String> favourites() {
        ArrayList<String> out = new ArrayList<>();
        String s = getSharedPreferences("csp", MODE_PRIVATE).getString("favs", "");
        if (!s.isEmpty()) out.addAll(Arrays.asList(s.split("\n")));
        return out;
    }
    void saveFavourites(ArrayList<String> f) {
        getSharedPreferences("csp", MODE_PRIVATE).edit()
                .putString("favs", String.join("\n", f)).apply();
    }
    void favMenu(File d) {
        ArrayList<String> favs = favourites();
        boolean is = favs.contains(d.getAbsolutePath());
        new AlertDialog.Builder(this).setTitle(d.getName())
                .setItems(new String[]{is ? "Remove from Favourites" : "Add to Favourites", "Open"},
                        (di, w) -> {
                            if (w == 1) { pushNav(); loc = "Favourites"; virtual = false; curDir = d; buildUiKeep(); return; }
                            if (is) favs.remove(d.getAbsolutePath()); else favs.add(d.getAbsolutePath());
                            saveFavourites(favs);
                            toast(is ? "Removed from Favourites" : "Added to Favourites");
                            buildUiKeep();
                        }).show();
    }
    void buildUiKeep() { buildUi(); refresh(); }

    // ---------- listing ----------
    void refresh() { refresh(true); }
    void refresh(final boolean reload) {
        updateBar();
        if (!reload && !items.isEmpty()) { render(); return; }
        final int gen = ++loadGen;
        content.removeAllViews();
        content.addView(tv("  Loading…", 15, MUT, false));
        pool.execute(() -> {
            ArrayList<File> list = loadItems();
            ui.post(() -> { if (gen == loadGen) { items = list; render(); updateBar(); } });
        });
    }
    ArrayList<File> loadItems() {
        ArrayList<File> out = new ArrayList<>();
        if (loc.equals("Recent items")) {
            collectClip(new File(root, "Documents"), 0, out);
            collectClip(new File(root, "Download"), 0, out);
            out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            if (out.size() > 200) out = new ArrayList<>(out.subList(0, 200));
            return out;
        }
        if (loc.equals("Favourites") && virtual) {
            for (String f : favourites()) { File d = new File(f); if (d.isDirectory()) out.add(d); }
            return out;
        }
        if (curDir == null) return out;
        File[] fs = curDir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (inTrash() && f.getName().equals(".meta")) continue;
            out.add(f);
        }
        Comparator<File> cmp;
        if (sort.equals("Name")) cmp = Comparator.comparing(f -> f.getName().toLowerCase());
        else if (sort.equals("Size")) cmp = Comparator.comparingLong(File::length);
        else cmp = Comparator.comparingLong(File::lastModified);
        if (!sortAsc) cmp = cmp.reversed();
        final Comparator<File> cmpF = cmp;
        out.sort((a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return cmpF.compare(a, b);
        });
        return out;
    }
    void collectClip(File d, int depth, ArrayList<File> out) {
        if (depth > 4 || out.size() > 2000 || d == null) return;
        File[] fs = d.listFiles(); if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) { if (!f.getName().startsWith(".")) collectClip(f, depth + 1, out); }
            else if (f.getName().toLowerCase().endsWith(".clip")) out.add(f);
        }
    }

    void updateBar() {
        if (pathTv == null) return;
        String p;
        if (loc.equals("Recent items")) p = "Recent items (.clip in Documents + Downloads)";
        else if (loc.equals("Favourites") && virtual) p = "Favourites — tap a directory, long-press to remove";
        else if (curDir != null) p = curDir.getAbsolutePath().replace(root.getAbsolutePath(), "Internal storage");
        else p = loc;
        pathTv.setText(p);
        selTv.setText(selected.isEmpty() ? "" : "Selected: " + selected.size());
        moveBtn.setText(moveMarked != null ? "Paste (" + moveMarked.size() + ")" : "Move");
        copyBtn.setText(copyMarked != null ? "Paste (" + copyMarked.size() + ")" : "Copy");
        moveBtn.setVisibility(inTrash() ? View.GONE : View.VISIBLE);
        copyBtn.setVisibility(inTrash() ? View.GONE : View.VISIBLE);
        restoreBtn.setVisibility(inTrash() ? View.VISIBLE : View.GONE);
        renameBtn.setVisibility(inTrash() ? View.GONE : View.VISIBLE);
        renameBtn.setEnabled(selected.size() == 1);
        renameBtn.setAlpha(selected.size() == 1 ? 1f : 0.4f);
        deleteBtn.setEnabled(!selected.isEmpty());
        deleteBtn.setAlpha(selected.isEmpty() ? 0.4f : 1f);
        restoreBtn.setEnabled(!selected.isEmpty());
        restoreBtn.setAlpha(selected.isEmpty() ? 0.4f : 1f);
        // One marked set at a time: while Copy is waiting to Paste, Move is
        // dimmed (and vice versa) so the two Paste buttons never clash.
        moveBtn.setEnabled(copyMarked == null && (moveMarked != null || !selected.isEmpty()));
        moveBtn.setAlpha(moveBtn.isEnabled() ? 1f : 0.4f);
        copyBtn.setEnabled(moveMarked == null && (copyMarked != null || !selected.isEmpty()));
        copyBtn.setAlpha(copyBtn.isEnabled() ? 1f : 0.4f);
        // New Folder only makes sense inside a real folder (not Trash,
        // not the Recent / Favourites virtual lists).
        if (backBtn != null) {
            backBtn.setEnabled(canGoBack());
            backBtn.setAlpha(canGoBack() ? 1f : 0.4f);
        }
        if (upBtn != null) {
            upBtn.setEnabled(canGoUp());
            upBtn.setAlpha(canGoUp() ? 1f : 0.4f);
        }
        boolean canCreate = !virtual && curDir != null && !inTrash();
        newFolderBtn.setEnabled(canCreate);
        newFolderBtn.setAlpha(canCreate ? 1f : 0.4f);
    }

    boolean canCreateFolder() { return !virtual && curDir != null && !inTrash(); }

    void onNewFolder() {
        if (!canCreateFolder()) {
            toast(inTrash() ? "Open a folder outside Trash to create a new folder"
                    : "Open a folder first, then tap + New Folder");
            return;
        }
        final File parent = curDir;
        EditText et = new EditText(this);
        et.setHint("Folder name");
        et.setSingleLine(true);
        et.setSelectAllOnFocus(true);
        String where = parent.getAbsolutePath().replace(root.getAbsolutePath(), "Internal storage");
        new AlertDialog.Builder(this).setTitle("Create New Folder")
                .setMessage("In: " + where)
                .setView(et)
                .setPositiveButton("Create", (d2, w2) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) { toast("Enter a folder name"); return; }
                    if (n.equals(".") || n.equals("..")
                            || n.matches(".*[/\\\\:*?\"<>|].*")) {
                        toast("Folder name cannot contain / \\ : * ? \" < > |");
                        return;
                    }
                    File d = new File(parent, n);
                    if (d.exists()) { toast("Already exists: " + n); return; }
                    if (d.mkdir()) { toast("Created folder " + n); refresh(); }
                    else toast("Could not create folder " + n);
                }).setNegativeButton("Cancel", null).show();
    }

    // ---------- rendering ----------
    void render() {
        cellRefs.clear();
        content.removeAllViews();
        if (items.isEmpty()) {
            TextView t = tv(loc.equals("Favourites") && virtual
                    ? "\n  No favourite directories yet.\n  Open a folder, then ⋮ → Add this folder to Favourites,\n  or long-press any folder."
                    : "\n  Nothing here.", 15, MUT, false);
            content.addView(t);
            if (canCreateFolder()) {
                Button nf = btn("+ New Folder", ORANGE);
                nf.setTypeface(Typeface.DEFAULT_BOLD);
                nf.setOnClickListener(x -> onNewFolder());
                LinearLayout wrap = row();
                wrap.setPadding(dp(8), dp(10), dp(8), dp(8));
                wrap.addView(nf);
                content.addView(wrap);
            }
            return;
        }
        if (grid) {
            int cols = Math.max(2, getResources().getDisplayMetrics().widthPixels / dp(150));
            LinearLayout rowL = null;
            for (int i = 0; i < items.size(); i++) {
                if (i % cols == 0) { rowL = row(); content.addView(rowL); }
                rowL.addView(cell(items.get(i)), new LinearLayout.LayoutParams(0, -2, 1));
            }
            while (rowL != null && rowL.getChildCount() < cols)
                rowL.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        } else {
            for (File f : items) content.addView(listRow(f));
        }
    }

    void styleCell(View c, TextView circle, boolean sel) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(sel ? SEL : CARD); bg.setCornerRadius(dp(12));
        if (sel) bg.setStroke(dp(2), ORANGE);
        c.setBackground(bg);
        circle.setText(sel ? "●" : "○");
        circle.setTextColor(sel ? ORANGE : 0xFFFFFFFF);
    }
    // Selection changes update existing cells in place; thumbnails are
    // never touched, so nothing flickers back to the format tile.
    void updateSelectionUi() {
        for (Map.Entry<String, CellRef> e : cellRefs.entrySet()) {
            boolean sel = selected.contains(e.getKey());
            CellRef r = e.getValue();
            if (grid) styleCell(r.root, r.circle, sel);
            else {
                r.root.setBackgroundColor(sel ? SEL : BG);
                r.circle.setText(sel ? "● " : "○ ");
                r.circle.setTextColor(sel ? ORANGE : MUT);
            }
        }
        updateBar();
    }
    View cell(File f) {
        boolean sel = selected.contains(f.getAbsolutePath());
        LinearLayout c = col(); c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(6), dp(8), dp(6), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); c.setLayoutParams(lp);

        FrameLayout fr = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        fr.addView(iv, new FrameLayout.LayoutParams(-1, dp(120)));
        TextView circle = tv(sel ? "●" : "○", 20, sel ? ORANGE : 0xFFFFFFFF, true);
        styleCell(c, circle, sel);
        circle.setShadowLayer(3, 0, 0, 0xFF000000);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2);
        cp.gravity = Gravity.TOP | Gravity.START; cp.setMargins(dp(4), 0, 0, 0);
        fr.addView(circle, cp);
        c.addView(fr, new LinearLayout.LayoutParams(-1, dp(120)));

        TextView name = tv(f.getName(), 13, TXT, false);
        name.setGravity(Gravity.CENTER); name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(name);
        TextView meta = tv(f.isDirectory() ? "Folder" : extOf(f) + "  " + fmtSize(f.length()), 11, MUT, false);
        meta.setGravity(Gravity.CENTER); c.addView(meta);

        loadThumb(f, iv);
        CellRef ref = new CellRef(); ref.root = c; ref.circle = circle; ref.iv = iv;
        cellRefs.put(f.getAbsolutePath(), ref);
        c.setOnClickListener(x -> onTap(f));
        c.setOnLongClickListener(x -> { onLong(f); return true; });
        return c;
    }
    View listRow(File f) {
        boolean sel = selected.contains(f.getAbsolutePath());
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(6), dp(8), dp(6));
        r.setBackgroundColor(sel ? SEL : BG);
        TextView circle = tv(sel ? "● " : "○ ", 18, sel ? ORANGE : MUT, true);
        r.addView(circle);
        ImageView iv = new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        r.addView(iv, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout tx = col(); tx.setPadding(dp(10), 0, 0, 0);
        tx.addView(tv(f.getName(), 15, TXT, false));
        tx.addView(tv(f.isDirectory() ? "Folder" : fmtSize(f.length()) + "  ·  "
                + new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(new Date(f.lastModified())),
                12, MUT, false));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        loadThumb(f, iv);
        CellRef ref = new CellRef(); ref.root = r; ref.circle = circle; ref.iv = iv;
        cellRefs.put(f.getAbsolutePath(), ref);
        r.setOnClickListener(x -> onTap(f));
        r.setOnLongClickListener(x -> { onLong(f); return true; });
        return r;
    }

    void onTap(File f) {
        if (f.isDirectory() && !(loc.equals("Favourites") && false)) {
            // folders navigate; select folders via long-press menu if needed for move/delete
            if (moveMarked != null || true) {
                pushNav();
                curDir = f; virtual = false;
                if (loc.equals("Recent items")) loc = "Internal storage";
                selected.clear(); buildUiKeep(); return;
            }
        }
        String p = f.getAbsolutePath();
        if (selected.contains(p)) selected.remove(p); else selected.add(p);
        updateSelectionUi();
    }
    void onLong(File f) {
        if (f.isDirectory()) {
            ArrayList<String> favs = favourites();
            boolean is = favs.contains(f.getAbsolutePath());
            new AlertDialog.Builder(this).setTitle(f.getName())
                    .setItems(new String[]{"Open", is ? "Remove from Favourites" : "Add to Favourites",
                            "Select folder", "Open file location"}, (di, w) -> {
                        if (w == 0) { pushNav(); curDir = f; virtual = false; selected.clear(); buildUiKeep(); }
                        else if (w == 1) {
                            if (is) favs.remove(f.getAbsolutePath()); else favs.add(f.getAbsolutePath());
                            saveFavourites(favs); toast("Favourites updated"); buildUiKeep();
                        } else if (w == 2) { selected.add(f.getAbsolutePath()); updateSelectionUi(); }
                        else openFileLocation(f);
                    }).show();
            return;
        }
        // file: large preview
        LinearLayout c = col(); c.setPadding(dp(12), dp(8), dp(12), dp(8));
        ImageView iv = new ImageView(this); iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        c.addView(iv, new LinearLayout.LayoutParams(-1, dp(360)));
        c.addView(tv(f.getName() + "\n" + f.getAbsolutePath() + "\n" + fmtSize(f.length()), 13, MUT, false));
        Button locBtn = btn("Open file location", PURPLE);
        locBtn.setOnClickListener(x -> openFileLocation(f));
        c.addView(locBtn);
        loadThumbBig(f, iv);
        new AlertDialog.Builder(this).setView(c)
                .setPositiveButton(selected.contains(f.getAbsolutePath()) ? "Deselect" : "Select",
                        (di, w) -> onTap(f))
                .setNeutralButton("Open", (di, w) -> openFile(f))
                .setNegativeButton("Close", null).show();
    }
    // Clip Studio Paint packages: Galaxy Store build, Google Play build,
    // and the plain id (older/other channels). Cat's tablet is Samsung,
    // so the Galaxy build is tried first if both are installed.
    static final String[] CSP_PACKAGES = {
            "jp.co.celsys.clipstudiopaint.galaxystore",
            "jp.co.celsys.clipstudiopaint.googleplay",
            "jp.co.celsys.clipstudiopaint"};

    void openFile(File f) {
        if (!f.exists()) { toast("File not found: " + f.getName()); return; }
        String e = extOf(f).toLowerCase();
        Uri prov = FileServeProvider.uriFor(f);
        if (e.equals("clip") || e.equals("cmc")) {
            if (openInCsp(f, prov)) return;
            // No CSP package matched: fall through to the chooser so
            // Cat can still pick an app (or see that CSP is missing).
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(prov, mimeOf(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri(f.getName(), prov));
            startActivity(Intent.createChooser(i, "Open " + f.getName()));
        } catch (Exception ex) { toast("No app can open this file"); }
    }

    /** Try to hand a .clip/.cmc to Clip Studio Paint. CSP's exact
     *  intent filter is not public, so try the plausible combinations
     *  in order, most specific first, and use the first one CSP
     *  actually resolves: IANA image/vnd.clip before generic
     *  application/octet-stream, ACTION_VIEW before ACTION_EDIT, our
     *  provider content:// URI (read+write grant, path ends .clip)
     *  before the external-storage document URI. */
    boolean openInCsp(File f, Uri prov) {
        Uri doc = externalDocUri(f);
        String[][] cands = {
                {Intent.ACTION_VIEW, "image/vnd.clip", "prov"},
                {Intent.ACTION_EDIT, "image/vnd.clip", "prov"},
                {Intent.ACTION_VIEW, "image/vnd.clip", "doc"},
                {Intent.ACTION_VIEW, "application/octet-stream", "prov"},
                {Intent.ACTION_EDIT, "application/octet-stream", "prov"},
                {Intent.ACTION_VIEW, "application/octet-stream", "doc"},
                {Intent.ACTION_VIEW, "*/*", "prov"},
        };
        for (String pkg : CSP_PACKAGES) {
            try { getPackageManager().getPackageInfo(pkg, 0); }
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
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    i.setClipData(ClipData.newRawUri(f.getName(), uri));
                    if (i.resolveActivity(getPackageManager()) == null) continue;
                    try {
                        grantUriPermission(pkg, uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } catch (Exception ignored) {}
                    startActivity(i);
                    toast("Opening in Clip Studio Paint");
                    return true;
                } catch (Exception ignored) { /* try next combination */ }
            }
        }
        return false;
    }
    /**
     * Test feature (0.04): open the folder containing f in Android's
     * built-in file explorer. Android has no public API to open Files /
     * My Files highlighting a file, so try, in order:
     *  1. ACTION_VIEW on the external-storage document URI of the parent
     *     folder (DocumentsUI / Files / My Files directory view);
     *  2. ACTION_VIEW file:// parent as resource/folder (some managers);
     *  3. system document picker (ACTION_OPEN_DOCUMENT) with
     *     EXTRA_INITIAL_URI at the file, which opens the built-in
     *     explorer UI in that folder;
     *  4. toast the path if nothing handles it.
     * For a folder, opens that folder itself.
     */
    void openFileLocation(File f) {
        File dir = f.isDirectory() ? f : f.getParentFile();
        if (dir == null) { toast("No folder for " + f.getName()); return; }
        Uri dirDoc = externalDocUri(dir);
        // 1) directory document URI
        if (dirDoc != null) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(dirDoc, DocumentsContract.Document.MIME_TYPE_DIR);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (i.resolveActivity(getPackageManager()) != null) {
                    startActivity(i);
                    toast("Opening " + dir.getName() + " in Android Files");
                    return;
                }
            } catch (Exception ignored) {}
        }
        // 2) file:// folder
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.fromFile(dir), "resource/folder");
            if (i.resolveActivity(getPackageManager()) != null) {
                startActivity(i);
                toast("Opening " + dir.getName() + " in Android Files");
                return;
            }
        } catch (Exception ignored) {}
        // 3) built-in document picker at the file's location
        Uri fileDoc = externalDocUri(f);
        if (fileDoc != null && Build.VERSION.SDK_INT >= 26) {
            try {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, fileDoc);
                startActivityForResult(i, 77);
                toast("Opening location in Android Files: " + dir.getName());
                return;
            } catch (Exception ignored) {}
        }
        toast("Could not open Android Files. Location: " + dir.getAbsolutePath());
    }
    // content://com.android.externalstorage.documents/document/primary%3A<relative>
    Uri externalDocUri(File f) {
        String rootPath = root.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (!p.equals(rootPath) && !p.startsWith(rootPath + "/")) return null;
        String rel = p.equals(rootPath) ? "" : p.substring(rootPath.length() + 1);
        return DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:" + rel);
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        // req 77 = "Open file location" picker fallback; nothing to do with
        // any file the user taps there, it was only to show the folder.
    }
    String mimeOf(File f) {
        String e = extOf(f).toLowerCase();
        // IANA-registered Celsys type (image/vnd.clip, 2025); the old
        // application/octet-stream matched no handler on Cat's tablet.
        if (e.equals("clip")) return "image/vnd.clip";
        String m = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m == null ? "*/*" : m;
    }

    // ---------- thumbnails ----------
    String thumbKey(File f) {
        return f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
    }
    void loadThumb(File f, ImageView iv) { loadThumb(f, iv, 360); }
    void loadThumbBig(File f, ImageView iv) { loadThumb(f, iv, 900); }
    void loadThumb(File f, ImageView iv, int maxPx) {
        if (f.isDirectory()) { iv.setImageDrawable(folderIcon()); return; }
        String key = thumbKey(f) + "@" + maxPx;
        Bitmap hit = memCache.get(key);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(extIcon(f));
        iv.setTag(key);
        synchronized (thumbInFlight) {
            if (thumbInFlight.contains(key)) return; // already loading; completion updates live cells
            thumbInFlight.add(key);
        }
        pool.execute(() -> {
            Bitmap b = makeThumb(f, maxPx);
            if (b != null) memCache.put(key, b);
            synchronized (thumbInFlight) { thumbInFlight.remove(key); }
            ui.post(() -> {
                if (b == null) return;
                if (key.equals(iv.getTag())) iv.setImageBitmap(b);
                for (CellRef r : cellRefs.values())
                    if (r.iv != null && key.equals(r.iv.getTag())) r.iv.setImageBitmap(b);
            });
        });
    }
    Bitmap makeThumb(File f, int maxPx) {
        try {
            String e = extOf(f).toLowerCase();
            if (e.equals("clip")) {
                byte[] png = clipPreviewPng(f);
                if (png == null) return null;
                return decodeScaled(png, maxPx);
            }
            if (Arrays.asList("png","jpg","jpeg","webp","gif","bmp").contains(e)) {
                BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                o.inSampleSize = sample(o.outWidth, o.outHeight, maxPx);
                o.inJustDecodeBounds = false;
                return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            }
            if (Arrays.asList("mp4","mov","mkv","webm","avi").contains(e)) {
                return ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(),
                        MediaStore.Video.Thumbnails.MINI_KIND);
            }
        } catch (Exception ignored) {}
        return null;
    }
    int sample(int w, int h, int max) {
        int s = 1; while (w / (s * 2) >= max && h / (s * 2) >= max) s *= 2; return s;
    }
    Bitmap decodeScaled(byte[] data, int maxPx) {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        o.inSampleSize = sample(o.outWidth, o.outHeight, maxPx);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    /**
     * .clip = CSFCHUNK container; the CHNKSQLi chunk is an embedded SQLite DB
     * whose CanvasPreview.ImageData is the canvas PNG (verified on Cat's
     * Baltan_Base_Pose.clip: 1500x1500 PNG). Extract that chunk to cache,
     * query it read-only, cache the PNG on disk keyed by path+mtime+size.
     */
    byte[] clipPreviewPng(File f) {
        File cacheDir = new File(getCacheDir(), "clipthumbs"); cacheDir.mkdirs();
        File cached = new File(cacheDir, sha(thumbKey(f)) + ".png");
        if (cached.isFile()) {
            try { return readAll(new FileInputStream(cached)); } catch (Exception ignored) {}
        }
        File tmpDb = null;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long dbOff = -1, dbLen = 0;
            byte[] head = new byte[(int) Math.min(f.length(), 64)];
            raf.readFully(head);
            // scan chunk headers: "CHNK" + 4-char type + 8-byte BE size
            long pos = 24; // after CSFCHUNK header (8 + 8 size + 8?)
            // Safer: scan for CHNKSQLi signature in first pass over chunk chain,
            // falling back to a byte scan.
            long[] found = findSqlChunk(raf, f.length());
            if (found == null) return null;
            dbOff = found[0]; dbLen = found[1];
            tmpDb = File.createTempFile("clip", ".db", getCacheDir());
            try (FileOutputStream out = new FileOutputStream(tmpDb)) {
                raf.seek(dbOff);
                byte[] buf = new byte[65536]; long left = dbLen;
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
    long[] findSqlChunk(RandomAccessFile raf, long len) throws IOException {
        // Walk chunks from offset 24: each "CHNK"+type(4)+size(8 BE), payload=size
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
        // fallback byte scan for the signature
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
    byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536]; int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close(); return o.toByteArray();
    }
    String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { return String.valueOf(s.hashCode()); }
    }
    Drawable folderIcon() { return textIcon("📁", 0xFF8A6D2F); }
    Drawable extIcon(File f) {
        String e = extOf(f).toUpperCase();
        return textIcon(e.isEmpty() ? "FILE" : e, e.equals("CLIP") ? PURPLE : 0xFF555555);
    }
    Drawable textIcon(String s, int bg) {
        return new Drawable() {
            public void draw(Canvas c) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(bg);
                c.drawRect(getBounds(), p);
                p.setColor(0xFFFFFFFF); p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(Math.min(getBounds().width(), getBounds().height()) * 0.28f);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                c.drawText(s, getBounds().centerX(),
                        getBounds().centerY() - (p.descent() + p.ascent()) / 2, p);
            }
            public void setAlpha(int a) {}
            public void setColorFilter(ColorFilter cf) {}
            public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    // ---------- actions ----------
    void onMovePaste() {
        if (moveMarked == null) {
            if (copyMarked != null) { toast("Copy is waiting — Paste it or cancel it in ⋮"); return; }
            if (selected.isEmpty()) { toast("Select files first"); return; }
            moveMarked = new ArrayList<>();
            for (String p : selected) moveMarked.add(new File(p));
            selected.clear();
            toast(moveMarked.size() + " marked to move — go to the new folder and tap Paste");
            updateSelectionUi();
            return;
        }
        ArrayList<File> src = moveMarked;
        if (pasteInto(src, false)) moveMarked = null;
        updateBar();
    }
    void onCopyPaste() {
        if (copyMarked == null) {
            if (moveMarked != null) { toast("Move is waiting — Paste it or cancel it in ⋮"); return; }
            if (selected.isEmpty()) { toast("Select files first"); return; }
            copyMarked = new ArrayList<>();
            for (String p : selected) copyMarked.add(new File(p));
            selected.clear();
            toast(copyMarked.size() + " marked to copy — go to the new folder and tap Paste");
            updateSelectionUi();
            return;
        }
        ArrayList<File> src = copyMarked;
        if (pasteInto(src, true)) copyMarked = null;
        updateBar();
    }
    // Returns true if paste started (marked set can be cleared).
    boolean pasteInto(final ArrayList<File> src, final boolean copy) {
        if (virtual || curDir == null) { toast("Open a folder to paste into"); return false; }
        if (inTrash()) { toast("Cannot paste into Trash"); return false; }
        final File dest = curDir;
        toast((copy ? "Copying " : "Moving ") + src.size() + " item(s)…");
        pool.execute(() -> {
            int ok = 0, fail = 0; StringBuilder errs = new StringBuilder();
            for (File s : src) {
                try {
                    boolean sameFolder = s.getParentFile() != null
                            && s.getParentFile().getAbsolutePath().equals(dest.getAbsolutePath());
                    if (!copy && sameFolder) { ok++; continue; } // move to itself = no-op
                    if (s.isDirectory() && (dest.getAbsolutePath().equals(s.getAbsolutePath())
                            || dest.getAbsolutePath().startsWith(s.getAbsolutePath() + "/"))) {
                        fail++; errs.append(s.getName()).append(" (into itself) "); continue;
                    }
                    // Copy into the same folder gets "name (1)" via uniqueDest,
                    // so the original is never overwritten.
                    File d = uniqueDest(dest, s.getName());
                    boolean done = copy ? copyRec(s, d) : moveFile(s, d);
                    if (done) ok++; else { fail++; errs.append(s.getName()).append(" "); }
                } catch (Exception e) { fail++; errs.append(s.getName()).append(" "); }
            }
            final int okF = ok, failF = fail; final String eF = errs.toString();
            ui.post(() -> {
                toast((copy ? "Copied " : "Moved ") + okF
                        + (failF > 0 ? " · failed " + failF + ": " + eF : ""));
                refresh();
            });
        });
        return true;
    }
    boolean copyRec(File s, File d) throws IOException {
        if (s.isDirectory()) {
            if (!d.mkdirs() && !d.isDirectory()) return false;
            File[] kids = s.listFiles(); boolean all = true;
            if (kids != null) for (File k : kids) {
                if (k.getName().startsWith(".")) continue;
                all &= copyRec(k, new File(d, k.getName()));
            }
            d.setLastModified(s.lastModified());
            return all;
        }
        try (InputStream in = new FileInputStream(s); OutputStream out = new FileOutputStream(d)) {
            byte[] b = new byte[1 << 16]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        if (d.length() != s.length()) { d.delete(); return false; }
        d.setLastModified(s.lastModified());
        return true;
    }
    boolean moveFile(File s, File d) throws IOException {
        if (s.renameTo(d)) return true;
        // cross-volume / fallback: copy then delete
        if (s.isDirectory()) {
            if (!d.mkdirs() && !d.isDirectory()) return false;
            File[] kids = s.listFiles(); boolean all = true;
            if (kids != null) for (File k : kids) all &= moveFile(k, new File(d, k.getName()));
            return all && s.delete();
        }
        try (InputStream in = new FileInputStream(s); OutputStream out = new FileOutputStream(d)) {
            byte[] b = new byte[1 << 16]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        if (d.length() != s.length()) { d.delete(); return false; }
        return s.delete();
    }
    File uniqueDest(File dir, String name) {
        File d = new File(dir, name);
        if (!d.exists()) return d;
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        for (int i = 1; ; i++) {
            d = new File(dir, base + " (" + i + ")" + ext);
            if (!d.exists()) return d;
        }
    }

    void onRename() {
        if (selected.size() != 1) { toast("Rename works when a single file is selected"); return; }
        File f = new File(selected.iterator().next());
        String name = f.getName();
        String ext = ""; String base = name;
        int dot = name.lastIndexOf('.');
        if (!f.isDirectory() && dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        EditText et = new EditText(this); et.setText(base); et.setSelection(base.length());
        et.setTextColor(TXT);
        final String extF = ext;
        new AlertDialog.Builder(this).setTitle("Rename" + (ext.isEmpty() ? "" : " (" + ext + " kept)"))
                .setView(et)
                .setPositiveButton("Rename", (di, w) -> {
                    String nn = et.getText().toString().trim();
                    if (nn.isEmpty() || nn.contains("/")) { toast("Invalid name"); return; }
                    File dest = new File(f.getParentFile(), nn + extF);
                    if (dest.exists()) { toast("A file with that name already exists"); return; }
                    if (f.renameTo(dest)) {
                        selected.clear(); selected.add(dest.getAbsolutePath());
                        toast("Renamed to " + dest.getName()); refresh();
                    } else toast("Rename failed");
                })
                .setNegativeButton("Cancel", null).show();
    }

    void onDelete() {
        if (selected.isEmpty()) return;
        ArrayList<File> sel = new ArrayList<>();
        for (String p : selected) sel.add(new File(p));
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(sel.size(), 8); i++) names.append("• ").append(sel.get(i).getName()).append("\n");
        if (sel.size() > 8) names.append("… and ").append(sel.size() - 8).append(" more\n");
        boolean perm = inTrash();
        // warning 1
        new AlertDialog.Builder(this)
                .setTitle(perm ? "Permanently delete?" : "Move to Trash?")
                .setMessage(sel.size() + " item(s):\n" + names
                        + (perm ? "\nThese are already in the Trash. Permanent deletion cannot be undone."
                                : "\nThey go to the Trash bin, not permanently deleted."))
                .setPositiveButton("Continue", (di, w) -> {
                    // warning 2
                    new AlertDialog.Builder(this)
                            .setTitle("Are you sure?")
                            .setMessage(perm ? "Permanently delete " + sel.size() + " item(s)? This cannot be undone."
                                    : "Move " + sel.size() + " item(s) to Trash?")
                            .setPositiveButton(perm ? "Delete forever" : "Move to Trash",
                                    (d2, w2) -> doDelete(sel, perm))
                            .setNegativeButton("Cancel", null).show();
                })
                .setNegativeButton("Cancel", null).show();
    }
    void doDelete(ArrayList<File> sel, boolean perm) {
        pool.execute(() -> {
            int ok = 0, fail = 0;
            for (File s : sel) {
                try {
                    if (perm) { if (deleteRec(s)) { new File(trashMeta(), s.getName() + ".txt").delete(); ok++; } else fail++; }
                    else {
                        trashDir().mkdirs(); trashMeta().mkdirs();
                        File d = uniqueDest(trashDir(), s.getName());
                        if (moveFile(s, d)) {
                            try (FileWriter fw = new FileWriter(new File(trashMeta(), d.getName() + ".txt"))) {
                                fw.write(s.getAbsolutePath());
                            } catch (Exception ignored) {}
                            ok++;
                        } else fail++;
                    }
                } catch (Exception e) { fail++; }
            }
            final int okF = ok, failF = fail;
            ui.post(() -> {
                selected.clear();
                toast((perm ? "Deleted " : "Moved to Trash ") + okF + (failF > 0 ? " · failed " + failF : ""));
                refresh();
            });
        });
    }
    boolean deleteRec(File f) {
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            if (k != null) for (File c : k) deleteRec(c);
        }
        return f.delete();
    }
    void onRestore() {
        if (selected.isEmpty()) return;
        ArrayList<File> sel = new ArrayList<>();
        for (String p : selected) sel.add(new File(p));
        pool.execute(() -> {
            int ok = 0, fail = 0;
            for (File s : sel) {
                try {
                    File meta = new File(trashMeta(), s.getName() + ".txt");
                    String orig = meta.isFile()
                            ? new String(readAll(new FileInputStream(meta)), StandardCharsets.UTF_8).trim() : "";
                    File dest = orig.isEmpty() ? uniqueDest(new File(root, "Documents"), s.getName())
                            : new File(orig);
                    if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                    if (dest.exists()) dest = uniqueDest(dest.getParentFile(), dest.getName());
                    if (moveFile(s, dest)) { meta.delete(); ok++; } else fail++;
                } catch (Exception e) { fail++; }
            }
            final int okF = ok, failF = fail;
            ui.post(() -> { selected.clear(); toast("Restored " + okF + (failF > 0 ? " · failed " + failF : "")); refresh(); });
        });
    }

    void onDots() {
        ArrayList<String> opts = new ArrayList<>();
        if (curDir != null && !virtual) {
            boolean is = favourites().contains(curDir.getAbsolutePath());
            opts.add(is ? "Remove this folder from Favourites" : "Add this folder to Favourites");
            opts.add("New folder here");
        }
        opts.add(grid ? "☰ List view" : "▦ Grid view");
        opts.add("Sort: Date" + (sort.equals("Date") ? (sortAsc ? " ↑" : " ↓") : ""));
        opts.add("Sort: Name" + (sort.equals("Name") ? (sortAsc ? " ↑" : " ↓") : ""));
        opts.add("Sort: Size" + (sort.equals("Size") ? (sortAsc ? " ↑" : " ↓") : ""));
        if (curDir != null && !virtual) opts.add("Open file location (Android Files)");
        if (moveMarked != null) opts.add("Cancel Move (" + moveMarked.size() + " marked)");
        if (copyMarked != null) opts.add("Cancel Copy (" + copyMarked.size() + " marked)");
        new AlertDialog.Builder(this).setTitle(curDir == null ? loc : curDir.getName())
                .setItems(opts.toArray(new String[0]), (di, w) -> {
                    String o = opts.get(w);
                    if (o.contains("Favourites")) {
                        ArrayList<String> favs = favourites();
                        if (favs.contains(curDir.getAbsolutePath())) favs.remove(curDir.getAbsolutePath());
                        else favs.add(curDir.getAbsolutePath());
                        saveFavourites(favs); toast("Favourites updated"); buildUiKeep();
                    } else if (o.equals("New folder here")) {
                        onNewFolder();
                    } else if (o.contains("view")) { grid = !grid; refresh(false); }
                    else if (o.startsWith("Sort:")) {
                        String s = o.substring(6, 10).trim();
                        if (sort.equals(s)) sortAsc = !sortAsc; else { sort = s; sortAsc = s.equals("Name"); }
                        refresh();
                    } else if (o.startsWith("Open file location")) { openFileLocation(curDir); }
                    else if (o.startsWith("Cancel Move")) { moveMarked = null; updateBar(); }
                    else if (o.startsWith("Cancel Copy")) { copyMarked = null; updateBar(); }
                }).show();
    }

    @Override public void onBackPressed() {
        if (goBack()) return;
        super.onBackPressed();
    }

    String extOf(File f) {
        String n = f.getName(); int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(d + 1) : "";
    }
    String fmtSize(long s) {
        if (s < 1024) return s + " B";
        if (s < 1024 * 1024) return String.format(Locale.ENGLISH, "%.0f KB", s / 1024.0);
        if (s < 1024L * 1024 * 1024) return String.format(Locale.ENGLISH, "%.1f MB", s / 1048576.0);
        return String.format(Locale.ENGLISH, "%.2f GB", s / 1073741824.0);
    }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
