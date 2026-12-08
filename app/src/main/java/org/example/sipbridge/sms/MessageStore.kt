package org.example.sipbridge.sms

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One SIP text message waiting to be copied into the Android SMS database. */
data class SipMessage(
    val id: Long,
    val accountId: String,
    /** The other party as plain `user@domain` (no scheme, no URI parameters). */
    val peer: String,
    val body: String,
    val incoming: Boolean,
    val time: Long,
    val status: Int
)

/**
 * App-private queue of SIP messages. Messages stay here until "Sync messages" copies them into the
 * system SMS provider (which only the default SMS app may write to).
 */
class MessageStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "sip_messages.db", null, 1) {
    companion object {
        const val STATUS_PENDING = 0   // outgoing, SIP MESSAGE sent but no final response yet
        const val STATUS_OK = 1        // incoming, or outgoing acknowledged with 2xx
        const val STATUS_FAILED = 2    // outgoing, rejected / could not be sent
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, account_id TEXT NOT NULL, peer TEXT NOT NULL, " +
                "body TEXT NOT NULL, incoming INTEGER NOT NULL, time INTEGER NOT NULL, status INTEGER NOT NULL, synced INTEGER NOT NULL DEFAULT 0)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun add(accountId: String, peer: String, body: String, incoming: Boolean, time: Long, status: Int): Long {
        val values = ContentValues().apply {
            put("account_id", accountId); put("peer", peer); put("body", body)
            put("incoming", if (incoming) 1 else 0); put("time", time); put("status", status); put("synced", 0)
        }
        return writableDatabase.insert("messages", null, values)
    }

    @Synchronized
    fun setStatus(id: Long, status: Int) {
        writableDatabase.update("messages", ContentValues().apply { put("status", status) }, "id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun markSynced(id: Long) {
        writableDatabase.update("messages", ContentValues().apply { put("synced", 1) }, "id=?", arrayOf(id.toString()))
    }

    /** Messages that are ready to be copied into the SMS database (outgoing ones only once resolved). */
    @Synchronized
    fun pendingForSync(): List<SipMessage> = query("synced=0 AND NOT (incoming=0 AND status=$STATUS_PENDING)", null)

    @Synchronized
    fun pendingCount(): Int = pendingForSync().size

    /** Oldest outgoing message still waiting for a SIP response, matched by body (and peer when known). */
    @Synchronized
    fun findPendingOutgoing(peer: String?, body: String): SipMessage? {
        val candidates = query("incoming=0 AND status=$STATUS_PENDING AND synced=0", null).filter { it.body == body }
        return candidates.firstOrNull { peer != null && it.peer.equals(peer, ignoreCase = true) } ?: candidates.firstOrNull()
    }

    private fun query(where: String, args: Array<String>?): List<SipMessage> {
        val out = ArrayList<SipMessage>()
        readableDatabase.query("messages", null, where, args, null, null, "time ASC, id ASC").use { c ->
            while (c.moveToNext()) {
                out += SipMessage(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    accountId = c.getString(c.getColumnIndexOrThrow("account_id")),
                    peer = c.getString(c.getColumnIndexOrThrow("peer")),
                    body = c.getString(c.getColumnIndexOrThrow("body")),
                    incoming = c.getInt(c.getColumnIndexOrThrow("incoming")) == 1,
                    time = c.getLong(c.getColumnIndexOrThrow("time")),
                    status = c.getInt(c.getColumnIndexOrThrow("status"))
                )
            }
        }
        return out
    }
}
