# v6: SIP2SIP DNS resolver fix

## Confirmed source defect in v5

The PJSIP adapter used `sip:sip2sip.info` but never populated `EpConfig.uaConfig.nameserver`.
PJSIP documentation states that its SRV resolver is opt-in: without configured nameservers,
it resolves hostnames using the normal system hostname resolver rather than DNS SRV. SIP2SIP
requires DNS-based service discovery.

## What v6 changes

- Reads DNS servers from Android `ConnectivityManager` / active `LinkProperties`.
- Passes up to four active-network DNS servers into `EpConfig.uaConfig.nameserver` before
  `Endpoint.libInit()`, enabling PJSIP's SRV/A resolver.
- Fails clearly instead of silently attempting SIP2SIP registration if no DNS servers
  are available.
- Selects a transport-specific registrar URI:
  - TLS: `sips:sip2sip.info` -> `_sips._tcp.sip2sip.info`
  - TCP: `sip:sip2sip.info;transport=tcp` -> `_sip._tcp.sip2sip.info`
  - UDP: `sip:sip2sip.info;transport=udp` -> `_sip._udp.sip2sip.info`
- Enables PJSIP log output (level 5, console level 4) for diagnosis.

## PJSIP resolver limitation

PJSIP's built-in resolver supports SRV and A/AAAA lookups but does not implement NAPTR.
v6 therefore uses the account's selected transport to choose the appropriate SRV service.
SIP2SIP's default account transport in this app is TLS. The provider's NAPTR/SRV records
may change, so the actual SRV result should be verified from the next log.

## Testing

1. Build/install v6.
2. Keep the same SIP2SIP username/password/domain (`sip2sip.info`).
3. Leave the outbound proxy empty for SIP2SIP.
4. Use the same transport as the working softphone if known. If that softphone uses TLS,
   keep TLS selected; if it uses UDP/TCP, select that transport.
5. Capture `adb logcat -v time -s SipBridge:I pjsip:I pjsua:I`.

Expected startup log:
`PJSIP DNS SRV resolver enabled; nameservers=...`

Then inspect PJSIP logs for the SRV lookup / REGISTER destination and the full SIP response.
Do not share SIP passwords, Authorization headers, or full credential-bearing packet dumps.

## Verification status

This is a source patch. It has not been compiled or tested against a live SIP2SIP account
in this environment. The generated PJSUA2 Java bindings must include `UaConfig.nameserver`
(which is part of the PJSUA2 API in PJSIP 2.18).
