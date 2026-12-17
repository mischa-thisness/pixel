package us.thisness.sovereigndeck.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.data.HomelabApiClient
import us.thisness.sovereigndeck.data.HomelabStackSnapshot
import us.thisness.sovereigndeck.data.PingHop
import us.thisness.sovereigndeck.data.PveGuest
import us.thisness.sovereigndeck.data.WanTestResult
import us.thisness.sovereigndeck.widgets.WidgetRefresher
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StackModuleContent(
    stack: HomelabStackSnapshot,
    onStackUpdated: (HomelabStackSnapshot) -> Unit,
    onStatusMessage: (String) -> Unit,
    onJumpToHub: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var testingWan by remember { mutableStateOf(false) }
    var wanTest by remember { mutableStateOf<WanTestResult?>(null) }
    var adguardBusy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var guestPendingRestart by remember { mutableStateOf<PveGuest?>(null) }

    fun forceRefresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            val fresh = HomelabApiClient.fetchStatus(ctx, force = true)
            onStackUpdated(fresh)
            WidgetRefresher.updateAllWidgets(ctx)
            refreshing = false
        }
    }

    if (!stack.configured) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Always-On ZimaBoard API Not Configured", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Set your Homelab Mobile API URL (e.g. http://<homelab-ip>:18443) and token under Hub → Advanced Settings for 24/7 WAN, hypervisor, AdGuard, AP, NanoKVM, and Wake-on-LAN control.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onJumpToHub) { Text("Open Hub Settings") }
            }
        }
        return
    }

    // ==================== 1. WAN & UPSTREAM CABLE INTERNET (VIA EERO) ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (stack.wan.online || !stack.online) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Public, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Cable Internet & Eero WAN", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = buildString {
                                append(if (stack.wan.linkSpeedMbps > 0) "${stack.wan.linkSpeedMbps} Mbps link" else "eth0 WAN")
                                if (stack.wan.publicIp.isNotBlank()) append(" · ${stack.wan.publicIp}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StackBadge(
                    text = when {
                        !stack.online -> "STALE"
                        stack.wan.online -> "ONLINE"
                        else -> "OFFLINE"
                    },
                    accent = when {
                        !stack.online -> Color(0xFFFFB84D)
                        stack.wan.online -> Color(0xFF4CDF7A)
                        else -> MaterialTheme.colorScheme.error
                    },
                )
            }

            if (stack.error.isNotBlank() && !stack.online) {
                Text(stack.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            // 3-Hop Visual Path: Eero -> Cable Modem -> ISP (1.1.1.1)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HopNode(title = "Eero GW", hop = stack.wan.eero, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    HopNode(title = "Modem", hop = stack.wan.modem, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    HopNode(title = "ISP 1.1.1.1", hop = stack.wan.isp, modifier = Modifier.weight(1f))
                }
            }

            // Live Throughput + Flows
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile(
                    label = "WAN Live",
                    value = String.format(Locale.US, "↓%.1f  ↑%.1f", stack.wan.rxMbps, stack.wan.txMbps),
                    sub = "Mbps (nic4)",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Session",
                    value = String.format(Locale.US, "%.1f / %.1f GB", stack.wan.rxGb, stack.wan.txGb),
                    sub = "RX / TX",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Flows",
                    value = "${stack.wan.flows}",
                    sub = "/ ${stack.wan.flowsMax / 1000}k",
                    modifier = Modifier.weight(0.75f),
                )
            }

            // On-Demand WAN Test + Force Refresh
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !testingWan,
                    onClick = {
                        testingWan = true
                        scope.launch {
                            val res = HomelabApiClient.runWanTest(ctx)
                            wanTest = res
                            testingWan = false
                            if (res.ok) {
                                onStatusMessage(String.format(Locale.US, "WAN %.1f Mbps · ISP %.1fms", res.downloadMbps, res.cloudflare.avgMs))
                            } else {
                                onStatusMessage(res.error)
                            }
                        }
                    },
                    modifier = Modifier.weight(1.3f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    if (testingWan) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Testing WAN…")
                    } else {
                        Icon(Icons.Rounded.Speed, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Test WAN Speed", fontWeight = FontWeight.Bold)
                    }
                }
                FilledTonalButton(
                    enabled = !refreshing,
                    onClick = { forceRefresh() },
                    modifier = Modifier.weight(0.85f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (refreshing) "Sync…" else "Sync")
                }
            }

            wanTest?.let { res ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (res.ok) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (res.ok) {
                            Text(
                                text = String.format(Locale.US, "Download Burst: %.1f Mbps (%.1f MB in %dms)", res.downloadMbps, res.downloadMb, res.downloadMs),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "Eero %.1fms · Modem %.1fms · CF %.1fms (±%.1fms, %.0f%% loss) · Q9 %.1fms",
                                    res.eero.avgMs, res.modem.avgMs, res.cloudflare.avgMs, res.cloudflare.jitterMs, res.cloudflare.lossPct, res.quad9.avgMs,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text("WAN test failed: ${res.error}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    // ==================== 2. ADGUARD HOME DNS CONTROL ====================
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
                    Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("AdGuard Home DNS", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (stack.adguard.online) {
                                String.format(Locale.US, "%,d queries · %.1f%% blocked · %.1f ms", stack.adguard.queries24h, stack.adguard.blockPct, stack.adguard.avgLatencyMs)
                            } else "Offline",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val pausedRemMin = (stack.adguard.disabledDurationS / 60).coerceAtLeast(1)
                StackBadge(
                    text = when {
                        !stack.adguard.online -> "OFFLINE"
                        stack.adguard.protectionEnabled -> "PROTECTED"
                        stack.adguard.disabledDurationS > 0 -> "PAUSED ${pausedRemMin}M"
                        else -> "PAUSED"
                    },
                    accent = when {
                        !stack.adguard.online -> MaterialTheme.colorScheme.outline
                        stack.adguard.protectionEnabled -> Color(0xFF4CDF7A)
                        else -> Color(0xFFFFB84D)
                    },
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stack.adguard.protectionEnabled) {
                    FilledTonalButton(
                        enabled = stack.adguard.online && !adguardBusy,
                        onClick = {
                            adguardBusy = true
                            scope.launch {
                                val (_, msg) = HomelabApiClient.setAdGuardProtection(ctx, enabled = false, durationMinutes = 5)
                                onStatusMessage(msg)
                                onStackUpdated(HomelabApiClient.fetchStatus(ctx, force = true))
                                WidgetRefresher.updateAllWidgets(ctx)
                                adguardBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Pause, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pause 5m", maxLines = 1)
                    }
                    FilledTonalButton(
                        enabled = stack.adguard.online && !adguardBusy,
                        onClick = {
                            adguardBusy = true
                            scope.launch {
                                val (_, msg) = HomelabApiClient.setAdGuardProtection(ctx, enabled = false, durationMinutes = 15)
                                onStatusMessage(msg)
                                onStackUpdated(HomelabApiClient.fetchStatus(ctx, force = true))
                                WidgetRefresher.updateAllWidgets(ctx)
                                adguardBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Pause, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pause 15m", maxLines = 1)
                    }
                } else {
                    Button(
                        enabled = stack.adguard.online && !adguardBusy,
                        onClick = {
                            adguardBusy = true
                            scope.launch {
                                val (_, msg) = HomelabApiClient.setAdGuardProtection(ctx, enabled = true)
                                onStatusMessage(msg)
                                onStackUpdated(HomelabApiClient.fetchStatus(ctx, force = true))
                                WidgetRefresher.updateAllWidgets(ctx)
                                adguardBusy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Resume AdGuard Protection", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // ==================== 3. ZIMABOARD 2 (PROXMOX VE + VMs/LXCs) ====================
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
                    Icon(Icons.Rounded.Memory, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("ZimaBoard 2 · Proxmox VE", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${stack.pve.ip} · Up ${formatStackUptime(stack.pve.uptimeS)} · Always-On 24/7",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StackBadge(
                    text = if (stack.pve.online) "UP" else "OFFLINE",
                    accent = if (stack.pve.online) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.error,
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile(
                    label = "CPU",
                    value = String.format(Locale.US, "%.0f°C", stack.pve.cpuTempC),
                    sub = String.format(Locale.US, "%.1f%% load", stack.pve.cpuPct),
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "2.5G NICs",
                    value = String.format(Locale.US, "%.0f°C", stack.pve.peakNicTempC),
                    sub = "Peak PHY",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "RAM",
                    value = String.format(Locale.US, "%.1f GB", stack.pve.memUsedGb),
                    sub = String.format(Locale.US, "/ %.0f GB", stack.pve.memTotalGb),
                    modifier = Modifier.weight(1f),
                )
            }

            LinearProgressIndicator(
                progress = { (stack.pve.memPct / 100.0).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
            )

            // Samsung 870 EVO 2TB SSD SMART Row
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Storage, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stack.pve.ssdModel.ifBlank { "2TB SSD (data-ssd)" },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "SMART %s · %d°C · %d%% life · %.1f TBW",
                                stack.pve.ssdHealth,
                                stack.pve.ssdTempC,
                                stack.pve.ssdWearPctRemaining.coerceAtLeast(0),
                                stack.pve.ssdTbwTb,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    StackBadge(
                        text = stack.pve.ssdHealth,
                        accent = if (stack.pve.ssdHealth == "PASSED") Color(0xFF4CDF7A) else MaterialTheme.colorScheme.error,
                    )
                }
            }

            // Always-On Host & Automated Backups Summary Row
            val mzb = stack.pve.mzima
            if (mzb.watchdogTotal > 0 || stack.pve.vzdumpBackups.isNotEmpty() || mzb.resticCount > 0) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val wdAllPass = mzb.watchdogTotal > 0 && mzb.watchdogFailing.isEmpty()
                    val detailParts = buildList {
                        if (mzb.watchdogTotal > 0) add("Watchdog ${mzb.watchdogPassed}/${mzb.watchdogTotal}")
                        if (mzb.syncAgeMin >= 0) add(if (mzb.syncOk) "Sync OK" else "Sync Warn")
                        if (mzb.resticCount > 0) add("Restic ${mzb.resticCount} (${mzb.resticLatestId})")
                        if (stack.pve.vzdumpBackups.isNotEmpty()) add("vzdump ${stack.pve.vzdumpBackups.size} zstd")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Always-On Host & Backups",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Text(
                                text = detailParts.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StackBadge(
                            text = if (wdAllPass) "${mzb.watchdogPassed}/${mzb.watchdogTotal}" else if (mzb.watchdogFailing.isNotEmpty()) "ALERT" else "ACTIVE",
                            accent = if (wdAllPass || mzb.watchdogFailing.isEmpty()) Color(0xFF4CDF7A) else Color(0xFFFFB84D),
                        )
                    }
                }
            }

            if (stack.pve.guests.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Text("Guests (VMs & LXCs)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                stack.pve.guests.forEach { guest ->
                    val extra = when (guest.vmid) {
                        100 -> if (stack.zima.tailscaleOnline) "OpenWrt · Tailscale ON" else "OpenWrt Router"
                        101 -> if (stack.pve.mediaExitNode.isNotBlank()) "Mullvad · ${stack.pve.mediaExitNode}" else "MediaHub LXC"
                        102 -> "Home Assistant OS"
                        103 -> "Always-On Antigravity · Watchdog · Sync"
                        else -> guest.type.uppercase()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (guest.status == "running") Color(0xFF4CDF7A) else MaterialTheme.colorScheme.error),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${guest.name} (${guest.vmid})",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = String.format(Locale.US, "%s · %.0f/%.0f MB", extra, guest.memMb, guest.maxMemMb),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (guest.restartable) {
                            OutlinedButton(
                                onClick = { guestPendingRestart = guest },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Icon(Icons.Rounded.RestartAlt, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Restart", style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            StackBadge(text = "CORE", accent = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }

    // ==================== 4. GL.iNET SLATE 7 WI-FI 7 MLO AP ====================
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
                    Icon(Icons.Rounded.Router, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("GL.iNet Slate 7 (Wi-Fi 7)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${stack.slate.ip} · ${if (stack.slate.mode == "ap") "Docked AP" else "Travel Router"} · v${stack.slate.firmware.ifBlank { "4.10" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StackBadge(
                    text = if (stack.slate.online) "${stack.slate.stationsTotal} CLIENTS" else "OFFLINE",
                    accent = if (stack.slate.online) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.error,
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile(
                    label = "TSENS",
                    value = String.format(Locale.US, "%.1f°C", stack.slate.peakTempC),
                    sub = "Fan ${stack.slate.fanCur}/${stack.slate.fanMax}",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Clients",
                    value = "${stack.slate.stations5g + stack.slate.stations2g} LAN",
                    sub = "${stack.slate.stationsIot} IoT VLAN 20",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "NAND",
                    value = String.format(Locale.US, "%.0f%%", stack.slate.overlayPct),
                    sub = "/overlay",
                    modifier = Modifier.weight(0.8f),
                )
            }

            stack.slate.pixelLink?.let { px ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.Wifi, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "This Pixel · ${px.band}${if (px.mlo) " · Wi-Fi 7 MLO" else ""}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "TX ${px.txRate} / RX ${px.rxRate} · ${px.rssiDbm} dBm · Ch ${px.channel} (${px.mode})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    // ==================== 5. NANOKVM-PRO & POSTURE / ALERTS ====================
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
                    Icon(Icons.Rounded.Monitor, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("NanoKVM-Pro Desk", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (stack.nano.online) {
                                val hdmi = if (stack.nano.hdmiWidth > 0) "${stack.nano.hdmiWidth}×${stack.nano.hdmiHeight}@${stack.nano.hdmiFps}Hz" else "No HDMI"
                                "${stack.nano.ip} · $hdmi · ${String.format(Locale.US, "%.0f°C", stack.nano.socTempC)} · HID ${stack.nano.hidState}"
                            } else "${stack.nano.ip} · Offline",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StackBadge(
                    text = if (stack.nano.online) "UP" else "OFF",
                    accent = if (stack.nano.online) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.outline,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.Security, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Homelab Posture & Alerts", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PostureChip("Security", stack.securityScore)
                PostureChip("Perf", stack.performanceScore)
                PostureChip("Reliability", stack.reliabilityScore)
            }

            if (stack.alerts.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp), tint = Color(0xFF4CDF7A))
                    Text(
                        "All ${stack.nodesOnline}/${stack.nodesTotal} nodes healthy · 0 active alerts",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                stack.alerts.forEach { a ->
                    val tint = when (a.severity) {
                        "critical" -> MaterialTheme.colorScheme.error
                        "warn" -> Color(0xFFFFB84D)
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tint.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                if (a.severity == "info") Icons.Rounded.Shield else Icons.Rounded.Warning,
                                null,
                                Modifier.size(16.dp),
                                tint = tint,
                            )
                            Column {
                                Text(a.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = tint)
                                Text(a.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    // Guarded Guest Restart Confirmation Dialog
    guestPendingRestart?.let { g ->
        AlertDialog(
            onDismissRequest = { guestPendingRestart = null },
            title = { Text("Restart ${g.name}?") },
            text = {
                Text("This will reboot Proxmox ${g.type.uppercase()} ${g.vmid} (${g.name}). Its services will pause briefly for ~20–40 seconds.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = g
                        guestPendingRestart = null
                        scope.launch {
                            val (_, msg) = HomelabApiClient.restartGuest(ctx, target.vmid)
                            onStatusMessage(msg)
                            onStackUpdated(HomelabApiClient.fetchStatus(ctx, force = true))
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Restart") }
            },
            dismissButton = {
                TextButton(onClick = { guestPendingRestart = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun HopNode(title: String, hop: PingHop, modifier: Modifier = Modifier) {
    val accent = when {
        !hop.reachable -> MaterialTheme.colorScheme.error
        hop.avgMs > 60.0 || hop.lossPct > 0.0 -> Color(0xFFFFB84D)
        else -> Color(0xFF4CDF7A)
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(accent))
            Text(title, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Text(
            text = if (hop.reachable) String.format(Locale.US, "%.1f ms", hop.avgMs) else "DOWN",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun MetricTile(label: String, value: String, sub: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun PostureChip(label: String, score: Int) {
    val accent = when {
        score >= 90 -> Color(0xFF4CDF7A)
        score >= 70 -> Color(0xFFFFB84D)
        else -> MaterialTheme.colorScheme.error
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.16f),
    ) {
        Text(
            text = "$label $score/100",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun StackBadge(text: String, accent: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.16f),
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

private fun formatStackUptime(sec: Long): String {
    val s = sec.coerceAtLeast(0L)
    val d = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    return when {
        d > 0 -> "${d}d ${h}h"
        h > 0 -> "${h}h ${m}m"
        else -> "${m}m"
    }
}
