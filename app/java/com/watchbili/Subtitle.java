package com.watchbili;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单行字幕模型：SRT 解析、时间轴二分查找与序列化。
 * 解析时把多行文本压成一行，保证播放页底部只显示单行字幕。
 */
public final class Subtitle {

    public static class Cue {
        public long start;
        public long end;
        public String text;

        public Cue(long start, long end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    private static final Pattern TIME = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*"
                    + "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})");
    private static final Pattern TAG = Pattern.compile("<[^>]*>|\\{[^}]*\\}");

    public final ArrayList<Cue> cues = new ArrayList<>();

    public boolean isEmpty() {
        return cues.isEmpty();
    }

    public void add(long start, long end, String text) {
        String t = singleLine(text);
        if (t.isEmpty()) return;
        if (end <= start) end = start + 1500;
        cues.add(new Cue(Math.max(0, start), end, t));
    }

    public void sort() {
        Collections.sort(cues, new Comparator<Cue>() {
            @Override
            public int compare(Cue a, Cue b) {
                return a.start < b.start ? -1 : (a.start > b.start ? 1 : 0);
            }
        });
    }

    /** 解析 SRT；同时兼容没有序号行、时间码使用 '.' 或 ',' 的服务返回。 */
    public static Subtitle parse(String raw) {
        Subtitle s = new Subtitle();
        if (raw == null) return s;
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        long start = -1;
        long end = -1;
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            Matcher m = TIME.matcher(line);
            if (m.find()) {
                if (start >= 0) s.add(start, end, text.toString());
                start = ms(m.group(1), m.group(2), m.group(3), m.group(4));
                end = ms(m.group(5), m.group(6), m.group(7), m.group(8));
                text.setLength(0);
            } else if (start >= 0) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (t.matches("\\d{1,4}")) continue; // 下一段的序号行
                if (text.length() > 0) text.append(' ');
                text.append(t);
            }
        }
        if (start >= 0) s.add(start, end, text.toString());
        s.sort();
        return s;
    }

    /** 取当前时间点的字幕文本；没有则返回空串。二分查找，单次查询为 O(log n)。 */
    public String textAt(long ms) {
        int lo = 0;
        int hi = cues.size() - 1;
        int hit = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).start <= ms) {
                hit = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (hit < 0) return "";
        Cue c = cues.get(hit);
        return ms <= c.end ? c.text : "";
    }

    public String toSrt() {
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (Cue c : cues) {
            sb.append(i++).append('\n');
            sb.append(stamp(c.start)).append(" --> ").append(stamp(c.end)).append('\n');
            sb.append(c.text).append("\n\n");
        }
        return sb.toString();
    }

    public static Subtitle fromCues(List<Cue> list) {
        Subtitle s = new Subtitle();
        s.cues.addAll(list);
        s.sort();
        return s;
    }

    public static String stamp(long ms) {
        if (ms < 0) ms = 0;
        return String.format(Locale.US, "%02d:%02d:%02d,%03d",
                ms / 3600000, (ms % 3600000) / 60000, (ms % 60000) / 1000, ms % 1000);
    }

    private static long ms(String h, String m, String sec, String milli) {
        String f = milli.length() == 1 ? milli + "00" : (milli.length() == 2 ? milli + "0" : milli);
        return Long.parseLong(h) * 3600000L + Long.parseLong(m) * 60000L
                + Long.parseLong(sec) * 1000L + Long.parseLong(f);
    }

    /** 去掉换行、标签与多余空白，得到单行文本。 */
    public static String singleLine(String s) {
        if (s == null) return "";
        String t = TAG.matcher(s.replace("\\N", " ").replace("\\n", " ")).replaceAll(" ");
        t = t.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        t = t.replaceAll("\\s{2,}", " ").trim();
        return t;
    }
}
