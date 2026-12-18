package xyz.huangzhihui.trainingday;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * 训练日 Pro 差分补丁合成器（纯 Java，无 Android 依赖，可用 javac 在 PC 上直接验证）。
 *
 * 补丁格式 "TDPATCH1"：
 *   magic   8 字节 "TDPATCH1"
 *   ver     int32  = 1
 *   oldSize int64  源包字节数（必须与本机已装包逐字节一致）
 *   newSize int64  目标包字节数
 *   rawLen  int32  指令流未压缩长度
 *   defLen  int32  deflate 数据长度
 *   指令流（deflate 压缩）：
 *     u8 type  1=COPY 2=DATA
 *     u64 len
 *     COPY -> u64 srcOffset   （从源包该偏移拷 len 字节）
 *     DATA -> len 个原始字节
 *
 * 设计要点：全程流式读写，内存占用与包体大小无关（旧包走 RandomAccessFile 随机读）。
 */
public final class PatchApplier {

    static final String MAGIC = "TDPATCH1";
    /** 8 + 4 + 8 + 8 + 4 + 4 */
    private static final int HEADER = 36;
    private static final int MAX_PATCH = 64 * 1024 * 1024;
    private static final int BUF = 64 * 1024;

    private PatchApplier() {
    }

    public static final class Result {
        public final long size;
        public final String sha256;

        Result(long size, String sha256) {
            this.size = size;
            this.sha256 = sha256;
        }

        @Override
        public String toString() {
            return size + " " + sha256;
        }
    }

    /**
     * 用旧包 + 补丁合成新包，并顺带算出新包的 sha256。
     * 任何不一致都会抛 IOException，调用方据此回退整包下载。
     */
    public static Result apply(File oldApk, File patchFile, File outApk) throws IOException {
        byte[] p = readAll(patchFile, MAX_PATCH);
        if (p.length < HEADER) throw new IOException("补丁过短: " + p.length);

        byte[] magic = new byte[8];
        System.arraycopy(p, 0, magic, 0, 8);
        if (!MAGIC.equals(new String(magic, "US-ASCII"))) throw new IOException("补丁标识不符");

        DataInputStream h = new DataInputStream(new ByteArrayInputStream(p, 8, HEADER - 8));
        int ver = h.readInt();
        if (ver != 1) throw new IOException("补丁版本不支持: " + ver);
        long oldSize = h.readLong();
        long newSize = h.readLong();
        int rawLen = h.readInt();
        int defLen = h.readInt();

        if (newSize <= 0) throw new IOException("目标长度非法: " + newSize);
        if (defLen <= 0 || HEADER + (long) defLen > p.length) throw new IOException("补丁数据被截断");
        if (oldSize != oldApk.length()) {
            throw new IOException("源包长度不符，本机 " + oldApk.length() + " 补丁要求 " + oldSize);
        }

        RandomAccessFile src = new RandomAccessFile(oldApk, "r");
        BufferedOutputStream out = null;
        try {
            out = new BufferedOutputStream(new FileOutputStream(outApk), BUF);
            MessageDigest md = sha256();
            InflaterInputStream ops = new InflaterInputStream(
                    new ByteArrayInputStream(p, HEADER, defLen), new Inflater(), BUF);
            DataInputStream in = new DataInputStream(new BufferedInputStream(ops, BUF));

            byte[] buf = new byte[BUF];
            long written = 0;
            long consumed = 0;
            while (written < newSize) {
                int type;
                try {
                    type = in.readUnsignedByte();
                } catch (EOFException e) {
                    throw new IOException("指令流提前结束于 " + written + "/" + newSize);
                }
                long len = in.readLong();
                if (len <= 0 || written + len > newSize) throw new IOException("指令长度越界: " + len);
                consumed += 1 + 8;

                if (type == 1) {
                    long off = in.readLong();
                    consumed += 8;
                    if (off < 0 || off + len > oldSize) throw new IOException("引用越界: " + off + "+" + len);
                    src.seek(off);
                    long left = len;
                    while (left > 0) {
                        int n = src.read(buf, 0, (int) Math.min(BUF, left));
                        if (n <= 0) throw new IOException("源包读取不足");
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        left -= n;
                        written += n;
                    }
                } else if (type == 2) {
                    long left = len;
                    while (left > 0) {
                        int n = in.read(buf, 0, (int) Math.min(BUF, left));
                        if (n <= 0) throw new IOException("补丁数据不足");
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        left -= n;
                        written += n;
                    }
                    consumed += len;
                } else {
                    throw new IOException("未知指令: " + type);
                }
            }
            out.flush();
            if (consumed != rawLen) {
                throw new IOException("指令流长度不符: " + consumed + " != " + rawLen);
            }
            return new Result(written, hex(md.digest()));
        } catch (IOException e) {
            outApk.delete();
            throw e;
        } finally {
            if (out != null) {
                try { out.close(); } catch (IOException ignored) { }
            }
            try { src.close(); } catch (IOException ignored) { }
        }
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    static String sha256Of(File f) throws IOException {
        MessageDigest md = sha256();
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[BUF];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
        return hex(md.digest());
    }

    private static byte[] readAll(File f, int cap) throws IOException {
        long len = f.length();
        if (len <= 0 || len > cap) throw new IOException("补丁大小异常: " + len);
        ByteArrayOutputStream bo = new ByteArrayOutputStream((int) len);
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[BUF];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
        return bo.toByteArray();
    }
}
