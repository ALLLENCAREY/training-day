package xyz.huangzhihui.trainingday;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * 本地中文向量模型（bge-small-zh-v1.5 int8）：
 * 把规则认不准的动作名，对齐到内置动作库里语义最接近的一条。
 * 全离线，不联网。加载完常驻内存，由 MainActivity 负责闲置 10 秒后 close()。
 */
public class SemanticModel {

    private static final String TAG = "SemModel";
    private static final int MAX_LEN = 32;
    private static final float THRESHOLD = 0.60f;   // 低于此分数不改写，避免乱替换

    private final Context ctx;

    private OrtEnvironment env;
    private OrtSession session;
    private Map<String, Integer> vocab;
    private int cls, sep, unk;
    private String[] libNames = new String[0];
    private float[][] libVec = new float[0][];

    private volatile boolean ready;
    private volatile String err = "";

    public SemanticModel(Context c) {
        this.ctx = c.getApplicationContext();
    }

    public boolean isReady() {
        return ready;
    }

    public String lastError() {
        return err;
    }

    /** 加载词表 + 模型 + 动作库向量。耗时约 1-2 秒，必须在后台线程调用。 */
    public synchronized boolean load() {
        if (ready) return true;
        long t0 = System.currentTimeMillis();
        try {
            loadVocab();
            libNames = readLines("action_lib.txt");
            env = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opt = new OrtSession.SessionOptions();
            opt.setIntraOpNumThreads(1);
            opt.setInterOpNumThreads(1);
            session = env.createSession(readBytes("model_quantized.onnx"), opt);

            float[][] vec = new float[libNames.length][];
            for (int i = 0; i < libNames.length; i++) vec[i] = encode(libNames[i]);
            libVec = vec;
            ready = true;
            Log.i(TAG, "ready in " + (System.currentTimeMillis() - t0) + "ms, lib=" + libNames.length
                    + ", dim=" + (libVec.length > 0 ? libVec[0].length : 0));
            return true;
        } catch (Throwable e) {
            err = e.getClass().getSimpleName() + ": " + e.getMessage();
            Log.e(TAG, "load failed: " + err, e);
            close();
            return false;
        }
    }

    public synchronized void close() {
        ready = false;
        libVec = new float[0][];
        try {
            if (session != null) session.close();
        } catch (Throwable ignore) {
        }
        session = null;
    }

    /** 入参 JSON 数组（动作名），返回 [{i, match, s}]，只含达阈值的项。 */
    public synchronized String matchActions(String json) {
        if (!ready) return "[]";
        JSONArray out = new JSONArray();
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                String q = arr.optString(i, "").trim();
                if (q.isEmpty()) continue;
                float[] v = encode(q);
                int best = -1;
                float bs = -1f;
                for (int k = 0; k < libVec.length; k++) {
                    float s = dot(v, libVec[k]);
                    if (s > bs) {
                        bs = s;
                        best = k;
                    }
                }
                if (best >= 0 && bs >= THRESHOLD) {
                    JSONObject o = new JSONObject();
                    o.put("i", i);
                    o.put("match", libNames[best]);
                    o.put("s", Math.round(bs * 100) / 100.0);
                    out.put(o);
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "match failed", e);
            return "[]";
        }
        return out.toString();
    }

    // ---------------- 分词（与打包时 Python 参考实现逐条一致） ----------------

    private void loadVocab() throws Exception {
        Map<String, Integer> m = new HashMap<>(32000);
        BufferedReader r = new BufferedReader(new InputStreamReader(ctx.getAssets().open("vocab.txt"), "UTF-8"));
        String line;
        int i = 0;
        while ((line = r.readLine()) != null) {
            m.put(line, i);
            i++;
        }
        r.close();
        vocab = m;
        cls = idOf("[CLS]");
        sep = idOf("[SEP]");
        unk = idOf("[UNK]");
    }

    private int idOf(String tok) {
        Integer v = vocab.get(tok);
        return v == null ? 100 : v;
    }

    private static boolean isCjk(char ch) {
        return (ch >= 0x4E00 && ch <= 0x9FFF) || (ch >= 0x3400 && ch <= 0x4DBF)
                || (ch >= 0xF900 && ch <= 0xFAFF) || (ch >= 0x3040 && ch <= 0x30FF)
                || (ch >= 0xAC00 && ch <= 0xD7AF);
    }

    private List<Integer> tokenize(String text) {
        String t;
        try {
            t = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
        } catch (Throwable e) {
            t = text.trim().toLowerCase(Locale.ROOT);
        }
        List<Integer> ids = new ArrayList<>(MAX_LEN);
        ids.add(cls);
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch < 128 && Character.isLetterOrDigit(ch)) {
                buf.append(ch);
                continue;
            }
            if (buf.length() > 0) {
                wordpiece(buf.toString(), ids);
                buf.setLength(0);
            }
            if (isCjk(ch)) {
                Integer id = vocab.get(String.valueOf(ch));
                ids.add(id == null ? unk : id);
            }
        }
        if (buf.length() > 0) wordpiece(buf.toString(), ids);
        ids.add(sep);
        return ids.size() > MAX_LEN ? new ArrayList<>(ids.subList(0, MAX_LEN)) : ids;
    }

    private void wordpiece(String w, List<Integer> out) {
        Integer whole = vocab.get(w);
        if (whole != null) {
            out.add(whole);
            return;
        }
        int start = 0;
        int len = w.length();
        while (start < len) {
            int end = len;
            Integer cur = null;
            while (start < end) {
                String piece = (start > 0 ? "##" : "") + w.substring(start, end);
                Integer id = vocab.get(piece);
                if (id != null) {
                    cur = id;
                    break;
                }
                end--;
            }
            if (cur == null) {
                out.add(unk);
                return;
            }
            out.add(cur);
            start = end;
        }
    }

    // ---------------- 推理 ----------------

    private float[] encode(String text) {
        try {
            List<Integer> idl = tokenize(text);
            int L = idl.size();
            long[][] ids = new long[1][L];
            long[][] mask = new long[1][L];
            long[][] tt = new long[1][L];
            for (int i = 0; i < L; i++) {
                ids[0][i] = idl.get(i);
                mask[0][i] = 1;
            }
            Map<String, OnnxTensor> feed = new HashMap<>(4);
            feed.put("input_ids", OnnxTensor.createTensor(env, ids));
            feed.put("attention_mask", OnnxTensor.createTensor(env, mask));
            feed.put("token_type_ids", OnnxTensor.createTensor(env, tt));
            OrtSession.Result res = null;
            try {
                res = session.run(feed);
                float[][][] raw = (float[][][]) res.get(0).getValue();
                float[][] hid = raw[0];
                int dim = hid[0].length;
                float[] v = new float[dim];
                for (int t = 0; t < L; t++) {
                    float[] row = hid[t];
                    for (int d = 0; d < dim; d++) v[d] += row[d];
                }
                double norm = 0;
                for (int d = 0; d < dim; d++) {
                    v[d] /= L;
                    norm += (double) v[d] * v[d];
                }
                norm = Math.sqrt(norm);
                if (norm > 1e-6) for (int d = 0; d < dim; d++) v[d] /= (float) norm;
                return v;
            } finally {
                for (OnnxTensor t : feed.values()) {
                    try {
                        t.close();
                    } catch (Throwable ignore) {
                    }
                }
                if (res != null) {
                    try {
                        res.close();
                    } catch (Throwable ignore) {
                    }
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "encode failed", e);
            return new float[512];
        }
    }

    private static float dot(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        float s = 0;
        for (int i = 0; i < n; i++) s += a[i] * b[i];
        return s;
    }

    // ---------------- 读 assets ----------------

    private byte[] readBytes(String name) throws Exception {
        InputStream is = ctx.getAssets().open(name);
        ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(8192, is.available()));
        byte[] buf = new byte[65536];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toByteArray();
    }

    private String[] readLines(String name) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(ctx.getAssets().open(name), "UTF-8"));
        List<String> list = new ArrayList<>();
        String line;
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (!line.isEmpty()) list.add(line);
        }
        r.close();
        return list.toArray(new String[0]);
    }
}
