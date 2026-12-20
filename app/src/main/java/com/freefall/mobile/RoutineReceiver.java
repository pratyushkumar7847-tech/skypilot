package com.freefall.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Stardive v1.6.0 BroadcastReceiver for scheduled on-device routines.
 *
 * Fires when AlarmManager triggers a saved routine: posts a Stardive routine
 * notification and, if OverlayService is already active, notifies it to speak
 * the routine reminder or run the notification/study recap.
 */
public class RoutineReceiver extends BroadcastReceiver {

    private static final String CHANNEL_ID = "stardive_routines";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        int id = intent.getIntExtra(RoutineScheduler.EXTRA_ROUTINE_ID, 4200);
        String label = intent.getStringExtra(RoutineScheduler.EXTRA_ROUTINE_LABEL);
        String task = intent.getStringExtra(RoutineScheduler.EXTRA_ROUTINE_TASK);
        if (task == null || task.trim().isEmpty()) {
            return;
        }
        String title = (label == null || label.isEmpty()) ? "Stardive Routine" : label;
        postNotification(context, id, title, task);

        if (OverlayService.isRunning()) {
            try {
                Intent run = new Intent(context, OverlayService.class);
                run.setAction(OverlayService.ACTION_RUN_ROUTINE);
                run.putExtra(RoutineScheduler.EXTRA_ROUTINE_TASK, task);
                context.startService(run);
            } catch (Exception ignored) {
            }
        }
    }

    private static void postNotification(Context context, int id, String title, String body) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Stardive Routines", NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            Notification n = b.setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Stardive Routine")
                    .setContentText(title + " • " + body)
                    .setAutoCancel(true)
                    .build();
            nm.notify(id, n);
        } catch (Exception ignored) {
        }
    }
}
