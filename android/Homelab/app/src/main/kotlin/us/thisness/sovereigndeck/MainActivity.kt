package us.thisness.sovereigndeck

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import us.thisness.sovereigndeck.data.HaScheduleItem
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.HomelabApiClient
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.PowerHistoryResult
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.ui.DevicesModuleContent
import us.thisness.sovereigndeck.ui.HubModuleContent
import us.thisness.sovereigndeck.ui.LightsModuleContent
import us.thisness.sovereigndeck.ui.PlugsModuleContent
import us.thisness.sovereigndeck.ui.StackModuleContent
import us.thisness.sovereigndeck.widgets.WidgetRefresher

data class BeaconUiState(
    val loaded: Boolean = false,
    val enabled: Boolean = true,
    val sleepMode: Boolean = false,
    val sleepModeSource: String = "none",
    val androidBedtimeActive: Boolean = false,
    val androidBedtimeRule: String = "",
    val syncAndroidBedtime: Boolean = true,
    val sleepSyncLights: Boolean = true,
    val advertising: Boolean = false,
    val scanning: Boolean = false,
    val secretLoaded: Boolean = false,
    val bridgeRunning: Boolean = false,
    val bridgeBindIp: String = "",
    val bridgePort: Int = 1822,
    val bridgeTokenLoaded: Boolean = false,
    val hasWriteSecureSettings: Boolean = false,
    val overlayGranted: Boolean = false,
    val deviceAdminActive: Boolean = false,
    val wirelessDocked: Boolean = false,
    val dockUnlockActive: Boolean = false,
    val macProximal: Boolean = false,
    val macEmaRssi: Double = -127.0,
    val macPackets: Long = 0L,
    val winProximal: Boolean = false,
    val winEmaRssi: Double = -127.0,
    val winPackets: Long = 0L,
    val adbWifiEnabled: Boolean = false,
    val adbTlsPort: Int = -1,
    val batteryLevel: Int = -1,
    val batteryTempC: Double = 0.0,
    val uptimeSeconds: Double = 0.0,
    val lastError: String = "",
    val bridgeError: String = "",
)

fun readBeaconUiState(ctx: Context): BeaconUiState {
    val obj: JSONObject = DeskBeaconService.readStatusJson(ctx)
        ?: return BeaconUiState(
            loaded = false,
            sleepMode = DeskBeaconService.isSleepModeActive(ctx),
            sleepModeSource = DeskBeaconService.getSleepModeSource(ctx),
            syncAndroidBedtime = DeskBeaconService.isSyncAndroidBedtimeEnabled(ctx),
            sleepSyncLights = DeskBeaconService.isSleepSyncLightsEnabled(ctx),
        )
    val mac = obj.optJSONObject("mac")
    val win = obj.optJSONObject("windows")
    return BeaconUiState(
        loaded = true,
        enabled = obj.optBoolean("enabled", true),
        sleepMode = obj.optBoolean("sleep_mode", DeskBeaconService.isSleepModeActive(ctx)),
        sleepModeSource = obj.optString("sleep_mode_source", DeskBeaconService.getSleepModeSource(ctx)),
        androidBedtimeActive = obj.optBoolean("android_bedtime_active", false),
        androidBedtimeRule = obj.optString("android_bedtime_rule", ""),
        syncAndroidBedtime = obj.optBoolean("android_bedtime_sync_enabled", DeskBeaconService.isSyncAndroidBedtimeEnabled(ctx)),
        sleepSyncLights = obj.optBoolean("sleep_sync_lights_enabled", DeskBeaconService.isSleepSyncLightsEnabled(ctx)),
        advertising = obj.optBoolean("advertising", false),
        scanning = obj.optBoolean("scanning", false),
        secretLoaded = obj.optBoolean("secret_loaded", false),
        bridgeRunning = obj.optBoolean("bridge_running", false),
        bridgeBindIp = obj.optString("bridge_bind_ip", ""),
        bridgePort = obj.optInt("bridge_port", 1822),
        bridgeTokenLoaded = obj.optBoolean("bridge_token_loaded", false),
        hasWriteSecureSettings = obj.optBoolean("has_write_secure_settings", false),
        overlayGranted = obj.optBoolean("bridge_overlay_granted", false),
        deviceAdminActive = obj.optBoolean("device_admin_active", false),
        wirelessDocked = obj.optBoolean("wireless_docked", false),
        dockUnlockActive = obj.optBoolean("dock_unlock_active", false),
        macProximal = mac?.optBoolean("proximal", false) ?: false,
        macEmaRssi = mac?.optDouble("ema_rssi", -127.0) ?: -127.0,
        macPackets = mac?.optLong("packets", 0L) ?: 0L,
        winProximal = win?.optBoolean("proximal", false) ?: false,
        winEmaRssi = win?.optDouble("ema_rssi", -127.0) ?: -127.0,
        winPackets = win?.optLong("packets", 0L) ?: 0L,
        adbWifiEnabled = obj.optBoolean("adb_wifi_enabled", false),
        adbTlsPort = obj.optInt("adb_tls_port", -1),
        batteryLevel = obj.optInt("battery_level", -1),
        batteryTempC = obj.optDouble("battery_temp_c", 0.0),
        uptimeSeconds = obj.optDouble("uptime_seconds", 0.0),
        lastError = obj.optString("last_error", ""),
        bridgeError = obj.optString("bridge_error", ""),
    )
}

private fun resolveInitialTab(intent: Intent?): Int {
    val tabStr = intent?.getStringExtra("tab")?.lowercase()
        ?: intent?.getStringExtra("focus")?.lowercase()
        ?: ""
    return when (tabStr) {
        "lights" -> 0
        "plugs", "power" -> 1
        "stack", "network", "wan", "zima", "slate", "adguard" -> 2
        "devices", "bridge", "sonos", "beacon" -> 3
        "hub", "mesh_monitor", "widgets", "settings" -> 4
        else -> intent?.getIntExtra("tab_index", 0)?.coerceIn(0, 4) ?: 0
    }
}

class MainActivity : ComponentActivity() {
    private val requestedTab = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedTab.intValue = resolveInitialTab(intent)
        DeskBeaconService.start(this)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = scheme) {
                HomelabAppScreen(
                    selectedTab = requestedTab.intValue,
                    onSelectTab = { requestedTab.intValue = it },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra("tab") || intent.hasExtra("focus") || intent.hasExtra("tab_index")) {
            requestedTab.intValue = resolveInitialTab(intent)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomelabAppScreen(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var snap by remember { mutableStateOf(MeshStateStore.read(ctx)) }
    var lightsSnap by remember { mutableStateOf(HomeAssistantClient.readCached(ctx)) }
    var stackSnap by remember { mutableStateOf(HomelabApiClient.readCached(ctx)) }
    var beacon by remember { mutableStateOf(readBeaconUiState(ctx)) }
    var schedules by remember { mutableStateOf<List<HaScheduleItem>>(emptyList()) }
    var historyHours by remember { mutableIntStateOf(24) }
    var history by remember { mutableStateOf(PowerHistoryResult(emptyMap(), List(24) { 0.0 }, 0.0)) }
    var historyLoading by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf("") }

    fun loadHistory(hours: Int, plugsOverride: List<String>? = null) {
        val ids = plugsOverride ?: lightsSnap.plugs.mapNotNull { it.powerSensorEntityId }
        if (ids.isEmpty()) return
        historyLoading = true
        val buckets = when (hours) {
            6 -> 12
            48 -> 24
            168 -> 28
            else -> 24
        }
        scope.launch {
            history = HomeAssistantClient.fetchPowerHistory(ctx, ids, hours = hours, bucketCount = buckets)
            historyLoading = false
        }
    }

    fun reloadSchedules() {
        scope.launch {
            schedules = HomeAssistantClient.fetchSchedules(ctx)
        }
    }

    fun refreshAll() {
        beacon = readBeaconUiState(ctx)
        if (syncing) return
        syncing = true
        scope.launch {
            val freshMesh = SovereignClient.refreshAll(ctx)
            val freshLights = HomeAssistantClient.readCached(ctx)
            val freshStack = HomelabApiClient.readCached(ctx)
            snap = freshMesh
            lightsSnap = freshLights
            stackSnap = freshStack
            beacon = readBeaconUiState(ctx)
            schedules = HomeAssistantClient.fetchSchedules(ctx)
            val sensorIds = freshLights.plugs.mapNotNull { it.powerSensorEntityId }
            if (sensorIds.isNotEmpty()) {
                historyLoading = true
                val buckets = when (historyHours) {
                    6 -> 12
                    48 -> 24
                    168 -> 28
                    else -> 24
                }
                history = HomeAssistantClient.fetchPowerHistory(ctx, sensorIds, hours = historyHours, bucketCount = buckets)
                historyLoading = false
            }
            WidgetRefresher.updateAllWidgets(ctx)
            syncing = false
        }
    }

    fun notifyStatus(msg: String) {
        statusBanner = msg
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    DisposableEffect(ctx) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                beacon = readBeaconUiState(ctx)
            }
        }
        ctx.registerReceiver(
            receiver,
            IntentFilter(DeskBeaconService.ACTION_STATUS_UPDATED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            runCatching { ctx.unregisterReceiver(receiver) }
        }
    }

    LaunchedEffect(Unit) { refreshAll() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Homelab", fontWeight = FontWeight.Bold)
                        Text(
                            text = when {
                                syncing -> "Syncing Home Assistant, Sonos & Mesh…"
                                statusBanner.isNotBlank() -> statusBanner
                                else -> snap.lastActionStatus
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = {
                            ctx.startActivity(
                                Intent(ctx, AntigravityAgentActivity::class.java)
                                    .putExtra("peer", snap.lastAskPeer),
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Agent", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { refreshAll() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh All")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { onSelectTab(0) },
                    icon = { Icon(Icons.Rounded.Lightbulb, contentDescription = "Lights") },
                    label = { Text("Lights") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { onSelectTab(1) },
                    icon = { Icon(Icons.Rounded.Bolt, contentDescription = "Plugs") },
                    label = { Text("Plugs") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { onSelectTab(2) },
                    icon = { Icon(Icons.Rounded.Router, contentDescription = "Stack") },
                    label = { Text("Stack") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { onSelectTab(3) },
                    icon = { Icon(Icons.Rounded.Devices, contentDescription = "Devices") },
                    label = { Text("Devices") },
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { onSelectTab(4) },
                    icon = { Icon(Icons.Rounded.Hub, contentDescription = "Hub") },
                    label = { Text("Hub") },
                )
            }
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (selectedTab) {
                0 -> LightsModuleContent(
                    snap = lightsSnap,
                    schedules = schedules,
                    onSnapUpdated = { lightsSnap = it },
                    onSchedulesReload = { reloadSchedules() },
                    onStatusMessage = { notifyStatus(it) },
                    onJumpToPlugs = { onSelectTab(1) },
                )
                1 -> PlugsModuleContent(
                    snap = lightsSnap,
                    history = history,
                    historyHours = historyHours,
                    historyLoading = historyLoading,
                    onSelectHistoryHours = { h ->
                        historyHours = h
                        loadHistory(h)
                    },
                    onSnapUpdated = { lightsSnap = it },
                    onSchedulesReload = { reloadSchedules() },
                    onStatusMessage = { notifyStatus(it) },
                )
                2 -> StackModuleContent(
                    stack = stackSnap,
                    onStackUpdated = { stackSnap = it },
                    onStatusMessage = { notifyStatus(it) },
                    onJumpToHub = { onSelectTab(4) },
                )
                3 -> DevicesModuleContent(
                    snap = snap,
                    beacon = beacon,
                    stack = stackSnap,
                    onSnapUpdated = { snap = it },
                    onBeaconUpdated = { beacon = it },
                    onRefreshAll = { refreshAll() },
                    onStatusMessage = { notifyStatus(it) },
                )
                else -> HubModuleContent(
                    snap = snap,
                    onSnapUpdated = { snap = it },
                    onRefreshAll = { refreshAll() },
                    onStatusMessage = { notifyStatus(it) },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
