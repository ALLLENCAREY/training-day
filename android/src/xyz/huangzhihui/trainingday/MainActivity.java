package xyz.huangzhihui.trainingday;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.Calendar;

/**
 * 单文件训练日 App 的原生壳（开源版）。
 * 页面资源全部从 assets 读取，通过 https://app.local/ 提供，localStorage 才能持久化。
 * 额外提供：本地小模型（动作名语义对齐）、定时提醒、开机恢复、原生存储桥。
 */
public class MainActivity extends Activity {

    static final String HOST = "app.local";
    static final String PREF = "trainday";
    static final String KEY_DATA = "data";
    static final String KEY_SCHED = "sched";
    static final String CHANNEL = "train";
    private static final int BG = 0xFFEFE1C6;
    private static final long UNLOAD_DELAY = 10000L;
    private static final String TAG = "TrainApp";

    private WebView web;
    private SemanticModel sem;
    private Updater upd;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable unloadTask;

    /** 更新组件的所有事件都转成一次 JS 回调，网页按 event 字段分派。 */
    private final Updater.Callback updCb = new Updater.Callback() {
        public void onEvent(String json) {
            pushUpdate(json);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);

        Window w = getWindow();
        w.setStatusBarColor(0xFF141009);
        w.setNavigationBarColor(0xFF141009);

        sem = new SemanticModel(this);
        upd = new Updater(this, ui);

        web = new WebView(this);
        web.setBackgroundColor(BG);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);

        web.addJavascriptInterface(new Bridge(), "TrainApp");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u == null || !HOST.equals(u.getHost())) return null;
                String path = u.getPath();
                if (path == null || path.isEmpty() || "/".equals(path)) path = "/index.html";
                String name = path.startsWith("/") ? path.substring(1) : path;
                try {
                    InputStream is = getAssets().open(name);
                    return new WebResourceResponse(mimeOf(name), "utf-8", is);
                } catch (IOException e) {
                    return null;
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                return u == null || !HOST.equals(u.getHost());
            }
        });

        setContentView(web);
        web.loadUrl("https://" + HOST + "/");
    }

    // =====================  前端桥  =====================

    class Bridge {

        @JavascriptInterface
        public String loadData() {
            SharedPreferences p = getSharedPreferences(PREF, MODE_PRIVATE);
            return p.getString(KEY_DATA, null);
        }

        @JavascriptInterface
        public boolean saveData(String json) {
            try {
                getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_DATA, json).apply();
                return true;
            } catch (Throwable e) {
                return false;
            }
        }

        @JavascriptInterface
        public void syncSchedule(String json) {
            try {
                getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_SCHED, json).apply();
                scheduleAll(MainActivity.this, json);
            } catch (Throwable e) {
                Log.e(TAG, "syncSchedule failed", e);
            }
        }

        @JavascriptInterface
        public void requestPermission() {
            ui.post(new Runnable() {
                public void run() {
                    ensureChannel();
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
                    } else {
                        try {
                            Intent i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                            i.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName());
                            startActivity(i);
                        } catch (Throwable ignore) {
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public String modelReady() {
            return (sem != null && sem.isReady()) ? "1" : "0";
        }

        @JavascriptInterface
        public String modelError() {
            return sem == null ? "no model" : sem.lastError();
        }

        @JavascriptInterface
        public void startModel() {
            if (sem == null || sem.isReady()) return;
            new Thread(new Runnable() {
                public void run() {
                    sem.load();
                }
            }, "sem-load").start();
        }

        @JavascriptInterface
        public String matchActions(String json) {
            if (sem == null || !sem.isReady()) return "[]";
            try {
                String r = sem.matchActions(json);
                touchUnloadTimer();
                return r;
            } catch (Throwable e) {
                return "[]";
            }
        }

        // ---------- 内置更新 ----------

        @JavascriptInterface
        public String updateInfo() {
            return upd == null ? "{\"ok\":false}" : upd.info();
        }

        @JavascriptInterface
        public void updateCheck() {
            if (upd != null) upd.check(updCb);
        }

        @JavascriptInterface
        public void updateStart() {
            if (upd != null) upd.start(updCb);
        }

        @JavascriptInterface
        public void updateInstall() {
            if (upd != null) upd.install(updCb);
        }

        @JavascriptInterface
        public String updateReady() {
            return (upd != null && upd.readyFile() != null) ? "1" : "0";
        }
    }

    /** 把原生事件回灌给页面；页面没监听就静默丢弃。 */
    void pushUpdate(final String json) {
        ui.post(new Runnable() {
            public void run() {
                if (web == null) return;
                try {
                    String arg = JSONObject.quote(json);
                    web.evaluateJavascript("window.__upd&&window.__upd(" + arg + ")", null);
                } catch (Throwable e) {
                    Log.e(TAG, "pushUpdate failed", e);
                }
            }
        });
    }

    /** 用一次就续 10 秒；10 秒没人用就把模型卸掉，内存还给系统。 */
    private void touchUnloadTimer() {
        if (unloadTask == null) {
            unloadTask = new Runnable() {
                public void run() {
                    if (sem != null && sem.isReady()) {
                        sem.close();
                        Log.i(TAG, "model unloaded after idle");
                    }
                }
            };
        }
        ui.removeCallbacks(unloadTask);
        ui.postDelayed(unloadTask, UNLOAD_DELAY);
    }

    // =====================  闹钟与通知  =====================

    void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "训练提醒", NotificationManager.IMPORTANCE_HIGH);
            c.setDescription("到点提醒今天的训练动作");
            nm.createNotificationChannel(c);
        }
    }

    static PendingIntent pi(Context c, int req, String title, String body) {
        Intent i = new Intent(c, AlarmReceiver.class);
        i.putExtra("title", title == null ? "训练日" : title);
        i.putExtra("body", body == null ? "" : body);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, req, i, flags);
    }

    static void scheduleAll(Context c, String json) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        for (int dow = 0; dow < 7; dow++) {
            try {
                am.cancel(pi(c, 100 + dow, "", ""));
            } catch (Throwable ignore) {
            }
        }
        try {
            JSONArray arr = new JSONArray(json);
            long week = 7L * 24 * 60 * 60 * 1000;
            for (int k = 0; k < arr.length(); k++) {
                JSONObject o = arr.optJSONObject(k);
                if (o == null) continue;
                int dow = o.optInt("dow", 1);
                int hour = o.optInt("hour", 18);
                int minute = o.optInt("minute", 30);
                String title = o.optString("title", "训练日");
                String body = o.optString("body", "");

                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, minute);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                int target = (dow == 0) ? Calendar.SUNDAY : dow + 1;   // JS: 0=周日, 1..6=周一..周六
                int delta = (target - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7;
                if (delta == 0 && cal.getTimeInMillis() <= System.currentTimeMillis()) delta = 7;
                cal.add(Calendar.DAY_OF_YEAR, delta);

                PendingIntent p = pi(c, 100 + dow, title, body);
                try {
                    am.setRepeating(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), week, p);
                } catch (Throwable e) {
                    Log.e(TAG, "setRepeating failed", e);
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "schedule parse failed", e);
        }
    }

    // =====================  组件回调  =====================

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (unloadTask != null) ui.removeCallbacks(unloadTask);
        if (sem != null) sem.close();
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private static String mimeOf(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".html")) return "text/html";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".js")) return "application/javascript";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".onnx")) return "application/octet-stream";
        if (n.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }
}
