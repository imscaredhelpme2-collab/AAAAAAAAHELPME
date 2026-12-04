package org.example.sipbridge.runtime

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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
    @Volatile private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
        engine.setEvents(this)
        scope.launch {
            runCatching { engine.start() }
            AccountStore(context).all().forEach { account ->
                runCatching { engine.register(account) }
            }
        }
    }

    fun register(account: SipAccount) {
        val context = appContext ?: return
        scope.launch {
            val result = engine.register(account)
            if (result.isSuccess) {
                runCatching { TelecomAccounts.register(context, account) }
                    .onFailure { android.util.Log.e("SipBridge", "Telecom PhoneAccount registration failed for account=${account.id}", it) }
            } else {
                android.util.Log.w("SipBridge", "SIP registration setup failed for account=${account.id}: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    fun unregister(accountId: String) {
        scope.launch {
            engine.unregister(accountId)
            appContext?.let { context -> runCatching { TelecomAccounts.unregister(context, accountId) } }
        }
    }

    fun attachOutgoing(connection: SipConnection, account: SipAccount, destination: String) {
        val key = connection.bridgeId
        connections[key] = connection
        accountForCall[key] = account.id
        scope.launch {
            val result = engine.invite(account.id, destination)
            result.onSuccess { sipId ->
                connection.sipCallId = sipId
                connections.remove(key)
                accountForCall.remove(key)
                connections[sipId] = connection
                accountForCall[sipId] = account.id
            }.onFailure {
                connections.remove(key)
                accountForCall.remove(key)
                connection.sipFailed(it.message ?: "SIP INVITE failed")
            }
        }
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
        android.util.Log.i("SipBridge", "SIP registration account=$accountId registered=$registered detail=${detail ?: "none"}")
    }
    override fun onRinging(callId: String) { connections[callId]?.sipRinging() }
    override fun onConnected(callId: String) { connections[callId]?.sipConnected() }
    override fun onHeld(callId: String, held: Boolean) { if (held) connections[callId]?.setOnHold() else connections[callId]?.sipConnected() }
    override fun onEnded(callId: String, reason: String?) {
        val connection = connections.remove(callId)
        connection?.let { connections.remove(it.bridgeId); it.sipEnded(reason) }
        accountForCall.remove(callId)
    }
    override fun onFailed(callId: String?, reason: String) { callId?.let { connections[it]?.sipFailed(reason) } }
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
