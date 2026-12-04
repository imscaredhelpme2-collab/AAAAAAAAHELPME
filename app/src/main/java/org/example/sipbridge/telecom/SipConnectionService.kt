package org.example.sipbridge.telecom

import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import org.example.sipbridge.runtime.SipRuntime
import org.example.sipbridge.sip.SipUriValidator

/** Managed ConnectionService: intentionally no CAPABILITY_SELF_MANAGED and no app InCallService. */
class SipConnectionService : ConnectionService() {
    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: android.telecom.PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        android.util.Log.i("SipBridge", "onCreateOutgoingConnection: address=${request.address}, account=${request.accountHandle?.id}")
        val uri = request.address
        if (uri == null || uri.scheme !in listOf("sip", "sips") || SipUriValidator.normalize(uri.toString()) == null) {
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "A valid SIP/SIPS URI is required"))
        }
        val accountId = request.accountHandle?.id
            ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "No SIP PhoneAccount selected"))
        val account = SipRuntime.account(accountId)
            ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "SIP account not found"))
        SipRuntime.registrationProblem(accountId)?.let { problem ->
            android.util.Log.e("SipBridge", "Telecom outgoing request rejected before SIP INVITE: $problem")
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, problem))
        }
        val connection = SipConnection()
        connection.setDialing(uri)
        val accepted = SipRuntime.attachOutgoing(connection, account, uri.toString())
        if (!accepted) {
            android.util.Log.w("SipBridge", "Rejecting duplicate outgoing call request")
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.BUSY, "Another SIP call is already being started"))
        }
        return connection
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: android.telecom.PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        val callId = request.extras?.getString(SipRuntime.EXTRA_SIP_CALL_ID)
            ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "Missing SIP call identifier"))
        val address = request.extras?.getParcelable<android.net.Uri>(android.telecom.TelecomManager.EXTRA_INCOMING_CALL_ADDRESS)
            ?: request.address
            ?: android.net.Uri.parse("sip:unknown")
        android.util.Log.i("SipBridge", "onCreateIncomingConnection: callId=$callId address=$address")
        val connection = SipConnection()
        connection.setIncoming(address, request.extras?.getString("displayName"))
        SipRuntime.attachIncoming(callId, connection)
        return connection
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: android.telecom.PhoneAccountHandle?,
        request: ConnectionRequest
    ) {
        request.extras?.getString(SipRuntime.EXTRA_SIP_CALL_ID)?.let(SipRuntime::reject)
    }
    override fun onCreateOutgoingConnectionFailed(
        connectionManagerPhoneAccount: android.telecom.PhoneAccountHandle?,
        request: ConnectionRequest
    ) {
        android.util.Log.e(
            "SipBridge",
            "Telecom rejected outgoing SIP call creation: address=${request.address}, account=${connectionManagerPhoneAccount?.id}"
        )
        super.onCreateOutgoingConnectionFailed(connectionManagerPhoneAccount, request)
    }

}
