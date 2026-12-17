package us.thisness.sovereigndeck.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class RoomLightItem(
    val entityId: String,
    val friendlyName: String,
    val isOn: Boolean,
    val isAvailable: Boolean,
    val brightnessPct: Int,
    val kelvin: Int,
    val colorMode: String,
    val rgbColor: List<Int>? = null,
    val minKelvin: Int = 2800,
    val maxKelvin: Int = 6600,
    val effect: String = "None",
    val effectList: List<String> = emptyList(),
    val supportsRgb: Boolean = true,
    val defaultFadeEntityId: String? = null,
    val defaultFadeMs: Int = 250,
    val powerOnStateEntityId: String? = null,
    val powerOnState: String = "",
    val powerOnStateOptions: List<String> = emptyList(),
    val effectEntityId: String? = null,
) {
    val shortName: String
        get() = friendlyName
            .replace("Bedroom Overhead ", "Overhead ", ignoreCase = true)
            .replace(" Light", "", ignoreCase = true)
            .trim()
}

data class RoomLightGroup(
    val entityId: String,
    val friendlyName: String,
    val isOn: Boolean,
    val isAvailable: Boolean,
    val brightnessPct: Int,
    val kelvin: Int,
    val colorMode: String,
    val rgbColor: List<Int>? = null,
    val members: List<String> = emptyList(),
)

data class RoomPlugItem(
    val entityId: String,
    val slug: String,
    val friendlyName: String,
    val isOn: Boolean,
    val isAvailable: Boolean,
    val powerWatts: Double,
    val currentAmps: Double,
    val voltageVolts: Double,
    val dailyEnergyKwh: Double,
    val deviceInUse: Boolean,
    val powerSensorEntityId: String?,
    val blueLedEntityId: String?,
    val blueLedBrightness: Int,
    val powerFactor: Double = 0.0,
    val bootStateEntityId: String? = null,
    val bootState: String = "",
    val bootStateOptions: List<String> = emptyList(),
    val buttonConfigEntityId: String? = null,
    val buttonConfig: String = "",
    val buttonConfigOptions: List<String> = emptyList(),
    val blueLedConfigEntityId: String? = null,
    val blueLedConfig: String = "",
    val blueLedConfigOptions: List<String> = emptyList(),
    val redLedEntityId: String? = null,
    val redLedBrightness: Int = 75,
    val redLedConfigEntityId: String? = null,
    val redLedConfig: String = "",
    val redLedConfigOptions: List<String> = emptyList(),
) {
    val shortName: String
        get() = friendlyName
            .replace("Kauf ", "", ignoreCase = true)
            .trim()

    val isLedBlackedOut: Boolean
        get() = blueLedConfig.equals("No Automation", ignoreCase = true) || blueLedBrightness <= 2
}

data class SmartEntitySummary(
    val entityId: String,
    val domain: String,
    val friendlyName: String,
    val state: String,
    val unit: String = "",
    val updateAvailable: Boolean = false,
)

data class HaLogbookEntry(
    val whenIso: String,
    val name: String,
    val entityId: String,
    val state: String,
    val message: String,
)

data class HaScheduleItem(
    val id: String,
    val entityId: String = "",
    val alias: String,
    val enabled: Boolean = true,
    val lastTriggered: String = "",
    val triggerType: String = "time", // "time", "sunrise", "sunset"
    val timeHour: Int = 7,
    val timeMinute: Int = 0,
    val sunOffsetMinutes: Int = 0,
    val weekdays: Set<String> = emptySet(), // empty = every day; values: mon, tue, wed, thu, fri, sat, sun
    val targetKind: String = "all_lights", // "all_lights", "lights", "plugs"
    val targetEntityIds: List<String> = emptyList(),
    val actionKind: String = "preset", // "preset", "custom_light", "lights_off", "plug_on", "plug_off"
    val presetId: String = "cozy",
    val brightnessPct: Int = 60,
    val useRgb: Boolean = false,
    val kelvin: Int = 2800,
    val rgb: List<Int> = listOf(255, 112, 20),
    val transitionSec: Int = 0,
    val rawSummary: String = "",
) {
    fun triggerLabel(): String = when (triggerType) {
        "sunrise" -> when {
            sunOffsetMinutes > 0 -> "Sunrise +${sunOffsetMinutes}m"
            sunOffsetMinutes < 0 -> "Sunrise ${sunOffsetMinutes}m"
            else -> "At Sunrise"
        }
        "sunset" -> when {
            sunOffsetMinutes > 0 -> "Sunset +${sunOffsetMinutes}m"
            sunOffsetMinutes < 0 -> "Sunset ${sunOffsetMinutes}m"
            else -> "At Sunset"
        }
        else -> {
            val h12 = when {
                timeHour == 0 -> 12
                timeHour > 12 -> timeHour - 12
                else -> timeHour
            }
            val ampm = if (timeHour < 12) "AM" else "PM"
            String.format(Locale.US, "%d:%02d %s", h12, timeMinute, ampm)
        }
    }

    fun daysLabel(): String {
        if (weekdays.isEmpty() || weekdays.size == 7) return "Every day"
        val wk = setOf("mon", "tue", "wed", "thu", "fri")
        val we = setOf("sat", "sun")
        if (weekdays == wk) return "Weekdays"
        if (weekdays == we) return "Weekends"
        val order = listOf("mon" to "Mon", "tue" to "Tue", "wed" to "Wed", "thu" to "Thu", "fri" to "Fri", "sat" to "Sat", "sun" to "Sun")
        return order.filter { weekdays.contains(it.first) }.joinToString(", ") { it.second }
    }

    fun actionLabel(): String {
        if (rawSummary.isNotBlank()) return rawSummary
        val trans = if (transitionSec > 0) " · ${transitionSec}s fade" else ""
        return when (actionKind) {
            "preset" -> {
                val p = HomeAssistantClient.PRESETS.firstOrNull { it.id == presetId }
                "Scene ${p?.label ?: presetId}$trans"
            }
            "custom_light" -> if (useRgb) {
                "RGB (${rgb.getOrElse(0) { 255 }},${rgb.getOrElse(1) { 112 }},${rgb.getOrElse(2) { 20 }}) · $brightnessPct%$trans"
            } else {
                "$brightnessPct% · ${kelvin}K$trans"
            }
            "lights_off" -> "Lights Off$trans"
            "plug_on" -> "Plug ON"
            "plug_off" -> "Plug OFF"
            else -> "Run Automation"
        }
    }
}

data class PowerHistoryResult(
    val perSensor: Map<String, List<Double>>,
    val roomBuckets: List<Double>,
    val peakWatts: Double,
    val bucketStartEpochs: List<Long> = emptyList(),
    val hours: Int = 24,
    val avgWatts: Double = 0.0,
    val totalEstimatedKwh: Double = 0.0,
)

data class RoomLightsSnapshot(
    val hasToken: Boolean,
    val online: Boolean,
    val lights: List<RoomLightItem>,
    val avgBrightnessPct: Int,
    val avgKelvin: Int,
    val colorMode: String,
    val activePreset: String,
    val plugs: List<RoomPlugItem> = emptyList(),
    val lockedPlugs: Set<String> = emptySet(),
    val nightBlackoutPlugLeds: Boolean = true,
    val utilityRatePerKwh: Double = 0.115,
    val circuitLimitWatts: Double = 1800.0,
    val lightGroups: List<RoomLightGroup> = emptyList(),
    val masterRgb: List<Int>? = null,
    val otherEntities: List<SmartEntitySummary> = emptyList(),
    val updatesAvailable: Int = 0,
    val totalEntitiesCount: Int = 0,
) {
    val onCount: Int get() = lights.count { it.isOn }
    val totalCount: Int get() = lights.size
    val anyOn: Boolean get() = onCount > 0
    val overheadOn: Boolean
        get() = lights.any { it.isOn && it.entityId.contains("overhead", ignoreCase = true) }
    val deskOn: Boolean
        get() = lights.any { it.isOn && it.entityId.contains("desk", ignoreCase = true) }
    val bathOn: Boolean
        get() = lights.any { it.isOn && it.entityId.contains("bathroom", ignoreCase = true) }

    val plugsOnCount: Int get() = plugs.count { it.isOn }
    val plugsTotalCount: Int get() = plugs.size
    val hasPlugs: Boolean get() = plugs.isNotEmpty()
    fun isLocked(entityId: String): Boolean = lockedPlugs.contains(entityId.lowercase(Locale.US))
    val unlockedOnPlugsCount: Int get() = plugs.count { it.isOn && !isLocked(it.entityId) }

    val totalPowerWatts: Double get() = plugs.sumOf { it.powerWatts }
    val totalCurrentAmps: Double get() = plugs.sumOf { it.currentAmps }
    val totalDailyEnergyKwh: Double get() = plugs.sumOf { it.dailyEnergyKwh }
    val dailyCostUsd: Double get() = totalDailyEnergyKwh * utilityRatePerKwh
    val monthlyProjectedUsd: Double
        get() {
            val dailyBasis = if (totalDailyEnergyKwh > 0.01) totalDailyEnergyKwh else (totalPowerWatts / 1000.0 * 24.0)
            return dailyBasis * 30.0 * utilityRatePerKwh
        }
    val lineVoltageVolts: Double
        get() {
            val valid = plugs.filter { it.isAvailable && it.voltageVolts > 50.0 }.map { it.voltageVolts }
            return if (valid.isEmpty()) 0.0 else valid.average()
        }
    val circuitLoadRatio: Float
        get() = (totalPowerWatts / max(1.0, circuitLimitWatts)).toFloat().coerceIn(0f, 1f)

    val plugLedsDimmed: Boolean
        get() {
            val withLed = plugs.filter { !it.blueLedEntityId.isNullOrBlank() || !it.blueLedConfigEntityId.isNullOrBlank() }
            return withLed.isNotEmpty() && withLed.all { it.isLedBlackedOut }
        }
}

data class LightPresetSpec(
    val id: String,
    val label: String,
    val subtitle: String,
    val brightnessPct: Int,
    val kelvin: Int?,
    val rgb: IntArray?,
)

data class ColorSwatchSpec(
    val id: String,
    val label: String,
    val hexColor: Long,
    val kelvin: Int?,
    val rgb: IntArray?,
)

object HomeAssistantClient {
    const val DEFAULT_URL = ""
    private const val PREFS = "sovereign_deck_state"
    private const val TOKEN_FILE = "ha_token"
    private const val URL_FILE = "ha_url"
    const val DEFAULT_UTILITY_RATE = 0.115
    const val DEFAULT_CIRCUIT_LIMIT_WATTS = 1800.0

    val PRESETS: List<LightPresetSpec> = listOf(
        LightPresetSpec("night", "Night", "1% · 2800K", 1, 2800, null),
        LightPresetSpec("dim", "Dim", "10% · 2800K", 10, 2800, null),
        LightPresetSpec("cozy", "Cozy", "45% · 2800K", 45, 2800, null),
        LightPresetSpec("bright", "Bright", "100% · 2800K", 100, 2800, null),
        LightPresetSpec("daylight", "Daylight", "100% · 5000K", 100, 5000, null),
        LightPresetSpec("ember", "Ember", "18% · RGB", 18, null, intArrayOf(255, 112, 20)),
    )

    val COLOR_SWATCHES: List<ColorSwatchSpec> = listOf(
        ColorSwatchSpec("ember", "Ember", 0xFFFF7014, null, intArrayOf(255, 112, 20)),
        ColorSwatchSpec("warm", "2800K", 0xFFFFB84D, 2800, null),
        ColorSwatchSpec("soft", "3600K", 0xFFFFE0AD, 3600, null),
        ColorSwatchSpec("neutral", "4800K", 0xFFFFF5E6, 4800, null),
        ColorSwatchSpec("cool", "6500K", 0xFFB8E4FF, 6500, null),
        ColorSwatchSpec("ruby", "Ruby", 0xFFFF2A20, null, intArrayOf(255, 42, 32)),
        ColorSwatchSpec("ocean", "Ocean", 0xFF2E98FF, null, intArrayOf(46, 152, 255)),
        ColorSwatchSpec("violet", "Violet", 0xFFA855F7, null, intArrayOf(168, 85, 247)),
        ColorSwatchSpec("emerald", "Mint", 0xFF22C55E, null, intArrayOf(34, 197, 94)),
    )

    fun formatWatts(watts: Double): String = when {
        watts < 0.05 -> "0 W"
        watts < 10.0 -> String.format(Locale.US, "%.1f W", watts)
        else -> String.format(Locale.US, "%.0f W", watts)
    }

    fun getUrl(context: Context): String {
        val f = File(context.filesDir, URL_FILE)
        if (f.exists()) {
            val txt = runCatching { f.readText().trim() }.getOrDefault("")
            if (txt.isNotEmpty()) return txt.trimEnd('/')
        }
        val pref = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("ha_url", "")?.trim().orEmpty()
        return if (pref.isNotEmpty()) pref.trimEnd('/') else DEFAULT_URL
    }

    fun getToken(context: Context): String {
        val f = File(context.filesDir, TOKEN_FILE)
        if (f.exists()) {
            val txt = runCatching { f.readText().trim() }.getOrDefault("")
            if (txt.isNotEmpty()) return txt
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("ha_token", "")?.trim().orEmpty()
    }

    @JvmStatic
    fun saveConfig(context: Context, url: String?, token: String?) {
        val cleanUrl = url?.trim()?.trimEnd('/').orEmpty()
        val cleanTok = token?.trim().orEmpty()
        if (cleanUrl.isNotEmpty()) {
            val f = File(context.filesDir, URL_FILE)
            f.writeText(cleanUrl)
            f.setReadable(false, false); f.setReadable(true, true)
            f.setWritable(false, false); f.setWritable(true, true)
        }
        if (cleanTok.isNotEmpty()) {
            val f = File(context.filesDir, TOKEN_FILE)
            f.writeText(cleanTok)
            f.setReadable(false, false); f.setReadable(true, true)
            f.setWritable(false, false); f.setWritable(true, true)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (cleanUrl.isNotEmpty()) putString("ha_url", cleanUrl)
            if (cleanTok.isNotEmpty()) putString("ha_token", cleanTok)
            apply()
        }
    }

    fun getUtilityRate(context: Context): Double {
        val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat("ha_utility_rate", DEFAULT_UTILITY_RATE.toFloat()).toDouble()
        return if (v in 0.01..5.0) v else DEFAULT_UTILITY_RATE
    }

    fun setUtilityRate(context: Context, rate: Double) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("ha_utility_rate", rate.coerceIn(0.01, 5.0).toFloat()).apply()
    }

    fun getCircuitLimit(context: Context): Double {
        val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat("ha_circuit_limit", DEFAULT_CIRCUIT_LIMIT_WATTS.toFloat()).toDouble()
        return if (v in 500.0..15000.0) v else DEFAULT_CIRCUIT_LIMIT_WATTS
    }

    fun setCircuitLimit(context: Context, watts: Double) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("ha_circuit_limit", watts.coerceIn(500.0, 15000.0).toFloat()).apply()
    }

    fun getLockedPlugs(context: Context): Set<String> {
        val set = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("ha_locked_plugs", emptySet()).orEmpty()
        return set.map { it.lowercase(Locale.US) }.toSet()
    }

    fun isNightBlackoutEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("ha_night_blackout_plug_leds", true)

    fun togglePlugLock(context: Context, entityId: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = getLockedPlugs(context).toMutableSet()
        val key = entityId.lowercase(Locale.US)
        val nowLocked = if (next.contains(key)) {
            next.remove(key)
            false
        } else {
            next.add(key)
            true
        }
        prefs.edit().putStringSet("ha_locked_plugs", next).apply()
        return nowLocked
    }

    fun toggleNightBlackoutSync(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = !isNightBlackoutEnabled(context)
        prefs.edit().putBoolean("ha_night_blackout_plug_leds", next).apply()
        return next
    }

    fun readCached(context: Context): RoomLightsSnapshot {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val items = parseCachedLights(p.getString("ha_lights_json", "") ?: "")
        val groups = parseCachedGroups(p.getString("ha_groups_json", "") ?: "")
        val plugs = parseCachedPlugs(p.getString("ha_plugs_json", "") ?: "")
        val others = parseCachedEntities(p.getString("ha_other_entities_json", "") ?: "")
        val rgbRaw = p.getString("ha_master_rgb", "") ?: ""
        val rgb = parseRgbCsv(rgbRaw)
        return RoomLightsSnapshot(
            hasToken = getToken(context).isNotEmpty(),
            online = p.getBoolean("ha_online", false),
            lights = items,
            avgBrightnessPct = p.getInt("ha_avg_pct", 10),
            avgKelvin = p.getInt("ha_avg_kelvin", 2800),
            colorMode = p.getString("ha_color_mode", "color_temp") ?: "color_temp",
            activePreset = p.getString("ha_active_preset", "") ?: "",
            plugs = plugs,
            lockedPlugs = getLockedPlugs(context),
            nightBlackoutPlugLeds = isNightBlackoutEnabled(context),
            utilityRatePerKwh = getUtilityRate(context),
            circuitLimitWatts = getCircuitLimit(context),
            lightGroups = groups,
            masterRgb = rgb,
            otherEntities = others,
            updatesAvailable = p.getInt("ha_updates_avail", 0),
            totalEntitiesCount = p.getInt("ha_total_entities", 0),
        )
    }

    private fun parseRgbCsv(raw: String): List<Int>? {
        val parts = raw.split(",").mapNotNull { it.trim().toIntOrNull() }
        return if (parts.size == 3) parts.map { it.coerceIn(0, 255) } else null
    }

    private fun parseJsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }

    private fun parseRgbArray(arr: JSONArray?): List<Int>? {
        if (arr == null || arr.length() < 3) return null
        return listOf(
            arr.optInt(0, 255).coerceIn(0, 255),
            arr.optInt(1, 255).coerceIn(0, 255),
            arr.optInt(2, 255).coerceIn(0, 255),
        )
    }

    private fun parseCachedLights(raw: String): List<RoomLightItem> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<RoomLightItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    RoomLightItem(
                        entityId = o.optString("id"),
                        friendlyName = o.optString("name"),
                        isOn = o.optBoolean("on", false),
                        isAvailable = o.optBoolean("avail", true),
                        brightnessPct = o.optInt("pct", 10),
                        kelvin = o.optInt("k", 2800),
                        colorMode = o.optString("mode", "color_temp"),
                        rgbColor = parseRgbArray(o.optJSONArray("rgb")),
                        minKelvin = o.optInt("minK", 2800),
                        maxKelvin = o.optInt("maxK", 6600),
                        effect = o.optString("eff", "None"),
                        effectList = parseJsonStringList(o.optJSONArray("effs")),
                        supportsRgb = o.optBoolean("srgb", true),
                        defaultFadeEntityId = o.optString("fadeId").ifBlank { null },
                        defaultFadeMs = o.optInt("fadeMs", 250),
                        powerOnStateEntityId = o.optString("posId").ifBlank { null },
                        powerOnState = o.optString("pos", ""),
                        powerOnStateOptions = parseJsonStringList(o.optJSONArray("posOpts")),
                        effectEntityId = o.optString("effId").ifBlank { null },
                    ),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun parseCachedGroups(raw: String): List<RoomLightGroup> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                RoomLightGroup(
                    entityId = o.optString("id"),
                    friendlyName = o.optString("name"),
                    isOn = o.optBoolean("on", false),
                    isAvailable = o.optBoolean("avail", true),
                    brightnessPct = o.optInt("pct", 10),
                    kelvin = o.optInt("k", 2800),
                    colorMode = o.optString("mode", "color_temp"),
                    rgbColor = parseRgbArray(o.optJSONArray("rgb")),
                    members = parseJsonStringList(o.optJSONArray("members")),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun parseCachedPlugs(raw: String): List<RoomPlugItem> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<RoomPlugItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    RoomPlugItem(
                        entityId = o.optString("id"),
                        slug = o.optString("slug"),
                        friendlyName = o.optString("name"),
                        isOn = o.optBoolean("on", false),
                        isAvailable = o.optBoolean("avail", true),
                        powerWatts = o.optDouble("w", 0.0),
                        currentAmps = o.optDouble("a", 0.0),
                        voltageVolts = o.optDouble("v", 0.0),
                        dailyEnergyKwh = o.optDouble("kwh", 0.0),
                        deviceInUse = o.optBoolean("use", false),
                        powerSensorEntityId = o.optString("psid").ifBlank { null },
                        blueLedEntityId = o.optString("bled").ifBlank { null },
                        blueLedBrightness = o.optInt("bbri", 75),
                        powerFactor = o.optDouble("pf", 0.0),
                        bootStateEntityId = o.optString("bootId").ifBlank { null },
                        bootState = o.optString("boot", ""),
                        bootStateOptions = parseJsonStringList(o.optJSONArray("bootOpts")),
                        buttonConfigEntityId = o.optString("btnId").ifBlank { null },
                        buttonConfig = o.optString("btn", ""),
                        buttonConfigOptions = parseJsonStringList(o.optJSONArray("btnOpts")),
                        blueLedConfigEntityId = o.optString("bcfgId").ifBlank { null },
                        blueLedConfig = o.optString("bcfg", ""),
                        blueLedConfigOptions = parseJsonStringList(o.optJSONArray("bcfgOpts")),
                        redLedEntityId = o.optString("rled").ifBlank { null },
                        redLedBrightness = o.optInt("rbri", 75),
                        redLedConfigEntityId = o.optString("rcfgId").ifBlank { null },
                        redLedConfig = o.optString("rcfg", ""),
                        redLedConfigOptions = parseJsonStringList(o.optJSONArray("rcfgOpts")),
                    ),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun parseCachedEntities(raw: String): List<SmartEntitySummary> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                SmartEntitySummary(
                    entityId = o.optString("id"),
                    domain = o.optString("dom"),
                    friendlyName = o.optString("name"),
                    state = o.optString("st"),
                    unit = o.optString("u"),
                    updateAvailable = o.optBoolean("upd", false),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCached(
        context: Context,
        online: Boolean,
        items: List<RoomLightItem>,
        groups: List<RoomLightGroup>,
        plugs: List<RoomPlugItem>,
        others: List<SmartEntitySummary>,
        colorMode: String,
        avgPct: Int,
        avgK: Int,
        masterRgb: List<Int>?,
        preset: String,
        updatesAvail: Int,
        totalEntities: Int,
    ) {
        val lightsArr = JSONArray()
        for (it in items) {
            lightsArr.put(
                JSONObject()
                    .put("id", it.entityId)
                    .put("name", it.friendlyName)
                    .put("on", it.isOn)
                    .put("avail", it.isAvailable)
                    .put("pct", it.brightnessPct)
                    .put("k", it.kelvin)
                    .put("mode", it.colorMode)
                    .put("rgb", it.rgbColor?.let { r -> JSONArray(r) })
                    .put("minK", it.minKelvin)
                    .put("maxK", it.maxKelvin)
                    .put("eff", it.effect)
                    .put("effs", JSONArray(it.effectList))
                    .put("srgb", it.supportsRgb)
                    .put("fadeId", it.defaultFadeEntityId ?: "")
                    .put("fadeMs", it.defaultFadeMs)
                    .put("posId", it.powerOnStateEntityId ?: "")
                    .put("pos", it.powerOnState)
                    .put("posOpts", JSONArray(it.powerOnStateOptions))
                    .put("effId", it.effectEntityId ?: ""),
            )
        }
        val groupsArr = JSONArray()
        for (g in groups) {
            groupsArr.put(
                JSONObject()
                    .put("id", g.entityId)
                    .put("name", g.friendlyName)
                    .put("on", g.isOn)
                    .put("avail", g.isAvailable)
                    .put("pct", g.brightnessPct)
                    .put("k", g.kelvin)
                    .put("mode", g.colorMode)
                    .put("rgb", g.rgbColor?.let { r -> JSONArray(r) })
                    .put("members", JSONArray(g.members)),
            )
        }
        val plugsArr = JSONArray()
        for (pl in plugs) {
            plugsArr.put(
                JSONObject()
                    .put("id", pl.entityId)
                    .put("slug", pl.slug)
                    .put("name", pl.friendlyName)
                    .put("on", pl.isOn)
                    .put("avail", pl.isAvailable)
                    .put("w", pl.powerWatts)
                    .put("a", pl.currentAmps)
                    .put("v", pl.voltageVolts)
                    .put("kwh", pl.dailyEnergyKwh)
                    .put("use", pl.deviceInUse)
                    .put("psid", pl.powerSensorEntityId ?: "")
                    .put("bled", pl.blueLedEntityId ?: "")
                    .put("bbri", pl.blueLedBrightness)
                    .put("pf", pl.powerFactor)
                    .put("bootId", pl.bootStateEntityId ?: "")
                    .put("boot", pl.bootState)
                    .put("bootOpts", JSONArray(pl.bootStateOptions))
                    .put("btnId", pl.buttonConfigEntityId ?: "")
                    .put("btn", pl.buttonConfig)
                    .put("btnOpts", JSONArray(pl.buttonConfigOptions))
                    .put("bcfgId", pl.blueLedConfigEntityId ?: "")
                    .put("bcfg", pl.blueLedConfig)
                    .put("bcfgOpts", JSONArray(pl.blueLedConfigOptions))
                    .put("rled", pl.redLedEntityId ?: "")
                    .put("rbri", pl.redLedBrightness)
                    .put("rcfgId", pl.redLedConfigEntityId ?: "")
                    .put("rcfg", pl.redLedConfig)
                    .put("rcfgOpts", JSONArray(pl.redLedConfigOptions)),
            )
        }
        val othersArr = JSONArray()
        for (e in others.take(120)) {
            othersArr.put(
                JSONObject()
                    .put("id", e.entityId)
                    .put("dom", e.domain)
                    .put("name", e.friendlyName)
                    .put("st", e.state)
                    .put("u", e.unit)
                    .put("upd", e.updateAvailable),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putBoolean("ha_online", online)
            if (items.isNotEmpty()) putString("ha_lights_json", lightsArr.toString())
            if (online) {
                putString("ha_groups_json", groupsArr.toString())
                putString("ha_plugs_json", plugsArr.toString())
                putString("ha_other_entities_json", othersArr.toString())
                putInt("ha_updates_avail", updatesAvail)
                putInt("ha_total_entities", totalEntities)
            }
            putInt("ha_avg_pct", avgPct)
            putInt("ha_avg_kelvin", avgK)
            putString("ha_color_mode", colorMode)
            putString("ha_master_rgb", masterRgb?.joinToString(",") ?: "")
            putString("ha_active_preset", preset)
            apply()
        }
    }

    private fun pctToRaw(pct: Int): Int {
        if (pct <= 1) return 1
        if (pct >= 100) return 255
        return (pct * 2.55).roundToInt().coerceIn(1, 255)
    }

    private fun sortRank(entityId: String): Int = when (entityId.lowercase(Locale.US)) {
        "light.bedroom_overhead_1" -> 1
        "light.bedroom_overhead_2" -> 2
        "light.desk_light" -> 3
        "light.bathroom_light" -> 4
        else -> 10
    }

    private fun parseDoubleState(obj: JSONObject?, fallback: Double = 0.0): Double {
        val s = obj?.optString("state")?.trim() ?: return fallback
        val v = s.toDoubleOrNull() ?: return fallback
        return if (v.isFinite()) v else fallback
    }

    private fun requestRaw(
        urlStr: String,
        token: String,
        method: String? = null,
        postBody: JSONObject? = null,
        readTimeoutMs: Int = 5000,
    ): Pair<Int, String> {
        val effMethod = method ?: if (postBody != null) "POST" else "GET"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = effMethod
            connectTimeout = 2500
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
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
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to body
        } catch (_: Exception) {
            -1 to ""
        } finally {
            conn.disconnect()
        }
    }

    private fun detectPreset(items: List<RoomLightItem>, avgPct: Int, avgK: Int, mode: String): String {
        if (items.isEmpty() || items.any { !it.isOn }) return ""
        if (mode == "rgb" && avgPct <= 25) return "ember"
        if (mode == "color_temp" && avgK <= 2950) {
            return when {
                avgPct <= 3 -> "night"
                avgPct <= 15 -> "dim"
                avgPct in 38..55 -> "cozy"
                avgPct >= 95 -> "bright"
                else -> ""
            }
        }
        if (mode == "color_temp" && avgK in 4600..5400 && avgPct >= 95) return "daylight"
        return ""
    }

    suspend fun refreshLights(context: Context): RoomLightsSnapshot = withContext(Dispatchers.IO) {
        val token = getToken(context)
        if (token.isEmpty()) {
            return@withContext readCached(context)
        }
        val baseUrl = getUrl(context)
        val (code, body) = requestRaw("$baseUrl/api/states", token)
        if (code !in 200..299 || body.isBlank()) {
            val prev = readCached(context)
            saveCached(
                context, false, prev.lights, prev.lightGroups, prev.plugs, prev.otherEntities,
                prev.colorMode, prev.avgBrightnessPct, prev.avgKelvin, prev.masterRgb, prev.activePreset,
                prev.updatesAvailable, prev.totalEntitiesCount,
            )
            return@withContext readCached(context)
        }

        val items = mutableListOf<RoomLightItem>()
        val groups = mutableListOf<RoomLightGroup>()
        val plugs = mutableListOf<RoomPlugItem>()
        val others = mutableListOf<SmartEntitySummary>()
        var updatesAvail = 0
        var totalEntities = 0

        runCatching {
            val arr = JSONArray(body)
            totalEntities = arr.length()
            val byId = HashMap<String, JSONObject>(arr.length())
            val allList = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                val el = arr.optJSONObject(i) ?: continue
                val eid = el.optString("entity_id").lowercase(Locale.US)
                if (eid.isNotBlank()) {
                    byId[eid] = el
                    allList.add(el)
                }
            }

            fun findCompanionByFriendly(prefix: String, domainPrefix: String, suffixKeyword: String): JSONObject? {
                val prefLower = (prefix.trim() + " ").lowercase(Locale.US)
                return allList.firstOrNull { o ->
                    val id = o.optString("entity_id").lowercase(Locale.US)
                    if (!id.startsWith(domainPrefix) || !id.contains(suffixKeyword)) return@firstOrNull false
                    val fn = o.optJSONObject("attributes")?.optString("friendly_name")?.lowercase(Locale.US).orEmpty()
                    fn.startsWith(prefLower)
                }
            }

            val claimedIds = mutableSetOf<String>()

            for (el in allList) {
                val entityId = el.optString("entity_id")
                val lower = entityId.lowercase(Locale.US)
                val attrs = el.optJSONObject("attributes") ?: JSONObject()

                if (lower.startsWith("light.")) {
                    val state = el.optString("state", "unavailable").lowercase(Locale.US)
                    val avail = state != "unavailable" && state != "unknown"
                    val isOn = state == "on"
                    val friendly = attrs.optString("friendly_name").ifBlank { entityId.removePrefix("light.") }
                    val minK = attrs.optInt("min_color_temp_kelvin", 2800).coerceIn(1800, 4000)
                    val maxK = attrs.optInt("max_color_temp_kelvin", 6600).coerceIn(4500, 9000)
                    val kelvin = attrs.optInt("color_temp_kelvin", minK).coerceIn(minK, maxK)
                    val colorMode = attrs.optString("color_mode", "color_temp")
                    val rgb = parseRgbArray(attrs.optJSONArray("rgb_color"))
                    val rawBri = if (attrs.has("brightness") && !attrs.isNull("brightness")) {
                        attrs.optInt("brightness", if (isOn) 255 else 0)
                    } else if (isOn) 255 else 0
                    val pct = when {
                        rawBri <= 0 -> 0
                        rawBri == 1 -> 1
                        else -> (rawBri * 100.0 / 255.0).roundToInt().coerceIn(1, 100)
                    }

                    val memberArr = attrs.optJSONArray("entity_id")
                    if (memberArr != null) {
                        claimedIds.add(lower)
                        groups.add(
                            RoomLightGroup(
                                entityId = entityId,
                                friendlyName = friendly,
                                isOn = isOn,
                                isAvailable = avail,
                                brightnessPct = pct,
                                kelvin = kelvin,
                                colorMode = colorMode,
                                rgbColor = rgb,
                                members = parseJsonStringList(memberArr),
                            ),
                        )
                        continue
                    }

                    claimedIds.add(lower)
                    val effList = parseJsonStringList(attrs.optJSONArray("effect_list"))
                    val effect = attrs.optString("effect", "None").ifBlank { "None" }
                    val modes = parseJsonStringList(attrs.optJSONArray("supported_color_modes"))
                    val supportsRgb = modes.isEmpty() || modes.any { it.contains("rgb", true) || it.contains("hs", true) || it.contains("xy", true) }

                    val fadeEl = findCompanionByFriendly(friendly, "number.", "default_fade")
                    val posEl = findCompanionByFriendly(friendly, "select.", "power_on_state")
                    val effEl = findCompanionByFriendly(friendly, "select.", "effect")
                    fadeEl?.optString("entity_id")?.lowercase(Locale.US)?.let { claimedIds.add(it) }
                    posEl?.optString("entity_id")?.lowercase(Locale.US)?.let { claimedIds.add(it) }
                    effEl?.optString("entity_id")?.lowercase(Locale.US)?.let { claimedIds.add(it) }

                    items.add(
                        RoomLightItem(
                            entityId = entityId,
                            friendlyName = friendly,
                            isOn = isOn,
                            isAvailable = avail,
                            brightnessPct = pct,
                            kelvin = kelvin,
                            colorMode = colorMode,
                            rgbColor = rgb,
                            minKelvin = minK,
                            maxKelvin = maxK,
                            effect = effect,
                            effectList = effList,
                            supportsRgb = supportsRgb,
                            defaultFadeEntityId = fadeEl?.optString("entity_id")?.ifBlank { null },
                            defaultFadeMs = parseDoubleState(fadeEl, 250.0).roundToInt(),
                            powerOnStateEntityId = posEl?.optString("entity_id")?.ifBlank { null },
                            powerOnState = posEl?.optString("state", "") ?: "",
                            powerOnStateOptions = parseJsonStringList(posEl?.optJSONObject("attributes")?.optJSONArray("options")),
                            effectEntityId = effEl?.optString("entity_id")?.ifBlank { null },
                        ),
                    )
                } else if (lower.startsWith("switch.")) {
                    val slug = lower.removePrefix("switch.")
                    val powerId = "sensor.${slug}_power"
                    val powerEl = byId[powerId] ?: continue

                    claimedIds.add(lower)
                    claimedIds.add(powerId)

                    val state = el.optString("state", "unavailable").lowercase(Locale.US)
                    val avail = state != "unavailable" && state != "unknown"
                    val isOn = state == "on"
                    val friendly = attrs.optString("friendly_name").ifBlank { slug }

                    var watts = max(0.0, parseDoubleState(powerEl, 0.0))
                    if (watts < 0.05) watts = 0.0
                    var amps = max(0.0, parseDoubleState(byId["sensor.${slug}_current"], 0.0))
                    if (amps < 0.005) amps = 0.0
                    val volts = max(0.0, parseDoubleState(byId["sensor.${slug}_voltage"], 0.0))
                    val pf = max(0.0, parseDoubleState(byId["sensor.${slug}_power_factor"], 0.0))
                    val kwh = max(0.0, parseDoubleState(byId["sensor.${slug}_total_daily_energy"], 0.0))
                    val inUse = byId["binary_sensor.${slug}_device_in_use"]
                        ?.optString("state", "")?.equals("on", ignoreCase = true) == true

                    val blueLedId = "number.${slug}_blue_led_brightness"
                    val blueLedEl = byId[blueLedId]
                    val blueBri = if (blueLedEl != null) parseDoubleState(blueLedEl, 75.0).roundToInt().coerceIn(0, 100) else 75

                    val blueCfgId = "select.${slug}_blue_led_config"
                    val blueCfgEl = byId[blueCfgId]
                    val redLedId = "number.${slug}_red_led_brightness"
                    val redLedEl = byId[redLedId]
                    val redCfgId = "select.${slug}_red_led_config"
                    val redCfgEl = byId[redCfgId]
                    val bootId = "select.${slug}_boot_state"
                    val bootEl = byId[bootId]
                    val btnId = "select.${slug}_button_config"
                    val btnEl = byId[btnId]

                    listOf(
                        "sensor.${slug}_current", "sensor.${slug}_voltage", "sensor.${slug}_power_factor",
                        "sensor.${slug}_total_daily_energy", "binary_sensor.${slug}_device_in_use",
                        blueLedId, blueCfgId, redLedId, redCfgId, bootId, btnId,
                    ).forEach { claimedIds.add(it) }

                    plugs.add(
                        RoomPlugItem(
                            entityId = entityId,
                            slug = slug,
                            friendlyName = friendly,
                            isOn = isOn,
                            isAvailable = avail,
                            powerWatts = watts,
                            currentAmps = amps,
                            voltageVolts = volts,
                            dailyEnergyKwh = kwh,
                            deviceInUse = inUse,
                            powerSensorEntityId = powerId,
                            blueLedEntityId = if (blueLedEl != null) blueLedId else null,
                            blueLedBrightness = blueBri,
                            powerFactor = pf,
                            bootStateEntityId = if (bootEl != null) bootId else null,
                            bootState = bootEl?.optString("state", "") ?: "",
                            bootStateOptions = parseJsonStringList(bootEl?.optJSONObject("attributes")?.optJSONArray("options")),
                            buttonConfigEntityId = if (btnEl != null) btnId else null,
                            buttonConfig = btnEl?.optString("state", "") ?: "",
                            buttonConfigOptions = parseJsonStringList(btnEl?.optJSONObject("attributes")?.optJSONArray("options")),
                            blueLedConfigEntityId = if (blueCfgEl != null) blueCfgId else null,
                            blueLedConfig = blueCfgEl?.optString("state", "") ?: "",
                            blueLedConfigOptions = parseJsonStringList(blueCfgEl?.optJSONObject("attributes")?.optJSONArray("options")),
                            redLedEntityId = if (redLedEl != null) redLedId else null,
                            redLedBrightness = if (redLedEl != null) parseDoubleState(redLedEl, 75.0).roundToInt().coerceIn(0, 100) else 75,
                            redLedConfigEntityId = if (redCfgEl != null) redCfgId else null,
                            redLedConfig = redCfgEl?.optString("state", "") ?: "",
                            redLedConfigOptions = parseJsonStringList(redCfgEl?.optJSONObject("attributes")?.optJSONArray("options")),
                        ),
                    )
                } else if (lower.startsWith("update.")) {
                    val state = el.optString("state", "off").lowercase(Locale.US)
                    if (state == "on") updatesAvail++
                }
            }

            // Collect additional HA entities (updates, switches, scenes, scripts, sensors, sun, media_player)
            for (el in allList) {
                val entityId = el.optString("entity_id")
                val lower = entityId.lowercase(Locale.US)
                if (claimedIds.contains(lower)) continue
                val dom = lower.substringBefore('.')
                if (dom !in setOf("switch", "scene", "script", "input_boolean", "media_player", "sun", "update", "sensor", "binary_sensor")) continue
                val attrs = el.optJSONObject("attributes") ?: JSONObject()
                val state = el.optString("state", "")
                val name = attrs.optString("friendly_name").ifBlank { entityId }
                val unit = attrs.optString("unit_of_measurement", "")
                val upd = dom == "update" && state.equals("on", ignoreCase = true)
                others.add(SmartEntitySummary(entityId, dom, name, state, unit, upd))
            }
        }

        items.sortWith(compareBy<RoomLightItem> { sortRank(it.entityId) }.thenBy { it.friendlyName.lowercase(Locale.US) })
        groups.sortBy { it.friendlyName.lowercase(Locale.US) }
        plugs.sortBy { it.friendlyName.lowercase(Locale.US) }
        others.sortWith(compareBy<SmartEntitySummary> { if (it.updateAvailable) 0 else 1 }.thenBy { it.domain }.thenBy { it.friendlyName })

        val onLights = items.filter { it.isOn }
        val prev = readCached(context)
        val avgPct = if (onLights.isNotEmpty()) {
            onLights.map { it.brightnessPct }.average().roundToInt().coerceIn(1, 100)
        } else {
            prev.avgBrightnessPct.coerceIn(1, 100)
        }
        val mode = if (onLights.any { it.colorMode.equals("rgb", ignoreCase = true) }) "rgb" else "color_temp"
        val avgK = if (onLights.isNotEmpty() && mode == "color_temp") {
            onLights.map { it.kelvin }.average().roundToInt().coerceIn(2800, 6600)
        } else {
            prev.avgKelvin.coerceIn(2800, 6600)
        }
        val masterRgb = onLights.firstOrNull { it.rgbColor != null }?.rgbColor ?: prev.masterRgb
        val preset = detectPreset(items, avgPct, avgK, mode)

        saveCached(
            context, true, items, groups, plugs, others, mode, avgPct, avgK, masterRgb, preset,
            updatesAvail, totalEntities,
        )
        readCached(context)
    }

    suspend fun fetchPowerHistory(
        context: Context,
        sensorIds: List<String>,
        hours: Int = 24,
        bucketCount: Int = 24,
    ): PowerHistoryResult = withContext(Dispatchers.IO) {
        val now = Instant.now()
        val start = now.minusSeconds(hours * 3600L)
        val totalSec = max(1L, now.epochSecond - start.epochSecond).toDouble()
        val bucketStarts = List(bucketCount) { b -> start.epochSecond + (totalSec * b / bucketCount).toLong() }
        val empty = PowerHistoryResult(emptyMap(), List(bucketCount) { 0.0 }, 0.0, bucketStarts, hours, 0.0, 0.0)
        val ids = sensorIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return@withContext empty
        val token = getToken(context)
        if (token.isEmpty()) return@withContext empty
        val baseUrl = getUrl(context)

        val startIso = DateTimeFormatter.ISO_INSTANT.format(start.atOffset(ZoneOffset.UTC))
        val encodedStart = URLEncoder.encode(startIso, "UTF-8")
        val encodedFilter = URLEncoder.encode(ids.joinToString(","), "UTF-8")
        val url = "$baseUrl/api/history/period/$encodedStart?filter_entity_id=$encodedFilter&minimal_response=1&no_attributes=1"

        val (code, body) = requestRaw(url, token, readTimeoutMs = 9000)
        if (code !in 200..299 || body.isBlank()) return@withContext empty

        val perSensor = mutableMapOf<String, List<Double>>()
        val roomBuckets = DoubleArray(bucketCount)
        var overallPeak = 0.0

        runCatching {
            val outer = JSONArray(body)
            for (s in 0 until outer.length()) {
                val series = outer.optJSONArray(s) ?: continue
                if (series.length() == 0) continue
                val first = series.optJSONObject(0) ?: continue
                val sid = first.optString("entity_id").lowercase(Locale.US)
                if (sid.isBlank()) continue

                val events = mutableListOf<Pair<Long, Double>>()
                for (i in 0 until series.length()) {
                    val pt = series.optJSONObject(i) ?: continue
                    val rawVal = pt.optString("state").toDoubleOrNull() ?: continue
                    if (!rawVal.isFinite()) continue
                    val v = if (rawVal < 0.05) 0.0 else rawVal
                    val tsStr = pt.optString("last_changed").ifBlank { pt.optString("last_updated") }
                    if (tsStr.isBlank()) continue
                    val epoch = runCatching { OffsetDateTime.parse(tsStr).toEpochSecond() }
                        .getOrElse { runCatching { Instant.parse(tsStr).epochSecond }.getOrNull() }
                        ?: continue
                    events.add(epoch to v)
                }

                val buckets = DoubleArray(bucketCount)
                if (events.isNotEmpty()) {
                    events.sortBy { it.first }
                    var idx = 0
                    var current = 0.0
                    // Advance any events before window start to establish initial baseline
                    while (idx < events.size && events[idx].first <= start.epochSecond) {
                        current = events[idx].second
                        idx++
                    }
                    for (b in 0 until bucketCount) {
                        val binStart = bucketStarts[b]
                        val binEnd = if (b + 1 < bucketCount) bucketStarts[b + 1] else now.epochSecond
                        val binDur = max(1L, binEnd - binStart).toDouble()
                        var cursor = binStart
                        var weightedSum = 0.0
                        var binMax = current
                        while (idx < events.size && events[idx].first <= binEnd) {
                            val evTime = events[idx].first.coerceIn(binStart, binEnd)
                            weightedSum += current * (evTime - cursor).toDouble()
                            cursor = evTime
                            current = events[idx].second
                            if (current > binMax) binMax = current
                            idx++
                        }
                        weightedSum += current * (binEnd - cursor).toDouble()
                        val avgBin = (weightedSum / binDur).coerceAtLeast(0.0)
                        buckets[b] = avgBin
                        roomBuckets[b] += avgBin
                        if (binMax > overallPeak) overallPeak = binMax
                    }
                }
                perSensor[sid] = buckets.toList()
            }
        }

        val roomList = roomBuckets.toList()
        val roomMaxBucket = roomList.maxOrNull() ?: 0.0
        val peakW = max(overallPeak, roomMaxBucket)
        val avgW = if (roomList.isNotEmpty()) roomList.average() else 0.0
        val estKwh = (avgW * hours.toDouble()) / 1000.0
        PowerHistoryResult(perSensor, roomList, peakW, bucketStarts, hours, avgW, estKwh)
    }

    suspend fun fetchLogbook(context: Context, entityId: String? = null, hours: Int = 24): List<HaLogbookEntry> =
        withContext(Dispatchers.IO) {
            val token = getToken(context)
            if (token.isEmpty()) return@withContext emptyList()
            val baseUrl = getUrl(context)
            val start = Instant.now().minusSeconds(hours * 3600L)
            val startIso = URLEncoder.encode(DateTimeFormatter.ISO_INSTANT.format(start.atOffset(ZoneOffset.UTC)), "UTF-8")
            val q = if (!entityId.isNullOrBlank()) "?entity=${URLEncoder.encode(entityId, "UTF-8")}" else ""
            val (code, body) = requestRaw("$baseUrl/api/logbook/$startIso$q", token, readTimeoutMs = 7000)
            if (code !in 200..299 || body.isBlank()) return@withContext emptyList()
            runCatching {
                val arr = JSONArray(body)
                val out = mutableListOf<HaLogbookEntry>()
                val startIdx = max(0, arr.length() - 60)
                for (i in arr.length() - 1 downTo startIdx) {
                    val o = arr.optJSONObject(i) ?: continue
                    out.add(
                        HaLogbookEntry(
                            whenIso = o.optString("when"),
                            name = o.optString("name").ifBlank { o.optString("entity_id") },
                            entityId = o.optString("entity_id"),
                            state = o.optString("state"),
                            message = o.optString("message"),
                        ),
                    )
                }
                out
            }.getOrDefault(emptyList())
        }

    // ==================== NATIVE 24/7 HOME ASSISTANT SCHEDULES ====================

    suspend fun fetchSchedules(context: Context): List<HaScheduleItem> = withContext(Dispatchers.IO) {
        val token = getToken(context)
        if (token.isEmpty()) return@withContext emptyList()
        val baseUrl = getUrl(context)
        val (code, body) = requestRaw("$baseUrl/api/states", token)
        if (code !in 200..299 || body.isBlank()) return@withContext emptyList()

        val result = mutableListOf<HaScheduleItem>()
        runCatching {
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val el = arr.optJSONObject(i) ?: continue
                val eid = el.optString("entity_id")
                if (!eid.startsWith("automation.", ignoreCase = true)) continue
                val attrs = el.optJSONObject("attributes") ?: JSONObject()
                val autoId = attrs.optString("id").ifBlank { eid.removePrefix("automation.") }
                val alias = attrs.optString("friendly_name").ifBlank { autoId }
                val enabled = el.optString("state").equals("on", ignoreCase = true)
                val lastTrig = attrs.optString("last_triggered", "").takeIf { it != "null" }.orEmpty()

                val (cfgCode, cfgBody) = requestRaw("$baseUrl/api/config/automation/config/${URLEncoder.encode(autoId, "UTF-8")}", token)
                val parsed = if (cfgCode in 200..299 && cfgBody.isNotBlank()) {
                    parseAutomationConfig(autoId, eid, alias, enabled, lastTrig, JSONObject(cfgBody))
                } else {
                    HaScheduleItem(id = autoId, entityId = eid, alias = alias, enabled = enabled, lastTriggered = lastTrig, rawSummary = "Home Assistant Automation")
                }
                result.add(parsed)
            }
        }
        result.sortedWith(compareBy<HaScheduleItem> { if (it.triggerType == "time") 0 else 1 }.thenBy { it.timeHour * 60 + it.timeMinute }.thenBy { it.alias })
    }

    private fun parseAutomationConfig(
        id: String,
        entityId: String,
        fallbackAlias: String,
        enabled: Boolean,
        lastTriggered: String,
        cfg: JSONObject,
    ): HaScheduleItem {
        val alias = cfg.optString("alias").ifBlank { fallbackAlias }
        val triggers = cfg.optJSONArray("triggers") ?: cfg.optJSONArray("trigger")
        val t0 = triggers?.optJSONObject(0)
        val tKind = t0?.optString("trigger")?.ifBlank { t0.optString("platform") }.orEmpty().lowercase(Locale.US)
        var triggerType = "time"
        var hour = 7
        var minute = 0
        var offsetMin = 0

        if (tKind == "sun") {
            val ev = t0?.optString("event", "sunset").orEmpty().lowercase(Locale.US)
            triggerType = if (ev == "sunrise") "sunrise" else "sunset"
            offsetMin = parseHaOffsetMinutes(t0?.optString("offset", "0").orEmpty())
        } else if (tKind == "time") {
            val at = t0?.optString("at", "07:00:00").orEmpty()
            val parts = at.split(":")
            hour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 7
            minute = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        }

        val weekdays = mutableSetOf<String>()
        val conds = cfg.optJSONArray("conditions") ?: cfg.optJSONArray("condition")
        if (conds != null) {
            for (i in 0 until conds.length()) {
                val c = conds.optJSONObject(i) ?: continue
                val wk = c.optJSONArray("weekday")
                if (wk != null) {
                    for (j in 0 until wk.length()) {
                        val d = wk.optString(j).lowercase(Locale.US)
                        if (d.isNotBlank()) weekdays.add(d)
                    }
                }
            }
        }

        val actions = cfg.optJSONArray("actions") ?: cfg.optJSONArray("action")
        val a0 = actions?.optJSONObject(0)
        val svc = a0?.optString("action")?.ifBlank { a0.optString("service") }.orEmpty().lowercase(Locale.US)
        val targetObj = a0?.optJSONObject("target")
        val dataObj = a0?.optJSONObject("data") ?: JSONObject()
        val targets = mutableListOf<String>()
        val rawTarget = targetObj?.opt("entity_id") ?: a0?.opt("entity_id")
        when (rawTarget) {
            is JSONArray -> for (i in 0 until rawTarget.length()) {
                rawTarget.optString(i).takeIf { it.isNotBlank() }?.let { targets.add(it) }
            }
            is String -> if (rawTarget.isNotBlank()) targets.add(rawTarget)
        }

        val targetKind = when {
            targets.any { it.startsWith("switch.") } -> "plugs"
            targets.isEmpty() || targets.size >= 4 -> "all_lights"
            else -> "lights"
        }

        val desc = cfg.optString("description", "")
        var actionKind = "custom_light"
        var presetId = "cozy"
        var briPct = dataObj.optInt("brightness_pct", 60).coerceIn(1, 100)
        if (!dataObj.has("brightness_pct") && dataObj.has("brightness")) {
            briPct = (dataObj.optInt("brightness", 150) * 100.0 / 255.0).roundToInt().coerceIn(1, 100)
        }
        var kelvin = dataObj.optInt("color_temp_kelvin", 2800).coerceIn(2800, 6600)
        val rgbParsed = parseRgbArray(dataObj.optJSONArray("rgb_color"))
        var useRgb = rgbParsed != null
        val rgb = rgbParsed ?: listOf(255, 112, 20)
        val trans = dataObj.optInt("transition", 0).coerceIn(0, 60)
        var rawSummary = ""

        when (svc) {
            "light.turn_off" -> actionKind = "lights_off"
            "switch.turn_on" -> actionKind = "plug_on"
            "switch.turn_off" -> actionKind = "plug_off"
            "light.turn_on" -> {
                val presetMatch = Regex("homelab_preset:([a-z_]+)").find(desc)?.groupValues?.getOrNull(1)
                if (presetMatch != null && PRESETS.any { it.id == presetMatch }) {
                    actionKind = "preset"
                    presetId = presetMatch
                } else {
                    actionKind = "custom_light"
                }
            }
            else -> {
                rawSummary = svc.ifBlank { "Automation" }
            }
        }

        return HaScheduleItem(
            id = id,
            entityId = entityId,
            alias = alias,
            enabled = enabled,
            lastTriggered = lastTriggered,
            triggerType = triggerType,
            timeHour = hour,
            timeMinute = minute,
            sunOffsetMinutes = offsetMin,
            weekdays = weekdays,
            targetKind = targetKind,
            targetEntityIds = targets,
            actionKind = actionKind,
            presetId = presetId,
            brightnessPct = briPct,
            useRgb = useRgb,
            kelvin = kelvin,
            rgb = rgb,
            transitionSec = trans,
            rawSummary = rawSummary,
        )
    }

    private fun parseHaOffsetMinutes(offset: String): Int {
        val clean = offset.trim()
        if (clean.isEmpty() || clean == "0") return 0
        val neg = clean.startsWith("-")
        val body = clean.removePrefix("-").removePrefix("+")
        val parts = body.split(":")
        val mins = if (parts.size >= 2) {
            (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 0)
        } else {
            (body.toIntOrNull() ?: 0) / 60
        }
        return if (neg) -mins else mins
    }

    private fun formatHaOffset(minutes: Int): String {
        if (minutes == 0) return "00:00:00"
        val sign = if (minutes < 0) "-" else ""
        val absM = kotlin.math.abs(minutes)
        return String.format(Locale.US, "%s%02d:%02d:00", sign, absM / 60, absM % 60)
    }

    suspend fun saveSchedule(context: Context, item: HaScheduleItem): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val token = getToken(context)
        if (token.isEmpty()) return@withContext (false to "HA token not set")
        val baseUrl = getUrl(context)

        val snap = readCached(context).let { if (it.lights.isEmpty()) refreshLights(context) else it }
        val resolvedTargets = when (item.targetKind) {
            "all_lights" -> snap.lights.map { it.entityId }
            else -> item.targetEntityIds.ifEmpty { snap.lights.map { it.entityId } }
        }
        if (resolvedTargets.isEmpty()) return@withContext (false to "No target devices selected")

        val schedId = item.id.ifBlank { "homelab_sched_${System.currentTimeMillis() / 1000L}" }
        val triggerObj = when (item.triggerType) {
            "sunrise", "sunset" -> JSONObject()
                .put("trigger", "sun")
                .put("event", item.triggerType)
                .put("offset", formatHaOffset(item.sunOffsetMinutes))
            else -> JSONObject()
                .put("trigger", "time")
                .put("at", String.format(Locale.US, "%02d:%02d:00", item.timeHour.coerceIn(0, 23), item.timeMinute.coerceIn(0, 59)))
        }

        val condsArr = JSONArray()
        if (item.weekdays.isNotEmpty() && item.weekdays.size < 7) {
            condsArr.put(
                JSONObject()
                    .put("condition", "time")
                    .put("weekday", JSONArray(item.weekdays.toList())),
            )
        }

        val actionObj = JSONObject()
        val dataObj = JSONObject()
        var desc = "Managed by Homelab Android"
        when (item.actionKind) {
            "lights_off" -> {
                actionObj.put("action", "light.turn_off")
                if (item.transitionSec > 0) dataObj.put("transition", item.transitionSec)
            }
            "plug_on" -> actionObj.put("action", "switch.turn_on")
            "plug_off" -> actionObj.put("action", "switch.turn_off")
            "preset" -> {
                val spec = PRESETS.firstOrNull { it.id == item.presetId } ?: PRESETS[2]
                desc = "Managed by Homelab Android (homelab_preset:${spec.id})"
                actionObj.put("action", "light.turn_on")
                dataObj.put("brightness", pctToRaw(spec.brightnessPct))
                if (spec.rgb != null) {
                    dataObj.put("rgb_color", JSONArray(spec.rgb.toList()))
                } else if (spec.kelvin != null) {
                    dataObj.put("color_temp_kelvin", spec.kelvin)
                }
                if (item.transitionSec > 0) dataObj.put("transition", item.transitionSec)
            }
            else -> {
                actionObj.put("action", "light.turn_on")
                dataObj.put("brightness", pctToRaw(item.brightnessPct.coerceIn(1, 100)))
                if (item.useRgb) {
                    dataObj.put("rgb_color", JSONArray(item.rgb.take(3).map { it.coerceIn(0, 255) }))
                } else {
                    dataObj.put("color_temp_kelvin", item.kelvin.coerceIn(2800, 6600))
                }
                if (item.transitionSec > 0) dataObj.put("transition", item.transitionSec)
            }
        }
        actionObj.put("target", JSONObject().put("entity_id", JSONArray(resolvedTargets)))
        if (dataObj.length() > 0) actionObj.put("data", dataObj)

        val payload = JSONObject()
            .put("id", schedId)
            .put("alias", item.alias.trim().ifBlank { "Homelab Schedule" })
            .put("description", desc)
            .put("triggers", JSONArray().put(triggerObj))
            .put("conditions", condsArr)
            .put("actions", JSONArray().put(actionObj))
            .put("mode", "single")

        val (code, body) = requestRaw(
            "$baseUrl/api/config/automation/config/${URLEncoder.encode(schedId, "UTF-8")}",
            token,
            method = "POST",
            postBody = payload,
            readTimeoutMs = 8000,
        )
        if (code in 200..299) {
            delay(400)
            true to "Saved \"${item.alias.ifBlank { "Schedule" }}\""
        } else {
            false to "Save failed ($code): ${body.take(80)}"
        }
    }

    suspend fun deleteSchedule(context: Context, scheduleId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val token = getToken(context)
        if (token.isEmpty()) return@withContext (false to "HA token not set")
        val baseUrl = getUrl(context)
        val (code, _) = requestRaw(
            "$baseUrl/api/config/automation/config/${URLEncoder.encode(scheduleId, "UTF-8")}",
            token,
            method = "DELETE",
        )
        if (code in 200..299) {
            delay(350)
            true to "Schedule deleted"
        } else {
            false to "Delete failed ($code)"
        }
    }

    suspend fun toggleSchedule(context: Context, entityId: String, enabled: Boolean): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("entity_id", entityId)
        val ok = postDomainService(context, "automation", if (enabled) "turn_on" else "turn_off", payload)
        if (ok) (if (enabled) "Schedule enabled" else "Schedule paused") else "HA unreachable"
    }

    suspend fun triggerScheduleNow(context: Context, entityId: String): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("entity_id", entityId)
        val ok = postDomainService(context, "automation", "trigger", payload)
        if (ok) {
            delay(500)
            refreshLights(context)
            "Schedule triggered now"
        } else "HA unreachable"
    }

    // ==================== LIGHT & COLOR ACTIONS ====================

    private suspend fun ensureEntityIds(context: Context): List<String> {
        val cached = readCached(context).lights.map { it.entityId }
        if (cached.isNotEmpty()) return cached
        return refreshLights(context).lights.map { it.entityId }
    }

    private fun postDomainService(context: Context, domain: String, service: String, payload: JSONObject): Boolean {
        val token = getToken(context)
        if (token.isEmpty()) return false
        val baseUrl = getUrl(context)
        val (code, _) = requestRaw("$baseUrl/api/services/$domain/$service", token, method = "POST", postBody = payload)
        return code in 200..299
    }

    private fun postService(context: Context, service: String, payload: JSONObject): Boolean =
        postDomainService(context, "light", service, payload)

    suspend fun applyPreset(context: Context, presetId: String): String = withContext(Dispatchers.IO) {
        val spec = PRESETS.firstOrNull { it.id.equals(presetId, ignoreCase = true) } ?: return@withContext "Unknown preset"
        val ids = ensureEntityIds(context)
        if (ids.isEmpty()) return@withContext "HA unreachable or no lights"
        val payload = JSONObject()
            .put("entity_id", JSONArray(ids))
            .put("brightness", pctToRaw(spec.brightnessPct))
        if (spec.rgb != null) {
            payload.put("rgb_color", JSONArray(spec.rgb.toList()))
        } else if (spec.kelvin != null) {
            payload.put("color_temp_kelvin", spec.kelvin)
        }
        val ok = postService(context, "turn_on", payload)
        if (ok) {
            var ledNote = ""
            if (isNightBlackoutEnabled(context)) {
                val ledMode = when (spec.id) {
                    "night" -> "off"
                    "bright", "daylight" -> "on"
                    else -> null
                }
                if (ledMode != null) {
                    setPlugLedsMode(context, ledMode)
                    ledNote = if (ledMode == "off") " · plug LEDs off" else " · plug LEDs 75%"
                }
            }
            refreshLights(context)
            "Lights -> ${spec.label} (${spec.subtitle})$ledNote"
        } else {
            "HA unreachable"
        }
    }

    suspend fun applySwatch(context: Context, swatchId: String, entityIds: List<String>? = null): String =
        withContext(Dispatchers.IO) {
            val sw = COLOR_SWATCHES.firstOrNull { it.id.equals(swatchId, ignoreCase = true) }
                ?: return@withContext "Unknown swatch"
            val snap = readCached(context)
            val ids = entityIds?.takeIf { it.isNotEmpty() }
                ?: (snap.lights.filter { it.isOn }.ifEmpty { snap.lights }).map { it.entityId }
                    .ifEmpty { ensureEntityIds(context) }
            if (ids.isEmpty()) return@withContext "HA unreachable"
            val payload = JSONObject().put("entity_id", JSONArray(ids))
            if (sw.rgb != null) {
                payload.put("rgb_color", JSONArray(sw.rgb.toList()))
            } else if (sw.kelvin != null) {
                payload.put("color_temp_kelvin", sw.kelvin)
            }
            val ok = postService(context, "turn_on", payload)
            if (ok) {
                refreshLights(context)
                "Tone -> ${sw.label}"
            } else "HA unreachable"
        }

    suspend fun setAllRgb(
        context: Context,
        r: Int,
        g: Int,
        b: Int,
        brightnessPct: Int? = null,
        entityIds: List<String>? = null,
    ): String = withContext(Dispatchers.IO) {
        val snap = readCached(context)
        val ids = entityIds?.takeIf { it.isNotEmpty() }
            ?: (snap.lights.filter { it.isOn }.ifEmpty { snap.lights }).map { it.entityId }
                .ifEmpty { ensureEntityIds(context) }
        if (ids.isEmpty()) return@withContext "HA unreachable"
        val payload = JSONObject()
            .put("entity_id", JSONArray(ids))
            .put("rgb_color", JSONArray(listOf(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))))
        if (brightnessPct != null) {
            payload.put("brightness", pctToRaw(brightnessPct.coerceIn(1, 100)))
        }
        val ok = postService(context, "turn_on", payload)
        if (ok) {
            refreshLights(context)
            String.format(Locale.US, "Color -> #%02X%02X%02X", r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
        } else "HA unreachable"
    }

    suspend fun setSingleLightColor(
        context: Context,
        entityId: String,
        brightnessPct: Int? = null,
        kelvin: Int? = null,
        rgb: List<Int>? = null,
        effect: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("entity_id", JSONArray(listOf(entityId)))
        if (brightnessPct != null) payload.put("brightness", pctToRaw(brightnessPct.coerceIn(1, 100)))
        if (rgb != null && rgb.size == 3) {
            payload.put("rgb_color", JSONArray(rgb.map { it.coerceIn(0, 255) }))
        } else if (kelvin != null) {
            payload.put("color_temp_kelvin", kelvin.coerceIn(2000, 7000))
        }
        if (!effect.isNullOrBlank()) payload.put("effect", effect)
        val ok = postService(context, "turn_on", payload)
        if (ok) {
            refreshLights(context)
            "Light updated"
        } else "HA unreachable"
    }

    suspend fun setGroupToggle(context: Context, groupId: String, turnOn: Boolean): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("entity_id", JSONArray(listOf(groupId)))
        val ok = postService(context, if (turnOn) "turn_on" else "turn_off", payload)
        if (ok) {
            refreshLights(context)
            if (turnOn) "Group on" else "Group off"
        } else "HA unreachable"
    }

    suspend fun turnOffAll(context: Context): String = withContext(Dispatchers.IO) {
        val ids = ensureEntityIds(context)
        if (ids.isEmpty()) return@withContext "HA unreachable"
        val payload = JSONObject().put("entity_id", JSONArray(ids))
        val ok = postService(context, "turn_off", payload)
        if (ok) {
            refreshLights(context)
            "All lights off"
        } else {
            "HA unreachable"
        }
    }

    suspend fun toggleAll(context: Context): String = withContext(Dispatchers.IO) {
        val snap = refreshLights(context)
        if (snap.lights.isEmpty()) return@withContext "HA unreachable"
        if (snap.anyOn) {
            turnOffAll(context)
        } else {
            val pct = snap.avgBrightnessPct.coerceIn(1, 100)
            val payload = JSONObject()
                .put("entity_id", JSONArray(snap.lights.map { it.entityId }))
                .put("brightness", pctToRaw(pct))
            if (snap.colorMode == "rgb" && snap.masterRgb != null) {
                payload.put("rgb_color", JSONArray(snap.masterRgb))
            } else {
                payload.put("color_temp_kelvin", snap.avgKelvin.coerceIn(2800, 6600))
            }
            val ok = postService(context, "turn_on", payload)
            if (ok) {
                refreshLights(context)
                "Lights on · $pct%"
            } else {
                "HA unreachable"
            }
        }
    }

    suspend fun toggleRoom(context: Context, room: String): String = withContext(Dispatchers.IO) {
        val snap = refreshLights(context)
        val targets = when (room.lowercase(Locale.US)) {
            "overhead" -> snap.lights.filter { it.entityId.contains("overhead", ignoreCase = true) }
            "desk" -> snap.lights.filter { it.entityId.contains("desk", ignoreCase = true) }
            "bath" -> snap.lights.filter { it.entityId.contains("bathroom", ignoreCase = true) }
            else -> emptyList()
        }
        if (targets.isEmpty()) return@withContext "Light not found"
        val anyTargetOn = targets.any { it.isOn }
        val payload = JSONObject().put("entity_id", JSONArray(targets.map { it.entityId }))
        val ok = if (anyTargetOn) {
            postService(context, "turn_off", payload)
        } else {
            payload.put("brightness", pctToRaw(snap.avgBrightnessPct.coerceIn(10, 100)))
            payload.put("color_temp_kelvin", snap.avgKelvin.coerceIn(2800, 6600))
            postService(context, "turn_on", payload)
        }
        if (ok) {
            refreshLights(context)
            val label = when (room.lowercase(Locale.US)) {
                "overhead" -> "Overhead"
                "desk" -> "Desk"
                else -> "Bathroom"
            }
            "$label ${if (anyTargetOn) "off" else "on"}"
        } else {
            "HA unreachable"
        }
    }

    suspend fun setAllBrightness(context: Context, pct: Int): String = withContext(Dispatchers.IO) {
        val ids = ensureEntityIds(context)
        if (ids.isEmpty()) return@withContext "HA unreachable"
        val clamped = pct.coerceIn(1, 100)
        val payload = JSONObject()
            .put("entity_id", JSONArray(ids))
            .put("brightness", pctToRaw(clamped))
        val ok = postService(context, "turn_on", payload)
        if (ok) {
            refreshLights(context)
            "Brightness -> $clamped%"
        } else {
            "HA unreachable"
        }
    }

    suspend fun setAllKelvin(context: Context, kelvin: Int): String = withContext(Dispatchers.IO) {
        val snap = readCached(context)
        val ids = (snap.lights.filter { it.isOn }.ifEmpty { snap.lights }).map { it.entityId }
            .ifEmpty { ensureEntityIds(context) }
        if (ids.isEmpty()) return@withContext "HA unreachable"
        val k = kelvin.coerceIn(2800, 6600)
        val payload = JSONObject()
            .put("entity_id", JSONArray(ids))
            .put("color_temp_kelvin", k)
        val ok = postService(context, "turn_on", payload)
        if (ok) {
            refreshLights(context)
            "Warmth -> ${k}K"
        } else {
            "HA unreachable"
        }
    }

    suspend fun setSingleLight(context: Context, entityId: String, turnOn: Boolean, brightnessPct: Int? = null): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().put("entity_id", JSONArray(listOf(entityId)))
            val ok = if (turnOn) {
                if (brightnessPct != null) payload.put("brightness", pctToRaw(brightnessPct.coerceIn(1, 100)))
                postService(context, "turn_on", payload)
            } else {
                postService(context, "turn_off", payload)
            }
            if (ok) {
                refreshLights(context)
                if (turnOn) "Updated" else "Off"
            } else {
                "HA unreachable"
            }
        }

    // ==================== SMART PLUG & HARDWARE CONFIG ACTIONS ====================

    suspend fun setSinglePlug(context: Context, entityId: String, turnOn: Boolean): String =
        withContext(Dispatchers.IO) {
            if (getLockedPlugs(context).contains(entityId.lowercase(Locale.US))) {
                return@withContext "Safety Locked — unlock to toggle"
            }
            val payload = JSONObject().put("entity_id", JSONArray(listOf(entityId)))
            val ok = postDomainService(context, "switch", if (turnOn) "turn_on" else "turn_off", payload)
            if (ok) {
                if (turnOn) delay(1200)
                refreshLights(context)
                if (turnOn) "Plug ON" else "Plug OFF"
            } else {
                "HA unreachable"
            }
        }

    suspend fun toggleSinglePlug(context: Context, entityId: String): String = withContext(Dispatchers.IO) {
        val snap = refreshLights(context)
        val plug = snap.plugs.firstOrNull { it.entityId.equals(entityId, ignoreCase = true) }
            ?: return@withContext "Plug not found"
        setSinglePlug(context, plug.entityId, !plug.isOn)
    }

    suspend fun rebootPlug(context: Context, entityId: String, label: String): String =
        withContext(Dispatchers.IO) {
            if (getLockedPlugs(context).contains(entityId.lowercase(Locale.US))) {
                return@withContext "$label is Safety Locked"
            }
            val payload = JSONObject().put("entity_id", JSONArray(listOf(entityId)))
            if (!postDomainService(context, "switch", "turn_off", payload)) {
                return@withContext "HA unreachable"
            }
            delay(5000)
            val ok = postDomainService(context, "switch", "turn_on", payload)
            if (ok) {
                delay(1500)
                refreshLights(context)
                "$label power-cycled ON"
            } else {
                "Reboot failed on turn-on"
            }
        }

    suspend fun vampireOffPlugs(context: Context, idleThresholdWatts: Double? = null): String = withContext(Dispatchers.IO) {
        val snap = refreshLights(context)
        val targets = snap.plugs.filter {
            it.isOn && !snap.isLocked(it.entityId) && (idleThresholdWatts == null || it.powerWatts < idleThresholdWatts)
        }
        if (targets.isEmpty()) {
            val lockedOn = snap.plugs.count { it.isOn && snap.isLocked(it.entityId) }
            return@withContext if (idleThresholdWatts != null) {
                "No idle unlocked plugs (<${idleThresholdWatts.toInt()}W)"
            } else if (lockedOn > 0) {
                "Unlocked plugs off ($lockedOn locked kept on)"
            } else {
                "All plugs already off"
            }
        }
        val payload = JSONObject().put("entity_id", JSONArray(targets.map { it.entityId }))
        val ok = postDomainService(context, "switch", "turn_off", payload)
        if (ok) {
            refreshLights(context)
            val lockedOn = snap.plugs.count { it.isOn && snap.isLocked(it.entityId) }
            if (lockedOn > 0) "Vampire Off: ${targets.size} off · $lockedOn locked" else "Vampire Off: ${targets.size} plug(s) off"
        } else {
            "HA unreachable"
        }
    }

    suspend fun toggleUnlockedPlugs(context: Context): String = withContext(Dispatchers.IO) {
        val snap = readCached(context)
        if (snap.unlockedOnPlugsCount > 0) {
            return@withContext vampireOffPlugs(context)
        }
        val targets = snap.plugs.filter { !snap.isLocked(it.entityId) }
        if (targets.isEmpty()) return@withContext "All plugs Safety Locked"
        val payload = JSONObject().put("entity_id", JSONArray(targets.map { it.entityId }))
        val ok = postDomainService(context, "switch", "turn_on", payload)
        if (ok) {
            delay(1200)
            refreshLights(context)
            "Turned ON ${targets.size} unlocked plugs"
        } else {
            "HA unreachable"
        }
    }

    /**
     * Proper KAUF PLF12 LED blackout & restore (matches desktop smart_home_core.py):
     * KAUF PLF12 blue_led_brightness has min=1.0, so true blackout sets blue_led_config="No Automation"
     * alongside brightness=1, while restore sets "Power Status" + 75%.
     */
    suspend fun setPlugLedsMode(context: Context, mode: String, brightness: Int? = null, slugFilter: String? = null): String =
        withContext(Dispatchers.IO) {
            val snap = readCached(context).let { if (it.plugs.isEmpty()) refreshLights(context) else it }
            val plugs = if (slugFilter != null) snap.plugs.filter { it.slug == slugFilter } else snap.plugs
            if (plugs.isEmpty()) return@withContext "No plugs found"
            var updated = 0
            for (p in plugs) {
                when (mode.lowercase(Locale.US)) {
                    "off", "blackout" -> {
                        if (!p.blueLedConfigEntityId.isNullOrBlank()) {
                            if (postDomainService(context, "select", "select_option", JSONObject().put("entity_id", p.blueLedConfigEntityId).put("option", "No Automation"))) updated++
                        }
                        if (!p.blueLedEntityId.isNullOrBlank()) {
                            if (postDomainService(context, "number", "set_value", JSONObject().put("entity_id", p.blueLedEntityId).put("value", 1))) updated++
                        }
                    }
                    "dim" -> {
                        if (!p.blueLedConfigEntityId.isNullOrBlank()) {
                            postDomainService(context, "select", "select_option", JSONObject().put("entity_id", p.blueLedConfigEntityId).put("option", "Power Status"))
                        }
                        if (!p.blueLedEntityId.isNullOrBlank()) {
                            if (postDomainService(context, "number", "set_value", JSONObject().put("entity_id", p.blueLedEntityId).put("value", 10))) updated++
                        }
                    }
                    else -> {
                        if (!p.blueLedConfigEntityId.isNullOrBlank()) {
                            if (postDomainService(context, "select", "select_option", JSONObject().put("entity_id", p.blueLedConfigEntityId).put("option", "Power Status"))) updated++
                        }
                        if (!p.blueLedEntityId.isNullOrBlank()) {
                            val b = (brightness ?: 75).coerceIn(1, 100)
                            if (postDomainService(context, "number", "set_value", JSONObject().put("entity_id", p.blueLedEntityId).put("value", b))) updated++
                        }
                    }
                }
            }
            if (updated > 0) {
                refreshLights(context)
                when (mode.lowercase(Locale.US)) {
                    "off", "blackout" -> "Plug LEDs blacked out"
                    "dim" -> "Plug LEDs dimmed (10%)"
                    else -> "Plug LEDs restored (${brightness ?: 75}%)"
                }
            } else "HA unreachable"
        }

    suspend fun setPlugLeds(context: Context, brightness: Int): String =
        setPlugLedsMode(context, if (brightness <= 1) "off" else "on", brightness)

    suspend fun setSelectOption(context: Context, entityId: String, option: String): String = withContext(Dispatchers.IO) {
        val ok = postDomainService(
            context, "select", "select_option",
            JSONObject().put("entity_id", entityId).put("option", option),
        )
        if (ok) {
            refreshLights(context)
            "Set -> $option"
        } else "HA update failed"
    }

    suspend fun setNumberValue(context: Context, entityId: String, value: Double): String = withContext(Dispatchers.IO) {
        val ok = postDomainService(
            context, "number", "set_value",
            JSONObject().put("entity_id", entityId).put("value", value),
        )
        if (ok) {
            refreshLights(context)
            "Updated (${value.roundToInt()})"
        } else "HA update failed"
    }

    suspend fun toggleGenericEntity(context: Context, entity: SmartEntitySummary): String = withContext(Dispatchers.IO) {
        val (dom, svc) = when (entity.domain) {
            "switch", "input_boolean" -> entity.domain to if (entity.state.equals("on", true)) "turn_off" else "turn_on"
            "scene", "script" -> entity.domain to "turn_on"
            else -> return@withContext "${entity.friendlyName}: ${entity.state}"
        }
        val ok = postDomainService(context, dom, svc, JSONObject().put("entity_id", entity.entityId))
        if (ok) {
            refreshLights(context)
            "${entity.friendlyName} updated"
        } else "HA unreachable"
    }
}
