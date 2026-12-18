package us.thisness.sovereigndeck.beacon;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import us.thisness.sovereigndeck.R;

public class SleepModeTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTile(DeskBeaconService.isSleepModeActive(this));
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean nextState = !DeskBeaconService.isSleepModeActive(this);
        DeskBeaconService.toggleSleepMode(this);
        syncTile(nextState);
    }

    private void syncTile(boolean sleepOn) {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean lightsSync = DeskBeaconService.isSleepSyncLightsEnabled(this);
        boolean bedtimeSync = DeskBeaconService.isSyncAndroidBedtimeEnabled(this);
        tile.setState(sleepOn ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel("Display Off & Mute");
        tile.setSubtitle(sleepOn
                ? (lightsSync ? "Screens/Lights off · Muted" : "Displays off · Muted")
                : (bedtimeSync ? "Bedtime synced" : "Active"));
        tile.setIcon(Icon.createWithResource(
                this, sleepOn ? R.drawable.ic_sleep_active : R.drawable.ic_sleep_moon));
        tile.updateTile();
    }

    public static void requestSync(Context context) {
        try {
            TileService.requestListeningState(
                    context, new ComponentName(context, SleepModeTileService.class));
        } catch (Exception ignored) {
        }
    }
}
