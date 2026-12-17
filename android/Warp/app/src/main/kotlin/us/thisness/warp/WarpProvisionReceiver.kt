package us.thisness.warp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Non-exported receiver for deterministic runtime provisioning via `adb shell am broadcast`.
 */
class WarpProvisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val peerName = intent.getStringExtra("peer_name")?.trim().orEmpty()
        val peerHost = intent.getStringExtra("peer_host")?.trim().orEmpty()
        val peerOs = intent.getStringExtra("peer_os")?.trim().orEmpty().ifEmpty { "Desktop" }
        val udpPort = intent.getIntExtra("udp_port", WkmUdpClient.DEFAULT_PORT)
        val apiPort = intent.getIntExtra("api_port", 18433)
        if (peerHost.isNotEmpty()) {
            val id = peerName.ifEmpty { peerHost }.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
            WarpPrefs.upsertPeer(
                context,
                WarpPeer(
                    id = id,
                    name = peerName.ifEmpty { peerHost },
                    host = peerHost,
                    udpPort = udpPort,
                    apiPort = apiPort,
                    os = peerOs,
                ),
            )
        }
        WarpPrefs.saveConnectionConfig(
            ctx = context,
            warpToken = intent.getStringExtra("warp_token"),
            haUrl = intent.getStringExtra("ha_url"),
            haToken = intent.getStringExtra("ha_token"),
            sonosIp = intent.getStringExtra("sonos_ip"),
        )
    }
}
