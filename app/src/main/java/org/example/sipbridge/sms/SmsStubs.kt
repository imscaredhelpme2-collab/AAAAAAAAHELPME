package org.example.sipbridge.sms

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.provider.Telephony
import android.util.Log

// Android only lets an app hold the SMS role if it declares these four components. SIP Bridge is not a
// messaging app, so they do the bare minimum; the role is only held for a few seconds during "Sync messages".

/** If a real SMS arrives during the role window, keep it instead of dropping it. */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            for (sms in Telephony.Sms.Intents.getMessagesFromIntent(intent)) {
                val values = ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, sms.displayOriginatingAddress)
                    put(Telephony.Sms.BODY, sms.displayMessageBody)
                    put(Telephony.Sms.DATE, System.currentTimeMillis())
                    put(Telephony.Sms.DATE_SENT, sms.timestampMillis)
                    put(Telephony.Sms.READ, 0)
                    put(Telephony.Sms.SEEN, 0)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                }
                context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
            }
        }.onFailure { Log.e("SipBridge", "Could not store SMS received during role window", it) }
    }
}

class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.w("SipBridge", "MMS received while SIP Bridge briefly held the SMS role; MMS is not supported")
    }
}

class RespondViaMessageService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}

class SmsComposeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}
