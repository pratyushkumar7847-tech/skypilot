package com.freefall.mobile;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Study-Mode Voice Notes writer (v1.0.0).
 *
 * Appends timestamped Markdown notes to
 * /sdcard/Download/Stardive_Notes.md. Tries the direct public Download path
 * first (Android 8/9 with storage permission or unrestricted file access) and
 * falls back to MediaStore.Downloads on Android 10+ so no third-party library
 * or elevated permission is required.
 */
public final class StudyNotes {
    public static final String FILE_NAME = "Stardive_Notes.md";
    public static final String DISPLAY_PATH = "/sdcard/Download/" + FILE_NAME;

    private StudyNotes() {
    }

    public static final class Result {
        public final boolean ok;
        public final String path;
        public final String error;

        Result(boolean ok, String path, String error) {
            this.ok = ok;
            this.path = path;
            this.error = error;
        }
    }

    public static Result appendNote(Context context, String note) {
        Context ctx = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        String text = note == null ? "" : note.trim();
        if (text.isEmpty()) {
            return new Result(false, DISPLAY_PATH, "empty note");
        }
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date());
        String line = "- **" + stamp + "** " + text.replace("\r\n", "\n")
                .replace("\n", " ") + "\n";
        try {
            File dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            if (dir != null && (dir.exists() || dir.mkdirs())) {
                File file = new File(dir, FILE_NAME);
                boolean fresh = !file.exists();
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    if (fresh) {
                        out.write(("# Stardive Study Notes\n\n").getBytes(StandardCharsets.UTF_8));
                    }
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                return new Result(true, file.getAbsolutePath(), null);
            }
        } catch (Exception ignored) {
            // Fall back to MediaStore below (scoped storage on Android 10+).
        }
        try {
            Result media = appendViaMediaStore(ctx, line);
            if (media.ok) {
                return media;
            }
        } catch (Exception e) {
            return new Result(false, DISPLAY_PATH, e.getMessage() == null
                    ? "write failed" : e.getMessage());
        }
        return new Result(false, DISPLAY_PATH, "could not write notes file");
    }

    private static Result appendViaMediaStore(Context context, String line) throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return new Result(false, DISPLAY_PATH, "MediaStore unavailable");
        }
        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Uri existing = null;
        try (android.database.Cursor c = resolver.query(collection,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{FILE_NAME}, null)) {
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                existing = Uri.withAppendedPath(collection, String.valueOf(id));
            }
        }
        if (existing != null) {
            try (OutputStream out = resolver.openOutputStream(existing, "wa")) {
                if (out != null) {
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return new Result(true, DISPLAY_PATH, null);
                }
            } catch (Exception ignored) {
                // Some providers do not support append mode; recreate below.
            }
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
        Uri uri = resolver.insert(collection, values);
        if (uri == null) {
            return new Result(false, DISPLAY_PATH, "MediaStore insert failed");
        }
        try (OutputStream out = resolver.openOutputStream(uri, "w")) {
            if (out == null) {
                return new Result(false, DISPLAY_PATH, "MediaStore stream unavailable");
            }
            out.write(("# Stardive Study Notes\n\n" + line).getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        return new Result(true, DISPLAY_PATH, null);
    }
}
