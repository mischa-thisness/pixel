package us.thisness.sovereigndeck.bus

import android.Manifest
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import us.thisness.sovereigndeck.data.MeshStateStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dual-path zero-cloud SMS/MMS/RCS-notification sync engine for Android -> messages-mesh.
 *
 * - Observes content://sms and content://mms (including MMS image/audio parts) with durable SQLite outbox.
 * - Receives real-time MessagingStyle RCS payloads & RemoteInput reply handles from SovereignNotificationListener.
 * - POSTs batches over Tailscale HTTPS :8447 with deterministic failover across provisioned mesh peers.
 * - Provides local offline SMS read + SmsManager/RemoteInput send fallback on :1822/mcp.
 */
class SmsMmsSyncEngine private constructor(private val appCtx: Context) {

    data class ReplyHandle(
        val pendingIntent: PendingIntent,
        val resultKey: String,
        val title: String,
        val capturedAtMs: Long,
    )

    companion object {
        private const val TAG = "SmsMmsSync"
        private const val PREFS = "sovereign_sms_sync_prefs"
        private const val KEY_LAST_SMS_ID = "last_sms_id"
        private const val KEY_LAST_MMS_ID = "last_mms_id"
        private const val MAX_MMS_BLOB_BYTES = 8 * 1024 * 1024

        @Volatile
        private var INSTANCE: SmsMmsSyncEngine? = null

        @JvmStatic
        fun get(ctx: Context): SmsMmsSyncEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SmsMmsSyncEngine(ctx.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val outboxDb = OutboxDbHelper(appCtx)
    private val contactCache = ConcurrentHashMap<String, String>()
    private val replyHandles = ConcurrentHashMap<String, ReplyHandle>()
    private val started = AtomicBoolean(false)
    private val flushing = AtomicBoolean(false)

    private var observerThread: HandlerThread? = null
    private var smsObserver: ContentObserver? = null
    private var mmsObserver: ContentObserver? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    @Volatile private var lastPushOkMs: Long = 0L
    @Volatile private var lastPushTarget: String = ""
    @Volatile private var lastPushError: String = ""
    @Volatile private var totalPushed: Long = 0L

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val ht = HandlerThread("SmsMmsObserver").apply { start() }
        observerThread = ht
        val h = Handler(ht.looper)

        if (hasReadSmsPermission()) {
            smsObserver = object : ContentObserver(h) {
                override fun onChange(selfChange: Boolean) {
                    exec.execute { scanNewSmsAndMms(initialBackfill = false) }
                }
            }
            mmsObserver = object : ContentObserver(h) {
                override fun onChange(selfChange: Boolean) {
                    exec.execute { scanNewSmsAndMms(initialBackfill = false) }
                }
            }
            runCatching {
                appCtx.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, smsObserver!!)
                appCtx.contentResolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, mmsObserver!!)
            }.onFailure { Log.w(TAG, "registerContentObserver failed: ${it.message}") }
        }

        // Flush outbox immediately whenever connectivity returns
        runCatching {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    exec.execute { flushOutbox("net_available") }
                }
            }
            cm?.registerDefaultNetworkCallback(cb)
            netCallback = cb
        }

        // Initial scan + periodic sync & watchdog heartbeat every 4 minutes
        exec.schedule({ scanNewSmsAndMms(initialBackfill = true) }, 3, TimeUnit.SECONDS)
        exec.scheduleWithFixedDelay({
            scanNewSmsAndMms(initialBackfill = false)
            flushOutbox("periodic")
            sendHeartbeatIfQuiet()
        }, 60, 240, TimeUnit.SECONDS)
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        runCatching { smsObserver?.let { appCtx.contentResolver.unregisterContentObserver(it) } }
        runCatching { mmsObserver?.let { appCtx.contentResolver.unregisterContentObserver(it) } }
        runCatching {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            netCallback?.let { cm?.unregisterNetworkCallback(it) }
        }
        observerThread?.quitSafely()
        observerThread = null
    }

    fun hasReadSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasSendSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(appCtx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun onSmsBroadcastReceived() {
        exec.execute {
            runCatching { Thread.sleep(450) } // Allow Telephony provider insert to commit
            scanNewSmsAndMms(initialBackfill = false)
        }
    }

    fun registerReplyHandle(key: String, title: String, pi: PendingIntent, resultKey: String) {
        val normKey = key.trim().lowercase()
        val rh = ReplyHandle(pi, resultKey, title, System.currentTimeMillis())
        if (normKey.isNotEmpty()) replyHandles[normKey] = rh
        val normTitle = title.trim().lowercase()
        if (normTitle.isNotEmpty()) replyHandles[normTitle] = rh
        // Prune stale handles > 30 min
        val cutoff = System.currentTimeMillis() - 30L * 60L * 1000L
        replyHandles.entries.removeIf { it.value.capturedAtMs < cutoff }
    }

    fun enqueueNotificationMessage(
        threadTitle: String,
        senderName: String,
        body: String,
        isGroup: Boolean,
        tsMs: Long,
        protocol: String = "rcs",
    ) {
        if (body.isBlank()) return
        val item = JSONObject().apply {
            put("address", "")
            put("sender_name", senderName.ifBlank { threadTitle })
            put("thread_title", threadTitle.ifBlank { senderName })
            put("is_group", isGroup)
            put("direction", "in")
            put("protocol", protocol)
            put("body", body)
            put("ts_ms", if (tsMs > 0L) tsMs else System.currentTimeMillis())
        }
        outboxDb.enqueue("notification_listener", item.toString())
        exec.execute { flushOutbox("notification_listener") }
    }

    fun syncNowSync(): JSONObject {
        scanNewSmsAndMms(initialBackfill = false)
        flushOutbox("manual")
        return getStatusJson()
    }

    fun getStatusJson(): JSONObject = JSONObject().apply {
        put("ok", true)
        put("read_sms_granted", hasReadSmsPermission())
        put("send_sms_granted", hasSendSmsPermission())
        put("pending_outbox", outboxDb.count())
        put("total_pushed", totalPushed)
        put("last_push_ok_ms", lastPushOkMs)
        put("last_push_target", lastPushTarget)
        put("last_push_error", lastPushError)
        put("active_reply_handles", replyHandles.size)
    }

    fun queryLocalRecent(limit: Int = 25): JSONObject {
        val lim = limit.coerceIn(1, 100)
        val out = JSONObject()
        if (!hasReadSmsPermission()) {
            return out.put("ok", false).put("error", "read_sms_permission_not_granted")
        }
        val arr = JSONArray()
        runCatching {
            appCtx.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("_id", "address", "body", "date", "type"),
                null, null, "date DESC",
            )?.use { c ->
                var n = 0
                while (c.moveToNext() && n < lim) {
                    val id = c.getLong(0)
                    val addr = c.getString(1).orEmpty()
                    val body = c.getString(2).orEmpty()
                    val dateMs = c.getLong(3)
                    val type = c.getInt(4)
                    val dir = if (type == Telephony.Sms.MESSAGE_TYPE_INBOX) "in" else "out"
                    arr.put(JSONObject().apply {
                        put("android_id", "sms:$id")
                        put("address", addr)
                        put("sender_name", resolveContactName(addr))
                        put("direction", dir)
                        put("protocol", "sms")
                        put("body", body)
                        put("ts_ms", dateMs)
                    })
                    n++
                }
            }
        }.onFailure {
            return out.put("ok", false).put("error", it.message ?: "query_failed")
        }
        return out.put("ok", true).put("count", arr.length()).put("messages", arr)
    }

    fun sendMessageFallback(address: String, title: String, body: String): JSONObject {
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return JSONObject().put("ok", false).put("error", "empty_body")

        // 1. Try active Google Messages RemoteInput reply handle first (works for RCS threads!)
        val lookupKeys = listOf(title.trim().lowercase(), address.trim().lowercase()).filter { it.isNotEmpty() }
        for (k in lookupKeys) {
            val rh = replyHandles[k]
            if (rh != null && System.currentTimeMillis() - rh.capturedAtMs < 30L * 60L * 1000L) {
                val ok = runCatching {
                    val fillIntent = Intent()
                    val results = Bundle().apply { putCharSequence(rh.resultKey, cleanBody) }
                    RemoteInput.addResultsToIntent(
                        arrayOf(RemoteInput.Builder(rh.resultKey).build()),
                        fillIntent,
                        results,
                    )
                    rh.pendingIntent.send(appCtx, 0, fillIntent)
                    true
                }.getOrDefault(false)
                if (ok) {
                    return JSONObject().put("ok", true).put("route", "notification_remote_input")
                }
            }
        }

        // 2. Fallback to native Android SmsManager for direct carrier SMS
        if (!hasSendSmsPermission()) {
            return JSONObject().put("ok", false).put("error", "send_sms_permission_not_granted")
        }
        val cleanAddr = address.trim()
        if (cleanAddr.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "missing_address")
        }
        return runCatching {
            val sm = appCtx.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            val parts = sm.divideMessage(cleanBody)
            if (parts.size > 1) {
                sm.sendMultipartTextMessage(cleanAddr, null, parts, null, null)
            } else {
                sm.sendTextMessage(cleanAddr, null, cleanBody, null, null)
            }
            JSONObject().put("ok", true).put("route", "android_sms_manager")
        }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: "sms_send_failed")
        }
    }

    private fun scanNewSmsAndMms(initialBackfill: Boolean) {
        if (!hasReadSmsPermission()) return
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var lastSmsId = prefs.getLong(KEY_LAST_SMS_ID, 0L)
        var lastMmsId = prefs.getLong(KEY_LAST_MMS_ID, 0L)

        // 1. Scan SMS
        val smsLimit = if (initialBackfill && lastSmsId == 0L) 150 else 50
        runCatching {
            val sel = if (lastSmsId > 0L) "_id > ?" else null
            val selArgs = if (lastSmsId > 0L) arrayOf(lastSmsId.toString()) else null
            val order = if (lastSmsId > 0L) "_id ASC" else "_id DESC"
            appCtx.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("_id", "address", "body", "date", "type"),
                sel, selArgs, order,
            )?.use { c ->
                val collected = mutableListOf<Pair<Long, JSONObject>>()
                while (c.moveToNext() && collected.size < smsLimit) {
                    val id = c.getLong(0)
                    val addr = c.getString(1).orEmpty().trim()
                    val body = c.getString(2).orEmpty()
                    val dateMs = c.getLong(3)
                    val type = c.getInt(4)
                    if (type != Telephony.Sms.MESSAGE_TYPE_INBOX && type != Telephony.Sms.MESSAGE_TYPE_SENT) continue
                    val dir = if (type == Telephony.Sms.MESSAGE_TYPE_INBOX) "in" else "out"
                    val name = resolveContactName(addr)
                    val item = JSONObject().apply {
                        put("android_id", "sms:$id")
                        put("address", addr)
                        put("sender_name", if (dir == "out") MeshStateStore.getOwnerName(appCtx) else name.ifBlank { addr })
                        put("thread_title", name.ifBlank { addr })
                        put("is_group", false)
                        put("direction", dir)
                        put("protocol", "sms")
                        put("body", body)
                        put("ts_ms", dateMs)
                    }
                    collected.add(id to item)
                }
                collected.sortedBy { it.first }.forEach { (id, obj) ->
                    outboxDb.enqueue("sms_observer", obj.toString())
                    if (id > lastSmsId) lastSmsId = id
                }
            }
        }.onFailure { Log.w(TAG, "SMS scan error: ${it.message}") }

        // 2. Scan MMS (text + media parts)
        val mmsLimit = if (initialBackfill && lastMmsId == 0L) 50 else 25
        runCatching {
            val sel = if (lastMmsId > 0L) "_id > ?" else null
            val selArgs = if (lastMmsId > 0L) arrayOf(lastMmsId.toString()) else null
            val order = if (lastMmsId > 0L) "_id ASC" else "_id DESC"
            appCtx.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                arrayOf("_id", "date", "msg_box"),
                sel, selArgs, order,
            )?.use { c ->
                val collected = mutableListOf<Pair<Long, JSONObject>>()
                while (c.moveToNext() && collected.size < mmsLimit) {
                    val id = c.getLong(0)
                    val dateSec = c.getLong(1)
                    val box = c.getInt(2)
                    if (box != Telephony.Mms.MESSAGE_BOX_INBOX && box != Telephony.Mms.MESSAGE_BOX_SENT) continue
                    val dir = if (box == Telephony.Mms.MESSAGE_BOX_INBOX) "in" else "out"
                    val (senderAddr, participants) = readMmsAddresses(id, dir == "in")
                    val (bodyText, mediaArr) = readMmsParts(id)
                    if (bodyText.isBlank() && mediaArr.length() == 0) {
                        if (id > lastMmsId) lastMmsId = id
                        continue
                    }
                    val resolvedName = if (senderAddr.isNotEmpty()) resolveContactName(senderAddr) else ""
                    val partJson = JSONArray()
                    participants.forEach { partJson.put(it) }
                    val item = JSONObject().apply {
                        put("android_id", "mms:$id")
                        put("address", senderAddr)
                        put("participants", partJson)
                        put("sender_name", if (dir == "out") MeshStateStore.getOwnerName(appCtx) else resolvedName.ifBlank { senderAddr })
                        put("thread_title", if (participants.size == 1) resolveContactName(participants[0]).ifBlank { participants[0] } else "")
                        put("is_group", participants.size > 1)
                        put("direction", dir)
                        put("protocol", "mms")
                        put("body", bodyText)
                        put("ts_ms", dateSec * 1000L)
                        if (mediaArr.length() > 0) put("media", mediaArr)
                    }
                    collected.add(id to item)
                }
                collected.sortedBy { it.first }.forEach { (id, obj) ->
                    outboxDb.enqueue("mms_observer", obj.toString())
                    if (id > lastMmsId) lastMmsId = id
                }
            }
        }.onFailure { Log.w(TAG, "MMS scan error: ${it.message}") }

        prefs.edit().putLong(KEY_LAST_SMS_ID, lastSmsId).putLong(KEY_LAST_MMS_ID, lastMmsId).apply()
        flushOutbox("scan")
    }

    private fun readMmsAddresses(mmsId: Long, isInbound: Boolean): Pair<String, List<String>> {
        var fromAddr = ""
        val others = linkedSetOf<String>()
        val myNum = runCatching {
            val tm = appCtx.getSystemService(android.telephony.TelephonyManager::class.java)
            tm?.line1Number?.replace(Regex("[^\\d]"), "")?.takeLast(10).orEmpty()
        }.getOrDefault("")
        runCatching {
            val uri = Uri.parse("content://mms/$mmsId/addr")
            appCtx.contentResolver.query(uri, arrayOf("address", "type"), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val addr = c.getString(0).orEmpty().trim()
                    val addrType = c.getInt(1) // 137 = FROM, 151 = TO, 130 = CC
                    if (addr.isEmpty() || addr.equals("insert-address-token", true)) continue
                    val last10 = addr.replace(Regex("[^\\d]"), "").takeLast(10)
                    val isSelf = myNum.length == 10 && last10 == myNum
                    if (addrType == 137) {
                        fromAddr = addr
                        if (!isSelf) others.add(addr)
                    } else if ((addrType == 151 || addrType == 130) && !isSelf) {
                        others.add(addr)
                    }
                }
            }
        }
        if (others.isEmpty() && isInbound && fromAddr.isNotEmpty()) others.add(fromAddr)
        return fromAddr to others.toList()
    }

    private fun readMmsParts(mmsId: Long): Pair<String, JSONArray> {
        val sb = StringBuilder()
        val mediaArr = JSONArray()
        runCatching {
            val uri = Uri.parse("content://mms/$mmsId/part")
            appCtx.contentResolver.query(uri, arrayOf("_id", "ct", "text", "name", "_data"), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val partId = c.getString(0).orEmpty()
                    val ct = c.getString(1).orEmpty().lowercase()
                    val txt = c.getString(2).orEmpty()
                    val name = c.getString(3).orEmpty()
                    val dataCol = c.getString(4)
                    if (ct == "text/plain") {
                        if (txt.isNotEmpty()) {
                            if (sb.isNotEmpty()) sb.append("\n")
                            sb.append(txt)
                        } else if (!dataCol.isNullOrEmpty()) {
                            val bytes = readPartBytes(partId)
                            if (bytes != null && bytes.isNotEmpty()) {
                                if (sb.isNotEmpty()) sb.append("\n")
                                sb.append(String(bytes, Charsets.UTF_8))
                            }
                        }
                    } else if (ct.startsWith("image/") || ct.startsWith("audio/") || ct.startsWith("video/") || ct == "application/pdf") {
                        val bytes = readPartBytes(partId)
                        if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_MMS_BLOB_BYTES) {
                            val mediaObj = JSONObject().apply {
                                put("filename", name.ifBlank { "mms_$partId" })
                                put("mime_type", ct)
                            }
                            if (bytes.size > 256 * 1024) {
                                val dir = File(appCtx.filesDir, "sms_outbox_media").apply { mkdirs() }
                                val f = File(dir, "mms_${mmsId}_${partId}_${UUID.randomUUID().toString().take(8)}.bin")
                                f.writeBytes(bytes)
                                mediaObj.put("local_file", f.absolutePath)
                            } else {
                                mediaObj.put("data_base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            }
                            mediaArr.put(mediaObj)
                        }
                    }
                }
            }
        }
        return sb.toString().trim() to mediaArr
    }

    private fun readPartBytes(partId: String): ByteArray? = runCatching {
        appCtx.contentResolver.openInputStream(Uri.parse("content://mms/part/$partId"))?.use { ins ->
            val buf = ins.readBytes()
            if (buf.size <= MAX_MMS_BLOB_BYTES) buf else null
        }
    }.getOrNull()

    private fun resolveContactName(rawAddr: String): String {
        val key = rawAddr.trim()
        if (key.isEmpty()) return ""
        contactCache[key]?.let { return it }
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ""
        }
        val name = runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(key))
            appCtx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty().trim() else ""
            } ?: ""
        }.getOrDefault("")
        if (name.isNotEmpty()) contactCache[key] = name
        return name
    }

    private fun sendHeartbeatIfQuiet() {
        if (System.currentTimeMillis() - lastPushOkMs < 4L * 60L * 1000L) return
        val token = MeshStateStore.getToken(appCtx)
        if (token.isEmpty()) return
        val body = JSONObject().put("source", "heartbeat").put("items", JSONArray()).toString()
        postToAnyMeshPeer(token, body)
    }

    private fun flushOutbox(trigger: String) {
        if (!flushing.compareAndSet(false, true)) return
        try {
            val token = MeshStateStore.getToken(appCtx)
            if (token.isEmpty()) {
                lastPushError = "missing_mesh_token"
                return
            }
            while (true) {
                val batch = outboxDb.peekBatch(10)
                if (batch.isEmpty()) break
                val itemsArr = JSONArray()
                val stagedFiles = mutableListOf<File>()
                val sentIds = mutableListOf<Long>()
                var approxBytes = 0L
                var src = trigger
                for ((rowId, rowSrc, payload) in batch) {
                    val obj = runCatching { JSONObject(payload) }.getOrNull()
                    if (obj == null) {
                        outboxDb.deleteIds(listOf(rowId))
                        continue
                    }
                    // Hydrate staged media files into base64 on the fly (avoids SQLite CursorWindow 2MB limit)
                    val mediaArr = obj.optJSONArray("media")
                    if (mediaArr != null) {
                        for (i in 0 until mediaArr.length()) {
                            val m = mediaArr.optJSONObject(i) ?: continue
                            val localPath = m.optString("local_file", "")
                            if (localPath.isNotEmpty()) {
                                val f = File(localPath)
                                if (f.exists() && f.length() <= MAX_MMS_BLOB_BYTES) {
                                    val raw = runCatching { f.readBytes() }.getOrNull()
                                    if (raw != null && raw.isNotEmpty()) {
                                        m.put("data_base64", Base64.encodeToString(raw, Base64.NO_WRAP))
                                        approxBytes += (raw.size * 4L) / 3L
                                    }
                                    stagedFiles.add(f)
                                }
                                m.remove("local_file")
                            }
                        }
                    }
                    approxBytes += payload.length
                    src = rowSrc
                    itemsArr.put(obj)
                    sentIds.add(rowId)
                    if (approxBytes >= 8L * 1024L * 1024L) break
                }
                if (sentIds.isEmpty()) continue
                val body = JSONObject().put("source", src).put("items", itemsArr).toString()
                if (postToAnyMeshPeer(token, body)) {
                    outboxDb.deleteIds(sentIds)
                    stagedFiles.forEach { runCatching { it.delete() } }
                    totalPushed += sentIds.size
                } else {
                    break
                }
            }
        } finally {
            flushing.set(false)
        }
    }

    private fun postToAnyMeshPeer(token: String, jsonBody: String): Boolean {
        val urls = MeshStateStore.getMessagesIngestUrls(appCtx)
        if (urls.isEmpty()) {
            lastPushError = "messages_ingest_urls not provisioned"
            return false
        }
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        for (urlStr in urls) {
            val ok = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                try {
                    conn.outputStream.use { it.write(bytes) }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        lastPushOkMs = System.currentTimeMillis()
                        lastPushTarget = urlStr
                        lastPushError = ""
                        true
                    } else {
                        lastPushError = "$urlStr -> HTTP $code"
                        false
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrElse {
                lastPushError = "$urlStr -> ${it.javaClass.simpleName}: ${it.message}"
                false
            }
            if (ok) return true
        }
        return false
    }

    private class OutboxDbHelper(ctx: Context) : SQLiteOpenHelper(ctx, "sms_mesh_outbox.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS outbox (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    source TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    created_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

        @Synchronized
        fun enqueue(source: String, payload: String) {
            val cv = ContentValues().apply {
                put("source", source)
                put("payload", payload)
                put("created_at_ms", System.currentTimeMillis())
            }
            writableDatabase.insert("outbox", null, cv)
            // Cap durable outbox at 2,000 oldest-evicted items to protect phone flash
            writableDatabase.execSQL("DELETE FROM outbox WHERE id NOT IN (SELECT id FROM outbox ORDER BY id DESC LIMIT 2000)")
        }

        @Synchronized
        fun peekBatch(limit: Int): List<Triple<Long, String, String>> {
            val meta = mutableListOf<Triple<Long, String, Int>>()
            readableDatabase.rawQuery(
                "SELECT id, source, length(payload) FROM outbox ORDER BY id ASC LIMIT ?",
                arrayOf(limit.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    meta.add(Triple(c.getLong(0), c.getString(1), c.getInt(2)))
                }
            }
            val out = mutableListOf<Triple<Long, String, String>>()
            val chunkLen = 500_000
            for ((id, src, totalLen) in meta) {
                val payload = if (totalLen <= 1_000_000) {
                    var s = ""
                    readableDatabase.rawQuery("SELECT payload FROM outbox WHERE id = ?", arrayOf(id.toString())).use { c ->
                        if (c.moveToFirst()) s = c.getString(0) ?: ""
                    }
                    s
                } else {
                    // Chunked substr() read safely bypasses Android SQLite 2MB CursorWindow cap
                    val sb = StringBuilder(totalLen)
                    var pos = 1
                    while (pos <= totalLen) {
                        readableDatabase.rawQuery(
                            "SELECT substr(payload, ?, ?) FROM outbox WHERE id = ?",
                            arrayOf(pos.toString(), chunkLen.toString(), id.toString()),
                        ).use { c ->
                            if (c.moveToFirst()) {
                                val chunk = c.getString(0) ?: ""
                                if (chunk.isEmpty()) pos = totalLen + 1 else sb.append(chunk)
                            } else {
                                pos = totalLen + 1
                            }
                        }
                        pos += chunkLen
                    }
                    sb.toString()
                }
                out.add(Triple(id, src, payload))
            }
            return out
        }

        @Synchronized
        fun deleteIds(ids: List<Long>) {
            if (ids.isEmpty()) return
            val placeholders = ids.joinToString(",") { "?" }
            writableDatabase.delete("outbox", "id IN ($placeholders)", ids.map { it.toString() }.toTypedArray())
        }

        @Synchronized
        fun count(): Long {
            readableDatabase.rawQuery("SELECT count(*) FROM outbox", null).use { c ->
                return if (c.moveToFirst()) c.getLong(0) else 0L
            }
        }
    }
}
