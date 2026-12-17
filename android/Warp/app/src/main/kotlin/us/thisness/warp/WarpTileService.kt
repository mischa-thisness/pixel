package us.thisness.warp

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Quick Settings tile for 1-tap Display Off & Mute / Sleep Scene toggle.
 */
class WarpTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        syncTile()
    }

    override fun onClick() {
        val nextSleep = !WarpPrefs.read(applicationContext).sleepActive
        WarpPrefs.setSleepActive(applicationContext, nextSleep)
        syncTile()
        scope.launch {
            if (nextSleep) {
                WarpApiClient.runRoomScene(applicationContext, "sleep")
            } else {
                WarpApiClient.setPeerDisplayOffAndMute(applicationContext, false)
            }
            syncTile()
        }
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val sleepOn = WarpPrefs.read(applicationContext).sleepActive
        tile.state = if (sleepOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (sleepOn) "Sleep ON" else "Awake"
        tile.updateTile()
    }
}
