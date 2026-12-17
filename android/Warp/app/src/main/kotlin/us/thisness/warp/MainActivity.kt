package us.thisness.warp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Brightness5
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val OledBlack = Color(0xFF000000)
private val OledSurface = Color(0xFF0C0D10)
private val OledSurfaceHigh = Color(0xFF151820)
private val OledBorder = Color(0xFF232833)
private val WarpCyan = Color(0xFF00E5FF)
private val WarpEmerald = Color(0xFF34D399)
private val WarpAmber = Color(0xFFFFB74D)
private val WarpRed = Color(0xFFFF5252)

private val WarpOledColorScheme = darkColorScheme(
    primary = WarpCyan,
    onPrimary = OledBlack,
    primaryContainer = Color(0xFF003640),
    onPrimaryContainer = Color(0xFFA8F5FF),
    secondary = WarpEmerald,
    onSecondary = OledBlack,
    secondaryContainer = Color(0xFF0C3326),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = WarpAmber,
    onTertiary = OledBlack,
    background = OledBlack,
    onBackground = Color(0xFFF3F5F8),
    surface = OledBlack,
    onSurface = Color(0xFFF3F5F8),
    surfaceContainer = OledSurface,
    surfaceContainerHigh = OledSurfaceHigh,
    surfaceVariant = Color(0xFF181C24),
    onSurfaceVariant = Color(0xFF9AA4B2),
    outline = OledBorder,
    outlineVariant = Color(0xFF1D222B),
    error = WarpRed,
    onError = OledBlack,
)

private enum class WarpTab(val label: String, val icon: ImageVector) {
    INPUTS("Inputs", Icons.Rounded.TouchApp),
    DISPLAYS("Displays", Icons.Rounded.DesktopWindows),
    SOUND("Sound", Icons.Rounded.Speaker),
    ROOM("Room", Icons.Rounded.Lightbulb),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
        )
        setContent {
            MaterialTheme(colorScheme = WarpOledColorScheme) {
                WarpApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WarpApp() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var selectedTab by remember { mutableStateOf(WarpTab.INPUTS) }
    var settings by remember { mutableStateOf(WarpPrefs.read(ctx)) }
    var peerStatus by remember { mutableStateOf(WarpPeerStatus()) }
    var sonosStatus by remember { mutableStateOf(SonosStatus()) }
    var roomSnap by remember { mutableStateOf(RoomSnapshot()) }
    var showSettings by remember { mutableStateOf(false) }

    fun toast(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    fun refreshAll() {
        val current = WarpPrefs.read(ctx)
        settings = current
        scope.launch {
            current.activePeer?.let { peerStatus = WarpApiClient.probePeer(ctx, it) }
                ?: run { peerStatus = WarpPeerStatus(detail = "No peer configured") }
        }
        scope.launch {
            sonosStatus = WarpApiClient.fetchSonosStatus(current.sonosIp)
        }
        scope.launch {
            roomSnap = WarpApiClient.fetchRoomSnapshot(ctx)
        }
    }

    LaunchedEffect(Unit) { refreshAll() }

    Scaffold(
        containerColor = OledBlack,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = OledBlack,
                    titleContentColor = Color.White,
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (peerStatus.online) WarpEmerald else Color(0xFF475569)),
                        )
                        Column {
                            Text("Warp", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                text = settings.activePeer?.let {
                                    if (peerStatus.udpRttMs > 0) "${it.name} · ${peerStatus.udpRttMs}ms UDP" else "${it.name} · ${it.host}"
                                } ?: "Configure peers in Settings",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { refreshAll() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = OledBlack, tonalElevation = 0.dp) {
                WarpTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OledBlack)
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                WarpTab.INPUTS -> InputsTab(
                    settings = settings,
                    peerStatus = peerStatus,
                    onSelectPeer = { peer ->
                        WarpPrefs.setActivePeerId(ctx, peer.id)
                        settings = WarpPrefs.read(ctx)
                        scope.launch { peerStatus = WarpApiClient.probePeer(ctx, peer) }
                    },
                    onOpenSettings = { showSettings = true },
                    onToast = ::toast,
                )
                WarpTab.DISPLAYS -> DisplaysTab(
                    settings = settings,
                    peerStatus = peerStatus,
                    onSettingsChanged = { settings = WarpPrefs.read(ctx) },
                    onToast = ::toast,
                )
                WarpTab.SOUND -> SoundTab(
                    settings = settings,
                    sonos = sonosStatus,
                    onSonosUpdated = { sonosStatus = it },
                    onToast = ::toast,
                )
                WarpTab.ROOM -> RoomTab(
                    settings = settings,
                    room = roomSnap,
                    onRefreshRoom = {
                        settings = WarpPrefs.read(ctx)
                        scope.launch { roomSnap = WarpApiClient.fetchRoomSnapshot(ctx) }
                    },
                    onToast = ::toast,
                )
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            initial = settings,
            onDismiss = { showSettings = false },
            onSaved = {
                showSettings = false
                refreshAll()
                toast("Warp settings saved")
            },
        )
    }
}

// =========================================================================
// TAB 1: INPUTS — Peer Switcher, OLED Multi-Touch WKM1 Trackpad, Keyboard, /dev/uhid
// =========================================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InputsTab(
    settings: WarpSettings,
    peerStatus: WarpPeerStatus,
    onSelectPeer: (WarpPeer) -> Unit,
    onOpenSettings: () -> Unit,
    onToast: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val activePeer = settings.activePeer
    var keyInput by remember { mutableStateOf("") }
    var lastEventLabel by remember { mutableStateOf("1-finger move · Tap click · 2-finger tap right-click · 2-finger scroll") }
    val uhid = remember { WkmUdpClient.probeUhidReceiverStatus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Peer Switcher Row
        if (settings.peers.isEmpty()) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = OledSurface),
                border = BorderStroke(1.dp, OledBorder),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("No WARP Peers Configured", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Add a desktop LAN/Tailscale IP to stream WKM1 UDP :48890 input.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = onOpenSettings) { Text("Add Peer") }
                }
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                settings.peers.forEach { peer ->
                    FilterChip(
                        selected = peer.id == activePeer?.id,
                        onClick = { onSelectPeer(peer) },
                        leadingIcon = { Icon(Icons.Rounded.Mouse, null, Modifier.size(16.dp)) },
                        label = { Text("${peer.name} (${peer.os})") },
                    )
                }
            }
        }

        // True #000000 OLED Multi-Touch Trackpad Surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(24.dp))
                .background(OledBlack)
                .border(
                    width = 1.dp,
                    color = if (activePeer != null && peerStatus.online) WarpCyan.copy(alpha = 0.55f) else OledBorder,
                    shape = RoundedCornerShape(24.dp),
                )
                .pointerInput(activePeer?.id, settings.trackpadSensitivity, settings.naturalScroll) {
                    val peer = activePeer ?: return@pointerInput
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downTime = System.currentTimeMillis()
                        var maxPointers = 1
                        var totalDrag = 0f
                        var accumDx = 0f
                        var accumDy = 0f
                        var accumScrollY = 0f
                        var accumScrollX = 0f
                        val sens = settings.trackpadSensitivity
                        val scrollDir = if (settings.naturalScroll) 1f else -1f

                        while (true) {
                            val event = awaitPointerEvent()
                            val activeChanges = event.changes.filter { it.pressed }
                            if (activeChanges.size > maxPointers) maxPointers = activeChanges.size
                            if (activeChanges.isEmpty()) break

                            if (activeChanges.size == 1 && maxPointers == 1) {
                                val delta = activeChanges[0].positionChange()
                                activeChanges[0].consume()
                                totalDrag += abs(delta.x) + abs(delta.y)
                                accumDx += delta.x * sens
                                accumDy += delta.y * sens
                                val sendX = accumDx.toInt()
                                val sendY = accumDy.toInt()
                                if (sendX != 0 || sendY != 0) {
                                    accumDx -= sendX
                                    accumDy -= sendY
                                    scope.launch { WkmUdpClient.sendMouseMove(peer, sendX, sendY) }
                                    lastEventLabel = "MOVE ($sendX, $sendY) → ${peer.name}:${peer.udpPort}"
                                }
                            } else if (activeChanges.size >= 2) {
                                var sumX = 0f
                                var sumY = 0f
                                for (c in activeChanges) {
                                    val d = c.positionChange()
                                    sumX += d.x
                                    sumY += d.y
                                    c.consume()
                                }
                                val avgX = sumX / activeChanges.size
                                val avgY = sumY / activeChanges.size
                                totalDrag += abs(avgX) + abs(avgY)
                                accumScrollY += avgY * 0.25f * scrollDir
                                accumScrollX += avgX * 0.25f * scrollDir
                                val sy = accumScrollY.toInt()
                                val sx = accumScrollX.toInt()
                                if (sy != 0 || sx != 0) {
                                    accumScrollY -= sy
                                    accumScrollX -= sx
                                    scope.launch { WkmUdpClient.sendScroll(peer, sy, sx) }
                                    lastEventLabel = "SCROLL ($sx, $sy) → ${peer.name}"
                                }
                            }
                        }

                        val elapsed = System.currentTimeMillis() - downTime
                        if (totalDrag < 18f && elapsed < 320L) {
                            val btn = if (maxPointers >= 2) WkmUdpClient.BUTTON_RIGHT else WkmUdpClient.BUTTON_LEFT
                            scope.launch { WkmUdpClient.sendMouseClick(peer, btn) }
                            lastEventLabel = if (btn == WkmUdpClient.BUTTON_RIGHT) "RIGHT CLICK → ${peer.name}" else "LEFT CLICK → ${peer.name}"
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.Rounded.TouchApp,
                    contentDescription = null,
                    tint = if (activePeer != null) WarpCyan.copy(alpha = 0.5f) else Color(0xFF334155),
                    modifier = Modifier.size(34.dp),
                )
                Text(
                    text = activePeer?.let { "WKM1 Trackpad → ${it.name}" } ?: "OLED Trackpad (Add Peer)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = lastEventLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF64748B),
                )
            }
        }

        // Physical Mouse Button Bar
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                enabled = activePeer != null,
                onClick = {
                    activePeer?.let { p ->
                        scope.launch { WkmUdpClient.sendMouseClick(p, WkmUdpClient.BUTTON_LEFT) }
                        lastEventLabel = "LEFT CLICK → ${p.name}"
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("Left") }
            FilledTonalButton(
                enabled = activePeer != null,
                onClick = {
                    activePeer?.let { p ->
                        scope.launch { WkmUdpClient.sendMouseClick(p, WkmUdpClient.BUTTON_MIDDLE) }
                        lastEventLabel = "MIDDLE CLICK → ${p.name}"
                    }
                },
                modifier = Modifier.weight(0.8f),
            ) { Text("Mid") }
            FilledTonalButton(
                enabled = activePeer != null,
                onClick = {
                    activePeer?.let { p ->
                        scope.launch { WkmUdpClient.sendMouseClick(p, WkmUdpClient.BUTTON_RIGHT) }
                        lastEventLabel = "RIGHT CLICK → ${p.name}"
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("Right") }
            OutlinedButton(
                enabled = activePeer != null,
                onClick = {
                    activePeer?.let { p ->
                        scope.launch { WkmUdpClient.sendReleaseAll(p) }
                        onToast("Sent WKM1 Release-All to ${p.name}")
                    }
                },
            ) { Text("Esc") }
        }

        // Keyboard Input Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                placeholder = { Text("Type text to send via WKM1…") },
                leadingIcon = { Icon(Icons.Rounded.Keyboard, null, Modifier.size(18.dp)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    val peer = activePeer ?: return@KeyboardActions
                    val txt = keyInput
                    if (txt.isNotEmpty()) {
                        keyInput = ""
                        scope.launch {
                            val n = WkmUdpClient.sendText(peer, txt + "\n")
                            lastEventLabel = "Sent $n keystrokes → ${peer.name}"
                        }
                    }
                }),
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = activePeer != null && keyInput.isNotEmpty(),
                onClick = {
                    val peer = activePeer ?: return@Button
                    val txt = keyInput
                    keyInput = ""
                    scope.launch {
                        val n = WkmUdpClient.sendText(peer, txt)
                        lastEventLabel = "Sent $n keystrokes → ${peer.name}"
                    }
                },
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send keys", modifier = Modifier.size(18.dp))
            }
        }

        // /dev/uhid Receiver Status Pill
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = OledSurface,
            border = BorderStroke(1.dp, OledBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Rounded.Usb,
                    contentDescription = null,
                    tint = if (uhid.deviceNodePresent) WarpEmerald else WarpAmber,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = uhid.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// =========================================================================
// TAB 2: DISPLAYS — 1-Tap Display Off & Mute + Monitor Nits Presets
// =========================================================================
@Composable
private fun DisplaysTab(
    settings: WarpSettings,
    peerStatus: WarpPeerStatus,
    onSettingsChanged: () -> Unit,
    onToast: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var nitsSlider by remember(peerStatus.nits) { mutableFloatStateOf(peerStatus.nits.toFloat().coerceIn(40f, 600f)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Hero 1-Tap Display Off & Mute Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (settings.sleepActive) Color(0xFF1A1025) else OledSurface,
            ),
            border = BorderStroke(1.dp, if (settings.sleepActive) WarpCyan else OledBorder),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (settings.sleepActive) "Displays Off & Muted" else "Displays Awake",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Blanks connected WARP monitors and mutes Sonos Beam over LAN.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        if (settings.sleepActive) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                        contentDescription = null,
                        tint = if (settings.sleepActive) WarpCyan else WarpAmber,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            scope.launch {
                                val msg = WarpApiClient.setPeerDisplayOffAndMute(ctx, true)
                                onSettingsChanged()
                                onToast(msg)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Display Off & Mute")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val msg = WarpApiClient.setPeerDisplayOffAndMute(ctx, false)
                                onSettingsChanged()
                                onToast(msg)
                            }
                        },
                        modifier = Modifier.weight(0.75f),
                    ) {
                        Text("Wake")
                    }
                }
            }
        }

        // Calibrated Nits Presets Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = OledSurface),
            border = BorderStroke(1.dp, OledBorder),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Brightness5, null, tint = WarpAmber)
                    Text("Monitor Luminance (WARP :18433)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Triple("Night", 120, "night"),
                        Triple("Desk", 250, "desk"),
                        Triple("Day", 400, "day"),
                    ).forEach { (label, nits, key) ->
                        FilledTonalButton(
                            onClick = {
                                nitsSlider = nits.toFloat()
                                scope.launch { onToast(WarpApiClient.setDisplayNits(ctx, nits, key)) }
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 12.dp),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(label, fontWeight = FontWeight.Bold)
                                Text("$nits nits", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Slider(
                        value = nitsSlider,
                        onValueChange = { nitsSlider = it },
                        valueRange = 40f..600f,
                        onValueChangeFinished = {
                            val target = nitsSlider.roundToInt()
                            scope.launch { onToast(WarpApiClient.setDisplayNits(ctx, target, "custom")) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text("${nitsSlider.roundToInt()} nits", style = MaterialTheme.typography.labelMedium, color = WarpCyan)
                }
            }
        }
    }
}

// =========================================================================
// TAB 3: SOUND — Sonos Beam UPnP :1400 + BeamPixel BLNK :18422 Streamer
// =========================================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoundTab(
    settings: WarpSettings,
    sonos: SonosStatus,
    onSonosUpdated: (SonosStatus) -> Unit,
    onToast: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var vol by remember(sonos.volume) { mutableFloatStateOf(sonos.volume.toFloat()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = OledSurface),
            border = BorderStroke(1.dp, OledBorder),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Sonos Beam Gen 2", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = when {
                                settings.sonosIp.isBlank() -> "Configure Sonos IP in Settings"
                                sonos.online -> "Local UPnP ${settings.sonosIp}:1400 · ${if (sonos.muted) "Muted" else "${sonos.volume}%"}"
                                else -> "UPnP ${settings.sonosIp}:1400 unreachable"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.Rounded.Speaker, null, tint = if (sonos.online) WarpCyan else Color(0xFF475569))
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Slider(
                        value = vol,
                        onValueChange = { vol = it },
                        valueRange = 0f..100f,
                        onValueChangeFinished = {
                            val v = vol.roundToInt().coerceIn(0, 100)
                            scope.launch {
                                val ok = WarpApiClient.setSonosVolume(settings.sonosIp, v)
                                if (ok) onSonosUpdated(sonos.copy(online = true, volume = v))
                                onToast(if (ok) "Sonos Volume $v%" else "Sonos unreachable")
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text("${vol.roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = WarpCyan)
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            val next = (vol.roundToInt() - 5).coerceIn(0, 100)
                            vol = next.toFloat()
                            scope.launch {
                                if (WarpApiClient.setSonosVolume(settings.sonosIp, next)) {
                                    onSonosUpdated(sonos.copy(online = true, volume = next))
                                } else onToast("Sonos unreachable")
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("−5") }

                    Button(
                        onClick = {
                            val nextMute = !sonos.muted
                            scope.launch {
                                if (WarpApiClient.setSonosMute(settings.sonosIp, nextMute)) {
                                    onSonosUpdated(sonos.copy(online = true, muted = nextMute))
                                    onToast(if (nextMute) "Sonos Muted" else "Sonos Unmuted")
                                } else onToast("Sonos unreachable")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (sonos.muted) WarpRed else WarpCyan,
                            contentColor = OledBlack,
                        ),
                        modifier = Modifier.weight(1.2f),
                    ) {
                        Icon(
                            if (sonos.muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (sonos.muted) "Unmute" else "Mute")
                    }

                    FilledTonalButton(
                        onClick = {
                            val next = (vol.roundToInt() + 5).coerceIn(0, 100)
                            vol = next.toFloat()
                            scope.launch {
                                if (WarpApiClient.setSonosVolume(settings.sonosIp, next)) {
                                    onSonosUpdated(sonos.copy(online = true, volume = next))
                                } else onToast("Sonos unreachable")
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("+5") }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = sonos.nightSound,
                        onClick = {
                            val next = !sonos.nightSound
                            scope.launch {
                                if (WarpApiClient.setSonosEq(settings.sonosIp, "NightMode", next)) {
                                    onSonosUpdated(sonos.copy(online = true, nightSound = next))
                                    onToast("Night Sound ${if (next) "ON" else "OFF"}")
                                } else onToast("Sonos unreachable")
                            }
                        },
                        label = { Text("Night Sound") },
                    )
                    FilterChip(
                        selected = sonos.speechEnhancement,
                        onClick = {
                            val next = !sonos.speechEnhancement
                            scope.launch {
                                if (WarpApiClient.setSonosEq(settings.sonosIp, "DialogLevel", next)) {
                                    onSonosUpdated(sonos.copy(online = true, speechEnhancement = next))
                                    onToast("Speech Enhancement ${if (next) "ON" else "OFF"}")
                                } else onToast("Sonos unreachable")
                            }
                        },
                        label = { Text("Speech Enhancement") },
                    )
                }
            }
        }

        // BeamPixel BLNK :18422 Low-Latency Audio Streamer Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = OledSurface),
            border = BorderStroke(1.dp, OledBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("BeamPixel Audio Streamer", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Direct BLNK UDP :18422 lossless PCM stream to desktop optical bridge.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(10.dp))
                FilledTonalButton(onClick = { onToast(WarpApiClient.launchBeamPixel(ctx)) }) {
                    Icon(Icons.Rounded.Cast, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Launch")
                }
            }
        }
    }
}

// =========================================================================
// TAB 4: ROOM — Whole-Room Scenes, Lights (Brightness/Kelvin/Presets), Smart Plugs + Safety Locks
// =========================================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoomTab(
    settings: WarpSettings,
    room: RoomSnapshot,
    onRefreshRoom: () -> Unit,
    onToast: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var brightness by remember { mutableFloatStateOf(70f) }
    var kelvin by remember { mutableFloatStateOf(3000f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Whole-Room 1-Tap Scenes
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = OledSurface),
            border = BorderStroke(1.dp, OledBorder),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Whole-Room Scenes", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { scope.launch { onToast(WarpApiClient.runRoomScene(ctx, "focus")); onRefreshRoom() } },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.LightMode, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Focus")
                    }
                    FilledTonalButton(
                        onClick = { scope.launch { onToast(WarpApiClient.runRoomScene(ctx, "cinema")); onRefreshRoom() } },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Movie, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cinema")
                    }
                    Button(
                        onClick = { scope.launch { onToast(WarpApiClient.runRoomScene(ctx, "sleep")); onRefreshRoom() } },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.NightsStay, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sleep")
                    }
                }
            }
        }

        // Room Lights Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = OledSurface),
            border = BorderStroke(1.dp, OledBorder),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Room Lights", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            scope.launch { onToast(WarpApiClient.setAllLights(ctx, true, brightness.roundToInt(), kelvin.roundToInt())); onRefreshRoom() }
                        }) { Text("All On") }
                        TextButton(onClick = {
                            scope.launch { onToast(WarpApiClient.setAllLights(ctx, false)); onRefreshRoom() }
                        }) { Text("All Off") }
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = {
                        brightness = 10f; kelvin = 2700f
                        scope.launch { onToast(WarpApiClient.setAllLights(ctx, true, 10, 2700)); onRefreshRoom() }
                    }, label = { Text("Night") })
                    AssistChip(onClick = {
                        brightness = 45f; kelvin = 2800f
                        scope.launch { onToast(WarpApiClient.setAllLights(ctx, true, 45, 2800)); onRefreshRoom() }
                    }, label = { Text("Cozy") })
                    AssistChip(onClick = {
                        brightness = 100f; kelvin = 5000f
                        scope.launch { onToast(WarpApiClient.setAllLights(ctx, true, 100, 5000)); onRefreshRoom() }
                    }, label = { Text("Daylight") })
                    AssistChip(onClick = {
                        brightness = 18f
                        scope.launch { onToast(WarpApiClient.setAllLights(ctx, true, 18, rgb = intArrayOf(255, 112, 20))); onRefreshRoom() }
                    }, label = { Text("Ember") })
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Bright", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(48.dp))
                    Slider(
                        value = brightness,
                        onValueChange = { brightness = it },
                        valueRange = 1f..100f,
                        onValueChangeFinished = {
                            scope.launch { WarpApiClient.setAllLights(ctx, true, brightness.roundToInt(), kelvin.roundToInt()); onRefreshRoom() }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text("${brightness.roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = WarpAmber)
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Kelvin", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(48.dp))
                    Slider(
                        value = kelvin,
                        onValueChange = { kelvin = it },
                        valueRange = 2200f..6500f,
                        onValueChangeFinished = {
                            scope.launch { WarpApiClient.setAllLights(ctx, true, brightness.roundToInt(), kelvin.roundToInt()); onRefreshRoom() }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text("${kelvin.roundToInt()}K", style = MaterialTheme.typography.labelSmall, color = WarpCyan)
                }

                if (room.lights.isNotEmpty()) {
                    HorizontalDivider(color = OledBorder)
                    room.lights.forEach { light ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(light.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (light.isOn) "${light.brightnessPct}% · ${light.kelvin}K" else "Off",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = light.isOn,
                                onCheckedChange = { on ->
                                    scope.launch { WarpApiClient.toggleLight(ctx, light.entityId, on); onRefreshRoom() }
                                },
                            )
                        }
                    }
                } else if (room.error.isNotBlank()) {
                    Text(room.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Smart Plugs Card with Safety Locks
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = OledSurface),
            border = BorderStroke(1.dp, OledBorder),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Bolt, null, tint = WarpEmerald, modifier = Modifier.size(18.dp))
                        Text("Smart Plugs", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    if (room.totalWatts > 0.0) {
                        Text(
                            String.format(Locale.US, "%.1f W", room.totalWatts),
                            style = MaterialTheme.typography.labelMedium,
                            color = WarpEmerald,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (room.plugs.isEmpty()) {
                    Text(
                        if (room.online) "No switch entities reported by Home Assistant." else "Configure Home Assistant in Settings to control Smart Plugs.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    room.plugs.forEach { plug ->
                        val locked = plug.entityId in settings.safetyLockedPlugs
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(plug.name, style = MaterialTheme.typography.bodyMedium)
                                val wTxt = plug.watts?.let { String.format(Locale.US, "%.1f W", it) } ?: if (plug.isOn) "ON" else "OFF"
                                Text(
                                    if (locked) "$wTxt · Safety Locked" else wTxt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (locked) WarpAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = {
                                WarpPrefs.setSafetyLocked(ctx, plug.entityId, !locked)
                                onRefreshRoom()
                            }) {
                                Icon(
                                    if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                    contentDescription = "Safety lock",
                                    tint = if (locked) WarpAmber else Color(0xFF64748B),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Switch(
                                checked = plug.isOn,
                                onCheckedChange = { on ->
                                    scope.launch {
                                        val (_, msg) = WarpApiClient.togglePlug(ctx, plug.entityId, on)
                                        onToast(msg)
                                        onRefreshRoom()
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

// =========================================================================
// RUNTIME SETTINGS DIALOG (Zero Hardcoded Hosts/Tokens)
// =========================================================================
@Composable
private fun SettingsDialog(
    initial: WarpSettings,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val ctx = LocalContext.current
    var peers by remember { mutableStateOf(initial.peers) }
    var newPeerName by remember { mutableStateOf("") }
    var newPeerHost by remember { mutableStateOf("") }
    var newPeerOs by remember { mutableStateOf("Desktop") }
    var warpToken by remember { mutableStateOf(initial.warpToken) }
    var haUrl by remember { mutableStateOf(initial.haUrl) }
    var haToken by remember { mutableStateOf(initial.haToken) }
    var sonosIp by remember { mutableStateOf(initial.sonosIp) }
    var sensitivity by remember { mutableFloatStateOf(initial.trackpadSensitivity) }
    var naturalScroll by remember { mutableStateOf(initial.naturalScroll) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OledSurfaceHigh,
        title = { Text("Warp Settings", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("WARP Peers (UDP :48890 / HTTP :18433)", style = MaterialTheme.typography.labelMedium, color = WarpCyan)
                peers.forEach { p ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${p.name} (${p.os})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text(p.host, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { peers = peers.filterNot { it.id == p.id } }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Remove peer", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                OutlinedTextField(
                    value = newPeerName,
                    onValueChange = { newPeerName = it },
                    label = { Text("Peer Name (e.g. workstation-1)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = newPeerHost,
                    onValueChange = { newPeerHost = it },
                    label = { Text("Peer LAN / Tailscale IP or Host") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = newPeerOs,
                    onValueChange = { newPeerOs = it },
                    label = { Text("OS Label (Windows / macOS / Linux)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FilledTonalButton(
                    enabled = newPeerHost.isNotBlank(),
                    onClick = {
                        val h = newPeerHost.trim()
                        val n = newPeerName.trim().ifBlank { h }
                        val id = n.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
                        peers = peers.filterNot { it.id == id } + WarpPeer(id = id, name = n, host = h, os = newPeerOs.trim().ifBlank { "Desktop" })
                        newPeerName = ""
                        newPeerHost = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Peer")
                }

                HorizontalDivider(color = OledBorder)
                Text("Services & Endpoints", style = MaterialTheme.typography.labelMedium, color = WarpCyan)
                OutlinedTextField(
                    value = warpToken,
                    onValueChange = { warpToken = it },
                    label = { Text("WARP :18433 Bearer Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = sonosIp,
                    onValueChange = { sonosIp = it },
                    label = { Text("Sonos Beam LAN IP (e.g. 192.168.1.50)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = haUrl,
                    onValueChange = { haUrl = it },
                    label = { Text("Home Assistant URL (http://<ip>:8123)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = haToken,
                    onValueChange = { haToken = it },
                    label = { Text("Home Assistant Long-Lived Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                HorizontalDivider(color = OledBorder)
                Text("Trackpad Sensitivity: ${String.format(Locale.US, "%.2f", sensitivity)}x", style = MaterialTheme.typography.labelSmall)
                Slider(value = sensitivity, onValueChange = { sensitivity = it }, valueRange = 0.5f..3.0f)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Natural Scroll", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = naturalScroll, onCheckedChange = { naturalScroll = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                WarpPrefs.savePeers(ctx, peers)
                if (peers.isNotEmpty() && peers.none { it.id == WarpPrefs.read(ctx).activePeerId }) {
                    WarpPrefs.setActivePeerId(ctx, peers.first().id)
                }
                WarpPrefs.saveConnectionConfig(
                    ctx = ctx,
                    warpToken = warpToken,
                    haUrl = haUrl,
                    haToken = haToken,
                    sonosIp = sonosIp,
                    sensitivity = sensitivity,
                    naturalScroll = naturalScroll,
                )
                onSaved()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
