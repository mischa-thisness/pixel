package us.thisness.sovereigndeck

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.material3.IconButtonDefaults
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
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import us.thisness.sovereigndeck.data.MeshStateStore
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.widgets.WidgetRefresher
import java.util.Locale

private data class ChatEntry(
    val id: Long,
    val isUser: Boolean,
    val peer: String,
    val text: String,
    val isError: Boolean = false,
    val retryPrompt: String = "",
    val durationMs: Long = 0L,
    val isPreviousSession: Boolean = false,
)

private data class StarterPrompt(
    val label: String,
    val prompt: String,
)

private val STARTER_PROMPTS = listOf(
    StarterPrompt("System & GPU", "Give a concise 3-line summary of system load, RAM, and disk space."),
    StarterPrompt("Running jobs", "List any active background jobs or uncommitted git repositories."),
    StarterPrompt("Homelab health", "Check homelab status and summarize any warnings in 3 short bullets."),
    StarterPrompt("Life briefing", "Give me a quick 3-bullet life briefing of urgent items today."),
)

class QuickAskActivity : ComponentActivity() {
    private val requestedPeer = mutableStateOf("workstation-mac")
    private val voiceTriggerNonce = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLaunchIntent(intent)

        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = scheme) {
                QuickAskDialogScreen(
                    requestedPeer = requestedPeer.value,
                    voiceTriggerNonce = voiceTriggerNonce.intValue,
                    onDismiss = { finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchIntent(intent)
    }

    private fun applyLaunchIntent(launchIntent: Intent?) {
        val raw = launchIntent?.getStringExtra("peer")
            ?: MeshStateStore.read(this).lastAskPeer
        requestedPeer.value = MeshStateStore.normalizePeerKey(raw)
        if (launchIntent?.getBooleanExtra("voice", false) == true) {
            voiceTriggerNonce.intValue += 1
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickAskDialogScreen(
    requestedPeer: String,
    voiceTriggerNonce: Int,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap = remember { MeshStateStore.read(ctx) }
    val pixelAgyStatus = remember { DeskBeaconService.getAgyManager()?.getStatusJson() }
    val pixelAgyOnline = pixelAgyStatus?.optBoolean("authenticated", false) == true
    val pixelAgyRunning = pixelAgyStatus?.optBoolean("daemon_running", false) == true
    val scrollState = rememberScrollState()

    var selectedPeer by remember { mutableStateOf(requestedPeer) }
    var prompt by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var activeConvPeer by remember { mutableStateOf("") }
    var activeConvId by remember { mutableStateOf("") }
    var nextId by remember { mutableLongStateOf(10L) }
    var copiedEntryId by remember { mutableStateOf<Long?>(null) }

    val messages = remember {
        mutableStateListOf<ChatEntry>().apply {
            if (snap.lastAskOk && snap.lastAskPrompt.isNotBlank() && snap.lastAskReply.isNotBlank()) {
                add(
                    ChatEntry(
                        id = 1L,
                        isUser = true,
                        peer = snap.lastAskPeer,
                        text = snap.lastAskPrompt,
                        isPreviousSession = true,
                    ),
                )
                add(
                    ChatEntry(
                        id = 2L,
                        isUser = false,
                        peer = snap.lastAskPeer,
                        text = snap.lastAskReply,
                        durationMs = snap.lastAskDurationMs,
                        isPreviousSession = true,
                    ),
                )
            }
        }
    }

    LaunchedEffect(requestedPeer) {
        selectedPeer = requestedPeer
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

    LaunchedEffect(copiedEntryId) {
        if (copiedEntryId != null) {
            delay(2000L)
            copiedEntryId = null
        }
    }

    LaunchedEffect(messages.size, loading) {
        if (messages.isNotEmpty() || loading) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    fun startFresh() {
        activeJob?.cancel()
        activeJob = null
        loading = false
        messages.clear()
        activeConvId = ""
        activeConvPeer = ""
        prompt = ""
        MeshStateStore.clearLastAsk(ctx)
        scope.launch { WidgetRefresher.updateAllWidgets(ctx) }
    }

    fun submitPrompt(rawText: String, targetPeer: String = selectedPeer) {
        val clean = rawText.trim()
        if (clean.isEmpty() || loading) return
        val peer = MeshStateStore.normalizePeerKey(targetPeer)
        selectedPeer = peer
        prompt = ""
        // Replace stale previous-session preview once a brand-new live chat begins
        if (messages.isNotEmpty() && messages.all { it.isPreviousSession }) {
            messages.clear()
        }
        val convToReuse = if (activeConvPeer == peer) activeConvId.takeIf { it.isNotBlank() } else null
        messages.add(ChatEntry(id = nextId++, isUser = true, peer = peer, text = clean))
        loading = true

        activeJob = scope.launch {
            val res = SovereignClient.askAntigravity(ctx, peer, clean, conversationId = convToReuse)
            loading = false
            activeJob = null
            if (res.ok) {
                if (res.conversationId.isNotBlank()) {
                    activeConvPeer = peer
                    activeConvId = res.conversationId
                }
                messages.add(
                    ChatEntry(
                        id = nextId++,
                        isUser = false,
                        peer = peer,
                        text = res.reply,
                        durationMs = res.durationMs,
                    ),
                )
                WidgetRefresher.updateAllWidgets(ctx)
                postReplyNotification(ctx, peer, clean, res.reply)
            } else {
                messages.add(
                    ChatEntry(
                        id = nextId++,
                        isUser = false,
                        peer = peer,
                        text = res.error.ifBlank { "Request failed on $peer." },
                        isError = true,
                        retryPrompt = clean,
                    ),
                )
            }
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
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask Antigravity on $selectedPeer")
        }
        runCatching { speechLauncher.launch(i) }.onFailure {
            Toast.makeText(ctx, "Voice input unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(voiceTriggerNonce) {
        if (voiceTriggerNonce > 0) launchVoice()
    }

    val continuingThread = activeConvPeer == selectedPeer && activeConvId.isNotBlank()
    val hasOnlyPrevious = messages.isNotEmpty() && messages.all { it.isPreviousSession }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.52f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            )
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 8.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // ==================== HEADER ====================
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Ask Antigravity",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "Prompt Mac, PC, homelab host, or local Pixel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    if (messages.isNotEmpty() || loading) {
                        TextButton(
                            onClick = { startFresh() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                // ==================== TARGET MACHINE SELECTOR (4-NODE MESH) ====================
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PeerTargetChip(
                            name = MeshStateStore.getWinPeerName(ctx),
                            detail = "Windows",
                            online = snap.legionOnline,
                            selected = selectedPeer == "workstation-win",
                            onClick = { selectedPeer = "workstation-win" },
                            modifier = Modifier.weight(1f),
                        )
                        PeerTargetChip(
                            name = MeshStateStore.getMacPeerName(ctx),
                            detail = "macOS",
                            online = snap.mbookOnline,
                            selected = selectedPeer == "workstation-mac",
                            onClick = { selectedPeer = "workstation-mac" },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PeerTargetChip(
                            name = MeshStateStore.getServerPeerName(ctx),
                            detail = "Always-On · LXC",
                            online = snap.zimaOnline,
                            selected = selectedPeer == "homelab-host",
                            onClick = { selectedPeer = "homelab-host" },
                            modifier = Modifier.weight(1f),
                        )
                        PeerTargetChip(
                            name = MeshStateStore.getSelfPeerName(ctx),
                            detail = if (pixelAgyRunning) "On-Device · Active" else if (pixelAgyOnline) "On-Device · Ready" else "Sign in on Hub",
                            online = pixelAgyOnline,
                            selected = selectedPeer == "pixel",
                            onClick = { selectedPeer = "pixel" },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // ==================== CONVERSATION / EMPTY STATE ====================
                if (messages.isEmpty() && !loading) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Try a quick check on $selectedPeer, or type / speak your own prompt below:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            STARTER_PROMPTS.forEach { starter ->
                                AssistChip(
                                    onClick = { submitPrompt(starter.prompt) },
                                    label = { Text(starter.label, style = MaterialTheme.typography.labelMedium) },
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (hasOnlyPrevious) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) {
                                    Text(
                                        text = buildString {
                                            append("Previous exchange")
                                            if (snap.lastAskTimestampMs > 0L) {
                                                append(" · ")
                                                append(formatRelativeAge(snap.lastAskTimestampMs))
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }

                        messages.forEach { entry ->
                            if (entry.isUser) {
                                UserPromptBubble(entry = entry)
                            } else if (entry.isError) {
                                ErrorReplyBubble(
                                    entry = entry,
                                    onRetry = {
                                        if (entry.retryPrompt.isNotBlank()) {
                                            submitPrompt(entry.retryPrompt, targetPeer = entry.peer)
                                        }
                                    },
                                )
                            } else {
                                AssistantReplyBubble(
                                    entry = entry,
                                    copied = copiedEntryId == entry.id,
                                    onCopy = {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("Antigravity Reply", entry.text))
                                        copiedEntryId = entry.id
                                    },
                                )
                            }
                        }

                        if (loading) {
                            ThinkingBubble(
                                peer = selectedPeer,
                                elapsedSec = elapsedSec,
                                onCancel = {
                                    activeJob?.cancel()
                                    activeJob = null
                                    loading = false
                                },
                            )
                        }
                    }
                }

                // ==================== COMPOSER BAR ====================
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
                        placeholder = {
                            Text(
                                if (continuingThread) "Ask a follow-up on $selectedPeer…"
                                else "Ask $selectedPeer anything…",
                                maxLines = 1,
                            )
                        },
                        maxLines = 4,
                        shape = RoundedCornerShape(22.dp),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send,
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (!loading && prompt.isNotBlank()) submitPrompt(prompt)
                            },
                        ),
                    )

                    FilledTonalIconButton(
                        onClick = { launchVoice() },
                        enabled = !loading,
                        modifier = Modifier.padding(bottom = 4.dp).size(48.dp),
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = "Voice prompt")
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
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send prompt")
                        }
                    }
                }

                // ==================== FOOTER STATUS ====================
                Text(
                    text = when {
                        selectedPeer == "pixel" -> "Runs locally on Pixel via embedded native Antigravity (zero Termux)"
                        continuingThread -> "Continuing thread on $selectedPeer · Sandboxed read-safe session"
                        else -> "Runs sandboxed on $selectedPeer via Tailscale Peer Mesh"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun PeerTargetChip(
    name: String,
    detail: String,
    online: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = if (selected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (online) Color(0xFF4CDF7A) else MaterialTheme.colorScheme.outline),
            )
            Column {
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = if (online) detail else "Offline",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun UserPromptBubble(entry: ChatEntry) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Text(
            text = "You",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 6.dp, bottom = 2.dp),
        )
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun AssistantReplyBubble(
    entry: ChatEntry,
    copied: Boolean,
    onCopy: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Antigravity · ${entry.peer}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    if (entry.durationMs > 0L) {
                        Text(
                            text = String.format(Locale.US, "%.1fs", entry.durationMs / 1000.0),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                SelectionContainer {
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Surface(
                        onClick = onCopy,
                        shape = RoundedCornerShape(50),
                        color = if (copied) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (copied) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = if (copied) "Copied" else "Copy reply",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (copied) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorReplyBubble(
    entry: ChatEntry,
    onRetry: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Request failed · ${entry.peer}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (entry.retryPrompt.isNotBlank()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Retry",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThinkingBubble(
    peer: String,
    elapsedSec: Int,
    onCancel: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Thinking on $peer…",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (elapsedSec > 0) "Running sandboxed prompt (${elapsedSec}s)" else "Sending sandboxed prompt…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onCancel) {
                Text("Cancel")
            }
        }
    }
}

private fun formatRelativeAge(tsMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - tsMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "just now"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86400L}d ago"
    }
}

private fun postReplyNotification(ctx: Context, peer: String, prompt: String, reply: String) {
    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val chId = "agy_replies"
    if (nm.getNotificationChannel(chId) == null) {
        nm.createNotificationChannel(
            NotificationChannel(chId, "Antigravity Replies", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }
    val n = NotificationCompat.Builder(ctx, chId)
        .setSmallIcon(R.drawable.ic_ask)
        .setContentTitle("Antigravity ($peer): ${prompt.take(40)}")
        .setContentText(reply.take(120))
        .setStyle(NotificationCompat.BigTextStyle().bigText(reply.take(1200)))
        .setAutoCancel(true)
        .build()
    runCatching { nm.notify(1042, n) }
}
