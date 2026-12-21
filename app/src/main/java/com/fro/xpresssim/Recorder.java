package com.fro.xpresssim;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

final class Recorder {
    interface Done { void done(); }

    private static final String TAG = "XpressSim";
    private final int W, H, mode;
    private final float fps;

    private final Context ctx;
    private final Done cb;
    private final String name;
    private Uri uri;
    private ParcelFileDescriptor pfd;
    private MediaMuxer mux;
    private MediaCodec venc, aenc;
    private int vTrack = -1, aTrack = -1;
    private boolean muxStarted;
    private boolean audioOn;
    private final ArrayList<Object[]> pending = new ArrayList<>();
    private final ArrayBlockingQueue<Object[]> vq = new ArrayBlockingQueue<>(6);
    private volatile boolean stopping;
    private final long pressNs = System.nanoTime();
    private Thread vThread, aThread;
    private AudioRecord ar;

    private final int rate;

    Recorder(Context c, Done d, int w, int h, int mode, float fps, int rate) {
        W = w; H = h; this.mode = mode; this.fps = fps; this.rate = rate;
        ctx = c;
        cb = d;
        SharedPreferences sp = c.getSharedPreferences("xs", Context.MODE_PRIVATE);
        int n = sp.getInt("n", 0) + 1;
        sp.edit().putInt("n", n).apply();
        name = String.format(Locale.US, "Wideo%04d.3gp", n);
    }

    boolean isStopping() { return stopping; }

    void start() throws Exception {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
        cv.put(MediaStore.Video.Media.MIME_TYPE, "video/3gpp");
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/XpressSim");
        cv.put(MediaStore.Video.Media.IS_PENDING, 1);
        ContentResolver cr = ctx.getContentResolver();
        uri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
        if (uri == null) throw new Exception("mediastore insert failed");
        pfd = cr.openFileDescriptor(uri, "rw");
        mux = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP);

        venc = makeVideo();
        audioOn = makeAudio();

        vThread = new Thread(this::videoLoop, "venc");
        vThread.start();
        if (audioOn) {
            aThread = new Thread(this::audioLoop, "aenc");
            aThread.start();
        }
    }

    private MediaCodec makeVideo() throws Exception {
        String[] mimes = mode == 0
                ? new String[]{MediaFormat.MIMETYPE_VIDEO_H263, MediaFormat.MIMETYPE_VIDEO_MPEG4, MediaFormat.MIMETYPE_VIDEO_AVC}
                : new String[]{MediaFormat.MIMETYPE_VIDEO_MPEG4, MediaFormat.MIMETYPE_VIDEO_AVC};
        Exception last = null;
        for (String m : mimes) {
            MediaCodec c = null;
            try {
                c = MediaCodec.createEncoderByType(m);
                MediaFormat f = MediaFormat.createVideoFormat(m, W, H);
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                f.setInteger(MediaFormat.KEY_BIT_RATE, rate);
                f.setInteger(MediaFormat.KEY_FRAME_RATE, Math.round(fps));
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 4);
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                c.start();
                return c;
            } catch (Exception e) {
                last = e;
                if (c != null) try { c.release(); } catch (Exception ignored) {}
            }
        }
        throw new Exception("no video encoder: " + (last == null ? "" : last.getMessage()));
    }

    @SuppressLint("MissingPermission")
    private boolean makeAudio() {
        try {
            int min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) return false;
            ar = new AudioRecord(MediaRecorder.AudioSource.MIC, 48000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 48000 / 5 * 2));
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) { ar.release(); ar = null; return false; }
            MediaCodec c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AMR_NB);
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AMR_NB, 8000, 1);
            f.setInteger(MediaFormat.KEY_BIT_RATE, 12200);
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            c.start();
            aenc = c;
            return true;
        } catch (Exception e) {
            Log.e(TAG, "audio", e);
            if (ar != null) { ar.release(); ar = null; }
            return false;
        }
    }

    void pushVideo(byte[] rgba, long ptsUs) {
        if (stopping) return;
        vq.offer(new Object[]{rgba, ptsUs});
    }

    void stop() {
        if (stopping) return;
        stopping = true;
        new Thread(this::finish, "rec-stop").start();
    }

    private void videoLoop() {
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        long lastPts = -1;
        try {
            while (true) {
                Object[] fr = vq.poll(20, TimeUnit.MILLISECONDS);
                if (fr == null) {
                    if (stopping) break;
                    drain(venc, bi, true, false);
                    continue;
                }
                byte[] px = (byte[]) fr[0];
                long pts = (Long) fr[1];
                if (pts <= lastPts) pts = lastPts + 1000;
                lastPts = pts;
                int idx = -1;
                for (int i = 0; i < 50 && idx < 0; i++) {
                    idx = venc.dequeueInputBuffer(10000);
                    if (idx < 0) drain(venc, bi, true, false);
                }
                if (idx < 0) continue;
                Image img = venc.getInputImage(idx);
                if (img != null) {
                    fillYuv(img, px);
                } else {
                    ByteBuffer b = venc.getInputBuffer(idx);
                    fillI420(b, px);
                }
                venc.queueInputBuffer(idx, 0, W * H * 3 / 2, pts, 0);
                drain(venc, bi, true, false);
            }
            int idx = venc.dequeueInputBuffer(100000);
            if (idx >= 0) venc.queueInputBuffer(idx, 0, 0, lastPts + 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(venc, bi, true, true);
        } catch (Exception e) {
            Log.e(TAG, "venc loop", e);
        }
    }

    private static int clamp8(double v) { return v < 0 ? 0 : v > 255 ? 255 : (int) (v + 0.5); }

    private void fillYuv(Image img, byte[] px) {
        Image.Plane[] p = img.getPlanes();
        ByteBuffer yb = p[0].getBuffer(), ub = p[1].getBuffer(), vb = p[2].getBuffer();
        int yrs = p[0].getRowStride(), yps = p[0].getPixelStride();
        int urs = p[1].getRowStride(), ups = p[1].getPixelStride();
        int vrs = p[2].getRowStride(), vps = p[2].getPixelStride();
        for (int y = 0; y < H; y++) {
            int sy = H - 1 - y;
            for (int x = 0; x < W; x++) {
                int o = (sy * W + x) * 4;
                int r = px[o] & 255, g = px[o + 1] & 255, b = px[o + 2] & 255;
                yb.put(y * yrs + x * yps, (byte) clamp8(16 + (65.481 * r + 128.553 * g + 24.966 * b) / 255.0));
            }
        }
        for (int y = 0; y < H / 2; y++) {
            for (int x = 0; x < W / 2; x++) {
                double r = 0, g = 0, b = 0;
                for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) {
                    int sy = H - 1 - (y * 2 + dy);
                    int o = (sy * W + x * 2 + dx) * 4;
                    r += px[o] & 255; g += px[o + 1] & 255; b += px[o + 2] & 255;
                }
                r /= 4 * 255.0; g /= 4 * 255.0; b /= 4 * 255.0;
                ub.put(y * urs + x * ups, (byte) clamp8(128 + (-37.797 * r - 74.203 * g + 112.0 * b)));
                vb.put(y * vrs + x * vps, (byte) clamp8(128 + (112.0 * r - 93.786 * g - 18.214 * b)));
            }
        }
    }

    private void fillI420(ByteBuffer out, byte[] px) {
        byte[] yuv = new byte[W * H * 3 / 2];
        int uo = W * H, vo = uo + W * H / 4;
        for (int y = 0; y < H; y++) {
            int sy = H - 1 - y;
            for (int x = 0; x < W; x++) {
                int o = (sy * W + x) * 4;
                int r = px[o] & 255, g = px[o + 1] & 255, b = px[o + 2] & 255;
                yuv[y * W + x] = (byte) clamp8(16 + (65.481 * r + 128.553 * g + 24.966 * b) / 255.0);
                if ((y & 1) == 0 && (x & 1) == 0) {
                    double rr = r / 255.0, gg = g / 255.0, bb = b / 255.0;
                    yuv[uo + (y / 2) * (W / 2) + x / 2] = (byte) clamp8(128 + (-37.797 * rr - 74.203 * gg + 112.0 * bb));
                    yuv[vo + (y / 2) * (W / 2) + x / 2] = (byte) clamp8(128 + (112.0 * rr - 93.786 * gg - 18.214 * bb));
                }
            }
        }
        out.clear();
        out.put(yuv, 0, Math.min(yuv.length, out.remaining()));
    }

    private void audioLoop() {
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        short[] in = new short[960];
        float[] lp = new float[160];
        Mic mic = new Mic();
        long samples8k = 0;
        long startUs = -1;
        try {
            ar.startRecording();
            while (!stopping) {
                int n = ar.read(in, 0, in.length);
                if (n <= 0) continue;
                if (startUs < 0) startUs = Math.max(0, (System.nanoTime() - pressNs) / 1000);
                int m = mic.process(in, n, lp);
                if (m <= 0) continue;
                byte[] pcm = new byte[m * 2];
                for (int i = 0; i < m; i++) {
                    int s = Math.round(lp[i] * 32767f);
                    if (s > 32767) s = 32767;
                    if (s < -32768) s = -32768;
                    pcm[i * 2] = (byte) s;
                    pcm[i * 2 + 1] = (byte) (s >> 8);
                }
                long pts = startUs + samples8k * 1000000L / 8000;
                samples8k += m;
                feed(aenc, bi, pcm, pts);
            }
            ar.stop();
            int idx = aenc.dequeueInputBuffer(100000);
            if (idx >= 0) aenc.queueInputBuffer(idx, 0, 0, startUs + samples8k * 1000000L / 8000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(aenc, bi, false, true);
        } catch (Exception e) {
            Log.e(TAG, "aenc loop", e);
        }
    }

    private void feed(MediaCodec c, MediaCodec.BufferInfo bi, byte[] pcm, long pts) {
        int off = 0;
        while (off < pcm.length) {
            int idx = c.dequeueInputBuffer(10000);
            if (idx < 0) { drain(c, bi, false, false); continue; }
            ByteBuffer b = c.getInputBuffer(idx);
            b.clear();
            int len = Math.min(b.remaining(), pcm.length - off);
            b.put(pcm, off, len);
            long p = pts + (off / 2) * 1000000L / 8000;
            c.queueInputBuffer(idx, 0, len, p, 0);
            off += len;
            drain(c, bi, false, false);
        }
    }

    private void drain(MediaCodec c, MediaCodec.BufferInfo bi, boolean video, boolean untilEos) {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (true) {
            int idx = c.dequeueOutputBuffer(bi, untilEos ? 10000 : 0);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!untilEos || System.nanoTime() > deadline) return;
                continue;
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                addTrack(c.getOutputFormat(), video);
                continue;
            }
            if (idx < 0) continue;
            ByteBuffer ob = c.getOutputBuffer(idx);
            boolean eos = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            if ((bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bi.size > 0 && ob != null) {
                write(video, ob, bi);
            }
            c.releaseOutputBuffer(idx, false);
            if (eos) return;
        }
    }

    private synchronized void addTrack(MediaFormat f, boolean video) {
        if (video && vTrack < 0) vTrack = mux.addTrack(f);
        if (!video && aTrack < 0) aTrack = mux.addTrack(f);
        if (!muxStarted && vTrack >= 0 && (aTrack >= 0 || !audioOn)) {
            mux.start();
            muxStarted = true;
            for (Object[] p : pending) {
                boolean v = (Boolean) p[0];
                MediaCodec.BufferInfo b = (MediaCodec.BufferInfo) p[2];
                mux.writeSampleData(v ? vTrack : aTrack, ByteBuffer.wrap((byte[]) p[1]), b);
            }
            pending.clear();
        }
    }

    private synchronized void write(boolean video, ByteBuffer ob, MediaCodec.BufferInfo bi) {
        ob.position(bi.offset);
        ob.limit(bi.offset + bi.size);
        if (muxStarted) {
            mux.writeSampleData(video ? vTrack : aTrack, ob, bi);
        } else {
            byte[] copy = new byte[bi.size];
            ob.get(copy);
            MediaCodec.BufferInfo b = new MediaCodec.BufferInfo();
            b.set(0, bi.size, bi.presentationTimeUs, bi.flags);
            pending.add(new Object[]{video, copy, b});
        }
    }

    private void finish() {
        try {
            if (vThread != null) vThread.join(5000);
            if (aThread != null) aThread.join(5000);
        } catch (InterruptedException ignored) {}
        boolean ok;
        synchronized (this) {
            ok = muxStarted;
        }
        try { venc.stop(); } catch (Exception ignored) {}
        try { venc.release(); } catch (Exception ignored) {}
        if (aenc != null) { try { aenc.stop(); } catch (Exception ignored) {} try { aenc.release(); } catch (Exception ignored) {} }
        if (ar != null) try { ar.release(); } catch (Exception ignored) {}
        try {
            if (ok) mux.stop();
        } catch (Exception e) {
            Log.e(TAG, "mux stop", e);
            ok = false;
        }
        try { mux.release(); } catch (Exception ignored) {}
        try { pfd.close(); } catch (Exception ignored) {}
        ContentResolver cr = ctx.getContentResolver();
        if (ok) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
        } else {
            try { cr.delete(uri, null, null); } catch (Exception ignored) {}
        }
        cb.done();
    }

    static final class Mic {
        private final Random rnd = new Random();
        private float hp1x, hp1y, hp2x, hp2y;
        private final float hpA;
        private final Biquad lp1 = Biquad.lowpass(48000, 3400, 0.5412f);
        private final Biquad lp2 = Biquad.lowpass(48000, 3400, 1.3066f);
        private int phase;

        Mic() {
            double rc = 1.0 / (2 * Math.PI * 150.0);
            hpA = (float) (rc / (rc + 1.0 / 48000.0));
        }

        int process(short[] in, int n, float[] out) {
            int m = 0;
            for (int i = 0; i < n; i++) {
                float x = in[i] / 32768f;
                float y1 = hpA * (hp1y + x - hp1x);
                hp1x = x; hp1y = y1;
                float y2 = hpA * (hp2y + y1 - hp2x);
                hp2x = y1; hp2y = y2;
                float l = lp2.run(lp1.run(y2));
                if (phase == 0 && m < out.length) {
                    float v = l * 10f;
                    float a = Math.abs(v);
                    if (a > 0.7f) v = Math.signum(v) * (0.7f + 0.3f * (float) Math.tanh((a - 0.7f) / 0.3f));
                    v += (float) rnd.nextGaussian() * 0.00018f;
                    out[m++] = v;
                }
                phase = (phase + 1) % 6;
            }
            return m;
        }
    }

    static final class Biquad {
        final float b0, b1, b2, a1, a2;
        float z1, z2;

        Biquad(float b0, float b1, float b2, float a1, float a2) {
            this.b0 = b0; this.b1 = b1; this.b2 = b2; this.a1 = a1; this.a2 = a2;
        }

        static Biquad lowpass(double fs, double fc, double q) {
            double w = 2 * Math.PI * fc / fs, c = Math.cos(w), s = Math.sin(w), al = s / (2 * q);
            double a0 = 1 + al;
            return new Biquad((float) ((1 - c) / 2 / a0), (float) ((1 - c) / a0), (float) ((1 - c) / 2 / a0),
                    (float) (-2 * c / a0), (float) ((1 - al) / a0));
        }

        float run(float x) {
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }
}
