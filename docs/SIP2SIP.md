# SIP2SIP setup

Use the username and password chosen when signing up.

| Field | Value |
|---|---|
| SIP username | Username chosen during signup (without `@sip2sip.info`) |
| Authentication username | Leave blank to use the SIP username, unless SIP2SIP tells you otherwise |
| Password | SIP2SIP account password |
| Registrar / domain | `sip2sip.info` |
| Outbound proxy | `proxy.sipthor.net` |
| Transport | UDP or TCP on proxy port `5060`; TLS on proxy port `5061` |

The app keeps the registrar URI as `sip:sip2sip.info` without a hard-coded port so PJSIP can perform SIP DNS discovery. It routes requests through `proxy.sipthor.net` and uses the selected transport. It binds its local SIP socket to an OS-assigned port; the proxy port is not a local listening port.

SIP2SIP's official settings page says clients must use RFC 3263 DNS discovery (`NAPTR`, `SRV`, then `A`) and must not pin an IP address. For TLS, append `:5061` to the outbound proxy. SIP2SIP also advises against manually enabling NAT discovery/STUN features because its infrastructure handles NAT traversal.

If registration still returns 502/503 with these settings, the response is coming from the SIP server/proxy path. Capture the full `SipBridge` log and, if possible, the SIP REGISTER response details (status, reason phrase, and response headers). Do not share your password or Authorization header.

Official provider documentation: https://sip2sip.info/settings/
