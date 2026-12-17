package com.orangecat.artworkorganiser;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** Home-screen widget (4x4 default, resizable): browser-like tabs in the
 * app colour style, each tab a grid of assigned items like the main
 * screen (thumbnail, progress bar under it, name, Open/Notes/Progress).
 * Notes/Progress open that screen in the app; Back there closes the app
 * back to the home screen. Open opens CSP/chooser as in the app.
 * Android RemoteViews widgets cannot do true drag-and-drop, so moving an
 * item to another tab is: tap the item's Move button, then tap the
 * target tab (closest possible equivalent). */
public class ArtworkWidgetProvider extends AppWidgetProvider {
    static final String ACTION_TAB = "com.orangecat.artworkorganiser.W_TAB";
    static final String ACTION_ITEM = "com.orangecat.artworkorganiser.W_ITEM";
    static final String ACTION_PINNED = "com.orangecat.artworkorganiser.W_PINNED";

    static JSONObject loadStore(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "artwork-organiser.json");
            if (!f.isFile()) return new JSONObject();
            byte[] data = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < data.length && (n = in.read(data, off, data.length - off)) > 0)
                    off += n;
            }
            return new JSONObject(new String(data, StandardCharsets.UTF_8));
        } catch (Exception e) { return new JSONObject(); }
    }
    static SharedPreferences state(Context ctx) {
        return ctx.getSharedPreferences("widgetstate", Context.MODE_PRIVATE);
    }
    /** Which configured widget (☰ → Widget list) this home-screen widget shows. */
    static JSONObject configFor(Context ctx, JSONObject store, int appWidgetId) {
        JSONArray widgets = store.optJSONArray("widgets");
        if (widgets == null || widgets.length() == 0) return null;
        String mapped = state(ctx).getString("map_" + appWidgetId, "");
        for (int i = 0; i < widgets.length(); i++) {
            JSONObject w = widgets.optJSONObject(i);
            if (w != null && mapped.equals(w.optString("id"))) return w;
        }
        // unmapped (placed from launcher): first config not shown elsewhere
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (String k : state(ctx).getAll().keySet())
            if (k.startsWith("map_")) used.add(state(ctx).getString(k, ""));
        JSONObject pick = widgets.optJSONObject(0);
        for (int i = 0; i < widgets.length(); i++) {
            JSONObject w = widgets.optJSONObject(i);
            if (w != null && !used.contains(w.optString("id"))) { pick = w; break; }
        }
        if (pick != null)
            state(ctx).edit().putString("map_" + appWidgetId, pick.optString("id")).apply();
        return pick;
    }
    static JSONArray tabsOf(JSONObject w) {
        JSONArray t = w == null ? null : w.optJSONArray("tabs");
        return t == null ? new JSONArray() : t;
    }
    static JSONObject currentTab(Context ctx, JSONObject w, int appWidgetId) {
        JSONArray tabs = tabsOf(w);
        if (tabs.length() == 0) return null;
        String tabId = state(ctx).getString("tab_" + appWidgetId, "");
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject t = tabs.optJSONObject(i);
            if (t != null && tabId.equals(t.optString("id"))) return t;
        }
        return tabs.optJSONObject(0);
    }
    static JSONObject nodeById(JSONObject store, String id) {
        JSONArray nodes = store.optJSONArray("nodes");
        if (nodes == null) return null;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n != null && id.equals(n.optString("id"))) return n;
        }
        return null;
    }
    /** Item node ids for a tab: normal = assigned, urgent/awaiting = marked. */
    static ArrayList<String> tabItemIds(JSONObject store, JSONObject tab) {
        ArrayList<String> out = new ArrayList<>();
        if (tab == null) return out;
        String kind = tab.optString("kind", "normal");
        if (kind.equals("normal")) {
            JSONArray items = tab.optJSONArray("items");
            if (items != null) for (int i = 0; i < items.length(); i++) {
                String id = items.optString(i);
                if (nodeById(store, id) != null) out.add(id);
            }
        } else {
            JSONArray nodes = store.optJSONArray("nodes");
            ArrayList<JSONObject> marked = new ArrayList<>();
            if (nodes != null) for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n != null && n.optBoolean(kind.equals("urgent") ? "urgent" : "awaiting"))
                    marked.add(n);
            }
            String key = kind.equals("urgent") ? "urgentOrder" : "awaitingOrder";
            marked.sort((a, b) -> Integer.compare(a.optInt(key), b.optInt(key)));
            for (JSONObject n : marked) out.add(n.optString("id"));
        }
        return out;
    }

    static void updateAll(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, ArtworkWidgetProvider.class));
        for (int id : ids) updateOne(ctx, awm, id);
    }
    static void updateOne(Context ctx, AppWidgetManager awm, int appWidgetId) {
        JSONObject store = loadStore(ctx);
        JSONObject w = configFor(ctx, store, appWidgetId);
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_artwork);
        if (w == null) {
            rv.setTextViewText(R.id.widget_title, "Orange Artwork Organiser");
            rv.setTextViewText(R.id.widget_hint,
                    "Open the app → ☰ → Widget to set up tabs");
            rv.setViewVisibility(R.id.widget_hint, View.VISIBLE);
            awm.updateAppWidget(appWidgetId, rv);
            return;
        }
        rv.setTextViewText(R.id.widget_title, w.optString("name", "Artwork"));
        JSONObject cur = currentTab(ctx, w, appWidgetId);
        String moveNode = state(ctx).getString("move_" + appWidgetId, "");
        if (!moveNode.isEmpty()) {
            JSONObject mn = nodeById(store, moveNode);
            rv.setTextViewText(R.id.widget_hint, "Moving "
                    + (mn == null ? "item" : displayName(mn))
                    + " — tap the target tab (tap Move again to cancel)");
            rv.setViewVisibility(R.id.widget_hint, View.VISIBLE);
        } else {
            rv.setViewVisibility(R.id.widget_hint, View.GONE);
        }
        // browser-like tab bar
        rv.removeAllViews(R.id.widget_tabs);
        JSONArray tabs = tabsOf(w);
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject t = tabs.optJSONObject(i);
            if (t == null) continue;
            RemoteViews tab = new RemoteViews(ctx.getPackageName(), R.layout.widget_tab);
            boolean active = cur != null && t.optString("id").equals(cur.optString("id"));
            tab.setTextViewText(R.id.tab_btn, t.optString("name", "Tab"));
            tab.setInt(R.id.tab_btn, "setBackgroundColor",
                    active ? 0xFFFF7900 : 0xFF3D3D3D);
            tab.setTextColor(R.id.tab_btn, active ? 0xFFFFFFFF : 0xFFB8B8B8);
            Intent intent = new Intent(ctx, ArtworkWidgetProvider.class);
            intent.setAction(ACTION_TAB);
            intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
            intent.putExtra("tabId", t.optString("id"));
            intent.setData(Uri.parse("artwidget://tab/" + appWidgetId + "/" + t.optString("id")));
            PendingIntent pi = PendingIntent.getBroadcast(ctx,
                    appWidgetId * 1000 + i, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            tab.setOnClickPendingIntent(R.id.tab_btn, pi);
            rv.addView(R.id.widget_tabs, tab);
        }
        // items grid (collection)
        Intent svc = new Intent(ctx, ArtworkWidgetService.class);
        svc.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        svc.setData(Uri.parse("artwidget://items/" + appWidgetId));
        rv.setRemoteAdapter(R.id.widget_grid, svc);
        rv.setEmptyView(R.id.widget_grid, R.id.widget_empty);
        Intent template = new Intent(ctx, ArtworkWidgetProvider.class);
        template.setAction(ACTION_ITEM);
        template.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        PendingIntent tpi = PendingIntent.getBroadcast(ctx, appWidgetId, template,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        rv.setPendingIntentTemplate(R.id.widget_grid, tpi);
        awm.updateAppWidget(appWidgetId, rv);
        awm.notifyAppWidgetViewDataChanged(appWidgetId, R.id.widget_grid);
    }
    static String displayName(JSONObject n) {
        if (n.optBoolean("folder")) return n.optString("name");
        String path = n.optString("path");
        if (!path.isEmpty()) return new File(path).getName();
        return n.optString("name");
    }

    @Override public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        for (int id : ids) updateOne(ctx, awm, id);
    }
    @Override public void onDeleted(Context ctx, int[] ids) {
        SharedPreferences.Editor e = state(ctx).edit();
        for (int id : ids) {
            e.remove("map_" + id); e.remove("tab_" + id);
            e.remove("move_" + id); e.remove("moveFrom_" + id);
        }
        e.apply();
    }
    @Override public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        String action = intent.getAction();
        int appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID);
        if (ACTION_PINNED.equals(action)) {
            String configId = intent.getStringExtra("configId");
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID && configId != null)
                state(ctx).edit().putString("map_" + appWidgetId, configId).apply();
            updateAll(ctx);
            return;
        }
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return;
        JSONObject store = loadStore(ctx);
        JSONObject w = configFor(ctx, store, appWidgetId);
        if (ACTION_TAB.equals(action)) {
            String tabId = intent.getStringExtra("tabId");
            String moveNode = state(ctx).getString("move_" + appWidgetId, "");
            String moveFrom = state(ctx).getString("moveFrom_" + appWidgetId, "");
            if (!moveNode.isEmpty() && w != null && !tabId.equals(moveFrom)) {
                JSONObject target = null, source = null;
                JSONArray tabs = tabsOf(w);
                for (int i = 0; i < tabs.length(); i++) {
                    JSONObject t = tabs.optJSONObject(i);
                    if (t == null) continue;
                    if (tabId.equals(t.optString("id"))) target = t;
                    if (moveFrom.equals(t.optString("id"))) source = t;
                }
                if (target != null && !target.optString("kind", "normal").equals("normal")) {
                    Toast.makeText(ctx, "Urgent/Awaiting tabs fill automatically",
                            Toast.LENGTH_LONG).show();
                } else if (target != null && source != null) {
                    try {
                        JSONArray sItems = source.optJSONArray("items");
                        JSONArray keep = new JSONArray();
                        if (sItems != null) for (int i = 0; i < sItems.length(); i++)
                            if (!moveNode.equals(sItems.optString(i)))
                                keep.put(sItems.optString(i));
                        source.put("items", keep);
                        JSONArray tItems = target.optJSONArray("items");
                        if (tItems == null) { tItems = new JSONArray(); target.put("items", tItems); }
                        boolean has = false;
                        for (int i = 0; i < tItems.length(); i++)
                            if (moveNode.equals(tItems.optString(i))) has = true;
                        if (!has) tItems.put(moveNode);
                        saveStore(ctx, store);
                        Toast.makeText(ctx, "Moved to " + target.optString("name"),
                                Toast.LENGTH_SHORT).show();
                    } catch (Exception ignored) {}
                    state(ctx).edit().remove("move_" + appWidgetId)
                            .remove("moveFrom_" + appWidgetId).apply();
                }
            }
            state(ctx).edit().putString("tab_" + appWidgetId, tabId).apply();
            updateOne(ctx, AppWidgetManager.getInstance(ctx), appWidgetId);
        } else if (ACTION_ITEM.equals(action)) {
            String nodeId = intent.getStringExtra("nodeId");
            String what = intent.getStringExtra("what");
            if (nodeId == null || what == null) return;
            if (what.equals("move")) {
                String cur = state(ctx).getString("move_" + appWidgetId, "");
                if (cur.equals(nodeId)) {
                    state(ctx).edit().remove("move_" + appWidgetId)
                            .remove("moveFrom_" + appWidgetId).apply();
                } else {
                    JSONObject tab = currentTab(ctx, w, appWidgetId);
                    if (tab != null && !tab.optString("kind", "normal").equals("normal")) {
                        Toast.makeText(ctx,
                                "Move from a normal tab (this tab is automatic)",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    state(ctx).edit()
                            .putString("move_" + appWidgetId, nodeId)
                            .putString("moveFrom_" + appWidgetId,
                                    tab == null ? "" : tab.optString("id"))
                            .apply();
                }
                updateOne(ctx, AppWidgetManager.getInstance(ctx), appWidgetId);
                return;
            }
            JSONObject n = nodeById(store, nodeId);
            if (n == null) return;
            if (what.equals("open") && n.optBoolean("folder")) {
                Intent i = new Intent(ctx, MainActivity.class);
                i.putExtra("mode", "folder");
                i.putExtra("nodeId", nodeId);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            }
            if (what.equals("open") && !n.optBoolean("folder")) {
                File f = new File(n.optString("path"));
                if (f.exists() && !OpenUtil.isImage(f)) {
                    OpenUtil.openArtwork(ctx, f, false);
                    return;
                }
            }
            // notes / progress / image-open ask: in the app, Back closes to home
            Intent i = new Intent(ctx, MainActivity.class);
            i.putExtra("mode", what);
            i.putExtra("nodeId", nodeId);
            i.putExtra("fromWidget", true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            ctx.startActivity(i);
        }
    }
    static void saveStore(Context ctx, JSONObject store) {
        try {
            File f = new File(ctx.getFilesDir(), "artwork-organiser.json");
            try (java.io.FileWriter wr = new java.io.FileWriter(f)) {
                wr.write(store.toString());
            }
        } catch (Exception ignored) {}
    }
}
