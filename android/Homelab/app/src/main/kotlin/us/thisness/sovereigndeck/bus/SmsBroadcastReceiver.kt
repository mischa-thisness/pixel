package us.thisness.sovereigndeck.bus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Immediate wakeup receiver for incoming SMS/MMS broadcasts so SmsMmsSyncEngine pushes
 * to messages-mesh in <200ms without waiting for ContentObserver debounce.
 */
class SmsBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == "android.provider.Telephony.SMS_RECEIVED" ||
            action == "android.provider.Telephony.WAP_PUSH_RECEIVED"
        ) {
            SmsMmsSyncEngine.get(context).onSmsBroadcastReceived()
        }
    }
}
