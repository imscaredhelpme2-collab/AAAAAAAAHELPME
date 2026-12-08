package org.example.sipbridge.sms

import android.content.ContentValues
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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

    /**
     * How a SIP peer is written into the SMS "address" column. The Fake SMS app (known to show up in Google
     * Messages) uses plain phone-number-like addresses; e-mail-style addresses may be ignored by the import.
     */
    enum class AddressStyle(val label: String) {
        NUMBER("Number alias"), USERNAME("Username"), SIP("SIP address")
    }

    private fun prefs(context: Context) = context.getSharedPreferences("sipbridge_sms", Context.MODE_PRIVATE)
    fun getStyle(context: Context): AddressStyle =
        runCatching { AddressStyle.valueOf(prefs(context).getString("address_style", null) ?: "") }.getOrDefault(AddressStyle.NUMBER)
    fun setStyle(context: Context, style: AddressStyle) { prefs(context).edit().putString("address_style", style.name).apply() }

    fun getOpenAfter(context: Context): Boolean = prefs(context).getBoolean("open_after", true)
    fun setOpenAfter(context: Context, value: Boolean) { prefs(context).edit().putBoolean("open_after", value).apply() }

    internal fun addressFor(peer: String, style: AddressStyle): String = when (style) {
        AddressStyle.SIP -> peer
        AddressStyle.USERNAME -> peer.substringBefore('@')
        AddressStyle.NUMBER -> {
            val user = peer.substringBefore('@')
            if (user.length >= 3 && user.all { it.isDigit() }) user
            else {
                // Stable 10-digit alias per peer, so every message from one peer lands in the same thread.
                val crc = java.util.zip.CRC32().apply { update(peer.lowercase().toByteArray()) }.value
                "555" + (crc % 10_000_000L).toString().padStart(7, '0')
            }
        }
    }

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
            var syncedCount = 0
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
                val style = getStyle(context)
                for (message in pending) {
                    val address = addressFor(message.peer, style)
                    val body = if (address == message.peer) message.body else "[${message.peer}] ${message.body}"
                    if (insert(context, message, address, body)) {
                        store.markSynced(message.id); written++
                        if (message.incoming) notifyIncoming(context, address, body, previous)
                    }
                }
                syncedCount = written
                report(
                    if (written == pending.size) "Synced $written message(s) into the SMS database"
                    else "Synced $written of ${pending.size} message(s); the rest failed (see logcat tag SipBridge)"
                )
            } finally {
                if (swapped) restoreRole(context, user, ours, previous, report)
                // Opening the messaging app makes it re-read the SMS provider (the Fake SMS flow does this by
                // tapping its notification), so the new rows show up in its own conversation list.
                if (syncedCount > 0 && getOpenAfter(context)) {
                    Thread.sleep(1500)
                    openMessagingApp(context, previous)
                }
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

    /** Mirrors the insert of the working Fake SMS app: provider-chosen TYPE via the Inbox/Sent URIs, DATE = now. */
    private fun insert(context: Context, message: SipMessage, address: String, body: String): Boolean = runCatching {
        val now = System.currentTimeMillis()
        val failed = !message.incoming && message.status == MessageStore.STATUS_FAILED
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, now)
            put(Telephony.Sms.READ, if (message.incoming) 0 else 1)
            put(Telephony.Sms.SEEN, if (message.incoming) 0 else 1)
            if (message.incoming) put(Telephony.Sms.DATE_SENT, now) // same as Fake SMS (real SIP time is in the app's queue)
            if (failed) put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
            put(Telephony.Sms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(context, address))
        }
        val uri = when {
            failed -> Telephony.Sms.CONTENT_URI
            message.incoming -> Telephony.Sms.Inbox.CONTENT_URI
            else -> Telephony.Sms.Sent.CONTENT_URI
        }
        val inserted = context.contentResolver.insert(uri, values)
        // Read the row back so we know it really is in the provider (not just that insert() returned a Uri).
        val verified = inserted != null && runCatching {
            context.contentResolver.query(inserted, null, null, null, null)?.use { c ->
                val ok = c.moveToFirst()
                if (ok) {
                    // Every column of the row, to diff against a row written by the working Fake SMS app.
                    val dump = c.columnNames.joinToString(" ") { name -> "$name=${runCatching { c.getString(c.getColumnIndexOrThrow(name)) }.getOrNull()}" }
                    Log.i(TAG, "SMS row verified: uri=$inserted $dump")
                }
                ok
            } ?: false
        }.getOrDefault(false)
        if (!verified) Log.w(TAG, "SMS insert returned $inserted but the row could not be read back")
        verified
    }.onFailure { Log.e(TAG, "Inserting message ${message.id} into SMS database failed", it) }.getOrDefault(false)

    private fun openMessagingApp(context: Context, pkg: String) {
        runCatching {
            context.packageManager.getLaunchIntentForPackage(pkg)?.let {
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(it)
            }
        }.onFailure { Log.w(TAG, "Could not open $pkg: ${it.message}") }
    }

    /** Messaging apps don't notify for rows written to the provider while they aren't the default app. */
    private fun notifyIncoming(context: Context, title: String, body: String, messagingPackage: String) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (!nm.areNotificationsEnabled()) return
            nm.createNotificationChannel(NotificationChannel("sip_messages", "SIP messages", NotificationManager.IMPORTANCE_HIGH))
            val builder = Notification.Builder(context, "sip_messages")
                .setSmallIcon(org.example.sipbridge.R.drawable.ic_sip_call)
                .setContentTitle(title).setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setWhen(System.currentTimeMillis()).setShowWhen(true).setAutoCancel(true)
            context.packageManager.getLaunchIntentForPackage(messagingPackage)?.let {
                builder.setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE))
            }
            nm.notify(System.nanoTime().toInt(), builder.build())
        }.onFailure { Log.w(TAG, "Notification failed: ${it.message}") }
    }
}
