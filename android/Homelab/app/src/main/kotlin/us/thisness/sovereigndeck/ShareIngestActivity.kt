package us.thisness.sovereigndeck

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import us.thisness.sovereigndeck.telemetry.TelemetryCollector

/**
 * 1-Tap Android Share Target (ACTION_SEND for text/plain and audio MIME types) for Pixel Call Notes
 * and Google Recorder clips -> attaches to TelemetryRingDb call_events and ships immediately
 * to your provisioned homelab host (Life & Cortex Memory).
 */
class ShareIngestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShareIntent(intent)
        finish()
    }

    private fun handleShareIntent(i: Intent?) {
        if (i == null || i.action != Intent.ACTION_SEND) return
        val mime = i.type ?: ""
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        @Suppress("DEPRECATION")
        val streamUri: Uri? = i.getParcelableExtra(Intent.EXTRA_STREAM)

        val label = subject.ifBlank { if (mime.startsWith("audio/")) "Shared Call/Audio Clip" else "Pixel Call Note" }
        val summary = buildString {
            if (text.isNotBlank()) append(text.take(4000))
            if (streamUri != null) {
                if (isNotEmpty()) append("\n")
                append("audio_uri=").append(streamUri.toString())
            }
        }.ifBlank { "Shared $mime item" }

        val status = if (mime.startsWith("audio/")) "AUDIO_SHARED" else "TRANSCRIPT_SHARED"
        TelemetryCollector.get(applicationContext).recordExternalCallOrNote(
            "SHARE_INGEST",
            "NOTE",
            label.take(120),
            status,
            summary,
        )
        Toast.makeText(this, "Archived to Sovereign Call/Cortex Bus", Toast.LENGTH_SHORT).show()
    }
}
