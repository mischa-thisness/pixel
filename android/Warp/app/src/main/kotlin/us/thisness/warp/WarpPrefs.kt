package us.thisness.warp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class WarpPeer(
    val id: String,
    val name: String,
    val host: String,
    val udpPort: Int = 48890,
    val apiPort: Int = 18433,
    val os: String = "Desktop",
)

data class WarpSettings(
    val peers: List<WarpPeer> = emptyList(),
    val activePeerId: String = "",
    val warpToken: String = "",
    val haUrl: String = "",
    val haToken: String = "",
    val sonosIp: String = "",
    val safetyLockedPlugs: Set<String> = emptySet(),
    val trackpadSensitivity: Float = 1.35f,
    val naturalScroll: Boolean = true,
    val sleepActive: Boolean = false,
) {
    val activePeer: WarpPeer?
        get() = peers.firstOrNull { it.id == activePeerId } ?: peers.firstOrNull()
}

/**
 * Runtime SharedPreferences storage for Warp.
 * Zero personal hostnames, IPs, or tokens are hardcoded in source — everything is configured
 * at runtime via the Settings sheet or WarpProvisionReceiver (adb broadcast).
 */
object WarpPrefs {
    private const val PREFS = "warp_android_prefs"
    private const val KEY_PEERS = "peers_json"
    private const val KEY_ACTIVE_PEER = "active_peer_id"
    private const val KEY_WARP_TOKEN = "warp_token"
    private const val KEY_HA_URL = "ha_url"
    private const val KEY_HA_TOKEN = "ha_token"
    private const val KEY_SONOS_IP = "sonos_ip"
    private const val KEY_LOCKED_PLUGS = "safety_locked_plugs"
    private const val KEY_SENSITIVITY = "trackpad_sensitivity"
    private const val KEY_NATURAL_SCROLL = "natural_scroll"
    private const val KEY_SLEEP_ACTIVE = "sleep_active"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun read(ctx: Context): WarpSettings {
        val p = prefs(ctx)
        val peers = parsePeers(p.getString(KEY_PEERS, "") ?: "")
        val activeId = p.getString(KEY_ACTIVE_PEER, "")?.trim().orEmpty()
        val locked = p.getStringSet(KEY_LOCKED_PLUGS, emptySet())?.toSet().orEmpty()
        return WarpSettings(
            peers = peers,
            activePeerId = activeId.ifEmpty { peers.firstOrNull()?.id.orEmpty() },
            warpToken = p.getString(KEY_WARP_TOKEN, "")?.trim().orEmpty(),
            haUrl = p.getString(KEY_HA_URL, "")?.trim().orEmpty().trimEnd('/'),
            haToken = p.getString(KEY_HA_TOKEN, "")?.trim().orEmpty(),
            sonosIp = p.getString(KEY_SONOS_IP, "")?.trim().orEmpty(),
            safetyLockedPlugs = locked,
            trackpadSensitivity = p.getFloat(KEY_SENSITIVITY, 1.35f).coerceIn(0.4f, 3.5f),
            naturalScroll = p.getBoolean(KEY_NATURAL_SCROLL, true),
            sleepActive = p.getBoolean(KEY_SLEEP_ACTIVE, false),
        )
    }

    fun savePeers(ctx: Context, peers: List<WarpPeer>) {
        val arr = JSONArray()
        for (peer in peers) {
            arr.put(
                JSONObject()
                    .put("id", peer.id)
                    .put("name", peer.name)
                    .put("host", peer.host)
                    .put("udpPort", peer.udpPort)
                    .put("apiPort", peer.apiPort)
                    .put("os", peer.os),
            )
        }
        prefs(ctx).edit().putString(KEY_PEERS, arr.toString()).apply()
    }

    fun upsertPeer(ctx: Context, peer: WarpPeer) {
        val cur = read(ctx).peers.toMutableList()
        val idx = cur.indexOfFirst { it.id == peer.id || it.name.equals(peer.name, ignoreCase = true) }
        if (idx >= 0) cur[idx] = peer else cur.add(peer)
        savePeers(ctx, cur)
        if (read(ctx).activePeerId.isBlank()) {
            setActivePeerId(ctx, peer.id)
        }
    }

    fun removePeer(ctx: Context, peerId: String) {
        val cur = read(ctx).peers.filterNot { it.id == peerId }
        savePeers(ctx, cur)
        if (read(ctx).activePeerId == peerId) {
            setActivePeerId(ctx, cur.firstOrNull()?.id.orEmpty())
        }
    }

    fun setActivePeerId(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_ACTIVE_PEER, id.trim()).apply()
    }

    fun saveConnectionConfig(
        ctx: Context,
        warpToken: String? = null,
        haUrl: String? = null,
        haToken: String? = null,
        sonosIp: String? = null,
        sensitivity: Float? = null,
        naturalScroll: Boolean? = null,
    ) {
        prefs(ctx).edit().apply {
            if (warpToken != null) putString(KEY_WARP_TOKEN, warpToken.trim())
            if (haUrl != null) putString(KEY_HA_URL, haUrl.trim().trimEnd('/'))
            if (haToken != null) putString(KEY_HA_TOKEN, haToken.trim())
            if (sonosIp != null) putString(KEY_SONOS_IP, sonosIp.trim())
            if (sensitivity != null) putFloat(KEY_SENSITIVITY, sensitivity.coerceIn(0.4f, 3.5f))
            if (naturalScroll != null) putBoolean(KEY_NATURAL_SCROLL, naturalScroll)
            apply()
        }
    }

    fun setSafetyLocked(ctx: Context, entityId: String, locked: Boolean) {
        val next = read(ctx).safetyLockedPlugs.toMutableSet()
        if (locked) next.add(entityId) else next.remove(entityId)
        prefs(ctx).edit().putStringSet(KEY_LOCKED_PLUGS, next).apply()
    }

    fun setSleepActive(ctx: Context, active: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_SLEEP_ACTIVE, active).apply()
    }

    private fun parsePeers(raw: String): List<WarpPeer> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val host = o.optString("host", "").trim()
                    val name = o.optString("name", "").trim()
                    if (host.isEmpty() && name.isEmpty()) continue
                    add(
                        WarpPeer(
                            id = o.optString("id", "peer-$i").ifBlank { "peer-$i" },
                            name = name.ifBlank { host },
                            host = host,
                            udpPort = o.optInt("udpPort", 48890).coerceIn(1, 65535),
                            apiPort = o.optInt("apiPort", 18433).coerceIn(1, 65535),
                            os = o.optString("os", "Desktop").ifBlank { "Desktop" },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
