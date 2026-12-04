package org.example.sipbridge.sip

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.example.sipbridge.data.SipAccount
import org.example.sipbridge.data.Transport
import org.pjsip.pjsua2.Account
import org.pjsip.pjsua2.AccountConfig
import org.pjsip.pjsua2.AuthCredInfo
import org.pjsip.pjsua2.Call
import org.pjsip.pjsua2.CallOpParam
import org.pjsip.pjsua2.CallSendDtmfParam
import org.pjsip.pjsua2.EpConfig
import org.pjsip.pjsua2.Endpoint
import org.pjsip.pjsua2.OnCallStateParam
import org.pjsip.pjsua2.OnCallMediaStateParam
import org.pjsip.pjsua2.OnIncomingCallParam
import org.pjsip.pjsua2.OnRegStateParam
import org.pjsip.pjsua2.TransportConfig
import org.pjsip.pjsua2.pjsip_transport_type_e
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** PJSUA2 adapter. The generated Java bindings and ABI-matched .so files are produced by scripts/build-pjsip-android.sh. */
class Pjsua2Engine : SipEngine {
    @Volatile private var events: SipEngine.Events? = null
    private val started = AtomicBoolean(false)
    private var endpoint: Endpoint? = null
    private val accounts = ConcurrentHashMap<String, NativeAccount>()
    private val calls = ConcurrentHashMap<String, NativeCall>()
    private val nativeToPublic = ConcurrentHashMap<Int, String>()
    private val transports = ConcurrentHashMap<String, Int>()
    @Volatile private var configuredDnsServers: List<String> = emptyList()

    override fun setEvents(events: SipEngine.Events) { this.events = events }

    override fun setDnsServers(servers: List<String>) {
        configuredDnsServers = servers.filter { it.isNotBlank() }.distinct().take(4)
    }

    override suspend fun start() = withContext(Dispatchers.IO) {
        if (started.compareAndSet(false, true)) {
            try {
                System.loadLibrary("c++_shared")
                System.loadLibrary("pjsua2")
                val ep = Endpoint()
                ep.libCreate()
                val cfg = EpConfig()
                // Enable PJSIP diagnostics so the actual SIP transaction and DNS
                // resolver decisions are visible in Android logcat during testing.
                cfg.logConfig.level = 5
                cfg.logConfig.consoleLevel = 4
                // PJSIP does NOT enable its SRV resolver merely because the registrar
                // is a hostname. Supplying DNS servers enables its asynchronous SRV/A
                // resolver (PJSIP 2.18 UaConfig.nameserver).
                configuredDnsServers.forEach { dns ->
                    cfg.uaConfig.nameserver.add(dns)
                }
                android.util.Log.i(
                    "SipBridge",
                    "PJSIP DNS SRV resolver ${if (configuredDnsServers.isEmpty()) "DISABLED (no DNS servers supplied)" else "enabled; nameservers=${configuredDnsServers.joinToString()}"}"
                )
                ep.libInit(cfg)
                endpoint = ep
                ep.libStart()
            } catch (t: Throwable) {
                started.set(false)
                endpoint = null
                throw IllegalStateException("PJSIP initialization failed: ${t.message}", t)
            }
        }
    }

    override suspend fun register(account: SipAccount): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            start()
            require(account.username.isNotBlank() && account.password.isNotBlank() && account.domain.isNotBlank()) { "Account credentials and domain are required" }
            accounts[account.id]?.let { return@runCatching Unit }
            val ep = checkNotNull(endpoint)
            val isSip2Sip = account.domain.equals("sip2sip.info", ignoreCase = true)
            // v4 prefilled this proxy value. Treat it as the old default, not an
            // explicit user override, so upgraded accounts also return to DNS discovery.
            val isLegacySip2SipProxy = account.outboundProxy.trim().matches(
                Regex("(?i)^(sip:|sips:)?proxy\\.sipthor\\.net(:\\d+)?(;.*)?$")
            )
            val useSip2SipDns = isSip2Sip && (account.outboundProxy.isBlank() || isLegacySip2SipProxy)
            if (useSip2SipDns && configuredDnsServers.isEmpty()) {
                error("SIP2SIP needs DNS SRV discovery, but Android did not provide DNS servers. Reconnect to a network and retry.")
            }
            // SIP2SIP explicitly requires RFC 3263 NAPTR/SRV/A discovery. For this
            // provider, do not pin a transport, local socket, proxy host, or port:
            // let PJSIP resolve sip2sip.info and choose the advertised service.
            // Other providers may still use the manually configured transport.
            val transportId = if (useSip2SipDns) {
                // Make each advertised transport available, but leave transportId
                // unset so RFC3263 service discovery, not the UI default, chooses it.
                synchronized(transports) {
                    listOf(
                        "UDP" to pjsip_transport_type_e.PJSIP_TRANSPORT_UDP,
                        "TCP" to pjsip_transport_type_e.PJSIP_TRANSPORT_TCP,
                        "TLS" to pjsip_transport_type_e.PJSIP_TRANSPORT_TLS
                    ).forEach { (name, type) ->
                        if (!transports.containsKey("SIP2SIP:$name")) {
                            val localConfig = TransportConfig().apply { port = 0L }
                            transports["SIP2SIP:$name"] = ep.transportCreate(type, localConfig)
                        }
                    }
                }
                -1
            } else {
                val transport = when (account.transport) {
                    Transport.UDP -> pjsip_transport_type_e.PJSIP_TRANSPORT_UDP
                    Transport.TCP -> pjsip_transport_type_e.PJSIP_TRANSPORT_TCP
                    Transport.TLS -> pjsip_transport_type_e.PJSIP_TRANSPORT_TLS
                }
                val transportKey = "${account.transport}:${account.port}"
                synchronized(transports) {
                    transports[transportKey] ?: run {
                        val transportConfig = TransportConfig().apply { port = 0L }
                        ep.transportCreate(transport, transportConfig).also { transports[transportKey] = it }
                    }
                }
            }
            val cfg = AccountConfig().apply {
                // Keep the public AoR as SIP, but choose a transport-specific service
                // URI so PJSIP (which supports SRV/A but not NAPTR) queries the right
                // RFC 3263 SRV owner. TLS uses _sips._tcp; UDP/TCP use _sip._udp/_sip._tcp.
                idUri = "sip:${account.username}@${account.domain}"
                regConfig.registrarUri = if (useSip2SipDns) {
                    when (account.transport) {
                        Transport.TLS -> "sips:${account.domain}"
                        Transport.TCP -> "sip:${account.domain};transport=tcp"
                        Transport.UDP -> "sip:${account.domain};transport=udp"
                    }
                } else {
                    "sip:${account.domain}:${account.port}"
                }
                regConfig.timeoutSec = account.registrationExpirySeconds.toLong()
                regConfig.retryIntervalSec = 10L
                if (transportId >= 0) sipConfig.transportId = transportId
                natConfig.udpKaIntervalSec = account.keepAliveSeconds.toLong()
                sipConfig.authCreds.add(AuthCredInfo("Digest", "*", account.authUsername.ifBlank { account.username }, 0, account.password))
                // Do not auto-populate proxy.sipthor.net for SIP2SIP. Its own
                // documentation says to discover servers/transports via RFC3263.
                // A user-supplied proxy is honored only when explicitly configured.
                val configuredProxy = if (useSip2SipDns) "" else account.outboundProxy.trim()
                if (configuredProxy.isNotBlank()) {
                    val hasScheme = configuredProxy.startsWith("sip:") || configuredProxy.startsWith("sips:")
                    var proxy = if (hasScheme) configuredProxy else "sip:$configuredProxy"
                    val transportParam = when (account.transport) {
                        Transport.UDP -> "udp"
                        Transport.TCP -> "tcp"
                        Transport.TLS -> "tls"
                    }
                    if (!proxy.contains(";transport=", ignoreCase = true)) {
                        proxy += ";transport=$transportParam"
                    }
                    sipConfig.proxies.add(if (proxy.contains(";lr")) proxy else "$proxy;lr")
                }
                if (!useSip2SipDns && account.useSrtp && account.transport == Transport.TLS) {
                    mediaConfig.srtpUse = 1 // PJMEDIA_SRTP_OPTIONAL
                    mediaConfig.srtpSecureSignaling = 1 // require TLS for SDES keying
                }
            }
            val native = NativeAccount(account.id)
            native.create(cfg)
            accounts[account.id] = native
        }
    }

    override suspend fun unregister(accountId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val account = accounts.remove(accountId) ?: return@runCatching
            account.shutdown()
            account.delete()
        }
    }

    override suspend fun invite(accountId: String, destination: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val uri = SipUriValidator.normalize(destination) ?: error("Invalid SIP URI")
            val account = accounts[accountId] ?: error("SIP account is not registered")
            val call = NativeCall(account)
            call.makeCall(uri, CallOpParam(true))
            val nativeId = call.id
            val publicId = "$accountId:$nativeId:${System.nanoTime()}"
            calls[publicId] = call
            nativeToPublic[nativeId] = publicId
            publicId
        }
    }

    override suspend fun answer(callId: String) = callResult(callId) { answer(CallOpParam(true).apply { statusCode = 200 }) }
    override suspend fun reject(callId: String) = callResult(callId) { answer(CallOpParam(true).apply { statusCode = 603 }) }
    override suspend fun hangup(callId: String) = callResult(callId) { hangup(CallOpParam(true)) }
    override suspend fun hold(callId: String, hold: Boolean) = callResult(callId) {
        if (hold) setHold(CallOpParam(true)) else reinvite(CallOpParam(true))
    }
    override suspend fun sendDtmf(callId: String, digit: Char) = callResult(callId) {
        require(digit in "0123456789*#ABCDabcd") { "Unsupported DTMF digit" }
        sendDtmf(CallSendDtmfParam().apply { digits = digit.uppercaseChar().toString() })
    }

    override suspend fun mute(callId: String, muted: Boolean) = callResult(callId) {
        val info = info
        for (i in 0 until info.media.size) {
            val mediaInfo = info.media[i]
            if (mediaInfo.type == 0 && mediaInfo.status == 1) {
                val audio = getAudioMedia(i)
                val capture = checkNotNull(endpoint).audDevManager().captureDevMedia
                if (muted) capture.stopTransmit(audio) else capture.startTransmit(audio)
            }
        }
    }

    private suspend fun callResult(id: String, action: NativeCall.() -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { (calls[id] ?: error("Call no longer exists")).action() }
    }

    private inner class NativeAccount(private val accountId: String) : Account() {
        override fun onRegState(prm: OnRegStateParam) {
            val info = runCatching { this.info }.getOrNull()
            val registered = info?.regIsActive == true && info.regStatus.toInt() in 200..299
            val code = info?.regStatus ?: prm.code
            val reason = runCatching { info?.regStatusText }.getOrNull()?.toString()?.takeIf { it.isNotBlank() }
            val active = info?.regIsActive
            val detail = buildString {
                append("SIP REGISTER response ")
                append(code)
                if (reason != null) append(" (").append(reason).append(")")
                append("; active=").append(active)
            }
            android.util.Log.i("SipBridge", "Registration account=$accountId registered=$registered detail=$detail")
            events?.onRegistration(accountId, registered, detail)
        }
        override fun onIncomingCall(prm: OnIncomingCallParam) {
            val call = NativeCall(this, prm.callId)
            val ci = runCatching { call.info }.getOrNull()
            val publicId = "$accountId:${prm.callId}:${System.nanoTime()}"
            calls[publicId] = call
            nativeToPublic[prm.callId] = publicId
            events?.onIncoming(publicId, accountId, ci?.remoteUri ?: "sip:unknown", ci?.remoteContact)
        }
    }

    private inner class NativeCall(account: Account, callId: Int = -1) : Call(account, callId) {
        @Volatile private var sipConfirmed = false
        private val activeNotified = AtomicBoolean(false)
        private val heldNotified = AtomicBoolean(false)
        private fun notifyActiveWhenMediaReady() {
            if (!sipConfirmed || activeNotified.get()) return
            val activeAudio = runCatching {
                val media = info.media
                (0 until media.size).any { index -> media[index].type == 0 && media[index].status == 1 }
            }.getOrDefault(false)
            if (activeAudio && activeNotified.compareAndSet(false, true)) {
                nativeToPublic[id]?.let { events?.onConnected(it) }
            }
        }
        override fun onCallState(prm: OnCallStateParam) {
            val ci = runCatching { info }.getOrNull() ?: return
            val publicId = nativeToPublic[id] ?: return
            when (ci.state) {
                3 -> events?.onRinging(publicId) // PJSIP_INV_STATE_EARLY
                5 -> { // PJSIP_INV_STATE_CONFIRMED; wait for active negotiated audio before Telecom ACTIVE
                    sipConfirmed = true
                    notifyActiveWhenMediaReady()
                }
                6 -> { // PJSIP_INV_STATE_DISCONNECTED
                    events?.onEnded(publicId, ci.lastReason)
                    calls.remove(publicId)
                    nativeToPublic.remove(id)
                    delete() // PJSUA2 Java objects must be explicitly released after disconnection.
                }
            }
        }
        override fun onCallMediaState(prm: OnCallMediaStateParam) {
            runCatching {
                val ci = info
                notifyActiveWhenMediaReady()
                for (i in 0 until ci.media.size) {
                    val mi = ci.media[i]
                    if (mi.type == 0 && mi.status == 1) {
                        val audio = getAudioMedia(i)
                        val adm = checkNotNull(endpoint).audDevManager()
                        audio.startTransmit(adm.playbackDevMedia)
                        adm.captureDevMedia.startTransmit(audio)
                        if (heldNotified.compareAndSet(true, false)) nativeToPublic[id]?.let { events?.onHeld(it, false) }
                    } else if (mi.type == 0 && mi.status == 2) {
                        if (heldNotified.compareAndSet(false, true)) nativeToPublic[id]?.let { events?.onHeld(it, true) }
                    }
                }
            }.onFailure { events?.onFailed(nativeToPublic[id], "Audio setup failed: ${it.message}") }
        }
    }
}
