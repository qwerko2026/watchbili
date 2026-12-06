package com.watchbili;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 轻量封面加载器：内存 LruCache + 磁盘缓存，失败静默。 */
public final class ImageLoader {
    private static final LruCache<String, Bitmap> MEM =
            new LruCache<String, Bitmap>(10 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long DISK_LIMIT = 12L * 1024L * 1024L;
    private static final long FILE_LIMIT = 1536L * 1024L;
    private static File dir;
    private static volatile boolean trimming;

    private ImageLoader() {
    }

    public static void init(Context c) {
        if (dir == null) {
            dir = new File(c.getCacheDir(), "img");
            if (!dir.exists()) dir.mkdirs();
            trimAsync();
        }
    }

    public static void load(final Context c, final ImageView iv, final String url) {
        if (url == null || url.isEmpty()) {
            iv.setImageDrawable(null);
            return;
        }
        init(c);
        iv.setTag(url);
        Bitmap hit = MEM.get(url);
        if (hit != null) {
            iv.setAlpha(1f);
            iv.setImageBitmap(hit);
            return;
        }
        iv.setImageDrawable(null);
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bm = null;
                try {
                    bm = loadBitmap(c, url);
                } catch (Exception ignored) {
                }
                if (bm != null) {
                    MEM.put(url, bm);
                }
                final Bitmap fb = bm;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (url.equals(iv.getTag())) {
                            iv.setImageBitmap(fb);
                            if (fb != null) {
                                iv.setAlpha(0f);
                                iv.animate().alpha(1f).setDuration(180).start();
                            }
                        }
                    }
                });
            }
        });
    }

    private static Bitmap loadBitmap(Context c, String url) throws IOException {
        File f = new File(dir, md5(url));
        byte[] data = null;
        if (f.exists() && f.length() > 0) {
            data = read(f);
        }
        if (data == null) {
            data = Http.bytes(c, url);
            if (data != null && data.length > 0 && data.length < FILE_LIMIT) {
                write(f, data);
                trimAsync();
            }
        }
        if (data == null) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int sample = 1;
        int target = 480;
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) {
            sample *= 2;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    private static byte[] read(File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static void write(File f, byte[] data) {
        try {
            File d = f.getParentFile();
            if (d != null && !d.exists()) d.mkdirs();
            FileOutputStream out = new FileOutputStream(f);
            out.write(data);
            out.close();
        } catch (Exception ignored) {
        }
    }

    public static long diskLimit() {
        return DISK_LIMIT;
    }

    /** 预加载到内存缓存，供刷视频下一张封面使用。 */
    public static void preload(final Context c, final String url) {
        if (url == null || url.isEmpty() || MEM.get(url) != null) return;
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bitmap b = loadBitmap(c, url);
                    if (b != null) MEM.put(url, b);
                } catch (Exception ignored) {
                }
            }
        });
    }

    public static void trimAsync() {
        if (trimming) return;
        trimming = true;
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (dir == null) return;
                    File[] fs = dir.listFiles();
                    if (fs == null) return;
                    long total = 0;
                    List<File> files = new ArrayList<>();
                    for (File f : fs) {
                        if (f.isFile()) {
                            total += f.length();
                            files.add(f);
                        }
                    }
                    if (total <= DISK_LIMIT) return;
                    Collections.sort(files, new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(), b.lastModified());
                        }
                    });
                    for (File f : files) {
                        if (total <= DISK_LIMIT) break;
                        total -= f.length();
                        f.delete();
                    }
                } finally {
                    trimming = false;
                }
            }
        });
    }

    public static long diskSize(Context c) {
        File d = new File(c.getCacheDir(), "img");
        return sizeOf(d);
    }

    public static long sizeOf(File d) {
        if (d == null || !d.exists()) return 0;
        if (d.isFile()) return d.length();
        long total = 0;
        File[] fs = d.listFiles();
        if (fs != null) {
            for (File f : fs) total += sizeOf(f);
        }
        return total;
    }

    public static void clear(Context c) {
        MEM.evictAll();
        delete(new File(c.getCacheDir(), "img"));
        dir = null;
    }

    public static void delete(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) {
                for (File x : fs) delete(x);
            }
        }
        f.delete();
    }
}
