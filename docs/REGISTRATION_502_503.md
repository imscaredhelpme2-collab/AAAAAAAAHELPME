# SIP registration 502/503 diagnosis

The user's device reports repeated `SIP registration status 502` and `registered=false`. The SIP2SIP status page currently reports SIP services and DNS operational, but a general status page cannot establish whether a particular account/transaction is being rejected.

Important correction to the previous source patch: SIP2SIP's official settings page explicitly requires RFC 3263 DNS discovery (NAPTR + SRV + A) and says not to hardcode server host/transport values. Although `proxy.sipthor.net` and ports are listed for manual configuration, the client should prefer DNS discovery when supported.

This patch changes SIP2SIP accounts with a blank outbound proxy to:
- Use `sip:<username>@sip2sip.info` as the AOR.
- Use `sip:sip2sip.info` as the registrar URI without a fixed port or transport parameter.
- Leave PJSIP's transport selection unset so its resolver can perform DNS service discovery.
- Leave the outbound proxy unset.
- Include the PJSIP registration response reason text (when available) and active state in app diagnostics.

The previous v4 default `proxy.sipthor.net:5061` is deliberately not auto-applied. For a manually configured proxy, SIP2SIP lists UDP/TCP port 5060 and TLS port 5061; TLS requires the port suffix on the outbound proxy.

If 502/503 persists, inspect the actual REGISTER request and SIP response. SIP2SIP's own troubleshooting page asks users to inspect packets sent/received for registration failures and to use the account History tab's Trace link for failed sessions. Never share passwords or Authorization headers.
