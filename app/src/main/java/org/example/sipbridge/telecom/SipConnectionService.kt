package org.example.sipbridge.telecom

import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import org.example.sipbridge.runtime.SipRuntime
import org.example.sipbridge.sip.SipUriValidator

/** Managed ConnectionService: intentionally no CAPABILITY_SELF_MANAGED and no app InCallService. */
class SipConnectionService : ConnectionService() {
    private fun failed(cause: Int, text: String): Connection {
        android.util.Log.e("SipBridge", "Telecom outgoing request failed: $text")
        return Connection.createFailedConnection(DisconnectCause(cause, "SIP call failed", text, "sip-bridge"))
    }

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: android.telecom.PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        val uri = request.address
        android.util.Log.i("SipBridge", "onCreateOutgoingConnection: address=$uri, account=${request.accountHandle?.id}")
        if (uri == null || uri.scheme?.lowercase() !in listOf("sip", "sips")) {
            return failed(DisconnectCause.ERROR, "A SIP address is required")
        }
        // IMPORTANT: Telecom builds this Uri with Uri.fromParts("sip", "user@host", null), whose toString()
        // percent-encodes '@' ("sip:3333%40sip2sip.info"). Always rebuild the destination from the DECODED
        // scheme-specific part, otherwise every call is rejected as "invalid" before any INVITE is sent.
        val destination = SipUriValidator.normalize("${uri.scheme}:${uri.schemeSpecificPart}")
            ?: return failed(DisconnectCause.ERROR, "Not a valid SIP address: ${uri.schemeSpecificPart}")
        val accountId = request.accountHandle?.id
            ?: return failed(DisconnectCause.ERROR, "No SIP calling account selected")
        val account = SipRuntime.account(accountId)
            ?: return failed(DisconnectCause.ERROR, "SIP account not found")
        val connection = SipConnection()
        connection.prepareOutgoing(uri)
        if (!SipRuntime.attachOutgoing(connection, account, destination)) {
            return failed(DisconnectCause.BUSY, "Another SIP call is already being started")
        }
        return connection
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: android.telecom.PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        val callId = request.extras?.getString(SipRuntime.EXTRA_SIP_CALL_ID)
            ?: return failed(DisconnectCause.ERROR, "Missing SIP call identifier")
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
