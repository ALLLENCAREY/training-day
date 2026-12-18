package xyz.huangzhihui.trainingday;

import java.security.MessageDigest;

/**
 * 内置更新的纯逻辑部分：版本比较、哈希比对、体积格式化、URL 合法性。
 * 刻意不依赖 Android，可以在电脑上直接用 javac + java 跑断言测试。
 */
public final class UpdateCore {

    private UpdateCore() {
    }

    /** 远端版本比本机新才更新；相等或更旧都不动。 */
    public static boolean isNewer(int remoteCode, int localCode) {
        return remoteCode > localCode && localCode > 0 && remoteCode > 0;
    }

    /** 十六进制摘要比对，忽略大小写与空白。 */
    public static boolean hexEquals(byte[] digest, String hex) {
        if (digest == null || hex == null) return false;
        String a = toHex(digest);
        String b = hex.trim().replace(" ", "").replace("\n", "").replace("\r", "").toLowerCase();
        return a.equalsIgnoreCase(b);
    }

    public static String toHex(byte[] bytes) {
        if (bytes == null) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 33235839 -> "31.7 MB"，用于界面上的包体积。 */
    public static String humanSize(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return round1(kb) + " KB";
        double mb = kb / 1024.0;
        if (mb < 1024) return round1(mb) + " MB";
        return round1(mb / 1024.0) + " GB";
    }

    private static String round1(double v) {
        long x = Math.round(v * 10);
        long i = x / 10;
        long f = Math.abs(x % 10);
        return f == 0 ? String.valueOf(i) : i + "." + f;
    }

    public static int clampPercent(int p) {
        if (p < 0) return 0;
        if (p > 100) return 100;
        return p;
    }

    /** 只接受 https 的更新包地址，避免被降级到明文。 */
    public static boolean isSecureUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase();
        return u.startsWith("https://") && u.length() > 10;
    }

    /** 清单里的 sha256 必须是 64 位十六进制。 */
    public static boolean isSha256Hex(String hex) {
        if (hex == null) return false;
        String s = hex.trim();
        if (s.length() != 64) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }
}
