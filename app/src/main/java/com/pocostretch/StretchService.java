package com.pocostretch;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v0.9. Args: ratio  fill(true/false)  game(package or empty)  hz(0 = leave refresh rate alone)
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
    static final String HZF = "/data/local/tmp/pocostretch.hz";
    /** Shell snippet that puts the refresh-rate settings back (safe to run any time). */
    static final String RESTORE = "[ -f " + HZF + " ] && sh " + HZF + "; rm -f " + HZF;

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
                    args.length > 2 ? args[2] : "",
                    args.length > 3 ? Integer.parseInt(args[3]) : 0);
        } catch (Throwable e) {
            e.printStackTrace();
            sh("rm -f " + PID + "; wm size reset; " + RESTORE);
            say("Failed, screen reset: " + e);
        }
        s.stopKeys();
        System.exit(0);
    }

    private void run(double ratio, boolean fillOn, String game, int hz) {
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
                + "if [ \"$(cat " + PID + " 2>/dev/null)\" = " + me + " ]; then "
                + "wm size reset; " + RESTORE + "; rm -f " + PID + "; fi' >/dev/null 2>&1 &");

        startKeys();
        if (hz > 0) setRefresh(hz);
        sh("wm size " + physW + "x" + logicalH);

        if (fill && !applyProjection(logicalH)) {
            end();
            say("Fill is not supported on this phone. Screen reset.");
            return;
        }
        if (fill) {
            String err = startRelay(logicalH);
            if (err != null) {
                end();
                say("Touch relay failed: " + err + ". Screen reset.");
                return;
            }
        }

        say("Applied " + String.format("%.2f", ratio) + ":1 "
                + (fill ? "FILL + touch relay ON " : "with black bars ")
                + "(" + physW + "x" + logicalH + ")"
                + (hz > 0 ? " | " + hz + " Hz locked" : ""));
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
                if (now - start > (fill ? 20000 : TEST_MS)) { end(); return; }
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
        stopRelay();
        if (fill) resetProjection();
        sh("rm -f " + PID + "; wm size reset; " + RESTORE);
    }

    // ---- Touch relay: grab the real touchscreen, re-send touches mapped to the stretched picture ----

    private static final int EVIOCGRAB = 0x40044590;
    private volatile boolean relayOn = false;
    private volatile int curRot = 0;
    private FileInputStream touchIn;
    private FileDescriptor touchFd;
    private int rawMaxX = 1, rawMaxY = 1;
    private Object imObj;
    private Method imInject;
    private boolean inject3;

    private static String why(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null) c = c.getCause();
        return c.toString();
    }

    private String findTouch() {
        String out = sh("getevent -pl 2>&1");
        for (int pass = 0; pass < 2; pass++) {
            for (String blk : out.split("add device ")) {
                if (!blk.contains("ABS_MT_POSITION_X")) continue;
                if (pass == 0 && !blk.contains("INPUT_PROP_DIRECT")) continue;
                Matcher d = Pattern.compile("(/dev/input/event\\d+)").matcher(blk);
                Matcher x = Pattern.compile("ABS_MT_POSITION_X\\s*:.*?max (\\d+)").matcher(blk);
                Matcher y = Pattern.compile("ABS_MT_POSITION_Y\\s*:.*?max (\\d+)").matcher(blk);
                if (d.find() && x.find() && y.find()) {
                    rawMaxX = Integer.parseInt(x.group(1));
                    rawMaxY = Integer.parseInt(y.group(1));
                    return d.group(1);
                }
            }
        }
        return null;
    }

    private boolean grab() throws Exception {
        Object os = Class.forName("libcore.io.Libcore").getField("os").get(null);
        for (Method m : os.getClass().getMethods()) {
            if (!m.getName().equals("ioctlInt")) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3) {
                Object ref = p[2].getConstructor(int.class).newInstance(1);
                m.invoke(os, touchFd, EVIOCGRAB, ref);
                return true;
            } else if (p.length == 2) {
                m.invoke(os, touchFd, EVIOCGRAB);
                return true;
            }
        }
        return false;
    }

    /** Returns null if the relay is running, otherwise the reason it could not start. */
    private String startRelay(int logicalH) {
        try {
            String dev = findTouch();
            if (dev == null) return "touchscreen device not found";

            Class<?> c;
            try { c = Class.forName("android.hardware.input.InputManagerGlobal"); }
            catch (ClassNotFoundException e) { c = Class.forName("android.hardware.input.InputManager"); }
            imObj = c.getMethod("getInstance").invoke(null);
            try {
                imInject = c.getMethod("injectInputEvent", InputEvent.class, int.class);
                inject3 = false;
            } catch (NoSuchMethodException e) {
                imInject = c.getMethod("injectInputEvent", InputEvent.class, int.class, int.class);
                inject3 = true;
            }

            touchIn = new FileInputStream(dev);
            touchFd = touchIn.getFD();
            if (!grab()) { touchIn.close(); return "cannot grab touchscreen on this Android"; }
            relayOn = true;
            Thread t = new Thread(() -> relayLoop(logicalH));
            t.setDaemon(true);
            t.start();
            return null;
        } catch (Throwable e) {
            try { if (touchIn != null) touchIn.close(); } catch (Throwable ignored) { }
            return why(e);
        }
    }

    /** Closing the file releases the grab, so touch is always given back. */
    private void stopRelay() {
        relayOn = false;
        try { if (touchIn != null) touchIn.close(); } catch (Throwable ignored) { }
    }

    private void relayLoop(int logicalH) {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); }
        catch (Throwable ignored) { }
        final int MAX = 10;
        int sz = android.os.Process.is64Bit() ? 24 : 16;
        byte[] buf = new byte[sz];
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        boolean[] act = new boolean[MAX];
        int[] rx = new int[MAX], ry = new int[MAX];
        ArrayList<Integer> order = new ArrayList<>();
        int slot = 0;
        boolean moved = false;
        long downTime = 0;
        try {
            while (relayOn) {
                int got = 0;
                while (got < sz) {
                    int n = touchIn.read(buf, got, sz - got);
                    if (n < 0) throw new java.io.IOException("touch device closed");
                    got += n;
                }
                int type = bb.getShort(sz - 8) & 0xffff;
                int code = bb.getShort(sz - 6) & 0xffff;
                int val = bb.getInt(sz - 4);
                if (type == 3) {
                    if (code == 0x2f) slot = Math.max(0, Math.min(MAX - 1, val));
                    else if (code == 0x39) act[slot] = val >= 0;
                    else if (code == 0x35) { rx[slot] = val; moved = true; }
                    else if (code == 0x36) { ry[slot] = val; moved = true; }
                } else if (type == 0 && code == 0) {
                    boolean changed = false;
                    for (int i = order.size() - 1; i >= 0; i--) {
                        if (!act[order.get(i)]) {
                            sendTouch(order, rx, ry, i, 1, downTime, logicalH);
                            order.remove(i);
                            changed = true;
                        }
                    }
                    for (int s = 0; s < MAX; s++) {
                        if (act[s] && !order.contains(s)) {
                            order.add(s);
                            if (order.size() == 1) downTime = SystemClock.uptimeMillis();
                            sendTouch(order, rx, ry, order.size() - 1, 0, downTime, logicalH);
                            changed = true;
                        }
                    }
                    if (!changed && moved && !order.isEmpty()) {
                        sendTouch(order, rx, ry, 0, 2, downTime, logicalH);
                    }
                    moved = false;
                }
            }
        } catch (Throwable e) {
            if (relayOn) {
                android.util.Log.e("PocoStretch", "relay stopped", e);
                end();
            }
        }
    }

    /** kind: 0 = down, 1 = up, 2 = move. idx = index of the finger that changed. */
    private void sendTouch(ArrayList<Integer> order, int[] rx, int[] ry, int idx, int kind,
                           long downTime, int logicalH) throws Exception {
        int n = order.size();
        MotionEvent.PointerProperties[] pp = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] pc = new MotionEvent.PointerCoords[n];
        int rot = curRot;
        double k = (double) logicalH / physH;
        for (int i = 0; i < n; i++) {
            int s = order.get(i);
            pp[i] = new MotionEvent.PointerProperties();
            pp[i].id = s;
            pp[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            // raw touch -> natural (portrait) screen pixels
            double px = rx[s] * (double) physW / Math.max(1, rawMaxX);
            double py = ry[s] * (double) physH / Math.max(1, rawMaxY);
            // -> logical (what the game thinks the screen is), per rotation
            double lx, ly;
            switch (rot) {
                case 1:  lx = py * k;           ly = physW - px;        break;
                case 2:  lx = physW - px;       ly = (physH - py) * k;  break;
                case 3:  lx = (physH - py) * k; ly = px;                break;
                default: lx = px;               ly = py * k;
            }
            pc[i] = new MotionEvent.PointerCoords();
            pc[i].x = (float) lx;
            pc[i].y = (float) ly;
            pc[i].pressure = 1f;
            pc[i].size = 1f;
        }
        int action;
        if (kind == 2) action = MotionEvent.ACTION_MOVE;
        else if (kind == 0) action = n == 1 ? MotionEvent.ACTION_DOWN
                : MotionEvent.ACTION_POINTER_DOWN | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        else action = n == 1 ? MotionEvent.ACTION_UP
                : MotionEvent.ACTION_POINTER_UP | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        MotionEvent ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, n, pp, pc,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        if (inject3) imInject.invoke(imObj, ev, 0, -1);
        else imInject.invoke(imObj, ev, 0);
        ev.recycle();
    }

    // ---- Volume Down x3 = reset now (works even when touch is broken) ----

    /** Locks the refresh rate. The old values are saved first so they can be put back. */
    private void setRefresh(int hz) {
        String[] keys = {"min_refresh_rate", "peak_refresh_rate", "user_refresh_rate"};
        if (!new java.io.File(HZF).exists()) {
            StringBuilder undo = new StringBuilder();
            for (String k : keys) {
                String v = sh("settings get system " + k).trim();
                undo.append(v.isEmpty() || v.equals("null")
                        ? "settings delete system " + k
                        : "settings put system " + k + " " + v).append("\n");
            }
            try (java.io.FileWriter w = new java.io.FileWriter(HZF)) { w.write(undo.toString()); }
            catch (Exception e) { return; }
        }
        sh("settings put system min_refresh_rate " + hz + ".0; "
                + "settings put system peak_refresh_rate " + hz + ".0; "
                + "settings put system user_refresh_rate " + hz);
    }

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
            curRot = rot;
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
