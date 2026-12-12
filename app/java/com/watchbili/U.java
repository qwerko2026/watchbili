package com.watchbili;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * 全局设计系统：语义色板、8 基准间距、四级圆角、七档字号与常用组件工厂。
 *
 * <p>尺寸统一以 480 宽设计稿为单位，经 {@link #px(Context, float)} 按屏幕短边等比缩放并夹取上下限，
 * 因此在 454 / 466 / 480 等不同尺寸的手表以及非正方形屏幕上都能保持一致的视觉比例。</p>
 */
public final class U {
    // ---------------- 语义色板 ----------------

    /** 页面底色。 */
    public static final int BG = 0xFF111214;
    /** 一级表面：卡片、列表行、底部导航。 */
    public static final int CARD = 0xFF1C1E22;
    /** 二级表面：卡片内的缩略图、按钮、chip。 */
    public static final int CARD2 = 0xFF272A2F;
    /** 描边 / 分割线。 */
    public static final int LINE = 0xFF32363C;
    /** 品牌主色。 */
    public static final int PINK = 0xFFFB7299;
    /** 主色弱化底（标签背景）。 */
    public static final int PINK_SOFT = 0x22FB7299;
    /** 次色（音量、循环等辅助信息）。 */
    public static final int BLUE = 0xFF00AEEC;
    /** 次色弱化底。 */
    public static final int BLUE_SOFT = 0x2200AEEC;
    /** 主文字。 */
    public static final int TXT = 0xFFF3F4F6;
    /** 次要文字。 */
    public static final int SUB = 0xFF9AA1A9;
    /** 危险 / 取消。 */
    public static final int RED = 0xFFFF5C5C;
    /** 成功 / 已完成。 */
    public static final int OK = 0xFF3ED598;
    /** 图片上的角标底。 */
    public static final int SCRIM = 0x99000000;
    /** 浮层 / 面板底色。 */
    public static final int SHEET = 0xF21C1E22;

    // ---------------- 间距（设计稿单位，需经 px 缩放） ----------------

    public static final int SP4 = 4;
    public static final int SP8 = 8;
    public static final int SP12 = 12;
    public static final int SP16 = 16;
    public static final int SP20 = 20;
    public static final int SP24 = 24;
    public static final int SP32 = 32;
    /** 页面左右安全边距。 */
    public static final int PAGE = 30;
    /** 触控最小尺寸。 */
    public static final int TOUCH = 48;

    // ---------------- 圆角四级 ----------------

    /** 缩略图、角标。 */
    public static final float R_SMALL = 10f;
    /** 输入框、小控件。 */
    public static final float R_CTRL = 14f;
    /** 卡片、按钮。 */
    public static final float R_CARD = 18f;
    /** 胶囊（传入 >=25 的任意值也会归一到这里）。 */
    public static final float R_PILL = 999f;
    /** 兼容旧调用。 */
    public static final float RADIUS = R_CARD;

    // ---------------- 字号七档 ----------------

    public static final float T_MICRO = 15f;
    public static final float T_CAPTION = 17f;
    public static final float T_BODY = 20f;
    public static final float T_HEAD = 23f;
    public static final float T_SUB = 26f;
    public static final float T_TITLE = 30f;
    public static final float T_DISPLAY = 36f;

    /** 按压动画时长。 */
    public static final int PRESS_IN = 100;
    public static final int PRESS_OUT = 150;

    private static int cachedW = -1;
    private static int cachedH = -1;
    private static float cachedScale = 1f;

    private U() {
    }

    public static int screenW(Context c) {
        return c.getResources().getDisplayMetrics().widthPixels;
    }

    public static int screenH(Context c) {
        return c.getResources().getDisplayMetrics().heightPixels;
    }

    /**
     * 响应式缩放系数：以屏幕短边为基准（方形表盘取宽，高瘦屏幕取宽，宽屏取高），
     * 并夹在 0.75~1.3 之间，避免极小屏文字不可读、极大屏元素过大。
     */
    public static float scale(Context c) {
        int w = screenW(c);
        int h = screenH(c);
        if (w == cachedW && h == cachedH) return cachedScale;
        float s = Math.min(w, h) / 480f;
        if (s < 0.75f) s = 0.75f;
        if (s > 1.3f) s = 1.3f;
        cachedW = w;
        cachedH = h;
        cachedScale = s;
        return s;
    }

    /** 设计稿像素转当前屏幕像素。 */
    public static int px(Context c, float design) {
        return Math.round(design * scale(c));
    }

    public static int dp(Context c, float dp) {
        return Math.round(dp * c.getResources().getDisplayMetrics().density);
    }

    // ---------------- 圆角与背景 ----------------

    /** 把任意圆角值归一到四级圆角，保证全局视觉一致。 */
    public static float normalizeRadius(float r) {
        if (r <= 0f) return 0f;
        if (r >= 25f) return R_PILL;
        if (r >= 16f) return R_CARD;
        if (r >= 11f) return R_CTRL;
        return R_SMALL;
    }

    public static GradientDrawable round(Context c, int color, float radius) {
        return round(c, color, radius, 0, 0);
    }

    public static GradientDrawable round(Context c, int color, float radius,
                                        int strokeColor, float strokeWidth) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        float r = normalizeRadius(radius);
        d.setCornerRadius(px(c, r >= R_PILL ? 999f : r));
        if (strokeWidth > 0) {
            d.setStroke(Math.max(1, px(c, strokeWidth)), strokeColor);
        }
        return d;
    }

    public static GradientDrawable oval(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    /** 1px 分割线。 */
    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        return v;
    }

    // ---------------- 字体 ----------------

    /** 把任意字号吸附到最近的层级：全局只保留七档，避免大小混乱。 */
    private static float snap(float size) {
        if (size <= 0f || size > 40f) return size;
        float[] all = {T_MICRO, T_CAPTION, T_BODY, T_HEAD, T_SUB, T_TITLE, T_DISPLAY};
        float best = T_MICRO;
        float diff = Math.abs(size - T_MICRO);
        for (int i = 1; i < all.length; i++) {
            float d = Math.abs(size - all[i]);
            if (d < diff) {
                diff = d;
                best = all[i];
            }
        }
        return best;
    }

    public static TextView text(Context c, CharSequence s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(c, snap(size)));
        // 统一系统无衬线字体，并微调字距/行距，提升小屏可读性
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setLetterSpacing(0.01f);
        t.setLineSpacing(0, 1.08f);
        return t;
    }

    // ---------------- 组件工厂 ----------------

    /** 卡片容器：一级表面 + 卡片圆角 + 16 内边距。 */
    public static LinearLayout card(Context c, boolean horizontal) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        box.setGravity(horizontal ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        box.setBackground(round(c, CARD, R_CARD));
        int p = px(c, SP16);
        box.setPadding(p, p, p, p);
        return box;
    }

    /** 分组标题。 */
    public static TextView sectionTitle(Context c, CharSequence s) {
        return text(c, s, T_SUB, TXT, true);
    }

    /** 胶囊标签：默认二级表面，激活态使用主色。 */
    public static TextView chip(Context c, CharSequence s, boolean active) {
        TextView t = text(c, s, T_MICRO, active ? TXT : SUB, active);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(active ? oval(c, PINK) : round(c, CARD2, R_PILL));
        t.setClickable(true);
        pressable(t);
        return t;
    }

    /** 主按钮：主色胶囊。 */
    public static TextView primaryButton(Context c, CharSequence s) {
        TextView b = text(c, s, T_BODY, TXT, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setBackground(round(c, PINK, R_PILL));
        b.setClickable(true);
        pressable(b);
        return b;
    }

    /** 次按钮：二级表面胶囊。 */
    public static TextView secondaryButton(Context c, CharSequence s) {
        TextView b = text(c, s, T_BODY, TXT, false);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setBackground(round(c, CARD2, R_PILL));
        b.setClickable(true);
        pressable(b);
        return b;
    }

    /** 图标按钮（返回箭头等），可点区域不小于 48。 */
    public static TextView iconButton(Context c, CharSequence glyph, float size) {
        int box = px(c, TOUCH);
        TextView t = text(c, glyph, size, TXT, false);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(c, 0x00000000, R_PILL));
        t.setClickable(true);
        t.setMinWidth(box);
        t.setMinHeight(box);
        pressable(t);
        return t;
    }

    /** 点击时的轻微缩放反馈（不拦截点击事件）。 */
    public static void pressable(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    view.animate().cancel();
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(PRESS_IN).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(PRESS_OUT).start();
                }
                return false;
            }
        });
    }

    public static void toast(Context c, CharSequence s) {
        try {
            Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    // ---------------- 文本格式化 ----------------

    public static String dur(int sec) {
        if (sec <= 0) return "00:00";
        if (sec >= 3600) {
            return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
        }
        return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }

    public static String hms(long ms) {
        int sec = (int) Math.max(0, ms / 1000);
        return dur(sec);
    }

    public static String views(long n) {
        if (n >= 100000000L) return String.format(Locale.US, "%.1f亿", n / 100000000f);
        if (n >= 10000L) return String.format(Locale.US, "%.1f万", n / 10000f);
        return String.valueOf(n);
    }

    public static String size(long bytes) {
        if (bytes >= 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f);
        if (bytes >= 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024f);
        return bytes + " B";
    }
}
