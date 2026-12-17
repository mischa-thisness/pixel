package us.thisness.sovereigndeck.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import us.thisness.sovereigndeck.R
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class PingHop(
    val reachable: Boolean = false,
    val ip: String = "",
    val avgMs: Double = -1.0,
    val jitterMs: Double = 0.0,
    val lossPct: Double = 100.0,
)

data class WanSnapshot(
    val online: Boolean = false,
    val wanIp: String = "",
    val publicIp: String = "",
    val linkSpeedMbps: Int = 0,
    val rxMbps: Double = 0.0,
    val txMbps: Double = 0.0,
    val rxGb: Double = 0.0,
    val txGb: Double = 0.0,
    val flows: Int = 0,
    val flowsMax: Int = 131072,
    val eero: PingHop = PingHop(),
    val modem: PingHop = PingHop(),
    val isp: PingHop = PingHop(),
)

data class PveGuest(
    val vmid: Int,
    val name: String,
    val type: String,
    val status: String,
    val cpuPct: Double,
    val memMb: Double,
    val maxMemMb: Double,
    val uptimeS: Long,
    val restartable: Boolean,
)

data class VzdumpBackup(
    val file: String = "",
    val vmid: Int = 0,
    val sizeMb: Double = 0.0,
    val mtimeUtc: String = "",
    val ageHours: Double = 0.0,
)

data class MzimaBrainSnapshot(
    val online: Boolean = false,
    val ip: String = "",
    val watchdogPassed: Int = 0,
    val watchdogTotal: Int = 0,
    val watchdogFailing: List<String> = emptyList(),
    val watchdogAgeMin: Double = -1.0,
    val syncOk: Boolean = true,
    val syncAgeMin: Double = -1.0,
    val resticCount: Int = 0,
    val resticLatestId: String = "",
    val resticAgeHours: Double = -1.0,
)

data class PveSnapshot(
    val online: Boolean = false,
    val ip: String = "",
    val uptimeS: Long = 0L,
    val cpuPct: Double = 0.0,
    val cpuTempC: Double = 0.0,
    val peakNicTempC: Double = 0.0,
    val memUsedGb: Double = 0.0,
    val memTotalGb: Double = 0.0,
    val memPct: Double = 0.0,
    val ssdHealth: String = "UNKNOWN",
    val ssdModel: String = "",
    val ssdTempC: Int = 0,
    val ssdWearPctRemaining: Int = -1,
    val ssdTbwTb: Double = 0.0,
    val mediaOnline: Boolean = false,
    val mediaExitNode: String = "",
    val guests: List<PveGuest> = emptyList(),
    val vzdumpBackups: List<VzdumpBackup> = emptyList(),
    val mzima: MzimaBrainSnapshot = MzimaBrainSnapshot(),
)

data class ZimaSnapshot(
    val online: Boolean = false,
    val ip: String = "",
    val uptimeS: Long = 0L,
    val flows: Int = 0,
    val flowsMax: Int = 131072,
    val tailscaleOnline: Boolean = false,
    val tailscaleIp: String = "",
)

data class AdGuardSnapshot(
    val online: Boolean = false,
    val protectionEnabled: Boolean = true,
    val disabledDurationS: Int = 0,
    val queries24h: Int = 0,
    val blocked24h: Int = 0,
    val blockPct: Double = 0.0,
    val avgLatencyMs: Double = 0.0,
)

data class PixelWifiLink(
    val band: String = "",
    val channel: Int = 0,
    val txRate: String = "",
    val rxRate: String = "",
    val rssiDbm: Int = -100,
    val mode: String = "",
    val mlo: Boolean = false,
)

data class SlateSnapshot(
    val online: Boolean = false,
    val ip: String = "",
    val uptimeS: Long = 0L,
    val mode: String = "ap",
    val firmware: String = "",
    val peakTempC: Double = 0.0,
    val fanCur: Int = 0,
    val fanMax: Int = 255,
    val overlayPct: Double = 0.0,
    val stations5g: Int = 0,
    val stations2g: Int = 0,
    val stationsIot: Int = 0,
    val stationsTotal: Int = 0,
    val pixelLink: PixelWifiLink? = null,
)

data class NanoSnapshot(
    val online: Boolean = false,
    val ip: String = "",
    val uptimeS: Long = 0L,
    val socTempC: Double = 0.0,
    val memUsedMb: Int = 0,
    val memTotalMb: Int = 0,
    val hdmiWidth: Int = 0,
    val hdmiHeight: Int = 0,
    val hdmiFps: Int = 0,
    val hidState: String = "",
)

data class WorkstationLanInfo(
    val lanReachable: Boolean = false,
    val supportsS5Wol: Boolean = false,
    val wolNote: String = "",
)

data class StackAlert(
    val severity: String,
    val node: String,
    val title: String,
    val detail: String,
)

data class HomelabStackSnapshot(
    val configured: Boolean = false,
    val online: Boolean = false,
    val generatedAt: String = "",
    val collectMs: Int = 0,
    val nodesOnline: Int = 0,
    val nodesTotal: Int = 4,
    val securityScore: Int = 0,
    val performanceScore: Int = 0,
    val reliabilityScore: Int = 0,
    val wan: WanSnapshot = WanSnapshot(),
    val pve: PveSnapshot = PveSnapshot(),
    val zima: ZimaSnapshot = ZimaSnapshot(),
    val adguard: AdGuardSnapshot = AdGuardSnapshot(),
    val slate: SlateSnapshot = SlateSnapshot(),
    val nano: NanoSnapshot = NanoSnapshot(),
    val workstations: Map<String, WorkstationLanInfo> = emptyMap(),
    val alerts: List<StackAlert> = emptyList(),
    val error: String = "",
    val lastSyncMs: Long = 0L,
)

data class WanTestResult(
    val ok: Boolean,
    val testedAt: String = "",
    val publicIp: String = "",
    val eero: PingHop = PingHop(),
    val modem: PingHop = PingHop(),
    val cloudflare: PingHop = PingHop(),
    val quad9: PingHop = PingHop(),
    val downloadMbps: Double = 0.0,
    val downloadMb: Double = 0.0,
    val downloadMs: Int = 0,
    val error: String = "",
)

object HomelabApiClient {
    const val DEFAULT_BASE_URL = ""
    private const val PREFS = "homelab_stack_api"
    private const val TOKEN_FILE = "homelab_api_token"
    private const val CACHE_KEY = "last_stack_json"
    private const val SYNC_TS_KEY = "last_stack_sync_ms"
    private const val LAST_ALERT_SIG_KEY = "last_critical_alert_sig"

    @JvmStatic
    fun getBaseUrl(context: Context): String {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("base_url", DEFAULT_BASE_URL)?.trim().orEmpty()
        return (if (raw.isBlank()) DEFAULT_BASE_URL else raw).trimEnd('/')
    }

    @JvmStatic
    fun getToken(context: Context): String {
        val f = File(context.filesDir, TOKEN_FILE)
        if (f.exists()) {
            val t = runCatching { f.readText().trim() }.getOrDefault("")
            if (t.isNotEmpty()) return t
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("token", "")?.trim().orEmpty()
    }

    @JvmStatic
    fun saveConfig(context: Context, url: String?, token: String?) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (!url.isNullOrBlank()) {
            sp.putString("base_url", url.trim().trimEnd('/'))
        }
        if (!token.isNullOrBlank()) {
            val clean = token.trim()
            val f = File(context.filesDir, TOKEN_FILE)
            runCatching {
                f.writeText(clean)
                f.setReadable(false, false)
                f.setReadable(true, true)
                f.setWritable(false, false)
                f.setWritable(true, true)
            }
            sp.putString("token", clean)
        }
        sp.apply()
    }

    fun readCached(context: Context): HomelabStackSnapshot {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hasToken = getToken(context).isNotEmpty()
        val raw = sp.getString(CACHE_KEY, "") ?: ""
        val ts = sp.getLong(SYNC_TS_KEY, 0L)
        if (raw.isBlank()) {
            return HomelabStackSnapshot(
                configured = hasToken,
                online = false,
                error = if (hasToken) "Tap Refresh to sync ZimaBoard" else "ZimaBoard API token not provisioned",
                lastSyncMs = ts,
            )
        }
        return runCatching { parseSnapshot(JSONObject(raw), hasToken, ts) }.getOrElse {
            HomelabStackSnapshot(configured = hasToken, online = false, error = "Cached data unreadable", lastSyncMs = ts)
        }
    }

    private fun request(
        context: Context,
        method: String,
        path: String,
        body: JSONObject? = null,
        connectTimeoutMs: Int = 3500,
        readTimeoutMs: Int = 12000,
    ): Pair<Int, JSONObject?> {
        val token = getToken(context)
        if (token.isEmpty()) return 401 to null
        val url = "${getBaseUrl(context)}$path"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            code to runCatching { JSONObject(text) }.getOrNull()
        } catch (_: Throwable) {
            0 to null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchStatus(context: Context, force: Boolean = false): HomelabStackSnapshot =
        withContext(Dispatchers.IO) {
            val hasToken = getToken(context).isNotEmpty()
            if (!hasToken) {
                return@withContext HomelabStackSnapshot(
                    configured = false,
                    online = false,
                    error = "ZimaBoard API token not configured",
                )
            }
            val path = if (force) "/v1/status?force=1" else "/v1/status"
            val (code, json) = request(context, "GET", path, readTimeoutMs = 15000)
            if (code == 200 && json != null && json.optBoolean("ok", false)) {
                val now = System.currentTimeMillis()
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(CACHE_KEY, json.toString())
                    .putLong(SYNC_TS_KEY, now)
                    .apply()
                val snap = parseSnapshot(json, true, now)
                maybeNotifyCriticalAlerts(context, snap.alerts)
                snap
            } else {
                val cached = readCached(context)
                val err = when (code) {
                    0 -> "Homelab API unreachable"
                    401, 403 -> "ZimaBoard API auth failed (HTTP $code)"
                    else -> json?.optString("error")?.takeIf { it.isNotBlank() } ?: "ZimaBoard error (HTTP $code)"
                }
                cached.copy(configured = true, online = false, error = err)
            }
        }

    suspend fun setAdGuardProtection(
        context: Context,
        enabled: Boolean,
        durationMinutes: Int = 0,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("enabled", enabled)
        if (!enabled && durationMinutes > 0) {
            payload.put("duration_minutes", durationMinutes)
        }
        val (code, json) = request(context, "POST", "/v1/adguard/protection", payload, readTimeoutMs = 10000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val msg = when {
            ok && enabled -> "AdGuard DNS protection resumed"
            ok && durationMinutes > 0 -> "AdGuard paused for ${durationMinutes}m"
            ok -> "AdGuard protection paused"
            else -> json?.optString("error")?.takeIf { it.isNotBlank() } ?: "AdGuard update failed ($code)"
        }
        ok to msg
    }

    suspend fun runWanTest(context: Context): WanTestResult = withContext(Dispatchers.IO) {
        val (code, json) = request(context, "POST", "/v1/wan/test", JSONObject(), readTimeoutMs = 25000)
        if (code == 200 && json != null && json.optBoolean("ok", false)) {
            WanTestResult(
                ok = true,
                testedAt = json.optString("tested_at", ""),
                publicIp = json.optString("public_ip", ""),
                eero = parsePing(json.optJSONObject("eero")),
                modem = parsePing(json.optJSONObject("modem")),
                cloudflare = parsePing(json.optJSONObject("isp_cloudflare")),
                quad9 = parsePing(json.optJSONObject("isp_quad9")),
                downloadMbps = json.optDouble("download_mbps", 0.0),
                downloadMb = json.optDouble("download_mb", 0.0),
                downloadMs = json.optInt("download_ms", 0),
            )
        } else {
            WanTestResult(
                ok = false,
                error = json?.optString("error")?.takeIf { it.isNotBlank() } ?: "WAN test failed (HTTP $code)",
            )
        }
    }

    suspend fun sendWakeOnLan(context: Context, target: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val norm = MeshStateStore.resolvePeerWireName(context, target)
        val (code, json) = request(
            context,
            "POST",
            "/v1/wol",
            JSONObject().put("target", norm),
            readTimeoutMs = 8000,
        )
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val msg = if (ok) {
            val l2 = json.optInt("sent_l2", 0)
            val udp = json.optInt("sent_udp", 0)
            "WoL magic packets sent to $norm (L2:$l2 + UDP:$udp)"
        } else {
            json?.optString("error")?.takeIf { it.isNotBlank() } ?: "Wake-on-LAN failed (HTTP $code)"
        }
        MeshStateStore.update(context) { putString("last_action_status", msg) }
        ok to msg
    }

    suspend fun restartGuest(context: Context, vmid: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("vmid", vmid).put("confirm", true)
        val (code, json) = request(context, "POST", "/v1/guest/restart", payload, readTimeoutMs = 20000)
        val ok = code == 200 && (json?.optBoolean("ok", false) == true)
        val detail = json?.optString("detail")?.takeIf { it.isNotBlank() }
            ?: json?.optString("error")?.takeIf { it.isNotBlank() }
            ?: if (ok) "Reboot sent to VM $vmid" else "Restart failed (HTTP $code)"
        ok to detail
    }

    private fun parsePing(o: JSONObject?): PingHop {
        if (o == null) return PingHop()
        return PingHop(
            reachable = o.optBoolean("reachable", false),
            ip = o.optString("ip", o.optString("target", "")),
            avgMs = o.optDouble("avg_ms", -1.0),
            jitterMs = o.optDouble("jitter_ms", 0.0),
            lossPct = o.optDouble("loss_pct", 100.0),
        )
    }

    private fun parseSnapshot(j: JSONObject, configured: Boolean, syncMs: Long): HomelabStackSnapshot {
        val sum = j.optJSONObject("summary") ?: JSONObject()
        val wanJ = j.optJSONObject("wan") ?: JSONObject()
        val pveJ = j.optJSONObject("pve") ?: JSONObject()
        val ssdJ = pveJ.optJSONObject("ssd") ?: JSONObject()
        val mediaJ = pveJ.optJSONObject("media") ?: JSONObject()
        val zimaJ = j.optJSONObject("zima") ?: JSONObject()
        val aghJ = j.optJSONObject("adguard") ?: JSONObject()
        val slateJ = j.optJSONObject("slate") ?: JSONObject()
        val pixJ = slateJ.optJSONObject("pixel_link")
        val nanoJ = j.optJSONObject("nano") ?: JSONObject()

        val guestsArr = pveJ.optJSONArray("guests") ?: JSONArray()
        val guests = buildList {
            for (i in 0 until guestsArr.length()) {
                val g = guestsArr.optJSONObject(i) ?: continue
                add(
                    PveGuest(
                        vmid = g.optInt("vmid", 0),
                        name = g.optString("name", ""),
                        type = g.optString("type", "qemu"),
                        status = g.optString("status", "unknown"),
                        cpuPct = g.optDouble("cpu_pct", 0.0),
                        memMb = g.optDouble("mem_mb", 0.0),
                        maxMemMb = g.optDouble("maxmem_mb", 0.0),
                        uptimeS = g.optLong("uptime_s", 0L),
                        restartable = g.optBoolean("restartable", false),
                    ),
                )
            }
        }

        val vzdArr = pveJ.optJSONArray("vzdump_backups") ?: JSONArray()
        val vzdList = buildList {
            for (i in 0 until vzdArr.length()) {
                val b = vzdArr.optJSONObject(i) ?: continue
                add(
                    VzdumpBackup(
                        file = b.optString("file", ""),
                        vmid = b.optInt("vmid", 0),
                        sizeMb = b.optDouble("size_mb", 0.0),
                        mtimeUtc = b.optString("mtime_utc", ""),
                        ageHours = b.optDouble("age_hours", 0.0),
                    ),
                )
            }
        }
        val mzbJ = pveJ.optJSONObject("mzima") ?: JSONObject()
        val failArr = mzbJ.optJSONArray("watchdog_failing") ?: JSONArray()
        val failList = buildList {
            for (i in 0 until failArr.length()) {
                val s = failArr.optString(i, "")
                if (s.isNotBlank()) add(s)
            }
        }
        val mzimaBrain = MzimaBrainSnapshot(
            online = mzbJ.optBoolean("online", false),
            ip = mzbJ.optString("ip", ""),
            watchdogPassed = mzbJ.optInt("watchdog_passed", 0),
            watchdogTotal = mzbJ.optInt("watchdog_total", 0),
            watchdogFailing = failList,
            watchdogAgeMin = mzbJ.optDouble("watchdog_age_min", -1.0),
            syncOk = mzbJ.optBoolean("sync_ok", true),
            syncAgeMin = mzbJ.optDouble("sync_age_min", -1.0),
            resticCount = mzbJ.optInt("restic_count", 0),
            resticLatestId = mzbJ.optString("restic_latest_id", ""),
            resticAgeHours = mzbJ.optDouble("restic_age_hours", -1.0),
        )

        val wsMap = mutableMapOf<String, WorkstationLanInfo>()
        val wsJ = j.optJSONObject("workstations")
        if (wsJ != null) {
            val keys = wsJ.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val w = wsJ.optJSONObject(k) ?: continue
                wsMap[k] = WorkstationLanInfo(
                    lanReachable = w.optBoolean("lan_reachable", false),
                    supportsS5Wol = w.optBoolean("supports_s5_wol", false),
                    wolNote = w.optString("wol_note", ""),
                )
            }
        }

        val alertsArr = j.optJSONArray("alerts") ?: JSONArray()
        val alerts = buildList {
            for (i in 0 until alertsArr.length()) {
                val a = alertsArr.optJSONObject(i) ?: continue
                add(
                    StackAlert(
                        severity = a.optString("severity", "info"),
                        node = a.optString("node", ""),
                        title = a.optString("title", ""),
                        detail = a.optString("detail", ""),
                    ),
                )
            }
        }

        return HomelabStackSnapshot(
            configured = configured,
            online = true,
            generatedAt = j.optString("generated_at", ""),
            collectMs = j.optInt("collect_ms", 0),
            nodesOnline = sum.optInt("nodes_online", 0),
            nodesTotal = sum.optInt("nodes_total", 4),
            securityScore = sum.optInt("security_score", 0),
            performanceScore = sum.optInt("performance_score", 0),
            reliabilityScore = sum.optInt("reliability_score", 0),
            wan = WanSnapshot(
                online = wanJ.optBoolean("online", false),
                wanIp = wanJ.optString("wan_ip", ""),
                publicIp = wanJ.optString("public_ip", ""),
                linkSpeedMbps = wanJ.optInt("link_speed_mbps", 0),
                rxMbps = wanJ.optDouble("rx_mbps", 0.0),
                txMbps = wanJ.optDouble("tx_mbps", 0.0),
                rxGb = wanJ.optDouble("rx_gb", 0.0),
                txGb = wanJ.optDouble("tx_gb", 0.0),
                flows = wanJ.optInt("flows", 0),
                flowsMax = wanJ.optInt("flows_max", 131072),
                eero = parsePing(wanJ.optJSONObject("eero")),
                modem = parsePing(wanJ.optJSONObject("modem")),
                isp = parsePing(wanJ.optJSONObject("isp")),
            ),
            pve = PveSnapshot(
                online = pveJ.optBoolean("online", false),
                ip = pveJ.optString("ip", ""),
                uptimeS = pveJ.optLong("uptime_s", 0L),
                cpuPct = pveJ.optDouble("cpu_pct", 0.0),
                cpuTempC = pveJ.optDouble("cpu_temp_c", 0.0),
                peakNicTempC = pveJ.optDouble("peak_nic_temp_c", 0.0),
                memUsedGb = pveJ.optDouble("mem_used_gb", 0.0),
                memTotalGb = pveJ.optDouble("mem_total_gb", 0.0),
                memPct = pveJ.optDouble("mem_pct", 0.0),
                ssdHealth = ssdJ.optString("health", "UNKNOWN"),
                ssdModel = ssdJ.optString("model", ""),
                ssdTempC = ssdJ.optInt("temp_c", 0),
                ssdWearPctRemaining = ssdJ.optInt("wear_pct_remaining", -1),
                ssdTbwTb = ssdJ.optDouble("tbw_tb", 0.0),
                mediaOnline = mediaJ.optBoolean("online", false),
                mediaExitNode = mediaJ.optString("exit_node", ""),
                guests = guests,
                vzdumpBackups = vzdList,
                mzima = mzimaBrain,
            ),
            zima = ZimaSnapshot(
                online = zimaJ.optBoolean("online", false),
                ip = zimaJ.optString("ip", ""),
                uptimeS = zimaJ.optLong("uptime_s", 0L),
                flows = zimaJ.optInt("flows", 0),
                flowsMax = zimaJ.optInt("flows_max", 131072),
                tailscaleOnline = zimaJ.optBoolean("tailscale_online", false),
                tailscaleIp = zimaJ.optString("tailscale_ip", ""),
            ),
            adguard = AdGuardSnapshot(
                online = aghJ.optBoolean("online", false),
                protectionEnabled = aghJ.optBoolean("protection_enabled", true),
                disabledDurationS = aghJ.optInt("protection_disabled_duration_s", 0),
                queries24h = aghJ.optInt("queries_24h", 0),
                blocked24h = aghJ.optInt("blocked_24h", 0),
                blockPct = aghJ.optDouble("block_pct", 0.0),
                avgLatencyMs = aghJ.optDouble("avg_latency_ms", 0.0),
            ),
            slate = SlateSnapshot(
                online = slateJ.optBoolean("online", false),
                ip = slateJ.optString("ip", ""),
                uptimeS = slateJ.optLong("uptime_s", 0L),
                mode = slateJ.optString("mode", "ap"),
                firmware = slateJ.optString("firmware", ""),
                peakTempC = slateJ.optDouble("peak_temp_c", 0.0),
                fanCur = slateJ.optInt("fan_cur", 0),
                fanMax = slateJ.optInt("fan_max", 255),
                overlayPct = slateJ.optDouble("overlay_pct", 0.0),
                stations5g = slateJ.optInt("stations_5g", 0),
                stations2g = slateJ.optInt("stations_2g", 0),
                stationsIot = slateJ.optInt("stations_iot", 0),
                stationsTotal = slateJ.optInt("stations_total", 0),
                pixelLink = pixJ?.let {
                    PixelWifiLink(
                        band = it.optString("band", ""),
                        channel = it.optInt("channel", 0),
                        txRate = it.optString("tx_rate", ""),
                        rxRate = it.optString("rx_rate", ""),
                        rssiDbm = it.optInt("rssi_dbm", -100),
                        mode = it.optString("mode", ""),
                        mlo = it.optBoolean("mlo", false),
                    )
                },
            ),
            nano = NanoSnapshot(
                online = nanoJ.optBoolean("online", false),
                ip = nanoJ.optString("ip", ""),
                uptimeS = nanoJ.optLong("uptime_s", 0L),
                socTempC = nanoJ.optDouble("soc_temp_c", 0.0),
                memUsedMb = nanoJ.optInt("mem_used_mb", 0),
                memTotalMb = nanoJ.optInt("mem_total_mb", 0),
                hdmiWidth = nanoJ.optInt("hdmi_width", 0),
                hdmiHeight = nanoJ.optInt("hdmi_height", 0),
                hdmiFps = nanoJ.optInt("hdmi_fps", 0),
                hidState = nanoJ.optString("hid_state", ""),
            ),
            workstations = wsMap,
            alerts = alerts,
            lastSyncMs = syncMs,
        )
    }

    private fun maybeNotifyCriticalAlerts(context: Context, alerts: List<StackAlert>) {
        val critical = alerts.filter { it.severity == "critical" }
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (critical.isEmpty()) {
            sp.edit().remove(LAST_ALERT_SIG_KEY).apply()
            return
        }
        val sig = critical.joinToString("|") { "${it.node}:${it.title}" }
        if (sig == sp.getString(LAST_ALERT_SIG_KEY, "")) return
        sp.edit().putString(LAST_ALERT_SIG_KEY, sig).apply()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val chId = "homelab_alerts"
        if (nm.getNotificationChannel(chId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(chId, "Homelab Stack Alerts", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val first = critical.first()
        val body = critical.joinToString("\n") { "${it.title}: ${it.detail}" }
        val n = NotificationCompat.Builder(context, chId)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle("Homelab Alert · ${first.title}")
            .setContentText(first.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(1048, n) }
    }
}
