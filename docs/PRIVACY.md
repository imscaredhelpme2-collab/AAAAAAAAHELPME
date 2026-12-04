# Privacy policy — SIP Bridge alpha

SIP Bridge stores SIP account settings on the device. Passwords are stored in AndroidX EncryptedSharedPreferences using an Android Keystore-backed key. Account data is not synchronized to a developer-operated server by this application.

When enabled, the application sends SIP registration, authentication, call signalling and RTP media to the SIP registrar/proxy and remote call party according to the account configuration. The SIP provider and network operators may observe network metadata and protocol traffic. TLS protects SIP signalling only when configured and supported by the provider; SRTP is not yet wired into this alpha build and must not be assumed.

The app does not intentionally send analytics or diagnostic telemetry. PJSIP diagnostic output must not contain passwords or authentication headers; review logs before sharing them. Do not publish logs containing SIP addresses, IP addresses, call identifiers or other personal data.

Users can delete locally stored SIP accounts from the account list. Removing an account does not delete provider-side account records or call records held by the provider.

Microphone permission is requested when the user first places a call. The app does not route emergency calls through SIP and is not an emergency calling service.

This policy describes the current alpha implementation. Before public distribution, update it to describe any push provider, diagnostic upload, call history retention, contact access, crash reporting or other network services that are added.
