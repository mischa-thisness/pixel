package us.thisness.sovereigndeck.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class MeshEventBrief(
    val id: String,
    val sourcePeer: String,
    val targetPeer: String,
    val category: String,
    val status: String,
    val summary: String,
    val startedAt: String,
)

data class PeerPresenceState(
    val loaded: Boolean = false,
    val displaysAsleep: Boolean = false,
    val audioMuted: Boolean = false,
    val sleepMode: Boolean = false,
    val screenLocked: Boolean = false,
    val proximityState: String = "",
    val paused: Boolean = false,
    val pixelEmaRssi: Double = -127.0,
    val idleSec: Double = 0.0,
    val lastEvent: String = "",
)

data class DeckSnapshot(
    val hasToken: Boolean,
    val mbookOnline: Boolean,
    val legionOnline: Boolean,
    val zimaOnline: Boolean,
    val mbookPlugins: Int,
    val legionPlugins: Int,
    val zimaPlugins: Int,
    val mbookRttMs: Int,
    val legionRttMs: Int,
    val zimaRttMs: Int,
    val mbookActiveJobs: Int,
    val legionActiveJobs: Int,
    val zimaActiveJobs: Int,
    val mbookSshCount: Int,
    val legionSshCount: Int,
    val zimaSshCount: Int,
    val runningJobId: String,
    val runningJobPeer: String,
    val runningJobSummary: String,
    val recentMeshEvents: List<MeshEventBrief>,
    val bookcastOk: Boolean,
    val bookcastVersion: String,
    val activePreset: String,
    val virtualDisplayActive: Boolean,
    val virtualDisplayProfile: String,
    val screenRecordingGranted: Boolean,
    val accessibilityGranted: Boolean,
    val sonosOnline: Boolean,
    val sonosVolume: Int,
    val sonosMuted: Boolean,
    val sonosNightMode: Boolean,
    val sonosSpeechMode: Boolean,
    val sonosActiveIp: String,
    val mbookPresence: PeerPresenceState,
    val legionPresence: PeerPresenceState,
    val lastAskPeer: String,
    val lastAskPrompt: String,
    val lastAskReply: String,
    val lastAskOk: Boolean,
    val lastAskTimestampMs: Long,
    val lastAskDurationMs: Long,
    val lastAskConversationId: String,
    val lastActionStatus: String,
    val lastSyncMs: Long,
) {
    val totalActiveJobs: Int get() = mbookActiveJobs + legionActiveJobs + zimaActiveJobs
    val totalSshSessions: Int get() = mbookSshCount + legionSshCount + zimaSshCount
}

object MeshStateStore {
    private const val PREFS = "sovereign_deck_state"
    private const val TOKEN_FILE = "mesh_token"

    fun getToken(context: Context): String {
        val f = File(context.filesDir, TOKEN_FILE)
        if (f.exists()) {
            val txt = runCatching { f.readText().trim() }.getOrDefault("")
            if (txt.isNotEmpty()) return txt
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("mesh_token", "")?.trim().orEmpty()
    }

    @JvmStatic
    fun getSelfPeerName(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("self_peer_name", "")?.trim().orEmpty().ifEmpty { "pixel" }

    @JvmStatic
    fun getMacPeerName(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("mac_peer_name", "")?.trim().orEmpty().ifEmpty { "workstation-mac" }

    @JvmStatic
    fun getWinPeerName(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("win_peer_name", "")?.trim().orEmpty().ifEmpty { "workstation-win" }

    @JvmStatic
    fun getServerPeerName(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("server_peer_name", "")?.trim().orEmpty().ifEmpty { "homelab-host" }

    @JvmStatic
    fun getOwnerName(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("owner_name", "")?.trim().orEmpty().ifEmpty { "Me" }

    @JvmStatic
    fun getMacMeshUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("mac_mesh_url", "")?.trim().orEmpty().trimEnd('/')

    @JvmStatic
    fun getWinMeshUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("win_mesh_url", "")?.trim().orEmpty().trimEnd('/')

    @JvmStatic
    fun getServerMeshUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("server_mesh_url", "")?.trim().orEmpty().trimEnd('/')

    @JvmStatic
    fun getBookcastUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("bookcast_url", "")?.trim().orEmpty().trimEnd('/')

    @JvmStatic
    fun getApolloUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("apollo_url", "")?.trim().orEmpty().trimEnd('/')

    @JvmStatic
    fun getVoiceBridgeUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("voice_bridge_url", "")?.trim().orEmpty().trimEnd('/')

    @JvmStatic
    fun getMessagesMcpUrl(context: Context): String {
        val explicit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("messages_mcp_url", "")?.trim().orEmpty().trimEnd('/')
        if (explicit.isNotEmpty()) return explicit
        val srv = getServerMeshUrl(context)
        return if (srv.isNotEmpty()) srv.replace(":8443", ":8447") + "/mcp" else ""
    }

    @JvmStatic
    fun getMessagesIngestUrls(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("messages_ingest_urls", "")?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
        return listOf(getServerMeshUrl(context), getWinMeshUrl(context), getMacMeshUrl(context))
            .filter { it.isNotEmpty() }
            .map { it.replace(":8443", ":8447") + "/v1/ingest/phone" }
            .distinct()
    }

    @JvmStatic
    fun saveEndpoints(
        context: Context,
        selfPeerName: String? = null,
        macPeerName: String? = null,
        winPeerName: String? = null,
        serverPeerName: String? = null,
        ownerName: String? = null,
        macMeshUrl: String? = null,
        winMeshUrl: String? = null,
        serverMeshUrl: String? = null,
        bookcastUrl: String? = null,
        apolloUrl: String? = null,
        voiceBridgeUrl: String? = null,
        messagesMcpUrl: String? = null,
        messagesIngestUrls: String? = null,
    ) {
        update(context) {
            if (!selfPeerName.isNullOrBlank()) putString("self_peer_name", selfPeerName.trim())
            if (!macPeerName.isNullOrBlank()) putString("mac_peer_name", macPeerName.trim())
            if (!winPeerName.isNullOrBlank()) putString("win_peer_name", winPeerName.trim())
            if (!serverPeerName.isNullOrBlank()) putString("server_peer_name", serverPeerName.trim())
            if (!ownerName.isNullOrBlank()) putString("owner_name", ownerName.trim())
            if (!macMeshUrl.isNullOrBlank()) putString("mac_mesh_url", macMeshUrl.trim().trimEnd('/'))
            if (!winMeshUrl.isNullOrBlank()) putString("win_mesh_url", winMeshUrl.trim().trimEnd('/'))
            if (!serverMeshUrl.isNullOrBlank()) putString("server_mesh_url", serverMeshUrl.trim().trimEnd('/'))
            if (!bookcastUrl.isNullOrBlank()) putString("bookcast_url", bookcastUrl.trim().trimEnd('/'))
            if (!apolloUrl.isNullOrBlank()) putString("apollo_url", apolloUrl.trim().trimEnd('/'))
            if (!voiceBridgeUrl.isNullOrBlank()) putString("voice_bridge_url", voiceBridgeUrl.trim().trimEnd('/'))
            if (!messagesMcpUrl.isNullOrBlank()) putString("messages_mcp_url", messagesMcpUrl.trim().trimEnd('/'))
            if (!messagesIngestUrls.isNullOrBlank()) putString("messages_ingest_urls", messagesIngestUrls.trim())
        }
    }

    @JvmStatic
    fun resolvePeerWireName(context: Context, peer: String?): String = when (normalizePeerKey(peer, context)) {
        "workstation-win" -> getWinPeerName(context)
        "homelab-host" -> getServerPeerName(context)
        "pixel" -> getSelfPeerName(context)
        "offline" -> "offline"
        else -> getMacPeerName(context)
    }

    @JvmStatic
    fun saveToken(context: Context, token: String) {
        val clean = token.trim()
        val f = File(context.filesDir, TOKEN_FILE)
        f.writeText(clean)
        f.setReadable(false, false)
        f.setReadable(true, true)
        f.setWritable(false, false)
        f.setWritable(true, true)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("mesh_token", clean).apply()
    }

    private fun parseEvents(raw: String): List<MeshEventBrief> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<MeshEventBrief>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    MeshEventBrief(
                        id = o.optString("id"),
                        sourcePeer = o.optString("src"),
                        targetPeer = o.optString("dst"),
                        category = o.optString("cat"),
                        status = o.optString("st"),
                        summary = o.optString("sum"),
                        startedAt = o.optString("ts"),
                    ),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun parsePresence(raw: String): PeerPresenceState {
        if (raw.isBlank()) return PeerPresenceState()
        return runCatching {
            val o = JSONObject(raw)
            val pix = o.optJSONObject("pixel")
            PeerPresenceState(
                loaded = o.optBoolean("ok", false),
                displaysAsleep = o.optBoolean("displays_asleep", false),
                audioMuted = o.optBoolean("audio_muted", false),
                sleepMode = o.optBoolean("sleep_mode", false),
                screenLocked = o.optBoolean("screen_locked", false),
                proximityState = o.optString("proximity_state", ""),
                paused = o.optBoolean("paused", false),
                pixelEmaRssi = pix?.optDouble("ema_rssi", -127.0) ?: -127.0,
                idleSec = o.optDouble("idle_sec", 0.0),
                lastEvent = o.optString("last_event", ""),
            )
        }.getOrDefault(PeerPresenceState())
    }

    fun read(context: Context): DeckSnapshot {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return DeckSnapshot(
            hasToken = getToken(context).isNotEmpty(),
            mbookOnline = p.getBoolean("mbook_online", false),
            legionOnline = p.getBoolean("legion_online", false),
            zimaOnline = p.getBoolean("zima_online", false),
            mbookPlugins = p.getInt("mbook_plugins", 0),
            legionPlugins = p.getInt("legion_plugins", 0),
            zimaPlugins = p.getInt("zima_plugins", 0),
            mbookRttMs = p.getInt("mbook_rtt_ms", 0),
            legionRttMs = p.getInt("legion_rtt_ms", 0),
            zimaRttMs = p.getInt("zima_rtt_ms", 0),
            mbookActiveJobs = p.getInt("mbook_active_jobs", 0),
            legionActiveJobs = p.getInt("legion_active_jobs", 0),
            zimaActiveJobs = p.getInt("zima_active_jobs", 0),
            mbookSshCount = p.getInt("mbook_ssh_count", 0),
            legionSshCount = p.getInt("legion_ssh_count", 0),
            zimaSshCount = p.getInt("zima_ssh_count", 0),
            runningJobId = p.getString("running_job_id", "") ?: "",
            runningJobPeer = p.getString("running_job_peer", "") ?: "",
            runningJobSummary = p.getString("running_job_summary", "") ?: "",
            recentMeshEvents = parseEvents(p.getString("recent_mesh_events", "") ?: ""),
            bookcastOk = p.getBoolean("bookcast_ok", false),
            bookcastVersion = p.getString("bookcast_version", "") ?: "",
            activePreset = p.getString("active_preset", "desk") ?: "desk",
            virtualDisplayActive = p.getBoolean("vdisp_active", false),
            virtualDisplayProfile = p.getString("vdisp_profile", "off") ?: "off",
            screenRecordingGranted = p.getBoolean("sr_granted", false),
            accessibilityGranted = p.getBoolean("ax_granted", false),
            sonosOnline = p.getBoolean("sonos_online", false),
            sonosVolume = p.getInt("sonos_vol", 30),
            sonosMuted = p.getBoolean("sonos_muted", false),
            sonosNightMode = p.getBoolean("sonos_night", false),
            sonosSpeechMode = p.getBoolean("sonos_speech", false),
            sonosActiveIp = p.getString("sonos_active_ip", "") ?: "",
            mbookPresence = parsePresence(p.getString("mbook_presence_json", "") ?: ""),
            legionPresence = parsePresence(p.getString("legion_presence_json", "") ?: ""),
            lastAskPeer = normalizePeerKey(p.getString("last_ask_peer", "workstation-mac") ?: "workstation-mac", context),
            lastAskPrompt = p.getString("last_ask_prompt", "") ?: "",
            lastAskReply = p.getString("last_ask_reply", "") ?: "",
            lastAskOk = p.getBoolean("last_ask_ok", false),
            lastAskTimestampMs = p.getLong("last_ask_ts_ms", 0L),
            lastAskDurationMs = p.getLong("last_ask_duration_ms", 0L),
            lastAskConversationId = p.getString("last_ask_conv_id", "") ?: "",
            lastActionStatus = p.getString("last_action_status", "Ready") ?: "Ready",
            lastSyncMs = p.getLong("last_sync_ms", 0L),
        )
    }

    @JvmStatic
    fun normalizePeerKey(peer: String?, context: Context? = null): String {
        val k = peer?.trim()?.lowercase().orEmpty()
        if (context != null && k.isNotEmpty()) {
            if (k == getWinPeerName(context).lowercase()) return "workstation-win"
            if (k == getServerPeerName(context).lowercase()) return "homelab-host"
            if (k == getSelfPeerName(context).lowercase()) return "pixel"
            if (k == getMacPeerName(context).lowercase()) return "workstation-mac"
        }
        return when {
            k in setOf("win", "windows", "workstation-win", "pc", "desktop", "legion", "legion-win") || k.contains("win") || k.contains("legion") -> "workstation-win"
            k in setOf("server", "homelab", "homelab-host", "zimaboard", "linux", "brain", "zima") || k.contains("zima") || k.contains("homelab") -> "homelab-host"
            k in setOf("pixel", "phone", "local", "android") || k.contains("pixel") -> "pixel"
            k in setOf("offline", "ollama", "field-ai", "local-llm") -> "offline"
            else -> "workstation-mac"
        }
    }

    fun clearLastAsk(context: Context) {
        update(context) {
            remove("last_ask_prompt")
            remove("last_ask_reply")
            remove("last_ask_ok")
            remove("last_ask_ts_ms")
            remove("last_ask_duration_ms")
            remove("last_ask_conv_id")
        }
    }

    fun update(context: Context, mutate: android.content.SharedPreferences.Editor.() -> Unit) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            mutate()
            apply()
        }
    }
}
