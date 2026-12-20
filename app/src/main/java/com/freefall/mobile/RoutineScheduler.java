package com.freefall.mobile;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Stardive v1.6.0 On-Device Scheduled Routines (AlarmManager).
 *
 * Schedules daily on-device routines ("roz 07:00 baje study recap") using
 * AlarmManager.setInexactRepeating so it works reliably on Android 14-16
 * without requiring special SCHEDULE_EXACT_ALARM privileges or cloud servers.
 */
public final class RoutineScheduler {

    private static final String ROUTINES_FILE = "stardive_routines_v160.json";
    public static final int MAX_ROUTINES = 12;

    public static final String EXTRA_ROUTINE_ID = "routine_id";
    public static final String EXTRA_ROUTINE_LABEL = "routine_label";
    public static final String EXTRA_ROUTINE_TASK = "routine_task";

    private static final Object LOCK = new Object();

    private RoutineScheduler() {
    }

    public static boolean scheduleDaily(Context context, int hour, int minute, String task) {
        if (context == null || hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return false;
        }
        String cleanTask = task == null ? "" : task.trim();
        if (cleanTask.isEmpty()) {
            return false;
        }
        Context app = context.getApplicationContext();
        int id = Math.abs((hour * 60 + minute + cleanTask.toLowerCase(Locale.ROOT).hashCode())) % 90000 + 1000;
        String label = String.format(Locale.ROOT, "%02d:%02d - %s", hour, minute, cleanTask);

        synchronized (LOCK) {
            try {
                JSONArray list = loadList(app);
                JSONObject item = new JSONObject();
                item.put("id", id);
                item.put("hour", hour);
                item.put("minute", minute);
                item.put("task", cleanTask);
                item.put("label", label);
                list.put(item);
                while (list.length() > MAX_ROUTINES) {
                    JSONObject removed = list.optJSONObject(0);
                    if (removed != null) {
                        cancelAlarm(app, removed.optInt("id", 0));
                    }
                    list.remove(0);
                }
                saveList(app, list);
            } catch (Exception e) {
                return false;
            }
        }
        return armAlarm(app, id, hour, minute, label, cleanTask);
    }

    public static List<String> listLabels(Context context) {
        List<String> out = new ArrayList<>();
        if (context == null) {
            return out;
        }
        synchronized (LOCK) {
            try {
                JSONArray list = loadList(context.getApplicationContext());
                for (int i = 0; i < list.length(); i++) {
                    JSONObject obj = list.optJSONObject(i);
                    if (obj != null) {
                        String lbl = obj.optString("label", "").trim();
                        if (!lbl.isEmpty()) {
                            out.add(lbl);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static void clearAll(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            try {
                JSONArray list = loadList(app);
                for (int i = 0; i < list.length(); i++) {
                    JSONObject obj = list.optJSONObject(i);
                    if (obj != null) {
                        cancelAlarm(app, obj.optInt("id", 0));
                    }
                }
                saveList(app, new JSONArray());
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean armAlarm(Context app, int id, int hour, int minute,
                                    String label, String task) {
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return false;
            }
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, hour);
            cal.set(Calendar.MINUTE, minute);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
                cal.add(Calendar.DAY_OF_YEAR, 1);
            }
            PendingIntent pi = buildPendingIntent(app, id, label, task);
            am.setInexactRepeating(
                    AlarmManager.RTC_WAKEUP,
                    cal.getTimeInMillis(),
                    AlarmManager.INTERVAL_DAY,
                    pi);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void cancelAlarm(Context app, int id) {
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.cancel(buildPendingIntent(app, id, "", ""));
            }
        } catch (Exception ignored) {
        }
    }

    private static PendingIntent buildPendingIntent(Context app, int id, String label, String task) {
        Intent intent = new Intent(app, RoutineReceiver.class);
        intent.putExtra(EXTRA_ROUTINE_ID, id);
        intent.putExtra(EXTRA_ROUTINE_LABEL, label);
        intent.putExtra(EXTRA_ROUTINE_TASK, task);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(app, id, intent, flags);
    }

    private static JSONArray loadList(Context app) throws Exception {
        File f = new File(app.getFilesDir(), ROUTINES_FILE);
        if (!f.isFile() || f.length() <= 0) {
            return new JSONArray();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    private static void saveList(Context app, JSONArray arr) throws Exception {
        File f = new File(app.getFilesDir(), ROUTINES_FILE);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
