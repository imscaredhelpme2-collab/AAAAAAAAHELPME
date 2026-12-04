package org.example.sipbridge.sip

import org.example.sipbridge.data.SipAccount

interface SipEngine {
    interface Events {
        fun onRegistration(accountId: String, registered: Boolean, detail: String?)
        fun onRinging(callId: String)
        fun onConnected(callId: String)
        fun onHeld(callId: String, held: Boolean)
        fun onEnded(callId: String, reason: String?)
        fun onFailed(callId: String?, reason: String)
        fun onIncoming(callId: String, accountId: String, from: String, displayName: String?)
    }

    fun setEvents(events: Events)
    /** Supplies the active Android network's DNS servers before PJSIP starts. */
    fun setDnsServers(servers: List<String>)
    suspend fun start()
    suspend fun register(account: SipAccount): Result<Unit>
    suspend fun unregister(accountId: String): Result<Unit>
    suspend fun invite(accountId: String, destination: String): Result<String>
    suspend fun answer(callId: String): Result<Unit>
    suspend fun reject(callId: String): Result<Unit>
    suspend fun hangup(callId: String): Result<Unit>
    suspend fun hold(callId: String, hold: Boolean): Result<Unit>
    suspend fun mute(callId: String, muted: Boolean): Result<Unit>
    suspend fun sendDtmf(callId: String, digit: Char): Result<Unit>
}

/** Keeps SIP destinations as SIP URIs. It deliberately rejects tel: and emergency-number input. */
object SipUriValidator {
    private val forbidden = Regex("[\\s<>\\\"{}|\\\\^`]")
    fun normalize(input: String): String? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.startsWith("tel:", true) || forbidden.containsMatchIn(raw)) return null
        val uri = when {
            raw.startsWith("sip:", true) || raw.startsWith("sips:", true) -> raw
            raw.contains('@') -> "sip:$raw"
            else -> return null
        }
        val schemeEnd = uri.indexOf(':')
        val body = uri.substring(schemeEnd + 1)
        val at = body.lastIndexOf('@')
        if (at <= 0 || at == body.lastIndex || body.substring(at + 1).isBlank()) return null
        if (body.substring(at + 1).contains(' ')) return null
        return uri
    }
}
