package com.pocostretch;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Draws a custom crosshair in the middle of the screen. The window is click-through
 * (never takes touches or focus), so it cannot get in the way of the game's own controls.
 *
 * Needs the "Display over other apps" permission. It removes itself when the H2B session ends
 * (the PID file is gone), or after 5 s when started as a preview.
 *
 * Extras: "preview" (boolean), "xstretch" (float, how much the stretched picture widens things
 * horizontally; the crosshair is drawn narrower by the same amount so a circle stays a circle).
 */
public class CrosshairService extends Service {
    static final String[] STYLE_NAMES = {"Dot", "Cross", "Circle", "Cross + dot"};
    static final String[] COLOR_NAMES = {"Red", "Green", "Cyan", "Yellow", "White"};
    static final int[] COLORS = {0xFFFF3B3B, 0xFF35F2A0, 0xFF00E5FF, 0xFFFFE23B, 0xFFFFFFFF};
    static final int[] OPACITY = {50, 75, 100};

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View view;
    private volatile boolean polling = true;
    private int misses = 0;
    private long startedAt;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        boolean preview = intent != null && intent.getBooleanExtra("preview", false);
        float xs = intent == null ? 1f : intent.getFloatExtra("xstretch", 1f);
        removeView();
        if (!addView(xs)) { stopSelf(); return START_NOT_STICKY; }
        startedAt = System.currentTimeMillis();
        main.removeCallbacksAndMessages(null);
        if (preview) main.postDelayed(this::stopSelf, 5000);
        else watchSession();
        return START_NOT_STICKY;
    }

    private boolean addView(float xstretch) {
        try {
            SharedPreferences p = getSharedPreferences("settings", MODE_PRIVATE);
            int style = clamp(p.getInt("xhStyle", 3), 0, STYLE_NAMES.length - 1);
            int sizeDp = clamp(p.getInt("xhSizeDp", 26), 8, 120);     // overall diameter
            int thick = clamp(p.getInt("xhThick", 2), 1, 8);
            int color = COLORS[clamp(p.getInt("xhColor", 0), 0, COLORS.length - 1)];
            int alpha = OPACITY[clamp(p.getInt("xhAlpha", 2), 0, OPACITY.length - 1)];
            float d = getResources().getDisplayMetrics().density;
            int box = Math.round((sizeDp + 2 * thick + 8) * d);

            view = new CrosshairView(this, style, sizeDp * d, thick, color, alpha, xstretch);
            wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    box, box,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            lp.setTitle("H2B crosshair");
            wm.addView(view, lp);
            return true;
        } catch (Throwable e) {
            android.util.Log.e("PocoStretch", "crosshair failed", e);
            view = null;
            return false;
        }
    }

    private void removeView() {
        try { if (wm != null && view != null) wm.removeView(view); } catch (Throwable ignored) { }
        view = null;
    }

    /** Checks every 4 s (off the main thread) that the H2B session is still running. */
    private void watchSession() {
        polling = true;
        new Thread(() -> {
            while (polling) {
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
                if (System.currentTimeMillis() - startedAt < 8000) continue;      // grace after start
                String out = MainActivity.shell("[ -f " + StretchService.PID + " ] && echo ON");
                if (out.contains("ON")) misses = 0;
                else if (++misses >= 2) { main.post(this::stopSelf); return; }
            }
        }).start();
    }

    @Override public void onDestroy() {
        polling = false;
        main.removeCallbacksAndMessages(null);
        removeView();
        super.onDestroy();
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static class CrosshairView extends View {
        private final int style;
        private final float size;       // diameter in px
        private final float xstretch;
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        CrosshairView(Context c, int style, float size, int thick, int color, int alphaPct, float xstretch) {
            super(c);
            this.style = style;
            this.size = size;
            this.xstretch = xstretch < 0.5f || xstretch > 3f ? 1f : xstretch;
            float d = c.getResources().getDisplayMetrics().density;
            int a = Math.round(255 * alphaPct / 100f);
            int col = (color & 0x00FFFFFF) | (a << 24);
            line.setColor(col);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(thick * d);
            line.setStrokeCap(Paint.Cap.ROUND);
            shadow.setColor((0xFF000000 & 0) | (Math.round(a * 0.7f) << 24));    // dark outline, same opacity
            shadow.setStyle(Paint.Style.STROKE);
            shadow.setStrokeWidth((thick + 2) * d);
            shadow.setStrokeCap(Paint.Cap.ROUND);
            fill.setColor(col);
            fill.setStyle(Paint.Style.FILL);
            setLayerType(LAYER_TYPE_HARDWARE, null);
        }

        @Override protected void onDraw(Canvas cv) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = size / 2f;
            float d = getResources().getDisplayMetrics().density;
            float dot = Math.max(2f * d, line.getStrokeWidth() * 1.4f);
            cv.save();
            cv.scale(1f / xstretch, 1f, cx, cy);          // undo the horizontal stretch
            switch (style) {
                case 0:
                    cv.drawCircle(cx, cy, dot + 1f * d, shadow);
                    cv.drawCircle(cx, cy, dot, fill);
                    break;
                case 2:
                    cv.drawCircle(cx, cy, r, shadow);
                    cv.drawCircle(cx, cy, r, line);
                    break;
                default: {                                   // 1 = cross, 3 = cross + centre dot
                    float gap = Math.max(3f * d, r * 0.25f);
                    drawArm(cv, cx - r, cy, cx - gap, cy);
                    drawArm(cv, cx + gap, cy, cx + r, cy);
                    drawArm(cv, cx, cy - r, cx, cy - gap);
                    drawArm(cv, cx, cy + gap, cx, cy + r);
                    if (style == 3) {
                        cv.drawCircle(cx, cy, dot * 0.8f + 1f * d, shadow);
                        cv.drawCircle(cx, cy, dot * 0.8f, fill);
                    }
                }
            }
            cv.restore();
        }

        private void drawArm(Canvas cv, float x1, float y1, float x2, float y2) {
            cv.drawLine(x1, y1, x2, y2, shadow);
            cv.drawLine(x1, y1, x2, y2, line);
        }
    }
}
