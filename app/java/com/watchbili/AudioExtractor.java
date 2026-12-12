package com.watchbili;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地视频音轨提取：MediaExtractor + MediaCodec 解码为 PCM，
 * 混单声道、重采样到 16kHz/16bit，并按固定时长切成 WAV 分片（便于上传识别）。
 * 全流程在设备本地完成，不依赖云端解析视频。
 */
public final class AudioExtractor {
    public static final int SAMPLE_RATE = 16000;
    /** 每个分片的音频时长（秒）。 */
    public static final int CHUNK_SECONDS = 240;

    public interface Progress {
        void onProgress(int percent, String stage);
    }

    public static class Chunk {
        public final File file;
        public final long startMs;
        public long durationMs;

        Chunk(File file, long startMs) {
            this.file = file;
            this.startMs = startMs;
        }
    }

    private AudioExtractor() {
    }

    public static List<Chunk> extract(File video, File outDir, Progress cb) throws Exception {
        if (video == null || !video.isFile()) throw new IOException("视频文件不存在");
        deleteDir(outDir);
        if (!outDir.exists() && !outDir.mkdirs()) throw new IOException("无法创建音频缓存目录");

        File raw = new File(outDir, "audio.pcm");
        Pcm pcm = decode(video, raw, cb);
        if (pcm.frames <= 0) throw new IOException("未解码到音频数据");
        if (cb != null) cb.onProgress(0, "重采样音频");
        List<Chunk> chunks = toWav(raw, outDir, pcm, cb);
        //noinspection ResultOfMethodCallIgnored
        raw.delete();
        if (chunks.isEmpty()) throw new IOException("未能生成音频分片");
        return chunks;
    }

    private static final class Pcm {
        int sampleRate = 44100;
        int channels = 2;
        long frames = 0;
    }

    private static Pcm decode(File video, File raw, Progress cb) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        OutputStream out = null;
        try {
            ex.setDataSource(video.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0 || fmt == null) throw new IOException("该视频没有音频轨道");

            ex.selectTrack(track);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            Pcm pcm = new Pcm();
            if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                pcm.sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            }
            if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                pcm.channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            }
            long durationUs = fmt.containsKey(MediaFormat.KEY_DURATION)
                    ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();

            out = new BufferedOutputStream(new FileOutputStream(raw), 1 << 16);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int encoding = AudioFormat.ENCODING_PCM_16BIT;

            while (!outputDone) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("已取消");
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIdx);
                        int size = in == null ? -1 : ex.readSampleData(in, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(outIdx);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        pcm.frames += writePcm(out, ob, encoding, pcm.channels);
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                    if (cb != null && durationUs > 0) {
                        int p = (int) Math.min(100, info.presentationTimeUs * 100 / durationUs);
                        cb.onProgress(p, "提取音频");
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        pcm.sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        pcm.channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                }
            }
            out.flush();
            if (pcm.channels <= 0) pcm.channels = 1;
            if (pcm.sampleRate <= 0) pcm.sampleRate = 44100;
            return pcm;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            try {
                ex.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** 把解码输出统一转成 16bit 小端 PCM 写入临时文件。 */
    private static long writePcm(OutputStream out, ByteBuffer buf, int encoding, int channels)
            throws IOException {
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            int n = buf.remaining() / 4;
            byte[] b = new byte[n * 2];
            for (int i = 0; i < n; i++) {
                int v = Math.round(buf.getFloat() * 32767f);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                b[i * 2] = (byte) (v & 0xFF);
                b[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
            }
            out.write(b);
            return channels > 0 ? n / channels : n;
        }
        if (encoding == AudioFormat.ENCODING_PCM_8BIT) {
            int n = buf.remaining();
            byte[] b = new byte[n * 2];
            for (int i = 0; i < n; i++) {
                int v = ((buf.get() & 0xFF) - 128) << 8;
                b[i * 2] = (byte) (v & 0xFF);
                b[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
            }
            out.write(b);
            return channels > 0 ? n / channels : n;
        }
        byte[] b = new byte[buf.remaining()];
        buf.get(b);
        out.write(b);
        return channels > 0 ? b.length / 2L / channels : 0;
    }

    private static List<Chunk> toWav(File raw, File outDir, Pcm pcm, Progress cb) throws Exception {
        List<Chunk> list = new ArrayList<>();
        InputStream in = new BufferedInputStream(new FileInputStream(raw), 1 << 16);
        Wav wav = null;
        long written = 0;
        try {
            MonoReader r = new MonoReader(in, pcm.channels);
            double step = pcm.sampleRate / (double) SAMPLE_RATE;
            long outTotal = (long) Math.floor(pcm.frames / step);
            if (outTotal <= 0) return list;

            int chunkSamples = SAMPLE_RATE * CHUNK_SECONDS;
            double[] v = new double[1];
            boolean has = r.read(v);
            double cur = has ? v[0] : 0;
            has = r.read(v);
            boolean hasNext = has;
            double next = has ? v[0] : cur;
            long frameIndex = 0;

            for (long i = 0; i < outTotal; i++) {
                double src = i * step;
                while (hasNext && frameIndex + 1 <= src) {
                    cur = next;
                    frameIndex++;
                    hasNext = r.read(v);
                    if (hasNext) next = v[0];
                }
                double frac = src - frameIndex;
                if (frac < 0) frac = 0;
                if (frac > 1) frac = 1;
                int val = (int) Math.round(cur + (next - cur) * frac);
                if (val > 32767) val = 32767;
                if (val < -32768) val = -32768;

                if (wav == null || written >= chunkSamples) {
                    if (wav != null) wav.close();
                    File f = new File(outDir, "chunk" + list.size() + ".wav");
                    wav = new Wav(f, SAMPLE_RATE);
                    list.add(new Chunk(f, written * 1000L / SAMPLE_RATE));
                }
                wav.write((short) val);
                written++;
                if ((i & 0x3FFF) == 0) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("已取消");
                    }
                    if (cb != null) {
                        cb.onProgress((int) (i * 100 / outTotal), "重采样音频");
                    }
                }
            }
        } finally {
            if (wav != null) {
                try {
                    wav.close();
                } catch (Exception ignored) {
                }
            }
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }

        long totalMs = written * 1000L / SAMPLE_RATE;
        for (int i = 0; i < list.size(); i++) {
            Chunk c = list.get(i);
            long end = i + 1 < list.size() ? list.get(i + 1).startMs : totalMs;
            c.durationMs = Math.max(1, end - c.startMs);
        }
        return list;
    }

    /** 16bit 小端 PCM -> 单声道 double 采样流，逐帧读取避免一次性载入内存。 */
    private static final class MonoReader {
        private final InputStream in;
        private final int channels;
        private final byte[] buf = new byte[1 << 16];
        private int pos = 0;
        private int len = 0;

        MonoReader(InputStream in, int channels) {
            this.in = in;
            this.channels = Math.max(1, channels);
        }

        private int nextByte() throws IOException {
            if (pos >= len) {
                len = in.read(buf);
                pos = 0;
                if (len <= 0) return -1;
            }
            return buf[pos++] & 0xFF;
        }

        boolean read(double[] out) throws IOException {
            int lo = 0;
            int hi = 0;
            for (int i = 0; i < channels; i++) {
                int b0 = nextByte();
                if (b0 < 0) return false;
                int b1 = nextByte();
                if (b1 < 0) return false;
                int v = (short) ((b1 << 8) | b0);
                if (i == 0) {
                    lo = v;
                    hi = v;
                } else {
                    if (v < lo) lo = v;
                    if (v > hi) hi = v;
                }
            }
            // 取各声道极值的均值作为单声道采样，兼顾左右声道不会互相抵消
            out[0] = (lo + hi) / 2.0;
            return true;
        }
    }

    private static final class Wav {
        final File file;
        private final int rate;
        private final OutputStream out;
        private long bytes = 0;
        private boolean closed = false;

        Wav(File file, int rate) throws IOException {
            this.file = file;
            this.rate = rate;
            this.out = new BufferedOutputStream(new FileOutputStream(file), 1 << 16);
            out.write(header(0));
        }

        void write(short s) throws IOException {
            out.write(s & 0xFF);
            out.write((s >> 8) & 0xFF);
            bytes += 2;
        }

        void close() throws IOException {
            if (closed) return;
            closed = true;
            out.flush();
            out.close();
            RandomAccessFile raf = new RandomAccessFile(file, "rw");
            try {
                raf.seek(0);
                raf.write(header(bytes));
            } finally {
                raf.close();
            }
        }

        private byte[] header(long dataBytes) {
            byte[] h = new byte[44];
            put(h, 0, "RIFF");
            putInt(h, 4, 36 + dataBytes);
            put(h, 8, "WAVE");
            put(h, 12, "fmt ");
            putInt(h, 16, 16);
            putShort(h, 20, 1);                       // PCM
            putShort(h, 22, 1);                       // 单声道
            putInt(h, 24, rate);
            putInt(h, 28, rate * 2);                  // byteRate
            putShort(h, 32, 2);                       // blockAlign
            putShort(h, 34, 16);                      // bitsPerSample
            put(h, 36, "data");
            putInt(h, 40, dataBytes);
            return h;
        }

        private static void put(byte[] h, int off, String s) {
            for (int i = 0; i < s.length(); i++) h[off + i] = (byte) s.charAt(i);
        }

        private static void putInt(byte[] h, int off, long v) {
            h[off] = (byte) (v & 0xFF);
            h[off + 1] = (byte) ((v >> 8) & 0xFF);
            h[off + 2] = (byte) ((v >> 16) & 0xFF);
            h[off + 3] = (byte) ((v >> 24) & 0xFF);
        }

        private static void putShort(byte[] h, int off, int v) {
            h[off] = (byte) (v & 0xFF);
            h[off + 1] = (byte) ((v >> 8) & 0xFF);
        }
    }

    private static void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isDirectory()) deleteDir(f);
                else //noinspection ResultOfMethodCallIgnored
                    f.delete();
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }
}
