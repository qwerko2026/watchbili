package com.watchbili;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.InflaterInputStream;

/** 轻量网络层：HttpURLConnection + 线程池，无第三方依赖。 */
public final class Http {
    public static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";

    public static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    public static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Cb<T> {
        void ok(T data);
        void fail(Exception e);
    }

    private Http() {
    }

    public static <T> void async(final Callable<T> task, final Cb<T> cb) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final T data = task.call();
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.ok(data);
                        }
                    });
                } catch (final Exception e) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.fail(e);
                        }
                    });
                }
            }
        });
    }

    public static byte[] bytes(Context c, String url) throws IOException {
        return bytes(c, url, null);
    }

    public static byte[] bytes(Context c, String url, Map<String, String> extra) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", "https://www.bilibili.com/");
            conn.setRequestProperty("Origin", "https://www.bilibili.com");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            String ck = Session.cookie(c);
            if (ck != null && !ck.isEmpty()) {
                conn.setRequestProperty("Cookie", ck);
            }
            if (extra != null) {
                for (Map.Entry<String, String> e : extra.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                throw new IOException("HTTP " + code);
            }
            byte[] raw = readAll(in);
            in.close();
            String ce = conn.getContentEncoding();
            if (ce != null && ce.toLowerCase(Locale.US).contains("deflate")) {
                // B 站弹幕接口返回的是原始 deflate（无 zlib 头），不能直接用 InflaterInputStream
                raw = inflate(raw);
            }
            if (code >= 400) {
                throw new IOException("HTTP " + code);
            }
            return raw;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /** 兼容 zlib 头与原始 deflate 两种压缩格式。 */
    private static byte[] inflate(byte[] data) throws IOException {
        boolean zlib = data.length > 1
                && (data[0] & 0x0F) == 8
                && ((((data[0] & 0xFF) << 8) | (data[1] & 0xFF)) % 31 == 0);
        java.util.zip.Inflater inf = new java.util.zip.Inflater(!zlib);
        inf.setInput(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length * 3));
        byte[] buf = new byte[16384];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                } else {
                    out.write(buf, 0, n);
                }
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("deflate 解压失败", e);
        } finally {
            inf.end();
        }
        if (out.size() == 0) throw new IOException("deflate 解压为空");
        return out.toByteArray();
    }

    public static String str(Context c, String url) throws IOException {
        return new String(bytes(c, url), "UTF-8");
    }

    public static JSONObject json(Context c, String url) throws IOException {
        try {
            return new JSONObject(str(c, url));
        } catch (JSONException e) {
            throw new IOException("数据解析失败", e);
        }
    }

    public static JSONObject json(Context c, String url, Map<String, String> extra) throws IOException {
        try {
            return new JSONObject(new String(bytes(c, url, extra), "UTF-8"));
        } catch (JSONException e) {
            throw new IOException("数据解析失败", e);
        }
    }

    /** 不携带 Cookie 的 GET（用于风控 412 时的降级重试）。 */
    public static JSONObject jsonNoCookie(Context c, String url) throws IOException {
        Map<String, String> h = new java.util.HashMap<>();
        // 用无害 Cookie 覆盖登录态，避免带过期 SESSDATA 触发风控
        h.put("Cookie", "b_nut=1700000000");
        return json(c, url, h);
    }

    /** 表单 POST（用于加入稍后再看等需要 csrf 的写操作）。 */
    public static JSONObject postForm(Context c, String url, Map<String, String> form) throws IOException {
        HttpURLConnection conn = null;
        try {
            StringBuilder body = new StringBuilder();
            if (form != null) {
                for (Map.Entry<String, String> e : form.entrySet()) {
                    if (body.length() > 0) body.append('&');
                    body.append(java.net.URLEncoder.encode(e.getKey(), "UTF-8"))
                            .append('=')
                            .append(java.net.URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
                }
            }
            byte[] data = body.toString().getBytes("UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", "https://www.bilibili.com/");
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            String ck = Session.cookie(c);
            if (ck != null && !ck.isEmpty()) {
                conn.setRequestProperty("Cookie", ck);
            }
            java.io.OutputStream out = conn.getOutputStream();
            out.write(data);
            out.close();

            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                throw new IOException("HTTP " + code);
            }
            String ce = conn.getContentEncoding();
            if (ce != null && ce.toLowerCase(Locale.US).contains("deflate")) {
                in = new InflaterInputStream(in);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            in.close();
            if (code >= 400) {
                throw new IOException("HTTP " + code);
            }
            try {
                return new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            } catch (JSONException e) {
                throw new IOException("数据解析失败", e);
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
