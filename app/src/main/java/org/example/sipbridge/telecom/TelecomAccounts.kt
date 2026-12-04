package org.example.sipbridge.telecom

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import org.example.sipbridge.R
import org.example.sipbridge.data.SipAccount
import java.util.UUID

object TelecomAccounts {
    fun handle(context: Context, id: String) = PhoneAccountHandle(
        ComponentName(context, SipConnectionService::class.java), id
    )

    fun label(account: SipAccount) = "SIP Bridge · ${account.displayName}"

    fun register(context: Context, account: SipAccount) {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val handle = handle(context, account.id)
        // CAPABILITY_CALL_PROVIDER is a system-managed calling account (the phone's own in-call UI is used).
        // Never set SELF_MANAGED. Registering again keeps the user's "enabled" choice.
        val phoneAccount = PhoneAccount.builder(handle, label(account))
            .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
            .setIcon(Icon.createWithResource(context, R.drawable.ic_sip_call))
            .setAddress(Uri.fromParts(PhoneAccount.SCHEME_SIP, "${account.username}@${account.domain}", null))
            .setShortDescription("SIP account ${account.username}@${account.domain}")
            .setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_SIP))
            .build()
        telecom.registerPhoneAccount(phoneAccount)
    }

    fun unregister(context: Context, id: String) {
        context.getSystemService(TelecomManager::class.java).unregisterPhoneAccount(handle(context, id))
    }

    /**
     * Whether the user has switched this calling account on (Phone settings -> Calling accounts).
     * Telecom ignores calls for a disabled account. Returns null when it cannot be determined
     * (API < 28, or the account is not registered with Telecom).
     */
    fun isEnabled(context: Context, id: String): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return runCatching {
            context.getSystemService(TelecomManager::class.java)
                .getPhoneAccount(handle(context, id))?.isEnabled
        }.getOrNull()
    }

    fun newId(): String = UUID.randomUUID().toString()
}
