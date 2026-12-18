package xyz.huangzhihui.trainingday;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 到点弹训练提醒。 */
public class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent in) {
        String title = in.getStringExtra("title");
        String body = in.getStringExtra("body");
        if (title == null) title = "训练日";
        if (body == null) body = "";

        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(MainActivity.CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(MainActivity.CHANNEL, "训练提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("到点提醒今天的训练动作");
            nm.createNotificationChannel(ch);
        }

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), flags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(c, MainActivity.CHANNEL);
        } else {
            b = new Notification.Builder(c);
        }
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(open);
        weak(c, nm).notify((int) (System.currentTimeMillis() % 100000), b.build());
    }

    private NotificationManager weak(Context c, NotificationManager nm) {
        return nm;
    }
}
