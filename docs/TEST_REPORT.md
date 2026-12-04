# Test report — 2026-12-04

## Verified in this environment

- Project source files and Gradle Kotlin DSL configuration are present.
- Standalone Kotlin compiler smoke test of the SIP URI validator passed for bare SIP addresses, SIP/SIPS schemes, URI parameters, malformed inputs and telephone/emergency URI rejection.
- Native build script passes `bash -n` syntax validation.
- Static inspection confirms the manifest declares a `ConnectionService` protected by `BIND_TELECOM_CONNECTION_SERVICE` and its `android.telecom.ConnectionService` intent filter.
- `TelecomAccounts` requests `CAPABILITY_CALL_PROVIDER` and does not request `CAPABILITY_SELF_MANAGED`.
- No app-owned `InCallService` is declared.
- Outgoing code passes a `sip:` / `sips:` URI to `TelecomManager.placeCall()` and includes `EXTRA_PHONE_ACCOUNT_HANDLE`.
- PJSIP build script pins upstream release tag `2.18` and requests PJSUA2 SWIG Java generation for Android ABIs.

## Not verified

| Check | Result |
|---|---|
| Gradle sync / Android 16 compilation | Not run: Gradle and Android SDK Platform 36 unavailable |
| Unit tests | Not run: Gradle unavailable |
| PJSIP CMake / NDK build | Not run: Android NDK and OpenSSL Android builds unavailable |
| APK installation | Not run: ADB / device unavailable |
| SIP registration | Not tested; native bindings not built |
| Telecom PhoneAccount visibility / enabled state | Not tested on device |
| `ConnectionService` callbacks | Not tested on device |
| Stock in-call UI | Not tested on device; OEM/default dialer dependent |
| SIP URI preservation end-to-end | Not tested end-to-end |
| Incoming SIP calls | Not tested |
| Audio, Bluetooth, mute, hold | Not tested |
| SRTP, STUN/TURN | Not implemented end-to-end |
| Release signing | No signing credentials supplied; no release APK |

## Known incomplete items

- PJSUA2 Kotlin binding is newly added and has not been compiled against the generated Java API from PJSIP 2.18. Expect possible generated API naming/type corrections on first build.
- Registration state is emitted by the engine but not yet rendered in the UI.
- Incoming process wake-up/push integration is not implemented.
- Call history, contacts, DTMF UI, missed call notifications, network-change re-registration, and robust service/process-death recovery are not implemented.
- SRTP model setting, STUN and TURN fields are not yet wired to PJSUA2.

## Acceptance test still required on physical Android 16

Use `adb shell dumpsys telecom`, inspect Android calling-account settings, and capture Logcat while making a SIP call. Confirm the registered account is a managed call provider, `SipConnectionService.onCreateOutgoingConnection()` is called, the destination remains a SIP URI, the SIP session reaches confirmed before Telecom `setActive()`, and the default dialer's in-call UI appears. Test an incoming INVITE separately. Record device model, Android build, default dialer package and provider result.


## SIP2SIP configuration patch (source inspection)

- Registrar URI no longer hard-codes the selected outbound-proxy port.
- SIP2SIP defaults to `proxy.sipthor.net` with the selected proxy port.
- Local PJSIP transport now binds to port 0 (OS-assigned), not the remote proxy port.
- Provider-specific behavior follows the current SIP2SIP settings page.

This source patch has not been compiled or exercised against a live SIP2SIP account in this environment.


## v6 SIP2SIP DNS resolver patch

Source inspection identified that v5 did not configure `EpConfig.uaConfig.nameserver`.
PJSIP's SRV resolver is opt-in; without nameservers it uses ordinary hostname resolution.
v6 passes Android active-network DNS servers into PJSIP before `libInit()` and selects
transport-specific SRV service URIs. Build and live registration remain unverified.


## v7 outgoing-call patch

Compiled (non-UI sources) with Kotlin 2.2.21 against SWIG-generated PJSIP 2.18 bindings + Android 34 stubs; unit logic
for `SipUriValidator` (incl. Telecom's `%40`-encoded address) exercised. Gradle build, Compose UI compile, APK, device
and live-SIP testing remain **not run**. See docs/V7_CALL_FIX.md.
