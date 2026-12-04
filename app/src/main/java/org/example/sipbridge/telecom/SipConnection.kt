package org.example.sipbridge.telecom

import android.net.Uri
import android.telecom.Connection
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import org.example.sipbridge.runtime.SipRuntime
import java.util.UUID

class SipConnection : Connection() {
    val bridgeId: String = UUID.randomUUID().toString()
    @Volatile var sipCallId: String? = null

    init {
        setAudioModeIsVoip(true)
        setConnectionCapabilities(CAPABILITY_HOLD or CAPABILITY_SUPPORT_HOLD or CAPABILITY_MUTE)
    }

    override fun onAnswer() { sipCallId?.let(SipRuntime::answer) }
    override fun onReject() { sipCallId?.let(SipRuntime::reject); sipEnded("Call rejected") }
    override fun onDisconnect() { sipCallId?.let(SipRuntime::hangup) }
    override fun onHold() { sipCallId?.let { SipRuntime.hold(it, true) } }
    override fun onPlayDtmfTone(digit: Char) { sipCallId?.let { SipRuntime.dtmf(it, digit) } }
    override fun onStopDtmfTone() { /* RFC 4733 event is sent as a complete digit by PJSIP. */ }
    override fun onUnhold() { sipCallId?.let { SipRuntime.hold(it, false) } }
    @Deprecated("Telecom API 34+ uses onMuteStateChanged")
    override fun onCallAudioStateChanged(state: android.telecom.CallAudioState) {
        super.onCallAudioStateChanged(state)
        sipCallId?.let { SipRuntime.mute(it, state.isMuted) }
    }
    override fun onMuteStateChanged(isMuted: Boolean) {
        super.onMuteStateChanged(isMuted)
        sipCallId?.let { SipRuntime.mute(it, isMuted) }
    }

    fun setDialing(address: Uri) {
        setAddress(address, TelecomManager.PRESENTATION_ALLOWED)
        setDialing()
    }
    fun setIncoming(address: Uri, displayName: String?) {
        setAddress(address, TelecomManager.PRESENTATION_ALLOWED)
        if (!displayName.isNullOrBlank()) setCallerDisplayName(displayName, TelecomManager.PRESENTATION_ALLOWED)
        setRinging()
    }
    fun sipRinging() { if (state != STATE_DISCONNECTED) setRinging() }
    fun sipConnected() { if (state != STATE_DISCONNECTED) setActive() }
    fun sipEnded(reason: String? = null) {
        if (state != STATE_DISCONNECTED) setDisconnected(DisconnectCause(DisconnectCause.LOCAL, reason))
        destroy()
    }
    fun sipFailed(reason: String) {
        if (state != STATE_DISCONNECTED) setDisconnected(DisconnectCause(DisconnectCause.ERROR, reason))
        destroy()
    }
}
