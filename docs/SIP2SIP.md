# SIP2SIP setup

1. Create/activate a SIP2SIP account on the provider's official site.
2. In SIP Bridge, enter your SIP username and password, registrar/domain `sip2sip.info`, and select a transport supported by the current provider settings.
3. Prefer DNS-based service discovery where the provider supports it. The current alpha UI has an editable proxy and port, but its transport/port handling still needs validation against current provider documentation and account-specific settings.
4. Save the account and enable the SIP Bridge PhoneAccount in Android's calling-account settings.
5. Check PJSIP registration diagnostics before placing calls.

Do not use a fixed server IP. Provider addresses, transport availability and TLS certificates can change. Consult the current official [SIP2SIP settings page](https://sip2sip.info/settings/) and [help pages](https://sip2sip.info/help/).

Provider test destinations previously documented include `3333@sip2sip.info` (media test) and `4444@sip2sip.info` (echo test). Confirm they remain available before relying on them. They are not substitutes for calling a destination you control.

Incoming calls while the process is dead are not guaranteed. A persistent SIP socket can be stopped by Android background restrictions. Provider-side push wake-up integration or an explicit persistent foreground strategy is required for dependable delivery; arrange push support with the provider if available.
