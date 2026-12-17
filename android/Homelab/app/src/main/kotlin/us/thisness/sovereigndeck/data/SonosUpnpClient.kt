package us.thisness.sovereigndeck.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class SonosState(
    val online: Boolean,
    val volume: Int = 30,
    val muted: Boolean = false,
    val nightMode: Boolean = false,
    val speechMode: Boolean = false,
    val activeIp: String = "",
)

/**
 * Direct local UPnP SOAP client for Sonos Beam Gen 2.
 * Uses user-provisioned IP in SharedPreferences ("sonos_ip") via :1822/provision or Hub settings.
 */
object SonosUpnpClient {
    const val DEFAULT_IP = ""
    private const val PREFS = "sovereign_deck_state"
    private const val SERVICE_URN = "urn:schemas-upnp-org:service:RenderingControl:1"

    @Volatile
    private var lastWorkingIp: String = ""

    fun getConfiguredIp(context: Context?): String {
        val raw = context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.getString("sonos_ip", "")?.trim().orEmpty()
        return raw.ifEmpty { DEFAULT_IP }
    }

    @JvmStatic
    fun saveConfiguredIp(context: Context, ip: String) {
        val clean = ip.trim()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("sonos_ip", clean).apply()
        if (clean.isNotEmpty()) lastWorkingIp = clean
    }

    private fun candidateIps(context: Context?): List<String> {
        val configured = getConfiguredIp(context)
        return listOf(lastWorkingIp, configured)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun soapCallSingle(ip: String, action: String, bodyXml: String): String? {
        val urlStr = "http://$ip:1400/MediaRenderer/RenderingControl/Control"
        val envelope = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$SERVICE_URN">$bodyXml</u:$action>
  </s:Body>
</s:Envelope>"""
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 1100
            readTimeout = 1800
            doOutput = true
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"$SERVICE_URN#$action\"")
        }
        return try {
            conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun soapCall(action: String, bodyXml: String, context: Context? = null): Pair<String, String>? {
        for (ip in candidateIps(context)) {
            val res = soapCallSingle(ip, action, bodyXml)
            if (res != null) {
                lastWorkingIp = ip
                return ip to res
            }
        }
        return null
    }

    private fun extractTag(xml: String?, tag: String): String? {
        if (xml == null) return null
        val m = Regex("<$tag>([^<]+)</$tag>").find(xml)
        return m?.groupValues?.getOrNull(1)?.trim()
    }

    suspend fun fetchState(context: Context? = null): SonosState = withContext(Dispatchers.IO) {
        val first = soapCall("GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>", context)
            ?: return@withContext SonosState(online = false)
        val ip = first.first
        val vol = extractTag(first.second, "CurrentVolume")?.toIntOrNull() ?: 30
        val muteXml = soapCallSingle(ip, "GetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel>")
        val muted = extractTag(muteXml, "CurrentMute") == "1"
        val nightXml = soapCallSingle(ip, "GetEQ", "<InstanceID>0</InstanceID><EQType>NightMode</EQType>")
        val night = extractTag(nightXml, "CurrentValue") == "1"
        val speechXml = soapCallSingle(ip, "GetEQ", "<InstanceID>0</InstanceID><EQType>DialogLevel</EQType>")
        val speech = extractTag(speechXml, "CurrentValue") == "1"
        SonosState(
            online = true,
            volume = vol,
            muted = muted,
            nightMode = night,
            speechMode = speech,
            activeIp = ip,
        )
    }

    suspend fun setVolume(targetVol: Int, context: Context? = null): Boolean = withContext(Dispatchers.IO) {
        val v = targetVol.coerceIn(0, 100)
        soapCall("SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$v</DesiredVolume>", context) != null
    }

    suspend fun setMute(muted: Boolean, context: Context? = null): Boolean = withContext(Dispatchers.IO) {
        val v = if (muted) 1 else 0
        soapCall("SetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>$v</DesiredMute>", context) != null
    }

    suspend fun setEq(eqType: String, enabled: Boolean, context: Context? = null): Boolean = withContext(Dispatchers.IO) {
        val v = if (enabled) 1 else 0
        soapCall("SetEQ", "<InstanceID>0</InstanceID><EQType>$eqType</EQType><DesiredValue>$v</DesiredValue>", context) != null
    }
}
