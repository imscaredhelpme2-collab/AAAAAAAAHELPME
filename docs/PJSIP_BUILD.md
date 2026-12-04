# PJSIP 2.18 Android build

SIP Bridge uses PJSUA2, not a home-grown SIP parser or RTP implementation. The project pins the upstream release tag **2.18**. PJSIP 2.18 added the supported CMake Android build flow and is the first release used by this project's native build script.

## Licensing

PJSIP is dual licensed under GPL v2-or-later or a commercial license. This repository selects GPL-2.0-or-later for the open-source distribution. Distributing an APK that contains PJSIP requires complying with the GPL for the combined work and shipping the corresponding source/notices as required. A proprietary distribution requires a commercial license from Teluu. Check all third-party component licenses before redistributing binaries.

## Required build tools

- Android Studio / Android SDK Platform 36 and Build Tools
- JDK 17 (Android Gradle Plugin 8.13.2)
- Android NDK r28 or later (r28 supports 16 KB page-size alignment by default)
- CMake 3.28 or later
- Ninja
- SWIG
- Git
- OpenSSL built for each target Android ABI, with headers and shared libraries

The project does not check in prebuilt native binaries. This avoids shipping ABI-mismatched or untraceable native artifacts.

## Build PJSIP

From the repository root, set `ANDROID_NDK_ROOT` and `OPENSSL_DIR`. `OPENSSL_DIR` must contain ABI-specific subdirectories `arm64-v8a/` and `x86_64/`, each with `include/` and `lib/`. The TLS backend is mandatory in CMake (`PJLIB_WITH_SSL=openssl`); the build must fail rather than silently dropping TLS.

```bash
export ANDROID_NDK_ROOT="$HOME/Android/Sdk/ndk/28.2.13676358"
export OPENSSL_DIR="$HOME/android-openssl"
./scripts/build-pjsip-android.sh
```

The script checks out PJSIP tag `2.18`, builds `arm64-v8a` and `x86_64` with API 26 minimum, asks PJSIP's CMake build to generate the SWIG Java bindings, and copies the resulting Java and native artifacts into `app/src/main`. NDK r28 provides flexible 16 KB page-size support. Review the CMake output and verify `libpjsua2.so`, `libc++_shared.so`, and OpenSSL libraries exist for both ABIs before packaging.

Then build the Android app:

```bash
gradle --version   # use Gradle 8.13 with JDK 17
 gradle :app:testDebugUnitTest :app:assembleDebug
```

The resulting debug APK should be at `app/build/outputs/apk/debug/app-debug.apk`.

## Engine integration

`Pjsua2Engine.kt` binds generated `org.pjsip.pjsua2` classes to the app's `SipEngine` interface. It creates an Endpoint, SIP transports, Account objects, Call objects, connects active audio media to the PJSIP audio device manager, and reports call state back to the Telecom bridge.

The implementation is source-integrated but **not compiled or runtime-verified in this environment**. The first build with the generated PJSUA2 Java sources is expected to expose any SWIG-version/API-signature mismatches. Resolve those against the generated Java files for the pinned 2.18 tag; do not replace the required managed Telecom architecture.

## Security configuration

- OpenSSL is required at configure time. TLS certificate verification must remain enabled; never set `verifyServer=false` or `verifyClient=false` to work around certificate errors.
- For generic providers the UI can select TLS/TCP/UDP and a proxy port. SIP2SIP accounts using automatic RFC3263 discovery leave account transport selection unset; UDP, TCP, and TLS local transports are created on OS-assigned ports so the resolver can select the provider-advertised service.
- The Kotlin adapter requests optional SRTP only when the account uses TLS and `useSrtp=true`, and requires TLS signalling for SDES keying. UDP/TCP accounts do not currently negotiate SRTP. This has not been runtime-tested. Mandatory SRTP policy and per-account STUN/TURN credentials are not yet exposed or wired.
- PJSIP supports SRTP via `AccountMediaConfig.srtpUse` and can require TLS signalling with `srtpSecureSignaling=1`; see the official SRTP guide before enabling it.

## Upstream references

- [PJSIP Android requirements](https://docs.pjsip.org/en/latest/get-started/android/requirements.html)
- [PJSIP Android CMake build](https://docs.pjsip.org/en/latest/get-started/android/build_cmake.html)
- [PJSUA2 calls](https://docs.pjsip.org/en/latest/pjsua2/using/call.html)
- [PJSUA2 accounts](https://docs.pjsip.org/en/latest/pjsua2/using/account.html)
- [PJSIP licensing](https://docs.pjsip.org/en/latest/overview/license_pjsip.html)
