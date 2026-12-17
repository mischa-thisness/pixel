package us.thisness.sovereigndeck.tiles

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.widgets.WidgetRefresher

class BookCastTileService : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        val snap = MeshStateStore.read(this)
        t.state = if (snap.bookcastOk) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = if (snap.bookcastOk) MeshStateStore.getMacPeerName(this) else "Connect"
        t.updateTile()
    }

    override fun onClick() {
        val base = SovereignClient.bookcastUrl(this)
        if (base.isEmpty()) return
        val token = MeshStateStore.getToken(this)
        val url = if (token.isNotEmpty()) "$base/#token=$token" else base
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this,
                401,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class VirtualDisplayTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        syncTile()
        scope.launch {
            SovereignClient.refreshAll(applicationContext)
            syncTile()
        }
    }

    override fun onClick() {
        val t = qsTile ?: return
        t.subtitle = "Toggling..."
        t.updateTile()
        scope.launch {
            SovereignClient.toggleVirtualDisplay(applicationContext, "toggle")
            WidgetRefresher.updateAllWidgets(applicationContext)
            syncTile()
        }
    }

    private fun syncTile() {
        val t = qsTile ?: return
        val snap = MeshStateStore.read(this)
        t.state = if (snap.virtualDisplayActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = if (snap.virtualDisplayActive) "20:9 ON" else "Off"
        t.updateTile()
    }
}

class PhoneResTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        syncTile()
        scope.launch {
            SovereignClient.refreshAll(applicationContext)
            syncTile()
        }
    }

    override fun onClick() {
        val t = qsTile ?: return
        t.subtitle = "Switching..."
        t.updateTile()
        scope.launch {
            SovereignClient.toggleDisplayPreset(applicationContext)
            WidgetRefresher.updateAllWidgets(applicationContext)
            syncTile()
        }
    }

    private fun syncTile() {
        val t = qsTile ?: return
        val snap = MeshStateStore.read(this)
        val isPhone = snap.activePreset == "phone"
        t.state = if (isPhone) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = if (isPhone) "Phone HiDPI" else "Desk Native"
        t.updateTile()
    }
}

class RoomLightsTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        syncTile()
        scope.launch {
            HomeAssistantClient.refreshLights(applicationContext)
            syncTile()
        }
    }

    override fun onClick() {
        val t = qsTile ?: return
        t.subtitle = "Updating..."
        t.updateTile()
        scope.launch {
            HomeAssistantClient.toggleAll(applicationContext)
            WidgetRefresher.updateAllWidgets(applicationContext)
            syncTile()
        }
    }

    private fun syncTile() {
        val t = qsTile ?: return
        val snap = HomeAssistantClient.readCached(this)
        t.state = if (snap.anyOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = when {
            !snap.hasToken -> "Set token"
            !snap.online && snap.totalCount == 0 -> "Offline"
            snap.anyOn -> "${snap.onCount}/${snap.totalCount} · ${snap.avgBrightnessPct}%"
            else -> "All Off"
        }
        t.updateTile()
    }
}

class AntigravityTileService : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        val agy = us.thisness.sovereigndeck.beacon.DeskBeaconService.getAgyManager()?.getStatusJson()
        val running = agy?.optBoolean("daemon_running", false) == true
        t.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = if (running) "4-Node Ready" else "Agent Studio"
        t.updateTile()
    }

    override fun onClick() {
        val intent = Intent(this, us.thisness.sovereigndeck.AntigravityAgentActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this,
                406,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class ScreenOrbTileService : TileService() {
    override fun onStartListening() {
        syncTile()
    }

    override fun onClick() {
        us.thisness.sovereigndeck.overlay.ScreenAgentOverlayService.toggle(applicationContext)
        syncTile()
    }

    private fun syncTile() {
        val t = qsTile ?: return
        val active = us.thisness.sovereigndeck.overlay.ScreenAgentOverlayService.isRunning()
        t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = if (active) "Orb Active" else "Tap to Show"
        t.updateTile()
    }
}
