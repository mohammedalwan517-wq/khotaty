package app.khotaty.courses;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/**
 * Persists scheduled alarms in SharedPreferences so they can be reliably restored
 * after device reboot (BOOT_COMPLETED) or app update (MY_PACKAGE_REPLACED).
 */
final class AlarmScheduler {
    static final String PREFS_NAME = "khotaty_prefs";
    static final String KEY_ALARMS_JSON = "saved_alarms_json";
    private static final int BASE_REQ_CODE = 7700;
    private static final int MAX_ALARMS = 40;

    static void saveAndSchedule(Context context, String alarmsJson) {
        String safe = alarmsJson != null ? alarmsJson : "[]";
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_ALARMS_JSON, safe).apply();
        scheduleFromJson(context, safe);
    }

    static void restoreSaved(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String saved = prefs.getString(KEY_ALARMS_JSON, "");
        if (saved != null && !saved.isEmpty()) {
            scheduleFromJson(context, saved);
        }
    }

    static void cancelAll(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        int flags = PendingIntent.FLAG_NO_CREATE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        for (int code = BASE_REQ_CODE; code <= BASE_REQ_CODE + MAX_ALARMS; code++) {
            Intent intent = new Intent(context, ReminderReceiver.class);
            PendingIntent existing = PendingIntent.getBroadcast(context, code, intent, flags);
            if (existing != null) {
                am.cancel(existing);
                existing.cancel();
            }
        }
    }

    static void scheduleFromJson(Context context, String alarmsJson) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        cancelAll(context);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;

        try {
            JSONArray arr = new JSONArray(alarmsJson != null ? alarmsJson : "[]");
            for (int i = 0; i < Math.min(arr.length(), MAX_ALARMS); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int code = BASE_REQ_CODE + i;
                int hour = Math.max(0, Math.min(23, o.optInt("hour", 20)));
                int minute = Math.max(0, Math.min(59, o.optInt("minute", 0)));

                Intent intent = new Intent(context, ReminderReceiver.class);
                intent.putExtra(ReminderReceiver.EXTRA_TITLE, o.optString("title", "خطتي"));
                intent.putExtra(ReminderReceiver.EXTRA_BODY, o.optString("body", "حان موعد الدراسة"));
                intent.putExtra(ReminderReceiver.EXTRA_TAB_ID, o.optString("tabId", ""));
                intent.putExtra(ReminderReceiver.EXTRA_KIND, o.optString("kind", "course"));
                intent.putExtra(ReminderReceiver.EXTRA_NOTIF_ID, code);
                PendingIntent pi = PendingIntent.getBroadcast(context, code, intent, flags);

                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, minute);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
                    cal.add(Calendar.DAY_OF_YEAR, 1);
                }
                am.setInexactRepeating(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
            }
        } catch (Exception ignored) {}
    }
}
