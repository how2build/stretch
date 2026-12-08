package com.pocostretch;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v0.7. Args: ratio  fill(true/false)  game(package or empty)
 *
 * fill=false: only "wm size". Black bars, but touch lines up (this is v0.3).
 * fill=true : wm size + SurfaceControl projection to stretch the picture.
 *             The picture fills the screen but touch does NOT line up (no-root limit),
 *             so it is only allowed as a short test.
 *
 * Safety: PID file, watchdog, 10 s hard limit when game is empty (test),
 * auto reset after leaving the game, and Volume Down x3 resets immediately.
 */
public class StretchService {
    static final String PID = "/data/local/tmp/pocostretch.pid";
    static final String LOG = "/data/local/tmp/pocostretch.log";
    static final long TEST_MS = 10000;

    private final String me = String.valueOf(android.os.Process.myPid());
    private volatile boolean panic = false;
    private boolean ended = false;
    private boolean fill;
    private int physW, physH;
    private Process keys;
    private IBinder token;

    public static void main(String[] args) {
        StretchService s = new StretchService();
        try {
            Looper.prepareMainLooper();
            s.run(Double.parseDouble(args[0]),
                    args.length > 1 && args[1].equals("true"),
                    args.length > 2 ? args[2] : "");
        } catch (Throwable e) {
            e.printStackTrace();
            sh("rm -f " + PID + "; wm size reset");
            say("Failed, screen reset: " + e);
        }
        s.stopKeys();
        System.exit(0);
    }

    private void run(double ratio, boolean fillOn, String game) {
        fill = fillOn;
        Matcher m = Pattern.compile("Physical size: (\\d+)x(\\d+)").matcher(sh("wm size"));
        if (!m.find()) { say("Could not read screen size"); return; }
        int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
        physW = Math.min(a, b);
        physH = Math.max(a, b);

        // wm size is always given in portrait. Game is landscape: ratio = long side / short side.
        int logicalH = (int) Math.round(physW * ratio / 2) * 2;
        if (logicalH >= physH - 8) {
            say("Your screen is already this shape or narrower, nothing to do");
            return;
        }

        sh("echo " + me + " > " + PID);
        if (!owner()) { say("Could not write " + PID + ", nothing changed"); return; }

        // Watchdog: resets if this helper dies for any reason
        sh("setsid sh -c 'while [ -d /proc/" + me + " ]; do sleep 2; done; "
                + "[ \"$(cat " + PID + " 2>/dev/null)\" = " + me + " ] && wm size reset; "
                + "rm -f " + PID + "' >/dev/null 2>&1 &");

        startKeys();
        sh("wm size " + physW + "x" + logicalH);

        if (fill && !applyProjection(logicalH)) {
            end();
            say("Fill is not supported on this phone. Screen reset.");
            return;
        }

        say("Applied " + String.format("%.2f", ratio) + ":1 "
                + (fill ? "FILL (touch will not line up) " : "with black bars ")
                + "(" + physW + "x" + logicalH + ")");
        watch(logicalH, game);
    }

    private void watch(int logicalH, String game) {
        long start = System.currentTimeMillis();
        long lastSeen = start;
        boolean seen = false;
        while (true) {
            if (panic) { end(); return; }
            String st = sh("cat " + PID + " 2>/dev/null").trim();
            if (!st.equals(me)) {
                // Reset button was used (file gone): clean up. Another helper took over: leave it alone.
                if (st.isEmpty()) cleanup();
                return;
            }
            long now = System.currentTimeMillis();
            if (game.isEmpty()) {
                if (now - start > TEST_MS) { end(); return; }
                if (fill) applyProjection(logicalH);
            } else {
                boolean inGame = sh("dumpsys window | grep mCurrentFocus").contains(game);
                if (inGame) {
                    seen = true;
                    lastSeen = now;
                    if (fill) applyProjection(logicalH);
                } else if (now - lastSeen > (seen ? 5000 : 30000)) {
                    end();
                    return;
                }
            }
            try { Thread.sleep(1000); } catch (InterruptedException e) { end(); return; }
        }
    }

    private boolean owner() {
        return sh("cat " + PID + " 2>/dev/null").trim().equals(me);
    }

    /** Full reset, only if we still own the session. */
    private synchronized void end() {
        if (ended) return;
        if (owner()) cleanup();
    }

    private synchronized void cleanup() {
        ended = true;
        if (fill) resetProjection();
        sh("rm -f " + PID + "; wm size reset");
    }

    // ---- Volume Down x3 = reset now (works even when touch is broken) ----

    private void startKeys() {
        Thread t = new Thread(() -> {
            try {
                keys = new ProcessBuilder("sh", "-c", "getevent -l 2>&1")
                        .redirectErrorStream(true).start();
                BufferedReader r = new BufferedReader(new InputStreamReader(keys.getInputStream()));
                long[] times = new long[3];
                int n = 0;
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains("KEY_VOLUMEDOWN") && line.contains("DOWN")) {
                        long now = System.currentTimeMillis();
                        times[n % 3] = now;
                        n++;
                        if (n >= 3 && now - times[n % 3] < 3000) {
                            panic = true;
                            end();
                            return;
                        }
                    }
                }
            } catch (Throwable ignored) { }
        });
        t.setDaemon(true);
        t.start();
    }

    private void stopKeys() {
        try { if (keys != null) keys.destroy(); } catch (Throwable ignored) { }
    }

    // ---- SurfaceControl projection (fill mode only) ----

    private int rotation() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder wb = (IBinder) sm.getMethod("getService", String.class).invoke(null, "window");
        Object wms = Class.forName("android.view.IWindowManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, wb);
        return (int) wms.getClass().getMethod("getDefaultDisplayRotation").invoke(wms);
    }

    private synchronized boolean applyProjection(int logicalH) {
        if (ended) return false;
        try {
            int rot = rotation();
            boolean land = rot % 2 == 1;
            Rect from, to;
            if (land) {
                from = new Rect(0, 0, logicalH, physW);
                to = new Rect(0, 0, physH, physW);
            } else {
                from = new Rect(0, 0, physW, logicalH);
                to = new Rect(0, 0, physW, physH);
            }
            project(rot, from, to);
            return true;
        } catch (Throwable e) {
            android.util.Log.e("PocoStretch", "applyProjection failed", e);
            return false;
        }
    }

    private void resetProjection() {
        try {
            int rot = rotation();
            Rect full = rot % 2 == 1 ? new Rect(0, 0, physH, physW) : new Rect(0, 0, physW, physH);
            project(rot, full, full);
        } catch (Throwable e) {
            android.util.Log.e("PocoStretch", "resetProjection failed", e);
        }
    }

    private void project(int rot, Rect from, Rect to) throws Exception {
        Class<?> tc = Class.forName("android.view.SurfaceControl$Transaction");
        Object t = tc.getConstructor().newInstance();
        tc.getMethod("setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class)
                .invoke(t, displayToken(), rot, from, to);
        tc.getMethod("apply").invoke(t);
    }

    private IBinder displayToken() throws Exception {
        if (token != null) return token;
        if (android.os.Build.VERSION.SDK_INT < 34) {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            return token = (IBinder) sc.getMethod("getInternalDisplayToken").invoke(null);
        }
        Method make = Class.forName("com.android.internal.os.ClassLoaderFactory")
                .getDeclaredMethod("createClassLoader", String.class, String.class,
                        String.class, ClassLoader.class, int.class, boolean.class, String.class);
        ClassLoader cl = (ClassLoader) make.invoke(null,
                System.getenv("SYSTEMSERVERCLASSPATH"),
                null, null, ClassLoader.getSystemClassLoader(), 0, true, null);
        Class<?> dc = cl.loadClass("com.android.server.display.DisplayControl");
        Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
        load.setAccessible(true);
        load.invoke(Runtime.getRuntime(), dc, "android_servers");
        long[] ids = (long[]) dc.getMethod("getPhysicalDisplayIds").invoke(null);
        return token = (IBinder) dc.getMethod("getPhysicalDisplayToken", long.class)
                .invoke(null, ids[0]);
    }

    private static void say(String text) {
        System.out.println("RESULT: " + text);
        System.out.flush();
    }

    private static String sh(String cmd) {
        try {
            Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            p.waitFor();
            return out.toString();
        } catch (Exception e) {
            return e.toString();
        }
    }
}
