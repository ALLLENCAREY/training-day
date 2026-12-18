package xyz.huangzhihui.trainingday;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 内置更新：查清单 → 下载 → 校验（大小 / SHA-256 / 签名）→ 拉起系统安装器。
 *
 * 安全约定：
 * 1. 只走 https；2. 清单里的 sha256 必须合法；3. 下载后先比大小、再比哈希、最后比签名；
 * 4. 任何一项不符就删包并报错，绝不弹安装器。
 */
public class Updater {

    private static final String TAG = "TrainUpdater";
    private static final long MAX_SIZE = 200L * 1024 * 1024;

    public interface Callback {
        void onEvent(String json);
    }

    private final Context ctx;
    private final Handler ui;
    private volatile boolean busy;
    private JSONObject manifest;
    private File pending;

    public Updater(Context c, Handler ui) {
        this.ctx = c.getApplicationContext();
        this.ui = ui;
    }

    // =====================  对外  =====================

    public String info() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("channel", UpdateConfig.CHANNEL);
            o.put("versionCode", versionCode());
            o.put("versionName", versionName());
            o.put("busy", busy);
            o.put("ready", pending != null && pending.exists());
        } catch (Throwable e) {
            return "{\"ok\":false}";
        }
        return o.toString();
    }

    public void check(final Callback cb) {
        if (busy) {
            emit(cb, err("busy", "正在下载，先等它跑完"));
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject m = loadManifest();
                    manifest = m;
                    String sha = m.optString("sha256", "");
                    long size = m.optLong("size", 0);
                    if (!UpdateCore.isSha256Hex(sha) || size <= 0 || size > MAX_SIZE) {
                        emit(cb, err("bad_manifest", "更新清单不完整，已忽略"));
                        return;
                    }
                    int remote = m.optInt("versionCode", 0);
                    int local = versionCode();
                    JSONObject o = new JSONObject();
                    o.put("event", "check");
                    o.put("ok", true);
                    o.put("newer", UpdateCore.isNewer(remote, local));
                    o.put("localCode", local);
                    o.put("localName", versionName());
                    o.put("remoteCode", remote);
                    o.put("remoteName", m.optString("versionName", ""));
                    o.put("size", size);
                    o.put("sizeText", UpdateCore.humanSize(size));
                    JSONArray notes = m.optJSONArray("notes");
                    o.put("notes", notes == null ? new JSONArray() : notes);
                    emit(cb, o.toString());
                } catch (Throwable e) {
                    Log.e(TAG, "check failed", e);
                    emit(cb, err("net", "连不上更新服务：" + shortMsg(e)));
                }
            }
        }, "upd-check").start();
    }

    public void start(final Callback cb) {
        if (busy) {
            emit(cb, err("busy", "正在下载中"));
            return;
        }
        busy = true;
        new Thread(new Runnable() {
            public void run() {
                File f = null;
                try {
                    JSONObject m = manifest;
                    if (m == null) m = loadManifest();
                    manifest = m;
                    if (!UpdateCore.isSha256Hex(m.optString("sha256", ""))) {
                        emit(cb, err("bad_manifest", "更新清单不完整，已忽略"));
                        return;
                    }
                    List<String> urls = downloadUrls(m);
                    if (urls.isEmpty()) {
                        emit(cb, err("no_mirror", "这条更新没有可用的下载地址"));
                        return;
                    }
                    String name = safeName(m.optString("asset", "update.apk"));
                    f = new File(updateDir(), name);
                    String lastErr = null;
                    for (String u : urls) {
                        try {
                            downloadTo(u, f, m.optLong("size", 0), cb);
                            lastErr = null;
                            break;
                        } catch (Throwable e) {
                            lastErr = shortMsg(e);
                            Log.w(TAG, "mirror failed: " + u, e);
                            emit(cb, progress(-1, 0, m.optLong("size", 0), "换一个源重试"));
                        }
                    }
                    if (lastErr != null) {
                        emit(cb, err("net", "所有下载源都失败了：" + lastErr));
                        return;
                    }
                    emit(cb, stage("verifying", "正在校验安装包"));
                    String why = verify(f, m);
                    if (why != null) {
                        deleteQuietly(f);
                        emit(cb, err("verify", "安装包校验没通过：" + why));
                        return;
                    }
                    pending = f;
                    JSONObject o = new JSONObject();
                    o.put("event", "done");
                    o.put("ok", true);
                    o.put("path", f.getName());
                    o.put("sizeText", UpdateCore.humanSize(f.length()));
                    emit(cb, o.toString());
                } catch (Throwable e) {
                    Log.e(TAG, "download failed", e);
                    if (f != null) deleteQuietly(f);
                    emit(cb, err("net", "下载失败：" + shortMsg(e)));
                } finally {
                    busy = false;
                }
            }
        }, "upd-dl").start();
    }

    public void install(Callback cb) {
        File f = pending;
        if (f == null || !f.exists()) {
            emit(cb, err("no_file", "还没有下载好的安装包"));
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
                JSONObject o = new JSONObject();
                o.put("event", "need_permission");
                o.put("ok", false);
                o.put("message", "需要允许「安装未知应用」");
                emit(cb, o.toString());
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            }
            Uri uri = Uri.parse("content://" + ctx.getPackageName() + ".updates/" + f.getName());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            JSONObject o = new JSONObject();
            o.put("event", "install");
            o.put("ok", true);
            o.put("message", "已交给系统安装器");
            emit(cb, o.toString());
        } catch (Throwable e) {
            Log.e(TAG, "install failed", e);
            emit(cb, err("install", "打不开安装器：" + shortMsg(e)));
        }
    }

    /** 已经下载并就绪的包文件名，没有就返回 null。 */
    public String readyFile() {
        return pending != null && pending.exists() ? pending.getName() : null;
    }

    // =====================  清单  =====================

    private JSONObject loadManifest() throws Exception {
        String text = null;
        if (UpdateConfig.OSS) {
            String last = null;
            for (String u : UpdateConfig.OSS_MANIFESTS) {
                try {
                    text = fetchText(u, false, "application/json");
                    if (text != null && text.indexOf("versionCode") > 0) break;
                    text = null;
                } catch (Throwable e) {
                    last = shortMsg(e);
                }
            }
            if (text == null) throw new IOException("所有清单源都不可达" + (last == null ? "" : "（" + last + "）"));
        } else {
            String u = "https://api.github.com/repos/" + UpdateConfig.REPO_OWNER + "/"
                    + UpdateConfig.REPO_NAME + "/contents/" + UpdateConfig.MANIFEST_PATH;
            text = fetchText(u, true, "application/vnd.github.raw");
        }
        return new JSONObject(text);
    }

    private List<String> downloadUrls(JSONObject m) throws Exception {
        List<String> out = new ArrayList<String>();
        if (UpdateConfig.OSS) {
            JSONArray arr = m.optJSONArray("mirrors");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.optString(i, "");
                    if (UpdateCore.isSecureUrl(u)) out.add(u);
                }
            }
            return out;
        }
        String tag = m.optString("tag", "");
        String asset = m.optString("asset", "");
        if (tag.length() == 0 || asset.length() == 0) throw new IOException("清单缺 tag / asset");
        String u = "https://api.github.com/repos/" + UpdateConfig.REPO_OWNER + "/"
                + UpdateConfig.REPO_NAME + "/releases/tags/" + tag;
        String text = fetchText(u, true, "application/vnd.github+json");
        JSONArray assets = new JSONObject(text).optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                if (asset.equals(a.optString("name", ""))) {
                    long id = a.optLong("id", 0);
                    if (id > 0) {
                        out.add("https://api.github.com/repos/" + UpdateConfig.REPO_OWNER + "/"
                                + UpdateConfig.REPO_NAME + "/releases/assets/" + id);
                    }
                }
            }
        }
        return out;
    }

    // =====================  下载与校验  =====================

    private void downloadTo(String url, File out, long expect, Callback cb) throws Exception {
        HttpURLConnection c = open(url, true, "application/octet-stream");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            long total = c.getContentLength() > 0 ? c.getContentLength() : expect;
            InputStream in = c.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[64 * 1024];
            long got = 0;
            long lastPush = 0;
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    got += n;
                    long now = System.currentTimeMillis();
                    if (now - lastPush > 200) {
                        lastPush = now;
                        int pct = total > 0 ? (int) (got * 100 / total) : 0;
                        emit(cb, progress(pct, got, total, "下载中"));
                    }
                }
                fos.flush();
            } finally {
                try { fos.close(); } catch (Throwable ignore) { }
                try { in.close(); } catch (Throwable ignore) { }
            }
            emit(cb, progress(100, got, total, "下载完成"));
        } finally {
            c.disconnect();
        }
    }

    /** 返回 null 表示全部通过，否则返回人话原因。 */
    private String verify(File f, JSONObject m) throws Exception {
        long expect = m.optLong("size", 0);
        if (expect > 0 && f.length() != expect) {
            return "大小不符（应为 " + expect + "，实际 " + f.length() + "）";
        }
        String want = m.optString("sha256", "");
        String got = sha256Of(f);
        if (want == null || got == null || !want.trim().equalsIgnoreCase(got.trim())) return "哈希不一致";
        String sig = signatureProblem(f);
        if (sig != null) return sig;
        return null;
    }

    private String signatureProblem(File f) {
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo self = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            PackageInfo other = pm.getPackageArchiveInfo(f.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (other == null || other.signatures == null || other.signatures.length == 0) {
                return "读不出安装包的签名";
            }
            if (self.signatures == null || self.signatures.length == 0) return "读不出本机签名";
            String a = self.signatures[0].toCharsString();
            String b = other.signatures[0].toCharsString();
            if (!a.equals(b)) return "签名与本机不一致，可能不是你发的包";
            return null;
        } catch (Throwable e) {
            return "签名比对失败：" + shortMsg(e);
        }
    }

    private static String sha256Of(File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
        }
        return UpdateCore.toHex(md.digest());
    }

    // =====================  HTTP  =====================

    private static String fetchText(String url, boolean auth, String accept) throws IOException {
        HttpURLConnection c = open(url, auth, accept);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            try {
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            } finally {
                try { in.close(); } catch (Throwable ignore) { }
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /**
     * 手动处理重定向：GitHub 的 release 资源会 302 到对象存储，
     * 那一跳不能再带 Authorization，否则对象存储会直接 400。
     */
    private static HttpURLConnection open(String url, boolean auth, String accept) throws IOException {
        String cur = url;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "TrainingDay-Updater");
            if (accept != null) c.setRequestProperty("Accept", accept);
            if (auth && UpdateConfig.TOKEN.length() > 0 && cur.startsWith("https://api.github.com/")) {
                c.setRequestProperty("Authorization", "Bearer " + UpdateConfig.TOKEN);
            }
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("重定向缺少目标地址");
                cur = loc;
                continue;
            }
            return c;
        }
        throw new IOException("重定向次数过多");
    }

    // =====================  杂项  =====================

    private File updateDir() {
        File d = new File(ctx.getCacheDir(), "updates");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private int versionCode() {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return p.versionCode;
        } catch (Throwable e) {
            return 0;
        }
    }

    private String versionName() {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return p.versionName == null ? "" : p.versionName;
        } catch (Throwable e) {
            return "";
        }
    }

    private static String safeName(String name) {
        if (name == null) return "update.apk";
        String n = name.replace("\\", "_").replace("/", "_").replace("..", "_");
        if (!n.toLowerCase().endsWith(".apk")) n = n + ".apk";
        return n;
    }

    private static void deleteQuietly(File f) {
        try { if (f != null && f.exists()) f.delete(); } catch (Throwable ignore) { }
    }

    private static String shortMsg(Throwable e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        return m.length() > 120 ? m.substring(0, 120) : m;
    }

    private void emit(final Callback cb, final String json) {
        if (cb == null) return;
        ui.post(new Runnable() {
            public void run() {
                cb.onEvent(json);
            }
        });
    }

    private static String err(String code, String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("event", "error");
            o.put("ok", false);
            o.put("code", code);
            o.put("message", msg);
            return o.toString();
        } catch (Throwable e) {
            return "{\"event\":\"error\",\"ok\":false,\"message\":\"" + msg + "\"}";
        }
    }

    private static String progress(int pct, long got, long total, String state) {
        try {
            JSONObject o = new JSONObject();
            o.put("event", pct < 0 ? "retry" : "progress");
            o.put("ok", true);
            o.put("pct", UpdateCore.clampPercent(pct));
            o.put("got", got);
            o.put("total", total);
            o.put("state", state);
            return o.toString();
        } catch (Throwable e) {
            return "{\"event\":\"progress\"}";
        }
    }

    private static String stage(String name, String note) {
        try {
            JSONObject o = new JSONObject();
            o.put("event", "stage");
            o.put("ok", true);
            o.put("stage", name);
            o.put("message", note);
            return o.toString();
        } catch (Throwable e) {
            return "{\"event\":\"stage\"}";
        }
    }
}
