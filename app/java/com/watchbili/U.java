package com.watchbili;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** 手表端尺寸与样式工具：以 480x480 为设计基准，按实际屏宽等比缩放。 */
public final class U {
    public static final int BG = 0xFF17181A;
    public static final int CARD = 0xFF232427;
    public static final int CARD2 = 0xFF2E2F33;
    public static final int LINE = 0xFF35363B;
    public static final int PINK = 0xFFFB7299;
    public static final int BLUE = 0xFF00AEEC;
    public static final int TXT = 0xFFF1F2F3;
    public static final int SUB = 0xFF9499A0;
    public static final int RED = 0xFFFF5C5C;

    private U() {
    }

    public static int screenW(Context c) {
        return c.getResources().getDisplayMetrics().widthPixels;
    }

    public static int screenH(Context c) {
        return c.getResources().getDisplayMetrics().heightPixels;
    }

    /** 设计稿像素（以 480 宽为基准）转当前屏幕像素。 */
    public static int px(Context c, float design) {
        return Math.round(design * screenW(c) / 480f);
    }

    public static int dp(Context c, float dp) {
        return Math.round(dp * c.getResources().getDisplayMetrics().density);
    }

    /** 统一圆角规格：卡片、按钮、输入框、徽标共用同一半径；传入 >=80 时视为胶囊。 */
    public static final float RADIUS = 22f;

    public static GradientDrawable round(Context c, int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(px(c, radius >= 80f ? radius : RADIUS));
        return d;
    }

    public static GradientDrawable oval(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    public static TextView text(Context c, CharSequence s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(c, size));
        // 统一使用系统无衬线字体，并加少量字距/行距，提升小屏可读性
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setLetterSpacing(0.01f);
        t.setLineSpacing(0, 1.06f);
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
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(130).start();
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
