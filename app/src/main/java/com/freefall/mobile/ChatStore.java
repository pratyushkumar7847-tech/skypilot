package com.freefall.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Local voice-chat session memory for Stardive.
 *
 * Each pinned-mic session is saved as a small JSON file under
 * {@code context.getFilesDir()/skypilot_chats/}. At most 50 sessions are
 * kept; the oldest are pruned automatically. User commands, spoken Gemini
 * replies and executed actions are stored as turns and the last 10 turns are
 * fed back to GeminiClient so follow-up commands remember prior steps.
 *
 * While the Banking / UPI Auto-Shield is active (see SafetyGate) nothing is
 * written until the user leaves the protected app.
 */
public final class ChatStore {
    public static final String ROLE_USER = "user";
    public static final String ROLE_REPLY = "assistant";
    public static final String ROLE_ACTION = "action";
    public static final int MAX_SESSIONS = 50;
    private static final int MAX_TURNS_PER_SESSION = 200;
    private static final String DIR_NAME = "skypilot_chats";
    private static final String PREFIX = "chat_";
    private static final String SUFFIX = ".json";
    private static final Object LOCK = new Object();
    private static String activeSessionId;
    private static long idCounter = 0L;

    private ChatStore() {
    }

    private static File chatDir(Context context) {
        Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        File dir = new File(app.getFilesDir(), DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static boolean shieldActive(Context context) {
        return context == null || SafetyGate.isShieldActive(context);
    }

    private static String newSessionId() {
        long now = System.currentTimeMillis();
        idCounter++;
        return now + "_" + idCounter;
    }

    private static File fileFor(Context context, String id) {
        if (id == null || !id.matches("[A-Za-z0-9_]+")) {
            return null;
        }
        return new File(chatDir(context), PREFIX + id + SUFFIX);
    }

    /** Starts a new local session for a pinned-mic session and returns its id. */
    public static String startSession(Context context) {
        synchronized (LOCK) {
            if (context == null) {
                return null;
            }
            if (shieldActive(context)) {
                activeSessionId = null;
                return null;
            }
            try {
                File dir = chatDir(context);
                String id = newSessionId();
                File file = new File(dir, PREFIX + id + SUFFIX);
                long now = System.currentTimeMillis();
                JSONObject session = new JSONObject();
                session.put("id", id);
                session.put("created_at", now);
                session.put("updated_at", now);
                session.put("title", "");
                session.put("turns", new JSONArray());
                writeJson(file, session);
                activeSessionId = id;
                prune(dir);
                return id;
            } catch (Exception e) {
                return null;
            }
        }
    }

    public static String getActiveSessionId() {
        synchronized (LOCK) {
            return activeSessionId;
        }
    }

    public static void endSession() {
        synchronized (LOCK) {
            activeSessionId = null;
        }
    }

    public static void logUser(Context context, String text) {
        appendTurn(context, ROLE_USER, text);
    }

    public static void logReply(Context context, String text) {
        appendTurn(context, ROLE_REPLY, text);
    }

    public static void logAction(Context context, String text) {
        appendTurn(context, ROLE_ACTION, text);
    }

    public static void appendTurn(Context context, String role, String text) {
        synchronized (LOCK) {
            if (context == null || text == null) {
                return;
            }
            String clean = text.trim();
            if (clean.isEmpty() || shieldActive(context)) {
                return;
            }
            try {
                if (activeSessionId == null) {
                    if (startSession(context) == null) {
                        return;
                    }
                }
                File file = fileFor(context, activeSessionId);
                if (file == null) {
                    return;
                }
                JSONObject session = readJson(file);
                if (session == null || !activeSessionId.equals(session.optString("id", ""))) {
                    long now = System.currentTimeMillis();
                    session = new JSONObject();
                    session.put("id", activeSessionId);
                    session.put("created_at", now);
                    session.put("updated_at", now);
                    session.put("title", "");
                    session.put("turns", new JSONArray());
                }
                JSONArray turns = session.optJSONArray("turns");
                if (turns == null) {
                    turns = new JSONArray();
                    session.put("turns", turns);
                }
                long now = System.currentTimeMillis();
                JSONObject turn = new JSONObject();
                turn.put("ts", now);
                turn.put("role", role == null ? ROLE_USER : role);
                turn.put("text", clean.length() > 1000 ? clean.substring(0, 997) + "..." : clean);
                turns.put(turn);
                while (turns.length() > MAX_TURNS_PER_SESSION) {
                    turns.remove(0);
                }
                if (session.optString("title", "").isEmpty() && ROLE_USER.equals(role)) {
                    session.put("title", clean.length() > 60 ? clean.substring(0, 57) + "..." : clean);
                }
                session.put("updated_at", now);
                writeJson(file, session);
                prune(chatDir(context));
            } catch (Exception ignored) {
            }
        }
    }

    /** Returns the last {@code limit} turns of the active session (oldest first). */
    public static JSONArray recentTurns(Context context, int limit) {
        synchronized (LOCK) {
            JSONArray out = new JSONArray();
            if (context == null || limit <= 0 || activeSessionId == null) {
                return out;
            }
            try {
                File file = fileFor(context, activeSessionId);
                if (file == null) {
                    return out;
                }
                JSONObject session = readJson(file);
                JSONArray turns = session == null ? null : session.optJSONArray("turns");
                if (turns == null) {
                    return out;
                }
                int start = Math.max(0, turns.length() - limit);
                for (int i = start; i < turns.length(); i++) {
                    JSONObject t = turns.optJSONObject(i);
                    if (t != null) {
                        out.put(t);
                    }
                }
            } catch (Exception ignored) {
            }
            return out;
        }
    }

    /** Formats up to {@code limit} recent turns for GeminiClient context. */
    public static String recentContext(Context context, int limit) {
        JSONArray turns = recentTurns(context, limit);
        if (turns.length() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < turns.length(); i++) {
            JSONObject t = turns.optJSONObject(i);
            if (t == null) {
                continue;
            }
            String role = t.optString("role", ROLE_USER);
            String text = t.optString("text", "").trim();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > 320) {
                text = text.substring(0, 317) + "...";
            }
            String label;
            if (ROLE_REPLY.equals(role)) {
                label = "Stardive";
            } else if (ROLE_ACTION.equals(role)) {
                label = "Action";
            } else {
                label = "User";
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("- ").append(label).append(": ").append(text);
        }
        return sb.toString();
    }

    /** Saved sessions, newest first, with metadata but without the turn arrays. */
    public static List<JSONObject> listSessions(Context context) {
        List<JSONObject> sessions = new ArrayList<>();
        synchronized (LOCK) {
            if (context == null) {
                return sessions;
            }
            try {
                File dir = chatDir(context);
                File[] files = dir.listFiles((d, name) ->
                        name.startsWith(PREFIX) && name.endsWith(SUFFIX));
                if (files == null) {
                    return sessions;
                }
                List<File> ordered = new ArrayList<>(Arrays.asList(files));
                ordered.sort(Comparator.comparingLong(File::lastModified).reversed());
                for (File file : ordered) {
                    try {
                        JSONObject session = readJson(file);
                        if (session == null) {
                            continue;
                        }
                        JSONArray turns = session.optJSONArray("turns");
                        JSONObject meta = new JSONObject();
                        String id = session.optString("id", "");
                        if (id.isEmpty()) {
                            String name = file.getName();
                            id = name.substring(PREFIX.length(), name.length() - SUFFIX.length());
                        }
                        meta.put("id", id);
                        meta.put("title", session.optString("title", ""));
                        meta.put("created_at", session.optLong("created_at", file.lastModified()));
                        meta.put("updated_at", session.optLong("updated_at", file.lastModified()));
                        meta.put("turns_count", turns == null ? 0 : turns.length());
                        sessions.add(meta);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return sessions;
    }

    public static JSONObject loadSession(Context context, String id) {
        synchronized (LOCK) {
            if (context == null) {
                return null;
            }
            try {
                File file = fileFor(context, id);
                if (file == null || !file.exists()) {
                    return null;
                }
                return readJson(file);
            } catch (Exception e) {
                return null;
            }
        }
    }

    public static void clearAll(Context context) {
        synchronized (LOCK) {
            if (context == null) {
                return;
            }
            try {
                File dir = chatDir(context);
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            } catch (Exception ignored) {
            }
            activeSessionId = null;
        }
    }

    private static void prune(File dir) {
        try {
            File[] files = dir.listFiles((d, name) ->
                    name.startsWith(PREFIX) && name.endsWith(SUFFIX));
            if (files == null || files.length <= MAX_SESSIONS) {
                return;
            }
            // Oldest first by lastModified (also a good proxy for updated_at).
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));
            int remove = files.length - MAX_SESSIONS;
            for (int i = 0; i < remove; i++) {
                //noinspection ResultOfMethodCallIgnored
                files[i].delete();
                String name = files[i].getName();
                if (name.startsWith(PREFIX) && name.endsWith(SUFFIX)) {
                    String id = name.substring(PREFIX.length(), name.length() - SUFFIX.length());
                    if (id.equals(activeSessionId)) {
                        activeSessionId = null;
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static JSONObject readJson(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            String text = readAll(in);
            if (text.trim().isEmpty()) {
                return null;
            }
            return new JSONObject(text);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void writeJson(File file, JSONObject session) throws Exception {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        byte[] bytes = session.toString().getBytes(StandardCharsets.UTF_8);
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.flush();
        }
        if (file.exists() && !file.delete()) {
            // Fall through: direct overwrite fallback below.
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
                out.flush();
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        file.setLastModified(System.currentTimeMillis());
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) != -1) {
            buf.write(chunk, 0, n);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }
}
