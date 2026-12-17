package us.thisness.warp

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class SonosStatus(
    val online: Boolean = false,
    val volume: Int = 25,
    val muted: Boolean = false,
    val nightSound: Boolean = false,
    val speechEnhancement: Boolean = false,
    val ip: String = "",
)

data class RoomLightItem(
    val entityId: String,
    val name: String,
    val isOn: Boolean,
    val brightnessPct: Int,
    val kelvin: Int,
)

data class RoomPlugItem(
    val entityId: String,
    val name: String,
    val isOn: Boolean,
    val watts: Double?,
)

data class RoomSnapshot(
    val online: Boolean = false,
    val lights: List<RoomLightItem> = emptyList(),
    val plugs: List<RoomPlugItem> = emptyList(),
    val totalWatts: Double = 0.0,
    val error: String = "",
)

data class WarpPeerStatus(
    val online: Boolean = false,
    val udpRttMs: Int = -1,
    val displaysAsleep: Boolean = false,
    val nits: Int = 250,
    val muted: Boolean = false,
    val detail: String = "",
)

/**
 * Multi-transport REST & UPnP client for Warp:
 *  - WARP desktop HTTP/MCP daemon (:18433) for Input / Displays / Audio / Room control
 *  - Home Assistant REST API for Lights (RGB/Kelvin), Smart Plugs (toggles + wattage), and Room Scenes
 *  - Direct local Sonos Beam UPnP SOAP (:1400) + BeamPixel (BLNK :18422) launcher
 */
object WarpApiClient {
    private const val SONOS_SERVICE_URN = "urn:schemas-upnp-org:service:RenderingControl:1"

    private fun httpJson(
        urlStr: String,
        method: String = "GET",
        token: String = "",
        body: JSONObject? = null,
        timeoutMs: Int = 3500,
    ): Pair<Int, String> {
        if (urlStr.isBlank() || (!urlStr.startsWith("http://") && !urlStr.startsWith("https://"))) {
            return -1 to ""
        }
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs + 1500
            setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } catch (_: Exception) {
            -1 to ""
        } finally {
            conn.disconnect()
        }
    }

    // ==================== WARP PEER :18433 HTTP/MCP ENDPOINTS ====================

    private fun peerApiBase(peer: WarpPeer): String {
        val h = peer.host.trim()
        if (h.isEmpty()) return ""
        return if (h.startsWith("http://") || h.startsWith("https://")) h.trimEnd('/')
        else "http://$h:${peer.apiPort}"
    }

    suspend fun probePeer(ctx: Context, peer: WarpPeer): WarpPeerStatus = withContext(Dispatchers.IO) {
        val settings = WarpPrefs.read(ctx)
        coroutineScope {
            val rttDef = async { WkmUdpClient.pingPeer(peer) }
            val apiDef = async {
                val base = peerApiBase(peer)
                if (base.isEmpty()) -1 to ""
                else httpJson("$base/status", "GET", settings.warpToken, timeoutMs = 2200)
            }
            val rtt = rttDef.await()
            val (code, text) = apiDef.await()
            val j = runCatching { JSONObject(text) }.getOrNull()
            if (code == 200 && j != null) {
                WarpPeerStatus(
                    online = true,
                    udpRttMs = rtt,
                    displaysAsleep = j.optBoolean("displays_asleep", false),
                    nits = j.optInt("nits", 250),
                    muted = j.optBoolean("audio_muted", false),
                    detail = j.optString("version", "WARP :${peer.apiPort}"),
                )
            } else {
                WarpPeerStatus(
                    online = rtt > 0,
                    udpRttMs = rtt,
                    detail = if (rtt > 0) "UDP :${peer.udpPort} reachable" else "Offline",
                )
            }
        }
    }

    suspend fun setPeerDisplayOffAndMute(ctx: Context, enable: Boolean): String = withContext(Dispatchers.IO) {
        val settings = WarpPrefs.read(ctx)
        WarpPrefs.setSleepActive(ctx, enable)
        var okCount = 0
        for (peer in settings.peers) {
            val base = peerApiBase(peer)
            if (base.isEmpty()) continue
            val endpoint = if (enable) "/displays/sleep" else "/displays/wake"
            val payload = JSONObject()
                .put("sleep", enable)
                .put("mute", enable)
            val (code, _) = httpJson("$base$endpoint", "POST", settings.warpToken, payload)
            if (code in 200..299) okCount++
        }
        val sonosOk = if (settings.sonosIp.isNotBlank()) setSonosMute(settings.sonosIp, enable) else false
        buildList {
            add(if (enable) "Display Off & Mute" else "Awake & Unmuted")
            if (okCount > 0) add("$okCount/${settings.peers.size} peers")
            if (sonosOk) add(if (enable) "Beam muted" else "Beam live")
        }.joinToString(" · ")
    }

    suspend fun setDisplayNits(ctx: Context, nits: Int, presetName: String = ""): String = withContext(Dispatchers.IO) {
        val settings = WarpPrefs.read(ctx)
        val clamped = nits.coerceIn(40, 600)
        val targets = settings.peers
        if (targets.isEmpty()) return@withContext "Add a WARP peer in Settings first"
        var okCount = 0
        val payload = JSONObject()
            .put("nits", clamped)
            .put("preset", presetName.ifBlank { "${clamped}nits" })
        for (peer in targets) {
            val base = peerApiBase(peer)
            if (base.isEmpty()) continue
            val (code, _) = httpJson("$base/displays/nits", "POST", settings.warpToken, payload)
            if (code in 200..299) okCount++
        }
        if (okCount > 0) "Set $clamped nits ($okCount/${targets.size} peers)"
        else "No WARP :18433 peer responded"
    }

    // ==================== SONOS BEAM GEN 2 LOCAL UPNP (:1400) ====================

    private fun sonosSoap(ip: String, action: String, bodyXml: String): String? {
        if (ip.isBlank()) return null
        val urlStr = "http://$ip:1400/MediaRenderer/RenderingControl/Control"
        val envelope = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$SONOS_SERVICE_URN">$bodyXml</u:$action>
  </s:Body>
</s:Envelope>"""
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 1400
            readTimeout = 2000
            doOutput = true
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"$SONOS_SERVICE_URN#$action\"")
        }
        return try {
            conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun extractXmlTag(xml: String?, tag: String): String? {
        if (xml == null) return null
        return Regex("<$tag>([^<]+)</$tag>").find(xml)?.groupValues?.getOrNull(1)?.trim()
    }

    suspend fun fetchSonosStatus(ip: String): SonosStatus = withContext(Dispatchers.IO) {
        if (ip.isBlank()) return@withContext SonosStatus(online = false, ip = "")
        val volXml = sonosSoap(ip, "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>")
            ?: return@withContext SonosStatus(online = false, ip = ip)
        val vol = extractXmlTag(volXml, "CurrentVolume")?.toIntOrNull()?.coerceIn(0, 100) ?: 25
        val muteXml = sonosSoap(ip, "GetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel>")
        val muted = extractXmlTag(muteXml, "CurrentMute") == "1"
        val nightXml = sonosSoap(ip, "GetEQ", "<InstanceID>0</InstanceID><EQType>NightMode</EQType>")
        val night = extractXmlTag(nightXml, "CurrentValue") == "1"
        val speechXml = sonosSoap(ip, "GetEQ", "<InstanceID>0</InstanceID><EQType>DialogLevel</EQType>")
        val speech = extractXmlTag(speechXml, "CurrentValue") == "1"
        SonosStatus(true, vol, muted, night, speech, ip)
    }

    suspend fun setSonosVolume(ip: String, volume: Int): Boolean = withContext(Dispatchers.IO) {
        val v = volume.coerceIn(0, 100)
        sonosSoap(ip, "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$v</DesiredVolume>") != null
    }

    suspend fun setSonosMute(ip: String, muted: Boolean): Boolean = withContext(Dispatchers.IO) {
        val v = if (muted) 1 else 0
        sonosSoap(ip, "SetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>$v</DesiredMute>") != null
    }

    suspend fun setSonosEq(ip: String, eqType: String, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val v = if (enabled) 1 else 0
        sonosSoap(ip, "SetEQ", "<InstanceID>0</InstanceID><EQType>$eqType</EQType><DesiredValue>$v</DesiredValue>") != null
    }

    fun launchBeamPixel(ctx: Context): String {
        val intent = ctx.packageManager.getLaunchIntentForPackage("us.thisness.beampixel")
        return if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(intent) }
            "Launched BeamPixel (BLNK :18422)"
        } else {
            "Install BeamPixel APK (us.thisness.beampixel) to stream BLNK :18422 audio"
        }
    }

    // ==================== HOME ASSISTANT ROOM LIGHTS, PLUGS & SCENES ====================

    suspend fun fetchRoomSnapshot(ctx: Context): RoomSnapshot = withContext(Dispatchers.IO) {
        val s = WarpPrefs.read(ctx)
        if (s.haUrl.isBlank() || s.haToken.isBlank()) {
            return@withContext RoomSnapshot(online = false, error = "Configure Home Assistant URL & token in Settings")
        }
        val (code, text) = httpJson("${s.haUrl}/api/states", "GET", s.haToken, timeoutMs = 3500)
        if (code != 200) {
            return@withContext RoomSnapshot(online = false, error = "Home Assistant unreachable (HTTP $code)")
        }
        val arr = runCatching { JSONArray(text) }.getOrNull()
            ?: return@withContext RoomSnapshot(online = false, error = "Invalid Home Assistant JSON")

        val lights = mutableListOf<RoomLightItem>()
        val plugs = mutableListOf<RoomPlugItem>()
        val powerByStem = mutableMapOf<String, Double>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val eid = o.optString("entity_id")
            if (eid.startsWith("sensor.")) {
                val attrs = o.optJSONObject("attributes")
                val unit = attrs?.optString("unit_of_measurement", "").orEmpty()
                if (unit.equals("W", ignoreCase = true)) {
                    val w = o.optString("state").toDoubleOrNull()
                    if (w != null) {
                        val stem = eid.removePrefix("sensor.").replace("_power", "").replace("_watts", "")
                        powerByStem[stem] = w
                    }
                }
            }
        }

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val eid = o.optString("entity_id")
            val state = o.optString("state")
            val attrs = o.optJSONObject("attributes")
            val name = attrs?.optString("friendly_name", eid)?.ifBlank { eid } ?: eid
            when {
                eid.startsWith("light.") -> {
                    val br = attrs?.optInt("brightness", if (state == "on") 255 else 0) ?: 0
                    val pct = ((br / 255.0) * 100.0).toInt().coerceIn(0, 100)
                    val kelvin = attrs?.optInt("color_temp_kelvin", 2800)?.takeIf { it > 0 } ?: 2800
                    lights.add(RoomLightItem(eid, name, state == "on", pct, kelvin))
                }
                eid.startsWith("switch.") && !eid.contains("led") -> {
                    val stem = eid.removePrefix("switch.")
                    val watts = powerByStem[stem]
                        ?: powerByStem.entries.firstOrNull { stem.contains(it.key) || it.key.contains(stem) }?.value
                    plugs.add(RoomPlugItem(eid, name, state == "on", watts))
                }
            }
        }
        val totalW = plugs.mapNotNull { it.watts }.sum()
        RoomSnapshot(
            online = true,
            lights = lights.sortedBy { it.name },
            plugs = plugs.sortedBy { it.name },
            totalWatts = totalW,
        )
    }

    suspend fun callHaService(
        ctx: Context,
        domain: String,
        service: String,
        payload: JSONObject,
    ): Boolean = withContext(Dispatchers.IO) {
        val s = WarpPrefs.read(ctx)
        if (s.haUrl.isBlank() || s.haToken.isBlank()) return@withContext false
        val (code, _) = httpJson("${s.haUrl}/api/services/$domain/$service", "POST", s.haToken, payload)
        code in 200..299
    }

    suspend fun setAllLights(
        ctx: Context,
        on: Boolean,
        brightnessPct: Int? = null,
        kelvin: Int? = null,
        rgb: IntArray? = null,
    ): String {
        val payload = JSONObject().put("entity_id", "all")
        if (on) {
            if (brightnessPct != null) payload.put("brightness_pct", brightnessPct.coerceIn(1, 100))
            if (rgb != null && rgb.size == 3) {
                payload.put("rgb_color", JSONArray().put(rgb[0]).put(rgb[1]).put(rgb[2]))
            } else if (kelvin != null) {
                payload.put("color_temp_kelvin", kelvin.coerceIn(2000, 6500))
            }
            val ok = callHaService(ctx, "light", "turn_on", payload)
            return if (ok) "Lights updated" else "Home Assistant light update failed"
        } else {
            val ok = callHaService(ctx, "light", "turn_off", payload)
            return if (ok) "Lights off" else "Home Assistant light off failed"
        }
    }

    suspend fun toggleLight(ctx: Context, entityId: String, turnOn: Boolean): Boolean =
        callHaService(ctx, "light", if (turnOn) "turn_on" else "turn_off", JSONObject().put("entity_id", entityId))

    suspend fun togglePlug(ctx: Context, entityId: String, turnOn: Boolean): Pair<Boolean, String> {
        val s = WarpPrefs.read(ctx)
        if (!turnOn && entityId in s.safetyLockedPlugs) {
            return false to "Safety Lock active for $entityId"
        }
        val ok = callHaService(ctx, "switch", if (turnOn) "turn_on" else "turn_off", JSONObject().put("entity_id", entityId))
        return ok to if (ok) (if (turnOn) "Plug ON" else "Plug OFF") else "Plug toggle failed"
    }

    suspend fun runRoomScene(ctx: Context, scene: String): String = withContext(Dispatchers.IO) {
        val s = WarpPrefs.read(ctx)
        when (scene.lowercase()) {
            "focus" -> {
                coroutineScope {
                    val l = async { setAllLights(ctx, on = true, brightnessPct = 95, kelvin = 4800) }
                    val d = async { setDisplayNits(ctx, 250, "desk") }
                    val sn = async { if (s.sonosIp.isNotBlank()) setSonosEq(s.sonosIp, "NightMode", false) else false }
                    l.await(); d.await(); sn.await()
                }
                "Focus · 4800K Lights + Desk 250 nits"
            }
            "cinema" -> {
                coroutineScope {
                    val l = async { setAllLights(ctx, on = true, brightnessPct = 14, rgb = intArrayOf(255, 110, 24)) }
                    val d = async { setDisplayNits(ctx, 180, "cinema") }
                    val sn = async { if (s.sonosIp.isNotBlank()) setSonosEq(s.sonosIp, "DialogLevel", true) else false }
                    l.await(); d.await(); sn.await()
                }
                "Cinema · Ember 14% + Speech Enhance"
            }
            "sleep" -> {
                coroutineScope {
                    val l = async { setAllLights(ctx, on = false) }
                    val d = async { setPeerDisplayOffAndMute(ctx, true) }
                    l.await(); d.await()
                }
                "Sleep · Lights off + Displays off & muted"
            }
            else -> "Unknown scene: $scene"
        }
    }
}
