package com.watchbili;

import java.util.ArrayList;
import java.util.List;

/** 播放队列：记录当前列表与播放位置，供播放器自动连播。 */
public final class PlayQueue {
    private static final ArrayList<Video> items = new ArrayList<>();
    private static int index = 0;

    private PlayQueue() {
    }

    public static synchronized void set(List<Video> src, int pos) {
        items.clear();
        if (src != null) {
            for (Video v : src) {
                if (v != null && v.bvid != null && !v.bvid.isEmpty()) items.add(v);
            }
        }
        if (items.isEmpty()) {
            index = 0;
        } else {
            index = Math.max(0, Math.min(pos, items.size() - 1));
        }
    }

    public static synchronized void clear() {
        items.clear();
        index = 0;
    }

    public static synchronized Video current() {
        return index >= 0 && index < items.size() ? items.get(index) : null;
    }

    public static synchronized boolean hasNext() {
        return index + 1 < items.size();
    }

    public static synchronized Video next() {
        if (!hasNext()) return null;
        index++;
        return items.get(index);
    }

    /** 下一个视频（预加载用，不移动队列）。 */
    public static synchronized Video peekNext() {
        int i = index + 1;
        return i >= 0 && i < items.size() ? items.get(i) : null;
    }

    public static synchronized int size() {
        return items.size();
    }

    /** 列表循环：回到第一个视频并返回它。 */
    public static synchronized Video rewind() {
        if (items.isEmpty()) return null;
        index = 0;
        return items.get(0);
    }
}
