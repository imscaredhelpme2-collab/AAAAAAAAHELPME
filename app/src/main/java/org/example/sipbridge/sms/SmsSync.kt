package org.example.sipbridge.sms

import android.content.ContentValues
import android.content.Context
import android.provider.Telephony
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Copies queued SIP messages into the system SMS database.
 *
 * Only the default SMS app may write to that database, so this temporarily takes the SMS role (through
 * Shizuku, the same `cmd role add-role-holder` trick as the Fake SMS app), writes, and immediately gives the
 * role back to the previous holder. The role is restored in a `finally` block.
 */
object SmsSync {
    private const val TAG = "SipBridge"
    private const val SMS_ROLE = "android.app.role.SMS"
    private val running = AtomicBoolean(false)

    /** Blocking; call from a background thread. */
    fun sync(context: Context, store: MessageStore, report: (String) -> Unit) {
        if (!running.compareAndSet(false, true)) { report("A sync is already running"); return }
        try {
            val pending = store.pendingForSync()
            if (pending.isEmpty()) { report("No new SIP messages to sync"); return }
            val ours = context.packageName
            val user = android.os.Process.myUid() / 100000
            val previous = Telephony.Sms.getDefaultSmsPackage(context)
            var swapped = false
            try {
                if (previous != ours) {
                    report("Taking the SMS role temporarily ...")
                    val result = ShizukuShell.run("cmd role add-role-holder --user $user $SMS_ROLE $ours")
                    Log.i(TAG, "add-role-holder exit=${result.first} output=${result.second.trim()}")
                    if (!waitUntilDefault(context) { it == ours }) {
                        report("Could not become the default SMS app: ${result.second.trim().ifBlank { "exit ${result.first}" }}")
                        return
                    }
                    swapped = true
                }
                var written = 0
                for (message in pending) {
                    if (insert(context, message)) { store.markSynced(message.id); written++ }
                }
                report("Synced $written of ${pending.size} message(s) into the SMS database")
            } finally {
                if (swapped) restoreRole(context, user, ours, previous, report)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "SMS sync failed", t)
            report("Sync failed: ${t.message}")
        } finally {
            running.set(false)
        }
    }

    private fun restoreRole(context: Context, user: Int, ours: String, previous: String?, report: (String) -> Unit) {
        val command = if (previous != null) "cmd role add-role-holder --user $user $SMS_ROLE $previous"
        else "cmd role remove-role-holder --user $user $SMS_ROLE $ours"
        val result = runCatching { ShizukuShell.run(command) }.getOrNull()
        Log.i(TAG, "restore role exit=${result?.first} output=${result?.second?.trim()}")
        val restored = waitUntilDefault(context) { it != ours }
        if (!restored) {
            report("Messages synced, but the SMS role could not be handed back automatically. " +
                "Set ${previous ?: "your messaging app"} as default SMS app in Settings > Apps > Default apps.")
        }
    }

    private fun waitUntilDefault(context: Context, condition: (String?) -> Boolean): Boolean {
        repeat(30) {
            if (condition(Telephony.Sms.getDefaultSmsPackage(context))) return true
            Thread.sleep(200)
        }
        return false
    }

    private fun insert(context: Context, message: SipMessage): Boolean = runCatching {
        // The "address" is the SIP address (user@domain); Telephony treats it like an e-mail style address.
        val address = message.peer
        val threadId = Telephony.Threads.getOrCreateThreadId(context, address)
        val type = when {
            message.incoming -> Telephony.Sms.MESSAGE_TYPE_INBOX
            message.status == MessageStore.STATUS_FAILED -> Telephony.Sms.MESSAGE_TYPE_FAILED
            else -> Telephony.Sms.MESSAGE_TYPE_SENT
        }
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, message.body)
            put(Telephony.Sms.DATE, message.time)
            put(Telephony.Sms.DATE_SENT, message.time)
            put(Telephony.Sms.READ, if (message.incoming) 0 else 1)
            put(Telephony.Sms.SEEN, if (message.incoming) 0 else 1)
            put(Telephony.Sms.TYPE, type)
            put(Telephony.Sms.THREAD_ID, threadId)
        }
        val uri = if (message.incoming) Telephony.Sms.Inbox.CONTENT_URI else Telephony.Sms.CONTENT_URI
        context.contentResolver.insert(uri, values) != null
    }.onFailure { Log.e(TAG, "Inserting message ${message.id} into SMS database failed", it) }.getOrDefault(false)
}
