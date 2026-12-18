package xyz.huangzhihui.trainingday;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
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

import java.io.File;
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

        // 后台下载服务把事件喂过来：页面在就转给页面，同时把下好的文件认领回来
        UpdateService.sink = new UpdateService.Sink() {
            public void onUpdateEvent(String json) {
                pushUpdate(json);
                adoptIfDone(json);
            }
        };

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
            /** 每次页面开始/结束时都推一次系统深浅色，避免注入晚于脚本执行 */
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                super.onPageStarted(view, url, icon);
                syncSystemTheme();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                syncSystemTheme();
            }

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
        syncSystemTheme();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        barsKnown = false;     // 配置变了，先按系统色摆一次，等页面报告再校正
        syncSystemTheme();
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncSystemTheme();
        // 后台下载跑完了可能是在页面关着的时候，回来先补齐状态再让页面继续
        try {
            if (UpdateService.running && UpdateService.lastEvent != null) {
                pushUpdate(UpdateService.lastEvent);
            }
            String done = UpdateService.donePath;
            if (done != null && done.length() > 0 && upd != null) {
                upd.adopt(new File(upd.updateDir(), done));
                if (UpdateService.lastEvent != null) pushUpdate(UpdateService.lastEvent);
                UpdateService.donePath = null;
            }
        } catch (Throwable e) {
            Log.w(TAG, "resume update state", e);
        }
    }

    /** 事件里带 path 就说明下好了，认领成本地文件，install() 才装得起来。 */
    private void adoptIfDone(String json) {
        try {
            if (json == null || json.indexOf("\"event\":\"done\"") < 0) return;
            JSONObject o = new JSONObject(json);
            String path = o.optString("path", "");
            if (path.length() == 0 || upd == null) return;
            upd.adopt(new File(upd.updateDir(), path));
        } catch (Throwable e) {
            Log.w(TAG, "adopt done", e);
        }
    }

    // =====================  系统深浅色  =====================

    private boolean barsKnown;
    private boolean barsDark = true;
    private int barsBg = 0xFF141009;

    /** 系统当前是否深色。这是唯一权威来源，不依赖 WebView 的媒体查询。 */
    boolean sysNight() {
        Configuration c = getResources().getConfiguration();
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * 把系统深浅色推给页面，并顺带把系统栏摆正。
     *
     * 网页 sysDark() 优先读 window.__sysDark，这里就是那个注入点。
     * 为什么必须显式注入：Activity 声明了 configChanges="uiMode"，系统切主题时
     * Activity 不重建、WebView 也不重载，prefers-color-scheme 会停在启动那一刻的值。
     */
    void syncSystemTheme() {
        final boolean dark = sysNight();
        ui.post(new Runnable() {
            public void run() {
                if (web == null) return;
                String js = "window.__sysDark=" + (dark ? "true" : "false") + ";"
                        + "window.__sysDarkStamp=Date.now();"
                        + "if(window.__onSysTheme){try{window.__onSysTheme();}catch(e){}}";
                try {
                    web.evaluateJavascript(js, null);
                } catch (Throwable e) {
                    Log.e(TAG, "sync theme failed", e);
                }
                if (!barsKnown) {
                    applyBars(dark, dark ? 0xFF141009 : BG);
                }
            }
        });
    }

    /** 按页面实际配色设置状态栏 / 导航栏，避免浅色页面顶着一条黑边。 */
    void applyBars(boolean pageDark, int pageBg) {
        barsKnown = true;
        barsDark = pageDark;
        barsBg = pageBg;
        try {
            Window w = getWindow();
            w.setStatusBarColor(pageBg);
            w.setNavigationBarColor(pageBg);
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (!pageDark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;          // API 23+
            if (Build.VERSION.SDK_INT >= 26 && !pageDark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;                // API 26+
            }
            w.getDecorView().setSystemUiVisibility(flags);
            if (web != null) web.setBackgroundColor(pageBg);
        } catch (Throwable e) {
            Log.e(TAG, "applyBars failed", e);
        }
    }

    /** 解析网页传来的 css 颜色（rgb()/rgba()/#rrggbb），解析不出或太透明返回 -1。 */
    static int parseCssColor(String css) {
        if (css == null) return -1;
        String s = css.trim().toLowerCase();
        try {
            if (s.startsWith("#")) {
                if (s.length() == 7) return 0xFF000000 | (int) Long.parseLong(s.substring(1), 16);
                if (s.length() == 9) return (int) Long.parseLong(s.substring(1), 16);
                return -1;
            }
            int open = s.indexOf('(');
            int close = s.lastIndexOf(')');
            if (open < 0 || close < open) return -1;
            String[] parts = s.substring(open + 1, close).split(",");
            if (parts.length < 3) return -1;
            int r = Math.round(Float.parseFloat(parts[0].trim()));
            int g = Math.round(Float.parseFloat(parts[1].trim()));
            int b = Math.round(Float.parseFloat(parts[2].trim()));
            int a = 255;
            if (parts.length >= 4) {
                float af = Float.parseFloat(parts[3].trim());
                a = af <= 1f ? Math.round(af * 255f) : Math.round(af);
            }
            if (a < 200) return -1;
            return Color.argb(a, clamp255(r), clamp255(g), clamp255(b));
        } catch (Throwable e) {
            return -1;
        }
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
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

        /** 系统是否深色（原生 Configuration 是唯一权威来源）。 */
        @JavascriptInterface
        public String sysIsDark() {
            return sysNight() ? "1" : "0";
        }

        /** 网页把最终主题和实际底色报上来，状态栏/导航栏跟着页面走。 */
        @JavascriptInterface
        public void applyBars(final boolean pageDark, final String pageBgCss) {
            final int bg = parseCssColor(pageBgCss);
            ui.post(new Runnable() {
                public void run() {
                    MainActivity.this.applyBars(pageDark, bg < 0 ? (pageDark ? 0xFF141009 : BG) : bg);
                }
            });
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
        UpdateService.sink = null;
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
