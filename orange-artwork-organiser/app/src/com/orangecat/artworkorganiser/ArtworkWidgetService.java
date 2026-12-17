package com.orangecat.artworkorganiser;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;

/** Supplies the widget tab's item cards (thumbnail, progress bar under
 * the thumbnail, name, Open/Notes/Progress/Move buttons). */
public class ArtworkWidgetService extends RemoteViewsService {
    @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
        int id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID);
        return new Factory(getApplicationContext(), id);
    }

    static class Factory implements RemoteViewsFactory {
        final Context ctx;
        final int appWidgetId;
        JSONObject store = new JSONObject();
        ArrayList<String> itemIds = new ArrayList<>();
        Factory(Context ctx, int id) { this.ctx = ctx; this.appWidgetId = id; }

        public void onCreate() { reload(); }
        public void onDataSetChanged() { reload(); }
        void reload() {
            store = ArtworkWidgetProvider.loadStore(ctx);
            JSONObject w = ArtworkWidgetProvider.configFor(ctx, store, appWidgetId);
            JSONObject tab = ArtworkWidgetProvider.currentTab(ctx, w, appWidgetId);
            itemIds = ArtworkWidgetProvider.tabItemIds(store, tab);
        }
        public void onDestroy() {}
        public int getCount() { return itemIds.size(); }
        public long getItemId(int pos) { return pos; }
        public boolean hasStableIds() { return false; }
        public int getViewTypeCount() { return 1; }
        public RemoteViews getLoadingView() { return null; }

        public RemoteViews getViewAt(int pos) {
            if (pos < 0 || pos >= itemIds.size()) return null;
            String nodeId = itemIds.get(pos);
            JSONObject n = ArtworkWidgetProvider.nodeById(store, nodeId);
            RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_item);
            if (n == null) {
                rv.setTextViewText(R.id.item_name, "(removed)");
                return rv;
            }
            boolean folder = n.optBoolean("folder");
            File f = folder ? firstArtworkFile(n.optString("id"))
                    : new File(n.optString("path"));
            boolean missing = !folder && (f == null || !f.exists());
            if (f != null && f.exists()) {
                Bitmap b = ThumbUtil.makeThumb(ctx, f, 260);
                if (b != null) {
                    if (b.getWidth() > 260 || b.getHeight() > 260)
                        b = Bitmap.createScaledBitmap(b,
                                Math.max(1, b.getWidth() * 260 / Math.max(b.getWidth(), b.getHeight())),
                                Math.max(1, b.getHeight() * 260 / Math.max(b.getWidth(), b.getHeight())),
                                true);
                    rv.setImageViewBitmap(R.id.item_thumb, b);
                }
            }
            int pct = 0;
            JSONArray cl = n.optJSONArray("checklist");
            if (cl != null && cl.length() > 0) {
                int done = 0;
                for (int i = 0; i < cl.length(); i++) {
                    JSONObject o = cl.optJSONObject(i);
                    if (o != null && o.optBoolean("done")) done++;
                }
                pct = Math.round(done * 100f / cl.length());
            }
            rv.setProgressBar(R.id.item_progress, 100, pct, false);
            rv.setViewVisibility(R.id.item_progress, folder ? View.GONE : View.VISIBLE);
            rv.setTextViewText(R.id.item_name, ArtworkWidgetProvider.displayName(n));
            String status = n.optBoolean("urgent") && n.optBoolean("awaiting")
                    ? "Urgent · Awaiting Review"
                    : n.optBoolean("urgent") ? "Urgent"
                    : n.optBoolean("awaiting") ? "Awaiting Review" : "";
            rv.setTextViewText(R.id.item_status, status);
            rv.setViewVisibility(R.id.item_status,
                    status.isEmpty() ? View.GONE : View.VISIBLE);
            rv.setTextViewText(R.id.item_unlink, "⚠ Unlinked — file missing");
            rv.setViewVisibility(R.id.item_unlink, missing ? View.VISIBLE : View.GONE);
            String moveNode = ArtworkWidgetProvider.state(ctx)
                    .getString("move_" + appWidgetId, "");
            rv.setTextViewText(R.id.item_move,
                    moveNode.equals(nodeId) ? "Move ✓" : "Move");
            rv.setTextViewText(R.id.item_open, folder ? "Enter" : "Open");
            fill(rv, R.id.item_open, nodeId, "open");
            fill(rv, R.id.item_notes, nodeId, "notes");
            fill(rv, R.id.item_progress_btn, nodeId, "progress");
            fill(rv, R.id.item_move, nodeId, "move");
            return rv;
        }
        void fill(RemoteViews rv, int viewId, String nodeId, String what) {
            Intent i = new Intent();
            i.putExtra("nodeId", nodeId);
            i.putExtra("what", what);
            rv.setOnClickFillInIntent(viewId, i);
        }
        File firstArtworkFile(String folderId) {
            JSONArray nodes = store.optJSONArray("nodes");
            if (nodes == null) return null;
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n != null && folderId.equals(n.optString("parent"))
                        && !n.optBoolean("folder")) {
                    File f = new File(n.optString("path"));
                    if (f.exists()) return f;
                }
            }
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n != null && folderId.equals(n.optString("parent"))
                        && n.optBoolean("folder")) {
                    File f = firstArtworkFile(n.optString("id"));
                    if (f != null) return f;
                }
            }
            return null;
        }
    }
}
