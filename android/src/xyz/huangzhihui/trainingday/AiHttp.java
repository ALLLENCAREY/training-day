package xyz.huangzhihui.trainingday;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 智谱开放平台（OpenAI 兼容）的一次性对话调用。
 * 只做搬运：拼 prompt 的逻辑全在网页里，这里收 body、发请求、把 content 原样吐回去。
 * 调用方必须在后台线程调用（会阻塞）。
 */
final class AiHttp {

    private static final String TAG = "AiHttp";
    static final String URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions";
    private static final int CONNECT_MS = 5000;
    private static final int READ_MS = 15000;

    private AiHttp() {
    }

    /** 返回 {"ok":true,"content":"..."} 或 {"ok":false,"err":"...","code":429} */
    static String chat(String key, String bodyJson) {
        String body = build(key, bodyJson);
        if (body == null) return err("bad-body", 0);
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return once(key, body);
            } catch (HttpFail f) {
                last = f;
                // 只有限流和服务端错误值得重试一次
                if (f.code != 429 && f.code < 500) break;
                try {
                    Thread.sleep(800L + attempt * 1200L);
                } catch (InterruptedException ignore) {
                }
            } catch (Exception e) {
                last = e;
                break;
            }
        }
        return err(last instanceof HttpFail ? "http" + ((HttpFail) last).code
                : (last == null ? "unknown" : last.getClass().getSimpleName()), 0);
    }

    private static String build(String key, String bodyJson) {
        try {
            JSONObject in = new JSONObject(bodyJson);
            JSONObject out = new JSONObject();
            out.put("model", in.optString("model", "glm-4-flash-250414"));
            out.put("messages", in.optJSONArray("messages") == null
                    ? new JSONArray() : in.optJSONArray("messages"));
            out.put("temperature", 0);
            out.put("stream", false);
            out.put("max_tokens", 1024);
            return out.toString();
        } catch (Throwable e) {
            Log.e(TAG, "build body failed", e);
            return null;
        }
    }

    private static String once(String key, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(URL).openConnection();
        try {
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("Accept", "application/json");
            byte[] bytes = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(bytes.length);
            OutputStream os = c.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();

            int code = c.getResponseCode();
            String text = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code < 200 || code >= 300) throw new HttpFail(code);

            JSONObject o = new JSONObject(text);
            JSONArray ch = o.optJSONArray("choices");
            if (ch == null || ch.length() == 0) throw new HttpFail(code);
            JSONObject msg = ch.getJSONObject(0).optJSONObject("message");
            String content = msg == null ? "" : msg.optString("content", "");

            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("content", content);
            return out.toString();
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedInputStream in = new BufferedInputStream(is);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        in.close();
        return new String(buf.toByteArray(), "UTF-8");
    }

    private static String err(String msg, int code) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("err", msg);
            if (code > 0) o.put("code", code);
            return o.toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"err\":\"fatal\"}";
        }
    }

    private static final class HttpFail extends Exception {
        final int code;

        HttpFail(int code) {
            super("http " + code);
            this.code = code;
        }
    }
}
