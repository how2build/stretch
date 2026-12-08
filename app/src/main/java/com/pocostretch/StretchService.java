package com.pocostretch;

import android.os.Looper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Helper started with app_process through Shizuku (shell permission). One run = one session.
 * The PID file names the session that owns the screen; deleting or replacing it ends this one.
 *
 * HOW IT WORKS (v0.5):
 *   wm size <newW>x<physH>  — changes the logical width to match the target aspect ratio.
 *   Touch input maps to the full physical display, so taps always line up. No display
 *   projection tricks needed.
 *
 *   "Fill black bars" now means: set width WIDER than the physical panel (upscale), which
 *   causes Android to letterbox at the sides instead. Games that respect the display ratio
 *   will fill the screen. This is different from before but avoids the touch-offset bug.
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

    private void run(double ratio, boolean fillRequested, String game) {
        // Read physical size
        Matcher m = Pattern.compile("Physical size: (\\d+)x(\\d+)").matcher(sh("wm size"));
        if (!m.find()) { say("Could not read screen size"); return; }
        int pw = Integer.parseInt(m.group(1));
        int ph = Integer.parseInt(m.group(2));

        // Always orient so pw < ph (portrait physical)
        int physW = Math.min(pw, ph);
        int physH = Math.max(pw, ph);

        // Target logical width for the given ratio, keeping full physical height.
        // ratio = w/h, so logW = physH * ratio
        int logW = (int) Math.round(physH * ratio / 2) * 2; // keep even

        if (logW == physW) { say("Your screen already matches this ratio"); return; }

        // Write PID first
        sh("echo " + me + " > " + PID);
        if (!owner()) { say("Could not write " + PID + ", nothing changed"); return; }

        // Watchdog: reset screen if this process dies
        sh("setsid sh -c 'while [ -d /proc/" + me + " ]; do sleep 2; done; "
                + "[ \"$(cat " + PID + " 2>/dev/null)\" = " + me + " ] && wm size reset' "
                + ">/dev/null 2>&1 &");

        // Apply size. Width changes; height stays at physical height.
        // This maps correctly to touch input across the full display.
        String sizeCmd = "wm size " + logW + "x" + physH;
        String error = sh(sizeCmd);

        // Verify it took
        if (!sh("wm size").contains("Override size: " + logW + "x" + physH)) {
            end();
            say("This phone refused the size. Screen reset.\n" + error);
            return;
        }

        String note = logW > physW
                ? " (wider than screen — game may show black bars at sides)"
                : " (narrower — game fills width, touch lines up correctly)";
        say("Applied " + logW + "x" + physH + note);
        watch(game);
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
    private void watch(String game) {
        long lastSeen = System.currentTimeMillis();
        boolean seen = false;
        while (owner()) {
            if (!game.isEmpty() && sh("dumpsys window | grep mCurrentFocus").contains(game)) {
                seen = true;
                lastSeen = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - lastSeen
                    > (game.isEmpty() ? 10000 : seen ? 5000 : 30000)) {
                end();
                return;
            }
            try { Thread.sleep(1000); } catch (InterruptedException e) { end(); return; }
        }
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
