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
 * Helper started with app_process through Shizuku (shell permission). One run = one session.
 * The PID file names the session that owns the screen; deleting or replacing it ends this one.
 */
public class StretchService {
    static final String PID = "/data/local/tmp/pocostretch.pid";
    static final String LOG = "/data/local/tmp/pocostretch.log";
    private final String me = String.valueOf(android.os.Process.myPid());

    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            new StretchService().run(Double.parseDouble(args[0]),
                    Boolean.parseBoolean(args[1]), args.length > 2 ? args[2] : "");
        } catch (Throwable e) {
            e.printStackTrace();
            sh("rm -f " + PID + "; wm size reset");
            System.out.println("RESULT: Failed, screen reset: " + e);
        }
        System.exit(0);
    }

    private void run(double ratio, boolean stretch, String game) {
        Matcher m = Pattern.compile("Physical size: (\\d+)x(\\d+)").matcher(sh("wm size"));
        if (!m.find()) { say("Could not read screen size"); return; }
        int w = Integer.parseInt(m.group(1)), h = Integer.parseInt(m.group(2));
        int nh = (int) Math.round(w * ratio / 2) * 2;
        if (nh >= h) { say("Your screen is already this square or squarer"); return; }
        // Fallback 1: no stretch support means normal black bars.
        String note = "";
        if (stretch) {
            try {
                displayToken();
                Class.forName("android.view.SurfaceControl$Transaction").getMethod(
                        "setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class);
            } catch (Throwable e) {
                stretch = false;
                note = " (fill not supported on this phone, using black bars)";
            }
        }
        boolean fill = stretch;

        sh("echo " + me + " > " + PID);
        if (!owner()) { say("Could not write " + PID + ", nothing changed"); return; }
        // Fallback 2: a separate shell resets the screen if this helper dies.
        sh("setsid sh -c 'while [ -d /proc/" + me + " ]; do sleep 2; done; [ \"$(cat " + PID
                + " 2>/dev/null)\" = " + me + " ] && wm size reset' >/dev/null 2>&1 &");
        String error = sh("wm size " + w + "x" + nh);
        // Fallback 3: undo at once if the phone did not accept the size.
        if (!sh("wm size").contains("Override size: " + w + "x" + nh)) {
            end();
            say("This phone refused the size. Screen reset.\n" + error);
            return;
        }
        say("Applied " + w + "x" + nh + note);
        watch(w, h, nh, fill, game);
    }

    private static void say(String text) {
        System.out.println("RESULT: " + text);
        System.out.flush();
    }

    private boolean owner() {
        return sh("cat " + PID + " 2>/dev/null").trim().equals(me);
    }

    private void end() {
        if (owner()) sh("rm -f " + PID + "; wm size reset");
    }

    /** Resets if the game never appears (30 s) or after you leave it (about 5 s). */
    private void watch(int w, int h, int nh, boolean stretch, String game) {
        long lastSeen = System.currentTimeMillis();
        boolean seen = false;
        while (owner()) {
            if (!game.isEmpty() && sh("dumpsys window | grep mCurrentFocus").contains(game)) {
                seen = true;
                lastSeen = System.currentTimeMillis();
                if (stretch) stretch(w, h, nh);
            } else if (System.currentTimeMillis() - lastSeen > (game.isEmpty() ? 10000 : seen ? 5000 : 30000)) {
                end();
                return;
            }
            if (game.isEmpty() && stretch) stretch(w, h, nh);
            try { Thread.sleep(1000); } catch (InterruptedException e) { end(); return; }
        }
    }

    /** Experimental: hidden Android calls that draw the picture across the whole panel. */
    private void stretch(int w, int h, int nh) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder wb = (IBinder) sm.getMethod("getService", String.class).invoke(null, "window");
            Object wms = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, wb);
            int rot = (int) wms.getClass().getMethod("getDefaultDisplayRotation").invoke(wms);
            boolean land = rot % 2 == 1;
            Rect from = land ? new Rect(0, 0, nh, w) : new Rect(0, 0, w, nh);
            Rect to = land ? new Rect(0, 0, h, w) : new Rect(0, 0, w, h);

            Class<?> tc = Class.forName("android.view.SurfaceControl$Transaction");
            Object t = tc.getConstructor().newInstance();
            tc.getMethod("setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class)
                    .invoke(t, displayToken(), rot, from, to);
            tc.getMethod("apply").invoke(t);
        } catch (Throwable e) {
            android.util.Log.e("PocoStretch", "stretch failed", e);
        }
    }

    private IBinder token;

    private IBinder displayToken() throws Exception {
        if (token != null) return token;
        if (android.os.Build.VERSION.SDK_INT < 34) {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            return token = (IBinder) sc.getMethod("getInternalDisplayToken").invoke(null);
        }
        Method make = Class.forName("com.android.internal.os.ClassLoaderFactory").getDeclaredMethod(
                "createClassLoader", String.class, String.class, String.class,
                ClassLoader.class, int.class, boolean.class, String.class);
        ClassLoader cl = (ClassLoader) make.invoke(null, System.getenv("SYSTEMSERVERCLASSPATH"),
                null, null, ClassLoader.getSystemClassLoader(), 0, true, null);
        Class<?> dc = cl.loadClass("com.android.server.display.DisplayControl");
        Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
        load.setAccessible(true);
        load.invoke(Runtime.getRuntime(), dc, "android_servers");
        long[] ids = (long[]) dc.getMethod("getPhysicalDisplayIds").invoke(null);
        return token = (IBinder) dc.getMethod("getPhysicalDisplayToken", long.class).invoke(null, ids[0]);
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
