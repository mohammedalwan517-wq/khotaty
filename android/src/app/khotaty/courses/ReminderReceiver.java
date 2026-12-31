package app.khotaty.courses;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;

public final class ReminderReceiver extends BroadcastReceiver {
    static final String CHANNEL_ID = "khotaty_daily_reminder";
    static final String ACTION_SNOOZE = "app.khotaty.courses.ACTION_SNOOZE";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_BODY = "body";
    static final String EXTRA_TAB_ID = "tabId";
    static final String EXTRA_NOTIF_ID = "notifId";
    static final String EXTRA_KIND = "kind";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String title = intent.getStringExtra(EXTRA_TITLE);
        String body = intent.getStringExtra(EXTRA_BODY);
        String tabId = intent.getStringExtra(EXTRA_TAB_ID);
        String kind = intent.getStringExtra(EXTRA_KIND);
        int notifId = intent.getIntExtra(EXTRA_NOTIF_ID, 7701);

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        // Interactive Snooze 15 min action
        if (ACTION_SNOOZE.equals(intent.getAction())) {
            nm.cancel(notifId);
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                Intent again = new Intent(context, ReminderReceiver.class);
                again.putExtra(EXTRA_TITLE, title != null ? title : "خطتي — تذكير مؤجل");
                again.putExtra(EXTRA_BODY, body != null ? body : "انتهت مدة التأجيل (15 دقيقة)!");
                again.putExtra(EXTRA_TAB_ID, tabId != null ? tabId : "");
                again.putExtra(EXTRA_KIND, kind != null ? kind : "course");
                again.putExtra(EXTRA_NOTIF_ID, notifId);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pi = PendingIntent.getBroadcast(context, notifId + 500, again, flags);
                am.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 15 * 60 * 1000L, pi);
            }
            return;
        }

        // Friday Do-Not-Disturb: automatic weekly rest day!
        if (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "مواعيد وتذكيرات خطتي",
                    NotificationManager.IMPORTANCE_HIGH
            );
            ch.setDescription("تنبيهات مواعيد الكورسات والملخص الصباحي والمسائي (تتوقف تلقائياً يوم الجمعة)");
            nm.createNotificationChannel(ch);
        }

        if (title == null || title.isEmpty()) title = "خطتي — حان موعد الدراسة";
        if (body == null || body.isEmpty()) body = "حلقة واحدة اليوم تحافظ على سلسلتك وتقرّبك من إنهاء خطتك!";

        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (tabId != null && !tabId.isEmpty()) openIntent.putExtra(EXTRA_TAB_ID, tabId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPi = PendingIntent.getActivity(context, notifId, openIntent, flags);

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);

        nb.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(openPi)
                .setAutoCancel(true);

        if ("course".equals(kind)) {
            nb.addAction(0, "ابدأ الآن", openPi);
            Intent snoozeIntent = new Intent(context, ReminderReceiver.class);
            snoozeIntent.setAction(ACTION_SNOOZE);
            snoozeIntent.putExtra(EXTRA_TITLE, title);
            snoozeIntent.putExtra(EXTRA_BODY, body);
            snoozeIntent.putExtra(EXTRA_TAB_ID, tabId != null ? tabId : "");
            snoozeIntent.putExtra(EXTRA_KIND, kind);
            snoozeIntent.putExtra(EXTRA_NOTIF_ID, notifId);
            PendingIntent snoozePi = PendingIntent.getBroadcast(context, notifId + 1000, snoozeIntent, flags);
            nb.addAction(0, "تأجيل 15د", snoozePi);
        }

        nm.notify(notifId, nb.build());
    }
}
