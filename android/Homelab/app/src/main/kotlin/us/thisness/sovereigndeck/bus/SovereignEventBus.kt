package us.thisness.sovereigndeck.bus

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import us.thisness.sovereigndeck.beacon.DeskBeaconService
import us.thisness.sovereigndeck.data.SovereignClient
import us.thisness.sovereigndeck.telemetry.TelemetryCollector
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * Preferences & telemetry for the real-time Notification & Sensor Event Bus:
 *  1) <200ms 2FA OTP extraction & clipboard mirror to provisioned workstations
 *  2) Urgent alert / deadline auto-capture into your provisioned homelab host
 *  3) Opt-in late-night wireless dock automation (Wind Down lights + Display Off & Mute)
 */
object EventBusPrefs {
    private const val PREFS = "sovereign_event_bus_prefs"
    private const val KEY_OTP_MIRROR = "otp_mirror_enabled"
    private const val KEY_URGENT_LIFE = "urgent_life_capture_enabled"
    private const val KEY_LATE_DOCK = "late_night_dock_enabled"
    private const val KEY_OTP_COUNT = "otp_mirrored_count"
    private const val KEY_LAST_OTP_APP = "last_otp_app"
    private const val KEY_LAST_OTP_MS = "last_otp_ms"
    private const val KEY_LIFE_COUNT = "life_captured_count"
    private const val KEY_LAST_EVENT = "last_event_summary"
    private const val KEY_LAST_DOCK_FIRE_MS = "last_dock_scene_ms"

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isOtpMirrorEnabled(ctx: Context): Boolean = p(ctx).getBoolean(KEY_OTP_MIRROR, true)
    fun setOtpMirrorEnabled(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean(KEY_OTP_MIRROR, on).apply()

    fun isUrgentLifeEnabled(ctx: Context): Boolean = p(ctx).getBoolean(KEY_URGENT_LIFE, true)
    fun setUrgentLifeEnabled(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean(KEY_URGENT_LIFE, on).apply()

    fun isLateNightDockEnabled(ctx: Context): Boolean = p(ctx).getBoolean(KEY_LATE_DOCK, false)
    fun setLateNightDockEnabled(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean(KEY_LATE_DOCK, on).apply()

    fun otpCount(ctx: Context): Int = p(ctx).getInt(KEY_OTP_COUNT, 0)
    fun lifeCount(ctx: Context): Int = p(ctx).getInt(KEY_LIFE_COUNT, 0)
    fun lastEvent(ctx: Context): String = p(ctx).getString(KEY_LAST_EVENT, "") ?: ""
    fun lastOtpApp(ctx: Context): String = p(ctx).getString(KEY_LAST_OTP_APP, "") ?: ""
    fun lastOtpMs(ctx: Context): Long = p(ctx).getLong(KEY_LAST_OTP_MS, 0L)

    fun recordOtpMirrored(ctx: Context, appLabel: String, peersSummary: String) {
        val prefs = p(ctx)
        prefs.edit()
            .putInt(KEY_OTP_COUNT, prefs.getInt(KEY_OTP_COUNT, 0) + 1)
            .putString(KEY_LAST_OTP_APP, appLabel)
            .putLong(KEY_LAST_OTP_MS, System.currentTimeMillis())
            .putString(KEY_LAST_EVENT, "OTP from $appLabel → $peersSummary")
            .apply()
    }

    fun recordLifeCapture(ctx: Context, title: String) {
        val prefs = p(ctx)
        prefs.edit()
            .putInt(KEY_LIFE_COUNT, prefs.getInt(KEY_LIFE_COUNT, 0) + 1)
            .putString(KEY_LAST_EVENT, "Life capture: ${title.take(48)}")
            .apply()
    }

    fun isListenerGranted(ctx: Context): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        val expected = ComponentName(ctx, SovereignNotificationListener::class.java).flattenToString()
        return flat.contains(expected) || flat.contains("${ctx.packageName}/.bus.SovereignNotificationListener")
    }

    /**
     * Triggered by DeskBeaconService when wireless dock transitions false -> true.
     * Fires late-night Wind Down + Display Off & Mute only if opted in and hour is 23:00–05:59.
     */
    @JvmStatic
    fun onWirelessDockConnected(ctx: Context) {
        if (!isLateNightDockEnabled(ctx)) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val isLateNight = (hour >= 23 || hour < 6)
        if (!isLateNight) return

        val now = System.currentTimeMillis()
        val lastFire = p(ctx).getLong(KEY_LAST_DOCK_FIRE_MS, 0L)
        if (now - lastFire < 4L * 60L * 60L * 1000L) return
        p(ctx).edit()
            .putLong(KEY_LAST_DOCK_FIRE_MS, now)
            .putString(KEY_LAST_EVENT, "Late-night wireless dock → Wind Down + Bedtime")
            .apply()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { SovereignClient.runCrossDomainScene(ctx.applicationContext, "wind_down") }
            runCatching { DeskBeaconService.setSleepMode(ctx.applicationContext, true) }
        }
    }
}

/**
 * Real-time Android NotificationListenerService powering:
 *  - <200ms 2FA OTP clipboard mirroring to provisioned workstations (zero plaintext logging)
 *  - Automatic capture for urgent deadlines / security alerts
 */
class SovereignNotificationListener : NotificationListenerService() {
    companion object {
        private const val TAG = "SovereignNotifBus"
        @Volatile
        private var activeInstance: SovereignNotificationListener? = null

        private val SENSITIVE_PKGS = setOf(
            "com.onepassword.android",
            "com.robinhood.android",
            "com.robinhood.money",
            "com.google.android.apps.authenticator2",
        )

        private val VOIP_CALL_PKGS = setOf(
            "com.whatsapp",
            "org.thoughtcrime.securesms",
            "com.beeper.android",
            "com.Slack",
            "com.twitter.android",
            "org.telegram.messenger",
        )

        @JvmStatic
        fun getActiveNotificationsSnapshot(): JSONArray {
            val arr = JSONArray()
            val inst = activeInstance ?: return arr
            val list = runCatching { inst.activeNotifications }.getOrNull() ?: return arr
            for (sbn in list.take(40)) {
                val pkg = sbn.packageName ?: continue
                if (pkg in SENSITIVE_PKGS) continue
                val extras = sbn.notification?.extras
                val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                val combined = "$title $text"
                val redactedText = if (extractOtpCode(combined) != null) "[OTP_REDACTED]" else text.take(180)
                val o = JSONObject()
                o.put("package", pkg)
                o.put("title", title.take(100))
                o.put("text", redactedText)
                o.put("post_time_ms", sbn.postTime)
                o.put("ongoing", sbn.isOngoing)
                arr.put(o)
            }
            return arr
        }

        private val OTP_CONTEXT_RE = Regex(
            "(?i)\\b(code|otp|passcode|pin|verification|verify|2fa|two-factor|one-time|security code|login code|sign-in|sign in|authenticate|confirm|auth)\\b",
        )
        private val OTP_EXPLICIT_RE = Regex(
            "(?i)(?:code|otp|passcode|pin|verification|one-time|token|security code|login code)\\s*(?:is|:|#|-)?\\s*([A-Z0-9]{4,8}|\\d{3}[\\- ]\\d{3})\\b",
        )
        private val OTP_FALLBACK_DIGITS_RE = Regex("(?<!\\d)(\\d{6,8}|\\d{3}-\\d{3})(?!\\d)")

        private val URGENT_RE = Regex(
            "(?i)\\b(final notice|past due|overdue|action required|urgent|deadline|court|summons|fraud alert|unusual sign-in|account suspended|payment failed)\\b",
        )

        private val MESSAGING_OR_MAIL_PKGS = setOf(
            "com.google.android.apps.messaging",
            "com.beeper.android",
            "com.fastmail.app",
            "com.google.android.gm",
            "org.thoughtcrime.securesms",
            "com.whatsapp",
            "org.telegram.messenger",
            "com.google.android.dialer",
        )

        /** Pure extraction helper (safe to unit-test or call directly). */
        fun extractOtpCode(combinedText: String): String? {
            if (combinedText.length < 6 || !OTP_CONTEXT_RE.containsMatchIn(combinedText)) return null
            val m1 = OTP_EXPLICIT_RE.find(combinedText)
            if (m1 != null) {
                val raw = m1.groupValues[1].replace("-", "").replace(" ", "")
                if (raw.any { it.isDigit() } && raw.length in 4..8 && !isLikelyYear(raw)) {
                    return raw
                }
            }
            val m2 = OTP_FALLBACK_DIGITS_RE.find(combinedText)
            if (m2 != null) {
                val raw = m2.groupValues[1].replace("-", "")
                if (raw.length in 6..8 && !isLikelyYear(raw)) {
                    return raw
                }
            }
            return null
        }

        private fun isLikelyYear(s: String): Boolean {
            if (s.length != 4) return false
            val n = s.toIntOrNull() ?: return false
            return n in 1990..2035
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recentOtpCache = ConcurrentHashMap<String, Long>()
    private val recentUrgentCache = ConcurrentHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        super.onInterruptionFilterChanged(interruptionFilter)
        runCatching { DeskBeaconService.requestBedtimeCheck(applicationContext) }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return
        if (sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        val combined = listOf(title, text).filter { it.isNotBlank() }.joinToString(" — ")
        if (combined.isBlank()) return

        val appLabel = resolveAppLabel(pkg)
        val now = System.currentTimeMillis()

        // 0a. Dual-Path RCS/SMS Notification Capture -> SmsMmsSyncEngine (+ RemoteInput reply handle)
        if (pkg == "com.google.android.apps.messaging") {
            val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
                .ifBlank { title }
            val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
            val syncEngine = SmsMmsSyncEngine.get(applicationContext)

            // Capture RemoteInput reply action for direct RCS fallback replies when libgm is offline
            sbn.notification?.actions?.forEach { act ->
                val ri = act.remoteInputs?.firstOrNull()
                if (ri != null && act.actionIntent != null) {
                    syncEngine.registerReplyHandle(
                        key = sbn.key ?: convTitle,
                        title = convTitle,
                        pi = act.actionIntent,
                        resultKey = ri.resultKey,
                    )
                }
            }

            // Parse MessagingStyle bundle list if present; otherwise fall back to title/text
            val msgBundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (msgBundles != null && msgBundles.isNotEmpty()) {
                val lastBundle = msgBundles.lastOrNull() as? android.os.Bundle
                val msgText = lastBundle?.getCharSequence("text")?.toString()?.trim().orEmpty().ifBlank { text }
                val sender = lastBundle?.getCharSequence("sender")?.toString()?.trim().orEmpty()
                    .ifBlank {
                        val person = lastBundle?.getParcelable<android.app.Person>("sender_person")
                        person?.name?.toString()?.trim().orEmpty()
                    }
                    .ifBlank { title }
                val msgTime = lastBundle?.getLong("time", sbn.postTime) ?: sbn.postTime
                if (msgText.isNotBlank()) {
                    syncEngine.enqueueNotificationMessage(
                        threadTitle = convTitle,
                        senderName = sender,
                        body = msgText,
                        isGroup = isGroup,
                        tsMs = msgTime,
                        protocol = "rcs",
                    )
                }
            } else if (text.isNotBlank()) {
                syncEngine.enqueueNotificationMessage(
                    threadTitle = convTitle,
                    senderName = title,
                    body = text,
                    isGroup = isGroup,
                    tsMs = sbn.postTime,
                    protocol = "rcs",
                )
            }
        }

        // 0. Pixel Call Notes & VoIP/OTT Call tracking -> SovereignCallTracker
        if (pkg == "com.google.android.dialer" && combined.contains("call note", true)) {
            TelemetryCollector.get(applicationContext).recordExternalCallOrNote(
                "PIXEL_CALL_NOTES",
                "NOTE",
                title.ifBlank { "Pixel Call Note Ready" }.take(100),
                "READY_TO_SHARE",
                combined.take(400),
            )
        } else if (pkg in VOIP_CALL_PKGS && (combined.contains("incoming call", true)
                || combined.contains("missed call", true)
                || combined.contains("voice call", true)
                || combined.contains("video call", true))) {
            val dir = if (combined.contains("missed", true)) "MISSED" else "INCOMING"
            TelemetryCollector.get(applicationContext).recordExternalCallOrNote(
                "OTT_VOIP:$appLabel",
                dir,
                title.ifBlank { appLabel }.take(100),
                "NONE",
                combined.take(240),
            )
        }

        // 1. <200ms 2FA OTP Clipboard Mirror to workstations
        if (EventBusPrefs.isOtpMirrorEnabled(applicationContext)) {
            val otp = extractOtpCode(combined)
            if (otp != null) {
                val prev = recentOtpCache[otp] ?: 0L
                if (now - prev > 90_000L) {
                    recentOtpCache[otp] = now
                    pruneOld(recentOtpCache, now, 180_000L)
                    Log.i(TAG, "Detected ${otp.length}-char OTP from $appLabel -> mirroring to workstations")
                    scope.launch {
                        val summary = SovereignClient.pushClipboardToWorkstations(
                            applicationContext,
                            text = otp,
                            kind = "otp",
                            sourceApp = appLabel,
                        )
                        EventBusPrefs.recordOtpMirrored(applicationContext, appLabel, summary)
                    }
                }
                return // Do not treat OTP SMS as a Life task
            }
        }

        // 2. Urgent / Deadline Alert -> Automatic P1/P0 capture
        if (EventBusPrefs.isUrgentLifeEnabled(applicationContext) && pkg in MESSAGING_OR_MAIL_PKGS) {
            if (URGENT_RE.containsMatchIn(combined)) {
                val dedupeKey = "$pkg:${title.take(40)}:${text.take(40)}"
                val prev = recentUrgentCache[dedupeKey] ?: 0L
                if (now - prev > 15L * 60L * 1000L) {
                    recentUrgentCache[dedupeKey] = now
                    pruneOld(recentUrgentCache, now, 30L * 60L * 1000L)
                    val priority = if (combined.contains("fraud", true) || combined.contains("court", true) || combined.contains("final notice", true)) "P0" else "P1"
                    val captureTitle = "[$appLabel] ${title.ifBlank { text.take(80) }}".take(160)
                    scope.launch {
                        val (ok, _) = SovereignClient.captureToLifeOs(
                            applicationContext,
                            title = captureTitle,
                            summary = combined.take(600),
                            priority = priority,
                            sourceApp = appLabel,
                        )
                        if (ok) {
                            EventBusPrefs.recordLifeCapture(applicationContext, captureTitle)
                        }
                    }
                }
            }
        }
    }

    private fun resolveAppLabel(pkg: String): String = runCatching {
        val ai = packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(ai).toString().take(32)
    }.getOrDefault(pkg.substringAfterLast('.'))

    private fun pruneOld(map: ConcurrentHashMap<String, Long>, now: Long, maxAgeMs: Long) {
        if (map.size <= 32) return
        val it = map.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value > maxAgeMs) it.remove()
        }
    }
}
