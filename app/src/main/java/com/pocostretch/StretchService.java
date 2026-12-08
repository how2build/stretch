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
 * v0.6 — stretch picture via setDisplayProjection, keep wm size at full physical
 * resolution so touch always lines up with what you see.
 *
 * wm size stays at physical (1220x2712 on X6 Pro).
 * setDisplayProjection maps a narrower render rect → full display rect.
 * CODM sees a narrow screen, renders fat, no black bars, touch works.
 */
public class StretchService {
    static final String PID = "/data/local/tmp/pocostretch.pid";
    static final String LOG = "/data/local/tmp/pocostretch.log";
    private final String me = String.valueOf(android.os.Process.myPid());

    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            new StretchService().run(Double.parseDouble(args[0]),
                    args.length > 1 ? args[1] : "");
        } catch (Throwable e) {
            e.printStackTrace();
            sh("rm -f " + PID + "; wm size reset");
            System.out.println("RESULT: Failed, screen reset: " + e);
        }
        System.exit(0);
    }

    private void run(double ratio, String game) {
        // Read physical size
        Matcher m = Pattern.compile("Physical size: (\\d+)x(\\d+)").matcher(sh("wm size"));
        if (!m.find()) { say("Could not read screen size"); return; }
        int pw = Integer.parseInt(m.group(1));
        int ph = Integer.parseInt(m.group(2));
        int physW = Math.min(pw, ph); // portrait width
        int physH = Math.max(pw, ph); // portrait height

        // The render height we give CODM, based on desired ratio.
        // ratio = w/h => renderH = physW / ratio
        int renderH = (int) Math.round(physW / ratio / 2) * 2; // keep even
        if (renderH >= physH) {
            say("Your screen is already this ratio or wider — nothing to do");
            return;
        }

        // Write PID
        sh("echo " + me + " > " + PID);
        if (!owner()) { say("Could not write " + PID + ", nothing changed"); return; }

        // Watchdog: reset if this process dies unexpectedly
        sh("setsid sh -c 'while [ -d /proc/" + me + " ]; do sleep 2; done; "
                + "[ \"$(cat " + PID + " 2>/dev/null)\" = " + me
                + " ] && wm size reset' >/dev/null 2>&1 &");

        // Keep wm size at FULL physical size — touch maps correctly
        sh("wm size " + physW + "x" + physH);

        // Apply stretch projection: render rect (physW x renderH) → display rect (physW x physH)
        boolean ok = applyProjection(physW, physH, renderH);
        if (!ok) {
                        end(physW, physH);
            say("setDisplayProjection not supported on this device. Screen reset.");
            return;
        }

        say("Applied ratio " + String.format("%.2f", ratio) + ":1  "
                + "(" + physW + "x" + renderH + " stretched to " + physW + "x" + physH + ")");
        watch(physW, physH, renderH, game);
    }

    /** Maps (physW × renderH) → (physW × physH), repeated every second while game is open. */
    private boolean applyProjection(int physW, int physH, int renderH) {
        try {
            IBinder tok = displayToken();

            // Check rotation
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder wb = (IBinder) sm.getMethod("getService", String.class).invoke(null, "window");
            Object wms = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, wb);
            int rot = (int) wms.getClass().getMethod("getDefaultDisplayRotation").invoke(wms);
            boolean land = rot % 2 == 1;

            // Source = what CODM renders (narrow)
            // Dest   = full physical panel
            Rect from, to;
            if (land) {
                from = new Rect(0, 0, physH, renderH); // landscape: H and W swap
                to   = new Rect(0, 0, physH, physW);
            } else {
                from = new Rect(0, 0, physW, renderH); // portrait
                to   = new Rect(0, 0, physW, physH);
            }

            Class<?> tc = Class.forName("android.view.SurfaceControl$Transaction");
            Object t = tc.getConstructor().newInstance();
            tc.getMethod("setDisplayProjection",
                    IBinder.class, int.class, Rect.class, Rect.class)
                    .invoke(t, tok, rot, from, to);
            tc.getMethod("apply").invoke(t);
            return true;
        } catch (Throwable e) {
            android.util.Log.e("PocoStretch", "applyProjection failed", e);
            return false;
        }
    }

    private void resetProjection(int physW, int physH) {
        try {
            IBinder tok = displayToken();
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder wb = (IBinder) sm.getMethod("getService", String.class).invoke(null, "window");
            Object wms = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, wb);
            int rot = (int) wms.getClass().getMethod("getDefaultDisplayRotation").invoke(wms);
            boolean land = rot % 2 == 1;

            Rect full;
            if (land) full = new Rect(0, 0, physH, physW);
            else      full = new Rect(0, 0, physW, physH);

            Class<?> tc = Class.forName("android.view.SurfaceControl$Transaction");
            Object t = tc.getConstructor().newInstance();
            tc.getMethod("setDisplayProjection",
                    IBinder.class, int.class, Rect.class, Rect.class)
                    .invoke(t, tok, rot, full, full);
            tc.getMethod("apply").invoke(t);
        } catch (Throwable e) {
            android.util.Log.e("PocoStretch", "resetProjection failed", e);
        }
    }

    private static void say(String text) {
        System.out.println("RESULT: " + text);
        System.out.flush();
    }

    private boolean owner() {
        return sh("cat " + PID + " 2>/dev/null").trim().equals(me);
    }

    private void end(int physW, int physH) {
        if (owner()) {
            resetProjection(physW, physH);
            sh("rm -f " + PID + "; wm size reset");
        }
    }

    private void watch(int physW, int physH, int renderH, String game) {
        long lastSeen = System.currentTimeMillis();
        boolean seen = false;
        while (owner()) {
            boolean inGame = !game.isEmpty()
                    && sh("dumpsys window | grep mCurrentFocus").contains(game);
            if (inGame) {
                seen = true;
                lastSeen = System.currentTimeMillis();
                applyProjection(physW, physH, renderH); // re-apply each second (rotation safe)
            } else {
                long idle = System.currentTimeMillis() - lastSeen;
                long limit = game.isEmpty() ? 10000 : seen ? 5000 : 30000;
                if (idle > limit) {
                    end(physW, physH);
                    return;
                }
            }
            if (game.isEmpty()) applyProjection(physW, physH, renderH);
            try { Thread.sleep(1000); } catch (InterruptedException e) {
                end(physW, physH); return;
            }
        }
    }

    private IBinder token;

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

    private static String sh(String cmd) {
        try {
            Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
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
