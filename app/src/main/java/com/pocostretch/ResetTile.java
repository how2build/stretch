package com.pocostretch;

import android.app.NotificationManager;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: one tap resets the screen and every setting H2B changed. */
public class ResetTile extends TileService {
    @Override public void onStartListening() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setLabel("H2B reset");
        t.setIcon(Icon.createWithResource(this, android.R.drawable.ic_menu_revert));
        t.setState(Tile.STATE_INACTIVE);
        t.updateTile();
    }

    @Override public void onClick() {
        getSystemService(NotificationManager.class).cancel(MainActivity.NOTIF);
        new Thread(() -> MainActivity.shell("rm -f " + StretchService.PID
                + "\nwm size reset\n" + StretchService.RESTORE)).start();
    }
}
