package com.pocostretch;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private CheckBox stretch;
    private LinearLayout box;
    private int request, answered;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 96, 48, 48);
        status = new TextView(this);
        status.setText("v0.3: start Shizuku, then tap Connect");
        status.setTextIsSelectable(true);
        box.addView(status);
        button("Connect", this::connect);
        stretch = new CheckBox(this);
        stretch.setText("Fill black bars (experimental)");
        box.addView(stretch);
        button("Test 16:10 for 10 seconds (do this first)", () -> start(1.6, ""));
        button("16:9 + open CODM", () -> play(16 / 9.0));
        button("16:10 + open CODM", () -> play(1.6));
        button("4:3 iPad view + open CODM", () -> play(4 / 3.0));
        button("Reset screen", this::connect);
        TextView help = new TextView(this);
        help.setText("Screen stuck? Open this app and tap Reset screen, or run: wm size reset");
        box.addView(help);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);
    }

    private void button(String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        box.addView(b);
    }

    /** True if Shizuku can be used; otherwise says why. */
    private boolean ready() {
        try {
            if (!Shizuku.pingBinder()) {
                status.setText("Shizuku is not running (or force stop this app and reopen it)");
                return false;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(1);
                status.setText("Allow the request, then tap the button again");
                return false;
            }
            return true;
        } catch (Throwable e) {
            status.setText("Shizuku error: " + e);
            return false;
        }
    }

    /** Also the reset button: ends any session and restores the screen. */
    private void connect() {
        if (!ready()) return;
        run("rm -f " + StretchService.PID + "\nwm size reset && echo OK\nwm size",
                out -> status.setText(out.startsWith("OK")
                        ? "Ready, screen is normal\n" + out : "Failed:\n" + out));
    }

    private void play(double ratio) {
        for (String game : new String[]{"com.garena.game.codm", "com.activision.callofduty.shooter"}) {
            if (getPackageManager().getLaunchIntentForPackage(game) != null) {
                start(ratio, game);
                return;
            }
        }
        status.setText("CODM not found");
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
            status.setText(out.isEmpty() ? "Helper gave no output. Tap Reset screen." : out);
            if (!game.isEmpty() && out.contains("RESULT: Applied")) {
                Intent i = getPackageManager().getLaunchIntentForPackage(game);
                if (i != null) startActivity(i);
            }
        });
    }

    private void run(String cmd, Consumer<String> done) {
        int id = ++request;
        status.setText("Working...");
        main.postDelayed(() -> {
            if (id == request && answered != id) status.setText("No answer from Shizuku after 20 s. Restart Shizuku.");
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
    private static String shell(String cmd) {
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
