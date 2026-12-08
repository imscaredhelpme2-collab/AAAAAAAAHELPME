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

    /** Package that currently holds the SMS role, asked of the role service itself (not Telephony's cache). */
    private fun roleHolder(context: Context, user: Int): String? {
        runCatching {
            val out = ShizukuShell.run("cmd role get-role-holders --user $user $SMS_ROLE").second
            Log.i(TAG, "get-role-holders -> '${out.trim()}'")
            out.lineSequence().map { it.trim() }.firstOrNull { it.matches(Regex("[A-Za-z0-9_.]+")) && it.contains('.') }
        }.getOrNull()?.let { return it }
        runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()?.let { return it }
        return runCatching {
            ShizukuShell.run("settings get --user $user secure sms_default_application").second.trim()
                .takeIf { it.matches(Regex("[A-Za-z0-9_.]+")) && it.contains('.') }
        }.getOrNull()
    }

    private fun waitForHolder(context: Context, user: Int, condition: (String?) -> Boolean): Boolean {
        repeat(20) {
            if (condition(roleHolder(context, user))) return true
            Thread.sleep(300)
        }
        return false
    }

    /** Blocking; call from a background thread. */
    fun sync(context: Context, store: MessageStore, report: (String) -> Unit) {
        if (!running.compareAndSet(false, true)) { report("A sync is already running"); return }
        try {
            val pending = store.pendingForSync()
            if (pending.isEmpty()) { report("No new SIP messages to sync"); return }
            val ours = context.packageName
            val user = android.os.Process.myUid() / 100000
            val previous = roleHolder(context, user)
            if (previous == null) {
                report("Could not determine which app is the default SMS app, so I won't swap (I couldn't hand it back). Nothing was changed.")
                return
            }
            var swapped = false
            try {
                if (previous != ours) {
                    report("Taking the SMS role temporarily (currently $previous) ...")
                    val result = ShizukuShell.run("cmd role add-role-holder --user $user $SMS_ROLE $ours")
                    Log.i(TAG, "add-role-holder exit=${result.first} output=${result.second.trim()}")
                    if (result.first != 0) {
                        report("Could not become the default SMS app: ${result.second.trim().ifBlank { "exit ${result.first}" }}")
                        return
                    }
                    // The command succeeded, so from here on ALWAYS restore, even if verification below is inconclusive.
                    swapped = true
                    if (!waitForHolder(context, user) { it == ours }) {
                        Log.w(TAG, "Could not confirm role holder == ours (exit 0); trying to write anyway")
                    }
                }
                var written = 0
                for (message in pending) {
                    if (insert(context, message)) { store.markSynced(message.id); written++ }
                }
                report(
                    if (written == pending.size) "Synced $written message(s) into the SMS database"
                    else "Synced $written of ${pending.size} message(s); the rest failed (see logcat tag SipBridge)"
                )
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

    private fun restoreRole(context: Context, user: Int, ours: String, previous: String, report: (String) -> Unit) {
        repeat(3) { attempt ->
            val result = runCatching { ShizukuShell.run("cmd role add-role-holder --user $user $SMS_ROLE $previous") }.getOrNull()
            Log.i(TAG, "restore role attempt=$attempt exit=${result?.first} output=${result?.second?.trim()}")
            if (waitForHolder(context, user) { it == previous }) return
        }
        report("Messages were handled, but the SMS role could not be handed back automatically. " +
            "Set $previous as default SMS app in Settings > Apps > Default apps.")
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
