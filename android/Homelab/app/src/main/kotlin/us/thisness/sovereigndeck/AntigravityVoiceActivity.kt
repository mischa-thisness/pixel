package us.thisness.sovereigndeck

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Zero-friction trampoline activity launched by Pixel Quick Tap (double-tap back of phone)
 * or the dedicated "Antigravity Voice" shortcut. Opens Antigravity Agent Studio with live
 * speech recognition and spoken replies immediately enabled.
 */
class AntigravityVoiceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSharedPreferences("antigravity_agent_studio_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("auto_speak", true)
            .apply()
        val launch = Intent(this, AntigravityAgentActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("voice", true)
            putExtra("auto_speak", true)
            intent?.getStringExtra("peer")?.let { putExtra("peer", it) }
        }
        startActivity(launch)
        finish()
    }
}
