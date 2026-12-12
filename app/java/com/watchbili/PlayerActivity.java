package com.watchbili;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 全屏播放页：进度、音量、弹幕、清晰度、倍速、画面适应/裁切。 */
public class PlayerActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.75f};

    private String bvid = "";
    private long cid = 0;
    private long startMs = 0;
    private String title = "";

    private FrameLayout root;
    private FrameLayout videoBox;
    private SurfaceView surface;
    private DanmakuView danmakuView;
    private FrameLayout controls;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout volumeRow;
    private TextView playBtn;
    private TextView danmakuBtn;
    private TextView volumeBtn;
    private TextView speedBtn;
    private TextView qualityBtn;
    private TextView scaleBtn;
    private TextView loopBtn;
    private TextView timeTv;
    private TextView loadTv;
    private TextView bufferTv;
    private TextView titleTv;
    private TextView qBadge;
    private SeekBar seek;
    private SeekBar volSeek;
    private TextView volPct;

    private MediaPlayer mp;
    private AudioManager am;
    private AudioFocusRequest focusRequest;
    private SharedPreferences prefs;

    private boolean prepared = false;
    private boolean userSeeking = false;
    private boolean controlsShown = true;
    private boolean danmakuOn = true;
    private boolean fitMode = true;
    private int mediaAttempts = 0;
    private final ArrayList<String> backups = new ArrayList<>();
    private int quality = 32;
    private int speedIndex = 0;
    /** 0 不循环；1 单曲循环；2 列表循环（默认，保持连播）。 */
    private int loopMode = 2;
    private float speed = 1f;
    private int vw = 0;
    private int vh = 0;
    private int savedPos = 0;
    private boolean resumeAfterBg = false;
    private boolean releasedBg = false;
    private boolean buffering = false;
    private String prefetchKey = "";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable hideControls = new Runnable() {
        @Override
        public void run() {
            if (mp != null && mp.isPlaying()) {
                showControls(false);
            }
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            maybePrefetchNext();
            ui.postDelayed(this, 250);
        }
    };

    private final Runnable bufferWatch = new Runnable() {
        @Override
        public void run() {
            if (!buffering || !prepared || mp == null) return;
            try {
                if (!mp.isPlaying() || quality < 32) return;
            } catch (Exception e) {
                return;
            }
            // 连续缓冲超过 4 秒，自动降到 360P
            switchQuality(16);
            U.toast(PlayerActivity.this, "网络较慢，已自动切换 360P");
        }
    };

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int change) {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (mp != null && mp.isPlaying()) {
                            mp.pause();
                        }
                        updatePlayButton();
                        showControls(true);
                    }
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();

        bvid = getIntent().getStringExtra("bvid");
        cid = getIntent().getLongExtra("cid", 0);
        startMs = getIntent().getLongExtra("startMs", 0);
        title = getIntent().getStringExtra("title");
        if (bvid == null) bvid = "";
        if (title == null) title = "";

        prefs = getSharedPreferences("watchbili_player", MODE_PRIVATE);
        quality = prefs.getInt("qn", 0);
        if (quality != 16 && quality != 32) {
            // 首次播放：WiFi 下 480P，移动网络下 360P，降低流量
            quality = isWifi() ? 32 : 16;
        }
        speed = prefs.getFloat("speed", 1f);
        speedIndex = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (SPEEDS[i] == speed) speedIndex = i;
        }
        speed = SPEEDS[speedIndex];
        fitMode = prefs.getBoolean("fit", true);
        danmakuOn = prefs.getBoolean("danmaku", true);
        loopMode = prefs.getInt("loop", 2);
        if (loopMode < 0 || loopMode > 2) loopMode = 2;

        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        ImageLoader.init(this);

        buildUi();
        resolve();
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

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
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

        danmakuView = new DanmakuView(this);
        danmakuView.setPadding(U.px(this, 34), U.px(this, 108), U.px(this, 34), U.px(this, 132));
        danmakuView.setDanmakuEnabled(danmakuOn);
        root.addView(danmakuView, new FrameLayout.LayoutParams(MATCH, MATCH));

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
        topBar.setPadding(U.px(this, 64), U.px(this, 36), U.px(this, 36), 0);
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE6000000, 0x00000000}));
        controls.addView(topBar, new FrameLayout.LayoutParams(MATCH, U.px(this, 120), Gravity.TOP));

        TextView back = U.text(this, "‹", 50, Color.WHITE, false);
        back.setGravity(Gravity.CENTER);
        U.pressable(back);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(back, new LinearLayout.LayoutParams(U.px(this, 66), U.px(this, 66)));

        titleTv = U.text(this, title, 23, Color.WHITE, false);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tlp.leftMargin = U.px(this, 6);
        topBar.addView(titleTv, tlp);

        qBadge = U.text(this, quality >= 32 ? "480P" : "360P", 16, U.PINK, false);
        qBadge.setPadding(U.px(this, 12), U.px(this, 5), U.px(this, 12), U.px(this, 5));
        qBadge.setBackground(U.round(this, 0x33FB7299, 10));
        topBar.addView(qBadge, new LinearLayout.LayoutParams(WRAP, WRAP));

        // 循环模式入口：直接放在播放页顶栏，点按即可切换
        loopBtn = U.text(this, loopLabel(), 16, U.BLUE, false);
        loopBtn.setGravity(Gravity.CENTER);
        loopBtn.setSingleLine(true);
        loopBtn.setPadding(U.px(this, 12), U.px(this, 5), U.px(this, 12), U.px(this, 5));
        loopBtn.setBackground(U.round(this, 0x3300AEEC, 10));
        U.pressable(loopBtn);
        LinearLayout.LayoutParams loopLp = new LinearLayout.LayoutParams(WRAP, WRAP);
        loopLp.leftMargin = U.px(this, 8);
        topBar.addView(loopBtn, loopLp);
        loopBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loopMode = (loopMode + 1) % 3;
                prefs.edit().putInt("loop", loopMode).apply();
                loopBtn.setText(loopLabel());
                U.toast(PlayerActivity.this, "循环模式：" + loopName());
                showControls(true);
            }
        });

        playBtn = U.text(this, "暂停", 22, Color.WHITE, true);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setBackground(U.oval(this, 0xE6FB7299));
        U.pressable(playBtn);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(U.px(this, 100), U.px(this, 100), Gravity.CENTER);
        controls.addView(playBtn, plp);

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(U.px(this, 64), U.px(this, 12), U.px(this, 64), U.px(this, 46));
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xE6000000, 0x00000000}));
        controls.addView(bottomBar, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM));

        timeTv = U.text(this, "00:00 / 00:00", 19, U.SUB, false);
        timeTv.setGravity(Gravity.CENTER);
        bottomBar.addView(timeTv);

        seek = new SeekBar(this);
        seek.setMax(1);
        seek.setPadding(0, 0, 0, 0);
        seek.setProgressTintList(ColorStateList.valueOf(U.PINK));
        seek.setThumbTintList(ColorStateList.valueOf(U.PINK));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3A46));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, U.px(this, 38));
        slp.topMargin = U.px(this, 2);
        bottomBar.addView(seek, slp);

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MATCH, U.px(this, 54));
        mlp.topMargin = U.px(this, 4);
        bottomBar.addView(tools, mlp);

        danmakuBtn = chip(danmakuOn ? "弹幕开" : "弹幕关");
        volumeBtn = chip("音量");
        speedBtn = chip(speedLabel());
        qualityBtn = chip(quality >= 32 ? "480P" : "360P");
        scaleBtn = chip(fitMode ? "适应" : "裁切");

        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c1.rightMargin = U.px(this, 3);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c2.leftMargin = U.px(this, 3);
        c2.rightMargin = U.px(this, 3);
        LinearLayout.LayoutParams c3 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c3.leftMargin = U.px(this, 3);
        c3.rightMargin = U.px(this, 3);
        LinearLayout.LayoutParams c4 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c4.leftMargin = U.px(this, 3);
        c4.rightMargin = U.px(this, 3);
        LinearLayout.LayoutParams c5 = new LinearLayout.LayoutParams(0, MATCH, 1f);
        c5.leftMargin = U.px(this, 3);
        tools.addView(danmakuBtn, c1);
        tools.addView(volumeBtn, c2);
        tools.addView(speedBtn, c3);
        tools.addView(qualityBtn, c4);
        tools.addView(scaleBtn, c5);

        volumeRow = new LinearLayout(this);
        volumeRow.setOrientation(LinearLayout.HORIZONTAL);
        volumeRow.setGravity(Gravity.CENTER_VERTICAL);
        volumeRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams vrlp = new LinearLayout.LayoutParams(MATCH, U.px(this, 52));
        vrlp.topMargin = U.px(this, 4);
        bottomBar.addView(volumeRow, vrlp);

        TextView volLabel = U.text(this, "音量", 17, U.SUB, false);
        volumeRow.addView(volLabel);

        volSeek = new SeekBar(this);
        volSeek.setPadding(0, 0, 0, 0);
        volSeek.setProgressTintList(ColorStateList.valueOf(U.BLUE));
        volSeek.setThumbTintList(ColorStateList.valueOf(U.BLUE));
        volSeek.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3A46));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, U.px(this, 38), 1f);
        vlp.leftMargin = U.px(this, 10);
        volumeRow.addView(volSeek, vlp);

        volPct = U.text(this, "50%", 17, U.SUB, false);
        volPct.setGravity(Gravity.END);
        volumeRow.addView(volPct, new LinearLayout.LayoutParams(U.px(this, 50), WRAP));

        loadTv = U.text(this, "加载中…", 22, Color.WHITE, false);
        loadTv.setGravity(Gravity.CENTER);
        loadTv.setPadding(U.px(this, 20), U.px(this, 12), U.px(this, 20), U.px(this, 12));
        loadTv.setBackground(U.round(this, 0xCC000000, 16));
        controls.addView(loadTv, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        bufferTv = U.text(this, "缓冲中…", 18, Color.WHITE, false);
        bufferTv.setGravity(Gravity.CENTER);
        bufferTv.setPadding(U.px(this, 16), U.px(this, 8), U.px(this, 16), U.px(this, 8));
        bufferTv.setBackground(U.round(this, 0xCC000000, 12));
        bufferTv.setVisibility(View.GONE);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER);
        blp.topMargin = U.px(this, 170);
        root.addView(bufferTv, blp);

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
                    danmakuView.setPosition(seekBar.getProgress(), mp.isPlaying());
                }
                showControls(true);
            }
        });

        danmakuBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                danmakuOn = !danmakuOn;
                danmakuView.setDanmakuEnabled(danmakuOn);
                danmakuBtn.setText(danmakuOn ? "弹幕开" : "弹幕关");
                danmakuBtn.setTextColor(danmakuOn ? Color.WHITE : U.SUB);
                prefs.edit().putBoolean("danmaku", danmakuOn).apply();
                showControls(true);
            }
        });

        volumeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                volumeRow.setVisibility(volumeRow.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                ui.removeCallbacks(hideControls);
            }
        });

        speedBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                speedIndex = (speedIndex + 1) % SPEEDS.length;
                speed = SPEEDS[speedIndex];
                prefs.edit().putFloat("speed", speed).apply();
                speedBtn.setText(speedLabel());
                applySpeed();
                showControls(true);
            }
        });

        qualityBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchQuality(quality >= 32 ? 16 : 32);
            }
        });

        scaleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fitMode = !fitMode;
                scaleBtn.setText(fitMode ? "适应" : "裁切");
                prefs.edit().putBoolean("fit", fitMode).apply();
                layoutVideo();
                showControls(true);
            }
        });

        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        volSeek.setMax(Math.max(1, max));
        volSeek.setProgress(cur);
        volPct.setText(Math.round(cur * 100f / Math.max(1, max)) + "%");
        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0);
                    volPct.setText(Math.round(progress * 100f / Math.max(1, seekBar.getMax())) + "%");
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                ui.removeCallbacks(hideControls);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                showControls(true);
            }
        });

        updateChips();
        playBtn.post(new Runnable() {
            @Override
            public void run() {
                layoutVideo();
            }
        });
    }

    private TextView chip(String text) {
        TextView t = U.text(this, text, 16, Color.WHITE, false);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(U.round(this, U.CARD2, 15));
        t.setClickable(true);
        U.pressable(t);
        return t;
    }

    private void updateChips() {
        danmakuBtn.setText(danmakuOn ? "弹幕开" : "弹幕关");
        danmakuBtn.setTextColor(danmakuOn ? Color.WHITE : U.SUB);
        speedBtn.setText(speedLabel());
        qualityBtn.setText(quality >= 32 ? "480P" : "360P");
        scaleBtn.setText(fitMode ? "适应" : "裁切");
        qBadge.setText(quality >= 32 ? "480P" : "360P");
        if (loopBtn != null) loopBtn.setText(loopLabel());
    }

    private String loopLabel() {
        if (loopMode == 1) return "单曲";
        if (loopMode == 2) return "列表";
        return "不循环";
    }

    private String loopName() {
        if (loopMode == 1) return "单曲循环";
        if (loopMode == 2) return "列表循环";
        return "不循环";
    }

    private String speedLabel() {
        if (speed == 1f) return "1.0x";
        if (speed == 1.25f) return "1.25x";
        if (speed == 1.5f) return "1.5x";
        if (speed == 2f) return "2.0x";
        return "0.75x";
    }

    private void resolve() {
        if (cid > 0) {
            loadPlayUrl();
            loadDanmaku();
            return;
        }
        loadTv.setText("解析视频信息…");
        loadTv.setVisibility(View.VISIBLE);
        Api.cid(this, bvid, new Api.DataCb<Long>() {
            @Override
            public void ok(Long data) {
                cid = data;
                loadPlayUrl();
                loadDanmaku();
            }

            @Override
            public void fail(Exception e) {
                showError("无法解析视频：" + msg(e));
            }
        });
    }

    /** 播完自动切换到列表中的下一个视频。 */
    private void switchToVideo(Video v) {
        releasePlayer();
        bvid = v.bvid;
        cid = v.cid;
        title = v.title;
        startMs = v.progressMs;
        autoPlay = true;
        prepared = false;
        mediaAttempts = 0;
        prefetchKey = "";
        backups.clear();
        danmakuView.setData(new ArrayList<Danmaku>());
        danmakuView.setPosition(0, false);
        seek.setProgress(0);
        timeTv.setText("00:00 / 00:00");
        titleTv.setText(title == null ? "" : title);
        loadTv.setText("即将播放：" + (title == null ? "" : title));
        loadTv.setVisibility(View.VISIBLE);
        bufferTv.setVisibility(View.GONE);
        resolve();
    }

    private void loadPlayUrl() {
        loadTv.setText("获取播放地址…");
        loadTv.setVisibility(View.VISIBLE);
        Api.playUrl(this, bvid, cid, quality, new Api.DataCb<Api.PlayInfo>() {
            @Override
            public void ok(Api.PlayInfo data) {
                if (data.quality > 0 && data.quality < quality) {
                    // 服务端实际给出的清晰度低于请求值，同步按钮显示
                    quality = data.quality >= 32 ? 32 : 16;
                    updateChips();
                }
                backups.clear();
                backups.addAll(data.backups);
                startPlayer(data.url);
            }

            @Override
            public void fail(Exception e) {
                showError("获取播放地址失败：" + msg(e));
            }
        });
    }

    private void showError(String text) {
        bufferTv.setVisibility(View.GONE);
        loadTv.setText(text);
        loadTv.setVisibility(View.VISIBLE);
        showControls(true);
    }

    private void loadDanmaku() {
        Api.danmaku(this, cid, new Api.DataCb<List<Danmaku>>() {
            @Override
            public void ok(List<Danmaku> data) {
                danmakuView.setData(data);
            }

            @Override
            public void fail(Exception e) {
                // 弹幕失败不影响播放
            }
        });
    }

    private void startPlayer(String url) {
        try {
            releasePlayer();
            mediaAttempts++;
            mp = new MediaPlayer();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            mp.setAudioAttributes(attrs);

            Map<String, String> headers = new HashMap<>();
            headers.put("Referer", "https://www.bilibili.com/");
            headers.put("User-Agent", Http.UA);
            headers.put("Origin", "https://www.bilibili.com");
            headers.put("Accept", "*/*");
            // 播放地址本身已签名，不携带登录 Cookie，避免 CDN 风控误判 412

            mp.setDataSource(this, android.net.Uri.parse(url), headers);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mediaPlayer) {
                    prepared = true;
                    mediaAttempts = 0;
                    vw = mediaPlayer.getVideoWidth();
                    vh = mediaPlayer.getVideoHeight();
                    layoutVideo();
                    try {
                        int dur = mediaPlayer.getDuration();
                        if (startMs > 0 && startMs < dur - 1500) {
                            mediaPlayer.seekTo((int) startMs);
                        }
                        if (autoPlay) {
                            mediaPlayer.start();
                            applySpeed();
                        }
                    } catch (Exception ignored) {
                    }
                    startMs = 0;
                    autoPlay = true;
                    loadTv.setVisibility(View.GONE);
                    bufferTv.setVisibility(View.GONE);
                    updatePlayButton();
                    showControls(true);
                    requestFocus();
                    ui.removeCallbacks(ticker);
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
                    if (loopMode == 1) {
                        // 单曲循环：原地从头重播，无需重新请求播放地址
                        try {
                            mediaPlayer.seekTo(0);
                            mediaPlayer.start();
                            applySpeed();
                            danmakuView.setPosition(0, true);
                        } catch (Exception ignored) {
                        }
                        updatePlayButton();
                        showControls(true);
                        return;
                    }
                    Video next = null;
                    if (loopMode == 2) {
                        // 列表循环：优先下一集，播到末尾回到列表第一个并从头播放
                        if (PlayQueue.hasNext()) {
                            next = PlayQueue.next();
                        } else {
                            next = PlayQueue.rewind();
                            if (next != null) next.progressMs = 0;
                        }
                    }
                    if (next != null) {
                        switchToVideo(next);
                        return;
                    }
                    updatePlayButton();
                    showControls(true);
                    loadTv.setText("播放结束");
                    loadTv.setVisibility(View.VISIBLE);
                }
            });
            mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override
                public boolean onInfo(MediaPlayer mediaPlayer, int what, int extra) {
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                        bufferTv.setVisibility(View.VISIBLE);
                        buffering = true;
                        ui.removeCallbacks(bufferWatch);
                        ui.postDelayed(bufferWatch, 4000);
                    } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                            || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        bufferTv.setVisibility(View.GONE);
                        buffering = false;
                        ui.removeCallbacks(bufferWatch);
                    }
                    return false;
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mediaPlayer, int what, int extra) {
                    if (mediaAttempts < 4) {
                        if (!backups.isEmpty()) {
                            final String next = backups.remove(0);
                            loadTv.setText("切换备用线路…");
                            loadTv.setVisibility(View.VISIBLE);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    startPlayer(next);
                                }
                            });
                            return true;
                        }
                        if (quality >= 32) {
                            quality = 16;
                            prefs.edit().putInt("qn", 16).apply();
                            updateChips();
                            loadTv.setText("播放异常，正在切换 360P…");
                            loadTv.setVisibility(View.VISIBLE);
                            ui.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    loadPlayUrl();
                                }
                            }, 400);
                            return true;
                        }
                        loadTv.setText("重新获取播放地址…");
                        loadTv.setVisibility(View.VISIBLE);
                        ui.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                loadPlayUrl();
                            }
                        }, 400);
                        return true;
                    }
                    showError("播放失败（" + what + "/" + extra + "），请稍后重试");
                    return true;
                }
            });

            if (surface.getHolder().getSurface() != null
                    && surface.getHolder().getSurface().isValid()) {
                mp.setSurface(surface.getHolder().getSurface());
            }
            mp.prepareAsync();
        } catch (Exception e) {
            showError("播放器初始化失败：" + msg(e));
        }
    }

    private void switchQuality(int q) {
        if (q == quality) return;
        int pos = 0;
        boolean playing = mp == null || !prepared;
        if (prepared && mp != null) {
            try {
                pos = mp.getCurrentPosition();
                playing = mp.isPlaying();
            } catch (Exception ignored) {
            }
        }
        if (pos <= 0 && startMs > 0) pos = (int) startMs;
        quality = q;
        startMs = pos;
        mediaAttempts = 0;
        prefs.edit().putInt("qn", q).apply();
        updateChips();
        danmakuView.setPosition(pos, false);
        releasePlayer();
        autoPlay = playing;
        bufferTv.setVisibility(View.VISIBLE);
        loadPlayUrl();
        showControls(true);
    }

    private boolean autoPlay = true;

    private void applySpeed() {
        if (mp == null || !prepared) return;
        try {
            boolean playing = mp.isPlaying();
            PlaybackParams p = new PlaybackParams();
            p.setSpeed(speed);
            mp.setPlaybackParams(p);
            if (!playing) mp.pause();
        } catch (Exception ignored) {
        }
    }

    private void layoutVideo() {
        if (vw <= 0 || vh <= 0) return;
        int w = videoBox.getWidth() > 0 ? videoBox.getWidth() : U.screenW(this);
        int h = videoBox.getHeight() > 0 ? videoBox.getHeight() : U.screenH(this);
        if (w <= 0 || h <= 0) return;
        float sc = fitMode ? Math.min(w / (float) vw, h / (float) vh)
                : Math.max(w / (float) vw, h / (float) vh);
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
                if (mp.getCurrentPosition() >= mp.getDuration() - 1000) {
                    mp.seekTo(0);
                }
                requestFocus();
                mp.start();
                applySpeed();
            }
        } catch (Exception ignored) {
        }
        updatePlayButton();
        showControls(true);
    }

    private void updatePlayButton() {
        boolean playing = prepared && mp != null && mp.isPlaying();
        if (playBtn != null) {
            playBtn.setText(playing ? "暂停" : "播放");
        }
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
            danmakuView.setPosition(pos, mp.isPlaying());
        } catch (Exception ignored) {
        }
    }

    private void showControls(final boolean show) {
        controlsShown = show;
        ui.removeCallbacks(hideControls);
        controls.animate().cancel();
        if (show) {
            controls.setVisibility(View.VISIBLE);
            controls.animate().alpha(1f).setDuration(150).start();
            bottomBar.setTranslationY(U.px(this, 16));
            bottomBar.animate().translationY(0f).alpha(1f).setDuration(190).start();
            topBar.setTranslationY(U.px(this, -10));
            topBar.animate().translationY(0f).alpha(1f).setDuration(190).start();
            playBtn.setAlpha(0f);
            playBtn.setScaleX(0.9f);
            playBtn.setScaleY(0.9f);
            playBtn.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start();
            if (prepared && mp != null && mp.isPlaying()
                    && volumeRow.getVisibility() != View.VISIBLE) {
                ui.postDelayed(hideControls, 4500);
            }
        } else {
            controls.animate().alpha(0f).setDuration(170).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (!controlsShown) controls.setVisibility(View.GONE);
                }
            }).start();
        }
    }

    private void releasePlayer() {
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(bufferWatch);
        buffering = false;
        if (mp != null) {
            try {
                mp.reset();
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
        prepared = false;
    }

    private boolean isWifi() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected() && ni.getType() == ConnectivityManager.TYPE_WIFI;
        } catch (Exception e) {
            return false;
        }
    }

    /** 播放到 80% 时预取下一集的播放地址，切集更快。 */
    private void maybePrefetchNext() {
        if (!prepared || mp == null || !PlayQueue.hasNext()) return;
        try {
            int dur = mp.getDuration();
            int pos = mp.getCurrentPosition();
            if (dur <= 0 || pos < dur * 0.8f) return;
            Video next = PlayQueue.peekNext();
            if (next == null || next.bvid == null || next.bvid.isEmpty() || next.cid <= 0) return;
            String key = next.bvid + ":" + next.cid;
            if (key.equals(prefetchKey)) return;
            prefetchKey = key;
            Api.prefetchPlay(this, next.bvid, next.cid, quality);
        } catch (Exception ignored) {
        }
    }

    private void requestFocus() {
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
        }
        am.requestAudioFocus(focusRequest);
    }

    private String msg(Exception e) {
        if (e == null) return "未知错误";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    @Override
    protected void onPause() {
        super.onPause();
        boolean wasPlaying = false;
        boolean hasPos = false;
        if (mp != null) {
            try {
                if (prepared) {
                    savedPos = mp.getCurrentPosition();
                    hasPos = true;
                }
                wasPlaying = mp.isPlaying();
            } catch (Exception ignored) {
            }
        }
        resumeAfterBg = wasPlaying;
        if (wasPlaying) {
            try {
                mp.pause();
            } catch (Exception ignored) {
            }
        }
        if (hasPos) LocalHistory.progress(this, bvid, savedPos);
        updatePlayButton();
        showControls(true);
    }

    @Override
    protected void onStop() {
        super.onStop();
        boolean hasPos = false;
        if (prepared && mp != null) {
            try {
                savedPos = mp.getCurrentPosition();
                hasPos = true;
            } catch (Exception ignored) {
            }
        }
        // 退到后台立即释放播放器与音频焦点，避免后台占用内存/电量
        if (hasPos) LocalHistory.progress(this, bvid, savedPos);
        releasePlayer();
        if (focusRequest != null) {
            try {
                am.abandonAudioFocusRequest(focusRequest);
            } catch (Exception ignored) {
            }
        }
        releasedBg = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (releasedBg) {
            releasedBg = false;
            startMs = savedPos;
            autoPlay = resumeAfterBg;
            if (bvid != null && !bvid.isEmpty()) resolve();
        }
    }

    @Override
    protected void onDestroy() {
        releasedBg = false;
        ui.removeCallbacksAndMessages(null);
        danmakuView.setPosition(0, false);
        releasePlayer();
        if (focusRequest != null) {
            try {
                am.abandonAudioFocusRequest(focusRequest);
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }
}
