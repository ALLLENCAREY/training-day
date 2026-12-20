package xyz.huangzhihui.trainingday;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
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
    private volatile boolean cancelled;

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
                    PatchInfo pi = UpdateCore.isNewer(remote, local)
                            ? PatchInfo.findFor(m, local) : null;
                    o.put("patchAvailable", pi != null);
                    o.put("patchSize", pi == null ? 0 : pi.size);
                    o.put("patchSizeText", pi == null ? "" : UpdateCore.humanSize(pi.size));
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

    /**
     * 交给后台服务去下：退出应用、锁屏都不中断，进度挂在通知栏。
     * 服务里跑的还是同一套逻辑（补丁优先 → 整包多源 → 三重校验）。
     */
    public void start(Callback cb) {
        JSONObject m = manifest;
        if (m == null) {
            try {
                m = loadManifest();
            } catch (Throwable e) {
                emit(cb, err("bad_manifest", "读不到更新清单：" + shortMsg(e)));
                return;
            }
            manifest = m;
        }
        if (m == null) {
            emit(cb, err("bad_manifest", "读不到更新清单"));
            return;
        }
        if (!UpdateCore.isSha256Hex(m.optString("sha256", ""))) {
            emit(cb, err("bad_manifest", "更新清单不完整，已忽略"));
            return;
        }
        if (UpdateService.running) {
            emit(cb, err("busy", "已经在后台下载了"));
            return;
        }
        emit(cb, stage("background", "后台下载中，退出应用也不会断"));
        UpdateService.enqueue(ctx, m.toString());
    }

    /** 后台服务自己造一个 Updater 时，把清单原文喂进来。 */
    void loadManifestJson(String json) {
        try {
            manifest = new JSONObject(json);
        } catch (Throwable e) {
            manifest = null;
        }
    }

    /** 通知栏点「取消」时调这里，下载线程会在下一个数据块处退出。 */
    void cancel() {
        cancelled = true;
    }

    /** 服务下完的文件认回来，install() 才有东西可装。 */
    void adopt(File f) {
        if (f != null && f.exists()) pending = f;
    }

    void runNow(final Callback cb) {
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
                    File dir = updateDir();
                    f = new File(dir, name);
                    File part = new File(dir, name + ".part");
                    long expect = m.optLong("size", 0);

                    // 1) 先试差分补丁：一百多 KB 下完就地合成
                    boolean good = false;
                    PatchInfo pi = PatchInfo.findFor(m, versionCode());
                    if (pi != null) good = tryPatch(m, pi, f, cb);
                    if (!good) deleteQuietly(f);

                    // 2) 再走整包：先写 .part，断了下次从断点接着下；
                    //    每个源下完立刻校验，内容不符就删掉换下一个
                    if (!good) {
                        String lastErr = null;
                        for (String u : urls) {
                            // 每个源最多试 3 次：网络中断不清 .part，靠 Range 断点续传接着下
                            for (int attempt = 1; attempt <= 3 && !cancelled; attempt++) {
                                try {
                                    downloadTo(u, part, expect, cb);
                                    emit(cb, stage("verifying", "正在校验安装包"));
                                    String why = verify(part, m);
                                    if (why == null) {
                                        deleteQuietly(f);
                                        if (!part.renameTo(f)) {
                                            copy(part, f);
                                            deleteQuietly(part);
                                        }
                                        good = true;
                                        lastErr = null;
                                        break;
                                    }
                                    lastErr = why;
                                    Log.w(TAG, "mirror content rejected: " + u + " / " + why);
                                    deleteQuietly(part);
                                    emit(cb, progress(-1, 0, expect, "这个源不对，换下一个", ""));
                                    break;   // 内容不对重试没意义，直接换源
                                } catch (Throwable e) {
                                    lastErr = shortMsg(e);
                                    Log.w(TAG, "mirror failed (attempt " + attempt + "): " + u, e);
                                    if (cancelled) break;
                                    if (attempt < 3) {
                                        emit(cb, progress(-1, 0, expect, "连接断了，" + attempt + " 秒后续传", ""));
                                        try { Thread.sleep(1000L * attempt); } catch (InterruptedException ignore) { }
                                    }
                                }
                            }
                            if (good || cancelled) break;
                        }
                        if (!good) {
                            emit(cb, err(cancelled ? "cancel" : "net",
                                    cancelled ? "已取消下载" : "所有下载源都失败了：" + (lastErr == null ? "" : lastErr)));
                            return;
                        }
                    }
                    pending = f;
                    JSONObject o = new JSONObject();
                    o.put("event", "done");
                    o.put("ok", true);
                    o.put("path", f.getName());
                    o.put("sizeText", UpdateCore.humanSize(f.length()));
                    o.put("background", true);   // 现在下载一律在后台服务里跑
                    emit(cb, o.toString());
                } catch (Throwable e) {
                    Log.e(TAG, "download failed", e);
                    if (f != null && f != pending) deleteQuietly(f);
                    if (cancelled) {
                        emit(cb, err("cancel", "已取消下载"));
                    } else {
                        emit(cb, err("net", "下载失败：" + shortMsg(e)));
                    }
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

    // =====================  差分补丁  =====================

    /**
     * 先试补丁：拿本机已装的 APK 当旧包，下载一百多 KB 的补丁就地合成。
     * 任何一步不对（没有旧包、补丁哈希不符、合成体积/哈希/签名不符）都返回 false，
     * 由调用方退回整包下载，用户最多是多等一会儿，不会拿到坏包。
     */
    private boolean tryPatch(JSONObject m, PatchInfo pi, File out, Callback cb) {
        File old = installedApkPath();
        if (old == null) {
            Log.w(TAG, "patch: no installed apk");
            emit(cb, stage("patch_fallback", "找不到本机安装包，改下整包"));
            return false;
        }
        if (pi.mirrors.isEmpty()) {
            emit(cb, stage("patch_fallback", "补丁没有可用地址，改下整包"));
            return false;
        }
        File bin = new File(updateDir(), pi.asset + ".patch");
        String last = null;
        for (String u : pi.mirrors) {
            try {
                emit(cb, stage("patch_download", "正在下载补丁 " + UpdateCore.humanSize(pi.size)));
                downloadTo(u, bin, pi.size, cb);
                if (!pi.sha256.equalsIgnoreCase(sha256Of(bin))) {
                    last = "补丁内容不符";
                    Log.w(TAG, "patch sha mismatch: " + u);
                    deleteQuietly(bin);
                    continue;
                }
                emit(cb, stage("patch_apply", "正在合成安装包"));
                PatchApplier.apply(old, bin, out);
                String why;
                if (!out.exists() || out.length() != m.optLong("size", 0)) why = "合成体积不对";
                else if (!m.optString("sha256", "").equalsIgnoreCase(sha256Of(out))) why = "合成结果哈希不对";
                else why = signatureProblem(out);
                if (why != null) {
                    last = why;
                    Log.w(TAG, "patch output rejected: " + why);
                    deleteQuietly(out);
                    continue;
                }
                deleteQuietly(bin);
                Log.i(TAG, "patched " + old.getName() + " -> " + out.getName()
                        + " (" + UpdateCore.humanSize(out.length()) + ")");
                return true;
            } catch (Throwable e) {
                last = shortMsg(e);
                Log.w(TAG, "patch failed: " + u, e);
                deleteQuietly(bin);
                deleteQuietly(out);
            }
        }
        Log.w(TAG, "patch gave up: " + last);
        emit(cb, stage("patch_fallback", "补丁没合成成功，改下整包"));
        return false;
    }

    /** 已安装 APK 的真实路径，合成补丁时当旧包用。 */
    private File installedApkPath() {
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            String p = ai.sourceDir;
            if (p != null) {
                File f = new File(p);
                if (f.exists()) return f;
            }
        } catch (Throwable e) {
            Log.w(TAG, "sourceDir", e);
        }
        return null;
    }

    // =====================  下载与校验  =====================

    private void downloadTo(String url, File part, long expect, Callback cb) throws Exception {
        long have = part.exists() ? part.length() : 0;
        if (expect > 0 && have > expect) {
            deleteQuietly(part);
            have = 0;
        }
        if (expect > 0 && have == expect) {
            emit(cb, progress(100, have, expect, "已经下完", ""));
            return;
        }
        // Range 必须随 open() 一起传进去：open() 返回的连接已经建立，之后再设头会崩
        HttpURLConnection c = open(url, true, "application/octet-stream", have);
        try {
            // 有断点就只要后半段；服务端给 206 就接着写，给 200 说明不支持 Range，从头来
            int code = c.getResponseCode();
            boolean append;
            if (code == 206) {
                append = true;
            } else if (code == 200) {
                append = false;
                have = 0;
            } else {
                throw new IOException("HTTP " + code);
            }
            long total = expect > 0 ? expect
                    : (c.getContentLength() > 0 ? c.getContentLength() + have : 0);
            InputStream in = c.getInputStream();
            FileOutputStream fos = new FileOutputStream(part, append);
            byte[] buf = new byte[64 * 1024];
            long got = have;
            long startAt = System.currentTimeMillis();
            long lastPush = 0;
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled) throw new IOException("已取消");
                    fos.write(buf, 0, n);
                    got += n;
                    long now = System.currentTimeMillis();
                    if (now - lastPush > 400) {
                        lastPush = now;
                        long dt = now - startAt;
                        long speed = dt > 500 ? (got - have) * 1000 / dt : 0;
                        int pct = total > 0 ? (int) (got * 100 / total) : 0;
                        emit(cb, progress(pct, got, total, "下载中", speed > 0 ? UpdateCore.humanSize(speed) + "/s" : ""));
                    }
                }
                fos.flush();
            } finally {
                try { fos.close(); } catch (Throwable ignore) { }
                try { in.close(); } catch (Throwable ignore) { }
            }
            if (total > 0 && got != total) throw new IOException("连接提前结束，已存 " + got + " 字节");
            emit(cb, progress(100, got, total, "下载完成", ""));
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
        return open(url, auth, accept, 0);
    }

    /**
     * 注意：本方法返回的连接已经 getResponseCode()（已经连上），
     * 之后绝不能再 setRequestProperty，否则抛 IllegalStateException。
     * 要带的头（比如断点续传的 Range）必须作为参数传进来，在连接之前设好。
     */
    private static HttpURLConnection open(String url, boolean auth, String accept, long rangeFrom) throws IOException {
        String cur = url;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "TrainingDay-Updater");
            if (accept != null) c.setRequestProperty("Accept", accept);
            if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=" + rangeFrom + "-");
            if (auth && UpdateConfig.TOKEN.length() > 0 && cur.startsWith("https://api.github.com/")) {
                c.setRequestProperty("Authorization", "Bearer " + UpdateConfig.TOKEN);
            }
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("重定向缺少目标地址");
                cur = new URL(new URL(cur), loc).toString();   // Location 可能是相对路径
                continue;
            }
            return c;
        }
        throw new IOException("重定向次数过多");
    }

    // =====================  杂项  =====================

    File updateDir() {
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

    /** renameTo 在跨挂载点或文件被占用时会失败，退回到逐块复制。 */
    private static void copy(File from, File to) throws IOException {
        InputStream in = new FileInputStream(from);
        FileOutputStream out = new FileOutputStream(to);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
            try { out.close(); } catch (Throwable ignore) { }
        }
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

    private static String progress(int pct, long got, long total, String state, String speed) {
        try {
            JSONObject o = new JSONObject();
            o.put("event", pct < 0 ? "retry" : "progress");
            o.put("ok", true);
            o.put("pct", UpdateCore.clampPercent(pct));
            o.put("got", got);
            o.put("total", total);
            o.put("state", state);
            o.put("speed", speed == null ? "" : speed);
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
