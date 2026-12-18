package xyz.huangzhihui.trainingday;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * latest.json 里的差分补丁条目：
 *   { "from": 5, "to": 6, "asset": "patch-5-6.bin", "size": 105694,
 *     "sha256": "…", "mirrors": ["https://gitee.com/…/patch-5-6.bin", …] }
 *
 * mirrors 可省：省了就把清单顶层的 mirrors（整包地址）里的文件名换成补丁名。
 * 三个硬条件同时满足才认：from 等于本机 versionCode、size 合理、sha256 合法。
 */
final class PatchInfo {

    private static final long MAX_PATCH = 16L * 1024 * 1024;

    final int from;
    final int to;
    final String asset;
    final long size;
    final String sha256;
    final List<String> mirrors;

    private PatchInfo(int from, int to, String asset, long size, String sha256, List<String> mirrors) {
        this.from = from;
        this.to = to;
        this.asset = asset;
        this.size = size;
        this.sha256 = sha256;
        this.mirrors = mirrors;
    }

    /** 在清单里为本机版本找一条可用的补丁，没有就返回 null。 */
    static PatchInfo findFor(JSONObject manifest, int localCode) {
        if (manifest == null || localCode <= 0) return null;
        JSONArray arr = manifest.optJSONArray("patches");
        if (arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            int from = o.optInt("from", 0);
            if (from != localCode) continue;
            int to = o.optInt("to", 0);
            String asset = o.optString("asset", "");
            long size = o.optLong("size", 0);
            String sha = o.optString("sha256", "");
            if (to <= from) continue;
            if (asset.length() == 0 || asset.indexOf("..") >= 0 || asset.indexOf('/') >= 0) continue;
            if (size <= 0 || size > MAX_PATCH) continue;
            if (!UpdateCore.isSha256Hex(sha)) continue;
            if (!toMatches(manifest, to)) continue;
            List<String> urls = urlsFor(o, manifest, asset);
            if (urls.isEmpty()) continue;
            return new PatchInfo(from, to, asset, size, sha, urls);
        }
        return null;
    }

    /** 补丁的 to 必须就是这次要升到的版本，否则合成出来的是另一版。 */
    private static boolean toMatches(JSONObject manifest, int to) {
        int target = manifest.optInt("versionCode", 0);
        return target == 0 || target == to;
    }

    private static List<String> urlsFor(JSONObject patch, JSONObject manifest, String asset) {
        List<String> out = new ArrayList<String>();
        JSONArray own = patch.optJSONArray("mirrors");
        if (own != null) {
            for (int i = 0; i < own.length(); i++) add(out, own.optString(i, ""));
            return out;
        }
        // 没单独写地址：用整包 mirrors，把 *.apk 换成补丁名
        JSONArray base = manifest.optJSONArray("mirrors");
        if (base != null) {
            for (int i = 0; i < base.length(); i++) {
                String u = base.optString(i, "");
                int cut = u.lastIndexOf('/');
                if (cut <= 0) continue;
                add(out, u.substring(0, cut + 1) + asset);
            }
        }
        return out;
    }

    private static void add(List<String> out, String url) {
        if (url == null || url.length() == 0) return;
        if (!UpdateCore.isSecureUrl(url)) return;
        if (out.contains(url)) return;
        out.add(url);
    }
}
