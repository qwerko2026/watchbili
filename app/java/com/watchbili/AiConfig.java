package com.watchbili;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * AI 字幕配置：OpenAI 兼容接口地址 / Key / 模型 / 目标语言，以及字幕样式。
 * 只保存在本机 SharedPreferences，不写入仓库、不上传。
 */
public final class AiConfig {
    private static final String PREF = "watchbili_ai";

    public static final String[] LANGS = {"原文", "简体中文", "English", "日本語", "한국어"};
    public static final String[] LANG_CODES = {"", "zh", "en", "ja", "ko"};
    public static final int[] COLORS = {
            0xFFFFFFFF, 0xFFFFEB3B, 0xFF64D2FF, 0xFF8BE04E, 0xFFFB7299
    };
    public static final String[] COLOR_NAMES = {"白色", "黄色", "蓝色", "绿色", "粉色"};

    public static final int FONT_MIN = 20;
    public static final int FONT_MAX = 46;
    public static final int OFFSET_MIN = 40;
    public static final int OFFSET_MAX = 300;

    private AiConfig() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static String baseUrl(Context c) {
        String v = sp(c).getString("base_url", "https://api.openai.com/v1");
        if (v == null || v.trim().isEmpty()) v = "https://api.openai.com/v1";
        v = v.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    public static void setBaseUrl(Context c, String v) {
        sp(c).edit().putString("base_url", v == null ? "" : v.trim()).apply();
    }

    public static String apiKey(Context c) {
        String v = sp(c).getString("api_key", "");
        return v == null ? "" : v.trim();
    }

    public static void setApiKey(Context c, String v) {
        sp(c).edit().putString("api_key", v == null ? "" : v.trim()).apply();
    }

    public static boolean hasKey(Context c) {
        return !apiKey(c).isEmpty();
    }

    public static String asrModel(Context c) {
        String v = sp(c).getString("asr_model", "whisper-1");
        return v == null || v.trim().isEmpty() ? "whisper-1" : v.trim();
    }

    public static void setAsrModel(Context c, String v) {
        sp(c).edit().putString("asr_model", v == null ? "" : v.trim()).apply();
    }

    public static String translateModel(Context c) {
        String v = sp(c).getString("translate_model", "gpt-4o-mini");
        return v == null || v.trim().isEmpty() ? "gpt-4o-mini" : v.trim();
    }

    public static void setTranslateModel(Context c, String v) {
        sp(c).edit().putString("translate_model", v == null ? "" : v.trim()).apply();
    }

    public static int langIndex(Context c) {
        String code = sp(c).getString("lang", "zh");
        for (int i = 0; i < LANG_CODES.length; i++) {
            if (LANG_CODES[i].equals(code)) return i;
        }
        return 1;
    }

    public static void setLangIndex(Context c, int i) {
        if (i < 0 || i >= LANG_CODES.length) i = 1;
        sp(c).edit().putString("lang", LANG_CODES[i]).apply();
    }

    /** 目标语言代码；空串表示不做翻译，直接显示识别原文。 */
    public static String targetLang(Context c) {
        return LANG_CODES[langIndex(c)];
    }

    public static String targetLangName(Context c) {
        return LANGS[langIndex(c)];
    }

    // ---------------- 字幕样式 ----------------

    public static int fontSize(Context c) {
        int v = sp(c).getInt("sub_font", 30);
        if (v < FONT_MIN) v = FONT_MIN;
        if (v > FONT_MAX) v = FONT_MAX;
        return v;
    }

    public static void setFontSize(Context c, int v) {
        if (v < FONT_MIN) v = FONT_MIN;
        if (v > FONT_MAX) v = FONT_MAX;
        sp(c).edit().putInt("sub_font", v).apply();
    }

    public static int color(Context c) {
        return sp(c).getInt("sub_color", COLORS[0]);
    }

    public static void setColor(Context c, int v) {
        sp(c).edit().putInt("sub_color", v).apply();
    }

    public static int colorIndex(Context c) {
        int cur = color(c);
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i] == cur) return i;
        }
        return 0;
    }

    /** 字幕距离画面底部的偏移（设计稿像素，480 宽基准）。 */
    public static int bottomOffset(Context c) {
        int v = sp(c).getInt("sub_offset", 130);
        if (v < OFFSET_MIN) v = OFFSET_MIN;
        if (v > OFFSET_MAX) v = OFFSET_MAX;
        return v;
    }

    public static void setBottomOffset(Context c, int v) {
        if (v < OFFSET_MIN) v = OFFSET_MIN;
        if (v > OFFSET_MAX) v = OFFSET_MAX;
        sp(c).edit().putInt("sub_offset", v).apply();
    }

    /** 生成字幕时是否自动翻译（目标语言为“原文”时关闭）。 */
    public static boolean translate(Context c) {
        return !targetLang(c).isEmpty();
    }
}
