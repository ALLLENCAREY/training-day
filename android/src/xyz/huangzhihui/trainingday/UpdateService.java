package xyz.huangzhihui.trainingday;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

/**
 * 后台下载服务：下载和合成都在这里跑，退出应用、锁屏都不中断。
 *
 * 为什么需要它：32 MB 整包在国内直连 GitHub 常常要几分钟甚至下不动，
 * 用户盯着页面等不现实。做成前台服务后可以切出去干别的，进度挂在通知栏，
 * 下完点通知回到应用即可安装。补丁只要一百多 KB，同样走这条路，逻辑统一。
 *
 * 断点续传在 Updater.downloadTo 里实现（.part 文件 + Range），
 * 这里只负责进程活着、把事件同时喂给通知栏和页面。
 */
public class UpdateService extends Service {

    static final String ACTION_START = "xyz.huangzhihui.trainingday.UPD_START";
    static final String ACTION_CANCEL = "xyz.huangzhihui.trainingday.UPD_CANCEL";
    static final String EXTRA_MANIFEST = "manifest";

    private static final String CH_PROGRESS = "update_dl";
    private static final int ID_PROGRESS = 1201;
    private static final int ID_DONE = 1202;
    private static final String TAG = "TrainApp";

    /** 页面挂上来的接收器：Activity 在前台时把事件转给 WebView。 */
    interface Sink {
        void onUpdateEvent(String json);
    }

    static volatile Sink sink;
    static volatile boolean running;
    static volatile String lastEvent;
    /** 下好的文件名（在 updateDir 里），Activity 回来时认领它。 */
    static volatile String donePath;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Updater upd;

    static void enqueue(Context ctx, String manifestJson) {
        Intent i = new Intent(ctx, UpdateService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_MANIFEST, manifestJson);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static void cancel(Context ctx) {
        Intent i = new Intent(ctx, UpdateService.class);
        i.setAction(ACTION_CANCEL);
        ctx.startService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();

        if (ACTION_CANCEL.equals(action)) {
            Log.i(TAG, "cancel requested");
            if (upd != null) upd.cancel();
            running = false;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!ACTION_START.equals(action)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        String json = intent.getStringExtra(EXTRA_MANIFEST);
        if (json == null || json.length() == 0) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        running = true;
        donePath = null;
        lastEvent = null;
        startForegroundCompat(buildProgress("准备下载", 0));

        final Updater u = new Updater(this, ui);
        u.loadManifestJson(json);
        upd = u;

        u.runNow(new Updater.Callback() {
            public void onEvent(String evJson) {
                lastEvent = evJson;
                Sink s = sink;
                if (s != null) s.onUpdateEvent(evJson);
                react(evJson);
            }
        });
        return START_NOT_STICKY;   // 被系统杀掉不自动重启，用户手动点一下更可控
    }

    /** 收到一条事件后更新通知栏，必要时收尾。 */
    private void react(String evJson) {
        try {
            JSONObject o = new JSONObject(evJson);
            String ev = o.optString("event", "");

            if ("progress".equals(ev)) {
                int pct = o.optInt("pct", 0);
                String speed = o.optString("speed", "");
                String state = o.optString("state", "下载中");
                String text = state + " " + pct + "%" + (speed.length() > 0 ? " · " + speed : "");
                notifyProgress(buildProgress(text, pct));
                return;
            }
            if ("retry".equals(ev)) {
                String st = o.optString("state", "换一个源");
                notifyProgress(buildProgress(st, 0));
                return;
            }
            if ("stage".equals(ev)) {
                String st = o.optString("stage", "");
                String msg = o.optString("message", "处理中");
                if ("patch_download".equals(st) || "patch_apply".equals(st)
                        || "background".equals(st) || "verifying".equals(st)) {
                    notifyProgress(buildProgress(msg, "verifying".equals(st) ? 100 : 0));
                }
                return;
            }
            if ("done".equals(ev)) {
                donePath = o.optString("path", "");
                String sizeText = o.optString("sizeText", "");
                finishOk(sizeText);
                return;
            }
            if ("error".equals(ev)) {
                finishFail(o.optString("message", "下载失败"));
            }
        } catch (Throwable e) {
            Log.w(TAG, "react failed", e);
        }
    }

    private void finishOk(String sizeText) {
        running = false;
        stopForeground(false);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(ID_PROGRESS);
            nm.notify(ID_DONE, buildDone(sizeText));
        }
        stopSelf();
    }

    private void finishFail(String message) {
        running = false;
        stopForeground(false);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(ID_PROGRESS);
            nm.notify(ID_DONE, buildFail(message));
        }
        stopSelf();
    }

    // =====================  通知  =====================

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_PROGRESS) == null) {
            NotificationChannel c = new NotificationChannel(CH_PROGRESS, "更新下载", NotificationManager.IMPORTANCE_LOW);
            c.setDescription("新版本下载进度");
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
    }

    @SuppressWarnings("deprecation")
    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID_PROGRESS, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(ID_PROGRESS, n);
        }
    }

    private void notifyProgress(Notification n) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && running) nm.notify(ID_PROGRESS, n);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.setAction(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, i, flags);
    }

    private PendingIntent cancelIntent() {
        Intent i = new Intent(this, UpdateService.class);
        i.setAction(ACTION_CANCEL);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, 1, i, flags);
    }

    @SuppressWarnings("deprecation")
    private Notification buildProgress(String text, int pct) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_PROGRESS)
                : new Notification.Builder(this);
        b.setContentTitle("训练日 · 后台下载更新")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(openApp())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "取消", cancelIntent()).build());
        if (pct > 0 && pct <= 100) {
            b.setProgress(100, pct, false);
        } else {
            b.setProgress(0, 0, true);
        }
        return b.build();
    }

    @SuppressWarnings("deprecation")
    private Notification buildDone(String sizeText) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_PROGRESS)
                : new Notification.Builder(this);
        b.setContentTitle("更新已下载好")
                .setContentText("点这里回到应用完成安装" + (sizeText.length() > 0 ? "（" + sizeText + "）" : ""))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(openApp())
                .setAutoCancel(true);
        return b.build();
    }

    @SuppressWarnings("deprecation")
    private Notification buildFail(String message) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_PROGRESS)
                : new Notification.Builder(this);
        b.setContentTitle("更新没下成")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentIntent(openApp())
                .setAutoCancel(true);
        return b.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
