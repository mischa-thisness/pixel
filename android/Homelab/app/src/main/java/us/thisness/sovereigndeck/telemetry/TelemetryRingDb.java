package us.thisness.sovereigndeck.telemetry;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Local SQLite WAL ring buffer for SovereignDeck v3.7.0 always-on telemetry,
 * call tracking, screening rules, and 4-tier PolicyGate MCP audit logs.
 *
 * Hard retention cap: 30 days or 150 MB (auto-pruned incrementally).
 */
public final class TelemetryRingDb extends SQLiteOpenHelper {
    private static final String TAG = "TelemetryRingDb";
    private static final String DB_NAME = "telemetry.db";
    private static final int DB_VERSION = 1;
    private static final long MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L;
    private static final long MAX_DB_BYTES = 150L * 1024L * 1024L;

    public static final Set<String> ALLOWED_TABLES = new HashSet<>(Arrays.asList(
            "rf_samples",
            "bt_presence",
            "net_wifi_lan",
            "health_thermal",
            "anomalies",
            "call_events",
            "screening_rules",
            "mcp_audit"
    ));

    private static volatile TelemetryRingDb INSTANCE;
    private final Context appCtx;

    public static TelemetryRingDb get(Context ctx) {
        if (INSTANCE == null) {
            synchronized (TelemetryRingDb.class) {
                if (INSTANCE == null) {
                    INSTANCE = new TelemetryRingDb(ctx.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private TelemetryRingDb(Context ctx) {
        super(ctx, DB_NAME, null, DB_VERSION);
        this.appCtx = ctx;
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        try {
            db.enableWriteAheadLogging();
            db.execSQL("PRAGMA synchronous=NORMAL;");
            db.execSQL("PRAGMA auto_vacuum=INCREMENTAL;");
        } catch (Exception e) {
            Log.w(TAG, "onConfigure pragma warning: " + e.getMessage());
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS rf_samples ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "rat TEXT,"
                + "band TEXT,"
                + "earfcn INTEGER,"
                + "pci INTEGER,"
                + "ci INTEGER,"
                + "rsrp INTEGER,"
                + "rsrq INTEGER,"
                + "rssnr INTEGER,"
                + "cqi INTEGER,"
                + "ta INTEGER,"
                + "iwlan INTEGER DEFAULT 0,"
                + "vonr INTEGER DEFAULT 0,"
                + "data_state TEXT,"
                + "synced INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rf_ts ON rf_samples(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rf_sync ON rf_samples(synced, id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS bt_presence ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "mac_hash TEXT,"
                + "alias TEXT,"
                + "transport TEXT,"
                + "event TEXT,"
                + "rssi_ema REAL,"
                + "synced INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bt_ts ON bt_presence(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bt_sync ON bt_presence(synced, id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS net_wifi_lan ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "ssid TEXT,"
                + "bssid TEXT,"
                + "freq_mhz INTEGER,"
                + "rssi INTEGER,"
                + "tx_mbps INTEGER,"
                + "rx_mbps INTEGER,"
                + "tailscale_up INTEGER DEFAULT 0,"
                + "lan_peers_json TEXT,"
                + "synced INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_ts ON net_wifi_lan(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_sync ON net_wifi_lan(synced, id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS health_thermal ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "skin_f REAL,"
                + "soc_f REAL,"
                + "rfpa_f REAL,"
                + "batt_f REAL,"
                + "batt_pct INTEGER,"
                + "voltage_mv INTEGER,"
                + "plugged INTEGER DEFAULT 0,"
                + "mem_avail_mb INTEGER,"
                + "load1 REAL,"
                + "synced INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_health_ts ON health_thermal(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_health_sync ON health_thermal(synced, id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS anomalies ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "severity TEXT,"
                + "category TEXT,"
                + "pkg TEXT,"
                + "title TEXT,"
                + "detail_json TEXT,"
                + "synced INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_anom_ts ON anomalies(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_anom_sync ON anomalies(synced, id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS call_events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "call_uuid TEXT,"
                + "direction TEXT,"
                + "channel TEXT,"
                + "number_masked TEXT,"
                + "number_hash TEXT,"
                + "display_name TEXT,"
                + "duration_s INTEGER DEFAULT 0,"
                + "rat TEXT,"
                + "rsrp_dbm INTEGER,"
                + "consent_state TEXT,"
                + "transcript_status TEXT,"
                + "notes TEXT,"
                + "synced INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_call_ts ON call_events(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_call_sync ON call_events(synced, id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS screening_rules ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "pattern TEXT UNIQUE NOT NULL,"
                + "action TEXT NOT NULL,"
                + "note TEXT,"
                + "created_ms INTEGER NOT NULL)");

        db.execSQL("CREATE TABLE IF NOT EXISTS mcp_audit ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts_ms INTEGER NOT NULL,"
                + "tier INTEGER NOT NULL,"
                + "tool_name TEXT NOT NULL,"
                + "args_summary TEXT,"
                + "allowed INTEGER NOT NULL,"
                + "reason TEXT,"
                + "duration_ms INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audit_ts ON mcp_audit(ts_ms)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    public long insertRfSample(String rat, String band, int earfcn, int pci, long ci,
                               int rsrp, int rsrq, int rssnr, int cqi, int ta,
                               boolean iwlan, boolean vonr, String dataState) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("rat", rat != null ? rat : "");
            cv.put("band", band != null ? band : "");
            cv.put("earfcn", earfcn);
            cv.put("pci", pci);
            cv.put("ci", ci);
            cv.put("rsrp", rsrp);
            cv.put("rsrq", rsrq);
            cv.put("rssnr", rssnr);
            cv.put("cqi", cqi);
            cv.put("ta", ta);
            cv.put("iwlan", iwlan ? 1 : 0);
            cv.put("vonr", vonr ? 1 : 0);
            cv.put("data_state", dataState != null ? dataState : "");
            cv.put("synced", 0);
            return getWritableDatabase().insert("rf_samples", null, cv);
        } catch (Exception e) {
            Log.w(TAG, "insertRfSample error: " + e.getMessage());
            return -1L;
        }
    }

    public long insertBtPresence(String macHash, String alias, String transport, String event, double rssiEma) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("mac_hash", macHash != null ? macHash : "");
            cv.put("alias", alias != null ? alias : "");
            cv.put("transport", transport != null ? transport : "");
            cv.put("event", event != null ? event : "");
            cv.put("rssi_ema", rssiEma);
            cv.put("synced", 0);
            return getWritableDatabase().insert("bt_presence", null, cv);
        } catch (Exception e) {
            Log.w(TAG, "insertBtPresence error: " + e.getMessage());
            return -1L;
        }
    }

    public long insertNetWifiLan(String ssid, String bssid, int freqMhz, int rssi,
                                 int txMbps, int rxMbps, boolean tailscaleUp, String lanPeersJson) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("ssid", ssid != null ? ssid : "");
            cv.put("bssid", bssid != null ? bssid : "");
            cv.put("freq_mhz", freqMhz);
            cv.put("rssi", rssi);
            cv.put("tx_mbps", txMbps);
            cv.put("rx_mbps", rxMbps);
            cv.put("tailscale_up", tailscaleUp ? 1 : 0);
            cv.put("lan_peers_json", lanPeersJson != null ? lanPeersJson : "[]");
            cv.put("synced", 0);
            return getWritableDatabase().insert("net_wifi_lan", null, cv);
        } catch (Exception e) {
            Log.w(TAG, "insertNetWifiLan error: " + e.getMessage());
            return -1L;
        }
    }

    public long insertHealthThermal(double skinF, double socF, double rfpaF, double battF,
                                    int battPct, int voltageMv, boolean plugged, int memAvailMb, double load1) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("skin_f", skinF);
            cv.put("soc_f", socF);
            cv.put("rfpa_f", rfpaF);
            cv.put("batt_f", battF);
            cv.put("batt_pct", battPct);
            cv.put("voltage_mv", voltageMv);
            cv.put("plugged", plugged ? 1 : 0);
            cv.put("mem_avail_mb", memAvailMb);
            cv.put("load1", load1);
            cv.put("synced", 0);
            return getWritableDatabase().insert("health_thermal", null, cv);
        } catch (Exception e) {
            Log.w(TAG, "insertHealthThermal error: " + e.getMessage());
            return -1L;
        }
    }

    public long insertAnomaly(String severity, String category, String pkg, String title, String detailJson) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("severity", severity != null ? severity : "INFO");
            cv.put("category", category != null ? category : "system");
            cv.put("pkg", pkg != null ? pkg : "");
            cv.put("title", title != null ? title : "");
            cv.put("detail_json", detailJson != null ? detailJson : "{}");
            cv.put("synced", 0);
            return getWritableDatabase().insert("anomalies", null, cv);
        } catch (Exception e) {
            Log.w(TAG, "insertAnomaly error: " + e.getMessage());
            return -1L;
        }
    }

    public long insertCallEvent(String callUuid, String direction, String channel,
                                String numberMasked, String numberHash, String displayName,
                                int durationS, String rat, int rsrpDbm,
                                String consentState, String transcriptStatus, String notes) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("call_uuid", callUuid != null ? callUuid : "");
            cv.put("direction", direction != null ? direction : "");
            cv.put("channel", channel != null ? channel : "CARRIER_IMS");
            cv.put("number_masked", numberMasked != null ? numberMasked : "");
            cv.put("number_hash", numberHash != null ? numberHash : "");
            cv.put("display_name", displayName != null ? displayName : "");
            cv.put("duration_s", durationS);
            cv.put("rat", rat != null ? rat : "");
            cv.put("rsrp_dbm", rsrpDbm);
            cv.put("consent_state", consentState != null ? consentState : "NONE");
            cv.put("transcript_status", transcriptStatus != null ? transcriptStatus : "NONE");
            cv.put("notes", notes != null ? notes : "");
            cv.put("synced", 0);
            return getWritableDatabase().insert("call_events", null, cv);
        } catch (Exception e) {
            Log.w(TAG, "insertCallEvent error: " + e.getMessage());
            return -1L;
        }
    }

    public void logMcpAudit(int tier, String toolName, String argsSummary, boolean allowed, String reason, long durationMs) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("ts_ms", System.currentTimeMillis());
            cv.put("tier", tier);
            cv.put("tool_name", toolName != null ? toolName : "");
            cv.put("args_summary", argsSummary != null ? argsSummary.substring(0, Math.min(argsSummary.length(), 240)) : "");
            cv.put("allowed", allowed ? 1 : 0);
            cv.put("reason", reason != null ? reason : "");
            cv.put("duration_ms", durationMs);
            getWritableDatabase().insert("mcp_audit", null, cv);
        } catch (Exception ignored) {}
    }

    public JSONObject upsertScreeningRule(String pattern, String action, String note) {
        JSONObject out = new JSONObject();
        try {
            String p = pattern != null ? pattern.trim() : "";
            String a = action != null ? action.trim().toLowerCase(Locale.US) : "allow";
            if (p.isEmpty() || p.length() > 80) {
                out.put("ok", false);
                out.put("error", "invalid_pattern");
                return out;
            }
            if ("delete".equals(a) || "remove".equals(a)) {
                int n = getWritableDatabase().delete("screening_rules", "pattern = ?", new String[]{p});
                out.put("ok", true);
                out.put("deleted", n);
                out.put("pattern", p);
                return out;
            }
            if (!"allow".equals(a) && !"silence".equals(a) && !"reject".equals(a)) {
                out.put("ok", false);
                out.put("error", "invalid_action_must_be_allow_silence_reject_delete");
                return out;
            }
            ContentValues cv = new ContentValues();
            cv.put("pattern", p);
            cv.put("action", a);
            cv.put("note", note != null ? note.trim() : "");
            cv.put("created_ms", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("screening_rules", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            out.put("ok", true);
            out.put("pattern", p);
            out.put("action", a);
        } catch (Exception e) {
            try { out.put("ok", false); out.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return out;
    }

    /** Returns matching action ("allow"|"silence"|"reject") or null if no rule matched. */
    public String matchScreeningRule(String rawNumber) {
        if (rawNumber == null || rawNumber.trim().isEmpty()) return null;
        String digits = rawNumber.replaceAll("[^0-9+]", "");
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT pattern, action FROM screening_rules ORDER BY length(pattern) DESC", null)) {
            while (c.moveToNext()) {
                String pat = c.getString(0);
                String act = c.getString(1);
                if (pat == null || pat.isEmpty()) continue;
                if ("*".equals(pat) || "unknown".equalsIgnoreCase(pat)) continue;
                String patClean = pat.replaceAll("[^0-9+*]", "");
                if (patClean.endsWith("*")) {
                    String prefix = patClean.substring(0, patClean.length() - 1);
                    if (!prefix.isEmpty() && digits.startsWith(prefix)) return act;
                } else if (digits.equals(patClean) || digits.endsWith(patClean)) {
                    return act;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "matchScreeningRule error: " + e.getMessage());
        }
        return null;
    }

    public JSONObject querySummary() {
        JSONObject out = new JSONObject();
        try {
            SQLiteDatabase db = getReadableDatabase();
            JSONObject counts = new JSONObject();
            JSONObject unsynced = new JSONObject();
            for (String tbl : ALLOWED_TABLES) {
                counts.put(tbl, countRows(db, tbl, null));
                if (!"screening_rules".equals(tbl) && !"mcp_audit".equals(tbl)) {
                    unsynced.put(tbl, countRows(db, tbl, "synced = 0"));
                }
            }
            File dbFile = appCtx.getDatabasePath(DB_NAME);
            out.put("ok", true);
            out.put("db_bytes", dbFile != null && dbFile.exists() ? dbFile.length() : 0L);
            out.put("counts", counts);
            out.put("unsynced", unsynced);
            out.put("latest_rf", queryTableRows("rf_samples", 3));
            out.put("latest_health", queryTableRows("health_thermal", 3));
            out.put("latest_bt", queryTableRows("bt_presence", 5));
            out.put("latest_wifi", queryTableRows("net_wifi_lan", 3));
            out.put("latest_anomalies", queryTableRows("anomalies", 5));
            out.put("latest_calls", queryTableRows("call_events", 5));
        } catch (Exception e) {
            try { out.put("ok", false); out.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return out;
    }

    public JSONArray queryTableRows(String table, int limit) {
        JSONArray arr = new JSONArray();
        if (!ALLOWED_TABLES.contains(table)) return arr;
        int lim = Math.max(1, Math.min(limit, 200));
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT * FROM " + table + " ORDER BY id DESC LIMIT " + lim, null)) {
            String[] cols = c.getColumnNames();
            while (c.moveToNext()) {
                arr.put(cursorRowToJson(c, cols));
            }
        } catch (Exception e) {
            Log.w(TAG, "queryTableRows " + table + ": " + e.getMessage());
        }
        return arr;
    }

    public JSONObject fetchUnsyncedBatch(int maxPerTable) {
        JSONObject batch = new JSONObject();
        JSONObject maxIds = new JSONObject();
        int lim = Math.max(10, Math.min(maxPerTable, 250));
        int totalRows = 0;
        String[] syncTables = new String[]{"rf_samples", "bt_presence", "net_wifi_lan", "health_thermal", "anomalies", "call_events"};
        try {
            SQLiteDatabase db = getReadableDatabase();
            for (String tbl : syncTables) {
                JSONArray rows = new JSONArray();
                long maxId = 0L;
                try (Cursor c = db.rawQuery("SELECT * FROM " + tbl + " WHERE synced = 0 ORDER BY id ASC LIMIT " + lim, null)) {
                    String[] cols = c.getColumnNames();
                    while (c.moveToNext()) {
                        JSONObject row = cursorRowToJson(c, cols);
                        rows.put(row);
                        long id = row.optLong("id", 0L);
                        if (id > maxId) maxId = id;
                    }
                }
                if (rows.length() > 0) {
                    batch.put(tbl, rows);
                    maxIds.put(tbl, maxId);
                    totalRows += rows.length();
                }
            }
            JSONObject wrapper = new JSONObject();
            wrapper.put("total_rows", totalRows);
            wrapper.put("tables", batch);
            wrapper.put("max_ids", maxIds);
            return wrapper;
        } catch (Exception e) {
            Log.w(TAG, "fetchUnsyncedBatch error: " + e.getMessage());
            return new JSONObject();
        }
    }

    public void markSynced(JSONObject maxIds) {
        if (maxIds == null) return;
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                java.util.Iterator<String> it = maxIds.keys();
                while (it.hasNext()) {
                    String tbl = it.next();
                    if (!ALLOWED_TABLES.contains(tbl)) continue;
                    long maxId = maxIds.optLong(tbl, 0L);
                    if (maxId > 0) {
                        db.execSQL("UPDATE " + tbl + " SET synced = 1 WHERE synced = 0 AND id <= ?", new Object[]{maxId});
                    }
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.w(TAG, "markSynced error: " + e.getMessage());
        }
    }

    public void pruneOld() {
        try {
            long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
            SQLiteDatabase db = getWritableDatabase();
            for (String tbl : new String[]{"rf_samples", "bt_presence", "net_wifi_lan", "health_thermal", "anomalies", "mcp_audit"}) {
                db.execSQL("DELETE FROM " + tbl + " WHERE ts_ms < ?", new Object[]{cutoff});
            }
            File f = appCtx.getDatabasePath(DB_NAME);
            if (f != null && f.length() > MAX_DB_BYTES) {
                for (String tbl : new String[]{"rf_samples", "bt_presence", "net_wifi_lan", "health_thermal"}) {
                    db.execSQL("DELETE FROM " + tbl + " WHERE id IN (SELECT id FROM " + tbl + " ORDER BY id ASC LIMIT 5000)");
                }
                db.execSQL("PRAGMA incremental_vacuum(500);");
            }
        } catch (Exception e) {
            Log.w(TAG, "pruneOld error: " + e.getMessage());
        }
    }

    private static long countRows(SQLiteDatabase db, String tbl, String where) {
        String sql = "SELECT COUNT(*) FROM " + tbl + (where != null ? (" WHERE " + where) : "");
        try (Cursor c = db.rawQuery(sql, null)) {
            return c.moveToFirst() ? c.getLong(0) : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    private static JSONObject cursorRowToJson(Cursor c, String[] cols) throws Exception {
        JSONObject row = new JSONObject();
        for (int i = 0; i < cols.length; i++) {
            int type = c.getType(i);
            if (type == Cursor.FIELD_TYPE_NULL) row.put(cols[i], JSONObject.NULL);
            else if (type == Cursor.FIELD_TYPE_INTEGER) row.put(cols[i], c.getLong(i));
            else if (type == Cursor.FIELD_TYPE_FLOAT) row.put(cols[i], c.getDouble(i));
            else row.put(cols[i], c.getString(i));
        }
        return row;
    }
}
