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
