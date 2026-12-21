package com.fro.xpresssim;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

public class MainActivity extends Activity {
    private GLSurfaceView gl;
    private Pipe pipe;
    private Button rec, menu;
    private LinearLayout panel;
    private ScrollView scroll;
    private Spinner res;
    private SeekBar rate;
    private TextView rateLabel, fpsLabel;
    private SeekBar fps;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean resumed;
    private ScaleGestureDetector pinch;
    private float pinchAcc = 1f;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean r = pipe.isRecording(), s = pipe.isStopping();
            rec.setText(s ? "Saving" : r ? "Rec ●" : "Rec");
            rec.setEnabled(!s);
            res.setEnabled(!r && !s);
            rate.setEnabled(!r && !s);
            fps.setEnabled(!r && !s);
            ui.postDelayed(this, 250);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        pipe = new Pipe(this);
        gl = new GLSurfaceView(this);
        gl.setEGLContextClientVersion(3);
        gl.setPreserveEGLContextOnPause(true);
        gl.setRenderer(pipe);
        gl.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        pipe.attach(gl);
        pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { pinchAcc = 1f; return true; }
            @Override public boolean onScale(ScaleGestureDetector d) {
                pinchAcc *= d.getScaleFactor();
                while (pinchAcc > 1.15f) { pipe.zoomBy(1); pinchAcc /= 1.15f; }
                while (pinchAcc < 1f / 1.15f) { pipe.zoomBy(-1); pinchAcc *= 1.15f; }
                return true;
            }
        });
        gl.setOnTouchListener((v, e) -> { pinch.onTouchEvent(e); return true; });
        root.addView(gl, new FrameLayout.LayoutParams(-1, -1));

        rec = new Button(this);
        rec.setText("Rec");
        rec.setOnClickListener(v -> pipe.toggleRecord());
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, 16, 16);
        root.addView(rec, lp);

        menu = new Button(this);
        menu.setText("Settings");
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        mlp.setMargins(0, 16, 16, 0);
        root.addView(menu, mlp);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(220, 30, 30, 30));
        panel.setPadding(24, 16, 24, 16);
        scroll = new ScrollView(this);
        scroll.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        scroll.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(260), -1, Gravity.TOP | Gravity.END);
        plp.setMargins(0, dp(64), 16, dp(72));
        root.addView(scroll, plp);
        menu.setOnClickListener(v -> scroll.setVisibility(scroll.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));

        Switch nightSw = new Switch(this);
        nightSw.setText("Night mode");
        nightSw.setOnCheckedChangeListener((v, on) -> pipe.setNight(on));
        panel.addView(nightSw);

        panel.addView(label("Resolution"));
        res = new Spinner(this);
        String[] names = new String[Pipe.MODES.length];
        for (int i = 0; i < names.length; i++) names[i] = Pipe.MODES[i][0] + "x" + Pipe.MODES[i][1];
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        res.setAdapter(ad);
        panel.addView(res);

        final TextView bl = label("Brightness");
        panel.addView(bl);
        panel.addView(slider(100, 50, p -> pipe.uiBri = (p - 50) / 100f));
        panel.addView(label("Saturation"));
        panel.addView(slider(200, 100, p -> pipe.uiSat = p / 100f));
        panel.addView(label("Contrast"));
        panel.addView(slider(200, 100, p -> pipe.uiCon = p / 100f));

        panel.addView(label("Chromatic aberration"));
        panel.addView(slider(100, 0, p -> pipe.uiCA = p / 100f * 0.03f));
        panel.addView(label("Hue"));
        panel.addView(slider(360, 180, p -> pipe.uiHue = (float) Math.toRadians(p - 180)));
        panel.addView(label("Temp"));
        panel.addView(slider(200, 100, p -> pipe.uiTemp = (p - 100) / 100f));

        final float[] shutters = {0f, 1f / 1000, 1f / 500, 1f / 250, 1f / 125, 1f / 60, 1f / 30, 1f / 15, 1f / 11, 1f / 8, 1f / 4, 1f / 2, 1f};
        final String[] shNames = {"Auto", "1/1000", "1/500", "1/250", "1/125", "1/60", "1/30", "1/15", "1/11", "1/8", "1/4", "1/2", "1s"};
        final TextView shL = label("Shutter (Auto)");
        panel.addView(shL);
        panel.addView(slider(shutters.length - 1, 0, p -> {
            pipe.uiShutter = shutters[p];
            shL.setText("Shutter (" + shNames[p] + ")");
        }));

        fpsLabel = label("Framerate");
        panel.addView(fpsLabel);
        fps = slider(25, 6, p -> {
            pipe.uiFps = 5 + p;
            fpsLabel.setText("Framerate (" + (5 + p) + " fps)");
        });
        panel.addView(fps);

        rateLabel = label("Bitrate");
        panel.addView(rateLabel);
        rate = slider(1968, 96, p -> {
            int kbps = 32 + p;
            pipe.uiRate = kbps * 1000;
            rateLabel.setText(String.format(Locale.US, "Bitrate (%d kbps)", kbps));
        });
        panel.addView(rate);

        res.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> a, View v, int pos, long id) {
                pipe.setMode(pos);
                rate.setProgress(Pipe.MODE_RATE[pos] / 1000 - 32);
                fps.setProgress(Math.round(Pipe.MODE_FPS[pos]) - 5);
            }
            @Override public void onNothingSelected(AdapterView<?> a) {}
        });

        setContentView(root);

        if (!hasPerms()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
        }
    }

    interface OnVal { void set(int p); }

    private SeekBar slider(int max, int start, OnVal cb) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { cb.set(p); }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        s.setProgress(start);
        cb.set(start);
        return s;
    }

    private TextView label(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setPadding(0, 12, 0, 0);
        return v;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private boolean hasPerms() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (hasPerms() && resumed) pipe.openCamera();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        gl.onResume();
        if (hasPerms()) pipe.openCamera();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(tick);
        pipe.stopRecordIfAny();
        pipe.closeCamera();
        gl.onPause();
        super.onPause();
    }

    @Override
    public boolean onKeyDown(int k, KeyEvent e) {
        if (k == KeyEvent.KEYCODE_VOLUME_UP) {
            if (e.getRepeatCount() == 0) pipe.zoomBy(1);
            return true;
        }
        if (k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_CAMERA) {
            if (e.getRepeatCount() == 0) pipe.toggleRecord();
            return true;
        }
        return super.onKeyDown(k, e);
    }
}
