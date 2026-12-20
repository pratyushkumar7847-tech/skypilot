package com.freefall.mobile;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.widget.RemoteViews;

/**
 * Compact 2x1 dark-glass home screen widget (v1.1.0) for 1-tap Stardive
 * start/stop. Pure Android framework AppWidgetProvider (no AndroidX).
 */
public class SkyPilotWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_TOGGLE = "com.freefall.mobile.action.WIDGET_TOGGLE";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (appWidgetIds == null) {
            return;
        }
        for (int widgetId : appWidgetIds) {
            updateWidget(context, appWidgetManager, widgetId);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_TOGGLE.equals(intent.getAction())) {
            Context app = context.getApplicationContext();
            boolean running = OverlayService.isRunning();
            try {
                if (running) {
                    app.stopService(new Intent(app, OverlayService.class));
                } else {
                    boolean canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                            || Settings.canDrawOverlays(app);
                    if (!canOverlay) {
                        Intent open = new Intent(app, MainActivity.class);
                        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        app.startActivity(open);
                    } else {
                        Intent start = new Intent(app, OverlayService.class);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            app.startForegroundService(start);
                        } else {
                            app.startService(start);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            updateAll(app);
        }
    }

    public static void updateAll(Context context) {
        try {
            Context app = context.getApplicationContext();
            AppWidgetManager manager = AppWidgetManager.getInstance(app);
            ComponentName component = new ComponentName(app, SkyPilotWidgetProvider.class);
            int[] ids = manager.getAppWidgetIds(component);
            for (int id : ids) {
                updateWidget(app, manager, id);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateWidget(Context context, AppWidgetManager manager, int widgetId) {
        boolean running = OverlayService.isRunning();
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.skypilot_widget);
        views.setTextViewText(R.id.widget_title, "Stardive");
        views.setTextViewText(R.id.widget_status, running ? "ON \u2022 listening" : "OFF \u2022 tap to start");
        views.setTextViewText(R.id.widget_toggle, running ? "STOP" : "START");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        Intent toggle = new Intent(context, SkyPilotWidgetProvider.class);
        toggle.setAction(ACTION_TOGGLE);
        PendingIntent pi = PendingIntent.getBroadcast(context, widgetId, toggle, flags);
        views.setOnClickPendingIntent(R.id.widget_root, pi);
        views.setOnClickPendingIntent(R.id.widget_toggle, pi);
        manager.updateAppWidget(widgetId, views);
    }
}
