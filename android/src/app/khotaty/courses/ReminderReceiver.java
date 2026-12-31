package app.khotaty.courses;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public final class ReminderReceiver extends BroadcastReceiver {
    static final String CHANNEL_ID = "khotaty_daily_reminder";

    @Override
    public void onReceive(Context context, Intent intent) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "تذكير خطتي اليومي",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            ch.setDescription("تذكير لطيف يومي لمتابعة الكورسات في تطبيق خطتي");
            nm.createNotificationChannel(ch);
        }

        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(context, 77, openIntent, flags);

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);

        nb.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("خطتي — حان موعد الدراسة")
                .setContentText("حلقة واحدة اليوم تحافظ على سلسلتك وتقرّبك من إنهاء خطتك!")
                .setContentIntent(pi)
                .setAutoCancel(true);

        nm.notify(7701, nb.build());
    }
}
