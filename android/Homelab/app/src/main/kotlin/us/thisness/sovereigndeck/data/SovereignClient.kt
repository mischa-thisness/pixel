package us.thisness.sovereigndeck.data

import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import us.thisness.sovereigndeck.beacon.DeskAdminReceiver
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

data class LifeOsItemUi(
    val slug: String,
    val title: String,
    val priority: String,
    val status: String,
    val dueDate: String,
    val domain: String,
)

data class StandingIntentUi(
    val id: Int,
    val title: String,
    val priority: Int,
    val cadence: String,
)

data class FleetUltraNodeUi(
    val name: String,
    val ok: Boolean,
    val authenticated: Boolean,
    val badge: String,
    val slot: String,
    val account: String,
    val weeklyPct: Double?,
    val fiveHPct: Double?,
    val reserveWarn: Boolean,
    val error: String = "",
)

data class FleetUltraSnapshot(
    val loaded: Boolean = false,
    val aligned: Boolean = true,
    val activeSlots: List<String> = emptyList(),
    val nodes: List<FleetUltraNodeUi> = emptyList(),
    val gcloudConfig: String = "",
    val gcloudBadge: String = "",
    val colabSlot: String = "",
    val error: String = "",
)

data class LifeOsSummarySnapshot(
    val loaded: Boolean = false,
    val openCount: Int = 0,
    val p0Count: Int = 0,
    val overdueCount: Int = 0,
    val topItems: List<LifeOsItemUi> = emptyList(),
    val standingIntents: List<StandingIntentUi> = emptyList(),
    val nextEventTitle: String = "",
    val updatedAt: String = "",
)

object SovereignClient {
    fun macMeshUrl(context: Context): String = MeshStateStore.getMacMeshUrl(context)
    fun winMeshUrl(context: Context): String = MeshStateStore.getWinMeshUrl(context)
    fun serverMeshUrl(context: Context): String = MeshStateStore.getServerMeshUrl(context)
    fun bookcastUrl(context: Context): String = MeshStateStore.getBookcastUrl(context)
    fun apolloUrl(context: Context): String = MeshStateStore.getApolloUrl(context)

    private data class TimedJson(val code: Int, val json: JSONObject?, val rttMs: Int)

    private fun requestJsonTimed(
        urlStr: String,
        token: String,
        postBody: JSONObject? = null,
        connectTimeoutMs: Int = 3500,
        readTimeoutMs: Int = 8000,
        silent: Boolean = false,
        reason: String = "",
        fromPeer: String = "pixel",
    ): TimedJson {
        if (urlStr.isBlank() || (!urlStr.startsWith("http://") && !urlStr.startsWith("https://"))) {
            return TimedJson(-1, null, 0)
        }
        val t0 = System.currentTimeMillis()
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = if (postBody != null) "POST" else "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Mesh-Token", token)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Mesh-From", fromPeer)
            setRequestProperty("X-Mesh-Client", "homelab-android")
            if (silent) setRequestProperty("X-Mesh-Silent", "1")
            if (reason.isNotBlank()) setRequestProperty("X-Mesh-Reason", reason.take(120))
            if (postBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            if (postBody != null) {
                conn.outputStream.use { it.write(postBody.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            TimedJson(code, json, (System.currentTimeMillis() - t0).toInt().coerceAtLeast(1))
        } catch (e: Exception) {
            Log.w("HomelabMesh", "HTTP fail $urlStr: ${e.javaClass.simpleName}: ${e.message}")
            TimedJson(-1, null, 0)
        } finally {
            conn.disconnect()
        }
    }

    private fun requestJson(
        urlStr: String,
        token: String,
        postBody: JSONObject? = null,
        connectTimeoutMs: Int = 3500,
        readTimeoutMs: Int = 8000,
        silent: Boolean = false,
        reason: String = "",
        fromPeer: String = "pixel",
    ): Pair<Int, JSONObject?> {
        val res = requestJsonTimed(urlStr, token, postBody, connectTimeoutMs, readTimeoutMs, silent, reason, fromPeer)
        return res.code to res.json
    }

    private fun meshBaseUrl(context: Context, peer: String): String = when (MeshStateStore.normalizePeerKey(peer, context)) {
        "workstation-win" -> winMeshUrl(context)
        "homelab-host" -> serverMeshUrl(context)
        else -> macMeshUrl(context)
    }

    private fun peerLabel(context: Context, peer: String): String = when (MeshStateStore.normalizePeerKey(peer, context)) {
        "workstation-win" -> MeshStateStore.getWinPeerName(context)
        "homelab-host" -> MeshStateStore.getServerPeerName(context)
        "pixel" -> MeshStateStore.getSelfPeerName(context)
        else -> MeshStateStore.getMacPeerName(context)
    }

    private fun postMobileControl(
        context: Context,
        peer: String,
        token: String,
        action: String,
        extra: Map<String, Any> = emptyMap(),
        readTimeoutMs: Int = 12000,
    ): Pair<Int, JSONObject?> {
        val base = meshBaseUrl(context, peer)
        if (base.isEmpty()) return -1 to null
        val payload = JSONObject().put("action", action)
        for ((k, v) in extra) {
            payload.put(k, v)
        }
        return requestJson(
            "$base/v1/mobile/device-control",
            token,
            payload,
            readTimeoutMs = readTimeoutMs,
            reason = "mobile_$action",
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
    }

    suspend fun refreshAll(context: Context): DeckSnapshot = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) {
            val sonos = SonosUpnpClient.fetchState(context)
            HomeAssistantClient.refreshLights(context)
            MeshStateStore.update(context) {
                putBoolean("sonos_online", sonos.online)
                if (sonos.online) {
                    putInt("sonos_vol", sonos.volume)
                    putBoolean("sonos_muted", sonos.muted)
                    putBoolean("sonos_night", sonos.nightMode)
                    putBoolean("sonos_speech", sonos.speechMode)
                    putString("sonos_active_ip", sonos.activeIp)
                }
                putString("last_action_status", "Mesh token not provisioned")
            }
            return@withContext MeshStateStore.read(context)
        }

        coroutineScope {
            val macUrl = macMeshUrl(context)
            val winUrl = winMeshUrl(context)
            val srvUrl = serverMeshUrl(context)
            val bcUrl = bookcastUrl(context)
            val fromPeer = MeshStateStore.getSelfPeerName(context)
            val macName = MeshStateStore.getMacPeerName(context)
            val winName = MeshStateStore.getWinPeerName(context)
            val srvName = MeshStateStore.getServerPeerName(context)

            val mbookActDef = async {
                requestJsonTimed(if (macUrl.isNotEmpty()) "$macUrl/v1/activity?limit=8&hide_noise=1&include_ssh=1" else "", token, silent = true, fromPeer = fromPeer)
            }
            val legionActDef = async {
                requestJsonTimed(if (winUrl.isNotEmpty()) "$winUrl/v1/activity?limit=8&hide_noise=1&include_ssh=1" else "", token, silent = true, fromPeer = fromPeer)
            }
            val zimaActDef = async {
                requestJsonTimed(if (srvUrl.isNotEmpty()) "$srvUrl/v1/activity?limit=8&hide_noise=1&include_ssh=1" else "", token, silent = true, fromPeer = fromPeer)
            }
            val mbookStDef = async { requestJsonTimed(if (macUrl.isNotEmpty()) "$macUrl/v1/status" else "", token, silent = true, fromPeer = fromPeer) }
            val legionStDef = async { requestJsonTimed(if (winUrl.isNotEmpty()) "$winUrl/v1/status" else "", token, silent = true, fromPeer = fromPeer) }
            val zimaStDef = async { requestJsonTimed(if (srvUrl.isNotEmpty()) "$srvUrl/v1/status" else "", token, silent = true, fromPeer = fromPeer) }
            val mbookDpDef = async {
                requestJson(if (macUrl.isNotEmpty()) "$macUrl/v1/mobile/device-status" else "", token, connectTimeoutMs = 2500, readTimeoutMs = 4500, silent = true, fromPeer = fromPeer)
            }
            val legionDpDef = async {
                requestJson(if (winUrl.isNotEmpty()) "$winUrl/v1/mobile/device-status" else "", token, connectTimeoutMs = 2500, readTimeoutMs = 4500, silent = true, fromPeer = fromPeer)
            }
            val bookcastDef = async { requestJson(if (bcUrl.isNotEmpty()) "$bcUrl/api/status" else "", token, silent = true, fromPeer = fromPeer) }
            val sonosDef = async { SonosUpnpClient.fetchState(context) }
            val lightsDef = async { HomeAssistantClient.refreshLights(context) }
            val stackDef = async { HomelabApiClient.fetchStatus(context, force = false) }
            val lifeDef = async { refreshLifeSummary(context) }

            val ma = mbookActDef.await()
            val la = legionActDef.await()
            val za = zimaActDef.await()
            val ms = mbookStDef.await()
            val ls = legionStDef.await()
            val zs = zimaStDef.await()
            val (mdc, mdj) = mbookDpDef.await()
            val (ldc, ldj) = legionDpDef.await()
            val (bc, bj) = bookcastDef.await()
            val sonos = sonosDef.await()
            lightsDef.await()
            stackDef.await()
            lifeDef.await()

            val mbookOnline = (ma.code == 200 && ma.json != null) || (ms.code == 200 && ms.json != null)
            val legionOnline = (la.code == 200 && la.json != null) || (ls.code == 200 && ls.json != null)
            val zimaOnline = (za.code == 200 && za.json != null) || (zs.code == 200 && zs.json != null)

            val mActArr = ma.json?.optJSONArray("active")
            val lActArr = la.json?.optJSONArray("active")
            val zActArr = za.json?.optJSONArray("active")
            val mbookActive = mActArr?.length() ?: 0
            val legionActive = lActArr?.length() ?: 0
            val zimaActive = zActArr?.length() ?: 0

            val mbookSsh = ma.json?.optJSONObject("ssh")?.optJSONArray("active_sessions")?.length() ?: 0
            val legionSsh = la.json?.optJSONObject("ssh")?.optJSONArray("active_sessions")?.length() ?: 0
            val zimaSsh = za.json?.optJSONObject("ssh")?.optJSONArray("active_sessions")?.length() ?: 0

            var runId = ""
            var runPeer = ""
            var runSum = ""
            if (mbookActive > 0 && mActArr != null) {
                val j0 = mActArr.optJSONObject(0)
                if (j0 != null) {
                    runId = j0.optString("id")
                    runPeer = macName
                    runSum = j0.optString("summary").take(90)
                }
            } else if (legionActive > 0 && lActArr != null) {
                val j0 = lActArr.optJSONObject(0)
                if (j0 != null) {
                    runId = j0.optString("id")
                    runPeer = winName
                    runSum = j0.optString("summary").take(90)
                }
            } else if (zimaActive > 0 && zActArr != null) {
                val j0 = zActArr.optJSONObject(0)
                if (j0 != null) {
                    runId = j0.optString("id")
                    runPeer = srvName
                    runSum = j0.optString("summary").take(90)
                }
            }

            val merged = mutableListOf<JSONObject>()
            val seenIds = mutableSetOf<String>()
            fun collect(arr: JSONArray?, defaultTarget: String) {
                if (arr == null) return
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isNotEmpty() && !seenIds.add(id)) continue
                    val ts = o.optString("started_at")
                    merged.add(
                        JSONObject()
                            .put("id", id)
                            .put("src", o.optString("source_peer"))
                            .put("dst", o.optString("target_peer").ifBlank { defaultTarget })
                            .put("cat", o.optString("category"))
                            .put("st", o.optString("status"))
                            .put("sum", o.optString("summary").replace("\n", " ").take(100))
                            .put("ts", ts),
                    )
                }
            }
            collect(ma.json?.optJSONArray("recent"), macName)
            collect(la.json?.optJSONArray("recent"), winName)
            collect(za.json?.optJSONArray("recent"), srvName)
            merged.sortByDescending { it.optString("ts") }
            val outArr = JSONArray()
            merged.take(10).forEach { outArr.put(it) }

            val mbookPresenceJson = if (mdc == 200) mdj?.optJSONObject("presence")?.toString().orEmpty() else ""
            val legionPresenceJson = if (ldc == 200) ldj?.optJSONObject("presence")?.toString().orEmpty() else ""

            MeshStateStore.update(context) {
                putBoolean("mbook_online", mbookOnline)
                if (ms.json != null) putInt("mbook_plugins", ms.json.optInt("plugin_count", 0))
                putInt("mbook_rtt_ms", if (ma.code == 200) ma.rttMs else ms.rttMs)
                putInt("mbook_active_jobs", mbookActive)
                putInt("mbook_ssh_count", mbookSsh)

                putBoolean("legion_online", legionOnline)
                if (ls.json != null) putInt("legion_plugins", ls.json.optInt("plugin_count", 0))
                putInt("legion_rtt_ms", if (la.code == 200) la.rttMs else ls.rttMs)
                putInt("legion_active_jobs", legionActive)
                putInt("legion_ssh_count", legionSsh)

                putBoolean("zima_online", zimaOnline)
                if (zs.json != null) putInt("zima_plugins", zs.json.optInt("plugin_count", 0))
                putInt("zima_rtt_ms", if (za.code == 200) za.rttMs else zs.rttMs)
                putInt("zima_active_jobs", zimaActive)
                putInt("zima_ssh_count", zimaSsh)

                if (mbookPresenceJson.isNotBlank()) putString("mbook_presence_json", mbookPresenceJson)
                else if (!mbookOnline) putString("mbook_presence_json", "")
                if (legionPresenceJson.isNotBlank()) putString("legion_presence_json", legionPresenceJson)
                else if (!legionOnline) putString("legion_presence_json", "")

                putString("running_job_id", runId)
                putString("running_job_peer", runPeer)
                putString("running_job_summary", runSum)
                putString("recent_mesh_events", outArr.toString())

                putBoolean("bookcast_ok", bc == 200 && bj != null)
                if (bj != null) {
                    putString("bookcast_version", bj.optString("version", "1.1.0"))
                    putString("active_preset", bj.optString("activePreset", "desk"))
                    putBoolean("vdisp_active", bj.optBoolean("virtualDisplayActive", false))
                    putString("vdisp_profile", bj.optString("virtualDisplayProfile", "off"))
                    putBoolean("sr_granted", bj.optBoolean("screenRecordingGranted", false))
                    putBoolean("ax_granted", bj.optBoolean("accessibilityGranted", false))
                }

                putBoolean("sonos_online", sonos.online)
                if (sonos.online) {
                    putInt("sonos_vol", sonos.volume)
                    putBoolean("sonos_muted", sonos.muted)
                    putBoolean("sonos_night", sonos.nightMode)
                    putBoolean("sonos_speech", sonos.speechMode)
                    putString("sonos_active_ip", sonos.activeIp)
                }

                putLong("last_sync_ms", System.currentTimeMillis())
                val totalActive = mbookActive + legionActive + zimaActive
                val statusMsg = when {
                    totalActive > 0 -> "$totalActive job(s) running"
                    !mbookOnline && !legionOnline && !zimaOnline -> "Mesh offline (mac=${ms.code}, win=${ls.code}, zima=${zs.code})"
                    else -> "Synced"
                }
                putString("last_action_status", statusMsg)
            }
        }
        MeshStateStore.read(context)
    }

    // ==================== ZERO-RCE PER-DEVICE DISPLAY, AUDIO & PRESENCE CONTROLS ====================

    suspend fun setDeviceDisplay(context: Context, peer: String, off: Boolean): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val act = if (off) "display_off" else "display_wake"
        val (code, json) = postMobileControl(context, peer, token, act, readTimeoutMs = 15000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val label = peerLabel(context, peer)
        val msg = if (ok) {
            if (off) "$label display off (awake)" else "$label display woke"
        } else "$label display failed ($code)"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun setDeviceMute(context: Context, peer: String, muted: Boolean): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val act = if (muted) "mute" else "unmute"
        val (code, json) = postMobileControl(context, peer, token, act, readTimeoutMs = 12000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val label = peerLabel(context, peer)
        val msg = if (ok) {
            if (muted) "$label muted" else "$label unmuted"
        } else "$label audio failed ($code)"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun setDeviceDisplayOffAndMute(context: Context, peer: String, enable: Boolean): String =
        withContext(Dispatchers.IO) {
            val token = MeshStateStore.getToken(context)
            if (token.isEmpty()) return@withContext "Mesh token not set"
            val act = if (enable) "display_off_mute" else "wake_unmute"
            val (code, json) = postMobileControl(context, peer, token, act, readTimeoutMs = 15000)
            val ok = code == 200 && (json?.optBoolean("ok", false) == true)
            val label = peerLabel(context, peer)
            val msg = if (ok) {
                if (enable) "$label display off & muted" else "$label awake & unmuted"
            } else "$label DeskPresence failed ($code)"
            MeshStateStore.update(context) { putString("last_action_status", msg) }
            msg
        }

    suspend fun lockDevice(context: Context, peer: String): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val (code, json) = postMobileControl(context, peer, token, "lock", readTimeoutMs = 10000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val label = peerLabel(context, peer)
        val msg = if (ok) "$label locked" else "$label lock failed ($code)"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun sleepDevice(context: Context, peer: String): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val (code, json) = postMobileControl(context, peer, token, "sleep", mapOf("confirm" to true), readTimeoutMs = 10000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val label = peerLabel(context, peer)
        val msg = if (ok) "$label entering Sleep…" else (json?.optString("detail")?.takeIf { it.isNotBlank() } ?: "$label sleep failed ($code)")
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun shutdownDevice(context: Context, peer: String): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val (code, json) = postMobileControl(context, peer, token, "shutdown", mapOf("confirm" to true), readTimeoutMs = 10000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val label = peerLabel(context, peer)
        val msg = if (ok) "$label shutting down…" else (json?.optString("detail")?.takeIf { it.isNotBlank() } ?: "$label shutdown failed ($code)")
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    /**
     * Cross-Domain Quick Scenes combining Lights + Smart Plugs + Workstation Displays + Sonos Beam.
     */
    suspend fun runCrossDomainScene(context: Context, scene: String): String = withContext(Dispatchers.IO) {
        when (scene.lowercase()) {
            "focus" -> {
                coroutineScope {
                    val l = async { HomeAssistantClient.applyPreset(context, "bright") }
                    val d = async { triggerDisplaysWake(context) }
                    val s = async { SonosUpnpClient.setEq("NightMode", false, context) }
                    l.await(); d.await(); s.await()
                }
                val msg = "Focus scene · Bright lights + Screens awake"
                MeshStateStore.update(context) { putString("last_action_status", msg) }
                msg
            }
            "wind_down" -> {
                coroutineScope {
                    val l = async { HomeAssistantClient.applyPreset(context, "cozy") }
                    val p = async { HomeAssistantClient.setPlugLedsMode(context, "off") }
                    val s = async { SonosUpnpClient.setEq("NightMode", true, context) }
                    l.await(); p.await(); s.await()
                }
                val msg = "Wind Down · Cozy lights + Plug LEDs off + Night Sound"
                MeshStateStore.update(context) { putString("last_action_status", msg) }
                msg
            }
            "all_off" -> {
                coroutineScope {
                    val l = async { HomeAssistantClient.turnOffAll(context) }
                    val d = async { setAllDisplayOffAndMute(context, enable = true, includeSonos = true, includePixelAudio = false, includeLights = false) }
                    val v = async { HomeAssistantClient.vampireOffPlugs(context, idleThresholdWatts = 5.0) }
                    l.await(); d.await(); v.await()
                }
                val msg = "All Off · Lights off + Displays muted + Vampire plugs off"
                MeshStateStore.update(context) { putString("last_action_status", msg) }
                msg
            }
            else -> "Unknown scene: $scene"
        }
    }

    suspend fun setDevicePresencePause(context: Context, peer: String, pause: Boolean, minutes: Int = 60): String =
        withContext(Dispatchers.IO) {
            val token = MeshStateStore.getToken(context)
            if (token.isEmpty()) return@withContext "Mesh token not set"
            val act = if (pause) "pause_presence" else "resume_presence"
            val extra = if (pause) mapOf("duration_minutes" to minutes) else emptyMap()
            val (code, json) = postMobileControl(context, peer, token, act, extra, readTimeoutMs = 10000)
            val ok = code == 200 && (json?.optBoolean("ok", false) == true)
            val label = peerLabel(context, peer)
            val msg = if (ok) {
                if (pause) "$label proximity paused (${minutes}m)" else "$label proximity resumed"
            } else "$label pause failed ($code)"
            MeshStateStore.update(context) { putString("last_action_status", msg) }
            msg
        }

    /**
     * Background sleep-mode side-effect dispatcher invoked by DeskBeaconService whenever
     * Sleep Mode transitions (e.g. Android Bedtime Mode sync, Quick Settings tile, widget, or :1822 API).
     *
     * On activate: turns off all Home Assistant lights (when includeLights=true), mutes Sonos Beam,
     * and dispatches anti-race display_off_mute to macOS first then Windows over Tailscale Mesh
     * as a redundant backstop alongside the instant signed-BLE FLAG_SLEEP_MODE broadcast.
     *
     * On deactivate: unmutes Sonos Beam and wakes/unmutes workstations without turning lights on.
     */
    @JvmStatic
    fun dispatchSleepSideEffectsAsync(
        context: Context,
        enable: Boolean,
        includeLights: Boolean = true,
        includeSonos: Boolean = true,
        reason: String = "sleep_mode",
    ) {
        val appCtx = context.applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val lightsDef = if (enable && includeLights) {
                    async { HomeAssistantClient.turnOffAll(appCtx) }
                } else null
                val sonosDef = if (includeSonos) {
                    async { SonosUpnpClient.setMute(enable, appCtx) }
                } else null
                val token = MeshStateStore.getToken(appCtx)
                var okHosts = 0
                if (token.isNotEmpty()) {
                    val act = if (enable) "display_off_mute" else "wake_unmute"
                    val (mc, mj) = postMobileControl(appCtx, "workstation-mac", token, act, readTimeoutMs = 10000)
                    if (mc == 200 && (mj?.optBoolean("ok", false) == true)) okHosts++
                    if (enable) delay(250)
                    val (lc, lj) = postMobileControl(appCtx, "workstation-win", token, act, readTimeoutMs = 10000)
                    if (lc == 200 && (lj?.optBoolean("ok", false) == true)) okHosts++
                }
                val lightsRes = lightsDef?.await()
                val sonosOk = sonosDef?.await() ?: false
                val prefix = if (reason.startsWith("android_bedtime")) {
                    if (enable) "Android Bedtime" else "Bedtime ended"
                } else {
                    if (enable) "Display Off & Mute" else "Awake & Unmuted"
                }
                val parts = buildList {
                    add(prefix)
                    if (okHosts > 0) add("$okHosts/2 PCs")
                    if (includeSonos && sonosOk) add(if (enable) "Beam muted" else "Beam live")
                    if (enable && includeLights && lightsRes != null && !lightsRes.contains("unreachable", true)) {
                        add("Lights off")
                    }
                }
                val msg = parts.joinToString(" · ")
                MeshStateStore.update(appCtx) {
                    if (includeSonos && sonosOk) putBoolean("sonos_muted", enable)
                    putString("last_action_status", msg)
                }
                us.thisness.sovereigndeck.widgets.WidgetRefresher.updateAllWidgets(appCtx)
            }
        }
    }

    /**
     * Master All-Devices Display Off & Mute / Wake & Unmute.
     * Sets DeskBeacon signed BLE flag AND calls zero-RCE mobile/device-control on both hosts in anti-race order
     * (macOS host first, then Windows host) + optional Home Assistant all-lights-off + optional Sonos Beam mute
     * + optional Pixel audio mute.
     */
    suspend fun setAllDisplayOffAndMute(
        context: Context,
        enable: Boolean,
        includeSonos: Boolean = true,
        includePixelAudio: Boolean = false,
        includeLights: Boolean = DeskBeaconService.isSleepSyncLightsEnabled(context),
    ): String = withContext(Dispatchers.IO) {
        DeskBeaconService.setSleepMode(context, enable, true)
        if (includePixelAudio) {
            setPixelMediaMute(context, enable)
        }
        val lightsDef = async {
            if (enable && includeLights) HomeAssistantClient.turnOffAll(context) else null
        }
        val sonosDef = async {
            if (includeSonos) SonosUpnpClient.setMute(enable, context) else false
        }
        val token = MeshStateStore.getToken(context)
        var okHosts = 0
        if (token.isNotEmpty()) {
            val act = if (enable) "display_off_mute" else "wake_unmute"
            val (mc, mj) = postMobileControl(context, "workstation-mac", token, act, readTimeoutMs = 10000)
            if (mc == 200 && (mj?.optBoolean("ok", false) == true)) okHosts++
            if (enable) delay(250)
            val (lc, lj) = postMobileControl(context, "workstation-win", token, act, readTimeoutMs = 10000)
            if (lc == 200 && (lj?.optBoolean("ok", false) == true)) okHosts++
        }
        val lightsRes = lightsDef.await()
        val sonosOk = sonosDef.await()
        val parts = buildList {
            add(if (enable) "Display Off & Mute" else "Awake & Unmuted")
            if (okHosts > 0) add("$okHosts/2 PCs")
            if (includeSonos && sonosOk) add(if (enable) "Beam muted" else "Beam live")
            if (enable && includeLights && lightsRes != null && !lightsRes.contains("unreachable", true)) {
                add("Lights off")
            }
        }
        val msg = parts.joinToString(" · ")
        MeshStateStore.update(context) {
            if (includeSonos && sonosOk) putBoolean("sonos_muted", enable)
            putString("last_action_status", msg)
        }
        msg
    }

    // ==================== LOCAL PIXEL CONTROLS ====================

    fun isPixelMediaMuted(context: Context): Boolean = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }.getOrDefault(false)

    fun setPixelMediaMute(context: Context, muted: Boolean): String = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
            0,
        )
        if (muted) "Pixel media muted" else "Pixel media unmuted"
    }.getOrDefault("Audio control unavailable")

    fun isPixelDndOn(context: Context): Boolean = runCatching {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

    fun setPixelDnd(context: Context, enabled: Boolean): String = runCatching {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) return "Grant Do Not Disturb access first"
        nm.setInterruptionFilter(
            if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL,
        )
        if (enabled) "Pixel DND enabled" else "Pixel DND off"
    }.getOrDefault("DND toggle failed")

    fun lockPixelScreen(context: Context): String = runCatching {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val cn = ComponentName(context, DeskAdminReceiver::class.java)
        if (!dpm.isAdminActive(cn)) return "Enable Device Admin first to lock Pixel"
        dpm.lockNow()
        "Pixel locked"
    }.getOrDefault("Lock unavailable")

    // ==================== MESH, BOOKCAST, SONOS & ASK ACTIONS ====================

    suspend fun cancelActiveJob(context: Context, peer: String? = null, jobId: String? = null): String = withContext(Dispatchers.IO) {
        val snap = MeshStateStore.read(context)
        val targetPeer = (peer ?: snap.runningJobPeer).trim()
        val targetId = (jobId ?: snap.runningJobId).trim()
        if (targetPeer.isEmpty() || targetId.isEmpty()) {
            return@withContext "No running job to cancel"
        }
        val token = MeshStateStore.getToken(context)
        val baseUrl = meshBaseUrl(context, targetPeer)
        if (baseUrl.isEmpty()) return@withContext "Mesh endpoint not provisioned"
        val (code, json) = requestJson(
            "$baseUrl/v1/activity/cancel",
            token,
            JSONObject().put("id", targetId),
            reason = "widget_cancel_job",
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val msg = if (ok) "Killed $targetId on $targetPeer" else "Cancel failed ($code)"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        if (ok) refreshAll(context)
        msg
    }

    suspend fun triggerDisplaysOff(context: Context): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val (mc, mj) = postMobileControl(context, "workstation-mac", token, "display_off", readTimeoutMs = 15000)
        delay(200)
        val (lc, lj) = postMobileControl(context, "workstation-win", token, "display_off", readTimeoutMs = 15000)
        val okCount = listOf(mc == 200 && mj?.optBoolean("ok") == true, lc == 200 && lj?.optBoolean("ok") == true).count { it }
        val msg = if (okCount > 0) "Displays Off ($okCount/2 awake)" else "Displays Off failed"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun triggerDisplaysWake(context: Context): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) return@withContext "Mesh token not set"
        val (mOk, lOk) = coroutineScope {
            val mDef = async {
                val (c, j) = postMobileControl(context, "workstation-mac", token, "display_wake", readTimeoutMs = 10000)
                c == 200 && j?.optBoolean("ok") == true
            }
            val lDef = async {
                val (c, j) = postMobileControl(context, "workstation-win", token, "display_wake", readTimeoutMs = 10000)
                c == 200 && j?.optBoolean("ok") == true
            }
            mDef.await() to lDef.await()
        }
        val okCount = listOf(mOk, lOk).count { it }
        val msg = if (okCount > 0) "Woke displays ($okCount/2)" else "Wake failed"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun toggleVirtualDisplay(context: Context, action: String = "toggle"): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val bcUrl = bookcastUrl(context)
        if (bcUrl.isEmpty()) return@withContext "BookCast URL not provisioned"
        val (code, json) = requestJson(
            "$bcUrl/api/virtual-display",
            token,
            JSONObject().put("action", action),
            readTimeoutMs = 10000,
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        if (code == 200 && json != null) {
            val active = json.optBoolean("virtualDisplayActive", false)
            val profile = json.optString("virtualDisplayProfile", "off")
            val msg = if (active) "Virtual $profile ON (120Hz)" else "Virtual Display OFF"
            MeshStateStore.update(context) {
                putBoolean("vdisp_active", active)
                putString("vdisp_profile", profile)
                putString("last_action_status", msg)
            }
            msg
        } else {
            val err = "Virtual Display failed ($code)"
            MeshStateStore.update(context) { putString("last_action_status", err) }
            err
        }
    }

    suspend fun toggleDisplayPreset(context: Context, forcedPreset: String? = null): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val bcUrl = bookcastUrl(context)
        if (bcUrl.isEmpty()) return@withContext "BookCast URL not provisioned"
        val current = MeshStateStore.read(context).activePreset
        val next = forcedPreset ?: if (current == "phone") "desk" else "phone"
        val (code, json) = requestJson(
            "$bcUrl/api/display-preset",
            token,
            JSONObject().put("preset", next),
            readTimeoutMs = 10000,
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        if (code == 200 && json != null) {
            val detail = json.optString("detail", "Switched to $next")
            MeshStateStore.update(context) {
                putString("active_preset", json.optString("preset", next))
                putString("last_action_status", detail)
            }
            detail
        } else {
            val err = "Display preset failed ($code)"
            MeshStateStore.update(context) { putString("last_action_status", err) }
            err
        }
    }

    suspend fun wakeMac(context: Context): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val bcUrl = bookcastUrl(context)
        if (bcUrl.isEmpty()) return@withContext "BookCast URL not provisioned"
        val macLabel = MeshStateStore.getMacPeerName(context)
        val (code, _) = requestJson("$bcUrl/api/wake", token, JSONObject(), fromPeer = MeshStateStore.getSelfPeerName(context))
        val msg = if (code == 200) "$macLabel awake" else "Wake failed ($code)"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun setSonosVolumeAbsolute(context: Context, targetVol: Int): String = withContext(Dispatchers.IO) {
        val v = targetVol.coerceIn(0, 100)
        val ok = SonosUpnpClient.setVolume(v, context)
        if (ok) {
            val msg = "Sonos Vol $v%"
            MeshStateStore.update(context) {
                putBoolean("sonos_online", true)
                putInt("sonos_vol", v)
                putString("last_action_status", msg)
            }
            return@withContext msg
        }
        val token = MeshStateStore.getToken(context)
        val macLabel = MeshStateStore.getMacPeerName(context)
        val (code, j) = postMobileControl(context, "workstation-mac", token, "sonos_volume", mapOf("value" to v))
        val msg = if (code == 200 && j?.optBoolean("ok") == true) "Sonos Vol $v% (via $macLabel)" else "Sonos unreachable"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun adjustSonosVolume(context: Context, delta: Int): String = withContext(Dispatchers.IO) {
        val cur = SonosUpnpClient.fetchState(context)
        if (cur.online) {
            val next = (cur.volume + delta).coerceIn(0, 100)
            val ok = SonosUpnpClient.setVolume(next, context)
            val msg = if (ok) "Sonos Vol $next%" else "Sonos vol failed"
            MeshStateStore.update(context) {
                putBoolean("sonos_online", true)
                if (ok) putInt("sonos_vol", next)
                putString("last_action_status", msg)
            }
            return@withContext msg
        }
        val token = MeshStateStore.getToken(context)
        val macLabel = MeshStateStore.getMacPeerName(context)
        val sign = if (delta >= 0) "+$delta" else "$delta"
        val (code, j) = postMobileControl(context, "workstation-mac", token, "sonos_volume", mapOf("delta" to delta))
        val msg = if (code == 200 && j?.optBoolean("ok") == true) "Sonos Vol $sign (via $macLabel)" else "Sonos unreachable"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    suspend fun toggleSonosMute(context: Context): String = withContext(Dispatchers.IO) {
        val cur = SonosUpnpClient.fetchState(context)
        if (cur.online) {
            val next = !cur.muted
            val ok = SonosUpnpClient.setMute(next, context)
            val msg = if (ok) (if (next) "Sonos Muted" else "Sonos Unmuted") else "Sonos mute failed"
            MeshStateStore.update(context) {
                putBoolean("sonos_online", true)
                if (ok) putBoolean("sonos_muted", next)
                putString("last_action_status", msg)
            }
            return@withContext msg
        }
        val token = MeshStateStore.getToken(context)
        val macLabel = MeshStateStore.getMacPeerName(context)
        val (code, j) = postMobileControl(context, "workstation-mac", token, "sonos_mute")
        if (code == 200 && j?.optBoolean("ok") == true) "Sonos mute toggled (via $macLabel)" else "Sonos offline (home LAN)"
    }

    suspend fun toggleSonosEq(context: Context, eqType: String): String = withContext(Dispatchers.IO) {
        val cur = SonosUpnpClient.fetchState(context)
        if (cur.online) {
            val isNight = eqType == "NightMode"
            val next = if (isNight) !cur.nightMode else !cur.speechMode
            val ok = SonosUpnpClient.setEq(eqType, next, context)
            val label = if (isNight) "Night Sound" else "Speech Enhance"
            val msg = if (ok) "$label ${if (next) "ON" else "OFF"}" else "$label failed"
            MeshStateStore.update(context) {
                putBoolean("sonos_online", true)
                if (ok) putBoolean(if (isNight) "sonos_night" else "sonos_speech", next)
                putString("last_action_status", msg)
            }
            return@withContext msg
        }
        "Sonos offline (home LAN)"
    }

    suspend fun handoffAudioToMac(context: Context): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val macLabel = MeshStateStore.getMacPeerName(context)
        val (code, j) = postMobileControl(context, "workstation-mac", token, "airpods_handoff", readTimeoutMs = 15000)
        val msg = if (code == 200 && j?.optBoolean("ok") == true) "AirPods -> $macLabel triggered" else "Handoff failed ($code)"
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        msg
    }

    data class AskResult(
        val ok: Boolean,
        val peer: String,
        val reply: String,
        val conversationId: String = "",
        val durationMs: Long = 0L,
        val error: String = "",
    )

    suspend fun askAntigravity(
        context: Context,
        peer: String,
        prompt: String,
        conversationId: String? = null,
    ): AskResult = withContext(Dispatchers.IO) {
        val normPeer = MeshStateStore.normalizePeerKey(peer, context)
        val selfName = MeshStateStore.getSelfPeerName(context)

        // 100% Offline Field AI (Tensor G5 Android 17 Debian VM running Ollama :11434)
        if (normPeer == "offline") {
            MeshStateStore.update(context) {
                putString("last_ask_peer", "offline")
                putString("last_action_status", "Asking Offline Ollama…")
            }
            return@withContext askOfflineOllama(context, prompt)
        }

        // Native on-device Antigravity (embedded libagy.so inside Homelab)
        if (normPeer == "pixel") {
            val mgr = DeskBeaconService.getAgyManager()
                ?: return@withContext AskResult(
                    ok = false,
                    peer = selfName,
                    reply = "",
                    error = "Local Antigravity runtime is still starting. Open the Hub tab to verify.",
                )
            MeshStateStore.update(context) {
                putString("last_ask_peer", "pixel")
                putString("last_action_status", "Asking local $selfName…")
            }
            val res = mgr.runPromptSync(prompt, "", 180, "")
            val ok = res.optBoolean("ok", false)
            val durationMs = res.optLong("duration_ms", 0L)
            val stdout = res.optString("stdout", "").trim()
            val rawStderr = res.optString("stderr", "").trim()
            val cleanedStderr = rawStderr.lineSequence()
                .map { it.trim() }
                .filter {
                    it.isNotEmpty() &&
                        !it.startsWith("ERROR: logging before google.Init") &&
                        !it.startsWith("warning: --mode") &&
                        !it.startsWith("I0") &&
                        !it.startsWith("W0")
                }
                .joinToString(" ")
            val errMsg = res.optString("error", "").trim()
            if (ok && stdout.isNotEmpty()) {
                MeshStateStore.update(context) {
                    putString("last_ask_peer", "pixel")
                    putString("last_ask_prompt", prompt.take(400))
                    putString("last_ask_reply", stdout.take(2400))
                    putBoolean("last_ask_ok", true)
                    putLong("last_ask_ts_ms", System.currentTimeMillis())
                    putLong("last_ask_duration_ms", durationMs)
                    putString("last_ask_conv_id", "")
                    putString("last_action_status", "Replied from $selfName")
                }
                return@withContext AskResult(
                    ok = true,
                    peer = selfName,
                    reply = stdout,
                    durationMs = durationMs,
                )
            }
            val timedOut = res.optBoolean("timed_out", false)
            val friendlyErr = when {
                timedOut -> "Local Antigravity timed out after 180s. Try a shorter prompt or switch to a desktop peer."
                errMsg.isNotBlank() -> errMsg
                cleanedStderr.isNotBlank() -> cleanedStderr.take(240)
                else -> "Local Antigravity failed. Sign in on the Hub tab."
            }
            MeshStateStore.update(context) { putString("last_action_status", "$selfName ask failed") }
            return@withContext AskResult(
                ok = false,
                peer = selfName,
                reply = "",
                durationMs = durationMs,
                error = friendlyErr,
            )
        }

        val token = MeshStateStore.getToken(context)
        if (token.isEmpty()) {
            return@withContext AskResult(
                ok = false,
                peer = normPeer,
                reply = "",
                error = "Mesh token is not configured yet. Open the Hub tab to set it.",
            )
        }
        val baseUrl = meshBaseUrl(context, normPeer)
        if (baseUrl.isEmpty()) {
            return@withContext AskResult(
                ok = false,
                peer = normPeer,
                reply = "",
                error = "Mesh endpoint URL is not provisioned yet.",
            )
        }
        val peerDisplay = peerLabel(context, normPeer)
        MeshStateStore.update(context) {
            putString("last_ask_peer", normPeer)
            putString("last_action_status", "Asking $peerDisplay…")
        }
        val payload = JSONObject()
            .put("prompt", prompt)
            .put("sandbox", true)
        if (!conversationId.isNullOrBlank()) {
            payload.put("conversation_id", conversationId.trim())
        }
        val (code, json) = requestJson(
            "$baseUrl/v1/agy",
            token,
            payload,
            connectTimeoutMs = 6000,
            readTimeoutMs = 180000,
            reason = "quick_ask",
            fromPeer = selfName,
        )
        if (code == 200 && json != null) {
            val apiOk = json.optBoolean("ok", true)
            val parsed = json.optJSONObject("parsed")
            val convId = parsed?.optString("conversation_id")?.trim().orEmpty()
            val durationMs = json.optLong("duration_ms", 0L).takeIf { it > 0L }
                ?: ((parsed?.optDouble("duration_seconds", 0.0) ?: 0.0) * 1000.0).toLong()
            val text = parsed?.optString("response")?.trim()?.takeIf { it.isNotEmpty() }
                ?: parsed?.optString("result")?.trim()?.takeIf { it.isNotEmpty() }
                ?: parsed?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }
                ?: json.optString("stdout").trim().takeIf { it.isNotEmpty() && it != "null" }
            val errMsg = json.optString("error").trim().takeIf { it.isNotEmpty() }
                ?: json.optString("stderr").trim().takeIf { it.isNotEmpty() }

            if (apiOk && !text.isNullOrBlank()) {
                MeshStateStore.update(context) {
                    putString("last_ask_peer", normPeer)
                    putString("last_ask_prompt", prompt.take(400))
                    putString("last_ask_reply", text.take(2400))
                    putBoolean("last_ask_ok", true)
                    putLong("last_ask_ts_ms", System.currentTimeMillis())
                    putLong("last_ask_duration_ms", durationMs)
                    putString("last_ask_conv_id", convId)
                    putString("last_action_status", "Replied from $normPeer")
                }
                AskResult(
                    ok = true,
                    peer = normPeer,
                    reply = text,
                    conversationId = convId,
                    durationMs = durationMs,
                )
            } else {
                val friendlyErr = errMsg ?: "Antigravity on $normPeer returned no response."
                MeshStateStore.update(context) {
                    putString("last_action_status", "$normPeer ask failed")
                }
                AskResult(
                    ok = false,
                    peer = normPeer,
                    reply = "",
                    conversationId = convId,
                    durationMs = durationMs,
                    error = friendlyErr,
                )
            }
        } else {
            val friendlyErr = when (code) {
                in Int.MIN_VALUE..0 -> "Could not reach $normPeer over Tailscale. Make sure it is awake and online."
                401, 403 -> "Peer $normPeer rejected the request (HTTP $code). Check your Mesh token."
                504 -> "Antigravity on $normPeer timed out before finishing."
                else -> json?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: "Peer $normPeer returned HTTP $code."
            }
            MeshStateStore.update(context) {
                putString("last_action_status", "$normPeer error (HTTP $code)")
            }
            AskResult(
                ok = false,
                peer = normPeer,
                reply = "",
                error = friendlyErr,
            )
        }
    }

    // ==================== F5: 100% OFFLINE FIELD AI (DEBIAN VM OLLAMA :11434) ====================

    private fun discoverOllamaHosts(): List<String> {
        val list = LinkedHashSet<String>()
        list.add("127.0.0.1")
        runCatching {
            val ipFile = File("/sdcard/Download/.pixel-linux-ip")
            if (ipFile.exists()) {
                val ip = ipFile.readText().trim().lines().firstOrNull()?.trim().orEmpty()
                if (ip.startsWith("10.112.") || ip.startsWith("10.0.") || ip.startsWith("192.168.")) {
                    list.add(ip)
                }
            }
        }
        runCatching {
            val arp = File("/proc/net/arp")
            if (arp.exists()) {
                arp.readLines().drop(1).forEach { ln ->
                    val cols = ln.trim().split(Regex("\\s+"))
                    if (cols.size >= 6 && cols[5].startsWith("avf_tap")) {
                        list.add(cols[0])
                    }
                }
            }
        }
        return list.toList()
    }

    /**
     * Minimal HTTP/1.1 client strictly scoped to private local Debian VM hosts (127.0.0.1 / 10.112.x.x)
     * so base-config cleartextTrafficPermitted="false" stays enforced for all external traffic.
     */
    private fun localVmHttp(
        host: String,
        port: Int,
        method: String,
        path: String,
        bodyJson: String? = null,
        connectTimeoutMs: Int = 1000,
        readTimeoutMs: Int = 120_000,
    ): Pair<Int, String> {
        if (host != "127.0.0.1" && !host.startsWith("10.112.") && !host.startsWith("10.0.")) {
            return -1 to "non_local_vm_host_blocked"
        }
        Socket().use { sock ->
            sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
            sock.soTimeout = readTimeoutMs
            val bodyBytes = bodyJson?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            val req = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: $host:$port\r\n")
                append("Connection: close\r\n")
                append("Accept: application/json\r\n")
                if (bodyJson != null) {
                    append("Content-Type: application/json; charset=utf-8\r\n")
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("\r\n")
            }
            val os = sock.getOutputStream()
            os.write(req.toByteArray(Charsets.UTF_8))
            if (bodyBytes.isNotEmpty()) os.write(bodyBytes)
            os.flush()

            val baos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            val ins = sock.getInputStream()
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                baos.write(buf, 0, n)
                if (baos.size() > 512_000) break
            }
            val raw = baos.toString("UTF-8")
            val sep = raw.indexOf("\r\n\r\n")
            if (sep < 0) return -1 to raw
            val headerPart = raw.substring(0, sep)
            var bodyPart = raw.substring(sep + 4)
            val statusCode = headerPart.lines().firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
            if (headerPart.contains("transfer-encoding: chunked", ignoreCase = true)) {
                bodyPart = decodeChunked(bodyPart)
            }
            return statusCode to bodyPart
        }
    }

    private fun decodeChunked(src: String): String {
        val sb = StringBuilder()
        var idx = 0
        while (idx < src.length) {
            val crlf = src.indexOf("\r\n", idx)
            if (crlf < 0) break
            val sizeHex = src.substring(idx, crlf).trim().substringBefore(';')
            val len = sizeHex.toIntOrNull(16) ?: break
            if (len == 0) break
            val start = crlf + 2
            val end = (start + len).coerceAtMost(src.length)
            sb.append(src, start, end)
            idx = end + 2
        }
        return sb.toString()
    }

    /** Returns Pair(vmHostIp, activeModelName) if local Debian VM Ollama (:11434) is reachable. */
    suspend fun probeOfflineOllama(): Pair<String, String>? = withContext(Dispatchers.IO) {
        for (host in discoverOllamaHosts()) {
            val hit = runCatching {
                val (code, raw) = localVmHttp(host, 11434, "GET", "/api/tags", connectTimeoutMs = 900, readTimeoutMs = 2000)
                if (code == 200) {
                    val models = JSONObject(raw).optJSONArray("models")
                    val modelName = if (models != null && models.length() > 0) {
                        models.optJSONObject(0)?.optString("name", "").orEmpty()
                    } else ""
                    host to modelName.ifBlank { "qwen2.5:0.5b" }
                } else null
            }.getOrNull()
            if (hit != null) return@withContext hit
        }
        null
    }

    private suspend fun askOfflineOllama(context: Context, prompt: String): AskResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val found = probeOfflineOllama()
            ?: return@withContext AskResult(
                ok = false,
                peer = "offline",
                reply = "",
                error = "Offline Ollama (:11434) is not running. Open Debian Linux Terminal to wake the VM.",
            )
        val (vmHost, modelName) = found
        val body = JSONObject()
            .put("model", modelName)
            .put("prompt", prompt)
            .put("stream", false)
            .toString()
        return@withContext runCatching {
            val (code, text) = localVmHttp(vmHost, 11434, "POST", "/api/generate", bodyJson = body, connectTimeoutMs = 3000, readTimeoutMs = 120_000)
            val durMs = System.currentTimeMillis() - t0
            if (code == 200) {
                val reply = JSONObject(text).optString("response", "").trim()
                if (reply.isNotEmpty()) {
                    MeshStateStore.update(context) {
                        putString("last_ask_peer", "offline")
                        putString("last_ask_reply", reply.take(2400))
                        putBoolean("last_ask_ok", true)
                        putLong("last_ask_ts_ms", System.currentTimeMillis())
                        putLong("last_ask_duration_ms", durMs)
                        putString("last_action_status", "Offline $modelName replied")
                    }
                    AskResult(ok = true, peer = "offline", reply = "[$modelName · Offline]\n$reply", durationMs = durMs)
                } else {
                    AskResult(ok = false, peer = "offline", reply = "", durationMs = durMs, error = "Ollama returned an empty response.")
                }
            } else {
                AskResult(ok = false, peer = "offline", reply = "", durationMs = durMs, error = "Ollama HTTP $code: ${text.take(180)}")
            }
        }.getOrElse { e ->
            AskResult(ok = false, peer = "offline", reply = "", error = "Offline Ollama error: ${e.message}")
        }
    }

    // ==================== F4: REAL-TIME EVENT BUS (CLIPBOARD MIRROR & LIFE OS CAPTURE) ====================

    suspend fun pushClipboardToWorkstations(
        context: Context,
        text: String,
        kind: String = "otp",
        sourceApp: String = "pixel",
    ): String = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        if (token.isEmpty() || text.isBlank()) return@withContext "No mesh token"
        val winUrl = winMeshUrl(context)
        val macUrl = macMeshUrl(context)
        val fromPeer = MeshStateStore.getSelfPeerName(context)
        val body = JSONObject()
            .put("text", text.take(2048))
            .put("kind", kind)
            .put("source_app", sourceApp.take(64))
        coroutineScope {
            val lDef = async {
                requestJson(if (winUrl.isNotEmpty()) "$winUrl/v1/mobile/clipboard" else "", token, body, connectTimeoutMs = 2000, readTimeoutMs = 3500, reason = "otp_mirror", fromPeer = fromPeer)
            }
            val mDef = async {
                requestJson(if (macUrl.isNotEmpty()) "$macUrl/v1/mobile/clipboard" else "", token, body, connectTimeoutMs = 2000, readTimeoutMs = 3500, reason = "otp_mirror", fromPeer = fromPeer)
            }
            val (lc, lj) = lDef.await()
            val (mc, mj) = mDef.await()
            val hit = mutableListOf<String>()
            if (lc == 200 && lj?.optBoolean("ok") == true) hit.add(MeshStateStore.getWinPeerName(context))
            if (mc == 200 && mj?.optBoolean("ok") == true) hit.add(MeshStateStore.getMacPeerName(context))
            if (hit.isEmpty()) "No awake desktop" else hit.joinToString("+")
        }
    }

    suspend fun captureToLifeOs(
        context: Context,
        title: String,
        summary: String = "",
        priority: String = "P1",
        sourceApp: String = "pixel",
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val srvUrl = serverMeshUrl(context)
        if (token.isEmpty() || srvUrl.isEmpty()) return@withContext false to "Mesh endpoint not set"
        val body = JSONObject()
            .put("title", title.take(200))
            .put("summary", summary.take(1500))
            .put("priority", priority)
            .put("domain", "mobile")
            .put("source_app", sourceApp.take(64))
        val (code, j) = requestJson(
            "$srvUrl/v1/mobile/life-capture",
            token,
            body,
            connectTimeoutMs = 3500,
            readTimeoutMs = 8000,
            reason = "life_capture",
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        if (code == 200 && j?.optBoolean("ok") == true) {
            refreshLifeSummary(context)
            true to "Captured (${j.optString("slug")})"
        } else {
            false to (j?.optString("error")?.takeIf { it.isNotBlank() } ?: "Capture failed (HTTP $code)")
        }
    }

    // ==================== F7: LIFE & CORTEX STANDING-INTENT WIDGET SYNC ====================

    private const val LIFE_CACHE_KEY = "life_os_summary_json"

    suspend fun refreshLifeSummary(context: Context): LifeOsSummarySnapshot = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val srvUrl = serverMeshUrl(context)
        if (token.isEmpty() || srvUrl.isEmpty()) return@withContext readCachedLifeSummary(context)
        val (code, j) = requestJson(
            "$srvUrl/v1/mobile/life-summary",
            token,
            connectTimeoutMs = 3000,
            readTimeoutMs = 6000,
            silent = true,
            reason = "life_widget",
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        if (code == 200 && j != null && j.optBoolean("ok", false)) {
            MeshStateStore.update(context) { putString(LIFE_CACHE_KEY, j.toString()) }
            return@withContext parseLifeSummary(j)
        }
        readCachedLifeSummary(context)
    }

    fun readCachedLifeSummary(context: Context): LifeOsSummarySnapshot {
        val raw = context.getSharedPreferences("sovereign_deck_state", Context.MODE_PRIVATE)
            .getString(LIFE_CACHE_KEY, "") ?: ""
        if (raw.isBlank()) return LifeOsSummarySnapshot()
        return runCatching { parseLifeSummary(JSONObject(raw)) }.getOrDefault(LifeOsSummarySnapshot())
    }

    private fun parseLifeSummary(j: JSONObject): LifeOsSummarySnapshot {
        val items = mutableListOf<LifeOsItemUi>()
        val arr = j.optJSONArray("top_items")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                items.add(
                    LifeOsItemUi(
                        slug = o.optString("slug"),
                        title = o.optString("title"),
                        priority = o.optString("priority", "P2"),
                        status = o.optString("status", "open"),
                        dueDate = o.optString("due_date"),
                        domain = o.optString("domain"),
                    ),
                )
            }
        }
        val intents = mutableListOf<StandingIntentUi>()
        val iArr = j.optJSONArray("standing_intents")
        if (iArr != null) {
            for (i in 0 until iArr.length()) {
                val o = iArr.optJSONObject(i) ?: continue
                intents.add(
                    StandingIntentUi(
                        id = o.optInt("id"),
                        title = o.optString("title"),
                        priority = o.optInt("priority", 3),
                        cadence = o.optString("cadence"),
                    ),
                )
            }
        }
        val nextEv = j.optJSONObject("next_event")?.optString("title").orEmpty()
        return LifeOsSummarySnapshot(
            loaded = true,
            openCount = j.optInt("open_count", 0),
            p0Count = j.optInt("p0_count", 0),
            overdueCount = j.optInt("overdue_count", 0),
            topItems = items,
            standingIntents = intents,
            nextEventTitle = nextEv,
            updatedAt = j.optString("updated_at"),
        )
    }

    fun launchBookCast(context: Context) {
        val base = bookcastUrl(context)
        if (base.isEmpty()) return
        val token = MeshStateStore.getToken(context)
        val url = if (token.isNotEmpty()) "$base/#token=$token" else base
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun launchArtemis(context: Context) {
        val pm = context.packageManager
        val apollo = apolloUrl(context)
        val launch = pm.getLaunchIntentForPackage("com.limelight.noir")
            ?: pm.getLaunchIntentForPackage("com.limelight")
            ?: if (apollo.isNotEmpty()) Intent(Intent.ACTION_VIEW, Uri.parse(apollo)) else return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(launch) }
    }

    // ==================== 4-NODE ULTRA ACCOUNT & NANO HUD SWITCHER ====================

    suspend fun fetchFleetUltraStatus(context: Context): FleetUltraSnapshot = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val winUrl = winMeshUrl(context)
        if (token.isEmpty() || winUrl.isEmpty()) return@withContext FleetUltraSnapshot(error = "Mesh endpoint not set")
        val payload = JSONObject()
            .put("command", "python -X utf8 \"%USERPROFILE%\\.local\\bin\\ultra-switch.py\" status --json")
            .put("shell", "cmd")
            .put("timeout", 25)
        val (code, resp) = requestJson(
            "$winUrl/v1/exec",
            token,
            payload,
            connectTimeoutMs = 4000,
            readTimeoutMs = 28000,
            silent = true,
            reason = "ultra_fleet_status",
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        if (code != 200 || resp == null || !resp.optBoolean("ok", false)) {
            return@withContext FleetUltraSnapshot(error = "Windows mesh offline (HTTP $code)")
        }
        val stdout = resp.optString("stdout", "").trim()
        val parsed = runCatching { JSONObject(stdout) }.getOrNull()
            ?: return@withContext FleetUltraSnapshot(error = "Invalid ultra-switch JSON")
        val nodesObj = parsed.optJSONObject("nodes") ?: JSONObject()
        val preferredOrder = listOf(
            MeshStateStore.getWinPeerName(context),
            MeshStateStore.getMacPeerName(context),
            MeshStateStore.getServerPeerName(context),
            MeshStateStore.getSelfPeerName(context),
        )
        val remaining = buildList {
            val ks = nodesObj.keys()
            while (ks.hasNext()) {
                val k = ks.next()
                if (k !in preferredOrder) add(k)
            }
        }
        val list = mutableListOf<FleetUltraNodeUi>()
        for (name in preferredOrder + remaining) {
            val n = nodesObj.optJSONObject(name) ?: continue
            list.add(
                FleetUltraNodeUi(
                    name = name,
                    ok = n.optBoolean("ok", false),
                    authenticated = n.optBoolean("authenticated", false),
                    badge = n.optString("badge", "?"),
                    slot = n.optString("slot", "unknown"),
                    account = n.optString("account", ""),
                    weeklyPct = if (n.has("weekly_left_pct") && !n.isNull("weekly_left_pct")) n.optDouble("weekly_left_pct") else null,
                    fiveHPct = if (n.has("five_h_left_pct") && !n.isNull("five_h_left_pct")) n.optDouble("five_h_left_pct") else null,
                    reserveWarn = n.optBoolean("reserve_warn", false),
                    error = n.optString("error", ""),
                ),
            )
        }
        val slotsArr = parsed.optJSONArray("active_slots")
        val slots = mutableListOf<String>()
        if (slotsArr != null) {
            for (i in 0 until slotsArr.length()) slots.add(slotsArr.optString(i))
        }
        val cloud = parsed.optJSONObject("cloud")
        FleetUltraSnapshot(
            loaded = true,
            aligned = parsed.optBoolean("fleet_aligned", true),
            activeSlots = slots,
            nodes = list,
            gcloudConfig = cloud?.optString("gcloud_active_config", "").orEmpty(),
            gcloudBadge = cloud?.optString("gcloud_badge", "").orEmpty(),
            colabSlot = cloud?.optString("colab_slot", "").orEmpty(),
        )
    }

    suspend fun runUltraSwitchOnLegion(context: Context, args: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val token = MeshStateStore.getToken(context)
        val winUrl = winMeshUrl(context)
        if (token.isEmpty() || winUrl.isEmpty()) return@withContext false to "Mesh endpoint not set"
        val payload = JSONObject()
            .put("command", "python -X utf8 \"%USERPROFILE%\\.local\\bin\\ultra-switch.py\" $args")
            .put("shell", "cmd")
            .put("timeout", 25)
        val (code, resp) = requestJson(
            "$winUrl/v1/exec",
            token,
            payload,
            connectTimeoutMs = 4000,
            readTimeoutMs = 28000,
            reason = "ultra_switch_action",
            fromPeer = MeshStateStore.getSelfPeerName(context),
        )
        if (code != 200 || resp == null) return@withContext false to "Windows peer HTTP $code"
        val ok = resp.optBoolean("ok", false) && resp.optInt("returncode", -1) == 0
        val out = resp.optString("stdout", "").trim().ifBlank { resp.optString("stderr", "").trim() }
        ok to (out.take(180).ifBlank { if (ok) "Done" else "Failed" })
    }
}
