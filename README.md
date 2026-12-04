# SIP Bridge — Android SIP / Telecom integration

**Status: v7 — outgoing-call fixes applied (see [docs/V7_CALL_FIX.md](docs/V7_CALL_FIX.md)); not yet device-tested.** The app source now contains a PJSUA2 adapter, a Telecom-managed `ConnectionService` bridge, account persistence, SIP URI dialing, and a native PJSIP build script. This is not yet a verified release: this build environment has no Android SDK, Android NDK, Gradle executable, or ADB, and therefore no APK or device test can honestly be reported.

## Architecture

- Kotlin + Jetpack Compose, min SDK 26, compile/target SDK 36.
- PJSIP/PJSUA2 pinned to upstream release tag `2.18`.
- `PhoneAccount.CAPABILITY_CALL_PROVIDER` (system-managed provider account); **not** `CAPABILITY_SELF_MANAGED`.
- Android `ConnectionService` returns a `Connection` and maps SIP ringing/confirmed/disconnected/hold events.
- Outgoing calls use `TelecomManager.placeCall(Uri, Bundle)` with `EXTRA_PHONE_ACCOUNT_HANDLE` and a `sip:` or `sips:` URI.
- Incoming PJSIP INVITEs call `TelecomManager.addNewIncomingCall()` and are attached by `onCreateIncomingConnection()`.
- No custom `InCallService` is declared. The device's selected in-call UI is expected to render the managed call, but that behavior must be verified on each target device / OEM dialer.
- Credentials are stored using AndroidX EncryptedSharedPreferences backed by Android Keystore.

The stock dialer's numeric keypad is not assumed to accept SIP usernames. Enter SIP destinations in this app's SIP dialer.

## Build

1. Install Android Studio, Android SDK Platform 36, Build Tools, JDK 17, NDK r28+, CMake 3.28+, Ninja, SWIG, Git and Gradle 8.13.
2. Build OpenSSL for `arm64-v8a` and `x86_64`; place each ABI's `include/` and `lib/` under one `OPENSSL_DIR`.
3. Run the PJSIP build script described in [docs/PJSIP_BUILD.md](docs/PJSIP_BUILD.md).
4. Run `gradle :app:testDebugUnitTest :app:assembleDebug`.
5. Install `app/build/outputs/apk/debug/app-debug.apk` on an Android 16 device.

## First-use test procedure

1. Launch the app and add a SIP account. For SIP2SIP, use the username/password you created with the provider and domain `sip2sip.info`; do not assume a server IP.
2. Open Android calling-account settings from the app (Phone app → ⋮ → Settings → Calling accounts) and switch on "SIP Bridge · …". Telecom ignores calls for a disabled account.
3. Wait for successful SIP registration (registration-state display is not yet complete in the UI; inspect Logcat / PJSIP diagnostics during this alpha).
4. Dial `3333@sip2sip.info` (or just `3333`, which is completed with the account domain) or `4444@sip2sip.info` only if these test services are currently documented by the provider, or call a destination you control.
5. Verify the default in-call UI appears, then verify answer/hangup/audio/mute/hold.
6. For incoming tests, register the account from another SIP endpoint and verify Telecom shows the incoming call.

## SIP2SIP notes

The provider uses DNS-based SIP server discovery; do not pin resolved IP addresses. Its settings and transport availability can change. Consult the current [SIP2SIP account settings](https://sip2sip.info/settings/) and [help pages](https://sip2sip.info/help/). The app provides editable transport/port/proxy settings rather than hardcoding one provider endpoint.

## Important limitations

- The PJSUA2 Kotlin adapter has not been compiled against generated PJSIP 2.18 Java bindings in this environment. First Android build may require correcting SWIG-generated API naming/signatures.
- No APK has been generated here.
- The current app UI does not yet display real registration state or full error diagnostics.
- Incoming SIP delivery after Android kills the process is **not guaranteed**. Reliable wake-up requires provider push integration or an explicitly user-approved persistent foreground registration strategy. SIP2SIP push support must be arranged with the provider if available.
- STUN/TURN UI settings are stored but not wired into PJSUA2. The engine requests optional SRTP only for TLS accounts; UDP/TCP SRTP and mandatory SRTP policy are not implemented. SRTP has not been runtime-tested.
- Call history, contact picker, missed-call notifications, DTMF UI, network handover recovery, and full lifecycle recovery remain incomplete.
- Do not use this app for emergency calls. Emergency routing to SIP is intentionally not implemented.

## Licensing

PJSIP is dual-licensed GPL v2-or-later / commercial. This project selects GPL-2.0-or-later. See [LICENSE](LICENSE) and [docs/PJSIP_BUILD.md](docs/PJSIP_BUILD.md). Include complete corresponding source and third-party notices when distributing builds.

## Reports

- [Test report](docs/TEST_REPORT.md)
- [SIP2SIP setup](docs/SIP2SIP.md)
- [Privacy policy](docs/PRIVACY.md)
- [PJSIP build instructions](docs/PJSIP_BUILD.md)
