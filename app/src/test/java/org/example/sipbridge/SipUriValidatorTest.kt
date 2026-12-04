package org.example.sipbridge

import org.example.sipbridge.sip.SipUriValidator
import org.junit.Assert.*
import org.junit.Test

class SipUriValidatorTest {
    @Test fun normalizesBareSipAddress() { assertEquals("sip:alice@example.com", SipUriValidator.normalize("alice@example.com")) }
    @Test fun preservesSipAndSipsSchemes() {
        assertEquals("sip:3333@sip2sip.info", SipUriValidator.normalize("sip:3333@sip2sip.info"))
        assertEquals("sips:alice@example.com", SipUriValidator.normalize("sips:alice@example.com"))
    }
    @Test fun preservesUriParameters() {
        assertEquals("sips:alice@example.com;transport=tcp", SipUriValidator.normalize("sips:alice@example.com;transport=tcp"))
    }
    @Test fun rejectsTelephoneOnlyAndEmergencyUris() {
        assertNull(SipUriValidator.normalize("12345"))
        assertNull(SipUriValidator.normalize("tel:112"))
    }
    @Test fun rejectsWhitespaceAndMalformedAddresses() {
        assertNull(SipUriValidator.normalize("hello world"))
        assertNull(SipUriValidator.normalize("@example.com"))
        assertNull(SipUriValidator.normalize("alice@"))
    }
}
