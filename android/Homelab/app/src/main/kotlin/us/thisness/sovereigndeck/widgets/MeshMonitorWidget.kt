package us.thisness.sovereigndeck.widgets

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import us.thisness.sovereigndeck.MainActivity
import us.thisness.sovereigndeck.R
import us.thisness.sovereigndeck.data.DeckSnapshot
import us.thisness.sovereigndeck.data.MeshStateStore

class MeshMonitorWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = MeshStateStore.read(context)
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("tab", "hub")
        }

        provideContent {
            GlanceTheme {
                MeshMonitorContent(
                    snap = snap,
                    openMonitorAction = actionStartActivity(openAppIntent),
                )
            }
        }
    }
}

private fun shortPeer(name: String): String = when {
    name.contains("win", ignoreCase = true) || name.contains("legion", ignoreCase = true) -> "Win"
    name.contains("mac", ignoreCase = true) || name.contains("book", ignoreCase = true) -> "Mac"
    name.contains("homelab", ignoreCase = true) || name.contains("zima", ignoreCase = true) -> "Host"
    name.contains("pixel", ignoreCase = true) -> "Pixel"
    else -> name.take(10)
}

@Composable
private fun MeshMonitorContent(
    snap: DeckSnapshot,
    openMonitorAction: Action,
) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(12.dp),
    ) {
        // Header: Mac, Windows & Host live RTT/running chips + SSH pill + Refresh
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val macLabel = when {
                !snap.mbookOnline -> "○ Mac"
                snap.mbookActiveJobs > 0 -> "● Mac (${snap.mbookActiveJobs})"
                else -> "● Mac"
            }
            val winLabel = when {
                !snap.legionOnline -> "○ Win"
                snap.legionActiveJobs > 0 -> "● Win (${snap.legionActiveJobs})"
                else -> "● Win"
            }
            val zimaLabel = when {
                !snap.zimaOnline -> "○ Zima"
                snap.zimaActiveJobs > 0 -> "● Zima (${snap.zimaActiveJobs})"
                else -> "● Zima"
            }
            PeerBadge(label = macLabel, online = snap.mbookOnline, busy = snap.mbookActiveJobs > 0)
            Spacer(GlanceModifier.width(4.dp))
            PeerBadge(label = winLabel, online = snap.legionOnline, busy = snap.legionActiveJobs > 0)
            Spacer(GlanceModifier.width(4.dp))
            PeerBadge(label = zimaLabel, online = snap.zimaOnline, busy = snap.zimaActiveJobs > 0)
            if (snap.totalSshSessions > 0) {
                Spacer(GlanceModifier.width(5.dp))
                Box(
                    modifier = GlanceModifier
                        .cornerRadius(10.dp)
                        .background(GlanceTheme.colors.tertiaryContainer)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "SSH ${snap.totalSshSessions}",
                        style = TextStyle(
                            color = GlanceTheme.colors.onTertiaryContainer,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            Box(
                modifier = GlanceModifier
                    .size(28.dp)
                    .cornerRadius(14.dp)
                    .background(GlanceTheme.colors.secondaryContainer)
                    .clickable(actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "refresh"))),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_refresh),
                    contentDescription = "Refresh Mesh",
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                    modifier = GlanceModifier.size(16.dp),
                )
            }
        }

        Spacer(GlanceModifier.height(7.dp))

        // Live Middle Body: active running job + Kill button, OR latest 2 mesh events
        if (snap.totalActiveJobs > 0 && snap.runningJobId.isNotBlank()) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .defaultWeight()
                    .cornerRadius(14.dp)
                    .background(GlanceTheme.colors.tertiaryContainer)
                    .clickable(openMonitorAction)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = "▶ RUNNING on ${shortPeer(snap.runningJobPeer)} (${snap.totalActiveJobs} active)",
                        style = TextStyle(
                            color = GlanceTheme.colors.onTertiaryContainer,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                    Text(
                        text = snap.runningJobSummary.ifBlank { snap.runningJobId },
                        style = TextStyle(
                            color = GlanceTheme.colors.onTertiaryContainer,
                            fontSize = 11.sp,
                        ),
                        maxLines = 1,
                    )
                }
                Spacer(GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .cornerRadius(12.dp)
                        .background(GlanceTheme.colors.error)
                        .clickable(actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "kill_active")))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Kill",
                        style = TextStyle(
                            color = GlanceTheme.colors.onError,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }
            }
        } else {
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .defaultWeight()
                    .cornerRadius(14.dp)
                    .background(GlanceTheme.colors.surfaceVariant)
                    .clickable(openMonitorAction)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val topEvents = snap.recentMeshEvents.take(2)
                if (topEvents.isEmpty()) {
                    Text(
                        text = "Idle · Tap ⟳ to sync cross-peer activity",
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 11.sp,
                        ),
                        maxLines = 1,
                    )
                } else {
                    topEvents.forEachIndexed { idx, ev ->
                        val mark = if (ev.status == "ok") "✓" else "!"
                        val line = "$mark ${shortPeer(ev.sourcePeer)}→${shortPeer(ev.targetPeer)} · ${ev.summary}"
                        Text(
                            text = line,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = if (idx == 0) FontWeight.Medium else FontWeight.Normal,
                            ),
                            maxLines = 1,
                        )
                        if (idx == 0 && topEvents.size > 1) {
                            Spacer(GlanceModifier.height(2.dp))
                        }
                    }
                }
            }
        }

        Spacer(GlanceModifier.height(7.dp))

        // Bottom Controls: Displays Off (Awake) | Wake All | Live Feed
        Row(
            modifier = GlanceModifier.fillMaxWidth().height(34.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonitorActionPill(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_moon,
                label = "Displays Off",
                primary = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "displays_off")),
            )
            Spacer(GlanceModifier.width(6.dp))
            MonitorActionPill(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_wake,
                label = "Wake All",
                primary = false,
                onClick = actionRunCallback<MeshActionCallback>(actionParametersOf(PARAM_ACTION to "displays_wake")),
            )
            Spacer(GlanceModifier.width(6.dp))
            MonitorActionPill(
                modifier = GlanceModifier.defaultWeight().fillMaxSize(),
                iconRes = R.drawable.ic_monitor,
                label = "Live Feed",
                primary = true,
                onClick = openMonitorAction,
            )
        }
    }
}

@Composable
private fun PeerBadge(label: String, online: Boolean, busy: Boolean) {
    val bg = when {
        busy -> GlanceTheme.colors.tertiaryContainer
        online -> GlanceTheme.colors.primaryContainer
        else -> GlanceTheme.colors.surfaceVariant
    }
    val fg = when {
        busy -> GlanceTheme.colors.onTertiaryContainer
        online -> GlanceTheme.colors.onPrimaryContainer
        else -> GlanceTheme.colors.onSurfaceVariant
    }
    Box(
        modifier = GlanceModifier
            .cornerRadius(12.dp)
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            style = TextStyle(color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
    }
}

@Composable
private fun MonitorActionPill(
    modifier: GlanceModifier,
    iconRes: Int,
    label: String,
    primary: Boolean,
    onClick: Action,
) {
    val bg = if (primary) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.secondaryContainer
    val fg = if (primary) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSecondaryContainer
    Row(
        modifier = modifier
            .cornerRadius(14.dp)
            .background(bg)
            .clickable(onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = label,
            colorFilter = ColorFilter.tint(fg),
            modifier = GlanceModifier.size(14.dp),
        )
        Spacer(GlanceModifier.width(4.dp))
        Text(
            text = label,
            style = TextStyle(color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
    }
}

class MeshMonitorWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MeshMonitorWidget()
}
