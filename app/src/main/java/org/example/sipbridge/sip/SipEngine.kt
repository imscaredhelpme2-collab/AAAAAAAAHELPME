package org.example.sipbridge.sip

import org.example.sipbridge.data.SipAccount

interface SipEngine {
    interface Events {
        fun onRegistration(accountId: String, registered: Boolean, detail: String?)
        fun onRinging(callId: String)
        fun onConnected(callId: String)
        fun onHeld(callId: String, held: Boolean)
        /**
         * @param statusCode last SIP status code of the call (e.g. 486 Busy, 404 Not Found, 200 BYE)
         * @param wasAnswered true if the call reached the CONFIRMED (answered) state before ending
         */
        fun onEnded(callId: String, reason: String?, statusCode: Int, wasAnswered: Boolean)
        fun onFailed(callId: String?, reason: String)
        fun onIncoming(callId: String, accountId: String, from: String, displayName: String?)
        /** An out-of-dialog SIP MESSAGE (RFC 3428) arrived for [accountId]. */
        fun onMessage(accountId: String, fromUri: String, contentType: String, body: String)
        /** Final response to a SIP MESSAGE we sent ([code] 2xx = delivered to the server/peer). */
        fun onMessageStatus(accountId: String, toUri: String, body: String, code: Int, reason: String?)
    }

    fun setEvents(events: Events)
    /** Supplies the active Android network's DNS servers. Must be called before [start]. */
    fun setDnsServers(servers: List<String>)
    val isStarted: Boolean
    suspend fun start()
    /** Called when the Android network changed after [start]: updates DNS servers and re-binds SIP transports. */
    suspend fun updateNetwork(dnsServers: List<String>): Result<Unit>
    suspend fun register(account: SipAccount): Result<Unit>
    suspend fun unregister(accountId: String): Result<Unit>
    /** [callId] is chosen by the caller so that every event for the call can be routed from the very first callback. */
    suspend fun invite(accountId: String, destination: String, callId: String): Result<Unit>
    suspend fun answer(callId: String): Result<Unit>
    suspend fun reject(callId: String): Result<Unit>
    suspend fun hangup(callId: String): Result<Unit>
    suspend fun hold(callId: String, hold: Boolean): Result<Unit>
    suspend fun mute(callId: String, muted: Boolean): Result<Unit>
    suspend fun sendDtmf(callId: String, digit: Char): Result<Unit>
    suspend fun sendMessage(accountId: String, destination: String, body: String): Result<Unit>
}

/** Keeps SIP destinations as SIP URIs. It deliberately rejects tel: and emergency-number input. */
object SipUriValidator {
    private val forbidden = Regex("[\\s<>\\\"{}|\\\\^`]")
    private val bareExtension = Regex("^[A-Za-z0-9_.+*#-]+$")
    /** Numbers that must never be treated as "just an extension on the SIP provider". */
    private val emergencyNumbers = setOf("112", "911", "999", "000", "110", "119", "933")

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

    /**
     * Like [normalize], but a bare extension such as `3333` is completed with the selected
     * account's SIP domain (`3333@sip2sip.info`), because that is how SIP dialing works.
     */
    fun normalizeForAccount(input: String, accountDomain: String): String? {
        normalize(input)?.let { return it }
        val raw = input.trim()
        if (raw.isEmpty() || raw.contains('@') || raw.contains(':')) return null
        if (!bareExtension.matches(raw) || raw in emergencyNumbers || accountDomain.isBlank()) return null
        return normalize("$raw@${accountDomain.trim()}")
    }
}
