package com.watchbili;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 轻量弹幕层：只渲染滚动弹幕，按播放进度同步。 */
public class DanmakuView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<Danmaku> data = new ArrayList<>();
    private boolean enabled = true;
    private boolean playing = false;
    private long posMs = 0;
    private long syncAt = 0;
    private float textPx = 30;
    private float laneH = 42;
    private float minTextPx;
    private float maxTextPx;

    public DanmakuView(Context context) {
        this(context, null);
    }

    public DanmakuView(Context context, AttributeSet attrs) {
        super(context, attrs);
        fill.setTextAlign(Paint.Align.LEFT);
        stroke.setTextAlign(Paint.Align.LEFT);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(0xCC000000);
        minTextPx = U.px(context, 20);
        maxTextPx = U.px(context, 34);
        textPx = U.px(context, 30);
        laneH = textPx * 1.36f;
        stroke.setStrokeWidth(Math.max(2f, U.px(context, 2.5f)));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        // 按屏幕短边自适应弹幕字号：小屏不糊、大屏不溢出
        float base = Math.min(w, h) * 0.066f;
        textPx = Math.max(minTextPx, Math.min(maxTextPx, base));
        laneH = textPx * 1.36f;
        stroke.setStrokeWidth(Math.max(2f, textPx * 0.08f));
    }

    public void setData(List<Danmaku> list) {
        data = list == null ? new ArrayList<Danmaku>() : list;
        invalidate();
    }

    public void setDanmakuEnabled(boolean on) {
        enabled = on;
        invalidate();
    }

    public void setPosition(long ms, boolean isPlaying) {
        posMs = Math.max(0, ms);
        syncAt = SystemClock.uptimeMillis();
        playing = isPlaying;
        if (enabled && playing) {
            postInvalidateOnAnimation();
        } else {
            invalidate();
        }
    }

    private long now() {
        return posMs + (playing ? SystemClock.uptimeMillis() - syncAt : 0);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!enabled || data.isEmpty() || getWidth() <= 0) return;

        long t = now();
        long from = t - 9000;
        int left = getPaddingLeft();
        int top = getPaddingTop();
        int w = getWidth() - left - getPaddingRight();
        int h = getHeight() - top - getPaddingBottom();
        if (w <= 0 || h <= 0) return;

        int lanes = Math.max(1, (int) (h * 0.62f / laneH));
        fill.setTextSize(textPx);
        stroke.setTextSize(textPx);

        int lo = 0;
        int hi = data.size();
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (data.get(mid).timeMs < from) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }

        // 每个轨道记录上一条弹幕的右边缘，用于避免重叠
        float[] laneRight = new float[lanes];
        for (int i = 0; i < lanes; i++) laneRight[i] = -Float.MAX_VALUE;

        for (int i = lo; i < data.size(); i++) {
            Danmaku d = data.get(i);
            if (d.timeMs > t) break;
            if (d.text == null || d.text.isEmpty()) continue;
            float tw = fill.measureText(d.text);
            float x = left + w - (t - d.timeMs) * (w + tw) / 9000f;
            if (x > left + w || x + tw < left) continue;
            // 选一条最上方可容纳的轨道；都满了就跳过，保证不遮挡文字
            int lane = -1;
            int start = i % lanes;
            for (int k = 0; k < lanes; k++) {
                int idx = (start + k) % lanes;
                if (laneRight[idx] < x - textPx * 0.4f) {
                    lane = idx;
                    break;
                }
            }
            if (lane < 0) continue;
            laneRight[lane] = x + tw;
            float y = top + laneH * (lane + 0.86f);
            int color = d.color | 0xFF000000;
            fill.setColor(color);
            canvas.drawText(d.text, x, y, stroke);
            canvas.drawText(d.text, x, y, fill);
        }

        if (playing) postInvalidateOnAnimation();
    }
}
