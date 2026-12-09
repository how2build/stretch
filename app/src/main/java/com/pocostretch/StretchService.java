package com.pocostretch;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.0. Args: ratio  fill(true/false)  game(package or empty)  hz(0 = leave alone)
 *       dnd(true/false)  animations(true/false)  killBackground(true/false)
 *       edgeMm(0 = off)  palmGuard(true/false)  ghostGuard(true/false)  (mistouch guard, only with fill=true)
 *       maxFingers(6-10, used by ghostGuard)
 *       footstepEq(0 = off, 1 = light, 2 = balanced, 3 = strong)  wifiLowLatency(true/false)  brightBoost(true/false)
 *       sharp(1.0-2.0: renders extra pixels for a sharper picture, costs FPS)
 *
 * fill=false: only "wm size". Black bars, touch lines up natively.
 * fill=true : wm size + SurfaceControl projection (stretched picture) + touch relay
 *             (grabs the touchscreen and re-sends touches mapped to the stretched picture).
 *
 * Safety: PID file ownership, watchdog, hard time limit for tests, auto reset after leaving the
 * game, Volume Down x3 panic reset, and a shutdown hook that releases the touchscreen + getevent.
 */
public class StretchService {
    static final String PID = "/data/local/tmp/pocostretch.pid";
    static final String LOG = "/data/local/tmp/pocostretch.log";
    static final String HZF = "/data/local/tmp/pocostretch.hz";
    static final long TEST_MS = 10000;
    /** Shell snippet that puts every changed setting back (safe to run any time). */
    static final String RESTORE = "[ -f " + HZF + " ] && sh " + HZF + "; rm -f " + HZF;

    private final String me = String.valueOf(android.os.Process.myPid());
    private volatile boolean panic = false;
    private boolean ended = false;
    private boolean fill;
    private int physW, physH, logS;   // logS = logical short side (physW times the sharpness scale)
    private volatile Process keys;
    private IBinder token;
    private Object wms;
    private Method getRotation;
    private int gamePid = -1;
    private android.media.audiofx.Equalizer eq;
    private android.media.audiofx.DynamicsProcessing dyn;
    private boolean hookSet = false;

    public static void main(String[] args) {
        StretchService s = new StretchService();
        try {
            Looper.prepareMainLooper();
            s.run(Double.parseDouble(args[0]),
                    args.length > 1 && args[1].equals("true"),
                    args.length > 2 ? args[2] : "",
                    args.length > 3 ? Integer.parseInt(args[3]) : 0,
                    args.length > 4 && args[4].equals("true"),
                    args.length > 5 && args[5].equals("true"),
                    args.length > 6 && args[6].equals("true"),
                    args.length > 7 ? Integer.parseInt(args[7]) : 0,
                    args.length > 8 && args[8].equals("true"),
                    args.length > 9 && args[9].equals("true"),
                    args.length > 10 ? Double.parseDouble(args[10]) : 1.0,
                    args.length > 11 ? Integer.parseInt(args[11]) : 8,
                    args.length > 12 ? Integer.parseInt(args[12]) : 0,
                    args.length > 13 && args[13].equals("true"),
                    args.length > 14 && args[14].equals("true"));
        } catch (Throwable e) {
            e.printStackTrace();
            if (s.owner()) s.cleanup();
            say("Failed, screen reset: " + e);
        }
        s.stopKeys();
        System.exit(0);
    }

    private void run(double ratio, boolean fillOn, String game, int hz,
                     boolean dnd, boolean anim, boolean kill, int edgeMm, boolean palm,
                     boolean ghost, double scale, int fingers, int footEq,
                     boolean wifi, boolean bright) {
        maxFingers = Math.max(6, Math.min(10, fingers));
        palmGuard = palm;
        ghostGuard = ghost;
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

        try (FileWriter w = new FileWriter(PID)) { w.write(me + "\n"); }
        catch (Exception e) { say("Could not write " + PID + ", nothing changed"); return; }
        if (!owner()) { say("Could not write " + PID + ", nothing changed"); return; }

        // Watchdog: resets if this helper dies for any reason.
        double sc = scale < 1.0 ? 1.0 : Math.min(scale, 2.0);
        logS = (int) Math.round(physW * sc / 2) * 2;
        int logL = (int) Math.round(logicalH * sc / 2) * 2;

        sh("setsid sh -c 'while [ -d /proc/" + me + " ]; do sleep 2; done; "
                + "if [ \"$(cat " + PID + " 2>/dev/null)\" = " + me + " ]; then "
                + "wm size reset; " + RESTORE + "; rm -f " + PID + "; fi' >/dev/null 2>&1 &");

        startKeys();
        applyTweaks(hz, dnd, anim, kill);
        String eqNote = (footEq > 0 ? startEq(footEq) : "") + extraTweaks(wifi, bright);
        sh("wm size " + logS + "x" + logL);
        if (sc > 1.001) {
            // keep the UI the same size: more pixels, proportionally more density
            sh("wm density " + Math.round(physicalDpi() * sc));
            addUndoRaw("wm density reset");
        }

        if (fill && !applyProjection(logL)) {
            end();
            say("Fill is not supported on this phone. Screen reset.");
            return;
        }
        if (fill) {
            if (edgeMm > 0) {
                edgePx = Math.round(edgeMm * physicalDpi() / 25.4f);
            }
            String err = startRelay(logL);
            if (err != null) {
                end();
                say("Touch relay failed: " + err + ". Screen reset.");
                return;
            }
        }

        say("Applied " + String.format(Locale.US, "%.2f", ratio) + ":1 "
                + (fill ? "FILL + touch relay ON " : "with black bars ")
                + "(" + logS + "x" + logL + ")" + (sc > 1.001 ? " | sharp " + sc + "x" : "")
                + (hz > 0 ? " | " + hz + " Hz locked" : "")
                + (dnd ? " | DND" : "") + (anim ? " | fast animations" : "")
                + (kill ? " | background closed" : "")
                + (fill && edgeMm > 0 ? " | edge guard " + edgeMm + " mm" : "")
                + (fill && palmGuard && rawMaxMajor > 0 ? " | palm guard" : "")
                + (fill && ghostGuard ? " | ghost guard" : "")
                + eqNote);
        watch(logL, game);
    }

    // ---- main loop: cheap checks only (no shell spawns in the common case) ----

    private void watch(int logicalH, String game) {
        long start = System.currentTimeMillis();
        long lastSeen = start;
        boolean seen = false;
        int ticks = 0;
        while (true) {
            if (panic) { end(); return; }
            String st = readPid();
            if (!st.equals(me)) {
                // Reset button was used (file gone): clean up. Another helper took over: leave it alone.
                if (st.isEmpty()) cleanup();
                return;
            }
            long now = System.currentTimeMillis();
            boolean active;
            if (game.isEmpty()) {
                if (now - start > (fill ? 20000 : TEST_MS)) { end(); return; }
                active = true;
            } else if (gameFocused(game)) {
                seen = true;
                lastSeen = now;
                active = true;
            } else {
                active = false;
                if (now - lastSeen > (seen ? 5000 : 30000)) { end(); return; }
            }
            if (fill && active) {
                // Only touch SurfaceControl when the rotation changed (plus a slow keep-alive, in case
                // the system re-applied its own projection after screen off/on).
                ticks++;
                int r = currentRotation();
                if ((r >= 0 && r != curRot) || ticks % 10 == 0) applyProjection(logicalH);
            }
            try { Thread.sleep(1000); } catch (InterruptedException e) { end(); return; }
        }
    }

    private static String readFile(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] b = new byte[256];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n).trim();
        } catch (Exception e) {
            return null;
        }
    }

    private static String readPid() {
        String v = readFile(PID);
        return v == null ? "" : v;
    }

    private boolean owner() {
        return readPid().equals(me);
    }

    /** True/false from /proc if the cached game pid is still valid, otherwise null. */
    private Boolean checkPid(String game) {
        if (gamePid <= 0) return null;
        String cmd = readFile("/proc/" + gamePid + "/cmdline");
        String adj = readFile("/proc/" + gamePid + "/oom_score_adj");
        if (cmd == null || adj == null || !cmd.startsWith(game)) { gamePid = -1; return null; }
        try {
            return Integer.parseInt(adj) <= 0;   // 0 = the app you are looking at
        } catch (NumberFormatException e) {
            gamePid = -1;
            return null;
        }
    }

    private boolean gameFocused(String game) {
        Boolean r = checkPid(game);
        if (r != null) return r;
        String out = sh("pidof " + game).trim();       // only when the pid is unknown
        if (out.isEmpty()) return false;
        try { gamePid = Integer.parseInt(out.split("\\s+")[0]); }
        catch (NumberFormatException e) { return false; }
        r = checkPid(game);
        if (r != null) return r;
        // /proc not readable here: fall back to asking the system
        return sh("dumpsys activity activities | grep mResumedActivity").contains(game);
    }

    /** Full reset, only if we still own the session. */
    private synchronized void end() {
        if (ended) return;
        if (owner()) cleanup();
    }

    private synchronized void cleanup() {
        ended = true;
        stopRelay();
        releaseAudio();
        if (fill && physW > 0) resetProjection();
        sh("rm -f " + PID + "; wm size reset; " + RESTORE);
        stopKeys();
    }

    // ---- settings we change (refresh rate, game mode). Old values are saved first. ----

    /**
     * Experimental footstep EQ on the global audio output. Gently boosts the 1-6 kHz "scuff" range
     * where footsteps live and trims the lowest bass. May be refused by HyperOS/Dolby: then the
     * result line says so and nothing else is affected.
     */
    private String startEq(int level) {
        String name = level >= 4 ? "MAX" : level == 3 ? "strong" : level == 2 ? "balanced" : "light";
        boolean eqOk = false;
        try {
            eq = new android.media.audiofx.Equalizer(0, 0);   // session 0 = whole output
            short[] range = eq.getBandLevelRange();
            // millibels at the peak: Light +4 dB, Balanced +7 dB, Strong +10 dB, MAX +12 dB
            int gain = level >= 4 ? 1200 : level == 3 ? 1000 : level == 2 ? 700 : 400;
            // Smooth bell centred on ~3 kHz (steps and scuffs), about 1.8 octaves wide, instead of
            // hard steps between bands. The lowest bass is trimmed so rumble does not mask footsteps.
            for (short b = 0; b < eq.getNumberOfBands(); b++) {
                double hz = Math.max(20, eq.getCenterFreq(b) / 1000.0);
                double oct = Math.log(hz / 3000.0) / Math.log(2);
                double g = gain * Math.exp(-(oct * oct) / (2 * 0.9 * 0.9));
                if (hz < 150) g -= gain * 0.5;
                if (hz > 9000) g -= gain * 0.15;               // keep hiss from rising with the boost
                eq.setBandLevel(b, (short) Math.max(range[0], Math.min(range[1], Math.round(g))));
            }
            eq.setEnabled(true);
            eqOk = eq.getEnabled();
            if (!eqOk) releaseEq();
        } catch (Throwable e) {
            releaseEq();
        }
        boolean dynOk = startDynamics(level);
        if (!eqOk && !dynOk) return " | footstep sound was refused by the phone";
        return " | footstep " + name + (eqOk ? " EQ" : "") + (dynOk ? (eqOk ? " + " : " ") + "dynamics" : "");
    }

    /**
     * Makes quiet sounds easier to hear next to loud ones: a gentle compressor on the 1.2-7 kHz band
     * (where footsteps live) with make-up gain, so quiet steps come up while loud bursts are eased,
     * plus a limiter so nothing clips. A noise gate keeps silence and hiss from being lifted.
     */
    private boolean startDynamics(int level) {
        try {
            float thr = level >= 4 ? -42f : level == 3 ? -38f : level == 2 ? -34f : -30f;       // dB: below this = lifted
            float ratio = level >= 4 ? 3.5f : level == 3 ? 3.0f : level == 2 ? 2.2f : 1.6f;
            float makeup = level >= 4 ? 14f : level == 3 ? 10f : level == 2 ? 7f : 4f;           // dB
            android.media.audiofx.DynamicsProcessing.Config cfg =
                    new android.media.audiofx.DynamicsProcessing.Config.Builder(
                            android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                            2, false, 0, true, 3, false, 0, true).build();
            dyn = new android.media.audiofx.DynamicsProcessing(0, 0, cfg);   // session 0 = whole output
            // band edges: <1200 Hz untouched, 1200-7000 Hz footsteps, >7000 Hz untouched
            dyn.setMbcBandAllChannelsTo(0, new android.media.audiofx.DynamicsProcessing.MbcBand(
                    true, 1200f, 10f, 100f, 1f, 0f, 0f, -90f, 1f, 0f, 0f));
            dyn.setMbcBandAllChannelsTo(1, new android.media.audiofx.DynamicsProcessing.MbcBand(
                    true, 7000f, 5f, 120f, ratio, thr, 6f, -75f, 1f, 0f, makeup));
            dyn.setMbcBandAllChannelsTo(2, new android.media.audiofx.DynamicsProcessing.MbcBand(
                    true, 20000f, 10f, 100f, 1f, 0f, 0f, -90f, 1f, 0f, 0f));
            dyn.setLimiterAllChannelsTo(new android.media.audiofx.DynamicsProcessing.Limiter(
                    true, true, 0, 1f, 60f, 10f, -2f, 0f));
            dyn.setEnabled(true);
            if (!dyn.getEnabled()) { releaseDyn(); return false; }
            return true;
        } catch (Throwable e) {
            releaseDyn();
            return false;
        }
    }

    private void releaseDyn() {
        try { if (dyn != null) { dyn.release(); dyn = null; } } catch (Throwable ignored) { }
    }

    /** Wi-Fi low latency and brightness boost. Old values are saved and restored on reset. */
    private String extraTweaks(boolean wifi, boolean bright) {
        StringBuilder note = new StringBuilder();
        if (bright) {
            saveUndo("system", "screen_brightness_mode");
            saveUndo("system", "screen_brightness");
            sh("settings put system screen_brightness_mode 0; settings put system screen_brightness 217");
            note.append(" | brightness boost");
        }
        if (wifi) {
            String out = sh("cmd wifi force-low-latency-mode enabled").trim();
            if (out.isEmpty()) {
                addUndoRaw("cmd wifi force-low-latency-mode disabled");
                note.append(" | Wi-Fi low latency");
            } else {
                note.append(" | Wi-Fi low latency not supported");
            }
        }
        return note.toString();
    }

    private void releaseEq() {
        try { if (eq != null) { eq.release(); eq = null; } } catch (Throwable ignored) { }
    }

    private void releaseAudio() {
        releaseEq();
        releaseDyn();
    }

    private int physicalDpi() {
        Matcher dm = Pattern.compile("Physical density: (\\d+)").matcher(sh("wm density"));
        return dm.find() ? Integer.parseInt(dm.group(1)) : 400;
    }

    /** Adds a raw restore command (once) to the same file the reset scripts run. */
    private void addUndoRaw(String line) {
        File f = new File(HZF);
        try {
            if (f.exists()) {
                try (BufferedReader r = new BufferedReader(new java.io.FileReader(f))) {
                    String l;
                    while ((l = r.readLine()) != null) if (l.equals(line)) return;
                }
            }
            try (FileWriter w = new FileWriter(f, true)) { w.write(line + "\n"); }
        } catch (Exception ignored) { }
    }

    private String undoLine(String ns, String key) {
        String v = sh("settings get " + ns + " " + key).trim();
        return v.isEmpty() || v.equals("null")
                ? "settings delete " + ns + " " + key
                : "settings put " + ns + " " + key + " " + v;
    }

    /** Saves the original value of a setting once, even if an older session left the file behind. */
    private void saveUndo(String ns, String key) {
        String text = "";
        File f = new File(HZF);
        if (f.exists()) {
            try (BufferedReader r = new BufferedReader(new java.io.FileReader(f))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
                text = sb.toString();
            } catch (Exception ignored) { }
        }
        if (text.contains(ns + " " + key + "\n") || text.contains(ns + " " + key + " ")) return;
        try (FileWriter w = new FileWriter(f, true)) { w.write(undoLine(ns, key) + "\n"); }
        catch (Exception ignored) { }
    }

    private void applyTweaks(int hz, boolean dnd, boolean anim, boolean kill) {
        if (hz > 0) {
            String[] keys = {"min_refresh_rate", "peak_refresh_rate", "user_refresh_rate"};
            for (String k : keys) saveUndo("system", k);
            // all three use the same "NN.0" format so HyperOS/MIUI accepts the lock
            sh("settings put system min_refresh_rate " + hz + ".0; "
                    + "settings put system peak_refresh_rate " + hz + ".0; "
                    + "settings put system user_refresh_rate " + hz + ".0");
        }
        if (anim) {
            String[] scales = {"window_animation_scale", "transition_animation_scale", "animator_duration_scale"};
            for (String k : scales) saveUndo("global", k);
            sh("settings put global window_animation_scale 0.5; "
                    + "settings put global transition_animation_scale 0.5; "
                    + "settings put global animator_duration_scale 0.5");
        }
        if (dnd) {
            saveUndo("global", "zen_mode");
            sh("settings put global zen_mode 1");        // Do Not Disturb (priority only)
        }
        if (kill) sh("am kill-all");                       // closes cached background apps (cannot be undone)
    }

    // ---- Touch relay: grab the real touchscreen, re-send touches mapped to the stretched picture ----

    private static final int EVIOCGRAB = 0x40044590;
    private volatile boolean relayOn = false;
    private volatile int curRot = 0;
    private volatile FileInputStream touchIn;
    private FileDescriptor touchFd;
    private int rawMaxX = 1, rawMaxY = 1, rawMaxMajor = 0;
    private int edgePx = 0;              // 0 = edge guard off
    private boolean palmGuard = false;
    private boolean ghostGuard = false;
    private int maxFingers = 8;
    private Object imObj;
    private Method imInject;
    private boolean inject3;

    private static String why(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null) c = c.getCause();
        return c.toString();
    }

    private static boolean badName(String name) {
        if (name.contains("fingerprint") || name.contains("uinput") || name.contains("virtual")
                || name.contains("stylus")) return true;
        for (String t : name.split("[^a-z0-9]+")) {
            if (t.equals("fp") || t.equals("pen") || t.equals("uhid")) return true;
        }
        return false;
    }

    /**
     * Picks the main finger touchscreen: has multi-touch position + tracking id, is a direct
     * (screen) input, and is not a pen, fingerprint sensor or virtual device. Biggest one wins.
     */
    private String findTouch() {
        String out = sh("getevent -pl 2>&1");
        String best = null;
        long bestArea = -1;
        for (int pass = 0; pass < 2 && best == null; pass++) {
            for (String blk : out.split("add device ")) {
                if (!blk.contains("ABS_MT_POSITION_X") || !blk.contains("ABS_MT_TRACKING_ID")) continue;
                if (blk.contains("BTN_TOOL_PEN") || blk.contains("BTN_STYLUS")) continue;
                if (pass == 0 && !blk.contains("INPUT_PROP_DIRECT")) continue;
                Matcher nm = Pattern.compile("name:\\s*\"([^\"]*)\"").matcher(blk);
                if (nm.find() && badName(nm.group(1).toLowerCase(Locale.ROOT))) continue;
                Matcher d = Pattern.compile("(/dev/input/event\\d+)").matcher(blk);
                Matcher x = Pattern.compile("ABS_MT_POSITION_X\\s*:.*?max (\\d+)").matcher(blk);
                Matcher y = Pattern.compile("ABS_MT_POSITION_Y\\s*:.*?max (\\d+)").matcher(blk);
                Matcher mj = Pattern.compile("ABS_MT_TOUCH_MAJOR\\s*:.*?max (\\d+)").matcher(blk);
                if (d.find() && x.find() && y.find()) {
                    int mx = Integer.parseInt(x.group(1)), my = Integer.parseInt(y.group(1));
                    long area = (long) mx * my;
                    if (area > bestArea) {
                        bestArea = area;
                        best = d.group(1);
                        rawMaxX = mx;
                        rawMaxY = my;
                        rawMaxMajor = mj.find() ? Integer.parseInt(mj.group(1)) : 0;
                    }
                }
            }
        }
        return best;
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
            // Right rotation from the very first touch, not after the first projection pass.
            try { curRot = rotation(); } catch (Throwable ignored) { }

            // If this process is stopped (not killed with -9), always give the touchscreen back.
            if (!hookSet) {
                hookSet = true;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try { FileInputStream t = touchIn; if (t != null) t.close(); } catch (Throwable ignored) { }
                    try { Process k = keys; if (k != null) k.destroyForcibly(); } catch (Throwable ignored) { }
                }));
            }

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
        try { FileInputStream t = touchIn; if (t != null) t.close(); } catch (Throwable ignored) { }
    }

    private void relayLoop(int logicalH) {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); }
        catch (Throwable ignored) { }
        final int MAX = 32;                       // Android allows pointer ids 0..31
        int sz = android.os.Process.is64Bit() ? 24 : 16;
        byte[] buf = new byte[sz];
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        boolean[] act = new boolean[MAX];          // slot currently has a finger
        boolean[] gone = new boolean[MAX];         // a lift was seen in this scan
        boolean[] restart = new boolean[MAX];      // new finger took over the slot inside one scan
        boolean[] ignored = new boolean[MAX];      // contacts the mistouch guard rejected
        int[] rx = new int[MAX], ry = new int[MAX], major = new int[MAX];
        int[] tid = new int[MAX], bigFrames = new int[MAX], sentX = new int[MAX], sentY = new int[MAX];
        int[] fx = new int[MAX], fy = new int[MAX], hold = new int[MAX];   // filtered position actually sent
        long[] born = new long[MAX];
        java.util.Arrays.fill(tid, -1);
        ArrayList<Integer> order = new ArrayList<>();
        int slot = 0;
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
                    if (code == 0x2f) {
                        slot = Math.max(0, Math.min(MAX - 1, val));
                    } else if (code == 0x39) {
                        if (val < 0) {
                            if (act[slot]) gone[slot] = true;
                            act[slot] = false;
                        } else {
                            // A lift and a new tap can arrive merged in the same slot inside one scan
                            // (left/right fast taps). That is a NEW finger, not the old one sliding.
                            if (gone[slot] || (act[slot] && tid[slot] >= 0 && tid[slot] != val)) restart[slot] = true;
                            act[slot] = true;
                        }
                        tid[slot] = val;
                    } else if (code == 0x35) rx[slot] = val;
                    else if (code == 0x36) ry[slot] = val;
                    else if (code == 0x30) major[slot] = val;      // contact size
                } else if (type == 0 && code == 0) {
                    long now = SystemClock.uptimeMillis();
                    for (int s = 0; s < MAX; s++) {
                        if (restart[s]) ignored[s] = false;        // a new finger is judged from scratch
                        if (!act[s]) { ignored[s] = false; major[s] = 0; bigFrames[s] = 0; continue; }
                        if (palmGuard && rawMaxMajor > 0) {
                            // Palm guard: a big contact is rejected when it lands, or during the first
                            // 150 ms if it stays big. A finger that is already held is never cut off,
                            // even if you press harder.
                            boolean big = major[s] > rawMaxMajor * 0.75;
                            bigFrames[s] = big ? bigFrames[s] + 1 : 0;
                            boolean isNew = restart[s] || !order.contains(s);
                            if (big && (isNew || (bigFrames[s] >= 2 && now - born[s] < 150))) ignored[s] = true;
                        }
                    }
                    // ghost guard: a human cannot land 4+ fingers in the very same instant
                    int fresh = 0;
                    for (int s = 0; s < MAX; s++) {
                        if (act[s] && !ignored[s] && (restart[s] || !order.contains(s))) fresh++;
                    }
                    boolean burst = ghostGuard && fresh >= 4;

                    // slide guard: a finger cannot cross a third of the screen in one touch report.
                    // Such a jump is a glitch (it would "teleport" the finger onto another button),
                    // so it is held back for up to 2 reports; a real fast swipe still gets through.
                    for (int s : order) {
                        if (!act[s]) continue;
                        boolean jump = Math.abs(rx[s] - fx[s]) > rawMaxX * 0.35
                                || Math.abs(ry[s] - fy[s]) > rawMaxY * 0.35;
                        if (jump && hold[s] < 2) { hold[s]++; }
                        else { hold[s] = 0; fx[s] = rx[s]; fy[s] = ry[s]; }
                    }

                    // 1) lifts first (also fingers that were replaced inside this scan)
                    for (int i = order.size() - 1; i >= 0; i--) {
                        int s = order.get(i);
                        if (!act[s] || ignored[s] || restart[s]) {
                            emit(order, fx, fy, sentX, sentY, i, 1, downTime, logicalH);
                            order.remove(i);
                        }
                    }
                    // 2) new fingers
                    for (int s = 0; s < MAX; s++) {
                        if (act[s] && !ignored[s] && !order.contains(s)) {
                            // ghost guard: simultaneous burst, or more fingers than your limit
                            if (ghostGuard && (burst || order.size() >= maxFingers)) { ignored[s] = true; continue; }
                            // edge guard: only judged where the finger first lands, so a finger that
                            // starts inside and slides toward the edge keeps working
                            if (edgePx > 0 && curRot % 2 == 1 && inEdge(ry[s])) { ignored[s] = true; continue; }
                            order.add(s);
                            fx[s] = rx[s]; fy[s] = ry[s]; hold[s] = 0;
                            born[s] = now;
                            if (order.size() == 1) downTime = now;
                            emit(order, fx, fy, sentX, sentY, order.size() - 1, 0, downTime, logicalH);
                        }
                    }
                    // 3) moves: only if some finger is not where the game last saw it
                    boolean dirty = false;
                    for (int s : order) {
                        if (fx[s] != sentX[s] || fy[s] != sentY[s]) { dirty = true; break; }
                    }
                    if (dirty) emit(order, fx, fy, sentX, sentY, 0, 2, downTime, logicalH);

                    for (int s = 0; s < MAX; s++) { gone[s] = false; restart[s] = false; }
                }
            }
        } catch (Throwable e) {
            if (relayOn) {
                android.util.Log.e("PocoStretch", "relay stopped", e);
                end();
            }
        }
    }

    /** Sends one touch event, and remembers where every finger was when the game last saw it. */
    private void emit(ArrayList<Integer> order, int[] rx, int[] ry, int[] sentX, int[] sentY,
                      int idx, int kind, long downTime, int logicalH) throws Exception {
        sendTouch(order, rx, ry, idx, kind, downTime, logicalH);
        for (int s : order) { sentX[s] = rx[s]; sentY[s] = ry[s]; }
    }

    /** True if this raw Y is within the edge strip at either short end of a landscape screen. */
    private boolean inEdge(int rawY) {
        double py = Math.max(0, Math.min(1, rawY / (double) Math.max(1, rawMaxY))) * (physH - 1);
        return Math.min(py, (physH - 1) - py) < edgePx;
    }

    /**
     * Raw touch -> natural (portrait) pixels -> rotated landscape/portrait screen -> "logical"
     * coordinates, which is what the game thinks the screen is. Uses (size - 1) everywhere so the
     * first and last pixel map exactly and nothing drifts at the edges.
     * kind: 0 = down, 1 = up, 2 = move. idx = index of the finger that changed.
     */
    private void sendTouch(ArrayList<Integer> order, int[] rx, int[] ry, int idx, int kind,
                           long downTime, int logicalH) throws Exception {
        int n = order.size();
        MotionEvent.PointerProperties[] pp = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] pc = new MotionEvent.PointerCoords[n];
        int rot = curRot;
        double lw = logS - 1, lh = logicalH - 1;              // logical size: short side, long side
        for (int i = 0; i < n; i++) {
            int s = order.get(i);
            pp[i] = new MotionEvent.PointerProperties();
            pp[i].id = s;
            pp[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            double nx = Math.max(0, Math.min(1, rx[s] / (double) Math.max(1, rawMaxX)));
            double ny = Math.max(0, Math.min(1, ry[s] / (double) Math.max(1, rawMaxY)));
            double lx, ly;
            switch (rot) {
                case 1:  lx = ny * lh;        ly = (1 - nx) * lw;  break;   // landscape, top at left
                case 2:  lx = (1 - nx) * lw;  ly = (1 - ny) * lh;  break;   // upside-down portrait
                case 3:  lx = (1 - ny) * lh;  ly = nx * lw;        break;   // landscape, top at right
                default: lx = nx * lw;        ly = ny * lh;                  // portrait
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

    private void startKeys() {
        Thread t = new Thread(() -> {
            try {
                // exec: getevent replaces the shell, so destroying the process really kills it
                keys = new ProcessBuilder("sh", "-c", "exec getevent -l 2>&1")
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
        try { Process k = keys; if (k != null) k.destroyForcibly(); } catch (Throwable ignored) { }
    }

    // ---- SurfaceControl projection (fill mode only) ----

    private int rotation() throws Exception {
        if (wms == null) {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder wb = (IBinder) sm.getMethod("getService", String.class).invoke(null, "window");
            wms = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, wb);
            getRotation = wms.getClass().getMethod("getDefaultDisplayRotation");
        }
        return (int) getRotation.invoke(wms);
    }

    private int currentRotation() {
        try { return rotation(); } catch (Throwable e) { return -1; }
    }

    private synchronized boolean applyProjection(int logicalH) {
        if (ended) return false;
        try {
            int rot = rotation();
            curRot = rot;
            boolean land = rot % 2 == 1;
            Rect from, to;
            if (land) {
                from = new Rect(0, 0, logicalH, logS);
                to = new Rect(0, 0, physH, physW);
            } else {
                from = new Rect(0, 0, logS, logicalH);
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
