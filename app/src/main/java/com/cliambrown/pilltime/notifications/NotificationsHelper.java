package com.cliambrown.pilltime.notifications;

import static android.app.PendingIntent.FLAG_IMMUTABLE;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.cliambrown.pilltime.doses.Dose;
import com.cliambrown.pilltime.meds.Med;
import com.cliambrown.pilltime.utilities.DbHelper;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.List;

public class NotificationsHelper {

    public static JSONArray getNotificationIds(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        JSONArray notificationIds;
        try {
            notificationIds = new JSONArray(prefs.getString("notification_ids", "[]"));
        } catch (Exception e) {
            Log.d(context.getPackageName(), "Could not parse stored notification ids: " + e);
            notificationIds = new JSONArray();
        }
        return notificationIds;
    }

    public static void storeNotificationId(Context context, int notificationId) {
        JSONArray notificationIds = getNotificationIds(context);
        for (int i = 0; i < notificationIds.length(); i++) {
            try {
                if (notificationIds.getInt(i) == notificationId) return;
            } catch (JSONException e) {
                Log.d(context.getPackageName(), "JSONException: " + e);
            }
        }
        notificationIds.put(notificationId);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putString("notification_ids", notificationIds.toString());
        editor.apply();
    }

    public static void removeNotificationId(Context context, int notificationId) {
        JSONArray newNotificationIds = new JSONArray();
        JSONArray notificationIds = getNotificationIds(context);
        for (int i = 0; i < notificationIds.length(); i++) {
            try {
                if (notificationIds.getInt(i) == notificationId) continue;
                newNotificationIds.put(notificationIds.getInt(i));
            } catch (JSONException e) {
                Log.d(context.getPackageName(), "JSONException: " + e);
            }
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putString("notification_ids", newNotificationIds.toString());
        editor.apply();
    }

    public static void rescheduleAllNotifications(Context context) {
        try (DbHelper dbHelper = new DbHelper(context)) {
            List<Dose> activeDoses = dbHelper.getUnexpiredDosesToNotify();
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            JSONArray notificationIds;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                am.cancelAll();
            } else {
                try {
                    notificationIds = getNotificationIds(context);
                    Intent alarmIntent = new Intent(context, AlarmBroadcastReceiver.class);
                    for (int i = 0; i < notificationIds.length(); i++) {
                        PendingIntent pendingIntent =
                                PendingIntent.getBroadcast(context, notificationIds.getInt(i), alarmIntent, FLAG_IMMUTABLE);
                        am.cancel(pendingIntent);
                    }
                } catch (Exception e) {
                    Log.d(context.getPackageName(), " Error: " + e);
                }
            }
            boolean canSetExactAlarms = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            notificationIds = new JSONArray();
            for (Dose dose : activeDoses) {
                Med med = dbHelper.getMedById(dose.getMedID());
                if (med == null) continue;
                Intent alarmIntent = new Intent(context, AlarmBroadcastReceiver.class);
                alarmIntent.putExtra("doseID", dose.getId());
                alarmIntent.putExtra("medID", med.getId());
                alarmIntent.putExtra("medName", med.getName());
                alarmIntent.putExtra("setSilent", !dose.getNotifySound());
                PendingIntent pendingIntent =
                        PendingIntent.getBroadcast(context, dose.getId(), alarmIntent, FLAG_IMMUTABLE);
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // Probably not necessary
                    am.cancel(pendingIntent);
                }
                long triggerAtMillis = dose.getExpiresAt() * 1000L;
                if (canSetExactAlarms) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
                } else {
                    am.setWindow(AlarmManager.RTC_WAKEUP, triggerAtMillis, 10 * 60 * 1000, pendingIntent);
                }
                notificationIds.put(dose.getId());
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
                SharedPreferences.Editor editor = prefs.edit();
                editor.putString("notification_ids", notificationIds.toString());
                editor.apply();
            }
        }
    }

}
