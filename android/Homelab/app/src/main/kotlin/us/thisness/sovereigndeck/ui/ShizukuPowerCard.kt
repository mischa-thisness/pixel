package us.thisness.sovereigndeck.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import us.thisness.sovereigndeck.bus.EventBusPrefs
import us.thisness.sovereigndeck.overlay.ScreenAgentOverlayService
import us.thisness.sovereigndeck.shizuku.ShizukuManager
import java.util.Locale

private data class BloatItemUi(
    val pkg: String,
    val label: String,
    val installed: Boolean,
    val frozen: Boolean,
)

private data class DownloadApkUi(
    val name: String,
    val bytes: Long,
)

const val LINUX_VM_SETUP_CMD = "bash /mnt/shared/Download/supercharge-pixel-linux.sh"

fun launchLinuxTerminal(ctx: Context): String {
    val pm = ctx.packageManager
    val launchIntent = pm.getLaunchIntentForPackage("com.android.virtualization.terminal")
        ?: Intent().apply {
            component = ComponentName(
                "com.android.virtualization.terminal",
                "com.android.virtualization.terminal.new2.ui.MainActivity",
            )
        }
    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        ctx.startActivity(launchIntent)
        "Opened Android 17 Debian Linux Terminal"
    }.getOrElse {
        "Enable Linux development environment in Developer Options first"
    }
}

fun triggerDriveSyncNow(ctx: Context, openMainInstead: Boolean = false): String {
    val intent = if (openMainInstead) {
        ctx.packageManager.getLaunchIntentForPackage("com.ttxapps.drivesync")
            ?: Intent().setComponent(ComponentName("com.ttxapps.drivesync", "com.ttxapps.autosync.app.MainActivity"))
    } else {
        Intent().setComponent(ComponentName("com.ttxapps.drivesync", "com.ttxapps.sync.app.SyncNowShortcutActivity"))
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        ctx.startActivity(intent)
        if (openMainInstead) "Opened DriveSync" else "Triggered DriveSync photo sync"
    }.getOrElse {
        "DriveSync not installed or unavailable"
    }
}

fun copyLinuxSetupCmd(ctx: Context): String {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Linux VM Setup", LINUX_VM_SETUP_CMD))
    return "Copied: $LINUX_VM_SETUP_CMD"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShizukuPowerCard(
    onStatusMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mgr = remember { ShizukuManager.get(ctx) }

    var statusJson by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var bloatExpanded by remember { mutableStateOf(false) }
    var apkExpanded by remember { mutableStateOf(false) }
    var orbRunning by remember { mutableStateOf(ScreenAgentOverlayService.isRunning()) }
    var otpMirrorOn by remember { mutableStateOf(EventBusPrefs.isOtpMirrorEnabled(ctx)) }
    var urgentLifeOn by remember { mutableStateOf(EventBusPrefs.isUrgentLifeEnabled(ctx)) }
    var lateDockOn by remember { mutableStateOf(EventBusPrefs.isLateNightDockEnabled(ctx)) }
    val listenerGranted = remember(statusJson) { EventBusPrefs.isListenerGranted(ctx) }

    fun refreshShizuku() {
        scope.launch {
            busy = true
            statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
            busy = false
        }
    }

    LaunchedEffect(Unit) { refreshShizuku() }

    val binderAlive = statusJson?.optBoolean("binder_alive", false) == true
    val permGranted = statusJson?.optBoolean("permission_granted", false) == true
    val serviceBound = statusJson?.optBoolean("service_bound", false) == true
    val uid = statusJson?.optInt("uid", -1) ?: -1
    val ready = binderAlive && permGranted && serviceBound

    val tunables = statusJson?.optJSONObject("tunables")
    val animScale = tunables?.optString("anim_scale", "0.5") ?: "0.5"
    val phantomGuard = tunables?.optBoolean("phantom_guard_enabled", false) == true
    val stayAwake = tunables?.optBoolean("stay_awake", false) == true
    val force120Hz = tunables?.optBoolean("force_120hz", false) == true

    val bloatItems = remember(statusJson) {
        val out = mutableListOf<BloatItemUi>()
        val arr: JSONArray? = statusJson?.optJSONArray("bloat")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optBoolean("installed", false)) {
                    out.add(
                        BloatItemUi(
                            pkg = o.optString("package"),
                            label = o.optString("label"),
                            installed = true,
                            frozen = o.optBoolean("frozen", false),
                        ),
                    )
                }
            }
        }
        out
    }

    val downloadApks = remember(statusJson) {
        val out = mutableListOf<DownloadApkUi>()
        val arr: JSONArray? = statusJson?.optJSONArray("download_apks")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(DownloadApkUi(name = o.optString("name"), bytes = o.optLong("bytes", 0L)))
            }
        }
        out
    }

    val frozenCount = bloatItems.count { it.frozen }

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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Security, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(
                            "Pixel Power · Shizuku & Linux VM",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = when {
                                ready -> "UID $uid (shell) active · Zero-root system control"
                                binderAlive && !permGranted -> "Shizuku running — tap Grant once for UID 2000"
                                else -> "Shizuku server stopped — start via ADB or Shizuku app"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = { refreshShizuku() }, enabled = !busy) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Shizuku")
                }
            }

            // Status badge row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = (if (ready) Color(0xFF4CDF7A) else if (binderAlive) Color(0xFFFFB84D) else MaterialTheme.colorScheme.error).copy(alpha = 0.16f),
                ) {
                    Text(
                        text = when {
                            ready -> "UID $uid READY"
                            binderAlive && !permGranted -> "GRANT NEEDED"
                            binderAlive -> "BINDING…"
                            else -> "OFFLINE"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (ready) Color(0xFF4CDF7A) else if (binderAlive) Color(0xFFFFB84D) else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                if (binderAlive && !permGranted) {
                    Button(
                        onClick = {
                            mgr.requestPermission()
                            onStatusMessage("Approve Shizuku dialog -> Allow all the time")
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("Grant Shizuku UID 2000", fontWeight = FontWeight.Bold)
                    }
                } else if (!binderAlive) {
                    OutlinedButton(
                        onClick = {
                            val launch = ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                            if (launch != null) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { ctx.startActivity(launch) }
                            } else {
                                onStatusMessage("Shizuku app not installed")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("Open Shizuku")
                    }
                }
            }

            // ==================== LINUX VM & DRIVESYNC QUICK LAUNCHERS ====================
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AssistChip(
                    onClick = { onStatusMessage(launchLinuxTerminal(ctx)) },
                    leadingIcon = { Icon(Icons.Rounded.Terminal, null, Modifier.size(15.dp)) },
                    label = { Text("Debian Linux VM") },
                )
                AssistChip(
                    onClick = { onStatusMessage(copyLinuxSetupCmd(ctx)) },
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(15.dp)) },
                    label = { Text("Copy VM Setup Cmd") },
                )
                AssistChip(
                    onClick = { onStatusMessage(triggerDriveSyncNow(ctx, openMainInstead = false)) },
                    leadingIcon = { Icon(Icons.Rounded.CloudSync, null, Modifier.size(15.dp)) },
                    label = { Text("Sync Photos Now") },
                )
                AssistChip(
                    onClick = { onStatusMessage(triggerDriveSyncNow(ctx, openMainInstead = true)) },
                    leadingIcon = { Icon(Icons.Rounded.Android, null, Modifier.size(15.dp)) },
                    label = { Text("Open DriveSync") },
                )
            }

            // ==================== UID 2000 PRIVILEGED CONTROLS ====================
            if (ready) {
                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = withContext(Dispatchers.IO) { mgr.grantSovereignPermissions() }
                                onStatusMessage(
                                    if (res.optBoolean("ok")) "Granted Sovereign Stack permissions & Doze whitelist"
                                    else "Grant error: ${res.optString("error")}",
                                )
                                statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Grant Stack Perms", maxLines = 1)
                    }

                    FilledTonalButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = withContext(Dispatchers.IO) { mgr.enablePhantomGuard() }
                                onStatusMessage(
                                    if (res.optBoolean("ok")) "Phantom Process Killer disabled"
                                    else "Error: ${res.optString("error")}",
                                )
                                statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Bolt, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (phantomGuard) "Phantom Guard ✓" else "Phantom Guard", maxLines = 1)
                    }
                }

                // Speed & display tunables
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf("0.0" to "Anim 0x", "0.5" to "Anim 0.5x", "1.0" to "Anim 1x").forEach { (sc, lbl) ->
                        val active = animScale == sc || (sc == "0.0" && animScale == "0") || (sc == "1.0" && animScale == "1")
                        FilterChip(
                            selected = active,
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    withContext(Dispatchers.IO) { mgr.setAnimationScale(sc) }
                                    statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
                                    onStatusMessage("Animation scale -> ${sc}x")
                                    busy = false
                                }
                            },
                            leadingIcon = { Icon(Icons.Rounded.Speed, null, Modifier.size(14.dp)) },
                            label = { Text(lbl) },
                        )
                    }

                    FilterChip(
                        selected = force120Hz,
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val next = !force120Hz
                                withContext(Dispatchers.IO) { mgr.setForce120Hz(next) }
                                statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
                                onStatusMessage(if (next) "Forced 120Hz peak refresh" else "Restored adaptive refresh")
                                busy = false
                            }
                        },
                        label = { Text(if (force120Hz) "120Hz Peak ON" else "120Hz Peak") },
                    )

                    FilterChip(
                        selected = stayAwake,
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val next = !stayAwake
                                withContext(Dispatchers.IO) { mgr.setStayAwake(next) }
                                statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
                                onStatusMessage(if (next) "Stay Awake while charging ON" else "Stay Awake OFF")
                                busy = false
                            }
                        },
                        label = { Text(if (stayAwake) "Stay Awake ON" else "Stay Awake") },
                    )
                }

                // ==================== 1-TAP SILENT APK DEPLOYER ====================
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.InstallMobile, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(
                            "1-Tap APK Deploy (/Download · ${downloadApks.size})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(onClick = { apkExpanded = !apkExpanded }) {
                        Icon(if (apkExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = "Toggle APKs")
                    }
                }

                AnimatedVisibility(visible = apkExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (downloadApks.isEmpty()) {
                            Text(
                                "Drop any .apk in /sdcard/Download to install silently with auto-granted permissions.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            downloadApks.forEach { apk ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(apk.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            String.format(Locale.US, "%.1f MB", apk.bytes / (1024.0 * 1024.0)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    FilledTonalButton(
                                        enabled = !busy,
                                        onClick = {
                                            scope.launch {
                                                busy = true
                                                onStatusMessage("Installing ${apk.name} via UID 2000…")
                                                val res = withContext(Dispatchers.IO) { mgr.installApkFromDownloads(apk.name) }
                                                onStatusMessage(
                                                    if (res.optBoolean("ok")) "Installed ${apk.name} (permissions granted)"
                                                    else "Install failed: ${res.optString("stderr", res.optString("error"))}",
                                                )
                                                busy = false
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp),
                                    ) {
                                        Text("Install")
                                    }
                                }
                            }
                        }
                    }
                }

                // ==================== PIXEL SUPERPOWERS (ORB, QUICK TAP & EVENT BUS) ====================
                HorizontalDivider()
                Text(
                    "Vision Orb, Quick Tap & Event Bus",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            val msg = ScreenAgentOverlayService.toggle(ctx)
                            orbRunning = ScreenAgentOverlayService.isRunning()
                            onStatusMessage(msg)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (orbRunning) "Hide Screen Orb" else "Show Screen Orb", maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = withContext(Dispatchers.IO) { mgr.configureQuickTapVoice(true) }
                                onStatusMessage(
                                    if (res.optBoolean("ok")) "Quick Tap (double-tap back) → Antigravity Voice!"
                                    else "Quick Tap failed: ${res.optString("error")}",
                                )
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Bind Quick Tap", maxLines = 1)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("2FA OTP → Legion/Mac Clipboard", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        Text(
                            if (listenerGranted) "Listener active · ${EventBusPrefs.otpCount(ctx)} mirrored"
                            else "Tap 'Grant All Stack Perms' to enable listener",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = otpMirrorOn,
                        onCheckedChange = {
                            otpMirrorOn = it
                            EventBusPrefs.setOtpMirrorEnabled(ctx, it)
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Urgent Alerts → Life Capture", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        Text(
                            "Auto-logs urgent notices/deadlines to homelab host (${EventBusPrefs.lifeCount(ctx)} saved)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = urgentLifeOn,
                        onCheckedChange = {
                            urgentLifeOn = it
                            EventBusPrefs.setUrgentLifeEnabled(ctx, it)
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Late-Night Dock → Wind Down", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        Text(
                            "Wireless dock between 11 PM–6 AM triggers lights + Bedtime",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = lateDockOn,
                        onCheckedChange = {
                            lateDockOn = it
                            EventBusPrefs.setLateNightDockEnabled(ctx, it)
                        },
                    )
                }

                // ==================== REVERSIBLE SAFE BLOAT FREEZER ====================
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Safe Bloat Freezer ($frozenCount/${bloatItems.size} frozen)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(onClick = { bloatExpanded = !bloatExpanded }) {
                        Icon(if (bloatExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = "Toggle Bloat")
                    }
                }

                AnimatedVisibility(visible = bloatExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "100% reversible pm disable-user (never touches Play Services, Wallet, Camera, or RCS).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        bloatItems.forEach { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                    Text(item.pkg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = item.frozen,
                                    enabled = !busy,
                                    onCheckedChange = { wantFreeze ->
                                        scope.launch {
                                            busy = true
                                            val res = withContext(Dispatchers.IO) { mgr.setPackageFrozen(item.pkg, wantFreeze) }
                                            statusJson = withContext(Dispatchers.IO) { mgr.getStatusJson() }
                                            onStatusMessage(
                                                if (res.optBoolean("ok")) {
                                                    if (wantFreeze) "Froze ${item.label}" else "Restored ${item.label}"
                                                } else "Failed: ${res.optString("error")}",
                                            )
                                            busy = false
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
