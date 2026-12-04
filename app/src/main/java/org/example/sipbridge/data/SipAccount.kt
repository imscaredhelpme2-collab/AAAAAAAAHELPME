package org.example.sipbridge.data

data class SipAccount(
    val id: String,
    val displayName: String,
    val username: String,
    val authUsername: String,
    val password: String,
    val domain: String,
    val outboundProxy: String = "",
    val transport: Transport = Transport.TLS,
    val port: Int = 5061,
    val registrationExpirySeconds: Int = 300,
    val keepAliveSeconds: Int = 30,
    val stunServer: String = "",
    val turnServer: String = "",
    val useSrtp: Boolean = true
) {
    fun aor(): String = "${if (transport == Transport.TLS) "sips" else "sip"}:$username@$domain"
}

enum class Transport { UDP, TCP, TLS }
