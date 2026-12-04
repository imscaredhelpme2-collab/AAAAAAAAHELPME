# Gradle compile fixes

The following source-level fixes address the Kotlin compiler errors reported by CI:

1. `MainActivity.kt`: use `TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS`. There is no
   `Settings.ACTION_MANAGE_PHONE_ACCOUNTS` constant.
2. `Pjsua2Engine.kt`: configure UDP keepalive through `AccountConfig.natConfig.udpKaIntervalSec`,
   not `sipConfig.udpKaIntervalSec`. PJSUA2 exposes this setting on `AccountNatConfig`.
3. `SipConnection.kt`: qualify the caller-ID presentation constant as
   `TelecomManager.PRESENTATION_ALLOWED`.
4. `app/build.gradle.kts`: move Kotlin JVM target configuration to the Kotlin
   `compilerOptions` DSL to avoid the deprecated `kotlinOptions.jvmTarget` property.

These are source fixes, not a claim that the project has passed Gradle. Re-run
`:app:testDebugUnitTest` and `:app:assembleDebug` in an Android SDK/NDK-enabled
environment and report any subsequent errors.
