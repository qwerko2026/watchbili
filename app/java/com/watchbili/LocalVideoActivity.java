package com.watchbili;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.List;

/**
 * 本地视频播放页：MediaPlayer 播放 + 底部单行字幕层。
 * 字幕可由 AI 接口生成（提取音轨 -> 识别 -> 翻译），生成结果按视频与目标语言缓存为 SRT；
 * 播放时每 60ms 刷新一次当前字幕，配合二分查找保证音画同步在 100ms 内。
 */
public class LocalVideoActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private String path = "";
    private String name = "";

    private FrameLayout root;
    private FrameLayout videoBox;
    private SurfaceView surface;
    private FrameLayout controls;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout stylePanel;
    private TextView titleTv;
    private TextView playBtn;
    private TextView timeTv;
    private TextView statusTv;
    private TextView subtitleTv;
    private TextView chipAi;
    private TextView chipGen;
    private TextView chipStyle;
    private TextView styleFont;
    private TextView styleColor;
    private TextView styleOffset;
    private SeekBar seek;

    private MediaPlayer mp;
    private boolean prepared = false;
    private boolean controlsShown = true;
    private boolean userSeeking = false;
    private boolean subtitleOn = true;
    private boolean generating = false;
    private boolean destroyed = false;
    private boolean releasedBg = false;
    private boolean resumeAfterBg = false;
    private boolean autoPlay = true;
    private int savedPos = 0;
    private int vw = 0;
    private int vh = 0;
    private int tick = 0;
    private String lastShown = null;

    private Subtitle subtitle;
    private Thread worker;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable hideControls = new Runnable() {
        @Override
        public void run() {
            if (mp != null && mp.isPlaying()) showControls(false);
        }
    };

    private final Runnable hideStatus = new Runnable() {
        @Override
        public void run() {
            if (statusTv != null) statusTv.setVisibility(View.GONE);
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateSubtitle();
            if (++tick % 4 == 0) updateProgress();
            ui.postDelayed(this, 60);
        }
    };

    private final GenProgress genProgress = new GenProgress();

    /** 音频提取与 AI 生成共用同一个进度回调。 */
    private class GenProgress implements AudioExtractor.Progress, AiSubtitle.Progress {
        @Override
        public void onProgress(final int percent, final String stage) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || !generating) return;
                    statusTv.setVisibility(View.VISIBLE);
                    statusTv.setText(stage + " " + Math.max(0, Math.min(100, percent)) + "%");
                }
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();

        path = getIntent().getStringExtra("path");
        name = getIntent().getStringExtra("name");
        if (path == null) path = "";
        if (name == null || name.isEmpty()) name = new File(path).getName();

        buildUi();
        loadCachedSubtitle();
        startPlayback(0, true);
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

    // ---------------- 界面 ----------------

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (stylePanel.getVisibility() == View.VISIBLE) {
                    stylePanel.setVisibility(View.GONE);
                    return;
                }
                showControls(!controlsShown);
            }
        });

        videoBox = new FrameLayout(this);
        root.addView(videoBox, new FrameLayout.LayoutParams(MATCH, MATCH));

        surface = new SurfaceView(this);
        videoBox.addView(surface, new FrameLayout.LayoutParams(MATCH, MATCH));
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                if (mp != null) {
                    try {
                        mp.setSurface(holder.getSurface());
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (mp != null) {
                    try {
                        mp.setSurface(null);
                    } catch (Exception ignored) {
                    }
                }
            }
        });

        // 单行字幕层：位于播放区域底部，位置/字号/颜色可调
        subtitleTv = U.text(this, "", AiConfig.fontSize(this), AiConfig.color(this), true);
        subtitleTv.setSingleLine(true);
        subtitleTv.setEllipsize(TextUtils.TruncateAt.END);
        subtitleTv.setGravity(Gravity.CENTER);
        subtitleTv.setPadding(U.px(this, 12), U.px(this, 2), U.px(this, 12), U.px(this, 2));
        subtitleTv.setShadowLayer(U.px(this, 4), 0, U.px(this, 1), 0xE6000000);
        subtitleTv.setVisibility(View.GONE);
        root.addView(subtitleTv, subtitleLp());
        applyStyle();

        controls = new FrameLayout(this);
        controls.setClickable(true);
        controls.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showControls(!controlsShown);
            }
        });
        root.addView(controls, new FrameLayout.LayoutParams(MATCH, MATCH));

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(U.px(this, 52), U.px(this, 30), U.px(this, 30), 0);
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE6000000, 0x00000000}));
        controls.addView(topBar,
                new FrameLayout.LayoutParams(MATCH, U.px(this, 104), Gravity.TOP));

        TextView back = U.iconButton(this, "‹", 50);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(back, new LinearLayout.LayoutParams(U.px(this, 64), U.px(this, 64)));

        titleTv = U.text(this, name, U.T_BODY, Color.WHITE, false);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tlp.leftMargin = U.px(this, U.SP8);
        topBar.addView(titleTv, tlp);

        playBtn = U.text(this, "暂停", U.T_BODY, Color.WHITE, true);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setBackground(U.oval(this, 0xE6FB7299));
        U.pressable(playBtn);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        controls.addView(playBtn, new FrameLayout.LayoutParams(U.px(this, 92), U.px(this, 92), Gravity.CENTER));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomBar.setPadding(U.px(this, 46), U.px(this, U.SP12), U.px(this, 46), U.px(this, 38));
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xE6000000, 0x00000000}));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM);
        controls.addView(bottomBar, blp);

        timeTv = U.text(this, "00:00 / 00:00", U.T_CAPTION, U.SUB, false);
        timeTv.setGravity(Gravity.CENTER);
        bottomBar.addView(timeTv);

        seek = new SeekBar(this);
        seek.setMax(1);
        seek.setPadding(0, 0, 0, 0);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(U.PINK));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(U.PINK));
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(U.LINE));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, U.px(this, 34));
        bottomBar.addView(seek, slp);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(MATCH, U.px(this, 48));
        clp.topMargin = U.px(this, U.SP4);
        bottomBar.addView(chips, clp);

        chipAi = chip(subtitleOn ? "AI字幕开" : "AI字幕关");
        chipGen = chip("生成");
        chipStyle = chip("样式");
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c1.rightMargin = U.px(this, 4);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c2.leftMargin = U.px(this, 4);
        c2.rightMargin = U.px(this, 4);
        LinearLayout.LayoutParams c3 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c3.leftMargin = U.px(this, 4);
        chips.addView(chipAi, c1);
        chips.addView(chipGen, c2);
        chips.addView(chipStyle, c3);

        statusTv = U.text(this, "", U.T_MICRO, Color.WHITE, false);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(U.px(this, U.SP16), U.px(this, U.SP8),
                U.px(this, U.SP16), U.px(this, U.SP8));
        statusTv.setBackground(U.round(this, 0xCC000000, U.R_CTRL));
        statusTv.setVisibility(View.GONE);
        FrameLayout.LayoutParams stlp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER);
        stlp.topMargin = U.px(this, 140);
        root.addView(statusTv, stlp);

        buildStylePanel();
        setContentView(root);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && prepared && mp != null) {
                    timeTv.setText(U.hms(progress) + " / " + U.hms(mp.getDuration()));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                userSeeking = true;
                ui.removeCallbacks(hideControls);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userSeeking = false;
                if (prepared && mp != null) {
                    try {
                        mp.seekTo(seekBar.getProgress());
                    } catch (Exception ignored) {
                    }
                    updateSubtitle();
                }
                showControls(true);
            }
        });

        chipAi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleAi();
                showControls(true);
            }
        });
        chipGen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (generating) {
                    cancelGenerate();
                } else {
                    startGenerate();
                }
                showControls(true);
            }
        });
        chipStyle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stylePanel.setVisibility(stylePanel.getVisibility() == View.VISIBLE
                        ? View.GONE : View.VISIBLE);
                ui.removeCallbacks(hideControls);
            }
        });

        videoBox.post(new Runnable() {
            @Override
            public void run() {
                layoutVideo();
            }
        });
    }

    private FrameLayout.LayoutParams subtitleLp() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(MATCH, WRAP,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.leftMargin = U.px(this, 20);
        lp.rightMargin = U.px(this, 20);
        lp.bottomMargin = U.px(this, AiConfig.bottomOffset(this));
        return lp;
    }

    private TextView chip(String text) {
        TextView t = U.text(this, text, U.T_MICRO, Color.WHITE, false);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(U.round(this, U.CARD2, U.R_PILL));
        t.setClickable(true);
        U.pressable(t);
        return t;
    }

    private void buildStylePanel() {
        stylePanel = new LinearLayout(this);
        stylePanel.setOrientation(LinearLayout.VERTICAL);
        stylePanel.setPadding(U.px(this, U.SP20), U.px(this, U.SP16),
                U.px(this, U.SP20), U.px(this, U.SP16));
        stylePanel.setBackground(U.round(this, U.SHEET, U.R_CARD));
        stylePanel.setClickable(true);
        stylePanel.setVisibility(View.GONE);

        TextView h = U.text(this, "字幕样式", U.T_BODY, U.TXT, true);
        h.setGravity(Gravity.CENTER);
        stylePanel.addView(h, new LinearLayout.LayoutParams(MATCH, WRAP));

        styleFont = U.text(this, String.valueOf(AiConfig.fontSize(this)), U.T_CAPTION, U.PINK, true);
        styleColor = U.text(this, AiConfig.COLOR_NAMES[AiConfig.colorIndex(this)], U.T_CAPTION, U.PINK, true);
        styleOffset = U.text(this, String.valueOf(AiConfig.bottomOffset(this)), U.T_CAPTION, U.PINK, true);

        stylePanel.addView(styleRow("字号", styleFont, new Runnable() {
            @Override
            public void run() {
                AiConfig.setFontSize(LocalVideoActivity.this, AiConfig.fontSize(LocalVideoActivity.this) - 2);
                applyStyle();
            }
        }, new Runnable() {
            @Override
            public void run() {
                AiConfig.setFontSize(LocalVideoActivity.this, AiConfig.fontSize(LocalVideoActivity.this) + 2);
                applyStyle();
            }
        }));
        stylePanel.addView(styleRow("颜色", styleColor, new Runnable() {
            @Override
            public void run() {
                int i = (AiConfig.colorIndex(LocalVideoActivity.this) + AiConfig.COLORS.length - 1)
                        % AiConfig.COLORS.length;
                AiConfig.setColor(LocalVideoActivity.this, AiConfig.COLORS[i]);
                applyStyle();
            }
        }, new Runnable() {
            @Override
            public void run() {
                int i = (AiConfig.colorIndex(LocalVideoActivity.this) + 1) % AiConfig.COLORS.length;
                AiConfig.setColor(LocalVideoActivity.this, AiConfig.COLORS[i]);
                applyStyle();
            }
        }));
        stylePanel.addView(styleRow("位置", styleOffset, new Runnable() {
            @Override
            public void run() {
                AiConfig.setBottomOffset(LocalVideoActivity.this,
                        AiConfig.bottomOffset(LocalVideoActivity.this) - 10);
                applyStyle();
            }
        }, new Runnable() {
            @Override
            public void run() {
                AiConfig.setBottomOffset(LocalVideoActivity.this,
                        AiConfig.bottomOffset(LocalVideoActivity.this) + 10);
                applyStyle();
            }
        }));

        TextView done = U.text(this, "完成", U.T_BODY, Color.WHITE, true);
        done.setGravity(Gravity.CENTER);
        done.setBackground(U.round(this, U.PINK, U.R_PILL));
        U.pressable(done);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stylePanel.setVisibility(View.GONE);
                U.toast(LocalVideoActivity.this, "字幕样式已保存");
                showControls(true);
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(MATCH, U.px(this, 54));
        dlp.topMargin = U.px(this, U.SP12);
        stylePanel.addView(done, dlp);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER);
        plp.leftMargin = U.px(this, 28);
        plp.rightMargin = U.px(this, 28);
        root.addView(stylePanel, plp);
    }

    /** 一行“标签 ‹ 值 ›”的样式调节项。 */
    private View styleRow(String label, TextView value, final Runnable minus, final Runnable plus) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, U.px(this, 52));
        lp.topMargin = U.px(this, U.SP4);
        row.setLayoutParams(lp);

        row.addView(U.text(this, label, U.T_CAPTION, U.SUB, false),
                new LinearLayout.LayoutParams(0, WRAP, 1f));

        TextView l = U.text(this, "‹", U.T_SUB, U.TXT, false);
        l.setGravity(Gravity.CENTER);
        l.setBackground(U.round(this, U.CARD2, U.R_PILL));
        U.pressable(l);
        l.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                minus.run();
                refreshStyleValues();
            }
        });
        row.addView(l, new LinearLayout.LayoutParams(U.px(this, 48), U.px(this, 44)));

        value.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(U.px(this, 96), WRAP);
        vlp.leftMargin = U.px(this, U.SP4);
        vlp.rightMargin = U.px(this, U.SP4);
        row.addView(value, vlp);

        TextView r = U.text(this, "›", U.T_SUB, U.TXT, false);
        r.setGravity(Gravity.CENTER);
        r.setBackground(U.round(this, U.CARD2, U.R_PILL));
        U.pressable(r);
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                plus.run();
                refreshStyleValues();
            }
        });
        row.addView(r, new LinearLayout.LayoutParams(U.px(this, 48), U.px(this, 44)));
        return row;
    }

    private void refreshStyleValues() {
        if (styleFont != null) styleFont.setText(String.valueOf(AiConfig.fontSize(this)));
        if (styleColor != null) styleColor.setText(AiConfig.COLOR_NAMES[AiConfig.colorIndex(this)]);
        if (styleOffset != null) styleOffset.setText(String.valueOf(AiConfig.bottomOffset(this)));
    }

    private void applyStyle() {
        if (subtitleTv == null) return;
        subtitleTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, U.px(this, AiConfig.fontSize(this)));
        subtitleTv.setTextColor(AiConfig.color(this));
        subtitleTv.setLayoutParams(subtitleLp());
        refreshStyleValues();
    }

    // ---------------- 播放 ----------------

    private void startPlayback(final int startMs, final boolean play) {
        releasePlayer();
        try {
            mp = new MediaPlayer();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            mp.setAudioAttributes(attrs);
            mp.setDataSource(path);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mediaPlayer) {
                    prepared = true;
                    vw = mediaPlayer.getVideoWidth();
                    vh = mediaPlayer.getVideoHeight();
                    layoutVideo();
                    try {
                        int dur = mediaPlayer.getDuration();
                        if (startMs > 0 && startMs < dur - 800) mediaPlayer.seekTo(startMs);
                        if (play) mediaPlayer.start();
                    } catch (Exception ignored) {
                    }
                    updatePlayButton();
                    showControls(true);
                    ui.removeCallbacks(ticker);
                    tick = 0;
                    ui.post(ticker);
                }
            });
            mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer mediaPlayer, int width, int height) {
                    vw = width;
                    vh = height;
                    layoutVideo();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mediaPlayer) {
                    updatePlayButton();
                    showControls(true);
                    statusTv.setText("播放结束");
                    statusTv.setVisibility(View.VISIBLE);
                    ui.removeCallbacks(hideStatus);
                    ui.postDelayed(hideStatus, 2400);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mediaPlayer, int what, int extra) {
                    statusTv.setText("播放失败（" + what + "/" + extra + "），格式可能不受设备支持");
                    statusTv.setVisibility(View.VISIBLE);
                    ui.removeCallbacks(hideStatus);
                    return true;
                }
            });
            if (surface.getHolder().getSurface() != null
                    && surface.getHolder().getSurface().isValid()) {
                mp.setSurface(surface.getHolder().getSurface());
            }
            mp.prepareAsync();
        } catch (Exception e) {
            statusTv.setText("无法播放：" + msg(e));
            statusTv.setVisibility(View.VISIBLE);
        }
    }

    private void layoutVideo() {
        if (vw <= 0 || vh <= 0) return;
        int w = videoBox.getWidth() > 0 ? videoBox.getWidth() : U.screenW(this);
        int h = videoBox.getHeight() > 0 ? videoBox.getHeight() : U.screenH(this);
        if (w <= 0 || h <= 0) return;
        float sc = Math.min(w / (float) vw, h / (float) vh);
        int dw = Math.round(vw * sc);
        int dh = Math.round(vh * sc);
        surface.setLayoutParams(new FrameLayout.LayoutParams(dw, dh, Gravity.CENTER));
    }

    private void togglePlay() {
        if (!prepared || mp == null) return;
        try {
            if (mp.isPlaying()) {
                mp.pause();
            } else {
                if (mp.getCurrentPosition() >= mp.getDuration() - 800) mp.seekTo(0);
                mp.start();
            }
        } catch (Exception ignored) {
        }
        updatePlayButton();
        showControls(true);
    }

    private void updatePlayButton() {
        boolean playing = prepared && mp != null && mp.isPlaying();
        if (playBtn != null) playBtn.setText(playing ? "暂停" : "播放");
    }

    private void updateProgress() {
        if (!prepared || mp == null) return;
        try {
            int pos = mp.getCurrentPosition();
            int dur = mp.getDuration();
            if (!userSeeking && dur > 0) {
                if (seek.getMax() != dur) seek.setMax(dur);
                seek.setProgress(pos);
            }
            timeTv.setText(U.hms(pos) + " / " + U.hms(dur));
        } catch (Exception ignored) {
        }
    }

    /** 每 60ms 根据播放位置刷新一次字幕，偏差最大 60ms，满足 100ms 内的同步要求。 */
    private void updateSubtitle() {
        if (!prepared || mp == null || subtitleTv == null) return;
        if (!subtitleOn || subtitle == null) {
            if (subtitleTv.getVisibility() != View.GONE) subtitleTv.setVisibility(View.GONE);
            return;
        }
        String text;
        try {
            text = subtitle.textAt(mp.getCurrentPosition());
        } catch (Exception e) {
            return;
        }
        if (!text.equals(lastShown)) {
            lastShown = text;
            subtitleTv.setText(text);
        }
        subtitleTv.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void showControls(final boolean show) {
        controlsShown = show;
        ui.removeCallbacks(hideControls);
        controls.animate().cancel();
        if (show) {
            controls.setVisibility(View.VISIBLE);
            controls.animate().alpha(1f).setDuration(150).start();
            bottomBar.setTranslationY(U.px(this, 12));
            bottomBar.animate().translationY(0f).alpha(1f).setDuration(180).start();
            if (prepared && mp != null && mp.isPlaying()) {
                ui.postDelayed(hideControls, 4500);
            }
        } else {
            controls.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (!controlsShown) controls.setVisibility(View.GONE);
                }
            }).start();
        }
    }

    private void releasePlayer() {
        ui.removeCallbacks(ticker);
        if (mp != null) {
            try {
                mp.reset();
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
        prepared = false;
        lastShown = null;
    }

    // ---------------- 字幕生成 ----------------

    private void toggleAi() {
        if (subtitleOn) {
            subtitleOn = false;
            subtitleTv.setVisibility(View.GONE);
            chipAi.setText("AI字幕关");
            chipAi.setTextColor(U.SUB);
            U.toast(this, "已关闭字幕");
            return;
        }
        subtitleOn = true;
        chipAi.setText("AI字幕开");
        chipAi.setTextColor(Color.WHITE);
        if (subtitle == null || subtitle.isEmpty()) {
            if (!loadCachedSubtitle() && !generating) {
                U.toast(this, "暂无字幕，开始生成…");
                startGenerate();
            }
        }
        updateSubtitle();
    }

    private void startGenerate() {
        if (generating) return;
        if (!AiConfig.hasKey(this)) {
            statusTv.setText("请先在“我的 → AI 字幕设置”填入接口地址与 API Key");
            statusTv.setVisibility(View.VISIBLE);
            ui.removeCallbacks(hideStatus);
            ui.postDelayed(hideStatus, 4000);
            return;
        }
        generating = true;
        subtitleOn = true;
        chipAi.setText("AI字幕开");
        chipAi.setTextColor(Color.WHITE);
        chipGen.setText("取消");
        chipGen.setTextColor(U.RED);
        statusTv.setText("准备提取音频…");
        statusTv.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideStatus);

        final File video = new File(path);
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(getCacheDir(), "audio");
                    List<AudioExtractor.Chunk> chunks = AudioExtractor.extract(video, dir, genProgress);
                    final List<Subtitle.Cue> cues = AiSubtitle.generate(
                            LocalVideoActivity.this, chunks, genProgress);
                    final Subtitle s = Subtitle.fromCues(cues);
                    final File cache = cacheFile();
                    writeFile(cache, s.toSrt());
                    for (AudioExtractor.Chunk ch : chunks) {
                        //noinspection ResultOfMethodCallIgnored
                        ch.file.delete();
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed) return;
                            generating = false;
                            chipGen.setText("生成");
                            chipGen.setTextColor(Color.WHITE);
                            subtitle = s;
                            subtitleOn = true;
                            lastShown = null;
                            statusTv.setText("字幕已生成：" + s.cues.size() + " 条，已缓存");
                            statusTv.setVisibility(View.VISIBLE);
                            ui.postDelayed(hideStatus, 2600);
                            updateSubtitle();
                            U.toast(LocalVideoActivity.this, "字幕生成完成");
                        }
                    });
                } catch (final Throwable e) {
                    final boolean cancelled = e instanceof InterruptedException;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed) return;
                            generating = false;
                            chipGen.setText("生成");
                            chipGen.setTextColor(Color.WHITE);
                            statusTv.setText(cancelled ? "已取消生成" : "生成失败：" + msg(e));
                            statusTv.setVisibility(View.VISIBLE);
                            ui.removeCallbacks(hideStatus);
                            ui.postDelayed(hideStatus, 5000);
                        }
                    });
                }
            }
        });
        worker.start();
    }

    private void cancelGenerate() {
        if (!generating) return;
        generating = false;
        if (worker != null) worker.interrupt();
        worker = null;
        chipGen.setText("生成");
        chipGen.setTextColor(Color.WHITE);
        statusTv.setText("已取消生成");
        statusTv.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideStatus);
        ui.postDelayed(hideStatus, 1800);
    }

    /** 读取已生成的字幕缓存，命中时立即显示。 */
    private boolean loadCachedSubtitle() {
        File f = cacheFile();
        if (!f.isFile()) return false;
        try {
            String raw = readFile(f);
            Subtitle s = Subtitle.parse(raw);
            if (s.isEmpty()) return false;
            subtitle = s;
            subtitleOn = true;
            lastShown = null;
            chipAi.setText("AI字幕开");
            chipAi.setTextColor(Color.WHITE);
            updateSubtitle();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 缓存名 = 路径 + 大小 + 修改时间 + 目标语言 + 识别模型 的 SHA-1。 */
    private File cacheFile() {
        File dir = new File(getFilesDir(), "subtitles");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File v = new File(path);
        String key = path + "|" + v.length() + "|" + v.lastModified()
                + "|" + AiConfig.targetLang(this) + "|" + AiConfig.asrModel(this);
        return new File(dir, sha1(key) + ".srt");
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String readFile(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static void writeFile(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    private String msg(Throwable e) {
        if (e == null) return "未知错误";
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return e.getClass().getSimpleName();
        return m;
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void onPause() {
        super.onPause();
        resumeAfterBg = false;
        if (prepared && mp != null) {
            try {
                savedPos = mp.getCurrentPosition();
                resumeAfterBg = mp.isPlaying();
                mp.pause();
            } catch (Exception ignored) {
            }
        }
        updatePlayButton();
        showControls(true);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (prepared && mp != null) {
            try {
                savedPos = mp.getCurrentPosition();
            } catch (Exception ignored) {
            }
        }
        releasePlayer();
        releasedBg = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (releasedBg) {
            releasedBg = false;
            autoPlay = resumeAfterBg;
            startPlayback(savedPos, autoPlay);
            autoPlay = true;
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
        releasePlayer();
        super.onDestroy();
    }
}
