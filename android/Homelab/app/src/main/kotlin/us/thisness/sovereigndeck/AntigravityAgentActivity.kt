package us.thisness.sovereigndeck

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import us.thisness.sovereigndeck.data.HomeAssistantClient
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.overlay.ScreenAgentOverlayService
import us.thisness.sovereigndeck.shizuku.ShizukuManager
import us.thisness.sovereigndeck.ui.launchLinuxTerminal
import us.thisness.sovereigndeck.ui.triggerDriveSyncNow
import us.thisness.sovereigndeck.widgets.WidgetRefresher
import java.util.Locale

private const val AGENT_HISTORY_PREFS = "antigravity_agent_studio_prefs"
private const val KEY_MESSAGES_JSON = "messages_v1"
private const val KEY_AUTO_SPEAK = "auto_speak"
private const val KEY_ATTACH_CTX = "attach_phone_context"

private data class AgentMessage(
    val id: Long,
    val role: String, // "user" | "assistant" | "tool" | "error"
    val peer: String,
    val text: String,
    val durationMs: Long = 0L,
    val retryPrompt: String = "",
)

private val AGENT_STARTERS = listOf(
    "Life Briefing" to "Give me a crisp 4-bullet life briefing of urgent items and today's schedule.",
    "Homelab Health" to "Check homelab status across ZimaBoard, Slate 7, OpenWrt, and Peer Mesh in 4 short bullets.",
    "Active Mesh Jobs" to "List any active background jobs, SSH sessions, or dirty git repos across the mesh.",
    "Pixel Local Audit" to "Inspect my local Pixel 10 status, battery, storage, and Shizuku UID 2000 bridge via http://127.0.0.1:1822.",
    "Vibe-Build App" to "Build a tiny Compose Android test utility project on this workstation and deploy + auto-launch it to my Pixel using `python ~/.local/bin/pixel-vibe-deploy.py --project <dir> --json`.",
    "Summarize Clipboard" to "Summarize and suggest the next action for the clipboard text attached in my phone context.",
)

class AntigravityAgentActivity : ComponentActivity() {
    private val requestedPeer = mutableStateOf("pixel")
    private val voiceNonce = mutableIntStateOf(0)
    private val forceAutoSpeak = mutableStateOf(false)
    private val incomingScreenContext = mutableStateOf("")
    private val incomingScreenPkg = mutableStateOf("")
    private val screenNonce = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DeskBeaconService.start(this)
        applyIntent(intent)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = scheme) {
                AntigravityAgentScreen(
                    requestedPeer = requestedPeer.value,
                    voiceNonce = voiceNonce.intValue,
                    forceAutoSpeak = forceAutoSpeak.value,
                    incomingScreenContext = incomingScreenContext.value,
                    incomingScreenPkg = incomingScreenPkg.value,
                    screenNonce = screenNonce.intValue,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
    }

    private fun applyIntent(i: Intent?) {
        val raw = i?.getStringExtra("peer") ?: MeshStateStore.read(this).lastAskPeer
        requestedPeer.value = MeshStateStore.normalizePeerKey(raw, this)
        if (i?.getBooleanExtra("auto_speak", false) == true) {
            forceAutoSpeak.value = true
        }
        val sc = i?.getStringExtra("screen_context").orEmpty()
        if (sc.isNotBlank()) {
            incomingScreenContext.value = sc
            incomingScreenPkg.value = i?.getStringExtra("screen_package").orEmpty()
            screenNonce.intValue += 1
        }
        if (i?.getBooleanExtra("voice", false) == true) {
            voiceNonce.intValue += 1
        }
    }
}

private fun loadPersistedMessages(ctx: Context): List<AgentMessage> {
    val raw = ctx.getSharedPreferences(AGENT_HISTORY_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_MESSAGES_JSON, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    AgentMessage(
                        id = o.optLong("id", i.toLong() + 1L),
                        role = o.optString("role", "assistant"),
                        peer = o.optString("peer", "pixel"),
                        text = o.optString("text", ""),
                        durationMs = o.optLong("durationMs", 0L),
                        retryPrompt = o.optString("retryPrompt", ""),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}

private fun savePersistedMessages(ctx: Context, list: List<AgentMessage>) {
    val arr = JSONArray()
    list.takeLast(40).forEach { m ->
        arr.put(
            JSONObject()
                .put("id", m.id)
                .put("role", m.role)
                .put("peer", m.peer)
                .put("text", m.text)
                .put("durationMs", m.durationMs)
                .put("retryPrompt", m.retryPrompt),
        )
    }
    ctx.getSharedPreferences(AGENT_HISTORY_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_MESSAGES_JSON, arr.toString())
        .apply()
}

private fun buildLiveContextPrefix(ctx: Context): String {
    val beacon = readBeaconUiState(ctx)
    val lights = HomeAssistantClient.readCached(ctx)
    val shiz = ShizukuManager.get(ctx).getSummaryJson()
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = runCatching {
        cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.take(400)
    }.getOrNull().orEmpty()
    val sb = StringBuilder("[Live ${MeshStateStore.getSelfPeerName(ctx)} Context] ")
    sb.append("Battery=").append(beacon.batteryLevel).append("%")
    sb.append(if (beacon.wirelessDocked) " (Wireless Docked)" else "")
    sb.append(" · ShizukuUID=").append(if (shiz.optBoolean("service_bound")) shiz.optInt("uid", 2000) else "off")
    sb.append(" · RoomLights=").append(lights.onCount).append("/").append(lights.totalCount)
    sb.append(" (").append(lights.avgBrightnessPct).append("%)")
    if (clip.isNotBlank()) {
        sb.append("\n[Clipboard] ").append(clip)
    }
    sb.append("\n\nUser request: ")
    return sb.toString()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AntigravityAgentScreen(
    requestedPeer: String,
    voiceNonce: Int,
    forceAutoSpeak: Boolean,
    incomingScreenContext: String,
    incomingScreenPkg: String,
    screenNonce: Int,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences(AGENT_HISTORY_PREFS, Context.MODE_PRIVATE) }

    var snap by remember { mutableStateOf(MeshStateStore.read(ctx)) }
    var selectedPeer by remember { mutableStateOf(requestedPeer) }
    var prompt by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var activeConvPeer by remember { mutableStateOf("") }
    var activeConvId by remember { mutableStateOf("") }
    var copiedId by remember { mutableStateOf<Long?>(null) }
    var toolsOpen by remember { mutableStateOf(true) }
    var autoSpeak by remember { mutableStateOf(forceAutoSpeak || prefs.getBoolean(KEY_AUTO_SPEAK, false)) }
    var attachContext by remember { mutableStateOf(prefs.getBoolean(KEY_ATTACH_CTX, true)) }
    var speaking by remember { mutableStateOf(false) }
    var orbActive by remember { mutableStateOf(ScreenAgentOverlayService.isRunning()) }
    var offlineModel by remember { mutableStateOf<String?>(null) }
    var attachedScreenContext by remember { mutableStateOf(incomingScreenContext) }
    var attachedScreenPkg by remember { mutableStateOf(incomingScreenPkg) }

    val pixelAgyStatus = remember(snap.lastSyncMs) { DeskBeaconService.getAgyManager()?.getStatusJson() }
    val pixelOnline = pixelAgyStatus?.optBoolean("authenticated", false) == true
    val pixelRunning = pixelAgyStatus?.optBoolean("daemon_running", false) == true

    val messages = remember {
        mutableStateListOf<AgentMessage>().apply {
            addAll(loadPersistedMessages(ctx))
        }
    }
    var nextId by remember { mutableLongStateOf((messages.maxOfOrNull { it.id } ?: 10L) + 1L) }
    val scrollState = rememberScrollState()

    // On-device TextToSpeech for hands-free voice replies
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(ctx) { st ->
            if (st == TextToSpeech.SUCCESS) {
                runCatching { engine?.language = Locale.US }
                ttsReady = true
            }
        }
        engine
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                tts.stop()
                tts.shutdown()
            }
        }
    }

    fun speakText(text: String) {
        if (!ttsReady) return
        val clean = text.replace(Regex("[`*#_\\[\\]()]"), " ").replace(Regex("\\s+"), " ").trim().take(1200)
        if (clean.isEmpty()) return
        speaking = true
        runCatching { tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "agy_reply") }
    }

    fun stopSpeaking() {
        speaking = false
        runCatching { tts.stop() }
    }

    fun appendMessage(msg: AgentMessage) {
        messages.add(msg)
        savePersistedMessages(ctx, messages)
    }

    LaunchedEffect(Unit) {
        snap = SovereignClient.refreshAll(ctx)
        offlineModel = SovereignClient.probeOfflineOllama()?.second
    }

    LaunchedEffect(requestedPeer) {
        selectedPeer = requestedPeer
    }

    LaunchedEffect(forceAutoSpeak) {
        if (forceAutoSpeak) {
            autoSpeak = true
        }
    }

    LaunchedEffect(screenNonce) {
        if (screenNonce > 0 && incomingScreenContext.isNotBlank()) {
            attachedScreenContext = incomingScreenContext
            attachedScreenPkg = incomingScreenPkg
        }
    }

    LaunchedEffect(loading) {
        if (!loading) {
            elapsedSec = 0
        } else {
            elapsedSec = 0
            while (loading) {
                delay(1000L)
                elapsedSec += 1
            }
        }
    }

    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1800L)
            copiedId = null
        }
    }

    LaunchedEffect(messages.size, loading) {
        if (messages.isNotEmpty() || loading) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    fun startNewThread() {
        activeJob?.cancel()
        activeJob = null
        loading = false
        stopSpeaking()
        messages.clear()
        savePersistedMessages(ctx, emptyList())
        activeConvId = ""
        activeConvPeer = ""
        prompt = ""
    }

    fun submitPrompt(rawText: String, targetPeer: String = selectedPeer) {
        val clean = rawText.trim()
        if (clean.isEmpty() || loading) return
        val peer = MeshStateStore.normalizePeerKey(targetPeer)
        selectedPeer = peer
        prompt = ""
        stopSpeaking()

        val convToReuse = if (activeConvPeer == peer) activeConvId.takeIf { it.isNotBlank() } else null
        val screenPrefix = if (attachedScreenContext.isNotBlank()) {
            "[Captured Live Pixel Screen]\n${attachedScreenContext.take(2600)}\n\n"
        } else ""
        val payloadPrompt = when {
            screenPrefix.isNotEmpty() -> screenPrefix + (if (attachContext && convToReuse == null) buildLiveContextPrefix(ctx) else "User request: ") + clean
            attachContext && convToReuse == null && peer != "offline" -> buildLiveContextPrefix(ctx) + clean
            else -> clean
        }
        if (screenPrefix.isNotEmpty()) {
            attachedScreenContext = ""
            attachedScreenPkg = ""
        }
        appendMessage(AgentMessage(id = nextId++, role = "user", peer = peer, text = clean))
        loading = true

        activeJob = scope.launch {
            val res = SovereignClient.askAntigravity(ctx, peer, payloadPrompt, conversationId = convToReuse)
            loading = false
            activeJob = null
            if (res.ok) {
                if (res.conversationId.isNotBlank()) {
                    activeConvPeer = peer
                    activeConvId = res.conversationId
                }
                appendMessage(
                    AgentMessage(
                        id = nextId++,
                        role = "assistant",
                        peer = peer,
                        text = res.reply,
                        durationMs = res.durationMs,
                    ),
                )
                WidgetRefresher.updateAllWidgets(ctx)
                if (autoSpeak) speakText(res.reply)
            } else {
                appendMessage(
                    AgentMessage(
                        id = nextId++,
                        role = "error",
                        peer = peer,
                        text = res.error.ifBlank { "Request failed on $peer." },
                        retryPrompt = clean,
                    ),
                )
            }
        }
    }

    fun runDirectTool(label: String, action: suspend () -> String) {
        scope.launch {
            val out = runCatching { action() }.getOrElse { "Tool error: ${it.message}" }
            appendMessage(AgentMessage(id = nextId++, role = "tool", peer = MeshStateStore.getSelfPeerName(ctx), text = "$label → $out"))
            WidgetRefresher.updateAllWidgets(ctx)
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) {
            submitPrompt(spoken)
        }
    }

    fun launchVoice() {
        stopSpeaking()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Antigravity ($selectedPeer)")
        }
        runCatching { speechLauncher.launch(i) }.onFailure {
            Toast.makeText(ctx, "Voice input unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(voiceNonce) {
        if (voiceNonce > 0) launchVoice()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Column {
                            Text("Antigravity", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "5-Node Mesh · $selectedPeer",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (speaking) {
                        IconButton(onClick = { stopSpeaking() }) {
                            Icon(Icons.Rounded.Stop, contentDescription = "Stop speaking", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    IconButton(
                        onClick = {
                            val msg = ScreenAgentOverlayService.toggle(ctx)
                            orbActive = ScreenAgentOverlayService.isRunning()
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Icon(
                            Icons.Rounded.Visibility,
                            contentDescription = "Toggle Floating Screen Agent Orb",
                            tint = if (orbActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = {
                            autoSpeak = !autoSpeak
                            prefs.edit().putBoolean(KEY_AUTO_SPEAK, autoSpeak).apply()
                            if (!autoSpeak) stopSpeaking()
                            Toast.makeText(ctx, if (autoSpeak) "Voice replies ON" else "Voice replies OFF", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Icon(
                            if (autoSpeak) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            contentDescription = "Toggle Auto-Speak",
                            tint = if (autoSpeak) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { toolsOpen = !toolsOpen }) {
                        Icon(
                            Icons.Rounded.Build,
                            contentDescription = "Toggle Live Tool Dock",
                            tint = if (toolsOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = {
                            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        },
                    ) {
                        Icon(Icons.Rounded.Home, contentDescription = "Open Homelab")
                    }
                    if (messages.isNotEmpty() || loading) {
                        IconButton(onClick = { startNewThread() }) {
                            Icon(Icons.Rounded.Add, contentDescription = "New thread")
                        }
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 4.dp,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.navigationBarsPadding().imePadding(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = attachContext,
                            onClick = {
                                attachContext = !attachContext
                                prefs.edit().putBoolean(KEY_ATTACH_CTX, attachContext).apply()
                            },
                            label = { Text(if (attachContext) "Phone Context ON" else "Phone Context", style = MaterialTheme.typography.labelSmall) },
                        )
                        Text(
                            text = if (activeConvPeer == selectedPeer && activeConvId.isNotBlank()) "Multi-turn thread active" else "New thread on $selectedPeer",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            modifier = Modifier.weight(1f),
                            enabled = !loading,
                            placeholder = { Text("Ask $selectedPeer or command your phone…", maxLines = 1) },
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Sentences,
                                imeAction = ImeAction.Send,
                            ),
                            keyboardActions = KeyboardActions(
                                onSend = { if (!loading && prompt.isNotBlank()) submitPrompt(prompt) },
                            ),
                        )
                        FilledTonalIconButton(
                            onClick = { launchVoice() },
                            enabled = !loading,
                            modifier = Modifier.padding(bottom = 4.dp).size(48.dp),
                        ) {
                            Icon(Icons.Rounded.Mic, contentDescription = "Speak")
                        }
                        FilledIconButton(
                            onClick = { submitPrompt(prompt) },
                            enabled = !loading && prompt.isNotBlank(),
                            modifier = Modifier.padding(bottom = 4.dp).size(48.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
                            if (loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send")
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // ==================== 2x2 MESH GRID + OFFLINE FIELD AI ====================
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AgentNodePill(
                        name = MeshStateStore.getSelfPeerName(ctx),
                        sub = if (pixelRunning) "Native Active" else if (pixelOnline) "Native Ready" else "Sign in",
                        online = pixelOnline,
                        selected = selectedPeer == "pixel",
                        modifier = Modifier.weight(1f),
                        onClick = { selectedPeer = "pixel" },
                    )
                    AgentNodePill(
                        name = MeshStateStore.getServerPeerName(ctx),
                        sub = if (snap.zimaOnline) "${snap.zimaRttMs}ms · Always-On" else "Offline",
                        online = snap.zimaOnline,
                        selected = selectedPeer == "homelab-host",
                        modifier = Modifier.weight(1f),
                        onClick = { selectedPeer = "homelab-host" },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AgentNodePill(
                        name = MeshStateStore.getWinPeerName(ctx),
                        sub = if (snap.legionOnline) "${snap.legionRttMs}ms · Windows" else "Offline",
                        online = snap.legionOnline,
                        selected = selectedPeer == "workstation-win",
                        modifier = Modifier.weight(1f),
                        onClick = { selectedPeer = "workstation-win" },
                    )
                    AgentNodePill(
                        name = MeshStateStore.getMacPeerName(ctx),
                        sub = if (snap.mbookOnline) "${snap.mbookRttMs}ms · macOS" else "Offline",
                        online = snap.mbookOnline,
                        selected = selectedPeer == "workstation-mac",
                        modifier = Modifier.weight(1f),
                        onClick = { selectedPeer = "workstation-mac" },
                    )
                }
                AgentNodePill(
                    name = "Offline Field AI",
                    sub = if (offlineModel != null) "$offlineModel · Tensor G5 Local" else "Open Debian VM for Ollama :11434",
                    online = offlineModel != null,
                    selected = selectedPeer == "offline",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        selectedPeer = "offline"
                        scope.launch { offlineModel = SovereignClient.probeOfflineOllama()?.second }
                    },
                )
            }

            // ==================== CAPTURED SCREEN SNAPSHOT BANNER (F2) ====================
            AnimatedVisibility(visible = attachedScreenContext.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "Screen Snapshot Attached (${attachedScreenPkg.ifBlank { "Live UI" }})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            IconButton(
                                onClick = {
                                    attachedScreenContext = ""
                                    attachedScreenPkg = ""
                                },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(Icons.Rounded.Close, "Dismiss snapshot", Modifier.size(16.dp))
                            }
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AssistChip(
                                onClick = { submitPrompt("Summarize what is on my screen in 3 crisp bullets and highlight any key numbers or dates.") },
                                label = { Text("Summarize") },
                            )
                            AssistChip(
                                onClick = {
                                    val sc = attachedScreenContext
                                    val pkg = attachedScreenPkg.ifBlank { "Screen" }
                                    attachedScreenContext = ""
                                    attachedScreenPkg = ""
                                    runDirectTool("Save Screen → Life") {
                                        val (_, msg) = SovereignClient.captureToLifeOs(
                                            ctx,
                                            title = "Screen capture ($pkg)",
                                            summary = sc.take(1200),
                                            priority = "P1",
                                            sourceApp = pkg,
                                        )
                                        msg
                                    }
                                },
                                label = { Text("Save to Life") },
                            )
                            AssistChip(
                                onClick = { submitPrompt("Look at the captured UI elements and coordinates on my screen and tell me the best next tap or action.") },
                                label = { Text("Suggest Next Tap") },
                            )
                        }
                    }
                }
            }

            // ==================== COLLAPSIBLE LIVE TOOL & AUTOMATION DOCK ====================
            AnimatedVisibility(visible = toolsOpen) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    val snapUi = withContext(Dispatchers.IO) { ShizukuManager.get(ctx).captureScreenSnapshot() }
                                    if (snapUi.optBoolean("ok")) {
                                        attachedScreenContext = snapUi.optString("summary")
                                        attachedScreenPkg = snapUi.optString("foreground_package")
                                    } else {
                                        Toast.makeText(ctx, "Screen capture needs Shizuku UID 2000", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            leadingIcon = { Icon(Icons.Rounded.Screenshot, null, Modifier.size(15.dp)) },
                            label = { Text("See Screen") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("Lights Focus") { SovereignClient.runCrossDomainScene(ctx, "focus") } },
                            leadingIcon = { Icon(Icons.Rounded.Lightbulb, null, Modifier.size(15.dp)) },
                            label = { Text("Focus Lights") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("Wind Down") { SovereignClient.runCrossDomainScene(ctx, "wind_down") } },
                            leadingIcon = { Icon(Icons.Rounded.DarkMode, null, Modifier.size(15.dp)) },
                            label = { Text("Wind Down") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("Displays Off+Mute") { SovereignClient.setAllDisplayOffAndMute(ctx, enable = true, includeSonos = true, includePixelAudio = false) } },
                            leadingIcon = { Icon(Icons.Rounded.DarkMode, null, Modifier.size(15.dp)) },
                            label = { Text("Desk Off") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("Wake All") { SovereignClient.triggerDisplaysWake(ctx) } },
                            leadingIcon = { Icon(Icons.Rounded.LightMode, null, Modifier.size(15.dp)) },
                            label = { Text("Wake Desk") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("Sonos Mute") { SovereignClient.toggleSonosMute(ctx) } },
                            leadingIcon = { Icon(Icons.Rounded.Speaker, null, Modifier.size(15.dp)) },
                            label = { Text("Sonos Mute") },
                        )
                        AssistChip(
                            onClick = {
                                runDirectTool("Shizuku Grant Perms") {
                                    val r = withContext(Dispatchers.IO) { ShizukuManager.get(ctx).grantSovereignPermissions() }
                                    if (r.optBoolean("ok")) "UID 2000 granted" else r.optString("error", "Shizuku offline")
                                }
                            },
                            leadingIcon = { Icon(Icons.Rounded.Shield, null, Modifier.size(15.dp)) },
                            label = { Text("Grant Stack Perms") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("Linux VM") { launchLinuxTerminal(ctx) } },
                            leadingIcon = { Icon(Icons.Rounded.Terminal, null, Modifier.size(15.dp)) },
                            label = { Text("Debian VM") },
                        )
                        AssistChip(
                            onClick = { runDirectTool("DriveSync") { triggerDriveSyncNow(ctx, openMainInstead = false) } },
                            leadingIcon = { Icon(Icons.Rounded.CloudSync, null, Modifier.size(15.dp)) },
                            label = { Text("Sync Photos") },
                        )
                        AssistChip(
                            onClick = {
                                DeskBeaconService.healWirelessAdb(ctx)
                                appendMessage(AgentMessage(id = nextId++, role = "tool", peer = MeshStateStore.getSelfPeerName(ctx), text = "Heal Wireless ADB → triggered TLS refresh"))
                            },
                            leadingIcon = { Icon(Icons.Rounded.Usb, null, Modifier.size(15.dp)) },
                            label = { Text("Heal ADB") },
                        )
                        AssistChip(
                            onClick = {
                                val next = !SovereignClient.isPixelDndOn(ctx)
                                runDirectTool("Pixel DND") { SovereignClient.setPixelDnd(ctx, next) }
                            },
                            leadingIcon = { Icon(Icons.Rounded.DoNotDisturbOn, null, Modifier.size(15.dp)) },
                            label = { Text("Toggle DND") },
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            // ==================== CONVERSATION FEED ====================
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (messages.isEmpty() && !loading) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Autonomous Mobile Command",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "Speak or type to run Antigravity locally on Pixel, your always-on homelab host, Windows PC, or Mac — or fire instant phone/homelab tools above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AGENT_STARTERS.forEach { (label, promptText) ->
                            AssistChip(
                                onClick = {
                                    val target = if (label == "Vibe-Build App") "workstation-win" else selectedPeer
                                    submitPrompt(promptText, target)
                                },
                                label = { Text(label) },
                            )
                        }
                    }
                }

                messages.forEach { m ->
                    when (m.role) {
                        "user" -> {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                                Surface(
                                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.widthIn(max = 320.dp),
                                ) {
                                    Text(
                                        text = m.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }

                        "tool" -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Rounded.Build, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.secondary)
                                    Text(
                                        text = m.text,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }

                        "error" -> {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
                                        Text("Failed · ${m.peer}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                                    }
                                    Text(m.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                                    if (m.retryPrompt.isNotBlank()) {
                                        TextButton(onClick = { submitPrompt(m.retryPrompt, selectedPeer) }) {
                                            Icon(Icons.Rounded.Refresh, null, Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Retry on $selectedPeer")
                                        }
                                    }
                                }
                            }
                        }

                        else -> {
                            Surface(
                                shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                        Text(
                                            "Antigravity · ${m.peer}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (m.durationMs > 0L) {
                                            Text(
                                                String.format(Locale.US, "%.1fs", m.durationMs / 1000.0),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    SelectionContainer {
                                        Text(
                                            text = m.text,
                                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    ) {
                                        TextButton(
                                            onClick = { speakText(m.text) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Speak", style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            onClick = {
                                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cm.setPrimaryClip(ClipData.newPlainText("Antigravity Reply", m.text))
                                                copiedId = m.id
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Icon(if (copiedId == m.id) Icons.Rounded.Check else Icons.Rounded.ContentCopy, null, Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(if (copiedId == m.id) "Copied" else "Copy", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (loading) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Running on $selectedPeer…", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (elapsedSec > 0) "Elapsed ${elapsedSec}s" else "Connecting over mesh…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = {
                                    activeJob?.cancel()
                                    activeJob = null
                                    loading = false
                                },
                            ) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentNodePill(
    name: String,
    sub: String,
    online: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (online) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.outline),
            )
            Column {
                Text(
                    name,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
