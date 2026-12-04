#!/usr/bin/env bash
set -euo pipefail
PKG="org.example.sipbridge"
DEVICE="${ANDROID_SERIAL:-}"
ADB=(adb)
if [[ -n "$DEVICE" ]]; then ADB+=( -s "$DEVICE" ); fi

"${ADB[@]}" shell dumpsys telecom > telecom-dump.txt
"${ADB[@]}" shell dumpsys package "$PKG" > package-dump.txt
"${ADB[@]}" logcat -d -s TelecomFramework:* Telecom:* SipBridge:* PJSIP:* > sipbridge-logcat.txt

echo "Saved telecom-dump.txt, package-dump.txt and sipbridge-logcat.txt"
echo "Check that PhoneAccount SIP Calling is registered and enabled, and that the ConnectionService component is $PKG/.telecom.SipConnectionService."
echo "Never share logs without reviewing them for SIP identities, IP addresses and call identifiers."
