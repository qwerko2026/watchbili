package com.watchbili;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 通过用户自备的 OpenAI 兼容接口生成字幕：
 * 1) POST /audio/transcriptions 识别语音（优先 SRT，失败回退 verbose_json）；
 * 2) POST /chat/completions 按行翻译（行数不一致时保留原文）；
 * 3) 各分片识别结果按分片起始时间平移后合并成完整时间轴。
 * 接口地址、Key 与模型均由用户在应用内配置，代码不内置任何密钥。
 */
public final class AiSubtitle {

    public interface Progress {
        void onProgress(int percent, String stage);
    }

    private static final String CRLF = "\r\n";

    private AiSubtitle() {
    }

    public static List<Subtitle.Cue> generate(Context c, List<AudioExtractor.Chunk> chunks,
                                              Progress cb) throws Exception {
        ArrayList<Subtitle.Cue> out = new ArrayList<>();
        if (chunks == null || chunks.isEmpty()) throw new IOException("没有可识别的音频");
        String langName = AiConfig.targetLangName(c);
        boolean needTranslate = AiConfig.translate(c);
        int n = chunks.size();
        for (int i = 0; i < n; i++) {
            checkInterrupted();
            AudioExtractor.Chunk chunk = chunks.get(i);
            if (cb != null) cb.onProgress(i * 100 / n, "识别语音 " + (i + 1) + "/" + n);
            List<Subtitle.Cue> cues = transcribe(c, chunk);
            checkInterrupted();
            if (needTranslate && !cues.isEmpty()) {
                if (cb != null) cb.onProgress(i * 100 / n, "翻译字幕 " + (i + 1) + "/" + n);
                translateCues(c, cues, langName);
            }
            out.addAll(cues);
        }
        Subtitle s = Subtitle.fromCues(out);
        if (s.isEmpty()) throw new IOException("未识别到语音内容");
        return s.cues;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("已取消");
    }

    // ---------------- 语音识别 ----------------

    private static List<Subtitle.Cue> transcribe(Context c, AudioExtractor.Chunk chunk)
            throws IOException {
        String body;
        try {
            body = postAudio(c, chunk.file, "srt");
        } catch (IOException e) {
            String json = postAudio(c, chunk.file, "verbose_json");
            return parseVerbose(json, chunk);
        }
        Subtitle parsed = Subtitle.parse(body);
        if (!parsed.isEmpty()) return shift(parsed.cues, chunk.startMs);

        String text = Subtitle.singleLine(jsonText(body));
        List<Subtitle.Cue> list = new ArrayList<>();
        if (!text.isEmpty()) {
            list.add(new Subtitle.Cue(chunk.startMs, chunk.startMs + chunk.durationMs, text));
        }
        return list;
    }

    private static List<Subtitle.Cue> parseVerbose(String json, AudioExtractor.Chunk chunk) {
        List<Subtitle.Cue> list = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(json);
            JSONArray segs = o.optJSONArray("segments");
            if (segs != null) {
                for (int i = 0; i < segs.length(); i++) {
                    JSONObject seg = segs.optJSONObject(i);
                    if (seg == null) continue;
                    String t = Subtitle.singleLine(seg.optString("text"));
                    if (t.isEmpty()) continue;
                    long start = chunk.startMs + Math.round(seg.optDouble("start", 0) * 1000);
                    long end = chunk.startMs + Math.round(seg.optDouble("end", 0) * 1000);
                    list.add(new Subtitle.Cue(start, Math.max(start + 200, end), t));
                }
            }
            if (list.isEmpty()) {
                String text = Subtitle.singleLine(o.optString("text"));
                if (!text.isEmpty()) {
                    list.add(new Subtitle.Cue(chunk.startMs,
                            chunk.startMs + chunk.durationMs, text));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static String jsonText(String body) {
        if (body == null) return "";
        String t = body.trim();
        if (t.startsWith("{")) {
            try {
                return new JSONObject(t).optString("text");
            } catch (Exception ignored) {
            }
        }
        return t;
    }

    private static List<Subtitle.Cue> shift(List<Subtitle.Cue> cues, long offset) {
        for (Subtitle.Cue c : cues) {
            c.start += offset;
            c.end += offset;
        }
        return cues;
    }

    /** 生成 multipart 请求体到临时文件后流式上传，避免大音频占用堆内存。 */
    private static String postAudio(Context c, File wav, String format) throws IOException {
        String boundary = "----watchbili" + Long.toHexString(System.nanoTime());
        File req = new File(wav.getParentFile(), wav.getName() + "." + format + ".req");
        FileOutputStream fos = new FileOutputStream(req);
        try {
            writeField(fos, boundary, "model", AiConfig.asrModel(c));
            writeField(fos, boundary, "response_format", format);
            writeField(fos, boundary, "temperature", "0");

            fos.write(("--" + boundary + CRLF).getBytes("UTF-8"));
            fos.write(("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\""
                    + CRLF).getBytes("UTF-8"));
            fos.write(("Content-Type: audio/wav" + CRLF + CRLF).getBytes("UTF-8"));
            InputStream in = new FileInputStream(wav);
            try {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            } finally {
                in.close();
            }
            fos.write(CRLF.getBytes("UTF-8"));
            fos.write(("--" + boundary + "--" + CRLF).getBytes("UTF-8"));
            fos.flush();
        } finally {
            fos.close();
        }
        try {
            return post(c, AiConfig.baseUrl(c) + "/audio/transcriptions",
                    "multipart/form-data; boundary=" + boundary, req, 300000);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            req.delete();
        }
    }

    private static void writeField(OutputStream out, String boundary, String name, String value)
            throws IOException {
        out.write(("--" + boundary + CRLF).getBytes("UTF-8"));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"" + CRLF).getBytes("UTF-8"));
        out.write(CRLF.getBytes("UTF-8"));
        out.write((value == null ? "" : value).getBytes("UTF-8"));
        out.write(CRLF.getBytes("UTF-8"));
    }

    // ---------------- 翻译 ----------------

    private static void translateCues(Context c, List<Subtitle.Cue> cues, String langName) {
        final int batch = 60;
        for (int from = 0; from < cues.size(); from += batch) {
            int to = Math.min(cues.size(), from + batch);
            List<String> lines = new ArrayList<>();
            for (int i = from; i < to; i++) lines.add(cues.get(i).text);
            try {
                List<String> got = chat(c, langName, lines);
                if (got.size() != lines.size()) continue; // 行数对不上就保留原文，避免错位
                for (int i = 0; i < lines.size(); i++) {
                    String t = Subtitle.singleLine(got.get(i));
                    if (!t.isEmpty()) cues.get(from + i).text = t;
                }
            } catch (Exception ignored) {
                // 翻译失败不影响已识别的原文
            }
        }
    }

    private static List<String> chat(Context c, String langName, List<String> lines)
            throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }

        JSONObject payload = new JSONObject();
        payload.put("model", AiConfig.translateModel(c));
        payload.put("temperature", 0);
        JSONArray messages = new JSONArray();
        JSONObject sys = new JSONObject();
        sys.put("role", "system");
        sys.put("content", "你是字幕翻译。把用户给出的每一行字幕翻译成" + langName
                + "。要求：输出行数与输入完全一致并逐行对应，不合并、不拆分；"
                + "只输出译文，不要编号、不要解释、不要引号。");
        messages.put(sys);
        JSONObject user = new JSONObject();
        user.put("role", "user");
        user.put("content", sb.toString());
        messages.put(user);
        payload.put("messages", messages);

        byte[] data = payload.toString().getBytes("UTF-8");
        String body = postBytes(c, AiConfig.baseUrl(c) + "/chat/completions",
                "application/json; charset=UTF-8", data, 120000);
        JSONObject o = new JSONObject(body);
        JSONArray choices = o.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new IOException("翻译接口无结果");
        JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
        String content = msg == null ? "" : msg.optString("content");
        content = content.replace("```", "").trim();
        String[] raw = content.split("\n");
        List<String> out = new ArrayList<>();
        for (String line : raw) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            t = t.replaceFirst("^\\d{1,3}\\s*[.、):：]\\s*", "").trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    // ---------------- HTTP ----------------

    private static String post(Context c, String url, String contentType, File body, int readTimeout)
            throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(readTimeout);
            conn.setFixedLengthStreamingMode(body.length());
            conn.setRequestProperty("Authorization", "Bearer " + AiConfig.apiKey(c));
            conn.setRequestProperty("Content-Type", contentType);
            conn.setRequestProperty("Accept", "application/json");
            OutputStream os = conn.getOutputStream();
            InputStream in = new FileInputStream(body);
            try {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } finally {
                in.close();
                os.close();
            }
            return finish(conn);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String postBytes(Context c, String url, String contentType, byte[] body,
                                    int readTimeout) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(readTimeout);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty("Authorization", "Bearer " + AiConfig.apiKey(c));
            conn.setRequestProperty("Content-Type", contentType);
            conn.setRequestProperty("Accept", "application/json");
            OutputStream os = conn.getOutputStream();
            try {
                os.write(body);
            } finally {
                os.close();
            }
            return finish(conn);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String finish(HttpURLConnection conn) throws IOException {
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = readAll(in);
        if (code >= 400) {
            throw new IOException("接口返回 " + code + "：" + brief(text));
        }
        return text;
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String brief(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }
}
