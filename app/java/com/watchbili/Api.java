package com.watchbili;

import android.content.Context;
import android.net.Uri;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** B 站 Web 接口封装（只做只读浏览与播放，不修改账号数据）。 */
public final class Api {
    public static final String API = "https://api.bilibili.com";
    public static final String PASS = "https://passport.bilibili.com";

    public interface DataCb<T> {
        void ok(T data);
        void fail(Exception e);
    }

    public interface ListCb {
        void ok(List<Video> list, boolean hasMore);
        void fail(Exception e);
    }

    public interface FolderCb {
        void ok(List<FavFolder> list);
        void fail(Exception e);
    }

    public static class PlayInfo {
        public String url = "";
        public int quality = 0;
        public long lengthMs = 0;
        public List<String> backups = new ArrayList<>();
    }

    /** 播放地址短期缓存：预加载下一个视频，切集时直接复用。 */
    private static final HashMap<String, PlayCache> PLAY_CACHE = new HashMap<>();

    private static class PlayCache {
        PlayInfo info;
        long at;
    }

    private static String playKey(String bvid, long cid, int qn) {
        return bvid + ":" + cid + ":" + qn;
    }

    private static synchronized PlayInfo cachedPlay(String key) {
        PlayCache pc = PLAY_CACHE.get(key);
        if (pc == null) return null;
        if (System.currentTimeMillis() - pc.at > 10 * 60 * 1000L) {
            PLAY_CACHE.remove(key);
            return null;
        }
        return pc.info;
    }

    private static synchronized void putPlay(String key, PlayInfo info) {
        if (info == null || info.url == null || info.url.isEmpty()) return;
        if (PLAY_CACHE.size() > 12) {
            String oldest = null;
            long at = Long.MAX_VALUE;
            for (Map.Entry<String, PlayCache> e : PLAY_CACHE.entrySet()) {
                if (e.getValue().at < at) {
                    at = e.getValue().at;
                    oldest = e.getKey();
                }
            }
            if (oldest != null) PLAY_CACHE.remove(oldest);
        }
        PlayCache pc = new PlayCache();
        pc.info = info;
        pc.at = System.currentTimeMillis();
        PLAY_CACHE.put(key, pc);
    }

    /** 智能预加载：仅提前取播放地址，不预下载视频数据。 */
    public static void prefetchPlay(final Context c, final String bvid, final long cid,
                                    final int qn) {
        if (bvid == null || bvid.isEmpty() || cid <= 0) return;
        if (cachedPlay(playKey(bvid, cid, qn)) != null) return;
        playUrl(c, bvid, cid, qn, new DataCb<PlayInfo>() {
            @Override
            public void ok(PlayInfo data) {
            }

            @Override
            public void fail(Exception e) {
            }
        });
    }

    public static class Qr {
        public String url = "";
        public String key = "";
    }

    public static class QrState {
        public int code = -1;
        public String message = "";
        public boolean success = false;
        public String sessdata = "";
        public String biliJct = "";
        public String uid = "";
    }

    private Api() {
    }

    private static void check(JSONObject o) throws IOException {
        int code = o.optInt("code", -1);
        if (code != 0) {
            throw new IOException(o.optString("message", "接口错误 " + code));
        }
    }

    private static String fixImg(String u) {
        if (u == null) return "";
        if (u.startsWith("//")) return "https:" + u;
        if (u.startsWith("http://")) return "https://" + u.substring(7);
        return u;
    }

    private static <T> Http.Cb<T> cb(final DataCb<T> out) {
        return new Http.Cb<T>() {
            @Override
            public void ok(T data) {
                out.ok(data);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        };
    }

    /** 热门视频（无需登录）。 */
    public static void popular(final Context c, final int pn, final ListCb out) {
        Http.async(new java.util.concurrent.Callable<Object[]>() {
            @Override
            public Object[] call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/web-interface/popular?ps=20&pn=" + pn);
                check(o);
                JSONArray arr = o.getJSONObject("data").optJSONArray("list");
                List<Video> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject v = arr.getJSONObject(i);
                        Video it = new Video();
                        it.bvid = v.optString("bvid");
                        it.cid = v.optLong("cid");
                        it.title = v.optString("title");
                        it.cover = fixImg(v.optString("pic"));
                        JSONObject ow = v.optJSONObject("owner");
                        it.up = ow == null ? "" : ow.optString("name");
                        it.durationSec = v.optInt("duration");
                        JSONObject st = v.optJSONObject("stat");
                        it.view = st == null ? 0 : st.optLong("view");
                        list.add(it);
                    }
                }
                return new Object[]{list, arr != null && arr.length() >= 20};
            }
        }, new Http.Cb<Object[]>() {
            @SuppressWarnings("unchecked")
            @Override
            public void ok(Object[] data) {
                out.ok((List<Video>) data[0], (Boolean) data[1]);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 观看历史（需登录），游标分页。 */
    public static void history(final Context c, final long kid, final long viewAt,
                               final String business, final ListCb out) {
        Http.async(new java.util.concurrent.Callable<Object[]>() {
            @Override
            public Object[] call() throws Exception {
                String biz = business == null ? "" : business;
                String url = API + "/x/web-interface/history/cursor?ps=30&max=" + kid
                        + "&view_at=" + viewAt + "&business=" + URLEncoder.encode(biz, "UTF-8");
                JSONObject o = Http.json(c, url);
                check(o);
                JSONObject data = o.optJSONObject("data");
                JSONArray arr = data == null ? null : data.optJSONArray("list");
                List<Video> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject v = arr.getJSONObject(i);
                        JSONObject h = v.optJSONObject("history");
                        Video it = new Video();
                        it.bvid = h == null ? "" : h.optString("bvid");
                        it.cid = h == null ? 0 : h.optLong("cid");
                        it.business = h == null ? "" : h.optString("business");
                        it.title = v.optString("title");
                        it.cover = fixImg(v.optString("cover"));
                        it.up = v.optString("author_name");
                        it.durationSec = v.optInt("duration");
                        it.progressMs = v.optLong("progress") * 1000L;
                        it.kid = v.optLong("kid");
                        it.viewAt = v.optLong("view_at");
                        if (!it.bvid.isEmpty()) list.add(it);
                    }
                }
                return new Object[]{list, arr != null && arr.length() >= 20};
            }
        }, new Http.Cb<Object[]>() {
            @SuppressWarnings("unchecked")
            @Override
            public void ok(Object[] data) {
                out.ok((List<Video>) data[0], (Boolean) data[1]);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 收藏夹列表（需登录）。 */
    public static void favFolders(final Context c, final String mid, final FolderCb out) {
        Http.async(new java.util.concurrent.Callable<List<FavFolder>>() {
            @Override
            public List<FavFolder> call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/v3/fav/folder/created/list-all?up_mid="
                        + URLEncoder.encode(mid == null ? "" : mid, "UTF-8") + "&platform=web");
                check(o);
                JSONObject data = o.optJSONObject("data");
                JSONArray arr = data == null ? null : data.optJSONArray("list");
                List<FavFolder> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject f = arr.getJSONObject(i);
                        FavFolder ff = new FavFolder();
                        ff.id = f.optLong("id");
                        ff.title = f.optString("title");
                        ff.count = f.optInt("media_count");
                        list.add(ff);
                    }
                }
                return list;
            }
        }, new Http.Cb<List<FavFolder>>() {
            @Override
            public void ok(List<FavFolder> data) {
                out.ok(data);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 收藏夹内容（需登录）。 */
    public static void favItems(final Context c, final long mediaId, final int pn, final ListCb out) {
        Http.async(new java.util.concurrent.Callable<Object[]>() {
            @Override
            public Object[] call() throws Exception {
                String url = API + "/x/v3/fav/resource/list?media_id=" + mediaId
                        + "&ps=20&pn=" + pn + "&platform=web";
                JSONObject o = Http.json(c, url);
                check(o);
                JSONObject data = o.optJSONObject("data");
                JSONArray arr = data == null ? null : data.optJSONArray("medias");
                List<Video> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject v = arr.getJSONObject(i);
                        Video it = new Video();
                        it.bvid = v.optString("bvid");
                        it.title = v.optString("title");
                        it.cover = fixImg(v.optString("cover"));
                        it.durationSec = v.optInt("duration");
                        JSONObject up = v.optJSONObject("upper");
                        it.up = up == null ? "" : up.optString("name");
                        JSONObject cnt = v.optJSONObject("cnt_info");
                        it.view = cnt == null ? 0 : cnt.optLong("play");
                        if (!it.bvid.isEmpty() && !it.title.isEmpty()) list.add(it);
                    }
                }
                boolean more = data != null && data.optBoolean("has_more", false);
                return new Object[]{list, more};
            }
        }, new Http.Cb<Object[]>() {
            @SuppressWarnings("unchecked")
            @Override
            public void ok(Object[] data) {
                out.ok((List<Video>) data[0], (Boolean) data[1]);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** bvid -> 第一分P cid。 */
    public static void cid(final Context c, final String bvid, final DataCb<Long> out) {
        Http.async(new java.util.concurrent.Callable<Long>() {
            @Override
            public Long call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/player/pagelist?bvid="
                        + URLEncoder.encode(bvid, "UTF-8"));
                check(o);
                JSONArray arr = o.optJSONArray("data");
                if (arr == null || arr.length() == 0) throw new IOException("找不到视频分P");
                return arr.getJSONObject(0).optLong("cid");
            }
        }, cb(out));
    }

    /** 取播放地址，默认 480P，失败回退 360P。 */
    public static void playUrl(final Context c, final String bvid, final long cid,
                               final DataCb<PlayInfo> out) {
        playUrl(c, bvid, cid, 32, out);
    }

    /** 取指定清晰度的播放地址，请求失败时自动回退 360P。 */
    public static void playUrl(final Context c, final String bvid, final long cid, final int qn,
                               final DataCb<PlayInfo> out) {
        final String key = playKey(bvid, cid, qn);
        final PlayInfo hit = cachedPlay(key);
        if (hit != null) {
            Http.MAIN.post(new Runnable() {
                @Override
                public void run() {
                    out.ok(hit);
                }
            });
            return;
        }
        Http.async(new java.util.concurrent.Callable<PlayInfo>() {
            @Override
            public PlayInfo call() throws Exception {
                PlayInfo info;
                if (qn <= 16) {
                    info = fetchPlay(c, bvid, cid, 16);
                } else {
                    try {
                        info = fetchPlay(c, bvid, cid, qn);
                    } catch (Exception e) {
                        info = fetchPlay(c, bvid, cid, 16);
                    }
                }
                putPlay(key, info);
                return info;
            }
        }, cb(out));
    }

    /** 风控在缺少 buvid 时容易返回 412，先补一次设备指纹。 */
    private static void ensureBuvid(Context c) {
        if (!Session.buvid3(c).isEmpty()) return;
        try {
            JSONObject s = Http.json(c, API + "/x/frontend/finger/spi");
            JSONObject sd = s.optJSONObject("data");
            if (sd != null) Session.saveBuvid(c, sd.optString("b_3"), sd.optString("b_4"));
        } catch (Exception ignored) {
        }
    }

    private static PlayInfo fetchPlay(Context c, String bvid, long cid, int qn) throws Exception {
        ensureBuvid(c);
        String url = API + "/x/player/playurl?bvid=" + URLEncoder.encode(bvid, "UTF-8")
                + "&cid=" + cid + "&qn=" + qn + "&fnval=0&fnver=0&fourk=0"
                + "&platform=html5&high_quality=1&type=mp4";
        Exception first = null;
        try {
            return parsePlay(Http.json(c, url));
        } catch (Exception e) {
            first = e;
        }
        // 风控 412 时：去掉 Cookie 重试，再尝试 WBI 签名接口
        try {
            return parsePlay(Http.jsonNoCookie(c, url));
        } catch (Exception ignored) {
        }
        try {
            Map<String, String> alt = new HashMap<>();
            alt.put("Cookie", "b_nut=1700000000");
            alt.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
            return parsePlay(Http.json(c, url, alt));
        } catch (Exception ignored) {
        }
        try {
            return fetchWbiPlay(c, bvid, cid, qn);
        } catch (Exception ignored) {
        }
        throw first == null ? new IOException("获取播放地址失败") : first;
    }

    private static PlayInfo parsePlay(JSONObject o) throws Exception {
        check(o);
        JSONObject d = o.optJSONObject("data");
        JSONArray durl = d == null ? null : d.optJSONArray("durl");
        if (durl == null || durl.length() == 0) throw new IOException("该视频暂无可用播放地址");
        JSONObject first = durl.getJSONObject(0);
        PlayInfo pi = new PlayInfo();
        pi.url = first.optString("url");
        pi.quality = d.optInt("quality");
        pi.lengthMs = first.optLong("length");
        JSONArray bu = first.optJSONArray("backup_url");
        if (bu != null) {
            for (int i = 0; i < bu.length(); i++) {
                String u = bu.optString(i);
                if (!u.isEmpty() && !u.equals(pi.url)) pi.backups.add(u);
            }
        }
        if (pi.url.isEmpty()) throw new IOException("播放地址为空");
        return pi;
    }

    // ---------------- UP主主页 ----------------

    public static class UserInfo {
        public long mid = 0;
        public String name = "";
        public String face = "";
        public String sign = "";
        public long fans = 0;
        public int videos = 0;
    }

    private static final HashMap<String, UserPage> USER_CACHE = new HashMap<>();

    private static class UserPage {
        List<Video> list;
        boolean more;
        long at;
    }

    /** 刷新主页时清掉分页缓存，确保重新请求。 */
    public static void evictUserVideos() {
        synchronized (USER_CACHE) {
            USER_CACHE.clear();
        }
    }

    /** UP主基本信息（无需登录）。 */
    public static void userCard(final Context c, final String mid, final DataCb<UserInfo> out) {
        Http.async(new java.util.concurrent.Callable<UserInfo>() {
            @Override
            public UserInfo call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/web-interface/card?mid=" + enc(mid));
                check(o);
                JSONObject d = o.optJSONObject("data");
                JSONObject card = d == null ? null : d.optJSONObject("card");
                if (card == null) throw new IOException("用户信息为空");
                UserInfo u = new UserInfo();
                u.mid = card.optLong("mid");
                u.name = card.optString("name");
                u.face = fixImg(card.optString("face"));
                u.sign = card.optString("sign");
                u.fans = card.optLong("fans");
                u.videos = d.optInt("archive_count", 0);
                return u;
            }
        }, cb(out));
    }

    /** UP主投稿视频，分页加载，页面数据短期缓存。 */
    public static void userVideos(final Context c, final String mid, final int pn,
                                  final ListCb out) {
        final String key = mid + ":" + pn;
        synchronized (USER_CACHE) {
            UserPage page = USER_CACHE.get(key);
            if (page != null && System.currentTimeMillis() - page.at < 2 * 60 * 1000L) {
                final List<Video> copy = new ArrayList<>(page.list);
                final boolean more = page.more;
                Http.MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        out.ok(copy, more);
                    }
                });
                return;
            }
        }
        Http.async(new java.util.concurrent.Callable<Object[]>() {
            @Override
            public Object[] call() throws Exception {
                ensureBuvid(c);
                Map<String, String> p = new HashMap<>();
                p.put("mid", mid);
                p.put("pn", String.valueOf(pn));
                p.put("ps", "20");
                p.put("order", "pubdate");
                p.put("platform", "web");
                p.put("web_location", "1550101");
                String q = wbiQuery(c, p);

                Map<String, String> h = new HashMap<>();
                h.put("Referer", "https://space.bilibili.com/" + mid + "/video");
                h.put("Origin", "https://space.bilibili.com");
                JSONObject o;
                try {
                    o = Http.json(c, API + "/x/space/wbi/arc/search?" + q, h);
                    check(o);
                } catch (Exception first) {
                    // 风控兜底：普通空间接口
                    o = Http.json(c, API + "/x/space/arc/search?mid=" + enc(mid)
                            + "&pn=" + pn + "&ps=20&order=pubdate&platform=web", h);
                    check(o);
                }

                JSONObject d = o.optJSONObject("data");
                JSONObject listObj = d == null ? null : d.optJSONObject("list");
                JSONArray vlist = listObj == null ? null : listObj.optJSONArray("vlist");
                JSONObject pageObj = d == null ? null : d.optJSONObject("page");
                int total = pageObj == null ? 0 : pageObj.optInt("count", 0);
                List<Video> list = new ArrayList<>();
                if (vlist != null) {
                    for (int i = 0; i < vlist.length(); i++) {
                        JSONObject v = vlist.getJSONObject(i);
                        Video it = new Video();
                        it.bvid = v.optString("bvid");
                        it.aid = v.optLong("aid");
                        it.title = v.optString("title");
                        it.cover = fixImg(v.optString("pic"));
                        it.up = v.optString("author");
                        it.mid = v.optLong("mid");
                        it.durationSec = parseDur(v.optString("length"));
                        it.view = v.optLong("play");
                        it.danmaku = v.optLong("video_review");
                        it.desc = v.optString("description");
                        it.pubdate = v.optLong("created");
                        if (!it.bvid.isEmpty() && !it.title.isEmpty()) list.add(it);
                    }
                }
                boolean more = vlist != null && vlist.length() >= 20
                        && (total <= 0 || pn * 20 < total);

                synchronized (USER_CACHE) {
                    UserPage up = new UserPage();
                    up.list = new ArrayList<>(list);
                    up.more = more;
                    up.at = System.currentTimeMillis();
                    if (USER_CACHE.size() > 24) USER_CACHE.clear();
                    USER_CACHE.put(key, up);
                }
                return new Object[]{list, more};
            }
        }, new Http.Cb<Object[]>() {
            @SuppressWarnings("unchecked")
            @Override
            public void ok(Object[] data) {
                out.ok((List<Video>) data[0], (Boolean) data[1]);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    // ---------------- WBI 签名（playurl 风控兜底） ----------------

    private static final int[] WBI_TAB = {
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
            27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
            37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
            22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52};

    private static volatile String wbiMixin = "";
    private static volatile long wbiAt = 0;

    private static String wbiKey(Context c) throws Exception {
        if (!wbiMixin.isEmpty() && System.currentTimeMillis() - wbiAt < 20 * 60 * 1000L) {
            return wbiMixin;
        }
        JSONObject nav;
        try {
            nav = Http.json(c, API + "/x/web-interface/nav");
        } catch (Exception e) {
            // Cookie 异常时用无登录态重新取一次密钥
            nav = Http.jsonNoCookie(c, API + "/x/web-interface/nav");
        }
        JSONObject d = nav.optJSONObject("data");
        JSONObject wi = d == null ? null : d.optJSONObject("wbi_img");
        String img = name(wi == null ? "" : wi.optString("img_url"));
        String sub = name(wi == null ? "" : wi.optString("sub_url"));
        if (img.length() < 32 || sub.length() < 32) throw new IOException("WBI 密钥获取失败");
        String raw = img + sub;
        StringBuilder sb = new StringBuilder();
        for (int idx : WBI_TAB) sb.append(raw.charAt(idx));
        // wbi mixin key 只取前 32 位，取满 64 位会导致签名错误（-352）
        wbiMixin = sb.substring(0, 32);
        wbiAt = System.currentTimeMillis();
        return wbiMixin;
    }

    /** 对参数做 WBI 签名，返回可直接拼到 URL 的查询串。 */
    private static String wbiQuery(Context c, Map<String, String> p) throws Exception {
        String mixin = wbiKey(c);
        p.put("wts", String.valueOf(System.currentTimeMillis() / 1000L));
        List<String> keys = new ArrayList<>(p.keySet());
        Collections.sort(keys);
        StringBuilder q = new StringBuilder();
        for (String k : keys) {
            if (q.length() > 0) q.append('&');
            q.append(enc(k)).append('=').append(enc(wbiFilter(p.get(k))));
        }
        return q + "&w_rid=" + md5(q.toString() + mixin);
    }

    private static String name(String url) {
        int i = url.lastIndexOf('/');
        String s = i >= 0 ? url.substring(i + 1) : url;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        if (s.endsWith(".png")) s = s.substring(0, s.length() - 4);
        return s;
    }

    private static PlayInfo fetchWbiPlay(Context c, String bvid, long cid, int qn) throws Exception {
        Map<String, String> p = new HashMap<>();
        p.put("bvid", bvid == null ? "" : bvid);
        p.put("cid", String.valueOf(cid));
        p.put("qn", String.valueOf(qn));
        p.put("fnval", "0");
        p.put("fnver", "0");
        p.put("fourk", "0");
        p.put("platform", "html5");
        p.put("high_quality", "1");
        p.put("type", "mp4");
        String q = wbiQuery(c, p);
        JSONObject o = Http.json(c, API + "/x/player/wbi/playurl?" + q);
        return parsePlay(o);
    }

    /** 聚合搜索接口兜底：一次返回各类型结果，取其中的视频列表。 */
    private static List<Video> allSearch(Context c, String keyword) {
        List<Video> out = new ArrayList<>();
        try {
            JSONObject o = Http.json(c,
                    API + "/x/web-interface/search/all/v2?keyword=" + enc(keyword));
            JSONObject d = o.optJSONObject("data");
            JSONArray groups = d == null ? null : d.optJSONArray("result");
            if (groups == null) return out;
            for (int i = 0; i < groups.length(); i++) {
                JSONObject g = groups.optJSONObject(i);
                if (g == null || !"video".equals(g.optString("result_type"))) continue;
                JSONArray arr = g.optJSONArray("data");
                if (arr == null) continue;
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject v = arr.optJSONObject(j);
                    if (v == null) continue;
                    Video it = new Video();
                    it.bvid = v.optString("bvid");
                    it.title = stripHtml(v.optString("title"));
                    it.cover = fixImg(v.optString("pic"));
                    it.up = stripHtml(v.optString("author"));
                    it.durationSec = parseDur(v.optString("duration"));
                    it.view = v.optLong("play");
                    it.danmaku = v.optLong("danmaku");
                    if (!it.bvid.isEmpty() && !it.title.isEmpty()) out.add(it);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * 手机客户端搜索接口兜底：按 App 的签名规则请求，返回的 aid 再转成 bvid。
     * 仅在 Web 搜索为空时使用，速度较慢但能避免完全搜不到内容。
     */
    private static List<Video> appSearch(Context c, String keyword, int pn) {
        List<Video> out = new ArrayList<>();
        try {
            String secret = "560c52ccd288fed045859ed18bffd973";
            java.util.TreeMap<String, String> p = new java.util.TreeMap<>();
            p.put("appkey", "1d8b6e7d45233436");
            p.put("build", "6240200");
            p.put("keyword", keyword == null ? "" : keyword);
            p.put("mobi_app", "android");
            p.put("order", "totalrank");
            p.put("page", String.valueOf(pn));
            p.put("page_size", "20");
            p.put("platform", "android");
            p.put("search_type", "video");
            StringBuilder q = new StringBuilder();
            for (Map.Entry<String, String> e : p.entrySet()) {
                if (q.length() > 0) q.append('&');
                q.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            }
            String sign = md5(q.toString() + secret);
            JSONObject o = Http.json(c,
                    "https://app.bilibili.com/x/v2/search?" + q + "&sign=" + sign);
            JSONObject d = o.optJSONObject("data");
            JSONArray items = d == null ? null : d.optJSONArray("item");
            if (items == null) return out;

            int converted = 0;
            for (int i = 0; i < items.length() && converted < 10; i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || !"av".equals(item.optString("goto"))) continue;
                long aid = item.optLong("param");
                if (aid <= 0) continue;
                try {
                    JSONObject vo = Http.json(c, API + "/x/web-interface/view?aid=" + aid);
                    JSONObject vd = vo.optJSONObject("data");
                    if (vd == null) continue;
                    Video v = parseItem(vd);
                    if (v.bvid == null || v.bvid.isEmpty()) continue;
                    v.title = stripHtml(v.title);
                    v.desc = stripHtml(v.desc);
                    v.up = stripHtml(v.up);
                    out.add(v);
                    converted++;
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String enc(String s) {
        try {
            // 空格统一用 %20，避免部分接口把 + 当作普通字符导致搜索为空
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "";
        }
    }

    private static String wbiFilter(String s) {
        if (s == null) return "";
        return s.replace("!", "").replace("'", "").replace("(", "")
                .replace(")", "").replace("*", "");
    }

    private static String md5(String s) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        byte[] b = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** 弹幕列表。 */
    public static void danmaku(final Context c, final long cid, final DataCb<List<Danmaku>> out) {
        Http.async(new java.util.concurrent.Callable<List<Danmaku>>() {
            @Override
            public List<Danmaku> call() throws Exception {
                byte[] b = Http.bytes(c, API + "/x/v1/dm/list.so?oid=" + cid);
                return parseDanmaku(b);
            }
        }, cb(out));
    }

    private static List<Danmaku> parseDanmaku(byte[] data) {
        List<Danmaku> list = new ArrayList<>();
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(new ByteArrayInputStream(data), null);
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT && list.size() < 6000) {
                if (ev == XmlPullParser.START_TAG && "d".equals(p.getName())) {
                    String attr = p.getAttributeValue(null, "p");
                    String text = p.nextText();
                    if (attr != null && text != null && !text.isEmpty() && text.length() < 80) {
                        String[] a = attr.split(",");
                        if (a.length >= 4) {
                            Danmaku d = new Danmaku();
                            d.timeMs = (long) (Float.parseFloat(a[0]) * 1000f);
                            d.mode = Integer.parseInt(a[1]);
                            d.color = Integer.parseInt(a[3]);
                            d.text = text;
                            if (d.mode >= 1 && d.mode <= 3 && d.timeMs >= 0) {
                                list.add(d);
                            }
                        }
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {
        }
        Collections.sort(list, new Comparator<Danmaku>() {
            @Override
            public int compare(Danmaku a, Danmaku b) {
                return Long.compare(a.timeMs, b.timeMs);
            }
        });
        return list;
    }

    // ---------------- 详情 / 相关 / 评论 / 搜索 / 稍后再看 ----------------

    public static class Comment {
        public String user = "";
        public String face = "";
        public String text = "";
        public long like = 0;
        public int floor = 0;
    }

    public interface CommentCb {
        void ok(List<Comment> list, boolean hasMore, int total);
        void fail(Exception e);
    }

    private static void fillStat(Video it, JSONObject v) {
        JSONObject st = v.optJSONObject("stat");
        if (st == null) return;
        it.view = st.optLong("view");
        it.danmaku = st.optLong("danmaku");
        it.like = st.optLong("like");
    }

    private static Video parseItem(JSONObject v) {
        Video it = new Video();
        it.bvid = v.optString("bvid");
        it.aid = v.optLong("aid");
        it.cid = v.optLong("cid");
        it.title = v.optString("title");
        it.cover = fixImg(v.optString("pic"));
        it.durationSec = v.optInt("duration");
        JSONObject ow = v.optJSONObject("owner");
        if (ow != null) {
            it.up = ow.optString("name");
            it.mid = ow.optLong("mid");
            it.upFace = fixImg(ow.optString("face"));
        }
        fillStat(it, v);
        return it;
    }

    /** 视频详情。 */
    public static void view(final Context c, final String bvid, final DataCb<Video> out) {
        Http.async(new java.util.concurrent.Callable<Video>() {
            @Override
            public Video call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/web-interface/view?bvid="
                        + URLEncoder.encode(bvid == null ? "" : bvid, "UTF-8"));
                check(o);
                JSONObject d = o.getJSONObject("data");
                Video it = parseItem(d);
                it.desc = d.optString("desc");
                it.pubdate = d.optLong("pubdate");
                it.cid = d.optLong("cid");
                it.aid = d.optLong("aid");
                it.pageCount = d.optInt("videos", 0);

                try {
                JSONArray pages = d.optJSONArray("pages");
                if (pages != null) {
                    for (int i = 0; i < pages.length(); i++) {
                        JSONObject pg = pages.getJSONObject(i);
                        Video.Part p = new Video.Part();
                        p.bvid = it.bvid;
                        p.aid = it.aid;
                        p.cid = pg.optLong("cid");
                        p.page = pg.optInt("page");
                        p.title = pg.optString("part");
                        p.durationSec = pg.optInt("duration");
                        if (p.cid > 0) it.parts.add(p);
                    }
                }
                } catch (Exception ignored) {
                    // 分P数据异常不影响详情主体
                }

                // 详情接口缺少 pages 时，用分P列表接口兜底
                if (it.parts.isEmpty() && it.pageCount > 1) {
                    try {
                        JSONObject pl = Http.json(c, API + "/x/player/pagelist?bvid="
                                + URLEncoder.encode(it.bvid == null ? "" : it.bvid, "UTF-8"));
                        JSONArray arr = pl.optJSONArray("data");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject pg = arr.getJSONObject(i);
                                Video.Part p = new Video.Part();
                                p.bvid = it.bvid;
                                p.aid = it.aid;
                                p.cid = pg.optLong("cid");
                                p.page = pg.optInt("page");
                                p.title = pg.optString("part");
                                p.durationSec = pg.optInt("duration");
                                if (p.cid > 0) it.parts.add(p);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }

                try {
                JSONObject ugc = d.optJSONObject("ugc_season");
                if (ugc != null) {
                    it.seasonTitle = ugc.optString("title");
                    JSONArray sections = ugc.optJSONArray("sections");
                    java.util.HashSet<String> seen = new java.util.HashSet<>();
                    if (sections != null) {
                        for (int s = 0; s < sections.length(); s++) {
                            JSONObject sec = sections.getJSONObject(s);
                            JSONArray eps = sec.optJSONArray("episodes");
                            if (eps == null) continue;
                            for (int i = 0; i < eps.length(); i++) {
                                JSONObject ep = eps.getJSONObject(i);
                                Video.Part p = new Video.Part();
                                p.aid = ep.optLong("aid");
                                p.bvid = ep.optString("bvid");
                                p.cid = ep.optLong("cid");
                                p.title = ep.optString("title");
                                JSONObject arc = ep.optJSONObject("arc");
                                if (arc != null) {
                                    p.durationSec = arc.optInt("duration");
                                    if (p.title.isEmpty()) p.title = arc.optString("title");
                                }
                                if (p.cid == 0) {
                                    JSONObject pg = ep.optJSONObject("page");
                                    if (pg != null) p.cid = pg.optLong("cid");
                                }
                                if (!p.bvid.isEmpty() && seen.add(p.bvid)) it.episodes.add(p);
                            }
                        }
                    }
                }
                } catch (Exception ignored) {
                    // 合集数据异常不影响详情主体
                }
                return it;
            }
        }, cb(out));
    }

    /** 相关推荐。 */
    public static void related(final Context c, final String bvid, final ListCb out) {
        Http.async(new java.util.concurrent.Callable<List<Video>>() {
            @Override
            public List<Video> call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/web-interface/archive/related?bvid="
                        + URLEncoder.encode(bvid == null ? "" : bvid, "UTF-8"));
                check(o);
                JSONArray arr = o.optJSONArray("data");
                List<Video> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        Video it = parseItem(arr.getJSONObject(i));
                        if (!it.bvid.isEmpty()) list.add(it);
                    }
                }
                return list;
            }
        }, new Http.Cb<List<Video>>() {
            @Override
            public void ok(List<Video> data) {
                out.ok(data, false);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 评论列表（热门排序）。 */
    public static void comments(final Context c, final long aid, final int pn, final CommentCb out) {
        Http.async(new java.util.concurrent.Callable<Object[]>() {
            @Override
            public Object[] call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/v2/reply?type=1&oid=" + aid
                        + "&ps=20&pn=" + pn + "&sort=2");
                check(o);
                JSONObject d = o.optJSONObject("data");
                JSONArray arr = d == null ? null : d.optJSONArray("replies");
                int total = 0;
                JSONObject page = d == null ? null : d.optJSONObject("page");
                if (page != null) total = page.optInt("count");
                List<Comment> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject r = arr.getJSONObject(i);
                        Comment cm = new Comment();
                        JSONObject mem = r.optJSONObject("member");
                        if (mem != null) {
                            cm.user = mem.optString("uname");
                            cm.face = fixImg(mem.optString("avatar"));
                        }
                        JSONObject content = r.optJSONObject("content");
                        if (content != null) cm.text = content.optString("message");
                        cm.like = r.optLong("like");
                        cm.floor = r.optInt("floor");
                        if (!cm.text.isEmpty()) list.add(cm);
                    }
                }
                boolean more = arr != null && arr.length() >= 20 && (total <= 0 || pn * 20 < total);
                return new Object[]{list, more, total};
            }
        }, new Http.Cb<Object[]>() {
            @SuppressWarnings("unchecked")
            @Override
            public void ok(Object[] data) {
                out.ok((List<Comment>) data[0], (Boolean) data[1], (Integer) data[2]);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 搜索视频。 */
    public static void search(final Context c, final String keyword, final int pn, final ListCb out) {
        Http.async(new java.util.concurrent.Callable<Object[]>() {
            @Override
            public Object[] call() throws Exception {
                ensureBuvid(c);
                JSONObject o = null;
                Exception last = null;
                String kw = keyword == null ? "" : keyword;
                for (int attempt = 0; attempt < 2 && o == null; attempt++) {
                    try {
                        Map<String, String> p = new HashMap<>();
                        p.put("search_type", "video");
                        p.put("keyword", kw);
                        p.put("page", String.valueOf(pn));
                        p.put("page_size", "20");
                        p.put("order", "totalrank");
                        p.put("tids", "0");
                        p.put("duration", "0");
                        p.put("from_source", "webtop_search");
                        String q = wbiQuery(c, p);
                        if (attempt == 0) {
                            o = Http.json(c, API + "/x/web-interface/wbi/search/type?" + q);
                        } else {
                            Map<String, String> h = new HashMap<>();
                            h.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                                    + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
                            h.put("Cookie", "b_nut=1700000000");
                            h.put("Referer", "https://search.bilibili.com/");
                            o = Http.json(c, API + "/x/web-interface/wbi/search/type?" + q, h);
                        }
                        check(o);
                    } catch (Exception e) {
                        last = e;
                        o = null;
                    }
                }
                if (o == null) {
                    // 最后退回普通搜索接口，必须带 order 参数，否则容易被 412
                    o = Http.json(c, API + "/x/web-interface/search/type?search_type=video&keyword="
                            + enc(kw)
                            + "&page=" + pn + "&page_size=20&order=totalrank");
                    check(o);
                }
                if (o == null) throw last == null ? new IOException("搜索失败") : last;
                JSONObject d = o.optJSONObject("data");
                JSONArray arr = d == null ? null : d.optJSONArray("result");
                List<Video> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject v = arr.getJSONObject(i);
                        Video it = new Video();
                        it.bvid = v.optString("bvid");
                        it.title = stripHtml(v.optString("title"));
                        it.cover = fixImg(v.optString("pic"));
                        it.up = stripHtml(v.optString("author"));
                        it.mid = v.optLong("mid");
                        it.durationSec = parseDur(v.optString("duration"));
                        it.view = v.optLong("play");
                        it.danmaku = v.optLong("danmaku");
                        it.desc = stripHtml(v.optString("description"));
                        if (!it.bvid.isEmpty() && !it.title.isEmpty()) list.add(it);
                    }
                }
                boolean more = arr != null && arr.length() >= 20;
                if (list.isEmpty()) {
                    // Web 搜索为空时依次尝试聚合搜索接口、手机客户端搜索接口
                    List<Video> alt = allSearch(c, kw);
                    if (!alt.isEmpty()) {
                        list = alt;
                        more = false;
                    }
                }
                if (list.isEmpty()) {
                    List<Video> alt = appSearch(c, kw, pn);
                    if (!alt.isEmpty()) {
                        list = alt;
                        more = alt.size() >= 15;
                    }
                }
                return new Object[]{list, more};
            }
        }, new Http.Cb<Object[]>() {
            @SuppressWarnings("unchecked")
            @Override
            public void ok(Object[] data) {
                out.ok((List<Video>) data[0], (Boolean) data[1]);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 热门搜索词。 */
    public static void hotWords(final Context c, final DataCb<List<String>> out) {
        Http.async(new java.util.concurrent.Callable<List<String>>() {
            @Override
            public List<String> call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/web-interface/search/square?limit=10");
                check(o);
                JSONObject d = o.optJSONObject("data");
                JSONObject tr = d == null ? null : d.optJSONObject("trending");
                JSONArray arr = tr == null ? null : tr.optJSONArray("list");
                List<String> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length() && list.size() < 8; i++) {
                        String k = arr.getJSONObject(i).optString("keyword");
                        if (!k.isEmpty()) list.add(k);
                    }
                }
                return list;
            }
        }, cb(out));
    }

    /** 稍后再看（需登录）。 */
    public static void watchLater(final Context c, final ListCb out) {
        Http.async(new java.util.concurrent.Callable<List<Video>>() {
            @Override
            public List<Video> call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/v2/history/toview");
                check(o);
                JSONObject d = o.optJSONObject("data");
                JSONArray arr = d == null ? null : d.optJSONArray("list");
                List<Video> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject v = arr.getJSONObject(i);
                        Video it = parseItem(v);
                        it.bvid = v.optString("bvid");
                        it.progressMs = v.optLong("progress") * 1000L;
                        if (v.optString("cover").isEmpty()) {
                            it.cover = fixImg(v.optString("pic"));
                        }
                        if (!it.bvid.isEmpty()) list.add(it);
                    }
                }
                return list;
            }
        }, new Http.Cb<List<Video>>() {
            @Override
            public void ok(List<Video> data) {
                out.ok(data, false);
            }

            @Override
            public void fail(Exception e) {
                out.fail(e);
            }
        });
    }

    /** 加入稍后再看（需登录）。 */
    public static void addWatchLater(final Context c, final long aid, final DataCb<Boolean> out) {
        Http.async(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() throws Exception {
                Map<String, String> form = new HashMap<>();
                form.put("aid", String.valueOf(aid));
                form.put("csrf", Session.biliJct(c));
                JSONObject o = Http.postForm(c, API + "/x/v2/history/toview/add", form);
                check(o);
                return true;
            }
        }, cb(out));
    }

    private static int parseDur(String s) {
        try {
            String[] p = s.split(":");
            int t = 0;
            for (String x : p) t = t * 60 + Integer.parseInt(x.trim());
            return t;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String stripHtml(String s) {
        if (s == null) return "";
        String r = s.replaceAll("<[^>]+>", "");
        return r.replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /** 扫码登录：获取二维码。 */
    public static void qrGenerate(final Context c, final DataCb<Qr> out) {
        Http.async(new java.util.concurrent.Callable<Qr>() {
            @Override
            public Qr call() throws Exception {
                JSONObject o = Http.json(c, PASS + "/x/passport-login/web/qrcode/generate?source=main-fe-header");
                check(o);
                JSONObject d = o.getJSONObject("data");
                Qr q = new Qr();
                q.url = d.optString("url");
                q.key = d.optString("qrcode_key");
                if (q.url.isEmpty() || q.key.isEmpty()) throw new IOException("二维码数据为空");
                return q;
            }
        }, cb(out));
    }

    /** 扫码登录：轮询状态。 */
    public static void qrPoll(final Context c, final String key, final DataCb<QrState> out) {
        Http.async(new java.util.concurrent.Callable<QrState>() {
            @Override
            public QrState call() throws Exception {
                JSONObject o = Http.json(c, PASS + "/x/passport-login/web/qrcode/poll?qrcode_key="
                        + URLEncoder.encode(key, "UTF-8") + "&source=main-fe-header");
                check(o);
                JSONObject d = o.getJSONObject("data");
                QrState s = new QrState();
                s.code = d.optInt("code", -1);
                s.message = d.optString("message");
                if (s.code == 0) {
                    String u = d.optString("url");
                    if (!u.isEmpty()) {
                        s.sessdata = rawParam(u, "SESSDATA");
                        s.biliJct = rawParam(u, "bili_jct");
                        s.uid = rawParam(u, "DedeUserID");
                        s.success = !s.sessdata.isEmpty();
                    }
                }
                return s;
            }
        }, cb(out));
    }

    /** 当前登录用户信息。 */
    public static void nav(final Context c, final DataCb<JSONObject> out) {
        Http.async(new java.util.concurrent.Callable<JSONObject>() {
            @Override
            public JSONObject call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/web-interface/nav");
                check(o);
                return o.getJSONObject("data");
            }
        }, cb(out));
    }

    /** 设备指纹（buvid3/buvid4），降低接口风控概率。 */
    public static void spi(final Context c, final DataCb<JSONObject> out) {
        Http.async(new java.util.concurrent.Callable<JSONObject>() {
            @Override
            public JSONObject call() throws Exception {
                JSONObject o = Http.json(c, API + "/x/frontend/finger/spi");
                check(o);
                return o.getJSONObject("data");
            }
        }, cb(out));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** 从登录回调 URL 中取原始（保持百分号编码）的 Cookie 值。 */
    private static String rawParam(String url, String key) {
        try {
            String q = Uri.parse(url).getEncodedQuery();
            if (q == null) return "";
            String[] parts = q.split("&");
            for (String kv : parts) {
                int i = kv.indexOf('=');
                if (i > 0 && key.equals(kv.substring(0, i))) {
                    return kv.substring(i + 1);
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }
}
