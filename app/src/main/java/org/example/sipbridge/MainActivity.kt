package org.example.sipbridge

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.example.sipbridge.data.AccountStore
import org.example.sipbridge.data.SipAccount
import org.example.sipbridge.data.Transport
import org.example.sipbridge.runtime.SipRuntime
import org.example.sipbridge.sms.ShizukuShell
import org.example.sipbridge.sms.SmsSync
import org.example.sipbridge.sip.SipUriValidator
import org.example.sipbridge.telecom.TelecomAccounts
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var pendingCall: (() -> Unit)? = null
    @Volatile private var lastCallRequestAt = 0L
    private val callPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val action = pendingCall
        pendingCall = null
        if (grants[Manifest.permission.RECORD_AUDIO] == true &&
            grants[Manifest.permission.CALL_PHONE] == true) {
            action?.invoke()
        } else {
            android.widget.Toast.makeText(this,
                "Microphone and phone-call permissions are required to place SIP calls.",
                android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme {
            SipHome(
                accounts = AccountStore(this).all(),
                onSave = { name, user, auth, pass, host, proxy, transport, port ->
                    val account = SipAccount(UUID.randomUUID().toString(), name, user, auth.ifBlank { user }, pass, host,
                        outboundProxy = proxy, transport = transport, port = port)
                    AccountStore(this).save(account)
                    SipRuntime.register(account)
                    account
                },
                onDelete = { id -> SipRuntime.unregister(id); AccountStore(this).delete(id) },
                onCall = { destination, accountId ->
                    val account = AccountStore(this).get(accountId) ?: return@SipHome "Select a saved SIP account first"
                    val uri = SipUriValidator.normalizeForAccount(destination, account.domain)
                        ?: return@SipHome "Enter a SIP address like alice@sip2sip.info, or just an extension (e.g. 3333) to call it on ${account.domain}"
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastCallRequestAt < 2000L) {
                        return@SipHome "Call request already submitted. Please wait before trying again."
                    }
                    lastCallRequestAt = now
                    // Android Telecom only routes plain sip: addresses (it drops sips:). Transport security
                    // (TLS/SRTP) is decided by the account settings, not by the URI scheme.
                    val telecomUri = if (uri.startsWith("sips:", ignoreCase = true)) "sip:" + uri.substring(5) else uri
                    val telecom = getSystemService(TelecomManager::class.java)
                    val handle = TelecomAccounts.handle(this, account.id)
                    val launch: () -> String = {
                        try {
                            val extras = Bundle().apply {
                                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                            }
                            telecom.placeCall(Uri.parse(telecomUri), extras)
                            "Calling $telecomUri through the phone's call screen ..."
                        } catch (e: SecurityException) {
                            "Call permission denied: ${e.message}"
                        } catch (e: Exception) {
                            "Telecom could not place call: ${e.message}"
                        }
                    }
                    // Telecom silently ignores calls for a calling account the user has not switched on.
                    var enabled = TelecomAccounts.isEnabled(this, account.id)
                    if (enabled == null) {
                        runCatching { TelecomAccounts.register(this, account) }
                        enabled = TelecomAccounts.isEnabled(this, account.id)
                    }
                    if (enabled == false) {
                        openCallingAccountSettings()
                        return@SipHome "First switch on \"${TelecomAccounts.label(account)}\" in the calling-account settings that just opened " +
                            "(Samsung: Phone app > ⋮ > Settings > Calling accounts), then come back and tap Call again."
                    }
                    val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE)
                        .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
                    if (missing.isNotEmpty()) {
                        pendingCall = {
                            val result = launch()
                            android.widget.Toast.makeText(this, result, android.widget.Toast.LENGTH_LONG).show()
                        }
                        callPermissions.launch(missing.toTypedArray())
                        "Grant microphone and phone-call permissions to continue."
                    } else {
                        launch()
                    }
                },
                onCallingSettings = { openCallingAccountSettings() },
                onSendMessage = { to, text, accountId ->
                    val account = AccountStore(this).get(accountId) ?: return@SipHome "Select a saved SIP account first"
                    val uri = SipUriValidator.normalizeForAccount(to, account.domain)
                        ?: return@SipHome "Enter who to message, like alice@sip2sip.info (or just a username on ${account.domain})"
                    if (text.isBlank()) return@SipHome "Type a message first"
                    SipRuntime.sendMessage(account, uri, text.trim())
                    "Sending message to ${uri.substringAfter(':')} ..."
                },
                onSyncMessages = {
                    when {
                        SipRuntime.pendingMessageCount() == 0 -> "No new SIP messages to sync"
                        !ShizukuShell.isRunning() -> "Start Shizuku first. It is needed to hand the default SMS role to SIP Bridge for a few seconds and back."
                        !ShizukuShell.hasPermission() -> { ShizukuShell.requestPermission(); "Allow SIP Bridge in the Shizuku prompt, then tap Sync messages again." }
                        else -> {
                            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            SipRuntime.syncMessages(this); "Syncing messages ..."
                        }
                    }
                }
            )
        } }
    }

    /** Opens the system calling-account settings; some OEM builds lack the action, so never crash on it. */
    private fun openCallingAccountSettings() {
        val candidates = listOf(
            Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS),
            Intent(TelecomManager.ACTION_SHOW_CALL_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        android.widget.Toast.makeText(this, "Open the Phone app > Settings > Calling accounts and enable SIP Bridge.", android.widget.Toast.LENGTH_LONG).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SipHome(
    accounts: List<SipAccount>,
    onSave: (String, String, String, String, String, String, Transport, Int) -> SipAccount,
    onDelete: (String) -> Unit,
    onCall: (String, String) -> String,
    onCallingSettings: () -> Unit,
    onSendMessage: (String, String, String) -> String,
    onSyncMessages: () -> String
) {
    var display by remember { mutableStateOf("My SIP") }
    var username by remember { mutableStateOf("") }
    var authUser by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("sip2sip.info") }
    var proxy by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf("5061") }
    var transport by remember { mutableStateOf(Transport.TLS) }
    var destination by remember { mutableStateOf("") }
    var messageTo by remember { mutableStateOf("") }
    var messageText by remember { mutableStateOf("") }
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    var addressStyle by remember { mutableStateOf(SmsSync.getStyle(uiContext)) }
    var openAfterSync by remember { mutableStateOf(SmsSync.getOpenAfter(uiContext)) }
    var pendingMessages by remember { mutableStateOf(SipRuntime.pendingMessageCount()) }
    val accountItems = remember { androidx.compose.runtime.mutableStateListOf<SipAccount>().apply { addAll(accounts) } }
    var selectedId by remember { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }
    var status by remember { mutableStateOf(SipRuntime.lastStatus.ifBlank { "Configure a SIP account, then enable it in Android calling-account settings." }) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(Unit) {
        // Live registration / call progress and errors from the SIP engine.
        SipRuntime.statusListener = { message -> mainHandler.post { status = message } }
        SipRuntime.messagesListener = { mainHandler.post { pendingMessages = SipRuntime.pendingMessageCount() } }
        onDispose { SipRuntime.statusListener = null; SipRuntime.messagesListener = null }
    }
    var showAccountEditor by remember { mutableStateOf(true) }
    val currentAccount = accountItems.firstOrNull { it.id == selectedId }

    LazyColumn(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("SIP Bridge", style = MaterialTheme.typography.headlineMedium) }
        item { Text("SIP accounts", style = MaterialTheme.typography.titleMedium) }
        items(accountItems, key = { it.id }) { account ->
            Card(onClick = { selectedId = account.id }) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(account.displayName, style = MaterialTheme.typography.titleSmall)
                        Text("${account.username}@${account.domain}", style = MaterialTheme.typography.bodySmall)
                        Text(if (account.id == selectedId) "Selected for calls" else "Tap to select", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = { onDelete(account.id); accountItems.remove(account); selectedId = accountItems.firstOrNull()?.id.orEmpty(); status = "Account deleted locally" }) { Text("Delete") }
                }
            }
        }
        item { TextButton(onClick = { showAccountEditor = !showAccountEditor }) { Text(if (showAccountEditor) "Hide account editor" else "Add SIP account") } }
        if (showAccountEditor) {
            item { OutlinedTextField(display, { display = it }, label = { Text("Display name") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(username, { username = it }, label = { Text("SIP username") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(authUser, { authUser = it }, label = { Text("Authentication username (optional)") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(password, { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(domain, { domain = it }, label = { Text("Registrar / domain") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(proxy, { proxy = it }, label = { Text("Outbound proxy (optional)") }, modifier = Modifier.fillMaxWidth()) }
            item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Transport.entries.forEach { t -> FilterChip(selected = transport == t, onClick = {
                    transport = t
                    if (portText == "5061" || portText == "5060") {
                        portText = if (t == Transport.TLS) "5061" else "5060"
                        if (proxy.startsWith("proxy.sipthor.net:")) {
                            proxy = "proxy.sipthor.net:$portText"
                        }
                    }
                }, label = { Text(t.name) }) }
            } }
            item { OutlinedTextField(portText, { portText = it.filter(Char::isDigit) }, label = { Text("Outbound proxy port") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()) }
            item { Text("SIP2SIP: use your signup username/password and domain sip2sip.info. Leave outbound proxy blank so SIP2SIP server and transport are discovered using DNS (RFC 3263). Only enter a proxy if your provider specifically instructs you to.", style = MaterialTheme.typography.bodySmall) }
            item { Button(onClick = {
                val port = portText.toIntOrNull()
                if (username.isBlank() || password.isBlank() || domain.isBlank() || port == null || port !in 1..65535) status = "Enter a username, password, domain and valid port"
                else {
                    val saved = onSave(display, username.trim(), authUser.trim(), password, domain.trim(), proxy.trim(), transport, port)
                    accountItems.add(saved); selectedId = saved.id; password = ""; status = "Account saved. SIP registration started; check Android calling-account settings."
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Save and register account") } }
        }
        item { OutlinedButton(onClick = onCallingSettings, modifier = Modifier.fillMaxWidth()) { Text("Android calling-account settings") } }
        item { HorizontalDivider() }
        item { Text("SIP dialer", style = MaterialTheme.typography.titleMedium) }
        item { Text("Using: ${currentAccount?.let { it.displayName + " · " + it.username + "@" + it.domain } ?: "No account selected"}", style = MaterialTheme.typography.bodySmall) }
        item { OutlinedTextField(destination, { destination = it }, label = { Text("SIP URI or user@domain") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), placeholder = { Text("alice@sip2sip.info") }, singleLine = true) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("1","2","3","4","5","6","7","8","9","*","0","#").forEach { digit ->
                FilledTonalButton(onClick = { destination += digit }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) { Text(digit) }
            }
        } }
        item { Button(onClick = { status = if (selectedId.isBlank()) "Configure/select an account first" else onCall(destination, selectedId) }, modifier = Modifier.fillMaxWidth(), enabled = currentAccount != null) { Text("Call using SIP") } }
        item { HorizontalDivider() }
        item { Text("SIP messages (shown in your SMS app)", style = MaterialTheme.typography.titleMedium) }
        item { OutlinedTextField(messageTo, { messageTo = it }, label = { Text("Message to (user@domain)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), placeholder = { Text("alice@sip2sip.info") }, singleLine = true) }
        item { OutlinedTextField(messageText, { messageText = it }, label = { Text("Message") }, modifier = Modifier.fillMaxWidth(), minLines = 2) }
        item { Button(onClick = {
            status = if (selectedId.isBlank()) "Configure/select an account first" else onSendMessage(messageTo, messageText, selectedId)
            if (!status.startsWith("Enter") && !status.startsWith("Type") && !status.startsWith("Select") && !status.startsWith("Configure")) messageText = ""
        }, modifier = Modifier.fillMaxWidth(), enabled = currentAccount != null) { Text("Send SIP message") } }
        item { OutlinedButton(onClick = { status = onSyncMessages(); pendingMessages = SipRuntime.pendingMessageCount() }, modifier = Modifier.fillMaxWidth()) { Text("Sync messages ($pendingMessages waiting)") } }
        item { Text("Address shown in your SMS app", style = MaterialTheme.typography.labelLarge) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmsSync.AddressStyle.entries.forEach { style ->
                FilterChip(selected = addressStyle == style, onClick = { addressStyle = style; SmsSync.setStyle(uiContext, style) }, label = { Text(style.label) })
            }
        } }
        item { FilterChip(selected = openAfterSync, onClick = { openAfterSync = !openAfterSync; SmsSync.setOpenAfter(uiContext, openAfterSync) }, label = { Text("Open messaging app after sync") }) }
        item { Text("Number alias works like the Fake SMS app (a phone-number-like sender; the real SIP address is put in front of the text). Try Username or SIP address only if you prefer; some messaging apps ignore e-mail-style addresses.", style = MaterialTheme.typography.bodySmall) }
        item { Text("Messages are copied into the SMS database by briefly making SIP Bridge the default SMS app (via Shizuku) and handing the role straight back.", style = MaterialTheme.typography.bodySmall) }
        item { Text(status, style = MaterialTheme.typography.bodyMedium) }
        item { Text("Emergency calls are not supported or routed through SIP. Incoming delivery while the process is stopped depends on provider push support.", style = MaterialTheme.typography.bodySmall) }
    }
}
