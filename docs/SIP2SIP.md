# SIP2SIP setup (RFC 3263 DNS discovery)

Use the username and password chosen when signing up.

| Field | Value |
|---|---|
| SIP username | Username chosen during signup (without `@sip2sip.info`) |
| Authentication username | Leave blank to use the SIP username unless SIP2SIP specifies otherwise |
| Password | SIP2SIP account password |
| Registrar / domain | `sip2sip.info` |
| Outbound proxy | **Leave blank** for automatic server discovery |
| Transport | **Automatic DNS discovery** |

SIP2SIP's official settings page requires RFC 3263 discovery: NAPTR, SRV, then A lookups for `sip2sip.info`. It explicitly warns clients not to hardcode a SIP server host/transport because the infrastructure may change. The app therefore leaves PJSIP's account transport selection and proxy route unset for SIP2SIP accounts with no explicitly supplied proxy, creates local UDP/TCP/TLS transports on OS-assigned ports, and uses `sip:sip2sip.info` without a fixed port or transport parameter. PJSIP's resolver can then choose among the provider's DNS-advertised services. The app also ignores the old v4 prefilled `proxy.sipthor.net` value on existing saved SIP2SIP accounts, so an upgrade does not keep the previous hardcoded route.

The provider lists `proxy.sipthor.net` on UDP/TCP 5060 and TLS 5061 for informational/manual configuration; for TLS, its settings page says to append `:5061` to an explicitly configured outbound proxy. These are not the recommended defaults when DNS discovery is supported.

If registration still receives 502/503, capture the complete SIP REGISTER transaction (request URI, response reason phrase, and relevant headers) with passwords, Authorization/Proxy-Authorization headers, public IP, and personal identifiers redacted. A 502/503 alone does not identify whether the failure is a proxy, upstream registrar, transport selection, or provider-side fault.

Official sources:
- https://sip2sip.info/settings/
- https://sip2sip.info/help/common-problems/
- https://sip2sip.info/status/index.php
