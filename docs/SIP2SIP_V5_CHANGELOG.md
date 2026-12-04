# v5 SIP2SIP registration diagnostic patch

- Corrects v4's auto-filled `proxy.sipthor.net:5061` behavior: it is no longer treated as a required/default outbound proxy.
- Existing saved SIP2SIP accounts containing the v4 default proxy are automatically recognized and switched to DNS discovery (no destructive account-store migration).
- SIP2SIP registrar stays `sip:sip2sip.info` with no fixed port/transport.
- Leaves PJSUA2 account `transportId` unset and makes local UDP/TCP/TLS transports available on OS-assigned ports for DNS service selection.
- Does not force TLS-only SRTP signaling while DNS is free to select another transport.
- Adds registration response text and active-state diagnostics where exposed by the PJSUA2 `AccountInfo`.

Source patch only: no Android SDK/NDK build or live SIP2SIP account test has been performed. If 502 persists, the next required evidence is the SIP REGISTER request/response trace. Redact Authorization/Proxy-Authorization headers and secrets.
