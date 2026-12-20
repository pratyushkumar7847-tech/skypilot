package com.freefall.mobile;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stardive v1.7.0 3-Slot Cross-App Visual Memory Store.
 *
 * Pins up to MAX_SLOTS (3) named UI screenshots ("slot 1", "slot 2", "error",
 * "design", etc.) in RAM and app cache so the user can compare multiple apps
 * or switch to an IDE/Termux and inject code from any pinned slot.
 * Fully backward-compatible with v1.4.0 default-slot pin/get/clear APIs.
 */
public final class VisualMemoryStore {

    public static final int MAX_SLOTS = 3;
    public static final String DEFAULT_SLOT = "slot 1";

    private static final String IMAGE_FILE = "stardive_visual_memory.jpg";
    private static final String META_FILE = "stardive_visual_memory.json";
    private static final String SLOTS_INDEX_FILE = "stardive_visual_slots_v170.json";

    public static final class SlotEntry {
        public final String slot;
        public final String imageBase64;
        public final String note;
        public final String packageName;
        public final long pinnedAtMs;

        SlotEntry(String slot, String imageBase64, String note, String packageName, long pinnedAtMs) {
            this.slot = slot;
            this.imageBase64 = imageBase64;
            this.note = note;
            this.packageName = packageName;
            this.pinnedAtMs = pinnedAtMs;
        }
    }

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, SlotEntry> SLOTS = new LinkedHashMap<>();
    private static volatile String lastSlot = DEFAULT_SLOT;
    private static volatile String pinnedImageBase64 = "";
    private static volatile String pinnedNote = "";
    private static volatile String pinnedPackage = "";
    private static volatile long pinnedAtMs = 0L;

    private VisualMemoryStore() {
    }

    public static String normalizeSlot(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return DEFAULT_SLOT;
        }
        String n = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s_-]", "")
                .replaceAll("\\s+", " ")
                .trim();
        return n.isEmpty() ? DEFAULT_SLOT : n;
    }

    public static boolean pin(Context context, String imageBase64, String note, String sourcePackage) {
        return pinSlot(context, DEFAULT_SLOT, imageBase64, note, sourcePackage);
    }

    public static boolean pinSlot(Context context, String rawSlot, String imageBase64,
                                  String note, String sourcePackage) {
        if (imageBase64 == null || imageBase64.trim().isEmpty()) {
            return false;
        }
        String slot = normalizeSlot(rawSlot);
        String cleanBase64 = imageBase64.trim();
        String cleanNote = note == null ? "" : note.trim();
        String cleanPkg = sourcePackage == null ? "" : sourcePackage.trim();
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            SLOTS.remove(slot);
            while (SLOTS.size() >= MAX_SLOTS) {
                String oldestKey = SLOTS.keySet().iterator().next();
                SLOTS.remove(oldestKey);
                if (context != null) {
                    deleteQuietly(slotImageFile(context.getApplicationContext(), oldestKey));
                }
            }
            SlotEntry entry = new SlotEntry(slot, cleanBase64, cleanNote, cleanPkg, now);
            SLOTS.put(slot, entry);
            lastSlot = slot;
            pinnedImageBase64 = cleanBase64;
            pinnedNote = cleanNote;
            pinnedPackage = cleanPkg;
            pinnedAtMs = now;
            if (context != null) {
                Context app = context.getApplicationContext();
                persistSlotLocked(app, entry);
                if (DEFAULT_SLOT.equals(slot)) {
                    persistLegacyLocked(app, cleanBase64, cleanNote, cleanPkg, now);
                }
            }
        }
        return true;
    }

    public static String getPinnedImageBase64(Context context) {
        return getSlotImageBase64(context, lastSlot);
    }

    public static String getSlotImageBase64(Context context, String rawSlot) {
        String slot = normalizeSlot(rawSlot);
        synchronized (LOCK) {
            SlotEntry hit = SLOTS.get(slot);
            if (hit != null && hit.imageBase64 != null && !hit.imageBase64.isEmpty()) {
                return hit.imageBase64;
            }
            if (context != null) {
                loadAllFromCacheLocked(context.getApplicationContext());
                hit = SLOTS.get(slot);
                if (hit != null && hit.imageBase64 != null && !hit.imageBase64.isEmpty()) {
                    return hit.imageBase64;
                }
            }
            if (DEFAULT_SLOT.equals(slot) && pinnedImageBase64 != null && !pinnedImageBase64.isEmpty()) {
                return pinnedImageBase64;
            }
            return "";
        }
    }

    public static String getSlotNote(String rawSlot) {
        String slot = normalizeSlot(rawSlot);
        synchronized (LOCK) {
            SlotEntry hit = SLOTS.get(slot);
            return hit == null ? "" : hit.note;
        }
    }

    public static List<String> listSlots(Context context) {
        List<String> out = new ArrayList<>();
        synchronized (LOCK) {
            if (SLOTS.isEmpty() && context != null) {
                loadAllFromCacheLocked(context.getApplicationContext());
            }
            for (Map.Entry<String, SlotEntry> e : SLOTS.entrySet()) {
                SlotEntry s = e.getValue();
                String desc = s.slot;
                if (!s.packageName.isEmpty()) {
                    desc = desc + " (" + s.packageName + ")";
                }
                if (!s.note.isEmpty()) {
                    desc = desc + " - " + s.note;
                }
                out.add(desc);
            }
        }
        return out;
    }

    public static String getPinnedNote() {
        return pinnedNote == null ? "" : pinnedNote;
    }

    public static String getPinnedPackage() {
        return pinnedPackage == null ? "" : pinnedPackage;
    }

    public static long getPinnedAtMs() {
        return pinnedAtMs;
    }

    public static boolean hasPin(Context context) {
        return !getPinnedImageBase64(context).isEmpty();
    }

    public static void clear(Context context) {
        clearAllSlots(context);
    }

    public static void clearSlot(Context context, String rawSlot) {
        String slot = normalizeSlot(rawSlot);
        synchronized (LOCK) {
            SLOTS.remove(slot);
            if (context != null) {
                Context app = context.getApplicationContext();
                deleteQuietly(slotImageFile(app, slot));
                saveIndexLocked(app);
            }
            if (SLOTS.isEmpty()) {
                pinnedImageBase64 = "";
                pinnedNote = "";
                pinnedPackage = "";
                pinnedAtMs = 0L;
            }
        }
    }

    public static void clearAllSlots(Context context) {
        synchronized (LOCK) {
            if (context != null) {
                Context app = context.getApplicationContext();
                for (String key : SLOTS.keySet()) {
                    deleteQuietly(slotImageFile(app, key));
                }
                File dir = app.getCacheDir();
                if (dir != null) {
                    deleteQuietly(new File(dir, IMAGE_FILE));
                    deleteQuietly(new File(dir, META_FILE));
                    deleteQuietly(new File(dir, SLOTS_INDEX_FILE));
                }
            }
            SLOTS.clear();
            lastSlot = DEFAULT_SLOT;
            pinnedImageBase64 = "";
            pinnedNote = "";
            pinnedPackage = "";
            pinnedAtMs = 0L;
        }
    }

    public static JSONObject status(Context context) {
        JSONObject out = new JSONObject();
        try {
            String img = getPinnedImageBase64(context);
            out.put("has_pin", !img.isEmpty());
            out.put("slot", lastSlot);
            out.put("slot_count", listSlots(context).size());
            out.put("max_slots", MAX_SLOTS);
            out.put("note", getPinnedNote());
            out.put("package", getPinnedPackage());
            out.put("pinned_at_ms", getPinnedAtMs());
            out.put("bytes_b64", img.length());
        } catch (Exception ignored) {
        }
        return out;
    }

    private static File slotImageFile(Context app, String slot) {
        File dir = app.getCacheDir();
        if (dir == null) {
            return null;
        }
        String safe = slot.replaceAll("[^a-z0-9_-]", "_");
        return new File(dir, "stardive_vm_slot_" + safe + ".jpg");
    }

    private static void persistSlotLocked(Context app, SlotEntry entry) {
        try {
            File f = slotImageFile(app, entry.slot);
            if (f != null) {
                byte[] decoded = Base64.decode(entry.imageBase64, Base64.DEFAULT);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(decoded);
                }
            }
            saveIndexLocked(app);
        } catch (Exception ignored) {
        }
    }

    private static void saveIndexLocked(Context app) {
        try {
            File dir = app.getCacheDir();
            if (dir == null) {
                return;
            }
            JSONArray arr = new JSONArray();
            for (SlotEntry s : SLOTS.values()) {
                JSONObject o = new JSONObject();
                o.put("slot", s.slot);
                o.put("note", s.note);
                o.put("package", s.packageName);
                o.put("pinned_at_ms", s.pinnedAtMs);
                arr.put(o);
            }
            try (FileOutputStream fos = new FileOutputStream(new File(dir, SLOTS_INDEX_FILE))) {
                fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static void persistLegacyLocked(Context app, String base64, String note, String pkg, long ts) {
        try {
            File dir = app.getCacheDir();
            if (dir == null) {
                return;
            }
            byte[] decoded = Base64.decode(base64, Base64.DEFAULT);
            try (FileOutputStream fos = new FileOutputStream(new File(dir, IMAGE_FILE))) {
                fos.write(decoded);
            }
            JSONObject meta = new JSONObject();
            meta.put("note", note);
            meta.put("package", pkg);
            meta.put("pinned_at_ms", ts);
            try (FileOutputStream fos = new FileOutputStream(new File(dir, META_FILE))) {
                fos.write(meta.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static void loadAllFromCacheLocked(Context app) {
        try {
            File dir = app.getCacheDir();
            if (dir == null) {
                return;
            }
            File idx = new File(dir, SLOTS_INDEX_FILE);
            if (idx.isFile() && idx.length() > 0) {
                JSONArray arr = new JSONArray(new String(readAll(idx), StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    String slot = normalizeSlot(o.optString("slot", DEFAULT_SLOT));
                    File imgFile = slotImageFile(app, slot);
                    if (imgFile != null && imgFile.isFile() && imgFile.length() > 0) {
                        String b64 = Base64.encodeToString(readAll(imgFile), Base64.NO_WRAP);
                        SLOTS.put(slot, new SlotEntry(
                                slot, b64,
                                o.optString("note", ""),
                                o.optString("package", ""),
                                o.optLong("pinned_at_ms", 0L)));
                    }
                }
            }
            if (SLOTS.isEmpty()) {
                File imgFile = new File(dir, IMAGE_FILE);
                if (imgFile.isFile() && imgFile.length() > 0) {
                    String b64 = Base64.encodeToString(readAll(imgFile), Base64.NO_WRAP);
                    String note = "";
                    String pkg = "";
                    long ts = 0L;
                    File metaFile = new File(dir, META_FILE);
                    if (metaFile.isFile()) {
                        JSONObject meta = new JSONObject(new String(readAll(metaFile), StandardCharsets.UTF_8));
                        note = meta.optString("note", "");
                        pkg = meta.optString("package", "");
                        ts = meta.optLong("pinned_at_ms", 0L);
                    }
                    SLOTS.put(DEFAULT_SLOT, new SlotEntry(DEFAULT_SLOT, b64, note, pkg, ts));
                    pinnedImageBase64 = b64;
                    pinnedNote = note;
                    pinnedPackage = pkg;
                    pinnedAtMs = ts;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static byte[] readAll(File file) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (FileInputStream fis = new FileInputStream(file)) {
            int n;
            while ((n = fis.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) {
                file.delete();
            }
        } catch (Exception ignored) {
        }
    }
}
