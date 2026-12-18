package us.thisness.sovereigndeck.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.BeaconUiState
import us.thisness.sovereigndeck.QuickAskActivity
import us.thisness.sovereigndeck.beacon.DeskAdminReceiver
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import us.thisness.sovereigndeck.data.DeckSnapshot
import us.thisness.sovereigndeck.data.HomelabApiClient
import us.thisness.sovereigndeck.data.HomelabStackSnapshot
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.PeerPresenceState
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.data.WorkstationLanInfo
import us.thisness.sovereigndeck.widgets.WidgetRefresher
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicesModuleContent(
    snap: DeckSnapshot,
    beacon: BeaconUiState,
    stack: HomelabStackSnapshot,
    onSnapUpdated: (DeckSnapshot) -> Unit,
    onBeaconUpdated: (BeaconUiState) -> Unit,
    onRefreshAll: () -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var syncSonosOnAll by remember { mutableStateOf(true) }
    var syncPixelOnAll by remember { mutableStateOf(false) }
    var syncBedtimeMode by remember(beacon.syncAndroidBedtime) { mutableStateOf(beacon.syncAndroidBedtime) }
    var syncLightsOnSleep by remember(beacon.sleepSyncLights) { mutableStateOf(beacon.sleepSyncLights) }
    var pixelMuted by remember { mutableStateOf(SovereignClient.isPixelMediaMuted(ctx)) }
    var pixelDnd by remember { mutableStateOf(SovereignClient.isPixelDndOn(ctx)) }
    var sonosVol by remember(snap.sonosVolume) { mutableFloatStateOf(snap.sonosVolume.coerceIn(0, 100).toFloat()) }

    val allSilenced = beacon.sleepMode || (snap.mbookPresence.sleepMode && snap.legionPresence.sleepMode)

    // ==================== MASTER ALL-DEVICES DISPLAY OFF & MUTE CARD ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (allSilenced) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("All Devices · Display Off & Mute", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = when {
                            allSilenced && beacon.sleepModeSource == "android_bedtime" ->
                                if (syncLightsOnSleep) "Android Bedtime synced · Displays off, muted & lights off"
                                else "Android Bedtime synced · Displays off & muted"
                            allSilenced ->
                                if (syncLightsOnSleep) "Displays off, audio muted & room lights off"
                                else "Displays off & audio muted across desk"
                            syncBedtimeMode ->
                                "Synced to Android Bedtime · Screens, audio & lights"
                            else -> "Independent or fleet-wide screen & audio control"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    text = when {
                        allSilenced && beacon.androidBedtimeActive -> "BEDTIME"
                        allSilenced -> "OFF & MUTED"
                        else -> "ACTIVE"
                    },
                    active = allSilenced,
                    accent = MaterialTheme.colorScheme.tertiary,
                )
            }

            Button(
                onClick = {
                    val nextEnable = !allSilenced
                    onBeaconUpdated(beacon.copy(sleepMode = nextEnable))
                    scope.launch {
                        val m = SovereignClient.setAllDisplayOffAndMute(
                            ctx,
                            enable = nextEnable,
                            includeSonos = syncSonosOnAll,
                            includePixelAudio = syncPixelOnAll,
                            includeLights = syncLightsOnSleep,
                        )
                        pixelMuted = SovereignClient.isPixelMediaMuted(ctx)
                        onSnapUpdated(MeshStateStore.read(ctx))
                        WidgetRefresher.updateAllWidgets(ctx)
                        onStatusMessage(m)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = if (allSilenced) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiary,
                        contentColor = MaterialTheme.colorScheme.onTertiary,
                    )
                } else ButtonDefaults.buttonColors(),
            ) {
                Icon(
                    if (allSilenced) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (allSilenced) "Wake & Unmute All Devices" else "Display Off & Mute All Devices",
                    fontWeight = FontWeight.Bold,
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val m = SovereignClient.triggerDisplaysOff(ctx)
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                            onStatusMessage(m)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.DarkMode, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Displays Off Only")
                }
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val m = SovereignClient.triggerDisplaysWake(ctx)
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                            onStatusMessage(m)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.LightMode, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Wake All Screens")
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = syncBedtimeMode,
                    onClick = {
                        val next = !syncBedtimeMode
                        syncBedtimeMode = next
                        DeskBeaconService.setSyncAndroidBedtime(ctx, next)
                        onBeaconUpdated(beacon.copy(syncAndroidBedtime = next))
                        onStatusMessage(if (next) "Android Bedtime sync enabled" else "Android Bedtime sync disabled")
                    },
                    leadingIcon = { Icon(Icons.Rounded.Bedtime, null, Modifier.size(16.dp)) },
                    label = { Text("Sync Android Bedtime") },
                )
                FilterChip(
                    selected = syncLightsOnSleep,
                    onClick = {
                        val next = !syncLightsOnSleep
                        syncLightsOnSleep = next
                        DeskBeaconService.setSleepSyncLights(ctx, next)
                        onBeaconUpdated(beacon.copy(sleepSyncLights = next))
                        onStatusMessage(if (next) "Lights off on Bedtime/Sleep enabled" else "Lights off on Bedtime/Sleep disabled")
                    },
                    label = { Text("Turn Off Lights") },
                )
                FilterChip(
                    selected = syncSonosOnAll,
                    onClick = { syncSonosOnAll = !syncSonosOnAll },
                    label = { Text("Include Sonos Beam") },
                )
                FilterChip(
                    selected = syncPixelOnAll,
                    onClick = { syncPixelOnAll = !syncPixelOnAll },
                    label = { Text("Include Pixel Audio") },
                )
            }
        }
    }

    val winName = MeshStateStore.getWinPeerName(ctx)
    val macName = MeshStateStore.getMacPeerName(ctx)
    val serverName = MeshStateStore.getServerPeerName(ctx)
    val selfName = MeshStateStore.getSelfPeerName(ctx)

    // ==================== INDEPENDENT DEVICE 1: Windows Workstation ====================
    WorkstationDeviceCard(
        title = winName,
        subtitle = "Windows 11 Workstation",
        icon = Icons.Rounded.DesktopWindows,
        online = snap.legionOnline,
        rttMs = snap.legionRttMs,
        activeJobs = snap.legionActiveJobs,
        sshCount = snap.legionSshCount,
        presence = snap.legionPresence,
        lanInfo = stack.workstations[winName] ?: stack.workstations["workstation-win"] ?: WorkstationLanInfo(supportsS5Wol = true),
        wolAvailable = stack.configured,
        peerKey = "workstation-win",
        extraRow = {
            AssistChip(
                onClick = { SovereignClient.launchArtemis(ctx) },
                leadingIcon = { Icon(Icons.Rounded.SportsEsports, null, Modifier.size(15.dp)) },
                label = { Text("Artemis Stream") },
            )
            AssistChip(
                onClick = {
                    ctx.startActivity(Intent(ctx, QuickAskActivity::class.java).putExtra("peer", "workstation-win"))
                },
                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(15.dp)) },
                label = { Text("Ask Antigravity") },
            )
        },
        onSnapUpdated = onSnapUpdated,
        onRefreshAll = onRefreshAll,
        onStatusMessage = onStatusMessage,
    )

    // ==================== INDEPENDENT DEVICE 2: macOS Workstation ====================
    WorkstationDeviceCard(
        title = macName,
        subtitle = if (snap.bookcastOk) {
            val disp = if (snap.virtualDisplayActive) "Virtual ${snap.virtualDisplayProfile}" else snap.activePreset
            "macOS · BookCast ${snap.bookcastVersion.ifEmpty { "v1.1" }} ($disp)"
        } else "macOS",
        icon = Icons.Rounded.LaptopMac,
        online = snap.mbookOnline,
        rttMs = snap.mbookRttMs,
        activeJobs = snap.mbookActiveJobs,
        sshCount = snap.mbookSshCount,
        presence = snap.mbookPresence,
        lanInfo = stack.workstations[macName] ?: stack.workstations["workstation-mac"] ?: WorkstationLanInfo(supportsS5Wol = false),
        wolAvailable = stack.configured,
        peerKey = "workstation-mac",
        extraRow = {
            AssistChip(
                onClick = { SovereignClient.launchBookCast(ctx) },
                leadingIcon = { Icon(Icons.Rounded.Computer, null, Modifier.size(15.dp)) },
                label = { Text("BookCast") },
            )
            FilterChip(
                selected = snap.virtualDisplayActive,
                onClick = {
                    scope.launch {
                        onStatusMessage(SovereignClient.toggleVirtualDisplay(ctx, "toggle"))
                        onSnapUpdated(MeshStateStore.read(ctx))
                        WidgetRefresher.updateAllWidgets(ctx)
                    }
                },
                label = { Text(if (snap.virtualDisplayActive) "Virt 20:9 ON" else "Virt 20:9") },
            )
            FilterChip(
                selected = snap.activePreset == "phone",
                onClick = {
                    scope.launch {
                        onStatusMessage(SovereignClient.toggleDisplayPreset(ctx))
                        onSnapUpdated(MeshStateStore.read(ctx))
                        WidgetRefresher.updateAllWidgets(ctx)
                    }
                },
                label = { Text(if (snap.activePreset == "phone") "Phone Res" else "Desk Res") },
            )
            AssistChip(
                onClick = {
                    ctx.startActivity(Intent(ctx, QuickAskActivity::class.java).putExtra("peer", "workstation-mac"))
                },
                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(15.dp)) },
                label = { Text("Ask Antigravity") },
            )
        },
        onSnapUpdated = onSnapUpdated,
        onRefreshAll = onRefreshAll,
        onStatusMessage = onStatusMessage,
    )

    // ==================== INDEPENDENT DEVICE 2B: Always-On Homelab Host ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        val mzb = stack.pve.mzima
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        Icons.Rounded.Memory,
                        null,
                        tint = if (snap.zimaOnline || mzb.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column {
                        Text("$serverName · Always-On Host", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (snap.zimaOnline) {
                                "Debian LXC · ${snap.zimaRttMs}ms · ${snap.zimaPlugins} plugins${if (snap.zimaActiveJobs > 0) " · ${snap.zimaActiveJobs} run" else ""}"
                            } else if (mzb.online) {
                                "Debian LXC · ${mzb.ip} · LAN Up"
                            } else "Debian LXC · Offline",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StatusPill(
                    text = when {
                        snap.zimaOnline -> "24/7 ONLINE"
                        mzb.online -> "LAN UP"
                        else -> "OFFLINE"
                    },
                    active = snap.zimaOnline || mzb.online,
                    accent = if (snap.zimaOnline || mzb.online) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.outline,
                )
            }

            if (mzb.watchdogTotal > 0 || mzb.resticCount > 0) {
                val wdStr = if (mzb.watchdogTotal > 0) "Watchdog ${mzb.watchdogPassed}/${mzb.watchdogTotal}" else ""
                val syncStr = if (mzb.syncAgeMin >= 0) (if (mzb.syncOk) "Sync OK" else "Sync Warn") else ""
                val resticStr = if (mzb.resticCount > 0) "Restic ${mzb.resticCount} snap (${mzb.resticLatestId})" else ""
                val infoLine = listOf(wdStr, syncStr, resticStr).filter { it.isNotBlank() }.joinToString(" · ")
                if (infoLine.isNotBlank()) {
                    Text(
                        text = infoLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AssistChip(
                    enabled = snap.zimaOnline,
                    onClick = {
                        ctx.startActivity(Intent(ctx, QuickAskActivity::class.java).putExtra("peer", "homelab-host"))
                    },
                    leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(15.dp)) },
                    label = { Text("Ask $serverName") },
                )
            }
        }
    }

    // ==================== INDEPENDENT DEVICE 3: SONOS BEAM GEN 2 ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Speaker, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Sonos Beam Gen 2", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (snap.sonosOnline) {
                                "Direct UPnP ${snap.sonosActiveIp.ifBlank { "LAN" }}:1400 · Vol ${snap.sonosVolume}%"
                            } else "LAN unreachable (fallback via $macName)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StatusPill(
                    text = when {
                        !snap.sonosOnline -> "FALLBACK"
                        snap.sonosMuted -> "MUTED"
                        else -> "${snap.sonosVolume}%"
                    },
                    active = snap.sonosOnline && !snap.sonosMuted,
                    accent = if (snap.sonosMuted) MaterialTheme.colorScheme.error else Color(0xFF4CDF7A),
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Vol", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Slider(
                    value = sonosVol,
                    onValueChange = { sonosVol = it },
                    valueRange = 0f..100f,
                    onValueChangeFinished = {
                        val v = sonosVol.roundToInt().coerceIn(0, 100)
                        scope.launch {
                            onStatusMessage(SovereignClient.setSonosVolumeAbsolute(ctx, v))
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                Text("${sonosVol.roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.adjustSonosVolume(ctx, -5))
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Vol −5") }
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.toggleSonosMute(ctx))
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(if (snap.sonosMuted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (snap.sonosMuted) "Unmute" else "Mute")
                }
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.adjustSonosVolume(ctx, +5))
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Vol +5") }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = snap.sonosNightMode,
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.toggleSonosEq(ctx, "NightMode"))
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    label = { Text("Night Sound") },
                )
                FilterChip(
                    selected = snap.sonosSpeechMode,
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.toggleSonosEq(ctx, "DialogLevel"))
                            onSnapUpdated(MeshStateStore.read(ctx))
                            WidgetRefresher.updateAllWidgets(ctx)
                        }
                    },
                    label = { Text("Speech Enhance") },
                )
                AssistChip(
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.handoffAudioToMac(ctx))
                            onSnapUpdated(MeshStateStore.read(ctx))
                        }
                    },
                    leadingIcon = { Icon(Icons.Rounded.Headphones, null, Modifier.size(15.dp)) },
                    label = { Text("AirPods → Mac") },
                )
            }
        }
    }

    // ==================== INDEPENDENT DEVICE 4: Android Peer (DeskBeacon & :1822 Bridge) ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("$selfName · DeskBeacon & Bridge", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (beacon.batteryLevel >= 0) {
                                "Battery ${beacon.batteryLevel}% (${String.format(Locale.US, "%.1f°C", beacon.batteryTempC)}) · Up ${formatUptime(beacon.uptimeSeconds)}"
                            } else "Local BLE Proximity & :1822 Tailscale Bridge",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StatusPill(
                    text = when {
                        !beacon.loaded -> "STARTING"
                        !beacon.enabled -> "PAUSED"
                        beacon.advertising && beacon.bridgeRunning -> "ONLINE"
                        else -> "DEGRADED"
                    },
                    active = beacon.advertising && beacon.bridgeRunning,
                    accent = if (beacon.advertising && beacon.bridgeRunning) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.error,
                )
            }

            // High-fidelity DeskBeacon & Bridge Telemetry Rows
            val blePeers = buildList {
                if (beacon.macProximal) add("Mac ${beacon.macEmaRssi.toInt()}dBm (${beacon.macPackets}pk)")
                if (beacon.winProximal) add("Win ${beacon.winEmaRssi.toInt()}dBm (${beacon.winPackets}pk)")
            }
            DetailRow(
                "BLE Proximity",
                when {
                    !beacon.loaded -> "Starting…"
                    beacon.advertising && beacon.scanning -> if (blePeers.isNotEmpty()) "TX+RX · ${blePeers.joinToString(" · ")}" else "TX+RX · Scanning"
                    beacon.advertising -> "TX Only"
                    else -> "Offline ${beacon.lastError}"
                },
            )
            DetailRow(
                "HTTP Bridge",
                if (beacon.bridgeRunning && beacon.bridgeBindIp.isNotBlank()) "${beacon.bridgeBindIp}:${beacon.bridgePort}"
                else "Stopped ${beacon.bridgeError}",
            )
            DetailRow(
                "Wireless ADB",
                when {
                    beacon.adbWifiEnabled && beacon.adbTlsPort > 0 -> "Active · TLS :${beacon.adbTlsPort}"
                    beacon.adbWifiEnabled -> "Enabled (discovering port)"
                    else -> "Off"
                },
            )
            DetailRow(
                "Dock Presence",
                when {
                    beacon.dockUnlockActive -> "Wireless Docked · Stay Unlocked"
                    beacon.wirelessDocked -> "Wireless Docked (waiting for BLE)"
                    else -> "Undocked"
                },
            )
            val pixelAgy = remember(beacon.uptimeSeconds) { DeskBeaconService.getAgyManager()?.getStatusJson() }
            val agyVer = pixelAgy?.optString("version", "").orEmpty().ifBlank { "1.5.30" }
            val agyRun = pixelAgy?.optBoolean("daemon_running", false) == true
            val agyAuth = pixelAgy?.optBoolean("authenticated", false) == true
            DetailRow(
                "Native AGY",
                when {
                    agyRun -> "v$agyVer · Always-On Daemon Active"
                    agyAuth -> "v$agyVer · Authenticated (Idle)"
                    pixelAgy?.optBoolean("binary_present", false) == true -> "v$agyVer · Sign in on Hub tab"
                    else -> "Initializing…"
                },
            )
            DetailRow(
                "Permissions",
                listOf(
                    "HMAC ${if (beacon.secretLoaded) "✓" else "✗"}",
                    "Bridge ${if (beacon.bridgeTokenLoaded) "✓" else "✗"}",
                    "SecSet ${if (beacon.hasWriteSecureSettings) "✓" else "✗"}",
                    "Ovl ${if (beacon.overlayGranted) "✓" else "✗"}",
                ).joinToString(" · "),
            )

            HorizontalDivider()

            // Independent Pixel Controls
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AssistChip(
                    onClick = {
                        ctx.startActivity(Intent(ctx, QuickAskActivity::class.java).putExtra("peer", "pixel"))
                    },
                    leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(15.dp)) },
                    label = { Text("Ask Pixel AGY") },
                )
                FilterChip(
                    selected = pixelMuted,
                    onClick = {
                        val next = !pixelMuted
                        onStatusMessage(SovereignClient.setPixelMediaMute(ctx, next))
                        pixelMuted = SovereignClient.isPixelMediaMuted(ctx)
                    },
                    leadingIcon = { Icon(if (pixelMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(15.dp)) },
                    label = { Text(if (pixelMuted) "Media Muted" else "Mute Pixel") },
                )
                FilterChip(
                    selected = pixelDnd,
                    onClick = {
                        val next = !pixelDnd
                        onStatusMessage(SovereignClient.setPixelDnd(ctx, next))
                        pixelDnd = SovereignClient.isPixelDndOn(ctx)
                    },
                    leadingIcon = { Icon(Icons.Rounded.DoNotDisturbOn, null, Modifier.size(15.dp)) },
                    label = { Text(if (pixelDnd) "DND On" else "DND") },
                )
                AssistChip(
                    onClick = {
                        if (beacon.deviceAdminActive) {
                            onStatusMessage(SovereignClient.lockPixelScreen(ctx))
                        } else {
                            val cn = ComponentName(ctx, DeskAdminReceiver::class.java)
                            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, cn)
                                putExtra(
                                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                    "Optional: allows instant Pixel screen-off/lock from Homelab.",
                                )
                            }
                            runCatching { ctx.startActivity(intent) }
                        }
                    },
                    leadingIcon = { Icon(if (beacon.deviceAdminActive) Icons.Rounded.Lock else Icons.Rounded.Shield, null, Modifier.size(15.dp)) },
                    label = { Text(if (beacon.deviceAdminActive) "Display Off" else "Enable Lock") },
                )
                AssistChip(
                    onClick = {
                        DeskBeaconService.healWirelessAdb(ctx)
                        onStatusMessage("Healing Wireless ADB TLS…")
                    },
                    leadingIcon = { Icon(Icons.Rounded.Usb, null, Modifier.size(15.dp)) },
                    label = { Text("Heal ADB") },
                )
                FilterChip(
                    selected = !beacon.enabled,
                    onClick = { DeskBeaconService.togglePause(ctx) },
                    leadingIcon = { Icon(if (beacon.enabled) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(15.dp)) },
                    label = { Text(if (beacon.enabled) "Pause BLE" else "Resume BLE") },
                )
                AssistChip(
                    onClick = {
                        DeskBeaconService.reloadConfig(ctx)
                        onStatusMessage("Reloaded DeskBeacon & :1822 Bridge")
                    },
                    leadingIcon = { Icon(Icons.Rounded.Refresh, null, Modifier.size(15.dp)) },
                    label = { Text("Reload Bridge") },
                )
            }
        }
    }

    // ==================== PIXEL POWER: SHIZUKU UID 2000, APK DEPLOY, BLOAT FREEZER & LINUX VM ====================
    ShizukuPowerCard(onStatusMessage = onStatusMessage)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkstationDeviceCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    online: Boolean,
    rttMs: Int,
    activeJobs: Int,
    sshCount: Int,
    presence: PeerPresenceState,
    lanInfo: WorkstationLanInfo,
    wolAvailable: Boolean,
    peerKey: String,
    extraRow: @Composable () -> Unit,
    onSnapUpdated: (DeckSnapshot) -> Unit,
    onRefreshAll: () -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<String?>(null) }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (presence.sleepMode) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    Icon(icon, null, tint = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Column {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (online) {
                                "$subtitle · ${rttMs}ms${if (activeJobs > 0) " · $activeJobs run" else ""}${if (sshCount > 0) " · $sshCount SSH" else ""}"
                            } else "$subtitle · Offline",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StatusPill(
                    text = when {
                        !online -> "OFFLINE"
                        presence.sleepMode -> "OFF & MUTED"
                        presence.displaysAsleep -> "SCREEN OFF"
                        presence.audioMuted -> "MUTED"
                        else -> "ACTIVE"
                    },
                    active = online && !presence.sleepMode,
                    accent = when {
                        !online -> MaterialTheme.colorScheme.outline
                        presence.sleepMode -> MaterialTheme.colorScheme.tertiary
                        presence.displaysAsleep || presence.audioMuted -> Color(0xFFFFB84D)
                        else -> Color(0xFF4CDF7A)
                    },
                )
            }

            if (presence.loaded) {
                val rssiStr = if (presence.pixelEmaRssi > -120.0) " · BLE ${presence.pixelEmaRssi.toInt()}dBm" else ""
                val lockStr = if (presence.screenLocked) "Locked" else "Unlocked"
                val dispStr = if (presence.displaysAsleep) "Screen Off" else "Screen On"
                val audStr = if (presence.audioMuted) "Muted" else "Audio Live"
                Text(
                    text = "$dispStr · $audStr · $lockStr$rssiStr${if (presence.paused) " · Proximity Paused" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!online && wolAvailable) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val (_, msg) = HomelabApiClient.sendWakeOnLan(ctx, peerKey)
                            onStatusMessage(msg)
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Wake on LAN (via ZimaBoard)", fontWeight = FontWeight.Bold)
                }
            }

            // Independent Display Off/Wake + Independent Mute/Unmute + Combined Off & Mute
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    enabled = online && !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    onClick = {
                        busy = true
                        scope.launch {
                            val m = SovereignClient.setDeviceDisplay(ctx, peerKey, off = !presence.displaysAsleep)
                            onStatusMessage(m)
                            onRefreshAll()
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(if (presence.displaysAsleep) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (presence.displaysAsleep) "Wake" else "Screen", maxLines = 1, softWrap = false)
                }

                FilledTonalButton(
                    enabled = online && !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    onClick = {
                        busy = true
                        scope.launch {
                            val m = SovereignClient.setDeviceMute(ctx, peerKey, muted = !presence.audioMuted)
                            onStatusMessage(m)
                            onRefreshAll()
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(if (presence.audioMuted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (presence.audioMuted) "Unmute" else "Mute", maxLines = 1, softWrap = false)
                }

                Button(
                    enabled = online && !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    onClick = {
                        busy = true
                        scope.launch {
                            val m = SovereignClient.setDeviceDisplayOffAndMute(ctx, peerKey, enable = !presence.sleepMode)
                            onStatusMessage(m)
                            onRefreshAll()
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1.15f),
                ) {
                    Text(if (presence.sleepMode) "Wake+Unm" else "Off+Mute", maxLines = 1, softWrap = false)
                }
            }

            // Secondary Controls + Device Shortcuts
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AssistChip(
                    enabled = online && !busy,
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.lockDevice(ctx, peerKey))
                            onRefreshAll()
                        }
                    },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null, Modifier.size(14.dp)) },
                    label = { Text("Lock") },
                )
                FilterChip(
                    selected = presence.paused,
                    enabled = online && !busy,
                    onClick = {
                        scope.launch {
                            onStatusMessage(SovereignClient.setDevicePresencePause(ctx, peerKey, pause = !presence.paused, minutes = 60))
                            onRefreshAll()
                        }
                    },
                    leadingIcon = { Icon(if (presence.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.size(14.dp)) },
                    label = { Text(if (presence.paused) "Resume BLE Lock" else "Pause Lock 1h") },
                )
                if (wolAvailable) {
                    AssistChip(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                val (_, msg) = HomelabApiClient.sendWakeOnLan(ctx, peerKey)
                                onStatusMessage(msg)
                                busy = false
                            }
                        },
                        leadingIcon = { Icon(Icons.Rounded.Bolt, null, Modifier.size(14.dp)) },
                        label = { Text("Wake on LAN") },
                    )
                }
                AssistChip(
                    enabled = online && !busy,
                    onClick = { confirmAction = "sleep" },
                    leadingIcon = { Icon(Icons.Rounded.Bedtime, null, Modifier.size(14.dp)) },
                    label = { Text("Sleep") },
                )
                AssistChip(
                    enabled = online && !busy,
                    onClick = { confirmAction = "shutdown" },
                    leadingIcon = { Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(14.dp), tint = if (online) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                    label = { Text("Shut Down", color = if (online) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                extraRow()
            }
        }
    }

    confirmAction?.let { act ->
        val isShutdown = act == "shutdown"
        val isMac = peerKey == "workstation-mac"
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            title = { Text(if (isShutdown) "Shut down $title?" else "Put $title to sleep?") },
            text = {
                val msg = when {
                    isShutdown && isMac ->
                        "This sends a full macOS shutdown to $title.\n\nNote: Apple Silicon powers off network interfaces during full shutdown, so Wake-on-LAN wakes it from Sleep only — you'll need the power button or lid to cold-boot it back up."
                    isShutdown ->
                        "This sends a full Windows shutdown (S5) to $title. Intel 2.5GbE S5 Wake-on-LAN is enabled, so you can boot it back up remotely from ZimaBoard."
                    isMac ->
                        "Puts $title into macOS Sleep (pmset sleepnow). You can wake it back up via Wake on LAN while plugged in (with macOS Wake for Network Access enabled)."
                    else ->
                        "Puts $title into S3 Sleep. You can wake it back up anytime using Wake on LAN via ZimaBoard."
                }
                Text(msg)
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmAction = null
                        busy = true
                        scope.launch {
                            val m = if (isShutdown) {
                                SovereignClient.shutdownDevice(ctx, peerKey)
                            } else {
                                SovereignClient.sleepDevice(ctx, peerKey)
                            }
                            onStatusMessage(m)
                            busy = false
                        }
                    },
                    colors = if (isShutdown) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else ButtonDefaults.buttonColors(),
                ) {
                    Text(if (isShutdown) "Shut Down" else "Sleep")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAction = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun StatusPill(text: String, active: Boolean, accent: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = if (active) 0.18f else 0.14f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}

private fun formatUptime(sec: Double): String {
    val s = sec.toLong().coerceAtLeast(0L)
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}
