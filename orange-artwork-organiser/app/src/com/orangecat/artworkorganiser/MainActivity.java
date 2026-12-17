package com.orangecat.artworkorganiser;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.LruCache;
import android.text.*;
import android.text.style.*;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.view.*;
import android.widget.*;

import org.json.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/**
 * Orange Artwork Organiser 0.03
 * 0.02: "Open file location" (same test feature as CSP Organiser 0.04):
 * artwork ☰ menu, notes preview button, and long-press in the inbuilt
 * explorer try to open the file's folder in Android's built-in file
 * explorer (DocumentsUI / Files via an external-storage document URI for
 * the parent folder), falling back to the system document picker at that
 * location, then to showing the path. No public Android API guarantees
 * highlighting the file itself, so this opens its folder. Long-press on
 * the main grid stays drag-to-rearrange, so it is not used there.
 * Directory only: project folders + references to artwork files in place
 * (nothing copied into the app). Grid of canvas thumbnails (.clip/.psd/images),
 * thumbnail-size slider, drag to rearrange, Drive-style sorting, notes that
 * follow the entry wherever it is moved, delete removes the directory entry
 * only (actual file untouched), double-tap opens in CSP / enters folder.
 */
public class MainActivity extends Activity {
    static final int BG = 0xFF242424, SIDE = 0xFF333333, CARD = 0xFF3D3D3D,
            TXT = 0xFFF2F2F2, MUT = 0xFFB8B8B8, ORANGE = 0xFFFF7900,
            PURPLE = 0xFF6C4AB6, SEL = 0xFF4A3A7A;
    int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    // ---------- data ----------
    static class Node {
        String id, parent, name, path = "", notes = "", notesHtml = "", notesSpans = "";
        boolean folder, urgent, awaiting;
        int order, urgentOrder, awaitingOrder;
        JSONArray checklist = new JSONArray(); // [{text,done}]
        String checklistKind = "";
        long created;
        Node() {}
        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("parent", parent); o.put("name", name);
            o.put("path", path); o.put("notes", notes); o.put("notesHtml", notesHtml);
            o.put("notesSpans", notesSpans); o.put("folder", folder);
            o.put("urgent", urgent); o.put("awaiting", awaiting);
            o.put("order", order); o.put("urgentOrder", urgentOrder);
            o.put("awaitingOrder", awaitingOrder); o.put("created", created);
            o.put("checklist", checklist); o.put("checklistKind", checklistKind);
            return o;
        }
        static Node fromJson(JSONObject o) {
            Node n = new Node();
            n.id = o.optString("id"); n.parent = o.optString("parent", "box");
            n.name = o.optString("name"); n.path = o.optString("path");
            n.notes = o.optString("notes"); n.notesHtml = o.optString("notesHtml");
            n.notesSpans = o.optString("notesSpans"); n.folder = o.optBoolean("folder");
            n.urgent = o.optBoolean("urgent"); n.awaiting = o.optBoolean("awaiting");
            n.order = o.optInt("order"); n.urgentOrder = o.optInt("urgentOrder");
            n.awaitingOrder = o.optInt("awaitingOrder"); n.created = o.optLong("created");
            JSONArray cl = o.optJSONArray("checklist");
            n.checklist = cl == null ? new JSONArray() : cl;
            n.checklistKind = o.optString("checklistKind");
            return n;
        }
        File file() { return path.isEmpty() ? null : new File(path); }
        String displayName() {
            if (folder) return name;
            File f = file();
            return f != null ? f.getName() : name;
        }
    }
    ArrayList<Node> nodes = new ArrayList<>();
    JSONArray templates = new JSONArray(); // [{id,name,items:[String]}]
    JSONArray widgets = new JSONArray();   // [{id,name,tabs:[{id,name,kind,items:[nodeId]}]}]
    String screen = "main"; // main|explorer|notes|progress|picker|widgetList|widgetEdit|tabContents
    boolean fromWidget = false;
    String curFolder = "box";
    String sort = "Manual"; boolean sortAsc = true;
    int thumbDp = 150;
    boolean grid = true;

    File root;
    LinearLayout content, crumbRow;
    TextView titleTv, sortTv;
    ScrollView contentScroll;
    final ExecutorService pool = Executors.newFixedThreadPool(3);
    final Handler ui = new Handler(Looper.getMainLooper());
    LruCache<String, Bitmap> memCache = new LruCache<>(64 * 1024) {
        protected int sizeOf(String k, Bitmap b) { return b.getByteCount() / 1024; }
    };

    File storeFile() { return new File(getFilesDir(), "artwork-organiser.json"); }
    void loadStore() {
        nodes.clear();
        try {
            if (storeFile().isFile()) {
                String s = new String(readAll(new FileInputStream(storeFile())), StandardCharsets.UTF_8);
                JSONObject rootO = new JSONObject(s);
                JSONArray a = rootO.optJSONArray("nodes");
                if (a != null) for (int i = 0; i < a.length(); i++)
                    nodes.add(Node.fromJson(a.getJSONObject(i)));
                JSONArray t = rootO.optJSONArray("templates");
                templates = t == null ? new JSONArray() : t;
                JSONArray w = rootO.optJSONArray("widgets");
                widgets = w == null ? new JSONArray() : w;
            }
        } catch (Exception ignored) {}
        SharedPreferences p = getSharedPreferences("art", MODE_PRIVATE);
        sort = p.getString("sort", "Manual"); sortAsc = p.getBoolean("sortAsc", true);
        thumbDp = p.getInt("thumbDp", 150); grid = p.getBoolean("grid", true);
    }
    void saveStore() {
        try {
            JSONArray a = new JSONArray();
            for (Node n : nodes) a.put(n.toJson());
            JSONObject o = new JSONObject(); o.put("nodes", a);
            o.put("templates", templates); o.put("widgets", widgets);
            try (FileWriter w = new FileWriter(storeFile())) { w.write(o.toString()); }
        } catch (Exception ignored) {}
        getSharedPreferences("art", MODE_PRIVATE).edit()
                .putString("sort", sort).putBoolean("sortAsc", sortAsc)
                .putInt("thumbDp", thumbDp).putBoolean("grid", grid).apply();
        updateWidgetsQuiet();
    }
    Node byId(String id) {
        for (Node n : nodes) if (n.id.equals(id)) return n;
        return null;
    }
    boolean isVirtual(String id) { return id.equals("__urgent") || id.equals("__awaiting"); }
    ArrayList<Node> children(String parent) {
        ArrayList<Node> out = new ArrayList<>();
        if (isVirtual(parent)) {
            for (Node n : nodes)
                if (parent.equals("__urgent") ? n.urgent : n.awaiting) out.add(n);
            out.sort(Comparator.comparingInt(
                    n -> parent.equals("__urgent") ? n.urgentOrder : n.awaitingOrder));
            return out;
        }
        for (Node n : nodes) if (n.parent.equals(parent)) out.add(n);
        Comparator<Node> cmp;
        switch (sort) {
            case "Name": cmp = Comparator.comparing(n -> n.displayName().toLowerCase()); break;
            case "Date": cmp = Comparator.comparingLong(this::nodeDate); break;
            case "Size": cmp = Comparator.comparingLong(this::nodeSize); break;
            default: cmp = Comparator.comparingInt(n -> n.order);
        }
        if (!sortAsc && !sort.equals("Manual")) cmp = cmp.reversed();
        final Comparator<Node> c = cmp;
        out.sort((a, b) -> {
            if (!sort.equals("Manual") && a.folder != b.folder) return a.folder ? -1 : 1;
            return c.compare(a, b);
        });
        return out;
    }
    long nodeDate(Node n) {
        if (!n.folder) { File f = n.file(); return f != null && f.exists() ? f.lastModified() : n.created; }
        long m = n.created;
        for (Node k : childrenRaw(n.id)) m = Math.max(m, nodeDate(k));
        return m;
    }
    long nodeSize(Node n) {
        if (!n.folder) { File f = n.file(); return f != null && f.exists() ? f.length() : 0; }
        long s = 0; for (Node k : childrenRaw(n.id)) s += nodeSize(k); return s;
    }
    ArrayList<Node> childrenRaw(String parent) {
        ArrayList<Node> out = new ArrayList<>();
        for (Node n : nodes) if (n.parent.equals(parent)) out.add(n);
        return out;
    }
    int countArtworks(String folderId) {
        int c = 0;
        for (Node k : childrenRaw(folderId)) c += k.folder ? countArtworks(k.id) : 1;
        return c;
    }
    boolean isDescendant(String id, String of) {
        String p = id;
        while (p != null && !p.equals("box")) {
            if (p.equals(of)) return true;
            Node n = byId(p); p = n == null ? null : n.parent;
        }
        return false;
    }
    String folderPathName(String id) {
        if (id.equals("box")) return "Box";
        ArrayList<String> parts = new ArrayList<>();
        String p = id;
        while (p != null && !p.equals("box")) {
            Node n = byId(p); if (n == null) break;
            parts.add(0, n.name); p = n.parent;
        }
        return "Box" + (parts.isEmpty() ? "" : " > " + String.join(" > ", parts));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = Environment.getExternalStorageDirectory();
        loadStore();
        if (!hasAccess()) { showPermission(); return; }
        buildMain();
        handleWidgetIntent(getIntent());
    }
    @Override protected void onResume() {
        super.onResume();
        if (content == null && hasAccess()) buildMain();
        else if (content != null && screen.equals("main")) render();
    }
    boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }
    void showPermission() {
        LinearLayout r = col(); r.setBackgroundColor(BG); r.setPadding(dp(24), dp(40), dp(24), dp(24));
        r.addView(tv("Orange Artwork Organiser 0.03", 24, ORANGE, true));
        r.addView(tv("\nThis app is a directory for your artworks — files stay where they are. "
                + "It needs \"All files access\" to browse, show canvas thumbnails and rename them.\n",
                16, TXT, false));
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

    // ---------- ui helpers ----------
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
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- main screen ----------
    void buildMainOld() {
        explorerOpen = false;
        LinearLayout main = col(); main.setBackgroundColor(BG);

        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(6), dp(6), dp(6), dp(2));
        Button ham = btn("☰", CARD); ham.setTextSize(18);
        ham.setOnClickListener(x -> appMenu());
        top.addView(ham);
        titleTv = tv("Orange Artwork Organiser 0.03", 17, ORANGE, true);
        top.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));
        Button gridBtn = btn(grid ? "▦" : "☰", CARD);
        gridBtn.setOnClickListener(x -> { grid = !grid; saveStore(); buildMain(); });
        top.addView(gridBtn);
        main.addView(top);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout actions = row(); actions.setPadding(dp(6), 0, dp(6), 0);
        Button add = btn("＋ Add Artwork", ORANGE);
        add.setOnClickListener(x -> openExplorer(false, null));
        Button create = btn("Create Project Folder", PURPLE);
        create.setOnClickListener(x -> createFolder());
        Button manage = btn("Manage Projects", PURPLE);
        manage.setOnClickListener(x -> manageProjects());
        actions.addView(add); actions.addView(create); actions.addView(manage);
        hs.addView(actions);
        main.addView(hs);

        crumbRow = row(); crumbRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbRow.setPadding(dp(12), dp(4), dp(8), dp(2));
        HorizontalScrollView chs = new HorizontalScrollView(this); chs.addView(crumbRow);
        main.addView(chs);

        LinearLayout sliderRow = row(); sliderRow.setGravity(Gravity.CENTER_VERTICAL);
        sliderRow.setPadding(dp(12), 0, dp(12), dp(4));
        sliderRow.addView(tv("▦", 13, MUT, false));
        SeekBar sb = new SeekBar(this);
        sb.setMax(170); sb.setProgress(thumbDp - 100);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                thumbDp = 100 + p;
                if (fromUser) render();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) { saveStore(); render(); }
        });
        sliderRow.addView(sb, new LinearLayout.LayoutParams(0, -2, 1));
        sliderRow.addView(tv("▦", 20, MUT, false));
        sortTv = tv("", 13, MUT, false);
        sortTv.setPadding(dp(10), 0, 0, 0);
        sortTv.setOnClickListener(x -> sortMenu());
        sliderRow.addView(sortTv);
        main.addView(sliderRow);

        content = col();
        contentScroll = new ScrollView(this); contentScroll.addView(content);
        main.addView(contentScroll, new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
        render();
    }

    void appMenuOld() {
        new AlertDialog.Builder(this).setTitle("Orange Artwork Organiser")
                .setItems(new String[]{"Add Artwork", "Create Project Folder",
                        "Manage Projects", "Sort…", grid ? "List view" : "Grid view"},
                        (di, w) -> {
                            if (w == 0) openExplorer(false, null);
                            else if (w == 1) createFolder();
                            else if (w == 2) manageProjects();
                            else if (w == 3) sortMenu();
                            else { grid = !grid; saveStore(); buildMain(); }
                        }).show();
    }
    void sortMenu() {
        String[] opts = {"Manual (drag order)", "Name", "Last modified", "Size"};
        new AlertDialog.Builder(this).setTitle("Sort by")
                .setItems(opts, (di, w) -> {
                    String s = w == 0 ? "Manual" : w == 1 ? "Name" : w == 2 ? "Date" : "Size";
                    if (sort.equals(s) && !s.equals("Manual")) sortAsc = !sortAsc;
                    else { sort = s; sortAsc = s.equals("Name"); }
                    saveStore(); render();
                }).show();
    }

    void renderOld() {
        if (content == null || explorerOpen) return;
        // breadcrumb: Box > Project folder > …
        crumbRow.removeAllViews();
        ArrayList<String[]> crumbs = new ArrayList<>();
        crumbs.add(new String[]{"box", "Box"});
        ArrayList<Node> chain = new ArrayList<>();
        String p = curFolder;
        while (p != null && !p.equals("box")) {
            Node n = byId(p); if (n == null) break;
            chain.add(0, n); p = n.parent;
        }
        for (Node n : chain) crumbs.add(new String[]{n.id, n.name});
        for (int i = 0; i < crumbs.size(); i++) {
            if (i > 0) crumbRow.addView(tv("  ›  ", 15, MUT, false));
            final String id = crumbs.get(i)[0];
            TextView t = tv(crumbs.get(i)[1], 15,
                    id.equals(curFolder) ? ORANGE : TXT, id.equals(curFolder));
            t.setSingleLine(true);
            t.setOnClickListener(x -> { curFolder = id; render(); });
            crumbRow.addView(t);
        }
        sortTv.setText("Sort: " + (sort.equals("Date") ? "Last modified" : sort)
                + (sort.equals("Manual") ? "" : sortAsc ? " ↑" : " ↓"));

        content.removeAllViews();
        ArrayList<Node> kids = children(curFolder);
        if (kids.isEmpty()) {
            content.addView(tv(curFolder.equals("box")
                    ? "\n  No artworks yet.\n  Tap Add Artwork, or Create Project Folder."
                    : "\n  This project folder is empty.\n  Tap Add Artwork to add into it.",
                    15, MUT, false));
            return;
        }
        if (grid) {
            int cols = Math.max(2, getResources().getDisplayMetrics().widthPixels / dp(thumbDp));
            LinearLayout rowL = null;
            for (int i = 0; i < kids.size(); i++) {
                if (i % cols == 0) { rowL = row(); content.addView(rowL); }
                rowL.addView(cell(kids.get(i), i), new LinearLayout.LayoutParams(0, -2, 1));
            }
            while (rowL != null && rowL.getChildCount() < cols)
                rowL.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        } else {
            for (int i = 0; i < kids.size(); i++) content.addView(listRow(kids.get(i), i));
        }
    }

    View cellOld(Node n, int index) {
        LinearLayout c = col();
        c.setPadding(dp(6), dp(8), dp(6), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD); bg.setCornerRadius(dp(12));
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); c.setLayoutParams(lp);
        c.setTag(n.id);

        FrameLayout fr = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        int thumbH = dp((int) (thumbDp * 0.82f));
        fr.addView(iv, new FrameLayout.LayoutParams(-1, thumbH));
        if (n.folder) {
            TextView badge = tv("📁 " + countArtworks(n.id), 13, 0xFFFFFFFF, true);
            badge.setShadowLayer(4, 0, 0, 0xFF000000);
            badge.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2);
            bp.gravity = Gravity.BOTTOM | Gravity.START;
            fr.addView(badge, bp);
        }
        if (!n.notes.trim().isEmpty()) {
            TextView badge = tv("📝", 15, ORANGE, true);
            badge.setShadowLayer(4, 0, 0, 0xFF000000);
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2);
            bp.gravity = Gravity.TOP | Gravity.END; bp.setMargins(0, dp(2), dp(4), 0);
            fr.addView(badge, bp);
        }
        c.addView(fr, new LinearLayout.LayoutParams(-1, thumbH));
        loadNodeThumb(n, iv);

        LinearLayout under = row(); under.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = tv(n.displayName(), 13, TXT, false);
        name.setMaxLines(2); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        under.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView ham = tv("☰", 17, MUT, true);
        ham.setPadding(dp(8), dp(2), dp(2), dp(2));
        ham.setOnClickListener(x -> nodeMenu(n));
        under.addView(ham);
        c.addView(under);
        attachGestures(c, n, index);
        return c;
    }
    View listRowOld(Node n, int index) {
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(6), dp(8), dp(6));
        r.setTag(n.id);
        ImageView iv = new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        int s = dp(Math.max(48, thumbDp / 2));
        r.addView(iv, new LinearLayout.LayoutParams(s, s));
        loadNodeThumb(n, iv);
        LinearLayout tx = col(); tx.setPadding(dp(10), 0, 0, 0);
        tx.addView(tv(n.displayName() + (!n.notes.trim().isEmpty() ? "  📝" : ""), 15, TXT, false));
        tx.addView(tv(n.folder ? countArtworks(n.id) + " artwork(s)"
                : extOf(n.file()).toUpperCase() + "  ·  " + fmtSize(nodeSize(n)) + "  ·  "
                + new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(new Date(nodeDate(n))),
                12, MUT, false));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        TextView ham = tv("☰", 18, MUT, true);
        ham.setPadding(dp(10), dp(4), dp(4), dp(4));
        ham.setOnClickListener(x -> nodeMenu(n));
        r.addView(ham);
        attachGestures(r, n, index);
        return r;
    }

    // tap = notes (artwork) / select info (folder); double-tap = open CSP / enter;
    // long-press + drag = rearrange (drop held over a folder moves into it)
    Node dragNode = null; View dragView = null;
    long dragHoverSince = 0; String dragHoverFolder = null;
    void attachGestures(View v, Node n, int index) {
        GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            public boolean onDown(MotionEvent e) { return true; }
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (n.folder) folderInfo(n); else notesDialog(n);
                return true;
            }
            public boolean onDoubleTap(MotionEvent e) {
                if (n.folder) { curFolder = n.id; render(); }
                else openArtwork(n);
                return true;
            }
            public void onLongPress(MotionEvent e) {
                dragNode = n; dragView = v;
                v.setAlpha(0.55f); v.bringToFront();
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                if (!sort.equals("Manual")) {
                    // freeze current order as the manual order, then drag in it
                    ArrayList<Node> kids = children(curFolder);
                    for (int i = 0; i < kids.size(); i++) kids.get(i).order = i;
                    sort = "Manual"; saveStore();
                }
                toast("Drag to rearrange" + " — hold over a folder to move into it");
            }
        });
        v.setOnTouchListener((view, e) -> {
            if (dragNode == n && dragView == v) {
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    dragMove(e.getRawX(), e.getRawY());
                    return true;
                }
                if (e.getAction() == MotionEvent.ACTION_UP
                        || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    dragEnd(e.getRawX(), e.getRawY());
                    return true;
                }
            }
            boolean handled = gd.onTouchEvent(e);
            if (e.getAction() == MotionEvent.ACTION_UP && dragNode == null) {
                // let ScrollView scroll normally for non-drag touches
            }
            return handled || e.getAction() == MotionEvent.ACTION_DOWN;
        });
    }
    View cellAt(float rawX, float rawY) {
        int[] loc = new int[2];
        content.getLocationOnScreen(loc);
        float x = rawX - loc[0], y = rawY - loc[1];
        for (int i = 0; i < content.getChildCount(); i++) {
            View rowV = content.getChildAt(i);
            if (rowV instanceof LinearLayout && grid) {
                LinearLayout rl = (LinearLayout) rowV;
                for (int j = 0; j < rl.getChildCount(); j++) {
                    View c = rl.getChildAt(j);
                    if (c.getTag() == null) continue;
                    if (x >= rowV.getLeft() + c.getLeft() && x <= rowV.getLeft() + c.getRight()
                            && y >= rowV.getTop() + c.getTop() && y <= rowV.getTop() + c.getBottom())
                        return c;
                }
            } else if (rowV.getTag() != null) {
                if (x >= rowV.getLeft() && x <= rowV.getRight()
                        && y >= rowV.getTop() && y <= rowV.getBottom()) return rowV;
            }
        }
        return null;
    }
    void dragMove(float rawX, float rawY) {
        View over = cellAt(rawX, rawY);
        if (over == null || over == dragView) { dragHoverFolder = null; return; }
        Node target = byId((String) over.getTag());
        if (target == null || target == dragNode) return;
        if (target.folder && !isDescendant(target.id, dragNode.id)) {
            if (!target.id.equals(dragHoverFolder)) {
                dragHoverFolder = target.id; dragHoverSince = System.currentTimeMillis();
            }
            return; // dwell handled on drop
        }
        dragHoverFolder = null;
        // live rearrange: swap orders along the way
        ArrayList<Node> kids = children(curFolder);
        int from = kids.indexOf(dragNode), to = kids.indexOf(target);
        if (from < 0 || to < 0 || from == to) return;
        kids.remove(from); kids.add(to, dragNode);
        for (int i = 0; i < kids.size(); i++) kids.get(i).order = i;
        saveStore();
        Node keep = dragNode;
        render();
        // rebind drag view to the re-rendered cell
        dragNode = keep;
        dragView = findCellView(keep.id);
        if (dragView != null) {
            dragView.setAlpha(0.55f);
            if (dragView.getParent() != null)
                dragView.getParent().requestDisallowInterceptTouchEvent(true);
        }
    }
    View findCellView(String id) {
        for (int i = 0; i < content.getChildCount(); i++) {
            View rowV = content.getChildAt(i);
            if (id.equals(rowV.getTag())) return rowV;
            if (rowV instanceof LinearLayout) {
                LinearLayout rl = (LinearLayout) rowV;
                for (int j = 0; j < rl.getChildCount(); j++)
                    if (id.equals(rl.getChildAt(j).getTag())) return rl.getChildAt(j);
            }
        }
        return null;
    }
    void dragEnd(float rawX, float rawY) {
        View over = cellAt(rawX, rawY);
        Node dragged = dragNode;
        if (dragView != null) dragView.setAlpha(1f);
        dragNode = null; dragView = null;
        if (over != null && dragged != null) {
            Node target = byId((String) over.getTag());
            if (target != null && target.folder && target != dragged
                    && target.id.equals(dragHoverFolder)
                    && System.currentTimeMillis() - dragHoverSince > 650
                    && !isDescendant(target.id, dragged.id)) {
                dragged.parent = target.id;
                dragged.order = childrenRaw(target.id).size();
                saveStore();
                toast("Moved into " + target.name + " (notes kept)");
            }
        }
        dragHoverFolder = null;
        saveStore(); render();
    }

    // ---------- actions ----------
    String newId() { return UUID.randomUUID().toString(); }
    void createFolder() {
        EditText et = new EditText(this); et.setHint("Project folder name");
        new AlertDialog.Builder(this).setTitle("Create Project Folder").setView(et)
                .setPositiveButton("Create", (di, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) { toast("Name needed"); return; }
                    Node n = new Node();
                    n.id = newId(); n.folder = true; n.name = name;
                    n.parent = addParent(); n.created = System.currentTimeMillis();
                    n.order = childrenRaw(addParent()).size();
                    nodes.add(n); saveStore(); render();
                    toast("Created " + name);
                }).setNegativeButton("Cancel", null).show();
    }
    ArrayList<Node> allFolders() {
        ArrayList<Node> out = new ArrayList<>();
        for (Node n : nodes) if (n.folder) out.add(n);
        out.sort(Comparator.comparing(n -> folderPathName(n.id).toLowerCase()));
        return out;
    }
    void manageProjects() {
        ArrayList<Node> folders = allFolders();
        if (folders.isEmpty()) { toast("No project folders yet"); return; }
        String[] labels = new String[folders.size()];
        for (int i = 0; i < folders.size(); i++)
            labels[i] = folderPathName(folders.get(i).id)
                    + "  (" + countArtworks(folders.get(i).id) + ")";
        new AlertDialog.Builder(this).setTitle("Manage Projects")
                .setItems(labels, (di, w) -> {
                    Node f = folders.get(w);
                    new AlertDialog.Builder(this).setTitle(folderPathName(f.id))
                            .setItems(new String[]{"Open", "Rename", "Move to…",
                                    "Delete from directory"}, (d2, w2) -> {
                                if (w2 == 0) { curFolder = f.id; render(); }
                                else if (w2 == 1) renameNode(f);
                                else if (w2 == 2) moveNodeMenu(f);
                                else deleteNode(f);
                            }).show();
                }).show();
    }
    void folderInfo(Node n) {
        new AlertDialog.Builder(this).setTitle(n.name)
                .setMessage(folderPathName(n.id) + "\n" + countArtworks(n.id)
                        + " artwork(s)\n\nDouble-tap to enter.")
                .setPositiveButton("Enter", (di, w) -> { curFolder = n.id; render(); })
                .setNeutralButton("☰ Menu", (di, w) -> nodeMenu(n))
                .setNegativeButton("Close", null).show();
    }
    void nodeMenuOld(Node n) {
        ArrayList<String> opts = new ArrayList<>();
        if (n.folder) { opts.add("Enter"); opts.add("Rename"); }
        else { opts.add("Notes"); opts.add("Open"); opts.add("Open file location"); opts.add("Rename file"); }
        opts.add("Move to…");
        if (!n.folder && (n.file() == null || !n.file().exists())) opts.add("Locate file…");
        opts.add("Delete from directory");
        new AlertDialog.Builder(this).setTitle(n.displayName())
                .setItems(opts.toArray(new String[0]), (di, w) -> {
                    String o = opts.get(w);
                    switch (o) {
                        case "Enter": curFolder = n.id; render(); break;
                        case "Notes": notesDialog(n); break;
                        case "Open": openArtwork(n); break;
                        case "Open file location":
                            if (n.file() == null) toast("No file location for this entry");
                            else openFileLocation(n.file());
                            break;
                        case "Rename": case "Rename file": renameNode(n); break;
                        case "Move to…": moveNodeMenu(n); break;
                        case "Locate file…": openExplorer(true, n); break;
                        case "Delete from directory": deleteNode(n); break;
                    }
                }).show();
    }
    void renameNode(Node n) {
        if (n.folder) {
            EditText et = new EditText(this); et.setText(n.name); et.setSelection(n.name.length());
            new AlertDialog.Builder(this).setTitle("Rename project folder").setView(et)
                    .setPositiveButton("Rename", (di, w) -> {
                        String name = et.getText().toString().trim();
                        if (name.isEmpty()) { toast("Name needed"); return; }
                        n.name = name; saveStore(); render();
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        File f = n.file();
        if (f == null || !f.exists()) { toast("File not found — Locate file first"); return; }
        String name = f.getName(), ext = "", base = name;
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        EditText et = new EditText(this); et.setText(base); et.setSelection(base.length());
        final String extF = ext;
        new AlertDialog.Builder(this).setTitle("Rename file (" + ext + " kept)").setView(et)
                .setPositiveButton("Rename", (di, w) -> {
                    String nn = et.getText().toString().trim();
                    if (nn.isEmpty() || nn.contains("/")) { toast("Invalid name"); return; }
                    File dest = new File(f.getParentFile(), nn + extF);
                    if (dest.exists()) { toast("A file with that name already exists"); return; }
                    if (f.renameTo(dest)) {
                        n.path = dest.getAbsolutePath(); n.name = dest.getName();
                        saveStore(); render(); toast("Renamed to " + dest.getName());
                    } else toast("Rename failed");
                }).setNegativeButton("Cancel", null).show();
    }
    void moveNodeMenu(Node n) {
        ArrayList<String> ids = new ArrayList<>(); ArrayList<String> labels = new ArrayList<>();
        ids.add("box"); labels.add("Box");
        for (Node f : allFolders()) {
            if (f == n || isDescendant(f.id, n.id)) continue;
            ids.add(f.id); labels.add(folderPathName(f.id));
        }
        new AlertDialog.Builder(this).setTitle("Move " + n.displayName() + " to…")
                .setItems(labels.toArray(new String[0]), (di, w) -> {
                    n.parent = ids.get(w);
                    n.order = childrenRaw(n.parent).size();
                    saveStore(); render();
                    toast("Moved to " + labels.get(w) + " (notes kept)");
                }).show();
    }
    void deleteNode(Node n) {
        String msg = n.folder
                ? "Remove project folder \"" + n.name + "\" and its directory entries?\n\n"
                        + "Actual artwork files are NOT deleted."
                : "Remove \"" + n.displayName() + "\" from the directory?\n\n"
                        + "The actual file is NOT deleted:\n" + n.path;
        new AlertDialog.Builder(this).setTitle("Delete from directory")
                .setMessage(msg)
                .setPositiveButton("Delete", (di, w) -> {
                    removeRecursive(n.id);
                    if (curFolder.equals(n.id) || isDescendant(curFolder, n.id))
                        curFolder = n.parent;
                    saveStore(); render();
                    toast("Removed from directory (file untouched)");
                }).setNegativeButton("Cancel", null).show();
    }
    void removeRecursive(String id) {
        for (Node k : childrenRaw(id)) removeRecursive(k.id);
        nodes.removeIf(n -> n.id.equals(id));
        stripFromTabs(id);
    }
    void notesDialogOld(Node n) {
        LinearLayout c = col(); c.setPadding(dp(14), dp(8), dp(14), dp(8));
        ImageView iv = new ImageView(this); iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        c.addView(iv, new LinearLayout.LayoutParams(-1, dp(300)));
        loadNodeThumbBig(n, iv);
        File f = n.file();
        c.addView(tv(n.displayName() + "\n" + n.path
                + (f != null && f.exists() ? "\n" + fmtSize(f.length()) : "\n⚠ File not found"),
                13, MUT, false));
        Button locBtn = btn("Open file location", PURPLE);
        c.addView(locBtn); // listener set below, once the notes field exists
        c.addView(tv("\nNotes", 15, TXT, true));
        EditText et = new EditText(this);
        et.setText(n.notes); et.setHint("Notes…");
        et.setMinLines(3); et.setGravity(Gravity.TOP);
        c.addView(et);
        locBtn.setOnClickListener(x -> {
            n.notes = et.getText().toString(); saveStore(); render();
            if (n.file() == null) toast("No file location for this entry");
            else openFileLocation(n.file());
        });
        TextView todo = tv("\nTo-do list — coming soon\nProgress list — coming soon", 13, MUT, false);
        c.addView(todo);
        ScrollView sv = new ScrollView(this); sv.addView(c);
        AlertDialog d = new AlertDialog.Builder(this).setView(sv)
                .setPositiveButton("Save notes", (di, w) -> {
                    n.notes = et.getText().toString(); saveStore(); render();
                    toast("Notes saved");
                })
                .setNeutralButton("Open", (di, w) -> {
                    n.notes = et.getText().toString(); saveStore();
                    openArtwork(n);
                })
                .setNegativeButton("Close", (di, w) -> {
                    n.notes = et.getText().toString(); saveStore(); render();
                }).create();
        d.setOnCancelListener(di -> { n.notes = et.getText().toString(); saveStore(); render(); });
        d.show();
    }
    void openArtworkOld(Node n) {
        File f = n.file();
        if (f == null || !f.exists()) { toast("File not found — ☰ → Locate file"); return; }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(FileServeProvider.uriFor(f), mimeOf(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            String e = extOf(f).toLowerCase();
            if (e.equals("clip")) {
                for (String pkg : new String[]{"jp.co.celsys.clipstudiopaint",
                        "jp.co.celsys.clipstudiopaint.galaxystore"}) {
                    try {
                        getPackageManager().getPackageInfo(pkg, 0);
                        i.setPackage(pkg);
                        startActivity(i);
                        return;
                    } catch (Exception ignored) {}
                }
            }
            startActivity(Intent.createChooser(i, "Open " + f.getName()));
        } catch (Exception ex) { toast("No app can open this file"); }
    }
    /**
     * Test feature (0.02, same as CSP Organiser 0.04): open the folder
     * containing f in Android's built-in file explorer. Android has no
     * public API to open Files / My Files highlighting a file, so try,
     * in order:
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
        if (e.equals("clip")) return "image/vnd.clip";
        if (e.equals("psd")) return "image/vnd.adobe.photoshop";
        String m = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m == null ? "*/*" : m;
    }

    // ---------- inbuilt explorer (Add Artwork / Locate) ----------
    boolean explorerOpen = false;
    boolean locateMode = false; Node locateNode = null;
    File exDir; String exLoc = "Clip Studio"; boolean exVirtual = false;
    ArrayList<File> exItems = new ArrayList<>();
    LinkedHashSet<String> exSelected = new LinkedHashSet<>();
    LinearLayout exContent, exSidebar; TextView exPath, exSel;
    int exGen = 0;
    static final HashSet<String> ART_EXT = new HashSet<>(Arrays.asList(
            "clip", "psd", "jpg", "jpeg", "png", "webp", "gif", "bmp", "tif", "tiff", "heic", "heif"));

    void openExplorer(boolean locate, Node node) {
        locateMode = locate; locateNode = node;
        explorerOpen = true; exSelected.clear(); exNavStack.clear();
        File cs = new File(root, "Documents/Clip Studio");
        if (cs.isDirectory()) { exLoc = "Clip Studio"; exDir = cs; exVirtual = false; }
        else { exLoc = "Documents"; exDir = new File(root, "Documents"); exVirtual = false; }
        buildExplorer(); refreshExplorer();
    }
    boolean exWide() {
        return getResources().getDisplayMetrics().widthPixels
                >= getResources().getDisplayMetrics().heightPixels
                || getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density >= 600;
    }
    void buildExplorerOld() {
        boolean wide = exWide();
        LinearLayout main = col(); main.setBackgroundColor(BG);
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(6), dp(2));
        top.addView(tv(locateMode ? "Locate file" : "Add Artwork", 17, ORANGE, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        Button cancel = btn("Cancel", CARD);
        cancel.setOnClickListener(x -> buildMain());
        Button addBtn = btn(locateMode ? "Use selected" : "Add Selected", ORANGE);
        addBtn.setOnClickListener(x -> explorerDone());
        top.addView(cancel); top.addView(addBtn);
        main.addView(top);

        LinearLayout sub = row(); sub.setGravity(Gravity.CENTER_VERTICAL);
        sub.setPadding(dp(12), 0, dp(8), dp(4));
        exPath = tv("", 13, MUT, false); exPath.setSingleLine(true);
        exPath.setEllipsize(android.text.TextUtils.TruncateAt.START);
        sub.addView(exPath, new LinearLayout.LayoutParams(0, -2, 1));
        exSel = tv("", 13, ORANGE, true); sub.addView(exSel);
        Button all = btn("Select All", CARD);
        all.setOnClickListener(x -> {
            if (!locateMode) for (File f : exItems) if (f.isFile()) exSelected.add(f.getAbsolutePath());
            renderExplorer();
        });
        Button clr = btn("Clear", CARD);
        clr.setOnClickListener(x -> { exSelected.clear(); renderExplorer(); });
        sub.addView(all); sub.addView(clr);
        main.addView(sub);

        LinearLayout body = wide ? row() : col();
        exSidebar = wide ? col() : row();
        exSidebar.setBackgroundColor(SIDE);
        if (wide) {
            ScrollView ss = new ScrollView(this); ss.addView(exSidebar);
            body.addView(ss, new LinearLayout.LayoutParams(dp(190), -1));
        } else {
            HorizontalScrollView hs = new HorizontalScrollView(this); hs.addView(exSidebar);
            body.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        }
        exContent = col();
        ScrollView cs = new ScrollView(this); cs.addView(exContent);
        body.addView(cs, new LinearLayout.LayoutParams(-1, -1, 1));
        main.addView(body, new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
        buildExSidebar(wide);
        refreshExplorer();
    }
    String[] exLocs() {
        return new String[]{"Recent items", "Clip Studio", "Documents", "Downloads", "Internal storage"};
    }
    File exLocDir(String l) {
        switch (l) {
            case "Clip Studio": return new File(root, "Documents/Clip Studio");
            case "Documents": return new File(root, "Documents");
            case "Downloads": return new File(root, "Download");
            default: return root;
        }
    }
    void buildExSidebarOld(boolean wide) {
        exSidebar.removeAllViews();
        if (wide) {
            TextView h = tv("Open", 20, TXT, true);
            h.setPadding(dp(14), dp(12), dp(8), dp(8)); exSidebar.addView(h);
        }
        for (String l : exLocs()) {
            if (l.equals("Clip Studio") && !exLocDir(l).isDirectory()) continue;
            TextView t = tv("📁 " + l, 15, l.equals(exLoc) ? ORANGE : TXT, l.equals(exLoc));
            t.setPadding(dp(14), dp(11), dp(14), dp(11)); t.setSingleLine(true);
            t.setOnClickListener(x -> {
                exLoc = l; exSelected.clear();
                exVirtual = l.equals("Recent items");
                exDir = exVirtual ? null : exLocDir(l);
                buildExSidebar(wide); refreshExplorer();
            });
            exSidebar.addView(t);
        }
    }
    void refreshExplorerOld() {
        exPath.setText(exVirtual ? "Recent artworks (Documents + Downloads)"
                : exDir == null ? exLoc
                : exDir.getAbsolutePath().replace(root.getAbsolutePath(), "Internal storage"));
        final int gen = ++exGen;
        exContent.removeAllViews();
        exContent.addView(tv("  Loading…", 15, MUT, false));
        pool.execute(() -> {
            ArrayList<File> list = loadExItems();
            ui.post(() -> { if (gen == exGen && explorerOpen) { exItems = list; renderExplorer(); } });
        });
    }
    ArrayList<File> loadExItemsOld() {
        ArrayList<File> out = new ArrayList<>();
        if (exVirtual) {
            collectArt(new File(root, "Documents"), 0, out);
            collectArt(new File(root, "Download"), 0, out);
            out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            if (out.size() > 300) out = new ArrayList<>(out.subList(0, 300));
            return out;
        }
        if (exDir == null) return out;
        File[] fs = exDir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory() || ART_EXT.contains(extOf(f).toLowerCase())) out.add(f);
        }
        out.sort((a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return Long.compare(b.lastModified(), a.lastModified());
        });
        return out;
    }
    void collectArt(File d, int depth, ArrayList<File> out) {
        if (depth > 4 || out.size() > 3000 || d == null) return;
        File[] fs = d.listFiles(); if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) { if (!f.getName().startsWith(".")) collectArt(f, depth + 1, out); }
            else if (ART_EXT.contains(extOf(f).toLowerCase())) out.add(f);
        }
    }
    void renderExplorerOld() {
        if (!explorerOpen) return;
        exSel.setText(exSelected.isEmpty() ? "" : "Selected: " + exSelected.size());
        exContent.removeAllViews();
        if (exItems.isEmpty()) {
            exContent.addView(tv("\n  No artworks here.", 15, MUT, false));
            return;
        }
        int cols = Math.max(2, getResources().getDisplayMetrics().widthPixels / dp(150));
        LinearLayout rowL = null;
        for (int i = 0; i < exItems.size(); i++) {
            if (i % cols == 0) { rowL = row(); exContent.addView(rowL); }
            rowL.addView(exCell(exItems.get(i)), new LinearLayout.LayoutParams(0, -2, 1));
        }
        while (rowL != null && rowL.getChildCount() < cols)
            rowL.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
    }
    View exCellOld(File f) {
        boolean sel = exSelected.contains(f.getAbsolutePath());
        LinearLayout c = col(); c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(6), dp(8), dp(6), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(sel ? SEL : CARD); bg.setCornerRadius(dp(12));
        if (sel) bg.setStroke(dp(2), ORANGE);
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); c.setLayoutParams(lp);
        FrameLayout fr = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        fr.addView(iv, new FrameLayout.LayoutParams(-1, dp(120)));
        TextView circle = tv(sel ? "●" : "○", 20, sel ? ORANGE : 0xFFFFFFFF, true);
        circle.setShadowLayer(3, 0, 0, 0xFF000000);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2);
        cp.gravity = Gravity.TOP | Gravity.START; cp.setMargins(dp(4), 0, 0, 0);
        fr.addView(circle, cp);
        c.addView(fr, new LinearLayout.LayoutParams(-1, dp(120)));
        TextView name = tv(f.getName(), 13, TXT, false);
        name.setGravity(Gravity.CENTER); name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(name);
        TextView meta = tv(f.isDirectory() ? "Folder" : extOf(f).toUpperCase() + "  " + fmtSize(f.length()),
                11, MUT, false);
        meta.setGravity(Gravity.CENTER); c.addView(meta);
        loadThumb(f, iv, 360);
        c.setOnLongClickListener(x -> { openFileLocation(f); return true; });
        c.setOnClickListener(x -> {
            if (f.isDirectory()) {
                exDir = f; exVirtual = false;
                if (exLoc.equals("Recent items")) exLoc = "Internal storage";
                exSelected.clear(); buildExSidebar(exWide()); refreshExplorer();
            } else {
                String p = f.getAbsolutePath();
                if (locateMode) { exSelected.clear(); exSelected.add(p); }
                else if (exSelected.contains(p)) exSelected.remove(p);
                else exSelected.add(p);
                renderExplorer();
            }
        });
        return c;
    }
    void explorerDone() {
        if (exSelected.isEmpty()) { toast("Select artwork first"); return; }
        if (locateMode && locateNode != null) {
            File f = new File(exSelected.iterator().next());
            locateNode.path = f.getAbsolutePath(); locateNode.name = f.getName();
            saveStore(); buildMain();
            toast("Relinked: " + f.getName() + " (notes/progress/status kept)");
            return;
        }
        int added = 0, moved = 0;
        for (String p : exSelected) {
            Node existing = null;
            for (Node n : nodes) if (!n.folder && n.path.equals(p)) { existing = n; break; }
            if (existing != null) {
                if (!existing.parent.equals(addParent())) {
                    existing.parent = addParent();
                    existing.order = childrenRaw(addParent()).size();
                    moved++;
                }
                continue;
            }
            Node n = new Node();
            n.id = newId(); n.folder = false; n.path = p;
            n.name = new File(p).getName();
            n.parent = addParent(); n.created = System.currentTimeMillis();
            n.order = childrenRaw(addParent()).size();
            nodes.add(n); added++;
        }
        saveStore(); buildMain();
        toast("Added " + added + (moved > 0 ? " · moved existing " + moved + " (notes kept)" : ""));
    }

    // ---------- thumbnails ----------
    void loadNodeThumb(Node n, ImageView iv) { loadNodeThumb(n, iv, 420); }
    void loadNodeThumbBig(Node n, ImageView iv) { loadNodeThumb(n, iv, 900); }
    void loadNodeThumb(Node n, ImageView iv, int maxPx) {
        if (n.folder) {
            Node first = firstArtwork(n.id);
            if (first == null) { iv.setImageDrawable(folderIcon()); return; }
            loadThumb(first.file(), iv, maxPx);
            return;
        }
        File f = n.file();
        if (f == null || !f.exists()) { iv.setImageDrawable(textIcon("?", 0xFF7A3A3A)); return; }
        loadThumb(f, iv, maxPx);
    }
    Node firstArtwork(String folderId) {
        for (Node k : children(folderId)) {
            if (!k.folder && k.file() != null && k.file().exists()) return k;
        }
        for (Node k : children(folderId)) {
            if (k.folder) { Node r = firstArtwork(k.id); if (r != null) return r; }
        }
        return null;
    }
    String thumbKey(File f) { return f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length(); }
    void loadThumb(File f, ImageView iv, int maxPx) {
        if (f == null) { iv.setImageDrawable(textIcon("?", 0xFF555555)); return; }
        if (f.isDirectory()) { iv.setImageDrawable(folderIcon()); return; }
        String key = thumbKey(f) + "@" + maxPx;
        Bitmap hit = memCache.get(key);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(extIcon(f));
        iv.setTag(key);
        pool.execute(() -> {
            Bitmap b = makeThumb(f, maxPx);
            if (b != null) memCache.put(key, b);
            ui.post(() -> { if (key.equals(iv.getTag()) && b != null) iv.setImageBitmap(b); });
        });
    }
    Bitmap makeThumb(File f, int maxPx) {
        if (true) return ThumbUtil.makeThumb(this, f, maxPx);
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
    Bitmap swapRB(Bitmap b) {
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

    /** .clip canvas preview: CHNKSQLi embedded SQLite -> CanvasPreview.ImageData PNG. */
    byte[] clipPreviewPng(File f) {
        File cacheDir = new File(getCacheDir(), "clipthumbs"); cacheDir.mkdirs();
        File cached = new File(cacheDir, sha(thumbKey(f)) + ".png");
        if (cached.isFile()) {
            try { return readAll(new FileInputStream(cached)); } catch (Exception ignored) {}
        }
        File tmpDb = null;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long[] found = findSqlChunk(raf, f.length());
            if (found == null) return null;
            tmpDb = File.createTempFile("clip", ".db", getCacheDir());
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
    long[] findSqlChunk(RandomAccessFile raf, long len) throws IOException {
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
    byte[] psdThumbnailJpeg(File f) {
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
    long readU32(RandomAccessFile raf, long pos) throws IOException {
        raf.seek(pos);
        return raf.readInt() & 0xffffffffL;
    }
    /** PSD composite fallback: 8-bit RGB/grey, raw or PackBits RLE, downscaled. */
    Bitmap psdComposite(File f, int maxPx) {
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
    int readBE32(byte[] b, int o) {
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16)
                | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }
    byte[] unpackBits(byte[] enc, int w) {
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
        String e = f == null ? "" : extOf(f).toUpperCase();
        return textIcon(e.isEmpty() ? "FILE" : e,
                e.equals("CLIP") ? PURPLE : e.equals("PSD") ? 0xFF2A5A8A : 0xFF555555);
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

    public void onBackPressedOld() {
        if (explorerOpen) {
            if (!exVirtual && exDir != null && !exDir.equals(root)
                    && exDir.getParentFile() != null) {
                exDir = exDir.getParentFile(); refreshExplorer(); return;
            }
            buildMain(); return;
        }
        if (!curFolder.equals("box")) {
            Node n = byId(curFolder);
            curFolder = n == null ? "box" : n.parent;
            render(); return;
        }
        super.onBackPressed();
    }
    String extOf(File f) {
        if (f == null) return "";
        String n = f.getName(); int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(d + 1) : "";
    }
    String fmtSize(long s) {
        if (s < 1024) return s + " B";
        if (s < 1024 * 1024) return String.format(Locale.ENGLISH, "%.0f KB", s / 1024.0);
        if (s < 1024L * 1024 * 1024) return String.format(Locale.ENGLISH, "%.1f MB", s / 1048576.0);
        return String.format(Locale.ENGLISH, "%.2f GB", s / 1073741824.0);
    }

    // ---------- 0.03 helpers ----------
    String addParent() { return isVirtual(curFolder) ? "box" : curFolder; }
    int progressPct(Node n) {
        if (n.checklist.length() == 0) return 0;
        int done = 0;
        for (int i = 0; i < n.checklist.length(); i++)
            if (n.checklist.optJSONObject(i) != null
                    && n.checklist.optJSONObject(i).optBoolean("done")) done++;
        return Math.round(done * 100f / n.checklist.length());
    }
    String statusText(Node n) {
        if (n.urgent && n.awaiting) return "Urgent · Awaiting Review";
        if (n.urgent) return "Urgent";
        if (n.awaiting) return "Awaiting Review";
        return "";
    }
    boolean fileMissing(Node n) {
        return !n.folder && (n.file() == null || !n.file().exists());
    }
    Button btnSmall(String s, int bg) {
        Button b = btn(s, bg);
        b.setTextSize(13);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(38));
        p.setMargins(dp(2), dp(2), dp(2), dp(2)); b.setLayoutParams(p);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setTag("nodrag");
        return b;
    }
    void updateWidgetsQuiet() {
        try { ArtworkWidgetProvider.updateAll(this); } catch (Exception ignored) {}
    }
    void stripFromTabs(String nodeId) {
        try {
            for (int i = 0; i < widgets.length(); i++) {
                JSONArray tabs = widgets.getJSONObject(i).optJSONArray("tabs");
                if (tabs == null) continue;
                for (int j = 0; j < tabs.length(); j++) {
                    JSONArray items = tabs.getJSONObject(j).optJSONArray("items");
                    if (items == null) continue;
                    JSONArray keep = new JSONArray();
                    for (int k = 0; k < items.length(); k++)
                        if (!nodeId.equals(items.optString(k))) keep.put(items.optString(k));
                    tabs.getJSONObject(j).put("items", keep);
                }
            }
        } catch (Exception ignored) {}
    }

    // ---------- ghost drag (Drive-style: lifted semi-transparent copy
    // follows the finger, placeholder gap, others shift) ----------
    interface DragHost {
        boolean canStart(float rx, float ry);
        void start(float rx, float ry);
        void move(float rx, float ry);
        void end(boolean cancel, float rx, float ry);
        boolean secondary(float rx, float ry); // right-click
    }
    class DragFrame extends FrameLayout {
        DragHost host;
        ImageView ghost;
        float downX, downY;
        boolean dragging = false, consuming = false;
        final Handler h = new Handler(Looper.getMainLooper());
        Runnable longPress;
        DragFrame(Context c, DragHost host) {
            super(c); this.host = host;
            ghost = new ImageView(c);
            ghost.setAlpha(0.75f);
            ghost.setVisibility(GONE);
            ghost.setElevation(dp(12));
        }
        void showGhost(View v, float rx, float ry) {
            try {
                Bitmap b = Bitmap.createBitmap(Math.max(1, v.getWidth()),
                        Math.max(1, v.getHeight()), Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(b); v.draw(cv);
                ghost.setImageBitmap(b);
            } catch (Exception ignored) {}
            int[] loc = new int[2]; v.getLocationOnScreen(loc);
            ghost.setTag(new float[]{rx - loc[0], ry - loc[1]});
            if (ghost.getParent() == null) addView(ghost);
            ghost.setLayoutParams(new FrameLayout.LayoutParams(v.getWidth(), v.getHeight()));
            ghost.setVisibility(VISIBLE);
            ghost.bringToFront();
            moveGhost(rx, ry);
        }
        void moveGhost(float rx, float ry) {
            int[] loc = new int[2]; getLocationOnScreen(loc);
            float[] off = (float[]) ghost.getTag();
            ghost.setX(rx - loc[0] - (off == null ? 0 : off[0]));
            ghost.setY(ry - loc[1] - (off == null ? 0 : off[1]));
        }
        void hideGhost() { ghost.setVisibility(GONE); }
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            float rx = e.getRawX(), ry = e.getRawY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = rx; downY = ry; consuming = false;
                    if ((e.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0
                            && host.secondary(rx, ry)) { consuming = true; return true; }
                    if (host.canStart(rx, ry)) {
                        longPress = () -> { dragging = true; host.start(rx, ry); };
                        h.postDelayed(longPress, 380);
                    }
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) return true;
                    if (Math.abs(rx - downX) > dp(12) || Math.abs(ry - downY) > dp(12)) {
                        if (longPress != null) h.removeCallbacks(longPress);
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (longPress != null) h.removeCallbacks(longPress);
                    return dragging || consuming;
            }
            return false;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            float rx = e.getRawX(), ry = e.getRawY();
            if (consuming) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP
                        || e.getActionMasked() == MotionEvent.ACTION_CANCEL) consuming = false;
                return true;
            }
            if (!dragging) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    moveGhost(rx, ry); host.move(rx, ry); return true;
                case MotionEvent.ACTION_UP:
                    dragging = false; hideGhost(); host.end(false, rx, ry); return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false; hideGhost(); host.end(true, rx, ry); return true;
            }
            return true;
        }
        // mouse right-click often arrives as a generic motion button press
        @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS
                    && e.getActionButton() == MotionEvent.BUTTON_SECONDARY
                    && host.secondary(e.getRawX(), e.getRawY())) return true;
            return super.dispatchGenericMotionEvent(e);
        }
        @Override public boolean onGenericMotionEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS
                    && e.getActionButton() == MotionEvent.BUTTON_SECONDARY) {
                if (host.secondary(e.getRawX(), e.getRawY())) return true;
            }
            return super.onGenericMotionEvent(e);
        }
    }
    boolean pointIn(View v, float rx, float ry) {
        int[] loc = new int[2]; v.getLocationOnScreen(loc);
        return rx >= loc[0] && rx <= loc[0] + v.getWidth()
                && ry >= loc[1] && ry <= loc[1] + v.getHeight();
    }
    boolean pointInNoDrag(View v, float rx, float ry) {
        if ("nodrag".equals(v.getTag()) && pointIn(v, rx, ry)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                if (pointInNoDrag(g.getChildAt(i), rx, ry)) return true;
        }
        return false;
    }
    View spacerView(int heightPx) {
        View sp = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setColor(SEL); d.setCornerRadius(dp(12));
        d.setStroke(dp(2), ORANGE);
        sp.setBackground(d); sp.setAlpha(0.55f);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, heightPx, 1);
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        sp.setLayoutParams(p);
        sp.setTag("__spacer");
        return sp;
    }

    // generic vertical ghost-drag list (checklist / templates / widgets / tabs)
    interface RowFactory { View row(int idx); }
    interface Mover { void move(int from, int to); void after(); }
    class VDrag implements DragHost {
        final int size; final RowFactory rf; final Mover mv;
        DragFrame frame; ScrollView scroll; LinearLayout list;
        int pending = -1, dragIdx = -1, insertIdx = -1, dragH = 0;
        final ArrayList<View> rowViews = new ArrayList<>();
        final ArrayList<Integer> rowPos = new ArrayList<>(); // excl-list pos per rowView, -1 spacer
        VDrag(int size, RowFactory rf, Mover mv) { this.size = size; this.rf = rf; this.mv = mv; }
        View build() {
            frame = new DragFrame(MainActivity.this, this);
            list = col();
            scroll = new ScrollView(MainActivity.this);
            scroll.addView(list);
            frame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
            renderRows();
            return frame;
        }
        ArrayList<Integer> excl() {
            ArrayList<Integer> e = new ArrayList<>();
            for (int i = 0; i < size; i++) if (i != dragIdx) e.add(i);
            return e;
        }
        void renderRows() {
            list.removeAllViews(); rowViews.clear(); rowPos.clear();
            ArrayList<Integer> e = excl();
            for (int pos = 0; pos <= e.size(); pos++) {
                if (dragIdx >= 0 && pos == insertIdx) {
                    View sp = spacerView(dragH);
                    sp.setLayoutParams(new LinearLayout.LayoutParams(-1, dragH));
                    list.addView(sp); rowViews.add(sp); rowPos.add(-1);
                }
                if (pos < e.size()) {
                    View r = rf.row(e.get(pos));
                    list.addView(r); rowViews.add(r); rowPos.add(pos);
                }
            }
        }
        public boolean canStart(float rx, float ry) {
            for (int i = 0; i < rowViews.size(); i++) {
                View r = rowViews.get(i);
                if (rowPos.get(i) >= 0 && pointIn(r, rx, ry)) {
                    if (pointInNoDrag(r, rx, ry)) return false;
                    pending = excl().get(rowPos.get(i));
                    return true;
                }
            }
            return false;
        }
        public void start(float rx, float ry) {
            dragIdx = pending; insertIdx = dragIdx;
            View r = null;
            for (int i = 0; i < rowViews.size(); i++)
                if (rowPos.get(i) >= 0 && excl().get(rowPos.get(i)) == dragIdx) r = rowViews.get(i);
            if (r != null) { dragH = r.getHeight(); frame.showGhost(r, rx, ry); }
            renderRows();
        }
        public void move(float rx, float ry) {
            int[] sl = new int[2]; scroll.getLocationOnScreen(sl);
            if (ry < sl[1] + dp(60)) scroll.scrollBy(0, -dp(14));
            else if (ry > sl[1] + scroll.getHeight() - dp(60)) scroll.scrollBy(0, dp(14));
            int[] ll = new int[2]; list.getLocationOnScreen(ll);
            float y = ry - ll[1];
            int target = insertIdx;
            for (int i = 0; i < rowViews.size(); i++) {
                View r = rowViews.get(i);
                if (rowPos.get(i) < 0) continue;
                if (y < r.getTop() + r.getHeight() / 2f) { target = rowPos.get(i); break; }
                target = rowPos.get(i) + 1;
            }
            if (target != insertIdx) { insertIdx = target; renderRows(); }
        }
        public void end(boolean cancel, float rx, float ry) {
            int from = dragIdx, to = insertIdx;
            dragIdx = -1; insertIdx = -1;
            if (!cancel && from >= 0 && to >= 0 && to != from) mv.move(from, to);
            mv.after();
        }
        public boolean secondary(float rx, float ry) { return false; }
    }
    // move within a JSONArray (to = index after removal)
    void jsonMove(JSONArray a, int from, int to) {
        try {
            Object o = a.get(from);
            JSONArray b = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (i != from) b.put(a.get(i));
            JSONArray c = new JSONArray();
            for (int i = 0; i <= b.length(); i++) {
                if (i == to) c.put(o);
                if (i < b.length()) c.put(b.get(i));
            }
            // replace contents in place (callers hold the reference)
            while (a.length() > 0) a.remove(0);
            for (int i = 0; i < c.length(); i++) a.put(c.get(i));
        } catch (Exception ignored) {}
    }

    // ---------- main screen 0.03 ----------
    DragFrame mainFrame;
    final ArrayList<View> cellViews = new ArrayList<>();
    final ArrayList<Node> cellNodes = new ArrayList<>(); // null = spacer
    final ArrayList<Integer> cellPos = new ArrayList<>(); // excl pos, -1 spacer
    Node pendingNode = null; View pendingView = null;
    Node dragNodeMain = null; int mainInsert = -1, mainDragH = 0;
    ArrayList<Node> dragKids = null;
    String hoverFolderId = null; long hoverSince = 0;
    String lastTapId = null; long lastTapAt = 0;
    final Handler tapH = new Handler(Looper.getMainLooper());
    Runnable pendingTap = null;

    void buildMain() {
        screen = "main"; explorerOpen = false;
        LinearLayout main = col(); main.setBackgroundColor(BG);
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(6), dp(6), dp(6), dp(2));
        Button ham = btn("☰", CARD); ham.setTextSize(18);
        ham.setOnClickListener(x -> appMenu());
        top.addView(ham);
        titleTv = tv("Orange Artwork Organiser 0.03", 16, ORANGE, true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));
        Button urg = btn("Urgent", 0xFFB03A3A);
        urg.setOnClickListener(x -> { curFolder = "__urgent"; render(); });
        Button aw = btn("Awaiting Review", 0xFFB07A1E);
        aw.setOnClickListener(x -> { curFolder = "__awaiting"; render(); });
        top.addView(urg); top.addView(aw);
        main.addView(top);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout actions = row(); actions.setPadding(dp(6), 0, dp(6), 0);
        Button add = btn("＋ Add Artwork", ORANGE);
        add.setOnClickListener(x -> openExplorer(false, null));
        Button create = btn("Create Project Folder", PURPLE);
        create.setOnClickListener(x -> {
            if (isVirtual(curFolder)) { toast("Open Box or a project folder first"); return; }
            createFolder();
        });
        Button manage = btn("Manage Projects", PURPLE);
        manage.setOnClickListener(x -> manageProjects());
        Button gridBtn = btn(grid ? "▦ Grid" : "☰ List", CARD);
        gridBtn.setOnClickListener(x -> { grid = !grid; saveStore(); buildMain(); });
        actions.addView(add); actions.addView(create); actions.addView(manage);
        actions.addView(gridBtn);
        hs.addView(actions);
        main.addView(hs);

        crumbRow = row(); crumbRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbRow.setPadding(dp(12), dp(4), dp(8), dp(2));
        HorizontalScrollView chs = new HorizontalScrollView(this); chs.addView(crumbRow);
        main.addView(chs);

        LinearLayout sliderRow = row(); sliderRow.setGravity(Gravity.CENTER_VERTICAL);
        sliderRow.setPadding(dp(12), 0, dp(12), dp(4));
        sliderRow.addView(tv("▦", 13, MUT, false));
        SeekBar sb = new SeekBar(this);
        sb.setMax(170); sb.setProgress(thumbDp - 100);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                thumbDp = 100 + p;
                if (fromUser) render();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) { saveStore(); render(); }
        });
        sliderRow.addView(sb, new LinearLayout.LayoutParams(0, -2, 1));
        sliderRow.addView(tv("▦", 20, MUT, false));
        sortTv = tv("", 13, MUT, false);
        sortTv.setPadding(dp(10), 0, 0, 0);
        sortTv.setOnClickListener(x -> sortMenu());
        sliderRow.addView(sortTv);
        main.addView(sliderRow);

        content = col();
        contentScroll = new ScrollView(this); contentScroll.addView(content);
        mainFrame = new DragFrame(this, mainDragHost);
        mainFrame.addView(contentScroll, new FrameLayout.LayoutParams(-1, -1));
        main.addView(mainFrame, new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
        render();
    }
    void appMenu() {
        new AlertDialog.Builder(this).setTitle("Orange Artwork Organiser")
                .setItems(new String[]{"Add Artwork", "Create Project Folder",
                        "Manage Projects", "Widget", "Urgent", "Awaiting Review",
                        "Sort…", grid ? "List view" : "Grid view"},
                        (di, w) -> {
                            if (w == 0) openExplorer(false, null);
                            else if (w == 1) {
                                if (isVirtual(curFolder)) toast("Open Box or a project folder first");
                                else createFolder();
                            }
                            else if (w == 2) manageProjects();
                            else if (w == 3) widgetListScreen();
                            else if (w == 4) { curFolder = "__urgent"; render(); }
                            else if (w == 5) { curFolder = "__awaiting"; render(); }
                            else if (w == 6) sortMenu();
                            else { grid = !grid; saveStore(); buildMain(); }
                        }).show();
    }

    void render() {
        if (content == null || !screen.equals("main")) return;
        // breadcrumb ~100% bigger: Box > Project (or Box > Urgent / Awaiting Review)
        crumbRow.removeAllViews();
        ArrayList<String[]> crumbs = new ArrayList<>();
        crumbs.add(new String[]{"box", "Box"});
        if (isVirtual(curFolder)) {
            crumbs.add(new String[]{curFolder,
                    curFolder.equals("__urgent") ? "Urgent" : "Awaiting Review"});
        } else {
            ArrayList<Node> chain = new ArrayList<>();
            String p = curFolder;
            while (p != null && !p.equals("box")) {
                Node n = byId(p); if (n == null) break;
                chain.add(0, n); p = n.parent;
            }
            for (Node n : chain) crumbs.add(new String[]{n.id, n.name});
        }
        for (int i = 0; i < crumbs.size(); i++) {
            if (i > 0) crumbRow.addView(tv("  ›  ", 30, MUT, false));
            final String id = crumbs.get(i)[0];
            TextView t = tv(crumbs.get(i)[1], 30,
                    id.equals(curFolder) ? ORANGE : TXT, id.equals(curFolder));
            t.setSingleLine(true);
            t.setOnClickListener(x -> { curFolder = id; render(); });
            crumbRow.addView(t);
        }
        sortTv.setText(isVirtual(curFolder) ? "Drag to sort"
                : "Sort: " + (sort.equals("Date") ? "Last modified" : sort)
                + (sort.equals("Manual") ? "" : sortAsc ? " ↑" : " ↓"));

        content.removeAllViews();
        cellViews.clear(); cellNodes.clear(); cellPos.clear();
        ArrayList<Node> kids = dragNodeMain != null ? dragKids : children(curFolder);
        ArrayList<Node> excl = new ArrayList<>();
        for (Node n : kids) if (n != dragNodeMain) excl.add(n);
        if (excl.isEmpty() && dragNodeMain == null) {
            content.addView(tv(curFolder.equals("box")
                    ? "\n  No artworks yet.\n  Tap Add Artwork, or Create Project Folder."
                    : isVirtual(curFolder)
                    ? "\n  Nothing marked " + (curFolder.equals("__urgent")
                            ? "Urgent" : "Awaiting Review") + " yet.\n"
                            + "  Use a card's ☰ menu to mark items."
                    : "\n  This project folder is empty.\n  Tap Add Artwork to add into it.",
                    15, MUT, false));
            return;
        }
        int slots = excl.size() + (dragNodeMain != null ? 1 : 0);
        if (grid) {
            int cols = Math.max(2, getResources().getDisplayMetrics().widthPixels / dp(thumbDp));
            LinearLayout rowL = null;
            for (int slot = 0; slot < slots; slot++) {
                if (slot % cols == 0) { rowL = row(); content.addView(rowL); }
                boolean spacer = dragNodeMain != null && slot == mainInsert;
                int pos = spacer ? -1 : (slot < mainInsert || dragNodeMain == null ? slot : slot - 1);
                View v = spacer ? spacerView(mainDragH)
                        : cell(excl.get(pos), pos);
                rowL.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
                cellViews.add(v);
                cellNodes.add(spacer ? null : excl.get(pos));
                cellPos.add(pos);
            }
            while (rowL != null && rowL.getChildCount() < cols)
                rowL.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        } else {
            for (int slot = 0; slot < slots; slot++) {
                boolean spacer = dragNodeMain != null && slot == mainInsert;
                int pos = spacer ? -1 : (slot < mainInsert || dragNodeMain == null ? slot : slot - 1);
                View v;
                if (spacer) {
                    v = spacerView(mainDragH);
                    v.setLayoutParams(new LinearLayout.LayoutParams(-1, mainDragH));
                } else v = listRow(excl.get(pos), pos);
                content.addView(v);
                cellViews.add(v);
                cellNodes.add(spacer ? null : excl.get(pos));
                cellPos.add(pos);
            }
        }
    }

    LinearLayout progressBar(Node n) {
        int pct = progressPct(n);
        LinearLayout bar = row();
        bar.setBackgroundColor(0xFF555555);
        View fill = new View(this);
        fill.setBackgroundColor(ORANGE);
        bar.addView(fill, new LinearLayout.LayoutParams(0, dp(8), Math.max(pct, 0)));
        View rest = new View(this);
        bar.addView(rest, new LinearLayout.LayoutParams(0, dp(8), Math.max(100 - pct, 0)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(8));
        p.setMargins(0, dp(4), 0, dp(2));
        bar.setLayoutParams(p);
        return bar;
    }
    void cardTap(Node n) {
        long now = System.currentTimeMillis();
        if (n.folder) { curFolder = n.id; render(); return; }
        if (n.id.equals(lastTapId) && now - lastTapAt < 380) {
            if (pendingTap != null) tapH.removeCallbacks(pendingTap);
            lastTapId = null;
            openArtwork(n);
            return;
        }
        lastTapId = n.id; lastTapAt = now;
        pendingTap = () -> { if (screen.equals("main")) notesScreen(n); };
        tapH.postDelayed(pendingTap, 400);
    }
    View cell(Node n, int index) {
        LinearLayout c = col();
        c.setPadding(dp(6), dp(8), dp(6), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD); bg.setCornerRadius(dp(12));
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); c.setLayoutParams(lp);
        c.setTag(n.id);

        FrameLayout fr = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        int thumbH = dp((int) (thumbDp * 0.82f));
        fr.addView(iv, new FrameLayout.LayoutParams(-1, thumbH));
        if (n.folder) {
            TextView badge = tv("📁 " + countArtworks(n.id), 13, 0xFFFFFFFF, true);
            badge.setShadowLayer(4, 0, 0, 0xFF000000);
            badge.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2);
            bp.gravity = Gravity.BOTTOM | Gravity.START;
            fr.addView(badge, bp);
        }
        if (!n.notes.trim().isEmpty() || !n.notesHtml.trim().isEmpty()) {
            TextView badge = tv("📝", 15, ORANGE, true);
            badge.setShadowLayer(4, 0, 0, 0xFF000000);
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2);
            bp.gravity = Gravity.TOP | Gravity.END; bp.setMargins(0, dp(2), dp(4), 0);
            fr.addView(badge, bp);
        }
        c.addView(fr, new LinearLayout.LayoutParams(-1, thumbH));
        loadNodeThumb(n, iv);

        if (!n.folder) c.addView(progressBar(n));
        if (fileMissing(n)) {
            TextView un = tv("⚠ Unlinked — file missing", 12, 0xFFFF8A8A, true);
            c.addView(un);
        }
        TextView name = tv(n.displayName(), 14, TXT, false);
        name.setMaxLines(2); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(name);

        LinearLayout btns = row(); btns.setGravity(Gravity.CENTER_VERTICAL);
        if (n.folder) {
            Button enter = btnSmall("Enter", PURPLE);
            enter.setOnClickListener(x -> { curFolder = n.id; render(); });
            btns.addView(enter);
        } else {
            Button open = btnSmall("Open", ORANGE);
            open.setOnClickListener(x -> openArtwork(n));
            Button notes = btnSmall("Notes", PURPLE);
            notes.setOnClickListener(x -> notesScreen(n));
            Button prog = btnSmall("Progress", PURPLE);
            prog.setOnClickListener(x -> progressEntry(n));
            btns.addView(open); btns.addView(notes); btns.addView(prog);
        }
        Button ham = btnSmall("☰", CARD);
        ham.setTextSize(16);
        ham.setOnClickListener(x -> nodeMenu(n));
        btns.addView(ham);
        HorizontalScrollView bhs = new HorizontalScrollView(this);
        bhs.setHorizontalScrollBarEnabled(false);
        bhs.addView(btns);
        c.addView(bhs);

        String st = statusText(n);
        if (!st.isEmpty())
            c.addView(tv(st, 13, n.urgent ? 0xFFFF8A8A : 0xFFFFC46B, true));
        c.setOnClickListener(x -> cardTap(n));
        return c;
    }
    View listRow(Node n, int index) {
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(6), dp(8), dp(6));
        r.setTag(n.id);
        ImageView iv = new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        int s = dp(Math.max(64, thumbDp / 2));
        r.addView(iv, new LinearLayout.LayoutParams(s, s));
        loadNodeThumb(n, iv);
        LinearLayout tx = col(); tx.setPadding(dp(10), 0, 0, 0);
        tx.addView(tv(n.displayName() + (n.folder ? "  📁 " + countArtworks(n.id) : ""),
                15, TXT, false));
        if (!n.folder) tx.addView(progressBar(n));
        if (fileMissing(n)) tx.addView(tv("⚠ Unlinked — file missing", 12, 0xFFFF8A8A, true));
        LinearLayout btns = row();
        if (n.folder) {
            Button enter = btnSmall("Enter", PURPLE);
            enter.setOnClickListener(x -> { curFolder = n.id; render(); });
            btns.addView(enter);
        } else {
            Button open = btnSmall("Open", ORANGE);
            open.setOnClickListener(x -> openArtwork(n));
            Button notes = btnSmall("Notes", PURPLE);
            notes.setOnClickListener(x -> notesScreen(n));
            Button prog = btnSmall("Progress", PURPLE);
            prog.setOnClickListener(x -> progressEntry(n));
            btns.addView(open); btns.addView(notes); btns.addView(prog);
        }
        Button ham = btnSmall("☰", CARD);
        ham.setOnClickListener(x -> nodeMenu(n));
        btns.addView(ham);
        tx.addView(btns);
        String st = statusText(n);
        if (!st.isEmpty())
            tx.addView(tv(st, 13, n.urgent ? 0xFFFF8A8A : 0xFFFFC46B, true));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        r.setOnClickListener(x -> cardTap(n));
        return r;
    }

    final DragHost mainDragHost = new DragHost() {
        public boolean canStart(float rx, float ry) {
            for (int i = 0; i < cellViews.size(); i++) {
                View v = cellViews.get(i);
                if (cellNodes.get(i) != null && pointIn(v, rx, ry)) {
                    if (pointInNoDrag(v, rx, ry)) return false;
                    pendingNode = cellNodes.get(i); pendingView = v;
                    return true;
                }
            }
            return false;
        }
        public void start(float rx, float ry) {
            dragKids = children(curFolder);
            if (!isVirtual(curFolder) && !sort.equals("Manual")) {
                for (int i = 0; i < dragKids.size(); i++) dragKids.get(i).order = i;
                sort = "Manual";
            }
            dragNodeMain = pendingNode;
            mainInsert = dragKids.indexOf(dragNodeMain);
            mainDragH = pendingView.getHeight();
            hoverFolderId = null;
            mainFrame.showGhost(pendingView, rx, ry);
            render();
            toast("Drag to rearrange — hold over a folder to move into it");
        }
        public void move(float rx, float ry) {
            int[] sl = new int[2]; contentScroll.getLocationOnScreen(sl);
            if (ry < sl[1] + dp(60)) contentScroll.scrollBy(0, -dp(14));
            else if (ry > sl[1] + contentScroll.getHeight() - dp(60))
                contentScroll.scrollBy(0, dp(14));
            // folder hover (dwell to move in): freeze reordering while over it
            for (int i = 0; i < cellViews.size(); i++) {
                Node n = cellNodes.get(i);
                if (n != null && n.folder && n != dragNodeMain
                        && !isDescendant(n.id, dragNodeMain.id)
                        && pointIn(cellViews.get(i), rx, ry)) {
                    if (!n.id.equals(hoverFolderId)) {
                        hoverFolderId = n.id; hoverSince = System.currentTimeMillis();
                        GradientDrawable bg = new GradientDrawable();
                        bg.setColor(SEL); bg.setCornerRadius(dp(12));
                        bg.setStroke(dp(3), ORANGE);
                        cellViews.get(i).setBackground(bg);
                    }
                    return;
                }
            }
            if (hoverFolderId != null) { hoverFolderId = null; render(); }
            // nearest cell centre decides the placeholder slot
            int best = mainInsert; double bestD = Double.MAX_VALUE;
            for (int i = 0; i < cellViews.size(); i++) {
                if (cellPos.get(i) < 0) continue;
                View v = cellViews.get(i);
                int[] loc = new int[2]; v.getLocationOnScreen(loc);
                double cx = loc[0] + v.getWidth() / 2.0, cy = loc[1] + v.getHeight() / 2.0;
                double d = (rx - cx) * (rx - cx) + (ry - cy) * (ry - cy);
                if (d < bestD) {
                    bestD = d;
                    boolean after = grid ? rx > cx : ry > cy;
                    best = cellPos.get(i) + (after ? 1 : 0);
                }
            }
            int max = dragKids.size() - 1;
            best = Math.max(0, Math.min(max, best));
            if (best != mainInsert) { mainInsert = best; render(); }
        }
        public void end(boolean cancel, float rx, float ry) {
            Node dragged = dragNodeMain;
            ArrayList<Node> kids = dragKids;
            int insert = mainInsert;
            String hover = hoverFolderId;
            long dwell = System.currentTimeMillis() - hoverSince;
            dragNodeMain = null; dragKids = null; hoverFolderId = null; mainInsert = -1;
            if (!cancel && dragged != null) {
                Node target = hover == null ? null : byId(hover);
                if (target != null && target.folder && dwell > 650
                        && !isDescendant(target.id, dragged.id)) {
                    dragged.parent = target.id;
                    dragged.order = childrenRaw(target.id).size();
                    toast("Moved into " + target.name + " (notes/progress kept)");
                } else if (kids != null) {
                    kids.remove(dragged);
                    kids.add(Math.max(0, Math.min(kids.size(), insert)), dragged);
                    for (int i = 0; i < kids.size(); i++) {
                        if (curFolder.equals("__urgent")) kids.get(i).urgentOrder = i;
                        else if (curFolder.equals("__awaiting")) kids.get(i).awaitingOrder = i;
                        else kids.get(i).order = i;
                    }
                }
                saveStore();
            }
            render();
        }
        public boolean secondary(float rx, float ry) {
            for (int i = 0; i < cellViews.size(); i++) {
                if (cellNodes.get(i) != null && pointIn(cellViews.get(i), rx, ry)) {
                    nodeMenu(cellNodes.get(i));
                    return true;
                }
            }
            return false;
        }
    };

    // ---------- card menu / actions 0.03 ----------
    void openArtwork(Node n) {
        File f = n.file();
        if (f == null || !f.exists()) { toast("File not found — ☰ → Relink"); return; }
        boolean handled = OpenUtil.openArtwork(this, f, true);
        if (handled) {
            if (fromWidget && screen.equals("main")) finish();
            return;
        }
        if (!handled) {
            // image: ask CSP or chooser
            new AlertDialog.Builder(this).setTitle(f.getName())
                    .setItems(new String[]{"Open in CSP", "Open with…"}, (di, w) -> {
                        if (w == 0) {
                            if (!OpenUtil.openInCsp(this, f)) OpenUtil.openWithChooser(this, f);
                        } else OpenUtil.openWithChooser(this, f);
                        if (fromWidget && screen.equals("main")) finish();
                    })
                    .setNegativeButton("Cancel", (di, w) -> {
                        if (fromWidget && screen.equals("main")) finish();
                    }).show();
        }
    }
    void nodeMenu(Node n) {
        ArrayList<String> opts = new ArrayList<>();
        if (n.folder) {
            opts.add("Enter"); opts.add("Rename"); opts.add("Move to…");
        } else {
            opts.add("Open"); opts.add("Notes"); opts.add("Progress");
            opts.add("Duplicate"); opts.add("Relink"); opts.add("Rename");
            opts.add("Move to…"); opts.add("Open file location"); opts.add("Widget");
        }
        opts.add((n.urgent ? "✓ " : "") + "Urgent");
        opts.add((n.awaiting ? "✓ " : "") + "Awaiting Review");
        opts.add("Delete");
        new AlertDialog.Builder(this).setTitle(n.displayName())
                .setItems(opts.toArray(new String[0]), (di, w) -> {
                    String o = opts.get(w).replace("✓ ", "");
                    switch (o) {
                        case "Enter": curFolder = n.id; render(); break;
                        case "Open": openArtwork(n); break;
                        case "Notes": notesScreen(n); break;
                        case "Progress": progressEntry(n); break;
                        case "Duplicate": duplicateNode(n); break;
                        case "Relink": openExplorer(true, n); break;
                        case "Rename": renameNode(n); break;
                        case "Move to…": moveNodeMenu(n); break;
                        case "Open file location":
                            if (n.file() == null) toast("No file location for this entry");
                            else openFileLocation(n.file());
                            break;
                        case "Widget": widgetAssignMenu(n); break;
                        case "Urgent":
                            n.urgent = !n.urgent;
                            if (n.urgent) n.urgentOrder = countStatus(true);
                            saveStore(); render();
                            toast(n.urgent ? "Marked Urgent" : "Urgent removed");
                            break;
                        case "Awaiting Review":
                            n.awaiting = !n.awaiting;
                            if (n.awaiting) n.awaitingOrder = countStatus(false);
                            saveStore(); render();
                            toast(n.awaiting ? "Marked Awaiting Review" : "Awaiting Review removed");
                            break;
                        case "Delete": deleteNode(n); break;
                    }
                }).show();
    }
    int countStatus(boolean urgent) {
        int c = 0;
        for (Node n : nodes) if (urgent ? n.urgent : n.awaiting) c++;
        return c;
    }
    void duplicateNode(Node n) {
        File f = n.file();
        if (f == null || !f.exists()) { toast("File not found — Relink first"); return; }
        toast("Duplicating " + f.getName() + "…");
        pool.execute(() -> {
            File dest = uniqueCopyFile(f);
            boolean ok = copyFileBytes(f, dest);
            ui.post(() -> {
                if (!ok) { toast("Duplicate failed"); return; }
                Node c = new Node();
                c.id = newId(); c.folder = false;
                c.path = dest.getAbsolutePath(); c.name = dest.getName();
                c.parent = n.parent; c.created = System.currentTimeMillis();
                c.order = n.order + 1;
                for (Node k : childrenRaw(n.parent)) if (k != c && k.order >= c.order) k.order++;
                c.notes = n.notes; c.notesHtml = n.notesHtml; c.notesSpans = n.notesSpans;
                try { c.checklist = new JSONArray(n.checklist.toString()); }
                catch (Exception ignored) {}
                c.checklistKind = n.checklistKind;
                c.urgent = n.urgent; c.awaiting = n.awaiting;
                c.urgentOrder = countStatus(true); c.awaitingOrder = countStatus(false);
                nodes.add(c); saveStore(); render();
                toast("Duplicated as " + dest.getName());
            });
        });
    }
    File uniqueCopyFile(File f) {
        String name = f.getName(), ext = "", base = name;
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        File d = new File(f.getParentFile(), base + " copy" + ext);
        int i = 2;
        while (d.exists()) d = new File(f.getParentFile(), base + " copy " + (i++) + ext);
        return d;
    }
    boolean copyFileBytes(File src, File dest) {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dest)) {
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            dest.setLastModified(src.lastModified());
            return dest.length() == src.length();
        } catch (Exception e) { dest.delete(); return false; }
    }
    void widgetAssignMenu(Node n) {
        if (widgets.length() == 0) {
            new AlertDialog.Builder(this).setTitle("Widget")
                    .setMessage("No widgets yet. Create one in ☰ → Widget first.")
                    .setPositiveButton("Open Widget", (di, w) -> widgetListScreen())
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<JSONObject> tabRefs = new ArrayList<>();
        try {
            for (int i = 0; i < widgets.length(); i++) {
                JSONObject wd = widgets.getJSONObject(i);
                JSONArray tabs = wd.optJSONArray("tabs");
                if (tabs == null) continue;
                for (int j = 0; j < tabs.length(); j++) {
                    JSONObject t = tabs.getJSONObject(j);
                    if (!t.optString("kind", "normal").equals("normal")) continue;
                    JSONArray items = t.optJSONArray("items");
                    boolean has = false;
                    if (items != null) for (int k = 0; k < items.length(); k++)
                        if (n.id.equals(items.optString(k))) has = true;
                    labels.add((has ? "✓ " : "") + wd.optString("name") + " › "
                            + t.optString("name"));
                    tabRefs.add(t);
                }
            }
        } catch (Exception ignored) {}
        if (labels.isEmpty()) { toast("No normal widget tabs yet — add one in ☰ → Widget"); return; }
        new AlertDialog.Builder(this).setTitle("Widget — " + n.displayName())
                .setItems(labels.toArray(new String[0]), (di, w) -> {
                    try {
                        JSONObject t = tabRefs.get(w);
                        JSONArray items = t.optJSONArray("items");
                        if (items == null) { items = new JSONArray(); t.put("items", items); }
                        boolean has = false;
                        JSONArray keep = new JSONArray();
                        for (int k = 0; k < items.length(); k++) {
                            if (n.id.equals(items.optString(k))) has = true;
                            else keep.put(items.optString(k));
                        }
                        if (has) { t.put("items", keep); toast("Removed from tab"); }
                        else { items.put(n.id); toast("Added to " + labels.get(w)); }
                        saveStore();
                    } catch (Exception ignored) {}
                }).show();
    }
    void handleWidgetIntent(Intent i) {
        if (i == null) return;
        String mode = i.getStringExtra("mode");
        String id = i.getStringExtra("nodeId");
        if (mode == null || id == null) return;
        fromWidget = i.getBooleanExtra("fromWidget", false);
        Node n = byId(id);
        if (n == null) { toast("That artwork is no longer in the directory"); return; }
        if (mode.equals("folder")) { fromWidget = false; curFolder = n.id; buildMain(); }
        else if (mode.equals("notes")) notesScreen(n);
        else if (mode.equals("progress")) progressEntry(n);
        else if (mode.equals("open")) openArtwork(n);
    }
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (!hasAccess()) return;
        loadStore();
        buildMain();
        handleWidgetIntent(i);
    }
    void backToMainOrFinish() {
        if (fromWidget) { fromWidget = false; finish(); }
        else buildMain();
    }
    LinearLayout screenTop(String title) {
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(6), dp(6), dp(6), dp(2));
        Button back = btn("← Back", CARD);
        back.setOnClickListener(x -> onBackPressed());
        top.addView(back);
        TextView t = tv(title, 17, ORANGE, true);
        t.setSingleLine(true); t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        return top;
    }

    // ---------- Notes screen (rich text, auto-save) ----------
    Node notesNode = null; EditText notesEt = null;
    final Handler notesSaveH = new Handler(Looper.getMainLooper());
    Runnable notesSaveR = null;
    void notesScreen(Node n) {
        screen = "notes"; notesNode = n;
        LinearLayout main = col(); main.setBackgroundColor(BG);
        main.addView(screenTop("Notes — " + n.displayName()));
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(0xFF333333);
        main.addView(iv, new LinearLayout.LayoutParams(-1, dp(220)));
        loadNodeThumbBig(n, iv);
        if (fileMissing(n))
            main.addView(tv("  ⚠ Unlinked — file missing: " + n.path, 13, 0xFFFF8A8A, true));

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout tools = row(); tools.setPadding(dp(6), dp(4), dp(6), dp(4));
        Button bB = btnSmall("B", CARD); bB.setTypeface(Typeface.DEFAULT_BOLD);
        bB.setOnClickListener(x -> toggleSpan("bold"));
        Button bI = btnSmall("I", CARD); bI.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
        bI.setOnClickListener(x -> toggleSpan("italic"));
        Button bU = btnSmall("U", CARD);
        bU.setPaintFlags(bU.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        bU.setOnClickListener(x -> toggleSpan("underline"));
        Button bSize = btnSmall("Font size", CARD);
        bSize.setOnClickListener(x -> fontSizeMenu());
        Button bHi = btnSmall("Highlight", CARD);
        bHi.setOnClickListener(x -> colorMenu(true));
        Button bCol = btnSmall("Text colour", CARD);
        bCol.setOnClickListener(x -> colorMenu(false));
        Button bBul = btnSmall("• Bullet", CARD);
        bBul.setOnClickListener(x -> toggleBullet());
        tools.addView(bB); tools.addView(bI); tools.addView(bU); tools.addView(bSize);
        tools.addView(bHi); tools.addView(bCol); tools.addView(bBul);
        hs.addView(tools);
        main.addView(hs);

        notesEt = new EditText(this);
        notesEt.setHint("Notes…");
        notesEt.setTextColor(TXT); notesEt.setHintTextColor(MUT);
        notesEt.setTextSize(16);
        notesEt.setGravity(Gravity.TOP);
        notesEt.setBackgroundColor(0xFF2E2E2E);
        notesEt.setPadding(dp(14), dp(12), dp(14), dp(12));
        notesEt.setText(loadRichNotes(n), TextView.BufferType.SPANNABLE);
        notesEt.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                if (notesSaveR != null) notesSaveH.removeCallbacks(notesSaveR);
                notesSaveR = () -> saveRichNotes();
                notesSaveH.postDelayed(notesSaveR, 600);
            }
        });
        ScrollView sv = new ScrollView(this); sv.addView(notesEt);
        main.addView(sv, new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
    }
    SpannableStringBuilder loadRichNotes(Node n) {
        // plain notes migrate: shown as-is, saved rich on first edit
        SpannableStringBuilder sb = new SpannableStringBuilder(n.notes);
        if (!n.notesSpans.isEmpty()) {
            try {
                JSONArray a = new JSONArray(n.notesSpans);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    int s = Math.min(o.optInt("s"), sb.length());
                    int e = Math.min(o.optInt("e"), sb.length());
                    if (e <= s) continue;
                    Object span = spanFromJson(o);
                    if (span != null)
                        sb.setSpan(span, s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            } catch (Exception ignored) {}
        } else if (!n.notesHtml.isEmpty() && n.notes.isEmpty()) {
            return new SpannableStringBuilder(
                    Html.fromHtml(n.notesHtml, Html.FROM_HTML_MODE_LEGACY));
        }
        return sb;
    }
    Object spanFromJson(JSONObject o) {
        switch (o.optString("t")) {
            case "bold": return new StyleSpan(Typeface.BOLD);
            case "italic": return new StyleSpan(Typeface.ITALIC);
            case "underline": return new UnderlineSpan();
            case "fg": return new ForegroundColorSpan(o.optInt("v"));
            case "bg": return new BackgroundColorSpan(o.optInt("v"));
            case "size": return new AbsoluteSizeSpan(o.optInt("v"), true);
            case "bullet": return new BulletSpan(dp(10), ORANGE);
            default: return null;
        }
    }
    void saveRichNotes() {
        if (notesNode == null || notesEt == null) return;
        Editable ed = notesEt.getText();
        notesNode.notes = ed.toString();
        try { notesNode.notesHtml = Html.toHtml(ed, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE); }
        catch (Exception ignored) {}
        JSONArray a = new JSONArray();
        try {
            Object[] spans = ed.getSpans(0, ed.length(), Object.class);
            for (Object sp : spans) {
                JSONObject o = null;
                if (sp instanceof StyleSpan) {
                    int st = ((StyleSpan) sp).getStyle();
                    if ((st & Typeface.BOLD) != 0) { o = new JSONObject(); o.put("t", "bold"); }
                    else if ((st & Typeface.ITALIC) != 0) { o = new JSONObject(); o.put("t", "italic"); }
                } else if (sp instanceof UnderlineSpan) { o = new JSONObject(); o.put("t", "underline"); }
                else if (sp instanceof ForegroundColorSpan) {
                    o = new JSONObject(); o.put("t", "fg");
                    o.put("v", ((ForegroundColorSpan) sp).getForegroundColor());
                } else if (sp instanceof BackgroundColorSpan) {
                    o = new JSONObject(); o.put("t", "bg");
                    o.put("v", ((BackgroundColorSpan) sp).getBackgroundColor());
                } else if (sp instanceof AbsoluteSizeSpan) {
                    o = new JSONObject(); o.put("t", "size");
                    o.put("v", ((AbsoluteSizeSpan) sp).getSize());
                } else if (sp instanceof BulletSpan) { o = new JSONObject(); o.put("t", "bullet"); }
                if (o != null) {
                    o.put("s", ed.getSpanStart(sp)); o.put("e", ed.getSpanEnd(sp));
                    a.put(o);
                }
            }
        } catch (Exception ignored) {}
        notesNode.notesSpans = a.toString();
        saveStore();
    }
    int[] selectionOrWord() {
        int s = notesEt.getSelectionStart(), e = notesEt.getSelectionEnd();
        if (s < 0) s = 0;
        if (e < s) { int t = s; s = e; e = t; }
        if (s == e) {
            String text = notesEt.getText().toString();
            if (text.isEmpty()) return null;
            int a = Math.min(s, text.length() - 1), b = a;
            while (a > 0 && !Character.isWhitespace(text.charAt(a - 1))) a--;
            while (b < text.length() && !Character.isWhitespace(text.charAt(b))) b++;
            if (b <= a) return null;
            s = a; e = b;
            notesEt.setSelection(s, e);
        }
        return new int[]{s, e};
    }
    void toggleSpan(String kind) {
        int[] sel = selectionOrWord();
        if (sel == null) { toast("Select text first"); return; }
        Editable ed = notesEt.getText();
        Class<?> cls = kind.equals("underline") ? UnderlineSpan.class : StyleSpan.class;
        Object[] existing = ed.getSpans(sel[0], sel[1], cls);
        boolean removed = false;
        for (Object sp : existing) {
            if (sp instanceof StyleSpan) {
                int st = ((StyleSpan) sp).getStyle();
                if (kind.equals("bold") && (st & Typeface.BOLD) == 0) continue;
                if (kind.equals("italic") && (st & Typeface.ITALIC) == 0) continue;
            }
            ed.removeSpan(sp); removed = true;
        }
        if (!removed) {
            Object span = kind.equals("bold") ? new StyleSpan(Typeface.BOLD)
                    : kind.equals("italic") ? new StyleSpan(Typeface.ITALIC)
                    : new UnderlineSpan();
            ed.setSpan(span, sel[0], sel[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        saveRichNotes();
    }
    void fontSizeMenu() {
        int[] sizes = {12, 14, 16, 18, 22, 28, 36};
        String[] labels = new String[sizes.length];
        for (int i = 0; i < sizes.length; i++) labels[i] = sizes[i] + "sp";
        new AlertDialog.Builder(this).setTitle("Font size")
                .setItems(labels, (di, w) -> {
                    int[] sel = selectionOrWord();
                    if (sel == null) { toast("Select text first"); return; }
                    Editable ed = notesEt.getText();
                    for (Object sp : ed.getSpans(sel[0], sel[1], AbsoluteSizeSpan.class))
                        ed.removeSpan(sp);
                    ed.setSpan(new AbsoluteSizeSpan(sizes[w], true), sel[0], sel[1],
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    saveRichNotes();
                }).show();
    }
    void colorMenu(boolean highlight) {
        String[] names = {"Orange", "Purple", "Yellow", "Green", "Blue", "Pink", "Red", "White", "Black", "None"};
        int[] cols = {0xFFFF7900, 0xFF9B7EDE, 0xFFFFE14D, 0xFF6FD66F, 0xFF5DB9FF,
                0xFFFF8AC2, 0xFFFF6B6B, 0xFFFFFFFF, 0xFF000000, 0};
        new AlertDialog.Builder(this).setTitle(highlight ? "Highlight colour" : "Text colour")
                .setItems(names, (di, w) -> {
                    int[] sel = selectionOrWord();
                    if (sel == null) { toast("Select text first"); return; }
                    Editable ed = notesEt.getText();
                    Class<?> cls = highlight ? BackgroundColorSpan.class : ForegroundColorSpan.class;
                    for (Object sp : ed.getSpans(sel[0], sel[1], cls)) ed.removeSpan(sp);
                    if (cols[w] != 0) {
                        Object span = highlight ? new BackgroundColorSpan(cols[w])
                                : new ForegroundColorSpan(cols[w]);
                        ed.setSpan(span, sel[0], sel[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    saveRichNotes();
                }).show();
    }
    void toggleBullet() {
        int[] sel = selectionOrWord();
        if (sel == null) { toast("Select text first"); return; }
        Editable ed = notesEt.getText();
        String text = ed.toString();
        int lineStart = text.lastIndexOf('\n', Math.max(0, sel[0] - 1)) + 1;
        int lineEnd = text.indexOf('\n', sel[1]);
        if (lineEnd < 0) lineEnd = text.length();
        BulletSpan[] existing = ed.getSpans(lineStart, lineEnd, BulletSpan.class);
        if (existing.length > 0) {
            for (BulletSpan b : existing) ed.removeSpan(b);
        } else {
            // one bullet per line in the selection
            int p = lineStart;
            while (p <= lineEnd) {
                int nl = text.indexOf('\n', p);
                int end = (nl < 0 || nl > lineEnd) ? lineEnd : nl;
                if (end > p) ed.setSpan(new BulletSpan(dp(10), ORANGE), p, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (nl < 0 || nl >= lineEnd) break;
                p = nl + 1;
            }
        }
        saveRichNotes();
    }

    // ---------- Progress / checklist / templates ----------
    static final String[] ART_ITEMS = {"Ideation", "Rough Sketch", "Detailed Sketch",
            "Line Art", "Rough Colors", "Flat Colors", "Render", "BG"};
    static final String[] ANIM_ITEMS = {"Rough Blocking", "Sketch", "Lineart",
            "Colors", "Shading", "Compositing"};
    Node progressNode = null;
    void progressEntry(Node n) {
        progressNode = n;
        if (n.checklist.length() == 0 && n.checklistKind.isEmpty()) progressPicker(n);
        else checklistScreen(n);
    }
    JSONArray checklistOf(String[] items) {
        JSONArray a = new JSONArray();
        try {
            for (String s : items) {
                JSONObject o = new JSONObject(); o.put("text", s); o.put("done", false);
                a.put(o);
            }
        } catch (Exception ignored) {}
        return a;
    }
    void applyChecklist(Node n, String kind, JSONArray items) {
        Runnable apply = () -> {
            n.checklist = items; n.checklistKind = kind;
            saveStore(); checklistScreen(n);
        };
        boolean hasProgress = false;
        for (int i = 0; i < n.checklist.length(); i++) {
            JSONObject o = n.checklist.optJSONObject(i);
            if (o != null && o.optBoolean("done")) hasProgress = true;
        }
        if (n.checklist.length() > 0 && hasProgress) {
            new AlertDialog.Builder(this).setTitle("Replace checklist?")
                    .setMessage("This artwork already has ticked progress. "
                            + "Applying this checklist will lose it.")
                    .setPositiveButton("Apply", (di, w) -> apply.run())
                    .setNegativeButton("Cancel", null).show();
        } else apply.run();
    }
    void progressPicker(Node n) {
        screen = "picker"; progressNode = n;
        LinearLayout main = col(); main.setBackgroundColor(BG);
        main.addView(screenTop("Progress — " + n.displayName()));
        LinearLayout opts = col(); opts.setPadding(dp(12), dp(8), dp(12), dp(4));
        Button art = btn("Art", ORANGE);
        art.setOnClickListener(x -> applyChecklist(n, "Art", checklistOf(ART_ITEMS)));
        Button anim = btn("Animation", PURPLE);
        anim.setOnClickListener(x -> applyChecklist(n, "Animation", checklistOf(ANIM_ITEMS)));
        Button custom = btn("Custom", PURPLE);
        custom.setOnClickListener(x -> applyChecklist(n, "Custom", new JSONArray()));
        opts.addView(art); opts.addView(anim); opts.addView(custom);
        if (templates.length() > 0) {
            TextView h = tv("\nSaved templates (long-press to drag-sort)", 15, TXT, true);
            opts.addView(h);
        }
        main.addView(opts);
        VDrag vd = new VDrag(templates.length(),
                idx -> templateRow(n, idx),
                new Mover() {
                    public void move(int from, int to) { jsonMove(templates, from, to); saveStore(); }
                    public void after() { progressPicker(n); }
                });
        main.addView(vd.build(), new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
    }
    View templateRow(Node n, int idx) {
        JSONObject t = templates.optJSONObject(idx);
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(10), dp(8), dp(10));
        r.setBackgroundColor(CARD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(8), dp(3), dp(8), dp(3)); r.setLayoutParams(lp);
        String name = t == null ? "?" : t.optString("name");
        int count = t == null || t.optJSONArray("items") == null
                ? 0 : t.optJSONArray("items").length();
        TextView nameTv = tv(name + "  (" + count + " items)", 15, TXT, false);
        r.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1));
        Button ham = btnSmall("☰", SIDE);
        ham.setOnClickListener(x -> templateMenu(n, idx));
        r.addView(ham);
        r.setOnClickListener(x -> {
            if (t == null) return;
            JSONArray items = t.optJSONArray("items");
            ArrayList<String> strs = new ArrayList<>();
            if (items != null) for (int i = 0; i < items.length(); i++)
                strs.add(items.optString(i));
            applyChecklist(n, name, checklistOf(strs.toArray(new String[0])));
        });
        return r;
    }
    void templateMenu(Node n, int idx) {
        JSONObject t = templates.optJSONObject(idx);
        if (t == null) return;
        new AlertDialog.Builder(this).setTitle(t.optString("name"))
                .setItems(new String[]{"Apply", "Rename", "Duplicate", "Delete"}, (di, w) -> {
                    try {
                        if (w == 0) {
                            JSONArray items = t.optJSONArray("items");
                            ArrayList<String> strs = new ArrayList<>();
                            if (items != null) for (int i = 0; i < items.length(); i++)
                                strs.add(items.optString(i));
                            applyChecklist(n, t.optString("name"),
                                    checklistOf(strs.toArray(new String[0])));
                        } else if (w == 1) {
                            renameDialog("Rename template", t.optString("name"), name -> {
                                try { t.put("name", name); } catch (Exception ignored) {}
                                saveStore(); progressPicker(n);
                            });
                        } else if (w == 2) {
                            JSONObject c = new JSONObject(t.toString());
                            c.put("id", newId());
                            c.put("name", t.optString("name") + " copy");
                            templates.put(c); saveStore(); progressPicker(n);
                        } else {
                            new AlertDialog.Builder(this).setTitle("Delete template?")
                                    .setMessage(t.optString("name"))
                                    .setPositiveButton("Delete", (d2, w2) -> {
                                        templates.remove(idx); saveStore(); progressPicker(n);
                                    }).setNegativeButton("Cancel", null).show();
                        }
                    } catch (Exception ignored) {}
                }).show();
    }
    interface NameCb { void got(String name); }
    void renameDialog(String title, String current, NameCb cb) {
        EditText et = new EditText(this);
        et.setText(current); et.setSelection(current.length());
        new AlertDialog.Builder(this).setTitle(title).setView(et)
                .setPositiveButton("Save", (di, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) { toast("Name needed"); return; }
                    cb.got(name);
                }).setNegativeButton("Cancel", null).show();
    }
    void checklistScreen(Node n) {
        screen = "progress"; progressNode = n;
        LinearLayout main = col(); main.setBackgroundColor(BG);
        LinearLayout top = screenTop("Progress — " + n.displayName());
        Button gear = btn("⚙", CARD);
        gear.setOnClickListener(x -> progressSettings(n));
        top.addView(gear);
        main.addView(top);
        LinearLayout head = col(); head.setPadding(dp(14), dp(4), dp(14), dp(4));
        head.addView(tv((n.checklistKind.isEmpty() ? "Checklist" : n.checklistKind)
                + "  ·  " + progressPct(n) + "%", 15, TXT, true));
        head.addView(progressBar(n));
        main.addView(head);

        VDrag vd = new VDrag(n.checklist.length(),
                idx -> checklistRow(n, idx),
                new Mover() {
                    public void move(int from, int to) {
                        jsonMove(n.checklist, from, to); saveStore();
                    }
                    public void after() { checklistScreen(n); }
                });
        main.addView(vd.build(), new LinearLayout.LayoutParams(-1, -1, 1));

        LinearLayout addRow = row(); addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setPadding(dp(10), dp(6), dp(10), dp(10));
        EditText et = new EditText(this);
        et.setHint("Add item…"); et.setTextColor(TXT); et.setHintTextColor(MUT);
        addRow.addView(et, new LinearLayout.LayoutParams(0, -2, 1));
        Button add = btn("＋ Add item", ORANGE);
        add.setOnClickListener(x -> {
            String s = et.getText().toString().trim();
            if (s.isEmpty()) { toast("Type an item first"); return; }
            try {
                JSONObject o = new JSONObject(); o.put("text", s); o.put("done", false);
                n.checklist.put(o);
            } catch (Exception ignored) {}
            saveStore(); checklistScreen(n);
        });
        addRow.addView(add);
        main.addView(addRow);
        setContentView(main);
    }
    View checklistRow(Node n, int idx) {
        JSONObject o = n.checklist.optJSONObject(idx);
        boolean done = o != null && o.optBoolean("done");
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10), dp(8), dp(8), dp(8));
        r.setBackgroundColor(CARD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(8), dp(3), dp(8), dp(3)); r.setLayoutParams(lp);
        TextView box = tv(done ? "☑" : "☐", 24, done ? ORANGE : MUT, true);
        box.setTag("nodrag");
        box.setPadding(dp(4), 0, dp(10), 0);
        box.setOnClickListener(x -> {
            try { if (o != null) o.put("done", !done); } catch (Exception ignored) {}
            saveStore(); checklistScreen(n);
        });
        r.addView(box);
        TextView text = tv(o == null ? "" : o.optString("text"), 16,
                done ? MUT : TXT, false);
        if (done) text.setPaintFlags(text.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        text.setOnClickListener(x -> checklistItemMenu(n, idx, true));
        r.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        Button ham = btnSmall("☰", SIDE);
        ham.setOnClickListener(x -> checklistItemMenu(n, idx, false));
        r.addView(ham);
        return r;
    }
    void checklistItemMenu(Node n, int idx, boolean editOnly) {
        JSONObject o = n.checklist.optJSONObject(idx);
        if (o == null) return;
        if (editOnly) {
            renameDialog("Edit item", o.optString("text"), name -> {
                try { o.put("text", name); } catch (Exception ignored) {}
                saveStore(); checklistScreen(n);
            });
            return;
        }
        new AlertDialog.Builder(this).setTitle(o.optString("text"))
                .setItems(new String[]{"Rename", "Duplicate", "Delete"}, (di, w) -> {
                    try {
                        if (w == 0) {
                            renameDialog("Rename item", o.optString("text"), name -> {
                                try { o.put("text", name); } catch (Exception ignored) {}
                                saveStore(); checklistScreen(n);
                            });
                        } else if (w == 1) {
                            JSONObject c = new JSONObject(o.toString());
                            JSONArray a = new JSONArray();
                            for (int i = 0; i < n.checklist.length(); i++) {
                                a.put(n.checklist.get(i));
                                if (i == idx) a.put(c);
                            }
                            n.checklist = a; saveStore(); checklistScreen(n);
                        } else {
                            n.checklist.remove(idx); saveStore(); checklistScreen(n);
                        }
                    } catch (Exception ignored) {}
                }).show();
    }
    void progressSettings(Node n) {
        new AlertDialog.Builder(this).setTitle("Progress settings")
                .setItems(new String[]{"Save as template", "Change checklist / template",
                        "Clear checklist"}, (di, w) -> {
                    if (w == 0) {
                        renameDialog("Save template as",
                                n.checklistKind.isEmpty() ? "My template" : n.checklistKind,
                                name -> {
                                    try {
                                        JSONObject t = new JSONObject();
                                        t.put("id", newId()); t.put("name", name);
                                        JSONArray items = new JSONArray();
                                        for (int i = 0; i < n.checklist.length(); i++) {
                                            JSONObject o = n.checklist.optJSONObject(i);
                                            if (o != null) items.put(o.optString("text"));
                                        }
                                        t.put("items", items);
                                        templates.put(t);
                                    } catch (Exception ignored) {}
                                    saveStore();
                                    toast("Template saved: " + name);
                                });
                    } else if (w == 1) progressPicker(n);
                    else {
                        new AlertDialog.Builder(this).setTitle("Clear checklist?")
                                .setMessage("Progress for this artwork will be removed.")
                                .setPositiveButton("Clear", (d2, w2) -> {
                                    n.checklist = new JSONArray(); n.checklistKind = "";
                                    saveStore(); progressPicker(n);
                                }).setNegativeButton("Cancel", null).show();
                    }
                }).show();
    }

    // ---------- Widget management screens ----------
    JSONObject widgetAt(int i) { return widgets.optJSONObject(i); }
    JSONArray tabsOf(JSONObject w) {
        JSONArray t = w == null ? null : w.optJSONArray("tabs");
        if (t == null) { t = new JSONArray(); try { if (w != null) w.put("tabs", t); } catch (Exception ignored) {} }
        return t;
    }
    JSONObject newTab(String name, String kind) {
        JSONObject t = new JSONObject();
        try {
            t.put("id", newId()); t.put("name", name); t.put("kind", kind);
            t.put("items", new JSONArray());
        } catch (Exception ignored) {}
        return t;
    }
    void widgetListScreen() {
        screen = "widgetList";
        LinearLayout main = col(); main.setBackgroundColor(BG);
        LinearLayout top = screenTop("Widget");
        Button add = btn("＋ Add widget", ORANGE);
        add.setOnClickListener(x -> {
            renameDialog("Widget name", "Widget " + (widgets.length() + 1), name -> {
                try {
                    JSONObject w = new JSONObject();
                    w.put("id", newId()); w.put("name", name);
                    JSONArray tabs = new JSONArray();
                    tabs.put(newTab("Tab 1", "normal"));
                    w.put("tabs", tabs);
                    widgets.put(w);
                } catch (Exception ignored) {}
                saveStore(); widgetListScreen();
            });
        });
        top.addView(add);
        main.addView(top);
        if (widgets.length() == 0)
            main.addView(tv("\n  No widgets yet.\n  Tap Add widget, set up its tabs,\n"
                    + "  then Add to screen (or long-press your home screen → Widgets).",
                    15, MUT, false));
        VDrag vd = new VDrag(widgets.length(),
                idx -> widgetRow(idx),
                new Mover() {
                    public void move(int from, int to) { jsonMove(widgets, from, to); saveStore(); }
                    public void after() { widgetListScreen(); }
                });
        main.addView(vd.build(), new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
    }
    View widgetRow(int idx) {
        JSONObject w = widgetAt(idx);
        LinearLayout r = col();
        r.setPadding(dp(12), dp(10), dp(8), dp(10));
        r.setBackgroundColor(CARD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(8), dp(3), dp(8), dp(3)); r.setLayoutParams(lp);
        JSONArray tabs = tabsOf(w);
        r.addView(tv(w == null ? "?" : w.optString("name"), 16, TXT, true));
        r.addView(tv(tabs.length() + " tab(s)", 12, MUT, false));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout btns = row();
        Button edit = btnSmall("Edit", ORANGE);
        edit.setOnClickListener(x -> widgetEditScreen(idx));
        Button rename = btnSmall("Rename", PURPLE);
        rename.setOnClickListener(x -> renameDialog("Rename widget",
                w.optString("name"), name -> {
                    try { w.put("name", name); } catch (Exception ignored) {}
                    saveStore(); widgetListScreen();
                }));
        Button toScreen = btnSmall("Add to screen", PURPLE);
        toScreen.setOnClickListener(x -> pinWidget(idx));
        Button dup = btnSmall("Duplicate", PURPLE);
        dup.setOnClickListener(x -> {
            try {
                JSONObject c = new JSONObject(w.toString());
                c.put("id", newId());
                c.put("name", w.optString("name") + " copy");
                JSONArray ct = tabsOf(c);
                for (int i = 0; i < ct.length(); i++)
                    ct.getJSONObject(i).put("id", newId());
                widgets.put(c);
            } catch (Exception ignored) {}
            saveStore(); widgetListScreen();
        });
        Button del = btnSmall("Delete", 0xFFB03A3A);
        del.setOnClickListener(x -> new AlertDialog.Builder(this)
                .setTitle("Delete widget?")
                .setMessage(w.optString("name")
                        + "\n\nArtworks, notes and progress are not deleted.")
                .setPositiveButton("Delete", (di, ww) -> {
                    widgets.remove(idx); saveStore(); widgetListScreen();
                }).setNegativeButton("Cancel", null).show());
        btns.addView(edit); btns.addView(rename); btns.addView(toScreen);
        btns.addView(dup); btns.addView(del);
        hs.addView(btns);
        r.addView(hs);
        r.setOnClickListener(x -> widgetEditScreen(idx));
        return r;
    }
    void pinWidget(int idx) {
        try {
            AppWidgetManager awm = AppWidgetManager.getInstance(this);
            ComponentName cn = new ComponentName(this, ArtworkWidgetProvider.class);
            if (Build.VERSION.SDK_INT >= 26 && awm.isRequestPinAppWidgetSupported()) {
                JSONObject w = widgetAt(idx);
                Intent cb = new Intent(this, ArtworkWidgetProvider.class);
                cb.setAction(ArtworkWidgetProvider.ACTION_PINNED);
                if (w != null) cb.putExtra("configId", w.optString("id"));
                PendingIntent callback = PendingIntent.getBroadcast(this, idx + 5000, cb,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                boolean ok = awm.requestPinAppWidget(cn, null, callback);
                toast(ok ? "Follow the prompt to place the widget"
                        : "Long-press home screen → Widgets → Orange Artwork Organiser");
            } else {
                toast("Long-press home screen → Widgets → Orange Artwork Organiser");
            }
        } catch (Exception e) {
            toast("Long-press home screen → Widgets → Orange Artwork Organiser");
        }
    }
    int editWidgetIdx = -1;
    void widgetEditScreen(int idx) {
        screen = "widgetEdit"; editWidgetIdx = idx;
        JSONObject w = widgetAt(idx);
        if (w == null) { widgetListScreen(); return; }
        LinearLayout main = col(); main.setBackgroundColor(BG);
        main.addView(screenTop("Edit widget — " + w.optString("name")));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout btns = row(); btns.setPadding(dp(6), dp(4), dp(6), dp(4));
        Button addTab = btnSmall("＋ Add tab", ORANGE);
        addTab.setOnClickListener(x -> renameDialog("Tab name",
                "Tab " + (tabsOf(w).length() + 1), name -> {
                    tabsOf(w).put(newTab(name, "normal"));
                    saveStore(); widgetEditScreen(idx);
                }));
        Button addUrg = btnSmall("＋ Urgent tab", 0xFFB03A3A);
        addUrg.setOnClickListener(x -> {
            if (hasSpecialTab(w, "urgent")) { toast("Urgent tab already added"); return; }
            tabsOf(w).put(newTab("Urgent", "urgent"));
            saveStore(); widgetEditScreen(idx);
        });
        Button addAw = btnSmall("＋ Awaiting Review tab", 0xFFB07A1E);
        addAw.setOnClickListener(x -> {
            if (hasSpecialTab(w, "awaiting")) { toast("Awaiting Review tab already added"); return; }
            tabsOf(w).put(newTab("Awaiting Review", "awaiting"));
            saveStore(); widgetEditScreen(idx);
        });
        btns.addView(addTab); btns.addView(addUrg); btns.addView(addAw);
        hs.addView(btns);
        main.addView(hs);
        main.addView(tv("  Long-press to drag-sort tabs. Tap a tab to see its items.",
                12, MUT, false));
        JSONArray tabs = tabsOf(w);
        VDrag vd = new VDrag(tabs.length(),
                ti -> tabRow(idx, ti),
                new Mover() {
                    public void move(int from, int to) {
                        jsonMove(tabsOf(widgetAt(idx)), from, to); saveStore();
                    }
                    public void after() { widgetEditScreen(idx); }
                });
        main.addView(vd.build(), new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
    }
    boolean hasSpecialTab(JSONObject w, String kind) {
        JSONArray tabs = tabsOf(w);
        for (int i = 0; i < tabs.length(); i++)
            if (kind.equals(tabs.optJSONObject(i).optString("kind"))) return true;
        return false;
    }
    View tabRow(int wIdx, int tIdx) {
        JSONObject w = widgetAt(wIdx);
        JSONObject t = tabsOf(w).optJSONObject(tIdx);
        LinearLayout r = col();
        r.setPadding(dp(12), dp(10), dp(8), dp(10));
        r.setBackgroundColor(CARD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(8), dp(3), dp(8), dp(3)); r.setLayoutParams(lp);
        String kind = t == null ? "normal" : t.optString("kind", "normal");
        int count;
        if (kind.equals("urgent")) count = countStatus(true);
        else if (kind.equals("awaiting")) count = countStatus(false);
        else count = t == null || t.optJSONArray("items") == null
                ? 0 : t.optJSONArray("items").length();
        r.addView(tv((t == null ? "?" : t.optString("name"))
                + (kind.equals("normal") ? "" : "  (" + kind + ")"), 16, TXT, true));
        r.addView(tv(count + " item(s)", 12, MUT, false));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout btns = row();
        Button rename = btnSmall("Rename", PURPLE);
        rename.setOnClickListener(x -> renameDialog("Rename tab",
                t.optString("name"), name -> {
                    try { t.put("name", name); } catch (Exception ignored) {}
                    saveStore(); widgetEditScreen(wIdx);
                }));
        Button dup = btnSmall("Duplicate", PURPLE);
        dup.setOnClickListener(x -> {
            try {
                JSONObject c = new JSONObject(t.toString());
                c.put("id", newId());
                c.put("name", t.optString("name") + " copy");
                if (!kind.equals("normal")) c.put("kind", "normal");
                tabsOf(w).put(c);
            } catch (Exception ignored) {}
            saveStore(); widgetEditScreen(wIdx);
        });
        Button del = btnSmall("Delete", 0xFFB03A3A);
        del.setOnClickListener(x -> new AlertDialog.Builder(this)
                .setTitle("Delete tab?")
                .setMessage(t.optString("name")
                        + "\n\nArtworks stay in the app; only this tab listing goes.")
                .setPositiveButton("Delete", (di, ww) -> {
                    tabsOf(w).remove(tIdx); saveStore(); widgetEditScreen(wIdx);
                }).setNegativeButton("Cancel", null).show());
        btns.addView(rename); btns.addView(dup); btns.addView(del);
        hs.addView(btns);
        r.addView(hs);
        r.setOnClickListener(x -> tabContentsScreen(wIdx, tIdx));
        return r;
    }
    void tabContentsScreen(int wIdx, int tIdx) {
        screen = "tabContents";
        JSONObject w = widgetAt(wIdx);
        JSONObject t = tabsOf(w).optJSONObject(tIdx);
        if (t == null) { widgetEditScreen(wIdx); return; }
        String kind = t.optString("kind", "normal");
        LinearLayout main = col(); main.setBackgroundColor(BG);
        main.addView(screenTop(t.optString("name") + " — items"));
        if (!kind.equals("normal")) {
            main.addView(tv("\n  This tab automatically shows "
                    + (kind.equals("urgent") ? "Urgent" : "Awaiting Review")
                    + " items.\n  Mark/unmark items from their ☰ menu in the app.",
                    15, MUT, false));
            setContentView(main);
            return;
        }
        JSONArray items = t.optJSONArray("items");
        if (items == null) { items = new JSONArray(); try { t.put("items", items); } catch (Exception ignored) {} }
        if (items.length() == 0)
            main.addView(tv("\n  No items in this tab yet.\n"
                    + "  Add from an artwork's ☰ → Widget in the app.", 15, MUT, false));
        final JSONArray itemsF = items;
        VDrag vd = new VDrag(items.length(),
                ii -> {
                    Node n = byId(itemsF.optString(ii));
                    LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setPadding(dp(10), dp(8), dp(8), dp(8));
                    r.setBackgroundColor(CARD);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                    lp.setMargins(dp(8), dp(3), dp(8), dp(3)); r.setLayoutParams(lp);
                    ImageView iv = new ImageView(this);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(0xFF555555);
                    r.addView(iv, new LinearLayout.LayoutParams(dp(56), dp(56)));
                    if (n != null) loadNodeThumb(n, iv);
                    TextView name = tv(n == null ? "(removed)" : n.displayName(), 15, TXT, false);
                    name.setPadding(dp(10), 0, 0, 0);
                    r.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                    Button remove = btnSmall("Remove", 0xFFB03A3A);
                    remove.setOnClickListener(x -> {
                        itemsF.remove(ii); saveStore(); tabContentsScreen(wIdx, tIdx);
                    });
                    r.addView(remove);
                    return r;
                },
                new Mover() {
                    public void move(int from, int to) { jsonMove(itemsF, from, to); saveStore(); }
                    public void after() { tabContentsScreen(wIdx, tIdx); }
                });
        main.addView(vd.build(), new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
    }

    // ---------- inbuilt explorer 0.03 (CSP Organiser explorer 1:1 layout/
    // behaviour as applicable to Add/Relink: sidebar/tabs, ← Back + ↑,
    // sort, grid/list, multi-select in place, favourites, preview) ----------
    boolean exGrid = true;
    String exSort = "Date"; boolean exSortAsc = false;
    Button exBackBtn, exUpBtn, exGridBtn, exNewFolderBtn;
    TextView exSortTv;
    final HashMap<String, View[]> exCellRefs = new HashMap<>(); // path -> [root, circle]
    static class ExNav { String loc; boolean virtual; File dir;
        ExNav(String l, boolean v, File d) { loc = l; virtual = v; dir = d; } }
    final ArrayDeque<ExNav> exNavStack = new ArrayDeque<>();
    void exPushNav() { exNavStack.push(new ExNav(exLoc, exVirtual, exDir)); }
    boolean exCanBack() {
        return !exNavStack.isEmpty()
                || (!exVirtual && exDir != null && !exDir.equals(root)
                    && exDir.getParentFile() != null);
    }
    boolean exGoBack() {
        if (!exNavStack.isEmpty()) {
            ExNav n = exNavStack.pop();
            exLoc = n.loc; exVirtual = n.virtual; exDir = n.dir;
            exSelected.clear();
            buildExplorer(); refreshExplorer();
            return true;
        }
        if (!exVirtual && exDir != null && !exDir.equals(root)
                && exDir.getParentFile() != null) {
            exDir = exDir.getParentFile(); exSelected.clear();
            buildExplorer(); refreshExplorer();
            return true;
        }
        return false;
    }
    boolean exCanUp() {
        return !exVirtual && exDir != null && !exDir.equals(root)
                && exDir.getParentFile() != null;
    }
    boolean exGoUp() {
        if (!exCanUp()) return false;
        exPushNav();
        exDir = exDir.getParentFile();
        if (exDir.equals(root)) exLoc = "Internal storage";
        else if (exDir.equals(new File(root, "Documents"))) exLoc = "Documents";
        else if (exDir.equals(new File(root, "Documents/Clip Studio"))) exLoc = "Clip Studio";
        else if (exDir.equals(new File(root, "Download"))) exLoc = "Downloads";
        exSelected.clear();
        buildExplorer(); refreshExplorer();
        return true;
    }
    ArrayList<String> exFavourites() {
        ArrayList<String> out = new ArrayList<>();
        String s = getSharedPreferences("art", MODE_PRIVATE).getString("exFavs", "");
        if (!s.isEmpty()) out.addAll(Arrays.asList(s.split("\n")));
        return out;
    }
    void exSaveFavourites(ArrayList<String> f) {
        getSharedPreferences("art", MODE_PRIVATE).edit()
                .putString("exFavs", String.join("\n", f)).apply();
    }
    void buildExplorer() {
        screen = "explorer";
        boolean wide = exWide();
        LinearLayout main = col(); main.setBackgroundColor(BG);
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(6), dp(2));
        TextView title = tv(locateMode ? "Relink" : "Add Artwork", 17, ORANGE, true);
        title.setSingleLine(true);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        HorizontalScrollView ahs = new HorizontalScrollView(this);
        ahs.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = row(); actions.setGravity(Gravity.CENTER_VERTICAL);
        exNewFolderBtn = btn("+ New Folder", ORANGE);
        exNewFolderBtn.setTypeface(Typeface.DEFAULT_BOLD);
        exNewFolderBtn.setOnClickListener(x -> exNewFolder());
        Button cancel = btn("Cancel", CARD);
        cancel.setOnClickListener(x -> buildMain());
        Button addBtn = btn(locateMode ? "Use selected" : "Add Selected", ORANGE);
        addBtn.setOnClickListener(x -> explorerDone());
        exGridBtn = btn(exGrid ? "▦" : "☰", CARD);
        exGridBtn.setOnClickListener(x -> { exGrid = !exGrid; buildExplorer(); renderExplorer(); });
        Button dots = btn("⋮", CARD);
        dots.setOnClickListener(x -> exDots());
        actions.addView(exNewFolderBtn); actions.addView(cancel);
        actions.addView(addBtn); actions.addView(exGridBtn); actions.addView(dots);
        ahs.addView(actions);
        top.addView(ahs, new LinearLayout.LayoutParams(0, -2, 2));
        main.addView(top);

        LinearLayout sub = row(); sub.setGravity(Gravity.CENTER_VERTICAL);
        sub.setPadding(dp(8), 0, dp(8), dp(4));
        exBackBtn = btn("← Back", CARD);
        exBackBtn.setOnClickListener(x -> { if (!exGoBack()) toast("Already at the start"); });
        sub.addView(exBackBtn);
        exUpBtn = btn("↑", CARD);
        exUpBtn.setTextSize(18); exUpBtn.setTypeface(Typeface.DEFAULT_BOLD);
        exUpBtn.setContentDescription("Up one folder");
        exUpBtn.setOnClickListener(x -> { if (!exGoUp()) toast("Already at the top folder"); });
        sub.addView(exUpBtn);
        exPath = tv("", 13, MUT, false); exPath.setSingleLine(true);
        exPath.setEllipsize(android.text.TextUtils.TruncateAt.START);
        sub.addView(exPath, new LinearLayout.LayoutParams(0, -2, 1));
        exSel = tv("", 13, ORANGE, true); sub.addView(exSel);
        exSortTv = tv("", 13, MUT, false);
        exSortTv.setPadding(dp(8), 0, dp(4), 0);
        exSortTv.setOnClickListener(x -> exSortMenu());
        sub.addView(exSortTv);
        Button all = btn("Select All", CARD);
        all.setOnClickListener(x -> {
            if (!locateMode) for (File f : exItems) if (f.isFile()) exSelected.add(f.getAbsolutePath());
            exUpdateSelectionUi();
        });
        Button clr = btn("Clear", CARD);
        clr.setOnClickListener(x -> { exSelected.clear(); exUpdateSelectionUi(); });
        sub.addView(all); sub.addView(clr);
        main.addView(sub);

        LinearLayout body = wide ? row() : col();
        exSidebar = wide ? col() : row();
        exSidebar.setBackgroundColor(SIDE);
        if (wide) {
            ScrollView ss = new ScrollView(this); ss.addView(exSidebar);
            body.addView(ss, new LinearLayout.LayoutParams(dp(190), -1));
        } else {
            HorizontalScrollView hs = new HorizontalScrollView(this); hs.addView(exSidebar);
            body.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        }
        exContent = col();
        ScrollView cs = new ScrollView(this); cs.addView(exContent);
        body.addView(cs, new LinearLayout.LayoutParams(-1, -1, 1));
        main.addView(body, new LinearLayout.LayoutParams(-1, -1, 1));
        setContentView(main);
        buildExSidebar(wide);
        exUpdateBar();
    }
    String[] exLocsAll() {
        return new String[]{"Recent items", "Clip Studio", "Favourites",
                "Documents", "Downloads", "Internal storage"};
    }
    void buildExSidebar(boolean wide) {
        exSidebar.removeAllViews();
        if (wide) {
            TextView h = tv("Open", 20, TXT, true);
            h.setPadding(dp(14), dp(12), dp(8), dp(8)); exSidebar.addView(h);
        }
        for (String l : exLocsAll()) {
            if (l.equals("Clip Studio") && !exLocDir(l).isDirectory()) continue;
            TextView t = tv((l.equals("Favourites") ? "★ " : "📁 ") + l, 15,
                    l.equals(exLoc) ? ORANGE : TXT, l.equals(exLoc));
            t.setPadding(dp(14), dp(11), dp(14), dp(11)); t.setSingleLine(true);
            t.setOnClickListener(x -> {
                exPushNav();
                exLoc = l; exSelected.clear();
                exVirtual = l.equals("Recent items") || l.equals("Favourites");
                exDir = exVirtual ? null : exLocDir(l);
                buildExSidebar(wide); refreshExplorer();
            });
            exSidebar.addView(t);
        }
        if (wide) {
            for (String f : exFavourites()) {
                File d = new File(f);
                TextView t = tv("   " + d.getName(), 14, MUT, false);
                t.setPadding(dp(14), dp(8), dp(8), dp(8)); t.setSingleLine(true);
                t.setOnClickListener(x -> {
                    exPushNav();
                    exLoc = "Favourites"; exVirtual = false; exDir = d; exSelected.clear();
                    buildExSidebar(true); refreshExplorer();
                });
                t.setOnLongClickListener(x -> { exFavMenu(d); return true; });
                exSidebar.addView(t);
            }
        }
    }
    void exFavMenu(File d) {
        ArrayList<String> favs = exFavourites();
        boolean is = favs.contains(d.getAbsolutePath());
        new AlertDialog.Builder(this).setTitle(d.getName())
                .setItems(new String[]{is ? "Remove from Favourites" : "Add to Favourites", "Open"},
                        (di, w) -> {
                            if (w == 1) {
                                exPushNav(); exLoc = "Favourites"; exVirtual = false;
                                exDir = d; exSelected.clear();
                                buildExplorer(); refreshExplorer(); return;
                            }
                            if (is) favs.remove(d.getAbsolutePath());
                            else favs.add(d.getAbsolutePath());
                            exSaveFavourites(favs);
                            toast(is ? "Removed from Favourites" : "Added to Favourites");
                            buildExplorer(); refreshExplorer();
                        }).show();
    }
    void exUpdateBar() {
        if (exPath == null) return;
        String p;
        if (exLoc.equals("Recent items") && exVirtual)
            p = "Recent artworks (Documents + Downloads)";
        else if (exLoc.equals("Favourites") && exVirtual)
            p = "Favourites — tap a directory, long-press to remove";
        else if (exDir != null)
            p = exDir.getAbsolutePath().replace(root.getAbsolutePath(), "Internal storage");
        else p = exLoc;
        exPath.setText(p);
        exSel.setText(exSelected.isEmpty() ? "" : "Selected: " + exSelected.size());
        exSortTv.setText("Sort: " + (exSort.equals("Date") ? "Last modified" : exSort)
                + (exSortAsc ? " ↑" : " ↓"));
        if (exBackBtn != null) {
            exBackBtn.setEnabled(exCanBack());
            exBackBtn.setAlpha(exCanBack() ? 1f : 0.4f);
        }
        if (exUpBtn != null) {
            exUpBtn.setEnabled(exCanUp());
            exUpBtn.setAlpha(exCanUp() ? 1f : 0.4f);
        }
        boolean canCreate = !exVirtual && exDir != null;
        if (exNewFolderBtn != null) {
            exNewFolderBtn.setEnabled(canCreate);
            exNewFolderBtn.setAlpha(canCreate ? 1f : 0.4f);
        }
    }
    void exSortMenu() {
        String[] opts = {"Name", "Last modified", "Size"};
        new AlertDialog.Builder(this).setTitle("Sort by")
                .setItems(opts, (di, w) -> {
                    String s = w == 0 ? "Name" : w == 1 ? "Date" : "Size";
                    if (exSort.equals(s)) exSortAsc = !exSortAsc;
                    else { exSort = s; exSortAsc = s.equals("Name"); }
                    sortExItems(); renderExplorer(); exUpdateBar();
                }).show();
    }
    void sortExItems() {
        Comparator<File> cmp;
        if (exSort.equals("Name")) cmp = Comparator.comparing(f -> f.getName().toLowerCase());
        else if (exSort.equals("Size")) cmp = Comparator.comparingLong(File::length);
        else cmp = Comparator.comparingLong(File::lastModified);
        if (!exSortAsc) cmp = cmp.reversed();
        final Comparator<File> c = cmp;
        exItems.sort((a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return c.compare(a, b);
        });
    }
    void exDots() {
        ArrayList<String> opts = new ArrayList<>(Arrays.asList(
                "Sort…", exGrid ? "List view" : "Grid view",
                "Select All", "Clear selection"));
        boolean canFav = !exVirtual && exDir != null;
        if (canFav) opts.add(exFavourites().contains(exDir.getAbsolutePath())
                ? "Remove this folder from Favourites" : "Add this folder to Favourites");
        if (exDir != null) opts.add("Open file location (Android Files)");
        new AlertDialog.Builder(this).setTitle(locateMode ? "Relink" : "Add Artwork")
                .setItems(opts.toArray(new String[0]), (di, w) -> {
                    String o = opts.get(w);
                    if (o.equals("Sort…")) exSortMenu();
                    else if (o.endsWith("view")) { exGrid = !exGrid; buildExplorer(); renderExplorer(); }
                    else if (o.equals("Select All")) {
                        if (!locateMode) for (File f : exItems)
                            if (f.isFile()) exSelected.add(f.getAbsolutePath());
                        exUpdateSelectionUi();
                    } else if (o.equals("Clear selection")) {
                        exSelected.clear(); exUpdateSelectionUi();
                    } else if (o.contains("Favourites")) {
                        ArrayList<String> favs = exFavourites();
                        if (favs.contains(exDir.getAbsolutePath()))
                            favs.remove(exDir.getAbsolutePath());
                        else favs.add(exDir.getAbsolutePath());
                        exSaveFavourites(favs);
                        toast("Favourites updated");
                        buildExplorer(); refreshExplorer();
                    } else if (o.startsWith("Open file location")) openFileLocation(exDir);
                }).show();
    }
    void exNewFolder() {
        if (exVirtual || exDir == null) { toast("Open a folder first, then tap + New Folder"); return; }
        final File parent = exDir;
        EditText et = new EditText(this);
        et.setHint("Folder name"); et.setSingleLine(true); et.setSelectAllOnFocus(true);
        String where = parent.getAbsolutePath().replace(root.getAbsolutePath(), "Internal storage");
        new AlertDialog.Builder(this).setTitle("Create New Folder")
                .setMessage("In: " + where).setView(et)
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
                    if (d.mkdir()) { toast("Created folder " + n); refreshExplorer(); }
                    else toast("Could not create folder " + n);
                }).setNegativeButton("Cancel", null).show();
    }
    void renderExplorer() {
        if (!explorerOpen || exContent == null) return;
        exCellRefs.clear();
        exContent.removeAllViews();
        exUpdateBar();
        if (exItems.isEmpty()) {
            exContent.addView(tv(exLoc.equals("Favourites") && exVirtual
                    ? "\n  No favourite directories yet.\n  Open a folder, then ⋮ → Add this folder to Favourites,\n  or long-press any folder."
                    : "\n  No artworks here.", 15, MUT, false));
            if (!exVirtual && exDir != null) {
                Button nf = btn("+ New Folder", ORANGE);
                nf.setTypeface(Typeface.DEFAULT_BOLD);
                nf.setOnClickListener(x -> exNewFolder());
                LinearLayout wrap = row();
                wrap.setPadding(dp(8), dp(10), dp(8), dp(8));
                wrap.addView(nf);
                exContent.addView(wrap);
            }
            return;
        }
        if (exGrid) {
            int cols = Math.max(2, getResources().getDisplayMetrics().widthPixels / dp(150));
            LinearLayout rowL = null;
            for (int i = 0; i < exItems.size(); i++) {
                if (i % cols == 0) { rowL = row(); exContent.addView(rowL); }
                rowL.addView(exCell(exItems.get(i)), new LinearLayout.LayoutParams(0, -2, 1));
            }
            while (rowL != null && rowL.getChildCount() < cols)
                rowL.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        } else {
            for (File f : exItems) exContent.addView(exListRow(f));
        }
    }
    void exStyleCell(View c, TextView circle, boolean sel) {
        if (exGrid) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(sel ? SEL : CARD); bg.setCornerRadius(dp(12));
            if (sel) bg.setStroke(dp(2), ORANGE);
            c.setBackground(bg);
            circle.setText(sel ? "●" : "○");
            circle.setTextColor(sel ? ORANGE : 0xFFFFFFFF);
        } else {
            c.setBackgroundColor(sel ? SEL : BG);
            circle.setText(sel ? "● " : "○ ");
            circle.setTextColor(sel ? ORANGE : MUT);
        }
    }
    // selection updates in place (CSP Organiser 0.03 flicker fix)
    void exUpdateSelectionUi() {
        for (Map.Entry<String, View[]> e : exCellRefs.entrySet()) {
            boolean sel = exSelected.contains(e.getKey());
            exStyleCell(e.getValue()[0], (TextView) e.getValue()[1], sel);
        }
        exUpdateBar();
    }
    View exCell(File f) {
        boolean sel = exSelected.contains(f.getAbsolutePath());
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
        exStyleCell(c, circle, sel);
        circle.setShadowLayer(3, 0, 0, 0xFF000000);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2);
        cp.gravity = Gravity.TOP | Gravity.START; cp.setMargins(dp(4), 0, 0, 0);
        fr.addView(circle, cp);
        c.addView(fr, new LinearLayout.LayoutParams(-1, dp(120)));
        TextView name = tv(f.getName(), 13, TXT, false);
        name.setGravity(Gravity.CENTER); name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(name);
        TextView meta = tv(f.isDirectory() ? "Folder"
                : extOf(f).toUpperCase() + "  " + fmtSize(f.length()), 11, MUT, false);
        meta.setGravity(Gravity.CENTER); c.addView(meta);
        loadThumb(f, iv, 360);
        exCellRefs.put(f.getAbsolutePath(), new View[]{c, circle});
        c.setOnClickListener(x -> exTap(f));
        c.setOnLongClickListener(x -> { exLong(f); return true; });
        return c;
    }
    View exListRow(File f) {
        boolean sel = exSelected.contains(f.getAbsolutePath());
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView circle = tv(sel ? "● " : "○ ", 18, sel ? ORANGE : MUT, true);
        exStyleCell(r, circle, sel);
        r.addView(circle);
        ImageView iv = new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF555555);
        r.addView(iv, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout tx = col(); tx.setPadding(dp(10), 0, 0, 0);
        tx.addView(tv(f.getName(), 15, TXT, false));
        tx.addView(tv(f.isDirectory() ? "Folder" : fmtSize(f.length()) + "  ·  "
                + new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH)
                        .format(new Date(f.lastModified())), 12, MUT, false));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        loadThumb(f, iv, 360);
        exCellRefs.put(f.getAbsolutePath(), new View[]{r, circle});
        r.setOnClickListener(x -> exTap(f));
        r.setOnLongClickListener(x -> { exLong(f); return true; });
        return r;
    }
    void exTap(File f) {
        if (f.isDirectory()) {
            exPushNav();
            exDir = f; exVirtual = false;
            if (exLoc.equals("Recent items")) exLoc = "Internal storage";
            exSelected.clear();
            buildExplorer(); refreshExplorer();
            return;
        }
        String p = f.getAbsolutePath();
        if (locateMode) { exSelected.clear(); exSelected.add(p); }
        else if (exSelected.contains(p)) exSelected.remove(p);
        else exSelected.add(p);
        exUpdateSelectionUi();
    }
    void exLong(File f) {
        if (f.isDirectory()) {
            ArrayList<String> favs = exFavourites();
            boolean is = favs.contains(f.getAbsolutePath());
            new AlertDialog.Builder(this).setTitle(f.getName())
                    .setItems(new String[]{"Open",
                            is ? "Remove from Favourites" : "Add to Favourites",
                            "Open file location"}, (di, w) -> {
                        if (w == 0) {
                            exPushNav(); exDir = f; exVirtual = false;
                            if (exLoc.equals("Recent items")) exLoc = "Internal storage";
                            exSelected.clear(); buildExplorer(); refreshExplorer();
                        } else if (w == 1) {
                            if (is) favs.remove(f.getAbsolutePath());
                            else favs.add(f.getAbsolutePath());
                            exSaveFavourites(favs);
                            toast("Favourites updated");
                            buildExplorer(); refreshExplorer();
                        } else openFileLocation(f);
                    }).show();
            return;
        }
        LinearLayout c = col(); c.setPadding(dp(12), dp(8), dp(12), dp(8));
        ImageView iv = new ImageView(this); iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        c.addView(iv, new LinearLayout.LayoutParams(-1, dp(360)));
        c.addView(tv(f.getName() + "\n" + f.getAbsolutePath() + "\n" + fmtSize(f.length()),
                13, MUT, false));
        Button locBtn = btn("Open file location", PURPLE);
        locBtn.setOnClickListener(x -> openFileLocation(f));
        c.addView(locBtn);
        loadThumb(f, iv, 900);
        new AlertDialog.Builder(this).setView(c)
                .setPositiveButton(exSelected.contains(f.getAbsolutePath())
                        ? "Deselect" : "Select", (di, w) -> exTap(f))
                .setNeutralButton("Open", (di, w) -> {
                    if (!OpenUtil.openArtwork(this, f, true))
                        OpenUtil.openWithChooser(this, f);
                })
                .setNegativeButton("Close", null).show();
    }

    @Override public void onBackPressed() {
        switch (screen) {
            case "notes":
                saveRichNotes();
                notesNode = null; notesEt = null;
                backToMainOrFinish();
                return;
            case "progress":
            case "picker":
                backToMainOrFinish();
                return;
            case "widgetList":
                buildMain(); return;
            case "widgetEdit":
                widgetListScreen(); return;
            case "tabContents":
                widgetEditScreen(editWidgetIdx); return;
            case "explorer":
                if (exGoBack()) return;
                buildMain(); return;
            default:
                if (isVirtual(curFolder)) { curFolder = "box"; render(); return; }
                if (!curFolder.equals("box")) {
                    Node n = byId(curFolder);
                    curFolder = n == null ? "box" : n.parent;
                    render(); return;
                }
                super.onBackPressed();
        }
    }
    @Override protected void onPause() {
        super.onPause();
        if (screen.equals("notes")) saveRichNotes();
    }
    void refreshExplorer() {
        exUpdateBar();
        final int gen = ++exGen;
        exContent.removeAllViews();
        exContent.addView(tv("  Loading…", 15, MUT, false));
        pool.execute(() -> {
            ArrayList<File> list = loadExItems();
            ui.post(() -> {
                if (gen == exGen && explorerOpen) {
                    exItems = list; sortExItems(); renderExplorer();
                }
            });
        });
    }
    ArrayList<File> loadExItems() {
        if (exLoc.equals("Favourites") && exVirtual) {
            ArrayList<File> out = new ArrayList<>();
            for (String f : exFavourites()) {
                File d = new File(f);
                if (d.isDirectory()) out.add(d);
            }
            return out;
        }
        return loadExItemsOld();
    }
    void notesDialog(Node n) { notesScreen(n); }
}
