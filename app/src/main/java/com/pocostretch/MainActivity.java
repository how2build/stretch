package com.pocostretch;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private IStretch service;
    private TextView status;
    private CheckBox stretch;
    private LinearLayout box;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            service = IStretch.Stub.asInterface(b);
            // Fallback 4: connecting always clears a stuck screen.
            try { service.reset(); status.setText("Ready"); }
            catch (Exception e) { status.setText(e.toString()); }
        }
        @Override public void onServiceDisconnected(ComponentName n) { service = null; }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 96, 48, 48);
        status = new TextView(this);
        status.setText("Start Shizuku, then tap Connect");
        box.addView(status);
        button("Connect", this::connect);
        stretch = new CheckBox(this);
        stretch.setText("Fill black bars (experimental)");
        box.addView(stretch);
        button("Test 16:10 for 10 seconds (do this first)", () -> {
            try {
                status.setText(service == null ? "Tap Connect first"
                        : service.apply(1.6, stretch.isChecked(), ""));
            } catch (Exception e) { status.setText(e.toString()); }
        });
        button("16:9 + open CODM", () -> play(16 / 9.0));
        button("16:10 + open CODM", () -> play(1.6));
        button("4:3 iPad view + open CODM", () -> play(4 / 3.0));
        button("Reset screen", () -> {
            try { if (service != null) service.reset(); } catch (Exception e) { status.setText(e.toString()); }
        });
        TextView help = new TextView(this);
        help.setText("Screen stuck? Open this app and tap Connect, or run: wm size reset");
        box.addView(help);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);
    }

    private void button(String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        box.addView(b);
    }

    private void connect() {
        if (!Shizuku.pingBinder()) { status.setText("Shizuku is not running"); return; }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(1);
            status.setText("Allow the request, then tap Connect again");
            return;
        }
        Shizuku.bindUserService(new Shizuku.UserServiceArgs(
                new ComponentName(this, StretchService.class))
                .daemon(true).processNameSuffix("stretch").version(2), connection);
    }

    private void play(double ratio) {
        if (service == null) { status.setText("Tap Connect first"); return; }
        for (String game : new String[]{"com.garena.game.codm", "com.activision.callofduty.shooter"}) {
            Intent i = getPackageManager().getLaunchIntentForPackage(game);
            if (i == null) continue;
            try {
                String result = service.apply(ratio, stretch.isChecked(), game);
                status.setText(result);
                if (result.startsWith("Applied")) startActivity(i);
            } catch (Exception e) {
                status.setText(e.toString());
            }
            return;
        }
        status.setText("CODM not found");
    }
}
