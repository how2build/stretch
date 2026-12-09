package com.pocostretch;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.os.Build;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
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
import java.util.Locale;
import java.util.function.Consumer;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private static final int BG = 0xFF0D1120, CARD = 0xFF1A2138, ACCENT = 0xFFFF8A1F,
            GREEN = 0xFF3DDC84, RED = 0xFFFF6B6B, GREY = 0xFF9AA3BA;
    private static final String[] NAMES = {"16:9", "16:10", "3:2", "4:3 iPad"};
    private static final double[] RATIOS = {16 / 9.0, 1.6, 1.5, 4 / 3.0};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Button[] presets = new Button[RATIOS.length];
    private SharedPreferences saved;
    private TextView status, ratioText;
    private CheckBox stretch, allow;
    private SeekBar slider;
    private double ratio;
    static final int NOTIF = 7;
    private int request, answered;
    private Runnable tick;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        saved = getSharedPreferences("settings", MODE_PRIVATE);
        ratio = saved.getFloat("ratio", 1.6f);

        LinearLayout page = column();
        page.setPadding(dp(18), dp(24), dp(18), dp(24));

        LinearLayout header = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        header.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView title = text("PocoStretch", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(14), 0, 0, 0);
        header.addView(title);
        page.addView(header);

        LinearLayout statusCard = card(page);
        status = text("Start Shizuku, then tap Connect", 14, GREY);
        status.setTextIsSelectable(true);
        statusCard.addView(status);
        statusCard.addView(button("Connect", CARD, this::connect));

        LinearLayout shape = card(page);
        ratioText = text("", 18, Color.WHITE);
        shape.addView(ratioText);
        LinearLayout buttons = row();
        for (int i = 0; i < RATIOS.length; i++) {
            double value = RATIOS[i];
            presets[i] = button(NAMES[i], CARD, () -> select(value));
            presets[i].setPadding(0, 0, 0, 0);
            presets[i].setTextSize(13);
            buttons.addView(presets[i], new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        shape.addView(buttons);
        // Custom shape: 1.33 to 1.78 in steps of 0.01.
        slider = new SeekBar(this);
        slider.setMax(45);
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setPadding(dp(16), dp(14), dp(16), dp(14));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (fromUser) select((133 + p) / 100.0);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        shape.addView(slider);
        stretch = new CheckBox(this);
        stretch.setText("Fill black bars (stretch + touch relay, experimental)");
        stretch.setTextColor(Color.WHITE);
        stretch.setButtonTintList(ColorStateList.valueOf(ACCENT));
        stretch.setChecked(saved.getBoolean("fill", false));
        stretch.setOnCheckedChangeListener((v, on) -> saved.edit().putBoolean("fill", on).apply());
        shape.addView(stretch);
        allow = new CheckBox(this);
        allow.setText("Allow Play with Fill (only after Test worked)");
        allow.setTextColor(Color.WHITE);
        allow.setButtonTintList(ColorStateList.valueOf(ACCENT));
        allow.setChecked(saved.getBoolean("fillplay", false));
        allow.setOnCheckedChangeListener((v, on) -> saved.edit().putBoolean("fillplay", on).apply());
        shape.addView(allow);

        page.addView(button("PLAY CODM", ACCENT, () -> play(ratio)));
        page.addView(button("Test for 10 seconds", CARD, () -> start(ratio, "")));
        page.addView(button("Reset screen", CARD, this::connect));

        TextView help = text("Screen stuck? Tap Reset screen, or run: wm size reset", 12, GREY);
        help.setPadding(0, dp(12), 0, 0);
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
        // Remove the reset notification if nothing is stretched anymore.
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return;
        } catch (Throwable e) { return; }
        new Thread(() -> {
            String out = shell("[ -f " + StretchService.PID + " ] && echo ON");
            if (!out.contains("ON")) main.post(this::cancelNotice);
        }).start();
    }

    private void notice(boolean test) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("reset", "Reset screen",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent tap = PendingIntent.getBroadcast(this, 0, new Intent(this, ResetReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, "reset")
                .setSmallIcon(android.R.drawable.ic_menu_revert)
                .setContentTitle("Screen is stretched")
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
        show("Test running. Auto reset in " + left + " s\nVolume Down x3 = reset now", ACCENT);
        tick = () -> countdown(left - 1);
        main.postDelayed(tick, 1000);
    }

    private void select(double value) {
        ratio = value;
        saved.edit().putFloat("ratio", (float) value).apply();
        ratioText.setText(String.format(Locale.US, "Screen shape  %.2f : 1", value));
        slider.setProgress((int) Math.round(value * 100) - 133);
        for (int i = 0; i < RATIOS.length; i++) {
            boolean on = Math.abs(RATIOS[i] - value) < 0.002;
            presets[i].setBackground(round(on ? ACCENT : 0xFF2A3354));
        }
    }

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

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = column();
        c.setBackground(round(CARD));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(16);
        parent.addView(c, p);
        return c;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(14));
        d.setStroke(dp(1), 0xFF35406A);
        return d;
    }

    private Button button(String label, int color, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(color == ACCENT ? BG : Color.WHITE);
        b.setBackground(round(color == CARD ? 0xFF2A3354 : color));
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(color == ACCENT ? 64 : 48));
        p.topMargin = dp(10);
        b.setLayoutParams(p);
        return b;
    }

    private void show(String message, int color) {
        status.setText(message);
        status.setTextColor(color);
    }

    /** True if Shizuku can be used; otherwise says why. */
    private boolean ready() {
        try {
            if (!Shizuku.pingBinder()) {
                show("Shizuku is not running (or force stop this app and reopen it)", RED);
                return false;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(1);
                show("Allow the request, then tap the button again", ACCENT);
                return false;
            }
            return true;
        } catch (Throwable e) {
            show("Shizuku error: " + e, RED);
            return false;
        }
    }

    /** Also the reset button: ends any session and restores the screen. */
    private void connect() {
        if (!ready()) return;
        stopTick();
        cancelNotice();
        run("rm -f " + StretchService.PID + "\nwm size reset && echo OK\nwm size",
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
                + " '" + game + "' >" + log + " 2>&1 </dev/null &\n"
                + "i=0\n"
                + "while [ $i -lt 15 ] && ! grep -q '^RESULT:' " + log + " 2>/dev/null; do sleep 1; i=$((i+1)); done\n"
                + "cat " + log;
        run(cmd, out -> {
            show(out.isEmpty() ? "Helper gave no output. Tap Reset screen." : out.trim(),
                    out.contains("RESULT: Applied") ? GREEN : RED);
            if (out.contains("RESULT: Applied")) {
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
        show("Working...", ACCENT);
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
