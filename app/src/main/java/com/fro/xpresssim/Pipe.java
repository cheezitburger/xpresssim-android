package com.fro.xpresssim;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Random;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

final class Pipe implements GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {
    private static final String TAG = "XpressSim";

    static final int LAYERS = 16;
    static final int[][] MODES = {{176, 144, 352, 288}, {320, 240, 640, 480}, {640, 480, 640, 480}};
    static final float[] MODE_FPS = {11f, 15f, 12f};
    static final float[] MODE_ASPECT = {11f / 9f, 4f / 3f, 4f / 3f};
    private int mode = 0;
    private volatile int modeReq = 0;
    private int ow = 176, oh = 144, hw = 352, hh = 288;
    private float aspect = 11f / 9f;
    private float frameDt = 1f / 11f;

    static final int[] MODE_RATE = {128000, 256000, 1500000};
    volatile float uiBri = 0f, uiCon = 1f, uiSat = 1f;
    volatile int uiRate = 128000;
    volatile float uiCA = 0f, uiHue = 0f, uiTemp = 0f;
    volatile float uiFps = -1f;
    volatile float uiShutter = 0f;

    float fpsEff() { return uiFps > 0f ? uiFps : MODE_FPS[mode]; }

    void setMode(int m) { if (rec == null) modeReq = m; }

    static final float CROP = 0.78f;
    static final float MARGIN = 1.2f;
    static final float READOUT = 0.075f;
    static final float TMAX = 0.090f;
    static final float AE_TAU = 0.6f;
    static final float[] QE = {0.90f, 1.0f, 0.85f};
    static final float VIG = 0.18f;
    static final float BLUR = 1.6f;
    static final float SHOT = 0.0004f;
    static final float READN = 0.0004f;
    static final float SHARP = 0.25f;
    static final float[] TS = {1.17f, 1.36f, 1.85f};
    static final float[] TBP = {0.13f, 0.11f, 0.205f};
    static final float TK = 0.04f;
    static final double P_CAP = 0.09;
    static final float U_MAX = 1.12f;
    static final float G_REF_R = 1.6f, G_REF_B = 2.4f;
    private volatile float wbR = G_REF_R, wbB = G_REF_B;
    private volatile boolean wbSeen;
    static final float FRAME_JIT = 0.04f;
    static final float START_STALL = 0.6f;
    static final double P_REF = (1.0 / 60.0) * 16.0 / (1.8 * 1.8);

    private final Context ctx;
    private GLSurfaceView view;

    private HandlerThread camThread;
    private Handler camH;
    private CameraDevice cam;
    private CameraCaptureSession session;
    private SurfaceTexture st;
    private Surface camSurface;
    private volatile boolean wantOpen;
    private volatile boolean stReady;
    private Size camSize;
    private Range<Integer> camFps;

    private volatile double phoneP = P_REF;
    private volatile float phoneAp = 1.8f;

    private int oesTex, histTex, fbo, sensTex, ispTex, outTex, vao;
    private int progCap, progSens, progIsp, progSharp, progShow, progSmall, smallTex;
    private final Motion motion = new Motion();
    private final float[] mv = new float[LAYERS * 2];
    private final ByteBuffer smallBuf = ByteBuffer.allocateDirect(Motion.W * Motion.H * 4).order(ByteOrder.nativeOrder());
    private float hmx = 1f, hmy = 1f;
    private final float[] layerZoom = new float[LAYERS];
    private float lastCapZoom = -1f;
    static final int ZOOM_STEPS = 8;
    private volatile int zoomStep;

    void zoomBy(int d) { zoomStep = Math.max(0, Math.min(ZOOM_STEPS, zoomStep + d)); }
    float zoom() { return 1f + zoomStep * 0.375f; }
    private final float[] stMat = new float[16];
    private final long[] layerT = new long[LAYERS];
    private int head = -1;
    private final float[] tiRel = new float[LAYERS];
    private long nextT;
    private long lastCamT;
    private double camDt = 1.0 / 30.0;
    private final Random rnd = new Random();
    private float ae = 1.0f;
    private int viewW = 1, viewH = 1;
    private ByteBuffer rb = ByteBuffer.allocateDirect(176 * 144 * 4).order(ByteOrder.nativeOrder());

    private volatile Recorder rec;
    private volatile boolean recRequested;
    private volatile boolean stopRequested;
    private long recStartT = -1;
    private boolean recFirstSent;

    Pipe(Context c) { ctx = c; }

    void attach(GLSurfaceView v) { view = v; }

    boolean isRecording() { return rec != null && !rec.isStopping(); }
    boolean isStopping() { Recorder r = rec; return r != null && r.isStopping(); }

    void toggleRecord() {
        Recorder r = rec;
        if (r == null) recRequested = true;
        else if (!r.isStopping()) stopRequested = true;
    }

    void stopRecordIfAny() {
        Recorder r = rec;
        if (r != null && !r.isStopping()) {
            r.stop();
        }
    }

    void openCamera() {
        wantOpen = true;
        if (stReady) startCamera();
    }

    void closeCamera() {
        wantOpen = false;
        final CameraCaptureSession s = session;
        final CameraDevice d = cam;
        session = null;
        cam = null;
        if (s != null) try { s.close(); } catch (Exception ignored) {}
        if (d != null) try { d.close(); } catch (Exception ignored) {}
        if (camThread != null) {
            camThread.quitSafely();
            camThread = null;
            camH = null;
        }
    }

    @SuppressLint("MissingPermission")
    private synchronized void startCamera() {
        if (cam != null || !wantOpen) return;
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            String id = null;
            for (String c : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) { id = c; break; }
            }
            if (id == null) id = cm.getCameraIdList()[0];
            final CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            camSize = pickSize(map.getOutputSizes(SurfaceTexture.class));
            Range<Integer>[] allFps = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            camFps = pickFps(allFps);
            nightFps = pickNightFps(allFps, camFps);
            float[] aps = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
            if (aps != null && aps.length > 0) phoneAp = aps[0];

            st.setDefaultBufferSize(camSize.getWidth(), camSize.getHeight());
            if (camSurface == null) camSurface = new Surface(st);

            camThread = new HandlerThread("cam");
            camThread.start();
            camH = new Handler(camThread.getLooper());
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    cam = d;
                    if (!wantOpen) { d.close(); cam = null; return; }
                    makeSession(d, ch);
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); cam = null; }
                @Override public void onError(CameraDevice d, int e) { Log.e(TAG, "cam error " + e); d.close(); cam = null; }
            }, camH);
        } catch (Exception e) {
            Log.e(TAG, "open", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void makeSession(final CameraDevice d, final CameraCharacteristics ch) {
        try {
            d.createCaptureSession(Collections.singletonList(camSurface), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    session = s;
                    try {
                        final CaptureRequest.Builder rb = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                        rb.addTarget(camSurface);
                        rb.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                        rb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                        rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, night ? nightFps : camFps);
                        rb.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                        int[] ois = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
                        if (ois != null) for (int m : ois) if (m == CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                            rb.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
                        Float minF = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
                        if (minF != null && minF > 0f) {
                            rb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                            rb.set(CaptureRequest.LENS_FOCUS_DISTANCE, Math.min(0.6f, minF));
                        } else {
                            rb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                        }
                        reqB = rb;
                        s.setRepeatingRequest(rb.build(), capCb = new CameraCaptureSession.CaptureCallback() {
                            @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult res) {
                                Long et = res.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                                Integer iso = res.get(CaptureResult.SENSOR_SENSITIVITY);
                                Float ap = res.get(CaptureResult.LENS_APERTURE);
                                android.hardware.camera2.params.RggbChannelVector cg = res.get(CaptureResult.COLOR_CORRECTION_GAINS);
                                if (cg != null) {
                                    float g = (cg.getGreenEven() + cg.getGreenOdd()) * 0.5f;
                                    if (g > 0f) {
                                        float rr = cg.getRed() / g, bl = cg.getBlue() / g;
                                        wbR = wbSeen ? wbR * 0.9f + rr * 0.1f : rr;
                                        wbB = wbSeen ? wbB * 0.9f + bl * 0.1f : bl;
                                        wbSeen = true;
                                    }
                                }
                                if (ap != null && ap > 0) phoneAp = ap;
                                if (et != null && iso != null && et > 0 && iso > 0) {
                                    double p = (et / 1e9) * (iso / 100.0) / (phoneAp * phoneAp);
                                    phoneP = phoneP * 0.7 + p * 0.3;
                                }
                            }
                        }, camH);
                    } catch (CameraAccessException | IllegalStateException e) {
                        Log.e(TAG, "req", e);
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) { Log.e(TAG, "camera session failed"); }
            }, camH);
        } catch (CameraAccessException e) {
            Log.e(TAG, "session", e);
        }
    }

    private static Size pickSize(Size[] s) {
        Size best = null;
        for (Size z : s) {
            if (z.getWidth() * 3 != z.getHeight() * 4) continue;
            if (z.getWidth() < 1280) continue;
            if (best == null || z.getWidth() < best.getWidth()) best = z;
        }
        if (best != null) return best;
        for (Size z : s) {
            if (best == null || Math.abs(z.getWidth() - 1280) < Math.abs(best.getWidth() - 1280)) best = z;
        }
        return best;
    }

    private static Range<Integer> pickNightFps(Range<Integer>[] rs, Range<Integer> dflt) {
        if (rs == null) return dflt;
        Range<Integer> best = dflt;
        for (Range<Integer> r : rs) {
            if (r.getLower() < best.getLower() || (r.getLower().equals(best.getLower()) && r.getUpper() > best.getUpper())) best = r;
        }
        return best;
    }

    private volatile CaptureRequest.Builder reqB;
    private volatile CameraCaptureSession.CaptureCallback capCb;
    private Range<Integer> nightFps;
    volatile boolean night;

    void setNight(boolean on) {
        night = on;
        final Handler h = camH;
        if (h == null) return;
        h.post(() -> {
            CameraCaptureSession s = session;
            CaptureRequest.Builder rb = reqB;
            if (s == null || rb == null || nightFps == null) return;
            try {
                rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, on ? nightFps : camFps);
                s.setRepeatingRequest(rb.build(), capCb, h);
            } catch (Exception e) {
                Log.e(TAG, "night", e);
            }
        });
    }

    private static Range<Integer> pickFps(Range<Integer>[] rs) {
        Range<Integer> best = null;
        if (rs == null) return new Range<>(30, 30);
        for (Range<Integer> r : rs) {
            if (best == null) { best = r; continue; }
            int u = r.getUpper(), bu = best.getUpper();
            boolean fixed = r.getLower().equals(r.getUpper()), bfixed = best.getLower().equals(best.getUpper());
            if (u > bu || (u == bu && fixed && !bfixed)) best = r;
        }
        return best;
    }

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig cfg) {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        oesTex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        histTex = sensTex = ispTex = outTex = 0;
        allocTargets(modeReq);
        smallTex = tex2d(Motion.W, Motion.H, GLES30.GL_NEAREST);

        GLES30.glGenFramebuffers(1, t, 0);
        fbo = t[0];
        GLES30.glGenVertexArrays(1, t, 0);
        vao = t[0];

        progCap = prog(Shaders.VS, Shaders.CAPTURE_HEAD_OES + Shaders.CAPTURE_BODY);
        progSens = prog(Shaders.VS, Shaders.SENSOR);
        progIsp = prog(Shaders.VS, Shaders.ISP);
        progSharp = prog(Shaders.VS, Shaders.SHARPEN);
        progShow = prog(Shaders.VS, Shaders.SHOW);
        progSmall = prog(Shaders.VS, Shaders.SMALL);
        motion.reset();
        java.util.Arrays.fill(mv, 0f);

        head = -1;
        nextT = 0;
        for (int i = 0; i < LAYERS; i++) layerT[i] = Long.MIN_VALUE;

        if (st != null) st.release();
        if (camSurface != null) { camSurface.release(); camSurface = null; }
        st = new SurfaceTexture(oesTex);
        st.setOnFrameAvailableListener(this);
        stReady = true;
        if (wantOpen) {
            closeCameraKeepWant();
            startCamera();
        }
    }

    private void closeCameraKeepWant() {
        boolean w = wantOpen;
        closeCamera();
        wantOpen = w;
    }

    private final float[] dispBuf = new float[128];
    private final double[] ptT = new double[LAYERS], ptX = new double[LAYERS], ptY = new double[LAYERS];
    private int dispLayer;
    private float dispT0, dispDt;

    private void buildDisp(long T, float texp) {
        int n = 0;
        int start = (head + 1) % LAYERS;
        for (int k = 0; k < LAYERS; k++) {
            int i = (start + k) % LAYERS;
            if (layerT[i] == Long.MIN_VALUE) continue;
            double t = (layerT[i] - T) / 1e9;
            if (n == 0) { ptX[0] = 0; ptY[0] = 0; }
            else { ptX[n] = ptX[n - 1] + mv[i * 2]; ptY[n] = ptY[n - 1] + mv[i * 2 + 1]; }
            ptT[n] = t;
            n++;
        }
        double target = -(READOUT * 0.5 + texp * 0.5);
        int bestK = 0, bestL = Math.max(head, 0);
        double bd = Double.MAX_VALUE;
        for (int k = 0, idx = 0; k < LAYERS; k++) {
            int i = (start + k) % LAYERS;
            if (layerT[i] == Long.MIN_VALUE) continue;
            double d = Math.abs(ptT[idx] - target);
            if (d < bd) { bd = d; bestK = idx; bestL = i; }
            idx++;
        }
        dispLayer = bestL;
        dispT0 = -(READOUT + texp) - 0.01f;
        dispDt = (0.01f - dispT0) / 63f;
        for (int k = 0; k < 64; k++) {
            double t = dispT0 + dispDt * k;
            double px, py;
            if (n < 2) { px = 0; py = 0; }
            else if (t <= ptT[0]) { px = ptX[0]; py = ptY[0]; }
            else if (t >= ptT[n - 1]) {
                double dt = ptT[n - 1] - ptT[n - 2];
                double f = dt > 1e-4 ? Math.min(3.0, (t - ptT[n - 1]) / dt) : 0;
                px = ptX[n - 1] + (ptX[n - 1] - ptX[n - 2]) * f;
                py = ptY[n - 1] + (ptY[n - 1] - ptY[n - 2]) * f;
            } else {
                int j = 0;
                while (j < n - 2 && ptT[j + 1] < t) j++;
                double f = (t - ptT[j]) / Math.max(1e-6, ptT[j + 1] - ptT[j]);
                px = ptX[j] + (ptX[j + 1] - ptX[j]) * f;
                py = ptY[j] + (ptY[j + 1] - ptY[j]) * f;
            }
            dispBuf[k * 2] = (float) (px - ptX[bestK]);
            dispBuf[k * 2 + 1] = (float) (py - ptY[bestK]);
        }
    }

    private void allocTargets(int m) {
        if (histTex != 0) GLES30.glDeleteTextures(4, new int[]{histTex, sensTex, ispTex, outTex}, 0);
        mode = m;
        ow = MODES[m][0]; oh = MODES[m][1]; hw = MODES[m][2]; hh = MODES[m][3];
        aspect = MODE_ASPECT[m];
        frameDt = 1f / MODE_FPS[m];
        rb = ByteBuffer.allocateDirect(ow * oh * 4).order(ByteOrder.nativeOrder());
        int[] t = new int[1];
        GLES30.glGenTextures(1, t, 0);
        histTex = t[0];
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, histTex);
        GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, 1, GLES30.GL_RGBA8, hw, hh, LAYERS);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        sensTex = tex2d(ow * 2, oh * 2, GLES30.GL_NEAREST);
        ispTex = tex2d(ow, oh, GLES30.GL_NEAREST);
        outTex = tex2d(ow, oh, GLES30.GL_NEAREST);
        head = -1;
        nextT = 0;
        for (int i = 0; i < LAYERS; i++) layerT[i] = Long.MIN_VALUE;
        motion.reset();
        java.util.Arrays.fill(mv, 0f);
    }

    private static int tex2d(int w, int h, int filter) {
        int[] t = new int[1];
        GLES30.glGenTextures(1, t, 0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0]);
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, w, h);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        return t[0];
    }

    private static int shader(int type, String src) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, src);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("shader: " + GLES30.glGetShaderInfoLog(s));
        return s;
    }

    private static int prog(String vs, String fs) {
        int p = GLES30.glCreateProgram();
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs));
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs));
        GLES30.glLinkProgram(p);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("link: " + GLES30.glGetProgramInfoLog(p));
        return p;
    }

    private static int u(int p, String n) { return GLES30.glGetUniformLocation(p, n); }

    @Override
    public void onSurfaceChanged(GL10 unused, int w, int h) {
        viewW = w;
        viewH = h;
    }

    @Override
    public void onFrameAvailable(SurfaceTexture s) {
        GLSurfaceView v = view;
        if (v != null) v.requestRender();
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        if (st == null) return;
        try {
            st.updateTexImage();
        } catch (Exception e) {
            return;
        }
        if (modeReq != mode && rec == null) allocTargets(modeReq);
        long ts = st.getTimestamp();
        if (ts == 0 || ts == lastCamT) { drawShow(); return; }
        if (lastCamT != 0) {
            double d = (ts - lastCamT) / 1e9;
            if (d > 0 && d < 0.5) camDt = camDt * 0.9 + d * 0.1;
        }
        lastCamT = ts;
        st.getTransformMatrix(stMat);
        capture(ts);

        handleRecordRequests(ts);

        if (nextT == 0 || ts - nextT > 500_000_000L) nextT = ts;
        while (ts >= nextT) {
            long T = nextT;
            renderOutput(T);
            double dt = (1.0 / fpsEff()) * (1.0 + FRAME_JIT * rnd.nextGaussian());
            nextT = T + (long) (dt * 1e9);
        }
        drawShow();
    }

    private void handleRecordRequests(long camTs) {
        if (recRequested) {
            recRequested = false;
            try {
                Recorder r = new Recorder(ctx, this::onRecorderDone, ow, oh, mode, fpsEff(), uiRate);
                r.start();
                rec = r;
                recStartT = -1;
                recFirstSent = false;
            } catch (Exception e) {
                Log.e(TAG, "rec", e);
            }
        }
        if (stopRequested) {
            stopRequested = false;
            Recorder r = rec;
            if (r != null) r.stop();
        }
    }

    private void onRecorderDone() {
        rec = null;
    }

    private void capture(long ts) {
        head = (head + 1) % LAYERS;
        layerT[head] = ts;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
        GLES30.glFramebufferTextureLayer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, histTex, 0, head);
        GLES30.glViewport(0, 0, hw, hh);
        GLES30.glUseProgram(progCap);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES30.glUniform1i(u(progCap, "uCam"), 0);
        GLES30.glUniformMatrix4fv(u(progCap, "uST"), 1, false, stMat, 0);
        float a = camSize == null ? 4f / 3f : (float) camSize.getWidth() / camSize.getHeight();
        float z = zoom();
        layerZoom[head] = z;
        if (z != lastCapZoom) { motion.reset(); lastCapZoom = z; }
        float cx = CROP * Math.min(1f, aspect / a) / z, cy = CROP * Math.min(1f, a / aspect) / z;
        float mx = Math.min(1f, cx * MARGIN), my = Math.min(1f, cy * MARGIN);
        hmx = mx / cx;
        hmy = my / cy;
        GLES30.glUniform2f(u(progCap, "uCrop"), mx, my);
        GLES30.glUniform2f(u(progCap, "uStep"), 0.25f * mx / hw, 0.25f * my / hh);
        GLES30.glBindVertexArray(vao);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);

        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, smallTex, 0);
        GLES30.glViewport(0, 0, Motion.W, Motion.H);
        GLES30.glUseProgram(progSmall);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, histTex);
        GLES30.glUniform1i(u(progSmall, "uHist"), 0);
        GLES30.glUniform1f(u(progSmall, "uL"), head);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
        smallBuf.clear();
        GLES30.glReadPixels(0, 0, Motion.W, Motion.H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, smallBuf);
        if (motion.push(smallBuf)) {
            mv[head * 2] = motion.out[0] / Motion.W * hmx;
            mv[head * 2 + 1] = motion.out[1] / Motion.H * hmy;
        } else {
            mv[head * 2] = 0f;
            mv[head * 2 + 1] = 0f;
        }
    }

    private void renderOutput(long T) {
        double pp = Math.max(1e-6, phoneP);
        double uT = night ? U_MAX * 2.2 : U_MAX * Math.min(1.0, P_CAP / pp);
        double kk = 1.0 - Math.exp(-frameDt / AE_TAU);
        ae = (float) Math.exp(Math.log(Math.max(1e-4, ae)) * (1 - kk) + Math.log(uT) * kk);
        float texp = (float) Math.max(0.002, Math.min(TMAX, TMAX * pp / P_CAP));
        float gain = (float) Math.max(1.0, pp / P_CAP);
        float scale = ae;
        int taps = 1;
        float sh = uiShutter;
        if (sh > 0f) {
            scale *= Math.max(0.05f, Math.min(64f, sh / texp));
            texp = sh;
            taps = 8;
        }

        for (int i = 0; i < LAYERS; i++) {
            tiRel[i] = layerT[i] == Long.MIN_VALUE ? -1e6f : (float) ((layerT[i] - T) / 1e9);
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, sensTex, 0);
        GLES30.glViewport(0, 0, ow * 2, oh * 2);
        GLES30.glUseProgram(progSens);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, histTex);
        GLES30.glUniform1i(u(progSens, "uHist"), 0);
        GLES30.glUniform1fv(u(progSens, "uTi"), LAYERS, tiRel, 0);
        GLES30.glUniform1f(u(progSens, "uReadout"), READOUT);
        GLES30.glUniform1i(u(progSens, "uMH"), oh * 2);
        GLES30.glUniform1f(u(progSens, "uTexp"), texp);
        GLES30.glUniform1i(u(progSens, "uTaps"), taps);
        GLES30.glUniform1f(u(progSens, "uScale"), scale);
        GLES30.glUniform1f(u(progSens, "uGain"), gain);
        GLES30.glUniform1f(u(progSens, "uShot"), SHOT);
        GLES30.glUniform1f(u(progSens, "uRead"), READN);
        GLES30.glUniform1f(u(progSens, "uSeed"), rnd.nextFloat() * 997f);
        GLES30.glUniform1f(u(progSens, "uVig"), VIG);
        GLES30.glUniform1f(u(progSens, "uBlur"), BLUR);
        GLES30.glUniform1i(u(progSens, "uNewest"), Math.max(head, 0));
        buildDisp(T, texp);
        GLES30.glUniform1i(u(progSens, "uLayer"), dispLayer);
        GLES30.glUniform1f(u(progSens, "uCA"), uiCA);
        GLES30.glUniform2fv(u(progSens, "uDisp"), 64, dispBuf, 0);
        GLES30.glUniform1f(u(progSens, "uD0"), dispT0);
        GLES30.glUniform1f(u(progSens, "uDdt"), dispDt);
        GLES30.glUniform2fv(u(progSens, "uMv"), LAYERS, mv, 0);
        float[] lz = new float[LAYERS];
        for (int i = 0; i < LAYERS; i++) lz[i] = layerZoom[i] > 0f ? layerZoom[i] : 1f;
        GLES30.glUniform1fv(u(progSens, "uZ"), LAYERS, lz, 0);
        GLES30.glUniform1f(u(progSens, "uZc"), layerZoom[Math.max(head, 0)] > 0f ? layerZoom[Math.max(head, 0)] : 1f);
        GLES30.glUniform2f(u(progSens, "uHm"), hmx, hmy);
        GLES30.glUniform1f(u(progSens, "uDt"), (float) camDt);
        GLES30.glUniform3f(u(progSens, "uQe"), QE[0], QE[1], QE[2]);
        float castR = Math.max(0.4f, Math.min(2.5f, G_REF_R / Math.max(0.1f, wbR)));
        float castB = Math.max(0.4f, Math.min(2.5f, G_REF_B / Math.max(0.1f, wbB)));
        GLES30.glUniform3f(u(progSens, "uCast"), castR, 1f, castB);
        GLES30.glBindVertexArray(vao);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);

        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, ispTex, 0);
        GLES30.glViewport(0, 0, ow, oh);
        GLES30.glUseProgram(progIsp);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sensTex);
        GLES30.glUniform1i(u(progIsp, "uM"), 0);
        GLES30.glUniform3f(u(progIsp, "uS"), TS[0], TS[1], TS[2]);
        GLES30.glUniform3f(u(progIsp, "uBp"), TBP[0], TBP[1], TBP[2]);
        GLES30.glUniform1f(u(progIsp, "uK"), TK);
        GLES30.glUniform3f(u(progIsp, "uQe"), QE[0], QE[1], QE[2]);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);

        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, outTex, 0);
        GLES30.glUseProgram(progSharp);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ispTex);
        GLES30.glUniform1i(u(progSharp, "uI"), 0);
        GLES30.glUniform1f(u(progSharp, "uAmt"), SHARP);
        GLES30.glUniform1f(u(progSharp, "uBri"), uiBri);
        GLES30.glUniform1f(u(progSharp, "uCon"), uiCon);
        GLES30.glUniform1f(u(progSharp, "uSat"), uiSat);
        GLES30.glUniform1f(u(progSharp, "uHue"), uiHue);
        GLES30.glUniform1f(u(progSharp, "uTemp"), uiTemp);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);

        rb.clear();
        GLES30.glReadPixels(0, 0, ow, oh, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, rb);

        Recorder r = rec;
        if (r != null && !r.isStopping()) {
            if (recStartT < 0) recStartT = T;
            double rel = (T - recStartT) / 1e9;
            boolean send = !recFirstSent || rel >= START_STALL;
            if (send) {
                recFirstSent = true;
                byte[] copy = new byte[ow * oh * 4];
                rb.position(0);
                rb.get(copy);
                r.pushVideo(copy, (T - recStartT) / 1000L);
            }
        }
    }

    private void drawShow() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, viewW, viewH);
        GLES30.glClearColor(0f, 0f, 0f, 1f);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        int vh = viewH, vw = viewH * 11 / 9;
        if (vw > viewW) { vw = viewW; vh = viewW * 9 / 11; }
        GLES30.glViewport((viewW - vw) / 2, (viewH - vh) / 2, vw, vh);
        GLES30.glUseProgram(progShow);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outTex);
        GLES30.glUniform1i(u(progShow, "uT"), 0);
        GLES30.glBindVertexArray(vao);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
    }
}
