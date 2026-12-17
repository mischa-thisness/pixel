package us.thisness.sovereigndeck.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.QuickAskActivity
import us.thisness.sovereigndeck.beacon.SleepToggleWidgetProvider
import us.thisness.sovereigndeck.data.DeckSnapshot
import us.thisness.sovereigndeck.data.FleetUltraSnapshot
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.HomelabApiClient
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.SonosUpnpClient
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.widgets.HomelabStackWidgetReceiver
import us.thisness.sovereigndeck.widgets.LifeOsWidgetReceiver
import us.thisness.sovereigndeck.widgets.MeshMonitorWidgetReceiver
import us.thisness.sovereigndeck.widgets.QuickAskWidgetReceiver
import us.thisness.sovereigndeck.widgets.RemoteDeckWidgetReceiver
import us.thisness.sovereigndeck.widgets.RoomLightsWidgetReceiver
import us.thisness.sovereigndeck.widgets.SmartPlugsWidgetReceiver
import us.thisness.sovereigndeck.widgets.SonosDeskWidgetReceiver
import us.thisness.sovereigndeck.widgets.WidgetRefresher

@Composable
fun HubModuleContent(
    snap: DeckSnapshot,
    onSnapUpdated: (DeckSnapshot) -> Unit,
    onRefreshAll: () -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var meshTokenInput by remember { mutableStateOf("") }
    var haUrlInput by remember { mutableStateOf(HomeAssistantClient.getUrl(ctx)) }
    var haTokenInput by remember { mutableStateOf("") }
    var stackUrlInput by remember { mutableStateOf(HomelabApiClient.getBaseUrl(ctx)) }
    var stackTokenInput by remember { mutableStateOf("") }
    var sonosIpInput by remember { mutableStateOf(SonosUpnpClient.getConfiguredIp(ctx)) }
    var rateInput by remember { mutableStateOf(HomeAssistantClient.getUtilityRate(ctx).toString()) }
    var circuitInput by remember { mutableStateOf(HomeAssistantClient.getCircuitLimit(ctx).toInt().toString()) }
    var advancedExpanded by remember { mutableStateOf(false) }

    // Local Native Antigravity (embedded libagy.so inside SovereignDeck)
    var agyStatusJson by remember { mutableStateOf(DeskBeaconService.getAgyManager()?.getStatusJson()) }
    var agyAuthCodeInput by remember { mutableStateOf("") }
    var agyPromptInput by remember { mutableStateOf("") }
    var agyPromptOutput by remember { mutableStateOf("") }
    var agyBusy by remember { mutableStateOf(false) }

    // 4-Node Ultra Fleet Switcher state
    var fleetUltra by remember { mutableStateOf(FleetUltraSnapshot()) }
    var fleetBusy by remember { mutableStateOf(false) }

    fun refreshAgyStatus() {
        agyStatusJson = DeskBeaconService.getAgyManager()?.getStatusJson()
    }

    LaunchedEffect(Unit, snap.lastSyncMs) {
        refreshAgyStatus()
        if (agyStatusJson?.optBoolean("authenticated", false) != true) {
            withContext(Dispatchers.IO) {
                DeskBeaconService.getAgyManager()?.onServiceUnlockedOrTick()
            }
            kotlinx.coroutines.delay(1200L)
            refreshAgyStatus()
        }
        if (!fleetUltra.loaded) {
            fleetUltra = SovereignClient.fetchFleetUltraStatus(ctx)
        }
    }

    val agyVer = agyStatusJson?.optString("version", "").orEmpty().ifBlank { "detecting..." }
    val agyBinOk = agyStatusJson?.optBoolean("binary_present", false) == true
    val agyAuthed = agyStatusJson?.optBoolean("authenticated", false) == true
    val agyRunning = agyStatusJson?.optBoolean("daemon_running", false) == true
    val agyAuthUrl = agyStatusJson?.optString("pending_auth_url", "").orEmpty()
    val agyLastErr = agyStatusJson?.optString("last_error", "").orEmpty()
    val agyAccount = agyStatusJson?.optString("account", "").orEmpty()
    val agyWeeklyPct = if (agyStatusJson?.has("weekly_left_pct") == true) agyStatusJson?.optDouble("weekly_left_pct", -1.0) ?: -1.0 else -1.0

    fun pinWidget(receiverClass: Class<*>, name: String) {
        val awm = AppWidgetManager.getInstance(ctx)
        val provider = ComponentName(ctx, receiverClass)
        if (awm.isRequestPinAppWidgetSupported) {
            awm.requestPinAppWidget(provider, null, null)
        } else {
            Toast.makeText(ctx, "Long-press home screen -> Widgets -> $name", Toast.LENGTH_LONG).show()
        }
    }

    // ==================== NATIVE ANTIGRAVITY (ON-DEVICE EMBEDDED CLI) ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Native Antigravity (${MeshStateStore.getSelfPeerName(ctx)})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = buildString {
                            if (agyBinOk) append("Embedded CLI v$agyVer") else append("Embedded binary missing")
                            if (agyAccount.isNotBlank()) append(" · $agyAccount")
                            if (agyWeeklyPct >= 0.0) append(" · 7D ${agyWeeklyPct.toInt()}%")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = when {
                        agyRunning -> "ACTIVE"
                        agyAuthed -> "READY"
                        agyBinOk -> "SIGN IN"
                        else -> "MISSING"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        agyRunning -> MaterialTheme.colorScheme.primary
                        agyAuthed -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.error
                    },
                    fontWeight = FontWeight.Bold,
                )
            }

            if (agyLastErr.isNotBlank() && !agyRunning) {
                Text(
                    text = "Status: $agyLastErr",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!agyAuthed) {
                    Button(
                        onClick = {
                            if (agyBusy) return@Button
                            agyBusy = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    DeskBeaconService.getAgyManager()?.startAuthFlowSync()
                                }
                                refreshAgyStatus()
                                val url = res?.optString("auth_url", "").orEmpty()
                                if (url.isNotBlank()) {
                                    try {
                                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    } catch (_: Exception) {}
                                    onStatusMessage("Opened Google sign-in — paste code below")
                                } else {
                                    onStatusMessage("Auth started; refresh status")
                                }
                                agyBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (agyBusy) "Starting..." else "Sign In")
                    }
                } else {
                    Button(
                        onClick = {
                            if (agyBusy) return@Button
                            agyBusy = true
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val mgr = DeskBeaconService.getAgyManager()
                                    if (agyRunning) mgr?.stopDaemonSync() else mgr?.startDaemonSync()
                                }
                                refreshAgyStatus()
                                onStatusMessage(if (agyRunning) "Stopped local daemon" else "Started local daemon")
                                agyBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (agyRunning) "Stop" else "Start")
                    }
                    OutlinedButton(
                        onClick = {
                            if (agyBusy) return@OutlinedButton
                            agyBusy = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    DeskBeaconService.getAgyManager()?.switchAccountStartSync()
                                }
                                refreshAgyStatus()
                                val url = res?.optString("auth_url", "").orEmpty()
                                if (url.isNotBlank()) {
                                    try {
                                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    } catch (_: Exception) {}
                                    onStatusMessage("Logged out — pick account & paste code below")
                                } else {
                                    onStatusMessage("Logged out — tap Sign In")
                                }
                                agyBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (agyBusy) "Switching..." else "Switch Acct")
                    }
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val mgr = DeskBeaconService.getAgyManager()
                                mgr?.checkAuthStatusSync()
                                mgr?.refreshUsageSync()
                            }
                            refreshAgyStatus()
                        }
                    },
                ) {
                    Text("Sync")
                }
            }

            if (agyAuthUrl.isNotBlank() && !agyAuthed) {
                OutlinedTextField(
                    value = agyAuthCodeInput,
                    onValueChange = { agyAuthCodeInput = it },
                    label = { Text("Paste Google Auth Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (agyBusy || agyAuthCodeInput.isBlank()) return@Button
                        agyBusy = true
                        val code = agyAuthCodeInput.trim()
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                DeskBeaconService.getAgyManager()?.submitAuthCodeSync(code)
                            }
                            refreshAgyStatus()
                            if (res?.optBoolean("ok") == true) {
                                agyAuthCodeInput = ""
                                onStatusMessage("On-device Antigravity signed in & active!")
                            } else {
                                onStatusMessage("Auth failed: ${res?.optString("error", "retry")}")
                            }
                            agyBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Complete Sign-In")
                }
            }

            if (agyAuthed) {
                Button(
                    onClick = {
                        ctx.startActivity(Intent(ctx, us.thisness.sovereigndeck.AntigravityAgentActivity::class.java).putExtra("peer", "pixel"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open Antigravity Agent Studio")
                }
                OutlinedTextField(
                    value = agyPromptInput,
                    onValueChange = { agyPromptInput = it },
                    label = { Text("Run local agy prompt on Pixel") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (agyBusy || agyPromptInput.isBlank()) return@Button
                        agyBusy = true
                        val q = agyPromptInput.trim()
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                DeskBeaconService.getAgyManager()?.runPromptSync(q, "", 90, "")
                            }
                            val out = res?.optString("stdout", "").orEmpty().ifBlank { res?.optString("stderr", "").orEmpty() }
                            agyPromptOutput = out.take(800)
                            agyBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (agyBusy) "Running on Pixel..." else "Run on Pixel")
                }
                if (agyPromptOutput.isNotBlank()) {
                    Text(
                        text = agyPromptOutput,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    // ==================== ULTRA ACCOUNT FLEET & NANO HUD SWITCHER ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Ultra Fleet & Nano HUD", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = buildString {
                            if (!fleetUltra.loaded) {
                                append(fleetUltra.error.ifBlank { "Tap Sync to probe 4-node Ultra quotas" })
                            } else {
                                append(if (fleetUltra.aligned) "4-node fleet aligned" else "Split accounts across nodes")
                                if (fleetUltra.gcloudConfig.isNotBlank()) {
                                    append(" · gcloud: ${fleetUltra.gcloudConfig}")
                                    if (fleetUltra.gcloudBadge.isNotBlank()) append(" [${fleetUltra.gcloudBadge}]")
                                }
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = when {
                        !fleetUltra.loaded -> "—"
                        !fleetUltra.aligned -> "SPLIT"
                        fleetUltra.activeSlots.contains("secondary") -> "ULTRA 2"
                        fleetUltra.activeSlots.contains("primary") -> "ULTRA 1"
                        else -> "ACTIVE"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        !fleetUltra.aligned -> MaterialTheme.colorScheme.error
                        fleetUltra.activeSlots.contains("secondary") -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.primary
                    },
                )
            }

            if (fleetUltra.nodes.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fleetUltra.nodes.forEach { n ->
                        val shortName = when (MeshStateStore.normalizePeerKey(n.name, ctx)) {
                            "workstation-win" -> MeshStateStore.getWinPeerName(ctx).take(10)
                            "workstation-mac" -> MeshStateStore.getMacPeerName(ctx).take(10)
                            "homelab-host" -> MeshStateStore.getServerPeerName(ctx).take(10)
                            else -> MeshStateStore.getSelfPeerName(ctx).take(10)
                        }
                        val pctTxt = n.weeklyPct?.let { "${it.toInt()}%" } ?: if (n.ok) "—" else "off"
                        Card(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    n.reserveWarn -> MaterialTheme.colorScheme.errorContainer
                                    n.badge == "U2" -> MaterialTheme.colorScheme.tertiaryContainer
                                    n.ok && n.authenticated -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                    else -> MaterialTheme.colorScheme.surfaceContainer
                                },
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(shortName, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                                Text("${n.badge} · $pctTxt", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !fleetBusy,
                    onClick = {
                        fleetBusy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                DeskBeaconService.getAgyManager()?.switchAccountStartSync()
                            }
                            refreshAgyStatus()
                            val url = res?.optString("auth_url", "").orEmpty()
                            if (url.isNotBlank()) {
                                try {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (_: Exception) {}
                                onStatusMessage("Opened Google OAuth — paste code above")
                            } else {
                                onStatusMessage("Switched to sign-in state")
                            }
                            fleetBusy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Flip Pixel", maxLines = 1)
                }
                OutlinedButton(
                    enabled = !fleetBusy,
                    onClick = {
                        fleetBusy = true
                        scope.launch {
                            val (_, msg) = SovereignClient.runUltraSwitchOnLegion(ctx, "refresh-hud")
                            fleetUltra = SovereignClient.fetchFleetUltraStatus(ctx)
                            onStatusMessage("Nano HUD refreshed · $msg")
                            fleetBusy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (fleetBusy) "Sync…" else "Flip Nano HUD", maxLines = 1)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !fleetBusy,
                    onClick = {
                        fleetBusy = true
                        scope.launch {
                            val (_, msg) = SovereignClient.runUltraSwitchOnLegion(ctx, "cloud --target primary")
                            fleetUltra = SovereignClient.fetchFleetUltraStatus(ctx)
                            onStatusMessage(msg)
                            fleetBusy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("GCloud U1", maxLines = 1)
                }
                OutlinedButton(
                    enabled = !fleetBusy,
                    onClick = {
                        fleetBusy = true
                        scope.launch {
                            val (_, msg) = SovereignClient.runUltraSwitchOnLegion(ctx, "cloud --target secondary")
                            fleetUltra = SovereignClient.fetchFleetUltraStatus(ctx)
                            onStatusMessage(msg)
                            fleetBusy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("GCloud U2", maxLines = 1)
                }
                OutlinedButton(
                    enabled = !fleetBusy,
                    onClick = {
                        fleetBusy = true
                        scope.launch {
                            fleetUltra = SovereignClient.fetchFleetUltraStatus(ctx)
                            refreshAgyStatus()
                            onStatusMessage("4-node Ultra status synced")
                            fleetBusy = false
                        }
                    },
                ) {
                    Text("Sync")
                }
            }
        }
    }

    // ==================== PEER ACTIVITY MONITOR (CLEARLY EXPLAINED) ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Peer Activity Monitor", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Live Antigravity jobs, remote commands & SSH sessions across your mesh peers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = if (snap.totalActiveJobs > 0) "${snap.totalActiveJobs} Running" else "Idle",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (snap.totalActiveJobs > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (snap.totalActiveJobs > 0 && snap.runningJobId.isNotBlank()) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "▶ ${snap.runningJobPeer} · ${snap.runningJobId}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            Text(
                                text = snap.runningJobSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    val m = SovereignClient.cancelActiveJob(ctx)
                                    onSnapUpdated(MeshStateStore.read(ctx))
                                    WidgetRefresher.updateAllWidgets(ctx)
                                    onStatusMessage(m)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Icon(Icons.Rounded.Stop, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Kill")
                        }
                    }
                }
            }

            if (snap.recentMeshEvents.isNotEmpty()) {
                HorizontalDivider()
                snap.recentMeshEvents.take(6).forEach { ev ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = "${ev.sourcePeer} → ${ev.targetPeer}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "${ev.category} · ${ev.status.uppercase()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = ev.summary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 4-Node Mesh Status Summary Strip
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val pList = listOf(
                    Triple(MeshStateStore.getMacPeerName(ctx).take(10), snap.mbookOnline, if (snap.mbookRttMs > 0) "${snap.mbookRttMs}ms" else "—"),
                    Triple(MeshStateStore.getWinPeerName(ctx).take(10), snap.legionOnline, if (snap.legionRttMs > 0) "${snap.legionRttMs}ms" else "—"),
                    Triple(MeshStateStore.getServerPeerName(ctx).take(10), snap.zimaOnline, if (snap.zimaRttMs > 0) "${snap.zimaRttMs}ms" else "—"),
                    Triple(MeshStateStore.getSelfPeerName(ctx).take(10), agyAuthed, if (agyRunning) "AGY" else "Idle"),
                )
                pList.forEach { (label, up, sub) ->
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (up) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else MaterialTheme.colorScheme.surfaceContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = (if (up) "● " else "○ ") + label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                            Text(
                                text = if (up) sub else "off",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    ctx.startActivity(Intent(ctx, QuickAskActivity::class.java).putExtra("peer", snap.lastAskPeer))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Ask Antigravity (4-Node Mesh)")
            }
        }
    }

    // ==================== HOME SCREEN WIDGETS & QUICK SETTINGS GALLERY ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Pin Homelab Widgets to Home Screen",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                "9 Material You home-screen widgets — plus 7 Quick Settings Tiles in your pull-down shade (Antigravity, Screen Agent Orb, Room Lights, Display Off & Mute, BookCast, Mac Virtual, Mac Res).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            WidgetPinRow("Life & Standing Intents (4×2)", "Live P0/overdue tasks, Cortex Dots & 1-tap Voice", Icons.Rounded.AutoAwesome) {
                pinWidget(LifeOsWidgetReceiver::class.java, "Life & Standing Intents")
            }
            WidgetPinRow("Homelab Stack (4×2)", "WAN RTT, Zima/Slate °C, AdGuard 5m Pause & WoL", Icons.Rounded.Router) {
                pinWidget(HomelabStackWidgetReceiver::class.java, "Homelab Stack")
            }
            WidgetPinRow("Room Lights (4×2)", "Scenes, room toggles & live Watts", Icons.Rounded.Lightbulb) {
                pinWidget(RoomLightsWidgetReceiver::class.java, "Room Lights")
            }
            WidgetPinRow("Smart Plugs & Power (4×2)", "Live wattage, plug toggles & Vampire Off", Icons.Rounded.Bolt) {
                pinWidget(SmartPlugsWidgetReceiver::class.java, "Smart Plugs & Power")
            }
            WidgetPinRow("Display Off & Mute (2×1)", "1-tap desk screen off & mute toggle", Icons.Rounded.DarkMode) {
                pinWidget(SleepToggleWidgetProvider::class.java, "Display Off & Mute")
            }
            WidgetPinRow("Sonos Beam & Desk Audio (4×2)", "Direct LAN UPnP volume, mute, EQ & AirPods", Icons.Rounded.Speaker) {
                pinWidget(SonosDeskWidgetReceiver::class.java, "Sonos Beam & Desk Audio")
            }
            WidgetPinRow("Homelab Remote Deck (4×2)", "BookCast, Artemis, Virtual 20:9, Res & Wake", Icons.Rounded.Computer) {
                pinWidget(RemoteDeckWidgetReceiver::class.java, "Homelab Remote Deck")
            }
            WidgetPinRow("Ask Antigravity Bar (4×1)", "Text & voice prompt to Mac, PC, homelab host, or Pixel", Icons.Rounded.AutoAwesome) {
                pinWidget(QuickAskWidgetReceiver::class.java, "Ask Antigravity Bar")
            }
            WidgetPinRow("Peer Activity Monitor (4×2)", "Live remote jobs, SSH count & 1-tap Kill", Icons.Rounded.MonitorHeart) {
                pinWidget(MeshMonitorWidgetReceiver::class.java, "Peer Activity Monitor")
            }
        }
    }

    // ==================== COLLAPSIBLE ADVANCED SETTINGS ====================
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { advancedExpanded = !advancedExpanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Settings, null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text("Advanced Settings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Endpoints, provisioned tokens & electricity rate",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "Toggle Advanced Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = advancedExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    OutlinedTextField(
                        value = stackUrlInput,
                        onValueChange = { stackUrlInput = it },
                        label = { Text("ZimaBoard Always-On API URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = stackTokenInput,
                        onValueChange = { stackTokenInput = it },
                        label = { Text(if (HomelabApiClient.getToken(ctx).isNotEmpty()) "ZimaBoard API Token (Provisioned ✓)" else "ZimaBoard API Token") },
                        placeholder = { Text("Leave blank to keep existing token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = haUrlInput,
                        onValueChange = { haUrlInput = it },
                        label = { Text("Home Assistant URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = haTokenInput,
                        onValueChange = { haTokenInput = it },
                        label = { Text(if (HomeAssistantClient.getToken(ctx).isNotEmpty()) "Home Assistant Token (Provisioned ✓)" else "Home Assistant Long-Lived Token") },
                        placeholder = { Text("Leave blank to keep existing token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = meshTokenInput,
                        onValueChange = { meshTokenInput = it },
                        label = { Text(if (snap.hasToken) "Peer Mesh Token (Provisioned ✓)" else "Peer Mesh Token") },
                        placeholder = { Text("Leave blank to keep existing token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = sonosIpInput,
                        onValueChange = { sonosIpInput = it },
                        label = { Text("Sonos Beam LAN IP") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = rateInput,
                            onValueChange = { rateInput = it },
                            label = { Text("Rate ($/kWh)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = circuitInput,
                            onValueChange = { circuitInput = it },
                            label = { Text("Circuit (W)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Button(
                        onClick = {
                            HomelabApiClient.saveConfig(
                                ctx,
                                stackUrlInput.trim().ifBlank { null },
                                stackTokenInput.trim().ifBlank { null },
                            )
                            HomeAssistantClient.saveConfig(
                                ctx,
                                haUrlInput.trim().ifBlank { null },
                                haTokenInput.trim().ifBlank { null },
                            )
                            if (meshTokenInput.isNotBlank()) {
                                MeshStateStore.saveToken(ctx, meshTokenInput.trim())
                            }
                            if (sonosIpInput.isNotBlank()) {
                                SonosUpnpClient.saveConfiguredIp(ctx, sonosIpInput.trim())
                            }
                            rateInput.toDoubleOrNull()?.let { HomeAssistantClient.setUtilityRate(ctx, it) }
                            circuitInput.toDoubleOrNull()?.let { HomeAssistantClient.setCircuitLimit(ctx, it) }
                            haTokenInput = ""
                            meshTokenInput = ""
                            stackTokenInput = ""
                            onStatusMessage("Settings saved · Syncing…")
                            onRefreshAll()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Save Settings & Sync")
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPinRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onPin: () -> Unit,
) {
    Button(onClick = onPin, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.labelSmall)
        }
        Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, null, Modifier.size(18.dp))
    }
}
