package com.fro.xpresssim;

import java.nio.ByteBuffer;

final class Motion {
    static final int W = 88, H = 72;
    private static final int HW = W / 2, HH = H / 2;
    private static final int BX = 4, BY = 3;
    private float[] prev = new float[W * H], cur = new float[W * H];
    private float[] prevH = new float[HW * HH], curH = new float[HW * HH];
    private boolean has;
    final float[] out = new float[2];
    private final float[] vx = new float[BX * BY], vy = new float[BX * BY];
    private final float[] sv = new float[9];

    void reset() { has = false; }

    boolean push(ByteBuffer rgba) {
        double mean = 0;
        for (int i = 0; i < W * H; i++) {
            int o = i * 4;
            float l = 0.299f * (rgba.get(o) & 255) + 0.587f * (rgba.get(o + 1) & 255) + 0.114f * (rgba.get(o + 2) & 255);
            cur[i] = l;
            mean += l;
        }
        float m = (float) (mean / (W * H));
        for (int i = 0; i < W * H; i++) cur[i] -= m;
        for (int y = 0; y < HH; y++) for (int x = 0; x < HW; x++) {
            int a = (y * 2) * W + x * 2;
            curH[y * HW + x] = (cur[a] + cur[a + 1] + cur[a + W] + cur[a + W + 1]) * 0.25f;
        }
        boolean ok = false;
        if (has) {
            int n = 0;
            int mx = 6, my = 6;
            int bw = (W - 2 * mx) / BX, bh = (H - 2 * my) / BY;
            for (int by = 0; by < BY; by++) for (int bx = 0; bx < BX; bx++) {
                int x0 = mx + bx * bw, y0 = my + by * bh;
                int hx0 = x0 / 2, hy0 = y0 / 2, hbw = bw / 2, hbh = bh / 2;
                int cx = 0, cy = 0;
                float best = Float.MAX_VALUE;
                for (int dy = -5; dy <= 5; dy++) for (int dx = -5; dx <= 5; dx++) {
                    float s = sad(curH, prevH, HW, HH, hx0, hy0, hbw, hbh, dx, dy, best);
                    if (s < best) { best = s; cx = dx; cy = dy; }
                }
                cx *= 2; cy *= 2;
                float fb = Float.MAX_VALUE;
                int fx = cx, fy = cy;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    float s = sad(cur, prev, W, H, x0, y0, bw, bh, cx + dx, cy + dy, Float.MAX_VALUE);
                    sv[(dy + 1) * 3 + dx + 1] = s;
                    if (s < fb) { fb = s; fx = cx + dx; fy = cy + dy; }
                }
                float sx = 0f, sy = 0f;
                int ix = fx - cx + 1, iy = fy - cy + 1;
                if (ix == 1) sx = sub(sv[iy * 3], sv[iy * 3 + 1], sv[iy * 3 + 2]);
                if (iy == 1) sy = sub(sv[ix], sv[3 + ix], sv[6 + ix]);
                vx[n] = fx + sx;
                vy[n] = fy + sy;
                n++;
            }
            int bestC = -1;
            float bestMag = Float.MAX_VALUE, ox = 0f, oy = 0f;
            for (int i = 0; i < n; i++) {
                int c = 0;
                float sx2 = 0f, sy2 = 0f;
                for (int j = 0; j < n; j++) {
                    if (Math.abs(vx[j] - vx[i]) <= 0.8f && Math.abs(vy[j] - vy[i]) <= 0.8f) { c++; sx2 += vx[j]; sy2 += vy[j]; }
                }
                float mag = vx[i] * vx[i] + vy[i] * vy[i];
                if (c > bestC || (c == bestC && mag < bestMag)) { bestC = c; bestMag = mag; ox = sx2 / c; oy = sy2 / c; }
            }
            out[0] = ox;
            out[1] = oy;
            ok = true;
        }
        float[] t = prev; prev = cur; cur = t;
        t = prevH; prevH = curH; curH = t;
        has = true;
        return ok;
    }

    private static float sub(float l, float c, float r) {
        if (l == Float.MAX_VALUE || r == Float.MAX_VALUE) return 0f;
        float d = l - 2 * c + r;
        if (d <= 1e-6f) return 0f;
        float v = 0.5f * (l - r) / d;
        return Math.max(-0.5f, Math.min(0.5f, v));
    }

    private static float sad(float[] a, float[] b, int w, int h, int x0, int y0, int bw, int bh, int dx, int dy, float cut) {
        int sx0 = Math.max(x0, dx), sx1 = Math.min(x0 + bw, w + dx);
        int sy0 = Math.max(y0, dy), sy1 = Math.min(y0 + bh, h + dy);
        if (sx1 - sx0 < bw / 2 || sy1 - sy0 < bh / 2) return Float.MAX_VALUE;
        int n = (sx1 - sx0) * (sy1 - sy0);
        float lim = cut * n;
        float s = 0;
        for (int y = sy0; y < sy1; y++) {
            int ra = y * w, rb = (y - dy) * w - dx;
            for (int x = sx0; x < sx1; x++) s += Math.abs(a[ra + x] - b[rb + x]);
            if (s > lim) return Float.MAX_VALUE;
        }
        return s / n;
    }
}
