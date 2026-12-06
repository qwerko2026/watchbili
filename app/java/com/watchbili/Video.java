package com.watchbili;

import java.util.ArrayList;

/** 视频列表项 / 详情。 */
public class Video {
    public String bvid = "";
    public long aid = 0;
    public long cid = 0;
    public String title = "";
    public String cover = "";
    public String desc = "";
    public String up = "";
    public long mid = 0;
    public String upFace = "";
    public int durationSec = 0;
    public long view = 0;
    public long danmaku = 0;
    public long like = 0;
    public long pubdate = 0;
    public long progressMs = 0;
    // 历史记录游标
    public long kid = 0;
    public long viewAt = 0;
    public String business = "";

    // 分P / 合集
    public int pageCount = 0;
    public String seasonTitle = "";
    public ArrayList<Part> parts = new ArrayList<>();
    public ArrayList<Part> episodes = new ArrayList<>();

    public static class Part {
        public String bvid = "";
        public long aid = 0;
        public long cid = 0;
        public int page = 0;
        public String title = "";
        public int durationSec = 0;
    }
}
