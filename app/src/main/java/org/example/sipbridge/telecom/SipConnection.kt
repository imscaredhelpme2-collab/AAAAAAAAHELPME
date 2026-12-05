package org.example.sipbridge.telecom

import android.net.Uri
import android.telecom.Connection
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import org.example.sipbridge.runtime.SipRuntime
import java.util.UUID

class SipConnection : Connection() {
    val bridgeId: String = UUID.randomUUID().toString()
    /** Assigned before the SIP INVITE is created, so every SIP event can be routed to this Connection. */
    @Volatile var sipCallId: String? = null
    @Volatile private var outgoing: Boolean = false
    @Volatile private var finished: Boolean = false

    init {
        setAudioModeIsVoip(true)
        setConnectionCapabilities(CAPABILITY_HOLD or CAPABILITY_SUPPORT_HOLD or CAPABILITY_MUTE)
    }

    override fun onAnswer() { sipCallId?.let(SipRuntime::answer) }
    override fun onReject() {
        sipCallId?.let(SipRuntime::reject)
        finish(DisconnectCause(DisconnectCause.REJECTED))
    }
    override fun onDisconnect() { hangupLocally() }
    override fun onAbort() { hangupLocally() }
    // Hold/unhold: move the Telecom state immediately so the in-call buttons never stay stuck waiting for
    // a SIP/media callback; the SIP re-INVITE runs in the background and SipRuntime reverts on failure.
    override fun onHold() {
        val id = sipCallId ?: return
        if (state == STATE_ACTIVE) setOnHold()
        SipRuntime.hold(id, true)
    }
    override fun onUnhold() {
        val id = sipCallId ?: return
        if (state == STATE_HOLDING) setActive()
        SipRuntime.hold(id, false)
    }
    override fun onPlayDtmfTone(digit: Char) { sipCallId?.let { SipRuntime.dtmf(it, digit) } }
    override fun onStopDtmfTone() { /* RFC 4733 event is sent as a complete digit by PJSIP. */ }

    // Mute: Android 14+ delivers BOTH onMuteStateChanged and onCallAudioStateChanged (the latter can carry a
    // stale value and race the former). Listen to exactly one source per OS version.
    @Volatile private var lastMuted = false
    private fun applyMute(muted: Boolean) {
        if (muted == lastMuted) return
        lastMuted = muted
        sipCallId?.let { SipRuntime.mute(it, muted) }
    }
    @Deprecated("Used below API 34 only; API 34+ uses onMuteStateChanged")
    override fun onCallAudioStateChanged(state: android.telecom.CallAudioState) {
        super.onCallAudioStateChanged(state)
        if (android.os.Build.VERSION.SDK_INT < 34) applyMute(state.isMuted)
    }
    override fun onMuteStateChanged(isMuted: Boolean) {
        super.onMuteStateChanged(isMuted)
        applyMute(isMuted)
    }

    /** Called by the runtime when a hold/unhold re-INVITE failed: put the Telecom state back. */
    fun holdFailed(wantedHold: Boolean) {
        if (wantedHold && state == STATE_HOLDING) setActive()
        else if (!wantedHold && state == STATE_ACTIVE) setOnHold()
    }

    /** The user (or the system UI) ended the call: tear the Telecom call down at once, SIP BYE/CANCEL follows. */
    private fun hangupLocally() {
        val id = sipCallId
        finish(DisconnectCause(DisconnectCause.LOCAL))
        if (id != null) SipRuntime.hangup(id)
    }

    fun prepareOutgoing(address: Uri) {
        outgoing = true
        setAddress(address, TelecomManager.PRESENTATION_ALLOWED)
        // A new Connection starts in STATE_NEW; Telecom keeps the call in "connecting" (no ringback,
        // wrong audio mode, no dial UI) until the ConnectionService moves it to DIALING.
        setDialing()
    }
    fun setIncoming(address: Uri, displayName: String?) {
        setAddress(address, TelecomManager.PRESENTATION_ALLOWED)
        if (!displayName.isNullOrBlank()) setCallerDisplayName(displayName, TelecomManager.PRESENTATION_ALLOWED)
        setRinging()
    }
    fun sipRinging() {
        // SIP 180 Ringing is early progress for an OUTGOING call, not an incoming
        // Telecom ringing state. Keep the outgoing Connection in STATE_DIALING.
        if (!outgoing && state != STATE_DISCONNECTED) setRinging()
    }
    fun sipConnected() { if (!finished && state != STATE_DISCONNECTED) setActive() }

    /** The SIP call ended (remote hangup, busy, 4xx/5xx, cancel...). Maps the SIP outcome to a Telecom cause. */
    fun sipEnded(reason: String?, statusCode: Int, wasAnswered: Boolean) {
        val cause = when {
            wasAnswered -> DisconnectCause(DisconnectCause.REMOTE)
            statusCode == 486 || statusCode == 600 -> DisconnectCause(DisconnectCause.BUSY)
            statusCode == 603 -> DisconnectCause(DisconnectCause.REJECTED)
            statusCode == 487 && !outgoing -> DisconnectCause(DisconnectCause.MISSED)
            statusCode >= 400 -> errorCause("SIP $statusCode ${reason.orEmpty()}".trim(), "sip-$statusCode")
            else -> DisconnectCause(DisconnectCause.REMOTE)
        }
        finish(cause)
    }
    fun sipFailed(reason: String) = finish(errorCause(reason, "sip-failure"))

    private fun errorCause(description: String, reason: String) =
        DisconnectCause(DisconnectCause.ERROR, "SIP call failed", description, reason)

    private fun finish(cause: DisconnectCause) {
        if (finished) return
        finished = true
        if (state != STATE_DISCONNECTED) setDisconnected(cause)
        destroy()
    }
}
