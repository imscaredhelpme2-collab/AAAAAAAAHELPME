package org.example.sipbridge.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.example.sipbridge.data.AccountStore
import org.example.sipbridge.data.SipAccount
import org.example.sipbridge.sip.Pjsua2Engine
import org.example.sipbridge.sip.SipEngine
import org.example.sipbridge.sms.MessageStore
import org.example.sipbridge.sms.SmsSync
import org.example.sipbridge.telecom.SipConnection
import org.example.sipbridge.telecom.TelecomAccounts
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Process-wide owner of PJSIP. Telecom ConnectionService and UI both use this bridge. */
object SipRuntime : SipEngine.Events {
    private const val TAG = "SipBridge"
    const val EXTRA_SIP_CALL_ID = "org.example.sipbridge.extra.SIP_CALL_ID"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine: SipEngine = Pjsua2Engine()
    /** Serialises engine commands (start / register / invite / hangup ...) so they run in the order issued. */
    private val engineMutex = Mutex()
    /**
     * Call-control commands (answer / hangup / hold / mute / dtmf) must run in the order the user issued them.
     * Launching one coroutine per command on Dispatchers.IO does not guarantee that (two quick taps could be
     * applied reversed, leaving the call stuck muted or on hold), so they go through one FIFO queue.
     */
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    init {
        scope.launch { for (command in commands) runCatching { command() }.onFailure { Log.w(TAG, "Call command failed: ${it.message}") } }
    }
    private fun enqueue(command: suspend () -> Unit) { commands.trySend(command) }
    private val connections = ConcurrentHashMap<String, SipConnection>()
    /** SIP calls that ended before Telecom created their Connection (remote cancelled while ringing). */
    private val endedBeforeAttach = ConcurrentHashMap<String, Int>()
    private val outgoingInProgress = AtomicBoolean(false)
    private data class RegistrationState(val registered: Boolean, val detail: String)
    private val registrationStates = ConcurrentHashMap<String, RegistrationState>()
    @Volatile private var appContext: Context? = null
    @Volatile private var lastNetworkKey: String? = null

    /** Human-readable progress/error line for the UI (called from arbitrary threads). */
    @Volatile var statusListener: ((String) -> Unit)? = null
    @Volatile var lastStatus: String = ""
        private set

    private val store: AccountStore by lazy { AccountStore(checkNotNull(appContext)) }
    private val messages: MessageStore by lazy { MessageStore(checkNotNull(appContext)) }

    /** Called (from any thread) whenever the number of messages waiting for sync changes. */
    @Volatile var messagesListener: (() -> Unit)? = null

    fun pendingMessageCount(): Int = runCatching { messages.pendingCount() }.getOrDefault(0)

    private fun report(message: String) {
        lastStatus = message
        Log.i(TAG, "status: $message")
        statusListener?.invoke(message)
    }

    /** Short description of the last known registration result, for UI and error messages. */
    fun registrationSummary(accountId: String): String {
        val state = registrationStates[accountId] ?: return "registration not started yet"
        return if (state.registered) "registered" else state.detail
    }

    fun initialize(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        engine.setEvents(this)
        scope.launch {
            // Make sure Telecom knows every saved account even if SIP registration is currently failing,
            // so the user can always enable it in the calling-account settings.
            runCatching { store.all() }
                .onSuccess { accounts ->
                    accounts.forEach { account ->
                        registrationStates[account.id] = RegistrationState(false, "Registration pending")
                        runCatching { TelecomAccounts.register(app, account) }
                            .onFailure { Log.e(TAG, "Telecom PhoneAccount registration failed for ${account.id}", it) }
                    }
                }
                .onFailure { Log.e(TAG, "Could not read saved SIP accounts", it) }
        }
        watchNetwork(app)
    }

    // ---- network / engine life-cycle -------------------------------------------------------------

    private fun dnsServersFor(cm: ConnectivityManager, network: Network?): List<String> = runCatching {
        val servers = cm.getLinkProperties(network ?: cm.activeNetwork)?.dnsServers.orEmpty()
            .filterNot { it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress }
        val v4 = servers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        val v6 = servers.filterIsInstance<Inet6Address>().mapNotNull { it.hostAddress?.substringBefore('%') }
        if (v4.isNotEmpty()) v4 else v6
    }.getOrDefault(emptyList())

    private fun watchNetwork(app: Context) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { onNetwork(cm, network) }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) { onNetwork(cm, network) }
            override fun onLost(network: Network) { Log.i(TAG, "Network lost: $network") }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onFailure { e ->
            Log.e(TAG, "Network callback unavailable; starting SIP engine immediately", e)
            scope.launch { engineMutex.withLock { startAndRegisterAllLocked(dnsServersFor(cm, null)) } }
        }
    }

    private fun onNetwork(cm: ConnectivityManager, network: Network) {
        val dns = dnsServersFor(cm, network)
        val key = "$network|${dns.joinToString(",")}"
        if (key == lastNetworkKey) return
        lastNetworkKey = key
        Log.i(TAG, "Default network $network, DNS servers: ${if (dns.isEmpty()) "<none>" else dns.joinToString()}")
        scope.launch {
            engineMutex.withLock {
                if (!engine.isStarted) startAndRegisterAllLocked(dns)
                else if (dns.isNotEmpty()) engine.updateNetwork(dns).onFailure { Log.w(TAG, "Network update failed: ${it.message}") }
            }
        }
    }

    /** Caller must hold [engineMutex]. */
    private suspend fun ensureStartedLocked(dns: List<String>): Boolean {
        if (engine.isStarted) return true
        if (dns.isEmpty()) {
            report("Waiting for a network connection (no DNS servers yet) before starting SIP")
            return false
        }
        engine.setDnsServers(dns)
        val result = runCatching { engine.start() }
        result.onFailure {
            Log.e(TAG, "PJSIP startup failed", it)
            report("SIP engine failed to start: ${it.message}")
        }
        return result.isSuccess
    }

    private suspend fun startAndRegisterAllLocked(dns: List<String>) {
        if (!ensureStartedLocked(dns)) return
        store.all().forEach { registerAccountLocked(it) }
    }

    private suspend fun registerAccountLocked(account: SipAccount) {
        registrationStates.putIfAbsent(account.id, RegistrationState(false, "Registration pending"))
        engine.register(account).onFailure { e ->
            Log.w(TAG, "SIP registration setup failed for account=${account.id}: ${e.message}")
            registrationStates[account.id] = RegistrationState(false, "setup failed: ${e.message}")
            report("SIP account ${account.username}@${account.domain}: ${e.message}")
        }
    }

    // ---- accounts --------------------------------------------------------------------------------

    fun register(account: SipAccount) {
        val context = appContext ?: return
        registrationStates[account.id] = RegistrationState(false, "Registration pending")
        scope.launch {
            runCatching { TelecomAccounts.register(context, account) }
                .onFailure { Log.e(TAG, "Telecom PhoneAccount registration failed for account=${account.id}", it) }
            engineMutex.withLock {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                if (ensureStartedLocked(dnsServersFor(cm, null))) registerAccountLocked(account)
            }
        }
    }

    fun unregister(accountId: String) {
        registrationStates.remove(accountId)
        scope.launch {
            engineMutex.withLock { engine.unregister(accountId) }
            appContext?.let { context -> runCatching { TelecomAccounts.unregister(context, accountId) } }
        }
    }

    fun account(id: String): SipAccount? = appContext?.let { store.get(id) }

    // ---- outgoing calls --------------------------------------------------------------------------

    fun attachOutgoing(connection: SipConnection, account: SipAccount, destination: String): Boolean {
        val context = appContext ?: return false
        // A Telecom UI can issue multiple placeCall requests while the first one is pending.
        if (!outgoingInProgress.compareAndSet(false, true)) return false
        // Registration is NOT a precondition: providers accept authenticated INVITEs from unregistered
        // accounts, and blocking here hid the real SIP error. Just note it in the log.
        val summary = registrationSummary(account.id)
        if (summary != "registered") Log.w(TAG, "Placing call while account is not confirmed registered: $summary")

        // Route every SIP event to this Connection from the very first callback.
        val callId = "${account.id}:out:${System.nanoTime()}"
        connection.sipCallId = callId
        connections[callId] = connection
        Log.i(TAG, "Starting SIP INVITE account=${account.id}, destination=$destination, callId=$callId")
        report("Calling $destination ...")
        scope.launch {
            val result = runCatching {
                engineMutex.withLock {
                    val cm = context.getSystemService(ConnectivityManager::class.java)
                    check(ensureStartedLocked(dnsServersFor(cm, null))) {
                        "SIP engine is not running: $lastStatus"
                    }
                    engine.register(account).getOrThrow()   // no-op when the account already exists
                    engine.invite(account.id, destination, callId).getOrThrow()
                }
            }
            result.onSuccess {
                Log.i(TAG, "SIP INVITE created callId=$callId; waiting for SIP progress/answer")
            }.onFailure { error ->
                Log.e(TAG, "SIP INVITE failed for account=${account.id}: ${error.message}", error)
                connections.remove(callId)
                outgoingInProgress.set(false)
                val message = "${error.message ?: "SIP INVITE failed"} (account: ${registrationSummary(account.id)})"
                report("Call failed: $message")
                connection.sipFailed(message)
            }
        }
        return true
    }

    // ---- call control (all serialised through engineMutex) ---------------------------------------

    fun attachIncoming(sipCallId: String, connection: SipConnection) {
        connection.sipCallId = sipCallId
        val endedStatus = endedBeforeAttach.remove(sipCallId)
        if (endedStatus != null) {
            // The caller gave up before Telecom created the Connection.
            connection.sipEnded("Caller hung up", endedStatus, false)
            return
        }
        connections[sipCallId] = connection
        connection.sipRinging()
    }

    fun answer(callId: String) = enqueue {
        engineMutex.withLock { engine.answer(callId) }.onFailure { connections[callId]?.sipFailed(it.message ?: "Answer failed") }
    }
    fun reject(callId: String) = enqueue {
        engineMutex.withLock { engine.reject(callId) }.onFailure { Log.w(TAG, "Reject failed: ${it.message}") }
    }
    fun hangup(callId: String) = enqueue {
        engineMutex.withLock { engine.hangup(callId) }.onFailure { Log.w(TAG, "Hangup failed: ${it.message}") }
        connections.remove(callId)
        outgoingInProgress.set(false)
    }
    fun hold(callId: String, hold: Boolean) = enqueue {
        engineMutex.withLock { engine.hold(callId, hold) }.onFailure {
            Log.e(TAG, "${if (hold) "Hold" else "Unhold"} failed: ${it.message}", it)
            report("${if (hold) "Hold" else "Resume"} failed: ${it.message}")
            connections[callId]?.holdFailed(hold)
        }
    }
    fun mute(callId: String, muted: Boolean) = enqueue {
        engineMutex.withLock { engine.mute(callId, muted) }.onFailure {
            Log.e(TAG, "${if (muted) "Mute" else "Unmute"} failed: ${it.message}", it)
            report("${if (muted) "Mute" else "Unmute"} failed: ${it.message}")
        }
    }
    fun dtmf(callId: String, digit: Char) = enqueue { engineMutex.withLock { engine.sendDtmf(callId, digit) } }

    // ---- events from the SIP engine (arbitrary threads) ------------------------------------------

    override fun onRegistration(accountId: String, registered: Boolean, detail: String?) {
        val message = detail ?: if (registered) "Registered" else "Registration failed without a SIP response code"
        registrationStates[accountId] = RegistrationState(registered, message)
        if (registered) report("SIP registered ($message)")
        else report("SIP registration failed: $message")
    }
    override fun onRinging(callId: String) { connections[callId]?.sipRinging(); report("Remote party is ringing ...") }
    override fun onConnected(callId: String) { connections[callId]?.sipConnected(); report("Call connected") }
    override fun onHeld(callId: String, held: Boolean) {
        val connection = connections[callId] ?: return
        if (held) connection.setOnHold() else connection.sipConnected()
    }
    override fun onEnded(callId: String, reason: String?, statusCode: Int, wasAnswered: Boolean) {
        outgoingInProgress.set(false)
        val connection = connections.remove(callId)
        if (connection != null) connection.sipEnded(reason, statusCode, wasAnswered)
        else if (callId.contains(":in:")) endedBeforeAttach[callId] = statusCode
        report(if (wasAnswered) "Call ended" else "Call ended: SIP $statusCode ${reason.orEmpty()}".trim())
    }
    override fun onFailed(callId: String?, reason: String) {
        outgoingInProgress.set(false)
        Log.e(TAG, "SIP call failed callId=$callId reason=$reason")
        report("Call failed: $reason")
        callId?.let { connections.remove(it)?.sipFailed(reason) }
    }
    override fun onIncoming(callId: String, accountId: String, from: String, displayName: String?) {
        val context = appContext ?: return
        val account = store.get(accountId) ?: run { reject(callId); return }
        val (address, name) = parseSipIdentity(from, displayName)
        val extras = Bundle().apply {
            putString(EXTRA_SIP_CALL_ID, callId)
            putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, address)
            putString("displayName", name)
        }
        report("Incoming call from ${name ?: address}")
        runCatching {
            context.getSystemService(TelecomManager::class.java)
                .addNewIncomingCall(TelecomAccounts.handle(context, account.id), extras)
        }.onFailure {
            Log.e(TAG, "addNewIncomingCall failed (is the calling account enabled?)", it)
            report("Incoming call rejected: enable the SIP Bridge calling account in Android settings")
            reject(callId)
        }
    }

    // ---- SIP text messages (RFC 3428) -------------------------------------------------------------

    /** `"Alice" <sip:alice@host;x=y>` / `sip:alice@host` -> `alice@host`. */
    private fun peerOf(rawUri: String): String =
        parseSipIdentity(rawUri, null).first.schemeSpecificPart.orEmpty().substringBefore(';').substringBefore('>').trim()

    /** [destination] must already be a normalized sip: URI. Returns immediately; delivery result arrives via status. */
    fun sendMessage(account: SipAccount, destination: String, body: String) {
        val peer = destination.substringAfter(':').substringBefore(';')
        val id = messages.add(account.id, peer, body, incoming = false, time = System.currentTimeMillis(), status = MessageStore.STATUS_PENDING)
        messagesListener?.invoke()
        scope.launch {
            val result = runCatching {
                engineMutex.withLock {
                    val context = checkNotNull(appContext)
                    val cm = context.getSystemService(ConnectivityManager::class.java)
                    check(ensureStartedLocked(dnsServersFor(cm, null))) { "SIP engine is not running: $lastStatus" }
                    engine.register(account).getOrThrow()
                    engine.sendMessage(account.id, destination, body).getOrThrow()
                }
            }
            result.onFailure { error ->
                Log.e(TAG, "Sending SIP message failed: ${error.message}", error)
                messages.setStatus(id, MessageStore.STATUS_FAILED)
                report("Message to $peer failed: ${error.message}")
                messagesListener?.invoke()
            }
        }
    }

    /** Copies queued messages into the SMS database (needs Shizuku for the temporary SMS-role swap). */
    fun syncMessages(context: Context) {
        scope.launch(Dispatchers.IO) { SmsSync.sync(context.applicationContext, messages, ::report); messagesListener?.invoke() }
    }

    override fun onMessage(accountId: String, fromUri: String, contentType: String, body: String) {
        if (!contentType.lowercase().startsWith("text/") || body.isEmpty()) return
        val peer = peerOf(fromUri)
        messages.add(accountId, peer, body, incoming = true, time = System.currentTimeMillis(), status = MessageStore.STATUS_OK)
        report("New SIP message from $peer. Tap \"Sync messages\" to put it in your SMS app.")
        messagesListener?.invoke()
    }

    override fun onMessageStatus(accountId: String, toUri: String, body: String, code: Int, reason: String?) {
        val peer = peerOf(toUri).ifBlank { null }
        val pending = messages.findPendingOutgoing(peer, body) ?: return
        val ok = code in 200..299
        messages.setStatus(pending.id, if (ok) MessageStore.STATUS_OK else MessageStore.STATUS_FAILED)
        report(if (ok) "Message to ${pending.peer} sent" else "Message to ${pending.peer} failed: SIP $code ${reason.orEmpty()}".trim())
        messagesListener?.invoke()
    }

    /** Splits `"Alice" <sip:alice@example.org>;tag=x` into a plain sip: Uri and a display name. */
    private fun parseSipIdentity(raw: String, fallbackName: String?): Pair<Uri, String?> {
        val named = Regex("^\\s*\"?([^\"<]*?)\"?\\s*<(sips?:[^>]+)>").find(raw)
        val uriText = named?.groupValues?.get(2)
            ?: Regex("(sips?:[^;>\\s]+)").find(raw)?.value
            ?: "sip:unknown"
        val name = named?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName
        // Telecom handles are always sip: (it does not route sips:).
        val telecomUri = if (uriText.startsWith("sips:", true)) "sip:" + uriText.substring(5) else uriText
        return Uri.parse(telecomUri) to name
    }
}
