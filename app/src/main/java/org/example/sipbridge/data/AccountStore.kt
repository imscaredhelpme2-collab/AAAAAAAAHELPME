package org.example.sipbridge.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject

/** Encrypted at rest using an Android Keystore-backed master key. */
class AccountStore(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "sip_accounts_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun save(account: SipAccount) {
        val json = JSONObject().apply {
            put("id", account.id); put("displayName", account.displayName)
            put("username", account.username); put("authUsername", account.authUsername)
            put("password", account.password); put("domain", account.domain)
            put("outboundProxy", account.outboundProxy); put("transport", account.transport.name)
            put("port", account.port); put("registrationExpirySeconds", account.registrationExpirySeconds)
            put("keepAliveSeconds", account.keepAliveSeconds); put("stunServer", account.stunServer)
            put("turnServer", account.turnServer); put("useSrtp", account.useSrtp)
        }
        prefs.edit().putString(account.id, json.toString()).apply()
    }

    fun get(id: String): SipAccount? = prefs.getString(id, null)?.let { raw ->
        val j = JSONObject(raw)
        SipAccount(
            id = j.getString("id"), displayName = j.getString("displayName"),
            username = j.getString("username"), authUsername = j.getString("authUsername"),
            password = j.getString("password"), domain = j.getString("domain"),
            outboundProxy = j.optString("outboundProxy"),
            transport = Transport.valueOf(j.optString("transport", "TLS")),
            port = j.optInt("port", 5061),
            registrationExpirySeconds = j.optInt("registrationExpirySeconds", 300),
            keepAliveSeconds = j.optInt("keepAliveSeconds", 30),
            stunServer = j.optString("stunServer"), turnServer = j.optString("turnServer"),
            useSrtp = j.optBoolean("useSrtp", true)
        )
    }

    fun ids(): Set<String> = prefs.all.keys
    fun all(): List<SipAccount> = ids().mapNotNull(::get)
    fun delete(id: String) { prefs.edit().remove(id).apply() }
}
