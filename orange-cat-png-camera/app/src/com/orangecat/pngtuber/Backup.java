package com.orangecat.pngtuber;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.*;
import org.json.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.*;

// Backup / export / import (0.34, Cat: export+import in PNG Camera, same
// Documents > Orange Cat Back Ups folder, PNG exports importable into
// Broadcaster and Broadcaster model exports importable into PNG).
//
// Shared model format (both apps): one .zip in Documents/Orange Cat Back Ups/
//   model.json                 - {format:"orange-cat-model", name, ...}
//   models/<Model>/<state>.png
//   models/<Model>/Emotes/<emote>/<state>.png
//   models/<Model>/emotes.txt  (+ hotkeys.txt when present)
// Full backups in either app also carry models/... in the same layout, so
// "Import model" accepts a model zip OR either app's full backup zip and
// imports just the models. Import renames on name clash ("Name (2)");
// full restore overwrites same-name files (restore semantics).
//
// PNG full backup zip:
//   backup.json, models/..., backgrounds/..., stills/...,
//   settings/settings.txt, settings/last-model.txt,
//   settings/hidden-models.txt
// No secrets exist in this app; recording-folder SAF grant not included.
public class Backup {
    static final String BACKUP_DIR = "Documents/Orange Cat Back Ups";
    static final String MODELS_ROOT = "DCIM/Orange Cat PNGtuber/Models";
    static final String ROOT = "DCIM/Orange Cat PNGtuber";

    public static class Result {
        public boolean ok; public String title, message;
        public ArrayList<String> importedNames = new ArrayList<>();
        Result(boolean ok, String t, String m) { this.ok = ok; title = t; message = m; }
    }
    public static class BackupFile {
        public Uri uri; public String name; public long size, modified;
    }

    // ---------------- full backup export ----------------
    public static Result exportBackup(Context ctx) {
        ContentResolver cr = ctx.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String fileName = "OrangeCatPNGCamera-Backup-" + stamp + ".zip";
        Uri dest = null;
        try {
            dest = insertZip(ctx, fileName);
            if (dest == null) return new Result(false, "Backup failed",
                    "Could not create " + fileName + " in " + BACKUP_DIR + ".");
            int modelFiles, bgFiles, stillFiles, settingFiles;
            try (OutputStream raw = cr.openOutputStream(dest);
                 ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(raw))) {
                if (raw == null) throw new IOException("openOutputStream returned null");
                zip.setLevel(1);
                HashSet<String> written = new HashSet<>();
                modelFiles = writeTree(ctx, zip, written, MODELS_ROOT, "models", null);
                bgFiles = writeTree(ctx, zip, written, ROOT + "/Backgrounds", "backgrounds", null);
                stillFiles = writeTree(ctx, zip, written, ROOT + "/Stills", "stills", null);
                settingFiles = 0;
                settingFiles += writeTextFile(ctx, zip, written,
                        ROOT + "/Settings", "settings.txt", "settings/settings.txt");
                settingFiles += writeTextFile(ctx, zip, written,
                        ROOT, "last-model.txt", "settings/last-model.txt");
                settingFiles += writeTextFile(ctx, zip, written,
                        ROOT, "hidden-models.txt", "settings/hidden-models.txt");
                JSONObject m = new JSONObject();
                m.put("format", "orange-cat-png-camera-backup");
                m.put("formatVersion", 1);
                m.put("app", "Orange Cat PNG Camera");
                m.put("appVersion", "0.37Stable");
                m.put("createdAt", System.currentTimeMillis());
                m.put("createdAtText", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
                m.put("models", new JSONArray(modelNames(ctx, MODELS_ROOT)));
                zip.putNextEntry(new ZipEntry("backup.json"));
                zip.write(m.toString(2).getBytes("UTF-8"));
                zip.closeEntry();
            }
            finishPending(cr, dest);
            long size = querySize(cr, dest);
            return new Result(true, "Backup saved",
                    BACKUP_DIR + "/\n" + fileName
                    + (size > 0 ? "\n" + humanSize(size) : "")
                    + "\n\nModel files: " + modelFiles
                    + "\nBackgrounds: " + bgFiles
                    + "\nStill images: " + stillFiles
                    + "\nSettings files: " + settingFiles
                    + "\n\nModels in this backup can also be imported into "
                    + "Orange Cat Broadcaster (Model Editor > Import from zip).");
        } catch (Exception e) {
            if (dest != null) { try { cr.delete(dest, null, null); } catch (Exception ignored) {} }
            return new Result(false, "Backup failed", String.valueOf(e.getMessage()));
        }
    }

    // ---------------- single model export (shared format) ----------------
    public static Result exportModel(Context ctx, String modelName) {
        return exportModelFrom(ctx, modelName, MODELS_ROOT, "Orange Cat PNG Camera");
    }

    static Result exportModelFrom(Context ctx, String modelName, String modelsRoot, String app) {
        ContentResolver cr = ctx.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String fileName = "OrangeCatModel-" + sanitizeFile(modelName) + "-" + stamp + ".zip";
        Uri dest = null;
        try {
            dest = insertZip(ctx, fileName);
            if (dest == null) return new Result(false, "Export failed",
                    "Could not create " + fileName + " in " + BACKUP_DIR + ".");
            int files;
            try (OutputStream raw = cr.openOutputStream(dest);
                 ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(raw))) {
                if (raw == null) throw new IOException("openOutputStream returned null");
                zip.setLevel(1);
                HashSet<String> written = new HashSet<>();
                files = writeTree(ctx, zip, written, modelsRoot + "/" + modelName,
                        "models/" + modelName, null);
                JSONObject m = new JSONObject();
                m.put("format", "orange-cat-model");
                m.put("formatVersion", 1);
                m.put("app", app);
                m.put("name", modelName);
                m.put("createdAt", System.currentTimeMillis());
                zip.putNextEntry(new ZipEntry("model.json"));
                zip.write(m.toString(2).getBytes("UTF-8"));
                zip.closeEntry();
            }
            if (files == 0) {
                try { cr.delete(dest, null, null); } catch (Exception ignored) {}
                return new Result(false, "Export failed",
                        "No files found for model \"" + modelName + "\".");
            }
            finishPending(cr, dest);
            long size = querySize(cr, dest);
            return new Result(true, "Model exported",
                    BACKUP_DIR + "/\n" + fileName
                    + (size > 0 ? "\n" + humanSize(size) : "")
                    + "\n\nFiles: " + files
                    + "\n\nImportable into Orange Cat PNG Camera and "
                    + "Orange Cat Broadcaster.");
        } catch (Exception e) {
            if (dest != null) { try { cr.delete(dest, null, null); } catch (Exception ignored) {} }
            return new Result(false, "Export failed", String.valueOf(e.getMessage()));
        }
    }

    // ---------------- model import (shared format) ----------------
    // Accepts a model zip or either app's full backup zip; imports models/
    // only, renaming on clash. Returns imported names in the message.
    public static Result importModels(Context ctx, Uri zipUri, String zipName) {
        return importModels(ctx, zipUri, zipName, null);
    }
    public static Result importModels(Context ctx, Uri zipUri, String zipName,
                                      Map<String, String> chosen) {
        try {
            ArrayList<String> models = peekModelNames(ctx, zipUri, zipName);
            if (models.isEmpty()) return new Result(false, "Import failed",
                    zipName + " has no models/ entries - not an Orange Cat "
                    + "model or backup zip.");
            LinkedHashMap<String, String> rename = new LinkedHashMap<>();
            HashSet<String> existing = new HashSet<>(modelNames(ctx, MODELS_ROOT));
            for (String model : models) {
                String desired = chosen != null && chosen.containsKey(model)
                        ? chosen.get(model) : model;
                desired = desired == null ? model
                        : desired.replaceAll("[\\\\/]", " ").trim();
                if (desired.isEmpty()) desired = model;
                String target = desired; int k = 2;
                while (existing.contains(target)) target = desired + " (" + (k++) + ")";
                existing.add(target);
                rename.put(model, target);
            }
            int files = 0, entries = 0;
            ArrayList<String> failures = new ArrayList<>();
            try (InputStream raw = ctx.getContentResolver().openInputStream(zipUri)) {
                if (raw == null) throw new IOException("Could not open " + zipName);
                ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw));
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    if (ze.isDirectory()) continue;
                    String name = normalizeEntry(ze.getName());
                    String model = modelOfEntry(name);
                    String rel;
                    if (model != null) {
                        rel = name.substring("models/".length() + model.length() + 1);
                    } else if (models.size() == 1) {
                        String base = name.substring(name.lastIndexOf('/') + 1);
                        if (!isStateDisplay(base) && !base.equals("emotes.txt")
                                && !base.equals("hotkeys.txt")
                                && !name.contains("/Emotes/")) continue;
                        model = models.get(0);
                        int ei = name.indexOf("/Emotes/");
                        rel = ei >= 0 ? name.substring(ei + 1) : base;
                    } else continue;
                    if (rel.contains("..") || rel.startsWith("/")) continue;
                    entries++;
                    String target = rename.getOrDefault(model, model);
                    int slash = rel.lastIndexOf('/');
                    String dir = MODELS_ROOT + "/" + target
                            + (slash > 0 ? "/" + rel.substring(0, slash) : "") + "/";
                    String display = normalizeDisplay(
                            slash >= 0 ? rel.substring(slash + 1) : rel);
                    display = normalizeDisplay(display);
        boolean text = display.endsWith(".txt");
                    deleteDcim(ctx, dir, display);
                    lastInsertError = "";
                    Uri dest = text ? insertFile(ctx, display, "text/plain", dir)
                            : insertMedia(ctx, display, "image/png", dir);
                    if (dest == null) {
                        failures.add(display + ": could not create in " + dir
                                + (lastInsertError.isEmpty() ? "" : " (" + lastInsertError + ")"));
                        continue;
                    }
                    try (OutputStream out = ctx.getContentResolver().openOutputStream(dest)) {
                        if (out == null) throw new IOException("null out");
                        copy(zis, out);
                    } catch (Exception e) {
                        try { ctx.getContentResolver().delete(dest, null, null); }
                        catch (Exception ignored) {}
                        failures.add(display + ": " + e.getMessage());
                        continue;
                    }
                    finishPending(ctx.getContentResolver(), dest);
                    files++;
                }
            }
            StringBuilder msg = new StringBuilder("Imported from " + zipName + "\n");
            for (Map.Entry<String, String> e : rename.entrySet())
                msg.append("\n- ").append(e.getValue())
                   .append(e.getKey().equals(e.getValue()) ? ""
                           : " (renamed from " + e.getKey() + ")");
            msg.append("\n\nFiles: ").append(files).append(" / ").append(entries);
            if (!failures.isEmpty()) {
                msg.append("\nFailed: ").append(failures.size());
                for (int i = 0; i < Math.min(3, failures.size()); i++)
                    msg.append("\n- ").append(failures.get(i));
            }
            Result r = new Result(files > 0,
                    files > 0 ? "Model imported" : "Import failed", msg.toString());
            if (files > 0) r.importedNames.addAll(rename.values());
            return r;
        } catch (Exception e) {
            return new Result(false, "Import failed",
                    zipName + ": " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " - " + e.getMessage()));
        }
    }

    // ---------------- full restore ----------------
    public static Result restoreBackup(Context ctx, Uri zipUri, String zipName) {
        ContentResolver cr = ctx.getContentResolver();
        File tmp = null;
        try {
            tmp = copyToCache(ctx, zipUri, zipName);
            try (ZipFile zip = new ZipFile(tmp)) {
                ZipEntry manEntry = zip.getEntry("backup.json");
                if (manEntry == null) return new Result(false, "Restore failed",
                        zipName + " has no backup.json. For a model zip or a "
                        + "Broadcaster backup, use Import model instead.");
                JSONObject m;
                try (InputStream in = zip.getInputStream(manEntry)) {
                    m = new JSONObject(readAll(in));
                }
                if (!"orange-cat-png-camera-backup".equals(m.optString("format")))
                    return new Result(false, "Restore failed",
                            zipName + " is not an Orange Cat PNG Camera backup. "
                            + "Use Import model to import its models.");
                int modelFiles = extractModels(ctx, zip, MODELS_ROOT, null);
                int bg = extractTree(ctx, zip, "backgrounds/", ROOT + "/Backgrounds");
                int stills = extractTree(ctx, zip, "stills/", ROOT + "/Stills");
                int settings = 0;
                settings += extractOne(ctx, zip, "settings/settings.txt", ROOT + "/Settings", "settings.txt");
                settings += extractOne(ctx, zip, "settings/last-model.txt", ROOT, "last-model.txt");
                settings += extractOne(ctx, zip, "settings/hidden-models.txt", ROOT, "hidden-models.txt");
                return new Result(true, "Restore done",
                        "Restored from " + zipName
                        + "\n\nModel files: " + modelFiles
                        + "\nBackgrounds: " + bg
                        + "\nStill images: " + stills
                        + "\nSettings files: " + settings
                        + "\n\nSettings apply now; if anything looks stale, "
                        + "restart the app.");
            }
        } catch (Exception e) {
            return new Result(false, "Restore failed", String.valueOf(e.getMessage()));
        } finally {
            if (tmp != null) { try { tmp.delete(); } catch (Exception ignored) {} }
        }
    }

    public static ArrayList<BackupFile> listBackups(Context ctx) {
        ArrayList<BackupFile> out = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME,
                        MediaStore.Files.FileColumns.SIZE,
                        MediaStore.Files.FileColumns.DATE_MODIFIED},
                MediaStore.Files.FileColumns.RELATIVE_PATH + " LIKE ?",
                new String[]{BACKUP_DIR + "%"},
                MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")) {
            if (c != null) while (c.moveToNext()) {
                String name = c.getString(1);
                if (name == null || !name.toLowerCase(Locale.US).endsWith(".zip")) continue;
                BackupFile b = new BackupFile();
                b.uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"),
                        String.valueOf(c.getLong(0)));
                b.name = name; b.size = c.getLong(2); b.modified = c.getLong(3) * 1000L;
                out.add(b);
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---------------- tree write / extract ----------------
    // Write every image + known text file under dcimDir (recursive via
    // RELATIVE_PATH LIKE) into zip under entryPrefix. Skips Trashcan.
    static int writeTree(Context ctx, ZipOutputStream zip, HashSet<String> written,
                         String dcimDir, String entryPrefix, String onlyModel) {
        ContentResolver cr = ctx.getContentResolver();
        int count = 0;
        String[] cols = {MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH};
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols,
                MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?",
                new String[]{dcimDir + "/%"}, MediaStore.Images.Media.RELATIVE_PATH)) {
            if (c != null) while (c.moveToNext()) {
                String display = c.getString(1), rel = c.getString(2);
                if (display == null || rel == null) continue;
                String sub = rel.replaceAll("/+$", "");
                if (sub.length() <= dcimDir.length()) continue;
                sub = sub.substring(dcimDir.length() + 1);
                if (sub.startsWith("Trashcan")) continue;
                if (entryPrefix.equals("models") && hiddenModelNames(ctx, dcimDir)
                        .contains(sub.split("/")[0])) continue;
                String entry = entryPrefix + "/" + sub + "/" + normalizeDisplay(display);
                if (!written.add(entry)) continue;
                Uri uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(c.getLong(0)));
                if (writeUri(cr, zip, uri, entry)) count++;
            }
        } catch (Exception ignored) {}
        // Images directly in dcimDir (backgrounds/stills live flat).
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols,
                MediaStore.Images.Media.RELATIVE_PATH + " IN (?,?)",
                new String[]{dcimDir, dcimDir + "/"}, null)) {
            if (c != null) while (c.moveToNext()) {
                String display = c.getString(1);
                if (display == null) continue;
                String entry = entryPrefix + "/" + normalizeDisplay(display);
                if (!written.add(entry)) continue;
                Uri uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(c.getLong(0)));
                if (writeUri(cr, zip, uri, entry)) count++;
            }
        } catch (Exception ignored) {}
        // Text sidecars anywhere under the tree (emotes.txt, hotkeys.txt).
        try (Cursor c = cr.query(MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME,
                        MediaStore.Files.FileColumns.RELATIVE_PATH},
                MediaStore.Files.FileColumns.RELATIVE_PATH + " LIKE ? AND ("
                        + MediaStore.Files.FileColumns.DISPLAY_NAME + "=? OR "
                        + MediaStore.Files.FileColumns.DISPLAY_NAME + "=?)",
                new String[]{dcimDir + "/%", "emotes.txt", "hotkeys.txt"}, null)) {
            if (c != null) while (c.moveToNext()) {
                String display = c.getString(1), rel = c.getString(2);
                if (display == null || rel == null) continue;
                String sub = rel.replaceAll("/+$", "");
                if (sub.length() <= dcimDir.length()) continue;
                sub = sub.substring(dcimDir.length() + 1);
                if (sub.startsWith("Trashcan")) continue;
                if (entryPrefix.equals("models") && hiddenModelNames(ctx, dcimDir)
                        .contains(sub.split("/")[0])) continue;
                String entry = entryPrefix + "/" + sub + "/" + normalizeDisplay(display);
                if (!written.add(entry)) continue;
                Uri uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"),
                        String.valueOf(c.getLong(0)));
                if (writeUri(cr, zip, uri, entry)) count++;
            }
        } catch (Exception ignored) {}
        // Text sidecars directly in dcimDir (single-model export).
        try (Cursor c = cr.query(MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME},
                MediaStore.Files.FileColumns.RELATIVE_PATH + " IN (?,?) AND ("
                        + MediaStore.Files.FileColumns.DISPLAY_NAME + "=? OR "
                        + MediaStore.Files.FileColumns.DISPLAY_NAME + "=?)",
                new String[]{dcimDir, dcimDir + "/", "emotes.txt", "hotkeys.txt"}, null)) {
            if (c != null) while (c.moveToNext()) {
                String display = c.getString(1);
                if (display == null) continue;
                String entry = entryPrefix + "/" + normalizeDisplay(display);
                if (!written.add(entry)) continue;
                Uri uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"),
                        String.valueOf(c.getLong(0)));
                if (writeUri(cr, zip, uri, entry)) count++;
            }
        } catch (Exception ignored) {}
        return count;
    }

    static int writeTextFile(Context ctx, ZipOutputStream zip, HashSet<String> written,
                             String dir, String name, String entry) {
        if (!written.add(entry)) return 0;
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID},
                MediaStore.Files.FileColumns.RELATIVE_PATH + " IN (?,?) AND "
                        + MediaStore.Files.FileColumns.DISPLAY_NAME + "=?",
                new String[]{dir, dir + "/", name},
                MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")) {
            if (c != null && c.moveToFirst()) {
                Uri uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"),
                        String.valueOf(c.getLong(0)));
                if (writeUri(cr, zip, uri, entry)) return 1;
            }
        } catch (Exception ignored) {}
        return 0;
    }

    static boolean writeUri(ContentResolver cr, ZipOutputStream zip, Uri uri, String entry) {
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) return false;
            zip.putNextEntry(new ZipEntry(entry));
            copy(in, zip);
            zip.closeEntry();
            return true;
        } catch (Exception e) { return false; }
    }


    // ---- zip import robustness (0.23/0.37) ----
    // Cat: zip importing not working in Broadcaster; PNG zip select works
    // but import fails. Likely causes fixed here: SAF mime filtering,
    // ZipFile cache copy, nested/backslash entry paths, duplicate-suffix
    // state filenames ("closed-open (1).png" loaders ignore), silent
    // extraction failures, and deleted-but-hidden PNG models (files stay
    // in DCIM, hidden-models.txt hides them; re-import stayed invisible).
    static String lastInsertError = "";
    static String normalizeEntry(String n) {
        if (n == null) return "";
        n = n.replace('\\', '/');
        while (n.startsWith("./") || n.startsWith("/")) n = n.substring(n.startsWith("./") ? 2 : 1);
        int i = n.indexOf("models/");
        if (i > 0) n = n.substring(i);
        return n;
    }
    static String normalizeDisplay(String d) {
        d = d.replaceAll(" \\(\\d+\\)(\\.[^.]+)$", "$1");
        if (!d.contains(".")) d = d + ".png";
        return d;
    }
    static boolean isStateDisplay(String d) {
        String base = normalizeDisplay(d).replaceAll("\\.[^.]+$", "");
        for (String s : new String[]{"closed-mouth-open-eyes","open-mouth-open-eyes",
                "closed-mouth-closed-eyes","open-mouth-closed-eyes"})
            if (s.equals(base)) return true;
        return false;
    }
    public static ArrayList<String> peekModelNames(Context ctx, Uri uri, String zipName)
            throws Exception {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        String jsonName = null; boolean rootStates = false;
        try (InputStream raw = ctx.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Could not open " + zipName);
            ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw));
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                String name = normalizeEntry(ze.getName());
                if (ze.isDirectory()) continue;
                if (name.equals("model.json") || name.endsWith("/model.json")) {
                    try {
                        JSONObject m = new JSONObject(readAll(zis));
                        jsonName = m.optString("name", null);
                    } catch (Exception ignored) {}
                    continue;
                }
                String model = modelOfEntry(name);
                if (model != null) { names.add(model); continue; }
                String base = name.substring(name.lastIndexOf('/') + 1);
                if (isStateDisplay(base) || base.equals("emotes.txt")) rootStates = true;
            }
        }
        if (names.isEmpty() && (jsonName != null || rootStates)) {
            String n = jsonName;
            if (n == null || n.trim().isEmpty()) {
                n = zipName == null ? "Imported Model" : zipName.replaceAll("(?i)\\.zip$", "");
                n = n.replaceAll("^OrangeCatModel-", "").replaceAll("-\\d{8}-\\d{6}$", "");
            }
            names.add(n.trim());
        }
        return new ArrayList<>(names);
    }
    static HashSet<String> hiddenModelNames(Context ctx, String modelsRoot) {
        HashSet<String> out = new HashSet<>();
        int slash = modelsRoot.lastIndexOf('/');
        if (slash <= 0) return out;
        String parent = modelsRoot.substring(0, slash);
        try (Cursor c = ctx.getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID},
                MediaStore.Files.FileColumns.RELATIVE_PATH + " IN (?,?) AND "
                        + MediaStore.Files.FileColumns.DISPLAY_NAME + "=?",
                new String[]{parent, parent + "/", "hidden-models.txt"},
                MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")) {
            if (c != null && c.moveToFirst()) {
                Uri uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"),
                        String.valueOf(c.getLong(0)));
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    if (in != null) for (String line : readAll(in).split("\n"))
                        if (!line.trim().isEmpty()) out.add(line.trim());
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    static String modelOfEntry(String name) {
        if (name == null || !name.startsWith("models/")) return null;
        String rel = name.substring("models/".length());
        int slash = rel.indexOf('/');
        if (slash <= 0) return null;
        String model = rel.substring(0, slash);
        if (model.equals("Trashcan") || model.contains("..")) return null;
        return model;
    }

    // rename == null -> overwrite same names (restore).
    static int extractModels(Context ctx, ZipFile zip, String modelsRoot,
                             Map<String, String> rename) {
        int files = 0;
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry ze = en.nextElement();
            String name = ze.getName();
            if (ze.isDirectory()) continue;
            String model = modelOfEntry(name);
            if (model == null) continue;
            String rel = name.substring("models/".length() + model.length() + 1);
            if (rel.contains("..") || rel.startsWith("/")) continue;
            String target = rename == null ? model
                    : rename.getOrDefault(model, model);
            int slash = rel.lastIndexOf('/');
            String dir = modelsRoot + "/" + target
                    + (slash > 0 ? "/" + rel.substring(0, slash) : "") + "/";
            String display = slash >= 0 ? rel.substring(slash + 1) : rel;
            if (extractEntry(ctx, zip, ze, dir, display)) files++;
        }
        return files;
    }

    static int extractTree(Context ctx, ZipFile zip, String prefix, String dcimDir) {
        int files = 0;
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry ze = en.nextElement();
            String name = ze.getName();
            if (ze.isDirectory() || !name.startsWith(prefix)) continue;
            String rel = name.substring(prefix.length());
            if (rel.contains("..") || rel.startsWith("/") || rel.contains("/")) continue;
            if (extractEntry(ctx, zip, ze, dcimDir + "/", rel)) files++;
        }
        return files;
    }

    static int extractOne(Context ctx, ZipFile zip, String entry, String dir, String name) {
        ZipEntry ze = zip.getEntry(entry);
        if (ze == null) return 0;
        return extractEntry(ctx, zip, ze, dir + "/", name) ? 1 : 0;
    }

    static boolean extractEntry(Context ctx, ZipFile zip, ZipEntry ze, String dir, String display) {
        ContentResolver cr = ctx.getContentResolver();
        display = normalizeDisplay(display);
        boolean text = display.endsWith(".txt");
        deleteDcim(ctx, dir, display);
        Uri dest = text ? insertFile(ctx, display, "text/plain", dir)
                : insertMedia(ctx, display, "image/png", dir);
        if (dest == null) return false;
        try (InputStream in = zip.getInputStream(ze);
             OutputStream out = cr.openOutputStream(dest)) {
            if (out == null) throw new IOException("null out");
            copy(in, out);
        } catch (Exception e) {
            try { cr.delete(dest, null, null); } catch (Exception ignored) {}
            return false;
        }
        finishPending(cr, dest);
        return true;
    }

    public static ArrayList<String> modelNames(Context ctx, String modelsRoot) {
        HashSet<String> hidden = hiddenModelNames(ctx, modelsRoot);
        LinkedHashSet<String> names = new LinkedHashSet<>();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media.RELATIVE_PATH},
                MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?",
                new String[]{modelsRoot + "/%"}, null)) {
            if (c != null) while (c.moveToNext()) {
                String rel = c.getString(0);
                if (rel == null) continue;
                String sub = rel.replaceAll("/+$", "");
                if (sub.length() <= modelsRoot.length()) continue;
                sub = sub.substring(modelsRoot.length() + 1);
                int slash = sub.indexOf('/');
                String model = slash >= 0 ? sub.substring(0, slash) : sub;
                if (!model.equals("Trashcan") && !model.isEmpty() && !hidden.contains(model)) names.add(model);
            }
        } catch (Exception ignored) {}
        return new ArrayList<>(names);
    }

    // ---------------- helpers ----------------
    static File copyToCache(Context ctx, Uri uri, String name) throws IOException {
        File tmp = File.createTempFile("oc-import", ".zip", ctx.getCacheDir());
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            if (in == null) throw new IOException("Could not open " + name);
            copy(in, out);
        }
        return tmp;
    }
    static Uri insertZip(Context ctx, String fileName) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName);
        v.put(MediaStore.Files.FileColumns.MIME_TYPE, "application/zip");
        v.put(MediaStore.Files.FileColumns.RELATIVE_PATH, BACKUP_DIR);
        if (Build.VERSION.SDK_INT >= 29) v.put(MediaStore.Files.FileColumns.IS_PENDING, 1);
        try {
            return ctx.getContentResolver().insert(MediaStore.Files.getContentUri("external"), v);
        } catch (Exception e) { return null; }
    }
    static Uri insertMedia(Context ctx, String name, String mime, String dir) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, sanitizeFile(name));
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir);
        if (Build.VERSION.SDK_INT >= 29) v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        try {
            Uri u = ctx.getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u != null) return u;
        } catch (Exception e) { lastInsertError = String.valueOf(e.getMessage()); }
        v.remove(MediaStore.MediaColumns.IS_PENDING);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir.replaceAll("/+$", ""));
        try {
            return ctx.getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        } catch (Exception e) { lastInsertError = String.valueOf(e.getMessage()); return null; }
    }
    static Uri insertFile(Context ctx, String name, String mime, String dir) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Files.FileColumns.DISPLAY_NAME, sanitizeFile(name));
        v.put(MediaStore.Files.FileColumns.MIME_TYPE, mime);
        v.put(MediaStore.Files.FileColumns.RELATIVE_PATH, dir);
        if (Build.VERSION.SDK_INT >= 29) v.put(MediaStore.Files.FileColumns.IS_PENDING, 1);
        try {
            Uri u = ctx.getContentResolver().insert(MediaStore.Files.getContentUri("external"), v);
            if (u != null) return u;
        } catch (Exception e) { lastInsertError = String.valueOf(e.getMessage()); }
        v.remove(MediaStore.Files.FileColumns.IS_PENDING);
        v.put(MediaStore.Files.FileColumns.RELATIVE_PATH, dir.replaceAll("/+$", ""));
        try {
            return ctx.getContentResolver().insert(MediaStore.Files.getContentUri("external"), v);
        } catch (Exception e) { lastInsertError = String.valueOf(e.getMessage()); return null; }
    }
    static void finishPending(ContentResolver cr, Uri uri) {
        if (Build.VERSION.SDK_INT < 29) return;
        try {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, done, null, null);
        } catch (Exception ignored) {}
    }
    static void deleteDcim(Context ctx, String rel, String name) {
        String trimmed = rel.replaceAll("/+$", "");
        for (Uri collection : new Uri[]{MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external")}) {
            try {
                ctx.getContentResolver().delete(collection,
                        MediaStore.MediaColumns.RELATIVE_PATH + " IN (?,?) AND "
                                + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                        new String[]{rel, trimmed, name});
            } catch (Exception ignored) {}
        }
    }
    static long querySize(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {}
        return -1;
    }
    static String sanitizeFile(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) s = "model";
        if (s.length() > 80) s = s.substring(0, 80);
        return s;
    }
    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        copy(in, bos);
        return bos.toString("UTF-8");
    }
    static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }
}
