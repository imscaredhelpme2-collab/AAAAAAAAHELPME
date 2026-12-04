# SIP registration 502/503 diagnosis

The device log reports repeated `SIP registration status 502` and `503`, with `registered=false`. These are SIP server-side 5xx responses, not Android Telecom status codes.

Source inspection found a concrete SIP2SIP configuration mismatch in the previous app build:
- It constructed the registrar URI with the account's proxy port (`sip2sip.info:5061` for TLS), although SIP2SIP requires DNS-based server discovery for the registrar domain.
- It left the documented outbound proxy blank by default.
- It used the remote proxy port as the local PJSIP listening port.

The SIP2SIP-specific patch now:
- Uses `sip:sip2sip.info` as the registrar URI with no fixed port, allowing RFC 3263 DNS discovery.
- Defaults the outbound proxy to `proxy.sipthor.net:<port>`.
- Uses proxy port 5061 for TLS and 5060 for UDP/TCP.
- Keeps the selected transport on the proxy route.
- Binds the local PJSIP transport to an OS-assigned port rather than the provider's remote port.

This fixes the app's known SIP2SIP endpoint configuration errors. It cannot guarantee that a 502/503 will disappear: the provider's proxy/upstream service may still be returning the response. If it persists, collect the REGISTER response details and provider-side logs. Never share SIP passwords or Authorization headers.
