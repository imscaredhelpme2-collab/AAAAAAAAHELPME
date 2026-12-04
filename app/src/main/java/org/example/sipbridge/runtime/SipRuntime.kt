package org.example.sipbridge.runtime

import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.os.Bundle
import android.telecom.TelecomManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.example.sipbridge.data.AccountStore
import org.example.sipbridge.data.SipAccount
import org.example.sipbridge.sip.Pjsua2Engine
import org.example.sipbridge.sip.SipEngine
import org.example.sipbridge.telecom.SipConnection
import org.example.sipbridge.telecom.TelecomAccounts
import java.util.concurrent.ConcurrentHashMap

/** Process-wide owner of PJSIP. Telecom ConnectionService and UI both use this bridge. */
object SipRuntime : SipEngine.Events {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine: SipEngine = Pjsua2Engine()
    private val connections = ConcurrentHashMap<String, SipConnection>()
    private val accountForCall = ConcurrentHashMap<String, String>()
    private val engineMutex = Mutex()
    private val cancelledOutgoing = ConcurrentHashMap.newKeySet<String>()
    private val outgoingInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    private data class RegistrationState(val registered: Boolean, val detail: String)
    private val registrationStates = ConcurrentHashMap<String, RegistrationState>()
    @Volatile private var appContext: Context? = null

    /** Returns null only when the SIP registrar has confirmed a successful 2xx registration. */
    fun registrationProblem(accountId: String): String? {
        val state = registrationStates[accountId]
            ?: return "SIP registration has not completed yet. Wait for the account to register before calling."
        return if (state.registered) null else "SIP account is not registered: ${state.detail}. Check the SIP registrar/domain, outbound proxy, transport and provider status."
    }

    fun initialize(context: Context) {
        val app = context.applicationContext
        appContext = app
        engine.setEvents(this)
        // PJSIP's SRV resolver is opt-in. Pass the DNS servers of the currently
        // active Android network before start()/libInit(), so SIP2SIP service
        // discovery uses the same resolver configuration as the phone.
        val dnsServers = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val network = cm.activeNetwork
            cm.getLinkProperties(network)?.dnsServers
                ?.filterNot { it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress }
                ?.mapNotNull { it.hostAddress?.substringBefore('%') }
                .orEmpty()
        }.getOrDefault(emptyList())
        engine.setDnsServers(dnsServers)
        android.util.Log.i("SipBridge", "Active network DNS servers: ${if (dnsServers.isEmpty()) "<none>" else dnsServers.joinToString()}")
        scope.launch {
            engineMutex.withLock {
                runCatching { engine.start() }
                    .onFailure { android.util.Log.e("SipBridge", "PJSIP startup failed", it) }
                AccountStore(context).all().forEach { account ->
                    registrationStates[account.id] = RegistrationState(false, "Registration pending")
                    runCatching { engine.register(account) }
                        .onFailure { android.util.Log.e("SipBridge", "SIP account initialization failed: ${account.id}", it) }
                }
            }
        }
    }

    fun register(account: SipAccount) {
        val context = appContext ?: return
        scope.launch {
            registrationStates[account.id] = RegistrationState(false, "Registration pending")
            val result = engineMutex.withLock { engine.register(account) }
            if (result.isSuccess) {
                runCatching { TelecomAccounts.register(context, account) }
                    .onFailure { android.util.Log.e("SipBridge", "Telecom PhoneAccount registration failed for account=${account.id}", it) }
            } else {
                android.util.Log.w("SipBridge", "SIP registration setup failed for account=${account.id}: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    fun unregister(accountId: String) {
        registrationStates.remove(accountId)
        scope.launch {
            engine.unregister(accountId)
            appContext?.let { context -> runCatching { TelecomAccounts.unregister(context, accountId) } }
        }
    }

    fun attachOutgoing(connection: SipConnection, account: SipAccount, destination: String): Boolean {
        val registrationProblem = registrationProblem(account.id)
        if (registrationProblem != null) {
            android.util.Log.e("SipBridge", "Outgoing call blocked: $registrationProblem")
            connection.sipFailed(registrationProblem)
            return false
        }
        // A Telecom UI can issue multiple placeCall requests while the first one is pending.
        // Do not create overlapping SIP INVITEs from repeated taps.
        if (!outgoingInProgress.compareAndSet(false, true)) return false
        val key = connection.bridgeId
        connections[key] = connection
        accountForCall[key] = account.id
        android.util.Log.i("SipBridge", "Starting SIP INVITE account=${account.id}, destination=$destination, bridge=$key")
        scope.launch {
            val result = runCatching { engineMutex.withLock { engine.invite(account.id, destination) } }
                .getOrElse { Result.failure(it) }
            result.onSuccess { sipId ->
                connection.sipCallId = sipId
                connections.remove(key)
                accountForCall.remove(key)
                if (connection.state == android.telecom.Connection.STATE_DISCONNECTED || cancelledOutgoing.remove(key)) {
                    android.util.Log.w("SipBridge", "Telecom disconnected before SIP INVITE completed; cancelling SIP call $sipId")
                    scope.launch { engineMutex.withLock { engine.hangup(sipId) } }
                    outgoingInProgress.set(false)
                    return@onSuccess
                }
                connections[sipId] = connection
                accountForCall[sipId] = account.id
                android.util.Log.i("SipBridge", "SIP INVITE created callId=$sipId; waiting for SIP progress/answer")
            }.onFailure { error ->
                connections.remove(key)
                accountForCall.remove(key)
                outgoingInProgress.set(false)
                android.util.Log.e("SipBridge", "SIP INVITE failed for account=${account.id}: ${error.message}", error)
                connection.sipFailed(error.message ?: "SIP INVITE failed")
            }
        }
        return true
    }

    fun cancelOutgoing(bridgeId: String) {
        cancelledOutgoing.add(bridgeId)
        connections.remove(bridgeId)
        accountForCall.remove(bridgeId)
        android.util.Log.i("SipBridge", "Telecom cancelled pending outgoing call bridge=$bridgeId")
        // The INVITE coroutine will send CANCEL/BYE as soon as PJSIP returns its call id.
    }

    fun attachIncoming(sipCallId: String, connection: SipConnection) {
        connections[sipCallId] = connection
        connection.sipCallId = sipCallId
        connection.sipRinging()
    }

    fun answer(callId: String) { scope.launch { engine.answer(callId).onFailure { connections[callId]?.sipFailed(it.message ?: "Answer failed") } } }
    fun reject(callId: String) { scope.launch { engine.reject(callId).onFailure { connections[callId]?.sipFailed(it.message ?: "Reject failed") } } }
    fun hangup(callId: String) { scope.launch { engine.hangup(callId).onFailure { connections[callId]?.sipFailed(it.message ?: "Hangup failed") } } }
    fun hold(callId: String, hold: Boolean) {
        scope.launch { engine.hold(callId, hold) }
    }
    fun mute(callId: String, muted: Boolean) { scope.launch { engine.mute(callId, muted) } }
    fun dtmf(callId: String, digit: Char) { scope.launch { engine.sendDtmf(callId, digit) } }

    override fun onRegistration(accountId: String, registered: Boolean, detail: String?) {
        val message = detail ?: if (registered) "Registered" else "Registration failed without a SIP response code"
        registrationStates[accountId] = RegistrationState(registered, message)
        if (registered) {
            android.util.Log.i("SipBridge", "SIP registration account=$accountId registered=true detail=$message")
        } else {
            android.util.Log.e("SipBridge", "SIP registration account=$accountId registered=false detail=$message; outgoing calls are disabled")
        }
    }
    override fun onRinging(callId: String) { connections[callId]?.sipRinging() }
    override fun onConnected(callId: String) { connections[callId]?.sipConnected() }
    override fun onHeld(callId: String, held: Boolean) { if (held) connections[callId]?.setOnHold() else connections[callId]?.sipConnected() }
    override fun onEnded(callId: String, reason: String?) {
        outgoingInProgress.set(false)
        val connection = connections.remove(callId)
        connection?.let { connections.remove(it.bridgeId); it.sipEnded(reason) }
        accountForCall.remove(callId)
    }
    override fun onFailed(callId: String?, reason: String) {
        outgoingInProgress.set(false)
        android.util.Log.e("SipBridge", "SIP call failed callId=$callId reason=$reason")
        callId?.let { connections[it]?.sipFailed(reason) }
    }
    override fun onIncoming(callId: String, accountId: String, from: String, displayName: String?) {
        val context = appContext ?: return
        val account = AccountStore(context).get(accountId) ?: run { reject(callId); return }
        accountForCall[callId] = accountId
        val extras = Bundle().apply {
            putString(EXTRA_SIP_CALL_ID, callId)
            putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, Uri.parse(from))
        }
        runCatching {
            context.getSystemService(TelecomManager::class.java)
                .addNewIncomingCall(TelecomAccounts.handle(context, account.id), extras)
        }.onFailure { reject(callId) }
    }

    fun account(id: String): SipAccount? = appContext?.let { AccountStore(it).get(id) }
    const val EXTRA_SIP_CALL_ID = "org.example.sipbridge.extra.SIP_CALL_ID"
}
