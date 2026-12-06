package com.watchbili;

import android.content.Context;
import android.content.SharedPreferences;

/** 登录态（Cookie）与用户信息持久化。 */
public final class Session {
    private Session() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("watchbili_session", Context.MODE_PRIVATE);
    }

    public static void saveCookies(Context c, String sessdata, String biliJct, String uid) {
        sp(c).edit()
                .putString("sessdata", sessdata == null ? "" : sessdata)
                .putString("bili_jct", biliJct == null ? "" : biliJct)
                .putString("uid", uid == null ? "" : uid)
                .apply();
    }

    public static void saveUser(Context c, String uname, String face, String mid) {
        if (mid != null && !mid.isEmpty()) {
            sp(c).edit().putString("uid", mid).apply();
        }
        sp(c).edit()
                .putString("uname", uname == null ? "" : uname)
                .putString("face", face == null ? "" : face)
                .apply();
    }

    public static void saveBuvid(Context c, String b3, String b4) {
        sp(c).edit()
                .putString("buvid3", b3 == null ? "" : b3)
                .putString("buvid4", b4 == null ? "" : b4)
                .apply();
    }

    public static String buvid3(Context c) {
        return sp(c).getString("buvid3", "");
    }

    public static boolean logged(Context c) {
        return !sp(c).getString("sessdata", "").isEmpty();
    }

    public static String cookie(Context c) {
        StringBuilder sb = new StringBuilder();
        String sess = sp(c).getString("sessdata", "");
        String ck = sp(c).getString("bili_jct", "");
        String uid = sp(c).getString("uid", "");
        if (!sess.isEmpty()) sb.append("SESSDATA=").append(sess).append("; ");
        if (!ck.isEmpty()) sb.append("bili_jct=").append(ck).append("; ");
        if (!uid.isEmpty()) sb.append("DedeUserID=").append(uid).append("; ");
        String b3 = sp(c).getString("buvid3", "");
        String b4 = sp(c).getString("buvid4", "");
        if (!b3.isEmpty()) sb.append("buvid3=").append(b3).append("; ");
        if (!b4.isEmpty()) sb.append("buvid4=").append(b4).append("; ");
        return sb.toString();
    }

    public static String uid(Context c) {
        return sp(c).getString("uid", "");
    }

    public static String biliJct(Context c) {
        return sp(c).getString("bili_jct", "");
    }

    public static String uname(Context c) {
        return sp(c).getString("uname", "");
    }

    public static String face(Context c) {
        return sp(c).getString("face", "");
    }

    public static void clear(Context c) {
        sp(c).edit().clear().apply();
    }
}
