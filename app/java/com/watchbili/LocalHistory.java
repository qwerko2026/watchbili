package com.watchbili;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 未登录用户的本地观看历史。
 * 只写入 SharedPreferences，不参与封面/接口缓存清理，清除缓存后仍然保留。
 */
public final class LocalHistory {
    private static final String PREF = "watchbili_local_history";
    private static final String KEY = "items";
    private static final int MAX = 80;

    private LocalHistory() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 记录一次页面访问：按 bvid 去重并置顶，最多保留 80 条。 */
    public static synchronized void record(Context c, Video src) {
        if (c == null || src == null || src.bvid == null || src.bvid.isEmpty()) return;
        ArrayList<Video> list = list(c);
        Video old = null;
        for (Video x : list) {
            if (src.bvid.equals(x.bvid)) {
                old = x;
                break;
            }
        }
        if (old != null) list.remove(old);

        Video v = new Video();
        v.bvid = src.bvid;
        v.cid = pick(src.cid, old == null ? 0 : old.cid);
        v.aid = pick(src.aid, old == null ? 0 : old.aid);
        v.title = text(src.title, old == null ? "" : old.title);
        v.cover = text(src.cover, old == null ? "" : old.cover);
        v.up = text(src.up, old == null ? "" : old.up);
        v.mid = pick(src.mid, old == null ? 0 : old.mid);
        v.durationSec = (int) pick(src.durationSec, old == null ? 0 : old.durationSec);
        v.progressMs = pick(src.progressMs, old == null ? 0 : old.progressMs);
        v.view = pick(src.view, old == null ? 0 : old.view);
        v.viewAt = System.currentTimeMillis();
        list.add(0, v);
        while (list.size() > MAX) list.remove(list.size() - 1);
        save(c, list);
    }

    /** 更新已存在记录的播放进度（不改变排序）。 */
    public static synchronized void progress(Context c, String bvid, long ms) {
        if (c == null || bvid == null || bvid.isEmpty() || ms <= 0) return;
        ArrayList<Video> list = list(c);
        boolean changed = false;
        for (Video x : list) {
            if (bvid.equals(x.bvid)) {
                x.progressMs = ms;
                changed = true;
                break;
            }
        }
        if (changed) save(c, list);
    }

    public static synchronized ArrayList<Video> list(Context c) {
        ArrayList<Video> out = new ArrayList<>();
        if (c == null) return out;
        try {
            JSONArray arr = new JSONArray(sp(c).getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String bvid = o.optString("bvid");
                if (bvid == null || bvid.isEmpty()) continue;
                Video v = new Video();
                v.bvid = bvid;
                v.cid = o.optLong("cid");
                v.aid = o.optLong("aid");
                v.title = o.optString("title");
                v.cover = o.optString("cover");
                v.up = o.optString("up");
                v.mid = o.optLong("mid");
                v.durationSec = o.optInt("dur");
                v.progressMs = o.optLong("pos");
                v.view = o.optLong("view");
                v.viewAt = o.optLong("at");
                out.add(v);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void save(Context c, List<Video> list) {
        JSONArray arr = new JSONArray();
        for (Video v : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("bvid", v.bvid);
                o.put("cid", v.cid);
                o.put("aid", v.aid);
                o.put("title", v.title == null ? "" : v.title);
                o.put("cover", v.cover == null ? "" : v.cover);
                o.put("up", v.up == null ? "" : v.up);
                o.put("mid", v.mid);
                o.put("dur", v.durationSec);
                o.put("pos", v.progressMs);
                o.put("view", v.view);
                o.put("at", v.viewAt);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        try {
            sp(c).edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static long pick(long a, long b) {
        return a > 0 ? a : b;
    }

    private static String text(String a, String b) {
        return a == null || a.isEmpty() ? (b == null ? "" : b) : a;
    }
}
