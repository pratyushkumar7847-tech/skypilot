package com.freefall.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Stardive v1.6.0 Self-Improving Per-App Correction Memory.
 *
 * Automatically records compact per-package rules whenever the user corrects
 * Stardive ("wo nahi") or teaches a rule by voice ("is app me yaad rakh ...").
 * Rules are stored 100% locally in stardive_app_memory_v160.json and injected
 * into GeminiClient.planStep() only when that package is in the foreground.
 */
public final class AppMemoryStore {

    private static final String MEMORY_FILE = "stardive_app_memory_v160.json";
    public static final int MAX_RULES_PER_APP = 12;

    private static final Object LOCK = new Object();

    private AppMemoryStore() {
    }

    public static boolean addRule(Context context, String packageName, String rule) {
        if (context == null) {
            return false;
        }
        String pkg = normalizePkg(packageName);
        String cleanRule = rule == null ? "" : rule.replaceAll("\\s+", " ").trim();
        if (pkg.isEmpty() || cleanRule.isEmpty()) {
            return false;
        }
        if (cleanRule.length() > 180) {
            cleanRule = cleanRule.substring(0, 180).trim();
        }
        synchronized (LOCK) {
            try {
                JSONObject db = loadDb(context);
                JSONArray arr = db.optJSONArray(pkg);
                if (arr == null) {
                    arr = new JSONArray();
                }
                for (int i = 0; i < arr.length(); i++) {
                    if (cleanRule.equalsIgnoreCase(arr.optString(i, ""))) {
                        return true;
                    }
                }
                arr.put(cleanRule);
                while (arr.length() > MAX_RULES_PER_APP) {
                    arr.remove(0);
                }
                db.put(pkg, arr);
                saveDb(context, db);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public static void recordCorrection(Context context, String packageName, String rejectedTarget) {
        String target = rejectedTarget == null ? "" : rejectedTarget.trim();
        if (target.isEmpty()) {
            return;
        }
        addRule(context, packageName, "Avoid tapping wrong target: \"" + target + "\"");
    }

    public static List<String> rulesForPackage(Context context, String packageName) {
        List<String> out = new ArrayList<>();
        String pkg = normalizePkg(packageName);
        if (context == null || pkg.isEmpty()) {
            return out;
        }
        synchronized (LOCK) {
            try {
                JSONObject db = loadDb(context);
                JSONArray arr = db.optJSONArray(pkg);
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String r = arr.optString(i, "").trim();
                        if (!r.isEmpty()) {
                            out.add(r);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static String promptBlockForPackage(Context context, String packageName) {
        List<String> rules = rulesForPackage(context, packageName);
        if (rules.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Learned rules for current app (").append(normalizePkg(packageName)).append("):\n");
        for (String r : rules) {
            sb.append("- ").append(r).append('\n');
        }
        return sb.toString().trim();
    }

    public static boolean clearPackage(Context context, String packageName) {
        String pkg = normalizePkg(packageName);
        if (context == null || pkg.isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
            try {
                JSONObject db = loadDb(context);
                if (!db.has(pkg)) {
                    return false;
                }
                db.remove(pkg);
                saveDb(context, db);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public static String summaryAll(Context context) {
        if (context == null) {
            return "No saved app rules.";
        }
        synchronized (LOCK) {
            try {
                JSONObject db = loadDb(context);
                if (db.length() == 0) {
                    return "No saved app rules yet.";
                }
                StringBuilder sb = new StringBuilder();
                Iterator<String> keys = db.keys();
                while (keys.hasNext()) {
                    String pkg = keys.next();
                    JSONArray arr = db.optJSONArray(pkg);
                    if (arr == null || arr.length() == 0) {
                        continue;
                    }
                    sb.append(pkg).append(" (").append(arr.length()).append("):\n");
                    for (int i = 0; i < arr.length(); i++) {
                        sb.append("  • ").append(arr.optString(i, "")).append('\n');
                    }
                }
                String res = sb.toString().trim();
                return res.isEmpty() ? "No saved app rules yet." : res;
            } catch (Exception e) {
                return "Could not read app rules.";
            }
        }
    }

    private static String normalizePkg(String pkg) {
        return pkg == null ? "" : pkg.trim();
    }

    private static JSONObject loadDb(Context context) throws Exception {
        File f = new File(context.getApplicationContext().getFilesDir(), MEMORY_FILE);
        if (!f.isFile() || f.length() <= 0) {
            return new JSONObject();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    private static void saveDb(Context context, JSONObject db) throws Exception {
        File f = new File(context.getApplicationContext().getFilesDir(), MEMORY_FILE);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(db.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
