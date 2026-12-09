package com.pocostretch;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Runs when you tap the "Tap to reset screen" notification. */
public class ResetReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        PendingResult r = goAsync();
        new Thread(() -> {
            MainActivity.shell("rm -f " + StretchService.PID + "\nwm size reset\n" + StretchService.RESTORE);
            c.getSystemService(NotificationManager.class).cancel(MainActivity.NOTIF);
            r.finish();
        }).start();
    }
}
