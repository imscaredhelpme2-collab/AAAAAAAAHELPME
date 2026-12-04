# Outgoing call-flow patch

## Problems fixed

- `TelecomManager.placeCall()` for a managed `ConnectionService` requires the dangerous
  `CALL_PHONE` runtime permission. The app declared it but never requested it. The dialer
  now requests both `CALL_PHONE` and `RECORD_AUDIO` before submitting a call.
- The previous UI returned a success-like message even if `placeCall()` threw. Exceptions
  are now surfaced distinctly as permission or Telecom failures; the success text explicitly
  says only that Telecom received the request, not that a SIP call connected.
- The app used to register the PhoneAccount immediately in the UI and again asynchronously
  in `SipRuntime`. The premature duplicate registration has been removed. The runtime
  registers the Telecom account after SIP account setup succeeds and logs Telecom registration
  failures.
- Failed SIP INVITEs now remove their temporary connection/account map entries rather than
  leaving stale entries.
- `SipConnectionService` now logs when Telecom reports outgoing connection creation failure.

## Device-side requirements

1. Save a valid SIP account and wait for SIP registration setup to complete.
2. Open Android calling-account settings and enable the SIP Bridge account. Android requires
   system-managed `ConnectionService` accounts to be user-enabled before Telecom binds them.
3. Grant microphone and phone-call permissions when prompted.
4. Retry a SIP URI such as `alice@example.org` using a real SIP account/domain.

## Validation

Source inspection and patch consistency checks were performed. This environment does not
contain Gradle, an Android SDK/NDK, or ADB, so an Android compile, APK build, emulator run,
and real-device SIP call could not be performed here. PJSUA2 generated bindings/native
libraries are still required as described in `docs/PJSIP_BUILD.md`.


## Follow-up call lifecycle patch

- Outgoing `Connection` objects no longer transition state before being returned from `onCreateOutgoingConnection`; Telecom owns the initial `STATE_DIALING` transition.
- SIP 180 Ringing for an outgoing INVITE no longer incorrectly changes the Telecom connection to the incoming-call `STATE_RINGING` state.
- Repeated taps / duplicate Telecom requests are debounced and a second overlapping outgoing SIP INVITE is rejected.
- If Telecom disconnects the connection while PJSIP is still creating the INVITE, the bridge now cancels the resulting SIP call as soon as its call ID is available.
- PJSIP operations are serialized during startup, registration, and outgoing INVITE creation to avoid racing endpoint initialization against a call request.
- Added Logcat markers for `onCreateOutgoingConnection`, INVITE start/success/failure, duplicate requests, and premature Telecom disconnects.

For diagnosis, capture `adb logcat -c` then `adb logcat -v time -s SipBridge:I TelecomFramework:I Telecom:I PJSIP:I AndroidRuntime:E`. If `onCreateOutgoingConnection` never appears, the issue is PhoneAccount enablement/Telecom binding rather than SIP signaling. If it appears and `SIP INVITE failed` follows, inspect that exact error and the account registration log.
