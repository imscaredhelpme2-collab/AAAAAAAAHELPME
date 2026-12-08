package org.example.sipbridge.sip

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.example.sipbridge.data.SipAccount
import org.example.sipbridge.data.Transport
import org.pjsip.pjsua2.Account
import org.pjsip.pjsua2.AccountConfig
import org.pjsip.pjsua2.AuthCredInfo
import org.pjsip.pjsua2.Buddy
import org.pjsip.pjsua2.BuddyConfig
import org.pjsip.pjsua2.Call
import org.pjsip.pjsua2.CallOpParam
import org.pjsip.pjsua2.CallSendDtmfParam
import org.pjsip.pjsua2.Endpoint
import org.pjsip.pjsua2.EpConfig
import org.pjsip.pjsua2.IpChangeParam
import org.pjsip.pjsua2.OnCallMediaStateParam
import org.pjsip.pjsua2.OnCallStateParam
import org.pjsip.pjsua2.OnInstantMessageParam
import org.pjsip.pjsua2.OnInstantMessageStatusParam
import org.pjsip.pjsua2.OnIncomingCallParam
import org.pjsip.pjsua2.OnRegStateParam
import org.pjsip.pjsua2.SendInstantMessageParam
import org.pjsip.pjsua2.StringVector
import org.pjsip.pjsua2.TransportConfig
import org.pjsip.pjsua2.pjmedia_srtp_use
import org.pjsip.pjsua2.pjmedia_type
import org.pjsip.pjsua2.pjsip_inv_state
import org.pjsip.pjsua2.pjsip_transport_type_e
import org.pjsip.pjsua2.pjsua_call_flag
import org.pjsip.pjsua2.pjsua_call_media_status
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PJSUA2 adapter. The generated Java bindings and ABI-matched .so files are produced by
 * scripts/build-pjsip-android.sh.
 *
 * THREADING: PJSIP/PJLIB may only be called from threads that PJLIB knows about. The thread that runs
 * Endpoint.libCreate() is registered automatically; arbitrary coroutine threads (Dispatchers.IO) are NOT,
 * and calling into PJSIP from them is undefined behaviour (crashes / silently failing calls). Therefore every
 * call into PJSUA2 in this class runs on ONE dedicated thread ("pjsip-control"). Callbacks from PJSIP's own
 * worker threads are already registered and only touch thread-safe state.
 */
class Pjsua2Engine : SipEngine {
    private companion object { const val TAG = "SipBridge" }

    private val pjExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "pjsip-control").apply { isDaemon = true } }
    private val pj: CoroutineDispatcher = pjExecutor.asCoroutineDispatcher()

    @Volatile private var events: SipEngine.Events? = null
    private val started = AtomicBoolean(false)
    @Volatile private var endpoint: Endpoint? = null
    private val accounts = ConcurrentHashMap<String, NativeAccount>()
    private val calls = ConcurrentHashMap<String, NativeCall>()
    private val transports = ConcurrentHashMap<String, Int>()
    /** One PJSUA2 Buddy per (account, peer): the object PJSUA2 needs to send an out-of-dialog MESSAGE. */
    private val buddies = ConcurrentHashMap<String, Buddy>()
    @Volatile private var configuredDnsServers: List<String> = emptyList()

    override val isStarted: Boolean get() = started.get()

    override fun setEvents(events: SipEngine.Events) { this.events = events }

    override fun setDnsServers(servers: List<String>) {
        configuredDnsServers = servers.filter { it.isNotBlank() }.distinct().take(4)
    }

    /** Must run on the pjsip-control thread. */
    private fun ensureThreadRegistered() {
        val ep = endpoint ?: return
        if (!ep.libIsThreadRegistered()) ep.libRegisterThread(Thread.currentThread().name)
    }

    override suspend fun start() = withContext(pj) {
        if (started.get()) return@withContext
        var ep: Endpoint? = null
        try {
            runCatching { System.loadLibrary("c++_shared") }
                .onFailure { Log.w(TAG, "libc++_shared.so not loaded separately: ${it.message}") }
            System.loadLibrary("pjsua2")
            ep = Endpoint()
            ep.libCreate()          // registers THIS thread with PJLIB
            val cfg = EpConfig()
            // PJSIP diagnostics: SIP messages and resolver decisions show up in logcat.
            cfg.logConfig.level = 5
            cfg.logConfig.consoleLevel = 4
            // PJSIP's SRV resolver is opt-in: supplying DNS servers enables it.
            configuredDnsServers.forEach { dns -> cfg.uaConfig.nameserver.add(dns) }
            Log.i(TAG, "PJSIP DNS SRV resolver ${if (configuredDnsServers.isEmpty()) "DISABLED (no DNS servers supplied)" else "enabled; nameservers=${configuredDnsServers.joinToString()}"}")
            ep.libInit(cfg)
            ep.libStart()
            endpoint = ep
            started.set(true)
            Log.i(TAG, "PJSIP started on thread ${Thread.currentThread().name}")
        } catch (t: Throwable) {
            runCatching { ep?.libDestroy() }
            runCatching { ep?.delete() }
            endpoint = null
            started.set(false)
            val hint = if (t is UnsatisfiedLinkError) " (libpjsua2.so / libc++_shared.so / OpenSSL libs missing from jniLibs for this ABI?)" else ""
            throw IllegalStateException("PJSIP initialization failed: ${t.message}$hint", t)
        }
    }

    override suspend fun updateNetwork(dnsServers: List<String>): Result<Unit> = withContext(pj) {
        runCatching {
            val ep = endpoint ?: return@runCatching
            ensureThreadRegistered()
            setDnsServers(dnsServers)
            if (configuredDnsServers.isNotEmpty()) {
                val v = StringVector()
                configuredDnsServers.forEach { v.add(it) }
                ep.updateNameservers(v)
            }
            // Re-create transport listeners and re-register accounts on the new network.
            ep.handleIpChange(IpChangeParam())
            Log.i(TAG, "PJSIP network updated; nameservers=${configuredDnsServers.joinToString()}")
        }
    }

    override suspend fun register(account: SipAccount): Result<Unit> = withContext(pj) {
        runCatching {
            check(started.get()) { "SIP engine is not started" }
            ensureThreadRegistered()
            require(account.username.isNotBlank() && account.password.isNotBlank() && account.domain.isNotBlank()) { "Account credentials and domain are required" }
            if (accounts.containsKey(account.id)) return@runCatching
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
            val transportId = if (useSip2SipDns) {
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
                regConfig.registerOnAdd = true
                regConfig.timeoutSec = account.registrationExpirySeconds.toLong()
                regConfig.retryIntervalSec = 10L
                if (transportId >= 0) sipConfig.transportId = transportId
                natConfig.udpKaIntervalSec = account.keepAliveSeconds.toLong()
                sipConfig.authCreds.add(AuthCredInfo("Digest", "*", account.authUsername.ifBlank { account.username }, 0, account.password))
                val configuredProxy = if (useSip2SipDns) "" else account.outboundProxy.trim()
                if (configuredProxy.isNotBlank()) {
                    val hasScheme = configuredProxy.startsWith("sip:") || configuredProxy.startsWith("sips:")
                    var proxy = if (hasScheme) configuredProxy else "sip:$configuredProxy"
                    val transportParam = when (account.transport) {
                        Transport.UDP -> "udp"
                        Transport.TCP -> "tcp"
                        Transport.TLS -> "tls"
                    }
                    if (!proxy.contains(";transport=", ignoreCase = true)) proxy += ";transport=$transportParam"
                    sipConfig.proxies.add(if (proxy.contains(";lr")) proxy else "$proxy;lr")
                }
                if (!useSip2SipDns && account.useSrtp && account.transport == Transport.TLS) {
                    mediaConfig.srtpUse = pjmedia_srtp_use.PJMEDIA_SRTP_OPTIONAL
                    mediaConfig.srtpSecureSignaling = 1 // require TLS for SDES keying
                }
            }
            val native = NativeAccount(account.id)
            native.create(cfg)
            accounts[account.id] = native
        }
    }

    override suspend fun unregister(accountId: String): Result<Unit> = withContext(pj) {
        runCatching {
            ensureThreadRegistered()
            buddies.keys.filter { it.startsWith("$accountId|") }.forEach { key -> buddies.remove(key)?.let { runCatching { it.delete() } } }
            val account = accounts.remove(accountId) ?: return@runCatching
            account.shutdown()
            account.delete()
        }
    }

    override suspend fun invite(accountId: String, destination: String, callId: String): Result<Unit> = withContext(pj) {
        runCatching {
            ensureThreadRegistered()
            val uri = SipUriValidator.normalize(destination) ?: error("Invalid SIP URI: $destination")
            val account = accounts[accountId] ?: error("SIP account is not set up in the SIP engine yet")
            // The call object is registered under its public id BEFORE makeCall(), so even the
            // very first callback (e.g. an immediate 4xx/DNS failure) can be routed to Telecom.
            val call = NativeCall(account, -1, callId)
            calls[callId] = call
            try {
                Log.i(TAG, "PJSIP makeCall -> $uri (callId=$callId)")
                call.makeCall(uri, CallOpParam(true))
            } catch (t: Throwable) {
                calls.remove(callId)
                runCatching { call.delete() }
                throw t
            }
        }
    }

    override suspend fun sendMessage(accountId: String, destination: String, body: String): Result<Unit> = withContext(pj) {
        runCatching {
            ensureThreadRegistered()
            val uri = SipUriValidator.normalize(destination) ?: error("Invalid SIP address: $destination")
            val account = accounts[accountId] ?: error("SIP account is not set up in the SIP engine yet")
            val buddy = buddies.getOrPut("$accountId|${uri.lowercase()}") {
                Buddy().also { b -> b.create(account, BuddyConfig().apply { this.uri = uri; subscribe = false }) }
            }
            Log.i(TAG, "PJSIP sendInstantMessage -> $uri (${body.length} chars)")
            buddy.sendInstantMessage(SendInstantMessageParam().apply { contentType = "text/plain"; content = body })
        }
    }

    override suspend fun answer(callId: String) = callResult(callId) { answer(CallOpParam(true).apply { statusCode = 200 }) }
    override suspend fun reject(callId: String) = callResult(callId) { answer(CallOpParam(true).apply { statusCode = 603 }) }
    override suspend fun hangup(callId: String): Result<Unit> = withContext(pj) {
        runCatching {
            ensureThreadRegistered()
            // A call that already ended has nothing left to hang up: that is success, not failure.
            calls[callId]?.hangup(CallOpParam(true))
            Unit
        }
    }
    override suspend fun hold(callId: String, hold: Boolean) = callResult(callId) {
        if (hold) setHold(CallOpParam(true))
        else reinvite(CallOpParam(true).apply { opt.flag = pjsua_call_flag.PJSUA_CALL_UNHOLD.toLong() })
    }
    override suspend fun sendDtmf(callId: String, digit: Char) = callResult(callId) {
        require(digit in "0123456789*#ABCDabcd") { "Unsupported DTMF digit" }
        sendDtmf(CallSendDtmfParam().apply { digits = digit.uppercaseChar().toString() })
    }
    override suspend fun mute(callId: String, muted: Boolean) = callResult(callId) { applyMute(muted) }

    private suspend fun callResult(id: String, action: NativeCall.() -> Unit): Result<Unit> = withContext(pj) {
        runCatching {
            ensureThreadRegistered()
            (calls[id] ?: error("Call no longer exists")).action()
        }
    }

    private inner class NativeAccount(private val accountId: String) : Account() {
        override fun onRegState(prm: OnRegStateParam) {
            val info = runCatching { this.info }.getOrNull()
            val code = info?.regStatus ?: prm.code
            val registered = info?.regIsActive == true && code in 200..299
            val reason = runCatching { info?.regStatusText }.getOrNull()?.takeIf { it.isNotBlank() }
            val detail = buildString {
                append("SIP REGISTER response ").append(code)
                if (reason != null) append(" (").append(reason).append(")")
                append("; active=").append(info?.regIsActive)
            }
            Log.i(TAG, "Registration account=$accountId registered=$registered detail=$detail")
            events?.onRegistration(accountId, registered, detail)
        }

        override fun onInstantMessage(prm: OnInstantMessageParam) {
            events?.onMessage(accountId, prm.fromUri.orEmpty(), prm.contentType.orEmpty(), prm.msgBody.orEmpty())
        }

        override fun onInstantMessageStatus(prm: OnInstantMessageStatusParam) {
            events?.onMessageStatus(accountId, prm.toUri.orEmpty(), prm.msgBody.orEmpty(), prm.code, prm.reason)
        }

        override fun onIncomingCall(prm: OnIncomingCallParam) {
            val publicId = "$accountId:in:${prm.callId}:${System.nanoTime()}"
            val call = NativeCall(this, prm.callId, publicId)
            calls[publicId] = call
            val ci = runCatching { call.info }.getOrNull()
            // Tell the caller we are ringing (the Telecom UI is about to ring the user).
            runCatching { call.answer(CallOpParam().apply { statusCode = 180 }) }
            events?.onIncoming(publicId, accountId, ci?.remoteUri ?: "sip:unknown", null)
        }
    }

    private inner class NativeCall(account: Account, callId: Int, private val publicId: String) : Call(account, callId) {
        @Volatile private var sipConfirmed = false
        @Volatile private var muted = false
        private val heldNotified = AtomicBoolean(false)

        override fun onCallState(prm: OnCallStateParam) {
            val ci = runCatching { info }.getOrNull() ?: return
            when (ci.state) {
                pjsip_inv_state.PJSIP_INV_STATE_EARLY -> events?.onRinging(publicId)
                pjsip_inv_state.PJSIP_INV_STATE_CONFIRMED -> {
                    // The remote party answered. Media is connected in onCallMediaState().
                    sipConfirmed = true
                    events?.onConnected(publicId)
                }
                pjsip_inv_state.PJSIP_INV_STATE_DISCONNECTED -> {
                    Log.i(TAG, "SIP call $publicId ended: ${ci.lastStatusCode} ${ci.lastReason}")
                    calls.remove(publicId)
                    events?.onEnded(publicId, ci.lastReason, ci.lastStatusCode, sipConfirmed)
                    delete() // PJSUA2 Java objects must be explicitly released after disconnection.
                }
            }
        }

        override fun onCallMediaState(prm: OnCallMediaStateParam) {
            runCatching {
                val ci = info
                val ep = checkNotNull(endpoint)
                val adm = ep.audDevManager()
                for (i in 0 until ci.media.size) {
                    val mi = ci.media[i]
                    if (mi.type != pjmedia_type.PJMEDIA_TYPE_AUDIO) continue
                    when (mi.status) {
                        pjsua_call_media_status.PJSUA_CALL_MEDIA_ACTIVE -> {
                            val audio = getAudioMedia(i)
                            audio.startTransmit(adm.playbackDevMedia)
                            if (!muted) adm.captureDevMedia.startTransmit(audio)
                            if (heldNotified.compareAndSet(true, false)) events?.onHeld(publicId, false)
                        }
                        pjsua_call_media_status.PJSUA_CALL_MEDIA_LOCAL_HOLD -> {
                            if (heldNotified.compareAndSet(false, true)) events?.onHeld(publicId, true)
                        }
                    }
                }
            }.onFailure { events?.onFailed(publicId, "Audio setup failed: ${it.message}") }
        }

        fun applyMute(newMuted: Boolean) {
            if (newMuted == muted) return
            muted = newMuted
            val ep = endpoint ?: return
            val ci = info
            val capture = ep.audDevManager().captureDevMedia
            for (i in 0 until ci.media.size) {
                val mi = ci.media[i]
                if (mi.type == pjmedia_type.PJMEDIA_TYPE_AUDIO && mi.status == pjsua_call_media_status.PJSUA_CALL_MEDIA_ACTIVE) {
                    val audio = getAudioMedia(i)
                    if (newMuted) capture.stopTransmit(audio) else capture.startTransmit(audio)
                }
            }
        }
    }
}
