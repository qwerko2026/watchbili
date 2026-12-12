package com.watchbili;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 主界面，官方客户端风格：
 * 底部导航（首页 / 搜索 / 我的）、大卡片信息流、视频详情（相关推荐 + 评论）、
 * 搜索（热词 + 结果）、历史 / 收藏 / 稍后再看、扫码登录。
 */
public class MainActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private static final int K_POPULAR = 0;
    private static final int K_HISTORY = 1;
    private static final int K_FAV = 2;
    private static final int K_SEARCH = 3;
    private static final int K_LATER = 4;
    private static final int K_USER = 5;
    private static final int K_LOCAL = 6;

    private FrameLayout content;
    private LinearLayout topBar;
    private TextView titleTv;
    private TextView backTv;
    private TextView actionTv;

    private LinearLayout bottomNav;
    private TextView tabHome;
    private TextView tabSearch;
    private TextView tabMine;

    private static final int TAB_HOME = 0;
    private static final int TAB_SEARCH = 1;
    private static final int TAB_MINE = 2;

    private int currentTab = TAB_HOME;
    private final ArrayDeque<Nav> stack = new ArrayDeque<>();
    private Handler loginHandler;
    private boolean destroyed = false;

    /** 本地视频页：存储权限申请状态。 */
    private static final int REQ_STORAGE = 101;
    private boolean pendingLocalVideos = false;

    private static final String[] VIDEO_EXT = {
            ".mp4", ".mkv", ".avi", ".mov", ".m4v", ".webm", ".3gp", ".ts", ".flv", ".wmv"
    };


    private SharedPreferences settings;
    private boolean wheelEnabled = true;
    private long lastWheelAt = 0;
    private Vibrator vibrator;
    private long lastHapticAt = 0;
    private final java.util.Random random = new java.util.Random();
    private int lastPopularPage = 1;
    private final java.util.HashSet<String> seenPopular = new java.util.HashSet<>();

    private void loadSeenPopular() {
        String raw = settings.getString("seen_popular", "");
        if (raw == null || raw.isEmpty()) return;
        for (String s : raw.split("\n")) {
            String b = s == null ? "" : s.trim();
            if (!b.isEmpty()) seenPopular.add(b);
        }
    }

    private void persistSeenPopular() {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String s : seenPopular) {
            if (n++ >= 600) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        settings.edit().putString("seen_popular", sb.toString()).apply();
    }

    /** 热门接口按分页返回，刷新时换一页才能拿到新内容。 */
    private int nextPopularPage() {
        int p = 1;
        for (int i = 0; i < 8; i++) {
            p = 1 + random.nextInt(20);
            if (p != lastPopularPage) break;
        }
        lastPopularPage = p;
        return p;
    }

    private static class Nav {
        View view;
        String title;
        Runnable action;

        Nav(View view, String title, Runnable action) {
            this.view = view;
            this.title = title;
            this.action = action;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        hideSystemUi();
        ImageLoader.init(this);
        settings = getSharedPreferences("watchbili_settings", MODE_PRIVATE);
        wheelEnabled = settings.getBoolean("wheel", true);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        loadSeenPopular();
        if (Session.buvid3(this).isEmpty()) {
            Api.spi(this, new Api.DataCb<JSONObject>() {
                @Override
                public void ok(JSONObject data) {
                    Session.saveBuvid(MainActivity.this, data.optString("b_3"), data.optString("b_4"));
                }

                @Override
                public void fail(Exception e) {
                    // 指纹失败不阻塞使用
                }
            });
        }
        buildShell();
        showTab(0);
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    // ---------------- 外壳 / 导航 ----------------

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(U.BG);

        content = new FrameLayout(this);
        root.addView(content, new FrameLayout.LayoutParams(MATCH, MATCH));

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        // 顶栏沿用较大左右边距，避开圆表盘被裁切的四角
        topBar.setPadding(U.px(this, 52), U.px(this, 30), U.px(this, 30), 0);
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF2111214, 0x00111214}));
        topBar.setVisibility(View.GONE);
        topBar.setMinimumHeight(U.px(this, 104));
        root.addView(topBar, new FrameLayout.LayoutParams(MATCH, U.px(this, 104), Gravity.TOP));

        backTv = U.iconButton(this, "‹", 50);
        backTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pop();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(U.px(this, 64), U.px(this, 64));
        topBar.addView(backTv, blp);

        titleTv = U.text(this, "", U.T_SUB, U.TXT, true);
        titleTv.setGravity(Gravity.CENTER_VERTICAL);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, MATCH, 1f);
        tlp.leftMargin = U.px(this, U.SP8);
        topBar.addView(titleTv, tlp);

        actionTv = U.text(this, "", U.T_MICRO, U.PINK, false);
        actionTv.setGravity(Gravity.CENTER);
        actionTv.setMinHeight(U.px(this, U.TOUCH));
        actionTv.setBackground(U.round(this, U.PINK_SOFT, U.R_PILL));
        actionTv.setPadding(U.px(this, U.SP16), U.px(this, U.SP8),
                U.px(this, U.SP16), U.px(this, U.SP8));
        U.pressable(actionTv);
        topBar.addView(actionTv, new LinearLayout.LayoutParams(WRAP, WRAP));

        buildBottomNav();
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(U.px(this, 264), U.px(this, 56),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        navLp.bottomMargin = U.px(this, 38);
        root.addView(bottomNav, navLp);

        setContentView(root);
    }

    private void buildBottomNav() {
        bottomNav = new LinearLayout(this);
        bottomNav.setOrientation(LinearLayout.HORIZONTAL);
        bottomNav.setGravity(Gravity.CENTER_VERTICAL);
        int pad = U.px(this, U.SP4);
        bottomNav.setPadding(pad, pad, pad, pad);
        bottomNav.setBackground(U.round(this, U.CARD, U.R_PILL));

        tabHome = navItem("首页");
        tabSearch = navItem("搜索");
        tabMine = navItem("我的");
        bottomNav.addView(tabHome, new LinearLayout.LayoutParams(0, MATCH, 1f));
        bottomNav.addView(tabSearch, new LinearLayout.LayoutParams(0, MATCH, 1f));
        bottomNav.addView(tabMine, new LinearLayout.LayoutParams(0, MATCH, 1f));

        tabHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTab(TAB_HOME);
            }
        });
        tabSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTab(TAB_SEARCH);
            }
        });
        tabMine.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTab(TAB_MINE);
            }
        });
    }

    private TextView navItem(String label) {
        TextView t = U.text(this, label, U.T_CAPTION, U.SUB, false);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(U.round(this, 0x00000000, U.R_PILL));
        U.pressable(t);
        return t;
    }

    private void updateTabs() {
        TextView[] tabs = {tabHome, tabSearch, tabMine};
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == currentTab;
            tabs[i].setTextColor(on ? U.BG : U.SUB);
            tabs[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            tabs[i].setBackground(U.round(this, on ? U.PINK : 0x00000000, U.R_PILL));
            tabs[i].animate().scaleX(on ? 1f : 0.97f).scaleY(on ? 1f : 0.97f)
                    .setDuration(160).start();
        }
    }

    private void showTab(int tab) {
        currentTab = tab;
        stack.clear();
        View v;
        if (tab == TAB_HOME) {
            // 每次进入推荐页都换一页热门内容，避免永远是同一批视频
            v = buildHomePage(nextPopularPage());
        } else if (tab == TAB_SEARCH) {
            v = buildSearchPage();
        } else {
            v = buildMinePage();
        }
        stack.push(new Nav(v, "", null));
        render();
    }

    private void render() {
        if (stack.isEmpty()) {
            finish();
            return;
        }
        Nav n = stack.peek();
        content.removeAllViews();
        content.addView(n.view, new FrameLayout.LayoutParams(MATCH, MATCH));
        content.animate().cancel();
        content.setAlpha(0f);
        content.setTranslationY(U.px(this, 12));
        content.animate().alpha(1f).translationY(0f).setDuration(190).start();

        boolean pushed = stack.size() > 1;
        topBar.setVisibility(pushed ? View.VISIBLE : View.GONE);
        bottomNav.setVisibility(pushed ? View.GONE : View.VISIBLE);
        updateTabs();

        titleTv.setText(n.title == null ? "" : n.title);
        if (pushed && n.action != null) {
            actionTv.setVisibility(View.VISIBLE);
            actionTv.setText("刷新");
            actionTv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    doFullReload();
                }
            });
        } else {
            actionTv.setVisibility(View.GONE);
        }
    }

    private void push(Nav n) {
        stack.push(n);
        render();
    }

    private void push(View view, String title, Runnable action) {
        push(new Nav(view, title, action));
    }

    private void replaceTop(View view) {
        if (stack.isEmpty()) return;
        stack.peek().view = view;
        render();
    }

    private void pop() {
        if (stack.size() <= 1) {
            finish();
            return;
        }
        stack.pop();
        render();
    }

    @Override
    public void onBackPressed() {
        if (stack.size() > 1) {
            pop();
        } else {
            super.onBackPressed();
        }
    }

    // ---------------- 表冠滚轮 ----------------

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_SCROLL) {
            float v = ev.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (v == 0f) v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (v != 0f) return handleWheel(v);
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        // 表冠在部分手表上映射为方向键，同样按反向处理
        boolean next = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_PAGE_UP;
        boolean prev = code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN;
        // 部分手表把表冠映射成方向键；关闭滚轮时一并拦截
        if ((next || prev) && !wheelEnabled) return true;
        return super.dispatchKeyEvent(event);
    }

    /** 表冠滚轮：按系统列表的方式逐格滚动。 */
    private boolean handleWheel(float amount) {
        // 开关关闭时完全拦截滚轮，避免误触
        if (!wheelEnabled) return true;
        long now = System.currentTimeMillis();
        // 过滤同一格滚轮可能重复上报的事件
        if (now - lastWheelAt < 12) return true;
        lastWheelAt = now;
        // 该手表的表冠方向与标准值相反：负值表示向下滚
        boolean down = amount < 0;

        View root = stack.isEmpty() ? null : stack.peek().view;
        if (root == null) return true;
        View scrollable = findScrollable(root);
        if (scrollable == null) return true;

        // 每格只滚动一小段，速度和系统列表一致，不再做累积加速
        boolean canScroll = scrollable.canScrollVertically(down ? 1 : -1);
        int step = U.px(this, 22) * (down ? 1 : -1);
        if (scrollable instanceof ListView) {
            ((ListView) scrollable).scrollListBy(step);
        } else {
            scrollable.scrollBy(0, step);
        }
        // 只有真正发生滚动时才震动，滚到边缘不再持续震动
        if (canScroll) hapticTick();
        return true;
    }

    /**
     * 表冠每滚过一格触发一次短促震动：慢速滚动轻柔，快速滚动短促有力，
     * 28ms 冷却避免连续震动，形成类似机械滚轮“咔哒”的节奏感。
     */
    private void hapticTick() {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        long now = SystemClock.uptimeMillis();
        long gap = now - lastHapticAt;
        if (gap < 28) return;
        lastHapticAt = now;

        float fast = gap >= 180 ? 0f : (180f - gap) / 140f;
        if (fast > 1f) fast = 1f;
        int ms = Math.round(13f - 5f * fast);        // 慢 13ms，快 8ms
        int amp = Math.round(70f + 110f * fast);     // 慢 70，快 180
        try {
            vibrator.vibrate(VibrationEffect.createOneShot(ms,
                    Math.max(1, Math.min(255, amp))));
        } catch (Exception ignored) {
        }
    }

    private View findScrollable(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof ListView || v instanceof ScrollView) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findScrollable(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /**
     * 全量刷新：清空图片资源缓存 -> 丢弃当前视图树 -> 重新创建全部控件 -> 重新请求数据接口。
     * 不做任何滚动或视口调整。
     */
    private void doFullReload() {
        ImageLoader.clear(this);
        if (stack.isEmpty()) return;

        if (stack.size() == 1) {
            if (currentTab == TAB_HOME) {
                stack.peek().view = buildHomePage(nextPopularPage());
                render();
            } else {
                // 搜索/我的：整页重建，输入框、列表、接口全部重新初始化
                showTab(currentTab);
            }
            U.toast(this, "已全量刷新");
            return;
        }

        Nav n = stack.peek();
        if (n.action != null) {
            n.action.run();
            U.toast(this, "已全量刷新");
        } else {
            U.toast(this, "当前页面暂不支持刷新");
        }
    }

    // ---------------- 播放 ----------------

    private View buildHomePage() {
        return buildHomePage(0);
    }

    private View buildHomePage(int startPage) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(U.BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(U.px(this, U.PAGE), U.px(this, 40),
                U.px(this, U.PAGE), U.px(this, U.SP8));

        TextView logo = U.text(this, "bilibili", U.T_DISPLAY, U.PINK, true);
        logo.setTypeface(Typeface.DEFAULT, Typeface.BOLD_ITALIC);
        header.addView(logo, new LinearLayout.LayoutParams(0, WRAP, 1f));

        TextView refresh = U.text(this, "刷新", U.T_MICRO, U.SUB, false);
        refresh.setGravity(Gravity.CENTER);
        refresh.setBackground(U.round(this, U.CARD, U.R_PILL));
        refresh.setPadding(U.px(this, U.SP16), U.px(this, U.SP8),
                U.px(this, U.SP16), U.px(this, U.SP8));
        U.pressable(refresh);
        header.addView(refresh, new LinearLayout.LayoutParams(WRAP, WRAP));
        page.addView(header, new LinearLayout.LayoutParams(MATCH, WRAP));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(U.px(this, U.PAGE), 0, U.px(this, U.PAGE), U.px(this, U.SP8));
        row.addView(U.sectionTitle(this, "热门"));
        TextView tip = U.text(this, "  全站热门视频", U.T_CAPTION, U.SUB, false);
        row.addView(tip);
        page.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));

        final ListView lv = tabList();
        final TextView footer = newFooter();
        footer.setVisibility(View.GONE);
        lv.addFooterView(footer, null, false);
        final FeedAdapter ad = new FeedAdapter(K_POPULAR, 0, "", true, footer);
        lv.setAdapter(ad);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < ad.items.size()) {
                    PlayQueue.set(ad.items, position);
                    openDetail(ad.items.get(position));
                }
            }
        });
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (ad.hasMore && !ad.loading && total > 0 && first + visible >= total - 2) {
                    ad.load();
                }
            }
        });
        page.addView(lv, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 重建整页视图并重新请求数据，而不是只滚动列表
                doFullReload();
            }
        });
        if (startPage > 0) {
            ad.startAt(startPage);
        } else {
            ad.loadFirst();
        }
        return page;
    }

    // ---------------- 视频详情 ----------------

    private void openDetail(final Video base) {
        LocalHistory.record(this, base);
        push(buildDetail(base), "视频详情", new Runnable() {
            @Override
            public void run() {
                replaceTop(buildDetail(base));
            }
        });
    }

    private View buildDetail(final Video base) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(U.BG);
        sv.setVerticalScrollBarEnabled(false);
        sv.setSmoothScrollingEnabled(true);
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(U.px(this, U.PAGE), U.px(this, 104),
                U.px(this, U.PAGE), U.px(this, U.SP32));
        sv.addView(col, new ScrollView.LayoutParams(MATCH, WRAP));
        loadDetail(col, base);
        return sv;
    }

    private void loadDetail(final LinearLayout col, final Video base) {
        col.removeAllViews();
        TextView loading = U.text(this, "加载中…", 24, U.SUB, false);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(0, U.px(this, 120), 0, 0);
        col.addView(loading, new LinearLayout.LayoutParams(MATCH, WRAP));

        Api.view(this, base.bvid, new Api.DataCb<Video>() {
            @Override
            public void ok(Video d) {
                if (!d.title.isEmpty()) base.title = d.title;
                LocalHistory.record(MainActivity.this, d);
                col.removeAllViews();
                populateDetail(col, d);
            }

            @Override
            public void fail(Exception e) {
                col.removeAllViews();
                TextView err = U.text(MainActivity.this, "加载失败：" + msg(e), 22, U.SUB, false);
                err.setGravity(Gravity.CENTER);
                err.setPadding(0, U.px(MainActivity.this, 120), 0, 0);
                col.addView(err, new LinearLayout.LayoutParams(MATCH, WRAP));

                TextView retry = button("重试", U.PINK, Color.WHITE);
                retry.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        loadDetail(col, base);
                    }
                });
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MATCH, U.px(MainActivity.this, 64));
                rlp.topMargin = U.px(MainActivity.this, 18);
                col.addView(retry, rlp);
            }
        });
    }

    private void populateDetail(final LinearLayout col, final Video d) {
        FrameLayout coverBox = new FrameLayout(this);
        coverBox.setBackground(U.round(this, U.CARD2, U.R_CARD));
        coverBox.setClipToOutline(true);
        U.pressable(coverBox);
        coverBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                play(d);
            }
        });

        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverBox.addView(cover, new FrameLayout.LayoutParams(MATCH, MATCH));
        ImageLoader.load(this, cover, d.cover);

        TextView playIcon = U.text(this, "▶", 40, Color.WHITE, false);
        playIcon.setGravity(Gravity.CENTER);
        playIcon.setBackground(U.oval(this, 0xB3000000));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(U.px(this, 64), U.px(this, 64), Gravity.CENTER);
        coverBox.addView(playIcon, plp);

        TextView dur = U.text(this, U.dur(d.durationSec), U.T_MICRO, Color.WHITE, false);
        dur.setBackground(U.round(this, U.SCRIM, U.R_SMALL));
        dur.setPadding(U.px(this, U.SP8), U.px(this, U.SP4),
                U.px(this, U.SP8), U.px(this, U.SP4));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(WRAP, WRAP,
                Gravity.BOTTOM | Gravity.END);
        dlp.rightMargin = U.px(this, U.SP8);
        dlp.bottomMargin = U.px(this, U.SP8);
        coverBox.addView(dur, dlp);

        col.addView(coverBox, new LinearLayout.LayoutParams(MATCH, U.px(this, 208)));

        TextView title = U.text(this, d.title, U.T_TITLE, U.TXT, true);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        tlp.topMargin = U.px(this, U.SP12);
        col.addView(title, tlp);

        String meta = U.views(d.view) + " 播放 · " + U.views(d.danmaku) + " 弹幕";
        if (d.pubdate > 0) {
            meta += " · " + new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                    .format(new Date(d.pubdate * 1000L));
        }
        TextView stat = U.text(this, meta, U.T_CAPTION, U.SUB, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, WRAP);
        slp.topMargin = U.px(this, U.SP8);
        col.addView(stat, slp);

        LinearLayout upRow = new LinearLayout(this);
        upRow.setOrientation(LinearLayout.HORIZONTAL);
        upRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(MATCH, WRAP);
        ulp.topMargin = U.px(this, U.SP12);
        col.addView(upRow, ulp);

        ImageView face = new ImageView(this);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        face.setBackground(U.oval(this, U.CARD2));
        face.setClipToOutline(true);
        upRow.addView(face, new LinearLayout.LayoutParams(U.px(this, 48), U.px(this, 48)));
        ImageLoader.load(this, face, d.upFace);

        TextView upName = U.text(this, d.up.isEmpty() ? "UP主" : d.up, U.T_BODY, U.TXT, false);
        LinearLayout.LayoutParams unlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        unlp.leftMargin = U.px(this, U.SP12);
        upRow.addView(upName, unlp);

        TextView upMore = U.text(this, "›", 30, U.SUB, false);
        upRow.addView(upMore, new LinearLayout.LayoutParams(WRAP, WRAP));

        upRow.setBackground(U.round(this, U.CARD, U.R_CARD));
        upRow.setPadding(U.px(this, U.SP12), U.px(this, U.SP8),
                U.px(this, U.SP16), U.px(this, U.SP8));
        U.pressable(upRow);
        upRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUser(String.valueOf(d.mid), d.up, d.upFace);
            }
        });

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(MATCH, U.px(this, 60));
        alp.topMargin = U.px(this, U.SP12);
        col.addView(actions, alp);

        TextView playBtn = U.primaryButton(this, "▶ 播放");
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                play(d);
            }
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        p1.rightMargin = U.px(this, U.SP4);
        actions.addView(playBtn, p1);

        final TextView laterBtn = U.secondaryButton(this, "＋ 稍后再看");
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        p2.leftMargin = U.px(this, U.SP4);
        actions.addView(laterBtn, p2);
        laterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!Session.logged(MainActivity.this)) {
                    U.toast(MainActivity.this, "请先登录");
                    return;
                }
                laterBtn.setText("提交中…");
                Api.addWatchLater(MainActivity.this, d.aid, new Api.DataCb<Boolean>() {
                    @Override
                    public void ok(Boolean data) {
                        laterBtn.setText("✓ 已加入稍后再看");
                        laterBtn.setTextColor(U.PINK);
                        laterBtn.setEnabled(false);
                        U.toast(MainActivity.this, "已加入稍后再看");
                    }

                    @Override
                    public void fail(Exception e) {
                        laterBtn.setText("＋ 稍后再看");
                        U.toast(MainActivity.this, "操作失败：" + msg(e));
                    }
                });
            }
        });

        // 分P / 合集列表
        if (d.parts.size() > 1) addPartSection(col, d, false);
        if (d.episodes.size() > 1) addPartSection(col, d, true);

        if (d.desc != null && !d.desc.trim().isEmpty()) {
            TextView desc = U.text(this, d.desc.trim(), U.T_CAPTION, U.SUB, false);
            desc.setMaxLines(4);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(MATCH, WRAP);
            dl.topMargin = U.px(this, U.SP12);
            col.addView(desc, dl);
        }

        // 相关推荐
        TextView relatedTitle = U.sectionTitle(this, "相关推荐");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        rlp.topMargin = U.px(this, U.SP24);
        col.addView(relatedTitle, rlp);

        final LinearLayout relatedBox = new LinearLayout(this);
        relatedBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(MATCH, WRAP);
        rblp.topMargin = U.px(this, U.SP4);
        col.addView(relatedBox, rblp);
        Api.related(this, d.bvid, new Api.ListCb() {
            @Override
            public void ok(List<Video> list, boolean more) {
                relatedBox.removeAllViews();
                int n = Math.min(6, list.size());
                for (int i = 0; i < n; i++) {
                    relatedBox.addView(compactRow(list.get(i)));
                }
                if (list.isEmpty()) {
                    relatedBox.addView(U.text(MainActivity.this, "暂无相关推荐", 20, U.SUB, false));
                }
            }

            @Override
            public void fail(Exception e) {
                relatedBox.removeAllViews();
            }
        });

        // 评论预览
        final TextView commentTitle = U.sectionTitle(this, "评论");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(MATCH, WRAP);
        clp.topMargin = U.px(this, U.SP24);
        col.addView(commentTitle, clp);

        final LinearLayout commentBox = new LinearLayout(this);
        commentBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(commentBox, new LinearLayout.LayoutParams(MATCH, WRAP));

        Api.comments(this, d.aid, 1, new Api.CommentCb() {
            @Override
            public void ok(List<Api.Comment> list, boolean more, int total) {
                commentTitle.setText("评论 · " + U.views(total));
                commentBox.removeAllViews();
                int n = Math.min(3, list.size());
                for (int i = 0; i < n; i++) {
                    commentBox.addView(commentRow(list.get(i)));
                }
                if (list.isEmpty()) {
                    commentBox.addView(U.text(MainActivity.this, "暂无评论", U.T_BODY, U.SUB, false));
                }
                if (!list.isEmpty()) {
                    TextView all = U.secondaryButton(MainActivity.this, "查看全部评论 ›");
                    LinearLayout.LayoutParams allp = new LinearLayout.LayoutParams(MATCH, U.px(MainActivity.this, 56));
                    allp.topMargin = U.px(MainActivity.this, U.SP12);
                    commentBox.addView(all, allp);
                    all.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openComments(d);
                        }
                    });
                }
            }

            @Override
            public void fail(Exception e) {
                commentBox.addView(U.text(MainActivity.this, "评论加载失败", U.T_BODY, U.SUB, false));
            }
        });
    }

    // ---------------- UP主主页 ----------------

    private void openUser(String mid, String name, String face) {
        long id;
        try {
            id = Long.parseLong(mid == null ? "" : mid);
        } catch (Exception e) {
            id = 0;
        }
        if (id <= 0) {
            U.toast(this, "该视频没有可用的UP主信息");
            return;
        }
        final String m = String.valueOf(id);
        final String n = name == null ? "" : name;
        final String f = face == null ? "" : face;
        push(buildUserPage(m, n, f), n.isEmpty() ? "UP主主页" : n, new Runnable() {
            @Override
            public void run() {
                replaceTop(buildUserPage(m, n, f));
            }
        });
    }

    private View buildUserPage(final String mid, final String name, final String face) {
        final ListView lv = pushedList();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(U.px(this, U.PAGE), U.px(this, U.SP8),
                U.px(this, U.PAGE), U.px(this, U.SP12));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));

        FrameLayout avatarBox = new FrameLayout(this);
        avatarBox.setBackground(U.oval(this, U.CARD2));
        avatarBox.setClipToOutline(true);
        ImageView avatar = new ImageView(this);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatarBox.addView(avatar, new FrameLayout.LayoutParams(MATCH, MATCH));
        row.addView(avatarBox, new LinearLayout.LayoutParams(U.px(this, 66), U.px(this, 66)));
        if (face != null && !face.isEmpty()) ImageLoader.load(this, avatar, face);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        ilp.leftMargin = U.px(this, 12);
        row.addView(info, ilp);

        final TextView userName = U.text(this, name.isEmpty() ? "UP主" : name, 25, U.TXT, true);
        userName.setSingleLine(true);
        userName.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(userName, new LinearLayout.LayoutParams(MATCH, WRAP));

        final TextView sign = U.text(this, "加载主页信息…", 18, U.SUB, false);
        sign.setMaxLines(2);
        sign.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, WRAP);
        slp.topMargin = U.px(this, 4);
        info.addView(sign, slp);

        final TextView userMeta = U.text(this, "", 17, U.SUB, false);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        mlp.topMargin = U.px(this, 4);
        info.addView(userMeta, mlp);

        TextView section = U.text(this, "TA 的视频", 23, U.TXT, true);
        LinearLayout.LayoutParams sec = new LinearLayout.LayoutParams(MATCH, WRAP);
        sec.topMargin = U.px(this, 14);
        header.addView(section, sec);

        lv.addHeaderView(header, null, false);

        final TextView footer = newFooter();
        footer.setVisibility(View.GONE);
        lv.addFooterView(footer, null, false);

        final FeedAdapter ad = new FeedAdapter(K_USER, Long.parseLong(mid), "", false, footer);
        lv.setAdapter(ad);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                int p = position - lv.getHeaderViewsCount();
                if (p >= 0 && p < ad.items.size()) {
                    PlayQueue.set(ad.items, p);
                    openDetail(ad.items.get(p));
                }
            }
        });
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (ad.hasMore && !ad.loading && total > 0 && first + visible >= total - 2) {
                    ad.load();
                }
            }
        });
        footer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ad.load();
            }
        });
        ad.loadFirst();

        Api.userCard(this, mid, new Api.DataCb<Api.UserInfo>() {
            @Override
            public void ok(Api.UserInfo u) {
                if (stack.isEmpty() || stack.peek().view != lv) return;
                if (!u.name.isEmpty()) {
                    userName.setText(u.name);
                    titleTv.setText(u.name);
                }
                sign.setText(u.sign == null || u.sign.trim().isEmpty() ? "这个人很神秘，什么都没写" : u.sign);
                userMeta.setText(U.views(u.fans) + " 粉丝"
                        + (u.videos > 0 ? " · " + u.videos + " 个视频" : ""));
                if (u.face != null && !u.face.isEmpty()) {
                    ImageLoader.load(MainActivity.this, avatar, u.face);
                }
            }

            @Override
            public void fail(Exception e) {
                if (stack.isEmpty() || stack.peek().view != lv) return;
                sign.setText("主页信息加载失败，视频列表仍可浏览");
            }
        });
        return lv;
    }

    // ---------------- 分P / 合集列表 ----------------

    private void addPartSection(final LinearLayout col, final Video d, final boolean collection) {
        final ArrayList<Video.Part> list = collection ? d.episodes : d.parts;
        if (list.size() < 2) return;

        String label = collection
                ? ("合集" + (d.seasonTitle.isEmpty() ? "" : " · " + d.seasonTitle)
                + " · 共 " + list.size() + " 集")
                : ("分P · 共 " + list.size() + " P");
        TextView head = U.text(this, label, 23, U.TXT, true);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(MATCH, WRAP);
        hp.topMargin = U.px(this, 20);
        col.addView(head, hp);

        int preview = Math.min(5, list.size());
        for (int i = 0; i < preview; i++) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(MATCH, WRAP);
            rp.topMargin = U.px(this, 6);
            col.addView(partRow(d, list.get(i), collection, i), rp);
        }

        if (list.size() > preview) {
            TextView all = button("查看全部 " + list.size() + (collection ? " 集" : " P") + " ›",
                    U.CARD, U.TXT);
            all.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPartList(d, collection);
                }
            });
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(MATCH, U.px(this, 58));
            ap.topMargin = U.px(this, 8);
            col.addView(all, ap);
        }
    }

    private View partRow(final Video d, final Video.Part p, final boolean collection, int index) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(U.round(this, U.CARD, 14));
        row.setPadding(U.px(this, 12), U.px(this, 8), U.px(this, 12), U.px(this, 8));
        U.pressable(row);

        TextView num = U.text(this, collection ? String.valueOf(index + 1) : String.valueOf(p.page),
                16, U.PINK, true);
        num.setGravity(Gravity.CENTER);
        num.setBackground(U.round(this, U.PINK_SOFT, 9));
        row.addView(num, new LinearLayout.LayoutParams(U.px(this, 40), U.px(this, 40)));

        String name = p.title;
        if (name == null || name.isEmpty()) {
            name = collection ? ("第 " + (index + 1) + " 集") : ("P" + p.page);
        }
        TextView t = U.text(this, name, 19, U.TXT, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tlp.leftMargin = U.px(this, 10);
        row.addView(t, tlp);

        if (p.durationSec > 0) {
            TextView dur = U.text(this, U.dur(p.durationSec), 16, U.SUB, false);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(WRAP, WRAP);
            dlp.leftMargin = U.px(this, 8);
            row.addView(dur, dlp);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playPart(d, p, collection);
            }
        });
        return row;
    }

    private void playPart(final Video d, final Video.Part p, boolean collection) {
        ArrayList<Video.Part> src = collection ? d.episodes : d.parts;
        ArrayList<Video> queue = new ArrayList<>();
        int pos = 0;
        for (int i = 0; i < src.size(); i++) {
            Video.Part x = src.get(i);
            Video v = new Video();
            v.bvid = x.bvid.isEmpty() ? d.bvid : x.bvid;
            v.cid = x.cid;
            v.aid = x.aid;
            v.title = x.title == null || x.title.isEmpty() ? d.title : x.title;
            v.durationSec = x.durationSec;
            v.cover = d.cover;
            queue.add(v);
            if (x == p || (x.bvid.equals(p.bvid) && x.cid == p.cid)) pos = i;
        }
        if (queue.isEmpty()) {
            play(d);
            return;
        }
        PlayQueue.set(queue, pos);
        play(queue.get(pos));
    }

    private void openPartList(final Video d, final boolean collection) {
        push(buildPartListPage(d, collection), collection ? "合集列表" : "分P列表",
                new Runnable() {
                    @Override
                    public void run() {
                        replaceTop(buildPartListPage(d, collection));
                    }
                });
    }

    private ListView buildPartListPage(final Video d, final boolean collection) {
        ArrayList<Video.Part> src = collection ? d.episodes : d.parts;
        ListView lv = pushedList();
        lv.setAdapter(new PartAdapter(d, src, collection));
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Object obj = parent.getItemAtPosition(position);
                if (obj instanceof Video.Part) {
                    playPart(d, (Video.Part) obj, collection);
                }
            }
        });
        return lv;
    }

    private static class PartHolder {
        TextView idx;
        TextView title;
        TextView dur;
    }

    private class PartAdapter extends BaseAdapter {
        final Video parent;
        final ArrayList<Video.Part> data;
        final boolean collection;

        PartAdapter(Video parent, ArrayList<Video.Part> data, boolean collection) {
            this.parent = parent;
            this.data = data;
            this.collection = collection;
        }

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Object getItem(int position) {
            return data.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parentView) {
            PartHolder h;
            if (convertView == null) {
                FrameLayout wrap = new FrameLayout(MainActivity.this);
                wrap.setPadding(U.px(MainActivity.this, 22), U.px(MainActivity.this, 5),
                        U.px(MainActivity.this, 22), U.px(MainActivity.this, 5));

                LinearLayout card = new LinearLayout(MainActivity.this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setBackground(U.round(MainActivity.this, U.CARD, 14));
                card.setPadding(U.px(MainActivity.this, 12), U.px(MainActivity.this, 9),
                        U.px(MainActivity.this, 12), U.px(MainActivity.this, 9));
                wrap.addView(card, new FrameLayout.LayoutParams(MATCH, U.px(MainActivity.this, 64)));

                h = new PartHolder();
                h.idx = U.text(MainActivity.this, "", 16, U.PINK, true);
                h.idx.setGravity(Gravity.CENTER);
                h.idx.setBackground(U.round(MainActivity.this, U.PINK_SOFT, 9));
                card.addView(h.idx, new LinearLayout.LayoutParams(U.px(MainActivity.this, 40),
                        U.px(MainActivity.this, 40)));

                h.title = U.text(MainActivity.this, "", 19, U.TXT, false);
                h.title.setSingleLine(true);
                h.title.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
                tlp.leftMargin = U.px(MainActivity.this, 10);
                card.addView(h.title, tlp);

                h.dur = U.text(MainActivity.this, "", 16, U.SUB, false);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(WRAP, WRAP);
                dlp.leftMargin = U.px(MainActivity.this, 8);
                card.addView(h.dur, dlp);

                wrap.setTag(h);
                convertView = wrap;
            } else {
                h = (PartHolder) convertView.getTag();
            }

            Video.Part p = data.get(position);
            h.idx.setText(collection ? String.valueOf(position + 1) : String.valueOf(p.page));
            String name = p.title;
            if (name == null || name.isEmpty()) {
                name = collection ? ("第 " + (position + 1) + " 集") : ("P" + p.page);
            }
            h.title.setText(name);
            h.dur.setText(p.durationSec > 0 ? U.dur(p.durationSec) : "");
            return convertView;
        }
    }

    private View compactRow(final Video v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(U.round(this, U.CARD, U.R_CARD));
        row.setPadding(U.px(this, U.SP8), U.px(this, U.SP8),
                U.px(this, U.SP12), U.px(this, U.SP8));
        row.setLayoutParams(new LinearLayout.LayoutParams(MATCH, U.px(this, 96)));
        U.pressable(row);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openDetail(v);
            }
        });

        FrameLayout box = new FrameLayout(this);
        box.setBackground(U.round(this, U.CARD2, U.R_SMALL));
        box.setClipToOutline(true);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(cover, new FrameLayout.LayoutParams(MATCH, MATCH));
        ImageLoader.load(this, cover, v.cover);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(U.px(this, 128), U.px(this, 74));
        blp.rightMargin = U.px(this, U.SP12);
        row.addView(box, blp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, WRAP, 1f));

        TextView title = U.text(this, v.title, U.T_BODY, U.TXT, false);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);

        TextView meta = U.text(this, (v.up.isEmpty() ? "UP主" : v.up) + " · "
                + U.views(v.view) + " 播放", U.T_MICRO, U.SUB, false);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        mlp.topMargin = U.px(this, U.SP4);
        texts.addView(meta, mlp);
        return row;
    }

    private View commentRow(Api.Comment cm) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, U.px(this, U.SP8), 0, U.px(this, U.SP8));

        ImageView face = new ImageView(this);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        face.setBackground(U.oval(this, U.CARD2));
        face.setClipToOutline(true);
        row.addView(face, new LinearLayout.LayoutParams(U.px(this, 40), U.px(this, 40)));
        ImageLoader.load(this, face, cm.face);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tlp.leftMargin = U.px(this, U.SP12);
        row.addView(texts, tlp);

        TextView name = U.text(this, cm.user.isEmpty() ? "B 站用户" : cm.user, U.T_MICRO, U.SUB, false);
        texts.addView(name);

        TextView msg = U.text(this, cm.text, U.T_BODY, U.TXT, false);
        msg.setMaxLines(3);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        mlp.topMargin = U.px(this, U.SP4);
        texts.addView(msg, mlp);

        TextView like = U.text(this, "赞 " + U.views(cm.like), U.T_MICRO, U.SUB, false);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(MATCH, WRAP);
        llp.topMargin = U.px(this, U.SP4);
        texts.addView(like, llp);
        return row;
    }

    // ---------------- 评论列表 ----------------

    private ListView buildCommentsPage(final long aid) {
        final ListView lv = pushedList();
        final TextView footer = newFooter();
        footer.setVisibility(View.GONE);
        lv.addFooterView(footer, null, false);
        final CommentAdapter ad = new CommentAdapter(aid, footer);
        lv.setAdapter(ad);
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (ad.hasMore && !ad.loading && total > 0 && first + visible >= total - 2) {
                    ad.load();
                }
            }
        });
        ad.loadFirst();
        return lv;
    }

    private void openComments(final Video v) {
        push(buildCommentsPage(v.aid), "评论", new Runnable() {
            @Override
            public void run() {
                replaceTop(buildCommentsPage(v.aid));
            }
        });
    }

    private class CommentAdapter extends BaseAdapter {
        final long aid;
        final TextView footer;
        final ArrayList<Api.Comment> items = new ArrayList<>();
        int pn = 1;
        int total = 0;
        boolean hasMore = true;
        boolean loading = false;

        CommentAdapter(long aid, TextView footer) {
            this.aid = aid;
            this.footer = footer;
        }

        void loadFirst() {
            items.clear();
            pn = 1;
            hasMore = true;
            loading = false;
            notifyDataSetChanged();
            load();
        }

        void load() {
            if (loading || !hasMore) return;
            loading = true;
            footer.setText("加载中…");
            footer.setVisibility(View.VISIBLE);
            Api.comments(MainActivity.this, aid, pn, new Api.CommentCb() {
                @Override
                public void ok(List<Api.Comment> list, boolean more, int count) {
                    loading = false;
                    total = count;
                    items.addAll(list);
                    hasMore = more && !list.isEmpty();
                    pn++;
                    footer.setVisibility(View.GONE);
                    if (items.isEmpty()) {
                        footer.setText("暂无评论");
                        footer.setVisibility(View.VISIBLE);
                    }
                    notifyDataSetChanged();
                }

                @Override
                public void fail(Exception e) {
                    loading = false;
                    footer.setVisibility(View.GONE);
                    U.toast(MainActivity.this, "评论加载失败：" + msg(e));
                }
            });
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Api.Comment getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            FrameLayout wrap;
            if (convertView == null) {
                wrap = new FrameLayout(MainActivity.this);
                wrap.setPadding(U.px(MainActivity.this, 24), 0, U.px(MainActivity.this, 24), 0);
                wrap.setLayoutParams(new AbsListView.LayoutParams(MATCH, WRAP));
            U.pressable(wrap);
                wrap.setTag(new Object());
                convertView = wrap;
            } else {
                wrap = (FrameLayout) convertView;
            }
            wrap.removeAllViews();
            wrap.addView(commentRow(items.get(position)), new FrameLayout.LayoutParams(MATCH, WRAP));
            return convertView;
        }
    }

    // ---------------- 搜索 ----------------

    private View buildSearchPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(U.BG);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(U.px(this, U.PAGE), U.px(this, 40), U.px(this, U.PAGE), 0);
        titleRow.addView(U.text(this, "搜索", U.T_DISPLAY, U.TXT, true),
                new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView reload = U.text(this, "刷新", U.T_MICRO, U.SUB, false);
        reload.setGravity(Gravity.CENTER);
        reload.setBackground(U.round(this, U.CARD, U.R_PILL));
        reload.setPadding(U.px(this, U.SP16), U.px(this, U.SP8),
                U.px(this, U.SP16), U.px(this, U.SP8));
        U.pressable(reload);
        reload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doFullReload();
            }
        });
        titleRow.addView(reload, new LinearLayout.LayoutParams(WRAP, WRAP));
        page.addView(titleRow, new LinearLayout.LayoutParams(MATCH, WRAP));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(U.px(this, U.PAGE), U.px(this, U.SP12),
                U.px(this, U.PAGE), U.px(this, U.SP8));

        final EditText et = new EditText(this);
        et.setHint("搜索视频");
        et.setHintTextColor(U.SUB);
        et.setTextColor(U.TXT);
        et.setSingleLine(true);
        et.setGravity(Gravity.CENTER_VERTICAL);
        et.setTextSize(TypedValue.COMPLEX_UNIT_PX, U.px(this, U.T_BODY));
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        et.setBackground(U.round(this, U.CARD, U.R_CTRL));
        et.setPadding(U.px(this, U.SP16), 0, U.px(this, U.SP12), 0);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, U.px(this, 60), 1f);
        elp.rightMargin = U.px(this, U.SP8);
        row.addView(et, elp);

        final TextView go = U.primaryButton(this, "搜索");
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(U.px(this, 80), U.px(this, 60));
        row.addView(go, glp);
        page.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));

        final FrameLayout box = new FrameLayout(this);
        page.addView(box, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        final ScrollView hotScroll = new ScrollView(this);
        hotScroll.setVerticalScrollBarEnabled(false);
        final LinearLayout hotCol = new LinearLayout(this);
        hotCol.setOrientation(LinearLayout.VERTICAL);
        hotCol.setPadding(U.px(this, U.PAGE), U.px(this, U.SP12),
                U.px(this, U.PAGE), U.px(this, 128));
        hotScroll.addView(hotCol, new ScrollView.LayoutParams(MATCH, WRAP));
        box.addView(hotScroll, new FrameLayout.LayoutParams(MATCH, MATCH));

        final ListView lv = new ListView(this);
        lv.setBackgroundColor(U.BG);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setSelector(new ColorDrawable(Color.TRANSPARENT));
        lv.setVerticalScrollBarEnabled(false);
        lv.setClipToPadding(false);
        lv.setPadding(0, U.px(this, 10), 0, U.px(this, 130));
        lv.setCacheColorHint(Color.TRANSPARENT);
        final TextView footer = newFooter();
        footer.setVisibility(View.GONE);
        lv.addFooterView(footer, null, false);
        final FeedAdapter ad = new FeedAdapter(K_SEARCH, 0, "", false, footer);
        lv.setAdapter(ad);
        lv.setVisibility(View.GONE);
        box.addView(lv, new FrameLayout.LayoutParams(MATCH, MATCH));

        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < ad.items.size()) {
                    PlayQueue.set(ad.items, position);
                    openDetail(ad.items.get(position));
                }
            }
        });
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (ad.hasMore && !ad.loading && total > 0 && first + visible >= total - 2) {
                    ad.load();
                }
            }
        });

        final Runnable doSearch = new Runnable() {
            @Override
            public void run() {
                String kw = et.getText().toString().trim();
                if (kw.isEmpty()) {
                    U.toast(MainActivity.this, "请输入搜索内容");
                    return;
                }
                hideKeyboard(et);
                hotScroll.setVisibility(View.GONE);
                lv.setVisibility(View.VISIBLE);
                lv.setAlpha(0f);
                lv.animate().alpha(1f).setDuration(180).start();
                addSearchHistory(kw);
                ad.keyword = kw;
                ad.loadFirst();
            }
        };

        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch.run();
            }
        });
        et.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_DONE) {
                    doSearch.run();
                    return true;
                }
                return false;
            }
        });

        fillSearchHistory(hotCol, et, doSearch);
        fillHotWords(hotCol, et, doSearch);
        return page;
    }

    private void fillHotWords(final LinearLayout col, final EditText et, final Runnable doSearch) {
        // 单独建一个容器，异步刷新热词时不会清掉上方的搜索历史
        final LinearLayout hotSection = new LinearLayout(this);
        hotSection.setOrientation(LinearLayout.VERTICAL);
        col.addView(hotSection, new LinearLayout.LayoutParams(MATCH, WRAP));
        renderHotWords(hotSection, et, doSearch,
                new String[]{"猫", "音乐", "原神", "科技", "美食", "舞蹈", "影视", "搞笑"});

        Api.hotWords(this, new Api.DataCb<List<String>>() {
            @Override
            public void ok(List<String> data) {
                if (data.size() < 2) return;
                renderHotWords(hotSection, et, doSearch, data.toArray(new String[0]));
            }

            @Override
            public void fail(Exception e) {
                // 保留默认热词
            }
        });
    }

    private void renderHotWords(LinearLayout section, EditText et,
                                Runnable doSearch, String[] words) {
        section.removeAllViews();
        TextView label = U.text(this, "热门搜索", U.T_MICRO, U.SUB, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.topMargin = U.px(this, U.SP4);
        lp.bottomMargin = U.px(this, U.SP8);
        section.addView(label, lp);
        addHotChips(section, et, doSearch, words);
    }

    private void fillSearchHistory(final LinearLayout col, final EditText et,
                                   final Runnable doSearch) {
        final ArrayList<String> history = loadSearchHistory();
        if (history.isEmpty()) return;

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(MATCH, WRAP);
        hp.topMargin = U.px(this, U.SP4);
        head.addView(U.text(this, "搜索历史", U.T_MICRO, U.SUB, false),
                new LinearLayout.LayoutParams(0, WRAP, 1f));

        TextView clear = U.text(this, "清空", U.T_MICRO, U.SUB, false);
        clear.setPadding(U.px(this, U.SP8), U.px(this, U.SP4),
                U.px(this, U.SP4), U.px(this, U.SP4));
        U.pressable(clear);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearSearchHistory();
                showTab(TAB_SEARCH);
                U.toast(MainActivity.this, "已清空搜索历史");
            }
        });
        head.addView(clear, new LinearLayout.LayoutParams(WRAP, WRAP));
        col.addView(head, hp);

        addHotChips(col, et, doSearch, history.toArray(new String[0]));

        View gap = new View(this);
        col.addView(gap, new LinearLayout.LayoutParams(MATCH, U.px(this, U.SP12)));
    }

    private ArrayList<String> loadSearchHistory() {
        ArrayList<String> out = new ArrayList<>();
        String raw = settings.getString("search_history", "");
        if (raw == null || raw.isEmpty()) return out;
        String[] parts = raw.split("\n");
        for (String p : parts) {
            String s = p == null ? "" : p.trim();
            if (!s.isEmpty() && !out.contains(s)) out.add(s);
        }
        return out;
    }

    private void addSearchHistory(String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) return;
        ArrayList<String> list = loadSearchHistory();
        list.remove(kw);
        list.add(0, kw);
        while (list.size() > 10) {
            list.remove(list.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s.replace('\n', ' '));
        }
        settings.edit().putString("search_history", sb.toString()).apply();
    }

    private void clearSearchHistory() {
        settings.edit().remove("search_history").apply();
    }

    private void addHotChips(LinearLayout col, final EditText et,
                             final Runnable doSearch, String[] words) {
        LinearLayout row = null;
        for (int i = 0; i < words.length; i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MATCH, WRAP);
                rlp.topMargin = U.px(this, U.SP8);
                col.addView(row, rlp);
            }
            final String w = words[i];
            TextView chip = U.text(this, w, U.T_BODY, U.TXT, false);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setBackground(U.round(this, U.CARD, U.R_CTRL));
            U.pressable(chip);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    et.setText(w);
                    et.setSelection(et.getText().length());
                    doSearch.run();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, U.px(this, 52), 1f);
            if (i % 2 == 0) {
                lp.rightMargin = U.px(this, U.SP4);
            } else {
                lp.leftMargin = U.px(this, U.SP4);
            }
            row.addView(chip, lp);
        }
    }

    private void hideKeyboard(View v) {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            im.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    // ---------------- 我的 ----------------

    private View buildMinePage() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(U.BG);
        sv.setVerticalScrollBarEnabled(false);
        sv.setSmoothScrollingEnabled(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(U.px(this, U.PAGE), U.px(this, 40),
                U.px(this, U.PAGE), U.px(this, 132));
        sv.addView(col, new ScrollView.LayoutParams(MATCH, WRAP));

        TextView h = U.text(this, "我的", U.T_DISPLAY, U.TXT, true);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        hlp.bottomMargin = U.px(this, U.SP16);
        col.addView(h, hlp);

        if (Session.logged(this)) {
            LinearLayout user = new LinearLayout(this);
            user.setOrientation(LinearLayout.HORIZONTAL);
            user.setGravity(Gravity.CENTER_VERTICAL);
            user.setBackground(U.round(this, U.CARD, U.R_CARD));
            user.setPadding(U.px(this, U.SP16), U.px(this, U.SP12),
                    U.px(this, U.SP16), U.px(this, U.SP12));
            col.addView(user, new LinearLayout.LayoutParams(MATCH, WRAP));

            FrameLayout avatar = new FrameLayout(this);
            avatar.setBackground(U.oval(this, U.CARD2));
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setClipToOutline(true);
            iv.setBackground(U.oval(this, U.CARD2));
            avatar.addView(iv, new FrameLayout.LayoutParams(MATCH, MATCH));
            String face = Session.face(this);
            String name = Session.uname(this);
            if (face != null && !face.isEmpty()) {
                ImageLoader.load(this, iv, face);
            } else {
                TextView letter = U.text(this, name.isEmpty() ? "B" : name.substring(0, 1),
                        44, U.PINK, true);
                letter.setGravity(Gravity.CENTER);
                avatar.addView(letter, new FrameLayout.LayoutParams(MATCH, MATCH));
            }
            user.addView(avatar, new LinearLayout.LayoutParams(U.px(this, 88), U.px(this, 88)));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            tlp.leftMargin = U.px(this, U.SP12);
            user.addView(texts, tlp);
            TextView uname = U.text(this, name.isEmpty() ? "B 站用户" : name, U.T_SUB, U.TXT, true);
            uname.setSingleLine(true);
            uname.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(uname, new LinearLayout.LayoutParams(MATCH, WRAP));
            TextView uid = U.text(this, "UID " + Session.uid(this), U.T_CAPTION, U.SUB, false);
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(WRAP, WRAP);
            ulp.topMargin = U.px(this, U.SP4);
            texts.addView(uid, ulp);
        } else {
            LinearLayout guest = new LinearLayout(this);
            guest.setOrientation(LinearLayout.VERTICAL);
            guest.setGravity(Gravity.CENTER_HORIZONTAL);
            guest.setBackground(U.round(this, U.CARD, U.R_CARD));
            guest.setPadding(U.px(this, U.SP20), U.px(this, U.SP20),
                    U.px(this, U.SP20), U.px(this, U.SP20));
            col.addView(guest, new LinearLayout.LayoutParams(MATCH, WRAP));
            guest.addView(U.text(this, "未登录", U.T_HEAD, U.TXT, true));
            TextView desc = U.text(this, "登录后可同步历史、收藏与稍后再看", U.T_MICRO, U.SUB, false);
            desc.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(WRAP, WRAP);
            dlp.topMargin = U.px(this, U.SP4);
            dlp.bottomMargin = U.px(this, U.SP12);
            guest.addView(desc, dlp);

            TextView login = U.primaryButton(this, "扫码登录");
            login.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showLogin();
                }
            });
            guest.addView(login, new LinearLayout.LayoutParams(MATCH, U.px(this, 56)));
        }

        LinearLayout content = menuGroup(col, "内容");
        addMenuRow(content, "观看历史", "", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openHistory();
            }
        });
        addMenuRow(content, "稍后再看", "", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWatchLater();
            }
        });
        addMenuRow(content, "我的收藏", "", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFavorites();
            }
        });
        addMenuRow(content, "本地视频", "", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openLocalVideos();
            }
        });

        LinearLayout config = menuGroup(col, "设置");
        addMenuRow(config, "AI 字幕设置", AiConfig.hasKey(this) ? "已配置" : "未配置", false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAiSettings();
                    }
                });
        addMenuRow(config, "滚轮控制", wheelEnabled ? "开" : "关", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wheelEnabled = !wheelEnabled;
                settings.edit().putBoolean("wheel", wheelEnabled).apply();
                U.toast(MainActivity.this, wheelEnabled ? "滚轮控制已开启" : "滚轮控制已关闭");
                showTab(TAB_MINE);
            }
        });
        addMenuRow(config, "全量刷新页面", "", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doFullReload();
            }
        });
        final long cache = ImageLoader.diskSize(this);
        addMenuRow(config, "清除缓存", U.size(cache), true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ImageLoader.clear(MainActivity.this);
                U.toast(MainActivity.this, "缓存已清除");
                showTab(TAB_MINE);
            }
        });
        if (Session.logged(this)) {
            addMenuRow(config, "退出登录", "", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Session.clear(MainActivity.this);
                    U.toast(MainActivity.this, "已退出登录");
                    showTab(TAB_MINE);
                }
            });
        }

        TextView about = U.text(this, "腕上哔哩 v1.9.0 · 仅缓存封面（上限 12 MB）", U.T_MICRO, U.SUB, false);
        about.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp2 = new LinearLayout.LayoutParams(WRAP, WRAP);
        alp2.topMargin = U.px(this, U.SP20);
        col.addView(about, alp2);
        return sv;
    }

    /** 分组标题 + 圆角卡片容器，组内用分割线替代重复卡片。 */
    private LinearLayout menuGroup(LinearLayout parent, String title) {
        TextView t = U.text(this, title, U.T_MICRO, U.SUB, false);
        t.setPadding(U.px(this, U.SP8), 0, 0, U.px(this, U.SP8));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        tlp.topMargin = U.px(this, U.SP20);
        parent.addView(t, tlp);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(U.round(this, U.CARD, U.R_CARD));
        parent.addView(box, new LinearLayout.LayoutParams(MATCH, WRAP));
        return box;
    }

    private void addMenuRow(LinearLayout box, String text, String value, boolean divider,
                            View.OnClickListener l) {
        if (divider) {
            View line = U.divider(this);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(MATCH, Math.max(1, U.px(this, 1)));
            llp.leftMargin = U.px(this, U.SP16);
            llp.rightMargin = U.px(this, U.SP16);
            box.addView(line, llp);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(U.round(this, 0x00000000, U.R_PILL));
        row.setPadding(U.px(this, U.SP16), 0, U.px(this, U.SP16), 0);
        U.pressable(row);
        row.setOnClickListener(l);
        row.addView(U.text(this, text, U.T_HEAD, U.TXT, false),
                new LinearLayout.LayoutParams(0, WRAP, 1f));
        if (value != null && !value.isEmpty()) {
            TextView v = U.text(this, value, U.T_MICRO, U.SUB, false);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(WRAP, WRAP);
            vlp.rightMargin = U.px(this, U.SP4);
            row.addView(v, vlp);
        }
        row.addView(U.text(this, "›", U.T_TITLE, U.SUB, false));
        box.addView(row, new LinearLayout.LayoutParams(MATCH, U.px(this, 68)));
    }

    // ---------------- 历史 / 收藏 / 稍后再看 ----------------

    /** 构建一个全新的视频列表页（新 ListView、新适配器、重新请求接口）。 */
    private ListView buildVideoListPage(final int kind, final long mediaId, final boolean resume) {
        final ListView lv = pushedList();
        final TextView footer = newFooter();
        footer.setVisibility(View.GONE);
        lv.addFooterView(footer, null, false);
        final FeedAdapter ad = new FeedAdapter(kind, mediaId, "", false, footer);
        lv.setAdapter(ad);
        footer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ad.load();
            }
        });
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < ad.items.size()) {
                    PlayQueue.set(ad.items, position);
                    Video v = ad.items.get(position);
                    if (resume && v.cid > 0) {
                        play(v);
                    } else {
                        openDetail(v);
                    }
                }
            }
        });
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (ad.hasMore && !ad.loading && total > 0 && first + visible >= total - 2) {
                    ad.load();
                }
            }
        });
        ad.loadFirst();
        return lv;
    }

    private void openHistory() {
        if (!Session.logged(this)) {
            // 未登录：读取本地观看历史，清除缓存也不会丢失
            push(buildVideoListPage(K_LOCAL, 0, true), "观看历史", new Runnable() {
                @Override
                public void run() {
                    replaceTop(buildVideoListPage(K_LOCAL, 0, true));
                }
            });
            return;
        }
        push(buildVideoListPage(K_HISTORY, 0, true), "观看历史", new Runnable() {
            @Override
            public void run() {
                replaceTop(buildVideoListPage(K_HISTORY, 0, true));
            }
        });
    }

    private void openWatchLater() {
        if (!Session.logged(this)) {
            showLoginPrompt("登录后可同步稍后再看", "去登录");
            return;
        }
        push(buildVideoListPage(K_LATER, 0, false), "稍后再看", new Runnable() {
            @Override
            public void run() {
                replaceTop(buildVideoListPage(K_LATER, 0, false));
            }
        });
    }

    private FrameLayout buildFavoritesPage() {
        final FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(U.BG);
        box.addView(U.text(this, "加载收藏夹…", 24, U.SUB, false),
                new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        Api.favFolders(this, Session.uid(this), new Api.FolderCb() {
            @Override
            public void ok(List<FavFolder> list) {
                if (stack.isEmpty() || stack.peek().view != box) return;
                if (list.isEmpty()) {
                    FrameLayout fb = new FrameLayout(MainActivity.this);
                    fb.setBackgroundColor(U.BG);
                    fb.addView(U.text(MainActivity.this, "还没有收藏夹", 24, U.SUB, false),
                            new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
                    replaceTop(fb);
                    return;
                }
                ListView lv = pushedList();
                final FolderAdapter ad = new FolderAdapter(list);
                lv.setAdapter(ad);
                lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                    @Override
                    public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                        openFavItems(ad.items.get(position));
                    }
                });
                replaceTop(lv);
            }

            @Override
            public void fail(Exception e) {
                if (stack.isEmpty() || stack.peek().view != box) return;
                U.toast(MainActivity.this, "收藏夹加载失败：" + msg(e));
                pop();
            }
        });
        return box;
    }

    private void openFavorites() {
        if (!Session.logged(this)) {
            showLoginPrompt("登录后可同步收藏夹", "去登录");
            return;
        }
        push(buildFavoritesPage(), "我的收藏", new Runnable() {
            @Override
            public void run() {
                replaceTop(buildFavoritesPage());
            }
        });
    }

    private void openFavItems(final FavFolder folder) {
        push(buildVideoListPage(K_FAV, folder.id, false), folder.title, new Runnable() {
            @Override
            public void run() {
                replaceTop(buildVideoListPage(K_FAV, folder.id, false));
            }
        });
    }

    // ---------------- 本地视频 / AI 字幕 ----------------

    private void openLocalVideos() {
        String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            pendingLocalVideos = true;
            requestPermissions(new String[]{perm}, REQ_STORAGE);
            return;
        }
        pushLocalVideos();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            if (pendingLocalVideos) pushLocalVideos();
        } else {
            U.toast(this, "需要存储权限才能读取本地视频");
        }
        pendingLocalVideos = false;
    }

    private void pushLocalVideos() {
        push(buildLocalVideosPage(), "本地视频", new Runnable() {
            @Override
            public void run() {
                replaceTop(buildLocalVideosPage());
            }
        });
    }

    private View buildLocalVideosPage() {
        final FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(U.BG);
        TextView loading = U.text(this, "正在扫描本地视频…", U.T_BODY, U.SUB, false);
        loading.setGravity(Gravity.CENTER);
        box.addView(loading, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        new Thread(new Runnable() {
            @Override
            public void run() {
                final ArrayList<File> files = scanLocalVideos();
                Http.MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || stack.isEmpty() || stack.peek().view != box) return;
                        box.removeAllViews();
                        if (files.isEmpty()) {
                            TextView empty = U.text(MainActivity.this,
                                    "没有找到本地视频\n把视频放到 Movies / Download 目录后重试",
                                    U.T_BODY, U.SUB, false);
                            empty.setGravity(Gravity.CENTER);
                            box.addView(empty, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
                            return;
                        }
                        ListView lv = pushedList();
                        final LocalVideoAdapter ad = new LocalVideoAdapter();
                        ad.items.addAll(files);
                        lv.setAdapter(ad);
                        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                            @Override
                            public void onItemClick(AdapterView<?> parent, View view,
                                                    int position, long id) {
                                if (position < 0 || position >= ad.items.size()) return;
                                File f = ad.items.get(position);
                                Intent it = new Intent(MainActivity.this, LocalVideoActivity.class);
                                it.putExtra("path", f.getAbsolutePath());
                                it.putExtra("name", stripExt(f.getName()));
                                startActivity(it);
                            }
                        });
                        box.addView(lv, new FrameLayout.LayoutParams(MATCH, MATCH));
                    }
                });
            }
        }).start();
        return box;
    }

    /** 先查 MediaStore，再扫描常用目录兜底，覆盖未入库的 MP4/MKV/AVI 等文件。 */
    private ArrayList<File> scanLocalVideos() {
        final ArrayList<File> out = new ArrayList<>();
        final HashSet<String> seen = new HashSet<>();

        Cursor c = null;
        try {
            c = getContentResolver().query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Video.Media.DATA},
                    null, null, MediaStore.Video.Media.DATE_MODIFIED + " DESC");
            if (c != null) {
                int idx = c.getColumnIndex(MediaStore.Video.Media.DATA);
                while (idx >= 0 && c.moveToNext() && out.size() < 200) {
                    String p = c.getString(idx);
                    if (p == null || p.isEmpty()) continue;
                    File f = new File(p);
                    if (!f.isFile()) continue;
                    if (seen.add(f.getAbsolutePath())) out.add(f);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Exception ignored) {
                }
            }
        }

        File root = Environment.getExternalStorageDirectory();
        if (root != null) {
            scanDir(new File(root, "Movies"), out, seen, 0);
            scanDir(new File(root, "Download"), out, seen, 0);
            scanDir(new File(root, "DCIM"), out, seen, 0);
            scanDir(new File(root, "Pictures"), out, seen, 0);
        }

        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long x = b.lastModified();
                long y = a.lastModified();
                return x < y ? -1 : (x > y ? 1 : 0);
            }
        });
        return out;
    }

    private void scanDir(File dir, ArrayList<File> out, HashSet<String> seen, int depth) {
        if (dir == null || depth > 4 || out.size() >= 300) return;
        File[] fs;
        try {
            fs = dir.listFiles();
        } catch (Exception e) {
            return;
        }
        if (fs == null) return;
        for (File f : fs) {
            if (out.size() >= 300) return;
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if ("Android".equals(n)) continue;
                scanDir(f, out, seen, depth + 1);
            } else if (isVideoFile(n)) {
                if (seen.add(f.getAbsolutePath())) out.add(f);
            }
        }
    }

    private static boolean isVideoFile(String name) {
        String lower = name.toLowerCase(Locale.US);
        for (String ext : VIDEO_EXT) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    private static String stripExt(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : (name == null ? "" : name);
    }

    private class LocalVideoAdapter extends BaseAdapter {
        final ArrayList<File> items = new ArrayList<>();

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            File f = items.get(position);
            LinearLayout wrap = new LinearLayout(MainActivity.this);
            wrap.setPadding(U.px(MainActivity.this, U.PAGE), U.px(MainActivity.this, U.SP4),
                    U.px(MainActivity.this, U.PAGE), U.px(MainActivity.this, U.SP4));

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(U.round(MainActivity.this, U.CARD, U.R_CARD));
            row.setPadding(U.px(MainActivity.this, U.SP12), U.px(MainActivity.this, U.SP12),
                    U.px(MainActivity.this, U.SP12), U.px(MainActivity.this, U.SP12));
            U.pressable(row);

            TextView play = U.text(MainActivity.this, "▶", 24, U.PINK, false);
            play.setGravity(Gravity.CENTER);
            play.setBackground(U.round(MainActivity.this, U.PINK_SOFT, U.R_CTRL));
            row.addView(play, new LinearLayout.LayoutParams(U.px(MainActivity.this, 52),
                    U.px(MainActivity.this, 52)));

            LinearLayout texts = new LinearLayout(MainActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            tlp.leftMargin = U.px(MainActivity.this, U.SP12);
            row.addView(texts, tlp);

            TextView name = U.text(MainActivity.this, stripExt(f.getName()), U.T_BODY,
                    U.TXT, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(name, new LinearLayout.LayoutParams(MATCH, WRAP));

            String meta = U.size(f.length()) + " · " + new SimpleDateFormat(
                    "yyyy-MM-dd HH:mm", Locale.US).format(new Date(f.lastModified()));
            TextView sub = U.text(MainActivity.this, meta, U.T_MICRO, U.SUB, false);
            sub.setSingleLine(true);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WRAP, WRAP);
            slp.topMargin = U.px(MainActivity.this, U.SP4);
            texts.addView(sub, slp);

            wrap.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));
            return wrap;
        }
    }

    private void openAiSettings() {
        push(buildAiSettingsPage(), "AI 字幕设置", null);
    }

    private View buildAiSettingsPage() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(U.BG);
        sv.setVerticalScrollBarEnabled(false);
        sv.setSmoothScrollingEnabled(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(U.px(this, U.PAGE), U.px(this, 104),
                U.px(this, U.PAGE), U.px(this, U.SP32));
        sv.addView(col, new ScrollView.LayoutParams(MATCH, WRAP));

        TextView tip = U.text(this, "接入任意 OpenAI 兼容接口，Key 只保存在本机。接口需同时支持语音识别与对话翻译。",
                U.T_MICRO, U.SUB, false);
        LinearLayout tipCard = new LinearLayout(this);
        tipCard.setOrientation(LinearLayout.VERTICAL);
        tipCard.setBackground(U.round(this, U.CARD, U.R_CARD));
        tipCard.setPadding(U.px(this, U.SP16), U.px(this, U.SP12),
                U.px(this, U.SP16), U.px(this, U.SP12));
        tipCard.addView(tip, new LinearLayout.LayoutParams(MATCH, WRAP));
        col.addView(tipCard, new LinearLayout.LayoutParams(MATCH, WRAP));

        col.addView(aiSection("接口"));
        final EditText base = aiField(col, "接口地址",
                AiConfig.baseUrl(this), InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText key = aiField(col, "API Key",
                AiConfig.apiKey(this), InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        col.addView(aiSection("模型"));
        final EditText asr = aiField(col, "语音识别模型",
                AiConfig.asrModel(this), InputType.TYPE_CLASS_TEXT);
        final EditText tr = aiField(col, "翻译模型",
                AiConfig.translateModel(this), InputType.TYPE_CLASS_TEXT);

        final TextView langLabel = U.text(this,
                AiConfig.targetLangName(this), U.T_BODY, U.TXT, false);
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        langRow.setGravity(Gravity.CENTER_VERTICAL);
        langRow.setBackground(U.round(this, U.CARD, U.R_CTRL));
        langRow.setPadding(U.px(this, U.SP16), 0, U.px(this, U.SP16), 0);
        langRow.addView(U.text(this, "目标语言", U.T_BODY, U.SUB, false),
                new LinearLayout.LayoutParams(0, WRAP, 1f));
        langRow.addView(langLabel, new LinearLayout.LayoutParams(WRAP, WRAP));
        TextView langArrow = U.text(this, "›", U.T_TITLE, U.SUB, false);
        LinearLayout.LayoutParams lalp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lalp.leftMargin = U.px(this, U.SP4);
        langRow.addView(langArrow, lalp);
        U.pressable(langRow);
        langRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int i = (AiConfig.langIndex(MainActivity.this) + 1) % AiConfig.LANGS.length;
                AiConfig.setLangIndex(MainActivity.this, i);
                langLabel.setText(AiConfig.targetLangName(MainActivity.this));
            }
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(MATCH, U.px(this, 56));
        llp.topMargin = U.px(this, U.SP8);
        col.addView(langRow, llp);

        TextView save = U.primaryButton(this, "保存设置");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, U.px(this, 58));
        slp.topMargin = U.px(this, U.SP24);
        col.addView(save, slp);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AiConfig.setBaseUrl(MainActivity.this, base.getText().toString());
                AiConfig.setApiKey(MainActivity.this, key.getText().toString());
                AiConfig.setAsrModel(MainActivity.this, asr.getText().toString());
                AiConfig.setTranslateModel(MainActivity.this, tr.getText().toString());
                hideKeyboard(v);
                U.toast(MainActivity.this, "AI 字幕设置已保存");
            }
        });

        TextView clear = U.secondaryButton(this, "清除 API Key");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(MATCH, U.px(this, 52));
        clp.topMargin = U.px(this, U.SP8);
        col.addView(clear, clp);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AiConfig.setApiKey(MainActivity.this, "");
                key.setText("");
                hideKeyboard(v);
                U.toast(MainActivity.this, "已清除 API Key");
            }
        });

        TextView state = U.text(this, "当前状态：" + (AiConfig.hasKey(this) ? "已配置 Key" : "未配置 Key"),
                U.T_MICRO, AiConfig.hasKey(this) ? U.OK : U.SUB, false);
        state.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        stlp.topMargin = U.px(this, U.SP16);
        col.addView(state, stlp);
        return sv;
    }

    private TextView aiSection(String title) {
        TextView t = U.text(this, title, U.T_MICRO, U.SUB, false);
        t.setPadding(U.px(this, U.SP8), 0, 0, 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = U.px(this, U.SP20);
        lp.bottomMargin = U.px(this, U.SP4);
        t.setLayoutParams(lp);
        return t;
    }

    private EditText aiField(LinearLayout col, String label, String value, int inputType) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setHint(label);
        et.setHintTextColor(U.SUB);
        et.setTextColor(U.TXT);
        et.setGravity(Gravity.CENTER_VERTICAL);
        et.setTextSize(TypedValue.COMPLEX_UNIT_PX, U.px(this, U.T_CAPTION));
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setBackground(U.round(this, U.CARD, U.R_CTRL));
        et.setPadding(U.px(this, U.SP16), 0, U.px(this, U.SP16), 0);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(MATCH, U.px(this, 56));
        elp.topMargin = U.px(this, U.SP8);
        col.addView(et, elp);
        return et;
    }

    // ---------------- 播放 ----------------

    private void play(Video v) {
        LocalHistory.record(this, v);
        Video cur = PlayQueue.current();
        if (cur == null || !cur.bvid.equals(v.bvid)) {
            PlayQueue.clear();
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.putExtra("bvid", v.bvid);
        i.putExtra("cid", v.cid);
        i.putExtra("title", v.title);
        i.putExtra("startMs", v.progressMs);
        startActivity(i);
    }

    // ---------------- 列表适配器 ----------------

    private ListView tabList() {
        ListView lv = newListView();
        lv.setPadding(0, U.px(this, U.SP4), 0, U.px(this, 128));
        return lv;
    }

    private ListView pushedList() {
        ListView lv = newListView();
        lv.setPadding(0, U.px(this, 104), 0, U.px(this, U.SP24));
        return lv;
    }

    private ListView newListView() {
        ListView lv = new ListView(this);
        lv.setBackgroundColor(U.BG);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setSelector(new ColorDrawable(Color.TRANSPARENT));
        lv.setVerticalScrollBarEnabled(false);
        lv.setClipToPadding(false);
        lv.setCacheColorHint(Color.TRANSPARENT);
        lv.setSmoothScrollbarEnabled(true);
        lv.setScrollingCacheEnabled(true);
        lv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        return lv;
    }

    private TextView newFooter() {
        TextView t = U.text(this, "加载中…", U.T_BODY, U.SUB, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, U.px(this, U.SP16), 0, U.px(this, U.SP16));
        return t;
    }

    private class FeedAdapter extends BaseAdapter {
        final int kind;
        final long mediaId;
        final boolean large;
        final TextView footer;
        String keyword;
        final ArrayList<Video> items = new ArrayList<>();
        int pn = 1;
        int gen = 0;
        boolean hasMore = true;
        boolean loading = false;
        long kid = 0;
        long viewAt = 0;
        String business = "";
        int skipRetries = 0;

        FeedAdapter(int kind, long mediaId, String keyword, boolean large, TextView footer) {
            this.kind = kind;
            this.mediaId = mediaId;
            this.keyword = keyword;
            this.large = large;
            this.footer = footer;
        }

        void loadFirst() {
            startAt(1);
        }

        /** 手动刷新：热门流换一页，其它列表重新从第一页加载。 */
        void refresh() {
            if (kind == K_USER) Api.evictUserVideos();
            startAt(kind == K_POPULAR ? nextPopularPage() : 1);
        }

        void startAt(int startPn) {
            gen++;
            items.clear();
            pn = startPn;
            hasMore = true;
            loading = false;
            kid = 0;
            viewAt = 0;
            business = "";
            skipRetries = 0;
            notifyDataSetChanged();
            load();
        }

        void load() {
            if (loading || !hasMore) return;
            if (kind == K_SEARCH && (keyword == null || keyword.isEmpty())) return;
            loading = true;
            final int myGen = gen;
            footer.setText("加载中…");
            footer.setVisibility(View.VISIBLE);
            Api.ListCb cb = new Api.ListCb() {
                @Override
                public void ok(List<Video> list, boolean more) {
                    if (myGen != gen) return;
                    loading = false;
                    footer.setVisibility(View.GONE);
                    if (kind == K_POPULAR) {
                        // 记录已展示的稿件，刷新/翻页时过滤，保证每次都有新内容
                        ArrayList<Video> fresh = new ArrayList<>();
                        List<Video> raw = list;
                        synchronized (seenPopular) {
                            for (Video v : list) {
                                if (v == null || v.bvid == null || v.bvid.isEmpty()) continue;
                                if (seenPopular.add(v.bvid)) fresh.add(v);
                            }
                            if (seenPopular.size() > 1200) seenPopular.clear();
                        }
                        persistSeenPopular();
                        if (fresh.isEmpty() && more && skipRetries < 4) {
                            skipRetries++;
                            pn++;
                            loading = false;
                            load();
                            return;
                        }
                        // 所有内容都看过时允许重复，避免页面空白
                        list = fresh.isEmpty() ? raw : fresh;
                    }
                    skipRetries = 0;
                    if (!list.isEmpty()) {
                        items.addAll(list);
                        if (kind == K_HISTORY) {
                            Video last = list.get(list.size() - 1);
                            kid = last.kid;
                            viewAt = last.viewAt;
                            business = last.business;
                        }
                        pn++;
                    }
                    hasMore = more && !list.isEmpty();
                    if (items.isEmpty()) {
                        footer.setText(kind == K_SEARCH
                                ? "未找到「" + (keyword == null ? "" : keyword) + "」相关视频"
                                : kind == K_LOCAL ? "还没有观看记录" : "暂无内容");
                        footer.setVisibility(View.VISIBLE);
                    }
                    notifyDataSetChanged();
                }

                @Override
                public void fail(Exception e) {
                    if (myGen != gen) return;
                    loading = false;
                    footer.setVisibility(View.GONE);
                    U.toast(MainActivity.this, "加载失败：" + msg(e));
                    if (items.isEmpty()) {
                        footer.setText("加载失败，点按重试");
                        footer.setVisibility(View.VISIBLE);
                    }
                }
            };
            if (kind == K_LOCAL) {
                cb.ok(LocalHistory.list(MainActivity.this), false);
            } else if (kind == K_HISTORY) {
                Api.history(MainActivity.this, kid, viewAt, business, cb);
            } else if (kind == K_FAV) {
                Api.favItems(MainActivity.this, mediaId, pn, cb);
            } else if (kind == K_SEARCH) {
                Api.search(MainActivity.this, keyword, pn, cb);
            } else if (kind == K_LATER) {
                Api.watchLater(MainActivity.this, cb);
            } else if (kind == K_USER) {
                Api.userVideos(MainActivity.this, String.valueOf(mediaId), pn, cb);
            } else {
                Api.popular(MainActivity.this, pn, cb);
            }
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Video getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            if (convertView == null) {
                convertView = large ? buildLargeCell() : buildCompactCell();
                h = (Holder) convertView.getTag();
            } else {
                h = (Holder) convertView.getTag();
            }
            Video v = items.get(position);
            h.title.setText(v.title);
            h.meta.setText(metaText(v));
            ImageLoader.load(MainActivity.this, h.cover, v.cover);
            if (h.dur != null) h.dur.setText(U.dur(v.durationSec));
            return convertView;
        }

        private View buildLargeCell() {
            FrameLayout wrap = new FrameLayout(MainActivity.this);
            wrap.setPadding(U.px(MainActivity.this, U.PAGE), U.px(MainActivity.this, U.SP8),
                    U.px(MainActivity.this, U.PAGE), U.px(MainActivity.this, U.SP8));
            wrap.setLayoutParams(new AbsListView.LayoutParams(MATCH, WRAP));
            U.pressable(wrap);

            LinearLayout card = new LinearLayout(MainActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(U.round(MainActivity.this, U.CARD, U.R_CARD));
            card.setPadding(U.px(MainActivity.this, U.SP12), U.px(MainActivity.this, U.SP12),
                    U.px(MainActivity.this, U.SP12), U.px(MainActivity.this, U.SP12));
            wrap.addView(card, new FrameLayout.LayoutParams(MATCH, WRAP));

            FrameLayout box = new FrameLayout(MainActivity.this);
            box.setBackground(U.round(MainActivity.this, U.CARD2, U.R_CTRL));
            box.setClipToOutline(true);
            ImageView cover = new ImageView(MainActivity.this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(cover, new FrameLayout.LayoutParams(MATCH, MATCH));
            TextView dur = U.text(MainActivity.this, "", U.T_MICRO, Color.WHITE, false);
            dur.setBackground(U.round(MainActivity.this, U.SCRIM, U.R_SMALL));
            dur.setPadding(U.px(MainActivity.this, U.SP8), U.px(MainActivity.this, U.SP4),
                    U.px(MainActivity.this, U.SP8), U.px(MainActivity.this, U.SP4));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(WRAP, WRAP,
                    Gravity.BOTTOM | Gravity.END);
            dlp.rightMargin = U.px(MainActivity.this, U.SP8);
            dlp.bottomMargin = U.px(MainActivity.this, U.SP8);
            box.addView(dur, dlp);
            card.addView(box, new LinearLayout.LayoutParams(MATCH, U.px(MainActivity.this, 172)));

            TextView title = U.text(MainActivity.this, "", U.T_HEAD, U.TXT, false);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
            tlp.topMargin = U.px(MainActivity.this, U.SP12);
            card.addView(title, tlp);

            TextView meta = U.text(MainActivity.this, "", U.T_CAPTION, U.SUB, false);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MATCH, WRAP);
            mlp.topMargin = U.px(MainActivity.this, U.SP4);
            card.addView(meta, mlp);

            Holder h = new Holder();
            h.cover = cover;
            h.title = title;
            h.meta = meta;
            h.dur = dur;
            wrap.setTag(h);
            return wrap;
        }

        private View buildCompactCell() {
            FrameLayout wrap = new FrameLayout(MainActivity.this);
            wrap.setPadding(U.px(MainActivity.this, U.PAGE), U.px(MainActivity.this, U.SP4),
                    U.px(MainActivity.this, U.PAGE), U.px(MainActivity.this, U.SP4));
            wrap.setLayoutParams(new AbsListView.LayoutParams(MATCH, WRAP));
            U.pressable(wrap);

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(U.round(MainActivity.this, U.CARD, U.R_CARD));
            row.setPadding(U.px(MainActivity.this, U.SP8), U.px(MainActivity.this, U.SP8),
                    U.px(MainActivity.this, U.SP12), U.px(MainActivity.this, U.SP8));
            wrap.addView(row, new FrameLayout.LayoutParams(MATCH, WRAP));

            FrameLayout box = new FrameLayout(MainActivity.this);
            box.setBackground(U.round(MainActivity.this, U.CARD2, U.R_SMALL));
            box.setClipToOutline(true);
            ImageView cover = new ImageView(MainActivity.this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(cover, new FrameLayout.LayoutParams(MATCH, MATCH));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    U.px(MainActivity.this, 128), U.px(MainActivity.this, 74));
            blp.rightMargin = U.px(MainActivity.this, U.SP12);
            row.addView(box, blp);

            LinearLayout texts = new LinearLayout(MainActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            row.addView(texts, new LinearLayout.LayoutParams(0, WRAP, 1f));

            TextView title = U.text(MainActivity.this, "", U.T_BODY, U.TXT, false);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);

            TextView meta = U.text(MainActivity.this, "", U.T_MICRO, U.SUB, false);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MATCH, WRAP);
            mlp.topMargin = U.px(MainActivity.this, U.SP4);
            texts.addView(meta, mlp);

            Holder h = new Holder();
            h.cover = cover;
            h.title = title;
            h.meta = meta;
            wrap.setTag(h);
            return wrap;
        }

        private String metaText(Video v) {
            String up = v.up == null || v.up.isEmpty() ? "UP主" : v.up;
            if (kind == K_HISTORY || kind == K_LOCAL) {
                return up + " · 已看 " + U.hms(v.progressMs) + " / " + U.dur(v.durationSec);
            }
            if (kind == K_SEARCH) {
                return up + " · " + U.views(v.view) + "播放";
            }
            if (kind == K_USER) {
                String when = v.pubdate > 0
                        ? new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                        .format(new Date(v.pubdate * 1000L))
                        : up;
                return when + " · " + U.views(v.view) + "播放";
            }
            return up + " · " + U.dur(v.durationSec) + " · " + U.views(v.view) + "播放";
        }
    }

    private static class Holder {
        ImageView cover;
        TextView title;
        TextView meta;
        TextView dur;
    }

    private class FolderAdapter extends BaseAdapter {
        final List<FavFolder> items;

        FolderAdapter(List<FavFolder> items) {
            this.items = items;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public FavFolder getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            FrameLayout wrap;
            if (convertView == null) {
                wrap = new FrameLayout(MainActivity.this);
                wrap.setPadding(U.px(MainActivity.this, 22), U.px(MainActivity.this, 5),
                        U.px(MainActivity.this, 22), U.px(MainActivity.this, 5));
                wrap.setLayoutParams(new AbsListView.LayoutParams(MATCH, WRAP));
            U.pressable(wrap);

                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(U.round(MainActivity.this, U.CARD, 16));
                row.setPadding(U.px(MainActivity.this, 22), 0, U.px(MainActivity.this, 18), 0);
                wrap.addView(row, new FrameLayout.LayoutParams(MATCH, U.px(MainActivity.this, 82)));

                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                row.addView(texts, new LinearLayout.LayoutParams(0, WRAP, 1f));
                texts.addView(U.text(MainActivity.this, "", 23, U.TXT, false));
                TextView sub = U.text(MainActivity.this, "", 17, U.SUB, false);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WRAP, WRAP);
                slp.topMargin = U.px(MainActivity.this, 6);
                texts.addView(sub, slp);

                row.addView(U.text(MainActivity.this, "›", 32, U.SUB, false));
                convertView = wrap;
            } else {
                wrap = (FrameLayout) convertView;
            }
            FavFolder f = items.get(position);
            LinearLayout row = (LinearLayout) wrap.getChildAt(0);
            LinearLayout texts = (LinearLayout) row.getChildAt(0);
            ((TextView) texts.getChildAt(0)).setText(f.title);
            ((TextView) texts.getChildAt(1)).setText(f.count + " 个视频");
            return convertView;
        }
    }

    // ---------------- 登录 ----------------

    private TextView button(String text, int bg, int fg) {
        TextView b = U.text(this, text, U.T_BODY, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setBackground(U.round(this, bg, U.R_PILL));
        b.setClickable(true);
        U.pressable(b);
        return b;
    }

    private void showLoginPrompt(String desc, String btn) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(U.px(this, 56), U.px(this, 120),
                U.px(this, 56), U.px(this, U.SP32));
        col.setBackgroundColor(U.BG);

        TextView d = U.text(this, desc, U.T_SUB, U.TXT, false);
        d.setGravity(Gravity.CENTER);
        col.addView(d);

        TextView b = U.primaryButton(this, btn);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLogin();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(MATCH, U.px(this, 60));
        blp.topMargin = U.px(this, U.SP24);
        col.addView(b, blp);

        push(col, "提示", null);
    }

    private void showLogin() {
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(U.px(this, U.PAGE), U.px(this, 104),
                U.px(this, U.PAGE), U.px(this, U.SP16));
        col.setBackgroundColor(U.BG);

        final ImageView qr = new ImageView(this);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qr.setBackground(U.round(this, Color.WHITE, U.R_CARD));
        int pad = U.px(this, U.SP12);
        qr.setPadding(pad, pad, pad, pad);
        col.addView(qr, new LinearLayout.LayoutParams(U.px(this, 240), U.px(this, 240)));

        final TextView status = U.text(this, "二维码加载中…", U.T_BODY, U.TXT, false);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, WRAP);
        slp.topMargin = U.px(this, U.SP8);
        col.addView(status, slp);

        final TextView refresh = U.secondaryButton(this, "刷新二维码");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(WRAP, U.px(this, 52));
        rlp.topMargin = U.px(this, U.SP8);
        refresh.setPadding(U.px(this, U.SP32), 0, U.px(this, U.SP32), 0);
        refresh.setVisibility(View.GONE);
        col.addView(refresh, rlp);

        push(col, "扫码登录", new Runnable() {
            @Override
            public void run() {
                pop();
                showLogin();
            }
        });

        final boolean[] active = {true};
        final String[] key = {""};
        loginHandler = new Handler(Looper.getMainLooper());
        final Handler handler = loginHandler;

        final Runnable poll = new Runnable() {
            @Override
            public void run() {
                if (destroyed || !active[0] || stack.isEmpty() || stack.peek().view != col) {
                    active[0] = false;
                    return;
                }
                if (key[0].isEmpty()) {
                    handler.postDelayed(this, 1000);
                    return;
                }
                Api.qrPoll(MainActivity.this, key[0], new Api.DataCb<Api.QrState>() {
                    @Override
                    public void ok(Api.QrState s) {
                        if (destroyed || !active[0]) return;
                        if (s.success) {
                            active[0] = false;
                            Session.saveCookies(MainActivity.this, s.sessdata, s.biliJct, s.uid);
                            U.toast(MainActivity.this, "登录成功");
                            syncUserAndGo();
                        } else if (s.code == 86090) {
                            status.setText("已扫码，请在手机上确认");
                        } else if (s.code == 86038) {
                            status.setText("二维码已失效，请刷新");
                            refresh.setVisibility(View.VISIBLE);
                            active[0] = false;
                        } else {
                            status.setText("等待扫码…");
                        }
                    }

                    @Override
                    public void fail(Exception e) {
                        if (active[0]) status.setText("网络异常，正在重试…");
                    }
                });
                handler.postDelayed(this, 1600);
            }
        };

        final Runnable[] genRef = new Runnable[1];
        Runnable gen = new Runnable() {
            @Override
            public void run() {
                if (!active[0]) return;
                status.setText("二维码加载中…");
                refresh.setVisibility(View.GONE);
                Api.qrGenerate(MainActivity.this, new Api.DataCb<Api.Qr>() {
                    @Override
                    public void ok(Api.Qr q) {
                        key[0] = q.key;
                        Bitmap bmp = makeQr(q.url);
                        if (bmp != null) qr.setImageBitmap(bmp);
                        if (active[0] && (stack.isEmpty() || stack.peek().view != col)) {
                            active[0] = false;
                        }
                        status.setText("请使用哔哩哔哩 App 扫码");
                        handler.postDelayed(poll, 1200);
                    }

                    @Override
                    public void fail(Exception e) {
                        status.setText("二维码获取失败：" + msg(e));
                        refresh.setVisibility(View.VISIBLE);
                    }
                });
            }
        };
        genRef[0] = gen;

        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                active[0] = true;
                key[0] = "";
                refresh.setVisibility(View.GONE);
                genRef[0].run();
            }
        });

        gen.run();
    }

    private void syncUserAndGo() {
        Api.nav(this, new Api.DataCb<JSONObject>() {
            @Override
            public void ok(JSONObject data) {
                Session.saveUser(MainActivity.this, data.optString("uname"),
                        data.optString("face"), data.optString("mid"));
                showTab(TAB_MINE);
            }

            @Override
            public void fail(Exception e) {
                showTab(TAB_MINE);
            }
        });
    }

    private Bitmap makeQr(String text) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.MARGIN, 1);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 720, 720, hints);
            int w = m.getWidth();
            int h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    px[y * w + x] = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(px, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    private String msg(Exception e) {
        if (e == null) return "未知错误";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 退到后台时顺手清理一次封面缓存，避免长期使用后占用膨胀
        ImageLoader.trimAsync();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (loginHandler != null) {
            loginHandler.removeCallbacksAndMessages(null);
            loginHandler = null;
        }
        super.onDestroy();
    }
}
