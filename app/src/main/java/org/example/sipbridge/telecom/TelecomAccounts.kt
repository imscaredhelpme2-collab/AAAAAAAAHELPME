package org.example.sipbridge.telecom

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import org.example.sipbridge.data.SipAccount
import java.util.UUID

object TelecomAccounts {
    fun handle(context: Context, id: String) = PhoneAccountHandle(
        ComponentName(context, SipConnectionService::class.java), id
    )

    fun register(context: Context, account: SipAccount) {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val handle = handle(context, account.id)
        // CAPABILITY_CALL_PROVIDER is a system-managed calling account. Never set SELF_MANAGED.
        val phoneAccount = PhoneAccount.builder(handle, "SIP Calling · ${account.displayName}")
            .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
            .setAddress(Uri.parse(account.aor()))
            .setShortDescription("SIP account ${account.username}@${account.domain}")
            .setSupportedUriSchemes(listOf("sip", "sips"))
            .build()
        telecom.registerPhoneAccount(phoneAccount)
    }

    fun unregister(context: Context, id: String) {
        context.getSystemService(TelecomManager::class.java).unregisterPhoneAccount(handle(context, id))
    }

    fun newId(): String = UUID.randomUUID().toString()
}
