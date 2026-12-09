package com.pocostretch;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.Consumer;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    // H2B look: near-black, cyan + violet glow
    private static final int BG = 0xFF07080F, CARD = 0xFF11131F, LINE = 0xFF262A44,
            CYAN = 0xFF00E5FF, VIOLET = 0xFF8B5CFF, DIM = 0xFF8E94B3,
            GREEN = 0xFF35F2A0, RED = 0xFFFF5C7A, CHIP = 0xFF1B1F33;
    private static final String[] NAMES = {"16:9", "16:10", "3:2", "4:3"};
    private static final double[] RATIOS = {16 / 9.0, 1.6, 1.5, 4 / 3.0};
    static final int NOTIF = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Button[] presets = new Button[RATIOS.length];
    private final ArrayList<Button> hzButtons = new ArrayList<>();
    private int[] hzValues = {0};
    private SharedPreferences saved;
    private TextView status, ratioText, pingText;
    private CheckBox stretch, allow, gmDnd, gmAnim, gmKill, palm, ghost;
    private SeekBar slider;
    private double ratio;
    private int hz, edgeMm;
    private float sharp = 1.0f;
    private TextView healthText;
    private CheckBox wifiLow, bright;
    private int eqLevel;
    private final ArrayList<Button> eqButtons = new ArrayList<>();
    private int maxF = 8;
    private final ArrayList<Button> fingerButtons = new ArrayList<>();
    private static final int[] FINGERS = {6, 8, 10};
    private final ArrayList<Button> sharpButtons = new ArrayList<>();
    private static final float[] SCALES = {1.0f, 1.25f, 1.5f};
    private final ArrayList<Button> edgeButtons = new ArrayList<>();
    private static final int[] EDGES = {0, 3, 5};
    private int request, answered;
    private Runnable tick;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        saved = getSharedPreferences("settings", MODE_PRIVATE);
        ratio = saved.getFloat("ratio", 1.6f);

        LinearLayout page = column();
        page.setPadding(dp(16), dp(22), dp(16), dp(28));

        // ---- header ----
        LinearLayout header = row();
        header.setBackground(gradient(0xFF1A1442, 0xFF0B2A3A, 22));
        header.setPadding(dp(18), dp(18), dp(18), dp(18));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        header.addView(logo, new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout names = column();
        names.setPadding(dp(14), 0, 0, 0);
        TextView title = text("H2B", 34, Color.WHITE);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        title.setLetterSpacing(0.12f);
        TextView sub = text("STRETCH  \u2022  TOUCH  \u2022  SPEED", 11, CYAN);
        sub.setLetterSpacing(0.2f);
        names.addView(title);
        names.addView(sub);
        header.addView(names);
        page.addView(header, matchWrap(0));

        // ---- status ----
        LinearLayout statusCard = card(page, "STATUS");
        status = text("Start Shizuku, then tap Connect", 14, DIM);
        status.setTextIsSelectable(true);
        statusCard.addView(status);
        statusCard.addView(button("Connect", CHIP, this::connect));

        // ---- screen shape ----
        LinearLayout shape = card(page, "SCREEN SHAPE");
        ratioText = text("", 20, Color.WHITE);
        ratioText.setTypeface(Typeface.DEFAULT_BOLD);
        shape.addView(ratioText);
        LinearLayout chips = row();
        for (int i = 0; i < RATIOS.length; i++) {
            double value = RATIOS[i];
            presets[i] = chip(NAMES[i], () -> select(value));
            chips.addView(presets[i], chipParams());
        }
        shape.addView(chips, matchWrap(8));
        slider = new SeekBar(this);
        slider.setMax(45);
        slider.setProgressTintList(ColorStateList.valueOf(CYAN));
        slider.setThumbTintList(ColorStateList.valueOf(CYAN));
        slider.setPadding(dp(16), dp(14), dp(16), dp(6));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (fromUser) select((133 + p) / 100.0);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        shape.addView(slider);
        stretch = check("Fill black bars  (stretch + touch relay)", saved.getBoolean("fill", false), "fill");
        shape.addView(stretch);
        allow = check("Allow Play with Fill  (only after Test worked)", saved.getBoolean("fillplay", false), "fillplay");
        shape.addView(allow);

        // ---- refresh rate ----
        LinearLayout hzCard = card(page, "REFRESH RATE");
        hzValues = supportedRates();
        if (hzValues.length <= 1) {
            hzCard.addView(text("Your screen only supports "
                    + (hzValues.length == 1 ? hzValues[0] : 60) + " Hz, nothing to boost.", 14, DIM));
            hz = 0;
        } else {
            hzCard.addView(text("Locks your screen to the speed you pick while you play, "
                    + "and puts it back after. Your screen supports: " + joinRates(hzValues) + " Hz.", 13, DIM));
            LinearLayout hzRow = row();
            int def = hzValues[hzValues.length - 1];
            hz = saved.getInt("hz", def);
            for (int v : hzValues) {
                Button b = chip(v == 0 ? "Off" : v + " Hz", () -> pickHz(v));
                hzButtons.add(b);
                hzRow.addView(b, chipParams());
            }
            hzCard.addView(hzRow, matchWrap(10));
            pickHz(hz);
        }

        // ---- sharpness ----
        LinearLayout shCard = card(page, "PICTURE SHARPNESS");
        shCard.addView(text("Stretching blurs the picture a little. This makes the game draw extra pixels "
                + "and shrink them back, so it looks sharper. It costs FPS and makes the phone warmer, "
                + "so try 1.25x first.", 13, DIM));
        LinearLayout shRow = row();
        sharp = saved.getFloat("sharp", 1.0f);
        for (float v : SCALES) {
            Button b = chip(v == 1.0f ? "Normal" : v + "x", () -> pickSharp(v));
            sharpButtons.add(b);
            shRow.addView(b, chipParams());
        }
        shCard.addView(shRow, matchWrap(10));
        pickSharp(sharp);

        // ---- footstep sound ----
        LinearLayout eqCard = card(page, "FOOTSTEP SOUND  (experimental)");
        eqCard.addView(text("Boosts the sound range where footsteps are (a smooth bell around 3 kHz), trims "
                + "rumbling bass, and lifts quiet sounds while easing loud bursts so steps stand out next "
                + "to gunfire. A limiter stops clipping. Android or HyperOS may refuse parts of it: the "
                + "status line tells you which. Keep your volume sensible.", 13, DIM));
        LinearLayout eqRow = row();
        eqLevel = saved.getInt("eq", 0);
        String[] eqNames = {"Off", "Light", "Balanced", "Strong", "MAX"};
        for (int i = 0; i < eqNames.length; i++) {
            int v = i;
            Button b = chip(eqNames[i], () -> pickEq(v));
            eqButtons.add(b);
            eqRow.addView(b, chipParams());
        }
        eqCard.addView(eqRow, matchWrap(10));
        pickEq(eqLevel);

        // ---- crosshair ----
        LinearLayout xhCard = card(page, "CUSTOM CROSSHAIR");
        xhCard.addView(text("Draws your own crosshair in the middle of the screen. It is click-through, so "
                + "it never blocks your touches. Needs the \"Display over other apps\" permission. "
                + "Some games do not allow overlays in online matches, so check the game's rules first.", 13, DIM));
        xhOn = check("Show crosshair while I play", saved.getBoolean("xh", false), "xh");
        xhCard.addView(xhOn);
        xhCard.addView(text("Shape", 13, Color.WHITE), matchWrap(6));
        xhCard.addView(chipRow(CrosshairService.STYLE_NAMES, xhStyleButtons, "xhStyle", 3), matchWrap(6));
        xhCard.addView(slider("Size", 8, 120, "xhSizeDp", 26, "dp"), matchWrap(10));
        xhCard.addView(slider("Line thickness", 1, 8, "xhThick", 2, "dp"), matchWrap(4));
        xhCard.addView(text("Colour", 13, Color.WHITE), matchWrap(10));
        xhCard.addView(chipRow(CrosshairService.COLOR_NAMES, xhColorButtons, "xhColor", 0), matchWrap(6));
        xhCard.addView(text("Opacity", 13, Color.WHITE), matchWrap(10));
        xhCard.addView(chipRow(new String[]{"50%", "75%", "100%"}, xhAlphaButtons, "xhAlpha", 2), matchWrap(6));
        xhCard.addView(button("Preview for 5 seconds", CHIP, this::previewCrosshair));

        // ---- game mode ----
        LinearLayout gmCard = card(page, "GAME MODE");
        gmCard.addView(text("Pick what you want while you play. Settings are put back when you leave "
                + "the game or tap Reset.", 13, DIM));
        gmDnd = check("Do Not Disturb  (no pop-ups or calls)", saved.getBoolean("gmDnd", true), "gmDnd");
        gmAnim = check("Faster animations", saved.getBoolean("gmAnim", true), "gmAnim");
        gmKill = check("Close cached background apps  (they reopen later)", saved.getBoolean("gmKill", false), "gmKill");
        gmCard.addView(gmDnd);
        gmCard.addView(gmAnim);
        gmCard.addView(gmKill);
        wifiLow = check("Wi-Fi low-latency mode  (steadier ping on Wi-Fi)", saved.getBoolean("wifiLow", false), "wifiLow");
        bright = check("Brightness boost  (about 85%, puts it back after)", saved.getBoolean("bright", false), "bright");
        gmCard.addView(wifiLow);
        gmCard.addView(bright);

        // ---- mistouch guard ----
        LinearLayout mtCard = card(page, "MISTOUCH + GHOST GUARD");
        mtCard.addView(text("Only works with Fill ON (it needs the touch relay). It ignores accidental "
                + "touches from your palm or grip. Start small and test: a guard that is too strong "
                + "can block real taps near the edges.", 13, DIM));
        mtCard.addView(text("Edge guard: ignores new touches that land this close to the left/right ends "
                + "(a finger already down is never cut off)", 13, Color.WHITE), matchWrap(10));
        LinearLayout edgeRow = row();
        edgeMm = saved.getInt("edgeMm", 0);
        for (int v : EDGES) {
            Button b = chip(v == 0 ? "Off" : v + " mm", () -> pickEdge(v));
            edgeButtons.add(b);
            edgeRow.addView(b, chipParams());
        }
        mtCard.addView(edgeRow, matchWrap(8));
        pickEdge(edgeMm);
        palm = check("Palm guard  (ignores contacts much bigger than a fingertip)",
                saved.getBoolean("palm", false), "palm");
        mtCard.addView(palm);
        ghost = check("Ghost guard  (ignores 4+ touches at the same instant, and fingers over the limit)",
                saved.getBoolean("ghost", false), "ghost");
        mtCard.addView(ghost);
        mtCard.addView(text("Finger limit for Ghost guard (6-finger players: pick 8 or 10)", 13, Color.WHITE), matchWrap(8));
        LinearLayout fRow = row();
        maxF = saved.getInt("maxF", 8);
        for (int v : FINGERS) {
            Button b = chip(v + " fingers", () -> pickFingers(v));
            fingerButtons.add(b);
            fRow.addView(b, chipParams());
        }
        mtCard.addView(fRow, matchWrap(8));
        pickFingers(maxF);

        // ---- phone health ----
        LinearLayout healthCard = card(page, "PHONE HEALTH");
        healthText = text("", 14, DIM);
        healthCard.addView(healthText);
        healthCard.addView(button("Refresh", CHIP, this::refreshHealth));
        refreshHealth();

        // ---- ping ----
        LinearLayout pingCard = card(page, "PING CHECK");
        pingText = text("Tap to measure your internet delay.", 14, DIM);
        pingCard.addView(pingText);
        pingCard.addView(button("Check ping", CHIP, this::ping));

        // ---- actions ----
        page.addView(bigButton("PLAY CODM", () -> play(ratio)), matchWrap(18, 66));
        page.addView(button("Test  (resets by itself)", CHIP, () -> start(ratio, "")));
        page.addView(button("Reset screen", CHIP, this::connect));

        TextView help = text("Screen stuck?  Volume Down x3, or the notification, or: wm size reset", 12, DIM);
        help.setPadding(0, dp(14), 0, 0);
        page.addView(help);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFitsSystemWindows(true);
        scroll.addView(page);
        setContentView(scroll);
        select(ratio);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (healthText != null) refreshHealth();
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return;
        } catch (Throwable e) { return; }
        new Thread(() -> {
            String out = shell("[ -f " + StretchService.PID + " ] && echo ON");
            if (!out.contains("ON")) main.post(this::cancelNotice);
        }).start();
    }

    private void refreshHealth() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) { healthText.setText("Could not read battery info."); return; }
        double temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;
        int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        boolean charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        String verdict = temp < 38 ? "Cool, good to play" : temp < 42 ? "Warm, fine for now"
                : "Hot: the phone may slow down. Unplug, remove the case, let it cool.";
        healthText.setText(String.format(Locale.US, "Battery %d%%  •  %.1f °C  •  %s\n%s",
                level, temp, charging ? "charging" : "not charging", verdict));
        healthText.setTextColor(temp < 38 ? GREEN : temp < 42 ? CYAN : RED);
    }

    // ---- refresh rate ----

    /** Rates this screen really supports at its current size, lowest first, with 0 (= Off) in front. */
    private int[] supportedRates() {
        TreeSet<Integer> set = new TreeSet<>();
        try {
            Display d = getDisplay();
            Display.Mode cur = d.getMode();
            for (Display.Mode m : d.getSupportedModes()) {
                if (m.getPhysicalWidth() == cur.getPhysicalWidth()
                        && m.getPhysicalHeight() == cur.getPhysicalHeight()) {
                    set.add(Math.round(m.getRefreshRate()));
                }
            }
        } catch (Throwable ignored) { }
        if (set.size() <= 1) return set.isEmpty() ? new int[]{60} : new int[]{set.first()};
        int[] out = new int[set.size() + 1];
        int i = 1;
        for (int v : set) out[i++] = v;
        return out;
    }

    private static String joinRates(int[] values) {
        StringBuilder sb = new StringBuilder();
        for (int v : values) if (v > 0) sb.append(sb.length() == 0 ? "" : ", ").append(v);
        return sb.toString();
    }

    // ---- crosshair ----

    private CheckBox xhOn;
    private final ArrayList<Button> xhStyleButtons = new ArrayList<>(),
            xhColorButtons = new ArrayList<>(), xhAlphaButtons = new ArrayList<>();

    /** Labelled slider (min..max) that stores its value under `key`. */
    private LinearLayout slider(String label, int min, int max, String key, int def, String unit) {
        LinearLayout box = column();
        TextView t = text("", 13, Color.WHITE);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgressTintList(ColorStateList.valueOf(CYAN));
        bar.setThumbTintList(ColorStateList.valueOf(CYAN));
        int cur = Math.max(min, Math.min(max, saved.getInt(key, def)));
        bar.setProgress(cur - min);
        t.setText(label + ":  " + cur + " " + unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                t.setText(label + ":  " + (min + p) + " " + unit);
                if (fromUser) saved.edit().putInt(key, min + p).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        box.addView(t);
        box.addView(bar);
        return box;
    }

    /** A row of chips that stores the picked index under `key`. */
    private LinearLayout chipRow(String[] labels, ArrayList<Button> into, String key, int def) {
        LinearLayout r = row();
        int cur = saved.getInt(key, def);
        for (int i = 0; i < labels.length; i++) {
            int v = i;
            Button b = chip(labels[i], () -> {
                saved.edit().putInt(key, v).apply();
                for (int k = 0; k < into.size(); k++) styleChip(into.get(k), k == v);
            });
            b.setTextSize(labels.length > 4 ? 11 : 13);
            styleChip(b, i == cur);
            into.add(b);
            r.addView(b, chipParams());
        }
        return r;
    }

    /** How much the stretched picture widens things sideways (1 = not stretched). */
    private float crosshairStretch() {
        try {
            if (!stretch.isChecked()) return 1f;
            Display.Mode m = getDisplay().getMode();
            double pl = Math.max(m.getPhysicalWidth(), m.getPhysicalHeight());
            double ps = Math.min(m.getPhysicalWidth(), m.getPhysicalHeight());
            return (float) ((pl / ps) / ratio);
        } catch (Throwable e) {
            return 1f;
        }
    }

    private boolean overlayAllowed() {
        if (android.provider.Settings.canDrawOverlays(this)) return true;
        show("Crosshair needs \"Display over other apps\". Allow it, then come back.", RED);
        startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + getPackageName())));
        return false;
    }

    private void previewCrosshair() {
        if (!overlayAllowed()) return;
        startService(new Intent(this, CrosshairService.class)
                .putExtra("preview", true).putExtra("xstretch", 1f));
    }

    private void launchCrosshair() {
        if (xhOn == null || !xhOn.isChecked()) return;
        if (!android.provider.Settings.canDrawOverlays(this)) {
            status.append("\nCrosshair is on but needs \"Display over other apps\" (allow it in H2B).");
            return;
        }
        startService(new Intent(this, CrosshairService.class).putExtra("xstretch", crosshairStretch()));
    }

    private void pickEq(int value) {
        eqLevel = value;
        saved.edit().putInt("eq", value).apply();
        for (int i = 0; i < eqButtons.size(); i++) styleChip(eqButtons.get(i), i == value);
    }

    private void pickFingers(int value) {
        maxF = value;
        saved.edit().putInt("maxF", value).apply();
        for (int i = 0; i < fingerButtons.size(); i++) styleChip(fingerButtons.get(i), FINGERS[i] == value);
    }

    private void pickSharp(float value) {
        sharp = value;
        saved.edit().putFloat("sharp", value).apply();
        for (int i = 0; i < sharpButtons.size(); i++) styleChip(sharpButtons.get(i), SCALES[i] == value);
    }

    private void pickEdge(int value) {
        edgeMm = value;
        saved.edit().putInt("edgeMm", value).apply();
        for (int i = 0; i < edgeButtons.size(); i++) styleChip(edgeButtons.get(i), EDGES[i] == value);
    }

    private void pickHz(int value) {
        hz = value;
        saved.edit().putInt("hz", value).apply();
        for (int i = 0; i < hzButtons.size(); i++) {
            styleChip(hzButtons.get(i), hzValues[i] == value);
        }
    }

    // ---- ping ----

    private void ping() {
        pingText.setText("Measuring...");
        pingText.setTextColor(CYAN);
        new Thread(() -> {
            long best = Long.MAX_VALUE, sum = 0;
            int ok = 0;
            for (int i = 0; i < 5; i++) {
                long t0 = System.nanoTime();
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress("1.1.1.1", 443), 2000);
                    long ms = (System.nanoTime() - t0) / 1000000;
                    best = Math.min(best, ms);
                    sum += ms;
                    ok++;
                } catch (Exception ignored) { }
                try { Thread.sleep(120); } catch (InterruptedException ignored) { }
            }
            String net = "network";
            try {
                ConnectivityManager cm = getSystemService(ConnectivityManager.class);
                NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) net = "Wi-Fi";
                else if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) net = "mobile data";
            } catch (Throwable ignored) { }
            final String where = net;
            final int count = ok;
            final long avg = ok > 0 ? sum / ok : 0, low = best;
            main.post(() -> {
                if (count == 0) {
                    pingText.setText("No answer. Check your internet.");
                    pingText.setTextColor(RED);
                    return;
                }
                String verdict = avg < 40 ? "Great" : avg < 80 ? "Okay" : "High";
                pingText.setText(verdict + ": about " + avg + " ms (best " + low + " ms) on " + where
                        + "\nThis is your internet delay to Cloudflare, not CODM's server."
                        + (avg >= 80 ? "\nTry 5 GHz Wi-Fi close to the router, pause downloads, and pick a nearer CODM server." : ""));
                pingText.setTextColor(avg < 40 ? GREEN : avg < 80 ? CYAN : RED);
            });
        }).start();
    }

    // ---- notification / countdown ----

    private void notice(boolean test) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("reset", "Reset screen",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent tap = PendingIntent.getBroadcast(this, 0, new Intent(this, ResetReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, "reset")
                .setSmallIcon(android.R.drawable.ic_menu_revert)
                .setContentTitle("H2B is active")
                .setContentText("Tap to reset screen (or press Volume Down 3 times)")
                .setContentIntent(tap)
                .addAction(new Notification.Action.Builder(null, "Reset screen", tap).build())
                .setOngoing(true).setAutoCancel(true);
        if (test) b.setTimeoutAfter(30000);
        nm.notify(NOTIF, b.build());
    }

    private void cancelNotice() {
        getSystemService(NotificationManager.class).cancel(NOTIF);
    }

    private void stopTick() {
        if (tick != null) main.removeCallbacks(tick);
        tick = null;
    }

    private void countdown(int left) {
        stopTick();
        if (left <= 0) {
            show("\u25CF Test over, screen is back to normal", GREEN);
            cancelNotice();
            return;
        }
        show("Test running. Auto reset in " + left + " s\nVolume Down x3 = reset now", CYAN);
        tick = () -> countdown(left - 1);
        main.postDelayed(tick, 1000);
    }

    private void select(double value) {
        ratio = value;
        saved.edit().putFloat("ratio", (float) value).apply();
        ratioText.setText(String.format(Locale.US, "%.2f : 1", value));
        slider.setProgress((int) Math.round(value * 100) - 133);
        for (int i = 0; i < RATIOS.length; i++) {
            styleChip(presets[i], Math.abs(RATIOS[i] - value) < 0.002);
        }
    }

    // ---- small UI helpers ----

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams matchWrap(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        return p;
    }

    private LinearLayout.LayoutParams matchWrap(int topDp, int heightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp));
        p.topMargin = dp(topDp);
        return p;
    }

    private LinearLayout.LayoutParams chipParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(46), 1);
        p.setMargins(dp(3), 0, dp(3), 0);
        return p;
    }

    private LinearLayout card(LinearLayout parent, String label) {
        LinearLayout c = column();
        GradientDrawable d = new GradientDrawable();
        d.setColor(CARD);
        d.setCornerRadius(dp(18));
        d.setStroke(dp(1), LINE);
        c.setBackground(d);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        TextView t = text(label, 11, CYAN);
        t.setLetterSpacing(0.2f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(8));
        c.addView(t);
        parent.addView(c, matchWrap(14));
        return c;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable gradient(int from, int to, int radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{from, to});
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable solid(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private Button chip(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setPadding(0, 0, 0, 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> action.run());
        styleChip(b, false);
        return b;
    }

    private void styleChip(Button b, boolean on) {
        b.setBackground(on ? gradient(VIOLET, CYAN, 12) : solid(CHIP, 12));
        b.setTextColor(on ? BG : Color.WHITE);
        b.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private Button button(String label, int color, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackground(solid(color, 14));
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> action.run());
        b.setLayoutParams(matchWrap(10, 48));
        return b;
    }

    private Button bigButton(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        b.setLetterSpacing(0.15f);
        b.setTextColor(BG);
        b.setBackground(gradient(VIOLET, CYAN, 18));
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private CheckBox check(String label, boolean on, String key) {
        CheckBox c = new CheckBox(this);
        c.setText(label);
        c.setTextSize(13);
        c.setTextColor(Color.WHITE);
        c.setButtonTintList(ColorStateList.valueOf(CYAN));
        c.setChecked(on);
        c.setOnCheckedChangeListener((v, now) -> saved.edit().putBoolean(key, now).apply());
        return c;
    }

    private void show(String message, int color) {
        status.setText(message);
        status.setTextColor(color);
    }

    // ---- Shizuku + helper ----

    /** True if Shizuku can be used; otherwise says why. */
    private boolean ready() {
        try {
            if (!Shizuku.pingBinder()) {
                show("Shizuku is not running (or force stop this app and reopen it)", RED);
                return false;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(1);
                show("Allow the request, then tap the button again", CYAN);
                return false;
            }
            return true;
        } catch (Throwable e) {
            show("Shizuku error: " + e, RED);
            return false;
        }
    }

    /** Also the reset button: ends any session, restores the screen and refresh rate. */
    private void connect() {
        if (!ready()) return;
        stopTick();
        cancelNotice();
        run("rm -f " + StretchService.PID + "\nwm size reset && echo OK\nwm size\n" + StretchService.RESTORE,
                out -> {
                    boolean ok = out.startsWith("OK");
                    show(ok ? "\u25CF Ready, screen is normal\n" + out.substring(3).trim()
                            : "Failed:\n" + out, ok ? GREEN : RED);
                });
    }

    private void play(double ratio) {
        if (stretch.isChecked() && !allow.isChecked()) {
            show("Fill is Test only until you tick \"Allow Play with Fill\". Do a Test first.", RED);
            return;
        }
        for (String game : new String[]{"com.garena.game.codm", "com.activision.callofduty.shooter"}) {
            if (getPackageManager().getLaunchIntentForPackage(game) != null) {
                start(ratio, game);
                return;
            }
        }
        show("CODM not found", RED);
    }

    /** Starts the helper detached, so it keeps running while you play. */
    private void start(double ratio, String game) {
        if (!ready()) return;
        String log = StretchService.LOG;
        String cmd = "rm -f " + log + "\n"
                + "CLASSPATH='" + getApplicationInfo().sourceDir + "' setsid app_process /system/bin "
                + StretchService.class.getName() + " " + ratio + " " + stretch.isChecked()
                + " '" + game + "' " + hz + " " + gmDnd.isChecked() + " " + gmAnim.isChecked()
                + " " + gmKill.isChecked() + " " + edgeMm + " " + palm.isChecked() + " " + ghost.isChecked() + " " + sharp + " " + maxF + " " + eqLevel + " " + wifiLow.isChecked() + " " + bright.isChecked() + " >" + log + " 2>&1 </dev/null &\n"
                + "i=0\n"
                + "while [ $i -lt 150 ] && ! grep -q '^RESULT:' " + log + " 2>/dev/null; do sleep 0.1; i=$((i+1)); done\n"
                + "cat " + log;
        run(cmd, out -> {
            show(out.isEmpty() ? "Helper gave no output. Tap Reset screen." : out.trim(),
                    out.contains("RESULT: Applied") ? GREEN : RED);
            if (out.contains("RESULT: Applied")) {
                launchCrosshair();
                notice(game.isEmpty());
                if (game.isEmpty()) countdown(stretch.isChecked() ? 20 : 10);
            }
            if (!game.isEmpty() && out.contains("RESULT: Applied")) {
                Intent i = getPackageManager().getLaunchIntentForPackage(game);
                if (i != null) startActivity(i);
            }
        });
    }

    private void run(String cmd, Consumer<String> done) {
        int id = ++request;
        show("Working...", CYAN);
        main.postDelayed(() -> {
            if (id == request && answered != id) show("No answer from Shizuku after 20 s. Restart Shizuku.", RED);
        }, 20000);
        new Thread(() -> {
            String out = shell(cmd);
            main.post(() -> {
                if (id != request) return;
                answered = id;
                done.accept(out);
            });
        }).start();
    }

    /** Shell command through Shizuku. newProcess is private in API 13, hence reflection. */
    static String shell(String cmd) {
        try {
            Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            Process p = (Process) m.invoke(null, new String[]{"sh", "-c", "exec 2>&1\n" + cmd}, null, null);
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            p.waitFor();
            return out.toString();
        } catch (Throwable e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return "Shell error: " + cause;
        }
    }
}
